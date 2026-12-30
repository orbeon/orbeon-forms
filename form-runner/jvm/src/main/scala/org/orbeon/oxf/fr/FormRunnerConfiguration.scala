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

import me.gosimple.nbvcxz.Nbvcxz
import org.orbeon.css.CSSSelectorParser
import org.orbeon.dom.{Document, Element, Namespace, QName}
import org.orbeon.dom.saxon.DocumentWrapper
import org.orbeon.io.CharsetNames
import org.orbeon.oxf.cache.ObjectCache
import org.orbeon.oxf.fr.persistence.PersistencePropertyProvider
import org.orbeon.oxf.fr.process.{ProcessEditorParams, ProcessEditorUI, ProcessParser}
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.properties.{Properties, PropertySet}
import org.orbeon.oxf.resources.ResourceManagerWrapper
import org.orbeon.oxf.util.ConfigurationSecretCrypto.KekStatus
import org.orbeon.oxf.util.MarkupUtils.*
import org.orbeon.oxf.util.{AllowedExternalUrls, ConfigurationSecretCrypto, CoreCrossPlatformSupport, StaticXPath}
import org.orbeon.oxf.util.StaticXPath.DocumentNodeInfoType
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.xbl.BindingDescriptor
import org.orbeon.oxf.xml.{ParserConfiguration, XMLConstants}
import org.orbeon.oxf.xml.dom.Extensions.*
import org.orbeon.saxon.function.Property as SaxonPropertyFunction
import org.orbeon.saxon.om.{NodeInfo, SequenceIterator, VirtualNode}
import org.orbeon.scaxon.Implicits.asScalaIterator
import org.orbeon.scaxon.NodeConversions
import org.orbeon.scaxon.SimplePath.NodeInfoOps
import org.orbeon.xbl.{OpenSelectSupport, QuantitySupport}
import org.orbeon.xforms.XFormsNames
import org.orbeon.xml.NamespaceMapping

import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.util.{Failure, Success, Try}


trait FormRunnerConfiguration {

  import FormRunnerConfiguration.*

  //@XPathFunction
  def invalidatePersistencePropertiesCache(): Unit =
    PersistencePropertyProvider.invalidateCache()

  //@XPathFunction
  def configuredPropertyProfiles(): Array[String] =
    Properties.instance.getPropertySet.allProfiles.toArray.sorted

  //@XPathFunction
  def propertiesToConfigurationXml(propertiesNode: NodeInfo): DocumentNodeInfoType = {
    val propertiesDoc = StaticXPath.tinyTreeToOrbeonDom(propertiesNode)
    val configDoc     = propertiesDomToConfigurationDom(propertiesDoc)
    new DocumentWrapper(configDoc, null, StaticXPath.GlobalConfiguration)
  }

  //@XPathFunction
  def configurationXmlToProperties(configNode: NodeInfo): DocumentNodeInfoType = {
    val configDoc     = StaticXPath.tinyTreeToOrbeonDom(configNode)
    val propertiesDoc = configurationDomToPropertiesDom(configDoc)
    new DocumentWrapper(propertiesDoc, null, StaticXPath.GlobalConfiguration)
  }

  //@XPathFunction
  def normalizeConfigurationOverridesXml(configNode: NodeInfo): DocumentNodeInfoType = {
    val configDoc = StaticXPath.tinyTreeToOrbeonDom(configNode)
    normalizeOverridesDom(configDoc)
    new DocumentWrapper(configDoc, null, StaticXPath.GlobalConfiguration)
  }
  //@XPathFunction
  def isValidCacheMaxSizeBytes(value: String): Boolean =
    value.trimAllToOpt match {
      case None | Some("0") | Some("-1") => true
      case Some(nonEmpty)                => ObjectCache.parseMaxSizeBytes(nonEmpty, 1024L * 1024L * 1024L).isDefined
    }

  //@XPathFunction
  def isValidAttachmentMaxSizeBytes(value: String): Boolean =
    value.trimAllToOpt match {
      case Some("-1")     => true
      case Some(nonEmpty) => Try(nonEmpty.toLong).toOption.exists(_ >= 0L)
      case None           => false
    }

  //@XPathFunction
  def dataSizeQuantityToBytes(rawAmount: String, unitCode: String): String =
    dataSizeQuantityToBytesOpt(rawAmount, unitCode) match {
      case Some(bytes) => bytes.toString
      case None        => Option(rawAmount).map(_.trimAllToEmpty).getOrElse("")
    }

  //@XPathFunction
  def isValidAttachmentSizeQuantity(rawAmount: String, unitCode: String): Boolean =
    dataSizeQuantityToBytesOpt(rawAmount, unitCode).exists(_ >= 0L)

  //@XPathFunction
  def isValidPositiveByteSizeQuantity(rawAmount: String, unitCode: String): Boolean =
    dataSizeQuantityToBytesOpt(rawAmount, unitCode).exists(_ > 0L)

  //@XPathFunction
  def isValidHeapPercentage(rawRatio: String): Boolean =
    Option(rawRatio).flatMap(_.trimAllToOpt).flatMap(s => Try(BigDecimal(s)).toOption).exists { ratio =>
      ratio > BigDecimal(0) && ratio <= BigDecimal(1)
    }

  //@XPathFunction
  def heapRatioToPercentString(rawRatio: String): String =
    Option(rawRatio).flatMap(_.trimAllToOpt).flatMap(s => Try(BigDecimal(s)).toOption) match {
      case Some(ratio) if ratio > BigDecimal(0) && ratio <= BigDecimal(1) =>
        s"${QuantitySupport.formatBigDecimalPlain(ratio * BigDecimal(100))}%"
      case _ =>
        Option(rawRatio).map(_.trimAllToEmpty).getOrElse("")
    }

  //@XPathFunction
  def isValidCacheDuration(value: String): Boolean =
    value.trimAllToOpt match {
      case None | Some("0") | Some("-1") => true
      case Some(nonEmpty)                => ObjectCache.parseDurationMillis(nonEmpty).isDefined
    }

  //@XPathFunction
  def isValidJson(value: String): Boolean =
    value.trimAllToOpt match {
      case None           => true
      case Some(nonEmpty) => io.circe.parser.parse(nonEmpty).isRight
    }

  //@XPathFunction
  def isValidLandingCards(value: String): Boolean =
    LandingCardsConfigXml.isValidLandingCards(value)

  //@XPathFunction
  def isValidPermissionsJson(value: String): Boolean =
    org.orbeon.oxf.fr.permission.PermissionsEditorUI.isValidPermissionsJson(value)

  //@XPathFunction
  def isValidDatabaseServiceDatasources(value: String): Boolean =
    FormRunnerDatabaseServiceAccess.isValidDatasourcesPropertyValue(value)

  //@XPathFunction
  def isValidHttpServiceAllowedUrls(value: String): Boolean =
    AllowedExternalUrls.isValidPropertyValue(value)

  //@XPathFunction
  def isValidAllowedProcesses(value: String): Boolean =
    Option(value)
      .getOrElse("")
      .splitTo[List]()
      .map(OpenSelectSupport.decodeToken)
      .forall(AllowedProcesses.isValidToken)

  //@XPathFunction
  def isThemeEditorEnabled(): Boolean =
    Properties.instance.getPropertySet.getBoolean(ThemeEditorEnableProperty, default = true)

  //@XPathFunction
  def isValidStyleVariableName(name: String): Boolean =
    StyleVariables.isValidName(name)

  //@XPathFunction
  def isValidStyleThemeName(name: String): Boolean =
    StyleVariables.isValidThemeName(name)

  // The themes with a CSS file. The theme editor shows them as built-in themes, which can't be changed.
  //@XPathFunction
  def styleThemesWithCssFile(): Array[String] =
    StyleVariables.themesWithCssFile(None)(Properties.instance.getPropertySet).toArray

  // The properties for a `theme` element of the page. A blank value is kept, because it removes the value of a base.
  private[fr] def themeProperties(
    name     : String,
    base     : Option[String],
    variables: Iterable[(String, Option[String], String)]
  ): List[(String, String)] =
    if (StyleVariables.isValidThemeName(name))
      base.flatMap(_.trimAllToOpt).filter(StyleVariables.isValidThemeName).map(StyleVariables.basePropertyName(name) -> _).toList :::
      variables.toList.collect {
        case (variable, variant, value) if StyleVariables.isValidName(variable) && variant.forall(StyleVariables.Variants) =>
          StyleVariables.variablePropertyName(name, variable, variant) -> value.trimAllToEmpty
      }
    else
      Nil

  private[fr] def themeProperties(theme: NodeInfo): List[(String, String)] =
    themeProperties(
      name      = theme.attValue("name").trimAllToEmpty,
      base      = theme.attValueOpt("base"),
      variables = (theme / "variable").map(v => (v.attValue("name").trimAllToEmpty, v.attValue("variant").trimAllToOpt, v.stringValue))
    )

  private def themeNodes(themes: SequenceIterator): List[NodeInfo] =
    asScalaIterator(themes).collect { case theme: NodeInfo => theme }.toList

  // The properties of the themes as they will be once the page is saved. They come from the `theme` elements of the
  // page, and from the property set for the other themes (for example, a base which only a properties file defines).
  // The CSS files always come from the property set.
  private def themesPropertySet(themes: List[NodeInfo])(implicit propertySet: PropertySet): PropertySet = {

    val onPage   = themes.map(_.attValue("name").trimAllToEmpty).toSet
    val segments = StyleVariables.ThemesPropertyPrefix.splitTo[List](".").size

    val fromPropertySet =
      for {
        name     <- propertySet.propertiesStartsWith(StyleVariables.ThemesPropertyPrefix, matchWildcards = false).distinct
        theme    <- name.splitTo[List](".").drop(segments).headOption.toList
        if name == StyleVariables.cssUriPropertyName(theme) || ! onPage(theme)
        property <- propertySet.getPropertyOpt(name).toList
      } yield
        PropertyParams(property.namespaces, name, property.typ, property.stringValue)

    val fromPage =
      themes.flatMap(themeProperties).map { case (name, value) => PropertyParams(Map.empty, name, XMLConstants.XS_STRING_QNAME, value) }

    PropertySet(fromPropertySet ::: fromPage, eTag = "")
  }

  // The theme, then its bases. The last one can have no `theme` element, for example a built-in theme.
  //@XPathFunction
  def styleThemeChain(themes: SequenceIterator, name: String): Array[String] =
    themeChain(themeNodes(themes), name)(Properties.instance.getPropertySet).toArray

  // Gives the same bases as `themesPropertySet`, without building it, because the page calls this for each theme. For a
  // theme of the page, the base from the property set is ignored: its last element with a valid base gives the base.
  private[fr] def themeChain(themes: List[NodeInfo], name: String)(implicit propertySet: PropertySet): List[String] = {

    val onPage = themes.groupBy(_.attValue("name").trimAllToEmpty)

    def baseOf(theme: String): Option[String] =
      if (hasCssFile(theme))
        None
      else if (onPage.contains(theme))
        onPage(theme).flatMap(e => themeProperties(theme, e.attValueOpt("base"), Nil)).lastOption.map(_._2)
      else
        propertySet.getPropertyOpt(StyleVariables.basePropertyName(theme)).flatMap(_.nonBlankStringValue)

    name.trimAllToOpt.toList.flatMap(StyleVariables.themeChain(_, baseOf)._1)
  }

  // Same as `StyleVariables.themesWithCssFile(None).contains(theme)`, without listing the properties of all the themes.
  // The `css-uri` property must be one which `propertiesStartsWith` lists, so a wildcard doesn't count.
  private def hasCssFile(theme: String)(implicit propertySet: PropertySet): Boolean = {
    val cssUri = StyleVariables.cssUriPropertyName(theme)
    StyleVariables.isValidThemeName(theme)                                           &&
    propertySet.propertiesStartsWith(cssUri, matchWildcards = false) == List(cssUri) &&
    propertySet.getPropertyOpt(cssUri).flatMap(_.nonBlankStringValue).isDefined
  }

  // A valid base doesn't start from the theme itself, so that there is no loop. A blank base is left to `required`.
  //@XPathFunction
  def isValidStyleThemeBase(themes: SequenceIterator, name: String, base: String): Boolean = {

    implicit val propertySet: PropertySet = Properties.instance.getPropertySet

    base.trimAllToOpt.forall { base =>
      StyleVariables.isValidThemeName(base) &&
      ! themeChain(themeNodes(themes), base).contains(name.trimAllToEmpty)
    }
  }

  // For the theme editor: the bases of a theme with their values, the closest base first. `css` has what pages will get
  // for the theme once the page is saved.
  //@XPathFunction
  def styleThemeResolution(themes: SequenceIterator, name: String): NodeInfo =
    themeResolution(themeNodes(themes), name)(Properties.instance.getPropertySet)

  private[fr] def themeResolution(themes: List[NodeInfo], name: String)(implicit propertySet: PropertySet): NodeInfo = {

    val properties  = themesPropertySet(themes)
    val withCssFile = StyleVariables.themesWithCssFile(None)(properties).toSet
    val theme       = StyleVariables.resolveTheme(name.trimAllToEmpty, None)(properties)
    val cssUriOpt   = theme.cssUri.orElse(StyleVariables.fallbackCssUri(None)(properties))

    val css =
      StyleVariables.toCss(
        theme.light,
        theme.dark,
        theme.print,
        hasLightLayer = cssUriOpt.flatMap(StyleVariables.themeVariablesForPath).exists(_.hasLightLayer)
      )

    NodeConversions.elemToNodeInfo(
      <resolution css={css.getOrElse("")}>{
        themeChain(themes, name).drop(1).filterNot(withCssFile).map { base =>
          <theme name={base}>{
            StyleVariables.themeValues(base, None)(properties).map { case (variable, variant, value) =>
              <variable name={variable} variant={variant.getOrElse("")}>{value}</variable>
            }
          }</theme>
        }
      }</resolution>
    )
  }

  // The CSS file and the values of the theme of the Configuration page. When a save changes them, the page reloads.
  //@XPathFunction
  def configurationPageThemeStyle(): String =
    configurationThemeStyle(Properties.instance.getPropertySet)

  private[fr] def configurationThemeStyle(implicit propertySet: PropertySet): String = {

    val themeName = propertySet.getPropertyOpt("oxf.fr.style.theme.orbeon.configuration").flatMap(_.nonBlankStringValue).getOrElse("")
    val theme     = StyleVariables.resolveTheme(themeName, None)

    (theme.cssUri.orElse(StyleVariables.fallbackCssUri(None)).toList ::: StyleVariables.toCss(theme.light, theme.dark, theme.print, hasLightLayer = true).toList)
      .mkString("\n")
  }

  // Doesn't log the warnings which pages log, because the theme editor calls this at each change
  //@XPathFunction
  def styleThemeCssUri(theme: String): String =
    StyleVariables.themeCssUri(theme, None)(Properties.instance.getPropertySet).getOrElse("")

  // Takes the name of a theme, not a path, so that the caller can't read any resource
  private def themeVariables(theme: String): Option[StyleVariables.ThemeVariables] =
    StyleVariables.themeVariablesForPath(styleThemeCssUri(theme))

  // For the theme editor, the variables of the CSS file of a theme. `main` has the main variables by domain, each with
  // the number of variables which follow it, directly or not. `families` has all the variables, each with the variables
  // which it follows. Both have the values as written in the file. Only a variable with its own value in the dark color
  // scheme has a `dark-value`.
  //@XPathFunction
  def styleThemeVariables(theme: String): NodeInfo = {

    val variablesOpt = themeVariables(theme)
    val follows      = variablesOpt.map(_.follows).getOrElse(Map.empty[String, List[String]])

    def value(name: String)     = variablesOpt.flatMap(_.light.get(name)).orNull
    def darkValue(name: String) = variablesOpt.flatMap(_.dark.get(name)).orNull

    NodeConversions.elemToNodeInfo(
      <variables>
        <main>{
          StyleVariables.MainDomains.map { domain =>
            <domain name={domain}>{
              StyleVariables.MainVariables.filter(_.domain == domain).map { v =>
                <variable
                  name={v.name}
                  kind={v.kind}
                  followers={StyleVariables.followers(follows, v.name).size.toString}
                  value={value(v.name)}
                  dark-value={darkValue(v.name)}/>
              }
            }</domain>
          }
        }</main>
        <families>{
          StyleVariables.families(variablesOpt.map(_.all).getOrElse(Set.empty)).map { family =>
            <family name={family.name} label={family.label}>{
              family.variables.map { name =>
                <variable
                  name={name}
                  follows={follows.getOrElse(name, Nil).mkString(" ")}
                  value={value(name)}
                  dark-value={darkValue(name)}/>
              }
            }</family>
          }
        }</families>
      </variables>
    )
  }

  // The variants other than the default one, which is blank in the `variable` elements
  //@XPathFunction
  def styleVariableVariants(): Array[String] =
    StyleVariables.Variants.toArray.sorted

  // A blank value is allowed, because it cancels the value of a base
  //@XPathFunction
  def isValidStyleVariableValue(value: String): Boolean =
    value.trimAllToOpt.forall(StyleVariables.isValidValue)

  // For the message of the theme editor
  //@XPathFunction
  def isStyleVariableValueWithUrlOrImport(value: String): Boolean =
    StyleVariables.hasUrlOrImport(value)

  //@XPathFunction
  def isValidRemoteServersJson(value: String): Boolean =
    RemoteServersEditorUI.isValidRemoteServersJson(value)

  //@XPathFunction
  def isValidPdfHeaderFooterJson(value: String): Boolean =
    org.orbeon.oxf.fr.pdf.PdfHeaderFooterEditorUI.isValidPdfHeaderFooterJson(value)

  //@XPathFunction
  def resolveInheritedPdfHeaderFooterJson(
    app             : String,
    form            : String,
    profiles        : String,
    parentScopeJsons: Array[String]
  ): String =
    org.orbeon.oxf.fr.pdf.PdfHeaderFooterEditorUI.resolveInheritedConfigJson(app, form, profiles, parentScopeJsons)

  //@XPathFunction
  def isValidPreviewDevicesJson(value: String): Boolean =
    FormRunnerConfiguration.checkPreviewDevicesJson(value)

  //@XPathFunction
  def isValidSampleIntervalQuantity(rawAmount: String, unitCode: String): Boolean =
    FormRunnerConfiguration.cacheIdleQuantityToStringOpt(rawAmount, unitCode)
      .flatMap(ObjectCache.parseDurationMillis)
      .exists(_ >= ConsoleMetricsHistory.MinSampleIntervalMs)

  //@XPathFunction
  def formatJson(value: String): String = {
    val raw = Option(value).getOrElse("")
    raw.trimAllToOpt match {
      case None => ""
      case Some(nonEmpty) =>
        io.circe.parser.parse(nonEmpty) match {
          case Right(json) => json.spaces2
          case Left(_)     => raw
        }
    }
  }

  //@XPathFunction
  def availableTimezoneIds(): Array[String] =
    FormRunnerConfiguration.AvailableTimezoneIds

  //@XPathFunction
  def isValidAutosaveQuantity(rawAmount: String, unitCode: String): Boolean =
    FormRunnerConfiguration.autosaveQuantityToMillisOpt(rawAmount, unitCode).exists(_ > 0L)

  //@XPathFunction
  def autosaveQuantityToMillis(rawAmount: String, unitCode: String): String =
    FormRunnerConfiguration.autosaveQuantityToMillisOpt(rawAmount, unitCode) match {
      case Some(ms) => ms.toString
      case None     => Option(rawAmount).map(_.trimAllToEmpty).getOrElse("")
    }

  //@XPathFunction
  def isValidCacheIdleQuantity(rawAmount: String, unitCode: String): Boolean =
    FormRunnerConfiguration.cacheIdleQuantityToStringOpt(rawAmount, unitCode)
      .exists(s => ObjectCache.parseDurationMillis(s).isDefined)

  //@XPathFunction
  def cacheIdleQuantityToString(rawAmount: String, unitCode: String): String =
    FormRunnerConfiguration.cacheIdleQuantityToStringOpt(rawAmount, unitCode)
      .getOrElse(Option(rawAmount).map(_.trimAllToEmpty).getOrElse(""))

  //@XPathFunction
  def landingCardsToEditorXml(rawValue: String, fallbackValue: String): DocumentNodeInfoType = {
    val editorDoc = LandingCardsConfigXml.toEditorDom(rawValue, fallbackValue)
    new DocumentWrapper(editorDoc, null, StaticXPath.GlobalConfiguration)
  }

  //@XPathFunction
  def landingCardsFromEditorXml(editorNode: NodeInfo): String = {
    val editorDoc = StaticXPath.tinyTreeToOrbeonDom(editorNode)
    LandingCardsConfigXml.toJsonString(editorDoc)
  }

  //@XPathFunction
  def builtinDetailProcessNames(): Array[String] =
    BuiltinDetailProcessNames

  //@XPathFunction
  def defaultDetailProcessDefinition(name: String, app: String, form: String): String =
    name.trimAllToOpt.flatMap { trimmedName =>
      val effApp  = app.trimAllToOpt.getOrElse("*")
      val effForm = form.trimAllToOpt.getOrElse("*")
      Properties.instance.getPropertySet
        .getStringOrURIAsStringOpt(s"$DetailProcessPropertyPrefix$trimmedName.$effApp.$effForm")
        .orElse(Properties.instance.getPropertySet.getStringOrURIAsStringOpt(s"$DetailProcessPropertyPrefix$trimmedName.*.*"))
        .orElse(ButtonsEditorUI.StandardDetailButtonsByName.get(trimmedName).map(_.defaultProcessFallback).filter(_.nonEmpty))
    }.getOrElse("")

  //@XPathFunction
  def isValidProcessDefinition(source: String): Boolean =
    source.trimAllToOpt.exists(s => Try(ProcessParser.parse(s)).isSuccess)

  //@XPathFunction
  def formatProcessDefinition(source: String): String =
    ProcessEditorUI.formatProcessString(source)

  //@XPathFunction
  def formatProcessDefinitionHtml(source: String): String =
    ProcessEditorUI.formatProcessStringToHtml(source)

  private def nodeInfoToOrbeonDomElementOpt(nodeOrNull: NodeInfo): Option[Element] =
    Option(nodeOrNull).flatMap {
      case v: VirtualNode =>
        v.getUnderlyingNode match {
          case e: Element  => Some(e)
          case d: Document => Option(d.getRootElement)
          case _           => None
        }
      case n =>
        Option(StaticXPath.tinyTreeToOrbeonDom(n).getRootElement)
    }

  //@XPathFunction
  def availableControlSettingsXml(lang: String): DocumentNodeInfoType =
    availableControlSettingsXml(lang, null)

  //@XPathFunction
  def availableControlSettingsXml(lang: String, bindingsContainerOrNull: NodeInfo): DocumentNodeInfoType = {
    val bindingsOpt = nodeInfoToOrbeonDomElementOpt(bindingsContainerOrNull)
    new DocumentWrapper(ControlSettingsSupport.availableControlSettingsDom(lang, bindingsOpt), null, StaticXPath.GlobalConfiguration)
  }

  //@XPathFunction
  def controlSettingsQName(elemOrNull: NodeInfo): String =
    controlSettingsQName(elemOrNull, null)

  //@XPathFunction
  def controlSettingsQName(elemOrNull: NodeInfo, bindingsContainerOrNull: NodeInfo): String = {
    val bindingsOpt = nodeInfoToOrbeonDomElementOpt(bindingsContainerOrNull)
    Option(elemOrNull)
      .map(n => ControlSettingsSupport.canonicalQNameForNode(n.getURI, n.getPrefix, n.getLocalPart, bindingsOpt))
      .getOrElse("")
  }

  //@XPathFunction
  def controlSettingsDisplayName(qName: String, lang: String): String =
    controlSettingsDisplayName(qName, lang, null)

  //@XPathFunction
  def controlSettingsDisplayName(qName: String, lang: String, bindingsContainerOrNull: NodeInfo): String = {
    val bindingsOpt = nodeInfoToOrbeonDomElementOpt(bindingsContainerOrNull)
    ControlSettingsSupport.displayNameForQName(qName, lang, bindingsOpt)
  }

  //@XPathFunction
  def controlSettingsIconClass(qName: String): String =
    controlSettingsIconClass(qName, null)

  //@XPathFunction
  def controlSettingsIconClass(qName: String, bindingsContainerOrNull: NodeInfo): String = {
    val bindingsOpt = nodeInfoToOrbeonDomElementOpt(bindingsContainerOrNull)
    ControlSettingsSupport.iconClassForQName(qName, bindingsOpt)
  }

  //@XPathFunction
  def buildControlSettingsSubform(qName: String, existingElemOrNull: NodeInfo, lang: String): DocumentNodeInfoType =
    buildControlSettingsSubform(qName, existingElemOrNull, lang, readonly = false, bindingsContainerOrNull = null)

  //@XPathFunction
  def buildControlSettingsSubform(
    qName                  : String,
    existingElemOrNull     : NodeInfo,
    lang                   : String,
    readonly               : Boolean,
    bindingsContainerOrNull: NodeInfo
  ): DocumentNodeInfoType = {
    val existingOpt = nodeInfoToOrbeonDomElementOpt(existingElemOrNull)
    val bindingsOpt = nodeInfoToOrbeonDomElementOpt(bindingsContainerOrNull)
    val subformDoc  = ControlSettingsSupport.buildSubformDom(qName, existingOpt, lang, readonly, bindingsOpt)
    new DocumentWrapper(subformDoc, null, StaticXPath.GlobalConfiguration)
  }

  //@XPathFunction
  def extractNormalizedControlSettingsElem(qName: String, customInstanceElemOrNull: NodeInfo): DocumentNodeInfoType =
    extractNormalizedControlSettingsElem(qName, customInstanceElemOrNull, null)

  //@XPathFunction
  def extractNormalizedControlSettingsElem(
    qName                  : String,
    customInstanceElemOrNull: NodeInfo,
    bindingsContainerOrNull: NodeInfo
  ): DocumentNodeInfoType = {
    val elemOpt     = nodeInfoToOrbeonDomElementOpt(customInstanceElemOrNull)
    val bindingsOpt = nodeInfoToOrbeonDomElementOpt(bindingsContainerOrNull)
    val resultDoc   = ControlSettingsSupport.extractNormalizedControlSettingsDom(qName, elemOpt, bindingsOpt)
    new DocumentWrapper(resultDoc, null, StaticXPath.GlobalConfiguration)
  }

  //@XPathFunction
  def formatControlSettingsSummaryHtml(controlElemNode: NodeInfo, lang: String, formResourcesOrNull: NodeInfo): String =
    formatControlSettingsSummaryHtml(controlElemNode, lang, formResourcesOrNull, null)

  //@XPathFunction
  def formatControlSettingsSummaryHtml(
    controlElemNode        : NodeInfo,
    lang                   : String,
    formResourcesOrNull    : NodeInfo,
    bindingsContainerOrNull: NodeInfo
  ): String = {
    val controlElemOpt   = nodeInfoToOrbeonDomElementOpt(controlElemNode)
    val formResourcesOpt = nodeInfoToOrbeonDomElementOpt(formResourcesOrNull)
    val bindingsOpt      = nodeInfoToOrbeonDomElementOpt(bindingsContainerOrNull)
    controlElemOpt
      .map(ControlSettingsSupport.formatSummaryHtml(_, lang, formResourcesOpt, bindingsOpt))
      .getOrElse("")
  }

  //@XPathFunction
  def isConfigurationKekAvailable(): Boolean =
    ConfigurationSecretCrypto.isKekAvailable

  //@XPathFunction
  def activeConfigurationKekDisplay(): String =
    ConfigurationSecretCrypto.activeKekInfoOpt
      .map { case (scheme, kid) => s"$scheme:$kid" }
      .getOrElse("")

  //@XPathFunction
  def operationalPasswordUtf8Bytes(rawPassword: String): Int =
    Option(rawPassword).map(_.getBytes(CharsetNames.Utf8).length).getOrElse(0)

  //@XPathFunction
  def operationalPasswordScore(rawPassword: String): Int =
    Option(rawPassword).filter(_.nonEmpty) match {
      case None      => -1
      case Some(pwd) => OperationalPasswordChecker.estimate(pwd).getBasicScore
    }

  //@XPathFunction
  def isOperationalPasswordStrongEnough(rawPassword: String): Boolean =
    Option(rawPassword).exists { pwd =>
      pwd.getBytes(CharsetNames.Utf8).length >= MinOperationalPasswordUtf8Bytes &&
      OperationalPasswordChecker.estimate(pwd).isMinimumEntropyMet
    }

  //@XPathFunction
  def operationalPasswordFeedback(rawPassword: String): String =
    Option(rawPassword).filter(_.nonEmpty) match {
      case None =>
        ""
      case Some(pwd) =>
        val checkResult = OperationalPasswordChecker.estimate(pwd)
        val warningList = Option(checkResult.getFeedback).flatMap(f => Option(f.getWarning)).flatMap(_.trimAllToOpt).toList
        val suggestions = Option(checkResult.getFeedback).toList.flatMap(_.getSuggestion.asScala).flatMap(_.trimAllToOpt)
        (warningList ::: suggestions).distinct.mkString(" ")
    }

  //@XPathFunction
  def generateStrongPassword(): String =
    FormRunnerConfiguration.generateFormattedRandomSecret()

  //@XPathFunction
  def isValidUserSecretName(name: String): Boolean =
    FormRunnerSecretAccess.isValidSecretName(Option(name).map(_.trimAllToEmpty).getOrElse(""))

  //@XPathFunction
  def isValidS3ConfigName(name: String): Boolean =
    FormRunnerSecretAccess.isValidS3ConfigName(Option(name).map(_.trimAllToEmpty).getOrElse(""))

  //@XPathFunction
  def s3ConfigExternalInfoXml(
    configName          : String,
    hasDbBucket         : Boolean,
    hasDbAccessKey      : Boolean,
    hasDbSecretAccessKey: Boolean
  ): DocumentNodeInfoType = {
    val resultDoc =
      FormRunnerConfiguration.s3ConfigExternalInfoDom(
        rawConfigName        = configName,
        hasDbBucket          = hasDbBucket,
        hasDbAccessKey       = hasDbAccessKey,
        hasDbSecretAccessKey = hasDbSecretAccessKey
      )
    new DocumentWrapper(resultDoc, null, StaticXPath.GlobalConfiguration)
  }

  //@XPathFunction
  def isAllowedPlaintextCustomPropertyName(name: String): Boolean =
    FormRunnerConfiguration.checkAllowedPlaintextCustomPropertyName(name)

  //@XPathFunction
  def areValidSecretAllowedUrls(rawUrls: String): Boolean =
    Option(rawUrls)
      .toList
      .flatMap(_.splitTo[List]())
      .forall(FormRunnerSecretAccess.isValidAllowedUrlPrefix)

  //@XPathFunction
  def encryptConfigurationSecretXml(
    propertyName: String,
    isUserSecret: Boolean,
    plaintext   : String,
    access      : String,
    allowedUrls : String
  ): DocumentNodeInfoType = {
    val resultDoc =
      FormRunnerConfiguration.encryptSecretToResultDom(
        propertyName = propertyName,
        isUserSecret = isUserSecret,
        plaintext    = plaintext,
        access       = access,
        allowedUrls  = allowedUrls
      )
    new DocumentWrapper(resultDoc, null, StaticXPath.GlobalConfiguration)
  }

  //@XPathFunction
  def rewrapConfigurationSecretXml(
    fromPropertyName      : String,
    fromIsUserSecret      : Boolean,
    fromAccess            : String,
    fromAllowedUrls       : String,
    fromExplicitAccessNone: Boolean,
    toPropertyName        : String,
    toIsUserSecret        : Boolean,
    toAccess              : String,
    toAllowedUrls         : String,
    envelope              : String
  ): DocumentNodeInfoType = {
    val resultDoc =
      FormRunnerConfiguration.rewrapSecretToResultDom(
        fromPropertyName       = fromPropertyName,
        fromIsUserSecret       = fromIsUserSecret,
        fromAccess             = fromAccess,
        fromAllowedUrls        = fromAllowedUrls,
        fromExplicitAccessNone = fromExplicitAccessNone,
        toPropertyName         = toPropertyName,
        toIsUserSecret         = toIsUserSecret,
        toAccess               = toAccess,
        toAllowedUrls          = toAllowedUrls,
        envelope               = envelope
      )
    new DocumentWrapper(resultDoc, null, StaticXPath.GlobalConfiguration)
  }

  //@XPathFunction
  def promoteBootFieldEncryptionPasswordToFallbackXml(): DocumentNodeInfoType = {
    val resultDoc = FormRunnerConfiguration.promoteBootFieldEncryptionToFallbackDom()
    new DocumentWrapper(resultDoc, null, StaticXPath.GlobalConfiguration)
  }

  //@XPathFunction
  def importBootSecretXml(
    kind     : String,
    secretKey: String,
    appOrName: String,
    form     : String,
    profiles : String
  ): DocumentNodeInfoType = {
    val resultDoc =
      FormRunnerConfiguration.importBootSecretToResultDom(
        kind      = kind,
        secretKey = secretKey,
        appOrName = appOrName,
        form      = form,
        profiles  = profiles
      )
    new DocumentWrapper(resultDoc, null, StaticXPath.GlobalConfiguration)
  }

  //@XPathFunction
  def rewrapAllConfigurationSecretsXml(configNode: NodeInfo): DocumentNodeInfoType = {
    val configDoc = StaticXPath.tinyTreeToOrbeonDom(configNode)
    FormRunnerConfiguration.rewrapAllSecretsInConfigurationDom(configDoc)
    new DocumentWrapper(configDoc, null, StaticXPath.GlobalConfiguration)
  }
}

object FormRunnerConfiguration extends FormRunnerConfiguration {

  case class CuratedPropertyDef(
    key                 : String,
    category            : String,
    baseName            : String,
    xsType              : String,
    hasAppForm          : Boolean,
    hasProfiles         : Boolean        = false,
    defaultValue        : String,
    validationOpt       : Option[String] = None,
    legacyBaseNames     : List[String]   = Nil,
    acceptBareGlobalName: Boolean        = false
  ) {
    def globalPropertyName: String =
      if (hasAppForm) s"$baseName.*.*" else baseName

    def legacyGlobalPropertyNames: List[String] =
      if (hasAppForm)
        legacyBaseNames.flatMap(n => if (acceptBareGlobalName) List(s"$n.*.*", n) else List(s"$n.*.*")) ++
          Option.when(acceptBareGlobalName)(baseName)
      else
        legacyBaseNames

    def appFormPropertyName(app: String, form: String): String =
      s"$baseName.$app.$form"
  }

  case class OverrideScope(
    app     : String,
    form    : String,
    profiles: String
  )

  case class CustomProperty(
    name               : String,
    xsType             : String,
    value              : String,
    profiles           : String,
    processorName      : String,
    extensionAttributes: List[(QName, String)] = Nil
  )

  case class SystemSecretDef(
    key                   : String,
    propertyName          : String,
    requiresStrongPassword: Boolean      = true,
    requiresSavedConfirm  : Boolean      = false,
    legacyPropertyNames   : List[String] = Nil
  ) {
    def allAcceptedNames: List[String] =
      propertyName :: legacyPropertyNames
  }

  case class ScopedSystemSecretDef(
    key                  : String,
    category             : String,
    baseName             : String,
    legacyGlobalNames    : List[String] = Nil,
    legacyScopedBaseNames: List[String] = Nil
  ) {
    def globalPropertyName: String =
      s"$baseName.*.*"

    def scopedPropertyName(app: String, form: String): String =
      s"$baseName.$app.$form"

    def allAcceptedGlobalNames: List[String] =
      globalPropertyName :: legacyGlobalNames

    def allAcceptedBaseNames: List[String] =
      baseName :: legacyScopedBaseNames
  }

  case class SecretEntry(
    name              : String,
    boundPropertyName : String,
    access            : String,
    explicitAccessNone: Boolean,
    allowedUrls       : String,
    envelope          : String
  )

  private final class S3ConfigState {
    var endpointOpt          : Option[String]           = None
    var regionOpt            : Option[String]           = None
    var bucketOpt            : Option[String]           = None
    var forcePathStyleOpt    : Option[String]           = None
    var accessKeyEnvelopeOpt : Option[(String, String)] = None
    var secretAccessKeyEnvOpt: Option[(String, String)] = None
  }

  val MinOperationalPasswordUtf8Bytes: Int = 15

  private lazy val OperationalPasswordChecker: Nbvcxz =
    new Nbvcxz(
      (new me.gosimple.nbvcxz.resources.ConfigurationBuilder)
        .setMinimumEntropy(40d)
        .createConfiguration
    )

  private val GeneratedSecretAlphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"

  val SystemSecrets: List[SystemSecretDef] = List(
    SystemSecretDef("field-encryption-password",               FormRunnerSecretAccess.FieldEncryptionPasswordProperty,         requiresStrongPassword = true,  requiresSavedConfirm = true),
    SystemSecretDef("field-encryption-password-read-fallback", FormRunnerSecretAccess.FieldEncryptionPasswordFallbackProperty, requiresStrongPassword = true,  requiresSavedConfirm = true),
    SystemSecretDef("access-token-password",                   FormRunnerSecretAccess.AccessTokenPasswordProperty,             requiresStrongPassword = true,  requiresSavedConfirm = false),
    SystemSecretDef(
      key                    = "mcp-token-password",
      propertyName           = FormRunnerSecretAccess.McpTokenPasswordProperty,
      requiresStrongPassword = true,
      requiresSavedConfirm   = false,
      legacyPropertyNames    = List(FormRunnerSecretAccess.LegacyFbMcpTokenPasswordProperty)
    ),
    SystemSecretDef("fb-ai-proxy-api-key",                     FormRunnerSecretAccess.FbAiProxyApiKeyProperty,                 requiresStrongPassword = false, requiresSavedConfirm = false),
    SystemSecretDef("fb-ai-captcha-private-key",               FormRunnerSecretAccess.FbAiProxyCaptchaPrivateKeyProperty,      requiresStrongPassword = false, requiresSavedConfirm = false),
    SystemSecretDef("fr-ai-proxy-api-key",                     FormRunnerSecretAccess.FrAiProxyApiKeyProperty,                 requiresStrongPassword = false, requiresSavedConfirm = false),
    SystemSecretDef("fr-ai-captcha-private-key",               FormRunnerSecretAccess.FrAiProxyCaptchaPrivateKeyProperty,      requiresStrongPassword = false, requiresSavedConfirm = false)
  )

  private val SystemSecretsByPropertyName: Map[String, SystemSecretDef] =
    SystemSecrets.flatMap(s => s.allAcceptedNames.map(_ -> s)).toMap

  val ScopedSystemSecrets: List[ScopedSystemSecretDef] = List(
    ScopedSystemSecretDef(
      key                   = "recaptcha-v2-private-key",
      category              = "captcha",
      baseName              = FormRunnerSecretAccess.RecaptchaV2PrivateKeyBaseProperty,
      legacyGlobalNames     = List(
        FormRunnerSecretAccess.RecaptchaV2PrivateKeyBaseProperty,
        s"${FormRunnerSecretAccess.RecaptchaLegacyPrivateKeyBaseProperty}.*.*",
        FormRunnerSecretAccess.RecaptchaLegacyPrivateKeyBaseProperty
      ),
      legacyScopedBaseNames = List(FormRunnerSecretAccess.RecaptchaLegacyPrivateKeyBaseProperty)
    ),
    ScopedSystemSecretDef(
      key               = "recaptcha-v3-private-key",
      category          = "captcha",
      baseName          = FormRunnerSecretAccess.RecaptchaV3PrivateKeyBaseProperty,
      legacyGlobalNames = List(FormRunnerSecretAccess.RecaptchaV3PrivateKeyBaseProperty)
    ),
    ScopedSystemSecretDef(
      key               = "friendly-captcha-private-key",
      category          = "captcha",
      baseName          = FormRunnerSecretAccess.FriendlyCaptchaPrivateKeyBaseProperty,
      legacyGlobalNames = List(FormRunnerSecretAccess.FriendlyCaptchaPrivateKeyBaseProperty)
    ),
    ScopedSystemSecretDef(
      key      = "email-smtp-credentials",
      category = "email",
      baseName = FormRunnerSecretAccess.EmailSmtpCredentialsBaseProperty
    ),
    ScopedSystemSecretDef(
      key      = "email-sendgrid-api-key",
      category = "email",
      baseName = FormRunnerSecretAccess.EmailSendGridApiKeyBaseProperty
    )
  )

  private val ScopedSystemSecretsByGlobalName: Map[String, ScopedSystemSecretDef] =
    ScopedSystemSecrets.flatMap(s => s.allAcceptedGlobalNames.map(_ -> s)).toMap

  private val XmlnsNamespaceUri = "http://www.w3.org/2000/xmlns/"

  case class ResourceOverrideKey(
    lang: String,
    name: String
  )

  // Variant is blank for the light values, else `dark` or `print`
  private case class StyleVariableKey(
    name   : String,
    variant: String
  )

  private class StyleThemeState {
    var base     : Option[String] = None
    val variables: mutable.LinkedHashMap[StyleVariableKey, String] = mutable.LinkedHashMap.empty
  }

  val ThemeEditorEnableProperty = "oxf.fr.configuration.theme-editor.enable"

  // Types of properties, as the `as` and `type` attributes write them
  private val XsString  = XMLConstants.XS_STRING_QNAME.qualifiedName
  private val XsBoolean = XMLConstants.XS_BOOLEAN_QNAME.qualifiedName
  private val XsInteger = XMLConstants.XS_INTEGER_QNAME.qualifiedName
  private val XsAnyUri  = XMLConstants.XS_ANYURI_QNAME.qualifiedName

  private val StyleThemesPropertyPrefix      = StyleVariables.ThemesPropertyPrefix + "."
  private val ResourcePropertyPrefix         = "oxf.fr.resource."
  private val DetailProcessPropertyPrefix    = "oxf.fr.detail.process."
  private val DetailButtonsPropertyPrefix    = "oxf.fr.detail.buttons."
  private val DetailButtonRulePropertyPrefix = "oxf.fr.detail.button."
  private val DetailLoadingPropertyPrefix    = "oxf.fr.detail.loading-indicator."
  private val DetailCloseUriPropertyPrefix   = "oxf.fr.detail.close.uri."
  private val XblPropertyPrefix              = "oxf.xforms.xbl."
  private val HtmlSuffix                     = "html"

  private class ButtonRuleState(
    var visibleOpt: Option[String] = None,
    var enabledOpt: Option[String] = None,
    var loadingOpt: Option[String] = None
  )

  private class DetailButtonsScopeState {
    val bars       : mutable.Map[String, String]                   = mutable.Map.empty
    var closeUriOpt: Option[String]                                = None
    val buttonRules: mutable.LinkedHashMap[String, ButtonRuleState] = mutable.LinkedHashMap.empty
  }

  private val BuiltinDetailButtonProcessNames: List[String] = List(
    "save",
    "validate",
    "send",
    "email",
    "edit",
    "review",
    "new",
    "collapse-all",
    "expand-all",
    "new-to-edit",
    "wizard-prev",
    "wizard-next",
    "wizard-toc",
    "search-first",
    "search-prev",
    "search-next",
    "search-last"
  )

  val BuiltinDetailProcessNames: Array[String] =
    (ProcessEditorParams.BuiltinSubProcesses.filterNot(_.deprecated).map(_.name) ++ BuiltinDetailButtonProcessNames)
      .distinct
      .sorted
      .toArray

  val Categories: List[String] =
    List(
      "system",
      "appearance",
      "navbar",
      "landing",
      "summary",
      "detail",
      "wizard",
      "formulas",
      "lease",
      "attachments",
      "captcha",
      "admin",
      "pdf",
      "email",
      "import",
      "form-builder",
      "ai",
      "mcp",
      "security",
      "formats",
      "caches"
    )

  private val ValidPreviewDeviceCategories: Set[String] =
    Set("mobile", "tablet", "desktop")

  private val MultiTokenSelectionKeys: Set[String] =
    Set("home-table-link-to", "fb-new-form-wizard-steps")

  val DefaultPreviewDevicesJson: String =
    """[
      |  {"id": "iphone-18-pro", "name": "iPhone 18 Pro", "width": 402, "height": 874, "category": "mobile"},
      |  {"id": "iphone-18-pro-max", "name": "iPhone 18 Pro Max", "width": 440, "height": 956, "category": "mobile"},
      |  {"id": "iphone-duo-folded", "name": "iPhone Duo (Folded)", "width": 382, "height": 618, "category": "mobile"},
      |  {"id": "pixel-11", "name": "Pixel 11", "width": 412, "height": 924, "category": "mobile"},
      |  {"id": "galaxy-s26", "name": "Galaxy S26", "width": 360, "height": 780, "category": "mobile"},
      |  {"id": "iphone-duo-unfolded", "name": "iPhone Duo (Unfolded)", "width": 669, "height": 902, "category": "tablet"},
      |  {"id": "ipad-mini", "name": "iPad Mini", "width": 744, "height": 1133, "category": "tablet"},
      |  {"id": "ipad-air", "name": "iPad Air", "width": 820, "height": 1180, "category": "tablet"},
      |  {"id": "ipad-pro-13", "name": "iPad Pro 13\"", "width": 1024, "height": 1366, "category": "tablet"},
      |  {"id": "laptop", "name": "Laptop", "width": 1280, "height": 800, "category": "desktop"},
      |  {"id": "desktop", "name": "Desktop", "width": 1440, "height": 900, "category": "desktop"}
      |]""".stripMargin

  def checkPreviewDevicesJson(value: String): Boolean =
    Option(value).flatMap(_.trimAllToOpt) match {
      case None => true
      case Some(nonEmpty) =>
        io.circe.parser.parse(nonEmpty).toOption.flatMap(_.asArray) match {
          case Some(arr) if arr.nonEmpty =>
            arr.forall { item =>
              val c = item.hcursor
              (for {
                _   <- c.downField("id").as[String].toOption.flatMap(_.trimAllToOpt)
                _   <- c.downField("name").as[String].toOption.flatMap(_.trimAllToOpt)
                w   <- c.downField("width").as[Int].toOption if w > 0
                h   <- c.downField("height").as[Int].toOption if h > 0
                cat <- c.downField("category").as[String].toOption.map(_.trim.toLowerCase)
                if ValidPreviewDeviceCategories(cat)
              } yield ()).isDefined
            }
          case _ => false
        }
    }

  val CuratedProperties: List[CuratedPropertyDef] = List(
    // 1. System
    CuratedPropertyDef(
      key          = "default-language",
      category     = "system",
      baseName     = "oxf.fr.default-language",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "en"
    ),
    CuratedPropertyDef(
      key          = "available-languages",
      category     = "system",
      baseName     = "oxf.fr.available-languages",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "*"
    ),
    CuratedPropertyDef(
      key          = "global-available-languages",
      category     = "system",
      baseName     = "oxf.fr.available-languages",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = "en es fr it de pt sv fi nl da ar"
    ),
    CuratedPropertyDef(
      key          = "default-timezone",
      category     = "system",
      baseName     = "oxf.fr.default-timezone",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "session-heartbeat",
      category     = "system",
      baseName     = "oxf.xforms.session-heartbeat",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    // 2. Caches
    CuratedPropertyDef(
      key             = "cache-documents-size",
      category        = "caches",
      baseName        = "oxf.xforms.cache.live-documents.size",
      xsType          = XsInteger,
      hasAppForm      = false,
      defaultValue    = "500",
      validationOpt   = Some("non-negative-integer"),
      legacyBaseNames = List("oxf.xforms.cache.documents.size")
    ),
    CuratedPropertyDef(
      key             = "cache-documents-max-size-bytes",
      category        = "caches",
      baseName        = "oxf.xforms.cache.live-documents.max-size-bytes",
      xsType          = XsString,
      hasAppForm      = false,
      defaultValue    = "15%",
      validationOpt   = Some("byte-size-or-percent"),
      legacyBaseNames = List("oxf.xforms.cache.documents.max-size-bytes")
    ),
    CuratedPropertyDef(
      key             = "cache-documents-max-idle",
      category        = "caches",
      baseName        = "oxf.xforms.cache.live-documents.max-idle",
      xsType          = XsString,
      hasAppForm      = false,
      defaultValue    = "",
      validationOpt   = Some("duration"),
      legacyBaseNames = List("oxf.xforms.cache.documents.max-idle")
    ),
    CuratedPropertyDef(
      key             = "cache-static-state-size",
      category        = "caches",
      baseName        = "oxf.xforms.cache.static-states.size",
      xsType          = XsInteger,
      hasAppForm      = false,
      defaultValue    = "200",
      validationOpt   = Some("non-negative-integer"),
      legacyBaseNames = List("oxf.xforms.cache.static-state.size")
    ),
    CuratedPropertyDef(
      key             = "cache-static-state-max-size-bytes",
      category        = "caches",
      baseName        = "oxf.xforms.cache.static-states.max-size-bytes",
      xsType          = XsString,
      hasAppForm      = false,
      defaultValue    = "15%",
      validationOpt   = Some("byte-size-or-percent"),
      legacyBaseNames = List("oxf.xforms.cache.static-state.max-size-bytes")
    ),
    CuratedPropertyDef(
      key             = "cache-static-state-max-idle",
      category        = "caches",
      baseName        = "oxf.xforms.cache.static-states.max-idle",
      xsType          = XsString,
      hasAppForm      = false,
      defaultValue    = "",
      validationOpt   = Some("duration"),
      legacyBaseNames = List("oxf.xforms.cache.static-state.max-idle")
    ),
    CuratedPropertyDef(
      key             = "cache-pipelines-size",
      category        = "caches",
      baseName        = "oxf.core.cache.pipelines.size",
      xsType          = XsInteger,
      hasAppForm      = false,
      defaultValue    = "2000",
      validationOpt   = Some("non-negative-integer"),
      legacyBaseNames = List("oxf.cache.size", "oxf.cache.main.size")
    ),
    CuratedPropertyDef(
      key             = "cache-pipelines-max-size-bytes",
      category        = "caches",
      baseName        = "oxf.core.cache.pipelines.max-size-bytes",
      xsType          = XsString,
      hasAppForm      = false,
      defaultValue    = "10%",
      validationOpt   = Some("byte-size-or-percent"),
      legacyBaseNames = List("oxf.cache.max-size-bytes", "oxf.cache.main.max-size-bytes")
    ),
    CuratedPropertyDef(
      key             = "cache-pipelines-max-idle",
      category        = "caches",
      baseName        = "oxf.core.cache.pipelines.max-idle",
      xsType          = XsString,
      hasAppForm      = false,
      defaultValue    = "",
      validationOpt   = Some("duration"),
      legacyBaseNames = List("oxf.cache.max-idle", "oxf.cache.main.max-idle")
    ),
    CuratedPropertyDef(
      key             = "cache-xpath-size",
      category        = "caches",
      baseName        = "oxf.core.cache.xpath.size",
      xsType          = XsInteger,
      hasAppForm      = false,
      defaultValue    = "20000",
      validationOpt   = Some("non-negative-integer"),
      legacyBaseNames = List("oxf.cache.xpath.size")
    ),
    CuratedPropertyDef(
      key             = "cache-xpath-max-size-bytes",
      category        = "caches",
      baseName        = "oxf.core.cache.xpath.max-size-bytes",
      xsType          = XsString,
      hasAppForm      = false,
      defaultValue    = "5%",
      validationOpt   = Some("byte-size-or-percent"),
      legacyBaseNames = List("oxf.cache.xpath.max-size-bytes")
    ),
    CuratedPropertyDef(
      key             = "cache-xpath-max-idle",
      category        = "caches",
      baseName        = "oxf.core.cache.xpath.max-idle",
      xsType          = XsString,
      hasAppForm      = false,
      defaultValue    = "",
      validationOpt   = Some("duration"),
      legacyBaseNames = List("oxf.cache.xpath.max-idle")
    ),
    CuratedPropertyDef(
      key           = "cache-shared-instances-size",
      category      = "caches",
      baseName      = "oxf.xforms.cache.shared-instances.size",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "200",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "cache-shared-instances-max-size-bytes",
      category      = "caches",
      baseName      = "oxf.xforms.cache.shared-instances.max-size-bytes",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = "5%",
      validationOpt = Some("byte-size-or-percent")
    ),
    CuratedPropertyDef(
      key           = "cache-shared-instances-max-idle",
      category      = "caches",
      baseName      = "oxf.xforms.cache.shared-instances.max-idle",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = "",
      validationOpt = Some("duration")
    ),

    // 2. Navigation Bar
    CuratedPropertyDef(
      key          = "navbar-home-link",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.home-link.enable",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "navbar-admin-menu",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.admin-menu.enable",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "navbar-language-selector",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.language-selector.enable",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "navbar-skip-to-main-content",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.skip-to-main-content.enable",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "navbar-color-scheme-selector",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.color-scheme-selector.enable",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "navbar-share-button",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.share-button.enable",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "navbar-revision-history",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.revision-history.enable",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "navbar-workflow-stage",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.workflow-stage.enable",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "navbar-search-navigation",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.search-navigation.enable",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "navbar-attachment-quota",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.attachment-quota.enable",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),

    // 2. Appearance, Branding & Read-Only Display
    CuratedPropertyDef(
      key          = "style-theme",
      category     = "appearance",
      baseName     = "oxf.fr.style.theme",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "2026"
    ),
    CuratedPropertyDef(
      key          = "global-style-theme",
      category     = "appearance",
      baseName     = "oxf.fr.style.theme",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = "2026"
    ),
    CuratedPropertyDef(
      key          = "color-scheme",
      category     = "appearance",
      baseName     = "oxf.fr.style.color-scheme",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "light"
    ),
    CuratedPropertyDef(
      key          = "html-page-layout",
      category     = "appearance",
      baseName     = "oxf.fr.detail.html-page-layout",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "fixed"
    ),
    CuratedPropertyDef(
      key          = "detail-density",
      category     = "appearance",
      baseName     = "oxf.fr.detail.density",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "comfortable"
    ),
    CuratedPropertyDef(
      key          = "grid-markup",
      category     = "appearance",
      baseName     = "oxf.xforms.xbl.fr.grid.markup",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "css-grid"
    ),
    CuratedPropertyDef(
      key          = "buttons-bar-position",
      category     = "appearance",
      baseName     = "oxf.fr.detail.buttons-bar.position",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles  = true,
      defaultValue = "sticky"
    ),
    CuratedPropertyDef(
      key          = "label-appearance",
      category     = "appearance",
      baseName     = "oxf.fr.detail.label.appearance",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "full"
    ),
    CuratedPropertyDef(
      key          = "hint-appearance",
      category     = "appearance",
      baseName     = "oxf.fr.detail.hint.appearance",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "full"
    ),
    CuratedPropertyDef(
      key          = "static-readonly-hint",
      category     = "appearance",
      baseName     = "oxf.fr.detail.static-readonly-hint",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "static-readonly-alert",
      category     = "appearance",
      baseName     = "oxf.fr.detail.static-readonly-alert",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "static-readonly-required",
      category     = "appearance",
      baseName     = "oxf.fr.detail.static-readonly-required",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "view-show-explanation",
      category     = "appearance",
      baseName     = "oxf.fr.detail.view.show-explanation",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "default-logo-uri",
      category     = "appearance",
      baseName     = "oxf.fr.default-logo.uri",
      xsType       = XsAnyUri,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "/apps/fr/style/orbeon-logo.svg"
    ),
    CuratedPropertyDef(
      key          = "favicon-uri",
      category     = "appearance",
      baseName     = "oxf.fr.favicon.uri",
      xsType       = XsAnyUri,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "/ops/images/orbeon-icon-64.png"
    ),
    CuratedPropertyDef(
      key          = "custom-css-uri",
      category     = "appearance",
      baseName     = "oxf.fr.css.custom.uri",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "custom-js-uri",
      category     = "appearance",
      baseName     = "oxf.fr.js.custom.uri",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "hide-logo",
      category     = "appearance",
      baseName     = "oxf.fr.detail.hide-logo",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "hide-header",
      category     = "appearance",
      baseName     = "oxf.fr.detail.hide-header",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "hide-footer",
      category     = "appearance",
      baseName     = "oxf.fr.detail.hide-footer",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "hide-buttons-bar",
      category     = "appearance",
      baseName     = "oxf.fr.detail.hide-buttons-bar",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "keyboard-shortcuts-show-hints",
      category     = "appearance",
      baseName     = "oxf.fr.keyboard-shortcuts.show-hints",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "section-appearance",
      category     = "appearance",
      baseName     = "oxf.xforms.xbl.fr.section.appearance",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "grid-appearance",
      category     = "appearance",
      baseName     = "oxf.xforms.xbl.fr.grid.appearance",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "calculated-value-appearance",
      category     = "appearance",
      baseName     = "oxf.xforms.xbl.fr.calculated-value.appearance",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "detail-show-thumbnail",
      category     = "appearance",
      baseName     = "oxf.fr.detail.show-thumbnail",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),

    // 3. Detail Page / Form Options
    CuratedPropertyDef(
      key           = "autosave-delay",
      category      = "detail",
      baseName      = "oxf.fr.detail.autosave-delay",
      xsType        = XsInteger,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "5000",
      validationOpt = Some("autosave-delay")
    ),
    CuratedPropertyDef(
      key          = "data-migration",
      category     = "detail",
      baseName     = "oxf.fr.detail.data-migration",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "enabled"
    ),
    CuratedPropertyDef(
      key          = "grid-tab-order",
      category     = "detail",
      baseName     = "oxf.xforms.xbl.fr.grid.tab-order",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "rows"
    ),
    CuratedPropertyDef(
      key          = "initial-focus",
      category     = "detail",
      baseName     = "oxf.fr.detail.initial-focus",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "automatic-hints",
      category     = "detail",
      baseName     = "oxf.fr.detail.hint.automatic",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "error-summary",
      category     = "detail",
      baseName     = "oxf.fr.detail.error-summary",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "bottom"
    ),
    CuratedPropertyDef(
      key           = "error-summary-page-size",
      category      = "detail",
      baseName      = "oxf.xforms.xbl.fr.error-summary.page-size",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "20",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key          = "error-summary-visit-value-changed",
      category     = "detail",
      baseName     = "oxf.xforms.xbl.fr.error-summary.visit-value-changed",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "error-summary-visit-invalid",
      category     = "detail",
      baseName     = "oxf.xforms.xbl.fr.error-summary.visit-invalid",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key             = "captcha-component",
      category        = "captcha",
      baseName        = "oxf.fr.detail.captcha.component",
      xsType          = XsString,
      hasAppForm      = true,
      hasProfiles     = true,
      defaultValue    = "",
      legacyBaseNames = List("oxf.fr.detail.captcha")
    ),
    CuratedPropertyDef(
      key          = "captcha-location",
      category     = "captcha",
      baseName     = "oxf.fr.detail.captcha.location",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "form-bottom"
    ),
    CuratedPropertyDef(
      key           = "captcha-visible",
      category      = "captcha",
      baseName      = "oxf.fr.detail.captcha.visible",
      xsType        = XsString,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "true",
      validationOpt = Some("xpath2-or-avt")
    ),
    CuratedPropertyDef(
      key                  = "recaptcha-v2-public-key",
      category             = "captcha",
      baseName             = "oxf.xforms.xbl.fr.recaptcha.v2.public-key",
      xsType               = XsString,
      hasAppForm           = true,
      hasProfiles          = true,
      defaultValue         = "",
      legacyBaseNames      = List("oxf.xforms.xbl.fr.recaptcha.public-key"),
      acceptBareGlobalName = true
    ),
    CuratedPropertyDef(
      key                  = "recaptcha-v3-public-key",
      category             = "captcha",
      baseName             = "oxf.xforms.xbl.fr.recaptcha.v3.public-key",
      xsType               = XsString,
      hasAppForm           = true,
      hasProfiles          = true,
      defaultValue         = "",
      acceptBareGlobalName = true
    ),
    CuratedPropertyDef(
      key                  = "recaptcha-v3-score-threshold",
      category             = "captcha",
      baseName             = "oxf.xforms.xbl.fr.recaptcha.v3.score-threshold",
      xsType               = XsString,
      hasAppForm           = true,
      hasProfiles          = true,
      defaultValue         = "0.5",
      validationOpt        = Some("unit-interval"),
      acceptBareGlobalName = true
    ),
    CuratedPropertyDef(
      key                  = "recaptcha-theme",
      category             = "captcha",
      baseName             = "oxf.xforms.xbl.fr.recaptcha.theme",
      xsType               = XsString,
      hasAppForm           = true,
      hasProfiles          = true,
      defaultValue         = "light",
      acceptBareGlobalName = true
    ),
    CuratedPropertyDef(
      key                  = "friendly-captcha-public-key",
      category             = "captcha",
      baseName             = "oxf.xforms.xbl.fr.friendly-captcha.public-key",
      xsType               = XsString,
      hasAppForm           = true,
      hasProfiles          = true,
      defaultValue         = "",
      acceptBareGlobalName = true
    ),
    CuratedPropertyDef(
      key                  = "friendly-captcha-start-mode",
      category             = "captcha",
      baseName             = "oxf.xforms.xbl.fr.friendly-captcha.start-mode",
      xsType               = XsString,
      hasAppForm           = true,
      hasProfiles          = true,
      defaultValue         = "auto",
      acceptBareGlobalName = true
    ),
    CuratedPropertyDef(
      key                  = "friendly-captcha-script-url",
      category             = "captcha",
      baseName             = "oxf.xforms.xbl.fr.friendly-captcha.script-url",
      xsType               = XsString,
      hasAppForm           = true,
      hasProfiles          = true,
      defaultValue         = "https://cdn.jsdelivr.net/npm/friendly-challenge@0.9.16/widget.min.js",
      acceptBareGlobalName = true
    ),
    CuratedPropertyDef(
      key                  = "friendly-captcha-server-endpoint",
      category             = "captcha",
      baseName             = "oxf.xforms.xbl.fr.friendly-captcha.server-endpoint",
      xsType               = XsString,
      hasAppForm           = true,
      hasProfiles          = true,
      defaultValue         = "",
      acceptBareGlobalName = true
    ),
    CuratedPropertyDef(
      key                  = "friendly-captcha-client-endpoint",
      category             = "captcha",
      baseName             = "oxf.xforms.xbl.fr.friendly-captcha.client-endpoint",
      xsType               = XsString,
      hasAppForm           = true,
      hasProfiles          = true,
      defaultValue         = "",
      acceptBareGlobalName = true
    ),
    CuratedPropertyDef(
      key          = "detail-ai-enable",
      category     = "detail",
      baseName     = "oxf.fr.detail.ai.enable",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles  = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "singleton-enabled",
      category     = "detail",
      baseName     = "oxf.fr.detail.singleton.enabled",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "singleton-if-one-exists",
      category     = "detail",
      baseName     = "oxf.fr.detail.singleton.if-one-exists",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "open"
    ),
    CuratedPropertyDef(
      key           = "toc-min-sections",
      category      = "detail",
      baseName      = "oxf.fr.detail.toc.min-sections",
      xsType        = XsInteger,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "-2",
      validationOpt = Some("toc-min-sections")
    ),
    CuratedPropertyDef(
      key          = "toc-position",
      category     = "detail",
      baseName     = "oxf.fr.detail.toc.position",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "top"
    ),
    CuratedPropertyDef(
      key          = "toc-modes",
      category     = "detail",
      baseName     = "oxf.fr.detail.toc.modes",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "new edit view"
    ),
    CuratedPropertyDef(
      key          = "messages-appearance",
      category     = "detail",
      baseName     = "oxf.fr.detail.messages.appearance",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "toast"
    ),
    CuratedPropertyDef(
      key          = "messages-position",
      category     = "detail",
      baseName     = "oxf.fr.detail.messages.position",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "top-right"
    ),
    CuratedPropertyDef(
      key           = "messages-delay",
      category      = "detail",
      baseName      = "oxf.fr.detail.messages.delay",
      xsType        = XsInteger,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "10000",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key          = "lease-enabled",
      category     = "lease",
      baseName     = "oxf.fr.detail.lease.enabled",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key           = "lease-duration",
      category      = "lease",
      baseName      = "oxf.fr.detail.lease.duration.*",
      xsType        = XsInteger,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "10",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "lease-renew-threshold",
      category      = "lease",
      baseName      = "oxf.fr.detail.lease.renew-threshold",
      xsType        = XsInteger,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "1",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "lease-alert-threshold",
      category      = "lease",
      baseName      = "oxf.fr.detail.lease.alert-threshold",
      xsType        = XsInteger,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "2",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key          = "session-expiration-dialog-enabled",
      category     = "detail",
      baseName     = "oxf.fr.detail.session-expiration-dialog.enabled",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key           = "session-expiration-trigger",
      category      = "detail",
      baseName      = "oxf.xforms.session-expiration.trigger",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "80",
      validationOpt = Some("percentage-1-to-100")
    ),
    CuratedPropertyDef(
      key           = "session-expiration-margin",
      category      = "detail",
      baseName      = "oxf.xforms.session-expiration.margin",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "10",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "available-from-datetime",
      category      = "detail",
      baseName      = "oxf.fr.detail.available-from.dateTime",
      xsType        = XsString,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("optional-datetime")
    ),
    CuratedPropertyDef(
      key           = "available-to-datetime",
      category      = "detail",
      baseName      = "oxf.fr.detail.available-to.dateTime",
      xsType        = XsString,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("optional-datetime")
    ),
    CuratedPropertyDef(
      key           = "warn-when-data-unsafe",
      category      = "detail",
      baseName      = "oxf.fr.detail.warn-when-data-unsafe",
      xsType        = XsString,
      hasAppForm    = true,
      hasProfiles  = true,
      defaultValue  = "true",
      validationOpt = Some("xpath2-or-avt")
    ),
    CuratedPropertyDef(
      key          = "validate-selection-controls-choices",
      category     = "detail",
      baseName     = "oxf.fr.detail.validate-selection-controls-choices",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "section-collapsible",
      category     = "detail",
      baseName     = "oxf.xforms.xbl.fr.section.collapsible",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "section-animate",
      category     = "detail",
      baseName     = "oxf.xforms.xbl.fr.section.animate",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "section-insert",
      category     = "detail",
      baseName     = "oxf.xforms.xbl.fr.section.insert",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "index"
    ),
    CuratedPropertyDef(
      key          = "grid-insert",
      category     = "detail",
      baseName     = "oxf.xforms.xbl.fr.grid.insert",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "index"
    ),
    CuratedPropertyDef(
      key           = "attachment-max-size-per-file",
      category      = "attachments",
      baseName      = "oxf.fr.detail.attachment.max-size-per-file",
      xsType        = XsString,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("attachment-max-size")
    ),
    CuratedPropertyDef(
      key           = "attachment-max-size-aggregate-per-control",
      category      = "attachments",
      baseName      = "oxf.fr.detail.attachment.max-size-aggregate-per-control",
      xsType        = XsString,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("attachment-max-size")
    ),
    CuratedPropertyDef(
      key           = "attachment-max-size-aggregate-per-form",
      category      = "attachments",
      baseName      = "oxf.fr.detail.attachment.max-size-aggregate-per-form",
      xsType        = XsString,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("attachment-max-size")
    ),
    CuratedPropertyDef(
      key           = "attachment-max-files-per-control",
      category      = "attachments",
      baseName      = "oxf.fr.detail.attachment.max-files-per-control",
      xsType        = XsString,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("attachment-max-files")
    ),
    CuratedPropertyDef(
      key          = "attachment-mediatypes",
      category     = "attachments",
      baseName     = "oxf.fr.detail.attachment.mediatypes",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "*/*"
    ),
    CuratedPropertyDef(
      key          = "upload-reject-empty-files",
      category     = "attachments",
      baseName     = "oxf.fr.upload.reject-empty-files",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),

    // 4. Wizard
    CuratedPropertyDef(
      key          = "wizard-view",
      category     = "wizard",
      baseName     = "oxf.fr.detail.view.appearance",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "full"
    ),
    CuratedPropertyDef(
      key          = "wizard-mode",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.validate",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "free"
    ),
    CuratedPropertyDef(
      key          = "wizard-subsections-nav",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.subsections-nav",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "wizard-subsections-toc",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.subsections-toc",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "active"
    ),
    CuratedPropertyDef(
      key          = "wizard-toc-position",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.toc.position",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "left"
    ),
    CuratedPropertyDef(
      key          = "wizard-section-status",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.section-status",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "wizard-allow-url-param",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.allow-url-param",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "wizard-update-url-param",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.update-url-param",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "wizard-visit-on-page-change",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.visit-on-page-change",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "always"
    ),

    // 5. Formulas
    CuratedPropertyDef(
      key          = "readonly-disable-calculate",
      category     = "formulas",
      baseName     = "oxf.fr.detail.readonly.disable-calculate",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "nonrelevant",
      category     = "formulas",
      baseName     = "oxf.fr.detail.nonrelevant",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "keep"
    ),
    CuratedPropertyDef(
      key          = "analysis-calculate",
      category     = "formulas",
      baseName     = "oxf.xforms.analysis.calculate",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "formula-allowed-functions",
      category     = "formulas",
      baseName     = "oxf.fr.detail.formula.allowed-functions",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),

    // 6. Summary, Landing, Home & Import/Export
    CuratedPropertyDef(
      key           = "summary-page-size",
      category      = "summary",
      baseName      = "oxf.fr.summary.page-size",
      xsType        = XsInteger,
      hasAppForm    = true,
      defaultValue  = "20",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key          = "summary-buttons",
      category     = "summary",
      baseName     = "oxf.fr.summary.buttons",
      xsType       = XsString,
      hasAppForm   = true,
      defaultValue = "home review pdf delete duplicate excel-export-with-search new"
    ),
    CuratedPropertyDef(
      key          = "summary-show-created",
      category     = "summary",
      baseName     = "oxf.fr.summary.show-created",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "summary-show-last-modified",
      category     = "summary",
      baseName     = "oxf.fr.summary.show-last-modified",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "summary-show-workflow-stage",
      category     = "summary",
      baseName     = "oxf.fr.summary.show-workflow-stage",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "summary-show-created-by",
      category     = "summary",
      baseName     = "oxf.fr.summary.show-created-by",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "summary-show-last-modified-by",
      category     = "summary",
      baseName     = "oxf.fr.summary.show-last-modified-by",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "summary-show-version-selector",
      category     = "summary",
      baseName     = "oxf.fr.summary.show-version-selector",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "summary-new-form-version",
      category     = "summary",
      baseName     = "oxf.fr.summary.new.form-version",
      xsType       = XsString,
      hasAppForm   = true,
      defaultValue = "current"
    ),
    CuratedPropertyDef(
      key          = "summary-search-options-opened-on-load",
      category     = "summary",
      baseName     = "oxf.fr.summary.search-options-opened-on-load",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "summary-show-thumbnail",
      category     = "summary",
      baseName     = "oxf.fr.summary.show-thumbnail",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "summary-bulk-processes",
      category     = "summary",
      baseName     = "oxf.fr.summary.bulk-processes",
      xsType       = XsString,
      hasAppForm   = true,
      defaultValue = ""
    ),
    // 7. Landing Page
    CuratedPropertyDef(
      key           = "landing-page-size",
      category      = "landing",
      baseName      = "oxf.fr.landing.page-size",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "24",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key          = "landing-default-tab",
      category     = "landing",
      baseName     = "oxf.fr.landing.default-tab",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = "auto"
    ),
    CuratedPropertyDef(
      key           = "landing-cards",
      category      = "landing",
      baseName      = "oxf.fr.landing.cards",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = LandingCardsJSON.serializeToJson(LandingCardsJSON.DefaultCards).spaces2,
      validationOpt = Some("landing-cards")
    ),

    // 8. Admin Page
    CuratedPropertyDef(
      key          = "forms-admin-roles",
      category     = "admin",
      baseName     = "oxf.fr.forms-admin.roles",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key           = "home-page-size",
      category      = "admin",
      baseName      = "oxf.fr.home.page-size",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "20",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key          = "home-table-link-to",
      category     = "admin",
      baseName     = "oxf.fr.home.table.link-to",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = "summary new"
    ),
    CuratedPropertyDef(
      key          = "home-search-options-opened-on-load",
      category     = "admin",
      baseName     = "oxf.fr.home.search-options-opened-on-load",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key           = "home-remote-servers",
      category      = "admin",
      baseName      = "oxf.fr.home.remote-servers",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = "[]",
      validationOpt = Some("remote-servers-json")
    ),
    CuratedPropertyDef(
      key          = "analytics-enable",
      category     = "admin",
      baseName     = "oxf.fr.analytics.enable",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "analytics-roles",
      category     = "admin",
      baseName     = "oxf.fr.analytics.roles",
      xsType       = XsString,
      hasAppForm   = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "analytics-show-usernames",
      category     = "admin",
      baseName     = "oxf.fr.analytics.show-usernames",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key           = "analytics-max-active-sessions",
      category      = "admin",
      baseName      = "oxf.fr.analytics.max-active-sessions",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "20000",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key           = "analytics-max-recent-sessions",
      category      = "admin",
      baseName      = "oxf.fr.analytics.max-recent-sessions",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "500",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key          = "console-roles",
      category     = "admin",
      baseName     = "oxf.fr.console.roles",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "console-history-enable",
      category     = "admin",
      baseName     = "oxf.fr.console.history.enable",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key           = "console-history-sample-interval",
      category      = "admin",
      baseName      = "oxf.fr.console.history.sample-interval",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = "15s",
      validationOpt = Some("sample-interval")
    ),

    // 9. Import & Export Pages
    CuratedPropertyDef(
      key          = "export-page-enable",
      category     = "import",
      baseName     = "oxf.fr.export.page.enable",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "import-allow-invalid-documents",
      category     = "import",
      baseName     = "oxf.fr.import.allow-invalid-documents",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "import-allow-delete-existing-records",
      category     = "import",
      baseName     = "oxf.fr.import.allow-delete-existing-records",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "import-restrict-to-latest-version",
      category     = "import",
      baseName     = "oxf.fr.import.restrict-to-latest-version",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "import-allowed-formats",
      category     = "import",
      baseName     = "oxf.fr.import.allowed-formats",
      xsType       = XsString,
      hasAppForm   = true,
      defaultValue = "excel-headings xml-form-structure-and-data"
    ),
    CuratedPropertyDef(
      key          = "import-show-app-form-names",
      category     = "import",
      baseName     = "oxf.fr.import.show-app-form-names",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "import-buttons",
      category     = "import",
      baseName     = "oxf.fr.import.buttons",
      xsType       = XsString,
      hasAppForm   = true,
      defaultValue = "home summary close"
    ),

    // 7. PDF
    CuratedPropertyDef(
      key          = "rendered-page-orientation",
      category     = "pdf",
      baseName     = "oxf.fr.detail.rendered-page-orientation",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "portrait"
    ),
    CuratedPropertyDef(
      key          = "rendered-page-size",
      category     = "pdf",
      baseName     = "oxf.fr.detail.rendered-page-size",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "letter"
    ),
    CuratedPropertyDef(
      key           = "pdf-filename",
      category      = "pdf",
      baseName      = "oxf.fr.detail.pdf.filename",
      xsType        = XsString,
      hasAppForm    = true,
      hasProfiles  = true,
      defaultValue  = "concat(fr:form-title(), ' - ', substring(fr:document-id(), 1, 16), '.pdf')",
      validationOpt = Some("xpath2")
    ),
    CuratedPropertyDef(
      key          = "pdf-accessibility",
      category     = "pdf",
      baseName     = "oxf.fr.pdf.accessibility",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "pdf-a",
      category     = "pdf",
      baseName     = "oxf.fr.pdf.pdf/a",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = "none"
    ),
    CuratedPropertyDef(
      key          = "pdf-color-mode",
      category     = "pdf",
      baseName     = "oxf.fr.detail.pdf.color-mode",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "black-and-white"
    ),
    CuratedPropertyDef(
      key          = "pdf-hyperlinks",
      category     = "pdf",
      baseName     = "oxf.fr.detail.pdf.hyperlinks",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "pdf-barcode",
      category     = "pdf",
      baseName     = "oxf.fr.detail.pdf.barcode",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "pdf-disable-if-invalid",
      category     = "pdf",
      baseName     = "oxf.fr.detail.pdf.disable-if-invalid",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key           = "pdf-long-content-threshold",
      category      = "pdf",
      baseName      = "oxf.fr.detail.pdf.long-content-threshold",
      xsType        = XsInteger,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "512",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "pdf-jpeg-compression",
      category      = "pdf",
      baseName      = "oxf.fr.pdf.jpeg.compression",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = "0.9",
      validationOpt = Some("unit-interval")
    ),
    CuratedPropertyDef(
      key          = "pdf-font-family",
      category     = "pdf",
      baseName     = "oxf.fr.pdf.font.family.inter",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = "Helvetica Neue"
    ),
    CuratedPropertyDef(
      key          = "pdf-template-font-paths",
      category     = "pdf",
      baseName     = "oxf.fr.pdf.template.font.paths",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key           = "pdf-header-footer",
      category      = "pdf",
      baseName      = "oxf.fr.detail.pdf.header-footer",
      xsType        = XsString,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("pdf-header-footer-json")
    ),

    // 8. Email
    CuratedPropertyDef(
      key          = "email-transport",
      category     = "email",
      baseName     = "oxf.fr.email.transport",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "smtp"
    ),
    CuratedPropertyDef(
      key          = "email-smtp-host",
      category     = "email",
      baseName     = "oxf.fr.email.smtp.host",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key           = "email-smtp-port",
      category      = "email",
      baseName      = "oxf.fr.email.smtp.port",
      xsType        = XsString,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("optional-port")
    ),
    CuratedPropertyDef(
      key          = "email-smtp-username",
      category     = "email",
      baseName     = "oxf.fr.email.smtp.username",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "email-smtp-encryption",
      category     = "email",
      baseName     = "oxf.fr.email.smtp.encryption",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "email-from",
      category     = "email",
      baseName     = "oxf.fr.email.from",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "email-reply-to",
      category     = "email",
      baseName     = "oxf.fr.email.reply-to",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "email-to",
      category     = "email",
      baseName     = "oxf.fr.email.to",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "email-cc",
      category     = "email",
      baseName     = "oxf.fr.email.cc",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "email-bcc",
      category     = "email",
      baseName     = "oxf.fr.email.bcc",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "email-attach-pdf",
      category     = "email",
      baseName     = "oxf.fr.email.attach-pdf",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "email-attach-xml",
      category     = "email",
      baseName     = "oxf.fr.email.attach-xml",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "email-attach-tiff",
      category     = "email",
      baseName     = "oxf.fr.email.attach-tiff",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "email-attach-excel",
      category     = "email",
      baseName     = "oxf.fr.email.attach-excel-with-named-ranges",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "email-attach-xml-export",
      category     = "email",
      baseName     = "oxf.fr.email.attach-xml-form-structure-and-data",
      xsType       = XsBoolean,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "email-attach-files",
      category     = "email",
      baseName     = "oxf.fr.email.attach-files",
      xsType       = XsString,
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "all"
    ),

    // 9. Form Builder
    CuratedPropertyDef(
      key          = "fb-menu-controls",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.controls",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-schema",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.schema",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-pdf",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.pdf",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-check-form",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.check-form",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-edit-source",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.edit-source",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-permissions",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.permissions",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-email",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.email",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-confirmation",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.confirmation",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-messages",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.messages",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-buttons",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.buttons",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-processes",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.processes",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-services-http",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.services.http",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-services-database",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.services.database",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-actions",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.actions",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-form-title-required",
      category     = "form-builder",
      baseName     = "oxf.fb.form-title.required",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "fb-form-description-required",
      category     = "form-builder",
      baseName     = "oxf.fb.form-description.required",
      xsType       = XsBoolean,
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "fb-publish-version",
      category     = "form-builder",
      baseName     = "oxf.fb.publish.version",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = "default-to-select"
    ),
    CuratedPropertyDef(
      key          = "fb-metadata-logo",
      category     = "form-builder",
      baseName     = "oxf.fb.metadata.logo",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-permissions-token",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.permissions.token",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-permissions-owner-group",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.permissions.owner-group",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-permissions-list",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.permissions.list",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-new-form-wizard-steps",
      category     = "form-builder",
      baseName     = "oxf.fb.new-form.wizard-steps",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = "templates general-settings"
    ),
    CuratedPropertyDef(
      key           = "fb-section-close",
      category      = "form-builder",
      baseName      = "oxf.fb.section.close",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "100",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "preview-devices",
      category      = "form-builder",
      baseName      = "oxf.fr.preview.devices",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = DefaultPreviewDevicesJson,
      validationOpt = Some("preview-devices-json")
    ),
    // 9a. AI Assistant Proxies (Form Builder & Form Runner)
    CuratedPropertyDef(
      key          = "fb-ai-proxy-enable",
      category     = "ai",
      baseName     = "oxf.fb.ai.proxy.enable",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "fb-ai-allow-user-api-key",
      category     = "ai",
      baseName     = "oxf.fb.ai.allow-user-api-key",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-ai-proxy-endpoint",
      category     = "ai",
      baseName     = "oxf.fb.ai.proxy.endpoint",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
    ),
    CuratedPropertyDef(
      key          = "fb-ai-proxy-model",
      category     = "ai",
      baseName     = "oxf.fb.ai.proxy.model",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = "gemini-3.8-flash"
    ),
    CuratedPropertyDef(
      key           = "fb-ai-rate-limit-per-client-hour",
      category      = "ai",
      baseName      = "oxf.fb.ai.proxy.rate-limit.per-client-per-hour",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "60",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "fb-ai-rate-limit-global-day",
      category      = "ai",
      baseName      = "oxf.fb.ai.proxy.rate-limit.global-per-day",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "1000",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "fb-ai-token-limit-per-client-hour",
      category      = "ai",
      baseName      = "oxf.fb.ai.proxy.token-limit.per-client-per-hour",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "50000",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "fb-ai-token-limit-global-day",
      category      = "ai",
      baseName      = "oxf.fb.ai.proxy.token-limit.global-per-day",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "1000000",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "fb-ai-max-request-bytes",
      category      = "ai",
      baseName      = "oxf.fb.ai.proxy.max-request-bytes",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "131072",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key           = "fb-ai-max-messages",
      category      = "ai",
      baseName      = "oxf.fb.ai.proxy.max-messages",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "80",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key           = "fb-ai-max-completion-tokens",
      category      = "ai",
      baseName      = "oxf.fb.ai.proxy.max-completion-tokens",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "2048",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key           = "fb-ai-max-tool-turns",
      category      = "ai",
      baseName      = "oxf.fb.ai.proxy.max-tool-turns",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "25",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key          = "fb-ai-captcha-public-key",
      category     = "ai",
      baseName     = "oxf.fb.ai.proxy.friendly-captcha.public-key",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key           = "fb-ai-captcha-max-requests",
      category      = "ai",
      baseName      = "oxf.fb.ai.proxy.friendly-captcha.max-requests-per-grant",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "30",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key          = "fr-ai-proxy-enable",
      category     = "ai",
      baseName     = "oxf.fr.ai.proxy.enable",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "fr-ai-allow-user-api-key",
      category     = "ai",
      baseName     = "oxf.fr.ai.allow-user-api-key",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fr-ai-proxy-endpoint",
      category     = "ai",
      baseName     = "oxf.fr.ai.proxy.endpoint",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
    ),
    CuratedPropertyDef(
      key          = "fr-ai-proxy-model",
      category     = "ai",
      baseName     = "oxf.fr.ai.proxy.model",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = "gemini-3.8-flash"
    ),
    CuratedPropertyDef(
      key           = "fr-ai-rate-limit-per-client-hour",
      category      = "ai",
      baseName      = "oxf.fr.ai.proxy.rate-limit.per-client-per-hour",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "60",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "fr-ai-rate-limit-global-day",
      category      = "ai",
      baseName      = "oxf.fr.ai.proxy.rate-limit.global-per-day",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "1000",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "fr-ai-token-limit-per-client-hour",
      category      = "ai",
      baseName      = "oxf.fr.ai.proxy.token-limit.per-client-per-hour",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "50000",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "fr-ai-token-limit-global-day",
      category      = "ai",
      baseName      = "oxf.fr.ai.proxy.token-limit.global-per-day",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "1000000",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "fr-ai-max-request-bytes",
      category      = "ai",
      baseName      = "oxf.fr.ai.proxy.max-request-bytes",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "131072",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key           = "fr-ai-max-messages",
      category      = "ai",
      baseName      = "oxf.fr.ai.proxy.max-messages",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "80",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key           = "fr-ai-max-completion-tokens",
      category      = "ai",
      baseName      = "oxf.fr.ai.proxy.max-completion-tokens",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "2048",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key           = "fr-ai-max-tool-turns",
      category      = "ai",
      baseName      = "oxf.fr.ai.proxy.max-tool-turns",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "25",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key          = "fr-ai-captcha-public-key",
      category     = "ai",
      baseName     = "oxf.fr.ai.proxy.friendly-captcha.public-key",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key           = "fr-ai-captcha-max-requests",
      category      = "ai",
      baseName      = "oxf.fr.ai.proxy.friendly-captcha.max-requests-per-grant",
      xsType        = XsInteger,
      hasAppForm    = false,
      defaultValue  = "30",
      validationOpt = Some("positive-integer")
    ),

    // 9b. Model Context Protocol (MCP)
    CuratedPropertyDef(
      key             = "fb-mcp-enable",
      category        = "mcp",
      baseName        = "oxf.fr.mcp.builder.enable",
      xsType          = XsBoolean,
      hasAppForm      = false,
      defaultValue    = "false",
      legacyBaseNames = List("oxf.fb.mcp.enable")
    ),
    CuratedPropertyDef(
      key             = "fb-mcp-token-enable",
      category        = "mcp",
      baseName        = "oxf.fr.mcp.builder.token.enable",
      xsType          = XsBoolean,
      hasAppForm      = false,
      defaultValue    = "true",
      legacyBaseNames = List("oxf.fb.mcp.token.enable")
    ),
    CuratedPropertyDef(
      key             = "fr-mcp-enable",
      category        = "mcp",
      baseName        = "oxf.fr.mcp.runner.enable",
      xsType          = XsBoolean,
      hasAppForm      = false,
      defaultValue    = "false",
      legacyBaseNames = List("oxf.fr.mcp.enable")
    ),
    CuratedPropertyDef(
      key             = "fr-mcp-token-enable",
      category        = "mcp",
      baseName        = "oxf.fr.mcp.runner.token.enable",
      xsType          = XsBoolean,
      hasAppForm      = false,
      defaultValue    = "true",
      legacyBaseNames = List("oxf.fr.mcp.token.enable")
    ),
    CuratedPropertyDef(
      key             = "mcp-token-validity",
      category        = "mcp",
      baseName        = "oxf.fr.mcp.token.validity",
      xsType          = XsInteger,
      hasAppForm      = false,
      defaultValue    = "10080",
      validationOpt   = Some("non-negative-integer"),
      legacyBaseNames = List("oxf.fb.mcp.token.validity")
    ),

    // 10. Global Input / Output Formats
    CuratedPropertyDef(
      key          = "format-input-date",
      category     = "formats",
      baseName     = "oxf.xforms.format.input.date",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = "[M]/[D]/[Y]"
    ),
    CuratedPropertyDef(
      key          = "format-input-time",
      category     = "formats",
      baseName     = "oxf.xforms.format.input.time",
      xsType       = XsString,
      hasAppForm   = false,
      defaultValue = "[h]:[m]:[s] [P,*-2]"
    ),
    CuratedPropertyDef(
      key           = "format-output-date",
      category      = "formats",
      baseName      = "oxf.xforms.format.output.date",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = "if (. castable as xs:date) then format-date(xs:date(.), '[M]/[D]/[Y]', xxf:lang(), (), ()) else .",
      validationOpt = Some("xpath2")
    ),
    CuratedPropertyDef(
      key           = "format-output-datetime",
      category      = "formats",
      baseName      = "oxf.xforms.format.output.dateTime",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = "if (. castable as xs:dateTime) then format-dateTime(xs:dateTime(.), '[M]/[D]/[Y] [h]:[m]:[s] [P,*-2]', xxf:lang(), (), ()) else .",
      validationOpt = Some("xpath2")
    ),
    CuratedPropertyDef(
      key           = "format-output-time",
      category      = "formats",
      baseName      = "oxf.xforms.format.output.time",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = "if (. castable as xs:time) then format-time(xs:time(.), '[h]:[m]:[s] [P,*-2]', xxf:lang(), (), ()) else .",
      validationOpt = Some("xpath2")
    ),
    CuratedPropertyDef(
      key           = "format-output-decimal",
      category      = "formats",
      baseName      = "oxf.xforms.format.output.decimal",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = "if (. castable as xs:decimal) then format-number(xs:decimal(.),'#,##0.00') else .",
      validationOpt = Some("xpath2")
    ),
    CuratedPropertyDef(
      key           = "format-output-integer",
      category      = "formats",
      baseName      = "oxf.xforms.format.output.integer",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = "if (. castable as xs:integer) then format-number(xs:integer(.),'#,##0') else .",
      validationOpt = Some("xpath2")
    ),

    // 11. Authentication & Security
    CuratedPropertyDef(
      key          = "auth-user-menu-enable",
      category     = "security",
      baseName     = "oxf.fr.authentication.user-menu.enable",
      xsType       = XsBoolean,
      hasAppForm   = false,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key           = "auth-user-menu-uri-login",
      category      = "security",
      baseName      = "oxf.fr.authentication.user-menu.uri.login",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = "/fr/auth?source={(xxf:get-request-parameter('source'), xxf:get-request-path())[1]}",
      validationOpt = Some("xpath2-avt")
    ),
    CuratedPropertyDef(
      key           = "auth-user-menu-uri-logout",
      category      = "security",
      baseName      = "oxf.fr.authentication.user-menu.uri.logout",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = "/fr/logout?source={xxf:get-request-path()}",
      validationOpt = Some("xpath2-avt")
    ),
    CuratedPropertyDef(
      key           = "auth-user-menu-uri-register",
      category      = "security",
      baseName      = "oxf.fr.authentication.user-menu.uri.register",
      xsType        = XsString,
      hasAppForm    = false,
      defaultValue  = "",
      validationOpt = Some("xpath2-avt")
    ),
    CuratedPropertyDef(
      key           = "permissions",
      category      = "security",
      baseName      = "oxf.fr.permissions",
      xsType        = XsString,
      hasAppForm    = true,
      defaultValue  = "",
      validationOpt = Some("permissions-json")
    ),
    CuratedPropertyDef(
      key           = "access-token-validity",
      category      = "security",
      baseName      = "oxf.fr.access-token.validity",
      xsType        = XsInteger,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "0",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "state-token-validity",
      category      = "security",
      baseName      = "oxf.fr.state-token.validity",
      xsType        = XsInteger,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "15",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "database-services-enable",
      category      = "security",
      baseName      = "oxf.fr.service.database.enable",
      xsType        = XsBoolean,
      hasAppForm    = true,
      defaultValue  = "false"
    ),
    CuratedPropertyDef(
      key           = "database-services-datasources",
      category      = "security",
      baseName      = "oxf.fr.service.database.datasources",
      xsType        = XsString,
      hasAppForm    = true,
      defaultValue  = "",
      validationOpt = Some("database-service-datasources")
    ),
    CuratedPropertyDef(
      key           = "http-services-allowed-urls",
      category      = "security",
      baseName      = "oxf.fr.service.http.allowed-urls",
      xsType        = XsString,
      hasAppForm    = true,
      defaultValue  = "",
      validationOpt = Some("http-service-allowed-urls")
    ),
    CuratedPropertyDef(
      key           = "allowed-processes",
      category      = "security",
      baseName      = "oxf.fr.detail.process.allowed-processes",
      xsType        = XsString,
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("allowed-processes")
    )
  )

  private val CuratedByGlobalName: Map[String, CuratedPropertyDef] =
    CuratedProperties.flatMap(c => (c.globalPropertyName :: c.legacyGlobalPropertyNames).map(_ -> c)).toMap

  private val CuratedAppFormList: List[CuratedPropertyDef] =
    CuratedProperties.filter(_.hasAppForm).sortBy(-_.baseName.length)

  private[fr] val StandardNamespacePrefixes: Set[String] =
    Set("", "xml", "xs")

  private[fr] val StandardPropertyNamespaces: List[(String, String)] = List(
    "xs"    -> XMLConstants.XSD_URI,
    "oxf"   -> "http://www.orbeon.com/oxf/processors",
    "fn"    -> "http://www.w3.org/2005/xpath-functions",
    "math"  -> "http://www.w3.org/2005/xpath-functions/math",
    "map"   -> "http://www.w3.org/2005/xpath-functions/map",
    "array" -> "http://www.w3.org/2005/xpath-functions/array",
    "xh"    -> XMLConstants.XHTML_NAMESPACE_URI,
    "xf"    -> "http://www.w3.org/2002/xforms",
    "xxf"   -> "http://orbeon.org/oxf/xml/xforms",
    "exf"   -> "http://www.exforms.org/exf/1-0",
    "xbl"   -> "http://www.w3.org/ns/xbl",
    "xxbl"  -> "http://orbeon.org/oxf/xml/xbl",
    "fr"    -> "http://orbeon.org/oxf/xml/form-runner",
    "fb"    -> "http://orbeon.org/oxf/xml/form-builder",
    "frf"   -> "java:org.orbeon.oxf.fr.FormRunner",
    "saxon" -> "http://saxon.sf.net/"
  )

  // Without the theme editor, the properties of the themes stay custom properties, and the page shows them as such
  def propertiesDomToConfigurationDom(propertiesDoc: Document, withThemes: Boolean = isThemeEditorEnabled()): Document = {
    val rootOpt = Option(propertiesDoc.getRootElement)
    val catalog = ControlSettingsSupport.currentCatalog()

    val globalCuratedValues    = mutable.Map.empty[String, String]
    val globalCuratedLegacy    = mutable.Set.empty[String]
    val globalDetailButtons    = new DetailButtonsScopeState
    val globalResourceValues   = mutable.LinkedHashMap.empty[ResourceOverrideKey, String]
    val globalResourceHtml     = mutable.Map.empty[ResourceOverrideKey, Boolean]
    val globalProcesses        = mutable.LinkedHashMap.empty[String, String]
    val globalControlSettings  = mutable.LinkedHashMap.empty[String, mutable.LinkedHashMap[QName, (String, Boolean)]]
    val styleThemes            = mutable.LinkedHashMap.empty[String, StyleThemeState]
    val s3Configs              = mutable.LinkedHashMap.empty[String, S3ConfigState]
    val systemSecretEnvelopes  = mutable.Map.empty[String, (String, String)]
    val globalScopedSecrets    = mutable.Map.empty[String, (String, String)]
    val globalSecrets          = mutable.ListBuffer.empty[SecretEntry]
    val appFormOverrides       = mutable.LinkedHashMap.empty[OverrideScope, mutable.Map[String, String]]
    val appFormDetailButtons   = mutable.LinkedHashMap.empty[OverrideScope, DetailButtonsScopeState]
    val appFormResources       = mutable.LinkedHashMap.empty[OverrideScope, mutable.LinkedHashMap[ResourceOverrideKey, String]]
    val appFormResourceHtml    = mutable.Map.empty[OverrideScope, mutable.Map[ResourceOverrideKey, Boolean]]
    val appFormProcesses       = mutable.LinkedHashMap.empty[OverrideScope, mutable.LinkedHashMap[String, String]]
    val appFormControlSettings = mutable.LinkedHashMap.empty[OverrideScope, mutable.LinkedHashMap[String, mutable.LinkedHashMap[QName, String]]]
    val appFormScopedSecrets   = mutable.LinkedHashMap.empty[OverrideScope, mutable.Map[String, (String, String)]]
    val appFormSecrets         = mutable.LinkedHashMap.empty[OverrideScope, mutable.ListBuffer[SecretEntry]]
    val customProperties       = mutable.ListBuffer.empty[CustomProperty]
    val customNamespaces       = mutable.LinkedHashMap.empty[String, String]

    val standardPrefixesSet = StandardNamespacePrefixes ++ StandardPropertyNamespaces.map(_._1)

    def collectNamespaces(elem: Element): Unit = {
      for {
        ns <- elem.declaredNamespacesIterator
        if ! StandardNamespacePrefixes(ns.prefix) && ns.uri.nonEmpty
      } customNamespaces.put(ns.prefix, ns.uri)

      for {
        att <- elem.attributeIterator
        p    = att.getNamespacePrefix
        u    = att.getNamespaceURI
        if (p ne null) && p.nonEmpty && (u ne null) && u.nonEmpty && ! standardPrefixesSet(p) && u != XMLConstants.XML_URI && u != XmlnsNamespaceUri
      } customNamespaces.put(p, u)
    }

    def tryMatchResourceProperty(
      name         : String,
      asType       : String,
      value        : String,
      profiles     : String,
      processorName: String
    ): Boolean =
      if (profiles.isEmpty && processorName.isEmpty && name.startsWith(ResourcePropertyPrefix)) {
        val suffix = name.substring(ResourcePropertyPrefix.length)
        suffix.splitTo[List](".") match {
          case app :: form :: lang :: rest
            if app.nonEmpty && form.nonEmpty && lang.nonEmpty && rest.nonEmpty &&
               AppForm(app, form) != AppForm.FormBuilder &&
               AppForm(app, form) != AppForm.FormConfiguration =>
            if (asType == XsBoolean && rest.length >= 2 && rest.last == HtmlSuffix) {
              val key    = ResourceOverrideKey(lang, rest.init.mkString("."))
              val isHtml = value.trim == "true"
              if (app == "*" && form == "*") {
                if (! globalResourceHtml.contains(key))
                  globalResourceHtml.put(key, isHtml)
              } else {
                val scope   = OverrideScope(app, form, "")
                val htmlMap = appFormResourceHtml.getOrElseUpdate(scope, mutable.Map.empty)
                if (! htmlMap.contains(key))
                  htmlMap.put(key, isHtml)
              }
              true
            } else if (asType == XsString && ! (rest.length >= 2 && rest.last == HtmlSuffix)) {
              val key = ResourceOverrideKey(lang, rest.mkString("."))
              if (app == "*" && form == "*") {
                if (! globalResourceValues.contains(key)) {
                  globalResourceValues.put(key, value)
                  true
                } else {
                  false
                }
              } else {
                val scope = OverrideScope(app, form, "")
                appFormOverrides.getOrElseUpdate(scope, mutable.Map.empty)
                val resMap = appFormResources.getOrElseUpdate(scope, mutable.LinkedHashMap.empty)
                if (! resMap.contains(key)) {
                  resMap.put(key, value)
                  true
                } else {
                  false
                }
              }
            } else {
              false
            }
          case _ =>
            false
        }
      } else {
        false
      }

    def tryMatchProcessProperty(
      name         : String,
      asType       : String,
      value        : String,
      profiles     : String,
      processorName: String
    ): Boolean =
      if (processorName.isEmpty && asType == XsString && name.startsWith(DetailProcessPropertyPrefix)) {
        val suffix = name.substring(DetailProcessPropertyPrefix.length)
        suffix.splitTo[List](".") match {
          case List(procName, app, form)
            if procName != FormRunnerAllowedProcesses.ReservedProcessPropertySegment &&
               ProcessEditorParams.ProcessNameRegex.matches(procName) &&
               app.nonEmpty && form.nonEmpty &&
               AppForm(app, form) != AppForm.FormBuilder &&
               AppForm(app, form) != AppForm.FormConfiguration =>
            if (app == "*" && form == "*" && profiles.isEmpty) {
              if (! globalProcesses.contains(procName)) {
                globalProcesses.put(procName, value)
                true
              } else {
                false
              }
            } else {
              val scope = OverrideScope(app, form, profiles)
              appFormOverrides.getOrElseUpdate(scope, mutable.Map.empty)
              val procMap = appFormProcesses.getOrElseUpdate(scope, mutable.LinkedHashMap.empty)
              if (! procMap.contains(procName)) {
                procMap.put(procName, value)
                true
              } else {
                false
              }
            }
          case _ =>
            false
        }
      } else {
        false
      }

    def tryMatchControlSettingProperty(
      name         : String,
      asType       : String,
      value        : String,
      profiles     : String,
      processorName: String
    ): Boolean =
      if (processorName.isEmpty && ControlSettingsSupport.SupportedPropertyAsTypes(asType) && name.startsWith(XblPropertyPrefix)) {
        val suffix = name.substring(XblPropertyPrefix.length)
        suffix.splitTo[List](".") match {
          case List(prefix, comp, param, app, form)
            if app.nonEmpty && form.nonEmpty &&
               AppForm(app, form) != AppForm.FormBuilder &&
               AppForm(app, form) != AppForm.FormConfiguration =>
            catalog.byPrefixAndLocal.get((prefix, comp)).flatMap(d => d.resolveSetting(param).map(d -> _)) match {
              case Some((descriptor, settingDef)) =>
                if (app == "*" && form == "*" && profiles.isEmpty) {
                  val attMap = globalControlSettings.getOrElseUpdate(descriptor.qNameString, mutable.LinkedHashMap.empty)
                  attMap.get(settingDef.attrQName) match {
                    case Some((_, true)) =>
                      false
                    case _ =>
                      attMap.put(settingDef.attrQName, (value, true))
                      true
                  }
                } else {
                  val scope = OverrideScope(app, form, profiles)
                  appFormOverrides.getOrElseUpdate(scope, mutable.Map.empty)
                  val compMap = appFormControlSettings.getOrElseUpdate(scope, mutable.LinkedHashMap.empty)
                  val attMap  = compMap.getOrElseUpdate(descriptor.qNameString, mutable.LinkedHashMap.empty)
                  if (! attMap.contains(settingDef.attrQName)) {
                    attMap.put(settingDef.attrQName, value)
                    true
                  } else {
                    false
                  }
                }
              case None =>
                false
            }
          case List(prefix, comp, param) if profiles.isEmpty =>
            catalog.byPrefixAndLocal.get((prefix, comp)).flatMap(d => d.resolveSetting(param).map(d -> _)) match {
              case Some((descriptor, settingDef)) =>
                val attMap = globalControlSettings.getOrElseUpdate(descriptor.qNameString, mutable.LinkedHashMap.empty)
                if (! attMap.contains(settingDef.attrQName)) {
                  attMap.put(settingDef.attrQName, (value, false))
                  true
                } else {
                  false
                }
              case None =>
                false
            }
          case _ =>
            false
        }
      } else {
        false
      }

    // The themes which the theme editor shows as built-in themes. Pages ignore the base and the values which properties
    // give them: these properties stay custom properties.
    lazy val withCssFile = styleThemesWithCssFile().toSet

    def tryMatchStyleThemeProperty(
      name         : String,
      asType       : String,
      value        : String,
      profiles     : String,
      processorName: String
    ): Boolean =
      withThemes && processorName.isEmpty && profiles.isEmpty && asType == XsString && name.startsWith(StyleThemesPropertyPrefix) && {

        def theme(themeName: String): StyleThemeState =
          styleThemes.getOrElseUpdate(themeName, new StyleThemeState)

        def putVariable(themeName: String, key: StyleVariableKey): Boolean =
          StyleVariables.isValidThemeName(themeName) && StyleVariables.isValidName(key.name) && ! theme(themeName).variables.contains(key) && {
            theme(themeName).variables.put(key, value)
            true
          }

        name.substring(StyleThemesPropertyPrefix.length).splitTo[List](".") match {
          case themeName :: _ if withCssFile(themeName) =>
            false
          case List(themeName, "base")
            if StyleVariables.isValidThemeName(themeName) && StyleVariables.isValidThemeName(value.trimAllToEmpty) && theme(themeName).base.isEmpty =>
            theme(themeName).base = value.trimAllToOpt
            true
          case List(themeName, StyleVariables.DefaultVariant, varName) =>
            putVariable(themeName, StyleVariableKey(varName, ""))
          case List(themeName, variant, varName) if StyleVariables.Variants(variant) =>
            putVariable(themeName, StyleVariableKey(varName, variant))
          case _ =>
            false
        }
      }

    def tryMatchS3ConfigProperty(
      name         : String,
      asType       : String,
      value        : String,
      profiles     : String,
      processorName: String
    ): Boolean =
      processorName.isEmpty && profiles.isEmpty && name.startsWith(FormRunnerSecretAccess.S3PropertyPrefix) && {
        val suffix = name.substring(FormRunnerSecretAccess.S3PropertyPrefix.length)
        (! suffix.startsWith(".")) && (! suffix.endsWith(".")) && (! suffix.contains("..")) && {
          suffix.splitTo[List](".") match {
            case List(configName, "endpoint")
              if FormRunnerSecretAccess.isValidS3ConfigName(configName) &&
                 asType == XsString                                     &&
                 value.trimAllToOpt.isDefined                           &&
                 ! s3Configs.get(configName).exists(_.endpointOpt.isDefined) =>
              s3Configs.getOrElseUpdate(configName, new S3ConfigState).endpointOpt = value.trimAllToOpt
              true
            case List(configName, "region")
              if FormRunnerSecretAccess.isValidS3ConfigName(configName) &&
                 asType == XsString                                     &&
                 value.trimAllToOpt.isDefined                           &&
                 ! s3Configs.get(configName).exists(_.regionOpt.isDefined) =>
              s3Configs.getOrElseUpdate(configName, new S3ConfigState).regionOpt = value.trimAllToOpt
              true
            case List(configName, "bucket")
              if FormRunnerSecretAccess.isValidS3ConfigName(configName) &&
                 asType == XsString                                     &&
                 value.trimAllToOpt.isDefined                           &&
                 ! s3Configs.get(configName).exists(_.bucketOpt.isDefined) =>
              s3Configs.getOrElseUpdate(configName, new S3ConfigState).bucketOpt = value.trimAllToOpt
              true
            case List(configName, "force-path-style")
              if FormRunnerSecretAccess.isValidS3ConfigName(configName) &&
                 (asType == XsBoolean || asType == XsString)            &&
                 (value.trim == "true" || value.trim == "false")        &&
                 ! s3Configs.get(configName).exists(_.forcePathStyleOpt.isDefined) =>
              s3Configs.getOrElseUpdate(configName, new S3ConfigState).forcePathStyleOpt = Some(value.trim)
              true
            case _ =>
              false
          }
        }
      }

    def tryMatchDetailButtonsProperty(
      name         : String,
      asType       : String,
      value        : String,
      profiles     : String,
      processorName: String
    ): Boolean = {
      def isAllowedAppForm(app: String, form: String): Boolean =
        app.nonEmpty && form.nonEmpty &&
          AppForm(app, form) != AppForm.FormBuilder &&
          AppForm(app, form) != AppForm.FormConfiguration

      def scopeStateFor(app: String, form: String): DetailButtonsScopeState =
        if (app == "*" && form == "*" && profiles.isEmpty) {
          globalDetailButtons
        } else {
          val scope = OverrideScope(app, form, profiles)
          appFormOverrides.getOrElseUpdate(scope, mutable.Map.empty)
          appFormDetailButtons.getOrElseUpdate(scope, new DetailButtonsScopeState)
        }

      def tryPutBar(barName: String, app: String, form: String): Boolean = {
        val st = scopeStateFor(app, form)
        if (! st.bars.contains(barName)) {
          st.bars.put(barName, value)
          true
        } else {
          false
        }
      }

      if (processorName.nonEmpty) {
        false
      } else if (asType == XsString && name.startsWith(DetailButtonsPropertyPrefix)) {
        name.substring(DetailButtonsPropertyPrefix.length).splitTo[List](".") match {
          case List("view", app, form)  if isAllowedAppForm(app, form) => tryPutBar("view", app, form)
          case List("inner", app, form) if isAllowedAppForm(app, form) => tryPutBar("inner", app, form)
          case List(app, form)          if isAllowedAppForm(app, form) => tryPutBar("edit", app, form)
          case _                                                       => false
        }
      } else if ((asType == XsAnyUri || asType == XsString) && name.startsWith(DetailCloseUriPropertyPrefix)) {
        name.substring(DetailCloseUriPropertyPrefix.length).splitTo[List](".") match {
          case List(app, form) if isAllowedAppForm(app, form) =>
            val st = scopeStateFor(app, form)
            if (st.closeUriOpt.isEmpty) {
              st.closeUriOpt = Some(value)
              true
            } else {
              false
            }
          case _ =>
            false
        }
      } else if (asType == XsString && name.startsWith(DetailButtonRulePropertyPrefix)) {
        name.substring(DetailButtonRulePropertyPrefix.length).splitTo[List](".") match {
          case List(btnName, "visible", app, form)
            if ButtonsEditorUI.ButtonNameRegex.matches(btnName) && isAllowedAppForm(app, form) =>
            val st   = scopeStateFor(app, form)
            val rule = st.buttonRules.getOrElseUpdate(btnName, new ButtonRuleState)
            if (rule.visibleOpt.isEmpty) {
              rule.visibleOpt = Some(value)
              true
            } else {
              false
            }
          case List(btnName, "enabled", app, form)
            if ButtonsEditorUI.ButtonNameRegex.matches(btnName) && isAllowedAppForm(app, form) =>
            val st   = scopeStateFor(app, form)
            val rule = st.buttonRules.getOrElseUpdate(btnName, new ButtonRuleState)
            if (rule.enabledOpt.isEmpty) {
              rule.enabledOpt = Some(value)
              true
            } else {
              false
            }
          case _ =>
            false
        }
      } else if (asType == XsString && name.startsWith(DetailLoadingPropertyPrefix)) {
        name.substring(DetailLoadingPropertyPrefix.length).splitTo[List](".") match {
          case List(btnName, app, form)
            if ButtonsEditorUI.ButtonNameRegex.matches(btnName) && isAllowedAppForm(app, form) =>
            val st   = scopeStateFor(app, form)
            val rule = st.buttonRules.getOrElseUpdate(btnName, new ButtonRuleState)
            if (rule.loadingOpt.isEmpty) {
              rule.loadingOpt = Some(value)
              true
            } else {
              false
            }
          case _ =>
            false
        }
      } else {
        false
      }
    }

    rootOpt.foreach { root =>
      collectNamespaces(root)

      for (propElem <- root.elements("property")) {
        collectNamespaces(propElem)

        val name          = propElem.attributeValueOpt("name").flatMap(_.trimAllToOpt).getOrElse("")
        val asType        = propElem.attributeValueOpt("as").flatMap(_.trimAllToOpt).getOrElse(XsString)
        val value         = propElem.attributeValueOpt("value").getOrElse(propElem.getText)
        val profiles      = propElem.attributeValueOpt("profiles").orElse(propElem.attributeValueOpt("profile")).map(_.splitTo[List]().mkString(" ")).getOrElse("")
        val processorName = propElem.attributeValueOpt("processor-name").flatMap(_.trimAllToOpt).getOrElse("")
        val isEncrypted   = asType == XsString && propElem.attributeValueOpt("encrypted").exists(v => v.trim == "true" || v.trim == "1")
        val foreignAttrs  = extractForeignAttributes(propElem)

        if (isEncrypted && name.nonEmpty) {
          SystemSecretsByPropertyName.get(name) match {
            case Some(sysDef)
              if profiles.isEmpty && processorName.isEmpty && foreignAttrs.isEmpty &&
                 (! systemSecretEnvelopes.contains(sysDef.key) ||
                  (name == sysDef.propertyName && systemSecretEnvelopes(sysDef.key)._1 != sysDef.propertyName)) =>
              systemSecretEnvelopes.put(sysDef.key, (name, value.trim))

            case Some(sysDef)
              if profiles.isEmpty && processorName.isEmpty && foreignAttrs.isEmpty && name != sysDef.propertyName =>
              // Absorb legacy duplicate when canonical property is already present
              ()

            case _ =>
              val matchedGlobalScopedOpt =
                if (profiles.isEmpty && processorName.isEmpty && foreignAttrs.isEmpty)
                  ScopedSystemSecretsByGlobalName.get(name).filter(s => ! globalScopedSecrets.contains(s.key))
                else
                  None

              matchedGlobalScopedOpt match {
                case Some(sDef) =>
                  globalScopedSecrets.put(sDef.key, (name, value.trim))

                case None =>
                  val matchedScopedOverrideOpt =
                    if (processorName.isEmpty && foreignAttrs.isEmpty)
                      ScopedSystemSecrets.view.flatMap { sDef =>
                        sDef.allAcceptedBaseNames.view.flatMap { base =>
                          val prefix = base + "."
                          if (name.startsWith(prefix)) {
                            name.substring(prefix.length).splitTo[List](".") match {
                              case List(app, form)
                                if app.nonEmpty && form.nonEmpty                        &&
                                   (app != "*" || form != "*" || profiles.nonEmpty)     &&
                                   AppForm(app, form) != AppForm.FormBuilder            &&
                                   AppForm(app, form) != AppForm.FormConfiguration =>
                                val scope = OverrideScope(app, form, profiles)
                                if (! appFormScopedSecrets.get(scope).exists(_.contains(sDef.key)))
                                  Some((scope, sDef))
                                else
                                  None
                              case _ =>
                                None
                            }
                          } else {
                            None
                          }
                        }.headOption
                      }.headOption
                    else
                      None

                  matchedScopedOverrideOpt match {
                    case Some((scope, sDef)) =>
                      appFormOverrides.getOrElseUpdate(scope, mutable.Map.empty)
                      val map = appFormScopedSecrets.getOrElseUpdate(scope, mutable.Map.empty)
                      map.put(sDef.key, (name, value.trim))

                    case None =>
                      val matchedS3Secret =
                        if (profiles.isEmpty && processorName.isEmpty && foreignAttrs.isEmpty && FormRunnerSecretAccess.isS3EncryptedSecretPropertyName(name)) {
                          name.substring(FormRunnerSecretAccess.S3PropertyPrefix.length).splitTo[List](".") match {
                            case List(configName, FormRunnerSecretAccess.S3AccessKeyField)
                              if ! s3Configs.get(configName).exists(_.accessKeyEnvelopeOpt.isDefined) =>
                              s3Configs.getOrElseUpdate(configName, new S3ConfigState).accessKeyEnvelopeOpt = Some((name, value.trim))
                              true
                            case List(configName, FormRunnerSecretAccess.S3SecretAccessKeyField)
                              if ! s3Configs.get(configName).exists(_.secretAccessKeyEnvOpt.isDefined) =>
                              s3Configs.getOrElseUpdate(configName, new S3ConfigState).secretAccessKeyEnvOpt = Some((name, value.trim))
                              true
                            case _ =>
                              false
                          }
                        } else {
                          false
                        }

                      if (! matchedS3Secret) {
                        val onlyFrSecretAttrs =
                          foreignAttrs.forall { case (q, _) =>
                            q == FormRunnerSecretAccess.SecretAccessQName || q == FormRunnerSecretAccess.SecretAllowedUrlsQName
                          }

                        val matchedUserSecretOpt =
                          if (processorName.isEmpty && onlyFrSecretAttrs && name.startsWith(FormRunnerSecretAccess.SecretPropertyPrefix)) {
                            val suffix = name.substring(FormRunnerSecretAccess.SecretPropertyPrefix.length)
                            suffix.splitTo[List](".") match {
                              case List(secretName, app, form)
                                if FormRunnerSecretAccess.isValidSecretName(secretName) &&
                                   app.nonEmpty && form.nonEmpty                        &&
                                   AppForm(app, form) != AppForm.FormBuilder            &&
                                   AppForm(app, form) != AppForm.FormConfiguration =>
                                val rawAccessOpt = propElem.attributeValueOpt(FormRunnerSecretAccess.SecretAccessQName).flatMap(_.trimAllToOpt)
                                val parsedAccess = FormRunnerSecretAccess.SecretAccess.parse(rawAccessOpt, name).entryName
                                val allowedUrls  =
                                  propElem
                                    .attributeValueOpt(FormRunnerSecretAccess.SecretAllowedUrlsQName)
                                    .map(_.splitTo[List]().mkString(" "))
                                    .getOrElse("")
                                Some((
                                  app,
                                  form,
                                  SecretEntry(
                                    name               = secretName,
                                    boundPropertyName  = name,
                                    access             = parsedAccess,
                                    explicitAccessNone = rawAccessOpt.contains("none"),
                                    allowedUrls        = if (parsedAccess == "service") allowedUrls else "",
                                    envelope           = value.trim
                                  )
                                ))
                              case _ =>
                                None
                            }
                          } else {
                            None
                          }

                        matchedUserSecretOpt.foreach { case (app, form, entry) =>
                          if (app == "*" && form == "*" && profiles.isEmpty) {
                            if (! globalSecrets.exists(_.name == entry.name))
                              globalSecrets += entry
                          } else {
                            val scope = OverrideScope(app, form, profiles)
                            appFormOverrides.getOrElseUpdate(scope, mutable.Map.empty)
                            val list = appFormSecrets.getOrElseUpdate(scope, mutable.ListBuffer.empty)
                            if (! list.exists(_.name == entry.name))
                              list += entry
                          }
                        }
                      }
                  }
              }
          }
        } else if (
          foreignAttrs.isEmpty && (
            tryMatchDetailButtonsProperty(name, asType, value, profiles, processorName)  ||
            tryMatchResourceProperty(name, asType, value, profiles, processorName)       ||
            tryMatchProcessProperty(name, asType, value, profiles, processorName)        ||
            tryMatchControlSettingProperty(name, asType, value, profiles, processorName) ||
            tryMatchStyleThemeProperty(name, asType, value, profiles, processorName)     ||
            tryMatchS3ConfigProperty(name, asType, value, profiles, processorName)
          )
        ) {
          // Handled by specialized global / scoped editors
        } else {
          val matchedGlobalOpt =
            if (foreignAttrs.isEmpty && profiles.isEmpty && processorName.isEmpty)
              CuratedByGlobalName.get(name).filter(_.xsType == asType)
            else
              None

          matchedGlobalOpt match {
            case Some(curated) if ! globalCuratedValues.contains(curated.key) =>
              globalCuratedValues.put(curated.key, value)
              if (name != curated.globalPropertyName)
                globalCuratedLegacy += curated.key
            case Some(curated) if name == curated.globalPropertyName && globalCuratedLegacy(curated.key) =>
              globalCuratedValues.put(curated.key, value)
              globalCuratedLegacy -= curated.key
            case Some(curated) if name != curated.globalPropertyName =>
              // Absorb legacy duplicate when canonical property is already present
              ()
            case _ =>
              val matchedAppForm =
                if (foreignAttrs.isEmpty && processorName.isEmpty)
                  CuratedAppFormList.view.flatMap { c =>
                    (c.baseName :: c.legacyBaseNames).view.flatMap { base =>
                      val prefix = base + "."
                      if (c.xsType == asType && (profiles.isEmpty || c.hasProfiles) && name.startsWith(prefix)) {
                        val suffix = name.substring(prefix.length)
                        suffix.splitTo[List](".") match {
                          case List(app, form)
                            if app.nonEmpty && form.nonEmpty &&
                               (app != "*" || form != "*" || profiles.nonEmpty) &&
                               AppForm(app, form) != AppForm.FormBuilder        &&
                               AppForm(app, form) != AppForm.FormConfiguration =>
                            val scope = OverrideScope(app, form, profiles)
                            if (! appFormOverrides.get(scope).exists(_.contains(c.key)))
                              Some((scope, c, value))
                            else
                              None
                          case _ =>
                            None
                        }
                      } else {
                        None
                      }
                    }.headOption
                  }.headOption
                else
                  None

              matchedAppForm match {
                case Some((scope, curated, v)) =>
                  val map = appFormOverrides.getOrElseUpdate(scope, mutable.Map.empty)
                  map.put(curated.key, v)
                case None =>
                  if (name.nonEmpty)
                    customProperties += CustomProperty(
                      name                = name,
                      xsType              = asType,
                      value               = value,
                      profiles            = profiles,
                      processorName       = processorName,
                      extensionAttributes = foreignAttrs
                    )
              }
          }
        }
      }
    }

    val configDoc  = Document("configuration")
    val configRoot = configDoc.getRootElement

    val catalogNamespaces =
      for {
        d <- catalog.descriptors
        p  = d.directQName.namespace.prefix
        u  = d.directQName.namespace.uri
        if p.nonEmpty && u.nonEmpty && ! StandardNamespacePrefixes(p)
      } yield p -> u

    val allConfigNamespaces = mutable.LinkedHashMap.from(StandardPropertyNamespaces) ++ catalogNamespaces ++ customNamespaces
    for ((prefix, uri) <- allConfigNamespaces)
      configRoot.add(Namespace(prefix, uri))

    val globalControlSettingsPlain =
      globalControlSettings.map { case (qNameStr, attMap) =>
        qNameStr -> attMap.map { case (k, (v, _)) => k -> v }
      }

    // 1. Global curated properties, detail buttons, resource overrides, processes, control settings & secrets
    appendCuratedBlock(configRoot, globalCuratedValues, appFormOnly = false)
    appendDetailButtonsBlock(configRoot, Some(globalDetailButtons))
    appendResourcesBlock(configRoot, globalResourceValues, globalResourceHtml)
    appendProcessesBlock(configRoot, globalProcesses)
    appendControlSettingsBlock(configRoot, globalControlSettingsPlain, catalog)
    val themesElem = configRoot.addElement("themes")
    for ((name, theme) <- styleThemes)
      appendStyleThemeElem(themesElem, name, theme.base.getOrElse(""), theme.variables)
    appendSystemSecretsBlock(configRoot, systemSecretEnvelopes)
    appendScopedSecretsBlock(configRoot, globalScopedSecrets, "*", "*", "")
    appendSecretsBlock(configRoot, globalSecrets.toList)
    appendS3ConfigsBlock(configRoot, s3Configs)

    // 2. Application / Form / Profile overrides
    val overridesElem = configRoot.addElement("app-form-overrides")
    for ((scope, values) <- appFormOverrides) {
      val overrideElem = overridesElem.addElement("override")
      overrideElem.addAttribute("id", "")
      overrideElem.addAttribute("app", scope.app)
      overrideElem.addAttribute("form", scope.form)
      overrideElem.addAttribute("profiles", scope.profiles)
      appendCuratedBlock(overrideElem, values, appFormOnly = true)
      appendDetailButtonsBlock(overrideElem, appFormDetailButtons.get(scope))
      appendResourcesBlock(
        overrideElem,
        appFormResources.getOrElse(scope, Map.empty),
        appFormResourceHtml.getOrElse(scope, Map.empty)
      )
      appendProcessesBlock(
        overrideElem,
        appFormProcesses.getOrElse(scope, Map.empty)
      )
      appendControlSettingsBlock(
        overrideElem,
        appFormControlSettings.getOrElse(scope, Map.empty),
        catalog
      )
      appendScopedSecretsBlock(
        overrideElem,
        appFormScopedSecrets.getOrElse(scope, Map.empty),
        scope.app,
        scope.form,
        scope.profiles
      )
      appendSecretsBlock(
        overrideElem,
        appFormSecrets.get(scope).map(_.toList).getOrElse(Nil)
      )
    }

    def appendEmptyCustomProperty(parent: Element): Element = {
      val propElem = parent.addElement("property")
      propElem.addAttribute("name", "")
      propElem.addAttribute("type", XsString)
      propElem.addAttribute("profiles", "")
      propElem.addAttribute("processor-name", "")
      propElem
    }

    // 3. Custom properties
    val customPropsElem = configRoot.addElement("custom-properties")
    if (customProperties.isEmpty) {
      appendEmptyCustomProperty(customPropsElem)
    } else {
      for (cp <- customProperties) {
        val propElem = customPropsElem.addElement("property")
        propElem.addAttribute("name", cp.name)
        propElem.addAttribute("type", cp.xsType)
        propElem.addAttribute("profiles", cp.profiles)
        propElem.addAttribute("processor-name", cp.processorName)
        for ((attrQName, attrVal) <- cp.extensionAttributes)
          propElem.addAttribute(attrQName, attrVal)
        propElem.setText(cp.value)
      }
    }

    // 4. Custom namespaces preserved for round-trip
    val customNsElem = configRoot.addElement("custom-namespaces")
    for ((prefix, uri) <- customNamespaces) {
      val nsElem = customNsElem.addElement("ns")
      nsElem.addAttribute("prefix", prefix)
      nsElem.addAttribute("uri", uri)
    }

    // 5. Templates for XForms repeat insertions
    val templatesElem = configRoot.addElement("templates")
    val templateOverride = templatesElem.addElement("override")
    templateOverride.addAttribute("id", "")
    templateOverride.addAttribute("app", "*")
    templateOverride.addAttribute("form", "*")
    templateOverride.addAttribute("profiles", "")
    appendCuratedBlock(templateOverride, Map.empty, appFormOnly = true)
    appendDetailButtonsBlock(templateOverride, None)
    appendResourcesBlock(templateOverride, Map.empty, Map.empty)
    appendProcessesBlock(templateOverride, Map.empty)
    appendControlSettingsBlock(templateOverride, Map.empty, catalog)
    appendScopedSecretsBlock(templateOverride, Map.empty, "*", "*", "")
    appendSecretsBlock(templateOverride, Nil)

    appendEmptyCustomProperty(templatesElem)
    appendEmptyResourceMessage(templatesElem)

    normalizeOverridesDom(configDoc)
    configDoc
  }

  private val DataUnitFactorsDesc: List[(String, Long)] = List(
    ("TB", 1_000_000_000_000L),
    ("GB", 1_000_000_000L),
    ("MB", 1_000_000L),
    ("KB", 1_000L)
  )

  private val DataUnitFactorByCode: Map[String, BigDecimal] = Map(
    "B"  -> BigDecimal(1L),
    "KB" -> BigDecimal(1_000L),
    "MB" -> BigDecimal(1_000_000L),
    "GB" -> BigDecimal(1_000_000_000L),
    "TB" -> BigDecimal(1_000_000_000_000L)
  )

  def dataSizeQuantityToBytesOpt(rawAmount: String, unitCode: String): Option[Long] =
    for {
      trimmed <- Option(rawAmount).flatMap(_.trimAllToOpt)
      bd      <- Try(BigDecimal(trimmed)).toOption
      if bd >= BigDecimal(0)
      unit     = Option(unitCode).flatMap(_.trimAllToOpt).getOrElse("MB")
      factor  <- DataUnitFactorByCode.get(unit)
      bytesBd  = bd * factor
      if bytesBd.isWhole && bytesBd <= BigDecimal(Long.MaxValue)
    } yield bytesBd.bigDecimal.longValueExact()

  def bytesToDisplayQuantity(bytes: Long): (String, String) =
    if (bytes <= 0L) {
      (bytes.toString, "B")
    } else {
      DataUnitFactorsDesc.iterator
        .filter { case (_, factor) => bytes >= factor }
        .flatMap { case (code, factor) =>
          val bd       = BigDecimal(bytes) / BigDecimal(factor)
          val stripped = BigDecimal(bd.bigDecimal.stripTrailingZeros())
          Option.when(stripped.scale <= 2)((QuantitySupport.formatBigDecimalPlain(bd), code))
        }
        .nextOption()
        .getOrElse((bytes.toString, "B"))
    }

  private def normalizeCuratedValue(c: CuratedPropertyDef, rawValue: String): String =
    if (MultiTokenSelectionKeys(c.key))
      rawValue.splitTo[List]().mkString(" ")
    else if (c.xsType == XsBoolean)
      rawValue.trimAllToEmpty match {
        case "true"  | "1" => "true"
        case "false" | "0" => "false"
        case _             => rawValue
      }
    else if (c.key == "captcha-component")
      rawValue.trimAllToEmpty match {
        case "reCAPTCHA"                          => "fr:recaptcha"
        case "SimpleCaptcha" | "OnPremiseCaptcha" => "fr:on-premise-captcha"
        case other                                => other
      }
    else if (c.key == "landing-default-tab")
      rawValue.trimAllToEmpty.toLowerCase match {
        case v @ ("auto" | "workspace" | "demos") => v
        case _                                    => "auto"
      }
    else if (c.key == "allowed-processes")
      rawValue
        .replace(',', ' ')
        .splitTo[List]()
        .flatMap(OpenSelectSupport.encodeToken)
        .mkString(" ")
    else
      rawValue

  private def serializeCuratedValue(c: CuratedPropertyDef, rawValue: String): String =
    if (c.key == "allowed-processes")
      rawValue
        .splitTo[List]()
        .map(OpenSelectSupport.decodeToken)
        .mkString(" ")
    else
      rawValue

  private def appendCuratedBlock(parent: Element, values: scala.collection.Map[String, String], appFormOnly: Boolean): Unit = {
    val curatedElem = parent.addElement("curated")
    for (category <- Categories) {
      val propsInCategory = CuratedProperties.filter(c => c.category == category && (! appFormOnly || c.hasAppForm))
      if (propsInCategory.nonEmpty) {
        val catElem = curatedElem.addElement(category)
        for (c <- propsInCategory) {
          val elem = catElem.addElement(c.key)
          elem.addAttribute("type", c.xsType)
          elem.addAttribute("default", c.defaultValue)
          elem.addAttribute("name", if (appFormOnly) c.baseName else c.globalPropertyName)
          elem.addAttribute("has-profiles", c.hasProfiles.toString)
          c.validationOpt.foreach(elem.addAttribute("validation", _))

          val rawOverrideOpt = values.get(c.key)
          rawOverrideOpt match {
            case Some(v) =>
              val norm = normalizeCuratedValue(c, v)
              elem.addAttribute("override", "true")
              elem.addAttribute("value", norm)
              elem.addAttribute("selection", if (norm == "__default__") "" else norm)
            case None =>
              elem.addAttribute("override", "false")
              elem.addAttribute("value", c.defaultValue)
              elem.addAttribute("selection", "__default__")
          }

          if (c.validationOpt.contains("toc-min-sections")) {
            val modeElem  = elem.addElement("mode")
            val countElem = elem.addElement("count")
            rawOverrideOpt match {
              case None =>
                modeElem.setText("unset")
              case Some(v) =>
                val trimmed = v.trim
                if (trimmed.isEmpty || trimmed == "-2") {
                  elem.addAttribute("value", "-2")
                  modeElem.setText("unset")
                } else if (trimmed == "-1") {
                  elem.addAttribute("value", "-1")
                  modeElem.setText("disabled")
                } else {
                  modeElem.setText("min-sections")
                  countElem.setText(trimmed)
                }
            }
          } else if (c.validationOpt.contains("autosave-delay")) {
            val modeElem = elem.addElement("mode")
            val qtyElem  = elem.addElement("quantity")
            val effectiveRaw = rawOverrideOpt.getOrElse(c.defaultValue).trim
            if (effectiveRaw.isEmpty || effectiveRaw == "0") {
              if (rawOverrideOpt.isDefined)
                elem.addAttribute("value", "0")
              modeElem.setText("disabled")
              qtyElem.addAttribute("unit", "s")
            } else {
              Try(effectiveRaw.toLong).toOption.filter(_ > 0L) match {
                case Some(ms) =>
                  val (numStr, unitCode) = millisToDisplayDuration(ms)
                  if (rawOverrideOpt.isDefined)
                    elem.addAttribute("value", ms.toString)
                  modeElem.setText("delay")
                  qtyElem.addAttribute("unit", unitCode)
                  qtyElem.setText(numStr)
                case None =>
                  modeElem.setText("delay")
                  qtyElem.addAttribute("unit", "ms")
                  qtyElem.setText(effectiveRaw)
              }
            }
          } else if (c.validationOpt.contains("attachment-max-files")) {
            val modeElem  = elem.addElement("mode")
            val countElem = elem.addElement("count")
            rawOverrideOpt match {
              case None =>
                modeElem.setText("unlimited")
              case Some(v) =>
                val trimmed = v.trim
                if (trimmed.isEmpty || trimmed == "-1") {
                  elem.addAttribute("value", "-1")
                  modeElem.setText("unlimited")
                } else {
                  modeElem.setText("max-files")
                  countElem.setText(trimmed)
                }
            }
          } else if (c.validationOpt.contains("duration")) {
            val modeElem = elem.addElement("mode")
            val qtyElem  = elem.addElement("quantity")
            rawOverrideOpt match {
              case None =>
                modeElem.setText("unlimited")
                qtyElem.addAttribute("unit", "m")
              case Some(v) =>
                val trimmed = v.trim
                if (trimmed.isEmpty || trimmed == "0" || trimmed == "-1") {
                  elem.addAttribute("value", "")
                  modeElem.setText("unlimited")
                  qtyElem.addAttribute("unit", "m")
                } else {
                  parseIdleDurationToDisplay(trimmed) match {
                    case Some((numStr, unitCode, normValue)) =>
                      elem.addAttribute("value", normValue)
                      modeElem.setText("timeout")
                      qtyElem.addAttribute("unit", unitCode)
                      qtyElem.setText(numStr)
                    case None =>
                      modeElem.setText("timeout")
                      qtyElem.addAttribute("unit", "m")
                      qtyElem.setText(trimmed)
                  }
                }
            }
          } else if (c.validationOpt.contains("sample-interval")) {
            val qtyElem = elem.addElement("quantity")
            val effectiveRaw = rawOverrideOpt.getOrElse(c.defaultValue).trim
            parseIdleDurationToDisplay(effectiveRaw) match {
              case Some((numStr, unitCode, normValue)) if unitCode == "s" || unitCode == "m" || unitCode == "h" || unitCode == "d" =>
                if (rawOverrideOpt.isDefined)
                  elem.addAttribute("value", normValue)
                qtyElem.addAttribute("unit", unitCode)
                qtyElem.setText(numStr)
              case Some((_, "ms", _)) =>
                ObjectCache.parseDurationMillis(effectiveRaw) match {
                  case Some(ms) if ms >= ConsoleMetricsHistory.MinSampleIntervalMs && ms % 1000L == 0L =>
                    val secs = ms / 1000L
                    if (rawOverrideOpt.isDefined)
                      elem.addAttribute("value", s"${secs}s")
                    qtyElem.addAttribute("unit", "s")
                    qtyElem.setText(secs.toString)
                  case _ =>
                    qtyElem.addAttribute("unit", "s")
                    qtyElem.setText(effectiveRaw)
                }
              case _ =>
                qtyElem.addAttribute("unit", "s")
                qtyElem.setText(effectiveRaw)
            }
          } else if (c.validationOpt.contains("attachment-max-size")) {
            val modeElem = elem.addElement("mode")
            val qtyElem  = elem.addElement("quantity")
            rawOverrideOpt match {
              case None =>
                modeElem.setText("unlimited")
                qtyElem.addAttribute("unit", "MB")
              case Some(v) =>
                val trimmed = v.trim
                if (trimmed.isEmpty || trimmed == "-1") {
                  elem.addAttribute("value", "-1")
                  modeElem.setText("unlimited")
                  qtyElem.addAttribute("unit", "MB")
                } else {
                  Try(trimmed.toLong).toOption.filter(_ >= 0L) match {
                    case Some(bytes) =>
                      val (numStr, unitCode) = bytesToDisplayQuantity(bytes)
                      elem.addAttribute("value", bytes.toString)
                      modeElem.setText("size")
                      qtyElem.addAttribute("unit", unitCode)
                      qtyElem.setText(numStr)
                    case None =>
                      modeElem.setText("size")
                      qtyElem.addAttribute("unit", "B")
                      qtyElem.setText(trimmed)
                  }
                }
            }
          } else if (c.validationOpt.contains("byte-size-or-percent")) {
            val modeElem = elem.addElement("mode")
            val pctElem  = elem.addElement("percentage")
            val qtyElem  = elem.addElement("quantity")
            val defaultRatioStr =
              if (c.defaultValue.endsWith("%"))
                Try(BigDecimal(c.defaultValue.dropRight(1).trim) / BigDecimal(100))
                  .map(QuantitySupport.formatBigDecimalPlain(_))
                  .getOrElse("0.15")
              else
                "0.15"
            val effectiveRaw = rawOverrideOpt.getOrElse(c.defaultValue).trim
            if (effectiveRaw.isEmpty || effectiveRaw == "0" || effectiveRaw == "-1") {
              if (rawOverrideOpt.isDefined)
                elem.addAttribute("value", "0")
              modeElem.setText("unlimited")
              pctElem.setText(defaultRatioStr)
              qtyElem.addAttribute("unit", "MB")
            } else if (effectiveRaw.endsWith("%")) {
              val pctNumStr = effectiveRaw.dropRight(1).trim
              Try(BigDecimal(pctNumStr)).toOption.filter(p => p > BigDecimal(0) && p <= BigDecimal(100)) match {
                case Some(pctBd) =>
                  val ratioStr = QuantitySupport.formatBigDecimalPlain(pctBd / BigDecimal(100))
                  val normPct  = s"${QuantitySupport.formatBigDecimalPlain(pctBd)}%"
                  elem.addAttribute("value", normPct)
                  modeElem.setText("percent")
                  pctElem.setText(ratioStr)
                  qtyElem.addAttribute("unit", "MB")
                case None =>
                  modeElem.setText("percent")
                  pctElem.setText(Try(BigDecimal(pctNumStr) / BigDecimal(100)).map(QuantitySupport.formatBigDecimalPlain(_)).getOrElse(pctNumStr))
                  qtyElem.addAttribute("unit", "MB")
              }
            } else {
              ObjectCache.parseMaxSizeBytes(effectiveRaw, 0L) match {
                case Some(bytes) =>
                  val (numStr, unitCode) = bytesToDisplayQuantity(bytes)
                  elem.addAttribute("value", bytes.toString)
                  modeElem.setText("size")
                  pctElem.setText(defaultRatioStr)
                  qtyElem.addAttribute("unit", unitCode)
                  qtyElem.setText(numStr)
                case None =>
                  modeElem.setText("size")
                  pctElem.setText(defaultRatioStr)
                  qtyElem.addAttribute("unit", "B")
                  qtyElem.setText(effectiveRaw)
              }
            }
          }
        }
      }
    }
  }

  private def appendEmptyResourceMessage(parent: Element): Element = {
    val msgElem = parent.addElement("message")
    msgElem.addAttribute(XMLConstants.XML_LANG_QNAME, "*")
    msgElem.addAttribute("name", "")
    msgElem.addAttribute("html", "false")
    msgElem
  }

  private def appendResourcesBlock(
    parent   : Element,
    resources: scala.collection.Map[ResourceOverrideKey, String],
    htmlMap  : scala.collection.Map[ResourceOverrideKey, Boolean]
  ): Unit = {
    val resourcesElem = parent.addElement("resources")
    if (resources.isEmpty) {
      appendEmptyResourceMessage(resourcesElem)
    } else {
      for ((key, v) <- resources) {
        val msgElem = resourcesElem.addElement("message")
        msgElem.addAttribute(XMLConstants.XML_LANG_QNAME, key.lang)
        msgElem.addAttribute("name", key.name)
        msgElem.addAttribute("html", htmlMap.getOrElse(key, false).toString)
        msgElem.setText(v)
      }
    }
  }

  private val DetailButtonBarsWithDefaults: List[(String, String)] = List(
    "edit"  -> ButtonsEditorUI.DefaultEditButtons,
    "view"  -> ButtonsEditorUI.DefaultViewButtons,
    "inner" -> ButtonsEditorUI.DefaultInnerButtons
  )

  private def appendDetailButtonsBlock(
    parent  : Element,
    stateOpt: Option[DetailButtonsScopeState]
  ): Unit = {
    val dbElem = parent.addElement("detail-buttons")
    stateOpt.flatMap(_.closeUriOpt) match {
      case Some(uri) =>
        dbElem.addAttribute("close-uri-override", "true")
        dbElem.addAttribute("close-uri", uri)
      case None =>
        dbElem.addAttribute("close-uri-override", "false")
        dbElem.addAttribute("close-uri", "")
    }

    for ((barName, defaultVal) <- DetailButtonBarsWithDefaults) {
      val barElem = dbElem.addElement("bar")
      barElem.addAttribute("name", barName)
      barElem.addAttribute("default", defaultVal)
      stateOpt.flatMap(_.bars.get(barName)) match {
        case Some(v) =>
          barElem.addAttribute("override", "true")
          barElem.addAttribute("value", v)
        case None =>
          barElem.addAttribute("override", "false")
          barElem.addAttribute("value", defaultVal)
      }
    }

    for {
      state          <- stateOpt.toList
      (btnName, rule) <- state.buttonRules
      if rule.visibleOpt.isDefined || rule.enabledOpt.isDefined || rule.loadingOpt.isDefined
    } {
      val btnElem = dbElem.addElement("button")
      btnElem.addAttribute("name", btnName)
      btnElem.addAttribute("visible-override", rule.visibleOpt.isDefined.toString)
      btnElem.addAttribute("visible", rule.visibleOpt.getOrElse(""))
      btnElem.addAttribute("enabled-override", rule.enabledOpt.isDefined.toString)
      btnElem.addAttribute("enabled", rule.enabledOpt.getOrElse(""))
      btnElem.addAttribute("loading-override", rule.loadingOpt.isDefined.toString)
      btnElem.addAttribute("loading-indicator", rule.loadingOpt.getOrElse(""))
    }
  }

  private def appendProcessesBlock(
    parent   : Element,
    processes: scala.collection.Map[String, String]
  ): Unit = {
    val processesElem = parent.addElement("processes")
    for ((name, v) <- processes) {
      val procElem = processesElem.addElement("process")
      procElem.addAttribute("name", name)
      procElem.setText(v)
    }
  }

  private def extractForeignAttributes(elem: Element): List[(QName, String)] =
    elem.attributeIterator
      .filter { att =>
        val uri = att.getNamespaceURI
        (uri ne null) && uri.nonEmpty && uri != XMLConstants.XML_URI && uri != XmlnsNamespaceUri
      }
      .map(att => att.getQName -> att.getValue)
      .toList

  def buildUserSecretExtMap(
    access            : String,
    allowedUrls       : String,
    explicitAccessNone: Boolean = false
  ): Map[QName, String] = {
    val normAccess = Option(access).flatMap(_.trimAllToOpt).filter(Set("none", "service", "xpath")).getOrElse("none")
    val normUrls   = if (normAccess == "service") Option(allowedUrls).map(_.splitTo[List]().mkString(" ")).getOrElse("") else ""
    val accessAttr =
      if (normAccess == "none" && ! explicitAccessNone)
        Nil
      else
        List(FormRunnerSecretAccess.SecretAccessQName -> normAccess)
    val urlAttr =
      if (normUrls.nonEmpty)
        List(FormRunnerSecretAccess.SecretAllowedUrlsQName -> normUrls)
      else
        Nil
    (accessAttr ::: urlAttr).toMap
  }

  private def inspectEnvelopeMetadata(
    propertyName: String,
    envelope    : String,
    extAttrs    : Map[QName, String]
  ): (String, String, String) =
    Option(envelope).flatMap(_.trimAllToOpt) match {
      case None =>
        ("none", "", "")
      case Some(nonEmpty) =>
        ConfigurationSecretCrypto.inspectKekStatus(propertyName, nonEmpty, extAttrs) match {
          case KekStatus.Active(scheme, kid) =>
            ("active", scheme, kid)
          case KekStatus.Fallback(scheme, kid, _, _) =>
            ("fallback", scheme, kid)
          case KekStatus.Unreadable(schemeOpt, kidOpt, _) =>
            ("unreadable", schemeOpt.getOrElse(""), kidOpt.getOrElse(""))
        }
    }

  private def externalSourceForCandidates(
    candidateNames: List[String],
    profileOpt    : Option[String],
    hasDbEnvelope : Boolean
  ): String = {
    val inBoot =
      candidateNames.exists(n => ConfigurationSecretCrypto.bootExactPropertyStringOpt(n, profileOpt).isDefined)

    if (inBoot) {
      "boot"
    } else if (! hasDbEnvelope) {
      val combinedPsOpt =
        Try(CoreCrossPlatformSupport.properties)
          .toOption
          .orElse(Try(Properties.instance.getPropertySet).toOption)
      val inCombined =
        candidateNames.exists { n =>
          combinedPsOpt
            .flatMap(_.getPropertyOpt(n, profileOpt))
            .filter(p => p.name == n && (profileOpt.isEmpty || p.profiles.contains(profileOpt.get)))
            .flatMap(_.nonBlankStringValue)
            .isDefined
        }
      if (inCombined) "external" else "none"
    } else {
      "none"
    }
  }

  private def appendSystemSecretsBlock(
    parent   : Element,
    envelopes: scala.collection.Map[String, (String, String)]
  ): Unit = {
    val sysElem = parent.addElement("system-secrets")
    sysElem.addAttribute("kek-available", ConfigurationSecretCrypto.isKekAvailable.toString)
    sysElem.addAttribute(
      "active-kek",
      ConfigurationSecretCrypto.activeKekInfoOpt.map { case (s, k) => s"$s:$k" }.getOrElse("")
    )

    for (sysDef <- SystemSecrets) {
      val elem = sysElem.addElement(sysDef.key)
      val (boundName, envelope) =
        envelopes.get(sysDef.key) match {
          case Some((bn, env)) => (bn.trimAllToOpt.getOrElse(sysDef.propertyName), env.trim)
          case None            => (sysDef.propertyName, "")
        }
      val externalSrc  = externalSourceForCandidates(sysDef.allAcceptedNames, None, envelope.nonEmpty)
      val isConfigured = envelope.nonEmpty || externalSrc != "none"
      val (kekStatus, kekScheme, kekKid) = inspectEnvelopeMetadata(boundName, envelope, Map.empty)

      elem.addAttribute("name",                     sysDef.propertyName)
      elem.addAttribute("bound-property-name",      boundName)
      elem.addAttribute("requires-strong-password", sysDef.requiresStrongPassword.toString)
      elem.addAttribute("requires-saved-confirm",   sysDef.requiresSavedConfirm.toString)
      elem.addAttribute("envelope",                 envelope)
      elem.addAttribute("saved-envelope",           envelope)
      elem.addAttribute("session-base-envelope",    envelope)
      elem.addAttribute("saved-configured",         isConfigured.toString)
      elem.addAttribute("external-source",          externalSrc)
      elem.addAttribute("kek-status",               kekStatus)
      elem.addAttribute("kek-scheme",               kekScheme)
      elem.addAttribute("kek-kid",                  kekKid)
    }
  }

  private def appendScopedSecretsBlock(
    parent   : Element,
    envelopes: scala.collection.Map[String, (String, String)],
    app      : String,
    form     : String,
    profiles : String
  ): Unit = {
    val containerElem  = parent.addElement("scoped-secrets")
    val isGlobalUnprof = app == "*" && form == "*" && profiles.isEmpty
    val firstProfileOpt = profiles.splitTo[List]().headOption

    for (sDef <- ScopedSystemSecrets) {
      val canonicalName = if (isGlobalUnprof) sDef.globalPropertyName else sDef.scopedPropertyName(app, form)
      val (boundName, envelope) =
        envelopes.get(sDef.key) match {
          case Some((bn, env)) => (bn.trimAllToOpt.getOrElse(canonicalName), env.trim)
          case None            => (canonicalName, "")
        }
      val candidates =
        if (isGlobalUnprof)
          sDef.allAcceptedGlobalNames
        else
          sDef.allAcceptedBaseNames.map(b => s"$b.$app.$form")

      val externalSrc = externalSourceForCandidates(candidates, firstProfileOpt, envelope.nonEmpty)
      val (kekStatus, kekScheme, kekKid) = inspectEnvelopeMetadata(boundName, envelope, Map.empty)

      val elem = containerElem.addElement(sDef.key)
      elem.addAttribute("category",                 sDef.category)
      elem.addAttribute("name",                     canonicalName)
      elem.addAttribute("bound-property-name",      boundName)
      elem.addAttribute("requires-strong-password", "false")
      elem.addAttribute("requires-saved-confirm",   "false")
      elem.addAttribute("envelope",                 envelope)
      elem.addAttribute("external-source",          externalSrc)
      elem.addAttribute("kek-status",               kekStatus)
      elem.addAttribute("kek-scheme",               kekScheme)
      elem.addAttribute("kek-kid",                  kekKid)
    }
  }

  private def appendSecretsBlock(
    parent : Element,
    secrets: List[SecretEntry]
  ): Unit = {
    val secretsElem = parent.addElement("secrets")
    for (entry <- secrets) {
      val extMap = buildUserSecretExtMap(entry.access, entry.allowedUrls, entry.explicitAccessNone)

      val (kekStatus, kekScheme, kekKid) = inspectEnvelopeMetadata(entry.boundPropertyName, entry.envelope, extMap)

      val secretElem = secretsElem.addElement("secret")
      secretElem.addAttribute("name",                 entry.name)
      secretElem.addAttribute("bound-property-name",  entry.boundPropertyName)
      secretElem.addAttribute("access",               entry.access)
      secretElem.addAttribute("explicit-access-none", entry.explicitAccessNone.toString)
      secretElem.addAttribute("allowed-urls",         entry.allowedUrls)
      secretElem.addAttribute("envelope",             entry.envelope)
      secretElem.addAttribute("kek-status",           kekStatus)
      secretElem.addAttribute("kek-scheme",           kekScheme)
      secretElem.addAttribute("kek-kid",              kekKid)
    }
  }

  private def appendS3ConfigsBlock(
    parent   : Element,
    s3Configs: scala.collection.Map[String, S3ConfigState]
  ): Unit = {
    val containerElem = parent.addElement("s3-configs")
    for ((configName, st) <- s3Configs) {
      val pfx       = s"${FormRunnerSecretAccess.S3PropertyPrefix}$configName."
      val bucketVal = st.bucketOpt.getOrElse("")
      val bucketSrc = externalSourceForCandidates(List(s"${pfx}bucket"), None, bucketVal.nonEmpty)

      val cfgElem = containerElem.addElement("s3-config")
      cfgElem.addAttribute("name",                   configName)
      cfgElem.addAttribute("bucket",                 bucketVal)
      cfgElem.addAttribute("bucket-external-source", bucketSrc)
      cfgElem.addAttribute("endpoint",               st.endpointOpt.getOrElse(""))
      cfgElem.addAttribute("region",                 st.regionOpt.getOrElse(""))
      cfgElem.addAttribute("force-path-style",       st.forcePathStyleOpt.getOrElse("__default__"))

      def appendKeyElem(fieldName: String, envOpt: Option[(String, String)]): Unit = {
        val canonicalProp = s"$pfx$fieldName"
        val (boundProp, env) =
          envOpt match {
            case Some((bn, e)) => (bn.trimAllToOpt.getOrElse(canonicalProp), e.trim)
            case None          => (canonicalProp, "")
          }
        val extSrc                         = externalSourceForCandidates(List(canonicalProp), None, env.nonEmpty)
        val (kekStatus, kekScheme, kekKid) = inspectEnvelopeMetadata(boundProp, env, Map.empty)
        val keyElem                        = cfgElem.addElement(fieldName)
        keyElem.addAttribute("name",                canonicalProp)
        keyElem.addAttribute("bound-property-name", boundProp)
        keyElem.addAttribute("envelope",            env)
        keyElem.addAttribute("external-source",     extSrc)
        keyElem.addAttribute("kek-status",          kekStatus)
        keyElem.addAttribute("kek-scheme",          kekScheme)
        keyElem.addAttribute("kek-kid",             kekKid)
      }

      appendKeyElem(FormRunnerSecretAccess.S3AccessKeyField,       st.accessKeyEnvelopeOpt)
      appendKeyElem(FormRunnerSecretAccess.S3SecretAccessKeyField, st.secretAccessKeyEnvOpt)
    }
  }

  def s3ConfigExternalInfoDom(
    rawConfigName       : String,
    hasDbBucket         : Boolean,
    hasDbAccessKey      : Boolean,
    hasDbSecretAccessKey: Boolean
  ): Document = {
    val doc  = Document("s3-external")
    val root = doc.getRootElement
    val name = Option(rawConfigName).map(_.trimAllToEmpty).getOrElse("")
    if (FormRunnerSecretAccess.isValidS3ConfigName(name)) {
      val pfx = s"${FormRunnerSecretAccess.S3PropertyPrefix}$name."
      root.addAttribute("bucket-source",          externalSourceForCandidates(List(s"${pfx}bucket"),          None, hasDbBucket))
      root.addAttribute("accesskey-source",       externalSourceForCandidates(List(s"${pfx}accesskey"),       None, hasDbAccessKey))
      root.addAttribute("secretaccesskey-source", externalSourceForCandidates(List(s"${pfx}secretaccesskey"), None, hasDbSecretAccessKey))
    } else {
      root.addAttribute("bucket-source",          "none")
      root.addAttribute("accesskey-source",       "none")
      root.addAttribute("secretaccesskey-source", "none")
    }
    doc
  }

  private lazy val SecretGeneratorRandom = new java.security.SecureRandom()

  def generateFormattedRandomSecret(): String = {
    val charsPerGroup = 8
    val groupCount    = 4
    val totalChars    = charsPerGroup * groupCount
    val alphabetLen   = GeneratedSecretAlphabet.length // 62
    val maxUnbiased   = (256 / alphabetLen) * alphabetLen // 248

    val randomBatch = new Array[Byte](32)
    val sb          = new java.lang.StringBuilder(totalChars + groupCount - 1)
    var generated   = 0
    while (generated < totalChars) {
      SecretGeneratorRandom.nextBytes(randomBatch)
      var i = 0
      while (i < randomBatch.length && generated < totalChars) {
        val unsigned = randomBatch(i) & 0xff
        if (unsigned < maxUnbiased) {
          if (generated > 0 && generated % charsPerGroup == 0)
            sb.append('-')
          sb.append(GeneratedSecretAlphabet.charAt(unsigned % alphabetLen))
          generated += 1
        }
        i += 1
      }
    }
    sb.toString
  }

  def checkAllowedPlaintextCustomPropertyName(rawName: String): Boolean =
    Option(rawName).flatMap(_.trimAllToOpt).forall { trimmed =>
      ! ConfigurationSecretCrypto.isForbiddenDatabaseProperty(trimmed)            &&
      ! FormBuilderPermissionsOps.isForbiddenDatabaseConfigurationProperty(trimmed) &&
      ! PropertySet.isSensitivePropertyName(trimmed)                              &&
      ! FormRunnerSecretAccess.isUserSecretPropertyName(trimmed)
    }

  private def isAllowedTargetSecretProperty(propertyName: String, isUserSecret: Boolean): Boolean =
    if (isUserSecret)
      FormRunnerSecretAccess.isUserSecretPropertyName(propertyName)
    else
      FormRunnerSecretAccess.isAllowedEncryptedSystemProperty(propertyName)

  private def buildCryptoResultDom(
    ok               : Boolean,
    envelope         : String = "",
    kekStatus        : String = "none",
    kekScheme        : String = "",
    kekKid           : String = "",
    boundPropertyName: String = "",
    error            : String = ""
  ): Document = {
    val doc  = Document("result")
    val root = doc.getRootElement
    root.addAttribute("ok",         ok.toString)
    root.addAttribute("envelope",   envelope)
    root.addAttribute("kek-status", kekStatus)
    root.addAttribute("kek-scheme", kekScheme)
    root.addAttribute("kek-kid",    kekKid)
    if (boundPropertyName.nonEmpty)
      root.addAttribute("bound-property-name", boundPropertyName)
    if (error.nonEmpty)
      root.addAttribute("error", error)
    doc
  }

  def encryptSecretToResultDom(
    propertyName: String,
    isUserSecret: Boolean,
    plaintext   : String,
    access      : String,
    allowedUrls : String
  ): Document = {
    val trimmedName = Option(propertyName).map(_.trimAllToEmpty).getOrElse("")
    if (! isAllowedTargetSecretProperty(trimmedName, isUserSecret)) {
      buildCryptoResultDom(ok = false, error = s"Encrypting regular property `$trimmedName` is not supported")
    } else {
      val extMap = if (isUserSecret) buildUserSecretExtMap(access, allowedUrls) else Map.empty[QName, String]
      Try(ConfigurationSecretCrypto.encrypt(trimmedName, plaintext, extMap)) match {
        case Success(envelope) =>
          val (status, scheme, kid) = inspectEnvelopeMetadata(trimmedName, envelope, extMap)
          buildCryptoResultDom(ok = true, envelope = envelope, kekStatus = status, kekScheme = scheme, kekKid = kid)
        case Failure(e) =>
          buildCryptoResultDom(ok = false, error = Option(e.getMessage).getOrElse(e.getClass.getSimpleName))
      }
    }
  }

  def rewrapSecretToResultDom(
    fromPropertyName      : String,
    fromIsUserSecret      : Boolean,
    fromAccess            : String,
    fromAllowedUrls       : String,
    fromExplicitAccessNone: Boolean,
    toPropertyName        : String,
    toIsUserSecret        : Boolean,
    toAccess              : String,
    toAllowedUrls         : String,
    envelope              : String
  ): Document = {
    val trimmedFrom = Option(fromPropertyName).map(_.trimAllToEmpty).getOrElse("")
    val trimmedTo   = Option(toPropertyName).map(_.trimAllToEmpty).getOrElse("")
    if (! isAllowedTargetSecretProperty(trimmedFrom, fromIsUserSecret) || ! isAllowedTargetSecretProperty(trimmedTo, toIsUserSecret)) {
      buildCryptoResultDom(ok = false, error = s"Encrypting regular property `$trimmedTo` is not supported")
    } else {
      val fromExt = if (fromIsUserSecret) buildUserSecretExtMap(fromAccess, fromAllowedUrls, fromExplicitAccessNone) else Map.empty[QName, String]
      val toExt   = if (toIsUserSecret)   buildUserSecretExtMap(toAccess,   toAllowedUrls,   explicitAccessNone = false) else Map.empty[QName, String]

      ConfigurationSecretCrypto.rewrapToActiveKek(
        fromPropertyName        = trimmedFrom,
        toPropertyName          = trimmedTo,
        envelope                = Option(envelope).map(_.trimAllToEmpty).getOrElse(""),
        fromExtensionAttributes = fromExt,
        toExtensionAttributes   = toExt
      ) match {
        case Success(rewrapped) =>
          val (status, scheme, kid) = inspectEnvelopeMetadata(trimmedTo, rewrapped, toExt)
          buildCryptoResultDom(ok = true, envelope = rewrapped, kekStatus = status, kekScheme = scheme, kekKid = kid)
        case Failure(e) =>
          buildCryptoResultDom(ok = false, error = Option(e.getMessage).getOrElse(e.getClass.getSimpleName))
      }
    }
  }

  def promoteBootFieldEncryptionToFallbackDom(): Document =
    ConfigurationSecretCrypto.bootExactPropertyOpt(FormRunnerSecretAccess.FieldEncryptionPasswordProperty) match {
      case Some(bootProp) if bootProp.encrypted =>
        rewrapSecretToResultDom(
          fromPropertyName       = bootProp.name,
          fromIsUserSecret       = false,
          fromAccess             = "none",
          fromAllowedUrls        = "",
          fromExplicitAccessNone = false,
          toPropertyName         = FormRunnerSecretAccess.FieldEncryptionPasswordFallbackProperty,
          toIsUserSecret         = false,
          toAccess               = "none",
          toAllowedUrls          = "",
          envelope               = bootProp.stringValue
        )
      case Some(bootProp) =>
        encryptSecretToResultDom(
          propertyName = FormRunnerSecretAccess.FieldEncryptionPasswordFallbackProperty,
          isUserSecret = false,
          plaintext    = bootProp.stringValue,
          access       = "none",
          allowedUrls  = ""
        )
      case None =>
        buildCryptoResultDom(ok = false, error = "No boot field-encryption password configured")
    }

  def importBootSecretToResultDom(
    kind     : String,
    secretKey: String,
    appOrName: String,
    form     : String,
    profiles : String
  ): Document = {
    val trimmedKind = Option(kind).map(_.trimAllToEmpty).getOrElse("")
    val trimmedKey  = Option(secretKey).map(_.trimAllToEmpty).getOrElse("")
    val trimmedApp  = Option(appOrName).map(_.trimAllToEmpty).getOrElse("")
    val trimmedForm = Option(form).map(_.trimAllToEmpty).getOrElse("")
    val trimmedProf = Option(profiles).map(_.trimAllToEmpty).getOrElse("")

    final case class BootImportSpec(
      canonicalName         : String,
      candidateNames        : List[String],
      profileOpt            : Option[String],
      requiresStrongPassword: Boolean
    )

    val specOpt: Option[BootImportSpec] =
      trimmedKind match {
        case "system" =>
          SystemSecrets.find(_.key == trimmedKey).map { sysDef =>
            BootImportSpec(
              canonicalName          = sysDef.propertyName,
              candidateNames         = sysDef.allAcceptedNames,
              profileOpt             = None,
              requiresStrongPassword = sysDef.requiresStrongPassword
            )
          }
        case "scoped" =>
          val effApp          = if (trimmedApp.nonEmpty) trimmedApp else "*"
          val effForm         = if (trimmedForm.nonEmpty) trimmedForm else "*"
          val isGlobalUnprof  = effApp == "*" && effForm == "*" && trimmedProf.isEmpty
          val firstProfileOpt = trimmedProf.splitTo[List]().headOption
          ScopedSystemSecrets.find(_.key == trimmedKey).map { sDef =>
            val canonicalName = if (isGlobalUnprof) sDef.globalPropertyName else sDef.scopedPropertyName(effApp, effForm)
            val candidates    = if (isGlobalUnprof) sDef.allAcceptedGlobalNames else sDef.allAcceptedBaseNames.map(b => s"$b.$effApp.$effForm")
            BootImportSpec(
              canonicalName          = canonicalName,
              candidateNames         = candidates,
              profileOpt             = firstProfileOpt,
              requiresStrongPassword = false
            )
          }
        case "s3"
          if FormRunnerSecretAccess.isValidS3ConfigName(trimmedApp) &&
             (trimmedKey == FormRunnerSecretAccess.S3AccessKeyField || trimmedKey == FormRunnerSecretAccess.S3SecretAccessKeyField) =>
          val canonicalName = s"${FormRunnerSecretAccess.S3PropertyPrefix}$trimmedApp.$trimmedKey"
          Some(
            BootImportSpec(
              canonicalName          = canonicalName,
              candidateNames         = List(canonicalName),
              profileOpt             = None,
              requiresStrongPassword = false
            )
          )
        case _ =>
          None
      }

    specOpt match {
      case None =>
        buildCryptoResultDom(ok = false, error = s"Unsupported boot secret import target `$trimmedKind:$trimmedKey`")
      case Some(spec) =>
        spec.candidateNames.iterator.flatMap(n => ConfigurationSecretCrypto.bootExactPropertyOpt(n, spec.profileOpt)).nextOption() match {
          case None =>
            buildCryptoResultDom(ok = false, error = s"Property `${spec.canonicalName}` is not configured in properties-local.xml")
          case Some(bootProp) if bootProp.encrypted =>
            val doc =
              rewrapSecretToResultDom(
                fromPropertyName       = bootProp.name,
                fromIsUserSecret       = false,
                fromAccess             = "none",
                fromAllowedUrls        = "",
                fromExplicitAccessNone = false,
                toPropertyName         = spec.canonicalName,
                toIsUserSecret         = false,
                toAccess               = "none",
                toAllowedUrls          = "",
                envelope               = bootProp.stringValue
              )
            doc.getRootElement.addAttribute("bound-property-name", spec.canonicalName)
            doc
          case Some(bootProp) =>
            val rawValue = bootProp.stringValue
            val effectiveValueOpt =
              if (spec.requiresStrongPassword) {
                Some(rawValue).filter(_.nonEmpty)
              } else {
                val evaluated =
                  if (rawValue.contains("{"))
                    Try(SaxonPropertyFunction.evaluatePropertyAsAvt(bootProp)).getOrElse(rawValue)
                  else
                    rawValue
                evaluated.trimAllToOpt
              }

            effectiveValueOpt match {
              case None =>
                buildCryptoResultDom(ok = false, error = s"Property `${bootProp.name}` in properties-local.xml evaluated to an empty value")
              case Some(effectiveValue)
                if spec.requiresStrongPassword &&
                   ConfigurationSecretCrypto.isBootFipsModeEnabled &&
                   effectiveValue.getBytes(CharsetNames.Utf8).length < MinOperationalPasswordUtf8Bytes =>
                buildCryptoResultDom(
                  ok    = false,
                  error = s"Password for `${bootProp.name}` in properties-local.xml is shorter than the $MinOperationalPasswordUtf8Bytes-byte FIPS minimum"
                )
              case Some(effectiveValue) =>
                val doc =
                  encryptSecretToResultDom(
                    propertyName = spec.canonicalName,
                    isUserSecret = false,
                    plaintext    = effectiveValue,
                    access       = "none",
                    allowedUrls  = ""
                  )
                doc.getRootElement.addAttribute("bound-property-name", spec.canonicalName)
                doc
            }
        }
    }
  }

  def rewrapAllSecretsInConfigurationDom(configDoc: Document): Unit =
    Option(configDoc.getRootElement).foreach { configRoot =>
      Option(configRoot.element("system-secrets")).foreach { sysElem =>
        sysElem.addAttribute("kek-available", ConfigurationSecretCrypto.isKekAvailable.toString)
        sysElem.addAttribute(
          "active-kek",
          ConfigurationSecretCrypto.activeKekInfoOpt.map { case (s, k) => s"$s:$k" }.getOrElse("")
        )
        for {
          sysDef   <- SystemSecrets
          elem     <- Option(sysElem.element(sysDef.key))
          envelope <- elem.attributeValueOpt("envelope").flatMap(_.trimAllToOpt)
        } {
          val boundPropName = elem.attributeValueOpt("bound-property-name").flatMap(_.trimAllToOpt).getOrElse(sysDef.propertyName)
          ConfigurationSecretCrypto.rewrapToActiveKek(
            fromPropertyName = boundPropName,
            toPropertyName   = sysDef.propertyName,
            envelope         = envelope
          ) match {
            case Success(updatedEnvelope) =>
              val (status, scheme, kid) = inspectEnvelopeMetadata(sysDef.propertyName, updatedEnvelope, Map.empty)
              val wasBase = elem.attributeValueOpt("session-base-envelope").contains(envelope)
              elem.addAttribute("envelope",            updatedEnvelope)
              elem.addAttribute("bound-property-name", sysDef.propertyName)
              if (wasBase)
                elem.addAttribute("session-base-envelope", updatedEnvelope)
              elem.addAttribute("kek-status", status)
              elem.addAttribute("kek-scheme", scheme)
              elem.addAttribute("kek-kid",    kid)
            case Failure(_) =>
              val (status, scheme, kid) = inspectEnvelopeMetadata(boundPropName, envelope, Map.empty)
              elem.addAttribute("kek-status", status)
              elem.addAttribute("kek-scheme", scheme)
              elem.addAttribute("kek-kid",    kid)
          }
        }
      }

      def rewrapSecretContainer(secretsElemOpt: Option[Element], app: String, form: String): Unit =
        for {
          secretsElem <- secretsElemOpt.toList
          secretElem  <- secretsElem.elements("secret")
          secretName  <- secretElem.attributeValueOpt("name").flatMap(_.trimAllToOpt)
          if FormRunnerSecretAccess.isValidSecretName(secretName)
          envelope    <- secretElem.attributeValueOpt("envelope").flatMap(_.trimAllToOpt)
        } {
          val targetPropName     = s"${FormRunnerSecretAccess.SecretPropertyPrefix}$secretName.$app.$form"
          val boundPropName      = secretElem.attributeValueOpt("bound-property-name").flatMap(_.trimAllToOpt).getOrElse(targetPropName)
          val access             = secretElem.attributeValueOpt("access").getOrElse("none")
          val allowedUrls        = secretElem.attributeValueOpt("allowed-urls").getOrElse("")
          val explicitAccessNone = secretElem.attributeValueOpt("explicit-access-none").contains("true")
          val fromExt            = buildUserSecretExtMap(access, allowedUrls, explicitAccessNone)
          val toExt              = buildUserSecretExtMap(access, allowedUrls, explicitAccessNone = false)

          ConfigurationSecretCrypto.rewrapToActiveKek(
            fromPropertyName        = boundPropName,
            toPropertyName          = targetPropName,
            envelope                = envelope,
            fromExtensionAttributes = fromExt,
            toExtensionAttributes   = toExt
          ) match {
            case Success(rewrapped) =>
              val (status, scheme, kid) = inspectEnvelopeMetadata(targetPropName, rewrapped, toExt)
              secretElem.addAttribute("envelope",             rewrapped)
              secretElem.addAttribute("bound-property-name",  targetPropName)
              secretElem.addAttribute("explicit-access-none", "false")
              secretElem.addAttribute("kek-status",           status)
              secretElem.addAttribute("kek-scheme",           scheme)
              secretElem.addAttribute("kek-kid",              kid)
            case Failure(_) =>
              val (status, scheme, kid) = inspectEnvelopeMetadata(boundPropName, envelope, fromExt)
              secretElem.addAttribute("kek-status", status)
              secretElem.addAttribute("kek-scheme", scheme)
              secretElem.addAttribute("kek-kid",    kid)
          }
        }

      def rewrapScopedSecretsContainer(scopedElemOpt: Option[Element], app: String, form: String): Unit =
        for {
          scopedElem <- scopedElemOpt.toList
          sDef       <- ScopedSystemSecrets
          elem       <- Option(scopedElem.element(sDef.key))
          envelope   <- elem.attributeValueOpt("envelope").flatMap(_.trimAllToOpt)
        } {
          val targetPropName = sDef.scopedPropertyName(app, form)
          val boundPropName  = elem.attributeValueOpt("bound-property-name").flatMap(_.trimAllToOpt).getOrElse(targetPropName)
          ConfigurationSecretCrypto.rewrapToActiveKek(
            fromPropertyName = boundPropName,
            toPropertyName   = targetPropName,
            envelope         = envelope
          ) match {
            case Success(rewrapped) =>
              val (status, scheme, kid) = inspectEnvelopeMetadata(targetPropName, rewrapped, Map.empty)
              elem.addAttribute("name",                targetPropName)
              elem.addAttribute("bound-property-name", targetPropName)
              elem.addAttribute("envelope",            rewrapped)
              elem.addAttribute("kek-status",          status)
              elem.addAttribute("kek-scheme",          scheme)
              elem.addAttribute("kek-kid",             kid)
            case Failure(_) =>
              val (status, scheme, kid) = inspectEnvelopeMetadata(boundPropName, envelope, Map.empty)
              elem.addAttribute("kek-status", status)
              elem.addAttribute("kek-scheme", scheme)
              elem.addAttribute("kek-kid",    kid)
          }
        }

      rewrapScopedSecretsContainer(Option(configRoot.element("scoped-secrets")), "*", "*")
      rewrapSecretContainer(Option(configRoot.element("secrets")), "*", "*")
      for {
        s3ConfigsElem <- Option(configRoot.element("s3-configs")).toList
        cfgElem       <- s3ConfigsElem.elements("s3-config")
        configName    <- cfgElem.attributeValueOpt("name").flatMap(_.trimAllToOpt)
        if FormRunnerSecretAccess.isValidS3ConfigName(configName)
        fieldName     <- List(FormRunnerSecretAccess.S3AccessKeyField, FormRunnerSecretAccess.S3SecretAccessKeyField)
        keyElem       <- Option(cfgElem.element(fieldName)).toList
        envelope      <- keyElem.attributeValueOpt("envelope").flatMap(_.trimAllToOpt)
      } {
        val targetPropName = s"${FormRunnerSecretAccess.S3PropertyPrefix}$configName.$fieldName"
        val boundPropName  = keyElem.attributeValueOpt("bound-property-name").flatMap(_.trimAllToOpt).getOrElse(targetPropName)
        ConfigurationSecretCrypto.rewrapToActiveKek(
          fromPropertyName = boundPropName,
          toPropertyName   = targetPropName,
          envelope         = envelope
        ) match {
          case Success(rewrapped) =>
            val (status, scheme, kid) = inspectEnvelopeMetadata(targetPropName, rewrapped, Map.empty)
            keyElem.addAttribute("name",                targetPropName)
            keyElem.addAttribute("bound-property-name", targetPropName)
            keyElem.addAttribute("envelope",            rewrapped)
            keyElem.addAttribute("kek-status",          status)
            keyElem.addAttribute("kek-scheme",          scheme)
            keyElem.addAttribute("kek-kid",             kid)
          case Failure(_) =>
            val (status, scheme, kid) = inspectEnvelopeMetadata(boundPropName, envelope, Map.empty)
            keyElem.addAttribute("kek-status", status)
            keyElem.addAttribute("kek-scheme", scheme)
            keyElem.addAttribute("kek-kid",    kid)
        }
      }
      for {
        overridesElem <- Option(configRoot.element("app-form-overrides")).toList
        overrideElem  <- overridesElem.elements("override")
      } {
        val app  = overrideElem.attributeValueOpt("app").flatMap(_.trimAllToOpt).getOrElse("*")
        val form = overrideElem.attributeValueOpt("form").flatMap(_.trimAllToOpt).getOrElse("*")
        rewrapScopedSecretsContainer(Option(overrideElem.element("scoped-secrets")), app, form)
        rewrapSecretContainer(Option(overrideElem.element("secrets")), app, form)
      }
    }

  private def appendControlSettingsBlock(
    parent         : Element,
    controlSettings: scala.collection.Map[String, scala.collection.Map[QName, String]],
    catalog        : ControlSettingsSupport.Catalog
  ): Unit = {
    val containerElem = parent.addElement("control-settings")
    for {
      descriptor <- catalog.descriptors.sortBy(_.displayName("en").toLowerCase)
      attMap     <- controlSettings.get(descriptor.qNameString)
      if attMap.nonEmpty
    } {
      val compElem = containerElem.addElement(descriptor.directQName)
      for ((attrQName, v) <- attMap)
        compElem.addAttribute(attrQName, v)
    }
  }

  private def appendStyleThemeElem(
    parent   : Element,
    name     : String,
    base     : String,
    variables: scala.collection.Map[StyleVariableKey, String]
  ): Unit = {
    val themeElem = parent.addElement("theme")
    themeElem.addAttribute("name", name)
    themeElem.addAttribute("base", base)
    for ((key, v) <- variables) {
      val variableElem = themeElem.addElement("variable")
      variableElem.addAttribute("name", key.name)
      variableElem.addAttribute("variant", key.variant)
      variableElem.setText(v)
    }
  }

  def normalizeOverridesDom(configDoc: Document): Unit =
    for {
      configRoot    <- Option(configDoc.getRootElement)
      overridesElem <- Option(configRoot.element("app-form-overrides"))
    } {
      val initialElems = overridesElem.elements("override").toList
      val seenScopes   = mutable.LinkedHashSet.empty[OverrideScope]
      val keptElems    = mutable.ListBuffer.empty[Element]

      for (elem <- initialElems) {
        val app         = elem.attributeValueOpt("app").flatMap(_.trimAllToOpt).getOrElse("*")
        val form        = elem.attributeValueOpt("form").flatMap(_.trimAllToOpt).getOrElse("*")
        val profileList = elem.attributeValueOpt("profiles").toList.flatMap(_.splitTo[List]()).distinct
        val profiles    = profileList.mkString(" ")
        val scope       = OverrideScope(app, form, profileList.sorted.mkString(" "))

        elem.addAttribute("app", app)
        elem.addAttribute("form", form)
        elem.addAttribute("profiles", profiles)

        // If an override's app or form was renamed in the Scope dialog, re-wrap any scoped system or user secrets so their AAD stays bound to the new scope
        for {
          scopedElem <- Option(elem.element("scoped-secrets")).toList
          sDef       <- ScopedSystemSecrets
          sElem      <- Option(scopedElem.element(sDef.key))
        } {
          val targetPropName = sDef.scopedPropertyName(app, form)
          sElem.addAttribute("name", targetPropName)
          sElem.attributeValueOpt("envelope").flatMap(_.trimAllToOpt) match {
            case Some(envelope) =>
              val boundPropName = sElem.attributeValueOpt("bound-property-name").flatMap(_.trimAllToOpt).getOrElse(targetPropName)
              if (boundPropName != targetPropName) {
                ConfigurationSecretCrypto.rewrapToActiveKek(boundPropName, targetPropName, envelope).foreach { rewrapped =>
                  val (status, scheme, kid) = inspectEnvelopeMetadata(targetPropName, rewrapped, Map.empty)
                  sElem.addAttribute("envelope",            rewrapped)
                  sElem.addAttribute("bound-property-name", targetPropName)
                  sElem.addAttribute("kek-status",          status)
                  sElem.addAttribute("kek-scheme",          scheme)
                  sElem.addAttribute("kek-kid",             kid)
                }
              }
            case None =>
              sElem.addAttribute("bound-property-name", targetPropName)
          }
        }

        for {
          secretsElem <- Option(elem.element("secrets")).toList
          secretElem  <- secretsElem.elements("secret")
          secretName  <- secretElem.attributeValueOpt("name").flatMap(_.trimAllToOpt)
          if FormRunnerSecretAccess.isValidSecretName(secretName)
          envelope    <- secretElem.attributeValueOpt("envelope").flatMap(_.trimAllToOpt)
        } {
          val targetPropName     = s"${FormRunnerSecretAccess.SecretPropertyPrefix}$secretName.$app.$form"
          val boundPropName      = secretElem.attributeValueOpt("bound-property-name").flatMap(_.trimAllToOpt).getOrElse(targetPropName)
          if (boundPropName != targetPropName) {
            val access             = secretElem.attributeValueOpt("access").getOrElse("none")
            val allowedUrls        = secretElem.attributeValueOpt("allowed-urls").getOrElse("")
            val explicitAccessNone = secretElem.attributeValueOpt("explicit-access-none").contains("true")
            val fromExt            = buildUserSecretExtMap(access, allowedUrls, explicitAccessNone)
            val toExt              = buildUserSecretExtMap(access, allowedUrls, explicitAccessNone = false)
            ConfigurationSecretCrypto.rewrapToActiveKek(boundPropName, targetPropName, envelope, fromExt, toExt).foreach { rewrapped =>
              val (status, scheme, kid) = inspectEnvelopeMetadata(targetPropName, rewrapped, toExt)
              secretElem.addAttribute("envelope",             rewrapped)
              secretElem.addAttribute("bound-property-name",  targetPropName)
              secretElem.addAttribute("explicit-access-none", "false")
              secretElem.addAttribute("kek-status",           status)
              secretElem.addAttribute("kek-scheme",           scheme)
              secretElem.addAttribute("kek-kid",              kid)
            }
          }
        }

        if ((app != "*" || form != "*" || profiles.nonEmpty) && ! seenScopes.contains(scope)) {
          seenScopes += scope
          keptElems  += elem
        }
      }

      // Ensure an unprofiled parent Application row (app / *) exists whenever any override references `app`
      // (whether a profiled app override `app / * [p]`, a form override `app / form`, or a profiled form override `app / form [p]`)
      val appsNeedingParent =
        seenScopes.iterator.collect {
          case OverrideScope(app, _, _) if app.nonEmpty && app != "*" => app
        }.toList.distinct

      for (app <- appsNeedingParent) {
        val parentScope = OverrideScope(app, "*", "")
        if (! seenScopes.contains(parentScope)) {
          val parentElem = Element("override")
          parentElem.addAttribute("id", "")
          parentElem.addAttribute("app", app)
          parentElem.addAttribute("form", "*")
          parentElem.addAttribute("profiles", "")
          appendCuratedBlock(parentElem, Map.empty, appFormOnly = true)
          appendDetailButtonsBlock(parentElem, None)
          appendResourcesBlock(parentElem, Map.empty, Map.empty)
          appendProcessesBlock(parentElem, Map.empty)
          parentElem.addElement("control-settings")
          appendScopedSecretsBlock(parentElem, Map.empty, app, "*", "")
          parentElem.addElement("secrets")
          seenScopes += parentScope
          keptElems  += parentElem
        }
      }

      // Ensure an unprofiled parent Form row (app / form) exists whenever a profiled form override (app / form [p]) exists,
      // so profiled form overrides indent cleanly under their unprofiled (app / form) row
      val appFormsNeedingParent =
        seenScopes.iterator.collect {
          case OverrideScope(app, form, profiles)
            if app.nonEmpty && app != "*" && form.nonEmpty && form != "*" && profiles.nonEmpty =>
            (app, form)
        }.toList.distinct

      for ((app, form) <- appFormsNeedingParent) {
        val parentScope = OverrideScope(app, form, "")
        if (! seenScopes.contains(parentScope)) {
          val parentElem = Element("override")
          parentElem.addAttribute("id", "")
          parentElem.addAttribute("app", app)
          parentElem.addAttribute("form", form)
          parentElem.addAttribute("profiles", "")
          appendCuratedBlock(parentElem, Map.empty, appFormOnly = true)
          appendDetailButtonsBlock(parentElem, None)
          appendResourcesBlock(parentElem, Map.empty, Map.empty)
          appendProcessesBlock(parentElem, Map.empty)
          parentElem.addElement("control-settings")
          appendScopedSecretsBlock(parentElem, Map.empty, app, form, "")
          parentElem.addElement("secrets")
          seenScopes += parentScope
          keptElems  += parentElem
        }
      }

      // Sort in canonical tree order:
      // Global [profile] (L1) -> App (L1) -> App [profile] (L2) -> Form (L2) -> Form [profile] (L3)
      def treeSortKey(elem: Element): ((Int, String, String), (Int, String, String), (Int, String)) = {
        val app      = elem.attributeValueOpt("app").flatMap(_.trimAllToOpt).getOrElse("*")
        val form     = elem.attributeValueOpt("form").flatMap(_.trimAllToOpt).getOrElse("*")
        val profiles = elem.attributeValueOpt("profiles").getOrElse("")
        (
          (if (app == "*") 0 else 1, app.toLowerCase, app),
          (if (form == "*") 0 else 1, form.toLowerCase, form),
          (if (profiles.isEmpty) 0 else 1, profiles)
        )
      }

      val sortedElems = keptElems.toList.sortBy(treeSortKey)

      // Assign unique non-empty @id values while preserving any existing unique @id
      val usedIds = mutable.Set.empty[String]
      var nextSeq = 1
      def freshId(): String = {
        var candidate = s"scope-$nextSeq"
        nextSeq += 1
        while (usedIds.contains(candidate)) {
          candidate = s"scope-$nextSeq"
          nextSeq += 1
        }
        usedIds += candidate
        candidate
      }

      // First pass: reserve the first occurrence of every non-empty @id so synthesized parent rows never steal an existing @id
      val preservedElems = mutable.Set.empty[Element]
      for (elem <- sortedElems) {
        elem.attributeValueOpt("id").flatMap(_.trimAllToOpt) match {
          case Some(existingId) if ! usedIds.contains(existingId) =>
            usedIds        += existingId
            preservedElems += elem
            elem.addAttribute("id", existingId)
          case _ =>
        }
      }

      // Second pass: assign fresh unique @id values to any element without a preserved @id
      for (elem <- sortedElems if ! preservedElems.contains(elem))
        elem.addAttribute("id", freshId())

      for (elem <- initialElems)
        elem.detach()
      for (elem <- sortedElems)
        overridesElem.add(elem)
    }

  def configurationDomToPropertiesDom(configDoc: Document): Document = {
    val propertiesDoc  = Document("properties")
    val propertiesRoot = propertiesDoc.getRootElement

    val configRootOpt = Option(configDoc.getRootElement)

    // Restore custom namespaces if any, merged with standard property namespaces for XPath evaluation
    val restoredCustomNamespaces =
      for {
        configRoot  <- configRootOpt.toList
        nsContainer <- configRoot.elements("custom-namespaces")
        nsElem      <- nsContainer.elements("ns")
        prefix      <- nsElem.attributeValueOpt("prefix").flatMap(_.trimAllToOpt)
        uri         <- nsElem.attributeValueOpt("uri").flatMap(_.trimAllToOpt)
        if ! StandardNamespacePrefixes(prefix)
      } yield prefix -> uri

    val allPropsNamespaces = mutable.LinkedHashMap.from(StandardPropertyNamespaces) ++ restoredCustomNamespaces
    for ((prefix, uri) <- allPropsNamespaces)
      propertiesRoot.add(Namespace(prefix, uri))

    def appendProperty(
      name               : String,
      xsType             : String,
      value              : String,
      profiles           : String               = "",
      processorName      : String               = "",
      encrypted          : Boolean              = false,
      extensionAttributes: List[(QName, String)] = Nil
    ): Unit = {
      val propElem = propertiesRoot.addElement("property")
      propElem.addAttribute("as", xsType)
      propElem.addAttribute("name", name)
      if (profiles.nonEmpty)
        propElem.addAttribute("profiles", profiles)
      if (processorName.nonEmpty)
        propElem.addAttribute("processor-name", processorName)
      if (encrypted)
        propElem.addAttribute("encrypted", "true")
      for ((attrQName, attrVal) <- extensionAttributes)
        propElem.addAttribute(attrQName, attrVal)

      if (value.contains('\n') || value.contains('\r'))
        propElem.setText(value)
      else
        propElem.addAttribute("value", value)
    }

    def appendSecretProperties(secretsElemOpt: Option[Element], app: String, form: String, scopeProfiles: String = ""): Unit =
      for {
        secretsElem <- secretsElemOpt.toList
        secretElem  <- secretsElem.elements("secret")
        secretName  <- secretElem.attributeValueOpt("name").flatMap(_.trimAllToOpt)
        if FormRunnerSecretAccess.isValidSecretName(secretName)
        envelope    <- secretElem.attributeValueOpt("envelope").flatMap(_.trimAllToOpt)
      } {
        val access             = secretElem.attributeValueOpt("access").getOrElse("none")
        val allowedUrls        = secretElem.attributeValueOpt("allowed-urls").getOrElse("")
        val explicitAccessNone = secretElem.attributeValueOpt("explicit-access-none").contains("true")
        val extList            = buildUserSecretExtMap(access, allowedUrls, explicitAccessNone).toList
        appendProperty(
          name                = s"${FormRunnerSecretAccess.SecretPropertyPrefix}$secretName.$app.$form",
          xsType              = XsString,
          value               = envelope,
          profiles            = scopeProfiles,
          encrypted           = true,
          extensionAttributes = extList
        )
      }

    def appendResourceProperties(resourcesElemOpt: Option[Element], app: String, form: String): Unit =
      for {
        resourcesElem <- resourcesElemOpt.toList
        msgElem       <- resourcesElem.elements("message")
        lang          <- msgElem.attributeValueOpt(XMLConstants.XML_LANG_QNAME).orElse(msgElem.attributeValueOpt("lang")).flatMap(_.trimAllToOpt)
        resName       <- msgElem.attributeValueOpt("name").flatMap(_.trimAllToOpt)
      } {
        val isHtml       = msgElem.attributeValueOpt("html").exists(_.trim == "true")
        val value        = msgElem.getText
        val fullPropName = s"$ResourcePropertyPrefix$app.$form.$lang.$resName"

        appendProperty(
          name   = fullPropName,
          xsType = XsString,
          value  = value
        )
        if (isHtml)
          appendProperty(
            name   = s"$fullPropName.$HtmlSuffix",
            xsType = XsBoolean,
            value  = "true"
          )
      }

    def appendDetailButtonsProperties(detailButtonsElemOpt: Option[Element], app: String, form: String, profiles: String = ""): Unit =
      detailButtonsElemOpt.foreach { dbElem =>
        for {
          barElem <- dbElem.elements("bar")
          if barElem.attributeValueOpt("override").contains("true")
          barName <- barElem.attributeValueOpt("name").flatMap(_.trimAllToOpt)
          propName <- barName match {
            case "edit"  => Some(s"${DetailButtonsPropertyPrefix}$app.$form")
            case "view"  => Some(s"${DetailButtonsPropertyPrefix}view.$app.$form")
            case "inner" => Some(s"${DetailButtonsPropertyPrefix}inner.$app.$form")
            case _       => None
          }
        } appendProperty(
          name     = propName,
          xsType   = XsString,
          value    = barElem.attributeValueOpt("value").getOrElse(barElem.getText),
          profiles = profiles
        )

        if (dbElem.attributeValueOpt("close-uri-override").contains("true"))
          appendProperty(
            name     = s"$DetailCloseUriPropertyPrefix$app.$form",
            xsType   = XsAnyUri,
            value    = dbElem.attributeValueOpt("close-uri").getOrElse(""),
            profiles = profiles
          )

        for {
          btnElem <- dbElem.elements("button")
          btnName <- btnElem.attributeValueOpt("name").flatMap(_.trimAllToOpt)
          if ButtonsEditorUI.ButtonNameRegex.matches(btnName)
        } {
          if (btnElem.attributeValueOpt("visible-override").contains("true"))
            appendProperty(
              name     = s"$DetailButtonRulePropertyPrefix$btnName.visible.$app.$form",
              xsType   = XsString,
              value    = btnElem.attributeValueOpt("visible").getOrElse(""),
              profiles = profiles
            )
          if (btnElem.attributeValueOpt("enabled-override").contains("true"))
            appendProperty(
              name     = s"$DetailButtonRulePropertyPrefix$btnName.enabled.$app.$form",
              xsType   = XsString,
              value    = btnElem.attributeValueOpt("enabled").getOrElse(""),
              profiles = profiles
            )
          if (btnElem.attributeValueOpt("loading-override").contains("true"))
            appendProperty(
              name     = s"$DetailLoadingPropertyPrefix$btnName.$app.$form",
              xsType   = XsString,
              value    = btnElem.attributeValueOpt("loading-indicator").getOrElse(""),
              profiles = profiles
            )
        }
      }

    def appendProcessProperties(processesElemOpt: Option[Element], app: String, form: String, profiles: String = ""): Unit =
      for {
        processesElem <- processesElemOpt.toList
        procElem      <- processesElem.elements("process")
        procName      <- procElem.attributeValueOpt("name").flatMap(_.trimAllToOpt)
      } {
        val value = procElem.getText
        appendProperty(
          name     = s"$DetailProcessPropertyPrefix$procName.$app.$form",
          xsType   = XsString,
          value    = value,
          profiles = profiles
        )
      }

    val catalog = ControlSettingsSupport.currentCatalog()

    def appendControlSettingsProperties(controlSettingsElemOpt: Option[Element], app: String, form: String, profiles: String = ""): Unit =
      for {
        controlSettingsElem <- controlSettingsElemOpt.toList
        compElem            <- controlSettingsElem.elements
        localName            = compElem.getName
        if localName.nonEmpty
        descriptorOpt        =
          catalog.byUriAndLocal
            .get((compElem.getNamespaceURI, localName))
            .orElse(catalog.byPrefixAndLocal.get((compElem.getNamespacePrefix, localName)))
        prefix               =
          descriptorOpt
            .map(_.directQName.namespace.prefix)
            .orElse(Option(compElem.getNamespacePrefix).filter(_.nonEmpty))
            .orElse(allPropsNamespaces.collectFirst { case (p, u) if u == compElem.getNamespaceURI && p.nonEmpty => p })
            .getOrElse("")
        if prefix.nonEmpty
      } {
        for (att <- compElem.attributes) {
          val (paramName, declaredType) =
            descriptorOpt
              .flatMap(_.findSettingByAttr(att.getQName))
              .map(s => (s.paramName, s.xsType))
              .getOrElse((att.getName, XsString))
          val rawVal       = att.getValue
          val xsTypeToEmit =
            if (declaredType == XsBoolean && (rawVal == "true" || rawVal == "false")) XsBoolean
            else XsString
          appendProperty(
            name     = s"$XblPropertyPrefix$prefix.$localName.$paramName.$app.$form",
            xsType   = xsTypeToEmit,
            value    = rawVal,
            profiles = profiles
          )
        }
      }

    def appendStyleThemeProperties(themesElemOpt: Option[Element]): Unit =
      for {
        themesElem    <- themesElemOpt.toList
        themeElem     <- themesElem.elements("theme")
        (name, value) <-
          themeProperties(
            name      = themeElem.attributeValueOpt("name").flatMap(_.trimAllToOpt).getOrElse(""),
            base      = themeElem.attributeValueOpt("base"),
            variables =
              themeElem.elements("variable").map { variableElem =>
                (
                  variableElem.attributeValueOpt("name").flatMap(_.trimAllToOpt).getOrElse(""),
                  variableElem.attributeValueOpt("variant").flatMap(_.trimAllToOpt),
                  variableElem.getText
                )
              }
          )
      } appendProperty(name = name, xsType = XsString, value = value)

    configRootOpt.foreach { configRoot =>
      // 1. Global curated properties, resource overrides, processes & control settings
      for {
        curatedElem <- Option(configRoot.element("curated")).toList
        c           <- CuratedProperties
        catElem     <- Option(curatedElem.element(c.category)).toList
        propElem    <- Option(catElem.element(c.key)).toList
        if propElem.attributeValueOpt("override").contains("true")
      } appendProperty(
        name   = c.globalPropertyName,
        xsType = c.xsType,
        value  = serializeCuratedValue(c, propElem.attributeValueOpt("value").getOrElse(propElem.getText))
      )

      appendDetailButtonsProperties(Option(configRoot.element("detail-buttons")), "*", "*")
      appendResourceProperties(Option(configRoot.element("resources")), "*", "*")
      appendProcessProperties(Option(configRoot.element("processes")), "*", "*")
      appendControlSettingsProperties(Option(configRoot.element("control-settings")), "*", "*")
      appendStyleThemeProperties(Option(configRoot.element("themes")))

      for {
        sysElem  <- Option(configRoot.element("system-secrets")).toList
        sysDef   <- SystemSecrets
        elem     <- Option(sysElem.element(sysDef.key)).toList
        envelope <- elem.attributeValueOpt("envelope").flatMap(_.trimAllToOpt)
      } {
        val emittedName = elem.attributeValueOpt("bound-property-name").flatMap(_.trimAllToOpt).getOrElse(sysDef.propertyName)
        appendProperty(
          name      = emittedName,
          xsType    = XsString,
          value     = envelope,
          encrypted = true
        )
      }

      def appendScopedSecretProperties(scopedElemOpt: Option[Element], app: String, form: String, scopeProfiles: String = ""): Unit =
        for {
          scopedElem <- scopedElemOpt.toList
          sDef       <- ScopedSystemSecrets
          elem       <- Option(scopedElem.element(sDef.key)).toList
          envelope   <- elem.attributeValueOpt("envelope").flatMap(_.trimAllToOpt)
        } {
          val fallbackName =
            if (app == "*" && form == "*" && scopeProfiles.isEmpty) sDef.globalPropertyName
            else sDef.scopedPropertyName(app, form)
          val emittedName = elem.attributeValueOpt("bound-property-name").flatMap(_.trimAllToOpt).getOrElse(fallbackName)
          appendProperty(
            name      = emittedName,
            xsType    = XsString,
            value     = envelope,
            profiles  = scopeProfiles,
            encrypted = true
          )
        }

      appendScopedSecretProperties(Option(configRoot.element("scoped-secrets")), "*", "*")
      appendSecretProperties(Option(configRoot.element("secrets")), "*", "*")

      for {
        s3ConfigsElem <- Option(configRoot.element("s3-configs")).toList
        cfgElem       <- s3ConfigsElem.elements("s3-config")
        configName    <- cfgElem.attributeValueOpt("name").flatMap(_.trimAllToOpt)
        if FormRunnerSecretAccess.isValidS3ConfigName(configName)
      } {
        val pfx = s"${FormRunnerSecretAccess.S3PropertyPrefix}$configName."
        cfgElem.attributeValueOpt("endpoint").flatMap(_.trimAllToOpt).foreach { v =>
          appendProperty(name = s"${pfx}endpoint", xsType = XsString, value = v)
        }
        cfgElem.attributeValueOpt("region").flatMap(_.trimAllToOpt).foreach { v =>
          appendProperty(name = s"${pfx}region", xsType = XsString, value = v)
        }
        cfgElem.attributeValueOpt("bucket").flatMap(_.trimAllToOpt).foreach { v =>
          appendProperty(name = s"${pfx}bucket", xsType = XsString, value = v)
        }
        cfgElem.attributeValueOpt("force-path-style").map(_.trim).filter(v => v == "true" || v == "false").foreach { v =>
          appendProperty(name = s"${pfx}force-path-style", xsType = XsBoolean, value = v)
        }
        for {
          fieldName <- List(FormRunnerSecretAccess.S3AccessKeyField, FormRunnerSecretAccess.S3SecretAccessKeyField)
          keyElem   <- Option(cfgElem.element(fieldName)).toList
          envelope  <- keyElem.attributeValueOpt("envelope").flatMap(_.trimAllToOpt)
        } appendProperty(
          name      = s"$pfx$fieldName",
          xsType    = XsString,
          value     = envelope,
          encrypted = true
        )
      }

      // 2. Application / Form / Profile overrides
      for {
        overridesElem <- Option(configRoot.element("app-form-overrides")).toList
        overrideElem  <- overridesElem.elements("override")
        app           <- overrideElem.attributeValueOpt("app").flatMap(_.trimAllToOpt)
        form          <- overrideElem.attributeValueOpt("form").flatMap(_.trimAllToOpt)
      } {
        val profiles = overrideElem.attributeValueOpt("profiles").map(_.splitTo[List]().mkString(" ")).getOrElse("")
        for {
          curatedElem <- Option(overrideElem.element("curated")).toList
          c           <- CuratedProperties
          if c.hasAppForm && (profiles.isEmpty || c.hasProfiles)
          catElem     <- Option(curatedElem.element(c.category)).toList
          propElem    <- Option(catElem.element(c.key)).toList
          if propElem.attributeValueOpt("override").contains("true")
        } appendProperty(
          name     = c.appFormPropertyName(app, form),
          xsType   = c.xsType,
          value    = serializeCuratedValue(c, propElem.attributeValueOpt("value").getOrElse(propElem.getText)),
          profiles = profiles
        )

        appendDetailButtonsProperties(Option(overrideElem.element("detail-buttons")), app, form, profiles)
        if (profiles.isEmpty)
          appendResourceProperties(Option(overrideElem.element("resources")), app, form)
        appendProcessProperties(Option(overrideElem.element("processes")), app, form, profiles)
        appendControlSettingsProperties(Option(overrideElem.element("control-settings")), app, form, profiles)
        appendScopedSecretProperties(Option(overrideElem.element("scoped-secrets")), app, form, profiles)
        appendSecretProperties(Option(overrideElem.element("secrets")), app, form, profiles)
      }

      // 3. Custom properties
      for {
        customPropsElem <- Option(configRoot.element("custom-properties")).toList
        propElem        <- customPropsElem.elements("property")
        name            <- propElem.attributeValueOpt("name").flatMap(_.trimAllToOpt)
      } {
        val xsType        = propElem.attributeValueOpt("type").flatMap(_.trimAllToOpt).getOrElse(XsString)
        val profiles      = propElem.attributeValueOpt("profiles").flatMap(_.trimAllToOpt).getOrElse("")
        val processorName = propElem.attributeValueOpt("processor-name").flatMap(_.trimAllToOpt).getOrElse("")
        val value         = propElem.getText
        val extList       = extractForeignAttributes(propElem)

        appendProperty(
          name                = name,
          xsType              = xsType,
          value               = value,
          profiles            = profiles,
          processorName       = processorName,
          extensionAttributes = extList
        )
      }
    }

    propertiesDoc
  }

  private val IdleDurationDirectRegex = """^(\d+)\s*(ms|s|m|h|d)?$""".r

  val AvailableTimezoneIds: Array[String] = {
    import scala.jdk.CollectionConverters.*
    val standardRegions = Set(
      "Africa/", "America/", "Antarctica/", "Arctic/", "Asia/",
      "Atlantic/", "Australia/", "Europe/", "Indian/", "Pacific/"
    )
    val regional =
      java.time.ZoneId.getAvailableZoneIds.asScala
        .filter(id => standardRegions.exists(id.startsWith))
        .toVector
        .sorted
    ("UTC" +: regional).toArray
  }

  def autosaveQuantityToMillisOpt(rawAmount: String, unitCode: String): Option[Long] =
    for {
      trimmed <- Option(rawAmount).flatMap(_.trimAllToOpt)
      bd      <- Try(BigDecimal(trimmed)).toOption
      if bd > BigDecimal(0)
      mult    <- Option(unitCode).map(_.trim) match {
                   case Some("ms") | None | Some("") => Some(BigDecimal(1))
                   case Some("s")                    => Some(BigDecimal(1000))
                   case Some("min")                  => Some(BigDecimal(60_000))
                   case _                            => None
                 }
      millisBd = bd * mult
      if millisBd.isWhole && millisBd <= BigDecimal(Long.MaxValue)
    } yield millisBd.toLongExact

  def millisToDisplayDuration(ms: Long): (String, String) =
    if (ms >= 60_000L && ms % 60_000L == 0L)
      ((ms / 60_000L).toString, "min")
    else if (ms >= 1000L && ms % 1000L == 0L)
      ((ms / 1000L).toString, "s")
    else
      (ms.toString, "ms")

  def cacheIdleQuantityToStringOpt(rawAmount: String, unitCode: String): Option[String] =
    for {
      trimmed <- Option(rawAmount).flatMap(_.trimAllToOpt)
      bd      <- Try(BigDecimal(trimmed)).toOption
      if bd > BigDecimal(0) && bd.isWhole && bd <= BigDecimal(Long.MaxValue)
      unit    <- Option(unitCode).map(_.trim) match {
                   case Some(u @ ("ms" | "s" | "m" | "h" | "d")) => Some(u)
                   case None | Some("")                          => Some("m")
                   case _                                        => None
                 }
    } yield s"${bd.toLongExact}$unit"

  def parseIdleDurationToDisplay(raw: String): Option[(String, String, String)] =
    raw.trim match {
      case IdleDurationDirectRegex(numStr, unitOrNull) =>
        Try(numStr.toLong).toOption.filter(_ > 0L).map { n =>
          val u = Option(unitOrNull).filter(_.nonEmpty).getOrElse("ms")
          (n.toString, u, s"$n$u")
        }
      case other =>
        ObjectCache.parseDurationMillis(other).map { ms =>
          if (ms % 86_400_000L == 0L)      ((ms / 86_400_000L).toString, "d", s"${ms / 86_400_000L}d")
          else if (ms % 3_600_000L == 0L)  ((ms / 3_600_000L).toString,  "h", s"${ms / 3_600_000L}h")
          else if (ms % 60_000L == 0L)     ((ms / 60_000L).toString,     "m", s"${ms / 60_000L}m")
          else if (ms % 1000L == 0L)       ((ms / 1000L).toString,       "s", s"${ms / 1000L}s")
          else                             (ms.toString,                 "ms", s"${ms}ms")
        }
    }
}
