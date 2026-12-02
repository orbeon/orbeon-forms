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
package org.orbeon.oxf.fr.pdf

import io.circe.{Json, JsonObject, parser}
import org.orbeon.dom
import org.orbeon.dom.saxon.DocumentWrapper
import org.orbeon.oxf.fr.FormRunner
import org.orbeon.oxf.fr.pdf.definitions20231.*
import org.orbeon.oxf.fr.process.ProcessEditorUI
import org.orbeon.oxf.util.CoreCrossPlatformSupport
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{IndentedLogger, LoggerFactory, StaticXPath, XPath}
import org.orbeon.oxf.xforms.action.XFormsAPI.inScopeContainingDocumentOpt
import org.orbeon.oxf.xml.ShareableXPathStaticContext
import org.orbeon.saxon.functions.FunctionLibrary
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xml.NamespaceMapping

import scala.util.{Success, Try}


object PdfHeaderFooterEditorUI {

  import Private.*

  val ParamNameRegex = """^[A-Za-z_][A-Za-z0-9\-_]*$""".r
  val LangCodeRegex  = """^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*$|^_$""".r

  val EmptyOverrideJson: String =
    """{
      |  "pages": {},
      |  "parameters": {}
      |}""".stripMargin

  val BuiltInDefaultConfig: FormRunnerPdfConfigRoot =
    FormRunnerPdfConfigRoot(
      pages = Map(
        HeaderFooterPageType.All -> Map(
          HeaderFooterType.Header -> Map(
            HeaderFooterPosition.Left   -> PdfHeaderFooterCellConfig.Template(Map("_" -> "{$fr-logo}"), None, None),
            HeaderFooterPosition.Center -> PdfHeaderFooterCellConfig.Template(Map("_" -> "{$fr-form-title}"), None, None),
            HeaderFooterPosition.Right  -> PdfHeaderFooterCellConfig.Template(Map("_" -> ""), None, None)
          ),
          HeaderFooterType.Footer -> Map(
            HeaderFooterPosition.Left   -> PdfHeaderFooterCellConfig.Template(Map("_" -> "{$fr-form-title}"), None, None),
            HeaderFooterPosition.Center -> PdfHeaderFooterCellConfig.Template(Map("_" -> "{$fr-page-number} / {$fr-page-count}"), None, None),
            HeaderFooterPosition.Right  -> PdfHeaderFooterCellConfig.Template(Map("_" -> ""), None, None)
          )
        )
      ),
      parameters = List(
        Param.ImageParam     ("fr-logo",        None),
        Param.FormTitleParam ("fr-form-title"),
        Param.PageNumberParam("fr-page-number", Some(CounterFormat.Decimal)),
        Param.PageCountParam ("fr-page-count",  Some(CounterFormat.Decimal))
      )
    )

  //@XPathFunction
  def isValidPdfHeaderFooterJson(jsonString: String): Boolean =
    Option(jsonString).flatMap(_.trimAllToOpt) match {
      case None =>
        true
      case Some(nonEmpty) =>
        hasNoRawJsonSentinels(nonEmpty) && (
          PdfConfig20231.decode(nonEmpty) match {
            case Success(config) => isValidConfigSemantic(config)
            case _               => false
          }
        )
    }

  //@XPathFunction
  def isValidXPathExpression(expr: String): Boolean =
    Option(expr).flatMap(_.trimAllToOpt).forall(compileXPathCheck)

  //@XPathFunction
  def formatPdfHeaderFooterJson(jsonString: String): String = {
    val raw = Option(jsonString).getOrElse("")
    raw.trimAllToOpt match {
      case None =>
        EmptyOverrideJson
      case Some(nonEmpty) =>
        parser.parse(nonEmpty) match {
          case Right(json) if json.isObject => json.spaces2
          case _                            => raw
        }
    }
  }

  //@XPathFunction
  def resolveInheritedConfigJson(
    app             : String,
    form            : String,
    profiles        : String,
    parentScopeJsons: Array[String]
  ): String = {
    val effApp       = Option(app).flatMap(_.trimAllToOpt).getOrElse("*")
    val effForm      = Option(form).flatMap(_.trimAllToOpt).getOrElse("*")
    val firstProfile = Option(profiles).toList.flatMap(_.splitTo[List]()).headOption

    // Resolve `.default` properties up to `(effApp, effForm, firstProfile)` plus any static/saved
    // `oxf.fr.detail.pdf.header-footer` properties strictly less specific than `(effApp, effForm, firstProfile)`,
    // then fold live parent scopes from the Configuration UI on top.
    val baseConfig =
      resolveStrictParentPropertyChain(effApp, effForm, firstProfile).getOrElse(BuiltInDefaultConfig)

    // `parentScopeJsons` from `$parent-scopes` is ordered closest-parent-first -> Global-last, so reverse it
    val orderedParentConfigs =
      Option(parentScopeJsons)
        .map(_.toList.reverse)
        .getOrElse(Nil)
        .flatMap(_.trimAllToOpt)
        .flatMap(s => PdfConfig20231.decode(s).toOption)

    val merged = orderedParentConfigs.foldLeft(baseConfig)(PdfConfig20231.merge)
    PdfConfig20231.configToJsonStringIndented(merged)
  }

  //@XPathFunction
  def resolveFormBuilderInheritedConfigJson(
    app            : String,
    form           : String,
    propertyProfile: String
  ): String = {
    val effApp     = Option(app).flatMap(_.trimAllToOpt).getOrElse("*")
    val effForm    = Option(form).flatMap(_.trimAllToOpt).getOrElse("*")
    val profileOpt = Option(propertyProfile).flatMap(_.trimAllToOpt).filter(_ != "[none]")
    val resolved   =
      Try(PdfConfig20231.resolvePropertyChainConfig(effApp, effForm, profileOpt).map(_._1))
        .toOption
        .flatten
        .getOrElse(BuiltInDefaultConfig)

    PdfConfig20231.configToJsonStringIndented(resolved)
  }

  //@XPathFunction
  def jsonToUiXml(
    jsonString         : String,
    inheritedJsonString: String,
    availableLangs     : String
  ): NodeInfo = {
    val localConfig =
      Option(jsonString)
        .flatMap(_.trimAllToOpt)
        .flatMap(s => PdfConfig20231.decode(s).toOption)
        .getOrElse(PdfConfig20231.EmptyConfig)

    val inheritedConfig =
      Option(inheritedJsonString)
        .flatMap(_.trimAllToOpt)
        .flatMap(s => PdfConfig20231.decode(s).toOption)
        .getOrElse(BuiltInDefaultConfig)

    val langs =
      Option(availableLangs)
        .toList
        .flatMap(_.splitTo[List]())
        .filter(l => l.nonEmpty && l != "*" && l != "_")
        .distinct match {
          case Nil      => List("en", "fr")
          case nonEmpty => nonEmpty
        }

    val doc = buildEditorDom(localConfig, inheritedConfig, langs)
    new DocumentWrapper(doc, null, StaticXPath.GlobalConfiguration).rootElement
  }

  //@XPathFunction
  def uiXmlToJson(editorElOrNull: NodeInfo): String =
    Option(editorElOrNull) match {
      case None =>
        EmptyOverrideJson
      case Some(editorEl) =>
        serializeEditorNodeToJson(editorEl)
    }

  //@XPathFunction
  def unknownParamsInCell(cellElemOrNull: NodeInfo, editorElemOrNull: NodeInfo): Array[String] =
    (Option(cellElemOrNull), Option(editorElemOrNull)) match {
      case (Some(cellEl), Some(editorEl)) if cellEl.attValue("mode") == "template" =>
        val definedNames =
          ((editorEl / "params" / "param" /@ "name").map(_.stringValue.trimAllToEmpty) ++
           (editorEl / "inherited-params" / "param" /@ "name").map(_.stringValue.trimAllToEmpty))
            .filter(_.nonEmpty)
            .toSet

        val referenced = referencedParamsInCell(cellEl)
        referenced.filterNot(definedNames).toArray
      case _ =>
        Array.empty
    }

  //@XPathFunction
  def paramUsageCount(paramName: String, editorElemOrNull: NodeInfo): Int = {
    val trimmed = Option(paramName).map(_.trimAllToEmpty).getOrElse("")
    if (trimmed.isEmpty) {
      0
    } else {
      Option(editorElemOrNull) match {
        case None => 0
        case Some(editorEl) =>
          val allCells = (editorEl / "pages" / "page" / "band" / "cell").toList
          allCells.count { cellEl =>
            effectiveReferencedParamsForCell(cellEl, editorEl).contains(trimmed)
          }
      }
    }
  }

  private object Private {

    implicit val Logger: IndentedLogger =
      new IndentedLogger(LoggerFactory.createLogger(PdfHeaderFooterEditorUI.getClass))

    val UiPageOrder: List[HeaderFooterPageType] = List(
      HeaderFooterPageType.All,
      HeaderFooterPageType.First,
      HeaderFooterPageType.Even,
      HeaderFooterPageType.Odd
    )

    val PlaceholderRegex = """(?<!\{)\{\$([A-Za-z0-9\-_]+)\}""".r

    val DefaultXPathNamespaces: NamespaceMapping =
      NamespaceMapping(ProcessEditorUI.ProcessNamespaceMapping)

    def currentFunctionLibrary: FunctionLibrary =
      inScopeContainingDocumentOpt
        .map(_.partAnalysis.functionLibrary)
        .getOrElse(FormRunner.componentsFunctionLibrary)

    def compileXPathCheck(xpathString: String): Boolean =
      Try(
        XPath.compileExpressionMinimal(
          staticContext = new ShareableXPathStaticContext(
            XPath.GlobalConfiguration,
            DefaultXPathNamespaces,
            currentFunctionLibrary
          ),
          xpathString   = xpathString,
          avt           = false
        )
      ).isSuccess

    def hasNoRawJsonSentinels(jsonString: String): Boolean =
      parser.parse(jsonString).toOption.flatMap(_.asObject).exists { rootObj =>
        val paramsOk =
          rootObj("parameters") match {
            case Some(pJson) =>
              pJson.asObject.exists { pObj =>
                val keys = pObj.keys.toList
                keys.forall(k => k.nonEmpty && ParamNameRegex.matches(k))
              }
            case None =>
              false
          }
        val pagesOk =
          rootObj("pages") match {
            case Some(pgJson) =>
              pgJson.asObject.exists { pgObj =>
                pgObj.values.forall { bandMapJson =>
                  bandMapJson.asObject.exists { bandObj =>
                    bandObj.values.forall { posMapJson =>
                      posMapJson.asObject.exists { posObj =>
                        posObj.values.forall { cellJson =>
                          cellJson.asString.isDefined || cellJson.asObject.exists { cellObj =>
                            cellObj("values").flatMap(_.asObject).exists { valObj =>
                              valObj.keys.forall(k => k.nonEmpty && LangCodeRegex.matches(k))
                            }
                          }
                        }
                      }
                    }
                  }
                }
              }
            case None =>
              false
          }
        paramsOk && pagesOk
      }

    def isValidConfigSemantic(config: FormRunnerPdfConfigRoot): Boolean = {
      val names       = config.parameters.map(_.name.trimAllToEmpty)
      val uniqueNames = names.forall(n => n.nonEmpty && ParamNameRegex.matches(n)) && names.distinct.size == names.size

      val paramsValid =
        config.parameters.forall {
          case Param.ControlValueParam(_, cnOpt, ccOpt) =>
            val hasCn = cnOpt.exists(cn => cn.nonAllBlank && ParamNameRegex.matches(cn.trim))
            val hasCc = ccOpt.exists(_.nonAllBlank)
            hasCn || hasCc
          case Param.ExpressionParam(_, expr) =>
            expr.nonAllBlank && compileXPathCheck(expr.trim)
          case _ =>
            true
        }

      val cellsValid =
        config.pages.values.forall { bands =>
          bands.values.forall { cells =>
            cells.values.forall {
              case PdfHeaderFooterCellConfig.Template(values, visibleOpt, _) =>
                values.keys.forall(k => k.nonEmpty && LangCodeRegex.matches(k)) &&
                  visibleOpt.forall(v => v.isAllBlank || compileXPathCheck(v.trim))
              case _ =>
                true
            }
          }
        }

      uniqueNames && paramsValid && cellsValid
    }

    def resolveStrictParentPropertyChain(
      app       : String,
      form      : String,
      profileOpt: Option[String]
    ): Option[FormRunnerPdfConfigRoot] =
      Try {
        val propertySet = CoreCrossPlatformSupport.properties
        val scopes = {
          val b = List.newBuilder[(String, String)]
          b += (("*" , "*"))
          if (form != "*") b += (("*", form))
          if (app  != "*") b += ((app, "*"))
          if (app  != "*" && form != "*") b += ((app, form))
          b.result()
        }
        val profileSteps = profileOpt match {
          case Some(p) => List(None, Some(p))
          case None    => List(None)
        }

        def decodedChain(baseName: String, excludeSelf: Boolean): List[FormRunnerPdfConfigRoot] =
          for {
            (a, f)   <- scopes
            pStep    <- profileSteps
            if ! (excludeSelf && a == app && f == form && pStep == profileOpt)
            fullName  = s"$baseName.$a.$f"
            prop     <- propertySet.getPropertyOpt(fullName, pStep)
            if prop.name == fullName && (pStep match {
              case None    => prop.profiles.isEmpty
              case Some(p) => prop.profiles.contains(p)
            }) && prop.stringValue.nonAllBlank
            state    <- PdfConfig20231.decode(prop.stringValue).toOption
          } yield state

        val allDecoded =
          decodedChain(PdfConfig20231.HeaderFooterDefaultPropertyName, excludeSelf = false) ++
            decodedChain(PdfConfig20231.HeaderFooterUserPropertyName, excludeSelf = true)

        allDecoded.reduceOption(PdfConfig20231.merge)
      }.toOption.flatten

    def buildEditorDom(
      localConfig    : FormRunnerPdfConfigRoot,
      inheritedConfig: FormRunnerPdfConfigRoot,
      langs          : List[String]
    ): dom.Document = {
      val doc        = dom.Document("editor")
      val editorRoot = doc.getRootElement
      for ((prefix, uri) <- ProcessEditorUI.ProcessNamespaceMapping if prefix.nonEmpty)
        editorRoot.addNamespace(prefix, uri)
      val pagesElem  = editorRoot.addElement("pages")
      val firstLang  = langs.headOption.getOrElse("en")

      for (pt <- UiPageOrder) {
        val pageElem = pagesElem.addElement("page")
        pageElem.addAttribute("type", PdfConfig20231.pageTypeToString(pt))

        for (bt <- HeaderFooterType.AllValues) {
          val bandElem = pageElem.addElement("band")
          bandElem.addAttribute("type", PdfConfig20231.headerFooterTypeToString(bt))

          for (pos <- HeaderFooterPosition.AllValues) {
            val cellElem = bandElem.addElement("cell")
            cellElem.addAttribute("pos", PdfConfig20231.positionToString(pos))

            val localCellOpt =
              localConfig.pages.get(pt).flatMap(_.get(bt)).flatMap(_.get(pos))
            val directInheritedOpt =
              inheritedConfig.pages.get(pt).flatMap(_.get(bt)).flatMap(_.get(pos))
                .filter(_ != PdfHeaderFooterCellConfig.Inherit)

            // Populate local state
            val translationsElem = cellElem.addElement("translations")
            localCellOpt match {
              case None | Some(PdfHeaderFooterCellConfig.Inherit) =>
                cellElem.addAttribute("mode",         "inherit")
                cellElem.addAttribute("lang-mode",    "single")
                cellElem.addAttribute("single",       "")
                cellElem.addAttribute("visible-mode", "always")
                cellElem.addAttribute("visible",      "")
                cellElem.addAttribute("css",          "")
                appendTranslationElem(translationsElem, firstLang, "")

              case Some(PdfHeaderFooterCellConfig.None) =>
                cellElem.addAttribute("mode",         "none")
                cellElem.addAttribute("lang-mode",    "single")
                cellElem.addAttribute("single",       "")
                cellElem.addAttribute("visible-mode", "always")
                cellElem.addAttribute("visible",      "")
                cellElem.addAttribute("css",          "")
                appendTranslationElem(translationsElem, firstLang, "")

              case Some(PdfHeaderFooterCellConfig.Template(values, visibleOpt, cssOpt)) =>
                cellElem.addAttribute("mode", "template")
                populateTemplateFields(
                  cellElem         = cellElem,
                  translationsElem = translationsElem,
                  values           = values,
                  visibleOpt       = visibleOpt,
                  cssOpt           = cssOpt,
                  firstLang        = firstLang,
                  prefix           = ""
                )
            }

            // Populate direct-inherited snapshot metadata on the same cell
            val inhTranslationsElem = cellElem.addElement("inherited-translations")
            directInheritedOpt match {
              case None =>
                cellElem.addAttribute("inherited-has-direct",   "false")
                cellElem.addAttribute("inherited-kind",         "")
                cellElem.addAttribute("inherited-lang-mode",    "single")
                cellElem.addAttribute("inherited-single",       "")
                cellElem.addAttribute("inherited-visible-mode", "always")
                cellElem.addAttribute("inherited-visible",      "")
                cellElem.addAttribute("inherited-css",          "")
                appendTranslationElem(inhTranslationsElem, firstLang, "")

              case Some(PdfHeaderFooterCellConfig.None) =>
                cellElem.addAttribute("inherited-has-direct",   "true")
                cellElem.addAttribute("inherited-kind",         "none")
                cellElem.addAttribute("inherited-lang-mode",    "single")
                cellElem.addAttribute("inherited-single",       "")
                cellElem.addAttribute("inherited-visible-mode", "always")
                cellElem.addAttribute("inherited-visible",      "")
                cellElem.addAttribute("inherited-css",          "")
                appendTranslationElem(inhTranslationsElem, firstLang, "")

              case Some(PdfHeaderFooterCellConfig.Template(values, visibleOpt, cssOpt)) =>
                cellElem.addAttribute("inherited-has-direct", "true")
                cellElem.addAttribute("inherited-kind",       "template")
                populateTemplateFields(
                  cellElem         = cellElem,
                  translationsElem = inhTranslationsElem,
                  values           = values,
                  visibleOpt       = visibleOpt,
                  cssOpt           = cssOpt,
                  firstLang        = firstLang,
                  prefix           = "inherited-"
                )
              case Some(PdfHeaderFooterCellConfig.Inherit) =>
                // Already filtered out above
            }
          }
        }
      }

      val inhParamsElem = editorRoot.addElement("inherited-params")
      for (p <- inheritedConfig.parameters)
        appendParamElem(inhParamsElem, p)

      val paramsElem = editorRoot.addElement("params")
      for (p <- localConfig.parameters)
        appendParamElem(paramsElem, p)

      val templatesElem = editorRoot.addElement("templates")
      val paramTemplate = templatesElem.addElement("param")
      paramTemplate.addAttribute("name",              "")
      paramTemplate.addAttribute("type",              "formula")
      paramTemplate.addAttribute("format",            "decimal")
      paramTemplate.addAttribute("control-mode",      "name")
      paramTemplate.addAttribute("control-name",      "")
      paramTemplate.addAttribute("control-css-class", "")
      paramTemplate.addAttribute("expr",              "")
      paramTemplate.addAttribute("url",               "")

      appendTranslationElem(templatesElem, firstLang, "")

      doc
    }

    def populateTemplateFields(
      cellElem        : dom.Element,
      translationsElem: dom.Element,
      values          : Map[String, String],
      visibleOpt      : Option[String],
      cssOpt          : Option[String],
      firstLang       : String,
      prefix          : String
    ): Unit = {
      val isSingle = values.isEmpty || (values.size == 1 && values.contains("_"))
      if (isSingle) {
        val singleVal = values.getOrElse("_", "")
        cellElem.addAttribute(s"${prefix}lang-mode", "single")
        cellElem.addAttribute(s"${prefix}single",    singleVal)
        appendTranslationElem(translationsElem, firstLang, singleVal)
      } else {
        val fallbackSingle = values.get("_").orElse(values.values.headOption).getOrElse("")
        cellElem.addAttribute(s"${prefix}lang-mode", "localized")
        cellElem.addAttribute(s"${prefix}single",    fallbackSingle)
        val orderedEntries = values.toList.sortBy { case (k, _) => (if (k == "_") 1 else 0, k) }
        for ((lang, text) <- orderedEntries)
          appendTranslationElem(translationsElem, lang, text)
      }

      val trimmedVis = visibleOpt.flatMap(_.trimAllToOpt).getOrElse("")
      cellElem.addAttribute(s"${prefix}visible-mode", if (trimmedVis.nonEmpty) "formula" else "always")
      cellElem.addAttribute(s"${prefix}visible",      trimmedVis)
      cellElem.addAttribute(s"${prefix}css",          cssOpt.flatMap(_.trimAllToOpt).getOrElse(""))
    }

    def appendTranslationElem(parent: dom.Element, lang: String, text: String): dom.Element = {
      val tr = parent.addElement("translation")
      tr.addAttribute("lang", lang)
      tr.setText(text)
      tr
    }

    def appendParamElem(parent: dom.Element, param: Param): dom.Element = {
      val el = parent.addElement("param")
      el.addAttribute("name", param.name)
      param match {
        case Param.ControlValueParam(_, controlNameOpt, controlCssClassOpt) =>
          el.addAttribute("type",              "control-value")
          el.addAttribute("format",            "decimal")
          el.addAttribute("control-mode",      if (controlCssClassOpt.isDefined && controlNameOpt.isEmpty) "css" else "name")
          el.addAttribute("control-name",      controlNameOpt.getOrElse(""))
          el.addAttribute("control-css-class", controlCssClassOpt.getOrElse(""))
          el.addAttribute("expr",              "")
          el.addAttribute("url",               "")
        case Param.ExpressionParam(_, expr) =>
          el.addAttribute("type",              "formula")
          el.addAttribute("format",            "decimal")
          el.addAttribute("control-mode",      "name")
          el.addAttribute("control-name",      "")
          el.addAttribute("control-css-class", "")
          el.addAttribute("expr",              expr)
          el.addAttribute("url",               "")
        case Param.PageNumberParam(_, formatOpt) =>
          el.addAttribute("type",              "page-number")
          el.addAttribute("format",            formatOpt.map(PdfConfig20231.counterFormatToString).getOrElse("decimal"))
          el.addAttribute("control-mode",      "name")
          el.addAttribute("control-name",      "")
          el.addAttribute("control-css-class", "")
          el.addAttribute("expr",              "")
          el.addAttribute("url",               "")
        case Param.PageCountParam(_, formatOpt) =>
          el.addAttribute("type",              "page-count")
          el.addAttribute("format",            formatOpt.map(PdfConfig20231.counterFormatToString).getOrElse("decimal"))
          el.addAttribute("control-mode",      "name")
          el.addAttribute("control-name",      "")
          el.addAttribute("control-css-class", "")
          el.addAttribute("expr",              "")
          el.addAttribute("url",               "")
        case Param.FormTitleParam(_) =>
          el.addAttribute("type",              "form-title")
          el.addAttribute("format",            "decimal")
          el.addAttribute("control-mode",      "name")
          el.addAttribute("control-name",      "")
          el.addAttribute("control-css-class", "")
          el.addAttribute("expr",              "")
          el.addAttribute("url",               "")
        case Param.ImageParam(_, urlOpt) =>
          el.addAttribute("type",              "image")
          el.addAttribute("format",            "decimal")
          el.addAttribute("control-mode",      "name")
          el.addAttribute("control-name",      "")
          el.addAttribute("control-css-class", "")
          el.addAttribute("expr",              "")
          el.addAttribute("url",               urlOpt.getOrElse(""))
        case other =>
          val linkType = other match {
            case Param.LinkToEditPageParam   (_) => "link-to-edit-page"
            case Param.LinkToViewPageParam   (_) => "link-to-view-page"
            case Param.LinkToNewPageParam    (_) => "link-to-new-page"
            case Param.LinkToSummaryPageParam(_) => "link-to-summary-page"
            case Param.LinkToHomePageParam   (_) => "link-to-home-page"
            case Param.LinkToFormsPageParam  (_) => "link-to-forms-page"
            case Param.LinkToAdminPageParam  (_) => "link-to-admin-page"
            case Param.LinkToPdfParam        (_) => "link-to-pdf"
            case _                               => "form-title"
          }
          el.addAttribute("type",              linkType)
          el.addAttribute("format",            "decimal")
          el.addAttribute("control-mode",      "name")
          el.addAttribute("control-name",      "")
          el.addAttribute("control-css-class", "")
          el.addAttribute("expr",              "")
          el.addAttribute("url",               "")
      }
      el
    }

    def serializeEditorNodeToJson(editorEl: NodeInfo): String = {
      // 1. Serialize pages in canonical `HeaderFooterPageType.AllValues` order
      val pageFields = List.newBuilder[(String, Json)]

      for (pt <- HeaderFooterPageType.AllValues) {
        val ptName    = PdfConfig20231.pageTypeToString(pt)
        val pageElOpt = (editorEl / "pages" / "page").find(_.attValue("type") == ptName)
        val bandFields = List.newBuilder[(String, Json)]

        for {
          pageEl <- pageElOpt.toList
          bt     <- HeaderFooterType.AllValues
        } {
          val btName    = PdfConfig20231.headerFooterTypeToString(bt)
          val bandElOpt = (pageEl / "band").find(_.attValue("type") == btName)
          val cellFields = List.newBuilder[(String, Json)]

          for {
            bandEl <- bandElOpt.toList
            pos    <- HeaderFooterPosition.AllValues
          } {
            val posName   = PdfConfig20231.positionToString(pos)
            val cellElOpt = (bandEl / "cell").find(_.attValue("pos") == posName)
            for {
              cellEl   <- cellElOpt
              cellJson <- serializeCellNodeToJson(cellEl)
            } {
              cellFields += posName -> cellJson
            }
          }

          val builtCells = cellFields.result()
          if (builtCells.nonEmpty)
            bandFields += btName -> Json.fromJsonObject(JsonObject.fromIterable(builtCells))
        }

        val builtBands = bandFields.result()
        if (builtBands.nonEmpty)
          pageFields += ptName -> Json.fromJsonObject(JsonObject.fromIterable(builtBands))
      }

      // 2. Serialize parameters (preserving blank/duplicate sentinels so host validation blocks invalid saves)
      val paramElems = (editorEl / "params" / "param").toList
      val rawNames   = paramElems.map(_.attValue("name").trimAllToEmpty)
      val hasBlankOrDuplicateNames =
        rawNames.exists(_.isEmpty) || rawNames.distinct.size != rawNames.size

      val rawParamFields =
        paramElems.map { pEl =>
          val pName = pEl.attValue("name").trimAllToEmpty
          pName -> serializeParamNodeToJson(pEl)
        }

      val finalParamFields =
        if (hasBlankOrDuplicateNames && ! rawNames.exists(_.isEmpty))
          rawParamFields :+ ("" -> Json.obj("type" -> Json.fromString("form-title")))
        else
          rawParamFields

      Json.obj(
        "pages"      -> Json.fromJsonObject(JsonObject.fromIterable(pageFields.result())),
        "parameters" -> Json.fromJsonObject(JsonObject.fromIterable(finalParamFields))
      ).spaces2
    }

    def serializeCellNodeToJson(cellEl: NodeInfo): Option[Json] =
      cellEl.attValue("mode").trimAllToEmpty match {
        case "" | "inherit" =>
          None
        case "none" =>
          Some(Json.fromString("none"))
        case "template" =>
          val langMode = cellEl.attValue("lang-mode").trimAllToEmpty
          val valuesJson =
            if (langMode == "localized") {
              val trElems  = (cellEl / "translations" / "translation").toList
              val rawLangs = trElems.map(_.attValue("lang").trimAllToEmpty)
              val hasBlankOrDupLang =
                trElems.isEmpty || rawLangs.exists(_.isEmpty) || rawLangs.distinct.size != rawLangs.size
              val trFields = trElems.map { trEl =>
                trEl.attValue("lang").trimAllToEmpty -> Json.fromString(trEl.stringValue)
              }
              val finalTrFields =
                if (hasBlankOrDupLang && ! rawLangs.exists(_.isEmpty))
                  trFields :+ ("" -> Json.fromString(""))
                else
                  trFields
              Json.fromJsonObject(JsonObject.fromIterable(finalTrFields))
            } else {
              Json.obj("_" -> Json.fromString(cellEl.attValue("single")))
            }

          val fields = List.newBuilder[(String, Json)]
          fields += "values" -> valuesJson

          if (cellEl.attValue("visible-mode") == "formula") {
            // Preserve even blank when `formula` mode is selected -> wait: blank visible formula should fail validation if user chose formula mode!
            val rawVis = cellEl.attValue("visible").trimAllToEmpty
            fields += "visible" -> Json.fromString(if (rawVis.isEmpty) "(" else rawVis)
          }

          val rawCss = cellEl.attValue("css").trimAllToEmpty
          if (rawCss.nonEmpty)
            fields += "css" -> Json.fromString(rawCss)

          Some(Json.fromJsonObject(JsonObject.fromIterable(fields.result())))
        case _ =>
          None
      }

    def serializeParamNodeToJson(pEl: NodeInfo): Json = {
      val pType = pEl.attValue("type").trimAllToEmpty
      pType match {
        case "control-value" =>
          val controlMode = pEl.attValue("control-mode").trimAllToEmpty
          if (controlMode == "css") {
            Json.obj(
              "type"              -> Json.fromString("control-value"),
              "control-css-class" -> Json.fromString(pEl.attValue("control-css-class").trimAllToEmpty)
            )
          } else {
            Json.obj(
              "type"         -> Json.fromString("control-value"),
              "control-name" -> Json.fromString(pEl.attValue("control-name").trimAllToEmpty)
            )
          }
        case "formula" =>
          Json.obj(
            "type"  -> Json.fromString("formula"),
            "value" -> Json.fromString(pEl.attValue("expr").trimAllToEmpty)
          )
        case "page-number" | "page-count" =>
          val fmt = pEl.attValue("format").trimAllToOpt.getOrElse("decimal")
          Json.obj(
            "type"   -> Json.fromString(pType),
            "format" -> Json.fromString(fmt)
          )
        case "image" =>
          val urlOpt = pEl.attValue("url").trimAllToOpt
          val fields = List.newBuilder[(String, Json)]
          fields += "type" -> Json.fromString("image")
          urlOpt.foreach(u => fields += "url" -> Json.fromString(u))
          Json.fromJsonObject(JsonObject.fromIterable(fields.result()))
        case other =>
          Json.obj("type" -> Json.fromString(if (other.nonEmpty) other else "form-title"))
      }
    }

    def referencedParamsInCell(cellEl: NodeInfo): List[String] = {
      val texts =
        if (cellEl.attValue("lang-mode") == "localized")
          (cellEl / "translations" / "translation").map(_.stringValue).toList
        else
          List(cellEl.attValue("single"))

      texts.flatMap(t => PlaceholderRegex.findAllMatchIn(t).map(_.group(1))).distinct
    }

    def effectiveReferencedParamsForCell(cellEl: NodeInfo, editorEl: NodeInfo): List[String] = {
      val mode = cellEl.attValue("mode").trimAllToEmpty
      mode match {
        case "template" =>
          referencedParamsInCell(cellEl)
        case "none" =>
          Nil
        case _ =>
          if (cellEl.attValue("inherited-has-direct") == "true") {
            if (cellEl.attValue("inherited-kind") == "template") {
              val inhTexts =
                if (cellEl.attValue("inherited-lang-mode") == "localized")
                  (cellEl / "inherited-translations" / "translation").map(_.stringValue).toList
                else
                  List(cellEl.attValue("inherited-single"))
              inhTexts.flatMap(t => PlaceholderRegex.findAllMatchIn(t).map(_.group(1))).distinct
            } else {
              Nil
            }
          } else {
            val ptName  = cellEl.parentUnsafe.parentUnsafe.attValue("type")
            val btName  = cellEl.parentUnsafe.attValue("type")
            val posName = cellEl.attValue("pos")
            if (ptName == "all") {
              Nil
            } else {
              val fallbackPageType =
                if (ptName == "first") {
                  val oddCellOpt =
                    (editorEl / "pages" / "page")
                      .find(_.attValue("type") == "odd")
                      .flatMap(p => (p / "band").find(_.attValue("type") == btName))
                      .flatMap(b => (b / "cell").find(_.attValue("pos") == posName))
                  if (oddCellOpt.exists(c => c.attValue("mode") != "inherit" || c.attValue("inherited-has-direct") == "true"))
                    "odd"
                  else
                    "all"
                } else {
                  "all"
                }

              (editorEl / "pages" / "page")
                .find(_.attValue("type") == fallbackPageType)
                .flatMap(p => (p / "band").find(_.attValue("type") == btName))
                .flatMap(b => (b / "cell").find(_.attValue("pos") == posName))
                .map(effectiveReferencedParamsForCell(_, editorEl))
                .getOrElse(Nil)
            }
          }
      }
    }
  }
}
