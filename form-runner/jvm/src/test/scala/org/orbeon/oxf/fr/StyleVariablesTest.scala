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
package org.orbeon.oxf.fr

import cats.syntax.option.*
import org.orbeon.io.CharsetNames
import org.orbeon.io.IOUtils
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.resources.ResourceManagerWrapper
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.util.CoreUtils.BooleanOps
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xml.XMLConstants
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.Constants
import org.orbeon.xforms.route.{AssetsAggregator, XFormsAssetServerRoute}
import org.scalatest.funspec.AnyFunSpecLike

import scala.collection.mutable.ListBuffer


class StyleVariablesTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  private val DocumentId = "7641a1b2c3d4e5f60718293a4b5c6d7e"

  private def darkCss(declarations: String): String =
    s"@media screen { .orbeon.fr-color-scheme-dark, .orbeon .fr-color-scheme-dark, .orbeon:has(.fr-color-scheme-dark) { $declarations } } " +
    s"@media screen and (prefers-color-scheme: dark) { .orbeon.fr-color-scheme-system, .orbeon .fr-color-scheme-system, .orbeon:has(.fr-color-scheme-system) { $declarations } }"

  private def layeredCss(lightDeclarations: Option[String], variantBlocks: String*): String =
    (
      StyleVariables.LayerOrder ::
      lightDeclarations.toList.map(declarations => s"@layer orbeon-properties { ${unlayeredLightCss(declarations)} }") :::
      variantBlocks.nonEmpty.list(s"@layer orbeon-properties-variants { ${variantBlocks.mkString(" ")} }")
    ).mkString(" ")

  private def unlayeredLightCss(declarations: String): String =
    s".orbeon { $declarations }"

  private def topLevelBlocks(css: String): List[(String, String)] = {
    // Header and content of the top-level rules and at-rules of a stylesheet without comments
    val blocks = ListBuffer[(String, String)]()
    var depth  = 0
    var start  = 0
    var open   = 0
    for ((c, i) <- css.zipWithIndex)
      c match {
        case '{' =>
          if (depth == 0) open = i
          depth += 1
        case '}' =>
          depth -= 1
          if (depth == 0) {
            blocks += css.substring(start, open).trim -> css.substring(open + 1, i)
            start = i + 1
          }
        case ';' if depth == 0 =>
          start = i + 1
        case _ =>
      }
    blocks.toList
  }

  private def themeCss(theme: String): String =
    IOUtils.readStreamAsStringAndClose(ResourceManagerWrapper.instance.getContentAsStream(s"/apps/fr/themes/$theme/theme.css"), CharsetNames.Utf8.some)
      .replaceAll("""(?s)/\*.*?\*/""", "")

  private def printCss(declarations: String): String =
    s"@media print { .orbeon { $declarations } }"

  private def variableProperty(theme: String, name: String, value: String, variant: Option[String] = None): PropertyParams =
    stringProperty(StyleVariables.variablePropertyName(theme, name, variant), value)

  private def baseProperty(theme: String, base: String): PropertyParams =
    stringProperty(StyleVariables.basePropertyName(theme), base)

  private def stringProperty(name: String, value: String): PropertyParams =
    PropertyParams(Map.empty, name, XMLConstants.XS_STRING_QNAME, value)

  private def fontSizes(pdf: Array[Byte], text: String): List[Float] = {
    // Font size, in points, of the glyphs of the first occurrence of the text
    val all   = pdfTextPositions(pdf).filter(_.getUnicode.length == 1)
    val index = all.map(_.getUnicode).mkString.indexOf(text)
    if (index == -1) Nil else all.slice(index, index + text.length).map(_.getFontSizeInPt)
  }

  private def styleVariablesStylesheets(form: String, mode: String, properties: PropertyParams*): List[String] =
    styleVariablesStylesheetsOf("issue", form, mode, properties*)

  private def styleVariablesStylesheetsOf(app: String, form: String, mode: String, properties: PropertyParams*): List[String] = {

    val (_, content, _) =
      runFormRunnerReturnContent(
        app        = app,
        form       = form,
        mode       = mode,
        documentId = if (mode == "new") None else DocumentId.some,
        attributes = propertiesOverride(properties*)
      )
    val html = new String(content.body, CharsetNames.Utf8)
    Constants.FormStyleResourcesRegex.findAllMatchIn(html)
      .map(m => XFormsAssetServerRoute.findInlineStylesheet(m.group(1)).getOrElse(fail(s"no stylesheet for `${m.group(1)}`")))
      .filter(css => "--orbeon-[a-z0-9-]+:".r.findFirstIn(css).isDefined)
      .toList
  }

  describe("Names of style variables") {

    val Valid   = List("accent-color", "base-font-size", "h1-font-size", "stripe-color-2")
    val Invalid = List("", "*", "-accent-color", "accent-color-", "accent--color", "Accent-Color", "accent_color", "accent color", "--orbeon-accent-color")

    for (name <- Valid)
      it(s"must accept `$name`") {
        assert(StyleVariables.isValidName(name))
      }

    for (name <- Invalid)
      it(s"must reject `$name`") {
        assert(! StyleVariables.isValidName(name))
      }
  }

  describe("Values of style variables") {

    val Valid = List(
      "#b3003b",
      "white",
      "15px",
      "1.14em",
      "6px 10px",
      "-1px",
      "1px solid #ccc",
      "'Source Sans 3', Arial, sans-serif",
      "\"Helvetica Neue\", sans-serif",
      "var(--orbeon-accent-color)",
      "calc(max(20px, 1em) + 14px)",
      "calc((1em + 2px) * 2)",
      "(1px)",
      "rgb(16 67 168 / 50%)",
      "RGB(16, 67, 168)",
      "oklch(42% 0.17 262)",
      "color-mix(in oklab, var(--orbeon-accent-color) 5%, #f3f5f8)",
      "light-dark(#1043a8, #3368d0)",
      "linear-gradient(to right, #1043a8, #3368d0)",
      "invert(1) grayscale(100%) brightness(200%)",
      "'Café Sans', sans-serif",
      "'a; b } (c'",
      "\"\\f05a\"",
      "'\\f05a b'",
      "'Yikes!', sans-serif",
      "1px\tsolid",
      "image-set(\"https://example.org/logo.png\" 1x)"
    )

    val Invalid = List(
      "",
      "red; color: blue",
      "red } .a { color: blue",
      "calc(1px + 2px",
      "calc(1px + 2px))",
      "[a",
      "'Source Sans 3",
      "\"Source Sans 3'",
      "red /* comment",
      "red \\3b",
      // In a string, only a hexadecimal escape
      "'\\'",
      "\"a\\\" b\"",
      "'\\\\'",
      "'\\g'",
      "'</style>'",
      "red\nblue",
      "red !important",
      "red!important",
      // In a URL without quotes, a quote doesn't start a string, and a parenthesis, a space or a control character make
      // the URL invalid
      "url(a'b) url(c'd)",
      "url(a\"b) url(c\"d)",
      "uRl(a'b) url(c'd)",
      "url(a b)",
      "url(a(b))",
      "url(a\tb)",
      "url(a",
      "url(a'b')",
      "url(a'b); } * { color: red } .x { --y: (')",
      "url(a;b)",
      "url(a/*b)",
      // Control characters: CSS doesn't read U+000B as a space, and ends a string at U+000C
      "url(\u000B'a); } * { color: red } .x { --y: (')",
      "\"\u000C; } * { color: red } .x { --y: \"",
      "red\u0000",
      "red\u007F",
      // `url(` and `@import` would keep the stylesheet inline, where a strict CSP blocks it, even in a string
      "url(image.png)",
      "URL( image.png )",
      "url('a b (1).png')",
      "url( \"a'b.png\" )",
      "url()",
      "#fff url(\"https://example.org/logo.png\") no-repeat",
      "image-set(url(a.png) 1x)",
      "'url(a'",
      "\"see url(a'b) and (c\"",
      "@import",
      "'@IMPORT a.css'"
    )

    for (value <- Valid)
      it(s"must accept `$value`") {
        assert(StyleVariables.isValidValue(value))
      }

    for (value <- Invalid)
      it(s"must reject `$value`") {
        assert(! StyleVariables.isValidValue(value))
      }

    it("must accept only values which let the stylesheet of the theme be served by URL") {
      for {
        value         <- Valid ::: Invalid
        if StyleVariables.isValidValue(value)
        hasLightLayer <- List(true, false)
        css           <- StyleVariables.toCss(List("accent-color" -> value), List("accent-color" -> value), List("accent-color" -> value), hasLightLayer)
      } assert(! AssetsAggregator.hasUrlOrImport(css), css)
    }
  }

  describe("Themes from properties") {

    implicit val propertySet: PropertySet =
      PropertySet.forTests(
        List(
          stringProperty(StyleVariables.cssUriPropertyName("root"), "/forms/issue/7641/theme.css"),
          baseProperty("acme", "root"),
          variableProperty("acme",       "accent-color",     "#111111"),
          variableProperty("acme",       "base-font-size",   "15px"),
          variableProperty("acme",       "base-font-family", "  'Source Sans 3',\n  sans-serif  "),
          variableProperty("acme",       "Bad_Name",         "#555555"),
          variableProperty("acme",       "accent-color",     "#aaaaaa", variant = "dark".some),
          variableProperty("acme",       "base-font-size",   "14px",    variant = "print".some),
          variableProperty("acme",       "accent-color",     "#cccccc", variant = "contrast".some),
          stringProperty("oxf.fr.style.themes.acme.default.link-color.*.*", "#666666"),
          baseProperty("acme-sales", "acme"),
          variableProperty("acme-sales", "accent-color",     "#333333"),
          variableProperty("acme-sales", "base-font-size",   ""),
          variableProperty("acme-sales", "link-color",       "#444444"),
          variableProperty("acme-sales", "base-color",       "black; } .orbeon { display: none"),
          variableProperty("acme-sales", "accent-color",     "#cccccc", variant = "dark".some),
          variableProperty("acme-sales", "base-color",       "#dddddd", variant = "dark".some),
          variableProperty("acme-sales", "accent-color",     "#bbbbbb", variant = "print".some),
          baseProperty("loop-a", "loop-b"),
          variableProperty("loop-a",     "accent-color",     "#a0a0a0"),
          baseProperty("loop-b", "loop-a"),
          variableProperty("loop-b",     "accent-color",     "#b0b0b0"),
          variableProperty("loop-b",     "link-color",       "#b1b1b1"),
          baseProperty("bad-base", "Bad.Base"),
          stringProperty(StyleVariables.cssUriPropertyName("Bad_Name"), "/forms/issue/7641/bad.css"),
          baseProperty("Bad_Base", "acme"),
          variableProperty("other",      "link-color",       "#555555"),
          baseProperty("typo", "2206"),
          stringProperty(StyleVariables.cssUriPropertyName("blank"), "  "),
          stringProperty(StyleVariables.cssUriPropertyName("zeta"),  "/forms/issue/7641/zeta.css"),
          stringProperty(StyleVariables.cssUriPropertyName("with.dot"),        "/forms/issue/7641/theme.css"),
          stringProperty(StyleVariables.cssUriPropertyName("file-and-base"),   "/forms/issue/7641/theme.css"),
          baseProperty("file-and-base", "root"),
          stringProperty(StyleVariables.cssUriPropertyName("file-and-values"), "/forms/issue/7641/theme.css"),
          variableProperty("file-and-values", "accent-color", "#666666", variant = "dark".some),
          baseProperty("from-ignored", "file-and-values"),
          variableProperty("from-ignored", "accent-color", "#777777")
        )
      )

    it("must tell a theme with a CSS file, and a theme with a base, from a theme to ignore") {
      def kind(theme: String) = StyleVariables.themeKind(theme, None)
      assert(kind("root")     == StyleVariables.ThemeKind.WithCssFile("/forms/issue/7641/theme.css"))
      assert(kind("Bad_Name") == StyleVariables.ThemeKind.WithCssFile("/forms/issue/7641/bad.css"))
      assert(kind("acme")     == StyleVariables.ThemeKind.WithBase("root"))
      assert(kind("typo")     == StyleVariables.ThemeKind.WithBase("2206"))
      assert(kind("file-and-base")   == StyleVariables.ThemeKind.WithCssFile("/forms/issue/7641/theme.css"))
      assert(kind("file-and-values") == StyleVariables.ThemeKind.WithCssFile("/forms/issue/7641/theme.css"))
      assert(kind("other")           == StyleVariables.ThemeKind.Ignored("it has values, such as `oxf.fr.style.themes.other.default.link-color`, but no `oxf.fr.style.themes.other.base` property"))
      assert(kind("missing")         == StyleVariables.ThemeKind.Ignored("it has no `oxf.fr.style.themes.missing.css-uri` and no `oxf.fr.style.themes.missing.base` property"))
      assert(kind("blank")           == StyleVariables.ThemeKind.Ignored("it has no `oxf.fr.style.themes.blank.css-uri` and no `oxf.fr.style.themes.blank.base` property"))
      assert(kind("Bad_Base")        == StyleVariables.ThemeKind.Ignored("its name isn't valid for a theme with a base (lowercase letters and digits, separated by hyphens)"))
      assert(kind(" ")               == StyleVariables.ThemeKind.Ignored("its name is blank"))
      assert(kind("with.dot")        == StyleVariables.ThemeKind.Ignored("its name has a `.` or a `*`"))
      assert(kind("*")               == StyleVariables.ThemeKind.Ignored("its name has a `.` or a `*`"))
      assert(StyleVariables.themeValues("*", None).isEmpty)
    }

    it("must give no value and no CSS file to a theme to ignore, and keep the values of the themes which start from it, without a CSS file") {
      for (name <- List("other", "Bad_Base")) {
        val theme = StyleVariables.resolveTheme(name, None)
        assert(theme.names.isEmpty && theme.isEmpty && theme.cssUri.isEmpty, name)
        assert(theme.ignoredTheme.map(_._1).contains(name), name)
      }
      val theme = StyleVariables.resolveTheme("typo", None)
      assert(theme.names == List("typo"))
      assert(theme.cssUri.isEmpty)
      assert(theme.ignoredTheme.map(_._1).contains("2206"))
    }

    it("must keep the CSS file of a theme which also has a base, and ignore this base") {
      val theme = StyleVariables.resolveTheme("file-and-base", None)
      assert(theme.names             == List("file-and-base"))
      assert(theme.cssUri            == "/forms/issue/7641/theme.css".some)
      assert(theme.isEmpty && theme.ignoredTheme.isEmpty)
      assert(theme.ignoredProperties == List("oxf.fr.style.themes.file-and-base.base" -> StyleVariables.IgnoredProperty.ThemeHasCssFile))

      assert(StyleVariables.cssFileWarnings("file-and-base", theme).isEmpty)
      assert(StyleVariables.ignoredPropertyWarnings(theme) == List(
        "Ignoring property `oxf.fr.style.themes.file-and-base.base`, as a theme with a `css-uri` property has no base and no values: give the values to a theme which has this theme as its `base`"
      ))
    }

    it("must keep the CSS file of a theme which also has values, and ignore these values") {
      val ignored = List("oxf.fr.style.themes.file-and-values.dark.accent-color" -> StyleVariables.IgnoredProperty.ThemeHasCssFile)

      val own = StyleVariables.resolveTheme("file-and-values", None)
      assert(own.names             == List("file-and-values"))
      assert(own.cssUri            == "/forms/issue/7641/theme.css".some)
      assert(own.isEmpty && own.ignoredTheme.isEmpty)
      assert(own.ignoredProperties == ignored)

      val derived = StyleVariables.resolveTheme("from-ignored", None)
      assert(derived.names             == List("from-ignored", "file-and-values"))
      assert(derived.cssUri            == "/forms/issue/7641/theme.css".some)
      assert(derived.light             == List("accent-color" -> "#777777"))
      assert(derived.dark.isEmpty)
      assert(derived.ignoredProperties == ignored)

      assert(StyleVariables.cssFileWarnings("from-ignored", derived).isEmpty)
      assert(StyleVariables.ignoredPropertyWarnings(derived) == List(
        "Ignoring property `oxf.fr.style.themes.file-and-values.dark.accent-color`, as a theme with a `css-uri` property has no base and no values: give the values to a theme which has this theme as its `base`"
      ))
    }

    it("must use the CSS file of the fallback theme for a theme to ignore, whatever the other properties of the fallback theme") {
      implicit val propertySet: PropertySet =
        PropertySet.forTests(
          List(
            stringProperty(StyleVariables.cssUriPropertyName("2026"), "/apps/fr/themes/2026/theme.css"),
            baseProperty("2026", "2025"),
            variableProperty("2026", "accent-color", "#222222"),
            stringProperty(StyleVariables.cssUriPropertyName("2025"), "/apps/fr/themes/2025/theme.css"),
            baseProperty("acme", "2026"),
            variableProperty("acme", "link-color", "#333333")
          )
        )
      // A base or a value given to the fallback theme changes neither its CSS file nor its values
      assert(StyleVariables.themeCssUri("2026", None) == "/apps/fr/themes/2026/theme.css".some)
      assert(StyleVariables.resolveTheme("2026", None).isEmpty)
      val acme = StyleVariables.resolveTheme("acme", None)
      assert(acme.names == List("acme", "2026") && acme.light == List("link-color" -> "#333333"))
      assert(acme.ignoredProperties.toSet == Set(
        "oxf.fr.style.themes.2026.base"                 -> StyleVariables.IgnoredProperty.ThemeHasCssFile,
        "oxf.fr.style.themes.2026.default.accent-color" -> StyleVariables.IgnoredProperty.ThemeHasCssFile
      ))
      assert(StyleVariables.themeCssUri("acme",    None) == "/apps/fr/themes/2026/theme.css".some)
      assert(StyleVariables.themeCssUri("missing", None) == "/apps/fr/themes/2026/theme.css".some)
    }

    it("must stop at the maximum depth") {
      implicit val propertySet: PropertySet =
        PropertySet.forTests(
          stringProperty(StyleVariables.cssUriPropertyName("d12"), "/forms/issue/7641/theme.css") ::
          (1 to 11).toList.map(i => baseProperty(s"d$i", s"d${i + 1}"))
        )
      val theme = StyleVariables.resolveTheme("d1", None)
      assert(theme.names          == (1 to StyleVariables.MaxThemeDepth).toList.map(i => s"d$i"))
      assert(theme.unresolvedBase == "d11".some)
      assert(theme.cssUri.isEmpty)
      assert(StyleVariables.resolveTheme("d3", None).cssUri == "/forms/issue/7641/theme.css".some)
    }

    it("must read the base and the values of a theme for the profile, and ignore a value which only exists for other profiles") {
      implicit val propertySet: PropertySet =
        PropertySet.forTests(
          List(
            stringProperty(StyleVariables.cssUriPropertyName("2026"), "/apps/fr/themes/2026/theme.css"),
            baseProperty("acme", "2026"),
            variableProperty("acme",       "accent-color", "#111111"),
            baseProperty("acme-sales", "acme"),
            variableProperty("acme-sales", "accent-color", "").copy(profiles = List("mobile")),
            variableProperty("acme-sales", "link-color",   "#222222").copy(profiles = List("mobile")),
            baseProperty("tablet", "acme").copy(profiles = List("tablet")),
            stringProperty(StyleVariables.cssUriPropertyName("desktop"), "/apps/fr/themes/2026/theme.css"),
            variableProperty("desktop", "accent-color", "#333333").copy(profiles = List("mobile"))
          )
        )
      assert(StyleVariables.resolveTheme("acme-sales", None).light            == List("accent-color" -> "#111111"))
      assert(StyleVariables.resolveTheme("acme-sales", "mobile".some).light   == List("link-color" -> "#222222"))
      assert(StyleVariables.resolveTheme("tablet",     None).names.isEmpty)
      assert(StyleVariables.resolveTheme("tablet",     "tablet".some).names   == List("tablet", "acme", "2026"))
      // A value which only exists for another profile is not a property of the theme
      assert(StyleVariables.resolveTheme("desktop", None).ignoredProperties.isEmpty)
      assert(StyleVariables.resolveTheme("desktop", "mobile".some).ignoredProperties.map(_._1) == List("oxf.fr.style.themes.desktop.default.accent-color"))
    }

    it("must read the properties of a theme whatever their type, as a CSS file of type `xs:anyURI`") {
      implicit val propertySet: PropertySet =
        PropertySet.forTests(
          List(
            PropertyParams(Map.empty, StyleVariables.cssUriPropertyName("2026"), XMLConstants.XS_ANYURI_QNAME, "/apps/fr/themes/2026/theme.css"),
            baseProperty("acme", "2026"),
            PropertyParams(Map.empty, StyleVariables.variablePropertyName("acme", "base-font-size", None), XMLConstants.XS_INTEGER_QNAME, "15")
          )
        )
      assert(StyleVariables.themeKind("2026", None) == StyleVariables.ThemeKind.WithCssFile("/apps/fr/themes/2026/theme.css"))
      assert(StyleVariables.resolveTheme("acme", None).light == List("base-font-size" -> "15"))
    }

    it("must say why a theme has no CSS file, and name the theme which is ignored or the base which isn't a valid theme name") {
      def warnings(theme: String) = StyleVariables.cssFileWarnings(theme, StyleVariables.resolveTheme(theme, None))
      val rule = "(a theme has either a `css-uri` property, or a `base` property and values)"
      assert(warnings("acme-sales").isEmpty)
      assert(warnings("Bad_Name").isEmpty)
      assert(warnings("missing") == List(
        s"Ignoring theme 'missing', as it has no `oxf.fr.style.themes.missing.css-uri` and no `oxf.fr.style.themes.missing.base` property $rule; using the CSS file of theme '2026' instead"
      ))
      assert(warnings("other") == List(
        s"Ignoring theme 'other', as it has values, such as `oxf.fr.style.themes.other.default.link-color`, but no `oxf.fr.style.themes.other.base` property $rule; using the CSS file of theme '2026' instead"
      ))
      assert(warnings("file-and-base").isEmpty)
      assert(warnings("typo") == List(
        s"Theme 'typo' starts from theme '2206', which is ignored, as it has no `oxf.fr.style.themes.2206.css-uri` and no `oxf.fr.style.themes.2206.base` property $rule; using the CSS file of theme '2026' instead"
      ))
      assert(warnings("from-ignored").isEmpty)
      assert(warnings("bad-base") == List(
        "Theme 'bad-base': ignoring base 'Bad.Base' of theme 'bad-base', as it isn't a valid theme name (lowercase letters and digits, separated by hyphens); using the CSS file of theme '2026' instead"
      ))
      assert(warnings("loop-a") == List(
        "Theme 'loop-a' has no CSS file: its bases loop or are more than 10 themes deep; using the CSS file of theme '2026' instead"
      ))
      assert(StyleVariables.themeCssUri("acme-sales", None) == "/forms/issue/7641/theme.css".some)
    }

    it("must say once why each property of a theme is ignored, and nothing more for a base which loops") {
      def warnings(theme: String) = StyleVariables.ignoredPropertyWarnings(StyleVariables.resolveTheme(theme, None))
      val notAThemeProperty =
        "the properties of a theme are `css-uri`, `base`, and `default`, `dark` or `print` followed by the name of a variable (lowercase letters and digits, separated by hyphens)"
      val ofAcme =
        Set(
          s"Ignoring property `oxf.fr.style.themes.acme.default.Bad_Name`, as $notAThemeProperty",
          s"Ignoring property `oxf.fr.style.themes.acme.contrast.accent-color`, as $notAThemeProperty",
          s"Ignoring property `oxf.fr.style.themes.acme.default.link-color.*.*`, as $notAThemeProperty"
        )
      assert(warnings("acme").size == 3 && warnings("acme").toSet == ofAcme)
      assert(warnings("acme-sales").size == 4)
      assert(warnings("acme-sales").toSet == ofAcme + "Ignoring property `oxf.fr.style.themes.acme-sales.default.base-color`, as its value is not an allowed CSS value")
      assert(warnings("root").isEmpty)
      assert(warnings("loop-a").isEmpty)
      assert(StyleVariables.cssFileWarnings("loop-a", StyleVariables.resolveTheme("loop-a", None)).size == 1)
    }

    it("must list the themes which have their own CSS file, with a valid name, even the ones to ignore") {
      assert(StyleVariables.themesWithCssFile(None) == List("zeta", "root", "file-and-values", "file-and-base"))
    }

    it("must put each variable of the built-in themes in one family, between 10 and 25 families, the others last") {
      for (theme <- List("2025", "2026")) {
        val all      = StyleVariables.themeVariablesForPath(s"/apps/fr/themes/$theme/theme.css").get.all
        val families = StyleVariables.families(all)
        assert(families.size >= 10 && families.size <= 25, families.map(_.name))
        assert(families.flatMap(_.variables).sorted == all.toList.sorted)
        assert(families.last.name == StyleVariables.OtherFamily)
        def familyOf(name: String) = families.find(_.variables.contains(name)).map(_.name)
        assert(familyOf("accent-color")                     .contains("base"))
        assert(familyOf("button-primary-background-color")  .contains("button"))
        assert(familyOf("buttons-bar-width")                .contains("button"))
        assert(familyOf("add-on-color")                     .contains("control"))
        assert(familyOf("h1-font-size")                     .contains("text"))
        assert(familyOf("fb-background-color")              .contains("fb"))
      }
    }

    it("must find a known family for each variable of the built-in themes, except a few which fit no family") {
      val expectedOthers = List(
        "friendly-captcha-font-size",
        "inspector-font-size",
        "on-premise-captcha-label-color",
        "progress-background-color",
        "progress-bar-background-color",
        "revision-history-entry-background-color",
        "revision-history-entry-border-color",
        "revision-history-pane-head-background-color",
        "revision-history-pane-title-font-size",
        "tooltip-background-color",
        "tooltip-border-radius",
        "tooltip-color",
        "tooltip-font-size",
        "version-color",
        "wpaint-tool-active-background-color",
        "wpaint-tool-active-color",
        "wpaint-tool-hover-background-color",
        "wpaint-toolbar-background-color"
      )
      val knownNames = StyleVariables.KnownFamilies.map(_._1).toSet
      for (theme <- List("2025", "2026")) {
        val families  = StyleVariables.families(StyleVariables.themeVariablesForPath(s"/apps/fr/themes/$theme/theme.css").get.all)
        val automatic = families.filterNot(f => knownNames(f.name) || f.name == StyleVariables.OtherFamily).flatMap(_.variables)
        val others    = families.filter(_.name == StyleVariables.OtherFamily).flatMap(_.variables)
        val missing   = others.diff(expectedOthers)
        val extra     = expectedOthers.diff(others)
        def noFamily(names: List[String]) = s"No family of `KnownFamilies` matches these variables of the $theme theme: ${names.mkString(", ")}."
        val addPrefix = "Add their prefix to a family of `KnownFamilies`, in `StyleVariables.scala`"
        assert(automatic.isEmpty, s"${noFamily(automatic)} $addPrefix.")
        assert(missing.isEmpty,   s"${noFamily(missing)} $addPrefix, or, for a name which really fits no family, add it to `expectedOthers` in this test.")
        assert(extra.isEmpty,     s"These variables of `expectedOthers` are not in the `other` family of the $theme theme: ${extra.mkString(", ")}. Remove them from `expectedOthers` in this test.")
      }
    }

    it("must give a named theme the families of the CSS file of its base, and a theme with its own CSS file the families of that file") {
      val ownCss   = StyleVariables.resolveTheme("root",       None).cssUri.get
      val baseCss  = StyleVariables.resolveTheme("acme-sales", None).cssUri.get
      val expected = List(StyleVariables.Family("base", "", List("accent-color", "base-font-size")))
      assert(baseCss == ownCss)
      assert(StyleVariables.families(StyleVariables.themeVariablesForPath(baseCss).get.all) == expected)
    }

    it("must group the names which no family knows by their first word when enough names share it, else in the others") {
      val acme = List("acme-a", "acme-b", "acme-c", "acme-d", "acme-e")
      assert(
        StyleVariables.families((acme ::: List("acme2-a", "other-a", "other-b", "other-c", "other-d", "other-e", "zz-top", "link-color")).toSet) ==
          List(
            StyleVariables.Family("base",  "",      List("link-color")),
            StyleVariables.Family("acme",  "acme-*", acme),
            StyleVariables.Family("other", "",      List("acme2-a", "other-a", "other-b", "other-c", "other-d", "other-e", "zz-top"))
          )
      )
    }

    it("must give no family to a CSS file without variables, or which can't be read") {
      assert(StyleVariables.families(StyleVariables.themeVariables(".orbeon { color: red; }").all).isEmpty)
      assert(StyleVariables.families(Set.empty).isEmpty)
      assert(StyleVariables.themeVariablesForPath("/forms/issue/7641/missing.css").isEmpty)
    }

    it("must give the theme editor the families of the CSS file of a known theme only, else of the fallback theme") {
      def size(theme: String) = StyleVariables.themeVariablesForPath(s"/apps/fr/themes/$theme/theme.css").get.all.size
      assert(FormRunnerConfiguration.styleThemeCssUri("2025") == "/apps/fr/themes/2025/theme.css")
      assert(FormRunnerConfiguration.styleThemeCssUri("/config/properties-local.xml") == "/apps/fr/themes/2026/theme.css")
      val families = FormRunnerConfiguration.styleThemeVariables("2025") / "families" / "family"
      assert((families / "variable").size == size("2025"))
      assert(families.head.attValue("name") == "base" && families.head.attValue("label") == "")
      assert((FormRunnerConfiguration.styleThemeVariables("/config/properties-local.xml") / "families" / "family" / "variable").size == size("2026"))
    }

    it("must give a theme its own values and its CSS file from its base") {
      val theme = StyleVariables.resolveTheme("acme", None)
      assert(theme.names  == List("acme", "root"))
      assert(theme.cssUri == "/forms/issue/7641/theme.css".some)
      assert(theme.light  == List("accent-color" -> "#111111", "base-font-family" -> "'Source Sans 3', sans-serif", "base-font-size" -> "15px"))
      assert(theme.dark   == List("accent-color" -> "#aaaaaa"))
      assert(theme.print  == List("base-font-size" -> "14px"))
      assert(theme.ignoredTheme.isEmpty && theme.unresolvedBase.isEmpty)
      // A value with a name which isn't the name of a variable, for another variant, or with more after its name
      assert(theme.ignoredProperties.map(_._2).distinct == List(StyleVariables.IgnoredProperty.NotAThemeProperty))
      assert(theme.ignoredProperties.map(_._1).toSet == Set(
        "oxf.fr.style.themes.acme.default.Bad_Name",
        "oxf.fr.style.themes.acme.contrast.accent-color",
        "oxf.fr.style.themes.acme.default.link-color.*.*"
      ))
    }

    it("must add the values of a theme to those of its bases, remove a value with a blank one, and ignore an invalid value") {
      val theme = StyleVariables.resolveTheme("acme-sales", None)
      assert(theme.names   == List("acme-sales", "acme", "root"))
      assert(theme.cssUri  == "/forms/issue/7641/theme.css".some)
      assert(theme.light   == List("accent-color" -> "#333333", "base-font-family" -> "'Source Sans 3', sans-serif", "link-color" -> "#444444"))
      assert(theme.dark    == List("accent-color" -> "#cccccc", "base-color" -> "#dddddd"))
      assert(theme.print   == List("accent-color" -> "#bbbbbb", "base-font-size" -> "14px"))
      assert(theme.ignoredProperties.contains("oxf.fr.style.themes.acme-sales.default.base-color" -> StyleVariables.IgnoredProperty.InvalidValue))
    }

    it("must ignore a value with `url(` or `@import`, with the warning of the invalid values") {
      implicit val propertySet: PropertySet =
        PropertySet.forTests(
          List(
            stringProperty(StyleVariables.cssUriPropertyName("2026"), "/apps/fr/themes/2026/theme.css"),
            baseProperty("acme", "2026"),
            variableProperty("acme", "accent-color",          "#111111"),
            variableProperty("acme", "page-background-color", "#fff url(logo.png)"),
            variableProperty("acme", "accent-color",          "URL('dark.png')", variant = "dark".some),
            variableProperty("acme", "base-font-family",      "'@import'",       variant = "print".some)
          )
        )
      val theme = StyleVariables.resolveTheme("acme", None)
      assert(theme.light == List("accent-color" -> "#111111"))
      assert(theme.dark.isEmpty && theme.print.isEmpty)
      assert(StyleVariables.ignoredPropertyWarnings(theme).toSet == Set(
        "Ignoring property `oxf.fr.style.themes.acme.default.page-background-color`, as its value is not an allowed CSS value",
        "Ignoring property `oxf.fr.style.themes.acme.dark.accent-color`, as its value is not an allowed CSS value",
        "Ignoring property `oxf.fr.style.themes.acme.print.base-font-family`, as its value is not an allowed CSS value"
      ))
    }

    it("must stop at a base which loops") {
      val theme = StyleVariables.resolveTheme("loop-a", None)
      assert(theme.names          == List("loop-a", "loop-b"))
      assert(theme.unresolvedBase == "loop-a".some)
      assert(theme.light          == List("accent-color" -> "#a0a0a0", "link-color" -> "#b1b1b1"))
      assert(theme.cssUri.isEmpty)
    }

    it("must give no value and no CSS file to a theme without properties, or with an invalid base, and only its CSS file to a theme with an invalid name") {
      assert(StyleVariables.resolveTheme("missing", None).names.isEmpty)
      assert(StyleVariables.resolveTheme("missing", None).isEmpty && StyleVariables.resolveTheme("missing", None).cssUri.isEmpty)
      assert(StyleVariables.resolveTheme("bad-base", None).names == List("bad-base"))
      assert(StyleVariables.resolveTheme("Bad_Name", None).names  == List("Bad_Name"))
      assert(StyleVariables.resolveTheme("Bad_Name", None).cssUri == "/forms/issue/7641/bad.css".some)
      assert(StyleVariables.resolveTheme("Bad_Name", None).isEmpty)
      assert(StyleVariables.resolveTheme("", None).names.isEmpty)
    }

    it("must check the names of the themes") {
      for (name <- List("2026", "acme", "acme-sales", "a1-b2"))
        assert(StyleVariables.isValidThemeName(name), name)
      for (name <- List("", "*", "Acme", "acme_sales", "acme.sales", "-acme", "acme-", "acme--sales"))
        assert(! StyleVariables.isValidThemeName(name), name)
    }

    it("must find the variables which the theme doesn't declare") {
      assert(
        StyleVariables.unknownVariables(
          themeVariables = Set("accent-color", "base-font-size"),
          variables      = List(
            None                             -> List("accent-color" -> "#333333", "no-such-color" -> "#444444"),
            StyleVariables.PrintVariant.some -> List("base-font-size" -> "14px", "no-such-size" -> "1px")
          )
        ) == List("no-such-color" -> None, "no-such-size" -> StyleVariables.PrintVariant.some)
      )
    }

    it("must find the variables which the CSS of a theme declares") {

      val css =
        """.orbeon { --orbeon-accent-color: #333; --orbeon-base-font-size: 14px; color: var(--orbeon-unused-color); }
          |/* --orbeon-in-comment: red; */
          |@media screen { .orbeon.fr-color-scheme-dark { --orbeon-accent-color: #ccc; --orbeon-dark-only: 1; } }
          |@media print {
          |  .orbeon:has(.a) { --orbeon-page-background-color: white !important; }
          |  .orbeon, .orbeon .a { --orbeon-base-font-size: 13px; }
          |}
          |.after { --orbeon-after-print: 0; }""".stripMargin

      assert(
        StyleVariables.themeVariables(css) ==
          StyleVariables.ThemeVariables(
            all           = Set("accent-color", "base-font-size", "dark-only", "page-background-color", "after-print"),
            hasLightLayer = false,
            light         = Map("accent-color" -> "#333", "base-font-size" -> "14px", "after-print" -> "0"),
            dark          = Map("accent-color" -> "#ccc", "dark-only" -> "1")
          )
      )
    }

    it("must keep the values which the CSS of a theme writes for the screen, the last one first, and for the dark color scheme") {

      val css =
        """@layer orbeon-theme {
          |  .orbeon {
          |    --orbeon-accent-color: #1043a8;
          |    --orbeon-control-height: 34px;
          |    --orbeon-link-color: color-mix(in oklab,
          |      var(--orbeon-accent-color) 83%, black);
          |    --orbeon-control-border-color: #c2c4c8
          |  }
          |  @media screen { .orbeon { --orbeon-control-height: calc(max(20px, 1em) + 14px); } }
          |  @media (prefers-contrast: more) { .orbeon { --orbeon-control-border-color: #949494; } }
          |}
          |@layer orbeon-theme-variants {
          |  @media screen { .orbeon.fr-color-scheme-dark, .orbeon .fr-color-scheme-dark { --orbeon-accent-color: oklch(54% 0.17 262); } }
          |  @media screen and (prefers-color-scheme: dark) { .orbeon.fr-color-scheme-system { --orbeon-accent-color: oklch(54% 0.17 262); } }
          |  @media print { .orbeon { --orbeon-accent-color: black; --orbeon-print-only: 1; } }
          |}""".stripMargin

      val variables = StyleVariables.themeVariables(css)

      assert(variables.light == Map(
        "accent-color"         -> "#1043a8",
        "control-height"       -> "calc(max(20px, 1em) + 14px)",
        "link-color"           -> "color-mix(in oklab, var(--orbeon-accent-color) 83%, black)",
        "control-border-color" -> "#c2c4c8"
      ))
      assert(variables.dark == Map("accent-color" -> "oklch(54% 0.17 262)"))
    }

    it("must find the variables which a variable follows outside of print, those which follow it, and those with a dark value") {

      val css =
        """@layer orbeon-theme {
          |  .orbeon {
          |    --orbeon-accent-color: #1043a8;
          |    --orbeon-button-color: var(--orbeon-accent-color);
          |    --orbeon-check-color : var( --orbeon-button-color );
          |    --orbeon-mix-color   : color-mix(in oklab, var(--orbeon-accent-color) 5%, var(--orbeon-page-color));
          |    --orbeon-page-color  : white
          |  }
          |}
          |@layer orbeon-theme-variants {
          |  @media screen { .orbeon.fr-color-scheme-dark { --orbeon-accent-color: #3368d0; --orbeon-button-color: var(--orbeon-accent-color); } }
          |  /* --orbeon-in-comment: var(--orbeon-accent-color); */
          |  @media print { .orbeon { --orbeon-print-only: var(--orbeon-accent-color); --orbeon-page-color: var(--orbeon-print-color); } }
          |}""".stripMargin

      val variables = StyleVariables.themeVariables(css)

      assert(variables.follows == Map(
        "button-color" -> List("accent-color"),
        "check-color"  -> List("button-color"),
        "mix-color"    -> List("accent-color", "page-color")
      ))
      assert(variables.dark.keySet == Set("accent-color", "button-color"))
      assert(StyleVariables.followers(variables.follows, "accent-color") == Set("button-color", "check-color", "mix-color"))
      assert(StyleVariables.followers(variables.follows, "page-color")   == Set("mix-color"))
      assert(StyleVariables.followers(variables.follows, "check-color").isEmpty)
      assert(StyleVariables.followers(Map("a" -> List("b"), "b" -> List("a")), "a") == Set("b"))
    }

    // The theme editor shows the main variables first, with a control for their kind
    it("must list 27 main variables, in known domains, which both built-in themes declare with a value of their kind, and a dark value for colors") {

      val Kinds = Map(
        StyleVariables.ColorKind   -> """#[0-9a-fA-F]{3,8}|[a-z]+|(rgb|rgba|hsl|hsla|oklch|oklab|color-mix)\(.*\)""".r,
        StyleVariables.LengthKind  -> """0|[0-9]+(\.[0-9]+)?(px|em)""".r,
        StyleVariables.FontKind    -> """[^()]*[A-Za-z][^()]*""".r,
        StyleVariables.WeightKind  -> """normal|bold|[1-9]00""".r,
        StyleVariables.DisplayKind -> """block|none""".r
      )

      assert(StyleVariables.MainVariables.size == 27)
      assert(StyleVariables.MainVariables.map(_.name).distinct.size == 27)
      assert(StyleVariables.MainVariables.forall(v => StyleVariables.MainDomains.contains(v.domain) && Kinds.contains(v.kind)))

      for (theme <- List("2025", "2026")) {

        val variables = StyleVariables.themeVariables(themeCss(theme))

        for (v <- StyleVariables.MainVariables) {
          assert(variables.all(v.name), s"$theme: ${v.name}")
          val value = variables.light.getOrElse(v.name, "")
          assert(Kinds(v.kind).matches(value), s"$theme: ${v.name}: `$value` isn't a value of kind ${v.kind}")
          if (v.kind == StyleVariables.ColorKind)
            assert(variables.dark.get(v.name).exists(Kinds(v.kind).matches), s"$theme: ${v.name} has no dark value")
        }
      }
    }

    it("must give the theme editor the main variables with the number of variables which follow them, and the variables which a variable follows") {
      val main = FormRunnerConfiguration.styleThemeVariables("2026") / "main" / "domain" / "variable"
      assert(main.size == 27)
      def followers(name: String) = main.find(_.attValue("name") == name).get.attValue("followers").toInt
      // The variables which follow the accent include the primary button, and the checked boxes through it
      val follows2026     = StyleVariables.themeVariablesForPath("/apps/fr/themes/2026/theme.css").get.follows
      val accentFollowers = StyleVariables.followers(follows2026, "accent-color")
      assert(accentFollowers("button-primary-background-color") && accentFollowers("checkable-checked-background-color"))
      assert(followers("accent-color") == accentFollowers.size)
      assert(StyleVariables.followers(follows2026, "base-muted-color")("hint-color"))
      assert(followers("base-muted-color") == StyleVariables.followers(follows2026, "base-muted-color").size)
      val variables = FormRunnerConfiguration.styleThemeVariables("2026") / "families" / "family" / "variable"
      def follows(name: String) = variables.find(_.attValue("name") == name).get.attValue("follows")
      assert(follows("hint-color") == "base-muted-color")
      assert(follows("button-primary-color") == "accent-contrast-color")
      assert(follows("accent-color") == "")
    }

    it("must give the theme editor the values which the CSS file of a theme writes, with a dark value only for the variables which have one") {

      val themeVariables = StyleVariables.themeVariablesForPath("/apps/fr/themes/2026/theme.css").get

      def check(variables: collection.Seq[NodeInfo]): Unit =
        for (v <- variables) {
          val name = v.attValue("name")
          assert(v.attValueOpt("value")      == themeVariables.light.get(name), name)
          assert(v.attValueOpt("dark-value") == themeVariables.dark.get(name),  name)
        }

      val main = FormRunnerConfiguration.styleThemeVariables("2026") / "main" / "domain" / "variable"
      check(main)
      check(FormRunnerConfiguration.styleThemeVariables("2026") / "families" / "family" / "variable")

      def value(name: String, att: String) = main.find(_.attValue("name") == name).get.attValueOpt(att)
      assert(value("link-color", "value").contains("color-mix(in oklab, var(--orbeon-accent-color) 83%, black)"))
      assert(main.filter(_.attValue("kind") == StyleVariables.ColorKind).forall(_.attValueOpt("dark-value").exists(_.nonEmpty)))
      assert(value("base-font-size", "value").contains("14px"))
      assert(value("base-font-size", "dark-value").isEmpty)
    }

    it("must find whether the CSS of a theme puts its light values in the `orbeon-theme` layer") {
      assert(  StyleVariables.themeVariables("@layer orbeon-theme {\n  .orbeon { --orbeon-accent-color: #333; }\n}").hasLightLayer)
      assert(  StyleVariables.themeVariables("@layer orbeon-theme{.orbeon{--orbeon-accent-color:#333}}").hasLightLayer)
      assert(! StyleVariables.themeVariables(".orbeon { --orbeon-accent-color: #333; }").hasLightLayer)
      assert(! StyleVariables.themeVariables("/* @layer orbeon-theme { */ .orbeon { --orbeon-accent-color: #333; }").hasLightLayer)
      assert(! StyleVariables.themeVariables("@layer orbeon-themes { .orbeon { --orbeon-accent-color: #333; } }").hasLightLayer)
    }

    it("must read the variables of a theme from its CSS resource, and nothing if the CSS can't be read") {
      assert(
        StyleVariables.themeVariablesForPath("/forms/issue/7641/theme.css") ==
          StyleVariables.ThemeVariables(
            all           = Set("accent-color", "base-font-size"),
            hasLightLayer = false,
            light         = Map("accent-color" -> "#1043a8", "base-font-size" -> "14px")
          ).some
      )
      assert(StyleVariables.themeVariablesForPath("/forms/issue/7641/theme.css") == StyleVariables.themeVariablesForPath(" /forms/issue/7641/theme.css "))
      assert(StyleVariables.themeVariablesForPath("/forms/issue/7641/missing.css").isEmpty)
      assert(StyleVariables.themeVariablesForPath("https://example.org/theme.css").isEmpty)
      assert(StyleVariables.themeVariablesForPath("//example.org/theme.css").isEmpty)
      assert(StyleVariables.themeVariablesForPath(null).isEmpty)
    }

    for (theme <- List("2025", "2026"))
      it(s"must put the light values of the $theme theme in a layer, and its dark and print blocks in a later layer") {

        val css    = themeCss(theme)
        val blocks = topLevelBlocks(css)

        assert(css.trim.startsWith(StyleVariables.LayerOrder))
        assert(blocks.map(_._1) == List("@layer orbeon-theme", "@layer orbeon-theme-variants"))

        val lightContent  = blocks.head._2
        val variantBlocks = topLevelBlocks(blocks(1)._2)

        assert("""(?s)^\s*\.orbeon \{[^}]*--orbeon-accent-color:""".r.findFirstIn(lightContent).isDefined)
        assert(variantBlocks.forall { case (header, _) => header.startsWith("@media ") }, variantBlocks.map(_._1))
        assert(variantBlocks.exists { case (header, content) => header == "@media screen" && content.trim.startsWith(".orbeon.fr-color-scheme-dark,") })

        val printBlocks = variantBlocks.collect { case (header, content) if header == "@media print" => content }
        assert(printBlocks.exists(content => """(?s)^\s*\.orbeon \{[^}]*--orbeon-base-font-size:""".r.findFirstIn(content).isDefined))
        // Only the gray borders of black-and-white PDF files depend on a color mode
        assert(
          printBlocks.flatMap("""([^{}]*\.fr-pdf-color-mode-[a-z-]+)\s*[,{]""".r.findAllMatchIn(_).map(_.group(1).trim)) ==
            List(".orbeon.fr-pdf-color-mode-black-and-white")
        )
      }

    it("must read the variables of the built-in themes") {
      for (theme <- List("2025", "2026"))
        assert(StyleVariables.themeVariablesForPath(s"/apps/fr/themes/$theme/theme.css").exists(t => t.all("accent-color") && t.hasLightLayer), theme)
    }

    it("must produce CSS without a media query for the light values, and nothing without variables") {
      assert(
        StyleVariables.toCss(List("accent-color" -> "#333333", "base-font-size" -> "15px"), Nil, Nil, hasLightLayer = true) ==
          layeredCss("--orbeon-accent-color: #333333; --orbeon-base-font-size: 15px;".some).some
      )
      assert(StyleVariables.toCss(Nil, Nil, Nil, hasLightLayer = true).isEmpty)
    }

    // A custom theme copied from the `theme.less` of an earlier version has no layer, and would win over the layer
    it("must produce the light values outside of any layer for a theme which doesn't put its light values in a layer") {
      assert(
        StyleVariables.toCss(List("accent-color" -> "#333333"), List("accent-color" -> "#cccccc"), List("base-font-size" -> "14px"), hasLightLayer = false) ==
          (unlayeredLightCss("--orbeon-accent-color: #333333;") + " " + darkCss("--orbeon-accent-color: #cccccc;") + " " + printCss("--orbeon-base-font-size: 14px;")).some
      )
      assert(StyleVariables.toCss(Nil, Nil, Nil, hasLightLayer = false).isEmpty)
    }

    it("must produce screen-only CSS for the dark values, after the light values") {
      assert(
        StyleVariables.toCss(List("accent-color" -> "#333333"), List("accent-color" -> "#cccccc", "base-color" -> "#dddddd"), Nil, hasLightLayer = true) ==
          layeredCss("--orbeon-accent-color: #333333;".some, darkCss("--orbeon-accent-color: #cccccc; --orbeon-base-color: #dddddd;")).some
      )
      assert(StyleVariables.toCss(Nil, List("accent-color" -> "#cccccc"), Nil, hasLightLayer = true) == layeredCss(None, darkCss("--orbeon-accent-color: #cccccc;")).some)
    }

    it("must produce print-only CSS for the print values, after the light and dark values") {
      assert(
        StyleVariables.toCss(List("accent-color" -> "#333333"), List("accent-color" -> "#cccccc"), List("base-font-size" -> "14px"), hasLightLayer = true) ==
          layeredCss("--orbeon-accent-color: #333333;".some, darkCss("--orbeon-accent-color: #cccccc;"), printCss("--orbeon-base-font-size: 14px;")).some
      )
      assert(StyleVariables.toCss(Nil, Nil, List("base-font-size" -> "14px"), hasLightLayer = true) == layeredCss(None, printCss("--orbeon-base-font-size: 14px;")).some)
    }

    // The dark values must apply exactly when the dark blocks of the themes apply
    for (theme <- List("2025", "2026"))
      it(s"must use the media queries and selectors of the dark blocks of the $theme theme for the dark values") {

        def darkRules(css: String, layer: String): List[(String, String)] =
          for {
            (`layer`, layerContent) <- topLevelBlocks(css)
            (media, mediaContent)   <- topLevelBlocks(layerContent)
            (selector, _)           <- topLevelBlocks(mediaContent)
            if selector.contains("fr-color-scheme-")
          } yield
            media -> selector.replaceAll("""\s+""", " ")

        val generated = StyleVariables.toCss(Nil, List("accent-color" -> "#cccccc"), Nil, hasLightLayer = true).get

        assert(darkRules(generated, "@layer orbeon-properties-variants").size == 2)
        assert(darkRules(generated, "@layer orbeon-properties-variants") == darkRules(themeCss(theme), "@layer orbeon-theme-variants").distinct)
      }
  }

  // The head of the page is kept with the compiled form, which `new` and `edit` can share, so each test uses its own
  // form, or the `view` mode
  describe("Style variables in Form Runner pages") {

    it("must not produce a stylesheet without properties") {
      assert(styleVariablesStylesheets("8055", "new").isEmpty)
    }

    it("must produce a stylesheet with the variables of the theme of the form and of its bases, without the invalid values") {
      assert(
        styleVariablesStylesheets(
          "7641",
          "new",
          stringProperty("oxf.fr.style.theme.issue.7641", "t7641"),
          stringProperty("oxf.fr.style.theme.issue.7640", "t7640"),
          baseProperty("t7641base", "2026"),
          variableProperty("t7641base", "accent-color",   "#111111"),
          variableProperty("t7641base", "base-font-size", "15px"),
          variableProperty("t7641base", "base-color",     "black; } .orbeon { display: none"),
          variableProperty("t7641base", "accent-color",   "#aaaaaa",                       variant = "dark".some),
          variableProperty("t7641base", "base-font-size", "16px",                          variant = "dark".some),
          variableProperty("t7641base", "base-font-size", "12px",                          variant = "print".some),
          baseProperty("t7641", "t7641base"),
          variableProperty("t7641",     "accent-color",   "#333333"),
          variableProperty("t7641",     "base-font-size", "",                              variant = "dark".some),
          variableProperty("t7641",     "base-color",     "white; } .orbeon { color: red", variant = "dark".some),
          variableProperty("t7641",     "base-color",     "red; } .orbeon { color: red",   variant = "print".some),
          baseProperty("t7640", "2026"),
          variableProperty("t7640",     "link-color",     "#444444")
        ) ==
          List(layeredCss("--orbeon-accent-color: #333333; --orbeon-base-font-size: 15px;".some, darkCss("--orbeon-accent-color: #aaaaaa;"), printCss("--orbeon-base-font-size: 12px;")))
      )
    }

    // A stylesheet with `url(` or `@import` would stay inline, where a strict CSP blocks it
    it("must serve the stylesheet of a theme by URL, without its values with `url(` or `@import`") {
      assert(
        styleVariablesStylesheets(
          "8053",
          "new",
          stringProperty("oxf.fr.style.theme.issue.8053", "t8053"),
          baseProperty("t8053", "2026"),
          variableProperty("t8053", "accent-color",          "#333333"),
          variableProperty("t8053", "page-background-color", "#fff url(logo.png)"),
          variableProperty("t8053", "base-font-family",      "'url(a'"),
          variableProperty("t8053", "link-color",            "'@import'"),
          variableProperty("t8053", "accent-color",          "URL(\"dark.png\")", variant = "dark".some)
        ) ==
          List(layeredCss("--orbeon-accent-color: #333333;".some))
      )
    }

    it("must not produce a stylesheet for the preview form of the theme editor, which gets its theme from the editor") {
      assert(
        styleVariablesStylesheetsOf(
          "orbeon",
          "theme-preview",
          "new",
          stringProperty("oxf.fr.style.theme.orbeon.theme-preview", "tpreview"),
          baseProperty("tpreview", "2026"),
          variableProperty("tpreview", "accent-color", "#333333")
        ).isEmpty
      )
    }

    it("must produce a stylesheet with the dark values only in `view` mode") {
      assert(
        styleVariablesStylesheets(
          "7641",
          "view",
          stringProperty("oxf.fr.style.theme.issue.7641", "t7641view"),
          baseProperty("t7641view", "2026"),
          variableProperty("t7641view", "accent-color", "#aaaaaa", variant = "dark".some)
        ) ==
          List(layeredCss(None, darkCss("--orbeon-accent-color: #aaaaaa;")))
      )
    }

    it("must produce the light values outside of any layer with a custom theme which doesn't put its light values in a layer") {
      assert(
        styleVariablesStylesheets(
          "8054",
          "new",
          stringProperty("oxf.fr.style.theme.issue.8054",          "custom7641-acme"),
          stringProperty("oxf.fr.style.themes.custom7641.css-uri", "/forms/issue/7641/theme.css"),
          baseProperty("custom7641-acme", "custom7641"),
          variableProperty("custom7641-acme", "accent-color",   "#333333"),
          variableProperty("custom7641-acme", "base-font-size", "12px", variant = "print".some)
        ) ==
          List(unlayeredLightCss("--orbeon-accent-color: #333333;") + " " + printCss("--orbeon-base-font-size: 12px;"))
      )
    }
  }

  describe("Style variables and PDF") {

    // The theme isn't available to the PDF renderer here, so the test form sets the font sizes in its own style element
    it("must apply the light value to the PDF, and not the dark value") {
      val (_, content, _) =
        runFormRunnerReturnContent(
          app        = "issue",
          form       = "7641",
          mode       = "pdf",
          documentId = DocumentId.some,
          attributes = propertiesOverride(
            stringProperty("oxf.fr.style.theme.issue.7641", "t7641pdf"),
            baseProperty("t7641pdf", "2026"),
            variableProperty("t7641pdf", "label-font-size", "30px"),
            variableProperty("t7641pdf", "label-font-size", "40px", variant = "dark".some)
          )
        )

      val labelSizes = fontSizes(content.body, "Label7641")
      val valueSizes = fontSizes(content.body, "Value7641")
      val sizes      = s"label: $labelSizes, value: $valueSizes"

      // 30px for the label, compared to 10px for the value
      assert(labelSizes.size == 9 && labelSizes.distinct.size == 1, sizes)
      assert(valueSizes.size == 9 && valueSizes.distinct.size == 1, sizes)
      assert(math.abs(labelSizes.head / valueSizes.head - 3f) < 0.05f, sizes)
    }
  }
}
