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

import org.orbeon.oxf.fr.XMLNames.{XBL, XF, XH, XS, XXF}
import org.orbeon.oxf.xml.{TransformerUtils, XMLConstants, XMLReceiverAdapter}
import org.orbeon.saxon.om.NodeInfo
import org.xml.sax.Attributes

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.xml.XMLConstants as JXMLConstants
import scala.collection.mutable
import scala.collection.mutable.ArrayBuffer


object FormDefinitionHash {

  import Private.*

  val ContentHashElementName      = "content-hash"
  val SourceDocumentIdElementName = "source-document-id"

  /**
   * Canonical SHA-256 hex digest (64 chars) for Form Builder in-session no-op save detection (#8205).
   *
   * - Invariant to namespace declaration placement and attribute order.
   * - Excludes `<updated-with-version>` and `<content-hash>` inside `<metadata>` (which are updated by
   *   `fr-data-save-prepare` only on `fr-form-instance`, not `fb-form-instance`).
   * - Keeps attachment paths verbatim so newly uploaded temporary `file:` URLs still change the hash.
   */
  def canonicalBuilderSaveHash(doc: NodeInfo): String =
    computeHash(
      doc                          = doc,
      skippedMetadataChildren      = BuilderSaveSkippedMetadataElements,
      skipHeadXbl                  = false,
      normalizeCrudAttachments     = false,
      normalizeLibraryVersions     = false,
      normalizeMetadataOrder       = false,
      ignoreInterElementWhitespace = false,
      hexLength                    = 64
    )

  /**
   * Compact canonical SHA-256 hex digest (32 chars / 128 bits) for comparing a saved Form Builder form definition
   * against a published form definition (Phase 3 / Tier 2).
   *
   * - Invariant to namespace declaration placement, attribute order, `<metadata>` direct child order (since publish
   *   can reorder elements such as `<email>` relative to `<thumbnail>`), and inter-element formatting whitespace
   *   (outside whitespace-preserving and mixed-content elements, and always preserving leaf element text verbatim).
   * - Excludes publish-only / lifecycle `<metadata>` children (`available`, `version-comment`, `updated-with-version`,
   *   `migration`, `content-hash`, `source-document-id`).
   * - Normalizes `<metadata><library-versions>` by keeping only non-default (`!= "1"`) entries for section template
   *   libraries actually referenced in `<xh:body>` (matching `fb-publish-submission` pruning of default `"1"` entries
   *   and `toolbox-model.xml` rewriting/removing unused library versions on form open).
   * - Excludes `<xbl:xbl>` directly under `<xh:head>` (embedded runtime section template bindings added at publish time).
   * - Normalizes persistence CRUD attachment URLs (`/fr/service/persistence/crud/.../<filename>`) to `attachment:<filename>`
   *   so Form Builder data attachments and published form attachments hash identically.
   */
  def canonicalFormContentHash(doc: NodeInfo): String =
    computeHash(
      doc                          = doc,
      skippedMetadataChildren      = PublishComparisonSkippedMetadataElements,
      skipHeadXbl                  = true,
      normalizeCrudAttachments     = true,
      normalizeLibraryVersions     = true,
      normalizeMetadataOrder       = true,
      ignoreInterElementWhitespace = true,
      hexLength                    = 32
    )

  /**
   * Generic canonical SHA-256 hex digest (32 chars / 128 bits) of an arbitrary element/document subtree,
   * supporting custom element skipping and whitespace-only indentation ignoring (used e.g. for comparing
   * individual `<xbl:binding>` section template definitions).
   */
  def canonicalNodeHash(
    node                    : NodeInfo,
    skipElement             : (String, String) => Boolean = (_, _) => false,
    ignoreWhitespaceInside  : (String, String) => Boolean = (_, _) => false,
    normalizeCrudAttachments: Boolean                     = true
  ): String =
    if (node == null) {
      ""
    } else {
      val digest   = MessageDigest.getInstance("SHA-256")
      val receiver = new CanonicalHashReceiver(
        rootDigest                   = digest,
        skippedMetadataChildren      = Set.empty,
        skipHeadXbl                  = false,
        normalizeCrudAttachments     = normalizeCrudAttachments,
        normalizeLibraryVersions     = false,
        normalizeMetadataOrder       = false,
        ignoreInterElementWhitespace = false,
        extraSkipElement             = skipElement,
        extraIgnoreWhitespaceIn      = ignoreWhitespaceInside
      )
      TransformerUtils.sourceToSAX(node, receiver)
      bytesToHex(digest.digest()).take(32)
    }

  private object Private {

    val MetadataLocalName        = "metadata"
    val LibraryVersionsLocalName = "library-versions"
    val HeadLocalName            = "head"
    val BodyLocalName            = "body"
    val XblLocalName             = "xbl"
    val EXF                      = "http://www.exforms.org/exf/1-0"

    val BuilderSaveSkippedMetadataElements: Set[String] = Set(
      "updated-with-version",
      ContentHashElementName
    )

    val PublishComparisonSkippedMetadataElements: Set[String] = Set(
      "available",
      "version-comment",
      "updated-with-version",
      "migration",
      ContentHashElementName,
      SourceDocumentIdElementName
    )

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

    val CrudAttachmentPathR =
      """^/fr/service/persistence/crud/[^/]+/[^/]+/(?:form|data/[^/]+|draft/[^/]+)/([^/?#]+)$""".r

    def computeHash(
      doc                         : NodeInfo,
      skippedMetadataChildren     : Set[String],
      skipHeadXbl                 : Boolean,
      normalizeCrudAttachments    : Boolean,
      normalizeLibraryVersions    : Boolean,
      normalizeMetadataOrder      : Boolean,
      ignoreInterElementWhitespace: Boolean,
      hexLength                   : Int
    ): String =
      if (doc == null) {
        ""
      } else {
        val digest   = MessageDigest.getInstance("SHA-256")
        val receiver = new CanonicalHashReceiver(
          rootDigest                   = digest,
          skippedMetadataChildren      = skippedMetadataChildren,
          skipHeadXbl                  = skipHeadXbl,
          normalizeCrudAttachments     = normalizeCrudAttachments,
          normalizeLibraryVersions     = normalizeLibraryVersions,
          normalizeMetadataOrder       = normalizeMetadataOrder,
          ignoreInterElementWhitespace = ignoreInterElementWhitespace
        )
        TransformerUtils.sourceToSAX(doc, receiver)
        receiver.finalizeDigest()
        bytesToHex(digest.digest()).take(hexLength)
      }

    def normalizeValue(value: String, normalizeCrudAttachments: Boolean): String =
      if (! normalizeCrudAttachments || ! value.contains("/fr/service/persistence/crud/")) {
        value
      } else {
        value.trim match {
          case CrudAttachmentPathR(filename) => s"attachment:$filename"
          case _                             => value
        }
      }

    def isPreserveWhitespaceElement(uri: String, localName: String, attributes: Attributes): Boolean =
      PreserveWhitespaceElements.contains((uri, localName)) ||
      (uri == XF && localName == "action" && attributes.getValue("type") == "xpath") ||
      attributes.getValue(XMLConstants.XML_URI, "space") == "preserve"

    final class ElementFrame(
      val uri               : String,
      val localName         : String,
      val preserveWhitespace: Boolean,
      var hasChildElement   : Boolean = false
    )

    final class CanonicalHashReceiver(
      rootDigest                  : MessageDigest,
      skippedMetadataChildren     : Set[String],
      skipHeadXbl                 : Boolean,
      normalizeCrudAttachments    : Boolean,
      normalizeLibraryVersions    : Boolean,
      normalizeMetadataOrder      : Boolean,
      ignoreInterElementWhitespace: Boolean,
      extraSkipElement            : (String, String) => Boolean = (_, _) => false,
      extraIgnoreWhitespaceIn     : (String, String) => Boolean = (_, _) => false
    ) extends XMLReceiverAdapter {

      private var currentDigest: MessageDigest      = rootDigest
      private var parentStack  : List[ElementFrame] = Nil
      private var skipDepth    : Int                = 0
      private val textBuf                           = new java.lang.StringBuilder

      // Buffered state when normalizing `<metadata>` direct child order
      private var metadataDepth       : Int = 0
      private val metadataChildDigests      = ArrayBuffer.empty[String]

      // Buffered state when normalizing `<metadata><library-versions>` (filtered by libraries used in `<xh:body>`)
      private var libVersionsDepth: Int = 0
      private val libVersionsEntries    = ArrayBuffer.empty[(String, String)]
      private val libVersionTextBuf     = new java.lang.StringBuilder
      private var bodyDepth       : Int = 0
      private val usedLibraryScopes     = mutable.Set.empty[String]

      def finalizeDigest(): Unit =
        if (normalizeLibraryVersions) {
          val relevantEntries =
            libVersionsEntries
              .filter { case (scope, _) => usedLibraryScopes.contains(scope) }
              .sortBy(_._1)
          if (relevantEntries.nonEmpty) {
            updateTag(rootDigest, 'L'.toByte)
            relevantEntries.foreach { case (scope, v) =>
              updateString(rootDigest, scope)
              updateString(rootDigest, v)
            }
          }
        }

      private def updateInt(d: MessageDigest, v: Int): Unit = {
        d.update((v >>> 24).toByte)
        d.update((v >>> 16).toByte)
        d.update((v >>>  8).toByte)
        d.update( v        .toByte)
      }

      private def updateTag(d: MessageDigest, tag: Byte): Unit =
        d.update(tag)

      private def updateString(d: MessageDigest, s: String): Unit = {
        val bytes = s.getBytes(StandardCharsets.UTF_8)
        updateInt(d, bytes.length)
        d.update(bytes)
      }

      private def isParentMetadata: Boolean =
        parentStack.headOption.exists(f => f.uri.isEmpty && f.localName == MetadataLocalName)

      private def isParentHead: Boolean =
        parentStack.headOption.exists(f => f.uri == XH && f.localName == HeadLocalName)

      private def flushText(): Unit =
        if (textBuf.length() > 0) {
          val text = textBuf.toString
          textBuf.setLength(0)

          val parentOpt = parentStack.headOption
          val ignoreIndentation =
            text.forall(_.isWhitespace) && (
              (ignoreInterElementWhitespace && parentOpt.exists(f => f.hasChildElement && ! f.preserveWhitespace)) ||
              isParentMetadata ||
              (skipHeadXbl && isParentHead) ||
              parentOpt.exists(f => extraIgnoreWhitespaceIn(f.uri, f.localName))
            )

          if (! ignoreIndentation) {
            updateTag(currentDigest, 'T'.toByte)
            updateString(currentDigest, normalizeValue(text, normalizeCrudAttachments))
          }
        }

      override def startElement(uri: String, localname: String, qName: String, attributes: Attributes): Unit = {
        val effectiveUri = Option(uri).getOrElse("")
        val effectiveLn  = Option(localname).getOrElse("")

        parentStack.headOption.foreach(_.hasChildElement = true)

        val shouldSkip =
          (
            effectiveUri.isEmpty &&
            skippedMetadataChildren.contains(effectiveLn) &&
            isParentMetadata
          ) || (
            skipHeadXbl &&
            effectiveUri == XBL &&
            effectiveLn == XblLocalName &&
            isParentHead
          ) || extraSkipElement(effectiveUri, effectiveLn)

        val isNormalizedLibVersions =
          normalizeLibraryVersions &&
          effectiveUri.isEmpty &&
          effectiveLn == LibraryVersionsLocalName &&
          isParentMetadata

        if (skipDepth > 0) {
          skipDepth += 1
        } else if (libVersionsDepth > 0) {
          libVersionsDepth += 1
          if (libVersionsDepth == 2)
            libVersionTextBuf.setLength(0)
        } else if (isNormalizedLibVersions) {
          flushText()
          libVersionsDepth = 1
          libVersionsEntries.clear()
        } else if (shouldSkip) {
          flushText()
          skipDepth = 1
        } else {
          flushText()

          if (normalizeLibraryVersions) {
            if (bodyDepth == 0 && effectiveUri == XH && effectiveLn == BodyLocalName) {
              bodyDepth = 1
            } else if (bodyDepth > 0) {
              bodyDepth += 1
              if (effectiveUri.nonEmpty) {
                FormRunner.findAppFromSectionTemplateUri(effectiveUri).foreach { libApp =>
                  usedLibraryScopes += FormRunner.elemNameForSectionTemplateApp(libApp)
                }
              }
            }
          }

          if (normalizeMetadataOrder) {
            if (metadataDepth == 0 && effectiveUri.isEmpty && effectiveLn == MetadataLocalName) {
              metadataDepth = 1
              metadataChildDigests.clear()
            } else if (metadataDepth == 1) {
              currentDigest = MessageDigest.getInstance("SHA-256")
              metadataDepth = 2
            } else if (metadataDepth >= 2) {
              metadataDepth += 1
            }
          }

          updateTag(currentDigest, 'E'.toByte)
          updateString(currentDigest, effectiveUri)
          updateString(currentDigest, effectiveLn)

          val attCount = attributes.getLength
          if (attCount > 0) {
            val atts = Vector.newBuilder[(String, String, String)]
            var i = 0
            while (i < attCount) {
              val attUri   = Option(attributes.getURI(i)).getOrElse("")
              val attLn    = Option(attributes.getLocalName(i)).getOrElse("")
              val attQName = Option(attributes.getQName(i)).getOrElse("")
              val isNamespaceDecl =
                attUri == JXMLConstants.XMLNS_ATTRIBUTE_NS_URI ||
                attLn == "xmlns" ||
                attQName == "xmlns" ||
                attQName.startsWith("xmlns:")
              if (! isNamespaceDecl) {
                val rawVal = Option(attributes.getValue(i)).getOrElse("")
                atts += ((attUri, attLn, normalizeValue(rawVal, normalizeCrudAttachments)))
              }
              i += 1
            }
            val sortedAtts = atts.result().sortBy { case (u, ln, _) => (u, ln) }
            sortedAtts.foreach { case (u, ln, v) =>
              updateTag(currentDigest, 'A'.toByte)
              updateString(currentDigest, u)
              updateString(currentDigest, ln)
              updateString(currentDigest, v)
            }
          }
        }

        val parentPreserve = parentStack.headOption.exists(_.preserveWhitespace)
        val elemPreserve   = parentPreserve || isPreserveWhitespaceElement(effectiveUri, effectiveLn, attributes)
        parentStack = new ElementFrame(effectiveUri, effectiveLn, elemPreserve) :: parentStack
      }

      override def characters(chars: Array[Char], start: Int, length: Int): Unit =
        if (length > 0) {
          if (libVersionsDepth == 2)
            libVersionTextBuf.append(chars, start, length)
          else if (skipDepth == 0 && libVersionsDepth == 0)
            textBuf.append(chars, start, length)
        }

      override def endElement(uri: String, localname: String, qName: String): Unit = {
        if (skipDepth > 0) {
          skipDepth -= 1
        } else if (libVersionsDepth > 0) {
          if (libVersionsDepth == 2) {
            val trimmed = libVersionTextBuf.toString.trim
            if (trimmed.nonEmpty && trimmed != "1")
              libVersionsEntries += ((Option(localname).getOrElse(""), trimmed))
            libVersionTextBuf.setLength(0)
          }
          libVersionsDepth -= 1
        } else {
          flushText()

          if (normalizeLibraryVersions && bodyDepth > 0)
            bodyDepth -= 1

          if (normalizeMetadataOrder && metadataDepth == 1) {
            metadataChildDigests.sorted.foreach { childHex =>
              updateTag(rootDigest, 'M'.toByte)
              updateString(rootDigest, childHex)
            }
            metadataChildDigests.clear()
            metadataDepth = 0
          }

          updateTag(currentDigest, 'e'.toByte)
          updateString(currentDigest, Option(uri).getOrElse(""))
          updateString(currentDigest, Option(localname).getOrElse(""))

          if (normalizeMetadataOrder && metadataDepth >= 2) {
            metadataDepth -= 1
            if (metadataDepth == 1) {
              metadataChildDigests += bytesToHex(currentDigest.digest())
              currentDigest = rootDigest
            }
          }
        }
        parentStack = parentStack.tail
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
