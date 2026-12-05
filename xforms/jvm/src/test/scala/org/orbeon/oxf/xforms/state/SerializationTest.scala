/**
 *  Copyright (C) 2012 Orbeon, Inc.
 *
 *  This program is free software; you can redistribute it and/or modify it under the terms of the
 *  GNU Lesser General Public License as published by the Free Software Foundation; either version
 *  2.1 of the License, or (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 *  without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 *  See the GNU Lesser General Public License for more details.
 *
 *  The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
 */
package org.orbeon.oxf.xforms.state

import org.orbeon.oxf.common.Version
import org.orbeon.oxf.test.{DocumentTestBase, PipelineContextSupport, ResourceManagerSupport}
import org.orbeon.oxf.util.IndentedLogger
import org.orbeon.oxf.xforms.state.XFormsOperations.*
import org.orbeon.oxf.xforms.state.XFormsProtocols.*
import org.orbeon.oxf.xforms.{XFormsContainingDocumentBuilder, XFormsStaticStateImpl}
import org.orbeon.oxf.xml.SAXStoreBinaryFormat.*
import org.orbeon.oxf.xml.*
import org.orbeon.oxf.xml.dom.Converter.*
import org.scalatest.funspec.AnyFunSpecLike
import org.xml.sax.Attributes

import scala.jdk.CollectionConverters.*


class SerializationTest extends DocumentTestBase with ResourceManagerSupport with PipelineContextSupport with AnyFunSpecLike {

  // NOTE: For #1890, place and use lang AVTs, see https://github.com/orbeon/orbeon-forms/issues/1890
  val simpleDoc =
      <xh:html xmlns:xf="http://www.w3.org/2002/xforms"
           xmlns:xh="http://www.w3.org/1999/xhtml"
           xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
           lang="{xxf:instance('fr-language-instance')}"
           xml:lang="{xxf:instance('fr-language-instance')}"
           xxf:xpath-analysis="true">
        <xh:head>
          <xh:title><xf:output value="xxf:lang()"/></xh:title>
          <xf:model>
            <xf:instance id="instance">
              <value>0</value>
            </xf:instance>
            <xf:instance id="fr-language-instance">
              <value>en</value>
            </xf:instance>
          </xf:model>
        </xh:head>
        <xh:body>
          <xf:input id="input" ref="instance()"/>
          <xf:trigger id="trigger"><xf:label/></xf:trigger>
        </xh:body>
      </xh:html>.toDocument

  describe("Serialization") {

    it("must serialize and deserialize SAXStore") {

    // Serialize then deserialize
    val saxStore = TransformerUtils.orbeonDomToSAXStore(simpleDoc, false)
    val serializedBytes = toByteSeq(saxStore)
    val deserializedSAXStore = fromByteSeq[SAXStore](serializedBytes)
    val deserializedDoc = TransformerUtils.saxStoreToOrbeonDomDocument(deserializedSAXStore)

    // Compare
    assertXMLDocumentsIgnoreNamespacesInScope(simpleDoc, deserializedDoc)
  }

    it("must serialize and deserialize SAXStore with marks") {

    // Transform to SAXStore while collecting marks
    val saxStore = new SAXStore
    TransformerUtils.writeOrbeonDom(simpleDoc, new ForwardingXMLReceiver(saxStore) {
      override def startElement(uri: String, localname: String, qName: String, attributes: Attributes): Unit = {
        // Mark all elements with an id
        Option(attributes.getValue("id")) foreach
          saxStore.createAndRememberMark

        super.startElement(uri, localname, qName, attributes)
      }
    })

    val serializedBytes = toByteSeq(saxStore)
    val deserializedSAXStore = fromByteSeq[SAXStore](serializedBytes)

    // All expected documents
    val expectedDocs =
      List(
        <xf:instance id="instance" xmlns:xf="http://www.w3.org/2002/xforms">
          <value>0</value>
        </xf:instance>.toDocument,
        <xf:instance id="fr-language-instance" xmlns:xf="http://www.w3.org/2002/xforms">
          <value>en</value>
        </xf:instance>.toDocument,
        <xf:input id="input" ref="instance()" xmlns:xf="http://www.w3.org/2002/xforms"/>.toDocument,
        <xf:trigger id="trigger" xmlns:xf="http://www.w3.org/2002/xforms"><xf:label/></xf:trigger>.toDocument
      )

    // All actual documents
    val actualDocs =
      deserializedSAXStore.getMarks.asScala map
        TransformerUtils.saxStoreMarkToOrbeonDomDocument

    // Compare all
    assert(actualDocs.size === expectedDocs.size)
    for ((expected, actual) <- expectedDocs zip actualDocs)
      assertXMLDocumentsIgnoreNamespacesInScope(expected, actual)
  }

    it("must serialize and deserialize dynamic state") {
    val originalDoc = this setupDocument simpleDoc

    val serialized = DynamicState(originalDoc)
    val serializedBytes = toByteSeq(serialized)

    val deserialized = fromByteSeq[DynamicState](serializedBytes)
    assert(serialized === deserialized)
  }

    it("must store template in static state only when needed") {

      assume(Version.isPE) // only test this feature if we are the PE version

    // Template not stored
    locally {
      val doc = this setupDocument
        <xh:html xmlns:xf="http://www.w3.org/2002/xforms"
             xmlns:xh="http://www.w3.org/1999/xhtml"
             xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
          <xh:head>
            <xf:model>
              <xf:instance id="instance">
                <value/>
              </xf:instance>
            </xf:model>
          </xh:head>
        </xh:html>.toDocument

      assert(doc.staticState.template.isEmpty)
    }

    // Template stored in the static state because of full updates
    locally {
      val doc = this setupDocument
        <xh:html xmlns:xf="http://www.w3.org/2002/xforms"
             xmlns:xh="http://www.w3.org/1999/xhtml"
             xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
          <xh:head>
            <xf:model>
              <xf:instance id="instance">
                <value/>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <xf:group xxf:update="full"/>
          </xh:body>
        </xh:html>.toDocument

      assert(doc.staticState.template.isDefined)
    }
  }

    it("must serialize and deserialize static state") {

      assume(Version.isPE)

    implicit val indentedLogger: IndentedLogger = XFormsStateManager.newIndentedLogger

    val doc = this setupDocument simpleDoc
    val staticStateXML = EncodeDecode.decodeXML(doc.staticState.encodedState, forceEncryption = false)

    // Serialize/deserialize via Base64 string and raw compressed bytes
    val serialized = doc.staticState.encodedState
    val restored = XFormsContainingDocumentBuilder.restoreStaticState(None, serialized, forceEncryption = false)
    val restoredXML = EncodeDecode.decodeXML(restored.encodedState, forceEncryption = false)

    val restoredFromBytes =
      XFormsContainingDocumentBuilder.restoreStaticStateFromBytes(
        Some(doc.staticState.digest),
        doc.staticState.asInstanceOf[XFormsStaticStateImpl].serverEncodedStateBytes
      )
    val restoredFromBytesXML =
      EncodeDecode.decodeXMLFromCompressedBytes(restoredFromBytes.serverEncodedStateBytes)

    // Compare expected/actual XML representation of the static state
    assertXMLDocumentsIgnoreNamespacesInScope(staticStateXML, restoredXML)
    assertXMLDocumentsIgnoreNamespacesInScope(staticStateXML, restoredFromBytesXML)

    // Check other aspects of the restored state
    val part = restored.topLevelPart
    assert(part.hasControls)

    val models = part.getModelsForScope(part.startScope)
    assert(models.size === 1)
    assert(models.head.instances.head._2.staticId === "instance")

    assert(part.getControlAnalysis("input") ne null)
    assert(part.getControlAnalysis("trigger") ne null)
  }
  }
}
