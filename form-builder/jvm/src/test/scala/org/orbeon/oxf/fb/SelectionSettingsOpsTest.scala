/**
  * Copyright (C) 2026 Orbeon, Inc.
  *
  * This program is free software; you can redistribute it and/or modify it under the terms of the
  * GNU Lesser General Public License as published by the Free Software Foundation; either version
  *  2.1 of the License, or (at your option) any later version.
  *
  * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  * See the GNU Lesser General Public License for more details.
  *
  * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
  */
package org.orbeon.oxf.fb

import org.orbeon.dom.QName
import org.orbeon.oxf.fb.XMLNames.FBNamespace
import org.orbeon.oxf.fr.FormRunner.findControlByName
import org.orbeon.oxf.fr.XMLNames.FRNamespace
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xforms.action.XFormsAPI.*
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.Namespaces
import org.scalatest.funspec.AnyFunSpecLike


class SelectionSettingsOpsTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormBuilderSupport {

  private val Control1 = "control-1"

  describe("SelectionSettingsOps axis round-trips and legacy element preservation") {

    it("must convert across Cardinality, Appearance, Open Selection, and Static/Service choices sources") {
      withActionAndFBDoc(TemplateWithSingleControlDoc) { implicit ctx =>
        import ctx.bindingIndex

        // Start from a native static dropdown (`fr:dropdown-select1`)
        val initialDropdown: scala.xml.Elem =
          <fr:dropdown-select1
            xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
            xmlns:xf="http://www.w3.org/2002/xforms"
            id="control-1-control"
            bind="control-1-bind">
            <xf:label ref="$form-resources/control-1/label"/>
            <xf:hint ref="$form-resources/control-1/hint"/>
            <xf:alert ref="$fr-resources/detail/labels/alert"/>
            <xf:itemset ref="$form-resources/control-1/item">
              <xf:label ref="label"/>
              <xf:value ref="value"/>
            </xf:itemset>
          </fr:dropdown-select1>

        val existingCtrl = findControlByName(Control1).get
        insert(after = existingCtrl, origin = elemToNodeInfo(initialDropdown))
        delete(existingCtrl)

        // 1. Read legacy `fr:dropdown-select1` and verify lossless preservation when saving unchanged axes
        val read1 = FormBuilder.readSelectionSettingsAsXML(Control1)
        assert((read1 / "cardinality").stringValue    == "single")
        assert((read1 / "appearance").stringValue     == "dropdown")
        assert((read1 / "dropdown-style").stringValue == "native")
        assert((read1 / "open-selection").stringValue == "false()")
        assert((read1 / "choices-source").stringValue == "static")
        assert(FormBuilder.controlElementHasEditor(findControlByName(Control1).get, "static-itemset"))

        FormBuilder.writeSelectionSettings(Control1, read1)
        assert(findControlByName(Control1).get.name == "fr:dropdown-select1")

        // 2. Switch to Searchable + Multiple + Open Selection (`xf:select[@appearance='search'][@selection='open']`)
        val settingsMultiOpen = elemToNodeInfo(
          <selection-settings enabled="true">
            <cardinality>multiple</cardinality>
            <appearance>dropdown</appearance>
            <dropdown-style>search</dropdown-style>
            <layout>vertical</layout>
            <open-selection>true()</open-selection>
            <choices-source>static</choices-source>
            <show-value>true</show-value>
            <suggest-existing>true</suggest-existing>
            <pdf-appearance>selected-only</pdf-appearance>
          </selection-settings>
        )
        FormBuilder.writeSelectionSettings(Control1, settingsMultiOpen)

        val multiCtrl = findControlByName(Control1).get
        assert(multiCtrl.name == "xf:select")
        assert(multiCtrl.attValueOpt("appearance").contains("search"))
        assert(multiCtrl.attValueOpt("selection").contains("open"))
        assert(multiCtrl.attValueOpt("show-value").contains("true"))
        assert(multiCtrl.attValueOpt("suggest-existing").contains("true"))
        assert(multiCtrl.attValueOpt(QName("pdf-appearance", FRNamespace)).contains("search"))

        val read2 = FormBuilder.readSelectionSettingsAsXML(Control1)
        assert((read2 / "cardinality").stringValue      == "multiple")
        assert((read2 / "dropdown-style").stringValue   == "search")
        assert((read2 / "open-selection").stringValue   == "true()")
        assert((read2 / "show-value").stringValue       == "true")
        assert((read2 / "suggest-existing").stringValue == "true")
        assert((read2 / "pdf-appearance").stringValue   == "selected-only")

        // 3. Switch to HTTP Service + Single + Dynamic Open Formula (`fr:databound-select1[@appearance='search'][@fb:selection=...]`)
        val settingsServiceFormula = elemToNodeInfo(
          <selection-settings enabled="true">
            <cardinality>single</cardinality>
            <appearance>dropdown</appearance>
            <dropdown-style>search</dropdown-style>
            <layout>vertical</layout>
            <open-selection>$other-control = 'yes'</open-selection>
            <choices-source>service</choices-source>
            <show-value>false</show-value>
            <suggest-existing>false</suggest-existing>
            <service-resource>/fr/service/custom/orbeon/controls/countries?all=true</service-resource>
            <service-items>/countries/country</service-items>
            <service-label>name</service-label>
            <service-value>us-code</service-value>
            <service-hint>''</service-hint>
            <service-performs-search>true</service-performs-search>
            <service-supports-paging>false</service-supports-paging>
            <store-label>true</store-label>
          </selection-settings>
        )
        FormBuilder.writeSelectionSettings(Control1, settingsServiceFormula)

        val serviceCtrl = findControlByName(Control1).get
        assert(serviceCtrl.name == "fr:databound-select1")
        assert(serviceCtrl.attValueOpt("appearance").contains("search"))
        assert(serviceCtrl.attValueOpt(QName("selection", FBNamespace)).contains("{if (string(($other-control = 'yes')[1]) = 'true') then 'open' else ''}"))
        assert(serviceCtrl.attValueOpt("service-performs-search").contains("true"))
        assert(serviceCtrl.attValueOpt("store-label").isEmpty)
        assert(! FormBuilder.controlElementHasEditor(serviceCtrl, "static-itemset"))
        assert(FormBuilder.findResourceHolders(Control1).forall(h => (h / "item").isEmpty))

        val read3 = FormBuilder.readSelectionSettingsAsXML(Control1)
        assert((read3 / "choices-source").stringValue          == "service")
        assert((read3 / "open-selection").stringValue          == "$other-control = 'yes'")
        assert((read3 / "service-performs-search").stringValue == "true")
        assert((read3 / "store-label").stringValue             == "true")

        // 4. Switch back to Static Choice Cards Horizontal (`xf:select1[@appearance='cards xxf:horizontal']`)
        val settingsCards = elemToNodeInfo(
          <selection-settings enabled="true">
            <cardinality>single</cardinality>
            <appearance>cards</appearance>
            <dropdown-style>native</dropdown-style>
            <layout>horizontal</layout>
            <open-selection>false()</open-selection>
            <choices-source>static</choices-source>
          </selection-settings>
        )
        FormBuilder.writeSelectionSettings(Control1, settingsCards)

        val cardsCtrl = findControlByName(Control1).get
        assert(cardsCtrl.name == "xf:select1")
        assert(cardsCtrl.attValueOpt("appearance").contains("cards xxf:horizontal"))
        assert(FormBuilder.controlElementHasEditor(cardsCtrl, "static-itemset"))
        assert(FormBuilder.findResourceHolders(Control1).forall(h => (h / "item").nonEmpty))
      }
    }

    it("must support Dataset, Repeated Grid / Section, and XPath Expression sources, rename references, and validate formulas") {
      withActionAndFBDoc(TemplateWithSingleControlDoc) { implicit ctx =>
        import ctx.bindingIndex

        // Add a repeated grid `attendees-grid` containing `person-name` and `person-id`
        val sectionElem = (ctx.bodyElem / (FRNamespace.uri -> "section")).head
        val repeatGridElem = elemToNodeInfo(
          <fr:grid
            xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
            xmlns:xf="http://www.w3.org/2002/xforms"
            id="attendees-grid"
            bind="attendees-bind"
            repeat="content"
            min="1">
            <fr:c x="1" y="1" w="6">
              <xf:input id="person-name-control" bind="person-name-bind">
                <xf:label ref="$form-resources/person-name/label"/>
              </xf:input>
            </fr:c>
            <fr:c x="7" y="1" w="6">
              <xf:input id="person-id-control" bind="person-id-bind">
                <xf:label ref="$form-resources/person-id/label"/>
              </xf:input>
            </fr:c>
          </fr:grid>
        )
        insert(into = sectionElem, after = sectionElem / *, origin = repeatGridElem)

        val sectionBind = (ctx.topLevelBindElemOpt.get / (Namespaces.XF -> "bind")).head
        val repeatBindElem = elemToNodeInfo(
          <xf:bind xmlns:xf="http://www.w3.org/2002/xforms" id="attendees-bind" name="attendees" ref="attendees">
            <xf:bind id="attendees-iteration-bind" name="attendees-iteration" ref="attendees-iteration">
              <xf:bind id="person-name-bind" name="person-name" ref="person-name"/>
              <xf:bind id="person-id-bind" name="person-id" ref="person-id"/>
            </xf:bind>
          </xf:bind>
        )
        insert(into = sectionBind, after = sectionBind / *, origin = repeatBindElem)

        val sectionData = (ctx.dataRootElem / *).head
        val repeatDataElem = elemToNodeInfo(
          <attendees>
            <attendees-iteration>
              <person-name/>
              <person-id/>
            </attendees-iteration>
          </attendees>
        )
        insert(into = sectionData, after = sectionData / *, origin = repeatDataElem)

        val repeatSectionElems = List(
          elemToNodeInfo(
            <fr:section
              xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
              xmlns:xf="http://www.w3.org/2002/xforms"
              id="departments-section"
              bind="departments-bind"
              repeat="content"
              min="1">
              <xf:label ref="$form-resources/departments/label" mediatype="text/html"/>
              <fr:grid id="dept-grid-grid" bind="dept-grid-bind">
                <fr:c x="1" y="1" w="6">
                  <xf:input id="dept-name-control" bind="dept-name-bind">
                    <xf:label ref="$form-resources/dept-name/label"/>
                  </xf:input>
                </fr:c>
              </fr:grid>
              <fr:grid id="nested-teams-grid" bind="nested-teams-bind" repeat="content">
                <fr:c x="1" y="1" w="6">
                  <xf:input id="team-name-control" bind="team-name-bind"/>
                </fr:c>
              </fr:grid>
            </fr:section>
          ),
          elemToNodeInfo(
            <fr:section
              xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
              xmlns:xf="http://www.w3.org/2002/xforms"
              id="unlabeled-sec-section"
              bind="unlabeled-sec-bind"
              repeat="content"
              min="1">
              <xf:label ref="$form-resources/unlabeled-sec/label"/>
            </fr:section>
          )
        )
        insert(into = ctx.bodyElemOpt.get, after = ctx.bodyElemOpt.get / *, origin = repeatSectionElems)

        val resElem = (ctx.resourcesRootElem / "resource").head
        insert(
          into   = resElem,
          after  = resElem / *,
          origin = List(
            elemToNodeInfo(<attendees><label>Attendees</label></attendees>),
            elemToNodeInfo(<person-name><label>Person Name</label></person-name>),
            elemToNodeInfo(<person-id><label>Person ID</label></person-id>),
            elemToNodeInfo(<departments><label>&lt;b&gt;Departments&lt;/b&gt;</label></departments>),
            elemToNodeInfo(<dept-name><label>Department Name</label></dept-name>),
            elemToNodeInfo(<unlabeled-sec><label/></unlabeled-sec>)
          )
        )

        // Discover repeats (grids show name only; sections show `Label (name)` when labeled or `name` when unlabeled)
        val repeatsXml = FormBuilder.findAllRepeatsAsXML("en")
        assert((repeatsXml / "repeat").map(r => (r.attValue("kind"), r.attValue("name"), r.attValue("label"))) == List(
          ("grid",    "attendees",     "attendees"),
          ("section", "departments",   "Departments (departments)"),
          ("grid",    "nested-teams",  "nested-teams"),
          ("section", "unlabeled-sec", "unlabeled-sec")
        ))

        val itemCtrlsXml = FormBuilder.findRepeatItemControlsAsXML("attendees", "en")
        assert((itemCtrlsXml / "control" /@ "name").map(_.stringValue) == List("person-name", "person-id"))
        assert((itemCtrlsXml / "control" /@ "label").map(_.stringValue) == List("Person Name (person-name)", "Person ID (person-id)"))

        // Repeated section discovers controls inside non-repeated child grids while skipping nested sub-repeats (`nested-teams`)
        val sectionCtrlsXml = FormBuilder.findRepeatItemControlsAsXML("departments", "en")
        assert((sectionCtrlsXml / "control" /@ "name").map(_.stringValue) == List("dept-name"))
        assert((sectionCtrlsXml / "control" /@ "label").map(_.stringValue) == List("Department Name (dept-name)"))

        // 1. Configure `control-1` as a Repeated Grid dropdown with Same-as-Label value
        val repeatSettings = elemToNodeInfo(
          <selection-settings enabled="true">
            <cardinality>single</cardinality>
            <appearance>dropdown</appearance>
            <dropdown-style>search</dropdown-style>
            <layout>vertical</layout>
            <open-selection>false()</open-selection>
            <choices-source>repeat</choices-source>
            <repeat-name>attendees</repeat-name>
            <repeat-label-control>person-name</repeat-label-control>
            <repeat-value-control/>
            <repeat-hint-control>person-id</repeat-hint-control>
          </selection-settings>
        )
        FormBuilder.writeSelectionSettings(Control1, repeatSettings)

        val ctrlAfterRepeat = findControlByName(Control1).get
        val repeatItemset   = (ctrlAfterRepeat / (Namespaces.XF -> "itemset")).head
        assert(repeatItemset.attValueOpt(QName("repeat",        FBNamespace)).contains("attendees"))
        assert(repeatItemset.attValueOpt(QName("label-control", FBNamespace)).contains("person-name"))
        assert(repeatItemset.attValueOpt(QName("value-control", FBNamespace)).contains("person-name"))
        assert(repeatItemset.attValueOpt(QName("hint-control",  FBNamespace)).contains("person-id"))
        assert(! FormBuilder.controlElementHasEditor(ctrlAfterRepeat, "static-itemset"))

        // Reading back maps `value-control == label-control` to `""` ("Same as Label")
        val readRepeat = FormBuilder.readSelectionSettingsAsXML(Control1)
        assert((readRepeat / "choices-source").stringValue       == "repeat")
        assert((readRepeat / "repeat-name").stringValue          == "attendees")
        assert((readRepeat / "repeat-label-control").stringValue == "person-name")
        assert((readRepeat / "repeat-value-control").stringValue == "")
        assert((readRepeat / "repeat-hint-control").stringValue  == "person-id")

        // Renaming `person-name` -> `full-name` updates both `fb:label-control` and `fb:value-control`!
        FormBuilder.renameControlIfNeeded("person-name", "full-name")
        val itemsetAfterFieldRename = (findControlByName(Control1).get / (Namespaces.XF -> "itemset")).head
        assert(itemsetAfterFieldRename.attValueOpt(QName("label-control", FBNamespace)).contains("full-name"))
        assert(itemsetAfterFieldRename.attValueOpt(QName("value-control", FBNamespace)).contains("full-name"))

        // 2. Configure `control-1` as Dataset source and verify `findAllDatasetsAsXML` discovers it
        val datasetSettings = elemToNodeInfo(
          <selection-settings enabled="true">
            <cardinality>multiple</cardinality>
            <appearance>dropdown</appearance>
            <dropdown-style>search</dropdown-style>
            <layout>vertical</layout>
            <open-selection>false()</open-selection>
            <choices-source>dataset</choices-source>
            <dataset-name>countries-ds</dataset-name>
            <dataset-items>/countries/country</dataset-items>
            <dataset-label>name</dataset-label>
            <dataset-value>code</dataset-value>
            <dataset-hint/>
          </selection-settings>
        )
        FormBuilder.writeSelectionSettings(Control1, datasetSettings)
        assert((FormBuilder.findAllDatasetsAsXML / "dataset" /@ "name").map(_.stringValue).contains("countries-ds"))

        // 3. Configure `control-1` as XPath Expression source referencing `$full-name`
        val xpathSettings = elemToNodeInfo(
          <selection-settings enabled="true">
            <cardinality>single</cardinality>
            <appearance>dropdown</appearance>
            <dropdown-style>search</dropdown-style>
            <layout>vertical</layout>
            <open-selection>false()</open-selection>
            <choices-source>xpath</choices-source>
            <xpath-items>xxf:split($full-name, ',')</xpath-items>
            <xpath-label>.</xpath-label>
            <xpath-value>.</xpath-value>
            <xpath-hint/>
          </selection-settings>
        )
        FormBuilder.writeSelectionSettings(Control1, xpathSettings)

        // Validating `$full-name` succeeds; renaming `full-name` -> `member-name` rewrites `$full-name` in `fb:itemset-ref`
        assert(FormDefinitionValidator.validateFormDefinition(ctx.formDefinitionRootElem).isEmpty)
        FormBuilder.renameControlIfNeeded("full-name", "member-name")
        val itemsetAfterVarRename = (findControlByName(Control1).get / (Namespaces.XF -> "itemset")).head
        assert(itemsetAfterVarRename.attValueOpt(QName("itemset-ref", FBNamespace)).contains("xxf:split($member-name, ',')"))

        // Referencing an unknown variable `$does-not-exist` in `xpath-items` is caught by `FormDefinitionValidator`
        val badXPathSettings = elemToNodeInfo(
          <selection-settings enabled="true">
            <cardinality>single</cardinality>
            <appearance>dropdown</appearance>
            <dropdown-style>search</dropdown-style>
            <layout>vertical</layout>
            <open-selection>false()</open-selection>
            <choices-source>xpath</choices-source>
            <xpath-items>$does-not-exist/item</xpath-items>
            <xpath-label>label</xpath-label>
            <xpath-value>value</xpath-value>
            <xpath-hint/>
          </selection-settings>
        )
        FormBuilder.writeSelectionSettings(Control1, badXPathSettings)
        val warnings = FormDefinitionValidator.validateFormDefinition(ctx.formDefinitionRootElem)
        assert(warnings.nonEmpty)
      }
    }

    it("must decouple Edit Choices (`choices` editor & `writeChoicesSettings`) from Control Settings axes") {
      withActionAndFBDoc(TemplateWithSingleControlDoc) { implicit ctx =>
        import ctx.bindingIndex

        // 1. Non-selection (`xf:input`) and pre-populated (`fr:country`) controls do NOT expose `choices`,
        //    whereas `fr:link-select1` (custom static-itemset XBL) and all rationalized controls DO expose `choices`.
        assert(! FormBuilder.controlElementHasEditor(findControlByName(Control1).get, "choices"))

        val countryElem = elemToNodeInfo(
          <fr:country
            xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
            xmlns:xf="http://www.w3.org/2002/xforms"
            id="country-1-control"
            bind="control-1-bind"/>
        )
        assert(! FormBuilder.controlElementHasEditor(countryElem, "choices"))
        assert(! FormBuilder.controlElementHasEditor(countryElem, "static-itemset"))

        val customStaticXblBinding = elemToNodeInfo(
          <xbl:xbl
            xmlns:xbl="http://www.w3.org/ns/xbl"
            xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
            <xbl:binding id="fr-link-select1-binding" element="fr|link-select1">
              <metadata xmlns="http://orbeon.org/oxf/xml/form-builder">
                <editors static-itemset="true"/>
              </metadata>
            </xbl:binding>
          </xbl:xbl>
        ) / (Namespaces.XBL -> "binding")
        val indexWithCustomXbl =
          org.orbeon.oxf.xforms.xbl.BindingDescriptor.buildIndexFromBindingDescriptors(
            org.orbeon.oxf.xforms.xbl.BindingDescriptor.getAllRelevantDescriptors(ctx.componentBindings ++ customStaticXblBinding)
          )

        val linkSelectElem = elemToNodeInfo(
          <fr:link-select1
            xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
            xmlns:xf="http://www.w3.org/2002/xforms"
            id="link-1-control"
            bind="control-1-bind">
            <xf:itemset ref="$form-resources/control-1/item">
              <xf:label ref="label"/>
              <xf:value ref="value"/>
            </xf:itemset>
          </fr:link-select1>
        )
        assert(FormBuilder.controlElementHasEditor(linkSelectElem, "static-itemset")(indexWithCustomXbl))
        assert(FormBuilder.controlElementHasEditor(linkSelectElem, "choices")(indexWithCustomXbl))

        // 2. Configure `control-1` as Multiple + Searchable Dropdown + Open Selection + Show Value (`Static List` with 3 template items)
        FormBuilder.writeSelectionSettings(
          Control1,
          elemToNodeInfo(
            <selection-settings enabled="true">
              <cardinality>multiple</cardinality>
              <appearance>dropdown</appearance>
              <dropdown-style>search</dropdown-style>
              <layout>vertical</layout>
              <open-selection>true()</open-selection>
              <choices-source>static</choices-source>
              <show-value>true</show-value>
              <pdf-appearance>full</pdf-appearance>
            </selection-settings>
          )
        )

        val staticSummary = FormBuilder.readSelectionSettingsAsXML(Control1)
        assert((staticSummary / "static-count").stringValue       == "3")
        assert((staticSummary / "supports-item-hint").stringValue == "true")
        assert(FormBuilder.controlElementHasEditor(findControlByName(Control1).get, "static-itemset"))
        assert(FormBuilder.controlElementHasEditor(findControlByName(Control1).get, "choices"))

        // 3. Use `writeChoicesSettings` to switch ONLY the choices source to Dataset; Control Settings axes must stay intact!
        FormBuilder.writeChoicesSettings(
          Control1,
          elemToNodeInfo(
            <selection-settings enabled="true">
              <choices-source>dataset</choices-source>
              <dataset-name>speakers-ds</dataset-name>
              <dataset-items>/speakers/speaker</dataset-items>
              <dataset-label>name</dataset-label>
              <dataset-value>id</dataset-value>
              <dataset-hint>bio</dataset-hint>
            </selection-settings>
          )
        )

        val datasetCtrl = findControlByName(Control1).get
        assert(! FormBuilder.controlElementHasEditor(datasetCtrl, "static-itemset"))
        assert(FormBuilder.controlElementHasEditor(datasetCtrl, "choices"))
        assert(FormBuilder.findResourceHolders(Control1).forall(h => (h / "item").isEmpty))

        val afterDataset = FormBuilder.readSelectionSettingsAsXML(Control1)
        assert((afterDataset / "cardinality").stringValue    == "multiple")
        assert((afterDataset / "appearance").stringValue     == "dropdown")
        assert((afterDataset / "dropdown-style").stringValue == "search")
        assert((afterDataset / "open-selection").stringValue == "true()")
        assert((afterDataset / "show-value").stringValue     == "true")
        assert((afterDataset / "pdf-appearance").stringValue == "full")
        assert((afterDataset / "choices-source").stringValue == "dataset")
        assert((afterDataset / "dataset-name").stringValue   == "speakers-ds")
        assert((afterDataset / "static-count").stringValue   == "0")

        // 4. `getOrTemplateControlItemsGroupedByValue` returns 3 localized template items in memory WITHOUT mutating `$form-resources`
        val fallbackItems = FormBuilder.getOrTemplateControlItemsGroupedByValue(Control1)
        assert(fallbackItems.size == 3)
        assert(fallbackItems.forall(i => (i / "hint").nonEmpty))
        assert(FormBuilder.findResourceHolders(Control1).forall(h => (h / "item").isEmpty))

        // 5. Selecting `HTTP Service` in Edit Choices on a Radio Buttons control auto-switches Appearance to `Dropdown`
        FormBuilder.writeSelectionSettings(
          Control1,
          elemToNodeInfo(
            <selection-settings enabled="true">
              <cardinality>single</cardinality>
              <appearance>full</appearance>
              <dropdown-style>native</dropdown-style>
              <layout>vertical</layout>
              <open-selection>false()</open-selection>
              <choices-source>static</choices-source>
            </selection-settings>
          )
        )
        assert(findControlByName(Control1).get.name == "xf:select1")
        assert(findControlByName(Control1).get.attValueOpt("appearance").contains("full"))

        FormBuilder.writeChoicesSettings(
          Control1,
          elemToNodeInfo(
            <selection-settings enabled="true">
              <choices-source>service</choices-source>
              <service-resource>/fr/service/custom/orbeon/controls/countries?all=true</service-resource>
              <service-items>/countries/country</service-items>
              <service-label>name</service-label>
              <service-value>us-code</service-value>
              <service-hint>''</service-hint>
              <service-performs-search>false</service-performs-search>
              <service-supports-paging>false</service-supports-paging>
              <auto-select-unique-choice>false</auto-select-unique-choice>
              <store-label>false</store-label>
            </selection-settings>
          )
        )

        val nativeServiceCtrl = findControlByName(Control1).get
        assert(nativeServiceCtrl.name == "fr:databound-select1")
        assert(nativeServiceCtrl.attValueOpt("appearance").contains("minimal"))
        assert(FormBuilder.controlElementHasEditor(nativeServiceCtrl, "choices"))
        assert(! FormBuilder.controlElementHasEditor(nativeServiceCtrl, "static-itemset"))

        // 6. Enabling `service-performs-search` (or `store-label` / `auto-select-unique-choice`) on a Native Dynamic Dropdown
        //    in Edit Choices automatically upgrades `dropdown-style` to `search` (`appearance="search"`)
        FormBuilder.writeChoicesSettings(
          Control1,
          elemToNodeInfo(
            <selection-settings enabled="true">
              <choices-source>service</choices-source>
              <service-resource>/fr/service/custom/orbeon/controls/countries</service-resource>
              <service-items>/countries/country</service-items>
              <service-label>name</service-label>
              <service-value>us-code</service-value>
              <service-hint>''</service-hint>
              <service-performs-search>true</service-performs-search>
              <service-supports-paging>false</service-supports-paging>
              <auto-select-unique-choice>false</auto-select-unique-choice>
              <store-label>true</store-label>
            </selection-settings>
          )
        )

        val upgradedServiceCtrl = findControlByName(Control1).get
        assert(upgradedServiceCtrl.name == "fr:databound-select1")
        assert(upgradedServiceCtrl.attValueOpt("appearance").contains("search"))
        assert(upgradedServiceCtrl.attValueOpt("service-performs-search").contains("true"))

        val afterUpgrade = FormBuilder.readSelectionSettingsAsXML(Control1)
        assert((afterUpgrade / "dropdown-style").stringValue          == "search")
        assert((afterUpgrade / "service-performs-search").stringValue == "true")
        assert((afterUpgrade / "store-label").stringValue             == "true")
        assert(upgradedServiceCtrl.attValueOpt("data-fb-choices-source").isEmpty)
        assert(upgradedServiceCtrl.attValueOpt("data-fb-choices-detail").isEmpty)
      }
    }

    it("must maintain design-time `data-fb-choices-source` and `data-fb-choices-detail` attributes across choices sources and renames") {
      withActionAndFBDoc(TemplateWithSingleControlDoc) { implicit ctx =>
        import ctx.bindingIndex

        val initialSeg: scala.xml.Elem =
          <xf:select1
            xmlns:xf="http://www.w3.org/2002/xforms"
            id="control-1-control"
            bind="control-1-bind"
            appearance="segmented">
            <xf:label ref="$form-resources/control-1/label"/>
            <xf:hint ref="$form-resources/control-1/hint"/>
            <xf:alert ref="$fr-resources/detail/labels/alert"/>
            <xf:itemset ref="$form-resources/control-1/item">
              <xf:label ref="label"/>
              <xf:value ref="value"/>
            </xf:itemset>
          </xf:select1>

        val existingCtrl = findControlByName(Control1).get
        insert(after = existingCtrl, origin = elemToNodeInfo(initialSeg))
        delete(existingCtrl)

        // Switch Segmented Buttons to Dataset choices
        FormBuilder.writeChoicesSettings(
          Control1,
          elemToNodeInfo(
            <selection-settings enabled="true">
              <choices-source>dataset</choices-source>
              <dataset-name>us-states</dataset-name>
              <dataset-items>/*/state</dataset-items>
              <dataset-label>@name</dataset-label>
              <dataset-value>@abbreviation</dataset-value>
              <dataset-hint/>
            </selection-settings>
          )
        )
        val dsCtrl = findControlByName(Control1).get
        assert(dsCtrl.attValueOpt("data-fb-choices-source").contains("dataset"))
        assert(dsCtrl.attValueOpt("data-fb-choices-detail").contains("us-states"))

        // Switch to XPath choices containing curly braces and verify AVT brace escaping
        FormBuilder.writeChoicesSettings(
          Control1,
          elemToNodeInfo(
            <selection-settings enabled="true">
              <choices-source>xpath</choices-source>
              <xpath-items>tokenize('a,b', ',\s{{0,1}}')</xpath-items>
              <xpath-label>.</xpath-label>
              <xpath-value>.</xpath-value>
              <xpath-hint/>
            </selection-settings>
          )
        )
        val xpCtrl = findControlByName(Control1).get
        assert(xpCtrl.attValueOpt("data-fb-choices-source").contains("xpath"))
        assert(xpCtrl.attValueOpt("data-fb-choices-detail").contains("tokenize('a,b', ',\\s{{0,1}}')"))

        // Switching back to Static List clears the design-time attributes
        FormBuilder.writeChoicesSettings(
          Control1,
          elemToNodeInfo(
            <selection-settings enabled="true">
              <choices-source>static</choices-source>
            </selection-settings>
          )
        )
        val staticCtrl = findControlByName(Control1).get
        assert(staticCtrl.attValueOpt("data-fb-choices-source").isEmpty)
        assert(staticCtrl.attValueOpt("data-fb-choices-detail").isEmpty)
      }
    }
  }
}
