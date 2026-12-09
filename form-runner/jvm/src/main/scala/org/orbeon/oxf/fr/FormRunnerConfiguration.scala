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

import org.orbeon.css.CSSSelectorParser
import org.orbeon.dom.{Document, Element, Namespace, QName}
import org.orbeon.dom.saxon.DocumentWrapper
import org.orbeon.oxf.cache.ObjectCache
import org.orbeon.oxf.fr.persistence.PersistencePropertyProvider
import org.orbeon.oxf.fr.process.{ProcessEditorParams, ProcessEditorUI, ProcessParser}
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.properties.{Properties, PropertySet}
import org.orbeon.oxf.resources.ResourceManagerWrapper
import org.orbeon.oxf.util.MarkupUtils.*
import org.orbeon.oxf.util.StaticXPath
import org.orbeon.oxf.util.StaticXPath.DocumentNodeInfoType
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.xbl.BindingDescriptor
import org.orbeon.oxf.xml.{ParserConfiguration, XMLConstants}
import org.orbeon.oxf.xml.dom.Extensions.*
import org.orbeon.saxon.om.{NodeInfo, SequenceIterator}
import org.orbeon.scaxon.Implicits.asScalaIterator
import org.orbeon.scaxon.NodeConversions
import org.orbeon.scaxon.SimplePath.NodeInfoOps
import org.orbeon.xbl.QuantitySupport
import org.orbeon.xforms.XFormsNames
import org.orbeon.xml.NamespaceMapping

import scala.collection.mutable
import scala.util.Try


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
  def isThemeEditorEnabled(): Boolean =
    Properties.instance.getPropertySet.getBoolean(ThemeEditorEnableProperty, default = true)

  //@XPathFunction
  def isValidStyleVariableName(name: String): Boolean =
    StyleVariables.isValidName(name)

  //@XPathFunction
  def isValidStyleThemeName(name: String): Boolean =
    StyleVariables.isValidThemeName(name)

  // The theme editor shows the themes with a CSS file as built-in themes, which it can't change
  //@XPathFunction
  def styleThemesWithCssFile(): Array[String] =
    StyleVariables.themesWithCssFile(None)(Properties.instance.getPropertySet).toArray

  // What a `theme` element of the page becomes in the properties. A blank value is kept, as it removes the value of a
  // base.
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

  // The properties of the themes as they will be once the page is saved: those of the `theme` elements of the page, and
  // those of the property set for the other themes, such as a base which only a properties file defines. The CSS files
  // always come from the property set.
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

  // The theme, then its bases. The last one can have no element, as a built-in theme.
  //@XPathFunction
  def styleThemeChain(themes: SequenceIterator, name: String): Array[String] =
    themeChain(themeNodes(themes), name)(Properties.instance.getPropertySet).toArray

  // The same bases as `themesPropertySet` gives, without building it: the page calls this for each theme. A theme of
  // the page hides the base which the property set gives it, and takes the base of its last element with a valid base.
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

  // A theme starts from a theme which doesn't start from it. A blank base is left to `required`.
  //@XPathFunction
  def isValidStyleThemeBase(themes: SequenceIterator, name: String, base: String): Boolean = {

    implicit val propertySet: PropertySet = Properties.instance.getPropertySet

    base.trimAllToOpt.forall { base =>
      StyleVariables.isValidThemeName(base) &&
      ! themeChain(themeNodes(themes), base).contains(name.trimAllToEmpty)
    }
  }

  // For the theme editor, the bases of a theme with their values, the closest base first, and in `css` what the pages will
  // get for the theme once the page is saved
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

  // The properties which the page will write for a theme, for the theme editor to show
  //@XPathFunction
  def styleThemePropertiesText(theme: NodeInfo): String =
    themeProperties(theme)
      .map { case (name, value) => <property as="xs:string" name={name} value={value}/>.toString }
      .mkString("\n")

  // The CSS file and the values of the theme of the Configuration page: when a save changes them, the page is loaded again
  //@XPathFunction
  def configurationPageThemeStyle(): String =
    configurationThemeStyle(Properties.instance.getPropertySet)

  private[fr] def configurationThemeStyle(implicit propertySet: PropertySet): String = {

    val themeName = propertySet.getPropertyOpt("oxf.fr.style.theme.orbeon.configuration").flatMap(_.nonBlankStringValue).getOrElse("")
    val theme     = StyleVariables.resolveTheme(themeName, None)

    (theme.cssUri.orElse(StyleVariables.fallbackCssUri(None)).toList ::: StyleVariables.toCss(theme.light, theme.dark, theme.print, hasLightLayer = true).toList)
      .mkString("\n")
  }

  // Without the warnings which pages log: the theme editor asks at each change
  //@XPathFunction
  def styleThemeCssUri(theme: String): String =
    StyleVariables.themeCssUri(theme, None)(Properties.instance.getPropertySet).getOrElse("")

  // From the name of a theme, so that the caller can't read any resource
  private def themeVariables(theme: String): Option[StyleVariables.ThemeVariables] =
    StyleVariables.themeVariablesForPath(styleThemeCssUri(theme))

  // For the theme editor, the variables of the CSS file of a theme. `main` has the main variables by domain, with how many
  // variables follow each of them, directly or not. `families` has all the variables, with the variables which each of
  // them follows. Both have the values as the file writes them: only a variable with a value of its own in the dark color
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

  // Besides the default variant, which is blank in the `variable` elements
  //@XPathFunction
  def styleVariableVariants(): Array[String] =
    StyleVariables.Variants.toArray.sorted

  // A blank value is allowed, as it cancels the value of a base
  //@XPathFunction
  def isValidStyleVariableValue(value: String): Boolean =
    value.trimAllToOpt.forall(StyleVariables.isValidValue)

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

  //@XPathFunction
  def availableControlSettingsXml(lang: String): DocumentNodeInfoType =
    new DocumentWrapper(ControlSettingsSupport.availableControlSettingsDom(lang), null, StaticXPath.GlobalConfiguration)

  //@XPathFunction
  def controlSettingsQName(elemOrNull: NodeInfo): String =
    Option(elemOrNull)
      .map(n => ControlSettingsSupport.canonicalQNameForNode(n.getURI, n.getPrefix, n.getLocalPart))
      .getOrElse("")

  //@XPathFunction
  def controlSettingsDisplayName(qName: String, lang: String): String =
    ControlSettingsSupport.displayNameForQName(qName, lang)

  //@XPathFunction
  def controlSettingsIconClass(qName: String): String =
    ControlSettingsSupport.iconClassForQName(qName)

  //@XPathFunction
  def buildControlSettingsSubform(qName: String, existingElemOrNull: NodeInfo, lang: String): DocumentNodeInfoType = {
    val existingOpt = Option(existingElemOrNull).map(n => StaticXPath.tinyTreeToOrbeonDom(n).getRootElement)
    val subformDoc  = ControlSettingsSupport.buildSubformDom(qName, existingOpt, lang)
    new DocumentWrapper(subformDoc, null, StaticXPath.GlobalConfiguration)
  }

  //@XPathFunction
  def extractNormalizedControlSettingsElem(qName: String, customInstanceElemOrNull: NodeInfo): DocumentNodeInfoType = {
    val elemOpt   = Option(customInstanceElemOrNull).map(n => StaticXPath.tinyTreeToOrbeonDom(n).getRootElement)
    val resultDoc = ControlSettingsSupport.extractNormalizedControlSettingsDom(qName, elemOpt)
    new DocumentWrapper(resultDoc, null, StaticXPath.GlobalConfiguration)
  }

  //@XPathFunction
  def formatControlSettingsSummaryHtml(controlElemNode: NodeInfo, lang: String, formResourcesOrNull: NodeInfo): String = {
    val controlElem      = StaticXPath.tinyTreeToOrbeonDom(controlElemNode).getRootElement
    val formResourcesOpt = Option(formResourcesOrNull).map(n => StaticXPath.tinyTreeToOrbeonDom(n).getRootElement)
    ControlSettingsSupport.formatSummaryHtml(controlElem, lang, formResourcesOpt)
  }
}

object FormRunnerConfiguration extends FormRunnerConfiguration {

  case class CuratedPropertyDef(
    key            : String,
    category       : String,
    baseName       : String,
    xsType         : String,
    hasAppForm     : Boolean,
    hasProfiles    : Boolean = false,
    defaultValue   : String,
    validationOpt  : Option[String] = None,
    legacyBaseNames: List[String] = Nil
  ) {
    def globalPropertyName: String =
      if (hasAppForm) s"$baseName.*.*" else baseName

    def legacyGlobalPropertyNames: List[String] =
      if (hasAppForm) legacyBaseNames.map(n => s"$n.*.*") else legacyBaseNames

    def appFormPropertyName(app: String, form: String): String =
      s"$baseName.$app.$form"
  }

  case class OverrideScope(
    app     : String,
    form    : String,
    profiles: String
  )

  case class CustomProperty(
    name         : String,
    xsType       : String,
    value        : String,
    profiles     : String,
    processorName: String
  )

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
      "admin",
      "pdf",
      "email",
      "import",
      "form-builder",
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
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "en"
    ),
    CuratedPropertyDef(
      key          = "available-languages",
      category     = "system",
      baseName     = "oxf.fr.available-languages",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "*"
    ),
    CuratedPropertyDef(
      key          = "global-available-languages",
      category     = "system",
      baseName     = "oxf.fr.available-languages",
      xsType       = "xs:string",
      hasAppForm   = false,
      defaultValue = "en es fr it de pt sv fi nl da ar"
    ),
    CuratedPropertyDef(
      key          = "default-timezone",
      category     = "system",
      baseName     = "oxf.fr.default-timezone",
      xsType       = "xs:string",
      hasAppForm   = false,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "session-heartbeat",
      category     = "system",
      baseName     = "oxf.xforms.session-heartbeat",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    // 2. Caches
    CuratedPropertyDef(
      key             = "cache-documents-size",
      category        = "caches",
      baseName        = "oxf.xforms.cache.live-documents.size",
      xsType          = "xs:integer",
      hasAppForm      = false,
      defaultValue    = "500",
      validationOpt   = Some("non-negative-integer"),
      legacyBaseNames = List("oxf.xforms.cache.documents.size")
    ),
    CuratedPropertyDef(
      key             = "cache-documents-max-size-bytes",
      category        = "caches",
      baseName        = "oxf.xforms.cache.live-documents.max-size-bytes",
      xsType          = "xs:string",
      hasAppForm      = false,
      defaultValue    = "15%",
      validationOpt   = Some("byte-size-or-percent"),
      legacyBaseNames = List("oxf.xforms.cache.documents.max-size-bytes")
    ),
    CuratedPropertyDef(
      key             = "cache-documents-max-idle",
      category        = "caches",
      baseName        = "oxf.xforms.cache.live-documents.max-idle",
      xsType          = "xs:string",
      hasAppForm      = false,
      defaultValue    = "",
      validationOpt   = Some("duration"),
      legacyBaseNames = List("oxf.xforms.cache.documents.max-idle")
    ),
    CuratedPropertyDef(
      key             = "cache-static-state-size",
      category        = "caches",
      baseName        = "oxf.xforms.cache.static-states.size",
      xsType          = "xs:integer",
      hasAppForm      = false,
      defaultValue    = "200",
      validationOpt   = Some("non-negative-integer"),
      legacyBaseNames = List("oxf.xforms.cache.static-state.size")
    ),
    CuratedPropertyDef(
      key             = "cache-static-state-max-size-bytes",
      category        = "caches",
      baseName        = "oxf.xforms.cache.static-states.max-size-bytes",
      xsType          = "xs:string",
      hasAppForm      = false,
      defaultValue    = "15%",
      validationOpt   = Some("byte-size-or-percent"),
      legacyBaseNames = List("oxf.xforms.cache.static-state.max-size-bytes")
    ),
    CuratedPropertyDef(
      key             = "cache-static-state-max-idle",
      category        = "caches",
      baseName        = "oxf.xforms.cache.static-states.max-idle",
      xsType          = "xs:string",
      hasAppForm      = false,
      defaultValue    = "",
      validationOpt   = Some("duration"),
      legacyBaseNames = List("oxf.xforms.cache.static-state.max-idle")
    ),
    CuratedPropertyDef(
      key             = "cache-pipelines-size",
      category        = "caches",
      baseName        = "oxf.core.cache.pipelines.size",
      xsType          = "xs:integer",
      hasAppForm      = false,
      defaultValue    = "2000",
      validationOpt   = Some("non-negative-integer"),
      legacyBaseNames = List("oxf.cache.size", "oxf.cache.main.size")
    ),
    CuratedPropertyDef(
      key             = "cache-pipelines-max-size-bytes",
      category        = "caches",
      baseName        = "oxf.core.cache.pipelines.max-size-bytes",
      xsType          = "xs:string",
      hasAppForm      = false,
      defaultValue    = "10%",
      validationOpt   = Some("byte-size-or-percent"),
      legacyBaseNames = List("oxf.cache.max-size-bytes", "oxf.cache.main.max-size-bytes")
    ),
    CuratedPropertyDef(
      key             = "cache-pipelines-max-idle",
      category        = "caches",
      baseName        = "oxf.core.cache.pipelines.max-idle",
      xsType          = "xs:string",
      hasAppForm      = false,
      defaultValue    = "",
      validationOpt   = Some("duration"),
      legacyBaseNames = List("oxf.cache.max-idle", "oxf.cache.main.max-idle")
    ),
    CuratedPropertyDef(
      key             = "cache-xpath-size",
      category        = "caches",
      baseName        = "oxf.core.cache.xpath.size",
      xsType          = "xs:integer",
      hasAppForm      = false,
      defaultValue    = "20000",
      validationOpt   = Some("non-negative-integer"),
      legacyBaseNames = List("oxf.cache.xpath.size")
    ),
    CuratedPropertyDef(
      key             = "cache-xpath-max-size-bytes",
      category        = "caches",
      baseName        = "oxf.core.cache.xpath.max-size-bytes",
      xsType          = "xs:string",
      hasAppForm      = false,
      defaultValue    = "5%",
      validationOpt   = Some("byte-size-or-percent"),
      legacyBaseNames = List("oxf.cache.xpath.max-size-bytes")
    ),
    CuratedPropertyDef(
      key             = "cache-xpath-max-idle",
      category        = "caches",
      baseName        = "oxf.core.cache.xpath.max-idle",
      xsType          = "xs:string",
      hasAppForm      = false,
      defaultValue    = "",
      validationOpt   = Some("duration"),
      legacyBaseNames = List("oxf.cache.xpath.max-idle")
    ),
    CuratedPropertyDef(
      key           = "cache-shared-instances-size",
      category      = "caches",
      baseName      = "oxf.xforms.cache.shared-instances.size",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "200",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "cache-shared-instances-max-size-bytes",
      category      = "caches",
      baseName      = "oxf.xforms.cache.shared-instances.max-size-bytes",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = "5%",
      validationOpt = Some("byte-size-or-percent")
    ),
    CuratedPropertyDef(
      key           = "cache-shared-instances-max-idle",
      category      = "caches",
      baseName      = "oxf.xforms.cache.shared-instances.max-idle",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = "",
      validationOpt = Some("duration")
    ),

    // 2. Navigation Bar
    CuratedPropertyDef(
      key          = "navbar-home-link",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.home-link.enable",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "navbar-admin-menu",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.admin-menu.enable",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "navbar-language-selector",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.language-selector.enable",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "navbar-color-scheme-selector",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.color-scheme-selector.enable",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "navbar-share-button",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.share-button.enable",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "navbar-revision-history",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.revision-history.enable",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "navbar-workflow-stage",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.workflow-stage.enable",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "navbar-search-navigation",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.search-navigation.enable",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "navbar-attachment-quota",
      category     = "navbar",
      baseName     = "oxf.fr.navbar.attachment-quota.enable",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),

    // 2. Appearance, Branding & Read-Only Display
    CuratedPropertyDef(
      key          = "style-theme",
      category     = "appearance",
      baseName     = "oxf.fr.style.theme",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "2026"
    ),
    CuratedPropertyDef(
      key          = "global-style-theme",
      category     = "appearance",
      baseName     = "oxf.fr.style.theme",
      xsType       = "xs:string",
      hasAppForm   = false,
      defaultValue = "2026"
    ),
    CuratedPropertyDef(
      key          = "color-scheme",
      category     = "appearance",
      baseName     = "oxf.fr.style.color-scheme",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "light"
    ),
    CuratedPropertyDef(
      key          = "html-page-layout",
      category     = "appearance",
      baseName     = "oxf.fr.detail.html-page-layout",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "fixed"
    ),
    CuratedPropertyDef(
      key          = "detail-density",
      category     = "appearance",
      baseName     = "oxf.fr.detail.density",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "comfortable"
    ),
    CuratedPropertyDef(
      key          = "grid-markup",
      category     = "appearance",
      baseName     = "oxf.xforms.xbl.fr.grid.markup",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "css-grid"
    ),
    CuratedPropertyDef(
      key          = "label-appearance",
      category     = "appearance",
      baseName     = "oxf.fr.detail.label.appearance",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "full"
    ),
    CuratedPropertyDef(
      key          = "hint-appearance",
      category     = "appearance",
      baseName     = "oxf.fr.detail.hint.appearance",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "full"
    ),
    CuratedPropertyDef(
      key          = "static-readonly-hint",
      category     = "appearance",
      baseName     = "oxf.fr.detail.static-readonly-hint",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "static-readonly-alert",
      category     = "appearance",
      baseName     = "oxf.fr.detail.static-readonly-alert",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "static-readonly-required",
      category     = "appearance",
      baseName     = "oxf.fr.detail.static-readonly-required",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "view-show-explanation",
      category     = "appearance",
      baseName     = "oxf.fr.detail.view.show-explanation",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "default-logo-uri",
      category     = "appearance",
      baseName     = "oxf.fr.default-logo.uri",
      xsType       = "xs:anyURI",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "/apps/fr/style/orbeon-logo.svg"
    ),
    CuratedPropertyDef(
      key          = "favicon-uri",
      category     = "appearance",
      baseName     = "oxf.fr.favicon.uri",
      xsType       = "xs:anyURI",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "/ops/images/orbeon-icon-64.png"
    ),
    CuratedPropertyDef(
      key          = "custom-css-uri",
      category     = "appearance",
      baseName     = "oxf.fr.css.custom.uri",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "custom-js-uri",
      category     = "appearance",
      baseName     = "oxf.fr.js.custom.uri",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "hide-logo",
      category     = "appearance",
      baseName     = "oxf.fr.detail.hide-logo",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "hide-header",
      category     = "appearance",
      baseName     = "oxf.fr.detail.hide-header",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "hide-footer",
      category     = "appearance",
      baseName     = "oxf.fr.detail.hide-footer",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "hide-buttons-bar",
      category     = "appearance",
      baseName     = "oxf.fr.detail.hide-buttons-bar",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "keyboard-shortcuts-show-hints",
      category     = "appearance",
      baseName     = "oxf.fr.keyboard-shortcuts.show-hints",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "section-appearance",
      category     = "appearance",
      baseName     = "oxf.xforms.xbl.fr.section.appearance",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "grid-appearance",
      category     = "appearance",
      baseName     = "oxf.xforms.xbl.fr.grid.appearance",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "calculated-value-appearance",
      category     = "appearance",
      baseName     = "oxf.xforms.xbl.fr.calculated-value.appearance",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "detail-show-thumbnail",
      category     = "appearance",
      baseName     = "oxf.fr.detail.show-thumbnail",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),

    // 3. Detail Page / Form Options
    CuratedPropertyDef(
      key           = "autosave-delay",
      category      = "detail",
      baseName      = "oxf.fr.detail.autosave-delay",
      xsType        = "xs:integer",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "5000",
      validationOpt = Some("autosave-delay")
    ),
    CuratedPropertyDef(
      key          = "data-migration",
      category     = "detail",
      baseName     = "oxf.fr.detail.data-migration",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "enabled"
    ),
    CuratedPropertyDef(
      key          = "grid-tab-order",
      category     = "detail",
      baseName     = "oxf.xforms.xbl.fr.grid.tab-order",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "rows"
    ),
    CuratedPropertyDef(
      key          = "initial-focus",
      category     = "detail",
      baseName     = "oxf.fr.detail.initial-focus",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "automatic-hints",
      category     = "detail",
      baseName     = "oxf.fr.detail.hint.automatic",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "error-summary",
      category     = "detail",
      baseName     = "oxf.fr.detail.error-summary",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "bottom"
    ),
    CuratedPropertyDef(
      key           = "error-summary-page-size",
      category      = "detail",
      baseName      = "oxf.xforms.xbl.fr.error-summary.page-size",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "20",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key          = "error-summary-visit-value-changed",
      category     = "detail",
      baseName     = "oxf.xforms.xbl.fr.error-summary.visit-value-changed",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "error-summary-visit-invalid",
      category     = "detail",
      baseName     = "oxf.xforms.xbl.fr.error-summary.visit-invalid",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "captcha-component",
      category     = "detail",
      baseName     = "oxf.fr.detail.captcha.component",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "captcha-location",
      category     = "detail",
      baseName     = "oxf.fr.detail.captcha.location",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "form-bottom"
    ),
    CuratedPropertyDef(
      key           = "captcha-visible",
      category      = "detail",
      baseName      = "oxf.fr.detail.captcha.visible",
      xsType        = "xs:string",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "true",
      validationOpt = Some("xpath2-or-avt")
    ),
    CuratedPropertyDef(
      key          = "singleton-enabled",
      category     = "detail",
      baseName     = "oxf.fr.detail.singleton.enabled",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "singleton-if-one-exists",
      category     = "detail",
      baseName     = "oxf.fr.detail.singleton.if-one-exists",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "open"
    ),
    CuratedPropertyDef(
      key           = "toc-min-sections",
      category      = "detail",
      baseName      = "oxf.fr.detail.toc.min-sections",
      xsType        = "xs:integer",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "-2",
      validationOpt = Some("toc-min-sections")
    ),
    CuratedPropertyDef(
      key          = "toc-position",
      category     = "detail",
      baseName     = "oxf.fr.detail.toc.position",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "top"
    ),
    CuratedPropertyDef(
      key          = "toc-modes",
      category     = "detail",
      baseName     = "oxf.fr.detail.toc.modes",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "new edit view"
    ),
    CuratedPropertyDef(
      key          = "messages-appearance",
      category     = "detail",
      baseName     = "oxf.fr.detail.messages.appearance",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "toast"
    ),
    CuratedPropertyDef(
      key          = "messages-position",
      category     = "detail",
      baseName     = "oxf.fr.detail.messages.position",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "top-right"
    ),
    CuratedPropertyDef(
      key           = "messages-delay",
      category      = "detail",
      baseName      = "oxf.fr.detail.messages.delay",
      xsType        = "xs:integer",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "10000",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key          = "lease-enabled",
      category     = "lease",
      baseName     = "oxf.fr.detail.lease.enabled",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key           = "lease-duration",
      category      = "lease",
      baseName      = "oxf.fr.detail.lease.duration.*",
      xsType        = "xs:integer",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "10",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "lease-renew-threshold",
      category      = "lease",
      baseName      = "oxf.fr.detail.lease.renew-threshold",
      xsType        = "xs:integer",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "1",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "lease-alert-threshold",
      category      = "lease",
      baseName      = "oxf.fr.detail.lease.alert-threshold",
      xsType        = "xs:integer",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "2",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key          = "session-expiration-dialog-enabled",
      category     = "detail",
      baseName     = "oxf.fr.detail.session-expiration-dialog.enabled",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key           = "session-expiration-trigger",
      category      = "detail",
      baseName      = "oxf.xforms.session-expiration.trigger",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "80",
      validationOpt = Some("percentage-1-to-100")
    ),
    CuratedPropertyDef(
      key           = "session-expiration-margin",
      category      = "detail",
      baseName      = "oxf.xforms.session-expiration.margin",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "10",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "available-from-datetime",
      category      = "detail",
      baseName      = "oxf.fr.detail.available-from.dateTime",
      xsType        = "xs:string",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("optional-datetime")
    ),
    CuratedPropertyDef(
      key           = "available-to-datetime",
      category      = "detail",
      baseName      = "oxf.fr.detail.available-to.dateTime",
      xsType        = "xs:string",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("optional-datetime")
    ),
    CuratedPropertyDef(
      key           = "warn-when-data-unsafe",
      category      = "detail",
      baseName      = "oxf.fr.detail.warn-when-data-unsafe",
      xsType        = "xs:string",
      hasAppForm    = true,
      hasProfiles  = true,
      defaultValue  = "true",
      validationOpt = Some("xpath2-or-avt")
    ),
    CuratedPropertyDef(
      key          = "validate-selection-controls-choices",
      category     = "detail",
      baseName     = "oxf.fr.detail.validate-selection-controls-choices",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "section-collapsible",
      category     = "detail",
      baseName     = "oxf.xforms.xbl.fr.section.collapsible",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "section-animate",
      category     = "detail",
      baseName     = "oxf.xforms.xbl.fr.section.animate",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "section-insert",
      category     = "detail",
      baseName     = "oxf.xforms.xbl.fr.section.insert",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "index"
    ),
    CuratedPropertyDef(
      key          = "grid-insert",
      category     = "detail",
      baseName     = "oxf.xforms.xbl.fr.grid.insert",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "index"
    ),
    CuratedPropertyDef(
      key           = "attachment-max-size-per-file",
      category      = "attachments",
      baseName      = "oxf.fr.detail.attachment.max-size-per-file",
      xsType        = "xs:string",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("attachment-max-size")
    ),
    CuratedPropertyDef(
      key           = "attachment-max-size-aggregate-per-control",
      category      = "attachments",
      baseName      = "oxf.fr.detail.attachment.max-size-aggregate-per-control",
      xsType        = "xs:string",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("attachment-max-size")
    ),
    CuratedPropertyDef(
      key           = "attachment-max-size-aggregate-per-form",
      category      = "attachments",
      baseName      = "oxf.fr.detail.attachment.max-size-aggregate-per-form",
      xsType        = "xs:string",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("attachment-max-size")
    ),
    CuratedPropertyDef(
      key           = "attachment-max-files-per-control",
      category      = "attachments",
      baseName      = "oxf.fr.detail.attachment.max-files-per-control",
      xsType        = "xs:string",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("attachment-max-files")
    ),
    CuratedPropertyDef(
      key          = "attachment-mediatypes",
      category     = "attachments",
      baseName     = "oxf.fr.detail.attachment.mediatypes",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "*/*"
    ),
    CuratedPropertyDef(
      key          = "upload-reject-empty-files",
      category     = "attachments",
      baseName     = "oxf.fr.upload.reject-empty-files",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),

    // 4. Wizard
    CuratedPropertyDef(
      key          = "wizard-view",
      category     = "wizard",
      baseName     = "oxf.fr.detail.view.appearance",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "full"
    ),
    CuratedPropertyDef(
      key          = "wizard-mode",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.validate",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "free"
    ),
    CuratedPropertyDef(
      key          = "wizard-subsections-nav",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.subsections-nav",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "wizard-subsections-toc",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.subsections-toc",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "active"
    ),
    CuratedPropertyDef(
      key          = "wizard-toc-position",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.toc.position",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "left"
    ),
    CuratedPropertyDef(
      key          = "wizard-section-status",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.section-status",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "wizard-allow-url-param",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.allow-url-param",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "wizard-update-url-param",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.update-url-param",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "wizard-visit-on-page-change",
      category     = "wizard",
      baseName     = "oxf.xforms.xbl.fr.wizard.visit-on-page-change",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "always"
    ),

    // 5. Formulas
    CuratedPropertyDef(
      key          = "readonly-disable-calculate",
      category     = "formulas",
      baseName     = "oxf.fr.detail.readonly.disable-calculate",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "nonrelevant",
      category     = "formulas",
      baseName     = "oxf.fr.detail.nonrelevant",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "keep"
    ),
    CuratedPropertyDef(
      key          = "analysis-calculate",
      category     = "formulas",
      baseName     = "oxf.xforms.analysis.calculate",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "formula-allowed-functions",
      category     = "formulas",
      baseName     = "oxf.fr.detail.formula.allowed-functions",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),

    // 6. Summary, Landing, Home & Import/Export
    CuratedPropertyDef(
      key           = "summary-page-size",
      category      = "summary",
      baseName      = "oxf.fr.summary.page-size",
      xsType        = "xs:integer",
      hasAppForm    = true,
      defaultValue  = "20",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key          = "summary-buttons",
      category     = "summary",
      baseName     = "oxf.fr.summary.buttons",
      xsType       = "xs:string",
      hasAppForm   = true,
      defaultValue = "home review pdf delete duplicate excel-export-with-search new"
    ),
    CuratedPropertyDef(
      key          = "summary-show-created",
      category     = "summary",
      baseName     = "oxf.fr.summary.show-created",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "summary-show-last-modified",
      category     = "summary",
      baseName     = "oxf.fr.summary.show-last-modified",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "summary-show-workflow-stage",
      category     = "summary",
      baseName     = "oxf.fr.summary.show-workflow-stage",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "summary-show-created-by",
      category     = "summary",
      baseName     = "oxf.fr.summary.show-created-by",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "summary-show-last-modified-by",
      category     = "summary",
      baseName     = "oxf.fr.summary.show-last-modified-by",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "summary-show-version-selector",
      category     = "summary",
      baseName     = "oxf.fr.summary.show-version-selector",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "summary-new-form-version",
      category     = "summary",
      baseName     = "oxf.fr.summary.new.form-version",
      xsType       = "xs:string",
      hasAppForm   = true,
      defaultValue = "current"
    ),
    CuratedPropertyDef(
      key          = "summary-search-options-opened-on-load",
      category     = "summary",
      baseName     = "oxf.fr.summary.search-options-opened-on-load",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "summary-show-thumbnail",
      category     = "summary",
      baseName     = "oxf.fr.summary.show-thumbnail",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "summary-bulk-processes",
      category     = "summary",
      baseName     = "oxf.fr.summary.bulk-processes",
      xsType       = "xs:string",
      hasAppForm   = true,
      defaultValue = ""
    ),
    // 7. Landing Page
    CuratedPropertyDef(
      key           = "landing-page-size",
      category      = "landing",
      baseName      = "oxf.fr.landing.page-size",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "6",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key           = "landing-cards",
      category      = "landing",
      baseName      = "oxf.fr.landing.cards",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = LandingCardsJSON.serializeToJson(LandingCardsJSON.DefaultCards).spaces2,
      validationOpt = Some("landing-cards")
    ),

    // 8. Admin Page
    CuratedPropertyDef(
      key           = "home-page-size",
      category      = "admin",
      baseName      = "oxf.fr.home.page-size",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "20",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key          = "home-table-link-to",
      category     = "admin",
      baseName     = "oxf.fr.home.table.link-to",
      xsType       = "xs:string",
      hasAppForm   = false,
      defaultValue = "summary new"
    ),
    CuratedPropertyDef(
      key          = "home-search-options-opened-on-load",
      category     = "admin",
      baseName     = "oxf.fr.home.search-options-opened-on-load",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key           = "home-remote-servers",
      category      = "admin",
      baseName      = "oxf.fr.home.remote-servers",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = "[]",
      validationOpt = Some("remote-servers-json")
    ),
    CuratedPropertyDef(
      key          = "analytics-enable",
      category     = "admin",
      baseName     = "oxf.fr.analytics.enable",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "analytics-roles",
      category     = "admin",
      baseName     = "oxf.fr.analytics.roles",
      xsType       = "xs:string",
      hasAppForm   = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "analytics-show-usernames",
      category     = "admin",
      baseName     = "oxf.fr.analytics.show-usernames",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key           = "analytics-max-active-sessions",
      category      = "admin",
      baseName      = "oxf.fr.analytics.max-active-sessions",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "20000",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key           = "analytics-max-recent-sessions",
      category      = "admin",
      baseName      = "oxf.fr.analytics.max-recent-sessions",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "500",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key          = "console-history-enable",
      category     = "admin",
      baseName     = "oxf.fr.console.history.enable",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key           = "console-history-sample-interval",
      category      = "admin",
      baseName      = "oxf.fr.console.history.sample-interval",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = "15s",
      validationOpt = Some("sample-interval")
    ),

    // 9. Import & Export Pages
    CuratedPropertyDef(
      key          = "export-page-enable",
      category     = "import",
      baseName     = "oxf.fr.export.page.enable",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "import-allow-invalid-documents",
      category     = "import",
      baseName     = "oxf.fr.import.allow-invalid-documents",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "import-allow-delete-existing-records",
      category     = "import",
      baseName     = "oxf.fr.import.allow-delete-existing-records",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "import-restrict-to-latest-version",
      category     = "import",
      baseName     = "oxf.fr.import.restrict-to-latest-version",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "import-allowed-formats",
      category     = "import",
      baseName     = "oxf.fr.import.allowed-formats",
      xsType       = "xs:string",
      hasAppForm   = true,
      defaultValue = "excel-headings xml-form-structure-and-data"
    ),
    CuratedPropertyDef(
      key          = "import-show-app-form-names",
      category     = "import",
      baseName     = "oxf.fr.import.show-app-form-names",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "import-buttons",
      category     = "import",
      baseName     = "oxf.fr.import.buttons",
      xsType       = "xs:string",
      hasAppForm   = true,
      defaultValue = "home summary close"
    ),

    // 7. PDF
    CuratedPropertyDef(
      key          = "rendered-page-orientation",
      category     = "pdf",
      baseName     = "oxf.fr.detail.rendered-page-orientation",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "portrait"
    ),
    CuratedPropertyDef(
      key          = "rendered-page-size",
      category     = "pdf",
      baseName     = "oxf.fr.detail.rendered-page-size",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "letter"
    ),
    CuratedPropertyDef(
      key           = "pdf-filename",
      category      = "pdf",
      baseName      = "oxf.fr.detail.pdf.filename",
      xsType        = "xs:string",
      hasAppForm    = true,
      hasProfiles  = true,
      defaultValue  = "concat(fr:form-title(), ' - ', substring(fr:document-id(), 1, 16), '.pdf')",
      validationOpt = Some("xpath2")
    ),
    CuratedPropertyDef(
      key          = "pdf-accessibility",
      category     = "pdf",
      baseName     = "oxf.fr.pdf.accessibility",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "pdf-a",
      category     = "pdf",
      baseName     = "oxf.fr.pdf.pdf/a",
      xsType       = "xs:string",
      hasAppForm   = false,
      defaultValue = "none"
    ),
    CuratedPropertyDef(
      key          = "pdf-color-mode",
      category     = "pdf",
      baseName     = "oxf.fr.detail.pdf.color-mode",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "black-and-white"
    ),
    CuratedPropertyDef(
      key          = "pdf-hyperlinks",
      category     = "pdf",
      baseName     = "oxf.fr.detail.pdf.hyperlinks",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "pdf-barcode",
      category     = "pdf",
      baseName     = "oxf.fr.detail.pdf.barcode",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "pdf-disable-if-invalid",
      category     = "pdf",
      baseName     = "oxf.fr.detail.pdf.disable-if-invalid",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key           = "pdf-long-content-threshold",
      category      = "pdf",
      baseName      = "oxf.fr.detail.pdf.long-content-threshold",
      xsType        = "xs:integer",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "512",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "pdf-jpeg-compression",
      category      = "pdf",
      baseName      = "oxf.fr.pdf.jpeg.compression",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = "0.9",
      validationOpt = Some("unit-interval")
    ),
    CuratedPropertyDef(
      key          = "pdf-font-family",
      category     = "pdf",
      baseName     = "oxf.fr.pdf.font.family.inter",
      xsType       = "xs:string",
      hasAppForm   = false,
      defaultValue = "Helvetica Neue"
    ),
    CuratedPropertyDef(
      key          = "pdf-template-font-paths",
      category     = "pdf",
      baseName     = "oxf.fr.pdf.template.font.paths",
      xsType       = "xs:string",
      hasAppForm   = false,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key           = "pdf-header-footer",
      category      = "pdf",
      baseName      = "oxf.fr.detail.pdf.header-footer",
      xsType        = "xs:string",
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
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "smtp"
    ),
    CuratedPropertyDef(
      key          = "email-smtp-host",
      category     = "email",
      baseName     = "oxf.fr.email.smtp.host",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key           = "email-smtp-port",
      category      = "email",
      baseName      = "oxf.fr.email.smtp.port",
      xsType        = "xs:string",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "",
      validationOpt = Some("optional-port")
    ),
    CuratedPropertyDef(
      key          = "email-smtp-username",
      category     = "email",
      baseName     = "oxf.fr.email.smtp.username",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "email-smtp-encryption",
      category     = "email",
      baseName     = "oxf.fr.email.smtp.encryption",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "email-from",
      category     = "email",
      baseName     = "oxf.fr.email.from",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "email-reply-to",
      category     = "email",
      baseName     = "oxf.fr.email.reply-to",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "email-to",
      category     = "email",
      baseName     = "oxf.fr.email.to",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "email-cc",
      category     = "email",
      baseName     = "oxf.fr.email.cc",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "email-bcc",
      category     = "email",
      baseName     = "oxf.fr.email.bcc",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key          = "email-attach-pdf",
      category     = "email",
      baseName     = "oxf.fr.email.attach-pdf",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "email-attach-xml",
      category     = "email",
      baseName     = "oxf.fr.email.attach-xml",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "email-attach-tiff",
      category     = "email",
      baseName     = "oxf.fr.email.attach-tiff",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "email-attach-excel",
      category     = "email",
      baseName     = "oxf.fr.email.attach-excel-with-named-ranges",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "email-attach-xml-export",
      category     = "email",
      baseName     = "oxf.fr.email.attach-xml-form-structure-and-data",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "email-attach-files",
      category     = "email",
      baseName     = "oxf.fr.email.attach-files",
      xsType       = "xs:string",
      hasAppForm   = true,
      hasProfiles = true,
      defaultValue = "all"
    ),

    // 9. Form Builder
    CuratedPropertyDef(
      key          = "fb-menu-controls",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.controls",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-schema",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.schema",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-pdf",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.pdf",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-check-form",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.check-form",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-edit-source",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.edit-source",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-permissions",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.permissions",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-email",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.email",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-confirmation",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.confirmation",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-messages",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.messages",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-buttons",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.buttons",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-processes",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.processes",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-services-http",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.services.http",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-services-database",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.services.database",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-actions",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.actions",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-form-title-required",
      category     = "form-builder",
      baseName     = "oxf.fb.form-title.required",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "fb-form-description-required",
      category     = "form-builder",
      baseName     = "oxf.fb.form-description.required",
      xsType       = "xs:boolean",
      hasAppForm   = true,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "fb-publish-version",
      category     = "form-builder",
      baseName     = "oxf.fb.publish.version",
      xsType       = "xs:string",
      hasAppForm   = false,
      defaultValue = "default-to-select"
    ),
    CuratedPropertyDef(
      key          = "fb-metadata-logo",
      category     = "form-builder",
      baseName     = "oxf.fb.metadata.logo",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-permissions-token",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.permissions.token",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-permissions-owner-group",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.permissions.owner-group",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-menu-permissions-list",
      category     = "form-builder",
      baseName     = "oxf.fb.menu.permissions.list",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key          = "fb-new-form-wizard-steps",
      category     = "form-builder",
      baseName     = "oxf.fb.new-form.wizard-steps",
      xsType       = "xs:string",
      hasAppForm   = false,
      defaultValue = "templates general-settings"
    ),
    CuratedPropertyDef(
      key           = "fb-section-close",
      category      = "form-builder",
      baseName      = "oxf.fb.section.close",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "100",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "preview-devices",
      category      = "form-builder",
      baseName      = "oxf.fr.preview.devices",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = DefaultPreviewDevicesJson,
      validationOpt = Some("preview-devices-json")
    ),
    CuratedPropertyDef(
      key          = "fb-ai-proxy-enable",
      category     = "form-builder",
      baseName     = "oxf.fb.ai.proxy.enable",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "fb-ai-proxy-endpoint",
      category     = "form-builder",
      baseName     = "oxf.fb.ai.proxy.endpoint",
      xsType       = "xs:string",
      hasAppForm   = false,
      defaultValue = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
    ),
    CuratedPropertyDef(
      key          = "fb-ai-proxy-model",
      category     = "form-builder",
      baseName     = "oxf.fb.ai.proxy.model",
      xsType       = "xs:string",
      hasAppForm   = false,
      defaultValue = "gemini-3.8-flash"
    ),
    CuratedPropertyDef(
      key           = "fb-ai-rate-limit-per-client-hour",
      category      = "form-builder",
      baseName      = "oxf.fb.ai.proxy.rate-limit.per-client-per-hour",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "60",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "fb-ai-rate-limit-global-day",
      category      = "form-builder",
      baseName      = "oxf.fb.ai.proxy.rate-limit.global-per-day",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "1000",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "fb-ai-token-limit-per-client-hour",
      category      = "form-builder",
      baseName      = "oxf.fb.ai.proxy.token-limit.per-client-per-hour",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "50000",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "fb-ai-token-limit-global-day",
      category      = "form-builder",
      baseName      = "oxf.fb.ai.proxy.token-limit.global-per-day",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "1000000",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "fb-ai-max-request-bytes",
      category      = "form-builder",
      baseName      = "oxf.fb.ai.proxy.max-request-bytes",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "131072",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key           = "fb-ai-max-messages",
      category      = "form-builder",
      baseName      = "oxf.fb.ai.proxy.max-messages",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "80",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key           = "fb-ai-max-completion-tokens",
      category      = "form-builder",
      baseName      = "oxf.fb.ai.proxy.max-completion-tokens",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "2048",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key           = "fb-ai-max-tool-turns",
      category      = "form-builder",
      baseName      = "oxf.fb.ai.proxy.max-tool-turns",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "25",
      validationOpt = Some("positive-integer")
    ),
    CuratedPropertyDef(
      key          = "fb-ai-captcha-public-key",
      category     = "form-builder",
      baseName     = "oxf.fb.ai.proxy.friendly-captcha.public-key",
      xsType       = "xs:string",
      hasAppForm   = false,
      defaultValue = ""
    ),
    CuratedPropertyDef(
      key           = "fb-ai-captcha-max-requests",
      category      = "form-builder",
      baseName      = "oxf.fb.ai.proxy.friendly-captcha.max-requests-per-grant",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "30",
      validationOpt = Some("positive-integer")
    ),

    // 9b. Model Context Protocol (MCP)
    CuratedPropertyDef(
      key          = "fb-mcp-enable",
      category     = "mcp",
      baseName     = "oxf.fb.mcp.enable",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "fb-mcp-token-enable",
      category     = "mcp",
      baseName     = "oxf.fb.mcp.token.enable",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key           = "fb-mcp-token-validity",
      category      = "mcp",
      baseName      = "oxf.fb.mcp.token.validity",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "525600",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key          = "fr-mcp-enable",
      category     = "mcp",
      baseName     = "oxf.fr.mcp.enable",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key          = "fr-mcp-token-enable",
      category     = "mcp",
      baseName     = "oxf.fr.mcp.token.enable",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "true"
    ),
    CuratedPropertyDef(
      key           = "fr-mcp-token-validity",
      category      = "mcp",
      baseName      = "oxf.fr.mcp.token.validity",
      xsType        = "xs:integer",
      hasAppForm    = false,
      defaultValue  = "525600",
      validationOpt = Some("non-negative-integer")
    ),

    // 10. Global Input / Output Formats
    CuratedPropertyDef(
      key          = "format-input-date",
      category     = "formats",
      baseName     = "oxf.xforms.format.input.date",
      xsType       = "xs:string",
      hasAppForm   = false,
      defaultValue = "[M]/[D]/[Y]"
    ),
    CuratedPropertyDef(
      key          = "format-input-time",
      category     = "formats",
      baseName     = "oxf.xforms.format.input.time",
      xsType       = "xs:string",
      hasAppForm   = false,
      defaultValue = "[h]:[m]:[s] [P,*-2]"
    ),
    CuratedPropertyDef(
      key           = "format-output-date",
      category      = "formats",
      baseName      = "oxf.xforms.format.output.date",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = "if (. castable as xs:date) then format-date(xs:date(.), '[M]/[D]/[Y]', xxf:lang(), (), ()) else .",
      validationOpt = Some("xpath2")
    ),
    CuratedPropertyDef(
      key           = "format-output-datetime",
      category      = "formats",
      baseName      = "oxf.xforms.format.output.dateTime",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = "if (. castable as xs:dateTime) then format-dateTime(xs:dateTime(.), '[M]/[D]/[Y] [h]:[m]:[s] [P,*-2]', xxf:lang(), (), ()) else .",
      validationOpt = Some("xpath2")
    ),
    CuratedPropertyDef(
      key           = "format-output-time",
      category      = "formats",
      baseName      = "oxf.xforms.format.output.time",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = "if (. castable as xs:time) then format-time(xs:time(.), '[h]:[m]:[s] [P,*-2]', xxf:lang(), (), ()) else .",
      validationOpt = Some("xpath2")
    ),
    CuratedPropertyDef(
      key           = "format-output-decimal",
      category      = "formats",
      baseName      = "oxf.xforms.format.output.decimal",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = "if (. castable as xs:decimal) then format-number(xs:decimal(.),'#,##0.00') else .",
      validationOpt = Some("xpath2")
    ),
    CuratedPropertyDef(
      key           = "format-output-integer",
      category      = "formats",
      baseName      = "oxf.xforms.format.output.integer",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = "if (. castable as xs:integer) then format-number(xs:integer(.),'#,##0') else .",
      validationOpt = Some("xpath2")
    ),

    // 11. Authentication & Security
    CuratedPropertyDef(
      key          = "auth-user-menu-enable",
      category     = "security",
      baseName     = "oxf.fr.authentication.user-menu.enable",
      xsType       = "xs:boolean",
      hasAppForm   = false,
      defaultValue = "false"
    ),
    CuratedPropertyDef(
      key           = "auth-user-menu-uri-login",
      category      = "security",
      baseName      = "oxf.fr.authentication.user-menu.uri.login",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = "/fr/auth?source={(xxf:get-request-parameter('source'), xxf:get-request-path())[1]}",
      validationOpt = Some("xpath2-avt")
    ),
    CuratedPropertyDef(
      key           = "auth-user-menu-uri-logout",
      category      = "security",
      baseName      = "oxf.fr.authentication.user-menu.uri.logout",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = "/fr/logout?source={xxf:get-request-path()}",
      validationOpt = Some("xpath2-avt")
    ),
    CuratedPropertyDef(
      key           = "auth-user-menu-uri-register",
      category      = "security",
      baseName      = "oxf.fr.authentication.user-menu.uri.register",
      xsType        = "xs:string",
      hasAppForm    = false,
      defaultValue  = "",
      validationOpt = Some("xpath2-avt")
    ),
    CuratedPropertyDef(
      key           = "permissions",
      category      = "security",
      baseName      = "oxf.fr.permissions",
      xsType        = "xs:string",
      hasAppForm    = true,
      defaultValue  = "",
      validationOpt = Some("permissions-json")
    ),
    CuratedPropertyDef(
      key           = "access-token-validity",
      category      = "security",
      baseName      = "oxf.fr.access-token.validity",
      xsType        = "xs:integer",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "0",
      validationOpt = Some("non-negative-integer")
    ),
    CuratedPropertyDef(
      key           = "state-token-validity",
      category      = "security",
      baseName      = "oxf.fr.state-token.validity",
      xsType        = "xs:integer",
      hasAppForm    = true,
      hasProfiles   = true,
      defaultValue  = "15",
      validationOpt = Some("non-negative-integer")
    )
  )

  private val CuratedByGlobalName: Map[String, CuratedPropertyDef] =
    CuratedProperties.flatMap(c => (c.globalPropertyName :: c.legacyGlobalPropertyNames).map(_ -> c)).toMap

  private val CuratedAppFormList: List[CuratedPropertyDef] =
    CuratedProperties.filter(_.hasAppForm).sortBy(-_.baseName.length)

  private val StandardNamespacePrefixes: Set[String] =
    Set("", "xml", "xs")

  private val StandardPropertyNamespaces: List[(String, String)] = List(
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

  // Without the theme editor, the properties of the themes stay custom properties, which the page shows
  def propertiesDomToConfigurationDom(propertiesDoc: Document, withThemes: Boolean = isThemeEditorEnabled()): Document = {
    val rootOpt = Option(propertiesDoc.getRootElement)
    val catalog = ControlSettingsSupport.currentCatalog()

    val globalCuratedValues    = mutable.Map.empty[String, String]
    val globalDetailButtons    = new DetailButtonsScopeState
    val globalResourceValues   = mutable.LinkedHashMap.empty[ResourceOverrideKey, String]
    val globalResourceHtml     = mutable.Map.empty[ResourceOverrideKey, Boolean]
    val globalProcesses        = mutable.LinkedHashMap.empty[String, String]
    val globalControlSettings  = mutable.LinkedHashMap.empty[String, mutable.LinkedHashMap[QName, (String, Boolean)]]
    val styleThemes            = mutable.LinkedHashMap.empty[String, StyleThemeState]
    val appFormOverrides       = mutable.LinkedHashMap.empty[OverrideScope, mutable.Map[String, String]]
    val appFormDetailButtons   = mutable.LinkedHashMap.empty[OverrideScope, DetailButtonsScopeState]
    val appFormResources       = mutable.LinkedHashMap.empty[OverrideScope, mutable.LinkedHashMap[ResourceOverrideKey, String]]
    val appFormResourceHtml    = mutable.Map.empty[OverrideScope, mutable.Map[ResourceOverrideKey, Boolean]]
    val appFormProcesses       = mutable.LinkedHashMap.empty[OverrideScope, mutable.LinkedHashMap[String, String]]
    val appFormControlSettings = mutable.LinkedHashMap.empty[OverrideScope, mutable.LinkedHashMap[String, mutable.LinkedHashMap[QName, String]]]
    val customProperties       = mutable.ListBuffer.empty[CustomProperty]
    val customNamespaces       = mutable.LinkedHashMap.empty[String, String]

    def collectNamespaces(elem: Element): Unit =
      for {
        ns <- elem.declaredNamespacesIterator
        if ! StandardNamespacePrefixes(ns.prefix) && ns.uri.nonEmpty
      } customNamespaces.put(ns.prefix, ns.uri)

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
            if (asType == "xs:boolean" && rest.length >= 2 && rest.last == HtmlSuffix) {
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
            } else if (asType == "xs:string" && ! (rest.length >= 2 && rest.last == HtmlSuffix)) {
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
      if (processorName.isEmpty && asType == "xs:string" && name.startsWith(DetailProcessPropertyPrefix)) {
        val suffix = name.substring(DetailProcessPropertyPrefix.length)
        suffix.splitTo[List](".") match {
          case List(procName, app, form)
            if ProcessEditorParams.ProcessNameRegex.matches(procName) &&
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
      withThemes && processorName.isEmpty && profiles.isEmpty && asType == "xs:string" && name.startsWith(StyleThemesPropertyPrefix) && {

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
      } else if (asType == "xs:string" && name.startsWith(DetailButtonsPropertyPrefix)) {
        name.substring(DetailButtonsPropertyPrefix.length).splitTo[List](".") match {
          case List("view", app, form)  if isAllowedAppForm(app, form) => tryPutBar("view", app, form)
          case List("inner", app, form) if isAllowedAppForm(app, form) => tryPutBar("inner", app, form)
          case List(app, form)          if isAllowedAppForm(app, form) => tryPutBar("edit", app, form)
          case _                                                       => false
        }
      } else if ((asType == "xs:anyURI" || asType == "xs:string") && name.startsWith(DetailCloseUriPropertyPrefix)) {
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
      } else if (asType == "xs:string" && name.startsWith(DetailButtonRulePropertyPrefix)) {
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
      } else if (asType == "xs:string" && name.startsWith(DetailLoadingPropertyPrefix)) {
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
        val asType        = propElem.attributeValueOpt("as").flatMap(_.trimAllToOpt).getOrElse("xs:string")
        val value         = propElem.attributeValueOpt("value").getOrElse(propElem.getText)
        val profiles      = propElem.attributeValueOpt("profiles").orElse(propElem.attributeValueOpt("profile")).map(_.splitTo[List]().mkString(" ")).getOrElse("")
        val processorName = propElem.attributeValueOpt("processor-name").flatMap(_.trimAllToOpt).getOrElse("")

        if (! tryMatchDetailButtonsProperty(name, asType, value, profiles, processorName) &&
            ! tryMatchResourceProperty(name, asType, value, profiles, processorName)      &&
            ! tryMatchProcessProperty(name, asType, value, profiles, processorName)       &&
            ! tryMatchControlSettingProperty(name, asType, value, profiles, processorName) &&
            ! tryMatchStyleThemeProperty(name, asType, value, profiles, processorName)) {
          val matchedGlobal =
            if (profiles.isEmpty && processorName.isEmpty)
              CuratedByGlobalName.get(name).filter(c => c.xsType == asType && ! globalCuratedValues.contains(c.key))
            else
              None

          matchedGlobal match {
            case Some(curated) =>
              globalCuratedValues.put(curated.key, value)
            case None =>
              val matchedAppForm =
                if (processorName.isEmpty)
                  CuratedAppFormList.view.flatMap { c =>
                    val prefix = c.baseName + "."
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
                else
                  None

              matchedAppForm match {
                case Some((scope, curated, v)) =>
                  val map = appFormOverrides.getOrElseUpdate(scope, mutable.Map.empty)
                  map.put(curated.key, v)
                case None =>
                  if (name.nonEmpty)
                    customProperties += CustomProperty(
                      name          = name,
                      xsType        = asType,
                      value         = value,
                      profiles      = profiles,
                      processorName = processorName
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

    // 1. Global curated properties, detail buttons, resource overrides, processes & control settings
    appendCuratedBlock(configRoot, globalCuratedValues, appFormOnly = false)
    appendDetailButtonsBlock(configRoot, Some(globalDetailButtons))
    appendResourcesBlock(configRoot, globalResourceValues, globalResourceHtml)
    appendProcessesBlock(configRoot, globalProcesses)
    appendControlSettingsBlock(configRoot, globalControlSettingsPlain, catalog)
    val themesElem = configRoot.addElement("themes")
    for ((name, theme) <- styleThemes)
      appendStyleThemeElem(themesElem, name, theme.base.getOrElse(""), theme.variables)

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
    }

    def appendEmptyCustomProperty(parent: Element): Element = {
      val propElem = parent.addElement("property")
      propElem.addAttribute("name", "")
      propElem.addAttribute("type", "xs:string")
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
              val norm = if (MultiTokenSelectionKeys(c.key)) v.splitTo[List]().mkString(" ") else v
              elem.addAttribute("override", "true")
              elem.addAttribute("value", norm)
              elem.addAttribute("selection", norm)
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
      name         : String,
      xsType       : String,
      value        : String,
      profiles     : String = "",
      processorName: String = ""
    ): Unit = {
      val propElem = propertiesRoot.addElement("property")
      propElem.addAttribute("as", xsType)
      propElem.addAttribute("name", name)
      if (profiles.nonEmpty)
        propElem.addAttribute("profiles", profiles)
      if (processorName.nonEmpty)
        propElem.addAttribute("processor-name", processorName)

      if (value.contains('\n') || value.contains('\r'))
        propElem.setText(value)
      else
        propElem.addAttribute("value", value)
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
          xsType = "xs:string",
          value  = value
        )
        if (isHtml)
          appendProperty(
            name   = s"$fullPropName.$HtmlSuffix",
            xsType = "xs:boolean",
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
          xsType   = "xs:string",
          value    = barElem.attributeValueOpt("value").getOrElse(barElem.getText),
          profiles = profiles
        )

        if (dbElem.attributeValueOpt("close-uri-override").contains("true"))
          appendProperty(
            name     = s"$DetailCloseUriPropertyPrefix$app.$form",
            xsType   = "xs:anyURI",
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
              xsType   = "xs:string",
              value    = btnElem.attributeValueOpt("visible").getOrElse(""),
              profiles = profiles
            )
          if (btnElem.attributeValueOpt("enabled-override").contains("true"))
            appendProperty(
              name     = s"$DetailButtonRulePropertyPrefix$btnName.enabled.$app.$form",
              xsType   = "xs:string",
              value    = btnElem.attributeValueOpt("enabled").getOrElse(""),
              profiles = profiles
            )
          if (btnElem.attributeValueOpt("loading-override").contains("true"))
            appendProperty(
              name     = s"$DetailLoadingPropertyPrefix$btnName.$app.$form",
              xsType   = "xs:string",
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
          xsType   = "xs:string",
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
              .getOrElse((att.getName, "xs:string"))
          val rawVal       = att.getValue
          val xsTypeToEmit =
            if (declaredType == "xs:boolean" && (rawVal == "true" || rawVal == "false")) "xs:boolean"
            else "xs:string"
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
      } appendProperty(name = name, xsType = "xs:string", value = value)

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
        value  = propElem.attributeValueOpt("value").getOrElse(propElem.getText)
      )

      appendDetailButtonsProperties(Option(configRoot.element("detail-buttons")), "*", "*")
      appendResourceProperties(Option(configRoot.element("resources")), "*", "*")
      appendProcessProperties(Option(configRoot.element("processes")), "*", "*")
      appendControlSettingsProperties(Option(configRoot.element("control-settings")), "*", "*")
      appendStyleThemeProperties(Option(configRoot.element("themes")))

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
          value    = propElem.attributeValueOpt("value").getOrElse(propElem.getText),
          profiles = profiles
        )

        appendDetailButtonsProperties(Option(overrideElem.element("detail-buttons")), app, form, profiles)
        if (profiles.isEmpty)
          appendResourceProperties(Option(overrideElem.element("resources")), app, form)
        appendProcessProperties(Option(overrideElem.element("processes")), app, form, profiles)
        appendControlSettingsProperties(Option(overrideElem.element("control-settings")), app, form, profiles)
      }

      // 3. Custom properties
      for {
        customPropsElem <- Option(configRoot.element("custom-properties")).toList
        propElem        <- customPropsElem.elements("property")
        name            <- propElem.attributeValueOpt("name").flatMap(_.trimAllToOpt)
      } {
        val xsType        = propElem.attributeValueOpt("type").flatMap(_.trimAllToOpt).getOrElse("xs:string")
        val profiles      = propElem.attributeValueOpt("profiles").flatMap(_.trimAllToOpt).getOrElse("")
        val processorName = propElem.attributeValueOpt("processor-name").flatMap(_.trimAllToOpt).getOrElse("")
        val value         = propElem.getText

        appendProperty(
          name          = name,
          xsType        = xsType,
          value         = value,
          profiles      = profiles,
          processorName = processorName
        )
      }
    }

    propertiesDoc
  }

  private[fr] object ControlSettingsSupport {

    val SupportedPropertyAsTypes: Set[String] =
      Set("xs:string", "xs:boolean", "xs:integer")

    private val ReservedControlAttLocalNames: Set[String] =
      Set("id", "bind", "ref", "appearance", "class", "autocomplete", "selection")

    private val LhhaLocalNames: Set[String] =
      Set("label", "hint", "help", "alert")

    private val FbNamespaceUri = "http://orbeon.org/oxf/xml/form-builder"
    private val XfNamespace    = Namespace("xf", "http://www.w3.org/2002/xforms")
    private val XhNamespace    = Namespace("xh", XMLConstants.XHTML_NAMESPACE_URI)

    case class ControlSettingDef(
      paramName: String,
      attrQName: QName,
      xsType   : String
    )

    case class XblControlDescriptor(
      directQName              : QName,
      displayNames             : Map[String, String],
      iconClass                : String,
      templateDefaultAtts      : Map[QName, String],
      hasExplicitCustomSettings: Boolean,
      settingsByParam          : Map[String, ControlSettingDef],
      settingsByAttr           : Map[QName, ControlSettingDef],
      settingLabels            : Map[String, Map[String, String]],
      inScopeNamespaces        : Map[String, String],
      controlDetailsElem       : Element
    ) {
      val qNameString: String =
        s"${directQName.namespace.prefix}:${directQName.localName}"

      def displayName(lang: String): String =
        Option(lang)
          .flatMap(_.trimAllToOpt)
          .flatMap(displayNames.get)
          .orElse(displayNames.get("en"))
          .orElse(displayNames.values.headOption)
          .getOrElse(directQName.localName)

      def resolveSetting(paramName: String): Option[ControlSettingDef] =
        if (hasExplicitCustomSettings)
          settingsByParam.get(paramName)
        else
          Option.when(! ReservedControlAttLocalNames(paramName))(
            ControlSettingDef(paramName, QName(paramName), "xs:string")
          )

      def findSettingByAttr(attrQName: QName): Option[ControlSettingDef] =
        settingsByAttr.get(attrQName)
    }

    case class Catalog(
      descriptors     : List[XblControlDescriptor],
      byQName         : Map[String, XblControlDescriptor],
      byPrefixAndLocal: Map[(String, String), XblControlDescriptor],
      byUriAndLocal   : Map[(String, String), XblControlDescriptor]
    )

    @volatile private var cachedCatalogOpt: Option[(List[String], Catalog)] = None

    def currentCatalog(): Catalog = {
      val uris = configuredToolboxXblUris()
      cachedCatalogOpt match {
        case Some((cachedUris, catalog)) if cachedUris == uris =>
          catalog
        case _ =>
          val built = buildCatalog(uris)
          cachedCatalogOpt = Some((uris, built))
          built
      }
    }

    private def configuredToolboxXblUris(): List[String] = {
      val propertySet = Properties.instance.getPropertySet
      val groupNames =
        propertySet
          .propertiesStartsWith("oxf.fb.toolbox.group")
          .flatMap(_.splitTo[List](".").lift(4))
          .distinct

      groupNames.flatMap { g =>
        propertySet
          .getStringOrURIAsStringOpt(s"oxf.fb.toolbox.group.$g.uri.*.*")
          .toList
          .flatMap(_.splitTo[List]())
      }.distinct
    }

    private def buildCatalog(uris: List[String]): Catalog = {
      val rm          = ResourceManagerWrapper.instance
      val seenQNames  = mutable.Set.empty[String]
      val descriptors = mutable.ListBuffer.empty[XblControlDescriptor]

      for {
        uri <- uris
        key  = uri.stripPrefix("oxf:")
        if key.nonEmpty
        doc <- Try(rm.getContentAsOrbeonDom(key, ParserConfiguration.XIncludeOnly, false)).toOption.toList
        root <- Option(doc.getRootElement).toList
        bindingElem <- root.elements(XFormsNames.XBL_BINDING_QNAME)
        if Option(bindingElem.element(XFormsNames.XBL_TEMPLATE_QNAME)).isDefined
        metadataElem       <- bindingElem.elements.find(_.getName == "metadata").toList
        controlDetailsElem <- metadataElem.elements.find(_.getName == "control-details").toList
        if ! metadataElem.elements.find(_.getName == "form-settings").exists(_.attributeValueOpt("show").contains("false"))
      } {
        val inScopeNs       = bindingElem.allInScopeNamespacesAsStrings
        val nsMapping       = NamespaceMapping(inScopeNs)
        val rawElemSelector = bindingElem.attributeValueOpt("element").getOrElse("")

        val directQNameOpt =
          for {
            rawDirect <- Try(CSSSelectorParser.parseSelectors(rawElemSelector)).toOption.toList.flatten
              .collectFirst(BindingDescriptor.directBindingPF(nsMapping, None))
              .flatMap(_.elementName)
            nsUri  = rawDirect.namespace.uri
            prefix <- inScopeNs.collectFirst { case (p, `nsUri`) if p.nonEmpty => p }
          } yield QName(rawDirect.localName, Namespace(prefix, nsUri))

        for {
          directQName <- directQNameOpt
          qNameStr     = s"${directQName.namespace.prefix}:${directQName.localName}"
          if ! seenQNames.contains(qNameStr)
        } {
          seenQNames += qNameStr

          val displayNames =
            (for {
              dn   <- metadataElem.elements.filter(_.getName == "display-name")
              lang <- dn.attributeValueOpt("lang").orElse(dn.attributeValueOpt(XMLConstants.XML_LANG_QNAME)).flatMap(_.trimAllToOpt)
              text <- dn.getTextTrim.trimAllToOpt
            } yield lang -> text).toMap

          val iconClass =
            metadataElem.elements
              .find(_.getName == "icon")
              .flatMap(_.elements.find(_.getName == "icon-class"))
              .flatMap(_.getTextTrim.trimAllToOpt)
              .getOrElse("fa fa-fw fa-sliders")

          val viewElemOpt =
            metadataElem.elements
              .find(_.getName == "templates")
              .flatMap(_.elements.find(_.getName == "view"))
              .flatMap(_.elements.headOption)
              .orElse(metadataElem.elements.find(_.getName == "template").flatMap(_.elements.headOption))

          val templateDefaultAtts =
            viewElemOpt.toList.flatMap(_.attributes).collect {
              case att
                if ! ReservedControlAttLocalNames(att.getName) &&
                   att.getNamespaceURI != FbNamespaceUri =>
                att.getQName -> att.getValue
            }.toMap

          val customSettingsElemOpt = metadataElem.elements.find(_.getName == "custom-settings")
          val parsedSettings =
            for {
              csElem      <- customSettingsElemOpt.toList
              settingElem <- csElem.elements.filter(_.getName == "setting")
              if settingElem.attributeValueOpt("ref").isEmpty
              rawName     <- settingElem.attributeValueOpt("name").flatMap(_.trimAllToOpt)
              (pfxOpt, bareName) =
                if (rawName.contains(':'))
                  (Some(rawName.substring(0, rawName.indexOf(':'))), rawName.substring(rawName.indexOf(':') + 1))
                else
                  (None, rawName)
              if ! pfxOpt.contains("fb") && ! ReservedControlAttLocalNames(bareName)
              attrLocal = settingElem.attributeValueOpt("attribute").flatMap(_.trimAllToOpt).getOrElse(bareName)
              attrQName = pfxOpt match {
                case Some(p) =>
                  inScopeNs.get(p).filter(_.nonEmpty).map(u => QName(attrLocal, Namespace(p, u))).getOrElse(QName(attrLocal))
                case None =>
                  QName(attrLocal)
              }
              xsType = settingElem.attributeValueOpt("type").map(_.stripPrefix("xs:")) match {
                case Some("boolean") => "xs:boolean"
                case _               => "xs:string"
              }
            } yield ControlSettingDef(bareName, attrQName, xsType)

          val settingLabels = extractSettingLabels(controlDetailsElem)

          descriptors += XblControlDescriptor(
            directQName               = directQName,
            displayNames              = displayNames,
            iconClass                 = iconClass,
            templateDefaultAtts       = templateDefaultAtts,
            hasExplicitCustomSettings = customSettingsElemOpt.isDefined,
            settingsByParam           = parsedSettings.map(s => s.paramName -> s).toMap,
            settingsByAttr            = parsedSettings.map(s => s.attrQName -> s).toMap,
            settingLabels             = settingLabels,
            inScopeNamespaces         = inScopeNs,
            controlDetailsElem        = controlDetailsElem.createCopy
          )
        }
      }

      val list = descriptors.toList
      Catalog(
        descriptors      = list,
        byQName          = list.map(d => d.qNameString -> d).toMap,
        byPrefixAndLocal = list.map(d => (d.directQName.namespace.prefix, d.directQName.localName) -> d).toMap,
        byUriAndLocal    = list.map(d => (d.directQName.namespace.uri, d.directQName.localName) -> d).toMap
      )
    }

    def canonicalQNameForNode(uri: String, prefix: String, localName: String): String = {
      val catalog = currentCatalog()
      catalog.byUriAndLocal
        .get((Option(uri).getOrElse(""), Option(localName).getOrElse("")))
        .orElse(catalog.byPrefixAndLocal.get((Option(prefix).getOrElse(""), Option(localName).getOrElse(""))))
        .map(_.qNameString)
        .getOrElse {
          val p =
            Option(prefix)
              .filter(_.nonEmpty)
              .orElse(StandardPropertyNamespaces.collectFirst { case (sp, su) if su == uri && sp.nonEmpty => sp })
          p.fold(Option(localName).getOrElse(""))(pfx => s"$pfx:${Option(localName).getOrElse("")}")
        }
    }

    private def extractSettingLabels(controlDetailsElem: Element): Map[String, Map[String, String]] = {
      val result = mutable.Map.empty[String, mutable.Map[String, String]]

      def findResourcesInstances(elem: Element): List[Element] = {
        val selfMatch =
          if (elem.getName == "instance" && elem.attributeValueOpt("id").contains("fr-form-resources")) List(elem)
          else Nil
        selfMatch ++ elem.elements.flatMap(findResourcesInstances)
      }

      for {
        instElem <- findResourcesInstances(controlDetailsElem)
        rootElem <- instElem.elements
        resElem  <- rootElem.elements.filter(_.getName == "resource")
        lang     <- resElem.attributeValueOpt(XMLConstants.XML_LANG_QNAME).orElse(resElem.attributeValueOpt("lang")).flatMap(_.trimAllToOpt)
        child    <- resElem.elements
      } {
        val labelOpt =
          Option(child.element("label"))
            .flatMap(_.getTextTrim.trimAllToOpt)
            .orElse(Option.when(child.elements.isEmpty)(child.getTextTrim).flatMap(_.trimAllToOpt))

        for (lbl <- labelOpt) {
          val key = if (child.getName == "automatic-pdf") "pdf-appearance" else child.getName
          result.getOrElseUpdate(key, mutable.Map.empty).put(lang, lbl)
        }
      }

      result.view.mapValues(_.toMap).toMap
    }

    def availableControlSettingsDom(lang: String): Document = {
      val catalog = currentCatalog()
      val doc     = Document("components")
      val root    = doc.getRootElement
      val sorted  = catalog.descriptors.sortBy(d => (d.displayName(lang).toLowerCase, d.qNameString))

      for (d <- sorted) {
        val elem  = root.addElement("component")
        val label = d.displayName(lang)
        val enLbl = d.displayName("en")
        elem.addAttribute("qname", d.qNameString)
        elem.addAttribute("prefix", d.directQName.namespace.prefix)
        elem.addAttribute("local-name", d.directQName.localName)
        elem.addAttribute("label", label)
        elem.addAttribute("icon-class", d.iconClass)
        val searchTokens =
          (List(label, enLbl, d.qNameString, s"${XblPropertyPrefix}${d.directQName.namespace.prefix}.${d.directQName.localName}") ++
            d.settingsByParam.keys.toList)
            .map(_.toLowerCase)
            .distinct
            .mkString(" ")
        elem.addAttribute("search-text", searchTokens)
      }

      doc
    }

    def displayNameForQName(qName: String, lang: String): String =
      Option(qName)
        .flatMap(_.trimAllToOpt)
        .flatMap(currentCatalog().byQName.get)
        .map(_.displayName(lang))
        .getOrElse(Option(qName).getOrElse(""))

    def iconClassForQName(qName: String): String =
      Option(qName)
        .flatMap(_.trimAllToOpt)
        .flatMap(currentCatalog().byQName.get)
        .map(_.iconClass)
        .getOrElse("fa fa-fw fa-sliders")

    def buildSubformDom(qName: String, existingOpt: Option[Element], lang: String): Document = {
      val effLang = Option(lang).flatMap(_.trimAllToOpt).getOrElse("en")
      currentCatalog().byQName.get(Option(qName).map(_.trimAllToEmpty).getOrElse("")) match {
        case None =>
          Document(Element(QName("html", XhNamespace)))
        case Some(descriptor) =>
          val htmlElem = Element(QName("html", XhNamespace))
          val subformDoc = Document(htmlElem)

          val mergedNamespaces =
            mutable.LinkedHashMap.from(StandardPropertyNamespaces) ++
              descriptor.inScopeNamespaces.filter { case (p, u) => p.nonEmpty && u.nonEmpty && ! StandardNamespacePrefixes(p) }
          for ((prefix, uri) <- mergedNamespaces if prefix != "xh")
            htmlElem.add(Namespace(prefix, uri))

          val headElem       = htmlElem.addElement(QName("head", XhNamespace))
          val customModel    = headElem.addElement(QName("model", XfNamespace))
          customModel.addAttribute("id", "custom-model")
          val customInstance = customModel.addElement(QName("instance", XfNamespace))
          customInstance.addAttribute("id", "custom-instance")

          val controlElem = customInstance.addElement(descriptor.directQName)
          for ((k, v) <- descriptor.templateDefaultAtts)
            controlElem.addAttribute(k, v)
          for {
            existing <- existingOpt.toList
            att      <- existing.attributes
            if ! ReservedControlAttLocalNames(att.getName) && att.getNamespaceURI != FbNamespaceUri
          } controlElem.addAttribute(att.getQName, att.getValue)

          val detailsCopy = descriptor.controlDetailsElem.createCopy
          filterInlineLhhaLangs(detailsCopy, effLang)

          for {
            innerModel <- detailsCopy.elements.filter(e => e.getNamespaceURI == XfNamespace.uri && e.getName == "model")
            child      <- innerModel.elements.toList
          } {
            child.detach()
            customModel.add(child)
          }

          val bodyElem = htmlElem.addElement(QName("body", XhNamespace))
          for (child <- detailsCopy.elements.toList if ! (child.getNamespaceURI == XfNamespace.uri && child.getName == "model")) {
            child.detach()
            bodyElem.add(child)
          }

          subformDoc
      }
    }

    private def filterInlineLhhaLangs(elem: Element, requestedLang: String): Unit = {
      for (lhhaName <- LhhaLocalNames) {
        val withLang =
          elem.elements.filter { c =>
            c.getNamespaceURI == XfNamespace.uri &&
              c.getName == lhhaName &&
              c.attributeValueOpt("lang").isDefined
          }
        if (withLang.nonEmpty) {
          val targetLang =
            if (withLang.exists(_.attributeValueOpt("lang").contains(requestedLang))) requestedLang
            else "en"
          for (c <- withLang if ! c.attributeValueOpt("lang").contains(targetLang))
            c.detach()
        }
      }
      for (child <- elem.elements.toList)
        filterInlineLhhaLangs(child, requestedLang)
    }

    def extractNormalizedControlSettingsDom(qName: String, elemOpt: Option[Element]): Document = {
      val resultDoc  = Document("result")
      val resultRoot = resultDoc.getRootElement
      val catalog    = currentCatalog()

      def unwrapCustomInstanceElem(el: Element): Option[Element] =
        if (el.getNamespaceURI == XhNamespace.uri && el.getName == "html") {
          el.elements
            .find(_.getName == "head")
            .flatMap(_.elements.find(m => m.getName == "model" && m.attributeValueOpt("id").contains("custom-model")))
            .flatMap(_.elements.find(i => i.getName == "instance" && i.attributeValueOpt("id").contains("custom-instance")))
            .flatMap(_.elements.headOption)
        } else {
          Some(el)
        }

      for {
        rawElem    <- elemOpt
        sourceElem <- unwrapCustomInstanceElem(rawElem)
        descriptor <- catalog.byQName.get(Option(qName).map(_.trimAllToEmpty).getOrElse(""))
      } {
        val keptAtts =
          sourceElem.attributes.filter { att =>
            ! ReservedControlAttLocalNames(att.getName) &&
              att.getNamespaceURI != FbNamespaceUri &&
              ! descriptor.templateDefaultAtts.get(att.getQName).contains(att.getValue) &&
              (! descriptor.hasExplicitCustomSettings || descriptor.settingsByAttr.contains(att.getQName))
          }

        if (keptAtts.nonEmpty) {
          if (descriptor.directQName.namespace.prefix.nonEmpty && descriptor.directQName.namespace.uri.nonEmpty)
            resultRoot.add(descriptor.directQName.namespace)
          val cleanElem = resultRoot.addElement(descriptor.directQName)
          if (descriptor.directQName.namespace.prefix.nonEmpty && descriptor.directQName.namespace.uri.nonEmpty)
            cleanElem.add(descriptor.directQName.namespace)
          for (att <- keptAtts) {
            if (att.getNamespacePrefix.nonEmpty && att.getNamespaceURI.nonEmpty)
              cleanElem.add(att.getNamespace)
            cleanElem.addAttribute(att.getQName, att.getValue)
          }
        }
      }

      resultDoc
    }

    def formatSummaryHtml(controlElem: Element, lang: String, formResourcesOpt: Option[Element]): String = {
      val effLang       = Option(lang).flatMap(_.trimAllToOpt).getOrElse("en")
      val catalog       = currentCatalog()
      val descriptorOpt =
        catalog.byUriAndLocal
          .get((controlElem.getNamespaceURI, controlElem.getName))
          .orElse(catalog.byPrefixAndLocal.get((controlElem.getNamespacePrefix, controlElem.getName)))

      val noneLabel =
        formResourcesOpt
          .flatMap(r => Option(r.element("control-settings-section")))
          .flatMap(s => Option(s.element("none-value")))
          .flatMap(_.getTextTrim.trimAllToOpt)
          .getOrElse("(none)")

      def fallbackResourceLabel(paramName: String): Option[String] =
        paramName match {
          case "field-width" | "field-align" =>
            formResourcesOpt
              .flatMap(r => Option(r.element("xbl-control-settings")))
              .flatMap(s => Option(s.element(paramName)))
              .flatMap(_.getTextTrim.trimAllToOpt)
          case "edit-format" =>
            formResourcesOpt.flatMap(r => Option(r.element("modes"))).flatMap(m => Option(m.element("editable"))).flatMap(_.getTextTrim.trimAllToOpt)
          case "view-format" =>
            formResourcesOpt.flatMap(r => Option(r.element("modes"))).flatMap(m => Option(m.element("review"))).flatMap(_.getTextTrim.trimAllToOpt)
          case "pdf-format" =>
            formResourcesOpt.flatMap(r => Option(r.element("modes"))).flatMap(m => Option(m.element("pdf-automatic"))).flatMap(_.getTextTrim.trimAllToOpt)
          case "pdf-template-format" =>
            formResourcesOpt.flatMap(r => Option(r.element("modes"))).flatMap(m => Option(m.element("pdf-template"))).flatMap(_.getTextTrim.trimAllToOpt)
          case "open-selection" =>
            formResourcesOpt
              .flatMap(r => Option(r.element("dialog-control-settings")))
              .flatMap(d => Option(d.element("open-selection")))
              .flatMap(o => Option(o.element("label")))
              .flatMap(_.getTextTrim.trimAllToOpt)
          case _ =>
            None
        }

      val pills =
        controlElem.attributes.map { att =>
          val paramName =
            descriptorOpt
              .flatMap(_.findSettingByAttr(att.getQName))
              .map(_.paramName)
              .getOrElse(att.getName)

          val label =
            descriptorOpt
              .flatMap(_.settingLabels.get(paramName))
              .flatMap(m => m.get(effLang).orElse(m.get("en")).orElse(m.values.headOption))
              .orElse(fallbackResourceLabel(paramName))
              .getOrElse(paramName)

          val valueHtml =
            if (att.getValue.isEmpty)
              s"""<em class="fr-config-control-prop-empty">${noneLabel.escapeXmlMinimal}</em>"""
            else if (att.getValue.forall(_ == ' '))
              s"""<code class="fr-config-control-prop-value">${("\u2423" * att.getValue.length).escapeXmlMinimal}</code>"""
            else
              s"""<code class="fr-config-control-prop-value">${att.getValue.escapeXmlMinimal}</code>"""

          s"""<span class="fr-config-control-prop-pill"><span class="fr-config-control-prop-label">${label.escapeXmlMinimal}:</span> $valueHtml</span>"""
        }

      pills.mkString(" ")
    }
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
