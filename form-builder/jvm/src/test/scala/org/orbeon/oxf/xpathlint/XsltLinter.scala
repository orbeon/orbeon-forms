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

import org.orbeon.dom.{Document, Element, Namespace, QName}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xml.XMLConstants.XSLT_NAMESPACE_URI
import org.xml.sax.InputSource

import java.io.{File, FileInputStream}
import java.net.URI
import javax.xml.transform.sax.SAXSource
import scala.collection.mutable
import scala.collection.mutable.ListBuffer


object XsltLinter {

  import Private.*

  final case class EmbeddedStylesheet(
    enclosingFile         : File,
    enclosingDisplayPath  : String,
    rootElem              : Element,
    allowExternalFunctions: Boolean,
    contextLabel          : String
  )

  final case class XsltLintResult(
    stylesheetsCompiled: Int,
    expressionsChecked : Int,
    issues             : List[LintIssue]
  )

  val XslVersionQName: QName = QName("version", Namespace("xsl", XSLT_NAMESPACE_URI))

  def isStylesheetElement(elem: Element): Boolean =
    (elem.getNamespaceURI == XSLT_NAMESPACE_URI && (elem.getName == "stylesheet" || elem.getName == "transform")) ||
    elem.attributeValueOpt(XslVersionQName).nonEmpty

  // Extract embedded `<xbl:template xxbl:transform="oxf:xslt|oxf:unsafe-xslt">` stylesheets from an `.xbl` document.
  def extractEmbeddedFromXbl(
    doc        : Document,
    file       : File,
    displayPath: String
  ): List[EmbeddedStylesheet] = {
    val root = doc.getRootElement
    if (root eq null)
      return Nil

    val result = ListBuffer.empty[EmbeddedStylesheet]
    val transformAttrQName = QName("transform", Namespace("xxbl", XFormsLinter.XxblUri))

    def walk(elem: Element): Unit = {
      if (elem.getNamespaceURI == XFormsLinter.XblUri && elem.getName == "template") {
        elem.attributeValueOpt(transformAttrQName).flatMap(_.trimAllToOpt).foreach { transformName =>
          val isUnsafe = transformName.endsWith(":unsafe-xslt") || transformName == "unsafe-xslt"
          val isSafe   = transformName.endsWith(":xslt")        || transformName == "xslt"
          if (isUnsafe || isSafe) {
            elem.elements.find(isStylesheetElement).foreach { styleElem =>
              val (line, _) = XmlLocationReader.elementLocation(styleElem)
              result += EmbeddedStylesheet(
                enclosingFile          = file,
                enclosingDisplayPath   = displayPath,
                rootElem               = styleElem,
                allowExternalFunctions = isUnsafe,
                contextLabel           = s"embedded XSLT ($transformName) at line $line"
              )
            }
          }
        }
      } else {
        for (child <- elem.elements)
          walk(child)
      }
    }

    walk(root)
    result.toList
  }

  // Compile all standalone `.xsl` files (respecting `<xsl:import>`/`<xsl:include>` graph so imported-only
  // fragments are compiled in their root stylesheets' scope) and all embedded stylesheets from `.xpl`/`.xbl`,
  // plus run the static XForms-in-XSLT pass across every `.xsl` and embedded stylesheet.
  def lintAll(
    standaloneXslFiles : List[(File, String, Document)],
    embeddedStylesheets: List[EmbeddedStylesheet],
    externalXslRefs    : List[(File, Boolean)], // External `.xsl` files referenced by `.xpl` (`href`, `allowExternalFunctions`)
    uriResolver        : RepoUriResolver,
    repoRoot           : File
  ): XsltLintResult = {
    val issues = ListBuffer.empty[LintIssue]
    var stylesheetsCompiled = 0
    var xformsExprsChecked  = 0

    val canonicalToDisplay: Map[File, String] =
      standaloneXslFiles.map { case (f, d, _) => f.getCanonicalFile -> d }.toMap

    // 1. Discover `<xsl:import>` / `<xsl:include>` targets across all standalone and embedded stylesheets
    val importedCanonicalFiles = mutable.Set.empty[File]
    val directImportsByFile    = mutable.Map.empty[File, Set[File]]

    def collectImports(rootElem: Element, baseUri: String): Set[File] = {
      val found = mutable.Set.empty[File]
      for (child <- rootElem.elements) {
        if (child.getNamespaceURI == XSLT_NAMESPACE_URI && (child.getName == "import" || child.getName == "include")) {
          child.attributeValueOpt("href").flatMap(_.trimAllToOpt).foreach { href =>
            uriResolver.resolveFile(href, baseUri).foreach { resolved =>
              found += resolved.getCanonicalFile
            }
          }
        }
      }
      found.toSet
    }

    for ((file, _, doc) <- standaloneXslFiles) {
      val root = doc.getRootElement
      if (root ne null) {
        val imports = collectImports(root, file.toURI.toString)
        directImportsByFile(file.getCanonicalFile) = imports
        importedCanonicalFiles ++= imports
      }
    }

    for (emb <- embeddedStylesheets) {
      val imports = collectImports(emb.rootElem, emb.enclosingFile.toURI.toString)
      importedCanonicalFiles ++= imports
    }

    // Track which canonical `.xsl` files are covered (directly or transitively) by a compiled stylesheet
    val coveredCanonicalFiles = mutable.Set.empty[File]

    def markTransitivelyCovered(start: File): Unit = {
      val stack = mutable.Stack(start.getCanonicalFile)
      while (stack.nonEmpty) {
        val cur = stack.pop()
        if (coveredCanonicalFiles.add(cur)) {
          directImportsByFile.getOrElse(cur, Set.empty).foreach(stack.push)
        }
      }
    }

    // Track safe-vs-unsafe flag if an `.xpl` references a standalone `.xsl` explicitly
    val allowExternalByFile: Map[File, Boolean] =
      externalXslRefs
        .groupBy(_._1.getCanonicalFile)
        .view
        .mapValues(_.exists(_._2)) // If any caller runs it with `oxf:unsafe-xslt`, allow external functions
        .toMap

    def recordStylesheetErrors(
      errors      : List[SaxonLintCompiler.StylesheetError],
      fallbackFile: String,
      contextLabel: String
    ): Unit =
      for (err <- errors) {
        val reportedFile = err.systemIdOpt.flatMap(uriToRelPath(_, repoRoot)).getOrElse(fallbackFile)
        issues += LintIssue(
          file       = reportedFile,
          line       = err.line,
          col        = err.col,
          category   = LintCategory.Xslt,
          context    = contextLabel,
          expression = None,
          message    = err.message
        )
      }

    // 2. Compile root standalone `.xsl` files (those not imported/included by another stylesheet)
    for ((file, displayPath, _) <- standaloneXslFiles) {
      val canon = file.getCanonicalFile
      if (! importedCanonicalFiles.contains(canon)) {
        stylesheetsCompiled += 1
        markTransitivelyCovered(canon)
        val allowExternal = allowExternalByFile.getOrElse(canon, true)
        val errors        = compileStandaloneFile(file, allowExternal, uriResolver)
        recordStylesheetErrors(errors, displayPath, "XSLT stylesheet")
      }
    }

    // 3. Compile all embedded stylesheets from `.xpl` and `.xbl`
    for (emb <- embeddedStylesheets) {
      stylesheetsCompiled += 1
      collectImports(emb.rootElem, emb.enclosingFile.toURI.toString).foreach(markTransitivelyCovered)
      val sysId  = emb.enclosingFile.toURI.toString
      val source = XmlLocationReader.subtreeAsSaxSource(emb.rootElem, sysId)
      val errors = SaxonLintCompiler.compileStylesheet(source, emb.allowExternalFunctions, uriResolver)
      recordStylesheetErrors(errors, emb.enclosingDisplayPath, emb.contextLabel)
    }

    // 4. Safety net: if any `.xsl` file was part of a cycle or only imported by something outside our roots,
    // compile it standalone so nothing is silently skipped.
    for ((file, displayPath, _) <- standaloneXslFiles) {
      val canon = file.getCanonicalFile
      if (! coveredCanonicalFiles.contains(canon)) {
        stylesheetsCompiled += 1
        markTransitivelyCovered(canon)
        val allowExternal = allowExternalByFile.getOrElse(canon, true)
        val errors        = compileStandaloneFile(file, allowExternal, uriResolver)
        recordStylesheetErrors(errors, displayPath, "XSLT stylesheet")
      }
    }

    // 5. Static XForms-in-XSLT pass across every standalone `.xsl` and every embedded stylesheet
    for ((_, displayPath, doc) <- standaloneXslFiles) {
      val root = doc.getRootElement
      if (root ne null)
        xformsExprsChecked += lintStaticXFormsInXslt(root, displayPath, issues)
    }

    for (emb <- embeddedStylesheets) {
      xformsExprsChecked += lintStaticXFormsInXslt(emb.rootElem, emb.enclosingDisplayPath, issues)
    }

    XsltLintResult(
      stylesheetsCompiled = stylesheetsCompiled,
      expressionsChecked  = xformsExprsChecked,
      issues              = issues.toList
    )
  }

  def lintStandaloneString(
    xml                   : String,
    displayPath           : String,
    allowExternalFunctions: Boolean,
    uriResolver           : RepoUriResolver,
    repoRoot              : File
  ): XsltLintResult = {
    XmlLocationReader.readString(xml, displayPath) match {
      case Left(parseIssue) =>
        XsltLintResult(0, 0, List(parseIssue))
      case Right(doc) =>
        val root   = doc.getRootElement
        val issues = ListBuffer.empty[LintIssue]
        val source = XmlLocationReader.subtreeAsSaxSource(root, s"file:///$displayPath")
        val errors = SaxonLintCompiler.compileStylesheet(source, allowExternalFunctions, uriResolver)
        for (err <- errors) {
          val reportedFile = err.systemIdOpt.flatMap(uriToRelPath(_, repoRoot)).getOrElse(displayPath)
          issues += LintIssue(
            file       = reportedFile,
            line       = err.line,
            col        = err.col,
            category   = LintCategory.Xslt,
            context    = "XSLT stylesheet",
            expression = None,
            message    = err.message
          )
        }
        val xformsChecked = lintStaticXFormsInXslt(root, displayPath, issues)
        XsltLintResult(1, xformsChecked, issues.toList)
    }
  }

  private object Private {

    def compileStandaloneFile(
      file                  : File,
      allowExternalFunctions: Boolean,
      uriResolver           : RepoUriResolver
    ): List[SaxonLintCompiler.StylesheetError] = {
      val reader = XmlLocationReader.newXmlReader()
      val fis    = new FileInputStream(file)
      try {
        val sysId  = file.toURI.toString
        val is     = new InputSource(fis)
        is.setSystemId(sysId)
        val source = new SAXSource(reader, is)
        source.setSystemId(sysId)
        SaxonLintCompiler.compileStylesheet(source, allowExternalFunctions, uriResolver)
      } finally {
        fis.close()
      }
    }

    // Walk an XSLT tree and lint static XForms XPath/AVT expressions on literal result elements.
    def lintStaticXFormsInXslt(
      rootElem   : Element,
      displayPath: String,
      issues     : ListBuffer[LintIssue]
    ): Int = {
      var checked = 0
      val fnLib   = SaxonLintCompiler.XFormsFunctionLibrary

      def walk(elem: Element): Unit = {
        val uri   = elem.getNamespaceURI
        val local = elem.getName

        // Do not descend into `<xf:instance>`, `<xs:schema>`, `<xbl:resources>`, `<xh:script>`, `<xh:style>`, `<xxf:script>`
        if (uri == org.orbeon.xforms.XFormsNames.XFORMS_NAMESPACE_URI && local == "instance")
          return
        if (uri == org.orbeon.oxf.xml.XMLConstants.XSD_URI && local == "schema")
          return
        if (uri == XFormsLinter.XblUri && local == "resources")
          return
        if (uri == org.orbeon.oxf.xml.XMLConstants.XHTML_NAMESPACE_URI && (local == "script" || local == "style"))
          return
        if (uri == org.orbeon.xforms.XFormsNames.XXFORMS_NAMESPACE_URI && local == "script")
          return

        if (uri != XSLT_NAMESPACE_URI) {
          checked += XFormsLinter.checkElement(
            elem                = elem,
            displayPath         = displayPath,
            category            = LintCategory.XFormsInXslt,
            fnLib               = fnLib,
            inXsltLiteralResult = true,
            issues              = issues
          )
        }

        for (child <- elem.elements)
          walk(child)
      }

      walk(rootElem)
      checked
    }

    def uriToRelPath(systemId: String, repoRoot: File): Option[String] =
      if (systemId.startsWith("file:")) {
        try {
          val file     = new File(URI.create(systemId)).getCanonicalFile
          val rootPath = repoRoot.getCanonicalFile.toPath
          val filePath = file.toPath
          if (filePath.startsWith(rootPath))
            Some(rootPath.relativize(filePath).toString.replace(File.separatorChar, '/'))
          else
            Some(file.getPath)
        } catch {
          case _: Exception => None
        }
      } else {
        None
      }
  }
}
