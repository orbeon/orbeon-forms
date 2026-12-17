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

package org.orbeon.builder

import cats.Eval
import cats.implicits.catsSyntaxOptionId
import enumeratum.*
import enumeratum.EnumEntry.Lowercase
import org.orbeon.builder.rpc.FormBuilderRpcClient
import org.orbeon.facades.TinyMce
import org.orbeon.facades.TinyMce.{GlobalTinyMce, TinyMceConfig, TinyMceDefaultConfig, TinyMceEditor}
import org.orbeon.fr.FormRunnerUtils
import org.orbeon.oxf.util.HtmlParsing
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomSupport.*
import org.orbeon.web.{DomEventNames, DomSupport}
import org.orbeon.xforms.{AjaxClient, AjaxEvent, CallbackList, EventNames, GlobalEventListenerSupport, Language, Page}
import org.orbeon.xforms.facade.Bootstrap
import org.scalajs.dom
import org.scalajs.dom.{document, html}
import org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.*

import scala.scalajs.js
import scala.util.chaining.scalaUtilChainingOps


object ControlLabelHintTextEditor {

  private[builder] final case class ClickOffset(x: Double, y: Double)

  private[builder] def syncTargetHeightFromEditor(targetElem: html.Element, editorElem: html.Element): Unit =
    if (editorElem.isVisible)
      targetElem.setOuterHeight(editorElem.outerHeight)

  private[builder] def placeCaretAtPoint(tinyMceObject: TinyMceEditor, clientX: Double, clientY: Double): Unit =
    if (clientX.isFinite && clientY.isFinite) {
      val body   = tinyMceObject.getBody()
      val dynDoc = document.asInstanceOf[js.Dynamic]

      val rangeOpt: Option[dom.Range] =
        if (! js.isUndefined(dynDoc.caretPositionFromPoint)) {
          Option(dynDoc.caretPositionFromPoint(clientX, clientY)).flatMap { pos =>
            val offsetNode = pos.offsetNode.asInstanceOf[dom.Node]
            Option.when(offsetNode != null && (offsetNode ne body) && body.contains(offsetNode)) {
              val range = document.createRange()
              range.setStart(offsetNode, pos.offset.asInstanceOf[Int])
              range.collapse(toStart = true)
              range
            }
          }
        } else if (! js.isUndefined(dynDoc.caretRangeFromPoint)) {
          Option(dynDoc.caretRangeFromPoint(clientX, clientY).asInstanceOf[dom.Range]).filter { range =>
            (range.startContainer ne body) && body.contains(range.startContainer)
          }
        } else {
          None
        }

      rangeOpt.foreach { range =>
        tinyMceObject.selection.setRng(range)
        tinyMceObject.nodeChanged()
      }
    }

  private[builder] val TriggerButtonSelector =
    ".fb-main .fr-grid.fr-editable .fr-grid-td > .xforms-trigger > button"

  private[builder] val TriggerLabelPlaceholderAttr = "data-fb-label-placeholder"

  private val TriggerEditorMinWidthPx     = 220.0
  private val TriggerEditorCheckboxPadPx  = 28.0

  private[builder] def isTriggerButton(elem: html.Element): Boolean =
    elem.matches(TriggerButtonSelector)

  private[builder] def syncTriggerPlaceholders(root: html.Element): Unit = {
    val placeholderText =
      root
        .querySelectorOpt(".fb-messages .fb-message-enter-label")
        .flatMap(el => Option(el.textContent))
        .flatMap(_.trimAllToOpt)
        .getOrElse("Click to enter a label")

    for (button <- root.querySelectorAllT(TriggerButtonSelector)) {
      if (FormRunnerUtils.isViewMode(button))
        button.removeAttribute(TriggerLabelPlaceholderAttr)
      else
        button.setAttribute(TriggerLabelPlaceholderAttr, placeholderText)
    }
  }

  private[builder] def computeTriggerEditorBounds(
    buttonLeft    : Double,
    buttonWidth   : Double,
    cellInnerLeft : Double,
    cellInnerWidth: Double,
    align         : String
  ): (Double, Double) = {
    val desiredWidth = math.max(buttonWidth + TriggerEditorCheckboxPadPx, TriggerEditorMinWidthPx)
    val width        = if (cellInnerWidth > 0.0) math.min(desiredWidth, cellInnerWidth) else desiredWidth
    val rawLeft      = align match {
      case "right"  => buttonLeft + buttonWidth - width
      case "center" => buttonLeft + (buttonWidth - width) / 2.0
      case _        => buttonLeft
    }
    val clampedLeft  =
      if (cellInnerWidth > 0.0) {
        val maxLeft = cellInnerLeft + math.max(0.0, cellInnerWidth - width)
        math.max(cellInnerLeft, math.min(rawLeft, maxLeft))
      } else {
        rawLeft
      }
    (clampedLeft, width)
  }

  private sealed trait EditorType extends EnumEntry with Lowercase
  private object EditorType extends Enum[EditorType] {
    val values: IndexedSeq[EditorType] = findValues
    case object Label extends EditorType
    case object Hint  extends EditorType
    case object Text  extends EditorType
  }

  val controlAdded: CallbackList[String] = new CallbackList

  locally {
    val LabelHintSelectorList  =
      (List(".xforms-label", ".xforms-hint", ".xforms-text .xforms-output-output", ".fr-hyperlink-label .xforms-output-output") map (".fb-main .fr-editable " + _)) :+
        TriggerButtonSelector
    val LabelHintSelector      = LabelHintSelectorList mkString ","
    val ControlSelector        = ".xforms-control, .xbl-component"
    val OuterComponentSelector = ".xbl-component.xbl-fr-explanation, .xbl-component.xbl-fr-hyperlink"

    var resourceEditorCurrentControlOpt  : Option[html.Element] = None
    var resourceEditorCurrentLabelHintOpt: Option[html.Element] = None

    // Heuristic to close the editor based on mousedown and focus events
    def mousedownOrFocus(event: dom.Event): Unit = {
      val target = event.targetT
      val eventOnEditor        = target.closestOpt(".fb-label-editor").isDefined
      val eventOnMceDialog     = target.closestOpt(".tox-dialog").isDefined
      val eventOnMceToolbar    = target.closestOpt(".tox-hugerte").isDefined
      val eventOnMceToolbarOvf = target.closestOpt(".tox-toolbar__overflow").isDefined // https://github.com/orbeon/orbeon-forms/issues/6315
      val eventOnMceMenu       = target.closestOpt(".tox-menu").isDefined
      val eventOnControlLabel  =
          // Event on label or element inside label
          target.ancestorOrSelfElem(LabelHintSelector, includeSelf = true).nonEmpty &&
          // Only interested in labels in the "editor" portion of FB
          target.ancestorOrSelfElem(".fb-main", includeSelf = true).nonEmpty
      if (! (eventOnEditor || eventOnMceDialog || eventOnMceToolbar || eventOnMceToolbarOvf || eventOnMceMenu || eventOnControlLabel))
        resourceEditorEndEdit()
    }

    locally {
      // Use capture so we know about the event and send the value to the server before someone else reacting to a `mousedown`
      document.addEventListener("mousedown", mousedownOrFocus _, useCapture = true)
      document.addEventListener("focusin"  , mousedownOrFocus _, useCapture = true)

      def beginEditOnClick(labelHint: html.Element, event: dom.Event): Unit = {
        val isViewMode = FormRunnerUtils.isViewMode(labelHint)
        if (! isViewMode) {
          val clickOffsetOpt = event match {
            case me: dom.MouseEvent if me.detail > 0 =>
              val rect = labelHint.getBoundingClientRect()
              Some(ClickOffset(me.clientX - rect.left, me.clientY - rect.top))
            case _ =>
              None
          }
          // Close current editor, if there is one open
          resourceEditorEndEdit()
          resourceEditorCurrentLabelHintOpt = labelHint.some
          // Find control for this label
          resourceEditorCurrentControlOpt =
            labelHint.ancestorOrSelfElem(".fr-grid-th", includeSelf = true).nextOption() match {
              case Some(_) =>
                // Case of a repeat: we might not have a control, so instead keep track of the LHH editor
                resourceEditorCurrentLabelHintOpt
              case None =>
                if (ControlEditor.isSeparateLabelElem(labelHint))
                  labelHint.some
                else
                  labelHint.closestOpt(OuterComponentSelector)
                    .orElse(labelHint.closestOpt(ControlSelector))
            }
          resourceEditorCurrentLabelHintOpt
            .foreach(resourceEditorStartEdit(_, clickOffsetOpt))
        }
      }

      // Sync design-time placeholder attribute on empty editable grid buttons
      Option(document.body).foreach(syncTriggerPlaceholders)
      AjaxClient.ajaxResponseProcessed.add(_ => Option(document.body).foreach(syncTriggerPlaceholders))

      // Intercept clicks on editable grid button controls in capture phase so XForms does not
      // fire `DOMActivate` on the trigger itself, while still selecting the cell and opening the label editor
      document.addEventListener(DomEventNames.Click, (event: dom.Event) => {
        val inFloatingEditor =
          event.targetT.closestOpt(".fb-control-editor-right, .fb-control-editor-left, .fb-control-editor-top").isDefined
        if (! inFloatingEditor)
          event.targetT.closestOpt(TriggerButtonSelector).foreach { button =>
            if (! FormRunnerUtils.isViewMode(button)) {
              event.preventDefault()
              event.stopPropagation()

              button.closestOpt(".fr-grid-td.xforms-activable").filterNot(_.hasClass("fb-selected")).foreach { cell =>
                AjaxClient.fireEvent(
                  AjaxEvent(
                    eventName = EventNames.DOMActivate,
                    targetId  = cell.id,
                    form      = Page.findAncestorOrSelfHtmlFormFromHtmlElemOrDefault(cell)
                  )
                )
              }

              beginEditOnClick(button, event)
            }
          }
      }, useCapture = true)

      // Click on label/hint
      document.addEventListener(DomEventNames.Click, (event: dom.Event) => {
        val inFloatingEditor =
          event.targetT.closestOpt(".fb-control-editor-right, .fb-control-editor-left, .fb-control-editor-top").isDefined
        if (! inFloatingEditor)
          event.targetT.closestOpt(LabelHintSelector).foreach { labelHint =>
            beginEditOnClick(labelHint, event)
          }
      })

      // New control added
      controlAdded.add((containerId: String) => {
        val container = dom.document.getElementByIdT(containerId)
        resourceEditorCurrentControlOpt = container.querySelectorOpt(ControlSelector)
        val repeatOpt = container.parentElementOpt.filter(_.matches(".fr-repeat-single-row"))
        val cellEditableSelector = ".xforms-label, .xforms-text .xforms-output-output, .fr-hyperlink-label .xforms-output-output, .fr-grid-td > .xforms-trigger > button"
        resourceEditorCurrentLabelHintOpt =
            repeatOpt match {
              case Some(repeat) =>
                val column = container.index + 1
                repeat.querySelectorOpt(s".fr-grid-head .fr-grid-th:nth-child($column) .xforms-label")
                  .orElse(container.querySelectorOpt(cellEditableSelector))
              case None =>
               container.querySelectorOpt(cellEditableSelector)
            }
        resourceEditorCurrentLabelHintOpt
          .foreach(resourceEditorStartEdit(_, None))
      })
    }

    // Show editor on click on label
    def resourceEditorStartEdit(currentLabelHint: html.Element, clickOffsetOpt: Option[ClickOffset]): Unit =
      AjaxClient.allEventsProcessedF("resourceEditorStartEdit") foreach { _ =>
        if (resourceEditorCurrentLabelHintOpt.contains(currentLabelHint) && currentLabelHint.isConnected) {
          // Ensure `.fb-control-editor-right` is not inside `<label>` when reading `innerHTML`/`innerText`
          ControlEditor.detachRightEditorIfInside(currentLabelHint)
          // Remove `for` so browser doesn't set the focus to the control on click
          currentLabelHint.removeAttribute("for")
          // Add class telling if this is a label, hint, or text editor before showing/measuring so CSS rules apply immediately
          Private.annotateWithLhhaClass(true)
          // Get value, position, and width before modifying `currentLabelHint` or showing the editor
          val currentValue    = Private.labelHintValue(currentLabelHint)
          val labelHintOffset = currentLabelHint.getOffset
          val labelHintWidth  = currentLabelHint.offsetWidth
          val isButton        = isTriggerButton(currentLabelHint)
          val (editorLeft, editorWidth) =
            if (isButton) {
              val (cellInnerLeft, cellInnerWidth, align) =
                currentLabelHint.closestOpt(".fr-grid-td") match {
                  case Some(cell) =>
                    val cs       = dom.window.getComputedStyle(cell)
                    val padLeft  = cs.paddingLeft.stripSuffix("px").toDoubleOption.getOrElse(0.0)
                    val padRight = cs.paddingRight.stripSuffix("px").toDoubleOption.getOrElse(0.0)
                    val (mLeft, mRight) =
                      currentLabelHint.closestOpt(".xforms-trigger") match {
                        case Some(ctrl) =>
                          val ccs = dom.window.getComputedStyle(ctrl)
                          (
                            ccs.marginLeft.stripSuffix("px").toDoubleOption.getOrElse(0.0),
                            ccs.marginRight.stripSuffix("px").toDoubleOption.getOrElse(0.0)
                          )
                        case None =>
                          (0.0, 0.0)
                      }
                    val cellOffset = cell.getOffset
                    val innerLeft  = cellOffset.left + padLeft + mLeft
                    val innerWidth = math.max(0.0, cell.clientWidth - padLeft - padRight - mLeft - mRight)
                    val cellAlign  =
                      if      (cell.hasClass("fr-horizontal-align-right"))  "right"
                      else if (cell.hasClass("fr-horizontal-align-center")) "center"
                      else if (cell.hasClass("fr-horizontal-align-full"))   "full"
                      else                                                  "left"
                    (innerLeft, innerWidth, cellAlign)
                  case None =>
                    (labelHintOffset.left, 0.0, "left")
                }
              computeTriggerEditorBounds(
                buttonLeft     = labelHintOffset.left,
                buttonWidth    = labelHintWidth.toDouble,
                cellInnerLeft  = cellInnerLeft,
                cellInnerWidth = cellInnerWidth,
                align          = align
              )
            } else {
              (labelHintOffset.left, labelHintWidth.toDouble)
            }
          // Cannot just use `show()` because we have `display: none` originally, which would default to `display: block`.
          // This is because we can't use an inline `style` attribute anymore, see https://github.com/orbeon/orbeon-forms/issues/3565
          Private.containerDivElem.style.width   = s"${editorWidth}px"
          Private.containerDivElem.style.display = "flex"
          Private.containerDivElem.setOffset(DomSupport.Offset(left = editorLeft, top = labelHintOffset.top))
          Private.checkboxInputElem.checked = Private.isLabelHintHtml
          // Set tooltip for checkbox and HTML5 placeholders (don't do this once for all, as the language can change)
          Bootstrap.newTooltip(
            Private.checkboxInputElem,
            js.Dynamic.literal(title = dom.document.querySelectorT(".fb-message-lhha-checkbox").textContent)
          )
          val labelTextOrHint = Private.getEditorType.entryName // TODO: pass `resourceEditorCurrentLabelHint`
          Private.textInputElem.placeholder = dom.document.querySelectorT(s".fb-message-type-$labelTextOrHint").innerText
          // Hide setting visibility instead of .hide(), as we still want the label to take space, on which we show the input
          currentLabelHint.style.visibility = "hidden"
          if (Private.getEditorType == EditorType.Label)
            currentLabelHint.closestOpt(".fr-grid-td").foreach(_.classList.add("fb-editing-label"))
          Private.startEdit(currentValue, clickOffsetOpt)
          if (isButton) {
            val buttonHeight = currentLabelHint.offsetHeight
            val editorHeight = Private.containerDivElem.offsetHeight
            val verticalDelta = (buttonHeight - editorHeight) / 2.0
            if (verticalDelta > 0.0)
              Private.containerDivElem.setOffset(DomSupport.Offset(left = editorLeft, top = labelHintOffset.top + verticalDelta))
          }
        }
      }

    // Called when users press enter, press escape, or tab out
    def resourceEditorEndEdit(commit: Boolean = true): Unit =
      // If editor is hidden, editing has already been ended (endEdit can be called more than once)
      if (Private.containerDivElem.isVisible) {
        resourceEditorCurrentControlOpt.foreach { resourceEditorCurrentControl =>
          val editorType = Private.getEditorType
          val isHTML     = Private.isHTML

          val sanitizedOpt =
            if (commit) {
              // Send value to server, handled in Form Builder's `model.xml`
              val controlId   = resourceEditorCurrentControl.id
              val newRawValue = Private.getValue
              val sanitized   = if (isHTML) HtmlParsing.sanitizeHtmlString(newRawValue) else newRawValue

              FormBuilderRpcClient.api.controlUpdateLabelOrHintOrText(
                controlId = controlId,
                lhha      = editorType.entryName,
                value     = sanitized,
                isHTML    = isHTML
              ) // ignoring the `Future` completion

              Some(sanitized)
            } else {
              None
            }

          // Destroy tooltip, or it doesn't get recreated on `startEdit()`
          Bootstrap.getTooltip(Private.checkboxInputElem).foreach(_.destroy())
          Private.containerDivElem.hide()
          Private.endEdit(editorType)
          Private.annotateWithLhhaClass(false)
          resourceEditorCurrentLabelHintOpt.foreach { labelHint =>
            labelHint.style.visibility = ""
            labelHint.closestOpt(".fr-grid-td").foreach(_.classList.remove("fb-editing-label"))
            sanitizedOpt.foreach { sanitized =>
              Private.setLabelHintHtml(isHTML)
              // Update values in the DOM, without waiting for the server to send us the value
              Private.labelHintValue(labelHint, sanitized)
            }
          }
          CellBadges.update()
          ControlEditor.refreshEditors()

          // Clean state
          resourceEditorCurrentControlOpt = None
          resourceEditorCurrentLabelHintOpt = None
        }
      }

    object Private {

      // Also in `LiferayURL`!
      private val URLBaseMagic        = "1b713b2e6d7fd45753f4b8a6270b776e"
      private val CompositionWindowMs = 50.0

      // State
      var tinyMceObjectOpt   : Option[TinyMceEditor] = None
      var tinyMceInitialized : Boolean               = false

      val textInputElem: html.Input =
        document.createInputElement.tap { element =>
          element.className = "xforms-hidden"
          element.`type` = "text"
        }

      val checkboxInputElem: html.Input =
        document.createInputElement.tap { element =>
          element.className = "xforms-hidden"
          element.`type` = "checkbox"
        }

      val tinyMceContainerDivElem: html.Element =
        document.createElementT("div")
          .tap(_.className = "xforms-hidden")

      // Create elements for editing
      val containerDivElem: html.Element =
        document.createElementT("div")
          .tap(_.className = "xforms-hidden fb-label-editor")
          .tap(_.append(textInputElem, checkboxInputElem, tinyMceContainerDivElem))

      lazy val fbMainOpt: Option[html.Element] = document.querySelectorOpt(".fb-main")

      // Add elements to the page
      locally {

        fbMainOpt.foreach { fbMain =>
          Page.findXFormsFormFromHtmlElemOrDefault(fbMain).foreach { form =>
            // Add `name` to form fields for correctness
            textInputElem    .name = form.namespaceIdIfNeeded("fb-label-editor-text"    )
            checkboxInputElem.name = form.namespaceIdIfNeeded("fb-label-editor-checkbox")
          }

          fbMain.append(containerDivElem)
        }

        // Event handlers

        var lastCompositionEndAtOpt: Option[Double] = None

        textInputElem.addEventListener("compositionend", (e: dom.Event) => {
          lastCompositionEndAtOpt = Some(e.timeStamp)
        })

        // End edit when users press enter, or cancel on escape
        GlobalEventListenerSupport.addJsListener(
          textInputElem,
          DomEventNames.KeyDown,
          (e: dom.KeyboardEvent) => {
            def isImeConfirmation: Boolean =
              e.isComposing ||
              e.keyCode == 229 ||
              lastCompositionEndAtOpt.exists(ts => math.abs(e.timeStamp - ts) < CompositionWindowMs)

            if (e.key == "Enter") {
              e.preventDefault()
              if (! isImeConfirmation)
                resourceEditorEndEdit(commit = true)
            } else if (e.key == "Escape") {
              if (! isImeConfirmation) {
                e.preventDefault()
                e.stopPropagation()
                resourceEditorEndEdit(commit = false)
              }
            }
          }
        )

        GlobalEventListenerSupport.addJsListener(
          checkboxInputElem,
          DomEventNames.KeyDown,
          (e: dom.KeyboardEvent) => {
            if (e.key == "Escape") {
              e.preventDefault()
              e.stopPropagation()
              resourceEditorEndEdit(commit = false)
            }
          }
        )

        // When checkbox clicked, set focus back on the text field, where it was before
        GlobalEventListenerSupport.addJsListener(
          checkboxInputElem,
          DomEventNames.Click,
          (_: dom.Event) => {
            textInputElem.focus()
          }
        )
      }

      // Read/write class telling us if the label/hint/text is in HTML, set in grid.xml
      def getEditorType: EditorType =
        if      (resourceEditorCurrentLabelHintOpt.exists(el => el.matches(".xforms-label, .fr-hyperlink-label .xforms-output-output") || isTriggerButton(el))) EditorType.Label
        else if (resourceEditorCurrentLabelHintOpt.exists(_.parentElement.matches(".xforms-text")))                                                            EditorType.Text
        else                                                                                                                                                   EditorType.Hint

      def htmlClass: String = s"fb-${getEditorType.entryName}-is-html"
      def isLabelHintHtml: Boolean =
        resourceEditorCurrentControlOpt.exists { ctrl =>
          if (ControlEditor.isSeparateLabelElem(ctrl))
            ctrl.hasClass("xforms-mediatype-text-html")
          else
            ctrl.hasClass(htmlClass)
        }
      def setLabelHintHtml(isHtml: Boolean): Unit = {
        resourceEditorCurrentControlOpt.foreach { ctrl =>
          if (ControlEditor.isSeparateLabelElem(ctrl))
            ctrl.toggleClass("xforms-mediatype-text-html", isHtml)
          else
            ctrl.toggleClass(htmlClass, isHtml)
        }
        if (getEditorType == EditorType.Text)
          resourceEditorCurrentLabelHintOpt
            .flatMap(_.parentElementOpt)
            .filter(_.hasClass("xforms-text"))
            .foreach(_.toggleClass("xforms-mediatype-text-html", isHtml))
      }
      def annotateWithLhhaClass(add: Boolean): Unit = {
        val currentEditorType = getEditorType
        EditorType.values.foreach { editorType =>
          containerDivElem.toggleClass(s"fb-label-editor-for-${editorType.entryName}", add && editorType == currentEditorType)
        }
      }

      def labelHintValue(labelHint: html.Element): String =
        if (isLabelHintHtml) labelHint.innerHTML
        else                 labelHint.innerText

      def labelHintValue(labelHint: html.Element, value: String): Unit =
        if (isLabelHintHtml) labelHint.innerHTML = value
        else                 labelHint.innerText = value

      // TODO: duplicate, but needs a `var` to store state
      def withInitializedTinyMce(thunk: TinyMceEditor => Unit): Unit =
        if (tinyMceInitialized)
          tinyMceObjectOpt foreach thunk
        else
          tinyMceObjectOpt foreach { tinyMceObject =>
            tinyMceObject.on("init", _ => {
              tinyMceInitialized = true
              thunk(tinyMceObject)
            })
          }

      // Not using tinymceObject.container, as it is not initialized onInit, while editorContainer is
      def makeSpaceForTinyMce(): Unit =
        resourceEditorCurrentLabelHintOpt.foreach(syncTargetHeightFromEditor(_, tinyMceContainerDivElem))

      // Function to initialize the TinyMCE, memoized so it runs at most once
      val initTinyMce: Eval[TinyMceEditor] = Eval.later {

        val anchorId = DomSupport.generateIdIfNeeded(tinyMceContainerDivElem)

        tinyMceContainerDivElem.show()

        locally {
          val href =
            dom.window
              .document
              .documentElement
              .queryNestedElems[html.Anchor](".tinymce-base-url")
              .headOption
              .map(_.href).getOrElse(throw new IllegalStateException("missing `.tinymce-base-url`"))
          GlobalTinyMce.baseURL = href.substring(0, href.length - s"$URLBaseMagic.js".length)
        }

        // TinyMCE config from property, if defined
        val tinyMceConfig = {
          val customConfigJS = dom.document.querySelectorT(".fb-tinymce-config .xforms-output-output").textContent
          if (customConfigJS.nonAllBlank)
            js.JSON.parse(customConfigJS).asInstanceOf[TinyMceConfig]
          else
            DomSupport.shallowClone(TinyMceDefaultConfig)
        }

        tinyMceConfig.plugins                  = tinyMceConfig.plugins.map(_ + ",autoresize") // Auto-size MCE height based on the content
        tinyMceConfig.autoresize_min_height    =  100.0                                       // Min height of 100px
        tinyMceConfig.autoresize_bottom_margin =  16.0                                        // Default padding for autoresize adds too much empty space at the bottom
        TinyMce.setLanguage(tinyMceConfig, Language.findFullLang)
        tinyMceConfig.suffix                   =  ".min"

        val tinyMceObject = new TinyMceEditor(anchorId, tinyMceConfig, GlobalTinyMce.EditorManager)
        tinyMceObjectOpt = Some(tinyMceObject)
        withInitializedTinyMce { tinyMceObject =>
          // Q: Not sure why we need to add listener after initialization?
          // Found out experimentally that this event fires (but not `ResizeEditor`/`ResizeWindow`)
          tinyMceObject.on("ResizeContent", _ => {
            makeSpaceForTinyMce()
          })
          var lastMceCompositionEndAtOpt: Option[Double] = None
          tinyMceObject.getBody().addEventListener("compositionend", (e: dom.Event) => {
            lastMceCompositionEndAtOpt = Some(e.timeStamp)
          })
          tinyMceObject.onKeyboardEvent("keydown", (e: dom.KeyboardEvent) => {
            val isImeConfirmation =
              e.isComposing ||
              e.keyCode == 229 ||
              lastMceCompositionEndAtOpt.exists(ts => math.abs(e.timeStamp - ts) < CompositionWindowMs)
            val hasOpenMcePopup =
              dom.document.querySelectorAllT(".tox-dialog, .tox-menu, .tox-toolbar__overflow").exists(_.isVisible)
            if (e.key == "Escape" && ! isImeConfirmation && ! e.defaultPrevented && ! hasOpenMcePopup) {
              e.preventDefault()
              e.stopPropagation()
              resourceEditorEndEdit(commit = false)
            }
          })
        }
        tinyMceObject.render()
        tinyMceObject
      }

      // Set width of TinyMCE to the width of the container
      def setTinyMceWidth(): Unit =
        tinyMceContainerDivElem.style.width = s"${containerDivElem.offsetWidth}px"

      def getValue: String =
        getEditorType match {
          case EditorType.Text =>
            tinyMceObjectOpt
              .map(tinyMceObject => TinyMce.normalizeContent(tinyMceObject.getContent()))
              .getOrElse("")
          case EditorType.Label | EditorType.Hint =>
            textInputElem.value
        }

      def isHTML: Boolean = getEditorType == EditorType.Text || checkboxInputElem.checked

      def startEdit(newValue: String, clickOffsetOpt: Option[ClickOffset]): Unit = {
        textInputElem.hide()
        checkboxInputElem.hide()
        tinyMceObjectOpt.foreach(_.hide())
        tinyMceContainerDivElem.hide()

        getEditorType match {
          case EditorType.Text =>
            initTinyMce.value
            tinyMceContainerDivElem.show()
            withInitializedTinyMce { tinyMceObject =>
              if (containerDivElem.isVisible && getEditorType == EditorType.Text) {
                val savedScrollTopOpt = fbMainOpt.map(_.scrollTop)
                // Without hiding first, the first time after render the TinyMCE can't get the focus
                tinyMceObject.hide()
                setTinyMceWidth()
                tinyMceObject.show()
                tinyMceObject.setContent(newValue)
                // Workaround for resize not happening with empty values, see
                // https://twitter.com/avernet/status/580798585291177984
                tinyMceObject.execCommand("mceAutoResize")
                makeSpaceForTinyMce()
                tinyMceObject.focus()
                clickOffsetOpt.foreach { clickOffset =>
                  for {
                    fbMain         <- fbMainOpt
                    savedScrollTop <- savedScrollTopOpt
                    if fbMain.scrollTop != savedScrollTop
                  } {
                    fbMain.scrollTop = savedScrollTop
                    tinyMceObject.fire("ScrollWindow")
                  }
                  val bodyRect = tinyMceObject.getBody().getBoundingClientRect()
                  placeCaretAtPoint(tinyMceObject, bodyRect.left + clickOffset.x, bodyRect.top + clickOffset.y)
                }
              }
            }
          case EditorType.Label | EditorType.Hint =>
            textInputElem.show()
            checkboxInputElem.show()
            textInputElem.value = newValue
            textInputElem.focus()
        }
      }

      def endEdit(editorType: EditorType): Unit =
        if (editorType == EditorType.Text) {
          // Reset height we might have placed on the explanation element inside the cell
          resourceEditorCurrentLabelHintOpt.foreach(_.style.height = "")
          if (tinyMceInitialized)
            tinyMceObjectOpt.foreach(_.hide())
        }
    }
  }
}
