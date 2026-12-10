/**
  * Copyright (C) 2026 Orbeon, Inc.
  *
  * This program is free software; you can redistribute it and/or modify it under the terms of the
  * GNU Lesser General Public License as published by the Free Software Foundation; either version
  *  2.1 of the License, or (at your option) any later version.
  *
  * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  * See the GNU Lesser General Public License for more details.
  *
  * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
  */
package org.orbeon.oxf.fb

import org.orbeon.dom.QName
import org.orbeon.oxf.fb.XMLNames.*
import org.orbeon.oxf.fr.{FormRunner, FormRunnerLang}
import org.orbeon.oxf.fr.XMLNames.{FRDataboundSelect1QName, FRDataboundSelect1SearchQName, FRNamespace}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.NodeInfoFactory.*
import org.orbeon.oxf.xforms.action.XFormsAPI.*
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.{Namespaces, XFormsNames}
import org.orbeon.xforms.XFormsNames.{APPEARANCE_QNAME, XFORMS_NAMESPACE_URI}


trait SelectionSettingsOps {

  import SelectionSettingsOps.Private.*

  def isRationalizedSelectionControl(controlElemOpt: Option[NodeInfo]): Boolean =
    controlElemOpt.exists { elem =>
      val qName = elem.qName
      (qName.namespace.uri == XFORMS_NAMESPACE_URI && RationalizedXFormsLocalNames(qName.localName)) ||
        (qName.namespace.uri == FRNamespace.uri && RationalizedFrLocalNames(qName.localName))
    }

  def readSelectionSettingsAsXML(controlName: String)(implicit ctx: FormBuilderDocContext): NodeInfo =
    FormRunner.findControlByName(controlName) match {
      case Some(controlElem) if isRationalizedSelectionControl(Some(controlElem)) =>
        val staticCount =
          FormRunner.findResourceHoldersWithLang(controlName, ctx.resourcesRootElem)
            .headOption
            .map { case (_, holder) => (holder descendant "item").count(i => (i / "value").nonEmpty) }
            .getOrElse(0)
        elemToNodeInfo(extractSettingsFromControl(controlElem).copy(staticCount = staticCount).toXml)
      case _ =>
        elemToNodeInfo(SelectionSettingsModel.default.toXml)
    }

  def writeSelectionSettings(
    controlName  : String,
    settingsElem : NodeInfo
  )(implicit
    ctx          : FormBuilderDocContext
  ): String = {
    val parsed = SelectionSettingsModel.fromXml(settingsElem).normalized
    FormRunner.findControlByName(controlName).map { controlElem =>
      applySettingsToControl(controlName, controlElem, parsed)
    }.getOrElse("")
  }

  def previewSelectionHorizontalAlignInfo(settingsElem: NodeInfo): Array[String] =
    previewHorizontalAlignInfo(settingsElem)

  def writeChoicesSettings(
    controlName         : String,
    choicesSettingsElem : NodeInfo
  )(implicit
    ctx                 : FormBuilderDocContext
  ): String =
    FormRunner.findControlByName(controlName).map { controlElem =>
      val live     = extractSettingsFromControl(controlElem)
      val incoming = SelectionSettingsModel.fromXml(choicesSettingsElem)
      val merged   = live.copy(
        choicesSource          = incoming.choicesSource,
        suggestExisting        = incoming.suggestExisting,
        serviceResource        = incoming.serviceResource,
        serviceItems           = incoming.serviceItems,
        serviceLabel           = incoming.serviceLabel,
        serviceValue           = incoming.serviceValue,
        serviceHint            = incoming.serviceHint,
        servicePerformsSearch  = incoming.servicePerformsSearch,
        serviceSupportsPaging  = incoming.serviceSupportsPaging,
        serviceIsLastPage      = incoming.serviceIsLastPage,
        autoSelectUniqueChoice = incoming.autoSelectUniqueChoice,
        storeLabel             = incoming.storeLabel,
        datasetName            = incoming.datasetName,
        datasetItems           = incoming.datasetItems,
        datasetLabel           = incoming.datasetLabel,
        datasetValue           = incoming.datasetValue,
        datasetHint            = incoming.datasetHint,
        repeatName             = incoming.repeatName,
        repeatLabelControl     = incoming.repeatLabelControl,
        repeatValueControl     = incoming.repeatValueControl,
        repeatHintControl      = incoming.repeatHintControl,
        xpathItems             = incoming.xpathItems,
        xpathLabel             = incoming.xpathLabel,
        xpathValue             = incoming.xpathValue,
        xpathHint              = incoming.xpathHint
      ).normalized
      applySettingsToControl(controlName, controlElem, merged)
    }.getOrElse("")

  def getOrTemplateControlItemsGroupedByValue(controlName: String)(implicit ctx: FormBuilderDocContext): collection.Seq[NodeInfo] = {
    import ctx.bindingIndex
    val holdersWithLang       = FormRunner.findResourceHoldersWithLang(controlName, ctx.resourcesRootElem)
    val hasStoredResourceItem = holdersWithLang.exists { case (_, holder) => (holder / ("item" || "choices")).nonEmpty }
    val isCurrentlyNonStatic  =
      FormRunner.findControlByName(controlName)
        .filter(c => isRationalizedSelectionControl(Some(c)))
        .exists(c => extractSettingsFromControl(c).choicesSource != "static")

    if (hasStoredResourceItem || ! isCurrentlyNonStatic) {
      FormBuilder.getControlItemsGroupedByValue(controlName)
    } else {
      val langsFromHolders = holdersWithLang.map(_._1)
      val allLangs         = if (langsFromHolders.nonEmpty) langsFromHolders else FormRunner.allLangs(ctx.resourcesRootElem)
      val addHints         =
        FormRunner.findControlByName(controlName)
          .filter(c => isRationalizedSelectionControl(Some(c)))
          .map(c => targetSupportsItemHint(extractSettingsFromControl(c)))
          .getOrElse(FormBuilder.hasItemHintEditor(controlName))

      val templateByLang: Map[String, Seq[NodeInfo]] =
        allLangs.map { lang =>
          lang -> (FormRunnerLang.formResourcesInLang(lang) / "template" / "items" / "item")
        }.toMap

      val distinctValues: Seq[String] =
        allLangs.headOption
          .toList
          .flatMap(lang => templateByLang.getOrElse(lang, Nil))
          .map(item => (item / "value").stringValue)
          .filter(_.nonEmpty)
          .distinct

      distinctValues.map { v =>
        def textFor(lang: String, childName: String): String =
          templateByLang
            .getOrElse(lang, Nil)
            .find(i => (i / "value").stringValue == v)
            .map(i => (i / childName).stringValue)
            .getOrElse("")

        elemToNodeInfo(
          <item>{
            for (lang <- allLangs) yield
              <label lang={lang}>{textFor(lang, "label")}</label> ::
              (if (addHints) List(<hint lang={lang}>{textFor(lang, "hint")}</hint>) else Nil)
          }<value>{v}</value></item>
        )
      }
    }
  }

  def findAllDatasetsAsXML(implicit ctx: FormBuilderDocContext): NodeInfo = {
    val fromModel =
      ctx.modelElemOpt.toList.flatMap { m =>
        val from20182Actions =
          (m descendant *)
            .filter(e => e.localname == "dataset-write" || e.localname == "dataset-clear")
            .flatMap(_.attValueOpt("name"))
        val fromLegacyActions =
          (m descendant XFormsNames.XFORMS_VAR_QNAME)
            .filter(_.attValue("name") == "dataset-name")
            .map(_.stringValue)
        val fromInstances =
          (m / (Namespaces.XF -> "instance"))
            .flatMap(_.attValueOpt("id"))
            .filter(_.startsWith("fr-dataset-"))
            .map(_.stripPrefix("fr-dataset-"))
        from20182Actions ++ fromLegacyActions ++ fromInstances
      }

    val fromBody =
      ctx.bodyElemOpt.toList.flatMap { body =>
        (body descendant XFormsItemsetTest)
          .flatMap(is => is.attValueOpt(FBDatasetQName).orElse(is.attValueOpt(FRDatasetQName)))
      }

    val names = (fromModel ++ fromBody).flatMap(_.trimAllToOpt).distinct.sorted
    elemToNodeInfo(
      <datasets>{
        names.map(n => <dataset name={n}/>)
      }</datasets>
    )
  }

  def findAllRepeatsAsXML(lang: String)(implicit ctx: FormBuilderDocContext): NodeInfo = {
    val repeats =
      ctx.bodyElemOpt.toList.flatMap { body =>
        (body descendant *)
          .filter(e => FormRunner.isRepeat(e) && ! FormRunner.isSectionWithTemplateContent(e))
          .flatMap { repeatElem =>
            FormRunner.getControlNameOpt(repeatElem).map { name =>
              val kind  = if (FormRunner.IsSection(repeatElem)) "section" else "grid"
              val label = if (kind == "section") formatDisplayLabel(repeatElem, name, lang) else name
              (kind, name, label)
            }
          }
      }

    elemToNodeInfo(
      <repeats>{
        repeats.map { case (kind, name, label) =>
          <repeat kind={kind} name={name} label={label}/>
        }
      }</repeats>
    )
  }

  def findRepeatItemControlsAsXML(repeatName: String, lang: String)(implicit ctx: FormBuilderDocContext): NodeInfo = {
    val controls =
      repeatName.trimAllToOpt
        .flatMap(FormRunner.findControlByName)
        .filter(e => FormRunner.isRepeat(e) && ! FormRunner.isSectionWithTemplateContent(e))
        .toList
        .flatMap(collectDirectLeafValueControls(_, lang))

    elemToNodeInfo(
      <controls>{
        controls.map { case (name, label) =>
          <control name={name} label={label}/>
        }
      }</controls>
    )
  }
}

object SelectionSettingsOps {

  private object Private {

    val RationalizedXFormsLocalNames: Set[String] = Set(
      "select1",
      "select"
    )

    val RationalizedFrLocalNames: Set[String] = Set(
      "dropdown-select1",
      "dropdown-select1-search",
      "dropdown-select-search",
      "open-select1-search",
      "databound-select1",
      "databound-select1-search",
      "databound-select",
      "databound-select-search",
      "open-select1",
      "open-select",
      "box-select",
      "segmented-select1",
      "cards-select1",
      "cards-select"
    )

    val ShippedLegacyFrLocalNames: Set[String] = Set(
      "dropdown-select1",
      "open-select1",
      "open-select",
      "box-select",
      "segmented-select1",
      "cards-select1",
      "cards-select"
    )

    val FBSelectionQName      : QName = QName("selection",        FBNamespace)
    val FBDatasetQName        : QName = QName("dataset",          FBNamespace)
    val FBRepeatQName         : QName = QName("repeat",           FBNamespace)
    val FBItemsetRefQName     : QName = QName("itemset-ref",      FBNamespace)
    val FBLabelRefQName       : QName = QName("label-ref",        FBNamespace)
    val FBValueRefQName       : QName = QName("value-ref",        FBNamespace)
    val FBHintRefQName        : QName = QName("hint-ref",         FBNamespace)
    val FBLabelControlQName   : QName = QName("label-control",    FBNamespace)
    val FBValueControlQName   : QName = QName("value-control",    FBNamespace)
    val FBHintControlQName    : QName = QName("hint-control",     FBNamespace)

    val FRPdfAppearanceQName  : QName = QName("pdf-appearance",   FRNamespace)
    val FRDatasetQName        : QName = QName("dataset",          FRNamespace)
    val FRRepeatQName         : QName = QName("repeat",           FRNamespace)
    val FRLabelControlQName   : QName = QName("label-control",    FRNamespace)
    val FRValueControlQName   : QName = QName("value-control",    FRNamespace)
    val FRHintControlQName    : QName = QName("hint-control",     FRNamespace)

    val FRDropdownSelect1QName: QName = QName("dropdown-select1", FRNamespace)
    val FRDataboundSelectQName: QName = QName("databound-select", FRNamespace)
    val FROpenSelect1QName    : QName = QName("open-select1",     FRNamespace)
    val FROpenSelectQName     : QName = QName("open-select",      FRNamespace)
    val XFSelect1QName        : QName = QName("select1",          XFormsNames.XFORMS_NAMESPACE_SHORT)
    val XFSelectQName         : QName = QName("select",           XFormsNames.XFORMS_NAMESPACE_SHORT)

    val XFormsItemsetTest     : Test  = Namespaces.XF -> "itemset"
    val XFormsItemTest        : Test  = Namespaces.XF -> "item"
    val XFormsItemElemsTest   : Test  = XFormsItemsetTest || XFormsItemTest || (Namespaces.XF -> "choices")

    val DataFBChoicesSourceQName: QName = QName("data-fb-choices-source")
    val DataFBChoicesDetailQName: QName = QName("data-fb-choices-detail")

    val SelectionSpecificAttQNames: Set[QName] = Set(
      APPEARANCE_QNAME,
      QName("selection"),
      FBSelectionQName,
      QName("suggest-existing"),
      QName("show-value"),
      FRPdfAppearanceQName,
      QName("resource"),
      QName("service-performs-search"),
      QName("service-supports-paging"),
      QName("is-last-page"),
      QName("auto-select-unique-choice"),
      QName("store-label"),
      DataFBChoicesSourceQName,
      DataFBChoicesDetailQName
    )

    val FormulaPrefix       = "{if (string(("
    val FormulaSuffix       = ")[1]) = 'true') then 'open' else ''}"
    val LegacyFormulaPrefix = "{if ("
    val LegacyFormulaSuffix = ") then 'open' else ''}"

    val DefaultServiceResource = "/fr/service/custom/orbeon/controls/countries?all=true"
    val DefaultServiceItems    = "/countries/country"
    val DefaultServiceLabel    = "name"
    val DefaultServiceValue    = "us-code"
    val DefaultServiceHint     = "''"

    case class SelectionSettingsModel(
      enabled                : Boolean,
      cardinality            : String,  // "single" | "multiple"
      appearance             : String,  // "dropdown" | "full" | "segmented" | "cards"
      dropdownStyle          : String,  // "native" | "search"
      layout                 : String,  // "vertical" | "horizontal" | "scroll"
      openSelection          : String,  // "false()" | "true()" | XPath boolean formula
      choicesSource          : String,  // "static" | "service" | "dataset" | "repeat" | "xpath"
      showValue              : Boolean,
      suggestExisting        : Boolean,
      pdfAppearance          : String,  // "" | "selected-only" | "full"
      serviceResource        : String,
      serviceItems           : String,
      serviceLabel           : String,
      serviceValue           : String,
      serviceHint            : String,
      servicePerformsSearch  : Boolean,
      serviceSupportsPaging  : Boolean,
      serviceIsLastPage      : String,
      autoSelectUniqueChoice : Boolean,
      storeLabel             : Boolean,
      datasetName            : String,
      datasetItems           : String,
      datasetLabel           : String,
      datasetValue           : String,
      datasetHint            : String,
      repeatName             : String,
      repeatLabelControl     : String,
      repeatValueControl     : String,
      repeatHintControl      : String,
      xpathItems             : String,
      xpathLabel             : String,
      xpathValue             : String,
      xpathHint              : String,
      staticCount            : Int = 0
    ) {

      def isMultiple    : Boolean = cardinality == "multiple"
      def isOpenBool    : Boolean = openSelection == "true()"
      def isOpenFormula : Boolean = openSelection != "false()" && openSelection != "true()" && openSelection.nonAllBlank
      def isAnyOpen     : Boolean = isOpenBool || isOpenFormula

      def normalized: SelectionSettingsModel = {
        val normAppearance =
          if (choicesSource == "service" || isOpenFormula)
            "dropdown"
          else if (! isMultiple && appearance == "segmented" && isOpenBool)
            "full"
          else if (isMultiple && appearance == "segmented")
            "full"
          else
            appearance

        val requiresSearchForServiceOptions =
          choicesSource == "service" && (
            (! isMultiple && (servicePerformsSearch || storeLabel)) ||
            (! servicePerformsSearch && ! isAnyOpen && autoSelectUniqueChoice)
          )

        val normDropdownStyle =
          if (normAppearance == "dropdown" && (isMultiple || isOpenFormula || (choicesSource == "service" && isAnyOpen) || requiresSearchForServiceOptions))
            "search"
          else
            dropdownStyle

        val normLayout =
          if (normAppearance == "full" && isMultiple)
            layout
          else if (normAppearance == "full" || normAppearance == "cards")
            if (layout == "horizontal") "horizontal" else "vertical"
          else
            "vertical"

        val normPerformsSearch = ! isMultiple && normDropdownStyle == "search" && choicesSource == "service" && servicePerformsSearch
        val normSupportsPaging = normPerformsSearch && serviceSupportsPaging
        val normStoreLabel     = ! isMultiple && normDropdownStyle == "search" && choicesSource == "service" && (normPerformsSearch || storeLabel)
        val normAutoSelect     = normDropdownStyle == "search" && choicesSource == "service" && ! normPerformsSearch && ! isAnyOpen && autoSelectUniqueChoice

        copy(
          appearance             = normAppearance,
          dropdownStyle          = normDropdownStyle,
          layout                 = normLayout,
          servicePerformsSearch  = normPerformsSearch,
          serviceSupportsPaging  = normSupportsPaging,
          serviceIsLastPage      = if (normSupportsPaging) serviceIsLastPage else "",
          autoSelectUniqueChoice = normAutoSelect,
          storeLabel             = normStoreLabel
        )
      }

      def toXml: scala.xml.Elem =
        <selection-settings enabled={enabled.toString}>
          <cardinality>{cardinality}</cardinality>
          <appearance>{appearance}</appearance>
          <dropdown-style>{dropdownStyle}</dropdown-style>
          <layout>{layout}</layout>
          <open-selection>{openSelection}</open-selection>
          <choices-source>{choicesSource}</choices-source>
          <show-value>{showValue.toString}</show-value>
          <suggest-existing>{suggestExisting.toString}</suggest-existing>
          <pdf-appearance>{pdfAppearance}</pdf-appearance>
          <static-count>{staticCount.toString}</static-count>
          <supports-item-hint>{targetSupportsItemHint(this).toString}</supports-item-hint>
          <service-resource>{serviceResource}</service-resource>
          <service-items>{serviceItems}</service-items>
          <service-label>{serviceLabel}</service-label>
          <service-value>{serviceValue}</service-value>
          <service-hint>{serviceHint}</service-hint>
          <service-performs-search>{servicePerformsSearch.toString}</service-performs-search>
          <service-supports-paging>{serviceSupportsPaging.toString}</service-supports-paging>
          <service-is-last-page>{serviceIsLastPage}</service-is-last-page>
          <auto-select-unique-choice>{autoSelectUniqueChoice.toString}</auto-select-unique-choice>
          <store-label>{storeLabel.toString}</store-label>
          <dataset-name>{datasetName}</dataset-name>
          <dataset-items>{datasetItems}</dataset-items>
          <dataset-label>{datasetLabel}</dataset-label>
          <dataset-value>{datasetValue}</dataset-value>
          <dataset-hint>{datasetHint}</dataset-hint>
          <repeat-name>{repeatName}</repeat-name>
          <repeat-label-control>{repeatLabelControl}</repeat-label-control>
          <repeat-value-control>{repeatValueControl}</repeat-value-control>
          <repeat-hint-control>{repeatHintControl}</repeat-hint-control>
          <xpath-items>{xpathItems}</xpath-items>
          <xpath-label>{xpathLabel}</xpath-label>
          <xpath-value>{xpathValue}</xpath-value>
          <xpath-hint>{xpathHint}</xpath-hint>
        </selection-settings>
    }

    object SelectionSettingsModel {

      val default: SelectionSettingsModel = SelectionSettingsModel(
        enabled                = false,
        cardinality            = "single",
        appearance             = "dropdown",
        dropdownStyle          = "native",
        layout                 = "vertical",
        openSelection          = "false()",
        choicesSource          = "static",
        showValue              = false,
        suggestExisting        = false,
        pdfAppearance          = "",
        serviceResource        = DefaultServiceResource,
        serviceItems           = DefaultServiceItems,
        serviceLabel           = DefaultServiceLabel,
        serviceValue           = DefaultServiceValue,
        serviceHint            = DefaultServiceHint,
        servicePerformsSearch  = false,
        serviceSupportsPaging  = false,
        serviceIsLastPage      = "",
        autoSelectUniqueChoice = false,
        storeLabel             = false,
        datasetName            = "",
        datasetItems           = "/*",
        datasetLabel           = "label",
        datasetValue           = "value",
        datasetHint            = "",
        repeatName             = "",
        repeatLabelControl     = "",
        repeatValueControl     = "",
        repeatHintControl      = "",
        xpathItems             = "",
        xpathLabel             = "label",
        xpathValue             = "value",
        xpathHint              = ""
      )

      def fromXml(elem: NodeInfo): SelectionSettingsModel = {
        def str(name: String, fallback: String = ""): String =
          (elem / name).headOption.map(_.stringValue).getOrElse(fallback)
        def bool(name: String): Boolean =
          str(name) == "true"

        SelectionSettingsModel(
          enabled                = elem.attValueOpt("enabled").contains("true"),
          cardinality            = str("cardinality", "single"),
          appearance             = str("appearance", "dropdown"),
          dropdownStyle          = str("dropdown-style", "native"),
          layout                 = str("layout", "vertical"),
          openSelection          = str("open-selection", "false()").trimAllToOpt.getOrElse("false()"),
          choicesSource          = str("choices-source", "static"),
          showValue              = bool("show-value"),
          suggestExisting        = bool("suggest-existing"),
          pdfAppearance          = str("pdf-appearance"),
          serviceResource        = str("service-resource", DefaultServiceResource),
          serviceItems           = str("service-items", DefaultServiceItems),
          serviceLabel           = str("service-label", DefaultServiceLabel),
          serviceValue           = str("service-value", DefaultServiceValue),
          serviceHint            = str("service-hint", DefaultServiceHint),
          servicePerformsSearch  = bool("service-performs-search"),
          serviceSupportsPaging  = bool("service-supports-paging"),
          serviceIsLastPage      = str("service-is-last-page"),
          autoSelectUniqueChoice = bool("auto-select-unique-choice"),
          storeLabel             = bool("store-label"),
          datasetName            = str("dataset-name"),
          datasetItems           = str("dataset-items", "/*"),
          datasetLabel           = str("dataset-label", "label"),
          datasetValue           = str("dataset-value", "value"),
          datasetHint            = str("dataset-hint"),
          repeatName             = str("repeat-name"),
          repeatLabelControl     = str("repeat-label-control"),
          repeatValueControl     = str("repeat-value-control"),
          repeatHintControl      = str("repeat-hint-control"),
          xpathItems             = str("xpath-items"),
          xpathLabel             = str("xpath-label", "label"),
          xpathValue             = str("xpath-value", "value"),
          xpathHint              = str("xpath-hint")
        )
      }
    }

    def unwrapOpenSelectionAttr(localName: String, rawOpt: Option[String]): String =
      rawOpt.flatMap(_.trimAllToOpt) match {
        case None =>
          if (localName == "open-select1" || localName == "open-select" || localName == "open-select1-search")
            "true()"
          else
            "false()"
        case Some("open") =>
          "true()"
        case Some("closed") =>
          "false()"
        case Some(avt) if avt.startsWith(FormulaPrefix) && avt.endsWith(FormulaSuffix) =>
          avt.substring(FormulaPrefix.length, avt.length - FormulaSuffix.length).trimAllToOpt.getOrElse("true()")
        case Some(avt) if avt.startsWith(LegacyFormulaPrefix) && avt.endsWith(LegacyFormulaSuffix) =>
          avt.substring(LegacyFormulaPrefix.length, avt.length - LegacyFormulaSuffix.length).trimAllToOpt.getOrElse("true()")
        case Some(other) =>
          other
      }

    def extractSettingsFromControl(controlElem: NodeInfo): SelectionSettingsModel = {
      val localName   = controlElem.localname
      val isMultiple  = FormRunner.isMultipleSelectionControl(localName)
      val cardinality = if (isMultiple) "multiple" else "single"
      val appTokens   = controlElem.attValueOpt(APPEARANCE_QNAME).toList.flatMap(_.splitTo[List]()).toSet
      val openSel     = unwrapOpenSelectionAttr(
        localName,
        controlElem.attValueOpt(FBSelectionQName).orElse(controlElem.attValueOpt("selection"))
      )

      val (appearance, dropdownStyle, layout) =
        if (localName.startsWith("databound-select")) {
          val style =
            if (localName.endsWith("-search") || appTokens("search") || isMultiple) "search"
            else "native"
          ("dropdown", style, "vertical")
        } else if (localName == "dropdown-select1") {
          ("dropdown", "native", "vertical")
        } else if (localName == "dropdown-select1-search" || localName == "dropdown-select-search" || localName == "open-select1-search") {
          ("dropdown", "search", "vertical")
        } else if (localName == "segmented-select1") {
          ("segmented", "search", "vertical")
        } else if (localName == "cards-select1" || localName == "cards-select") {
          ("cards", "search", if (appTokens("xxf:horizontal")) "horizontal" else "vertical")
        } else if (localName == "box-select") {
          ("full", "search", "scroll")
        } else if (localName == "open-select1") {
          if (appTokens("search"))
            ("dropdown", "search", "vertical")
          else if (appTokens("minimal") || appTokens("dropdown"))
            ("dropdown", "native", "vertical")
          else if (appTokens("segmented"))
            ("segmented", "search", "vertical")
          else if (appTokens("cards"))
            ("cards", "search", if (appTokens("xxf:horizontal")) "horizontal" else "vertical")
          else
            ("full", "native", if (appTokens("xxf:horizontal")) "horizontal" else "vertical")
        } else if (localName == "open-select") {
          if (appTokens("search"))
            ("dropdown", "search", "vertical")
          else if (appTokens("cards"))
            ("cards", "search", if (appTokens("xxf:horizontal")) "horizontal" else "vertical")
          else if (appTokens("scroll"))
            ("full", "search", "scroll")
          else
            ("full", "search", if (appTokens("xxf:horizontal")) "horizontal" else "vertical")
        } else {
          // xf:select1 or xf:select
          if (appTokens("search"))
            ("dropdown", "search", "vertical")
          else if (appTokens("dropdown") || appTokens("minimal") || (! isMultiple && appTokens.isEmpty && openSel == "false()"))
            ("dropdown", "native", "vertical")
          else if (appTokens("segmented"))
            ("segmented", "search", "vertical")
          else if (appTokens("cards"))
            ("cards", "search", if (appTokens("xxf:horizontal")) "horizontal" else "vertical")
          else if (appTokens("scroll"))
            ("full", "search", "scroll")
          else
            ("full", if (isMultiple) "search" else "native", if (appTokens("xxf:horizontal")) "horizontal" else "vertical")
        }

      val itemsetOpt = (controlElem / XFormsItemsetTest).headOption
      def itemChildExpr(childLocal: String, fbAtt: QName, fallback: String): String =
        itemsetOpt.flatMap(_.attValueOpt(fbAtt)).orElse {
          itemsetOpt
            .flatMap(is => (is / (Namespaces.XF -> childLocal)).headOption)
            .flatMap(el => el.attValueOpt("value").orElse(el.attValueOpt("ref")))
        }.getOrElse(fallback)

      val datasetAttrOpt = itemsetOpt.flatMap(is => is.attValueOpt(FBDatasetQName).orElse(is.attValueOpt(FRDatasetQName)))
      val repeatAttrOpt  = itemsetOpt.flatMap(is => is.attValueOpt(FBRepeatQName).orElse(is.attValueOpt(FRRepeatQName)))
      val fbItemsetRef   = itemsetOpt.flatMap(_.attValueOpt(FBItemsetRefQName))
      val rawItemsetRef  = itemsetOpt.flatMap(_.attValueOpt("ref")).getOrElse("")

      val choicesSource =
        if (localName.startsWith("databound-select"))
          "service"
        else if (datasetAttrOpt.isDefined)
          "dataset"
        else if (repeatAttrOpt.isDefined)
          "repeat"
        else if (fbItemsetRef.isDefined || (rawItemsetRef.nonAllBlank && ! rawItemsetRef.startsWith("$form-resources/") && (controlElem / XFormsItemTest).isEmpty))
          "xpath"
        else
          "static"

      val rawPdfApp = controlElem.attValueOpt(FRPdfAppearanceQName).getOrElse("")
      val normPdfApp = rawPdfApp match {
        case "dropdown" | "search" => "selected-only"
        case "full"                => "full"
        case _                     => ""
      }

      val base = SelectionSettingsModel.default.copy(
        enabled         = true,
        cardinality     = cardinality,
        appearance      = appearance,
        dropdownStyle   = dropdownStyle,
        layout          = layout,
        openSelection   = openSel,
        choicesSource   = choicesSource,
        showValue       = controlElem.attValueOpt("show-value").contains("true"),
        suggestExisting = controlElem.attValueOpt("suggest-existing").contains("true"),
        pdfAppearance   = normPdfApp
      )

      choicesSource match {
        case "service" =>
          base.copy(
            serviceResource        = controlElem.attValueOpt("resource").getOrElse(DefaultServiceResource),
            serviceItems           = rawItemsetRef.trimAllToOpt.getOrElse(DefaultServiceItems),
            serviceLabel           = itemChildExpr("label", FBLabelRefQName, DefaultServiceLabel),
            serviceValue           = itemChildExpr("value", FBValueRefQName, DefaultServiceValue),
            serviceHint            = itemChildExpr("hint",  FBHintRefQName,  DefaultServiceHint),
            servicePerformsSearch  = controlElem.attValueOpt("service-performs-search").contains("true"),
            serviceSupportsPaging  = controlElem.attValueOpt("service-supports-paging").contains("true"),
            serviceIsLastPage      = controlElem.attValueOpt("is-last-page").getOrElse(""),
            autoSelectUniqueChoice = controlElem.attValueOpt("auto-select-unique-choice").contains("true"),
            storeLabel             = controlElem.attValueOpt("store-label").contains("true") || controlElem.attValueOpt("service-performs-search").contains("true")
          )
        case "dataset" =>
          base.copy(
            datasetName  = datasetAttrOpt.getOrElse(""),
            datasetItems = fbItemsetRef.orElse(rawItemsetRef.trimAllToOpt).getOrElse("/*"),
            datasetLabel = itemChildExpr("label", FBLabelRefQName, "label"),
            datasetValue = itemChildExpr("value", FBValueRefQName, "value"),
            datasetHint  = itemChildExpr("hint",  FBHintRefQName,  "")
          )
        case "repeat" =>
          val rawLabelCtrl = itemsetOpt.flatMap(is => is.attValueOpt(FBLabelControlQName).orElse(is.attValueOpt(FRLabelControlQName))).getOrElse("")
          val rawValueCtrl = itemsetOpt.flatMap(is => is.attValueOpt(FBValueControlQName).orElse(is.attValueOpt(FRValueControlQName))).getOrElse("")
          base.copy(
            repeatName         = repeatAttrOpt.getOrElse(""),
            repeatLabelControl = rawLabelCtrl,
            repeatValueControl = if (rawValueCtrl == rawLabelCtrl) "" else rawValueCtrl,
            repeatHintControl  = itemsetOpt.flatMap(is => is.attValueOpt(FBHintControlQName).orElse(is.attValueOpt(FRHintControlQName))).getOrElse("")
          )
        case "xpath" =>
          base.copy(
            xpathItems = fbItemsetRef.orElse(rawItemsetRef.trimAllToOpt).getOrElse(""),
            xpathLabel = itemChildExpr("label", FBLabelRefQName, "label"),
            xpathValue = itemChildExpr("value", FBValueRefQName, "value"),
            xpathHint  = itemChildExpr("hint",  FBHintRefQName,  "")
          )
        case _ =>
          base
      }
    }

    def resolveTargetElementAndAppearance(
      existingElem : NodeInfo,
      oldSettings  : SelectionSettingsModel,
      model        : SelectionSettingsModel
    ): (QName, Option[String]) =
      if (model.choicesSource == "service") {
        if (model.isMultiple)
          (FRDataboundSelectQName, Some("search"))
        else if (model.dropdownStyle == "search") {
          if (existingElem.localname == "databound-select1-search" && existingElem.attValueOpt(APPEARANCE_QNAME).isEmpty)
            (FRDataboundSelect1SearchQName, None)
          else
            (FRDataboundSelect1QName, Some("search"))
        } else {
          (FRDataboundSelect1QName, Some("minimal"))
        }
      } else {
        val preserveShippedLegacyElem =
          existingElem.qName.namespace.uri == FRNamespace.uri     &&
            ShippedLegacyFrLocalNames(existingElem.localname)      &&
            model.choicesSource == "static"                        &&
            ! model.isOpenFormula                                  &&
            oldSettings.cardinality   == model.cardinality         &&
            oldSettings.appearance    == model.appearance          &&
            oldSettings.dropdownStyle == model.dropdownStyle       &&
            oldSettings.layout        == model.layout              &&
            oldSettings.isOpenBool    == model.isOpenBool

        if (preserveShippedLegacyElem) {
          (existingElem.qName, existingElem.attValueOpt(APPEARANCE_QNAME).flatMap(_.trimAllToOpt))
        } else if (! model.isMultiple) {
          model.appearance match {
            case "dropdown" =>
              if (model.dropdownStyle == "search")
                (XFSelect1QName, Some("search"))
              else if (model.isOpenBool)
                (XFSelect1QName, Some("dropdown"))
              else
                (FRDropdownSelect1QName, None)
            case "segmented" =>
              (XFSelect1QName, Some("segmented"))
            case "cards" =>
              (XFSelect1QName, Some(if (model.layout == "horizontal") "cards xxf:horizontal" else "cards"))
            case _ =>
              (XFSelect1QName, Some(if (model.layout == "horizontal") "full xxf:horizontal" else "full"))
          }
        } else {
          model.appearance match {
            case "dropdown" =>
              (XFSelectQName, Some("search"))
            case "cards" =>
              (XFSelectQName, Some(if (model.layout == "horizontal") "cards xxf:horizontal" else "cards"))
            case _ =>
              val app = model.layout match {
                case "scroll"     => "scroll"
                case "horizontal" => "full xxf:horizontal"
                case _            => "full"
              }
              (XFSelectQName, Some(app))
          }
        }
      }

    def applySettingsToControl(
      controlName : String,
      controlElem : NodeInfo,
      model       : SelectionSettingsModel
    )(implicit
      ctx         : FormBuilderDocContext
    ): String = {
      val oldSettings                      = extractSettingsFromControl(controlElem)
      val (targetQName, targetAppearance)  = resolveTargetElementAndAppearance(controlElem, oldSettings, model)
      val updatedElem                      = rename(controlElem, targetQName)

      // 1. Remove previous selection-specific attributes while keeping @id, @bind, @class, @autocomplete, etc.
      val attsToDelete = (updatedElem /@ @*).filter(a => SelectionSpecificAttQNames(a.qName))
      if (attsToDelete.nonEmpty)
        delete(attsToDelete)

      // 2. Build new selection attributes
      val newAtts = scala.collection.mutable.ListBuffer.empty[NodeInfo]

      targetAppearance.foreach { app =>
        newAtts += attributeInfo(APPEARANCE_QNAME, app)
      }

      if (model.isOpenBool) {
        if (targetQName != FROpenSelect1QName && targetQName != FROpenSelectQName) {
          val selAttrQName = if (model.choicesSource == "service") FBSelectionQName else QName("selection")
          newAtts += attributeInfo(selAttrQName, "open")
        }
      } else if (model.isOpenFormula) {
        newAtts += attributeInfo(FBSelectionQName, s"$FormulaPrefix${model.openSelection.trimAllToEmpty}$FormulaSuffix")
      }

      if (model.appearance == "dropdown" && model.dropdownStyle == "search" && model.showValue)
        newAtts += attributeInfo(QName("show-value"), "true")

      if (model.choicesSource == "static" && model.appearance == "dropdown" && model.dropdownStyle == "search" && model.suggestExisting)
        newAtts += attributeInfo(QName("suggest-existing"), "true")

      if (model.appearance == "dropdown" && model.choicesSource != "service" && model.pdfAppearance.nonAllBlank) {
        val pdfToken = model.pdfAppearance match {
          case "selected-only" => if (model.dropdownStyle == "search") "search" else "dropdown"
          case "full"          => "full"
          case other           => other
        }
        newAtts += attributeInfo(FRPdfAppearanceQName, pdfToken)
      }

      if (model.choicesSource == "service") {
        newAtts += attributeInfo(QName("resource"), model.serviceResource.trimAllToEmpty)
        if (! model.isMultiple && model.dropdownStyle == "search") {
          newAtts += attributeInfo(QName("service-performs-search"), model.servicePerformsSearch.toString)
          newAtts += attributeInfo(QName("service-supports-paging"), model.serviceSupportsPaging.toString)
          newAtts += attributeInfo(QName("is-last-page"),            model.serviceIsLastPage.trimAllToEmpty)
        }
        if (model.dropdownStyle == "search" && model.autoSelectUniqueChoice)
          newAtts += attributeInfo(QName("auto-select-unique-choice"), "true")
        if (! model.isMultiple && model.dropdownStyle == "search" && model.storeLabel && ! model.servicePerformsSearch)
          newAtts += attributeInfo(QName("store-label"), "true")
      } else {
        def escapeAvtBraces(s: String): String =
          s.replace("{", "{{").replace("}", "}}")

        model.choicesSource match {
          case "dataset" =>
            newAtts += attributeInfo(DataFBChoicesSourceQName, "dataset")
            newAtts += attributeInfo(DataFBChoicesDetailQName, escapeAvtBraces(model.datasetName.trimAllToEmpty))
          case "repeat" =>
            newAtts += attributeInfo(DataFBChoicesSourceQName, "repeat")
            newAtts += attributeInfo(DataFBChoicesDetailQName, escapeAvtBraces(model.repeatName.trimAllToEmpty))
          case "xpath" =>
            newAtts += attributeInfo(DataFBChoicesSourceQName, "xpath")
            newAtts += attributeInfo(DataFBChoicesDetailQName, escapeAvtBraces(model.xpathItems.trimAllToEmpty))
          case _ =>
        }
      }

      if (newAtts.nonEmpty)
        insert(into = updatedElem, origin = newAtts.toList)

      // 3. Reconcile `<xf:itemset>` on the control and `<item>` holders in `fr-form-resources`
      reconcileItemsetAndResources(controlName, updatedElem, oldSettings, model)

      // 4. Clean up `@label` on data holders if neither `service-performs-search` nor `store-label` is enabled
      if (! (model.choicesSource == "service" && (model.servicePerformsSearch || model.storeLabel))) {
        for (holder <- FormRunner.findDataHolders(controlName))
          delete(holder /@ "label")
      }

      updatedElem.parentOption.foreach(FormBuilder.normalizeCellHorizontalAlign)

      targetAppearance.getOrElse("")
    }

    def previewHorizontalAlignInfo(settingsElem: NodeInfo): Array[String] = {
      val model = SelectionSettingsModel.fromXml(settingsElem).normalized
      if (! model.enabled) {
        Array("none", "full")
      } else if (! model.isMultiple) {
        model.appearance match {
          case "dropdown" if model.dropdownStyle == "native" && ! model.isOpenBool && ! model.isOpenFormula =>
            Array("flexible", "full")
          case "segmented" =>
            Array("flexible", "left")
          case _ =>
            Array("none", "full")
        }
      } else {
        if (model.appearance != "dropdown" && model.appearance != "cards" && model.layout == "scroll")
          Array("natural", "left")
        else
          Array("none", "full")
      }
    }

    def reconcileItemsetAndResources(
      controlName : String,
      updatedElem : NodeInfo,
      oldSettings : SelectionSettingsModel,
      model       : SelectionSettingsModel
    )(implicit
      ctx         : FormBuilderDocContext
    ): Unit = {
      val wasStatic = oldSettings.choicesSource == "static"
      val isStatic  = model.choicesSource == "static"

      model.choicesSource match {
        case "static" =>
          // Preserve existing static `<xf:itemset>` / `<xf:item>` / `<xf:choices>` if already static; otherwise create standard static itemset
          val hasExistingStaticItemset =
            wasStatic && (updatedElem / XFormsItemElemsTest).nonEmpty &&
              (updatedElem / XFormsItemsetTest).forall(is =>
                is.attValueOpt(FRDatasetQName).isEmpty &&
                is.attValueOpt(FBDatasetQName).isEmpty &&
                is.attValueOpt(FRRepeatQName).isEmpty  &&
                is.attValueOpt(FBRepeatQName).isEmpty  &&
                is.attValueOpt(FBItemsetRefQName).isEmpty
              )

          if (! hasExistingStaticItemset) {
            delete(updatedElem / XFormsItemElemsTest)
            val resourceRef = FormBuilder.buildItemsetResourcePointer(controlName, FormBuilder.hasGroupedItemsInResources(controlName))
            val includeHint = targetSupportsItemHint(model)
            val newItemset: NodeInfo =
              if (includeHint)
                elemToNodeInfo(
                  <xf:itemset xmlns:xf="http://www.w3.org/2002/xforms" ref={resourceRef}>
                    <xf:label ref="label"/>
                    <xf:value ref="value"/>
                    <xf:hint ref="hint"/>
                  </xf:itemset>
                )
              else
                elemToNodeInfo(
                  <xf:itemset xmlns:xf="http://www.w3.org/2002/xforms" ref={resourceRef}>
                    <xf:label ref="label"/>
                    <xf:value ref="value"/>
                  </xf:itemset>
                )
            insert(into = updatedElem, after = updatedElem / *, origin = List(newItemset))
          }

          // Ensure `fr-form-resources` has `<item>` entries in every form language
          val includeHint = targetSupportsItemHint(model)
          for ((formLang, holder) <- FormRunner.findResourceHoldersWithLang(controlName, ctx.resourcesRootElem)) {
            if ((holder / "item").isEmpty && (holder / "choices").isEmpty) {
              val fbResourceInFormLang  = FormRunnerLang.formResourcesInLang(formLang)
              val originalTemplateItems = fbResourceInFormLang / "template" / "items" / "item"
              val itemsResourceEls =
                if (includeHint)
                  originalTemplateItems
                else
                  originalTemplateItems.map { item =>
                    elementInfo("item", (item / *).filter(_.localname != "hint"))
                  }
              if (itemsResourceEls.nonEmpty)
                insert(
                  into   = holder,
                  after  = holder / *,
                  origin = itemsResourceEls.map(copyElementInfoWithoutExtraNamespaces(_, None))
                )
            }
          }

        case "service" =>
          delete(updatedElem / XFormsItemElemsTest)
          val hintRef = model.serviceHint.trimAllToOpt.getOrElse("''")
          val serviceItemset: NodeInfo =
            elemToNodeInfo(
              <xf:itemset xmlns:xf="http://www.w3.org/2002/xforms" ref={model.serviceItems.trimAllToEmpty}>
                <xf:label ref={model.serviceLabel.trimAllToEmpty}/>
                <xf:value ref={model.serviceValue.trimAllToEmpty}/>
                <xf:hint ref={hintRef}/>
              </xf:itemset>
            )
          insert(into = updatedElem, after = updatedElem / *, origin = List(serviceItemset))

        case "dataset" =>
          delete(updatedElem / XFormsItemElemsTest)
          // At design time in Form Builder, stash XPath attributes under `fb:*` and point `@ref` at `()` so the canvas
          // doesn't fail evaluating runtime dataset paths; `deannotate.xpl` restores `fr:dataset` and `@ref`/`@value`.
          val hintVal = model.datasetHint.trimAllToEmpty
          val datasetItemset: NodeInfo =
            elemToNodeInfo(
              <xf:itemset
                xmlns:xf="http://www.w3.org/2002/xforms"
                xmlns:fb="http://orbeon.org/oxf/xml/form-builder"
                ref="()"
                fb:dataset={model.datasetName.trimAllToEmpty}
                fb:itemset-ref={model.datasetItems.trimAllToEmpty}
                fb:label-ref={model.datasetLabel.trimAllToEmpty}
                fb:value-ref={model.datasetValue.trimAllToEmpty}
                fb:hint-ref={if (hintVal.nonEmpty) hintVal else null}>
                <xf:label ref="label"/>
                <xf:value ref="value"/>
              </xf:itemset>
            )
          insert(into = updatedElem, after = updatedElem / *, origin = List(datasetItemset))

        case "repeat" =>
          delete(updatedElem / XFormsItemElemsTest)
          val valCtrl  = model.repeatValueControl.trimAllToOpt.getOrElse(model.repeatLabelControl.trimAllToEmpty)
          val hintCtrl = model.repeatHintControl.trimAllToEmpty
          val repeatItemset: NodeInfo =
            elemToNodeInfo(
              <xf:itemset
                xmlns:xf="http://www.w3.org/2002/xforms"
                xmlns:fb="http://orbeon.org/oxf/xml/form-builder"
                ref="()"
                fb:repeat={model.repeatName.trimAllToEmpty}
                fb:label-control={model.repeatLabelControl.trimAllToEmpty}
                fb:value-control={valCtrl}
                fb:hint-control={if (hintCtrl.nonEmpty) hintCtrl else null}>
                <xf:label ref="label"/>
                <xf:value ref="value"/>
              </xf:itemset>
            )
          insert(into = updatedElem, after = updatedElem / *, origin = List(repeatItemset))

        case "xpath" =>
          delete(updatedElem / XFormsItemElemsTest)
          val hintVal = model.xpathHint.trimAllToEmpty
          val xpathItemset: NodeInfo =
            elemToNodeInfo(
              <xf:itemset
                xmlns:xf="http://www.w3.org/2002/xforms"
                xmlns:fb="http://orbeon.org/oxf/xml/form-builder"
                ref="()"
                fb:itemset-ref={model.xpathItems.trimAllToEmpty}
                fb:label-ref={model.xpathLabel.trimAllToEmpty}
                fb:value-ref={model.xpathValue.trimAllToEmpty}
                fb:hint-ref={if (hintVal.nonEmpty) hintVal else null}>
                <xf:label ref="label"/>
                <xf:value ref="value"/>
              </xf:itemset>
            )
          insert(into = updatedElem, after = updatedElem / *, origin = List(xpathItemset))

        case _ =>
      }

      if (wasStatic && ! isStatic) {
        for ((_, holder) <- FormRunner.findResourceHoldersWithLang(controlName, ctx.resourcesRootElem))
          delete(holder / ("item" || "choices"))
      }
    }

    def targetSupportsItemHint(model: SelectionSettingsModel): Boolean =
      ! (model.appearance == "segmented" || (model.appearance == "full" && model.layout == "scroll" && ! model.isOpenBool))

    val ExcludedRepeatLeafLocalNames: Set[String] = Set(
      "trigger",
      "explanation",
      "image",
      "wpaint",
      "attachment",
      "image-attachment",
      "audio-attachment",
      "video-attachment",
      "handwritten-signature"
    )

    def formatDisplayLabel(elem: NodeInfo, controlName: String, lang: String)(implicit ctx: FormBuilderDocContext): String = {
      val labelElems = FormRunner.findControlOrSeparateLabelElem(elem).toList
      val isHtml     = FormRunner.hasHTMLMediatype(labelElems)

      def cleanLabel(raw: String): Option[String] =
        (if (isHtml) FormRunner.removeHtmlTags(raw) else raw).trimAllToOpt

      val resHolders = FormRunner.findResourceHoldersWithLang(controlName, ctx.resourcesRootElem)
      val fromLangOpt =
        resHolders
          .find(_._1 == lang)
          .flatMap(h => (h._2 / "label").headOption)
          .flatMap(el => cleanLabel(el.stringValue))

      val fromFallbackLangOpt =
        resHolders
          .iterator
          .flatMap { case (_, h) => (h / "label").headOption.flatMap(el => cleanLabel(el.stringValue)) }
          .nextOption()

      val fromInlineOpt =
        labelElems
          .headOption
          .filter(l => l.attValueOpt("ref").isEmpty && l.attValueOpt("bind").isEmpty && l.attValueOpt("value").isEmpty)
          .flatMap(el => cleanLabel(el.stringValue))

      fromLangOpt.orElse(fromFallbackLangOpt).orElse(fromInlineOpt) match {
        case Some(lbl) => s"$lbl ($controlName)"
        case None      => controlName
      }
    }

    def collectDirectLeafValueControls(containerElem: NodeInfo, lang: String)(implicit ctx: FormBuilderDocContext): List[(String, String)] = {
      val buf = scala.collection.mutable.ListBuffer.empty[(String, String)]

      def visit(node: NodeInfo, isRootRepeat: Boolean): Unit =
        if (! isRootRepeat && (FormRunner.isRepeat(node) || FormRunner.isSectionWithTemplateContent(node))) {
          // Do not descend into nested sub-repeats or section templates
        } else if (FormRunner.IsSection(node) || FormRunner.IsGrid(node) || node.localname == "c" || node.localname == "tr" || node.localname == "td") {
          (node / *).foreach(visit(_, isRootRepeat = false))
        } else {
          for {
            ctrlName <- FormRunner.getControlNameOpt(node)
            if node.hasAtt("bind") && ! ExcludedRepeatLeafLocalNames(node.localname)
          } {
            buf += (ctrlName -> formatDisplayLabel(node, ctrlName, lang))
          }
        }

      visit(containerElem, isRootRepeat = true)
      buf.toList
    }
  }
}
