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
import org.orbeon.oxf.fr.process.ProcessEditorParams.{ActionDefsByName, ValueMode, resolveUnnamedParamName}
import org.orbeon.oxf.fr.process.ProcessParser.{ActionNode, ConditionNode, ExprNode, GroupNode}
import org.orbeon.oxf.fr.process.{ProcessEditorUI, ProcessInterpreter, ProcessParser}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xml.XMLUtils
import org.orbeon.xml.NamespaceMapping

import scala.collection.mutable.ListBuffer
import scala.util.{Failure, Success, Try}


object PropertiesLinter {

  import Private.*

  final case class PropertiesLintResult(
    expressionsChecked: Int,
    issues            : List[LintIssue]
  )

  def isPropertiesDocument(doc: Document): Boolean = {
    val root = doc.getRootElement
    (root ne null) && root.getName == "properties"
  }

  def lintDocument(
    doc        : Document,
    displayPath: String
  ): PropertiesLintResult = {
    val root = doc.getRootElement
    if (root eq null)
      return PropertiesLintResult(0, Nil)

    val issues = ListBuffer.empty[LintIssue]
    var count  = 0
    val fnLib  = SaxonLintCompiler.XFormsFunctionLibrary

    for (propElem <- root.elements if propElem.getName == "property") {
      val nameOpt   = propElem.attributeValueOpt("name").flatMap(_.trimAllToOpt)
      val asTypeOpt = propElem.attributeValueOpt("as").flatMap(_.trimAllToOpt)
      val valueOpt  =
        propElem.attributeValueOpt("value")
          .orElse(Some(propElem.getText))
          .flatMap(_.trimAllToOpt)

      for {
        propName <- nameOpt
        rawValue <- valueOpt
      } {
        val (line, col) = XmlLocationReader.elementLocation(propElem)
        val elemNs      = XmlLocationReader.inScopeNamespaceMapping(propElem)
        val mergedNs    = NamespaceMapping(ProcessInterpreter.StandardNamespaceMapping.mapping ++ elemNs.mapping)

        if (isProcessProperty(propName)) {
          val processXPathNs = NamespaceMapping(ProcessEditorUI.ProcessNamespaceMapping ++ elemNs.mapping)
          Try(ProcessParser.parse(rawValue)) match {
            case Failure(err) =>
              count += 1
              issues += LintIssue(
                file       = displayPath,
                line       = line,
                col        = col,
                category   = LintCategory.Properties,
                context    = s"property:$propName",
                expression = Some(rawValue),
                message    = s"Invalid process syntax: ${Option(err.getMessage).getOrElse(err.toString)}"
              )
            case Success(rootGroup) =>
              def walkProcess(node: ExprNode): Unit = node match {
                case GroupNode(first, rest) =>
                  walkProcess(first)
                  rest.foreach { case (_, child) => walkProcess(child) }

                case ConditionNode(xpath, thenBranch, elseBranch) =>
                  xpath.trimAllToOpt.foreach { expr =>
                    count += 1
                    SaxonLintCompiler
                      .compileXPath(expr, processXPathNs, fnLib, avt = false)
                      .left.foreach { msg =>
                        issues += LintIssue(
                          file       = displayPath,
                          line       = line,
                          col        = col,
                          category   = LintCategory.Properties,
                          context    = s"property:$propName (if condition)",
                          expression = Some(expr),
                          message    = msg
                        )
                      }
                  }
                  walkProcess(thenBranch)
                  elseBranch.foreach(walkProcess)

                case ActionNode(actionName, paramsMap) =>
                  val actionDefOpt = ActionDefsByName.get(actionName)
                  for ((pNameOpt, pVal) <- paramsMap) {
                    val pName = pNameOpt.getOrElse(resolveUnnamedParamName(actionName, pVal))
                    val paramDefOpt = actionDefOpt.flatMap(_.paramsByName.get(pName))
                    val valueMode =
                      paramDefOpt
                        .map(_.valueMode)
                        .getOrElse(if (actionDefOpt.exists(_.allowsCustomParams)) ValueMode.Avt else ValueMode.Literal)

                    valueMode match {
                      case ValueMode.XPath if pVal.nonAllBlank =>
                        count += 1
                        SaxonLintCompiler
                          .compileXPath(pVal, processXPathNs, fnLib, avt = false)
                          .left.foreach { msg =>
                            issues += LintIssue(
                              file       = displayPath,
                              line       = line,
                              col        = col,
                              category   = LintCategory.Properties,
                              context    = s"property:$propName ($actionName/$pName)",
                              expression = Some(pVal),
                              message    = msg
                            )
                          }
                      case ValueMode.Avt if XMLUtils.maybeAVT(pVal) =>
                        count += 1
                        SaxonLintCompiler
                          .compileXPath(pVal, mergedNs, fnLib, avt = true)
                          .left.foreach { msg =>
                            issues += LintIssue(
                              file       = displayPath,
                              line       = line,
                              col        = col,
                              category   = LintCategory.Properties,
                              context    = s"property:$propName ($actionName/$pName AVT)",
                              expression = Some(pVal),
                              message    = msg
                            )
                          }
                      case _ =>
                        ()
                    }
                  }
              }

              walkProcess(rootGroup)
          }
        } else if (asTypeOpt.forall(_ == "xs:string") && isXPathProperty(propName)) {
          count += 1
          SaxonLintCompiler
            .compileXPath(rawValue, mergedNs, fnLib, avt = false)
            .left.foreach { msg =>
              issues += LintIssue(
                file       = displayPath,
                line       = line,
                col        = col,
                category   = LintCategory.Properties,
                context    = s"property:$propName",
                expression = Some(rawValue),
                message    = msg
              )
            }
        } else if (isAvtProperty(propName) && XMLUtils.maybeAVT(rawValue)) {
          count += 1
          SaxonLintCompiler
            .compileXPath(rawValue, mergedNs, fnLib, avt = true)
            .left.foreach { msg =>
              issues += LintIssue(
                file       = displayPath,
                line       = line,
                col        = col,
                category   = LintCategory.Properties,
                context    = s"property:$propName (AVT)",
                expression = Some(rawValue),
                message    = msg
              )
            }
        }
      }
    }

    PropertiesLintResult(count, issues.toList)
  }

  private object Private {

    def isProcessProperty(name: String): Boolean =
      (name.startsWith("oxf.fr.detail.process.") && ! name.startsWith("oxf.fr.detail.process.allowed-processes.")) ||
      name.startsWith("oxf.fr.summary.process.")

    def isXPathProperty(name: String): Boolean =
      (name.startsWith("oxf.fr.detail.button.") && (name.contains(".visible.") || name.contains(".enabled."))) ||
      name.startsWith("oxf.fr.detail.captcha.visible.") ||
      (name.startsWith("oxf.fr.detail.") && name.contains(".filename.")) ||
      (name.startsWith("oxf.fr.email.") && name.contains(".filename.")) ||
      name.startsWith("oxf.fr.persistence.attachments.filename.") ||
      name.contains(".uri-xpath.")

    def isAvtProperty(name: String): Boolean =
      name.startsWith("oxf.fr.authentication.user-menu.uri.")
  }
}
