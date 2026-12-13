package org.orbeon.xbl

import org.orbeon.web.DomEventNames
import org.orbeon.web.DomSupport.DomElemOps
import org.orbeon.xforms.EventListenerSupport
import org.scalajs.dom
import org.scalajs.dom.{ResizeObserver, html}

import scala.scalajs.js
import scala.scalajs.js.Dynamic.global as g


object HighlightBackdrop {

  val RelevantStyles: List[String] = List(
    "font-family",
    "font-size",
    "font-weight",
    "font-style",
    "font-variant",
    "letter-spacing",
    "word-spacing",
    "line-height",
    "text-align",
    "text-indent",
    "text-transform",
    "tab-size",
    "padding-top",
    "padding-right",
    "padding-bottom",
    "padding-left",
    "box-sizing",
    "white-space",
    "word-break",
    "overflow-wrap"
  )

  def apply(
    containerElem: html.Element,
    classPrefix  : String,
    onInput      : () => Unit = () => ()
  ): HighlightBackdrop = {

    val wrapperElemOpt = containerElem.querySelectorOpt(s".$classPrefix-wrapper")
    val fieldElemOpt =
      containerElem.queryNestedElems[html.Input]("input").headOption
        .orElse(containerElem.queryNestedElems[html.TextArea]("textarea").headOption)
        .orElse(Option(containerElem.querySelector("input, textarea")).map(_.asInstanceOf[html.Element]))
    val backdropElemOpt   = containerElem.querySelectorOpt(s".$classPrefix-backdrop")
    val highlightsElemOpt = containerElem.querySelectorOpt(s".$classPrefix-highlights")

    apply(
      containerElem     = containerElem,
      wrapperElemOpt    = wrapperElemOpt,
      fieldElemOpt      = fieldElemOpt,
      backdropElemOpt   = backdropElemOpt,
      highlightsElemOpt = highlightsElemOpt,
      onInput           = onInput
    )
  }

  def apply(
    containerElem    : html.Element,
    wrapperElemOpt   : Option[html.Element],
    fieldElemOpt     : Option[html.Element],
    backdropElemOpt  : Option[html.Element],
    highlightsElemOpt: Option[html.Element],
    onInput          : () => Unit
  ): HighlightBackdrop = {
    val backdrop = new HighlightBackdrop(
      containerElem     = containerElem,
      wrapperElemOpt    = wrapperElemOpt,
      fieldElemOpt      = fieldElemOpt,
      backdropElemOpt   = backdropElemOpt,
      highlightsElemOpt = highlightsElemOpt,
      onInput           = onInput
    )
    backdrop.init()
    backdrop
  }
}

class HighlightBackdrop(
  val containerElem    : html.Element,
  val wrapperElemOpt   : Option[html.Element],
  val fieldElemOpt     : Option[html.Element],
  val backdropElemOpt  : Option[html.Element],
  val highlightsElemOpt: Option[html.Element],
  onInput              : () => Unit
) extends EventListenerSupport {

  private var resizeObserverOpt: Option[ResizeObserver] = None

  def init(): Unit = {
    fieldElemOpt.foreach { fieldElem =>

      // Sync scroll between field and backdrop
      addListener(fieldElem, DomEventNames.Scroll, (_: dom.Event) => syncScroll())

      // Listen for key/input/focus events to update highlights dynamically
      addListeners(
        fieldElem,
        List(DomEventNames.Input, DomEventNames.KeyUp, DomEventNames.KeyDown, DomEventNames.Change, DomEventNames.FocusIn),
        (_: dom.Event) => onInput()
      )

      // Mouseup on field in case user finishes resizing with native handle
      addListener(fieldElem, "mouseup", (_: dom.Event) => {
        updateSizeAndStyles()
        syncScroll()
      })

      // ResizeObserver to detect when the user resizes the field (e.g. textarea resize handle)
      if (js.typeOf(g.ResizeObserver) != "undefined") {
        val observer = new ResizeObserver((_, _) => {
          updateSizeAndStyles()
          syncScroll()
        })
        observer.observe(fieldElem)
        resizeObserverOpt = Some(observer)
      }
    }

    // Also listen on window resize
    addListener(dom.window, "resize", (_: dom.Event) => {
      updateSizeAndStyles()
      syncScroll()
    })
  }

  def getFieldValue: String =
    fieldElemOpt match {
      case Some(input: html.Input)       => input.value
      case Some(textarea: html.TextArea) => textarea.value
      case Some(elem)                    => elem.textContent
      case None                          => ""
    }

  def updateHighlights(highlightFn: String => String, valueOpt: Option[String] = None): Unit = {
    updateSizeAndStyles()
    syncScroll()
    highlightsElemOpt.foreach { highlightsElem =>
      val isInput         = fieldElemOpt.exists(_.isInstanceOf[html.Input])
      val fieldValue      = valueOpt.getOrElse(getFieldValue)
      val value           = if (isInput) fieldValue.filterNot(c => c == '\n' || c == '\r') else fieldValue // as the browser does
      val highlightedHtml = highlightFn(value)
      val finalHtml       = if (value.endsWith("\n")) highlightedHtml + " " else highlightedHtml
      highlightsElem.innerHTML = finalHtml
    }
  }

  def clearHighlights(): Unit =
    highlightsElemOpt.foreach(_.innerHTML = "")

  def updateSizeAndStyles(): Unit =
    for {
      fieldElem      <- fieldElemOpt
      backdropElem   <- backdropElemOpt
      highlightsElem <- highlightsElemOpt
    } locally {
      val computed = dom.window.getComputedStyle(fieldElem)
      val isInput  = fieldElem.isInstanceOf[html.Input]

      def pxValue(prop: String): Double =
        Option(computed.getPropertyValue(prop))
          .map(v => js.Dynamic.global.parseFloat(v).asInstanceOf[Double])
          .filter(! _.isNaN)
          .getOrElse(0.0)

      val width  = fieldElem.clientWidth
      val height = fieldElem.clientHeight

      if (width > 0 && height > 0) {
        val wrapperElem = wrapperElemOpt.getOrElse(containerElem)
        val wrapperRect = wrapperElem.getBoundingClientRect()
        val fieldRect   = fieldElem.getBoundingClientRect()

        // For `<input>`, position the backdrop at the horizontal content box (inside `padding-left` and
        // `padding-right`) and set horizontal padding on `highlightsElem` to `0px`. Indeed, in Blink,
        // `input.clientLeft` already includes `padding-left` and `input.clientWidth` excludes horizontal
        // padding, so copying `padding-left`/`padding-right` to `highlightsElem` would apply horizontal
        // padding twice; and in all browsers, single-line `<input>` clips horizontal scrolling at the
        // content box edges.
        val (fieldLeftOffset, effectiveWidth) =
          if (isInput) {
            val borderLeft   = pxValue("border-left-width")
            val borderRight  = pxValue("border-right-width")
            val paddingLeft  = pxValue("padding-left")
            val paddingRight = pxValue("padding-right")
            (
              borderLeft + paddingLeft,
              math.max(0.0, fieldRect.width - borderLeft - borderRight - paddingLeft - paddingRight)
            )
          } else {
            (
              fieldElem.clientLeft.toDouble,
              width.toDouble
            )
          }

        val left = fieldRect.left - wrapperRect.left - wrapperElem.clientLeft + fieldLeftOffset
        val top  = fieldRect.top  - wrapperRect.top  - wrapperElem.clientTop  + fieldElem.clientTop

        backdropElem.style.left   = s"${left}px"
        backdropElem.style.top    = s"${top}px"
        backdropElem.style.width  = s"${effectiveWidth}px"
        backdropElem.style.height = s"${height}px"
      }

      for (prop <- HighlightBackdrop.RelevantStyles) {
        val value =
          if (isInput && (prop == "padding-left" || prop == "padding-right"))
            "0px"
          else
            computed.getPropertyValue(prop)
        if (value != null && value.nonEmpty)
          highlightsElem.style.setProperty(prop, value)
      }
    }

  def syncScroll(): Unit =
    for {
      fieldElem    <- fieldElemOpt
      backdropElem <- backdropElemOpt
    } locally {
      backdropElem.scrollTop  = fieldElem.scrollTop
      backdropElem.scrollLeft = fieldElem.scrollLeft
    }

  def destroy(): Unit = {
    clearAllListeners()
    resizeObserverOpt.foreach(_.disconnect())
    resizeObserverOpt = None
  }
}
