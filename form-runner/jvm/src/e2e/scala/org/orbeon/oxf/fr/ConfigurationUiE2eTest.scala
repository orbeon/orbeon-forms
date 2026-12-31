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


class ConfigurationUiE2eTest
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
            assert(resolveObject[XFormsControl]("ai-tab").exists(_.isRelevant) == org.orbeon.oxf.common.Version.isPE)
            assert(resolveObject[XFormsControl]("mcp-tab").exists(_.isRelevant) == org.orbeon.oxf.common.Version.isPE)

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

            // Test `landing-default-tab` segmented select1 control on Landing tab
            val landingDefaultTabSelect = resolveSelect1("landing-default-tab-value-control")
            val landingDefaultTabValues =
              landingDefaultTabSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).map(_._2).toList
            assert(landingDefaultTabValues == List(Left("__default__"), Left("auto"), Left("workspace"), Left("demos")))
            val demosTabItem =
              landingDefaultTabSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("demos")).get._1
            setControlValueWithEventSearchNested(landingDefaultTabSelect.effectiveId, demosTabItem.externalValue(landingDefaultTabSelect.mustEncodeValues))
            val landingDefaultTabNode = (instance("fr-configuration-instance").get.rootElement / "curated" / "landing" / "landing-default-tab").head
            assert((landingDefaultTabNode /@ "override").stringValue == "true")
            assert((landingDefaultTabNode /@ "value").stringValue == "demos")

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
            assert(store.globalPropertySet.getString("oxf.fr.landing.default-tab").contains("demos"))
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
            val reloadedLandingDefaultTab = resolveSelect1("landing-default-tab-value-control")
            assert(reloadedLandingDefaultTab.getValue(EventCollector.Throw) == "demos")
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

    it("must manage operational passwords, Step 1 to Step 2 fallback promotion, user-defined secrets, and custom-property guardrails end-to-end in orbeon/configuration UI with zero plaintext leakage (#2745)") {
      val isPe               = org.orbeon.oxf.common.Version.isPE
      val kek1               = "Primary-Configuration-KEK-Secret-2026!"
      val step1BootFieldPass = "Step1-Legacy-Boot-Field-Password-2026!"
      val step2NewFieldPass  = "Step2-Rotated-DB-Field-Password-2026!"
      val newAccessTokenPass = "Step2-Access-Token-Signing-Secret-2026!"
      val crmApiTokenPlain   = "Bearer-CRM-Super-Secret-Integration-42!"
      val allPlaintexts      =
        if (isPe)
          List(step1BootFieldPass, step2NewFieldPass, newAccessTokenPass, crmApiTokenPlain)
        else
          List(newAccessTokenPass, crmApiTokenPlain)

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

                if (isPe) {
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
                } else {
                  assert(resolveObject[XFormsControl]("set-field-encryption-password-button").forall(! _.isRelevant))
                  assert(resolveObject[XFormsControl]("set-field-encryption-fallback-button").forall(! _.isRelevant))
                  val outputValues =
                    ControlsIterator(doc.controls.getCurrentControlTree.rootOpt.get, includeSelf = false)
                      .collect { case c: XFormsValueControl if c.isRelevant => c.getValue(EventCollector.Throw) }
                      .toList
                  assert(outputValues.exists(_.startsWith("Active Root Key: local:")))
                }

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
                    assert(props.size == (if (isPe) 4 else 2))
                    assert(props.forall(_.attributeValue("encrypted") == "true"))
                    assert(props.forall(_.attributeValue("value").startsWith("v1:local:")))
                  }
                  assert(rowCount >= 1)
                }
              }

              // 8. PersistencePropertyProvider unwraps all configured secrets cleanly in JVM memory and keeps them marked sensitive
              ProcessorService.withProcessorService(processorService) {
                PersistencePropertyProvider.invalidateCache()
                ec.getRequest.getAttributesMap.remove(PropertyLoader.RequestPropertiesAttributeName)

                val combinedProps = PropertyLoader.getPropertyStore(Option(ec.getRequest)).globalPropertySet
                if (isPe) {
                  assert(combinedProps.getStringOrURIAsStringOpt("oxf.fr.field-encryption.password").contains(step2NewFieldPass))
                  assert(combinedProps.getStringOrURIAsStringOpt("oxf.fr.field-encryption.password.read-fallback").contains(step1BootFieldPass))
                }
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

    it("must set strong MCP token passwords and short vendor secrets (AI, Email, Captcha) across global and override scopes in orbeon/configuration UI (#2745)") {
      val isPe               = org.orbeon.oxf.common.Version.isPE
      val kek1               = "Phase-A1-UI-Root-Key-Secret-2026!"
      val strongMcpPass      = "Mcp-FormBuilder-Signing-2026!"
      val shortVendorAiKey   = "AIzaShort1"
      val shortVendorSmtpPwd = "smtpPwd9!"
      val shortSendgridKey   = "SG.acmeOrderKey1"
      val shortRecaptchaKey  = "6LcSecret1"
      val allPlaintexts      =
        if (isPe)
          List(strongMcpPass, shortVendorAiKey, shortVendorSmtpPwd, shortSendgridKey, shortRecaptchaKey)
        else
          List(shortVendorSmtpPwd, shortSendgridKey, shortRecaptchaKey)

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

                if (isPe) {
                  // 1. MCP Token Password enforces >= 15 bytes + entropy and shows Generate button
                  activateControlWithEvent(resolveObject[XFormsControl]("set-mcp-token-password-button").get.effectiveId)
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
                } else {
                  assert(resolveObject[XFormsControl]("set-mcp-token-password-button").forall(! _.isRelevant))
                  assert(controlsById("set-fr-ai-secret-button").isEmpty)
                  assert(resolveObject[XFormsControl]("detail-ai-enable-value-control").forall(! _.isRelevant))
                }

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
                if (isPe) {
                  assert(combinedProps.getStringOrURIAsStringOpt("oxf.fr.mcp.token.password").contains(strongMcpPass))
                  assert(combinedProps.getStringOrURIAsStringOpt("oxf.fr.ai.proxy.api-key").contains(shortVendorAiKey))
                }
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
      val isPe             = org.orbeon.oxf.common.Version.isPE
      val bootS3SecretKey  = "s3-boot-import-secret-01"
      val rotatedPass2     = "Rotated-Field-Encryption-Pass-2-2026!"
      val rotatedPass3     = "Rotated-Field-Encryption-Pass-3-2026!"
      val rotatedPass4     = "Rotated-Field-Encryption-Pass-4-2026!"
      val replacedFallback = "Replaced-Fallback-Encryption-Pass-2026!"

      val allPlaintext =
        if (isPe)
          List(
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
        else
          List(
            rootKey,
            bootAccessToken,
            bootRecaptchaV2,
            bootS3AccessKey,
            bootS3SecretKey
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
                if (isPe) {
                  activateControlWithEvent(resolveObject[XFormsControl]("import-field-encryption-password-button").get.effectiveId)
                  assert(! resolveObject[XFormsControl]("import-field-encryption-password-button").exists(_.isRelevant))
                  val importedFepEnv = (instance("fr-configuration-instance").get.rootElement / "system-secrets" / "field-encryption-password" /@ "envelope").stringValue
                  assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password", importedFepEnv).get._1 == bootLegacyFep)
                } else {
                  assert(resolveObject[XFormsControl]("import-field-encryption-password-button").forall(! _.isRelevant))
                }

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

                if (isPe) {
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
                }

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
            if (isPe) {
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

    it("must cancel unsaved field-level encryption password rotations cleanly and handle import/remove and clear-fallback edge cases (#8262)") {
      assume(org.orbeon.oxf.common.Version.isPE)
      val rootKey      = "Issue-8262-Root-Key-2026-Strong-Enough!"
      val bootFep      = "Boot-Field-Encryption-Pass-1-2026!"
      val rotatedPass2 = "Rotated-Field-Encryption-Pass-2-8262!"
      val rotatedPass3 = "Rotated-Field-Encryption-Pass-3-8262!"
      val rotatedPass4 = "Rotated-Field-Encryption-Pass-4-8262!"
      val savedPass1   = "Saved-Db-Field-Encryption-Pass-1-8262!"
      val savedFb0     = "Saved-Db-Fallback-Pass-0-8262!"

      val allPlaintext = List(rootKey, bootFep, rotatedPass2, rotatedPass3, rotatedPass4, savedPass1, savedFb0)

      val bootPs =
        PropertySet.forTests(
          List(
            PropertyParams(Map.empty, ConfigurationSecretCrypto.RootKeyProperty, XMLConstants.XS_STRING_QNAME, rootKey),
            PropertyParams(Map.empty, "oxf.crypto.kdf.iterations", XMLConstants.XS_INTEGER_QNAME, "1000"),
            PropertyParams(Map.empty, "oxf.fr.field-encryption.password", XMLConstants.XS_STRING_QNAME, bootFep, fromBootProvider = true)
          )
        )

      ConfigurationSecretCrypto.withTestEnvironment(Map.empty) {
        ConfigurationSecretCrypto.withTestBootPropertySet(bootPs) {
          withTempSQLite { _ =>
            PersistencePropertyProvider.invalidateCache()

            val (processorService, docOpt, _) =
              runFormRunner(
                app  = "orbeon",
                form = "configuration",
                mode = "new"
              )
            val doc = docOpt.get

            withTestExternalContext { implicit ec =>
              withFormRunnerDocument(processorService, doc) {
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

                def uiRoot  = instance("fr-configuration-ui-instance").get.rootElement
                def sysRoot = instance("fr-configuration-instance").get.rootElement / "system-secrets"
                def fepEnv  = (sysRoot / "field-encryption-password" /@ "envelope").stringValue
                def fbpEnv  = (sysRoot / "field-encryption-password-read-fallback" /@ "envelope").stringValue

                mountCategoryTabs(doc, "encryption-tab")

                // 1. Core #8262 scenario: Boot password -> Rotate -> Cancel Rotation returns cleanly to initial state
                activateControlWithEvent(resolveObject[XFormsControl]("set-field-encryption-password-button").get.effectiveId)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, rotatedPass2)
                checkBooleanCheckbox("confirm-reencrypt-encryption-password-control")
                checkBooleanCheckbox("confirm-saved-encryption-password-control")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((uiRoot / "system-password-dialog" / "open").stringValue == "false")
                assert((uiRoot / "field-encryption-rotated-in-session").stringValue == "true")
                assert((uiRoot / "field-encryption-fallback-auto-staged").stringValue == "true")
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password", fepEnv).get._1 == rotatedPass2)
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password.read-fallback", fbpEnv).get._1 == bootFep)
                assert(resolveObject[XFormsControl]("cancel-field-encryption-rotation-button").exists(_.isRelevant))
                assert(resolveObject[XFormsControl]("delete-field-encryption-password-button").forall(! _.isRelevant))

                // Cancel Rotation -> restores initial boot state with no pending rotation and no staged fallback
                activateControlWithEvent(resolveObject[XFormsControl]("cancel-field-encryption-rotation-button").get.effectiveId)
                assert((uiRoot / "field-encryption-rotated-in-session").stringValue == "false")
                assert((uiRoot / "field-encryption-fallback-auto-staged").stringValue == "false")
                assert(fepEnv.isEmpty)
                assert(fbpEnv.isEmpty)
                assert(resolveObject[XFormsControl]("cancel-field-encryption-rotation-button").forall(! _.isRelevant))
                assert(resolveObject[XFormsControl]("import-field-encryption-password-button").exists(_.isRelevant))

                // Saving now must not persist either active or read-fallback password into DB
                SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
                doc.afterExternalEvents(None)
                val propsAfterCancel = (instance("fr-form-instance").get.rootElement / "property").map(p => (p /@ "name").stringValue).toSet
                assert(! propsAfterCancel.contains("oxf.fr.field-encryption.password"))
                assert(! propsAfterCancel.contains("oxf.fr.field-encryption.password.read-fallback"))

                // 2. Edge case 1: Import to Database -> Remove (no DELETE modal since unsaved) -> Rotate still promotes boot password
                activateControlWithEvent(resolveObject[XFormsControl]("import-field-encryption-password-button").get.effectiveId)
                assert(fepEnv.nonEmpty)
                assert((sysRoot / "field-encryption-password" /@ "session-base-envelope").stringValue.nonEmpty)
                assert(resolveObject[XFormsControl]("delete-field-encryption-password-button").exists(_.isRelevant))

                activateControlWithEvent(resolveObject[XFormsControl]("delete-field-encryption-password-button").get.effectiveId)
                assert((uiRoot / "delete-encryption-dialog" / "open").stringValue == "false")
                assert(fepEnv.isEmpty)
                assert((sysRoot / "field-encryption-password" /@ "session-base-envelope").stringValue.isEmpty)

                activateControlWithEvent(resolveObject[XFormsControl]("set-field-encryption-password-button").get.effectiveId)
                assert(resolveObject[XFormsControl]("move-old-encryption-password-to-fallback-control").exists(_.isRelevant))
                assert(resolveObject[XFormsControl]("danger-confirm-system-password-input").forall(! _.isRelevant))
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, rotatedPass2)
                checkBooleanCheckbox("confirm-reencrypt-encryption-password-control")
                checkBooleanCheckbox("confirm-saved-encryption-password-control")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((uiRoot / "system-password-dialog" / "open").stringValue == "false")
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password.read-fallback", fbpEnv).get._1 == bootFep)

                // 3. Edge case 2a: Clear Fallback during pending rotation keeps rotation pending and allows re-staging fallback
                activateControlWithEvent(resolveObject[XFormsControl]("clear-field-encryption-fallback-button").get.effectiveId)
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-clear-secret-dialog-button").get.effectiveId)
                assert(fbpEnv.isEmpty)
                assert((uiRoot / "field-encryption-fallback-auto-staged").stringValue == "false")
                assert((uiRoot / "field-encryption-rotated-in-session").stringValue == "true")
                assert(resolveObject[XFormsControl]("cancel-field-encryption-rotation-button").exists(_.isRelevant))

                // Opening Change Pending Password offers the fallback checkbox again and re-promotes the original boot password
                activateControlWithEvent(resolveObject[XFormsControl]("set-field-encryption-password-button").get.effectiveId)
                assert(resolveObject[XFormsControl]("move-old-encryption-password-to-fallback-control").exists(_.isRelevant))
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, rotatedPass3)
                checkBooleanCheckbox("confirm-reencrypt-encryption-password-control")
                checkBooleanCheckbox("confirm-saved-encryption-password-control")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((uiRoot / "field-encryption-fallback-auto-staged").stringValue == "true")
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password", fepEnv).get._1 == rotatedPass3)
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password.read-fallback", fbpEnv).get._1 == bootFep)

                activateControlWithEvent(resolveObject[XFormsControl]("cancel-field-encryption-rotation-button").get.effectiveId)
                assert(fepEnv.isEmpty && fbpEnv.isEmpty)

                // 4. Edge case 2b: Rotate WITHOUT fallback -> Change Pending Password must still show fallback option (not false "already staged" note)
                activateControlWithEvent(resolveObject[XFormsControl]("set-field-encryption-password-button").get.effectiveId)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, rotatedPass2)
                uncheckBooleanCheckbox("move-old-encryption-password-to-fallback-control")
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("danger-confirm-system-password-input").get.effectiveId, "ROTATE")
                checkBooleanCheckbox("confirm-saved-encryption-password-control")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert((uiRoot / "field-encryption-rotated-in-session").stringValue == "true")
                assert((uiRoot / "field-encryption-fallback-auto-staged").stringValue == "false")
                assert(fbpEnv.isEmpty)

                activateControlWithEvent(resolveObject[XFormsControl]("set-field-encryption-password-button").get.effectiveId)
                assert(resolveObject[XFormsControl]("move-old-encryption-password-to-fallback-control").exists(_.isRelevant))
                activateControlWithEvent(resolveObject[XFormsControl]("cancel-system-password-dialog-button").get.effectiveId)
                activateControlWithEvent(resolveObject[XFormsControl]("cancel-field-encryption-rotation-button").get.effectiveId)
                assert(fepEnv.isEmpty && fbpEnv.isEmpty)

                // 5. Saved DB password `savedPass1` + saved fallback `savedFb0` -> Rotate (overwriting fallback) -> Cancel restores BOTH `savedPass1` and `savedFb0`
                activateControlWithEvent(resolveObject[XFormsControl]("set-field-encryption-password-button").get.effectiveId)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, savedPass1)
                checkBooleanCheckbox("confirm-reencrypt-encryption-password-control")
                checkBooleanCheckbox("confirm-saved-encryption-password-control")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)

                activateControlWithEvent(resolveObject[XFormsControl]("replace-field-encryption-fallback-button").get.effectiveId)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, savedFb0)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("danger-confirm-system-password-input").get.effectiveId, "REPLACE")
                checkBooleanCheckbox("confirm-saved-encryption-password-control")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)

                SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
                doc.afterExternalEvents(None)
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password", fepEnv).get._1 == savedPass1)
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password.read-fallback", fbpEnv).get._1 == savedFb0)

                // Rotate savedPass1 -> rotatedPass4 (requiring ROTATE because savedFb0 is configured)
                activateControlWithEvent(resolveObject[XFormsControl]("set-field-encryption-password-button").get.effectiveId)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("system-password-secret-control").get.effectiveId, rotatedPass4)
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("danger-confirm-system-password-input").get.effectiveId, "ROTATE")
                checkBooleanCheckbox("confirm-saved-encryption-password-control")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-system-password-dialog-button").get.effectiveId)
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password", fepEnv).get._1 == rotatedPass4)
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password.read-fallback", fbpEnv).get._1 == savedPass1)

                // Cancel Rotation must restore BOTH savedPass1 and savedFb0 (not wipe savedFb0!)
                activateControlWithEvent(resolveObject[XFormsControl]("cancel-field-encryption-rotation-button").get.effectiveId)
                assert((uiRoot / "field-encryption-rotated-in-session").stringValue == "false")
                assert((uiRoot / "field-encryption-fallback-auto-staged").stringValue == "false")
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password", fepEnv).get._1 == savedPass1)
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password.read-fallback", fbpEnv).get._1 == savedFb0)

                // Removing an actually SAVED DB password still requires typing DELETE
                activateControlWithEvent(resolveObject[XFormsControl]("delete-field-encryption-password-button").get.effectiveId)
                assert((uiRoot / "delete-encryption-dialog" / "open").stringValue == "true")
                setControlValueWithEventSearchNested(resolveObject[XFormsValueControl]("delete-encryption-confirm-input").get.effectiveId, "DELETE")
                activateControlWithEvent(resolveObject[XFormsControl]("confirm-delete-encryption-password-button").get.effectiveId)
                assert((uiRoot / "delete-encryption-dialog" / "open").stringValue == "false")
                assert(fepEnv.isEmpty)
                assert(ConfigurationSecretCrypto.decrypt("oxf.fr.field-encryption.password.read-fallback", fbpEnv).get._1 == savedFb0)

                for (instId <- List("fr-form-instance", "fr-configuration-instance", "fr-configuration-ui-instance")) {
                  val xmlDump = instanceToString(instance(instId).get)
                  for (plain <- allPlaintext)
                    assert(! xmlDump.contains(plain), s"Plaintext `$plain` leaked into XForms instance `$instId`")
                }
              }
            }
          }
          PersistencePropertyProvider.invalidateCache()
        }
      }
    }

    it("must keep non-relevant settings intact when global oxf.fr.detail.nonrelevant is set to empty (#2760)") {
      withTempSQLite { _ =>
        DynamicTestPropertyProvider.withOverrides(
          FormBuilderPermissionsOps.ConfigurationRolesPropertyName -> ("string", "*"),
          "oxf.fr.persistence.sqlite.active"                       -> ("boolean", "true"),
          "oxf.fr.detail.nonrelevant.*.*"                          -> ("string", "empty")
        ) {
          assert(Properties.instance.getPropertySet.getString("oxf.fr.detail.nonrelevant.*.*").contains("empty"))
          assert(Properties.instance.getPropertySet.getString("oxf.fr.detail.nonrelevant.orbeon.configuration").contains("keep"))
          assert(Properties.instance.getPropertySet.getString("oxf.fr.detail.nonrelevant.orbeon.builder").contains("keep"))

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
              val filterInput = resolveObject[XFormsValueControl]("filter-settings-control").get
              setControlValueWithEventSearchNested(filterInput.effectiveId, "database")

              val configRoot = instance("fr-configuration-instance").get.rootElement
              val dbEnable   = (configRoot / "curated" / "security" / "database-services-enable").head
              val fbDbMenu   = (configRoot / "curated" / "form-builder" / "fb-menu-services-database").head

              assert(resolveObject[XFormsControl]("database-services-enable-value-control").exists(_.isRelevant))
              assert(resolveObject[XFormsControl]("fb-menu-services-database-value-control").exists(_.isRelevant))

              // Narrow filter to `datasource` so both segmented controls transition from relevant to non-relevant
              setControlValueWithEventSearchNested(filterInput.effectiveId, "datasource")
              assert(! resolveObject[XFormsControl]("database-services-enable-value-control").exists(_.isRelevant))
              assert(! resolveObject[XFormsControl]("fb-menu-services-database-value-control").exists(_.isRelevant))
              assert(resolveObject[XFormsControl]("database-services-datasources-value-control").exists(_.isRelevant))

              assert((dbEnable /@ "name").stringValue == "oxf.fr.service.database.enable.*.*")
              assert((dbEnable /@ "override").stringValue == "false")
              assert((dbEnable /@ "value").stringValue == "false")
              assert((dbEnable /@ "selection").stringValue == "__default__")
              assert((fbDbMenu /@ "override").stringValue == "false")
              assert((fbDbMenu /@ "value").stringValue == "true")
              assert((fbDbMenu /@ "selection").stringValue == "__default__")
              assert(FormRunner.countValidationsByLevel(org.orbeon.xforms.analysis.model.ValidationLevel.ErrorLevel) == 0)
            }
          }
          PersistencePropertyProvider.invalidateCache()
        }
      }
    }

    it("must guard blank @selection changes and block save when Quick Filter hides invalid settings (#8300)") {
      withTempSQLite { connection =>
        val (processorService1, docOpt1, _) =
          runFormRunner(
            app  = "orbeon",
            form = "configuration",
            mode = "new"
          )

        assert(docOpt1.isDefined)
        val doc1 = docOpt1.get

        withTestExternalContext { implicit ec =>
          withFormRunnerDocument(processorService1, doc1) {
            mountCategoryTabs(doc1)

            val configRoot = instance("fr-configuration-instance").get.rootElement
            val dbEnable   = (configRoot / "curated" / "security" / "database-services-enable").head

            // Blanking `@selection` on a non-nullable segmented control must not turn on `@override = true`
            doc1.withOutermostActionHandler {
              XFormsAPI.setvalue(Seq((dbEnable /@ "selection").head), "")
            }
            assert((dbEnable /@ "override").stringValue == "false")
            assert((dbEnable /@ "value").stringValue == "false")
            assert((dbEnable /@ "selection").stringValue == "__default__")
            assert(FormRunner.countValidationsByLevel(org.orbeon.xforms.analysis.model.ValidationLevel.ErrorLevel) == 0)

            // Controls where `""` is an explicit `"None"` choice (`email-smtp-encryption`) must still allow selecting `""`
            val smtpEncSelect = resolveSelect1("email-smtp-encryption-value-control")
            val noneItem      = smtpEncSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("")).get._1
            setControlValueWithEventSearchNested(smtpEncSelect.effectiveId, noneItem.externalValue(smtpEncSelect.mustEncodeValues))
            val smtpEncNode   = (configRoot / "curated" / "email" / "email-smtp-encryption").head
            assert((smtpEncNode /@ "override").stringValue == "true")
            assert((smtpEncNode /@ "value").stringValue == "")

            // Seed initial valid record, then overwrite SQLite XML with an empty boolean `oxf.fr.service.database.enable.*.*`
            SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
            doc1.afterExternalEvents(None)
          }
        }

        val InvalidBooleanXml =
          """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema">
            |    <property as="xs:boolean" name="oxf.fr.service.database.enable.*.*" value=""/>
            |    <property as="xs:string"  name="oxf.fr.service.database.datasources.*.*" value="orbeon"/>
            |</properties>""".stripMargin
        useAndClose(
          connection.prepareStatement(
            "UPDATE orbeon_form_data SET xml = ? WHERE app = 'orbeon' AND form = 'configuration' AND document_id = '_' AND draft = 'N'"
          )
        ) { ps =>
          ps.setString(1, InvalidBooleanXml)
          assert(ps.executeUpdate() == 1)
        }
        PersistencePropertyProvider.invalidateCache()

        // Load `/fr/orbeon/configuration/edit/_`: invalid `database-services-enable` is mounted and visited on load,
        // and filtering it out with Quick Filter (`datasource`) must still report the error and block `save-final`
        val (processorService2, docOpt2, _) =
          runFormRunner(
            app        = "orbeon",
            form       = "configuration",
            mode       = "edit",
            documentId = Some("_")
          )

        assert(docOpt2.isDefined)
        val doc2 = docOpt2.get

        withTestExternalContext { implicit ec =>
          withFormRunnerDocument(processorService2, doc2) {
            val dbEnableCtrl = resolveObject[XFormsSingleNodeControl]("database-services-enable-value-control").get
            assert(dbEnableCtrl.isRelevant)
            assert(! dbEnableCtrl.isValid)
            assert(dbEnableCtrl.visited)
            assert(FormRunner.countValidationsByLevel(org.orbeon.xforms.analysis.model.ValidationLevel.ErrorLevel) == 1)

            val filterInput = resolveObject[XFormsValueControl]("filter-settings-control").get
            setControlValueWithEventSearchNested(filterInput.effectiveId, "datasource")
            assert(! resolveObject[XFormsControl]("database-services-enable-value-control").exists(_.isRelevant))
            assert(FormRunner.countValidationsByLevel(org.orbeon.xforms.analysis.model.ValidationLevel.ErrorLevel) == 1)

            val filteredSentinel = resolveObject[XFormsSingleNodeControl]("filtered-active-scope-value-validator").get
            assert(filteredSentinel.isRelevant && ! filteredSentinel.isValid && filteredSentinel.visited)
            assert(filteredSentinel.getLabel(EventCollector.Throw).contains("Global Settings — Enable Database Services"))

            val configRoot      = instance("fr-configuration-instance").get.rootElement
            val datasourcesNode = (configRoot / "curated" / "security" / "database-services-datasources").head
            doc2.withOutermostActionHandler {
              XFormsAPI.setvalue(Seq((datasourcesNode /@ "value").head), "orbeon hr")
            }

            // Attempting to save while Quick Filter hides the invalid setting must fail validation and not persist
            SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
            doc2.afterExternalEvents(None)

            useAndClose(
              connection.prepareStatement(
                "SELECT xml FROM orbeon_form_data WHERE app = 'orbeon' AND form = 'configuration' AND document_id = '_' AND draft = 'N' AND deleted = 'N' ORDER BY id DESC"
              )
            ) { ps =>
              useAndClose(ps.executeQuery()) { rs =>
                assert(rs.next())
                assert(! rs.getString(1).contains("orbeon hr"))
              }
            }

            // Add an app override scope and verify unselected-scope validation reports exactly 1 error (both when
            // `@value` and `@selection` are invalid, and when only `@selection` is invalid)
            val uiRoot = instance("fr-configuration-ui-instance").get.rootElement
            activateControlWithEvent(resolveObject[XFormsControl]("add-override-button").get.effectiveId)
            setOpenSelectOrInputValue("scope-dialog-app-select", "scope-dialog-app-input", "acme")
            activateControlWithEvent(resolveObject[XFormsControl]("confirm-scope-dialog-button").get.effectiveId)
            assert((uiRoot / "selected-scope").stringValue != "__global__")
            assert(FormRunner.countValidationsByLevel(org.orbeon.xforms.analysis.model.ValidationLevel.ErrorLevel) == 1)

            val dbEnableNode = (configRoot / "curated" / "security" / "database-services-enable").head
            doc2.withOutermostActionHandler {
              XFormsAPI.setvalue(Seq((dbEnableNode /@ "value").head), "false")
            }
            assert(FormRunner.countValidationsByLevel(org.orbeon.xforms.analysis.model.ValidationLevel.ErrorLevel) == 1)

            // Switch back to Global, clear Quick Filter, reset `database-services-enable` to `Default (No)`, and save
            activateControlWithEvent(resolveObject[XFormsControl]("select-global-scope-button").get.effectiveId)
            setControlValueWithEventSearchNested(filterInput.effectiveId, "")
            val dbEnableSelect = resolveSelect1("database-services-enable-value-control")
            val defaultItem    = dbEnableSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).find(_._2 == Left("__default__")).get._1
            setControlValueWithEventSearchNested(dbEnableSelect.effectiveId, defaultItem.externalValue(dbEnableSelect.mustEncodeValues))
            assert(FormRunner.countValidationsByLevel(org.orbeon.xforms.analysis.model.ValidationLevel.ErrorLevel) == 0)

            SimpleProcess.runProcessByName("oxf.fr.detail.process", "save-final")
            doc2.afterExternalEvents(None)

            useAndClose(
              connection.prepareStatement(
                "SELECT xml FROM orbeon_form_data WHERE app = 'orbeon' AND form = 'configuration' AND document_id = '_' AND draft = 'N' AND deleted = 'N' ORDER BY id DESC"
              )
            ) { ps =>
              useAndClose(ps.executeQuery()) { rs =>
                assert(rs.next())
                val savedXml = rs.getString(1)
                assert(savedXml.contains("orbeon hr"))
                assert(! savedXml.contains("oxf.fr.service.database.enable"))
              }
            }
          }
        }
        PersistencePropertyProvider.invalidateCache()
      }
    }
  }
}
