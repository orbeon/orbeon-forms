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

import org.orbeon.dom.Document

import java.io.File
import java.nio.file.Files
import scala.annotation.tailrec
import scala.collection.mutable.ListBuffer
import scala.jdk.CollectionConverters.*


object XPathLinterRunner {

  import Private.*

  @tailrec
  def findRepoRoot(dir: File): Option[File] =
    if (dir == null)
      None
    else if (new File(dir, "build.sbt").isFile)
      Some(dir)
    else
      findRepoRoot(dir.getParentFile)

  def lintRepository(repoRoot: File): LintSummary = {
    val canonicalRoot = repoRoot.getCanonicalFile
    val uriResolver   = RepoUriResolver.forRepoRoot(canonicalRoot)

    val issues             = ListBuffer.empty[LintIssue]
    val standaloneXslFiles = ListBuffer.empty[(File, String, Document)]
    val embeddedStyles     = ListBuffer.empty[XsltLinter.EmbeddedStylesheet]
    val externalXslRefs    = ListBuffer.empty[(File, Boolean)]
    var filesScanned       = 0
    var expressionsChecked = 0

    def relPath(file: File): String =
      canonicalRoot.toPath.relativize(file.getCanonicalFile.toPath).toString.replace(File.separatorChar, '/')

    // 1. Scan all main resource roots
    val mainFiles: List[File] =
      uriResolver.resourceRoots.flatMap(walkXmlLikeFiles).sortBy(_.getPath)

    for (file <- mainFiles) {
      val display = relPath(file)
      val name    = file.getName
      filesScanned += 1

      XmlLocationReader.readFile(file) match {
        case Left(parseIssue) =>
          issues += parseIssue.copy(file = display)

        case Right(doc) =>
          if (name.endsWith(".xsl")) {
            standaloneXslFiles += ((file, display, doc))
          } else if (name.endsWith(".xpl")) {
            val res = XplLinter.lintDocument(doc, file, display, uriResolver)
            expressionsChecked += res.expressionsChecked
            issues             ++= res.issues
            embeddedStyles     ++= res.embeddedStylesheets
            externalXslRefs    ++= res.externalXslRefs
          } else if (name.endsWith(".xbl")) {
            val xfRes = XFormsLinter.lintDocument(doc, display, LintCategory.XForms)
            expressionsChecked += xfRes.expressionsChecked
            issues             ++= xfRes.issues
            embeddedStyles     ++= XsltLinter.extractEmbeddedFromXbl(doc, file, display)
          } else if (name.endsWith(".xhtml")) {
            val xfRes = XFormsLinter.lintDocument(doc, display, LintCategory.XForms)
            expressionsChecked += xfRes.expressionsChecked
            issues             ++= xfRes.issues
          } else if (name.endsWith(".xml")) {
            if (PageFlowLinter.isPageFlowDocument(doc)) {
              val pfcRes = PageFlowLinter.lintDocument(doc, display)
              expressionsChecked += pfcRes.expressionsChecked
              issues             ++= pfcRes.issues
            } else if (PropertiesLinter.isPropertiesDocument(doc)) {
              val propRes = PropertiesLinter.lintDocument(doc, display)
              expressionsChecked += propRes.expressionsChecked
              issues             ++= propRes.issues
            } else if (XFormsLinter.isXFormsDocument(doc)) {
              val xfRes = XFormsLinter.lintDocument(doc, display, LintCategory.XForms)
              expressionsChecked += xfRes.expressionsChecked
              issues             ++= xfRes.issues
            }
          }
      }
    }

    // 2. Scan demo forms under `data/orbeon/fr`
    val demoFormsDir = new File(canonicalRoot, "data/orbeon/fr")
    if (demoFormsDir.isDirectory) {
      val demoFiles = walkDemoFormFiles(demoFormsDir).sortBy(_.getPath)
      for (file <- demoFiles) {
        val display = relPath(file)
        filesScanned += 1

        XmlLocationReader.readFile(file) match {
          case Left(parseIssue) =>
            issues += parseIssue.copy(file = display)
          case Right(doc) =>
            val xfRes = XFormsLinter.lintDocument(doc, display, LintCategory.DemoForm)
            expressionsChecked += xfRes.expressionsChecked
            issues             ++= xfRes.issues
        }
      }
    }

    // 3. Compile all XSLT stylesheets (standalone + embedded) and lint static XForms-in-XSLT
    val xsltRes = XsltLinter.lintAll(
      standaloneXslFiles  = standaloneXslFiles.toList,
      embeddedStylesheets = embeddedStyles.toList,
      externalXslRefs     = externalXslRefs.toList,
      uriResolver         = uriResolver,
      repoRoot            = canonicalRoot
    )
    expressionsChecked += xsltRes.expressionsChecked
    issues             ++= xsltRes.issues

    LintSummary(
      filesScanned        = filesScanned,
      expressionsChecked  = expressionsChecked,
      stylesheetsCompiled = xsltRes.stylesheetsCompiled,
      issues              = issues.toList
    ).sortedDeduplicated
  }

  private object Private {

    val XmlLikeExtensions: Set[String] = Set(".xsl", ".xpl", ".xbl", ".xhtml", ".xml")

    def walkXmlLikeFiles(dir: File): List[File] =
      if (! dir.isDirectory)
        Nil
      else {
        val stream = Files.walk(dir.toPath)
        try {
          stream.iterator().asScala
            .map(_.toFile)
            .filter(f => f.isFile && XmlLikeExtensions.exists(f.getName.endsWith))
            .toList
        } finally {
          stream.close()
        }
      }

    def walkDemoFormFiles(demoFormsDir: File): List[File] = {
      val stream = Files.walk(demoFormsDir.toPath)
      try {
        stream.iterator().asScala
          .map(_.toFile)
          .filter { f =>
            if (! f.isFile)
              false
            else {
              val path = f.getPath.replace(File.separatorChar, '/')
              path.endsWith("/form/form.xhtml") ||
              (path.contains("/orbeon/builder/data/") && path.endsWith("/data.xml"))
            }
          }
          .toList
      } finally {
        stream.close()
      }
    }
  }
}
