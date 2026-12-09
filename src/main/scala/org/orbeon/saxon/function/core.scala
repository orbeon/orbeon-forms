/**
 * Copyright (C) 2010 Orbeon, Inc.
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
package org.orbeon.saxon.function

import org.orbeon.oxf.externalcontext.UrlRewriteMode
import org.orbeon.oxf.processor.pipeline.{PipelineFunctionLibrary, PipelineProcessor}
import org.orbeon.oxf.properties.{Property as OrbeonProperty, PropertySet}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, LoggerFactory, XPathCache}
import org.orbeon.oxf.xml.{AllowedFunctions, DefaultFunctionSupport, RuntimeDependentFunction, SaxonUtils, WhitelistedFunctionLibrary}
import org.orbeon.saxon.expr.XPathContext
import org.orbeon.saxon.om.SequenceIterator
import org.orbeon.saxon.value.{AtomicValue, StringValue}
import org.orbeon.scaxon.Implicits.*
import org.orbeon.xml.NamespaceMapping
import shapeless.syntax.typeable.*

import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean


// 2024-11-06: Some of this code is also present in `CoreSupport`, which is currently only on the JS side. It would be
// good to reduce code duplication. But where to put the common code?

class Property extends DefaultFunctionSupport with RuntimeDependentFunction with AddToPathMap { // when properties reload, we now recompute all values
  override def evaluateItem(xpathContext: XPathContext): AtomicValue = {
    implicit val xpc: XPathContext = xpathContext
    Property.property(stringArgument(0), stringArgumentOpt(1)).orNull
  }
}

object Property {

  // Also in `CoreSupport` in `xformsRuntimeJS`
  def property(propertyName: String, profileOpt: Option[String], checkSensitive: Boolean = true): Option[AtomicValue] =
    if (checkSensitive && PropertySet.isSensitivePropertyName(propertyName))
      None
    else {
      val ps = CoreCrossPlatformSupport.properties
      if (checkSensitive && ps.isSensitiveProperty(propertyName, profileOpt))
        None
      else
        ps.getObjectOpt(propertyName, profileOpt)
          .map(SaxonUtils.convertJavaObjectToSaxonObject)
          .flatMap(_.cast[AtomicValue])
    }

  def propertyAsString(propertyName: String, profileOpt: Option[String]): Option[String] =
    property(propertyName, profileOpt).map(_.getStringValue)

  private object BootPipelineFunctionLibrary extends PipelineFunctionLibrary {
    override protected lazy val environmentVariableClass: Class[? <: EnvironmentVariable] = classOf[EnvironmentVariableAlwaysEnabled]
  }

  private lazy val NonBootAvtFunctionLibrary =
    WhitelistedFunctionLibrary(
      delegate         = PipelineFunctionLibrary,
      allowedFunctions = AllowedFunctions.Default
    )

  private lazy val BootAvtFunctionLibrary =
    WhitelistedFunctionLibrary(
      delegate         = BootPipelineFunctionLibrary,
      allowedFunctions = AllowedFunctions.Default.update(
        s"+Q{${AllowedFunctions.DefaultFunctionNamespace}}environment-variable " +
        s"+Q{${PipelineProcessor.PIPELINE_NAMESPACE_URI}}environment-variable"
      )
    )

  def evaluatePropertyAsAvt(property: OrbeonProperty): String =
    evaluateAsAvt(
      value                     = property.stringValue,
      namespaceMapping          = property.namespaceMapping,
      allowEnvironmentVariables = property.fromBootProvider
    )

  // TODO: is there a better place for this method?
  def evaluateAsAvt(
    value                    : String,
    namespaceMapping         : NamespaceMapping,
    allowEnvironmentVariables: Boolean = false
  ): String =
    XPathCache.evaluateAsAvt(
      contextItem        = null,
      xpathString        = value,
      namespaceMapping   = namespaceMapping,
      variableToValueMap = null,
      functionLibrary    = if (allowEnvironmentVariables) BootAvtFunctionLibrary else NonBootAvtFunctionLibrary,
      functionContext    = null,
      baseURI            = null,
      locationData       = null,
      reporter           = null
    )
}

class PropertiesStartsWith extends DefaultFunctionSupport with RuntimeDependentFunction {
  override def iterate(xpathContext: XPathContext): SequenceIterator =
    PropertiesStartsWith.propertiesStartsWith(stringArgument(0)(xpathContext))
}

object PropertiesStartsWith {
  def propertiesStartsWith(propertyName: String): List[AtomicValue] = {
    val ps = CoreCrossPlatformSupport.properties
    for {
      property <- ps.propertiesStartsWith(propertyName)
      if ! ps.isSensitiveProperty(property)
    } yield
      SaxonUtils.convertJavaObjectToSaxonObject(property).asInstanceOf[AtomicValue]
  }
}

class RewriteResourceURI extends DefaultFunctionSupport {
  override def evaluateItem(xpathContext: XPathContext): StringValue = {
    implicit val ctx = xpathContext
    RewriteResourceURI.rewriteResourceURI(
      uri      = stringArgument(0),
      absolute = booleanArgumentOpt(1) contains true
    )
  }
}

object RewriteResourceURI {
  def rewriteResourceURI(uri: String, absolute: Boolean): String = {
    CoreCrossPlatformSupport.externalContext.getResponse.rewriteResourceURL(
      uri,
      if (absolute)
        UrlRewriteMode.Absolute
      else
        UrlRewriteMode.AbsolutePathOrRelative
    )
  }
}

class RewriteRenderURL extends DefaultFunctionSupport {
  override def evaluateItem(xpathContext: XPathContext): StringValue = {
    implicit val ctx = xpathContext
    CoreCrossPlatformSupport.externalContext.getResponse.rewriteRenderURL(stringArgument(0))
  }
}

trait EnvironmentVariable extends DefaultFunctionSupport with RuntimeDependentFunction {
  def enabled: Boolean

  override def evaluateItem(xpathContext: XPathContext): StringValue =
    if (enabled) {
      val name = stringArgument(0)(xpathContext)
      if (! EnvironmentVariable.isRestrictedEnvironmentVariable(name))
        try
          EnvironmentVariable.currentEnvGetter(name).map(stringToStringValue).orNull
        catch {
          // If forbidden by the security manager, do as if the `enabled` property was set to `false`
          case _: SecurityException => null
        }
      else
        null
    } else
      null
}

object EnvironmentVariable {

  val RestrictedCryptoPrefix   : String = "ORBEON_CRYPTO_"
  val DeprecatedEnabledProperty: String = "oxf.xpath.environment-variable.enabled"

  private val Logger                   = LoggerFactory.createLogger("org.orbeon.properties")
  private val loggedDeprecationWarning = new AtomicBoolean(false)

  private[function] def logDeprecationWarningOnce(): Unit =
    if (loggedDeprecationWarning.compareAndSet(false, true))
      Logger.warn(
        s"Property `$DeprecatedEnabledProperty` is deprecated; use `oxf.fr.detail.formula.allowed-functions.*.*` " +
        s"or `oxf.xforms.allowed-functions` instead."
      )

  private val envGetterOverride: ThreadLocal[String => Option[String]] = new ThreadLocal

  private[saxon] def currentEnvGetter: String => Option[String] =
    Option(envGetterOverride.get()).getOrElse(name => Option(System.getenv(name)))

  def isRestrictedEnvironmentVariable(name: String): Boolean =
    (name ne null) && name.trimAllToEmpty.toUpperCase(Locale.ROOT).startsWith(RestrictedCryptoPrefix)

  private[orbeon] def withTestEnvironment[T](envMap: Map[String, String])(body: => T): T = {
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
}

class EnvironmentVariableEnabledByProperty extends EnvironmentVariable {
  override def enabled: Boolean =
    CoreCrossPlatformSupport.properties.getBooleanOpt(EnvironmentVariable.DeprecatedEnabledProperty) match {
      case Some(explicitValue) =>
        EnvironmentVariable.logDeprecationWarningOnce()
        explicitValue
      case None =>
        true
    }
}

class EnvironmentVariableAlwaysEnabled extends EnvironmentVariable {
  override val enabled: Boolean = true
}
