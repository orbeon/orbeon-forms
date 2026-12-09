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
import org.orbeon.io.{CharsetNames, IOUtils}
import org.orbeon.oxf.cache.{CacheKey, ObjectCache}
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.resources.ResourceManagerWrapper
import org.orbeon.oxf.util.CoreUtils.BooleanOps
import org.orbeon.oxf.util.StringUtils.*


// Themes, as `oxf.fr.style.themes.<theme>.*` properties:
//
// - `css-uri`: CSS file of the theme
// - `base`: theme which this theme starts from
// - `default.<name>`, `dark.<name>`, `print.<name>`: value of a variable, `<name>` without its --orbeon- prefix. The
//   default value also applies to the dark mode and print, unless the CSS file of the theme or a `dark` or `print`
//   property gives them their own. The variant comes before the name, as a property name can't be the start of another
//   one: with `oxf.fr.style.themes.acme.accent-color` and `oxf.fr.style.themes.acme.accent-color.dark`, the first one
//   would not be listed.
//
// A theme either has a CSS file, as the built-in themes, or starts from a base and gives values to variables. A base and
// values given to a theme which has a CSS file are ignored. A theme with neither a CSS file nor a base is ignored, as a
// base which doesn't exist would be.
object StyleVariables {

  val ThemesPropertyPrefix = "oxf.fr.style.themes"
  val DefaultVariant       = "default"
  val DarkVariant          = "dark"
  val PrintVariant         = "print"
  val Variants             = Set(DarkVariant, PrintVariant)
  val MaxThemeDepth        = 10

  // Theme whose CSS file is used when a theme has none, directly or through its bases
  val FallbackTheme        = "2025"

  val ThemeRule            = "a theme has either a `css-uri` property, or a `base` property and values"

  private val ThemeNameRE     = "[a-z0-9]+(-[a-z0-9]+)*".r
  private val VariableNameRE  = "[a-z][a-z0-9]*(-[a-z0-9]+)*".r
  // `<` could close the style element. A tab is the only control character which CSS reads as a space on a line.
  private val ForbiddenRE     = """[<\x00-\x08\x0A-\x1F\x7F]""".r
  // In a string, a backslash only starts a hexadecimal escape, as in "\f05a", which can't escape a quote
  private val InvalidEscapeRE = """\\(?![0-9a-fA-F])""".r

  def isValidName(name: String): Boolean =
    VariableNameRE.matches(name)

  def isValidThemeName(name: String): Boolean =
    ThemeNameRE.matches(name)

  // The value is written as is to a stylesheet, so it must not close its declaration, on its own or with what follows it.
  // This reads the value as the CSS tokenizer does: a string ends at its quote, and `url(` without a quote starts a URL
  // which ends at the next parenthesis, where a quote doesn't start a string.
  def isValidValue(value: String): Boolean = {

    def isSpace(c: Char) = c == ' ' || c == '\t'
    def isQuote(c: Char) = c == '\'' || c == '"'

    def skipSpaces(from: Int): Int =
      value.indexWhere(! isSpace(_), from) match {
        case -1 => value.length
        case i  => i
      }

    // End of the declaration, block, escape, priority or comment
    def isForbiddenOutsideStrings(i: Int): Boolean =
      ";{}[]\\!".contains(value.charAt(i)) || value.startsWith("/*", i)

    @annotation.tailrec
    def scan(i: Int, depth: Int, inUnquotedUrl: Boolean): Boolean =
      if (i == value.length)
        depth == 0
      else if (isQuote(value.charAt(i))) {
        val end = value.indexOf(value.charAt(i), i + 1)
        if (inUnquotedUrl || end == -1 || InvalidEscapeRE.findFirstIn(value.substring(i + 1, end)).isDefined)
          false
        else
          scan(end + 1, depth, inUnquotedUrl = false)
      } else if (isForbiddenOutsideStrings(i))
        false
      else
        value.charAt(i) match {
          case '(' if inUnquotedUrl =>
            false
          case '(' =>
            val isUrl = value.regionMatches(true, i - 3, "url", 0, 3)
            val next  = skipSpaces(i + 1)
            if (isUrl)
              scan(next, depth + 1, inUnquotedUrl = next < value.length && ! isQuote(value.charAt(next)))
            else
              scan(i + 1, depth + 1, inUnquotedUrl = false)
          case ')' =>
            if (depth == 0) false else scan(i + 1, depth - 1, inUnquotedUrl = false)
          case c if inUnquotedUrl && isSpace(c) =>
            // Spaces only end an unquoted URL
            val next = skipSpaces(i)
            if (next < value.length && value.charAt(next) == ')') scan(next, depth, inUnquotedUrl) else false
          case _ =>
            scan(i + 1, depth, inUnquotedUrl)
        }

    value.nonEmpty && ForbiddenRE.findFirstIn(value).isEmpty && scan(0, 0, inUnquotedUrl = false)
  }

  // Names are without their `--orbeon-` prefix. `follows` gives, for each variable, the other variables which its value
  // refers to, print excluded. `light` and `dark` have the values as written in the file. `light` has the values for
  // the screen, whatever the preferences of the user. `dark` has the variables with their own dark value.
  case class ThemeVariables(
    all           : Set[String],
    hasLightLayer : Boolean,
    follows       : Map[String, List[String]] = Map.empty,
    light         : Map[String, String]       = Map.empty,
    dark          : Map[String, String]       = Map.empty
  )

  private val CssCommentRE          = """(?s)/\*.*?\*/""".r
  private val VariableDeclarationRE = """--orbeon-([a-z][a-z0-9-]*)\s*:""".r
  private val LightLayerRE          = """@layer\s+orbeon-theme\s*\{""".r
  private val DeclarationRE         = """(?s)--orbeon-([a-z][a-z0-9-]*)\s*:(.*)""".r
  private val VariableReferenceRE   = """var\(\s*--orbeon-([a-z][a-z0-9-]*)""".r

  // `blocks` has the headers of the blocks the declaration is in, the innermost first
  private case class Declaration(name: String, value: String, blocks: List[String])

  // Not a real CSS parser: it expects no `;`, `{` or `}` in the values. The themes are written this way.
  private def declarations(cssWithoutComments: String): List[Declaration] = {

    val result  = collection.mutable.ListBuffer[Declaration]()
    val current = new java.lang.StringBuilder
    var blocks  = List.empty[String]

    def text(): String = {
      val s = current.toString.trim
      current.setLength(0)
      s
    }

    def declaration(): Unit =
      text() match {
        case DeclarationRE(name, value) if blocks.nonEmpty => result += Declaration(name, value.trim, blocks)
        case _                                             =>
      }

    cssWithoutComments.foreach {
      case '{' => blocks ::= text().replaceAll("""\s+""", " ")
      case '}' => declaration(); blocks = blocks.drop(1)
      case ';' => declaration()
      case c   => current.append(c)
    }

    result.toList
  }

  def themeVariables(css: String): ThemeVariables = {

    val withoutComments = CssCommentRE.replaceAllIn(css, "")
    val all             = declarations(withoutComments)

    def isPrint(d: Declaration) = d.blocks.exists(_.startsWith("@media print"))
    def isDark (d: Declaration) = d.blocks.exists(_.contains("fr-color-scheme-dark"))

    // Excludes print, the preferences of the user such as more contrast, and the dark values of the system color scheme
    def isAlwaysOnScreen(d: Declaration) = d.blocks.forall(b => ! b.startsWith("@media") || b == "@media screen")

    // As in the cascade, the last declaration wins: the themes declare all their variables on the same elements
    def values(ds: List[Declaration]): Map[String, String] =
      ds.map(d => d.name -> d.value.replaceAll("""\s+""", " ")).toMap

    ThemeVariables(
      all           = VariableDeclarationRE.findAllMatchIn(withoutComments).map(_.group(1)).toSet,
      hasLightLayer = LightLayerRE.findFirstIn(withoutComments).isDefined,
      follows       =
        all.filterNot(isPrint).groupBy(_.name).map { case (name, ds) =>
          name -> ds.flatMap(d => VariableReferenceRE.findAllMatchIn(d.value).map(_.group(1))).distinct.filter(_ != name)
        }.filter(_._2.nonEmpty),
      light         = values(all.filter(d => isAlwaysOnScreen(d) && ! isDark(d))),
      dark          = values(all.filter(isDark))
    )
  }

  // The variables which follow this one, directly or through other variables
  def followers(follows: Map[String, List[String]], name: String): Set[String] = {

    val followedBy =
      follows.toList.flatMap { case (n, refs) => refs.map(_ -> n) }.groupMap(_._1)(_._2)

    @annotation.tailrec
    def loop(todo: List[String], seen: Set[String]): Set[String] =
      todo match {
        case Nil          => seen
        case head :: tail =>
          val next = followedBy.getOrElse(head, Nil).filterNot(seen).distinct
          loop(next ::: tail, seen ++ next)
      }

    loop(List(name), Set.empty) - name
  }

  // The variables from which the built-in themes derive most of the others. The theme editor shows them first, with
  // labels from its resources. The names of the variables added in 2026 may still change: they are listed only here.
  case class MainVariable(name: String, domain: String, kind: String)

  val ColorKind  = "color"
  val LengthKind = "length"
  val FontKind   = "font"
  val WeightKind = "weight"

  val MainDomains: List[String] = List("text", "surfaces", "borders", "accent", "feedback", "typography", "corners")

  val MainVariables: List[MainVariable] = List(
    MainVariable("base-color",                         "text",       ColorKind),
    MainVariable("base-strong-color",                  "text",       ColorKind),
    MainVariable("base-muted-color",                   "text",       ColorKind),
    MainVariable("page-background-color",              "surfaces",   ColorKind),
    MainVariable("form-background-color",              "surfaces",   ColorKind),
    MainVariable("control-background-color",           "surfaces",   ColorKind),
    MainVariable("control-read-only-background-color", "surfaces",   ColorKind),
    MainVariable("floating-background-color",          "surfaces",   ColorKind),
    MainVariable("base-muted-background-color",        "surfaces",   ColorKind),
    MainVariable("base-strong-background-color",       "surfaces",   ColorKind),
    MainVariable("base-border-color",                  "borders",    ColorKind),
    MainVariable("control-border-color",               "borders",    ColorKind),
    MainVariable("accent-color",                       "accent",     ColorKind),
    MainVariable("accent-contrast-color",              "accent",     ColorKind),
    MainVariable("link-color",                         "accent",     ColorKind),
    MainVariable("error-color",                        "feedback",   ColorKind),
    MainVariable("warning-color",                      "feedback",   ColorKind),
    MainVariable("info-color",                         "feedback",   ColorKind),
    MainVariable("success-color",                      "feedback",   ColorKind),
    MainVariable("base-font-family",                   "typography", FontKind),
    MainVariable("base-font-size",                     "typography", LengthKind),
    MainVariable("base-font-weight",                   "typography", WeightKind),
    MainVariable("control-border-radius",              "corners",    LengthKind),
    MainVariable("button-border-radius",               "corners",    LengthKind),
    MainVariable("body-decorations-border-radius",     "corners",    LengthKind),
    MainVariable("floating-border-radius",             "corners",    LengthKind)
  )

  // Families of variables, for the theme editor. A name belongs to the first known family with a prefix which is the
  // name, or the start of the name before a `-`. The other names (for example, those of a custom CSS file) are grouped
  // by their first word when at least `MinFamilySize` names share it, else they go to `other`. Only a family of a first
  // word has a label: the prefix of its names. The theme editor has the labels of the known families in its resources.
  case class Family(name: String, label: String, variables: List[String])

  val OtherFamily   = "other"
  val MinFamilySize = 5

  private[fr] val KnownFamilies: List[(String, List[String])] = List(
    "base"     -> List("base", "accent", "link", "page", "form", "body", "view", "focus", "transition", "stripe", "floating"),
    "label"    -> List("label", "hint", "required", "grid", "cell"),
    "control"  -> List("control", "textarea", "add-on", "checkable", "choice", "segmented", "field", "attachment", "typed", "handwritten", "image", "multiple", "search"),
    "button"   -> List("button", "buttons"),
    "help"     -> List("help"),
    "alert"    -> List("alert", "active", "info", "warning", "success", "message", "toast"),
    "error"    -> List("error", "invalid"),
    "section"  -> List("section", "subsection"),
    "repeat"   -> List("repeat", "repeater", "repetition"),
    "table"    -> List("table"),
    "pill"     -> List("pill"),
    "status"   -> List("status", "badge"),
    "dropdown" -> List("dropdown", "picker"),
    "tab"      -> List("tab"),
    "toc"      -> List("toc"),
    "navbar"   -> List("navbar"),
    "dialog"   -> List("dialog", "lightbox"),
    "text"     -> List("h1", "h2", "h3", "h4", "h5", "h6", "code", "pre", "kbd", "blockquote", "sub", "syntax", "fa", "header"),
    "landing"  -> List("landing"),
    "fb"       -> List("fb")
  )

  def families(names: collection.Set[String]): List[Family] = {

    def knownFamily(name: String): Option[String] =
      KnownFamilies.collectFirst {
        case (family, prefixes) if prefixes.exists(p => name == p || name.startsWith(p + "-")) => family
      }

    val (known, others) = names.toList.sorted.partition(knownFamily(_).isDefined)

    val (large, small) =
      others.groupBy(_.splitTo[List]("-").head).toList.sortBy(_._1)
        .partition { case (word, names) => names.size >= MinFamilySize && word != OtherFamily && ! KnownFamilies.exists(_._1 == word) }

    (
      KnownFamilies.map { case (family, _) => Family(family, "", known.filter(knownFamily(_).contains(family))) } :::
      large.map { case (word, names) => Family(word, s"$word-*", names) } :::
      List(Family(OtherFamily, "", small.flatMap(_._2).sorted))
    ).filter(_.variables.nonEmpty)
  }

  private case class ThemeVariablesKey(path: String) extends CacheKey

  def themeVariablesForPath(path: String): Option[ThemeVariables] = {
    // `None` if the path isn't that of a resource, as for a theme served by another site
    val resourceManager = ResourceManagerWrapper.instance
    path.trimAllToOpt.filter(resourceManager.exists).map { p =>
      val cache        = ObjectCache.instance
      val key          = ThemeVariablesKey(p)
      val lastModified = resourceManager.lastModified(p, true)
      Option(cache.findValid(key, lastModified)).collect { case v: ThemeVariables => v }.getOrElse {
        val variables = themeVariables(IOUtils.readStreamAsStringAndClose(resourceManager.getContentAsStream(p), CharsetNames.Utf8.some))
        cache.add(key, lastModified, variables)
        variables
      }
    }
  }

  // Reads the value whatever the type of the property: a CSS file can be an `xs:anyURI`
  private def nonBlankValue(name: String, profileOpt: Option[String])(implicit propertySet: PropertySet): Option[String] =
    propertySet.getPropertyOpt(name, profileOpt).flatMap(_.nonBlankStringValue)

  def cssUriPropertyName(theme: String): String =
    s"$ThemesPropertyPrefix.$theme.css-uri"

  def basePropertyName(theme: String): String =
    s"$ThemesPropertyPrefix.$theme.base"

  def variablePropertyName(theme: String, name: String, variant: Option[String]): String =
    s"$ThemesPropertyPrefix.$theme.${variant.getOrElse(DefaultVariant)}.$name"

  // The theme editor calls these the built-in themes
  def themesWithCssFile(profileOpt: Option[String])(implicit propertySet: PropertySet): List[String] =
    propertySet.propertiesStartsWith(ThemesPropertyPrefix, matchWildcards = false)
      .flatMap(_.splitTo[List](".").drop(ThemesPropertyPrefix.splitTo[List](".").size) match {
        case theme :: "css-uri" :: Nil if isValidThemeName(theme) => theme.some
        case _                                                    => None
      })
      .distinct
      .filter(theme => nonBlankValue(cssUriPropertyName(theme), profileOpt).isDefined)
      .sorted(Ordering[String].reverse)

  def unknownVariables(
    themeVariables : Set[String],
    variables      : List[(Option[String], List[(String, String)])]
  ): List[(String, Option[String])] =
    for {
      (variant, vars) <- variables
      (name, _)       <- vars
      if ! themeVariables(name)
    } yield
      name -> variant

  private sealed trait ThemeProperty
  private object ThemeProperty {
    case object CssUri                                       extends ThemeProperty
    case object Base                                         extends ThemeProperty
    case class  Value(variant: Option[String], name: String) extends ThemeProperty
    case object Unknown                                      extends ThemeProperty
  }

  // The name of a theme is one segment of the names of its properties
  private def isOneSegment(theme: String): Boolean =
    ! theme.exists(c => c == '.' || c == '*')

  // The names are listed whatever the profile. A property which doesn't exist for this profile is left out: read as a
  // blank value, it would remove the value of a base.
  private def themeProperties(theme: String, profileOpt: Option[String])(implicit propertySet: PropertySet): List[(String, ThemeProperty)] = {

    val prefix = s"$ThemesPropertyPrefix.$theme"

    (if (isOneSegment(theme)) propertySet.propertiesStartsWith(prefix, matchWildcards = false) else Nil)
      .distinct
      .filter(propertySet.getPropertyOpt(_, profileOpt).isDefined)
      .map { propertyName =>
        propertyName -> (
          propertyName.splitTo[List](".").drop(prefix.splitTo[List](".").size) match {
            case "css-uri" :: Nil                                                 => ThemeProperty.CssUri
            case "base" :: Nil                                                    => ThemeProperty.Base
            case DefaultVariant :: name :: Nil if isValidName(name)               => ThemeProperty.Value(None, name)
            case variant :: name :: Nil if Variants(variant) && isValidName(name) => ThemeProperty.Value(variant.some, name)
            case _                                                                => ThemeProperty.Unknown
          }
        )
      }
  }

  // The values which the properties give a theme, a blank one included, with their variant
  def themeValues(theme: String, profileOpt: Option[String])(implicit propertySet: PropertySet): List[(String, Option[String], String)] =
    themeProperties(theme, profileOpt).collect { case (propertyName, ThemeProperty.Value(variant, name)) =>
      (name, variant, nonBlankValue(propertyName, profileOpt).getOrElse(""))
    }

  sealed trait ThemeKind
  object ThemeKind {
    case class WithCssFile(cssUri: String) extends ThemeKind
    case class WithBase(base: String)      extends ThemeKind
    case class Ignored(reason: String)     extends ThemeKind
  }

  // The name of a theme with a CSS file is not checked: only a theme with a base needs a valid name. A theme with a CSS
  // file keeps it whatever its other properties, which `resolveTheme` reports as ignored.
  def themeKind(theme: String, profileOpt: Option[String])(implicit propertySet: PropertySet): ThemeKind =
    if (theme.trimAllToOpt.isEmpty)
      ThemeKind.Ignored("its name is blank")
    else if (! isOneSegment(theme))
      ThemeKind.Ignored("its name has a `.` or a `*`")
    else {
      val cssUriProperty = s"`${cssUriPropertyName(theme)}`"
      val baseProperty   = s"`${basePropertyName(theme)}`"

      (nonBlankValue(cssUriPropertyName(theme), profileOpt), nonBlankValue(basePropertyName(theme), profileOpt)) match {
        case (Some(cssUri), _)                             => ThemeKind.WithCssFile(cssUri)
        case (None, Some(base)) if isValidThemeName(theme) => ThemeKind.WithBase(base)
        case (None, Some(_))                               => ThemeKind.Ignored("its name isn't valid for a theme with a base (lowercase letters and digits, separated by hyphens)")
        case (None, None)                                  =>
          themeProperties(theme, profileOpt).collectFirst { case (propertyName, _: ThemeProperty.Value) => propertyName } match {
            case Some(value) => ThemeKind.Ignored(s"it has values, such as `$value`, but no $baseProperty property")
            case None        => ThemeKind.Ignored(s"it has no $cssUriProperty and no $baseProperty property")
          }
      }
    }

  sealed trait IgnoredProperty
  object IgnoredProperty {
    case object InvalidValue      extends IgnoredProperty
    case object NotAThemeProperty extends IgnoredProperty
    case object ThemeHasCssFile   extends IgnoredProperty
  }

  // `names` has the theme, then its bases, up to the theme with a CSS file. Without a CSS file, one of the last three says
  // why: the theme which ends the chain and why it is ignored, the base which was not followed as it would loop or go too
  // deep, or the last theme and its base which isn't a valid theme name.
  case class Theme(
    names             : List[String],
    cssUri            : Option[String],
    light             : List[(String, String)],
    dark              : List[(String, String)],
    print             : List[(String, String)],
    ignoredProperties : List[(String, IgnoredProperty)],
    ignoredTheme      : Option[(String, String)],
    unresolvedBase    : Option[String],
    refusedBase       : Option[(String, String)]
  ) {
    def isEmpty: Boolean = light.isEmpty && dark.isEmpty && print.isEmpty
  }

  // The theme, then its bases. Also the base which was not followed, because it would make a loop or go too deep.
  def themeChain(theme: String, baseOf: String => Option[String]): (List[String], Option[String]) = {

    @annotation.tailrec
    def chain(names: List[String]): (List[String], Option[String]) =
      baseOf(names.head).flatMap(_.trimAllToOpt).filter(isValidThemeName) match {
        case Some(base) if names.contains(base) || names.size >= MaxThemeDepth => (names.reverse, base.some)
        case Some(base)                                                        => chain(base :: names)
        case None                                                              => (names.reverse, None)
      }

    chain(List(theme))
  }

  def resolveTheme(
    theme      : String,
    profileOpt : Option[String]
  )(implicit
    propertySet: PropertySet
  ): Theme = {

    // `withBase` has the last base first
    case class Chain(
      withBase       : List[String],
      cssFileTheme   : Option[(String, String)] = None,
      ignoredTheme   : Option[(String, String)] = None,
      unresolvedBase : Option[String]           = None,
      refusedBase    : Option[(String, String)] = None
    )

    @annotation.tailrec
    def follow(name: String, before: List[String]): Chain =
      themeKind(name, profileOpt) match {
        case ThemeKind.WithCssFile(cssUri) => Chain(before, cssFileTheme = (name -> cssUri).some)
        case ThemeKind.Ignored(reason)     => Chain(before, ignoredTheme = (name -> reason).some)
        case ThemeKind.WithBase(base)      =>
          val withBase = name :: before
          if (! isValidThemeName(base))
            Chain(withBase, refusedBase = (name -> base).some)
          else if (withBase.contains(base) || withBase.size >= MaxThemeDepth)
            Chain(withBase, unresolvedBase = base.some)
          else
            follow(base, withBase)
      }

    val chain      = follow(theme, Nil)
    val properties = chain.withBase.flatMap(themeProperties(_, profileOpt))

    // The values of a theme replace those of its bases. A blank value removes the value of a base, so that the variable
    // keeps the value of the CSS file:
    //
    //   oxf.fr.style.themes.acme.default.accent-color       = "#222222"
    //   oxf.fr.style.themes.acme-sales.base                 = "acme"
    //   oxf.fr.style.themes.acme-sales.default.accent-color = ""
    def valuesAndInvalid(variant: Option[String]): (List[(String, String)], List[String]) = {

      // A value can be written on several lines
      val declared =
        properties.collect { case (propertyName, ThemeProperty.Value(`variant`, name)) =>
          (name, propertyName, nonBlankValue(propertyName, profileOpt).map(_.replaceAll("""\s+""", " ")))
        }

      val (valid, invalid) =
        declared.partition { case (_, _, valueOpt) => valueOpt.forall(isValidValue) }

      val values =
        valid.foldLeft(Map.empty[String, String]) {
          case (values, (name, _, Some(value))) => values + (name -> value)
          case (values, (name, _, None))        => values - name
        }

      (values.toList.sortBy(_._1), invalid.map(_._2))
    }

    val (light, invalidLight) = valuesAndInvalid(None)
    val (dark,  invalidDark)  = valuesAndInvalid(DarkVariant.some)
    val (print, invalidPrint) = valuesAndInvalid(PrintVariant.some)

    val ignoredOfCssFileTheme =
      chain.cssFileTheme.toList.flatMap { case (name, _) =>
        themeProperties(name, profileOpt).collect {
          case (propertyName, _: ThemeProperty.Value)                                                  => propertyName -> IgnoredProperty.ThemeHasCssFile
          case (propertyName, ThemeProperty.Base) if nonBlankValue(propertyName, profileOpt).isDefined => propertyName -> IgnoredProperty.ThemeHasCssFile
          case (propertyName, ThemeProperty.Unknown)                                                   => propertyName -> IgnoredProperty.NotAThemeProperty
        }
      }

    Theme(
      names             = chain.withBase.reverse ::: chain.cssFileTheme.map(_._1).toList,
      cssUri            = chain.cssFileTheme.map(_._2),
      light             = light,
      dark              = dark,
      print             = print,
      ignoredProperties =
        properties.collect { case (propertyName, ThemeProperty.Unknown) => propertyName -> IgnoredProperty.NotAThemeProperty } :::
        (invalidLight ::: invalidDark ::: invalidPrint).map(_ -> IgnoredProperty.InvalidValue) :::
        ignoredOfCssFileTheme,
      ignoredTheme      = chain.ignoredTheme,
      unresolvedBase    = chain.unresolvedBase,
      refusedBase       = chain.refusedBase
    )
  }

  // The fallback theme only needs its `css-uri` property: its other properties are not checked
  def fallbackCssUri(profileOpt: Option[String])(implicit propertySet: PropertySet): Option[String] =
    nonBlankValue(cssUriPropertyName(FallbackTheme), profileOpt)

  def themeCssUri(theme: String, profileOpt: Option[String])(implicit propertySet: PropertySet): Option[String] =
    resolveTheme(theme, profileOpt).cssUri.orElse(fallbackCssUri(profileOpt))

  // Why a theme uses the CSS file of the fallback theme, for the log
  def cssFileWarnings(themeName: String, theme: Theme): List[String] = {

    val fallback = s"using the CSS file of theme '$FallbackTheme' instead"

    theme.ignoredTheme.map {
      case (name, reason) if name == themeName =>
        s"Ignoring theme '$themeName', as $reason ($ThemeRule); $fallback"
      case (name, reason) =>
        s"Theme '$themeName' starts from theme '$name', which is ignored, as $reason ($ThemeRule); $fallback"
    }
    .orElse(theme.refusedBase.map { case (name, base) =>
      s"Theme '$themeName': ignoring base '$base' of theme '$name', as it isn't a valid theme name (lowercase letters and digits, separated by hyphens); $fallback"
    })
    .orElse(theme.unresolvedBase.map(_ =>
      s"Theme '$themeName' has no CSS file: its bases loop or are more than $MaxThemeDepth themes deep; $fallback"
    ))
    .toList
  }

  def ignoredPropertyWarnings(theme: Theme): List[String] =
    theme.ignoredProperties.map { case (propertyName, reason) =>
      val why =
        reason match {
          case IgnoredProperty.InvalidValue      =>
            "its value is not an allowed CSS value"
          case IgnoredProperty.NotAThemeProperty =>
            s"the properties of a theme are `css-uri`, `base`, and `$DefaultVariant`, `$DarkVariant` or `$PrintVariant` followed by the name of a variable (lowercase letters and digits, separated by hyphens)"
          case IgnoredProperty.ThemeHasCssFile   =>
            "a theme with a `css-uri` property has no base and no values: give the values to a theme which has this theme as its `base`"
        }
      s"Ignoring property `$propertyName`, as $why"
    }

  // Also the first statement of the built-in themes
  val LayerOrder = "@layer orbeon-theme, orbeon-properties, orbeon-theme-variants, orbeon-properties-variants;"

  def toCss(
    light         : List[(String, String)],
    dark          : List[(String, String)],
    print         : List[(String, String)],
    hasLightLayer : Boolean
  ): Option[String] = {

    def declarations(variables: List[(String, String)]): String =
      variables.map { case (name, value) => s"--orbeon-$name: $value;" }.mkString("{ ", " ", " }")

    // Selectors of the .dark-mode() mixin of form-runner-common.less
    def darkSelectors(colorSchemeClass: String): String =
      s".orbeon.$colorSchemeClass, .orbeon .$colorSchemeClass, .orbeon:has(.$colorSchemeClass)"

    // A theme without layers, as one copied from an earlier version, would win over any layered value
    def inLayer(layer: String, blocks: List[String]): List[String] =
      if (hasLightLayer)
        blocks.nonEmpty.list(s"@layer $layer { ${blocks.mkString(" ")} }")
      else
        blocks

    val lightBlocks =
      light.nonEmpty.list(s".orbeon ${declarations(light)}")

    val variantBlocks =
      dark.nonEmpty.list(s"@media screen { ${darkSelectors("fr-color-scheme-dark")} ${declarations(dark)} }") :::
      dark.nonEmpty.list(s"@media screen and (prefers-color-scheme: dark) { ${darkSelectors("fr-color-scheme-system")} ${declarations(dark)} }") :::
      print.nonEmpty.list(s"@media print { .orbeon ${declarations(print)} }")

    val blocks =
      inLayer("orbeon-properties", lightBlocks) ::: inLayer("orbeon-properties-variants", variantBlocks)

    blocks.nonEmpty.option((hasLightLayer.list(LayerOrder) ::: blocks).mkString(" "))
  }
}
