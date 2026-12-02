/**
 * Copyright (C) 2020 Orbeon, Inc.
 *
 * This program is free software you can redistribute it and/or modify it under the terms of the
 * GNU Lesser General Public License as published by the Free Software Foundation either version
 * 2.1 of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 *
 * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
 */
package org.orbeon.xbl

import io.udash.wrappers.jquery.JQueryPromise
import org.orbeon.facades.TinyMce.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomEventNames
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.*
import org.orbeon.xforms.EventNames
import org.orbeon.xforms.facade.XBLCompanion
import org.scalajs.dom
import org.scalajs.dom.*
import org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.*

import scala.concurrent.Promise
import scala.scalajs.js
import scala.scalajs.js.JSConverters.*
import scala.scalajs.js.{UndefOr, |}


object TinyMCE {

  // When the TinyMCE adds positioned elements to the DOM directly under the body, and we have a dialog open,
  // move them inside the dialog, so they don't show under the dialog.
  document.addEventListener("DOMContentLoaded", { (_: dom.Event) =>

    val PositionedElementClasses = List(
      "tox-hugerte-inline", // Inline toolbar
      "tox-hugerte-aux"     // Dialog, e.g. link editor
    )

    // TODO: see if we can use the `MutationObserver` code in `DomSupport.scala`
    val observer = new MutationObserver({ (mutations, _) =>
      mutations.foreach { mutation =>
          mutation.addedNodes.foreach {
            case element: Element =>
              val classes = element.classList.toList
              if (PositionedElementClasses.exists(classes.contains)) {
                val openDialog = document.querySelector("dialog[open]")
                if (openDialog != null) {
                  openDialog.appendChild(element)
                }
              }
            case _ =>
          }
      }
    })

    observer.observe(
      target  = document.body,
      options = new MutationObserverInit { childList = true; subtree = false }
    )
  })

  var baseUrlInitialized = false

  def applyDefaultColorPalette(
    tinyMceConfig     : TinyMceConfig,
    colorPaletteRawOpt: Option[String]
  ): Unit =
    if (tinyMceConfig.color_map.isEmpty) {
      val palette = ColorPalette.parseColorPalette(colorPaletteRawOpt)
      tinyMceConfig.color_map = ColorPalette.toTinyMceColorMap(palette)
      if (tinyMceConfig.color_cols.isEmpty)
        tinyMceConfig.color_cols = ColorPalette.computeColumns(palette.size)
    }

  XFormsXbl.declareCompanion("fr|tinymce", js.constructorOf[TinyMCECompanion])

  private class TinyMCECompanion(containerElem: html.Element) extends XBLCompanion {

    var tinyMceObjectOpt  : Option[TinyMceEditor] = None
    var tinyMceInitialized: Boolean               = false
    private object EventSupport extends EventListenerSupport

    override def init(): Unit = {

      if (! baseUrlInitialized) {
        // Tell TinyMCE about base URL, which it can't guess in combined resources

        val href = containerElem.querySelector(".tinymce-base-url").getAttribute("href")
        // Remove the magic number and extension at the end of the URL. The magic number was added to allow for
        // URL post-processing for portlets. The extension is added so that the version number is added to the URL.
        GlobalTinyMce.baseURL = href.substring(0, href.length - "1b713b2e6d7fd45753f4b8a6270b776e.js".length)

        baseUrlInitialized = true
      }

      def fromDataAtt: Option[TinyMceConfig] =
        containerElem.querySelectorT(".tinymce-base-url")
          .dataset
          .get("tinymceConfig")
          .flatMap(_.trimAllToOpt)
          .map(js.JSON.parse(_).asInstanceOf[TinyMceConfig])

      def colorPaletteFromDataAtt: Option[String] =
        containerElem.querySelectorT(".tinymce-base-url")
          .dataset
          .get("colorPalette")
          .flatMap(_.trimAllToOpt)

      val tinyMceDiv = containerElem.querySelectorT(".xbl-fr-tinymce-div")
      def newTinyMceConfig() =
        clonedConfig(
          GlobalJsTinyMceCustomConfig
            .orElse(fromDataAtt)
            .getOrElse(TinyMceDefaultConfig)
        )

      def createTinyMce(currentValueOpt: Option[String] = None, focusAfterInit: Boolean = false): Unit = {

        val tinyMceConfig = newTinyMceConfig()
        setLanguage(tinyMceConfig, Language.findFullLang)
        applyDefaultColorPalette(tinyMceConfig, colorPaletteFromDataAtt)

        // Without this, with `combine-resources` set to `false`, instead of `silver/theme.min.js`,
        // TinyMCE tried to load `silver/theme.js`, which doesn't exist
        tinyMceConfig.suffix = ".min"

        val tinyMceObject = new TinyMceEditor(tinyMceDiv.id, tinyMceConfig, GlobalTinyMce.EditorManager)
        tinyMceObjectOpt = Some(tinyMceObject)
        tinyMceInitialized = false

        xformsUpdateReadonly(isMarkedReadonly)

        withInitializedTinyMce { tinyMceObject =>

          // Once #7811 is implemented, we will be able to use `xxbl:label-for="tinymce-div"` in `tinymce.xbl`
          containerElem.querySelectorOpt(".xforms-label").map(_.id).filter(_.nonEmpty).foreach { labelId =>
            tinyMceObject.getBody().setAttribute("aria-labelledby", labelId)
          }

          // Send value to the server on blur, as well as on Ctrl+Enter or Cmd+Enter
          tinyMceObject.on("blur", _ => clientToServer(incremental = false))
          EventSupport.addListener[dom.KeyboardEvent](
            tinyMceObject.getBody(),
            DomEventNames.KeyDown,
            (e: dom.KeyboardEvent) => if (e.key == "Enter" && (e.metaKey || e.ctrlKey)) clientToServer(incremental = false)
          )
          if (containerElem.hasClass("xforms-incremental"))
            tinyMceObject.on("input", _ => clientToServer(incremental = true))
          // Remove an anchor added by TinyMCE to handle key, as it grabs the focus and breaks tabbing between fields
          containerElem.querySelectorOpt("a[accesskey]").foreach(_.remove())
          currentValueOpt.foreach(tinyMceObject.setContent)
          if (focusAfterInit)
            tinyMceObject.focus()
          tinyMceInitialized = true
          XFormsUiEvents.componentChangedLayoutCB.fire(())
        }

        // - Unfortunately, we need to use polling; we can't rely on an Ajax response, e.g. if in Bootstrap tab as in
        //   the Form Builder Control Settings dialog
        // - As `destroy()` isn't called when the component is a repeat, which is the case for the Form Builder Control
        //   Settings dialog, we stop trying to render if we notice `containerElem` isn't in the document anymore
        def renderIfVisible(): Unit =
          if (document.getElementById(containerElem.id) == containerElem && tinyMceObjectOpt.contains(tinyMceObject))
            if (tinyMceDiv.isVisible) {
              tinyMceObject.render()
            } else {
              val shortDelay = Page.getXFormsFormFromHtmlElemOrThrow(containerElem).configuration.internalShortDelay
              js.timers.setTimeout(shortDelay)(renderIfVisible())
            }

        renderIfVisible()
      }

      def recreateTinyMceForLanguageChange(): Unit = {
        val currentValue = xformsGetValue()
        val hadFocus     = hasFocus()
        destroyTinyMce()
        createTinyMce(currentValueOpt = Some(currentValue), focusAfterInit = hadFocus)
      }

      createTinyMce()
      Language.onLangChange(containerElem.id, _ => recreateTinyMceForLanguageChange())
    }

    override def destroy(): Unit = {
      Language.offLangChange(containerElem.id)
      destroyTinyMce()
    }

    private def destroyTinyMce(): Unit = {
      EventSupport.clearAllListeners()
      tinyMceObjectOpt.foreach(GlobalTinyMce.remove)
      tinyMceObjectOpt   = None
      tinyMceInitialized = false
    }

    // Send value in MCE to server
    private def clientToServer(incremental: Boolean): Unit =
      withCleanedContent { cleanedContent =>
        if (incremental)
          AjaxClient.fireEvent(
            AjaxEvent(
              eventName   = EventNames.XXFormsValue,
              targetId    = containerElem.id,
              properties  = Map("value" -> cleanedContent),
              incremental = true
            )
          )
        else
          DocumentAPI.setValue(containerElem, cleanedContent)
      }

    private def withCleanedContent[T](thunk: String => T): Unit =
      tinyMceObjectOpt foreach { tinyMceObject =>
        // https://github.com/orbeon/orbeon-forms/issues/5963
        if (containerElem.closestOpt("form").isDefined) {
          val rawContent = tinyMceObject.getContent()
          // Workaround to TinyMCE issue, see https://twitter.com/avernet/status/579031182605750272
          val cleanedContent = if (rawContent == "<div>\u00a0</div>") "" else rawContent
          thunk(cleanedContent)
        }
      }

    private def hasFocus(): Boolean = {
      val activeElement                   = dom.document.activeElement
      val focusInsideComponent            = containerElem.contains(activeElement)
      val focusOnAbsolutelyPositionedMenu = activeElement.parentElementOpt.exists(_.classList.contains("mceListBoxMenu"))
      focusInsideComponent || focusOnAbsolutelyPositionedMenu
    }

    override def xformsGetValue(): String =
      tinyMceObjectOpt map { tinyMceObject =>
        val rawContent = tinyMceObject.getContent()
        // Workaround to TinyMCE issue, see https://twitter.com/avernet/status/579031182605750272
        if (rawContent == "<div>\u00a0</div>") "" else rawContent
      } getOrElse ""

    override def xformsUpdateValue(newValue: String): UndefOr[js.Promise[Unit] | JQueryPromise[js.Function1[js.Any, js.Any], js.Any]] = {
      val promise = Promise[Unit]()
      withInitializedTinyMce { tinyMceObject =>
        if (! hasFocus()) { // Heuristic: if TinyMCE has focus, users might still be editing so don't update
          tinyMceObject.setContent(newValue)
          promise.success(())
        } else {
          // TODO: What in this case? `promise.Failure()`?
        }
      }
      promise.future.toJSPromise.asInstanceOf[js.UndefOr[js.Promise[Unit] | JQueryPromise[js.Function1[js.Any, js.Any], js.Any]]] // HACK: otherwise this doesn't compile with `-Xsource-features:v2.13.14`
    }

    override def xformsFocus(): Unit =
      withInitializedTinyMce { tinyMceObject =>
        tinyMceObject.focus()
      }

    override def xformsUpdateReadonly(readonly: Boolean): Unit =
      withInitializedTinyMce { tinyMceObject =>
        tinyMceObject.getBody().contentEditable = (! readonly).toString
        tinyMceObject.mode.set(if (readonly) "readonly" else "design")
      }

    // trait TinyMceInit extends js.Object {
    //  var tinyMceInitialized: Boolean
    //  var tinyMceObjectOpt  : Option[TinyMceEditor]

    def withInitializedTinyMce(thunk: TinyMceEditor => Unit): Unit =
      if (tinyMceInitialized)
        tinyMceObjectOpt foreach thunk
      else
        tinyMceObjectOpt foreach { tinyMceObject =>
          tinyMceObject.on("init", _ => {
            tinyMceInitialized = true
            thunk(tinyMceObject)
          })
        }
  }
}
