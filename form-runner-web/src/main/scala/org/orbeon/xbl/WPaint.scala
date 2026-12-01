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
package org.orbeon.xbl

import org.orbeon.fr.rpc.FormRunnerRpcClient
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomEventNames
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.Constants.DummyImageUri
import org.orbeon.xforms.facade.XBLCompanion
import org.orbeon.xforms.{AjaxClient, AjaxEvent, EventListenerSupport, XFormsApp, XFormsXbl}
import org.scalajs.dom
import org.scalajs.dom.{CanvasRenderingContext2D, EventListenerOptions, MutationObserver, MutationObserverInit, html}
import org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.*

import scala.collection.mutable
import scala.scalajs.js
import scala.scalajs.js.JSConverters.*


object WPaint {

  import Private.*

  val DefaultStrokeColor  : String    = "#dc2626"
  val DefaultStrokeWidth  : Int       = 2
  val MaxCanvasEdge       : Int       = 2560
  val MaxUndoSnapshots    : Int       = 25
  val HighlighterAlpha    : Double    = 0.38
  val StrokeWidths        : List[Int] = List(2, 4, 8, 14)
  val CanvasTextFontFamily: String    = """system-ui, -apple-system, "Segoe UI", Roboto, sans-serif"""

  val PresetColors: List[String] = List(
    "#dc2626", // Red
    "#f97316", // Orange
    "#facc15", // Yellow
    "#22c55e", // Green
    "#06b6d4", // Cyan
    "#3b82f6", // Blue
    "#a855f7", // Purple
    "#ec4899", // Pink
    "#ffffff", // White
    "#111827"  // Near-black
  )

  sealed trait Tool {
    def id: String
  }

  object Tool {
    case object Pen         extends Tool { val id = "pen"         }
    case object Highlighter extends Tool { val id = "highlighter" }
    case object Arrow       extends Tool { val id = "arrow"       }
    case object Line        extends Tool { val id = "line"        }
    case object Rectangle   extends Tool { val id = "rectangle"   }
    case object Ellipse     extends Tool { val id = "ellipse"     }
    case object Text        extends Tool { val id = "text"        }
    case object Eraser      extends Tool { val id = "eraser"      }

    val All: List[Tool] = List(Pen, Highlighter, Arrow, Line, Rectangle, Ellipse, Text, Eraser)
  }

  case class Point(x: Double, y: Double)

  case class ArrowGeometry(
    shaftEnd  : Point,
    leftWing  : Point,
    tip       : Point,
    rightWing : Point
  )

  def resolveStartStrokeColor(rawOpt: Option[String]): String =
    rawOpt
      .map(Color.normalizeHexValue)
      .filter(Color.isValidHexColor)
      .getOrElse(DefaultStrokeColor)

  def computeCanvasDimensions(
    naturalWidth  : Int,
    naturalHeight : Int,
    maxEdge       : Int = MaxCanvasEdge
  ): (Int, Int) =
    if (naturalWidth <= 0 || naturalHeight <= 0) {
      (1, 1)
    } else {
      val longest = math.max(naturalWidth, naturalHeight)
      if (longest <= maxEdge) {
        (naturalWidth, naturalHeight)
      } else {
        val scale = maxEdge.toDouble / longest.toDouble
        (
          math.max(1, math.round(naturalWidth * scale).toInt),
          math.max(1, math.round(naturalHeight * scale).toInt)
        )
      }
    }

  def computeArrowGeometry(start: Point, end: Point, lineWidth: Double): ArrowGeometry = {
    val dx  = end.x - start.x
    val dy  = end.y - start.y
    val len = math.hypot(dx, dy)
    if (len < 0.5) {
      ArrowGeometry(end, end, end, end)
    } else {
      val headLen   = math.min(math.max(lineWidth * 3.6, 12.0), math.max(len * 0.65, lineWidth * 2.0))
      val wingAngle = math.Pi / 6.0
      val theta     = math.atan2(dy, dx)
      val leftWing  = Point(
        x = end.x - headLen * math.cos(theta - wingAngle),
        y = end.y - headLen * math.sin(theta - wingAngle)
      )
      val rightWing = Point(
        x = end.x - headLen * math.cos(theta + wingAngle),
        y = end.y - headLen * math.sin(theta + wingAngle)
      )
      val pullback  = math.min(len, headLen * 0.68)
      val shaftEnd  = Point(
        x = end.x - pullback * math.cos(theta),
        y = end.y - pullback * math.sin(theta)
      )
      ArrowGeometry(shaftEnd = shaftEnd, leftWing = leftWing, tip = end, rightWing = rightWing)
    }
  }

  def installToolbarRovingTabIndex(
    toolbarEl    : html.Element,
    eventSupport : EventListenerSupport
  ): Unit =
    if (! hasNativeFocusGroup) {
      def buttons: Vector[html.Button] =
        toolbarEl
          .querySelectorAllT("button.fr-wpaint-btn")
          .collect { case b: html.Button => b }
          .toVector

      val initialBtns = buttons
      initialBtns.zipWithIndex.foreach { case (btn, idx) =>
        btn.tabIndex = if (idx == 0) 0 else -1
      }

      eventSupport.addListener(
        toolbarEl,
        "focusin",
        (ev: dom.FocusEvent) =>
          ev.targetOpt.foreach { target =>
            val btns = buttons
            if (btns.exists(_ eq target)) {
              btns.foreach(b => b.tabIndex = if (b eq target) 0 else -1)
            }
          }
      )

      eventSupport.addListener(
        toolbarEl,
        DomEventNames.KeyDown,
        (ev: dom.KeyboardEvent) => {
          val btns = buttons
          if (btns.nonEmpty) {
            val currentIdx = math.max(0, btns.indexWhere(b => (b eq dom.document.activeElement) || b.tabIndex == 0))
            val isRtl      = dom.window.getComputedStyle(toolbarEl).direction == "rtl"
            val nextIdxOpt =
              ev.key match {
                case "ArrowRight" => Some((currentIdx + (if (isRtl) -1 else 1) + btns.length) % btns.length)
                case "ArrowLeft"  => Some((currentIdx + (if (isRtl) 1 else -1) + btns.length) % btns.length)
                case "Home"       => Some(0)
                case "End"        => Some(btns.length - 1)
                case _            => None
              }

            nextIdxOpt.foreach { nextIdx =>
              ev.preventDefault()
              btns.zipWithIndex.foreach { case (b, idx) =>
                b.tabIndex = if (idx == nextIdx) 0 else -1
              }
              btns(nextIdx).focus()
            }
          }
        }
      )
    }

  private[xbl] def syncToolbarLabelsFromRoot(toolbarEl: html.Element, rootElem: html.Element): Unit =
    syncToolbarLabels(toolbarEl, readLabels(rootElem))

  XFormsXbl.declareCompanion("fr|wpaint", js.constructorOf[WPaintCompanion])

  private class WPaintCompanion(containerElem: html.Element) extends XBLCompanion {

    private object EventSupport extends EventListenerSupport
    private object SessionEvents extends EventListenerSupport

    private val blobUrls                                  = mutable.Set.empty[String]
    private var observerOpt: Option[MutationObserver]     = None
    private var mountedBgSrcOpt: Option[String]           = None
    private var loadGeneration: Int                       = 0

    // Persistent user tool settings across image swaps within the same control instance
    private var activeTool: Tool                          = Tool.Pen
    private var strokeColor: String                       = DefaultStrokeColor
    private var strokeColorInitialized: Boolean           = false
    private var fillColorOpt: Option[String]              = None
    private var strokeWidth: Int                          = DefaultStrokeWidth

    // Active mounted editor DOM & state
    private var sessionOpt: Option[EditorSession]         = None
    private var openPopoverOpt: Option[OpenPopover]       = None

    override def init(): Unit = {
      rootElemOpt.foreach { rootElem =>
        strokeColor = resolveStartStrokeColor(rootElem.attValueOpt("data-start-stroke-color"))
        strokeColorInitialized = true

        resolveDummyImages()
        syncWithDom()

        val observer = new MutationObserver((_, _) => {
          resolveDummyImages()
          syncWithDom()
        })
        observer.observe(
          containerElem,
          new MutationObserverInit {
            childList       = true
            subtree         = true
            attributes      = true
            attributeFilter = ObservedAttributes.toJSArray
          }
        )
        observerOpt = Some(observer)

        EventSupport.addListener(
          dom.document,
          DomEventNames.Click,
          (ev: dom.MouseEvent) =>
            openPopoverOpt.foreach { open =>
              ev.targetOpt.foreach { target =>
                if (! open.popoverEl.contains(target) && ! open.triggerBtn.contains(target))
                  closeActivePopover(restoreFocus = false)
              }
            }
        )

        EventSupport.addListener(
          dom.window,
          "resize",
          (_: dom.Event) => {
            openPopoverOpt.foreach(positionPopover)
            sessionOpt.foreach(s => syncWrappedSeparators(s.toolbarEl))
          }
        )

        EventSupport.addListener(
          dom.document,
          "scroll",
          (ev: dom.Event) =>
            openPopoverOpt.foreach { open =>
              val inside = ev.targetOpt.exists(open.popoverEl.contains)
              if (! inside) {
                if (open.triggerBtn.isVisible)
                  positionPopover(open)
                else
                  closeActivePopover(restoreFocus = false)
              }
            },
          useCapture = true
        )
      }
    }

    override def destroy(): Unit = {
      loadGeneration += 1
      closeActivePopover(restoreFocus = false)
      teardownSession(commitPendingText = false)
      SessionEvents.clearAllListeners()
      EventSupport.clearAllListeners()
      observerOpt.foreach(_.disconnect())
      observerOpt = None
      if (XFormsApp.isBrowserEnvironment) {
        blobUrls.foreach(dom.URL.revokeObjectURL)
        blobUrls.clear()
      }
    }

    def enabled  (): Unit = ()
    def readonly (): Unit = ()
    def readwrite(): Unit = ()

    private def rootElemOpt: Option[html.Element] =
      containerElem.querySelectorOpt(".fr-wpaint-root")

    private def editorHostOpt: Option[html.Element] =
      containerElem.querySelectorOpt(".fr-wpaint-editor")

    private def imageOutputImgOpt: Option[html.Image] =
      containerElem
        .querySelectorOpt(".fr-wpaint-image:not(.xforms-disabled) img")
        .map(_.asInstanceOf[html.Image])

    private def annotationOutputImgOpt: Option[html.Image] =
      containerElem
        .querySelectorOpt(".fr-wpaint-annotation:not(.xforms-disabled) img")
        .map(_.asInstanceOf[html.Image])

    private def resolveDummyImages(): Unit =
      if (XFormsApp.isBrowserEnvironment) {
        rootElemOpt.filter(_.attValueOpt("data-has-image").contains("true")).foreach { _ =>
          containerElem
            .querySelectorAllT(".xforms-mediatype-image:not(.xforms-disabled)")
            .foreach { outputElem =>
              outputElem.querySelectorOpt("img").foreach { imgElem =>
                val img = imgElem.asInstanceOf[html.Image]
                if (img.src.contains(DummyImageUri) && ! outputElem.hasAttribute("data-orbeon-retrieving")) {
                  outputElem.setAttribute("data-orbeon-retrieving", "true")
                  val targetId = if (outputElem.id.nonEmpty) outputElem.id else containerElem.id
                  FormRunnerRpcClient.api
                    .retrieveResource(getXFormsFormOrThrow.deNamespaceIdIfNeeded(targetId))
                    .foreach { urlOpt =>
                      outputElem.removeAttribute("data-orbeon-retrieving")
                      urlOpt.foreach { url =>
                        img.src = url.toString
                        if (url.getScheme == "blob")
                          blobUrls += url.toString
                        syncWithDom()
                      }
                    }
                }
              }
            }
        }
      }

    private def syncWithDom(): Unit =
      rootElemOpt.foreach { rootElem =>
        if (! strokeColorInitialized) {
          strokeColor = resolveStartStrokeColor(rootElem.attValueOpt("data-start-stroke-color"))
          strokeColorInitialized = true
        }

        val hasImage            = rootElem.attValueOpt("data-has-image").contains("true")
        val isReadonly          = rootElem.attValueOpt("data-readonly").contains("true") || isMarkedReadonly
        val hasCustomAnnotation = rootElem.attValueOpt("data-has-custom-annotation").contains("true")

        if (! hasImage || isReadonly) {
          closeActivePopover(restoreFocus = false)
          teardownSession(commitPendingText = isReadonly && hasImage)
        } else {
          imageOutputImgOpt
            .map(img => (img, img.getAttribute("src").trimAllToEmpty))
            .filter { case (_, rawSrc) => rawSrc.nonEmpty && ! rawSrc.contains(DummyImageUri) }
            .foreach { case (imageEl, _) =>
              val resolvedSrc          = imageEl.src
              val sessionStillAttached = sessionOpt.exists(s => containerElem.contains(s.toolbarEl))
              if (! mountedBgSrcOpt.contains(resolvedSrc) || ! sessionStillAttached) {
                val annReadyOpt: Option[Option[String]] =
                  if (hasCustomAnnotation)
                    annotationOutputImgOpt
                      .filter(a => ! a.getAttribute("src").trimAllToEmpty.contains(DummyImageUri))
                      .map(_.src)
                      .filter(_.nonEmpty)
                      .map(Some(_))
                  else
                    Some(None)

                annReadyOpt.foreach { annSrcOpt =>
                  mountEditorForImage(rootElem, imageEl, resolvedSrc, annSrcOpt)
                }
              } else {
                sessionOpt.foreach { session =>
                  val updatedLabels = readLabels(rootElem)
                  if (updatedLabels != session.labels) {
                    closeActivePopover(restoreFocus = false)
                    session.labels = updatedLabels
                    syncToolbarLabels(session.toolbarEl, updatedLabels)
                  }
                }
              }
            }
        }
      }

    private def teardownSession(commitPendingText: Boolean): Unit = {
      if (commitPendingText)
        sessionOpt.foreach(commitActiveText(_, syncServer = true))

      SessionEvents.clearAllListeners()
      sessionOpt.foreach { s =>
        s.editorHost.innerHTML = ""
      }
      sessionOpt      = None
      mountedBgSrcOpt = None
    }

    private def mountEditorForImage(
      rootElem         : html.Element,
      imageEl          : html.Image,
      bgSrc            : String,
      annotationSrcOpt : Option[String]
    ): Unit =
      editorHostOpt.foreach { editorHost =>
        closeActivePopover(restoreFocus = false)
        teardownSession(commitPendingText = false)

        mountedBgSrcOpt = Some(bgSrc)
        loadGeneration += 1
        val gen = loadGeneration

        whenImageReady(imageEl, bgSrc) { loadedBgImg =>
          if (gen == loadGeneration && mountedBgSrcOpt.contains(bgSrc)) {
            val (canvasW, canvasH) =
              computeCanvasDimensions(loadedBgImg.naturalWidth, loadedBgImg.naturalHeight, MaxCanvasEdge)

            val labels  = readLabels(rootElem)
            val session = buildEditorDom(editorHost, labels, canvasW, canvasH)
            sessionOpt  = Some(session)

            session.ctxBgOpt.foreach { ctxBg =>
              ctxBg.clearRect(0, 0, canvasW, canvasH)
              ctxBg.drawImage(loadedBgImg, 0, 0, canvasW, canvasH)
            }

            annotationSrcOpt match {
              case Some(annSrc) =>
                val domAnnOpt = annotationOutputImgOpt.filter(_.src == annSrc)
                whenImageReady(domAnnOpt.getOrElse(createDetachedImage(annSrc)), annSrc) { loadedAnnImg =>
                  if (gen == loadGeneration && sessionOpt.contains(session)) {
                    session.ctxMainOpt.foreach { ctxMain =>
                      ctxMain.clearRect(0, 0, canvasW, canvasH)
                      ctxMain.drawImage(loadedAnnImg, 0, 0, canvasW, canvasH)
                    }
                    val initialCanvasOpt = session.ctxMainOpt.flatMap(_ => captureSnapshotCanvas(session.canvasMain))
                    session.undoStack.clear()
                    session.undoStack += Snapshot(initialCanvasOpt, hasContent = true)
                    session.undoIndex = 0
                    updateToolbarStates(session)
                  }
                }
              case None =>
                session.undoStack.clear()
                session.undoStack += Snapshot(canvasOpt = None, hasContent = false)
                session.undoIndex = 0
                updateToolbarStates(session)
            }
          }
        }
      }

    private def buildEditorDom(
      editorHost : html.Element,
      labels     : Labels,
      canvasW    : Int,
      canvasH    : Int
    ): EditorSession = {
      editorHost.innerHTML = ""

      val toolbarEl = dom.document.createDivElement
      toolbarEl.className = "fr-wpaint-toolbar"
      toolbarEl.setAttribute("role", "toolbar")
      toolbarEl.setAttribute("focusgroup", "toolbar wrap")
      toolbarEl.setAttribute("aria-label", labels.toolbar)

      // 1. Drawing tools group
      val toolsGroup = dom.document.createDivElement
      toolsGroup.className = "fr-wpaint-group fr-wpaint-group-tools"
      toolsGroup.setAttribute("role", "group")
      toolsGroup.setAttribute("aria-label", labels.tools)

      val toolButtons = mutable.LinkedHashMap.empty[Tool, html.Button]
      Tool.All.foreach { tool =>
        val label = labels.forTool(tool)
        val btn   = createToolbarButton(label, svgForTool(tool))
        btn.setAttribute("data-tool", tool.id)
        btn.setAttribute("aria-pressed", (tool == activeTool).toString)
        SessionEvents.addListener(
          btn,
          DomEventNames.Click,
          (_: dom.MouseEvent) => sessionOpt.foreach(selectTool(_, tool))
        )
        toolsGroup.appendChild(btn)
        toolButtons(tool) = btn
      }

      // 2. Style controls group (Stroke color, Fill color, Stroke width)
      val styleGroup = dom.document.createDivElement
      styleGroup.className = "fr-wpaint-group fr-wpaint-group-style"
      styleGroup.setAttribute("role", "group")
      styleGroup.setAttribute("aria-label", labels.style)

      val strokeColorBtn    = createPopoverTriggerButton(labels.strokeColor)
      strokeColorBtn.setAttribute("data-action", "stroke-color")
      val strokeSwatchSpan  = dom.document.createElementT("span")
      strokeSwatchSpan.className = "fr-wpaint-swatch-indicator fr-wpaint-swatch-stroke"
      strokeColorBtn.insertBefore(strokeSwatchSpan, strokeColorBtn.firstChild)

      val fillColorBtn   = createPopoverTriggerButton(labels.fillColor)
      fillColorBtn.setAttribute("data-action", "fill-color")
      val fillSwatchSpan = dom.document.createElementT("span")
      fillSwatchSpan.className = "fr-wpaint-swatch-indicator fr-wpaint-swatch-fill"
      fillColorBtn.insertBefore(fillSwatchSpan, fillColorBtn.firstChild)

      val strokeWidthBtn  = createPopoverTriggerButton(labels.strokeWidth)
      strokeWidthBtn.setAttribute("data-action", "stroke-width")
      val widthIndicator  = dom.document.createElementT("span")
      widthIndicator.className = "fr-wpaint-width-indicator"
      val widthDot = dom.document.createElementT("span")
      widthDot.className = "fr-wpaint-width-dot"
      widthIndicator.appendChild(widthDot)
      strokeWidthBtn.insertBefore(widthIndicator, strokeWidthBtn.firstChild)

      styleGroup.appendChild(strokeColorBtn)
      styleGroup.appendChild(fillColorBtn)
      styleGroup.appendChild(strokeWidthBtn)

      // 3. History & clear actions group
      val historyGroup = dom.document.createDivElement
      historyGroup.className = "fr-wpaint-group fr-wpaint-group-history"
      historyGroup.setAttribute("role", "group")
      historyGroup.setAttribute("aria-label", labels.history)

      val undoBtn  = createToolbarButton(labels.undo, Icons.Undo)
      val redoBtn  = createToolbarButton(labels.redo, Icons.Redo)
      val clearBtn = createToolbarButton(labels.clear, Icons.Clear)

      undoBtn.setAttribute("data-action", "undo")
      redoBtn.setAttribute("data-action", "redo")
      clearBtn.setAttribute("data-action", "clear")

      historyGroup.appendChild(undoBtn)
      historyGroup.appendChild(redoBtn)
      historyGroup.appendChild(clearBtn)

      toolbarEl.appendChild(toolsGroup)
      toolbarEl.appendChild(createSeparator())
      toolbarEl.appendChild(styleGroup)
      toolbarEl.appendChild(createSeparator())
      toolbarEl.appendChild(historyGroup)

      // Stage & stacked canvases
      val stageEl = dom.document.createDivElement
      stageEl.className = "fr-wpaint-stage"

      val wrapperEl = dom.document.createDivElement
      wrapperEl.className = "fr-wpaint-canvas-wrapper"

      val canvasBg   = createCanvas("fr-wpaint-canvas-bg", canvasW, canvasH)
      val canvasMain = createCanvas("fr-wpaint-canvas-main", canvasW, canvasH)
      val canvasTemp = createCanvas("fr-wpaint-canvas-temp", canvasW, canvasH)

      val textInput = dom.document.createElement("textarea").asInstanceOf[html.TextArea]
      textInput.className  = "fr-wpaint-text-input xforms-hidden"
      textInput.spellcheck = false
      textInput.rows       = 1

      wrapperEl.appendChild(canvasBg)
      wrapperEl.appendChild(canvasMain)
      wrapperEl.appendChild(canvasTemp)
      wrapperEl.appendChild(textInput)
      stageEl.appendChild(wrapperEl)

      editorHost.appendChild(toolbarEl)
      editorHost.appendChild(stageEl)

      installToolbarRovingTabIndex(toolbarEl, SessionEvents)

      val session = new EditorSession(
        editorHost      = editorHost,
        labels          = labels,
        toolbarEl       = toolbarEl,
        toolButtons     = toolButtons.toMap,
        strokeColorBtn  = strokeColorBtn,
        strokeSwatchEl  = strokeSwatchSpan,
        fillColorBtn    = fillColorBtn,
        fillSwatchEl    = fillSwatchSpan,
        strokeWidthBtn  = strokeWidthBtn,
        widthDotEl      = widthDot,
        undoBtn         = undoBtn,
        redoBtn         = redoBtn,
        clearBtn        = clearBtn,
        wrapperEl       = wrapperEl,
        canvasBg        = canvasBg,
        canvasMain      = canvasMain,
        canvasTemp      = canvasTemp,
        ctxBgOpt        = getContext2dOpt(canvasBg),
        ctxMainOpt      = getContext2dOpt(canvasMain),
        ctxTempOpt      = getContext2dOpt(canvasTemp),
        textInput       = textInput
      )

      wireSessionEvents(session)
      updateToolbarStates(session)
      dom.window.requestAnimationFrame(_ => syncWrappedSeparators(toolbarEl))
      session
    }

    private def wireSessionEvents(session: EditorSession): Unit = {

      SessionEvents.addListener(
        session.strokeColorBtn,
        DomEventNames.Click,
        (ev: dom.MouseEvent) => {
          ev.stopPropagation()
          toggleStrokeColorPopover(session)
        }
      )

      SessionEvents.addListener(
        session.fillColorBtn,
        DomEventNames.Click,
        (ev: dom.MouseEvent) => {
          ev.stopPropagation()
          toggleFillColorPopover(session)
        }
      )

      SessionEvents.addListener(
        session.strokeWidthBtn,
        DomEventNames.Click,
        (ev: dom.MouseEvent) => {
          ev.stopPropagation()
          toggleStrokeWidthPopover(session)
        }
      )

      SessionEvents.addListener(
        session.undoBtn,
        DomEventNames.Click,
        (_: dom.MouseEvent) =>
          if (! isAriaDisabled(session.undoBtn))
            performUndo(session)
      )

      SessionEvents.addListener(
        session.redoBtn,
        DomEventNames.Click,
        (_: dom.MouseEvent) =>
          if (! isAriaDisabled(session.redoBtn))
            performRedo(session)
      )

      SessionEvents.addListener(
        session.clearBtn,
        DomEventNames.Click,
        (_: dom.MouseEvent) =>
          if (! isAriaDisabled(session.clearBtn))
            performClear(session)
      )

      // Keyboard shortcuts (Ctrl/Cmd+Z, Ctrl/Cmd+Shift+Z, Ctrl+Y) when focus is inside the component
      SessionEvents.addListener(
        session.editorHost,
        DomEventNames.KeyDown,
        (ev: dom.KeyboardEvent) =>
          if (! (ev.target eq session.textInput)) {
            val mod = ev.ctrlKey || ev.metaKey
            if (mod && ! ev.altKey && ev.key.equalsIgnoreCase("z")) {
              ev.preventDefault()
              if (ev.shiftKey)
                performRedo(session)
              else
                performUndo(session)
            } else if (ev.ctrlKey && ! ev.metaKey && ! ev.altKey && ev.key.equalsIgnoreCase("y")) {
              ev.preventDefault()
              performRedo(session)
            } else if (ev.key == "Escape" && session.activeStrokeOpt.isDefined) {
              ev.preventDefault()
              cancelActiveStroke(session)
            }
          }
      )

      // Inline text input handlers
      SessionEvents.addListener(
        session.textInput,
        DomEventNames.Input,
        (_: dom.Event) => autoSizeTextInput(session)
      )

      SessionEvents.addListener(
        session.textInput,
        DomEventNames.KeyDown,
        (ev: dom.KeyboardEvent) =>
          if (ev.key == "Escape") {
            ev.preventDefault()
            ev.stopPropagation()
            hideTextInput(session)
          } else if (ev.key == "Enter" && (ev.ctrlKey || ev.metaKey)) {
            ev.preventDefault()
            commitActiveText(session, syncServer = true)
          }
      )

      SessionEvents.addListener(
        session.textInput,
        DomEventNames.FocusOut,
        (ev: dom.FocusEvent) =>
          if (session.textActive) {
            val intoStyleOrPopover =
              Option(ev.relatedTarget)
                .collect { case n: dom.Node => n }
                .exists { targetNode =>
                  session.toolbarEl.querySelectorOpt(".fr-wpaint-group-style").exists(_.contains(targetNode)) ||
                  openPopoverOpt.exists(_.popoverEl.contains(targetNode))
                }
            if (! intoStyleOrPopover)
              commitActiveText(session, syncServer = true)
          }
      )

      // Pointer drawing events on canvasTemp
      SessionEvents.addListener(
        session.canvasTemp,
        "pointerdown",
        (ev: dom.PointerEvent) =>
          if (ev.button == 0) {
            closeActivePopover(restoreFocus = false)
            if (activeTool == Tool.Text) {
              ev.preventDefault()
              if (session.textActive)
                commitActiveText(session, syncServer = true)
              openTextInputAt(session, ev)
            } else {
              if (session.textActive)
                commitActiveText(session, syncServer = true)
              ev.preventDefault()
              startPointerStroke(session, ev)
            }
          }
      )

      SessionEvents.addListener(
        session.canvasTemp,
        "pointermove",
        (ev: dom.PointerEvent) =>
          if (session.activeStrokeOpt.exists(_.pointerId == ev.pointerId)) {
            ev.preventDefault()
            movePointerStroke(session, ev)
          }
      )

      SessionEvents.addListener(
        session.canvasTemp,
        "pointerup",
        (ev: dom.PointerEvent) =>
          if (session.activeStrokeOpt.exists(_.pointerId == ev.pointerId)) {
            ev.preventDefault()
            finishPointerStroke(session, ev)
          }
      )

      SessionEvents.addListener(
        session.canvasTemp,
        "pointercancel",
        (ev: dom.PointerEvent) =>
          if (session.activeStrokeOpt.exists(_.pointerId == ev.pointerId))
            cancelActiveStroke(session)
      )
    }

    private def selectTool(session: EditorSession, tool: Tool): Unit = {
      if (session.textActive)
        commitActiveText(session, syncServer = true)
      closeActivePopover(restoreFocus = false)
      activeTool = tool
      updateToolbarStates(session)
    }

    private def canvasPoint(session: EditorSession, ev: dom.PointerEvent): Point = {
      val rect   = session.canvasTemp.getBoundingClientRect()
      val scaleX = if (rect.width > 0) session.canvasMain.width.toDouble / rect.width else 1.0
      val scaleY = if (rect.height > 0) session.canvasMain.height.toDouble / rect.height else 1.0
      Point(
        x = (ev.clientX - rect.left) * scaleX,
        y = (ev.clientY - rect.top) * scaleY
      )
    }

    private def currentDisplayScale(session: EditorSession): Double = {
      val rect = session.canvasTemp.getBoundingClientRect()
      if (rect.width > 0) session.canvasMain.width.toDouble / rect.width else 1.0
    }

    private def startPointerStroke(session: EditorSession, ev: dom.PointerEvent): Unit = {
      trySetPointerCapture(session.canvasTemp, ev.pointerId)

      val pt           = canvasPoint(session, ev)
      val displayScale = currentDisplayScale(session)
      val baseWidth    = strokeWidth.toDouble * displayScale
      val effectiveW   =
        activeTool match {
          case Tool.Highlighter | Tool.Eraser => baseWidth * 3.0
          case _                              => baseWidth
        }

      val stroke = ActiveStroke(
        pointerId       = ev.pointerId,
        tool            = activeTool,
        start           = pt,
        points          = mutable.ArrayBuffer(pt),
        scaledLineWidth = effectiveW,
        strokeColor     = strokeColor,
        fillColorOpt    = fillColorOpt
      )
      session.activeStrokeOpt = Some(stroke)

      stroke.tool match {
        case Tool.Pen =>
          session.ctxMainOpt.foreach { ctx =>
            drawDot(ctx, pt, stroke.scaledLineWidth, stroke.strokeColor, erase = false)
          }
        case Tool.Eraser =>
          session.ctxMainOpt.foreach { ctx =>
            drawDot(ctx, pt, stroke.scaledLineWidth, stroke.strokeColor, erase = true)
          }
        case Tool.Highlighter =>
          session.ctxTempOpt.foreach { ctxTemp =>
            clearCanvas(ctxTemp, session.canvasTemp)
            session.canvasTemp.style.opacity = HighlighterAlpha.toString
            drawDot(ctxTemp, pt, stroke.scaledLineWidth, stroke.strokeColor, erase = false)
          }
        case _ =>
          session.ctxTempOpt.foreach(clearCanvas(_, session.canvasTemp))
      }
    }

    private def movePointerStroke(session: EditorSession, ev: dom.PointerEvent): Unit =
      session.activeStrokeOpt.foreach { stroke =>
        val pt   = canvasPoint(session, ev)
        val prev = stroke.points.last
        stroke.points += pt

        stroke.tool match {
          case Tool.Pen =>
            session.ctxMainOpt.foreach { ctx =>
              drawSegment(ctx, prev, pt, stroke.scaledLineWidth, stroke.strokeColor, erase = false)
            }
          case Tool.Eraser =>
            session.ctxMainOpt.foreach { ctx =>
              drawSegment(ctx, prev, pt, stroke.scaledLineWidth, stroke.strokeColor, erase = true)
            }
          case Tool.Highlighter =>
            session.ctxTempOpt.foreach { ctxTemp =>
              clearCanvas(ctxTemp, session.canvasTemp)
              drawPolyline(ctxTemp, stroke.points, stroke.scaledLineWidth, stroke.strokeColor)
            }
          case shapeTool =>
            session.ctxTempOpt.foreach { ctxTemp =>
              clearCanvas(ctxTemp, session.canvasTemp)
              val endPt = if (ev.shiftKey) constrainPoint(stroke.start, pt, shapeTool) else pt
              drawShape(ctxTemp, shapeTool, stroke.start, endPt, stroke.scaledLineWidth, stroke.strokeColor, stroke.fillColorOpt)
            }
        }
      }

    private def finishPointerStroke(session: EditorSession, ev: dom.PointerEvent): Unit =
      session.activeStrokeOpt.foreach { stroke =>
        tryReleasePointerCapture(session.canvasTemp, ev.pointerId)
        val pt = canvasPoint(session, ev)

        stroke.tool match {
          case Tool.Pen | Tool.Eraser =>
            // Already drawn incrementally onto canvasMain
          case Tool.Highlighter =>
            session.ctxMainOpt.foreach { ctxMain =>
              ctxMain.save()
              ctxMain.globalAlpha = HighlighterAlpha
              ctxMain.drawImage(session.canvasTemp, 0, 0)
              ctxMain.restore()
            }
            session.canvasTemp.style.opacity = ""
            session.ctxTempOpt.foreach(clearCanvas(_, session.canvasTemp))
          case shapeTool =>
            val endPt = if (ev.shiftKey) constrainPoint(stroke.start, pt, shapeTool) else pt
            session.ctxTempOpt.foreach(clearCanvas(_, session.canvasTemp))
            if (math.hypot(endPt.x - stroke.start.x, endPt.y - stroke.start.y) >= 1.0) {
              session.ctxMainOpt.foreach { ctxMain =>
                drawShape(ctxMain, shapeTool, stroke.start, endPt, stroke.scaledLineWidth, stroke.strokeColor, stroke.fillColorOpt)
              }
            } else {
              session.activeStrokeOpt = None
              return
            }
        }

        session.activeStrokeOpt = None
        recordUndoAndSync(session, hasContent = true)
      }

    private def cancelActiveStroke(session: EditorSession): Unit = {
      session.activeStrokeOpt.foreach { stroke =>
        tryReleasePointerCapture(session.canvasTemp, stroke.pointerId)
        if (stroke.tool == Tool.Pen || stroke.tool == Tool.Eraser)
          restoreSnapshotAtIndex(session, session.undoIndex)
      }
      session.canvasTemp.style.opacity = ""
      session.ctxTempOpt.foreach(clearCanvas(_, session.canvasTemp))
      session.activeStrokeOpt = None
    }

    private def openTextInputAt(session: EditorSession, ev: dom.PointerEvent): Unit = {
      val rect = session.canvasTemp.getBoundingClientRect()
      if (rect.width > 0 && rect.height > 0) {
        val visualFontPx = visualTextFontSizePx(strokeWidth)
        val rawLeft      = ev.clientX - rect.left
        val rawTop       = ev.clientY - rect.top
        val clampedLeft  = math.max(0.0, math.min(rawLeft, rect.width - 40.0))
        val clampedTop   = math.max(0.0, math.min(rawTop - visualFontPx * 0.5, rect.height - visualFontPx * 1.4))

        val ta = session.textInput
        ta.value            = ""
        ta.style.left       = s"${clampedLeft}px"
        ta.style.top        = s"${clampedTop}px"
        ta.style.color      = strokeColor
        ta.style.fontSize   = s"${visualFontPx}px"
        ta.classList.remove("xforms-hidden")

        session.textActive  = true
        session.textCssLeft = clampedLeft
        session.textCssTop  = clampedTop
        autoSizeTextInput(session)

        dom.window.requestAnimationFrame(_ => if (session.textActive) ta.focus())
      }
    }

    private def autoSizeTextInput(session: EditorSession): Unit = {
      val ta = session.textInput
      val wrapperRect = session.wrapperEl.getBoundingClientRect()
      val maxWidth    = math.max(60.0, wrapperRect.width - session.textCssLeft - 4.0)
      ta.style.width  = "auto"
      ta.style.height = "auto"
      val desiredW    = math.min(maxWidth, math.max(60.0, ta.scrollWidth.toDouble + 12.0))
      val desiredH    = math.max(24.0, ta.scrollHeight.toDouble + 4.0)
      ta.style.width  = s"${desiredW}px"
      ta.style.height = s"${desiredH}px"
    }

    private def hideTextInput(session: EditorSession): Unit = {
      session.textActive = false
      session.textInput.value = ""
      session.textInput.classList.add("xforms-hidden")
    }

    private def commitActiveText(session: EditorSession, syncServer: Boolean): Unit =
      if (session.textActive) {
        val rawText = session.textInput.value
        val cssLeft = session.textCssLeft
        val cssTop  = session.textCssTop
        hideTextInput(session)

        if (rawText.trimAllToOpt.isDefined) {
          session.ctxMainOpt.foreach { ctxMain =>
            val scale        = currentDisplayScale(session)
            val visualFontPx = visualTextFontSizePx(strokeWidth)
            val canvasFontPx = visualFontPx * scale
            val lineHeightPx = canvasFontPx * 1.25
            // Account for 1px border + 2px top / 4px left padding on `.fr-wpaint-text-input`
            val startX       = (cssLeft + 5.0) * scale
            val startY       = (cssTop + 3.0) * scale

            ctxMain.save()
            ctxMain.fillStyle    = strokeColor
            ctxMain.font         = s"600 ${canvasFontPx}px $CanvasTextFontFamily"
            ctxMain.textBaseline = "top"

            rawText.linesIterator.zipWithIndex.foreach { case (line, lineIdx) =>
              if (line.nonEmpty)
                ctxMain.fillText(line, startX, startY + lineIdx * lineHeightPx)
            }
            ctxMain.restore()
          }
          if (syncServer)
            recordUndoAndSync(session, hasContent = true)
        }
      }

    private def captureSnapshotCanvas(source: html.Canvas): Option[html.Canvas] = {
      val snap = createCanvas("fr-wpaint-snapshot", source.width, source.height)
      getContext2dOpt(snap).map { ctx =>
        ctx.drawImage(source, 0, 0)
        snap
      }
    }

    private def recordUndoAndSync(session: EditorSession, hasContent: Boolean): Unit = {
      if (session.undoIndex < session.undoStack.length - 1)
        session.undoStack.remove(session.undoIndex + 1, session.undoStack.length - session.undoIndex - 1)

      val canvasOpt =
        if (hasContent)
          session.ctxMainOpt.flatMap(_ => captureSnapshotCanvas(session.canvasMain))
        else
          None

      session.undoStack += Snapshot(canvasOpt, hasContent = hasContent)
      if (session.undoStack.length > MaxUndoSnapshots)
        session.undoStack.remove(0)
      session.undoIndex = session.undoStack.length - 1

      updateToolbarStates(session)
      sendAnnotationToServer(session)
    }

    private def performUndo(session: EditorSession): Unit = {
      if (session.textActive)
        commitActiveText(session, syncServer = true)
      if (session.undoIndex > 0) {
        session.undoIndex -= 1
        restoreSnapshotAtIndex(session, session.undoIndex)
        updateToolbarStates(session)
        sendAnnotationToServer(session)
      }
    }

    private def performRedo(session: EditorSession): Unit = {
      if (session.textActive)
        commitActiveText(session, syncServer = true)
      if (session.undoIndex < session.undoStack.length - 1) {
        session.undoIndex += 1
        restoreSnapshotAtIndex(session, session.undoIndex)
        updateToolbarStates(session)
        sendAnnotationToServer(session)
      }
    }

    private def performClear(session: EditorSession): Unit = {
      if (session.textActive)
        hideTextInput(session)
      val currentHasContent = session.undoStack.lift(session.undoIndex).exists(_.hasContent)
      if (currentHasContent) {
        session.ctxMainOpt.foreach(clearCanvas(_, session.canvasMain))
        recordUndoAndSync(session, hasContent = false)
      }
    }

    private def restoreSnapshotAtIndex(
      session : EditorSession,
      index   : Int
    ): Unit =
      session.undoStack.lift(index).foreach { snap =>
        session.ctxMainOpt.foreach { ctxMain =>
          clearCanvas(ctxMain, session.canvasMain)
          snap.canvasOpt.foreach { snapCanvas =>
            ctxMain.drawImage(snapCanvas, 0, 0, session.canvasMain.width, session.canvasMain.height)
          }
        }
      }

    private def sendAnnotationToServer(session: EditorSession): Unit = {
      val currentHasContent = session.undoStack.lift(session.undoIndex).exists(_.hasContent)
      val valueToSend =
        if (! currentHasContent) {
          "" // Signals wpaint.xbl handler to reset <annotation> back to ../image
        } else {
          val outCanvas = createCanvas("fr-wpaint-canvas-export", session.canvasMain.width, session.canvasMain.height)
          getContext2dOpt(outCanvas) match {
            case Some(ctxOut) =>
              ctxOut.drawImage(session.canvasBg, 0, 0)
              ctxOut.drawImage(session.canvasMain, 0, 0)
              outCanvas.toDataURL("image/png")
            case None =>
              ""
          }
        }

      AjaxClient.fireEvent(
        AjaxEvent(
          eventName  = "fr-update-annotation",
          targetId   = containerElem.id,
          properties = Map("value" -> valueToSend)
        )
      )
    }

    private def updateToolbarStates(session: EditorSession): Unit = {
      session.toolButtons.foreach { case (tool, btn) =>
        btn.setAttribute("aria-pressed", (tool == activeTool).toString)
      }

      session.canvasTemp.toggleClass("fr-wpaint-cursor-text", activeTool == Tool.Text)

      // Stroke swatch
      session.strokeSwatchEl.style.backgroundColor = strokeColor

      // Fill swatch
      fillColorOpt match {
        case Some(fill) =>
          session.fillSwatchEl.classList.remove("fr-wpaint-swatch-empty")
          session.fillSwatchEl.style.backgroundColor = fill
        case None =>
          session.fillSwatchEl.classList.add("fr-wpaint-swatch-empty")
          session.fillSwatchEl.style.backgroundColor = ""
      }

      // Stroke width dot
      val dotSizePx = strokeWidth match {
        case w if w <= 2 => 4
        case w if w <= 4 => 6
        case w if w <= 8 => 9
        case _           => 12
      }
      session.widthDotEl.style.width  = s"${dotSizePx}px"
      session.widthDotEl.style.height = s"${dotSizePx}px"

      // History buttons (`aria-disabled` keeps roving focus intact)
      val canUndo  = session.undoIndex > 0
      val canRedo  = session.undoIndex < session.undoStack.length - 1
      val canClear = session.undoStack.lift(session.undoIndex).exists(_.hasContent)

      setAriaDisabled(session.undoBtn, ! canUndo)
      setAriaDisabled(session.redoBtn, ! canRedo)
      setAriaDisabled(session.clearBtn, ! canClear)
    }

    // ---- Popovers (Stroke Color, Fill Color, Stroke Width) ----

    private def toggleStrokeColorPopover(session: EditorSession): Unit =
      if (openPopoverOpt.exists(_.triggerBtn eq session.strokeColorBtn)) {
        closeActivePopover(restoreFocus = true)
      } else {
        openColorPopover(
          session        = session,
          triggerBtn     = session.strokeColorBtn,
          allowNoFill    = false,
          currentColorOpt = Some(strokeColor),
          onPick         = pickedOpt => {
            pickedOpt.foreach { c =>
              strokeColor = c
              if (session.textActive)
                session.textInput.style.color = c
            }
            updateToolbarStates(session)
          }
        )
      }

    private def toggleFillColorPopover(session: EditorSession): Unit =
      if (openPopoverOpt.exists(_.triggerBtn eq session.fillColorBtn)) {
        closeActivePopover(restoreFocus = true)
      } else {
        openColorPopover(
          session         = session,
          triggerBtn      = session.fillColorBtn,
          allowNoFill     = true,
          currentColorOpt = fillColorOpt,
          onPick          = pickedOpt => {
            fillColorOpt = pickedOpt
            updateToolbarStates(session)
          }
        )
      }

    private def openColorPopover(
      session         : EditorSession,
      triggerBtn      : html.Button,
      allowNoFill     : Boolean,
      currentColorOpt : Option[String],
      onPick          : Option[String] => Unit
    ): Unit = {
      closeActivePopover(restoreFocus = false)

      val popoverEl = createPopoverContainer()
      var selectedOpt: Option[String] = currentColorOpt

      var noFillBtnOpt: Option[html.Button] = None
      val swatchBtns = mutable.ArrayBuffer.empty[(String, html.Button)]

      val nativeInput = dom.document.createInputElement
      nativeInput.`type`    = "color"
      nativeInput.className = "fr-wpaint-color-native"
      nativeInput.setAttribute("aria-label", session.labels.customColor)
      nativeInput.value = currentColorOpt.getOrElse(DefaultStrokeColor)

      val hexInput = dom.document.createInputElement
      hexInput.`type`      = "text"
      hexInput.className   = "fr-wpaint-color-hex"
      hexInput.maxLength   = 7
      hexInput.placeholder = "#000000"
      hexInput.setAttribute("aria-label", session.labels.customColor)
      hexInput.value = currentColorOpt.getOrElse("")

      def refreshPressedStates(): Unit = {
        noFillBtnOpt.foreach(_.setAttribute("aria-pressed", selectedOpt.isEmpty.toString))
        swatchBtns.foreach { case (hex, b) =>
          b.setAttribute("aria-pressed", selectedOpt.exists(_.equalsIgnoreCase(hex)).toString)
        }
        selectedOpt.foreach { hex =>
          nativeInput.value = hex
          if (! (dom.document.activeElement eq hexInput))
            hexInput.value = hex
        }
      }

      if (allowNoFill) {
        val noFillBtn = dom.document.createButtonElement
        noFillBtn.`type`    = "button"
        noFillBtn.className = "fr-wpaint-nofill-btn"
        val swatch = dom.document.createElementT("span")
        swatch.className = "fr-wpaint-nofill-swatch"
        swatch.setAttribute("aria-hidden", "true")
        val txt = dom.document.createElementT("span")
        txt.textContent = session.labels.noFill
        noFillBtn.appendChild(swatch)
        noFillBtn.appendChild(txt)
        noFillBtn.addEventListener(
          DomEventNames.Click,
          (_: dom.MouseEvent) => {
            selectedOpt = None
            hexInput.value = ""
            refreshPressedStates()
            onPick(None)
            closeActivePopover(restoreFocus = true)
          }
        )
        popoverEl.appendChild(noFillBtn)
        noFillBtnOpt = Some(noFillBtn)
      }

      val grid = dom.document.createDivElement
      grid.className = "fr-wpaint-swatch-grid"

      PresetColors.foreach { hex =>
        val b = dom.document.createButtonElement
        b.`type`                = "button"
        b.className             = "fr-wpaint-swatch-btn"
        b.style.backgroundColor = hex
        b.title                 = hex
        b.setAttribute("aria-label", hex)
        b.addEventListener(
          DomEventNames.Click,
          (_: dom.MouseEvent) => {
            selectedOpt = Some(hex)
            refreshPressedStates()
            onPick(Some(hex))
            closeActivePopover(restoreFocus = true)
          }
        )
        grid.appendChild(b)
        swatchBtns += ((hex, b))
      }
      popoverEl.appendChild(grid)

      val customRow = dom.document.createDivElement
      customRow.className = "fr-wpaint-custom-color-row"

      nativeInput.addEventListener(
        DomEventNames.Input,
        (_: dom.Event) => {
          val picked = nativeInput.value.toLowerCase
          selectedOpt    = Some(picked)
          hexInput.value = picked
          refreshPressedStates()
          onPick(Some(picked))
        }
      )

      hexInput.addEventListener(
        DomEventNames.Input,
        (_: dom.Event) => {
          val candidate = Color.normalizeHexValue(hexInput.value)
          if (Color.isValidHexColor(candidate)) {
            selectedOpt = Some(candidate)
            refreshPressedStates()
            onPick(Some(candidate))
          }
        }
      )

      hexInput.addEventListener(
        DomEventNames.KeyDown,
        (ev: dom.KeyboardEvent) =>
          if (ev.key == "Enter") {
            ev.preventDefault()
            val candidate = Color.normalizeHexValue(hexInput.value)
            if (Color.isValidHexColor(candidate)) {
              selectedOpt    = Some(candidate)
              hexInput.value = candidate
              onPick(Some(candidate))
              closeActivePopover(restoreFocus = true)
            }
          }
      )

      customRow.appendChild(nativeInput)
      customRow.appendChild(hexInput)
      popoverEl.appendChild(customRow)

      refreshPressedStates()
      showAndTrackPopover(triggerBtn, popoverEl)
    }

    private def toggleStrokeWidthPopover(session: EditorSession): Unit =
      if (openPopoverOpt.exists(_.triggerBtn eq session.strokeWidthBtn)) {
        closeActivePopover(restoreFocus = true)
      } else {
        closeActivePopover(restoreFocus = false)
        val popoverEl = createPopoverContainer()
        val listEl    = dom.document.createDivElement
        listEl.className = "fr-wpaint-width-list"

        StrokeWidths.foreach { w =>
          val btn = dom.document.createButtonElement
          btn.`type`    = "button"
          btn.className = "fr-wpaint-width-option"
          btn.setAttribute("aria-pressed", (w == strokeWidth).toString)
          btn.setAttribute("aria-label", s"${session.labels.strokeWidth}: ${w}px")

          val bar = dom.document.createElementT("span")
          bar.className    = "fr-wpaint-width-bar"
          bar.style.height = s"${math.min(12, math.max(2, w))}px"
          bar.setAttribute("aria-hidden", "true")

          val lbl = dom.document.createElementT("span")
          lbl.className   = "fr-wpaint-width-label"
          lbl.textContent = s"${w}px"

          btn.appendChild(bar)
          btn.appendChild(lbl)

          btn.addEventListener(
            DomEventNames.Click,
            (_: dom.MouseEvent) => {
              strokeWidth = w
              if (session.textActive) {
                session.textInput.style.fontSize = s"${visualTextFontSizePx(w)}px"
                autoSizeTextInput(session)
              }
              updateToolbarStates(session)
              closeActivePopover(restoreFocus = true)
            }
          )
          listEl.appendChild(btn)
        }

        popoverEl.appendChild(listEl)
        showAndTrackPopover(session.strokeWidthBtn, popoverEl)
      }

    private def showAndTrackPopover(triggerBtn: html.Button, popoverEl: html.Div): Unit = {
      containerElem.appendChild(popoverEl)
      val tracked = OpenPopover(triggerBtn, popoverEl)
      openPopoverOpt = Some(tracked)
      triggerBtn.setAttribute("aria-expanded", "true")

      if (hasNativePopover) {
        popoverEl.addEventListener(
          "toggle",
          (ev: dom.Event) => {
            val newState = ev.asInstanceOf[js.Dynamic].newState.asInstanceOf[js.UndefOr[String]].getOrElse("")
            if (newState == "closed" && openPopoverOpt.contains(tracked))
              closeActivePopover(restoreFocus = false)
          }
        )
        popoverEl.asInstanceOf[js.Dynamic].showPopover()
      } else {
        popoverEl.addEventListener(
          DomEventNames.KeyDown,
          (ev: dom.KeyboardEvent) =>
            if (ev.key == "Escape") {
              ev.preventDefault()
              closeActivePopover(restoreFocus = true)
            }
        )
      }

      positionPopover(tracked)
      popoverEl
        .querySelectorOpt("button[aria-pressed='true'], button, input")
        .foreach(_.focus())
    }

    private def closeActivePopover(restoreFocus: Boolean): Unit =
      openPopoverOpt.foreach { open =>
        openPopoverOpt = None
        open.triggerBtn.setAttribute("aria-expanded", "false")
        if (hasNativePopover) {
          try {
            if (open.popoverEl.matches(":popover-open"))
              open.popoverEl.asInstanceOf[js.Dynamic].hidePopover()
          } catch {
            case _: Throwable => ()
          }
        }
        if (open.popoverEl.parentNode != null)
          open.popoverEl.parentNode.removeChild(open.popoverEl)
        if (restoreFocus && dom.document.contains(open.triggerBtn))
          open.triggerBtn.focus()
      }
  }

  private object Private {

    val ViewportMarginPx = 8.0
    val TriggerGapPx     = 4.0

    lazy val hasNativePopover: Boolean = {
      val proto: js.Dynamic = js.Dynamic.global.HTMLElement.prototype
      if (js.isUndefined(proto))
        false
      else
        proto.asInstanceOf[js.Object].hasOwnProperty("popover")
    }

    lazy val hasNativeFocusGroup: Boolean = {
      val proto: js.Dynamic = js.Dynamic.global.HTMLElement.prototype
      if (js.isUndefined(proto))
        false
      else
        proto.asInstanceOf[js.Object].hasOwnProperty("focusGroup")
    }

    case class Labels(
      toolbar     : String,
      tools       : String,
      style       : String,
      history     : String,
      pen         : String,
      highlighter : String,
      arrow       : String,
      line        : String,
      rectangle   : String,
      ellipse     : String,
      text        : String,
      eraser      : String,
      strokeColor : String,
      fillColor   : String,
      noFill      : String,
      customColor : String,
      strokeWidth : String,
      undo        : String,
      redo        : String,
      clear       : String
    ) {
      def forTool(tool: Tool): String = tool match {
        case Tool.Pen         => pen
        case Tool.Highlighter => highlighter
        case Tool.Arrow       => arrow
        case Tool.Line        => line
        case Tool.Rectangle   => rectangle
        case Tool.Ellipse     => ellipse
        case Tool.Text        => text
        case Tool.Eraser      => eraser
      }
    }

    case class Snapshot(canvasOpt: Option[html.Canvas], hasContent: Boolean)

    case class ActiveStroke(
      pointerId       : Double,
      tool            : Tool,
      start           : Point,
      points          : mutable.ArrayBuffer[Point],
      scaledLineWidth : Double,
      strokeColor     : String,
      fillColorOpt    : Option[String]
    )

    case class OpenPopover(
      triggerBtn : html.Button,
      popoverEl  : html.Div
    )

    val ObservedAttributes: List[String] = List(
      "src",
      "data-has-image",
      "data-has-custom-annotation",
      "data-readonly",
      "data-start-stroke-color",
      "data-r-toolbar",
      "data-r-tools",
      "data-r-style",
      "data-r-history",
      "data-r-pen",
      "data-r-highlighter",
      "data-r-arrow",
      "data-r-line",
      "data-r-rectangle",
      "data-r-ellipse",
      "data-r-text",
      "data-r-eraser",
      "data-r-stroke-color",
      "data-r-fill-color",
      "data-r-no-fill",
      "data-r-custom-color",
      "data-r-stroke-width",
      "data-r-undo",
      "data-r-redo",
      "data-r-clear"
    )

    class EditorSession(
      val editorHost     : html.Element,
      var labels         : Labels,
      val toolbarEl      : html.Div,
      val toolButtons    : Map[Tool, html.Button],
      val strokeColorBtn : html.Button,
      val strokeSwatchEl : html.Element,
      val fillColorBtn   : html.Button,
      val fillSwatchEl   : html.Element,
      val strokeWidthBtn : html.Button,
      val widthDotEl     : html.Element,
      val undoBtn        : html.Button,
      val redoBtn        : html.Button,
      val clearBtn       : html.Button,
      val wrapperEl      : html.Div,
      val canvasBg       : html.Canvas,
      val canvasMain     : html.Canvas,
      val canvasTemp     : html.Canvas,
      val ctxBgOpt       : Option[CanvasRenderingContext2D],
      val ctxMainOpt     : Option[CanvasRenderingContext2D],
      val ctxTempOpt     : Option[CanvasRenderingContext2D],
      val textInput      : html.TextArea
    ) {
      val undoStack       : mutable.ArrayBuffer[Snapshot] = mutable.ArrayBuffer.empty
      var undoIndex       : Int                           = -1
      var activeStrokeOpt : Option[ActiveStroke]          = None
      var textActive      : Boolean                       = false
      var textCssLeft     : Double                        = 0.0
      var textCssTop      : Double                        = 0.0
    }

    def readLabels(rootElem: html.Element): Labels = {
      def r(attr: String, fallback: String): String =
        rootElem.attValueOpt(attr).flatMap(_.trimAllToOpt).getOrElse(fallback)

      Labels(
        toolbar     = r("data-r-toolbar", "Annotation tools"),
        tools       = r("data-r-tools", "Drawing tools"),
        style       = r("data-r-style", "Stroke and fill style"),
        history     = r("data-r-history", "History"),
        pen         = r("data-r-pen", "Pen"),
        highlighter = r("data-r-highlighter", "Highlighter"),
        arrow       = r("data-r-arrow", "Arrow"),
        line        = r("data-r-line", "Line"),
        rectangle   = r("data-r-rectangle", "Rectangle"),
        ellipse     = r("data-r-ellipse", "Ellipse"),
        text        = r("data-r-text", "Text"),
        eraser      = r("data-r-eraser", "Eraser"),
        strokeColor = r("data-r-stroke-color", "Stroke color"),
        fillColor   = r("data-r-fill-color", "Fill color"),
        noFill      = r("data-r-no-fill", "No fill"),
        customColor = r("data-r-custom-color", "Custom color"),
        strokeWidth = r("data-r-stroke-width", "Stroke width"),
        undo        = r("data-r-undo", "Undo"),
        redo        = r("data-r-redo", "Redo"),
        clear       = r("data-r-clear", "Clear annotations")
      )
    }

    def syncToolbarLabels(toolbarEl: html.Element, labels: Labels): Unit = {
      def setBtnLabel(selector: String, label: String): Unit =
        toolbarEl
          .querySelectorOpt(selector)
          .map(_.asInstanceOf[html.Button])
          .foreach { btn =>
            btn.title = label
            btn.setAttribute("aria-label", label)
          }

      toolbarEl.setAttribute("aria-label", labels.toolbar)
      toolbarEl.querySelectorOpt(".fr-wpaint-group-tools").foreach(_.setAttribute("aria-label", labels.tools))
      toolbarEl.querySelectorOpt(".fr-wpaint-group-style").foreach(_.setAttribute("aria-label", labels.style))
      toolbarEl.querySelectorOpt(".fr-wpaint-group-history").foreach(_.setAttribute("aria-label", labels.history))

      Tool.All.foreach { tool =>
        setBtnLabel(s"[data-tool='${tool.id}']", labels.forTool(tool))
      }

      setBtnLabel("[data-action='stroke-color']", labels.strokeColor)
      setBtnLabel("[data-action='fill-color']",   labels.fillColor)
      setBtnLabel("[data-action='stroke-width']", labels.strokeWidth)
      setBtnLabel("[data-action='undo']",         labels.undo)
      setBtnLabel("[data-action='redo']",         labels.redo)
      setBtnLabel("[data-action='clear']",        labels.clear)
    }

    def visualTextFontSizePx(strokeW: Int): Double = strokeW match {
      case w if w <= 2 => 12.0
      case w if w <= 4 => 15.0
      case w if w <= 8 => 20.0
      case _           => 28.0
    }

    def createCanvas(cls: String, width: Int, height: Int): html.Canvas = {
      val c = dom.document.createElement("canvas").asInstanceOf[html.Canvas]
      c.className = cls
      c.width     = width
      c.height    = height
      c
    }

    def getContext2dOpt(canvas: html.Canvas): Option[CanvasRenderingContext2D] =
      try {
        Option(canvas.getContext("2d")).map(_.asInstanceOf[CanvasRenderingContext2D])
      } catch {
        case _: Throwable => None
      }

    def clearCanvas(ctx: CanvasRenderingContext2D, canvas: html.Canvas): Unit =
      ctx.clearRect(0, 0, canvas.width, canvas.height)

    def createDetachedImage(src: String): html.Image = {
      val img = dom.document.createElement("img").asInstanceOf[html.Image]
      img.src = src
      img
    }

    def whenImageReady(imgEl: html.Image, fallbackSrc: String)(onReady: html.Image => Unit): Unit =
      if (imgEl.complete && imgEl.naturalWidth > 0) {
        onReady(imgEl)
      } else {
        imgEl.addEventListener(
          `type`   = "load",
          listener = (_: dom.Event) =>
            if (imgEl.naturalWidth > 0) {
              onReady(imgEl)
            } else {
              val fresh = createDetachedImage(fallbackSrc)
              fresh.onload = (_: dom.Event) => if (fresh.naturalWidth > 0) onReady(fresh)
            },
          options  = new EventListenerOptions { once = true }
        )
      }

    def createToolbarButton(label: String, svgMarkup: String): html.Button = {
      val btn = dom.document.createButtonElement
      btn.`type`    = "button"
      btn.className = "fr-wpaint-btn"
      btn.title     = label
      btn.setAttribute("aria-label", label)
      btn.innerHTML = svgMarkup
      btn
    }

    def createPopoverTriggerButton(label: String): html.Button = {
      val btn = dom.document.createButtonElement
      btn.`type`    = "button"
      btn.className = "fr-wpaint-btn fr-wpaint-popover-trigger"
      btn.title     = label
      btn.setAttribute("aria-label", label)
      btn.setAttribute("aria-expanded", "false")
      btn.innerHTML = Icons.CaretDown
      btn
    }

    def createSeparator(): html.Element = {
      val sep = dom.document.createElementT("span")
      sep.className = "fr-wpaint-separator"
      sep.setAttribute("role", "separator")
      sep.setAttribute("aria-orientation", "vertical")
      sep
    }

    def syncWrappedSeparators(toolbarEl: html.Element): Unit =
      toolbarEl.querySelectorAllT(".fr-wpaint-separator").foreach { sep =>
        val prevSameRow = sep.previousElementOpt.exists(el => math.abs(el.offsetTop - sep.offsetTop) <= 12)
        val nextSameRow = sep.nextElementOpt.exists(el => math.abs(el.offsetTop - sep.offsetTop) <= 12)
        sep.style.opacity = if (prevSameRow && nextSameRow) "" else "0"
      }

    def createPopoverContainer(): html.Div = {
      val div = dom.document.createDivElement
      div.className = "fr-wpaint-popover"
      if (hasNativePopover)
        div.setAttribute("popover", "auto")
      div
    }

    def positionPopover(open: OpenPopover): Unit = {
      val triggerRect = open.triggerBtn.getBoundingClientRect()
      val popRect     = open.popoverEl.getBoundingClientRect()
      val vw          = dom.window.innerWidth
      val vh          = dom.window.innerHeight

      val fitsBelow = triggerRect.bottom + TriggerGapPx + popRect.height + ViewportMarginPx <= vh
      val top =
        if (fitsBelow || triggerRect.top - TriggerGapPx - popRect.height < ViewportMarginPx)
          math.min(vh - popRect.height - ViewportMarginPx, triggerRect.bottom + TriggerGapPx)
        else
          math.max(ViewportMarginPx, triggerRect.top - TriggerGapPx - popRect.height)

      val left =
        math.max(
          ViewportMarginPx,
          math.min(triggerRect.left, vw - popRect.width - ViewportMarginPx)
        )

      open.popoverEl.style.top  = s"${math.max(ViewportMarginPx, top)}px"
      open.popoverEl.style.left = s"${left}px"
    }

    def setAriaDisabled(btn: html.Button, disabled: Boolean): Unit =
      if (disabled)
        btn.setAttribute("aria-disabled", "true")
      else
        btn.removeAttribute("aria-disabled")

    def isAriaDisabled(btn: html.Button): Boolean =
      btn.attValueOpt("aria-disabled").contains("true")

    def trySetPointerCapture(el: html.Element, pointerId: Double): Unit =
      try {
        el.asInstanceOf[js.Dynamic].setPointerCapture(pointerId)
      } catch {
        case _: Throwable => ()
      }

    def tryReleasePointerCapture(el: html.Element, pointerId: Double): Unit =
      try {
        if (el.asInstanceOf[js.Dynamic].hasPointerCapture(pointerId).asInstanceOf[Boolean])
          el.asInstanceOf[js.Dynamic].releasePointerCapture(pointerId)
      } catch {
        case _: Throwable => ()
      }

    def constrainPoint(start: Point, current: Point, tool: Tool): Point = {
      val dx = current.x - start.x
      val dy = current.y - start.y
      tool match {
        case Tool.Rectangle | Tool.Ellipse =>
          val size = math.max(math.abs(dx), math.abs(dy))
          Point(
            x = start.x + math.signum(if (dx == 0) 1.0 else dx) * size,
            y = start.y + math.signum(if (dy == 0) 1.0 else dy) * size
          )
        case Tool.Line | Tool.Arrow =>
          val len     = math.hypot(dx, dy)
          val snapped = math.round(math.atan2(dy, dx) / (math.Pi / 4.0)) * (math.Pi / 4.0)
          Point(
            x = start.x + len * math.cos(snapped),
            y = start.y + len * math.sin(snapped)
          )
        case _ =>
          current
      }
    }

    def drawDot(
      ctx   : CanvasRenderingContext2D,
      pt    : Point,
      width : Double,
      color : String,
      erase : Boolean
    ): Unit = {
      ctx.save()
      if (erase)
        ctx.globalCompositeOperation = "destination-out"
      ctx.fillStyle = if (erase) "#000000" else color
      ctx.beginPath()
      ctx.arc(pt.x, pt.y, math.max(0.5, width / 2.0), 0, math.Pi * 2.0)
      ctx.fill()
      ctx.restore()
    }

    def drawSegment(
      ctx   : CanvasRenderingContext2D,
      from  : Point,
      to    : Point,
      width : Double,
      color : String,
      erase : Boolean
    ): Unit = {
      ctx.save()
      if (erase)
        ctx.globalCompositeOperation = "destination-out"
      ctx.strokeStyle = if (erase) "#000000" else color
      ctx.lineWidth   = width
      ctx.lineCap     = "round"
      ctx.lineJoin    = "round"
      ctx.beginPath()
      ctx.moveTo(from.x, from.y)
      ctx.lineTo(to.x, to.y)
      ctx.stroke()
      ctx.restore()
    }

    def drawPolyline(
      ctx    : CanvasRenderingContext2D,
      points : collection.Seq[Point],
      width  : Double,
      color  : String
    ): Unit =
      points.headOption.foreach { first =>
        ctx.save()
        ctx.strokeStyle = color
        ctx.fillStyle   = color
        ctx.lineWidth   = width
        ctx.lineCap     = "round"
        ctx.lineJoin    = "round"
        if (points.length == 1) {
          ctx.beginPath()
          ctx.arc(first.x, first.y, math.max(0.5, width / 2.0), 0, math.Pi * 2.0)
          ctx.fill()
        } else {
          ctx.beginPath()
          ctx.moveTo(first.x, first.y)
          points.drop(1).foreach(p => ctx.lineTo(p.x, p.y))
          ctx.stroke()
        }
        ctx.restore()
      }

    def drawShape(
      ctx          : CanvasRenderingContext2D,
      tool         : Tool,
      start        : Point,
      end          : Point,
      lineWidth    : Double,
      strokeColor  : String,
      fillColorOpt : Option[String]
    ): Unit = {
      ctx.save()
      ctx.strokeStyle = strokeColor
      ctx.lineWidth   = lineWidth
      ctx.lineCap     = "round"
      ctx.lineJoin    = "round"

      tool match {
        case Tool.Line =>
          ctx.beginPath()
          ctx.moveTo(start.x, start.y)
          ctx.lineTo(end.x, end.y)
          ctx.stroke()

        case Tool.Arrow =>
          val geom = computeArrowGeometry(start, end, lineWidth)
          if (math.hypot(geom.shaftEnd.x - start.x, geom.shaftEnd.y - start.y) >= 0.5) {
            ctx.beginPath()
            ctx.moveTo(start.x, start.y)
            ctx.lineTo(geom.shaftEnd.x, geom.shaftEnd.y)
            ctx.stroke()
          }
          ctx.fillStyle = strokeColor
          ctx.lineWidth = math.max(1.5, lineWidth * 0.3)
          ctx.beginPath()
          ctx.moveTo(geom.tip.x, geom.tip.y)
          ctx.lineTo(geom.leftWing.x, geom.leftWing.y)
          ctx.lineTo(geom.rightWing.x, geom.rightWing.y)
          ctx.closePath()
          ctx.fill()
          ctx.stroke()

        case Tool.Rectangle =>
          val x = math.min(start.x, end.x)
          val y = math.min(start.y, end.y)
          val w = math.abs(end.x - start.x)
          val h = math.abs(end.y - start.y)
          ctx.beginPath()
          ctx.rect(x, y, w, h)
          fillColorOpt.foreach { fill =>
            ctx.fillStyle = fill
            ctx.fill()
          }
          ctx.stroke()

        case Tool.Ellipse =>
          val cx = (start.x + end.x) / 2.0
          val cy = (start.y + end.y) / 2.0
          val rx = math.abs(end.x - start.x) / 2.0
          val ry = math.abs(end.y - start.y) / 2.0
          ctx.beginPath()
          ctx.asInstanceOf[js.Dynamic].ellipse(cx, cy, rx, ry, 0, 0, math.Pi * 2.0)
          fillColorOpt.foreach { fill =>
            ctx.fillStyle = fill
            ctx.fill()
          }
          ctx.stroke()

        case _ => ()
      }

      ctx.restore()
    }

    def svgForTool(tool: Tool): String = tool match {
      case Tool.Pen         => Icons.Pen
      case Tool.Highlighter => Icons.Highlighter
      case Tool.Arrow       => Icons.Arrow
      case Tool.Line        => Icons.Line
      case Tool.Rectangle   => Icons.Rectangle
      case Tool.Ellipse     => Icons.Ellipse
      case Tool.Text        => Icons.Text
      case Tool.Eraser      => Icons.Eraser
    }

    object Icons {
      private def wrap(body: String, cls: String = ""): String =
        s"""<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"${if (cls.nonEmpty) s""" class="$cls"""" else ""}>$body</svg>"""

      val Pen: String = wrap(
        """<path d="M17 3a2.85 2.83 0 1 1 4 4L7.5 20.5 2 22l1.5-5.5Z"/><path d="m15 5 4 4"/>"""
      )
      val Highlighter: String = wrap(
        """<path d="m9 11-6 6v3h9l3-3"/><path d="m22 12-4.6 4.6a2 2 0 0 1-2.8 0l-5.2-5.2a2 2 0 0 1 0-2.8L14 4"/>"""
      )
      val Arrow: String = wrap(
        """<path d="M5 19 19 5"/><path d="M10 5h9v9"/>"""
      )
      val Line: String = wrap(
        """<path d="M5 19 19 5"/>"""
      )
      val Rectangle: String = wrap(
        """<rect x="3" y="5" width="18" height="14" rx="2"/>"""
      )
      val Ellipse: String = wrap(
        """<ellipse cx="12" cy="12" rx="9" ry="7"/>"""
      )
      val Text: String = wrap(
        """<path d="M4 7V4h16v3"/><path d="M9 20h6"/><path d="M12 4v16"/>"""
      )
      val Eraser: String = wrap(
        """<path d="m7 21-4.3-4.3c-1-1-1-2.5 0-3.4l9.6-9.6c1-1 2.5-1 3.4 0l5.6 5.6c1 1 1 2.5 0 3.4L13 21"/><path d="M22 21H7"/><path d="m5 11 9 9"/>"""
      )
      val Undo: String = wrap(
        """<path d="M3 7v6h6"/><path d="M21 17a9 9 0 0 0-9-9 9 9 0 0 0-6 2.3L3 13"/>"""
      )
      val Redo: String = wrap(
        """<path d="M21 7v6h-6"/><path d="M3 17a9 9 0 0 1 9-9 9 9 0 0 1 6 2.3L21 13"/>"""
      )
      val Clear: String = wrap(
        """<path d="M3 6h18"/><path d="M19 6v14c0 1-1 2-2 2H7c-1 0-2-1-2-2V6"/><path d="M8 6V4c0-1 1-2 2-2h4c1 0 2 1 2 2v2"/>"""
      )
      val CaretDown: String = wrap(
        """<path d="m6 9 6 6 6-6"/>""",
        cls = "fr-wpaint-caret"
      )
    }
  }
}
