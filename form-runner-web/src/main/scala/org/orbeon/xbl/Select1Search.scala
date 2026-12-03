/**
 * Copyright (C) 2019 Orbeon, Inc.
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

import io.udash.wrappers.jquery.{JQuery, JQueryEvent}
import org.orbeon.facades.Select2
import org.orbeon.facades.Select2.{Success, toJQuerySelect2}
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomSupport
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.XFormsUiEvents.ValueChangeInternalEvent
import org.orbeon.xforms.*
import org.orbeon.xforms.facade.XBLCompanion
import org.scalajs.dom
import org.scalajs.dom.{MutationObserver, document, html}

import scala.annotation.unused
import scala.collection.mutable
import scala.scalajs.js
import scala.scalajs.js.JSConverters.*


object Select1Search {
  XFormsXbl.declareCompanion(name = "fr|dropdown-select-search"  , js.constructorOf[Select1SearchCompanion])
  XFormsXbl.declareCompanion(name = "fr|databound-select1-search", js.constructorOf[Select1SearchCompanion])
  XFormsXbl.declareCompanion(name = "fr|databound-select-search" , js.constructorOf[Select1SearchCompanion])

  // Common country aliases, endonyms, exonyms, and ISO alpha-3 codes keyed by ISO 3166-1 alpha-2 code
  private val CountryAliases: Map[String, List[String]] = Map(
    "AE" -> List("uae", "are", "united arab emirates", "emirates", "dubai"),
    "AT" -> List("aut", "austria", "osterreich"),
    "AU" -> List("aus", "australia"),
    "BE" -> List("bel", "belgium", "belgique", "belgie", "belgien"),
    "BA" -> List("bih", "bosnia", "herzegovina"),
    "BR" -> List("bra", "brazil", "brasil"),
    "CA" -> List("can", "canada"),
    "CD" -> List("cod", "drc", "dr congo", "democratic republic of the congo", "zaire"),
    "CG" -> List("cog", "republic of the congo", "congo-brazzaville"),
    "CH" -> List("che", "switzerland", "suisse", "schweiz", "svizzera", "svizra", "swiss"),
    "CI" -> List("civ", "ivory coast", "cote d'ivoire"),
    "CL" -> List("chl", "chile"),
    "CN" -> List("chn", "china", "prc"),
    "CV" -> List("cpv", "cape verde", "cabo verde"),
    "CZ" -> List("cze", "czechia", "czech republic", "cesko"),
    "DE" -> List("deu", "germany", "deutschland", "allemagne", "alemania"),
    "DK" -> List("dnk", "denmark", "danmark"),
    "DO" -> List("dom", "dominican republic"),
    "DZ" -> List("dza", "algeria", "algerie"),
    "EG" -> List("egy", "egypt", "egypte", "misr"),
    "ES" -> List("esp", "spain", "espana", "espagne"),
    "FI" -> List("fin", "finland", "suomi"),
    "FK" -> List("flk", "falkland islands", "malvinas"),
    "FM" -> List("fsm", "micronesia"),
    "FR" -> List("fra", "france"),
    "GB" -> List("uk", "gbr", "united kingdom", "great britain", "britain", "england", "scotland", "wales", "northern ireland", "royaume-uni"),
    "GR" -> List("grc", "greece", "hellas", "ellada"),
    "HK" -> List("hkg", "hong kong"),
    "HR" -> List("hrv", "croatia", "hrvatska"),
    "HU" -> List("hun", "hungary", "magyarorszag"),
    "ID" -> List("idn", "indonesia"),
    "IE" -> List("irl", "ireland", "eire"),
    "IL" -> List("isr", "israel"),
    "IN" -> List("ind", "india", "bharat"),
    "IR" -> List("irn", "iran", "persia"),
    "IS" -> List("isl", "iceland", "island"),
    "IT" -> List("ita", "italy", "italia", "italie"),
    "JP" -> List("jpn", "japan", "nippon", "nihon"),
    "KP" -> List("prk", "north korea", "dprk"),
    "KR" -> List("kor", "south korea", "korea", "rok", "hanguk"),
    "LA" -> List("lao", "laos"),
    "LU" -> List("lux", "luxembourg", "luxemburg"),
    "MA" -> List("mar", "morocco", "maroc"),
    "MD" -> List("mda", "moldova"),
    "MK" -> List("mkd", "north macedonia", "macedonia"),
    "MM" -> List("mmr", "myanmar", "burma"),
    "MO" -> List("mac", "macau", "macao"),
    "MX" -> List("mex", "mexico", "mexique"),
    "MY" -> List("mys", "malaysia"),
    "NL" -> List("nld", "netherlands", "holland", "nederland", "pays-bas"),
    "NO" -> List("nor", "norway", "norge", "noreg"),
    "NZ" -> List("nzl", "new zealand", "aotearoa"),
    "PH" -> List("phl", "philippines"),
    "PL" -> List("pol", "poland", "polska", "pologne"),
    "PS" -> List("pse", "palestine"),
    "PT" -> List("prt", "portugal"),
    "RO" -> List("rou", "romania", "romania"),
    "RS" -> List("srb", "serbia", "srbija"),
    "RU" -> List("rus", "russia", "russian federation"),
    "SA" -> List("sau", "saudi arabia", "ksa"),
    "SE" -> List("swe", "sweden", "sverige"),
    "SG" -> List("sgp", "singapore"),
    "SI" -> List("svn", "slovenia", "slovenija"),
    "SK" -> List("svk", "slovakia", "slovensko"),
    "SY" -> List("syr", "syria"),
    "SZ" -> List("swz", "eswatini", "swaziland"),
    "TH" -> List("tha", "thailand", "siam"),
    "TL" -> List("tls", "timor-leste", "east timor"),
    "TR" -> List("tur", "turkiye", "turkey", "turquie"),
    "TW" -> List("twn", "taiwan", "roc", "formosa"),
    "TZ" -> List("tza", "tanzania"),
    "UA" -> List("ukr", "ukraine"),
    "US" -> List("usa", "united states", "united states of america", "america", "etats-unis", "estados unidos", "vereinigte staaten"),
    "VA" -> List("vat", "vatican", "vatican city", "holy see", "saint-siege"),
    "VE" -> List("ven", "venezuela"),
    "VG" -> List("vgb", "british virgin islands", "bvi"),
    "VI" -> List("vir", "us virgin islands", "usvi"),
    "VN" -> List("vnm", "vietnam", "viet nam"),
    "ZA" -> List("zaf", "south africa", "rsa")
  )

  def normalizeText(s: String): String =
    s.asInstanceOf[js.Dynamic]
      .normalize("NFD")
      .asInstanceOf[String]
      .replaceAll("[\\u0300-\\u036f]", "")
      .toLowerCase
      .replace("’", "'")
      .replace("ø", "o")
      .replace("ł", "l")
      .replace("ß", "ss")
      .replace("æ", "ae")
      .replace("œ", "oe")
      .trimAllToEmpty

  private val CallingCodeRegex = "\\((?:([A-Za-z]{2}),\\s*)?(\\+\\d+)\\)\\s*$".r

  // Use `Char.isSurrogate` rather than a `[\uD83C][\uDDE6-\uDDFF]` regex because Scala.js compiles `Regex` with the JS
  // `/u` flag, which decodes surrogate pairs into single supplementary code points outside `0xD800..0xDFFF`.
  private def stripLeadingEmoji(s: String): String =
    s.dropWhile(c => c.isSurrogate || c.isWhitespace)

  private def extractLeadingEmoji(s: String): Option[String] =
    s.takeWhile(c => c.isSurrogate || c.isWhitespace).trimAllToOpt

  def aliasesForCountryCode(codeUpper: String): List[String] =
    CountryAliases.getOrElse(codeUpper, Nil)

  def callingCodeForLabel(label: String): Option[String] =
    CallingCodeRegex.findFirstMatchIn(Option(label).getOrElse("")).map(_.group(2).stripPrefix("+"))

  def formatPhoneCountryLabel(text: String): String = {
    val safeText = Option(text).getOrElse("")
    val flagOpt  = extractLeadingEmoji(safeText)
    CallingCodeRegex.findFirstMatchIn(safeText) match {
      case Some(m) =>
        val isoCodeOpt  = Option(m.group(1)).map(_.toUpperCase)
        val callingCode = m.group(2)
        List(flagOpt, isoCodeOpt, Some(callingCode)).flatten.mkString(" ")
      case None =>
        safeText
    }
  }

  def formatPhoneCountrySelection(option: Select2.Option): String =
    formatPhoneCountryLabel(Option(option.text).getOrElse(""))

  // Lower tier number = higher relevance rank when sorting search results:
  // 1: Exact ISO code, exact calling code, exact label, or exact alias match
  // 2: Label starts with search term
  // 3: Word in label, calling code, or alias starts with search term
  // 4: Substring match in label or alias
  def matchTier(
    option           : Select2.Option,
    normTerm         : String,
    isCountryControl : Boolean
  ): Option[Int] =
    if (normTerm.isEmpty) {
      Some(0)
    } else {
      val normLabel      = normalizeText(stripLeadingEmoji(option.text))
      val codeUpper      = Option(option.id).map(_.toUpperCase).getOrElse("")
      val codeLower      = codeUpper.toLowerCase
      val aliases        = if (isCountryControl) CountryAliases.getOrElse(codeUpper, Nil) else Nil
      val normTermNoPlus = normTerm.stripPrefix("+")
      val callingCodeOpt =
        if (isCountryControl && normTermNoPlus.nonEmpty && normTermNoPlus.forall(_.isDigit))
          CallingCodeRegex.findFirstMatchIn(Option(option.text).getOrElse("")).map(_.group(2).stripPrefix("+"))
        else
          None

      if (
        normLabel == normTerm ||
        (isCountryControl && (codeLower == normTerm || callingCodeOpt.contains(normTermNoPlus) || aliases.contains(normTerm)))
      )
        Some(1)
      else if (normLabel.startsWith(normTerm))
        Some(2)
      else if (
        normLabel.splitTo[List](" -()/").exists(_.startsWith(normTerm)) ||
        (isCountryControl && (
          codeLower.startsWith(normTerm) ||
          callingCodeOpt.exists(_.startsWith(normTermNoPlus)) ||
          aliases.exists(a => a.startsWith(normTerm) || a.splitTo[List](" -").exists(_.startsWith(normTerm)))
        ))
      )
        Some(3)
      else if (normLabel.contains(normTerm) || (isCountryControl && aliases.exists(_.contains(normTerm))))
        Some(4)
      else
        None
    }
}

private class Select1SearchCompanion(containerElem: html.Element) extends XBLCompanion {

  private val    DataPlaceholder           = "data-placeholder"
  private val    DataServicePerformsSearch = "data-service-performs-search"
  private val    DataSelectedItems         = "data-selected-items"
  private val    DataIsOpenSelection       = "data-is-open-selection"
  private val    DataIsMultipleSelection   = "data-is-multiple"
  private val    DataMinimumInputLength    = "data-min-input-length"
  private val    DataboundClasses          = Set("xbl-fr-databound-select1-search", "xbl-fr-databound-select-search")
  private object EventSupport              extends EventListenerSupport

  private val select2SuccessCallbacks      : mutable.Queue[(String, Success)] = new mutable.Queue[(String, Success)]
  private var onXFormsSelect1ValueChangeOpt: Option[ValueChangeInternalEvent => Unit] = None
  private var mutationObservers            : List[MutationObserver]           = Nil
  private var inputElementOpt              : Option[dom.Element]              = None
  private var optionsOpt                   : Option[Select2.Options]          = None
  private var isOpenSelection              : Boolean                          = false
  private var currentSearchTerm            : String                           = ""

  private def isMultiple       : Boolean = Option(queryElementWithData.getAttribute(DataIsMultipleSelection)).contains("true")
  private def isCountryControl : Boolean = containerElem.closestOpt(".xbl-fr-country, .xbl-fr-phone").isDefined
  private def isPhoneControl   : Boolean = containerElem.closestOpt(".xbl-fr-phone").isDefined

  private def findPlaceholderOptionId(select: html.Select): String =
    if (isMultiple)
      ""
    else
      Option(select.options)
        .filter(_.length > 0)
        .map(_(0))
        .filter(_.text.isEmpty)
        .map(_.value)
        .getOrElse("0")

  private def customMatcher(
    isCountry     : Boolean,
    placeholderId : String
  )(
    params : Select2.ParamsData,
    data   : Select2.Option
  ): Select2.Option = {
    val termOpt = params.term.toOption.flatMap(_.trimAllToOpt)
    currentSearchTerm = termOpt.map(Select1Search.normalizeText).getOrElse("")
    termOpt match {
      case None =>
        data
      case Some(_) =>
        if (data.children.toOption.exists(_.nonEmpty)) {
          val matchedChildren =
            data.children.get
              .map(child => customMatcher(isCountry, placeholderId)(params, child))
              .filter(_ != null)
          if (matchedChildren.nonEmpty) {
            val cloned = js.Object.assign(js.Dynamic.literal(), data).asInstanceOf[js.Dynamic]
            cloned.children = matchedChildren
            cloned.asInstanceOf[Select2.Option]
          } else {
            null
          }
        } else if (data.id == placeholderId && data.text.isEmpty) {
          null
        } else {
          if (Select1Search.matchTier(data, currentSearchTerm, isCountry).isDefined) data else null
        }
    }
  }

  private def customCreateTag(select: html.Select)(params: Select2.ParamsData): js.Any =
    params.term.toOption.flatMap(_.trimAllToOpt) match {
      case None =>
        null
      case Some(trimmed) =>
        val normTerm = Select1Search.normalizeText(trimmed)
        val alreadyExists =
          (0 until select.options.length).exists { i =>
            val opt = select.options(i)
            opt.text.nonEmpty && (
              Select1Search.normalizeText(opt.text) == normTerm ||
              Select1Search.normalizeText(opt.value) == normTerm
            )
          }
        if (alreadyExists)
          null
        else
          js.Dynamic.literal(id = trimmed, text = trimmed, newTag = true)
    }

  private def customSorter(
    isCountry : Boolean
  )(
    results : js.Array[Select2.Option]
  ): js.Array[Select2.Option] =
    if (currentSearchTerm.isEmpty) {
      results
    } else {
      results
        .zipWithIndex
        .sortBy { case (opt, idx) =>
          val isNewTag = opt.asInstanceOf[js.Dynamic].newTag.asInstanceOf[js.UndefOr[Boolean]].contains(true)
          val tier =
            if (isNewTag) Int.MaxValue - 1
            else          Select1Search.matchTier(opt, currentSearchTerm, isCountry).getOrElse(Int.MaxValue)
          (tier, idx)
        }
        .map(_._1)
        .toJSArray
    }

  private def customTemplateResult(
    data      : Select2.Option,
    container : html.Element
  ): String = {
    if (currentSearchTerm.isEmpty && (container ne null)) {
      data.element.toOption.foreach { elem =>
        elem.className.splitTo[List]().foreach(container.classList.add)
      }
    }
    data.text
  }

  private def customTemplateSelection(
    data      : Select2.Option,
    container : html.Element
  ): String =
    Select1Search.formatPhoneCountrySelection(data)

  override def init(): Unit = {
    val isStaticReadonly = containerElem.querySelector(".xforms-static") != null
    val elementWithData  = queryElementWithData
    if (! isStaticReadonly && ! elementWithData.hasClass("xforms-disabled"))
      for (select <- Option(querySelect)) {
        val isDatabound       = DataboundClasses.exists(containerElem.hasClass)
        val isStaticOpen      = ! isDatabound && Option(elementWithData.getAttribute(DataIsOpenSelection)).contains("true")
        val isCountry         = isCountryControl
        val isPhone           = isPhoneControl
        val placeholderId     = findPlaceholderOptionId(select)
        if (isStaticOpen)
          isOpenSelection = true

        // Prevent the propagation of `focusout` so the client doesn't send an `xxforms-value` event when users click on the dropdown,
        // as at that point the `<span class="select2-selection--single">` looses the focus, and since Select2 places that element inside
        // the element that represents the `<xf:select1>`, if that event is left to propagate, the XForms code takes that event as the
        // `<xf:select1>` having lost the focus
        val selectionClass = if (isMultiple) "select2-selection--multiple" else "select2-selection--single"
        Support.stopFocusOutPropagation(select.parentElement, _.target, selectionClass)

        locally {
          val placeholderOpt = Option(elementWithData.getAttribute(DataPlaceholder)).filter(_.nonEmpty).map { placeholder =>
            new Select2.Option {
              val id   = placeholderId
              val text = placeholder
            }
          }

          optionsOpt = Some(
            new Select2.Options {
              val allowClear               = ! isMultiple && placeholderOpt.isDefined // allowClear can be enabled only if a placeholder is defined
              val dropdownParent           = containerElem.closestOpt("dialog").orUndefined
              val ajax                     = if (isDatabound) Select2Ajax else null
              val width                    = "100%" // For Select2 width to update as the viewport width changes
              val tags                     = isStaticOpen
              val minimumInputLength       = Option(queryElementWithData.getAttribute(DataMinimumInputLength)).filter(_.nonEmpty).map(_.toInt).getOrElse(0)
              val placeholder              = placeholderOpt.orUndefined
              override val matcher           = (! isDatabound).option(js.Any.fromFunction2(customMatcher(isCountry, placeholderId))).orUndefined
              override val sorter            = (! isDatabound).option(js.Any.fromFunction1(customSorter(isCountry))).orUndefined
              override val templateResult    = (! isDatabound).option(js.Any.fromFunction2(customTemplateResult)).orUndefined
              override val templateSelection = isPhone.option(js.Any.fromFunction2(customTemplateSelection)).orUndefined
              override val createTag         = isStaticOpen.option(js.Any.fromFunction1(customCreateTag(select))).orUndefined
            }
          )
        }

        // Init Select2
        val jSelect = $(select)
        if (isMultiple) select.setAttribute("multiple", "multiple")
        optionsOpt.foreach(jSelect.select2)
        Option(containerElem.querySelector(".select2-container"))
          .foreach(_.classList.add("xforms-help-popover-control"))

        // Register event listeners
        // Listen on `select2:close` instead of `change` as the latter is not triggered the first time an open value is selected
        if (isDatabound)
          jSelect.asInstanceOf[js.Dynamic].on("select2:close", ((_: js.Any, _: JQueryEvent) => onChangeDispatchFrChange())       : js.Function2[js.Any, JQueryEvent, Unit])
        var pendingStaticNewTag = false
        if (isStaticOpen) {
          jSelect.asInstanceOf[js.Dynamic].on("select2:select", ((e: js.Dynamic) => {
            val data = e.params.data
            if (data.newTag.asInstanceOf[js.UndefOr[Boolean]].contains(true)) {
              pendingStaticNewTag = true
              AjaxClient.fireEvent(
                AjaxEvent(
                  eventName  = "fr-change",
                  targetId   = containerElem.id,
                  properties = Map("fr-value" -> data.id.asInstanceOf[String])
                )
              )
            }
          }): js.Function1[js.Dynamic, Unit])
          jSelect.asInstanceOf[js.Dynamic].on("select2:clear", ((_: js.Any) => {
            pendingStaticNewTag = true
            AjaxClient.fireEvent(
              AjaxEvent(
                eventName  = "fr-change",
                targetId   = containerElem.id,
                properties = Map("fr-value" -> "")
              )
            )
          }): js.Function1[js.Any, Unit])
        }
        jSelect.asInstanceOf[js.Dynamic].on("select2:close",   ((_: js.Any, _: JQueryEvent) => {
          if (pendingStaticNewTag)
            pendingStaticNewTag = false
          else
            DomSupport.dispatchChange(select)
        }): js.Function2[js.Any, JQueryEvent, Unit])
        jSelect.asInstanceOf[js.Dynamic].on("select2:open",    ((_: js.Any, _: JQueryEvent) => onOpen())                         : js.Function2[js.Any, JQueryEvent, Unit])
        jSelect.asInstanceOf[js.Dynamic].on("results:focus",   ((_: js.Any, e: JQueryEvent) => onResultsFocus(e))                : js.Function2[js.Any, JQueryEvent, Unit])
        if (isMultiple) {
          var unselecting = false
          jSelect.asInstanceOf[js.Dynamic].on("select2:unselecting", ((_: JQueryEvent) => {
            unselecting = true
          }): js.Function1[JQueryEvent, Unit])
          jSelect.asInstanceOf[js.Dynamic].on("select2:opening", ((e: JQueryEvent) => {
            if (unselecting) {
              unselecting = false
              e.preventDefault()
            }
          }): js.Function1[JQueryEvent, Unit])
          jSelect.asInstanceOf[js.Dynamic].on("select2:unselect", ((_: JQueryEvent) => {
            if (isDatabound)
              onChangeDispatchFrChange()
            DomSupport.dispatchChange(select)
          }): js.Function1[JQueryEvent, Unit])
        }

        // Add `aria-labelledby` pointing to the label, `aria-describedby` pointing to the help and hint
        val comboboxElement = containerElem.querySelector(".select2-selection")
        val LhhaSelectorAriaAttrs = List(
          ".xforms-label"              -> "aria-labelledby",
          ".xforms-help, .xforms-hint" -> "aria-describedby"
        )
        LhhaSelectorAriaAttrs.foreach { case (selector, ariaAttr) =>
          val lhhaElems = containerElem.querySelectorAll(selector).toList.asInstanceOf[List[html.Element]]
          if (lhhaElems.nonEmpty) {
            val lhhaIds = lhhaElems.map(DomSupport.generateIdIfNeeded).mkString(" ")
            comboboxElement.setAttribute(ariaAttr, lhhaIds)
          }
        }

        // Remove `role="textbox"` and ARIA attributes on child element, as:
        // - It isn't useful since it doesn't get the focus.
        // - It is problematic for Accessibility checkers as it isn't labeled.
        comboboxElement.querySelectorOpt("[role=textbox]").foreach { childElement =>
          childElement.removeAttribute("role")
          val ariaAttrNames =
            (0 until childElement.attributes.length)
              .map(childElement.attributes.item(_).name)
              .filter(_.startsWith("aria-"))
          ariaAttrNames.foreach(childElement.removeAttribute)
        }

        // Open the dropdown on up/down arrow key press
        containerElem
          .querySelector(".select2-selection")
          .addEventListener(
            "keydown",
            (event: dom.KeyboardEvent) => {
              if (Set("ArrowUp", "ArrowDown")(event.key)) {
                jSelect.select2("open")
                event.stopPropagation() // Prevent scrolling the page
              }
            }
          )

        // Make the clear button accessible with the keyboard
        def makeClearAccessible(clearElement: html.Element): Unit = {
          clearElement.setAttribute("tabindex", "0")
          clearElement.setAttribute("role", "button")
          EventSupport.addListener(
            clearElement,
            "keydown", // Instead of `keyup`, so our listeners runs before Select2's
            (event: dom.KeyboardEvent) =>
              if (Set(10, 13, 32)(event.keyCode)) { // Enter and space
                event.stopPropagation() // Prevent Select2 from opening the dropdown
                jSelect.value(placeholderId).trigger("change")
                onChangeDispatchFrChange()
                xformsFocus() // Move the focus from the "x", which disappeared, to the dropdown
              }
          )
        }

        if (isDatabound) {
          updateFromSelectedItems()
          updateOpenSelection()
          updateReadonly(isMarkedReadonly)
          mutationObservers = DomSupport.onAttributeChange(elementWithData, DataSelectedItems  , updateFromSelectedItems) :: mutationObservers
          mutationObservers = DomSupport.onAttributeChange(elementWithData, DataIsOpenSelection, updateOpenSelection     ) :: mutationObservers
        } else {
          // Register and remember listener on value change
          val listener: ValueChangeInternalEvent => Unit = onXFormsSelect1ValueChange
          onXFormsSelect1ValueChangeOpt = Some(listener)
          XFormsUiEvents.afterValueChangeCB.add(listener)
        }

        mutationObservers = DomSupport.onAttributeChange    (elementWithData, DataPlaceholder, updatePlaceholder            ) :: mutationObservers
        mutationObservers = DomSupport.onElementFoundOrAdded(containerElem, ".select2-selection__clear", makeClearAccessible) :: mutationObservers

        // Workaround for Select2 not closing itself on click below the `<body>`
        EventSupport.addListener(
          document,
          "click",
          (e: dom.MouseEvent) => {
            val target = e.target.asInstanceOf[dom.Element]
            if (target == document.documentElement)
              jSelect.select2("close")
          }
        )
      }
  }

  override def destroy(): Unit = {

    // Remove DOM event listeners
    EventSupport.clearAllListeners()

    // Remove after value change listener
    onXFormsSelect1ValueChangeOpt.foreach(XFormsUiEvents.afterValueChangeCB.remove)
    onXFormsSelect1ValueChangeOpt = None

    // Disconnect mutation observers
    mutationObservers.foreach(_.disconnect())
    mutationObservers = Nil
  }

  override def xformsFocus(): Unit = {
    containerElem.querySelector("[tabindex]").asInstanceOf[dom.html.Element].focus()
  }

  @unused("Called from `databound-select1-search.xbl` when the service responds to the user typing in the search box")
  def updateSuggestions(results: String, isLastPage: String): Unit = {
    val parsedResults = js.JSON.parse(results).asInstanceOf[js.Array[Select2.Option]]
    val (searchValue, success) = select2SuccessCallbacks.dequeue()
    callSelect2Success(
      results     = parsedResults,
      isLastPage  = isLastPage.toBoolean,
      searchValue = searchValue,
      success     = success
    )
  }

  override def xformsUpdateReadonly(readonly: Boolean): Unit =
    updateReadonly(readonly)

  // Keep current selection in sync with `data-selected-items`
  private def updateFromSelectedItems(): Unit = {
    val jsonItems   : String                   = queryElementWithData.getAttribute(DataSelectedItems)
    val parsedItems : js.Array[Select2.Option] = js.JSON.parse(jsonItems).asInstanceOf[js.Array[Select2.Option]]
    val select      : html.Select              = querySelect
    while (select.hasChildNodes())
      select.removeChild(select.firstChild)
    parsedItems.foreach { item =>
      select.appendChild(
        dom.document.createOptionElement
          .kestrel(_.value    = item.id)
          .kestrel(_.text     = item.text)
          .kestrel(_.selected = true)
      )
    }
  }

  // Called from `databound-select1-search.xbl` to tell use if the `selection` AVT evaluates to `open`
  private def updateOpenSelection(): Unit = {
    val newIsOpenSelection = queryElementWithData.getAttribute(DataIsOpenSelection).toBoolean
    if (newIsOpenSelection != isOpenSelection) {
      for {
        select  <- Option(querySelect)
        options <- optionsOpt
      } {
        val jSelect = $(select)
        jSelect.select2("destroy")
        jSelect.select2(options.copy(
          newTags = newIsOpenSelection
        ))
        isOpenSelection = newIsOpenSelection
      }
    }
  }

  private def updateReadonly(readonly: Boolean): Unit =
    Option(querySelect).foreach { select =>
      if (readonly) select.setAttribute   ("disabled", "disabled")
      else          select.removeAttribute("disabled")
    }

  private def updatePlaceholder(): Unit = {
    val newPlaceholder = queryElementWithData.getAttribute(DataPlaceholder)
    val placeholderId  = if (isMultiple) "" else Option(querySelect).map(findPlaceholderOptionId).getOrElse("0")

    // Update the optionsWithoutTagsOpt with the new placeholder
    optionsOpt = optionsOpt.map { options =>
      options.copy(newPlaceholder = new Select2.Option {
        val id   = placeholderId
        val text = newPlaceholder
      })
    }

    // Re-initialize Select2 with the updated options
    for (select <- Option(querySelect)) {
      val jSelect = $(select)
      optionsOpt.foreach(jSelect.select2)
    }
  }

  private def callSelect2Success(
    results     : js.Array[Select2.Option],
    isLastPage  : Boolean,
    searchValue : String,
    success     : Success
  ): Unit = {
    val filteredResults =
      if (! servicePerformsSearch && searchValue.nonEmpty)
        results.filter(_.text.toLowerCase.contains(searchValue.toLowerCase))
      else results
    val data = new Select2.Data {
      val results    = filteredResults
      val pagination = new Select2.Pagination {
        val more = ! isLastPage
      }
    }
    success(data)
  }

  private def queryElementWithData  = containerElem.querySelector(s":scope > [$DataPlaceholder]")
  private def querySelect           = containerElem.querySelector("select").asInstanceOf[html.Select]
  private def servicePerformsSearch = Option(queryElementWithData.getAttribute(DataServicePerformsSearch)).contains("true")

  // For the non-databound case, when the value of the underlying dropdown changed, typically because it set based
  // on that the server tells the client, tell the Select2 component that the value has changed
  private def onXFormsSelect1ValueChange(event: ValueChangeInternalEvent): Unit =
    if (containerElem.querySelector(".xforms-select1, .xforms-select") == event.control)
      Option(querySelect).foreach(select => $(select).trigger("change"))

  private def onOpen(): Unit = {
    currentSearchTerm   = ""
    val dropdownElement = document.querySelector(".select2-dropdown")
    containerElem.closestOpt(".xbl-fr-phone").foreach { phoneElem =>
      val fieldsWidth      = phoneElem.querySelectorOpt(".fr-phone-fields").map(_.clientWidth).getOrElse(phoneElem.clientWidth)
      val targetWidth      = math.max(fieldsWidth, 260)
      val dropdownHtmlElem = dropdownElement.asInstanceOf[html.Element]
      dropdownHtmlElem.classList.add("fr-phone-dropdown")
      dropdownHtmlElem.style.setProperty("--fr-phone-dropdown-width", s"${targetWidth}px")
    }
    val listboxElement  = dropdownElement.querySelector("[role=listbox]")
    val comboboxElement = containerElem.querySelector(".select2-selection")
    val labelledBy      = comboboxElement.getAttribute("aria-labelledby")
    val inputElement    =
      Option(dropdownElement.querySelector("input"))       // In single mode, the search input is inside `.select2-dropdown`
        .getOrElse(comboboxElement.querySelector("input")) // In multiple mode, it is inside `.select2-selection--multiple`
    inputElement   .setAttribute("aria-owns"      , listboxElement.id)
    inputElement   .setAttribute("aria-haspopup"  , "listbox")
    inputElement   .setAttribute("aria-labelledby", labelledBy)
    inputElement   .setAttribute("autocorrect"    , "off")
    inputElement   .setAttribute("autocapitalize" , "off")
    inputElement   .setAttribute("spellcheck"     , "false")
    inputElement   .setAttribute("enterkeyhint"   , "done")
    comboboxElement.setAttribute("aria-controls"  , listboxElement.id)
    inputElementOpt = Some(inputElement)

    // On mobile/touch devices, scroll the control toward the upper portion of the viewport so the dropdown
    // and search input remain visible above the virtual keyboard
    if (dom.window.matchMedia("(pointer: coarse)").matches) {
      val rect = comboboxElement.getBoundingClientRect()
      if (rect.top > dom.window.innerHeight * 0.35)
        comboboxElement.asInstanceOf[js.Dynamic].scrollIntoView(
          js.Dynamic.literal(behavior = "smooth", block = "start")
        )
    }
  }

  private def onResultsFocus(event: JQueryEvent): Unit = {
    val focusedElement   = event.asInstanceOf[js.Dynamic].element.asInstanceOf[JQuery].get(0).get.asInstanceOf[html.Element]
    val focusedElementId = DomSupport.generateIdIfNeeded(focusedElement)
    inputElementOpt.foreach(_.setAttribute("aria-activedescendant", focusedElementId))
  }

  private def onChangeDispatchFrChange(): Unit = {
    val selectEl = querySelect
    if (isMultiple) {
      val selectedValues =
        (0 until selectEl.options.length)
          .map(selectEl.options(_))
          .filter(_.selected)
          .map(_.value)
      dispatchFrChange(
        label = "", // We don't store the label for multiple selection
        value = selectedValues.mkString(" ")
      )
    } else if (selectEl.selectedIndex == -1) {
      // `selectedIndex` is -1 when the value was cleared
      dispatchFrChange(
        label = "",
        value = ""
      )
    } else {
      val selectedOption = selectEl.options(selectEl.selectedIndex)
      dispatchFrChange(
        label = selectedOption.text,
        value = selectedOption.value
      )
    }
  }

  private def dispatchFrChange(
    label : String,
    value : String
  ): Unit = {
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
  }

  private object Select2Ajax extends Select2.Ajax {

    val delay: Int = Page.getXFormsFormFromHtmlElemOrThrow(containerElem).configuration.delayBeforeIncrementalRequest

    val transport: js.Function3[Select2.Params, Success, js.Function0[Unit], Unit] = (
      params  : Select2.Params,
      success : Select2.Success,
      _       : js.Function0[Unit]
    ) => {

      val searchValue = params.data.term.getOrElse("")
      val searchPage  = params.data.page.getOrElse(1)

      select2SuccessCallbacks.enqueue((searchValue, success))
      AjaxClient.fireEvent(
        AjaxEvent(
          eventName  = "fr-search",
          targetId   = containerElem.id,
          properties = Map(
            "fr-search-value" -> searchValue,
            "fr-search-page"  -> searchPage.toString
          )
        )
      )
    }
  }
}
