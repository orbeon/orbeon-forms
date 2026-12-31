package org.orbeon.xforms

import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.facade.{Bootstrap, BootstrapTip}
import org.scalajs.dom
import org.scalajs.dom.{MouseEvent, html}

import scala.scalajs.js


object ItemHint {

  import Private.*

  final case class ItemHintTarget(
    triggerEl   : html.Element,
    hintRegionEl: html.Element,
    hintHtml    : String
  )

  dom.document.addEventListener("mouseover", (event: dom.Event) => mouseover(event.asInstanceOf[MouseEvent]))
  dom.document.addEventListener("mouseout",  (event: dom.Event) => mouseout(event.asInstanceOf[MouseEvent]))

  // Returns the item-hint target if `elem` is within a selection item choice whose `.xforms-hint` is non-empty and
  // hidden (not already rendered inline, e.g. as a card subtitle).
  def findItemHintTarget(elem: dom.Element): Option[ItemHintTarget] =
    for {
      hintRegionEl <- findHintRegionForChoice(elem)
      hintEl       <- hintRegionEl.nextElementSiblings(".xforms-hint").nextOption()
      if isTooltipItemHint(hintEl)
      hintHtml     <- Option((hintEl.innerHTML: js.UndefOr[String]).orNull).filter(_.nonEmpty)
    } yield {
      val triggerEl =
        hintRegionEl
          .closestOpt(".xforms-items label.radio, .xforms-items label.checkbox, .xforms-items span.radio, .xforms-items span.checkbox")
          .getOrElse(hintRegionEl)
      ItemHintTarget(
        triggerEl    = triggerEl,
        hintRegionEl = hintRegionEl,
        hintHtml     = hintHtml
      )
    }

  def mouseover(event: MouseEvent): Unit =
    event.targetOpt match {
      case Some(target) =>
        findItemHintTarget(target) match {
          case Some(ItemHintTarget(triggerEl, hintRegionEl, hintHtml)) =>
            activeItemHintOpt.foreach { case (_, prevTip) =>
              if (prevTip.target ne hintRegionEl)
                prevTip.hide()
            }

            val tip =
              Bootstrap.getTooltip(hintRegionEl) match {
                case Some(existing) =>
                  existing.updateTitle(hintHtml)
                  existing
                case None =>
                  Bootstrap.newTooltip(hintRegionEl, buildItemTooltipConfig(hintRegionEl, hintHtml))
              }

            tip.enable()
            tip.show()
            activeItemHintOpt = Some(triggerEl -> tip)

          case None =>
            findHintRegionForChoice(target).flatMap(Bootstrap.getTooltip).foreach(_.destroy())
            activeItemHintOpt.foreach { case (triggerEl, tip) =>
              if (! triggerEl.contains(target)) {
                tip.hide()
                activeItemHintOpt = None
              }
            }
        }
      case None =>
    }

  def mouseout(event: MouseEvent): Unit =
    activeItemHintOpt.foreach { case (triggerEl, tip) =>
      val relatedNodeOpt = Option(event.relatedTarget).collect { case node: dom.Node => node }
      if (! relatedNodeOpt.exists(triggerEl.contains)) {
        tip.hide()
        activeItemHintOpt = None
      }
    }

  def hideActiveIn(container: dom.Element): Unit =
    activeItemHintOpt.foreach { case (_, tip) =>
      if ((container eq tip.target) || container.contains(tip.target)) {
        tip.hide()
        activeItemHintOpt = None
      }
    }

  private object Private {

    var activeItemHintOpt: Option[(html.Element, BootstrapTip)] = None

    def findHintRegionForChoice(elem: dom.Element): Option[html.Element] =
      elem
        .closestOpt(".xforms-items .xforms-hint-region")
        .map(_.asInstanceOf[html.Element])
        .orElse(
          elem
            .closestOpt(".xforms-items label.radio, .xforms-items label.checkbox, .xforms-items span.radio, .xforms-items span.checkbox")
            .flatMap(_.querySelectorOpt(".xforms-hint-region"))
            .map(_.asInstanceOf[html.Element])
        )

    def isTooltipItemHint(hintEl: html.Element): Boolean =
      if (dom.document.body != null && dom.document.body.isVisible)
        ! hintEl.isVisible
      else
        dom.window.getComputedStyle(hintEl).display != "block"

    def isHorizontalItems(hintRegionEl: html.Element): Boolean =
      hintRegionEl
        .closestOpt(".xforms-select1-appearance-xxforms-horizontal, .xforms-select-appearance-xxforms-horizontal")
        .isDefined ||
        hintRegionEl.closestOpt(".xforms-items").exists { itemsEl =>
          val cs = dom.window.getComputedStyle(itemsEl)
          (Option(cs.display).exists(_.contains("flex")) && Option(cs.getPropertyValue("flex-direction")).exists(_.startsWith("row"))) || {
            val itemEls = itemsEl.childrenT(".xforms-selected, .xforms-deselected").filter(_.isVisible).take(2)
            itemEls.size == 2 && {
              val r0 = itemEls.head.getBoundingClientRect()
              val r1 = itemEls(1).getBoundingClientRect()
              r0.height > 0 && r1.height > 0 && Math.min(r0.bottom, r1.bottom) > Math.max(r0.top, r1.top)
            }
          }
        }

    def buildItemTooltipConfig(hintRegionEl: html.Element, hintHtml: String): js.Object = {
      val placementFn: js.Function0[String] = () =>
        if (isHorizontalItems(hintRegionEl)) "top" else "right"

      val popperConfigFn: js.Function1[js.Dynamic, js.Dynamic] = (defaultBsConfig: js.Dynamic) => {
        val horizontal = isHorizontalItems(hintRegionEl)
        val fallbacks  =
          if (horizontal)
            js.Array("bottom", "right", "left")
          else
            js.Array("top", "bottom", if (XFormsUiEvents.isRtlElement(hintRegionEl)) "right" else "left")

        val modifiers = defaultBsConfig.modifiers.asInstanceOf[js.UndefOr[js.Array[js.Dynamic]]]
        modifiers.foreach { mods =>
          mods.find(_.name.asInstanceOf[String] == "flip").foreach { flipMod =>
            flipMod.options.fallbackPlacements = fallbacks
          }
        }
        defaultBsConfig
      }

      val initialFallbacks =
        if (isHorizontalItems(hintRegionEl))
          js.Array("bottom", "right", "left")
        else
          js.Array("top", "bottom", if (XFormsUiEvents.isRtlElement(hintRegionEl)) "right" else "left")

      js.Dynamic.literal(
        title              = hintHtml,
        html               = true,
        animation          = false,
        trigger            = "manual",
        placement          = placementFn,
        fallbackPlacements = initialFallbacks,
        popperConfig       = popperConfigFn
      )
    }
  }
}
