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
package org.orbeon.oxf.fr

import org.orbeon.oxf.fr.persistence.relational.form.adt.*
import org.orbeon.oxf.test.ResourceManagerSupport
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import java.time.Instant
import scala.collection.immutable.ListMap


class LandingFormsUnionTest
  extends ResourceManagerSupport
     with AnyFunSpecLike {

  private def publishedForm(
    app             : String,
    form            : String,
    version         : Int            = 1,
    titleEn         : String,
    lastModified    : String,
    ops             : List[String]   = List("create", "list"),
    sourceDocumentId: Option[String] = None,
    contentHash     : Option[String] = None
  ): Form =
    Form(
      appForm = AppForm(app, form),
      version = FormDefinitionVersion.Specific(version),
      localMetadataOpt = Some(
        FormMetadata(
          lastModifiedTime    = Instant.parse(lastModified),
          lastModifiedByOpt   = Some("alice"),
          created             = Some(Instant.parse(lastModified)),
          title               = ListMap("en" -> titleEn),
          available           = true,
          permissionsOpt      = None,
          operations          = OperationsList(ops),
          sourceDocumentIdOpt = sourceDocumentId,
          contentHashOpt      = contentHash
        )
      ),
      remoteMetadata = Map.empty
    )

  private def inProgressForm(
    docId       : String,
    app         : String,
    form        : String,
    title       : String,
    lastModified: String,
    contentHash : Option[String] = None,
    canEdit     : Boolean        = true,
    canView     : Boolean        = true
  ): InProgressFormSummary =
    InProgressFormSummary(
      documentId        = docId,
      app               = app,
      form              = form,
      titleOpt          = Some(title),
      createdTimeOpt    = Some(Instant.parse(lastModified)),
      lastModifiedTime  = Instant.parse(lastModified),
      lastModifiedByOpt = Some("bob"),
      contentHashOpt    = contentHash,
      editHrefOpt       = Option.when(canEdit)(s"/fr/orbeon/builder/edit/$docId"),
      viewHrefOpt       = Option.when(canView)(s"/fr/orbeon/builder/view/$docId")
    )

  private val SortByLastModifiedDesc = SortQuery(Metadata.LastModified, None, LocalRemoteOrCombinator.Local, OrderDirection.Descending)
  private val SortByTitleAsc         = SortQuery(Metadata.Title,        None, LocalRemoteOrCombinator.Local, OrderDirection.Ascending)

  describe("LandingFormsUnion.mergeAndPaginate") {

    it("merges exact source-document-id matches, detects Modified via hash/timestamp, and keeps unpublished & diverged forms") {
      val published = List(
        publishedForm("acme", "order",   titleEn = "Order",   lastModified = "2026-01-05T10:00:00Z", sourceDocumentId = Some("doc-order"),   contentHash = Some("h-order")),
        publishedForm("acme", "invoice", titleEn = "Invoice", lastModified = "2026-01-04T10:00:00Z", sourceDocumentId = Some("doc-invoice"), contentHash = Some("h-inv-1")),
        publishedForm("acme", "deployed",titleEn = "Deployed",lastModified = "2026-01-03T10:00:00Z", sourceDocumentId = None,                contentHash = None)
      )

      val inProgress = List(
        inProgressForm("doc-order",     "acme", "order",       "Order",         "2026-01-05T10:00:00Z", contentHash = Some("h-order")),
        inProgressForm("doc-invoice",   "acme", "invoice",     "Invoice",       "2026-01-10T10:00:00Z", contentHash = Some("h-inv-2")),
        inProgressForm("doc-invoice-2", "acme", "invoice",     "Invoice Copy",  "2026-01-08T10:00:00Z", contentHash = Some("h-inv-copy")),
        inProgressForm("doc-draft",     "acme", "new-survey",  "New Survey",    "2026-01-09T10:00:00Z", contentHash = Some("h-survey"), canEdit = false, canView = true)
      )

      val res = LandingFormsUnion.mergeAndPaginate(
        publishedForms        = published,
        inProgressForms       = inProgress,
        includeInProgress     = true,
        includeAuthoringLinks = true,
        queryOpt              = None,
        sortQuery             = SortByLastModifiedDesc,
        languageOpt           = Some("en"),
        paginationOpt         = None
      )

      // 3 published + 2 unconsumed in-progress (`doc-draft` and diverged `doc-invoice-2`) = 5 total
      assert(res.searchTotal == 5)
      assert(res.latestModifiedOpt.contains(Instant.parse("2026-01-10T10:00:00Z")))

      // Sorted by max(pub.lastModified, fb.lastModified) desc:
      // 1. invoice (2026-01-10 from FB edit!) -> published, modified = true
      // 2. new-survey (2026-01-09)            -> unpublished, view-only
      // 3. invoice copy (2026-01-08)          -> unpublished (diverged copy)
      // 4. order (2026-01-05)                 -> published, modified = false
      // 5. deployed (2026-01-03)              -> published-only, no FB link
      assert(res.rows.map(_.form) == Seq("invoice", "new-survey", "invoice", "order", "deployed"))
      assert(res.rows.map(_.isPublished) == Seq(true, false, false, true, true))
      assert(res.rows.map(_.hasUnpublishedChanges) == Seq(true, false, false, false, false))
      assert(res.rows(0).inProgressOpt.map(_.documentId).contains("doc-invoice"))
      assert(res.rows(2).inProgressOpt.map(_.documentId).contains("doc-invoice-2"))
      assert(res.rows(4).inProgressOpt.isEmpty)

      val xmlRoot = res.toXML("en", includeAuthoringLinks = true)
      assert(xmlRoot.attValue("search-total") == "5")
      assert(xmlRoot.attValue("latest-modified") == "2026-01-10T10:00:00Z")

      val formElems = (xmlRoot / "form").toList
      assert(formElems(0).attValue("published") == "true")
      assert((formElems(0) / "authoring-href").stringValue == "/fr/orbeon/builder/edit/doc-invoice")
      assert((formElems(0) / "authoring-mode").stringValue == "edit")
      assert((formElems(0) / "has-unpublished-changes").stringValue == "true")

      assert(formElems(1).attValue("published") == "false")
      assert((formElems(1) / "authoring-href").stringValue == "/fr/orbeon/builder/view/doc-draft")
      assert((formElems(1) / "authoring-mode").stringValue == "view")

      assert(formElems(4).attValue("published") == "true")
      assert((formElems(4) / "authoring-href").isEmpty)
    }

    it("falls back to legacy (app, form) matching when source-document-id is absent and respects includeInProgress=false") {
      val published = List(
        publishedForm("acme", "legacy", titleEn = "Legacy Form", lastModified = "2026-01-05T10:00:00Z", sourceDocumentId = None, contentHash = Some("h-match"))
      )
      val inProgress = List(
        inProgressForm("doc-old",   "acme", "legacy",      "Legacy Form", "2026-01-07T10:00:00Z", contentHash = Some("h-other")),
        inProgressForm("doc-match", "acme", "legacy",      "Legacy Form", "2026-01-05T10:00:00Z", contentHash = Some("h-match")),
        inProgressForm("doc-unpub", "acme", "unpublished", "Unpublished", "2026-01-08T10:00:00Z", contentHash = Some("h-unpub"))
      )

      // When includeInProgress=false and includeAuthoringLinks=true:
      // only published rows appear, matched to the matching hash FB doc (`doc-match`), with edit icon attached.
      val res = LandingFormsUnion.mergeAndPaginate(
        publishedForms        = published,
        inProgressForms       = inProgress,
        includeInProgress     = false,
        includeAuthoringLinks = true,
        queryOpt              = None,
        sortQuery             = SortByTitleAsc,
        languageOpt           = Some("en"),
        paginationOpt         = None
      )

      assert(res.searchTotal == 1)
      assert(res.rows.head.isPublished)
      assert(res.rows.head.inProgressOpt.map(_.documentId).contains("doc-match"))
      assert(! res.rows.head.hasUnpublishedChanges)
    }

    it("filters across merged titles, sorts alphabetically, and paginates accurately") {
      val published = List(
        publishedForm("acme", "beta",  titleEn = "Beta Form",  lastModified = "2026-01-02T10:00:00Z", sourceDocumentId = Some("doc-beta")),
        publishedForm("acme", "gamma", titleEn = "Gamma Form", lastModified = "2026-01-03T10:00:00Z")
      )
      val inProgress = List(
        inProgressForm("doc-beta",  "acme", "beta",  "Beta Renamed", "2026-01-04T10:00:00Z"),
        inProgressForm("doc-alpha", "acme", "alpha", "Alpha Draft",  "2026-01-01T10:00:00Z")
      )

      val sorted = LandingFormsUnion.mergeAndPaginate(
        publishedForms        = published,
        inProgressForms       = inProgress,
        includeInProgress     = true,
        includeAuthoringLinks = true,
        queryOpt              = None,
        sortQuery             = SortByTitleAsc,
        languageOpt           = Some("en"),
        paginationOpt         = Some(Pagination(pageNumber = 1, pageSize = 2))
      )
      assert(sorted.searchTotal == 3)
      assert(sorted.latestModifiedOpt.contains(Instant.parse("2026-01-04T10:00:00Z")))
      assert(sorted.rows.map(_.form) == Seq("alpha", "beta"))

      // Query matching the updated Form Builder title on the merged row
      val filtered = LandingFormsUnion.mergeAndPaginate(
        publishedForms        = published,
        inProgressForms       = inProgress,
        includeInProgress     = true,
        includeAuthoringLinks = true,
        queryOpt              = Some("renamed"),
        sortQuery             = SortByTitleAsc,
        languageOpt           = Some("en"),
        paginationOpt         = None
      )
      assert(filtered.searchTotal == 1)
      assert(filtered.rows.head.form == "beta")
    }
  }
}
