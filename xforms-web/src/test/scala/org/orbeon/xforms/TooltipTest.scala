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
package org.orbeon.xforms

import org.orbeon.xforms.facade.{Bootstrap, BootstrapTip}
import org.scalajs.dom
import org.scalajs.dom.{MouseEvent, MouseEventInit, html}
import org.scalatest.funspec.AnyFunSpecLike

import scala.collection.mutable
import scala.scalajs.js
import scala.scalajs.js.Dynamic.global as g


class TooltipTest extends AnyFunSpecLike {

  private var nextTipUid: Int = 0
  private val mockInstances = mutable.Map.empty[dom.Element, MockTooltipInstance]

  private class MockTooltipInstance(val target: dom.Element, val config: js.Dynamic) extends js.Object {
    var shown          : Boolean = false
    var enabled        : Boolean = true
    var disposed       : Boolean = false
    var showCallCount  : Int     = 0
    var updateCallCount: Int     = 0
    var title          : String  = Option(config.title).map(_.toString).getOrElse("")

    def show(): Unit = {
      shown = true
      showCallCount += 1
      nextTipUid += 1
      val suffix = if (target.id.nonEmpty) target.id else nextTipUid.toString
      val tipId  = s"tooltip-$suffix"
      target.setAttribute("aria-describedby", tipId)
      val tipElem = dom.document.createElement("div").asInstanceOf[html.Div]
      tipElem.id = tipId
      tipElem.className = "tooltip show"
      val innerElem = dom.document.createElement("div").asInstanceOf[html.Div]
      innerElem.className = "tooltip-inner"
      innerElem.innerHTML = title
      tipElem.appendChild(innerElem)
      dom.document.body.appendChild(tipElem)
    }

    def hide(): Unit = {
      shown = false
      val tipId = target.getAttribute("aria-describedby")
      if (tipId != null) {
        target.removeAttribute("aria-describedby")
        Option(dom.document.getElementById(tipId)).foreach(el => el.parentNode.removeChild(el))
      }
    }

    def enable(): Unit =
      enabled = true

    def disable(): Unit =
      enabled = false

    def dispose(): Unit = {
      disposed = true
      hide()
      mockInstances -= target
    }

    def setContent(content: js.Dictionary[js.Any]): Unit = {
      updateCallCount += 1
      content.get(".tooltip-inner").foreach { newTitle =>
        title = if (newTitle != null) newTitle.toString else ""
        val tipId = target.getAttribute("aria-describedby")
        if (tipId != null) {
          Option(dom.document.getElementById(tipId)).foreach { tipElem =>
            Option(tipElem.querySelector(".tooltip-inner")).foreach(_.innerHTML = title)
          }
        }
      }
    }

    def resolvedPopperConfig: js.Dynamic = {
      val basePlacement =
        if (js.typeOf(config.placement) == "function")
          config.placement.apply().asInstanceOf[String]
        else if (! js.isUndefined(config.placement))
          config.placement.asInstanceOf[String]
        else
          "top"

      val defaultFallbacks =
        if (! js.isUndefined(config.fallbackPlacements))
          config.fallbackPlacements
        else
          js.Array("top", "right", "bottom", "left")

      val defaultBsConfig = js.Dynamic.literal(
        placement = basePlacement,
        modifiers = js.Array(
          js.Dynamic.literal(
            name    = "flip",
            options = js.Dynamic.literal(fallbackPlacements = defaultFallbacks)
          )
        )
      )

      if (js.typeOf(config.popperConfig) == "function")
        config.popperConfig.apply(defaultBsConfig).asInstanceOf[js.Dynamic]
      else
        defaultBsConfig
    }

    def effectivePlacement: String =
      resolvedPopperConfig.placement.asInstanceOf[String]

    def effectiveFallbacks: List[String] =
      resolvedPopperConfig
        .modifiers
        .asInstanceOf[js.Array[js.Dynamic]]
        .find(_.name.asInstanceOf[String] == "flip")
        .map(_.options.fallbackPlacements.asInstanceOf[js.Array[String]].toList)
        .getOrElse(Nil)
  }

  private def setupBootstrapMock(): Unit = {
    mockInstances.clear()

    val mockTooltipCtor = js.Dynamic.literal(
      getOrCreateInstance = { (element: dom.Element, configuration: js.Object) =>
        mockInstances.getOrElseUpdate(element, new MockTooltipInstance(element, configuration.asInstanceOf[js.Dynamic]))
      }: js.Function2[dom.Element, js.Object, MockTooltipInstance],
      getInstance = { (element: dom.Element) =>
        mockInstances.get(element).orNull
      }: js.Function1[dom.Element, MockTooltipInstance]
    )

    if (js.isUndefined(g.window.ORBEON))
      g.window.ORBEON = new js.Object
    val orbeon = g.window.ORBEON.asInstanceOf[js.Dynamic]
    orbeon.bootstrap = js.Dynamic.literal(
      Tooltip = mockTooltipCtor,
      Popover = js.Dynamic.literal()
    )
  }

  private def getMockInstance(element: dom.Element): Option[MockTooltipInstance] =
    mockInstances.get(element)

  private def fireHoverMove(fromOpt: Option[dom.EventTarget], toOpt: Option[dom.EventTarget]): Unit = {
    fromOpt.foreach { fromEl =>
      val outEv = new MouseEvent("mouseout", new MouseEventInit {
        bubbles       = true
        relatedTarget = (toOpt.orNull: dom.EventTarget)
      })
      fromEl.dispatchEvent(outEv)
      XFormsUiEventHandlers.mouseout(outEv)
    }
    toOpt.foreach { toEl =>
      val overEv = new MouseEvent("mouseover", new MouseEventInit {
        bubbles       = true
        relatedTarget = (fromOpt.orNull: dom.EventTarget)
      })
      toEl.dispatchEvent(overEv)
      XFormsUiEventHandlers.mouseover(overEv)
    }
  }

  describe("XFormsUiEvents.showToolTip") {

    it("must set dictionary entry to null when message is empty") {
      setupBootstrapMock()
      val dict = js.Dictionary.empty[BootstrapTip]
      val control = dom.document.createElement("div").asInstanceOf[html.Div]
      control.id = "my-control"
      val target = dom.document.createElement("input").asInstanceOf[html.Input]
      target.id = "my-target"
      control.appendChild(target)
      dom.document.body.appendChild(control)

      XFormsUiEvents.showToolTip(dict, control, target, "")

      assert(dict.contains("my-control"))
      assert(dict("my-control") == null)
      assert(getMockInstance(target).isEmpty)
    }

    it("must create, show, and register tooltip when message is non-empty") {
      setupBootstrapMock()
      val dict = js.Dictionary.empty[BootstrapTip]
      val control = dom.document.createElement("div").asInstanceOf[html.Div]
      control.id = "ctrl-1"
      val target = dom.document.createElement("input").asInstanceOf[html.Input]
      target.id = "target-1"
      control.appendChild(target)
      dom.document.body.appendChild(control)

      XFormsUiEvents.showToolTip(dict, control, target, "Hello Tooltip")

      val tip = dict("ctrl-1")
      assert(tip != null)
      assert(tip.target eq target)

      val mock = getMockInstance(target).get
      assert(mock.shown)
      assert(mock.title == "Hello Tooltip")
      assert(tip.element != null)
      assert(tip.element.classList.contains("tooltip"))
    }

    it("must update message and re-show when hovered again on same target") {
      setupBootstrapMock()
      val dict = js.Dictionary.empty[BootstrapTip]
      val control = dom.document.createElement("div").asInstanceOf[html.Div]
      control.id = "ctrl-2"
      val target = dom.document.createElement("input").asInstanceOf[html.Input]
      target.id = "target-2"
      control.appendChild(target)
      dom.document.body.appendChild(control)

      XFormsUiEvents.showToolTip(dict, control, target, "Initial message")
      val mock = getMockInstance(target).get
      assert(mock.title == "Initial message")

      // Mouse leaves (simulating hide)
      mock.hide()
      assert(! mock.shown)

      // Hover again with updated message
      XFormsUiEvents.showToolTip(dict, control, target, "Updated message")
      assert(mock.shown)
      assert(mock.title == "Updated message")
    }

    it("must destroy old tooltip and create new one when target changes") {
      setupBootstrapMock()
      val dict = js.Dictionary.empty[BootstrapTip]
      val control = dom.document.createElement("div").asInstanceOf[html.Div]
      control.id = "ctrl-3"
      val target1 = dom.document.createElement("input").asInstanceOf[html.Input]
      target1.id = "target-3a"
      val target2 = dom.document.createElement("span").asInstanceOf[html.Span]
      target2.id = "target-3b"
      control.appendChild(target1)
      control.appendChild(target2)
      dom.document.body.appendChild(control)

      XFormsUiEvents.showToolTip(dict, control, target1, "Tip on 1")
      val mock1 = getMockInstance(target1).get
      assert(mock1.shown)

      // Now hover on target2
      XFormsUiEvents.showToolTip(dict, control, target2, "Tip on 2")
      assert(mock1.disposed)

      val tip2 = dict("ctrl-3")
      assert(tip2.target eq target2)
      val mock2 = getMockInstance(target2).get
      assert(mock2.shown)
      assert(mock2.title == "Tip on 2")
    }

    it("must destroy existing tooltip and set dictionary entry to null if message becomes empty") {
      setupBootstrapMock()
      val dict = js.Dictionary.empty[BootstrapTip]
      val control = dom.document.createElement("div").asInstanceOf[html.Div]
      control.id = "ctrl-4"
      val target = dom.document.createElement("input").asInstanceOf[html.Input]
      target.id = "target-4"
      control.appendChild(target)
      dom.document.body.appendChild(control)

      XFormsUiEvents.showToolTip(dict, control, target, "Some tip")
      val mock = getMockInstance(target).get
      assert(mock.shown)

      // Message cleared
      XFormsUiEvents.showToolTip(dict, control, target, "")
      assert(mock.disposed)
      assert(dict("ctrl-4") == null)
    }
  }

  describe("XFormsUI tooltip updates") {

    it("must disable and hide tooltip when message is set to empty") {
      setupBootstrapMock()
      Globals.reset()
      val control = dom.document.createElement("div").asInstanceOf[html.Div]
      control.id = "ctrl-ui-1"
      val target = dom.document.createElement("input").asInstanceOf[html.Input]
      target.id = "target-ui-1"
      control.appendChild(target)
      dom.document.body.appendChild(control)

      XFormsUiEvents.showToolTip(Globals.hintTooltipForControl, control, target, "Hint text")
      val mock = getMockInstance(target).get
      assert(mock.enabled)
      assert(mock.shown)

      // Set hint message to empty
      XFormsUI.setHintMessage(control, "")
      assert(! mock.enabled)
      assert(! mock.shown)

      // Set hint message to new text
      XFormsUI.setHintMessage(control, "New hint text")
      assert(mock.enabled)
      assert(mock.title == "New hint text")
    }

    it("must disable and hide alert tooltip when constraint level is valid (empty)") {
      setupBootstrapMock()
      Globals.reset()
      val control = dom.document.createElement("div").asInstanceOf[html.Div]
      control.id = "ctrl-ui-2"
      val alertElem = dom.document.createElement("div").asInstanceOf[html.Div]
      alertElem.id = "ctrl-ui-2-alert"
      alertElem.className = "xforms-alert xforms-active"
      control.appendChild(alertElem)
      dom.document.body.appendChild(control)

      XFormsUiEvents.showToolTip(Globals.alertTooltipForControl, control, alertElem, "Error message")
      val mock = getMockInstance(alertElem).get
      assert(mock.enabled)
      assert(mock.shown)

      // Control becomes valid (level = "")
      XFormsUI.setConstraintLevel(control, "")
      assert(! mock.enabled)
      assert(! mock.shown)

      // Control becomes invalid again
      XFormsUI.setConstraintLevel(control, "error")
      assert(mock.enabled)
    }
  }

  describe("XFormsUI trigger hint and keyboard shortcut display (#6343)") {

    def createMinimalTriggerDom(id: String, initialTitle: String): (html.Span, html.Button) = {
      val span = dom.document.createElement("span").asInstanceOf[html.Span]
      span.id = id
      span.className = "xforms-control xforms-trigger xforms-trigger-appearance-minimal"
      val button = dom.document.createElement("button").asInstanceOf[html.Button]
      button.id = s"$id-btn"
      button.title = initialTitle
      span.appendChild(button)
      dom.document.body.appendChild(span)
      (span, button)
    }

    it("must keep empty title when initial hint is empty, and include shortcut once hint becomes non-empty") {
      setupBootstrapMock()
      Globals.reset()
      val (span, button) = createMinimalTriggerDom("undo-trigger-inner", "")

      XFormsUI.setTriggerShortcutDisplay(button, "⌘Z")
      assert(button.title == "")

      XFormsUI.setHintMessage(span, "Undo insert")
      assert(button.title == "Undo insert (⌘Z)")

      XFormsUI.setHintMessage(span, "Undo rename")
      assert(button.title == "Undo rename (⌘Z)")

      XFormsUI.setHintMessage(span, "")
      assert(button.title == "")

      dom.document.body.removeChild(span)
    }

    it("must update title without duplicating suffix when shortcut changes or re-binds") {
      setupBootstrapMock()
      Globals.reset()
      val (span, button) = createMinimalTriggerDom("cut-trigger-inner", "Cut")

      XFormsUI.setTriggerShortcutDisplay(button, "⌘X")
      assert(button.title == "Cut (⌘X)")

      // Language change updates hint, then MutationObserver re-applies shortcut
      XFormsUI.setHintMessage(span, "Couper")
      assert(button.title == "Couper (⌘X)")
      XFormsUI.setTriggerShortcutDisplay(button, "⌘X")
      assert(button.title == "Couper (⌘X)")

      // Shortcut changed or cleared
      XFormsUI.setTriggerShortcutDisplay(button, "⌃X")
      assert(button.title == "Couper (⌃X)")
      XFormsUI.setTriggerShortcutDisplay(button, "")
      assert(button.title == "Couper")

      dom.document.body.removeChild(span)
    }

    it("must preserve hint and shortcut when native title is cleared for Bootstrap tooltip") {
      setupBootstrapMock()
      Globals.reset()
      val (span, button) = createMinimalTriggerDom("redo-trigger-inner", "Redo insert")

      XFormsUI.setTriggerShortcutDisplay(button, "⌘⇧Z")
      assert(XFormsUI.findNonAllBlankHintMessage(span).contains("Redo insert (⌘⇧Z)"))

      XFormsUI.clearTriggerNativeTitleForTooltip(button)
      assert(button.title == "")
      assert(XFormsUI.findNonAllBlankHintMessage(span).contains("Redo insert (⌘⇧Z)"))

      XFormsUiEvents.showToolTip(Globals.hintTooltipForControl, span, button, XFormsUI.getNonAllBlankHintMessage(span))
      val mock = getMockInstance(button).get
      assert(mock.title == "Redo insert (⌘⇧Z)")

      XFormsUI.setHintMessage(span, "Redo rename")
      assert(mock.title == "Redo rename (⌘⇧Z)")
      assert(button.title == "")

      dom.document.body.removeChild(span)
    }
  }

  describe("Tooltip positioning and radio/checkbox hint interactions (#7912)") {

    // Ensure `ItemHint`'s document listeners are initialized
    val _ = ItemHint

    def createFormWithTooltipHints(): html.Form = {
      val form = dom.document.createElement("form").asInstanceOf[html.Form]
      form.className = "orbeon xforms-form xforms-hint-appearance-tooltip xforms-enable-hint-as-tooltip"
      dom.document.body.appendChild(form)
      form
    }

    it("must keep a single stable bottom-start tooltip on the input field when hovering label then input") {
      setupBootstrapMock()
      Globals.reset()
      val form = createFormWithTooltipHints()

      try {
        form.innerHTML =
          """<span id="name-ctrl" class="xforms-control xforms-input">
            |  <label id="name-ctrl≡l" class="xforms-label" for="name-input">First Name</label>
            |  <input id="name-input" type="text" value="">
            |  <span id="name-ctrl≡t" class="xforms-hint">Enter your given name</span>
            |</span>""".stripMargin

        val ctrl  = dom.document.getElementById("name-ctrl").asInstanceOf[html.Element]
        val label = dom.document.getElementById("name-ctrl≡l").asInstanceOf[html.Element]
        val input = dom.document.getElementById("name-input").asInstanceOf[html.Input]

        // Hover label -> tooltip anchored to `<input>` with `bottom-start`
        fireHoverMove(None, Some(label))
        val tip = Globals.hintTooltipForControl("name-ctrl")
        assert(tip != null)
        assert(tip.target eq input)
        assert(getMockInstance(label).isEmpty)

        val mock = getMockInstance(input).get
        assert(mock.shown)
        assert(mock.title == "Enter your given name")
        assert(mock.config.trigger.asInstanceOf[String] == "manual")
        assert(mock.effectivePlacement == "bottom-start")
        assert(mock.effectiveFallbacks == List("top-start", "bottom", "top"))
        assert(mock.showCallCount == 1)

        // Move from label directly to input -> same tooltip instance stays shown without disposal or redundant show()
        fireHoverMove(Some(label), Some(input))
        assert(! mock.disposed)
        assert(mock.shown)
        assert(Globals.hintTooltipForControl("name-ctrl").target eq input)
        assert(mock.showCallCount == 1)
        assert(mock.updateCallCount == 0)

        // Move outside the control -> hides cleanly
        fireHoverMove(Some(input), Some(form))
        assert(! mock.shown)

        // RTL switches start-aligned placement to `bottom-end`
        ctrl.setAttribute("dir", "rtl")
        assert(mock.effectivePlacement == "bottom-end")
        assert(mock.effectiveFallbacks == List("top-end", "bottom", "top"))
      } finally {
        dom.document.body.removeChild(form)
      }
    }

    it("must anchor trigger hint tooltips to the button with centered top placement when hovering nested icon/text") {
      setupBootstrapMock()
      Globals.reset()
      val form = createFormWithTooltipHints()

      try {
        form.innerHTML =
          """<span id="save-trigger" class="xforms-control xforms-trigger">
            |  <button id="save-btn" type="button" title="Save document">
            |    <i id="save-icon" class="fa fa-save"></i>
            |    <span id="save-text">Save</span>
            |  </button>
            |</span>""".stripMargin

        val btn  = dom.document.getElementById("save-btn").asInstanceOf[html.Button]
        val icon = dom.document.getElementById("save-icon").asInstanceOf[html.Element]
        val text = dom.document.getElementById("save-text").asInstanceOf[html.Element]

        fireHoverMove(None, Some(icon))
        val tip = Globals.hintTooltipForControl("save-trigger")
        assert(tip != null)
        assert(tip.target eq btn)
        assert(btn.title == "")

        val mock = getMockInstance(btn).get
        assert(mock.shown)
        assert(mock.title == "Save document")
        assert(mock.effectivePlacement == "top")
        assert(mock.effectiveFallbacks == List("bottom", "right", "left"))

        // Moving from icon to text inside the same button keeps the same tooltip shown
        fireHoverMove(Some(icon), Some(text))
        assert(! mock.disposed)
        assert(mock.shown)
        assert(mock.showCallCount == 1)

        fireHoverMove(Some(text), Some(form))
        assert(! mock.shown)
      } finally {
        dom.document.body.removeChild(form)
      }
    }

    it("must register compound XBL control hints under the outer hint-owning component and anchor to common fields wrapper") {
      setupBootstrapMock()
      Globals.reset()
      val form = createFormWithTooltipHints()

      try {
        form.innerHTML =
          """<div id="dt-xbl" class="xbl-component">
            |  <label id="dt-xbl≡l" class="xforms-label">Appointment</label>
            |  <div id="dt-fields" class="fr-datetime-fields">
            |    <div id="dt-date" class="xbl-component">
            |      <div id="dt-date-append" class="xforms-help-popover-control input-append">
            |        <input id="dt-date-input" type="text">
            |      </div>
            |    </div>
            |    <div id="dt-time" class="xbl-component">
            |      <div id="dt-time-append" class="input-append">
            |        <input id="dt-time-input" type="text">
            |      </div>
            |    </div>
            |  </div>
            |  <span id="dt-xbl≡t" class="xforms-hint">Select date and time</span>
            |</div>""".stripMargin

        val outerXbl  = dom.document.getElementById("dt-xbl").asInstanceOf[html.Element]
        val fieldsDiv = dom.document.getElementById("dt-fields").asInstanceOf[html.Element]
        val dateInput = dom.document.getElementById("dt-date-input").asInstanceOf[html.Element]
        val timeInput = dom.document.getElementById("dt-time-input").asInstanceOf[html.Element]

        fireHoverMove(None, Some(dateInput))
        assert(! Globals.hintTooltipForControl.contains("dt-date"))
        val tip = Globals.hintTooltipForControl("dt-xbl")
        assert(tip != null)
        assert(tip.target eq fieldsDiv)

        val mock = getMockInstance(fieldsDiv).get
        assert(mock.shown)
        assert(mock.effectivePlacement == "bottom-start")

        // Moving to time input keeps the same tooltip open on `fieldsDiv`
        fireHoverMove(Some(dateInput), Some(timeInput))
        assert(mock.shown)
        assert(! mock.disposed)

        // Updating hint on outer XBL updates the active tooltip immediately
        XFormsUI.setHintMessage(outerXbl, "Updated date/time hint")
        assert(mock.title == "Updated date/time hint")
      } finally {
        dom.document.body.removeChild(form)
      }
    }

    it("must coordinate control hints, empty .xforms-items whitespace, and item hints on radio buttons") {
      setupBootstrapMock()
      Globals.reset()
      val form = createFormWithTooltipHints()

      try {
        form.innerHTML =
          """<span id="radios-ctrl" class="xforms-control xforms-select1 xforms-select1-appearance-full">
            |  <label id="radios-ctrl≡l" class="xforms-label">Radio buttons</label>
            |  <span id="radios-items" class="xforms-items xforms-help-popover-control" role="radiogroup">
            |    <span class="xforms-deselected">
            |      <label id="radio-label-1" class="radio">
            |        <input id="radio-input-1" type="radio" name="r" value="1">
            |        <span id="radio-text-1">First choice</span>
            |      </label>
            |    </span>
            |    <span class="xforms-deselected">
            |      <label id="radio-label-2" class="radio">
            |        <input id="radio-input-2" type="radio" name="r" value="2">
            |        <span id="radio-region-2" class="xforms-hint-region">Second choice</span>
            |        <span class="xforms-hint">def</span>
            |      </label>
            |    </span>
            |  </span>
            |  <span id="radios-ctrl≡t" class="xforms-hint">This is my hint</span>
            |</span>""".stripMargin

        val ctrlLabel    = dom.document.getElementById("radios-ctrl≡l").asInstanceOf[html.Element]
        val itemsSpan    = dom.document.getElementById("radios-items").asInstanceOf[html.Element]
        val radioInput1  = dom.document.getElementById("radio-input-1").asInstanceOf[html.Element]
        val radioText1   = dom.document.getElementById("radio-text-1").asInstanceOf[html.Element]
        val radioInput2  = dom.document.getElementById("radio-input-2").asInstanceOf[html.Element]
        val radioRegion2 = dom.document.getElementById("radio-region-2").asInstanceOf[html.Element]

        // 1. Hover control label -> control hint anchored to `.xforms-items` with `bottom-start`
        fireHoverMove(None, Some(ctrlLabel))
        val ctrlMock = getMockInstance(itemsSpan).get
        assert(ctrlMock.shown)
        assert(ctrlMock.title == "This is my hint")
        assert(ctrlMock.effectivePlacement == "bottom-start")

        // 2. Move into empty `.xforms-items` whitespace -> control hint hides
        fireHoverMove(Some(ctrlLabel), Some(itemsSpan))
        assert(! ctrlMock.shown)

        // 3. Hover first item (no item hint) -> control hint shows anchored to `.xforms-items` (never `<input type="radio">`)
        fireHoverMove(Some(itemsSpan), Some(radioInput1))
        assert(ctrlMock.shown)
        assert(getMockInstance(radioInput1).isEmpty)
        fireHoverMove(Some(radioInput1), Some(radioText1))
        assert(ctrlMock.shown)

        // 4. Move to second item's radio input (item HAS hint "def") -> control hint hides, item hint "def" shows on `radioRegion2`
        fireHoverMove(Some(radioText1), Some(radioInput2))
        assert(! ctrlMock.shown)
        val itemMock2 = getMockInstance(radioRegion2).get
        assert(itemMock2.shown)
        assert(itemMock2.title == "def")
        assert(itemMock2.effectivePlacement == "right")
        assert(itemMock2.effectiveFallbacks == List("top", "bottom", "left"))

        // 5. Move from second item's radio input to its `.xforms-hint-region` text -> item hint stays shown without clobbering
        fireHoverMove(Some(radioInput2), Some(radioRegion2))
        assert(itemMock2.shown)
        assert(itemMock2.title == "def")
        assert(! ctrlMock.shown)
        assert(ctrlMock.title == "This is my hint")

        // 6. Move from second item into empty `.xforms-items` whitespace -> both tooltips hidden
        fireHoverMove(Some(radioRegion2), Some(itemsSpan))
        assert(! itemMock2.shown)
        assert(! ctrlMock.shown)

        // 7. Re-enter second item directly on `.xforms-hint-region` -> still shows "def", never overwritten by control hint
        fireHoverMove(Some(itemsSpan), Some(radioRegion2))
        assert(itemMock2.shown)
        assert(itemMock2.title == "def")
        assert(! ctrlMock.shown)

        fireHoverMove(Some(radioRegion2), Some(form))
        assert(! itemMock2.shown)
      } finally {
        dom.document.body.removeChild(form)
      }
    }

    it("must place horizontal radio item hints on top and skip inline-displayed item hints") {
      setupBootstrapMock()
      Globals.reset()
      val form = createFormWithTooltipHints()

      try {
        form.innerHTML =
          """<span id="horiz-radios" class="xforms-control xforms-select1 xforms-select1-appearance-full xforms-select1-appearance-xxforms-horizontal">
            |  <span class="xforms-items">
            |    <span class="xforms-deselected">
            |      <label class="radio">
            |        <input type="radio" name="hr" value="a">
            |        <span id="horiz-region-a" class="xforms-hint-region">Option A</span>
            |        <span class="xforms-hint">Hint A</span>
            |      </label>
            |    </span>
            |    <span class="xforms-deselected">
            |      <label class="radio">
            |        <input type="radio" name="hr" value="b">
            |        <span id="card-region-b" class="xforms-hint-region">Card B</span>
            |        <span class="xforms-hint" style="display: block">Inline card subtitle</span>
            |      </label>
            |    </span>
            |  </span>
            |</span>""".stripMargin

        val horizRegionA = dom.document.getElementById("horiz-region-a").asInstanceOf[html.Element]
        val cardRegionB  = dom.document.getElementById("card-region-b").asInstanceOf[html.Element]

        fireHoverMove(None, Some(horizRegionA))
        val mockA = getMockInstance(horizRegionA).get
        assert(mockA.shown)
        assert(mockA.effectivePlacement == "top")
        assert(mockA.effectiveFallbacks == List("bottom", "right", "left"))

        // Inline-visible `.xforms-hint` (`display: block`) must not create a duplicate tooltip
        fireHoverMove(Some(horizRegionA), Some(cardRegionB))
        assert(! mockA.shown)
        assert(Bootstrap.getTooltip(cardRegionB).isEmpty)

        // Flex-row `.xforms-items` (e.g. segmented buttons without `xxforms-horizontal` class) also places on `top`
        form.innerHTML =
          """<span id="flex-radios" class="xforms-control xforms-select1 xforms-select1-appearance-full">
            |  <span class="xforms-items" style="display: inline-flex; flex-direction: row">
            |    <span class="xforms-deselected">
            |      <label class="radio">
            |        <input type="radio" name="fr" value="x">
            |        <span id="flex-region-x" class="xforms-hint-region">Segment X</span>
            |        <span class="xforms-hint">Segment X hint</span>
            |      </label>
            |    </span>
            |  </span>
            |</span>""".stripMargin

        val flexRegionX = dom.document.getElementById("flex-region-x").asInstanceOf[html.Element]
        fireHoverMove(None, Some(flexRegionX))
        val mockX = getMockInstance(flexRegionX).get
        assert(mockX.shown)
        assert(mockX.effectivePlacement == "top")
      } finally {
        dom.document.body.removeChild(form)
      }
    }

    it("must hide active control and item tooltips when control becomes non-relevant or dialog closes") {
      setupBootstrapMock()
      Globals.reset()
      val dialog = dom.document.createElement("dialog").asInstanceOf[html.Element]
      dialog.id = "test-dialog"
      dialog.setAttribute("open", "")
      dialog.className = "orbeon xforms-form xforms-enable-hint-as-tooltip"
      dom.document.body.appendChild(dialog)

      try {
        dialog.innerHTML =
          """<span id="dlg-ctrl" class="xforms-control xforms-input">
            |  <input id="dlg-input" type="text">
            |  <span id="dlg-ctrl≡t" class="xforms-hint">Dialog input hint</span>
            |</span>
            |<span id="dlg-radios" class="xforms-control xforms-select1 xforms-select1-appearance-full">
            |  <span class="xforms-items">
            |    <span class="xforms-deselected">
            |      <label class="radio">
            |        <input type="radio" name="dr" value="1">
            |        <span id="dlg-item-region" class="xforms-hint-region">Choice 1</span>
            |        <span class="xforms-hint">Item hint 1</span>
            |      </label>
            |    </span>
            |  </span>
            |</span>""".stripMargin

        val dlgCtrl       = dom.document.getElementById("dlg-ctrl").asInstanceOf[html.Element]
        val dlgInput      = dom.document.getElementById("dlg-input").asInstanceOf[html.Element]
        val dlgItemRegion = dom.document.getElementById("dlg-item-region").asInstanceOf[html.Element]

        fireHoverMove(None, Some(dlgInput))
        val inputMock = getMockInstance(dlgInput).get
        assert(inputMock.shown)

        // Control becoming non-relevant hides its open tooltip
        XFormsUI.setRelevant(dlgCtrl, isRelevant = false)
        assert(! inputMock.shown)

        // Item tooltip inside dialog hides when `hideTooltipsIn(dialog)` runs on dialog close
        fireHoverMove(None, Some(dlgItemRegion))
        val itemMock = getMockInstance(dlgItemRegion).get
        assert(itemMock.shown)

        XFormsUI.hideTooltipsIn(dialog)
        assert(! itemMock.shown)
      } finally {
        dom.document.body.removeChild(dialog)
      }
    }
  }
}
