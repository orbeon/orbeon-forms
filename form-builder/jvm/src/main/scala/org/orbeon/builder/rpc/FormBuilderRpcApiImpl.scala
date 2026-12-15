/**
 * Copyright (C) 2017 Orbeon, Inc.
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
package org.orbeon.builder.rpc

import org.orbeon.datatypes.{AboveBelow, Direction}
import org.orbeon.oxf.fb.UndoAction.ControlSettings
import org.orbeon.oxf.fb.*
import org.orbeon.oxf.fr.FormRunnerCommon.*
import org.orbeon.oxf.fr.{FormRunner, FormRunnerParams}
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.analysis.controls.LHHA
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.NodeConversions
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.XFormsId

import scala.concurrent.Future


object FormBuilderRpcApiImpl extends FormBuilderRpcApi {

  private val EditorIdPrefix   = "fb-lhh-editor-for-"
  private val EditorIdPrefixes = List(LHHA.Label.entryName, LHHA.Hint.entryName) map (EditorIdPrefix + _ + '-')

  def unsupportedBrowser(browserName: String, browserVersion: Double): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()

    val rootElem = ctx.userAgentInstance.toList map (_.rootElement)

    XFormsAPI.setvalue(rootElem child "browser-name",         s"$browserName $browserVersion")
    XFormsAPI.setvalue(rootElem child "is-supported-browser", false.toString)
  }

  def formUpdateTitle(title: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    FormBuilder.setFormTitle(title).foreach(Undo.pushUserUndoAction)
  }

  def controlUpdateLabelOrHintOrText(controlId: String, lhha: String, value: String, isHTML: Boolean): Future[Unit] = Future.successful {

    implicit val ctx = FormBuilderDocContext()

    val staticControlId = XFormsId.getStaticIdFromId(controlId)

    // The target might be the control itself, a separate `<xf:label>` (`<name>-label`), or for grids with LHH in headers, an `xf:output` added to edit the LHH
    val strippedId =
      EditorIdPrefixes find staticControlId.startsWith match {
        case Some(prefix) => staticControlId.substring(prefix.size)
        case None         => staticControlId
      }

    org.orbeon.oxf.fr.ControlOps.controlNameFromControlOrLabelIdOpt(strippedId) foreach { controlName =>

      // The client might send this after the control is deleted and we don't want to crash
      FormRunner.findControlByName(controlName) foreach { controlElem =>

        val xcvElemOpt = ToolboxOps.controlOrContainerElemToXcv(controlElem)

        if (FormBuilder.setControlLabelHintHelpOrText(controlName, lhha, value, None, isHTML))
          xcvElemOpt foreach { xcvElem =>
            Undo.pushUserUndoAction(
              ControlSettings(
                controlName,
                controlName,
                xcvElem
              )
            )
          }
      }
    }
  }

  def controlDelete(controlId: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    resolveId(controlId) flatMap { controlElem =>
      FormBuilder.deleteControlWithinCell(controlElem.parentUnsafe, updateTemplates = true)
    } foreach
      Undo.pushUserUndoAction
  }

  def controlEditDetails(
    controlId      : String,
    initialTabOpt  : Option[Int],
    focusFormulaOpt: Option[String]
  ): Future[Unit] = Future.successful {
    val staticId = XFormsId.getStaticIdFromId(controlId)
    val resolvedStaticControlId =
      org.orbeon.oxf.fr.ControlOps.controlNameFromSeparateLabelIdOpt(staticId)
        .map(FormRunner.controlId)
        .getOrElse(staticId)

    XFormsAPI.dispatch(
      name       = "fb-show-dialog",
      targetId   = "dialog-control-settings",
      properties =
        Map("control-id" -> Some(resolvedStaticControlId))          ++
        initialTabOpt.map("initial-tab" -> Some(_))                 ++
        focusFormulaOpt.map("focus-formula" -> Some(_))             ++
        focusFormulaOpt.map(_ => "switch-to-formula" -> Some(false))
    )
  }

  def controlMoveLabelLeft(controlId: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    org.orbeon.oxf.fr.ControlOps.controlNameFromControlOrLabelIdOpt(controlId)
      .flatMap(FormRunner.findControlByName)
      .flatMap(FormBuilder.moveControlLabelToLeft(_, None))
      .foreach(Undo.pushUserUndoAction)
  }

  def controlMoveLabelTop(controlId: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    org.orbeon.oxf.fr.ControlOps.controlNameFromControlOrLabelIdOpt(controlId)
      .flatMap(FormRunner.findControlByName)
      .flatMap(FormBuilder.moveControlLabelToTop(_))
      .foreach(Undo.pushUserUndoAction)
  }

  def gridMoveLabelsLeft(gridId: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    resolveId(gridId).flatMap(FormBuilder.moveGridLabelsToLeft).foreach(Undo.pushUserUndoAction)
  }

  def gridMoveLabelsTop(gridId: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    resolveId(gridId).flatMap(FormBuilder.moveGridLabelsToTop).foreach(Undo.pushUserUndoAction)
  }

  def controlEditItems(controlId: String): Future[Unit] = Future.successful {
    XFormsAPI.dispatch(
      name       = "fb-show-dialog",
      targetId   = "dialog-itemsets",
      properties = Map(
        "control-element"      -> resolveId(controlId)(FormBuilderDocContext()),
        "control-effective-id" -> Some(controlId)
      )
    )
  }

  def controlDnD(controlId: String, destCellId: String, copy: Boolean): Future[Unit] = Future.successful {

    implicit val ctx              = FormBuilderDocContext()
    implicit val formRunnerParams = FormRunnerParams()

    val sourceCellElem = resolveId(controlId).get.parentUnsafe
    val targetCellElem = resolveId(destCellId).get

    ToolboxOps.dndControl(sourceCellElem, targetCellElem, copy) foreach Undo.pushUserUndoAction
  }

  def rowInsert(controlId: String, position: Int, aboveBelowString: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()

    val (_, undoAction) =
      AboveBelow.withName(aboveBelowString) match {
        case AboveBelow.Above => FormBuilder.rowInsertAbove(FormBuilder.containerById(controlId), position - 1)
        case AboveBelow.Below => FormBuilder.rowInsertBelow(FormBuilder.containerById(controlId), position - 1)
      }

    undoAction foreach Undo.pushUserUndoAction
  }

  def rowDelete(controlId: String, position: Int): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    if (FormBuilder.canDeleteRow(controlId, position - 1))
      FormBuilder.rowDelete(controlId, position - 1) foreach Undo.pushUserUndoAction
  }

  def rowMove(controlId: String, fromRowPos0: Int, toRowPos0: Int): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    FormBuilder.rowMove(controlId, fromRowPos0, toRowPos0) foreach Undo.pushUserUndoAction
  }

  def moveWall(cellId: String, startSide: Direction, target: Int): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    FormBuilder.moveWall(resolveId(cellId).get, startSide, target) foreach Undo.pushUserUndoAction
  }

  def mergeRight(cellId: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    FormBuilder.merge(resolveId(cellId).get, Direction.Right) foreach Undo.pushUserUndoAction
  }

  def mergeDown(cellId: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    FormBuilder.merge(resolveId(cellId).get, Direction.Down) foreach Undo.pushUserUndoAction
  }

  def splitX(cellId: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    FormBuilder.split(resolveId(cellId).get, Direction.Left, None) foreach Undo.pushUserUndoAction
  }

  def splitY(cellId: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    FormBuilder.split(resolveId(cellId).get, Direction.Up, None) foreach Undo.pushUserUndoAction
  }

  def cellSetVerticalAlign(cellId: String, verticalAlign: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    resolveId(cellId)
      .flatMap(FormBuilder.setCellVerticalAlign(_, verticalAlign.trimAllToOpt))
      .foreach(Undo.pushUserUndoAction)
  }

  def cellSetHorizontalAlign(cellId: String, horizontalAlign: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    resolveId(cellId)
      .flatMap(FormBuilder.setCellHorizontalAlign(_, horizontalAlign.trimAllToOpt))
      .foreach(Undo.pushUserUndoAction)
  }

  def sectionUpdateLabel(sectionId: String, label: String): Future[Unit] = Future.successful {
    val controlName = FormRunner.controlNameFromId(sectionId)
    val lhht        = LHHA.Label.entryName
    FormBuilderXPathApi.settingControlLabelHintHelpOrText(controlName, lhht, forceOptional = true) { implicit ctx: FormBuilderDocContext =>
      FormBuilder.setControlLabelHintHelpOrText(
        controlName = controlName,
        lhht        = lhht,
        value       = label,
        params      = None, // don't update params
        isHTML      = FormBuilder.isControlLhhatHtmlMediatype(controlName, lhht) // don't update mediatype
      )
    }
  }

  def containerEditDetails(containerId: String): Future[Unit] = Future.successful {
    XFormsAPI.dispatch(
      name       = "fb-show-dialog",
      targetId   = "dialog-container-settings",
      properties = Map("container" -> Some(FormBuilder.containerById(containerId)(FormBuilderDocContext())))
    )
  }

  def sectionMove(sectionId: String, directionString: String): Future[Unit] = Future.successful {

    implicit val ctx = FormBuilderDocContext()

    FormBuilder.moveSection(
      FormBuilder.containerById(sectionId),
      Direction.withName(directionString)
    ) foreach
      Undo.pushUserUndoAction
  }

  def sectionToggleOtherSections(sectionId: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    FormBuilder.toggleOtherSections(sectionId)
  }

  def sectionExpandAndSelect(sectionId: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    FormBuilder.expandAndSelectSection(sectionId)
  }

  def containerMove(
    containerId         : String,
    intoSectionIdOpt    : Option[String],
    afterContainerIdOpt : Option[String]
  ): Future[Unit] = Future.successful {

    implicit val ctx = FormBuilderDocContext()

    def resolveContainerNameOpt(idOpt: Option[String]): Option[Option[String]] =
      idOpt match {
        case None     => Some(None)
        case Some(id) => FormBuilder.findContainerById(id).flatMap(FormRunner.getControlNameOpt).map(Some.apply)
      }

    for {
      containerElem <- FormBuilder.findContainerById(containerId)
      intoOpt       <- resolveContainerNameOpt(intoSectionIdOpt)
      afterOpt      <- resolveContainerNameOpt(afterContainerIdOpt)
      undoAction    <- FormBuilder.moveContainerTo(containerElem, ContainerPosition(intoOpt, afterOpt))
    } Undo.pushUserUndoAction(undoAction)
  }

  def containerDelete(containerId: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    containerDeleteImpl(containerId)
  }

  private def containerDeleteImpl(containerId: String)(implicit ctx: FormBuilderDocContext): Unit = {

    val undoAction =
      if (FormRunner.IsGrid(FormBuilder.containerById(containerId)))
        FormBuilder.deleteGridByIdIfPossible(containerId)
      else
        FormBuilder.deleteSectionByIdIfPossible(containerId)

    undoAction foreach Undo.pushUserUndoAction
  }

  def containerCopy(containerId: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    containerCopyImpl(containerId)
    frc.successMessage(frc.currentFormResources / "copy" / "label" stringValue)
  }

  private def containerCopyImpl(containerId: String)(implicit ctx: FormBuilderDocContext): Unit =
    ToolboxOps.controlOrContainerElemToXcv(FormBuilder.containerById(containerId)) foreach ToolboxOps.writeXcvToClipboard

  def containerCut(containerId: String): Future[Unit] = Future.successful {

    implicit val ctx = FormBuilderDocContext()

    val containerElem = FormBuilder.containerById(containerId)

    if (FormBuilder.canDeleteContainer(containerElem)) {
      containerCopyImpl(containerId)
      containerDeleteImpl(containerId)
      frc.successMessage(frc.currentFormResources / "cut" / "label" stringValue)
    }
  }

  def containerMerge(containerId: String): Future[Unit] = Future.successful {
    implicit val ctx = FormBuilderDocContext()
    XFormsAPI.dispatch(
      name       = "fb-show-dialog",
      targetId   = "dialog-ids",
      properties = Map("container-id" -> Some(containerId), "action" -> Some("merge"))
    )
    frc.successMessage(frc.currentFormResources / "merge-section" / "label" stringValue)
  }

  def resolveId(id: String)(implicit ctx: FormBuilderDocContext): Option[NodeInfo] =
    FormRunner.findInViewTryIndex(XFormsId.getStaticIdFromId(id))

  def pasteItemsetFromClipboard(tsvString: String): Future[Unit] = Future.successful {

    val itemsNodeInfoOpt = parseTsvToItems(tsvString)

    XFormsAPI.dispatch(
      name       = "fb-paste-itemset-from-clipboard",
      targetId   = "dialog-itemsets",
      properties = Map("items" -> itemsNodeInfoOpt)
    )
  }

  def parseTsvToItems(
    tsvString: String,
  ): Option[Seq[NodeInfo]] = {
    val rows = parseTsv(tsvString)
    if (rows.isEmpty) {
      None
    } else {
      val parsedItems = rows.collect {
        case row if row.nonEmpty && row.exists(_.trim.nonEmpty) =>
          val label = row.headOption.getOrElse("")
          val value = row.lift(1).getOrElse("")
          val hint  = row.lift(2).getOrElse("")
          (label, value, hint)
      }
      if (parsedItems.isEmpty) {
        None
      } else {
        val newItems = parsedItems.map { case (label, value, hint) =>
          if (label.trim.nonEmpty && value.trim.isEmpty && hint.trim.isEmpty) {
            <item group="true">
              <label>{label}</label>
              <value/>
            </item>
          } else {
            <item>
              <label>{label}</label>
              <value>{value}</value>
              {
                hint.nonEmpty.list(<hint>{hint}</hint>)
              }
            </item>
          }
        }
        Some(newItems.map(NodeConversions.elemToNodeInfo))
      }
    }
  }

  private def parseTsv(tsv: String): Seq[Seq[String]] = {
    val rows = collection.mutable.Buffer[Seq[String]]()
    val currentCell = new StringBuilder()
    var inQuotes = false
    var row = collection.mutable.Buffer[String]()
    var i = 0
    val len = tsv.length

    while (i < len) {
      val c = tsv.charAt(i)
      if (inQuotes) {
        if (c == '"') {
          if (i + 1 < len && tsv.charAt(i + 1) == '"') {
            currentCell.append('"')
            i += 1
          } else {
            inQuotes = false
          }
        } else {
          currentCell.append(c)
        }
      } else {
        c match {
          case '"' =>
            inQuotes = true
          case '\t' =>
            row += currentCell.toString()
            currentCell.clear()
          case '\r' =>
            if (i + 1 < len && tsv.charAt(i + 1) == '\n') {
              i += 1
            }
            row += currentCell.toString()
            currentCell.clear()
            rows += row.toSeq
            row = collection.mutable.Buffer[String]()
          case '\n' =>
            row += currentCell.toString()
            currentCell.clear()
            rows += row.toSeq
            row = collection.mutable.Buffer[String]()
          case _ =>
            currentCell.append(c)
        }
      }
      i += 1
    }
    if (currentCell.nonEmpty || row.nonEmpty) {
      row += currentCell.toString()
      rows += row.toSeq
    }
    rows.toSeq
  }

  def listFormControls(): Future[List[FormControlSummary]] = Future.successful {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    val someResourcesMap =
      Some(FormBuilder.currentResources.child(*).map(r => r.localname -> r).toMap)

    FormRunner.getAllControlsWithIdsExcludeContainers.map { controlElem =>
      val controlName = FormRunner.controlNameFromId(controlElem.id)
      val label =
        FormBuilder.getControlResourceOrEmpty(
          controlName,
          "label",
          removeHtmlTags  = true,
          resourcesMapOpt = someResourcesMap
        )
      val sectionLabel =
        controlElem
          .ancestor(org.orbeon.oxf.fr.XMLNames.FRSectionTest)
          .headOption
          .map(sec => FormRunner.controlNameFromId(sec.id))
          .map { sectionName =>
            FormBuilder.getControlResourceOrEmpty(
              sectionName,
              "label",
              removeHtmlTags  = true,
              resourcesMapOpt = someResourcesMap
            )
          }
          .getOrElse("")

      FormControlSummary(
        controlName  = controlName,
        label        = label,
        sectionLabel = sectionLabel
      )
    }.toList
  }

  def selectControlByName(controlName: String, openSettings: Boolean): Future[Unit] = Future.successful {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    FormRunner.findControlIdByName(controlName).foreach { controlId =>
      FormBuilderXPathApi.selectCellForControlId(controlId)
      XFormsAPI.dispatch(
        name     = "fb-move-selected-cell-into-view",
        targetId = "fr-form-model"
      )
      if (openSettings) {
        XFormsAPI.dispatch(
          name       = "fb-show-dialog",
          targetId   = "dialog-control-settings",
          properties = Map("control-id" -> Some(controlId))
        )
      }
    }
  }

  def insertControlByBindingClassName(bindingClassName: String): Future[Option[String]] = Future.successful {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    val isReadonly = scala.util.Try(FormRunner.isReadonlyMode(FormRunnerParams())).getOrElse(false)
    val canInsert  =
      ! isReadonly &&
      ! FormBuilder.findSelectedCell.exists(FormRunner.isSectionTemplateContent) &&
      ToolboxOps.canInsertControl(ctx.bodyElem)

    if (canInsert) {
      val bindingOpt =
        ctx.componentBindings.find { b =>
          b.attValueOpt(XMLNames.FB -> "binding-class-name").contains(bindingClassName) &&
          ! (b / XMLNames.FBMetadataTest / XMLNames.FBToolboxTest).exists(_.attValueOpt("deprecated").contains("true"))
        }

      for {
        bindingElem <- bindingOpt
        _           <- ToolboxOps.insertNewControl(bindingElem)
        selectedTd  <- FormBuilder.findSelectedCell
      } yield {
        FormBuilder.selectStartCell(selectedTd)
        Option(FormBuilder.buildFormBuilderControlNamespacedIdOrEmpty(selectedTd.id)).getOrElse("")
      }
    } else {
      None
    }
  }
}