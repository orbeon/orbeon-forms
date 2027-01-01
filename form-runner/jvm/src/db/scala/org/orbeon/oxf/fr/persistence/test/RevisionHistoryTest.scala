/**
 * Copyright (C) 2025 Orbeon, Inc.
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
package org.orbeon.oxf.fr.persistence.test

import cats.implicits.catsSyntaxOptionId
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.fr.AppForm
import org.orbeon.oxf.fr.FormRunnerPersistence.{DataXml, FormXhtml}
import org.orbeon.oxf.fr.Version.Specific
import org.orbeon.oxf.fr.persistence.db.Connect
import org.orbeon.oxf.fr.persistence.http.{HttpAssert, HttpCall}
import org.orbeon.oxf.http.StatusCode
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, XFormsSupport}
import org.orbeon.oxf.util.CoreUtils.BooleanOps
import org.orbeon.oxf.util.{ContentTypes, IndentedLogger, LoggerFactory, XPath}
import org.orbeon.oxf.xml.dom.Converter.ScalaElemConverterOps
import org.orbeon.scaxon.SimplePath.{NodeInfoOps, NodeInfoSeqOps}
import org.orbeon.xforms.XFormsCrossPlatformSupport
import org.scalatest.funspec.AnyFunSpecLike

import java.nio.charset.StandardCharsets
import scala.xml.NodeSeq


class RevisionHistoryTest
  extends DocumentTestBase
    with XFormsSupport
    with ResourceManagerSupport
    with AnyFunSpecLike {

  private implicit val Logger: IndentedLogger =
    new IndentedLogger(LoggerFactory.createLogger(classOf[RevisionHistoryTest]), true)

  describe("Revision History API") {

    it("must return revision history with diffs") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition") { (_, provider) =>

          val testForm = TestForm(provider, controls = Seq(TestForm.Control("Control")))
          val version  = Specific(1)

          testForm.putFormDefinition(version)

          val credentials = TestForm.credentials("john@example.org")

          // Initial form data (revision 1)
          val documentId = "test-doc-1"
          testForm.putSingleFormData(
            version        = version,
            id             = documentId,
            values         = Seq("Initial Value"),
            update         = false,
            credentialsOpt = credentials.some
          )

          // Revision 2
          testForm.putSingleFormData(
            version        = version,
            id             = documentId,
            values         = Seq("Updated Value"),
            update         = true,
            credentialsOpt = credentials.some
          )

          // Revision 3
          testForm.putSingleFormData(
            version        = version,
            id             = documentId,
            values         = Seq(""),
            update         = true,
            credentialsOpt = credentials.some
          )

          val historyUrl = s"history/${provider.entryName}/${HttpCall.DefaultFormName}/$documentId"

          // Test 1: get revision history with diffs
          val historyResponse = HttpCall.get(
            url     = historyUrl + "?page-number=1&page-size=10&include-diffs=true&lang=en",
            version = version
          )

          assert(historyResponse._1 == StatusCode.Ok)

          val historyDoc = XFormsCrossPlatformSupport.stringToTinyTree(
            configuration  = XPath.GlobalConfiguration,
            string         = new String(historyResponse._3.get, StandardCharsets.UTF_8),
            handleXInclude = false,
            handleLexical  = false
          )

          val documents = historyDoc.rootElement / "document"
          assert(documents.size == 3)

          // Check value change from "Updated Value" to "" (revision 2 to 3)
          val newestDoc     = documents.head
          val newestDiffs   = newestDoc / "diffs" / "diff"

          assert(newestDiffs.size == 1)

          val newestDiffOpt = newestDiffs.find(_.attValue("type") == "value-changed")

          assert(newestDiffOpt.isDefined)
          assert((newestDiffOpt.get / "from").headOption.map(_.stringValue).contains("Updated Value"))
          assert((newestDiffOpt.get / "to"  ).headOption.map(_.stringValue).contains(""))

          // Test 2: get diff between specific revisions (revision 1 to 2)
          val olderTime = documents(2).attValue("modified-time")
          val newerTime = documents(1).attValue("modified-time")

          val diffResponse = HttpCall.get(
            url     = historyUrl + s"/diff?form-version=1&older-modified-time=$olderTime&newer-modified-time=$newerTime&lang=en",
            version = version
          )

          assert(diffResponse._1 == StatusCode.Ok)

          val diffDoc = XFormsCrossPlatformSupport.stringToTinyTree(
            configuration  = XPath.GlobalConfiguration,
            string         = new String(diffResponse._3.get, StandardCharsets.UTF_8),
            handleXInclude = false,
            handleLexical  = false
          )

          // Check value change from "Initial Value" to "Updated Value" (revision 1 to 2)
          val diffs   = diffDoc.rootElement / "diff"

          assert(diffs.size == 1)

          val diffOpt = diffs.find(_.attValue("type") == "value-changed")

          assert(diffOpt.isDefined)
          assert((diffOpt.get / "from").headOption.map(_.stringValue).contains("Initial Value"))
          assert((diffOpt.get / "to"  ).headOption.map(_.stringValue).contains("Updated Value"))
        }
      }
    }

    it("must return revision history with workflow stage changes") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition") { (_, provider) =>

          val testForm = TestForm(provider, controls = Seq(TestForm.Control("Control")))
          val version  = Specific(1)

          testForm.putFormDefinition(version)

          val credentials = TestForm.credentials("john@example.org")
          val documentId  = "test-doc-stage"

          // Revision 1: initial data, stage = "draft"
          testForm.putSingleFormData(
            version          = version,
            id               = documentId,
            values           = Seq("Value 1"),
            update           = false,
            credentialsOpt   = credentials.some,
            workflowStageOpt = "draft".some
          )

          // Revision 2: updated data ("Value 2"), stage = "review" (both value and stage changed)
          testForm.putSingleFormData(
            version          = version,
            id               = documentId,
            values           = Seq("Value 2"),
            update           = true,
            credentialsOpt   = credentials.some,
            workflowStageOpt = "review".some
          )

          // Revision 3: same data ("Value 2"), stage = "approved" (stage changed ONLY, no value change)
          testForm.putSingleFormData(
            version          = version,
            id               = documentId,
            values           = Seq("Value 2"),
            update           = true,
            credentialsOpt   = credentials.some,
            workflowStageOpt = "approved".some
          )

          // Revision 4: updated data ("Value 3"), stage = "approved" (value changed ONLY, no stage change)
          testForm.putSingleFormData(
            version          = version,
            id               = documentId,
            values           = Seq("Value 3"),
            update           = true,
            credentialsOpt   = credentials.some,
            workflowStageOpt = "approved".some
          )

          // Revision 5: same data ("Value 3"), stage cleared to None
          testForm.putSingleFormData(
            version          = version,
            id               = documentId,
            values           = Seq("Value 3"),
            update           = true,
            credentialsOpt   = credentials.some,
            workflowStageOpt = None
          )

          val historyUrl = s"history/${provider.entryName}/${HttpCall.DefaultFormName}/$documentId"

          // Test 1: get revision history with diffs
          val historyResponse = HttpCall.get(
            url     = historyUrl + "?page-number=1&page-size=10&include-diffs=true&lang=en",
            version = version
          )

          assert(historyResponse._1 == StatusCode.Ok)

          val historyDoc = XFormsCrossPlatformSupport.stringToTinyTree(
            configuration  = XPath.GlobalConfiguration,
            string         = new String(historyResponse._3.get, StandardCharsets.UTF_8),
            handleXInclude = false,
            handleLexical  = false
          )

          val documents = historyDoc.rootElement / "document"
          assert(documents.size == 5)

          // Check stages on documents
          assert(documents(0).attValueOpt("stage").isEmpty)
          assert(documents(1).attValueOpt("stage").contains("approved"))
          assert(documents(2).attValueOpt("stage").contains("approved"))
          assert(documents(3).attValueOpt("stage").contains("review"))
          assert(documents(4).attValueOpt("stage").contains("draft"))

          // Revision 5 (documents(0)): stage cleared ("approved" -> "")
          val rev5Diffs = documents(0) / "diffs" / "diff"
          assert(!rev5Diffs.exists(_.attValue("type") == "value-changed"))
          val rev5StageDiffOpt = rev5Diffs.find(_.attValue("type") == "workflow-stage-changed")
          assert(rev5StageDiffOpt.isDefined)
          assert((rev5StageDiffOpt.get / "from").headOption.map(_.stringValue).contains("approved"))
          assert((rev5StageDiffOpt.get / "to"  ).headOption.map(_.stringValue).contains(""))

          // Revision 4 (documents(1)): value changed, no stage changed
          val rev4Diffs = documents(1) / "diffs" / "diff"
          assert(rev4Diffs.exists(_.attValue("type") == "value-changed"))
          assert(!rev4Diffs.exists(_.attValue("type") == "workflow-stage-changed"))

          // Revision 3 (documents(2)): stage changed from "review" to "approved", no value change
          val rev3Diffs = documents(2) / "diffs" / "diff"
          assert(!rev3Diffs.exists(_.attValue("type") == "value-changed"))
          val rev3StageDiffOpt = rev3Diffs.find(_.attValue("type") == "workflow-stage-changed")
          assert(rev3StageDiffOpt.isDefined)
          assert((rev3StageDiffOpt.get / "from").headOption.map(_.stringValue).contains("review"))
          assert((rev3StageDiffOpt.get / "to"  ).headOption.map(_.stringValue).contains("approved"))

          // Revision 2 (documents(3)): both stage changed (draft -> review) and value changed (Value 1 -> Value 2)
          val rev2Diffs = documents(3) / "diffs" / "diff"
          val rev2StageDiffOpt = rev2Diffs.find(_.attValue("type") == "workflow-stage-changed")
          assert(rev2StageDiffOpt.isDefined)
          assert((rev2StageDiffOpt.get / "from").headOption.map(_.stringValue).contains("draft"))
          assert((rev2StageDiffOpt.get / "to"  ).headOption.map(_.stringValue).contains("review"))
          val rev2ValueDiffOpt = rev2Diffs.find(_.attValue("type") == "value-changed")
          assert(rev2ValueDiffOpt.isDefined)
          assert((rev2ValueDiffOpt.get / "from").headOption.map(_.stringValue).contains("Value 1"))
          assert((rev2ValueDiffOpt.get / "to"  ).headOption.map(_.stringValue).contains("Value 2"))

          // Test 2: standalone diff API between revision 2 and revision 3 (stage change only)
          val rev2Time = documents(3).attValue("modified-time")
          val rev3Time = documents(2).attValue("modified-time")

          val diffResponse = HttpCall.get(
            url     = historyUrl + s"/diff?form-version=1&older-modified-time=$rev2Time&newer-modified-time=$rev3Time&lang=en",
            version = version
          )

          assert(diffResponse._1 == StatusCode.Ok)

          val diffDoc = XFormsCrossPlatformSupport.stringToTinyTree(
            configuration  = XPath.GlobalConfiguration,
            string         = new String(diffResponse._3.get, StandardCharsets.UTF_8),
            handleXInclude = false,
            handleLexical  = false
          )

          val diffs = diffDoc.rootElement / "diff"
          assert(diffs.size == 1)
          val stageDiffOpt = diffs.find(_.attValue("type") == "workflow-stage-changed")
          assert(stageDiffOpt.isDefined)
          assert((stageDiffOpt.get / "from").headOption.map(_.stringValue).contains("review"))
          assert((stageDiffOpt.get / "to"  ).headOption.map(_.stringValue).contains("approved"))

          // Test 3: standalone diff API between revision 4 and revision 5 (stage cleared)
          val rev4Time = documents(1).attValue("modified-time")
          val rev5Time = documents(0).attValue("modified-time")

          val diffResponse2 = HttpCall.get(
            url     = historyUrl + s"/diff?form-version=1&older-modified-time=$rev4Time&newer-modified-time=$rev5Time&lang=en",
            version = version
          )

          assert(diffResponse2._1 == StatusCode.Ok)

          val diffDoc2 = XFormsCrossPlatformSupport.stringToTinyTree(
            configuration  = XPath.GlobalConfiguration,
            string         = new String(diffResponse2._3.get, StandardCharsets.UTF_8),
            handleXInclude = false,
            handleLexical  = false
          )

          val diffs2 = diffDoc2.rootElement / "diff"
          assert(diffs2.size == 1)
          val stageDiffOpt2 = diffs2.find(_.attValue("type") == "workflow-stage-changed")
          assert(stageDiffOpt2.isDefined)
          assert((stageDiffOpt2.get / "from").headOption.map(_.stringValue).contains("approved"))
          assert((stageDiffOpt2.get / "to"  ).headOption.map(_.stringValue).contains(""))
        }
      }
    }

    it("must return revision history with diffs for section templates") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition with section templates") { (_, provider) =>

          val formName    = "section-template-history"
          val appForm     = AppForm(provider.entryName, formName)
          val version     = Specific(1)
          val credentials = TestForm.credentials("john@example.org")
          val documentId  = "test-doc-section-templates"

          val formDefinitionElem =
            <xh:html
                xmlns:xh="http://www.w3.org/1999/xhtml"
                xmlns:xf="http://www.w3.org/2002/xforms"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
                xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
                xmlns:xbl="http://www.w3.org/ns/xbl"
                xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
              <xh:head>
                <xh:title>Section Template History</xh:title>
                <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
                  <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
                    <form>
                      <main-section>
                        <grid-main>
                          <reference/>
                        </grid-main>
                      </main-section>
                      <billing-address>
                        <grid-1>
                          <city/>
                          <instructions/>
                        </grid-1>
                        <delivery-notes>
                          <delivery-notes-iteration>
                            <note/>
                          </delivery-notes-iteration>
                        </delivery-notes>
                      </billing-address>
                      <shipping-address>
                        <grid-1>
                          <city/>
                          <instructions/>
                        </grid-1>
                        <delivery-notes>
                          <delivery-notes-iteration>
                            <note/>
                          </delivery-notes-iteration>
                        </delivery-notes>
                      </shipping-address>
                      <other-addresses>
                        <other-addresses-iteration>
                          <grid-1>
                            <city/>
                            <instructions/>
                          </grid-1>
                          <delivery-notes/>
                        </other-addresses-iteration>
                      </other-addresses>
                    </form>
                  </xf:instance>
                  <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                    <xf:bind id="main-section-bind" name="main-section" ref="main-section">
                      <xf:bind id="grid-main-bind" name="grid-main" ref="grid-main">
                        <xf:bind id="reference-bind" name="reference" ref="reference"/>
                      </xf:bind>
                    </xf:bind>
                    <xf:bind id="billing-address-bind" name="billing-address" ref="billing-address"/>
                    <xf:bind id="shipping-address-bind" name="shipping-address" ref="shipping-address"/>
                    <xf:bind id="other-addresses-bind" name="other-addresses" ref="other-addresses">
                      <xf:bind id="other-addresses-iteration-bind" name="other-addresses-iteration" ref="other-addresses-iteration"/>
                    </xf:bind>
                  </xf:bind>
                  <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                    <metadata>
                      <application-name>{appForm.app}</application-name>
                      <form-name>{appForm.form}</form-name>
                      <title xml:lang="en">Section Template History</title>
                      <title xml:lang="fr">Historique modèles de section</title>
                      <title xml:lang="es">Historial plantillas de sección</title>
                      <created-with-version>2025.1-SNAPSHOT PE</created-with-version>
                      <updated-with-version>2025.1-SNAPSHOT PE</updated-with-version>
                      <migration version="4.8.0">{"""[{"path":"billing-address/delivery-notes","iteration-name":"delivery-notes-iteration"},{"path":"shipping-address/delivery-notes","iteration-name":"delivery-notes-iteration"}]"""}</migration>
                      <migration version="2019.1.0">{"""{"migrations":[{"containerPath":[{"value":"main-section"}],"newGridElem":{"value":"grid-main"},"afterElem":null,"content":[{"value":"reference"}],"topLevel":true},{"containerPath":[{"value":"billing-address"}],"newGridElem":{"value":"grid-1"},"afterElem":null,"content":[{"value":"city"},{"value":"instructions"}],"topLevel":false},{"containerPath":[{"value":"shipping-address"}],"newGridElem":{"value":"grid-1"},"afterElem":null,"content":[{"value":"city"},{"value":"instructions"}],"topLevel":false}]}"""}</migration>
                    </metadata>
                  </xf:instance>
                  <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
                    <attachments/>
                  </xf:instance>
                  <xf:instance id="fr-form-resources" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                    <resources>
                      <resource xml:lang="en">
                        <main-section><label>Main</label></main-section>
                        <reference><label>Reference</label><hint/></reference>
                        <billing-address><label>Billing Address</label></billing-address>
                        <shipping-address><label>Shipping Address</label></shipping-address>
                        <other-addresses><label>Other Addresses</label></other-addresses>
                      </resource>
                      <resource xml:lang="fr">
                        <main-section><label>Principal</label></main-section>
                        <reference><label>Référence</label><hint/></reference>
                        <billing-address><label>Adresse de facturation</label></billing-address>
                        <shipping-address><label>Adresse de livraison</label></shipping-address>
                        <other-addresses><label>Autres adresses</label></other-addresses>
                      </resource>
                      <resource xml:lang="es">
                        <main-section><label>Principal</label></main-section>
                        <reference><label>Referencia</label><hint/></reference>
                        <billing-address><label>Dirección de facturación</label></billing-address>
                        <shipping-address><label>Dirección de envío</label></shipping-address>
                        <other-addresses><label>Otras direcciones</label></other-addresses>
                      </resource>
                    </resources>
                  </xf:instance>
                  <xf:instance id="other-addresses-template" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                    <other-addresses-iteration/>
                  </xf:instance>
                </xf:model>
                <xbl:xbl>
                  <xbl:binding id="acme-address-component" element="component|address" class="fr-section-component">
                    <xbl:implementation>
                      <xf:model id="address-model">
                        <xf:instance id="fr-form-template">
                          <address>
                            <grid-1>
                              <city/>
                              <instructions/>
                            </grid-1>
                            <delivery-notes>
                              <delivery-notes-iteration>
                                <note/>
                              </delivery-notes-iteration>
                            </delivery-notes>
                          </address>
                        </xf:instance>
                        <xf:instance id="delivery-notes-template" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                          <delivery-notes-iteration>
                            <note/>
                          </delivery-notes-iteration>
                        </xf:instance>
                        <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                          <xf:bind id="grid-1-bind" name="grid-1" ref="grid-1">
                            <xf:bind id="city-bind" name="city" ref="city"/>
                            <xf:bind id="instructions-bind" name="instructions" ref="instructions"/>
                          </xf:bind>
                          <xf:bind id="delivery-notes-bind" name="delivery-notes" ref="delivery-notes">
                            <xf:bind id="delivery-notes-iteration-bind" name="delivery-notes-iteration" ref="delivery-notes-iteration">
                              <xf:bind id="note-bind" name="note" ref="note"/>
                            </xf:bind>
                          </xf:bind>
                        </xf:bind>
                        <!-- Only `en` and `fr` (no `es`) to also test section-template language fallback -->
                        <xf:instance id="fr-form-resources" xxf:readonly="true">
                          <resources>
                            <resource xml:lang="en">
                              <address><label>Address</label></address>
                              <city><label>City</label><hint/></city>
                              <instructions><label>&lt;b&gt;Instructions&lt;/b&gt;</label><hint/></instructions>
                              <note><label>Note</label><hint/></note>
                            </resource>
                            <resource xml:lang="fr">
                              <address><label>Adresse</label></address>
                              <city><label>Ville</label><hint/></city>
                              <instructions><label>&lt;b&gt;Consignes&lt;/b&gt;</label><hint/></instructions>
                              <note><label>Remarque</label><hint/></note>
                            </resource>
                          </resources>
                        </xf:instance>
                      </xf:model>
                    </xbl:implementation>
                    <xbl:template>
                      <xf:group appearance="xxf:internal" model="address-model" id="fr-section-template-view">
                        <fr:grid id="grid-1-grid" bind="grid-1-bind">
                          <fr:c x="1" y="1" w="6">
                            <xf:input id="city-control" bind="city-bind">
                              <xf:label ref="$form-resources/city/label"/>
                            </xf:input>
                          </fr:c>
                          <fr:c x="7" y="1" w="6">
                            <xf:input id="instructions-control" bind="instructions-bind">
                              <xf:label ref="$form-resources/instructions/label" mediatype="text/html"/>
                            </xf:input>
                          </fr:c>
                        </fr:grid>
                        <fr:grid id="delivery-notes-grid" bind="delivery-notes-bind" repeat="content" min="1" template="instance('delivery-notes-template')">
                          <fr:c x="1" y="1" w="12">
                            <xf:input id="note-control" bind="note-bind">
                              <xf:label ref="$form-resources/note/label"/>
                            </xf:input>
                          </fr:c>
                        </fr:grid>
                      </xf:group>
                    </xbl:template>
                  </xbl:binding>
                </xbl:xbl>
              </xh:head>
              <xh:body>
                <fr:view>
                  <fr:body>
                    <fr:section id="main-section-section" bind="main-section-bind">
                      <xf:label ref="$form-resources/main-section/label"/>
                      <fr:grid id="grid-main-grid" bind="grid-main-bind">
                        <fr:c x="1" y="1" w="12">
                          <xf:input id="reference-control" bind="reference-bind">
                            <xf:label ref="$form-resources/reference/label"/>
                          </xf:input>
                        </fr:c>
                      </fr:grid>
                    </fr:section>
                    <fr:section id="billing-address-section" bind="billing-address-bind">
                      <xf:label ref="$form-resources/billing-address/label"/>
                      <component:address id="billing-address-content-control"/>
                    </fr:section>
                    <fr:section id="shipping-address-section" bind="shipping-address-bind">
                      <xf:label ref="$form-resources/shipping-address/label"/>
                      <component:address id="shipping-address-content-control"/>
                    </fr:section>
                    <fr:section id="other-addresses-section" bind="other-addresses-bind" repeat="content" min="1" template="instance('other-addresses-template')">
                      <xf:label ref="$form-resources/other-addresses/label"/>
                      <component:address id="other-addresses-content-control"/>
                    </fr:section>
                  </fr:body>
                </fr:view>
              </xh:body>
            </xh:html>

          HttpAssert.put(
            url          = HttpCall.crudURLPrefix(appForm) + s"form/$FormXhtml",
            version      = version,
            body         = HttpCall.XML(formDefinitionElem.toDocument),
            expectedCode = StatusCode.Created,
            credentials  = credentials.some
          )

          def putData(dataElem: scala.xml.Elem, update: Boolean): Unit =
            HttpAssert.put(
              url          = HttpCall.crudURLPrefix(appForm) + s"data/$documentId/$DataXml",
              version      = version,
              body         = HttpCall.XML(dataElem.toDocument),
              expectedCode = if (update) StatusCode.NoContent else StatusCode.Created,
              credentials  = credentials.some
            )

          // Revision 1 (initial, stored in 4.0.0 format)
          putData(
            <form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0">
              <main-section>
                <reference>REF-1</reference>
              </main-section>
              <billing-address>
                <city>San Francisco</city>
                <instructions>Call first</instructions>
                <delivery-notes>
                  <note>Gate code 1234</note>
                </delivery-notes>
              </billing-address>
              <shipping-address>
                <city>San Francisco</city>
                <instructions/>
                <delivery-notes>
                  <note>Side door</note>
                </delivery-notes>
                <delivery-notes>
                  <note>Fragile</note>
                </delivery-notes>
              </shipping-address>
              <other-addresses>
                <other-addresses-iteration>
                  <grid-1>
                    <city>Boston</city>
                    <instructions/>
                  </grid-1>
                  <delivery-notes/>
                </other-addresses-iteration>
              </other-addresses>
            </form>,
            update = false
          )

          // Revision 2: changes across top-level, both non-repeated section templates (including identical transition),
          // repeated grids inside section templates, and repeated section template
          putData(
            <form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0">
              <main-section>
                <reference>REF-2</reference>
              </main-section>
              <billing-address>
                <city>Oakland</city>
                <instructions>Text on arrival</instructions>
                <delivery-notes>
                  <note>Gate code 5678</note>
                </delivery-notes>
                <delivery-notes>
                  <note>Ring twice</note>
                </delivery-notes>
              </billing-address>
              <shipping-address>
                <city>Oakland</city>
                <instructions/>
                <delivery-notes>
                  <note>Side door</note>
                </delivery-notes>
              </shipping-address>
              <other-addresses>
                <other-addresses-iteration>
                  <grid-1>
                    <city>Cambridge</city>
                    <instructions/>
                  </grid-1>
                  <delivery-notes/>
                </other-addresses-iteration>
                <other-addresses-iteration>
                  <grid-1>
                    <city>Somerville</city>
                    <instructions/>
                  </grid-1>
                  <delivery-notes/>
                </other-addresses-iteration>
              </other-addresses>
            </form>,
            update = true
          )

          // Revision 3: clear billing city and remove an iteration from repeated section template
          putData(
            <form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0">
              <main-section>
                <reference>REF-2</reference>
              </main-section>
              <billing-address>
                <city/>
                <instructions>Text on arrival</instructions>
                <delivery-notes>
                  <note>Gate code 5678</note>
                </delivery-notes>
                <delivery-notes>
                  <note>Ring twice</note>
                </delivery-notes>
              </billing-address>
              <shipping-address>
                <city>Oakland</city>
                <instructions/>
                <delivery-notes>
                  <note>Side door</note>
                </delivery-notes>
              </shipping-address>
              <other-addresses>
                <other-addresses-iteration>
                  <grid-1>
                    <city>Cambridge</city>
                    <instructions/>
                  </grid-1>
                  <delivery-notes/>
                </other-addresses-iteration>
              </other-addresses>
            </form>,
            update = true
          )

          val historyUrl = s"history/${appForm.app}/${appForm.form}/$documentId"

          // Test 1: Revision History API with `include-diffs=true&lang=en`
          val historyResponse = HttpCall.get(
            url     = historyUrl + "?page-number=1&page-size=10&include-diffs=true&lang=en",
            version = version
          )

          assert(historyResponse._1 == StatusCode.Ok)

          val historyDoc = XFormsCrossPlatformSupport.stringToTinyTree(
            configuration  = XPath.GlobalConfiguration,
            string         = new String(historyResponse._3.get, StandardCharsets.UTF_8),
            handleXInclude = false,
            handleLexical  = false
          )

          val documents = historyDoc.rootElement / "document"
          assert(documents.size == 3)

          def summarizeDiffs(diffNodes: collection.Seq[org.orbeon.saxon.om.NodeInfo]): List[(String, Option[String], Option[String], Option[String], Option[String], Option[String], Option[String], Option[String])] =
            diffNodes.toList.map { d =>
              val labelOpt     = (d / "label").headOption
              val mediatypeOpt = labelOpt.flatMap(_.attValueOpt("mediatype"))
              (
                d.attValue("type"),
                d.attValueOpt("name"),
                d.attValueOpt("section-name"),
                d.attValueOpt("count"),
                labelOpt.map(_.stringValue),
                mediatypeOpt,
                (d / "from").headOption.map(_.stringValue),
                (d / "to"  ).headOption.map(_.stringValue)
              )
            }

          // Revision 3 (newest, `documents(0)`)
          val rev3Expected = List(
            ("value-changed",     Some("city"),            Some("billing-address"), None,      Some("City"),            None, Some("Oakland"), Some("")),
            ("iteration-removed", Some("other-addresses"), None,                    Some("1"), Some("Other Addresses"), None, None,            None),
          )
          assert(summarizeDiffs(documents(0) / "diffs" / "diff") == rev3Expected)

          // Revision 2 (`documents(1)`)
          val rev2ExpectedEn = List(
            ("value-changed",     Some("reference"),       None,                     None,      Some("Reference"),              None,                                Some("REF-1"),          Some("REF-2")),
            ("value-changed",     Some("city"),            Some("billing-address"),  None,      Some("City"),                   None,                                Some("San Francisco"),  Some("Oakland")),
            ("value-changed",     Some("instructions"),    Some("billing-address"),  None,      Some("<b>Instructions</b>"),    Some(ContentTypes.HtmlContentType),  Some("Call first"),     Some("Text on arrival")),
            ("iteration-added",   Some("delivery-notes"),  Some("billing-address"),  Some("1"), None,                           None,                                None,                   None),
            ("value-changed",     Some("note"),            Some("billing-address"),  None,      Some("Note"),                   None,                                Some("Gate code 1234"), Some("Gate code 5678")),
            ("value-changed",     Some("city"),            Some("shipping-address"), None,      Some("City"),                   None,                                Some("San Francisco"),  Some("Oakland")),
            ("iteration-removed", Some("delivery-notes"),  Some("shipping-address"), Some("1"), None,                           None,                                None,                   None),
            ("iteration-added",   Some("other-addresses"), None,                     Some("1"), Some("Other Addresses"),        None,                                None,                   None),
            ("value-changed",     Some("city"),            Some("other-addresses"),  None,      Some("City"),                   None,                                Some("Boston"),         Some("Cambridge")),
          )
          assert(summarizeDiffs(documents(1) / "diffs" / "diff") == rev2ExpectedEn)

          val rev1Time = documents(2).attValue("modified-time")
          val rev2Time = documents(1).attValue("modified-time")

          // Test 2: Revision Diff API with `lang=fr` (both main form and section template have `fr`)
          val diffFrResponse = HttpCall.get(
            url     = historyUrl + s"/diff?form-version=1&older-modified-time=$rev1Time&newer-modified-time=$rev2Time&lang=fr",
            version = version
          )
          assert(diffFrResponse._1 == StatusCode.Ok)

          val diffFrDoc = XFormsCrossPlatformSupport.stringToTinyTree(
            configuration  = XPath.GlobalConfiguration,
            string         = new String(diffFrResponse._3.get, StandardCharsets.UTF_8),
            handleXInclude = false,
            handleLexical  = false
          )

          val rev2ExpectedFr = List(
            ("value-changed",     Some("reference"),       None,                     None,      Some("Référence"),            None,                                Some("REF-1"),          Some("REF-2")),
            ("value-changed",     Some("city"),            Some("billing-address"),  None,      Some("Ville"),                None,                                Some("San Francisco"),  Some("Oakland")),
            ("value-changed",     Some("instructions"),    Some("billing-address"),  None,      Some("<b>Consignes</b>"),     Some(ContentTypes.HtmlContentType),  Some("Call first"),     Some("Text on arrival")),
            ("iteration-added",   Some("delivery-notes"),  Some("billing-address"),  Some("1"), None,                         None,                                None,                   None),
            ("value-changed",     Some("note"),            Some("billing-address"),  None,      Some("Remarque"),             None,                                Some("Gate code 1234"), Some("Gate code 5678")),
            ("value-changed",     Some("city"),            Some("shipping-address"), None,      Some("Ville"),                None,                                Some("San Francisco"),  Some("Oakland")),
            ("iteration-removed", Some("delivery-notes"),  Some("shipping-address"), Some("1"), None,                         None,                                None,                   None),
            ("iteration-added",   Some("other-addresses"), None,                     Some("1"), Some("Autres adresses"),      None,                                None,                   None),
            ("value-changed",     Some("city"),            Some("other-addresses"),  None,      Some("Ville"),                None,                                Some("Boston"),         Some("Cambridge")),
          )
          assert(summarizeDiffs(diffFrDoc.rootElement / "diff") == rev2ExpectedFr)

          // Test 3: Revision Diff API with `lang=es` (main form has `es`, section template falls back to first resource `en`)
          val diffEsResponse = HttpCall.get(
            url     = historyUrl + s"/diff?form-version=1&older-modified-time=$rev1Time&newer-modified-time=$rev2Time&lang=es",
            version = version
          )
          assert(diffEsResponse._1 == StatusCode.Ok)

          val diffEsDoc = XFormsCrossPlatformSupport.stringToTinyTree(
            configuration  = XPath.GlobalConfiguration,
            string         = new String(diffEsResponse._3.get, StandardCharsets.UTF_8),
            handleXInclude = false,
            handleLexical  = false
          )

          val esLabelsByTarget = (diffEsDoc.rootElement / "diff").map { d =>
            (d.attValueOpt("name"), d.attValueOpt("section-name")) -> (d / "label").headOption.map(_.stringValue)
          }.toMap

          assert(esLabelsByTarget((Some("reference"),       None))                    .contains("Referencia"))
          assert(esLabelsByTarget((Some("other-addresses"), None))                    .contains("Otras direcciones"))
          assert(esLabelsByTarget((Some("city"),            Some("billing-address"))) .contains("City"))
          assert(esLabelsByTarget((Some("note"),            Some("billing-address"))) .contains("Note"))
        }
      }
    }

    it("must omit values in diffs for confidential, graphical, hidden, and attachment controls (#7356)") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition") { (_, provider) =>

          val appForm    = AppForm(provider.entryName, "redacted-diffs-form")
          val version    = Specific(1)
          val documentId = "test-doc-redacted"

          val redactedNames =
            List("password", "ssn", "hidden") :::
              Version.isPE.list("signature")  :::
              List("wpaint", "attachment", "attachments")
          val allControlNames = "name" :: redactedNames
          val migrationJson   =
            s"""{"migrations":[{"containerPath":[{"value":"section-1"}],"newGridElem":{"value":"grid-1"},"afterElem":null,"content":[${allControlNames.map(n => s"""{"value":"$n"}""").mkString(",")}],"topLevel":true}]}"""

          val formDef =
            <xh:html
              xmlns:xh="http://www.w3.org/1999/xhtml"
              xmlns:xf="http://www.w3.org/2002/xforms"
              xmlns:xs="http://www.w3.org/2001/XMLSchema"
              xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
              xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
              <xh:head>
                <xf:model id="fr-form-model" xxf:expose-xpath-types="true">
                  <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
                    <form>
                      <section-1>
                        <grid-1>
                          <name/>
                          <password/>
                          <ssn/>
                          <hidden/>
                          {if (Version.isPE) <signature/> else NodeSeq.Empty}
                          <wpaint>
                            <image filename="" mediatype="" size=""/>
                            <annotation/>
                          </wpaint>
                          <attachment filename="" mediatype="" size=""/>
                          <attachments/>
                        </grid-1>
                      </section-1>
                    </form>
                  </xf:instance>
                  <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                    <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                      <xf:bind id="grid-1-bind" name="grid-1" ref="grid-1">
                        <xf:bind id="name-bind"        name="name"        ref="name"/>
                        <xf:bind id="password-bind"    name="password"    ref="password"/>
                        <xf:bind id="ssn-bind"         name="ssn"         ref="ssn"/>
                        <xf:bind id="hidden-bind"      name="hidden"      ref="hidden"/>
                        {if (Version.isPE) <xf:bind id="signature-bind" name="signature" ref="signature" type="xf:anyURI"/> else NodeSeq.Empty}
                        <xf:bind id="wpaint-bind"      name="wpaint"      ref="wpaint"/>
                        <xf:bind id="attachment-bind"  name="attachment"  ref="attachment"  type="xf:anyURI"/>
                        <xf:bind id="attachments-bind" name="attachments" ref="attachments"/>
                      </xf:bind>
                    </xf:bind>
                  </xf:bind>
                  <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                    <metadata>
                      <application-name>{appForm.app}</application-name>
                      <form-name>{appForm.form}</form-name>
                      <title xml:lang="en">Redacted Diffs Form</title>
                      <migration version="2019.1.0">{migrationJson}</migration>
                    </metadata>
                  </xf:instance>
                  <xf:instance id="fr-form-resources" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                    <resources>
                      <resource xml:lang="en">
                        <section-1><label>Section 1</label></section-1>
                        <name><label>Name</label></name>
                        <password><label>Password</label></password>
                        <ssn><label>SSN</label></ssn>
                        <hidden><label>Hidden</label></hidden>
                        {if (Version.isPE) <signature><label>Signature</label></signature> else NodeSeq.Empty}
                        <wpaint><label>Image Annotation</label></wpaint>
                        <attachment><label>Attachment</label></attachment>
                        <attachments><label>Attachments</label></attachments>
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
                      <fr:grid id="grid-1-grid" bind="grid-1-bind">
                        <fr:c x="1" y="1" w="12">
                          <xf:input id="name-control" bind="name-bind">
                            <xf:label ref="$form-resources/name/label"/>
                          </xf:input>
                          <xf:secret id="password-control" bind="password-bind">
                            <xf:label ref="$form-resources/password/label"/>
                          </xf:secret>
                          <fr:us-ssn id="ssn-control" bind="ssn-bind">
                            <xf:label ref="$form-resources/ssn/label"/>
                          </fr:us-ssn>
                          <fr:hidden id="hidden-control" bind="hidden-bind">
                            <xf:label ref="$form-resources/hidden/label"/>
                          </fr:hidden>
                          {
                            if (Version.isPE)
                              <fr:handwritten-signature id="signature-control" bind="signature-bind">
                                <xf:label ref="$form-resources/signature/label"/>
                              </fr:handwritten-signature>
                            else
                              NodeSeq.Empty
                          }
                          <fr:wpaint id="wpaint-control" bind="wpaint-bind">
                            <xf:label ref="$form-resources/wpaint/label"/>
                          </fr:wpaint>
                          <fr:attachment id="attachment-control" bind="attachment-bind" class="fr-attachment">
                            <xf:label ref="$form-resources/attachment/label"/>
                          </fr:attachment>
                          <fr:attachment id="attachments-control" bind="attachments-bind" multiple="true" class="fr-attachment">
                            <xf:label ref="$form-resources/attachments/label"/>
                          </fr:attachment>
                        </fr:c>
                      </fr:grid>
                    </fr:section>
                  </fr:body>
                </fr:view>
              </xh:body>
            </xh:html>

          HttpAssert.put(
            url          = HttpCall.crudURLPrefix(appForm) + s"form/$FormXhtml",
            version      = version,
            body         = HttpCall.XML(formDef.toDocument),
            expectedCode = StatusCode.Created
          )

          val credentials = TestForm.credentials("john@example.org")
          val dataUrl     = HttpCall.crudURLPrefix(appForm) + s"data/$documentId/$DataXml"

          val rev1Data =
            <form>
              <section-1>
                <name>Alice</name>
                <password>secret-1</password>
                <ssn>123-45-6789</ssn>
                <hidden>tok-1</hidden>
                {if (Version.isPE) <signature>data:image/png;base64,AAA</signature> else NodeSeq.Empty}
                <wpaint>
                  <image filename="" mediatype="" size=""/>
                  <annotation/>
                </wpaint>
                <attachment filename="a.pdf" mediatype="application/pdf" size="10">/fr/service/persistence/crud/a/b/data/1/a.bin</attachment>
                <attachments/>
              </section-1>
            </form>

          val rev2Data =
            <form>
              <section-1>
                <name>Bob</name>
                <password>secret-2</password>
                <ssn>987-65-4321</ssn>
                <hidden>tok-2</hidden>
                {if (Version.isPE) <signature>data:image/png;base64,BBB</signature> else NodeSeq.Empty}
                <wpaint>
                  <image filename="bg.png" mediatype="image/png" size="50">/fr/service/persistence/crud/a/b/data/1/bg.bin</image>
                  <annotation>data:image/png;base64,ANNOTATED</annotation>
                </wpaint>
                <attachment filename="b.pdf" mediatype="application/pdf" size="20">/fr/service/persistence/crud/a/b/data/1/b.bin</attachment>
                <attachments>
                  <_ filename="c.pdf" mediatype="application/pdf" size="30">/fr/service/persistence/crud/a/b/data/1/c.bin</_>
                </attachments>
              </section-1>
            </form>

          HttpAssert.put(
            url          = dataUrl,
            version      = version,
            body         = HttpCall.XML(rev1Data.toDocument),
            expectedCode = StatusCode.Created,
            credentials  = credentials.some
          )
          HttpAssert.put(
            url          = dataUrl,
            version      = version,
            body         = HttpCall.XML(rev2Data.toDocument),
            expectedCode = StatusCode.NoContent,
            credentials  = credentials.some
          )

          val historyUrl = s"history/${appForm.app}/${appForm.form}/$documentId"

          val historyResponse = HttpCall.get(
            url     = historyUrl + "?page-number=1&page-size=10&include-diffs=true&lang=en",
            version = version
          )
          assert(historyResponse._1 == StatusCode.Ok)

          val historyDoc = XFormsCrossPlatformSupport.stringToTinyTree(
            configuration  = XPath.GlobalConfiguration,
            string         = new String(historyResponse._3.get, StandardCharsets.UTF_8),
            handleXInclude = false,
            handleLexical  = false
          )

          val documents = historyDoc.rootElement / "document"
          assert(documents.size == 2)

          val diffsByName = (documents.head / "diffs" / "diff").map(d => d.attValue("name") -> d).toMap
          assert(diffsByName.keySet == allControlNames.toSet)

          assert((diffsByName("name") / "from").headOption.map(_.stringValue).contains("Alice"))
          assert((diffsByName("name") / "to"  ).headOption.map(_.stringValue).contains("Bob"))

          for (redactedName <- redactedNames) {
            val diff = diffsByName(redactedName)
            assert(diff.attValue("type") == "value-changed")
            assert((diff / "from").isEmpty, s"Expected <from> omitted for $redactedName")
            assert((diff / "to"  ).isEmpty, s"Expected <to> omitted for $redactedName")
          }
        }
      }
    }
  }
}
