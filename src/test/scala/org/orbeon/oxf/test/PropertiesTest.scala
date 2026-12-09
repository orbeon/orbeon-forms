/**
 * Copyright (C) 2008 Orbeon, Inc.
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

import cats.data.NonEmptyList
import org.orbeon.dom.{Namespace, QName}
import org.orbeon.msv.verifier.jarv.TheFactoryImpl
import org.orbeon.oxf.common.ValidationException
import org.orbeon.oxf.externalcontext.{Credentials, ExternalContext, RequestAdapter, UserAndGroup}
import org.orbeon.oxf.http.Headers
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.properties.{CombinedPropertyStore, PropertyLoader, PropertySet, PropertyStore}
import org.orbeon.oxf.resources.URLFactory
import org.orbeon.oxf.xml.ParserConfiguration
import org.orbeon.oxf.xml.XMLConstants.XS_STRING_QNAME
import org.orbeon.oxf.xml.XMLParsing
import org.orbeon.oxf.xml.dom.IOSupport
import org.orbeon.properties.api
import org.orbeon.properties.api.*
import org.orbeon.saxon.function.{PropertiesStartsWith, Property as SaxonProperty}
import org.scalatest.funspec.AnyFunSpecLike
import org.xml.sax.{ErrorHandler, InputSource, SAXParseException}

import java.io.StringReader
import java.{util, util as ju}
import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.chaining.scalaUtilChainingOps


object PropertiesTest {

  private val PropertiesXmlString =
    """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
      |    <property as="xs:string"  name="test.orbeon.builder.form"  value="value0"/>
      |    <property as="xs:string"  name="test.*.builder.form"       value="value1"/>
      |    <property as="xs:string"  name="test.orbeon.*.form"        value="value2"/>
      |    <property as="xs:string"  name="test.*.*.form"             value="value3"/>
      |    <property as="xs:string"  name="test.orbeon.builder.*"     value="value4"/>
      |    <property as="xs:string"  name="test.*.builder.*"          value="value5"/>
      |    <property as="xs:string"  name="test.orbeon.*.*"           value="value6"/>
      |    <property as="xs:string"  name="test.*.*.*"                value="value7"/>
      |</properties>""".stripMargin

  def newProperties: PropertyStore =
    PropertyStore.parse(IOSupport.readOrbeonDom(PropertiesXmlString), "")
}

class PropertiesTest extends AnyFunSpecLike with ResourceManagerSupport {

  describe("Wildcard matching") {

    val expected =
      List(
        "test.orbeon.builder.form" -> "value0",
        "test.foo.builder.form"    -> "value1",
        "test.orbeon.foo.form"     -> "value2",
        "test.foo.bar.form"        -> "value3",
        "test.orbeon.builder.foo"  -> "value4",
        "test.foo.builder.bar"     -> "value5",
        "test.orbeon.foo.bar"      -> "value6",
        "test.foo.bar.bat"         -> "value7",
      )

    val propertySet = PropertiesTest.newProperties.globalPropertySet

    for ((name, value) <- expected)
      it(s"must match property `$name` with value `$value`") {
        assert(propertySet.getNonBlankString(name).contains(value))
      }
  }

  describe("Exact matching") {

    val expected =
      List(
        "test.orbeon.builder.form" -> "value0",
        "test.*.builder.form"      -> "value1",
        "test.orbeon.*.form"       -> "value2",
        "test.*.*.form"            -> "value3",
        "test.orbeon.builder.*"    -> "value4",
        "test.*.builder.*"         -> "value5",
        "test.orbeon.*.*"          -> "value6",
        "test.*.*.*"               -> "value7",
      )

    val propertySet = PropertiesTest.newProperties.globalPropertySet

    for ((name, value) <- expected)
      it(s"must match property `$name` with value `$value`") {
        assert(propertySet.getNonBlankString(name).contains(value))
      }
  }

  describe("Properties starting with a prefix") {

    val expected =
      List(
        ("test.orbeon",   true)  -> Set("test.orbeon.builder.form", "test.orbeon.builder.*", "test.orbeon.*.form", "test.orbeon.*.*", "test.*.builder.form", "test.*.builder.*", "test.*.*.form", "test.*.*.*"),
        ("test.orbeon",   false) -> Set("test.orbeon.builder.form", "test.orbeon.builder.*", "test.orbeon.*.form", "test.orbeon.*.*"),
        ("test.orbeon.*", true)  -> Set("test.orbeon.builder.form", "test.orbeon.builder.*", "test.orbeon.*.form", "test.orbeon.*.*", "test.*.builder.form", "test.*.builder.*", "test.*.*.form", "test.*.*.*"),
        ("test.orbeon.*", false) -> Set("test.orbeon.builder.form", "test.orbeon.builder.*", "test.orbeon.*.form", "test.orbeon.*.*"),
      )

    val propertySet = PropertiesTest.newProperties.globalPropertySet

    for (((name, wildcards), value) <- expected)
      it(s"must find properties starting with `$name` with wildcards = `$wildcards`") {
        assert(propertySet.propertiesStartsWith(name, matchWildcards = wildcards).toSet == value)
      }
  }

  describe("Properties matching") {

    val propertySetWithXx =
      PropertySet.forTests(
        List(
          PropertyParams(Map.empty, "x.x", XS_STRING_QNAME,  "00"),
          PropertyParams(Map.empty, "x.*", XS_STRING_QNAME,  "01"),
          PropertyParams(Map.empty, "*.x", XS_STRING_QNAME,  "10"),
          PropertyParams(Map.empty, "*.*", XS_STRING_QNAME,  "11"),
        )
      )

    val propertySetWithAb =
      PropertySet.forTests(
        List(
          PropertyParams(Map.empty, "a.b.form", XS_STRING_QNAME,  "v1"),
          PropertyParams(Map.empty, "d.*.form", XS_STRING_QNAME,  "v2"),
          PropertyParams(Map.empty, "*.*.*",    XS_STRING_QNAME,  "v3"),
        )
      )

    val expected =
      List(
        (propertySetWithXx, "x.x",      Set("00")),
        (propertySetWithXx, "x.*",      Set("00", "01")),
        (propertySetWithXx, "*.x",      Set("00", "01", "10")),
        (propertySetWithXx, "*.*",      Set("00", "01", "10", "11")),

        (propertySetWithXx, "y.y",      Set("11")),
        (propertySetWithXx, "y.*",      Set("10", "11")),
        (propertySetWithXx, "*.y",      Set("01", "11")),
        (propertySetWithXx, "x.y",      Set("01")),
        (propertySetWithXx, "y.x",      Set("10")),

        (propertySetWithAb, "a.b.form", Set("v1")),
        (propertySetWithAb, "a.b.data", Set("v3")),
        (propertySetWithAb, "a.*.form", Set("v1", "v3")),
        (propertySetWithAb, "d.*.form", Set("v2")),
        (propertySetWithAb, "c.*.form", Set("v3")),
      )

    for ((propertySet, name, value) <- expected)
      it(s"must find properties matching with `$name`") {
        assert(propertySet.propertiesMatching(name).map(_.stringValue).toSet == value)
      }
  }

  describe("Combined properties") {

    val PropertiesXmlString1 =
      """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
        |    <property as="xs:string"  name="a.b.c"  value="a.b.c.1"/>
        |    <property as="xs:string"  name="a.b.d"  value="a.b.d.1"/>
        |    <property as="xs:string"  name="a.b.*"  value="a.b.*.1"/>
        |</properties>""".stripMargin

    val PropertiesXmlString2 =
      """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
        |    <property as="xs:string"  name="a.b.c"   value="a.b.c.2"/>
        |    <property as="xs:string"  name="a.b.*"   value="a.b.*.2"/>
        |    <property as="xs:string"  name="a.b.f"   value="a.b.f.2"/>
        |    <property as="xs:string"  name="a.b.f.g" value="a.b.f.g.2"/>
        |</properties>""".stripMargin

    def newProperties(propertiesXmlString: String): PropertyStore =
      PropertyStore.parse(IOSupport.readOrbeonDom(propertiesXmlString), "")

    val resultingPropertySet: PropertySet =
      CombinedPropertyStore.combine(NonEmptyList.fromListUnsafe(
        List(
          Some(newProperties(PropertiesXmlString1)),
          Some(newProperties(PropertiesXmlString2)),
        )
      )).get.globalPropertySet

    it("must combine properties from multiple sources") {
      assert(resultingPropertySet.getNonBlankString("a.b.c").contains("a.b.c.2"))
      assert(resultingPropertySet.getNonBlankString("a.b.d").contains("a.b.d.1"))
      assert(resultingPropertySet.getNonBlankString("a.b.e").contains("a.b.*.2"))

      assert(resultingPropertySet.propertiesStartsWith("a.b", matchWildcards = false) == List(
        "a.b.c",
        "a.b.d",
        "a.b.*",
//        "a.b.f", // apparently we make assumptions about whether we return the shorter prefix here!
        "a.b.f.g",
      ))
    }
  }

  describe("Property providers") {

    it("must load properties preferentially from the custom provider, then from the default provider") {

      PropertyLoader.initialize()
      val ps = PropertyLoader.getPropertyStore(requestOpt = None)

      assert(ps.globalPropertySet.getNonBlankString("a.b.c").contains("a.b.c.2"))
      assert(ps.globalPropertySet.getNonBlankString("a.b.d").contains("a.b.d.1"))
      assert(ps.globalPropertySet.getNonBlankString("a.b.f").contains("a.b.f.2"))
      assert(ps.globalPropertySet.getNonBlankString("a.b.f.g").contains("a.b.f.g.2"))
    }

    it("must load properties from the custom provider based on the user credentials") {

      PropertyLoader.initialize()

      def newRequest(username: String, propertySuffix: String): ExternalContext.Request =
        new RequestAdapter {
          override def credentials: Option[Credentials] = Some(Credentials(UserAndGroup(username, None), Nil, Nil))
          override def getAttributesMap: ju.Map[ETag, AnyRef] = mutable.HashMap.empty.asJava
          override def getHeaderValuesMap: util.Map[ETag, Array[ETag]] = Map("Test-Property-Suffix" -> Array(propertySuffix)).asJava
        }

      def assertForUsername(username: String, propertySuffix: String): Unit = {
        val ps = PropertyLoader.getPropertyStore(requestOpt = Some(newRequest(username, propertySuffix)))
        assert(ps.globalPropertySet.getNonBlankString("a.b.c").contains(s"a.b.c.$propertySuffix"))
        assert(ps.globalPropertySet.getNonBlankString("a.b.d").contains("a.b.d.1"))
        assert(ps.globalPropertySet.getNonBlankString("a.b.f").contains(s"a.b.f.$propertySuffix"))
        assert(ps.globalPropertySet.getNonBlankString("a.b.f.g").contains(s"a.b.f.g.$propertySuffix"))
      }

      // The property suffix is passed as a header, and when new properties are returned they include it. Subsequent
      // calls return cached properties until the ETag expires.
      for (_ <- 1 to 2) {
        assertForUsername("alice", "alice")
        assertForUsername("bob", "bob")
      }

      // Wait for ETag to expire
      Thread.sleep(1100L)

      // We now pass a new suffix and properties should be fetched again, creating new values.
      for (_ <- 1 to 2) {
        assertForUsername("alice", "alice:new")
        assertForUsername("bob", "bob:new")
      }
    }
  }

  describe("Profiles") {

    val ProfilesXmlString =
      """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
        |    <property as="xs:string" name="oxf.fr.detail.buttons.*.*"                                                value="default-buttons"/>
        |    <property as="xs:string" name="oxf.fr.detail.buttons.*.*"                profiles="profile1"             value="profile1-buttons"/>
        |    <property as="xs:string" name="oxf.fr.detail.buttons.*.*"                profiles="profile2  profile3"   value="multi-profile-buttons"/>
        |    <property as="xs:string" name="oxf.fr.detail.buttons.my-app.*"           profiles="profile1"             value="my-app-profile1-buttons"/>
        |    <property as="xs:string" name="oxf.fr.detail.buttons.my-app.my-form"     profiles="profile1"             value="custom-profile1-buttons"/>
        |    <property as="xs:string" name="oxf.fr.detail.buttons.other-app.*"        profiles="profile1"             value="other-app-profile1-buttons"/>
        |    <property as="xs:string" name="oxf.fr.detail.buttons.other-app.my-form"                                  value="exact-default-buttons"/>
        |    <property as="xs:string" name="test.profile.only"                        profiles="special"              value="special-val"/>
        |    <property as="xs:string" name="test.empty.profiles"                      profiles=""                     value="empty-profiles-val"/>
        |</properties>""".stripMargin

    def newPropertyStore(xml: String): PropertyStore =
      PropertyStore.parse(IOSupport.readOrbeonDom(xml), "")

    val propertySet = newPropertyStore(ProfilesXmlString).globalPropertySet

    it("must extract all profile names") {
      assert(propertySet.allProfiles == Set("profile1", "profile2", "profile3", "special"))
    }

    it("must parse property definitions with getProfiles") {
      val elem = IOSupport.readOrbeonDom(ProfilesXmlString)
      val defs = PropertyStore.parseToPropertyDefinitions(elem).asScala.toList
      val p1Def = defs.find(d => d.getName == "oxf.fr.detail.buttons.*.*" && d.getValue == "profile1-buttons")
      assert(p1Def.isDefined)
      assert(p1Def.get.getProfiles.asScala.toList == List("profile1"))

      val multiDef = defs.find(_.getValue == "multi-profile-buttons")
      assert(multiDef.isDefined)
      assert(multiDef.get.getProfiles.asScala.toSet == Set("profile2", "profile3"))

      val defaultDef = defs.find(_.getValue == "default-buttons")
      assert(defaultDef.isDefined)
      assert(defaultDef.get.getProfiles.asScala.isEmpty)
    }

    describe("Resolution without profile") {
      it("must resolve default wildcard property when no profile is given") {
        assert(propertySet.getNonBlankString("oxf.fr.detail.buttons.foo.bar").contains("default-buttons"))
      }

      it("must fall back to default wildcard when specific app has only profile properties") {
        assert(propertySet.getNonBlankString("oxf.fr.detail.buttons.my-app.bar").contains("default-buttons"))
      }

      it("must resolve exact property without profile") {
        assert(propertySet.getNonBlankString("oxf.fr.detail.buttons.other-app.my-form").contains("exact-default-buttons"))
      }

      it("must return None for a property that only has profile-specific definitions") {
        assert(propertySet.getNonBlankString("test.profile.only").isEmpty)
      }

      it("must treat empty profiles attribute as default property") {
        assert(propertySet.getNonBlankString("test.empty.profiles").contains("empty-profiles-val"))
      }
    }

    describe("Resolution with profile") {
      it("must resolve profile-specific wildcard property") {
        assert(propertySet.getNonBlankString("oxf.fr.detail.buttons.foo.bar", Some("profile1")).contains("profile1-buttons"))
      }

      it("must resolve app-level profile property over wildcard profile property") {
        assert(propertySet.getNonBlankString("oxf.fr.detail.buttons.my-app.bar", Some("profile1")).contains("my-app-profile1-buttons"))
      }

      it("must resolve form-level profile property over app-level profile property") {
        assert(propertySet.getNonBlankString("oxf.fr.detail.buttons.my-app.my-form", Some("profile1")).contains("custom-profile1-buttons"))
      }

      it("must resolve multi-profile property for each specified profile") {
        assert(propertySet.getNonBlankString("oxf.fr.detail.buttons.foo.bar", Some("profile2")).contains("multi-profile-buttons"))
        assert(propertySet.getNonBlankString("oxf.fr.detail.buttons.foo.bar", Some("profile3")).contains("multi-profile-buttons"))
      }

      it("must fall back to default property when profile does not match") {
        assert(propertySet.getNonBlankString("oxf.fr.detail.buttons.foo.bar", Some("unknown-profile")).contains("default-buttons"))
      }

      it("must resolve property defined only for a profile") {
        assert(propertySet.getNonBlankString("test.profile.only", Some("special")).contains("special-val"))
        assert(propertySet.getNonBlankString("test.profile.only", Some("other")).isEmpty)
      }

      it("must prefer exact property name over wildcard with profile") {
        // Currently, this wins over `oxf.fr.detail.buttons.other-app.*`/`profile1`. We could go the other way, and
        // give the profile a higher priority compared to a wildcard. In normal use, we should avoid creating properties
        // which are ambiguous in this way.
        assert(propertySet.getNonBlankString("oxf.fr.detail.buttons.other-app.my-form", Some("profile1")).contains("exact-default-buttons"))
      }
    }

    describe("propertiesMatching with profile") {
      it("must return profile property when matching") {
        val matchesDefault = propertySet.propertiesMatching("oxf.fr.detail.buttons.foo.bar", None)
        assert(matchesDefault.map(_.stringValue).toSet == Set("default-buttons"))

        val matchesProfile1 = propertySet.propertiesMatching("oxf.fr.detail.buttons.foo.bar", Some("profile1"))
        assert(matchesProfile1.map(_.stringValue).toSet == Set("profile1-buttons"))

        val matchesProfile2 = propertySet.propertiesMatching("oxf.fr.detail.buttons.foo.bar", Some("profile2"))
        assert(matchesProfile2.map(_.stringValue).toSet == Set("multi-profile-buttons"))
      }
    }

    describe("Combined property stores with profiles") {
      val xml1 =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |    <property as="xs:string" name="btn" value="btn-default-1"/>
          |    <property as="xs:string" name="btn" profiles="p1" value="btn-p1-1"/>
          |    <property as="xs:string" name="btn" profiles="p2" value="btn-p2-1"/>
          |</properties>""".stripMargin

      val xml2 =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |    <property as="xs:string" name="btn" value="btn-default-2"/>
          |    <property as="xs:string" name="btn" profiles="p1" value="btn-p1-2"/>
          |</properties>""".stripMargin

      val combined = CombinedPropertyStore.combine(NonEmptyList.of(
        Some(newPropertyStore(xml1)),
        Some(newPropertyStore(xml2)),
      )).get.globalPropertySet

      it("must combine profiles from multiple stores") {
        assert(combined.allProfiles == Set("p1", "p2"))
      }

      it("must let later store override default and matching profile") {
        assert(combined.getNonBlankString("btn").contains("btn-default-2"))
        assert(combined.getNonBlankString("btn", Some("p1")).contains("btn-p1-2"))
      }

      it("must fall back to earlier store profile when not overridden") {
        assert(combined.getNonBlankString("btn", Some("p2")).contains("btn-p2-1"))
      }

      it("must fall back to later store default when profile not found anywhere") {
        assert(combined.getNonBlankString("btn", Some("unknown")).contains("btn-default-2"))
      }
    }
  }

  describe("Sensitive and predicate property filtering") {

    it("must detect sensitive properties") {
      val sensitive = List(
        "oxf.crypto.password",
        "oxf.xforms.password",
        "oxf.fr.credential.token",
        "oxf.fr.api-key",
        "oxf.fr.s3.accesskey",
        "oxf.fr.s3.secretaccesskey",
        "oxf.fr.private-key"
      )
      for (name <- sensitive)
        assert(PropertySet.isSensitivePropertyName(name), s"expected `$name` to be sensitive")

      assert(! PropertySet.isSensitivePropertyName("oxf.xforms.format.output.date"))
    }

    it("must filter PropertySet.propertyParams") {
      val ps =
        PropertySet.forTests(
          List(
            PropertyParams(Map.empty, "oxf.crypto.password",           XS_STRING_QNAME, "secret"),
            PropertyParams(Map.empty, "oxf.xforms.format.output.date", XS_STRING_QNAME, "[M]/[D]/[Y]"),
            PropertyParams(Map.empty, "oxf.fr.detail.buttons.*.*",     XS_STRING_QNAME, "save")
          )
        )

      assert(
        ps.propertyParams.map(_.name).toSet ==
          Set(
            "oxf.xforms.format.output.date",
            "oxf.fr.detail.buttons.*.*"
          )
      )

      assert(
        ps.propertyParams(_.startsWith("oxf.xforms.")).map(_.name).toSet ==
          Set("oxf.xforms.format.output.date")
      )
    }
  }

  describe("Qualified-name property matching (#7977)") {

    val nsFr  = "http://orbeon.org/oxf/xml/form-runner"
    val nsFoo = "http://example.com/foo"

    val propSet =
      PropertySet.forTests(
        List(
          PropertyParams(Map("fr" -> nsFr),   "oxf.fr.resource.*.*.en.xbl.fr:test-comp.alert",        XS_STRING_QNAME, "Wildcard alert"),
          PropertyParams(Map("fr" -> nsFr),   "oxf.fr.resource.acme.order.en.xbl.fr:test-comp.alert", XS_STRING_QNAME, "Specific alert"),
          PropertyParams(Map("foo" -> nsFoo), "oxf.fr.resource.*.*.en.xbl.foo:other-comp.alert",      XS_STRING_QNAME, "Foo alert"),
        )
      )

    it("must match exact property with same prefix and URI") {
      val result = propSet.getNonBlankString(
        "oxf.fr.resource.acme.order.en.xbl.fr:test-comp.alert",
        profileOpt = None,
        namespaces = Map("fr" -> nsFr)
      )
      assert(result.contains("Specific alert"))
    }

    it("must match exact property with different prefix but same URI") {
      val result = propSet.getNonBlankString(
        "oxf.fr.resource.acme.order.en.xbl.custom:test-comp.alert",
        profileOpt = None,
        namespaces = Map("custom" -> nsFr)
      )
      assert(result.contains("Specific alert"))
    }

    it("must match wildcard property with different prefix but same URI") {
      val result = propSet.getNonBlankString(
        "oxf.fr.resource.foo.bar.en.xbl.custom:test-comp.alert",
        profileOpt = None,
        namespaces = Map("custom" -> nsFr)
      )
      assert(result.contains("Wildcard alert"))
    }

    it("must NOT match property if namespace URI is different even if prefix and local name match") {
      val result = propSet.getNonBlankString(
        "oxf.fr.resource.acme.order.en.xbl.fr:test-comp.alert",
        profileOpt = None,
        namespaces = Map("fr" -> "http://wrong.org/ns")
      )
      assert(result.isEmpty)
    }

    it("must NOT match property if local name is different") {
      val result = propSet.getNonBlankString(
        "oxf.fr.resource.acme.order.en.xbl.fr:other-comp.alert",
        profileOpt = None,
        namespaces = Map("fr" -> nsFr)
      )
      assert(result.isEmpty)
    }

    it("must match with propertiesMatching using different prefix") {
      val matches = propSet.propertiesMatching(
        "oxf.fr.resource.acme.order.en.xbl.custom:test-comp.alert",
        profileOpt = None,
        namespaces = Map("custom" -> nsFr)
      )
      assert(matches.map(_.stringValue) == List("Specific alert"))
    }
  }

  describe("Encrypted properties and foreign extension attributes (#2745)") {

    val frNs          = Namespace("fr", "http://orbeon.org/oxf/xml/form-runner")
    val customNs      = Namespace("ext", "http://example.org/ext")
    val secretAccessQ = QName("secret-access", frNs)
    val allowedUrlsQ  = QName("secret-allowed-urls", frNs)
    val customTagQ    = QName("tag", customNs)

    def validateAgainstPropertiesRng(xmlString: String): Boolean = {
      val parserFactory   = XMLParsing.getSAXParserFactory(ParserConfiguration.Plain)
      val verifierFactory = new TheFactoryImpl(parserFactory)
      val schemaUrl       = URLFactory.createURL("oxf:/org/orbeon/oxf/properties/properties.rng")
      val schemaIs        = new InputSource(schemaUrl.openStream())
      schemaIs.setSystemId(schemaUrl.toString)
      val schema          = verifierFactory.compileSchema(schemaIs)
      val verifier        = schema.newVerifier()
      var hasErrors       = false
      verifier.setErrorHandler(new ErrorHandler {
        def warning(e: SAXParseException): Unit    = ()
        def error(e: SAXParseException): Unit      = { hasErrors = true }
        def fatalError(e: SAXParseException): Unit = { hasErrors = true }
      })
      verifier.verify(new InputSource(new StringReader(xmlString))) && ! hasErrors
    }

    it("must validate @encrypted and foreign attributes in properties.rng and reject invalid attributes") {
      val validXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          |    <property
          |        as="xs:string"
          |        name="oxf.fr.secret.crm-token.hr.*"
          |        profiles="prod"
          |        encrypted="true"
          |        xml:base="oxf:/config/properties-local.xml"
          |        fr:secret-access="service"
          |        fr:secret-allowed-urls="https://api.crm.acme.com/"
          |        value="v1:local:a1b2c3d4:payload"/>
          |    <property as="xs:integer" name="oxf.fr.summary.page-size.*.*" fr:note="custom" value="25"/>
          |</properties>""".stripMargin
      assert(validateAgainstPropertiesRng(validXml))

      val encryptedOnIntegerXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |    <property as="xs:integer" name="bad.int" encrypted="true" value="42"/>
          |</properties>""".stripMargin
      assert(! validateAgainstPropertiesRng(encryptedOnIntegerXml))

      val unprefixedUnknownAttrXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |    <property as="xs:string" name="bad.attr" secret-access="service" value="foo"/>
          |</properties>""".stripMargin
      assert(! validateAgainstPropertiesRng(unprefixedUnknownAttrXml))
    }

    it("must parse @encrypted and foreign extensionAttributes while ignoring xml:* attributes") {
      val xml =
        """<properties
          |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
          |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          |    xmlns:ext="http://example.org/ext">
          |    <property
          |        as="xs:string"
          |        name="oxf.fr.secret.crm-token.hr.*"
          |        encrypted="true"
          |        xml:base="oxf:/included.xml"
          |        xml:lang="en"
          |        fr:secret-access="service"
          |        fr:secret-allowed-urls="https://api.crm.acme.com/ https://auth.crm.acme.com/"
          |        ext:tag="crm"
          |        value="unwrapped-secret"/>
          |    <property as="xs:string" name="plain.prop" value="hello"/>
          |</properties>""".stripMargin

      val doc = IOSupport.readOrbeonDom(xml)

      // 1. Direct `PropertyStore.parse`
      val parsedPs   = PropertyStore.parse(doc, "etag1").globalPropertySet
      val parsedProp = parsedPs.getPropertyOpt("oxf.fr.secret.crm-token.hr.onboarding").get
      assert(parsedProp.encrypted)
      assert(parsedProp.extensionAttributes == Map(
        secretAccessQ -> "service",
        allowedUrlsQ  -> "https://api.crm.acme.com/ https://auth.crm.acme.com/",
        customTagQ    -> "crm"
      ))
      val plainProp = parsedPs.getPropertyOpt("plain.prop").get
      assert(! plainProp.encrypted)
      assert(plainProp.extensionAttributes.isEmpty)

      // 2. Round-trip through `PropertyDefinition` SPI (`parseToPropertyDefinitions` -> `fromPropertyDefinitions`)
      val defs       = PropertyStore.parseToPropertyDefinitions(doc)
      val spiPs      = PropertyStore.fromPropertyDefinitions(defs.asScala, "etag2").globalPropertySet
      val spiProp    = spiPs.getPropertyOpt("oxf.fr.secret.crm-token.hr.onboarding").get
      assert(spiProp.encrypted)
      assert(spiProp.extensionAttributes == parsedProp.extensionAttributes)

      // 3. Reject `@encrypted="true"` on non-string and invalid boolean values
      intercept[ValidationException] {
        PropertyStore.parse(
          IOSupport.readOrbeonDom(
            """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
              |    <property as="xs:integer" name="bad.int" encrypted="true" value="10"/>
              |</properties>""".stripMargin
          ),
          ""
        )
      }
      intercept[ValidationException] {
        PropertyStore.parseToPropertyDefinitions(
          IOSupport.readOrbeonDom(
            """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
              |    <property as="xs:string" name="bad.bool" encrypted="yes" value="abc"/>
              |</properties>""".stripMargin
          )
        )
      }
    }

    it("must resolve value and extensionAttributes atomically across wildcards and CombinedPropertyStore") {
      val baseXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          |    <property
          |        as="xs:string"
          |        name="oxf.fr.secret.crm-token.*.*"
          |        encrypted="true"
          |        fr:secret-access="service"
          |        fr:secret-allowed-urls="https://global.crm.acme.com/"
          |        value="global-token"/>
          |</properties>""".stripMargin

      val overrideXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          |    <property
          |        as="xs:string"
          |        name="oxf.fr.secret.crm-token.hr.onboarding"
          |        encrypted="true"
          |        fr:secret-access="xpath"
          |        value="hr-onboarding-token"/>
          |</properties>""".stripMargin

      val combined =
        CombinedPropertyStore.combine(
          NonEmptyList.of(
            Some(PropertyStore.parse(IOSupport.readOrbeonDom(baseXml), "e1")),
            Some(PropertyStore.parse(IOSupport.readOrbeonDom(overrideXml), "e2"))
          )
        ).get.globalPropertySet

      val specificProp = combined.getPropertyOpt("oxf.fr.secret.crm-token.hr.onboarding").get
      assert(specificProp.stringValue == "hr-onboarding-token")
      assert(specificProp.extensionAttributes == Map(secretAccessQ -> "xpath"))
      assert(! specificProp.extensionAttributes.contains(allowedUrlsQ))

      val fallbackProp = combined.getPropertyOpt("oxf.fr.secret.crm-token.sales.quote").get
      assert(fallbackProp.stringValue == "global-token")
      assert(fallbackProp.extensionAttributes == Map(
        secretAccessQ -> "service",
        allowedUrlsQ  -> "https://global.crm.acme.com/"
      ))
    }

    it("must treat encrypted properties as sensitive in propertyParams, allPropertiesAsJson, and xxf:property / xxf:properties-starts-with") {
      val ps =
        PropertySet.forTests(
          List(
            PropertyParams(Map.empty, "custom.integration.token.*", XS_STRING_QNAME, "top-secret-token", encrypted = true),
            PropertyParams(Map.empty, "custom.integration.public",  XS_STRING_QNAME, "public-endpoint",  encrypted = false),
            PropertyParams(Map.empty, "custom.profiled.token",      XS_STRING_QNAME, "dev-value",        profiles = Nil,          encrypted = false),
            PropertyParams(Map.empty, "custom.profiled.token",      XS_STRING_QNAME, "prod-secret",      profiles = List("prod"), encrypted = true)
          )
        )

      assert(ps.isSensitiveProperty("custom.integration.token.*"))
      assert(ps.isSensitiveProperty("custom.integration.token.hr"))
      assert(ps.isSensitiveProperty("custom.profiled.token"))
      assert(! ps.isSensitiveProperty("custom.integration.public"))

      assert(
        ps.propertyParams.map(p => (p.name, p.profiles, p.stringValue)).toList ==
          List(
            ("custom.integration.public", Nil, "public-endpoint"),
            ("custom.profiled.token",     Nil, "dev-value")
          )
      )

      val json = ps.allPropertiesAsJson
      assert(! json.contains("top-secret-token"))
      assert(! json.contains("prod-secret"))
      assert(! json.contains("dev-value"))
      assert(json.contains(Headers.PasswordPlaceholder))
      assert(json.contains("public-endpoint"))

      PropertyLoader.initialize()
      DynamicTestPropertyProvider.withDefinitionOverrides(
        DynamicTestPropertyProvider.PropertyDef(
          getName     = "custom.dynamic.token.*",
          getValue    = "wrapped-secret-value",
          getType     = "string",
          isEncrypted = true
        ),
        DynamicTestPropertyProvider.PropertyDef(
          getName     = "custom.dynamic.public",
          getValue    = "visible-value",
          getType     = "string",
          isEncrypted = false
        )
      ) {
        assert(SaxonProperty.propertyAsString("custom.dynamic.public", None).contains("visible-value"))
        assert(SaxonProperty.propertyAsString("custom.dynamic.token.*", None).isEmpty)
        assert(SaxonProperty.propertyAsString("custom.dynamic.token.hr", None).isEmpty)

        val names = PropertiesStartsWith.propertiesStartsWith("custom.dynamic").map(_.getStringValue).toSet
        assert(names == Set("custom.dynamic.public"))
      }
    }
  }
}

class TestPropertyProvider extends api.PropertyProvider {

  case class ConcretePropertyDefinition(
    getName      : String,
    getValue     : String,
    getType      : String,
    getNamespaces: ju.Map[String, String] = ju.Collections.emptyMap[String, String](),
    getCategory  : ju.Optional[String]    = ju.Optional.empty(),
    getProfiles  : ju.Collection[String]  = ju.Collections.emptyList[String]()
  ) extends api.PropertyDefinition

  private val KeyPrefix  = "test-provider-key"
  private val KeyRegex   = s"""$KeyPrefix:(.+)""".r

  private val ETagPrefix = "test-etag"
  private val ETagRegex  = s"""$ETagPrefix:(.+):(.+)""".r

  private val DelayMs    = 1000L

  override def getCacheKey(
    request    : ju.Optional[api.Request],
    credentials: ju.Optional[api.Credentials],
    session    : ju.Optional[api.Session],
    extension  : ju.Map[String, Any],
  ): ju.Optional[String] =
    credentials.toScala match {
      case Some(creds) => ju.Optional.of(s"$KeyPrefix:${creds.getUsername}")
      case _           => ju.Optional.of(KeyPrefix)
    }

  def getPropertiesIfNeeded(
    cacheKey   : ju.Optional[api.CacheKey],
    eTag       : ju.Optional[api.ETag],
    request    : ju.Optional[api.Request],
    credentials: ju.Optional[api.Credentials],
    session    : ju.Optional[api.Session],
    extension  : ju.Map[String, Any],
  ): ju.Optional[api.PropertyDefinitionsWithETag] =
    cacheKey.toScala match {
      case Some(KeyPrefix) =>
        if (eTag.toScala.contains(ETagPrefix))
          ju.Optional.empty()
        else
          ju.Optional.of(
            new PropertyDefinitionsWithETag {
              val getProperties: PropertyDefinitions = propertyDefinitions("2").asJavaCollection
              val getETag: ETag = ETagPrefix
            }
          )
      case Some(KeyRegex(username)) =>
        val currentTime = System.currentTimeMillis()
        eTag.toScala match {
          case Some(ETagRegex(eTagUsername, eTagLastModified)) if eTagUsername == username && eTagLastModified.toLong + DelayMs >= currentTime =>
            ju.Optional.empty()
          case _ =>
            ju.Optional.of(
              new PropertyDefinitionsWithETag {
                val getProperties: PropertyDefinitions =
                  propertyDefinitions(
                    request
                      .toScala
                      .flatMap(
                        _.getHeaders
                          .asScala
                          .get("Test-Property-Suffix")
                          .flatMap(_.asScala.headOption)
                      )
                      .getOrElse("")
                  ).asJavaCollection
                val getETag: ETag =
                  s"$ETagPrefix:$username:$currentTime"
              }
            )
        }
      case _ =>
        ju.Optional.empty()
    }

  def propertyDefinitions(suffix: String): Iterable[PropertyDefinition] =
    List(
      ConcretePropertyDefinition(
        getName       = "a.b.c",
        getValue      = s"a.b.c.$suffix",
        getType       = "string",
      ),
      ConcretePropertyDefinition(
        getName       = "a.b.*",
        getValue      = s"a.b.*.$suffix",
        getType       = "string",
      ),
      ConcretePropertyDefinition(
        getName       = "a.b.f",
        getValue      = s"a.b.f.$suffix",
        getType       = "string",
      ),
      ConcretePropertyDefinition(
        getName       = "a.b.f.g",
        getValue      = s"a.b.f.g.$suffix",
        getType       = "string",
      ),
    )
}