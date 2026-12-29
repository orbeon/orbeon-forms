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
import org.orbeon.oxf.xforms.action.XFormsAPI.setvalue
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.control.controls.{XFormsSelect1Control, XXFormsDialogControl}
import org.orbeon.oxf.xforms.control.{XFormsComponentControl, XFormsControl, XFormsSingleNodeControl, XFormsValueControl}
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.NodeConversions
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike


class DialogControlSettingsTest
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

            <xf:instance id="fb-form-instance" xxf:index="id"><_/></xf:instance>

            <xf:instance id="fr-form-instance">
              <xh:html>
                <xh:head>
                  <xh:title>Claim Form</xh:title>
                  <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
                    <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all">
                      <form>
                        <section-1>
                          <control-1/>
                          <control-2/>
                          <multi-docs/>
                        </section-1>
                      </form>
                    </xf:instance>
                    <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                      <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                        <xf:bind
                          id="control-1-bind"
                          name="control-1"
                          ref="control-1"
                          required="true()"
                          relevant="$control-2 != 'hide'"
                          calculate="concat('Org: ', $control-2)"
                          xxf:whitespace="trim">
                          <xf:constraint id="constraint-1-validation" value="string-length(.) ge 2" level="error"/>
                        </xf:bind>
                        <xf:bind id="control-2-bind" name="control-2" ref="control-2"/>
                        <xf:bind id="multi-docs-bind" name="multi-docs" ref="multi-docs"/>
                      </xf:bind>
                    </xf:bind>
                    <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                      <metadata>
                        <application-name>acme</application-name>
                        <form-name>claim</form-name>
                        <title xml:lang="en">Claim Form</title>
                        <description xml:lang="en"/>
                      </metadata>
                    </xf:instance>
                    <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
                      <attachments/>
                    </xf:instance>
                    <xf:instance id="fr-form-resources" xxf:readonly="false" xxf:exclude-result-prefixes="#all">
                      <resources>
                        <resource xml:lang="en">
                          <section-1><label>Section 1</label></section-1>
                          <control-1>
                            <label>Organization name</label>
                            <hint>Enter the legal name</hint>
                            <help>Official registered name</help>
                            <alert validation="constraint-1-validation">At least 2 characters</alert>
                            <alert>Invalid value</alert>
                          </control-1>
                          <control-2>
                            <label>Department</label>
                            <hint/>
                          </control-2>
                          <multi-docs>
                            <label>Multiple Documents</label>
                            <hint/>
                          </multi-docs>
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
                          <fr:c x="1" y="1" w="6">
                            <xf:input id="control-1-control" bind="control-1-bind">
                              <fr:index>
                                <fr:summary-show/>
                              </fr:index>
                              <xf:label ref="$form-resources/control-1/label"/>
                              <xf:hint ref="$form-resources/control-1/hint"/>
                              <xf:help ref="$form-resources/control-1/help"/>
                              <xf:alert ref="$form-resources/control-1/alert[1]" validation="constraint-1-validation"/>
                              <xf:alert ref="$form-resources/control-1/alert[2]"/>
                            </xf:input>
                          </fr:c>
                          <fr:c x="7" y="1" w="6">
                            <xf:input id="control-2-control" bind="control-2-bind">
                              <xf:label ref="$form-resources/control-2/label"/>
                              <xf:hint ref="$form-resources/control-2/hint"/>
                            </xf:input>
                          </fr:c>
                          <fr:c x="1" y="2" w="12">
                            <fr:attachment id="multi-docs-control" bind="multi-docs-bind" multiple="true" class="fr-attachment">
                              <xf:label ref="$form-resources/multi-docs/label"/>
                              <xf:hint ref="$form-resources/multi-docs/hint"/>
                            </fr:attachment>
                          </fr:c>
                        </fr:grid>
                      </fr:section>
                    </fr:body>
                  </fr:view>
                </xh:body>
              </xh:html>
            </xf:instance>

            <xf:instance id="fr-form-resources" src="oxf:/forms/orbeon/builder/form/resources.xml"
                         xxf:readonly="true" xxf:cache="true" xxf:xinclude="true"/>
            <xf:instance id="fr-fr-resources" src="oxf:/apps/fr/i18n/resources.xml"
                         xxf:readonly="true" xxf:cache="true" xxf:xinclude="true"/>

            <xf:var name="model"             value="instance('fb-form-instance')/xh:head/xf:model[@id = 'fr-form-model']"/>
            <xf:var name="metadata-instance" value="frf:metadataInstanceRootOpt(instance('fb-form-instance'))"/>
            <xf:var name="resources"         value="frf:resourcesInstanceRootOpt(instance('fb-form-instance'))"/>
            <xf:var name="current-resources" value="$resources/resource[1]"/>

            <xf:instance id="fb-variables">
              <variables>
                <selected-cell/>
                <starting-cell/>
              </variables>
            </xf:instance>
            <xf:var name="variables"     value="instance('fb-variables')"/>
            <xf:var name="selected-cell" value="$variables/selected-cell"/>
            <xf:var name="starting-cell" value="$variables/starting-cell"/>

            <xf:instance id="fb-undo-instance">
              <_>
                <undos/>
                <redos/>
                <undo-trigger/>
                <redo-trigger/>
              </_>
            </xf:instance>
            <xf:var name="undo" value="instance('fb-undo-instance')"/>

            <xf:instance id="fb-toolbar-instance">
              <toolbar visible="true" show-cell-badges="true" outline-visible="true" toolbox-tab="controls"/>
            </xf:instance>
            <xf:var name="toolbar" value="instance('fb-toolbar-instance')"/>

            <xf:instance id="fb-permissions">
              <permissions has-roles="false"/>
            </xf:instance>

            <xf:instance id="fb-user-agent-instance">
              <_>
                <is-supported-browser>true</is-supported-browser>
                <browser-name>Chrome</browser-name>
              </_>
            </xf:instance>

            <xf:instance id="pdf-field-names-instance">
              <fields/>
            </xf:instance>

            <xf:var
              name="components-doc"
              value="xxf:call-xpl('oxf:/org/orbeon/oxf/fb/simple-toolbox.xpl', (), (), 'data')"/>

            <xf:var
              name="component-bindings"
              value="$components-doc//xbl:binding"/>

            <xf:action event="xforms-model-construct-done">
              <xf:var name="temp" value="xxf:create-document()"/>

              <xf:insert
                context="$temp"
                origin="
                  xxf:call-xpl(
                    'oxf:/forms/orbeon/builder/form/annotate.xpl',
                    ('data', 'bindings', 'is-readonly-mode'),
                    (
                      xxf:call-xpl(
                        'oxf:/forms/orbeon/builder/form/add-template-bindings.xpl',
                        ('data', 'bindings', 'for-form-builder'),
                        (
                          instance('fr-form-instance'),
                          $components-doc,
                          xf:element('for-form-builder', 'false')
                        ),
                        'data'
                      ),
                      $components-doc,
                      xf:element('_', '')
                    ),
                    'data'
                  )"/>

              <xf:action type="xpath" xmlns:fbf="java:org.orbeon.oxf.fb.FormBuilderXPathApi">
                fbf:initializeGrids($temp),
                fbf:updateSectionTemplateContentHolders($temp),
                fbf:removeUnneededNamespaceDeclarationsFromForm($temp)
              </xf:action>

              <xf:insert ref="instance('fb-form-instance')" origin="$temp"/>
            </xf:action>
          </xf:model>
          <xf:model id="fb-toolbox-model">
            <xf:instance id="fb-components-instance">
              <components/>
            </xf:instance>
          </xf:model>
          <xf:model id="fr-resources-model">
            <xf:var name="fr-form-resources" value="xxf:instance('fr-form-resources')/resource[@xml:lang = 'en']"/>
            <xf:var name="fr-fr-resources"   value="xxf:instance('fr-fr-resources')/resource[@xml:lang = 'en']"/>
            <xf:var name="lang"              value="$fr-form-resources/@xml:lang"/>
          </xf:model>
          <xf:model id="fr-persistence-model">
            <xf:instance id="fr-persistence-instance">
              <save xmlns="">
                <message/>
              </save>
            </xf:instance>
          </xf:model>
          <xf:model id="fr-parameters-model">
            <xf:instance id="fr-parameters-instance">
              <request xmlns="">
                <app>orbeon</app>
                <form>builder</form>
                <form-version>1</form-version>
                <document>test-doc</document>
                <mode>edit</mode>
              </request>
            </xf:instance>
          </xf:model>
        </xh:head>
        <xh:body>
          <fb:dialog-control-settings
            id="dialog-control-settings"
            ref="instance('fb-form-instance')"
            resources-ref="instance('fr-form-resources')/resource[@xml:lang = 'en']"/>
        </xh:body>
      </xh:html>
    )

  describe("<fb:dialog-control-settings> lazy tab mounting, fast state reset, and deferred initialization") {

    it("mounts only Basic Settings on default open, keeps modified flags clean, resets cleanly on reopen, and preserves unvisited settings on Apply") {
      withTestExternalContext { implicit ec =>
        val doc = setupDocument(buildHostDoc)
        withActionAndDoc(doc) {
          def findByStaticId(staticId: String): Option[XFormsControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .find(c => c.isRelevant && c.staticControl.staticId == staticId)

          def findRelevantParametersEditors: List[XFormsControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .filter(c => c.isRelevant && c.localName == "parameters-editor")
              .toList

          def dialogComp: XFormsComponentControl =
            doc.controls.getCurrentControlTree.findControl("dialog-control-settings").get.asInstanceOf[XFormsComponentControl]

          def dialogInstanceRoot(instanceId: String): NodeInfo =
            dialogComp.nestedContainerOpt.get.findInstance(instanceId).get.rootElement

          def dialogCtrl: XXFormsDialogControl =
            doc.controls.getCurrentControlTree.findControl("dialog-control-settings≡dialog").get.asInstanceOf[XXFormsDialogControl]

          val beforeOpenCount = doc.liveControlCount

          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-control-settings",
              properties  = Map("control-id" -> Some("control-1-control"))
            )
          }

          val addedControls = doc.liveControlCount - beforeOpenCount
          assert(dialogCtrl.isDialogVisible)

          // Basic Settings is mounted, while Validations, Formulas, Label/Hint/Help, and Advanced remain unmounted
          assert(findByStaticId("fb-base-tab-grid").isDefined)
          assert(findByStaticId("control-name-input").isDefined)
          assert(findByStaticId("fb-required-control").isDefined)
          assert(findByStaticId("validations-grid").isEmpty)
          assert(findByStaticId("fb-calculate-control").isEmpty)
          assert(findByStaticId("fb-relevant-control").isEmpty)
          assert(findRelevantParametersEditors.isEmpty)
          assert(findByStaticId("items-to-show-repeat").isEmpty)
          assert(addedControls < 250, s"Expected < 250 newly created controls on lazy Control Settings open, got $addedControls")

          // `modified` flags remain false after opening without edits, and Advanced tab lookups are deferred
          val modifiedAfterOpen = dialogInstanceRoot("modified")
          assert(modifiedAfterOpen.attValue("i") == "false")
          assert(modifiedAfterOpen.attValue("dynamic") == "false")
          assert(dialogInstanceRoot("summary-position").attValue("initialized") == "false")
          assert(dialogInstanceRoot("processes").attValue("initialized") == "false")

          // Close and reopen on `control-2-control` to exercise fast dynamic-subtree deletion on `$i`
          activateControlWithEvent(findByStaticId("cancel-button").get.effectiveId)
          assert(! dialogCtrl.isDialogVisible)

          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-control-settings",
              properties  = Map("control-id" -> Some("control-2-control"))
            )
          }
          assert(findByStaticId("control-name-input").get.asInstanceOf[XFormsValueControl].getValue(EventCollector.Throw) == "control-2")
          assert(dialogInstanceRoot("modified").attValue("i") == "false")

          // Close and reopen on `control-1-control`, rename to `org-name` on Basic Settings, and click Apply
          activateControlWithEvent(findByStaticId("cancel-button").get.effectiveId)
          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-control-settings",
              properties  = Map("control-id" -> Some("control-1-control"))
            )
          }

          setControlValueWithEventSearchNested(findByStaticId("control-name-input").get.effectiveId, "org-name")
          assert(dialogInstanceRoot("modified").attValue("i") == "true")

          activateControlWithEvent(findByStaticId("save-button").get.effectiveId)
          assert(! dialogCtrl.isDialogVisible)

          // Verify `org-name` was renamed and all unvisited settings (validations, formulas, LHHT, summary index) were preserved
          val fbFormRoot  = instance("fb-form-instance").get.rootElement
          val orgBind     = (fbFormRoot descendant "*:bind").find(_.id == "org-name-bind").get
          assert(orgBind.attValue("required") == "true()")
          assert(orgBind.attValue("relevant") == "$control-2 != 'hide'")
          assert(orgBind.attValue("calculate") == "concat('Org: ', $control-2)")
          assert(orgBind.attValue("*:whitespace") == "trim")
          assert((orgBind / "*:constraint").exists(_.attValue("value") == "string-length(.) ge 2"))

          val orgCtrlElem = (fbFormRoot descendant "*:input").find(_.id == "org-name-control").get
          assert((orgCtrlElem / "*:index" / "*:summary-show").nonEmpty)

          val enResources = ((fbFormRoot / "*:head" / "*:model" / "*:instance").find(_.id == "fr-form-resources").get / "resources" / "resource").head
          val orgRes      = (enResources / "org-name").head
          assert((orgRes / "label").stringValue == "Organization name")
          assert((orgRes / "hint").stringValue == "Enter the legal name")
          assert((orgRes / "help").stringValue == "Official registered name")
          assert((orgRes / "alert").exists(_.stringValue == "At least 2 characters"))
        }
      }
    }

    it("mounts Validations or Formulas tab immediately when opened via initial-tab and focus-formula shortcuts") {
      withTestExternalContext { implicit ec =>
        val doc = setupDocument(buildHostDoc)
        withActionAndDoc(doc) {
          def findByStaticId(staticId: String): Option[XFormsControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .find(c => c.isRelevant && c.staticControl.staticId == staticId)

          // 1. Validation badge shortcut (`initial-tab = '1'`)
          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-control-settings",
              properties  = Map(
                "control-id"  -> Some("control-1-control"),
                "initial-tab" -> Some("1")
              )
            )
          }

          assert(findByStaticId("validations-grid").isDefined)
          assert(findByStaticId("fb-base-tab-grid").isEmpty)
          assert(findByStaticId("fb-calculate-control").isEmpty)
          assert(findByStaticId("items-to-show-repeat").isEmpty)

          activateControlWithEvent(findByStaticId("cancel-button").get.effectiveId)

          // 2. Toolbar formula shortcut (`initial-tab = '2'`, `focus-formula = 'relevant'`)
          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-control-settings",
              properties  = Map(
                "control-id"    -> Some("control-1-control"),
                "initial-tab"   -> Some("2"),
                "focus-formula" -> Some("relevant")
              )
            )
          }

          assert(findByStaticId("fb-calculate-control").isDefined)
          assert(findByStaticId("fb-relevant-control").isDefined)
          assert(findByStaticId("fb-base-tab-grid").isEmpty)
          assert(findByStaticId("validations-grid").isEmpty)
          assert(findByStaticId("items-to-show-repeat").isEmpty)

          activateControlWithEvent(findByStaticId("cancel-button").get.effectiveId)
        }
      }
    }

    it("lazily initializes Label/Hint/Help and Advanced tab lookups on demand without dirtying modified state, and refreshes across Prev/Next") {
      withTestExternalContext { implicit ec =>
        val doc = setupDocument(buildHostDoc)
        withActionAndDoc(doc) {
          def findByStaticId(staticId: String): Option[XFormsControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .find(c => c.isRelevant && c.staticControl.staticId == staticId)

          def findRelevantParametersEditors: List[XFormsControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .filter(c => c.isRelevant && c.localName == "parameters-editor")
              .toList

          def dialogComp: XFormsComponentControl =
            doc.controls.getCurrentControlTree.findControl("dialog-control-settings").get.asInstanceOf[XFormsComponentControl]

          def dialogInstanceRoot(instanceId: String): NodeInfo =
            dialogComp.nestedContainerOpt.get.findInstance(instanceId).get.rootElement

          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-control-settings",
              properties  = Map("control-id" -> Some("control-1-control"))
            )
          }

          assert(dialogInstanceRoot("summary-position").attValue("initialized") == "false")
          assert(dialogInstanceRoot("processes").attValue("initialized") == "false")
          assert(findRelevantParametersEditors.isEmpty)

          val fbTabbable = findByStaticId("fb-tabbable").get

          // Mount Tab 4 (`label-hint-help-tab`)
          doc.withOutermostActionHandler {
            dispatch(
              name        = "fr-tabbable-mount-tab",
              effectiveId = fbTabbable.effectiveId,
              properties  = Map("tab-id" -> Some("label-hint-help-tab"))
            )
          }
          assert(findRelevantParametersEditors.size == 3) // label, hint, help

          // Mount Tab 5 (`advanced-tab`)
          doc.withOutermostActionHandler {
            dispatch(
              name        = "fr-tabbable-mount-tab",
              effectiveId = fbTabbable.effectiveId,
              properties  = Map("tab-id" -> Some("advanced-tab"))
            )
          }

          assert(findByStaticId("items-to-show-repeat").isDefined)
          assert(findByStaticId("open-summary-order-button").isDefined)

          val summaryPos1 = dialogInstanceRoot("summary-position")
          assert(summaryPos1.attValue("initialized") == "true")
          assert(summaryPos1.attValue("initially-enabled") == "true")
          assert(summaryPos1.attValue("active-pos") == "1")
          assert(summaryPos1.attValue("other-count") == "0")
          assert(dialogInstanceRoot("processes").attValue("initialized") == "true")
          assert(dialogInstanceRoot("modified").attValue("i") == "false")

          // Navigate to `control-2-control` via Next button while `advanced-tab` remains mounted
          activateControlWithEvent(findByStaticId("next-button").get.effectiveId)

          val summaryPos2 = dialogInstanceRoot("summary-position")
          assert(summaryPos2.attValue("initialized") == "true")
          assert(summaryPos2.attValue("initially-enabled") == "false")
          assert(summaryPos2.attValue("new-pos") == "2")
          assert(summaryPos2.attValue("other-count") == "1")
          assert(dialogInstanceRoot("modified").attValue("i") == "false")

          // Closing and reopening the dialog resets `fr-tabbable-state` so previously visited tabs are lazy again
          activateControlWithEvent(findByStaticId("cancel-button").get.effectiveId)
          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-control-settings",
              properties  = Map("control-id" -> Some("control-1-control"))
            )
          }
          assert(findByStaticId("fb-base-tab-grid").isDefined)
          assert(findRelevantParametersEditors.isEmpty)
          assert(findByStaticId("items-to-show-repeat").isEmpty)
          assert(dialogInstanceRoot("summary-position").attValue("initialized") == "false")
        }
      }
    }

    it("blocks saving and mounts all tabs when an unmounted tab has an invalid bind") {
      withTestExternalContext { implicit ec =>
        val doc = setupDocument(buildHostDoc)
        withActionAndDoc(doc) {
          def findByStaticId(staticId: String): Option[XFormsControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .find(c => c.isRelevant && c.staticControl.staticId == staticId)

          def dialogComp: XFormsComponentControl =
            doc.controls.getCurrentControlTree.findControl("dialog-control-settings").get.asInstanceOf[XFormsComponentControl]

          def dialogInstanceRoot(instanceId: String): NodeInfo =
            dialogComp.nestedContainerOpt.get.findInstance(instanceId).get.rootElement

          def dialogCtrl: XXFormsDialogControl =
            doc.controls.getCurrentControlTree.findControl("dialog-control-settings≡dialog").get.asInstanceOf[XXFormsDialogControl]

          // Introduce an invalid XPath expression on `control-1-bind/@calculate` (which lives on unmounted `formulas-tab`)
          val fbFormRoot   = instance("fb-form-instance").get.rootElement
          val control1Bind = (fbFormRoot descendant "*:bind").find(_.id == "control-1-bind").get
          setvalue(control1Bind /@ "calculate", "1 +")

          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-control-settings",
              properties  = Map("control-id" -> Some("control-1-control"))
            )
          }

          assert(dialogCtrl.isDialogVisible)
          assert(findByStaticId("fb-calculate-control").isEmpty)

          // Attempting to click Apply (`save-button`) must NOT close or save; instead it mounts all tabs and flags `$i/@valid = 'false'`
          activateControlWithEvent(findByStaticId("save-button").get.effectiveId)

          assert(dialogCtrl.isDialogVisible)
          val calcCtrl = findByStaticId("fb-calculate-control").get.asInstanceOf[XFormsValueControl]
          assert(! calcCtrl.isValid)
          assert(dialogInstanceRoot("i").attValue("valid") == "false")

          val fbTabbableComp    = findByStaticId("fb-tabbable").get.asInstanceOf[XFormsComponentControl]
          val tabbableStateRoot = fbTabbableComp.nestedContainerOpt.get.findInstance("fr-tabbable-state").get.rootElement
          assert((tabbableStateRoot / "mount-all").stringValue == "true")
        }
      }
    }

    it("uses searchable dropdowns for control type conversion and forwards xforms-select on selection") {
      withTestExternalContext { implicit ec =>
        val doc = setupDocument(buildHostDoc)
        withActionAndDoc(doc) {
          def findByStaticId(staticId: String): Option[XFormsControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .find(c => c.isRelevant && c.staticControl.staticId == staticId)

          def dialogComp: XFormsComponentControl =
            doc.controls.getCurrentControlTree.findControl("dialog-control-settings").get.asInstanceOf[XFormsComponentControl]

          def dialogInstanceRoot(instanceId: String): NodeInfo =
            dialogComp.nestedContainerOpt.get.findInstance(instanceId).get.rootElement

          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-control-settings",
              properties  = Map("control-id" -> Some("control-1-control"))
            )
          }

          val compatCtrl = findByStaticId("fb-control-conversion-compatible").get.asInstanceOf[XFormsComponentControl]
          assert(compatCtrl.staticControl.commonBinding.bindingElemId.contains("fr-dropdown-select1-search"))
          assert(findByStaticId("fb-control-conversion-all").isEmpty)

          val compatInnerSelect =
            ControlsIterator(compatCtrl, includeSelf = false).collectFirst {
              case s: XFormsSelect1Control if s.staticControl.staticId == "select1" => s
            }.get
          val compatItemset = compatInnerSelect.getItemset(EventCollector.Throw)
          val compatItems   = compatItemset.allItemsWithValueIterator(reverse = false).map(_._1).toList
          assert(compatItems.nonEmpty)
          // `disable-placeholder="true"` must omit any empty placeholder item
          assert(compatItems.forall(_.value.left.exists(_.nonEmpty)))

          // Pick a different compatible conversion with a distinct element local name (e.g. textarea)
          val initialLocalName = (dialogInstanceRoot("i") / "control-local-name").stringValue
          val targetCompatConv =
            (dialogInstanceRoot("i") / "conversions" / "conversion")
              .find(c => c.attValue("compatible") == "true" && (c / "element" / *).headOption.exists(_.localname != initialLocalName))
              .get
          val targetCompatVal       = (targetCompatConv / "value").stringValue
          val targetCompatLocalName = (targetCompatConv / "element" / *).head.localname
          val targetCompatItem      = compatItems.find(_.value.left.exists(_ == targetCompatVal)).get

          setControlValueWithEventSearchNested(
            compatInnerSelect.effectiveId,
            targetCompatItem.externalValue(compatInnerSelect.mustEncodeValues)
          )

          assert((dialogInstanceRoot("i") / "conversions" /@ "selection").stringValue == targetCompatVal)
          assert((dialogInstanceRoot("i") / "control-local-name").stringValue == targetCompatLocalName)
          assert(dialogInstanceRoot("modified").attValue("i") == "true")

          // Toggle "Show all control types" so `fb-control-conversion-all` becomes relevant
          doc.withOutermostActionHandler {
            setvalue(dialogInstanceRoot("ui-state") / "show-all-conversions", "true")
          }

          assert(findByStaticId("fb-control-conversion-compatible").isEmpty)
          val allCtrl = findByStaticId("fb-control-conversion-all").get.asInstanceOf[XFormsComponentControl]
          assert(allCtrl.staticControl.commonBinding.bindingElemId.contains("fr-dropdown-select1-search"))

          val allInnerSelect =
            ControlsIterator(allCtrl, includeSelf = false).collectFirst {
              case s: XFormsSelect1Control if s.staticControl.staticId == "select1" => s
            }.get
          val allItemset = allInnerSelect.getItemset(EventCollector.Throw)
          val allItems   = allItemset.allItemsWithValueIterator(reverse = false).map(_._1).toList
          assert(allItems.size > compatItems.size)
          assert(allItems.forall(_.value.left.exists(_.nonEmpty)))

          // Pick a conversion from the "Other" group with a distinct element local name and verify `xforms-select` updates `$i`
          val targetOtherConv =
            (dialogInstanceRoot("i") / "conversions" / "conversion")
              .find(c => c.attValue("compatible") == "false" && (c / "element" / *).headOption.exists(_.localname != targetCompatLocalName))
              .get
          val targetOtherVal       = (targetOtherConv / "value").stringValue
          val targetOtherLocalName = (targetOtherConv / "element" / *).head.localname
          val targetOtherItem      = allItems.find(_.value.left.exists(_ == targetOtherVal)).get

          setControlValueWithEventSearchNested(
            allInnerSelect.effectiveId,
            targetOtherItem.externalValue(allInnerSelect.mustEncodeValues)
          )

          assert((dialogInstanceRoot("i") / "conversions" /@ "selection").stringValue == targetOtherVal)
          assert((dialogInstanceRoot("i") / "control-local-name").stringValue == targetOtherLocalName)
        }
      }
    }

    it("loads custom control details and conversions for Multiple File Attachments") {
      withTestExternalContext { implicit ec =>
        val doc = setupDocument(buildHostDoc)
        withActionAndDoc(doc) {
          def findByStaticId(staticId: String): Option[XFormsControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .find(c => c.isRelevant && c.staticControl.staticId == staticId)

          def dialogComp: XFormsComponentControl =
            doc.controls.getCurrentControlTree.findControl("dialog-control-settings").get.asInstanceOf[XFormsComponentControl]

          def dialogInstanceRoot(instanceId: String): NodeInfo =
            dialogComp.nestedContainerOpt.get.findInstance(instanceId).get.rootElement

          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-control-settings",
              properties  = Map("control-id" -> Some("multi-docs-control"))
            )
          }

          // Custom control details from `attachment.xbl` are included and rendered
          assert(findByStaticId("allow-download-control").isDefined)
          assert(findByStaticId("upload-error-appearance-control").isDefined)

          // Compatible conversions dropdown shows Multiple File Attachments and Multiple Image Attachments
          val compatCtrl = findByStaticId("fb-control-conversion-compatible").get.asInstanceOf[XFormsComponentControl]
          val compatInnerSelect =
            ControlsIterator(compatCtrl, includeSelf = false).collectFirst {
              case s: XFormsSelect1Control if s.staticControl.staticId == "select1" => s
            }.get
          val compatLabels = compatInnerSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).map(_._1.label.label).toList
          assert(compatLabels == List("Multiple File Attachments", "Multiple Image Attachments"))

          // Toggling "Show all control types" exposes single attachments and other controls
          doc.withOutermostActionHandler {
            setvalue(dialogInstanceRoot("ui-state") / "show-all-conversions", "true")
          }
          val allCtrl = findByStaticId("fb-control-conversion-all").get.asInstanceOf[XFormsComponentControl]
          val allInnerSelect =
            ControlsIterator(allCtrl, includeSelf = false).collectFirst {
              case s: XFormsSelect1Control if s.staticControl.staticId == "select1" => s
            }.get
          val allLabels = allInnerSelect.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).map(_._1.label.label).toSet
          assert(allLabels.contains("Single File Attachment"))
          assert(allLabels.contains("Single Image Attachment"))

          // Saving a custom setting change preserves `multiple="true"` on the control element
          val allowDownloadCtrl = findByStaticId("allow-download-control").get
          val allowDownloadInput =
            ControlsIterator(allowDownloadCtrl, includeSelf = false).collectFirst {
              case s: XFormsSelect1Control => s
            }.get
          setControlValueWithEventSearchNested(allowDownloadInput.effectiveId, "false")
          activateControlWithEvent(findByStaticId("save-button").get.effectiveId)

          val fbFormRoot     = instance("fb-form-instance").get.rootElement
          val savedMultiCtrl = (fbFormRoot descendant "*:attachment").find(_.id == "multi-docs-control").get
          assert(savedMultiCtrl.attValueOpt("multiple").contains("true"))
          assert(savedMultiCtrl.attValueOpt("allow-download").contains("false"))
        }
      }
    }
  }

  private def buildHostDocWithItemsets =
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

            <xf:instance id="fb-form-instance" xxf:index="id"><_/></xf:instance>

            <xf:instance id="fr-form-instance">
              <xh:html>
                <xh:head>
                  <xh:title>Selection Form</xh:title>
                  <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
                    <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all">
                      <form>
                        <section-1>
                          <color/>
                        </section-1>
                      </form>
                    </xf:instance>
                    <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                      <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                        <xf:bind id="color-bind" name="color" ref="color"/>
                      </xf:bind>
                    </xf:bind>
                    <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                      <metadata>
                        <application-name>acme</application-name>
                        <form-name>selection</form-name>
                        <title xml:lang="en">Selection Form</title>
                        <description xml:lang="en"/>
                      </metadata>
                    </xf:instance>
                    <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
                      <attachments/>
                    </xf:instance>
                    <xf:instance id="fr-form-resources" xxf:readonly="false" xxf:exclude-result-prefixes="#all">
                      <resources>
                        <resource xml:lang="en">
                          <section-1><label>Section 1</label></section-1>
                          <color>
                            <label>Color</label>
                            <hint/>
                            <item>
                              <label>Red</label>
                              <value>red</value>
                            </item>
                            <item>
                              <label>Blue</label>
                              <value>blue</value>
                            </item>
                          </color>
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
                          <fr:c x="1" y="1" w="6">
                            <xf:select1 id="color-control" bind="color-bind" appearance="dropdown">
                              <xf:label ref="$form-resources/color/label"/>
                              <xf:hint ref="$form-resources/color/hint"/>
                              <xf:itemset ref="$form-resources/color/item">
                                <xf:label ref="label"/>
                                <xf:value ref="value"/>
                              </xf:itemset>
                            </xf:select1>
                          </fr:c>
                        </fr:grid>
                      </fr:section>
                    </fr:body>
                  </fr:view>
                </xh:body>
              </xh:html>
            </xf:instance>

            <xf:instance id="fr-form-resources" src="oxf:/forms/orbeon/builder/form/resources.xml"
                         xxf:readonly="true" xxf:cache="true" xxf:xinclude="true"/>
            <xf:instance id="fr-fr-resources" src="oxf:/apps/fr/i18n/resources.xml"
                         xxf:readonly="true" xxf:cache="true" xxf:xinclude="true"/>

            <xf:var name="model"             value="instance('fb-form-instance')/xh:head/xf:model[@id = 'fr-form-model']"/>
            <xf:var name="metadata-instance" value="frf:metadataInstanceRootOpt(instance('fb-form-instance'))"/>
            <xf:var name="resources"         value="frf:resourcesInstanceRootOpt(instance('fb-form-instance'))"/>
            <xf:var name="current-resources" value="$resources/resource[1]"/>

            <xf:instance id="fb-variables">
              <variables>
                <selected-cell/>
                <starting-cell/>
              </variables>
            </xf:instance>
            <xf:var name="variables"     value="instance('fb-variables')"/>
            <xf:var name="selected-cell" value="$variables/selected-cell"/>
            <xf:var name="starting-cell" value="$variables/starting-cell"/>

            <xf:instance id="fb-undo-instance">
              <_>
                <undos/>
                <redos/>
                <undo-trigger/>
                <redo-trigger/>
              </_>
            </xf:instance>
            <xf:var name="undo" value="instance('fb-undo-instance')"/>

            <xf:instance id="fb-toolbar-instance">
              <toolbar visible="true" show-cell-badges="true" outline-visible="true" toolbox-tab="controls"/>
            </xf:instance>
            <xf:var name="toolbar" value="instance('fb-toolbar-instance')"/>

            <xf:instance id="fb-permissions">
              <permissions has-roles="false"/>
            </xf:instance>

            <xf:instance id="fb-user-agent-instance">
              <_>
                <is-supported-browser>true</is-supported-browser>
                <browser-name>Chrome</browser-name>
              </_>
            </xf:instance>

            <xf:instance id="pdf-field-names-instance">
              <fields/>
            </xf:instance>

            <xf:var
              name="components-doc"
              value="xxf:call-xpl('oxf:/org/orbeon/oxf/fb/simple-toolbox.xpl', (), (), 'data')"/>

            <xf:var
              name="component-bindings"
              value="$components-doc//xbl:binding"/>

            <xf:action event="xforms-model-construct-done">
              <xf:var name="temp" value="xxf:create-document()"/>

              <xf:insert
                context="$temp"
                origin="
                  xxf:call-xpl(
                    'oxf:/forms/orbeon/builder/form/annotate.xpl',
                    ('data', 'bindings', 'is-readonly-mode'),
                    (
                      xxf:call-xpl(
                        'oxf:/forms/orbeon/builder/form/add-template-bindings.xpl',
                        ('data', 'bindings', 'for-form-builder'),
                        (
                          instance('fr-form-instance'),
                          $components-doc,
                          xf:element('for-form-builder', 'false')
                        ),
                        'data'
                      ),
                      $components-doc,
                      xf:element('_', '')
                    ),
                    'data'
                  )"/>

              <xf:action type="xpath" xmlns:fbf="java:org.orbeon.oxf.fb.FormBuilderXPathApi">
                fbf:initializeGrids($temp),
                fbf:updateSectionTemplateContentHolders($temp),
                fbf:removeUnneededNamespaceDeclarationsFromForm($temp)
              </xf:action>

              <xf:insert ref="instance('fb-form-instance')" origin="$temp"/>
            </xf:action>
          </xf:model>
          <xf:model id="fb-toolbox-model">
            <xf:instance id="fb-components-instance">
              <components/>
            </xf:instance>
          </xf:model>
          <xf:model id="fr-resources-model">
            <xf:var name="fr-form-resources" value="xxf:instance('fr-form-resources')/resource[@xml:lang = 'en']"/>
            <xf:var name="fr-fr-resources"   value="xxf:instance('fr-fr-resources')/resource[@xml:lang = 'en']"/>
            <xf:var name="lang"              value="$fr-form-resources/@xml:lang"/>
          </xf:model>
          <xf:model id="fr-persistence-model">
            <xf:instance id="fr-persistence-instance">
              <save xmlns="">
                <message/>
              </save>
            </xf:instance>
          </xf:model>
          <xf:model id="fr-parameters-model">
            <xf:instance id="fr-parameters-instance">
              <request xmlns="">
                <app>orbeon</app>
                <form>builder</form>
                <form-version>1</form-version>
                <document>test-doc</document>
                <mode>edit</mode>
              </request>
            </xf:instance>
          </xf:model>
        </xh:head>
        <xh:body>
          <fb:dialog-control-settings
            id="dialog-control-settings"
            ref="instance('fb-form-instance')"
            resources-ref="instance('fr-form-resources')/resource[@xml:lang = 'en']"/>
          <fb:dialog-itemsets
            id="dialog-itemsets"
            resources-ref="instance('fr-form-resources')/resource[@xml:lang = 'en']">
            <xf:action
              xmlns:fbf="java:org.orbeon.oxf.fb.FormBuilderXPathApi"
              event="fb-open-control-settings"
              if="xxf:non-blank(event('control-name'))">
              <xf:var name="control-element" value="fbf:findControlByNameOrEmpty(event('control-name'))"/>
              <xf:dispatch
                if="exists($control-element/@id)"
                name="fb-show-dialog"
                targetid="dialog-control-settings">
                <xf:property name="control-id" value="$control-element/@id/string()"/>
              </xf:dispatch>
            </xf:action>
          </fb:dialog-itemsets>
        </xh:body>
      </xh:html>
    )

  describe("<fb:dialog-itemsets> Apply & Open Control Settings") {

    it("saves choices, closes Edit Choices, and opens Control Settings for the same control") {
      withTestExternalContext { implicit ec =>
        val doc = setupDocument(buildHostDocWithItemsets)
        withActionAndDoc(doc) {
          def itemsetsComp: XFormsComponentControl =
            doc.controls.getCurrentControlTree.findControl("dialog-itemsets").get.asInstanceOf[XFormsComponentControl]

          def itemsetsInstanceRoot: NodeInfo =
            itemsetsComp.nestedContainerOpt.get.findInstance("i").get.rootElement

          def itemsetsDialog: XXFormsDialogControl =
            doc.controls.getCurrentControlTree.findControl("dialog-itemsets≡dialog").get.asInstanceOf[XXFormsDialogControl]

          def controlSettingsComp: XFormsComponentControl =
            doc.controls.getCurrentControlTree.findControl("dialog-control-settings").get.asInstanceOf[XFormsComponentControl]

          def controlSettingsInstanceRoot: NodeInfo =
            controlSettingsComp.nestedContainerOpt.get.findInstance("i").get.rootElement

          def controlSettingsDialog: XXFormsDialogControl =
            doc.controls.getCurrentControlTree.findControl("dialog-control-settings≡dialog").get.asInstanceOf[XXFormsDialogControl]

          def findByStaticId(staticId: String): Option[XFormsControl] =
            ControlsIterator(doc.controls.getCurrentControlTree)
              .find(c => c.isRelevant && c.staticControl.staticId == staticId)

          val fbFormRoot = instance("fb-form-instance").get.rootElement
          val colorElem  = (fbFormRoot descendant "*:select1").find(_.id == "color-control").get

          doc.withOutermostActionHandler {
            dispatch(
              name        = "fb-show-dialog",
              effectiveId = "dialog-itemsets",
              properties  = Map(
                "control-element"      -> Some(colorElem),
                "control-effective-id" -> Some("color-control")
              )
            )
          }

          assert(itemsetsDialog.isDialogVisible)
          assert(! controlSettingsDialog.isDialogVisible)

          def isReadonly(staticId: String): Boolean =
            findByStaticId(staticId).get.asInstanceOf[XFormsSingleNodeControl].isReadonly

          assert(! isReadonly("apply-and-open-control-settings-trigger"))

          // Making a value blank invalidates the itemset and disables both Apply buttons
          doc.withOutermostActionHandler {
            setvalue((itemsetsInstanceRoot / "items" / "item").head / "value", "")
          }
          assert(isReadonly("apply-and-open-control-settings-trigger"))
          assert(isReadonly("save-trigger"))

          // Restoring a valid value and updating the label re-enables the button
          doc.withOutermostActionHandler {
            setvalue((itemsetsInstanceRoot / "items" / "item").head / "value", "crimson")
            setvalue((itemsetsInstanceRoot / "items" / "item").head / "label", "Crimson")
          }
          assert(! isReadonly("apply-and-open-control-settings-trigger"))

          // Activating Apply & Open Control Settings saves changes, closes Edit Choices, and opens Control Settings
          activateControlWithEvent(findByStaticId("apply-and-open-control-settings-trigger").get.effectiveId)

          assert(! itemsetsDialog.isDialogVisible)
          assert(controlSettingsDialog.isDialogVisible)
          assert((controlSettingsInstanceRoot / "control-name").stringValue == "color")

          val savedItems = fbFormRoot descendant "resource" child "color" child "item"
          assert((savedItems.head / "label").stringValue == "Crimson")
          assert((savedItems.head / "value").stringValue == "crimson")
        }
      }
    }
  }
}
