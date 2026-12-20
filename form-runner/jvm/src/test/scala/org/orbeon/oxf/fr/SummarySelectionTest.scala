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

import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xforms.XFormsContainingDocument
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.control.XFormsSingleNodeControl
import org.orbeon.oxf.xforms.model.InstanceData
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike


class SummarySelectionTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  describe("Summary page cross-page selection (#8242)") {

    def withSummaryDoc(body: XFormsContainingDocument => Unit): Unit = {
      val (processorService, docOpt, _) =
        runFormRunner("tests", "restricted-functions-allowed", "summary")

      assert(docOpt.isDefined)
      val doc = docOpt.get

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, doc) {
          body(doc)
        }
      }
    }

    def setPageDocuments(docs: Seq[scala.xml.Elem]): Unit =
      withAction {
        val resultsRoot = instance("fr-search-results-instance").get.rootElement
        XFormsAPI.delete(resultsRoot / "document")
        if (docs.nonEmpty)
          XFormsAPI.insert(
            into   = Seq(resultsRoot),
            origin = docs.map(elemToNodeInfo)
          )
      }

    def setSelection(value: String): Unit =
      withAction {
        XFormsAPI.setvalue(Seq(instance("fr-selection-instance").get.rootElement), value)
      }

    def selectedCachedDocTokens(): List[String] =
      (instance("fr-selected-documents-instance").get.rootElement / "document")
        .map { d =>
          val prefix = if (d.attValue("draft") == "true") "draft" else "data"
          s"$prefix/${d.attValue("name")}"
        }
        .toList

    def isButtonEnabled(buttonName: String): Boolean =
      ! InstanceData.getInheritedReadonly(instance("fr-buttons-logic-instance").get.rootElement.child(buttonName).head)

    it("reflects all selected documents across pages for single- and multi-document buttons") {
      withSummaryDoc { doc =>
        val page1Docs = Seq(
          <document name="doc1" draft="false" operations="*"/>,
          <document name="doc2" draft="false" operations="*"/>
        )
        val page2Docs = Seq(
          <document name="doc3" draft="false" operations="*"/>,
          <document name="doc4" draft="false" operations="*"/>
        )

        // Page 1: select 1 document
        setPageDocuments(page1Docs)
        setSelection("data/doc1")

        assert(selectedCachedDocTokens() == List("data/doc1"))
        assert(isButtonEnabled("review"))
        assert(isButtonEnabled("print"))
        assert(isButtonEnabled("pdf"))
        assert(isButtonEnabled("tiff"))
        assert(isButtonEnabled("excel-export"))
        assert(isButtonEnabled("xml-export"))
        assert(isButtonEnabled("delete"))
        assert(isButtonEnabled("duplicate"))

        // Navigate to page 2: `doc1` is no longer in `fr-search-results-instance`,
        // but buttons must still reflect the 1 selected document from page 1
        setPageDocuments(page2Docs)

        assert(selectedCachedDocTokens() == List("data/doc1"))
        assert(isButtonEnabled("review"))
        assert(isButtonEnabled("print"))
        assert(isButtonEnabled("pdf"))
        assert(isButtonEnabled("tiff"))
        assert(isButtonEnabled("excel-export"))
        assert(isButtonEnabled("xml-export"))
        assert(isButtonEnabled("delete"))
        assert(isButtonEnabled("duplicate"))

        // Clicking Review while on page 2 navigates to `doc1`
        withAction {
          XFormsAPI.dispatch(name = "fr-summary-view", targetId = "fr-form-model")
        }
        val reviewLoads = doc.getNonJavaScriptLoadsToRun.map(_.resource)
        assert(reviewLoads == List("/orbeon/fr/tests/restricted-functions-allowed/view/doc1"))

        // Select a second document on page 2 (total 2 selected across pages 1 and 2):
        // single-document buttons must be disabled; multi-document buttons stay enabled
        setSelection("data/doc1 data/doc3")

        assert(selectedCachedDocTokens() == List("data/doc1", "data/doc3"))
        assert(! isButtonEnabled("review"))
        assert(! isButtonEnabled("print"))
        assert(! isButtonEnabled("pdf"))
        assert(! isButtonEnabled("tiff"))
        assert(! isButtonEnabled("excel-export"))
        assert(! isButtonEnabled("xml-export"))
        assert(isButtonEnabled("delete"))
        assert(isButtonEnabled("duplicate"))

        // Deselect page 2's document: back to 1 selected (page 1's `doc1`),
        // so single-document buttons become enabled again
        setSelection("data/doc1")

        assert(selectedCachedDocTokens() == List("data/doc1"))
        assert(isButtonEnabled("review"))
        assert(isButtonEnabled("print"))
        assert(isButtonEnabled("pdf"))
        assert(isButtonEnabled("delete"))
        assert(isButtonEnabled("duplicate"))

        // Replacing selection (e.g. Select All on page 2) drops page 1's cached document
        setSelection("data/doc3 data/doc4")

        assert(selectedCachedDocTokens() == List("data/doc3", "data/doc4"))
        assert(! isButtonEnabled("review"))
        assert(isButtonEnabled("delete"))
        assert(isButtonEnabled("duplicate"))

        // Deselect all clears cache and disables selection-dependent buttons
        setSelection("")

        assert(selectedCachedDocTokens().isEmpty)
        assert(! isButtonEnabled("review"))
        assert(! isButtonEnabled("delete"))
        assert(! isButtonEnabled("duplicate"))
      }
    }

    it("enforces per-document permissions and draft rules for off-page selections") {
      withSummaryDoc { _ =>
        // Restrict global operations to `list create` so per-document `@operations` governs read/delete
        withAction {
          XFormsAPI.setvalue(Seq(instance("fr-authorized-operations").get.rootElement), "list create")
        }

        val page1Docs = Seq(
          <document name="doc-ro"    draft="false" operations="read"/>,
          <document name="doc-draft" draft="true"  operations="read update delete"/>
        )
        val page2Docs = Seq(
          <document name="doc-full"  draft="false" operations="read update delete"/>
        )

        // Select read-only doc on page 1 (no `delete` permission)
        setPageDocuments(page1Docs)
        setSelection("data/doc-ro")

        assert(isButtonEnabled("review"))
        assert(isButtonEnabled("pdf"))
        assert(isButtonEnabled("duplicate"))
        assert(! isButtonEnabled("delete"))

        // Move to page 2 and add a fully-permitted doc: `delete` must remain disabled
        // because off-page `doc-ro` does not allow `delete`
        setPageDocuments(page2Docs)
        setSelection("data/doc-ro data/doc-full")

        assert(! isButtonEnabled("review"))
        assert(! isButtonEnabled("delete"))
        assert(isButtonEnabled("duplicate"))

        // Go back to page 1, select only the draft, then move to page 2:
        // `review` and `delete` enabled, `pdf`/`exports`/`duplicate` disabled
        setPageDocuments(page1Docs)
        setSelection("draft/doc-draft")
        setPageDocuments(page2Docs)

        assert(isButtonEnabled("review"))
        assert(isButtonEnabled("print"))
        assert(! isButtonEnabled("pdf"))
        assert(! isButtonEnabled("tiff"))
        assert(! isButtonEnabled("excel-export"))
        assert(! isButtonEnabled("xml-export"))
        assert(isButtonEnabled("delete"))
        assert(! isButtonEnabled("duplicate"))

        // Add `doc-full` on page 2 while off-page `doc-draft` is selected:
        // `duplicate` must remain disabled because a draft is selected; `delete` stays enabled
        setSelection("draft/doc-draft data/doc-full")

        assert(! isButtonEnabled("review"))
        assert(isButtonEnabled("delete"))
        assert(! isButtonEnabled("duplicate"))
      }
    }

    it("distinguishes saved data and draft documents sharing the same document ID") {
      withSummaryDoc { _ =>
        withAction {
          XFormsAPI.setvalue(Seq(instance("fr-authorized-operations").get.rootElement), "list create")
        }

        val page1Docs = Seq(
          <document name="same-id" draft="false" operations="read"/>,
          <document name="same-id" draft="true"  operations="read delete"/>
        )
        val page2Docs = Seq(
          <document name="other-id" draft="false" operations="read delete"/>
        )

        setPageDocuments(page1Docs)
        setSelection("draft/same-id")
        setPageDocuments(page2Docs)

        assert(selectedCachedDocTokens() == List("draft/same-id"))
        assert(isButtonEnabled("review"))
        assert(isButtonEnabled("delete"))
        assert(! isButtonEnabled("pdf"))
        assert(! isButtonEnabled("duplicate"))
      }
    }
    it("preserves document details and enforces bulk-edit update permissions across pages") {
      withSummaryDoc { _ =>
        withAction {
          XFormsAPI.setvalue(Seq(instance("fr-authorized-operations").get.rootElement), "list")
        }

        // Enable bulk edit on one control and open the bulk edit section
        withAction {
          val bulkEditRoot = instance("fr-bulk-edit-instance").get.rootElement
          XFormsAPI.insert(
            into   = Seq(bulkEditRoot),
            origin = Seq(elemToNodeInfo(<query path="section-1/control-1" control="input" summary-edit="true"/>))
          )
          XFormsAPI.toggle("fr-bulk-edit-open")
        }

        val page1Docs = Seq(
          <document name="doc-ro" draft="false" operations="read">
            <details>
              <detail path="section-1/application-name">acme</detail>
              <detail path="section-1/form-name">order</detail>
            </details>
          </document>,
          <document name="doc-rw1" draft="false" operations="read update">
            <details>
              <detail path="section-1/application-name">acme</detail>
              <detail path="section-1/form-name">order</detail>
            </details>
          </document>
        )
        val page2Docs = Seq(
          <document name="doc-rw2" draft="false" operations="read update"/>
        )

        def isBulkEditApplyEnabled: Boolean =
          resolveObject[XFormsSingleNodeControl]("fr-bulk-edit-apply").exists(c => c.isRelevant && ! c.isReadonly)

        // Select read-only doc on page 1 -> bulk edit apply must be disabled (non-relevant)
        setPageDocuments(page1Docs)
        setSelection("data/doc-ro")
        assert(! isBulkEditApplyEnabled)

        // Navigate to page 2 and also select editable `doc-rw2` ->
        // bulk edit apply must stay disabled because off-page `doc-ro` lacks `update`
        setPageDocuments(page2Docs)
        setSelection("data/doc-ro data/doc-rw2")
        assert(! isBulkEditApplyEnabled)

        // Cached `<document>` preserves `<details>` across pages (needed by `pull-published`)
        val cachedDocRo =
          (instance("fr-selected-documents-instance").get.rootElement / "document")
            .find(_.attValue("name") == "doc-ro")
            .get
        assert((cachedDocRo / "details" / "detail").map(_.stringValue) == List("acme", "order"))

        // Switch selection to editable `doc-rw1` (page 1) + `doc-rw2` (page 2) ->
        // bulk edit apply must be enabled
        setPageDocuments(page1Docs)
        setSelection("data/doc-rw1")
        setPageDocuments(page2Docs)
        setSelection("data/doc-rw1 data/doc-rw2")
        assert(isBulkEditApplyEnabled)
      }
    }
  }
}
