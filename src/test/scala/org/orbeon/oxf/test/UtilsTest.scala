/**
 * Copyright (C) 2010 Orbeon, Inc.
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
package org.orbeon.oxf.test

import org.orbeon.datatypes.LocationData
import org.orbeon.dom.Element
import org.orbeon.oxf.resources.ResourceManagerWrapper
import org.orbeon.oxf.util.NumberUtils
import org.orbeon.oxf.xml.dom.{LocationDocumentResult, LocationDocumentSource}
import org.orbeon.oxf.xml.{ForwardingXMLReceiver, TransformerUtils, XPathUtils}
import org.scalatest.funspec.AnyFunSpecLike
import org.xml.sax.{Attributes, Locator}

import java.util.Properties
import javax.xml.transform.*
import javax.xml.transform.sax.SAXResult
import javax.xml.transform.stream.StreamSource


class UtilsTest extends ResourceManagerSupport with AnyFunSpecLike {

  describe("NumberUtils") {

    it("must convert byte arrays to hex strings") {
      val bytes1 = Array[Byte](0x12, 0x34, 0x56, 0x78, 0x9a.toByte, 0xbc.toByte, 0xde.toByte, 0xf0.toByte)
      assert(NumberUtils.toHexString(bytes1) === "123456789abcdef0")

      val bytes2 = Array[Byte](0x01, 0x23, 0x45, 0x67, 0x89.toByte, 0xab.toByte, 0xcd.toByte, 0xef.toByte)
      assert(NumberUtils.toHexString(bytes2) === "0123456789abcdef")

      val bytes3 = Array[Byte](0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00)
      assert(NumberUtils.toHexString(bytes3) === "0000000000000000")
    }
  }

  describe("LocationDocumentSource and LocationDocumentResult") {

    it("must preserve line number location data across transforms") {
      val transformer     = TransformerUtils.getIdentityTransformer
      val resourceManager = ResourceManagerWrapper.instance

      val is     = resourceManager.getContentAsStream("/ops/unit-tests/company.xml")
      val path   = resourceManager.getRealPath("/ops/unit-tests/company.xml")
      val result = new LocationDocumentResult
      transformer.transform(new StreamSource(is, path), result)

      val doc       = result.getDocument
      val firstName = XPathUtils.selectSingleNode(doc, "//firstname").asInstanceOf[Element]
      assert("Ada" === firstName.getTextTrim)
      assert(4     === firstName.getData.asInstanceOf[LocationData].line)

      val saxResult = new SAXResult(new ForwardingXMLReceiver {
        private var locator: Locator = _
        private val buff             = new StringBuilder
        private var foundFirstName   = false

        override def setDocumentLocator(locator: Locator): Unit =
          this.locator = locator

        override def startElement(uri: String, localname: String, qName: String, attributes: Attributes): Unit =
          if ("firstname" == localname) {
            assert(4 === locator.getLineNumber)
            foundFirstName = true
          }

        override def characters(chars: Array[Char], start: Int, length: Int): Unit =
          if (foundFirstName)
            buff.appendAll(chars, start, length)

        override def endElement(uri: String, localname: String, qName: String): Unit =
          if ("firstname" == localname)
            assert("Ada" === buff.toString)
      })
      transformer.transform(new LocationDocumentSource(doc), saxResult)
    }
  }

  describe("TransformerWrapper") {

    it("must map public output properties to private output properties") {
      val publicProperty  = "[public]"
      val privateProperty = "[private]"

      var privateOutputProperties = new Properties

      val transformer = TransformerUtils.testCreateTransformerWrapper(
        new Transformer {
          def clearParameters(): Unit                               = ()
          def getErrorListener: ErrorListener                       = null
          def getOutputProperties: Properties                       = privateOutputProperties
          def getOutputProperty(name: String): String               = privateOutputProperties.get(name).asInstanceOf[String]
          def getParameter(name: String): AnyRef                    = null
          def getURIResolver: URIResolver                           = null
          def setErrorListener(listener: ErrorListener): Unit       = ()
          def setOutputProperties(oformat: Properties): Unit        = privateOutputProperties = oformat
          def setOutputProperty(name: String, value: String): Unit  = privateOutputProperties.put(name, value)
          def setParameter(name: String, value: AnyRef): Unit       = ()
          def setURIResolver(resolver: URIResolver): Unit           = ()
          def transform(xmlSource: Source, outputTarget: Result): Unit = ()
        },
        publicProperty,
        privateProperty
      )

      // Set individual property
      transformer.setOutputProperty(publicProperty, "3")

      assert("3" === transformer.getOutputProperty(publicProperty))
      assert("3" === transformer.getOutputProperties.get(publicProperty))
      assert(transformer.getOutputProperty(publicProperty) === privateOutputProperties.get(privateProperty))

      // Set all properties
      val p2 = new Properties
      p2.put(publicProperty, "2")
      transformer.setOutputProperties(p2)

      assert("2" === transformer.getOutputProperty(publicProperty))
      assert("2" === transformer.getOutputProperties.get(publicProperty))
      assert(transformer.getOutputProperty(publicProperty) === privateOutputProperties.get(privateProperty))
    }
  }
}
