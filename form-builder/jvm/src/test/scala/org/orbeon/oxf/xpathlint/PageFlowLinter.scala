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

import org.orbeon.dom.{Document, Element}
import org.orbeon.oxf.util.StaticXPath
import org.orbeon.oxf.util.StringUtils.*

import scala.collection.mutable.ListBuffer


object PageFlowLinter {

  val ControllerNamespaceUri = "http://www.orbeon.com/oxf/controller"

  final case class PageFlowLintResult(
    expressionsChecked: Int,
    issues            : List[LintIssue]
  )

  def isPageFlowDocument(doc: Document): Boolean = {
    val root = doc.getRootElement
    (root ne null) && root.getNamespaceURI == ControllerNamespaceUri && root.getName == "controller"
  }

  def lintDocument(
    doc        : Document,
    displayPath: String
  ): PageFlowLintResult = {
    val root = doc.getRootElement
    if (root eq null)
      return PageFlowLintResult(0, Nil)

    val issues = ListBuffer.empty[LintIssue]
    var count  = 0
    val fnLib  = SaxonLintCompiler.PipelineFunctionLibrary

    def walk(elem: Element): Unit = {
      val uri   = elem.getNamespaceURI
      val local = elem.getName
      val (line, col) = XmlLocationReader.elementLocation(elem)
      val nsMapping   = XmlLocationReader.inScopeNamespaceMapping(elem)

      if (uri == ControllerNamespaceUri) {
        // `<setvalue ref="...">`
        if (local == "setvalue") {
          elem.attributeValueOpt("ref").flatMap(_.trimAllToOpt).foreach { refExpr =>
            count += 1
            SaxonLintCompiler
              .compileXPath(refExpr, nsMapping, fnLib, avt = false)
              .left.foreach { msg =>
                issues += LintIssue(
                  file       = displayPath,
                  line       = line,
                  col        = col,
                  category   = LintCategory.PageFlow,
                  context    = "<setvalue ref=\"...\">",
                  expression = Some(refExpr),
                  message    = msg
                )
              }
          }
        }

        // `<action when="...">` and `<result when="...">`
        if (local == "action" || local == "result") {
          elem.attributeValueOpt("when").flatMap(_.trimAllToOpt).foreach { whenExpr =>
            count += 1
            SaxonLintCompiler
              .compileXPath(StaticXPath.makeBooleanExpression(whenExpr), nsMapping, fnLib, avt = false)
              .left.foreach { msg =>
                issues += LintIssue(
                  file       = displayPath,
                  line       = line,
                  col        = col,
                  category   = LintCategory.PageFlow,
                  context    = s"<$local when=\"...\">",
                  expression = Some(whenExpr),
                  message    = msg
                )
              }
          }
        }
      }

      for (child <- elem.elements)
        walk(child)
    }

    walk(root)
    PageFlowLintResult(count, issues.toList)
  }
}
