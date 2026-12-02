/**
  * Copyright (C) 2020 Orbeon, Inc.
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
package org.orbeon.facades

import org.scalajs.dom
import org.scalajs.dom.html

import scala.scalajs.js
import scala.scalajs.js.annotation.JSGlobal

@js.native
trait Ladda extends js.Object {
  def start()                    : Unit    = js.native
  def setProgress(width: Double) : Unit    = js.native
  def stop()                     : Unit    = js.native
  def toggle()                   : Unit    = js.native
  def isLoading()                : Boolean = js.native
  def remove()                   : Unit    = js.native
}

@js.native
@JSGlobal("Ladda")
object Ladda extends js.Object {
  def create(button: html.Element): Ladda = js.native
}

@js.native
trait CodeMirrorPos extends js.Object {
  val line: Int = js.native
  val ch  : Int = js.native
}

@js.native
trait CodeMirrorTextMarker extends js.Object {
  def clear(): Unit = js.native
}

@js.native
trait CodeMirrorScrollbarAnnotation extends js.Object {
  def update(annotations: js.Array[js.Object]): Unit = js.native
  def clear(): Unit = js.native
}

@js.native
@JSGlobal("CodeMirror")
object CodeMirror extends js.Object {
  val Pass: js.Any = js.native
}

@js.native
@JSGlobal("CodeMirror")
class CodeMirror(
  elem: dom.Element,
  config: js.Dictionary[js.Any]
) extends js.Object {
  def getOption(key: String): js.Any = js.native
  def setOption(key: String, value: js.Any): Unit = js.native
  def getValue(): String = js.native
  def setValue(value: String): Unit = js.native
  def refresh(): Unit = js.native
  def focus(): Unit = js.native
  def on(event: String, handler: js.Function): Unit = js.native
  def off(event: String, handler: js.Function): Unit = js.native
  def getSelection(): String = js.native
  def getCursor(start: js.UndefOr[String] = js.undefined): CodeMirrorPos = js.native
  def setSelection(anchor: CodeMirrorPos, head: CodeMirrorPos): Unit = js.native
  def scrollIntoView(range: js.Object, margin: js.UndefOr[Double] = js.undefined): Unit = js.native
  def replaceRange(
    replacement: String,
    from       : CodeMirrorPos,
    to         : CodeMirrorPos,
    origin     : js.UndefOr[String] = js.undefined
  ): Unit = js.native
  def markText(from: CodeMirrorPos, to: CodeMirrorPos, options: js.Object): CodeMirrorTextMarker = js.native
  def addOverlay(overlay: js.Object): Unit = js.native
  def removeOverlay(overlay: js.Object): Unit = js.native
  def operation[T](f: js.Function0[T]): T = js.native
  def getWrapperElement(): html.Element = js.native
  def annotateScrollbar(options: js.Object): CodeMirrorScrollbarAnnotation = js.native
}
