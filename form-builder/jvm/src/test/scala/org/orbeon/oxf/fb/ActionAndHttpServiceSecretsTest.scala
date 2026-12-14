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

import com.sun.net.httpserver.{HttpExchange, HttpServer}
import org.orbeon.io.CharsetNames
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.fr.{FormRunnerSecretAccess, XMLNames}
import org.orbeon.oxf.resources.ResourceManagerWrapper
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport}
import org.orbeon.oxf.xforms.action.XFormsAPI.{insert, setvalue, show}
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.control.controls.XFormsSelect1Control
import org.orbeon.oxf.xforms.control.{XFormsComponentControl, XFormsControl}
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.oxf.xforms.event.XFormsEvent.{ActionPropertyGetter, PropertyValue}
import org.orbeon.scaxon.NodeConversions
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import java.net.InetSocketAddress
import java.util as ju
import java.util.Base64 as JBase64
import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*


class ActionAndHttpServiceSecretsTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormBuilderSupport {

  import Private.*

  describe("Form Builder HTTP Service Editor & Action Editor Secret Integration") {

    it("must configure, round-trip, and Test service-level Secret headers and Basic Auth credentials scoped to the edited form") {
      assume(Version.isPE)
      withEmbeddedHttpServer { (baseUrl, recordedRequests) =>
        val allowedPrefix = s"$baseUrl/allowed/"

        DynamicTestPropertyProvider.withDefinitionOverrides(
          secretDef("oxf.fr.secret.global-key.*.*",       "global-secret-val",       Some("service"), None),
          secretDef("oxf.fr.secret.server-only.*.*",      "server-only-val",         Some("none"),    None),
          secretDef("oxf.fr.secret.crm-token.acme.claim", "acme-claim-crm-val",      Some("service"), Some(allowedPrefix)),
          secretDef("oxf.fr.secret.basic-pwd.acme.*",     "acme-basic-password-val", Some("service"), Some(allowedPrefix)),
          secretDef("oxf.fr.secret.other-app-key.hr.*",   "hr-secret-val",           Some("service"), None)
        ) {
          withTestExternalContext { _ =>
            val doc = setupDocument(buildFormBuilderHostDoc())
            withActionAndDoc(doc) {
              // 1. Open HTTP Services Editor (loads existing `sample-get` service) and add a new `crm-api` service tab
              doc.withOutermostActionHandler {
                dispatch(name = "fb-show-dialog", effectiveId = "dialog-http-services")
              }

              val serviceDialogComp = findControlByStaticId(doc, "dialog-http-services").get.asInstanceOf[XFormsComponentControl]
              val serviceModel      = serviceDialogComp.nestedContainerOpt.get.models.find(_.getId == "model").get
              val availableSecrets  = (serviceModel.findInstance("fb-available-secrets").get.rootElement / "secret").map(_.attValue("name")).toList

              // Only `service`/`xpath` secrets in scope for `(acme, claim)` are listed; `server-only` and `hr.*` are excluded
              assert(availableSecrets == List("basic-pwd", "crm-token", "global-key"))

              val httpListCtrl = findControlsByStaticId(doc, "fb-http-services-list").head
              doc.withOutermostActionHandler {
                dispatch(name = "fr-tabbable-add", effectiveId = httpListCtrl.effectiveId)
              }
              doc.synchronizeAndRefresh()

              val subElem = (serviceModel.getDefaultInstance.rootElement / "submission").last
              val reqElem = (subElem / "request").head
              setvalue(subElem / "name", "crm-api")
              setvalue(reqElem / "method", "get")
              setvalue(reqElem / "resource", s"$baseUrl/allowed/customers")
              setvalue(reqElem / "is-auth", "true")
              setvalue(reqElem / "username", "api-user")
              setvalue(reqElem / "password-type", "secret")
              setvalue(reqElem / "password-secret", "basic-pwd")

              // Insert two headers: one Secret (`Bearer token`), one Text
              val headerTemplate = serviceModel.findInstance("fb-header-template").get.rootElement
              insert(into = reqElem / "headers", origin = List(headerTemplate, headerTemplate))
              val dialogHeaders = (reqElem / "headers" / "header").toList
              setvalue(dialogHeaders(0) /@ "name", "X-Bearer")
              setvalue(dialogHeaders(0) /@ "type", "secret")
              setvalue(dialogHeaders(0) /@ "secret-name", "crm-token")
              setvalue(dialogHeaders(0) /@ "secret-format", "bearer")

              setvalue(dialogHeaders(1) /@ "name", "X-Client")
              setvalue(dialogHeaders(1) /@ "type", "text")
              setvalue(dialogHeaders(1) /@ "value", "orbeon-fb")

              doc.synchronizeAndRefresh()

              // 2. Click Test inside HTTP Service Editor (running under `orbeon/builder`, scoped to authorized `(acme, claim)`)
              val testTriggerEffId = findControlsByStaticId(doc, "fb-service-test-trigger").last.effectiveId
              recordedRequests.clear()
              doc.withOutermostActionHandler {
                dispatch(name = "DOMActivate", effectiveId = testTriggerEffId)
              }

              val allowedTestReq = recordedRequests.poll()
              assert(allowedTestReq ne null)
              assert(allowedTestReq.path == "/allowed/customers")
              assert(allowedTestReq.header("X-Bearer").contains("Bearer acme-claim-crm-val"))
              assert(allowedTestReq.header("X-Client").contains("orbeon-fb"))
              val expectedBasic = "Basic " + JBase64.getEncoder.encodeToString("api-user:acme-basic-password-val".getBytes(CharsetNames.Utf8))
              assert(allowedTestReq.header("Authorization").contains(expectedBasic))

              // Non-allowed URL during Test must NOT receive `@fr:secret-allowed-urls`-restricted secrets
              setvalue(reqElem / "resource", s"$baseUrl/forbidden/customers")
              doc.synchronizeAndRefresh()
              recordedRequests.clear()
              doc.withOutermostActionHandler {
                dispatch(name = "DOMActivate", effectiveId = testTriggerEffId)
              }
              val forbiddenTestReq = recordedRequests.poll()
              assert(forbiddenTestReq ne null)
              assert(forbiddenTestReq.path == "/forbidden/customers")
              assert(forbiddenTestReq.header("X-Bearer").contains("Bearer"))
              assert(! forbiddenTestReq.header("X-Bearer").exists(_.contains("acme-claim-crm-val")))

              // Restore allowed URL and Save the HTTP Service
              setvalue(reqElem / "resource", s"$baseUrl/allowed/customers")
              doc.synchronizeAndRefresh()
              doc.withOutermostActionHandler {
                dispatch(name = "DOMActivate", effectiveId = findControlByStaticId(doc, "fb-service-save").get.effectiveId)
              }

              val editedModel =
                (doc.findInstance("fb-form-instance").get.rootElement / "head" / "model")
                  .find(_.id == "fr-form-model")
                  .get
              val savedSub = (editedModel / "submission").find(_.id == "crm-api-submission").get
              assert(savedSub.attValue("*:username") == "api-user")
              assert(savedSub.attValue("*:password") == "{fr:secret('basic-pwd')}")

              val savedHeaders = (savedSub / "header").toList
              assert(savedHeaders.size == 2)
              assert((savedHeaders(0) / "name").stringValue == "X-Bearer")
              assert((savedHeaders(0) / "value").head.attValueOpt("value").contains("concat('Bearer ', fr:secret('crm-token'))"))
              assert((savedHeaders(1) / "name").stringValue == "X-Client")
              assert((savedHeaders(1) / "value").head.attValueOpt("value").isEmpty)
              assert((savedHeaders(1) / "value").stringValue == "orbeon-fb")

              // 3. Re-opening the saved HTTP service must recognize Secret Basic Auth and Secret Bearer header losslessly
              doc.withOutermostActionHandler {
                dispatch(
                  name        = "fb-show-dialog",
                  effectiveId = "dialog-http-services",
                  properties  = Map("submission-name" -> Some("crm-api"))
                )
              }
              val reloadedSub =
                (serviceModel.getDefaultInstance.rootElement / "submission")
                  .find(s => (s / "name").stringValue == "crm-api")
                  .get
              val reloadedReq     = (reloadedSub / "request").head
              val reloadedHeaders = (reloadedReq / "headers" / "header").toList
              assert((reloadedReq / "password-type").stringValue == "secret")
              assert((reloadedReq / "password-secret").stringValue == "basic-pwd")
              assert(reloadedHeaders(0).attValue("type") == "secret")
              assert(reloadedHeaders(0).attValue("secret-name") == "crm-token")
              assert(reloadedHeaders(0).attValue("secret-format") == "bearer")
              assert(reloadedHeaders(1).attValue("type") == "text")
              assert(reloadedHeaders(1).attValue("value") == "orbeon-fb")
            }
          }
        }
      }
    }

    it("must recognize, restrict to HTTP headers, allow open secret names, and round-trip Visual <-> Code in Action Editor") {
      assume(Version.isPE)
      DynamicTestPropertyProvider.withDefinitionOverrides(
        secretDef("oxf.fr.secret.crm-token.acme.claim", "acme-claim-crm-val", Some("service"), None),
        secretDef("oxf.fr.secret.server-only.*.*",      "server-only-val",    Some("none"),    None)
      ) {
        withTestExternalContext { _ =>
          val doc = setupDocument(buildFormBuilderHostDoc())
          withActionAndDoc(doc) {
            // Open existing `existing-secret-action` in Action Editor
            doc.withOutermostActionHandler {
              show("fb-action-dialog", ActionPropertyGetter(List(PropertyValue("action-name", Some("existing-secret-action")))))
            }
            doc.synchronizeAndRefresh()

            val actionEditorModel = doc.models.find(_.getId == "fb-action-editor-model").get
            val availableSecrets  = (actionEditorModel.findInstance("available-secrets-instance").get.rootElement / "secret").map(_.attValue("name")).toList
            assert(availableSecrets == List("crm-token"))

            val editorInst       = actionEditorModel.findInstance("fb-action-editor-instance").get.rootElement
            val actionEditorElem = (editorInst / "action-editor").head
            val serviceCall      = (actionEditorElem / "action" / "service-call").head
            val headerRow        = (serviceCall / "header").head

            // Recognized as Secret (`bearer`, `crm-token`)
            assert(headerRow.attValue("_source-type") == "secret")
            assert(headerRow.attValue("_secret-name") == "crm-token")
            assert(headerRow.attValue("_secret-format") == "bearer")

            // Destination dropdown (`fb-parameter-or-header`) must only list HTTP Headers (`h:...`), excluding URL parameters (`p:...`)
            val destSelectCtrl = findControlByStaticId(doc, "fb-parameter-or-header").get
            val innerDestSel =
              ControlsIterator(destSelectCtrl, includeSelf = true)
                .collectFirst { case s: XFormsSelect1Control => s }
                .get
            val destValues = innerDestSel.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).map(_._2).filter(_ != Left("")).toList
            assert(destValues == List(Left("h:'Authorization'"), Left("h:'X-Api-Key'")))

            // Enter an unconfigured future secret name (open selection) in raw format
            val secretPickerCtrl =
              ControlsIterator(doc.controls.getCurrentControlTree)
                .collectFirst {
                  case c: XFormsComponentControl
                    if c.staticControl.commonBinding.bindingElemId.contains("fr-dropdown-select1-search") &&
                       c.boundNodeOpt.exists(_.getLocalPart == "_secret-name") => c
                }
                .get
            doc.withOutermostActionHandler {
              dispatch(
                name        = "fr-change",
                effectiveId = secretPickerCtrl.effectiveId,
                properties  = Map("fr-value" -> Some("future-prod-secret"))
              )
            }
            setvalue(headerRow /@ "_secret-format", "raw")
            setvalue(headerRow / "dropdown-value", "h:'X-Api-Key'")
            doc.synchronizeAndRefresh()

            // Switch Visual -> Code -> Visual and verify lossless round-tripping
            val modeTriggers =
              ControlsIterator(doc.controls.getCurrentControlTree)
                .filter(c => c.getLabel(EventCollector.Throw).exists(l => l == "Code" || l == "Visual"))
                .toList
            val codeTrigger   = modeTriggers.find(_.getLabel(EventCollector.Throw).contains("Code")).get
            val visualTrigger = modeTriggers.find(_.getLabel(EventCollector.Throw).contains("Visual")).get

            doc.withOutermostActionHandler {
              dispatch(name = "DOMActivate", effectiveId = codeTrigger.effectiveId)
            }
            val xmlSource = (actionEditorElem / "xml-source").stringValue
            assert(xmlSource.contains("""<fr:header name="X-Api-Key" value="fr:secret('future-prod-secret')"/>"""))
            assert(! xmlSource.contains("_source-type"))
            assert(! xmlSource.contains("_secret-name"))

            doc.withOutermostActionHandler {
              dispatch(name = "DOMActivate", effectiveId = visualTrigger.effectiveId)
            }
            val roundTrippedHeader = (actionEditorElem / "action" / "service-call" / "header").head
            assert(roundTrippedHeader.attValue("_source-type") == "secret")
            assert(roundTrippedHeader.attValue("_secret-name") == "future-prod-secret")
            assert(roundTrippedHeader.attValue("_secret-format") == "raw")

            // Save action and verify saved `<fb:action>` in `fb-form-instance` has clean canonical XML
            doc.withOutermostActionHandler {
              dispatch(name = "DOMActivate", effectiveId = findControlByStaticId(doc, "fb-action-save").get.effectiveId)
            }
            val editedModel =
              (doc.findInstance("fb-form-instance").get.rootElement / "head" / "model")
                .find(_.id == "fr-form-model")
                .get
            val savedActionHeader =
              (editedModel / "action")
                .find(_.attValue("name") == "existing-secret-action")
                .toList
                .flatMap(a => (a / "service-call" / "header").toList)
                .head
            assert(savedActionHeader.attValue("name") == "X-Api-Key")
            assert(savedActionHeader.attValue("value") == "fr:secret('future-prod-secret')")
            assert(savedActionHeader.attValueOpt("_source-type").isEmpty)

            // Process Editor `ProcessUI.formContextXml()` exposes the exact same form-scoped secrets for `send(headers = ...)`
            val fbProcessFormCtx = org.orbeon.oxf.fb.process.ProcessUI.formContextXml()
            val fbProcessSecrets = (fbProcessFormCtx / "secrets" / "item").map(_.attValue("value")).toList
            assert(fbProcessSecrets == List("crm-token"))
          }
        }
      }
    }
  }

  private object Private {

    case class RecordedRequest(method: String, path: String, headers: Map[String, String]) {
      def header(name: String): Option[String] =
        headers.collectFirst { case (k, v) if k.equalsIgnoreCase(name) => v }
    }

    def findControlsByStaticId(doc: org.orbeon.oxf.xforms.XFormsContainingDocument, staticId: String): List[XFormsControl] =
      ControlsIterator(doc.controls.getCurrentControlTree)
        .filter(_.staticControl.staticId == staticId)
        .toList

    def findControlByStaticId(doc: org.orbeon.oxf.xforms.XFormsContainingDocument, staticId: String): Option[XFormsControl] =
      findControlsByStaticId(doc, staticId).headOption

    def secretDef(
      name       : String,
      value      : String,
      accessOpt  : Option[String],
      allowedUrls: Option[String]
    ): DynamicTestPropertyProvider.PropertyDef = {
      val extMap = new ju.LinkedHashMap[String, String]()
      accessOpt.foreach(a => extMap.put(FormRunnerSecretAccess.SecretAccessQName.uriQualifiedName, a))
      allowedUrls.foreach(u => extMap.put(FormRunnerSecretAccess.SecretAllowedUrlsQName.uriQualifiedName, u))
      DynamicTestPropertyProvider.PropertyDef(
        getName                = name,
        getValue               = value,
        getType                = "string",
        isEncrypted            = true,
        getExtensionAttributes = ju.Collections.unmodifiableMap(extMap)
      )
    }

    def buildFormBuilderHostDoc() = {
      val doc =
        NodeConversions.elemToOrbeonDom(
          <xh:html
            xml:lang="en"
            xmlns:xh="http://www.w3.org/1999/xhtml"
            xmlns:xf="http://www.w3.org/2002/xforms"
            xmlns:xs="http://www.w3.org/2001/XMLSchema"
            xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
            xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
            xmlns:fb="http://orbeon.org/oxf/xml/form-builder"
            xmlns:xbl="http://www.w3.org/ns/xbl">
            <xh:head>
              <xf:model
                id="fr-form-model"
                xxf:expose-xpath-types="true"
                xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary">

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

                        <fb:instance id="sample-get-instance" class="fr-service" xxf:exclude-result-prefixes="#all">
                          <body>&lt;params&gt;&lt;param name="query"/&gt;&lt;/params&gt;</body>
                        </fb:instance>
                        <fb:submission
                          id="sample-get-submission"
                          class="fr-service"
                          resource="https://api.example.com/search"
                          method="get"
                          serialization="none"
                          mediatype="none">
                          <xf:header>
                            <xf:name>Authorization</xf:name>
                            <xf:value/>
                          </xf:header>
                          <xf:header>
                            <xf:name>X-Api-Key</xf:name>
                            <xf:value/>
                          </xf:header>
                        </fb:submission>

                        <fb:listener
                          version="2018.2"
                          events="form-load-after-controls"
                          actions="existing-secret-action"/>
                        <fb:action name="existing-secret-action" version="2018.2">
                          <fr:service-call service="sample-get">
                            <fr:header name="Authorization" value="concat('Bearer ', fr:secret('crm-token'))"/>
                          </fr:service-call>
                        </fb:action>
                      </xf:model>
                    </xh:head>
                    <xh:body>
                      <fr:view>
                        <fr:body>
                          <fr:section id="section-1-section" bind="section-1-bind">
                            <xf:label ref="$form-resources/section-1/label"/>
                            <fr:grid id="grid-1-grid">
                              <fr:c x="1" y="1" w="12">
                                <xf:input id="control-1-control" bind="control-1-bind">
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

                <xf:instance id="fb-language-instance"><language>en</language></xf:instance>
                <xf:instance id="fb-components-instance"><components/></xf:instance>
                <xf:instance id="fr-xsl-output-instance">
                  <xsl:output xmlns:xsl="http://www.w3.org/1999/XSL/Transform" method="xml" omit-xml-declaration="yes" indent="yes"/>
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
                <xf:instance id="fr-form-resources" src="oxf:/forms/orbeon/builder/form/resources.xml"
                             xxf:readonly="true" xxf:cache="true" xxf:xinclude="true"/>
                <xf:instance id="fr-fr-resources" src="oxf:/apps/fr/i18n/resources.xml"
                             xxf:readonly="true" xxf:cache="true" xxf:xinclude="true"/>

                <xf:var name="form"               value="instance('fb-form-instance')"/>
                <xf:var name="model"              value="$form/xh:head/xf:model[@id = 'fr-form-model']"/>
                <xf:var name="body"               value="$form/xh:body/fr:view/fr:body"/>
                <xf:var name="resources"          value="$model/xf:instance[@id = 'fr-form-resources']/*"/>
                <xf:var name="current-resources"  value="$resources/resource[1]"/>
                <xf:var name="form-resources"     value="instance('fr-form-resources')/resource[@xml:lang = 'en']"/>
                <xf:var name="component-bindings" value="instance('fb-components-instance')//xbl:binding"/>
              </xf:model>
            </xh:head>
            <xh:body>
              <fb:dialog-http-services id="dialog-http-services" ref="$form" resources-ref="$form-resources"/>
              <xxf:dialog id="fb-confirmation-dialog" level="modal"><xf:label>Confirm</xf:label></xxf:dialog>
            </xh:body>
          </xh:html>
        )

      val dialogActionElem =
        ResourceManagerWrapper.instance
          .getContentAsOrbeonDom("/forms/orbeon/builder/form/dialog-action.xml")
          .getRootElement
          .deepCopy
      doc.getRootElement.element("body").add(dialogActionElem)
      doc
    }

    def withEmbeddedHttpServer[T](body: (String, ConcurrentLinkedQueue[RecordedRequest]) => T): T = {
      val recorded = new ConcurrentLinkedQueue[RecordedRequest]()
      val server   = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
      server.createContext("/", (exchange: HttpExchange) => {
        val headerMap =
          exchange.getRequestHeaders.entrySet().asScala.map { entry =>
            entry.getKey -> Option(entry.getValue).flatMap(_.asScala.headOption).getOrElse("")
          }.toMap
        val drain = exchange.getRequestBody
        while (drain.read() != -1) ()
        drain.close()

        recorded.add(
          RecordedRequest(
            method  = exchange.getRequestMethod,
            path    = exchange.getRequestURI.getPath,
            headers = headerMap
          )
        )

        val responseBytes = """{"ok":true}""".getBytes(CharsetNames.Utf8)
        exchange.getResponseHeaders.add("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(200, responseBytes.length.toLong)
        val os = exchange.getResponseBody
        os.write(responseBytes)
        os.close()
      })
      server.start()
      try {
        val port = server.getAddress.getPort
        body(s"http://127.0.0.1:$port", recorded)
      } finally {
        server.stop(0)
      }
    }
  }
}
