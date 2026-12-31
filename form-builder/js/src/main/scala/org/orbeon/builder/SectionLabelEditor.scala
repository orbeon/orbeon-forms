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

import org.orbeon.builder.rpc.FormBuilderRpcClient
import org.orbeon.fr.FormRunnerUtils
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomSupport.*
import org.orbeon.web.{DomEventNames, DomSupport}
import org.orbeon.xforms.{AjaxClient, AjaxEvent, CallbackList, XFormsUI}
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.*

import scala.scalajs.js
import scala.util.chaining.scalaUtilChainingOps


object SectionLabelEditor {

  val sectionAdded: CallbackList[String] = new CallbackList

  private var cancelHoverAndHintFn: () => Unit = () => ()
  def cancelHoverAndHint(): Unit = cancelHoverAndHintFn()

  locally {

    val SectionTitleSelector = ".fr-section-title"
    val SectionLabelSelector = ".fr-section-label .btn-link, .fr-section-label .xforms-output-output"

    val CompositionWindowMs = 50.0

    var labelInputOpt         : js.UndefOr[html.Input] = js.undefined
    var isEditing             : Boolean                = false
    var initialLabelValue     : String                 = ""
    var labelClickInterceptors: List[html.Element]     = Nil
    var sectionMoveHandles    : List[html.Element]     = Nil

    cancelHoverAndHintFn = () => {
      labelClickInterceptors.foreach(_.textContent = "")
      sectionMoveHandles.foreach { handle =>
        handle.classList.remove("hover")
        handle.hide()
      }
      dom.document.querySelectorAllT(s"$SectionTitleSelector.hover").foreach(_.classList.remove("hover"))
      dom.document.querySelectorAllT(".fr-section-container.fb-section-dnd-hover").foreach(_.classList.remove("fb-section-dnd-hover"))
      labelInputOpt.foreach { input =>
        if (isEditing && input.isVisible)
          input.blur()
      }
    }

    // On click on a trigger inside `.fb-section-grid-editor,` send section id as a property along with the event
    AjaxClient.beforeSendingEvent.add(
      (eventWithProperties: (AjaxEvent, js.Function1[js.Dictionary[js.Any], Unit])) => {

        val (event, addProperties) = eventWithProperties

        event.targetIdOpt foreach { eventTargetId =>

          val eventName        = event.eventName
          val targetEl         = dom.document.getElementById(eventTargetId)
          val inSectionEditor  = targetEl.closestOpt(".fb-section-grid-editor").isDefined

          if (eventName == DomEventNames.DOMActivate && inSectionEditor)
            addProperties(js.Dictionary(
              "section-id" -> SectionGridEditor.currentSectionGridOpt.get.el.id
            ))
        }
      }
    )

    sectionAdded.add((sectionNamespacedId: String) => {
      for {
        _           <- AjaxClient.allEventsProcessedF("sectionAdded")
        sectionEl   <- dom.document.getElementByIdOpt(sectionNamespacedId)
        _           =  SectionFocus.ensureVisible(sectionEl)
        interceptor <- labelClickInterceptors.find { interceptor =>
          val offset = Position.adjustedOffset(interceptor)
          Position.findInCache(BlockCache.sectionGridCache, offset.top, offset.left).exists { block =>
            block.el.contains(sectionEl)
          }
        }
      } locally {
        showLabelEditor(interceptor)
      }
    })

    def toggleOtherSectionsAndScroll(sectionId: String): Unit = {
      SectionFocus.clearFocus()
      FormBuilderRpcClient.api.sectionToggleOtherSections(sectionId).foreach { _ =>
        AjaxClient.allEventsProcessedF("sectionToggleOtherSections").foreach { _ =>
          FormBuilderPrivateAPI.moveOutlineContainerIntoView(sectionId)
        }
      }
    }

    // Intercept Option/Alt-click on the section disclosure triangle (caret) or title bar to solo / expand all sections
    dom.document.addEventListener(
      "click",
      (e: dom.MouseEvent) => {
        if (e.altKey && ! e.ctrlKey && ! e.metaKey && ! e.shiftKey) {
          for {
            targetEl  <- Option(e.target).collect { case el: html.Element => el }
            if ! FormRunnerUtils.isViewMode(targetEl) && ! BlockCache.isElemInSectionTemplate(targetEl)
            _         <- targetEl.closestOpt(".fb-main .fr-section-title")
            sectionEl <- targetEl.closestOpt(BlockCache.SectionSelector)
          } locally {
            e.preventDefault()
            e.stopPropagation()
            toggleOtherSectionsAndScroll(sectionEl.id)
          }
        }
      },
      useCapture = true
    )

    def endEdit(commit: Boolean): Unit =
      if (isEditing)
        labelInputOpt.foreach { labelInput =>
          isEditing = false
          if (commit) {
            val newLabelValue    = labelInput.value
            val labelInputOffset = Position.adjustedOffset(labelInput)
            val sectionOpt       = Position.findInCache(BlockCache.sectionGridCache, labelInputOffset.top, labelInputOffset.left)
            labelInput.hide()
            if (newLabelValue != initialLabelValue)
              sectionOpt.foreach { section =>
                section.el.querySelectorT(SectionLabelSelector).textContent = newLabelValue
                SectionFocus.syncDom()
                FormBuilderRpcClient.api.sectionUpdateLabel(section.el.id, newLabelValue)
              }
          } else {
            labelInput.value = initialLabelValue
            labelInput.hide()
          }
        }

    def showLabelEditor(clickInterceptor: html.Element): Unit =
      AjaxClient.allEventsProcessedF("showLabelEditor") foreach { _ =>

        // Clear interceptor click hint, if any
        clickInterceptor.innerText = ""

        // Create single input element, if we don't have one already
        val labelInput = labelInputOpt.getOrElse {

          val labelInputElem =
            dom.document.createInputElement
              .tap(_.classList.add("fb-edit-section-label"))

          dom.document.querySelectorT(".fb-main").appendChild(labelInputElem)

          var lastCompositionEndAtOpt: Option[Double] = None

          labelInputElem.addEventListener("compositionend", (e: dom.Event) => {
            lastCompositionEndAtOpt = Some(e.timeStamp)
          })
          labelInputElem.addEventListener("blur", (_: dom.Event) => endEdit(commit = true))
          labelInputElem.addEventListener(DomEventNames.KeyDown, (e: dom.KeyboardEvent) => {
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
          labelInputOpt = labelInputElem
          labelInputElem
        }

        val interceptorOffset = Position.adjustedOffset(clickInterceptor)

        // From the section title, get the anchor element, which contains the title
        val labelAnchor =
          Position
            .findInCache(BlockCache.sectionGridCache, interceptorOffset.top, interceptorOffset.left)
            .get
            .el
            .querySelectorT(SectionLabelSelector)

        // Set placeholder, done every time to account for a value change when changing current language
        locally {
          val placeholderOutput = SectionGridEditor.sectionGridEditorContainer.childrenT(".fb-type-section-title-label").head
          val placeholderValue  = XFormsUI.getCurrentValue(placeholderOutput)
          labelInput.placeholder = placeholderValue.get
        }

        // Populate and show input
        val currentLabel = labelAnchor.textContent
        initialLabelValue = currentLabel
        isEditing         = true
        labelInput.value  = currentLabel
        labelInput.show()

        // Position and size input
        val inputOffset = DomSupport.Offset(
          top = interceptorOffset.top -
            // Interceptor offset is normalized, so we need to remove the scrollTop when setting the offset
            Position.scrollTop +
            // Vertically center input inside click interceptor
            (clickInterceptor.contentHeightOrZero - labelInput.outerHeight) / 2,
          left = interceptorOffset.left
        )
        labelInput.setOffset(inputOffset)
        labelInput.setOffset(inputOffset) // Workaround for issue on Chrome, see https://github.com/orbeon/orbeon-forms/issues/572
        labelInput.setWidth(clickInterceptor.contentWidthOrZero - 10d)
        labelInput.focus()
      }

    // Update highlight of section title, as a hint users can click to edit
    def updateHighlight(
      updateClass      : (String, html.Element) => Unit,
      clickInterceptor : html.Element
    )                  : Unit = {

      val sectionOpt =
        clickInterceptor.dataset.get("orbeonContainerId")
          .flatMap(dom.document.getElementByIdOpt)
          .orElse {
            val offset = Position.adjustedOffset(clickInterceptor)
            Position.findInCache(BlockCache.sectionGridCache, offset.top, offset.left).map(_.el)
          }

      sectionOpt.foreach { sectionEl =>
        val sectionTitle = sectionEl.querySelectorT(SectionTitleSelector)
        updateClass("hover", sectionTitle)
        sectionMoveHandles
          .find(_.dataset.get("orbeonContainerId").contains(sectionEl.id))
          .foreach(updateClass("hover", _))
      }
    }

    // Show textual indication user can click on empty section title
    def showClickHintIfTitleEmpty(clickInterceptor: html.Element): Unit = {
      val sectionOpt =
        clickInterceptor.dataset.get("orbeonContainerId")
          .flatMap(dom.document.getElementByIdOpt)
          .orElse {
            val interceptorOffset = Position.adjustedOffset(clickInterceptor)
            Position.findInCache(BlockCache.sectionGridCache, interceptorOffset.top, interceptorOffset.left).map(_.el)
          }
      sectionOpt.foreach { sectionEl =>
        val labelAnchor = sectionEl.querySelectorT(SectionLabelSelector)
        if (labelAnchor.textContent.isAllBlank) {
          val outputWithHintMessage = SectionGridEditor.sectionGridEditorContainer.childrenT(".fb-enter-section-title-label").head
          val hintMessage = XFormsUI.getCurrentValue(outputWithHintMessage).get
          clickInterceptor.innerText = hintMessage
        }
      }
    }

    // Create and position click interceptors and section move handles
    locally {

      Position.onOffsetMayHaveChanged(() => {

        val sections = BlockCache.sectionGridCache.elems.collect {
          case block if block.el.matches(BlockCache.SectionSelector) => block.el
        }

        // Create interceptor and move handle divs, so we have enough to cover all the sections
        locally {

          val countToCreate = Math.max(0, sections.size - labelClickInterceptors.size)

          val newInterceptors =
            List.fill(countToCreate) {
              val container = dom.document.createElementT("div")
              container.className = "fb-section-label-editor-click-interceptor"
              container.addEventListener(
                "click",
                (e: dom.MouseEvent) => {
                  val isViewMode = FormRunnerUtils.isViewMode(e.targetT)
                  if (! isViewMode) {
                    if (e.altKey && ! e.ctrlKey && ! e.metaKey && ! e.shiftKey) {
                      e.preventDefault()
                      e.stopPropagation()
                      val offset = Position.adjustedOffset(e.targetT)
                      Position.findInCache(BlockCache.sectionGridCache, offset.top, offset.left).foreach { section =>
                        toggleOtherSectionsAndScroll(section.el.id)
                      }
                    } else {
                      showLabelEditor(e.targetT)
                    }
                  }
                }
              )
              container.addEventListener(
                "mouseover",
                (e: dom.Event) => {
                  val isViewMode = FormRunnerUtils.isViewMode(e.targetT)
                  if (! isViewMode && ! ContainerDnD.isDragging && ! RowEditor.isDragging && ! ControlDnD.isDragging) {
                    updateHighlight(
                      (cssClass: String, el: html.Element) => el.classList.add(cssClass),
                      e.targetT
                    )
                    showClickHintIfTitleEmpty(e.targetT)
                  }
                }
              )

              container.addEventListener("mouseout", (e: dom.Event) => {
                updateHighlight(
                  (cssClass: String, el: html.Element) => el.classList.remove(cssClass),
                  e.targetT
                )
                e.target.asInstanceOf[dom.Element].textContent = ""
              })

              container
            }

          val newMoveHandles =
            List.fill(countToCreate) {
              val handle = dom.document.createElementT("div")
              handle.className = "fb-container-move-handle fb-section-move-handle"
              handle.setAttribute("role", "button")
              val inner = dom.document.createElementT("div")
              val icon  = dom.document.createElementT("i")
              icon.className = "fa fa-grip-vertical fa-fw"
              inner.appendChild(icon)
              handle.appendChild(inner)

              handle.addEventListener(
                "mouseenter",
                (_: dom.Event) => {
                  if (! FormRunnerUtils.isViewMode(handle) && ! ContainerDnD.isDragging && ! RowEditor.isDragging && ! ControlDnD.isDragging) {
                    handle.classList.add("hover")
                    handle.dataset.get("orbeonContainerId")
                      .flatMap(dom.document.getElementByIdOpt)
                      .foreach(_.childrenT(".fr-section-container").foreach(_.classList.add("fb-section-dnd-hover")))
                  }
                }
              )
              handle.addEventListener(
                "mouseleave",
                (_: dom.Event) => {
                  handle.classList.remove("hover")
                  handle.dataset.get("orbeonContainerId")
                    .flatMap(dom.document.getElementByIdOpt)
                    .foreach(_.childrenT(".fr-section-container").foreach(_.classList.remove("fb-section-dnd-hover")))
                }
              )

              handle
            }

          val fbMain = dom.document.querySelector(".fb-main")
          newInterceptors.foreach(fbMain.appendChild)

          labelClickInterceptors :::= newInterceptors
          sectionMoveHandles     :::= newMoveHandles
        }

        // Hide interceptors and move handles we don't need
        for (interceptor <- labelClickInterceptors)
          interceptor.hide()
        for (moveHandle <- sectionMoveHandles)
          moveHandle.hide()

        val moveIconTitle =
          dom.document
            .querySelectorOpt(".fb-grid-move-handle")
            .flatMap(el => Option(el.getAttribute("data-section-title")))
            .getOrElse("")

        // Position interceptor and move handle for each section
        for (((section, interceptor), moveHandle) <- sections.iterator.zip(labelClickInterceptors.iterator).zip(sectionMoveHandles.iterator)) {

          val sectionTitle = section.querySelectorT(SectionTitleSelector)
          val sectionLabel = section.querySelectorT(SectionLabelSelector)
          val canMove      = ! ContainerDnD.isDragging && ! RowEditor.isDragging && ! ControlDnD.isDragging && SectionGridEditor.canSectionOrGridMove(section)

          interceptor.dataset("orbeonContainerId") = section.id
          moveHandle.dataset("orbeonContainerId")  = section.id
          if (moveIconTitle.nonEmpty)
            moveHandle.setAttribute("title", moveIconTitle)

          val labelOffset = sectionLabel.getOffset
          val titleOffset = sectionTitle.getOffset

          val handleReservedWidth =
            if (canMove) {
              if (moveHandle.parentElement != sectionTitle)
                sectionTitle.appendChild(moveHandle)
              moveHandle.show()
              32.0
            } else {
              moveHandle.hide()
              0.0
            }

          // Show, as this might be an interceptor that was previously hidden, and is now reused
          interceptor.show()

          // Start at the label, and extend to the right (stopping before the move handle if present)
          val interceptorOffset = DomSupport.Offset(
            top  = titleOffset.top,
            left = labelOffset.left
          )
          interceptor.setOffset(interceptorOffset)
          interceptor.setHeight(sectionTitle.contentHeightOrZero)
          val availableWidth =
            Math.max(0.0, sectionTitle.contentWidthOrZero - (labelOffset.left - titleOffset.left) - handleReservedWidth)
          interceptor.setWidth(availableWidth)
        }
      })
    }
  }
}
