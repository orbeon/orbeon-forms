package org.orbeon.xforms

import org.orbeon.web.DomSupport.DomElemOps
import org.orbeon.xforms.facade.{Bootstrap, BootstrapTip}
import org.scalajs.dom
import org.scalajs.dom.html

import scala.scalajs.js


sealed trait TooltipPlacement

object TooltipPlacement {
  case object TopCentered extends TooltipPlacement
  case object BottomStart extends TooltipPlacement
}

object XFormsUiEvents {

  import Private.*

  // Public API
  @deprecated("Use `orbeon:form-loaded` custom DOM event instead", "Orbeon Forms 2026.1")
  val orbeonLoadedEvent: LegacyCustomEvent =
    new LegacyCustomEvent(
      typeName     = "orbeonLoaded",
      defaultScope = dom.window,
      signature    = LegacyCustomEvent.List,
      fireOnce     = true
    )

  // Public API
  @deprecated("Use `orbeon:error` custom DOM event instead", "Orbeon Forms 2026.1")
  val errorEvent: LegacyCustomEvent =
    new LegacyCustomEvent(
      typeName     = "errorEvent",
      defaultScope = dom.window,
      signature    = LegacyCustomEvent.List,
      fireOnce     = false
    )

  // 2026-05-13: API only used by `TinyMCE`
  val componentChangedLayoutCB = new CallbackList[Unit]()

  class ValueChangeInternalEvent(
    val control        : html.Element,
    val newControlValue: String
  ) extends js.Object

  // 2026-05-13: API only used by `Select1SearchCompanion`
  val afterValueChangeCB = new CallbackList[ValueChangeInternalEvent]()

  // Walk up the DOM from `element` to find the first ancestor (or self) that is an XForms control,
  // an XBL component, or an XForms dialog. Returns null if none is found.
  def findParentXFormsControl(element: dom.EventTarget): Option[html.Element] =
    element match {
      case elem: html.Element =>
        elem.ancestorOrSelfElem(".xforms-control, .xbl-component, .xforms-dialog", includeSelf = true).nextOption()
      case _ =>
        None
    }

  def isRtlElement(elem: dom.Element): Boolean =
    elem
      .closestOpt("[dir]")
      .flatMap(_.attValueOpt("dir"))
      .orElse(Option(dom.document.documentElement).flatMap(_.attValueOpt("dir")))
      .exists(_.equalsIgnoreCase("rtl"))

  def showToolTip(
    tooltipForControl: js.Dictionary[BootstrapTip],
    control          : html.Element,
    target           : html.Element,
    message          : String,
    placement        : TooltipPlacement = TooltipPlacement.TopCentered
  ): Unit =
    if (message == "") {
      tooltipForControl.get(control.id).filter(_ != null).foreach(_.destroy())
      tooltipForControl(control.id) = null
    } else {
      val currentTooltip = tooltipForControl.getOrElse(control.id, null)
      if (currentTooltip != null) {
        if (currentTooltip.target ne target) {
          currentTooltip.destroy()
          tooltipForControl(control.id) = null
        } else {
          currentTooltip.updateTitle(message)
          currentTooltip.enable()
          currentTooltip.show()
        }
      }

      if (tooltipForControl.getOrElse(control.id, null) == null) {
        val tip = Bootstrap.newTooltip(target, buildTooltipConfig(target, message, placement))
        tooltipForControl(control.id) = tip
        tip.show()
      }
    }

  private object Private {

    def buildTooltipConfig(
      target   : html.Element,
      message  : String,
      placement: TooltipPlacement
    ): js.Object =
      placement match {
        case TooltipPlacement.TopCentered =>
          js.Dynamic.literal(
            title              = message,
            html               = true,
            animation          = false,
            trigger            = "manual",
            placement          = "top",
            fallbackPlacements = js.Array("bottom", "right", "left")
          )
        case TooltipPlacement.BottomStart =>
          // Bootstrap 5's `AttachmentMap` only maps bare cardinal placements on `config.placement`, while its
          // `.bs-tooltip-auto[data-popper-placement^=...]` CSS supports `-start`/`-end` variations set via `popperConfig`.
          val popperConfigFn: js.Function1[js.Dynamic, js.Dynamic] = (defaultBsConfig: js.Dynamic) => {
            val rtl          = isRtlElement(target)
            val startVariant = if (rtl) "end" else "start"
            defaultBsConfig.placement = s"bottom-$startVariant"
            val modifiers = defaultBsConfig.modifiers.asInstanceOf[js.UndefOr[js.Array[js.Dynamic]]]
            modifiers.foreach { mods =>
              mods.find(_.name.asInstanceOf[String] == "flip").foreach { flipMod =>
                flipMod.options.fallbackPlacements = js.Array(s"top-$startVariant", "bottom", "top")
              }
            }
            defaultBsConfig
          }
          js.Dynamic.literal(
            title              = message,
            html               = true,
            animation          = false,
            trigger            = "manual",
            placement          = "bottom",
            fallbackPlacements = js.Array(if (isRtlElement(target)) "top-end" else "top-start", "bottom", "top"),
            popperConfig       = popperConfigFn
          )
      }
  }
}
