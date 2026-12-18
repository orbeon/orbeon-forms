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

import org.log4s.Logger
import org.orbeon.dom.QName
import org.orbeon.oxf.fr.FormRunnerCommon.frc
import org.orbeon.oxf.properties.{Property, PropertySet}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{ConfigurationSecretCrypto, CoreCrossPlatformSupport, DynamicVariable, LoggerFactory}
import org.orbeon.oxf.xforms.submission.OutboundHttpSubmissionContext

import java.net.URI
import scala.util.Try


object FormRunnerSecretAccess {

  import Private.*

  val SecretPropertyPrefix  : String = "oxf.fr.secret."
  val SecretPropertyRoot    : String = "oxf.fr.secret"
  val S3PropertyPrefix      : String = "oxf.fr.s3."
  val S3AccessKeyField      : String = "accesskey"
  val S3SecretAccessKeyField: String = "secretaccesskey"

  val SecretAccessQName     : QName  = QName("secret-access",       XMLNames.FRNamespace)
  val SecretAllowedUrlsQName: QName  = QName("secret-allowed-urls", XMLNames.FRNamespace)

  val FieldEncryptionPasswordProperty        : String = "oxf.fr.field-encryption.password"
  val FieldEncryptionPasswordFallbackProperty: String = "oxf.fr.field-encryption.password.read-fallback"
  val AccessTokenPasswordProperty            : String = "oxf.fr.access-token.password"
  val McpTokenPasswordProperty               : String = "oxf.fr.mcp.token.password"
  val LegacyFbMcpTokenPasswordProperty       : String = "oxf.fb.mcp.token.password"
  val FbAiProxyApiKeyProperty                : String = "oxf.fb.ai.proxy.api-key"
  val FbAiProxyCaptchaPrivateKeyProperty     : String = "oxf.fb.ai.proxy.friendly-captcha.private-key"
  val FrAiProxyApiKeyProperty                : String = "oxf.fr.ai.proxy.api-key"
  val FrAiProxyCaptchaPrivateKeyProperty     : String = "oxf.fr.ai.proxy.friendly-captcha.private-key"

  val EmailSmtpCredentialsBaseProperty       : String = "oxf.fr.email.smtp.credentials"
  val EmailSendGridApiKeyBaseProperty        : String = "oxf.fr.email.sendgrid.api-key"
  val RecaptchaV2PrivateKeyBaseProperty      : String = "oxf.xforms.xbl.fr.recaptcha.v2.private-key"
  val RecaptchaLegacyPrivateKeyBaseProperty  : String = "oxf.xforms.xbl.fr.recaptcha.private-key"
  val RecaptchaV3PrivateKeyBaseProperty      : String = "oxf.xforms.xbl.fr.recaptcha.v3.private-key"
  val FriendlyCaptchaPrivateKeyBaseProperty  : String = "oxf.xforms.xbl.fr.friendly-captcha.private-key"

  val AllowedGlobalEncryptedSystemProperties: Set[String] = Set(
    FieldEncryptionPasswordProperty,
    FieldEncryptionPasswordFallbackProperty,
    AccessTokenPasswordProperty,
    McpTokenPasswordProperty,
    LegacyFbMcpTokenPasswordProperty,
    FbAiProxyApiKeyProperty,
    FbAiProxyCaptchaPrivateKeyProperty,
    FrAiProxyApiKeyProperty,
    FrAiProxyCaptchaPrivateKeyProperty
  )

  // `(basePropertyName, allowBareGlobalWithoutAppForm)`
  val AllowedScopedEncryptedSystemBases: List[(String, Boolean)] = List(
    EmailSmtpCredentialsBaseProperty      -> false,
    EmailSendGridApiKeyBaseProperty       -> false,
    RecaptchaV2PrivateKeyBaseProperty     -> true,
    RecaptchaLegacyPrivateKeyBaseProperty -> true,
    RecaptchaV3PrivateKeyBaseProperty     -> true,
    FriendlyCaptchaPrivateKeyBaseProperty -> true
  )

  sealed trait SecretAccess {
    def entryName: String
  }

  object SecretAccess {
    case object None    extends SecretAccess { val entryName = "none"    }
    case object Service extends SecretAccess { val entryName = "service" }
    case object XPath   extends SecretAccess { val entryName = "xpath"   }

    def parse(rawOpt: Option[String], propertyNameForLog: String): SecretAccess =
      rawOpt.flatMap(_.trimAllToOpt) match {
        case scala.None | Some("none") =>
          SecretAccess.None
        case Some("service") =>
          SecretAccess.Service
        case Some("xpath") =>
          SecretAccess.XPath
        case Some(other) =>
          logger.warn(s"Unknown `fr:secret-access` value `$other` on property `$propertyNameForLog`; defaulting to `none`")
          SecretAccess.None
      }

    def fromProperty(property: Property): SecretAccess =
      if (isHardLockedServerOnlyProperty(property.name))
        SecretAccess.None
      else
        parse(property.extensionAttributes.get(SecretAccessQName), property.name)
  }

  def isUserSecretPropertyName(propertyName: String): Boolean = {
    val trimmed = Option(propertyName).map(_.trimAllToEmpty).getOrElse("")
    trimmed == SecretPropertyRoot || trimmed.startsWith(SecretPropertyPrefix)
  }

  def isHardLockedServerOnlyProperty(propertyName: String): Boolean = {
    val trimmed = Option(propertyName).map(_.trimAllToEmpty).getOrElse("")
    ConfigurationSecretCrypto.isForbiddenDatabaseProperty(trimmed)             ||
      FormBuilderPermissionsOps.isForbiddenDatabaseConfigurationProperty(trimmed) ||
      isAllowedEncryptedSystemProperty(trimmed)                                ||
      trimmed.startsWith(FieldEncryptionPasswordProperty + ".")
  }

  def isS3EncryptedSecretPropertyName(propertyName: String): Boolean = {
    val trimmed = Option(propertyName).map(_.trimAllToEmpty).getOrElse("")
    trimmed.startsWith(S3PropertyPrefix) && {
      val suffix = trimmed.substring(S3PropertyPrefix.length)
      (! suffix.startsWith(".")) && (! suffix.endsWith(".")) && (! suffix.contains("..")) && {
        suffix.splitTo[List](".") match {
          case List(configName, field) =>
            isValidS3ConfigName(configName) && (field == S3AccessKeyField || field == S3SecretAccessKeyField)
          case _ =>
            false
        }
      }
    }
  }

  def isAllowedEncryptedSystemProperty(propertyName: String): Boolean = {
    val trimmed = Option(propertyName).map(_.trimAllToEmpty).getOrElse("")
    AllowedGlobalEncryptedSystemProperties.contains(trimmed) ||
      isS3EncryptedSecretPropertyName(trimmed)               ||
      AllowedScopedEncryptedSystemBases.exists { case (base, allowBare) =>
        (allowBare && trimmed == base) || {
          val prefix = base + "."
          trimmed.startsWith(prefix) && {
            trimmed.substring(prefix.length).splitTo[List](".") match {
              case List(app, form) =>
                app.nonEmpty && form.nonEmpty                        &&
                  AppForm(app, form) != AppForm.FormBuilder          &&
                  AppForm(app, form) != AppForm.FormConfiguration
              case _ =>
                false
            }
          }
        }
      }
  }

  def isAllowedEncryptedDatabaseProperty(propertyName: String): Boolean = {
    val trimmed = Option(propertyName).map(_.trimAllToEmpty).getOrElse("")
    if (
      ConfigurationSecretCrypto.isForbiddenDatabaseProperty(trimmed) ||
      FormBuilderPermissionsOps.isForbiddenDatabaseConfigurationProperty(trimmed)
    )
      false
    else
      isAllowedEncryptedSystemProperty(trimmed) || isUserSecretPropertyName(trimmed)
  }

  // User-defined secret names and S3 configuration names must be a single clean identifier token (no `.` segment separators or `*` wildcards).
  def isValidSecretName(secretName: String): Boolean =
    (secretName ne null)       &&
      secretName.nonEmpty      &&
      secretName.head.isLetterOrDigit &&
      secretName.forall(c => c.isLetterOrDigit || c == '-' || c == '_')

  def isValidS3ConfigName(configName: String): Boolean =
    isValidSecretName(configName)

  def allowedUrlPrefixesFromProperty(property: Property): List[String] =
    property.extensionAttributes
      .get(SecretAllowedUrlsQName)
      .toList
      .flatMap(_.splitTo[List]())

  def isValidAllowedUrlPrefix(prefixStr: String): Boolean =
    Option(prefixStr)
      .flatMap(_.trimAllToOpt)
      .flatMap(s => Try(URI.create(s)).toOption)
      .exists { uri =>
        OutboundHttpSubmissionContext.isHttpOrHttpsWithHost(uri) &&
          (uri.getUserInfo eq null)                              &&
          (uri.getFragment eq null)
      }

  def isTargetUriAllowed(targetUri: URI, allowedUrlPrefixes: List[String]): Boolean =
    OutboundHttpSubmissionContext.isHttpOrHttpsWithHost(targetUri) && (
      allowedUrlPrefixes.isEmpty ||
      allowedUrlPrefixes.exists(prefix => matchesAllowedUrlPrefix(targetUri, prefix))
    )

  sealed trait SecretHeaderFormat {
    def entryName: String
  }

  object SecretHeaderFormat {
    case object Raw    extends SecretHeaderFormat { val entryName = "raw"    }
    case object Bearer extends SecretHeaderFormat { val entryName = "bearer" }

    def fromString(raw: String): SecretHeaderFormat =
      if (Option(raw).exists(_.trimAllToEmpty == Bearer.entryName)) Bearer else Raw
  }

  def formatSecretHeaderExpression(secretName: String, format: SecretHeaderFormat): String = {
    val trimmed = Option(secretName).map(_.trimAllToEmpty).getOrElse("")
    if (! isValidSecretName(trimmed))
      ""
    else
      format match {
        case SecretHeaderFormat.Raw    => s"fr:secret('$trimmed')"
        case SecretHeaderFormat.Bearer => s"concat('Bearer ', fr:secret('$trimmed'))"
      }
  }

  def parseSecretHeaderExpression(expr: String): Option[(String, SecretHeaderFormat)] =
    Option(expr).map(_.trimAllToEmpty).flatMap {
      case RawSecretExprRegex(s1, s2) =>
        val name = Option(s1).getOrElse(s2)
        Option.when(isValidSecretName(name))((name, SecretHeaderFormat.Raw))
      case BearerSecretExprRegex(s1, s2) =>
        val name = Option(s1).getOrElse(s2)
        Option.when(isValidSecretName(name))((name, SecretHeaderFormat.Bearer))
      case _ =>
        scala.None
    }

  def formatSecretAvtExpression(secretName: String): String = {
    val trimmed = Option(secretName).map(_.trimAllToEmpty).getOrElse("")
    if (! isValidSecretName(trimmed))
      ""
    else
      s"{fr:secret('$trimmed')}"
  }

  def parseSecretAvtExpression(avt: String): Option[String] =
    Option(avt).map(_.trimAllToEmpty).flatMap {
      case SecretAvtRegex(s1, s2) =>
        val name = Option(s1).getOrElse(s2)
        Option.when(isValidSecretName(name))(name)
      case _ =>
        scala.None
    }

  def formatSecretHeaderAvtExpression(secretName: String, format: SecretHeaderFormat): String = {
    val trimmed = Option(secretName).map(_.trimAllToEmpty).getOrElse("")
    if (! isValidSecretName(trimmed))
      ""
    else
      format match {
        case SecretHeaderFormat.Raw    => s"{fr:secret('$trimmed')}"
        case SecretHeaderFormat.Bearer => s"Bearer {fr:secret('$trimmed')}"
      }
  }

  def parseSecretHeaderAvtExpression(avt: String): Option[(String, SecretHeaderFormat)] =
    Option(avt).map(_.trimAllToEmpty).flatMap {
      case SecretAvtRegex(s1, s2) =>
        val name = Option(s1).getOrElse(s2)
        Option.when(isValidSecretName(name))((name, SecretHeaderFormat.Raw))
      case BearerSecretAvtRegex(s1, s2) =>
        val name = Option(s1).getOrElse(s2)
        Option.when(isValidSecretName(name))((name, SecretHeaderFormat.Bearer))
      case ConcatBearerSecretAvtRegex(s1, s2) =>
        val name = Option(s1).getOrElse(s2)
        Option.when(isValidSecretName(name))((name, SecretHeaderFormat.Bearer))
      case _ =>
        scala.None
    }

  def withEffectiveAppForm[T](appForm: AppForm)(body: => T): T =
    effectiveAppFormDyn.withValue(appForm)(body)

  // Returns sorted valid `oxf.fr.secret.<name>.*` names in scope for `appForm` whose access is `service` or `xpath`.
  // Never decrypts or reads secret values for encrypted properties.
  def availableSecretNamesForAppForm(
    appForm    : AppForm,
    propertySet: PropertySet = CoreCrossPlatformSupport.properties
  ): List[String] = {
    val lookupAppForm =
      AppForm(
        app  = Option(appForm.app).flatMap(_.trimAllToOpt).getOrElse(PropertySet.StarToken),
        form = Option(appForm.form).flatMap(_.trimAllToOpt).getOrElse(PropertySet.StarToken)
      )

    val candidateNames =
      propertySet
        .propertiesStartsWith(SecretPropertyRoot, matchWildcards = false)
        .flatMap { propName =>
          if (propName.startsWith(SecretPropertyPrefix))
            propName.substring(SecretPropertyPrefix.length).splitTo[List](".") match {
              case List(secretName, _, _) if isValidSecretName(secretName) => List(secretName)
              case _                                                       => Nil
            }
          else
            Nil
        }
        .distinct
        .sorted

    candidateNames.filter { secretName =>
      frc.formRunnerRawProperty(s"$SecretPropertyPrefix$secretName", lookupAppForm, propertySet = propertySet).exists { prop =>
        (prop.encrypted || prop.nonBlankStringValue.isDefined) && (
          SecretAccess.fromProperty(prop) match {
            case SecretAccess.Service | SecretAccess.XPath => true
            case SecretAccess.None                         => false
          }
        )
      }
    }
  }

  def resolveSecret(secretName: String): Option[String] = {
    val trimmedName = Option(secretName).map(_.trimAllToEmpty).getOrElse("")
    if (! isValidSecretName(trimmedName)) {
      scala.None
    } else {
      val effectiveAppForm = effectiveAppFormDyn.value.getOrElse(FormRunnerParams().appForm)
      if (! effectiveAppForm.isSpecificAppForm) {
        scala.None
      } else {
        frc.formRunnerRawProperty(s"$SecretPropertyPrefix$trimmedName", effectiveAppForm).flatMap { prop =>
          SecretAccess.fromProperty(prop) match {
            case SecretAccess.None =>
              scala.None
            case SecretAccess.XPath =>
              prop.nonBlankStringValue
            case SecretAccess.Service =>
              OutboundHttpSubmissionContext.currentOpt match {
                case Some(OutboundHttpSubmissionContext.Info(targetUri))
                  if isTargetUriAllowed(targetUri, allowedUrlPrefixesFromProperty(prop)) =>
                  prop.nonBlankStringValue
                case _ =>
                  scala.None
              }
          }
        }
      }
    }
  }

  private object Private {

    val logger: Logger = LoggerFactory.createLogger("org.orbeon.crypto")

    val effectiveAppFormDyn = new DynamicVariable[AppForm](initial = scala.None, isInheritable = false)

    val RawSecretExprRegex         = """^\s*fr:secret\(\s*(?:'([^']*)'|"([^"]*)")\s*\)\s*$""".r
    val BearerSecretExprRegex      = """^\s*concat\(\s*(?:'Bearer '|"Bearer ")\s*,\s*fr:secret\(\s*(?:'([^']*)'|"([^"]*)")\s*\)\s*\)\s*$""".r
    val SecretAvtRegex             = """^\s*\{\s*fr:secret\(\s*(?:'([^']*)'|"([^"]*)")\s*\)\s*\}\s*$""".r
    val BearerSecretAvtRegex       = """^\s*Bearer\s+\{\s*fr:secret\(\s*(?:'([^']*)'|"([^"]*)")\s*\)\s*\}\s*$""".r
    val ConcatBearerSecretAvtRegex = """^\s*\{\s*concat\(\s*(?:'Bearer '|"Bearer ")\s*,\s*fr:secret\(\s*(?:'([^']*)'|"([^"]*)")\s*\)\s*\)\s*\}\s*$""".r

    def effectivePort(uri: URI): Int =
      if (uri.getPort != -1)
        uri.getPort
      else if (uri.getScheme.equalsIgnoreCase("https"))
        443
      else
        80

    def hasEncodedTraversalTokens(rawPath: String): Boolean = {
      val lower = rawPath.toLowerCase
      lower.contains("%2e") || lower.contains("%2f") || lower.contains("%5c") || lower.contains("\\")
    }

    def normalizedCleanPath(uri: URI): String = {
      val raw = Option(uri.normalize().getRawPath).filter(_.nonEmpty).getOrElse("/")
      val withLeadingSlash = if (raw.startsWith("/")) raw else "/" + raw
      if (withLeadingSlash.length > 1 && withLeadingSlash.endsWith("/"))
        withLeadingSlash.dropRight(1)
      else
        withLeadingSlash
    }

    def matchesAllowedUrlPrefix(targetUri: URI, prefixStr: String): Boolean =
      Option(prefixStr)
        .flatMap(_.trimAllToOpt)
        .flatMap(s => Try(URI.create(s)).toOption)
        .exists { prefixUri =>
          OutboundHttpSubmissionContext.isHttpOrHttpsWithHost(prefixUri) &&
          (prefixUri.getUserInfo eq null)                                &&
          (prefixUri.getFragment eq null)                                &&
          targetUri.getScheme.equalsIgnoreCase(prefixUri.getScheme)      &&
          targetUri.getHost.equalsIgnoreCase(prefixUri.getHost)          &&
          effectivePort(targetUri) == effectivePort(prefixUri)           && {
            val cleanPrefixPath = normalizedCleanPath(prefixUri)
            val rawTargetPath   = Option(targetUri.getRawPath).getOrElse("")

            val pathMatches =
              if (cleanPrefixPath == "/")
                true
              else if (hasEncodedTraversalTokens(rawTargetPath))
                false
              else {
                val cleanTargetPath = normalizedCleanPath(targetUri)
                cleanTargetPath == cleanPrefixPath || cleanTargetPath.startsWith(cleanPrefixPath + "/")
              }

            val queryMatches =
              Option(prefixUri.getRawQuery) match {
                case scala.None =>
                  true
                case Some(prefixQuery) =>
                  Option(targetUri.getRawQuery).exists { targetQuery =>
                    targetQuery == prefixQuery || targetQuery.startsWith(prefixQuery + "&")
                  }
              }

            pathMatches && queryMatches
          }
        }
  }
}
