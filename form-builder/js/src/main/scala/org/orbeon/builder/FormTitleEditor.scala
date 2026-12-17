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
package org.orbeon.builder

import org.orbeon.builder.rpc.FormBuilderRpcClient
import org.orbeon.fr.FormRunnerUtils
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomEventNames
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.{AjaxClient, Page}
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.*

import scala.scalajs.js


object FormTitleEditor {

  import Private.*

  private[builder] val FormTitleSelector       = ".fb-main .navbar h1.fr-navbar-title"
  private[builder] val FormTitleOutputSelector = ".xforms-output-output"
  private[builder] val TitlePlaceholderAttr    = "data-fb-title-placeholder"
  private[builder] val EditableClass           = "fb-editable-form-title"
  private[builder] val EmptyClass              = "fb-form-title-empty"
  private[builder] val EditingClass            = "fb-editing-form-title"
  private[builder] val InputClass              = "fb-edit-form-title"

  def init(): Unit =
    if (! initialized) {
      initialized = true

      Option(dom.document.body).foreach(syncFormTitle)
      AjaxClient.ajaxResponseProcessed.add(_ => Option(dom.document.body).foreach(syncFormTitle))

      dom.document.addEventListener("mousedown", onOutsidePointerOrFocus _, useCapture = true)
      dom.document.addEventListener("focusin",   onOutsidePointerOrFocus _, useCapture = true)

      dom.document.addEventListener(DomEventNames.Click, (e: dom.MouseEvent) => {
        Option(e.target)
          .collect { case el: html.Element => el }
          .flatMap(_.closestOpt(FormTitleSelector))
          .foreach { titleEl =>
            if (! FormRunnerUtils.isViewMode(titleEl) && ! titleEl.hasClass(EditingClass)) {
              val caretOffsetOpt =
                if (e.detail > 0)
                  titleEl
                    .querySelectorOpt(FormTitleOutputSelector)
                    .flatMap(computeClickedTextOffset(_, e.clientX, e.clientY))
                else
                  None
              startEditWhenIdle(titleEl, caretOffsetOpt)
            }
          }
      })

      dom.document.addEventListener(DomEventNames.KeyDown, (e: dom.KeyboardEvent) => {
        Option(e.target)
          .collect { case el: html.Element if el.matches(FormTitleSelector) => el }
          .foreach { titleEl =>
            if (
              ! FormRunnerUtils.isViewMode(titleEl) &&
              ! titleEl.hasClass(EditingClass)      &&
              (e.key == "Enter" || e.key == " ")    &&
              ! e.altKey && ! e.ctrlKey && ! e.metaKey
            ) {
              e.preventDefault()
              startEditWhenIdle(titleEl, None)
            }
          }
      })
    }

  private[builder] def syncFormTitle(root: html.Element): Unit = {
    val enterPlaceholder =
      messageText(root, ".fb-messages .fb-message-enter-form-title", "Click to enter a form title")

    for (titleEl <- root.querySelectorAllT(FormTitleSelector)) {
      if (FormRunnerUtils.isViewMode(titleEl)) {
        if (activeTitleElOpt.contains(titleEl))
          endEdit(commit = false)
        List(EditableClass, EmptyClass, EditingClass).foreach(titleEl.classList.remove)
        titleEl.removeAttribute(TitlePlaceholderAttr)
        titleEl.removeAttribute("tabindex")
      } else {
        titleEl.classList.add(EditableClass)
        titleEl.setAttribute(TitlePlaceholderAttr, enterPlaceholder)
        if (! titleEl.hasClass(EditingClass)) {
          titleEl.setAttribute("tabindex", "0")
          val currentText =
            titleEl
              .querySelectorOpt(FormTitleOutputSelector)
              .flatMap(el => Option(el.textContent))
              .getOrElse("")
          titleEl.toggleClass(EmptyClass, currentText.isAllBlank)
        }
      }
    }
  }

  private[builder] def computeClickedTextOffset(
    outputEl: html.Element,
    clientX : Double,
    clientY : Double
  ): Option[Int] =
    if (clientX.isFinite && clientY.isFinite) {
      val text   = Option(outputEl.textContent).getOrElse("")
      val dynDoc = dom.document.asInstanceOf[js.Dynamic]

      val rawOffsetOpt: Option[Int] =
        if (! js.isUndefined(dynDoc.caretPositionFromPoint)) {
          Option(dynDoc.caretPositionFromPoint(clientX, clientY)).flatMap { pos =>
            val offsetNode = pos.offsetNode.asInstanceOf[dom.Node]
            Option.when(
              offsetNode != null                        &&
              offsetNode.nodeType == dom.Node.TEXT_NODE &&
              outputEl.contains(offsetNode)
            )(pos.offset.asInstanceOf[Int])
          }
        } else if (! js.isUndefined(dynDoc.caretRangeFromPoint)) {
          Option(dynDoc.caretRangeFromPoint(clientX, clientY).asInstanceOf[dom.Range]).flatMap { range =>
            val startNode = range.startContainer
            Option.when(
              startNode != null                        &&
              startNode.nodeType == dom.Node.TEXT_NODE &&
              outputEl.contains(startNode)
            )(range.startOffset)
          }
        } else {
          None
        }

      rawOffsetOpt.map(off => math.max(0, math.min(off, text.length)))
    } else {
      None
    }

  private[builder] def startEdit(
    titleEl       : html.Element,
    root          : html.Element   = dom.document.body,
    caretOffsetOpt: Option[Int]    = None,
    onCommit      : String => Unit = defaultCommit
  ): Unit =
    if (! FormRunnerUtils.isViewMode(titleEl) && ! activeTitleElOpt.contains(titleEl) && titleEl.isConnected) {
      if (activeTitleElOpt.isDefined)
        endEdit(commit = true)

      val inputEl =
        titleEl
          .querySelectorOpt(s"input.$InputClass")
          .collect { case i: html.Input => i }
          .getOrElse {
            val created = dom.document.createInputElement
            created.`type`       = "text"
            created.className    = InputClass
            created.autocomplete = "off"
            Page.findXFormsFormFromHtmlElemOrDefault(titleEl).foreach { form =>
              created.name = form.namespaceIdIfNeeded(InputClass)
            }
            attachInputListeners(created)
            titleEl.appendChild(created)
            created
          }

      inputEl.placeholder = messageText(root, ".fb-messages .fb-message-type-form-title", "Type your form title")
      inputEl.setAttribute("aria-label", messageText(root, ".fb-messages .fb-message-form-title-label", "Form Title"))

      val currentVal =
        titleEl
          .querySelectorOpt(FormTitleOutputSelector)
          .flatMap(el => Option(el.textContent))
          .getOrElse("")

      initialValue     = currentVal
      activeTitleElOpt = Some(titleEl)
      activeInputOpt   = Some(inputEl)
      activeCommitFn   = onCommit

      titleEl.classList.add(EditingClass)
      titleEl.removeAttribute("tabindex")

      inputEl.value = currentVal
      inputEl.focus()
      val pos = math.max(0, math.min(caretOffsetOpt.getOrElse(currentVal.length), currentVal.length))
      inputEl.setSelectionRange(pos, pos)
    }

  private[builder] def endEdit(commit: Boolean): Unit =
    activeTitleElOpt.foreach { titleEl =>
      val inputOpt   = activeInputOpt
      val oldVal     = initialValue
      val commitFn   = activeCommitFn

      activeTitleElOpt = None
      activeInputOpt   = None

      val newVal =
        if (commit) {
          inputOpt.map(_.value).getOrElse(oldVal)
        } else {
          inputOpt.foreach(_.value = oldVal)
          oldVal
        }

      titleEl.classList.remove(EditingClass)
      val inViewMode = FormRunnerUtils.isViewMode(titleEl)
      if (! inViewMode)
        titleEl.setAttribute("tabindex", "0")
      titleEl.querySelectorOpt(FormTitleOutputSelector).foreach(_.textContent = newVal)
      titleEl.toggleClass(EmptyClass, ! inViewMode && newVal.isAllBlank)

      if (commit && newVal != oldVal)
        commitFn(newVal)
    }

  private object Private {

    val CompositionWindowMs = 50.0

    val defaultCommit: String => Unit = (newTitle: String) => {
      FormBuilderRpcClient.api.formUpdateTitle(newTitle)
      ()
    }

    var initialized     : Boolean              = false
    var activeTitleElOpt: Option[html.Element] = None
    var activeInputOpt  : Option[html.Input]   = None
    var initialValue    : String               = ""
    var activeCommitFn  : String => Unit       = defaultCommit

    def messageText(root: html.Element, selector: String, fallback: String): String =
      Option(root)
        .flatMap(_.querySelectorOpt(selector))
        .orElse(dom.document.querySelectorOpt(selector))
        .flatMap(el => Option(el.textContent))
        .flatMap(_.trimAllToOpt)
        .getOrElse(fallback)

    def startEditWhenIdle(titleEl: html.Element, caretOffsetOpt: Option[Int]): Unit = {
      val f = AjaxClient.allEventsProcessedF("formTitleStartEdit")
      f.value match {
        case Some(_) => startEdit(titleEl, Option(dom.document.body).getOrElse(titleEl), caretOffsetOpt)
        case None    => f.foreach(_ => startEdit(titleEl, Option(dom.document.body).getOrElse(titleEl), caretOffsetOpt))
      }
    }

    def onOutsidePointerOrFocus(e: dom.Event): Unit =
      activeTitleElOpt.foreach { activeTitleEl =>
        val targetInside =
          Option(e.target)
            .collect { case el: html.Element => el }
            .exists(activeTitleEl.contains)
        if (! targetInside)
          endEdit(commit = true)
      }

    def attachInputListeners(inputEl: html.Input): Unit = {
      var lastCompositionEndAtOpt: Option[Double] = None

      inputEl.addEventListener("compositionend", (e: dom.Event) => {
        lastCompositionEndAtOpt = Some(e.timeStamp)
      })

      inputEl.addEventListener("blur", (_: dom.Event) => {
        endEdit(commit = true)
      })

      inputEl.addEventListener(DomEventNames.KeyDown, (e: dom.KeyboardEvent) => {
        def isImeConfirmation: Boolean =
          e.isComposing ||
          e.keyCode == 229 ||
          lastCompositionEndAtOpt.exists(ts => math.abs(e.timeStamp - ts) < CompositionWindowMs)

        if (e.key == "Enter") {
          e.preventDefault()
          if (! isImeConfirmation)
            endEdit(commit = true)
        } else if (e.key == "Escape") {
          if (! isImeConfirmation) {
            e.preventDefault()
            e.stopPropagation()
            endEdit(commit = false)
          }
        }
      })
    }
  }
}
