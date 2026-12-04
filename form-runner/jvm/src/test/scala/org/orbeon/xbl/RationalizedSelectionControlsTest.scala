/**
  * Copyright (C) 2026 Orbeon, Inc.
  *
  * This program is free software; you can redistribute it and/or modify it under the terms of the
  * GNU Lesser General Public License as published by the Free Software Foundation; either version
  *  2.1 of the License, or (at your option) any later version.
  *
  * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  * See the GNU Lesser General Public License for more details.
  *
  * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
  */
package org.orbeon.xbl

import org.orbeon.oxf.fr.FormRunnerSupport
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, XFormsSupport}
import org.orbeon.oxf.xforms.control.controls.{XFormsSelect1Control, XFormsSelectControl}
import org.orbeon.oxf.xforms.control.{XFormsComponentControl, XFormsValueControl}
import org.orbeon.oxf.xforms.event.EventCollector
import org.scalatest.funspec.AnyFunSpecLike


class RationalizedSelectionControlsTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport
     with XFormsSupport {

  describe("Rationalized selection controls runtime pipeline (Dataset, Repeat, XPath, and Multiselect Open Selection)") {

    it("must synthesize dataset instances, resolve repeat paths, evaluate XPath itemsets, and handle dynamic open multiselect") {

      val (processorService, Some(doc), _) =
        runFormRunner("tests", "rationalized-selection", "new")

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, doc) {

          def itemsetPairs(componentId: String, innerLocalId: String): List[(String, String)] = {
            val comp     = resolveObject[XFormsComponentControl](componentId).get
            val innerSel = doc.getControlByEffectiveId(s"${comp.effectiveId}≡$innerLocalId").asInstanceOf[XFormsSelect1Control]
            innerSel
              .getItemset(EventCollector.Throw)
              .allItemsWithValueIterator(reverse = false)
              .map { case (item, _) => item.label.label -> item.value.left.getOrElse(item.value.toOption.map(_.mkString(" ")).getOrElse("")) }
              .filter(_._2.nonEmpty)
              .toList
          }

          // 1. Repeated Grid source (`fr:repeat="attendees"`, skipping the 3rd blank iteration)
          val primaryAttendee = resolveObject[XFormsValueControl]("primary-attendee-control").get
          assert(primaryAttendee.getValue(EventCollector.Throw) == "A1")
          assert(primaryAttendee.isValid)
          assert(itemsetPairs("primary-attendee-control", "select1") == List(
            "Alice Smith" -> "A1",
            "Bob Jones"   -> "B2"
          ))

          // Updating the 3rd repeat row's label & value dynamically adds it to the dropdown's itemset
          val fullNameRow3 = doc.getControlByEffectiveId("source-section-section≡attendees-grid≡full-name-control⊙3").asInstanceOf[XFormsValueControl]
          val badgeIdRow3  = doc.getControlByEffectiveId("source-section-section≡attendees-grid≡badge-id-control⊙3").asInstanceOf[XFormsValueControl]
          setControlValueWithEventSearchNested(fullNameRow3.effectiveId, "Clara Oswald")
          setControlValueWithEventSearchNested(badgeIdRow3.effectiveId,  "C3")
          assert(itemsetPairs("primary-attendee-control", "select1") == List(
            "Alice Smith"  -> "A1",
            "Bob Jones"    -> "B2",
            "Clara Oswald" -> "C3"
          ))

          // 2. Repeated Section with nested non-repeated grid (`fr:repeat="departments"` -> `dept-grid/dept-name`)
          val assignedDepts = resolveObject[XFormsValueControl]("assigned-depts-control").get
          assert(assignedDepts.getValue(EventCollector.Throw) == "ENG DSN")
          assert(assignedDepts.isValid)
          assert(itemsetPairs("assigned-depts-control", "select") == List(
            "Engineering" -> "ENG",
            "Design"      -> "DSN"
          ))
          // Multi-word + '+' values in a repeat-backed `<xf:select>` are token-encoded so whitespace never splits a single choice
          val deptCodeRow2 = resolveObject[XFormsValueControl]("dept-code-control", indexes = List(2)).get
          setControlValueWithEventSearchNested(deptCodeRow2.effectiveId, "UX + Research")
          assert(itemsetPairs("assigned-depts-control", "select") == List(
            "Engineering" -> "ENG",
            "Design"      -> "UX+%2B+Research"
          ))

          // 3. Dataset source (`fr:dataset="catalog-dataset"` synthesized automatically by `services-and-actions-xf.xsl`)
          val datasetProduct = resolveObject[XFormsValueControl]("dataset-product-control").get
          assert(itemsetPairs("dataset-product-control", "select1") == List(
            "Mechanical Keyboard" -> "KB-01",
            "Studio Monitor"      -> "MN-02"
          ))
          val datasetComp     = resolveObject[XFormsComponentControl]("dataset-product-control").get
          val datasetInnerSel = doc.getControlByEffectiveId(s"${datasetComp.effectiveId}≡select1").asInstanceOf[XFormsSelect1Control]
          val mn02ExternalVal =
            datasetInnerSel
              .getItemset(EventCollector.Throw)
              .allItemsWithValueIterator(reverse = false)
              .collectFirst { case (item, _) if item.value == Left("MN-02") => item.externalValue(encode = datasetInnerSel.mustEncodeValues) }
              .get
          setControlValueWithEventSearchNested(datasetInnerSel.effectiveId, mn02ExternalVal)
          assert(datasetProduct.getValue(EventCollector.Throw) == "MN-02")
          assert(datasetProduct.isValid)

          // 4. XPath Expression source (`$csv-tags` rewritten to `xxf:bind('csv-tags-bind')`)
          val xpathTags = resolveObject[XFormsValueControl]("xpath-tags-control").get
          assert(xpathTags.getValue(EventCollector.Throw) == "alpha gamma")
          assert(xpathTags.isValid)
          val csvInput = resolveObject[XFormsValueControl]("csv-tags-control").get
          setControlValueWithEventSearchNested(csvInput.effectiveId, "alpha, delta")
          assert(itemsetPairs("xpath-tags-control", "select") == List(
            "ALPHA" -> "alpha",
            "DELTA" -> "delta"
          ))

          // 5. Multiselect Searchable Dropdown with dynamic `@selection` AVT (`fr-dropdown-select-search`)
          val openMulti     = resolveObject[XFormsValueControl]("open-multi-control").get
          val openMultiComp = resolveObject[XFormsComponentControl]("open-multi-control").get
          assert(openMultiComp.staticControl.commonBinding.bindingElemId.contains("fr-dropdown-select-search"))
          assert(openMulti.getValue(EventCollector.Throw) == "hermes")
          assert(openMulti.isValid)

          def sendOpenMultiChange(v: String): Unit =
            doc.withOutermostActionHandler {
              withActionAndDoc(doc) {
                dispatch(name = "fr-change", effectiveId = openMultiComp.effectiveId, properties = Map("fr-value" -> Some(v)))
              }
            }

          // When `$allow-open` is `false`, `selection` evaluates to `""` (closed), so custom tokens are filtered out on `fr-change`
          sendOpenMultiChange("hermes Custom+Brand")
          assert(openMulti.getValue(EventCollector.Throw) == "hermes")

          // Enable `$allow-open = true`: `selection` evaluates to `'open'`, allowing custom tokens (including spaces and `+` via `OpenSelectSupport`)
          val allowOpenCtrl     = resolveObject[XFormsComponentControl]("allow-open-control").get
          val allowOpenInnerSel = doc.getControlByEffectiveId(s"${allowOpenCtrl.effectiveId}≡select").asInstanceOf[XFormsSelectControl]
          val trueExtVal        = allowOpenInnerSel.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).next()._1.externalValue(encode = allowOpenInnerSel.mustEncodeValues)
          setControlValueWithEventSearchNested(allowOpenInnerSel.effectiveId, trueExtVal)
          sendOpenMultiChange("hermes Royal+Quiet C%2B%2B")
          assert(openMulti.getValue(EventCollector.Throw) == "hermes Royal+Quiet C%2B%2B")
          assert(openMulti.isValid)

          // 6. `<fr:grid>` inside a dialog outside `<fr:body>` (`<xf:itemset ref="$versions">` in its own model, like `dialog-publish.xml`)
          // must NOT rewrite `$versions` to `xxf:bind('versions-bind')`
          doc.withOutermostActionHandler {
            withActionAndDoc(doc) {
              org.orbeon.oxf.xforms.action.XFormsAPI.show("test-versions-dialog")
            }
          }
          assert(itemsetPairs("dialog-selected-version", "select1") == List(
            "Create new version 2" -> "next",
            "Overwrite version 1"  -> "1"
          ))
        }
      }
    }
  }
}
