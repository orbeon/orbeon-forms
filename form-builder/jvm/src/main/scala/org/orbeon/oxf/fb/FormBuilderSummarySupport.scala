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

import org.orbeon.oxf.fr.{AppForm, FormDefinitionHash, FormRunner, Names}
import org.orbeon.oxf.fr.persistence.api.PersistenceApi
import org.orbeon.oxf.fr.persistence.relational.RelationalUtils
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.MarkupUtils.*
import org.orbeon.oxf.util.StaticXPath.DocumentNodeInfoType
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, IndentedLogger, LoggerFactory, PathUtils}
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.SimplePath.*

import java.time.format.{DateTimeFormatter, FormatStyle}
import java.time.{Instant, ZoneId}
import java.util as ju
import java.util.Locale
import scala.collection.mutable
import scala.util.{Failure, Success, Try}


object FormBuilderSummarySupport {

  import Private.*

  case class UsedLibraryRef(
    scope      : String,
    version    : Int,
    contentHash: String
  )

  case class PublishedVersionSummary(
    version            : Int,
    available          : Boolean,
    lastModifiedTimeOpt: Option[Instant]      = None,
    sourceDocumentIdOpt: Option[String]       = None,
    contentHashOpt     : Option[String]       = None,
    usedLibraries      : List[UsedLibraryRef] = Nil,
    operations         : Set[String]          = Set.empty
  )

  val DefaultLinkToTokens: List[String] = List("summary", "new")

  def publishedVersionsSummaryHtml(
    documents                  : Array[NodeInfo],
    currentDocument            : NodeInfo,
    app                        : String,
    form                       : String,
    popoverTitle               : String,
    notPublishedLabel          : String,
    pillTooltipPrefix          : String,
    openSummaryLabel           : String,
    openNewLabel               : String,
    modifiedLabel              : String,
    modifiedTooltipTemplate    : String,
    modifiedMultipleNote       : String,
    modifiedContentTooltip     : String,
    divergedLabel              : String,
    divergedTooltip            : String,
    divergedMatchesOlderTooltip: String,
    libraryUpdatedLabel        : String,
    libraryUpdatedTooltip      : String,
    availableLabel             : String,
    unavailableLabel           : String,
    lang                       : String
  ): String = {
    val docSeq = Option(documents).map(_.toList).getOrElse(Nil)

    val (versions, versionsByAppForm, targetAppFormOpt, hasDuplicateAppFormOnPage) =
      (Option(app).flatMap(_.trimAllToOpt), Option(form).flatMap(_.trimAllToOpt)) match {
        case (Some(trimmedApp), Some(trimmedForm)) =>
          val targetAppForm = AppForm(trimmedApp, trimmedForm)
          val pageAppForms  = extractPageAppForms(docSeq) + targetAppForm
          val allAppForms   = withLibraryAppForms(pageAppForms)

          implicit val indentedLogger: IndentedLogger =
            XFormsAPI.inScopeContainingDocumentOpt
              .map(_.getIndentedLogger("form-builder"))
              .getOrElse(new IndentedLogger(FallbackLogger))
          implicit val coreCrossPlatformSupport: CoreCrossPlatformSupport.type = CoreCrossPlatformSupport

          val requestAttributesOpt =
            Option(CoreCrossPlatformSupport.externalContext)
              .flatMap(ec => Option(ec.getRequest))
              .flatMap(req => Option(req.getAttributesMap))

          val resolvedVersionsByAppForm =
            resolveVersionsForPage(
              appForms             = allAppForms,
              requestAttributesOpt = requestAttributesOpt,
              fetchMetadata        = appFormsToFetch => PersistenceApi.readFormsMetadataForAppForms(appFormsToFetch.toSeq, allForms = true)
            )

          val duplicateOnPage = countDistinctDocumentsForAppForm(docSeq, targetAppForm) > 1
          (resolvedVersionsByAppForm.getOrElse(targetAppForm, Nil), resolvedVersionsByAppForm, Some(targetAppForm), duplicateOnPage)

        case _ =>
          (Nil, Map.empty[AppForm, List[PublishedVersionSummary]], None, false)
      }

    val fbDocIdOpt =
      Option(currentDocument)
        .flatMap(_.attValueOpt("name"))
        .flatMap(_.trimAllToOpt)

    val fbLastModifiedOpt =
      Option(currentDocument)
        .flatMap(_.attValueOpt("last-modified"))
        .flatMap(_.trimAllToOpt)
        .flatMap(s => Try(RelationalUtils.instantFromString(s)).toOption)

    val fbContentHashOpt =
      Option(currentDocument).flatMap(extractContentHash)

    val locale =
      Option(lang)
        .flatMap(_.trimAllToOpt)
        .map(Locale.forLanguageTag)
        .getOrElse(Locale.ENGLISH)

    val zoneId =
      CoreCrossPlatformSupport.properties
        .getPropertyOpt("oxf.fr.default-timezone")
        .flatMap(_.stringValue.trimAllToOpt)
        .flatMap(id => Try(ZoneId.of(id)).toOption)
        .getOrElse(ZoneId.systemDefault())

    val staleLibraries: List[String] =
      targetAppFormOpt
        .map(targetAppForm => findStaleLibraries(targetAppForm.app, versions, versionsByAppForm))
        .getOrElse(Nil)

    val linkToTokens: List[String] =
      CoreCrossPlatformSupport.properties
        .getPropertyOpt("oxf.fr.home.table.link-to")
        .map(_.stringValue.splitTo[List]())
        .getOrElse(DefaultLinkToTokens)

    formatPublishedVersionsHtml(
      versions                    = versions,
      appFormOpt                  = targetAppFormOpt,
      linkToTokens                = linkToTokens,
      fbDocIdOpt                  = fbDocIdOpt,
      fbLastModifiedOpt           = fbLastModifiedOpt,
      fbContentHashOpt            = fbContentHashOpt,
      staleLibraries              = staleLibraries,
      hasDuplicateAppFormOnPage   = hasDuplicateAppFormOnPage,
      popoverTitle                = Option(popoverTitle)               .flatMap(_.trimAllToOpt).getOrElse("Published versions"),
      notPublishedLabel           = Option(notPublishedLabel)          .flatMap(_.trimAllToOpt).getOrElse("Not published"),
      pillTooltipPrefix           = Option(pillTooltipPrefix)          .flatMap(_.trimAllToOpt).getOrElse("Published version"),
      openSummaryLabel            = Option(openSummaryLabel)           .flatMap(_.trimAllToOpt).getOrElse("Open Summary"),
      openNewLabel                = Option(openNewLabel)               .flatMap(_.trimAllToOpt).getOrElse("Open New"),
      modifiedLabel               = Option(modifiedLabel)              .flatMap(_.trimAllToOpt).getOrElse("Modified"),
      modifiedTooltipTemplate     = Option(modifiedTooltipTemplate)    .flatMap(_.trimAllToOpt).getOrElse("Saved in Form Builder ({0}) after latest publish of v{1} ({2})"),
      modifiedMultipleNote        = Option(modifiedMultipleNote)       .flatMap(_.trimAllToOpt).getOrElse(""),
      modifiedContentTooltip      = Option(modifiedContentTooltip)     .flatMap(_.trimAllToOpt).getOrElse("Form Builder has unpublished changes compared to v{0} ({1})."),
      divergedLabel               = Option(divergedLabel)              .flatMap(_.trimAllToOpt).getOrElse("Diverged"),
      divergedTooltip             = Option(divergedTooltip)            .flatMap(_.trimAllToOpt).getOrElse("Differs from latest published v{0}, which was published from another source."),
      divergedMatchesOlderTooltip = Option(divergedMatchesOlderTooltip).flatMap(_.trimAllToOpt).getOrElse("Matches v{0}, but differs from latest published v{1} (published from another source)."),
      libraryUpdatedLabel         = Option(libraryUpdatedLabel)        .flatMap(_.trimAllToOpt).getOrElse("Library updated"),
      libraryUpdatedTooltip       = Option(libraryUpdatedTooltip)      .flatMap(_.trimAllToOpt).getOrElse("Section library {0} was updated after v{1} was published. Republish to apply changes."),
      availableLabel              = Option(availableLabel)             .flatMap(_.trimAllToOpt).getOrElse("Available"),
      unavailableLabel            = Option(unavailableLabel)           .flatMap(_.trimAllToOpt).getOrElse("Unavailable"),
      formatInstant               = formatTimestamp(locale, zoneId)
    )
  }

  private[fb] def hasPublishedVersions(targetAppForm: AppForm): Boolean = {
    implicit val indentedLogger: IndentedLogger =
      XFormsAPI.inScopeContainingDocumentOpt
        .map(_.getIndentedLogger("form-builder"))
        .getOrElse(new IndentedLogger(FallbackLogger))
    implicit val coreCrossPlatformSupport: CoreCrossPlatformSupport.type = CoreCrossPlatformSupport

    val requestAttributesOpt =
      Option(CoreCrossPlatformSupport.externalContext)
        .flatMap(ec => Option(ec.getRequest))
        .flatMap(req => Option(req.getAttributesMap))

    val cachedMatchOpt: Option[List[PublishedVersionSummary]] =
      for {
        atts  <- requestAttributesOpt
        cache <- Option(atts.get(RequestCacheAttributeKey).asInstanceOf[PageVersionsCache])
        (_, versionsMap) <- cache.find(_._1.contains(targetAppForm))
      } yield
        versionsMap.getOrElse(targetAppForm, Nil)

    val versions =
      cachedMatchOpt.getOrElse {
        resolveVersionsForPage(
          appForms             = Set(targetAppForm),
          requestAttributesOpt = requestAttributesOpt,
          fetchMetadata        = appFormsToFetch => PersistenceApi.readFormsMetadataForAppForms(appFormsToFetch.toSeq, allForms = true)
        ).getOrElse(targetAppForm, Nil)
      }

    versions.nonEmpty
  }

  def extractPageAppForms(documents: collection.Seq[NodeInfo]): Set[AppForm] =
    documents.iterator.flatMap(extractAppForm).toSet

  private[fb] def extractAppForm(doc: NodeInfo): Option[AppForm] = {
    val details = (doc / "details" / "detail").toList
    val appOpt  =
      details
        .find(_.attValueOpt("path").exists(_.endsWith("/application-name")))
        .orElse(details.headOption)
        .flatMap(_.stringValue.trimAllToOpt)
    val formOpt =
      details
        .find(_.attValueOpt("path").exists(_.endsWith("/form-name")))
        .orElse(details.lift(1))
        .flatMap(_.stringValue.trimAllToOpt)

    for {
      a <- appOpt
      f <- formOpt
    } yield AppForm(a, f)
  }

  def withLibraryAppForms(appForms: Set[AppForm]): Set[AppForm] =
    if (appForms.isEmpty) {
      Set.empty
    } else {
      val distinctApps = appForms.map(_.app) + Names.GlobalLibraryAppName + Names.SpecialLibraryAppName
      appForms ++ distinctApps.map(AppForm(_, Names.LibraryFormName))
    }

  def findStaleLibraries(
    targetApp        : String,
    versions         : Seq[PublishedVersionSummary],
    versionsByAppForm: Map[AppForm, List[PublishedVersionSummary]]
  ): List[String] =
    latestPublishedVersion(versions.sortBy(_.version)).toList.flatMap { latestPub =>
      latestPub.usedLibraries.flatMap { case UsedLibraryRef(scope, libVersion, recordedHash) =>
        val libApp =
          scope match {
            case Names.GlobalLibraryVersionElemName => Names.GlobalLibraryAppName
            case Names.OrbeonLibraryVersionElemName => Names.SpecialLibraryAppName
            case Names.AppLibraryVersionElemName    => targetApp
            case other                              => other
          }
        val currentLibHashOpt =
          versionsByAppForm
            .get(AppForm(libApp, Names.LibraryFormName))
            .flatMap(_.find(_.version == libVersion))
            .flatMap(_.contentHashOpt)

        currentLibHashOpt.filter(_ != recordedHash).map(_ => s"$libApp/${Names.LibraryFormName} v$libVersion")
      }
    }

  def countDistinctDocumentsForAppForm(documents: collection.Seq[NodeInfo], targetAppForm: AppForm): Int =
    documents.iterator
      .filter(doc => extractAppForm(doc).contains(targetAppForm))
      .zipWithIndex
      .map { case (doc, idx) =>
        doc.attValueOpt("name").flatMap(_.trimAllToOpt).getOrElse(s"#$idx")
      }
      .toSet
      .size

  def parseFormsMetadataXml(formsDoc: DocumentNodeInfoType): Map[AppForm, List[PublishedVersionSummary]] = {
    val entries =
      for {
        formElem <- (formsDoc.rootElement / "form").toList
        // Only consider forms published locally (`<available>` is omitted when only remote metadata is present)
        availableElem <- (formElem / "available").headOption
        app           <- (formElem / "application-name").stringValue.trimAllToOpt
        form          <- (formElem / "form-name")       .stringValue.trimAllToOpt
      } yield {
        val version =
          (formElem / "form-version")
            .stringValue
            .trimAllToOpt
            .flatMap(_.toIntOption)
            .getOrElse(1)
        val available = availableElem.stringValue.trimAllToEmpty != "false"
        val lastModifiedTimeOpt =
          (formElem / "last-modified-time")
            .stringValue
            .trimAllToOpt
            .flatMap(s => Try(RelationalUtils.instantFromString(s)).toOption)
        val sourceDocumentIdOpt =
          (formElem / "source-document-id")
            .stringValue
            .trimAllToOpt
        val contentHashOpt =
          (formElem / "content-hash")
            .stringValue
            .trimAllToOpt
        val usedLibraries =
          for {
            libVersionsElem <- (formElem / Names.LibraryVersionsElemName).headOption.toList
            child           <- libVersionsElem / *
            libVer          <- child.stringValue.trimAllToOpt.flatMap(_.toIntOption)
            libHash         <- child.attValueOpt(FormDefinitionHash.ContentHashElementName).flatMap(_.trimAllToOpt)
          } yield
            UsedLibraryRef(scope = child.localname, version = libVer, contentHash = libHash)

        val operations =
          formElem.attValueOpt("operations").map(_.splitTo[Set]()).getOrElse(Set.empty)

        AppForm(app, form) -> PublishedVersionSummary(
          version             = version,
          available           = available,
          lastModifiedTimeOpt = lastModifiedTimeOpt,
          sourceDocumentIdOpt = sourceDocumentIdOpt,
          contentHashOpt      = contentHashOpt,
          usedLibraries       = usedLibraries,
          operations          = operations
        )
      }

    entries
      .groupMap(_._1)(_._2)
      .view
      .mapValues { versions =>
        versions
          .groupMapReduce(_.version)(identity)((a, _) => a)
          .values
          .toList
          .sortBy(_.version)
      }
      .toMap
  }

  def resolveVersionsForPage(
    appForms            : Set[AppForm],
    requestAttributesOpt: Option[ju.Map[String, AnyRef]],
    fetchMetadata       : Set[AppForm] => Try[DocumentNodeInfoType]
  )(implicit
    indentedLogger      : IndentedLogger
  ): Map[AppForm, List[PublishedVersionSummary]] =
    if (appForms.isEmpty) {
      Map.empty
    } else {
      def load(): Map[AppForm, List[PublishedVersionSummary]] =
        fetchMetadata(appForms) match {
          case Success(formsDoc) =>
            parseFormsMetadataXml(formsDoc)
          case Failure(t) =>
            warn(s"error reading published form metadata for Form Builder Summary page: ${t.getMessage}")
            Map.empty
        }

      requestAttributesOpt match {
        case Some(atts) =>
          val cache =
            Option(atts.get(RequestCacheAttributeKey).asInstanceOf[PageVersionsCache])
              .getOrElse {
                val fresh = mutable.Map.empty[Set[AppForm], Map[AppForm, List[PublishedVersionSummary]]]
                atts.put(RequestCacheAttributeKey, fresh)
                fresh
              }
          cache.getOrElseUpdate(appForms, load())
        case None =>
          load()
      }
    }

  def formatTimestamp(locale: Locale, zoneId: ZoneId)(instant: Instant): String =
    DateTimeFormatter
      .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
      .withLocale(locale)
      .format(instant.atZone(zoneId))

  def formatPublishedVersionsHtml(
    versions                   : Seq[PublishedVersionSummary],
    appFormOpt                 : Option[AppForm]   = None,
    linkToTokens               : Seq[String]       = DefaultLinkToTokens,
    fbDocIdOpt                 : Option[String]    = None,
    fbLastModifiedOpt          : Option[Instant]   = None,
    fbContentHashOpt           : Option[String]    = None,
    staleLibraries             : Seq[String]       = Nil,
    hasDuplicateAppFormOnPage  : Boolean           = false,
    popoverTitle               : String,
    notPublishedLabel          : String,
    pillTooltipPrefix          : String,
    openSummaryLabel           : String            = "Open Summary",
    openNewLabel               : String            = "Open New",
    modifiedLabel              : String            = "Modified",
    modifiedTooltipTemplate    : String            = "Saved in Form Builder ({0}) after latest publish of v{1} ({2})",
    modifiedMultipleNote       : String            = "",
    modifiedContentTooltip     : String            = "Form Builder has unpublished changes compared to v{0} ({1}).",
    divergedLabel              : String            = "Diverged",
    divergedTooltip            : String            = "Differs from latest published v{0}, which was published from another source.",
    divergedMatchesOlderTooltip: String            = "Matches v{0}, but differs from latest published v{1} (published from another source).",
    libraryUpdatedLabel        : String            = "Library updated",
    libraryUpdatedTooltip      : String            = "Section library {0} was updated after v{1} was published. Republish to apply changes.",
    availableLabel             : String,
    unavailableLabel           : String,
    formatInstant              : Instant => String = formatTimestamp(Locale.ENGLISH, ZoneId.systemDefault())
  ): String = {
    val sorted = versions.sortBy(_.version)
    if (sorted.isEmpty) {
      val escapedTitle = notPublishedLabel.escapeXmlForAttribute
      val escapedText  = notPublishedLabel.escapeXmlMinimal
      s"""<span class="fr-version-empty" title="$escapedTitle"><span aria-hidden="true">—</span><span class="visually-hidden">$escapedText</span></span>"""
    } else {
      val pillsHtml =
        sorted.map { item =>
          val statusLabel = if (item.available) availableLabel else unavailableLabel
          val pillClasses =
            if (item.available)
              "fr-table-pill fr-version-badge fr-pill-success"
            else
              "fr-table-pill fr-version-badge fr-pill-muted fr-pill-unavailable"
          val timestampSuffix = item.lastModifiedTimeOpt.map(ts => s" (${formatInstant(ts)})").getOrElse("")
          val baseTooltip     = s"$pillTooltipPrefix ${item.version} — $statusLabel$timestampSuffix"

          resolveVersionLinkMode(item, appFormOpt, linkToTokens) match {
            case Some((appForm, mode)) =>
              val encodedApp  = PathUtils.encodePathSegment(appForm.app)
              val encodedForm = PathUtils.encodePathSegment(appForm.form)
              val href        = s"/fr/$encodedApp/$encodedForm/$mode?${FormRunner.FormVersionParam}=${item.version}".escapeXmlForAttribute
              val actionLabel = if (mode == "summary") openSummaryLabel else openNewLabel
              val tooltipAttr = s"$baseTooltip — $actionLabel".escapeXmlForAttribute
              val srSuffix    = s" ($statusLabel, $actionLabel)".escapeXmlMinimal
              s"""<a class="$pillClasses" href="$href" title="$tooltipAttr">v${item.version}<span class="visually-hidden">$srSuffix</span></a>"""
            case None =>
              val tooltipAttr = baseTooltip.escapeXmlForAttribute
              val srSuffix    = s" ($statusLabel)".escapeXmlMinimal
              s"""<span class="$pillClasses" title="$tooltipAttr">v${item.version}<span class="visually-hidden">$srSuffix</span></span>"""
          }
        }.mkString

      val popoverTitleSpan =
        popoverTitle.trimAllToOpt
          .map(t => s"""<span class="visually-hidden fr-pills-popover-title">${t.escapeXmlMinimal}</span>""")
          .getOrElse("")

      val latestPubOpt: Option[PublishedVersionSummary] =
        latestPublishedVersion(sorted)

      def libraryUpdatedBadgeHtml(latestPub: PublishedVersionSummary): String =
        if (staleLibraries.nonEmpty) {
          val tooltip =
            libraryUpdatedTooltip
              .replace("{0}", staleLibraries.mkString(", "))
              .replace("{1}", latestPub.version.toString)
          s"""<span class="fr-table-pill fr-pill-info fr-pills-trailing-badge" title="${tooltip.escapeXmlForAttribute}">${libraryUpdatedLabel.escapeXmlMinimal}</span>"""
        } else {
          ""
        }

      val trailingBadgeHtml: String =
        latestPubOpt.map { latestPub =>
          (fbContentHashOpt, latestPub.contentHashOpt) match {
            case (Some(fbHash), Some(pubHash)) =>
              // Tier 2: exact canonical content hash & provenance comparison
              if (fbHash == pubHash) {
                libraryUpdatedBadgeHtml(latestPub)
              } else if (fbDocIdOpt.isDefined && latestPub.sourceDocumentIdOpt == fbDocIdOpt) {
                val tooltip =
                  latestPub.lastModifiedTimeOpt match {
                    case Some(pubTs) =>
                      modifiedContentTooltip
                        .replace("{0}", latestPub.version.toString)
                        .replace("{1}", formatInstant(pubTs))
                    case None =>
                      modifiedContentTooltip
                        .replace(" ({1})", "")
                        .replace("{0}", latestPub.version.toString)
                  }
                s"""<span class="fr-table-pill fr-pill-warning fr-pills-trailing-badge" title="${tooltip.escapeXmlForAttribute}">${modifiedLabel.escapeXmlMinimal}</span>"""
              } else {
                val matchingOlderOpt =
                  sorted.find(v => v.version != latestPub.version && v.contentHashOpt.contains(fbHash))
                val tooltip =
                  matchingOlderOpt match {
                    case Some(olderPub) =>
                      divergedMatchesOlderTooltip
                        .replace("{0}", olderPub.version.toString)
                        .replace("{1}", latestPub.version.toString)
                    case None =>
                      divergedTooltip
                        .replace("{0}", latestPub.version.toString)
                  }
                s"""<span class="fr-table-pill fr-pill-info fr-pills-trailing-badge" title="${tooltip.escapeXmlForAttribute}">${divergedLabel.escapeXmlMinimal}</span>"""
              }

            case _ =>
              // Tier 1 fallback: timestamp comparison for legacy forms without content hashes
              (for {
                fbTs  <- fbLastModifiedOpt
                pubTs <- latestPub.lastModifiedTimeOpt
                if fbTs.isAfter(pubTs)
              } yield {
                val baseTooltip =
                  modifiedTooltipTemplate
                    .replace("{0}", formatInstant(fbTs))
                    .replace("{1}", latestPub.version.toString)
                    .replace("{2}", formatInstant(pubTs))
                val fullTooltip =
                  if (hasDuplicateAppFormOnPage && modifiedMultipleNote.nonAllBlank)
                    s"$baseTooltip $modifiedMultipleNote"
                  else
                    baseTooltip
                s"""<span class="fr-table-pill fr-pill-warning fr-pills-trailing-badge" title="${fullTooltip.escapeXmlForAttribute}">${modifiedLabel.escapeXmlMinimal}</span>"""
              }).getOrElse(libraryUpdatedBadgeHtml(latestPub))
          }
        }.getOrElse("")

      s"""<span class="fr-status-pills">$popoverTitleSpan$pillsHtml</span>$trailingBadgeHtml"""
    }
  }

  private object Private {
    type PageVersionsCache = mutable.Map[Set[AppForm], Map[AppForm, List[PublishedVersionSummary]]]

    val RequestCacheAttributeKey = "org.orbeon.oxf.fb.SummaryPublishedVersionsCache"
    val FallbackLogger           = LoggerFactory.createLogger("org.orbeon.oxf.fb.FormBuilderSummarySupport")
    val SummaryOperations        = Set("*", "update", "read", "delete", "list")
    val NewOperations            = Set("*", "create")

    def resolveVersionLinkMode(
      item        : PublishedVersionSummary,
      appFormOpt  : Option[AppForm],
      linkToTokens: Seq[String]
    ): Option[(AppForm, String)] =
      if (! item.available)
        None
      else
        for {
          appForm <- appFormOpt
          if appForm.form != Names.LibraryFormName
          mode    <- linkToTokens.collectFirst {
                       case "summary" if item.operations.exists(SummaryOperations) => "summary"
                       case "new"     if item.operations.exists(NewOperations)     => "new"
                     }
        } yield appForm -> mode

    def latestPublishedVersion(sorted: Seq[PublishedVersionSummary]): Option[PublishedVersionSummary] =
      sorted
        .flatMap(v => v.lastModifiedTimeOpt.map(ts => v -> ts))
        .maxByOption { case (v, ts) => (ts, v.version) }
        .map(_._1)
        .orElse(sorted.maxByOption(_.version))

    def extractContentHash(doc: NodeInfo): Option[String] =
      (doc / "details" / "detail")
        .find(_.attValueOpt("path").exists(_.endsWith("/content-hash")))
        .flatMap(_.stringValue.trimAllToOpt)
  }
}
