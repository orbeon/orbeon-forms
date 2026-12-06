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
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.resources.ResourceManagerWrapper
import org.orbeon.oxf.util.CoreUtils.BooleanOps
import org.orbeon.oxf.util.StringUtils.*


// `oxf.fr.style.variable.<name>[.dark|.print].<app>.<form>` properties, `<name>` without its `--orbeon-` prefix
object StyleVariables {

  val PropertyPrefix = "oxf.fr.style.variable"
  val DarkVariant    = "dark"
  val PrintVariant   = "print"

  private val PropertyPrefixTokens = PropertyPrefix.splitTo[List](".")
  private val VariableNameRE       = "[a-z][a-z0-9]*(-[a-z0-9]+)*".r
  // `<` could close the style element. A tab is the only control character which CSS reads as a space on a line.
  private val ForbiddenRE          = """[<\x00-\x08\x0A-\x1F\x7F]""".r
  // In a string, a backslash only starts a hexadecimal escape, as in "\f05a", which can't escape a quote
  private val InvalidEscapeRE      = """\\(?![0-9a-fA-F])""".r

  def isValidName(name: String): Boolean =
    VariableNameRE.matches(name)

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

  case class ThemeVariables(all: Set[String], hasLightLayer: Boolean)

  private val CssCommentRE          = """(?s)/\*.*?\*/""".r
  private val VariableDeclarationRE = """--orbeon-([a-z][a-z0-9-]*)\s*:""".r
  private val LightLayerRE          = """@layer\s+orbeon-theme\s*\{""".r

  def themeVariables(css: String): ThemeVariables = {

    // Names without their `--orbeon-` prefix

    val withoutComments = CssCommentRE.replaceAllIn(css, "")

    ThemeVariables(
      all           = VariableDeclarationRE.findAllMatchIn(withoutComments).map(_.group(1)).toSet,
      hasLightLayer = LightLayerRE.findFirstIn(withoutComments).isDefined
    )
  }

  def themeVariablesForPath(path: String): Option[ThemeVariables] = {
    // `None` if the path isn't that of a resource, as for a theme served by another site
    val resourceManager = ResourceManagerWrapper.instance
    path.trimAllToOpt.filter(resourceManager.exists).map { p =>
      themeVariables(IOUtils.readStreamAsStringAndClose(resourceManager.getContentAsStream(p), CharsetNames.Utf8.some))
    }
  }

  def propertyName(name: String, variant: Option[String]): String =
    (PropertyPrefix :: name :: variant.toList).mkString(".")

  def declaredPropertyName(
    name       : String,
    app        : String,
    form       : String,
    profileOpt : Option[String],
    variant    : Option[String]
  )(implicit
    propertySet: PropertySet
  ): String =
    // As written in the properties, with its wildcards, for a variable that `fromProperties` returned
    propertySet.getPropertyOrThrow(s"${propertyName(name, variant)}.$app.$form", profileOpt).name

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

  def fromProperties(
    app        : String,
    form       : String,
    profileOpt : Option[String],
    variant    : Option[String]
  )(implicit
    propertySet: PropertySet
  ): List[(String, String)] = {

    // A blank value means no override, so that a more specific property can cancel a less specific one:
    //
    //   oxf.fr.style.variable.accent-color.*.*        = "#222222"
    //   oxf.fr.style.variable.accent-color.acme.sales = ""
    //
    // All forms get #222222, except acme/sales, which keeps the accent color of the theme

    val names =
      propertySet.propertiesStartsWith(PropertyPrefix, matchWildcards = false)
        .map(_.splitTo[List](".").drop(PropertyPrefixTokens.size))
        .collect {
          case name :: _ :: _ :: Nil      if variant.isEmpty     => name
          case name :: v :: _ :: _ :: Nil if variant.contains(v) => name
        }
        .filter(isValidName)
        .distinct
        .sorted

    for {
      name  <- names
      value <- propertySet.getNonBlankString(s"${propertyName(name, variant)}.$app.$form", profileOpt)
    } yield
      name -> value.replaceAll("""\s+""", " ") // Collapse whitespace, including line breaks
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
