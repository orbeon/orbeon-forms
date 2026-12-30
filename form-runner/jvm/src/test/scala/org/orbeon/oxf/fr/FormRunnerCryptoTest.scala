package org.orbeon.oxf.fr

import org.orbeon.oxf.externalcontext.{Credentials, Organization, ParametrizedRole, SimpleRole, UserAndGroup}
import org.orbeon.oxf.fr.permission.Operation
import org.orbeon.oxf.http.{HttpStatusCodeException, StatusCode}
import org.orbeon.oxf.test.{DynamicTestPropertyProvider, ResourceManagerSupport}
import org.scalatest.funspec.AnyFunSpecLike

import java.time.Duration
import scala.util.{Failure, Success}


class FormRunnerCryptoTest
  extends ResourceManagerSupport
     with AnyFunSpecLike {

  describe("FormRunnerAccessToken") {

    val app      = "acme"
    val form     = "order"
    val version  = 1
    val docOpt   = Some("abc123")
    val ops      = Set[Operation](Operation.Read, Operation.Update)
    val tokenHmac = FormRunnerAccessToken.TokenHmac(app, form, version, docOpt)

    it("must encrypt and decrypt successfully, preserving operations") {
      val token = FormRunnerAccessToken.encryptToken(app, form, version, docOpt, Duration.ofMinutes(10), ops)
      assert(token.isDefined)
      FormRunnerAccessToken.decryptToken(tokenHmac, token.get) match {
        case Success(payload) => assert(payload.ops.toSet == ops)
        case Failure(ex)      => fail(s"Decryption failed: $ex")
      }
    }

    it("must fail decryption when app in HMAC is wrong") {
      val token     = FormRunnerAccessToken.encryptToken(app, form, version, docOpt, Duration.ofMinutes(10), ops)
      val wrongHmac = FormRunnerAccessToken.TokenHmac("wrong-app", form, version, docOpt)
      assert(FormRunnerAccessToken.decryptToken(wrongHmac, token.get).isFailure)
    }

    it("must fail decryption when form in HMAC is wrong") {
      val token     = FormRunnerAccessToken.encryptToken(app, form, version, docOpt, Duration.ofMinutes(10), ops)
      val wrongHmac = FormRunnerAccessToken.TokenHmac(app, "wrong-form", version, docOpt)
      assert(FormRunnerAccessToken.decryptToken(wrongHmac, token.get).isFailure)
    }

    it("must fail decryption when document in HMAC is wrong") {
      val token     = FormRunnerAccessToken.encryptToken(app, form, version, docOpt, Duration.ofMinutes(10), ops)
      val wrongHmac = FormRunnerAccessToken.TokenHmac(app, form, version, Some("wrong-doc"))
      assert(FormRunnerAccessToken.decryptToken(wrongHmac, token.get).isFailure)
    }

    it("must fail decryption for a malformed token string") {
      assert(FormRunnerAccessToken.decryptToken(tokenHmac, "notavalidtoken").isFailure)
    }

    it("must pass expiration check for a valid token") {
      val token = FormRunnerAccessToken.encryptToken(app, form, version, docOpt, Duration.ofMinutes(10), ops)
      assert(FormRunnerAccessToken.decryptTokenPayloadCheckExpiration(tokenHmac, token.get).isSuccess)
    }

    it("must fail expiration check for an expired token") {
      val token = FormRunnerAccessToken.encryptToken(app, form, version, docOpt, Duration.ofSeconds(-1), ops)
      FormRunnerAccessToken.decryptTokenPayloadCheckExpiration(tokenHmac, token.get) match {
        case Failure(ex: HttpStatusCodeException) => assert(ex.code == StatusCode.Forbidden)
        case other                                => fail(s"Expected Failure with ${StatusCode.Forbidden}, got: $other")
      }
    }
  }

  describe("FormRunnerAdminToken") {

    it("must encrypt and decrypt with isInternalAdminUser = true") {
      val token = FormRunnerAdminToken.encryptToken(Duration.ofMinutes(10), isInternalAdminUser = true)
      assert(token.isDefined)
      FormRunnerAdminToken.decryptToken((), token.get) match {
        case Success(payload) => assert(payload.ops == true)
        case Failure(ex)      => fail(s"Decryption failed: $ex")
      }
    }

    it("must encrypt and decrypt with isInternalAdminUser = false") {
      val token = FormRunnerAdminToken.encryptToken(Duration.ofMinutes(10), isInternalAdminUser = false)
      assert(token.isDefined)
      FormRunnerAdminToken.decryptToken((), token.get) match {
        case Success(payload) => assert(payload.ops == false)
        case Failure(ex)      => fail(s"Decryption failed: $ex")
      }
    }

    it("must fail expiration check for an expired token") {
      val token = FormRunnerAdminToken.encryptToken(Duration.ofSeconds(-1), isInternalAdminUser = true)
      FormRunnerAdminToken.decryptTokenPayloadCheckExpiration((), token.get) match {
        case Failure(ex: HttpStatusCodeException) => assert(ex.code == StatusCode.Forbidden)
        case other                                => fail(s"Expected Failure with ${StatusCode.Forbidden}, got: $other")
      }
    }
  }

  describe("FormRunnerExternalModeToken") {

    it("must encrypt and decrypt successfully") {
      val token = FormRunnerExternalModeToken.encryptToken("acme", "order", 1, Some("doc123"), Duration.ofMinutes(10))
      assert(token.isDefined)
      FormRunnerExternalModeToken.decryptToken((), token.get) match {
        case Success(payload) => assert(payload.ops == (()))
        case Failure(ex)      => fail(s"Decryption failed: $ex")
      }
    }

    it("must fail expiration check for an expired token") {
      val token = FormRunnerExternalModeToken.encryptToken("acme", "order", 1, Some("doc123"), Duration.ofSeconds(-1))
      FormRunnerExternalModeToken.decryptTokenPayloadCheckExpiration((), token.get) match {
        case Failure(ex: HttpStatusCodeException) => assert(ex.code == StatusCode.Forbidden)
        case other                                => fail(s"Expected Failure with ${StatusCode.Forbidden}, got: $other")
      }
    }
  }

  describe("FormRunnerMcpToken") {

    val ops = Set[Operation](Operation.Read, Operation.Create)
    val credentials = Credentials(
      userAndGroup  = UserAndGroup("alice", Some("engineering")),
      roles         = List(SimpleRole("admin"), ParametrizedRole("manager", "acme")),
      organizations = List(Organization(List("acme", "engineering")))
    )

    it("must encrypt and decrypt successfully without credentials, preserving operations") {
      val token = FormRunnerMcpToken.encryptToken(Duration.ofMinutes(10), ops, None)
      assert(token.isDefined)
      FormRunnerMcpToken.decryptToken((), token.get) match {
        case Success(payload) =>
          assert(payload.ops._1.toSet == ops)
          assert(payload.ops._2.isEmpty)
        case Failure(ex) =>
          fail(s"Decryption failed: $ex")
      }
    }

    it("must encrypt and decrypt successfully with credentials, preserving operations and credentials") {
      val token = FormRunnerMcpToken.encryptToken(Duration.ofMinutes(10), ops, Some(credentials))
      assert(token.isDefined)
      FormRunnerMcpToken.decryptToken((), token.get) match {
        case Success(payload) =>
          assert(payload.ops._1.toSet == ops)
          assert(payload.ops._2.contains(credentials))
        case Failure(ex) =>
          fail(s"Decryption failed: $ex")
      }
    }

    it("must fail expiration check for an expired token") {
      val token = FormRunnerMcpToken.encryptToken(Duration.ofSeconds(-1), ops, Some(credentials))
      FormRunnerMcpToken.decryptTokenPayloadCheckExpiration((), token.get) match {
        case Failure(ex: HttpStatusCodeException) => assert(ex.code == StatusCode.Forbidden)
        case other                                => fail(s"Expected Failure with ${StatusCode.Forbidden}, got: $other")
      }
    }
  }

  describe("FormRunnerOperationsEncryption") {

    it("must encrypt to a value different from the original") {
      val original  = "hello world"
      val encrypted = FormRunnerOperationsEncryption.encryptString(original)
      assert(encrypted != original)
    }

    it("must decrypt back to the original string") {
      val original  = "hello world"
      val encrypted = FormRunnerOperationsEncryption.encryptString(original)
      assert(FormRunnerOperationsEncryption.decryptString(encrypted).contains(original))
    }

    it("must return None for a blank string") {
      assert(FormRunnerOperationsEncryption.decryptString("").isEmpty)
      assert(FormRunnerOperationsEncryption.decryptString("   ").isEmpty)
    }
  }

  describe("FIPS mode and cross-version token compatibility") {

    it("must issue Version 1 tokens by default in both non-FIPS and FIPS modes and still read legacy Version 0 tokens") {
      val app       = "acme"
      val form      = "invoice"
      val version   = 2
      val docOpt    = Some("doc-999")
      val ops       = Set[Operation](Operation.Read, Operation.Update)
      val tokenHmac = FormRunnerAccessToken.TokenHmac(app, form, version, docOpt)
      val mcpCreds  = Credentials(
        userAndGroup  = UserAndGroup("bob", Some("finance")),
        roles         = List(SimpleRole("auditor")),
        organizations = Nil
      )

      def hasV1Header(token: String): Boolean = {
        val rawBytes = java.util.Base64.getDecoder.decode(token.substring(token.indexOf('.') + 1))
        rawBytes.take(4) sameElements Array[Byte](0x4F, 0x46, 0x00, 0x01)
      }

      def downgradeTokenToLegacyV0(token: String, keyUsage: org.orbeon.oxf.util.SecureUtils.KeyUsage, password: String): String = {
        val dotIdx        = token.indexOf('.')
        val hmac          = token.substring(0, dotIdx)
        val encryptedPart = token.substring(dotIdx + 1)
        val plainBytes    = org.orbeon.oxf.util.SecureUtils.AesGcm.decrypt(java.util.Base64.getDecoder.decode(encryptedPart), keyUsage)
        val v0Bytes       = org.orbeon.oxf.util.SecureUtils.AesGcm.encryptWithPassword(password, plainBytes, useVersion1 = false)
        s"$hmac.${java.util.Base64.getEncoder.encodeToString(v0Bytes)}"
      }

      // 1. Default non-FIPS mode on 2026.1+ must already issue Version 1 (`"OF\0\1"`) tokens
      assert(! org.orbeon.oxf.util.SecureUtils.isFipsMode)
      val nonFipsAccessToken   = FormRunnerAccessToken.encryptToken(app, form, version, docOpt, Duration.ofMinutes(10), ops).get
      val nonFipsAdminToken    = FormRunnerAdminToken.encryptToken(Duration.ofMinutes(10), isInternalAdminUser = true).get
      val nonFipsExternalToken = FormRunnerExternalModeToken.encryptToken(app, form, version, docOpt, Duration.ofMinutes(10)).get
      val nonFipsMcpToken      = FormRunnerMcpToken.encryptToken(Duration.ofMinutes(10), ops, Some(mcpCreds)).get
      assert(List(nonFipsAccessToken, nonFipsAdminToken, nonFipsExternalToken, nonFipsMcpToken).forall(hasV1Header))

      // Construct pre-2026.1 Version 0 equivalents (12-byte IV + AES-128-GCM ciphertext + 16-byte tag)
      val v0AccessToken   = downgradeTokenToLegacyV0(nonFipsAccessToken,   org.orbeon.oxf.util.SecureUtils.KeyUsage.Token,          "ForTestsOnly!rVmBiyH8df.Ct72Zapen")
      val v0AdminToken    = downgradeTokenToLegacyV0(nonFipsAdminToken,    org.orbeon.oxf.util.SecureUtils.KeyUsage.GeneralNoCheck, "ForTestsOnly!T42mMw*pgH9.EfTZx!4r")
      val v0ExternalToken = downgradeTokenToLegacyV0(nonFipsExternalToken, org.orbeon.oxf.util.SecureUtils.KeyUsage.GeneralNoCheck, "ForTestsOnly!T42mMw*pgH9.EfTZx!4r")
      val v0McpToken      = downgradeTokenToLegacyV0(nonFipsMcpToken,      org.orbeon.oxf.util.SecureUtils.KeyUsage.McpToken,       "ForTestsOnly!7X2v9xK2uGocMAjmUAkr")
      assert(List(v0AccessToken, v0AdminToken, v0ExternalToken, v0McpToken).forall(t => ! hasV1Header(t)))

      // Legacy Version 0 tokens decrypt in non-FIPS mode
      assert(FormRunnerAccessToken.decryptTokenPayloadCheckExpiration(tokenHmac, v0AccessToken).map(_.toSet) == Success(ops))
      assert(FormRunnerAdminToken.decryptTokenPayloadCheckExpiration((), v0AdminToken) == Success(true))

      // 2. Enable FIPS mode: both pre-2026.1 Version 0 tokens and non-FIPS Version 1 tokens decrypt, and new tokens use Version 1
      val (v1AccessToken, v1McpToken) =
        DynamicTestPropertyProvider.withOverrides(
          "oxf.fr.field-encryption.password" -> ("string",  "ForTestsOnly-1!T42mMw*pgH9.EfTZx!4r"),
          "oxf.crypto.fips-mode"             -> ("boolean", "true"),
          "oxf.crypto.kdf.iterations"        -> ("integer", "10000")
        ) {
          assert(org.orbeon.oxf.util.SecureUtils.isFipsMode)

          assert(FormRunnerAccessToken.decryptTokenPayloadCheckExpiration(tokenHmac, v0AccessToken).map(_.toSet) == Success(ops))
          assert(FormRunnerAdminToken.decryptTokenPayloadCheckExpiration((), v0AdminToken) == Success(true))
          assert(FormRunnerExternalModeToken.decryptTokenPayloadCheckExpiration((), v0ExternalToken).isSuccess)
          assert(FormRunnerMcpToken.decryptTokenPayloadCheckExpiration((), v0McpToken).map(p => (p._1.toSet, p._2)) == Success((ops, Some(mcpCreds))))

          assert(FormRunnerAccessToken.decryptTokenPayloadCheckExpiration(tokenHmac, nonFipsAccessToken).map(_.toSet) == Success(ops))
          assert(FormRunnerMcpToken.decryptTokenPayloadCheckExpiration((), nonFipsMcpToken).map(p => (p._1.toSet, p._2)) == Success((ops, Some(mcpCreds))))

          val newAccess   = FormRunnerAccessToken.encryptToken(app, form, version, docOpt, Duration.ofMinutes(10), ops).get
          val newAdmin    = FormRunnerAdminToken.encryptToken(Duration.ofMinutes(10), isInternalAdminUser = false).get
          val newExternal = FormRunnerExternalModeToken.encryptToken(app, form, version, docOpt, Duration.ofMinutes(10)).get
          val newMcp      = FormRunnerMcpToken.encryptToken(Duration.ofMinutes(10), ops, Some(mcpCreds)).get
          assert(List(newAccess, newAdmin, newExternal, newMcp).forall(hasV1Header))

          assert(FormRunnerAccessToken.decryptTokenPayloadCheckExpiration(tokenHmac, newAccess).map(_.toSet) == Success(ops))
          assert(FormRunnerAdminToken.decryptTokenPayloadCheckExpiration((), newAdmin) == Success(false))
          assert(FormRunnerExternalModeToken.decryptTokenPayloadCheckExpiration((), newExternal).isSuccess)
          assert(FormRunnerMcpToken.decryptTokenPayloadCheckExpiration((), newMcp).map(p => (p._1.toSet, p._2)) == Success((ops, Some(mcpCreds))))

          // Ephemeral `FormRunnerOperationsEncryption` (`PBKDF2WithHmacSHA256` + `AES/GCM/NoPadding`) round-trip in FIPS mode
          val opsCipher = FormRunnerOperationsEncryption.encryptString("validate-choices=true")
          assert(FormRunnerOperationsEncryption.decryptString(opsCipher).contains("validate-choices=true"))

          (newAccess, newMcp)
        }

      // 3. Back in non-FIPS mode, Version 1 tokens issued in FIPS mode (at 10,000 iterations) remain valid under default 310,000 iterations
      assert(! org.orbeon.oxf.util.SecureUtils.isFipsMode)
      assert(FormRunnerAccessToken.decryptTokenPayloadCheckExpiration(tokenHmac, v1AccessToken).map(_.toSet) == Success(ops))
      assert(FormRunnerMcpToken.decryptTokenPayloadCheckExpiration((), v1McpToken).map(p => (p._1.toSet, p._2)) == Success((ops, Some(mcpCreds))))
    }
  }
}
