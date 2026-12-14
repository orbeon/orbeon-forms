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
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport, TestHttpClient}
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
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  private def unwrapSelect1(ctrl: XFormsControl): XFormsSelect1Control =
    ControlsIterator(ctrl, includeSelf = true)
      .collectFirst { case s: XFormsSelect1Control if s.getId != "internal-select1" => s }
      .get

  private def resolveSelect1(staticId: String): XFormsSelect1Control =
    unwrapSelect1(resolveObject[XFormsControl](staticId).get)

  private def setOpenSelectOrInputValue(selectId: String, inputId: String, value: String): Unit =
    resolveObject[XFormsControl](selectId).filter(_.isRelevant) match {
      case Some(comp: XFormsComponentControl) =>
        val doc = comp.containingDocument
        doc.withOutermostActionHandler {
          withActionAndDoc(doc) {
            dispatch(name = "fr-change", effectiveId = comp.effectiveId, properties = Map("fr-value" -> Some(value)))
          }
        }
      case Some(ctrl) =>
        setControlValueWithEventSearchNested(ctrl.effectiveId, value)
      case None =>
        setControlValueWithEventSearchNested(resolveObject[XFormsValueControl](inputId).get.effectiveId, value)
    }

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
      assert(landingElem.attributeValue("value") == "6")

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
          |    <property as="xs:boolean" name="oxf.fb.mcp.enable"                                  value="true"/>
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
      assert(byName("oxf.fb.mcp.enable").getValue == "true")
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
  }

  override def withTempSQLite[T](thunk: java.sql.Connection => T): T =
    DynamicTestPropertyProvider.withOverrides(FormBuilderPermissionsOps.ConfigurationRolesPropertyName -> ("string", "*")) {
      super.withTempSQLite(thunk)
    }

  private def mountCategoryTabs(doc: org.orbeon.oxf.xforms.XFormsContainingDocument, tabIds: String*): Unit = {
    val tabsCtrl = resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("fr-configuration-categories-tabs").get
    doc.withOutermostActionHandler {
      dispatch(
        name        = "fr-tabbable-mount-tab",
        effectiveId = tabsCtrl.effectiveId,
        properties  =
          if (tabIds.isEmpty)
            Map("mount-all" -> Some("true"))
          else
            Map("tab-id" -> Some(tabIds.mkString(" ")))
      )
    }
  }

  describe("PersistencePropertyProvider and built-in orbeon/configuration form") {

    it("must lazily mount category tab panes on demand and keep tabs mounted after Quick Filter") {
      withTempSQLite { _ =>
        val (processorService, docOpt, _) =
          runFormRunner(
            app  = "orbeon",
            form = "configuration",
            mode = "new"
          )

        assert(docOpt.isDefined)
        val doc = docOpt.get

        withTestExternalContext { implicit ec =>
          withFormRunnerDocument(processorService, doc) {
            val initialControlCount = doc.controls.getCurrentControlTree.effectiveIdsToControls.size
            assert(initialControlCount < 1750, s"Expected < 1750 live controls on initial load, got $initialControlCount")

            val tabsCtrl = resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("fr-configuration-categories-tabs").get
            assert(tabsCtrl.allowExternalEvent("fr-tabbable-mount-tab"))

            // All 28 category tab labels must still render on initial load while only Tab 1 (`system-tab`) body is mounted
            val tabLabels =
              ControlsIterator(tabsCtrl, includeSelf = false)
                .collect { case c: XFormsValueControl if c.isRelevant => Option(c.getValue(EventCollector.Throw)).getOrElse("") }
                .toList
            assert(tabLabels.exists(_.contains("General")))
            assert(tabLabels.exists(_.contains("PDF")))
            assert(tabLabels.exists(_.contains("S3 Storage")))
            assert(tabLabels.exists(_.contains("Encryption")))
            assert(tabLabels.exists(_.contains("Caches")))
            assert(tabLabels.exists(_.contains("Custom Properties")))

            assert(resolveObject[XFormsSingleNodeControl]("default-language-value-control").isDefined)
            assert(resolveObject[XFormsValueControl]("pdf-jpeg-compression-value-control").isEmpty)
            assert(resolveObject[org.orbeon.oxf.xforms.control.XFormsComponentControl]("fr-config-buttons-editor").isEmpty)
            assert(resolveObject[XFormsValueControl]("landing-cards-value-control").isEmpty)
            assert(resolveObject[XFormsValueControl]("email-smtp-port-value-control").isEmpty)

            // 1. Mount `pdf-tab` via 1-based static `tab-position` (exact payload sent by client `Tabbable.scala`)
            doc.withOutermostActionHandler {
              dispatch(
                name        = "fr-tabbable-mount-tab",
                effectiveId = tabsCtrl.effectiveId,
                properties  = Map("tab-position" -> Some("17"))
              )
            }
            val afterPdfMountCount = doc.controls.getCurrentControlTree.effectiveIdsToControls.size
            assert(afterPdfMountCount > initialControlCount && afterPdfMountCount < 2500)
            assert(resolveObject[XFormsValueControl]("pdf-jpeg-compression-value-control").isDefined)
            assert(resolveObject[org.orbeon.oxf.xforms.control.XFormsComponentControl]("fr-config-buttons-editor").isEmpty)
            assert(resolveObject[XFormsValueControl]("email-smtp-port-value-control").isEmpty)

            // 2. Dispatch `fr-select-tab` with `tab-id` (as used by `Processes` reverse button links) and immediately
            //    dispatch to `fr-config-buttons-editor` within the same outermost action handler
            doc.withOutermostActionHandler {
              dispatch(
                name        = "fr-select-tab",
                effectiveId = tabsCtrl.effectiveId,
                properties  = Map("tab-id" -> Some("detail-buttons-tab"))
              )
              val buttonsEditor = resolveObject[org.orbeon.oxf.xforms.control.XFormsComponentControl]("fr-config-buttons-editor").get
              dispatch(
                name        = "fr-select-bar",
                effectiveId = buttonsEditor.effectiveId,
                properties  = Map("bar" -> Some("view"))
              )
            }
            val buttonsEditor = resolveObject[org.orbeon.oxf.xforms.control.XFormsComponentControl]("fr-config-buttons-editor").get
            assert(
              buttonsEditor.nestedContainerOpt
                .flatMap(_.findInstance("state"))
                .exists(i => (i.rootElement /@ "active-bar").stringValue == "view")
            )

            // 3. Typing in Quick Filter mounts all remaining tabs; invalid values entered while filtering remain tracked
            //    even after clearing Quick Filter
            val filterInput = resolveObject[XFormsValueControl]("filter-settings-control").get
            setControlValueWithEventSearchNested(filterInput.effectiveId, "smtp")

            val allMountedCount = doc.controls.getCurrentControlTree.effectiveIdsToControls.size
            assert(allMountedCount > initialControlCount * 3)
            assert(resolveObject[XFormsValueControl]("email-smtp-port-value-control").isDefined)
            assert(resolveObject[XFormsValueControl]("landing-cards-value-control").isDefined)
            assert(resolveObject[XFormsSingleNodeControl]("cache-documents-size-value-control").isDefined)

            val smtpPortOverride       = resolveObject[XFormsSingleNodeControl]("email-smtp-port-override-control").get
            val smtpPortOverrideSelect = ControlsIterator(smtpPortOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val encodedTrue            = smtpPortOverrideSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).next()._1.externalValue(smtpPortOverrideSelect.mustEncodeValues)
            val smtpPortValue          = resolveObject[XFormsValueControl]("email-smtp-port-value-control").get
            setControlValueWithEventSearchNested(smtpPortOverrideSelect.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(smtpPortValue.effectiveId, """{"displayValue":"","editValue":"70000","decimalSeparator":"."}""")
            assert(! smtpPortValue.isValid)
            assert(FormRunner.countValidationsByLevel(org.orbeon.xforms.analysis.model.ValidationLevel.ErrorLevel) == 1)

            activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("clear-filter-button").get.effectiveId)
            assert(filterInput.getValue(EventCollector.Throw) == "")
            assert(resolveObject[XFormsValueControl]("email-smtp-port-value-control").isDefined)
            assert(resolveObject[XFormsValueControl]("custom-property-name-control").isDefined)
            assert(FormRunner.countValidationsByLevel(org.orbeon.xforms.analysis.model.ValidationLevel.ErrorLevel) == 1)
          }
        }
      }
      PersistencePropertyProvider.invalidateCache()
    }

    it("must enable XPath analysis, flatten RuntimeBind fan-out, and inherit scoped permissions JSON without boolean type error") {
      withTempSQLite { _ =>
        val (processorService, docOpt, _) =
          runFormRunner(
            app  = "orbeon",
            form = "configuration",
            mode = "new"
          )

        assert(docOpt.isDefined)
        val doc = docOpt.get

        assert(doc.staticState.isXPathAnalysis == org.orbeon.oxf.common.Version.isPE)

        def countRuntimeBinds(rbs: List[org.orbeon.oxf.xforms.model.RuntimeBind]): Int =
          rbs.map { rb =>
            1 + rb.bindNodes.collect { case it: org.orbeon.oxf.xforms.model.BindIteration => countRuntimeBinds(it.childrenBinds) }.sum
          }.sum

        val formModel        = doc.findObjectByEffectiveId("fr-form-model").collect { case m: org.orbeon.oxf.xforms.model.XFormsModel => m }.get
        val runtimeBindCount = countRuntimeBinds(formModel.modelBindsOpt.get.topLevelBinds)
        assert(runtimeBindCount < 1000, s"Expected < 1000 RuntimeBinds after bind flattening, got $runtimeBindCount")

        withTestExternalContext { implicit ec =>
          withFormRunnerDocument(processorService, doc) {
            mountCategoryTabs(doc, "security-tab")

            // 1. Override global permissions to valid JSON
            val globalPermJson      = """{"anyone":["read"]}"""
            val permOverrideCtrl    = resolveObject[XFormsSingleNodeControl]("permissions-override-control").get
            val permOverrideSelect  = ControlsIterator(permOverrideCtrl, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val encodedTrue         = permOverrideSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).next()._1.externalValue(permOverrideSelect.mustEncodeValues)
            setControlValueWithEventSearchNested(permOverrideSelect.effectiveId, encodedTrue)

            val configRoot = instance("fr-configuration-instance").get.rootElement
            XFormsAPI.setvalue((configRoot / "curated" / "security" / "permissions").head /@ "value", globalPermJson)
            XFormsAPI.rebuild("fr-form-model")
            XFormsAPI.recalculate("fr-form-model")
            XFormsAPI.refresh("fr-form-model")

            // 2. Add `acme / order` scope via Add Override dialog and select it
            activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("add-override-button").get.effectiveId)
            val lvlSel   = resolveSelect1("scope-dialog-level-control")
            val formItem = lvlSel.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("app-form")).get._1
            setControlValueWithEventSearchNested(lvlSel.effectiveId, formItem.externalValue(lvlSel.mustEncodeValues))

            val uiRoot = instance("fr-configuration-ui-instance").get.rootElement
            XFormsAPI.setvalue(uiRoot / "scope-dialog" / "app",  "acme")
            XFormsAPI.setvalue(uiRoot / "scope-dialog" / "form", "order")
            XFormsAPI.rebuild("fr-form-model")
            XFormsAPI.recalculate("fr-form-model")
            XFormsAPI.refresh("fr-form-model")
            activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("confirm-scope-dialog-button").get.effectiveId)
            assert((uiRoot / "selected-scope").stringValue != "__global__")

            // 3. Enable permissions override on `acme / order` (previously threw XPTY0004 on `permissions[@override = 'true']`)
            val updatedConfigRoot = instance("fr-configuration-instance").get.rootElement
            val acmeOrderOverride =
              (updatedConfigRoot / "app-form-overrides" / "override")
                .find(ov => (ov /@ "app").stringValue == "acme" && (ov /@ "form").stringValue == "order")
                .get
            val scopedPermElem = (acmeOrderOverride / "curated" / "security" / "permissions").head
            assert((scopedPermElem /@ "value").stringValue == "")
            setControlValueWithEventSearchNested(permOverrideSelect.effectiveId, encodedTrue)
            assert((scopedPermElem /@ "override").stringValue == "true")
            assert((scopedPermElem /@ "value").stringValue.replaceAll("\\s+", "") == globalPermJson)
          }
        }
      }
      PersistencePropertyProvider.invalidateCache()
    }

    it("must allow adding and editing Profile-only overrides without specifying an app or form") {
      withTempSQLite { _ =>
        val (processorService, docOpt, _) =
          runFormRunner(
            app  = "orbeon",
            form = "configuration",
            mode = "new"
          )

        assert(docOpt.isDefined)
        val doc = docOpt.get

        withTestExternalContext { implicit ec =>
          withFormRunnerDocument(processorService, doc) {
            def configRoot = instance("fr-configuration-instance").get.rootElement
            def uiRoot     = instance("fr-configuration-ui-instance").get.rootElement
            def overrides  = (configRoot / "app-form-overrides" / "override").toList

            def selectDialogLevel(levelValue: String): Unit = {
              val lvlSel = resolveSelect1("scope-dialog-level-control")
              val item   = lvlSel.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left(levelValue)).get._1
              setControlValueWithEventSearchNested(lvlSel.effectiveId, item.externalValue(lvlSel.mustEncodeValues))
            }

            def setDialogProfiles(profilesValue: String): Unit = {
              val profCtrl     = resolveObject[XFormsControl]("scope-dialog-profiles-control").get
              val closedSelect = ControlsIterator(profCtrl, includeSelf = false).collectFirst { case s: XFormsSelectControl if s.getId == "select" && s.isRelevant => s }.get
              val openTokensCtrlOpt =
                ControlsIterator(profCtrl, includeSelf = false)
                  .collectFirst { case c: org.orbeon.oxf.xforms.control.XFormsComponentControl if c.getId == "open-tokens-input" => c }
              val closedItems  = closedSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).toList
              val desiredProfs = profilesValue.split(" ").toList.filter(_.nonEmpty)
              val matchedItems = desiredProfs.flatMap(p => closedItems.find(_._2 == Left(p)).map(_._1))
              val customTokens = desiredProfs.filterNot(p => closedItems.exists(_._2 == Left(p)))
              val encodedSelected = matchedItems.map(_.externalValue(closedSelect.mustEncodeValues)).mkString(" ")
              setControlValueWithEventSearchNested(closedSelect.effectiveId, encodedSelected)
              openTokensCtrlOpt.foreach { openTokensCtrl =>
                setControlValueWithEventSearchNested(openTokensCtrl.effectiveId, customTokens.mkString(" "))
              }
            }

            val scopeDialog = resolveObject[org.orbeon.oxf.xforms.control.controls.XXFormsDialogControl]("fr-config-scope-dialog").get

            // 1. Open Add Override dialog from Global Settings and verify the 3 Override Level options
            activateControlWithEvent(resolveObject[XFormsControl]("add-override-button").get.effectiveId)
            assert(scopeDialog.isDialogVisible)
            val lvlSel = resolveSelect1("scope-dialog-level-control")
            assert(lvlSel.isRelevant)
            val levelValues = lvlSel.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).map(_._2).toList
            assert(levelValues == List(Left("global-profile"), Left("app"), Left("app-form")))

            // Select Profile-only (`global-profile`): App and Form inputs must hide
            selectDialogLevel("global-profile")
            assert(resolveObject[XFormsControl]("scope-dialog-app-select").forall(! _.isRelevant))
            assert(resolveObject[XFormsControl]("scope-dialog-app-input").forall(! _.isRelevant))
            assert(resolveObject[XFormsControl]("scope-dialog-form-select").forall(! _.isRelevant))
            assert(resolveObject[XFormsControl]("scope-dialog-form-input").forall(! _.isRelevant))

            // Empty profiles must be rejected on global-profile
            activateControlWithEvent(resolveObject[XFormsControl]("confirm-scope-dialog-button").get.effectiveId)
            assert(scopeDialog.isDialogVisible)
            assert((uiRoot / "scope-dialog" / "show-errors").stringValue == "true")

            // Switching level clears show-errors
            selectDialogLevel("app")
            assert((uiRoot / "scope-dialog" / "show-errors").stringValue == "false")
            selectDialogLevel("global-profile")

            // Create a Profile-only override for `internal`
            setDialogProfiles("internal")
            activateControlWithEvent(resolveObject[XFormsControl]("confirm-scope-dialog-button").get.effectiveId)
            assert(! scopeDialog.isDialogVisible)

            assert(overrides.size == 1)
            assert((overrides.head /@ "app").stringValue == "*")
            assert((overrides.head /@ "form").stringValue == "*")
            assert((overrides.head /@ "profiles").stringValue == "internal")
            assert((uiRoot / "selected-scope").stringValue == (overrides.head /@ "id").stringValue)

            // Profile-capable setting can be overridden and serializes to `*.*` with `profiles="internal"`
            val defaultLangOverrideCtrl = resolveObject[XFormsSingleNodeControl]("default-language-override-control").get
            val defaultLangOverrideSel  = ControlsIterator(defaultLangOverrideCtrl, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val encodedTrue             = defaultLangOverrideSel.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).next()._1.externalValue(defaultLangOverrideSel.mustEncodeValues)
            setControlValueWithEventSearchNested(defaultLangOverrideSel.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(resolveObject[XFormsSingleNodeControl]("default-language-value-control").get.effectiveId, "fr")

            val propsDoc = FormRunnerConfiguration.configurationDomToPropertiesDom(
              org.orbeon.oxf.util.StaticXPath.tinyTreeToOrbeonDom(configRoot)
            )
            val propElems = propsDoc.getRootElement.elements("property")
            val langProp  = propElems.find(_.attributeValue("name") == "oxf.fr.default-language.*.*").get
            assert(langProp.attributeValue("profiles") == "internal")
            assert(langProp.attributeValue("value") == "fr")

            // 2. Clicking `+ Add` while a Profile-only override is selected defaults level to `global-profile`;
            //    duplicate detection must catch reordered multi-profile tokens
            activateControlWithEvent(resolveObject[XFormsControl]("add-override-button").get.effectiveId)
            assert((uiRoot / "scope-dialog" / "level").stringValue == "global-profile")
            setDialogProfiles("internal admin")
            activateControlWithEvent(resolveObject[XFormsControl]("confirm-scope-dialog-button").get.effectiveId)
            assert(! scopeDialog.isDialogVisible)

            activateControlWithEvent(resolveObject[XFormsControl]("add-override-button").get.effectiveId)
            setDialogProfiles("admin internal")
            activateControlWithEvent(resolveObject[XFormsControl]("confirm-scope-dialog-button").get.effectiveId)
            assert(scopeDialog.isDialogVisible)
            activateControlWithEvent(resolveObject[XFormsControl]("cancel-scope-dialog-button").get.effectiveId)
            assert(! scopeDialog.isDialogVisible)

            // 3. Edit the first Profile-only override (`* / * [internal]`) -> level selector stays visible, profile changes to `external`
            val editTriggers1 =
              ControlsIterator(doc.controls.getCurrentControlTree.rootOpt.get, includeSelf = false)
                .filter(c => c.getId == "edit-override-scope-button" && c.isRelevant)
                .toList
            assert(editTriggers1.size == 2)
            // Sorted order: `* / * [internal]` (0), `* / * [internal admin]` (1)
            activateControlWithEvent(editTriggers1.head.effectiveId)
            assert(scopeDialog.isDialogVisible)
            assert(resolveSelect1("scope-dialog-level-control").isRelevant)
            assert((uiRoot / "scope-dialog" / "level").stringValue == "global-profile")
            setDialogProfiles("external")
            activateControlWithEvent(resolveObject[XFormsControl]("confirm-scope-dialog-button").get.effectiveId)
            assert(! scopeDialog.isDialogVisible)
            assert(overrides.exists(o => (o /@ "app").stringValue == "*" && (o /@ "form").stringValue == "*" && (o /@ "profiles").stringValue == "external"))
            assert(! overrides.exists(o => (o /@ "app").stringValue == "*" && (o /@ "form").stringValue == "*" && (o /@ "profiles").stringValue == "internal"))

            // 4. Add `acme / order` (auto-creating parent `acme / *`), then edit `acme / *` to `global-profile` (`mobile`):
            //    `acme / order` must stay under `app="acme"` (not corrupted to `* / order`) and `acme / *` must be re-materialized
            activateControlWithEvent(resolveObject[XFormsControl]("add-override-button").get.effectiveId)
            selectDialogLevel("app-form")
            doc.withOutermostActionHandler {
              XFormsAPI.setvalue(uiRoot / "scope-dialog" / "app",  "acme")
              XFormsAPI.setvalue(uiRoot / "scope-dialog" / "form", "order")
            }
            activateControlWithEvent(resolveObject[XFormsControl]("confirm-scope-dialog-button").get.effectiveId)
            assert(! scopeDialog.isDialogVisible)

            // Tree order: `* / * [external]` (0), `* / * [internal admin]` (1), `acme / *` (2), `acme / order` (3)
            val editTriggers2 =
              ControlsIterator(doc.controls.getCurrentControlTree.rootOpt.get, includeSelf = false)
                .filter(c => c.getId == "edit-override-scope-button" && c.isRelevant)
                .toList
            assert(editTriggers2.size == 4)
            activateControlWithEvent(editTriggers2(2).effectiveId)
            assert(scopeDialog.isDialogVisible)
            selectDialogLevel("global-profile")
            setDialogProfiles("mobile")
            activateControlWithEvent(resolveObject[XFormsControl]("confirm-scope-dialog-button").get.effectiveId)
            assert(! scopeDialog.isDialogVisible)

            val finalScopes = overrides.map(o => ((o /@ "app").stringValue, (o /@ "form").stringValue, (o /@ "profiles").stringValue))
            assert(finalScopes == List(
              ("*",    "*",     "external"),
              ("*",    "*",     "internal admin"),
              ("*",    "*",     "mobile"),
              ("acme", "*",     ""),
              ("acme", "order", "")
            ))
          }
        }
      }
      PersistencePropertyProvider.invalidateCache()
    }

    it("must save configuration via orbeon/configuration form and load properties via PersistencePropertyProvider") {
      withTempSQLite { connection =>

        // 1. Open /fr/orbeon/configuration/new
        val (processorService, docOpt, _) =
          runFormRunner(
            app  = "orbeon",
            form = "configuration",
            mode = "new"
          )

        assert(docOpt.isDefined)
        val doc = docOpt.get

        // 2. Modify configuration via UI controls / instance and save
        withTestExternalContext { ec =>
          withFormRunnerDocument(processorService, doc) {
            val loadedResourceLangs =
              (instance("fr-form-resources").get.rootElement / "resource").map(_.attValue("*:lang")).toSet
            assert(loadedResourceLangs.size == 20)

            val overrideControl       = resolveObject[XFormsSingleNodeControl]("default-language-override-control").get
            val overrideSelectControl = ControlsIterator(overrideControl, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val valueControl          = resolveObject[XFormsSingleNodeControl]("default-language-value-control").get

            // Initially, override checkbox must be readwrite and value control must be readonly
            assert(! overrideControl.isReadonly)
            assert(! overrideSelectControl.isReadonly)
            assert(valueControl.isReadonly)

            // Check the Override checkbox via client event and verify value control becomes readwrite
            val encodedTrue = overrideSelectControl.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).next()._1.externalValue(overrideSelectControl.mustEncodeValues)
            setControlValueWithEventSearchNested(overrideSelectControl.effectiveId, encodedTrue)
            assert(! valueControl.isReadonly)

            // Set the value control to "fr" via client event (exercises <fr:language-choice> single-select)
            setControlValueWithEventSearchNested(valueControl.effectiveId, "fr")

            // Test <fr:language-choice multiple="true" allow-wildcard="true"> on available-languages-value-control
            val availLangOverride       = resolveObject[XFormsSingleNodeControl]("available-languages-override-control").get
            val availLangOverrideSelect = ControlsIterator(availLangOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val availLangValue          = resolveObject[XFormsValueControl]("available-languages-value-control").get

            assert(availLangValue.getValue(EventCollector.Throw) == "*")
            setControlValueWithEventSearchNested(availLangOverrideSelect.effectiveId, encodedTrue)
            // Switch mode radio inside fr:language-choice from '*' ('all') to 'specific', then select multiple languages
            val availModeSelect = ControlsIterator(availLangValue, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val specificItem    = availModeSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("")).get._1
            setControlValueWithEventSearchNested(availModeSelect.effectiveId, specificItem.externalValue(availModeSelect.mustEncodeValues))
            val availMultiSelect = ControlsIterator(availLangValue, includeSelf = false).collectFirst { case c: XFormsSelectControl => c }.get
            setControlValueWithEventSearchNested(availMultiSelect.effectiveId, "en fr es")
            assert(availLangValue.getValue(EventCollector.Throw) == "en fr es")

            // Test <fr:language-choice multiple="true"> on global-available-languages-value-control
            val globalAvailOverride       = resolveObject[XFormsSingleNodeControl]("global-available-languages-override-control").get
            val globalAvailOverrideSelect = ControlsIterator(globalAvailOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val globalAvailValue          = resolveObject[XFormsValueControl]("global-available-languages-value-control").get

            setControlValueWithEventSearchNested(globalAvailOverrideSelect.effectiveId, encodedTrue)
            val globalAvailMultiSelect = ControlsIterator(globalAvailValue, includeSelf = false).collectFirst { case c: XFormsSelectControl => c }.get
            setControlValueWithEventSearchNested(globalAvailMultiSelect.effectiveId, "en fr de")
            assert(globalAvailValue.getValue(EventCollector.Throw) == "en fr de")

            // Mount the remaining category tabs exercised below
            mountCategoryTabs(doc)

            // Test <fr:percentage> on pdf-jpeg-compression-value-control (0.9 <-> 90%, unit-interval validation)
            def numberExternalValue(editValue: String): String =
              s"""{"displayValue":"","editValue":"$editValue","decimalSeparator":"."}"""

            val jpegOverride       = resolveObject[XFormsSingleNodeControl]("pdf-jpeg-compression-override-control").get
            val jpegOverrideSelect = ControlsIterator(jpegOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val jpegValue          = resolveObject[XFormsValueControl]("pdf-jpeg-compression-value-control").get

            assert(jpegValue.getExternalValue(EventCollector.Throw) == """{"displayValue":"90","editValue":"90","decimalSeparator":"."}""")
            assert(jpegValue.getFormattedValue(EventCollector.Throw).contains("90 %"))
            setControlValueWithEventSearchNested(jpegOverrideSelect.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(jpegValue.effectiveId, numberExternalValue("150"))
            assert(jpegValue.getValue(EventCollector.Throw) == "1.5")
            assert(! jpegValue.isValid)
            setControlValueWithEventSearchNested(jpegValue.effectiveId, numberExternalValue("85"))
            assert(jpegValue.getValue(EventCollector.Throw) == "0.85")
            assert(jpegValue.isValid)

            // Test <xf:select1> enum dropdown on home-table-link-to-value-control
            val homeLinksSelect = resolveObject[XFormsSelect1Control]("home-table-link-to-value-control").get
            val newSummaryItem  = homeLinksSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("new summary")).get._1
            setControlValueWithEventSearchNested(homeLinksSelect.effectiveId, newSummaryItem.externalValue(homeLinksSelect.mustEncodeValues))

            // Test <fr:remote-servers-editor> + Circe JSON validation on home-remote-servers-value-control
            val remoteServersOverride       = resolveObject[XFormsSingleNodeControl]("home-remote-servers-override-control").get
            val remoteServersOverrideSelect = ControlsIterator(remoteServersOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val remoteServersValue          = resolveObject[XFormsValueControl]("home-remote-servers-value-control").get

            setControlValueWithEventSearchNested(remoteServersOverrideSelect.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(remoteServersValue.effectiveId, "[{broken json")
            assert(! remoteServersValue.isValid)
            setControlValueWithEventSearchNested(remoteServersValue.effectiveId, """[{"name": "staging", "label": "Staging", "url": "https://staging.example.org/fr"}]""")
            assert(remoteServersValue.isValid)

            // Test <fr:boolean-or-formula> on warn-when-data-unsafe-value-control
            val warnOverride       = resolveObject[XFormsSingleNodeControl]("warn-when-data-unsafe-override-control").get
            val warnOverrideSelect = ControlsIterator(warnOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val warnValue          = resolveObject[XFormsSingleNodeControl]("warn-when-data-unsafe-value-control").get

            setControlValueWithEventSearchNested(warnOverrideSelect.effectiveId, encodedTrue)
            val warnRadioSelect = ControlsIterator(warnValue, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val formulaItem     = warnRadioSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("")).get._1
            setControlValueWithEventSearchNested(warnRadioSelect.effectiveId, formulaItem.externalValue(warnRadioSelect.mustEncodeValues))
            // Empty formula when overridden must be invalid (required), and malformed XPath must be invalid
            assert(! warnValue.isValid)
            val warnTextarea = ControlsIterator(warnValue, includeSelf = false).collectFirst { case c: XFormsValueComponentControl if c.staticControl.commonBinding.bindingElemId.contains("fr-xpath-completion") && c.isRelevant => c }.get
            setControlValueWithEventSearchNested(warnTextarea.effectiveId, "if (")
            assert(! warnValue.isValid)
            setControlValueWithEventSearchNested(warnTextarea.effectiveId, "count(//*[xxf:non-blank()]) gt 0")
            assert(warnValue.isValid)

            // Test <fr:number> port validation on email-smtp-port-value-control
            val smtpPortOverride       = resolveObject[XFormsSingleNodeControl]("email-smtp-port-override-control").get
            val smtpPortOverrideSelect = ControlsIterator(smtpPortOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val smtpPortValue          = resolveObject[XFormsValueControl]("email-smtp-port-value-control").get

            setControlValueWithEventSearchNested(smtpPortOverrideSelect.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(smtpPortValue.effectiveId, numberExternalValue("70000"))
            assert(! smtpPortValue.isValid)
            setControlValueWithEventSearchNested(smtpPortValue.effectiveId, numberExternalValue("587"))
            assert(smtpPortValue.isValid)

            // Test XPath 2.0 fr:xpath-completion editor & validation on pdf-filename-value-control and format-output-date-value-control
            val formatDateControl        = resolveObject[XFormsValueComponentControl]("format-output-date-value-control").get
            assert(formatDateControl.staticControl.commonBinding.bindingElemId.contains("fr-xpath-completion"))

            val pdfOverrideControl       = resolveObject[XFormsSingleNodeControl]("pdf-filename-override-control").get
            val pdfOverrideSelectControl = ControlsIterator(pdfOverrideControl, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val pdfValueControl          = resolveObject[XFormsValueComponentControl]("pdf-filename-value-control").get
            assert(pdfValueControl.staticControl.commonBinding.bindingElemId.contains("fr-xpath-completion"))

            assert(pdfValueControl.isValid)
            setControlValueWithEventSearchNested(pdfOverrideSelectControl.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(pdfValueControl.effectiveId, "concat('unclosed")
            assert(! pdfValueControl.isValid)
            setControlValueWithEventSearchNested(pdfValueControl.effectiveId, "concat(fr:form-title(), '.pdf')")
            assert(pdfValueControl.isValid)

            // Test XPath 2.0 Value Template (AVT) fr:xpath-completion editor & validation on auth-user-menu-uri-login-value-control
            val loginOverrideControl       = resolveObject[XFormsSingleNodeControl]("auth-user-menu-uri-login-override-control").get
            val loginOverrideSelectControl = ControlsIterator(loginOverrideControl, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val loginValueControl          = resolveObject[XFormsValueComponentControl]("auth-user-menu-uri-login-value-control").get
            assert(loginValueControl.staticControl.commonBinding.bindingElemId.contains("fr-xpath-completion"))

            assert(loginValueControl.isValid)
            setControlValueWithEventSearchNested(loginOverrideSelectControl.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(loginValueControl.effectiveId, "/fr/auth?source={if (}")
            assert(! loginValueControl.isValid)
            setControlValueWithEventSearchNested(loginValueControl.effectiveId, "/fr/auth?source={xxf:get-request-path()}")
            assert(loginValueControl.isValid)

            // Test curated cache byte-budget (<fr:percentage> + <fr:quantity>), max-idle, and entry-count validation & overrides
            val staticBytesOverride       = resolveObject[XFormsSingleNodeControl]("cache-static-state-max-size-bytes-override-control").get
            val staticBytesOverrideSelect = ControlsIterator(staticBytesOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val staticBytesModeSelect     = resolveSelect1("cache-static-state-max-size-bytes-mode-control")
            val staticBytesPercent        = resolveObject[XFormsSingleNodeControl]("cache-static-state-max-size-bytes-percent-control").get
            val staticBytesQuantity       = resolveObject[XFormsSingleNodeControl]("cache-static-state-max-size-bytes-value-control").get

            setControlValueWithEventSearchNested(staticBytesOverrideSelect.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(staticBytesPercent.effectiveId, numberExternalValue("150"))
            assert(! staticBytesPercent.isValid)
            setControlValueWithEventSearchNested(staticBytesPercent.effectiveId, numberExternalValue("20"))
            assert(staticBytesPercent.isValid)
            val fixedSizeItem = staticBytesModeSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("size")).get._1
            setControlValueWithEventSearchNested(staticBytesModeSelect.effectiveId, fixedSizeItem.externalValue(staticBytesModeSelect.mustEncodeValues))
            assert(staticBytesQuantity.isRelevant)
            setControlValueWithEventSearchNested(staticBytesQuantity.effectiveId, numberExternalValue("256"))
            assert(staticBytesQuantity.isValid)

            // Test <fr:quantity unit-preset="data"> on attachment-max-size-per-file and attachment-max-size-aggregate-per-control
            val attachPerFileOverride       = resolveObject[XFormsSingleNodeControl]("attachment-max-size-per-file-override-control").get
            val attachPerFileOverrideSelect = ControlsIterator(attachPerFileOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val attachPerFileQuantity       = resolveObject[XFormsSingleNodeControl]("attachment-max-size-per-file-value-control").get

            setControlValueWithEventSearchNested(attachPerFileOverrideSelect.effectiveId, encodedTrue)
            assert(attachPerFileQuantity.isRelevant)
            assert(! attachPerFileQuantity.isValid) // Required when mode = 'size'
            setControlValueWithEventSearchNested(attachPerFileQuantity.effectiveId, numberExternalValue("10"))
            assert(attachPerFileQuantity.isValid)

            val attachPerCtrlOverride       = resolveObject[XFormsSingleNodeControl]("attachment-max-size-aggregate-per-control-override-control").get
            val attachPerCtrlOverrideSelect = ControlsIterator(attachPerCtrlOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val attachPerCtrlQuantity       = resolveObject[XFormsSingleNodeControl]("attachment-max-size-aggregate-per-control-value-control").get

            setControlValueWithEventSearchNested(attachPerCtrlOverrideSelect.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(attachPerCtrlQuantity.effectiveId, numberExternalValue("500"))
            val attachPerCtrlUnitSelect = ControlsIterator(attachPerCtrlQuantity, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            setControlValueWithEventSearchNested(attachPerCtrlUnitSelect.effectiveId, "KB")
            assert(attachPerCtrlQuantity.isValid)

            val staticIdleOverride       = resolveObject[XFormsSingleNodeControl]("cache-static-state-max-idle-override-control").get
            val staticIdleOverrideSelect = ControlsIterator(staticIdleOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val staticIdleValue          = resolveObject[XFormsSingleNodeControl]("cache-static-state-max-idle-value-control").get

            setControlValueWithEventSearchNested(staticIdleOverrideSelect.effectiveId, encodedTrue)
            assert(staticIdleValue.isRelevant)
            assert(! staticIdleValue.isValid) // Required when mode = 'timeout'
            setControlValueWithEventSearchNested(staticIdleValue.effectiveId, numberExternalValue("0"))
            assert(! staticIdleValue.isValid)
            setControlValueWithEventSearchNested(staticIdleValue.effectiveId, numberExternalValue("45"))
            assert(staticIdleValue.isValid)

            val docsSizeOverride       = resolveObject[XFormsSingleNodeControl]("cache-documents-size-override-control").get
            val docsSizeOverrideSelect = ControlsIterator(docsSizeOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val docsSizeValue          = resolveObject[XFormsSingleNodeControl]("cache-documents-size-value-control").get

            setControlValueWithEventSearchNested(docsSizeOverrideSelect.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(docsSizeValue.effectiveId, numberExternalValue("-5"))
            assert(! docsSizeValue.isValid)
            setControlValueWithEventSearchNested(docsSizeValue.effectiveId, numberExternalValue("25"))
            assert(docsSizeValue.isValid)

            val pipelinesSizeOverride       = resolveObject[XFormsSingleNodeControl]("cache-pipelines-size-override-control").get
            val pipelinesSizeOverrideSelect = ControlsIterator(pipelinesSizeOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val pipelinesSizeValue          = resolveObject[XFormsSingleNodeControl]("cache-pipelines-size-value-control").get
            setControlValueWithEventSearchNested(pipelinesSizeOverrideSelect.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(pipelinesSizeValue.effectiveId, numberExternalValue("3000"))
            assert(pipelinesSizeValue.isValid)

            val pipelinesIdleOverride       = resolveObject[XFormsSingleNodeControl]("cache-pipelines-max-idle-override-control").get
            val pipelinesIdleOverrideSelect = ControlsIterator(pipelinesIdleOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val pipelinesIdleValue          = resolveObject[XFormsSingleNodeControl]("cache-pipelines-max-idle-value-control").get
            setControlValueWithEventSearchNested(pipelinesIdleOverrideSelect.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(pipelinesIdleValue.effectiveId, numberExternalValue("30"))
            assert(pipelinesIdleValue.isValid)

            val xpathSizeOverride       = resolveObject[XFormsSingleNodeControl]("cache-xpath-size-override-control").get
            val xpathSizeOverrideSelect = ControlsIterator(xpathSizeOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val xpathSizeValue          = resolveObject[XFormsSingleNodeControl]("cache-xpath-size-value-control").get
            setControlValueWithEventSearchNested(xpathSizeOverrideSelect.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(xpathSizeValue.effectiveId, numberExternalValue("25000"))
            assert(xpathSizeValue.isValid)

            val xpathBytesOverride       = resolveObject[XFormsSingleNodeControl]("cache-xpath-max-size-bytes-override-control").get
            val xpathBytesOverrideSelect = ControlsIterator(xpathBytesOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val xpathBytesPercent        = resolveObject[XFormsSingleNodeControl]("cache-xpath-max-size-bytes-percent-control").get
            setControlValueWithEventSearchNested(xpathBytesOverrideSelect.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(xpathBytesPercent.effectiveId, numberExternalValue("8"))
            assert(xpathBytesPercent.isValid)

            // Test <fr:landing-cards-editor> visual configurator: enable override, reorder via DnD, remove card, add custom card
            val landingCardsOverride       = resolveObject[XFormsSingleNodeControl]("landing-cards-override-control").get
            val landingCardsOverrideSelect = ControlsIterator(landingCardsOverride, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
            val landingCardsEditor         = resolveObject[org.orbeon.oxf.xforms.control.XFormsComponentControl]("landing-cards-value-control").get

            assert(landingCardsEditor.isInstanceOf[XFormsValueControl])
            assert(landingCardsEditor.asInstanceOf[XFormsSingleNodeControl].isReadonly)

            setControlValueWithEventSearchNested(landingCardsOverrideSelect.effectiveId, encodedTrue)
            assert(! landingCardsEditor.asInstanceOf[XFormsSingleNodeControl].isReadonly)

            // Reorder card 2 (Demo Features) to position 1 via XXFormsDndEvent on the inner dnd-repeat
            val dndRepeatControl =
              ControlsIterator(landingCardsEditor, includeSelf = false)
                .collectFirst { case r: org.orbeon.oxf.xforms.control.controls.XFormsRepeatControl if r.effectiveId.contains("cards-dnd-repeat") => r }
                .get
            withAction {
              org.orbeon.oxf.xforms.event.Dispatch.dispatchEvent(
                new org.orbeon.oxf.xforms.event.events.XXFormsDndEvent(
                  dndRepeatControl,
                  Map("dnd-start" -> Some("2"), "dnd-end" -> Some("1"))
                ),
                EventCollector.Throw
              )
            }

            val reorderedJson  = landingCardsEditor.asInstanceOf[XFormsValueControl].getValue(EventCollector.Throw)
            val reorderedCards = LandingCardsJSON.parseString(reorderedJson).get.get._1
            assert(reorderedCards.head == LandingCardsJSON.DemoFeaturesCard)

            // Also verify Move Down / Move Up buttons and Add / Remove card triggers inside <fr:landing-cards-editor>
            def isAtCardIteration(c: org.orbeon.oxf.xforms.control.XFormsControl, subId: String, iterationIndex: Int): Boolean =
              c.getId == subId && org.orbeon.xforms.XFormsId.getEffectiveIdSuffixParts(c.effectiveId).lastOption.contains(iterationIndex)

            def findCardTrigger(subId: String, iterationIndex: Int): org.orbeon.oxf.xforms.control.XFormsControl =
              ControlsIterator(landingCardsEditor, includeSelf = false)
                .find(isAtCardIteration(_, subId, iterationIndex))
                .get

            // Move card 1 (Demo Features) down to position 2 -> Demo Forms returns to position 1
            activateControlWithEvent(findCardTrigger("fr-lce-move-down-btn", 1).effectiveId)(ec)
            val afterMoveDownCards = LandingCardsJSON.parseString(landingCardsEditor.asInstanceOf[XFormsValueControl].getValue(EventCollector.Throw)).get.get._1
            assert(afterMoveDownCards.head == LandingCardsJSON.DemoFormsCard)

            // Move card 2 (Demo Features) back up to position 1 -> Demo Features returns to position 1
            activateControlWithEvent(findCardTrigger("fr-lce-move-up-btn", 2).effectiveId)(ec)
            val afterMoveUpCards = LandingCardsJSON.parseString(landingCardsEditor.asInstanceOf[XFormsValueControl].getValue(EventCollector.Throw)).get.get._1
            assert(afterMoveUpCards.head == LandingCardsJSON.DemoFeaturesCard)

            def sendPickerFrChange(comp: org.orbeon.oxf.xforms.control.XFormsComponentControl, value: String): Unit =
              doc.withOutermostActionHandler {
                withActionAndDoc(doc) {
                  dispatch(name = "fr-change", effectiveId = comp.effectiveId, properties = Map("fr-value" -> Some(value)))
                }
              }

            // Add a new Published Forms card via toolbar button, configure specific app via searchable dropdown, then remove it
            val addPfBtn = ControlsIterator(landingCardsEditor, includeSelf = false)
              .find(_.effectiveId.contains("fr-lce-add-published-forms")).get
            activateControlWithEvent(addPfBtn.effectiveId)(ec)
            val countAfterAdd = afterMoveUpCards.size + 1
            assert(! landingCardsEditor.asInstanceOf[XFormsSingleNodeControl].isValid)

            val pfAppModeSelect =
              unwrapSelect1(
                ControlsIterator(landingCardsEditor, includeSelf = false)
                  .find(isAtCardIteration(_, "fr-lce-pf-app-mode", countAfterAdd))
                  .get
              )
            val pfSpecificItem = pfAppModeSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("specific")).get._1
            setControlValueWithEventSearchNested(pfAppModeSelect.effectiveId, pfSpecificItem.externalValue(pfAppModeSelect.mustEncodeValues))

            val pfAppDropdown =
              ControlsIterator(landingCardsEditor, includeSelf = false)
                .collectFirst {
                  case c: org.orbeon.oxf.xforms.control.XFormsComponentControl
                    if isAtCardIteration(c, "fr-lce-pf-app-select", countAfterAdd) && c.isRelevant => c
                }
                .get
            assert(pfAppDropdown.staticControl.commonBinding.bindingElemId.contains("fr-dropdown-select1-search"))
            sendPickerFrChange(pfAppDropdown, "acme")
            assert(pfAppDropdown.asInstanceOf[XFormsValueControl].getValue(EventCollector.Throw) == "acme")

            activateControlWithEvent(findCardTrigger("fr-lce-remove-btn", countAfterAdd).effectiveId)(ec)
            assert(landingCardsEditor.asInstanceOf[XFormsSingleNodeControl].isValid)

            // The preset menu lists the built-in presets in order, and choosing one appends its card
            val expectedPresets = List(
              "Quick Links (Authoring)"         -> LandingCardsJSON.QuickLinksCard,
              "Admin Links"                     -> LandingCardsJSON.AdminCard,
              "Forms (Published & In Progress)" -> LandingCardsJSON.FormsCard,
              "Published Forms"                 -> LandingCardsJSON.PublishedFormsCard,
              "Form Builder Forms"              -> LandingCardsJSON.FormBuilderFormsCard,
              "Demo Forms"                      -> LandingCardsJSON.DemoFormsCard,
              "Demo Features"                   -> LandingCardsJSON.DemoFeaturesCard,
              "Bookshelf"                       -> LandingCardsJSON.BookshelfCard
            )
            val presetTriggers =
              ControlsIterator(landingCardsEditor, includeSelf = false)
                .collect { case t: XFormsTriggerControl if t.getId == "fr-lce-add-preset" && t.isRelevant && ! t.isReadonly => t }
                .toList
            assert(presetTriggers.flatMap(_.getLabel(EventCollector.Throw)) == expectedPresets.map(_._1))
            presetTriggers.zip(expectedPresets.map(_._2)).foreach { case (trigger, presetCard) =>
              activateControlWithEvent(trigger.effectiveId)(ec)
              val cardsWithPreset = LandingCardsJSON.parseString(landingCardsEditor.asInstanceOf[XFormsValueControl].getValue(EventCollector.Throw)).get.get._1
              assert(cardsWithPreset.size == countAfterAdd)
              assert(cardsWithPreset.last == presetCard)
              activateControlWithEvent(findCardTrigger("fr-lce-remove-btn", countAfterAdd).effectiveId)(ec)
            }

            // Add a new Form Data card via toolbar button, verify both app and form controls use `fr-dropdown-select1-search`
            val addFdBtn = ControlsIterator(landingCardsEditor, includeSelf = false)
              .find(_.effectiveId.contains("fr-lce-add-form-data")).get
            activateControlWithEvent(addFdBtn.effectiveId)(ec)
            assert(! landingCardsEditor.asInstanceOf[XFormsSingleNodeControl].isValid)

            def findCardComponent(subId: String, iterationIndex: Int): org.orbeon.oxf.xforms.control.XFormsComponentControl =
              ControlsIterator(landingCardsEditor, includeSelf = false)
                .collectFirst {
                  case c: org.orbeon.oxf.xforms.control.XFormsComponentControl
                    if isAtCardIteration(c, subId, iterationIndex) && c.isRelevant => c
                }
                .get

            val fdAppDropdown  = findCardComponent("fr-lce-fd-app-select",  countAfterAdd)
            val fdFormDropdown = findCardComponent("fr-lce-fd-form-select", countAfterAdd)
            assert(fdAppDropdown.staticControl.commonBinding.bindingElemId.contains("fr-dropdown-select1-search"))
            assert(fdFormDropdown.staticControl.commonBinding.bindingElemId.contains("fr-dropdown-select1-search"))

            // Select known app `orbeon` and form `builder`
            sendPickerFrChange(fdAppDropdown,  "orbeon")
            sendPickerFrChange(fdFormDropdown, "builder")
            assert(landingCardsEditor.asInstanceOf[XFormsSingleNodeControl].isValid)
            val cardsWithBuilder = LandingCardsJSON.parseString(landingCardsEditor.asInstanceOf[XFormsValueControl].getValue(EventCollector.Throw)).get.get._1
            assert(cardsWithBuilder.last == LandingCard.FormData(
              title       = None,
              description = None,
              thumbnail   = None,
              app         = "orbeon",
              form        = "builder",
              version     = Some(1)
            ))

            // Switching app to a custom open value `acme` clears the mismatched form until a new form is chosen
            sendPickerFrChange(fdAppDropdown, "acme")
            assert(fdFormDropdown.asInstanceOf[XFormsValueControl].getValue(EventCollector.Throw) == "")
            assert(! landingCardsEditor.asInstanceOf[XFormsSingleNodeControl].isValid)
            sendPickerFrChange(fdFormDropdown, "order")
            assert(landingCardsEditor.asInstanceOf[XFormsSingleNodeControl].isValid)
            val cardsWithCustom = LandingCardsJSON.parseString(landingCardsEditor.asInstanceOf[XFormsValueControl].getValue(EventCollector.Throw)).get.get._1
            assert(cardsWithCustom.last == LandingCard.FormData(
              title       = None,
              description = None,
              thumbnail   = None,
              app         = "acme",
              form        = "order",
              version     = Some(1)
            ))

            activateControlWithEvent(findCardTrigger("fr-lce-remove-btn", countAfterAdd).effectiveId)(ec)
            assert(landingCardsEditor.asInstanceOf[XFormsSingleNodeControl].isValid)

            // Add a new Application / Form override (acme / order) via the Add Override modal dialog
            activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("add-override-button").get.effectiveId)(ec)
            val levelSelect  = resolveSelect1("scope-dialog-level-control")
            val appFormItem  = levelSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("app-form")).get._1
            setControlValueWithEventSearchNested(levelSelect.effectiveId, appFormItem.externalValue(levelSelect.mustEncodeValues))

            setOpenSelectOrInputValue("scope-dialog-app-select",  "scope-dialog-app-input",  "acme")
            setOpenSelectOrInputValue("scope-dialog-form-select", "scope-dialog-form-input", "order")

            activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("confirm-scope-dialog-button").get.effectiveId)(ec)

            val configInstance = instance("fr-configuration-instance").get
            def configRoot     = configInstance.rootElement
            val uiInstance     = instance("fr-configuration-ui-instance").get

            // Parent App row (acme / *) must be auto-created before (acme / order), and (acme / order) must be selected
            val overrideNodes = (configRoot / "app-form-overrides" / "override").toList
            assert(overrideNodes.size == 2)
            assert((overrideNodes.head /@ "app").stringValue == "acme" && (overrideNodes.head /@ "form").stringValue == "*")
            assert((overrideNodes(1) /@ "app").stringValue == "acme" && (overrideNodes(1) /@ "form").stringValue == "order")
            assert((uiInstance.rootElement / "selected-scope").stringValue == (overrideNodes(1) /@ "id").stringValue)

            // Verify duplicate detection when editing a profiled app scope onto an existing (app, profiles) combination
            def setDialogAppValue(appName: String): Unit =
              setOpenSelectOrInputValue("scope-dialog-app-select", "scope-dialog-app-input", appName)

            def openAddAndCreateAppProfile(appName: String, profilesValue: String): Unit = {
              activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("add-override-button").get.effectiveId)(ec)
              val lvlSel  = resolveSelect1("scope-dialog-level-control")
              val appItem = lvlSel.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("app")).get._1
              setControlValueWithEventSearchNested(lvlSel.effectiveId, appItem.externalValue(lvlSel.mustEncodeValues))
              setDialogAppValue(appName)
              val profCtrl     = resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("scope-dialog-profiles-control").get
              val closedSelect = ControlsIterator(profCtrl, includeSelf = false).collectFirst { case s: XFormsSelectControl if s.getId == "select" && s.isRelevant => s }.get
              val closedItems  = closedSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).toList
              val desiredProfs = profilesValue.split(" ").toList.filter(_.nonEmpty)
              val matchedItems = desiredProfs.flatMap(p => closedItems.find(_._2 == Left(p)).map(_._1))
              if (matchedItems.size == desiredProfs.size && matchedItems.nonEmpty) {
                val encodedSelected = matchedItems.map(_.externalValue(closedSelect.mustEncodeValues)).mkString(" ")
                setControlValueWithEventSearchNested(closedSelect.effectiveId, encodedSelected)
              } else {
                val openTokensCtrl =
                  ControlsIterator(profCtrl, includeSelf = false)
                    .collectFirst { case c: org.orbeon.oxf.xforms.control.XFormsComponentControl if c.getId == "open-tokens-input" => c }
                    .get
                setControlValueWithEventSearchNested(openTokensCtrl.effectiveId, profilesValue)
              }
              activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("confirm-scope-dialog-button").get.effectiveId)(ec)
            }

            openAddAndCreateAppProfile("orbeon", "internal admin")
            openAddAndCreateAppProfile("acme", "admin internal")

            val editTriggers =
              ControlsIterator(doc.controls.getCurrentControlTree.rootOpt.get, includeSelf = false)
                .filter(c => c.getId == "edit-override-scope-button" && c.isRelevant)
                .toList
            assert(editTriggers.size == 5)
            // Scope order now: acme (0), acme [admin internal] (1), acme / order (2), orbeon (3), orbeon [internal admin] (4)
            activateControlWithEvent(editTriggers(1).effectiveId)(ec)
            val scopeDialog = resolveObject[org.orbeon.oxf.xforms.control.controls.XXFormsDialogControl]("fr-config-scope-dialog").get
            assert(scopeDialog.isDialogVisible)

            // Changing acme [admin internal] -> orbeon must be blocked as a duplicate of orbeon [internal admin]
            setDialogAppValue("orbeon")
            activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("confirm-scope-dialog-button").get.effectiveId)(ec)
            assert(scopeDialog.isDialogVisible)
            activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("cancel-scope-dialog-button").get.effectiveId)(ec)
            assert(! scopeDialog.isDialogVisible)

            // Clean up temporary profiled scopes and re-select acme / order
            val removeTriggers =
              ControlsIterator(doc.controls.getCurrentControlTree.rootOpt.get, includeSelf = false)
                .filter(c => c.getId == "remove-override-scope-button" && c.isRelevant)
                .toList
            // Remove orbeon [internal admin], then orbeon, then acme [admin internal]
            activateControlWithEvent(removeTriggers.last.effectiveId)(ec)
            val removeTriggers2 =
              ControlsIterator(doc.controls.getCurrentControlTree.rootOpt.get, includeSelf = false)
                .filter(c => c.getId == "remove-override-scope-button" && c.isRelevant)
                .toList
            activateControlWithEvent(removeTriggers2.last.effectiveId)(ec)
            val removeTriggers3 =
              ControlsIterator(doc.controls.getCurrentControlTree.rootOpt.get, includeSelf = false)
                .filter(c => c.getId == "remove-override-scope-button" && c.isRelevant)
                .toList
            activateControlWithEvent(removeTriggers3.head.effectiveId)(ec)

            val selectAcmeOrder =
              ControlsIterator(doc.controls.getCurrentControlTree.rootOpt.get, includeSelf = false)
                .filter(c => c.getId == "select-override-scope-button" && c.isRelevant)
                .toList(1)
            activateControlWithEvent(selectAcmeOrder.effectiveId)(ec)

            // Global-only controls must be non-relevant while an override scope is selected
            assert(! resolveObject[XFormsSingleNodeControl]("global-available-languages-value-control").get.isRelevant)
            assert(! resolveObject[XFormsSingleNodeControl]("global-style-theme-value-control").get.isRelevant)
            assert(! resolveObject[XFormsSingleNodeControl]("cache-documents-size-value-control").exists(_.isRelevant))
            assert(! resolveObject[XFormsValueControl]("custom-property-name-control").exists(_.isRelevant))

            // Override default-language to "de" and attachment-max-size-per-file back to Unlimited ("-1") on acme / order using the shared controls
            assert(valueControl.isReadonly)
            setControlValueWithEventSearchNested(overrideSelectControl.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(valueControl.effectiveId, "de")
            setControlValueWithEventSearchNested(attachPerFileOverrideSelect.effectiveId, encodedTrue)
            assert(! attachPerFileQuantity.isRelevant) // Mode stays 'unlimited' on override scope -> stores '-1'

            // Set an invalid XPath on pdf-filename on acme / order, then switch back to Global Settings:
            // unselected-scopes-validation-repeat must surface the error and prevent save-final from persisting invalid data
            setControlValueWithEventSearchNested(pdfOverrideSelectControl.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(pdfValueControl.effectiveId, "concat('unclosed")
            assert(! pdfValueControl.isValid)

            activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("select-global-scope-button").get.effectiveId)(ec)
            assert((uiInstance.rootElement / "selected-scope").stringValue == "__global__")
            assert(resolveObject[XFormsSingleNodeControl]("global-available-languages-value-control").get.isRelevant)
            val globalStyleThemeSelect = resolveSelect1("global-style-theme-value-control")
            assert(globalStyleThemeSelect.isRelevant)
            val theme2025Item = globalStyleThemeSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("2025")).get._1
            setControlValueWithEventSearchNested(globalStyleThemeSelect.effectiveId, theme2025Item.externalValue(globalStyleThemeSelect.mustEncodeValues))
            assert(pdfValueControl.isValid) // Global's own pdf-filename is valid

            SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
            useAndClose(connection.prepareStatement("SELECT count(*) FROM orbeon_form_data WHERE app = 'orbeon' AND form = 'configuration' AND draft = 'N'")) { ps =>
              useAndClose(ps.executeQuery()) { rs =>
                assert(rs.next() && rs.getInt(1) == 0)
              }
            }

            // Select acme / order (iteration 2 of scope-tree-repeat) to fix the invalid XPath, and set smtp port on acme / * (iteration 1)
            val selectScopeTriggers =
              ControlsIterator(doc.controls.getCurrentControlTree.rootOpt.get, includeSelf = false)
                .filter(c => c.getId == "select-override-scope-button" && c.isRelevant)
                .toList
            assert(selectScopeTriggers.size == 2)

            activateControlWithEvent(selectScopeTriggers(1).effectiveId)(ec)
            assert(! pdfValueControl.isValid)
            setControlValueWithEventSearchNested(pdfValueControl.effectiveId, "concat('order-', fr:document-id())")
            assert(pdfValueControl.isValid)

            activateControlWithEvent(selectScopeTriggers.head.effectiveId)(ec)
            setControlValueWithEventSearchNested(smtpPortOverrideSelect.effectiveId, encodedTrue)
            setControlValueWithEventSearchNested(smtpPortValue.effectiveId, numberExternalValue("2525"))
            assert(smtpPortValue.isValid)

            // Switch back to Global Settings
            activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("select-global-scope-button").get.effectiveId)(ec)

            // Verify default empty custom property row: present on load, valid and unbadged when blank,
            // invalid if a value is entered without a name, and omitted upon save when left blank
            val customPropsNodes    = configRoot / "custom-properties"
            val initialCustomProps  = (customPropsNodes / "property").toList
            assert(initialCustomProps.size == 1)
            assert((initialCustomProps.head /@ "name").stringValue == "")
            assert((initialCustomProps.head /@ "type").stringValue == "xs:string")
            assert(initialCustomProps.head.stringValue == "")

            assert(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("fr-configuration-tabs").isEmpty)

            def customTabLabelHtml: String =
              ControlsIterator(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("fr-configuration-categories-tabs").get, includeSelf = false)
                .collect { case c: XFormsValueControl => c.getValue(EventCollector.Throw) }
                .find(_.contains("Custom Properties"))
                .get

            assert(! customTabLabelHtml.contains("fr-config-tab-badge"))

            val customNameControl     = resolveObject[XFormsValueControl]("custom-property-name-control").get
            val customTypeControl     = resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("custom-property-type-control").get
            val customValueControl    = resolveObject[XFormsValueControl]("custom-property-value-control").get
            val customProfilesControl = resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("custom-property-profiles-control").get
            assert(customNameControl.getHint(EventCollector.Throw).contains("e.g. oxf.custom.my-property"))
            assert(customProfilesControl.getHint(EventCollector.Throw).isEmpty)
            for (ctrl <- List(customNameControl, customTypeControl, customValueControl, customProfilesControl))
              assert(ctrl.getHelp(EventCollector.Throw).exists(_.trim.nonEmpty))
            assert(customNameControl.isValid)

            setControlValueWithEventSearchNested(customValueControl.effectiveId, "orphan-value")
            assert(! customNameControl.isValid)
            assert(customTabLabelHtml.contains("fr-config-tab-badge"))

            setControlValueWithEventSearchNested(customValueControl.effectiveId, "")
            assert(customNameControl.isValid)
            assert(! customTabLabelHtml.contains("fr-config-tab-badge"))

            // Verify default empty resource row: present on load, valid and unbadged when blank,
            // invalid if a value is entered without a name, and omitted upon save when left blank
            val initialResources = (configRoot / "resources" / "message").toList
            assert(initialResources.size == 1)
            assert(initialResources.head.attValue("*:lang") == "*")
            assert((initialResources.head /@ "name").stringValue == "")
            assert((initialResources.head /@ "html").stringValue == "false")
            assert(initialResources.head.stringValue == "")

            def resourcesTabLabelHtml: String =
              ControlsIterator(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("fr-configuration-categories-tabs").get, includeSelf = false)
                .collect { case c: XFormsValueControl => c.getValue(EventCollector.Throw) }
                .find(_.contains("Resources"))
                .get

            assert(! resourcesTabLabelHtml.contains("fr-config-tab-badge"))

            val resourcesEditor      = resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("global-resources-editor").get
            val resNameSelectControl = ControlsIterator(resourcesEditor, includeSelf = false).collectFirst { case c: XFormsSingleNodeControl if c.getId == "fr-resources-editor-name-select" => c }.get
            val resValueInputControl = ControlsIterator(resourcesEditor, includeSelf = false).collectFirst { case c: XFormsValueControl if c.getId == "fr-resources-editor-value-input" => c }.get
            assert(resNameSelectControl.isValid)
            assert(resValueInputControl.isValid)

            setControlValueWithEventSearchNested(resValueInputControl.effectiveId, "orphan-resource")
            assert(! resNameSelectControl.isValid)
            assert(FormRunner.countValidationsByLevel(org.orbeon.xforms.analysis.model.ValidationLevel.ErrorLevel) == 1)
            assert(resourcesTabLabelHtml.contains("fr-config-tab-badge"))

            setControlValueWithEventSearchNested(resValueInputControl.effectiveId, "")
            assert(resNameSelectControl.isValid)
            assert(resValueInputControl.isValid)
            assert(FormRunner.countValidationsByLevel(org.orbeon.xforms.analysis.model.ValidationLevel.ErrorLevel) == 0)
            assert(! resourcesTabLabelHtml.contains("fr-config-tab-badge"))

            // Leave the default first row empty and add a second custom property
            val templatePropNodes = configRoot / "templates" / "property"
            val inserted          = XFormsAPI.insert(into = customPropsNodes, origin = templatePropNodes, after = customPropsNodes / "property")
            XFormsAPI.setvalue(inserted /@ "name", "oxf.test.custom.persistence.prop")
            XFormsAPI.setvalue(inserted /@ "type", "xs:integer")
            XFormsAPI.setvalue(inserted, "42")
            XFormsAPI.rebuild("fr-form-model")
            XFormsAPI.recalculate("fr-form-model")
            XFormsAPI.refresh("fr-form-model")
            assert((customPropsNodes / "property").size == 2)
            assert(customTabLabelHtml.contains(">1<"))

            // Configure custom control settings for fr:number via the <xxf:dynamic> Control Settings dialog
            def controlSettingsTabLabelHtml: String =
              ControlsIterator(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("fr-configuration-categories-tabs").get, includeSelf = false)
                .collect { case c: XFormsValueControl => c.getValue(EventCollector.Throw) }
                .find(_.contains("Control Settings"))
                .get

            assert(! controlSettingsTabLabelHtml.contains("fr-config-tab-badge"))

            val controlSettingsEditor = resolveObject[org.orbeon.oxf.xforms.control.XFormsComponentControl]("fr-config-control-settings-editor").get
            val editorContainer       = controlSettingsEditor.nestedContainerOpt.get
            val editorState           = editorContainer.findInstance("state").get.rootElement

            def findInEditor(staticId: String): Option[org.orbeon.oxf.xforms.control.XFormsControl] =
              ControlsIterator(controlSettingsEditor, includeSelf = false)
                .find(c => c.staticControl.staticId == staticId)

            XFormsAPI.setvalue(editorState / "selection", "fr:number")
            doc.synchronizeAndRefresh()
            activateControlWithEvent(findInEditor("configure-control-settings-button").get.effectiveId)(ec)

            def isInlineEditorOpen: Boolean =
              findInEditor("control-details-editor-group").exists(_.isRelevant)

            assert(isInlineEditorOpen)

            val dynamicRoot = findInEditor("control-details-dynamic").get
            def findDynamicValueControl(staticId: String): XFormsValueControl =
              ControlsIterator(dynamicRoot, includeSelf = false)
                .collectFirst { case c: XFormsValueControl if c.getId == staticId && c.isRelevant => c }
                .get

            val digitsControl = findDynamicValueControl("digits-after-decimal-control")
            setControlValueWithEventSearchNested(digitsControl.effectiveId, numberExternalValue("2"))
            assert(digitsControl.getValue(EventCollector.Throw) == "2")

            // Set both decimal-separator and grouping-separator to "." -> invalid ("separators-must-differ"), confirm must stay open
            val decSepControl = findDynamicValueControl("decimal-separator-control")
            val grpSepControl = findDynamicValueControl("grouping-separator-control")
            val decSelect1 = ControlsIterator(decSepControl, includeSelf = false).collectFirst { case s: XFormsSelect1Control if s.getId == "select1" => s }.get
            val grpSelect1 = ControlsIterator(grpSepControl, includeSelf = false).collectFirst { case s: XFormsSelect1Control if s.getId == "select1" => s }.get
            val dotDecItem = decSelect1.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left(".")).get._1
            val dotGrpItem = grpSelect1.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left(".")).get._1
            setControlValueWithEventSearchNested(decSelect1.effectiveId, dotDecItem.externalValue(decSelect1.mustEncodeValues))
            setControlValueWithEventSearchNested(grpSelect1.effectiveId, dotGrpItem.externalValue(grpSelect1.mustEncodeValues))

            activateControlWithEvent(findInEditor("confirm-control-settings-editor-button").get.effectiveId)(ec)
            assert(isInlineEditorOpen)

            // Choose "No separator" ("&#2262;" = decimal 2262 -> "") for grouping-separator and apply
            val noneGrpItem = grpSelect1.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left(2262.toChar.toString)).get._1
            setControlValueWithEventSearchNested(grpSelect1.effectiveId, noneGrpItem.externalValue(grpSelect1.mustEncodeValues))

            activateControlWithEvent(findInEditor("confirm-control-settings-editor-button").get.effectiveId)(ec)
            assert(! isInlineEditorOpen)
            assert(controlSettingsTabLabelHtml.contains(">1<"))

            // Run save-final process
            SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
          }

          // 3. Verify that data was saved in orbeon_form_data under orbeon / configuration / _
          val SelectXmlSql =
            """SELECT xml
              |FROM orbeon_form_data
              |WHERE app = 'orbeon' AND form = 'configuration' AND document_id = '_' AND draft = 'N' AND deleted = 'N'""".stripMargin
          useAndClose(connection.prepareStatement(SelectXmlSql)) { ps =>
            useAndClose(ps.executeQuery()) { rs =>
              assert(rs.next())
              val savedXml = rs.getString(1)
              assert(savedXml.contains("oxf.fr.default-language.*.*"))
              assert(savedXml.contains("oxf.fr.default-language.acme.order"))
              assert(savedXml.contains("oxf.fr.email.smtp.port.acme.*"))
              assert(savedXml.contains("oxf.test.custom.persistence.prop"))
              assert(savedXml.contains("oxf.xforms.xbl.fr.number.digits-after-decimal.*.*"))
              assert(! savedXml.contains("""name="""""))
              assert(! savedXml.contains("data-format-version"))
            }
          }

          // 4. Verify that PropertyLoader loads the saved properties via PersistencePropertyProvider
          ProcessorService.withProcessorService(processorService) {
            PersistencePropertyProvider.invalidateCache()
            ec.getRequest.getAttributesMap.remove(PropertyLoader.RequestPropertiesAttributeName)

            val store = PropertyLoader.getPropertyStore(Option(ec.getRequest))
            assert(store.globalPropertySet.getString("oxf.fr.default-language.my-app.my-form").contains("fr"))
            assert(store.globalPropertySet.getString("oxf.fr.default-language.acme.order").contains("de"))
            assert(store.globalPropertySet.getString("oxf.fr.detail.pdf.filename.acme.order").contains("concat('order-', fr:document-id())"))
            assert(store.globalPropertySet.getString("oxf.fr.available-languages.my-app.my-form").contains("en fr es"))
            assert(store.globalPropertySet.getString("oxf.fr.available-languages").contains("en fr de"))
            assert(store.globalPropertySet.getString("oxf.fr.style.theme").contains("2025"))
            assert(store.globalPropertySet.getString("oxf.fr.pdf.jpeg.compression").contains("0.85"))
            assert(store.globalPropertySet.getString("oxf.fr.home.table.link-to").contains("new summary"))
            assert(store.globalPropertySet.getString("oxf.fr.home.remote-servers").contains("staging.example.org"))
            assert(store.globalPropertySet.getString("oxf.fr.detail.warn-when-data-unsafe.my-app.my-form").contains("count(//*[xxf:non-blank()]) gt 0"))
            assert(store.globalPropertySet.getString("oxf.fr.email.smtp.port.my-app.my-form").contains("587"))
            assert(store.globalPropertySet.getString("oxf.fr.email.smtp.port.acme.order").contains("2525"))
            assert(store.globalPropertySet.getString("oxf.fr.detail.attachment.max-size-per-file.my-app.my-form").contains("10000000"))
            assert(store.globalPropertySet.getString("oxf.fr.detail.attachment.max-size-per-file.acme.order").contains("-1"))
            assert(store.globalPropertySet.getString("oxf.fr.detail.attachment.max-size-aggregate-per-control.my-app.my-form").contains("500000"))
            assert(store.globalPropertySet.getIntOpt("oxf.test.custom.persistence.prop").contains(42))
            assert(store.globalPropertySet.getString("oxf.xforms.xbl.fr.number.digits-after-decimal.my-app.my-form").contains("2"))
            assert(store.globalPropertySet.getString("oxf.xforms.xbl.fr.number.decimal-separator.my-app.my-form").contains("."))
            assert(store.globalPropertySet.getPropertyOpt("oxf.xforms.xbl.fr.number.grouping-separator.my-app.my-form").map(_.stringValue).contains(""))
            assert(store.globalPropertySet.getString("oxf.xforms.cache.static-states.max-size-bytes").contains("256000000"))
            assert(store.globalPropertySet.getString("oxf.xforms.cache.static-states.max-idle").contains("45m"))
            assert(store.globalPropertySet.getIntOpt("oxf.xforms.cache.live-documents.size").contains(25))
            assert(store.globalPropertySet.getIntOpt("oxf.core.cache.pipelines.size").contains(3000))
            assert(store.globalPropertySet.getString("oxf.core.cache.pipelines.max-idle").contains("30m"))
            assert(store.globalPropertySet.getIntOpt("oxf.core.cache.xpath.size").contains(25000))
            assert(store.globalPropertySet.getString("oxf.core.cache.xpath.max-size-bytes").contains("8%"))
            val savedLandingCards = LandingCardsJSON.parseString(store.globalPropertySet.getString("oxf.fr.landing.cards")).get.get._1
            assert(savedLandingCards.head == LandingCardsJSON.DemoFeaturesCard)

            // Verify live ObjectCache reconfiguration from reloaded PropertySet without restart
            val xpathCache = ObjectCache.instance("core.cache.xpath", 20000)
            val _          = (XFormsStaticStateCache.getCacheForDiagnostics, XFormsDocumentCache.getCacheForDiagnostics)
            ObjectCache.configureAllIfNeeded(store.globalPropertySet)
            assert(XFormsStaticStateCache.getCacheForDiagnostics.getMaxSizeBytes.contains(256_000_000L))
            assert(XFormsStaticStateCache.getCacheForDiagnostics.getMaxIdleMillis.contains(45L * 60_000L))
            assert(XFormsDocumentCache.getCacheForDiagnostics.getMaxSize == 25)
            assert(ObjectCache.instance.getMaxSize == 3000)
            assert(ObjectCache.instance.getMaxIdleMillis.contains(30L * 60_000L))
            assert(xpathCache.getMaxSize == 25000)
            assert(xpathCache.getMaxSizeBytes.isDefined)
          }
        }

        // 5. Open /fr/orbeon/configuration/edit/_ and verify UI instance reflects saved properties
        val (processorService2, docOpt2, _) =
          runFormRunner(
            app        = "orbeon",
            form       = "configuration",
            mode       = "edit",
            documentId = Some("_")
          )

        assert(docOpt2.isDefined)
        val doc2 = docOpt2.get

        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService2, doc2) {
            val configInstance  = instance("fr-configuration-instance").get
            val configRoot      = configInstance.rootElement
            val defaultLangNode = (configRoot / "curated" / "system" / "default-language").head

            assert((defaultLangNode /@ "override").stringValue == "true")
            assert((defaultLangNode /@ "value").stringValue == "fr")

            val reloadedPipelinesSize = (configRoot / "curated" / "caches" / "cache-pipelines-size").head
            assert((reloadedPipelinesSize /@ "override").stringValue == "true")
            assert((reloadedPipelinesSize /@ "value").stringValue == "3000")

            val reloadedXpathBytes = (configRoot / "curated" / "caches" / "cache-xpath-max-size-bytes").head
            assert((reloadedXpathBytes /@ "override").stringValue == "true")
            assert((reloadedXpathBytes /@ "value").stringValue == "8%")
            assert((reloadedXpathBytes / "percentage").stringValue == "0.08")

            val reloadedPerFileNode = (configRoot / "curated" / "attachments" / "attachment-max-size-per-file").head
            assert((reloadedPerFileNode /@ "value").stringValue == "10000000")
            assert((reloadedPerFileNode / "quantity").stringValue == "10")
            assert((reloadedPerFileNode / "quantity" /@ "unit").stringValue == "MB")

            val reloadedPerCtrlNode = (configRoot / "curated" / "attachments" / "attachment-max-size-aggregate-per-control").head
            assert((reloadedPerCtrlNode /@ "value").stringValue == "500000")
            assert((reloadedPerCtrlNode / "quantity").stringValue == "500")
            assert((reloadedPerCtrlNode / "quantity" /@ "unit").stringValue == "KB")

            assert(resolveObject[XFormsValueControl]("landing-cards-value-control").isEmpty)
            mountCategoryTabs(doc2, "landing-tab")
            val reloadedLandingCardsJson = resolveObject[XFormsValueControl]("landing-cards-value-control").get.getValue(EventCollector.Throw)
            assert(LandingCardsJSON.parseString(reloadedLandingCardsJson).get.get._1.head == LandingCardsJSON.DemoFeaturesCard)

            val reloadedOverrides = (configRoot / "app-form-overrides" / "override").toList
            assert(reloadedOverrides.size == 2)
            assert((reloadedOverrides.head /@ "app").stringValue == "acme" && (reloadedOverrides.head /@ "form").stringValue == "*")
            assert((reloadedOverrides(1) /@ "app").stringValue == "acme" && (reloadedOverrides(1) /@ "form").stringValue == "order")
            assert(((reloadedOverrides(1) / "curated" / "system" / "default-language").head /@ "value").stringValue == "de")

            val reloadedCustomProps = (configRoot / "custom-properties" / "property").toList
            assert(reloadedCustomProps.size == 1)
            val customPropNode = reloadedCustomProps.head
            assert((customPropNode /@ "name").stringValue == "oxf.test.custom.persistence.prop")
            assert((customPropNode /@ "type").stringValue == "xs:integer")
            assert(customPropNode.stringValue == "42")

            val reloadedControlSettings = (configRoot / "control-settings" / *).toList
            assert(reloadedControlSettings.size == 1)
            assert(reloadedControlSettings.head.localname == "number")
            assert((reloadedControlSettings.head /@ "digits-after-decimal").stringValue == "2")
            assert((reloadedControlSettings.head /@ "decimal-separator").stringValue == ".")
            assert((reloadedControlSettings.head /@ "grouping-separator").stringValue == "")
          }
        }
      }
      PersistencePropertyProvider.invalidateCache()
      ObjectCache.configureAllIfNeeded(org.orbeon.oxf.properties.Properties.instance.getPropertySet)
    }

    it("must re-unroll cached pages when theme changes via orbeon/configuration and hit cache thereafter") {
      withTempSQLite { _ =>

        def fetchHtmlAndEvents(url: String): (String, List[org.orbeon.oxf.test.TestHttpClient.CacheEvent]) = {
          val (_, response, _, events) =
            org.orbeon.oxf.test.TestHttpClient.connect(
              url     = url,
              method  = org.orbeon.oxf.http.HttpMethod.GET,
              headers = Map.empty,
              content = None
            )
          val html =
            try {
              useAndClose(response.content.stream) { is =>
                new String(is.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
              }
            } finally {
              response.disconnect()
            }
          (html, events)
        }

        def staticStateEventOpt(events: List[org.orbeon.oxf.test.TestHttpClient.CacheEvent]): Option[org.orbeon.oxf.test.TestHttpClient.StaticState] =
          events.collectFirst { case ss: org.orbeon.oxf.test.TestHttpClient.StaticState => ss }

        val BundledCssHashRegex = """/orbeon-([0-9a-f]+)\.css""".r

        def resolvedCssPaths(html: String): Set[String] =
          BundledCssHashRegex
            .findAllMatchIn(html)
            .map(_.group(1))
            .flatMap(hash => org.orbeon.oxf.xforms.XFormsStores.assetBundlesStore.get(hash).toList.flatMap(_.asInstanceOf[Array[String]]))
            .toSet

        val LandingUrl = "/fr/"
        val FormUrl    = "/fr/issue/6707/new"

        // 1. Prime caches for Landing page (global `oxf.fr.style.theme`) and Detail page (`oxf.fr.style.theme.*.*`)
        val (initialLandingHtml, _) = fetchHtmlAndEvents(LandingUrl)
        val (initialFormHtml, _)    = fetchHtmlAndEvents(FormUrl)
        val initialLandingDoc       = org.jsoup.Jsoup.parse(initialLandingHtml)
        assert(initialLandingDoc.select("#fr-landing-panel-demos .xbl-fr-card-published-forms").size() == 2)
        assert(initialLandingDoc.select("#fr-landing-panel-workspace .xbl-fr-card-published-forms").size() == 1)
        assert(resolvedCssPaths(initialLandingHtml).contains("/apps/fr/themes/2026/theme.css"))
        assert(! resolvedCssPaths(initialLandingHtml).contains("/apps/fr/themes/2025/theme.css"))
        assert(resolvedCssPaths(initialFormHtml).contains("/apps/fr/themes/2026/theme.css"))
        assert(! resolvedCssPaths(initialFormHtml).contains("/apps/fr/themes/2025/theme.css"))

        // 2. Repeat loads without property changes must hit both pipeline and static-state caches (`read = false, found = true`)
        val (_, warmLandingEvents1) = fetchHtmlAndEvents(LandingUrl)
        val (_, warmFormEvents1)    = fetchHtmlAndEvents(FormUrl)
        assert(staticStateEventOpt(warmLandingEvents1).exists(ss => ! ss.read && ss.found))
        assert(staticStateEventOpt(warmFormEvents1).exists(ss => ! ss.read && ss.found))

        // 3. Open `/fr/orbeon/configuration/new`, change both global and form theme to `2025`, and save
        val (processorService, docOpt, _) =
          runFormRunner(
            app  = "orbeon",
            form = "configuration",
            mode = "new"
          )

        assert(docOpt.isDefined)
        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService, docOpt.get) {
            mountCategoryTabs(docOpt.get, "appearance-tab")
            val globalStyleThemeSelect = resolveSelect1("global-style-theme-value-control")
            val globalTheme2025Item    = globalStyleThemeSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("2025")).get._1
            setControlValueWithEventSearchNested(globalStyleThemeSelect.effectiveId, globalTheme2025Item.externalValue(globalStyleThemeSelect.mustEncodeValues))

            val formStyleThemeSelect = resolveSelect1("style-theme-value-control")
            val formTheme2025Item    = formStyleThemeSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("2025")).get._1
            setControlValueWithEventSearchNested(formStyleThemeSelect.effectiveId, formTheme2025Item.externalValue(formStyleThemeSelect.mustEncodeValues))

            SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
          }
        }

        // 4. Next loads must re-unroll (`read = true`) and serve the `2025` theme CSS immediately
        val (updatedLandingHtml, reloadLandingEvents) = fetchHtmlAndEvents(LandingUrl)
        val (updatedFormHtml,    reloadFormEvents)    = fetchHtmlAndEvents(FormUrl)
        assert(staticStateEventOpt(reloadLandingEvents).exists(_.read))
        assert(staticStateEventOpt(reloadFormEvents).exists(_.read))
        assert(resolvedCssPaths(updatedLandingHtml).contains("/apps/fr/themes/2025/theme.css"))
        assert(! resolvedCssPaths(updatedLandingHtml).contains("/apps/fr/themes/2026/theme.css"))
        assert(resolvedCssPaths(updatedFormHtml).contains("/apps/fr/themes/2025/theme.css"))
        assert(! resolvedCssPaths(updatedFormHtml).contains("/apps/fr/themes/2026/theme.css"))

        // 5. Subsequent loads without further database changes must hit pipeline and static-state caches again
        val (cachedLandingHtml, warmLandingEvents2) = fetchHtmlAndEvents(LandingUrl)
        val (cachedFormHtml,    warmFormEvents2)    = fetchHtmlAndEvents(FormUrl)
        assert(staticStateEventOpt(warmLandingEvents2).exists(ss => ! ss.read && ss.found))
        assert(staticStateEventOpt(warmFormEvents2).exists(ss => ! ss.read && ss.found))
        assert(resolvedCssPaths(cachedLandingHtml).contains("/apps/fr/themes/2025/theme.css"))
        assert(resolvedCssPaths(cachedFormHtml).contains("/apps/fr/themes/2025/theme.css"))
      }
      PersistencePropertyProvider.invalidateCache()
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

    it("must synchronize unified fr:buttons-editor custom button, label, XPath rule, and process without duplicate properties and validate XPath") {
      withTempSQLite { connection =>
        val (processorService, docOpt, _) =
          runFormRunner(
            app  = "orbeon",
            form = "configuration",
            mode = "new"
          )

        assert(docOpt.isDefined)
        val doc = docOpt.get

        withTestExternalContext { implicit ec =>
          withFormRunnerDocument(processorService, doc) {
            mountCategoryTabs(doc, "detail-buttons-tab")
            val editorCtrl = resolveObject[org.orbeon.oxf.xforms.control.XFormsComponentControl]("fr-config-buttons-editor").get

            def findInButtonsEditor[T <: org.orbeon.oxf.xforms.control.XFormsControl : scala.reflect.ClassTag](staticId: String): T =
              ControlsIterator(editorCtrl, includeSelf = false)
                .collectFirst { case c: T if c.getId == staticId && c.isRelevant => c }
                .getOrElse {
                  val allMatches = ControlsIterator(editorCtrl, includeSelf = false)
                    .filter(_.getId == staticId)
                    .map(c => s"${c.effectiveId}(relevant=${c.isRelevant}, class=${c.getClass.getSimpleName})")
                    .toList
                  val dlgStr = editorCtrl.nestedContainerOpt
                    .flatMap(_.findInstance("dialog"))
                    .map(instanceToString)
                    .getOrElse("<no-dialog-instance/>")
                  fail(s"Control `$staticId` not found/relevant in `${editorCtrl.effectiveId}` (editorRelevant=${editorCtrl.isRelevant}, matches=$allMatches, dlg=$dlgStr)")
                }

            // 1. Open Configure Button dialog in add-custom mode via fr-configure-button
            doc.withOutermostActionHandler {
              dispatch(
                name        = "fr-configure-button",
                effectiveId = editorCtrl.effectiveId,
                properties  = Map(
                  "bar"        -> Some("edit"),
                  "name"       -> Some("approve"),
                  "add-to-bar" -> Some("true")
                )
              )
            }

            // 2. Configure icon + single label, enabled XPath formula, and modal loading indicator
            val labelModeCtrl = unwrapSelect1(findInButtonsEditor[XFormsControl]("fr-be-label-mode-select"))
            val singleItem    = labelModeCtrl.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("single")).get._1
            setControlValueWithEventSearchNested(labelModeCtrl.effectiveId, singleItem.externalValue(labelModeCtrl.mustEncodeValues))

            val singleTextCtrl = findInButtonsEditor[XFormsValueControl]("fr-be-single-label-input")
            setControlValueWithEventSearchNested(singleTextCtrl.effectiveId, "Approve Order")

            val enabledModeCtrl = unwrapSelect1(findInButtonsEditor[XFormsControl]("fr-be-enabled-mode-select"))
            val xpathModeItem   = enabledModeCtrl.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("xpath")).get._1
            setControlValueWithEventSearchNested(enabledModeCtrl.effectiveId, xpathModeItem.externalValue(enabledModeCtrl.mustEncodeValues))

            val enabledXpathCtrl = findInButtonsEditor[XFormsValueControl]("fr-be-enabled-xpath-input")
            // Verify invalid XPath blocks apply
            setControlValueWithEventSearchNested(enabledXpathCtrl.effectiveId, "fr:mode( =")
            activateControlWithEvent(findInButtonsEditor[org.orbeon.oxf.xforms.control.XFormsControl]("fr-be-apply-dialog-btn").effectiveId)
            val configRootBeforeValid = instance("fr-configuration-instance").get.rootElement
            assert((configRootBeforeValid / "detail-buttons" / "button").isEmpty)

            // Fix XPath formula & select modal loading indicator, then apply
            setControlValueWithEventSearchNested(enabledXpathCtrl.effectiveId, "fr:mode() = 'edit'")
            val loadingCtrl = unwrapSelect1(findInButtonsEditor[XFormsControl]("fr-be-loading-select"))
            val modalItem   = loadingCtrl.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("modal")).get._1
            setControlValueWithEventSearchNested(loadingCtrl.effectiveId, modalItem.externalValue(loadingCtrl.mustEncodeValues))

            activateControlWithEvent(findInButtonsEditor[org.orbeon.oxf.xforms.control.XFormsControl]("fr-be-apply-dialog-btn").effectiveId)

            // 3. Verify single-source-of-truth sync into <detail-buttons> and <resources>
            val configRoot = instance("fr-configuration-instance").get.rootElement
            val editBar    = (configRoot / "detail-buttons" / "bar").find(b => (b /@ "name").stringValue == "edit").get
            val afterDlg   = editorCtrl.nestedContainerOpt.flatMap(_.findInstance("dialog")).map(instanceToString).getOrElse("")
            val afterItems = editorCtrl.nestedContainerOpt.flatMap(_.findInstance("bar-items")).map(instanceToString).getOrElse("")
            assert((editBar /@ "override").stringValue == "true", s"dlg=$afterDlg\nbar-items=$afterItems")
            assert((editBar /@ "value").stringValue.endsWith(" approve"), s"dlg=$afterDlg\nbar-items=$afterItems")

            val approveRule = (configRoot / "detail-buttons" / "button").find(b => (b /@ "name").stringValue == "approve").get
            assert((approveRule /@ "enabled-override").stringValue == "true")
            assert((approveRule /@ "enabled").stringValue == "fr:mode() = 'edit'")
            assert((approveRule /@ "loading-override").stringValue == "true")
            assert((approveRule /@ "loading-indicator").stringValue == "modal")

            val approveMsgs = (configRoot / "resources" / "message").filter(m => (m /@ "name").stringValue == "buttons.approve")
            assert(approveMsgs.size == 1)
            assert(approveMsgs.head.stringValue == "Approve Order")

            // Save configuration to SQLite and verify zero duplicate <property> entries
            SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
          }

          useAndClose(connection.prepareStatement("SELECT xml FROM orbeon_form_data WHERE app = 'orbeon' AND form = 'configuration' AND draft = 'N' AND deleted = 'N'")) { ps =>
            useAndClose(ps.executeQuery()) { rs =>
              assert(rs.next())
              val savedPropsDoc = IOSupport.readOrbeonDom(rs.getString(1))
              val propNames     = savedPropsDoc.getRootElement.elements("property").map(_.attributeValue("name")).toList
              assert(propNames.distinct.size == propNames.size)
              assert(propNames.contains("oxf.fr.detail.buttons.*.*"))
              assert(propNames.contains("oxf.fr.detail.button.approve.enabled.*.*"))
              assert(propNames.contains("oxf.fr.detail.loading-indicator.approve.*.*"))
              assert(propNames.contains("oxf.fr.resource.*.*.*.buttons.approve"))
            }
          }
        }
      }
      PersistencePropertyProvider.invalidateCache()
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
          |    <property as="xs:boolean" name="oxf.fb.mcp.enable"                                          value="true"/>
          |    <property as="xs:boolean" name="oxf.fb.mcp.token.enable"                                    value="false"/>
          |    <property as="xs:integer" name="oxf.fb.mcp.token.validity"                                  value="120"/>
          |    <property as="xs:boolean" name="oxf.fr.mcp.enable"                                          value="true"/>
          |    <property as="xs:boolean" name="oxf.fr.mcp.token.enable"                                    value="true"/>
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
      assert(curated.element("mcp").element("fr-mcp-enable").attributeValue("value") == "true")
      assert(curated.element("mcp").element("fr-mcp-token-validity").attributeValue("value") == "90")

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
      assert(defs.size == 48)
      val byName = defs.map(d => d.getName -> d.getValue.toString).toMap
      assert(byName("oxf.fr.mcp.enable") == "true")
      assert(byName("oxf.fb.mcp.token.validity") == "120")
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

    it("must manage operational passwords, Step 1 to Step 2 fallback promotion, user-defined secrets, and custom-property guardrails end-to-end in orbeon/configuration UI with zero plaintext leakage (#2745)") {
      val kek1               = "Primary-Configuration-KEK-Secret-2026!"
      val step1BootFieldPass = "Step1-Legacy-Boot-Field-Password-2026!"
      val step2NewFieldPass  = "Step2-Rotated-DB-Field-Password-2026!"
      val newAccessTokenPass = "Step2-Access-Token-Signing-Secret-2026!"
      val crmApiTokenPlain   = "Bearer-CRM-Super-Secret-Integration-42!"
      val allPlaintexts      = List(step1BootFieldPass, step2NewFieldPass, newAccessTokenPass, crmApiTokenPlain)

      val bootProps =
        PropertySet.forTests(
          List(
            PropertyParams(Map.empty, ConfigurationSecretCrypto.RootKeyProperty, XMLConstants.XS_STRING_QNAME, kek1),
            PropertyParams(Map.empty, "oxf.crypto.kdf.iterations", XMLConstants.XS_INTEGER_QNAME, "1000"),
            PropertyParams(Map.empty, "oxf.fr.field-encryption.password", XMLConstants.XS_STRING_QNAME, step1BootFieldPass)
          )
        )

      ConfigurationSecretCrypto.withTestEnvironment(Map.empty) {
        ConfigurationSecretCrypto.withTestBootPropertySet(bootProps) {
          withTempSQLite { connection =>
            val (processorService, docOpt, _) =
              runFormRunner(
                app  = "orbeon",
                form = "configuration",
                mode = "new"
              )

            assert(docOpt.isDefined)
            val doc = docOpt.get

            withTestExternalContext { implicit ec =>
              withFormRunnerDocument(processorService, doc) {
                // Step 1 detection: boot `oxf.fr.field-encryption.password` is reported with `external-source="boot"`
                val initConfigRoot = instance("fr-configuration-instance").get.rootElement
                val initFepNode    = (initConfigRoot / "system-secrets" / "field-encryption-password").head
                assert((initFepNode /@ "external-source").stringValue == "boot")
                assert((initFepNode /@ "envelope").stringValue.isEmpty)

                // 1. Custom Properties sensitivity guardrail blocks plaintext sensitive names
                mountCategoryTabs(doc, "custom-properties-tab", "security-tab", "encryption-tab")
                val customNameCtrl = resolveObject[XFormsValueControl]("custom-property-name-control").get
                setControlValueWithEventSearchNested(customNameCtrl.effectiveId, "oxf.fr.email.smtp.credentials.password.*.*")
                assert(! customNameCtrl.isValid)
                setControlValueWithEventSearchNested(customNameCtrl.effectiveId, "oxf.fr.secret.my-token.*.*")
                assert(! customNameCtrl.isValid)
                setControlValueWithEventSearchNested(customNameCtrl.effectiveId, "")
                assert(customNameCtrl.isValid)

                // 1b. "Set Read-Fallback Password…" must not offer to generate a password
                activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("set-field-encryption-fallback-button").get.effectiveId)
                assert(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("generate-system-password-button").forall(! _.isRelevant))
                activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("cancel-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "false")

                // 2. Rotate Field-Level Encryption Password from Step 1 boot property -> Step 2 DB encrypted + automatic read-fallback promotion
                activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("set-field-encryption-password-button").get.effectiveId)
                assert(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("generate-system-password-button").exists(_.isRelevant))

                // Weak password must be rejected
                val sysPwdInput = resolveObject[XFormsValueControl]("system-password-secret-control").get
                setControlValueWithEventSearchNested(sysPwdInput.effectiveId, "too-short")
                activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "true")

                // Strong password WITHOUT checking "I have saved this password" must be rejected for field-encryption-password
                setControlValueWithEventSearchNested(sysPwdInput.effectiveId, step2NewFieldPass)
                activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "true")

                // Check "I have saved this password" WITHOUT re-encryption acknowledgment must still be rejected during rotation
                val savedConfirmCtrl   = resolveObject[XFormsSingleNodeControl]("confirm-saved-encryption-password-control").get
                val savedConfirmSelect = ControlsIterator(savedConfirmCtrl, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
                val encodedTrue        = savedConfirmSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).next()._1.externalValue(savedConfirmSelect.mustEncodeValues)
                setControlValueWithEventSearchNested(savedConfirmSelect.effectiveId, encodedTrue)
                activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "true")

                // Check re-encryption acknowledgment and apply
                val reencConfirmCtrl   = resolveObject[XFormsSingleNodeControl]("confirm-reencrypt-encryption-password-control").get
                val reencConfirmSelect = ControlsIterator(reencConfirmCtrl, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
                val encodedReencTrue   = reencConfirmSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).next()._1.externalValue(reencConfirmSelect.mustEncodeValues)
                setControlValueWithEventSearchNested(reencConfirmSelect.effectiveId, encodedReencTrue)
                activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "false")

                val afterFepRoot = instance("fr-configuration-instance").get.rootElement
                assert((afterFepRoot / "system-secrets" / "field-encryption-password" /@ "envelope").stringValue.startsWith("v1:local:"))
                assert((afterFepRoot / "system-secrets" / "field-encryption-password-read-fallback" /@ "envelope").stringValue.startsWith("v1:local:"))

                val outputValues =
                  ControlsIterator(doc.controls.getCurrentControlTree.rootOpt.get, includeSelf = false)
                    .collect { case c: XFormsValueControl if c.isRelevant => c.getValue(EventCollector.Throw) }
                    .toList
                assert(outputValues.exists(_.startsWith("Active Root Key: local:")))
                assert(outputValues.count(_.startsWith("Encrypted in Database (root key local:")) >= 2)

                // 3. Set Access Token Password in Authentication & Security (omits "I have saved this password" requirement)
                activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("set-access-token-password-button").get.effectiveId)
                val atpPwdInput = resolveObject[XFormsValueControl]("system-password-secret-control").get
                setControlValueWithEventSearchNested(atpPwdInput.effectiveId, newAccessTokenPass)
                assert(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("confirm-saved-encryption-password-control").forall(! _.isRelevant))
                activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "false")

                // 4. Add User-Defined Secret (`service` access is pre-selected by default; `Disabled` (`none`) is last) and allowed URL prefix
                activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("add-user-secret-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "user-secret-dialog" / "access").stringValue == "service")
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("user-secret-name-control").get.effectiveId, "crm-api-token")
                val accessCtrl   = resolveObject[XFormsSingleNodeControl]("user-secret-access-control").get
                val accessSelect = ControlsIterator(accessCtrl, includeSelf = true).collectFirst { case c: XFormsSelect1Control => c }.get
                val accessItems  = accessSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).toList
                assert(accessItems.map(_._2) == List(Left("service"), Left("xpath"), Left("none")))
                assert(accessItems.last._1.label.label == "Disabled")
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("user-secret-allowed-urls-control").get.effectiveId, "https://api.crm.acme.com/v1/")
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("user-secret-value-secret-control").get.effectiveId, crmApiTokenPlain)
                activateControlWithEvent(resolveObject[org.orbeon.oxf.xforms.control.XFormsControl]("confirm-user-secret-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "user-secret-dialog" / "open").stringValue == "false")

                // 5. Save configuration to SQLite
                SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")

                // 6. Zero-plaintext audit across all live XForms instances
                for (instId <- List("fr-form-instance", "fr-configuration-instance", "fr-configuration-ui-instance")) {
                  val xmlDump = instanceToString(instance(instId).get)
                  for (plain <- allPlaintexts)
                    assert(! xmlDump.contains(plain), s"Plaintext leaked into XForms instance `$instId`")
                }
              }

              // 7. Zero-plaintext audit across ALL persisted `orbeon_form_data` rows (including history)
              useAndClose(connection.prepareStatement("SELECT xml FROM orbeon_form_data WHERE app = 'orbeon' AND form = 'configuration'")) { ps =>
                useAndClose(ps.executeQuery()) { rs =>
                  var rowCount = 0
                  while (rs.next()) {
                    rowCount += 1
                    val rawDbXml = rs.getString(1)
                    for (plain <- allPlaintexts)
                      assert(! rawDbXml.contains(plain), "Plaintext secret leaked into orbeon_form_data XML")
                    val savedDoc = IOSupport.readOrbeonDom(rawDbXml)
                    val props    = savedDoc.getRootElement.elements("property")
                    assert(props.size == 4)
                    assert(props.forall(_.attributeValue("encrypted") == "true"))
                    assert(props.forall(_.attributeValue("value").startsWith("v1:local:")))
                  }
                  assert(rowCount >= 1)
                }
              }

              // 8. PersistencePropertyProvider unwraps all 4 secrets cleanly in JVM memory and keeps them marked sensitive
              ProcessorService.withProcessorService(processorService) {
                PersistencePropertyProvider.invalidateCache()
                ec.getRequest.getAttributesMap.remove(PropertyLoader.RequestPropertiesAttributeName)

                val combinedProps = PropertyLoader.getPropertyStore(Option(ec.getRequest)).globalPropertySet
                assert(combinedProps.getStringOrURIAsStringOpt("oxf.fr.field-encryption.password").contains(step2NewFieldPass))
                assert(combinedProps.getStringOrURIAsStringOpt("oxf.fr.field-encryption.password.read-fallback").contains(step1BootFieldPass))
                assert(combinedProps.getStringOrURIAsStringOpt("oxf.fr.access-token.password").contains(newAccessTokenPass))
                val crmProp = combinedProps.getPropertyOpt("oxf.fr.secret.crm-api-token.*.*").get
                assert(crmProp.stringValue == crmApiTokenPlain)
                assert(PropertySet.isSensitiveProperty(crmProp))
                assert(crmProp.extensionAttributes.get(FormRunnerSecretAccess.SecretAccessQName).contains("service"))
                assert(crmProp.extensionAttributes.get(FormRunnerSecretAccess.SecretAllowedUrlsQName).contains("https://api.crm.acme.com/v1/"))
              }
            }
          }
          PersistencePropertyProvider.invalidateCache()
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
            assert(root.element("system-secrets").element("fb-mcp-token-password").attributeValue("kek-status") == "active")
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
            assert(root.element("scoped-secrets").element("recaptcha-v2-private-key").attributeValue("kek-status") == "active")
            assert(root.element("scoped-secrets").element("recaptcha-v2-private-key").attributeValue("bound-property-name") == "oxf.xforms.xbl.fr.recaptcha.v2.private-key.*.*")
            assert(acmeClaim.element("scoped-secrets").element("email-sendgrid-api-key").attributeValue("kek-status") == "active")

            FormRunnerConfiguration.configurationDomToPropertiesDom(configFallback)
          }

        ConfigurationSecretCrypto.withTestBootPropertySet(bootPs(kek2)) {
          val byName = rewrappedDoc.getRootElement.elements("property").map(p => p.attributeValue("name") -> p).toMap
          assert(ConfigurationSecretCrypto.decrypt("oxf.fb.mcp.token.password", byName("oxf.fb.mcp.token.password").attributeValue("value")).get._1 == "Builder-MCP-Strong-Token-2026!")
          assert(ConfigurationSecretCrypto.decrypt("oxf.fr.ai.proxy.api-key", byName("oxf.fr.ai.proxy.api-key").attributeValue("value")).get._1 == "AIza-FR-Key")
          assert(ConfigurationSecretCrypto.decrypt("oxf.xforms.xbl.fr.recaptcha.v2.private-key.*.*", byName("oxf.xforms.xbl.fr.recaptcha.v2.private-key.*.*").attributeValue("value")).get._1 == "legacy-v2-secret")
          assert(ConfigurationSecretCrypto.decrypt("oxf.fr.email.sendgrid.api-key.acme.claim", byName("oxf.fr.email.sendgrid.api-key.acme.claim").attributeValue("value")).get._1 == "SG.acme-order-secret")
        }
      }
    }

    it("must set strong MCP token passwords and short vendor secrets (AI, Email, Captcha) across global and override scopes in orbeon/configuration UI (#2745)") {
      val kek1               = "Phase-A1-UI-Root-Key-Secret-2026!"
      val strongMcpPass      = "Mcp-FormBuilder-Signing-2026!"
      val shortVendorAiKey   = "AIzaShort1"
      val shortVendorSmtpPwd = "smtpPwd9!"
      val shortSendgridKey   = "SG.acmeOrderKey1"
      val shortRecaptchaKey  = "6LcSecret1"
      val allPlaintexts      = List(strongMcpPass, shortVendorAiKey, shortVendorSmtpPwd, shortSendgridKey, shortRecaptchaKey)

      val bootProps =
        PropertySet.forTests(
          List(
            PropertyParams(Map.empty, ConfigurationSecretCrypto.RootKeyProperty, XMLConstants.XS_STRING_QNAME, kek1),
            PropertyParams(Map.empty, "oxf.crypto.kdf.iterations", XMLConstants.XS_INTEGER_QNAME, "1000")
          )
        )

      ConfigurationSecretCrypto.withTestEnvironment(Map.empty) {
        ConfigurationSecretCrypto.withTestBootPropertySet(bootProps) {
          withTempSQLite { connection =>
            val (processorService, docOpt, _) =
              runFormRunner(
                app  = "orbeon",
                form = "configuration",
                mode = "new"
              )

            val doc = docOpt.get

            withTestExternalContext { implicit ec =>
              withFormRunnerDocument(processorService, doc) {
                def controlsById(staticId: String): List[XFormsControl] =
                  ControlsIterator(doc.controls.getCurrentControlTree.rootOpt.get, includeSelf = false)
                    .filter(c => c.getId == staticId && c.isRelevant)
                    .toList

                mountCategoryTabs(doc, "detail-tab", "captcha-tab", "email-tab", "ai-tab", "mcp-tab")

                // 1. MCP Token Password enforces >= 15 bytes + entropy and shows Generate button
                activateControlWithEvent(resolveObject[XFormsControl]("set-fb-mcp-token-password-button").get.effectiveId)
                assert(resolveObject[XFormsControl]("generate-system-password-button").exists(_.isRelevant))
                val mcpInput = resolveObject[XFormsValueControl]("system-password-secret-control").get
                setControlValueWithEventSearchNested(mcpInput.effectiveId, "short-mcp")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "true")

                setControlValueWithEventSearchNested(mcpInput.effectiveId, strongMcpPass)
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "false")

                // 2. Vendor AI API Key (`fr-ai-secrets-repeat` iteration 1 = `fr-ai-proxy-api-key`) hides Generate and accepts short vendor values
                val frAiButtons = controlsById("set-fr-ai-secret-button")
                assert(frAiButtons.size == 2)
                activateControlWithEvent(frAiButtons.head.effectiveId)
                assert(resolveObject[XFormsControl]("generate-system-password-button").forall(! _.isRelevant))
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, shortVendorAiKey)
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "false")

                // 3. Global SMTP Password (`email-transport-secrets-repeat` shows only `email-smtp-credentials` when `transport = smtp`)
                assert(resolveObject[XFormsValueControl]("email-smtp-host-value-control").exists(_.isRelevant))
                val emailSecretButtons = controlsById("set-email-transport-secret-button")
                assert(emailSecretButtons.size == 1)
                activateControlWithEvent(emailSecretButtons.head.effectiveId)
                assert(resolveObject[XFormsControl]("generate-system-password-button").forall(! _.isRelevant))
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, shortVendorSmtpPwd)
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "false")

                // 4. Add `acme / order` override scope, switch Email Transport to `sendgrid` (revealing `SendGrid API Key` and hiding SMTP fields),
                //    and configure scoped SendGrid API Key + reCAPTCHA v2 Private Key
                activateControlWithEvent(resolveObject[XFormsControl]("add-override-button").get.effectiveId)
                val levelSel  = resolveSelect1("scope-dialog-level-control")
                val appFormIt = levelSel.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("app-form")).get._1
                setControlValueWithEventSearchNested(levelSel.effectiveId, appFormIt.externalValue(levelSel.mustEncodeValues))
                doc.withOutermostActionHandler {
                  val uiRoot = instance("fr-configuration-ui-instance").get.rootElement
                  XFormsAPI.setvalue(uiRoot / "scope-dialog" / "app",  "acme")
                  XFormsAPI.setvalue(uiRoot / "scope-dialog" / "form", "order")
                }
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-scope-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "selected-scope").stringValue != "__global__")

                val transportSel = resolveSelect1("email-transport-value-control")
                val sendgridItem = transportSel.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("sendgrid")).get._1
                setControlValueWithEventSearchNested(transportSel.effectiveId, sendgridItem.externalValue(transportSel.mustEncodeValues))
                assert(resolveObject[XFormsValueControl]("email-smtp-host-value-control").forall(! _.isRelevant))
                val sendgridSecretButtons = controlsById("set-email-transport-secret-button")
                assert(sendgridSecretButtons.size == 1)
                activateControlWithEvent(sendgridSecretButtons.head.effectiveId)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, shortSendgridKey)
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "false")

                val recaptchaSecretButtons       = controlsById("set-recaptcha-secret-button")
                val friendlyCaptchaSecretButtons = controlsById("set-friendly-captcha-secret-button")
                assert(recaptchaSecretButtons.size == 2)
                assert(friendlyCaptchaSecretButtons.size == 1)
                activateControlWithEvent(recaptchaSecretButtons.head.effectiveId)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, shortRecaptchaKey)
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "false")

                // 5. Save and audit zero plaintext leakage
                SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")

                for (instId <- List("fr-form-instance", "fr-configuration-instance", "fr-configuration-ui-instance")) {
                  val xmlDump = instanceToString(instance(instId).get)
                  for (plain <- allPlaintexts)
                    assert(! xmlDump.contains(plain), s"Plaintext leaked into XForms instance `$instId`")
                }
              }

              var savedRawXml = ""
              useAndClose(connection.prepareStatement("SELECT xml FROM orbeon_form_data WHERE app = 'orbeon' AND form = 'configuration'")) { ps =>
                useAndClose(ps.executeQuery()) { rs =>
                  assert(rs.next())
                  savedRawXml = rs.getString(1)
                  for (plain <- allPlaintexts)
                    assert(! savedRawXml.contains(plain), "Plaintext secret leaked into orbeon_form_data XML")
                }
              }

              ProcessorService.withProcessorService(processorService) {
                PersistencePropertyProvider.invalidateCache()
                ec.getRequest.getAttributesMap.remove(PropertyLoader.RequestPropertiesAttributeName)

                val combinedProps = PropertyLoader.getPropertyStore(Option(ec.getRequest)).globalPropertySet
                assert(combinedProps.getStringOrURIAsStringOpt("oxf.fb.mcp.token.password").contains(strongMcpPass))
                assert(combinedProps.getStringOrURIAsStringOpt("oxf.fr.ai.proxy.api-key").contains(shortVendorAiKey))
                assert(combinedProps.getStringOrURIAsStringOpt("oxf.fr.email.smtp.credentials.*.*").contains(shortVendorSmtpPwd))
                assert(combinedProps.getStringOrURIAsStringOpt("oxf.fr.email.transport.acme.order").contains("sendgrid"))
                assert(combinedProps.getStringOrURIAsStringOpt("oxf.fr.email.sendgrid.api-key.acme.order").contains(shortSendgridKey))
                assert(combinedProps.getStringOrURIAsStringOpt("oxf.xforms.xbl.fr.recaptcha.v2.private-key.acme.order").contains(shortRecaptchaKey), s"savedRawXml=$savedRawXml")
              }
            }
          }
          PersistencePropertyProvider.invalidateCache()
        }
      }
    }

    it("must have no Summary page, and keep the Summary page of other forms") {
      for ((url, status) <- List("/fr/orbeon/configuration/summary" -> 404, "/fr/tests/wizard/summary" -> 200)) {
        val (_, response, _, _) = TestHttpClient.connect(url = url, method = GET, headers = Map.empty, content = None)
        assert(response.statusCode == status, url)
      }
    }
  }

  describe("Theme editor of the Configuration page") {

    def themeEditorDisabled: Map[String, AnyRef] =
      propertiesOverride(PropertyParams(Map.empty, FormRunnerConfiguration.ThemeEditorEnableProperty, XMLConstants.XS_BOOLEAN_QNAME, "false"))

    it("must show the theme editor unless `oxf.fr.configuration.theme-editor.enable` is false") {
      for (enabled <- List(false, true))
        withTempSQLite { _ =>
          val (processorService, docOpt, _) =
            runFormRunner(
              app        = "orbeon",
              form       = "configuration",
              mode       = "new",
              attributes = if (enabled) Map.empty else themeEditorDisabled
            )

          withTestExternalContext { implicit ec =>
            withFormRunnerDocument(processorService, docOpt.get) {
              mountCategoryTabs(docOpt.get, "appearance-tab")
              assert(resolveObject[XFormsControl]("open-theme-editor-button").exists(_.isRelevant) == enabled)
              assert(resolveObject[XFormsComponentControl]("fr-config-theme-editor").exists(_.isRelevant) == enabled)

              // After a save, the page compares what its theme gives it with `theme-page-style`, which stays blank
              // without the theme editor
              val pageStyle = (instance("fr-configuration-ui-instance").get.rootElement / "theme-page-style").stringValue
              assert(pageStyle == (if (enabled) FormRunnerConfiguration.configurationPageThemeStyle() else ""))
              assert(FormRunnerConfiguration.configurationPageThemeStyle().nonEmpty)
            }
          }
        }
    }

    it("must list the themes of the theme editor in the two lists of themes, and the selected theme when it is defined elsewhere") {
      withTempSQLite { _ =>
        val (processorService, docOpt, _) =
          runFormRunner(
            app  = "orbeon",
            form = "configuration",
            mode = "new"
          )

        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService, docOpt.get) {
            mountCategoryTabs(docOpt.get, "appearance-tab")

            def themes(staticId: String): List[String] =
              resolveSelect1(staticId)
                .getItemset(EventCollector.Throw)
                .allItemsWithValueIterator(reverse = false)
                .collect { case (_, Left(value)) => value }
                .toList

            val builtIn = themes("style-theme-value-control")
            assert(builtIn.contains("2026"))
            assert(themes("global-style-theme-value-control") == builtIn)

            docOpt.get.withOutermostActionHandler {
              val configuration = instance("fr-configuration-instance").get.rootElement
              XFormsAPI.insert(
                into   = configuration / "themes",
                origin = List(
                  NodeConversions.elemToNodeInfo(<theme name="acme" base="2026"/>),
                  NodeConversions.elemToNodeInfo(<theme name="Not Valid" base="2026"/>)
                )
              )
              XFormsAPI.setvalue(configuration / "curated" / "appearance" / "style-theme" /@ "selection", "corporate")
            }

            assert(themes("style-theme-value-control")        == builtIn ::: List("acme", "corporate"))
            assert(themes("global-style-theme-value-control") == builtIn ::: List("acme"))
          }
        }
      }
    }

    it("must create a theme from the theme shown, under a name which can be kept or changed, refuse to delete it while it is used, delete another one once confirmed, rename it in the scopes, show a missing base, and open on the theme of the scope") {
      withTempSQLite { _ =>
        val (processorService, docOpt, _) =
          runFormRunner(
            app        = "orbeon",
            form       = "configuration",
            mode       = "new"
          )

        val doc = docOpt.get

        withTestExternalContext { implicit ec =>
          withFormRunnerDocument(processorService, doc) {
            mountCategoryTabs(doc, "appearance-tab")

            val editor = resolveObject[XFormsComponentControl]("fr-config-theme-editor").get

            def control(staticId: String): Option[XFormsControl] =
              ControlsIterator(editor, includeSelf = false).collectFirst { case c if c.getId == staticId && c.isRelevant => c }

            def relevant(staticId: String): Boolean =
              control(staticId).isDefined

            def activate(staticId: String): Unit =
              activateControlWithEvent(control(staticId).getOrElse(fail(s"`$staticId` is not relevant")).effectiveId)

            def output(staticId: String): Option[String] =
              control(staticId).collect { case c: XFormsValueControl => c.getValue(EventCollector.Throw) }

            def answer(name: String): Unit = {
              setControlValueWithEventSearchNested(control("fr-theme-editor-ask-name").get.effectiveId, name)
              activate("fr-theme-editor-ask-ok")
            }

            // The relevant buttons of a confirmation dialog, while it is open. The last one confirms.
            def dialogButtons(staticId: String): List[XFormsControl] =
              ControlsIterator(control(staticId).get.asInstanceOf[XFormsComponentControl], includeSelf = false)
                .collect { case c: XFormsTriggerControl if c.isRelevant => c }.toList

            def confirmButtons: List[XFormsControl] = dialogButtons("fr-theme-editor-confirm-dialog")
            def discardButtons: List[XFormsControl] = dialogButtons("fr-theme-editor-discard-dialog")

            def confirm(): Unit =
              activateControlWithEvent(confirmButtons.last.effectiveId)

            def configRoot = instance("fr-configuration-instance").get.rootElement
            def uiRoot     = instance("fr-configuration-ui-instance").get.rootElement
            def edited     = (uiRoot / "theme-edited").stringValue
            def themes     = (configRoot / "themes" / "theme").map(t => t.attValue("name") -> t.attValue("base")).toList

            def appearance(scope: NodeInfo, setting: String): (String, String) = {
              val node = (scope / "curated" / "appearance" / setting).head
              node.attValue("override") -> node.attValue("value")
            }

            def edit(theme: String): Unit =
              doc.withOutermostActionHandler {
                XFormsAPI.setvalue(uiRoot / "theme-edited", theme)
              }

            // Label of the Appearance & Theme category, with the number of its settings and themes in a badge
            def appearanceLabel: String =
              ControlsIterator(resolveObject[XFormsControl]("fr-configuration-categories-tabs").get, includeSelf = false)
                .collect { case c: XFormsValueControl => c.getValue(EventCollector.Throw) }
                .find(_.contains("Appearance"))
                .get

            // The button of the page which opens the editor
            def openEditor(): Unit =
              activateControlWithEvent(resolveObject[XFormsControl]("open-theme-editor-button").get.effectiveId)

            def setScopeTheme(scope: NodeInfo, setting: String, theme: String): Unit =
              doc.withOutermostActionHandler {
                val node = (scope / "curated" / "appearance" / setting).head
                XFormsAPI.setvalue(node /@ "selection", theme)
                XFormsAPI.setvalue(node /@ "override",  "true")
                XFormsAPI.setvalue(node /@ "value",     theme)
              }

            // The global scope uses the default theme, which is built-in: only New and Duplicate are available
            assert(edited == "2026")
            assert(relevant("fr-theme-editor-new") && relevant("fr-theme-editor-action-duplicate"))
            assert(! relevant("fr-theme-editor-action-rename") && ! relevant("fr-theme-editor-action-delete"))

            // A new theme starts from the edited theme. It is created only once its name is given: the proposed name
            // isn't used yet.
            activate("fr-theme-editor-new")
            assert(themes.isEmpty)
            assert(edited == "2026")
            assert(output("fr-theme-editor-ask-name").contains("theme-1"))
            assert(! appearanceLabel.contains("fr-config-tab-badge"))
            answer("acme")
            assert(themes == List("acme" -> "2026"))
            // A theme counts in the badge of its category, like in the badge of the global scope
            assert(appearanceLabel.contains("fr-config-tab-badge\">1<"))
            assert(edited == "acme")
            assert(! relevant("fr-theme-editor-ask-name"))
            assert(relevant("fr-theme-editor-action-rename") && relevant("fr-theme-editor-action-delete"))

            edit("2025")
            activate("fr-theme-editor-new")
            answer("acme-old")
            assert(themes == List("acme" -> "2026", "acme-old" -> "2025"))
            activate("fr-theme-editor-action-delete")
            confirm()
            assert(themes == List("acme" -> "2026"))
            edit("acme")

            // Nothing is created when the dialog of the name is cancelled
            activate("fr-theme-editor-new")
            activate("fr-theme-editor-ask-cancel")
            assert(! relevant("fr-theme-editor-ask-name"))
            assert(themes == List("acme" -> "2026"))
            assert(edited == "acme")

            // The name proposed can be kept
            activate("fr-theme-editor-new")
            activate("fr-theme-editor-ask-ok")
            assert(! relevant("fr-theme-editor-ask-name"))
            assert(themes == List("acme" -> "2026", "theme-1" -> "acme"))
            assert(edited == "theme-1")
            activate("fr-theme-editor-action-delete")
            confirm()
            assert(themes == List("acme" -> "2026"))
            assert(edited == "acme")

            def variable(name: String): String =
              ControlsIterator(editor, includeSelf = false).collectFirst {
                case v: XFormsVariableControl if v.getVariableName == name && v.isRelevant => v.valueOpt.map(_.getStringValue).getOrElse("")
              }.get

            // The CSS of the preview, computed by the XPath of the component, in the layers of the 2026 theme
            doc.withOutermostActionHandler {
              XFormsAPI.insert(
                into   = configRoot / "themes" / "theme",
                origin = List(
                  NodeConversions.elemToNodeInfo(<variable name="accent-color" variant="">#123456</variable>),
                  NodeConversions.elemToNodeInfo(<variable name="accent-color" variant="dark">#abcdef</variable>)
                )
              )
            }
            val previewCss = variable("preview-css")
            assert(previewCss.contains("@layer orbeon-properties { .orbeon { --orbeon-accent-color: #123456; } }"))
            assert(previewCss.contains("--orbeon-accent-color: #abcdef;"))

            // The CSS file of the 2026 theme, at the address which the server gives it, with the context path
            assert(variable("theme-css-href") == "/orbeon/apps/fr/themes/2026/theme.css")

            // The Configuration page, not the editor, chooses the theme of a scope.
            // A theme used by a scope can't be deleted.
            setScopeTheme(configRoot, "style-theme",        "acme")
            setScopeTheme(configRoot, "global-style-theme", "acme")

            activate("fr-theme-editor-action-delete")
            assert(confirmButtons.isEmpty)
            assert(output("fr-theme-editor-message").exists(m => m.contains("Used by:") && m.contains("Global Theme")))
            assert(themes.map(_._1) == List("acme"))

            // A copy of a theme without values of its own starts from the same theme, and is deleted once confirmed
            activate("fr-theme-editor-action-duplicate")
            answer("acme-copy")
            assert(themes == List("acme" -> "2026", "acme-copy" -> "2026"))
            activate("fr-theme-editor-action-delete")
            assert(confirmButtons.size == 2)
            assert(themes.size == 2)
            confirm()
            assert(confirmButtons.isEmpty)
            assert(themes == List("acme" -> "2026"))
            assert(edited == "2026")

            // The scopes which use a renamed theme use its new name
            edit("acme")
            activate("fr-theme-editor-action-rename")
            answer("acme-sales")
            assert(themes == List("acme-sales" -> "2026"))
            assert(appearance(configRoot, "style-theme")        == ("true" -> "acme-sales"))
            assert(appearance(configRoot, "global-style-theme") == ("true" -> "acme-sales"))

            // A base which doesn't exist
            assert(! relevant("fr-theme-editor-base-missing"))
            doc.withOutermostActionHandler {
              XFormsAPI.setvalue(configRoot / "themes" / "theme" /@ "base", "nope")
            }
            assert(output("fr-theme-editor-base-missing").exists(_.contains("nope")))
            doc.withOutermostActionHandler {
              XFormsAPI.setvalue(configRoot / "themes" / "theme" /@ "base", "2026")
            }
            assert(! relevant("fr-theme-editor-base-missing"))

            // In an app/form scope, the editor follows the theme in effect for that scope
            activateControlWithEvent(resolveObject[XFormsControl]("add-override-button").get.effectiveId)
            val levelSelect = resolveSelect1("scope-dialog-level-control")
            val appFormItem = levelSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("app-form")).get._1
            setControlValueWithEventSearchNested(levelSelect.effectiveId, appFormItem.externalValue(levelSelect.mustEncodeValues))
            for ((id, value) <- List("scope-dialog-app" -> "acme", "scope-dialog-form" -> "order"))
              setOpenSelectOrInputValue(s"$id-select", s"$id-input", value)
            activateControlWithEvent(resolveObject[XFormsControl]("confirm-scope-dialog-button").get.effectiveId)

            val acmeOrder = (configRoot / "app-form-overrides" / "override").find(o => o.attValue("app") == "acme" && o.attValue("form") == "order").get
            assert(edited == "acme-sales")
            setScopeTheme(acmeOrder, "style-theme", "2026")
            assert(edited == "2026")

            // The editor opens on the theme edited last. If that theme is gone, it opens on the theme in effect for the
            // scope, its own or the one it inherits.
            edit("acme-sales")
            openEditor()
            assert(edited == "acme-sales")
            edit("gone")
            openEditor()
            assert(edited == "2026")
            doc.withOutermostActionHandler {
              val node = (acmeOrder / "curated" / "appearance" / "style-theme").head
              XFormsAPI.setvalue(node /@ "selection", "__default__")
              XFormsAPI.setvalue(node /@ "override",  "false")
            }
            edit("gone")
            openEditor()
            assert(edited == "acme-sales")
            assert((acmeOrder / "curated" / "appearance" / "global-style-theme").isEmpty)
            assert(appearance(configRoot, "style-theme")        == ("true" -> "acme-sales"))
            assert(appearance(configRoot, "global-style-theme") == ("true" -> "acme-sales"))

            // Cancel asks nothing when no theme has changed since the editor opened
            activate("fr-theme-editor-cancel")
            assert(discardButtons.isEmpty)

            // Apply leaves the themes as edited
            openEditor()
            activate("fr-theme-editor-new")
            answer("kept")
            activate("fr-theme-editor-apply")
            assert(themes == List("acme-sales" -> "2026", "kept" -> "acme-sales"))
            assert(edited == "kept")

            // Cancel, once confirmed, puts back the themes, the theme edited, and the names which the scopes use
            openEditor()
            edit("acme-sales")
            activate("fr-theme-editor-action-rename")
            answer("acme-europe")
            activate("fr-theme-editor-action-rename")
            answer("acme-world")
            activate("fr-theme-editor-new")
            answer("dropped")
            assert(themes == List("acme-world" -> "2026", "kept" -> "acme-world", "dropped" -> "acme-world"))
            assert(appearance(configRoot, "global-style-theme") == ("true" -> "acme-world"))
            activate("fr-theme-editor-cancel")
            assert(discardButtons.size == 2)
            activateControlWithEvent(discardButtons.head.effectiveId)
            assert(themes.size == 3)
            activate("fr-theme-editor-cancel")
            activateControlWithEvent(discardButtons.last.effectiveId)
            assert(discardButtons.isEmpty)
            assert(themes == List("acme-sales" -> "2026", "kept" -> "acme-sales"))
            assert(edited == "kept")
            // The editor shows this theme again, and not the one which Cancel removed
            assert(output("fr-theme-editor-picker").contains("kept"))
            openEditor()
            assert(output("fr-theme-editor-picker").contains("kept"))
            activate("fr-theme-editor-cancel")
            assert(appearance(configRoot, "style-theme")        == ("true" -> "acme-sales"))
            assert(appearance(configRoot, "global-style-theme") == ("true" -> "acme-sales"))
          }
        }
      }
    }

    it("must give the theme editor each scope which selects a theme, with the theme and the name of the scope, in the order of the scopes") {
      withTempSQLite { _ =>
        val (processorService, docOpt, _) =
          runFormRunner(
            app        = "orbeon",
            form       = "configuration",
            mode       = "new"
          )

        val doc = docOpt.get

        withTestExternalContext { implicit ec =>
          withFormRunnerDocument(processorService, doc) {
            mountCategoryTabs(doc, "appearance-tab")

            val editor = resolveObject[XFormsComponentControl]("fr-config-theme-editor").get

            def control(staticId: String): Option[XFormsControl] =
              ControlsIterator(editor, includeSelf = false).collectFirst { case c if c.getId == staticId && c.isRelevant => c }

            def output(staticId: String): Option[String] =
              control(staticId).collect { case c: XFormsValueControl => c.getValue(EventCollector.Throw) }

            def configRoot = instance("fr-configuration-instance").get.rootElement

            // The `usage` elements which the editor gets: theme and name of the scope
            def usage: List[(String, String)] =
              ControlsIterator(editor, includeSelf = false).collectFirst {
                case v: XFormsVariableControl if v.getVariableName == "usage" && v.isRelevant =>
                  Implicits.asScalaIterator(SaxonUtils.valueAsIterator(v.valueOpt.get))
                    .collect { case u: NodeInfo => u.attValue("theme") -> u.stringValue }
                    .toList
              }.get

            // Chooses the theme of a setting of a scope, like the page does
            def setTheme(scope: NodeInfo, setting: String, theme: String): Unit = {
              val node = (scope / "curated" / "appearance" / setting).head
              XFormsAPI.setvalue(node /@ "selection", theme)
              XFormsAPI.setvalue(node /@ "override",  "true")
              XFormsAPI.setvalue(node /@ "value",     theme)
            }

            // Nothing is chosen
            assert(usage.isEmpty)

            // App, form, and profile scopes, from the template which the page uses for a new scope. The `hr` scope
            // doesn't choose its theme.
            val scopes = List(
              ("*",     "*",     "eu",          Some("acme")),
              ("hr",    "*",     "",            None),
              ("sales", "*",     "",            Some("2026")),
              ("sales", "order", "",            Some("acme")),
              ("sales", "order", "eu internal", Some("acme"))
            )
            doc.withOutermostActionHandler {
              XFormsAPI.insert(into = configRoot / "themes", origin = List(NodeConversions.elemToNodeInfo(<theme name="acme" base="2026"/>)))
              setTheme(configRoot, "style-theme",        "acme")
              setTheme(configRoot, "global-style-theme", "2025")
              XFormsAPI.insert(
                into   = configRoot / "app-form-overrides",
                origin = List.fill(scopes.size)((configRoot / "templates" / "override").head)
              )
              for ((((app, form, profiles, themeOpt), scope), index) <- scopes.zip(configRoot / "app-form-overrides" / "override").zipWithIndex) {
                XFormsAPI.setvalue(scope /@ "id",       s"scope-${index + 1}")
                XFormsAPI.setvalue(scope /@ "app",      app)
                XFormsAPI.setvalue(scope /@ "form",     form)
                XFormsAPI.setvalue(scope /@ "profiles", profiles)
                themeOpt.foreach(setTheme(scope, "style-theme", _))
              }
            }

            assert(usage == List(
              "acme" -> "Global Settings",
              "2025" -> "Global Theme",
              "acme" -> "Global Settings [eu]",
              "2026" -> "sales (All forms)",
              "acme" -> "sales / order",
              "acme" -> "sales / order [eu internal]"
            ))

            // The editor names the scopes which use the theme it edits, in the same order
            doc.withOutermostActionHandler {
              XFormsAPI.setvalue(instance("fr-configuration-ui-instance").get.rootElement / "theme-edited", "acme")
            }
            activateControlWithEvent(control("fr-theme-editor-action-delete").get.effectiveId)
            assert(output("fr-theme-editor-message").contains(
              "This theme can't be deleted while it is used. Used by: Global Settings, Global Settings [eu], sales / order, sales / order [eu internal]."
            ))
          }
        }
      }
    }

    it("must keep the base and the values which properties give to a built-in theme in the custom properties, show the built-in theme without them, and save them unchanged") {
      withTempSQLite { connection =>

        val builtinProperties = Set(
          "oxf.fr.style.themes.2026.base"               -> "2025",
          "oxf.fr.style.themes.2026.default.link-color" -> "#0b6e4f"
        )

        // The properties of the themes in the last saved version of the page
        def savedThemeProperties: Set[(String, String)] = {
          val sql =
            """SELECT xml
              |FROM orbeon_form_data
              |WHERE app = 'orbeon' AND form = 'configuration' AND document_id = '_' AND draft = 'N' AND deleted = 'N'
              |ORDER BY id DESC""".stripMargin
          val xml =
            useAndClose(connection.prepareStatement(sql)) { ps =>
              useAndClose(ps.executeQuery()) { rs =>
                if (rs.next()) rs.getString(1) else "<properties/>"
              }
            }
          IOSupport.readOrbeonDom(xml).getRootElement.elements("property")
            .map(p => p.attributeValue("name") -> Option(p.attributeValue("value")).getOrElse(p.getText))
            .filter(_._1.startsWith(StyleVariables.ThemesPropertyPrefix))
            .toSet
        }

        // The properties as typed in Custom Properties
        locally {
          val (processorService, docOpt, _) =
            runFormRunner(
              app        = "orbeon",
              form       = "configuration",
              mode       = "new"
            )

          withTestExternalContext { _ =>
            withFormRunnerDocument(processorService, docOpt.get) {
              docOpt.get.withOutermostActionHandler {
                val customProperties = instance("fr-configuration-instance").get.rootElement / "custom-properties"
                XFormsAPI.delete(customProperties / "property")
                XFormsAPI.insert(
                  into   = customProperties,
                  origin = builtinProperties.toList.map { case (name, value) =>
                    NodeConversions.elemToNodeInfo(<property name={name} type="xs:string" profiles="" processor-name="">{value}</property>)
                  }
                )
              }
              SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
            }
          }
        }
        assert(savedThemeProperties == builtinProperties)

        val (processorService, docOpt, _) =
          runFormRunner(
            app        = "orbeon",
            form       = "configuration",
            mode       = "edit",
            documentId = Some("_")
          )

        val doc = docOpt.get

        withTestExternalContext { implicit ec =>
          withFormRunnerDocument(processorService, doc) {
            mountCategoryTabs(doc, "appearance-tab")

            val editor = resolveObject[XFormsComponentControl]("fr-config-theme-editor").get

            def control(staticId: String): Option[XFormsControl] =
              ControlsIterator(editor, includeSelf = false).collectFirst { case c if c.getId == staticId && c.isRelevant => c }

            def activate(staticId: String): Unit =
              activateControlWithEvent(control(staticId).getOrElse(fail(s"`$staticId` is not relevant")).effectiveId)

            // The texts which the editor shows
            def texts: List[String] =
              ControlsIterator(editor, includeSelf = false).collect { case c: XFormsValueControl if c.isRelevant => c.getValue(EventCollector.Throw) }.toList

            def configRoot = instance("fr-configuration-instance").get.rootElement
            def themes     = (configRoot / "themes" / "theme").map(t => (t.attValue("name"), t.attValue("base"), (t / "variable").map(_.stringValue).toList)).toList
            def theme(name: String) = (configRoot / "themes" / "theme").find(_.attValue("name") == name).get

            def previewCss: String =
              ControlsIterator(editor, includeSelf = false).collectFirst {
                case v: XFormsVariableControl if v.getVariableName == "preview-css" && v.isRelevant => v.valueOpt.map(_.toString).getOrElse("")
              }.get

            // These properties of a built-in theme stay custom properties. The preview ignores them, like pages do.
            assert(themes.isEmpty)
            assert((configRoot / "custom-properties" / "property").map(p => p.attValue("name") -> p.stringValue).toSet == builtinProperties)
            assert(! previewCss.contains("#0b6e4f"))

            // The editor shows the built-in theme, which has no property of its own
            assert((instance("fr-configuration-ui-instance").get.rootElement / "theme-edited").stringValue == "2026")
            assert(control("fr-theme-editor-action-rename").isEmpty && control("fr-theme-editor-action-delete").isEmpty)
            assert(texts.exists(_.startsWith("Built-in theme:")))

            // A copy starts from the built-in theme, without these values
            activate("fr-theme-editor-action-duplicate")
            setControlValueWithEventSearchNested(control("fr-theme-editor-ask-name").get.effectiveId, "acme")
            activate("fr-theme-editor-ask-ok")
            assert(themes == List(("acme", "2026", Nil)))

            // A theme without a CSS file of its own must start from a theme
            doc.withOutermostActionHandler {
              XFormsAPI.setvalue(theme("acme") /@ "base", "")
            }
            assert(! InstanceData.getValid((theme("acme") /@ "base").head))
            doc.withOutermostActionHandler {
              XFormsAPI.setvalue(theme("acme") /@ "base", "2026")
            }
            assert(InstanceData.getValid((theme("acme") /@ "base").head))

            SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
          }
        }

        // The page is saved with the new theme, and with the properties of the built-in theme as they were
        assert(savedThemeProperties == builtinProperties + ("oxf.fr.style.themes.acme.base" -> "2026"))
      }
    }

    it("must show the variables of the open family or found, the first ones only, the values of the color scheme of the preview, and give values from the script") {
      withTempSQLite { _ =>
        val (processorService, docOpt, _) =
          runFormRunner(
            app        = "orbeon",
            form       = "configuration",
            mode       = "new"
          )

        val doc = docOpt.get

        withTestExternalContext { implicit ec =>
          withFormRunnerDocument(processorService, doc) {
            mountCategoryTabs(doc, "appearance-tab")

            val editor = resolveObject[XFormsComponentControl]("fr-config-theme-editor").get

            def controls(staticId: String): List[XFormsControl] =
              ControlsIterator(editor, includeSelf = false).filter(c => c.getId == staticId && c.isRelevant).toList

            def activate(staticId: String, index: Int = 0): Unit =
              activateControlWithEvent(controls(staticId)(index).effectiveId)

            def setValue(staticId: String, value: String): Unit =
              setControlValueWithEventSearchNested(controls(staticId).head.effectiveId, value)

            def uiRoot     = editor.nestedContainerOpt.get.findInstance("ui").get.rootElement
            def families   = (uiRoot / "families" / "family").toList
            def familySize(name: String) = (families.find(_.attValue("name") == name).get / "variable").size
            def shown      = controls("fr-theme-editor-var-name").map(_.asInstanceOf[XFormsValueControl].getValue(EventCollector.Throw))
            def configRoot = instance("fr-configuration-instance").get.rootElement
            def variables  = (configRoot / "themes" / "theme" / "variable").map(v => (v.attValue("name"), v.attValue("variant"), v.stringValue)).toList

            def setUi(path: NodeInfo => collection.Seq[NodeInfo], value: String): Unit =
              doc.withOutermostActionHandler {
                XFormsAPI.setvalue(path(uiRoot), value)
              }

            // Sends a command like the script does
            def command(op: String, name: String, variant: String, value: String): Unit = {
              doc.withExternalEvents(ec.getResponse, None) {
                ClientEvents.processEvent(
                  doc,
                  XFormsEventFactory.createEvent(
                    eventName  = "fr-theme-editor-command",
                    target     = editor,
                    properties = Map("op" -> Some(op), "name" -> Some(name), "variant" -> Some(variant), "value" -> Some(value))
                  )
                )
              }
              doc.afterUpdateResponse()
            }

            // The families of the 2026 theme, folded
            assert(families.size >= 10 && families.size <= 25)
            assert(controls("fr-theme-editor-family-head").size == families.size)
            assert(shown.isEmpty)

            // The main variables first, by domain, with the number of variables which follow each of them
            val main = (uiRoot / "main" / "domain" / "variable").toList
            assert(main.size == StyleVariables.MainVariables.size)
            assert(main.find(_.attValue("name") == "accent-color").exists(_.attValue("followers").toInt > 0))

            val buttonIndex = families.indexWhere(_.attValue("name") == "button")
            activate("fr-theme-editor-family-head", buttonIndex)
            assert(shown.size == familySize("button"))
            assert(shown.forall(_.startsWith("button")))
            // The variables which follow others in the CSS file say so
            def tags(staticId: String) = controls(staticId).map(_.asInstanceOf[XFormsValueControl].getValue(EventCollector.Throw))
            assert(tags("fr-theme-editor-follows").contains("follows accent-contrast-color"))
            activate("fr-theme-editor-family-head", buttonIndex)
            assert(shown.isEmpty)

            // The search shows the first variables found, of all families
            setValue("fr-theme-editor-search", "color")
            assert(shown.size == 40)
            assert(shown.forall(_.contains("color")))

            // A built-in theme has no value. Commands set and remove the values of a new theme, for each variant. An
            // unknown variant is ignored.
            assert(editor.allowExternalEvent("fr-theme-editor-command"))
            activate("fr-theme-editor-new")
            setValue("fr-theme-editor-ask-name", "acme")
            activate("fr-theme-editor-ask-ok")
            command("set", "accent-color", "", "#123456")
            command("set", "accent-color", "dark", "#abcdef")
            command("set", "button-padding", "", "0.4em|1em")
            command("set", "link-color", "dark", "#00ff00")
            command("set", "accent-color", "", "#654321")
            command("remove", "link-color", "dark", "")
            command("set", "accent-color", "nope", "#000000")
            assert(variables == List(("accent-color", "", "#654321"), ("accent-color", "dark", "#abcdef"), ("button-padding", "", "0.4em|1em")))

            // The value of an XForms variable in a repeat iteration: the iteration where the variable `nameVariable`
            // has the name of the variable of the theme
            def iterationVariable(nameVariable: String)(name: String, variable: String): String = {
              val vars      = ControlsIterator(editor, includeSelf = false).collect { case v: XFormsVariableControl if v.isRelevant => v }.toList
              def string(v: XFormsVariableControl) = v.valueOpt.map(_.getStringValue).getOrElse("")
              val iteration = vars.find(v => v.getVariableName == nameVariable && string(v) == name).get.parent
              vars.find(v => v.getVariableName == variable && v.parent == iteration).map(string).getOrElse("")
            }
            def mainVariable(name: String, variable: String): String = iterationVariable("name")(name, variable)
            def rowVariable (name: String, variable: String): String = iterationVariable("n")(name, variable)
            def mainValue(name: String): String = mainVariable(name, "value")

            // The value of a main variable in effect in each color scheme: in dark mode, the dark value of the theme, else
            // that of the CSS file if it has one, else the light value
            val css = StyleVariables.themeVariablesForPath("/apps/fr/themes/2026/theme.css").get
            assert(mainValue("accent-color") == "#654321")
            assert(mainValue("base-font-size") == css.light("base-font-size"))
            setUi(_ / "scheme", "dark")
            assert(mainValue("accent-color") == "#abcdef")
            command("remove", "accent-color", "dark", "")
            assert(mainValue("accent-color") == css.dark("accent-color"))
            assert(mainValue("base-font-size") == css.light("base-font-size"))
            setUi(_ / "scheme", "")
            command("set", "accent-color", "dark", "#abcdef")

            // The fields of the main variables give their values to the theme: a value as typed, a number with the unit of
            // the value, a font of the list
            def field(staticId: String, name: String) =
              controls(staticId)(StyleVariables.MainVariables.indexWhere(_.name == name)).asInstanceOf[XFormsValueControl]
            def typeIn(staticId: String, name: String, value: String): Unit =
              setControlValueWithEventSearchNested(field(staticId, name).effectiveId, value)
            def fieldValue(staticId: String, name: String): String =
              field(staticId, name).getValue(EventCollector.Throw)

            typeIn("fr-theme-editor-text", "link-color", " #00ff00 ")
            assert(variables.contains(("link-color", "", "#00ff00")))
            assert(fieldValue("fr-theme-editor-text", "link-color") == "#00ff00")
            // A value which the properties can't take isn't kept, and the field shows the value in effect again
            typeIn("fr-theme-editor-text", "link-color", "red; }")
            assert(variables.contains(("link-color", "", "#00ff00")))
            assert(fieldValue("fr-theme-editor-text", "link-color") == "#00ff00")
            assert((uiRoot / "refused").map(_.stringValue).toList == List("red; }"))
            // An empty field gives back the inherited value
            typeIn("fr-theme-editor-text", "link-color", "")
            assert(! variables.exists(_._1 == "link-color"))
            assert(fieldValue("fr-theme-editor-text", "link-color") == css.light("link-color"))
            assert((uiRoot / "refused").isEmpty)

            typeIn("fr-theme-editor-number", "control-border-radius", "3.50")
            assert(variables.contains(("control-border-radius", "", "3.5px")))
            assert(fieldValue("fr-theme-editor-number", "control-border-radius") == "3.5")
            typeIn("fr-theme-editor-number", "control-border-radius", "-2")
            assert(variables.contains(("control-border-radius", "", "3.5px")))
            assert(fieldValue("fr-theme-editor-number", "control-border-radius") == "3.5")
            // A text which is not a number is refused like any other invalid value, and the theme keeps its value
            typeIn("fr-theme-editor-number", "control-border-radius", "8px")
            assert(variables.contains(("control-border-radius", "", "3.5px")))
            assert(fieldValue("fr-theme-editor-number", "control-border-radius") == "3.5")
            assert((uiRoot / "refused").map(r => (r.attValue("name"), r.stringValue)).toList == List(("control-border-radius", "8px")))
            typeIn("fr-theme-editor-number", "control-border-radius", "")
            assert(! variables.exists(_._1 == "control-border-radius"))
            assert(fieldValue("fr-theme-editor-number", "control-border-radius") == "8")

            // The first list is the font. The font of the inherited value removes the value of the theme.
            def font = controls("fr-theme-editor-choice").head.asInstanceOf[XFormsValueControl]
            assert(font.getValue(EventCollector.Throw) == "Inter, system-ui, sans-serif")
            // The value of a list goes to its node, because the client only has the positions of the items
            def choose(value: String): Unit =
              setUi(ui => (ui / "main" / "domain" / "variable").filter(_.attValue("name") == "base-font-family") /@ "choice", value)
            choose("Georgia, 'Times New Roman', serif")
            assert(variables.contains(("base-font-family", "", "Georgia, 'Times New Roman', serif")))
            choose("Inter, system-ui, sans-serif")
            assert(! variables.exists(_._1 == "base-font-family"))
            // A font which isn't in the list is an option of its own
            command("set", "base-font-family", "", "\"Helvetica Neue\", sans-serif")
            assert(font.getValue(EventCollector.Throw) == "\"Helvetica Neue\", sans-serif")
            command("remove", "base-font-family", "", "")

            // A value which refers to one variable only shows that variable, inherited or not
            assert(mainValue("link-color") == css.light("link-color"))
            assert(mainVariable("link-color", "follow") == "accent-color")
            assert(mainVariable("link-color", "follow-text") == "Follows Accent")
            command("set", "link-color", "", "#3a9bff")
            assert(mainVariable("link-color", "follow") == "")
            command("set", "link-color", "", "var(--orbeon-error-color)")
            assert(mainVariable("link-color", "follow-text") == "Follows Errors")
            command("set", "link-color", "", "color-mix(in oklab, var(--orbeon-error-color) 50%, white)")
            assert(mainVariable("link-color", "follow-text") == "Follows Errors")
            command("set", "link-color", "", "color-mix(in oklab, var(--orbeon-error-color), var(--orbeon-accent-color))")
            assert(mainVariable("link-color", "follow") == "")
            command("remove", "link-color", "", "")
            assert(mainVariable("link-color", "follow") == "accent-color")
            assert(mainVariable("accent-color", "follow") == "")
            assert(mainVariable("link-color", "word") == "Follows Accent")

            // The radius of a pill shows as a word, but not a large text size
            assert(mainValue("button-border-radius") == "9999px")
            assert(mainVariable("button-border-radius", "word") == "Pill")
            assert(mainVariable("control-border-radius", "word") == "")
            command("set", "base-font-size", "", "1000px")
            assert(mainVariable("base-font-size", "word") == "")
            command("remove", "base-font-size", "", "")

            // A value which the properties can't take, or which a field refuses, isn't kept, and its line says why
            def refused = (uiRoot / "refused").map(r => (r.attValue("name"), r.attValue("variant"), r.stringValue)).toList
            val beforeRefused = variables
            command("set", "warning-color", "", "red; } body { display:none")
            command("refuse", "base-font-size", "", "-5")
            assert(variables == beforeRefused)
            assert(refused == List(("warning-color", "", "red; } body { display:none"), ("base-font-size", "", "-5")))
            def messages = controls("fr-theme-editor-setting-message").map(_.asInstanceOf[XFormsValueControl].getValue(EventCollector.Throw))
            assert(messages == List("Invalid value, not applied: \u2066red; } body { display:none\u2069", "Invalid value, not applied: \u2066-5\u2069"))
            command("set", "warning-color", "", "#ff0000")
            assert(refused == List(("base-font-size", "", "-5")))
            command("remove", "warning-color", "", "")
            assert(variables == beforeRefused)
            command("remove", "base-font-size", "", "")
            assert(refused.isEmpty)
            // A value with `url(` or `@import` is refused too, and its line says why
            command("set", "page-background-color", "", "#fff url(logo.png)")
            assert(variables == beforeRefused)
            assert(refused == List(("page-background-color", "", "#fff url(logo.png)")))
            assert(messages == List("Value not applied: url() and @import aren't allowed in a theme."))
            command("remove", "page-background-color", "", "")
            assert(refused.isEmpty && messages.isEmpty)

            // In All variables, a variable shows its value without this theme. A new value of this theme starts from
            // it. It is the value of the CSS file (its dark value in dark mode), or else the light value in effect.
            setValue("fr-theme-editor-search", "hint-color")
            assert(rowVariable("hint-color", "inherited") == css.light("hint-color"))
            activate("fr-theme-editor-var-set", shown.indexOf("hint-color"))
            assert(variables.last == (("hint-color", "", css.light("hint-color"))))
            assert(controls("fr-theme-editor-var-set").size == shown.size - 1)
            command("remove", "hint-color", "", "")
            setUi(_ / "scheme", "dark")
            setValue("fr-theme-editor-search", "base-muted-color")
            assert(rowVariable("base-muted-color", "inherited") == css.dark("base-muted-color"))
            setValue("fr-theme-editor-search", "button-padding")
            assert(! css.dark.contains("button-padding"))
            assert(rowVariable("button-padding", "inherited") == "0.4em|1em")
            activate("fr-theme-editor-var-set", shown.indexOf("button-padding"))
            assert(variables.last == (("button-padding", "dark", "0.4em|1em")))
            command("remove", "button-padding", "dark", "")
            setUi(_ / "scheme", "")
            assert(rowVariable("button-padding", "inherited") == css.light("button-padding"))

            setValue("fr-theme-editor-search", "")
            setUi(_ / "levels" /@ "only-set", "true")
            assert(shown == List("accent-color", "button-padding"))
            setUi(_ / "levels" /@ "only-set", "")

            // A value without a field, for example in a family which isn't open or in the other color scheme, still has
            // a control, so that an invalid one blocks the Save of the page
            def invalidWithoutField = controls("fr-theme-editor-value-validator").count {
              case c: XFormsSingleNodeControl => ! c.isValid
              case _                          => false
            }
            doc.withOutermostActionHandler {
              XFormsAPI.insert(
                into   = configRoot / "themes" / "theme",
                origin = List(NodeConversions.elemToNodeInfo(<variable name="link-color" variant="">red; color: blue</variable>))
              )
            }
            assert(invalidWithoutField == 1)
            def validatorAlerts = controls("fr-theme-editor-value-validator").collect {
              case c: XFormsSingleNodeControl if ! c.isValid => c.getAlert(EventCollector.Throw).getOrElse("")
            }
            assert(validatorAlerts == List("Invalid CSS value"))
            doc.withOutermostActionHandler {
              XFormsAPI.setvalue((configRoot / "themes" / "theme" / "variable").filter(_.attValue("name") == "link-color"), "url(logo.png)")
            }
            assert(validatorAlerts == List("Value not applied: url() and @import aren't allowed in a theme."))
            doc.withOutermostActionHandler {
              XFormsAPI.setvalue((configRoot / "themes" / "theme" / "variable").filter(_.attValue("name") == "link-color"), "red; color: blue")
            }
            val baseIndex = families.indexWhere(_.attValue("name") == "base")
            activate("fr-theme-editor-family-head", baseIndex)
            assert(shown.contains("link-color"))
            assert(invalidWithoutField == 0)
            setUi(_ / "scheme", "dark")
            assert(invalidWithoutField == 1)
            setUi(_ / "scheme", "")
            activate("fr-theme-editor-family-head", baseIndex)
            command("remove", "link-color", "", "")
            assert(invalidWithoutField == 0)

            // A variable which the CSS file doesn't declare can be added, unless the search is part of a variable name
            setValue("fr-theme-editor-search", "color")
            assert(controls("fr-theme-editor-add-custom").isEmpty)
            setValue("fr-theme-editor-search", "accent-color")
            assert(controls("fr-theme-editor-add-custom").isEmpty)
            setValue("fr-theme-editor-search", "acme-brand")
            assert(shown.isEmpty)
            activate("fr-theme-editor-add-custom")
            assert(shown == List("acme-brand"))
            assert(variables.last == (("acme-brand", "", "")))
            setValue("fr-theme-editor-search", "")

            // In dark mode, a variable gets a dark value
            setUi(_ / "scheme", "dark")
            setValue("fr-theme-editor-search", "acme-logo")
            activate("fr-theme-editor-add-custom")
            assert(variables.last == (("acme-logo", "dark", "")))
          }
        }
      }
    }

    it("must refuse an invalid value typed in All variables, as for a main variable, and not save the page while a theme has an invalid value") {
      withTempSQLite { connection =>
        val (processorService, docOpt, _) =
          runFormRunner(
            app        = "orbeon",
            form       = "configuration",
            mode       = "new"
          )

        val doc = docOpt.get

        def editor = resolveObject[XFormsComponentControl]("fr-config-theme-editor").get

        def controls(staticId: String): List[XFormsControl] =
          ControlsIterator(editor, includeSelf = false).filter(c => c.getId == staticId && c.isRelevant).toList

        def uiRoot     = editor.nestedContainerOpt.get.findInstance("ui").get.rootElement
        def configRoot = instance("fr-configuration-instance").get.rootElement
        def theme      = (configRoot / "themes" / "theme").filter(_.attValue("name") == "acme")
        def variables  = (theme / "variable").map(v => (v.attValue("name"), v.attValue("variant"), v.stringValue)).toList
        def refused    = (uiRoot / "refused").map(r => (r.attValue("name"), r.attValue("variant"), r.stringValue)).toList

        // The page as saved in the database
        def savedXml: Option[String] = {
          val sql =
            """SELECT xml
              |FROM orbeon_form_data
              |WHERE app = 'orbeon' AND form = 'configuration' AND document_id = '_' AND draft = 'N' AND deleted = 'N'""".stripMargin
          useAndClose(connection.prepareStatement(sql)) { ps =>
            useAndClose(ps.executeQuery()) { rs =>
              if (rs.next()) Some(rs.getString(1)) else None
            }
          }
        }

        withTestExternalContext { implicit ec =>

          def setValue(staticId: String, value: String): Unit =
            setControlValueWithEventSearchNested(controls(staticId).head.effectiveId, value)

          withFormRunnerDocument(processorService, doc) {
            mountCategoryTabs(doc, "appearance-tab")
            activateControlWithEvent(controls("fr-theme-editor-new").head.effectiveId)
            setValue("fr-theme-editor-ask-name", "acme")
            activateControlWithEvent(controls("fr-theme-editor-ask-ok").head.effectiveId)
            doc.withOutermostActionHandler {
              XFormsAPI.insert(
                into   = theme,
                origin = List(NodeConversions.elemToNodeInfo(<variable name="button-padding" variant="">0.4em</variable>))
              )
            }

            // An invalid value typed in its field isn't kept, and the line says why
            setValue("fr-theme-editor-search", "button-padding")
            def message = controls("fr-theme-editor-var-message").map(_.asInstanceOf[XFormsValueControl].getValue(EventCollector.Throw))
            setValue("fr-theme-editor-var-input", "x; } body { display: none")
            assert(variables == List(("button-padding", "", "0.4em")))
            assert(refused == List(("button-padding", "", "x; } body { display: none")))
            assert(message == List("Invalid value, not applied: \u2066x; } body { display: none\u2069"))
            // A value with `url(` or `@import` too
            setValue("fr-theme-editor-var-input", "url(logo.png)")
            assert(variables == List(("button-padding", "", "0.4em")))
            assert(refused == List(("button-padding", "", "url(logo.png)")))
            assert(message == List("Value not applied: url() and @import aren't allowed in a theme."))
            setValue("fr-theme-editor-var-input", "0.5em")
            assert(variables == List(("button-padding", "", "0.5em")))

            SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
          }

          // The page is saved with the values of the theme
          val firstSave = savedXml
          assert(firstSave.exists(_.contains("oxf.fr.style.themes.acme.default.button-padding")))

          // An invalid value in the page (properties can give one) blocks the Save of the page, so that it doesn't
          // reach the properties
          withFormRunnerDocument(processorService, doc) {
            doc.withOutermostActionHandler {
              XFormsAPI.insert(
                into   = theme,
                origin = List(NodeConversions.elemToNodeInfo(<variable name="link-color" variant="">{"x; } body { display: none"}</variable>))
              )
            }
            SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
          }
          assert(savedXml == firstSave)
          assert(! savedXml.exists(_.contains("display: none")))
        }
      }
    }

    it("must serve the preview form of the theme editor only with the theme editor and only when authorized") {
      // Unconfigured / unauthorized requests must receive 403
      for (url <- List("/fr/orbeon/configuration/new", "/fr/orbeon/theme-preview/new")) {
        val (_, response, _, _) = TestHttpClient.connect(url = url, method = GET, headers = Map.empty, content = None)
        assert(response.statusCode == 403, url)
      }

      DynamicTestPropertyProvider.withOverrides(FormBuilderPermissionsOps.ConfigurationRolesPropertyName -> ("string", "*")) {
        for {
          (attributes, previewStatus) <- List(Map.empty[String, AnyRef] -> 200, themeEditorDisabled -> 404)
          (url, status)               <- List("/fr/orbeon/configuration/new" -> 200, "/fr/orbeon/theme-preview/new" -> previewStatus)
        } {
          val (_, response, _, _) = TestHttpClient.connect(url = url, method = GET, headers = Map.empty, content = None, attributes = attributes)
          assert(response.statusCode == status, url)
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

    it("must round-trip named S3 storage configurations, re-wrap S3 credentials on profile rename and root-key rotation, and resolve S3Config end-to-end (#2745)") {
      val kek1         = "Phase-A2-Root-Key-One-2026-Strong!"
      val kek2         = "Phase-A2-Root-Key-Two-2026-Rotated!"
      val s3AccessKey  = "AKIAIOSFODNN7EXAMPLE"
      val s3SecretKey  = "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"
      val allPlaintext = List(s3AccessKey, s3SecretKey)

      def bootPs(active: String, fallbackOpt: Option[String] = None): PropertySet =
        PropertySet.forTests(
          List(
            PropertyParams(Map.empty, ConfigurationSecretCrypto.RootKeyProperty, XMLConstants.XS_STRING_QNAME, active),
            PropertyParams(Map.empty, "oxf.crypto.kdf.iterations", XMLConstants.XS_INTEGER_QNAME, "1000")
          ) ++ fallbackOpt.toList.map { fb =>
            PropertyParams(Map.empty, ConfigurationSecretCrypto.RootKeyFallbackProperty, XMLConstants.XS_STRING_QNAME, fb)
          }
        )

      ConfigurationSecretCrypto.withTestEnvironment(Map.empty) {
        // 1. XML round-trip + root-key rotation (`rewrapAllSecretsInConfigurationDom`)
        val propsDocV1 =
          ConfigurationSecretCrypto.withTestBootPropertySet(bootPs(kek1)) {
            val akEnv = ConfigurationSecretCrypto.encrypt("oxf.fr.s3.minio-archive.accesskey", s3AccessKey)
            val skEnv = ConfigurationSecretCrypto.encrypt("oxf.fr.s3.minio-archive.secretaccesskey", s3SecretKey)

            val inXml =
              s"""<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
                 |    <property as="xs:string"  name="oxf.fr.s3.minio-archive.endpoint"         value="https://minio.acme.internal"/>
                 |    <property as="xs:string"  name="oxf.fr.s3.minio-archive.region"           value="eu-central-1"/>
                 |    <property as="xs:string"  name="oxf.fr.s3.minio-archive.bucket"           value="acme-submissions"/>
                 |    <property as="xs:boolean" name="oxf.fr.s3.minio-archive.force-path-style" value="true"/>
                 |    <property as="xs:string"  name="oxf.fr.s3.minio-archive.accesskey"        encrypted="true" value="$akEnv"/>
                 |    <property as="xs:string"  name="oxf.fr.s3.minio-archive.secretaccesskey"  encrypted="true" value="$skEnv"/>
                 |</properties>""".stripMargin

            val configDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(IOSupport.readOrbeonDom(inXml))
            val root      = configDoc.getRootElement
            assert(root.element("custom-properties").elements("property").forall(_.attributeValue("name") == ""))

            val s3Elem = root.element("s3-configs").element("s3-config")
            assert(s3Elem.attributeValue("name")             == "minio-archive")
            assert(s3Elem.attributeValue("endpoint")         == "https://minio.acme.internal")
            assert(s3Elem.attributeValue("region")           == "eu-central-1")
            assert(s3Elem.attributeValue("bucket")           == "acme-submissions")
            assert(s3Elem.attributeValue("force-path-style") == "true")
            assert(s3Elem.element("accesskey").attributeValue("kek-status")       == "active")
            assert(s3Elem.element("secretaccesskey").attributeValue("kek-status") == "active")

            FormRunnerConfiguration.configurationDomToPropertiesDom(configDoc)
          }

        ConfigurationSecretCrypto.withTestBootPropertySet(bootPs(kek2, Some(kek1))) {
          val fallbackConfigDoc = FormRunnerConfiguration.propertiesDomToConfigurationDom(propsDocV1)
          val s3Fallback        = fallbackConfigDoc.getRootElement.element("s3-configs").element("s3-config")
          assert(s3Fallback.element("accesskey").attributeValue("kek-status")       == "fallback")
          assert(s3Fallback.element("secretaccesskey").attributeValue("kek-status") == "fallback")

          FormRunnerConfiguration.rewrapAllSecretsInConfigurationDom(fallbackConfigDoc)
          assert(s3Fallback.element("accesskey").attributeValue("kek-status")       == "active")
          assert(s3Fallback.element("secretaccesskey").attributeValue("kek-status") == "active")

          val rotatedPropsDoc = FormRunnerConfiguration.configurationDomToPropertiesDom(fallbackConfigDoc)
          ConfigurationSecretCrypto.withTestBootPropertySet(bootPs(kek2)) {
            val byName = rotatedPropsDoc.getRootElement.elements("property").map(e => e.attributeValue("name") -> e).toMap
            assert(ConfigurationSecretCrypto.decrypt("oxf.fr.s3.minio-archive.accesskey", byName("oxf.fr.s3.minio-archive.accesskey").attributeValue("value")).get._1 == s3AccessKey)
            assert(ConfigurationSecretCrypto.decrypt("oxf.fr.s3.minio-archive.secretaccesskey", byName("oxf.fr.s3.minio-archive.secretaccesskey").attributeValue("value")).get._1 == s3SecretKey)
          }
        }

        // 2. End-to-end UI creation, profile rename (with server-side AAD re-wrapping), database persistence, and `S3Config.fromProperties`
        ConfigurationSecretCrypto.withTestBootPropertySet(bootPs(kek1)) {
          withTempSQLite { connection =>
            val (processorService, docOpt, _) =
              runFormRunner(
                app  = "orbeon",
                form = "configuration",
                mode = "new"
              )

            val doc = docOpt.get

            withTestExternalContext { implicit ec =>
              withFormRunnerDocument(processorService, doc) {
                def controlsById(staticId: String): List[XFormsControl] =
                  ControlsIterator(doc.controls.getCurrentControlTree.rootOpt.get, includeSelf = false)
                    .filter(c => c.getId == staticId && c.isRelevant)
                    .toList

                mountCategoryTabs(doc, "s3-tab")

                // Create `archive-v1` (leaving endpoint blank so `S3Config` defaults to `s3.amazonaws.com`)
                activateControlWithEvent(resolveObject[XFormsControl]("add-s3-config-button").get.effectiveId)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("s3-dialog-name-control").get.effectiveId, "archive-v1")
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("s3-dialog-bucket-control").get.effectiveId, "corp-submissions")
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("s3-dialog-region-control").get.effectiveId, "eu-west-1")
                val pathStyleSel = resolveSelect1("s3-dialog-force-path-style-control")
                val yesItem      = pathStyleSel.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("true")).get._1
                setControlValueWithEventSearchNested(pathStyleSel.effectiveId, yesItem.externalValue(pathStyleSel.mustEncodeValues))
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("s3-dialog-accesskey-secret-control").get.effectiveId, s3AccessKey)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("s3-dialog-secretaccesskey-secret-control").get.effectiveId, s3SecretKey)
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-s3-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "s3-dialog" / "open").stringValue == "false")

                // Edit `archive-v1` -> rename to `archive-prod` and change bucket without re-entering secrets
                val editButtons = controlsById("edit-s3-config-button")
                assert(editButtons.size == 1)
                activateControlWithEvent(editButtons.head.effectiveId)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("s3-dialog-name-control").get.effectiveId, "archive-prod")
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("s3-dialog-bucket-control").get.effectiveId, "corp-submissions-prod")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-s3-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "s3-dialog" / "open").stringValue == "false")

                // Save and audit zero plaintext leakage across all instances and SQLite rows
                SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")

                for (instId <- List("fr-form-instance", "fr-configuration-instance", "fr-configuration-ui-instance")) {
                  val xmlDump = instanceToString(instance(instId).get)
                  for (plain <- allPlaintext)
                    assert(! xmlDump.contains(plain), s"Instance `$instId` leaked plaintext secret `$plain`")
                }
              }

              val savedRawXml =
                useAndClose(connection.createStatement()) { stmt =>
                  useAndClose(
                    stmt.executeQuery(
                      "SELECT xml FROM orbeon_form_data WHERE app = 'orbeon' AND form = 'configuration' AND deleted = 'N' ORDER BY last_modified_time DESC"
                    )
                  ) { rs =>
                    val buf = scala.collection.mutable.ListBuffer.empty[String]
                    while (rs.next())
                      buf += rs.getString(1)
                    assert(buf.nonEmpty)
                    for (rowXml <- buf; plain <- allPlaintext)
                      assert(! rowXml.contains(plain), s"orbeon_form_data leaked plaintext secret `$plain`")
                    buf.head
                  }
                }

              // Omitted `endpoint` must not be emitted as `value=""` so `S3Config` uses `DefaultEndpoint` (`s3.amazonaws.com`)
              assert(! savedRawXml.contains("oxf.fr.s3.archive-prod.endpoint"))

              ProcessorService.withProcessorService(processorService) {
                PersistencePropertyProvider.invalidateCache()
                ec.getRequest.getAttributesMap.remove(PropertyLoader.RequestPropertiesAttributeName)

                val resolvedS3 = org.orbeon.oxf.fr.s3.S3Config.fromProperties("archive-prod").get
                assert(resolvedS3.endpoint        == org.orbeon.oxf.fr.s3.S3Config.DefaultEndpoint)
                assert(resolvedS3.region.id()     == "eu-west-1")
                assert(resolvedS3.bucket          == "corp-submissions-prod")
                assert(resolvedS3.forcePathStyle)
                assert(resolvedS3.accessKey       == s3AccessKey)
                assert(resolvedS3.secretAccessKey == s3SecretKey)
              }
            }
          }
          PersistencePropertyProvider.invalidateCache()
        }
      }
    }

    it("must import boot secrets from properties-local.xml, protect read-fallback across double rotations and high-risk changes, and verify encrypted SQLite records (#2745)") {
      val rootKey          = "Phase-F-Root-Key-2026-Strong-Enough!"
      val bootLegacyFep    = "legacy-short" // deliberately < 15 bytes (non-FIPS) to prove legacy boot password import works without rotation
      val bootAccessToken  = "Boot-Access-Token-Password-2026!"
      val bootRecaptchaV2  = "6Lc-legacy-boot-recaptcha-secret"
      val bootS3AccessKey  = "AKIA-BOOT-IMPORT-01"
      val bootS3SecretKey  = "s3-boot-import-secret-01"
      val rotatedPass2     = "Rotated-Field-Encryption-Pass-2-2026!"
      val rotatedPass3     = "Rotated-Field-Encryption-Pass-3-2026!"
      val rotatedPass4     = "Rotated-Field-Encryption-Pass-4-2026!"
      val replacedFallback = "Replaced-Fallback-Encryption-Pass-2026!"

      val allPlaintext = List(
        rootKey,
        bootLegacyFep,
        bootAccessToken,
        bootRecaptchaV2,
        bootS3AccessKey,
        bootS3SecretKey,
        rotatedPass2,
        rotatedPass3,
        rotatedPass4,
        replacedFallback
      )

      val bootPs =
        PropertySet.forTests(
          List(
            PropertyParams(Map.empty, ConfigurationSecretCrypto.RootKeyProperty, XMLConstants.XS_STRING_QNAME, rootKey),
            PropertyParams(Map.empty, "oxf.crypto.kdf.iterations", XMLConstants.XS_INTEGER_QNAME, "1000"),
            PropertyParams(Map.empty, "oxf.fr.field-encryption.password", XMLConstants.XS_STRING_QNAME, bootLegacyFep, fromBootProvider = true),
            PropertyParams(Map.empty, "oxf.fr.access-token.password", XMLConstants.XS_STRING_QNAME, bootAccessToken, fromBootProvider = true),
            // Legacy bare reCAPTCHA property name in properties-local.xml -> imported under canonical `oxf.xforms.xbl.fr.recaptcha.v2.private-key.*.*`
            PropertyParams(Map.empty, "oxf.xforms.xbl.fr.recaptcha.private-key", XMLConstants.XS_STRING_QNAME, bootRecaptchaV2, fromBootProvider = true),
            PropertyParams(Map.empty, "oxf.fr.s3.boot-archive.accesskey", XMLConstants.XS_STRING_QNAME, bootS3AccessKey, fromBootProvider = true),
            PropertyParams(Map.empty, "oxf.fr.s3.boot-archive.secretaccesskey", XMLConstants.XS_STRING_QNAME, bootS3SecretKey, fromBootProvider = true)
          )
        )

      ConfigurationSecretCrypto.withTestEnvironment(Map.empty) {
        ConfigurationSecretCrypto.withTestBootPropertySet(bootPs) {
          withTempSQLite { connection =>
            PersistencePropertyProvider.invalidateCache()
            val nowTs = new java.sql.Timestamp(System.currentTimeMillis())

            // Pre-compute test ciphertexts before saving `orbeon/configuration` (which takes highest precedence via `PersistencePropertyProvider`)
            val encUnderFallback =
              DynamicTestPropertyProvider.withOverrides(
                "oxf.crypto.kdf.iterations"        -> ("integer", "1000"),
                "oxf.fr.field-encryption.password" -> ("string",  replacedFallback)
              )(org.orbeon.oxf.util.SecureUtils.AesGcm.encrypt("old-secret-field", org.orbeon.oxf.util.SecureUtils.KeyUsage.FieldEncryption))

            val encUnderActive =
              DynamicTestPropertyProvider.withOverrides(
                "oxf.crypto.kdf.iterations"        -> ("integer", "1000"),
                "oxf.fr.field-encryption.password" -> ("string",  rotatedPass4)
              )(org.orbeon.oxf.util.SecureUtils.AesGcm.encrypt("new-secret-field", org.orbeon.oxf.util.SecureUtils.KeyUsage.FieldEncryption))

            val encUnderUnknown =
              DynamicTestPropertyProvider.withOverrides(
                "oxf.crypto.kdf.iterations"        -> ("integer", "1000"),
                "oxf.fr.field-encryption.password" -> ("string",  "UnrelatedLostEncryptionKey#2026!Z")
              )(org.orbeon.oxf.util.SecureUtils.AesGcm.encrypt("lost-secret-field", org.orbeon.oxf.util.SecureUtils.KeyUsage.FieldEncryption))

            val attBytesUnderFallback =
              DynamicTestPropertyProvider.withOverrides(
                "oxf.crypto.kdf.iterations"        -> ("integer", "1000"),
                "oxf.fr.field-encryption.password" -> ("string",  replacedFallback)
              )(org.orbeon.oxf.util.SecureUtils.AesGcm.encrypt("pdf-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8), org.orbeon.oxf.util.SecureUtils.KeyUsage.FieldEncryption))

            val attBytesUnderActive =
              DynamicTestPropertyProvider.withOverrides(
                "oxf.crypto.kdf.iterations"        -> ("integer", "1000"),
                "oxf.fr.field-encryption.password" -> ("string",  rotatedPass4)
              )(org.orbeon.oxf.util.SecureUtils.AesGcm.encrypt("pdf-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8), org.orbeon.oxf.util.SecureUtils.KeyUsage.FieldEncryption))

            val (processorService, docOpt, _) =
              runFormRunner(
                app  = "orbeon",
                form = "configuration",
                mode = "new"
              )
            val doc = docOpt.get

            withTestExternalContext { implicit ec =>
              withFormRunnerDocument(processorService, doc) {
                def controlsById(staticId: String): List[XFormsControl] =
                  ControlsIterator(doc.controls.getCurrentControlTree.rootOpt.get, includeSelf = false)
                    .filter(c => c.getId == staticId && c.isRelevant)
                    .toList

                def checkBooleanCheckbox(ctrlId: String): Unit = {
                  val ctrl   = resolveObject[XFormsSingleNodeControl](ctrlId).get
                  val select = ControlsIterator(ctrl, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
                  val encYes = select.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).next()._1.externalValue(select.mustEncodeValues)
                  setControlValueWithEventSearchNested(select.effectiveId, encYes)
                }

                def uncheckBooleanCheckbox(ctrlId: String): Unit = {
                  val ctrl   = resolveObject[XFormsSingleNodeControl](ctrlId).get
                  val select = ControlsIterator(ctrl, includeSelf = false).collectFirst { case c: XFormsSelect1Control => c }.get
                  setControlValueWithEventSearchNested(select.effectiveId, "")
                }

                mountCategoryTabs(doc, "captcha-tab", "s3-tab", "security-tab", "encryption-tab")

                // Add `boot-archive` S3 config with only `bucket` in DB (leaving credentials blank so they come from `boot`)
                activateControlWithEvent(resolveObject[XFormsControl]("add-s3-config-button").get.effectiveId)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("s3-dialog-name-control").get.effectiveId, "boot-archive")
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("s3-dialog-bucket-control").get.effectiveId, "boot-corp-bucket")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-s3-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "s3-dialog" / "open").stringValue == "false")

                // F.1: One-click Import to Database across Field-Level Encryption, Access Token, Legacy reCAPTCHA v2, and S3 credentials
                activateControlWithEvent(resolveObject[XFormsControl]("import-field-encryption-password-button").get.effectiveId)
                assert(! resolveObject[XFormsControl]("import-field-encryption-password-button").exists(_.isRelevant))
                val importedFepEnv = (instance("fr-configuration-instance").get.rootElement / "system-secrets" / "field-encryption-password" /@ "envelope").stringValue
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password", importedFepEnv).get._1 == bootLegacyFep)

                activateControlWithEvent(resolveObject[XFormsControl]("import-access-token-password-button").get.effectiveId)
                val importedAtpEnv = (instance("fr-configuration-instance").get.rootElement / "system-secrets" / "access-token-password" /@ "envelope").stringValue
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.access-token.password", importedAtpEnv).get._1 == bootAccessToken)

                val importRecaptchaBtns = controlsById("import-recaptcha-secret-button")
                assert(importRecaptchaBtns.size == 1)
                activateControlWithEvent(importRecaptchaBtns.head.effectiveId)
                val recaptchaNode = instance("fr-configuration-instance").get.rootElement / "scoped-secrets" / "recaptcha-v2-private-key"
                assert((recaptchaNode /@ "bound-property-name").stringValue == "oxf.xforms.xbl.fr.recaptcha.v2.private-key.*.*")
                assert(ConfigurationSecretCrypto.decrypt("oxf.xforms.xbl.fr.recaptcha.v2.private-key.*.*", (recaptchaNode /@ "envelope").stringValue).get._1 == bootRecaptchaV2)

                val importS3Btns = controlsById("import-s3-config-secrets-button")
                assert(importS3Btns.size == 1)
                activateControlWithEvent(importS3Btns.head.effectiveId)
                val s3CfgNode = (instance("fr-configuration-instance").get.rootElement / "s3-configs" / "s3-config").head
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.s3.boot-archive.accesskey", (s3CfgNode / "accesskey" /@ "envelope").stringValue).get._1 == bootS3AccessKey)
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.s3.boot-archive.secretaccesskey", (s3CfgNode / "secretaccesskey" /@ "envelope").stringValue).get._1 == bootS3SecretKey)

                // F.2a: High-risk check — unchecking "Keep previous password as read-only fallback" requires typing ROTATE
                activateControlWithEvent(resolveObject[XFormsControl]("set-field-encryption-password-button").get.effectiveId)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, rotatedPass2)
                checkBooleanCheckbox("confirm-saved-encryption-password-control")
                uncheckBooleanCheckbox("move-old-encryption-password-to-fallback-control")
                assert(resolveObject[XFormsControl]("danger-confirm-system-password-input").exists(_.isRelevant))
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "true")

                // Re-enable fallback -> Tier 1 standard rotation (requires `confirm-reencrypt-encryption-password-control`)
                checkBooleanCheckbox("move-old-encryption-password-to-fallback-control")
                assert(! resolveObject[XFormsControl]("danger-confirm-system-password-input").exists(_.isRelevant))
                checkBooleanCheckbox("confirm-reencrypt-encryption-password-control")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "false")
                assert((instance("fr-configuration-ui-instance").get.rootElement / "field-encryption-rotated-in-session").stringValue == "true")

                // F.2b: Second rotation in the SAME unsaved edit session (`rotatedPass2 -> rotatedPass3`) MUST preserve `bootLegacyFep` in `read-fallback`!
                activateControlWithEvent(resolveObject[XFormsControl]("set-field-encryption-password-button").get.effectiveId)
                assert(! resolveObject[XFormsControl]("move-old-encryption-password-to-fallback-control").exists(_.isRelevant))
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, rotatedPass3)
                checkBooleanCheckbox("confirm-reencrypt-encryption-password-control")
                checkBooleanCheckbox("confirm-saved-encryption-password-control")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "false")

                val sysAfterDoubleRot = instance("fr-configuration-instance").get.rootElement / "system-secrets"
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password", (sysAfterDoubleRot / "field-encryption-password" /@ "envelope").stringValue).get._1 == rotatedPass3)
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password.read-fallback", (sysAfterDoubleRot / "field-encryption-password-read-fallback" /@ "envelope").stringValue).get._1 == bootLegacyFep)

                // Save -> resets `field-encryption-rotated-in-session` and snapshots `@saved-configured = 'true'` on `read-fallback`
                SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
                doc.afterExternalEvents(None)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "field-encryption-rotated-in-session").stringValue == "false")
                assert((sysAfterDoubleRot / "field-encryption-password-read-fallback" /@ "saved-configured").stringValue == "true")

                // F.2c: Rotating AGAIN after save while a saved `read-fallback` already exists MUST require typing `ROTATE`
                activateControlWithEvent(resolveObject[XFormsControl]("set-field-encryption-password-button").get.effectiveId)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, rotatedPass4)
                checkBooleanCheckbox("confirm-saved-encryption-password-control")
                assert(resolveObject[XFormsControl]("danger-confirm-system-password-input").exists(_.isRelevant))
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "true")

                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("danger-confirm-system-password-input").get.effectiveId, "ROTATE")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "false")
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password", (sysAfterDoubleRot / "field-encryption-password" /@ "envelope").stringValue).get._1 == rotatedPass4)
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password.read-fallback", (sysAfterDoubleRot / "field-encryption-password-read-fallback" /@ "envelope").stringValue).get._1 == rotatedPass3)

                // F.2d: Replacing an existing `read-fallback` directly MUST require typing `REPLACE` and must not offer Generate
                activateControlWithEvent(resolveObject[XFormsControl]("replace-field-encryption-fallback-button").get.effectiveId)
                assert(resolveObject[XFormsControl]("generate-system-password-button").forall(! _.isRelevant))
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, replacedFallback)
                checkBooleanCheckbox("confirm-saved-encryption-password-control")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "true")

                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("danger-confirm-system-password-input").get.effectiveId, "REPLACE")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((instance("fr-configuration-ui-instance").get.rootElement / "system-password-dialog" / "open").stringValue == "false")
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password.read-fallback", (sysAfterDoubleRot / "field-encryption-password-read-fallback" /@ "envelope").stringValue).get._1 == replacedFallback)

                SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
                doc.afterExternalEvents(None)
                for (instId <- List("fr-form-instance", "fr-configuration-instance", "fr-configuration-ui-instance")) {
                  val xmlDump = instanceToString(instance(instId).get)
                  for (plain <- allPlaintext)
                    assert(! xmlDump.contains(plain), s"Plaintext `$plain` leaked into XForms instance `$instId`")
                }
              }
            }

            // F.3: End-to-end `/fr/service/persistence/verify-encryption` scan against SQLite `orbeon_form_data` + `orbeon_form_data_attach`
            // (resolving `rotatedPass4` and `replacedFallback` live from the encrypted `orbeon/configuration` row via `PersistencePropertyProvider`)
            if (org.orbeon.oxf.common.Version.isPE) {
              PersistencePropertyProvider.invalidateCache()

            def insertFormDataRow(app: String, form: String, docId: String, xml: String, version: Int = 1): Unit =
              useAndClose(
                connection.prepareStatement(
                  """INSERT INTO orbeon_form_data
                    |  (created, last_modified_time, username, app, form, form_version, document_id, deleted, draft, xml)
                    |VALUES (?, ?, 'admin', ?, ?, ?, ?, 'N', 'N', ?)""".stripMargin
                )
              ) { ps =>
                ps.setTimestamp(1, nowTs)
                ps.setTimestamp(2, nowTs)
                ps.setString   (3, app)
                ps.setString   (4, form)
                ps.setInt      (5, version)
                ps.setString   (6, docId)
                ps.setString   (7, xml)
                ps.executeUpdate()
              }

            // Row 1: `hr/onboarding` doc1 -> XML active, attachment still encrypted with fallback!
            insertFormDataRow(
              "hr",
              "onboarding",
              "doc1",
              s"""<form xmlns:fr="http://orbeon.org/oxf/xml/form-runner"><s1><ssn fr:value-encrypted="true">$encUnderActive</ssn><file filename="id.pdf" mediatype="application/pdf" size="9" fr:attachment-encrypted="true">/fr/service/persistence/crud/hr/onboarding/data/doc1/att1.bin</file></s1></form>"""
            )
            useAndClose(
              connection.prepareStatement(
                """INSERT INTO orbeon_form_data_attach
                  |  (created, last_modified_time, username, app, form, form_version, document_id, deleted, draft, file_name, file_content)
                  |VALUES (?, ?, 'admin', 'hr', 'onboarding', 1, 'doc1', 'N', 'N', 'att1.bin', ?)""".stripMargin
              )
            ) { ps =>
              ps.setTimestamp(1, nowTs)
              ps.setTimestamp(2, nowTs)
              ps.setBytes    (3, attBytesUnderFallback)
              ps.executeUpdate()
            }

            // Row 2: `finance/payroll` doc2 -> XML encrypted with active
            insertFormDataRow(
              "finance",
              "payroll",
              "doc2",
              s"""<form xmlns:fr="http://orbeon.org/oxf/xml/form-runner"><s1><iban fr:value-encrypted="true">$encUnderActive</iban></s1></form>"""
            )

            // Row 3: `sales/lead` doc3 -> plain unencrypted row (must be skipped by SQL marker filter!)
            insertFormDataRow(
              "sales",
              "lead",
              "doc3",
              """<form><s1><name>Alice</name></s1></form>"""
            )

            def callVerify(method: HttpMethod): org.orbeon.dom.Element = {
              val (_, response, _, _) =
                TestHttpClient.connect(
                  url     = "/fr/service/persistence/verify-encryption",
                  method  = method,
                  headers = Map.empty,
                  content = if (method == POST) Some(StreamedContent.Empty) else None
                )
              val body =
                try {
                  useAndClose(response.content.stream)(is => new String(is.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8))
                } finally {
                  response.disconnect()
                }
              assert(response.statusCode == 200, body)
              IOSupport.readOrbeonDom(body).getRootElement
            }

            DynamicTestPropertyProvider.withOverrides(
              "oxf.crypto.kdf.iterations"            -> ("integer", "1000"),
              "oxf.fr.persistence.provider.*.*.data" -> ("string",  "sqlite")
            ) {
              // 1. Before re-encrypting attachment `att1.bin`, `hr/onboarding` is flagged as requiring fallback
              val res1 = callVerify(POST)
              assert(res1.attributeValue("state")                 == "completed")
              assert(res1.attributeValue("checked-documents")     == "2")
              assert(res1.attributeValue("active-only-documents") == "1")
              assert(res1.attributeValue("fallback-documents")    == "1")
              assert(res1.attributeValue("unreadable-documents")  == "0")
              val hrForm1 = res1.elements("form").find(e => e.attributeValue("app") == "hr" && e.attributeValue("form") == "onboarding").get
              assert(hrForm1.attributeValue("version")            == "1")
              assert(hrForm1.attributeValue("fallback-documents") == "1")

              // GET status endpoint must report the same completed aggregate snapshot
              val getRes1 = callVerify(GET)
              assert(getRes1.attributeValue("state")              == "completed")
              assert(getRes1.attributeValue("fallback-documents") == "1")

              // 2. Update `att1.bin` to active key (simulating ReEncryptRoute completion) -> 100% active!
              useAndClose(
                connection.prepareStatement(
                  "UPDATE orbeon_form_data_attach SET file_content = ? WHERE app = 'hr' AND form = 'onboarding' AND document_id = 'doc1'"
                )
              ) { ps =>
                ps.setBytes(1, attBytesUnderActive)
                ps.executeUpdate()
              }

              val res2 = callVerify(POST)
              assert(res2.attributeValue("state")                 == "completed")
              assert(res2.attributeValue("checked-documents")     == "2")
              assert(res2.attributeValue("active-only-documents") == "2")
              assert(res2.attributeValue("fallback-documents")    == "0")
              assert(res2.attributeValue("unreadable-documents")  == "0")

              // 3. Also test fallback XML row (v1) and unreadable XML row (v2) to verify per-version summaries
              insertFormDataRow(
                "hr",
                "onboarding",
                "doc4",
                s"""<form xmlns:fr="http://orbeon.org/oxf/xml/form-runner"><s1><ssn fr:value-encrypted="true">$encUnderFallback</ssn></s1></form>""",
                version = 1
              )
              insertFormDataRow(
                "hr",
                "onboarding",
                "doc5",
                s"""<form xmlns:fr="http://orbeon.org/oxf/xml/form-runner"><s1><ssn fr:value-encrypted="true">$encUnderUnknown</ssn></s1></form>""",
                version = 2
              )
              val res3 = callVerify(POST)
              assert(res3.attributeValue("active-only-documents") == "2")
              assert(res3.attributeValue("fallback-documents")    == "1")
              assert(res3.attributeValue("unreadable-documents")  == "1")
              val hrV1 = res3.elements("form").find(e => e.attributeValue("app") == "hr" && e.attributeValue("form") == "onboarding" && e.attributeValue("version") == "1").get
              val hrV2 = res3.elements("form").find(e => e.attributeValue("app") == "hr" && e.attributeValue("form") == "onboarding" && e.attributeValue("version") == "2").get
              assert(hrV1.attributeValue("fallback-documents")   == "1")
              assert(hrV1.attributeValue("unreadable-documents") == "0")
              assert(hrV2.attributeValue("fallback-documents")   == "0")
                assert(hrV2.attributeValue("unreadable-documents") == "1")
              }
            }
          }
          PersistencePropertyProvider.invalidateCache()
        }
      }
    }
  }
}
