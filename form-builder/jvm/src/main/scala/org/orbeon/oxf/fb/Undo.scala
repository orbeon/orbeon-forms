/**
  * Copyright (C) 2017 Orbeon, Inc.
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
package org.orbeon.oxf.fb


import enumeratum.EnumEntry.Lowercase
import enumeratum.*
import org.orbeon.datatypes.{AboveBelow, Coordinate1, Direction}
import org.orbeon.oxf.xforms.NodeInfoFactory.*
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.SimplePath.*


case class ControlPosition  (gridName: String,     coordinate: Coordinate1)
case class ContainerPosition(into: Option[String], after: Option[String])

sealed trait UndoAction extends Product {
  val name: String = UndoAction.camelToResourceName(productPrefix)
}

object UndoAction {
  case class CellRect(x: Int, y: Int, w: Int, h: Int)
  case class Rename                (oldName    : String,            newName : String)     extends UndoAction
  case class DeleteControl         (position           : ControlPosition,
                                    xcv                : NodeInfo,
                                    cellHorizontalAlign: Option[String] = None)           extends UndoAction
  case class DeleteContainer       (position   : ContainerPosition, xcv     : NodeInfo)   extends UndoAction
  case class DeleteRow             (gridId     : String,
                                    xcv        : NodeInfo,
                                    rowPos     : Int)                                     extends UndoAction
  case class UndeleteRow           (gridId     : String,            rowPos: Int)          extends UndoAction
  case class MoveRow               (gridId     : String,
                                    fromRowPos : Int,
                                    toRowPos   : Int)                                     extends UndoAction
  case class InsertRow             (gridId     : String,
                                    rowPos     : Int,
                                    aboveBelow : AboveBelow)                              extends UndoAction

  case class MoveControl           (insert     : UndoAction,        delete  : UndoAction) extends UndoAction
  case class MoveContainer         (containerId: String,
                                    position   : ContainerPosition)                       extends UndoAction

  case class InsertControl         (controlId  : String)                                  extends UndoAction
  case class InsertSection         (sectionId  : String)                                  extends UndoAction
  case class InsertGrid            (gridId     : String)                                  extends UndoAction

  case class InsertSectionTemplate (sectionId  : String)                                  extends UndoAction
  case class MergeSectionTemplate  (sectionId  : String,
                                    xcv        : NodeInfo,
                                    prefix     : String,
                                    suffix     : String)                                  extends UndoAction

  case class UnmergeSectionTemplate(sectionId  : String,
                                    prefix     : String,
                                    suffix     : String)                                  extends UndoAction

  case class ControlSettings       (oldName            : String,
                                    newName            : String,
                                    xcv                : NodeInfo,
                                    cellVerticalAlign  : Option[String] = None,
                                    cellHorizontalAlign: Option[String] = None)           extends UndoAction

  case class MoveWall              (cellId     : String,
                                    startSide  : Direction,
                                    target     : Int)                                     extends UndoAction

  case class SplitCell             (cellId     : String,
                                    direction  : Direction)                               extends UndoAction

  case class MergeCell             (cellId     : String,
                                    direction  : Direction,
                                    size       : Int)                                     extends UndoAction

  case class MigrateGridColumns    (gridId     : String,
                                    from       : Int,
                                    to         : Int)                                     extends UndoAction

  case class ControlLhha           (controlName: String,
                                    lhht       : String,
                                    values     : List[(String, String)],
                                    isOptional : Boolean)                                 extends UndoAction

  case class ControlSettingsBatch  (actions        : List[UndoAction])                  extends UndoAction

  case class MoveControlLabel      (controlName    : String,
                                    toTop          : Boolean,
                                    origControlRect: CellRect,
                                    labelRectOpt   : Option[CellRect],
                                    splitOccurred  : Boolean)                           extends UndoAction

  case class MoveSeparateLhha      (lhhaId         : String,
                                    gridName       : String,
                                    fromCoord      : Coordinate1,
                                    toCoord        : Coordinate1)                       extends UndoAction

  case class CellVerticalAlign     (cellId          : String,
                                    verticalAlign   : Option[String])                     extends UndoAction

  case class CellHorizontalAlign   (cellId          : String,
                                    horizontalAlign : Option[String])                     extends UndoAction

  case class FormTitle             (lang            : String,
                                    titleOpt        : Option[String])                     extends UndoAction

  // From https://github.com/lloydmeta/enumeratum/blob/92b28ca1ceb72cebd58c1b3b1b763a6add875be3/enumeratum-core/src/main/scala/enumeratum/EnumEntry.scala#L34
  import java.util.regex.Pattern

  private val Pattern1    : Pattern = Pattern.compile("([A-Z]+)([A-Z][a-z])")
  private val Pattern2    : Pattern = Pattern.compile("([a-z\\d])([A-Z])")
  private val Replacement : String  = "$1-$2"

  private def camelToResourceName(name: String): String = {
    val first = Pattern1.matcher(name).replaceAll(Replacement)
    Pattern2.matcher(first).replaceAll(Replacement).toLowerCase
  }
}

object Undo {

  import Private.*

  sealed trait UndoOrRedo extends EnumEntry with Lowercase
    object UndoOrRedo extends Enum[UndoOrRedo] {

      val values = findValues

      case object Undo extends UndoOrRedo
      case object Redo extends UndoOrRedo
    }

  def pushUserUndoAction(action: UndoAction)(implicit ctx: FormBuilderDocContext): Unit = {
    pushAction(UndoOrRedo.Undo, action, action.name)
    clearStack(UndoOrRedo.Redo)
  }

  def pushAction(undoOrRedo: UndoOrRedo, action: UndoAction, name: String)(implicit ctx: FormBuilderDocContext): Unit = {

    val encoded = JsonConverter.encode(action)
    val undos   = ctx.undoRootElem / (undoOrRedo.entryName + "s")

    XFormsAPI.insert(
      into   = undos,
      after  = undos / *,
      origin = elementInfo(undoOrRedo.entryName, List(attributeInfo("name", name), encoded))
    )
  }

  def popUndoAction()(implicit ctx: FormBuilderDocContext): Option[UndoAction] =
    popAction(UndoOrRedo.Undo)

  def popRedoAction()(implicit ctx: FormBuilderDocContext): Option[UndoAction] =
    popAction(UndoOrRedo.Redo)

  private object JsonConverter {

    import scala.util.{Failure, Success, Try}

    import io.circe.generic.auto.*
    import io.circe.syntax.*
    import io.circe.parser

    import org.orbeon.xforms.XFormsCrossPlatformSupport.* // for `om.NodeInfo` encoder/decoder

    def encode(state: UndoAction) : String          = state.asJson.noSpaces
    def decode(jsonString: String): Try[UndoAction] = parser.decode[UndoAction](jsonString).fold(Failure.apply, Success.apply)
  }

  private object Private {

    def popAction(undoOrRedo: UndoOrRedo)(implicit ctx: FormBuilderDocContext): Option[UndoAction] = {
      ctx.undoRootElem / (undoOrRedo.entryName + "s") lastChildOpt * flatMap { lastUndoOrRedo =>

        val encoded = lastUndoOrRedo.stringValue
        val result  = JsonConverter.decode(encoded).toOption

        XFormsAPI.delete(lastUndoOrRedo)
        result
      }
    }

    def clearStack(undoOrRedo: UndoOrRedo)(implicit ctx: FormBuilderDocContext): Unit =
      XFormsAPI.delete(ctx.undoRootElem / (undoOrRedo.entryName + "s") / *)
  }
}
