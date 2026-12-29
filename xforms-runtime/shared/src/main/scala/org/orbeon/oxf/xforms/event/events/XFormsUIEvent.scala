/**
 * Copyright (C) 2010 Orbeon, Inc.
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
package org.orbeon.oxf.xforms.event.events

import org.orbeon.oxf.xforms.analysis.controls.LHHA
import org.orbeon.oxf.xforms.control.{XFormsControl, XFormsSingleNodeControl}
import org.orbeon.oxf.xforms.event.XFormsEvent.*
import org.orbeon.oxf.xforms.event.{EventCollector, XFormsEvent}


/**
 * Base class for UI events, that is events only dispatched to controls.
 */
abstract class XFormsUIEvent(
  eventName         : String,
  val targetControl : XFormsControl,
  properties        : PropertyGetter,
  bubbles           : Boolean,
  cancelable        : Boolean
) extends XFormsEvent(
  eventName,
  targetControl,
  properties,
  bubbles,
  cancelable
) {

  def this(eventName: String, target: XFormsControl, properties: PropertyGetter) =
    this(eventName, target, properties, bubbles = true, cancelable = false)

  require(targetControl ne null)

  override def lazyProperties = getters(this, XFormsUIEvent.Getters)
  override def newPropertyName(name: String) = XFormsUIEvent.Deprecated.get(name) orElse super.newPropertyName(name)
}

private object XFormsUIEvent {

  val Deprecated = Map(
    "target-ref" -> "xxf:binding",
    "alert"      -> "xxf:alert",
    "label"      -> "xxf:label",
    "hint"       -> "xxf:hint",
    "help"       -> "xxf:help"
  )

  val Getters = Map[String, XFormsUIEvent => Option[Any]](
    "target-ref"                -> binding,
    xxfName("binding")          -> binding,
    xxfName("control-position") -> controlPosition,
    "label"                     -> label,
    xxfName("label")            -> label,
    "help"                      -> help,
    xxfName("help")             -> help,
    "hint"                      -> hint,
    xxfName("hint")             -> hint,
    "alert"                     -> alert,
    xxfName("alert")            -> alert,
    xxfName("level")            -> level
  )

  def binding(e: XFormsUIEvent) = Option(e.targetControl.bindingEvenIfNonRelevant)

  def controlPosition(e: XFormsUIEvent) =
    e.targetControl.container.partAnalysis.getControlPosition(e.targetControl.getPrefixedId)

  // Use `directOrByLocalLhhaValue` for label/help/hint (consistent with `xxf:label()`/`xxf:help()`/`xxf:hint()`),
  // so inner controls targeted by `xxbl:label-for` inherit the outer component's LHHA.
  // Keep `getAlert` for `alert` so inner controls bound to the outer node without their own `<xf:alert>` do not
  // inherit the outer alert and emit duplicate errors in `fr:error-summary`.
  def label(e: XFormsUIEvent): Option[String] = e.targetControl.directOrByLocalLhhaValue(LHHA.Label, EventCollector.Throw)
  def help(e: XFormsUIEvent) : Option[String] = e.targetControl.directOrByLocalLhhaValue(LHHA.Help,  EventCollector.Throw)
  def hint(e: XFormsUIEvent) : Option[String] = e.targetControl.directOrByLocalLhhaValue(LHHA.Hint,  EventCollector.Throw)
  def alert(e: XFormsUIEvent): Option[String] = e.targetControl.getAlert(EventCollector.Throw)

  def level(e: XFormsUIEvent): Option[String] = e.targetControl match {
    case c: XFormsSingleNodeControl => c.alertLevel map (_.entryName)
    case _                          => None
  }
}