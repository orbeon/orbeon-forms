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
import org.orbeon.oxf.properties.Properties
import org.orbeon.oxf.resources.ResourceManagerWrapper
import org.orbeon.oxf.util.MarkupUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.xbl.BindingDescriptor
import org.orbeon.oxf.xml.{ParserConfiguration, XMLConstants}
import org.orbeon.oxf.xml.dom.Extensions.*
import org.orbeon.xforms.XFormsNames
import org.orbeon.xml.NamespaceMapping

import scala.collection.mutable
import scala.util.Try


private[fr] object ControlSettingsSupport {

  import FormRunnerConfiguration.{StandardNamespacePrefixes, StandardPropertyNamespaces}

  val SupportedPropertyAsTypes: Set[String] =
    Set("xs:string", "xs:boolean", "xs:integer")

  private val XblPropertyPrefix = "oxf.xforms.xbl."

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

  def catalogFor(bindingsContainerOpt: Option[Element]): Catalog =
    bindingsContainerOpt
      .map(_.elements(XFormsNames.XBL_BINDING_QNAME).toList)
      .filter(_.nonEmpty)
      .map(buildCatalogFromBindings(_, requireTemplate = false))
      .getOrElse(currentCatalog())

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
    val rm = ResourceManagerWrapper.instance
    val bindings =
      for {
        uri <- uris
        key  = uri.stripPrefix("oxf:")
        if key.nonEmpty
        doc  <- Try(rm.getContentAsOrbeonDom(key, ParserConfiguration.XIncludeOnly, false)).toOption.toList
        root <- Option(doc.getRootElement).toList
        b    <- root.elements(XFormsNames.XBL_BINDING_QNAME)
      } yield b

    buildCatalogFromBindings(bindings, requireTemplate = true)
  }

  private def buildCatalogFromBindings(bindings: List[Element], requireTemplate: Boolean): Catalog = {
    val seenQNames  = mutable.Set.empty[String]
    val descriptors = mutable.ListBuffer.empty[XblControlDescriptor]

    for {
      bindingElem <- bindings
      if ! requireTemplate || Option(bindingElem.element(XFormsNames.XBL_TEMPLATE_QNAME)).isDefined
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

  def canonicalQNameForNode(
    uri                 : String,
    prefix              : String,
    localName           : String,
    bindingsContainerOpt: Option[Element] = None
  ): String = {
    val catalog = catalogFor(bindingsContainerOpt)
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

  def availableControlSettingsDom(
    lang                : String,
    bindingsContainerOpt: Option[Element] = None
  ): Document = {
    val catalog = catalogFor(bindingsContainerOpt)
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

  def displayNameForQName(
    qName               : String,
    lang                : String,
    bindingsContainerOpt: Option[Element] = None
  ): String =
    Option(qName)
      .flatMap(_.trimAllToOpt)
      .flatMap(catalogFor(bindingsContainerOpt).byQName.get)
      .map(_.displayName(lang))
      .getOrElse(Option(qName).getOrElse(""))

  def iconClassForQName(
    qName               : String,
    bindingsContainerOpt: Option[Element] = None
  ): String =
    Option(qName)
      .flatMap(_.trimAllToOpt)
      .flatMap(catalogFor(bindingsContainerOpt).byQName.get)
      .map(_.iconClass)
      .getOrElse("fa fa-fw fa-sliders")

  def buildSubformDom(
    qName               : String,
    existingOpt         : Option[Element],
    lang                : String,
    readonly            : Boolean         = false,
    bindingsContainerOpt: Option[Element] = None
  ): Document = {
    val effLang = Option(lang).flatMap(_.trimAllToOpt).getOrElse("en")
    catalogFor(bindingsContainerOpt).byQName.get(Option(qName).map(_.trimAllToEmpty).getOrElse("")) match {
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

        if (readonly) {
          val roBind = customModel.addElement(QName("bind", XfNamespace))
          roBind.addAttribute("ref", "instance('custom-instance')")
          roBind.addAttribute("readonly", "true()")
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

  def extractNormalizedControlSettingsDom(
    qName               : String,
    elemOpt             : Option[Element],
    bindingsContainerOpt: Option[Element] = None
  ): Document = {
    val resultDoc  = Document("result")
    val resultRoot = resultDoc.getRootElement
    val catalog    = catalogFor(bindingsContainerOpt)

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

  def formatSummaryHtml(
    controlElem         : Element,
    lang                : String,
    formResourcesOpt    : Option[Element],
    bindingsContainerOpt: Option[Element] = None
  ): String = {
    val effLang       = Option(lang).flatMap(_.trimAllToOpt).getOrElse("en")
    val catalog       = catalogFor(bindingsContainerOpt)
    val descriptorOpt =
      catalog.byUriAndLocal
        .get((controlElem.getNamespaceURI, controlElem.getName))
        .orElse(catalog.byPrefixAndLocal.get((controlElem.getNamespacePrefix, controlElem.getName)))

    val noneLabel =
      formResourcesOpt
        .flatMap(r => Option(r.element("control-settings-section")).orElse(Some(r)))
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
            s"""<em class="fr-control-settings-prop-empty">${noneLabel.escapeXmlMinimal}</em>"""
          else if (att.getValue.forall(_ == ' '))
            s"""<code class="fr-control-settings-prop-value">${("\u2423" * att.getValue.length).escapeXmlMinimal}</code>"""
          else
            s"""<code class="fr-control-settings-prop-value">${att.getValue.escapeXmlMinimal}</code>"""

        s"""<span class="fr-control-settings-prop-pill"><span class="fr-control-settings-prop-label">${label.escapeXmlMinimal}:</span> $valueHtml</span>"""
      }

    pills.mkString(" ")
  }
}
