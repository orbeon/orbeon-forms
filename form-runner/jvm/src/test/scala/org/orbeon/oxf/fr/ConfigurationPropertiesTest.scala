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

import org.orbeon.dom.{Namespace, QName}
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.cache.ObjectCache
import org.orbeon.oxf.fr.persistence.PersistencePropertyProvider
import org.orbeon.oxf.fr.process.SimpleProcess
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.connection.StreamedContent
import org.orbeon.oxf.http.HttpMethod
import org.orbeon.oxf.http.HttpMethod.{GET, POST}
import org.orbeon.oxf.properties.{Properties, PropertyLoader, PropertySet, PropertyStore}
import org.orbeon.oxf.test.{DynamicTestPropertyProvider, ResourceManagerSupport}
import org.orbeon.oxf.util.ConfigurationSecretCrypto
import org.orbeon.oxf.webapp.ProcessorService
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.control.controls.{XFormsSelect1Control, XFormsSelectControl, XFormsTriggerControl, XFormsVariableControl}
import org.orbeon.oxf.xforms.control.{XFormsComponentControl, XFormsControl, XFormsSingleNodeControl, XFormsValueComponentControl, XFormsValueControl}
import org.orbeon.oxf.xforms.event.{ClientEvents, EventCollector, XFormsEventFactory}
import org.orbeon.oxf.xforms.model.InstanceData
import org.orbeon.oxf.xforms.state.{XFormsDocumentCache, XFormsStaticStateCache}
import org.orbeon.oxf.xml.{SaxonUtils, XMLConstants}
import org.orbeon.oxf.xml.dom.IOSupport
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.{Implicits, NodeConversions}
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import scala.jdk.CollectionConverters.*


class ConfigurationPropertiesTest
  extends ResourceManagerSupport
     with AnyFunSpecLike {

  describe("FormRunnerConfiguration XML transformations") {

    it("must round-trip empty <properties> to <configuration> with defaults and back to empty <properties>") {
      val emptyPropsXml = """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema"/>"""
      val emptyPropsDoc = IOSupport.readOrbeonDom(emptyPropsXml)

      val configDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(emptyPropsDoc)
      val curatedElem = configDoc.getRootElement.element("curated")
      assert(curatedElem != null)

      val defaultLangElem = curatedElem.element("system").element("default-language")
      assert(defaultLangElem.attributeValue("override") == "false")
      assert(defaultLangElem.attributeValue("value") == "en")

      val docsSizeElem = curatedElem.element("caches").element("cache-documents-size")
      assert(docsSizeElem.attributeValue("override") == "false")
      assert(docsSizeElem.attributeValue("value") == "500")

      val staticSizeElem = curatedElem.element("caches").element("cache-static-state-size")
      assert(staticSizeElem.attributeValue("override") == "false")
      assert(staticSizeElem.attributeValue("value") == "200")

      val staticBytesElem = curatedElem.element("caches").element("cache-static-state-max-size-bytes")
      assert(staticBytesElem.attributeValue("override") == "false")
      assert(staticBytesElem.attributeValue("value") == "15%")
      assert(staticBytesElem.attributeValue("name") == "oxf.xforms.cache.static-states.max-size-bytes")

      val pipelinesSizeElem = curatedElem.element("caches").element("cache-pipelines-size")
      assert(pipelinesSizeElem.attributeValue("override") == "false")
      assert(pipelinesSizeElem.attributeValue("value") == "2000")
      assert(pipelinesSizeElem.attributeValue("name") == "oxf.core.cache.pipelines.size")

      val pipelinesBytesElem = curatedElem.element("caches").element("cache-pipelines-max-size-bytes")
      assert(pipelinesBytesElem.attributeValue("override") == "false")
      assert(pipelinesBytesElem.attributeValue("value") == "10%")
      assert(pipelinesBytesElem.attributeValue("name") == "oxf.core.cache.pipelines.max-size-bytes")
      assert(pipelinesBytesElem.element("percentage").getText == "0.1")

      val xpathSizeElem = curatedElem.element("caches").element("cache-xpath-size")
      assert(xpathSizeElem.attributeValue("override") == "false")
      assert(xpathSizeElem.attributeValue("value") == "20000")
      assert(xpathSizeElem.attributeValue("name") == "oxf.core.cache.xpath.size")

      val xpathBytesElem = curatedElem.element("caches").element("cache-xpath-max-size-bytes")
      assert(xpathBytesElem.attributeValue("override") == "false")
      assert(xpathBytesElem.attributeValue("value") == "5%")
      assert(xpathBytesElem.attributeValue("name") == "oxf.core.cache.xpath.max-size-bytes")
      assert(xpathBytesElem.element("percentage").getText == "0.05")

      // Legacy property names saved in older configuration XML must migrate into the curated controls seamlessly
      val legacyCachePropsDoc =
        IOSupport.readOrbeonDom(
          """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
            |    <property as="xs:integer" name="oxf.xforms.cache.documents.size" value="33"/>
            |    <property as="xs:integer" name="oxf.cache.size"                  value="1500"/>
            |    <property as="xs:string"  name="oxf.cache.main.max-size-bytes"   value="12%"/>
            |    <property as="xs:integer" name="oxf.cache.xpath.size"            value="12000"/>
            |</properties>""".stripMargin
        )
      val migratedConfigDoc     = FormRunnerConfiguration.propertiesDomToConfigurationDom(legacyCachePropsDoc)
      val migratedCachesElem    = migratedConfigDoc.getRootElement.element("curated").element("caches")
      val migratedDocsElem      = migratedCachesElem.element("cache-documents-size")
      val migratedPipelinesSize = migratedCachesElem.element("cache-pipelines-size")
      val migratedPipelinesByte = migratedCachesElem.element("cache-pipelines-max-size-bytes")
      val migratedXpathSize     = migratedCachesElem.element("cache-xpath-size")
      assert(migratedDocsElem.attributeValue("override") == "true")
      assert(migratedDocsElem.attributeValue("value") == "33")
      assert(migratedPipelinesSize.attributeValue("override") == "true")
      assert(migratedPipelinesSize.attributeValue("value") == "1500")
      assert(migratedPipelinesByte.attributeValue("override") == "true")
      assert(migratedPipelinesByte.attributeValue("value") == "12%")
      assert(migratedXpathSize.attributeValue("override") == "true")
      assert(migratedXpathSize.attributeValue("value") == "12000")
      val migratedOutDoc   = FormRunnerConfiguration.configurationDomToPropertiesDom(migratedConfigDoc)
      val migratedOutNames = migratedOutDoc.getRootElement.elements("property").map(_.attributeValue("name")).toSet
      assert(migratedOutNames == Set(
        "oxf.xforms.cache.live-documents.size",
        "oxf.core.cache.pipelines.size",
        "oxf.core.cache.pipelines.max-size-bytes",
        "oxf.core.cache.xpath.size"
      ))

      val navbarHomeElem = curatedElem.element("navbar").element("navbar-home-link")
      assert(navbarHomeElem.attributeValue("override") == "false")
      assert(navbarHomeElem.attributeValue("value") == "true")

      val landingElem = curatedElem.element("landing").element("landing-page-size")
      assert(landingElem.attributeValue("override") == "false")
      assert(landingElem.attributeValue("value") == "24")

      val landingDefaultTabElem = curatedElem.element("landing").element("landing-default-tab")
      assert(landingDefaultTabElem.attributeValue("override") == "false")
      assert(landingDefaultTabElem.attributeValue("value") == "auto")
      assert(landingDefaultTabElem.attributeValue("selection") == "__default__")

      // Round-trip `oxf.fr.landing.default-tab` override and normalization
      val landingDefaultTabPropsDoc =
        IOSupport.readOrbeonDom(
          """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
            |    <property as="xs:string" name="oxf.fr.landing.default-tab" value=" Demos "/>
            |</properties>""".stripMargin
        )
      val landingDefaultTabConfigDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(landingDefaultTabPropsDoc)
      val landingDefaultTabCurated   = landingDefaultTabConfigDoc.getRootElement.element("curated").element("landing").element("landing-default-tab")
      assert(landingDefaultTabCurated.attributeValue("override") == "true")
      assert(landingDefaultTabCurated.attributeValue("value") == "demos")
      assert(landingDefaultTabCurated.attributeValue("selection") == "demos")
      val landingDefaultTabOutDoc = FormRunnerConfiguration.configurationDomToPropertiesDom(landingDefaultTabConfigDoc)
      val landingDefaultTabOut    = landingDefaultTabOutDoc.getRootElement.elements("property").find(_.attributeValue("name") == "oxf.fr.landing.default-tab")
      assert(landingDefaultTabOut.map(_.attributeValue("value")).contains("demos"))

      val adminElem = curatedElem.element("admin").element("home-page-size")
      assert(adminElem.attributeValue("override") == "false")
      assert(adminElem.attributeValue("value") == "20")

      val importElem = curatedElem.element("import").element("export-page-enable")
      assert(importElem.attributeValue("override") == "false")
      assert(importElem.attributeValue("value") == "false")

      val nonRelevantElem = curatedElem.element("formulas").element("nonrelevant")
      assert(nonRelevantElem.attributeValue("override") == "false")
      assert(nonRelevantElem.attributeValue("value") == "keep")
      assert(nonRelevantElem.attributeValue("name") == "oxf.fr.detail.nonrelevant.*.*")

      val roundTripPropsDoc = FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
      assert(roundTripPropsDoc.getRootElement.elements("property").isEmpty)
    }

    it("must round-trip detail process overrides and custom processes across scopes and exclude non-detail / dotted / internal processes") {
      val inputXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |    <property as="xs:string" name="oxf.fr.detail.process.save-final.*.*" value="require-valid then save"/>
          |    <property as="xs:string" name="oxf.fr.detail.process.my-custom.*.*" value="validate then save"/>
          |    <property as="xs:string" name="oxf.fr.detail.process.save-final.acme.*" value="save(draft = 'false')"/>
          |    <property as="xs:string" name="oxf.fr.detail.process.submit.acme.order" value="validate then send(uri = 'https://example.org')"/>
          |    <property as="xs:string" name="oxf.fr.detail.process.save-final.*.*" profiles="mobile" value="save"/>
          |    <property as="xs:string" name="oxf.fr.detail.process.custom-mobile.acme.order" profiles="mobile" value="email"/>
          |    <property as="xs:string" name="oxf.fr.detail.process.after-controls.foreground.new.*.*" value="log(message = 'loaded')"/>
          |    <property as="xs:string" name="oxf.fr.detail.process.save.orbeon.builder" value="save"/>
          |    <property as="xs:string" name="oxf.fr.detail.process.save-final.orbeon.configuration" value="save"/>
          |    <property as="xs:string" name="oxf.fr.summary.process.delete.*.*" value="delete"/>
          |</properties>""".stripMargin

      val inputDoc  = IOSupport.readOrbeonDom(inputXml)
      val configDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(inputDoc)
      val root      = configDoc.getRootElement

      // Global processes
      val globalProcs = root.element("processes").elements("process").map(e => e.attributeValue("name") -> e.getText).toMap
      assert(globalProcs == Map(
        "save-final" -> "require-valid then save",
        "my-custom"  -> "validate then save"
      ))

      // Scoped processes (including profiles)
      val overrides = root.element("app-form-overrides").elements("override").toList
      def procsFor(app: String, form: String, profiles: String): Map[String, String] =
        overrides
          .find(o => o.attributeValue("app") == app && o.attributeValue("form") == form && o.attributeValue("profiles") == profiles)
          .map(_.element("processes").elements("process").map(e => e.attributeValue("name") -> e.getText).toMap)
          .getOrElse(Map.empty)

      assert(procsFor("*", "*", "mobile")         == Map("save-final" -> "save"))
      assert(procsFor("acme", "*", "")            == Map("save-final" -> "save(draft = 'false')"))
      assert(procsFor("acme", "order", "")        == Map("submit" -> "validate then send(uri = 'https://example.org')"))
      assert(procsFor("acme", "order", "mobile")  == Map("custom-mobile" -> "email"))

      // Excluded properties remain in custom-properties
      val customNames = root.element("custom-properties").elements("property").map(_.attributeValue("name")).toSet
      assert(customNames == Set(
        "oxf.fr.detail.process.after-controls.foreground.new.*.*",
        "oxf.fr.detail.process.save.orbeon.builder",
        "oxf.fr.detail.process.save-final.orbeon.configuration",
        "oxf.fr.summary.process.delete.*.*"
      ))

      // Round-trip back to <properties>
      val outDoc   = FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
      val outProps = outDoc.getRootElement.elements("property").map { p =>
        (
          p.attributeValue("name"),
          Option(p.attributeValue("profiles")).getOrElse(""),
          Option(p.attributeValue("value")).getOrElse(p.getText)
        )
      }.toSet

      assert(outProps == Set(
        ("oxf.fr.detail.process.save-final.*.*", "", "require-valid then save"),
        ("oxf.fr.detail.process.my-custom.*.*", "", "validate then save"),
        ("oxf.fr.detail.process.save-final.*.*", "mobile", "save"),
        ("oxf.fr.detail.process.save-final.acme.*", "", "save(draft = 'false')"),
        ("oxf.fr.detail.process.submit.acme.order", "", "validate then send(uri = 'https://example.org')"),
        ("oxf.fr.detail.process.custom-mobile.acme.order", "mobile", "email"),
        ("oxf.fr.detail.process.after-controls.foreground.new.*.*", "", "log(message = 'loaded')"),
        ("oxf.fr.detail.process.save.orbeon.builder", "", "save"),
        ("oxf.fr.detail.process.save-final.orbeon.configuration", "", "save"),
        ("oxf.fr.summary.process.delete.*.*", "", "delete")
      ))

      // Built-in detail process helpers
      val builtins = FormRunnerConfiguration.builtinDetailProcessNames().toSet
      assert(builtins.contains("save-final"))
      assert(builtins.contains("require-uploads"))
      assert(builtins.contains("submit"))
      assert(FormRunnerConfiguration.defaultDetailProcessDefinition("save-final", "*", "*").nonEmpty)
      assert(FormRunnerConfiguration.isValidProcessDefinition("validate then save"))
      assert(! FormRunnerConfiguration.isValidProcessDefinition("validate then (save"))
      assert(FormRunnerConfiguration.formatProcessDefinition("validate then save") == "validate\nthen save")
      assert(FormRunnerConfiguration.formatProcessDefinition("validate then (save") == "validate then (save")
    }

    it("must provide complete metadata and resource translations for all 20 Form Runner languages") {
      val expectedLangs = List(
        "ar", "ca", "da", "de", "en", "es", "fi", "fr", "hu", "it",
        "ja", "nl", "no", "pl", "pt", "ru", "sv", "tr", "zh-Hans", "zh-Hant"
      )

      val formIs = getClass.getResourceAsStream("/forms/orbeon/configuration/form/form.xhtml")
      assert(formIs ne null)
      val formDoc = useAndClose(formIs)(IOSupport.readOrbeonDom)

      val metadataElem =
        formDoc.getRootElement
          .element("head")
          .elements("model")
          .find(_.attributeValue("id") == "fr-form-metadata")
          .orElse(
            formDoc.getRootElement
              .element("head")
              .elements("model")
              .flatMap(_.elements("instance"))
              .find(_.attributeValue("id") == "fr-form-metadata")
          )
          .get
          .element("metadata")

      val titleLangs = metadataElem.elements("title").flatMap(e => Option(e.attributeValue(XMLConstants.XML_LANG_QNAME)).filter(_ => e.getText.trim.nonEmpty)).toSet
      val descLangs  = metadataElem.elements("description").flatMap(e => Option(e.attributeValue(XMLConstants.XML_LANG_QNAME)).filter(_ => e.getText.trim.nonEmpty)).toSet
      assert(titleLangs == expectedLangs.toSet)
      assert(descLangs  == expectedLangs.toSet)

      def collectLeaves(el: org.orbeon.dom.Element, prefix: String = ""): List[(String, String)] =
        el.elements.toList.flatMap { ch =>
          val idSuffix = Option(ch.attributeValue("id")).map(id => s"[@id=$id]").getOrElse("")
          val p        = s"$prefix/${ch.getName}$idSuffix"
          if (ch.elements.isEmpty) List(p -> ch.getText) else collectLeaves(ch, p)
        }

      val enIs = getClass.getResourceAsStream("/forms/orbeon/configuration/form/config-resources-en.xml")
      assert(enIs ne null)
      val enRoot   = useAndClose(enIs)(IOSupport.readOrbeonDom).getRootElement
      val enLeaves = collectLeaves(enRoot)
      val enPaths  = enLeaves.map(_._1)
      val enValues = enLeaves.collect { case (p, v) if p.endsWith("/item/value") => v }

      for (lang <- expectedLangs) {
        val resPath = s"/forms/orbeon/configuration/form/config-resources-$lang.xml"
        val is      = getClass.getResourceAsStream(resPath)
        assert(is ne null, s"Missing resource file $resPath")
        val root    = useAndClose(is)(IOSupport.readOrbeonDom).getRootElement
        assert(root.attributeValue(XMLConstants.XML_LANG_QNAME) == lang, s"Unexpected xml:lang in $resPath")

        val leaves = collectLeaves(root)
        assert(leaves.map(_._1) == enPaths, s"Element tree mismatch in $resPath")
        assert(leaves.collect { case (p, v) if p.endsWith("/item/value") => v } == enValues, s"Item values mismatch in $resPath")
        for (((p, txt), (_, enTxt)) <- leaves.zip(enLeaves) if ! p.endsWith("/item/value") && enTxt.trim.nonEmpty)
          assert(txt.trim.nonEmpty, s"Blank translation at $p in $resPath")
      }
    }

    it("must provide the texts of the theme editor and of its preview form in the languages of the page, with the same keys and parameters") {
      val expectedLangs = List(
        "en", "fr", "ar", "ca", "da", "de", "es", "fi", "hu", "it",
        "ja", "nl", "no", "pl", "pt", "ru", "sv", "tr", "zh-Hans", "zh-Hant"
      )

      def descendants(el: org.orbeon.dom.Element): Iterator[org.orbeon.dom.Element] =
        Iterator(el) ++ el.elements.iterator.flatMap(descendants)

      def leaves(el: org.orbeon.dom.Element, prefix: String = ""): List[(String, String)] =
        el.elements.toList.zipWithIndex.flatMap { case (ch, i) =>
          val p = s"$prefix/${ch.getName}" + (if (ch.getName == "item") s"[$i]" else "")
          if (ch.elements.isEmpty) List(p -> ch.getText) else leaves(ch, p)
        }

      def parameters(text: String): List[String] =
        """\{\d+\}""".r.findAllIn(text).toList.sorted

      for ((path, instanceId) <- List(
        "/xbl/orbeon/theme-editor/theme-editor.xbl"   -> "orbeon-resources",
        "/forms/orbeon/theme-preview/form/form.xhtml" -> "fr-form-resources"
      )) {
        val is = getClass.getResourceAsStream(path)
        assert(is ne null, s"Missing $path")
        val root      = useAndClose(is)(IOSupport.readOrbeonDom).getRootElement
        val instance  = descendants(root).find(e => e.getName == "instance" && e.attributeValue("id") == instanceId).get
        val resources = descendants(instance).filter(_.getName == "resource").toList
        assert(resources.map(_.attributeValue(XMLConstants.XML_LANG_QNAME)) == expectedLangs, s"Languages in $path")

        val enLeaves = leaves(resources.head)

        // The theme editor builds these keys from the names of the main variables, of their domains and of the families
        if (instanceId == "orbeon-resources") {
          val keys =
            StyleVariables.MainVariables.map("var-" + _.name) :::
            StyleVariables.MainDomains.map("domain-" + _)     :::
            (StyleVariables.OtherFamily :: StyleVariables.KnownFamilies.map(_._1)).map("family-" + _)
          for (key <- keys)
            assert(enLeaves.exists(_._1 == s"/$key"), s"No English text for `$key` in $path")
        }
        for (resource <- resources) {
          val lang = resource.attributeValue(XMLConstants.XML_LANG_QNAME)
          val langLeaves = leaves(resource)
          assert(langLeaves.map(_._1) == enLeaves.map(_._1), s"Keys of $lang in $path")
          for (((p, text), (_, enText)) <- langLeaves.zip(enLeaves) if enText.trim.nonEmpty) {
            assert(text.trim.nonEmpty, s"Blank text at $p for $lang in $path")
            if (p.matches(""".*/item\[\d+\]/value"""))
              assert(text == enText, s"Item value at $p for $lang in $path")
            else
              assert(parameters(text) == parameters(enText), s"Parameters at $p for $lang in $path")
          }
        }
      }
    }

    it("must provide default empty custom property and resource rows when none exist and omit them when saving") {
      val inputPropsXml     = """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema"/>"""
      val inputPropsDoc     = IOSupport.readOrbeonDom(inputPropsXml)
      val configDoc         = FormRunnerConfiguration.propertiesDomToConfigurationDom(inputPropsDoc)
      val customProps       = configDoc.getRootElement.element("custom-properties").elements("property")
      val resourceMessages  = configDoc.getRootElement.element("resources").elements("message")

      assert(customProps.size == 1)
      assert(customProps.head.attributeValue("name") == "")
      assert(customProps.head.attributeValue("type") == "xs:string")
      assert(customProps.head.attributeValue("profiles") == "")
      assert(customProps.head.getText == "")

      assert(resourceMessages.size == 1)
      assert(resourceMessages.head.attributeValue(XMLConstants.XML_LANG_QNAME) == "*")
      assert(resourceMessages.head.attributeValue("name") == "")
      assert(resourceMessages.head.attributeValue("html") == "false")
      assert(resourceMessages.head.getText == "")

      val roundTripPropsDoc = FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
      assert(roundTripPropsDoc.getRootElement.elements("property").isEmpty)
    }

    it("must check the names and values of the style variables as the properties do, and allow a blank value") {
      assert(FormRunnerConfiguration.isValidStyleVariableName("accent-color"))
      assert(! FormRunnerConfiguration.isValidStyleVariableName("Accent"))
      assert(FormRunnerConfiguration.isValidStyleVariableValue(""))
      assert(FormRunnerConfiguration.isValidStyleVariableValue(" #b3003b "))
      assert(FormRunnerConfiguration.isValidStyleVariableValue("Inter, system-ui, sans-serif"))
      assert(FormRunnerConfiguration.isValidStyleVariableValue("linear-gradient(to right, #1043a8, #3368d0)"))
      assert(! FormRunnerConfiguration.isValidStyleVariableValue("red; } body { color: red"))
      assert(! FormRunnerConfiguration.isValidStyleVariableValue("calc(1px + 2px"))
      assert(! FormRunnerConfiguration.isValidStyleVariableValue("url(logo.png)"))
      assert(FormRunnerConfiguration.isStyleVariableValueWithUrlOrImport("'@import'"))
      assert(! FormRunnerConfiguration.isStyleVariableValueWithUrlOrImport("#b3003b"))
    }

    it("must give the preview of a theme the CSS which the pages get once its themes are saved, with a base which only the properties have") {

      def property(name: String, value: String) = PropertyParams(Map.empty, name, XMLConstants.XS_STRING_QNAME, value)

      val cssFile   = property(StyleVariables.cssUriPropertyName("2026"), "/apps/fr/themes/2026/theme.css")
      val onlyInSet =
        List(
          property(StyleVariables.basePropertyName("corporate"), "2026"),
          property(StyleVariables.variablePropertyName("corporate", "accent-color", None), "#111111"),
          property(StyleVariables.variablePropertyName("corporate", "link-color",   None), "#222222")
        )
      val ofPage    =
        List(
          property(StyleVariables.basePropertyName("acme"), "corporate"),
          property(StyleVariables.variablePropertyName("acme", "accent-color",   None),         "#b3003b"),
          property(StyleVariables.variablePropertyName("acme", "accent-color",   Some("dark")),  "#ff7aa8"),
          property(StyleVariables.variablePropertyName("acme", "base-font-size", Some("print")), "12px"),
          property(StyleVariables.basePropertyName("acme-sales"), "acme"),
          property(StyleVariables.variablePropertyName("acme-sales", "link-color",   None), ""),
          property(StyleVariables.variablePropertyName("acme-sales", "base-color",   None), "red; color: blue"),
          property(StyleVariables.variablePropertyName("acme-sales", "accent-color", Some("dark")), "#00aa55")
        )

      val themes =
        (
          NodeConversions.elemToNodeInfo(
            <themes>
              <theme name="acme" base="corporate">
                <variable name="accent-color" variant="">#b3003b</variable>
                <variable name="accent-color" variant="dark">#ff7aa8</variable>
                <variable name="base-font-size" variant="print">12px</variable>
              </theme>
              <theme name="acme-sales" base="acme">
                <variable name="link-color" variant=""></variable>
                <variable name="base-color" variant="">red; color: blue</variable>
                <variable name="accent-color" variant="dark">#00aa55</variable>
              </theme>
            </themes>
          ) / "theme"
        ).toList

      def pagesCss(theme: String): String = {
        val resolved = StyleVariables.resolveTheme(theme, None)(PropertySet.forTests(cssFile :: onlyInSet ::: ofPage))
        StyleVariables.toCss(resolved.light, resolved.dark, resolved.print, hasLightLayer = true).getOrElse("")
      }

      implicit val beforeSave: PropertySet = PropertySet.forTests(cssFile :: onlyInSet)

      for (theme <- List("acme-sales", "acme", "corporate", "2026"))
        assert(FormRunnerConfiguration.themeResolution(themes, theme).attValue("css") == pagesCss(theme), theme)
      assert(pagesCss("acme-sales").contains("--orbeon-accent-color: #b3003b;") && ! pagesCss("acme-sales").contains("link-color"))

      // The bases with their values, the closest first, without the theme with a CSS file
      val bases = FormRunnerConfiguration.themeResolution(themes, "acme-sales") / "theme"
      assert(bases.map(_.attValue("name")) == List("acme", "corporate"))
      assert((bases.last / "variable").map(v => (v.attValue("name"), v.attValue("variant"), v.stringValue)).toSet == Set(("accent-color", "", "#111111"), ("link-color", "", "#222222")))
      assert(FormRunnerConfiguration.themeChain(themes, "acme-sales") == List("acme-sales", "acme", "corporate", "2026"))
    }

    it("must give a theme style of the Configuration page which changes with its theme, and not with another theme") {

      def property(name: String, value: String) = PropertyParams(Map.empty, name, XMLConstants.XS_STRING_QNAME, value)

      def style(pageTheme: String, acmeColor: String, otherColor: String): String =
        FormRunnerConfiguration.configurationThemeStyle(
          PropertySet.forTests(
            List(
              property(StyleVariables.cssUriPropertyName("2025"), "/apps/fr/themes/2025/theme.css"),
              property(StyleVariables.cssUriPropertyName("2026"), "/apps/fr/themes/2026/theme.css"),
              property(StyleVariables.basePropertyName("acme"),  "2026"),
              property(StyleVariables.variablePropertyName("acme",  "accent-color", None), acmeColor),
              property(StyleVariables.basePropertyName("other"), "2026"),
              property(StyleVariables.variablePropertyName("other", "accent-color", None), otherColor),
              property("oxf.fr.style.theme.orbeon.configuration", pageTheme)
            )
          )
        )

      val before = style("acme", "#111111", "#333333")
      assert(before.contains("/apps/fr/themes/2026/theme.css") && before.contains("--orbeon-accent-color: #111111;"))

      assert(style("acme", "#111111", "#444444") == before)
      assert(style("acme", "#222222", "#333333") != before)
      assert(style("2026", "#111111", "#333333") != before)
      assert(style("2025", "#111111", "#333333") != style("2026", "#111111", "#333333"))
    }

    it("must give the properties which the page writes for a theme, the same as the preview uses") {
      val theme =
        <theme name="acme" base="2026">
          <variable name="accent-color" variant="">#b3003b</variable>
          <variable name="base-font-family" variant="dark">"A &amp; B", sans-serif</variable>
          <variable name="Bad_Name" variant="">red</variable>
        </theme>
      val written =
        FormRunnerConfiguration.configurationDomToPropertiesDom(IOSupport.readOrbeonDom(s"<configuration><themes>$theme</themes></configuration>"))
          .getRootElement.elements("property").map(p => (p.attributeValue("as"), p.attributeValue("name"), p.attributeValue("value"))).toList
      assert(written == List(
        ("xs:string", "oxf.fr.style.themes.acme.base",                  "2026"),
        ("xs:string", "oxf.fr.style.themes.acme.default.accent-color",  "#b3003b"),
        ("xs:string", "oxf.fr.style.themes.acme.dark.base-font-family", "\"A & B\", sans-serif")
      ))
      assert(FormRunnerConfiguration.themeProperties(NodeConversions.elemToNodeInfo(theme)) == written.map { case (_, name, value) => name -> value })
    }

    it("must follow the bases of a theme from the theme elements, and stop at a loop or at a theme with a CSS file") {
      val themes =
        (
          NodeConversions.elemToNodeInfo(
            <themes>
              <theme name="acme"       base="2026"/>
              <theme name="acme-sales" base="acme"/>
              <theme name="loop-a"     base="loop-b"/>
              <theme name="loop-b"     base="loop-a"/>
              <theme name="2025"       base="acme"/>
              <theme name="old"        base="2025"/>
            </themes>
          ) / "theme"
        ).toList

      implicit val propertySet: PropertySet = Properties.instance.getPropertySet

      assert(FormRunnerConfiguration.themeChain(themes, "acme-sales")    == List("acme-sales", "acme", "2026"))
      assert(FormRunnerConfiguration.themeChain(themes, "2026")          == List("2026"))
      assert(FormRunnerConfiguration.themeChain(themes, "loop-a")        == List("loop-a", "loop-b"))
      assert(FormRunnerConfiguration.themeChain(themes, "old")           == List("old", "2025"))
      assert(FormRunnerConfiguration.themeChain(themes, "")              == Nil)
    }

    it("must take the base of a theme of the page from its last element with a valid base, and not from the properties") {

      def property(name: String, value: String) = PropertyParams(Map.empty, name, XMLConstants.XS_STRING_QNAME, value)

      implicit val propertySet: PropertySet =
        PropertySet.forTests(
          List(
            property(StyleVariables.cssUriPropertyName("2026"),    "/apps/fr/themes/2026/theme.css"),
            property(StyleVariables.basePropertyName("corporate"), "2026"),
            property(StyleVariables.basePropertyName("acme"),      "corporate"),
            property(StyleVariables.basePropertyName("blank"),     "2026"),
            property(StyleVariables.basePropertyName("Acme"),      "2026"),
            property(StyleVariables.basePropertyName("mobile"),    "2026").copy(profiles = List("mobile"))
          )
        )

      val themes =
        (
          NodeConversions.elemToNodeInfo(
            <themes>
              <theme name="acme"  base=" 2026 "/>
              <theme name="blank" base="  "/>
              <theme name="wrong" base="Not Valid"/>
              <theme name="Acme"  base="2026"/>
              <theme name="twice" base="acme"/>
              <theme name="twice" base="corporate"/>
              <theme name="twice" base=""/>
            </themes>
          ) / "theme"
        ).toList

      assert(FormRunnerConfiguration.themeChain(themes, "acme")      == List("acme", "2026"))
      assert(FormRunnerConfiguration.themeChain(themes, "corporate") == List("corporate", "2026"))
      assert(FormRunnerConfiguration.themeChain(themes, "blank")     == List("blank"))
      assert(FormRunnerConfiguration.themeChain(themes, "wrong")     == List("wrong"))
      // A name which isn't valid gives no base, but still hides the base which the properties give
      assert(FormRunnerConfiguration.themeChain(themes, "Acme")      == List("Acme"))
      assert(FormRunnerConfiguration.themeChain(Nil,    "Acme")      == List("Acme", "2026"))
      assert(FormRunnerConfiguration.themeChain(themes, "twice")     == List("twice", "corporate", "2026"))
      assert(FormRunnerConfiguration.themeChain(themes, "mobile")    == List("mobile"))
    }

    it("must refuse a base which isn't a valid name, or which starts from the theme") {
      val themes =
        (
          NodeConversions.elemToNodeInfo(
            <themes>
              <theme name="acme"       base="2026"/>
              <theme name="acme-sales" base="acme"/>
            </themes>
          ) / "theme"
        ).toList

      def isValidBase(name: String, base: String) =
        FormRunnerConfiguration.isValidStyleThemeBase(Implicits.itemSeqToSequenceIterator(themes), name, base)

      assert(isValidBase("acme-sales", "acme"))
      assert(isValidBase("acme",       " "))
      assert(! isValidBase("2026",     "acme"))
      assert(! isValidBase("acme",     "acme-sales"))
      assert(! isValidBase("acme",     "Not Valid"))
    }

    it("must give the built-in themes as the themes which have their own CSS file") {
      assert(FormRunnerConfiguration.styleThemesWithCssFile().toList == List("2026", "2025"))
    }

    it("must round-trip themes with their base and their light, dark and print values, and keep invalid ones and those of a built-in theme in custom properties") {
      val inputXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |    <property as="xs:string" name="oxf.fr.style.themes.acme.base"                          value="2026"/>
          |    <property as="xs:string" name="oxf.fr.style.themes.acme.default.accent-color"          value="#b3003b"/>
          |    <property as="xs:string" name="oxf.fr.style.themes.acme.dark.accent-color"             value="oklch(70% 0.15 10)"/>
          |    <property as="xs:string" name="oxf.fr.style.themes.acme.print.base-font-family"        value="'Source Sans 3', Arial, sans-serif"/>
          |    <property as="xs:string" name="oxf.fr.style.themes.acme-sales.base"                    value="acme"/>
          |    <property as="xs:string" name="oxf.fr.style.themes.acme-sales.default.accent-color"    value=""/>
          |    <property as="xs:string" name="oxf.fr.style.themes.2026.default.control-border-radius" value="12px"/>
          |    <property as="xs:string" name="oxf.fr.style.themes.2025.base"                          value="acme"/>
          |    <property as="xs:string" name="oxf.fr.style.themes.custom.css-uri"                     value="/config/custom.css"/>
          |    <property as="xs:string" name="oxf.fr.style.themes.acme.sepia.accent-color"            value="#704214"/>
          |    <property as="xs:string" name="oxf.fr.style.themes.acme.default.Accent"                value="#000000"/>
          |    <property as="xs:string" name="oxf.fr.style.themes.Acme.base"                          value="2026"/>
          |    <property as="xs:string" name="oxf.fr.style.themes.other.base"                         value="Bad Base"/>
          |    <property as="xs:integer" name="oxf.fr.style.themes.acme.default.base-font-size" value="15"/>
          |    <property as="xs:string" name="oxf.fr.style.themes.acme.default.base-font-size" profiles="mobile" value="16px"/>
          |</properties>""".stripMargin
      val configDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(IOSupport.readOrbeonDom(inputXml), withThemes = true)
      val root      = configDoc.getRootElement

      val themes =
        root.element("themes").elements("theme").map { t =>
          (t.attributeValue("name"), t.attributeValue("base")) ->
            t.elements("variable").map(e => (e.attributeValue("name"), e.attributeValue("variant"), e.getText)).toSet
        }.toMap

      assert(themes == Map(
        ("acme",       "2026") -> Set(
          ("accent-color",     "",      "#b3003b"),
          ("accent-color",     "dark",  "oklch(70% 0.15 10)"),
          ("base-font-family", "print", "'Source Sans 3', Arial, sans-serif")
        ),
        ("acme-sales", "acme") -> Set(("accent-color", "", ""))
      ))

      // CSS file, base and values of a built-in theme, unknown variant, invalid names, wrong type and profiles stay custom
      // properties
      val customProperties = root.element("custom-properties").elements("property").map(p => (p.attributeValue("name"), p.attributeValue("type"), p.attributeValue("profiles"))).toSet
      assert(customProperties == Set(
        ("oxf.fr.style.themes.2026.default.control-border-radius", "xs:string",  ""),
        ("oxf.fr.style.themes.2025.base",                          "xs:string",  ""),
        ("oxf.fr.style.themes.custom.css-uri",                     "xs:string",  ""),
        ("oxf.fr.style.themes.acme.sepia.accent-color",            "xs:string",  ""),
        ("oxf.fr.style.themes.acme.default.Accent",                "xs:string",  ""),
        ("oxf.fr.style.themes.Acme.base",                          "xs:string",  ""),
        ("oxf.fr.style.themes.other.base",                         "xs:string",  ""),
        ("oxf.fr.style.themes.acme.default.base-font-size",        "xs:integer", ""),
        ("oxf.fr.style.themes.acme.default.base-font-size",        "xs:string",  "mobile")
      ))

      val outProps =
        FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc).getRootElement.elements("property").map { p =>
          (p.attributeValue("name"), Option(p.attributeValue("profiles")).getOrElse(""), Option(p.attributeValue("value")).getOrElse(p.getText))
        }.toSet

      // Without the theme editor, all the properties of the themes stay custom properties
      val withoutEditor = FormRunnerConfiguration.propertiesDomToConfigurationDom(IOSupport.readOrbeonDom(inputXml), withThemes = false).getRootElement
      assert(withoutEditor.element("themes").elements("theme").isEmpty)
      assert(withoutEditor.element("custom-properties").elements("property").size == 15)

      assert(outProps == Set(
        ("oxf.fr.style.themes.acme.base",                          "",       "2026"),
        ("oxf.fr.style.themes.acme.default.accent-color",          "",       "#b3003b"),
        ("oxf.fr.style.themes.acme.dark.accent-color",             "",       "oklch(70% 0.15 10)"),
        ("oxf.fr.style.themes.acme.print.base-font-family",        "",       "'Source Sans 3', Arial, sans-serif"),
        ("oxf.fr.style.themes.acme-sales.base",                    "",       "acme"),
        ("oxf.fr.style.themes.acme-sales.default.accent-color",    "",       ""),
        ("oxf.fr.style.themes.2026.default.control-border-radius", "",       "12px"),
        ("oxf.fr.style.themes.2025.base",                          "",       "acme"),
        ("oxf.fr.style.themes.custom.css-uri",                     "",       "/config/custom.css"),
        ("oxf.fr.style.themes.acme.sepia.accent-color",            "",       "#704214"),
        ("oxf.fr.style.themes.acme.default.Accent",                "",       "#000000"),
        ("oxf.fr.style.themes.Acme.base",                          "",       "2026"),
        ("oxf.fr.style.themes.other.base",                         "",       "Bad Base"),
        ("oxf.fr.style.themes.acme.default.base-font-size",        "",       "15"),
        ("oxf.fr.style.themes.acme.default.base-font-size",        "mobile", "16px")
      ))
    }

    it("must round-trip global curated properties, app/form overrides, and custom properties") {
      val inputPropsXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:oxf="http://www.orbeon.com/oxf/processors" xmlns:saxon="http://saxon.sf.net/">
          |    <property as="xs:string"  name="oxf.fr.default-language.*.*"                        value="fr"/>
          |    <property as="xs:integer" name="oxf.fr.detail.autosave-delay.*.*"                   value="2500"/>
          |    <property as="xs:boolean" name="oxf.xforms.session-heartbeat"                       value="false"/>
          |    <property as="xs:string"  name="oxf.fr.detail.view.appearance.*.*"                  value="wizard"/>
          |    <property as="xs:boolean" name="oxf.xforms.analysis.calculate"                      value="true"/>
          |    <property as="xs:string"  name="oxf.fr.email.smtp.host.*.*"                         value="smtp.example.org"/>
          |    <property as="xs:boolean" name="oxf.fr.mcp.builder.enable"                          value="true"/>
          |    <property as="xs:string"  name="oxf.xforms.format.input.date"                       value="[D]/[M]/[Y]"/>
          |    <property as="xs:boolean" name="oxf.fr.authentication.user-menu.enable"             value="true"/>
          |    <property as="xs:string"  name="oxf.fr.default-language.acme.order"                 value="de"/>
          |    <property as="xs:integer" name="oxf.fr.summary.page-size.acme.order"                value="50"/>
          |    <property as="xs:string"  name="oxf.fr.detail.rendered-page-orientation.acme.order" value="landscape"/>
          |    <property as="xs:string"  name="my.custom.property" profiles="prod" processor-name="oxf:page-flow">line 1
          |line 2</property>
          |</properties>""".stripMargin

      val inputPropsDoc     = IOSupport.readOrbeonDom(inputPropsXml)
      val configDoc         = FormRunnerConfiguration.propertiesDomToConfigurationDom(inputPropsDoc)
      val roundTripPropsDoc = FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)

      val defs = PropertyStore.parseToPropertyDefinitions(roundTripPropsDoc)
      assert(defs.size == 13)

      val byName = defs.asScala.map(d => d.getName -> d).toMap
      assert(byName("oxf.fr.default-language.*.*").getValue == "fr")
      assert(byName("oxf.fr.detail.autosave-delay.*.*").getValue == "2500")
      assert(byName("oxf.xforms.session-heartbeat").getValue == "false")
      assert(byName("oxf.fr.detail.view.appearance.*.*").getValue == "wizard")
      assert(byName("oxf.xforms.analysis.calculate").getValue == "true")
      assert(byName("oxf.fr.email.smtp.host.*.*").getValue == "smtp.example.org")
      assert(byName("oxf.fr.mcp.builder.enable").getValue == "true")
      assert(byName("oxf.xforms.format.input.date").getValue == "[D]/[M]/[Y]")
      assert(byName("oxf.fr.authentication.user-menu.enable").getValue == "true")
      assert(byName("oxf.fr.default-language.acme.order").getValue == "de")
      assert(byName("oxf.fr.summary.page-size.acme.order").getValue == "50")
      assert(byName("oxf.fr.detail.rendered-page-orientation.acme.order").getValue == "landscape")

      val customDef = byName("my.custom.property")
      assert(customDef.getValue.toString.contains("line 1"))
      assert(customDef.getValue.toString.contains("line 2"))
      assert(customDef.getProfiles.contains("prod"))
    }

    it("must support property profiles on profile-capable curated properties and preserve non-profile properties in custom-properties") {
      val inputPropsXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |    <property as="xs:string"  name="oxf.fr.detail.buttons.*.*"               profiles="internal"       value="save-final pdf"/>
          |    <property as="xs:boolean" name="oxf.fr.detail.pdf.barcode.hr.onboarding" profiles="internal admin" value="true"/>
          |    <property as="xs:integer" name="oxf.fr.summary.page-size.*.*"            profiles="internal"       value="100"/>
          |    <property as="xs:string"  name="oxf.fr.permissions.hr.onboarding"        profiles="internal"       value="{}"/>
          |</properties>""".stripMargin

      val inputPropsDoc = IOSupport.readOrbeonDom(inputPropsXml)
      val configDoc     = FormRunnerConfiguration.propertiesDomToConfigurationDom(inputPropsDoc)
      val configRoot    = configDoc.getRootElement

      // 1. Check <app-form-overrides> contains the 2 profile-capable overrides plus the auto-materialized 0-override parent rows (hr / * and hr / onboarding)
      val overrides = configRoot.element("app-form-overrides").elements("override")
      assert(overrides.size == 4)

      val firstOverride = overrides.head
      assert(firstOverride.attributeValue("app") == "*")
      assert(firstOverride.attributeValue("form") == "*")
      assert(firstOverride.attributeValue("profiles") == "internal")
      val editBarElem = firstOverride.element("detail-buttons").elements("bar").find(_.attributeValue("name") == "edit").get
      assert(editBarElem.attributeValue("override") == "true")
      assert(editBarElem.attributeValue("value") == "save-final pdf")

      val parentHrOverride = overrides(1)
      assert(parentHrOverride.attributeValue("app") == "hr")
      assert(parentHrOverride.attributeValue("form") == "*")
      assert(parentHrOverride.attributeValue("profiles") == "")

      val parentFormOverride = overrides(2)
      assert(parentFormOverride.attributeValue("app") == "hr")
      assert(parentFormOverride.attributeValue("form") == "onboarding")
      assert(parentFormOverride.attributeValue("profiles") == "")

      val secondOverride = overrides(3)
      assert(secondOverride.attributeValue("app") == "hr")
      assert(secondOverride.attributeValue("form") == "onboarding")
      assert(secondOverride.attributeValue("profiles") == "internal admin")
      val barcodeElem = secondOverride.element("curated").element("pdf").element("pdf-barcode")
      assert(barcodeElem.attributeValue("override") == "true")
      assert(barcodeElem.attributeValue("value") == "true")
      assert(barcodeElem.attributeValue("has-profiles") == "true")

      // 2. Check non-profile curated properties with profiles="..." fall back to <custom-properties>
      val customProps = configRoot.element("custom-properties").elements("property")
      assert(customProps.size == 2)
      assert(customProps.map(_.attributeValue("name")).toSet == Set("oxf.fr.summary.page-size.*.*", "oxf.fr.permissions.hr.onboarding"))

      // 3. Round-trip back to <properties>
      val roundTripPropsDoc = FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
      val defs              = PropertyStore.parseToPropertyDefinitions(roundTripPropsDoc).asScala
      assert(defs.size == 4)

      val byName = defs.map(d => d.getName -> d).toMap
      assert(byName("oxf.fr.detail.buttons.*.*").getProfiles.asScala.toList == List("internal"))
      assert(byName("oxf.fr.detail.buttons.*.*").getValue == "save-final pdf")
      assert(byName("oxf.fr.detail.pdf.barcode.hr.onboarding").getProfiles.asScala.toList == List("internal", "admin"))
      assert(byName("oxf.fr.detail.pdf.barcode.hr.onboarding").getValue == "true")
      assert(byName("oxf.fr.summary.page-size.*.*").getProfiles.asScala.toList == List("internal"))
      assert(byName("oxf.fr.permissions.hr.onboarding").getProfiles.asScala.toList == List("internal"))
    }

    it("must round-trip global and app/form Form Runner and XBL component resource overrides, including HTML flags") {
      val inputPropsXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          |    <property as="xs:string"  name="oxf.fr.resource.*.*.en.detail.messages.save-success"         value="&lt;b&gt;Saved!&lt;/b&gt;"/>
          |    <property as="xs:boolean" name="oxf.fr.resource.*.*.en.detail.messages.save-success.html"    value="true"/>
          |    <property as="xs:string"  name="oxf.fr.resource.*.*.en.xbl.fr:content-filter.alert"          value="Inappropriate content."/>
          |    <property as="xs:string"  name="oxf.fr.resource.acme.order.fr.buttons.save-final"            value="Enregistrer la commande"/>
          |    <property as="xs:string"  name="oxf.fr.resource.acme.order.fr.xbl.fr:attachment.empty"       value="Aucun fichier joint"/>
          |</properties>""".stripMargin

      val inputPropsDoc = IOSupport.readOrbeonDom(inputPropsXml)
      val configDoc     = FormRunnerConfiguration.propertiesDomToConfigurationDom(inputPropsDoc)
      val configRoot    = configDoc.getRootElement

      // 1. Check global <resources>
      val globalMessages = configRoot.element("resources").elements("message")
      assert(globalMessages.size == 2)

      val msg1 = globalMessages.head
      assert(msg1.attributeValue(org.orbeon.oxf.xml.XMLConstants.XML_LANG_QNAME) == "en")
      assert(msg1.attributeValue("name") == "detail.messages.save-success")
      assert(msg1.attributeValue("html") == "true")
      assert(msg1.getText == "<b>Saved!</b>")

      val msg2 = globalMessages(1)
      assert(msg2.attributeValue(org.orbeon.oxf.xml.XMLConstants.XML_LANG_QNAME) == "en")
      assert(msg2.attributeValue("name") == "xbl.fr:content-filter.alert")
      assert(msg2.attributeValue("html") == "false")
      assert(msg2.getText == "Inappropriate content.")

      // 2. Check app/form <override><resources> (with auto-materialized acme / * parent row before acme / order)
      val overrides = configRoot.element("app-form-overrides").elements("override")
      assert(overrides.size == 2)
      val acmeApp = overrides.head
      assert(acmeApp.attributeValue("app") == "acme")
      assert(acmeApp.attributeValue("form") == "*")
      val acmeOrder = overrides(1)
      assert(acmeOrder.attributeValue("app") == "acme")
      assert(acmeOrder.attributeValue("form") == "order")
      val acmeMessages = acmeOrder.element("resources").elements("message")
      assert(acmeMessages.size == 2)
      assert(acmeMessages.head.attributeValue("name") == "buttons.save-final")
      assert(acmeMessages.head.getText == "Enregistrer la commande")
      assert(acmeMessages(1).attributeValue("name") == "xbl.fr:attachment.empty")
      assert(acmeMessages(1).getText == "Aucun fichier joint")

      // 3. Round-trip back to <properties>
      val roundTripPropsDoc = FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
      val defs              = PropertyStore.parseToPropertyDefinitions(roundTripPropsDoc).asScala
      assert(defs.size == 5)

      val byName = defs.map(d => d.getName -> d).toMap
      assert(byName("oxf.fr.resource.*.*.en.detail.messages.save-success").getValue == "<b>Saved!</b>")
      assert(byName("oxf.fr.resource.*.*.en.detail.messages.save-success.html").getValue == "true")
      assert(byName("oxf.fr.resource.*.*.en.detail.messages.save-success.html").getType == "boolean")
      assert(byName("oxf.fr.resource.*.*.en.xbl.fr:content-filter.alert").getValue == "Inappropriate content.")
      assert(byName("oxf.fr.resource.*.*.en.xbl.fr:content-filter.alert").getNamespaces.get("fr") == "http://orbeon.org/oxf/xml/form-runner")
      assert(byName("oxf.fr.resource.acme.order.fr.buttons.save-final").getValue == "Enregistrer la commande")
      assert(byName("oxf.fr.resource.acme.order.fr.xbl.fr:attachment.empty").getValue == "Aucun fichier joint")
    }

    it("must validate JSON strings via isValidJson and normalize home-table-link-to selection whitespace") {
      assert(FormRunnerConfiguration.isValidJson(""))
      assert(FormRunnerConfiguration.isValidJson("   "))
      assert(FormRunnerConfiguration.isValidJson("""{"apps": []}"""))
      assert(FormRunnerConfiguration.isValidJson("""[{"label": "Prod", "url": "https://example.org/fr"}]"""))
      assert(! FormRunnerConfiguration.isValidJson("{bad json"))
      assert(! FormRunnerConfiguration.isValidJson("[1, 2,]"))

      val propsDoc =
        IOSupport.readOrbeonDom(
          """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
            |    <property as="xs:string" name="oxf.fr.home.table.link-to" value="  new   summary "/>
            |</properties>""".stripMargin
        )
      val configDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(propsDoc)
      val linkToElem = configDoc.getRootElement.element("curated").element("admin").element("home-table-link-to")
      assert(linkToElem.attributeValue("override") == "true")
      assert(linkToElem.attributeValue("selection") == "new summary")
    }

    it("must round-trip LandingCardsConfigXml across all card types, localization modes, and legacy tokens") {
      val complexCards = List(
        LandingCard.QuickLinks(),
        LandingCard.QuickLinks(
          title       = Some(LocalizedString.ByLanguage(Map("_" -> "Team Links"))),
          description = Some(LocalizedString.ByLanguage(Map("en" -> "Shortcuts", "fr" -> "Raccourcis"))),
          links       = List(QuickLinkToken.FormBuilderNew, QuickLinkToken.FormsAdmin),
          layout      = Some(QuickLinksLayout.List)
        ),
        LandingCard.PublishedForms(
          title       = LocalizedString.ByLanguage(Map("_" -> "HR Forms")),
          description = None,
          thumbnail   = None,
          app         = Some("hr"),
          linkTo      = List(LinkTo.Summary, LinkTo.New),
          sort        = Some((SortBy.Title, Some(SortDirection.Ascending)))
        ),
        LandingCard.PublishedForms(
          title       = LocalizedString.ByResource("landing.titles.published-forms"),
          description = Some(LocalizedString.ByResource("landing.descriptions.published-forms")),
          thumbnail   = Some("https://example.org/custom-icon.svg"),
          app         = None,
          excludeApps = List("orbeon", "orbeon-features"),
          linkTo      = List(LinkTo.New),
          sort        = Some((SortBy.LastModified, None))
        ),
        LandingCard.FormData(
          title       = None,
          description = None,
          thumbnail   = None,
          app         = "orbeon",
          form        = "bookshelf",
          version     = Some(2)
        ),
        LandingCard.FormData(
          title       = Some(LocalizedString.ByLanguage(Map("en" -> "Orders", "fr" -> "Commandes"))),
          description = Some(LocalizedString.ByLanguage(Map("_" -> "Recent orders"))),
          thumbnail   = Some("/apps/fr/style/images/orbeon/book.svg"),
          app         = "acme",
          form        = "order",
          version     = None
        )
      )

      val inputJson   = LandingCardsJSON.serializeToJson(complexCards).spaces2
      val editorDom   = LandingCardsConfigXml.toEditorDom(inputJson, "")
      val outputCards = LandingCardsConfigXml.fromEditorDom(editorDom)
      assert(outputCards == complexCards)
      assert(LandingCardsConfigXml.isValidLandingCards(LandingCardsConfigXml.toJsonString(editorDom)))

      // Legacy tokens must upgrade cleanly into structured editor cards
      val legacyDom   = LandingCardsConfigXml.toEditorDom("quick-links admin orbeon/bookshelf/1", "")
      val legacyCards = LandingCardsConfigXml.fromEditorDom(legacyDom)
      assert(legacyCards.size == 3)

      // Validation checks
      assert(FormRunnerConfiguration.isValidLandingCards(""))
      assert(FormRunnerConfiguration.isValidLandingCards("[]"))
      assert(! FormRunnerConfiguration.isValidLandingCards("""[{"card-type": "published-forms", "title": {"_": "   "}}]"""))
      assert(! FormRunnerConfiguration.isValidLandingCards("""[{"card-type": "form-data", "app": "orbeon", "form": ""}]"""))
      assert(! FormRunnerConfiguration.isValidLandingCards("""[{"card-type": "form-data", "app": "bad slug!", "form": "bookshelf"}]"""))
      assert(! FormRunnerConfiguration.isValidLandingCards("""[{"card-type": "published-forms", "title": "t", "exclude-apps": "bad/slug"}]"""))

      assert(FormRunnerConfiguration.isValidPermissionsJson(""))
      assert(FormRunnerConfiguration.isValidPermissionsJson("{}"))
      assert(FormRunnerConfiguration.isValidPermissionsJson("""{"anyone": ["create"], "anyone-with-token": ["read"], "any-authenticated-user": ["read"], "roles": {"clerk": ["read", "list"]}}"""))
      assert(! FormRunnerConfiguration.isValidPermissionsJson("""{"anybody": ["create"]}"""))
      assert(! FormRunnerConfiguration.isValidPermissionsJson("""{"roles": {"": ["read"]}}"""))
    }

    it("must auto-create 0-override parent Application rows, sort scopes in canonical tree order, preserve unique @id attributes, and omit empty parent rows on save") {
      val inputPropsXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |    <property as="xs:string" name="oxf.fr.default-language.zeta.claim"   value="es"/>
          |    <property as="xs:string" name="oxf.fr.default-language.acme.order"   value="fr"/>
          |    <property as="xs:string" name="oxf.fr.detail.buttons.acme.w4"        profiles="admin"    value="pdf"/>
          |    <property as="xs:string" name="oxf.fr.detail.buttons.acme.*"         profiles="admin"    value="save-final"/>
          |    <property as="xs:string" name="oxf.fr.detail.buttons.acme.quote"     profiles="external" value="send"/>
          |    <property as="xs:string" name="oxf.fr.default-language.acme.invoice" value="de"/>
          |    <property as="xs:string" name="oxf.fr.detail.buttons.solo.*"         profiles="abc"      value="save-final"/>
          |    <property as="xs:string" name="oxf.fr.detail.buttons.*.*"            profiles="internal" value="pdf"/>
          |</properties>""".stripMargin

      val configDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(IOSupport.readOrbeonDom(inputPropsXml))
      val overridesElem = configDoc.getRootElement.element("app-form-overrides")
      val initialScopes =
        overridesElem.elements("override").map { el =>
          (el.attributeValue("app"), el.attributeValue("form"), el.attributeValue("profiles"))
        }.toList

      // Profiled app overrides indent under their unprofiled (app / *) parent, and profiled form overrides
      // indent under their unprofiled (app / form) parent (with 0-override parents auto-materialized as needed)
      assert(initialScopes == List(
        ("*",    "*",       "internal"),
        ("acme", "*",       ""),
        ("acme", "*",       "admin"),
        ("acme", "invoice", ""),
        ("acme", "order",   ""),
        ("acme", "quote",   ""),
        ("acme", "quote",   "external"),
        ("acme", "w4",      ""),
        ("acme", "w4",      "admin"),
        ("solo", "*",       ""),
        ("solo", "*",       "abc"),
        ("zeta", "*",       ""),
        ("zeta", "claim",   "")
      ))

      val initialIds = overridesElem.elements("override").map(_.attributeValue("id")).toList
      assert(initialIds.forall(_.nonEmpty))
      assert(initialIds.distinct.size == initialIds.size)

      // Inserting a new form override with an explicit @id must preserve that @id even when a parent app row is synthesized before it
      val templateOverride = configDoc.getRootElement.element("templates").element("override").createCopy
      templateOverride.addAttribute("id", "scope-99")
      templateOverride.addAttribute("app", "beta")
      templateOverride.addAttribute("form", "survey")
      templateOverride.addAttribute("profiles", "")
      overridesElem.add(templateOverride)

      FormRunnerConfiguration.normalizeOverridesDom(configDoc)

      val afterInsert = overridesElem.elements("override").toList
      val betaApp     = afterInsert.find(el => el.attributeValue("app") == "beta" && el.attributeValue("form") == "*").get
      val betaSurvey  = afterInsert.find(el => el.attributeValue("app") == "beta" && el.attributeValue("form") == "survey").get
      assert(afterInsert.indexOf(betaApp) < afterInsert.indexOf(betaSurvey))
      assert(betaSurvey.attributeValue("id") == "scope-99")
      assert(betaApp.attributeValue("id") != "scope-99")
      assert(afterInsert.map(_.attributeValue("id")).distinct.size == afterInsert.size)

      // Round-tripping back to <properties> must emit only the 8 overridden properties (zero noise from 0-override rows)
      val roundTripPropsDoc = FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
      val defs              = PropertyStore.parseToPropertyDefinitions(roundTripPropsDoc).asScala
      assert(defs.size == 8)
    }

    it("must convert fr:quantity data sizes to exact integer bytes and decompose saved byte values cleanly") {
      assert(FormRunnerConfiguration.dataSizeQuantityToBytesOpt("10", "MB").contains(10_000_000L))
      assert(FormRunnerConfiguration.dataSizeQuantityToBytesOpt("1.5", "MB").contains(1_500_000L))
      assert(FormRunnerConfiguration.dataSizeQuantityToBytesOpt("500", "KB").contains(500_000L))
      assert(FormRunnerConfiguration.dataSizeQuantityToBytesOpt("2", "GB").contains(2_000_000_000L))
      assert(FormRunnerConfiguration.dataSizeQuantityToBytesOpt("0", "B").contains(0L))
      assert(FormRunnerConfiguration.dataSizeQuantityToBytesOpt("0.5", "B").isEmpty)
      assert(FormRunnerConfiguration.dataSizeQuantityToBytesOpt("-5", "MB").isEmpty)

      assert(FormRunnerConfiguration.bytesToDisplayQuantity(10_000_000L) == ("10", "MB"))
      assert(FormRunnerConfiguration.bytesToDisplayQuantity(1_500_000L) == ("1.5", "MB"))
      assert(FormRunnerConfiguration.bytesToDisplayQuantity(500_000L) == ("500", "KB"))
      assert(FormRunnerConfiguration.bytesToDisplayQuantity(2_000_000_000L) == ("2", "GB"))
      assert(FormRunnerConfiguration.bytesToDisplayQuantity(1_048_576L) == ("1048576", "B"))

      val propsDoc =
        IOSupport.readOrbeonDom(
          """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
            |    <property as="xs:string" name="oxf.fr.detail.attachment.max-size-per-file.*.*"              value="10000000"/>
            |    <property as="xs:string" name="oxf.fr.detail.attachment.max-size-aggregate-per-control.*.*" value="1048576"/>
            |    <property as="xs:string" name="oxf.fr.detail.attachment.max-size-aggregate-per-form.*.*"    value="-1"/>
            |    <property as="xs:string" name="oxf.xforms.cache.live-documents.max-size-bytes"              value="256000000"/>
            |</properties>""".stripMargin
        )
      val configDoc     = FormRunnerConfiguration.propertiesDomToConfigurationDom(propsDoc)
      val attachmentsEl = configDoc.getRootElement.element("curated").element("attachments")
      val perFileEl     = attachmentsEl.element("attachment-max-size-per-file")
      assert(perFileEl.element("mode").getText == "size")
      assert(perFileEl.element("quantity").getText == "10")
      assert(perFileEl.element("quantity").attributeValue("unit") == "MB")

      val perCtrlEl = attachmentsEl.element("attachment-max-size-aggregate-per-control")
      assert(perCtrlEl.element("mode").getText == "size")
      assert(perCtrlEl.element("quantity").getText == "1048576")
      assert(perCtrlEl.element("quantity").attributeValue("unit") == "B")

      val perFormEl = attachmentsEl.element("attachment-max-size-aggregate-per-form")
      assert(perFormEl.element("mode").getText == "unlimited")
      assert(perFormEl.attributeValue("value") == "-1")

      val docsCacheEl = configDoc.getRootElement.element("curated").element("caches").element("cache-documents-max-size-bytes")
      assert(docsCacheEl.element("mode").getText == "size")
      assert(docsCacheEl.element("quantity").getText == "256")
      assert(docsCacheEl.element("quantity").attributeValue("unit") == "MB")
      assert(docsCacheEl.attributeValue("value") == "256000000")
    }

    it("maps toc-min-sections magic values (-2, -1, >=0) to structured mode and count elements") {
      val unsetDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(
        IOSupport.readOrbeonDom("""<properties xmlns:xs="http://www.w3.org/2001/XMLSchema"/>""")
      )
      val unsetToc = unsetDoc.getRootElement.element("curated").element("detail").element("toc-min-sections")
      assert(unsetToc.attributeValue("override") == "false")
      assert(unsetToc.element("mode").getText == "unset")
      assert(unsetToc.element("count").getText == "")

      val disabledDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(
        IOSupport.readOrbeonDom(
          """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
            |    <property as="xs:integer" name="oxf.fr.detail.toc.min-sections.*.*" value="-1"/>
            |</properties>""".stripMargin
        )
      )
      val disabledToc = disabledDoc.getRootElement.element("curated").element("detail").element("toc-min-sections")
      assert(disabledToc.attributeValue("override") == "true")
      assert(disabledToc.element("mode").getText == "disabled")
      assert(disabledToc.attributeValue("value") == "-1")

      val countDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(
        IOSupport.readOrbeonDom(
          """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
            |    <property as="xs:integer" name="oxf.fr.detail.toc.min-sections.*.*" value="3"/>
            |</properties>""".stripMargin
        )
      )
      val countToc = countDoc.getRootElement.element("curated").element("detail").element("toc-min-sections")
      assert(countToc.attributeValue("override") == "true")
      assert(countToc.element("mode").getText == "min-sections")
      assert(countToc.element("count").getText == "3")
    }

    it("must discover XBL custom control settings and round-trip global, app/form, and profiled overrides") {
      val catalog = ControlSettingsSupport.currentCatalog()
      val qNames  = catalog.byQName.keySet

      assert(qNames.contains("fr:number"))
      assert(qNames.contains("fr:currency"))
      assert(qNames.contains("fr:percentage"))
      assert(qNames.contains("fr:number-stepper"))
      assert(qNames.contains("fr:attachment"))
      assert(qNames.contains("fr:date"))
      assert(qNames.contains("fr:dropdown-select1"))
      assert(qNames.contains("fr:dropdown-select1-search"))
      assert(qNames.contains("fr:phone"))
      assert(qNames.contains("fr:us-ssn"))
      assert(! qNames.contains("fr:databound-select1"))
      assert(! qNames.contains("fr:databound-select1-search"))
      assert(! qNames.contains("fr:databound-select-search"))
      assert(! qNames.contains("fr:open-select1-search"))

      val inputPropsXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |  <property as="xs:string"  name="oxf.xforms.xbl.fr.number.prefix"                             value="$"/>
          |  <property as="xs:string"  name="oxf.xforms.xbl.fr.number.digits-after-decimal.*.*"           value="2"/>
          |  <property as="xs:boolean" name="oxf.xforms.xbl.fr.number.round-when-formatting.*.*"          value="true"/>
          |  <property as="xs:string"  name="oxf.xforms.xbl.fr.dropdown-select1.pdf-appearance.*.*"       value="full"/>
          |  <property as="xs:string"  name="oxf.xforms.xbl.fr.attachment.upload-error-appearance.*.*"    value="inline"/>
          |  <property as="xs:string"  name="oxf.xforms.xbl.fr.number.grouping-separator.acme.order"      value=""/>
          |  <property as="xs:string"  name="oxf.xforms.xbl.fr.us-ssn.edit-format.acme.*" profiles="ext"  value="obscured"/>
          |</properties>""".stripMargin

      val propsDoc   = IOSupport.readOrbeonDom(inputPropsXml)
      val configDoc  = FormRunnerConfiguration.propertiesDomToConfigurationDom(propsDoc)
      val configRoot = configDoc.getRootElement

      // Must not fall into <custom-properties>
      val customProps = configRoot.element("custom-properties").elements("property")
      assert(customProps.size == 1 && customProps.head.attributeValue("name") == "")

      val globalCs     = configRoot.element("control-settings")
      val globalNumber = globalCs.elements.find(_.getQualifiedName == "fr:number").get
      assert(globalNumber.attributeValue("prefix") == "$")
      assert(globalNumber.attributeValue("digits-after-decimal") == "2")
      assert(globalNumber.attributeValue("round-when-formatting") == "true")

      val globalDropdown = globalCs.elements.find(_.getQualifiedName == "fr:dropdown-select1").get
      assert(globalDropdown.attributes.exists(a => a.getQualifiedName == "fr:pdf-appearance" && a.getValue == "full"))

      val globalAttach = globalCs.elements.find(_.getQualifiedName == "fr:attachment").get
      assert(globalAttach.attributeValue("upload-error-appearance") == "inline")

      val overrides = configRoot.element("app-form-overrides").elements("override")
      val acmeOrder = overrides.find(o => o.attributeValue("app") == "acme" && o.attributeValue("form") == "order").get
      val orderNum  = acmeOrder.element("control-settings").elements.find(_.getQualifiedName == "fr:number").get
      assert(orderNum.attributeValue("grouping-separator") == "")

      val acmeExt = overrides.find(o => o.attributeValue("app") == "acme" && o.attributeValue("form") == "*" && o.attributeValue("profiles") == "ext").get
      val extSsn  = acmeExt.element("control-settings").elements.find(_.getQualifiedName == "fr:us-ssn").get
      assert(extSsn.attributeValue("edit-format") == "obscured")

      // Export back to <properties>
      val exportedDoc   = FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
      val exportedElems = exportedDoc.getRootElement.elements("property")

      def findProp(name: String, profiles: String = "") =
        exportedElems.find(e =>
          e.attributeValue("name") == name &&
          e.attributeValueOpt("profiles").getOrElse("") == profiles
        )

      assert(findProp("oxf.xforms.xbl.fr.number.prefix.*.*").exists(e => e.attributeValue("as") == "xs:string" && e.attributeValue("value") == "$"))
      assert(findProp("oxf.xforms.xbl.fr.number.digits-after-decimal.*.*").exists(e => e.attributeValue("as") == "xs:string" && e.attributeValue("value") == "2"))
      assert(findProp("oxf.xforms.xbl.fr.number.round-when-formatting.*.*").exists(e => e.attributeValue("as") == "xs:boolean" && e.attributeValue("value") == "true"))
      assert(findProp("oxf.xforms.xbl.fr.dropdown-select1.pdf-appearance.*.*").exists(_.attributeValue("value") == "full"))
      assert(findProp("oxf.xforms.xbl.fr.attachment.upload-error-appearance.*.*").exists(_.attributeValue("value") == "inline"))
      assert(findProp("oxf.xforms.xbl.fr.number.grouping-separator.acme.order").exists(e => e.attributeValue("as") == "xs:string" && e.attributeValue("value") == ""))
      assert(findProp("oxf.xforms.xbl.fr.us-ssn.edit-format.acme.*", "ext").exists(_.attributeValue("value") == "obscured"))

      // Verify ComponentParamSupport scoped empty-string handling ("No separator" vs unscoped empty default)
      val directNum = Some(org.orbeon.dom.QName("number", org.orbeon.dom.Namespace("fr", "http://orbeon.org/oxf/xml/form-runner")))
      val propLookup: String => Option[org.orbeon.saxon.value.AtomicValue] = {
        case "oxf.xforms.xbl.fr.number.grouping-separator.acme.order" => Some(org.orbeon.saxon.value.StringValue.EMPTY_STRING)
        case "oxf.xforms.xbl.fr.number.digits-after-decimal"          => Some(org.orbeon.saxon.value.StringValue.EMPTY_STRING)
        case _                                                        => None
      }
      val scopedEmpty =
        org.orbeon.oxf.xforms.function.xxforms.ComponentParamSupport.fromProperties(
          paramName      = org.orbeon.dom.QName("grouping-separator"),
          paramSuffix    = List("acme", "order"),
          directNameOpt  = directNum,
          property       = propLookup,
          filterNonEmpty = false
        )
      assert(scopedEmpty.exists(_.getStringValue == ""))

      val unscopedEmpty =
        org.orbeon.oxf.xforms.function.xxforms.ComponentParamSupport.fromProperties(
          paramName      = org.orbeon.dom.QName("digits-after-decimal"),
          paramSuffix    = Nil,
          directNameOpt  = directNum,
          property       = propLookup,
          filterNonEmpty = true
        )
      assert(unscopedEmpty.isEmpty)
    }

    it("must round-trip detail-buttons bars, per-button visible/enabled/loading-indicator rules, and close.uri across scopes while preserving wildcards and shortcuts") {
      val inputPropsXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |    <property as="xs:string" name="oxf.fr.detail.buttons.*.*"                            value="summary pdf|tiff save-final review"/>
          |    <property as="xs:string" name="oxf.fr.detail.buttons.view.*.*"                       value="edit pdf"/>
          |    <property as="xs:anyURI" name="oxf.fr.detail.close.uri.*.*"                          value="/fr/"/>
          |    <property as="xs:string" name="oxf.fr.detail.button.review.enabled.*.*"              value="fr:is-wizard-last-page()"/>
          |    <property as="xs:string" name="oxf.fr.detail.loading-indicator.save-final.*.*"       value="modal"/>
          |    <property as="xs:string" name="oxf.fr.detail.buttons.acme.w9"                        value=""/>
          |    <property as="xs:string" name="oxf.fr.detail.buttons.inner.acme.w9"                  value="wizard-prev wizard-next review"/>
          |    <property as="xs:string" name="oxf.fr.detail.button.approve.visible.acme.order"      profiles="internal" value="fr:user-roles() = 'manager'"/>
          |    <property as="xs:string" name="oxf.fr.detail.loading-indicator.approve.acme.order"   profiles="internal" value="inline"/>
          |    <property as="xs:anyURI" name="oxf.fr.detail.close.uri.acme.order"                   value="/acme/dashboard"/>
          |    <property as="xs:string" name="oxf.fr.detail.button.*.visible.*.*"                   value="fr:owns-lease-or-none-required()"/>
          |    <property as="xs:string" name="oxf.fr.detail.button.lease.show-in-view-mode.visible.*.*" value="not(fr:is-embedded())"/>
          |    <property as="xs:string" name="oxf.fr.detail.button.keyboard-shortcut.save-final"    value="⌘S"/>
          |    <property as="xs:string" name="oxf.fr.detail.buttons.orbeon.builder"                 value="summary save"/>
          |</properties>""".stripMargin

      val configDoc  = FormRunnerConfiguration.propertiesDomToConfigurationDom(IOSupport.readOrbeonDom(inputPropsXml))
      val configRoot = configDoc.getRootElement

      // 1. Global <detail-buttons>
      val globalDb = configRoot.element("detail-buttons")
      assert(globalDb.attributeValue("close-uri-override") == "true")
      assert(globalDb.attributeValue("close-uri") == "/fr/")
      val globalBars = globalDb.elements("bar").map(b => b.attributeValue("name") -> (b.attributeValue("override"), b.attributeValue("value"))).toMap
      assert(globalBars("edit")  == ("true",  "summary pdf|tiff save-final review"))
      assert(globalBars("view")  == ("true",  "edit pdf"))
      assert(globalBars("inner") == ("false", ""))
      val globalRules = globalDb.elements("button").map(b => b.attributeValue("name") -> b).toMap
      assert(globalRules("review").attributeValue("enabled-override") == "true")
      assert(globalRules("review").attributeValue("enabled") == "fr:is-wizard-last-page()")
      assert(globalRules("save-final").attributeValue("loading-override") == "true")
      assert(globalRules("save-final").attributeValue("loading-indicator") == "modal")

      // 2. Wildcards, multi-segment lease rules, keyboard shortcuts, and protected forms stay in <custom-properties>
      val customNames = configRoot.element("custom-properties").elements("property").map(_.attributeValue("name")).toSet
      assert(customNames == Set(
        "oxf.fr.detail.button.*.visible.*.*",
        "oxf.fr.detail.button.lease.show-in-view-mode.visible.*.*",
        "oxf.fr.detail.button.keyboard-shortcut.save-final",
        "oxf.fr.detail.buttons.orbeon.builder"
      ))

      // 3. Round-trip back to <properties>
      val roundTripDoc = FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
      val defs         = PropertyStore.parseToPropertyDefinitions(roundTripDoc).asScala
      assert(defs.size == 14)

      val byNameAndProfile = defs.map(d => (d.getName, d.getProfiles.asScala.toList) -> d).toMap
      assert(byNameAndProfile(("oxf.fr.detail.buttons.*.*", Nil)).getValue == "summary pdf|tiff save-final review")
      assert(byNameAndProfile(("oxf.fr.detail.close.uri.*.*", Nil)).getValue.toString == "/fr/")
      assert(byNameAndProfile(("oxf.fr.detail.button.review.enabled.*.*", Nil)).getValue == "fr:is-wizard-last-page()")
      assert(byNameAndProfile(("oxf.fr.detail.loading-indicator.save-final.*.*", Nil)).getValue == "modal")
      assert(byNameAndProfile(("oxf.fr.detail.buttons.acme.w9", Nil)).getValue == "")
      assert(byNameAndProfile(("oxf.fr.detail.buttons.inner.acme.w9", Nil)).getValue == "wizard-prev wizard-next review")
      assert(byNameAndProfile(("oxf.fr.detail.button.approve.visible.acme.order", List("internal"))).getValue == "fr:user-roles() = 'manager'")
      assert(byNameAndProfile(("oxf.fr.detail.loading-indicator.approve.acme.order", List("internal"))).getValue == "inline")
      assert(byNameAndProfile(("oxf.fr.detail.close.uri.acme.order", Nil)).getValue.toString == "/acme/dashboard")
    }

    it("must parse and compose button labels with Font Awesome icons losslessly and manipulate split-button bar tokens") {
      // Standard icon + text
      val parsedSave = ButtonsEditorUI.parseButtonLabel("""<i class="fa fa-fw fa-hdd-o"></i> Save &amp; Close""", isHtml = true)
      assert(parsedSave == ButtonsEditorUI.ParsedButtonLabel("structured", "fa-hdd-o", "Save & Close"))
      assert(ButtonsEditorUI.composeButtonLabel("fa-hdd-o", "Save & Close") == ("""<i class="fa fa-fw fa-hdd-o"></i> Save &amp; Close""", true))

      // Icon-only button (e.g. collapse-all)
      val parsedIconOnly = ButtonsEditorUI.parseButtonLabel("""<i class="fa fa-fw fa-compress"></i>""", isHtml = true)
      assert(parsedIconOnly == ButtonsEditorUI.ParsedButtonLabel("structured", "fa-compress", ""))
      assert(ButtonsEditorUI.composeButtonLabel("fa-compress", "") == ("""<i class="fa fa-fw fa-compress"></i>""", true))

      // Plain non-HTML label
      val parsedPlain = ButtonsEditorUI.parseButtonLabel("Submit Order", isHtml = false)
      assert(parsedPlain == ButtonsEditorUI.ParsedButtonLabel("structured", "", "Submit Order"))
      assert(ButtonsEditorUI.composeButtonLabel("", "Submit Order") == ("Submit Order", false))

      // Complex arbitrary HTML preserved in raw-html mode
      val rawComplex = """<span class="custom-btn"><b>Approve</b> <em>Now</em></span>"""
      val parsedRaw  = ButtonsEditorUI.parseButtonLabel(rawComplex, isHtml = true)
      assert(parsedRaw == ButtonsEditorUI.ParsedButtonLabel("raw-html", "", rawComplex))

      // Bar token parsing, split buttons, containment, and coordinated rename
      val parsedItems = ButtonsEditorUI.parseBarTokensXml("home pdf|tiff save-final review")
      assert(ButtonsEditorUI.serializeBarItems(parsedItems) == "home pdf|tiff save-final review")
      assert(ButtonsEditorUI.barContainsButton("home pdf|tiff save-final", "tiff"))
      assert(! ButtonsEditorUI.barContainsButton("home pdf|tiff save-final", "approve"))
      assert(ButtonsEditorUI.renameButtonInBarValue("home pdf|approve save-final", "approve", "approve-final") == "home pdf|approve-final save-final")
    }

    it("must decompose and validate autosave-delay, attachment-max-files, cache idle durations, PDF header/footer JSON, and timezones") {
      // 1. Timezone catalog
      val tzIds = FormRunnerConfiguration.availableTimezoneIds()
      assert(tzIds.headOption.contains("UTC"))
      assert(tzIds.contains("America/Los_Angeles"))
      assert(tzIds.contains("Europe/Zurich"))

      // 2. Autosave quantity helpers
      assert(FormRunnerConfiguration.isValidAutosaveQuantity("5", "s"))
      assert(FormRunnerConfiguration.autosaveQuantityToMillis("2.5", "s") == "2500")
      assert(FormRunnerConfiguration.autosaveQuantityToMillis("2", "min") == "120000")
      assert(! FormRunnerConfiguration.isValidAutosaveQuantity("0", "s"))
      assert(! FormRunnerConfiguration.isValidAutosaveQuantity("-3", "s"))
      assert(! FormRunnerConfiguration.isValidAutosaveQuantity("0.0001", "s"))

      // 3. Cache idle quantity helpers
      assert(FormRunnerConfiguration.isValidCacheIdleQuantity("45", "m"))
      assert(FormRunnerConfiguration.cacheIdleQuantityToString("45", "m") == "45m")
      assert(FormRunnerConfiguration.cacheIdleQuantityToString("2", "h") == "2h")
      assert(! FormRunnerConfiguration.isValidCacheIdleQuantity("0", "m"))
      assert(! FormRunnerConfiguration.isValidCacheIdleQuantity("1.5", "m"))

      // 4. PDF header/footer JSON validation & formatting
      assert(FormRunnerConfiguration.isValidPdfHeaderFooterJson(""))
      assert(FormRunnerConfiguration.isValidPdfHeaderFooterJson("""{"pages":{"all":{"header":{"left":"none"}}},"parameters":{}}"""))
      assert(! FormRunnerConfiguration.isValidPdfHeaderFooterJson("{invalid"))
      assert(! FormRunnerConfiguration.isValidPdfHeaderFooterJson("[1, 2, 3]"))
      assert(! FormRunnerConfiguration.isValidPdfHeaderFooterJson("""{"pages":{"invalid-page-type":{}},"parameters":{}}"""))
      assert(FormRunnerConfiguration.formatJson("""{"a":1}""").contains("\n"))

      // 5. XML decomposition for autosave-delay, attachment-max-files-per-control, and cache-*-max-idle
      val propsXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |    <property as="xs:integer" name="oxf.fr.detail.autosave-delay.*.*" value="0"/>
          |    <property as="xs:integer" name="oxf.fr.detail.autosave-delay.acme.order" value="120000"/>
          |    <property as="xs:string"  name="oxf.fr.detail.attachment.max-files-per-control.*.*" value="-1"/>
          |    <property as="xs:string"  name="oxf.fr.detail.attachment.max-files-per-control.acme.order" value="5"/>
          |    <property as="xs:string"  name="oxf.xforms.cache.live-documents.max-idle" value="PT2H"/>
          |</properties>""".stripMargin

      val configDoc  = FormRunnerConfiguration.propertiesDomToConfigurationDom(IOSupport.readOrbeonDom(propsXml))
      val configRoot = configDoc.getRootElement

      val globalAutosave = configRoot.element("curated").element("detail").element("autosave-delay")
      assert(globalAutosave.attributeValue("override") == "true")
      assert(globalAutosave.attributeValue("value") == "0")
      assert(globalAutosave.element("mode").getText == "disabled")

      val globalMaxFiles = configRoot.element("curated").element("attachments").element("attachment-max-files-per-control")
      assert(globalMaxFiles.attributeValue("override") == "true")
      assert(globalMaxFiles.attributeValue("value") == "-1")
      assert(globalMaxFiles.element("mode").getText == "unlimited")

      val docsIdle = configRoot.element("curated").element("caches").element("cache-documents-max-idle")
      assert(docsIdle.attributeValue("override") == "true")
      assert(docsIdle.attributeValue("value") == "2h")
      assert(docsIdle.element("mode").getText == "timeout")
      assert(docsIdle.element("quantity").getText == "2")
      assert(docsIdle.element("quantity").attributeValue("unit") == "h")

      val acmeOverride = configRoot.element("app-form-overrides").elements("override").find(e => e.attributeValue("app") == "acme" && e.attributeValue("form") == "order").get
      val acmeAutosave = acmeOverride.element("curated").element("detail").element("autosave-delay")
      assert(acmeAutosave.element("mode").getText == "delay")
      assert(acmeAutosave.element("quantity").getText == "2")
      assert(acmeAutosave.element("quantity").attributeValue("unit") == "min")

      val acmeMaxFiles = acmeOverride.element("curated").element("attachments").element("attachment-max-files-per-control")
      assert(acmeMaxFiles.element("mode").getText == "max-files")
      assert(acmeMaxFiles.element("count").getText == "5")
    }

    it("must round-trip and validate MCP, Analytics, Console, Shared Instances Cache, AI Assistant, Form Builder sub-options, and Detail/Appearance settings") {
      // 1. Sample interval & preview devices JSON validators
      assert(FormRunnerConfiguration.isValidSampleIntervalQuantity("5", "s"))
      assert(FormRunnerConfiguration.isValidSampleIntervalQuantity("1000", "ms"))
      assert(! FormRunnerConfiguration.isValidSampleIntervalQuantity("500", "ms"))
      assert(! FormRunnerConfiguration.isValidSampleIntervalQuantity("0", "s"))

      assert(FormRunnerConfiguration.isValidPreviewDevicesJson(""))
      assert(FormRunnerConfiguration.isValidPreviewDevicesJson(FormRunnerConfiguration.DefaultPreviewDevicesJson))
      assert(! FormRunnerConfiguration.isValidPreviewDevicesJson("[]"))
      assert(! FormRunnerConfiguration.isValidPreviewDevicesJson("""[{"id": "p1", "name": "Phone", "width": 400, "height": 800, "category": "watch"}]"""))
      assert(! FormRunnerConfiguration.isValidPreviewDevicesJson("""[{"id": "p1", "name": "Phone", "width": 0, "height": 800, "category": "mobile"}]"""))

      // 2. Round-trip curated properties across mcp, admin, caches, form-builder, navbar, appearance, summary, and detail
      val inputPropsXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |    <property as="xs:boolean" name="oxf.fr.mcp.builder.enable"                                  value="true"/>
          |    <property as="xs:boolean" name="oxf.fr.mcp.builder.token.enable"                            value="false"/>
          |    <property as="xs:boolean" name="oxf.fr.mcp.runner.enable"                                   value="true"/>
          |    <property as="xs:boolean" name="oxf.fr.mcp.runner.token.enable"                             value="true"/>
          |    <property as="xs:integer" name="oxf.fr.mcp.token.validity"                                  value="90"/>
          |    <property as="xs:boolean" name="oxf.fr.analytics.enable"                                    value="true"/>
          |    <property as="xs:string"  name="oxf.fr.analytics.roles.*.*"                                 value="orbeon-admin"/>
          |    <property as="xs:string"  name="oxf.fr.analytics.roles.acme.order"                          value="order-manager"/>
          |    <property as="xs:boolean" name="oxf.fr.analytics.show-usernames"                            value="false"/>
          |    <property as="xs:integer" name="oxf.fr.analytics.max-active-sessions"                       value="2000"/>
          |    <property as="xs:integer" name="oxf.fr.analytics.max-recent-sessions"                       value="10000"/>
          |    <property as="xs:string"  name="oxf.fr.forms-admin.roles"                                   value="forms-admin, release-mgr"/>
          |    <property as="xs:string"  name="oxf.fr.console.roles"                                       value="sre-ops, monitor"/>
          |    <property as="xs:boolean" name="oxf.fr.console.history.enable"                              value="true"/>
          |    <property as="xs:string"  name="oxf.fr.console.history.sample-interval"                     value="10s"/>
          |    <property as="xs:integer" name="oxf.xforms.cache.shared-instances.size"                     value="400"/>
          |    <property as="xs:string"  name="oxf.xforms.cache.shared-instances.max-size-bytes"           value="64000000"/>
          |    <property as="xs:string"  name="oxf.xforms.cache.shared-instances.max-idle"                 value="1h"/>
          |    <property as="xs:boolean" name="oxf.fb.menu.controls"                                       value="false"/>
          |    <property as="xs:boolean" name="oxf.fb.menu.check-form"                                     value="false"/>
          |    <property as="xs:boolean" name="oxf.fb.menu.permissions.token"                              value="false"/>
          |    <property as="xs:boolean" name="oxf.fb.menu.permissions.owner-group"                        value="true"/>
          |    <property as="xs:boolean" name="oxf.fb.menu.permissions.list"                               value="false"/>
          |    <property as="xs:string"  name="oxf.fb.new-form.wizard-steps"                               value="  templates   general-settings "/>
          |    <property as="xs:integer" name="oxf.fb.section.close"                                       value="50"/>
          |    <property as="xs:string"  name="oxf.fr.preview.devices"                                        value="[{&quot;id&quot;:&quot;m1&quot;,&quot;name&quot;:&quot;Mobile&quot;,&quot;width&quot;:390,&quot;height&quot;:844,&quot;category&quot;:&quot;mobile&quot;}]"/>
          |    <property as="xs:boolean" name="oxf.fb.ai.proxy.enable"                                     value="true"/>
          |    <property as="xs:boolean" name="oxf.fb.ai.allow-user-api-key"                               value="false"/>
          |    <property as="xs:boolean" name="oxf.fr.ai.allow-user-api-key"                               value="false"/>
          |    <property as="xs:string"  name="oxf.fb.ai.proxy.model"                                      value="gemini-3.8-pro"/>
          |    <property as="xs:integer" name="oxf.fb.ai.proxy.rate-limit.per-client-per-hour"             value="30"/>
          |    <property as="xs:integer" name="oxf.fb.ai.proxy.max-request-bytes"                          value="256000"/>
          |    <property as="xs:boolean" name="oxf.fr.navbar.admin-menu.enable"                            value="false"/>
          |    <property as="xs:boolean" name="oxf.fr.navbar.search-navigation.enable.*.*"                 value="false"/>
          |    <property as="xs:boolean" name="oxf.fr.navbar.attachment-quota.enable.*.*"                  value="true"/>
          |    <property as="xs:string"  name="oxf.xforms.xbl.fr.section.appearance.*.*"                   value="minimal"/>
          |    <property as="xs:string"  name="oxf.xforms.xbl.fr.grid.appearance.*.*"                      value="minimal"/>
          |    <property as="xs:string"  name="oxf.xforms.xbl.fr.calculated-value.appearance.*.*"          value="minimal"/>
          |    <property as="xs:boolean" name="oxf.fr.detail.show-thumbnail.*.*"                           value="true"/>
          |    <property as="xs:boolean" name="oxf.fr.summary.show-thumbnail.*.*"                          value="true"/>
          |    <property as="xs:string"  name="oxf.fr.summary.bulk-processes.*.*"                          value="delete send"/>
          |    <property as="xs:integer" name="oxf.xforms.session-expiration.trigger"                      value="85"/>
          |    <property as="xs:integer" name="oxf.xforms.session-expiration.margin"                       value="15"/>
          |    <property as="xs:string"  name="oxf.fr.detail.available-from.dateTime.*.*"                  value="2026-01-01T00:00:00Z"/>
          |    <property as="xs:integer" name="oxf.xforms.xbl.fr.error-summary.page-size"                  value="10"/>
          |    <property as="xs:boolean" name="oxf.xforms.xbl.fr.error-summary.visit-value-changed"        value="false"/>
          |    <property as="xs:boolean" name="oxf.xforms.xbl.fr.error-summary.visit-invalid"              value="false"/>
          |    <property as="xs:string"  name="oxf.fr.detail.captcha.location.*.*"                         value="inside-wizard-last-page"/>
          |    <property as="xs:string"  name="oxf.fr.detail.captcha.visible.*.*"                          value="fr:mode() = 'new'"/>
          |</properties>""".stripMargin

      val configDoc  = FormRunnerConfiguration.propertiesDomToConfigurationDom(IOSupport.readOrbeonDom(inputPropsXml))
      val configRoot = configDoc.getRootElement
      val curated    = configRoot.element("curated")

      // Must not leak any curated properties into <custom-properties>
      val customProps = configRoot.element("custom-properties").elements("property")
      assert(customProps.size == 1 && customProps.head.attributeValue("name") == "")

      // Check MCP category placement
      assert(curated.element("mcp").element("fb-mcp-enable").attributeValue("value") == "true")
      assert(curated.element("mcp").element("fb-mcp-token-enable").attributeValue("value") == "false")
      assert(curated.element("mcp").element("fr-mcp-enable").attributeValue("value") == "true")
      assert(curated.element("mcp").element("mcp-token-validity").attributeValue("value") == "90")

      // Check sample-interval quantity decomposition, forms-admin-roles, console-roles, and wizard-steps multi-token selection normalization
      assert(curated.element("admin").element("forms-admin-roles").attributeValue("override") == "true")
      assert(curated.element("admin").element("forms-admin-roles").attributeValue("value") == "forms-admin, release-mgr")
      assert(curated.element("admin").element("console-roles").attributeValue("override") == "true")
      assert(curated.element("admin").element("console-roles").attributeValue("value") == "sre-ops, monitor")
      val sampleIntervalEl = curated.element("admin").element("console-history-sample-interval")
      assert(sampleIntervalEl.attributeValue("override") == "true")
      assert(sampleIntervalEl.element("quantity").getText == "10")
      assert(sampleIntervalEl.element("quantity").attributeValue("unit") == "s")

      val wizardStepsEl = curated.element("form-builder").element("fb-new-form-wizard-steps")
      assert(wizardStepsEl.attributeValue("selection") == "templates general-settings")

      val aiPayloadBytesEl = curated.element("ai").element("fb-ai-max-request-bytes")
      assert(aiPayloadBytesEl.attributeValue("override") == "true")
      assert(aiPayloadBytesEl.attributeValue("value") == "256000")
      assert(curated.element("ai").element("fb-ai-allow-user-api-key").attributeValue("override") == "true")
      assert(curated.element("ai").element("fb-ai-allow-user-api-key").attributeValue("value") == "false")
      assert(curated.element("ai").element("fr-ai-allow-user-api-key").attributeValue("override") == "true")
      assert(curated.element("ai").element("fr-ai-allow-user-api-key").attributeValue("value") == "false")

      val sharedBytesEl = curated.element("caches").element("cache-shared-instances-max-size-bytes")
      assert(sharedBytesEl.element("mode").getText == "size")
      assert(sharedBytesEl.element("quantity").getText == "64")
      assert(sharedBytesEl.element("quantity").attributeValue("unit") == "MB")

      // Scoped analytics.roles override on acme / order
      val acmeOrder =
        configRoot.element("app-form-overrides").elements("override")
          .find(e => e.attributeValue("app") == "acme" && e.attributeValue("form") == "order")
          .get
      assert(acmeOrder.element("curated").element("admin").element("analytics-roles").attributeValue("value") == "order-manager")

      // Round-trip back to <properties>
      val roundTripDoc = FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
      val defs         = PropertyStore.parseToPropertyDefinitions(roundTripDoc).asScala
      assert(defs.size == 49)
      val byName = defs.map(d => d.getName -> d.getValue.toString).toMap
      assert(byName("oxf.fb.ai.allow-user-api-key") == "false")
      assert(byName("oxf.fr.ai.allow-user-api-key") == "false")
      assert(byName("oxf.fr.mcp.builder.enable") == "true")
      assert(byName("oxf.fr.mcp.builder.token.enable") == "false")
      assert(byName("oxf.fr.mcp.runner.enable") == "true")
      assert(byName("oxf.fr.mcp.token.validity") == "90")
      assert(byName("oxf.fr.forms-admin.roles") == "forms-admin, release-mgr")
      assert(byName("oxf.fr.console.roles") == "sre-ops, monitor")
      assert(byName("oxf.fr.console.history.sample-interval") == "10s")
      assert(byName("oxf.fb.new-form.wizard-steps") == "templates general-settings")
      assert(byName("oxf.fr.analytics.roles.acme.order") == "order-manager")
      assert(byName("oxf.fr.detail.captcha.location.*.*") == "inside-wizard-last-page")
      assert(byName("oxf.fr.detail.available-from.dateTime.*.*") == "2026-01-01T00:00:00Z")
    }

    it("must round-trip scoped `oxf.fr.detail.pdf.header-footer` curated overrides and resolve inherited parent scopes (#5660)") {
      val globalJson =
        """{"pages":{"all":{"header":{"right":{"values":{"_":"Global Right"}}}}},"parameters":{}}"""
      val appJson =
        """{"pages":{"first":{"header":{"left":"none"}}},"parameters":{"doc-ref":{"type":"control-value","control-name":"ref-num"}}}"""

      val inputPropsXml =
        s"""<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
           |    <property as="xs:string" name="oxf.fr.detail.pdf.header-footer.*.*">${scala.xml.Utility.escape(globalJson)}</property>
           |    <property as="xs:string" name="oxf.fr.detail.pdf.header-footer.acme.*">${scala.xml.Utility.escape(appJson)}</property>
           |    <property as="xs:string" name="oxf.fr.detail.pdf.header-footer.default.*.*">{"pages":{},"parameters":{}}</property>
           |</properties>""".stripMargin

      val configDoc  = FormRunnerConfiguration.propertiesDomToConfigurationDom(IOSupport.readOrbeonDom(inputPropsXml))
      val configRoot = configDoc.getRootElement

      // Global curated `pdf-header-footer` is overridden
      val globalPdfElem = configRoot.element("curated").element("pdf").element("pdf-header-footer")
      assert(globalPdfElem.attributeValue("override") == "true")
      assert(globalPdfElem.attributeValue("name") == "oxf.fr.detail.pdf.header-footer.*.*")
      assert(globalPdfElem.attributeValue("value") == globalJson)

      // App scope `acme.*` is overridden
      val acmeScope =
        configRoot.element("app-form-overrides").elements("override")
          .find(e => e.attributeValue("app") == "acme" && e.attributeValue("form") == "*")
          .get
      val acmePdfElem = acmeScope.element("curated").element("pdf").element("pdf-header-footer")
      assert(acmePdfElem.attributeValue("override") == "true")
      assert(acmePdfElem.attributeValue("value") == appJson)

      // `.default` remains a raw custom property (not swallowed by `pdf-header-footer`)
      val customNames = configRoot.element("custom-properties").elements("property").map(_.attributeValue("name")).toSet
      assert(customNames == Set("oxf.fr.detail.pdf.header-footer.default.*.*"))

      // Multi-level inherited config resolution for `acme.order` merges closest-parent-first (`acme.*`, `*.*`) in ascending order
      val inheritedForFormJson =
        FormRunnerConfiguration.resolveInheritedPdfHeaderFooterJson(
          "acme",
          "order",
          "",
          Array(appJson, globalJson)
        )
      val decodedInherited = org.orbeon.oxf.fr.pdf.PdfConfig20231.decode(inheritedForFormJson).get
      assert(decodedInherited.pages(org.orbeon.oxf.fr.pdf.definitions20231.HeaderFooterPageType.All)(org.orbeon.oxf.fr.pdf.definitions20231.HeaderFooterType.Header).contains(org.orbeon.oxf.fr.pdf.definitions20231.HeaderFooterPosition.Right))
      assert(decodedInherited.pages(org.orbeon.oxf.fr.pdf.definitions20231.HeaderFooterPageType.First)(org.orbeon.oxf.fr.pdf.definitions20231.HeaderFooterType.Header).contains(org.orbeon.oxf.fr.pdf.definitions20231.HeaderFooterPosition.Left))
      assert(decodedInherited.parameters.exists(_.name == "doc-ref"))

      // Round-trip back to `<properties>`
      val outDoc   = FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
      val outByName = outDoc.getRootElement.elements("property").map { p =>
        p.attributeValue("name") -> Option(p.attributeValue("value")).getOrElse(p.getText)
      }.toMap
      assert(outByName("oxf.fr.detail.pdf.header-footer.*.*") == globalJson)
      assert(outByName("oxf.fr.detail.pdf.header-footer.acme.*") == appJson)
      assert(outByName("oxf.fr.detail.pdf.header-footer.default.*.*") == """{"pages":{},"parameters":{}}""")
    }

    it("must round-trip system secrets, global and scoped user-defined secrets, foreign extension attributes, scope rename AAD re-wrapping, and one-click KEK rotation (#2745)") {
      // 1. Password strength, random secret generator, and name/URL validators
      val generated = FormRunnerConfiguration.generateStrongPassword()
      assert(generated.length == 35)
      assert(FormRunnerConfiguration.operationalPasswordUtf8Bytes(generated) == 35)
      assert(FormRunnerConfiguration.operationalPasswordScore(generated) >= 3)
      assert(FormRunnerConfiguration.isOperationalPasswordStrongEnough(generated))
      assert(! FormRunnerConfiguration.isOperationalPasswordStrongEnough("short-secret"))
      assert(! FormRunnerConfiguration.isOperationalPasswordStrongEnough("aaaaaaaaaaaaaaa"))

      assert(FormRunnerConfiguration.isValidUserSecretName("crm-token_v2"))
      assert(! FormRunnerConfiguration.isValidUserSecretName(""))
      assert(! FormRunnerConfiguration.isValidUserSecretName("-leading-dash"))
      assert(! FormRunnerConfiguration.isValidUserSecretName("has.dot"))

      assert(FormRunnerConfiguration.isAllowedPlaintextCustomPropertyName("oxf.custom.my-endpoint"))
      assert(! FormRunnerConfiguration.isAllowedPlaintextCustomPropertyName("oxf.fr.email.smtp.credentials.*.*"))
      assert(! FormRunnerConfiguration.isAllowedPlaintextCustomPropertyName("oxf.fr.secret.crm.*.*"))
      assert(! FormRunnerConfiguration.isAllowedPlaintextCustomPropertyName("oxf.crypto.password"))

      assert(FormRunnerConfiguration.areValidSecretAllowedUrls("https://api.crm.acme.com/v1/ http://127.0.0.1:8080/hooks"))
      assert(! FormRunnerConfiguration.areValidSecretAllowedUrls("https://api.crm.acme.com/v1/#frag"))
      assert(! FormRunnerConfiguration.areValidSecretAllowedUrls("https://user:pass@api.crm.acme.com/v1/"))
      assert(! FormRunnerConfiguration.areValidSecretAllowedUrls("ftp://api.crm.acme.com/"))

      val kek1 = "Kek-One-Configuration-Master-Key-2026!"
      val kek2 = "Kek-Two-Rotated-Configuration-Key-2026!"

      def bootPs(activeKek: String, fallbackOpt: Option[String] = None, bootFallbackFieldPwdOpt: Option[String] = None): PropertySet = {
        val base =
          List(
            PropertyParams(Map.empty, ConfigurationSecretCrypto.RootKeyProperty, XMLConstants.XS_STRING_QNAME, activeKek),
            PropertyParams(Map.empty, "oxf.crypto.kdf.iterations", XMLConstants.XS_INTEGER_QNAME, "1000")
          ) ++
          fallbackOpt.map(fb =>
            PropertyParams(Map.empty, ConfigurationSecretCrypto.RootKeyFallbackProperty, XMLConstants.XS_STRING_QNAME, fb)
          ) ++
          bootFallbackFieldPwdOpt.map(fp =>
            PropertyParams(Map.empty, "oxf.fr.field-encryption.password.read-fallback", XMLConstants.XS_STRING_QNAME, fp)
          )
        PropertySet.forTests(base)
      }

      ConfigurationSecretCrypto.withTestEnvironment(Map.empty) {
        val (kid1, propsDocV1) =
          ConfigurationSecretCrypto.withTestBootPropertySet(bootPs(kek1, bootFallbackFieldPwdOpt = Some("Boot-Fallback-Pwd-12345!"))) {
            val activeKid1 = ConfigurationSecretCrypto.activeKekInfoOpt.get._2
            val fepEnv = ConfigurationSecretCrypto.encrypt("oxf.fr.field-encryption.password", "Field-Enc-Secret-Value-2026!")
            val atpEnv = ConfigurationSecretCrypto.encrypt("oxf.fr.access-token.password", "Access-Token-Secret-Value-2026!")
            val crmExt = FormRunnerConfiguration.buildUserSecretExtMap("service", "https://api.crm.acme.com/v1/")
            val crmEnv = ConfigurationSecretCrypto.encrypt("oxf.fr.secret.crm-token.*.*", "crm-bearer-value-1", crmExt)
            val sigExt = FormRunnerConfiguration.buildUserSecretExtMap("xpath", "")
            val sigEnv = ConfigurationSecretCrypto.encrypt("oxf.fr.secret.signing-key.acme.order", "order-hmac-key-1", sigExt)
            val unsupportedRegularEnc = ConfigurationSecretCrypto.encrypt("oxf.custom.regular-prop", "regular-prop-value")

            // Direct calls to `encryptSecretToResultDom` on regular properties must be rejected
            val rejectedEncDom = FormRunnerConfiguration.encryptSecretToResultDom("oxf.custom.regular-prop", isUserSecret = false, "val", "none", "")
            assert(rejectedEncDom.getRootElement.attributeValue("ok") == "false")

            val xml =
              s"""<properties
                 |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
                 |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
                 |    xmlns:acme="http://acme.example.org/ns">
                 |    <property as="xs:string" name="oxf.fr.field-encryption.password" encrypted="true" value="$fepEnv"/>
                 |    <property as="xs:string" name="oxf.fr.access-token.password" encrypted="true" value="$atpEnv"/>
                 |    <property as="xs:string" name="oxf.fr.secret.crm-token.*.*" encrypted="true" fr:secret-access="service" fr:secret-allowed-urls="https://api.crm.acme.com/v1/" value="$crmEnv"/>
                 |    <property as="xs:string" name="oxf.fr.secret.signing-key.acme.order" profiles="internal" encrypted="true" fr:secret-access="xpath" value="$sigEnv"/>
                 |    <property as="xs:string" name="oxf.custom.regular-prop" encrypted="true" value="$unsupportedRegularEnc"/>
                 |    <property as="xs:string" name="oxf.custom.endpoint" acme:owner="platform" value="https://api.acme.example.org"/>
                 |</properties>""".stripMargin

            val inDoc     = IOSupport.readOrbeonDom(xml)
            val configDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(inDoc)
            val root      = configDoc.getRootElement

            val sysElem = root.element("system-secrets")
            assert(sysElem.attributeValue("kek-available") == "true")
            assert(sysElem.attributeValue("active-kek") == s"local:$activeKid1")
            assert(sysElem.element("field-encryption-password").attributeValue("kek-status") == "active")
            assert(sysElem.element("access-token-password").attributeValue("kek-status") == "active")
            assert(sysElem.element("field-encryption-password-read-fallback").attributeValue("external-source") == "boot")

            val globalSecrets = root.element("secrets").elements("secret").map(e => e.attributeValue("name") -> e).toMap
            assert(globalSecrets.keySet == Set("crm-token"))
            assert(globalSecrets("crm-token").attributeValue("access") == "service")
            assert(globalSecrets("crm-token").attributeValue("allowed-urls") == "https://api.crm.acme.com/v1/")
            assert(globalSecrets("crm-token").attributeValue("kek-status") == "active")
            // Unsupported encrypted regular property must not appear in `<secrets>` or `<custom-properties>`
            assert(! root.element("custom-properties").elements("property").exists(_.attributeValue("name") == "oxf.custom.regular-prop"))

            val acmeOrderInt =
              root.element("app-form-overrides").elements("override")
                .find(e => e.attributeValue("app") == "acme" && e.attributeValue("form") == "order" && e.attributeValue("profiles") == "internal")
                .get
            val scopedSecret = acmeOrderInt.element("secrets").element("secret")
            assert(scopedSecret.attributeValue("name") == "signing-key")
            assert(scopedSecret.attributeValue("access") == "xpath")
            assert(scopedSecret.attributeValue("kek-status") == "active")

            // Rename scope `acme / order` -> `acme / invoice` and verify AAD is automatically re-bound to the new property name
            acmeOrderInt.addAttribute("form", "invoice")
            FormRunnerConfiguration.normalizeOverridesDom(configDoc)

            val roundTripDoc = FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
            val customOut =
              roundTripDoc.getRootElement.elements("property").find(_.attributeValue("name") == "oxf.custom.endpoint").get
            assert(customOut.attributeValue(QName("owner", Namespace("acme", "http://acme.example.org/ns"))) == "platform")

            val renamedSecretProp =
              roundTripDoc.getRootElement.elements("property").find(_.attributeValue("name") == "oxf.fr.secret.signing-key.acme.invoice").get
            assert(ConfigurationSecretCrypto.decrypt("oxf.fr.secret.signing-key.acme.invoice", renamedSecretProp.attributeValue("value"), sigExt).get._1 == "order-hmac-key-1")
            assert(ConfigurationSecretCrypto.decrypt("oxf.fr.secret.signing-key.acme.order", renamedSecretProp.attributeValue("value"), sigExt).isFailure)

            (activeKid1, roundTripDoc)
          }

        // 2. Rotate keyring to [Active: KEK_2, Fallback: KEK_1], verify fallback detection, and re-wrap all secrets in one click
        val rewrappedPropsDoc =
          ConfigurationSecretCrypto.withTestBootPropertySet(bootPs(kek2, fallbackOpt = Some(kek1))) {
            val activeKid2 = ConfigurationSecretCrypto.activeKekInfoOpt.get._2
            assert(activeKid2 != kid1)

            val configWithFallback = FormRunnerConfiguration.propertiesDomToConfigurationDom(propsDocV1)
            val rootBefore         = configWithFallback.getRootElement
            assert(rootBefore.element("system-secrets").element("field-encryption-password").attributeValue("kek-status") == "fallback")
            assert(rootBefore.element("system-secrets").element("access-token-password").attributeValue("kek-status") == "fallback")
            assert(rootBefore.element("secrets").elements("secret").forall(_.attributeValue("kek-status") == "fallback"))

            FormRunnerConfiguration.rewrapAllSecretsInConfigurationDom(configWithFallback)
            assert(rootBefore.element("system-secrets").element("field-encryption-password").attributeValue("kek-status") == "active")
            assert(rootBefore.element("system-secrets").element("field-encryption-password").attributeValue("kek-kid") == activeKid2)
            assert(rootBefore.element("system-secrets").element("access-token-password").attributeValue("kek-status") == "active")
            assert(rootBefore.element("secrets").elements("secret").forall(s => s.attributeValue("kek-status") == "active" && s.attributeValue("kek-kid") == activeKid2))

            FormRunnerConfiguration.configurationDomToPropertiesDom(configWithFallback)
          }

        // 3. Remove KEK_1 completely ([Active: KEK_2] only) and verify every re-wrapped secret decrypts cleanly
        ConfigurationSecretCrypto.withTestBootPropertySet(bootPs(kek2)) {
          val byName = rewrappedPropsDoc.getRootElement.elements("property").map(p => p.attributeValue("name") -> p).toMap
          assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password", byName("oxf.fr.field-encryption.password").attributeValue("value")).get._1 == "Field-Enc-Secret-Value-2026!")
          assert(ConfigurationSecretCrypto.decrypt("oxf.fr.access-token.password", byName("oxf.fr.access-token.password").attributeValue("value")).get._1 == "Access-Token-Secret-Value-2026!")
          assert(
            ConfigurationSecretCrypto.decrypt(
              "oxf.fr.secret.crm-token.*.*",
              byName("oxf.fr.secret.crm-token.*.*").attributeValue("value"),
              FormRunnerConfiguration.buildUserSecretExtMap("service", "https://api.crm.acme.com/v1/")
            ).get._1 == "crm-bearer-value-1"
          )
          assert(
            ConfigurationSecretCrypto.decrypt(
              "oxf.fr.secret.signing-key.acme.invoice",
              byName("oxf.fr.secret.signing-key.acme.invoice").attributeValue("value"),
              FormRunnerConfiguration.buildUserSecretExtMap("xpath", "")
            ).get._1 == "order-hmac-key-1"
          )
          assert(! byName.contains("oxf.custom.regular-prop"))
        }
      }
    }

    it("must round-trip Phase A.1 built-in global and scoped secrets, legacy bare Captcha names, scope renames, and acme:map control settings (#2745)") {
      // 1. Verify `acme:map` XBL control settings discovery only when `acme:map` is enabled in the toolbox
      assert(! ControlSettingsSupport.currentCatalog().byQName.contains("acme:map"))

      DynamicTestPropertyProvider.withDefinitionOverrides(
        DynamicTestPropertyProvider.PropertyDef(
          getName  = "oxf.fb.toolbox.group.acme.uri.*.*",
          getValue = "oxf:/xbl/acme/map/map.xbl",
          getType  = "string"
        )
      ) {
        val mapCatalog = ControlSettingsSupport.currentCatalog()
        val mapDesc    = mapCatalog.byQName("acme:map")
        assert(mapDesc.displayNames.size == 20)
        assert(mapDesc.displayName("en") == "Map")
        assert(mapDesc.displayName("fr") == "Carte")
        assert(mapDesc.resolveSetting("key").exists(_.xsType == "xs:string"))

        val mapPropsIn =
          IOSupport.readOrbeonDom(
            """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
              |    <property as="xs:string" name="oxf.xforms.xbl.acme.map.key" value="AIza-Maps-Global-Browser-Key"/>
              |    <property as="xs:string" name="oxf.xforms.xbl.acme.map.key.acme.order" value="AIza-Maps-Order-Browser-Key"/>
              |</properties>""".stripMargin
          )
        val mapConfigDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(mapPropsIn)
        assert(mapConfigDoc.getRootElement.element("custom-properties").elements("property").forall(_.attributeValue("name") == ""))
        val mapRoundTrip = FormRunnerConfiguration.configurationDomToPropertiesDom(mapConfigDoc)
        val mapByName    = mapRoundTrip.getRootElement.elements("property").map(p => p.attributeValue("name") -> p.attributeValue("value")).toMap
        assert(mapByName("oxf.xforms.xbl.acme.map.key.*.*") == "AIza-Maps-Global-Browser-Key")
        assert(mapByName("oxf.xforms.xbl.acme.map.key.acme.order") == "AIza-Maps-Order-Browser-Key")
      }

      // 2. Verify global & scoped Phase A.1 secrets, legacy bare Captcha names, scope rename AAD re-wrapping, and KEK rotation
      val kek1 = "Phase-A1-Primary-Root-Key-2026!"
      val kek2 = "Phase-A1-Rotated-Root-Key-2027!"

      def bootPs(active: String, fallbackOpt: Option[String] = None): PropertySet =
        PropertySet.forTests(
          List(
            PropertyParams(Map.empty, ConfigurationSecretCrypto.RootKeyProperty, XMLConstants.XS_STRING_QNAME, active),
            PropertyParams(Map.empty, "oxf.crypto.kdf.iterations", XMLConstants.XS_INTEGER_QNAME, "1000"),
            PropertyParams(Map.empty, "oxf.fr.email.smtp.credentials.*.*", XMLConstants.XS_STRING_QNAME, "boot-global-smtp-pwd")
          ) ++ fallbackOpt.map(fb =>
            PropertyParams(Map.empty, ConfigurationSecretCrypto.RootKeyFallbackProperty, XMLConstants.XS_STRING_QNAME, fb)
          )
        )

      ConfigurationSecretCrypto.withTestEnvironment(Map.empty) {
        val propsDocV1 =
          ConfigurationSecretCrypto.withTestBootPropertySet(bootPs(kek1)) {
            val fbMcpEnv       = ConfigurationSecretCrypto.encrypt("oxf.fb.mcp.token.password", "Builder-MCP-Strong-Token-2026!")
            val frAiEnv        = ConfigurationSecretCrypto.encrypt("oxf.fr.ai.proxy.api-key", "AIza-FR-Key")
            val legacyRecapEnv = ConfigurationSecretCrypto.encrypt("oxf.xforms.xbl.fr.recaptcha.private-key", "legacy-v2-secret")
            val scopedSendgrid = ConfigurationSecretCrypto.encrypt("oxf.fr.email.sendgrid.api-key.acme.order", "SG.acme-order-secret")

            val inXml =
              s"""<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
                 |    <property as="xs:string" name="oxf.fb.mcp.token.password" encrypted="true" value="$fbMcpEnv"/>
                 |    <property as="xs:string" name="oxf.fr.ai.proxy.api-key" encrypted="true" value="$frAiEnv"/>
                 |    <property as="xs:string" name="oxf.xforms.xbl.fr.recaptcha.private-key" encrypted="true" value="$legacyRecapEnv"/>
                 |    <property as="xs:string" name="oxf.xforms.xbl.fr.recaptcha.public-key" value="legacy-v2-site-key"/>
                 |    <property as="xs:string" name="oxf.xforms.xbl.fr.recaptcha.v3.score-threshold" value="0.7"/>
                 |    <property as="xs:boolean" name="oxf.fr.detail.ai.enable.acme.order" value="true"/>
                 |    <property as="xs:string" name="oxf.fr.email.sendgrid.api-key.acme.order" encrypted="true" value="$scopedSendgrid"/>
                 |</properties>""".stripMargin

            val configDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(IOSupport.readOrbeonDom(inXml))
            val root      = configDoc.getRootElement

            // Must not leak into <custom-properties>
            assert(root.element("custom-properties").elements("property").forall(_.attributeValue("name") == ""))

            // Legacy bare Captcha public key & threshold matched curated captcha properties
            assert(root.element("curated").element("captcha").element("recaptcha-v2-public-key").attributeValue("value") == "legacy-v2-site-key")
            assert(root.element("curated").element("captcha").element("recaptcha-v3-score-threshold").attributeValue("value") == "0.7")

            // Global secrets & exact boot detection (`oxf.fr.email.smtp.credentials.*.*` is `"boot"` on Global, `"none"` on `acme / order`!)
            assert(root.element("system-secrets").element("mcp-token-password").attributeValue("kek-status") == "active")
            assert(root.element("system-secrets").element("mcp-token-password").attributeValue("bound-property-name") == "oxf.fb.mcp.token.password")
            assert(root.element("system-secrets").element("fr-ai-proxy-api-key").attributeValue("kek-status") == "active")
            assert(root.element("scoped-secrets").element("email-smtp-credentials").attributeValue("external-source") == "boot")

            val globalRecap = root.element("scoped-secrets").element("recaptcha-v2-private-key")
            assert(globalRecap.attributeValue("kek-status") == "active")
            assert(globalRecap.attributeValue("bound-property-name") == "oxf.xforms.xbl.fr.recaptcha.private-key")

            val acmeOrder =
              root.element("app-form-overrides").elements("override")
                .find(e => e.attributeValue("app") == "acme" && e.attributeValue("form") == "order")
                .get
            // Exact boot lookup must not falsely mark child scope as `external-source="boot"` due to wildcard `*.*`
            assert(acmeOrder.element("scoped-secrets").element("email-smtp-credentials").attributeValue("external-source") == "none")
            assert(acmeOrder.element("scoped-secrets").element("email-sendgrid-api-key").attributeValue("kek-status") == "active")
            assert(acmeOrder.element("curated").element("detail").element("detail-ai-enable").attributeValue("value") == "true")

            // Rename scope `acme / order` -> `acme / claim` and verify `<scoped-secrets>` AAD is re-bound automatically
            acmeOrder.addAttribute("form", "claim")
            FormRunnerConfiguration.normalizeOverridesDom(configDoc)

            FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
          }

        // Rotate KEK_1 -> KEK_2 and verify `rewrapAllSecretsInConfigurationDom` re-wraps `<scoped-secrets>` and canonicalizes legacy bare Captcha names to `.*.*`
        val rewrappedDoc =
          ConfigurationSecretCrypto.withTestBootPropertySet(bootPs(kek2, fallbackOpt = Some(kek1))) {
            val configFallback = FormRunnerConfiguration.propertiesDomToConfigurationDom(propsDocV1)
            val root           = configFallback.getRootElement
            assert(root.element("scoped-secrets").element("recaptcha-v2-private-key").attributeValue("kek-status") == "fallback")
            val acmeClaim =
              root.element("app-form-overrides").elements("override")
                .find(e => e.attributeValue("app") == "acme" && e.attributeValue("form") == "claim")
                .get
            assert(acmeClaim.element("scoped-secrets").element("email-sendgrid-api-key").attributeValue("kek-status") == "fallback")

            FormRunnerConfiguration.rewrapAllSecretsInConfigurationDom(configFallback)
            assert(root.element("system-secrets").element("mcp-token-password").attributeValue("kek-status") == "active")
            assert(root.element("system-secrets").element("mcp-token-password").attributeValue("bound-property-name") == "oxf.fr.mcp.token.password")
            assert(root.element("scoped-secrets").element("recaptcha-v2-private-key").attributeValue("kek-status") == "active")
            assert(root.element("scoped-secrets").element("recaptcha-v2-private-key").attributeValue("bound-property-name") == "oxf.xforms.xbl.fr.recaptcha.v2.private-key.*.*")
            assert(acmeClaim.element("scoped-secrets").element("email-sendgrid-api-key").attributeValue("kek-status") == "active")

            FormRunnerConfiguration.configurationDomToPropertiesDom(configFallback)
          }

        ConfigurationSecretCrypto.withTestBootPropertySet(bootPs(kek2)) {
          val byName = rewrappedDoc.getRootElement.elements("property").map(p => p.attributeValue("name") -> p).toMap
          assert(ConfigurationSecretCrypto.decrypt("oxf.fr.mcp.token.password", byName("oxf.fr.mcp.token.password").attributeValue("value")).get._1 == "Builder-MCP-Strong-Token-2026!")
          assert(ConfigurationSecretCrypto.decrypt("oxf.fr.ai.proxy.api-key", byName("oxf.fr.ai.proxy.api-key").attributeValue("value")).get._1 == "AIza-FR-Key")
          assert(ConfigurationSecretCrypto.decrypt("oxf.xforms.xbl.fr.recaptcha.v2.private-key.*.*", byName("oxf.xforms.xbl.fr.recaptcha.v2.private-key.*.*").attributeValue("value")).get._1 == "legacy-v2-secret")
          assert(ConfigurationSecretCrypto.decrypt("oxf.fr.email.sendgrid.api-key.acme.claim", byName("oxf.fr.email.sendgrid.api-key.acme.claim").attributeValue("value")).get._1 == "SG.acme-order-secret")
        }
      }
    }

    it("must round-trip canonical captcha component QNames and normalize legacy captcha property names and tokens (#2745)") {
      // 1. Canonical QNames (`fr:recaptcha`, `fr:friendly-captcha`, `fr:on-premise-captcha`) round-trip with `xmlns:fr`
      val canonicalDoc =
        IOSupport.readOrbeonDom(
          """<properties
            |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
            |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
            |    <property as="xs:string" name="oxf.fr.detail.captcha.component.*.*"           value="fr:recaptcha"/>
            |    <property as="xs:string" name="oxf.fr.detail.captcha.component.acme.order"    value="fr:friendly-captcha"/>
            |    <property as="xs:string" name="oxf.fr.detail.captcha.component.hr.onboarding" value="fr:on-premise-captcha"/>
            |</properties>""".stripMargin
        )

      val canonicalConfig = FormRunnerConfiguration.propertiesDomToConfigurationDom(canonicalDoc)
      val globalCaptcha   = canonicalConfig.getRootElement.element("curated").element("captcha").element("captcha-component")
      assert(globalCaptcha.attributeValue("override")  == "true")
      assert(globalCaptcha.attributeValue("value")     == "fr:recaptcha")
      assert(globalCaptcha.attributeValue("selection") == "fr:recaptcha")

      val overridesByScope =
        canonicalConfig.getRootElement
          .element("app-form-overrides")
          .elements("override")
          .map(e => (e.attributeValue("app"), e.attributeValue("form")) -> e)
          .toMap

      assert(overridesByScope(("acme", "order")).element("curated").element("captcha").element("captcha-component").attributeValue("selection") == "fr:friendly-captcha")
      assert(overridesByScope(("hr", "onboarding")).element("curated").element("captcha").element("captcha-component").attributeValue("selection") == "fr:on-premise-captcha")

      val canonicalOutDoc = FormRunnerConfiguration.configurationDomToPropertiesDom(canonicalConfig)
      val parsedPropSet   = PropertyStore.parse(canonicalOutDoc, "").globalPropertySet
      for ((propName, expectedVal) <- List(
        "oxf.fr.detail.captcha.component.*.*"           -> "fr:recaptcha",
        "oxf.fr.detail.captcha.component.acme.order"    -> "fr:friendly-captcha",
        "oxf.fr.detail.captcha.component.hr.onboarding" -> "fr:on-premise-captcha"
      )) {
        val prop = parsedPropSet.getPropertyOpt(propName).get
        assert(prop.stringValue == expectedVal)
        assert(prop.namespaces.get("fr").contains(XMLNames.FR))
      }

      // 2. Legacy `oxf.fr.detail.captcha.*` property names and legacy tokens (`reCAPTCHA`, `SimpleCaptcha`, `OnPremiseCaptcha`)
      //    normalize cleanly without colliding with `captcha.location` / `captcha.visible`, and without migrating `reCAPTCHA2`
      val legacyDoc =
        IOSupport.readOrbeonDom(
          """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
            |    <property as="xs:string" name="oxf.fr.detail.captcha.*.*"                 value="reCAPTCHA"/>
            |    <property as="xs:string" name="oxf.fr.detail.captcha.acme.order"          value="SimpleCaptcha"/>
            |    <property as="xs:string" name="oxf.fr.detail.captcha.hr.onboarding"       value="OnPremiseCaptcha"/>
            |    <property as="xs:string" name="oxf.fr.detail.captcha.component.qa.legacy" value="reCAPTCHA2"/>
            |    <property as="xs:string" name="oxf.fr.detail.captcha.location.*.*"        value="inside-wizard"/>
            |    <property as="xs:string" name="oxf.fr.detail.captcha.location.acme.order" value="inside-wizard-last-page"/>
            |    <property as="xs:string" name="oxf.fr.detail.captcha.visible.*.*"         value="fr:mode() = 'new'"/>
            |</properties>""".stripMargin
        )

      val legacyConfig = FormRunnerConfiguration.propertiesDomToConfigurationDom(legacyDoc)
      val legacyRoot   = legacyConfig.getRootElement
      assert(legacyRoot.element("custom-properties").elements("property").forall(_.attributeValue("name") == ""))

      val legacyGlobalCaptcha = legacyRoot.element("curated").element("captcha")
      assert(legacyGlobalCaptcha.element("captcha-component").attributeValue("selection") == "fr:recaptcha")
      assert(legacyGlobalCaptcha.element("captcha-location").attributeValue("selection")  == "inside-wizard")
      assert(legacyGlobalCaptcha.element("captcha-visible").attributeValue("value")       == "fr:mode() = 'new'")

      val legacyOverrides =
        legacyRoot
          .element("app-form-overrides")
          .elements("override")
          .map(e => (e.attributeValue("app"), e.attributeValue("form")) -> e.element("curated").element("captcha"))
          .toMap

      assert(legacyOverrides(("acme", "order")).element("captcha-component").attributeValue("selection") == "fr:on-premise-captcha")
      assert(legacyOverrides(("acme", "order")).element("captcha-location").attributeValue("selection")  == "inside-wizard-last-page")
      assert(legacyOverrides(("hr", "onboarding")).element("captcha-component").attributeValue("selection") == "fr:on-premise-captcha")
      assert(legacyOverrides(("qa", "legacy")).element("captcha-component").attributeValue("value") == "reCAPTCHA2")

      val legacyOutDoc = FormRunnerConfiguration.configurationDomToPropertiesDom(legacyConfig)
      val outByName    = legacyOutDoc.getRootElement.elements("property").map(e => e.attributeValue("name") -> e.attributeValue("value")).toMap
      assert(outByName == Map(
        "oxf.fr.detail.captcha.component.*.*"           -> "fr:recaptcha",
        "oxf.fr.detail.captcha.location.*.*"            -> "inside-wizard",
        "oxf.fr.detail.captcha.visible.*.*"             -> "fr:mode() = 'new'",
        "oxf.fr.detail.captcha.component.acme.order"    -> "fr:on-premise-captcha",
        "oxf.fr.detail.captcha.location.acme.order"     -> "inside-wizard-last-page",
        "oxf.fr.detail.captcha.component.hr.onboarding" -> "fr:on-premise-captcha",
        "oxf.fr.detail.captcha.component.qa.legacy"     -> "reCAPTCHA2"
      ))

      // 3. Global `oxf.fr.detail.captcha.component.*.*` must not enable Captcha on internal `orbeon/*` forms
      DynamicTestPropertyProvider.withDefinitionOverrides(
        DynamicTestPropertyProvider.PropertyDef(
          getName       = "oxf.fr.detail.captcha.component.*.*",
          getValue      = "fr:recaptcha",
          getType       = "string",
          getNamespaces = Map("fr" -> XMLNames.FR).asJava
        )
      ) {
        assert(FormRunner.captchaComponent("acme", "order").toSeq            == Seq(XMLNames.FR, "fr:recaptcha"))
        assert(FormRunner.captchaComponent("orbeon", "builder").isEmpty)
        assert(FormRunner.captchaComponent("orbeon", "configuration").isEmpty)
        assert(FormRunner.captchaComponent("orbeon", "theme-preview").isEmpty)
      }
    }

    it("must migrate legacy 2025.1.2 `oxf.fb.mcp.*` properties and import legacy boot `oxf.fb.mcp.token.password` (#8251)") {
      // 1. Legacy-only 2025.1.2 properties migrate into the unified MCP curated controls and emit canonical `oxf.fr.mcp.*` names
      val legacyMcpXml =
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |    <property as="xs:boolean" name="oxf.fb.mcp.enable"         value="true"/>
          |    <property as="xs:boolean" name="oxf.fb.mcp.token.enable"   value="false"/>
          |    <property as="xs:integer" name="oxf.fb.mcp.token.validity" value="525600"/>
          |</properties>""".stripMargin

      val migratedDoc     = FormRunnerConfiguration.propertiesDomToConfigurationDom(IOSupport.readOrbeonDom(legacyMcpXml))
      val migratedMcpElem = migratedDoc.getRootElement.element("curated").element("mcp")
      assert(migratedDoc.getRootElement.element("custom-properties").elements("property").forall(_.attributeValue("name") == ""))
      assert(migratedMcpElem.element("fb-mcp-enable").attributeValue("value") == "true")
      assert(migratedMcpElem.element("fb-mcp-token-enable").attributeValue("value") == "false")
      assert(migratedMcpElem.element("mcp-token-validity").attributeValue("override") == "true")
      assert(migratedMcpElem.element("mcp-token-validity").attributeValue("value") == "525600")

      val outByName =
        FormRunnerConfiguration.configurationDomToPropertiesDom(migratedDoc)
          .getRootElement.elements("property")
          .map(e => e.attributeValue("name") -> e.attributeValue("value"))
          .toMap
      assert(outByName == Map(
        "oxf.fr.mcp.builder.enable"       -> "true",
        "oxf.fr.mcp.builder.token.enable" -> "false",
        "oxf.fr.mcp.token.validity"       -> "525600"
      ))

      // 2. When both legacy and canonical validity appear (in either order), canonical wins without leaking into <custom-properties>
      val bothOrderDoc =
        FormRunnerConfiguration.propertiesDomToConfigurationDom(
          IOSupport.readOrbeonDom(
            """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
              |    <property as="xs:integer" name="oxf.fb.mcp.token.validity" value="525600"/>
              |    <property as="xs:integer" name="oxf.fr.mcp.token.validity" value="1440"/>
              |</properties>""".stripMargin
          )
        )
      assert(bothOrderDoc.getRootElement.element("custom-properties").elements("property").forall(_.attributeValue("name") == ""))
      assert(bothOrderDoc.getRootElement.element("curated").element("mcp").element("mcp-token-validity").attributeValue("value") == "1440")

      // 3. Boot `oxf.fb.mcp.token.password` in `properties-local.xml` is detected as `external-source="boot"` and imports into encrypted `oxf.fr.mcp.token.password`
      val kek     = "Root-Kek-For-Mcp-Boot-Import-2026-Strong!"
      val bootMcp = "Legacy-2025-1-2-Mcp-Password-Strong!"
      val bootPs  =
        PropertySet.forTests(Seq(
          PropertyParams(Map.empty, ConfigurationSecretCrypto.RootKeyProperty, XMLConstants.XS_STRING_QNAME, kek),
          PropertyParams(Map.empty, "oxf.fb.mcp.token.password",               XMLConstants.XS_STRING_QNAME, bootMcp)
        ))

      ConfigurationSecretCrypto.withTestEnvironment(Map.empty) {
        ConfigurationSecretCrypto.withTestBootPropertySet(bootPs) {
          val emptyConfig = FormRunnerConfiguration.propertiesDomToConfigurationDom(IOSupport.readOrbeonDom("<properties/>"))
          val mcpSecElem  = emptyConfig.getRootElement.element("system-secrets").element("mcp-token-password")
          assert(mcpSecElem.attributeValue("external-source") == "boot")
          assert(mcpSecElem.attributeValue("saved-configured") == "true")

          val importRes = FormRunnerConfiguration.importBootSecretToResultDom("system", "mcp-token-password", "", "", "").getRootElement
          assert(importRes.attributeValue("ok") == "true")
          assert(importRes.attributeValue("bound-property-name") == "oxf.fr.mcp.token.password")
          assert(ConfigurationSecretCrypto.decrypt("oxf.fr.mcp.token.password", importRes.attributeValue("envelope")).get._1 == bootMcp)
        }
      }
    }

    it("must round-trip database service control properties globally and in app/form override scopes and validate datasource tokens") {
      assert(FormRunnerConfiguration.isValidDatabaseServiceDatasources(""))
      assert(FormRunnerConfiguration.isValidDatabaseServiceDatasources("*"))
      assert(FormRunnerConfiguration.isValidDatabaseServiceDatasources("hr crm"))
      assert(! FormRunnerConfiguration.isValidDatabaseServiceDatasources("hr ../evil"))

      val inputProps = IOSupport.readOrbeonDom(
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |    <property as="xs:boolean" name="oxf.fr.service.database.enable.*.*"          value="true"/>
          |    <property as="xs:string"  name="oxf.fr.service.database.datasources.*.*"     value="hr crm"/>
          |    <property as="xs:boolean" name="oxf.fr.service.database.enable.acme.order"   value="true"/>
          |    <property as="xs:string"  name="oxf.fr.service.database.datasources.acme.order" value="sqlite"/>
          |</properties>""".stripMargin
      )

      val configDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(inputProps)
      val globalSec = configDoc.getRootElement.element("curated").element("security")
      assert(globalSec.element("database-services-enable").attributeValue("override") == "true")
      assert(globalSec.element("database-services-enable").attributeValue("value") == "true")
      assert(globalSec.element("database-services-datasources").attributeValue("override") == "true")
      assert(globalSec.element("database-services-datasources").attributeValue("value") == "hr crm")

      val acmeOverride =
        configDoc.getRootElement.element("app-form-overrides").elements("override")
          .find(o => o.attributeValue("app") == "acme" && o.attributeValue("form") == "order")
          .get
      val acmeSec = acmeOverride.element("curated").element("security")
      assert(acmeSec.element("database-services-enable").attributeValue("value") == "true")
      assert(acmeSec.element("database-services-datasources").attributeValue("value") == "sqlite")

      val outByName =
        FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
          .getRootElement.elements("property")
          .map(e => e.attributeValue("name") -> e.attributeValue("value"))
          .toMap
      assert(outByName == Map(
        "oxf.fr.service.database.enable.*.*"            -> "true",
        "oxf.fr.service.database.datasources.*.*"       -> "hr crm",
        "oxf.fr.service.database.enable.acme.order"     -> "true",
        "oxf.fr.service.database.datasources.acme.order" -> "sqlite"
      ))
    }

    it("must round-trip HTTP service allowed-urls properties globally and in app/form override scopes and validate URL patterns") {
      assert(FormRunnerConfiguration.isValidHttpServiceAllowedUrls(""))
      assert(FormRunnerConfiguration.isValidHttpServiceAllowedUrls("*"))
      assert(FormRunnerConfiguration.isValidHttpServiceAllowedUrls("https://api.example.com/v1 https://*.example.org"))
      assert(! FormRunnerConfiguration.isValidHttpServiceAllowedUrls("ftp://evil.example.com"))
      assert(! FormRunnerConfiguration.isValidHttpServiceAllowedUrls("https://user:pwd@api.example.com"))

      val inputProps = IOSupport.readOrbeonDom(
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
          |    <property as="xs:string" name="oxf.fr.service.http.allowed-urls.*.*"        value="https://api.example.com/v1"/>
          |    <property as="xs:string" name="oxf.fr.service.http.allowed-urls.acme.order" value="https://orders.acme.com https://*.shipping.example.org"/>
          |</properties>""".stripMargin
      )

      val configDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(inputProps)
      val globalSec = configDoc.getRootElement.element("curated").element("security")
      assert(globalSec.element("http-services-allowed-urls").attributeValue("override") == "true")
      assert(globalSec.element("http-services-allowed-urls").attributeValue("value") == "https://api.example.com/v1")

      val acmeOverride =
        configDoc.getRootElement.element("app-form-overrides").elements("override")
          .find(o => o.attributeValue("app") == "acme" && o.attributeValue("form") == "order")
          .get
      val acmeSec = acmeOverride.element("curated").element("security")
      assert(acmeSec.element("http-services-allowed-urls").attributeValue("value") == "https://orders.acme.com https://*.shipping.example.org")

      val outByName =
        FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
          .getRootElement.elements("property")
          .map(e => e.attributeValue("name") -> e.attributeValue("value"))
          .toMap
      assert(outByName == Map(
        "oxf.fr.service.http.allowed-urls.*.*"        -> "https://api.example.com/v1",
        "oxf.fr.service.http.allowed-urls.acme.order" -> "https://orders.acme.com https://*.shipping.example.org"
      ))
    }
  }
}
