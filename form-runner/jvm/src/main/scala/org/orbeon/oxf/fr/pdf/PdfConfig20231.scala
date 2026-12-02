/**
 * Copyright (C) 2023 Orbeon, Inc.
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

import io.circe.*
import io.circe.syntax.EncoderOps
import org.orbeon.oxf.fr.pdf.definitions20231.*
import org.orbeon.oxf.fr.ui.ScalaToXml
import org.orbeon.oxf.fr.AppForm
import org.orbeon.oxf.properties.{Property, PropertySet}
import org.orbeon.oxf.util.CoreCrossPlatformSupport
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.action.XFormsAPI.inScopeContainingDocumentOpt
import org.orbeon.saxon.om.{DocumentInfo, NodeInfo}
import org.orbeon.xml.NamespaceMapping

import java.util.concurrent.ConcurrentHashMap


object PdfConfig20231 extends ScalaToXml {

  import Private.*

  val HeaderFooterUserPropertyName   : String = "oxf.fr.detail.pdf.header-footer"
  val HeaderFooterDefaultPropertyName: String = "oxf.fr.detail.pdf.header-footer.default"

  val EmptyConfig: FormRunnerPdfConfigRoot = FormRunnerPdfConfigRoot(Map.empty, Nil)

  type MyState = FormRunnerPdfConfigRoot

  def headerFooterTypeToString(t: HeaderFooterType): String = t match {
    case HeaderFooterType.Header => "header"
    case HeaderFooterType.Footer => "footer"
  }

  def stringToHeaderFooterTypeOpt(s: String): Option[HeaderFooterType] = s match {
    case "header" => Some(HeaderFooterType.Header)
    case "footer" => Some(HeaderFooterType.Footer)
    case _        => None
  }

  def pageTypeToString(pt: HeaderFooterPageType): String = pt match {
    case HeaderFooterPageType.All   => "all"
    case HeaderFooterPageType.Even  => "even"
    case HeaderFooterPageType.Odd   => "odd"
    case HeaderFooterPageType.First => "first"
  }

  def stringToPageTypeOpt(s: String): Option[HeaderFooterPageType] = s match {
    case "all"   => Some(HeaderFooterPageType.All)
    case "even"  => Some(HeaderFooterPageType.Even)
    case "odd"   => Some(HeaderFooterPageType.Odd)
    case "first" => Some(HeaderFooterPageType.First)
    case _       => None
  }

  def positionToString(pos: HeaderFooterPosition): String = pos match {
    case HeaderFooterPosition.Left   => "left"
    case HeaderFooterPosition.Center => "center"
    case HeaderFooterPosition.Right  => "right"
  }

  def stringToPositionOpt(s: String): Option[HeaderFooterPosition] = s match {
    case "left"   => Some(HeaderFooterPosition.Left)
    case "center" => Some(HeaderFooterPosition.Center)
    case "right"  => Some(HeaderFooterPosition.Right)
    case _        => None
  }

  def counterFormatToString(f: CounterFormat): String = f match {
    case CounterFormat.Decimal            => "decimal"
    case CounterFormat.DecimalLeadingZero => "decimal-leading-zero"
    case CounterFormat.LowerRoman         => "lower-roman"
    case CounterFormat.UpperRoman         => "upper-roman"
    case CounterFormat.LowerGreek         => "lower-greek"
    case CounterFormat.LowerAlpha         => "lower-alpha"
    case CounterFormat.UpperAlpha         => "upper-alpha"
  }

  def stringToCounterFormatOpt(s: String): Option[CounterFormat] = s match {
    case "decimal"              => Some(CounterFormat.Decimal)
    case "decimal-leading-zero" => Some(CounterFormat.DecimalLeadingZero)
    case "lower-roman"          => Some(CounterFormat.LowerRoman)
    case "upper-roman"          => Some(CounterFormat.UpperRoman)
    case "lower-greek"          => Some(CounterFormat.LowerGreek)
    case "lower-alpha"          => Some(CounterFormat.LowerAlpha)
    case "upper-alpha"          => Some(CounterFormat.UpperAlpha)
    case _                      => None
  }

  // We use `auto` for what we can, and custom encoders/decoders for the rest
  import io.circe.generic.auto.*

  implicit val headerFooterTypeEncoder: KeyEncoder[HeaderFooterType] = headerFooterTypeToString(_)
  implicit val fooKeyDecoder          : KeyDecoder[HeaderFooterType] = stringToHeaderFooterTypeOpt(_)

  implicit val headerFooterPageTypeEncoder: KeyEncoder[HeaderFooterPageType] = pageTypeToString(_)
  implicit val headerFooterPageTypeDecoder: KeyDecoder[HeaderFooterPageType] = stringToPageTypeOpt(_)

  implicit val headerFooterPositionEncoder: KeyEncoder[HeaderFooterPosition] = positionToString(_)
  implicit val headerFooterPositionDecoder: KeyDecoder[HeaderFooterPosition] = stringToPositionOpt(_)

  implicit val counterFormatEncoder: Encoder[CounterFormat] = f => Json.fromString(counterFormatToString(f))

  implicit val counterFormatDecoder: Decoder[CounterFormat] = (c: HCursor) =>
    c.value.asString match {
      case None    => Right(CounterFormat.Decimal)
      case Some(s) =>
        stringToCounterFormatOpt(s).toRight(DecodingFailure(s"Invalid counter format: `Some($s)`", Nil))
    }

  implicit val pdfHeaderFooterCellConfigEncoder: Encoder[PdfHeaderFooterCellConfig] = {
    case PdfHeaderFooterCellConfig.None                      => Json.fromString("none")
    case PdfHeaderFooterCellConfig.Inherit                   => Json.fromString("inherit")
    case PdfHeaderFooterCellConfig.Template(values, visible, css) =>
      Json.fromFields(
                         ("values" -> values.asJson)             ::
        visible.map(v => "visible" -> Json.fromString(v)).toList :::
        css.map    (v => "css"     -> Json.fromString(v)).toList :::
        Nil
      )
  }

  implicit val pdfHeaderFooterCellConfigDecoder: Decoder[PdfHeaderFooterCellConfig] = (c: HCursor) =>
    c.value.asString.map {
      case "none"    => Right(PdfHeaderFooterCellConfig.None)
      case "inherit" => Right(PdfHeaderFooterCellConfig.Inherit)
      case other     => Left(DecodingFailure(s"Invalid PDF header/footer cell config: `$other`", Nil))
    } getOrElse {
      for {
        values  <- c.get[Map[String, String]]("values")
        visible <- c.getOrElse[Option[String]]("visible")(None)
        css     <- c.getOrElse[Option[String]]("css")(None)
      } yield
        PdfHeaderFooterCellConfig.Template(values, visible, css)
    }

  implicit val paramEncoder: Encoder[List[Param]] = list =>
    Json.fromFields(list.map {
      case Param.ControlValueParam(name, controlNameOpt, controlCssClassOpt) =>
        name ->
          Json.obj(
            (
                                    ("type"              -> Json.fromString("control-value")) ::
              controlNameOpt.map    ("control-name"      -> _.asJson).toList                  :::
              controlCssClassOpt.map("control-css-class" -> _.asJson).toList
            )*
          )
      case Param.ExpressionParam(name, expr) =>
        name ->
          Json.obj(
            "type"         -> Json.fromString("formula"),
            "value"        -> expr.asJson
          )
      case Param.PageNumberParam(name, format) =>
        name ->
          Json.obj(
            "type"         -> Json.fromString("page-number"),
            "format"       -> format.asJson
          )
      case Param.PageCountParam(name, format) =>
        name ->
          Json.obj(
            "type"         -> Json.fromString("page-count"),
            "format"       -> format.asJson
          )
      case Param.FormTitleParam(name) =>
        name ->
          Json.obj(
            "type"         -> Json.fromString("form-title")
          )
      case Param.ImageParam(name, url) =>
        name ->
          Json.obj(
            "type"         -> Json.fromString("image"),
            "url"          -> url.asJson
          )
      case Param.LinkToEditPageParam   (name) => name -> Json.obj("type" -> Json.fromString("link-to-edit-page"))
      case Param.LinkToViewPageParam   (name) => name -> Json.obj("type" -> Json.fromString("link-to-view-page"))
      case Param.LinkToNewPageParam    (name) => name -> Json.obj("type" -> Json.fromString("link-to-new-page"))
      case Param.LinkToSummaryPageParam(name) => name -> Json.obj("type" -> Json.fromString("link-to-summary-page"))
      case Param.LinkToHomePageParam   (name) => name -> Json.obj("type" -> Json.fromString("link-to-home-page"))
      case Param.LinkToFormsPageParam  (name) => name -> Json.obj("type" -> Json.fromString("link-to-forms-page"))
      case Param.LinkToAdminPageParam  (name) => name -> Json.obj("type" -> Json.fromString("link-to-admin-page"))
      case Param.LinkToPdfParam        (name) => name -> Json.obj("type" -> Json.fromString("link-to-pdf"))
    })

  implicit val paramDecoder: Decoder[List[Param]] = (c: HCursor) =>
    c.as[Map[String, Json]].flatMap(m => foldEitherList(m.toList.map(decodeParamEntry)))

  val encoder: Encoder[MyState] = implicitly
  val decoder: Decoder[MyState] = implicitly

  // Called from XSLT and XForms
  //@XPathFunction
  def getHeaderFooterConfigXml(app: String, form: String): DocumentInfo =
    getHeaderFooterConfigXml(app, form, metadataElemOrNull = null, propertyProfileOrNull = null)

  //@XPathFunction
  def getHeaderFooterConfigXml(
    app                  : String,
    form                 : String,
    metadataElemOrNull   : NodeInfo,
    propertyProfileOrNull: String
  ): DocumentInfo = {
    val effProfileOpt =
      Option(propertyProfileOrNull)
        .flatMap(_.trimAllToOpt)
        .orElse(inScopeContainingDocumentOpt.flatMap(_.staticState.propertyProfileOpt))

    val propertySet     = CoreCrossPlatformSupport.properties
    val metadataOpt     = Option(metadataElemOrNull).flatMap(PdfHeaderFooterXML.parseFromMetadataWithNs)
    val matchingProps   = collectMatchingProperties(app, form, effProfileOpt, propertySet)

    if (matchingProps.isEmpty && metadataOpt.isEmpty) {
      null
    } else if (metadataOpt.isEmpty && matchingProps.nonEmpty) {
      // Cache compiled DocumentInfo on the highest-precedence matched Property so it automatically
      // invalidates whenever PropertySet reloads
      val leafProp = matchingProps.last
      val (_, _, xmlCache) = decodeAndAssociateProperty(leafProp)
      val cacheKey = (AppForm(app, form), effProfileOpt)
      Option(xmlCache.get(cacheKey)) match {
        case Some(cachedXml) =>
          cachedXml
        case None =>
          val (mergedState, mergedNs) = foldDecodedProperties(matchingProps)
          val compiledXml             = fullXmlToSimplifiedXml(stateToFullXml(mergedState), namespaceMapping = mergedNs)
          xmlCache.put(cacheKey, compiledXml)
          compiledXml
      }
    } else {
      val (propState, propNs) =
        if (matchingProps.nonEmpty) foldDecodedProperties(matchingProps)
        else (EmptyConfig, NamespaceMapping.EmptyMapping)

      val (finalState, finalNs) =
        metadataOpt match {
          case Some((metaState, metaNs)) =>
            (merge(propState, metaState), NamespaceMapping.merge(propNs, metaNs))
          case None =>
            (propState, propNs)
        }

      fullXmlToSimplifiedXml(stateToFullXml(finalState), namespaceMapping = finalNs)
    }
  }

  def resolvePropertyChainConfig(
    app               : String,
    form              : String,
    propertyProfileOpt: Option[String],
    propertySet       : PropertySet = CoreCrossPlatformSupport.properties
  ): Option[(MyState, NamespaceMapping)] = {
    val props = collectMatchingProperties(app, form, propertyProfileOpt, propertySet)
    props.nonEmpty option foldDecodedProperties(props)
  }

  // Cell configurations of the new config override those of the base config. The `Inherit` value can be used to
  // explicitly inherit a value from the base config. The `None` value can be used to explicitly make a cell blank.
  def merge(superConfig: MyState, subConfig: MyState): MyState = {

    val pageTypes =
      HeaderFooterPageType.AllValues flatMap { headerFooterPageType =>

        val headerOrFooters =
          HeaderFooterType.AllValues flatMap { headerFooterType =>

            val cells =
              HeaderFooterPosition.AllValues flatMap { headerFooterPosition =>
                val superValue = superConfig.pages.get(headerFooterPageType).flatMap(_.get(headerFooterType)).flatMap(_.get(headerFooterPosition))
                val subValue   = subConfig  .pages.get(headerFooterPageType).flatMap(_.get(headerFooterType)).flatMap(_.get(headerFooterPosition))

                (
                  if (subValue.contains(PdfHeaderFooterCellConfig.Inherit))
                    superValue
                  else
                    subValue.orElse(superValue)
                ).map(headerFooterPosition ->)
              }

            cells.nonEmpty option (headerFooterType -> cells.toMap)
          }

        headerOrFooters.nonEmpty option (headerFooterPageType -> headerOrFooters.toMap)
      }

    // Parameters are overridden by name when redefined in `subConfig`
    val subParamNames = subConfig.parameters.map(_.name).toSet
    val mergedParams  = superConfig.parameters.filterNot(p => subParamNames(p.name)) ++ subConfig.parameters

    FormRunnerPdfConfigRoot(pageTypes.toMap, mergedParams)
  }

  private object Private {

    type CachedXmlMap = ConcurrentHashMap[(AppForm, Option[String]), DocumentInfo]
    type CachedConfig = (MyState, NamespaceMapping, CachedXmlMap)

    def decodeParamEntry(nameWithJson: (String, Json)): Either[DecodingFailure, Param] = nameWithJson match {
      case (name, json) =>
        json.asObject match {
          case Some(obj) =>
            obj("type").flatMap(_.asString) match {
              case Some("control-value") =>
                obj("control-name").map(_.asString) match {
                  case Some(Some(controlName)) => Right(Param.ControlValueParam(name, Some(controlName), None))
                  case _                       =>
                    obj("control-css-class").map(_.asString) match {
                      case Some(Some(controlCssClass)) => Right(Param.ControlValueParam(name, None, Some(controlCssClass)))
                      case _                           => Left(DecodingFailure(s"Missing `control-name` or `control-css-class` for `control-value` param `$name`", Nil))
                    }
                }
              case Some("formula") =>
                obj("value").map(_.asString) match {
                  case Some(Some(expr)) => Right(Param.ExpressionParam(name, expr))
                  case _                => Left(DecodingFailure(s"Missing `value` for `formula` param `$name`", Nil))
                }
              case Some("page-number") =>
                obj("format").map(_.as[Option[CounterFormat]]) match {
                  case Some(Right(format)) => Right(Param.PageNumberParam(name, format))
                  case Some(Left(err))     => Left(err)
                  case None                => Right(Param.PageNumberParam(name, None))
                }
              case Some("page-count") =>
                obj("format").map(_.as[Option[CounterFormat]]) match {
                  case Some(Right(format)) => Right(Param.PageCountParam(name, format))
                  case Some(Left(err))     => Left(err)
                  case None                => Right(Param.PageCountParam(name, None))
                }
              case Some("form-title") =>
                Right(Param.FormTitleParam(name))
              case Some("image") =>
                obj("url").map(_.as[Option[String]]) match {
                  case Some(Right(url)) => Right(Param.ImageParam(name, url))
                  case Some(Left(err))  => Left(err)
                  case None             => Right(Param.ImageParam(name, None))
                }
              case Some("link-to-edit-page")    => Right(Param.LinkToEditPageParam   (name))
              case Some("link-to-view-page")    => Right(Param.LinkToViewPageParam   (name))
              case Some("link-to-new-page")     => Right(Param.LinkToNewPageParam    (name))
              case Some("link-to-summary-page") => Right(Param.LinkToSummaryPageParam(name))
              case Some("link-to-home-page")    => Right(Param.LinkToHomePageParam   (name))
              case Some("link-to-forms-page")   => Right(Param.LinkToFormsPageParam  (name))
              case Some("link-to-admin-page")   => Right(Param.LinkToAdminPageParam  (name))
              case Some("link-to-pdf")          => Right(Param.LinkToPdfParam        (name))
              case Some(other) =>
                Left(DecodingFailure(s"Invalid param type: `$other`", Nil))
              case None =>
                Left(DecodingFailure(s"Missing `type` for param `$name`", Nil))
            }
          case None =>
            Left(DecodingFailure(s"Invalid param `$name`", Nil))
        }
    }

    def foldEitherList[A, B](x: List[Either[A, B]]): Either[A, List[B]] =
      x.foldRight[Either[A, List[B]]](Right(Nil)) {
        case (Right(b), Right(bs)) => Right(b :: bs)
        case (Left(a), _)          => Left(a)
        case (_, Left(a))          => Left(a)
      }

    def decodeAndAssociateProperty(p: Property): CachedConfig =
      p.associatedValue { _ =>
        (
          decode(p.stringValue).get, // can throw if invalid JSON
          p.namespaceMapping,
          new ConcurrentHashMap[(AppForm, Option[String]), DocumentInfo]()
        )
      }

    def exactPropertyOpt(
      propertySet: PropertySet,
      baseName   : String,
      app        : String,
      form       : String,
      profileOpt : Option[String]
    ): Option[Property] = {
      val fullName = s"$baseName.$app.$form"
      propertySet.getPropertyOpt(fullName, profileOpt).filter { p =>
        p.name == fullName && (
          profileOpt match {
            case None       => p.profiles.isEmpty
            case Some(prof) => p.profiles.contains(prof)
          }
        ) && p.stringValue.nonAllBlank
      }
    }

    def specificityScopesFor(app: String, form: String): List[(String, String)] = {
      val effApp  = app.trimAllToOpt.getOrElse("*")
      val effForm = form.trimAllToOpt.getOrElse("*")
      val scopes  = List.newBuilder[(String, String)]
      scopes += (("*"   , "*"    ))
      if (effForm != "*")
        scopes += (("*", effForm))
      if (effApp != "*")
        scopes += ((effApp, "*"))
      if (effApp != "*" && effForm != "*")
        scopes += ((effApp, effForm))
      scopes.result()
    }

    def collectChainForBaseName(
      baseName   : String,
      scopes     : List[(String, String)],
      profileOpt : Option[String],
      propertySet: PropertySet
    ): List[Property] = {
      val profileSteps: List[Option[String]] =
        profileOpt match {
          case Some(prof) => List(None, Some(prof))
          case None       => List(None)
        }
      for {
        (a, f) <- scopes
        pStep  <- profileSteps
        prop   <- exactPropertyOpt(propertySet, baseName, a, f, pStep)
      } yield prop
    }

    def collectMatchingProperties(
      app        : String,
      form       : String,
      profileOpt : Option[String],
      propertySet: PropertySet
    ): List[Property] = {
      val scopes       = specificityScopesFor(app, form)
      val defaultProps = collectChainForBaseName(HeaderFooterDefaultPropertyName, scopes, profileOpt, propertySet)
      val userProps    = collectChainForBaseName(HeaderFooterUserPropertyName,    scopes, profileOpt, propertySet)
      defaultProps ++ userProps
    }

    def foldDecodedProperties(props: List[Property]): (MyState, NamespaceMapping) = {
      val decoded = props.map { p =>
        val (state, ns, _) = decodeAndAssociateProperty(p)
        (state, ns)
      }
      decoded.reduceLeft[(MyState, NamespaceMapping)] { case ((accState, accNs), (nextState, nextNs)) =>
        (merge(accState, nextState), NamespaceMapping.merge(accNs, nextNs))
      }
    }
  }
}
