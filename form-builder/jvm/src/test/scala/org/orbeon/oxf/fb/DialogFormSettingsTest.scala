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
package org.orbeon.oxf.fb

import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.control.controls.{XFormsSelect1Control, XXFormsDialogControl, XXFormsDynamicControl}
import org.orbeon.oxf.xforms.control.{XFormsComponentControl, XFormsControl, XFormsValueControl}
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.NodeConversions
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike


class DialogFormSettingsTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormBuilderSupport {

  private def buildHostDoc =
    NodeConversions.elemToOrbeonDom(
      <xh:html
        xml:lang="en"
        xmlns:xh="http://www.w3.org/1999/xhtml"
        xmlns:xf="http://www.w3.org/2002/xforms"
        xmlns:xs="http://www.w3.org/2001/XMLSchema"
        xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
        xmlns:xbl="http://www.w3.org/ns/xbl"
        xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
        xmlns:fb="http://orbeon.org/oxf/xml/form-builder"
        xmlns:frf="java:org.orbeon.oxf.fr.FormRunner">
        <xh:head>
          <xf:model
            id="fr-form-model"
            xxf:expose-xpath-types="true"
            xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary">

            <xf:var name="resources"         value="frf:resourcesInstanceRootOpt(instance('fb-form-instance'))"/>
            <xf:var name="current-resources" value="$resources/resource[1]"/>

            <xf:instance id="fb-form-instance" xxf:index="id">
              <xh:html>
                <xh:head>
                  <xf:model id="fr-form-model">
                    <xf:instance id="fr-form-instance">
                      <form>
                        <section-1>
                          <control-1/>
                        </section-1>
                      </form>
                    </xf:instance>
                    <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                      <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                        <xf:bind id="control-1-bind" name="control-1" ref="control-1"/>
                      </xf:bind>
                    </xf:bind>
                    <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                      <metadata>
                        <application-name>acme</application-name>
                        <form-name>claim</form-name>
                        <title xml:lang="en">Claim Form</title>
                        <description xml:lang="en">Initial description</description>
                        <xbl>
                          <fr:number decimal-separator="," digits-after-decimal="2"/>
                          <fr:toc position="left"/>
                        </xbl>
                        <pdf-header-footer>
                          <pages>
                            <all>
                              <footer>
                                <center>
                                  <template lang="_">Page</template>
                                </center>
                              </footer>
                            </all>
                          </pages>
                        </pdf-header-footer>
                      </metadata>
                    </xf:instance>
                    <xf:instance id="fr-form-resources" xxf:readonly="false">
                      <resources>
                        <resource xml:lang="en">
                          <section-1><label>Section 1</label></section-1>
                          <control-1><label>Control 1</label><hint/></control-1>
                        </resource>
                      </resources>
                    </xf:instance>
                  </xf:model>
                </xh:head>
                <xh:body>
                  <fr:view>
                    <fr:body>
                      <fr:section id="section-1-section" bind="section-1-bind">
                        <xf:label ref="$form-resources/section-1/label"/>
                        <fr:grid id="grid-1-grid">
                          <fr:c x="1" y="1" w="12">
                            <xf:input id="control-1-control" bind="control-1-bind" class="fr-summary fr-search">
                              <xf:label ref="$form-resources/control-1/label"/>
                              <xf:hint ref="$form-resources/control-1/hint"/>
                            </xf:input>
                          </fr:c>
                        </fr:grid>
                      </fr:section>
                    </fr:body>
                  </fr:view>
                </xh:body>
              </xh:html>
            </xf:instance>

            <xf:instance id="fb-permissions">
              <permissions has-roles="false"/>
            </xf:instance>

            <xf:instance id="fb-user-agent-instance">
              <_>
                <is-supported-browser>true</is-supported-browser>
                <browser-name>Chrome</browser-name>
              </_>
            </xf:instance>

            <xf:instance id="fb-components-instance">
              <components>
                <xbl:xbl>
                  <xbl:binding id="fr-number" element="fr|number">
                    <fb:metadata>
                      <fb:display-name lang="en">Number</fb:display-name>
                      <fb:templates>
                        <fb:view>
                          <fr:number id="" ref="" xmlns="">
                            <xf:label ref=""/>
                            <xf:hint ref=""/>
                            <xf:help ref=""/>
                            <xf:alert ref=""/>
                          </fr:number>
                        </fb:view>
                      </fb:templates>
                      <fb:control-details>
                        <xf:model>
                          <xf:bind ref="@decimal-separator"/>
                          <xf:bind ref="@digits-after-decimal"/>
                        </xf:model>
                        <fr:grid>
                          <xh:tr>
                            <xh:td>
                              <xf:input ref="@decimal-separator" id="fb-number-decimal-sep-input">
                                <xf:label>Decimal Separator</xf:label>
                              </xf:input>
                            </xh:td>
                          </xh:tr>
                        </fr:grid>
                      </fb:control-details>
                    </fb:metadata>
                  </xbl:binding>
                  <xbl:binding id="fr-currency" element="fr|currency">
                    <fb:metadata>
                      <fb:display-name lang="en">Currency</fb:display-name>
                      <fb:templates>
                        <fb:view>
                          <fr:currency id="" ref="" prefix="" xmlns="">
                            <xf:label ref=""/>
                            <xf:hint ref=""/>
                            <xf:help ref=""/>
                            <xf:alert ref=""/>
                          </fr:currency>
                        </fb:view>
                      </fb:templates>
                      <fb:control-details>
                        <xf:model>
                          <xf:bind ref="@prefix"/>
                        </xf:model>
                        <fr:grid>
                          <xh:tr>
                            <xh:td>
                              <xf:input ref="@prefix" id="fb-currency-prefix-input">
                                <xf:label>Prefix</xf:label>
                              </xf:input>
                            </xh:td>
                          </xh:tr>
                        </fr:grid>
                      </fb:control-details>
                    </fb:metadata>
                  </xbl:binding>
                </xbl:xbl>
              </components>
            </xf:instance>

            <xf:instance id="saved-result" xxf:exclude-result-prefixes="#all">
              <saved>
                <app/>
                <form/>
                <title/>
                <xbl/>
                <pdf/>
              </saved>
            </xf:instance>

            <xf:instance id="fr-parameters-instance">
              <parameters>
                <app>orbeon</app>
                <form>builder</form>
                <form-version>1</form-version>
                <document>test-doc</document>
                <mode>edit</mode>
              </parameters>
            </xf:instance>

            <xf:instance id="fr-language-instance"><language>en</language></xf:instance>
            <xf:instance id="fr-languages-instance">
              <languages>
                <language code="en" native-name="English"/>
              </languages>
            </xf:instance>

            <xf:instance id="fr-form-resources" src="oxf:/forms/orbeon/builder/form/resources.xml"
                         xxf:readonly="true" xxf:cache="true" xxf:xinclude="true"/>
            <xf:instance id="fr-fr-resources" src="oxf:/apps/fr/i18n/resources.xml"
                         xxf:readonly="true" xxf:cache="true" xxf:xinclude="true"/>
          </xf:model>
          <xf:model id="fr-resources-model">
            <xf:var name="fr-form-resources" value="xxf:instance('fr-form-resources')/resource[@xml:lang = 'en']"/>
            <xf:var name="lang"              value="$fr-form-resources/@xml:lang"/>
          </xf:model>
        </xh:head>
        <xh:body>
          <fb:dialog-form-settings
            id="dialog-form-settings"
            resources-ref="instance('fr-form-resources')/resource[@xml:lang = 'en']"
            fr-resources-ref="instance('fr-fr-resources')/resource[@xml:lang = 'en']"
            body-ref="instance('fb-form-instance')/xh:body/fr:view/fr:body">
            <xf:action event="fb-update-metadata">
              <xf:setvalue ref="instance('saved-result')/app"   value="event('app')"/>
              <xf:setvalue ref="instance('saved-result')/form"  value="event('form')"/>
              <xf:setvalue ref="instance('saved-result')/title" value="string(event('title')[1])"/>
              <xf:delete ref="instance('saved-result')/xbl/* | instance('saved-result')/pdf/*"/>
              <xf:insert context="instance('saved-result')/xbl" origin="event('control-settings-elems')"/>
              <xf:insert context="instance('saved-result')/pdf" origin="event('pdf-header-footer')"/>
            </xf:action>
          </fb:dialog-form-settings>
        </xh:body>
      </xh:html>
    )

  describe("<fb:dialog-form-settings> lazy tab mounting and deferred initialization") {

    it("mounts only General Settings on open, skips dynamic subforms and PDF editor, and preserves unvisited settings on Apply") {
      withTestExternalContext { implicit ec =>
        val doc = setupDocument(buildHostDoc)
        withActionAndDoc(doc) {
          def findByStaticId(staticId: String): Option[XFormsControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .find(c => c.isRelevant && c.staticControl.staticId == staticId)

          def relevantDynamicControls: List[XXFormsDynamicControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .collect { case d: XXFormsDynamicControl if d.isRelevant => d }
              .toList

          val beforeOpenCount = doc.liveControlCount

          val metadataRoot      = (instance("fb-form-instance").get.rootElement / "*:head" / "*:model" / "*:instance").find(_.id == "fr-form-metadata").get / "metadata"
          val xblNode           = (metadataRoot / "xbl").head
          val pdfNode           = (metadataRoot / "pdf-header-footer").head
          val titleNodes        = (metadataRoot / "title").toList
          val descNodes         = (metadataRoot / "description").toList
          val componentBindings = (instance("fb-components-instance").get.rootElement / "*:xbl" / "*:binding").toList

          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-form-settings",
              properties  = Map(
                "lang"               -> Some("en"),
                "mode"               -> Some("form-settings"),
                "app"                -> Some(""),
                "form"               -> Some(""),
                "title"              -> Some(titleNodes),
                "description"        -> Some(descNodes),
                "avail-langs"        -> Some("en"),
                "xbl"                -> Some(xblNode),
                "pdf-header-footer"  -> Some(pdfNode),
                "component-bindings" -> Some(componentBindings)
              )
            )
          }

          val afterOpenCount = doc.liveControlCount
          val addedControls  = afterOpenCount - beforeOpenCount

          // General Settings is mounted, while Control Settings, PDF Options, Summary, and About remain unmounted
          assert(findByStaticId("fb-general-settings-grid").isDefined)
          assert(findByStaticId("fb-control-settings-tabbable").isEmpty)
          assert(findByStaticId("fb-pdf-header-footer-editor").isEmpty)
          assert(findByStaticId("fb-summary-fields-repeat").isEmpty)
          assert(relevantDynamicControls.isEmpty)
          assert(addedControls < 250, s"Expected < 250 newly created controls on lazy Form Settings open, got $addedControls")

          // Edit app/form/title on General Settings and click Apply without ever mounting Control Settings or PDF Options
          setControlValueWithEventSearchNested(findByStaticId("fb-app-name-input").get.effectiveId, "acme")
          setControlValueWithEventSearchNested(findByStaticId("fb-form-name-input").get.effectiveId, "claim")
          setControlValueWithEventSearchNested(findByStaticId("fb-title-input").get.effectiveId, "Updated Claim Form")

          activateControlWithEvent(findByStaticId("fb-continue-button").get.effectiveId)

          val dialogCtrl = doc.controls.getCurrentControlTree.findControl("dialog-form-settings≡dialog").get.asInstanceOf[XXFormsDialogControl]
          assert(! dialogCtrl.isDialogVisible)

          val saved = instance("saved-result").get.rootElement
          assert((saved / "app").stringValue == "acme")
          assert((saved / "form").stringValue == "claim")
          assert((saved / "title").stringValue == "Updated Claim Form")

          // Existing <fr:number> control settings (excluding <fr:toc>) and <pdf-header-footer> are preserved untouched
          val savedXblChildren = (saved / "xbl" / *).toList
          assert(savedXblChildren.map(_.localname) == List("number"))
          assert(savedXblChildren.head.attValue("decimal-separator") == ",")
          assert(savedXblChildren.head.attValue("digits-after-decimal") == "2")
          assert((saved / "pdf" / "pdf-header-footer").nonEmpty)
        }
      }
    }

    it("mounts only one repeated <xxf:dynamic> when Control Settings opens, mounts additional control tabs on demand, and initializes PDF Options lazily") {
      withTestExternalContext { implicit ec =>
        val doc = setupDocument(buildHostDoc)
        withActionAndDoc(doc) {
          def findByStaticId(staticId: String): Option[XFormsControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .find(c => c.isRelevant && c.staticControl.staticId == staticId)

          def relevantDynamicControls: List[XXFormsDynamicControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .collect { case d: XXFormsDynamicControl if d.isRelevant => d }
              .toList

          val metadataRoot      = (instance("fb-form-instance").get.rootElement / "*:head" / "*:model" / "*:instance").find(_.id == "fr-form-metadata").get / "metadata"
          val xblNode           = (metadataRoot / "xbl").head
          val pdfNode           = (metadataRoot / "pdf-header-footer").head
          val titleNodes        = (metadataRoot / "title").toList
          val componentBindings = (instance("fb-components-instance").get.rootElement / "*:xbl" / "*:binding").toList

          // 1. Open directly on Summary tab (`initial-tab = 'summary'`)
          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-form-settings",
              properties  = Map(
                "lang"               -> Some("en"),
                "mode"               -> Some("form-settings"),
                "initial-tab"        -> Some("summary"),
                "app"                -> Some(""),
                "form"               -> Some(""),
                "title"              -> Some(titleNodes),
                "avail-langs"        -> Some("en"),
                "xbl"                -> Some(xblNode),
                "pdf-header-footer"  -> Some(pdfNode),
                "component-bindings" -> Some(componentBindings)
              )
            )
          }

          assert(findByStaticId("fb-summary-fields-repeat").isDefined)
          assert(findByStaticId("fb-general-settings-grid").isEmpty)
          assert(relevantDynamicControls.isEmpty)

          val fbTabbable = findByStaticId("fb-tabbable").get

          // 2. Mount Control Settings (`fb-control-settings-tab`): mounts `<fr:control-settings-editor>` in list view with 0 `<xxf:dynamic>` controls
          doc.withOutermostActionHandler {
            dispatch(
              name        = "fr-tabbable-mount-tab",
              effectiveId = fbTabbable.effectiveId,
              properties  = Map("tab-id" -> Some("fb-control-settings-tab"))
            )
          }

          assert(relevantDynamicControls.isEmpty)
          val controlSettingsEditor = findByStaticId("fb-control-settings-editor").get.asInstanceOf[XFormsComponentControl]
          val pickerComp            = findByStaticId("add-control-settings-select").get.asInstanceOf[XFormsComponentControl]
          val pickerSelect1         = ControlsIterator(pickerComp, includeSelf = false).collectFirst { case s: XFormsSelect1Control if s.isRelevant => s }.get
          val pickerItemValues      = pickerSelect1.getItemset(org.orbeon.oxf.xforms.event.EventCollector.Throw).allItemsIterator.collect { case v: org.orbeon.oxf.xforms.itemset.Item.ValueNode => v.externalValue(encode = false) }.filter(_.nonEmpty).toList
          assert(pickerItemValues == List("fr:currency"))
          val dataItemsetAvt = ControlsIterator(pickerComp, includeSelf = false).collectFirst {
            case a: org.orbeon.oxf.xforms.control.controls.XXFormsAttributeControl
              if a.isRelevant && a.staticControl.asInstanceOf[org.orbeon.oxf.xforms.analysis.controls.AttributeControl].attributeName == "data-itemset" =>
              a.getValue(org.orbeon.oxf.xforms.event.EventCollector.Throw)
          }
          assert(dataItemsetAvt.exists(_.contains("Currency")), s"Unexpected data-itemset: $dataItemsetAvt")

          // 3. Configure `fr:currency` inline via `<fr:control-settings-editor>`, set prefix to "CHF", and apply
          val editorState = controlSettingsEditor.nestedContainerOpt.get.findInstance("state").get.rootElement
          org.orbeon.oxf.xforms.action.XFormsAPI.setvalue(editorState / "selection", "fr:currency")
          doc.synchronizeAndRefresh()
          activateControlWithEvent(findByStaticId("configure-control-settings-button").get.effectiveId)

          assert(relevantDynamicControls.size == 1)
          val currencyPrefixInput = findByStaticId("fb-currency-prefix-input").get.asInstanceOf[XFormsValueControl]
          setControlValueWithEventSearchNested(currencyPrefixInput.effectiveId, "CHF")
          activateControlWithEvent(findByStaticId("confirm-control-settings-editor-button").get.effectiveId)
          assert(relevantDynamicControls.isEmpty)

          val dialogSettingsComp = doc.controls.getCurrentControlTree.findControl("dialog-form-settings").get.asInstanceOf[XFormsComponentControl]

          // 4. Mount PDF Options (`fb-pdf-options-tab`): populates `controls-label-value-itemset` and mounts `fb-pdf-header-footer-editor`
          doc.withOutermostActionHandler {
            dispatch(
              name        = "fr-tabbable-mount-tab",
              effectiveId = fbTabbable.effectiveId,
              properties  = Map("tab-id" -> Some("fb-pdf-options-tab"))
            )
          }

          val pdfEditor = findByStaticId("fb-pdf-header-footer-editor").get.asInstanceOf[XFormsComponentControl]
          val itemsetRoot: NodeInfo = dialogSettingsComp.nestedContainerOpt.get.findInstance("controls-label-value-itemset").get.rootElement
          assert((itemsetRoot / "item").exists(_.attValue("value") == "control-1"))
          val pdfStateRoot: NodeInfo = pdfEditor.nestedContainerOpt.get.findInstance("state").get.rootElement
          assert(pdfStateRoot.attValue("initialized") == "true")

          // 5. Apply and verify both initial `<fr:number>` and newly edited `<fr:currency prefix="CHF"/>` are saved
          activateControlWithEvent(findByStaticId("fb-continue-button").get.effectiveId)

          val savedXbl = (instance("saved-result").get.rootElement / "xbl" / *).toList
          val savedNumber   = savedXbl.find(_.localname == "number").get
          val savedCurrency = savedXbl.find(_.localname == "currency").get
          assert(savedNumber.attValue("decimal-separator") == ",")
          assert(savedCurrency.attValue("prefix") == "CHF")
        }
      }
    }

    it("mounts Templates tab initially in new mode and mounts General Settings synchronously when navigating forward") {
      org.orbeon.oxf.test.DynamicTestPropertyProvider.withOverrides(
        "oxf.fb.new-form.wizard-steps" -> ("string", "templates general-settings")
      ) {
        withTestExternalContext { implicit ec =>
          val doc = setupDocument(buildHostDoc)
          withActionAndDoc(doc) {
            def findByStaticId(staticId: String): Option[XFormsControl] =
              ControlsIterator(doc.controls.getCurrentControlTree)
                .find(c => c.isRelevant && c.staticControl.staticId == staticId)

            doc.withOutermostActionHandler {
              dispatch(
                name        = "fb-show-dialog",
                effectiveId = "dialog-form-settings",
                properties  = Map(
                  "lang" -> Some("en"),
                  "mode" -> Some("new"),
                  "app"  -> Some(""),
                  "form" -> Some("")
                )
              )
            }

            assert(findByStaticId("fb-template-cards-container").isDefined)
            assert(findByStaticId("fb-general-settings-grid").isEmpty)

            val detailsBtn = findByStaticId("fb-form-details-button").get
            activateControlWithEvent(detailsBtn.effectiveId)
            assert(findByStaticId("fb-general-settings-grid").isDefined)

            val backBtn = findByStaticId("fb-back-button").get
            activateControlWithEvent(backBtn.effectiveId)
            assert(findByStaticId("fb-template-cards-container").isDefined)
          }
        }
      }
    }

    it("populates the control settings picker when starting with an empty form and real toolbox bindings") {
      withTestExternalContext { implicit ec =>
        val doc = setupDocument(buildHostDoc)
        withActionAndDoc(doc) {
          def findByStaticId(staticId: String): Option[XFormsControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .find(c => c.isRelevant && c.staticControl.staticId == staticId)

          val rm = org.orbeon.oxf.resources.ResourceManagerWrapper.instance
          val realBindings =
            List("/xbl/orbeon/number/number.xbl", "/xbl/orbeon/currency/currency.xbl").flatMap { key =>
              val xblDoc = rm.getContentAsOrbeonDom(key, org.orbeon.oxf.xml.ParserConfiguration.XIncludeOnly, false)
              xblDoc.getRootElement.elements(org.orbeon.xforms.XFormsNames.XBL_BINDING_QNAME).map { b =>
                val copy = b.createCopy
                // Strip xbl:template/resources/handlers/implementation just like `toolbox.xsl`
                List("resources", "handlers", "implementation", "template").foreach { name =>
                  copy.elements.filter(_.getName == name).foreach(_.detach())
                }
                org.orbeon.oxf.util.StaticXPath.orbeonDomToTinyTree(org.orbeon.dom.Document(copy)).rootElement
              }
            }

          doc.withOutermostActionHandler {
            dispatch(
              name        = "xxforms-dialog-open",
              effectiveId = "dialog-form-settings",
              properties  = Map(
                "lang"               -> Some("en"),
                "mode"               -> Some("form-settings"),
                "app"                -> Some("acme"),
                "form"               -> Some("empty-form"),
                "avail-langs"        -> Some("en"),
                "component-bindings" -> Some(realBindings)
              )
            )
          }

          val fbTabbable = findByStaticId("fb-tabbable").get
          doc.withOutermostActionHandler {
            dispatch(
              name        = "fr-tabbable-mount-tab",
              effectiveId = fbTabbable.effectiveId,
              properties  = Map("tab-id" -> Some("fb-control-settings-tab"))
            )
          }

          val pickerComp       = findByStaticId("add-control-settings-select").get.asInstanceOf[XFormsComponentControl]
          val pickerSelect1    = ControlsIterator(pickerComp, includeSelf = false).collectFirst { case s: XFormsSelect1Control if s.isRelevant => s }.get
          val pickerItemValues = pickerSelect1.getItemset(org.orbeon.oxf.xforms.event.EventCollector.Throw).allItemsIterator.collect { case v: org.orbeon.oxf.xforms.itemset.Item.ValueNode => v.externalValue(encode = false) }.filter(_.nonEmpty).toList
          assert(pickerItemValues.contains("fr:number"), s"Expected fr:number in $pickerItemValues")
          assert(pickerItemValues.contains("fr:currency"), s"Expected fr:currency in $pickerItemValues")
          val dataItemsetAvt = ControlsIterator(pickerComp, includeSelf = false).collectFirst {
            case a: org.orbeon.oxf.xforms.control.controls.XXFormsAttributeControl
              if a.isRelevant && a.staticControl.asInstanceOf[org.orbeon.oxf.xforms.analysis.controls.AttributeControl].attributeName == "data-itemset" =>
              a.getValue(org.orbeon.oxf.xforms.event.EventCollector.Throw)
          }
          assert(dataItemsetAvt.exists(s => s.contains("Number") && s.contains("Currency")), s"Unexpected data-itemset: $dataItemsetAvt")
        }
      }
    }

    it("hides the optional app/form callout when opening Form Settings with an existing app and form name") {
      withTestExternalContext { implicit ec =>
        val doc = setupDocument(buildHostDoc)
        withActionAndDoc(doc) {
          def findByStaticId(staticId: String): Option[XFormsControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .find(c => c.isRelevant && c.staticControl.staticId == staticId)

          def openDialog(mode: String, app: String, form: String): Unit =
            doc.withOutermostActionHandler {
              dispatch(
                name        = "fb-show-dialog",
                effectiveId = "dialog-form-settings",
                properties  = Map(
                  "lang"        -> Some("en"),
                  "mode"        -> Some(mode),
                  "app"         -> Some(app),
                  "form"        -> Some(form),
                  "avail-langs" -> Some("en")
                )
              )
            }

          // Existing app and form name in form-settings mode: hide the optional info callout
          openDialog(mode = "form-settings", app = "acme", form = "claim")
          assert(findByStaticId("fb-app-form-callout").isEmpty)

          // Missing form name in form-settings mode: show the optional info callout
          openDialog(mode = "form-settings", app = "acme", form = "")
          assert(findByStaticId("fb-app-form-callout").isDefined)

          // Typing a form name does not shift the layout by hiding the callout mid-edit
          setControlValueWithEventSearchNested(findByStaticId("fb-form-name-input").get.effectiveId, "claim")
          assert(findByStaticId("fb-app-form-callout").isDefined)

          // Required app-form mode: always show the required error callout even if app/form are non-blank
          openDialog(mode = "app-form", app = "acme", form = "claim")
          assert(findByStaticId("fb-app-form-callout").isDefined)
        }
      }
    }
  }
}
