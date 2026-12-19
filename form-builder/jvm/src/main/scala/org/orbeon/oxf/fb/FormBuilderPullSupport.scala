/**
 * Copyright (C) 2026 Orbeon, Inc.
 *
 * This program is free software; you can redistribute it and/or modify it under the terms of the
 * GNU Lesser General Public License as published by the Free Software Foundation; either version
 * 2.1 of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 *
 * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
 */
package org.orbeon.oxf.fb

import cats.syntax.option.*
import org.orbeon.connection.{ConnectionResult, StreamedContent}
import org.orbeon.dom
import org.orbeon.dom.saxon.{DocumentWrapper, NodeWrapper}
import org.orbeon.io.CharsetNames
import org.orbeon.oxf.externalcontext.{ExternalContext, SafeRequestContext, UrlRewriteMode}
import org.orbeon.oxf.fr.*
import org.orbeon.oxf.fr.FormRunnerPersistence.{DataFormatVersionName, DataXml}
import org.orbeon.oxf.fr.library.FRComponentParamSupport
import org.orbeon.oxf.fr.persistence.api.PersistenceApi
import org.orbeon.oxf.fr.persistence.proxy.Transforms
import org.orbeon.oxf.fr.persistence.relational.form.adt.{Form, FormRequest, SortQuery}
import org.orbeon.oxf.http.*
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.MarkupUtils.*
import org.orbeon.oxf.util.PathUtils.*
import org.orbeon.oxf.util.StaticXPath.DocumentNodeInfoType
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.*
import org.orbeon.oxf.xml.SaxonUtils
import org.orbeon.saxon.om.{DocumentInfo, NodeInfo}
import org.orbeon.scaxon.SimplePath.{URIQualifiedName, *}
import org.orbeon.xforms.XFormsCrossPlatformSupport

import java.net.URI
import java.time.Instant
import scala.collection.immutable.ListMap
import scala.util.{Failure, Success, Try}


object FormBuilderPullSupport {

  import Private.*

  sealed trait LibraryIssueType { def entryName: String }
  object LibraryIssueType {
    case object MissingLibrary         extends LibraryIssueType { val entryName = "missing-library"          }
    case object MissingLibraryVersion  extends LibraryIssueType { val entryName = "missing-library-version"  }
    case object MissingSectionTemplate extends LibraryIssueType { val entryName = "missing-section-template" }
    case object UpdatedSectionTemplate extends LibraryIssueType { val entryName = "updated-section-template" }
  }

  case class LibraryIssue(
    issueType        : LibraryIssueType,
    libApp           : String,
    expectedVersion  : Int,
    availableVersions: List[Int],
    templates        : List[String]
  )

  case class ExistingBuilderDoc(
    documentId      : String,
    titleOpt        : Option[String],
    lastModifiedTime: Instant,
    matchesSource   : Boolean,
    matchesContent  : Boolean,
    canUpdate       : Boolean,
    editHref        : String
  )

  case class PullCheckResult(
    app           : String,
    form          : String,
    version       : Int,
    available     : Boolean,
    titleOpt      : Option[String],
    contentHashOpt: Option[String],
    existingDocs  : List[ExistingBuilderDoc],
    libraryIssues : List[LibraryIssue]
  )

  case class PullResult(
    documentId       : String,
    app              : String,
    form             : String,
    version          : Int,
    pulledAttachments: Int,
    editUrl          : String
  )

  case class PullableVersion(
    version         : Int,
    available       : Boolean,
    lastModifiedTime: Instant
  )

  case class PullablePublishedForm(
    app             : String,
    form            : String,
    titles          : ListMap[String, String],
    lastModifiedTime: Instant,
    versions        : List[PullableVersion]
  )

  val ValidDocumentIdR = """^[A-Za-z0-9\-_]+$""".r

  def isValidDocumentId(docId: String): Boolean =
    docId != null && ValidDocumentIdR.matches(docId)

  /**
   * Transform a published `form.xhtml` into a clean Form Builder `data.xml`:
   * - Removes embedded `<xbl:xbl>` section template bindings directly under `<xh:head>`.
   * - Removes publish-only `<metadata>` children (`available`, `version-comment`, `migration`, `source-document-id`).
   * - Removes `@content-hash` attributes from child elements of `<metadata><library-versions>` while preserving version elements.
   * - Ensures `<metadata><content-hash/>` exists so it can be populated after attachment URL rewriting.
   */
  def depublishFormDefinition(publishedDoc: DocumentNodeInfoType): DocumentWrapper = {
    val domDoc     = StaticXPath.tinyTreeToOrbeonDom(publishedDoc)
    val docWrapper = new DocumentWrapper(domDoc, null, XPath.GlobalConfiguration)

    // 1. Strip embedded section template `<xbl:xbl>` under `<xh:head>`
    val rootElem = domDoc.getRootElement
    rootElem.elements.find(e => e.getNamespaceURI == XMLNames.XH && e.getName == "head").foreach { headElem =>
      headElem.elements.toList.foreach { child =>
        if (child.getNamespaceURI == XMLNames.XBL && child.getName == "xbl") {
          val hasSectionBinding =
            child.elements.exists { bindingElem =>
              bindingElem.getNamespaceURI == XMLNames.XBL &&
              bindingElem.getName == "binding" &&
              Option(bindingElem.attributeValue("class")).exists(_.splitTo[Set]().contains("fr-section-component"))
            }
          if (hasSectionBinding)
            headElem.remove(child)
        }
      }
    }

    // 2. Clean publish-only `<metadata>` elements and `@content-hash` attributes on `<library-versions>/*`
    for {
      metadataNode <- FormRunner.metadataInstanceRootOpt(docWrapper)
      metadataElem <- unwrapDomElement(metadataNode)
    } locally {
      metadataElem.elements.toList.foreach { child =>
        if (child.getNamespaceURI.isEmpty && PublishOnlyMetadataElements.contains(child.getName))
          metadataElem.remove(child)
      }

      Option(metadataElem.element(Names.LibraryVersionsElemName)).foreach { libVersionsElem =>
        libVersionsElem.elements.foreach { scopeElem =>
          Option(scopeElem.attribute(FormDefinitionHash.ContentHashElementName)).foreach(scopeElem.remove)
        }
      }

      // Ensure `<content-hash>` element exists (cleared, to be populated after attachment URL rewriting)
      val contentHashElem =
        Option(metadataElem.element(FormDefinitionHash.ContentHashElementName))
          .getOrElse(metadataElem.addElement(FormDefinitionHash.ContentHashElementName))
      contentHashElem.setText("")
    }

    docWrapper
  }

  /**
   * Collect unique attachment paths in `doc` belonging to `fromBasePath`, paired with their target paths under `toBasePath`.
   */
  def collectDistinctAttachmentMappings(
    doc         : DocumentNodeInfoType,
    fromBasePath: String,
    toBasePath  : String
  ): List[(String, String)] = {
    val attachments =
      FormRunner.collectUnsavedAttachments(
        data            = doc,
        attachmentMatch = AttachmentMatch.BasePaths(includes = List(fromBasePath), excludes = Nil)
      )

    attachments
      .map(_.fromPath)
      .distinct
      .map { fromPath =>
        val filename =
          splitQuery(fromPath)._1.splitTo[List]("/").lastOption.getOrElse("")
        val encodedFilename =
          filename.encodeHRRI(processSpace = true)
        fromPath -> (toBasePath.appendSlash + encodedFilename)
      }
  }

  /**
   * Rewrite leaf element text matching keys in `pathMapping` inside a mutable `DocumentWrapper` (no XForms doc needed).
   */
  def rewriteAttachmentPathsInDoc(
    doc        : DocumentWrapper,
    pathMapping: Map[String, String]
  ): Unit =
    if (pathMapping.nonEmpty) {
      for {
        holder    <- doc.descendantOrSelf(*).iterator
        if ! holder.hasChildElement
        beforeUrl <- holder.stringValue.trimAllToOpt
        afterUrl  <- pathMapping.get(beforeUrl)
        domElem   <- unwrapDomElement(holder)
      } locally {
        domElem.setText(afterUrl)
      }
    }

  /**
   * Compute canonical content hash and store it in `<metadata><content-hash>`.
   */
  def updateContentHash(doc: DocumentWrapper): String = {
    val hash = FormDefinitionHash.canonicalFormContentHash(doc)
    for {
      metadataNode <- FormRunner.metadataInstanceRootOpt(doc)
      metadataElem <- unwrapDomElement(metadataNode)
    } locally {
      val contentHashElem =
        Option(metadataElem.element(FormDefinitionHash.ContentHashElementName))
          .getOrElse(metadataElem.addElement(FormDefinitionHash.ContentHashElementName))
      contentHashElem.setText(hash)
    }
    hash
  }

  /**
   * Check whether all section templates used by `publishedDoc` have their required libraries and versions published
   * and whether any used section template binding has changed since `publishedDoc` was published.
   */
  def checkSectionTemplates(
    publishedDoc        : NodeInfo,
    app                 : String,
    form                : String,
    fetchLibraryMetadata: Set[AppForm] => Try[DocumentInfo],
    fetchToolbox        : (String, String, NodeInfo) => Try[DocumentInfo]
  )(implicit
    indentedLogger      : IndentedLogger
  ): List[LibraryIssue] = {
    val usedTemplates = FormBuilderPublishComparison.findUsedSectionTemplateQNames(publishedDoc)
    if (usedTemplates.isEmpty) {
      Nil
    } else {
      val usedByLibApp: Map[String, List[URIQualifiedName]] =
        usedTemplates.toList
          .flatMap(qn => FormRunner.findAppFromSectionTemplateUri(qn.uri).map(_ -> qn))
          .groupMap(_._1)(_._2)
          .view
          .mapValues(_.sortBy(_.localName))
          .toMap

      if (usedByLibApp.isEmpty) {
        Nil
      } else {
        val metadataOpt = FormRunner.metadataInstanceRootOpt(publishedDoc)
        val (globalVerOpt, specialVerOpt, appVerOpt) =
          metadataOpt
            .map(FRComponentParamSupport.findLibraryVersions)
            .getOrElse((None, None, None))

        def expectedVersionFor(libApp: String): Int =
          FormRunner.elemNameForSectionTemplateApp(libApp) match {
            case Names.GlobalLibraryVersionElemName => globalVerOpt .getOrElse(1)
            case Names.OrbeonLibraryVersionElemName => specialVerOpt.getOrElse(1)
            case _                                  => appVerOpt    .getOrElse(1)
          }

        val recordedLibHashByScope: Map[String, String] =
          (for {
            metaElem  <- metadataOpt.toList
            scopeElem <- metaElem / Names.LibraryVersionsElemName / *
            hash      <- scopeElem.attValueOpt(FormDefinitionHash.ContentHashElementName).flatMap(_.trimAllToOpt)
          } yield scopeElem.localname -> hash).toMap

        def recordedHashFor(libApp: String): Option[String] =
          recordedLibHashByScope.get(FormRunner.elemNameForSectionTemplateApp(libApp))

        val libAppForms = usedByLibApp.keySet.map(AppForm(_, Names.LibraryFormName))
        val availableSummariesByApp: Map[String, List[FormBuilderSummarySupport.PublishedVersionSummary]] =
          fetchLibraryMetadata(libAppForms) match {
            case Success(formsDoc) =>
              FormBuilderSummarySupport.parseFormsMetadataXml(formsDoc).collect {
                case (AppForm(libApp, Names.LibraryFormName), versions) =>
                  libApp -> versions
              }
            case Failure(t) =>
              warn(s"error reading section library metadata while checking pull of $app/$form: ${t.getMessage}")
              Map.empty
          }

        def libraryHashMatches(libApp: String, expectedVer: Int): Boolean =
          (for {
            recordedHash <- recordedHashFor(libApp)
            liveSummary  <- availableSummariesByApp.getOrElse(libApp, Nil).find(_.version == expectedVer)
            liveHash     <- liveSummary.contentHashOpt
          } yield recordedHash == liveHash).getOrElse(false)

        // Only load the toolbox if at least one used library has its expected version present
        // AND its library-level content hash is either absent or differs from when the form was published
        val libAppsNeedingToolboxCheck =
          usedByLibApp.keySet.filter { libApp =>
            val expectedVer = expectedVersionFor(libApp)
            val summaries   = availableSummariesByApp.getOrElse(libApp, Nil)
            summaries.exists(_.version == expectedVer) && ! libraryHashMatches(libApp, expectedVer)
          }

        val freshBindingsOpt: Option[Map[URIQualifiedName, NodeInfo]] =
          if (libAppsNeedingToolboxCheck.isEmpty) {
            None
          } else {
            fetchToolbox(app, form, publishedDoc) match {
              case Success(toolboxDoc) =>
                Some(indexSectionTemplateBindings(toolboxDoc.rootElement / XMLNames.XBLXBLTest))
              case Failure(t) =>
                warn(s"error loading toolbox while checking pull of $app/$form: ${t.getMessage}")
                None
            }
          }

        val inlinedBindings: Map[URIQualifiedName, NodeInfo] =
          indexSectionTemplateBindings(publishedDoc.rootElement / XMLNames.XHHeadTest / XMLNames.XBLXBLTest)

        usedByLibApp.toList.sortBy(_._1).flatMap { case (libApp, qnames) =>
          val expectedVer   = expectedVersionFor(libApp)
          val availVersions = availableSummariesByApp.getOrElse(libApp, Nil).map(_.version).distinct.sorted
          val templateNames = qnames.map(_.localName)

          if (availVersions.isEmpty) {
            List(
              LibraryIssue(
                issueType         = LibraryIssueType.MissingLibrary,
                libApp            = libApp,
                expectedVersion   = expectedVer,
                availableVersions = Nil,
                templates         = templateNames
              )
            )
          } else if (! availVersions.contains(expectedVer)) {
            List(
              LibraryIssue(
                issueType         = LibraryIssueType.MissingLibraryVersion,
                libApp            = libApp,
                expectedVersion   = expectedVer,
                availableVersions = availVersions,
                templates         = templateNames
              )
            )
          } else if (libraryHashMatches(libApp, expectedVer)) {
            Nil
          } else {
            freshBindingsOpt match {
              case Some(freshBindings) =>
                val missing = qnames.filterNot(freshBindings.contains).map(_.localName)
                val updated = qnames.flatMap { qn =>
                  for {
                    freshBinding   <- freshBindings.get(qn)
                    inlinedBinding <- inlinedBindings.get(qn)
                    if FormBuilderPublishComparison.canonicalSectionTemplateBindingHash(inlinedBinding) !=
                       FormBuilderPublishComparison.canonicalSectionTemplateBindingHash(freshBinding)
                  } yield qn.localName
                }

                List(
                  Option.when(missing.nonEmpty)(
                    LibraryIssue(
                      issueType         = LibraryIssueType.MissingSectionTemplate,
                      libApp            = libApp,
                      expectedVersion   = expectedVer,
                      availableVersions = availVersions,
                      templates         = missing
                    )
                  ),
                  Option.when(updated.nonEmpty)(
                    LibraryIssue(
                      issueType         = LibraryIssueType.UpdatedSectionTemplate,
                      libApp            = libApp,
                      expectedVersion   = expectedVer,
                      availableVersions = availVersions,
                      templates         = updated
                    )
                  )
                ).flatten

              case None =>
                Nil
            }
          }
        }
      }
    }
  }

  /**
   * Build the existing-Form-Builder-document summary list for a target `(app, form)`, matching provenance and content hash.
   */
  def matchExistingBuilderDocs(
    inProgressForms    : List[InProgressFormSummary],
    app                : String,
    form               : String,
    sourceDocumentIdOpt: Option[String],
    publishedHashOpt   : Option[String]
  ): List[ExistingBuilderDoc] =
    inProgressForms
      .filter(f => f.app == app && f.form == form)
      .map { f =>
        val matchesSource  = sourceDocumentIdOpt.contains(f.documentId)
        val matchesContent = (publishedHashOpt, f.contentHashOpt) match {
          case (Some(ph), Some(fh)) => ph == fh
          case _                    => false
        }
        val canUpdate = f.editHrefOpt.isDefined
        val editHref  = f.editHrefOpt.orElse(f.viewHrefOpt).getOrElse(s"/fr/${AppForm.FormBuilder.app}/${AppForm.FormBuilder.form}/edit/${f.documentId}")

        ExistingBuilderDoc(
          documentId       = f.documentId,
          titleOpt         = f.titleOpt,
          lastModifiedTime = f.lastModifiedTime,
          matchesSource    = matchesSource,
          matchesContent   = matchesContent,
          canUpdate        = canUpdate,
          editHref         = editHref
        )
      }
      .sortBy(d => (! d.matchesSource, ! d.matchesContent, -d.lastModifiedTime.toEpochMilli))

  /**
   * List all locally published forms the current user is authorized to edit in Form Builder, grouped by `(app, form)`.
   */
  def listPullablePublishedForms(
    lang       : String
  )(implicit
    ec         : ExternalContext,
    propertySet: PropertySet,
    logger     : IndentedLogger
  ): List[PullablePublishedForm] = {
    val formRequest =
      FormRequest(
        compatibilityMode       = false,
        allForms                = true,
        ignoreAdminPermissions  = true,
        languageOpt             = Some(lang),
        remoteServerCredentials = Map.empty,
        filterQueries           = Nil,
        sortQuery               = SortQuery.defaultSortQuery,
        paginationOpt           = None,
        appForms                = Nil
      )

    val response = PersistenceApi.localAndRemoteFormsResponse(ec.getRequest, formRequest)

    groupPullablePublishedForms(
      forms            = response.forms,
      isAuthorizedForm = (a, f) => FormBuilderPermissionsOps.isFormBuilderPublishAuthorized(a, f)
    )
  }

  def groupPullablePublishedForms(
    forms           : Seq[Form],
    isAuthorizedForm: (String, String) => Boolean
  ): List[PullablePublishedForm] = {
    val localAuthorized =
      forms.flatMap { f =>
        f.localMetadataOpt.collect {
          case localMeta if isAuthorizedForm(f.appForm.app, f.appForm.form) =>
            (f.appForm, f.version.version, localMeta)
        }
      }

    localAuthorized
      .groupBy(_._1)
      .toList
      .map { case (appForm, entries) =>
        val sortedByVersionDesc = entries.sortBy { case (_, v, _) => -v }
        val latestMeta          = sortedByVersionDesc.head._3
        val versions =
          sortedByVersionDesc
            .groupMapReduce(_._2)(identity)((a, _) => a)
            .values
            .toList
            .sortBy { case (_, v, _) => -v }
            .map { case (_, v, meta) =>
              PullableVersion(
                version          = v,
                available        = meta.available,
                lastModifiedTime = meta.lastModifiedTime
              )
            }

        val latestModified =
          versions.map(_.lastModifiedTime).maxOption.getOrElse(latestMeta.lastModifiedTime)

        PullablePublishedForm(
          app              = appForm.app,
          form             = appForm.form,
          titles           = latestMeta.title,
          lastModifiedTime = latestModified,
          versions         = versions
        )
      }
      .sortBy(f => (-f.lastModifiedTime.toEpochMilli, f.app.toLowerCase, f.form.toLowerCase))
  }

  /**
   * Perform pre-flight check for pulling `(app, form, version)` into Form Builder.
   */
  def checkPull(
    app       : String,
    form      : String,
    versionOpt: Option[Int],
    lang      : String
  )(implicit
    ec        : ExternalContext,
    logger    : IndentedLogger
  ): PullCheckResult = {
    implicit val coreCrossPlatformSupport: CoreCrossPlatformSupport.type = CoreCrossPlatformSupport

    val requestedVersion = versionOpt.map(FormDefinitionVersion.Specific.apply).getOrElse(FormDefinitionVersion.Latest)
    val ((headers, publishedDoc), _) =
      PersistenceApi.readPublishedFormDefinition(app, form, requestedVersion) match {
        case Success(res) => res
        case Failure(e: HttpStatusCodeException) => throw e
        case Failure(t)   => throw HttpStatusCodeException(StatusCode.InternalServerError, throwable = Some(t))
      }

    val resolvedVersion =
      Headers
        .firstItemIgnoreCase(headers, Version.OrbeonFormDefinitionVersion)
        .flatMap(_.trimAllToOpt)
        .flatMap(_.toIntOption)
        .orElse(versionOpt)
        .getOrElse(1)

    val metadataOpt = FormRunner.metadataInstanceRootOpt(publishedDoc)
    val available   = metadataOpt.forall(m => (m / "available").stringValue.trimAllToEmpty != "false")
    val titleOpt =
      metadataOpt.flatMap { m =>
        val titles = (m / "title").toList
        titles
          .find(_.attValueOpt(XMLNames.XMLLangQName).contains(lang))
          .orElse(titles.headOption)
          .flatMap(_.stringValue.trimAllToOpt)
      }
    val sourceDocIdOpt =
      metadataOpt.flatMap(m => (m / FormDefinitionHash.SourceDocumentIdElementName).stringValue.trimAllToOpt)

    val publishedHash = FormDefinitionHash.canonicalFormContentHash(publishedDoc)

    val inProgressForms =
      (new FormBuilderInProgressFormsProvider).listInProgressForms(
        appOpt           = Some(app),
        excludeApps      = Set.empty,
        includeLibraries = true,
        lang             = lang
      )

    val existingDocs =
      matchExistingBuilderDocs(
        inProgressForms     = inProgressForms,
        app                 = app,
        form                = form,
        sourceDocumentIdOpt = sourceDocIdOpt,
        publishedHashOpt    = Some(publishedHash)
      )

    val libraryIssues =
      checkSectionTemplates(
        publishedDoc         = publishedDoc,
        app                  = app,
        form                 = form,
        fetchLibraryMetadata = libAppForms => PersistenceApi.readFormsMetadataForAppForms(libAppForms.toSeq, allForms = true),
        fetchToolbox         = (a, f, doc) => Try {
          val frDocCtx = new InDocFormRunnerDocContext(doc.rootElement)
          Transforms.loadComponentBindings(AppForm(a, f), frDocCtx)
        }
      )

    PullCheckResult(
      app            = app,
      form           = form,
      version        = resolvedVersion,
      available      = available,
      titleOpt       = titleOpt,
      contentHashOpt = Some(publishedHash),
      existingDocs   = existingDocs,
      libraryIssues  = libraryIssues
    )
  }

  /**
   * Execute the pull: read published `form.xhtml`, depublish, copy all attachments to `orbeon/builder/data/<docId>/`,
   * rewrite attachment URLs, recompute `<content-hash>`, save `data.xml`, and clean up any stale draft on overwrite.
   */
  def executePull(
    app                : String,
    form               : String,
    versionOpt         : Option[Int],
    targetDocumentIdOpt: Option[String]
  )(implicit
    ec                 : ExternalContext,
    propertySet        : PropertySet,
    logger             : IndentedLogger
  ): PullResult = {
    implicit val coreCrossPlatformSupport: CoreCrossPlatformSupport.type = CoreCrossPlatformSupport
    implicit val safeRequestCtx          : SafeRequestContext            = SafeRequestContext(ec)
    implicit val resourceResolver        : Option[ResourceResolver]      = None

    targetDocumentIdOpt.foreach { docId =>
      if (! isValidDocumentId(docId))
        throw HttpStatusCodeException(StatusCode.BadRequest)
    }

    val requestedVersion = versionOpt.map(FormDefinitionVersion.Specific.apply).getOrElse(FormDefinitionVersion.Latest)
    val ((headers, publishedDoc), _) =
      PersistenceApi.readPublishedFormDefinition(app, form, requestedVersion) match {
        case Success(res)                        => res
        case Failure(e: HttpStatusCodeException) => throw e
        case Failure(t)                          => throw HttpStatusCodeException(StatusCode.InternalServerError, throwable = Some(t))
      }

    val resolvedVersion =
      Headers
        .firstItemIgnoreCase(headers, Version.OrbeonFormDefinitionVersion)
        .flatMap(_.trimAllToOpt)
        .flatMap(_.toIntOption)
        .orElse(versionOpt)
        .getOrElse(1)

    val isOverwrite = targetDocumentIdOpt.isDefined
    val targetDocId = targetDocumentIdOpt.getOrElse(SecureUtils.randomHexId)

    val depublishedDoc = depublishFormDefinition(publishedDoc)

    val fromBasePath = FormRunner.createFormDefinitionBasePath(app, form)
    val toBasePath   = FormRunner.createFormDataBasePath(AppForm.FormBuilder.app, AppForm.FormBuilder.form, isDraft = false, targetDocId)

    val attachmentMappings = collectDistinctAttachmentMappings(depublishedDoc, fromBasePath, toBasePath)

    // Copy each unique attachment from published form definition to Form Builder data
    attachmentMappings.foreach { case (fromPath, toPath) =>
      copyAttachment(
        fromPath        = fromPath,
        fromFormVersion = resolvedVersion,
        toPath          = toPath
      )
    }

    rewriteAttachmentPathsInDoc(depublishedDoc, attachmentMappings.toMap)
    updateContentHash(depublishedDoc)

    // Save `data.xml`
    val dataFormatVersion = FormRunnerPersistence.providerDataFormatVersionOrThrow(AppForm.FormBuilder)
    val putDataPath       = s"${toBasePath.appendSlash}$DataXml?$DataFormatVersionName=${dataFormatVersion.entryName}"
    val xmlBytes =
      XFormsCrossPlatformSupport.serializeToByteArray(
        document           = depublishedDoc.getUnderlyingNode.asInstanceOf[dom.Document],
        method             = "xml",
        encoding           = CharsetNames.Utf8,
        versionOpt         = None,
        indent             = false,
        omitXmlDeclaration = false,
        standaloneOpt      = None
      )

    putServiceResource(
      path        = putDataPath,
      bytes       = xmlBytes,
      contentType = ContentTypes.XmlContentType,
      formVersion = 1
    )

    // When overwriting an existing Form Builder document, remove any stale autosaved draft so opening
    // Form Builder loads the reverted form directly without prompting to restore pre-revert draft data.
    if (isOverwrite) {
      val draftPath =
        FormRunner.createFormDataBasePath(AppForm.FormBuilder.app, AppForm.FormBuilder.form, isDraft = true, targetDocId).appendSlash + DataXml
      deleteServiceResourceIgnoreNotFound(draftPath)
    }

    PullResult(
      documentId        = targetDocId,
      app               = app,
      form              = form,
      version           = resolvedVersion,
      pulledAttachments = attachmentMappings.size,
      editUrl           = s"/fr/${AppForm.FormBuilder.app}/${AppForm.FormBuilder.form}/edit/$targetDocId"
    )
  }

  def pullableFormsToElem(forms: List[PullablePublishedForm]): xml.Elem =
    <published-forms>{
      forms.map { f =>
        <form app={f.app} form={f.form} last-modified={f.lastModifiedTime.toString}>{
          f.titles.toSeq.map { case (l, t) => <title xml:lang={l}>{t}</title> } ++
          Seq(
            <versions>{
              f.versions.map { v =>
                <version
                  number={v.version.toString}
                  available={v.available.toString}
                  last-modified={v.lastModifiedTime.toString}/>
              }
            }</versions>
          )
        }</form>
      }
    }</published-forms>

  def pullCheckToElem(r: PullCheckResult): xml.Elem =
    <pull-check
      app={r.app}
      form={r.form}
      version={r.version.toString}
      available={r.available.toString}
      title={r.titleOpt.getOrElse("")}
      content-hash={r.contentHashOpt.getOrElse("")}>
      <existing-documents>{
        r.existingDocs.map { d =>
          <document
            id={d.documentId}
            title={d.titleOpt.getOrElse("")}
            last-modified={d.lastModifiedTime.toString}
            matches-source={d.matchesSource.toString}
            matches-content={d.matchesContent.toString}
            can-update={d.canUpdate.toString}
            edit-href={d.editHref}/>
        }
      }</existing-documents>
      <library-issues>{
        r.libraryIssues.map { issue =>
          <issue
            type={issue.issueType.entryName}
            app={issue.libApp}
            version={issue.expectedVersion.toString}
            available-versions={issue.availableVersions.mkString(", ")}
            templates={issue.templates.mkString(", ")}/>
        }
      }</library-issues>
    </pull-check>

  def pullResultToElem(r: PullResult): xml.Elem =
    <pull-result
      document-id={r.documentId}
      app={r.app}
      form={r.form}
      version={r.version.toString}
      pulled-attachments={r.pulledAttachments.toString}
      edit-url={r.editUrl}/>

  private object Private {

    val PublishOnlyMetadataElements: Set[String] = Set(
      "available",
      "version-comment",
      "migration",
      FormDefinitionHash.SourceDocumentIdElementName
    )

    def unwrapDomElement(node: NodeInfo): Option[dom.Element] =
      node match {
        case nw: NodeWrapper =>
          nw.getUnderlyingNode match {
            case e: dom.Element => Some(e)
            case _              => None
          }
        case _ =>
          None
      }

    def indexSectionTemplateBindings(xblElems: NodeColl): Map[URIQualifiedName, NodeInfo] =
      (xblElems / XMLNames.XBLBindingTest)
        .filter(b => b.attClasses("fr-section-component") && b.hasAtt("element"))
        .map(b => FormRunner.bindingFirstURIQualifiedName(b) -> b)
        .toMap

    def copyAttachment(
      fromPath       : String,
      fromFormVersion: Int,
      toPath         : String
    )(implicit
      ec             : ExternalContext,
      safeRequestCtx : SafeRequestContext,
      resourceResolver: Option[ResourceResolver],
      logger         : IndentedLogger
    ): Unit = {
      val getUrl = URI.create(URLRewriterUtils.rewriteServiceURL(ec.getRequest, fromPath, UrlRewriteMode.Absolute))
      val getHeaders =
        Connection.buildConnectionHeadersCapitalizedIfNeeded(
          url              = getUrl,
          hasCredentials   = false,
          customHeaders    = Map(Version.OrbeonFormDefinitionVersion -> List(fromFormVersion.toString)),
          headersToForward = Connection.headersToForwardFromProperty,
          cookiesToForward = Connection.cookiesToForwardFromProperty,
          getHeader        = Connection.getHeaderFromRequest(ec.getRequest)
        )

      val getCr =
        Connection.connectNow(
          method      = HttpMethod.GET,
          url         = getUrl,
          credentials = None,
          content     = None,
          headers     = getHeaders,
          loadState   = true,
          saveState   = true,
          logBody     = false
        )

      val (bytes, contentType) =
        ConnectionResult.withSuccessConnection(getCr, closeOnSuccess = true) { is =>
          val ct = getCr.content.contentType.getOrElse(ContentTypes.OctetStreamContentType)
          (NetUtils.inputStreamToByteArray(is), ct)
        }

      putServiceResource(
        path        = toPath,
        bytes       = bytes,
        contentType = contentType,
        formVersion = 1
      )
    }

    def putServiceResource(
      path           : String,
      bytes          : Array[Byte],
      contentType    : String,
      formVersion    : Int
    )(implicit
      ec             : ExternalContext,
      safeRequestCtx : SafeRequestContext,
      resourceResolver: Option[ResourceResolver],
      logger         : IndentedLogger
    ): Unit = {
      val putUrl = URI.create(URLRewriterUtils.rewriteServiceURL(ec.getRequest, path, UrlRewriteMode.Absolute))
      val putHeaders =
        Connection.buildConnectionHeadersCapitalizedIfNeeded(
          url              = putUrl,
          hasCredentials   = false,
          customHeaders    = Map(
            Headers.ContentType                -> List(contentType),
            Version.OrbeonFormDefinitionVersion -> List(formVersion.toString)
          ),
          headersToForward = Connection.headersToForwardFromProperty,
          cookiesToForward = Connection.cookiesToForwardFromProperty,
          getHeader        = Connection.getHeaderFromRequest(ec.getRequest)
        )

      val putCr =
        Connection.connectNow(
          method      = HttpMethod.PUT,
          url         = putUrl,
          credentials = None,
          content     = Some(StreamedContent.fromBytes(bytes, Some(contentType))),
          headers     = putHeaders,
          loadState   = true,
          saveState   = true,
          logBody     = false
        )

      try {
        if (! StatusCode.isSuccessCode(putCr.statusCode))
          throw HttpStatusCodeException(putCr.statusCode)
      } finally {
        putCr.close()
      }
    }

    def deleteServiceResourceIgnoreNotFound(
      path           : String
    )(implicit
      ec             : ExternalContext,
      safeRequestCtx : SafeRequestContext,
      resourceResolver: Option[ResourceResolver],
      logger         : IndentedLogger
    ): Unit = {
      val delUrl = URI.create(URLRewriterUtils.rewriteServiceURL(ec.getRequest, path, UrlRewriteMode.Absolute))
      val delHeaders =
        Connection.buildConnectionHeadersCapitalizedIfNeeded(
          url              = delUrl,
          hasCredentials   = false,
          customHeaders    = Map(Version.OrbeonFormDefinitionVersion -> List("1")),
          headersToForward = Connection.headersToForwardFromProperty,
          cookiesToForward = Connection.cookiesToForwardFromProperty,
          getHeader        = Connection.getHeaderFromRequest(ec.getRequest)
        )

      val delCr =
        Connection.connectNow(
          method      = HttpMethod.DELETE,
          url         = delUrl,
          credentials = None,
          content     = None,
          headers     = delHeaders,
          loadState   = true,
          saveState   = true,
          logBody     = false
        )

      try {
        if (! StatusCode.isSuccessCode(delCr.statusCode) && delCr.statusCode != StatusCode.NotFound && delCr.statusCode != StatusCode.Gone)
          warn(s"ignoring status ${delCr.statusCode} while deleting stale Form Builder draft at `$path`")
      } finally {
        delCr.close()
      }
    }
  }
}
