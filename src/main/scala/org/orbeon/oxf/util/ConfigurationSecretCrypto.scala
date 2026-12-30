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

import org.log4s.Logger
import org.orbeon.dom.QName
import org.orbeon.io.CharsetNames
import org.orbeon.oxf.common.ConfigurationException
import org.orbeon.oxf.properties.{Property, PropertyLoader, PropertySet}
import org.orbeon.oxf.util.StringUtils.*

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}
import java.security.GeneralSecurityException
import java.util.Base64 as JBase64
import java.util.concurrent.ConcurrentHashMap
import scala.util.control.NonFatal
import scala.util.{Failure, Success, Try}


object ConfigurationSecretCrypto {

  import Private.*

  val EnvelopeVersionV1: String = "v1"
  val LocalScheme      : String = "local"

  // Boot-only root key properties (never loaded from `PersistencePropertyProvider`)
  val RootKeyProperty        : String = "oxf.crypto.root.key"
  val RootKeyFallbackProperty: String = "oxf.crypto.root.key.read-fallback"
  val GeneralPasswordProperty: String = "oxf.crypto.password"
  val RootProviderProperty   : String = "oxf.crypto.root.provider"

  // Boot-only root key environment variables (`*_FILE` takes precedence over direct env var)
  val RootKeyFileEnv         : String = "ORBEON_CRYPTO_ROOT_KEY_FILE"
  val RootKeyEnv             : String = "ORBEON_CRYPTO_ROOT_KEY"
  val RootKeyFallbackFileEnv : String = "ORBEON_CRYPTO_ROOT_KEY_READ_FALLBACK_FILE"
  val RootKeyFallbackEnv     : String = "ORBEON_CRYPTO_ROOT_KEY_READ_FALLBACK"

  sealed trait KekStatus
  object KekStatus {
    final case class Active(
      scheme: String,
      kid   : String
    ) extends KekStatus

    final case class Fallback(
      scheme      : String,
      kid         : String,
      activeScheme: String,
      activeKid   : String
    ) extends KekStatus

    final case class Unreadable(
      schemeOpt: Option[String],
      kidOpt   : Option[String],
      reason   : String
    ) extends KekStatus
  }

  sealed abstract class SecretCryptoException(message: String, cause: Throwable = null)
    extends GeneralSecurityException(message, cause)

  final class MissingKekException(message: String)
    extends SecretCryptoException(message)

  final class MalformedEnvelopeException(message: String)
    extends SecretCryptoException(message)

  final class UnsupportedSchemeException(val scheme: String)
    extends SecretCryptoException(s"Unsupported configuration secret root key scheme: `$scheme`")

  final class UnknownKeyIdException(
    val scheme      : String,
    val kid         : String,
    val activeKidOpt: Option[String]
  ) extends SecretCryptoException(
    s"No matching root key found for scheme `$scheme` and key id `$kid` (active key id: ${activeKidOpt.map(k => s"`$k`").getOrElse("none")})"
  )

  final class AuthenticationFailedException(
    val propertyName: String,
    val scheme      : String,
    val kid         : String,
    cause           : Throwable
  ) extends SecretCryptoException(
    s"Failed to authenticate configuration secret `$propertyName` (scheme `$scheme`, key id `$kid`)",
    cause
  )

  final class ForbiddenDatabasePropertyException(val propertyName: String)
    extends SecretCryptoException(s"Property `$propertyName` is a boot-only property and cannot be stored in or loaded from the database")

  trait KekProvider {
    def scheme      : String
    def isAvailable : Boolean
    def activeKidOpt: Option[String]
    def fingerprint : String

    def encrypt(
      propertyName: String,
      plaintext   : Array[Byte],
      aadBytes    : Array[Byte]
    ): (String, String) // (kid, base64Payload)

    def decrypt(
      propertyName : String,
      kid          : String,
      payloadBase64: String,
      aadBytes     : Array[Byte]
    ): Try[(Array[Byte], KekStatus)]
  }

  private val DeprecatedEnvVarEnabledProperty     : String = "oxf.xpath.environment-variable.enabled"
  private val XFormsAllowedFunctionsProperty      : String = "oxf.xforms.allowed-functions"
  private val XFormsAllowedInternalPathsProperty  : String = "oxf.xforms.allowed-internal-paths"
  private val XFormsAllowedExternalUrlsProperty   : String = "oxf.xforms.allowed-external-urls"
  private val XFormsAllowPrivateIpsProperty       : String = "oxf.xforms.allow-private-ips"
  private val XFormsFunctionLibraryProperty       : String = "oxf.xforms.function-library"
  private val XFormsXblSupportProperty            : String = "oxf.xforms.xbl-support"
  private val FrAllowedFunctionsPrivateProperty   : String = "oxf.fr.detail.formula.allowed-functions.private"
  private val FrAllowedProcessesPrivateProperty   : String = "oxf.fr.detail.process.allowed-processes.private"
  private val FrAllowedInternalPathsProperty      : String = "oxf.fr.detail.service.allowed-internal-paths"
  private val FrHttpServiceAllowPrivateIpsProperty: String = "oxf.fr.service.http.allow-private-ips"

  private def matchesExactOrPrefix(trimmedName: String, baseName: String): Boolean =
    trimmedName == baseName || trimmedName.startsWith(baseName + ".")

  // Blocks all `oxf.crypto.*` boot settings (KEKs, FIPS mode, KDF iterations, strength check, preferred provider),
  // legacy `oxf.xforms.password`, and low-level XPath sandbox / baseline properties from ever being overridden via
  // database-backed configuration.
  def isForbiddenDatabaseProperty(propertyName: String): Boolean = {
    val trimmed = Option(propertyName).map(_.trimAllToEmpty).getOrElse("")
    trimmed == DeprecatedXFormsPasswordProperty                         ||
      trimmed == GeneralPasswordProperty                                ||
      trimmed.startsWith(CryptoPropertyPrefix)                          ||
      matchesExactOrPrefix(trimmed, DeprecatedEnvVarEnabledProperty)    ||
      matchesExactOrPrefix(trimmed, XFormsAllowedFunctionsProperty)       ||
      matchesExactOrPrefix(trimmed, XFormsAllowedInternalPathsProperty)   ||
      matchesExactOrPrefix(trimmed, XFormsAllowedExternalUrlsProperty)    ||
      matchesExactOrPrefix(trimmed, XFormsAllowPrivateIpsProperty)        ||
      matchesExactOrPrefix(trimmed, XFormsFunctionLibraryProperty)        ||
      matchesExactOrPrefix(trimmed, XFormsXblSupportProperty)             ||
      matchesExactOrPrefix(trimmed, FrAllowedFunctionsPrivateProperty)    ||
      matchesExactOrPrefix(trimmed, FrAllowedProcessesPrivateProperty)    ||
      matchesExactOrPrefix(trimmed, FrAllowedInternalPathsProperty)       ||
      matchesExactOrPrefix(trimmed, FrHttpServiceAllowPrivateIpsProperty)
  }

  def canonicalAadString(
    propertyName       : String,
    extensionAttributes: Map[QName, String] = Map.empty
  ): String = {
    val trimmedName =
      Option(propertyName).flatMap(_.trimAllToOpt).getOrElse(
        throw new IllegalArgumentException("Property name must not be blank")
      )

    val sortedExtensions =
      extensionAttributes
        .iterator
        .flatMap { case (qName, rawVal) =>
          val normalizedVal = Option(rawVal).map(_.splitTo[List]().mkString(" ")).getOrElse("")
          normalizedVal.trimAllToOpt.map(qName.uriQualifiedName -> _)
        }
        .toList
        .sortBy(_._1)

    if (sortedExtensions.isEmpty) {
      s"name=$trimmedName"
    } else {
      val sb = new java.lang.StringBuilder(s"name=$trimmedName")
      for ((eqName, normVal) <- sortedExtensions) {
        sb.append('\n')
        sb.append(eqName)
        sb.append('=')
        sb.append(normVal)
      }
      sb.toString
    }
  }

  def canonicalAadBytes(
    propertyName       : String,
    extensionAttributes: Map[QName, String] = Map.empty
  ): Array[Byte] =
    canonicalAadString(propertyName, extensionAttributes).getBytes(CharsetNames.Utf8)

  def isKekAvailable: Boolean =
    activeProvider.isAvailable

  def activeKekInfoOpt: Option[(String, String)] =
    activeProvider.activeKidOpt.map(activeProvider.scheme -> _)

  def keyringFingerprint: String =
    registeredProviders.values.map(_.fingerprint).mkString("|")

  def encrypt(
    propertyName       : String,
    plaintext          : String,
    extensionAttributes: Map[QName, String] = Map.empty
  ): String = {
    ensureAllowedDatabaseProperty(propertyName).fold(throw _, identity)
    val provider         = activeProvider
    val aadBytes         = canonicalAadBytes(propertyName, extensionAttributes)
    val (kid, payloadB64) = provider.encrypt(propertyName, plaintext.getBytes(CharsetNames.Utf8), aadBytes)
    s"$EnvelopeVersionV1:${provider.scheme}:$kid:$payloadB64"
  }

  def decrypt(
    propertyName       : String,
    envelope           : String,
    extensionAttributes: Map[QName, String] = Map.empty
  ): Try[(String, KekStatus)] =
    for {
      _                    <- ensureAllowedDatabaseProperty(propertyName)
      parsed               <- parseEnvelope(envelope)
      (_, scheme, kid, b64) = parsed
      provider             <- registeredProviders.get(scheme).toRight(new UnsupportedSchemeException(scheme)).toTry
      aadBytes             <- Try(canonicalAadBytes(propertyName, extensionAttributes))
      decryptedAndStatus   <- provider.decrypt(propertyName, kid, b64, aadBytes)
    } yield (new String(decryptedAndStatus._1, CharsetNames.Utf8), decryptedAndStatus._2)

  def inspectKekStatus(
    propertyName       : String,
    envelope           : String,
    extensionAttributes: Map[QName, String] = Map.empty
  ): KekStatus =
    parseEnvelope(envelope) match {
      case Failure(e) =>
        KekStatus.Unreadable(None, None, e.getMessage)
      case Success((_, scheme, kid, _)) =>
        decrypt(propertyName, envelope, extensionAttributes) match {
          case Success((_, status)) =>
            status
          case Failure(e) =>
            KekStatus.Unreadable(Some(scheme), Some(kid), e.getMessage)
        }
    }

  def rewrapToActiveKek(
    fromPropertyName       : String,
    toPropertyName         : String,
    envelope               : String,
    fromExtensionAttributes: Map[QName, String] = Map.empty,
    toExtensionAttributes  : Map[QName, String] = Map.empty
  ): Try[String] =
    for {
      _                  <- ensureAllowedDatabaseProperty(fromPropertyName)
      _                  <- ensureAllowedDatabaseProperty(toPropertyName)
      decryptedAndStatus <- decrypt(fromPropertyName, envelope, fromExtensionAttributes)
      rewrapped          <- Try(encrypt(toPropertyName, decryptedAndStatus._1, toExtensionAttributes))
    } yield rewrapped

  private[oxf] def withTestEnvironment[T](envMap: Map[String, String])(body: => T): T = {
    val previous = envGetterOverride.get()
    envGetterOverride.set(envMap.get)
    try body
    finally {
      if (previous eq null)
        envGetterOverride.remove()
      else
        envGetterOverride.set(previous)
    }
  }

  private[oxf] def withTestBootPropertySet[T](ps: PropertySet)(body: => T): T = {
    val previous = bootPropertySetOverride.get()
    bootPropertySetOverride.set(ps)
    try body
    finally {
      if (previous eq null)
        bootPropertySetOverride.remove()
      else
        bootPropertySetOverride.set(previous)
    }
  }

  def isBootFipsModeEnabled: Boolean =
    Try(isBootFipsMode(bootPropertySet)).getOrElse(false)

  def bootPropertyStringOpt(propertyName: String): Option[String] =
    Try(bootPropertySet)
      .toOption
      .flatMap(_.getPropertyOpt(propertyName))
      .flatMap(_.nonBlankStringValue)

  def bootExactPropertyOpt(propertyName: String, profileOpt: Option[String] = None): Option[Property] =
    Try(bootPropertySet)
      .toOption
      .flatMap(_.getPropertyOpt(propertyName, profileOpt))
      .filter(p => p.name == propertyName && (profileOpt.isEmpty || p.profiles.contains(profileOpt.get)))
      .filter(_.nonBlankStringValue.isDefined)

  def bootExactPropertyStringOpt(propertyName: String, profileOpt: Option[String] = None): Option[String] =
    bootExactPropertyOpt(propertyName, profileOpt).flatMap(_.nonBlankStringValue)

  private object Private {

    implicit val logger: Logger = LoggerFactory.createLogger("org.orbeon.crypto")

    val DeprecatedXFormsPasswordProperty = "oxf.xforms.password"
    val CryptoPropertyPrefix             = "oxf.crypto."
    val CheckPasswordStrengthProperty    = "oxf.crypto.check-password-strength"
    val FipsModeProperty                 = "oxf.crypto.fips-mode"
    val KdfIterationsProperty            = "oxf.crypto.kdf.iterations"

    val DefaultKdfIterations             = 310000
    val FipsMinPasswordBytes             = 15
    val KekKidHmacInfo                   = "orbeon-root-key-id-v1"
    val KidHexLength                     = 8 // 4 bytes = 8 lowercase hex chars

    val envGetterOverride      : ThreadLocal[String => Option[String]] = new ThreadLocal
    val bootPropertySetOverride: ThreadLocal[PropertySet]              = new ThreadLocal

    // Cache validated `(sourceName, kid)` pairs so `PasswordChecker.checkAndLog` logs at most once per distinct KEK
    val validatedActiveKeks: ConcurrentHashMap[(String, String), java.lang.Boolean] =
      new ConcurrentHashMap

    final case class LocalKek(
      sourceName: String,
      password  : String,
      kid       : String
    )

    final case class LocalKeyring(
      activeOpt: Option[LocalKek],
      fallbacks: List[LocalKek]
    )

    def currentEnvGetter: String => Option[String] =
      Option(envGetterOverride.get()).getOrElse(sys.env.get)

    def bootPropertySet: PropertySet =
      Option(bootPropertySetOverride.get()).getOrElse(
        PropertyLoader.getOrRefreshBootPropertyStoreOpt
          .map(_.globalPropertySet)
          .getOrElse(PropertySet.empty)
      )

    def isBootFipsMode(ps: PropertySet): Boolean =
      ps.getBoolean(FipsModeProperty, default = false)

    def bootKdfIterations(ps: PropertySet): Int =
      ps.getInteger(KdfIterationsProperty, DefaultKdfIterations)

    def isBootPasswordStrengthChecked(ps: PropertySet): Boolean =
      ps.getBoolean(CheckPasswordStrengthProperty, default = true)

    def ensureAllowedDatabaseProperty(propertyName: String): Try[Unit] =
      if (isForbiddenDatabaseProperty(propertyName))
        Failure(new ForbiddenDatabasePropertyException(Option(propertyName).map(_.trimAllToEmpty).getOrElse("")))
      else
        Success(())

    def parseEnvelope(envelope: String): Try[(String, String, String, String)] = {
      val trimmed = Option(envelope).map(_.trimAllToEmpty).getOrElse("")
      trimmed.splitTo[List](":") match {
        case version :: scheme :: kid :: payloadB64 :: Nil
          if version == EnvelopeVersionV1 && scheme.nonEmpty && kid.nonEmpty && payloadB64.nonEmpty =>
          Success((version, scheme, kid, payloadB64))
        case version :: _ :: _ :: _ :: Nil if version != EnvelopeVersionV1 =>
          Failure(new MalformedEnvelopeException(s"Unsupported configuration secret envelope version: `$version`"))
        case _ =>
          Failure(new MalformedEnvelopeException("Invalid configuration secret envelope format (expected `v1:<scheme>:<kid>:<payload>`)"))
      }
    }

    def readSecretFromFileEnvOpt(fileEnvName: String, envGetter: String => Option[String]): Option[(String, String)] =
      envGetter(fileEnvName).flatMap(_.trimAllToOpt).map { filePathStr =>
        val path = Paths.get(filePathStr)
        val rawContent =
          try new String(Files.readAllBytes(path), StandardCharsets.UTF_8)
          catch {
            case NonFatal(e) =>
              val ex = new ConfigurationException(
                s"Unable to read root key file configured in `$fileEnvName` at `$filePathStr`: ${e.getMessage}"
              )
              ex.initCause(e)
              throw ex
          }
        val secret = rawContent.trimAllToOpt.getOrElse(
          throw new ConfigurationException(s"Root key file configured in `$fileEnvName` at `$filePathStr` is empty")
        )
        fileEnvName -> secret
      }

    def readSecretFromEnvOpt(envName: String, envGetter: String => Option[String]): Option[(String, String)] =
      envGetter(envName).flatMap(_.trimAllToOpt).map(envName -> _)

    def readSecretFromBootPropertyOpt(propName: String, ps: PropertySet): Option[(String, String)] =
      ps.getPropertyOpt(propName).flatMap(_.nonBlankStringValue).map(propName -> _)

    def computeKid(password: String): String =
      SecureUtils.hmacString(
        key       = password,
        text      = KekKidHmacInfo,
        algorithm = "SHA-256",
        encoding  = ByteEncoding.Hex
      ).substring(0, KidHexLength)

    def buildLocalKek(
      sourceName   : String,
      password     : String,
      isActive     : Boolean,
      fipsMode     : Boolean,
      checkStrength: Boolean
    ): LocalKek = {
      if (fipsMode && password.getBytes(CharsetNames.Utf8).length < FipsMinPasswordBytes)
        throw new ConfigurationException(
          s"Root key from `$sourceName` must be at least $FipsMinPasswordBytes UTF-8 bytes in FIPS mode"
        )

      val kid = computeKid(password)

      // Enforce entropy check on the active root key when enabled; do not block `.read-fallback` root keys on entropy
      // so administrators can always decrypt and rotate off a legacy low-entropy root key.
      if (isActive && checkStrength) {
        val isStrong =
          validatedActiveKeks.computeIfAbsent(
            (sourceName, kid),
            _ => java.lang.Boolean.valueOf(PasswordChecker.checkAndLog(sourceName, password))
          )
        if (! isStrong.booleanValue())
          throw new ConfigurationException(s"Invalid root key for `$sourceName`, see log for details")
      }

      LocalKek(sourceName, password, kid)
    }

    object LocalKekProvider extends KekProvider {

      val scheme: String = LocalScheme

      private def resolveKeyring(): (PropertySet, LocalKeyring) = {
        val ps            = bootPropertySet
        val env           = currentEnvGetter
        val fipsMode      = isBootFipsMode(ps)
        val checkStrength = isBootPasswordStrengthChecked(ps)

        val dedicatedActiveRawOpt =
          readSecretFromFileEnvOpt(RootKeyFileEnv, env)
            .orElse(readSecretFromEnvOpt(RootKeyEnv, env))
            .orElse(readSecretFromBootPropertyOpt(RootKeyProperty, ps))

        val generalActiveRawOpt =
          readSecretFromBootPropertyOpt(GeneralPasswordProperty, ps)

        val (activeRawOpt, usingDedicatedActive) =
          dedicatedActiveRawOpt match {
            case some @ Some(_) => (some, true)
            case None           => (generalActiveRawOpt, false)
          }

        val activeKekOpt =
          activeRawOpt.map { case (src, pwd) =>
            buildLocalKek(src, pwd, isActive = true, fipsMode = fipsMode, checkStrength = checkStrength)
          }

        val explicitFallbackRaws = List(
          readSecretFromFileEnvOpt(RootKeyFallbackFileEnv, env),
          readSecretFromEnvOpt(RootKeyFallbackEnv, env),
          readSecretFromBootPropertyOpt(RootKeyFallbackProperty, ps)
        ).flatten

        // When a dedicated `root` key is active, automatically include `oxf.crypto.password`
        // from `properties-local.xml` in the fallback keyring for zero-friction adoption.
        val implicitGeneralFallbackRaws =
          if (usingDedicatedActive)
            readSecretFromBootPropertyOpt(GeneralPasswordProperty, ps).toList
          else
            Nil

        val seenKids = scala.collection.mutable.HashSet.empty[String]
        activeKekOpt.foreach(k => seenKids += k.kid)

        val fallbackKeks =
          (explicitFallbackRaws ::: implicitGeneralFallbackRaws).flatMap { case (src, pwd) =>
            val candidate = buildLocalKek(src, pwd, isActive = false, fipsMode = fipsMode, checkStrength = checkStrength)
            if (seenKids.add(candidate.kid)) Some(candidate) else None
          }

        (ps, LocalKeyring(activeKekOpt, fallbackKeks))
      }

      def isAvailable: Boolean =
        Try(resolveKeyring()._2.activeOpt.isDefined).getOrElse(false)

      def activeKidOpt: Option[String] =
        Try(resolveKeyring()._2.activeOpt.map(_.kid)).toOption.flatten

      def fingerprint: String =
        Try(resolveKeyring()) match {
          case Success((_, keyring)) =>
            val activePart   = keyring.activeOpt.map(_.kid).getOrElse("none")
            val fallbackPart = keyring.fallbacks.map(_.kid).mkString(",")
            s"$scheme:active=$activePart;fallbacks=$fallbackPart"
          case Failure(e) =>
            s"$scheme:error=${e.getClass.getSimpleName}"
        }

      def encrypt(
        propertyName: String,
        plaintext   : Array[Byte],
        aadBytes    : Array[Byte]
      ): (String, String) = {
        val (ps, keyring) = resolveKeyring()
        val activeKek =
          keyring.activeOpt.getOrElse(
            throw new MissingKekException(
              s"Cannot encrypt `$propertyName`: no root key is configured (set `$RootKeyFileEnv`, `$RootKeyEnv`, `$RootKeyProperty`, or `$GeneralPasswordProperty`)"
            )
          )
        val ciphertext =
          SecureUtils.AesGcm.encryptV1WithPassword(
            password   = activeKek.password,
            plaintext  = plaintext,
            iterations = bootKdfIterations(ps),
            aadOpt     = Some(aadBytes)
          )
        (activeKek.kid, JBase64.getEncoder.encodeToString(ciphertext))
      }

      def decrypt(
        propertyName : String,
        kid          : String,
        payloadBase64: String,
        aadBytes     : Array[Byte]
      ): Try[(Array[Byte], KekStatus)] =
        Try(resolveKeyring()).flatMap { case (_, keyring) =>
          val matchingKekOpt: Option[(LocalKek, Boolean)] =
            keyring.activeOpt.filter(_.kid == kid).map(_ -> true)
              .orElse(keyring.fallbacks.find(_.kid == kid).map(_ -> false))

          matchingKekOpt match {
            case None =>
              if (keyring.activeOpt.isEmpty && keyring.fallbacks.isEmpty)
                Failure(
                  new MissingKekException(
                    s"Cannot decrypt `$propertyName`: no root key is configured"
                  )
                )
              else
                Failure(new UnknownKeyIdException(scheme, kid, keyring.activeOpt.map(_.kid)))

            case Some((matchedKek, isMatchedActive)) =>
              val ciphertextBytesTry =
                Try(JBase64.getDecoder.decode(payloadBase64.filterNot(_.isWhitespace))).recoverWith {
                  case NonFatal(e) =>
                    Failure(new MalformedEnvelopeException(s"Invalid Base64 payload in configuration secret `$propertyName`: ${e.getMessage}"))
                }

              ciphertextBytesTry.flatMap { ciphertextBytes =>
                SecureUtils.AesGcm.extractV1IterationsOpt(ciphertextBytes) match {
                  case None =>
                    Failure(new MalformedEnvelopeException(s"Configuration secret `$propertyName` is missing a valid Version 1 AES-GCM header"))
                  case Some(iterations) =>
                    try {
                      val plainBytes =
                        SecureUtils.AesGcm.decryptV1WithPassword(
                          password   = matchedKek.password,
                          ciphertext = ciphertextBytes,
                          iterations = iterations,
                          aadOpt     = Some(aadBytes)
                        )
                      val status =
                        if (isMatchedActive)
                          KekStatus.Active(scheme, matchedKek.kid)
                        else
                          KekStatus.Fallback(
                            scheme       = scheme,
                            kid          = matchedKek.kid,
                            activeScheme = scheme,
                            activeKid    = keyring.activeOpt.map(_.kid).getOrElse("none")
                          )
                      Success((plainBytes, status))
                    } catch {
                      case e: GeneralSecurityException =>
                        Failure(new AuthenticationFailedException(propertyName, scheme, kid, e))
                    }
                }
              }
          }
        }
    }

    val registeredProviders: Map[String, KekProvider] = Map(
      LocalKekProvider.scheme -> LocalKekProvider
    )

    def activeProvider: KekProvider = {
      val providerName =
        bootPropertySet
          .getNonBlankString(RootProviderProperty)
          .getOrElse(LocalScheme)

      registeredProviders.getOrElse(
        providerName,
        throw new ConfigurationException(s"Unsupported `$RootProviderProperty` value: `$providerName`")
      )
    }
  }
}
