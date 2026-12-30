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

import cats.syntax.option.*
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.control.{XFormsComponentControl, XFormsValueControl}
import org.orbeon.oxf.xforms.control.controls.XFormsUploadControl
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike


class NonRelevantClearTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  describe("#2760: Form Runner 5-level `nonrelevant` hierarchy") {

    it("must cascade `oxf.fr.detail.nonrelevant` through section, grid, repeat iteration, and control overrides") {
      val (processorService, Some(doc), _) =
        runFormRunner("issue", "2760-prop-empty", "new")

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, doc) {
          val root = doc.findInstance("fr-form-instance").get.rootElement

          // Hide iteration 2 of repeated grid in section-1 -> row 1 kept, row 2 cleared (inherits `empty` from property)
          val showRow2 = resolveObject[XFormsValueControl]("show-row2-control").get
          setControlValueWithEventSearchNested(showRow2.effectiveId, "false")

          val rows = (root / "section-1" / "rep-grid" / "rep-grid-iteration" / "rc").map(_.stringValue).toList
          assert(rows == List("row-1", ""))

          // Hide section-1: `c11` cleared (inherits `empty`), `c12` kept (control override `keep`), row 1 of `rep-grid` cleared
          val showS1 = resolveObject[XFormsValueControl]("show-s1-control").get
          setControlValueWithEventSearchNested(showS1.effectiveId, "false")
          assert((root / "section-1" / "grid-1" / "c11").stringValue == "")
          assert((root / "section-1" / "grid-1" / "c12").stringValue == "v12")
          assert((root / "section-1" / "rep-grid" / "rep-grid-iteration" / "rc").map(_.stringValue).toList == List("", ""))

          // Hide section-2 (`keep` at section level):
          // - grid-21 inherits `keep` -> `c211` kept, `c212` cleared (control override `empty`)
          // - grid-22 overrides to `empty` -> `c221` cleared, `c222` kept (control override `keep`)
          val showS2 = resolveObject[XFormsValueControl]("show-s2-control").get
          setControlValueWithEventSearchNested(showS2.effectiveId, "false")
          assert((root / "section-2" / "grid-21" / "c211").stringValue == "v211")
          assert((root / "section-2" / "grid-21" / "c212").stringValue == "")
          assert((root / "section-2" / "grid-22" / "c221").stringValue == "")
          assert((root / "section-2" / "grid-22" / "c222").stringValue == "v222")
        }
      }
    }

    it("must let `<nonrelevant>keep</nonrelevant>` in form metadata override property `empty`, and skip clearing when `disable-calculate` is active in readonly mode") {
      // 1. In `edit` mode (`disable-calculate` is false): metadata `<nonrelevant>keep</nonrelevant>` keeps `hidden-keep`,
      //    while control-level `xxf:nonrelevant="empty"` clears `hidden-empty` and `summary` recalculates to `"saved-keep|"`
      locally {
        val (processorService, Some(doc), _) =
          runFormRunner("issue", "2760-meta-keep", "edit", documentId = "1111111111111111111111111111111111111111".some)

        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService, doc) {
            val root = doc.findInstance("fr-form-instance").get.rootElement
            assert((root / "section-1" / "grid-1" / "hidden-keep").stringValue == "saved-keep")
            assert((root / "section-1" / "grid-1" / "hidden-empty").stringValue == "")
            assert(getControlValue(resolveObject[XFormsValueControl]("summary-control").get.effectiveId) == "saved-keep|")
          }
        }
      }

      // 2. In `view` mode with `readonly-disable-calculate = true`: neither `calculate` nor `xxf:nonrelevant="empty"` mutates saved data
      locally {
        val (processorService, Some(doc), _) =
          runFormRunner("issue", "2760-meta-keep", "view", documentId = "1111111111111111111111111111111111111111".some)

        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService, doc) {
            val root = doc.findInstance("fr-form-instance").get.rootElement
            assert((root / "section-1" / "grid-1" / "hidden-keep").stringValue == "saved-keep")
            assert((root / "section-1" / "grid-1" / "hidden-empty").stringValue == "saved-empty")
            assert(getControlValue(resolveObject[XFormsValueControl]("summary-control").get.effectiveId) == "saved-summary")
          }
        }
      }
    }

    it("must delete `<_>` elements of non-relevant multiple-file attachments so required and file-count validations are enforced") {
      locally {
        val (processorService, Some(doc), _) =
          runFormRunner("issue", "2760-multi-attachment", "new")

        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService, doc) {
            val root = doc.findInstance("fr-form-instance").get.rootElement

            val showCtrl       = resolveObject[XFormsValueControl]("show-ctrl-control").get
            val showSec        = resolveObject[XFormsValueControl]("show-sec-control").get
            val attDirectCount = resolveObject[XFormsValueControl]("att-direct-count-control").get

            def attDirectControl = resolveObject[XFormsComponentControl]("att-direct-control").get
            def attInSecControl  = resolveObject[XFormsComponentControl]("att-in-sec-control").get
            def attSingleControl = resolveObject[XFormsComponentControl]("att-single-control").get
            def imgMultiControl  = resolveObject[XFormsComponentControl]("img-multi-control").get

            // Initial load: `att-direct` and `att-in-sec` are valid, `att-direct-count` is "2",
            // and initially non-relevant `att-init-hidden` has its `<_>` element deleted
            assert((root / "main-section" / "main-grid" / "att-direct" / "_").size == 2)
            assert(attDirectControl.isValid)
            assert(getControlValue(attDirectCount.effectiveId) == "2")
            assert((root / "main-section" / "main-grid" / "att-init-hidden" / *).isEmpty)
            assert(attInSecControl.isValid)
            assert(attSingleControl.isValid)
            assert(imgMultiControl.isValid)

            // 1. Direct control non-relevance: hide `att-direct` -> `<_>` elements deleted & `att-direct-count` cascades to "0"
            setControlValueWithEventSearchNested(showCtrl.effectiveId, "false")
            assert((root / "main-section" / "main-grid" / "att-direct" / *).isEmpty)
            assert(getControlValue(attDirectCount.effectiveId) == "0")

            // Show `att-direct` again -> must now fail `required` / `upload-min-files-per-control`, and report 0 uploaded files
            setControlValueWithEventSearchNested(showCtrl.effectiveId, "true")
            assert((root / "main-section" / "main-grid" / "att-direct" / *).isEmpty)
            assert(! attDirectControl.isValid)

            val uploadControl =
              ControlsIterator(attDirectControl, includeSelf = false).collectFirst { case u: XFormsUploadControl => u }.get
            assert(FormRunnerUploadSupport.currentUploadFilesForControl(doc.controls, uploadControl.effectiveId).contains(0))

            // 2. Section-level non-relevance: hide `sec-1` -> `att-in-sec` and `img-multi` delete `<_>`, `att-keep` retains `<_>`, `att-single` clears text & attrs
            setControlValueWithEventSearchNested(showSec.effectiveId, "false")
            assert((root / "sec-1" / "sec-1-grid" / "att-in-sec" / *).isEmpty)
            assert((root / "sec-1" / "sec-1-grid" / "img-multi" / *).isEmpty)
            assert((root / "sec-1" / "sec-1-grid" / "att-keep" / "_").size == 1)
            assert((root / "sec-1" / "sec-1-grid" / "att-keep" / "_").head.stringValue == "file:/tmp/k")

            val singleAtt = (root / "sec-1" / "sec-1-grid" / "att-single").head
            assert(singleAtt.stringValue == "")
            assert((singleAtt /@ "filename").stringValue == "")
            assert((singleAtt /@ "mediatype").stringValue == "")
            assert((singleAtt /@ "size").stringValue == "")

            // Show `sec-1` again -> `att-in-sec`, `img-multi`, and `att-single` must all fail `required` validation
            setControlValueWithEventSearchNested(showSec.effectiveId, "true")
            assert(! attInSecControl.isValid)
            assert(! imgMultiControl.isValid)
            assert(! attSingleControl.isValid)
          }
        }
      }

      // 3. In `view` mode (`disable-calculate = true`), saved `<_>` elements must NOT be deleted
      locally {
        val (processorService, Some(doc), _) =
          runFormRunner("issue", "2760-multi-attachment", "view", documentId = "2222222222222222222222222222222222222222".some)

        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService, doc) {
            val root = doc.findInstance("fr-form-instance").get.rootElement
            assert((root / "main-section" / "main-grid" / "att-init-hidden" / "_").size == 1)
            assert((root / "main-section" / "main-grid" / "att-init-hidden" / "_").head.stringValue == "file:/tmp/saved")
          }
        }
      }
    }

    it("must delete `<_>` elements and honor inner `keep` overrides inside section templates for both inner and outer non-relevance") {
      val (processorService, Some(doc), _) =
        runFormRunner("issue", "2760-section-template", "new")

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, doc) {
          val root = doc.findInstance("fr-form-instance").get.rootElement

          val showSt       = resolveObject[XFormsValueControl]("show-st-control").get
          val showKeepSt   = resolveObject[XFormsValueControl]("show-keep-st-control").get
          val showRepRow2  = resolveObject[XFormsValueControl]("show-rep-row2-control").get
          val outerSummary = resolveObject[XFormsValueControl]("outer-summary-control").get

          def stContentControl = resolveObject[XFormsComponentControl]("st-section-content-control").get
          def findInnerControl[T <: org.orbeon.oxf.xforms.control.XFormsControl : scala.reflect.ClassTag](staticId: String): T =
            ControlsIterator(stContentControl, includeSelf = false)
              .collectFirst { case c: T if c.staticControl.staticId == staticId => c }
              .get

          // 1. Initial load:
          //    - `st-section` is relevant; `st-calc` initialized to `"keep-me|2"`, `outer-summary` to `"keep-me:2:keep-me|2"`
          //    - `st-init-hidden` is initially non-relevant (`onCreate` never ran): `<_>` deleted, `st-text` & `st-calc` cleared, `st-keep` preserved!
          assert(getControlValue(outerSummary.effectiveId) == "keep-me:2:keep-me|2")
          assert(findInnerControl[XFormsComponentControl]("st-inner-att-control").isValid)
          assert(findInnerControl[XFormsComponentControl]("st-outer-att-control").isValid)

          assert((root / "st-init-hidden" / "grid-1" / "st-outer-att" / *).isEmpty)
          assert((root / "st-init-hidden" / "grid-1" / "st-text").stringValue == "")
          assert((root / "st-init-hidden" / "grid-1" / "st-calc").stringValue == "")
          assert((root / "st-init-hidden" / "grid-1" / "st-keep").stringValue == "init-keep")

          // 2. Inner non-relevance inside section template: hide `st-inner-att` -> `<_>` deleted & mirrored out to `fr-form-instance`
          val showInner = findInnerControl[XFormsValueControl]("show-inner-control")
          setControlValueWithEventSearchNested(showInner.effectiveId, "false")
          assert((root / "st-section" / "grid-1" / "st-inner-att" / *).isEmpty)

          setControlValueWithEventSearchNested(showInner.effectiveId, "true")
          assert(! findInnerControl[XFormsComponentControl]("st-inner-att-control").isValid)

          // 3. Outer `<fr:section>` non-relevance: hide `st-section`
          //    -> `st-outer-att` `<_>` children deleted, `st-text` & `st-calc` cleared, `st-keep` preserved, `outer-summary` cascades in same RRR
          setControlValueWithEventSearchNested(showSt.effectiveId, "false")
          assert((root / "st-section" / "grid-1" / "st-outer-att" / *).isEmpty)
          assert((root / "st-section" / "grid-1" / "st-text").stringValue == "")
          assert((root / "st-section" / "grid-1" / "st-calc").stringValue == "")
          assert((root / "st-section" / "grid-1" / "st-keep").stringValue == "keep-me")
          assert(getControlValue(outerSummary.effectiveId) == "keep-me:0:")

          // Show `st-section` again -> `st-outer-att` must fail `required`, `st-keep` stays `"keep-me"`, `st-calc` recomputes `"keep-me|0"`
          setControlValueWithEventSearchNested(showSt.effectiveId, "true")
          assert(! findInnerControl[XFormsComponentControl]("st-outer-att-control").isValid)
          assert((root / "st-section" / "grid-1" / "st-keep").stringValue == "keep-me")
          assert(getControlValue(findInnerControl[XFormsValueControl]("st-calc-control").effectiveId) == "keep-me|0")
          assert(getControlValue(outerSummary.effectiveId) == "keep-me:0:keep-me|0")

          // 4. Outer `<fr:section>` with `xxf:nonrelevant="keep"` override: hiding `st-keep-section` preserves `<_>` and text
          setControlValueWithEventSearchNested(showKeepSt.effectiveId, "false")
          assert((root / "st-keep-section" / "grid-1" / "st-outer-att" / "_").size == 1)
          assert((root / "st-keep-section" / "grid-1" / "st-text").stringValue == "keep-outer-text")

          // 5. Repeated `<fr:section>` hosting section template: hiding iteration 2 clears row 2 `<_>` & text, keeps row 2 `st-keep` and row 1
          setControlValueWithEventSearchNested(showRepRow2.effectiveId, "false")
          val repRows = (root / "rep-st" / "rep-st-iteration").toList
          assert((repRows(0) / "grid-1" / "st-outer-att" / "_").size == 1)
          assert((repRows(0) / "grid-1" / "st-text").stringValue == "row1-text")
          assert((repRows(1) / "grid-1" / "st-outer-att" / *).isEmpty)
          assert((repRows(1) / "grid-1" / "st-text").stringValue == "")
          assert((repRows(1) / "grid-1" / "st-keep").stringValue == "row2-keep")
        }
      }
    }
  }
}
