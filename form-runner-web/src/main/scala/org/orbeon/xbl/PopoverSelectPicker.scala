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
package org.orbeon.xbl

import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomSupport
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.XFormsUiEvents.ValueChangeInternalEvent
import org.orbeon.xforms.*
import org.orbeon.xforms.facade.XBLCompanion
import org.scalajs.dom
import org.scalajs.dom.{MutationObserver, html}

import scala.annotation.unused
import scala.collection.mutable
import scala.scalajs.js


object PopoverSelectPicker {

  import Private.*

  case class Category(
    id         : String,
    shortLabel : String,
    fullLabel  : String
  )

  case class Item(
    value         : String,
    label         : String,
    badgeOpt      : Option[String] = None,
    hintOpt       : Option[String] = None,
    categoryId    : String         = "",
    categoryLabel : String         = "",
    extraKeywords : String         = "",
    cssClass      : String         = "",
    isFreeEntry   : Boolean        = false
  ) {
    val normLabel    : String = SelectSearchSupport.normalizeText(SelectSearchSupport.stripLeadingEmoji(label))
    val normBadge    : String = badgeOpt.map(SelectSearchSupport.normalizeText).getOrElse("")
    val normHint     : String = hintOpt.map(SelectSearchSupport.normalizeText).getOrElse("")
    val normKeywords : String = SelectSearchSupport.normalizeText(extraKeywords)
    val normCat      : String = SelectSearchSupport.normalizeText(categoryLabel)
    val searchText   : String = s"$normLabel $normBadge $normHint $normKeywords $normCat"
  }

  case class AsyncSource(
    servicePerformsSearch : Boolean,
    debounceMs            : Int,
    loadingMessage        : String,
    loadMoreLabel         : String,
    fetchPage             : (String, Int, (List[Item], Boolean) => Unit) => Unit
  )

  case class Config(
    triggerBtn         : html.Element,
    hostContainer      : html.Element,
    currentValue       : String              = "",
    selectedValues     : Set[String]         = Set.empty,
    isMultiple         : Boolean             = false,
    searchPlaceholder  : String,
    emptyMessage       : String,
    allLabel           : String,
    clearLabel         : String              = "Clear",
    minInputLength     : Int                 = 0,
    minInputMessage    : Int => String       = n => s"Please enter $n or more characters",
    categories         : List[Category]      = Nil,
    items              : List[Item]          = Nil,
    asyncSourceOpt     : Option[AsyncSource] = None,
    allowOpenSelection : Boolean             = false,
    minWidthPx         : Double              = 300.0,
    extraPopoverClass  : String              = "",
    onSelect           : Item => Unit
  )

  def isOpenFor(triggerBtn: html.Element): Boolean =
    activeStateOpt.exists(_.config.triggerBtn == triggerBtn)

  def isEventInsideOpenPopover(target: dom.Node): Boolean =
    activeStateOpt.exists(_.popoverEl.contains(target))

  def updateOpenSelectionFor(triggerBtn: html.Element, allowOpen: Boolean): Unit =
    activeStateOpt.filter(_.config.triggerBtn == triggerBtn).foreach { state =>
      if (state.allowOpenSelection != allowOpen) {
        state.allowOpenSelection = allowOpen
        refreshStateView(state)
      }
    }

  def updateStaticItemsFor(triggerBtn: html.Element, items: List[Item], allowOpen: Boolean): Unit =
    activeStateOpt.filter(_.config.triggerBtn == triggerBtn).foreach { state =>
      if (state.staticItems != items || state.allowOpenSelection != allowOpen) {
        state.staticItems        = items
        state.allowOpenSelection = allowOpen
        refreshStateView(state)
      }
    }

  def repositionIfOpenFor(triggerBtn: html.Element): Unit =
    activeStateOpt.filter(_.config.triggerBtn == triggerBtn).foreach { state =>
      dom.window.requestAnimationFrame(_ => {
        if (activeStateOpt.contains(state))
          positionPopover(state)
      })
    }

  def close(restoreFocus: Boolean): Unit =
    closePopover(restoreFocus)

  def open(config: Config): Unit = {
    installGlobalListenersOnce()
    openPopover(config)
  }

  def stripLeadingEmoji(s: String): String =
    SelectSearchSupport.stripLeadingEmoji(s)

  // The native control is hidden, so expose its state on the trigger, with the rule of the native controls (see
  // `XFormsResponse.updateCustomAttributes`): `aria-invalid` only once the control is visited
  def syncTriggerRequiredAndInvalid(containerElem: html.Element, triggerElem: html.Element): Unit = {
    if (containerElem.hasClass("xforms-required"))
      triggerElem.setAttribute("aria-required", "true")
    else
      triggerElem.removeAttribute("aria-required")
    if (containerElem.hasClass("xforms-invalid") && containerElem.hasClass("xforms-visited"))
      triggerElem.setAttribute("aria-invalid", "true")
    else
      triggerElem.removeAttribute("aria-invalid")
  }

  // Register XBL companions for all static and databound single/multiple searchable dropdowns
  def init(): Unit = {
    installGlobalListenersOnce()
    XFormsXbl.declareCompanion(name = "fr|dropdown-select1-search" , js.constructorOf[StaticSelectSearchCompanion])
    XFormsXbl.declareCompanion(name = "fr|open-select1-search"     , js.constructorOf[StaticSelectSearchCompanion])
    XFormsXbl.declareCompanion(name = "fr|dropdown-select-search"  , js.constructorOf[StaticSelectSearchCompanion])
    XFormsXbl.declareCompanion(name = "fr|databound-select1-search", js.constructorOf[DataboundSelectSearchCompanion])
    XFormsXbl.declareCompanion(name = "fr|databound-select-search" , js.constructorOf[DataboundSelectSearchCompanion])
  }

  private object Private {

    val ViewportMarginPx = 8.0
    val TriggerGapPx     = 4.0

    var listenersInstalled: Boolean                    = false
    var activeStateOpt    : Option[ActivePopoverState] = None
    var nextListboxIdSeq  : Int                        = 0

    lazy val hasNativePopover: Boolean = {
      val proto: js.Dynamic = js.Dynamic.global.HTMLElement.prototype
      if (js.isUndefined(proto))
        false
      else
        proto.asInstanceOf[js.Object].hasOwnProperty("popover")
    }

    class ActivePopoverState(
      val config             : Config,
      val popoverEl          : html.Element,
      val searchInput        : html.Input,
      val clearBtn           : html.Button,
      val pillsBarOpt        : Option[html.Element],
      val listEl             : html.Element,
      var allowOpenSelection : Boolean,
      var selectedValues     : Set[String],
      var selectedCat        : String,
      var filteredItems      : List[Item],
      var activeIndex        : Int,
      var staticItems        : List[Item]  = Nil,
      var asyncItems         : List[Item]  = Nil,
      var asyncFetchedOnce   : Boolean     = false,
      var isLoading          : Boolean     = false,
      var isLastPage         : Boolean     = true,
      var currentPage        : Int         = 1,
      var requestSeq         : Int         = 0,
      var debounceTimerOpt   : Option[Int] = None
    )

    def installGlobalListenersOnce(): Unit =
      if (! listenersInstalled) {
        listenersInstalled = true

        AjaxClient.ajaxResponseProcessed.add { _ =>
          activeStateOpt.foreach { state =>
            if (! dom.document.contains(state.config.triggerBtn))
              closePopover(restoreFocus = false)
          }
        }

        dom.document.addEventListener(
          "click",
          (event: dom.MouseEvent) => {
            activeStateOpt.foreach { state =>
              event.targetOpt.foreach { target =>
                if (! state.popoverEl.contains(target) && ! state.config.triggerBtn.contains(target))
                  closePopover(restoreFocus = false)
              }
            }
          }
        )

        dom.window.addEventListener(
          "resize",
          (_: dom.Event) => activeStateOpt.foreach(positionPopover)
        )

        dom.document.addEventListener(
          "scroll",
          (event: dom.Event) => {
            activeStateOpt.foreach { state =>
              val scrolledInsidePopover =
                event.targetOpt.exists(t => state.popoverEl.contains(t))
              if (! scrolledInsidePopover) {
                if (state.config.triggerBtn.isVisible)
                  positionPopover(state)
                else
                  closePopover(restoreFocus = false)
              }
            }
          },
          useCapture = true
        )
      }

    def cancelDebounce(state: ActivePopoverState): Unit = {
      state.debounceTimerOpt.foreach(dom.window.clearTimeout)
      state.debounceTimerOpt = None
    }

    def openPopover(config: Config): Unit = {
      closePopover(restoreFocus = false)

      nextListboxIdSeq += 1
      val listboxId = s"fr-select-picker-listbox-$nextListboxIdSeq"

      val popoverEl = dom.document.createElement("div").asInstanceOf[html.Element]
      popoverEl.className =
        "fr-process-action-popover fr-select1-picker-popover" +
          (if (config.extraPopoverClass.nonEmpty) s" ${config.extraPopoverClass}" else "")

      if (hasNativePopover)
        popoverEl.setAttribute("popover", "auto")

      // Search header
      val searchRow = dom.document.createElement("div").asInstanceOf[html.Element]
      searchRow.className = "fr-process-picker-search-row"

      val searchIcon = dom.document.createElement("i").asInstanceOf[html.Element]
      searchIcon.className = "fa fa-fw fa-search fr-process-picker-search-icon"
      searchIcon.setAttribute("aria-hidden", "true")

      val searchInput = dom.document.createElement("input").asInstanceOf[html.Input]
      searchInput.`type`      = "search"
      searchInput.className   = "fr-process-picker-search-input"
      searchInput.placeholder = config.searchPlaceholder
      searchInput.setAttribute("aria-label", config.searchPlaceholder)
      searchInput.setAttribute("aria-controls", listboxId)
      searchInput.setAttribute("aria-haspopup", "listbox")
      searchInput.setAttribute("autocomplete", "off")
      searchInput.setAttribute("autocorrect", "off")
      searchInput.setAttribute("autocapitalize", "off")
      searchInput.setAttribute("spellcheck", "false")
      searchInput.setAttribute("enterkeyhint", "done")
      val labelledByOpt = config.triggerBtn.attValueOpt("aria-labelledby").filter(_.nonAllBlank)
      labelledByOpt.foreach { lbl =>
        searchInput.setAttribute("aria-labelledby", lbl)
      }

      val clearBtn = dom.document.createElement("button").asInstanceOf[html.Button]
      clearBtn.`type`    = "button"
      clearBtn.className = "fr-process-picker-clear-btn xforms-hidden"
      clearBtn.tabIndex  = -1
      clearBtn.setAttribute("aria-label", config.clearLabel)
      val clearIcon = dom.document.createElement("i").asInstanceOf[html.Element]
      clearIcon.className = "fa fa-fw fa-times"
      clearIcon.setAttribute("aria-hidden", "true")
      clearBtn.appendChild(clearIcon)

      searchRow.appendChild(searchIcon)
      searchRow.appendChild(searchInput)
      searchRow.appendChild(clearBtn)
      popoverEl.appendChild(searchRow)

      // Category pills bar (shown automatically only when >= 2 non-empty categories exist)
      val nonEmptyCategories =
        config.categories.filter(c => config.items.exists(_.categoryId == c.id))

      val pillsBarOpt =
        if (nonEmptyCategories.size >= 2) {
          val pillsBar = dom.document.createElement("div").asInstanceOf[html.Element]
          pillsBar.className = "fr-process-picker-pills"
          popoverEl.appendChild(pillsBar)
          Some(pillsBar)
        } else {
          None
        }

      // Scrollable options list
      val listEl = dom.document.createElement("div").asInstanceOf[html.Element]
      listEl.id        = listboxId
      listEl.className = "fr-process-picker-list"
      listEl.setAttribute("role", "listbox")
      labelledByOpt.foreach(listEl.setAttribute("aria-labelledby", _))
      if (config.isMultiple)
        listEl.setAttribute("aria-multiselectable", "true")
      popoverEl.appendChild(listEl)

      config.hostContainer.appendChild(popoverEl)

      val initialItems =
        if (config.minInputLength > 0 || config.asyncSourceOpt.isDefined) Nil
        else config.items

      val initialIndex =
        if (initialItems.isEmpty) -1
        else if (config.isMultiple) 0
        else math.max(0, initialItems.indexWhere(_.value == config.currentValue))

      val state = new ActivePopoverState(
        config             = config,
        popoverEl          = popoverEl,
        searchInput        = searchInput,
        clearBtn           = clearBtn,
        pillsBarOpt        = pillsBarOpt,
        listEl             = listEl,
        allowOpenSelection = config.allowOpenSelection,
        selectedValues     = config.selectedValues,
        selectedCat        = "",
        filteredItems      = initialItems,
        activeIndex        = initialIndex,
        staticItems        = config.items
      )

      activeStateOpt = Some(state)
      config.triggerBtn.setAttribute("aria-expanded", "true")
      config.triggerBtn.setAttribute("aria-controls", listboxId)
      config.triggerBtn.classList.add("fr-process-action-trigger-open")
      config.triggerBtn.classList.add("fr-select1-picker-trigger-open")

      // On mobile/touch devices, scroll the control into the upper portion of the viewport so the popover
      // and search input stay visible above the virtual keyboard.
      if (dom.window.matchMedia("(pointer: coarse)").matches) {
        val rect = config.triggerBtn.getBoundingClientRect()
        if (rect.top > dom.window.innerHeight * 0.35)
          config.triggerBtn.asInstanceOf[js.Dynamic].scrollIntoView(
            js.Dynamic.literal(behavior = "smooth", block = "start")
          )
      }

      initPills(state, nonEmptyCategories)

      if (hasNativePopover) {
        popoverEl.addEventListener(
          "toggle",
          (ev: dom.Event) => {
            val newState = ev.asInstanceOf[js.Dynamic].newState.asInstanceOf[js.UndefOr[String]].getOrElse("")
            if (newState == "closed" && activeStateOpt.contains(state))
              closePopover(restoreFocus = false)
          }
        )
        popoverEl.asInstanceOf[js.Dynamic].showPopover()
      }

      // Trigger initial render or async load
      config.asyncSourceOpt match {
        case Some(_) if config.minInputLength <= 0 =>
          triggerAsyncFetch(state, query = "", page = 1, append = false)
        case _ =>
          refreshStateView(state)
      }

      positionPopover(state)

      // Infinite scroll for paged server-searched services
      listEl.addEventListener(
        "scroll",
        (_: dom.Event) => {
          if (
            state.config.asyncSourceOpt.exists(_.servicePerformsSearch) &&
            ! state.isLastPage &&
            ! state.isLoading &&
            listEl.scrollTop + listEl.clientHeight >= listEl.scrollHeight - 32
          ) {
            triggerAsyncFetch(state, state.searchInput.value.trimAllToEmpty, state.currentPage + 1, append = true)
          }
        }
      )

      clearBtn.addEventListener("mousedown", (ev: dom.MouseEvent) => ev.preventDefault())
      clearBtn.addEventListener(
        "click",
        (ev: dom.MouseEvent) => {
          ev.stopPropagation()
          searchInput.value = ""
          clearBtn.classList.add("xforms-hidden")
          handleSearchInputChange(state)
          searchInput.focus()
        }
      )

      searchInput.addEventListener(
        "input",
        (_: dom.Event) => {
          val hasQuery = searchInput.value.nonAllBlank
          if (hasQuery) {
            clearBtn.classList.remove("xforms-hidden")
            if (state.selectedCat.nonEmpty) {
              state.selectedCat = ""
              syncPillsState(state)
            }
          } else {
            clearBtn.classList.add("xforms-hidden")
          }
          handleSearchInputChange(state)
        }
      )

      popoverEl.addEventListener(
        "keydown",
        (ev: dom.KeyboardEvent) => {
          ev.key match {
            case "ArrowDown" =>
              ev.preventDefault()
              ev.stopPropagation()
              if (state.filteredItems.nonEmpty) {
                state.activeIndex = (state.activeIndex + 1) % state.filteredItems.size
                updateActiveHighlight(state)
              }

            case "ArrowUp" =>
              ev.preventDefault()
              ev.stopPropagation()
              if (state.filteredItems.nonEmpty) {
                state.activeIndex = (state.activeIndex - 1 + state.filteredItems.size) % state.filteredItems.size
                updateActiveHighlight(state)
              }

            case "Enter" =>
              ev.preventDefault()
              ev.stopPropagation()
              if (state.activeIndex >= 0 && state.activeIndex < state.filteredItems.size) {
                val chosen = state.filteredItems(state.activeIndex)
                handleOptionChosen(state, chosen)
              }

            case "Escape" =>
              ev.preventDefault()
              ev.stopPropagation()
              closePopover(restoreFocus = true)

            case "Tab" =>
              closePopover(restoreFocus = true)

            case _ =>
          }
        }
      )

      dom.window.requestAnimationFrame(_ => {
        if (activeStateOpt.contains(state)) {
          searchInput.focus()
          if (state.activeIndex >= 0)
            updateActiveHighlight(state)
        }
      })
    }

    def handleOptionChosen(state: ActivePopoverState, chosen: Item): Unit =
      if (! state.config.isMultiple) {
        closePopover(restoreFocus = true)
        state.config.onSelect(chosen)
      } else {
        if (chosen.isFreeEntry) {
          val encoded = OpenSelectSupport.encodeToken(chosen.value).getOrElse(chosen.value)
          state.selectedValues = state.selectedValues + encoded
          if (! state.asyncItems.exists(_.value == encoded) && ! state.config.items.exists(_.value == encoded))
            state.asyncItems = state.asyncItems :+ Item(value = encoded, label = chosen.label)
          state.searchInput.value = ""
          state.clearBtn.classList.add("xforms-hidden")
          state.config.onSelect(chosen)
          handleSearchInputChange(state)
        } else {
          if (state.selectedValues.contains(chosen.value))
            state.selectedValues = state.selectedValues - chosen.value
          else
            state.selectedValues = state.selectedValues + chosen.value
          state.config.onSelect(chosen)
          renderList(state, scrollActiveIntoView = false)
        }
        state.searchInput.focus()
        dom.window.requestAnimationFrame(_ => {
          if (activeStateOpt.contains(state))
            positionPopover(state)
        })
      }

    def handleSearchInputChange(state: ActivePopoverState): Unit = {
      cancelDebounce(state)
      val rawQuery = state.searchInput.value.trimAllToEmpty

      if (state.config.minInputLength > 0 && rawQuery.length < state.config.minInputLength) {
        state.requestSeq += 1 // invalidate any in-flight async request
        state.isLoading = false
        state.filteredItems = Nil
        state.activeIndex = -1
        renderList(state, scrollActiveIntoView = false)
        positionPopover(state)
      } else {
        state.config.asyncSourceOpt match {
          case Some(async) if async.servicePerformsSearch =>
            state.isLoading = true
            renderList(state, scrollActiveIntoView = false)
            positionPopover(state)
            val timerId = dom.window.setTimeout(
              () => {
                state.debounceTimerOpt = None
                if (activeStateOpt.contains(state))
                  triggerAsyncFetch(state, rawQuery, page = 1, append = false)
              },
              async.debounceMs.toDouble
            )
            state.debounceTimerOpt = Some(timerId)

          case Some(_) if ! state.asyncFetchedOnce =>
            triggerAsyncFetch(state, query = "", page = 1, append = false)

          case _ =>
            refreshStateView(state)
        }
      }
    }

    def triggerAsyncFetch(state: ActivePopoverState, query: String, page: Int, append: Boolean): Unit =
      state.config.asyncSourceOpt.foreach { async =>
        state.requestSeq += 1
        val expectedSeq = state.requestSeq
        state.isLoading = true
        renderList(state, scrollActiveIntoView = false)
        positionPopover(state)

        async.fetchPage(
          query,
          page,
          (loadedItems, lastPage) => {
            if (activeStateOpt.contains(state) && state.requestSeq == expectedSeq) {
              state.isLoading        = false
              state.asyncFetchedOnce = true
              state.currentPage      = page
              state.isLastPage       = lastPage
              state.asyncItems =
                if (append) {
                  val seen = state.asyncItems.map(_.value).toSet
                  state.asyncItems ++ loadedItems.filterNot(i => seen.contains(i.value))
                } else {
                  loadedItems
                }
              refreshStateView(state, preserveScroll = append)
            }
          }
        )
      }

    def refreshStateView(state: ActivePopoverState, preserveScroll: Boolean = false): Unit = {
      val prevScrollTop = state.listEl.scrollTop
      val rawQuery      = state.searchInput.value.trimAllToEmpty

      if (state.config.minInputLength > 0 && rawQuery.length < state.config.minInputLength) {
        state.filteredItems = Nil
        state.activeIndex   = -1
        renderList(state, scrollActiveIntoView = false)
        positionPopover(state)
      } else {
        val normQuery = SelectSearchSupport.normalizeText(rawQuery)
        val tokens    = normQuery.splitTo[List]()

        val sourceItems =
          state.config.asyncSourceOpt match {
            case Some(_) => state.asyncItems
            case None    => state.staticItems
          }

        val serverAlreadyFiltered =
          state.config.asyncSourceOpt.exists(_.servicePerformsSearch)

        val matched =
          if (serverAlreadyFiltered) {
            sourceItems
          } else {
            val baseList =
              if (state.selectedCat.isEmpty)
                sourceItems
              else
                sourceItems.filter(_.categoryId == state.selectedCat)

            if (tokens.isEmpty) {
              baseList
            } else {
              baseList
                .zipWithIndex
                .flatMap { case (item, idx) => scoreItem(item, normQuery, tokens).map(sc => (item, sc, idx)) }
                .sortBy { case (_, sc, idx) => (sc, idx) }
                .map(_._1)
            }
          }

        val withFreeEntry =
          if (state.allowOpenSelection && rawQuery.nonEmpty && ! state.isLoading) {
            val encodedCandidate =
              if (state.config.isMultiple)
                OpenSelectSupport.encodeToken(rawQuery).getOrElse(rawQuery)
              else
                rawQuery

            val alreadyExact =
              sourceItems.exists { i =>
                i.normLabel == normQuery ||
                (i.normBadge.nonEmpty && i.normBadge == normQuery) ||
                SelectSearchSupport.normalizeText(i.value) == normQuery ||
                i.value == encodedCandidate
              } || (state.config.isMultiple && state.selectedValues.contains(encodedCandidate))

            if (alreadyExact)
              matched
            else
              matched :+ Item(
                value       = rawQuery,
                label       = rawQuery,
                badgeOpt    = Some("+"),
                isFreeEntry = true
              )
          } else {
            matched
          }

        state.filteredItems = withFreeEntry
        if (! preserveScroll) {
          state.activeIndex =
            if (withFreeEntry.isEmpty) -1
            else if (tokens.isEmpty && ! state.config.isMultiple)
              math.max(0, withFreeEntry.indexWhere(_.value == state.config.currentValue))
            else 0
        }

        renderList(state, scrollActiveIntoView = ! preserveScroll)
        if (preserveScroll)
          state.listEl.scrollTop = prevScrollTop
        positionPopover(state)
      }
    }

    def initPills(state: ActivePopoverState, categories: List[Category]): Unit =
      state.pillsBarOpt.foreach { pillsBar =>
        pillsBar.innerHTML = ""

        def addPill(catId: String, label: String): Unit = {
          val btn = dom.document.createElement("button").asInstanceOf[html.Button]
          btn.`type`   = "button"
          btn.tabIndex = -1
          btn.setAttribute("data-cat-pill", catId)
          btn.textContent = label
          btn.addEventListener("mousedown", (ev: dom.MouseEvent) => ev.preventDefault())
          btn.addEventListener(
            "click",
            (ev: dom.MouseEvent) => {
              ev.stopPropagation()
              state.selectedCat = if (state.selectedCat == catId && catId.nonEmpty) "" else catId
              if (state.selectedCat.nonEmpty && state.searchInput.value.nonAllBlank) {
                state.searchInput.value = ""
                state.clearBtn.classList.add("xforms-hidden")
              }
              syncPillsState(state)
              refreshStateView(state)
              state.searchInput.focus()
            }
          )
          pillsBar.appendChild(btn)
        }

        addPill("", state.config.allLabel)
        categories.foreach(c => addPill(c.id, c.shortLabel))
        syncPillsState(state)
      }

    def syncPillsState(state: ActivePopoverState): Unit =
      state.pillsBarOpt.foreach { pillsBar =>
        pillsBar.querySelectorAllT("[data-cat-pill]").foreach { btn =>
          val catId    = btn.attValueOpt("data-cat-pill").getOrElse("")
          val isActive = state.selectedCat == catId
          btn.className = if (isActive) "fr-process-picker-pill fr-process-picker-pill-active" else "fr-process-picker-pill"
          btn.setAttribute("aria-pressed", isActive.toString)
        }
      }

    def scoreItem(item: Item, normQuery: String, tokens: List[String]): Option[Int] =
      if (! tokens.forall(t => item.searchText.contains(t) || (t.startsWith("+") && item.searchText.contains(t.stripPrefix("+"))))) {
        None
      } else {
        val qNoPlus = normQuery.stripPrefix("+")
        val score =
          if (item.normBadge == normQuery || item.normLabel == normQuery || (qNoPlus.nonEmpty && item.normKeywords.splitTo[List]().contains(qNoPlus))) 0
          else if (item.normBadge.nonEmpty && item.normBadge.startsWith(normQuery))                                                                   1
          else if (item.normLabel.startsWith(normQuery))                                                                                              2
          else if (item.normLabel.split("[\\s:\\-()/]+").exists(_.startsWith(normQuery)))                                                             3
          else if (item.normBadge.nonEmpty && item.normBadge.contains(normQuery))                                                                     4
          else if (item.normLabel.contains(normQuery))                                                                                                5
          else if (item.normHint.nonEmpty && item.normHint.contains(normQuery))                                                                       6
          else                                                                                                                                        7
        Some(score)
      }

    def appendHighlightedText(parent: html.Element, text: String, query: String): Unit = {
      val trimmedQuery = query.trimAllToEmpty
      if (trimmedQuery.isEmpty) {
        parent.textContent = text
      } else {
        val lowerText  = text.toLowerCase
        val lowerQuery = trimmedQuery.toLowerCase
        val directIdx  = lowerText.indexOf(lowerQuery)
        if (directIdx >= 0) {
          if (directIdx > 0)
            parent.appendChild(dom.document.createTextNode(text.substring(0, directIdx)))
          val mark = dom.document.createElement("mark")
          mark.textContent = text.substring(directIdx, directIdx + trimmedQuery.length)
          parent.appendChild(mark)
          val rest = text.substring(directIdx + trimmedQuery.length)
          if (rest.nonEmpty)
            parent.appendChild(dom.document.createTextNode(rest))
        } else {
          val normText  = SelectSearchSupport.normalizeText(text)
          val normQuery = SelectSearchSupport.normalizeText(trimmedQuery)
          val normIdx   = if (normText.length == text.length && normQuery.nonEmpty) normText.indexOf(normQuery) else -1
          if (normIdx >= 0 && normIdx + normQuery.length <= text.length) {
            if (normIdx > 0)
              parent.appendChild(dom.document.createTextNode(text.substring(0, normIdx)))
            val mark = dom.document.createElement("mark")
            mark.textContent = text.substring(normIdx, normIdx + normQuery.length)
            parent.appendChild(mark)
            val rest = text.substring(normIdx + normQuery.length)
            if (rest.nonEmpty)
              parent.appendChild(dom.document.createTextNode(rest))
          } else {
            parent.textContent = text
          }
        }
      }
    }

    def isItemSelected(state: ActivePopoverState, item: Item): Boolean =
      ! item.isFreeEntry && (
        if (state.config.isMultiple)
          state.selectedValues.contains(item.value)
        else
          item.value == state.config.currentValue
      )

    def renderList(state: ActivePopoverState, scrollActiveIntoView: Boolean): Unit = {
      state.listEl.innerHTML = ""
      val rawQuery    = state.searchInput.value.trimAllToEmpty
      val isSearching = rawQuery.nonEmpty

      if (state.config.minInputLength > 0 && rawQuery.length < state.config.minInputLength) {
        val promptDiv = dom.document.createElement("div").asInstanceOf[html.Element]
        promptDiv.className   = "fr-process-picker-empty"
        promptDiv.textContent = state.config.minInputMessage(state.config.minInputLength)
        state.listEl.appendChild(promptDiv)
        state.searchInput.removeAttribute("aria-activedescendant")
      } else if (state.filteredItems.isEmpty && state.isLoading) {
        val loadingDiv = dom.document.createElement("div").asInstanceOf[html.Element]
        loadingDiv.className   = "fr-process-picker-loading"
        loadingDiv.textContent = state.config.asyncSourceOpt.map(_.loadingMessage).getOrElse("Searching…")
        state.listEl.appendChild(loadingDiv)
        state.searchInput.removeAttribute("aria-activedescendant")
      } else if (state.filteredItems.isEmpty) {
        val emptyDiv = dom.document.createElement("div").asInstanceOf[html.Element]
        emptyDiv.className   = "fr-process-picker-empty"
        emptyDiv.textContent = state.config.emptyMessage
        state.listEl.appendChild(emptyDiv)
        state.searchInput.removeAttribute("aria-activedescendant")
      } else {
        var lastCategory = ""

        state.filteredItems.zipWithIndex.foreach { case (item, idx) =>
          if (! isSearching && ! item.isFreeEntry && item.categoryLabel.nonEmpty && item.categoryId != lastCategory) {
            lastCategory = item.categoryId
            val header = dom.document.createElement("div").asInstanceOf[html.Element]
            header.className   = "fr-process-picker-cat-header"
            header.textContent = item.categoryLabel
            state.listEl.appendChild(header)
          } else if (! isSearching && ! item.isFreeEntry && item.categoryLabel.isEmpty) {
            lastCategory = ""
          }

          val btn = dom.document.createElement("button").asInstanceOf[html.Button]
          btn.`type`   = "button"
          btn.id       = s"${state.listEl.id}-opt-$idx"
          btn.tabIndex = -1
          btn.setAttribute("role", "option")
          btn.setAttribute("data-item-index", idx.toString)

          val isSelected = isItemSelected(state, item)
          val isActive   = idx == state.activeIndex
          btn.setAttribute("aria-selected", isSelected.toString)
          btn.className =
            "fr-process-picker-item" +
              (if (isSelected)            " is-selected"        else "") +
              (if (isActive)              " is-active"          else "") +
              (if (item.hintOpt.nonEmpty) " has-hint"           else "") +
              (if (item.isFreeEntry)      " is-free-entry"      else "") +
              (if (item.cssClass.nonEmpty) s" ${item.cssClass}" else "")

          val checkSpan = dom.document.createElement("span").asInstanceOf[html.Element]
          checkSpan.className = "fr-process-picker-check"
          checkSpan.setAttribute("aria-hidden", "true")
          if (isSelected) {
            val checkIcon = dom.document.createElement("i").asInstanceOf[html.Element]
            checkIcon.className = "fa fa-check"
            checkSpan.appendChild(checkIcon)
          } else if (item.isFreeEntry) {
            val plusIcon = dom.document.createElement("i").asInstanceOf[html.Element]
            plusIcon.className = "fa fa-plus"
            checkSpan.appendChild(plusIcon)
          }
          btn.appendChild(checkSpan)

          val textCol = dom.document.createElement("span").asInstanceOf[html.Element]
          textCol.className = "fr-process-picker-item-text"

          val labelSpan = dom.document.createElement("span").asInstanceOf[html.Element]
          labelSpan.className = "fr-process-picker-item-label"
          if (item.isFreeEntry)
            labelSpan.textContent = item.label
          else
            appendHighlightedText(labelSpan, item.label, rawQuery)
          textCol.appendChild(labelSpan)

          item.hintOpt.filter(_.nonAllBlank).foreach { hint =>
            val hintSpan = dom.document.createElement("span").asInstanceOf[html.Element]
            hintSpan.className = "fr-process-picker-item-hint"
            appendHighlightedText(hintSpan, hint, rawQuery)
            textCol.appendChild(hintSpan)
          }

          btn.appendChild(textCol)

          item.badgeOpt.filter(_.nonAllBlank).foreach { badge =>
            if (! item.isFreeEntry) {
              val tokenSpan = dom.document.createElement("span").asInstanceOf[html.Element]
              tokenSpan.className = "fr-process-picker-item-token"
              appendHighlightedText(tokenSpan, badge, rawQuery)
              btn.appendChild(tokenSpan)
            }
          }

          btn.addEventListener("mousedown", (ev: dom.MouseEvent) => ev.preventDefault())
          btn.addEventListener(
            "mousemove",
            (_: dom.MouseEvent) => {
              if (state.activeIndex != idx) {
                state.activeIndex = idx
                updateActiveHighlight(state, scrollIntoView = false)
              }
            }
          )
          btn.addEventListener(
            "click",
            (ev: dom.MouseEvent) => {
              ev.stopPropagation()
              handleOptionChosen(state, item)
            }
          )

          state.listEl.appendChild(btn)
        }

        // Load-more footer button / loading indicator when paged server results have additional pages
        state.config.asyncSourceOpt.filter(_.servicePerformsSearch).foreach { async =>
          if (state.isLoading) {
            val loadingMore = dom.document.createElement("div").asInstanceOf[html.Element]
            loadingMore.className   = "fr-process-picker-loading"
            loadingMore.textContent = async.loadingMessage
            state.listEl.appendChild(loadingMore)
          } else if (! state.isLastPage) {
            val moreBtn = dom.document.createElement("button").asInstanceOf[html.Button]
            moreBtn.`type`      = "button"
            moreBtn.tabIndex    = -1
            moreBtn.className   = "fr-process-picker-load-more"
            moreBtn.textContent = async.loadMoreLabel
            moreBtn.addEventListener("mousedown", (ev: dom.MouseEvent) => ev.preventDefault())
            moreBtn.addEventListener(
              "click",
              (ev: dom.MouseEvent) => {
                ev.stopPropagation()
                triggerAsyncFetch(state, state.searchInput.value.trimAllToEmpty, state.currentPage + 1, append = true)
              }
            )
            state.listEl.appendChild(moreBtn)
          }
        }

        if (scrollActiveIntoView)
          updateActiveHighlight(state)
        else
          syncActiveDescendant(state)
      }
    }

    def syncActiveDescendant(state: ActivePopoverState): Unit =
      if (state.activeIndex >= 0 && state.activeIndex < state.filteredItems.size)
        state.searchInput.setAttribute("aria-activedescendant", s"${state.listEl.id}-opt-${state.activeIndex}")
      else
        state.searchInput.removeAttribute("aria-activedescendant")

    def updateActiveHighlight(state: ActivePopoverState, scrollIntoView: Boolean = true): Unit = {
      state.listEl.querySelectorAllT(".fr-process-picker-item").foreach { el =>
        val idx = el.attValueOpt("data-item-index").flatMap(_.toIntOption).getOrElse(-1)
        if (idx == state.activeIndex) {
          el.classList.add("is-active")
          if (scrollIntoView)
            el.asInstanceOf[js.Dynamic].scrollIntoView(js.Dynamic.literal(block = "nearest"))
        } else {
          el.classList.remove("is-active")
        }
      }
      syncActiveDescendant(state)
    }

    def positionPopover(state: ActivePopoverState): Unit = {
      val triggerRect = state.config.triggerBtn.getBoundingClientRect()
      val vw          = dom.window.innerWidth
      val vh          = dom.window.innerHeight

      val minWidth = math.max(state.config.minWidthPx, triggerRect.width)
      val width    = math.min(minWidth, vw - ViewportMarginPx * 2)
      state.popoverEl.style.width = s"${width}px"

      val popHeight  = state.popoverEl.offsetHeight.toDouble
      val spaceBelow = vh - triggerRect.bottom - TriggerGapPx - ViewportMarginPx
      val spaceAbove = triggerRect.top - TriggerGapPx - ViewportMarginPx

      val placeAbove = popHeight > spaceBelow && spaceAbove > spaceBelow
      val maxAvailH  = math.max(180.0, if (placeAbove) spaceAbove else spaceBelow)

      val headerH  = state.popoverEl.offsetHeight - state.listEl.offsetHeight
      val maxListH = math.max(110.0, math.min(280.0, maxAvailH - headerH))
      state.listEl.style.maxHeight = s"${maxListH}px"

      val finalPopHeight = state.popoverEl.offsetHeight.toDouble
      val top =
        if (placeAbove)
          math.max(ViewportMarginPx, triggerRect.top - finalPopHeight - TriggerGapPx)
        else
          math.min(vh - finalPopHeight - ViewportMarginPx, triggerRect.bottom + TriggerGapPx)

      val left =
        math.max(ViewportMarginPx, math.min(triggerRect.left, vw - width - ViewportMarginPx))

      state.popoverEl.style.position = "fixed"
      state.popoverEl.style.setProperty("inset", "auto")
      state.popoverEl.style.margin   = "0"
      state.popoverEl.style.top      = s"${top}px"
      state.popoverEl.style.left     = s"${left}px"
    }

    def closePopover(restoreFocus: Boolean): Unit =
      activeStateOpt.foreach { state =>
        cancelDebounce(state)
        activeStateOpt = None
        state.config.triggerBtn.setAttribute("aria-expanded", "false")
        state.config.triggerBtn.removeAttribute("aria-controls")
        state.config.triggerBtn.classList.remove("fr-process-action-trigger-open")
        state.config.triggerBtn.classList.remove("fr-select1-picker-trigger-open")

        // Remove the popover element before restoring focus rather than calling `hidePopover()` first: per the HTML
        // Popover spec, removing a showing popover exits the top layer cleanly without synchronously restoring focus
        // to whatever element happened to be focused when `showPopover()` was called (which could cause focus bounce
        // or a re-entrant `showPopover()` `InvalidStateError` if a `focusin` listener tries to open a popover).
        if (state.popoverEl.parentNode != null)
          state.popoverEl.parentNode.removeChild(state.popoverEl)

        if (restoreFocus && dom.document.contains(state.config.triggerBtn))
          state.config.triggerBtn.focus()
      }

    // Shared data-attribute names across static and databound searchable dropdown XBLs
    object Attrs {
      val DataPlaceholder        = "data-placeholder"
      val DataIsOpenSelection    = "data-is-open-selection"
      val DataIsMultiple         = "data-is-multiple"
      val DataUseFrChange        = "data-use-fr-change"
      val DataBoundValue         = "data-bound-value"
      val DataShowValue          = "data-show-value"
      val DataMinInputLength     = "data-min-input-length"
      val DataSearchPreset       = "data-search-preset"
      val DataSelectionFormat    = "data-selection-format"
      val DataItemset            = "data-itemset"
      val DataRawValues          = "data-raw-values"
      val DataServicePerforms    = "data-service-performs-search"
      val DataSelectedItems      = "data-selected-items"
      val DataSearchLabel        = "data-search-placeholder"
      val DataOpenSearchLabel    = "data-open-search-placeholder"
      val DataNoResultsLabel     = "data-no-results"
      val DataAllLabel           = "data-all-label"
      val DataLoadingLabel       = "data-loading-label"
      val DataLoadMoreLabel      = "data-load-more-label"
      val DataMinInputLabel      = "data-min-input-label"
      val DataClearLabel         = "data-clear-label"
    }

    case class PillEntry(
      value    : String,
      label    : String,
      badgeOpt : Option[String]
    )

    class PickerTriggerDom(
      val wrapper        : html.Element,
      val triggerElem    : html.Element,
      val labelSpanOpt   : Option[html.Element],
      val badgeSpanOpt   : Option[html.Element],
      val pillsSpanOpt   : Option[html.Element],
      val clearBtn       : html.Button
    )

    def buildPickerTriggerDom(
      isMultiple : Boolean,
      clearLabel : String,
      onToggle   : () => Unit,
      onClear    : () => Unit,
      onBackspace: () => Unit
    ): PickerTriggerDom =
      if (! isMultiple) {
        val wrapper = dom.document.createElement("span").asInstanceOf[html.Element]
        wrapper.className = "fr-select1-picker xforms-help-popover-control"

        val triggerBtn = dom.document.createElement("button").asInstanceOf[html.Button]
        triggerBtn.`type`    = "button"
        triggerBtn.className = "fr-select1-picker-trigger"
        triggerBtn.setAttribute("role", "combobox")
        triggerBtn.setAttribute("aria-haspopup", "listbox")
        triggerBtn.setAttribute("aria-expanded", "false")

        val labelSpan = dom.document.createElement("span").asInstanceOf[html.Element]
        labelSpan.className = "fr-select1-picker-trigger-label"

        val badgeSpan = dom.document.createElement("span").asInstanceOf[html.Element]
        badgeSpan.className = "fr-select1-picker-trigger-badge xforms-hidden"

        val clearBtn = dom.document.createElement("button").asInstanceOf[html.Button]
        clearBtn.`type`    = "button"
        clearBtn.className = "fr-select1-picker-clear xforms-hidden"
        clearBtn.setAttribute("aria-label", clearLabel)
        val clearIcon = dom.document.createElement("i").asInstanceOf[html.Element]
        clearIcon.className = "fa fa-fw fa-times"
        clearIcon.setAttribute("aria-hidden", "true")
        clearBtn.appendChild(clearIcon)

        val caretIcon = dom.document.createElement("i").asInstanceOf[html.Element]
        caretIcon.className = "fa fa-fw fa-chevron-down fr-select1-picker-caret"
        caretIcon.setAttribute("aria-hidden", "true")

        triggerBtn.appendChild(labelSpan)
        triggerBtn.appendChild(badgeSpan)
        triggerBtn.appendChild(caretIcon)

        wrapper.appendChild(triggerBtn)
        wrapper.appendChild(clearBtn)

        triggerBtn.addEventListener(
          "click",
          (ev: dom.MouseEvent) => {
            ev.preventDefault()
            ev.stopPropagation()
            onToggle()
          }
        )

        triggerBtn.addEventListener(
          "keydown",
          (ev: dom.KeyboardEvent) => {
            if (! PopoverSelectPicker.isOpenFor(triggerBtn) && Set("ArrowDown", "ArrowUp")(ev.key)) {
              ev.preventDefault()
              ev.stopPropagation()
              onToggle()
            }
          }
        )

        clearBtn.addEventListener(
          "click",
          (ev: dom.MouseEvent) => {
            ev.preventDefault()
            ev.stopPropagation()
            onClear()
          }
        )

        new PickerTriggerDom(
          wrapper      = wrapper,
          triggerElem  = triggerBtn,
          labelSpanOpt = Some(labelSpan),
          badgeSpanOpt = Some(badgeSpan),
          pillsSpanOpt = None,
          clearBtn     = clearBtn
        )
      } else {
        val wrapper = dom.document.createElement("span").asInstanceOf[html.Element]
        wrapper.className = "fr-select1-picker fr-select-picker-multi xforms-help-popover-control"

        // Use a `<div role="combobox" tabindex="0">` rather than `<button>` so nested pill-remove and clear
        // `<button>` elements are valid HTML and keyboard-focusable.
        val multiBox = dom.document.createElement("div").asInstanceOf[html.Element]
        multiBox.className = "fr-select-picker-box"
        multiBox.tabIndex  = 0
        multiBox.setAttribute("role", "combobox")
        multiBox.setAttribute("aria-haspopup", "listbox")
        multiBox.setAttribute("aria-expanded", "false")

        val pillsSpan = dom.document.createElement("span").asInstanceOf[html.Element]
        pillsSpan.className = "fr-select-picker-pills"

        val actionsSpan = dom.document.createElement("span").asInstanceOf[html.Element]
        actionsSpan.className = "fr-select-picker-actions"

        val clearBtn = dom.document.createElement("button").asInstanceOf[html.Button]
        clearBtn.`type`    = "button"
        clearBtn.className = "fr-select1-picker-clear xforms-hidden"
        clearBtn.setAttribute("aria-label", clearLabel)
        val clearIcon = dom.document.createElement("i").asInstanceOf[html.Element]
        clearIcon.className = "fa fa-fw fa-times"
        clearIcon.setAttribute("aria-hidden", "true")
        clearBtn.appendChild(clearIcon)

        val caretIcon = dom.document.createElement("i").asInstanceOf[html.Element]
        caretIcon.className = "fa fa-fw fa-chevron-down fr-select1-picker-caret"
        caretIcon.setAttribute("aria-hidden", "true")

        actionsSpan.appendChild(clearBtn)
        actionsSpan.appendChild(caretIcon)

        multiBox.appendChild(pillsSpan)
        multiBox.appendChild(actionsSpan)
        wrapper.appendChild(multiBox)

        multiBox.addEventListener(
          "click",
          (ev: dom.MouseEvent) => {
            val clickedRemoveOrClear =
              ev.targetOpt.collect { case el: dom.Element => el }
                .exists(el => el.closestOpt(".fr-pill-remove, .fr-select1-picker-clear").isDefined)
            if (! clickedRemoveOrClear) {
              ev.preventDefault()
              ev.stopPropagation()
              onToggle()
            }
          }
        )

        multiBox.addEventListener(
          "keydown",
          (ev: dom.KeyboardEvent) => {
            val onInnerButton =
              ev.targetOpt.collect { case el: dom.Element => el }
                .exists(el => el != multiBox && el.tagName.equalsIgnoreCase("BUTTON"))
            if (! onInnerButton) {
              ev.key match {
                case "ArrowDown" | "ArrowUp" | "Enter" | " " if ! PopoverSelectPicker.isOpenFor(multiBox) =>
                  ev.preventDefault()
                  ev.stopPropagation()
                  onToggle()
                case "Backspace" =>
                  ev.preventDefault()
                  ev.stopPropagation()
                  onBackspace()
                case _ =>
              }
            }
          }
        )

        clearBtn.addEventListener(
          "click",
          (ev: dom.MouseEvent) => {
            ev.preventDefault()
            ev.stopPropagation()
            onClear()
          }
        )

        new PickerTriggerDom(
          wrapper      = wrapper,
          triggerElem  = multiBox,
          labelSpanOpt = None,
          badgeSpanOpt = None,
          pillsSpanOpt = Some(pillsSpan),
          clearBtn     = clearBtn
        )
      }

    def installFocusOutPopoverGuard(containerElem: html.Element, triggerElem: html.Element): dom.Event => Unit = {
      val handler: dom.Event => Unit = { (ev: dom.Event) =>
        val focusEv = ev.asInstanceOf[dom.FocusEvent]
        val related = Option(focusEv.relatedTarget).collect { case n: dom.Node => n }
        if (PopoverSelectPicker.isOpenFor(triggerElem) && related.forall(PopoverSelectPicker.isEventInsideOpenPopover))
          ev.stopPropagation()
      }
      containerElem.addEventListener("focusout", handler)
      handler
    }

    // The label of the control points to the native select, so a click on the label clicks the native select. Cancel that
    // click, as Chrome 159 then opens the list of the native select, even if it is hidden, and focus the trigger instead.
    def hideNativeSelect(select: html.Select, triggerElem: html.Element): Unit = {
      select.classList.add("fr-picker-native-select-hidden")
      select.tabIndex = -1
      select.onclick  = (event: dom.MouseEvent) => {
        event.preventDefault()
        triggerElem.focus()
      }
    }

    def syncTriggerAriaAttributes(containerElem: html.Element, triggerElem: html.Element): Unit = {
      val LhhaSelectorAriaAttrs = List(
        ".xforms-label"              -> "aria-labelledby",
        ".xforms-help, .xforms-hint" -> "aria-describedby"
      )
      LhhaSelectorAriaAttrs.foreach { case (selector, ariaAttr) =>
        val lhhaElems = containerElem.querySelectorAllT(selector).toList
        if (lhhaElems.nonEmpty) {
          val lhhaIds = lhhaElems.map(DomSupport.generateIdIfNeeded).mkString(" ")
          triggerElem.setAttribute(ariaAttr, lhhaIds)
        }
      }
    }

    def setClassPresent(el: html.Element, token: String, present: Boolean): Unit =
      if (present) el.classList.add(token) else el.classList.remove(token)

    def renderMultiPills(
      domRefs         : PickerTriggerDom,
      entries         : List[PillEntry],
      placeholderText : String,
      readonly        : Boolean,
      showValue       : Boolean,
      clearLabel      : String,
      onRemoveValue   : String => Unit
    ): Unit =
      domRefs.pillsSpanOpt.foreach { pillsSpan =>
        setClassPresent(domRefs.wrapper, "is-readonly", readonly)
        domRefs.triggerElem.tabIndex = if (readonly) -1 else 0
        domRefs.triggerElem.setAttribute("aria-disabled", readonly.toString)

        pillsSpan.innerHTML = ""
        if (entries.isEmpty) {
          domRefs.triggerElem.classList.add("is-placeholder")
          val phSpan = dom.document.createElement("span").asInstanceOf[html.Element]
          phSpan.className   = "fr-select-picker-placeholder"
          phSpan.textContent = placeholderText
          pillsSpan.appendChild(phSpan)
          domRefs.clearBtn.classList.add("xforms-hidden")
          domRefs.wrapper.classList.remove("has-clear")
        } else {
          domRefs.triggerElem.classList.remove("is-placeholder")
          entries.foreach { entry =>
            val pill = dom.document.createElement("span").asInstanceOf[html.Element]
            pill.className = "fr-pill"

            val lbl = dom.document.createElement("span").asInstanceOf[html.Element]
            lbl.className   = "fr-pill-label"
            lbl.textContent = entry.label
            pill.appendChild(lbl)

            entry.badgeOpt.filter(_ => showValue).foreach { badge =>
              val bSpan = dom.document.createElement("span").asInstanceOf[html.Element]
              bSpan.className   = "fr-select1-picker-trigger-badge"
              bSpan.textContent = badge
              pill.appendChild(bSpan)
            }

            if (! readonly) {
              val rmBtn = dom.document.createElement("button").asInstanceOf[html.Button]
              rmBtn.`type`      = "button"
              rmBtn.className   = "fr-pill-remove"
              rmBtn.textContent = "\u00d7"
              rmBtn.setAttribute("aria-label", s"$clearLabel ${entry.label}")
              rmBtn.addEventListener(
                "click",
                (ev: dom.MouseEvent) => {
                  ev.preventDefault()
                  ev.stopPropagation()
                  onRemoveValue(entry.value)
                }
              )
              pill.appendChild(rmBtn)
            }

            pillsSpan.appendChild(pill)
          }

          val canClear = ! readonly
          setClassPresent(domRefs.clearBtn, "xforms-hidden", ! canClear)
          setClassPresent(domRefs.wrapper, "has-clear", canClear)
        }
      }

    def formatMinInputMessage(templateOpt: Option[String], n: Int): String =
      templateOpt.filter(_.nonAllBlank) match {
        case Some(tpl) if tpl.contains("{0}") => tpl.replace("{0}", n.toString)
        case Some(tpl)                        => tpl
        case None                             => s"Please enter $n or more characters"
      }

    def unescapeItemsetHtml(s: String): String =
      s.replace("&lt;", "<")
       .replace("&gt;", ">")
       .replace("&quot;", "\"")
       .replace("&apos;", "'")
       .replace("&#39;", "'")
       .replace("&amp;", "&")

    def countryKeywordsFor(isCountry: Boolean, codeOrVal: String, label: String): String =
      if (! isCountry) {
        ""
      } else {
        val codeUpper = codeOrVal.toUpperCase
        val aliases   = SelectSearchSupport.aliasesForCountryCode(codeUpper)
        val callCode  = SelectSearchSupport.callingCodeForLabel(label).toList
        (codeUpper.toLowerCase :: aliases ::: callCode).mkString(" ")
      }

    // Companion for static single & multiple searchable dropdowns:
    // `fr|dropdown-select1-search`, `fr|open-select1-search`, `fr|dropdown-select-search`
    class StaticSelectSearchCompanion(containerElem: html.Element) extends XBLCompanion {

      private var domRefsOpt                    : Option[PickerTriggerDom]                 = None
      private var mutationObservers             : List[MutationObserver]                   = Nil
      private var onXFormsSelectValueChangeOpt  : Option[ValueChangeInternalEvent => Unit] = None
      private var focusOutHandlerOpt            : Option[dom.Event => Unit]                = None
      private var optimisticMultiTokensOpt      : Option[List[String]]                     = None

      private def querySelectControlElemOpt: Option[html.Element] =
        containerElem.querySelectorOpt(".xforms-select1, .xforms-select")

      private def queryDataElemOpt: Option[html.Element] =
        containerElem.querySelectorOpt(".fr-select1-picker-data").orElse(querySelectControlElemOpt)

      private def queryNativeSelectOpt: Option[html.Select] =
        containerElem.querySelectorOpt("select").map(_.asInstanceOf[html.Select])

      private def isMultiple: Boolean =
        querySelectControlElemOpt.flatMap(_.attValueOpt(Attrs.DataIsMultiple)).contains("true")

      private def isOpenSelection: Boolean =
        queryDataElemOpt.flatMap(_.attValueOpt(Attrs.DataIsOpenSelection))
          .orElse(querySelectControlElemOpt.flatMap(_.attValueOpt(Attrs.DataIsOpenSelection)))
          .contains("true")

      private def useFrChange: Boolean =
        queryDataElemOpt.flatMap(_.attValueOpt(Attrs.DataUseFrChange))
          .orElse(querySelectControlElemOpt.flatMap(_.attValueOpt(Attrs.DataUseFrChange)))
          .contains("true")

      private def isShowValue: Boolean =
        querySelectControlElemOpt.flatMap(_.attValueOpt(Attrs.DataShowValue)).contains("true")

      private def minInputLength: Int =
        querySelectControlElemOpt.flatMap(_.attValueOpt(Attrs.DataMinInputLength)).flatMap(_.trimAllToOpt).flatMap(_.toIntOption).getOrElse(0)

      private def isCountryPreset: Boolean =
        querySelectControlElemOpt.flatMap(_.attValueOpt(Attrs.DataSearchPreset)).contains("country") ||
          containerElem.closestOpt(".xbl-fr-country, .xbl-fr-phone").isDefined

      private def isPhoneFormat: Boolean =
        querySelectControlElemOpt.flatMap(_.attValueOpt(Attrs.DataSelectionFormat)).contains("phone") ||
          containerElem.closestOpt(".xbl-fr-phone").isDefined

      private def isReadonly: Boolean =
        containerElem.hasClass("xforms-readonly") ||
          querySelectControlElemOpt.exists(_.hasClass("xforms-readonly")) ||
          queryNativeSelectOpt.exists(_.disabled)

      private def placeholderText: String =
        querySelectControlElemOpt.flatMap(_.attValueOpt(Attrs.DataPlaceholder)).getOrElse("")

      private def clearLabel: String =
        queryDataElemOpt.flatMap(_.attValueOpt(Attrs.DataClearLabel)).filter(_.nonAllBlank).getOrElse("Clear")

      override def init(): Unit = {
        val isStaticReadonly = containerElem.querySelector(".xforms-static") != null
        if (! isStaticReadonly) {
          for {
            selectElem <- querySelectControlElemOpt
            select     <- queryNativeSelectOpt
          } {
            val multi = isMultiple
            val refs = buildPickerTriggerDom(
              isMultiple  = multi,
              clearLabel  = clearLabel,
              onToggle    = () => {
                if (! isReadonly) {
                  domRefsOpt.foreach { r =>
                    if (PopoverSelectPicker.isOpenFor(r.triggerElem))
                      PopoverSelectPicker.close(restoreFocus = true)
                    else
                      openPickerForControl()
                  }
                }
              },
              onClear     = () => {
                if (! isReadonly) {
                  clearSelection()
                  domRefsOpt.foreach(_.triggerElem.focus())
                }
              },
              onBackspace = () => {
                if (! isReadonly && multi)
                  removeLastMultiSelection()
              }
            )

            hideNativeSelect(select, refs.triggerElem)
            select.parentNode.insertBefore(refs.wrapper, select.nextSibling)
            domRefsOpt         = Some(refs)
            focusOutHandlerOpt = Some(installFocusOutPopoverGuard(containerElem, refs.triggerElem))

            syncTriggerAriaAttributes(containerElem, refs.triggerElem)
            syncTriggerDisplay()

            val listener: ValueChangeInternalEvent => Unit = { ev =>
              if (containerElem.contains(ev.control)) {
                optimisticMultiTokensOpt = None
                syncTriggerDisplay()
              }
            }
            onXFormsSelectValueChangeOpt = Some(listener)
            XFormsUiEvents.afterValueChangeCB.add(listener)

            List(Attrs.DataPlaceholder, Attrs.DataShowValue, Attrs.DataIsOpenSelection, "class").foreach { attr =>
              mutationObservers = DomSupport.onAttributeChange(selectElem, attr, () => onAttributesMutated()) :: mutationObservers
            }
            queryDataElemOpt.foreach { dataElem =>
              List(Attrs.DataItemset, Attrs.DataRawValues, Attrs.DataBoundValue, Attrs.DataIsOpenSelection).foreach { attr =>
                mutationObservers = DomSupport.onAttributeChange(dataElem, attr, () => {
                  optimisticMultiTokensOpt = None
                  onAttributesMutated()
                }) :: mutationObservers
              }
            }
            mutationObservers = DomSupport.onAttributeChange(containerElem, "class", () => syncTriggerDisplay()) :: mutationObservers
          }
        }
      }

      private def onAttributesMutated(): Unit = {
        domRefsOpt.foreach { r =>
          if (PopoverSelectPicker.isOpenFor(r.triggerElem)) {
            val (_, items, _) = readCategoriesAndItems()
            val openSel       = isOpenSelection
            val updatedItems  =
              if (isMultiple && openSel) {
                val knownVals = items.map(_.value).toSet
                val extraOpen = queryNativeSelectOpt.toList.flatMap(currentMultiSelectedTokens).filterNot(knownVals.contains).map { tok =>
                  Item(value = tok, label = OpenSelectSupport.decodeToken(tok))
                }
                items ++ extraOpen
              } else {
                items
              }
            PopoverSelectPicker.updateStaticItemsFor(r.triggerElem, updatedItems, openSel)
          }
        }
        syncTriggerDisplay()
      }

      override def destroy(): Unit = {
        domRefsOpt.foreach { r =>
          if (PopoverSelectPicker.isOpenFor(r.triggerElem))
            PopoverSelectPicker.close(restoreFocus = false)
        }
        focusOutHandlerOpt.foreach(h => containerElem.removeEventListener("focusout", h))
        focusOutHandlerOpt = None
        onXFormsSelectValueChangeOpt.foreach(XFormsUiEvents.afterValueChangeCB.remove)
        onXFormsSelectValueChangeOpt = None
        mutationObservers.foreach(_.disconnect())
        mutationObservers = Nil
        domRefsOpt.foreach { r =>
          if (r.wrapper.parentNode != null)
            r.wrapper.parentNode.removeChild(r.wrapper)
        }
        domRefsOpt = None
        optimisticMultiTokensOpt = None
      }

      override def xformsFocus(): Unit =
        domRefsOpt.foreach(_.triggerElem.focus())

      override def xformsUpdateReadonly(readonly: Boolean): Unit = {
        queryNativeSelectOpt.foreach(_.disabled = readonly)
        syncTriggerDisplay()
      }

      private def findPlaceholderOptionValue(select: html.Select): Option[String] =
        if (isMultiple)
          None
        else
          Option(select.options)
            .filter(_.length > 0)
            .map(_(0))
            .filter(_.text.isEmpty)
            .map(_.value)

      private def readCategoriesAndItems(): (List[Category], List[Item], Option[String]) =
        (queryDataElemOpt, queryNativeSelectOpt) match {
          case (Some(dataElem), Some(select)) =>
            val placeholderValOpt = findPlaceholderOptionValue(select)
            val showValue         = isShowValue
            val isCountry         = isCountryPreset
            val rawValuesList     =
              if (showValue)
                dataElem.attValueOpt(Attrs.DataRawValues).filter(_.nonAllBlank).flatMap { jsonStr =>
                  scala.util.Try(js.JSON.parse(jsonStr).asInstanceOf[js.Array[String]].toList).toOption
                }.getOrElse(Nil)
              else
                Nil

            val categoriesBuf = mutable.ListBuffer.empty[Category]
            val itemsBuf      = mutable.ListBuffer.empty[Item]
            var rawIdx        = 0

            def nextRawValueOpt(fallbackVal: String, isPlaceholder: Boolean): Option[String] =
              if (isPlaceholder) {
                if (rawIdx < rawValuesList.size && rawValuesList(rawIdx).isEmpty)
                  rawIdx += 1
                None
              } else if (showValue) {
                val v = rawValuesList.lift(rawIdx).getOrElse(fallbackVal)
                rawIdx += 1
                v.trimAllToOpt
              } else {
                None
              }

            dataElem.attValueOpt(Attrs.DataItemset).filter(_.nonAllBlank).flatMap { jsonStr =>
              scala.util.Try(js.JSON.parse(jsonStr).asInstanceOf[js.Array[js.Dynamic]]).toOption
            } match {
              case Some(jsonArr) =>
                def visitNodes(nodes: js.Array[js.Dynamic], catId: String, catLabel: String): Unit =
                  nodes.foreach { node =>
                    val label    = unescapeItemsetHtml(node.label.asInstanceOf[js.UndefOr[String]].getOrElse(""))
                    val children = node.children.asInstanceOf[js.UndefOr[js.Array[js.Dynamic]]].toOption
                    val valOpt   = node.value.asInstanceOf[js.UndefOr[String]].toOption
                    if (children.exists(_.nonEmpty) && valOpt.isEmpty) {
                      val cid = s"cat-${categoriesBuf.size}"
                      val short =
                        if (label.length <= 32) label
                        else label.take(30).trim + "…"
                      categoriesBuf += Category(id = cid, shortLabel = short, fullLabel = label)
                      visitNodes(children.get, cid, label)
                    } else if (valOpt.isDefined) {
                      val value         = valOpt.getOrElse("")
                      val isPlaceholder = placeholderValOpt.contains(value) && label.isEmpty
                      val rawCodeOpt    = nextRawValueOpt(value, isPlaceholder)
                      if (! isPlaceholder && (label.nonEmpty || value.nonEmpty)) {
                        val hintOpt = node.hint.asInstanceOf[js.UndefOr[String]].toOption.map(unescapeItemsetHtml).flatMap(_.trimAllToOpt)
                        val cssCls  =
                          node.attributes.asInstanceOf[js.UndefOr[js.Dynamic]].toOption
                            .flatMap(a => a.selectDynamic("class").asInstanceOf[js.UndefOr[String]].toOption)
                            .getOrElse("")
                        itemsBuf += Item(
                          value         = value,
                          label         = label,
                          badgeOpt      = rawCodeOpt,
                          hintOpt       = hintOpt,
                          categoryId    = catId,
                          categoryLabel = catLabel,
                          extraKeywords = countryKeywordsFor(isCountry, rawCodeOpt.getOrElse(value), label),
                          cssClass      = cssCls
                        )
                      }
                    }
                  }

                visitNodes(jsonArr, "", "")

              case None =>
                var optIdx = 0
                while (optIdx < select.children.length) {
                  val child = select.children(optIdx)
                  if (child.tagName.equalsIgnoreCase("OPTGROUP")) {
                    val grpLabel = Option(child.getAttribute("label")).getOrElse("")
                    val cid      = s"cat-${categoriesBuf.size}"
                    val short    = if (grpLabel.length <= 32) grpLabel else grpLabel.take(30).trim + "…"
                    categoriesBuf += Category(id = cid, shortLabel = short, fullLabel = grpLabel)
                    var cIdx = 0
                    while (cIdx < child.children.length) {
                      val opt           = child.children(cIdx).asInstanceOf[html.Option]
                      val isPlaceholder = placeholderValOpt.contains(opt.value) && opt.text.isEmpty
                      val rawCodeOpt    = nextRawValueOpt(opt.value, isPlaceholder)
                      if (! isPlaceholder && (opt.text.nonEmpty || opt.value.nonEmpty)) {
                        itemsBuf += Item(
                          value         = opt.value,
                          label         = opt.text,
                          badgeOpt      = rawCodeOpt,
                          categoryId    = cid,
                          categoryLabel = grpLabel,
                          extraKeywords = countryKeywordsFor(isCountry, rawCodeOpt.getOrElse(opt.value), opt.text),
                          cssClass      = opt.className
                        )
                      }
                      cIdx += 1
                    }
                  } else if (child.tagName.equalsIgnoreCase("OPTION")) {
                    val opt           = child.asInstanceOf[html.Option]
                    val isPlaceholder = placeholderValOpt.contains(opt.value) && opt.text.isEmpty
                    val rawCodeOpt    = nextRawValueOpt(opt.value, isPlaceholder)
                    if (! isPlaceholder && (opt.text.nonEmpty || opt.value.nonEmpty)) {
                      itemsBuf += Item(
                        value         = opt.value,
                        label         = opt.text,
                        badgeOpt      = rawCodeOpt,
                        extraKeywords = countryKeywordsFor(isCountry, rawCodeOpt.getOrElse(opt.value), opt.text),
                        cssClass      = opt.className
                      )
                    }
                  }
                  optIdx += 1
                }
            }

            (categoriesBuf.toList, itemsBuf.toList, placeholderValOpt)

          case _ =>
            (Nil, Nil, None)
        }

      private def currentMultiSelectedTokens(select: html.Select): List[String] =
        optimisticMultiTokensOpt.getOrElse {
          if (useFrChange) {
            queryDataElemOpt
              .flatMap(_.attValueOpt(Attrs.DataBoundValue))
              .map(_.splitTo[List]().distinct)
              .getOrElse(Nil)
          } else {
            (0 until select.options.length)
              .iterator
              .map(select.options(_))
              .filter(_.selected)
              .map(_.value)
              .filter(_.nonEmpty)
              .toList
          }
        }

      private def syncTriggerDisplay(): Unit =
        for {
          refs   <- domRefsOpt
          select <- queryNativeSelectOpt
        } {
          PopoverSelectPicker.syncTriggerRequiredAndInvalid(containerElem, refs.triggerElem)

          val (_, items, placeholderValOpt) = readCategoriesAndItems()
          val ro                            = isReadonly
          val ph                            = placeholderText
          val showVal                       = isShowValue

          if (isMultiple) {
            val itemByVal = items.map(i => i.value -> i).toMap
            val tokens    = currentMultiSelectedTokens(select)
            val entries   = tokens.map { token =>
              itemByVal.get(token) match {
                case Some(item) => PillEntry(value = token, label = item.label, badgeOpt = item.badgeOpt)
                case None       => PillEntry(value = token, label = OpenSelectSupport.decodeToken(token), badgeOpt = None)
              }
            }
            renderMultiPills(
              domRefs         = refs,
              entries         = entries,
              placeholderText = ph,
              readonly        = ro,
              showValue       = showVal,
              clearLabel      = clearLabel,
              onRemoveValue   = removeMultiToken
            )
            PopoverSelectPicker.repositionIfOpenFor(refs.triggerElem)
          } else {
            val triggerBtn = refs.triggerElem.asInstanceOf[html.Button]
            for {
              labelSpan <- refs.labelSpanOpt
              badgeSpan <- refs.badgeSpanOpt
            } {
              val currentVal            = Option(select.value).getOrElse("")
              val isPlaceholderSelected =
                placeholderValOpt.contains(currentVal) ||
                  (currentVal.isEmpty && ! items.exists(i => i.value.isEmpty && i.label.nonEmpty))
              val selectedItemOpt       = if (isPlaceholderSelected) None else items.find(_.value == currentVal)

              setClassPresent(refs.wrapper, "is-readonly", ro)
              triggerBtn.disabled = ro

              selectedItemOpt match {
                case Some(item) =>
                  triggerBtn.classList.remove("is-placeholder")
                  labelSpan.textContent =
                    if (isPhoneFormat)
                      SelectSearchSupport.formatPhoneCountryLabel(item.label)
                    else
                      item.label

                  item.badgeOpt.filter(_ => showVal && ! isPhoneFormat) match {
                    case Some(code) =>
                      badgeSpan.textContent = code
                      badgeSpan.classList.remove("xforms-hidden")
                    case None =>
                      badgeSpan.textContent = ""
                      badgeSpan.classList.add("xforms-hidden")
                  }

                  val canClear = ! ro && ph.nonEmpty
                  setClassPresent(refs.clearBtn, "xforms-hidden", ! canClear)
                  setClassPresent(refs.wrapper, "has-clear", canClear)

                case None =>
                  val fallbackDomText =
                    if (! isPlaceholderSelected && select.selectedIndex >= 0 && select.selectedIndex < select.options.length)
                      Option(select.options(select.selectedIndex).text).filter(_.nonEmpty)
                    else
                      None

                  fallbackDomText match {
                    case Some(txt) =>
                      triggerBtn.classList.remove("is-placeholder")
                      labelSpan.textContent = if (isPhoneFormat) SelectSearchSupport.formatPhoneCountryLabel(txt) else txt
                      badgeSpan.textContent = ""
                      badgeSpan.classList.add("xforms-hidden")
                      val canClear = ! ro && ph.nonEmpty
                      setClassPresent(refs.clearBtn, "xforms-hidden", ! canClear)
                      setClassPresent(refs.wrapper, "has-clear", canClear)

                    case None =>
                      triggerBtn.classList.add("is-placeholder")
                      labelSpan.textContent = ph
                      badgeSpan.textContent = ""
                      badgeSpan.classList.add("xforms-hidden")
                      refs.clearBtn.classList.add("xforms-hidden")
                      refs.wrapper.classList.remove("has-clear")
                  }
              }
            }
          }
        }

      private def openPickerForControl(): Unit =
        for {
          dataElem <- queryDataElemOpt
          refs     <- domRefsOpt
          select   <- queryNativeSelectOpt
        } {
          val (categories, items, placeholderValOpt) = readCategoriesAndItems()
          val multi                                  = isMultiple
          val openSel                                = isOpenSelection

          val currentVal =
            if (multi || placeholderValOpt.contains(select.value)) "" else Option(select.value).getOrElse("")
          val currentSet =
            if (multi) currentMultiSelectedTokens(select).toSet else Set.empty[String]

          val hostContainer =
            containerElem.closestOpt("dialog.xforms-dialog, .xforms-dialog").getOrElse(containerElem)

          val searchPlaceholder =
            (if (openSel) dataElem.attValueOpt(Attrs.DataOpenSearchLabel) else None)
              .filter(_.nonAllBlank)
              .orElse(dataElem.attValueOpt(Attrs.DataSearchLabel).filter(_.nonAllBlank))
              .getOrElse(if (openSel) "Search or type a custom value…" else "Search…")

          val emptyMessage =
            dataElem.attValueOpt(Attrs.DataNoResultsLabel).filter(_.nonAllBlank).getOrElse("No matching choices")
          val allLabel =
            dataElem.attValueOpt(Attrs.DataAllLabel).filter(_.nonAllBlank).getOrElse("All")
          val minInputTplOpt =
            dataElem.attValueOpt(Attrs.DataMinInputLabel)

          // For open multi-select, include any existing custom open tokens in the picker list so the user can see and uncheck them
          val itemsWithOpenTokens =
            if (multi && openSel) {
              val knownVals = items.map(_.value).toSet
              val extraOpen = currentMultiSelectedTokens(select).filterNot(knownVals.contains).map { tok =>
                Item(value = tok, label = OpenSelectSupport.decodeToken(tok))
              }
              items ++ extraOpen
            } else {
              items
            }

          val minWidth =
            if (isPhoneFormat) 280.0
            else if (categories.size >= 3) 400.0
            else if (categories.size >= 2 || itemsWithOpenTokens.exists(i => i.hintOpt.nonEmpty || i.badgeOpt.nonEmpty)) 340.0
            else if (openSel) 260.0
            else 240.0

          PopoverSelectPicker.open(
            Config(
              triggerBtn         = refs.triggerElem,
              hostContainer      = hostContainer,
              currentValue       = currentVal,
              selectedValues     = currentSet,
              isMultiple         = multi,
              searchPlaceholder  = searchPlaceholder,
              emptyMessage       = emptyMessage,
              allLabel           = allLabel,
              clearLabel         = clearLabel,
              minInputLength     = minInputLength,
              minInputMessage    = n => formatMinInputMessage(minInputTplOpt, n),
              categories         = categories,
              items              = itemsWithOpenTokens,
              allowOpenSelection = openSel,
              minWidthPx         = minWidth,
              extraPopoverClass  = if (isPhoneFormat) "fr-phone-dropdown" else "",
              onSelect           = commitItemSelection
            )
          )
        }

      private def commitMultiTokens(select: html.Select, newTokens: List[String]): Unit = {
        val distinctTokens = newTokens.filter(_.nonEmpty).distinct
        if (useFrChange) {
          optimisticMultiTokensOpt = Some(distinctTokens)
          syncTriggerDisplay()
          AjaxClient.fireEvent(
            AjaxEvent(
              eventName  = "fr-change",
              targetId   = containerElem.id,
              properties = Map("fr-value" -> distinctTokens.mkString(" "))
            )
          )
        } else {
          val targetSet = distinctTokens.toSet
          var i = 0
          while (i < select.options.length) {
            val opt = select.options(i)
            opt.selected = targetSet.contains(opt.value)
            i += 1
          }
          syncTriggerDisplay()
          DomSupport.dispatchChange(select)
        }
      }

      private def removeMultiToken(token: String): Unit =
        queryNativeSelectOpt.foreach { select =>
          val updated = currentMultiSelectedTokens(select).filterNot(_ == token)
          commitMultiTokens(select, updated)
          activeStateOpt.filter(s => domRefsOpt.exists(_.triggerElem == s.config.triggerBtn)).foreach { state =>
            state.selectedValues = updated.toSet
            renderList(state, scrollActiveIntoView = false)
            positionPopover(state)
          }
        }

      private def removeLastMultiSelection(): Unit =
        queryNativeSelectOpt.foreach { select =>
          val current = currentMultiSelectedTokens(select)
          if (current.nonEmpty)
            removeMultiToken(current.last)
        }

      private def commitItemSelection(item: Item): Unit =
        for (select <- queryNativeSelectOpt) {
          if (isMultiple) {
            val current = currentMultiSelectedTokens(select)
            val updated =
              if (item.isFreeEntry) {
                val encoded = OpenSelectSupport.encodeToken(item.value).getOrElse(item.value)
                if (current.contains(encoded)) current else current :+ encoded
              } else {
                if (current.contains(item.value)) current.filterNot(_ == item.value) else current :+ item.value
              }
            commitMultiTokens(select, updated)
          } else if ((item.isFreeEntry && isOpenSelection) || useFrChange) {
            domRefsOpt.foreach { refs =>
              refs.labelSpanOpt.foreach(_.textContent = item.label)
              refs.triggerElem.classList.remove("is-placeholder")
            }
            AjaxClient.fireEvent(
              AjaxEvent(
                eventName  = "fr-change",
                targetId   = containerElem.id,
                properties = Map("fr-value" -> item.value)
              )
            )
          } else {
            select.value = item.value
            syncTriggerDisplay()
            DomSupport.dispatchChange(select)
          }
        }

      private def clearSelection(): Unit =
        for (select <- queryNativeSelectOpt) {
          if (isMultiple) {
            commitMultiTokens(select, Nil)
            activeStateOpt.filter(s => domRefsOpt.exists(_.triggerElem == s.config.triggerBtn)).foreach { state =>
              state.selectedValues = Set.empty
              renderList(state, scrollActiveIntoView = false)
            }
          } else if (isOpenSelection || useFrChange) {
            findPlaceholderOptionValue(select).foreach(select.value = _)
            syncTriggerDisplay()
            AjaxClient.fireEvent(
              AjaxEvent(
                eventName  = "fr-change",
                targetId   = containerElem.id,
                properties = Map("fr-value" -> "")
              )
            )
          } else {
            findPlaceholderOptionValue(select).foreach { phVal =>
              select.value = phVal
              syncTriggerDisplay()
              DomSupport.dispatchChange(select)
            }
          }
        }
    }

    // Companion for service-backed single & multiple searchable dropdowns:
    // `fr|databound-select1-search`, `fr|databound-select-search`
    class DataboundSelectSearchCompanion(containerElem: html.Element) extends XBLCompanion {

      private var domRefsOpt             : Option[PickerTriggerDom]                                = None
      private var mutationObservers      : List[MutationObserver]                                  = Nil
      private var focusOutHandlerOpt     : Option[dom.Event => Unit]                               = None
      private var selectedEntries        : List[PillEntry]                                         = Nil
      private val pendingSearchCallbacks : mutable.Queue[(List[Item], Boolean) => Unit]            = new mutable.Queue()

      private def queryDataElemOpt: Option[html.Element] =
        containerElem.querySelectorOpt(s":scope > [${Attrs.DataPlaceholder}], [${Attrs.DataSelectedItems}]")

      private def queryAnchorSelectOpt: Option[html.Select] =
        containerElem.querySelectorOpt("select").map(_.asInstanceOf[html.Select])

      private def isMultiple: Boolean =
        queryDataElemOpt.flatMap(_.attValueOpt(Attrs.DataIsMultiple)).contains("true")

      private def isOpenSelection: Boolean =
        queryDataElemOpt.flatMap(_.attValueOpt(Attrs.DataIsOpenSelection)).contains("true")

      private def servicePerformsSearch: Boolean =
        queryDataElemOpt.flatMap(_.attValueOpt(Attrs.DataServicePerforms)).contains("true")

      private def isShowValue: Boolean =
        queryDataElemOpt.flatMap(_.attValueOpt(Attrs.DataShowValue)).contains("true")

      private def minInputLength: Int =
        queryDataElemOpt.flatMap(_.attValueOpt(Attrs.DataMinInputLength)).flatMap(_.trimAllToOpt).flatMap(_.toIntOption).getOrElse(0)

      private def placeholderText: String =
        queryDataElemOpt.flatMap(_.attValueOpt(Attrs.DataPlaceholder)).getOrElse("")

      private def clearLabel: String =
        queryDataElemOpt.flatMap(_.attValueOpt(Attrs.DataClearLabel)).filter(_.nonAllBlank).getOrElse("Clear")

      private def isReadonly: Boolean =
        isMarkedReadonly ||
          containerElem.hasClass("xforms-readonly") ||
          queryAnchorSelectOpt.exists(_.disabled)

      override def init(): Unit = {
        val isStaticReadonly = containerElem.querySelector(".xforms-static") != null
        if (! isStaticReadonly) {
          for {
            dataElem <- queryDataElemOpt
            if ! dataElem.hasClass("xforms-disabled")
            anchor   <- queryAnchorSelectOpt
          } {
            if (isMarkedReadonly)
              anchor.disabled = true

            val multi = isMultiple
            val refs = buildPickerTriggerDom(
              isMultiple  = multi,
              clearLabel  = clearLabel,
              onToggle    = () => {
                if (! isReadonly) {
                  domRefsOpt.foreach { r =>
                    if (PopoverSelectPicker.isOpenFor(r.triggerElem))
                      PopoverSelectPicker.close(restoreFocus = true)
                    else
                      openPickerForControl()
                  }
                }
              },
              onClear     = () => {
                if (! isReadonly) {
                  clearSelection()
                  domRefsOpt.foreach(_.triggerElem.focus())
                }
              },
              onBackspace = () => {
                if (! isReadonly && multi && selectedEntries.nonEmpty)
                  removeEntryByValue(selectedEntries.last.value)
              }
            )

            hideNativeSelect(anchor, refs.triggerElem)
            anchor.parentNode.insertBefore(refs.wrapper, anchor.nextSibling)
            domRefsOpt         = Some(refs)
            focusOutHandlerOpt = Some(installFocusOutPopoverGuard(containerElem, refs.triggerElem))

            syncTriggerAriaAttributes(containerElem, refs.triggerElem)
            readSelectedItemsFromDom()
            syncTriggerDisplay()

            mutationObservers = DomSupport.onAttributeChange(dataElem, Attrs.DataSelectedItems, () => {
              readSelectedItemsFromDom()
              syncTriggerDisplay()
            }) :: mutationObservers

            List(Attrs.DataPlaceholder, Attrs.DataIsOpenSelection, Attrs.DataShowValue, "class").foreach { attr =>
              mutationObservers = DomSupport.onAttributeChange(dataElem, attr, () => {
                domRefsOpt.foreach(r => PopoverSelectPicker.updateOpenSelectionFor(r.triggerElem, isOpenSelection))
                syncTriggerDisplay()
              }) :: mutationObservers
            }

            mutationObservers = DomSupport.onAttributeChange(containerElem, "class", () => syncTriggerDisplay()) :: mutationObservers
          }
        }
      }

      override def destroy(): Unit = {
        domRefsOpt.foreach { r =>
          if (PopoverSelectPicker.isOpenFor(r.triggerElem))
            PopoverSelectPicker.close(restoreFocus = false)
        }
        pendingSearchCallbacks.clear()
        focusOutHandlerOpt.foreach(h => containerElem.removeEventListener("focusout", h))
        focusOutHandlerOpt = None
        mutationObservers.foreach(_.disconnect())
        mutationObservers = Nil
        domRefsOpt.foreach { r =>
          if (r.wrapper.parentNode != null)
            r.wrapper.parentNode.removeChild(r.wrapper)
        }
        domRefsOpt = None
        selectedEntries = Nil
      }

      override def xformsFocus(): Unit =
        domRefsOpt.foreach(_.triggerElem.focus())

      override def xformsUpdateReadonly(readonly: Boolean): Unit = {
        queryAnchorSelectOpt.foreach(_.disabled = readonly)
        syncTriggerDisplay()
      }

      @unused("Called from `databound-select1-search.xbl` when the service submission completes for `fr-search`")
      def updateSuggestions(results: String, isLastPage: String): Unit =
        if (pendingSearchCallbacks.nonEmpty) {
          val cb      = pendingSearchCallbacks.dequeue()
          val showVal = isShowValue
          val parsedItems =
            scala.util.Try(js.JSON.parse(results).asInstanceOf[js.Array[js.Dynamic]].toList)
              .getOrElse(Nil)
              .flatMap { obj =>
                val idOpt   = obj.id.asInstanceOf[js.UndefOr[String]].toOption.map(_.trimAllToEmpty)
                val textStr = obj.text.asInstanceOf[js.UndefOr[String]].getOrElse("")
                val hintOpt =
                  obj.hint.asInstanceOf[js.UndefOr[String]].toOption
                    .orElse(obj.title.asInstanceOf[js.UndefOr[String]].toOption)
                    .flatMap(_.trimAllToOpt)
                idOpt.filter(id => id.nonEmpty || textStr.nonEmpty).map { id =>
                  Item(
                    value    = id,
                    label    = if (textStr.nonEmpty) textStr else id,
                    badgeOpt = if (showVal) id.trimAllToOpt else None,
                    hintOpt  = hintOpt
                  )
                }
              }
          cb(parsedItems, isLastPage == "true")
        }

      private def readSelectedItemsFromDom(): Unit = {
        val showVal = isShowValue
        selectedEntries =
          queryDataElemOpt
            .flatMap(_.attValueOpt(Attrs.DataSelectedItems))
            .filter(_.nonAllBlank)
            .flatMap(json => scala.util.Try(js.JSON.parse(json).asInstanceOf[js.Array[js.Dynamic]].toList).toOption)
            .getOrElse(Nil)
            .flatMap { obj =>
              val id   = obj.id.asInstanceOf[js.UndefOr[String]].getOrElse("")
              val text = obj.text.asInstanceOf[js.UndefOr[String]].getOrElse("")
              Option.when(id.nonEmpty) {
                val decodedLabel =
                  if (text.nonEmpty && text != id) text
                  else if (isMultiple) OpenSelectSupport.decodeToken(id)
                  else if (text.nonEmpty) text
                  else id
                PillEntry(
                  value    = id,
                  label    = decodedLabel,
                  badgeOpt = if (showVal) Some(id) else None
                )
              }
            }

        // Keep hidden `<select>` options synced for Form Runner JS API / test inspection
        queryAnchorSelectOpt.foreach { select =>
          while (select.hasChildNodes())
            select.removeChild(select.firstChild)
          if (isMultiple)
            select.multiple = true
          selectedEntries.foreach { entry =>
            val opt = dom.document.createOptionElement
            opt.value    = entry.value
            opt.text     = entry.label
            opt.selected = true
            select.appendChild(opt)
          }
        }
      }

      private def syncTriggerDisplay(): Unit =
        domRefsOpt.foreach { refs =>
          PopoverSelectPicker.syncTriggerRequiredAndInvalid(containerElem, refs.triggerElem)

          val ro      = isReadonly
          val ph      = placeholderText
          val showVal = isShowValue

          if (isMultiple) {
            renderMultiPills(
              domRefs         = refs,
              entries         = selectedEntries,
              placeholderText = ph,
              readonly        = ro,
              showValue       = showVal,
              clearLabel      = clearLabel,
              onRemoveValue   = removeEntryByValue
            )
            PopoverSelectPicker.repositionIfOpenFor(refs.triggerElem)
          } else {
            val triggerBtn = refs.triggerElem.asInstanceOf[html.Button]
            for {
              labelSpan <- refs.labelSpanOpt
              badgeSpan <- refs.badgeSpanOpt
            } {
              setClassPresent(refs.wrapper, "is-readonly", ro)
              triggerBtn.disabled = ro

              selectedEntries.headOption match {
                case Some(entry) =>
                  triggerBtn.classList.remove("is-placeholder")
                  labelSpan.textContent = entry.label
                  entry.badgeOpt.filter(_ => showVal) match {
                    case Some(code) =>
                      badgeSpan.textContent = code
                      badgeSpan.classList.remove("xforms-hidden")
                    case None =>
                      badgeSpan.textContent = ""
                      badgeSpan.classList.add("xforms-hidden")
                  }
                  val canClear = ! ro && ph.nonEmpty
                  setClassPresent(refs.clearBtn, "xforms-hidden", ! canClear)
                  setClassPresent(refs.wrapper, "has-clear", canClear)

                case None =>
                  triggerBtn.classList.add("is-placeholder")
                  labelSpan.textContent = ph
                  badgeSpan.textContent = ""
                  badgeSpan.classList.add("xforms-hidden")
                  refs.clearBtn.classList.add("xforms-hidden")
                  refs.wrapper.classList.remove("has-clear")
              }
            }
          }
        }

      private def openPickerForControl(): Unit =
        for {
          dataElem <- queryDataElemOpt
          refs     <- domRefsOpt
        } {
          val multi   = isMultiple
          val openSel = isOpenSelection

          val searchPlaceholder =
            (if (openSel) dataElem.attValueOpt(Attrs.DataOpenSearchLabel) else None)
              .filter(_.nonAllBlank)
              .orElse(dataElem.attValueOpt(Attrs.DataSearchLabel).filter(_.nonAllBlank))
              .getOrElse(if (openSel) "Search or type a custom value…" else "Search…")

          val emptyMessage   = dataElem.attValueOpt(Attrs.DataNoResultsLabel).filter(_.nonAllBlank).getOrElse("No matching choices")
          val allLabel       = dataElem.attValueOpt(Attrs.DataAllLabel).filter(_.nonAllBlank).getOrElse("All")
          val loadingMessage = dataElem.attValueOpt(Attrs.DataLoadingLabel).filter(_.nonAllBlank).getOrElse("Searching…")
          val loadMoreLabel  = dataElem.attValueOpt(Attrs.DataLoadMoreLabel).filter(_.nonAllBlank).getOrElse("Load more…")
          val minInputTplOpt = dataElem.attValueOpt(Attrs.DataMinInputLabel)

          val debounceMs =
            scala.util.Try(Page.getXFormsFormFromHtmlElemOrThrow(containerElem).configuration.delayBeforeIncrementalRequest)
              .getOrElse(250)

          val hostContainer =
            containerElem.closestOpt("dialog.xforms-dialog, .xforms-dialog").getOrElse(containerElem)

          val asyncSource = AsyncSource(
            servicePerformsSearch = servicePerformsSearch,
            debounceMs            = debounceMs,
            loadingMessage        = loadingMessage,
            loadMoreLabel         = loadMoreLabel,
            fetchPage             = (query, page, callback) => {
              pendingSearchCallbacks.enqueue { (loadedItems, lastPage) =>
                val mergedItems =
                  if (multi && openSel) {
                    val known = loadedItems.map(_.value).toSet
                    val extra = selectedEntries.filterNot(e => known.contains(e.value)).map { e =>
                      Item(value = e.value, label = e.label, badgeOpt = e.badgeOpt)
                    }
                    loadedItems ++ extra
                  } else {
                    loadedItems
                  }
                callback(mergedItems, lastPage)
              }
              AjaxClient.fireEvent(
                AjaxEvent(
                  eventName  = "fr-search",
                  targetId   = containerElem.id,
                  properties = Map(
                    "fr-search-value" -> query,
                    "fr-search-page"  -> page.toString
                  )
                )
              )
            }
          )

          PopoverSelectPicker.open(
            Config(
              triggerBtn         = refs.triggerElem,
              hostContainer      = hostContainer,
              currentValue       = if (multi) "" else selectedEntries.headOption.map(_.value).getOrElse(""),
              selectedValues     = if (multi) selectedEntries.map(_.value).toSet else Set.empty,
              isMultiple         = multi,
              searchPlaceholder  = searchPlaceholder,
              emptyMessage       = emptyMessage,
              allLabel           = allLabel,
              clearLabel         = clearLabel,
              minInputLength     = minInputLength,
              minInputMessage    = n => formatMinInputMessage(minInputTplOpt, n),
              asyncSourceOpt     = Some(asyncSource),
              allowOpenSelection = openSel,
              minWidthPx         = if (isShowValue) 320.0 else 240.0,
              onSelect           = commitDataboundSelection
            )
          )
        }

      private def dispatchFrChange(label: String, value: String): Unit =
        AjaxClient.fireEvent(
          AjaxEvent(
            eventName  = "fr-change",
            targetId   = containerElem.id,
            properties = Map(
              "fr-label" -> label,
              "fr-value" -> value
            )
          )
        )

      private def commitDataboundSelection(item: Item): Unit =
        if (isMultiple) {
          val showVal = isShowValue
          if (item.isFreeEntry) {
            val encoded = OpenSelectSupport.encodeToken(item.value).getOrElse(item.value)
            if (! selectedEntries.exists(_.value == encoded))
              selectedEntries = selectedEntries :+ PillEntry(
                value    = encoded,
                label    = item.label,
                badgeOpt = if (showVal) Some(encoded) else None
              )
          } else if (selectedEntries.exists(_.value == item.value)) {
            selectedEntries = selectedEntries.filterNot(_.value == item.value)
          } else {
            selectedEntries = selectedEntries :+ PillEntry(
              value    = item.value,
              label    = item.label,
              badgeOpt = item.badgeOpt.orElse(Option.when(showVal)(item.value))
            )
          }
          syncTriggerDisplay()
          dispatchFrChange(label = "", value = selectedEntries.map(_.value).mkString(" "))
        } else {
          selectedEntries = List(
            PillEntry(
              value    = item.value,
              label    = item.label,
              badgeOpt = item.badgeOpt.orElse(Option.when(isShowValue)(item.value))
            )
          )
          syncTriggerDisplay()
          dispatchFrChange(label = item.label, value = item.value)
        }

      private def removeEntryByValue(value: String): Unit = {
        selectedEntries = selectedEntries.filterNot(_.value == value)
        syncTriggerDisplay()
        dispatchFrChange(label = "", value = selectedEntries.map(_.value).mkString(" "))
        activeStateOpt.filter(s => domRefsOpt.exists(_.triggerElem == s.config.triggerBtn)).foreach { state =>
          state.selectedValues = selectedEntries.map(_.value).toSet
          renderList(state, scrollActiveIntoView = false)
          positionPopover(state)
        }
      }

      private def clearSelection(): Unit = {
        selectedEntries = Nil
        syncTriggerDisplay()
        dispatchFrChange(label = "", value = "")
        activeStateOpt.filter(s => domRefsOpt.exists(_.triggerElem == s.config.triggerBtn)).foreach { state =>
          state.selectedValues = Set.empty
          renderList(state, scrollActiveIntoView = false)
        }
      }
    }
  }
}
