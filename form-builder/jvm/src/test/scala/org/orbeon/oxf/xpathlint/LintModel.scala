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
package org.orbeon.oxf.xpathlint

import enumeratum.*
import org.orbeon.oxf.util.StringUtils.*

import scala.collection.immutable


sealed trait LintCategory extends EnumEntry

object LintCategory extends Enum[LintCategory] {
  val values: immutable.IndexedSeq[LintCategory] = findValues

  case object XmlWellFormedness extends LintCategory
  case object XForms            extends LintCategory
  case object XFormsInXslt      extends LintCategory
  case object Xslt              extends LintCategory
  case object Xpl               extends LintCategory
  case object PageFlow          extends LintCategory
  case object Properties        extends LintCategory
  case object XInclude          extends LintCategory
  case object DemoForm          extends LintCategory
}

final case class LintIssue(
  file      : String,
  line      : Int,
  col       : Int,
  category  : LintCategory,
  context   : String,
  expression: Option[String],
  message   : String
) {

  def formatted: String = {
    val loc =
      if (line > 0 && col > 0) s"$file:$line:$col"
      else if (line > 0)       s"$file:$line"
      else                     file

    val exprPart =
      expression.flatMap(_.trimAllToOpt).map { e =>
        val oneLine = e.replaceAll("""\s+""", " ")
        val clipped = if (oneLine.length > 160) oneLine.take(157) + "..." else oneLine
        s" [expr: `$clipped`]"
      }.getOrElse("")

    s"$loc [${category.entryName}] $context: $message$exprPart"
  }
}

final case class LintSummary(
  filesScanned       : Int,
  expressionsChecked : Int,
  stylesheetsCompiled: Int,
  issues             : List[LintIssue]
) {

  def sortedDeduplicated: LintSummary = {
    val unique =
      issues
        .distinctBy(i => (i.file, i.line, i.col, i.category, i.context, i.message))
        .sortBy(i => (i.file, i.line, i.col, i.category.entryName, i.context, i.message))
    copy(issues = unique)
  }

  def formatReport(elapsedMs: Long): String = {
    val header =
      s"XPath lint checked $filesScanned file(s), $expressionsChecked XPath/AVT expression(s), " +
      s"and $stylesheetsCompiled XSLT stylesheet(s) in ${elapsedMs}ms: ${issues.size} issue(s)."
    if (issues.isEmpty)
      header
    else
      (header :: issues.map(i => s"  ${i.formatted}")).mkString("\n")
  }
}
