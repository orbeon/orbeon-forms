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

import org.orbeon.facades
import org.orbeon.oxf.util.StringUtils.OrbeonStringOps
import org.orbeon.web.DomSupport.*
import org.scalajs.dom
import org.scalajs.dom.html

import scala.collection.mutable
import scala.scalajs.js
import scala.scalajs.js.JSConverters.*


object CodeMirrorSearch {

  val MaxMatches        = 10000
  val MaxMultilineMarks = 1000
  val MaxScrollbarMarks = 1000
  val MaxPrefillLength  = 200
  val DebounceDelayMs   = 80

  case class Pos(line: Int, ch: Int) extends Ordered[Pos] {
    def compare(that: Pos): Int = {
      val lineCmp = this.line.compare(that.line)
      if (lineCmp != 0) lineCmp else this.ch.compare(that.ch)
    }

    def toJs: facades.CodeMirrorPos =
      js.Dynamic.literal(line = line, ch = ch).asInstanceOf[facades.CodeMirrorPos]
  }

  object Pos {
    def fromJs(p: facades.CodeMirrorPos): Pos = Pos(p.line, p.ch)
  }

  case class MatchRange(from: Pos, to: Pos)

  case class SearchOptions(
    matchCase : Boolean = false,
    wholeWord : Boolean = false,
    useRegex  : Boolean = false
  )

  case class SearchI18n(
    find          : String,
    replace       : String,
    replaceAll    : String,
    toggleReplace : String,
    matchCase     : String,
    wholeWord     : String,
    useRegex      : String,
    previousMatch : String,
    nextMatch     : String,
    close         : String,
    noMatches     : String,
    matchesCount  : String,
    invalidRegex  : String
  )

  object SearchI18n {
    val Default: SearchI18n = SearchI18n(
      find          = "Find",
      replace       = "Replace",
      replaceAll    = "Replace All",
      toggleReplace = "Toggle Replace",
      matchCase     = "Match Case",
      wholeWord     = "Match Whole Word",
      useRegex      = "Use Regular Expression",
      previousMatch = "Previous Match",
      nextMatch     = "Next Match",
      close         = "Close",
      noMatches     = "No results",
      matchesCount  = "{0} of {1}",
      invalidRegex  = "Invalid regular expression"
    )

    def fromElement(elem: html.Element): SearchI18n = {
      def read(key: String, default: String): String =
        elem.dataset.get(key).flatMap(_.trimAllToOpt).getOrElse(default)

      SearchI18n(
        find          = read("cmI18nFind",          Default.find),
        replace       = read("cmI18nReplace",       Default.replace),
        replaceAll    = read("cmI18nReplaceAll",    Default.replaceAll),
        toggleReplace = read("cmI18nToggleReplace", Default.toggleReplace),
        matchCase     = read("cmI18nMatchCase",     Default.matchCase),
        wholeWord     = read("cmI18nWholeWord",     Default.wholeWord),
        useRegex      = read("cmI18nUseRegex",      Default.useRegex),
        previousMatch = read("cmI18nPreviousMatch", Default.previousMatch),
        nextMatch     = read("cmI18nNextMatch",     Default.nextMatch),
        close         = read("cmI18nClose",         Default.close),
        noMatches     = read("cmI18nNoMatches",     Default.noMatches),
        matchesCount  = read("cmI18nMatchesCount",  Default.matchesCount),
        invalidRegex  = read("cmI18nInvalidRegex",  Default.invalidRegex)
      )
    }
  }

  sealed trait CompiledQuery
  object CompiledQuery {
    case object Empty extends CompiledQuery
    case class InvalidRegex(message: String) extends CompiledQuery
    case class Valid(
      regex            : js.RegExp,
      singleMatchRegex : js.RegExp,
      multiline        : Boolean
    ) extends CompiledQuery
  }

  def escapeRegex(literal: String): String = {
    val sb = new StringBuilder(literal.length)
    var i  = 0
    while (i < literal.length) {
      val ch = literal.charAt(i)
      if ("^$\\.*+?()[]{}|".indexOf(ch) >= 0)
        sb.append('\\')
      sb.append(ch)
      i += 1
    }
    sb.toString
  }

  private def isWordChar(ch: Char): Boolean =
    (ch >= 'a' && ch <= 'z') ||
    (ch >= 'A' && ch <= 'Z') ||
    (ch >= '0' && ch <= '9') ||
    ch == '_'

  def compileQuery(query: String, options: SearchOptions): CompiledQuery =
    if (query.isEmpty) {
      CompiledQuery.Empty
    } else {
      val pattern =
        if (options.useRegex) {
          if (options.wholeWord) s"\\b(?:$query)\\b" else query
        } else {
          val escaped = escapeRegex(query)
          if (options.wholeWord) {
            val prefix = if (isWordChar(query.head)) "\\b" else ""
            val suffix = if (isWordChar(query.last)) "\\b" else ""
            s"$prefix$escaped$suffix"
          } else {
            escaped
          }
        }

      val globalFlags = if (options.matchCase) "gm" else "gim"
      val singleFlags = if (options.matchCase) "m"  else "im"
      val multiline   =
        query.contains('\n') ||
        (options.useRegex && (
          query.contains("\\n") ||
          query.contains("\\r") ||
          query.contains("\\s") ||
          query.contains("[^")
        ))

      try {
        CompiledQuery.Valid(
          regex            = new js.RegExp(pattern, globalFlags),
          singleMatchRegex = new js.RegExp(pattern, singleFlags),
          multiline        = multiline
        )
      } catch {
        case e: Throwable =>
          CompiledQuery.InvalidRegex(Option(e.getMessage).getOrElse(""))
      }
    }

  def computeLineOffsets(text: String): Array[Int] = {
    val offsets = mutable.ArrayBuffer[Int](0)
    var idx     = text.indexOf('\n')
    while (idx >= 0) {
      offsets += (idx + 1)
      idx = text.indexOf('\n', idx + 1)
    }
    offsets.toArray
  }

  def offsetToPos(lineOffsets: Array[Int], offset: Int): Pos = {
    var lo = 0
    var hi = lineOffsets.length - 1
    while (lo < hi) {
      val mid = (lo + hi + 1) >>> 1
      if (lineOffsets(mid) <= offset) lo = mid
      else                            hi = mid - 1
    }
    Pos(lo, offset - lineOffsets(lo))
  }

  def findMatches(
    text       : String,
    compiled   : CompiledQuery.Valid,
    maxMatches : Int = MaxMatches
  ): (Vector[MatchRange], Boolean) = {
    val lineOffsets = computeLineOffsets(text)
    val results     = Vector.newBuilder[MatchRange]
    var count       = 0
    var truncated   = false

    compiled.regex.lastIndex = 0
    var done = false
    while (! done) {
      val m = compiled.regex.exec(text)
      if (m == null) {
        done = true
      } else {
        val matched = m(0).getOrElse("")
        if (matched.isEmpty) {
          if (compiled.regex.lastIndex >= text.length)
            done = true
          else
            compiled.regex.lastIndex += 1
        } else if (count >= maxMatches) {
          truncated = true
          done = true
        } else {
          val startOffset = m.index
          val endOffset   = startOffset + matched.length
          results += MatchRange(
            from = offsetToPos(lineOffsets, startOffset),
            to   = offsetToPos(lineOffsets, endOffset)
          )
          count += 1
        }
      }
    }

    (results.result(), truncated)
  }

  def nearestMatchIndex(matches: Vector[MatchRange], cursor: Pos): Int =
    if (matches.isEmpty) {
      -1
    } else {
      val idx = matches.indexWhere(m => m.from >= cursor || (m.from <= cursor && cursor <= m.to))
      if (idx >= 0) idx else 0
    }

  def stepMatchIndex(
    matches      : Vector[MatchRange],
    currentIndex : Int,
    cursor       : Pos,
    backwards    : Boolean
  ): Int =
    if (matches.isEmpty) {
      -1
    } else {
      val atCurrent =
        currentIndex >= 0 &&
        currentIndex < matches.size &&
        (matches(currentIndex).from == cursor || matches(currentIndex).to == cursor)

      if (atCurrent) {
        val delta = if (backwards) -1 else 1
        (currentIndex + delta + matches.size) % matches.size
      } else if (backwards) {
        val idx = matches.lastIndexWhere(_.from < cursor)
        if (idx >= 0) idx else matches.size - 1
      } else {
        val idx = matches.indexWhere(_.from > cursor)
        if (idx >= 0) idx else 0
      }
    }

  def computeReplacement(
    matchedText : String,
    replacement : String,
    compiled    : CompiledQuery.Valid,
    useRegex    : Boolean
  ): String =
    if (! useRegex)
      replacement
    else
      matchedText.asInstanceOf[js.Dynamic].replace(compiled.singleMatchRegex, replacement).asInstanceOf[String]

  def formatCount(
    index     : Int,
    total     : Int,
    truncated : Boolean,
    i18n      : SearchI18n
  ): String =
    if (total == 0) {
      i18n.noMatches
    } else {
      val totalStr = if (truncated) s"$total+" else total.toString
      val posStr   = if (index >= 0) (index + 1).toString else "?"
      i18n.matchesCount.replace("{0}", posStr).replace("{1}", totalStr)
    }

  def isFindShortcut(e: dom.KeyboardEvent, isAppleOs: Boolean): Boolean =
    if (isAppleOs)
      e.metaKey && ! e.ctrlKey && ! e.altKey && ! e.shiftKey && e.key.toLowerCase == "f"
    else
      e.ctrlKey && ! e.metaKey && ! e.altKey && ! e.shiftKey && e.key.toLowerCase == "f"

  def isReplaceShortcut(e: dom.KeyboardEvent, isAppleOs: Boolean): Boolean =
    if (isAppleOs)
      e.metaKey && e.altKey && ! e.ctrlKey && ! e.shiftKey &&
      (e.code == "KeyF" || e.keyCode == 70 || e.key.toLowerCase == "f")
    else
      e.ctrlKey && ! e.metaKey && ! e.altKey && (
        (! e.shiftKey && e.key.toLowerCase == "h") ||
        (e.shiftKey   && e.key.toLowerCase == "f")
      )

  def isFindNextOrPrevShortcut(e: dom.KeyboardEvent, isAppleOs: Boolean): Option[Boolean] =
    if (e.key == "F3" && ! e.ctrlKey && ! e.metaKey && ! e.altKey)
      Some(e.shiftKey)
    else if (isAppleOs && e.metaKey && ! e.ctrlKey && ! e.altKey && e.key.toLowerCase == "g")
      Some(e.shiftKey)
    else if (! isAppleOs && e.ctrlKey && ! e.metaKey && ! e.altKey && e.key.toLowerCase == "g")
      Some(e.shiftKey)
    else
      None
}


class CodeMirrorSearchBar(
  editorElement     : html.Element,
  editor            : facades.CodeMirror,
  isReadOnly        : () => Boolean,
  isAppleOs         : Boolean,
  withInternalFocus : (() => Unit) => Unit,
  onOpenStateChange : Boolean => Unit = _ => ()
) {

  import CodeMirrorSearch.*

  private var openState                : Boolean = false
  private var replaceExpanded          : Boolean = false
  private var options                  : SearchOptions = SearchOptions()
  private var i18n                     : SearchI18n = SearchI18n.fromElement(editorElement)

  private var currentCompiled          : CompiledQuery = CompiledQuery.Empty
  private var lastSearchedQuery        : String = ""
  private var lastSearchedOptions      : SearchOptions = SearchOptions()
  private var matches                  : Vector[MatchRange] = Vector.empty
  private var matchesTruncated         : Boolean = false
  private var currentIndex             : Int = -1

  private var overlayOpt               : Option[js.Object] = None
  private var multilineMarks           : List[facades.CodeMirrorTextMarker] = Nil
  private var currentMatchMarkOpt      : Option[facades.CodeMirrorTextMarker] = None
  private var allScrollbarAnnOpt       : Option[facades.CodeMirrorScrollbarAnnotation] = None
  private var currentScrollbarAnnOpt   : Option[facades.CodeMirrorScrollbarAnnotation] = None
  private var debounceTimerOpt         : Option[js.timers.SetTimeoutHandle] = None
  private var suppressingEditorChanges : Boolean = false

  private def setHidden(el: html.Element, hidden: Boolean): Unit =
    if (hidden) el.setAttribute("hidden", "")
    else        el.removeAttribute("hidden")

  // Build docked search bar DOM
  private val barElem: html.Div = {
    val div = dom.document.createElement("div").asInstanceOf[html.Div]
    div.className = "fr-cm-search-bar"
    div.setAttribute("role", "search")
    setHidden(div, hidden = true)
    div
  }

  private val toggleReplaceBtn: html.Button = createButton(
    className = "fr-cm-search-btn fr-cm-search-toggle-replace",
    iconClass = Some("fa fa-fw fa-chevron-right"),
    textOpt   = None
  )

  private val findInput: html.Input = createTextInput("fr-cm-search-input fr-cm-search-find-input")
  private val matchCaseBtn: html.Button = createOptionButton("matchCase", "Aa")
  private val wholeWordBtn: html.Button = createOptionButton("wholeWord", "ab")
  private val useRegexBtn: html.Button  = createOptionButton("useRegex", ".*")

  private val statusElem: html.Span = {
    val span = dom.document.createElement("span").asInstanceOf[html.Span]
    span.className = "fr-cm-search-status"
    span.setAttribute("aria-live", "polite")
    span
  }

  private val prevBtn: html.Button  = createButton("fr-cm-search-btn fr-cm-search-prev",  Some("fa fa-fw fa-arrow-up"),   None)
  private val nextBtn: html.Button  = createButton("fr-cm-search-btn fr-cm-search-next",  Some("fa fa-fw fa-arrow-down"), None)
  private val closeBtn: html.Button = createButton("fr-cm-search-btn fr-cm-search-close", Some("fa fa-fw fa-xmark"),      None)

  private val findInputGroup: html.Div = {
    val div = dom.document.createElement("div").asInstanceOf[html.Div]
    div.className = "fr-cm-search-input-group"
    div.appendChild(findInput)
    div.appendChild(matchCaseBtn)
    div.appendChild(wholeWordBtn)
    div.appendChild(useRegexBtn)
    div
  }

  private val findRow: html.Div = {
    val row = dom.document.createElement("div").asInstanceOf[html.Div]
    row.className = "fr-cm-search-row fr-cm-search-find-row"
    row.appendChild(toggleReplaceBtn)
    row.appendChild(findInputGroup)
    row.appendChild(statusElem)

    val nav = dom.document.createElement("div").asInstanceOf[html.Div]
    nav.className = "fr-cm-search-nav"
    nav.appendChild(prevBtn)
    nav.appendChild(nextBtn)
    nav.appendChild(closeBtn)
    row.appendChild(nav)
    row
  }

  private val replaceInput: html.Input    = createTextInput("fr-cm-search-input fr-cm-search-replace-input")
  private val replaceOneBtn: html.Button  = createButton("fr-cm-search-btn fr-cm-search-action fr-cm-search-replace-one", None, Some(i18n.replace))
  private val replaceAllBtn: html.Button  = createButton("fr-cm-search-btn fr-cm-search-action fr-cm-search-replace-all", None, Some(i18n.replaceAll))

  private val replaceRow: html.Div = {
    val row = dom.document.createElement("div").asInstanceOf[html.Div]
    row.className = "fr-cm-search-row fr-cm-search-replace-row"
    setHidden(row, hidden = true)

    val spacer = dom.document.createElement("div").asInstanceOf[html.Div]
    spacer.className = "fr-cm-search-replace-spacer"
    row.appendChild(spacer)

    val inputGroup = dom.document.createElement("div").asInstanceOf[html.Div]
    inputGroup.className = "fr-cm-search-input-group"
    inputGroup.appendChild(replaceInput)
    row.appendChild(inputGroup)

    val actions = dom.document.createElement("div").asInstanceOf[html.Div]
    actions.className = "fr-cm-search-replace-actions"
    actions.appendChild(replaceOneBtn)
    actions.appendChild(replaceAllBtn)
    row.appendChild(actions)
    row
  }

  barElem.appendChild(findRow)
  barElem.appendChild(replaceRow)
  editorElement.insertBefore(barElem, editorElement.firstChild)

  applyI18n()
  updateReadOnlyUI()
  wireEvents()

  def isOpen: Boolean = openState

  def open(showReplace: Boolean): Unit = {
    i18n = SearchI18n.fromElement(editorElement)
    applyI18n()

    val canReplace   = ! isReadOnly()
    val focusInBar   = barElem.contains(dom.document.activeElement)
    if (! openState || ! focusInBar) {
      val selection = Option(editor.getSelection()).getOrElse("")
      if (selection.nonEmpty && ! selection.contains('\n') && selection.length <= MaxPrefillLength)
        findInput.value = selection
    }

    val wasOpen = openState
    openState = true
    setHidden(barElem, hidden = false)
    editorElement.classList.add("fr-cm-search-open")
    onOpenStateChange(true)
    setReplaceExpanded(showReplace && canReplace)
    updateReadOnlyUI()

    if (! wasOpen || ! focusInBar) {
      runSearch(scrollToMatch = true, anchorCursor = Some(Pos.fromJs(editor.getCursor("from"))))
      editor.refresh()
    }

    withInternalFocus { () =>
      if (showReplace && canReplace && findInput.value.nonEmpty) {
        replaceInput.focus()
        replaceInput.select()
      } else {
        findInput.focus()
        findInput.select()
      }
    }
  }

  def close(): Unit =
    if (openState) {
      cancelDebounce()
      openState = false
      setHidden(barElem, hidden = true)
      editorElement.classList.remove("fr-cm-search-open")
      onOpenStateChange(false)
      clearHighlights()
      matches          = Vector.empty
      matchesTruncated = false
      currentIndex     = -1
      currentCompiled   = CompiledQuery.Empty
      lastSearchedQuery = ""
      updateStatusUI()
      editor.refresh()
      withInternalFocus { () =>
        editor.focus()
      }
    }

  def navigate(backwards: Boolean): Unit = {
    if (! openState) {
      val hasSavedQuery = findInput.value.nonEmpty
      open(showReplace = false)
      if (hasSavedQuery && matches.nonEmpty) {
        val cursor  = Pos.fromJs(editor.getCursor(if (backwards) "from" else "to"))
        val nextIdx = stepMatchIndex(matches, currentIndex, cursor, backwards)
        selectMatch(nextIdx, scroll = true)
      }
      return
    }

    if (needsRequery) {
      runSearch(scrollToMatch = true, anchorCursor = Some(Pos.fromJs(editor.getCursor("from"))))
    } else if (matches.isEmpty) {
      if (findInput.value.nonEmpty)
        runSearch(scrollToMatch = true, anchorCursor = Some(Pos.fromJs(editor.getCursor("from"))))
    } else {
      val cursor  = Pos.fromJs(editor.getCursor(if (backwards) "from" else "to"))
      val nextIdx = stepMatchIndex(matches, currentIndex, cursor, backwards)
      selectMatch(nextIdx, scroll = true)
    }
  }

  private def needsRequery: Boolean =
    debounceTimerOpt.isDefined ||
    findInput.value != lastSearchedQuery ||
    options != lastSearchedOptions

  def onEditorChange(): Unit =
    if (openState && ! suppressingEditorChanges)
      scheduleSearch(scrollToMatch = false)

  def onExternalValueUpdate(newValue: String): Unit =
    if (openState) {
      if (newValue.isEmpty) close()
      else                  runSearch(scrollToMatch = false, anchorCursor = None)
    }

  def updateReadOnly(): Unit =
    updateReadOnlyUI()

  def destroy(): Unit = {
    cancelDebounce()
    clearHighlights()
    editorElement.classList.remove("fr-cm-search-open")
    onOpenStateChange(false)
    if (barElem.parentNode != null)
      barElem.parentNode.removeChild(barElem)
  }

  private def createTextInput(className: String): html.Input = {
    val inp = dom.document.createElement("input").asInstanceOf[html.Input]
    inp.`type` = "text"
    inp.className = className
    inp.setAttribute("autocomplete", "off")
    inp.setAttribute("spellcheck", "false")
    inp
  }

  private def createButton(
    className : String,
    iconClass : Option[String],
    textOpt   : Option[String]
  ): html.Button = {
    val btn = dom.document.createElement("button").asInstanceOf[html.Button]
    btn.`type` = "button"
    btn.className = className
    iconClass.foreach { ic =>
      val i = dom.document.createElement("i").asInstanceOf[html.Element]
      i.className = ic
      i.setAttribute("aria-hidden", "true")
      btn.appendChild(i)
    }
    textOpt.foreach { t =>
      btn.textContent = t
    }
    btn
  }

  private def createOptionButton(optionName: String, label: String): html.Button = {
    val btn = createButton(s"fr-cm-search-btn fr-cm-search-option fr-cm-search-option-$optionName", None, Some(label))
    btn.setAttribute("aria-pressed", "false")
    btn
  }

  private def applyI18n(): Unit = {
    val prevHint = if (isAppleOs) "⇧Enter / ⇧⌘G" else "Shift+Enter / Shift+F3"
    val nextHint = if (isAppleOs) "Enter / ⌘G"   else "Enter / F3"

    findInput.placeholder = i18n.find
    findInput.setAttribute("aria-label", i18n.find)
    replaceInput.placeholder = i18n.replace
    replaceInput.setAttribute("aria-label", i18n.replace)

    setButtonLabel(toggleReplaceBtn, i18n.toggleReplace)
    setButtonLabel(matchCaseBtn,     i18n.matchCase)
    setButtonLabel(wholeWordBtn,     i18n.wholeWord)
    setButtonLabel(useRegexBtn,      i18n.useRegex)
    setButtonLabel(prevBtn,          s"${i18n.previousMatch} ($prevHint)", i18n.previousMatch)
    setButtonLabel(nextBtn,          s"${i18n.nextMatch} ($nextHint)",     i18n.nextMatch)
    setButtonLabel(closeBtn,         s"${i18n.close} (Esc)",               i18n.close)

    replaceOneBtn.textContent = i18n.replace
    replaceOneBtn.title       = s"${i18n.replace} (Enter)"
    replaceAllBtn.textContent = i18n.replaceAll
    replaceAllBtn.title       = i18n.replaceAll
  }

  private def setButtonLabel(btn: html.Button, title: String, ariaLabel: String = ""): Unit = {
    btn.title = title
    btn.setAttribute("aria-label", if (ariaLabel.nonEmpty) ariaLabel else title)
  }

  private def updateReadOnlyUI(): Unit = {
    val ro = isReadOnly()
    setHidden(toggleReplaceBtn, hidden = ro)
    if (ro && replaceExpanded)
      setReplaceExpanded(false)
    replaceOneBtn.disabled = ro || matches.isEmpty
    replaceAllBtn.disabled = ro || matches.isEmpty
  }

  private def setReplaceExpanded(expanded: Boolean): Unit = {
    replaceExpanded = expanded && ! isReadOnly()
    setHidden(replaceRow, hidden = ! replaceExpanded)
    toggleReplaceBtn.setAttribute("aria-expanded", replaceExpanded.toString)
    toggleReplaceBtn.querySelectorOpt("i").foreach { icon =>
      icon.className = if (replaceExpanded) "fa fa-fw fa-chevron-down" else "fa fa-fw fa-chevron-right"
    }
    if (openState)
      editor.refresh()
  }

  private def wireEvents(): Unit = {
    findInput.addEventListener("input", (_: dom.Event) => scheduleSearch(scrollToMatch = true))

    findInput.addEventListener("keydown", (e: dom.KeyboardEvent) => {
      if (e.key == "Escape") {
        e.preventDefault()
        e.stopPropagation()
        close()
      } else if (e.key == "Enter" && ! e.metaKey && ! e.ctrlKey && ! e.altKey) {
        e.preventDefault()
        e.stopPropagation()
        // If query changed or debounce is still pending, evaluate immediately instead of stepping stale results
        if (needsRequery)
          runSearch(scrollToMatch = true, anchorCursor = Some(Pos.fromJs(editor.getCursor("from"))))
        else
          navigate(backwards = e.shiftKey)
      } else if (e.key == "Enter" && (e.metaKey || e.ctrlKey)) {
        e.preventDefault()
        e.stopPropagation()
      } else if (isFindShortcut(e, isAppleOs)) {
        e.preventDefault()
        e.stopPropagation()
        findInput.select()
      } else if (isReplaceShortcut(e, isAppleOs)) {
        e.preventDefault()
        e.stopPropagation()
        if (! isReadOnly()) {
          setReplaceExpanded(true)
          withInternalFocus { () =>
            replaceInput.focus()
            replaceInput.select()
          }
        }
      } else {
        isFindNextOrPrevShortcut(e, isAppleOs).foreach { backwards =>
          e.preventDefault()
          e.stopPropagation()
          navigate(backwards)
        }
      }
    })

    replaceInput.addEventListener("keydown", (e: dom.KeyboardEvent) => {
      if (e.key == "Escape") {
        e.preventDefault()
        e.stopPropagation()
        close()
      } else if (e.key == "Enter" && (e.metaKey || e.ctrlKey) && e.altKey) {
        e.preventDefault()
        e.stopPropagation()
        replaceAll()
      } else if (e.key == "Enter" && (e.metaKey || e.ctrlKey)) {
        e.preventDefault()
        e.stopPropagation()
      } else if (e.key == "Enter" && ! e.altKey) {
        e.preventDefault()
        e.stopPropagation()
        replaceCurrent()
      } else if (isFindShortcut(e, isAppleOs)) {
        e.preventDefault()
        e.stopPropagation()
        withInternalFocus { () =>
          findInput.focus()
          findInput.select()
        }
      } else {
        isFindNextOrPrevShortcut(e, isAppleOs).foreach { backwards =>
          e.preventDefault()
          e.stopPropagation()
          navigate(backwards)
        }
      }
    })

    // Prevent Escape or Cmd/Ctrl+Enter on bar buttons from leaking to the enclosing dialog
    barElem.addEventListener("keydown", (e: dom.KeyboardEvent) => {
      if (e.key == "Escape" && openState) {
        e.preventDefault()
        e.stopPropagation()
        close()
      } else if (e.key == "Enter" && (e.metaKey || e.ctrlKey)) {
        e.preventDefault()
        e.stopPropagation()
      }
    })

    toggleReplaceBtn.addEventListener("click", (_: dom.Event) => {
      setReplaceExpanded(! replaceExpanded)
      if (replaceExpanded)
        withInternalFocus { () =>
          replaceInput.focus()
          replaceInput.select()
        }
    })

    matchCaseBtn.addEventListener("click", (_: dom.Event) => toggleOption(matchCase = ! options.matchCase))
    wholeWordBtn.addEventListener("click", (_: dom.Event) => toggleOption(wholeWord = ! options.wholeWord))
    useRegexBtn.addEventListener("click",  (_: dom.Event) => toggleOption(useRegex  = ! options.useRegex))

    prevBtn.addEventListener("click",       (_: dom.Event) => navigate(backwards = true))
    nextBtn.addEventListener("click",       (_: dom.Event) => navigate(backwards = false))
    closeBtn.addEventListener("click",      (_: dom.Event) => close())
    replaceOneBtn.addEventListener("click", (_: dom.Event) => replaceCurrent())
    replaceAllBtn.addEventListener("click", (_: dom.Event) => replaceAll())
  }

  private def toggleOption(
    matchCase : Boolean = options.matchCase,
    wholeWord : Boolean = options.wholeWord,
    useRegex  : Boolean = options.useRegex
  ): Unit = {
    options = SearchOptions(matchCase = matchCase, wholeWord = wholeWord, useRegex = useRegex)
    matchCaseBtn.setAttribute("aria-pressed", options.matchCase.toString)
    wholeWordBtn.setAttribute("aria-pressed", options.wholeWord.toString)
    useRegexBtn.setAttribute("aria-pressed",  options.useRegex.toString)
    matchCaseBtn.toggleClass("is-active", options.matchCase)
    wholeWordBtn.toggleClass("is-active", options.wholeWord)
    useRegexBtn.toggleClass("is-active",  options.useRegex)
    runSearch(scrollToMatch = true, anchorCursor = Some(Pos.fromJs(editor.getCursor("from"))))
  }

  private def cancelDebounce(): Unit = {
    debounceTimerOpt.foreach(js.timers.clearTimeout)
    debounceTimerOpt = None
  }

  private def scheduleSearch(scrollToMatch: Boolean): Unit = {
    cancelDebounce()
    debounceTimerOpt = Some(js.timers.setTimeout(DebounceDelayMs) {
      debounceTimerOpt = None
      if (openState) {
        val anchor = if (scrollToMatch) Some(Pos.fromJs(editor.getCursor("from"))) else None
        runSearch(scrollToMatch = scrollToMatch, anchorCursor = anchor)
      }
    })
  }

  private def runSearch(scrollToMatch: Boolean, anchorCursor: Option[Pos]): Unit = {
    cancelDebounce()
    val query = findInput.value
    lastSearchedQuery   = query
    lastSearchedOptions = options
    currentCompiled     = compileQuery(query, options)
    clearHighlights()

    currentCompiled match {
      case CompiledQuery.Empty =>
        matches          = Vector.empty
        matchesTruncated = false
        currentIndex     = -1
        updateStatusUI()

      case CompiledQuery.InvalidRegex(_) =>
        matches          = Vector.empty
        matchesTruncated = false
        currentIndex     = -1
        updateStatusUI()

      case valid: CompiledQuery.Valid =>
        val (found, truncated) = findMatches(editor.getValue(), valid)
        matches          = found
        matchesTruncated = truncated

        if (matches.nonEmpty) {
          applyAllMatchesHighlights(valid)
          val targetIdx = anchorCursor match {
            case Some(cursor) => nearestMatchIndex(matches, cursor)
            case None         =>
              if (currentIndex >= 0 && currentIndex < matches.size) currentIndex
              else nearestMatchIndex(matches, Pos.fromJs(editor.getCursor("from")))
          }
          selectMatch(targetIdx, scroll = scrollToMatch)
        } else {
          currentIndex = -1
          updateStatusUI()
        }
    }
  }

  private def applyAllMatchesHighlights(valid: CompiledQuery.Valid): Unit =
    editor.operation { () =>
      if (! valid.multiline) {
        val overlay = createSearchOverlay(valid.regex)
        editor.addOverlay(overlay)
        overlayOpt = Some(overlay)
      } else {
        multilineMarks = matches.take(MaxMultilineMarks).toList.map { m =>
          editor.markText(m.from.toJs, m.to.toJs, js.Dynamic.literal(className = "cm-fr-cm-search-match"))
        }
      }

      if (! js.isUndefined(editor.asInstanceOf[js.Dynamic].annotateScrollbar)) {
        val ann = editor.annotateScrollbar(js.Dynamic.literal(className = "fr-cm-search-match-scrollbar"))
        ann.update(
          matches.take(MaxScrollbarMarks).map { m =>
            js.Dynamic.literal(from = m.from.toJs, to = m.to.toJs).asInstanceOf[js.Object]
          }.toJSArray
        )
        allScrollbarAnnOpt = Some(ann)
      }
    }

  private def createSearchOverlay(regex: js.RegExp): js.Object = {
    val lineRegex = new js.RegExp(regex.source, if (options.matchCase) "g" else "gi")
    js.Dynamic.literal(
      token = { (stream: js.Dynamic) =>
        val str = stream.string.asInstanceOf[String]
        val pos = stream.pos.asInstanceOf[Int]
        lineRegex.lastIndex = pos
        val m = lineRegex.exec(str)
        if (m != null && m.index == pos) {
          val len = m(0).map(_.length).getOrElse(0)
          stream.pos = pos + (if (len > 0) len else 1)
          if (len > 0) "fr-cm-search-match" else null
        } else if (m != null) {
          stream.pos = m.index
          null
        } else {
          stream.skipToEnd()
          null
        }
      }: js.Function1[js.Dynamic, js.Any]
    )
  }

  private def selectMatch(index: Int, scroll: Boolean): Unit = {
    clearCurrentMatchHighlight()
    currentIndex = index

    if (index >= 0 && index < matches.size) {
      val m = matches(index)
      editor.operation { () =>
        currentMatchMarkOpt = Some(
          editor.markText(m.from.toJs, m.to.toJs, js.Dynamic.literal(className = "fr-cm-search-match-current"))
        )
        if (scroll) {
          editor.setSelection(m.from.toJs, m.to.toJs)
          editor.scrollIntoView(js.Dynamic.literal(from = m.from.toJs, to = m.to.toJs), 40.0)
        }
        if (! js.isUndefined(editor.asInstanceOf[js.Dynamic].annotateScrollbar)) {
          val ann = editor.annotateScrollbar(js.Dynamic.literal(className = "fr-cm-search-match-current-scrollbar"))
          ann.update(js.Array(js.Dynamic.literal(from = m.from.toJs, to = m.to.toJs).asInstanceOf[js.Object]))
          currentScrollbarAnnOpt = Some(ann)
        }
      }
    }

    updateStatusUI()
  }

  private def replaceCurrent(): Unit = {
    if (isReadOnly()) return
    if (needsRequery)
      runSearch(scrollToMatch = false, anchorCursor = None)
    if (matches.isEmpty) return
    currentCompiled match {
      case valid: CompiledQuery.Valid =>
        val idx =
          if (currentIndex >= 0 && currentIndex < matches.size) currentIndex
          else nearestMatchIndex(matches, Pos.fromJs(editor.getCursor("from")))
        if (idx >= 0) {
          val m           = matches(idx)
          val text        = editor.getValue()
          val lineOffsets = computeLineOffsets(text)
          val fromOffset  = lineOffsets(m.from.line) + m.from.ch
          val toOffset    = lineOffsets(m.to.line)   + m.to.ch
          val matchedText = text.substring(fromOffset, toOffset)
          val replacement = computeReplacement(matchedText, replaceInput.value, valid, options.useRegex)

          val afterPos = {
            val replacedLines = replacement.split("\n", -1)
            if (replacedLines.length == 1)
              Pos(m.from.line, m.from.ch + replacement.length)
            else
              Pos(m.from.line + replacedLines.length - 1, replacedLines.last.length)
          }

          suppressingEditorChanges = true
          try {
            editor.replaceRange(replacement, m.from.toJs, m.to.toJs, "+replace")
          } finally {
            suppressingEditorChanges = false
          }

          runSearch(scrollToMatch = true, anchorCursor = Some(afterPos))
        }
      case _ =>
    }
  }

  private def replaceAll(): Unit = {
    if (isReadOnly()) return
    if (needsRequery)
      runSearch(scrollToMatch = false, anchorCursor = None)
    if (matches.isEmpty) return
    currentCompiled match {
      case valid: CompiledQuery.Valid =>
        val text        = editor.getValue()
        val lineOffsets = computeLineOffsets(text)
        val origin      = s"+replaceAll-${js.Date.now().toLong}"

        suppressingEditorChanges = true
        try {
          editor.operation { () =>
            // Replace in reverse order so earlier match positions remain valid
            matches.reverseIterator.foreach { m =>
              val fromOffset  = lineOffsets(m.from.line) + m.from.ch
              val toOffset    = lineOffsets(m.to.line)   + m.to.ch
              val matchedText = text.substring(fromOffset, toOffset)
              val replacement = computeReplacement(matchedText, replaceInput.value, valid, options.useRegex)
              editor.replaceRange(replacement, m.from.toJs, m.to.toJs, origin)
            }
          }
        } finally {
          suppressingEditorChanges = false
        }

        runSearch(scrollToMatch = false, anchorCursor = None)
      case _ =>
    }
  }

  private def clearCurrentMatchHighlight(): Unit = {
    currentMatchMarkOpt.foreach(_.clear())
    currentMatchMarkOpt = None
    currentScrollbarAnnOpt.foreach(_.clear())
    currentScrollbarAnnOpt = None
  }

  private def clearHighlights(): Unit = {
    clearCurrentMatchHighlight()
    overlayOpt.foreach(editor.removeOverlay)
    overlayOpt = None
    multilineMarks.foreach(_.clear())
    multilineMarks = Nil
    allScrollbarAnnOpt.foreach(_.clear())
    allScrollbarAnnOpt = None
  }

  private def updateStatusUI(): Unit = {
    val hasMatches = matches.nonEmpty
    prevBtn.disabled       = ! hasMatches
    nextBtn.disabled       = ! hasMatches
    replaceOneBtn.disabled = isReadOnly() || ! hasMatches
    replaceAllBtn.disabled = isReadOnly() || ! hasMatches

    currentCompiled match {
      case CompiledQuery.Empty =>
        statusElem.textContent = ""
        statusElem.title       = ""
        findInputGroup.classList.remove("is-no-matches")
        findInputGroup.classList.remove("is-invalid-regex")

      case CompiledQuery.InvalidRegex(msg) =>
        statusElem.textContent = i18n.invalidRegex
        statusElem.title       = msg
        findInputGroup.classList.remove("is-no-matches")
        findInputGroup.classList.add("is-invalid-regex")

      case _: CompiledQuery.Valid =>
        statusElem.textContent = formatCount(currentIndex, matches.size, matchesTruncated, i18n)
        statusElem.title       = ""
        findInputGroup.classList.remove("is-invalid-regex")
        findInputGroup.toggleClass("is-no-matches", ! hasMatches)
    }
  }
}
