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

import org.orbeon.fr.{PreviewDevice, PreviewDeviceCategory, PreviewDevicesJSON}
import org.orbeon.oxf.util.CoreUtils.BooleanOps
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.facade.XBLCompanion
import org.orbeon.xforms.{AjaxClient, AjaxEvent, DocumentAPI, EventListenerSupport, XFormsUI, XFormsXbl}
import org.scalajs.dom
import org.scalajs.dom.html

import scala.collection.mutable
import scala.scalajs.js
import scala.util.Try


// Client side of `fr:theme-editor`. The server has the themes and their values. This does what needs a browser: the
// dialog, the layout of the preview, the CSS of the theme in the preview, the colors which the preview computes, the
// palette, and the options of the preview kept in the browser.
object ThemeEditor {

  import Private.*

  XFormsXbl.declareCompanion("fr|theme-editor", js.constructorOf[ThemeEditorCompanion])

  val StorageKey    = "orbeon.fr.themeEditor"
  val Responsive    = "responsive"
  val Fit           = "fit"
  val Schemes       = List("light", "dark")
  val Zooms         = List(Fit, "0.5", "0.75", "1", "1.25")
  val DefaultDevice = "laptop"
  val AA            = 4.5

  case class Options(scheme: String, device: String, zoom: String)

  // What is stored is only kept if it is still a choice: a device can leave the list
  def validOptions(stored: Map[String, String], devices: List[PreviewDevice], pageScheme: String): Options =
    Options(
      scheme = stored.get("scheme").filter(Schemes.contains).getOrElse(pageScheme),
      device =
        stored.get("device").filter(id => id == Responsive || devices.exists(_.id == id))
          .orElse(devices.find(_.id == DefaultDevice).map(_.id))
          .getOrElse(Responsive),
      zoom   = stored.get("zoom").filter(Zooms.contains).getOrElse(Fit)
    )

  case class FrameLayout(width: Int, height: Int, scale: Double, fit: Double)

  // A desktop has no height of its own: its page takes the height of the space. A tablet or a phone keeps its height.
  def frameLayout(device: PreviewDevice, zoom: String, availWidth: Double, availHeight: Double): FrameLayout = {
    val isDesktop = device.category == PreviewDeviceCategory.Desktop
    val fit       = PreviewDevicesJSON.computeFitScale(device.width, device.height, availWidth, if (isDesktop) device.height.toDouble else availHeight)
    val scale     = if (zoom == Fit) fit else zoom.toDoubleOption.getOrElse(fit)
    FrameLayout(
      width  = device.width,
      height = if (isDesktop) math.max(device.height, math.floor(availHeight / scale).toInt) else device.height,
      scale  = scale,
      fit    = fit
    )
  }

  def luminance(hex: String): Double = {
    def linear(channel: Int): Double = {
      val v = channel / 255.0
      if (v <= 0.04045) v / 12.92 else math.pow((v + 0.055) / 1.055, 2.4)
    }
    val List(r, g, b) = channels(hex).map(linear)
    0.2126 * r + 0.7152 * g + 0.0722 * b
  }

  // WCAG 2 contrast ratio of two opaque colors, as #rrggbb
  def contrastRatio(hex1: String, hex2: String): Double = {
    val (l1, l2) = (luminance(hex1), luminance(hex2))
    (math.max(l1, l2) + 0.05) / (math.min(l1, l2) + 0.05)
  }

  def isOpaque(hex: String): Boolean =
    hex.length == 7

  private object Private {

    def channels(hex: String): List[Int] =
      List(1, 3, 5).map(i => Integer.parseInt(hex.substring(i, i + 2), 16))

    val VariableHosts = ".orbeon, .orbeon .fr-color-scheme-light, .orbeon .fr-color-scheme-dark, .orbeon .fr-color-scheme-system"
    val SwatchVar     = "--fr-theme-editor-swatch"
    val TextField     = ".fr-theme-editor-text textarea"
    val NumberField   = ".fr-theme-editor-length-input input"
    val VariableField = ".fr-theme-editor-var-input input"
    val LeftToRight   = "\u2066"
    val EndIsolate    = "\u2069"

    class FrameState(val doc: html.Document, val sheet: js.Dynamic) {
      var link: Option[html.Element] = None
      var href: String               = ""
      val live: mutable.Set[html.Element] = mutable.Set.empty
      lazy val canvas: js.Dynamic =
        doc.createElement("canvas").asInstanceOf[js.Dynamic].getContext("2d", js.Dynamic.literal(willReadFrequently = true))
    }

    class ThemeEditorCompanion(containerElem: html.Element) extends XBLCompanion {

      private val listeners   = new EventListenerSupport {}
      private val frameStates = mutable.Map[html.IFrame, FrameState]()
      private val textWidths  = mutable.Map[(String, String, String, String), Double]()

      // The server changes the rows and their values: their swatches and what the fields get from the browser follow
      private val onAjaxResponse: Any => Unit = _ => if (isOpen) schedulePaint()

      private var devices       : List[PreviewDevice]                  = Nil
      private var options       : Options                              = Options(Schemes.head, Responsive, Fit)
      private var css           : String                               = ""
      private var themeUri      : String                               = ""
      private var paletteOpt    : Option[ColorPalette.PopoverHandle]   = None
      private var typingOpt     : Option[(html.Element, String)]       = None
      private var focusRowOpt   : Option[html.Element]                 = None
      private var measurerOpt   : Option[html.Element]                 = None
      private var paintScheduled: Boolean                              = false
      private var closing       : Boolean                              = false
      private var observers     : List[js.Dynamic]                     = Nil

      private def root  : html.Element = containerElem.querySelectorT(".fr-theme-editor")
      private def dialog: html.Element = root.querySelectorT(".fr-theme-editor-window")
      private def isOpen: Boolean      = dialog.hasAttribute("open")

      private def data(elem: html.Element, name: String): String =
        elem.attValueOpt(s"data-$name").getOrElse("")

      private def value(elem: dom.Element): String =
        elem.asInstanceOf[js.Dynamic].value.asInstanceOf[js.UndefOr[String]].getOrElse("")

      private def setValue(elem: dom.Element, value: String): Unit =
        elem.asInstanceOf[js.Dynamic].value = value

      private def isVisibleElem(elem: dom.Element): Boolean =
        elem.getClientRects().length > 0

      private def isActive(elem: dom.Element): Boolean =
        dom.document.activeElement eq elem

      private def frames: collection.Seq[html.IFrame] =
        root.querySelectorAllT(".fr-theme-editor-preview-frame").map(_.asInstanceOf[html.IFrame])

      private def readyFrames: Map[String, html.IFrame] =
        frames.filter(f => frameStates.get(f).exists(_.doc eq f.contentDocument)).map(f => data(f, "scheme") -> f).toMap

      private def currentFrame: Option[html.IFrame] =
        readyFrames.get(options.scheme)

      private def hostOf(doc: html.Document): Option[html.Element] =
        Option(doc.querySelector(".fr-color-scheme-dark, .fr-color-scheme-light, .fr-color-scheme-system"))
          .orElse(Option(doc.querySelector(".orbeon")))
          .map(_.asInstanceOf[html.Element])

      override def init(): Unit = {

        devices = PreviewDevicesJSON.parseDevices(data(root, "devices"))
        options = validOptions(readStored(), devices, pageScheme)
        fillDevices()

        val r = root
        listeners.addListener(r, "click",    (e: dom.Event) => onClick(e))
        listeners.addListener(r, "change",   (e: dom.Event) => onChange(e))
        listeners.addListener(r, "input",    (e: dom.Event) => onInput(e))
        listeners.addListener(r, "focusout", (e: dom.FocusEvent) => onFocusOut(e))
        listeners.addListener(r, "focusin",  (e: dom.Event) => onFocusIn(e))
        // Enter leaves the field of a value, as Tab does: a word, if the value has one, is shown again
        listeners.addListener(r, "keydown",  (e: dom.KeyboardEvent) =>
          if (e.key == "Enter" && e.targetT.matches(s"$TextField, $NumberField, $VariableField")) {
            e.preventDefault()
            e.targetT.blur()
          }
        )

        // Escape first cancels a value being typed. Else it does what Cancel does: the server closes the dialog. With
        // nothing to cancel, in an editor which changes nothing, the browser closes it.
        listeners.addListener(dialog, "cancel", (e: dom.Event) =>
          if (dom.document.activeElementOpt.exists(cancelTyping) || cancel())
            e.preventDefault()
        )
        // On a second Escape, a browser closes the dialog itself, without the event above: this does what Cancel does
        listeners.addListener(dialog, "close", (_: dom.Event) => {
          if (! closing)
            cancel()
          closing = false
          XFormsUI.moveInspectorOutOf(dialog, dialog.closestOpt("form"))
          render()
        })

        listeners.addListener(dom.window, "resize", (_: dom.Event) => {
          setTop()
          layoutFrames()
          schedulePaint()
        })
        frames.foreach(frame => listeners.addListener(frame, "load", (_: dom.Event) => applyTheme(frame)))

        val resize = js.Dynamic.newInstance(js.Dynamic.global.ResizeObserver)((() => layoutFrames()): js.Function0[Unit])
        (root.querySelectorAllT(".fr-theme-editor-viewport") :+ root.querySelectorT(".fr-theme-editor-preview")).foreach(resize.observe(_))
        observers ::= resize

        AjaxClient.ajaxResponseProcessed.add(onAjaxResponse)

        // Texts are measured in the font of the fields, once it has loaded
        dom.document.asInstanceOf[js.Dynamic].fonts.ready.`then`((() => { textWidths.clear(); schedulePaint() }): js.Function0[Unit])

        render()
      }

      override def destroy(): Unit = {
        listeners.clearAllListeners()
        AjaxClient.ajaxResponseProcessed.remove(onAjaxResponse)
        observers.foreach(_.disconnect())
        measurerOpt.foreach(_.remove())
      }

      // Called by the XBL

      def open(): Unit =
        if (! isOpen) {
          setTop()
          dialog.asInstanceOf[js.Dynamic].showModal()
          XFormsUI.moveInspectorInto(dialog)
          // The previews load the first time the editor is opened, the hidden one too, for the colors of its color scheme
          frames.filterNot(_.hasAttribute("src")).foreach(frame => frame.src = data(frame, "src"))
          render()
        }

      def close(): Unit =
        if (isOpen) {
          closing = true
          dialog.asInstanceOf[js.Dynamic].close()
        }

      def update(newThemeUri: String, newCss: String): Unit = {
        themeUri = newThemeUri
        css      = newCss
        frames.foreach(applyTheme)
      }

      // A value which the server doesn't keep leaves the preview, which showed it while it was typed
      def refused(name: String): Unit =
        clearLive(name)

      // Options kept in the browser

      private def readStored(): Map[String, String] =
        Try {
          Option(dom.window.localStorage.getItem(StorageKey)).map(js.JSON.parse(_)).toList.flatMap { parsed =>
            js.Object.entries(parsed.asInstanceOf[js.Object]).toList.map(entry => entry._1 -> entry._2).collect { case (key, value) if js.typeOf(value) == "string" => key -> value.asInstanceOf[String] }
          }.toMap
        }.getOrElse(Map.empty)

      private def store(key: String, value: String): Unit =
        Try(dom.window.localStorage.setItem(StorageKey, js.JSON.stringify(js.Dictionary((readStored() + (key -> value)).toSeq*))))

      private def pageScheme: String = {
        def has(scheme: String) =
          (dom.document.getElementByIdOpt("fr-view").toList :+ dom.document.body).exists(_.classList.contains(s"fr-color-scheme-$scheme"))
        if (has("dark") || (has("system") && dom.window.matchMedia("(prefers-color-scheme: dark)").matches)) "dark" else "light"
      }

      private def setOption(key: String, value: String): Unit = {
        options =
          key match {
            case "scheme" => options.copy(scheme = value)
            case "device" => options.copy(device = value)
            case "zoom"   => options.copy(zoom   = value)
            case _        => options
          }
        store(key, value)
        render()
      }

      private def device: Option[PreviewDevice] =
        devices.find(_.id == options.device)

      private def mode: String =
        device.map(_.category.entryName).getOrElse(Responsive)

      // Layout

      // The dialog starts below the fixed navigation bar of the page, which stays in view
      private def setTop(): Unit = {
        val top =
          dom.document.querySelectorAllT(".navbar")
            .filter(e => Set("fixed", "sticky")(dom.window.getComputedStyle(e).position))
            .map(_.getBoundingClientRect().bottom)
            .maxOption.getOrElse(0.0)
        root.style.setProperty("--fr-theme-editor-top", s"${math.ceil(top)}px")
      }

      private def fillDevices(): Unit =
        root.querySelectorOpt("select[data-key='device']").filter(_.children.length == 0).foreach { select =>

          def option(value: String, text: String): html.Element = {
            val o = dom.document.createElementT("option")
            setValue(o, value)
            o.textContent = text
            o
          }

          select.appendChild(option(Responsive, data(root, "label-responsive")))
          PreviewDeviceCategory.values.foreach { category =>
            val group = dom.document.createElementT("optgroup")
            group.setAttribute("label", data(root, s"label-${category.entryName}"))
            // The size stays from left to right in a language written from right to left
            devices.filter(_.category == category).foreach(d => group.appendChild(option(d.id, s"${d.name} ($LeftToRight${d.width}×${d.height}$EndIsolate)")))
            if (group.children.length > 0)
              select.appendChild(group)
          }
        }

      private def render(): Unit = {
        val r = root
        r.setAttribute("data-layout", if (isOpen) "open" else "closed")
        r.setAttribute("data-scheme", options.scheme)
        r.setAttribute("data-zoom",   options.zoom)
        r.setAttribute("data-mode",   mode)
        val pressed = Map("scheme" -> options.scheme, "mode" -> mode)
        r.querySelectorAllT(".fr-theme-editor-toolbar-group[data-key]").foreach { group =>
          group.querySelectorAllT("button").foreach(b => b.setAttribute("aria-pressed", pressed.get(data(group, "key")).contains(data(b, "value")).toString))
        }
        r.querySelectorAllT("select[data-key]").foreach { select =>
          setValue(select, data(select, "key") match { case "device" => options.device; case _ => options.zoom })
        }
        contrastCount()

        // The server shows the values of the color scheme of the preview
        r.querySelectorOpt(".fr-theme-editor-scheme-value").foreach { input =>
          if (! DocumentAPI.getValue(input.id).toOption.contains(options.scheme))
            DocumentAPI.setValue(input.id, options.scheme)
        }

        dom.window.requestAnimationFrame(_ => layoutFrames())
        schedulePaint()
      }

      private def layoutFrames(): Unit = {
        var fitOpt: Option[Double] = None
        root.querySelectorAllT(".fr-theme-editor-viewport").foreach { viewport =>
          val box   = viewport.querySelectorT(".fr-theme-editor-device")
          val frame = viewport.querySelectorT("iframe")
          device match {
            case None =>
              // Without a device, CSS makes the preview fill the space
              List(box, frame).foreach { e => e.style.width = ""; e.style.height = "" }
              frame.style.transform = ""
            case Some(d) if viewport.clientWidth > 0 && viewport.clientHeight > 0 =>
              // The space of the device is inside the padding of the viewport
              val style  = dom.window.getComputedStyle(viewport)
              def px(value: String): Double = value.stripSuffix("px").toDoubleOption.getOrElse(0d)
              val layout =
                frameLayout(
                  d,
                  options.zoom,
                  viewport.clientWidth  - px(style.paddingLeft) - px(style.paddingRight),
                  viewport.clientHeight - px(style.paddingTop)  - px(style.paddingBottom)
                )
              fitOpt = Some(layout.fit)
              frame.style.width     = s"${layout.width}px"
              frame.style.height    = s"${layout.height}px"
              frame.style.transform = if (layout.scale == 1) "" else s"scale(${layout.scale})"
              box.style.width       = s"${math.floor(layout.width  * layout.scale).toInt}px"
              box.style.height      = s"${math.floor(layout.height * layout.scale).toInt}px"
            case _ =>
          }
        }
        root.querySelectorOpt("select[data-key='zoom']").foreach { select =>
          select.querySelectorOpt("option[value='fit']").foreach { option =>
            val label = data(root, "label-fit")
            option.textContent = fitOpt.map(fit => s"$label (${math.round(fit * 100)}%)").getOrElse(label)
          }
          select.asInstanceOf[js.Dynamic].disabled = device.isEmpty
        }
      }

      // Events

      private def onClick(e: dom.Event): Unit =
        e.targetT.closestOpt("button").filter(root.contains).foreach { button =>
          button.closestOpt(".fr-theme-editor-toolbar-group[data-key]") match {
            case Some(group) if data(button, "value").nonEmpty =>
              (data(group, "key"), data(button, "value")) match {
                case ("mode", Responsive) => setOption("device", Responsive)
                case ("mode", category)   =>
                  if (mode != category)
                    PreviewDevicesJSON.defaultDevice(devices, PreviewDeviceCategory.withName(category)).foreach(d => setOption("device", d.id))
                case (key, value)         => setOption(key, value)
              }
            case _ if button.matches(".fr-theme-editor-color-picker") =>
              togglePalette(button.asInstanceOf[html.Button])
            case _ =>
              data(button, "action") match {
                case "edit-value" => button.closestOpt(".fr-theme-editor-setting").foreach(editValue)
                case _            =>
              }
          }
        }

      private def onFocusIn(e: dom.Event): Unit = {
        val target = e.targetT
        focusRowOpt = target.closestOpt(".fr-theme-editor-setting, .fr-theme-editor-var")
        // A name, and the field which Other… shows, are there to be replaced
        if (target.matches(s".fr-theme-editor-name-dialog input[type='text'], .fr-theme-editor-other $TextField"))
          target.asInstanceOf[js.Dynamic].select()
        // What the field had, which Escape puts back
        if (target.matches(s".fr-theme-editor-setting input, .fr-theme-editor-setting textarea, $VariableField"))
          typingOpt = Some(target -> value(target))
      }

      // The lists of the options of the preview are not XForms controls: XForms would take their change for a change of the value
      // of the component
      private def onChange(e: dom.Event): Unit =
        e.targetT.closestOpt("select[data-key]").filter(root.contains).foreach { select =>
          e.stopPropagation()
          setOption(data(select, "key"), value(select))
        }

      // The preview follows a color while it is typed or picked, before its value reaches the server
      private def onInput(e: dom.Event): Unit = {
        val target = e.targetT
        if (target.matches(TextField))
          fitHeight(target)
        val settingOpt = target.closestOpt(".fr-theme-editor-setting[data-kind='color']").filter(_ => target.matches(TextField))
        val ownOpt     = target.closestOpt(".fr-theme-editor-var-value").filter(_ => target.matches("input"))
        settingOpt.map(s => data(s, "name") -> data(s, "variant"))
          .orElse(ownOpt.map(own => data(own.closestT(".fr-theme-editor-var"), "name") -> own.querySelectorOpt("[data-variant]").map(data(_, "variant")).getOrElse("")))
          .foreach { case (name, variant) => previewColor(name, variant, value(target).trim) }
      }

      private def onFocusOut(e: dom.FocusEvent): Unit = {
        val target = e.targetT
        target.closestOpt(".fr-theme-editor-setting").foreach { setting =>
          // The word comes back when its field is left as it was
          if (isFieldUnchanged(setting, target))
            showWord(setting)
          // A color typed and then put back leaves the preview with the field
          if (data(setting, "kind") == "color" && target.matches(TextField) && value(target).trim == data(setting, "value"))
            clearLive(data(setting, "name"))
        }
        // When the control which has the focus goes away, as a button which removes a value, the focus stays on its row
        if (e.relatedTarget == null) {
          val rowOpt = focusRowOpt
          js.timers.setTimeout(0) {
            val lost = dom.document.activeElementOpt.forall(_ eq dom.document.body)
            if (isOpen && lost && ! (target.isConnected && isVisibleElem(target)))
              rowOpt.filter(_.isConnected).flatMap(focusable).getOrElse(dialog).focus()
          }
        }
      }

      private def isFieldUnchanged(setting: html.Element, field: html.Element): Boolean =
        (field.matches(TextField)   && value(field).trim == data(setting, "value")) ||
        (field.matches(NumberField) && value(field) == data(field.closestT(".fr-theme-editor-length"), "number"))

      private def focusable(within: html.Element): Option[html.Element] =
        within.querySelectorAllT("button, input, select, textarea").find(e => ! e.asInstanceOf[js.Dynamic].disabled.asInstanceOf[Boolean] && isVisibleElem(e))

      // The server gives the value to the theme, or removes it. One event each, as the values of a field would replace
      // each other while a request is in progress.
      private def command(op: String, name: String, variant: String, value: String): Unit =
        AjaxClient.fireEvent(
          AjaxEvent(
            eventName  = "fr-theme-editor-command",
            targetId   = containerElem.id,
            properties = Map[String, js.Any]("op" -> op, "name" -> name, "variant" -> variant, "value" -> value)
          )
        )

      // The field of a value, a number for a length, in the place of its word
      private def editValue(setting: html.Element): Unit = {
        val field = setting.querySelectorOpt(s".fr-theme-editor-length:not(.xforms-hidden) $NumberField").getOrElse(setting.querySelectorT(TextField))
        setting.setAttribute("data-editing", "")
        // The field of a long value is on the line below before it has the focus
        if (field.matches(TextField))
          paintLong(setting, field)
        field.focus()
        field.asInstanceOf[js.Dynamic].select()
      }

      private def showWord(setting: html.Element): Unit = {
        setting.removeAttribute("data-editing")
        setting.removeAttribute("data-long")
      }

      // Activates Cancel, if the editor has it
      private def cancel(): Boolean =
        root.querySelectorOpt(".fr-theme-editor-cancel:not(.xforms-disabled) button").exists { button =>
          button.click()
          true
        }

      // Puts back what the field had when it got the focus, and leaves a field shown for a word or for Other…
      private def cancelTyping(field: html.Element): Boolean =
        typingOpt.filter(_._1 eq field).exists { case (_, before) =>
          val settingOpt = field.closestOpt(".fr-theme-editor-setting")
          val isOther    = field.closestOpt(".fr-theme-editor-other").isDefined
          val isWord     = settingOpt.exists(s => s.hasAttribute("data-editing") && s.hasClass("fr-theme-editor-worded"))
          if (value(field) == before && ! isOther && ! isWord)
            false
          else {
            setValue(field, before)
            clearLive(settingOpt.orElse(field.closestOpt(".fr-theme-editor-var")).map(data(_, "name")).getOrElse(""))
            if (field.matches(TextField))
              fitHeight(field)
            settingOpt match {
              case Some(setting) if isOther =>
                // The server shows the list again once the field has lost the focus
                setting.querySelectorOpt(".fr-theme-editor-choice select").foreach(_.focus())
              case Some(setting) if isWord =>
                showWord(setting)
                setting.querySelectorOpt(".fr-theme-editor-word").foreach(_.focus())
              case _ =>
                field.asInstanceOf[js.Dynamic].select()
            }
            true
          }
        }

      // Palette

      // The palette of Orbeon under the swatch of a main variable: first the other colors of the theme, one of which the
      // variable then follows, then the colors of the palette, and a custom color
      private def togglePalette(swatch: html.Button): Unit =
        paletteOpt match {
          case Some(palette) =>
            palette.close(restoreFocus = true)
          case None =>
            swatch.closestOpt(".fr-theme-editor-setting").foreach { setting =>

              val name    = data(setting, "name")
              val variant = data(setting, "variant")
              var pending = Option.empty[String]

              def set(newValue: String): Unit =
                if (newValue.nonEmpty && newValue != data(setting, "value"))
                  command("set", name, variant, newValue)

              val current = Some(swatch.style.getPropertyValue(SwatchVar).take(7)).map(Color.normalizeHexValue).filter(Color.isValidHexColor)
              val header  = themeColors(setting, chosen => { pending = None; set(chosen); paletteOpt.foreach(_.close(restoreFocus = true)) })
              // For a variable which follows a color of the theme, only that color is marked as chosen, not its value
              // too
              val follows = header.exists(_.querySelectorOpt(".fr-theme-editor-palette-entry[aria-pressed='true']").nonEmpty)

              val palette =
                ColorPalette.openPopover(
                  hostElem            = swatch.parentElement,
                  triggerBtn          = swatch,
                  colors              = ColorPalette.parseColorPalette(data(root, "color-palette").trimAllToOpt),
                  currentColorOpt     = if (follows) None else current,
                  fallbackNativeColor = current.getOrElse("#000000"),
                  clearLabelOpt       = None,
                  customColorLabel    = data(root, "label-custom-color"),
                  showHexInput        = false,
                  onPreview           = hex => { pending = Some(hex); previewColor(name, variant, hex) },
                  onSelect            = _.foreach { hex => pending = None; set(hex) },
                  onClose             = () => { paletteOpt = None; pending.foreach(set) },
                  headerElemOpt       = header
                )
              paletteOpt = Some(palette)

              // The focus goes to the color of the theme which the variable follows, in view in its list. Else the palette
              // focuses its own color, or gets the focus itself, where Enter changes nothing.
              val popover = palette.popoverEl
              popover.querySelectorOpt(".fr-theme-editor-palette-entry[aria-pressed='true']") match {
                case Some(entry) =>
                  entry.asInstanceOf[js.Dynamic].focus(js.Dynamic.literal(preventScroll = true))
                  val list = entry.parentElement
                  list.scrollTop = entry.offsetTop - list.offsetTop - (list.clientHeight - entry.offsetHeight) / 2
                case None if popover.querySelectorOpt(".fr-color-palette-swatch[aria-pressed='true']").isEmpty =>
                  popover.tabIndex = -1
                  popover.asInstanceOf[js.Dynamic].focus(js.Dynamic.literal(preventScroll = true))
                case None =>
              }
            }
        }

      // The colors of the other main variables, by name, except those which follow this one
      private def themeColors(setting: html.Element, choose: String => Unit): Option[html.Element] = {

        val name   = data(setting, "name")
        val others =
          root.querySelectorAllT(".fr-theme-editor-setting[data-kind='color']")
            .filter(other => (other ne setting) && ! data(other, "value").contains(s"--orbeon-$name"))

        def elem(tag: String, cls: String): html.Element = {
          val e = dom.document.createElementT(tag)
          e.className = cls
          e
        }

        val title = elem("div", "fr-theme-editor-palette-title")
        title.textContent = data(root, "label-theme-colors")
        val list = elem("div", "fr-theme-editor-palette-list")
        list.setAttribute("role", "group")
        list.setAttribute("aria-label", title.textContent)

        val entries =
          others.map { other =>
            val swatch = elem("span", "fr-theme-editor-swatch")
            swatch.setAttribute("aria-hidden", "true")
            paintSwatch(swatch, other.querySelectorOpt(".fr-theme-editor-color-picker").map(_.style.getPropertyValue(SwatchVar)).getOrElse(""), isColor = true)
            val label = elem("span", "")
            label.textContent = other.querySelectorOpt(".fr-theme-editor-setting-label").map(data(_, "label")).getOrElse("")
            val button = elem("button", "fr-theme-editor-palette-entry")
            button.setAttribute("type", "button")
            button.title    = data(other, "value")
            button.tabIndex = -1
            button.setAttribute("aria-pressed", (data(other, "name") == data(setting, "follow")).toString)
            button.appendChild(swatch)
            button.appendChild(label)
            button.addEventListener("click", (_: dom.Event) => choose(s"var(--orbeon-${data(other, "name")})"))
            list.appendChild(button)
            button
          }

        // One stop of Tab for the list, then the arrows
        entries.find(_.getAttribute("aria-pressed") == "true").orElse(entries.headOption).foreach(_.tabIndex = 0)
        list.addEventListener("keydown", (e: dom.KeyboardEvent) => {
          val index = entries.indexWhere(isActive)
          val next  = Map("ArrowDown" -> (index + 1), "ArrowUp" -> (index - 1), "Home" -> 0, "End" -> (entries.size - 1)).get(e.key)
          if (index >= 0)
            next.foreach { n =>
              e.preventDefault()
              val target = entries(math.max(0, math.min(entries.size - 1, n)))
              entries.foreach(entry => entry.tabIndex = if (entry eq target) 0 else -1)
              target.focus()
            }
        })

        val header = elem("div", "fr-theme-editor-palette-theme")
        header.appendChild(title)
        header.appendChild(list)
        others.nonEmpty.option(header)
      }

      // Preview

      private def previewColor(name: String, variant: String, value: String): Unit =
        currentFrame.foreach { frame =>
          val isOfScheme = variant == (if (options.scheme == "dark") "dark" else "")
          if (isOfScheme && value.nonEmpty && js.Dynamic.global.CSS.supports("color", value).asInstanceOf[Boolean]) {
            frameStates(frame).doc.querySelectorAllT(VariableHosts).foreach { host =>
              host.style.setProperty(s"--orbeon-$name", value)
              frameStates(frame).live += host
            }
            contrast(frame)
            schedulePaint()
          }
        }

      private def clearLive(name: String): Unit =
        if (name.nonEmpty)
          currentFrame.foreach { frame =>
            frameStates(frame).live.foreach(_.style.removeProperty(s"--orbeon-$name"))
            contrast(frame)
            schedulePaint()
          }

      // The preview form has no theme: it gets the CSS file of the theme shown, and the CSS of its values
      private def applyTheme(frame: html.IFrame): Unit = {
        val win = frame.contentWindow
        val doc = frame.contentDocument.asInstanceOf[html.Document]
        if (win != null && doc != null && doc.querySelector(".orbeon") != null) {
          if (! frameStates.get(frame).exists(_.doc eq doc)) {
            val sheet = js.Dynamic.newInstance(win.asInstanceOf[js.Dynamic].CSSStyleSheet)()
            doc.asInstanceOf[js.Dynamic].adoptedStyleSheets = doc.asInstanceOf[js.Dynamic].adoptedStyleSheets.concat(js.Array(sheet))
            frameStates(frame) = new FrameState(doc, sheet)
            frame.removeAttribute("data-themed")
          }
          val state = frameStates(frame)
          // The values of the server replace those of a color being picked
          state.live.foreach { host =>
            (0 until host.style.length).map(host.style.item).filter(_.startsWith("--orbeon-")).foreach(host.style.removeProperty)
          }
          state.live.clear()
          state.sheet.replaceSync(css)
          dom.window.requestAnimationFrame(_ => contrast(frame))
          // The CSS file of a theme can be on another site
          val href = if (themeUri.startsWith("/") && ! themeUri.startsWith("//")) win.location.pathname.split("/fr/").head + themeUri else themeUri
          if (href.nonEmpty && href != state.href) {
            // The CSS file shown stays until the new one has loaded
            val previous = state.link
            val link     = doc.createElementT("link")
            link.setAttribute("rel", "stylesheet")
            link.setAttribute("href", href)
            state.link = Some(link)
            state.href = href
            val loaded: js.Function1[dom.Event, Unit] = _ => {
              previous.foreach(_.remove())
              frame.setAttribute("data-themed", "true")
              contrast(frame)
              schedulePaint()
            }
            link.addEventListener("load",  loaded)
            link.addEventListener("error", loaded)
            doc.head.appendChild(link)
          } else
            schedulePaint()
        }
      }

      // Hex of a color, with its alpha if it isn't opaque
      private def toHex(state: FrameState, color: String): String = {
        val context = state.canvas
        context.clearRect(0, 0, 1, 1)
        context.fillStyle = "#000000"
        context.fillStyle = color
        context.fillRect(0, 0, 1, 1)
        val rgba = context.getImageData(0, 0, 1, 1).data.asInstanceOf[js.Array[Int]]
        val List(r, g, b, a) = (0 until 4).map(rgba(_)).toList
        (List(r, g, b) ::: (a < 255).list(a)).map(c => f"$c%02x").mkString("#", "", "")
      }

      private def withProbe[T](frame: html.IFrame)(body: (FrameState, html.Element, html.Element, dom.Window) => T): Option[T] =
        for {
          state <- frameStates.get(frame)
          host  <- hostOf(state.doc)
        } yield {
          val parent = state.doc.createElementT("span")
          val probe  = state.doc.createElementT("span")
          parent.style.position = "absolute"
          parent.appendChild(probe)
          host.appendChild(parent)
          try body(state, parent, probe, frame.contentWindow)
          finally parent.remove()
        }

      // Hex of a color as a preview computes it, or nothing if the value isn't a color once its variables are replaced.
      // Such a value gives the color of the parent, which two parents of different colors reveal, as currentColor does.
      private def colorIn(frame: html.IFrame, value: String): String =
        if (value.isEmpty)
          ""
        else
          withProbe(frame) { (state, parent, probe, win) =>
            probe.style.color = value
            probe.style.setProperty("--fr-theme-editor-check", value)
            val colors =
              List("#010203", "#040506").map { color =>
                parent.style.color = color
                win.getComputedStyle(probe).color
              }
            parent.style.color = ""
            val isCurrent = win.getComputedStyle(probe).getPropertyValue("--fr-theme-editor-check").toLowerCase.contains("currentcolor")
            if (colors.distinct.size == 1 || isCurrent) toHex(state, win.getComputedStyle(probe).color) else ""
          }.getOrElse("")

      // WCAG 2 contrast of the colors in effect in a preview: the primary button, and links and text on the less favorable
      // of the page and form backgrounds
      private def contrast(frame: html.IFrame): Unit =
        withProbe(frame) { (state, _, probe, win) =>

          def color(variable: String): String = {
            probe.style.color = s"var(--orbeon-$variable)"
            toHex(state, win.getComputedStyle(probe).color)
          }

          val buttonPair =
            Option(state.doc.querySelector(".fr-buttons .btn-primary")) match {
              case Some(button) =>
                val style = win.getComputedStyle(button)
                toHex(state, style.color) -> toHex(state, style.backgroundColor)
              case None =>
                color("button-primary-color") -> color("button-primary-background-color")
            }

          val backgrounds = List("form-background-color", "page-background-color")
          val pairs =
            List(
              "button" -> List(buttonPair),
              "links"  -> backgrounds.map(color("link-color") -> color(_)),
              "text"   -> backgrounds.map(color("base-color") -> color(_))
            )

          val scheme   = data(frame, "scheme")
          val wordsOpt = root.querySelectorOpt(".fr-theme-editor-contrast-words")

          def span(cls: String, text: String): html.Element = {
            val e = dom.document.createElementT("span")
            e.className   = cls
            e.textContent = text
            e
          }

          pairs.foreach { case (key, candidates) =>
            root.querySelectorOpt(s"[data-contrast='$scheme-$key']").foreach { cell =>
              cell.asInstanceOf[js.Dynamic].replaceChildren()
              candidates.find { case (fg, bg) => ! isOpaque(fg) || ! isOpaque(bg) } match {
                case Some((fg, bg)) =>
                  // A translucent color depends on what is below it: no ratio rather than a wrong one
                  val none = span("", "-")
                  none.title = s"$fg / $bg"
                  cell.setAttribute("data-ratio", "")
                  cell.appendChild(none)
                case None =>
                  val (fg, bg, ratio) = candidates.map { case (fg, bg) => (fg, bg, contrastRatio(fg, bg)) }.minBy(_._3)
                  val passes = ratio >= AA
                  val box    = span(s"fr-theme-editor-ratio fr-theme-editor-ratio-${if (passes) "pass" else "fail"}", "")
                  box.title = s"$fg / $bg"
                  cell.setAttribute("data-ratio", f"$ratio%.2f")
                  val sample = span("fr-theme-editor-ratio-sample", "Aa")
                  sample.style.color           = fg
                  sample.style.backgroundColor = bg
                  box.appendChild(sample)
                  box.appendChild(span("", (if (ratio >= 10) f"$ratio%.1f" else f"$ratio%.2f") + ":1"))
                  box.appendChild(span("fr-theme-editor-ratio-badge", wordsOpt.map(data(_, if (passes) "pass" else "fail")).getOrElse(if (passes) "AA" else "!")))
                  cell.appendChild(box)
              }
            }
          }
          contrastCount()
        }

      // The number of pairs below AA in the color scheme of the preview, in the title of the folded table
      private def contrastCount(): Unit =
        root.querySelectorOpt(".fr-theme-editor-contrast-count").foreach { count =>
          val fails = root.querySelectorAllT(s"[data-contrast^='${options.scheme}-'] .fr-theme-editor-ratio-fail").size
          count.asInstanceOf[js.Dynamic].hidden = fails == 0
          count.querySelectorOpt(".fr-theme-editor-contrast-number").foreach(_.textContent = fails.toString)
        }

      // Painting: what the rows show from the preview

      private def schedulePaint(): Unit =
        if (! paintScheduled) {
          paintScheduled = true
          dom.window.requestAnimationFrame { _ =>
            paintScheduled = false
            paintSettings()
            paintSwatches()
          }
        }

      // A color over a checkerboard, or a line across the box for a variable which should have a color and has none
      private def paintSwatch(swatch: html.Element, hex: String, isColor: Boolean): Unit = {
        if (swatch.style.getPropertyValue(SwatchVar) != hex)
          swatch.style.setProperty(SwatchVar, hex)
        swatch.toggleClass("fr-theme-editor-not-color", hex.isEmpty && isColor)
      }

      // XForms gives the fields of the main variables their values. This adds what the fields get from the browser only.
      private def paintSettings(): Unit = {
        val locked = data(root, "locked") == "true"
        root.querySelectorAllT(".fr-theme-editor-setting[data-name]").foreach { setting =>

          setting.querySelectorAllT("button.fr-theme-editor-color-picker, button.fr-theme-editor-word")
            .foreach(_.asInstanceOf[js.Dynamic].disabled = locked)

          // A CSS value is not a text to check, and a number has the keyboard of a number. Its field stays a text field:
          // a number field gives an empty value for a text which is not a number, and an empty value removes the value
          // of the theme.
          setting.querySelectorOpt(TextField).foreach(_.setAttribute("spellcheck", "false"))
          setting.querySelectorOpt(NumberField).foreach(_.setAttribute("inputmode", "decimal"))

          // The word comes back once its field is left and the server has its value
          val hasFocus = dom.document.activeElementOpt.exists(setting.contains)
          val fieldOpt = setting.querySelectorAllT(s"$TextField, $NumberField").find(isVisibleElem)
          if (! hasFocus && (! setting.hasClass("fr-theme-editor-worded") || fieldOpt.forall(isFieldUnchanged(setting, _))))
            setting.removeAttribute("data-editing")

          if (data(setting, "kind") == "color")
            for {
              frame  <- currentFrame
              picker <- setting.querySelectorOpt(".fr-theme-editor-color-picker")
            } locally {
              val hex = colorIn(frame, s"var(--orbeon-${data(setting, "name")})")
              paintSwatch(picker, hex, isColor = true)
              setting.querySelectorAllT(".fr-theme-editor-warning-not-color").foreach(_.asInstanceOf[js.Dynamic].hidden = hex.nonEmpty || data(setting, "value").isEmpty)
            }

          setting.querySelectorOpt(TextField).foreach(paintLong(setting, _))
        }
      }

      // A value which doesn't fit in the field of its line, in light or dark mode so that the line doesn't change between
      // them, gets a field on the line below, where it wraps. Not while it is typed.
      private def paintLong(setting: html.Element, text: html.Element): Unit = {
        val isShown = isVisibleElem(text)
        if (! isShown)
          setting.removeAttribute("data-long")
        if (isShown && ! isActive(text)) {
          val style     = dom.window.getComputedStyle(setting)
          val textStyle = dom.window.getComputedStyle(text)
          def px(s: String) = parseDoubleIgnoreTail(s).getOrElse(0.0)
          val columns   = style.getPropertyValue("grid-template-columns").split(' ').map(px)
          if (columns.length >= 3) {
            val room =
              (if (data(setting, "kind") == "color") columns(2) else columns(1) + px(style.getPropertyValue("column-gap")) + columns(2)) -
              (text.offsetWidth - text.clientWidth) - px(textStyle.paddingLeft) - px(textStyle.paddingRight)
            val isLong = List(data(setting, "value"), data(setting, "other-value")).exists(v => v.nonEmpty && textWidth(text, textStyle, v) > room)
            if (isLong) setting.setAttribute("data-long", "") else setting.removeAttribute("data-long")
          }
        }
        fitHeight(text)
      }

      // Measured outside of the editor, in an element which the page can't scroll to. A width is measured once: each
      // measure lays out the page again.
      private def textWidth(field: html.Element, fieldStyle: dom.CSSStyleDeclaration, text: String): Double = {
        val font         = fieldStyle.font
        val spacing      = fieldStyle.letterSpacing
        val numericStyle = fieldStyle.getPropertyValue("font-variant-numeric")
        textWidths.getOrElseUpdate((font, spacing, numericStyle, text), {
          val measurer =
            measurerOpt.getOrElse {
              val m = dom.document.createElementT("span")
              m.setAttribute("aria-hidden", "true")
              m.style.cssText = "position: fixed; top: 0; left: 0; visibility: hidden; pointer-events: none; white-space: pre"
              dom.document.body.appendChild(m)
              measurerOpt = Some(m)
              m
            }
          measurer.style.font          = font
          measurer.style.letterSpacing = spacing
          measurer.style.setProperty("font-variant-numeric", numericStyle)
          measurer.textContent = text
          measurer.getBoundingClientRect().width
        })
      }

      // A field on the line below is as high as its text
      private def fitHeight(text: html.Element): Unit = {
        text.style.height = ""
        if (text.closestOpt("[data-long]").isDefined)
          text.style.height = s"${text.scrollHeight + text.offsetHeight - text.clientHeight}px"
      }

      // In All variables, the swatches show the colors as the preview of their color scheme computes them. A variable whose
      // value without this theme is a color should have one: a warning says when a value of this theme isn't.
      private def paintSwatches(): Unit = {
        val ready = readyFrames

        def hexOf(swatch: html.Element): String =
          ready.get("dark").filter(_ => data(swatch, "variant") == "dark").orElse(ready.get("light"))
            .map(colorIn(_, data(swatch, "color"))).getOrElse("")

        root.querySelectorAllT(".fr-theme-editor-var").foreach { row =>
          val inheritedOpt = row.querySelectorOpt(".fr-theme-editor-var-base .fr-theme-editor-swatch")
          val isColor      = inheritedOpt.exists(hexOf(_).nonEmpty)
          row.querySelectorAllT(".fr-theme-editor-swatch").foreach { swatch =>
            val hex = hexOf(swatch)
            paintSwatch(swatch, hex, isColor)
            swatch.toggleClass("fr-theme-editor-no-color", hex.isEmpty && ! isColor)
            if (! inheritedOpt.contains(swatch))
              swatch.parentElement.querySelectorAllT(".fr-theme-editor-warning-not-color")
                .foreach(_.asInstanceOf[js.Dynamic].hidden = ! (isColor && data(swatch, "color").nonEmpty && hex.isEmpty))
          }
        }
      }
    }
  }
}
