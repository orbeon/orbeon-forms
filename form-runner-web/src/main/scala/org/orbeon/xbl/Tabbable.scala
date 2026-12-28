/**
  * Copyright (C) 2018 Orbeon, Inc.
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
package org.orbeon.xbl

import org.orbeon.facades.{Dragula, DragulaOptions, Drake}
import org.orbeon.web.DomSupport.*
import org.orbeon.xbl.DndRepeat.*
import org.orbeon.xforms.*
import org.orbeon.xforms.KeyboardShortcuts.KeyBoardIconCharacter
import org.orbeon.xforms.XFormsXbl
import org.orbeon.xforms.facade.{Bootstrap, XBLCompanion}
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalajs.dom.html.Element
import org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.*

import scala.scalajs.js
import scala.scalajs.js.UndefOr


object Tabbable {

  val TabSelectedEvent = "fr-tab-selected"
  val MountTabEvent    = "fr-tabbable-mount-tab"

  private val ActiveClass        = "active"
  private val DefaultTabClass    = "fr-tab-default"
  private val LoadingClass       = "fr-tabbable-loading"
  private val TabMarkerClass     = "fr-tabbable-tab-marker"
  private val MountedMarkerClass = "fr-tabbable-mounted-marker"

  private val ExcludeNotVisible   = ":not(.xforms-repeat-delimiter, .xforms-repeat-begin-end, .xforms-group-begin-end, .fr-tabbable-add, .xforms-hidden)"
  private val NavTabsSelector     = ".nav-tabs"
  private val TabPaneSelector     = ".tab-pane:not(.xforms-disabled)"
  private val TabContentSelector  = ".tab-content"
  private val ActiveSelector      = s".$ActiveClass"

  XFormsXbl.declareCompanion("fr|tabbable", js.constructorOf[TabbableCompanion])

  private[xbl] def unmountedTabPositionOpt(tabPane: Element): Option[String] =
    for {
      marker <- tabPane.querySelectorOpt(s":scope > .$TabMarkerClass")
      tabPos <- marker.dataset.get("frTabPosition")
      if tabPane.querySelectorOpt(s":scope > .$MountedMarkerClass").isEmpty
    } yield tabPos

  private class TabbableCompanion(containerElem: html.Element) extends XBLCompanion {

    private case class DragState(
      currentDragStartPrev     : Element,
      currentDragStartPosition : Int
    )

    private var dragState             : Option[DragState] = None
    private var drake                 : Option[Drake]     = None
    private var pendingMountPositions : Set[String]       = Set.empty
    private var pendingSelectionSeq   : Int               = 0
    private val eventListenerSupport = new EventListenerSupport {}

    override def init(): Unit = {
      eventListenerSupport.addListener(dom.document , "keydown", onDOMKeydown)
      eventListenerSupport.addListener(containerElem, "focus"  , onDOMFocus, useCapture = true)

      if (containerElem.hasClass("fr-tabbable-dnd")) {

        val firstRepeatContainer = containerElem.querySelectorT(NavTabsSelector)

        val newDrake =
          Dragula(
            js.Array(firstRepeatContainer),
            new DragulaOptions {

              override val mirrorContainer: UndefOr[Element] = firstRepeatContainer

              // Only elements in drake.containers will be taken into account
              override def isContainer(el: html.Element) = false

              override def moves(el: html.Element, source: html.Element, handle: html.Element, sibling: html.Element) = {
                (
                    el.previousElementOpt.exists(_.matches(IsRepeatDelimiterSelector)) ||
                    el.previousElementOpt.flatMap(_.previousElementOpt).exists(_.matches(IsRepeatDelimiterSelector))
                ) &&
                    el.matches(IsDndMovesSelector)
              }

              override def accepts(el: html.Element, target: html.Element, source: html.Element, sibling: html.Element) =
                sibling != null && sibling.matches(IsNotGuSelector)
            }
          )

        newDrake.onDrag((el: html.Element, source: html.Element) =>
          dragState = Some(
            DragState(
              currentDragStartPrev     = el.previousElementOpt.orNull,
              currentDragStartPosition = el.previousElementSiblings(IsDndMovesSelector + ExcludeNotVisible).size
            )
          )
        )

        newDrake.onDragend((el: html.Element) =>
          dragState = None
        )

        // This is almost identical in `DndRepeat`. Should remove code duplication.
        newDrake.onDrop((el: html.Element, target: html.Element, source: html.Element, sibling: html.Element) => {
          dragState foreach { dragState =>

            val dndEnd = el.previousElementSiblings(IsDndMovesSelector + ExcludeNotVisible).size

            val repeatId =
              el.previousElementSiblings(IsRepeatBeginEndSelector)
                .nextOption()
                .map(_.id.substring("repeat-begin-".length))
                .getOrElse(throw new IllegalStateException)

            val beforeEl = dragState.currentDragStartPrev
            val dndStart = dragState.currentDragStartPosition

            if (dndStart != dndEnd) {

              // Restore order once we get an Ajax response back
              // NOTE: You might think that we should wait for the specific response to the Ajax request corresponding to
              // the event below. However, we should move the element back to its original location before *any*
              // subsequent Ajax response is processed, because it might touch parts of the DOM which have been moved. So
              // doing this is probably the right thing to do.
              AjaxClient.ajaxResponseReceivedForCurrentEventQueueF("tabbable") foreach { _ =>
                beforeEl.after(el)
              }

              // Thinking this should instead block input, but only after a while show a modal screen.
              // XFormsUI.displayModalProgressPanel(ORBEON.xforms.Controls.getForm(companion.container).id)

              AjaxClient.fireEvent(
                AjaxEvent(
                  eventName  = EventNames.XXFormsDnD,
                  targetId   = repeatId,
                  form       = Some(getXFormsFormOrThrow.elem),
                  properties = Map(
                    "dnd-start" -> (dndStart + 1),
                    "dnd-end"   -> (dndEnd + 1)
                  )
                )
              )
            }
          }
        })

        drake = Some(newDrake)
      }

      // Select default (or first visible) tab
      // https://github.com/orbeon/orbeon-forms/issues/3458
      selectDefaultTab()

      // 2016-10-13: We use our own logic to show/hide tabs based on position as we want to be able to
      // support dynamically repeated tabs.

      eventListenerSupport.addListener(containerElem, "click", (event: dom.Event) => {
        event.targetT
          .closestOpt("[data-toggle = 'tabbable']")
          .filter(containerElem.contains)
          .foreach { matchedElem =>

            event.preventDefault()  // don't allow anchor navigation
            event.stopPropagation() // prevent ancestor tab handlers from running

            val newLi = matchedElem.parentElement

            if (newLi.matches(ExcludeNotVisible) && ! newLi.matches(ActiveSelector)) {
              val tabPosition = newLi.previousElementSiblings(ExcludeNotVisible).size
              selectTab(tabPosition)
            }
          }
      })
    }

    override def destroy(): Unit = {
      eventListenerSupport.clearAllListeners()
      drake foreach (_.destroy())
      drake = None
      pendingMountPositions = Set.empty
      pendingSelectionSeq += 1
      setTabContentLoading(loading = false)
    }

    def findAllTabPanes: collection.Seq[html.Element] =
      containerElem
        .childrenT
        .flatMap(_.childrenT(TabContentSelector))
        .flatMap(_.childrenT(TabPaneSelector + ExcludeNotVisible))

    private def onDOMFocus(event: dom.FocusEvent): Unit =
      onFocus(event.targetT)

    // noinspection ScalaWeakerAccess (called from `tabbable.xbl`)
    def onFocus(targetElem: Element): Unit = {
      val allTabPanes = findAllTabPanes
      allTabPanes.indexWhere(_.contains(targetElem)) match {
        case -1    =>
        case index => selectTabInternal(index, notify = true, scrollToTopIfNeeded = false)
      }
    }

    // noinspection ScalaWeakerAccess (called from `tabbable.xbl`)
    def selectDefaultTab(): Unit =
      selectTabInternal(getDefaultTabIndex, notify = false, scrollToTopIfNeeded = false)

    // noinspection ScalaWeakerAccess (called from `tabbable.xbl`)
    def selectTab(tabPosition: Int): Unit =
      selectTabInternal(tabPosition, notify = true, scrollToTopIfNeeded = true)

    // noinspection ScalaWeakerAccess (called from `tabbable.xbl`)
    def selectTabById(tabId: String): Unit = {
      val index =
        findAllTabPanes.indexWhere { pane =>
          pane.querySelectorOpt(s":scope > .$TabMarkerClass").flatMap(_.dataset.get("frTabId")).contains(tabId) ||
          pane.id == tabId                                                                                      ||
          pane.id.endsWith(s"\u2261$tabId")
        }
      if (index >= 0)
        selectTab(index)
    }

    private def selectTabInternal(
      tabPosition        : Int,
      notify             : Boolean,
      scrollToTopIfNeeded: Boolean
    ): Unit = {

      // Ignore if we get this after the dialog closed
      if (containerElem.matches(".xforms-disabled")) return

      // Ignore out of bound tab positions
      val allLis = getAllLis
      if (tabPosition < 0              ) return
      if (tabPosition > allLis.size - 1) return

      // Update keyboard shortcuts tooltips
      if (isOutermostTabbable) {
        val isAppleOs            = KeyboardShortcuts.isAppleOs
        def addIcon(kbd: String) = s"$KeyBoardIconCharacter $kbd"
        val nextTabShortcut      = addIcon("Ctrl + }")
        val previousTabShortcut  = addIcon("Ctrl + {")
        def setTooltip(position: Int, title: String): Unit =
          allLis.lift(position).foreach(_.querySelectorOpt("a").foreach { aElem =>
            aElem.setAttribute("title", title)
            Bootstrap.newTooltip(aElem, js.Dynamic.literal(title = title))
          })

        allLis.foreach(_.querySelectorAllT("a").foreach(aElem => Bootstrap.getTooltip(aElem).foreach(_.destroy())))
        setTooltip(tabPosition + 1, nextTabShortcut)
        setTooltip(tabPosition - 1, previousTabShortcut)
      }

      // Switch tab header immediately
      val newLi            = allLis(tabPosition)
      val wasAlreadyActive = newLi.matches(ActiveSelector)
      val allTabPanes = newLi
        .closestT(NavTabsSelector)
        .nextElementSiblings
        .flatMap(_.childrenT(TabPaneSelector))
        .filter(_.matches(ExcludeNotVisible))
        .toList
      val newTabPane = allTabPanes(tabPosition)

      val currentActivePaneOpt =
        containerElem.querySelectorOpt(s":scope > div > .tab-content > .tab-pane.$ActiveClass")

      containerElem
        .querySelectorAllT(s":scope > div > .nav-tabs > li.$ActiveClass")
        .foreach(_.classList.remove(ActiveClass))
      newLi.classList.add(ActiveClass)

      pendingSelectionSeq += 1
      val selectionSeq = pendingSelectionSeq
      val shouldNotify = notify && ! wasAlreadyActive

      val unmountedTabPosOpt = unmountedTabPositionOpt(newTabPane)
      val formOpt            = unmountedTabPosOpt.flatMap(_ => Page.findXFormsForm(containerElem))

      val keepPreviousPaneWhileMounting =
        unmountedTabPosOpt.isDefined &&
        formOpt.isDefined            &&
        currentActivePaneOpt.exists(pane => pane != newTabPane && unmountedTabPositionOpt(pane).isEmpty)

      if (keepPreviousPaneWhileMounting)
        setTabContentLoading(loading = true)
      else
        activateTabPane(newTabPane, tabPosition, shouldNotify, scrollToTopIfNeeded)

      for {
        tabPos <- unmountedTabPosOpt
        form   <- formOpt
      } {
        val mountFired = ! pendingMountPositions.contains(tabPos)
        if (mountFired) {
          pendingMountPositions += tabPos
          AjaxClient.fireEvent(
            AjaxEvent(
              eventName  = MountTabEvent,
              targetId   = containerElem.id,
              form       = Some(form.elem),
              properties = Map("tab-position" -> tabPos)
            )
          )
        }

        if (mountFired || keepPreviousPaneWhileMounting) {
          AjaxClient.allEventsProcessedF("tabbable") foreach { _ =>
            if (mountFired)
              pendingMountPositions -= tabPos

            if (keepPreviousPaneWhileMounting && selectionSeq == pendingSelectionSeq) {
              if (
                ! containerElem.matches(".xforms-disabled") &&
                containerElem.contains(newTabPane)          &&
                ! newTabPane.matches(".xforms-disabled")
              )
                activateTabPane(newTabPane, tabPosition, shouldNotify, scrollToTopIfNeeded)
              else
                setTabContentLoading(loading = false)
            }
          }
        }
      }
    }

    private def tabContentOpt: Option[html.Element] =
      containerElem.querySelectorOpt(s":scope > div > $TabContentSelector")

    private def setTabContentLoading(loading: Boolean): Unit =
      tabContentOpt.foreach { tabContent =>
        tabContent.classList.toggle(LoadingClass, loading)
        if (loading) {
          tabContent.setAttribute("inert", "")
          tabContent.setAttribute("aria-busy", "true")
        } else {
          tabContent.removeAttribute("inert")
          tabContent.removeAttribute("aria-busy")
        }
      }

    private def activateTabPane(
      tabPane            : Element,
      tabPosition        : Int,
      shouldNotify       : Boolean,
      scrollToTopIfNeeded: Boolean
    ): Unit = {
      setTabContentLoading(loading = false)
      containerElem
        .querySelectorAllT(s":scope > div > .tab-content > .tab-pane.$ActiveClass")
        .foreach(_.classList.remove(ActiveClass))
      tabPane.classList.add(ActiveClass)

      if (shouldNotify && scrollToTopIfNeeded)
        scrollTabContentToTopIfNeeded()

      if (shouldNotify)
        dispatchCustomEvent(
          target    = containerElem,
          name      = TabSelectedEvent,
          detailOpt = tabPosition.asInstanceOf[js.Any]
        )
    }

    private def scrollTabContentToTopIfNeeded(): Unit =
      tabContentOpt.foreach { tabContent =>
        if (tabContent.closestOpt("dialog").isEmpty) {
          val scrollPaddingTop =
            dom.window.getComputedStyle(dom.document.documentElement)
              .getPropertyValue("scroll-padding-top")
              .trim
              .stripSuffix("px")
              .toDoubleOption
              .getOrElse(0.0)
          if (
            tabContent.getBoundingClientRect().top < scrollPaddingTop &&
            ! js.isUndefined(tabContent.asInstanceOf[js.Dynamic].scrollIntoView)
          )
            tabContent.asInstanceOf[js.Dynamic].scrollIntoView(js.Dynamic.literal(block = "start"))
        }
      }

    private def getDefaultTabIndex: Int =
      getAllLis.indexWhere(_.hasClass(DefaultTabClass)).max(0)

    // noinspection ScalaWeakerAccess (called from `tabbable.xbl`)
    def maybeAdjustCurrentTab(): Unit = {
      val tabsCount       = getAllLis.size
      val currentTabIndex = getCurrentTabIndex
      if (currentTabIndex < 0            ) selectTab(0)
      if (currentTabIndex > tabsCount - 1) selectTab(tabsCount - 1)
    }

    private def getAllLis: collection.Seq[Element] =
      containerElem.querySelectorAllT(s":scope > div > .nav-tabs > $ExcludeNotVisible")

    private def onDOMKeydown(event: dom.KeyboardEvent): Unit = {
      // Only handle keyboard shortcuts on the outermost tabbable
      if (isOutermostTabbable) {
        if (event.ctrlKey && !event.altKey) {
            event.key match {
              case "}" =>
                event.preventDefault()
                moveToNextTab()
              case "{" =>
                event.preventDefault()
                moveToPreviousTab()
              case _ =>
            }
          }
      }
    }

    private def isOutermostTabbable: Boolean =
      containerElem.matches(
        // Either no dialog open, or inside an open dialog
        ":is(:root:not(:has(dialog[open])), dialog[open]) " +
        // A tabbable that is not inside another tabbable
        ".xbl-fr-tabbable:not(.xbl-fr-tabbable .xbl-fr-tabbable)"
      )

    private def getCurrentTabIndex: Int =
      getAllLis.indexWhere(_.matches(ActiveSelector))

    private def moveToNextTab(): Unit = {
      val currentIndex = getCurrentTabIndex
      if (currentIndex < getAllLis.size - 1)
        selectTab(currentIndex + 1)
    }

    private def moveToPreviousTab(): Unit = {
      val currentIndex = getCurrentTabIndex
      if (currentIndex > 0)
        selectTab(currentIndex - 1)
    }
  }
}
