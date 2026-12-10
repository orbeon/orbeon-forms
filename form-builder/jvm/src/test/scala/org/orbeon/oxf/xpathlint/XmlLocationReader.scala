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

import org.orbeon.datatypes.LocationData
import org.orbeon.dom.{Document, Element, Namespace}
import org.orbeon.oxf.xml.dom.{LocationSAXContentHandler, LocationSAXWriter}
import org.orbeon.xml.NamespaceMapping
import org.xml.sax.{InputSource, SAXParseException, XMLReader}

import java.io.{File, FileInputStream, StringReader}
import javax.xml.parsers.SAXParserFactory
import javax.xml.transform.sax.SAXSource
import scala.util.control.NonFatal


object XmlLocationReader {

  private val SaxLexicalHandler     = "http://xml.org/sax/properties/lexical-handler"
  private val SaxNamespaces         = "http://xml.org/sax/features/namespaces"
  private val SaxNamespacePrefixes  = "http://xml.org/sax/features/namespace-prefixes"
  private val LoadExternalDtd       = "http://apache.org/xml/features/nonvalidating/load-external-dtd"
  private val ExternalGeneralEnts   = "http://xml.org/sax/features/external-general-entities"
  private val ExternalParameterEnts = "http://xml.org/sax/features/external-parameter-entities"

  def newXmlReader(): XMLReader = {
    val factory = SAXParserFactory.newInstance()
    factory.setNamespaceAware(true)
    factory.setValidating(false)
    try factory.setFeature(LoadExternalDtd,       false) catch { case _: Exception => () }
    try factory.setFeature(ExternalGeneralEnts,   false) catch { case _: Exception => () }
    try factory.setFeature(ExternalParameterEnts, false) catch { case _: Exception => () }
    val reader = factory.newSAXParser().getXMLReader
    reader.setFeature(SaxNamespaces,        true)
    reader.setFeature(SaxNamespacePrefixes, false)
    reader
  }

  def readFile(file: File): Either[LintIssue, Document] =
    readInputSource(
      inputSource = () => {
        val fis = new FileInputStream(file)
        val is  = new InputSource(fis)
        is.setSystemId(file.toURI.toString)
        (is, () => fis.close())
      },
      displayPath = file.getPath
    )

  def readString(xml: String, displayPath: String, systemIdOpt: Option[String] = None): Either[LintIssue, Document] =
    readInputSource(
      inputSource = () => {
        val reader = new StringReader(xml)
        val is     = new InputSource(reader)
        systemIdOpt.foreach(is.setSystemId)
        (is, () => reader.close())
      },
      displayPath = displayPath
    )

  def elementLocation(elem: Element): (Int, Int) =
    elem.getData match {
      case loc: LocationData => (loc.line, loc.col)
      case _                 => (-1, -1)
    }

  // Collect all in-scope prefix -> URI bindings on `elem` (excluding the default `""` namespace,
  // matching XForms/XPath `NamespaceMapping` semantics where unprefixed names are resolved via
  // default element/function namespace rules rather than a `""` entry).
  def inScopeNamespaceMapping(elem: Element): NamespaceMapping = {
    val chain = ancestorChain(elem)
    val map   = scala.collection.mutable.LinkedHashMap[String, String](
      "xml" -> org.orbeon.oxf.xml.XMLConstants.XML_URI
    )
    for (e <- chain) {
      val elemNs = e.getNamespace
      if ((elemNs ne null) && elemNs.prefix.nonEmpty && elemNs.uri.nonEmpty)
        map.update(elemNs.prefix, elemNs.uri)
      for (ns <- e.declaredNamespacesIterator) {
        if (ns.prefix.nonEmpty) {
          if (ns.uri.nonEmpty) map.update(ns.prefix, ns.uri)
          else                 map.remove(ns.prefix)
        }
      }
    }
    NamespaceMapping(map.toMap)
  }

  // Collect in-scope namespace declarations from strict ancestors of `elem` (including default `""`),
  // so an embedded XSLT subtree in `.xpl` or `.xbl` inherits outer `xmlns` declarations when streamed to Saxon.
  def ancestorNamespaces(elem: Element): List[(String, String)] = {
    val ancestors = ancestorChain(elem).dropRight(1)
    val map       = scala.collection.mutable.LinkedHashMap.empty[String, String]
    for (e <- ancestors) {
      val elemNs = e.getNamespace
      if ((elemNs ne null) && elemNs != Namespace.EmptyNamespace && elemNs != Namespace.XMLNamespace) {
        if (elemNs.uri.nonEmpty) map.update(elemNs.prefix, elemNs.uri)
        else                     map.remove(elemNs.prefix)
      }
      for (ns <- e.declaredNamespacesIterator) {
        if (ns != Namespace.XMLNamespace) {
          if (ns.uri.nonEmpty) map.update(ns.prefix, ns.uri)
          else                 map.remove(ns.prefix)
        }
      }
    }
    map.toList
  }

  // Stream `rootElem` as a standalone XML document to Saxon while injecting ancestor namespace bindings
  // and preserving original element `LocationData` (`file`, `line`, `col`).
  def subtreeAsSaxSource(rootElem: Element, systemId: String): SAXSource = {
    val inherited = ancestorNamespaces(rootElem)
    val reader = new LocationSAXWriter {
      override def parse(input: InputSource): Unit = {
        createDocumentLocator(null).foreach(contentHandler.setDocumentLocator)
        contentHandler.startDocument()
        for ((prefix, uri) <- inherited)
          contentHandler.startPrefixMapping(prefix, uri)
        write(rootElem)
        for ((prefix, _) <- inherited.reverse)
          contentHandler.endPrefixMapping(prefix)
        contentHandler.endDocument()
      }
    }
    val inputSource = new InputSource()
    inputSource.setSystemId(systemId)
    val source = new SAXSource(reader, inputSource)
    source.setSystemId(systemId)
    source
  }

  private def ancestorChain(elem: Element): List[Element] = {
    var cur: Element = elem
    var acc          = List.empty[Element]
    while (cur ne null) {
      acc ::= cur
      cur = cur.getParent
    }
    acc
  }

  private def readInputSource(
    inputSource: () => (InputSource, () => Unit),
    displayPath: String
  ): Either[LintIssue, Document] = {
    val (is, close) = inputSource()
    try {
      val reader = newXmlReader()
      val ch     = new LocationSAXContentHandler
      try reader.setProperty(SaxLexicalHandler, ch) catch { case _: Exception => () }
      reader.setContentHandler(ch)
      reader.setErrorHandler(ch)
      reader.parse(is)
      Right(ch.getDocument)
    } catch {
      case spe: SAXParseException =>
        Left(LintIssue(
          file       = displayPath,
          line       = spe.getLineNumber,
          col        = spe.getColumnNumber,
          category   = LintCategory.XmlWellFormedness,
          context    = "XML parser",
          expression = None,
          message    = Option(spe.getMessage).getOrElse(spe.toString)
        ))
      case NonFatal(t) =>
        Left(LintIssue(
          file       = displayPath,
          line       = -1,
          col        = -1,
          category   = LintCategory.XmlWellFormedness,
          context    = "XML parser",
          expression = None,
          message    = Option(t.getMessage).getOrElse(t.toString)
        ))
    } finally {
      close()
    }
  }
}
