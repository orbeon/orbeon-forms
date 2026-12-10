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
import org.orbeon.oxf.processor.pipeline.PipelineProcessor.PIPELINE_NAMESPACE_URI
import org.orbeon.oxf.util.StaticXPath
import org.orbeon.oxf.util.StringUtils.*

import java.io.File
import scala.collection.mutable.ListBuffer


object XplLinter {

  import Private.*

  final case class XplLintResult(
    expressionsChecked : Int,
    issues             : List[LintIssue],
    embeddedStylesheets: List[XsltLinter.EmbeddedStylesheet],
    externalXslRefs    : List[(File, Boolean)]
  )

  def lintDocument(
    doc        : Document,
    file       : File,
    displayPath: String,
    uriResolver: RepoUriResolver
  ): XplLintResult = {
    val root = doc.getRootElement
    if (root eq null)
      return XplLintResult(0, Nil, Nil, Nil)

    val issues      = ListBuffer.empty[LintIssue]
    val embedded    = ListBuffer.empty[XsltLinter.EmbeddedStylesheet]
    val externalRef = ListBuffer.empty[(File, Boolean)]
    var checked     = 0
    val fnLib       = SaxonLintCompiler.PipelineFunctionLibrary
    val baseUri     = file.toURI.toString

    def walk(elem: Element): Unit = {
      val uri   = elem.getNamespaceURI
      val local = elem.getName
      val (line, col) = XmlLocationReader.elementLocation(elem)
      val nsMapping   = XmlLocationReader.inScopeNamespaceMapping(elem)

      // 1. `<p:when test="...">`
      if (uri == PIPELINE_NAMESPACE_URI && local == "when") {
        elem.attributeValueOpt("test").flatMap(_.trimAllToOpt).foreach { testExpr =>
          checked += 1
          SaxonLintCompiler
            .compileXPath(StaticXPath.makeBooleanExpression(testExpr), nsMapping, fnLib, avt = false)
            .left.foreach { msg =>
              issues += LintIssue(
                file       = displayPath,
                line       = line,
                col        = col,
                category   = LintCategory.Xpl,
                context    = "<p:when test=\"...\">",
                expression = Some(testExpr),
                message    = msg
              )
            }
        }
      }

      // 2. `<p:for-each select="...">`
      if (uri == PIPELINE_NAMESPACE_URI && local == "for-each") {
        elem.attributeValueOpt("select").flatMap(_.trimAllToOpt).foreach { selectExpr =>
          checked += 1
          SaxonLintCompiler
            .compileXPath(selectExpr, nsMapping, fnLib, avt = false)
            .left.foreach { msg =>
              issues += LintIssue(
                file       = displayPath,
                line       = line,
                col        = col,
                category   = LintCategory.Xpl,
                context    = "<p:for-each select=\"...\">",
                expression = Some(selectExpr),
                message    = msg
              )
            }
        }
      }

      // 3. `<p:input ... transform="oxf:xslt|oxf:unsafe-xslt">` (inline XSLT transform on an input)
      if (uri == PIPELINE_NAMESPACE_URI && local == "input") {
        elem.attributeValueOpt("transform").flatMap(_.trimAllToOpt).foreach { transformName =>
          xsltAllowExternal(transformName).foreach { allowExternal =>
            elem.elements.find(XsltLinter.isStylesheetElement).foreach { styleElem =>
              val (sLine, _) = XmlLocationReader.elementLocation(styleElem)
              embedded += XsltLinter.EmbeddedStylesheet(
                enclosingFile          = file,
                enclosingDisplayPath   = displayPath,
                rootElem               = styleElem,
                allowExternalFunctions = allowExternal,
                contextLabel           = s"embedded XSLT (input transform=$transformName) at line $sLine"
              )
            }
          }
        }
      }

      // 4. `<p:processor name="oxf:xslt|oxf:unsafe-xslt|oxf:xpath">`
      if (uri == PIPELINE_NAMESPACE_URI && local == "processor") {
        val procName = elem.attributeValueOpt("name").flatMap(_.trimAllToOpt).getOrElse("")

        xsltAllowExternal(procName) match {
          case Some(allowExternal) =>
            for (inputElem <- elem.elements if inputElem.getNamespaceURI == PIPELINE_NAMESPACE_URI && inputElem.getName == "input") {
              if (inputElem.attributeValueOpt("name").contains("config")) {
                inputElem.attributeValueOpt("href").flatMap(_.trimAllToOpt) match {
                  case Some(href) if ! href.startsWith("#") && ! href.startsWith("aggregate(") =>
                    uriResolver.resolveFile(href, baseUri).foreach { resolved =>
                      externalRef += (resolved -> allowExternal)
                    }
                  case None =>
                    inputElem.elements.find(XsltLinter.isStylesheetElement).foreach { styleElem =>
                      val (sLine, _) = XmlLocationReader.elementLocation(styleElem)
                      embedded += XsltLinter.EmbeddedStylesheet(
                        enclosingFile          = file,
                        enclosingDisplayPath   = displayPath,
                        rootElem               = styleElem,
                        allowExternalFunctions = allowExternal,
                        contextLabel           = s"embedded XSLT ($procName) at line $sLine"
                      )
                    }
                  case _ =>
                    ()
                }
              }
            }

          case None if procName == "oxf:xpath" || procName.endsWith(":xpath") =>
            for {
              inputElem  <- elem.elements if inputElem.getNamespaceURI == PIPELINE_NAMESPACE_URI && inputElem.getName == "input"
              if inputElem.attributeValueOpt("name").contains("config")
              configElem <- inputElem.elements
              xpathElem  <- if (configElem.getName == "xpath") Some(configElem) else configElem.elements.find(_.getName == "xpath")
              xpathExpr  <- xpathElem.getText.trimAllToOpt
            } {
              val (xLine, xCol) = XmlLocationReader.elementLocation(xpathElem)
              val xNs           = XmlLocationReader.inScopeNamespaceMapping(xpathElem)
              checked += 1
              SaxonLintCompiler
                .compileXPath(xpathExpr, xNs, fnLib, avt = false)
                .left.foreach { msg =>
                  issues += LintIssue(
                    file       = displayPath,
                    line       = xLine,
                    col        = xCol,
                    category   = LintCategory.Xpl,
                    context    = "<p:processor name=\"oxf:xpath\">",
                    expression = Some(xpathExpr),
                    message    = msg
                  )
                }
            }

          case _ =>
            ()
        }
      }

      // 5. `<xi:include xpointer="xpath(...)">`
      if (uri == XFormsLinter.XIncludeUri && local == "include") {
        checked += XFormsLinter.checkElement(
          elem                = elem,
          displayPath         = displayPath,
          category            = LintCategory.XInclude,
          fnLib               = fnLib,
          inXsltLiteralResult = false,
          issues              = issues
        )
      }

      // Do not descend into inline XSLT stylesheets (they are linted by XsltLinter)
      val isEmbeddedXslt =
        (uri == PIPELINE_NAMESPACE_URI && local == "input" &&
          (elem.attributeValueOpt("transform").flatMap(xsltAllowExternal).isDefined ||
           (elem.getParent != null &&
            elem.getParent.getNamespaceURI == PIPELINE_NAMESPACE_URI &&
            elem.getParent.getName == "processor" &&
            elem.getParent.attributeValueOpt("name").flatMap(xsltAllowExternal).isDefined &&
            elem.attributeValueOpt("name").contains("config"))))

      if (! isEmbeddedXslt) {
        for (child <- elem.elements)
          walk(child)
      }
    }

    walk(root)
    XplLintResult(
      expressionsChecked  = checked,
      issues              = issues.toList,
      embeddedStylesheets = embedded.toList,
      externalXslRefs     = externalRef.toList
    )
  }

  private object Private {

    def xsltAllowExternal(processorName: String): Option[Boolean] = {
      val trimmed = processorName.trim
      if (
        trimmed == "oxf:unsafe-xslt" ||
        trimmed == "oxf:unsafe-builtin-saxon" ||
        trimmed.endsWith(":unsafe-xslt")
      )
        Some(true)
      else if (
        trimmed == "oxf:xslt" ||
        trimmed == "oxf:builtin-saxon" ||
        trimmed.endsWith(":xslt")
      )
        Some(false)
      else
        None
    }
  }
}
