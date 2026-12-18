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

import com.sun.net.httpserver.{HttpExchange, HttpServer}
import org.orbeon.dom.QName
import org.orbeon.io.CharsetNames
import org.orbeon.oxf.fr.persistence.PersistencePropertyProvider
import org.orbeon.oxf.fr.persistence.attachments.FilesystemCRUD
import org.orbeon.oxf.fr.s3.S3Config
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.properties.{PropertySet, PropertyStore}
import org.orbeon.oxf.test.*
import org.orbeon.oxf.util.{ConfigurationSecretCrypto, CoreCrossPlatformSupport}
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xml.XMLConstants.XS_STRING_QNAME
import org.orbeon.oxf.xml.dom.IOSupport
import org.orbeon.saxon.function.{EnvironmentVariable, PropertiesStartsWith, Property as SaxonProperty}
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import java.net.{InetSocketAddress, URI}
import java.util as ju
import java.util.Base64 as JBase64
import java.util.concurrent.ConcurrentLinkedQueue
import scala.jdk.CollectionConverters.*


object FormRunnerSecretAccessTest {
  final case class RecordedRequest(
    method : String,
    path   : String,
    headers: Map[String, String]
  ) {
    def header(name: String): Option[String] =
      headers.collectFirst { case (k, v) if k.equalsIgnoreCase(name) => v }
  }
}

class FormRunnerSecretAccessTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport
     with XFormsSupport
     with XMLSupport {

  import FormRunnerSecretAccessTest.*
  import Private.*

  describe("FormRunnerSecretAccess URL prefix validation and SSRF defenses") {

    it("must validate allowed URL prefixes and reject non-HTTP schemes, userinfo, and fragments") {
      assert(FormRunnerSecretAccess.isValidAllowedUrlPrefix("https://api.crm.acme.com"))
      assert(FormRunnerSecretAccess.isValidAllowedUrlPrefix("https://api.crm.acme.com/v1/"))
      assert(FormRunnerSecretAccess.isValidAllowedUrlPrefix("http://127.0.0.1:8080/api"))

      assert(! FormRunnerSecretAccess.isValidAllowedUrlPrefix(""))
      assert(! FormRunnerSecretAccess.isValidAllowedUrlPrefix("   "))
      assert(! FormRunnerSecretAccess.isValidAllowedUrlPrefix("ftp://api.crm.acme.com/"))
      assert(! FormRunnerSecretAccess.isValidAllowedUrlPrefix("echo:"))
      assert(! FormRunnerSecretAccess.isValidAllowedUrlPrefix("/relative/path"))
      assert(! FormRunnerSecretAccess.isValidAllowedUrlPrefix("https://user:pass@api.crm.acme.com/"))
      assert(! FormRunnerSecretAccess.isValidAllowedUrlPrefix("https://api.crm.acme.com/#frag"))
    }

    it("must enforce origin, port, path-segment boundary, and path-traversal checks on target URIs") {
      val allowed = List("https://api.crm.acme.com/v1/", "http://internal.acme.local:8080/hooks")

      // Matching origins and segment boundaries
      assert(FormRunnerSecretAccess.isTargetUriAllowed(URI.create("https://api.crm.acme.com/v1"), allowed))
      assert(FormRunnerSecretAccess.isTargetUriAllowed(URI.create("https://api.crm.acme.com/v1/"), allowed))
      assert(FormRunnerSecretAccess.isTargetUriAllowed(URI.create("https://api.crm.acme.com/v1/leads?source=form"), allowed))
      assert(FormRunnerSecretAccess.isTargetUriAllowed(URI.create("https://API.CRM.ACME.COM:443/v1/leads"), allowed))
      assert(FormRunnerSecretAccess.isTargetUriAllowed(URI.create("http://internal.acme.local:8080/hooks/notify"), allowed))

      // Domain-confusion, scheme-confusion, port-confusion, and sibling-path attacks
      assert(! FormRunnerSecretAccess.isTargetUriAllowed(URI.create("https://api.crm.acme.com.evil.org/v1/leads"), allowed))
      assert(! FormRunnerSecretAccess.isTargetUriAllowed(URI.create("http://api.crm.acme.com/v1/leads"), allowed))
      assert(! FormRunnerSecretAccess.isTargetUriAllowed(URI.create("https://api.crm.acme.com:8443/v1/leads"), allowed))
      assert(! FormRunnerSecretAccess.isTargetUriAllowed(URI.create("https://api.crm.acme.com/v10/leads"), allowed))
      assert(! FormRunnerSecretAccess.isTargetUriAllowed(URI.create("https://api.crm.acme.com/v2/leads"), allowed))

      // Dot-segment and percent-encoded path traversal attacks
      assert(! FormRunnerSecretAccess.isTargetUriAllowed(URI.create("https://api.crm.acme.com/v1/../admin"), allowed))
      assert(! FormRunnerSecretAccess.isTargetUriAllowed(URI.create("https://api.crm.acme.com/v1/%2e%2e/admin"), allowed))
      assert(! FormRunnerSecretAccess.isTargetUriAllowed(URI.create("https://api.crm.acme.com/v1/%2E%2E/admin"), allowed))
      assert(! FormRunnerSecretAccess.isTargetUriAllowed(URI.create("https://api.crm.acme.com/v1/leads%2f..%2fadmin"), allowed))
    }

    it("must validate clean user secret identifier names without dots or wildcards") {
      assert(FormRunnerSecretAccess.isValidSecretName("crm-token"))
      assert(FormRunnerSecretAccess.isValidSecretName("stripe_api_key_2"))
      assert(! FormRunnerSecretAccess.isValidSecretName(""))
      assert(! FormRunnerSecretAccess.isValidSecretName("-leading-dash"))
      assert(! FormRunnerSecretAccess.isValidSecretName("crm.token"))
      assert(! FormRunnerSecretAccess.isValidSecretName("crm*"))
      assert(! FormRunnerSecretAccess.isValidSecretName("field-encryption.password"))
    }
  }

  describe("PersistencePropertyProvider secret unwrapping, guardrails, and KEK rotation") {

    val kek1 = "Kek-One-Strong-Passphrase-2026!#99"
    val kek2 = "Kek-Two-Rotated-Passphrase-2026!$88"

    it("must unwrap encrypted secrets, enforce policy-bound AAD, reject plaintext/forbidden properties, and update composite ETag on KEK rotation") {
      withTestKekBootProperties(activeKek = kek1) {
        val crmName       = "oxf.fr.secret.crm-token.hr.*"
        val crmExt        = Map(
          FormRunnerSecretAccess.SecretAccessQName      -> "service",
          FormRunnerSecretAccess.SecretAllowedUrlsQName -> "https://api.crm.acme.com/"
        )
        val crmEnvelope   = ConfigurationSecretCrypto.encrypt(crmName, "live-crm-bearer-secret", crmExt)
        val fieldEncEnv   = ConfigurationSecretCrypto.encrypt("oxf.fr.field-encryption.password", "Field-Enc-Key-2026-Strong!99")

        // Also build maliciously re-wrapped system keys attempting to set `fr:secret-access="xpath"`
        val escalatedSysExt  = Map(FormRunnerSecretAccess.SecretAccessQName -> "xpath")
        val escalatedSysEnv  = ConfigurationSecretCrypto.encrypt("oxf.fr.access-token.password", "Access-Token-Key-2026!", escalatedSysExt)
        val escalatedSmtpEnv = ConfigurationSecretCrypto.encrypt("oxf.xforms.xbl.fr.friendly-captcha.private-key.hr.onboarding", "Escalated-Captcha!", escalatedSysExt)
        val regularPropEnv   = ConfigurationSecretCrypto.encrypt("oxf.custom.my-regular-prop", "regular-prop-secret")
        val frMcpEnv         = ConfigurationSecretCrypto.encrypt("oxf.fr.mcp.token.password", "Mcp-Shared-Signing-Pass-2026!")
        val fbMcpEnv         = ConfigurationSecretCrypto.encrypt("oxf.fb.mcp.token.password", "Mcp-Builder-Legacy-Pass-2026!")
        val frAiApiEnv       = ConfigurationSecretCrypto.encrypt("oxf.fr.ai.proxy.api-key", "AIza-ShortKey")
        val smtpGlobalEnv    = ConfigurationSecretCrypto.encrypt("oxf.fr.email.smtp.credentials.*.*", "smtp-app-pwd")
        val sendgridScoped   = ConfigurationSecretCrypto.encrypt("oxf.fr.email.sendgrid.api-key.hr.onboarding", "SG.short-token")
        val recaptchaBare    = ConfigurationSecretCrypto.encrypt("oxf.xforms.xbl.fr.recaptcha.v2.private-key", "6Lc-recaptcha-secret")
        val s3AccessKeyEnv   = ConfigurationSecretCrypto.encrypt("oxf.fr.s3.archive.accesskey", "AKIA-ARCHIVE-01")
        val s3SecretKeyEnv   = ConfigurationSecretCrypto.encrypt("oxf.fr.s3.archive.secretaccesskey", "s3-archive-secret-01")
        val s3BucketEncEnv   = ConfigurationSecretCrypto.encrypt("oxf.fr.s3.archive.bucket", "encrypted-bucket-not-allowed")
        val s3WildcardEnv    = ConfigurationSecretCrypto.encrypt("oxf.fr.s3.*.secretaccesskey", "wildcard-not-allowed")

        val dbXml =
          s"""<properties xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
             |    <property as="xs:string" name="oxf.fr.default-language.*.*" value="fr"/>
             |    <property
             |        as="xs:string"
             |        name="$crmName"
             |        encrypted="true"
             |        fr:secret-access="service"
             |        fr:secret-allowed-urls="https://api.crm.acme.com/"
             |        value="$crmEnvelope"/>
             |    <property
             |        as="xs:string"
             |        name="oxf.fr.field-encryption.password"
             |        encrypted="true"
             |        value="$fieldEncEnv"/>
             |    <property as="xs:string" name="oxf.fr.mcp.token.password" encrypted="true" value="$frMcpEnv"/>
             |    <property as="xs:string" name="oxf.fb.mcp.token.password" encrypted="true" value="$fbMcpEnv"/>
             |    <property as="xs:string" name="oxf.fr.ai.proxy.api-key" encrypted="true" value="$frAiApiEnv"/>
             |    <property as="xs:string" name="oxf.fr.email.smtp.credentials.*.*" encrypted="true" value="$smtpGlobalEnv"/>
             |    <property as="xs:string" name="oxf.fr.email.sendgrid.api-key.hr.onboarding" encrypted="true" value="$sendgridScoped"/>
             |    <property as="xs:string" name="oxf.xforms.xbl.fr.recaptcha.v2.private-key" encrypted="true" value="$recaptchaBare"/>
             |    <property as="xs:string" name="oxf.fr.s3.archive.bucket" value="corp-archive"/>
             |    <property as="xs:string" name="oxf.fr.s3.archive.accesskey" encrypted="true" value="$s3AccessKeyEnv"/>
             |    <property as="xs:string" name="oxf.fr.s3.archive.secretaccesskey" encrypted="true" value="$s3SecretKeyEnv"/>
             |    <!-- Forbidden boot crypto property -->
             |    <property as="xs:string" name="oxf.crypto.root.key" value="Evil-Boot-Override!"/>
             |    <property as="xs:boolean" name="oxf.crypto.fips-mode" value="false"/>
             |    <!-- Unencrypted sensitive & user-secret properties must be rejected -->
             |    <property as="xs:string" name="oxf.fr.s3.secretaccesskey" value="plaintext-aws-secret"/>
             |    <property as="xs:string" name="oxf.fr.secret.leaked.*.*" value="plaintext-user-secret"/>
             |    <!-- Encrypted regular property must be rejected -->
             |    <property as="xs:string" name="oxf.custom.my-regular-prop" encrypted="true" value="$regularPropEnv"/>
             |    <property as="xs:string" name="oxf.fr.s3.archive.bucket" encrypted="true" value="$s3BucketEncEnv"/>
             |    <property as="xs:string" name="oxf.fr.s3.*.secretaccesskey" encrypted="true" value="$s3WildcardEnv"/>
             |    <!-- Hard-locked system keys attempting non-none fr:secret-access must be rejected -->
             |    <property
             |        as="xs:string"
             |        name="oxf.fr.access-token.password"
             |        encrypted="true"
             |        fr:secret-access="xpath"
             |        value="$escalatedSysEnv"/>
             |    <property
             |        as="xs:string"
             |        name="oxf.xforms.xbl.fr.friendly-captcha.private-key.hr.onboarding"
             |        encrypted="true"
             |        fr:secret-access="xpath"
             |        value="$escalatedSmtpEnv"/>
             |</properties>""".stripMargin

        val rawDefs   = PropertyStore.parseToPropertyDefinitions(IOSupport.readOrbeonDom(dbXml))
        val unwrapped = PersistencePropertyProvider.processDatabasePropertyDefinitions(rawDefs)
        val store     = PropertyStore.fromPropertyDefinitions(unwrapped.asScala, "etag1")
        val ps        = store.globalPropertySet

        // Valid plain and encrypted properties are loaded and unwrapped
        assert(ps.getNonBlankString("oxf.fr.default-language.*.*").contains("fr"))
        assert(ps.getNonBlankString("oxf.fr.field-encryption.password").contains("Field-Enc-Key-2026-Strong!99"))
        assert(ps.getNonBlankString("oxf.fr.mcp.token.password").contains("Mcp-Shared-Signing-Pass-2026!"))
        assert(ps.getNonBlankString("oxf.fb.mcp.token.password").contains("Mcp-Builder-Legacy-Pass-2026!"))
        assert(ps.getNonBlankString("oxf.fr.ai.proxy.api-key").contains("AIza-ShortKey"))
        assert(ps.getNonBlankString("oxf.fr.email.smtp.credentials.*.*").contains("smtp-app-pwd"))
        assert(ps.getNonBlankString("oxf.fr.email.sendgrid.api-key.hr.onboarding").contains("SG.short-token"))
        assert(ps.getNonBlankString("oxf.xforms.xbl.fr.recaptcha.v2.private-key").contains("6Lc-recaptcha-secret"))
        assert(ps.getNonBlankString("oxf.fr.s3.archive.bucket").contains("corp-archive"))
        assert(ps.getNonBlankString("oxf.fr.s3.archive.accesskey").contains("AKIA-ARCHIVE-01"))
        assert(ps.getNonBlankString("oxf.fr.s3.archive.secretaccesskey").contains("s3-archive-secret-01"))
        assert(ps.getPropertyOpt("oxf.fr.s3.*.secretaccesskey").isEmpty)
        assert(FormRunnerSecretAccess.isAllowedEncryptedDatabaseProperty("oxf.fr.s3.archive.accesskey"))
        assert(FormRunnerSecretAccess.isAllowedEncryptedDatabaseProperty("oxf.fr.s3.archive.secretaccesskey"))
        assert(! FormRunnerSecretAccess.isAllowedEncryptedDatabaseProperty("oxf.fr.s3.archive.bucket"))
        assert(! FormRunnerSecretAccess.isAllowedEncryptedDatabaseProperty("oxf.fr.s3.secretaccesskey"))
        assert(! FormRunnerSecretAccess.isAllowedEncryptedDatabaseProperty("oxf.fr.s3.*.secretaccesskey"))
        val crmProp = ps.getPropertyOpt("oxf.fr.secret.crm-token.hr.onboarding").get
        assert(crmProp.stringValue == "live-crm-bearer-secret")
        assert(crmProp.encrypted)
        assert(crmProp.extensionAttributes == crmExt)

        // Forbidden, plaintext-sensitive, encrypted-regular, and policy-escalated system properties were dropped
        assert(ps.getPropertyOpt("oxf.crypto.root.key").isEmpty)
        assert(ps.getPropertyOpt("oxf.crypto.fips-mode").isEmpty)
        assert(ps.getPropertyOpt("oxf.fr.s3.secretaccesskey").isEmpty)
        assert(ps.getPropertyOpt("oxf.fr.secret.leaked.*.*").isEmpty)
        assert(ps.getPropertyOpt("oxf.custom.my-regular-prop").isEmpty)
        assert(ps.getPropertyOpt("oxf.fr.access-token.password").isEmpty)
        assert(ps.getPropertyOpt("oxf.xforms.xbl.fr.friendly-captcha.private-key.hr.onboarding").isEmpty)

        val etagKek1 = PersistencePropertyProvider.buildCompositeETag("http-etag-1")

        // SQL tamper test: escalating `fr:secret-access` from `service` to `xpath` or stripping `fr:secret-allowed-urls`
        // fails AAD verification and drops only the tampered property while keeping sibling properties intact
        val tamperedXml =
          s"""<properties xmlns:xs="http://www.w3.org/2001/XMLSchema" xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
             |    <property as="xs:string" name="oxf.fr.default-language.*.*" value="de"/>
             |    <property
             |        as="xs:string"
             |        name="$crmName"
             |        encrypted="true"
             |        fr:secret-access="xpath"
             |        value="$crmEnvelope"/>
             |</properties>""".stripMargin
        val tamperedPs =
          PropertyStore.fromPropertyDefinitions(
            PersistencePropertyProvider.processDatabasePropertyDefinitions(
              PropertyStore.parseToPropertyDefinitions(IOSupport.readOrbeonDom(tamperedXml))
            ).asScala,
            "etag-tampered"
          ).globalPropertySet
        assert(tamperedPs.getNonBlankString("oxf.fr.default-language.*.*").contains("de"))
        assert(tamperedPs.getPropertyOpt("oxf.fr.secret.crm-token.hr.onboarding").isEmpty)

        // KEK rotation: KEK_2 active + KEK_1 in `.read-fallback` -> composite ETag updates & secrets still unwrap
        withTestKekBootProperties(activeKek = kek2, fallbackKekOpt = Some(kek1)) {
          val etagRotated = PersistencePropertyProvider.buildCompositeETag("http-etag-1")
          assert(etagRotated != etagKek1)

          val rotatedPs =
            PropertyStore.fromPropertyDefinitions(
              PersistencePropertyProvider.processDatabasePropertyDefinitions(rawDefs).asScala,
              etagRotated
            ).globalPropertySet
          assert(rotatedPs.getNonBlankString("oxf.fr.secret.crm-token.hr.onboarding").contains("live-crm-bearer-secret"))
          assert(rotatedPs.getNonBlankString("oxf.fr.field-encryption.password").contains("Field-Enc-Key-2026-Strong!99"))
        }

        // KEK mismatch without `.read-fallback`: non-destructively skips unreadable secrets without crashing
        withTestKekBootProperties(activeKek = kek2, fallbackKekOpt = None) {
          val mismatchPs =
            PropertyStore.fromPropertyDefinitions(
              PersistencePropertyProvider.processDatabasePropertyDefinitions(rawDefs).asScala,
              "etag-mismatch"
            ).globalPropertySet
          assert(mismatchPs.getNonBlankString("oxf.fr.default-language.*.*").contains("fr"))
          assert(mismatchPs.getPropertyOpt("oxf.fr.secret.crm-token.hr.onboarding").isEmpty)
          assert(mismatchPs.getPropertyOpt("oxf.fr.field-encryption.password").isEmpty)
        }
      }
    }
  }

  describe("End-to-end `fr:secret()` enforcement across XPath binds, `<xf:submission>`, `echo:`, and `send(...)`") {

    it("must enforce `none`, `service` (with URL prefixes), and `xpath` access levels in a live Form Runner document") {
      withEmbeddedHttpServer { (baseUrl, recordedRequests) =>
        val allowedPrefix = s"$baseUrl/allowed/"

        DynamicTestPropertyProvider.withDefinitionOverrides(
          DynamicTestPropertyProvider.PropertyDef(
            getName       = "oxf.fr.detail.formula.allowed-functions.tests.secret-access",
            getValue      = "+fr:run-process",
            getType       = "string",
            getNamespaces = ju.Collections.singletonMap("fr", XMLNames.FR)
          ),
          secretDef(
            name        = "oxf.fr.secret.server-only-token.*.*",
            value       = "server-only-secret-val",
            accessOpt   = Some("none"),
            allowedUrls = None
          ),
          secretDef(
            name        = "oxf.fr.secret.crm-token.tests.*",
            value       = "crm-service-secret-val",
            accessOpt   = Some("service"),
            allowedUrls = Some(allowedPrefix)
          ),
          secretDef(
            name        = "oxf.fr.secret.signing-key.tests.secret-access",
            value       = "xpath-signing-secret-val",
            accessOpt   = Some("xpath"),
            allowedUrls = None
          ),
          secretDef(
            name        = "oxf.fr.secret.hr-only-key.hr.*",
            value       = "hr-scoped-secret-val",
            accessOpt   = Some("xpath"),
            allowedUrls = None
          )
        ) {
          val (processorService, docOpt, _) =
            runFormRunner("tests", "secret-access", "new")

          withTestExternalContext { _ =>
            withFormRunnerDocument(processorService, docOpt.get) {

              // 1. JVM PropertySet can read `none` secrets directly, while all form XPath contexts see empty for `none` and `service`
              assert(
                CoreCrossPlatformSupport.properties
                  .getNonBlankString("oxf.fr.secret.server-only-token.tests.secret-access")
                  .contains("server-only-secret-val")
              )

              assert(resolveFormElementValue("none-secret")               == "")
              assert(resolveFormElementValue("service-secret-in-bind")    == "")
              assert(resolveFormElementValue("xpath-secret-in-bind")      == "xpath-signing-secret-val")
              assert(resolveFormElementValue("other-app-secret-in-bind")  == "")

              // Unrestricted XPath property helpers (used by XBL/process expressions) must also block encrypted secrets
              assert(SaxonProperty.propertyAsString("oxf.fr.secret.signing-key.tests.secret-access", None).isEmpty)
              assert(PropertiesStartsWith.propertiesStartsWith("oxf.fr.secret").isEmpty)
              assert(FormRunner.xpathFormRunnerStringProperty("oxf.fr.secret.signing-key").isEmpty)
              assert(FormRunner.xpathFormRunnerStringProperty("oxf.fr.secret.crm-token").isEmpty)

              // 2. `echo:` submission must NEVER receive `service` secrets
              XFormsAPI.dispatch(
                name       = "my-send-submission",
                targetId   = Names.FormModel,
                properties = Map(
                  "submission-id" -> Some("echo-submission"),
                  "target-url"    -> Some("echo:")
                )
              )
              assert(recordedRequests.isEmpty)

              // 3. Outbound `<xf:submission>` to a non-allowed path on the same host must NOT receive the `service` secret
              recordedRequests.clear()
              XFormsAPI.dispatch(
                name       = "my-send-submission",
                targetId   = Names.FormModel,
                properties = Map(
                  "submission-id" -> Some("http-bearer-submission"),
                  "target-url"    -> Some(s"$baseUrl/forbidden/endpoint")
                )
              )
              val forbiddenReq = recordedRequests.poll()
              assert(forbiddenReq ne null)
              assert(forbiddenReq.path == "/forbidden/endpoint")
              assert(forbiddenReq.header("X-Api-Token").forall(_.isEmpty))
              assert(forbiddenReq.header("X-Server-Only").forall(_.isEmpty))

              // 4. Outbound `<xf:submission>` (`<xf:header>`) to an allowed URL prefix receives `crm-token` (but NEVER `server-only-token`)
              recordedRequests.clear()
              XFormsAPI.dispatch(
                name       = "my-send-submission",
                targetId   = Names.FormModel,
                properties = Map(
                  "submission-id" -> Some("http-bearer-submission"),
                  "target-url"    -> Some(s"$baseUrl/allowed/leads")
                )
              )
              val allowedHeaderReq = recordedRequests.poll()
              assert(allowedHeaderReq ne null)
              assert(allowedHeaderReq.path == "/allowed/leads")
              assert(allowedHeaderReq.header("X-Api-Token").contains("crm-service-secret-val"))
              assert(allowedHeaderReq.header("X-Server-Only").forall(_.isEmpty))

              // 5. Outbound `<xf:submission>` Basic Auth (`xxf:username` / `xxf:password`) to an allowed URL prefix receives `crm-token`
              recordedRequests.clear()
              XFormsAPI.dispatch(
                name       = "my-send-submission",
                targetId   = Names.FormModel,
                properties = Map(
                  "submission-id" -> Some("http-basic-submission"),
                  "target-url"    -> Some(s"$baseUrl/allowed/auth")
                )
              )
              val basicAuthReq = recordedRequests.poll()
              assert(basicAuthReq ne null)
              val expectedBasic = "Basic " + JBase64.getEncoder.encodeToString("svc-user:crm-service-secret-val".getBytes(CharsetNames.Utf8))
              assert(basicAuthReq.header("Authorization").contains(expectedBasic))

              // 6. Outbound `<xf:submission>` Basic Auth to a non-allowed URL prefix resolves empty password
              recordedRequests.clear()
              XFormsAPI.dispatch(
                name       = "my-send-submission",
                targetId   = Names.FormModel,
                properties = Map(
                  "submission-id" -> Some("http-basic-submission"),
                  "target-url"    -> Some(s"$baseUrl/forbidden/auth")
                )
              )
              val forbiddenBasicReq = recordedRequests.poll()
              assert(forbiddenBasicReq ne null)
              val emptyPasswordBasic = "Basic " + JBase64.getEncoder.encodeToString("svc-user:".getBytes(CharsetNames.Utf8))
              assert(forbiddenBasicReq.header("Authorization").contains(emptyPasswordBasic))

              // 7. Form Runner `send(...)` process action headers enforce the exact same allowed URL prefix policy
              recordedRequests.clear()
              XFormsAPI.dispatch(
                name       = "my-run-process",
                targetId   = Names.FormModel,
                properties = Map(
                  "process" -> Some(
                    s"""
                      send(
                        uri     = "$baseUrl/allowed/process-hook",
                        method  = "POST",
                        content = "xml",
                        replace = "none",
                        headers = "Authorization: Bearer {fr:secret('crm-token')}\\nX-None: {fr:secret('server-only-token')}"
                      )
                    """
                  )
                )
              )
              val allowedSendReq = recordedRequests.poll()
              assert(allowedSendReq ne null)
              assert(allowedSendReq.path == "/allowed/process-hook")
              assert(allowedSendReq.header("Authorization").contains("Bearer crm-service-secret-val"))
              assert(allowedSendReq.header("X-None").forall(_.isEmpty))

              recordedRequests.clear()
              XFormsAPI.dispatch(
                name       = "my-run-process",
                targetId   = Names.FormModel,
                properties = Map(
                  "process" -> Some(
                    s"""
                      send(
                        uri     = "$baseUrl/forbidden/process-hook",
                        method  = "POST",
                        content = "xml",
                        replace = "none",
                        headers = "Authorization: Bearer {fr:secret('crm-token')}"
                      )
                    """
                  )
                )
              )
              val forbiddenSendReq = recordedRequests.poll()
              assert(forbiddenSendReq ne null)
              assert(forbiddenSendReq.path == "/forbidden/process-hook")
              assert(forbiddenSendReq.header("Authorization").contains("Bearer"))
              assert(! forbiddenSendReq.header("Authorization").exists(_.contains("crm-service-secret-val")))

              // 8. 2018.2 `<fr:action><fr:service-call><fr:header .../>` evaluates inside `OutboundHttpSubmissionContext`
              //    and cleans up `fr-service-headers-instance` immediately after `<xf:send>`
              recordedRequests.clear()
              setFormValue(resolveControlByName("service-target-url").get.effectiveId, s"$baseUrl/allowed/action-call")
              dispatch(
                name        = "DOMActivate",
                effectiveId = resolveControlByName("trigger-crm-service").get.effectiveId
              )
              val allowedActionReq = recordedRequests.poll()
              assert(allowedActionReq ne null)
              assert(allowedActionReq.path == "/allowed/action-call")
              assert(allowedActionReq.header("X-Service-Default").contains("crm-service-secret-val"))
              assert(allowedActionReq.header("Authorization").contains("Bearer crm-service-secret-val"))
              assert(allowedActionReq.header("X-Action-Server-Only").forall(_.isEmpty))

              val headersInstRoot = instance("fr-service-headers-instance").get.rootElement
              assert((headersInstRoot / "header").isEmpty)
              assert(headersInstRoot.attValueOpt("call-id").isEmpty)
              assert(headersInstRoot.attValueOpt("action-id").isEmpty)

              // Non-allowed URL on the same 2018.2 `<fr:service-call><fr:header>` must NOT receive the `service` secret
              recordedRequests.clear()
              setFormValue(resolveControlByName("service-target-url").get.effectiveId, s"$baseUrl/forbidden/action-call")
              dispatch(
                name        = "DOMActivate",
                effectiveId = resolveControlByName("trigger-crm-service").get.effectiveId
              )
              val forbiddenActionReq = recordedRequests.poll()
              assert(forbiddenActionReq ne null)
              assert(forbiddenActionReq.path == "/forbidden/action-call")
              assert(forbiddenActionReq.header("X-Service-Default").forall(_.isEmpty))
              assert(forbiddenActionReq.header("Authorization").contains("Bearer"))
              assert(! forbiddenActionReq.header("Authorization").exists(_.contains("crm-service-secret-val")))
            }
          }
        }
      }
    }

    it("must allow `environment-variable()` in boot `S3Config` / `CRUDConfig` AVTs while blocking `environment-variable()`, `java:*`, and `unparsed-text()` in non-boot overrides") {
      EnvironmentVariable.withTestEnvironment(
        Map(
          "S3_TEST_REGION"          -> "us-east-1",
          "S3_TEST_ACCESSKEY"       -> "boot-access-key",
          "S3_TEST_SECRETACCESSKEY" -> "boot-secret-key",
          "CUSTOM_S3_BUCKET"        -> "env-bucket"
        )
      ) {
        // 1. Boot `test-s3-config` in `src/test/resources/config/properties-local.xml` resolves `{environment-variable(...)}` cleanly
        val bootS3 = S3Config.fromProperties("test-s3-config").get
        assert(bootS3.region.id() == "us-east-1")
        assert(bootS3.accessKey == "boot-access-key")
        assert(bootS3.secretAccessKey == "boot-secret-key")

        // 2. Non-boot `S3Config` override allows safe XPath AVTs (`concat(...)`), but rejects `environment-variable()`, `java:*`, and `unparsed-text()`
        DynamicTestPropertyProvider.withDefinitionOverrides(
          DynamicTestPropertyProvider.PropertyDef(getName = "oxf.fr.s3.db-s3.region",          getValue = "eu-central-1",              getType = "string"),
          DynamicTestPropertyProvider.PropertyDef(getName = "oxf.fr.s3.db-s3.bucket",          getValue = "{concat('bkt-', 20 + 26)}", getType = "string"),
          DynamicTestPropertyProvider.PropertyDef(getName = "oxf.fr.s3.db-s3.accesskey",       getValue = "ak",                        getType = "string", isEncrypted = true),
          DynamicTestPropertyProvider.PropertyDef(getName = "oxf.fr.s3.db-s3.secretaccesskey", getValue = "sk",                        getType = "string", isEncrypted = true)
        ) {
          val safeDbS3 = S3Config.fromProperties("db-s3").get
          assert(safeDbS3.bucket == "bkt-46")
        }

        DynamicTestPropertyProvider.withDefinitionOverrides(
          DynamicTestPropertyProvider.PropertyDef(getName = "oxf.fr.s3.db-s3.region",          getValue = "eu-central-1",                            getType = "string"),
          DynamicTestPropertyProvider.PropertyDef(getName = "oxf.fr.s3.db-s3.bucket",          getValue = "{environment-variable('CUSTOM_S3_BUCKET')}", getType = "string"),
          DynamicTestPropertyProvider.PropertyDef(getName = "oxf.fr.s3.db-s3.accesskey",       getValue = "ak",                                      getType = "string", isEncrypted = true),
          DynamicTestPropertyProvider.PropertyDef(getName = "oxf.fr.s3.db-s3.secretaccesskey", getValue = "sk",                                      getType = "string", isEncrypted = true)
        ) {
          assert(S3Config.fromProperties("db-s3").isFailure)
        }

        val javaNs = ju.Collections.singletonMap("sys", "java:java.lang.System")
        DynamicTestPropertyProvider.withDefinitionOverrides(
          DynamicTestPropertyProvider.PropertyDef(getName = "oxf.fr.s3.db-s3.region",          getValue = "eu-central-1",                        getType = "string"),
          DynamicTestPropertyProvider.PropertyDef(getName = "oxf.fr.s3.db-s3.bucket",          getValue = "{sys:getenv('CUSTOM_S3_BUCKET')}",    getType = "string", getNamespaces = javaNs),
          DynamicTestPropertyProvider.PropertyDef(getName = "oxf.fr.s3.db-s3.accesskey",       getValue = "ak",                                  getType = "string", isEncrypted = true),
          DynamicTestPropertyProvider.PropertyDef(getName = "oxf.fr.s3.db-s3.secretaccesskey", getValue = "sk",                                  getType = "string", isEncrypted = true)
        ) {
          assert(S3Config.fromProperties("db-s3").isFailure)
        }

        // 3. Non-boot `FilesystemCRUD` (`CRUDConfig.providerPropertyEvaluatedWithAvt`) rejects `environment-variable()` and `unparsed-text()`
        DynamicTestPropertyProvider.withOverrides(
          "oxf.fr.persistence.provider.acme.order.data" -> ("string", "db-fs"),
          "oxf.fr.persistence.db-fs.base-path"          -> ("string", "{environment-variable('CUSTOM_S3_BUCKET')}")
        ) {
          implicit val ps: PropertySet = CoreCrossPlatformSupport.properties
          intercept[Exception] {
            FilesystemCRUD.config(AppForm("acme", "order"), FormOrData.Data)
          }
        }

        DynamicTestPropertyProvider.withOverrides(
          "oxf.fr.persistence.provider.acme.order.data" -> ("string", "db-fs"),
          "oxf.fr.persistence.db-fs.base-path"          -> ("string", "{unparsed-text('file:///etc/hosts')}")
        ) {
          implicit val ps: PropertySet = CoreCrossPlatformSupport.properties
          intercept[Exception] {
            FilesystemCRUD.config(AppForm("acme", "order"), FormOrData.Data)
          }
        }
      }
    }

    it("must parse, format, and enumerate scoped secret names without decrypting encrypted secret values") {
      import FormRunnerSecretAccess.SecretHeaderFormat

      assert(FormRunnerSecretAccess.formatSecretHeaderExpression("my-api-key", SecretHeaderFormat.Raw) == "fr:secret('my-api-key')")
      assert(FormRunnerSecretAccess.formatSecretHeaderExpression("my-api-key", SecretHeaderFormat.Bearer) == "concat('Bearer ', fr:secret('my-api-key'))")
      assert(FormRunnerSecretAccess.formatSecretHeaderExpression("bad name!", SecretHeaderFormat.Raw) == "")

      assert(FormRunnerSecretAccess.parseSecretHeaderExpression("fr:secret('my-api-key')").contains(("my-api-key", SecretHeaderFormat.Raw)))
      assert(FormRunnerSecretAccess.parseSecretHeaderExpression("""  fr:secret( "stripe_1" ) """).contains(("stripe_1", SecretHeaderFormat.Raw)))
      assert(FormRunnerSecretAccess.parseSecretHeaderExpression("concat('Bearer ', fr:secret('my-api-key'))").contains(("my-api-key", SecretHeaderFormat.Bearer)))
      assert(FormRunnerSecretAccess.parseSecretHeaderExpression("""concat( "Bearer " , fr:secret( "jwt_key" ) )""").contains(("jwt_key", SecretHeaderFormat.Bearer)))
      assert(FormRunnerSecretAccess.parseSecretHeaderExpression("concat('Basic ', fr:secret('my-api-key'))").isEmpty)
      assert(FormRunnerSecretAccess.parseSecretHeaderExpression("fr:secret($dynamic)").isEmpty)

      assert(FormRunnerSecretAccess.formatSecretAvtExpression("basic-pass") == "{fr:secret('basic-pass')}")
      assert(FormRunnerSecretAccess.parseSecretAvtExpression("{fr:secret('basic-pass')}").contains("basic-pass"))
      assert(FormRunnerSecretAccess.parseSecretAvtExpression("""{ fr:secret( "basic_pass_2" ) }""").contains("basic_pass_2"))
      assert(FormRunnerSecretAccess.parseSecretAvtExpression("plain-password").isEmpty)

      val frNs = Map("fr" -> XMLNames.FR)
      val ps =
        PropertySet.forTests(
          List(
            PropertyParams(frNs, "oxf.fr.secret.global-svc.*.*",       XS_STRING_QNAME, "unreadable-envelope", encrypted = true, extensionAttributes = Map(FormRunnerSecretAccess.SecretAccessQName -> "service")),
            PropertyParams(frNs, "oxf.fr.secret.global-server.*.*",    XS_STRING_QNAME, "unreadable-envelope", encrypted = true, extensionAttributes = Map(FormRunnerSecretAccess.SecretAccessQName -> "none")),
            PropertyParams(frNs, "oxf.fr.secret.acme-xpath.acme.*",    XS_STRING_QNAME, "unreadable-envelope", encrypted = true, extensionAttributes = Map(FormRunnerSecretAccess.SecretAccessQName -> "xpath")),
            PropertyParams(frNs, "oxf.fr.secret.order-svc.acme.order", XS_STRING_QNAME, "unreadable-envelope", encrypted = true, extensionAttributes = Map(FormRunnerSecretAccess.SecretAccessQName -> "service")),
            PropertyParams(frNs, "oxf.fr.secret.hr-svc.hr.*",          XS_STRING_QNAME, "unreadable-envelope", encrypted = true, extensionAttributes = Map(FormRunnerSecretAccess.SecretAccessQName -> "service")),
            // App/form override downgrading a global secret to `none` must hide it for that form
            PropertyParams(frNs, "oxf.fr.secret.revoked-key.*.*",      XS_STRING_QNAME, "unreadable-envelope", encrypted = true, extensionAttributes = Map(FormRunnerSecretAccess.SecretAccessQName -> "service")),
            PropertyParams(frNs, "oxf.fr.secret.revoked-key.acme.order", XS_STRING_QNAME, "unreadable-envelope", encrypted = true, extensionAttributes = Map(FormRunnerSecretAccess.SecretAccessQName -> "none"))
          )
        )

      assert(FormRunnerSecretAccess.availableSecretNamesForAppForm(AppForm("acme", "order"), ps) == List("acme-xpath", "global-svc", "order-svc"))
      assert(FormRunnerSecretAccess.availableSecretNamesForAppForm(AppForm("acme", "invoice"), ps) == List("acme-xpath", "global-svc", "revoked-key"))
      assert(FormRunnerSecretAccess.availableSecretNamesForAppForm(AppForm("*", "*"), ps) == List("global-svc", "revoked-key"))
    }
  }

  private object Private {

    def resolveFormElementValue(elemName: String)(implicit doc: org.orbeon.oxf.xforms.XFormsContainingDocument): String =
      (instance("fr-form-instance").get.rootElement / "section-1" / "grid-1" / elemName).stringValue

    def resolveControlByName(controlName: String)(implicit doc: org.orbeon.oxf.xforms.XFormsContainingDocument) =
      org.orbeon.oxf.xforms.control.Controls.ControlsIterator(doc.controls.getCurrentControlTree)
        .find(_.staticControl.staticId == s"$controlName-control")

    def setFormValue(effectiveId: String, value: String)(implicit doc: org.orbeon.oxf.xforms.XFormsContainingDocument): Unit =
      doc.getControlByEffectiveId(effectiveId) match {
        case c: org.orbeon.oxf.xforms.control.XFormsValueControl =>
          XFormsAPI.setvalue(c.boundNodeOpt.toList, value)
        case _ =>
      }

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
        getName               = name,
        getValue              = value,
        getType               = "string",
        isEncrypted           = true,
        getExtensionAttributes = ju.Collections.unmodifiableMap(extMap)
      )
    }

    def withTestKekBootProperties[T](
      activeKek     : String,
      fallbackKekOpt: Option[String] = None
    )(
      body: => T
    ): T = {
      val params =
        List(
          PropertyParams(Map.empty, ConfigurationSecretCrypto.RootKeyProperty, XS_STRING_QNAME, activeKek),
          PropertyParams(Map.empty, "oxf.crypto.kdf.iterations", QName("integer", org.orbeon.oxf.xml.XMLConstants.XSD_NAMESPACE), "1000")
        ) ++ fallbackKekOpt.map(fb =>
          PropertyParams(Map.empty, ConfigurationSecretCrypto.RootKeyFallbackProperty, XS_STRING_QNAME, fb)
        )

      ConfigurationSecretCrypto.withTestEnvironment(Map.empty) {
        ConfigurationSecretCrypto.withTestBootPropertySet(PropertySet.forTests(params)) {
          body
        }
      }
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

        val responseBytes = "<ok/>".getBytes(CharsetNames.Utf8)
        exchange.getResponseHeaders.add("Content-Type", "application/xml; charset=utf-8")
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
