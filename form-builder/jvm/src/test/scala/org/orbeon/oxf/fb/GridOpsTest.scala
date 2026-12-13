/**
 * Copyright (C) 2011 Orbeon, Inc.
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
import org.orbeon.oxf.fb.ToolboxOps.*
import org.orbeon.oxf.fr.FormRunner.*
import org.orbeon.oxf.fr.NodeInfoCell.NodeInfoCellOps
import org.orbeon.oxf.fr.{Cell, NodeInfoCell}
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xforms.NodeInfoFactory.attributeInfo
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xml.TransformerUtils
import org.orbeon.saxon.om.*
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

// These functions run on a simplified "Form Builder" which loads a source form and goes through annotation.
class GridOpsTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormBuilderSupport {

  val SectionsGridsDoc   = "oxf:/org/orbeon/oxf/fb/template-with-sections-grids.xhtml"
  val RowspansDoc        = "oxf:/org/orbeon/oxf/fb/template-with-rowspans.xhtml"
  val LinesDoc           = "oxf:/org/orbeon/oxf/fb/template-with-grid-lines.xhtml"

  def createAndAssertInitialGrid(gridElem: NodeInfo)(implicit ctx: FormBuilderDocContext): Map[String, Char] = {

    val expected =
      """
        |ABC
        |DbE
        |dFG
      """.stripMargin.trim

    val (actual, newMapping) = Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false))
    assert(expected == actual)
    newMapping
  }

  describe("Row insertion below") {
    it("must insert as expected") {
      withActionAndFBDoc(RowspansDoc) { implicit ctx =>

        val gridElem =
          ctx.bodyElem descendant NodeInfoCell.GridTest head

        // Keep updating mapping so that initial cells keep their letter names
        var mapping = createAndAssertInitialGrid(gridElem)

        // Insert one row below each existing row
        for (rowPos <- List(0, 2, 4)) {
          rowInsertBelow(gridElem, rowPos)
          val (_, newMapping) = Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mapping)
          mapping = newMapping
        }

        val after =
          """
            |ABC
            |HbI
            |DbE
            |dJK
            |dFG
            |LMN
          """.stripMargin.trim

       assert(after == Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mapping)._1)
      }
    }
  }

  describe("Row insertion above") {
    it("must insert as expected") {
      withActionAndFBDoc(RowspansDoc) { implicit ctx =>

        val gridElem =
          ctx.bodyElem descendant NodeInfoCell.GridTest head

        // Keep updating mapping so that initial cells keep their letter names
        var mapping = createAndAssertInitialGrid(gridElem)

        // Insert one row above each existing row
        for (rowPos <- List(0, 2, 4)) {
          rowInsertAbove(gridElem, rowPos)
          val (_, newMapping) = Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mapping)
          mapping = newMapping
        }

        val after =
          """
            |HIJ
            |ABC
            |KbL
            |DbE
            |dMN
            |dFG
          """.stripMargin.trim

       assert(after == Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mapping)._1)
      }
    }
  }

  def sectionWithGridAndControls: NodeInfo =
    <fr:section xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms">
      <fr:grid>
        <fr:c><xf:input id="control-11-control"/></fr:c>
      </fr:grid>
      <fr:grid bind="grid-2-bind" id="grid-2-grid">
        <fr:c><xf:input id="control-21-control"/></fr:c>
      </fr:grid>
      <fr:grid>
        <fr:c><xf:input id="control-31-control"/></fr:c>
      </fr:grid>
    </fr:section>

  describe("Preceding name for control") {
    it("must insert all elements in the right places") {
      withTestExternalContext { _ =>

        val controls =
          sectionWithGridAndControls descendant NodeInfoCell.CellTest child * filter (_.idOpt.nonEmpty)

        val actual = controls map precedingBoundControlNameInSectionForControl

        assert(actual == List(None, None, Some("grid-2")))
      }
    }}

  describe("Preceding name for grid") {
    it("must insert all elements in the right places") {
      withTestExternalContext { _ =>

        val section = sectionWithGridAndControls

        val grids = section descendant NodeInfoCell.GridTest

        val expected = List(Some("control-11"), Some("grid-2"), Some("control-31"))
        val actual = grids map (precedingBoundControlNameInSectionForGrid(_, includeSelf = true))

        assert(actual == expected)
      }
    }
  }

  describe("Delete") {

    def assertSelectedCellAfterDelete(beforeAfter: List[(String, String)])(delete: NodeInfo => Any): Unit = {

      // For before/after cell ids: create a doc, call the delete function, and assert the resulting selected cell
      def deleteAndCheckSelectedCell(beforeCellId: String, afterCellId: String) =
        withActionAndFBDoc(SectionsGridsDoc) { implicit ctx =>

          findInViewTryIndex(beforeCellId) foreach { beforeCell =>
            selectCell(beforeCell)
            delete(beforeCell)
          }

          val actualSelectedCellId = findSelectedCell map (_.id)

          assert(actualSelectedCellId.contains(afterCellId))
        }

      // Test all
      for ((beforeTdId, afterTdId) <- beforeAfter)
        deleteAndCheckSelectedCell(beforeTdId, afterTdId)
    }

    it("must select the right cell after deleting a row") {

      val beforeAfter = List(
        "1111" -> "1121", // first cell
        "2222" -> "2231", // middle cell
        "3333" -> "3323", // last cell
        "2111" -> "2121"  // first cell of grid/section
      )

      assertSelectedCellAfterDelete(beforeAfter) { cell =>
        implicit val ctx = FormBuilderDocContext()
        rowDelete(getContainingGrid(cell).id, (NodeInfoCellOps.y(cell) getOrElse 1) - 1)
      }
    }

    it("must select the right cell after deleting a grid") {

      val beforeAfter = List(
        "1111" -> "1211", // first cell
        "2222" -> "2311", // middle cell
        "3333" -> "3233", // last cell
        "2111" -> "2211"  // first cell of grid/section
      )

      assertSelectedCellAfterDelete(beforeAfter) { cell =>
        deleteContainer(getContainingGrid(cell))
      }
    }

    it("must select the right cell after deleting a section") {

      val beforeAfter = List(
        "1111" -> "2111", // first cell
        "2222" -> "3111", // middle cell
        "3333" -> "2333", // last cell
        "2111" -> "3111"  // first cell of grid/section
      )
      assertSelectedCellAfterDelete(beforeAfter) { cell =>
        deleteContainer(findAncestorContainersLeafToRoot(getContainingGrid(cell)).head)
      }
    }
  }

  describe("Last grid in section") {
    it("must allow inserting a new grid") {
      withActionAndFBDoc(TemplateWithSingleControlDoc) { implicit ctx =>

        val doc = ctx.formDefinitionRootElem

        // Initially can insert all
        assert(canInsertSection(doc))
        assert(canInsertGrid(doc))
        assert(canInsertControl(doc))

        // Remove everything (assume top-level section with a single grid inside)
        childrenContainers(ctx.bodyElem).toList foreach  { section => // evaluate with toList otherwise the lazy iterator can fail
          assert(isLastGridInSection(childrenGrids(section).head))
          deleteContainer(section)
        }

        // After everything is removed we can only insert a section (later: can also insert grid)
        assert(canInsertSection(doc))
        assert(! canInsertGrid(doc))
        assert(! canInsertControl(doc))
      }
    }
  }

  describe("#4134: 24-column conversion") {

    val grid12: NodeInfo =
      <fr:grid
        xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
        id="my-grid-grid" bind="my-grid-bind">
        <fr:c x="1" y="1" w="6"/><fr:c x="7" y="1" w="6"/>
      </fr:grid>

    val grid24Even: NodeInfo =
      <fr:grid
        xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
        columns="24"
        id="my-grid-grid" bind="my-grid-bind">
        <fr:c x="1" y="1" w="12"/><fr:c x="13" y="1" w="12"/>
      </fr:grid>

    val grid24Odd: NodeInfo =
      <fr:grid
        xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
        columns="24"
        id="my-grid-grid" bind="my-grid-bind">
        <fr:c x="1" y="1" w="13"/><fr:c x="14" y="1" w="11"/>
      </fr:grid>

    import org.orbeon.scaxon.Implicits.*

    it("must convert from 12 to 24 columns") {
      val result = TransformerUtils.extractAsMutableDocument(grid12).rootElement
      FormBuilder.migrateGridColumns(result, from = 12, to = 24)
      XFormsAPI.insert(into = result, origin = attributeInfo("columns", "24") )
      assertXMLElementsIgnoreNamespacesInScope(grid24Even, result)
    }

    it("must convert from 24 to 12 columns") {
      val result = TransformerUtils.extractAsMutableDocument(grid24Even).rootElement
      FormBuilder.migrateGridColumns(result, from = 24, to = 12)
      XFormsAPI.delete(result /@ "columns")
      assertXMLElementsIgnoreNamespacesInScope(grid12, result)
    }

    it("must report success to convert from 24 to 12 columns if cells are evenly aligned") {
      assert(FormBuilder.findGridColumnMigrationType(grid24Even, from = 24, to = 12).contains(FormBuilder.To12ColumnMigrationType))
    }

    it("must report failure to convert from 24 to 12 columns if cells are oddly aligned") {
      assert(FormBuilder.findGridColumnMigrationType(grid24Odd, from = 24, to = 12).isEmpty)
    }
  }

  describe("#7208: Keyboard shortcuts to move a grid line up/down") {

    // TODO: add more tests
    it("must move rows as expected") {
      withActionAndFBDoc(LinesDoc) { implicit ctx =>

        val gridElem =
          ctx.bodyElem descendant NodeInfoCell.GridTest head

        val (_, mapping) = Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false))

        val beforeS =
          """
            |ABC
            |DEc
            |FGc
            |""".stripMargin.trim

        assert(
          Cell.rowBands(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false).cells) ==
            IndexedSeq(Cell.RowBand(0, 2))
        )

        assert(
          FormBuilder.rowMove(
            gridId      = gridElem.id,
            fromRowPos0 = 0,
            toRowPos0   = 1
          ).isEmpty
        )

        assert(beforeS == Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mapping)._1)

        rowInsertBelow(gridElem, 2)
        val (_, mappingWithRow4) = Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mapping)

        val beforeWithRow4 =
          """
            |ABC
            |DEc
            |FGc
            |HIJ
          """.stripMargin.trim

        assert(beforeWithRow4 == Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mappingWithRow4)._1)

        assert(
          Cell.movableTargetRowIndices(
            Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false).cells,
            fromRowPos0 = 0
          ) == IndexedSeq(0, 3)
        )

        val undoMoveBandDown =
          FormBuilder.rowMove(
            gridId      = gridElem.id,
            fromRowPos0 = 0,
            toRowPos0   = 3
          )

        assert(undoMoveBandDown.contains(UndoAction.MoveRow(gridElem.id, 0, 1)))

        val afterBandDown =
          """
            |HIJ
            |ABC
            |DEc
            |FGc
          """.stripMargin.trim

        assert(afterBandDown == Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mappingWithRow4)._1)

        val redoMoveBandDown =
          FormBuilder.rowMove(
            gridId      = gridElem.id,
            fromRowPos0 = 1,
            toRowPos0   = 0
          )

        assert(redoMoveBandDown.contains(UndoAction.MoveRow(gridElem.id, 3, 0)))
        assert(beforeWithRow4 == Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mappingWithRow4)._1)

        val undoMoveRow4Up =
          FormBuilder.rowMove(
            gridId      = gridElem.id,
            fromRowPos0 = 3,
            toRowPos0   = 0
          )

        assert(undoMoveRow4Up.contains(UndoAction.MoveRow(gridElem.id, 1, 0)))
        assert(afterBandDown == Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mappingWithRow4)._1)

        FormBuilder.rowMove(
          gridId      = gridElem.id,
          fromRowPos0 = 0,
          toRowPos0   = 1
        )

        assert(beforeWithRow4 == Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mappingWithRow4)._1)

        rowInsertBelow(gridElem, 3)
        val (_, mappingWithRow5) = Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mappingWithRow4)

        val beforeWithRow5 =
          """
            |ABC
            |DEc
            |FGc
            |HIJ
            |KLM
          """.stripMargin.trim

        assert(beforeWithRow5 == Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mappingWithRow5)._1)

        val undoShiftBandToEnd =
          FormBuilder.rowMove(
            gridId      = gridElem.id,
            fromRowPos0 = 0,
            toRowPos0   = 4
          )

        assert(undoShiftBandToEnd.contains(UndoAction.MoveRow(gridElem.id, 0, 2)))

        val afterShiftBandToEnd =
          """
            |HIJ
            |KLM
            |ABC
            |DEc
            |FGc
          """.stripMargin.trim

        assert(afterShiftBandToEnd == Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mappingWithRow5)._1)

        FormBuilder.rowMove(
          gridId      = gridElem.id,
          fromRowPos0 = 2,
          toRowPos0   = 0
        )

        assert(beforeWithRow5 == Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mappingWithRow5)._1)
      }
    }

    it("must move rows in repeated grid as expected") {
      withActionAndFBDoc(LinesDoc) { implicit ctx =>

        val gridElem =
          findControlByName("repeated-grid").get

        val (_, mapping) = Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false))

        FormBuilder.rowMove(
          gridId      = gridElem.id,
          fromRowPos0 = 0,
          toRowPos0   = 1
        )

        val afterS1 =
          """
            |CD
            |AB
          """.stripMargin.trim

        assert(afterS1 == Cell.makeASCII(Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = true, transpose = false), mapping)._1)

        // Check that binds were reordered
        assert(List("my-repeated-text-area", "my-repeated-input") == findBindByName("my-repeated-input").get.getParent.child(*).map(b => controlNameFromId(b.id)))

        // Check holders were reordered
        val holderParents = findDataHolders("my-repeated-input").map(_.getParent)
        assert(holderParents.size == 2)

        holderParents.foreach { holderParent =>
          assert(List("my-repeated-text-area", "my-repeated-input") == holderParent.child(*).map(_.localname))
        }
      }
    }
  }

  describe("Cell vertical alignment") {
    it("must set, omit default top, and preserve vertical-align across grid operations") {
      withActionAndFBDoc(LinesDoc) { implicit ctx =>
        val gridElem = ctx.bodyElem descendant NodeInfoCell.GridTest head
        val cellElem = gridElem descendant NodeInfoCell.CellTest head

        // Default is None (top)
        assert(FormBuilder.cellVerticalAlign(cellElem).isEmpty)
        assert(cellElem.attValueOpt("vertical-align").isEmpty)

        // Setting top when already top is a no-op
        assert(FormBuilder.setCellVerticalAlign(cellElem, Some("top")).isEmpty)
        assert(cellElem.attValueOpt("vertical-align").isEmpty)

        // Set middle
        val undoMiddle = FormBuilder.setCellVerticalAlign(cellElem, Some("middle"))
        assert(undoMiddle.contains(UndoAction.CellVerticalAlign(cellElem.id, None)))
        assert(FormBuilder.cellVerticalAlign(cellElem).contains("middle"))
        assert(cellElem.attValueOpt("vertical-align").contains("middle"))

        // Setting middle again is a no-op
        assert(FormBuilder.setCellVerticalAlign(cellElem, Some("middle")).isEmpty)

        // Set bottom
        val undoBottom = FormBuilder.setCellVerticalAlign(cellElem, Some("bottom"))
        assert(undoBottom.contains(UndoAction.CellVerticalAlign(cellElem.id, Some("middle"))))
        assert(FormBuilder.cellVerticalAlign(cellElem).contains("bottom"))
        assert(cellElem.attValueOpt("vertical-align").contains("bottom"))

        // Migrating grid columns preserves vertical-align
        FormBuilder.migrateGridColumns(gridElem, from = 12, to = 24)
        assert(FormBuilder.cellVerticalAlign(cellElem).contains("bottom"))

        // Setting back to top removes the attribute
        val undoTop = FormBuilder.setCellVerticalAlign(cellElem, Some("top"))
        assert(undoTop.contains(UndoAction.CellVerticalAlign(cellElem.id, Some("bottom"))))
        assert(FormBuilder.cellVerticalAlign(cellElem).isEmpty)
        assert(cellElem.attValueOpt("vertical-align").isEmpty)
      }
    }
  }

  describe("Cell horizontal alignment and justification") {
    it("must resolve capabilities, omit defaults, and clean up horizontal-align on delete or incompatible conversion") {
      withActionAndFBDoc(TemplateWithSingleControlDoc) { implicit ctx =>
        val gridElem = ctx.bodyElem descendant NodeInfoCell.GridTest head
        val cellElem = (gridElem descendant NodeInfoCell.CellTest filter (_.hasChildElement)).head

        // Default text input (`xf:input`) is full-only (`none`)
        val inputCap = FormBuilder.cellHorizontalAlignCapability(cellElem)
        assert(! inputCap.supportsAlign)
        assert(! inputCap.supportsFull)
        assert(inputCap.capabilityName == "none")
        assert(FormBuilder.setCellHorizontalAlign(cellElem, Some("center")).isEmpty)
        assert(cellElem.attValueOpt("horizontal-align").isEmpty)

        // Convert control in cell to `fr:date` (flexible, default-width="full")
        val controlName = controlNameFromId((cellElem / *).head.id)
        FormBuilder.saveControlElemAtts(
          controlName     = controlName,
          controlElemAtts = elemToNodeInfo(<fr:date xmlns:fr="http://orbeon.org/oxf/xml/form-runner"/>)
        )

        val dateCap = FormBuilder.cellHorizontalAlignCapability(cellElem)
        assert(dateCap.supportsAlign)
        assert(dateCap.supportsFull)
        assert(dateCap.defaultAlign == "full")
        assert(FormBuilder.effectiveCellHorizontalAlign(cellElem) == "full")
        assert(FormBuilder.setCellHorizontalAlign(cellElem, Some("full")).isEmpty)

        // Set `center` on `fr:date`
        val undoCenter = FormBuilder.setCellHorizontalAlign(cellElem, Some("center"))
        assert(undoCenter.contains(UndoAction.CellHorizontalAlign(cellElem.id, None)))
        assert(cellElem.attValueOpt("horizontal-align").contains("center"))
        assert(FormBuilder.effectiveCellHorizontalAlign(cellElem) == "center")

        // Set `left` on `fr:date` (explicit because default is `full`)
        val undoLeft = FormBuilder.setCellHorizontalAlign(cellElem, Some("left"))
        assert(undoLeft.contains(UndoAction.CellHorizontalAlign(cellElem.id, Some("center"))))
        assert(cellElem.attValueOpt("horizontal-align").contains("left"))

        // Set back to `full` removes `@horizontal-align`
        val undoFull = FormBuilder.setCellHorizontalAlign(cellElem, Some("full"))
        assert(undoFull.contains(UndoAction.CellHorizontalAlign(cellElem.id, Some("left"))))
        assert(cellElem.attValueOpt("horizontal-align").isEmpty)

        // Convert to `fr:number-stepper` (flexible, default-width="natural" -> defaultAlign="left")
        FormBuilder.saveControlElemAtts(
          controlName     = controlName,
          controlElemAtts = elemToNodeInfo(<fr:number-stepper xmlns:fr="http://orbeon.org/oxf/xml/form-runner"/>)
        )
        val stepperCap = FormBuilder.cellHorizontalAlignCapability(cellElem)
        assert(stepperCap.supportsAlign && stepperCap.supportsFull && stepperCap.defaultAlign == "left")
        assert(FormBuilder.effectiveCellHorizontalAlign(cellElem) == "left")
        assert(FormBuilder.setCellHorizontalAlign(cellElem, Some("left")).isEmpty)
        assert(FormBuilder.setCellHorizontalAlign(cellElem, Some("full")).isDefined)
        assert(cellElem.attValueOpt("horizontal-align").contains("full"))

        // Convert to `fr:checkbox-input` (natural-only -> "full" is unsupported and normalized away)
        FormBuilder.saveControlElemAtts(
          controlName     = controlName,
          controlElemAtts = elemToNodeInfo(<fr:checkbox-input xmlns:fr="http://orbeon.org/oxf/xml/form-runner"/>)
        )
        val checkboxCap = FormBuilder.cellHorizontalAlignCapability(cellElem)
        assert(checkboxCap.supportsAlign && ! checkboxCap.supportsFull && checkboxCap.defaultAlign == "left")
        assert(cellElem.attValueOpt("horizontal-align").isEmpty)
        assert(FormBuilder.setCellHorizontalAlign(cellElem, Some("full")).isEmpty)
        assert(FormBuilder.setCellHorizontalAlign(cellElem, Some("right")).isDefined)
        assert(cellElem.attValueOpt("horizontal-align").contains("right"))

        // Deleting control within cell clears `@horizontal-align` and records it in `DeleteControl`
        val deleteUndoOpt = FormBuilder.deleteControlWithinCell(cellElem)
        assert(cellElem.attValueOpt("horizontal-align").isEmpty)
        assert(! FormBuilder.cellHorizontalAlignCapability(cellElem).supportsAlign)
        assert(deleteUndoOpt.exists {
          case UndoAction.DeleteControl(_, _, Some("right")) => true
          case _                                             => false
        })
      }
    }
  }
}