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
package org.orbeon.oxf.fb

import org.orbeon.oxf.xml.{TransformerUtils, XMLReceiverAdapter}
import org.orbeon.saxon.om.NodeInfo
import org.xml.sax.Attributes

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.xml.XMLConstants as JXMLConstants


object FormBuilderSaveSupport {

  import Private.*

  /**
   * Compute a canonical SHA-256 hex digest of a deannotated Form Builder form definition.
   *
   * Properties:
   * - Invariant to namespace declaration placement and attribute order (uses resolved `(uri, localname)` and sorts attributes).
   * - Excludes `<updated-with-version>` inside `<metadata>` (which is injected by `fr-data-save-prepare` only on
   *   `fr-form-instance`, not `fb-form-instance`).
   * - Coalesces adjacent SAX character chunks so chunk boundaries do not affect the hash.
   */
  def canonicalFormHash(doc: NodeInfo): String =
    if (doc == null) {
      ""
    } else {
      val digest   = MessageDigest.getInstance("SHA-256")
      val receiver = new CanonicalHashReceiver(digest)
      TransformerUtils.sourceToSAX(doc, receiver)
      bytesToHex(digest.digest())
    }

  private object Private {

    private val UpdatedWithVersionLocalName = "updated-with-version"
    private val MetadataLocalName           = "metadata"

    final class CanonicalHashReceiver(digest: MessageDigest) extends XMLReceiverAdapter {

      private var parentLocalNames: List[String] = Nil
      private var skipDepth       : Int          = 0
      private val textBuf                        = new java.lang.StringBuilder

      private def updateInt(v: Int): Unit = {
        digest.update((v >>> 24).toByte)
        digest.update((v >>> 16).toByte)
        digest.update((v >>>  8).toByte)
        digest.update( v        .toByte)
      }

      private def updateTag(tag: Byte): Unit =
        digest.update(tag)

      private def updateString(s: String): Unit = {
        val bytes = s.getBytes(StandardCharsets.UTF_8)
        updateInt(bytes.length)
        digest.update(bytes)
      }

      private def flushText(): Unit =
        if (textBuf.length() > 0) {
          val text = textBuf.toString
          textBuf.setLength(0)
          // Ignore pure indentation whitespace directly inside `<metadata>` so adding/removing `<updated-with-version>`
          // does not change the hash due to surrounding newlines/indentation.
          val isMetadataWhitespace =
            parentLocalNames.headOption.contains(MetadataLocalName) && text.forall(_.isWhitespace)
          if (! isMetadataWhitespace) {
            updateTag('T'.toByte)
            updateString(text)
          }
        }

      override def startElement(uri: String, localname: String, qName: String, attributes: Attributes): Unit = {
        val effectiveUri = Option(uri).getOrElse("")
        val effectiveLn  = Option(localname).getOrElse("")

        if (skipDepth > 0) {
          skipDepth += 1
        } else if (
          effectiveUri.isEmpty &&
          effectiveLn == UpdatedWithVersionLocalName &&
          parentLocalNames.headOption.contains(MetadataLocalName)
        ) {
          flushText()
          skipDepth = 1
        } else {
          flushText()
          updateTag('E'.toByte)
          updateString(effectiveUri)
          updateString(effectiveLn)

          val attCount = attributes.getLength
          if (attCount > 0) {
            val atts = Vector.newBuilder[(String, String, String)]
            var i = 0
            while (i < attCount) {
              val attUri = Option(attributes.getURI(i)).getOrElse("")
              val attLn  = Option(attributes.getLocalName(i)).getOrElse("")
              if (attUri != JXMLConstants.XMLNS_ATTRIBUTE_NS_URI && attLn != "xmlns")
                atts += ((attUri, attLn, Option(attributes.getValue(i)).getOrElse("")))
              i += 1
            }
            val sortedAtts = atts.result().sortBy { case (u, ln, _) => (u, ln) }
            sortedAtts.foreach { case (u, ln, v) =>
              updateTag('A'.toByte)
              updateString(u)
              updateString(ln)
              updateString(v)
            }
          }
        }

        parentLocalNames = effectiveLn :: parentLocalNames
      }

      override def characters(chars: Array[Char], start: Int, length: Int): Unit =
        if (skipDepth == 0 && length > 0)
          textBuf.append(chars, start, length)

      override def endElement(uri: String, localname: String, qName: String): Unit = {
        parentLocalNames = parentLocalNames.tail
        if (skipDepth > 0) {
          skipDepth -= 1
        } else {
          flushText()
          updateTag('e'.toByte)
          updateString(Option(uri).getOrElse(""))
          updateString(Option(localname).getOrElse(""))
        }
      }
    }

    def bytesToHex(bytes: Array[Byte]): String = {
      val hexChars = "0123456789abcdef"
      val out      = new Array[Char](bytes.length * 2)
      var i        = 0
      while (i < bytes.length) {
        val v = bytes(i) & 0xff
        out(i * 2)     = hexChars.charAt(v >>> 4)
        out(i * 2 + 1) = hexChars.charAt(v & 0x0f)
        i += 1
      }
      new String(out)
    }
  }
}
