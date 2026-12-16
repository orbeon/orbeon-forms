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

import org.apache.commons.io.IOUtils
import org.orbeon.connection.{BufferedContent, StreamedContent}
import org.orbeon.io.CharsetNames
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.externalcontext.{Credentials, SimpleRole, UserAndGroup}
import org.orbeon.oxf.fr.analytics.*
import org.orbeon.oxf.http.HttpMethod
import org.orbeon.oxf.http.HttpMethod.{GET, POST}
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport, TestHttpClient}
import org.orbeon.oxf.xforms.XFormsStaticStateImpl
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.control.controls.XFormsRepeatControl
import org.orbeon.oxf.xforms.state.XFormsDocumentCache
import org.orbeon.oxf.xml.XMLConstants.{XS_BOOLEAN_QNAME, XS_STRING_QNAME}
import org.orbeon.oxf.xml.dom.Converter.*
import org.orbeon.oxf.xml.dom.Extensions.*
import org.scalatest.funspec.AnyFunSpecLike

import java.sql.{Connection, Timestamp, Types}


class FormRunnerConsoleAndAnalyticsUiE2eTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  private val SamplePublishedFormXhtml: String =
    """<xh:html
      |    xmlns:xh="http://www.w3.org/1999/xhtml"
      |    xmlns:xf="http://www.w3.org/2002/xforms"
      |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
      |    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
      |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
      |    <xh:head>
      |        <xf:model id="fr-form-model" xxf:expose-xpath-types="true">
      |            <xf:instance id="fr-form-instance">
      |                <form>
      |                    <section-1>
      |                        <approved/>
      |                        <program-type/>
      |                        <allergies/>
      |                        <fee-amount/>
      |                        <start-date/>
      |                        <city/>
      |                        <participant-code/>
      |                        <items>
      |                            <items-iteration>
      |                                <item-category/>
      |                            </items-iteration>
      |                        </items>
      |                    </section-1>
      |                </form>
      |            </xf:instance>
      |            <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
      |                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
      |                    <xf:bind id="approved-bind"         name="approved"         ref="approved"         type="xf:boolean"/>
      |                    <xf:bind id="program-type-bind"     name="program-type"     ref="program-type"     type="xf:string"/>
      |                    <xf:bind id="allergies-bind"        name="allergies"        ref="allergies"        type="xf:string"/>
      |                    <xf:bind id="fee-amount-bind"       name="fee-amount"       ref="fee-amount"       type="xf:decimal"/>
      |                    <xf:bind id="start-date-bind"       name="start-date"       ref="start-date"       type="xf:date"/>
      |                    <xf:bind id="city-bind"             name="city"             ref="city"             type="xf:string"/>
      |                    <xf:bind id="participant-code-bind" name="participant-code" ref="participant-code" type="xf:string"/>
      |                    <xf:bind id="items-bind" name="items" ref="items">
      |                        <xf:bind id="items-iteration-bind" name="items-iteration" ref="items-iteration">
      |                            <xf:bind id="item-category-bind" name="item-category" ref="item-category" type="xf:string"/>
      |                        </xf:bind>
      |                    </xf:bind>
      |                </xf:bind>
      |            </xf:bind>
      |            <xf:instance id="fr-form-metadata" xxf:readonly="true">
      |                <metadata>
      |                    <application-name>hr</application-name>
      |                    <form-name>survey</form-name>
      |                    <title xml:lang="en">Camp Survey</title>
      |                    <title xml:lang="fr">Sondage Camp</title>
      |                    <available>true</available>
      |                </metadata>
      |            </xf:instance>
      |            <xf:instance id="fr-form-resources" xxf:readonly="false">
      |                <resources>
      |                    <resource xml:lang="en">
      |                        <section-1><label>Main</label></section-1>
      |                        <approved><label>Approved</label></approved>
      |                        <program-type>
      |                            <label>Program Type</label>
      |                            <item><label>Full Day</label><value>full</value></item>
      |                            <item><label>Half Day</label><value>half</value></item>
      |                            <item><label>Evening</label><value>evening</value></item>
      |                        </program-type>
      |                        <allergies>
      |                            <label>Allergies</label>
      |                            <item><label>Peanuts</label><value>peanuts</value></item>
      |                            <item><label>Dairy</label><value>dairy</value></item>
      |                            <item><label>Gluten</label><value>gluten</value></item>
      |                        </allergies>
      |                        <fee-amount><label>Fee Amount</label></fee-amount>
      |                        <start-date><label>Start Date</label></start-date>
      |                        <city><label>City</label></city>
      |                        <participant-code><label>Participant Code</label></participant-code>
      |                        <item-category>
      |                            <label>Line Item Category</label>
      |                            <item><label>Gear</label><value>gear</value></item>
      |                            <item><label>Meals</label><value>meals</value></item>
      |                        </item-category>
      |                    </resource>
      |                    <resource xml:lang="fr">
      |                        <section-1><label>Principal</label></section-1>
      |                        <approved><label>Approuvé</label></approved>
      |                        <program-type>
      |                            <label>Type de programme</label>
      |                            <item><label>Journée complète</label><value>full</value></item>
      |                            <item><label>Demi-journée</label><value>half</value></item>
      |                            <item><label>Soirée</label><value>evening</value></item>
      |                        </program-type>
      |                        <allergies>
      |                            <label>Allergies</label>
      |                            <item><label>Arachides</label><value>peanuts</value></item>
      |                            <item><label>Produits laitiers</label><value>dairy</value></item>
      |                            <item><label>Gluten</label><value>gluten</value></item>
      |                        </allergies>
      |                        <fee-amount><label>Montant</label></fee-amount>
      |                        <start-date><label>Date de début</label></start-date>
      |                        <city><label>Ville</label></city>
      |                        <participant-code><label>Code participant</label></participant-code>
      |                        <item-category>
      |                            <label>Catégorie d'article</label>
      |                            <item><label>Équipement</label><value>gear</value></item>
      |                            <item><label>Repas</label><value>meals</value></item>
      |                        </item-category>
      |                    </resource>
      |                </resources>
      |            </xf:instance>
      |        </xf:model>
      |    </xh:head>
      |    <xh:body>
      |        <fr:view>
      |            <fr:body>
      |                <fr:section id="section-1-section" bind="section-1-bind">
      |                    <xf:label ref="$form-resources/section-1/label"/>
      |                    <fr:grid id="grid-1-grid">
      |                        <fr:c x="1" y="1" w="6">
      |                            <xf:input id="approved-control" bind="approved-bind">
      |                                <fr:index><fr:summary-show/></fr:index>
      |                                <xf:label ref="$form-resources/approved/label"/>
      |                            </xf:input>
      |                        </fr:c>
      |                        <fr:c x="7" y="1" w="6">
      |                            <xf:select1 id="program-type-control" bind="program-type-bind">
      |                                <fr:index><fr:summary-show/></fr:index>
      |                                <xf:label ref="$form-resources/program-type/label"/>
      |                                <xf:itemset ref="$form-resources/program-type/item">
      |                                    <xf:label ref="label"/>
      |                                    <xf:value ref="value"/>
      |                                </xf:itemset>
      |                            </xf:select1>
      |                        </fr:c>
      |                        <fr:c x="1" y="2" w="6">
      |                            <xf:select id="allergies-control" bind="allergies-bind">
      |                                <fr:index><fr:summary-show/></fr:index>
      |                                <xf:label ref="$form-resources/allergies/label"/>
      |                                <xf:itemset ref="$form-resources/allergies/item">
      |                                    <xf:label ref="label"/>
      |                                    <xf:value ref="value"/>
      |                                </xf:itemset>
      |                            </xf:select>
      |                        </fr:c>
      |                        <fr:c x="7" y="2" w="6">
      |                            <xf:input id="fee-amount-control" bind="fee-amount-bind">
      |                                <fr:index><fr:summary-show/></fr:index>
      |                                <xf:label ref="$form-resources/fee-amount/label"/>
      |                            </xf:input>
      |                        </fr:c>
      |                        <fr:c x="1" y="3" w="4">
      |                            <xf:input id="start-date-control" bind="start-date-bind">
      |                                <fr:index><fr:summary-show/></fr:index>
      |                                <xf:label ref="$form-resources/start-date/label"/>
      |                            </xf:input>
      |                        </fr:c>
      |                        <fr:c x="5" y="3" w="4">
      |                            <xf:input id="city-control" bind="city-bind">
      |                                <fr:index/>
      |                                <xf:label ref="$form-resources/city/label"/>
      |                            </xf:input>
      |                        </fr:c>
      |                        <fr:c x="9" y="3" w="4">
      |                            <xf:input id="participant-code-control" bind="participant-code-bind">
      |                                <fr:index/>
      |                                <xf:label ref="$form-resources/participant-code/label"/>
      |                            </xf:input>
      |                        </fr:c>
      |                    </fr:grid>
      |                    <fr:grid id="items-grid" bind="items-bind" repeat="content" min="1" template="instance('items-template')">
      |                        <fr:c x="1" y="1" w="12">
      |                            <xf:select1 id="item-category-control" bind="item-category-bind">
      |                                <fr:index/>
      |                                <xf:label ref="$form-resources/item-category/label"/>
      |                                <xf:itemset ref="$form-resources/item-category/item">
      |                                    <xf:label ref="label"/>
      |                                    <xf:value ref="value"/>
      |                                </xf:itemset>
      |                            </xf:select1>
      |                        </fr:c>
      |                    </fr:grid>
      |                </fr:section>
      |            </fr:body>
      |        </fr:view>
      |    </xh:body>
      |</xh:html>""".stripMargin


  describe("Form Runner Console & Analytics full-page XForms rendering and HTTP access control") {

    it("must distinguish FormRunnerConfig variants, preserve Summary static-state sharing, and omit Form Builder version") {
      val _ = FormRunnerConsole.clearCacheInternal("object-cache", "xforms.cache.static-states")

      // 1. Load `tests/wizard` in default wizard mode, then again with selection-controls choice validation enabled
      val (_, wizardDocOpt, _) =
        runFormRunner(
          app  = "tests",
          form = "wizard",
          mode = "new"
        )
      assert(wizardDocOpt.isDefined)

      val (_, wizardChoicesDocOpt, _) =
        runFormRunner(
          app        = "tests",
          form       = "wizard",
          mode       = "new",
          attributes = propertiesOverride(
            PropertyParams(Map.empty, "oxf.fr.detail.validate-selection-controls-choices.tests.wizard", XS_BOOLEAN_QNAME, "true")
          )
        )
      assert(wizardChoicesDocOpt.isDefined)

      // 2. Load two different Summary pages: they must share a single compiled static state (`Form Runner Summary`)
      val (_, summary1Opt, _) = runFormRunner("tests", "wizard",                       "summary")
      val (_, summary2Opt, _) = runFormRunner("tests", "restricted-functions-allowed", "summary")
      assert(summary1Opt.isDefined && summary2Opt.isDefined)
      assert(summary1Opt.get.staticState.digest == summary2Opt.get.staticState.digest)

      // 3. Load Landing (`/fr/`) and Forms Admin (`/fr/forms`) system pages
      val (_, landingResp, _, _) = TestHttpClient.connect(url = "/fr/",      method = GET, headers = Map.empty, content = None)
      val (_, formsResp,   _, _) = TestHttpClient.connect(url = "/fr/forms", method = GET, headers = Map.empty, content = None)
      assert(landingResp.statusCode == 200 && formsResp.statusCode == 200)

      val staticStates =
        FormRunnerConsole.buildConsoleSnapshotDom().getRootElement
          .element("static-states")
          .elements("static-state")
          .toList

      // Two distinct `tests/wizard` v1 `detail` entries with disambiguated traits and chart labels
      val wizardVariants = staticStates.filter(e => e.attributeValue("app") == "tests" && e.attributeValue("form") == "wizard")
      assert(wizardVariants.size == 2)
      assert(wizardVariants.forall(_.attributeValue("version") == "1"))
      assert(wizardVariants.forall(_.attributeValue("major-mode") == "detail"))
      assert(wizardVariants.map(_.attributeValue("mode-summary")).toSet == Set(
        "detail (wizard)",
        "detail (wizard, validate-choices)"
      ))
      assert(wizardVariants.map(_.attributeValue("chart-label")).toSet == Set(
        "tests/wizard v1 · detail (wizard)",
        "tests/wizard v1 · detail (wizard, validate-choices)"
      ))

      // Single shared Summary static state
      val summaryEntries = staticStates.filter(_.attributeValue("major-mode") == "summary")
      assert(summaryEntries.size == 1)
      assert(summaryEntries.head.attributeValue("app") == "")
      assert(summaryEntries.head.attributeValue("form") == "")
      assert(summaryEntries.head.attributeValue("version") == "")
      assert(summaryEntries.head.attributeValue("system-page") == "summary")
      assert(summaryEntries.head.attributeValue("display-name") == "Form Runner Summary")

      // Landing and Forms Admin system pages
      assert(staticStates.exists(e => e.attributeValue("system-page") == "landing" && e.attributeValue("major-mode") == "landing"))
      assert(staticStates.exists(e => e.attributeValue("system-page") == "home"    && e.attributeValue("major-mode") == "home"))

      // 4. Form Builder (`orbeon/builder`) must never carry a version number
      val fbDom =
        <xh:html
            xmlns:xh="http://www.w3.org/1999/xhtml"
            xmlns:xf="http://www.w3.org/2002/xforms"
            xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-parameters-model" fr:app="orbeon" fr:form="builder" fr:form-version="1" fr:major-mode="detail"/>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-metadata" xxf:readonly="true" xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
                <metadata>
                  <application-name>orbeon</application-name>
                  <form-name>builder</form-name>
                  <title xml:lang="en">Form Builder</title>
                </metadata>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body/>
        </xh:html>.toDocument

      withTestExternalContext { implicit ec =>
        withXFormsDocument(fbDom) { fbDoc =>
          val fbStatic = fbDoc.staticState.asInstanceOf[XFormsStaticStateImpl]
          assert(
            fbStatic.formRunnerStaticStateMetadataOpt.contains(
              XFormsStaticStateImpl.FormRunnerStaticStateMetadata(
                appOpt       = Some("orbeon"),
                formOpt      = Some("builder"),
                versionOpt   = None,
                titleOpt     = Some("Form Builder"),
                majorModeOpt = Some("detail"),
                configTraits = Nil
              )
            )
          )
        }
      }
    }

    it("must deny access (403) to /fr/analytics when oxf.fr.analytics.roles.*.* does not grant access") {
      assume(Version.isPE)
      val (_, anonResp, _, _) =
        TestHttpClient.connect(
          url     = "/fr/analytics",
          method  = GET,
          headers = Map.empty,
          content = None
        )
      assert(anonResp.statusCode == 403)

      val unprivilegedCreds = Credentials(UserAndGroup("mallory", Some("guests")), List(SimpleRole("guest")), Nil)
      val (_, unprivResp, _, _) =
        TestHttpClient.connect(
          url         = "/fr/analytics",
          method      = GET,
          headers     = Map.empty,
          content     = None,
          credentials = Some(unprivilegedCreds),
          attributes  = propertiesOverride(
            PropertyParams(Map.empty, "oxf.fr.analytics.roles.*.*", XS_STRING_QNAME, "business-analyst")
          )
        )
      assert(unprivResp.statusCode == 403)
    }

    it("must render /fr/analytics cleanly with role-scoped navbar and console static-state classification") {
      assume(Version.isPE)
      val analystCreds = Credentials(UserAndGroup("dana", Some("analysts")), List(SimpleRole("acme-analyst")), Nil)
      val (_, analyticsResp, _, _) =
        TestHttpClient.connect(
          url         = "/fr/analytics",
          method      = GET,
          headers     = Map.empty,
          content     = None,
          credentials = Some(analystCreds),
          attributes  = propertiesOverride(
            PropertyParams(Map.empty, "oxf.fr.analytics.roles.acme.*", XS_STRING_QNAME, "acme-analyst")
          )
        )
      assert(analyticsResp.statusCode == 200)
      val analyticsHtml = org.orbeon.io.IOUtils.useAndClose(analyticsResp.content.stream) { is =>
        org.orbeon.io.IOUtils.readStreamAsStringAndClose(new java.io.InputStreamReader(is, java.nio.charset.StandardCharsets.UTF_8))
      }
      val parsedAnalyticsDoc = org.jsoup.Jsoup.parse(analyticsHtml)
      val adminNav           = parsedAnalyticsDoc.selectFirst(".fr-admin-nav")
      assert(adminNav != null)
      assert(! adminNav.hasClass("xforms-disabled"))
      val currentItem        = adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/analytics\"]")
      assert(currentItem != null)
      assert(currentItem.attr("aria-current") == "page")
      assert(! currentItem.parent().hasClass("xforms-hidden"))
      // Analytics-only role must not expose Forms Admin, Configuration, or Admin Console items
      assert(adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/admin\"]").parent().hasClass("xforms-hidden"))
      assert(adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/orbeon/configuration/new\"]").parent().hasClass("xforms-hidden"))
      assert(adminNav.selectFirst("li.dropdown-item a[href*=\"/fr/console\"]").parent().hasClass("xforms-hidden"))

      // Also verify `/fr/console` classifies `/fr/analytics` static state as `Forms Analytics`
      val consoleStaticStates =
        FormRunnerConsole.buildConsoleSnapshotDom().getRootElement
          .element("static-states")
          .elements("static-state")
          .toList
      assert(
        consoleStaticStates.exists(e =>
          e.attributeValue("system-page")  == "analytics" &&
          e.attributeValue("major-mode")   == "analytics" &&
          e.attributeValue("display-name") == "Forms Analytics"
        )
      )
    }

    it("must render `/fr/analytics` sorted repeats and single active-caret per table across all 5 tabs") {
      assume(Version.isPE)
      withTempSQLite { connection =>
        val nowMs     = 1_765_000_000_000L
        val tenMinAgo = nowMs - 10L * 60L * 1000L
        val twoDaysAgo = nowMs - 2L * 24L * 60L * 60L * 1000L

        def insertFormDef(
          app       : String,
          form      : String,
          version   : Int,
          titleEn   : String,
          available : Boolean,
          modBy     : String,
          modAtMs   : Long
        ): Unit = {
          val metadataXml =
            s"""<metadata>
               |  <application-name>$app</application-name>
               |  <form-name>$form</form-name>
               |  <title xml:lang="en">$titleEn</title>
               |  <available>$available</available>
               |</metadata>""".stripMargin
          val sql =
            """INSERT INTO orbeon_form_definition (
              |    created, last_modified_time, last_modified_by,
              |    app, form, form_version, form_metadata, deleted, xml
              |) VALUES (?, ?, ?, ?, ?, ?, ?, 'N', '<xh:html xmlns:xh="http://www.w3.org/1999/xhtml"/>')""".stripMargin
          useAndClose(connection.prepareStatement(sql)) { ps =>
            val ts = new Timestamp(modAtMs)
            ps.setTimestamp(1, ts)
            ps.setTimestamp(2, ts)
            ps.setString   (3, modBy)
            ps.setString   (4, app)
            ps.setString   (5, form)
            ps.setInt      (6, version)
            ps.setString   (7, metadataXml)
            ps.executeUpdate()
          }
        }

        var nextDataId = 100
        def insertCurrentRow(
          conn        : Connection,
          app         : String,
          form        : String,
          version     : Int,
          docId       : String,
          draft       : Boolean,
          stageOpt    : Option[String],
          usernameOpt : Option[String],
          modAtMs     : Long
        ): Unit = {
          nextDataId += 1
          val dataId   = nextDataId
          val draftStr = if (draft) "Y" else "N"
          val ts       = new Timestamp(modAtMs)

          val dataSql =
            """INSERT INTO orbeon_form_data (
              |    id, created, last_modified_time, last_modified_by, username,
              |    app, form, form_version, stage, document_id, draft, deleted, xml
              |) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'N', '<form/>')""".stripMargin
          useAndClose(conn.prepareStatement(dataSql)) { ps =>
            ps.setInt      (1, dataId)
            ps.setTimestamp(2, ts)
            ps.setTimestamp(3, ts)
            usernameOpt.fold(ps.setNull(4, Types.VARCHAR))(ps.setString(4, _))
            usernameOpt.fold(ps.setNull(5, Types.VARCHAR))(ps.setString(5, _))
            ps.setString   (6, app)
            ps.setString   (7, form)
            ps.setInt      (8, version)
            stageOpt.fold(ps.setNull(9, Types.VARCHAR))(ps.setString(9, _))
            ps.setString   (10, docId)
            ps.setString   (11, draftStr)
            ps.executeUpdate()
          }

          val currSql =
            """INSERT INTO orbeon_i_current (
              |    data_id, created, last_modified_time, last_modified_by, username,
              |    app, form, form_version, stage, document_id, draft
              |) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""".stripMargin
          useAndClose(conn.prepareStatement(currSql)) { ps =>
            ps.setInt      (1, dataId)
            ps.setTimestamp(2, ts)
            ps.setTimestamp(3, ts)
            usernameOpt.fold(ps.setNull(4, Types.VARCHAR))(ps.setString(4, _))
            usernameOpt.fold(ps.setNull(5, Types.VARCHAR))(ps.setString(5, _))
            ps.setString   (6, app)
            ps.setString   (7, form)
            ps.setInt      (8, version)
            stageOpt.fold(ps.setNull(9, Types.VARCHAR))(ps.setString(9, _))
            ps.setString   (10, docId)
            ps.setString   (11, draftStr)
            ps.executeUpdate()
          }
        }

        // Published definitions: `acme/order` (v1 + v2 available), `acme/legacy` (v1 unavailable), `hr/onboarding` (v1), `secret/payroll` (v1)
        insertFormDef("acme",   "order",      1, "Customer Order",    available = true,  modBy = "publisher-1", modAtMs = twoDaysAgo)
        insertFormDef("acme",   "order",      2, "Customer Order v2", available = true,  modBy = "publisher-1", modAtMs = tenMinAgo)
        insertFormDef("acme",   "legacy",     1, "Legacy Order",      available = false, modBy = "publisher-2", modAtMs = twoDaysAgo)
        insertFormDef("hr",     "onboarding", 1, "Employee Onboard",  available = true,  modBy = "hr-builder",  modAtMs = tenMinAgo)
        insertFormDef("secret", "payroll",    1, "Executive Payroll", available = true,  modBy = "sec-admin",   modAtMs = tenMinAgo)

        // Persisted submissions & drafts
        insertCurrentRow(connection, "acme",   "order",      2, "doc-1", draft = false, Some("submitted"), Some("alice"), tenMinAgo)
        insertCurrentRow(connection, "acme",   "order",      2, "doc-2", draft = false, Some("approved"),  Some("alice"), tenMinAgo)
        insertCurrentRow(connection, "acme",   "order",      2, "doc-3", draft = false, Some("submitted"), None,          twoDaysAgo)
        insertCurrentRow(connection, "acme",   "order",      2, "doc-4", draft = true,  None,              Some("bob"),   tenMinAgo)
        insertCurrentRow(connection, "hr",     "onboarding", 1, "doc-5", draft = false, Some("review"),    Some("bob"),   tenMinAgo)
        insertCurrentRow(connection, "secret", "payroll",    1, "doc-6", draft = false, Some("locked"),    Some("ceo"),   tenMinAgo)

        val sqliteProps = List(
          PropertyParams(Map.empty, "oxf.fr.persistence.provider.acme.*.*",   XS_STRING_QNAME, "sqlite"),
          PropertyParams(Map.empty, "oxf.fr.persistence.provider.hr.*.*",     XS_STRING_QNAME, "sqlite"),
          PropertyParams(Map.empty, "oxf.fr.persistence.provider.secret.*.*", XS_STRING_QNAME, "sqlite")
        )


        FormRunnerAnalytics.resetToDefaultInMemoryStore()
        try {
          val liveNowMs = System.currentTimeMillis()
          insertCurrentRow(connection, "acme", "order", 2, "doc-live-1", draft = false, Some("submitted"), Some("alice"), liveNowMs - 5_000L)
          FormRunnerAnalytics.store.recordHttpSessionCreated("live-http-1", liveNowMs - 10_000L, maxInactiveSec = 1800)
          FormRunnerAnalytics.store.recordFormSessionOpened(FormSessionOpenEvent(
            uuid               = "live-uuid-1",
            sessionIdOpt       = Some("live-http-1"),
            appForm            = AppForm("acme", "order"),
            version            = 2,
            mode               = "new",
            isInteractiveEntry = true,
            usernameOpt        = Some("alice"),
            openedAtMs         = liveNowMs - 8_000L,
            maxInactiveSec     = 1800,
            initDurationMs     = 45L
          ))

          val adminCreds = Credentials(UserAndGroup("admin", Some("admins")), List(SimpleRole("analytics-admin")), Nil)
          val pageProps  = sqliteProps :+ PropertyParams(Map.empty, "oxf.fr.analytics.roles.*.*", XS_STRING_QNAME, "analytics-admin")
          val (_, pageResp, _, _) =
            TestHttpClient.connect(
              url         = "/fr/analytics",
              method      = GET,
              headers     = Map.empty,
              content     = None,
              credentials = Some(adminCreds),
              attributes  = propertiesOverride(pageProps*)
            )
          assert(pageResp.statusCode == 200)

          val htmlBody = new String(BufferedContent(pageResp.content)(IOUtils.toByteArray).body, CharsetNames.Utf8)
          val uuidRe   = """<script src="\/orbeon\/xforms-server\/form\/dynamic\/([^.]+)\.js"""".r
          val pageUuid = uuidRe.findFirstMatchIn(htmlBody).map(_.group(1)).getOrElse(fail("Missing XForms UUID in /fr/analytics HTML"))
          val pageDoc  = XFormsDocumentCache.peekForTests(pageUuid).getOrElse(fail("Missing /fr/analytics XFormsContainingDocument"))

          val repeatsByStaticId =
            ControlsIterator(pageDoc.controls.getCurrentControlTree)
              .collect { case r: XFormsRepeatControl if r.isRelevant => r.staticControl.staticId -> r.getSize }
              .toMap

          // Every populated table's `<xf:repeat>` across all 5 tabs must evaluate `xxf:sort(...)` cleanly with > 0 rows
          assert(repeatsByStaticId.getOrElse("funnel-repeat",            0) >= 1, s"Expected funnel-repeat >= 1, got $repeatsByStaticId")
          assert(repeatsByStaticId.getOrElse("sessions-repeat",          0) >= 1, s"Expected sessions-repeat >= 1, got $repeatsByStaticId")
          assert(repeatsByStaticId.getOrElse("submitted-forms-repeat",   0) >= 1, s"Expected submitted-forms-repeat >= 1, got $repeatsByStaticId")
          assert(repeatsByStaticId.getOrElse("stages-repeat",            0) >= 1, s"Expected stages-repeat >= 1, got $repeatsByStaticId")
          assert(repeatsByStaticId.getOrElse("apps-summary-repeat",      0) >= 1, s"Expected apps-summary-repeat >= 1, got $repeatsByStaticId")
          assert(repeatsByStaticId.getOrElse("published-forms-repeat",   0) >= 1, s"Expected published-forms-repeat >= 1, got $repeatsByStaticId")
          assert(repeatsByStaticId.getOrElse("submitting-users-repeat",  0) >= 1, s"Expected submitting-users-repeat >= 1, got $repeatsByStaticId")
          assert(repeatsByStaticId.getOrElse("active-users-repeat",      0) >= 1, s"Expected active-users-repeat >= 1, got $repeatsByStaticId")
          assert(repeatsByStaticId.getOrElse("timing-categories-repeat", 0) == 6, s"Expected timing-categories-repeat == 6, got $repeatsByStaticId")
          assert(repeatsByStaticId.getOrElse("timing-forms-repeat",      0) >= 1, s"Expected timing-forms-repeat >= 1, got $repeatsByStaticId")

          // Exactly 10 tables -> exactly 10 `active-caret` spans across the entire page (1 per table, never on every column),
          // `<fr:tabbable>` must bind to `xbl-fr-tabbable`, and both app & form filters must bind to `xbl-fr-dropdown-select1-search`
          val activeCaretCount = "active-caret".r.findAllMatchIn(htmlBody).size
          assert(activeCaretCount == 10, s"Expected exactly 10 active-caret spans (one per table), got $activeCaretCount")
          assert(htmlBody.contains("xbl-fr-tabbable"))
          val parsedPage = org.jsoup.Jsoup.parse(htmlBody)
          assert(parsedPage.selectFirst("#fr-analytics-app-select").hasClass("xbl-fr-dropdown-select1-search"))
          assert(parsedPage.selectFirst("#fr-analytics-form-select").hasClass("xbl-fr-dropdown-select1-search"))
        } finally {
          FormRunnerAnalytics.resetToDefaultInMemoryStore()
        }
      }
    }

    it("must enforce 403 before 404 on `/fr/{app}/{form}/analytics` and return 404 for missing or internal forms when authorized") {
      assume(Version.isPE)
      // Anonymous request -> 403 (even on nonexistent or internal form)
      val (_, anonResp, _, _) =
        TestHttpClient.connect(
          url     = "/fr/hr/nonexistent-form/analytics",
          method  = GET,
          headers = Map.empty,
          content = None
        )
      assert(anonResp.statusCode == 403)

      // Scoped non-admin analyst role (`hr/survey` only)
      val analystCreds = Credentials(UserAndGroup("dana", Some("analysts")), List(SimpleRole("survey-analyst")), Nil)
      val roleAttr = propertiesOverride(
        PropertyParams(Map.empty, "oxf.fr.analytics.roles.hr.survey", XS_STRING_QNAME, "survey-analyst")
      )

      // Unauthorized app/form -> 403
      val (_, otherAppResp, _, _) =
        TestHttpClient.connect(
          url         = "/fr/finance/ledger/analytics",
          method      = GET,
          headers     = Map.empty,
          content     = None,
          credentials = Some(analystCreds),
          attributes  = roleAttr
        )
      assert(otherAppResp.statusCode == 403)

      // Global analytics admin visiting nonexistent form or internal forms -> 404
      val adminCreds = Credentials(UserAndGroup("admin", Some("admins")), List(SimpleRole("global-analyst")), Nil)
      val globalAttr = propertiesOverride(
        PropertyParams(Map.empty, "oxf.fr.analytics.roles.*.*", XS_STRING_QNAME, "global-analyst")
      )

      List(
        "/fr/hr/does-not-exist/analytics",
        "/fr/orbeon/builder/analytics",
        "/fr/orbeon/configuration/analytics",
        "/fr/hr/library/analytics"
      ).foreach { targetUrl =>
        val (_, resp, _, _) =
          TestHttpClient.connect(
            url         = targetUrl,
            method      = GET,
            headers     = Map.empty,
            content     = None,
            credentials = Some(adminCreds),
            attributes  = globalAttr
          )
        assert(resp.statusCode == 404, s"Expected 404 for $targetUrl, got ${resp.statusCode}")
      }
    }

    it("must render `/fr/{app}/{form}/analytics` indexed field cards, classify static state, and avoid session-funnel pollution") {
      assume(Version.isPE)
      withTempSQLite { connection =>
        val nowMs       = System.currentTimeMillis()
        val tenMinAgo   = nowMs - 10L * 60L * 1000L
        val fiveDaysAgo = nowMs - 5L * 24L * 60L * 60L * 1000L

        def insertFormDef(
          app       : String,
          form      : String,
          version   : Int,
          titleEn   : String,
          titleFr   : String,
          available : Boolean,
          xmlDoc    : String,
          modAtMs   : Long
        ): Unit = {
          val metadataXml =
            s"""<metadata>
               |  <application-name>$app</application-name>
               |  <form-name>$form</form-name>
               |  <title xml:lang="en">$titleEn</title>
               |  <title xml:lang="fr">$titleFr</title>
               |  <available>$available</available>
               |</metadata>""".stripMargin
          val sql =
            """INSERT INTO orbeon_form_definition (
              |    created, last_modified_time, last_modified_by,
              |    app, form, form_version, form_metadata, deleted, xml
              |) VALUES (?, ?, 'publisher', ?, ?, ?, ?, 'N', ?)""".stripMargin
          useAndClose(connection.prepareStatement(sql)) { ps =>
            val ts = new Timestamp(modAtMs)
            ps.setTimestamp(1, ts)
            ps.setTimestamp(2, ts)
            ps.setString   (3, app)
            ps.setString   (4, form)
            ps.setInt      (5, version)
            ps.setString   (6, metadataXml)
            ps.setString   (7, xmlDoc)
            ps.executeUpdate()
          }
        }

        var nextDataId = 500
        def insertRecord(
          app         : String,
          form        : String,
          version     : Int,
          docId       : String,
          draft       : Boolean,
          stageOpt    : Option[String],
          createdAtMs : Long,
          fieldValues : List[(String, Int, String)]
        ): Unit = {
          nextDataId += 1
          val dataId   = nextDataId
          val draftStr = if (draft) "Y" else "N"
          val ts       = new Timestamp(createdAtMs)

          val dataSql =
            """INSERT INTO orbeon_form_data (
              |    id, created, last_modified_time, last_modified_by, username,
              |    app, form, form_version, stage, document_id, draft, deleted, xml
              |) VALUES (?, ?, ?, 'alice', 'alice', ?, ?, ?, ?, ?, ?, 'N', '<form/>')""".stripMargin
          useAndClose(connection.prepareStatement(dataSql)) { ps =>
            ps.setInt      (1, dataId)
            ps.setTimestamp(2, ts)
            ps.setTimestamp(3, ts)
            ps.setString   (4, app)
            ps.setString   (5, form)
            ps.setInt      (6, version)
            stageOpt.fold(ps.setNull(7, Types.VARCHAR))(ps.setString(7, _))
            ps.setString   (8, docId)
            ps.setString   (9, draftStr)
            ps.executeUpdate()
          }

          val currSql =
            """INSERT INTO orbeon_i_current (
              |    data_id, created, last_modified_time, last_modified_by, username,
              |    app, form, form_version, stage, document_id, draft
              |) VALUES (?, ?, ?, 'alice', 'alice', ?, ?, ?, ?, ?, ?)""".stripMargin
          useAndClose(connection.prepareStatement(currSql)) { ps =>
            ps.setInt      (1, dataId)
            ps.setTimestamp(2, ts)
            ps.setTimestamp(3, ts)
            ps.setString   (4, app)
            ps.setString   (5, form)
            ps.setInt      (6, version)
            stageOpt.fold(ps.setNull(7, Types.VARCHAR))(ps.setString(7, _))
            ps.setString   (8, docId)
            ps.setString   (9, draftStr)
            ps.executeUpdate()
          }

          val textSql =
            """INSERT INTO orbeon_i_control_text (data_id, pos, control, val)
              |VALUES (?, ?, ?, ?)""".stripMargin
          useAndClose(connection.prepareStatement(textSql)) { ps =>
            fieldValues.foreach { case (ctrlPath, pos, v) =>
              ps.setInt   (1, dataId)
              ps.setInt   (2, pos)
              ps.setString(3, ctrlPath)
              ps.setString(4, v)
              ps.addBatch()
            }
            ps.executeBatch()
          }
        }

        // Publish `hr/survey` v1 and v2 (available), plus `hr/closed-survey` v1 (available = false)
        insertFormDef("hr", "survey",        1, "Camp Survey v1", "Sondage Camp v1", available = true,  SamplePublishedFormXhtml, fiveDaysAgo)
        insertFormDef("hr", "survey",        2, "Camp Survey v2", "Sondage Camp v2", available = true,  SamplePublishedFormXhtml, tenMinAgo)
        insertFormDef("hr", "closed-survey", 1, "Closed Survey",  "Sondage Fermé",   available = false, SamplePublishedFormXhtml, fiveDaysAgo)

        // Insert 5 submitted v2 records (4 recent, 1 five days ago) + 1 draft v2 record + 2 submitted v1 records
        insertRecord("hr", "survey", 2, "s-1", draft = false, Some("approved"), tenMinAgo, List(
          ("section-1/approved",                        1, "true"),
          ("section-1/program-type",                    1, "full"),
          ("section-1/allergies",                       1, "peanuts dairy"),
          ("section-1/fee-amount",                      1, "100"),
          ("section-1/start-date",                      1, "2026-06-01"),
          ("section-1/city",                            1, "Boston"),
          ("section-1/participant-code",                1, "P-001"),
          ("section-1/items/items-iteration/item-category", 1, "gear"),
          ("section-1/items/items-iteration/item-category", 2, "meals")
        ))
        insertRecord("hr", "survey", 2, "s-2", draft = false, Some("approved"), tenMinAgo, List(
          ("section-1/approved",                        1, "true"),
          ("section-1/program-type",                    1, "full"),
          ("section-1/allergies",                       1, "peanuts"),
          ("section-1/fee-amount",                      1, "200"),
          ("section-1/start-date",                      1, "2026-06-01"),
          ("section-1/city",                            1, "Boston"),
          ("section-1/participant-code",                1, "P-002"),
          ("section-1/items/items-iteration/item-category", 1, "gear")
        ))
        insertRecord("hr", "survey", 2, "s-3", draft = false, Some("approved"), tenMinAgo, List(
          ("section-1/approved",                        1, "true"),
          ("section-1/program-type",                    1, "full"),
          ("section-1/allergies",                       1, "gluten"),
          ("section-1/fee-amount",                      1, "300"),
          ("section-1/start-date",                      1, "2026-06-08"),
          ("section-1/city",                            1, "Austin"),
          ("section-1/participant-code",                1, "P-003")
        ))
        insertRecord("hr", "survey", 2, "s-4", draft = false, Some("review"), tenMinAgo, List(
          ("section-1/approved",                        1, "false"),
          ("section-1/program-type",                    1, "half"),
          ("section-1/fee-amount",                      1, "400"),
          ("section-1/start-date",                      1, "2026-06-15"),
          ("section-1/city",                            1, "Denver"),
          ("section-1/participant-code",                1, "P-004")
        ))
        // `s-5` is 5 days old and leaves `approved`, `program-type`, and `allergies` blank
        insertRecord("hr", "survey", 2, "s-5", draft = false, Some("review"), fiveDaysAgo, List(
          ("section-1/fee-amount",                      1, "500"),
          ("section-1/start-date",                      1, "2026-06-15"),
          ("section-1/participant-code",                1, "P-005")
        ))
        // Draft must be excluded from field value charts & percentages!
        insertRecord("hr", "survey", 2, "s-draft", draft = true, None, tenMinAgo, List(
          ("section-1/approved",                        1, "false"),
          ("section-1/program-type",                    1, "evening"),
          ("section-1/fee-amount",                      1, "9999")
        ))
        // Version 1 records (for testing `versionFilterRaw = "1"` and `versionFilterRaw = "all"`)
        insertRecord("hr", "survey", 1, "v1-1", draft = false, Some("approved"), fiveDaysAgo, List(
          ("section-1/program-type",                    1, "half"),
          ("section-1/fee-amount",                      1, "50")
        ))
        insertRecord("hr", "survey", 1, "v1-2", draft = false, Some("approved"), fiveDaysAgo, List(
          ("section-1/program-type",                    1, "evening"),
          ("section-1/fee-amount",                      1, "75")
        ))

        val sqliteProps = List(
          PropertyParams(Map.empty, "oxf.fr.persistence.provider.hr.*.*", XS_STRING_QNAME, "sqlite")
        )


        FormRunnerAnalytics.resetToDefaultInMemoryStore()
        try {
          val analystCreds = Credentials(UserAndGroup("dana", Some("analysts")), List(SimpleRole("survey-analyst")), Nil)
          val pageProps    = sqliteProps :+ PropertyParams(Map.empty, "oxf.fr.analytics.roles.hr.survey", XS_STRING_QNAME, "survey-analyst")

          val (_, pageResp, _, _) =
            TestHttpClient.connect(
              url         = "/fr/hr/survey/analytics",
              method      = GET,
              headers     = Map.empty,
              content     = None,
              credentials = Some(analystCreds),
              attributes  = propertiesOverride(pageProps*)
            )
          assert(pageResp.statusCode == 200)

          val htmlBody = new String(BufferedContent(pageResp.content)(IOUtils.toByteArray).body, CharsetNames.Utf8)
          val uuidRe   = """<script src="\/orbeon\/xforms-server\/form\/dynamic\/([^.]+)\.js"""".r
          val pageUuid = uuidRe.findFirstMatchIn(htmlBody).map(_.group(1)).getOrElse(fail("Missing XForms UUID in /fr/hr/survey/analytics HTML"))
          val pageDoc  = XFormsDocumentCache.peekForTests(pageUuid).getOrElse(fail("Missing /fr/hr/survey/analytics XFormsContainingDocument"))

          val repeatsByStaticId =
            ControlsIterator(pageDoc.controls.getCurrentControlTree)
              .collect { case r: XFormsRepeatControl if r.isRelevant => r.staticControl.staticId -> r.getSize }
              .toMap

          assert(repeatsByStaticId.getOrElse("indexed-fields-repeat", 0) == 8, s"Expected 8 indexed field cards, got $repeatsByStaticId")

          // Verify viewing `/fr/hr/survey/analytics` did NOT count as an interactive form-filling session
          val sessionSnapRoot = FormRunnerAnalytics.buildAnalyticsSnapshotDom(scope = AnalyticsScope.GlobalScope).getRootElement
          assert(sessionSnapRoot.element("kpis").attributeValue("window-opened") == "0")

          // Verify `/fr/console` classifies the shared static state as `Form Data Analytics`
          val consoleStaticStates =
            FormRunnerConsole.buildConsoleSnapshotDom().getRootElement
              .element("static-states")
              .elements("static-state")
              .toList
          assert(
            consoleStaticStates.exists(e =>
              e.attributeValue("system-page")  == "form-analytics" &&
              e.attributeValue("major-mode")   == "form-analytics" &&
              e.attributeValue("display-name") == "Form Data Analytics"
            )
          )
        } finally {
          FormRunnerAnalytics.resetToDefaultInMemoryStore()
        }
      }
    }

    it("must deny unconfigured or orthogonal-role Orbeon-Token access to protected PersistenceProxy services (#2905)") {
      def connectStatus(url: String, method: HttpMethod, credentials: Option[Credentials]): Int = {
        val (_, resp, _, _) =
          TestHttpClient.connect(
            url         = url,
            method      = method,
            headers     = Map.empty,
            content     = if (method == POST) Some(StreamedContent.Empty) else None,
            credentials = credentials
          )
        try resp.statusCode
        finally resp.disconnect()
      }

      val protectedPersistenceEndpoints = List(
        GET  -> "/fr/service/persistence/crud/orbeon/configuration/data/_/data.xml",
        GET  -> "/fr/service/persistence/reindex",
        GET  -> "/fr/service/persistence/verify-encryption",
        POST -> "/fr/service/persistence/verify-encryption"
      )

      for ((method, url) <- protectedPersistenceEndpoints) {
        val status = connectStatus(url, method, credentials = None)
        assert(status == 403, s"Expected 403 for unconfigured $method $url, got $status")
      }

      // Configuration role (`oxf.fr.configuration.roles`) must NOT grant global `/fr/service/persistence/reindex`
      val configCreds = Credentials(UserAndGroup("alice", None), List(SimpleRole("config-admin")), Nil)
      DynamicTestPropertyProvider.withOverrides(
        FormBuilderPermissionsOps.ConfigurationRolesPropertyName -> ("string", "config-admin")
      ) {
        assert(connectStatus("/fr/service/persistence/reindex", GET, Some(configCreds)) == 403)
      }
    }

  }
}
