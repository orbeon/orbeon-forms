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
package org.orbeon.oxf.util

import org.orbeon.dom.{Namespace, QName}
import org.orbeon.oxf.common.ConfigurationException
import org.orbeon.oxf.processor.pipeline.{PipelineFunctionLibrary, PipelineProcessor}
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DynamicTestPropertyProvider, ResourceManagerSupport}
import org.orbeon.oxf.util.ConfigurationSecretCrypto.*
import org.orbeon.oxf.xml.XMLConstants
import org.orbeon.saxon.function.{EnvironmentVariable, Property as SaxonProperty}
import org.orbeon.xml.NamespaceMapping
import org.scalatest.funspec.AnyFunSpecLike

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Base64 as JBase64
import scala.util.{Failure, Success}


class ConfigurationSecretCryptoTest
  extends ResourceManagerSupport
     with AnyFunSpecLike {

  private val Kek1 = "KekOne-9!vL3pQz*Xm72.WdRt4#BnKp8y"
  private val Kek2 = "KekTwo-4@hN8sYw*Cj51.ZfMv6$GqLx3w"
  private val Kek3 = "KekThr-7%kP2dVx*Br94.JnQs8&HtWz5m"

  private val ExtNamespace   = Namespace("ext", "http://example.org/orbeon/secret-ext")
  private val AccessAttr     = QName("secret-access", ExtNamespace)
  private val AllowedUrlAttr = QName("secret-allowed-urls", ExtNamespace)

  private def makeBootPropertySet(entries: (String, QName, String)*): PropertySet =
    PropertySet.forTests(
      entries.map { case (name, typeQName, value) =>
        PropertyParams(Map.empty, name, typeQName, value)
      }
    )

  describe("Envelope format (`v1:local:<kid>:<base64>`) and policy-bound AAD") {

    it("must encrypt to `v1:local:<8-hex-kid>:<base64-OF01>` with distinct IVs and round-trip cleanly") {
      withTestEnvironment(Map(RootKeyEnv -> Kek1)) {
        assert(ConfigurationSecretCrypto.isKekAvailable)
        val Some((scheme, activeKid)) = ConfigurationSecretCrypto.activeKekInfoOpt: @unchecked
        assert(scheme == "local")
        assert(activeKid.matches("^[0-9a-f]{8}$"))

        val propName  = "custom.integration.api-token"
        val secretVal = "sk_live_9876543210_Café_日本語"
        val env1      = ConfigurationSecretCrypto.encrypt(propName, secretVal)
        val env2      = ConfigurationSecretCrypto.encrypt(propName, secretVal)

        assert(env1 != env2)
        assert(env1.startsWith(s"v1:local:$activeKid:"))
        assert(env2.startsWith(s"v1:local:$activeKid:"))

        val payloadBytes = JBase64.getDecoder.decode(env1.split(":")(3))
        assert(payloadBytes.take(4) sameElements Array[Byte](0x4F, 0x46, 0x00, 0x01))

        assert(ConfigurationSecretCrypto.decrypt(propName, env1) == Success((secretVal, KekStatus.Active("local", activeKid))))
        assert(ConfigurationSecretCrypto.decrypt(propName, env2) == Success((secretVal, KekStatus.Active("local", activeKid))))
        assert(ConfigurationSecretCrypto.inspectKekStatus(propName, env1) == KekStatus.Active("local", activeKid))
      }
    }

    it("must bind property name and foreign extension attributes into AES-GCM AAD to prevent relocation or policy escalation") {
      withTestEnvironment(Map(RootKeyEnv -> Kek1)) {
        val propName = "custom.crm.token"
        val extAttrs = Map(
          AccessAttr     -> "service",
          AllowedUrlAttr -> "https://api.crm.acme.com/ https://auth.crm.acme.com/"
        )

        val envelope = ConfigurationSecretCrypto.encrypt(propName, "super-secret-bearer-token", extAttrs)

        // Exact policy (even with different map insertion order or extra internal XML whitespace) succeeds
        val reorderedAttrs = Map(
          AllowedUrlAttr -> "  https://api.crm.acme.com/    https://auth.crm.acme.com/ ",
          AccessAttr     -> "service"
        )
        assert(ConfigurationSecretCrypto.decrypt(propName, envelope, reorderedAttrs).map(_._1) == Success("super-secret-bearer-token"))

        // 1. Relocating ciphertext to a different property name fails AAD authentication
        ConfigurationSecretCrypto.decrypt("custom.other.property", envelope, extAttrs) match {
          case Failure(_: AuthenticationFailedException) => ()
          case other                                     => fail(s"Expected AuthenticationFailedException, got $other")
        }

        // 2. Escalating `secret-access` (`service` -> `xpath`) fails AAD authentication
        val escalatedAttrs = extAttrs.updated(AccessAttr, "xpath")
        assert(ConfigurationSecretCrypto.decrypt(propName, envelope, escalatedAttrs).isFailure)
        assert(ConfigurationSecretCrypto.inspectKekStatus(propName, envelope, escalatedAttrs).isInstanceOf[KekStatus.Unreadable])

        // 3. Stripping `secret-allowed-urls` fails AAD authentication
        val strippedUrlsAttrs = Map(AccessAttr -> "service")
        assert(ConfigurationSecretCrypto.decrypt(propName, envelope, strippedUrlsAttrs).isFailure)

        // 4. Adding extension attributes to a secret originally wrapped without extension attributes fails AAD authentication
        val bareEnvelope = ConfigurationSecretCrypto.encrypt("custom.server.only.secret", "internal-secret")
        assert(ConfigurationSecretCrypto.decrypt("custom.server.only.secret", bareEnvelope, Map(AccessAttr -> "xpath")).isFailure)
      }
    }
  }

  describe("Three-phase zero-downtime KEK rotation, implicit transition, and `*_FILE` support") {

    it("must support 3-phase KEK rotation (`Active` -> `Fallback` -> `rewrapToActiveKek` -> `Active`) and policy updates") {
      val propName = "custom.billing.webhook-secret"
      val origExt  = Map(AccessAttr -> "service", AllowedUrlAttr -> "https://billing.acme.com/")
      val newExt   = Map(AccessAttr -> "service", AllowedUrlAttr -> "https://billing-v2.acme.com/")

      // Initial state: Active = Kek1
      val (kid1, envUnderKek1, fp1) =
        withTestEnvironment(Map(RootKeyEnv -> Kek1)) {
          val k1  = ConfigurationSecretCrypto.activeKekInfoOpt.get._2
          val env = ConfigurationSecretCrypto.encrypt(propName, "whsec_initial_secret_value", origExt)
          assert(ConfigurationSecretCrypto.inspectKekStatus(propName, env, origExt) == KekStatus.Active("local", k1))
          (k1, env, ConfigurationSecretCrypto.keyringFingerprint)
        }

      // Phase 1 & 2: Active = Kek2, Fallback = Kek1
      val (kid2, rewrappedEnv, fp2) =
        withTestEnvironment(Map(
          RootKeyEnv         -> Kek2,
          RootKeyFallbackEnv -> Kek1
        )) {
          val k2 = ConfigurationSecretCrypto.activeKekInfoOpt.get._2
          assert(k2 != kid1)
          val currentFp = ConfigurationSecretCrypto.keyringFingerprint
          assert(currentFp != fp1)

          val expectedFallbackStatus = KekStatus.Fallback("local", kid1, "local", k2)
          assert(ConfigurationSecretCrypto.inspectKekStatus(propName, envUnderKek1, origExt) == expectedFallbackStatus)
          assert(ConfigurationSecretCrypto.decrypt(propName, envUnderKek1, origExt) == Success(("whsec_initial_secret_value", expectedFallbackStatus)))

          // Re-wrap to Active Kek2 (simultaneously updating property name & allowed-urls AAD)
          val upgraded = ConfigurationSecretCrypto.rewrapToActiveKek(
            fromPropertyName        = propName,
            toPropertyName          = "custom.billing.v2.webhook-secret",
            envelope                = envUnderKek1,
            fromExtensionAttributes = origExt,
            toExtensionAttributes   = newExt
          ).get
          assert(upgraded.startsWith(s"v1:local:$k2:"))
          (k2, upgraded, currentFp)
        }

      // Phase 3: Remove Fallback Kek1 (Active = Kek2 only)
      withTestEnvironment(Map(RootKeyEnv -> Kek2)) {
        assert(ConfigurationSecretCrypto.keyringFingerprint != fp2)
        assert(
          ConfigurationSecretCrypto.decrypt("custom.billing.v2.webhook-secret", rewrappedEnv, newExt) ==
            Success(("whsec_initial_secret_value", KekStatus.Active("local", kid2)))
        )

        // Old Kek1 envelope is now cleanly reported as UnknownKeyIdException / Unreadable (never crashing)
        ConfigurationSecretCrypto.decrypt(propName, envUnderKek1, origExt) match {
          case Failure(e: UnknownKeyIdException) =>
            assert(e.scheme == "local")
            assert(e.kid == kid1)
            assert(e.activeKidOpt.contains(kid2))
          case other =>
            fail(s"Expected UnknownKeyIdException, got $other")
        }
        assert(
          ConfigurationSecretCrypto.inspectKekStatus(propName, envUnderKek1, origExt) match {
            case KekStatus.Unreadable(Some("local"), Some(k), _) => k == kid1
            case _                                               => false
          }
        )
      }
    }

    it("must automatically treat general `oxf.crypto.password` as a fallback when adopting a dedicated configuration KEK") {
      // 1. Wrap using boot `oxf.crypto.password` (from `oxf:/ops/unit-tests/properties.xml`);
      //    verify `ORBEON_CRYPTO_PASSWORD*` env vars are not used as KEK sources
      val (bootGeneralKid, envFromGeneralKek) =
        withTestEnvironment(Map(
          "ORBEON_CRYPTO_PASSWORD"      -> Kek1,
          "ORBEON_CRYPTO_PASSWORD_FILE" -> "/non/existent/file"
        )) {
          val k   = ConfigurationSecretCrypto.activeKekInfoOpt.get._2
          val env = ConfigurationSecretCrypto.encrypt("custom.secret.one", "from-boot-general-password")
          (k, env)
        }
      assert(bootGeneralKid == withTestEnvironment(Map.empty)(ConfigurationSecretCrypto.activeKekInfoOpt.get._2))

      // 2. Introduce dedicated `ORBEON_CRYPTO_ROOT_KEY` without setting any `.read-fallback`:
      // boot `oxf.crypto.password` must automatically remain in the fallback keyring!
      withTestEnvironment(Map(RootKeyEnv -> Kek2)) {
        val dedicatedKid = ConfigurationSecretCrypto.activeKekInfoOpt.get._2
        assert(dedicatedKid != bootGeneralKid)
        assert(
          ConfigurationSecretCrypto.decrypt("custom.secret.one", envFromGeneralKek) ==
            Success(("from-boot-general-password", KekStatus.Fallback("local", bootGeneralKid, "local", dedicatedKid)))
        )
      }
    }

    it("must resolve `*_FILE` secret mounts, update fingerprint on file rotation, and ignore non-boot property providers") {
      val activeFile   = Files.createTempFile("orbeon-kek-active-", ".secret")
      val fallbackFile = Files.createTempFile("orbeon-kek-fallback-", ".secret")
      try {
        Files.write(activeFile, s"$Kek1\n".getBytes(StandardCharsets.UTF_8))
        Files.write(fallbackFile, s"$Kek3\r\n".getBytes(StandardCharsets.UTF_8))

        // Inject a competing `oxf.crypto.root.key` via non-boot `DynamicTestPropertyProvider` — must be ignored!
        DynamicTestPropertyProvider.withOverrides(
          RootKeyProperty -> ("string", "NonBootInjectedPassword!9999999999")
        ) {
          withTestEnvironment(Map(
            RootKeyFileEnv         -> activeFile.toString,
            RootKeyFallbackFileEnv -> fallbackFile.toString
          )) {
            val fpBefore = ConfigurationSecretCrypto.keyringFingerprint
            val env1     = ConfigurationSecretCrypto.encrypt("custom.mounted.secret", "mounted-value")
            assert(ConfigurationSecretCrypto.decrypt("custom.mounted.secret", env1).map(_._1) == Success("mounted-value"))

            // Rotate the mounted secret files in place (Kek2 becomes active, Kek1 moves to fallback file)
            Files.write(activeFile, s"$Kek2\n".getBytes(StandardCharsets.UTF_8))
            Files.write(fallbackFile, s"$Kek1\n".getBytes(StandardCharsets.UTF_8))

            val fpAfter = ConfigurationSecretCrypto.keyringFingerprint
            assert(fpAfter != fpBefore)
            assert(
              ConfigurationSecretCrypto.decrypt("custom.mounted.secret", env1) match {
                case Success(("mounted-value", _: KekStatus.Fallback)) => true
                case _                                                 => false
              }
            )
          }
        }

        // Also confirm non-boot `DynamicTestPropertyProvider` cannot override boot `oxf.crypto.password` when no env is set
        val bootKid = withTestEnvironment(Map.empty)(ConfigurationSecretCrypto.activeKekInfoOpt.get._2)
        DynamicTestPropertyProvider.withOverrides(
          RootKeyProperty    -> ("string", "NonBootInjectedPassword!9999999999"),
          GeneralPasswordProperty -> ("string", "AnotherNonBootPassword!8888888888")
        ) {
          withTestEnvironment(Map.empty) {
            assert(ConfigurationSecretCrypto.activeKekInfoOpt.get._2 == bootKid)
          }
        }

        // Missing `*_FILE` path must fail fast with ConfigurationException on encrypt
        withTestEnvironment(Map(RootKeyFileEnv -> "/nonexistent/orbeon/kek.secret")) {
          intercept[ConfigurationException] {
            ConfigurationSecretCrypto.encrypt("custom.mounted.secret", "should-fail")
          }
        }
      } finally {
        Files.deleteIfExists(activeFile)
        Files.deleteIfExists(fallbackFile)
      }
    }
  }

  describe("KDF iteration changes, FIPS password length, forbidden DB properties, and error diagnostics") {

    it("must unwrap secrets across live `oxf.crypto.kdf.iterations` changes, enforce >= 15-byte KEKs in FIPS mode, and reject weak active KEKs") {
      val lowIterFipsBootPs = makeBootPropertySet(
        ("oxf.crypto.fips-mode",      XMLConstants.XS_BOOLEAN_QNAME, "true"),
        ("oxf.crypto.kdf.iterations", XMLConstants.XS_INTEGER_QNAME, "10000")
      ).ensuring(_.getBoolean("oxf.crypto.fips-mode", default = false))

      val highIterFipsBootPs = makeBootPropertySet(
        ("oxf.crypto.fips-mode",      XMLConstants.XS_BOOLEAN_QNAME, "true"),
        ("oxf.crypto.kdf.iterations", XMLConstants.XS_INTEGER_QNAME, "25000")
      )

      val envAt10k =
        withTestBootPropertySet(lowIterFipsBootPs) {
          withTestEnvironment(Map(RootKeyEnv -> Kek1)) {
            ConfigurationSecretCrypto.encrypt("custom.fips.secret", "encrypted-at-10k-iterations")
          }
        }

      // Unwrap when boot properties use a different KDF iteration count (25,000)
      withTestBootPropertySet(highIterFipsBootPs) {
        withTestEnvironment(Map(RootKeyEnv -> Kek1)) {
          assert(ConfigurationSecretCrypto.decrypt("custom.fips.secret", envAt10k).map(_._1) == Success("encrypted-at-10k-iterations"))
        }

        // Short KEK (< 15 UTF-8 bytes) must throw ConfigurationException in FIPS mode even if strength check is disabled
        val noStrengthCheckFipsBootPs = makeBootPropertySet(
          ("oxf.crypto.fips-mode",               XMLConstants.XS_BOOLEAN_QNAME, "true"),
          ("oxf.crypto.check-password-strength", XMLConstants.XS_BOOLEAN_QNAME, "false")
        )
        withTestBootPropertySet(noStrengthCheckFipsBootPs) {
          withTestEnvironment(Map(RootKeyEnv -> "Short14Bytes!X")) {
            intercept[ConfigurationException] {
              ConfigurationSecretCrypto.encrypt("custom.fips.secret", "blocked")
            }
          }
        }
      }

      // Low-entropy active KEK must fail when `oxf.crypto.check-password-strength` is true,
      // while a low-entropy `.read-fallback` KEK in non-FIPS mode still unwraps so admins can rotate off a legacy weak KEK
      val weakLegacyKek = "password1234567890"
      val legacyWeakEnvelope =
        withTestBootPropertySet(makeBootPropertySet(("oxf.crypto.check-password-strength", XMLConstants.XS_BOOLEAN_QNAME, "false"))) {
          withTestEnvironment(Map(RootKeyEnv -> weakLegacyKek)) {
            ConfigurationSecretCrypto.encrypt("custom.legacy.secret", "rotate-me-safely")
          }
        }

      withTestEnvironment(Map(RootKeyEnv -> weakLegacyKek)) {
        intercept[ConfigurationException] {
          ConfigurationSecretCrypto.encrypt("custom.legacy.secret", "blocked-weak-active")
        }
      }

      withTestEnvironment(Map(
        RootKeyEnv         -> Kek2,
        RootKeyFallbackEnv -> weakLegacyKek
      )) {
        assert(
          ConfigurationSecretCrypto.decrypt("custom.legacy.secret", legacyWeakEnvelope) match {
            case Success(("rotate-me-safely", _: KekStatus.Fallback)) => true
            case _                                                    => false
          }
        )
      }
    }

    it("must block all `oxf.crypto.*` and `oxf.xforms.password` properties and report unknown schemes clearly") {
      val forbiddenNames = List(
        "oxf.crypto.password",
        "oxf.crypto.root.key",
        "oxf.crypto.root.key.read-fallback",
        "oxf.crypto.root.provider",
        "oxf.crypto.root.aws-kms.key-id",
        "oxf.crypto.fips-mode",
        "oxf.crypto.kdf.iterations",
        "oxf.crypto.check-password-strength",
        "oxf.xforms.password",
        "oxf.xpath.environment-variable.enabled",
        "oxf.xforms.allowed-functions",
        "oxf.xforms.allowed-internal-paths",
        "oxf.xforms.allowed-external-urls",
        "oxf.xforms.allow-private-ips",
        "oxf.xforms.function-library",
        "oxf.xforms.xbl-support",
        "oxf.fr.detail.formula.allowed-functions.private",
        "oxf.fr.detail.formula.allowed-functions.private.*.*",
        "oxf.fr.detail.service.allowed-internal-paths.private",
        "oxf.fr.detail.service.allowed-internal-paths.*.*",
        "oxf.fr.detail.service.allowed-internal-paths.acme.my-form",
        "oxf.fr.service.http.allow-private-ips",
        "oxf.fr.service.http.allow-private-ips.*.*",
        "oxf.fr.service.http.allow-private-ips.acme.my-form"
      )
      for (name <- forbiddenNames) {
        assert(ConfigurationSecretCrypto.isForbiddenDatabaseProperty(name), s"Expected `$name` to be forbidden")
        withTestEnvironment(Map(RootKeyEnv -> Kek1)) {
          intercept[ForbiddenDatabasePropertyException] {
            ConfigurationSecretCrypto.encrypt(name, "attempt")
          }
          assert(ConfigurationSecretCrypto.decrypt(name, "v1:local:11223344:AAAA").failed.get.isInstanceOf[ForbiddenDatabasePropertyException])
        }
      }

      assert(! ConfigurationSecretCrypto.isForbiddenDatabaseProperty("oxf.fr.detail.formula.allowed-functions.*.*"))
      assert(! ConfigurationSecretCrypto.isForbiddenDatabaseProperty("oxf.fr.detail.formula.allowed-functions.acme.my-form"))
      assert(! ConfigurationSecretCrypto.isForbiddenDatabaseProperty("oxf.fr.service.http.allowed-urls.*.*"))
      assert(! ConfigurationSecretCrypto.isForbiddenDatabaseProperty("oxf.fr.service.http.allowed-urls.acme.my-form"))

      // Unknown / future KEK scheme (`aws-kms`) returns UnsupportedSchemeException and Unreadable status
      val futureKmsEnvelope = "v1:aws-kms:99aabbcc:AQICAHhKmsCiphertextBlob=="
      ConfigurationSecretCrypto.decrypt("custom.kms.secret", futureKmsEnvelope) match {
        case Failure(e: UnsupportedSchemeException) => assert(e.scheme == "aws-kms")
        case other                                  => fail(s"Expected UnsupportedSchemeException, got $other")
      }
      assert(
        ConfigurationSecretCrypto.inspectKekStatus("custom.kms.secret", futureKmsEnvelope) match {
          case KekStatus.Unreadable(Some("aws-kms"), Some("99aabbcc"), _) => true
          case _                                                          => false
        }
      )

      // Malformed envelopes
      assert(ConfigurationSecretCrypto.decrypt("custom.kms.secret", "v2:local:11223344:AAAA").failed.get.isInstanceOf[MalformedEnvelopeException])
      assert(ConfigurationSecretCrypto.decrypt("custom.kms.secret", "not-an-envelope").failed.get.isInstanceOf[MalformedEnvelopeException])
    }

    it("must hard-block `ORBEON_CRYPTO_*` in `fn:environment-variable()` and `p:environment-variable()` and lock down `Property.evaluateAsAvt`") {
      val nsMapping = NamespaceMapping(
        Map(
          "p"   -> PipelineProcessor.PIPELINE_NAMESPACE_URI,
          "sys" -> "java:java.lang.System"
        )
      )
      val simulatedEnv = Map(
        "ORBEON_APP_REGION"                      -> "eu-west-1",
        "S3_TEST_SECRETACCESSKEY"                -> "s3-boot-secret",
        RootKeyEnv                          -> Kek1,
        RootKeyFallbackEnv                  -> Kek2,
        RootKeyFileEnv                      -> "/run/secrets/orbeon_root_key",
        RootKeyFallbackFileEnv              -> "/run/secrets/orbeon_root_key_prev",
        "orbeon_crypto_root_key"            -> Kek1,
        "ORBEON_CRYPTO_CUSTOM_FUTURE_SECRET"     -> "future-secret"
      )

      val blockedQueries = List(
        RootKeyEnv,
        RootKeyFallbackEnv,
        RootKeyFileEnv,
        RootKeyFallbackFileEnv,
        "orbeon_crypto_root_key",
        "  ORBEON_CRYPTO_ROOT_KEY  ",
        "ORBEON_CRYPTO_CUSTOM_FUTURE_SECRET"
      )

      for (q <- blockedQueries)
        assert(EnvironmentVariable.isRestrictedEnvironmentVariable(q), s"Expected `$q` to be restricted")

      assert(! EnvironmentVariable.isRestrictedEnvironmentVariable("ORBEON_APP_REGION"))
      assert(! EnvironmentVariable.isRestrictedEnvironmentVariable("S3_TEST_SECRETACCESSKEY"))

      def evalPipelineXPathOpt(expr: String): Option[String] =
        Option(
          XPathCache.evaluateSingle(
            contextItem        = null,
            xpathString        = expr,
            namespaceMapping   = nsMapping,
            variableToValueMap = null,
            functionLibrary    = PipelineFunctionLibrary,
            functionContext    = null,
            baseURI            = null,
            locationData       = null,
            reporter           = null
          )
        ).map(_.toString)

      // Verify `fromBootProvider` tagging: boot `properties-local.xml` properties have `fromBootProvider == true`,
      // whereas non-boot overrides (`DynamicTestPropertyProvider`) have `fromBootProvider == false`
      val bootDirProp = CoreCrossPlatformSupport.properties.getPropertyOpt("oxf.fr.persistence.fs-attachments-4.directory").get
      assert(bootDirProp.fromBootProvider)

      DynamicTestPropertyProvider.withOverrides(
        "oxf.fr.persistence.fs-attachments-4.directory" -> ("string", "/tmp/override")
      ) {
        val overriddenProp = CoreCrossPlatformSupport.properties.getPropertyOpt("oxf.fr.persistence.fs-attachments-4.directory").get
        assert(! overriddenProp.fromBootProvider)
      }

      EnvironmentVariable.withTestEnvironment(simulatedEnv) {
        // 1. Boot `Property.evaluateAsAvt` (`allowEnvironmentVariables = true`, or `evaluatePropertyAsAvt` on boot `Property`):
        //    normal env vars resolve, `ORBEON_CRYPTO_*` still return `""`, and `java:*` / `unparsed-text()` / `doc()` are rejected
        assert(SaxonProperty.evaluateAsAvt("{environment-variable('ORBEON_APP_REGION')}", nsMapping, allowEnvironmentVariables = true) == "eu-west-1")
        assert(SaxonProperty.evaluateAsAvt("{p:environment-variable('S3_TEST_SECRETACCESSKEY')}", nsMapping, allowEnvironmentVariables = true) == "s3-boot-secret")

        val bootS3SecretProp = CoreCrossPlatformSupport.properties.getPropertyOpt("oxf.fr.s3.test-s3-config.secretaccesskey").get
        assert(bootS3SecretProp.fromBootProvider)
        assert(SaxonProperty.evaluatePropertyAsAvt(bootS3SecretProp) == "s3-boot-secret")

        for (q <- blockedQueries) {
          assert(SaxonProperty.evaluateAsAvt(s"{environment-variable('$q')}", nsMapping, allowEnvironmentVariables = true) == "", s"Expected `fn:environment-variable('$q')` to be blocked in boot `evaluateAsAvt`")
          assert(SaxonProperty.evaluateAsAvt(s"{p:environment-variable('$q')}", nsMapping, allowEnvironmentVariables = true) == "", s"Expected `p:environment-variable('$q')` to be blocked in boot `evaluateAsAvt`")
        }

        intercept[Exception] {
          SaxonProperty.evaluateAsAvt("{sys:getenv('ORBEON_APP_REGION')}", nsMapping, allowEnvironmentVariables = true)
        }
        intercept[Exception] {
          SaxonProperty.evaluateAsAvt("{unparsed-text('file:///etc/hosts')}", nsMapping, allowEnvironmentVariables = true)
        }
        intercept[Exception] {
          SaxonProperty.evaluateAsAvt("{doc('file:///etc/hosts')}", nsMapping, allowEnvironmentVariables = true)
        }

        // 2. Non-boot / DB `Property.evaluateAsAvt` (default `allowEnvironmentVariables = false`):
        //    safe XPath expressions work, while `environment-variable()`, `p:environment-variable()`, `java:*`, `unparsed-text()`, and `doc()` are all rejected
        assert(SaxonProperty.evaluateAsAvt("{concat('bucket-', 1 + 2)}", nsMapping) == "bucket-3")
        intercept[Exception] {
          SaxonProperty.evaluateAsAvt("{environment-variable('ORBEON_APP_REGION')}", nsMapping)
        }
        intercept[Exception] {
          SaxonProperty.evaluateAsAvt("{p:environment-variable('ORBEON_APP_REGION')}", nsMapping)
        }
        intercept[Exception] {
          SaxonProperty.evaluateAsAvt("{sys:getenv('ORBEON_APP_REGION')}", nsMapping)
        }
        intercept[Exception] {
          SaxonProperty.evaluateAsAvt("{unparsed-text('file:///etc/hosts')}", nsMapping)
        }

        // 3. By default (`oxf.xpath.environment-variable.enabled` unset), `EnvironmentVariableEnabledByProperty` is enabled
        //    for unrestricted XPL/XSLT (`PipelineFunctionLibrary`), while `ORBEON_CRYPTO_*` still return None and non-boot
        //    `Property.evaluateAsAvt` STILL rejects `environment-variable()` via `AllowedFunctions.Default`
        assert(CoreCrossPlatformSupport.properties.getBooleanOpt(EnvironmentVariable.DeprecatedEnabledProperty).isEmpty)
        assert(evalPipelineXPathOpt("environment-variable('ORBEON_APP_REGION')").contains("eu-west-1"))
        assert(evalPipelineXPathOpt("p:environment-variable('ORBEON_APP_REGION')").contains("eu-west-1"))

        for (q <- blockedQueries) {
          assert(evalPipelineXPathOpt(s"environment-variable('$q')").isEmpty, s"Expected `fn:environment-variable('$q')` to be blocked by default")
          assert(evalPipelineXPathOpt(s"p:environment-variable('$q')").isEmpty, s"Expected `p:environment-variable('$q')` to be blocked by default")
        }

        // 4. Backward compatibility: when deprecated `oxf.xpath.environment-variable.enabled` is explicitly set to `false`,
        //    `EnvironmentVariableEnabledByProperty` honors `false`, while boot `Property.evaluateAsAvt` (#5831) still works
        DynamicTestPropertyProvider.withOverrides(
          EnvironmentVariable.DeprecatedEnabledProperty -> ("boolean", "false")
        ) {
          assert(evalPipelineXPathOpt("environment-variable('ORBEON_APP_REGION')").isEmpty)
          assert(evalPipelineXPathOpt("p:environment-variable('ORBEON_APP_REGION')").isEmpty)
          assert(SaxonProperty.evaluateAsAvt("{environment-variable('ORBEON_APP_REGION')}", nsMapping, allowEnvironmentVariables = true) == "eu-west-1")
          assert(SaxonProperty.evaluatePropertyAsAvt(bootS3SecretProp) == "s3-boot-secret")
        }

        // 5. When deprecated `oxf.xpath.environment-variable.enabled` is explicitly set to `true`, `ORBEON_CRYPTO_*` remain
        //    blocked and non-boot `Property.evaluateAsAvt` STILL rejects `environment-variable()`
        DynamicTestPropertyProvider.withOverrides(
          EnvironmentVariable.DeprecatedEnabledProperty -> ("boolean", "true")
        ) {
          assert(evalPipelineXPathOpt("environment-variable('ORBEON_APP_REGION')").contains("eu-west-1"))

          for (q <- blockedQueries) {
            assert(evalPipelineXPathOpt(s"environment-variable('$q')").isEmpty, s"Expected `fn:environment-variable('$q')` to be blocked even when enabled=true")
            assert(evalPipelineXPathOpt(s"p:environment-variable('$q')").isEmpty, s"Expected `p:environment-variable('$q')` to be blocked even when enabled=true")
          }

          intercept[Exception] {
            SaxonProperty.evaluateAsAvt("{environment-variable('ORBEON_APP_REGION')}", nsMapping)
          }
        }
      }
    }
  }
}
