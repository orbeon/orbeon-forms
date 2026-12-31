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
package org.orbeon.xforms

import io.udash.wrappers.jquery.JQueryPromise
import org.log4s.Logger
import org.orbeon.facades.{Bowser, HTMLDialogElement}
import org.orbeon.xforms.facade.BootstrapTip
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.LoggerFactory
import org.orbeon.oxf.util.MarkupUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomSupport.*
import org.scalajs.dom
import org.scalajs.dom.html.Element
import org.scalajs.dom.{DocumentReadyState, html}
import org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.*
import shapeless.syntax.typeable.*

import scala.collection.immutable
import scala.concurrent.duration.{span as _, *}
import scala.concurrent.{Future, Promise}
import scala.scalajs.js
import scala.scalajs.js.timers.SetTimeoutHandle
import scala.scalajs.js.{timers, |}


object LoadingStatus {

  private val StatusElementId        = "orbeon-loading-status"
  private val LoadingMessage         = "Loading"
  private val LoadingCompleteMessage = "Loading complete"
  private var requestCount           = 0

  private def loadingMessage        : String = rMessage("data-r-loading"         ).getOrElse(LoadingMessage)
  private def loadingCompleteMessage: String = rMessage("data-r-loading-complete").getOrElse(LoadingCompleteMessage)

  private def rMessage(attName: String): Option[String] =
    dom.document.querySelectorOpt(s"[$attName]").flatMap(_.attValueOpt(attName))

  def init(): Unit =
    statusElement

  def show(): Unit = {
    requestCount += 1
    if (requestCount == 1)
      statusElement.textContent = loadingMessage
  }

  def hide(): Unit = {
    requestCount -= 1
    if (requestCount == 0)
      statusElement.textContent = loadingCompleteMessage
  }

  private def statusElement: html.Element =
    dom.document.getElementByIdOpt(StatusElementId).getOrElse {
      val div = dom.document.createDivElement
      div.id = StatusElementId
      div.setAttribute("role", "status")
      div.setAttribute("aria-live", "polite")
      div.setAttribute("aria-atomic", "true")
      div.classList.add("sr-only")
      dom.document.body.appendChild(div)
      div
    }
}

object XFormsUI {

  val logger: Logger = LoggerFactory.createLogger("org.orbeon.xforms.XFormsUI")

  import Private.*

  // Algorithm for a single repeated checkbox click:
  //
  // - always remember the last clicked checkbox, whether with shift or not or checked or not
  // - if an unchecked box is clicked with shift, ensure all the checkboxes in the range are unchecked
  // - if a checked box is clicked with shift, ensure all the checkboxes in the range are checked
  //
  // This matches what GMail does AFAICT.

  val ClassNameToId: Map[String, String] = Map(
    "label"   -> (Constants.LhhacSeparator + "l"),
    "hint"    -> (Constants.LhhacSeparator + "t"),
    "help"    -> (Constants.LhhacSeparator + "p"),
    "alert"   -> (Constants.LhhacSeparator + "a"),
    "control" -> (Constants.LhhacSeparator + "c")
  )

  def findControlLHHA(control: html.Element, lhhaType: String): Option[html.Element] = {

    // Search by id first
    // See https://github.com/orbeon/orbeon-forms/issues/793
    def byIdOpt: Option[html.Element] =
      dom
        .document
        .getElementByIdOpt(XFormsId.appendToEffectiveId(control.id, ClassNameToId(lhhaType)))

    // Search just under the control element, excluding elements with an LHHA id, as they might be for a nested
    // control if we are a grouping control. Test on `LhhacSeparator` as e.g. portals might add their own id.
    // See: https://github.com/orbeon/orbeon-forms/issues/1206
    def directChildOpt: Option[html.Element] =
      control
        .childrenT
        .find(c => c.hasClass("xforms-" + lhhaType) && ! c.id.contains(Constants.LhhacSeparator))

    // If the control is an LHHA, which happens for LHHA outside of the control, when the control is in a repeat
    def isLhhaOpt: Option[html.Element] =
      control.hasClass("xforms-" + lhhaType).option(control)

    byIdOpt
      .orElse(directChildOpt)
      .orElse(isLhhaOpt)
  }

  private def setMessage(control: html.Element, lhhaType: String, message: String): Unit =
    findControlLHHA(control, lhhaType) match {
      case Some(lhhaElement) =>
        lhhaElement.innerHTML = message
        // Help: https://github.com/orbeon/orbeon-forms/issues/4062
        // Hint: setRelevant() runs before the hint text is set, so the class must be updated here (#8030)
        if (lhhaType == "help" || lhhaType == "hint")
          lhhaElement.toggleClass("xforms-disabled", message.isAllBlank)
      case None =>
        // Handle placeholder
        if ((lhhaType == "label" || lhhaType == "hint") &&
            control.hasAnyClass("xforms-input", "xforms-textarea", "xforms-secret"))
          control.queryNestedElems[html.Element]("input, textarea").headOption match {
            case Some(e: html.Input)    => e.placeholder = message
            case Some(e: html.TextArea) => e.placeholder = message
            case _ =>
          }
    }

  def getLabelMessage(control: html.Element): String =
    if (control.hasAnyClass("xforms-trigger", "xforms-submit"))
      findControlLHHA(control, "control").map(_.innerHTML).getOrElse("")
    else if (control.hasClass("xforms-dialog"))
      control.childrenT.headOption.map(_.innerHTML).getOrElse("")
    else if (control.hasClass("xforms-group-appearance-xxforms-fieldset"))
      control.childrenT.headOption.map(_.innerHTML).getOrElse("")
    else
      findControlLHHA(control, "label")
        .orElse(control.attValueOpt("data-orbeon-label-id").flatMap(dom.document.getElementByIdOpt))
        .map(_.innerHTML)
        .getOrElse("")

  def setLabelMessage(control: html.Element, message: String): Unit =
    if (control.hasAnyClass("xforms-trigger", "xforms-submit"))
      setMessage(control, "control", message)
    else if (control.hasClass("xforms-dialog"))
      control.childrenT.headOption.foreach(_.innerHTML = message)
    else if (control.hasClass("xforms-group-appearance-xxforms-fieldset"))
      control.childrenT.headOption.foreach(_.innerHTML = message)
    else if (control.hasClass("xforms-output-appearance-xxforms-download"))
      control.childrenT.headOption.foreach(_.innerHTML = message)
    else
      setMessage(control, "label", message)

  def getHelpMessage(control: html.Element): String =
    findControlLHHA(control, "help") match {
      case None => ""
      case Some(helpElement) =>
        if (helpElement.hasClass("xforms-control"))
          helpElement.innerHTML
        else
          helpElement.textContent
    }

  def setHelpMessage(control: html.Element, message: String): Unit = {
    val escapedMessage = message.escapeXmlMinimal
    setMessage(control, "help", escapedMessage)
    setTooltipMessage(control, escapedMessage, Globals.helpTooltipForControl)
  }

  def getAlertMessage(control: html.Element): String =
    findControlLHHA(control, "alert").map(_.innerHTML).getOrElse("")

  def setAlertMessage(control: html.Element, message: String): Unit = {
    setMessage(control, "alert", message)
    setTooltipMessage(control, message, Globals.alertTooltipForControl)
  }

  private val OrbeonHintDatasetKey                    = "orbeonHint"
  private val OrbeonKeyboardShortcutDisplayDatasetKey = "orbeonKeyboardShortcutDisplay"

  private def combineHintAndShortcut(hint: String, shortcut: String): String =
    if (hint.isAllBlank)
      ""
    else if (shortcut.isAllBlank)
      hint
    else
      s"$hint ($shortcut)"

  private def getTriggerEffectiveHint(buttonOrAnchor: html.Element): String =
    combineHintAndShortcut(
      hint     = buttonOrAnchor.dataset.getOrElse(OrbeonHintDatasetKey, buttonOrAnchor.title),
      shortcut = buttonOrAnchor.dataset.getOrElse(OrbeonKeyboardShortcutDisplayDatasetKey, "")
    )

  def setTriggerShortcutDisplay(buttonOrAnchor: html.Element, shortcut: String): Unit = {
    if (! buttonOrAnchor.dataset.contains(OrbeonHintDatasetKey))
      buttonOrAnchor.dataset(OrbeonHintDatasetKey) = buttonOrAnchor.title
    buttonOrAnchor.dataset(OrbeonKeyboardShortcutDisplayDatasetKey) = shortcut

    val effectiveMessage = getTriggerEffectiveHint(buttonOrAnchor)
    buttonOrAnchor.closestOpt(".xforms-trigger, .xforms-submit") match {
      case Some(control) =>
        val tooltips = Globals.hintTooltipForControl
        if (tooltips.get(control.id).orNull == null)
          buttonOrAnchor.title = effectiveMessage
        setTooltipMessage(control, effectiveMessage, tooltips)
      case None =>
        buttonOrAnchor.title = effectiveMessage
    }
  }

  def clearTriggerNativeTitleForTooltip(buttonOrAnchor: html.Element): Unit = {
    if (! buttonOrAnchor.dataset.contains(OrbeonHintDatasetKey))
      buttonOrAnchor.dataset(OrbeonHintDatasetKey) = buttonOrAnchor.title
    buttonOrAnchor.title = ""
  }

  def getNonAllBlankHintMessage(control: html.Element): String =
    findNonAllBlankHintMessage(control).getOrElse("")

  def findNonAllBlankHintMessage(control: html.Element): Option[String] =
    if (control.hasAnyClass("xforms-trigger", "xforms-submit"))
      control
        .queryNestedElems[html.Element]("button, a")
        .headOption
        .map(getTriggerEffectiveHint)
        .flatMap(_.trimAllToOpt)
    else
      findControlLHHA(control, "hint")
        .map(_.innerHTML)
        .flatMap(_.trimAllToOpt)

  def setHintMessage(control: html.Element, message: String): Unit = {
    val tooltips = Globals.hintTooltipForControl
    tooltips.get(control.id).filter(_ != null).foreach { tip =>
      if (! control.contains(tip.target)) {
        tip.destroy()
        tooltips.put(control.id, null)
      }
    }
    val effectiveMessage =
      if (control.hasAnyClass("xforms-trigger", "xforms-submit")) {
        control.queryNestedElems[html.Element]("button, a").headOption match {
          case Some(buttonOrAnchor) =>
            buttonOrAnchor.dataset(OrbeonHintDatasetKey) = message
            val combined = getTriggerEffectiveHint(buttonOrAnchor)
            if (tooltips.get(control.id).orNull == null)
              buttonOrAnchor.title = combined
            combined
          case None =>
            message
        }
      } else {
        setMessage(control, "hint", message)
        message
      }
    setTooltipMessage(control, effectiveMessage, tooltips)
  }

  private def setTooltipMessage(control: html.Element, message: String, tooltipForControl: js.Dictionary[BootstrapTip]): Unit =
    tooltipForControl.get(control.id).filter(_ != null).foreach { tip =>
      if (message == "") {
        tip.disable()
        tip.hide()
      } else {
        tip.updateTitle(message)
        tip.enable()
      }
    }

  def updateVisited(control: html.Element, newVisited: Boolean): Unit = {
    control.toggleClass("xforms-visited", newVisited)
    findControlLHHA(control, "alert").foreach { alertElement =>
      if (alertElement.id.nonAllBlank)
        alertElement.toggleClass("xforms-visited", newVisited)
    }
  }

  def updateRequiredEmpty(control: html.Element, emptyAttr: String): Unit = {
    val isRequired = control.hasClass("xforms-required")
    control.toggleClass("xforms-empty",  isRequired && emptyAttr == "true")
    control.toggleClass("xforms-filled", isRequired && emptyAttr == "false")
  }

  val CaseSelectedClass   = "xforms-case-selected"
  val CaseDeselectedClass = "xforms-case-deselected"
  val CaseCollapsingClass = "xforms-case-collapsing"

  def hasActiveCaseAnimations: Boolean =
    activeCaseAnimations.nonEmpty

  def afterCaseAnimationsF: Future[Unit] =
    if (activeCaseAnimations.isEmpty)
      Future.unit
    else
      Future.sequence(activeCaseAnimations.values.map(_.promise.future).toList).map(_ => ())

  def beginControlDetails(): Unit = {
    inControlDetailsBatch = true
    pendingCaseAnimations = Nil
  }

  def endControlDetails(): Unit = {
    val batch = pendingCaseAnimations
    inControlDetailsBatch = false
    pendingCaseAnimations = Nil

    if (batch.nonEmpty)
      runPendingCaseAnimations(batch)
  }

  def toggleCase(controlId: String, visible: Boolean): Unit = {

    val caseBeginId = s"xforms-case-begin-$controlId"
    val caseEndId   = s"xforms-case-end-$controlId"
    val caseBegin   = dom.document.getElementByIdT(caseBeginId)

    (Iterator(caseBegin) ++ caseBegin.nextElementSiblings.takeWhile(_.id != caseEndId))
      .foreach { el =>
        if (el.id != caseBeginId && el.hasClass("xxforms-animate") && inControlDetailsBatch && canAnimate(el)) {
          recordPendingCaseAnimation(el, visible)
        } else {
          stopActiveAnimation(el, flushDom = true)
          updateCaseClasses(el, visible)
        }
      }
  }

  def flushActiveCaseAnimationsIn(container: dom.Element): Unit =
    activeCaseAnimations.keys.toList.foreach { activeEl =>
      if ((container eq activeEl) || container.contains(activeEl))
        stopActiveAnimation(activeEl, flushDom = true)
    }

  // Handle `<xxf:inner-html>` on an `xxf:update="full"` `<xf:switch>` element, animating expand/collapse when
  // transitioning between a case with an `.xxforms-animate` direct child and a case without one.
  // Returns `true` if handled, `false` if the caller should fall back to standard replacement.
  def handleFullUpdateSwitchInnerHtml(
    switchEl     : html.Element,
    innerHTML    : String,
    onDestroy    : () => Unit,
    onInitAndPost: () => Unit
  ): Boolean =
    if (! (switchEl.hasClass("xforms-switch") && inControlDetailsBatch && canAnimate(switchEl) && ! switchEl.hasClass("xforms-disabled"))) {
      false
    } else {
      val initialAnimElOpt = directCaseSelectedOpt(switchEl).flatMap(directAnimatedChildOpt)

      // Capture mid-flight geometry before cancelling any active animation on this switch's case element
      val interruptedOpt =
        initialAnimElOpt.flatMap { activeEl =>
          activeCaseAnimations.get(activeEl).map { active =>
            val h  = activeEl.getBoundingClientRect().height
            val cs = dom.window.getComputedStyle(activeEl)
            (h, cs.paddingTop, cs.paddingBottom, active.visible)
          }
        }

      // Stop & flush any active animation on `initialAnimElOpt` (and on any nested switches inside `switchEl`)
      // so deferred `destroy()` calls always run while controls are still connected in the DOM.
      initialAnimElOpt.foreach(stopActiveAnimation(_, flushDom = true))
      flushActiveCaseAnimationsIn(switchEl)

      val oldCaseSelectedOpt = directCaseSelectedOpt(switchEl)
      val oldAnimElOpt       = oldCaseSelectedOpt.flatMap(directAnimatedChildOpt)

      val template = dom.document.createElement("template").asInstanceOf[dom.HTMLTemplateElement]
      template.innerHTML = innerHTML
      val newContent = template.content

      val newCaseSelectedOpt = directCaseSelectedOpt(newContent)
      val newAnimElOpt       = newCaseSelectedOpt.flatMap(directAnimatedChildOpt)

      (oldCaseSelectedOpt, oldAnimElOpt, newCaseSelectedOpt, newAnimElOpt) match {
        case (Some(_), None, Some(_), Some(newAnimEl)) =>
          // Expand: insert and initialize immediately so child XBL widgets render before `targetHeight` is measured
          onDestroy()
          switchEl.replaceChildren(newContent)
          onInitAndPost()

          val startStateOpt = interruptedOpt.collect { case (h, pt, pb, false) => (h, pt, pb) }
          recordPendingFullUpdateExpand(newAnimEl, startStateOpt)
          true

        case (Some(_), Some(oldAnimEl), Some(_), None) =>
          // Collapse: defer `onDestroy()` and DOM replacement until animation completes (or is flushed)
          val startStateOpt = interruptedOpt.collect { case (h, pt, pb, true) => (h, pt, pb) }
          recordPendingFullUpdateCollapse(
            oldAnimEl     = oldAnimEl,
            startStateOpt = startStateOpt,
            flushDom      = () => {
              onDestroy()
              switchEl.replaceChildren(newContent)
              onInitAndPost()
            }
          )
          true

        case _ =>
          onDestroy()
          switchEl.replaceChildren(newContent)
          onInitAndPost()
          true
      }
    }

  def setFocus(controlId: String): Unit = {

    // Wait until `load` event to set focus, as dialog in control the control is present might not be visible until then
    // And on mobile, don't set the focus on page load, as a heuristic to avoid showing the soft keyboard on page load
    if (dom.document.readyState != DocumentReadyState.complete) {
      if (! Bowser.mobile.contains(true))
        dom.window.addEventListener("load", (_: dom.Event) => setFocus(controlId))
      return
    }

    // Don't bother focusing if the control is already focused. This also prevents issues with `maskFocusEvents`,
    // whereby `maskFocusEvents` could be set to `true` below, but then not cleared back to false if no focus event
    // is actually dispatched.
    if (Globals.currentFocusControlId == controlId)
      return

    val control = dom.document.getElementByIdT(controlId)

    Globals.currentFocusControlId      = controlId
    Globals.currentFocusControlElement = control
    Globals.maskFocusEvents            = true

    if (
      control.hasAnyClass("xforms-select-appearance-full", "xforms-select1-appearance-full") ||
      control.hasAllClasses("xforms-input", "xforms-type-boolean")
    ) {
      val nestedInputs = control.queryNestedElems[html.Input]("input")
      nestedInputs
        .find(_.checked)
        .orElse(nestedInputs.headOption)
        .foreach(_.focus())
    } else if (XFormsXbl.isFocusable(control)) {
      XFormsXbl.findInstanceForControl(control).foreach { instance =>
        if (XFormsXbl.isObjectWithMethod(instance, "xformsFocus"))
          instance.asInstanceOf[js.Dynamic].xformsFocus()
        else if (XFormsXbl.isObjectWithMethod(instance, "setFocus"))
          instance.asInstanceOf[js.Dynamic].setFocus()
      }
    } else {

      def fromVisibleHtmlFormField: Option[html.Element] =
        control.queryNestedElems[html.Element](
          "input, textarea, select, button:not(.xforms-help), a"
        ).find(_.isVisible)

      def fromVisibleTabindex: Option[Element] =
        control.queryNestedElems[html.Element](
          "[tabindex]:not([tabindex = '-1'])"
        ).find(_.isVisible)

      fromVisibleHtmlFormField.orElse(fromVisibleTabindex) match {
        case Some(elem) => elem.focus()
        case None       => Globals.maskFocusEvents = false // don't mask the focus event since we won't receive it
      }
    }

    // 2023-01-12: Don't do this for static readonly controls.
    // Save current value as server value. We usually do this on focus, but for control where we set the focus
    // with `xf:setfocus`, we still receive the focus event when the value changes, but after the change event
    // (which means we then don't send the new value to the server).
    if (! control.classList.contains("xforms-static") && ServerValueStore.getOpt(controlId).isEmpty)
      ServerValueStore.set(controlId, getCurrentValue(control))
  }

  def removeFocus(controlId: String): Unit = {

    if (Globals.currentFocusControlId == null)
      return

    val control = dom.document.getElementByIdT(controlId)

    if (
      control.hasAnyClass("xforms-select-appearance-full", "xforms-select1-appearance-full") ||
      control.hasAllClasses("xforms-input", "xforms-type-boolean")
    ) {
      control
        .queryNestedElems[html.Input]("input")
        .foreach(_.blur())
    } else if (XFormsXbl.isFocusable(control)) {
      XFormsXbl.findInstanceForControl(control).foreach { instance =>
        if (XFormsXbl.isObjectWithMethod(instance, "xformsBlur"))
          instance.asInstanceOf[js.Dynamic].xformsBlur()
      }
    } else {
      control
        .queryNestedElems[html.Element]("input textarea select button a")
        .headOption
        .foreach(_.blur())
    }

    Globals.currentFocusControlId      = null
    Globals.currentFocusControlElement = null
  }

  def setConstraintLevel(control: html.Element, newLevel: String): Unit = {

    val alertActive = newLevel != ""

    def toggleCommonClasses(element: html.Element): Unit = {
      element.toggleClass("xforms-invalid", newLevel == "error")
      element.toggleClass("xforms-warning", newLevel == "warning")
      element.toggleClass("xforms-info",    newLevel == "info")
    }

    toggleCommonClasses(control)

    findControlLHHA(control, "alert").foreach { alertElement =>
      alertElement.toggleClass("xforms-active", alertActive)
      if (alertElement.id.nonAllBlank)
        toggleCommonClasses(alertElement)
    }

    Globals.alertTooltipForControl.get(control.id).filter(_ != null).foreach { alertTooltip =>
      if (! alertActive) {
        // Prevent the tooltip from becoming visible on mouseover
        alertTooltip.disable()
        // If visible, hide the tooltip right away, otherwise it will only be hidden a few seconds later
        alertTooltip.hide()
      } else {
        alertTooltip.enable()
      }
    }
  }

  private def setDisabledOnFormElement(element: html.Element, disabled: Boolean): Unit =
    if (disabled)
      element.setAttribute("disabled", "disabled") // Q: Could use `element.disabled = disabled`?
    else
      element.removeAttribute("disabled")

  private def setReadonlyOnFormElement(element: html.Element, readonly: Boolean): Unit =
    if (readonly)
      element.setAttribute("readonly", "readonly") // Q: Could use `element.readonly = readonly`?
    else
      element.removeAttribute("readonly")

  def setRelevant(control: html.Element, isRelevant: Boolean): Unit =
    if (control.hasClass("xforms-group-begin-end")) {
      XFormsUiFlatNesting.setRelevant(control, isRelevant)
    } else {

      val elementsToUpdate =
        control ::
        findControlLHHA(control, "label").toList :::
        findControlLHHA(control, "alert").toList :::
        (! isRelevant || (isRelevant && getHelpMessage(control).nonAllBlank))
          .flatList(findControlLHHA(control, "help").toList) :::
        (! isRelevant || (isRelevant && findNonAllBlankHintMessage(control).isDefined))
          .flatList(findControlLHHA(control, "hint").toList)

      elementsToUpdate.foreach { element =>
        element.toggleClass("xforms-disabled", ! isRelevant)
      }

      if (! isRelevant)
        hideTooltipsIn(control)
    }

  def findRepeatDelimiter(formId: String, repeatId: String, iteration: Int): html.Element = {
    val form                  = Page.getXFormsFormFromNamespacedIdOrThrow(formId)
    var parentRepeatIndexes   = ""
    var currentId             = repeatId
    var continue              = true
    while (continue) {
      form.repeatTreeChildToParent.get(currentId) match {
        case None         => continue = false
        case Some(parent) =>
          val separator =
            if (form.repeatTreeChildToParent.get(parent).isEmpty)
              Constants.RepeatSeparatorString
            else
              Constants.RepeatIndexSeparatorString
          parentRepeatIndexes = separator + form.repeatIndexes.getOrElse(parent, 0) + parentRepeatIndexes
          currentId = parent
      }
    }
    var cursor: dom.Node = dom.document.getElementById(s"repeat-begin-$repeatId$parentRepeatIndexes")
    if (cursor eq null) return null
    var cursorPosition = 0
    var done = false
    while (!done) {
      while (!(cursor.isInstanceOf[html.Element] && cursor.asInstanceOf[html.Element].hasClass("xforms-repeat-delimiter"))) {
        cursor = cursor.nextSibling
        if (cursor eq null)
          return null
      }
      cursorPosition += 1
      if (cursorPosition == iteration)
        done = true
      else {
        cursor = cursor.nextSibling
        if (cursor eq null)
          return null
      }
    }
    cursor.asInstanceOf[html.Element]
  }

  def setRepeatIterationRelevance(formID: String, repeatID: String, iteration: String, relevant: Boolean): Unit =
    XFormsUiFlatNesting.setRelevant(
      node       = findRepeatDelimiter(formID, repeatID, iteration.toInt),
      isRelevant = relevant
    )

  def setReadonly(control: html.Element, isReadonly: Boolean): Unit = {

    control.toggleClass("xforms-readonly", isReadonly)

    if (control.hasClass("xforms-group-begin-end")) {
      // Case of group delimiters
      // Readonliness is not inherited by controls inside the group, so we are just updating the class on the begin-marker
    } else if (control.hasAnyClass("xforms-input", "xforms-secret")) {
      control.queryNestedElems[html.Input]("input", includeSelf = true)
        .foreach(setReadonlyOnFormElement(_, isReadonly))
    } else if (control.hasAnyClass("xforms-select1-appearance-full", "xforms-select-appearance-full")) {
      // Radio buttons or checkboxes
      // Update disabled on input fields
      // See:
      // - https://github.com/orbeon/orbeon-forms/issues/5595
      // - https://github.com/orbeon/orbeon-forms/issues/5427
      control.queryNestedElems[html.Input]("input", includeSelf = false)
        .foreach(setDisabledOnFormElement(_, isReadonly))
    } else if (
      control.hasAnyClass(
        "xforms-select-appearance-compact",
        "xforms-select1-appearance-minimal",
        "xforms-select1-appearance-compact"
      )) {
        control.queryNestedElems[html.Select]("select", includeSelf = false).headOption
          .foreach(setDisabledOnFormElement(_, isReadonly))
    } else if (control.hasAnyClass("xforms-output", "xforms-group")) {
      // NOP
    } else if (control.hasClass("xforms-upload")) {
      control.queryNestedElems[html.Element](".xforms-upload-select", includeSelf = false).headOption
        .foreach(setDisabledOnFormElement(_, isReadonly))
    } else if (control.hasClass("xforms-textarea")) {
      control.queryNestedElems[html.TextArea]("textarea", includeSelf = false).headOption
        .foreach(setReadonlyOnFormElement(_, isReadonly))
    } else if (control.hasAnyClass("xforms-trigger", "xforms-submit")) {
      control.queryNestedElems[html.Button]("button", includeSelf = false).headOption
        .foreach(setDisabledOnFormElement(_, isReadonly))
    }
  }

  def getCurrentValue(control: html.Element): js.UndefOr[String] =
    if ((
      control.hasClass("xforms-input") && ! control.hasAnyClass("xforms-type-boolean", "xforms-static")) ||
      control.hasClass("xforms-secret")
    ) {
      // Simple input
      control.queryNestedElems[html.Input]("input", includeSelf = true).head.value
    } else if (
      ! control.hasClass("xforms-static") && (
        control.hasAnyClass(
          "xforms-select-appearance-full",
          "xforms-select1-appearance-full",
          "xforms-type-boolean"
        ) ||
          control.hasAllClasses("xforms-input", "xforms-type-boolean")
      )
    ) {
      // Checkboxes, radio buttons, boolean input
      val spanValue =
        control.queryNestedElems[html.Input]("input", includeSelf = false)
          .filter(_.checked)
          .map(_.value)
          .mkString(" ")

      // For boolean inputs, if the checkbox isn't checked, then the value is false
      if (spanValue.isEmpty && control.hasAllClasses("xforms-input", "xforms-type-boolean"))
        false.toString
      else
        spanValue
    } else if (
      ! control.hasClass("xforms-static") &&
      control.hasAnyClass(
        "xforms-select-appearance-compact",
        "xforms-select1-appearance-minimal",
        "xforms-select1-appearance-compact"
      )
    ) {
      // Drop-down and list
      val selectOpt = control.queryNestedElems[html.Select]("select", includeSelf = false).headOption
      selectOpt match {
        case Some(select) =>
          val selectedValues =
            for {
              option <- select.options
              if option.selected
            } yield
              option.value
          selectedValues.mkString(" ")
        case None => ""
      }
    } else if (control.hasClass("xforms-textarea") && ! control.hasClass("xforms-static")) {
      // Text area
      control.queryNestedElems[html.TextArea]("textarea", includeSelf = true).head.value
    } else if (
      control.hasClass("xforms-output")                                                    ||
      control.hasAllClasses("xforms-input", "xforms-static")                               ||
      control.hasAllClasses("xforms-textarea", "xforms-static")                            ||
      (control.hasClass("xforms-static") && control.querySelectorOpt(".xforms-field").isDefined)
    ) {
      // Output and static input
      control.querySelectorOpt(".xforms-output-output, .xforms-field") match {
        case Some(output: html.Image) if control.hasClass("xforms-mediatype-image")        => output.src
        case Some(output: html.Video) if control.hasClass("xforms-mediatype-video")        => output.childrenT.head.getAttribute("src")
        case Some(output: html.Audio) if control.hasClass("xforms-mediatype-audio")        => output.childrenT.head.getAttribute("src")
        case Some(_)      if control.hasClass("xforms-output-appearance-xxforms-download") => null
        case Some(output) if control.hasClass("xforms-mediatype-text-html")                => output.innerHTML
        case Some(output)                                                                  => output.textContent
        case None                                                                          => js.undefined
      }
    } else if (XFormsXbl.isComponent(control)) {
      // With `javascript-lifecycle`, the server controls when companion instances are created (`xxf:init`) and
      // destroyed (`relevant="false"`). Reading a value must not create an instance. Otherwise, when a control becomes
      // non-relevant, we would recreate the instance we just destroyed, with attributes which don't make sense anymore
      // (e.g. an empty theme for `fr:code-mirror`), and this instance would be reused when the control becomes
      // relevant again. See #8001.
      val instanceOpt =
        if (XFormsXbl.isJavaScriptLifecycle(control))
          XFormsXbl.findExistingInstanceForControl(control)
        else
          XFormsXbl.findInstanceForControl(control)
      instanceOpt match {
        case Some(instance) if XFormsXbl.isObjectWithMethod(instance, "xformsGetValue") =>
          instance.xformsGetValue()
        case _ =>
          js.undefined
      }
    } else {
      js.undefined
    }

  def handleShiftSelection(clickEvent: dom.MouseEvent, controlElem: html.Element): Unit =
    if (controlElem.hasClass("xforms-select-appearance-full")) {
      // Only for "checkbox" controls
      val checkboxInputs = controlElem.queryNestedElems[html.Input]("input", includeSelf = false)
      if (XFormsId.hasEffectiveIdSuffix(controlElem.id) && checkboxInputs.length == 1) {
        // Click on a single repeated checkbox

        val checkboxElem = checkboxInputs.head

        if (clickEvent.getModifierState("Shift")) {
          // Just got shift-selected

          val newCheckboxChecked = checkboxElem.checked

          def findControlIdsToUpdate(leftId: XFormsId, rightId: XFormsId): Option[immutable.IndexedSeq[String]] =
            if (leftId.isRepeatNeighbor(rightId) && leftId.iterations.last != rightId.iterations.last) {

              val indexes =
                if (leftId.iterations.last > rightId.iterations.last)
                  rightId.iterations.last + 1 to leftId.iterations.last
                else
                  leftId.iterations.last until rightId.iterations.last

              Some(indexes map (index => leftId.copy(iterations = leftId.iterations.init :+ index).toEffectiveId))
            } else {
              None
            }

          for {
            (lastControlElem, _) <- lastCheckboxChecked
            targetId             = XFormsId.fromEffectiveId(controlElem.id)
            controlIds           <- findControlIdsToUpdate(XFormsId.fromEffectiveId(lastControlElem.id), targetId)
            controlId            <- controlIds
            controlElem          <- dom.document.getElementByIdOpt(controlId)
            checkboxValue        <-
              if (newCheckboxChecked)
                controlElem.queryNestedElems[html.Input]("input", includeSelf = false).headOption.map(_.value)
              else
                Some("")
          } locally {
            DocumentAPI.setValue(controlId, checkboxValue)
          }
        }

        // Update selection no matter what
        lastCheckboxChecked = Some(controlElem -> checkboxElem)

      } else if (checkboxInputs.nonEmpty) {
        // Within a single group of checkboxes

        // LATER: could support click on `<span>` inside `<label>`
        clickEvent.target.narrowTo[html.Input] foreach { currentCheckboxElem =>
          if (clickEvent.getModifierState("Shift"))
            for {
              case (lastControlElem, lastCheckboxElem) <- lastCheckboxChecked
              if lastControlElem.id == controlElem.id
              allCheckboxes                       = checkboxInputs.toList
              lastIndex                           = allCheckboxes.indexWhere(_.value == lastCheckboxElem.value)
              if lastIndex >= 0
              currentIndex                        = allCheckboxes.indexWhere(_.value == currentCheckboxElem.value)
              if currentIndex >= 0 && currentIndex != lastIndex
              curentIndex                         <- if (currentIndex < lastIndex) currentIndex + 1 to lastIndex else lastIndex until currentIndex
              checkboxToUpdate                    = allCheckboxes(curentIndex)
            } locally {
              checkboxToUpdate.checked = currentCheckboxElem.checked
            }

          // Update selection no matter what
          lastCheckboxChecked = Some(controlElem -> currentCheckboxElem)
        }
      } else {
        lastCheckboxChecked = None
      }
    } else {
      lastCheckboxChecked = None
    }

  // Update `xforms-selected`/`xforms-deselected` classes on the parent `<span>` element
  def setRadioCheckboxClasses(target: html.Element): Unit =
    for (checkboxInput <- target.queryNestedElems[html.Input]("input[type = 'checkbox'], input[type = 'radio']", includeSelf = false))
      setOneRadioCheckboxClasses(checkboxInput)

  def setOneRadioCheckboxClasses(checkboxInput: html.Input): Unit = {
    var parentSpan = checkboxInput.parentElement // boolean checkboxes are directly inside a `span`
    if (parentSpan.tagName.equalsIgnoreCase("label"))
      parentSpan = parentSpan.parentElement      // while `xf:select` checkboxes have a `label` in between

    parentSpan.toggleClass("xforms-selected",   checkboxInput.checked)
    parentSpan.toggleClass("xforms-deselected", ! checkboxInput.checked)
  }

  var modalProgressPanelShown: Boolean = false

  def fieldValueChanged(targetElem: html.Element): Unit =
    Page.findXFormsFormFromHtmlElem(targetElem).foreach { form =>
      // https://github.com/orbeon/orbeon-forms/issues/6960
      if (form.allowClientDataStatus)
        form.formDataSafe = false

      // https://github.com/orbeon/orbeon-forms/issues/6975
      val matchesServerValue =
        ServerValueStore.getOpt(targetElem.id).exists(getCurrentValue(targetElem).contains)
      form.onControlValueInput(targetElem.id, matchesServerValue)
    }

  def displayModalProgressPanel(): Unit =
    if (! modalProgressPanelShown) {

      modalProgressPanelShown = true

      // Take out the focus from the current control
      // See https://github.com/orbeon/orbeon-forms/issues/4511
      val focusControlIdOpt =
        Option(Globals.currentFocusControlId) map { focusControlId =>
          removeFocus(focusControlId)
          focusControlId
        }

      val timerIdOpt =
        if (isIOS && getZoomLevel != 1.0) {
          resetIOSZoom()
            Some(
              timers.setTimeout(200.milliseconds) {
                showModalProgressPanelRaw()
              }
            )
        } else {
          showModalProgressPanelRaw()
          None
        }

      AjaxClient.ajaxResponseReceivedForCurrentEventQueueF("modal panel") foreach { details =>

        // Hide the modal progress panel, unless the server tells us to do a submission or load, so we don't want
        // to remove it otherwise users could start interacting with a page which is going to be replaced shortly.
        //
        // We remove the modal progress panel before handling DOM response, as script actions may dispatch
        // events and we don't want them to be filtered. If there are server events, we don't remove the
        // panel until they have been processed, i.e. the request sending the server events returns.
        val mustHideModalPanel =
          ! (
            // `exists((//xxf:submission, //xxf:load)[empty(@target) and empty(@show-progress)])`
            details.responseXML.getElementsByTagNameNS(Namespaces.XXF, "submission").iterator ++
              details.responseXML.getElementsByTagNameNS(Namespaces.XXF, "load").iterator exists
              (e => ! e.hasAttribute("target") && e.getAttribute("show-progress") != "false")
          )

        if (mustHideModalPanel)
          hideModalProgressPanel(timerIdOpt, focusControlIdOpt)
      }
    }

  def isIOS: Boolean =
    dom.document.body.hasClass(Constants.XFormsIosClass)

  def getZoomLevel: Double =
    dom.document.documentElement.clientWidth.toDouble / dom.window.innerWidth

  def resetIOSZoom(): Unit = {
    Option(dom.document.querySelector("meta[name = 'viewport']")).foreach { viewPortMeta =>
      viewPortMeta.attValueOpt("content").foreach { contentAttribute =>

        val MaximumScale = "maximum-scale"

        val pairsNoMaximumScale =
          contentAttribute
            .splitTo[List](",;")
            .map(_.splitTo[List]("="))
            .collect {
              case List(NonAllBlank(key), NonAllBlank(value)) if key != MaximumScale => key -> value
            }

        def makeParamString(p: List[(String, String)]) =
          p.map(kv => s"${kv._1}=${kv._2}").mkString(",")

        // 2024-09-20: Not sure why we did things this way
        viewPortMeta.setAttribute("content", makeParamString((MaximumScale -> "1.0") :: pairsNoMaximumScale))
        viewPortMeta.setAttribute("content", makeParamString(pairsNoMaximumScale))
      }
    }
  }

  def showDialogForInit(dialogId: String, neighborIdOpt: Option[String]): Unit =
    showDialog(dialogId, neighborIdOpt, "showDialogForInitWithNeighbor")

  // Server telling us to show the dialog
  def showDialog(controlId: String, neighborIdOpt: Option[String], reason: String): Unit = {
    val dialogElem = dom.document.getElementById(controlId).asInstanceOf[HTMLDialogElement]
    dialogElem.showModal()
    dialogElem.addEventListener("cancel" , dialogCancelListener )
    dialogElem.addEventListener("keydown", dialogKeydownListener)
    moveInspectorInto(dialogElem)
  }

  // Server telling us to hide the dialog
  def hideDialog(id: String, formId: String): Unit = {
    val dialogElem = dom.document.getElementById(id).asInstanceOf[HTMLDialogElement]
    dialogElem.removeEventListener("cancel" , dialogCancelListener )
    dialogElem.removeEventListener("keydown", dialogKeydownListener)
    Help.hideHelpPopoversIn(dialogElem)
    hideTooltipsIn(dialogElem)
    dialogElem.close()
    moveInspectorOutOf(dialogElem, dom.document.getElementByIdOpt(formId))
  }

  def hideTooltipsIn(container: dom.Element): Unit = {
    List(
      Globals.hintTooltipForControl,
      Globals.alertTooltipForControl,
      Globals.helpTooltipForControl
    ).foreach { dict =>
      dict.foreach { case (controlId, tip) =>
        if (
          tip != null && (
            controlId == container.id          ||
            (container eq tip.target)          ||
            container.contains(tip.target)
          )
        )
          tip.hide()
      }
    }
    ItemHint.hideActiveIn(container)
  }

  // Nothing of the page shows above a modal dialog. So the inspector moves into a dialog when it opens, and back to its
  // previous place when the dialog closes. That place can be another dialog.
  def moveInspectorInto(dialogElem: dom.Element): Unit =
    dom.document.getElementByIdOpt(InspectorId).foreach { inspectorElem =>
      inspectorElem.parentElementOpt.filter(_ ne dialogElem).foreach { placeElem =>
        inspectorPlaces ::= dialogElem -> placeElem
        dialogElem.appendChild(inspectorElem)
      }
    }

  def moveInspectorOutOf(dialogElem: dom.Element, defaultPlaceElemOpt: => Option[dom.Element]): Unit = {
    val (places, otherPlaces) = inspectorPlaces.partition(_._1 eq dialogElem)
    inspectorPlaces = otherPlaces
    dialogElem.querySelectorOpt(s"#$InspectorId").foreach { inspectorElem =>
      places.headOption.map(_._2).filter(_.isConnected).orElse(defaultPlaceElemOpt).foreach(_.appendChild(inspectorElem))
    }
  }

  def showModalProgressPanelImmediate(): Unit =
    showModalProgressPanelRaw()

  def hideModalProgressPanelImmediate(): Unit =
    hideModalProgressPanelRaw()

  def maybeFutureToScalaFuture(promiseOrUndef: js.UndefOr[js.Promise[Unit] | JQueryPromise[js.Function1[js.Any, js.Any], js.Any]]): Future[Unit] = {

    val promiseOrUndefDyn = promiseOrUndef.asInstanceOf[js.Dynamic]

    if (XFormsXbl.isObjectWithMethod(promiseOrUndefDyn, "done")) {
      // JQuery future or similar
      val promise = Promise[Unit]()
      promiseOrUndef
        .asInstanceOf[JQueryPromise[js.Function1[js.Any, js.Any], js.Any]]
        .done((_: js.Any) => { promise.success(()); () })
      promise.future
    } else if (XFormsXbl.isObjectWithMethod(promiseOrUndefDyn, "then")) {
      // JavaScript future
      promiseOrUndef.asInstanceOf[js.Promise[Unit]].toFuture
    } else {
      // Not a future
      Future.unit
    }
  }

  private object Private {

    private val CaseAnimationDurationMs = 160.0
    private val CaseAnimationEasing     = "cubic-bezier(0.22, 1, 0.36, 1)"

    case class ActiveCaseAnimation(
      el        : html.Element,
      visible   : Boolean,
      animation : js.Dynamic,
      onFlushDom: () => Unit,
      promise   : Promise[Unit]
    )

    case class PendingCaseAnimation(
      el              : html.Element,
      visible         : Boolean,
      startHeightOpt  : Option[Double],
      startPadTopOpt  : Option[String],
      startPadBotOpt  : Option[String],
      alreadyDisabled : Set[html.Element],
      flushDom        : () => Unit
    )

    val InspectorId = "orbeon-inspector"

    // For each open dialog which took the inspector, the element which had it before. The last dialog comes first.
    var inspectorPlaces: List[(dom.Element, dom.Element)] = Nil

    var inControlDetailsBatch : Boolean                               = false
    var pendingCaseAnimations : List[PendingCaseAnimation]            = Nil
    var activeCaseAnimations  : Map[html.Element, ActiveCaseAnimation] = Map.empty

    def updateCaseClasses(el: html.Element, visible: Boolean): Unit = {
      el.toggleClass(CaseSelectedClass,   visible)
      el.toggleClass(CaseDeselectedClass, ! visible)
    }

    private def prefersReducedMotion: Boolean = {
      val winDyn = dom.window.asInstanceOf[js.Dynamic]
      (! js.isUndefined(winDyn.matchMedia)) &&
        winDyn.matchMedia("(prefers-reduced-motion: reduce)").matches.asInstanceOf[Boolean]
    }

    def canAnimate(el: html.Element): Boolean =
      ! js.isUndefined(el.asInstanceOf[js.Dynamic].animate) && ! prefersReducedMotion

    def stopActiveAnimation(animEl: html.Element, flushDom: Boolean): Unit =
      activeCaseAnimations.get(animEl).foreach { active =>
        activeCaseAnimations -= animEl
        if (flushDom)
          active.onFlushDom()
        active.animation.cancel()
        active.promise.trySuccess(())
      }

    def directCaseSelectedOpt(parent: dom.Node): Option[html.Element] =
      parent.childNodes.iterator.collectFirst {
        case el: html.Element if el.hasClass(CaseSelectedClass) => el
      }

    def directAnimatedChildOpt(caseSpan: html.Element): Option[html.Element] =
      caseSpan.childrenT.find(_.hasClass("xxforms-animate"))

    def flushRelatedActiveAnimations(el: html.Element): Unit =
      activeCaseAnimations.keys.toList.foreach { activeEl =>
        if (activeEl != el && (el.contains(activeEl) || activeEl.contains(el)))
          stopActiveAnimation(activeEl, flushDom = true)
      }

    def recordPendingFullUpdateExpand(
      newAnimEl    : html.Element,
      startStateOpt: Option[(Double, String, String)]
    ): Unit = {
      flushRelatedActiveAnimations(newAnimEl)
      pendingCaseAnimations =
        pendingCaseAnimations.filterNot(_.el == newAnimEl) :+
          PendingCaseAnimation(
            el              = newAnimEl,
            visible         = true,
            startHeightOpt  = startStateOpt.map(_._1),
            startPadTopOpt  = startStateOpt.map(_._2),
            startPadBotOpt  = startStateOpt.map(_._3),
            alreadyDisabled = Set.empty,
            flushDom        = () => ()
          )
    }

    def recordPendingFullUpdateCollapse(
      oldAnimEl    : html.Element,
      startStateOpt: Option[(Double, String, String)],
      flushDom     : () => Unit
    ): Unit = {
      flushRelatedActiveAnimations(oldAnimEl)
      val (startHeight, startPadTop, startPadBot) =
        startStateOpt.getOrElse {
          val h  = oldAnimEl.getBoundingClientRect().height
          val cs = dom.window.getComputedStyle(oldAnimEl)
          (h, cs.paddingTop, cs.paddingBottom)
        }
      val alreadyDisabled =
        (oldAnimEl :: oldAnimEl.querySelectorAllT(".xforms-disabled").toList)
          .filter(_.hasClass("xforms-disabled"))
          .toSet
      pendingCaseAnimations =
        pendingCaseAnimations.filterNot(_.el == oldAnimEl) :+
          PendingCaseAnimation(
            el              = oldAnimEl,
            visible         = false,
            startHeightOpt  = Some(startHeight),
            startPadTopOpt  = Some(startPadTop),
            startPadBotOpt  = Some(startPadBot),
            alreadyDisabled = alreadyDisabled,
            flushDom        = flushDom
          )
    }

    def recordPendingCaseAnimation(el: html.Element, visible: Boolean): Unit = {

      // If any descendant or ancestor has an active animation from a previous batch, stop it first
      flushRelatedActiveAnimations(el)

      val (interruptedHeightOpt, interruptedPadTopOpt, interruptedPadBotOpt) =
        activeCaseAnimations.get(el) match {
          case Some(_) =>
            val h      = el.getBoundingClientRect().height
            val cs     = dom.window.getComputedStyle(el)
            val padTop = cs.paddingTop
            val padBot = cs.paddingBottom
            stopActiveAnimation(el, flushDom = true)
            (Some(h), Some(padTop), Some(padBot))
          case None =>
            (None, None, None)
        }

      val (startHeightOpt, startPadTopOpt, startPadBotOpt, alreadyDisabled) =
        if (! visible) {
          val h = interruptedHeightOpt.getOrElse(el.getBoundingClientRect().height)
          val (padTop, padBot) =
            (interruptedPadTopOpt, interruptedPadBotOpt) match {
              case (Some(pt), Some(pb)) => (pt, pb)
              case _ =>
                val cs = dom.window.getComputedStyle(el)
                (cs.paddingTop, cs.paddingBottom)
            }
          val disabled =
            (el :: el.querySelectorAllT(".xforms-disabled").toList)
              .filter(_.hasClass("xforms-disabled"))
              .toSet
          (Some(h), Some(padTop), Some(padBot), disabled)
        } else {
          // Apply `xforms-case-selected` now (unless an ancestor in this batch is collapsing) so that any child XBL
          // components initialized later in `handleControlDetails` see their container as visible.
          if (! pendingCaseAnimations.exists(p => ! p.visible && p.el.contains(el)))
            updateCaseClasses(el, visible = true)
          (interruptedHeightOpt, interruptedPadTopOpt, interruptedPadBotOpt, Set.empty[html.Element])
        }

      pendingCaseAnimations =
        pendingCaseAnimations.filterNot(_.el == el) :+
          PendingCaseAnimation(
            el              = el,
            visible         = visible,
            startHeightOpt  = startHeightOpt,
            startPadTopOpt  = startPadTopOpt,
            startPadBotOpt  = startPadBotOpt,
            alreadyDisabled = alreadyDisabled,
            flushDom        = () => updateCaseClasses(el, visible)
          )
    }

    def runPendingCaseAnimations(batch: List[PendingCaseAnimation]): Unit = {

      val (innerItems, outerItems) =
        batch.partition { item =>
          batch.exists(other => (other.el ne item.el) && other.el.contains(item.el))
        }

      case class PreparedCaseAnimation(
        el        : html.Element,
        visible   : Boolean,
        fromFrame : js.Object,
        toFrame   : js.Object,
        onFlushDom: () => Unit
      )

      // Pass 1: apply DOM class updates before reading layout
      val ExpandItemsWithDescendants =
        outerItems.collect {
          case outer if outer.visible =>
            val descendantItems = innerItems.filter(inner => outer.el.contains(inner.el))
            descendantItems.foreach(_.flushDom())
            outer.flushDom()
            outer
        }

      val CollapseItemsWithFlush =
        outerItems.collect {
          case outer if ! outer.visible =>
            val descendantItems = innerItems.filter(inner => outer.el.contains(inner.el))
            val startHeight     = outer.startHeightOpt.getOrElse(0.0)
            val flushClasses    = () => {
              descendantItems.foreach(_.flushDom())
              outer.flushDom()
            }

            if (! outer.el.isConnected || startHeight <= 0.5) {
              flushClasses()
              None
            } else {
              val newlyDisabled =
                (outer.el :: outer.el.querySelectorAllT(".xforms-disabled").toList)
                  .filter(e => e.hasClass("xforms-disabled") && ! outer.alreadyDisabled.contains(e))

              newlyDisabled.foreach(_.classList.remove("xforms-disabled"))
              outer.el.classList.add(CaseCollapsingClass)
              outer.el.setAttribute("inert", "")

              var flushed = false
              val onFlushDom = () =>
                if (! flushed) {
                  flushed = true
                  outer.el.classList.remove(CaseCollapsingClass)
                  outer.el.removeAttribute("inert")
                  newlyDisabled.foreach(_.classList.add("xforms-disabled"))
                  flushClasses()
                }

              val startPadTop = outer.startPadTopOpt.getOrElse("0px")
              val startPadBot = outer.startPadBotOpt.getOrElse("0px")

              Some(
                PreparedCaseAnimation(
                  el         = outer.el,
                  visible    = false,
                  fromFrame  = js.Dynamic.literal(
                    height        = s"${startHeight}px",
                    paddingTop    = startPadTop,
                    paddingBottom = startPadBot,
                    opacity       = 1.0,
                    overflow      = "hidden"
                  ),
                  toFrame    = js.Dynamic.literal(
                    height        = "0px",
                    paddingTop    = "0px",
                    paddingBottom = "0px",
                    opacity       = 0.0,
                    overflow      = "hidden"
                  ),
                  onFlushDom = onFlushDom
                )
              )
            }
        }.flatten

      // Pass 2: measure target heights/paddings for expanding items in a single layout pass
      val PreparedExpandItems =
        ExpandItemsWithDescendants.flatMap { outer =>
          if (outer.el.isConnected) {
            val targetHeight = outer.el.getBoundingClientRect().height
            if (targetHeight > 0.5) {
              val cs           = dom.window.getComputedStyle(outer.el)
              val targetPadTop = cs.paddingTop
              val targetPadBot = cs.paddingBottom
              val fromHeight   = outer.startHeightOpt.map(h => Math.min(h, targetHeight)).getOrElse(0.0)
              val fromPadTop   = outer.startPadTopOpt.getOrElse("0px")
              val fromPadBot   = outer.startPadBotOpt.getOrElse("0px")
              val fromOpacity  = if (targetHeight > 0.0) Math.min(1.0, fromHeight / targetHeight) else 0.0

              Some(
                PreparedCaseAnimation(
                  el         = outer.el,
                  visible    = true,
                  fromFrame  = js.Dynamic.literal(
                    height        = s"${fromHeight}px",
                    paddingTop    = fromPadTop,
                    paddingBottom = fromPadBot,
                    opacity       = fromOpacity,
                    overflow      = "hidden"
                  ),
                  toFrame    = js.Dynamic.literal(
                    height        = s"${targetHeight}px",
                    paddingTop    = targetPadTop,
                    paddingBottom = targetPadBot,
                    opacity       = 1.0,
                    overflow      = "hidden"
                  ),
                  onFlushDom = () => ()
                )
              )
            } else {
              None
            }
          } else {
            None
          }
        }

      // Pass 3: start all WAAPI animations
      (PreparedExpandItems ++ CollapseItemsWithFlush).foreach { prepared =>
        startWaapiCaseAnimation(
          el         = prepared.el,
          visible    = prepared.visible,
          fromFrame  = prepared.fromFrame,
          toFrame    = prepared.toFrame,
          onFlushDom = prepared.onFlushDom
        )
      }
    }

    private def startWaapiCaseAnimation(
      el        : html.Element,
      visible   : Boolean,
      fromFrame : js.Object,
      toFrame   : js.Object,
      onFlushDom: () => Unit
    ): Unit = {
      val promise = Promise[Unit]()
      val anim    = el.asInstanceOf[js.Dynamic].animate(
        js.Array(fromFrame, toFrame),
        js.Dynamic.literal(
          duration = CaseAnimationDurationMs,
          easing   = CaseAnimationEasing
        )
      )

      activeCaseAnimations += (el -> ActiveCaseAnimation(el, visible, anim, onFlushDom, promise))

      val onComplete: js.Function1[js.Any, js.Any] = (_: js.Any) => {
        if (activeCaseAnimations.get(el).exists(_.animation eq anim)) {
          activeCaseAnimations -= el
          onFlushDom()
          promise.trySuccess(())
          if (activeCaseAnimations.isEmpty)
            XFormsUiEvents.componentChangedLayoutCB.fire(())
        }
        ()
      }
      anim.finished.`then`(onComplete, onComplete)
    }

    // Global information about the last checkbox to check
    // TODO: This be by form.
    var lastCheckboxChecked: Option[(html.Element, html.Input)] = None

    private def findLoaderElem: Option[dom.Element] =
      Option(dom.document.querySelector(".orbeon-loader"))

    private def createLoaderElem: dom.Element = {
      val newDiv = dom.document.createElement("div")
      Seq("orbeon-loader", "loader", "loader-default").foreach(newDiv.classList.add)
      dom.document.body.appendChild(newDiv)
      newDiv
    }

    // Users closed the dialog (Esc): the browser dispatches the `cancel` event, we inform the server
    // Declared as `val` to ensure function identity, for the `removeEventListener` to work
    val dialogCancelListener: js.Function1[dom.Event, Unit] = (event: dom.Event) => {
      // Keep the dialog open until the server responds with `hideDialog` (or keeps it open if re-shown)
      event.preventDefault()

      val dialogElem = event.target.asInstanceOf[html.Element]

      // So any `blur` on a control inside the dialog comes before the dialog close event
      dom.document.activeElementOpt.foreach(activeElement =>
        if (dialogElem.contains(activeElement))
          activeElement.blur())

      AjaxClient.fireEvent(
        AjaxEvent(
          eventName = "xxforms-dialog-close",
          targetId  = dialogElem.id,
        )
      )
    }

    val dialogKeydownListener: js.Function1[dom.KeyboardEvent, Unit] = (event: dom.KeyboardEvent) => {
      event.targetT.closestOpt("dialog").foreach { dialogElem =>

        // Prevent Esc from closing the dialog if the `xxf:dialog` has `close="false"` or if a help popover is open
        val supportsClose      = dialogElem.hasClass("xforms-dialog-close-true")
        val hasHelpPopoverOpen = dialogElem.querySelectorOpt(".xforms-help-popover").isDefined
        if (event.key == "Escape" && (! supportsClose || hasHelpPopoverOpen)) {
          event.preventDefault()
          event.stopPropagation()
        }

        // Cmd-Enter or Ctrl-Enter is equivalent to clicking the primary button
        if (event.key == "Enter" && (event.metaKey || event.ctrlKey)) {
          val allButtons            = dialogElem.querySelectorAll("button.btn-primary")
          val firstVisibleButtonOpt = allButtons.toList
            .map(_.asInstanceOf[html.Button])
            .find { button =>
              val computedStyle = dom.window.getComputedStyle(button)
              computedStyle.visibility != "hidden" &&
              computedStyle.display    != "none"
            }
          firstVisibleButtonOpt.foreach { button =>
            // Blur active element so to send a possible value change before closing the dialog
            Option(dom.document.activeElement).foreach(_.asInstanceOf[html.Element].blur())
            button.click()
          }
        }
      }
    }

    def showModalProgressPanelRaw(): Unit = {
      val loaderElem = findLoaderElem.getOrElse(createLoaderElem)
      dom.document.querySelectorAllT("dialog") // Move inside first open dialog, if any, for the loader to show above the dialog
        .collectFirst { case dialog: dom.html.Dialog if dialog.open => dialog }
        .getOrElse(dom.document.body)
        .appendChild(loaderElem)
      if (! loaderElem.hasClass("is-active"))
        LoadingStatus.show()
      loaderElem.classList.add("is-active")
    }

    def hideModalProgressPanelRaw(): Unit =
      findLoaderElem foreach { elem =>
        if (elem.hasClass("is-active"))
          LoadingStatus.hide()
        elem.classList.remove("is-active")
      }

    def hideModalProgressPanel(
      timerIdOpt        : Option[SetTimeoutHandle],
      focusControlIdOpt : Option[String]
    ): Unit =
      if (modalProgressPanelShown) {

        modalProgressPanelShown = false

        // So that the modal progress panel doesn't show just after we try to hide it
        timerIdOpt foreach timers.clearTimeout

        hideModalProgressPanelRaw()

        // Restore focus
        // See https://github.com/orbeon/orbeon-forms/issues/4511
        focusControlIdOpt foreach setFocus
      }
  }
}
