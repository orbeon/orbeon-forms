/**
 * Copyright (C) 2015 Orbeon, Inc.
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
package org.orbeon.oxf.xforms.xbl

import org.orbeon.dom.Document
import org.orbeon.oxf.properties.{CombinedPropertySet, CombinedPropertyStore, Property, PropertySet, PropertyStore}
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.util.IndentedLogger
import org.orbeon.oxf.xforms.state.XFormsStateManager
import org.orbeon.oxf.xml.dom.Converter.*
import org.scalatest.funspec.AnyFunSpecLike
import org.xml.sax.helpers.AttributesImpl

import scala.collection.mutable


class BindingLoaderTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike {

  def newPropertySet = {
    val properties =
      <properties xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
        <property as="xs:string"  name="oxf.xforms.xbl.mapping.orbeon">
          http://orbeon.org/oxf/xml/form-runner
        </property>
        <property as="xs:string"  name="oxf.xforms.xbl.library">
          fr:foo fr:bar
        </property>
        <property as="xs:string"  name="oxf.xforms.resources.baseline">
          fr:bar fr:baz
        </property>
        <property as="xs:string"  name="oxf.xforms.assets.baseline">
          {{
            "css": [],
            "js": [],
            "xbl": []
          }}
        </property>
      </properties>.toDocument

    PropertyStore.parse(properties, "").globalPropertySet
  }

  class TestBindingLoader extends BindingLoader {

    var propertySet = newPropertySet

    val FooXBL =
      <xbl:xbl xmlns:xbl="http://www.w3.org/ns/xbl" xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
        <xbl:script src="/xbl/orbeon/foo/foo.js"/>
        <xbl:binding id="fr-foo" element="fr|foo, [appearance ~= foo]">
          <xbl:resources>
            <xbl:style src="/xbl/orbeon/foo/foo.css"/>
          </xbl:resources>
          <xbl:template/>
        </xbl:binding>
      </xbl:xbl>.toDocument

    val BarXBL =
        <xbl:xbl xmlns:xbl="http://www.w3.org/ns/xbl" xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
        <xbl:script src="/xbl/orbeon/bar/bar.js"/>
        <xbl:binding id="fr-bar" element="fr|bar, fr|bar[appearance ~= bar]">
          <xbl:resources>
            <xbl:style src="/xbl/orbeon/bar/bar.css"/>
          </xbl:resources>
          <xbl:template/>
        </xbl:binding>
      </xbl:xbl>.toDocument

    val BazXBL =
      <xbl:xbl xmlns:xbl="http://www.w3.org/ns/xbl" xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
        <xbl:script src="/xbl/orbeon/baz/baz.js"/>
        <xbl:binding id="fr-baz" element="fr|baz, fr|toto[mediatype = 'text/html']">
          <xbl:resources>
            <xbl:style src="/xbl/orbeon/baz/baz.css"/>
          </xbl:resources>
          <xbl:template/>
        </xbl:binding>
      </xbl:xbl>.toDocument

    val GagaXBL: Document =
      <xbl:xbl xmlns:xbl="http://www.w3.org/ns/xbl" xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
        <xbl:script src="/xbl/orbeon/gaga/gaga.js"/>
        <xbl:binding id="fr-gaga" element="fr|gaga">
          <xbl:resources>
            <xbl:style src="/xbl/orbeon/gaga/gaga.css"/>
          </xbl:resources>
          <xbl:template/>
        </xbl:binding>
      </xbl:xbl>.toDocument

    val Docs = Map(
      "/xbl/orbeon/foo/foo.xbl"   -> FooXBL,
      "/xbl/orbeon/bar/bar.xbl"   -> BarXBL,
      "/xbl/orbeon/baz/baz.xbl"   -> BazXBL,
      "/xbl/orbeon/gaga/gaga.xbl" -> GagaXBL
    )

    def getPropertySet = propertySet

    def lastModifiedByPath(path: String)(implicit indentedLogger: IndentedLogger) =
      lastModified

    def existsByPath(path: String)(implicit indentedLogger: IndentedLogger) = {
      existsChecked += path
      Docs.contains(path)
    }

    def contentAsOrbeonDom(path: String)(implicit indentedLogger: IndentedLogger) = {
      contentRead += path
      Docs(path)
    }

    var lastModified = 123L
    val contentRead = mutable.Set[String]()
    val existsChecked = mutable.ListBuffer[String]()
  }


  describe("Library load") {

    implicit val indentedLogger: IndentedLogger = XFormsStateManager.newIndentedLogger

    val Loader = new TestBindingLoader

    val ExpectedCheckedPaths =
      Set("foo", "bar", "baz") map (Loader.bindingPathByName("orbeon", _))

    val ExpectedScripts =
      Set("bar", "baz") map (Loader.bindingPathByName("orbeon", _)) map (_.replace(".xbl", ".js"))

    val ExpectedStyles =
      ExpectedScripts map (_.replace(".js", ".css"))

    var currentIndexOpt: Option[BindingIndex[IndexableBinding]] = None

    it("initial library load") {
      val (newIndex, checkedPaths, baseline) =
        Loader.getUpToDateLibraryAndBaseline(currentIndexOpt, checkUpToDate = true)
      currentIndexOpt = Some(newIndex)

      assert(ExpectedCheckedPaths.size == BindingIndex.distinctBindings(newIndex).size)

      assert(2 == newIndex.nameAndAttSelectors.size)
      assert(1 == newIndex.attOnlySelectors.size)
      assert(3 == newIndex.nameOnlySelectors.size)

      assert(ExpectedCheckedPaths == checkedPaths)
      assert(ExpectedScripts      == baseline.values.flatMap(_.js.map(_.assetPath(true))).toSet)
      assert(ExpectedStyles       == baseline.values.flatMap(_.css.map(_.assetPath(true))).toSet)
    }

    it("new load without touching last modification dates") {
      Loader.contentRead.clear()
      val (newIndex, _, _) =
        Loader.getUpToDateLibraryAndBaseline(currentIndexOpt, checkUpToDate = true)

      // Index object not modified
      assert(currentIndexOpt exists (_ eq newIndex))

      // Nothing read
      assert(Loader.contentRead.isEmpty)
    }

    // New load with new last modification dates
    it("new load with new last modification dates") {
      Loader.lastModified += 1
      Loader.contentRead.clear()
      val (newIndex, _, _) =
        Loader.getUpToDateLibraryAndBaseline(currentIndexOpt, checkUpToDate = true)

      // Index modified
      assert(! (currentIndexOpt exists (_ eq newIndex)))
      currentIndexOpt = Some(newIndex)

      // All bindings reloaded
      assert(ExpectedCheckedPaths.size == Loader.contentRead.size)
    }

    it("property reload forces library reload") {
      Loader.propertySet = newPropertySet
      Loader.contentRead.clear()
      val (newIndex, _, _) =
        Loader.getUpToDateLibraryAndBaseline(currentIndexOpt, checkUpToDate = true)

      // Index modified
      assert(! (currentIndexOpt exists (_ eq newIndex)))
      currentIndexOpt = Some(newIndex)

      // All bindings reloaded
      assert(ExpectedCheckedPaths.size == Loader.contentRead.size)
    }
  }

  describe("By name load") {

    implicit val indentedLogger: IndentedLogger = XFormsStateManager.newIndentedLogger

    val Loader = new TestBindingLoader

    val GagaPath = Loader.bindingPathByName("orbeon", "gaga")
    val TotoPath = Loader.bindingPathByName("orbeon", "toto")

    implicit var currentIndex: BindingIndex[IndexableBinding] = GlobalBindingIndex.Empty
    var checkedPaths: Set[String] = Set.empty

    // Initial library load
    locally {
      val (newIndex, newCheckedPaths, _) =
        Loader.getUpToDateLibraryAndBaseline(None, checkUpToDate = true)

      currentIndex = newIndex
      checkedPaths = newCheckedPaths
    }

    it("loading additional `fr:gaga` binding by name") {

      Loader.contentRead.clear()

      val bindingsCountBefore = BindingIndex.distinctBindings(currentIndex).size

      def findFrGaga() = {
        val (newIndex, newCheckedPaths, newBinding) =
          Loader.findMostSpecificBinding(
            checkedPaths = Some(checkedPaths),
            uri          = "http://orbeon.org/oxf/xml/form-runner",
            localname    = "gaga",
            atts         = new AttributesImpl
          )

        currentIndex = newIndex
        checkedPaths = newCheckedPaths

        newBinding
      }

      val newBinding = findFrGaga()

      // fr:gaga was loaded
      assert(Set(GagaPath) == Loader.contentRead)

      // One more binding
      assert(BindingIndex.distinctBindings(currentIndex).size == bindingsCountBefore + 1)
      assert(newBinding.isDefined)

      // Try again without touching last modification dates
      Loader.contentRead.clear()
      findFrGaga()
      assert(Loader.contentRead.isEmpty)

      // Try again with new last modification dates but not touching checkedPaths
      Loader.lastModified += 1
      Loader.contentRead.clear()
      findFrGaga()
      assert(Loader.contentRead.isEmpty)

      // Try again with new last modification dates but as if we hadn't ever seen the path to gaga.xbl
      Loader.contentRead.clear()
      checkedPaths -= GagaPath
      findFrGaga()
      assert(Set(GagaPath) == Loader.contentRead)

      // Binding number hasn't changed
      assert(BindingIndex.distinctBindings(currentIndex).size == bindingsCountBefore + 1)
    }

    it("missing binding") {

      Loader.existsChecked.clear()

      val (newIndex, newCheckedPaths, newBinding) =
        Loader.findMostSpecificBinding(
          checkedPaths = Some(checkedPaths),
          uri          = "http://orbeon.org/oxf/xml/form-runner",
          localname    = "toto",
          atts         = new AttributesImpl
        )

      currentIndex = newIndex
      checkedPaths = newCheckedPaths

      // Path is checked once and recorded in checkedPaths
      assert(Loader.existsChecked.toList == List(TotoPath))
      assert(checkedPaths(TotoPath))

      // No new binding found
      assert(newBinding.isEmpty)

      // Subsequent lookups with the same checkedPaths must not re-check existence
      Loader.existsChecked.clear()
      val (_, newCheckedPaths2, newBinding2) =
        Loader.findMostSpecificBinding(
          checkedPaths = Some(checkedPaths),
          uri          = "http://orbeon.org/oxf/xml/form-runner",
          localname    = "toto",
          atts         = new AttributesImpl
        )

      assert(Loader.existsChecked.isEmpty)
      assert(newCheckedPaths2(TotoPath))
      assert(newBinding2.isEmpty)

      // Lookup without checkedPaths still checks existence
      val (_, _, newBinding3) =
        Loader.findMostSpecificBinding(
          checkedPaths = None,
          uri          = "http://orbeon.org/oxf/xml/form-runner",
          localname    = "toto",
          atts         = new AttributesImpl
        )

      assert(Loader.existsChecked.toList == List(TotoPath))
      assert(newBinding3.isEmpty)
    }
  }

  describe("URL mappings cache") {

    implicit val indentedLogger: IndentedLogger = XFormsStateManager.newIndentedLogger

    it("must cache URL mappings across CombinedPropertySet wrappers and invalidate when underlying PropertySet changes") {
      var startsWithCalls = 0

      val basePs = newPropertySet

      def makeOverridePs(acmeUri: String): PropertySet = {
        val doc =
          <properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
            <property as="xs:string" name="oxf.xforms.xbl.mapping.acme">{acmeUri}</property>
          </properties>.toDocument
        PropertyStore.parse(doc, "").globalPropertySet
      }

      var overridePs = makeOverridePs("http://www.acme.com/xbl-v1")

      val loader = new TestBindingLoader {
        // Simulate a fresh CombinedPropertySet wrapper on every call (as across requests)
        override def getPropertySet: PropertySet =
          new CombinedPropertySet(basePs, overridePs) {
            override def propertiesStartsWith(
              incomingPropertyName: String,
              matchWildcards      : Boolean,
              namespaces          : Map[String, String]
            ): List[String] = {
              if (incomingPropertyName == "oxf.xforms.xbl.mapping.")
                startsWithCalls += 1
              super.propertiesStartsWith(incomingPropertyName, matchWildcards, namespaces)
            }
          }

        val AcmeV1XBL: Document =
          <xbl:xbl xmlns:xbl="http://www.w3.org/ns/xbl" xmlns:acme="http://www.acme.com/xbl-v1">
            <xbl:binding id="acme-widget-v1" element="acme|widget">
              <xbl:template/>
            </xbl:binding>
          </xbl:xbl>.toDocument

        val AcmeV2XBL: Document =
          <xbl:xbl xmlns:xbl="http://www.w3.org/ns/xbl" xmlns:acme="http://www.acme.com/xbl-v2">
            <xbl:binding id="acme-widget-v2" element="acme|widget">
              <xbl:template/>
            </xbl:binding>
          </xbl:xbl>.toDocument

        override val Docs: Map[String, Document] =
          Map(
            "/xbl/orbeon/foo/foo.xbl"     -> FooXBL,
            "/xbl/orbeon/bar/bar.xbl"     -> BarXBL,
            "/xbl/orbeon/baz/baz.xbl"     -> BazXBL,
            "/xbl/orbeon/gaga/gaga.xbl"   -> GagaXBL,
            "/xbl/acme/widget/widget.xbl" -> AcmeV1XBL,
            "/xbl/acme/v2/v2.xbl"         -> AcmeV2XBL
          )
      }

      val (initialIndex, initialChecked, _) =
        loader.getUpToDateLibraryAndBaseline(None, checkUpToDate = true)

      implicit var currentIndex: BindingIndex[IndexableBinding] = initialIndex
      var checkedPaths = initialChecked

      // `propertiesStartsWith` called once on initial load
      assert(startsWithCalls == 1)

      // Multiple lookups (even across fresh CombinedPropertySet wrappers) must reuse cached mappings without rescanning
      for (localName <- List("widget", "missing1", "missing2", "widget")) {
        val (newIndex, newChecked, _) =
          loader.findMostSpecificBinding(
            checkedPaths = Some(checkedPaths),
            uri          = "http://www.acme.com/xbl-v1",
            localname    = localName,
            atts         = new AttributesImpl
          )
        currentIndex = newIndex
        checkedPaths = newChecked
      }
      assert(startsWithCalls == 1)

      // Also verify CombinedPropertyStore reuses the same globalPropertySet instance
      val store1 = PropertyStore.parse(<properties xmlns:xs="http://www.w3.org/2001/XMLSchema"/>.toDocument, "e1")
      val store2 = PropertyStore.parse(<properties xmlns:xs="http://www.w3.org/2001/XMLSchema"/>.toDocument, "e2")
      val combinedStore = new CombinedPropertyStore(store1, store2)
      assert(combinedStore.globalPropertySet eq combinedStore.globalPropertySet)

      // Replacing one leaf PropertySet must invalidate the cache and pick up the updated URI mapping
      overridePs = makeOverridePs("http://www.acme.com/xbl-v2")
      val (_, _, v2BindingOpt) =
        loader.findMostSpecificBinding(
          checkedPaths = Some(Set.empty),
          uri          = "http://www.acme.com/xbl-v2",
          localname    = "v2",
          atts         = new AttributesImpl
        )
      assert(v2BindingOpt.isDefined)
      assert(startsWithCalls == 2)
    }
  }

  describe("Multi-binding XBL up-to-date checks") {

    implicit val indentedLogger: IndentedLogger = XFormsStateManager.newIndentedLogger

    it("must check `lastModifiedByPath` and reload at most once per path when an XBL file defines multiple bindings") {
      val lastModifiedChecks = mutable.ListBuffer.empty[String]
      val contentReads       = mutable.ListBuffer.empty[String]

      val MultiFooXBL: Document =
        <xbl:xbl xmlns:xbl="http://www.w3.org/ns/xbl" xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xbl:binding id="fr-foo-1" element="fr|foo">
            <xbl:template/>
          </xbl:binding>
          <xbl:binding id="fr-foo-2" element="fr|foo[appearance ~= special]">
            <xbl:template/>
          </xbl:binding>
          <xbl:binding id="fr-foo-3" element="[appearance ~= foo-global]">
            <xbl:template/>
          </xbl:binding>
        </xbl:xbl>.toDocument

      val loader = new TestBindingLoader {
        override val Docs: Map[String, Document] =
          Map(
            "/xbl/orbeon/foo/foo.xbl"   -> MultiFooXBL,
            "/xbl/orbeon/bar/bar.xbl"   -> BarXBL,
            "/xbl/orbeon/baz/baz.xbl"   -> BazXBL,
            "/xbl/orbeon/gaga/gaga.xbl" -> GagaXBL
          )

        override def lastModifiedByPath(path: String)(implicit indentedLogger: IndentedLogger): Long = {
          lastModifiedChecks += path
          super.lastModifiedByPath(path)
        }

        override def contentAsOrbeonDom(path: String)(implicit indentedLogger: IndentedLogger): Document = {
          contentReads += path
          super.contentAsOrbeonDom(path)
        }
      }

      val (initialIndex, _, _) =
        loader.getUpToDateLibraryAndBaseline(None, checkUpToDate = true)

      assert(BindingIndex.distinctBindingsForPath(initialIndex, "/xbl/orbeon/foo/foo.xbl").size == 3)

      // 1. Up-to-date check: `foo.xbl` has 3 distinct bindings, yet `lastModifiedByPath` must be queried once for `foo.xbl`
      lastModifiedChecks.clear()
      contentReads.clear()
      val (sameIndex, _, _) =
        loader.getUpToDateLibraryAndBaseline(Some(initialIndex), checkUpToDate = true)

      assert(sameIndex eq initialIndex)
      assert(lastModifiedChecks.count(_ == "/xbl/orbeon/foo/foo.xbl") == 1)
      assert(contentReads.isEmpty)

      // 2. Out-of-date reload: advancing `lastModified` must reload `foo.xbl` once (not 3 times)
      loader.lastModified += 10L
      lastModifiedChecks.clear()
      contentReads.clear()
      val (reloadedIndex, _, _) =
        loader.getUpToDateLibraryAndBaseline(Some(initialIndex), checkUpToDate = true)

      assert(reloadedIndex ne initialIndex)
      assert(contentReads.count(_ == "/xbl/orbeon/foo/foo.xbl") == 1)
      assert(BindingIndex.distinctBindingsForPath(reloadedIndex, "/xbl/orbeon/foo/foo.xbl").size == 3)
    }
  }
}
