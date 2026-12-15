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

import org.orbeon.connection.StreamedContent
import org.orbeon.dom.Element
import org.orbeon.dom.saxon.{DocumentWrapper, NodeWrapper}
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.fb.FormBuilderSummarySupport.{PublishedVersionSummary, UsedLibraryRef}
import org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary
import org.orbeon.oxf.fr.persistence.relational.RelationalUtils
import org.orbeon.oxf.fr.persistence.relational.index.Index
import org.orbeon.oxf.fr.{AppForm, DataFormatVersion, FormDefinitionHash, FormRunnerSummary, FormRunnerSupport, Version}
import org.orbeon.oxf.http.{Headers, HttpMethod, StatusCode}
import org.orbeon.oxf.processor.ProcessorUtils
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, TestHttpClient}
import org.orbeon.oxf.util.{ContentTypes, IndentedLogger, StaticXPath, XPath}
import org.orbeon.oxf.xml.XMLConstants.XS_STRING_QNAME
import org.orbeon.oxf.xml.dom.Extensions.*
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.XFormsCrossPlatformSupport
import org.scalatest.funspec.AnyFunSpecLike

import java.net.URI
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util as ju
import scala.util.Success


class PublishedVersionsSummaryTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  private implicit val indentedLogger: IndentedLogger = RelationalUtils.newIndentedLogger

  private val SampleFormUrl = "oxf:/org/orbeon/oxf/fb/template-with-sections-repeats.xhtml"

  private def buildFormDefinitionBytes(app: String, form: String): Array[Byte] = {
    val doc        = org.orbeon.dom.Document(ProcessorUtils.createDocumentFromURL(SampleFormUrl, null).getRootElement.createCopy)
    val docWrapper = new DocumentWrapper(doc, null, XPath.GlobalConfiguration)

    (docWrapper.rootElement descendant "application-name").head.asInstanceOf[NodeWrapper].getUnderlyingNode.asInstanceOf[Element].setText(app)
    (docWrapper.rootElement descendant "form-name")       .head.asInstanceOf[NodeWrapper].getUnderlyingNode.asInstanceOf[Element].setText(form)

    doc.getRootElement.serializeToString().getBytes(StandardCharsets.UTF_8)
  }

  private def saveInFormBuilder(documentId: String, formBytes: Array[Byte], attributes: Map[String, AnyRef]): Unit = {
    val (_, response, _, _) =
      TestHttpClient.connect(
        url        = s"/fr/service/persistence/crud/orbeon/builder/data/$documentId/data.xml",
        method     = HttpMethod.PUT,
        headers    = Map(
          Headers.ContentType                 -> List(ContentTypes.XmlContentType),
          Version.OrbeonFormDefinitionVersion -> List("1")
        ),
        content    = Some(StreamedContent.fromBytes(formBytes, Some(ContentTypes.XmlContentType))),
        attributes = attributes
      )
    try {
      assert(response.statusCode == StatusCode.Created || response.statusCode == StatusCode.NoContent)
    } finally {
      response.disconnect()
    }
  }

  private def publishFormDefinition(
    documentId: String,
    formBytes : Array[Byte],
    version   : String,
    available : Boolean,
    attributes: Map[String, AnyRef]
  ): Unit = {
    val (_, response, _, _) =
      TestHttpClient.connect(
        url        = s"/fr/service/publish?document-id=$documentId&form-definition-version=$version&available=$available",
        method     = HttpMethod.POST,
        headers    = Map(Headers.ContentType -> List(ContentTypes.XmlContentType)),
        content    = Some(StreamedContent.fromBytes(formBytes, Some(ContentTypes.XmlContentType))),
        attributes = attributes
      )
    try {
      assert(response.statusCode == StatusCode.Ok)
    } finally {
      response.disconnect()
    }
  }

  describe("FormBuilderSummarySupport") {

    it("must format unpublished, available, and unavailable version pills with accessible text, timestamps, popover title, and escaped tooltips") {
      val unpublishedHtml =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions          = Nil,
          popoverTitle      = "Published versions",
          notPublishedLabel = """Not "published" <yet>""",
          pillTooltipPrefix = "Published version",
          availableLabel    = "Available",
          unavailableLabel  = "Unavailable"
        )
      assert(
        unpublishedHtml ==
          """<span class="fr-version-empty" title="Not &quot;published&quot; &lt;yet&gt;"><span aria-hidden="true">—</span><span class="visually-hidden">Not "published" &lt;yet&gt;</span></span>"""
      )

      val ts1 = Instant.parse("2026-11-22T15:30:00Z")
      // Unsorted input (v2 unavailable without timestamp, v1 available with timestamp) must render sorted ascending (v1 then v2)
      val multiHtml =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions          = List(
            PublishedVersionSummary(version = 2, available = false),
            PublishedVersionSummary(version = 1, available = true, lastModifiedTimeOpt = Some(ts1))
          ),
          popoverTitle      = """Published "versions" & status""",
          notPublishedLabel = "Not published",
          pillTooltipPrefix = """Published "v" & #""",
          availableLabel    = "Available",
          unavailableLabel  = "Unavailable <Draft>",
          formatInstant     = _ => "Nov 22, 2026, 3:30 PM"
        )

      assert(multiHtml.startsWith("""<span class="fr-status-pills"><span class="visually-hidden fr-pills-popover-title">Published "versions" &amp; status</span>"""))
      val v1Pos = multiHtml.indexOf(">v1<")
      val v2Pos = multiHtml.indexOf(">v2<")
      assert(v1Pos > 0 && v2Pos > v1Pos)
      assert(multiHtml.contains("""class="fr-table-pill fr-version-badge fr-pill-success""""))
      assert(multiHtml.contains("""class="fr-table-pill fr-version-badge fr-pill-muted fr-pill-unavailable""""))
      assert(multiHtml.contains("""title="Published &quot;v&quot; &amp; # 1 — Available (Nov 22, 2026, 3:30 PM)""""))
      assert(multiHtml.contains("""title="Published &quot;v&quot; &amp; # 2 — Unavailable &lt;Draft&gt;""""))
      assert(multiHtml.contains("""<span class="visually-hidden"> (Available)</span>"""))
      assert(multiHtml.contains("""<span class="visually-hidden"> (Unavailable &lt;Draft&gt;)</span>"""))
      assert(! multiHtml.contains("fr-pills-trailing-badge"))
    }

    it("must render clickable version pill links according to oxf.fr.home.table.link-to, operations, availability, and library exclusion") {
      val metadataXml =
        <forms>
          <form operations="admin *">
            <application-name>acme corp</application-name>
            <form-name>order form</form-name>
            <form-version>1</form-version>
            <available>true</available>
          </form>
          <form operations="admin create">
            <application-name>acme corp</application-name>
            <form-name>order form</form-name>
            <form-version>2</form-version>
            <available>true</available>
          </form>
          <form operations="admin">
            <application-name>acme corp</application-name>
            <form-name>order form</form-name>
            <form-version>3</form-version>
            <available>true</available>
          </form>
          <form operations="admin *">
            <application-name>acme corp</application-name>
            <form-name>order form</form-name>
            <form-version>4</form-version>
            <available>false</available>
          </form>
          <form operations="admin *">
            <application-name>acme corp</application-name>
            <form-name>library</form-name>
            <form-version>1</form-version>
            <available>true</available>
          </form>
        </forms>

      val parsed = FormBuilderSummarySupport.parseFormsMetadataXml(elemToDocumentInfo(metadataXml))
      val orderAppForm = AppForm("acme corp", "order form")
      val orderVersions = parsed(orderAppForm)
      assert(orderVersions.map(v => v.version -> v.operations) == List(
        1 -> Set("admin", "*"),
        2 -> Set("admin", "create"),
        3 -> Set("admin"),
        4 -> Set("admin", "*")
      ))

      // Default `summary new`: v1 -> summary, v2 -> new, v3 (admin only) -> span, v4 (unavailable) -> span
      val defaultHtml =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions          = orderVersions,
          appFormOpt        = Some(orderAppForm),
          linkToTokens      = List("summary", "new"),
          popoverTitle      = "Published versions",
          notPublishedLabel = "Not published",
          pillTooltipPrefix = "Published version",
          openSummaryLabel  = "Open Summary",
          openNewLabel      = "Open New",
          availableLabel    = "Available",
          unavailableLabel  = "Unavailable"
        )
      assert(defaultHtml.contains("""<a class="fr-table-pill fr-version-badge fr-pill-success" href="/fr/acme%20corp/order%20form/summary?form-version=1" title="Published version 1 — Available — Open Summary">v1<span class="visually-hidden"> (Available, Open Summary)</span></a>"""))
      assert(defaultHtml.contains("""<a class="fr-table-pill fr-version-badge fr-pill-success" href="/fr/acme%20corp/order%20form/new?form-version=2" title="Published version 2 — Available — Open New">v2<span class="visually-hidden"> (Available, Open New)</span></a>"""))
      assert(defaultHtml.contains("""<span class="fr-table-pill fr-version-badge fr-pill-success" title="Published version 3 — Available">v3<span class="visually-hidden"> (Available)</span></span>"""))
      assert(defaultHtml.contains("""<span class="fr-table-pill fr-version-badge fr-pill-muted fr-pill-unavailable" title="Published version 4 — Unavailable">v4<span class="visually-hidden"> (Unavailable)</span></span>"""))

      // Reversed `new summary`: v1 -> new (has `*`), v2 -> new, v3 -> span
      val newFirstHtml =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions          = orderVersions,
          appFormOpt        = Some(orderAppForm),
          linkToTokens      = List("new", "summary"),
          popoverTitle      = "Published versions",
          notPublishedLabel = "Not published",
          pillTooltipPrefix = "Published version",
          availableLabel    = "Available",
          unavailableLabel  = "Unavailable"
        )
      assert(newFirstHtml.contains("""href="/fr/acme%20corp/order%20form/new?form-version=1""""))
      assert(newFirstHtml.contains("""href="/fr/acme%20corp/order%20form/new?form-version=2""""))

      // `summary` only: v2 (create only) is not linked
      val summaryOnlyHtml =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions          = orderVersions,
          appFormOpt        = Some(orderAppForm),
          linkToTokens      = List("summary"),
          popoverTitle      = "Published versions",
          notPublishedLabel = "Not published",
          pillTooltipPrefix = "Published version",
          availableLabel    = "Available",
          unavailableLabel  = "Unavailable"
        )
      assert(summaryOnlyHtml.contains("""href="/fr/acme%20corp/order%20form/summary?form-version=1""""))
      assert(! summaryOnlyHtml.contains("form-version=2"))

      // Empty `linkToTokens`: no links rendered
      val noLinksHtml =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions          = orderVersions,
          appFormOpt        = Some(orderAppForm),
          linkToTokens      = Nil,
          popoverTitle      = "Published versions",
          notPublishedLabel = "Not published",
          pillTooltipPrefix = "Published version",
          availableLabel    = "Available",
          unavailableLabel  = "Unavailable"
        )
      assert(! noLinksHtml.contains("<a "))

      // Library form: never linked even when available and operations include `*`
      val libAppForm = AppForm("acme corp", "library")
      val libHtml =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions          = parsed(libAppForm),
          appFormOpt        = Some(libAppForm),
          linkToTokens      = List("summary", "new"),
          popoverTitle      = "Published versions",
          notPublishedLabel = "Not published",
          pillTooltipPrefix = "Published version",
          availableLabel    = "Available",
          unavailableLabel  = "Unavailable"
        )
      assert(! libHtml.contains("<a "))
      assert(libHtml.contains("""<span class="fr-table-pill fr-version-badge fr-pill-success" title="Published version 1 — Available">v1<span class="visually-hidden"> (Available)</span></span>"""))
    }

    it("must render the Modified trailing badge only when Form Builder last-modified is newer than max(published last-modified)") {
      val mon = Instant.parse("2026-11-23T10:00:00Z")
      val tue = Instant.parse("2026-11-24T10:00:00Z")
      val wed = Instant.parse("2026-11-25T10:00:00Z")
      val thu = Instant.parse("2026-11-26T10:00:00Z")

      val fmt: Instant => String = {
        case `mon` => "Mon"
        case `tue` => "Tue"
        case `wed` => "Wed"
        case `thu` => "Thu"
        case other => other.toString
      }

      // Case 1: v1 overwritten on Wed after v2 published on Tue; FB saved on Wed -> not modified (max published time is Wed)
      val notModifiedAfterV1Overwrite =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions          = List(
            PublishedVersionSummary(version = 1, available = true,  lastModifiedTimeOpt = Some(wed)),
            PublishedVersionSummary(version = 2, available = false, lastModifiedTimeOpt = Some(tue))
          ),
          fbLastModifiedOpt = Some(wed),
          popoverTitle      = "Published versions",
          notPublishedLabel = "Not published",
          pillTooltipPrefix = "Published version",
          availableLabel    = "Available",
          unavailableLabel  = "Unavailable",
          formatInstant     = fmt
        )
      assert(! notModifiedAfterV1Overwrite.contains("fr-pills-trailing-badge"))

      // Case 2: FB saved on Thu (> Wed max published time on v1) -> renders trailing Modified badge outside `.fr-status-pills`, citing v1
      val modifiedHtml =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions                  = List(
            PublishedVersionSummary(version = 1, available = true,  lastModifiedTimeOpt = Some(wed)),
            PublishedVersionSummary(version = 2, available = false, lastModifiedTimeOpt = Some(tue))
          ),
          fbLastModifiedOpt         = Some(thu),
          hasDuplicateAppFormOnPage = true,
          popoverTitle              = "Published versions",
          notPublishedLabel         = "Not published",
          pillTooltipPrefix         = "Published version",
          modifiedLabel             = "Modified",
          modifiedTooltipTemplate   = "Saved in Form Builder ({0}) after latest publish of v{1} ({2})",
          modifiedMultipleNote      = "Multiple Form Builder forms share this application and form name.",
          availableLabel            = "Available",
          unavailableLabel          = "Unavailable",
          formatInstant             = fmt
        )

      val pillsCloseIdx = modifiedHtml.indexOf("</span><span class=\"fr-table-pill fr-pill-warning fr-pills-trailing-badge\"")
      assert(pillsCloseIdx > 0)
      assert(
        modifiedHtml.contains(
          """<span class="fr-table-pill fr-pill-warning fr-pills-trailing-badge" title="Saved in Form Builder (Thu) after latest publish of v1 (Wed) Multiple Form Builder forms share this application and form name.">Modified</span>"""
        )
      )

      // Case 3: countDistinctDocumentsForAppForm ignores saved+draft rows sharing the same `@name`, counts distinct `@name`s
      val docsXml =
        <documents>
          <document name="doc-a" draft="false"><details><detail>acme</detail><detail>order</detail></details></document>
          <document name="doc-a" draft="true" ><details><detail>acme</detail><detail>order</detail></details></document>
          <document name="doc-b" draft="false"><details><detail>acme</detail><detail>order</detail></details></document>
          <document name="doc-c" draft="false"><details><detail>acme</detail><detail>single</detail></details></document>
        </documents>
      val docNodes = (elemToDocumentInfo(docsXml).rootElement / "document").toList
      assert(FormBuilderSummarySupport.countDistinctDocumentsForAppForm(docNodes, AppForm("acme", "order"))  == 2)
      assert(FormBuilderSummarySupport.countDistinctDocumentsForAppForm(docNodes, AppForm("acme", "single")) == 1)
    }

    it("must distinguish Tier 2 UpToDate, Modified (same source), and Diverged (different source / matches older) from content-hash and source-document-id") {
      val mon = Instant.parse("2026-11-23T10:00:00Z")
      val tue = Instant.parse("2026-11-24T10:00:00Z")
      val wed = Instant.parse("2026-11-25T10:00:00Z")
      val fmt: Instant => String = {
        case `mon` => "Mon"
        case `tue` => "Tue"
        case `wed` => "Wed"
        case other => other.toString
      }

      // 1. Exact content-hash match -> NO badge, even if FB last-modified is newer (e.g. no-op save)
      val upToDateHtml =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions          = List(PublishedVersionSummary(1, available = true, Some(mon), Some("doc-1"), Some("hash-a"))),
          fbDocIdOpt        = Some("doc-1"),
          fbLastModifiedOpt = Some(wed),
          fbContentHashOpt  = Some("hash-a"),
          popoverTitle      = "Published versions",
          notPublishedLabel = "Not published",
          pillTooltipPrefix = "Published version",
          availableLabel    = "Available",
          unavailableLabel  = "Unavailable",
          formatInstant     = fmt
        )
      assert(! upToDateHtml.contains("fr-pills-trailing-badge"))

      // 2. Different hash, same `source-document-id` -> `Modified` (warning), even if pub timestamp is newer (e.g. Admin availability toggle)
      val modifiedTier2Html =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions          = List(PublishedVersionSummary(2, available = false, Some(wed), Some("doc-1"), Some("hash-a"))),
          fbDocIdOpt        = Some("doc-1"),
          fbLastModifiedOpt = Some(mon),
          fbContentHashOpt  = Some("hash-b"),
          popoverTitle      = "Published versions",
          notPublishedLabel = "Not published",
          pillTooltipPrefix = "Published version",
          availableLabel    = "Available",
          unavailableLabel  = "Unavailable",
          formatInstant     = fmt
        )
      assert(modifiedTier2Html.contains("""<span class="fr-table-pill fr-pill-warning fr-pills-trailing-badge" title="Form Builder has unpublished changes compared to v2 (Wed).">Modified</span>"""))

      // 3. Different hash, different `source-document-id`, matches no published version -> `Diverged` (info)
      val divergedHtml =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions          = List(PublishedVersionSummary(1, available = true, Some(tue), Some("doc-other"), Some("hash-a"))),
          fbDocIdOpt        = Some("doc-1"),
          fbLastModifiedOpt = Some(mon),
          fbContentHashOpt  = Some("hash-b"),
          popoverTitle      = "Published versions",
          notPublishedLabel = "Not published",
          pillTooltipPrefix = "Published version",
          availableLabel    = "Available",
          unavailableLabel  = "Unavailable",
          formatInstant     = fmt
        )
      assert(divergedHtml.contains("""<span class="fr-table-pill fr-pill-info fr-pills-trailing-badge" title="Differs from latest published v1, which was published from another source.">Diverged</span>"""))

      // 4. Matches older v1, differs from latest v2 published from another source -> `Diverged` citing both v1 and v2
      val divergedMatchesOlderHtml =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions          = List(
            PublishedVersionSummary(1, available = true, Some(mon), Some("doc-1"),     Some("hash-v1")),
            PublishedVersionSummary(2, available = true, Some(tue), Some("doc-other"), Some("hash-v2"))
          ),
          fbDocIdOpt        = Some("doc-1"),
          fbLastModifiedOpt = Some(mon),
          fbContentHashOpt  = Some("hash-v1"),
          popoverTitle      = "Published versions",
          notPublishedLabel = "Not published",
          pillTooltipPrefix = "Published version",
          availableLabel    = "Available",
          unavailableLabel  = "Unavailable",
          formatInstant     = fmt
        )
      assert(divergedMatchesOlderHtml.contains("""<span class="fr-table-pill fr-pill-info fr-pills-trailing-badge" title="Matches v1, but differs from latest published v2 (published from another source).">Diverged</span>"""))
    }

    it("must detect stale used section libraries via `@content-hash` on `<library-versions>/*` without flagging unused libraries") {
      val mon = Instant.parse("2026-11-23T10:00:00Z")
      val tue = Instant.parse("2026-11-24T10:00:00Z")
      val fmt: Instant => String = ts => if (ts == mon) "Mon" else "Tue"

      val metadataXml =
        elemToDocumentInfo(
          <forms search-total="3">
            <form operations="*">
              <application-name>acme</application-name>
              <form-name>uses-lib</form-name>
              <form-version>2</form-version>
              <last-modified-time>{tue.toString}</last-modified-time>
              <available>true</available>
              <source-document-id>doc-1</source-document-id>
              <content-hash>form-hash-1</content-hash>
              <library-versions>
                <orbeon>1</orbeon>
                <app content-hash="lib-hash-old">1</app>
              </library-versions>
            </form>
            <form operations="*">
              <application-name>orbeon</application-name>
              <form-name>library</form-name>
              <form-version>1</form-version>
              <last-modified-time>{tue.toString}</last-modified-time>
              <available>true</available>
              <content-hash>orbeon-lib-hash-new</content-hash>
            </form>
            <form operations="*">
              <application-name>acme</application-name>
              <form-name>library</form-name>
              <form-version>1</form-version>
              <last-modified-time>{tue.toString}</last-modified-time>
              <available>true</available>
              <content-hash>lib-hash-new</content-hash>
            </form>
          </forms>
        )

      val parsed = FormBuilderSummarySupport.parseFormsMetadataXml(metadataXml)
      val formVersions = parsed(AppForm("acme", "uses-lib"))
      // Only `<app content-hash="...">1</app>` is recorded as a used library; `<orbeon>1</orbeon>` without `@content-hash` is ignored
      assert(formVersions.head.usedLibraries == List(UsedLibraryRef("app", 1, "lib-hash-old")))

      assert(
        FormBuilderSummarySupport.withLibraryAppForms(Set(AppForm("acme", "uses-lib"))) ==
          Set(AppForm("acme", "uses-lib"), AppForm("_", "library"), AppForm("orbeon", "library"), AppForm("acme", "library"))
      )

      val staleLibraries = FormBuilderSummarySupport.findStaleLibraries("acme", formVersions, parsed)
      assert(staleLibraries == List("acme/library v1"))

      // Form content matches (`form-hash-1`), but used library was updated under same version -> `Library updated` (info pill)
      val libraryUpdatedHtml =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions          = formVersions,
          fbDocIdOpt        = Some("doc-1"),
          fbLastModifiedOpt = Some(mon),
          fbContentHashOpt  = Some("form-hash-1"),
          staleLibraries    = staleLibraries,
          popoverTitle      = "Published versions",
          notPublishedLabel = "Not published",
          pillTooltipPrefix = "Published version",
          availableLabel    = "Available",
          unavailableLabel  = "Unavailable",
          formatInstant     = fmt
        )
      assert(libraryUpdatedHtml.contains("""<span class="fr-table-pill fr-pill-info fr-pills-trailing-badge" title="Section library acme/library v1 was updated after v2 was published. Republish to apply changes.">Library updated</span>"""))

      // When the form itself also has unpublished edits, `Modified` takes precedence (no duplicate trailing badge)
      val modifiedAndStaleHtml =
        FormBuilderSummarySupport.formatPublishedVersionsHtml(
          versions          = formVersions,
          fbDocIdOpt        = Some("doc-1"),
          fbLastModifiedOpt = Some(mon),
          fbContentHashOpt  = Some("form-hash-edited"),
          staleLibraries    = staleLibraries,
          popoverTitle      = "Published versions",
          notPublishedLabel = "Not published",
          pillTooltipPrefix = "Published version",
          availableLabel    = "Available",
          unavailableLabel  = "Unavailable",
          formatInstant     = fmt
        )
      assert(modifiedAndStaleHtml.contains(">Modified<"))
      assert(! modifiedAndStaleHtml.contains("Library updated"))

      // When the library hash matches, no stale library is reported
      val upToDateMap =
        parsed.updated(
          AppForm("acme", "library"),
          List(PublishedVersionSummary(1, available = true, Some(tue), None, Some("lib-hash-old")))
        )
      assert(FormBuilderSummarySupport.findStaleLibraries("acme", formVersions, upToDateMap).isEmpty)
    }

    it("must extract distinct (app, form) pairs and cache batched metadata lookups per HTTP request") {
      val docsXml =
        <documents>
          <document name="doc-1">
            <details>
              <detail path="xh:head/xf:model[@id = 'fr-form-model']/xf:instance[@id = 'fr-form-metadata']/*/application-name">acme</detail>
              <detail path="xh:head/xf:model[@id = 'fr-form-model']/xf:instance[@id = 'fr-form-metadata']/*/form-name">order</detail>
            </details>
          </document>
          <document name="doc-2">
            <details>
              <detail>acme</detail>
              <detail>library</detail>
            </details>
          </document>
          <document name="doc-3">
            <details>
              <detail>acme</detail>
              <detail>order</detail>
            </details>
          </document>
        </documents>

      val docNodes = (elemToDocumentInfo(docsXml).rootElement / "document").toList
      val extracted = FormBuilderSummarySupport.extractPageAppForms(docNodes)
      assert(extracted == Set(AppForm("acme", "order"), AppForm("acme", "library")))

      val v1LastModified = Instant.parse("2026-11-20T10:15:00Z")
      val v2LastModified = Instant.parse("2026-11-22T18:45:00Z")

      val sampleMetadataResponse =
        elemToDocumentInfo(
          <forms search-total="3">
            <form operations="*">
              <application-name>acme</application-name>
              <form-name>order</form-name>
              <form-version>2</form-version>
              <last-modified-time>{v2LastModified.toString}</last-modified-time>
              <available>false</available>
              <source-document-id>doc-1</source-document-id>
              <content-hash>hash-v2</content-hash>
            </form>
            <form operations="*">
              <application-name>acme</application-name>
              <form-name>order</form-name>
              <form-version>1</form-version>
              <last-modified-time>{v1LastModified.toString}</last-modified-time>
              <available>true</available>
              <source-document-id>doc-1</source-document-id>
              <content-hash>hash-v1</content-hash>
            </form>
            <form operations="">
              <application-name>acme</application-name>
              <form-name>remote-only</form-name>
              <form-version>1</form-version>
              <remote-server url="https://remote.example.org"><available>true</available></remote-server>
            </form>
          </forms>
        )

      var fetchCount = 0
      val requestAtts = new ju.HashMap[String, AnyRef]()

      val r1 =
        FormBuilderSummarySupport.resolveVersionsForPage(
          appForms             = extracted,
          requestAttributesOpt = Some(requestAtts),
          fetchMetadata        = _ => { fetchCount += 1; Success(sampleMetadataResponse) }
        )
      val r2 =
        FormBuilderSummarySupport.resolveVersionsForPage(
          appForms             = extracted,
          requestAttributesOpt = Some(requestAtts),
          fetchMetadata        = _ => { fetchCount += 1; Success(sampleMetadataResponse) }
        )

      assert(fetchCount == 1)
      assert(r1 == r2)
      assert(r1.get(AppForm("acme", "order")).contains(List(
        PublishedVersionSummary(1, available = true,  lastModifiedTimeOpt = Some(v1LastModified), sourceDocumentIdOpt = Some("doc-1"), contentHashOpt = Some("hash-v1"), operations = Set("*")),
        PublishedVersionSummary(2, available = false, lastModifiedTimeOpt = Some(v2LastModified), sourceDocumentIdOpt = Some("doc-1"), contentHashOpt = Some("hash-v2"), operations = Set("*"))
      )))
      assert(! r1.contains(AppForm("acme", "remote-only")))
      assert(! r1.contains(AppForm("acme", "library")))
    }

    it("must place the non-sortable Version column right after Form Name in Form Builder's Summary dynamic form") {
      val builderFormDoc =
        XFormsCrossPlatformSupport.readTinyTreeFromUrl(
          URI.create("oxf:/forms/orbeon/builder/form/form.xhtml"),
          handleXInclude = true
        )
      val builderResourcesDoc =
        XFormsCrossPlatformSupport.readTinyTreeFromUrl(
          URI.create("oxf:/forms/orbeon/builder/form/resources.xml"),
          handleXInclude = true
        )
      val summaryViewDoc =
        XFormsCrossPlatformSupport.readTinyTreeFromUrl(
          URI.create("oxf:/apps/fr/summary/view.xhtml"),
          handleXInclude = false
        )
      val templateNode =
        (summaryViewDoc.rootElement descendant "*:instance")
          .find(_.id == "fr-dynamic-instance-template")
          .flatMap(_.firstChildOpt(*))
          .get

      // `published-version` must NOT be indexed in `orbeon_i_control_text`
      val searchable =
        Index.searchableValues(
          formDoc                      = builderFormDoc,
          appForm                      = AppForm.FormBuilder,
          searchVersionOpt             = None,
          databaseDataFormatVersion    = DataFormatVersion.V20191,
          providedResourcesRootElemOpt = Some(builderResourcesDoc.rootElement)
        )
      assert(! searchable.controls.map(_.name).contains("published-version"))

      // `thumbnail` must remain indexed, but not shown on the Form Builder Summary page
      val thumbnailControl = searchable.controls.find(_.name == "thumbnail").get
      assert(! thumbnailControl.summarySettings.show)
      assert(! thumbnailControl.summarySettings.search)

      val builtDynamic =
        FormRunnerSummary.buildSummaryDynamicFormImpl(
          formDoc                   = builderFormDoc,
          templateNode              = templateNode,
          appForm                   = AppForm.FormBuilder,
          databaseDataFormatVersion = DataFormatVersion.V20191,
          resourcesRootElemOpt      = Some(builderResourcesDoc.rootElement),
          functionLibrary           = FormRunnerFunctionLibrary
        )

      val domRoot = StaticXPath.tinyTreeToOrbeonDom(builtDynamic).getRootElement
      val sortableThs =
        domRoot.descendantElementIterator(includeSelf = true)
          .filter(_.getName == "sortable-th")
          .filter(_.attributeValue("column") != "{$column}")
          .toList
      val columns =
        sortableThs.map(th => th.attributeValue("column") -> th.attributeValue("sort-supported"))

      assert(columns.map(_._1) == List(
        "xh:head/xf:model[@id = 'fr-form-model']/xf:instance[@id = 'fr-form-metadata']/*/application-name",
        "xh:head/xf:model[@id = 'fr-form-model']/xf:instance[@id = 'fr-form-metadata']/*/form-name",
        "published-version",
        "xh:head/xf:model[@id = 'fr-form-model']/xf:instance[@id = 'fr-form-metadata']/*/title",
        "xh:head/xf:model[@id = 'fr-form-model']/xf:instance[@id = 'fr-form-metadata']/*/description"
      ))
      assert(columns(2)._2 == "false")
      assert(sortableThs(2).attributeValueOpt("hint").contains("$form-resources/published-version/hint"))
    }

    it("must render live published versions (including unavailable and library forms) on `/fr/orbeon/builder/summary` (#1795)") {
      withTempSQLite { _ =>
        val sqliteOverrides =
          propertiesOverride(
            PropertyParams(Map.empty, "oxf.fr.persistence.provider._.library.form",      XS_STRING_QNAME, "sqlite"),
            PropertyParams(Map.empty, "oxf.fr.persistence.provider.orbeon.builder.data", XS_STRING_QNAME, "sqlite")
          )

        val multiDocId = "1795000000000000000000000000000000000002"

        val unpubBytes = buildFormDefinitionBytes("sqlite", "form-unpublished")
        val multiBytes = buildFormDefinitionBytes("sqlite", "form-multi")
        val libBytes   = buildFormDefinitionBytes("sqlite", "library")

        saveInFormBuilder("1795000000000000000000000000000000000001", unpubBytes, sqliteOverrides)
        saveInFormBuilder(multiDocId,                                 multiBytes, sqliteOverrides)
        saveInFormBuilder("1795000000000000000000000000000000000003", libBytes,   sqliteOverrides)

        publishFormDefinition(multiDocId,                                 multiBytes, version = "next", available = true,  sqliteOverrides)
        publishFormDefinition(multiDocId,                                 multiBytes, version = "next", available = false, sqliteOverrides)
        publishFormDefinition("1795000000000000000000000000000000000003", libBytes,   version = "next", available = true,  sqliteOverrides)

        // Re-save `multiDocId` strictly after publishing so it triggers the Tier 1 `Modified` badge, while `library` does not
        Thread.sleep(25L)
        saveInFormBuilder(multiDocId, multiBytes, sqliteOverrides)

        val (_, summaryResponse, _, _) =
          TestHttpClient.connect(
            url        = "/fr/orbeon/builder/summary",
            method     = HttpMethod.GET,
            headers    = Map.empty,
            content    = None,
            attributes = sqliteOverrides
          )

        try {
          assert(summaryResponse.statusCode == StatusCode.Ok)
          val html = useAndClose(summaryResponse.content.stream) { is =>
            new String(is.readAllBytes(), StandardCharsets.UTF_8)
          }

          assert(html.contains("form-unpublished"))
          assert(html.contains("form-multi"))
          assert(html.contains("fr-version-empty"))
          assert(html.contains("Not published"))
          assert(html.contains("""<span class="visually-hidden fr-pills-popover-title">Published versions</span>"""))
          assert(html.contains("Published version 1 — Available"))
          assert(html.contains("Published version 2 — Unavailable"))
          assert(html.contains("""href="/orbeon/fr/sqlite/form-multi/summary?form-version=1""""))
          assert(html.contains("Open Summary"))
          assert(! html.contains("form-multi/summary?form-version=2"))
          assert(! html.contains("form-multi/new?form-version=2"))
          assert(! html.contains("/fr/sqlite/library/summary"))
          assert(! html.contains("/fr/sqlite/library/new"))
          assert(html.contains("fr-th-hint-icon"))
          assert(html.contains("Locally published versions for this application and form name."))
          assert(html.contains("fr-pill-success"))
          assert(html.contains("fr-pill-unavailable"))
          assert(html.contains(">v1<"))
          assert(html.contains(">v2<"))
          // Exactly one row (`form-multi`) should render the trailing `Modified` badge (citing `v2`)
          val badges = """<span[^>]*fr-pills-trailing-badge[^>]*>.*?</span>""".r.findAllIn(html).toList
          assert(badges.size == 1, s"Expected 1 badge, got ${badges.size}: ${badges.mkString(" | ")}")
          assert(html.contains("after latest publish of v2"))
          assert(html.contains(">Modified<"))
          assert(! html.contains("Form Thumbnail"))
          assert(! html.contains("fr-image-attachment-summary-frame"))
        } finally {
          summaryResponse.disconnect()
        }
      }
    }

    it("must detect same-version section library republishes via `@content-hash` on `<library-versions>/*` end-to-end (#1795)") {
      withTempSQLite { connection =>
        val sqliteOverrides =
          propertiesOverride(
            PropertyParams(Map.empty, "oxf.fr.persistence.provider.orbeon.builder.data", XS_STRING_QNAME, "sqlite"),
            PropertyParams(Map.empty, "oxf.fr.persistence.provider.sqlite.*.form",       XS_STRING_QNAME, "sqlite")
          )

        def buildLibraryBytes(labelText: String): Array[Byte] = {
          val xmlStr =
            s"""<xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
               |         xmlns:xf="http://www.w3.org/2002/xforms"
               |         xmlns:xs="http://www.w3.org/2001/XMLSchema"
               |         xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
               |         xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
               |    <xh:head>
               |        <xh:title>Library</xh:title>
               |        <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:custom-mips="fr:persist">
               |            <xf:instance id="fr-form-instance" xxf:index="id">
               |                <form><addr><grid-1><street/></grid-1></addr></form>
               |            </xf:instance>
               |            <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
               |                <xf:bind id="addr-bind" name="addr" ref="addr">
               |                    <xf:bind id="grid-1-bind" name="grid-1" ref="grid-1">
               |                        <xf:bind id="street-bind" name="street" ref="street"/>
               |                    </xf:bind>
               |                </xf:bind>
               |            </xf:bind>
               |            <xf:instance id="fr-form-metadata" xxf:readonly="true">
               |                <metadata>
               |                    <application-name>sqlite</application-name>
               |                    <form-name>library</form-name>
               |                    <title xml:lang="en">Library</title>
               |                    <description xml:lang="en"/>
               |                    <email><templates><template name="default"><headers/><exclude-from-all-control-values/></template></templates><parameters/></email>
               |                </metadata>
               |            </xf:instance>
               |            <xf:instance id="fr-form-attachments"><attachments/></xf:instance>
               |            <xf:instance id="fr-form-resources" xxf:readonly="false">
               |                <resources>
               |                    <resource xml:lang="en">
               |                        <addr><label>Address</label></addr>
               |                        <street><label>$labelText</label><hint/></street>
               |                    </resource>
               |                </resources>
               |            </xf:instance>
               |        </xf:model>
               |    </xh:head>
               |    <xh:body>
               |        <fr:view>
               |            <fr:body>
               |                <fr:section id="addr-section" bind="addr-bind">
               |                    <xf:label ref="$$form-resources/addr/label"/>
               |                    <fr:grid id="grid-1-grid" bind="grid-1-bind">
               |                        <fr:c x="1" y="1" w="12">
               |                            <xf:input id="street-control" bind="street-bind">
               |                                <xf:label ref="$$form-resources/street/label"/>
               |                                <xf:hint ref="$$form-resources/street/hint"/>
               |                                <xf:alert ref="$$fr-resources/detail/labels/alert"/>
               |                            </xf:input>
               |                        </fr:c>
               |                    </fr:grid>
               |                </fr:section>
               |            </fr:body>
               |        </fr:view>
               |    </xh:body>
               |</xh:html>""".stripMargin
          val doc = XFormsCrossPlatformSupport.stringToTinyTree(XPath.GlobalConfiguration, xmlStr, handleXInclude = false, handleLexical = false)
          val hash = FormDefinitionHash.canonicalFormContentHash(doc)
          xmlStr.replace("</metadata>", s"<content-hash>$hash</content-hash></metadata>").getBytes(StandardCharsets.UTF_8)
        }

        def buildConsumingFormBytes(formName: String, useTemplate: Boolean): Array[Byte] = {
          val (instanceXml, bindsXml, sectionXml) =
            if (useTemplate)
              (
                "<form><addr/></form>",
                """<xf:bind id="addr-bind" name="addr" ref="addr"/>""",
                """<fr:section id="addr-section" bind="addr-bind">
                  |    <xf:label ref="$form-resources/addr/label"/>
                  |    <component:addr xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/sqlite/library"/>
                  |</fr:section>""".stripMargin
              )
            else
              (
                "<form><addr><grid-1><street/></grid-1></addr></form>",
                """<xf:bind id="addr-bind" name="addr" ref="addr">
                  |    <xf:bind id="grid-1-bind" name="grid-1" ref="grid-1">
                  |        <xf:bind id="street-bind" name="street" ref="street"/>
                  |    </xf:bind>
                  |</xf:bind>""".stripMargin,
                """<fr:section id="addr-section" bind="addr-bind">
                  |    <xf:label ref="$form-resources/addr/label"/>
                  |    <fr:grid id="grid-1-grid" bind="grid-1-bind">
                  |        <fr:c x="1" y="1" w="12">
                  |            <xf:input id="street-control" bind="street-bind">
                  |                <xf:label ref="$form-resources/street/label"/>
                  |                <xf:hint ref="$form-resources/street/hint"/>
                  |                <xf:alert ref="$fr-resources/detail/labels/alert"/>
                  |            </xf:input>
                  |        </fr:c>
                  |    </fr:grid>
                  |</fr:section>""".stripMargin
              )

          // Note: for `useTemplate`, omit `<app>1</app>` inside `<library-versions/>` to simulate `fb-publish-submission` pruning v1;
          // for `!useTemplate`, keep `<app>1</app>` to verify unused libraries do NOT get `@content-hash`.
          val libVersionsXml =
            if (useTemplate) "<library-versions/>" else "<library-versions><app>1</app></library-versions>"

          val xmlStr =
            s"""<xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
               |         xmlns:xf="http://www.w3.org/2002/xforms"
               |         xmlns:xs="http://www.w3.org/2001/XMLSchema"
               |         xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
               |         xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
               |    <xh:head>
               |        <xh:title>$formName</xh:title>
               |        <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:custom-mips="fr:persist">
               |            <xf:instance id="fr-form-instance" xxf:index="id">
               |                $instanceXml
               |            </xf:instance>
               |            <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
               |                $bindsXml
               |            </xf:bind>
               |            <xf:instance id="fr-form-metadata" xxf:readonly="true">
               |                <metadata>
               |                    <application-name>sqlite</application-name>
               |                    <form-name>$formName</form-name>
               |                    <title xml:lang="en">$formName</title>
               |                    <description xml:lang="en"/>
               |                    $libVersionsXml
               |                    <email><templates><template name="default"><headers/><exclude-from-all-control-values/></template></templates><parameters/></email>
               |                </metadata>
               |            </xf:instance>
               |            <xf:instance id="fr-form-attachments"><attachments/></xf:instance>
               |            <xf:instance id="fr-form-resources" xxf:readonly="false">
               |                <resources>
               |                    <resource xml:lang="en">
               |                        <addr><label>Address</label></addr>
               |                        <street><label>Street</label><hint/></street>
               |                    </resource>
               |                </resources>
               |            </xf:instance>
               |        </xf:model>
               |    </xh:head>
               |    <xh:body>
               |        <fr:view>
               |            <fr:body>
               |                $sectionXml
               |            </fr:body>
               |        </fr:view>
               |    </xh:body>
               |</xh:html>""".stripMargin
          val doc = XFormsCrossPlatformSupport.stringToTinyTree(XPath.GlobalConfiguration, xmlStr, handleXInclude = false, handleLexical = false)
          val hash = FormDefinitionHash.canonicalFormContentHash(doc)
          xmlStr.replace("</metadata>", s"<content-hash>$hash</content-hash></metadata>").getBytes(StandardCharsets.UTF_8)
        }

        def fetchSummaryHtml(): String = {
          val (_, resp, _, _) =
            TestHttpClient.connect(
              url        = "/fr/orbeon/builder/summary",
              method     = HttpMethod.GET,
              headers    = Map.empty,
              content    = None,
              attributes = sqliteOverrides
            )
          try {
            assert(resp.statusCode == StatusCode.Ok)
            useAndClose(resp.content.stream)(is => new String(is.readAllBytes(), StandardCharsets.UTF_8))
          } finally {
            resp.disconnect()
          }
        }

        def readFormMetadata(formName: String): String =
          useAndClose(
            connection.prepareStatement(
              "SELECT form_metadata FROM orbeon_form_definition WHERE app = 'sqlite' AND form = ? ORDER BY last_modified_time DESC LIMIT 1"
            )
          ) { ps =>
            ps.setString(1, formName)
            useAndClose(ps.executeQuery()) { rs =>
              assert(rs.next())
              rs.getString(1)
            }
          }

        val libDocId   = "1795400000000000000000000000000000000001"
        val usesDocId  = "1795400000000000000000000000000000000002"
        val noTplDocId = "1795400000000000000000000000000000000003"

        val libV1Bytes   = buildLibraryBytes("Street")
        val usesBytes    = buildConsumingFormBytes("uses-template", useTemplate = true)
        val noTplBytes   = buildConsumingFormBytes("no-template",   useTemplate = false)

        // 1. Save & publish library v1, then save & publish both forms
        saveInFormBuilder(libDocId,   libV1Bytes, sqliteOverrides)
        publishFormDefinition(libDocId, libV1Bytes, version = "1", available = true, sqliteOverrides)

        saveInFormBuilder(usesDocId,  usesBytes,  sqliteOverrides)
        saveInFormBuilder(noTplDocId, noTplBytes, sqliteOverrides)
        publishFormDefinition(usesDocId,  usesBytes,  version = "1", available = true, sqliteOverrides)
        publishFormDefinition(noTplDocId, noTplBytes, version = "1", available = true, sqliteOverrides)

        val usesMeta  = readFormMetadata("uses-template")
        val noTplMeta = readFormMetadata("no-template")
        assert(usesMeta.contains("<library-versions>"))
        assert(usesMeta.contains("""<app content-hash=""""))
        assert(! noTplMeta.contains("""content-hash=""""))

        // Initially everything is up to date -> 0 trailing badges
        val initialHtml = fetchSummaryHtml()
        assert(initialHtml.contains("uses-template"))
        assert(initialHtml.contains("no-template"))
        assert(! initialHtml.contains("fr-pills-trailing-badge"))

        // 2. Edit & republish `sqlite/library` under the SAME version `1`
        Thread.sleep(25L)
        val libV1UpdatedBytes = buildLibraryBytes("Street Address")
        saveInFormBuilder(libDocId, libV1UpdatedBytes, sqliteOverrides)
        publishFormDefinition(libDocId, libV1UpdatedBytes, version = "1", available = true, sqliteOverrides)

        // Now ONLY `uses-template` shows `Library updated` (`.fr-pill-info`); `no-template` has no badge
        val afterLibUpdateHtml = fetchSummaryHtml()
        val badgesAfterLibUpdate = """<span[^>]*fr-pills-trailing-badge[^>]*>.*?</span>""".r.findAllIn(afterLibUpdateHtml).toList
        assert(badgesAfterLibUpdate.size == 1, s"Expected 1 badge, got ${badgesAfterLibUpdate.size}: ${badgesAfterLibUpdate.mkString(" | ")}")
        assert(badgesAfterLibUpdate.head.contains("fr-pill-info"))
        assert(badgesAfterLibUpdate.head.contains("Section library sqlite/library v1 was updated after v1 was published. Republish to apply changes."))
        assert(badgesAfterLibUpdate.head.contains(">Library updated<"))

        // 3. `/fr/admin` availability toggle (`upgrade-form-definition=false`) must preserve the old `@content-hash` so `Library updated` remains
        Thread.sleep(25L)
        val (_, getPubResp, _, _) =
          TestHttpClient.connect(
            url        = "/fr/service/persistence/crud/sqlite/uses-template/form/form.xhtml",
            method     = HttpMethod.GET,
            headers    = Map(Version.OrbeonFormDefinitionVersion -> List("1")),
            content    = None,
            attributes = sqliteOverrides
          )
        val pubUsesBytes =
          try {
            assert(getPubResp.statusCode == StatusCode.Ok)
            useAndClose(getPubResp.content.stream)(_.readAllBytes())
          } finally {
            getPubResp.disconnect()
          }

        val (_, adminToggleResp, _, _) =
          TestHttpClient.connect(
            url        = "/fr/service/publish?document-id=&form-definition-version=1&available=false&upgrade-form-definition=false",
            method     = HttpMethod.POST,
            headers    = Map(Headers.ContentType -> List(ContentTypes.XmlContentType)),
            content    = Some(StreamedContent.fromBytes(pubUsesBytes, Some(ContentTypes.XmlContentType))),
            attributes = sqliteOverrides
          )
        try {
          assert(adminToggleResp.statusCode == StatusCode.Ok)
        } finally {
          adminToggleResp.disconnect()
        }

        val afterToggleHtml = fetchSummaryHtml()
        assert(afterToggleHtml.contains(">Library updated<"))

        // 4. Republish `uses-template` (`upgrade-form-definition=true`) -> updates `@content-hash` and clears `Library updated`
        Thread.sleep(25L)
        publishFormDefinition(usesDocId, usesBytes, version = "1", available = true, sqliteOverrides)

        val afterRepublishHtml = fetchSummaryHtml()
        assert(! afterRepublishHtml.contains("fr-pills-trailing-badge"))
      }
    }
  }
}
