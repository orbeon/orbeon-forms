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

import org.orbeon.oxf.fb.FormBuilder.*
import org.orbeon.oxf.fr.FormRunnerSummaryOrder
import org.orbeon.oxf.fr.FormRunnerSummaryOrder.SummaryControlColumn
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xforms.action.XFormsAPI.{delete, insert}
import org.orbeon.scaxon.NodeConversions.elemToNodeInfo
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike


class SummaryOrderFbTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormBuilderSupport {

  private val SectionTemplatesDoc = "oxf:/org/orbeon/oxf/fb/template-with-section-templates.xhtml"

  describe("Form Builder Summary control column ordering, position info, and rename/undo") {

    it("must compute default and custom orders, position indicators, and omit metadata when reset to form order") {
      withActionAndFBDoc(SectionTemplatesDoc) { implicit ctx =>

        // Enable Summary on two top-level controls (`control-1`, `control-2` in `section-0`)
        FormBuilderXPathApi.setControlSummaryShow("control-1", enabled = true)
        FormBuilderXPathApi.setControlSummaryShow("control-2", enabled = true)

        // Default order: `control-1` (pos 1), `control-2` (pos 2)
        val initialXml  = SummaryOrderOps.buildSummaryControlColumnsXml
        val initialCols = (initialXml / "column").toList
        assert(initialCols.map(c => (c.attValue("control"), c.attValue("default-pos"))) == List(
          ("control-1", "1"),
          ("control-2", "2")
        ))

        val pos1 = SummaryOrderOps.controlSummaryPositionInfo("control-1")
        assert(pos1.attValue("initially-enabled") == "true")
        assert(pos1.attValue("active-pos")        == "1")
        assert(pos1.attValue("other-count")       == "1")

        val pos2 = SummaryOrderOps.controlSummaryPositionInfo("control-2")
        assert(pos2.attValue("initially-enabled") == "true")
        assert(pos2.attValue("active-pos")        == "2")
        assert(pos2.attValue("other-count")       == "1")

        // Set custom order `[control-2, control-1]` in metadata
        val reorderedElem: org.orbeon.saxon.om.NodeInfo =
          <summary-control-columns>
            <column control="control-2"/>
            <column control="control-1"/>
          </summary-control-columns>
        insert(into = ctx.metadataRootElemOpt.toList, origin = List(reorderedElem))

        assert(
          FormRunnerSummaryOrder.readSummaryControlColumns(ctx.metadataRootElemOpt) == List(
            SummaryControlColumn("control-2", None),
            SummaryControlColumn("control-1", None)
          )
        )

        // `buildSummaryControlColumnsXml` reflects the reversed order while preserving `@default-pos`
        val reorderedCols = (SummaryOrderOps.buildSummaryControlColumnsXml / "column").toList
        assert(reorderedCols.map(c => (c.attValue("control"), c.attValue("default-pos"))) == List(
          ("control-2", "2"),
          ("control-1", "1")
        ))

        val pos1After = SummaryOrderOps.controlSummaryPositionInfo("control-1")
        assert(pos1After.attValue("active-pos") == "2")

        // Removing `<summary-control-columns>` resets back to form order
        delete(ctx.metadataRootElemOpt.toList / FormRunnerSummaryOrder.SummaryControlColumnsElemName)
        assert((ctx.metadataRootElemOpt.toList / FormRunnerSummaryOrder.SummaryControlColumnsElemName).isEmpty)
      }
    }

    it("must update `<summary-control-columns>` on control and section-template host rename and restore on Undo") {
      withActionAndFBDoc(SectionTemplatesDoc) { implicit ctx =>

        FormBuilderXPathApi.setControlSummaryShow("control-1", enabled = true)
        FormBuilderXPathApi.setControlSummaryShow("control-2", enabled = true)

        val customElem: org.orbeon.saxon.om.NodeInfo =
          <summary-control-columns>
            <column control="control-2"/>
            <column section-name="section-1" control="control-2"/>
            <column control="control-1"/>
          </summary-control-columns>
        insert(into = ctx.metadataRootElemOpt.toList, origin = List(customElem))

        // 1. Rename top-level `control-2` -> `renamed-two`: updates top-level `@control`, leaves section-template `@control="control-2"` untouched
        FormBuilderXPathApi.renameControlIfNeeded("control-2", "renamed-two", addToUndoStack = true)
        assert(
          FormRunnerSummaryOrder.readSummaryControlColumns(ctx.metadataRootElemOpt) == List(
            SummaryControlColumn("renamed-two", None),
            SummaryControlColumn("control-2",   Some("section-1")),
            SummaryControlColumn("control-1",   None)
          )
        )

        // 2. Rename section-template host `section-1` -> `renamed-sec`: updates `@section-name`
        FormBuilderXPathApi.renameControlIfNeeded("section-1", "renamed-sec", addToUndoStack = true)
        assert(
          FormRunnerSummaryOrder.readSummaryControlColumns(ctx.metadataRootElemOpt) == List(
            SummaryControlColumn("renamed-two", None),
            SummaryControlColumn("control-2",   Some("renamed-sec")),
            SummaryControlColumn("control-1",   None)
          )
        )

        // 3. Simulate Undo (reverse renames) and verify exact restoration
        renameControlIfNeeded("renamed-sec", "section-1")
        renameControlIfNeeded("renamed-two", "control-2")
        assert(
          FormRunnerSummaryOrder.readSummaryControlColumns(ctx.metadataRootElemOpt) == List(
            SummaryControlColumn("control-2", None),
            SummaryControlColumn("control-2", Some("section-1")),
            SummaryControlColumn("control-1", None)
          )
        )
      }
    }

    it("must compute simulated summary position for disabled, blank, and unknown controls in a single pass, including section templates and custom order") {
      withActionAndFBDoc(SectionTemplatesDoc) { implicit ctx =>
        import org.orbeon.oxf.xforms.action.XFormsAPI.insert
        import org.orbeon.scaxon.NodeConversions.elemToNodeInfo

        // Enable Summary on top-level `control-2` (leaving earlier `control-1` disabled)
        FormBuilderXPathApi.setControlSummaryShow("control-2", enabled = true)

        // Also mark `control-1` inside `section-template-3` (`section-5`) as summary-enabled
        val tmpl3Input =
          (ctx.formDefinitionRootElem / "*:head" / "*:xbl" / "*:binding")
            .find(_.attValue("element").endsWith("section-template-3"))
            .toList
            .flatMap(_ descendant "*:input")
            .head
        val indexElem: org.orbeon.saxon.om.NodeInfo =
          <fr:index xmlns:fr="http://orbeon.org/oxf/xml/form-runner"><fr:summary-show/></fr:index>
        insert(into = List(tmpl3Input), origin = List(indexElem))

        // Enabled columns in default form order: `[control-2, section-5/control-1]` (count = 2)
        // Disabled `control-1` precedes `control-2` in form order, so enabling it would place it at position 1 of 3
        val pos1Default = SummaryOrderOps.controlSummaryPositionInfo("control-1")
        assert(pos1Default.attValue("initially-enabled") == "false")
        assert(pos1Default.attValue("active-pos")        == "1")
        assert(pos1Default.attValue("new-pos")           == "1")
        assert(pos1Default.attValue("other-count")       == "2")

        // Enabled `control-2` is currently at position 1 of 2 (`other-count == 1`)
        val pos2Default = SummaryOrderOps.controlSummaryPositionInfo("control-2")
        assert(pos2Default.attValue("initially-enabled") == "true")
        assert(pos2Default.attValue("active-pos")        == "1")
        assert(pos2Default.attValue("new-pos")           == "1")
        assert(pos2Default.attValue("other-count")       == "1")

        // Blank and unknown control names fall back to appending after existing columns (`new-pos == 3`, `other-count == 2`)
        val posBlank = SummaryOrderOps.controlSummaryPositionInfo("   ")
        assert(posBlank.attValue("initially-enabled") == "false")
        assert(posBlank.attValue("active-pos")        == "1")
        assert(posBlank.attValue("new-pos")           == "3")
        assert(posBlank.attValue("other-count")       == "2")

        val posUnknown = SummaryOrderOps.controlSummaryPositionInfo("nonexistent")
        assert(posUnknown.attValue("initially-enabled") == "false")
        assert(posUnknown.attValue("active-pos")        == "3")
        assert(posUnknown.attValue("new-pos")           == "3")
        assert(posUnknown.attValue("other-count")       == "2")

        // Apply custom order `[section-5/control-1, control-2]`: unmentioned `control-1` now sorts after the custom columns (position 3)
        val customElem: org.orbeon.saxon.om.NodeInfo =
          <summary-control-columns>
            <column section-name="section-5" control="control-1"/>
            <column control="control-2"/>
          </summary-control-columns>
        insert(into = ctx.metadataRootElemOpt.toList, origin = List(customElem))

        val pos2Custom = SummaryOrderOps.controlSummaryPositionInfo("control-2")
        assert(pos2Custom.attValue("initially-enabled") == "true")
        assert(pos2Custom.attValue("active-pos")        == "2")
        assert(pos2Custom.attValue("other-count")       == "1")

        val pos1Custom = SummaryOrderOps.controlSummaryPositionInfo("control-1")
        assert(pos1Custom.attValue("initially-enabled") == "false")
        assert(pos1Custom.attValue("new-pos")           == "3")
        assert(pos1Custom.attValue("other-count")       == "2")
      }
    }
  }
}
