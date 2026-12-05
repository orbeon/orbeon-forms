/**
 * Copyright (C) 2012 Orbeon, Inc.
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
package org.orbeon.oxf.processor.XQuery

import org.scalatest.funspec.AnyFunSpec
import org.xml.sax.helpers.XMLReaderFactory
import org.xml.sax.{InputSource, SAXException}

import java.io.StringReader
import java.net.URI


class ObjectReceiverTest extends AnyFunSpec {

  private def parseInto(receiver: ObjectReceiverTestFixture, xml: String): Unit = {
    val reader = XMLReaderFactory.createXMLReader()
    reader.setContentHandler(receiver)
    reader.parse(new InputSource(new StringReader(xml)))
  }

  private def parse(xml: String): ObjectReceiverTestFixture = {
    val receiver = new ObjectReceiverTestFixture
    parseInto(receiver, xml)
    receiver
  }

  describe("ObjectReceiver") {

    it("must populate a public string field") {
      val receiver = parse("<publicString>a public string</publicString>")
      assert("a public string" === receiver.publicString)
    }

    it("must reject fields that are not declared public") {
      val e = intercept[SAXException] {
        parse("<string>a string</string>")
      }
      assert(classOf[NoSuchFieldException] === e.getException.getClass)
    }

    it("must reject private fields") {
      val e = intercept[SAXException] {
        parse("<privateString>a private string</privateString>")
      }
      assert(classOf[NoSuchFieldException] === e.getException.getClass)
    }

    it("must populate an int field") {
      val receiver = parse("<intValue>5</intValue>")
      assert(5 === receiver.intValue)
    }

    it("must populate a boolean field") {
      val receiver = new ObjectReceiverTestFixture
      parseInto(receiver, "<booleanValue>true</booleanValue>")
      assert(receiver.booleanValue)
      parseInto(receiver, "<booleanValue>false</booleanValue>")
      assert(! receiver.booleanValue)
    }

    it("must populate a URI field") {
      val receiver = parse("<uri>http://example.com</uri>")
      assert(URI.create("http://example.com") === receiver.uri)
    }

    it("must populate a nested object field") {
      val receiver = new ObjectReceiverTestFixture
      parseInto(receiver, "<foo><string>A string</string><booleanValue>true</booleanValue></foo>")
      assert(receiver.foo ne null)
      assert("A string" === receiver.foo.string)
      assert(receiver.foo.booleanValue)
      parseInto(receiver, "<foo><string>Another string</string><booleanValue>false</booleanValue></foo>")
      assert(receiver.foo ne null)
      assert("Another string" === receiver.foo.string)
      assert(! receiver.foo.booleanValue)
    }

    it("must populate a deeply nested object field") {
      val receiver = parse("<foo><bar><string>bar</string></bar><string>A string</string><booleanValue>true</booleanValue></foo>")
      assert(receiver.foo.bar ne null)
      assert("bar" === receiver.foo.bar.string)
    }

    it("must ignore XML comments in text content") {
      val receiver = parse("<publicString>a public<!-- comment--> string</publicString>")
      assert("a public string" === receiver.publicString)
    }

    it("must populate an empty string element") {
      val receiver = parse("<publicString/>")
      assert("" === receiver.publicString)
    }

    it("must populate a repeatable string vector") {
      val receiver = parse("<foo><repeatableString>String 1</repeatableString><repeatableString>String 2</repeatableString></foo>")
      assert(receiver.foo.repeatableString ne null)
      assert(2 === receiver.foo.repeatableString.size)
      assert("String 1" === receiver.foo.repeatableString.get(0))
      assert("String 2" === receiver.foo.repeatableString.get(1))
    }

    it("must populate a repeatable integer vector") {
      val receiver = parse("<foo><repeatableInt>10</repeatableInt><repeatableInt>-3</repeatableInt></foo>")
      assert(receiver.foo.repeatableInt ne null)
      assert(2 === receiver.foo.repeatableInt.size)
      assert(Integer.valueOf(10) === receiver.foo.repeatableInt.get(0))
      assert(Integer.valueOf(-3) === receiver.foo.repeatableInt.get(1))
    }

    it("must populate a repeatable nested object vector") {
      val receiver = parse("<foo><repeatableBar><string>A string</string></repeatableBar><repeatableBar/></foo>")
      assert(receiver.foo.repeatableBar ne null)
      assert(2 === receiver.foo.repeatableBar.size)
      assert("A string" === receiver.foo.repeatableBar.get(0).string)
      assert(receiver.foo.repeatableBar.get(1).string eq null)
    }
  }
}
