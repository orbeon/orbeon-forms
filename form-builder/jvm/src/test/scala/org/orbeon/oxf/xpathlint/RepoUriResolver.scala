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

import org.xml.sax.InputSource

import java.io.{File, FileInputStream}
import java.net.URI
import javax.xml.transform.sax.SAXSource
import javax.xml.transform.{Source, TransformerException, URIResolver}


class RepoUriResolver(val resourceRoots: List[File]) extends URIResolver {

  def resolveFile(href: String, base: String): Option[File] = {
    if (href == null || href.isEmpty)
      return None

    if (href.startsWith("oxf:/")) {
      resolveResourcePath(href.stripPrefix("oxf:/"))
    } else if (href.startsWith("/")) {
      resolveResourcePath(href.stripPrefix("/"))
    } else if (href.startsWith("file:")) {
      Some(new File(URI.create(href))).filter(_.isFile)
    } else if (base != null && base.nonEmpty) {
      val resolvedUri =
        try Some(URI.create(base).resolve(href))
        catch { case _: IllegalArgumentException => None }

      resolvedUri.flatMap { uri =>
        if (uri.getScheme == "file")
          Some(new File(uri)).filter(_.isFile)
        else if (uri.getScheme == "oxf")
          resolveResourcePath(uri.getPath.stripPrefix("/"))
        else
          None
      }
    } else {
      resolveResourcePath(href)
    }
  }

  override def resolve(href: String, base: String): Source = {
    resolveFile(href, base) match {
      case Some(file) =>
        val reader = XmlLocationReader.newXmlReader()
        val is     = new InputSource(new FileInputStream(file))
        val sysId  = file.toURI.toString
        is.setSystemId(sysId)
        val source = new SAXSource(reader, is)
        source.setSystemId(sysId)
        source
      case None =>
        throw new TransformerException(s"Cannot resolve stylesheet URI `$href` (base: `$base`)")
    }
  }

  private def resolveResourcePath(relPath: String): Option[File] = {
    val cleanPath = relPath.stripPrefix("/")
    resourceRoots.iterator
      .map(root => new File(root, cleanPath))
      .find(_.isFile)
  }
}

object RepoUriResolver {

  val MainResourceRelPaths: List[String] = List(
    "form-builder/jvm/src/main/resources",
    "form-runner/jvm/src/main/resources",
    "xforms/jvm/src/main/resources",
    "src/main/resources"
  )

  def forRepoRoot(repoRoot: File): RepoUriResolver =
    new RepoUriResolver(
      MainResourceRelPaths
        .map(new File(repoRoot, _))
        .filter(_.isDirectory)
    )
}
