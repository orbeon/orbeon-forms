/**
 * Copyright (C) 2025 Orbeon, Inc.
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
package org.orbeon.oxf.fr.persistence.api

import cats.implicits.catsSyntaxOptionId
import org.orbeon.dom.QName
import org.orbeon.oxf.fr.*
import org.orbeon.oxf.fr.FormRunner.{findBindByName, findControlByName}
import org.orbeon.oxf.fr.FormRunnerParams.AppFormVersion
import org.orbeon.oxf.fr.SimpleDataMigration.{FormDiff, diffSimilarXmlData}
import org.orbeon.oxf.fr.datamigration.MigrationSupport
import org.orbeon.oxf.fr.importexport.FormDefinitionWithSectionTemplatesOps
import org.orbeon.oxf.fr.persistence.relational.StageHeader
import org.orbeon.oxf.http.{HttpStatusCode, StatusCode}
import org.orbeon.oxf.util.CoreUtils.BooleanOps
import org.orbeon.oxf.util.StaticXPath.DocumentNodeInfoType
import org.orbeon.oxf.util.{ContentTypes, CoreCrossPlatformSupportTrait, IndentedLogger, StaticXPath, StringUtils}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.function.xxforms.XXFormsResourceSupport
import org.orbeon.oxf.xforms.xbl.BindingIndex.DatatypeMatch
import org.orbeon.oxf.xforms.xbl.{AbstractBinding, BindingDescriptor, BindingIndex, BindingLoader, GlobalBindingIndex, IndexableBinding}
import org.orbeon.oxf.xml.XMLReceiverSupport.*
import org.orbeon.oxf.xml.{SaxonUtils, TransformerUtils, XMLConstants, XMLReceiver}
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.XFormsNames
import org.xml.sax.helpers.AttributesImpl

import java.time.Instant
import scala.annotation.tailrec
import scala.collection.mutable
import scala.util.{Failure, Success, Try}


object HistoryDiff {

  import Private.*

  val IncludeDiffsParam                 = "include-diffs"
  val LanguageParam                     = "lang"
  val TruncationSizeParam               = "truncation-size"
  val ShowEncryptedValuesPropertyPrefix = "oxf.fr.revision-history.show-encrypted-values"

  case class FormDefinition(
    formDefinition     : NodeInfo,
    metadataRootElem   : NodeInfo,
    resourceRootElem   : NodeInfo,
    selectedLang       : String,
    formOps            : FormDefinitionWithSectionTemplatesOps,
    showEncryptedValues: Boolean                   = false,
    findBindingDatatype: NodeInfo => Option[QName] = _ => None
  ) {
    private lazy val sectionResourceRootElemsByName: Map[String, NodeInfo] =
      formOps.sectionScopesByName.flatMap { case (sectionName, scope) =>
        scope.xblCtx.resourcesRootElemOpt
          .flatMap { xblResourcesRootElem =>
            XXFormsResourceSupport.findResourceElementForLang(xblResourcesRootElem, selectedLang)
              .orElse((xblResourcesRootElem / "resource").headOption)
          }
          .map(sectionName -> _)
      }

    private lazy val inlineXblIndex: BindingIndex[IndexableBinding] = {
      val inlineXblElems =
        formOps.topLevelCtx.formDefinitionRootElem
          .firstChildOpt(XMLNames.XHHeadTest)
          .toList
          .flatMap(_ / XMLNames.XBLXBLTest)
          .map(TransformerUtils.tinyTreeToOrbeonDom(_).getRootElement)
      if (inlineXblElems.isEmpty)
        GlobalBindingIndex.Empty
      else
        BindingLoader.extractAndIndexFromElements(GlobalBindingIndex.Empty, inlineXblElems)._1
    }

    private var loaderInitialized = false
    private var loaderStateOpt: Option[(BindingIndex[IndexableBinding], Set[String])] = None
    private val hideDiffValuesCache = mutable.HashMap.empty[DiffBindTarget, Boolean]

    private def effectiveCtxOpt(target: DiffBindTarget): Option[InDocFormRunnerDocContext] =
      target.sectionNameOpt match {
        case Some(sectionName) => formOps.sectionScopesByName.get(sectionName).map(_.xblCtx)
        case None              => Some(formOps.topLevelCtx)
      }

    def labelOpt(target: DiffBindTarget): Option[String] = {
      val effectiveResourceRootOpt =
        target.sectionNameOpt match {
          case Some(sectionName) => sectionResourceRootElemsByName.get(sectionName)
          case None              => Some(resourceRootElem)
        }
      effectiveResourceRootOpt
        .toList
        .flatMap(_ / target.name / "label")
        .headOption
        .map(_.stringValue)
    }

    def isHTML(target: DiffBindTarget): Boolean =
      effectiveCtxOpt(target).exists { implicit ctx =>
        FormRunner.hasHTMLMediatype(
          findControlByName(target.name).toList.flatMap(FormRunner.findControlOrSeparateLabelElem)
        )
      }

    def hideDiffValues(target: DiffBindTarget)(implicit indentedLogger: IndentedLogger): Boolean =
      hideDiffValuesCache.getOrElseUpdate(target, computeHideDiffValues(target))

    private def computeHideDiffValues(target: DiffBindTarget)(implicit indentedLogger: IndentedLogger): Boolean =
      effectiveCtxOpt(target).exists { implicit ctx =>
        val controlOpt = findControlByName(target.name)
        val bindOpt    = findBindByName(target.name)

        def isBinaryBindType: Boolean =
          bindOpt.exists { bindElem =>
            bindElem.attValueOpt("type")
              .flatMap(t => Try(bindElem.resolveQName(t)).toOption)
              .exists(BinaryDatatypeQNames)
          }

        controlOpt match {
          case Some(controlElem) =>
            controlElem.attValueOpt(XMLNames.FRRevisionHistoryValuesQName) match {
              case Some("false") => true
              case Some("true")  => false
              case _ =>
                HideValuesControlQNames(controlElem.qName) ||
                  FormRunner.hasAnyClassPredicate(FormRunner.StandardCassNames)(controlElem) ||
                  (! showEncryptedValues && isEncryptedControl(controlElem)) ||
                  isBinaryBindType ||
                  findXblBinding(controlElem).exists(
                    _.bindingElement.attributeValueOpt(XMLNames.FRRevisionHistoryValuesQName).contains("false")
                  )
            }
          case None =>
            isBinaryBindType
        }
      }

    private def findXblBinding(
      controlElem   : NodeInfo
    )(implicit
      indentedLogger: IndentedLogger
    ): Option[AbstractBinding] = {
      val qName = controlElem.qName
      val atts  = BindingDescriptor.getAtts(controlElem)

      val fromInlineOpt =
        BindingDescriptor
          .findMostSpecificBinding(qName, DatatypeMatch.Exclude, atts)(inlineXblIndex)
          .collect { case (b: AbstractBinding, _) => b }

      fromInlineOpt.orElse {
        if (! loaderInitialized) {
          loaderInitialized = true
          loaderStateOpt =
            Try {
              val (idx, checkedPaths, _) =
                BindingLoader.getUpToDateLibraryAndBaseline(GlobalBindingIndex.currentIndex, checkUpToDate = true)
              (idx, checkedPaths)
            }.toOption
        }
        loaderStateOpt.flatMap { case (idx, checkedPaths) =>
          Try {
            val saxAtts = new AttributesImpl
            for (att <- controlElem /@ @*)
              saxAtts.addAttribute(att.namespaceURI, att.localname, att.name, "CDATA", att.stringValue)
            val (newIdx, newCheckedPaths, bindingOpt) =
              BindingLoader.findMostSpecificBinding(
                checkedPaths = Some(checkedPaths),
                uri          = controlElem.namespaceURI,
                localname    = controlElem.localname,
                atts         = saxAtts
              )(idx, indentedLogger)
            loaderStateOpt = Some((newIdx, newCheckedPaths))
            bindingOpt.collect { case b: AbstractBinding => b }
          }.toOption.flatten
        }
      }
    }

    def isValueHTML(target: DiffBindTarget): Boolean =
      effectiveCtxOpt(target).exists { implicit ctx =>
        val controls = findControlByName(target.name).toList
        FormRunner.hasHTMLMediatype(controls) ||
          FormRunner.findBindByName(target.name).exists { bind =>
            FormRunner.findDatatype(bind).exists(isHtmlFragmentQName) ||
              (bind / XFormsNames.XFORMS_TYPE_QNAME).exists { typeElem =>
                typeElem.stringValue.trimAllToOpt.map(typeElem.resolveQName).exists(isHtmlFragmentQName)
              }
          } ||
          controls.exists(findBindingDatatype(_).exists(isHtmlFragmentQName))
      }
  }

  private def isHtmlFragmentQName(qName: QName): Boolean =
    qName.namespace.uri == XFormsNames.XFORMS_NAMESPACE_URI && qName.localName == "HTMLFragment"
  case class MigratedDataWithStage(rootElem: NodeInfo, stageOpt: Option[String])

  case class HttpStatusCodeWithDescription(code: Int, error: String) extends HttpStatusCode

  def formDefinition(
    appFormVersion          : AppFormVersion,
    requestedLangOpt        : Option[String]
  )(implicit
    indentedLogger          : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Try[FormDefinition] =
    PersistenceApi.readPublishedFormDefinition(
      appName  = appFormVersion._1.app,
      formName = appFormVersion._1.form,
      version  = FormDefinitionVersion.Specific(appFormVersion._2)
    ).flatMap { case ((_, formDefinition), _) =>

      val formOps           = new FormDefinitionWithSectionTemplatesOps(formDefinition)
      val ctx               = formOps.topLevelCtx
      val metadataRootElem  = ctx.metadataRootElem
      val resourcesRootElem = ctx.resourcesRootElem
      val availableLangs    = (resourcesRootElem / "resource" /@ "lang").map(_.getStringValue).toList
      val selectedLangOpt   = FormRunner.selectLangUseDefault(appFormVersion._1.some, requestedLangOpt, availableLangs)

      selectedLangOpt match {
        case Some(selectedLang) =>
          XXFormsResourceSupport.findResourceElementForLang(resourcesRootElem, selectedLang) match {
            case Some(resourceRootElem) =>
              val showEncryptedValues =
                coreCrossPlatformSupport.properties.getBoolean(
                  s"$ShowEncryptedValuesPropertyPrefix.${appFormVersion._1.app}.${appFormVersion._1.form}",
                  default = false
                )

              lazy val bindingIndex: BindingIndex[IndexableBinding] =
                BindingLoader
                  .getUpToDateLibraryAndBaseline(GlobalBindingIndex.currentIndex, checkUpToDate = true)
                  ._1

              def findBindingDatatype(controlElem: NodeInfo): Option[QName] =
                BindingDescriptor.findMostSpecificBinding(
                  qName         = QName(controlElem.localname, "", controlElem.namespaceURI),
                  datatypeMatch = DatatypeMatch.Exclude,
                  atts          = BindingDescriptor.getAtts(controlElem)
                )(bindingIndex).flatMap(_._1.datatypeOpt)

              Success(
                FormDefinition(
                  formDefinition      = formDefinition,
                  metadataRootElem    = metadataRootElem,
                  resourceRootElem    = resourceRootElem,
                  selectedLang        = selectedLang,
                  formOps             = formOps,
                  showEncryptedValues = showEncryptedValues,
                  findBindingDatatype = findBindingDatatype
                )
              )

            case None =>
              Failure(
                HttpStatusCodeWithDescription(
                  StatusCode.NotFound,
                  s"Missing resources element for lang `$selectedLang`"
                )
              )
          }

        case None =>
          Failure(
            HttpStatusCodeWithDescription(
              StatusCode.NotFound,
              s"No language found for app `${appFormVersion._1.app}` and form `${appFormVersion._1.form}`"
            )
          )
      }
    }

  def formDiffs(
    appFormVersion          : AppFormVersion,
    documentId              : String,
    modifiedTimes           : List[Instant],
    formDefinition          : FormDefinition
  )(implicit
    indentedLogger          : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Try[Map[(Instant, Instant), Option[Diffs]]] = {

    def readFormData(lastModifiedTime: Instant): Try[(DocumentNodeInfoType, Option[String])] =
      PersistenceApi.readFormData(
        appFormVersion      = appFormVersion,
        documentId          = documentId,
        lastModifiedTime    = lastModifiedTime.some,
        isInternalAdminUser = false
      ).map { case ((headers, data), _) =>
        val stageOpt = headers.collectFirst {
          case (k, v) if k.equalsIgnoreCase(StageHeader.HeaderName) => v
        }.flatMap(_.headOption).flatMap(_.trimAllToOpt)

        (data, stageOpt)
      }

    def dataMigratedToEdge(data: DocumentNodeInfoType): Try[DocumentNodeInfoType] = Try {
      MigrationSupport.dataMigratedToEdge(
        appForm              = appFormVersion._1,
        data                 = data,
        metadataOpt          = formDefinition.metadataRootElem.some,
        srcDataFormatVersion = DataFormatVersion.V400
      )
    }

    val isFormBuilder = appFormVersion._1 == AppForm.FormBuilder

    def dataMigratedIfNeeded(data: DocumentNodeInfoType): Try[DocumentNodeInfoType] =
      if (isFormBuilder) Success(data) else dataMigratedToEdge(data)

    // Read and migrate the form data for a single modified time
    def readMigratedFormData(modifiedTime: Instant): Try[MigratedDataWithStage] =
      for {
        (formData, stageOpt) <- readFormData(modifiedTime)
        migratedFormData     <- dataMigratedIfNeeded(formData)
      } yield MigratedDataWithStage(migratedFormData.rootElement, stageOpt)

    def computeDiffs(olderDataMigrated: MigratedDataWithStage, newerDataMigrated: MigratedDataWithStage): Option[Diffs] =
      if (isFormBuilder) formDefinitionDiffs(olderDataMigrated.rootElem, newerDataMigrated.rootElem)
      else               formDataDiffs      (olderDataMigrated,            newerDataMigrated,            formDefinition)

    val sortedModifiedTimes = modifiedTimes.sorted

    // #7306: compare all consecutive pairs of form data using a sliding window, so we don't load all form data
    // into memory at the same time
    @tailrec
    def loop(
      olderModifiedTime: Instant,
      olderDataMigrated: MigratedDataWithStage,
      remaining        : List[Instant],
      acc              : List[((Instant, Instant), Option[Diffs])]
    ): Try[List[((Instant, Instant), Option[Diffs])]] =
      remaining match {
        case Nil =>
          Success(acc.reverse)
        case newerModifiedTime :: tail =>
          readMigratedFormData(newerModifiedTime) match {
            case Failure(t) =>
              Failure(t)
            case Success(newerDataMigrated) =>
              val diffsOpt = computeDiffs(olderDataMigrated, newerDataMigrated)
              loop(newerModifiedTime, newerDataMigrated, tail, ((olderModifiedTime, newerModifiedTime) -> diffsOpt) :: acc)
          }
      }

    sortedModifiedTimes match {
      case firstModifiedTime :: rest =>
        readMigratedFormData(firstModifiedTime)
          .flatMap(firstDataMigrated => loop(firstModifiedTime, firstDataMigrated, rest, Nil))
          .map(_.toMap)
      case Nil =>
        Success(Map.empty)
    }
  }

  def formDiffs(
    appFormVersion          : AppFormVersion,
    documentId              : String,
    olderModifiedTime       : Instant,
    newerModifiedTime       : Instant,
    formDefinition          : FormDefinition
  )(implicit
    indentedLogger          : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Try[Option[Diffs]] =
    formDiffs(
      appFormVersion = appFormVersion,
      documentId     = documentId,
      modifiedTimes  = List(olderModifiedTime, newerModifiedTime),
      formDefinition = formDefinition
    ).map(_.head._2)

  private def formDefinitionDiffs(d1: NodeInfo, d2: NodeInfo): Option[Diffs] = {

    val same =
      SaxonUtils.deepCompare(
        StaticXPath.GlobalConfiguration,
        Iterator(d1),
        Iterator(d2),
        excludeWhitespaceTextNodes = false
      )

    // At the moment, we just compute if there's a difference or not
    if (same) None else Some(OtherDiffs)
  }

  private[api] def formDataDiffs(
    olderData     : MigratedDataWithStage,
    newerData     : MigratedDataWithStage,
    formDefinition: FormDefinition
  )(implicit
    indentedLogger: IndentedLogger
  ): Option[Diffs] = {

    val formOps = formDefinition.formOps

    val formDiffs =
      diffSimilarXmlData(
        srcDocRootElem    = olderData.rootElem,
        dstDocRootElem    = newerData.rootElem,
        isElementReadonly = _ => false,
        formOps           = formOps
      )(
        mapBind           = scopedBind =>
          formOps.bindNameOpt(scopedBind).map { name =>
            DiffBindTarget(
              name           = name,
              sectionNameOpt = scopedBind.sectionOpt.map(_.sectionName)
            )
          }
      ).map {
        case FormDiff.ValueChanged(targetOpt, _, _) if targetOpt.exists(formDefinition.hideDiffValues) =>
          FormDiff.ValueChangedWithoutValues(targetOpt)
        case other =>
          other
      }

    val stageDiffOpt =
      if (olderData.stageOpt != newerData.stageOpt)
        Some(StageDiff(from = olderData.stageOpt.getOrElse(""), to = newerData.stageOpt.getOrElse("")))
      else
        None

    if (formDiffs.isEmpty && stageDiffOpt.isEmpty) None
    else FormDataDiffs(formDiffs, stageDiffOpt).some
  }

  private object Private {

    val EncryptClassName = "fr-encrypt"

    val HideValuesControlQNames: Set[QName] = Set(
      XFormsNames.XFORMS_SECRET_QNAME,
      XFormsNames.XFORMS_UPLOAD_QNAME
    )

    val BinaryDatatypeQNames: Set[QName] = Set(
      XMLConstants.XS_BASE64BINARY_QNAME,
      XFormsNames.XFORMS_BASE64BINARY_QNAME,
      QName("hexBinary", XMLConstants.XSD_NAMESPACE),
      QName("hexBinary", XFormsNames.XFORMS_NAMESPACE)
    )

    def isEncryptedControl(controlElem: NodeInfo): Boolean =
      (controlElem / XMLNames.FREncryptTest).nonEmpty || controlElem.attClasses(EncryptClassName)
  }
}

case class DiffBindTarget(
  name          : String,
  sectionNameOpt: Option[String] = None
)

case class StageDiff(from: String, to: String)

sealed trait Diffs
case class  FormDataDiffs(
  formDiffs   : List[FormDiff[Option[DiffBindTarget]]],
  stageDiffOpt: Option[StageDiff] = None
) extends Diffs
case object OtherDiffs extends Diffs

object Diffs {

  def serializeToSAX(
    diffsOpt            : Option[Diffs],
    olderModifiedTime   : Instant,
    newerModifiedTimeOpt: Option[Instant],
    formDefinition      : HistoryDiff.FormDefinition,
    truncationSizeOpt   : Option[Int]
  )(implicit
    receiver            : XMLReceiver
  ): Unit = {

    // TODO: in some cases, we truncate the part of the string which contains the difference(s); there are probably
    //  better ways to shorten the strings, e.g. around the differences, but it would be more difficult to implement
    def truncate(s: String) = truncationSizeOpt.map(StringUtils.truncateWithEllipsis(s, _, 1)).getOrElse(s)

    withElement(
      "diffs",
      atts =
        List(
          "older-modified-time" -> olderModifiedTime.toString
        ) :::
          newerModifiedTimeOpt.toList.map { newerModifiedTime =>
            "newer-modified-time" -> newerModifiedTime.toString
          }
    ) {
      diffsOpt match {
        case Some(FormDataDiffs(formDiffs, stageDiffOpt)) =>

          stageDiffOpt.foreach { stageDiff =>
            withElement("diff", atts = List("type" -> "workflow-stage-changed")) {
              element("from", text = truncate(stageDiff.from))
              element("to",   text = truncate(stageDiff.to))
            }
          }

          formDiffs.distinct.foreach { formDiff =>
            import FormDiff.*

            val isValueHTML = formDiff.bind.exists(formDefinition.isValueHTML)

            def prepareValue(value: String): (String, List[(String, String)]) =
              truncationSizeOpt match {
                case Some(truncationSize) =>
                  val text =
                    if (isValueHTML) FormRunner.removeHtmlTags(value).trimAllToEmpty
                    else             value
                  (StringUtils.truncateWithEllipsis(text, truncationSize, 1), Nil)
                case None =>
                  (value, isValueHTML.list("mediatype" -> ContentTypes.HtmlContentType))
              }

            // Determine difference type, as well as specific attributes and sub-elements
            val (diffType, atts, subElems) =
              formDiff match {
                case ValueChanged             (_, from, to) => ("value-changed"    , Nil                            , List("from" -> prepareValue(from), "to" -> prepareValue(to)))
                case ValueChangedWithoutValues(_)           => ("value-changed"    , Nil                            , Nil)
                case IterationAdded           (_, count)    => ("iteration-added"  , List("count" -> count.toString), Nil)
                case IterationRemoved         (_, count)    => ("iteration-removed", List("count" -> count.toString), Nil)
                case ElementAdded             (_)           => ("element-added"    , Nil                            , Nil)
                case ElementRemoved           (_)           => ("element-removed"  , Nil                            , Nil)
              }

            val targetAtts =
              formDiff.bind.toList.flatMap { target =>
                ("name" -> target.name) :: target.sectionNameOpt.map("section-name" -> _).toList
              }

            withElement("diff", atts = ("type" -> diffType) :: targetAtts ::: atts) {
              for {
                target <- formDiff.bind
                label  <- formDefinition.labelOpt(target)
              } {
                element("label", text = label, atts = formDefinition.isHTML(target).list("mediatype" -> ContentTypes.HtmlContentType))
              }

              subElems.foreach { case (localName, (text, elemAtts)) =>
                element(localName, text = text, atts = elemAtts)
              }
            }
          }

        case Some(OtherDiffs) =>
          element("diff", atts = List("type" -> "other"))

        case None =>
      }
    }
  }
}
