/**
 * Copyright (C) 2020 Orbeon, Inc.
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
package org.orbeon.facades

import org.orbeon.oxf.util.StringUtils.*
import org.scalajs.dom
import org.scalajs.dom.html

import scala.scalajs.js
import scala.scalajs.js.Dynamic.global as g
import scala.scalajs.js.annotation.{JSGlobal, JSName}


object TinyMce {

  import Private.*

  // Since Scala.js 1.0, the method we used before didn't work when `TINYMCE_CUSTOM_CONFIG` is missing
  lazy val GlobalJsTinyMceCustomConfig: Option[TinyMceConfig] =
    if (js.typeOf(g.TINYMCE_CUSTOM_CONFIG) != "undefined")
      (g.TINYMCE_CUSTOM_CONFIG.asInstanceOf[TinyMceConfig]: js.UndefOr[TinyMceConfig]).toOption
    else
      None

  def setLanguage(
    tinyMceConfig        : TinyMceConfig,
    requestedLanguageOpt : Option[String]
  ): Unit = {

    // Language files in `tinymce-i18n` call `tinymce.addI18n(...)`, while HugeRTE exposes `window.hugerte`.
    // Use `g.window.tinymce` (which compiles to `window.tinymce`) rather than `g.tinymce` (which compiles to a bare
    // `tinymce` identifier and throws a `ReferenceError` in strict mode when `tinymce` is not yet defined).
    if (js.isUndefined(g.window.tinymce))
      g.window.tinymce = GlobalTinyMce

    val resolvedLanguage =
      tinyMceConfig.language.toOption
        .orElse(requestedLanguageOpt.map(l => LanguageCodeMap.getOrElse(l, l)))
        .getOrElse(DefaultLanguage)

    tinyMceConfig.language = resolvedLanguage

    if (tinyMceConfig.language_url.getOrElse("").trimAllToOpt.isEmpty && resolvedLanguage != DefaultLanguage)
      findLanguageUrl(GlobalTinyMce.baseURL, resolvedLanguage)
        .foreach { languageUrl =>
          tinyMceConfig.language_url = languageUrl: String
        }
  }

  // Workaround for empty editor content, see https://twitter.com/avernet/status/579031182605750272
  val EmptyContent: Set[String] = Set("<div>\u00a0</div>", "<p>\u00a0</p>")

  def normalizeContent(rawContent: String): String =
    if (EmptyContent.contains(rawContent)) "" else rawContent

  def clonedConfig(config: TinyMceConfig): TinyMceConfig =
    js.JSON.parse(js.JSON.stringify(config)).asInstanceOf[TinyMceConfig]

  @js.native
  @JSGlobal("hugerte")
  object GlobalTinyMce extends js.Object {
    var baseURL: String = js.native
    val EditorManager: TinyMceEditorManager = js.native
    def remove(editor: TinyMceEditor): TinyMceEditor = js.native
  }

  @js.native
  trait TinyMceEditorManager extends js.Object

  @js.native
  trait TinyMceEditorMode extends js.Object {
    def set(mode: String): Unit = js.native
  }

  @js.native
  trait TinyMceSelection extends js.Object {
    def setRng(rng: dom.Range): Unit = js.native
  }

  @js.native
  @JSGlobal("hugerte.Editor")
  class TinyMceEditor(
    containerId   : String,
    config        : TinyMceConfig,
    editorManager : TinyMceEditorManager
  ) extends js.Object {
    def on(name: String, callback: js.Function1[TinyMceEditor, Unit]): Unit = js.native
    @JSName("on")
    def onKeyboardEvent(name: String, callback: js.Function1[dom.KeyboardEvent, Unit]): Unit = js.native
    def fire(name: String): Unit = js.native
    def render(): Unit = js.native
    def getWin(): dom.Window = js.native
    def getContent(): String = js.native
    def setContent(c: String): Unit = js.native
    def execCommand(c: String): Unit = js.native
    def nodeChanged(): Unit = js.native
    def show(): Unit = js.native
    def hide(): Unit = js.native
    def focus(): Unit = js.native
    def getBody(): html.Element = js.native
    val mode: TinyMceEditorMode = js.native
    val selection: TinyMceSelection = js.native
  }

  trait TinyMceConfig extends js.Object {
    var inline                   : js.UndefOr[Boolean] = js.undefined
    var hidden_input             : js.UndefOr[Boolean] = js.undefined
    var language                 : js.UndefOr[String]  = js.undefined
    var language_url             : js.UndefOr[String]  = js.undefined
    var statusbar                : js.UndefOr[Boolean] = js.undefined
    var menubar                  : js.UndefOr[Boolean] = js.undefined
    var toolbar                  : js.UndefOr[String]  = js.undefined
    var browser_spellcheck       : js.UndefOr[Boolean] = js.undefined
    var doctype                  : js.UndefOr[String]  = js.undefined
    var encoding                 : js.UndefOr[String]  = js.undefined
    var entity_encoding          : js.UndefOr[String]  = js.undefined
    var forced_root_block        : js.UndefOr[String]  = js.undefined
    var visual_table_class       : js.UndefOr[String]  = js.undefined
    var skin                     : js.UndefOr[Boolean] = js.undefined
    var content_css              : js.UndefOr[String]  = js.undefined
    var plugins                  : js.UndefOr[String]  = js.undefined
    var autoresize_min_height    : js.UndefOr[Double]  = js.undefined
    var autoresize_bottom_margin : js.UndefOr[Double]  = js.undefined
    var suffix                   : js.UndefOr[String]  = js.undefined
    var convert_urls             : js.UndefOr[Boolean]          = js.undefined
    var sandbox_iframes          : js.UndefOr[Boolean]          = js.undefined
    var convert_unsafe_embeds    : js.UndefOr[Boolean]          = js.undefined
    var color_map                : js.UndefOr[js.Array[String]] = js.undefined
    var color_cols               : js.UndefOr[Int]              = js.undefined
    var custom_colors            : js.UndefOr[Boolean]          = js.undefined
  }

  object TinyMceDefaultConfig extends TinyMceConfig {
    inline                = true
    hidden_input          = false
    statusbar             = false
    menubar               = false
    plugins               = "lists link"
    toolbar               = "bold italic | bullist numlist outdent indent | link"
    browser_spellcheck    = true
    doctype               = "<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.0 Transitional//EN\" \"http://www.w3.org/TR/xhtml1/DTD/xhtml1-transitional.dtd\">"
    encoding              = "xml"
    entity_encoding       = "raw"
    forced_root_block     = "p"
    visual_table_class    = "fr-tinymce-table" // Override default TinyMCE class on tables, which adds borders
                                               // We can't leave this just empty, otherwise TinyMCE puts its own CSS class
    skin                  = false              // Disable skin (see https://github.com/orbeon/orbeon-forms/issues/3473)
    convert_urls          = false              // Don't convert an absolute URL to a relative path, which might not work after publish
    sandbox_iframes       = true
    convert_unsafe_embeds = true
  }

  private object Private {
    val DefaultLanguage    = "en"
    val TinyMceI18nVersion = "25.6.2"

    val LanguageCodeMap: Map[String, String] = Map(
      "fr"    -> "fr_FR",
      "hu"    -> "hu_HU",
      "nb"    -> "nb_NO",
      "no"    -> "nb_NO",
      "pt"    -> "pt_BR",
      "sv"    -> "sv_SE",
      "th"    -> "th_TH",
      "zh"    -> "zh-Hans",
      "zh_CN" -> "zh-Hans",
      "zh-CN" -> "zh-Hans",
      "zh_TW" -> "zh-Hant",
      "zh-TW" -> "zh-Hant"
    )

    // Language packs are in the tinymce-i18n webjar, next to the hugerte webjar found in the base URL. In a portlet,
    // the resource path is percent-encoded inside a query parameter, so also match the encoded separator and keep it
    // for the path we append.
    def findLanguageUrl(tinyMceBaseUrl: String, language: String): Option[String] =
      tinyMceBaseUrl.trimAllToOpt.flatMap { url =>
        Iterator("/", "%2F", "%2f")
          .map(slash => (slash, url.indexOf(s"${slash}webjars${slash}hugerte$slash")))
          .collectFirst { case (slash, markerIndex) if markerIndex >= 0 =>
            url.substring(0, markerIndex) +
              List("webjars", "tinymce-i18n", TinyMceI18nVersion, "langs6", s"$language.js").mkString(slash, slash, "")
          }
      }
  }
}
