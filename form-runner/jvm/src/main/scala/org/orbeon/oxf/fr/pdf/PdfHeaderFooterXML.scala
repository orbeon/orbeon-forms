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

import org.orbeon.dom
import org.orbeon.dom.saxon.DocumentWrapper
import org.orbeon.oxf.fr.pdf.definitions20231.*
import org.orbeon.oxf.util.StaticXPath
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xml.XMLConstants
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xml.NamespaceMapping

import scala.util.Try


object PdfHeaderFooterXML {

  import Private.*

  val RootElemName: String = "pdf-header-footer"

  //@XPathFunction
  def metadataXmlToJson(pdfHeaderFooterElemOrNull: NodeInfo): String =
    Option(pdfHeaderFooterElemOrNull)
      .flatMap(parseMetadataElem)
      .map(PdfConfig20231.configToJsonStringIndented)
      .getOrElse("")

  //@XPathFunction
  def jsonToMetadataXml(jsonString: String): NodeInfo =
    Option(jsonString)
      .flatMap(_.trimAllToOpt)
      .flatMap(s => PdfConfig20231.decode(s).toOption)
      .flatMap(serializeToDomElem)
      .map { elem =>
        val doc = dom.Document(elem)
        new DocumentWrapper(doc, null, StaticXPath.GlobalConfiguration).rootElement
      }
      .orNull

  def parseFromMetadataWithNs(metadataOrElem: NodeInfo): Option[(FormRunnerPdfConfigRoot, NamespaceMapping)] = {
    val targetOpt =
      if (metadataOrElem.localname == RootElemName)
        Some(metadataOrElem)
      else
        (metadataOrElem / RootElemName).headOption

    targetOpt.flatMap { elem =>
      parseMetadataElem(elem).map { state =>
        (state, NamespaceMapping(elem.namespaceMappings.toMap))
      }
    }
  }

  def parseMetadataElem(pdfHeaderFooterElem: NodeInfo): Option[FormRunnerPdfConfigRoot] =
    Try {
      val pagesMap =
        (for {
          pagesElem  <- (pdfHeaderFooterElem / PagesElemName).toList
          pageElem   <- (pagesElem / *).toList
          pageType   <- PdfConfig20231.stringToPageTypeOpt(pageElem.localname)
          bandsMap   =  (for {
            bandElem <- (pageElem / *).toList
            bandType <- PdfConfig20231.stringToHeaderFooterTypeOpt(bandElem.localname)
            cellsMap =  (for {
              cellElem <- (bandElem / *).toList
              pos      <- PdfConfig20231.stringToPositionOpt(cellElem.localname)
              cellCfg  <- parseCellElem(cellElem)
            } yield pos -> cellCfg).toMap
            if cellsMap.nonEmpty
          } yield bandType -> cellsMap).toMap
          if bandsMap.nonEmpty
        } yield pageType -> bandsMap).toMap

      val paramsList =
        for {
          paramsElem <- (pdfHeaderFooterElem / ParametersElemName).toList
          paramElem  <- (paramsElem / ParamElemName).toList
          param      <- parseParamElem(paramElem)
        } yield param

      FormRunnerPdfConfigRoot(pagesMap, paramsList)
    }.toOption

  def serializeToDomElem(config: FormRunnerPdfConfigRoot): Option[dom.Element] = {
    val rootElem  = dom.Element(RootElemName)
    val pagesElem = dom.Element(PagesElemName)

    for {
      pageType  <- HeaderFooterPageType.AllValues
      bandsMap  <- config.pages.get(pageType)
    } {
      val pageElem = dom.Element(PdfConfig20231.pageTypeToString(pageType))
      for {
        bandType <- HeaderFooterType.AllValues
        cellsMap <- bandsMap.get(bandType)
      } {
        val bandElem = dom.Element(PdfConfig20231.headerFooterTypeToString(bandType))
        for {
          pos     <- HeaderFooterPosition.AllValues
          cellCfg <- cellsMap.get(pos)
          cellEl  <- serializeCellElem(pos, cellCfg)
        } {
          bandElem.add(cellEl)
        }
        if (bandElem.elements.nonEmpty)
          pageElem.add(bandElem)
      }
      if (pageElem.elements.nonEmpty)
        pagesElem.add(pageElem)
    }

    if (pagesElem.elements.nonEmpty)
      rootElem.add(pagesElem)

    if (config.parameters.nonEmpty) {
      val paramsElem = dom.Element(ParametersElemName)
      for (p <- config.parameters)
        paramsElem.add(serializeParamElem(p))
      rootElem.add(paramsElem)
    }

    Some(rootElem)
  }

  private object Private {

    val PagesElemName      = "pages"
    val ParametersElemName = "parameters"
    val ParamElemName      = "param"
    val ValueElemName      = "value"
    val TypeAttr           = "type"
    val NameAttr           = "name"
    val VisibleAttr        = "visible"
    val CssAttr            = "css"
    val ControlNameAttr    = "control-name"
    val ControlCssAttr     = "control-css-class"
    val FormatAttr         = "format"
    val UrlAttr            = "url"
    val ExprValueAttr      = "value"

    def parseCellElem(cellElem: NodeInfo): Option[PdfHeaderFooterCellConfig] =
      cellElem.attValueOpt(TypeAttr).map(_.trimAllToEmpty) match {
        case Some("none")    => Some(PdfHeaderFooterCellConfig.None)
        case Some("inherit") => Some(PdfHeaderFooterCellConfig.Inherit)
        case Some(other) if other.nonEmpty && other != "template" =>
          None
        case _ =>
          val valueElems = (cellElem / ValueElemName).toList
          val valuesMap  =
            valueElems.map { vEl =>
              val rawLang =
                vEl.attValueOpt(XMLConstants.XML_LANG_QNAME)
                  .orElse(vEl.attValueOpt("lang"))
                  .flatMap(_.trimAllToOpt)
              val langKey = rawLang match {
                case None | Some("_") | Some("*") => "_"
                case Some(l)                      => l
              }
              langKey -> vEl.stringValue
            }.toMap

          val visibleOpt = cellElem.attValueOpt(VisibleAttr).flatMap(_.trimAllToOpt)
          val cssOpt     = cellElem.attValueOpt(CssAttr).flatMap(_.trimAllToOpt)
          Some(PdfHeaderFooterCellConfig.Template(valuesMap, visibleOpt, cssOpt))
      }

    def serializeCellElem(pos: HeaderFooterPosition, cfg: PdfHeaderFooterCellConfig): Option[dom.Element] =
      cfg match {
        case PdfHeaderFooterCellConfig.Inherit =>
          None
        case PdfHeaderFooterCellConfig.None =>
          val el = dom.Element(PdfConfig20231.positionToString(pos))
          el.addAttribute(TypeAttr, "none")
          Some(el)
        case PdfHeaderFooterCellConfig.Template(values, visibleOpt, cssOpt) =>
          val el = dom.Element(PdfConfig20231.positionToString(pos))
          if (values.isEmpty)
            el.addAttribute(TypeAttr, "template")
          visibleOpt.flatMap(_.trimAllToOpt).foreach(el.addAttribute(VisibleAttr, _))
          cssOpt.flatMap(_.trimAllToOpt).foreach(el.addAttribute(CssAttr, _))
          for ((lang, text) <- values.toList.sortBy(kv => (if (kv._1 == "_") 0 else 1, kv._1))) {
            val vEl = dom.Element(ValueElemName)
            if (lang != "_")
              vEl.addAttribute(XMLConstants.XML_LANG_QNAME, lang)
            vEl.setText(text)
            el.add(vEl)
          }
          Some(el)
      }

    def parseParamElem(paramElem: NodeInfo): Option[Param] =
      for {
        name  <- paramElem.attValueOpt(NameAttr).flatMap(_.trimAllToOpt)
        pType <- paramElem.attValueOpt(TypeAttr).flatMap(_.trimAllToOpt)
        param <- pType match {
          case "control-value" =>
            paramElem.attValueOpt(ControlNameAttr).flatMap(_.trimAllToOpt) match {
              case Some(cn) => Some(Param.ControlValueParam(name, Some(cn), None))
              case None     =>
                paramElem.attValueOpt(ControlCssAttr).flatMap(_.trimAllToOpt).map { cc =>
                  Param.ControlValueParam(name, None, Some(cc))
                }
            }
          case "formula" =>
            val exprOpt =
              paramElem.attValueOpt(ExprValueAttr).flatMap(_.trimAllToOpt)
                .orElse(paramElem.stringValue.trimAllToOpt)
            exprOpt.map(Param.ExpressionParam(name, _))
          case "page-number" =>
            val fmtOpt = paramElem.attValueOpt(FormatAttr).flatMap(_.trimAllToOpt) match {
              case None    => Some(None)
              case Some(f) => PdfConfig20231.stringToCounterFormatOpt(f).map(Some.apply)
            }
            fmtOpt.map(Param.PageNumberParam(name, _))
          case "page-count" =>
            val fmtOpt = paramElem.attValueOpt(FormatAttr).flatMap(_.trimAllToOpt) match {
              case None    => Some(None)
              case Some(f) => PdfConfig20231.stringToCounterFormatOpt(f).map(Some.apply)
            }
            fmtOpt.map(Param.PageCountParam(name, _))
          case "form-title" =>
            Some(Param.FormTitleParam(name))
          case "image" =>
            Some(Param.ImageParam(name, paramElem.attValueOpt(UrlAttr).flatMap(_.trimAllToOpt)))
          case "link-to-edit-page"    => Some(Param.LinkToEditPageParam   (name))
          case "link-to-view-page"    => Some(Param.LinkToViewPageParam   (name))
          case "link-to-new-page"     => Some(Param.LinkToNewPageParam    (name))
          case "link-to-summary-page" => Some(Param.LinkToSummaryPageParam(name))
          case "link-to-home-page"    => Some(Param.LinkToHomePageParam   (name))
          case "link-to-forms-page"   => Some(Param.LinkToFormsPageParam  (name))
          case "link-to-admin-page"   => Some(Param.LinkToAdminPageParam  (name))
          case "link-to-pdf"          => Some(Param.LinkToPdfParam        (name))
          case _                      => None
        }
      } yield param

    def serializeParamElem(p: Param): dom.Element = {
      val el = dom.Element(ParamElemName)
      el.addAttribute(NameAttr, p.name)
      p match {
        case Param.ControlValueParam(_, controlNameOpt, controlCssClassOpt) =>
          el.addAttribute(TypeAttr, "control-value")
          controlNameOpt.foreach(el.addAttribute(ControlNameAttr, _))
          controlCssClassOpt.foreach(el.addAttribute(ControlCssAttr, _))
        case Param.ExpressionParam(_, expr) =>
          el.addAttribute(TypeAttr, "formula")
          el.addAttribute(ExprValueAttr, expr)
        case Param.PageNumberParam(_, formatOpt) =>
          el.addAttribute(TypeAttr, "page-number")
          formatOpt.foreach(f => el.addAttribute(FormatAttr, PdfConfig20231.counterFormatToString(f)))
        case Param.PageCountParam(_, formatOpt) =>
          el.addAttribute(TypeAttr, "page-count")
          formatOpt.foreach(f => el.addAttribute(FormatAttr, PdfConfig20231.counterFormatToString(f)))
        case Param.FormTitleParam(_) =>
          el.addAttribute(TypeAttr, "form-title")
        case Param.ImageParam(_, urlOpt) =>
          el.addAttribute(TypeAttr, "image")
          urlOpt.foreach(el.addAttribute(UrlAttr, _))
        case Param.LinkToEditPageParam   (_) => el.addAttribute(TypeAttr, "link-to-edit-page")
        case Param.LinkToViewPageParam   (_) => el.addAttribute(TypeAttr, "link-to-view-page")
        case Param.LinkToNewPageParam    (_) => el.addAttribute(TypeAttr, "link-to-new-page")
        case Param.LinkToSummaryPageParam(_) => el.addAttribute(TypeAttr, "link-to-summary-page")
        case Param.LinkToHomePageParam   (_) => el.addAttribute(TypeAttr, "link-to-home-page")
        case Param.LinkToFormsPageParam  (_) => el.addAttribute(TypeAttr, "link-to-forms-page")
        case Param.LinkToAdminPageParam  (_) => el.addAttribute(TypeAttr, "link-to-admin-page")
        case Param.LinkToPdfParam        (_) => el.addAttribute(TypeAttr, "link-to-pdf")
      }
      el
    }
  }
}
