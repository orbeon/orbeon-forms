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

import org.orbeon.oxf.externalcontext.ExternalContext
import org.orbeon.oxf.fb.FormBuilderSummarySupport.PublishedVersionSummary
import org.orbeon.oxf.fb.XMLNames as FBXMLNames
import org.orbeon.oxf.fr.persistence.api.PersistenceApi
import org.orbeon.oxf.fr.persistence.proxy.Transforms
import org.orbeon.oxf.fr.{AppForm, FormDefinitionHash, FormDefinitionVersion, FormRunner, InDocFormRunnerDocContext, Names, XMLNames}
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, IndentedLogger, LoggerFactory}
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.saxon.om.{DocumentInfo, NodeInfo}
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.{URIQualifiedName, *}

import scala.util.{Failure, Success, Try}


object FormBuilderPublishComparison {

  import Private.*

  sealed trait ComparisonStatus { def entryName: String }
  object ComparisonStatus {
    case object None             extends ComparisonStatus { val entryName = "none"              }
    case object Identical        extends ComparisonStatus { val entryName = "identical"         }
    case object TemplatesUpdated extends ComparisonStatus { val entryName = "templates-updated" }
    case object Changed          extends ComparisonStatus { val entryName = "changed"           }
    case object Diverged         extends ComparisonStatus { val entryName = "diverged"          }
  }

  sealed trait PublishMode { def entryName: String }
  object PublishMode {
    case object New       extends PublishMode { val entryName = "new"       }
    case object Overwrite extends PublishMode { val entryName = "overwrite" }
  }

  case class PublishComparisonResult(
    status          : ComparisonStatus,
    mode            : PublishMode,
    targetVersion   : Int,
    updatedTemplates: List[String] = Nil,
    staleLibraries  : List[String] = Nil
  )

  def compareWithPublishedAsXml(
    fbDeannotatedForm   : NodeInfo,
    fbDocumentId        : String,
    app                 : String,
    form                : String,
    selectedVersion     : String,
    latestVersion       : Int,
    versioningSupported : Boolean,
    formsMetadataOrNull : NodeInfo,
    publishedFormOrNull : NodeInfo
  ): NodeInfo = {
    implicit val indentedLogger: IndentedLogger =
      XFormsAPI.inScopeContainingDocumentOpt
        .map(_.getIndentedLogger("form-builder"))
        .getOrElse(new IndentedLogger(FallbackLogger))
    implicit val coreCrossPlatformSupport: CoreCrossPlatformSupport.type = CoreCrossPlatformSupport

    val result =
      compareWithPublished(
        fbDeannotatedForm    = Option(fbDeannotatedForm).filter(isHtmlFormDoc),
        fbDocumentIdOpt      = Option(fbDocumentId).flatMap(_.trimAllToOpt),
        app                  = Option(app).flatMap(_.trimAllToOpt).getOrElse(""),
        form                 = Option(form).flatMap(_.trimAllToOpt).getOrElse(""),
        selectedVersion      = Option(selectedVersion).flatMap(_.trimAllToOpt).getOrElse(""),
        latestVersion        = latestVersion,
        versioningSupported  = versioningSupported,
        formsMetadataOpt     = Option(formsMetadataOrNull).filter(_.rootElement.localname == "forms"),
        publishedFormOpt     = Option(publishedFormOrNull).filter(isHtmlFormDoc),
        fetchLibraryMetadata = libAppForms => PersistenceApi.readFormsMetadataForAppForms(libAppForms.toSeq, allForms = true),
        fetchPublishedForm   = (a, f, v) => fetchPublishedFormDefinition(a, f, v),
        fetchToolbox         = (a, f, fbDoc) => fetchFreshToolbox(a, f, fbDoc)
      )

    resultToXml(result)
  }

  def compareWithPublished(
    fbDeannotatedForm   : Option[NodeInfo],
    fbDocumentIdOpt     : Option[String],
    app                 : String,
    form                : String,
    selectedVersion     : String,
    latestVersion       : Int,
    versioningSupported : Boolean,
    formsMetadataOpt    : Option[NodeInfo],
    publishedFormOpt    : Option[NodeInfo],
    fetchLibraryMetadata: Set[AppForm] => Try[DocumentInfo],
    fetchPublishedForm  : (String, String, Int) => Try[DocumentInfo],
    fetchToolbox        : (String, String, NodeInfo) => Try[DocumentInfo]
  )(implicit
    indentedLogger      : IndentedLogger
  ): PublishComparisonResult = {
    val targetOpt: Option[(PublishMode, Int)] =
      if (latestVersion <= 0) {
        None
      } else if (! versioningSupported) {
        Some((PublishMode.Overwrite, latestVersion))
      } else if (selectedVersion == "next") {
        Some((PublishMode.New, latestVersion))
      } else {
        selectedVersion.toIntOption.filter(_ > 0).map(v => (PublishMode.Overwrite, v))
      }

    (fbDeannotatedForm, targetOpt) match {
      case (Some(fbDoc), Some((mode, targetVersion))) =>
        val parsedVersionsByAppForm: Map[AppForm, List[PublishedVersionSummary]] =
          formsMetadataOpt
            .map(m => FormBuilderSummarySupport.parseFormsMetadataXml(m.root))
            .getOrElse(Map.empty)

        val targetMetaOpt: Option[PublishedVersionSummary] =
          parsedVersionsByAppForm
            .get(AppForm(app, form))
            .flatMap(_.find(_.version == targetVersion))

        val fbContentHash = FormDefinitionHash.canonicalFormContentHash(fbDoc)

        val pubContentHashOpt: Option[String] =
          targetMetaOpt
            .flatMap(_.contentHashOpt)
            .orElse(publishedFormOpt.map(FormDefinitionHash.canonicalFormContentHash))

        val pubSourceDocIdOpt: Option[String] =
          targetMetaOpt
            .flatMap(_.sourceDocumentIdOpt)
            .orElse(
              publishedFormOpt
                .flatMap(FormRunner.metadataInstanceRootOpt)
                .flatMap(m => (m / FormDefinitionHash.SourceDocumentIdElementName).stringValue.trimAllToOpt)
            )

        pubContentHashOpt match {
          case None =>
            PublishComparisonResult(ComparisonStatus.None, mode, targetVersion)

          case Some(pubContentHash) if fbContentHash == pubContentHash =>
            // Form body matches; verify whether any used section template changed under the same library version
            val usedTemplates = findUsedSectionTemplateQNames(fbDoc)
            if (usedTemplates.isEmpty) {
              PublishComparisonResult(ComparisonStatus.Identical, mode, targetVersion)
            } else {
              val usedLibAppForms: Set[AppForm] =
                usedTemplates
                  .flatMap(qn => FormRunner.findAppFromSectionTemplateUri(qn.uri))
                  .map(AppForm(_, Names.LibraryFormName))

              val staleLibrariesFromMetadata: List[String] =
                targetMetaOpt match {
                  case Some(targetMeta) if targetMeta.usedLibraries.nonEmpty && usedLibAppForms.nonEmpty =>
                    fetchLibraryMetadata(usedLibAppForms) match {
                      case Success(libFormsDoc) =>
                        val libVersionsMap = FormBuilderSummarySupport.parseFormsMetadataXml(libFormsDoc)
                        FormBuilderSummarySupport.findStaleLibraries(app, List(targetMeta), libVersionsMap)
                      case Failure(t) =>
                        warn(s"error reading section library metadata for publish comparison of $app/$form: ${t.getMessage}")
                        Nil
                    }
                  case _ =>
                    Nil
                }

              val needsExactTemplateCheck =
                staleLibrariesFromMetadata.nonEmpty ||
                (publishedFormOpt.isDefined && targetMetaOpt.forall(_.usedLibraries.isEmpty))

              if (! needsExactTemplateCheck) {
                PublishComparisonResult(ComparisonStatus.Identical, mode, targetVersion)
              } else {
                val resolvedPublishedFormOpt: Option[NodeInfo] =
                  publishedFormOpt.orElse {
                    fetchPublishedForm(app, form, targetVersion) match {
                      case Success(doc) => Some(doc)
                      case Failure(t) =>
                        warn(s"error reading published form $app/$form v$targetVersion for template comparison: ${t.getMessage}")
                        None
                    }
                  }

                val exactCheckOpt: Option[List[String]] =
                  for {
                    pubDoc     <- resolvedPublishedFormOpt
                    toolboxDoc <- fetchToolbox(app, form, fbDoc) match {
                      case Success(doc) => Some(doc)
                      case Failure(t) =>
                        warn(s"error loading toolbox for template comparison of $app/$form: ${t.getMessage}")
                        None
                    }
                  } yield {
                    findUpdatedSectionTemplates(usedTemplates, pubDoc, toolboxDoc)
                  }

                exactCheckOpt match {
                  case Some(Nil) =>
                    // Exact per-template check confirmed every template used by this form is unchanged
                    // (only an unrelated template in the same library changed).
                    PublishComparisonResult(ComparisonStatus.Identical, mode, targetVersion)
                  case Some(updatedNames) =>
                    PublishComparisonResult(
                      status           = ComparisonStatus.TemplatesUpdated,
                      mode             = mode,
                      targetVersion    = targetVersion,
                      updatedTemplates = updatedNames,
                      staleLibraries   = staleLibrariesFromMetadata
                    )
                  case None if staleLibrariesFromMetadata.nonEmpty =>
                    // Fallback to library-level warning when exact XBL comparison was unavailable
                    PublishComparisonResult(
                      status         = ComparisonStatus.TemplatesUpdated,
                      mode           = mode,
                      targetVersion  = targetVersion,
                      staleLibraries = staleLibrariesFromMetadata
                    )
                  case None =>
                    PublishComparisonResult(ComparisonStatus.Identical, mode, targetVersion)
                }
              }
            }

          case Some(_) =>
            val isDivergedOverwrite =
              mode == PublishMode.Overwrite &&
              fbDocumentIdOpt.isDefined &&
              pubSourceDocIdOpt.isDefined &&
              pubSourceDocIdOpt != fbDocumentIdOpt

            val status =
              if (isDivergedOverwrite) ComparisonStatus.Diverged else ComparisonStatus.Changed

            PublishComparisonResult(status, mode, targetVersion)
        }

      case _ =>
        PublishComparisonResult(ComparisonStatus.None, PublishMode.New, 0)
    }
  }

  def canonicalSectionTemplateBindingHash(bindingElem: NodeInfo): String =
    FormDefinitionHash.canonicalNodeHash(
      node                     = bindingElem,
      skipElement              = (uri, ln) => uri == FBXMLNames.FB && ln == "metadata",
      ignoreWhitespaceInside   = (_, _) => true,
      normalizeCrudAttachments = true
    )

  def findUsedSectionTemplateQNames(formDoc: NodeInfo): Set[URIQualifiedName] =
    (formDoc.rootElement / XMLNames.XHBodyTest descendant *)
      .filter(e => FormRunner.matchesComponentURI(e.getURI))
      .map(_.uriQualifiedName)
      .toSet

  def indexSectionTemplateBindings(xblElems: NodeColl): Map[URIQualifiedName, NodeInfo] =
    (xblElems / XMLNames.XBLBindingTest)
      .filter(b => b.attClasses("fr-section-component") && b.hasAtt("element"))
      .map(b => FormRunner.bindingFirstURIQualifiedName(b) -> b)
      .toMap

  def findUpdatedSectionTemplates(
    usedTemplates: Set[URIQualifiedName],
    publishedDoc : NodeInfo,
    toolboxDoc   : NodeInfo
  ): List[String] = {
    val publishedBindings = indexSectionTemplateBindings(publishedDoc.rootElement / XMLNames.XHHeadTest / XMLNames.XBLXBLTest)
    val freshBindings     = indexSectionTemplateBindings(toolboxDoc.rootElement / XMLNames.XHHeadTest / XMLNames.XBLXBLTest ++ toolboxDoc.rootElement / XMLNames.XBLXBLTest)

    usedTemplates.toList
      .sortBy(qn => (qn.uri, qn.localName))
      .flatMap { qn =>
        val pubHashOpt   = publishedBindings.get(qn).map(canonicalSectionTemplateBindingHash)
        val freshHashOpt = freshBindings.get(qn).map(canonicalSectionTemplateBindingHash)
        (pubHashOpt, freshHashOpt) match {
          case (Some(h1), Some(h2)) if h1 == h2 => None
          case (None,     None)                 => None
          case _                                => Some(qn.localName)
        }
      }
  }

  def fetchFreshToolbox(
    app          : String,
    form         : String,
    fbDoc        : NodeInfo
  )(implicit
    indentedLogger: IndentedLogger
  ): Try[DocumentInfo] =
    Try {
      implicit val externalContext: ExternalContext = CoreCrossPlatformSupport.externalContext
      val frDocCtx = new InDocFormRunnerDocContext(fbDoc.rootElement)
      Transforms.loadComponentBindings(AppForm(app, form), frDocCtx)
    }

  private[fb] val FallbackLogger = LoggerFactory.createLogger("org.orbeon.oxf.fb.FormBuilderPublishComparison")

  private object Private {

    def isHtmlFormDoc(node: NodeInfo): Boolean =
      node != null && node.rootElement.localname == "html"

    def resultToXml(r: PublishComparisonResult): NodeInfo =
      elemToNodeInfo(
        <comparison
          status={r.status.entryName}
          mode={r.mode.entryName}
          target-version={r.targetVersion.toString}
          updated-templates={r.updatedTemplates.mkString(", ")}
          stale-libraries={r.staleLibraries.mkString(", ")}/>
      )

    def fetchPublishedFormDefinition(
      app          : String,
      form         : String,
      version      : Int
    )(implicit
      indentedLogger: IndentedLogger
    ): Try[DocumentInfo] = {
      implicit val coreCrossPlatformSupport: CoreCrossPlatformSupport.type = CoreCrossPlatformSupport
      PersistenceApi
        .readPublishedFormDefinition(app, form, FormDefinitionVersion.Specific(version))
        .map(_._1._2)
    }
  }
}
