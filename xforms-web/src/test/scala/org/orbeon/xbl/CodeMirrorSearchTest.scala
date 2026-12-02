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
import org.orbeon.xbl.CodeMirrorSearch.*
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalatest.funspec.AnyFunSpecLike

import scala.collection.mutable
import scala.scalajs.js


class CodeMirrorSearchTest extends AnyFunSpecLike {

  private class MockCodeMirror(initialValue: String, wrapperElem: html.Element) extends js.Object {
    var value            : String = initialValue
    var selectionFrom    : Pos    = Pos(0, 0)
    var selectionTo      : Pos    = Pos(0, 0)
    var refreshCount     : Int    = 0
    var focusCount       : Int    = 0
    var overlays         : mutable.ListBuffer[js.Object] = mutable.ListBuffer.empty
    var activeMarks      : mutable.ListBuffer[(Pos, Pos, String)] = mutable.ListBuffer.empty
    var scrolledRanges   : mutable.ListBuffer[(Pos, Pos)] = mutable.ListBuffer.empty
    var scrollbarUpdates : mutable.Map[String, Int] = mutable.Map.empty

    def getValue(): String = value
    def setValue(v: String): Unit = value = v
    def refresh(): Unit = refreshCount += 1
    def focus(): Unit = focusCount += 1
    def getWrapperElement(): html.Element = wrapperElem

    def getSelection(): String = {
      if (selectionFrom == selectionTo) ""
      else {
        val offsets = computeLineOffsets(value)
        value.substring(offsets(selectionFrom.line) + selectionFrom.ch, offsets(selectionTo.line) + selectionTo.ch)
      }
    }

    def getCursor(start: js.UndefOr[String] = js.undefined): facades.CodeMirrorPos =
      if (start.contains("to")) selectionTo.toJs else selectionFrom.toJs

    def setSelection(anchor: facades.CodeMirrorPos, head: facades.CodeMirrorPos): Unit = {
      selectionFrom = Pos.fromJs(anchor)
      selectionTo   = Pos.fromJs(head)
    }

    def scrollIntoView(range: js.Object, margin: js.UndefOr[Double] = js.undefined): Unit = {
      val dyn = range.asInstanceOf[js.Dynamic]
      scrolledRanges += (Pos.fromJs(dyn.from.asInstanceOf[facades.CodeMirrorPos]) -> Pos.fromJs(dyn.to.asInstanceOf[facades.CodeMirrorPos]))
    }

    def replaceRange(
      replacement: String,
      from       : facades.CodeMirrorPos,
      to         : facades.CodeMirrorPos,
      origin     : js.UndefOr[String] = js.undefined
    ): Unit = {
      val offsets    = computeLineOffsets(value)
      val fromOffset = offsets(from.line) + from.ch
      val toOffset   = offsets(to.line)   + to.ch
      value = value.substring(0, fromOffset) + replacement + value.substring(toOffset)
    }

    def markText(from: facades.CodeMirrorPos, to: facades.CodeMirrorPos, options: js.Object): facades.CodeMirrorTextMarker = {
      val cls   = options.asInstanceOf[js.Dynamic].className.asInstanceOf[String]
      val entry = (Pos.fromJs(from), Pos.fromJs(to), cls)
      activeMarks += entry
      js.Dynamic.literal(
        clear = (() => {
          val idx = activeMarks.indexOf(entry)
          if (idx >= 0) activeMarks.remove(idx)
          ()
        }): js.Function0[Unit]
      ).asInstanceOf[facades.CodeMirrorTextMarker]
    }

    def addOverlay(overlay: js.Object): Unit = overlays += overlay
    def removeOverlay(overlay: js.Object): Unit = {
      val idx = overlays.indexOf(overlay)
      if (idx >= 0) overlays.remove(idx)
    }

    def operation[T](f: js.Function0[T]): T = f()

    def annotateScrollbar(options: js.Object): facades.CodeMirrorScrollbarAnnotation = {
      val cls = options.asInstanceOf[js.Dynamic].className.asInstanceOf[String]
      js.Dynamic.literal(
        update = ((anns: js.Array[js.Object]) => {
          scrollbarUpdates(cls) = anns.length
        }): js.Function1[js.Array[js.Object], Unit],
        clear = (() => {
          scrollbarUpdates -= cls
        }): js.Function0[Unit]
      ).asInstanceOf[facades.CodeMirrorScrollbarAnnotation]
    }
  }

  private def keyEvent(
    key      : String,
    metaKey  : Boolean = false,
    ctrlKey  : Boolean = false,
    altKey   : Boolean = false,
    shiftKey : Boolean = false
  ): dom.KeyboardEvent = {
    val init = js.Dynamic.literal(
      key        = key,
      metaKey    = metaKey,
      ctrlKey    = ctrlKey,
      altKey     = altKey,
      shiftKey   = shiftKey,
      bubbles    = true,
      cancelable = true
    ).asInstanceOf[dom.KeyboardEventInit]
    new dom.KeyboardEvent("keydown", init)
  }

  describe("CodeMirrorSearch pure matching and navigation") {

    it("matches case-insensitively by default and respects Match Case") {
      val text = "<xf:input id='Foo'/>\n<xf:input id='foo'/>\n<xf:input id='FOO'/>"

      val insensitive = compileQuery("foo", SearchOptions()).asInstanceOf[CompiledQuery.Valid]
      val (m1, _)     = findMatches(text, insensitive)
      assert(m1 == Vector(
        MatchRange(Pos(0, 14), Pos(0, 17)),
        MatchRange(Pos(1, 14), Pos(1, 17)),
        MatchRange(Pos(2, 14), Pos(2, 17))
      ))

      val sensitive = compileQuery("Foo", SearchOptions(matchCase = true)).asInstanceOf[CompiledQuery.Valid]
      val (m2, _)   = findMatches(text, sensitive)
      assert(m2 == Vector(MatchRange(Pos(0, 14), Pos(0, 17))))
    }

    it("respects Whole Word for both word tokens and XML tag fragments") {
      val text = "<xf:input ref='input-1'>input</xf:input>\n<xf:input2/>"

      val wholeWord = compileQuery("input", SearchOptions(wholeWord = true)).asInstanceOf[CompiledQuery.Valid]
      val (m1, _)   = findMatches(text, wholeWord)
      assert(m1.size == 4) // xf:input, input-1, >input<, /xf:input — NOT xf:input2

      val tagQuery = compileQuery("<xf:input", SearchOptions(wholeWord = true)).asInstanceOf[CompiledQuery.Valid]
      val (m2, _)  = findMatches(text, tagQuery)
      assert(m2 == Vector(MatchRange(Pos(0, 0), Pos(0, 9))))
    }

    it("supports regular expressions, invalid regex reporting, and avoids infinite loops on zero-length matches") {
      val invalid = compileQuery("[unclosed", SearchOptions(useRegex = true))
      assert(invalid.isInstanceOf[CompiledQuery.InvalidRegex])

      val text  = "line1\nline2\nline3"
      val valid = compileQuery("line(\\d)", SearchOptions(useRegex = true)).asInstanceOf[CompiledQuery.Valid]
      val (matches, _) = findMatches(text, valid)
      assert(matches.size == 3)

      // Zero-length regex such as ^ or a* must terminate cleanly without returning empty matches
      val zeroLen = compileQuery("^", SearchOptions(useRegex = true)).asInstanceOf[CompiledQuery.Valid]
      val (emptyMatches, _) = findMatches(text, zeroLen)
      assert(emptyMatches.isEmpty)
    }

    it("keeps literal replacement verbatim (preserving XPath $variables) and expands groups in regex mode") {
      val literalCompiled = compileQuery("foo", SearchOptions(useRegex = false)).asInstanceOf[CompiledQuery.Valid]
      assert(computeReplacement("foo", "$form-resources/$1", literalCompiled, useRegex = false) == "$form-resources/$1")

      val regexCompiled = compileQuery("id=\"(\\w+)\"", SearchOptions(useRegex = true)).asInstanceOf[CompiledQuery.Valid]
      assert(computeReplacement("id=\"name\"", "name=\"$1\"", regexCompiled, useRegex = true) == "name=\"name\"")
    }

    it("computes nearest match and steps forward/backward with wrap-around") {
      val matches = Vector(
        MatchRange(Pos(0, 2), Pos(0, 5)),
        MatchRange(Pos(2, 0), Pos(2, 3)),
        MatchRange(Pos(5, 4), Pos(5, 7))
      )

      assert(nearestMatchIndex(matches, Pos(0, 0)) == 0)
      assert(nearestMatchIndex(matches, Pos(1, 0)) == 1)
      assert(nearestMatchIndex(matches, Pos(9, 0)) == 0) // wrap around

      // Stepping from current match
      assert(stepMatchIndex(matches, 0, Pos(0, 5), backwards = false) == 1)
      assert(stepMatchIndex(matches, 2, Pos(5, 7), backwards = false) == 0) // wrap forward
      assert(stepMatchIndex(matches, 0, Pos(0, 2), backwards = true)  == 2) // wrap backward

      // Stepping after user moved cursor elsewhere
      assert(stepMatchIndex(matches, 0, Pos(3, 0), backwards = false) == 2)
      assert(stepMatchIndex(matches, 0, Pos(3, 0), backwards = true)  == 1)
    }

    it("truncates match collection at maxMatches and formats counter strings") {
      val text     = "a " * 20
      val compiled = compileQuery("a", SearchOptions()).asInstanceOf[CompiledQuery.Valid]
      val (matches, truncated) = findMatches(text, compiled, maxMatches = 5)
      assert(matches.size == 5)
      assert(truncated)
      assert(formatCount(2, matches.size, truncated, SearchI18n.Default) == "3 of 5+")
      assert(formatCount(-1, 0, truncated = false, SearchI18n.Default)   == "No results")
    }
  }

  describe("CodeMirrorSearchBar DOM and keyboard behavior") {

    def setupBar(
      initialValue : String,
      readOnly     : Boolean = false,
      isAppleOs    : Boolean = true
    ): (html.Div, MockCodeMirror, CodeMirrorSearchBar) = {
      val editorElem = dom.document.createElement("div").asInstanceOf[html.Div]
      val cmWrapper  = dom.document.createElement("div").asInstanceOf[html.Div]
      editorElem.appendChild(cmWrapper)
      dom.document.body.appendChild(editorElem)

      var ro = readOnly
      val mockCm = new MockCodeMirror(initialValue, cmWrapper)
      val bar = new CodeMirrorSearchBar(
        editorElement     = editorElem,
        editor            = mockCm.asInstanceOf[facades.CodeMirror],
        isReadOnly        = () => ro,
        isAppleOs         = isAppleOs,
        withInternalFocus = f => f()
      )
      (editorElem, mockCm, bar)
    }

    it("opens, pre-fills selection, highlights all matches and active match, and navigates on Enter / Shift+Enter") {
      val (editorElem, mockCm, bar) = setupBar("<xf:input id='a'/>\n<xf:input id='b'/>\n<xf:input id='c'/>")
      try {
        mockCm.selectionFrom = Pos(0, 4)
        mockCm.selectionTo   = Pos(0, 9) // "input"

        bar.open(showReplace = false)
        assert(bar.isOpen)
        assert(editorElem.classList.contains("fr-cm-search-open"))

        val findInput = editorElem.querySelector(".fr-cm-search-find-input").asInstanceOf[html.Input]
        val status    = editorElem.querySelector(".fr-cm-search-status").asInstanceOf[html.Span]

        assert(findInput.value == "input")
        assert(status.textContent == "1 of 3")
        assert(mockCm.overlays.size == 1)
        assert(mockCm.activeMarks.exists { case (from, to, cls) => from == Pos(0, 4) && to == Pos(0, 9) && cls == "fr-cm-search-match-current" })
        assert(mockCm.scrollbarUpdates.get("fr-cm-search-match-scrollbar").contains(3))
        assert(mockCm.scrollbarUpdates.get("fr-cm-search-match-current-scrollbar").contains(1))

        // Enter navigates to match 2 and keeps bar open
        findInput.dispatchEvent(keyEvent("Enter"))
        assert(bar.isOpen)
        assert(status.textContent == "2 of 3")
        assert(mockCm.selectionFrom == Pos(1, 4))

        // Shift+Enter navigates back to match 1
        findInput.dispatchEvent(keyEvent("Enter", shiftKey = true))
        assert(status.textContent == "1 of 3")
        assert(mockCm.selectionFrom == Pos(0, 4))

        // Escape closes bar, clears highlights, and stops propagation
        var bubbledToParent = false
        editorElem.addEventListener("keydown", (_: dom.Event) => bubbledToParent = true)
        val escEvent = keyEvent("Escape")
        findInput.dispatchEvent(escEvent)
        assert(! bar.isOpen)
        assert(! editorElem.classList.contains("fr-cm-search-open"))
        assert(escEvent.defaultPrevented)
        assert(! bubbledToParent)
        assert(mockCm.overlays.isEmpty)
        assert(mockCm.activeMarks.isEmpty)
        assert(mockCm.scrollbarUpdates.isEmpty)
      } finally {
        bar.destroy()
        dom.document.body.removeChild(editorElem)
      }
    }

    it("supports Replace and Replace All and hides Replace in read-only mode") {
      val (editorElem, mockCm, bar) = setupBar("foo bar foo baz foo")
      try {
        bar.open(showReplace = true)
        val findInput     = editorElem.querySelector(".fr-cm-search-find-input").asInstanceOf[html.Input]
        val replaceInput  = editorElem.querySelector(".fr-cm-search-replace-input").asInstanceOf[html.Input]
        val replaceRow    = editorElem.querySelector(".fr-cm-search-replace-row").asInstanceOf[html.Div]
        val replaceAllBtn = editorElem.querySelector(".fr-cm-search-replace-all").asInstanceOf[html.Button]
        val status        = editorElem.querySelector(".fr-cm-search-status").asInstanceOf[html.Span]

        assert(! replaceRow.hasAttribute("hidden"))

        findInput.value = "foo"
        // Trigger immediate evaluation via Enter after changing input
        findInput.dispatchEvent(keyEvent("Enter"))
        assert(status.textContent == "1 of 3")

        // Replace first match via Enter in replace input
        replaceInput.value = "$qux"
        replaceInput.dispatchEvent(keyEvent("Enter"))
        assert(mockCm.value == "$qux bar foo baz foo")
        assert(status.textContent == "1 of 2")

        // Replace All remaining matches
        replaceAllBtn.click()
        assert(mockCm.value == "$qux bar $qux baz $qux")
        assert(status.textContent == "No results")
      } finally {
        bar.destroy()
        dom.document.body.removeChild(editorElem)
      }

      // Read-only editor must keep Replace hidden
      val (roElem, _, roBar) = setupBar("foo", readOnly = true)
      try {
        roBar.open(showReplace = true)
        val toggleBtn  = roElem.querySelector(".fr-cm-search-toggle-replace").asInstanceOf[html.Button]
        val replaceRow = roElem.querySelector(".fr-cm-search-replace-row").asInstanceOf[html.Div]
        assert(toggleBtn.hasAttribute("hidden"))
        assert(replaceRow.hasAttribute("hidden"))
      } finally {
        roBar.destroy()
        dom.document.body.removeChild(roElem)
      }
    }

    it("prevents Cmd/Ctrl+Enter inside the search bar from bubbling to an enclosing dialog") {
      val (editorElem, _, bar) = setupBar("hello world")
      try {
        bar.open(showReplace = true)
        val findInput    = editorElem.querySelector(".fr-cm-search-find-input").asInstanceOf[html.Input]
        val replaceInput = editorElem.querySelector(".fr-cm-search-replace-input").asInstanceOf[html.Input]

        var bubbled = false
        editorElem.addEventListener("keydown", (_: dom.Event) => bubbled = true)

        val e1 = keyEvent("Enter", metaKey = true)
        findInput.dispatchEvent(e1)
        assert(e1.defaultPrevented && ! bubbled)

        val e2 = keyEvent("Enter", ctrlKey = true)
        replaceInput.dispatchEvent(e2)
        assert(e2.defaultPrevented && ! bubbled)
      } finally {
        bar.destroy()
        dom.document.body.removeChild(editorElem)
      }
    }

    it("recognizes macOS and Windows/Linux find, replace, and navigation shortcuts") {
      assert(isFindShortcut(keyEvent("f", metaKey = true), isAppleOs = true))
      assert(! isFindShortcut(keyEvent("f", ctrlKey = true), isAppleOs = true))
      assert(isFindShortcut(keyEvent("f", ctrlKey = true), isAppleOs = false))

      // macOS Option+F produces 'ƒ' as event.key, so code/keyCode fallback must match
      val macOptF = new dom.KeyboardEvent("keydown", js.Dynamic.literal(
        key = "ƒ", code = "KeyF", metaKey = true, altKey = true
      ).asInstanceOf[dom.KeyboardEventInit])
      assert(isReplaceShortcut(macOptF, isAppleOs = true))
      assert(isReplaceShortcut(keyEvent("h", ctrlKey = true), isAppleOs = false))
      assert(isReplaceShortcut(keyEvent("F", ctrlKey = true, shiftKey = true), isAppleOs = false))

      assert(isFindNextOrPrevShortcut(keyEvent("g", metaKey = true), isAppleOs = true).contains(false))
      assert(isFindNextOrPrevShortcut(keyEvent("G", metaKey = true, shiftKey = true), isAppleOs = true).contains(true))
      assert(isFindNextOrPrevShortcut(keyEvent("F3"), isAppleOs = false).contains(false))
      assert(isFindNextOrPrevShortcut(keyEvent("F3", shiftKey = true), isAppleOs = false).contains(true))
      assert(isFindNextOrPrevShortcut(keyEvent("g", ctrlKey = true), isAppleOs = false).contains(false))
    }

    it("toggles Match Case, Whole Word, and Regex buttons and displays invalid regex state") {
      val (editorElem, _, bar) = setupBar("Foo foo foobar")
      try {
        bar.open(showReplace = false)
        val findInput = editorElem.querySelector(".fr-cm-search-find-input").asInstanceOf[html.Input]
        val status    = editorElem.querySelector(".fr-cm-search-status").asInstanceOf[html.Span]
        val group     = editorElem.querySelector(".fr-cm-search-input-group").asInstanceOf[html.Div]
        val caseBtn   = editorElem.querySelector(".fr-cm-search-option-matchCase").asInstanceOf[html.Button]
        val wordBtn   = editorElem.querySelector(".fr-cm-search-option-wholeWord").asInstanceOf[html.Button]
        val regexBtn  = editorElem.querySelector(".fr-cm-search-option-useRegex").asInstanceOf[html.Button]

        findInput.value = "foo"
        findInput.dispatchEvent(keyEvent("Enter"))
        assert(status.textContent == "1 of 3")

        wordBtn.click()
        assert(wordBtn.getAttribute("aria-pressed") == "true")
        assert(status.textContent == "1 of 2")

        caseBtn.click()
        assert(caseBtn.getAttribute("aria-pressed") == "true")
        assert(status.textContent == "1 of 1")

        regexBtn.click()
        findInput.value = "[bad"
        findInput.dispatchEvent(keyEvent("Enter"))
        assert(status.textContent == "Invalid regular expression")
        assert(group.classList.contains("is-invalid-regex"))
      } finally {
        bar.destroy()
        dom.document.body.removeChild(editorElem)
      }
    }
  }
}
