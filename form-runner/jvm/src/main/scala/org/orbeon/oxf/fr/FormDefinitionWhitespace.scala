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

import org.orbeon.oxf.fr.XMLNames.{XF, XH, XS, XXF}
import org.orbeon.oxf.util.StaticXPath.DocumentNodeInfoType
import org.orbeon.oxf.util.XPath
import org.orbeon.oxf.xml.{ForwardingXMLReceiver, TransformerUtils, XMLConstants, XMLReceiver}
import org.orbeon.saxon.om.{Axis, DocumentInfo, NodeInfo}
import org.orbeon.saxon.tinytree.TinyBuilder
import org.orbeon.saxon.`type`.Type
import org.xml.sax.Attributes

import java.io.StringWriter
import javax.xml.transform.stream.StreamResult
import scala.collection.mutable


/**
 * Canonical inter-element whitespace stripping and human-readable XML formatting for form definitions (#1715).
 *
 * Whitespace stripping uses a two-region rule:
 * - Inside whitespace-preserving elements (`PreserveWhitespaceElements`, `xf:action[@type='xpath']`, or
 *   `xml:space="preserve"`): preserve all text verbatim.
 * - Inside `<xf:instance>` (user data, resources, metadata, repeat templates, custom instances): strip
 *   whitespace-only text nodes only inside elements that have child elements (and no non-whitespace text),
 *   so leaf element text (including intentional whitespace-only values) is always preserved verbatim.
 * - Outside `<xf:instance>` (structural XForms/XHTML/Form Runner/XBL markup, outside preserve elements):
 *   strip whitespace-only text nodes in non-mixed-content elements even when empty (e.g. empty `<fr:c>`).
 */
object FormDefinitionWhitespace {

  import Private.*

  val EXF: String = "http://www.exforms.org/exf/1-0"

  // Elements whose subtrees preserve whitespace verbatim (matching `oxf.xforms.whitespace.base.preserve` plus
  // inline/text mixed-content elements where a space between child elements is semantically significant).
  val PreserveWhitespaceElements: Set[(String, String)] = Set(
    (XF,  "var"),
    (XXF, "var"),
    (XF,  "variable"),
    (XXF, "variable"),
    (EXF, "variable"),
    (XF,  "setvalue"),
    (XF,  "value"),
    (XXF, "sequence"),
    (XXF, "script"),
    (XS,  "schema"),
    (XH,  "pre"),
    (XH,  "textarea"),
    (XH,  "script"),
    (XH,  "style"),
    (XH,  "template"),
    (XH,  "p"),
    (XH,  "span"),
    (XH,  "li"),
    (XH,  "a"),
    (XH,  "b"),
    (XH,  "strong"),
    (XH,  "i"),
    (XH,  "em"),
    (XH,  "u"),
    (XH,  "small"),
    (XH,  "sub"),
    (XH,  "sup"),
    (XH,  "code"),
    (XH,  "kbd"),
    (XH,  "samp"),
    (XH,  "q"),
    (XH,  "cite"),
    (XH,  "abbr"),
    (XH,  "label"),
    (XH,  "legend"),
    (XH,  "caption"),
    (XH,  "dt"),
    (XH,  "dd"),
    (XH,  "title"),
    (XH,  "h1"),
    (XH,  "h2"),
    (XH,  "h3"),
    (XH,  "h4"),
    (XH,  "h5"),
    (XH,  "h6"),
    (XF,  "label"),
    (XF,  "hint"),
    (XF,  "help"),
    (XF,  "alert"),
    (XF,  "message")
  )

  def isPreserveWhitespaceElement(uri: String, localName: String, attributes: Attributes): Boolean =
    PreserveWhitespaceElements.contains((uri, localName)) ||
    (uri == XF && localName == "action" && attributes.getValue("type") == "xpath") ||
    attributes.getValue(XMLConstants.XML_URI, "space") == "preserve"

  def isInstanceElement(uri: String, localName: String): Boolean =
    uri == XF && localName == "instance"

  def stripWhitespace(doc: DocumentNodeInfoType, stripComments: Boolean): DocumentNodeInfoType =
    stripWhitespaceNode(doc, stripComments)

  def stripWhitespaceNode(node: NodeInfo, stripComments: Boolean): DocumentInfo = {
    val configuration = Option(node.getConfiguration).getOrElse(XPath.GlobalConfiguration)
    val treeBuilder   = new TinyBuilder
    val identity      = TransformerUtils.getIdentityTransformerHandler(configuration)
    identity.setResult(treeBuilder)

    val receiver = new FormDefinitionWhitespaceXMLReceiver(
      xmlReceiver   = identity,
      stripComments = stripComments
    )
    TransformerUtils.sourceToSAX(node, receiver)
    treeBuilder.getCurrentRoot.asInstanceOf[DocumentInfo]
  }

  def formatXml(node: NodeInfo, omitXmlDeclaration: Boolean): String =
    if (node == null) {
      ""
    } else {
      val stripped                 = stripWhitespaceNode(node, stripComments = false)
      val mixedContentElemIndices  = collectMixedContentElementIndices(stripped)
      val configuration            = Option(stripped.getConfiguration).getOrElse(XPath.GlobalConfiguration)
      val identity                 = TransformerUtils.getIdentityTransformerHandler(configuration)
      TransformerUtils.applyOutputProperties(
        identity.getTransformer,
        "xml",
        "1.0",
        null,
        null,
        TransformerUtils.DEFAULT_OUTPUT_ENCODING,
        omitXmlDeclaration,
        null,
        false,
        0
      )
      val writer = new StringWriter
      identity.setResult(new StreamResult(writer))

      TransformerUtils.sourceToSAX(
        stripped,
        new IndentingXMLReceiver(
          xmlReceiver             = identity,
          mixedContentElemIndices = mixedContentElemIndices,
          indentSpaces            = 4
        )
      )

      val raw = writer.toString
      if (! omitXmlDeclaration && raw.startsWith("<?xml ")) {
        val declEnd = raw.indexOf("?>")
        if (declEnd >= 0 && declEnd + 2 < raw.length && raw.charAt(declEnd + 2) != '\n')
          raw.substring(0, declEnd + 2) + "\n" + raw.substring(declEnd + 2)
        else
          raw
      } else {
        raw
      }
    }

  private object Private {

    final class ElementFrame(
      val uri                 : String,
      val localName           : String,
      val preserveWhitespace  : Boolean,
      val inInstance          : Boolean,
      var hasChildElement     : Boolean = false,
      var hasNonWhitespaceText: Boolean = false,
      val pendingWhitespace   : java.lang.StringBuilder = new java.lang.StringBuilder
    )

    def isAllWhitespace(ch: Array[Char], start: Int, length: Int): Boolean = {
      var i = start
      val end = start + length
      while (i < end) {
        if (! ch(i).isWhitespace)
          return false
        i += 1
      }
      true
    }

    final class FormDefinitionWhitespaceXMLReceiver(
      xmlReceiver  : XMLReceiver,
      stripComments: Boolean
    ) extends ForwardingXMLReceiver(xmlReceiver) {

      private var parentStack: List[ElementFrame] = Nil
      private var inCdata    : Boolean            = false

      private def flushPendingWhitespace(frame: ElementFrame): Unit =
        if (frame.pendingWhitespace.length() > 0) {
          val chars = frame.pendingWhitespace.toString.toCharArray
          frame.pendingWhitespace.setLength(0)
          super.characters(chars, 0, chars.length)
        }

      override def startElement(uri: String, localname: String, qName: String, attributes: Attributes): Unit = {
        val effectiveUri = Option(uri).getOrElse("")
        val effectiveLn  = Option(localname).getOrElse("")

        parentStack.headOption.foreach { parent =>
          parent.hasChildElement = true
          if (! parent.preserveWhitespace && ! parent.hasNonWhitespaceText)
            parent.pendingWhitespace.setLength(0)
        }

        val parentPreserve = parentStack.headOption.exists(_.preserveWhitespace)
        val elemPreserve   = parentPreserve || isPreserveWhitespaceElement(effectiveUri, effectiveLn, attributes)
        val elemInInstance = parentStack.headOption.exists(p => p.inInstance || isInstanceElement(p.uri, p.localName))

        parentStack = new ElementFrame(
          uri                = effectiveUri,
          localName          = effectiveLn,
          preserveWhitespace = elemPreserve,
          inInstance         = elemInInstance
        ) :: parentStack

        super.startElement(uri, localname, qName, attributes)
      }

      override def characters(chars: Array[Char], start: Int, length: Int): Unit =
        if (length > 0) {
          parentStack.headOption match {
            case None =>
              if (! isAllWhitespace(chars, start, length))
                super.characters(chars, start, length)
            case Some(frame) =>
              if (frame.preserveWhitespace || frame.hasNonWhitespaceText || inCdata) {
                super.characters(chars, start, length)
              } else if (isAllWhitespace(chars, start, length)) {
                frame.pendingWhitespace.append(chars, start, length)
              } else {
                flushPendingWhitespace(frame)
                frame.hasNonWhitespaceText = true
                super.characters(chars, start, length)
              }
          }
        }

      override def startCDATA(): Unit = {
        parentStack.headOption.foreach { frame =>
          if (! frame.preserveWhitespace) {
            flushPendingWhitespace(frame)
            frame.hasNonWhitespaceText = true
          }
        }
        inCdata = true
        super.startCDATA()
      }

      override def endCDATA(): Unit = {
        inCdata = false
        super.endCDATA()
      }

      override def comment(ch: Array[Char], start: Int, length: Int): Unit =
        if (! stripComments) {
          parentStack.headOption.foreach { frame =>
            if (! frame.preserveWhitespace && ! frame.hasNonWhitespaceText)
              frame.pendingWhitespace.setLength(0)
          }
          super.comment(ch, start, length)
        }

      override def processingInstruction(target: String, data: String): Unit = {
        parentStack.headOption.foreach { frame =>
          if (! frame.preserveWhitespace && ! frame.hasNonWhitespaceText)
            frame.pendingWhitespace.setLength(0)
        }
        super.processingInstruction(target, data)
      }

      override def endElement(uri: String, localname: String, qName: String): Unit = {
        val frame = parentStack.head
        parentStack = parentStack.tail

        if (! frame.preserveWhitespace) {
          if (! frame.hasChildElement && ! frame.hasNonWhitespaceText) {
            // Leaf element containing only whitespace: preserve inside `<xf:instance>`, strip outside.
            if (frame.inInstance)
              flushPendingWhitespace(frame)
            else
              frame.pendingWhitespace.setLength(0)
          } else if (frame.hasNonWhitespaceText) {
            flushPendingWhitespace(frame)
          } else {
            frame.pendingWhitespace.setLength(0)
          }
        }

        super.endElement(uri, localname, qName)
      }
    }

    // Pre-order element indices of elements that contain both a child element and non-whitespace text (mixed content),
    // so `IndentingXMLReceiver` never injects indentation inside them.
    def collectMixedContentElementIndices(root: DocumentInfo): Set[Int] = {
      val indices = mutable.Set.empty[Int]
      var nextIdx = 0

      def visit(node: NodeInfo): Unit = {
        val iter = node.iterateAxis(Axis.CHILD)
        var child = iter.next().asInstanceOf[NodeInfo]
        while (child ne null) {
          if (child.getNodeKind == Type.ELEMENT) {
            val myIdx = nextIdx
            nextIdx += 1

            var hasChildElem  = false
            var hasNonWsText  = false
            val childIter     = child.iterateAxis(Axis.CHILD)
            var grandChild    = childIter.next().asInstanceOf[NodeInfo]
            while ((grandChild ne null) && ! (hasChildElem && hasNonWsText)) {
              grandChild.getNodeKind match {
                case Type.ELEMENT => hasChildElem = true
                case Type.TEXT    => if (grandChild.getStringValue.exists(! _.isWhitespace)) hasNonWsText = true
                case _            =>
              }
              grandChild = childIter.next().asInstanceOf[NodeInfo]
            }
            if (hasChildElem && hasNonWsText)
              indices += myIdx

            visit(child)
          }
          child = iter.next().asInstanceOf[NodeInfo]
        }
      }

      visit(root)
      indices.toSet
    }

    final class IndentFrame(
      val startedPreserve: Boolean,
      var hasChildMarkup : Boolean = false
    )

    // Indents a whitespace-stripped form definition cleanly without Saxon 9.1 `XMLIndenter`'s
    // `suppressedAtLevel` nesting bug and without breaking mixed-content elements.
    final class IndentingXMLReceiver(
      xmlReceiver            : XMLReceiver,
      mixedContentElemIndices: Set[Int],
      indentSpaces           : Int
    ) extends ForwardingXMLReceiver(xmlReceiver) {

      private var stack         : List[IndentFrame] = Nil
      private var elemIndex     : Int               = 0
      private var preserveDepth : Int               = 0
      private var hasTopLevel   : Boolean           = false

      private def emitNewlineAndIndent(depth: Int): Unit = {
        val totalLen = 1 + depth * indentSpaces
        val chars    = new Array[Char](totalLen)
        chars(0) = '\n'
        var i = 1
        while (i < totalLen) {
          chars(i) = ' '
          i += 1
        }
        super.characters(chars, 0, totalLen)
      }

      override def startElement(uri: String, localname: String, qName: String, attributes: Attributes): Unit = {
        val myIdx        = elemIndex
        elemIndex += 1
        val effectiveUri = Option(uri).getOrElse("")
        val effectiveLn  = Option(localname).getOrElse("")

        if (preserveDepth == 0) {
          stack.headOption match {
            case Some(parent) =>
              parent.hasChildMarkup = true
              emitNewlineAndIndent(stack.length)
            case None =>
              if (hasTopLevel)
                emitNewlineAndIndent(0)
              hasTopLevel = true
          }
        }

        val startsPreserve =
          preserveDepth == 0 && (
            isPreserveWhitespaceElement(effectiveUri, effectiveLn, attributes) ||
            mixedContentElemIndices.contains(myIdx)
          )

        if (startsPreserve)
          preserveDepth += 1

        stack = new IndentFrame(startedPreserve = startsPreserve) :: stack
        super.startElement(uri, localname, qName, attributes)
      }

      override def comment(ch: Array[Char], start: Int, length: Int): Unit = {
        if (preserveDepth == 0) {
          stack.headOption match {
            case Some(parent) =>
              parent.hasChildMarkup = true
              emitNewlineAndIndent(stack.length)
            case None =>
              if (hasTopLevel)
                emitNewlineAndIndent(0)
              hasTopLevel = true
          }
        }
        super.comment(ch, start, length)
      }

      override def processingInstruction(target: String, data: String): Unit = {
        if (preserveDepth == 0) {
          stack.headOption match {
            case Some(parent) =>
              parent.hasChildMarkup = true
              emitNewlineAndIndent(stack.length)
            case None =>
              if (hasTopLevel)
                emitNewlineAndIndent(0)
              hasTopLevel = true
          }
        }
        super.processingInstruction(target, data)
      }

      override def endElement(uri: String, localname: String, qName: String): Unit = {
        val frame = stack.head
        stack = stack.tail

        if (preserveDepth == 0 && frame.hasChildMarkup)
          emitNewlineAndIndent(stack.length)

        if (frame.startedPreserve)
          preserveDepth -= 1

        super.endElement(uri, localname, qName)
      }
    }
  }
}
