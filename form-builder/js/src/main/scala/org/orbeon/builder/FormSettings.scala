package org.orbeon.builder

import org.orbeon.datatypes.Direction
import org.orbeon.web.DomSupport.{DomElemOps, moveIntoViewIfNeeded}
import org.orbeon.xforms.{EventListenerSupport, XFormsXbl}
import org.orbeon.xforms.facade.XBLCompanion
import org.scalajs.dom
import org.scalajs.dom.{Event, KeyboardEvent, MouseEvent, MutationObserver, MutationObserverInit, html}

import scala.scalajs.js


object FormSettings {

  XFormsXbl.declareCompanion("fb|dialog-form-settings", js.constructorOf[ControlSettingsCompanion])

  private class ControlSettingsCompanion(containerElem: html.Element) extends XBLCompanion {

    private object EventSupport extends EventListenerSupport
    private var cardsObserverOpt: Option[MutationObserver] = None
    private var descriptionObserverOpt: Option[MutationObserver] = None

    private val RepeatSelectedClasses = (1 to 4).map(i => s"xforms-repeat-selected-item-$i")

    private def isSelectedCard(card: html.Element): Boolean =
      card.hasAnyClass(RepeatSelectedClasses*)

    private val KeyMapping = Map(
      "ArrowLeft"  -> Direction.Left,
      "ArrowRight" -> Direction.Right,
      "ArrowUp"    -> Direction.Up,
      "ArrowDown"  -> Direction.Down
    )

    def dialogOpening(): Unit = {

      val isNew = containerElem.querySelectorOpt(".fb-settings-mode-new").nonEmpty

      def isTemplateCardsActive: Boolean =
        containerElem.querySelectorAllT(".tab-pane.active .fb-template-cards").nonEmpty

      def cardsPerRow(cards: collection.Seq[html.Element]): Int =
        if (cards.size <= 1)
          cards.size.max(1)
        else {
          val firstTop = cards.head.offsetTop
          val idx      = cards.indexWhere(_.offsetTop > firstTop)
          if (idx > 0) idx else cards.size
        }

      def visibleTemplateCards(): Vector[html.Element] =
        containerElem
          .querySelectorAllT(".tab-pane.active .fb-template-card")
          .filter(_.closestOpt(".xforms-disabled, .xforms-hidden").isEmpty)
          .toVector

      def findCardsForDirections(direction: Direction): Option[html.Element] = {
        val cards = visibleTemplateCards()

        val cols = cardsPerRow(cards)

        Some(cards.indexWhere(isSelectedCard))
          .filter(_ >= 0)
          .flatMap { index =>

            val lifted = cards.lift

            direction match {
              case Direction.Left  => lifted(index - 1)
              case Direction.Right => lifted(index + 1)
              case Direction.Up    => lifted(index - cols)
              case Direction.Down  => lifted(index + cols)
            }
          }
      }

      def activateStartEditing(): Unit =
        for {
          button <- containerElem.querySelectorOpt("""[id $= "fb-continue-button"] button""")
          if ! button.hasAttribute("disabled")
        } {
          button.click()
        }

      def updateScrollIndicatorsFor(wrapperSelector: String, containerSelector: String): Unit =
        for {
          wrapper   <- containerElem.querySelectorOpt(wrapperSelector)
          container <- containerElem.querySelectorOpt(containerSelector)
        } {
          val canScrollTop    = container.scrollTop > 2
          val canScrollBottom = container.scrollTop + container.clientHeight < container.scrollHeight - 2
          wrapper.toggleClass("fb-scroll-top", canScrollTop)
          wrapper.toggleClass("fb-scroll-bottom", canScrollBottom)
        }

      def updateCardsScrollIndicators(): Unit =
        updateScrollIndicatorsFor(".fb-template-cards-scroll-wrapper", ".fb-template-cards-container")

      def updateDescriptionScrollIndicators(): Unit =
        updateScrollIndicatorsFor(".fb-form-description-scroll-wrapper", ".fb-form-description")

      def updateAllScrollIndicators(): Unit = {
        updateCardsScrollIndicators()
        updateDescriptionScrollIndicators()
      }

      if (isNew) {
        EventSupport.addListener[KeyboardEvent](containerElem, "keydown", e => {
          if (isTemplateCardsActive) {
            val targetTagOpt = e.target match {
              case elem: html.Element => Some(elem.tagName.toUpperCase)
              case _                  => None
            }
            val isInput  = targetTagOpt.exists(t => t == "INPUT" || t == "SELECT")
            val isAction = targetTagOpt.exists(t => t == "BUTTON" || t == "A")

            if (e.key == "Enter" && ! isInput && ! isAction) {
              e.preventDefault()
              activateStartEditing()
            } else {
              val directionOpt =
                KeyMapping.get(e.key).filter {
                  case _ if targetTagOpt.contains("SELECT")        => false
                  case Direction.Left | Direction.Right if isInput => false
                  case _                                           => true
                }

              for {
                direction              <- directionOpt
                card                   <- findCardsForDirections(direction)
                templateCardsContainer <- card.closestOpt(".fb-template-cards-container")
                templateCards          <- card.closestOpt(".fb-template-cards")
              } {
                e.preventDefault()
                moveIntoViewIfNeeded(
                  templateCardsContainer,
                  templateCards,
                  card,
                  margin = 10
                )
                card.click()
              }
            }
          }
        })

        EventSupport.addListener[MouseEvent](containerElem, "dblclick", e => {
          if (isTemplateCardsActive) {
            val cardOpt = e.target match {
              case elem: html.Element => elem.closestOpt(".fb-template-card")
              case _                  => None
            }
            for (card <- cardOpt) {
              if (! isSelectedCard(card))
                card.click()
              activateStartEditing()
            }
          }
        })

        for (container <- containerElem.querySelectorOpt(".fb-template-cards-container")) {
          EventSupport.addListener[Event](container, "scroll", _ => updateCardsScrollIndicators())
        }
        for (description <- containerElem.querySelectorOpt(".fb-form-description")) {
          EventSupport.addListener[Event](description, "scroll", _ => updateDescriptionScrollIndicators())
        }
        EventSupport.addListener[Event](dom.window, "resize", _ => updateAllScrollIndicators())

        for (cardsEl <- containerElem.querySelectorOpt(".fb-template-cards")) {
          val observer = new MutationObserver((_, _) => {
            dom.window.requestAnimationFrame(_ => updateCardsScrollIndicators())
          })
          val init = js.Dynamic.literal(childList = true).asInstanceOf[MutationObserverInit]
          observer.observe(cardsEl, init)
          cardsObserverOpt = Some(observer)
        }

        for (descriptionEl <- containerElem.querySelectorOpt(".fb-form-description")) {
          val observer = new MutationObserver((_, _) => {
            descriptionEl.scrollTop = 0
            dom.window.requestAnimationFrame(_ => updateDescriptionScrollIndicators())
          })
          val init = js.Dynamic.literal(
            childList       = true,
            subtree         = true,
            characterData   = true,
            attributes      = true,
            attributeFilter = js.Array("class")
          ).asInstanceOf[MutationObserverInit]
          observer.observe(descriptionEl, init)
          descriptionObserverOpt = Some(observer)
        }

        dom.window.requestAnimationFrame(_ => updateAllScrollIndicators())
      }
    }

    def dialogClosing(): Unit = {
      cardsObserverOpt.foreach(_.disconnect())
      cardsObserverOpt = None
      descriptionObserverOpt.foreach(_.disconnect())
      descriptionObserverOpt = None
      EventSupport.clearAllListeners()
    }
  }
}
