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

import org.orbeon.dom.{Attribute, Document, Element, Namespace, QName}
import org.orbeon.oxf.fr.XMLNames.{FR, XF, XH, XXF}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xml.XMLConstants.{XHTML_NAMESPACE_URI, XML_URI, XSD_URI, XSLT_NAMESPACE_URI}
import org.orbeon.oxf.xml.XMLUtils
import org.orbeon.saxon.functions.FunctionLibrary
import org.orbeon.xforms.XFormsNames.*
import org.orbeon.xml.NamespaceMapping

import scala.collection.mutable.ListBuffer


object XFormsLinter {

  import Private.*

  final case class XFormsLintResult(
    expressionsChecked: Int,
    issues            : List[LintIssue]
  )

  val XblUri      = "http://www.w3.org/ns/xbl"
  val XxblUri     = "http://orbeon.org/oxf/xml/xbl"
  val FbUri       = "http://orbeon.org/oxf/xml/form-builder"
  val FrUri       = FR
  val EvUri       = "http://www.w3.org/2001/xml-events"
  val XIncludeUri = "http://www.w3.org/2001/XInclude"

  def isXFormsDocument(doc: Document): Boolean = {
    val root = doc.getRootElement
    if (root eq null)
      return false

    val rootUri = root.getNamespaceURI
    if (
      rootUri == XFORMS_NAMESPACE_URI  ||
      rootUri == XXFORMS_NAMESPACE_URI ||
      rootUri == XblUri                ||
      rootUri == XxblUri               ||
      rootUri == FrUri                 ||
      rootUri == FbUri                 ||
      rootUri == XHTML_NAMESPACE_URI
    )
      return true

    // Fallback: check if any descendant element is in an XForms/XBL/FR/FB namespace
    def hasXFormsDescendant(elem: Element): Boolean = {
      val uri = elem.getNamespaceURI
      if (
        uri == XFORMS_NAMESPACE_URI  ||
        uri == XXFORMS_NAMESPACE_URI ||
        uri == XblUri
      )
        true
      else
        elem.elements.exists(hasXFormsDescendant)
    }

    hasXFormsDescendant(root)
  }

  def lintDocument(
    doc        : Document,
    displayPath: String,
    category   : LintCategory = LintCategory.XForms
  ): XFormsLintResult = {
    val root = doc.getRootElement
    if (root eq null)
      return XFormsLintResult(0, Nil)

    val fnLib  = documentFunctionLibrary(root)
    val issues = ListBuffer.empty[LintIssue]
    var count  = 0

    def walk(elem: Element, inFbMetadata: Boolean): Unit = {
      val uri   = elem.getNamespaceURI
      val local = elem.getName

      // Skip non-XForms subtrees
      if (uri == XFORMS_NAMESPACE_URI && local == "instance") {
        // Still lint attributes on <xf:instance> itself (e.g. xxf:exclude-result-prefixes, resource AVTs if any),
        // but never descend into XML instance data children.
        count += checkElement(elem, displayPath, category, fnLib, inXsltLiteralResult = false, issues)
        return
      }
      if (uri == XSD_URI && local == "schema")
        return
      if (uri == XblUri && local == "resources")
        return
      if (uri == XXFORMS_NAMESPACE_URI && local == "script") {
        count += checkElement(elem, displayPath, category, fnLib, inXsltLiteralResult = false, issues)
        return
      }
      if (uri == XHTML_NAMESPACE_URI && (local == "script" || local == "style"))
        return
      if (uri == XblUri && local == "template" && elem.attributeValueOpt(XXBL_TRANSFORM_QNAME).nonEmpty)
        return // Embedded XSLT template is linted by XsltLinter (including static XForms-in-XSLT pass)

      // Inside <fb:metadata>, only descend into <fb:control-details>, <fb:templates>, or <xi:include>
      if (uri == FbUri && local == "metadata") {
        for (child <- elem.elements) {
          val cUri   = child.getNamespaceURI
          val cLocal = child.getName
          if (
            (cUri == FbUri && (cLocal == "control-details" || cLocal == "templates")) ||
            (cUri == XIncludeUri && cLocal == "include")
          )
            walk(child, inFbMetadata = true)
        }
        return
      }

      count += checkElement(elem, displayPath, category, fnLib, inXsltLiteralResult = false, issues)

      for (child <- elem.elements)
        walk(child, inFbMetadata)
    }

    walk(root, inFbMetadata = false)
    XFormsLintResult(count, issues.toList)
  }

  // Shared entry point also used by `XsltLinter`'s static XForms-in-XSLT pass.
  // Returns the number of expressions checked on this element.
  def checkElement(
    elem               : Element,
    displayPath        : String,
    category           : LintCategory,
    fnLib              : FunctionLibrary,
    inXsltLiteralResult: Boolean,
    issues             : ListBuffer[LintIssue]
  ): Int = {
    val uri   = elem.getNamespaceURI
    val local = elem.getName
    val (line, col) = XmlLocationReader.elementLocation(elem)
    val nsMapping   = XmlLocationReader.inScopeNamespaceMapping(elem)
    var checked     = 0

    // 1. `<xi:include xpointer="xpath(...)">`
    if (uri == XIncludeUri && local == "include") {
      elem.attributeValueOpt("xpointer").flatMap(_.trimAllToOpt).foreach { xpointer =>
        extractXPointerXPath(xpointer).foreach { xpathExpr =>
          checked += 1
          SaxonLintCompiler
            .compileXPath(xpathExpr, nsMapping, SaxonLintCompiler.PipelineFunctionLibrary, avt = false)
            .left.foreach { msg =>
              issues += LintIssue(
                file       = displayPath,
                line       = line,
                col        = col,
                category   = LintCategory.XInclude,
                context    = s"<${elem.getQualifiedName} xpointer=\"...\">",
                expression = Some(xpathExpr),
                message    = msg
              )
            }
        }
      }
      return checked
    }

    // 2. `<xf:action type="xpath">...</xf:action>` text body
    if (
      uri == XFORMS_NAMESPACE_URI &&
      local == "action" &&
      elem.attributeValueOpt("type").contains("xpath")
    ) {
      val hasChildElements = elem.elements.nonEmpty
      if (! hasChildElements) {
        elem.getText.trimAllToOpt.foreach { bodyExpr =>
          checked += 1
          SaxonLintCompiler
            .compileXPath(bodyExpr, nsMapping, fnLib, avt = false)
            .left.foreach { msg =>
              issues += LintIssue(
                file       = displayPath,
                line       = line,
                col        = col,
                category   = category,
                context    = s"<${elem.getQualifiedName} type=\"xpath\">",
                expression = Some(bodyExpr),
                message    = msg
              )
            }
        }
      }
    }

    // 3. Attributes on this element
    for (att <- elem.attributes) {
      val attUri   = att.getNamespaceURI
      val attLocal = att.getName
      val rawVal   = att.getValue

      // Skip XSLT attributes on literal result elements (e.g. `xsl:version`, `xsl:use-attribute-sets`)
      if (attUri != XSLT_NAMESPACE_URI && rawVal.nonAllBlank) {
        classifyAttribute(elem, att) match {
          case AttrKind.XPath =>
            val exprOpt =
              if (inXsltLiteralResult) staticFromXsltAttr(rawVal)
              else                     Some(rawVal)

            exprOpt.flatMap(_.trimAllToOpt).foreach { expr =>
              checked += 1
              SaxonLintCompiler
                .compileXPath(expr, nsMapping, fnLib, avt = false)
                .left.foreach { msg =>
                  issues += LintIssue(
                    file       = displayPath,
                    line       = line,
                    col        = col,
                    category   = category,
                    context    = s"<${elem.getQualifiedName} ${att.getQualifiedName}=\"...\">",
                    expression = Some(expr),
                    message    = msg
                  )
                }
            }

          case AttrKind.Avt =>
            val avtOpt =
              if (inXsltLiteralResult) staticFromXsltAttr(rawVal).filter(XMLUtils.maybeAVT)
              else                     Option.when(XMLUtils.maybeAVT(rawVal))(rawVal)

            avtOpt.foreach { avtStr =>
              checked += 1
              SaxonLintCompiler
                .compileXPath(avtStr, nsMapping, fnLib, avt = true)
                .left.foreach { msg =>
                  issues += LintIssue(
                    file       = displayPath,
                    line       = line,
                    col        = col,
                    category   = category,
                    context    = s"<${elem.getQualifiedName} ${att.getQualifiedName}=\"...\"> (AVT)",
                    expression = Some(avtStr),
                    message    = msg
                  )
                }
            }

          case AttrKind.Literal =>
            ()
        }
      }
    }

    checked
  }

  private object Private {

    sealed trait AttrKind
    object AttrKind {
      case object XPath   extends AttrKind
      case object Avt     extends AttrKind
      case object Literal extends AttrKind
    }

    val XXBL_TRANSFORM_QNAME   = QName("transform",        Namespace("xxbl", XxblUri))
    val FunctionLibraryQName   = QName("function-library", Namespace("xxf",  XXFORMS_NAMESPACE_URI))

    val XFormsNamespaces: Set[String] = Set(
      XFORMS_NAMESPACE_URI,
      XXFORMS_NAMESPACE_URI,
      EXFORMS_NAMESPACE_URI
    )

    val XFormsOrComponentNamespaces: Set[String] =
      XFormsNamespaces + XblUri + XxblUri + FrUri + FbUri

    // Elements where `@value` is an XPath expression
    val ElementsWithXPathValue: Set[(String, String)] = Set(
      (XFORMS_NAMESPACE_URI,  "output"),
      (XFORMS_NAMESPACE_URI,  "setvalue"),
      (XFORMS_NAMESPACE_URI,  "var"),
      (XFORMS_NAMESPACE_URI,  "variable"),
      (XXFORMS_NAMESPACE_URI, "var"),
      (XXFORMS_NAMESPACE_URI, "variable"),
      (EXFORMS_NAMESPACE_URI, "variable"),
      (XFORMS_NAMESPACE_URI,  "property"),
      (XFORMS_NAMESPACE_URI,  "label"),
      (XFORMS_NAMESPACE_URI,  "hint"),
      (XFORMS_NAMESPACE_URI,  "help"),
      (XFORMS_NAMESPACE_URI,  "alert"),
      (XFORMS_NAMESPACE_URI,  "value"),
      (XFORMS_NAMESPACE_URI,  "name"),
      (XFORMS_NAMESPACE_URI,  "itemset"),
      (XFORMS_NAMESPACE_URI,  "copy"),
      (XFORMS_NAMESPACE_URI,  "message"),
      (XFORMS_NAMESPACE_URI,  "filename"),
      (XFORMS_NAMESPACE_URI,  "mediatype"),
      (XFORMS_NAMESPACE_URI,  "resource"),
      (XFORMS_NAMESPACE_URI,  "method"),
      (XFORMS_NAMESPACE_URI,  "calculate"),
      (XFORMS_NAMESPACE_URI,  "relevant"),
      (XFORMS_NAMESPACE_URI,  "readonly"),
      (XFORMS_NAMESPACE_URI,  "required"),
      (XFORMS_NAMESPACE_URI,  "constraint"),
      (XXFORMS_NAMESPACE_URI, "default"),
      (XXFORMS_NAMESPACE_URI, "param"),
      (XXFORMS_NAMESPACE_URI, "attribute"),
      (XXFORMS_NAMESPACE_URI, "text"),
      (XXFORMS_NAMESPACE_URI, "size"),
      (XXFORMS_NAMESPACE_URI, "hash-algorithm"),
      (XXFORMS_NAMESPACE_URI, "hash-value"),
      (XXFORMS_NAMESPACE_URI, "sequence"),
      (FrUri,                 "label"),
      (FrUri,                 "message"),
      (FrUri,                 "control-setvalue"),
      (FrUri,                 "control-setitems"),
      (FrUri,                 "control-setsize"),
      (FrUri,                 "control-setmediatype"),
      (FrUri,                 "control-setfilename")
    )

    // Elements where `@select` is an XPath expression
    val ElementsWithXPathSelect: Set[(String, String)] = Set(
      (XFORMS_NAMESPACE_URI,  "var"),
      (XFORMS_NAMESPACE_URI,  "variable"),
      (XXFORMS_NAMESPACE_URI, "var"),
      (XXFORMS_NAMESPACE_URI, "variable"),
      (EXFORMS_NAMESPACE_URI, "variable"),
      (XXFORMS_NAMESPACE_URI, "sequence")
    )

    // Standard XPath MIPs on `<xf:bind>` (in no-namespace)
    val BindXPathMips: Set[String] = Set(
      "calculate",
      "relevant",
      "readonly",
      "required",
      "constraint"
    )

    // Non-MIP / metadata attributes on `<xf:bind>` that are NOT custom XPath MIPs
    val NonCustomMipNamespacesOnBind: Set[String] = Set(
      "",
      XML_URI,
      XFORMS_NAMESPACE_URI,
      XXFORMS_NAMESPACE_URI,
      XblUri,
      XxblUri,
      FbUri,
      EvUri,
      XSLT_NAMESPACE_URI
    )

    // XPath attributes on actions / handlers (`xf:*`, `xxf:*`, `xbl:handler`)
    val ActionXPathAttributes: Set[String] = Set(
      "if",
      "while",
      "iterate",
      "origin",
      "at",
      "targetref"
    )

    // XForms action element local names (in `xf:` or `xxf:` namespace)
    val XFormsActionElements: Set[(String, String)] = Set(
      (XFORMS_NAMESPACE_URI,  "action"),
      (XFORMS_NAMESPACE_URI,  "setvalue"),
      (XFORMS_NAMESPACE_URI,  "insert"),
      (XFORMS_NAMESPACE_URI,  "delete"),
      (XFORMS_NAMESPACE_URI,  "dispatch"),
      (XFORMS_NAMESPACE_URI,  "send"),
      (XFORMS_NAMESPACE_URI,  "toggle"),
      (XFORMS_NAMESPACE_URI,  "setfocus"),
      (XFORMS_NAMESPACE_URI,  "setindex"),
      (XFORMS_NAMESPACE_URI,  "rebuild"),
      (XFORMS_NAMESPACE_URI,  "recalculate"),
      (XFORMS_NAMESPACE_URI,  "revalidate"),
      (XFORMS_NAMESPACE_URI,  "refresh"),
      (XFORMS_NAMESPACE_URI,  "reset"),
      (XFORMS_NAMESPACE_URI,  "load"),
      (XFORMS_NAMESPACE_URI,  "message"),
      (XFORMS_NAMESPACE_URI,  "show"),
      (XFORMS_NAMESPACE_URI,  "hide"),
      (XFORMS_NAMESPACE_URI,  "script"),
      (XXFORMS_NAMESPACE_URI, "show"),
      (XXFORMS_NAMESPACE_URI, "hide"),
      (XXFORMS_NAMESPACE_URI, "setvisited"),
      (XXFORMS_NAMESPACE_URI, "invalidate-instance"),
      (XXFORMS_NAMESPACE_URI, "invalidate-instances"),
      (XXFORMS_NAMESPACE_URI, "join-submissions"),
      (XXFORMS_NAMESPACE_URI, "script"),
      (XblUri,                "handler")
    )

    // Attributes that are never AVTs (regexes, CSS selectors, static identifiers/event wiring, etc.)
    val NeverAvtLocalNames: Set[String] = Set(
      "id",
      "bind",
      "for",
      "model",
      "pattern",
      "event",
      "observer",
      "phase",
      "propagate",
      "defaultAction",
      "type",
      "version",
      "functions",
      "function-library",
      "exclude-result-prefixes",
      "expose-xpath-types",
      "xpath-analysis",
      "external-events",
      "readonly-appearance",
      "xbl-support",
      "schema",
      "validation",
      "whitespace",
      "nonrelevant",
      "order",
      "custom-mips"
    )

    // Submission AVT attributes (from `Submission.scala`)
    val SubmissionAvtLocalNames: Set[String] = Set(
      "resource",
      "action",
      "method",
      "validate",
      "relevant",
      "nonrelevant",
      "serialization",
      "mode",
      "version",
      "indent",
      "mediatype",
      "encoding",
      "omit-xml-declaration",
      "standalone",
      "replace",
      "separator"
    )

    val SubmissionAvtXxfLocalNames: Set[String] = Set(
      "calculate",
      "uploads",
      "relevant-attribute",
      "keep-mip",
      "annotate",
      "response-must-await",
      "username",
      "password",
      "preemptive-authentication",
      "domain",
      "readonly",
      "defaults",
      "shared",
      "cache",
      "target",
      "show-progress",
      "xinclude",
      "response-url-type"
    )

    // XBL component / Form Runner elements where `ref`/`nodeset`/`context` are XPath
    // (excludes structural `<xbl:xbl>`, `<xbl:binding>`, `<xbl:template>`, `<xbl:implementation>`, `<xbl:handlers>`)
    val NonBindingXblElements: Set[String] = Set(
      "xbl",
      "binding",
      "template",
      "implementation",
      "handlers",
      "resources",
      "content"
    )

    def classifyAttribute(elem: Element, att: Attribute): AttrKind = {
      val elemUri   = elem.getNamespaceURI
      val elemLocal = elem.getName
      val attUri    = att.getNamespaceURI
      val attLocal  = att.getName

      // 1. Standard XForms binding/context attributes (`ref`, `nodeset`, `context`)
      if (attUri == "" && (attLocal == "ref" || attLocal == "nodeset" || attLocal == "context")) {
        if (
          XFormsNamespaces.contains(elemUri) ||
          (elemUri == XblUri && ! NonBindingXblElements.contains(elemLocal)) ||
          elemUri == FrUri ||
          elemUri == FbUri
        )
          return AttrKind.XPath
      }

      // 2. `@value` and `@select`
      if (attUri == "" && attLocal == "value" && ElementsWithXPathValue.contains((elemUri, elemLocal)))
        return AttrKind.XPath
      if (attUri == "" && attLocal == "select" && ElementsWithXPathSelect.contains((elemUri, elemLocal)))
        return AttrKind.XPath

      // 3. `<xf:bind>` MIPs
      if (elemUri == XFORMS_NAMESPACE_URI && elemLocal == "bind") {
        if (attUri == "" && BindXPathMips.contains(attLocal))
          return AttrKind.XPath
        if (attUri == XXFORMS_NAMESPACE_URI && attLocal == "default")
          return AttrKind.XPath
        if (! NonCustomMipNamespacesOnBind.contains(attUri))
          return AttrKind.XPath
        return AttrKind.Literal
      }

      // 4. `<xf:submission>` (special: `relevant` is AVT, `targetref` is XPath)
      if (elemUri == XFORMS_NAMESPACE_URI && elemLocal == "submission") {
        if (attUri == "" && (attLocal == "targetref" || attLocal == "target"))
          return AttrKind.XPath
        if (attUri == "" && SubmissionAvtLocalNames.contains(attLocal))
          return AttrKind.Avt
        if (attUri == XXFORMS_NAMESPACE_URI && SubmissionAvtXxfLocalNames.contains(attLocal))
          return AttrKind.Avt
        return AttrKind.Literal
      }

      // 5. Actions & event handlers
      if (XFormsActionElements.contains((elemUri, elemLocal))) {
        if (attUri == "" && ActionXPathAttributes.contains(attLocal))
          return AttrKind.XPath
        if (attUri == XXFORMS_NAMESPACE_URI && (attLocal == "iterate" || attLocal == "if" || attLocal == "while"))
          return AttrKind.XPath
        if (elemUri == XFORMS_NAMESPACE_URI && elemLocal == "setindex" && attUri == "" && attLocal == "index")
          return AttrKind.XPath
        if (attUri == "" && ! NeverAvtLocalNames.contains(attLocal))
          return AttrKind.Avt
        if (attUri == XXFORMS_NAMESPACE_URI && ! NeverAvtLocalNames.contains(attLocal))
          return AttrKind.Avt
        return AttrKind.Literal
      }

      // 6. `<xf:switch caseref="...">` and `<xf:case selected="...">`
      if (elemUri == XFORMS_NAMESPACE_URI && elemLocal == "switch" && attUri == "" && attLocal == "caseref")
        return AttrKind.XPath

      // 7. `xxf:format` / `xxf:unformat` / `xxf:default` / `xxf:iterate` on any XForms/component element
      if (attUri == XXFORMS_NAMESPACE_URI && (attLocal == "format" || attLocal == "unformat" || attLocal == "iterate"))
        return AttrKind.XPath

      // 8. XHTML elements: any attribute (except `on*` JS handlers and `pattern`) can be an AVT
      if (elemUri == XHTML_NAMESPACE_URI) {
        if (attUri == "" && (attLocal.startsWith("on") || attLocal == "pattern"))
          return AttrKind.Literal
        return AttrKind.Avt
      }

      // 9. XBL structural elements (`<xbl:binding element="...">`, `<xbl:xbl>`, `<xbl:template>`, `<xbl:content>`)
      if (elemUri == XblUri && NonBindingXblElements.contains(elemLocal))
        return AttrKind.Literal

      // 10. Other XForms / FR / FB control attributes: treat as AVT if not excluded
      if (XFormsOrComponentNamespaces.contains(elemUri)) {
        if (attUri == XXFORMS_NAMESPACE_URI && attLocal == "pattern")
          return AttrKind.Literal
        if (attUri == XxblUri || attUri == XblUri || attUri == EvUri)
          return AttrKind.Literal
        if (NeverAvtLocalNames.contains(attLocal))
          return AttrKind.Literal
        // `fr:databound-select1/@itemset-ref`, `xf:itemset`, etc. use XPath in `ref`/`value` (already matched above)
        // Other attributes on controls/components (like `class`, `style`, `appearance`, `resource`, `href`, `min`, `max`, etc.)
        // may be AVTs when they contain `{...}`.
        return AttrKind.Avt
      }

      AttrKind.Literal
    }

    // In an XSLT literal result element attribute:
    // - `{{` and `}}` are escaped literal braces (survive into the output XForms document as `{` and `}`)
    // - A single unescaped `{` or `}` is an XSLT AVT interpolation (dynamic at XSLT run time), so we skip it here.
    def staticFromXsltAttr(raw: String): Option[String] = {
      val sb  = new StringBuilder(raw.length)
      var i   = 0
      val len = raw.length
      while (i < len) {
        val c = raw.charAt(i)
        if (c == '{') {
          if (i + 1 < len && raw.charAt(i + 1) == '{') {
            sb.append('{')
            i += 2
          } else {
            return None // Dynamic XSLT AVT
          }
        } else if (c == '}') {
          if (i + 1 < len && raw.charAt(i + 1) == '}') {
            sb.append('}')
            i += 2
          } else {
            return None // Dynamic XSLT AVT
          }
        } else {
          sb.append(c)
          i += 1
        }
      }
      Some(sb.toString)
    }

    // Parse `xpath(...)` from `xi:include/@xpointer`.
    def extractXPointerXPath(xpointer: String): Option[String] = {
      val trimmed = xpointer.trim
      if (trimmed.startsWith("xpath(") && trimmed.endsWith(")"))
        Some(trimmed.substring("xpath(".length, trimmed.length - 1)).filter(_.nonAllBlank)
      else
        None
    }

    // If any `<xf:model xxf:function-library="...">` exists in the document, augment the base function library.
    def documentFunctionLibrary(root: Element): FunctionLibrary = {
      def findExtraLibs(elem: Element): List[String] = {
        val selfLib =
          if (elem.getNamespaceURI == XFORMS_NAMESPACE_URI && elem.getName == "model")
            elem.attributeValueOpt(FunctionLibraryQName).flatMap(_.trimAllToOpt).toList
          else
            Nil
        if (elem.getNamespaceURI == XFORMS_NAMESPACE_URI && elem.getName == "instance")
          selfLib
        else
          selfLib ::: elem.elements.flatMap(findExtraLibs).toList
      }

      findExtraLibs(root).distinct.foldLeft(SaxonLintCompiler.XFormsFunctionLibrary) { (acc, className) =>
        SaxonLintCompiler.withExtraFunctionLibrary(acc, Some(className))
      }
    }
  }
}
