/**
 * Copyright (C) 2014 Orbeon, Inc.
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

import org.orbeon.builder.rpc.FormBuilderRpcApiImpl
import org.orbeon.oxf.fr.FormRunner
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xml.TransformerUtils
import org.orbeon.oxf.xml.dom.Converter.*
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.NodeConversions
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import scala.xml.Elem

class ItemsetTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormBuilderSupport {

  val ItemsetsDoc = "oxf:/org/orbeon/oxf/fr/form-with-itemsets.xhtml"

  describe("Read and write control items") {
    it("must read and write itemsets") {
      withActionAndFBDoc(ItemsetsDoc) { implicit ctx =>

        def assertControl(controlName: String, expectedItems: Seq[Elem]): Unit = {

          import ctx.bindingIndex

          val actualItems =
            FormBuilder.getControlItemsGroupedByValue(controlName) map TransformerUtils.tinyTreeToOrbeonDom

          for ((expected, actual) <- expectedItems.zipAll(actualItems, null, null))
            assertXMLDocumentsIgnoreNamespacesInScope(expected.toDocument, actual)
        }

        // Read itemsets
        locally {
          val expectedDropdownItems = List(
            <item>
              <label lang="en">First choice</label>
              <hint lang="en"/>
              <label lang="fr">Premier choix</label>
              <hint lang="fr"/>
              <value>one</value>
            </item>,
            <item>
              <label lang="en">Second choice</label>
              <hint lang="en"/>
              <label lang="fr">Second choix</label>
              <hint lang="fr"/>
              <value>two</value>
            </item>,
            <item>
              <label lang="en">Third choice</label>
              <hint lang="en"/>
              <label lang="fr">Troisième choix</label>
              <hint lang="fr"/>
              <value>three</value>
            </item>
          )

          val expectedRadioItems = List(
            <item>
              <label lang="en">First choice</label>
              <hint  lang="en">Hint 1</hint>
              <label lang="fr">Premier choix</label>
              <hint  lang="fr">Suggestion 1</hint>
              <value>one</value>
            </item>,
            <item>
              <label lang="en">Second choice</label>
              <hint  lang="en">Hint 2</hint>
              <label lang="fr">Second choix</label>
              <hint  lang="fr">Suggestion 2</hint>
              <value>two</value>
            </item>,
            <item>
              <label lang="en">Third choice</label>
              <hint  lang="en">Hint 3</hint>
              <label lang="fr">Troisième choix</label>
              <hint  lang="fr">Suggestion 3</hint>
              <value>three</value>
            </item>
          )

          val controlNameExpected = List(
            "dropdown" -> expectedDropdownItems,
            "radios"   -> expectedRadioItems
          )

          for ((controlName, expected) <- controlNameExpected)
            assertControl(controlName, expected)
        }

        // Update itemsets
        locally {
          val newDropdownItems =
            <items>
              <item>
                <label lang="en">Third choice</label>
                <hint lang="en"/>
                <label lang="fr">Troisième choix</label>
                <hint lang="fr"/>
                <value>three</value>
              </item>
              <item>
                <label lang="en">First choice</label>
                <hint lang="en"/>
                <label lang="fr">Premier choix</label>
                <hint lang="fr"/>
                <value>one</value>
              </item>
              <item>
                <label lang="en">Fourth choice</label>
                <hint lang="en"/>
                <label lang="fr">Quatrième choix</label>
                <hint lang="fr"/>
                <value>four</value>
              </item>
            </items>

          val newRadioItems =
            <items>
              <item>
                <label lang="en">Third choice</label>
                <hint  lang="en">Hint 3</hint>
                <label lang="fr">Troisième choix</label>
                <hint  lang="fr">Suggestion 3</hint>
                <value>three</value>
              </item>
              <item>
                <label lang="en">First choice</label>
                <hint  lang="en">Hint 1</hint>
                <label lang="fr">Premier choix</label>
                <hint  lang="fr">Suggestion 1</hint>
                <value>one</value>
              </item>
              <item>
                <label lang="en">Fourth choice</label>
                <hint  lang="en">Hint 4</hint>
                <label lang="fr">Quatrième choix</label>
                <hint  lang="fr">Suggestion 4</hint>
                <value>four</value>
              </item>
            </items>

          val controlNameExpected = List(
            "dropdown" -> newDropdownItems,
            "radios"   -> newRadioItems
          )

          for ((controlName, expected) <- controlNameExpected) {
            FormBuilder.setControlItems(controlName, expected)
            assertControl(controlName, expected \ "item" collect { case e: scala.xml.Elem => e })
          }
        }
      }
    }
  }

  describe("Insert with multiple languages") {
    it(s"must insert itemset resources depending on language") {

      val itemTemplates = {
        val fbResourcesURL = "oxf:/forms/orbeon/builder/form/resources.xml"
        val fbResources = TransformerUtils.urlToTinyTree(fbResourcesURL).rootElement.child("resource")
        fbResources.map { resource =>
          val lang = resource.attValue("lang")
          val items = resource.child("template").child("items").child(*)
          lang -> items
        }.toMap
      }

      withActionAndFBDoc(TemplateWithSingleControlDoc) { implicit ctx =>

        val doc = ctx.formDefinitionRootElem
        ToolboxOps.selectFirstCellInContainer(ctx.bodyElem)

        // Add a new radio control, and return the resources that were created for that control
        def resourceForNewControl(): Elem = {

          // Add new control to the form
          val addedControl = {
            val selectionControls = TransformerUtils.urlToTinyTree("oxf:/forms/orbeon/builder/xbl/selection-select1-full.xbl")
            val selectionBindings = selectionControls.rootElement.child("binding")
            val radioBinding = selectionBindings.find(_.id == "fb-input-select1-full").get
            ToolboxOps.insertNewControl(radioBinding)
            doc.descendant("select1").last
          }

          // Extract from the resource the part just about this control
          val controlName = FormRunner.controlNameFromId(addedControl.id)
          <resources>{
            FormBuilder.resourcesRoot.child(*) map (resourceForLang =>
              <resource lang={resourceForLang.attValue("lang")}>{
                resourceForLang.child(controlName).child(*).map(nodeInfoToElem)
              }</resource>
            )
          }</resources>
        }

        def assertNewControlResources(expected: collection.Seq[(String, collection.Seq[NodeInfo])]): Unit = {
          val expectedResources =
            <resources>{
              expected map { case (lang, items) =>
                <resource lang={lang}>
                  <label/>
                  <hint/>
                  { items.map(nodeInfoToElem) }
                </resource>
              }
            }</resources>
          val actualResources = resourceForNewControl()
          assertXMLDocumentsIgnoreNamespacesInScope(expectedResources.toDocument, actualResources.toDocument)
        }

        // Editing a form in English; English placeholders are added
        XFormsAPI.setvalue(FormBuilder.currentResources /@ "lang", "en")
        assertNewControlResources(Seq("en" -> itemTemplates("en")))

        // Switch language to Japanese; since we don't have FB resources, English is used
        XFormsAPI.setvalue(FormBuilder.currentResources /@ "lang", "jp")
        assertNewControlResources(Seq("jp" -> itemTemplates("en")))

        // Switch language to French; French placeholders are added
        XFormsAPI.setvalue(FormBuilder.currentResources /@ "lang", "fr")
        assertNewControlResources(Seq("fr" -> itemTemplates("fr")))

        // Add English, in addition to French
        XFormsAPI.insert(
          into = FormBuilder.currentResources.parentUnsafe,
         origin = FormBuilder.currentResources
        )
        XFormsAPI.setvalue(FormBuilder.currentResources /@ "lang", "en")
        assertNewControlResources(Seq("fr" -> itemTemplates("fr"), "en" -> itemTemplates("en")))
      }
    }
  }

  describe("Parse TSV to items") {

    def compareItemsElemToNodeInfoElems(expected: Elem, actual: Seq[NodeInfo]): Unit = {
      expected
        .child
        .collect { case e: scala.xml.Elem => NodeConversions.elemToNodeInfo(e) }
        .zipAll(actual, null, null)
        .forall { case (expectedNode, actualNode) =>
          assertXMLElementsIgnoreNamespacesInScope(expectedNode, actualNode)
          true
        }
    }

    it("must parse 2-column TSV") {
      val tsv = "Label 1\tvalue1\nLabel 2\tvalue2"
      val result = FormBuilderRpcApiImpl.parseTsvToItems(tsv)
      val expected = <items>
        <item>
          <label>Label 1</label>
          <value>value1</value>
        </item>
        <item>
          <label>Label 2</label>
          <value>value2</value>
        </item>
      </items>

      compareItemsElemToNodeInfoElems(expected, result.getOrElse(Nil))
    }

    it("must parse 3-column TSV with hints") {
      val tsv = "Label 1\tvalue1\tHint 1\nLabel 2\tvalue2\tHint 2"
      val result = FormBuilderRpcApiImpl.parseTsvToItems(tsv)
      val expected = <items>
        <item>
          <label>Label 1</label>
          <value>value1</value>
          <hint>Hint 1</hint>
        </item>
        <item>
          <label>Label 2</label>
          <value>value2</value>
          <hint>Hint 2</hint>
        </item>
      </items>
      compareItemsElemToNodeInfoElems(expected, result.getOrElse(Nil))
    }

    it("must parse 1-level group headers in TSV when value and hint are blank") {
      val tsv = "Engineering\t\t\nFrontend\tfe\tUI team\nOperations\t\t\nFinance\tfin\t"
      val result = FormBuilderRpcApiImpl.parseTsvToItems(tsv)
      val expected = <items>
        <item group="true">
          <label>Engineering</label>
          <value/>
        </item>
        <item>
          <label>Frontend</label>
          <value>fe</value>
          <hint>UI team</hint>
        </item>
        <item group="true">
          <label>Operations</label>
          <value/>
        </item>
        <item>
          <label>Finance</label>
          <value>fin</value>
        </item>
      </items>
      compareItemsElemToNodeInfoElems(expected, result.getOrElse(Nil))
    }

    it("must return error element for invalid or empty TSV") {
      val tsv = "   \n  "
      val result = FormBuilderRpcApiImpl.parseTsvToItems(tsv)
      assert(result.isEmpty)
    }
  }

  describe("1-level grouped itemsets") {
    it("must write nested `<item>` groups, switch `xf:itemset/@ref` to `//item`, and round-trip across languages") {
      withActionAndFBDoc(ItemsetsDoc) { implicit ctx =>
        import ctx.bindingIndex

        val groupedItems =
          <items>
            <item group="true">
              <label lang="en">Data</label>
              <hint  lang="en"/>
              <label lang="fr">Données</label>
              <hint  lang="fr"/>
              <value/>
            </item>
            <item>
              <label lang="en">Save</label>
              <hint  lang="en">Persist data</hint>
              <label lang="fr">Enregistrer</label>
              <hint  lang="fr">Sauvegarder</hint>
              <value>save</value>
            </item>
            <item group="true">
              <label lang="en">Flow</label>
              <hint  lang="en"/>
              <label lang="fr">Flux</label>
              <hint  lang="fr"/>
              <value/>
            </item>
            <item>
              <label lang="en">Send</label>
              <hint  lang="en"/>
              <label lang="fr">Envoyer</label>
              <hint  lang="fr"/>
              <value>send</value>
            </item>
          </items>

        FormBuilder.setControlItems("dropdown", groupedItems)

        val dropdownControl = FormRunner.findControlByName("dropdown").get
        assert((dropdownControl / "*:itemset" /@ "ref").stringValue == "$form-resources/dropdown//item")

        val enHolder = FormBuilder.findResourceHolderForLang("dropdown", "en", FormBuilder.resourcesRoot).get
        assert((enHolder / "item").size == 2)
        assert(((enHolder / "item").head / "label").stringValue == "Data")
        assert(((enHolder / "item").head / "value").isEmpty)
        assert((((enHolder / "item").head / "item").head / "value").stringValue == "save")

        val roundTripped = FormBuilder.getControlItemsGroupedByValue("dropdown").map(TransformerUtils.tinyTreeToOrbeonDom)
        val expectedList = (groupedItems: NodeInfo) / "item" map TransformerUtils.tinyTreeToOrbeonDom
        assert(roundTripped.size == expectedList.size)
        for ((exp, act) <- expectedList.zip(roundTripped))
          assertXMLDocumentsIgnoreNamespacesInScope(exp, act)

        // Removing groups switches `xf:itemset/@ref` back to `/item`
        val flatAgain =
          <items>
            <item>
              <label lang="en">Save</label>
              <hint  lang="en"/>
              <label lang="fr">Enregistrer</label>
              <hint  lang="fr"/>
              <value>save</value>
            </item>
          </items>
        FormBuilder.setControlItems("dropdown", flatAgain)
        assert((dropdownControl / "*:itemset" /@ "ref").stringValue == "$form-resources/dropdown/item")
      }
    }
  }

  describe("Build control effective id") {
    it("must compute effective id from static id") {
      withActionAndFBDoc(ItemsetsDoc) { implicit ctx =>
        val staticId = "radios-control"
        val effectiveId = FormBuilderXPathApi.buildFormBuilderControlEffectiveIdOrEmpty(staticId)

        assert(effectiveId == "fb≡section-1-control≡grid-1-grid≡radios-control")

        // Dropdown control
        val dropdownEffectiveId = FormBuilderXPathApi.buildFormBuilderControlEffectiveIdOrEmpty("dropdown-control")
        assert(dropdownEffectiveId == "fb≡section-1-control≡grid-1-grid≡dropdown-control")

        // Unknown id returns static id
        val unknownId = FormBuilderXPathApi.buildFormBuilderControlEffectiveIdOrEmpty("non-existent-control")
        assert(unknownId == "non-existent-control")
      }
    }
  }
}
