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

import org.orbeon.oxf.test.ResourceManagerSupport
import org.orbeon.oxf.util.XPath
import org.orbeon.oxf.xml.TransformerUtils
import org.orbeon.saxon.om.DocumentInfo
import org.scalatest.funspec.AnyFunSpecLike

import java.io.{File, StringWriter}
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import javax.xml.transform.stream.StreamResult


class FormDefinitionWhitespaceTest
  extends ResourceManagerSupport
     with AnyFunSpecLike {

  private def parseXml(xml: String): DocumentInfo =
    TransformerUtils.stringToTinyTree(XPath.GlobalConfiguration, xml, false, true)

  private def serializeCompact(doc: DocumentInfo): String = {
    val transformer = TransformerUtils.getXMLIdentityTransformer
    TransformerUtils.applyOutputProperties(
      transformer,
      "xml",
      "1.0",
      null,
      null,
      TransformerUtils.DEFAULT_OUTPUT_ENCODING,
      true,
      null,
      false,
      0
    )
    val writer = new StringWriter
    transformer.transform(doc, new StreamResult(writer))
    writer.toString
  }

  describe("FormDefinitionWhitespace.stripWhitespace") {

    it("strips inter-element whitespace and empty structural markup while preserving leaf instance values") {
      val input =
        """<xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
          |         xmlns:xf="http://www.w3.org/2002/xforms"
          |         xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          |    <xh:head>
          |        <xf:model id="fr-form-model">
          |            <!-- Main instance -->
          |            <xf:instance id="fr-form-instance">
          |                <form>
          |                    <section-1>
          |                        <grid-1>
          |                            <first-name>   </first-name>
          |                            <last-name>Alice</last-name>
          |                            <empty-field/>
          |                        </grid-1>
          |                    </section-1>
          |                </form>
          |            </xf:instance>
          |            <xf:instance id="fr-form-resources">
          |                <resources>
          |                    <resource xml:lang="en">
          |                        <first-name>
          |                            <label> </label>
          |                        </first-name>
          |                    </resource>
          |                </resources>
          |            </xf:instance>
          |        </xf:model>
          |    </xh:head>
          |    <xh:body>
          |        <fr:view>
          |            <fr:body>
          |                <fr:section id="section-1-section">
          |                    <fr:grid id="grid-1-grid">
          |                        <fr:c y="1" x="1" w="6">
          |
          |                            </fr:c>
          |                        <fr:c y="1" x="7" w="6">
          |                            <xf:input id="first-name-control"/>
          |                        </fr:c>
          |                    </fr:grid>
          |                </fr:section>
          |            </fr:body>
          |        </fr:view>
          |    </xh:body>
          |</xh:html>""".stripMargin

      val doc              = parseXml(input)
      val strippedKeepCmt  = FormDefinitionWhitespace.stripWhitespace(doc, stripComments = false)
      val strippedDropCmt  = FormDefinitionWhitespace.stripWhitespace(doc, stripComments = true)
      val compactKeepCmt   = serializeCompact(strippedKeepCmt)
      val compactDropCmt   = serializeCompact(strippedDropCmt)

      // Comments preserved on load/save, removed on publish
      assert(compactKeepCmt.contains("<xf:model id=\"fr-form-model\"><!-- Main instance --><xf:instance"))
      assert(! compactDropCmt.contains("Main instance"))
      assert(compactDropCmt.contains("<xf:model id=\"fr-form-model\"><xf:instance"))

      // Empty structural markup `<fr:c>\n\n  </fr:c>` stripped
      assert(compactKeepCmt.contains("""<fr:c y="1" x="1" w="6"/>"""))

      // Leaf values inside `<xf:instance>` preserved verbatim (including whitespace-only values)
      assert(compactKeepCmt.contains("<first-name>   </first-name>"))
      assert(compactKeepCmt.contains("<last-name>Alice</last-name>"))
      assert(compactKeepCmt.contains("<label> </label>"))

      // No inter-element newlines remain
      assert(! compactKeepCmt.contains("\n"))
      assert(! compactDropCmt.contains("\n"))

      // Idempotent
      assert(
        serializeCompact(FormDefinitionWhitespace.stripWhitespace(strippedKeepCmt, stripComments = false)) ==
        compactKeepCmt
      )

      // Canonical hash matches before and after stripping
      val origHash = FormDefinitionHash.canonicalFormContentHash(doc)
      assert(FormDefinitionHash.canonicalFormContentHash(strippedKeepCmt) == origHash)
      assert(FormDefinitionHash.canonicalFormContentHash(strippedDropCmt) == origHash)
    }

    it("preserves whitespace inside preserve elements, mixed content, xpath actions, xs:schema, and xml:space='preserve'") {
      val input =
        """<xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
          |         xmlns:xf="http://www.w3.org/2002/xforms"
          |         xmlns:xs="http://www.w3.org/2001/XMLSchema"
          |         xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          |    <xh:head>
          |        <xf:model id="fr-form-model">
          |            <xs:schema targetNamespace="http://example.org/ns">
          |                <xs:simpleType name="code">
          |                    <xs:restriction base="xs:string"/>
          |                </xs:simpleType>
          |            </xs:schema>
          |            <xf:action type="xpath">
          |                let $x := 1
          |                return $x + 1
          |            </xf:action>
          |        </xf:model>
          |        <xh:style>
          |            .foo { color: red; }
          |        </xh:style>
          |    </xh:head>
          |    <xh:body>
          |        <fr:view>
          |            <fr:body>
          |                <xh:pre>  line 1
          |    line 2  </xh:pre>
          |                <xh:p><xh:b>Hello</xh:b> <xh:i>world</xh:i></xh:p>
          |                <xh:div>Prefix <xh:b>one</xh:b> <xh:i>two</xh:i></xh:div>
          |                <xh:div xml:space="preserve">  keep   spaces  </xh:div>
          |                <xf:label>Click <xh:b>here</xh:b> <xh:i>now</xh:i></xf:label>
          |            </fr:body>
          |        </fr:view>
          |    </xh:body>
          |</xh:html>""".stripMargin

      val doc      = parseXml(input)
      val stripped = FormDefinitionWhitespace.stripWhitespace(doc, stripComments = false)
      val compact  = serializeCompact(stripped)

      assert(compact.contains("<xh:pre>  line 1\n    line 2  </xh:pre>"))
      assert(compact.contains("<xh:p><xh:b>Hello</xh:b> <xh:i>world</xh:i></xh:p>"))
      assert(compact.contains("<xh:div>Prefix <xh:b>one</xh:b> <xh:i>two</xh:i></xh:div>"))
      assert(compact.contains("""<xh:div xml:space="preserve">  keep   spaces  </xh:div>"""))
      assert(compact.contains("<xf:label>Click <xh:b>here</xh:b> <xh:i>now</xh:i></xf:label>"))
      assert(compact.contains("let $x := 1\n                return $x + 1"))
      assert(compact.contains(".foo { color: red; }"))
      assert(compact.contains("<xs:schema targetNamespace=\"http://example.org/ns\">\n                <xs:simpleType"))

      // Edit Source / Export formatting round-trips cleanly without corrupting preserved whitespace
      val formattedEditSource = FormDefinitionWhitespace.formatXml(stripped, omitXmlDeclaration = true)
      assert(! formattedEditSource.startsWith("<?xml"))
      assert(formattedEditSource.contains("    <xh:head>\n"))
      assert(formattedEditSource.contains("<xh:pre>  line 1\n    line 2  </xh:pre>"))
      assert(formattedEditSource.contains("<xh:p><xh:b>Hello</xh:b> <xh:i>world</xh:i></xh:p>"))
      assert(formattedEditSource.contains("<xh:div>Prefix <xh:b>one</xh:b> <xh:i>two</xh:i></xh:div>"))
      assert(formattedEditSource.contains("<xf:label>Click <xh:b>here</xh:b> <xh:i>now</xh:i></xf:label>"))

      val formattedExport = FormDefinitionWhitespace.formatXml(stripped, omitXmlDeclaration = false)
      assert(formattedExport.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<xh:html "))

      val reStrippedFromEditSource = FormDefinitionWhitespace.stripWhitespace(parseXml(formattedEditSource), stripComments = false)
      val reStrippedFromExport     = FormDefinitionWhitespace.stripWhitespace(parseXml(formattedExport),     stripComments = false)
      assert(serializeCompact(reStrippedFromEditSource) == compact)
      assert(serializeCompact(reStrippedFromExport)     == compact)
      assert(FormDefinitionHash.canonicalFormContentHash(reStrippedFromEditSource) == FormDefinitionHash.canonicalFormContentHash(doc))
    }

    it("shrinks and preserves canonical hashes across all demo forms in data/orbeon/fr") {
      val root =
        List(
          new File("data/orbeon/fr"),
          new File("../data/orbeon/fr"),
          new File("../../data/orbeon/fr")
        ).find(_.isDirectory).getOrElse(fail("Could not find `data/orbeon/fr` directory"))

      def findFormFiles(dir: File): List[File] =
        Option(dir.listFiles()).toList.flatten.flatMap { f =>
          if (f.isDirectory) findFormFiles(f)
          else if (f.getName == "form.xhtml" || f.getName == "data.xml") List(f)
          else Nil
        }

      val formFiles = findFormFiles(root).sortBy(_.getPath)
      assert(formFiles.nonEmpty)

      var totalOriginalBytes = 0L
      var totalStrippedBytes = 0L

      for (file <- formFiles) {
        val rawXml = new String(Files.readAllBytes(file.toPath), StandardCharsets.UTF_8)
        val doc    = parseXml(rawXml)
        val isBuilderData = file.getName == "data.xml"

        val strippedKeep = FormDefinitionWhitespace.stripWhitespace(doc, stripComments = false)
        val strippedDrop = FormDefinitionWhitespace.stripWhitespace(doc, stripComments = true)

        val origHash = FormDefinitionHash.canonicalFormContentHash(doc)
        assert(
          FormDefinitionHash.canonicalFormContentHash(strippedKeep) == origHash,
          s"hash mismatch after stripWhitespace(stripComments=false) for ${file.getPath}"
        )
        assert(
          FormDefinitionHash.canonicalFormContentHash(strippedDrop) == origHash,
          s"hash mismatch after stripWhitespace(stripComments=true) for ${file.getPath}"
        )

        val formatted  = FormDefinitionWhitespace.formatXml(strippedKeep, omitXmlDeclaration = isBuilderData)
        val reStripped = FormDefinitionWhitespace.stripWhitespace(parseXml(formatted), stripComments = false)
        assert(
          FormDefinitionHash.canonicalFormContentHash(reStripped) == origHash,
          s"hash mismatch after formatXml round-trip for ${file.getPath}"
        )

        val compactBytes = serializeCompact(strippedDrop).getBytes(StandardCharsets.UTF_8).length
        val origBytes    = rawXml.getBytes(StandardCharsets.UTF_8).length
        totalOriginalBytes += origBytes
        totalStrippedBytes += compactBytes
      }

      assert(
        totalStrippedBytes < totalOriginalBytes,
        s"expected stripped total ($totalStrippedBytes) < original total ($totalOriginalBytes)"
      )
      val pctSaved = (totalOriginalBytes - totalStrippedBytes) * 100.0 / totalOriginalBytes
      info(f"Checked ${formFiles.size} demo form files: $totalOriginalBytes -> $totalStrippedBytes bytes ($pctSaved%.1f%% smaller)")
    }
  }
}
