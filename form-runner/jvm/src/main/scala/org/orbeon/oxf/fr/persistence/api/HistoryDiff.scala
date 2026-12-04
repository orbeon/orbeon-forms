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
import org.orbeon.oxf.fr.*
import org.orbeon.oxf.fr.FormRunner.findControlByName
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
import org.orbeon.oxf.xml.XMLReceiverSupport.*
import org.orbeon.oxf.xml.{SaxonUtils, XMLReceiver}
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.SimplePath.*

import java.time.Instant
import scala.annotation.tailrec
import scala.util.{Failure, Success, Try}


object HistoryDiff {

  val IncludeDiffsParam   = "include-diffs"
  val LanguageParam       = "lang"
  val TruncationSizeParam = "truncation-size"

  case class FormDefinition(
    formDefinition  : NodeInfo,
    metadataRootElem: NodeInfo,
    resourceRootElem: NodeInfo,
    selectedLang    : String,
    formOps         : FormDefinitionWithSectionTemplatesOps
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

    def isHTML(target: DiffBindTarget): Boolean = {
      val effectiveCtxOpt =
        target.sectionNameOpt match {
          case Some(sectionName) => formOps.sectionScopesByName.get(sectionName).map(_.xblCtx)
          case None              => Some(formOps.topLevelCtx)
        }
      effectiveCtxOpt.exists { implicit ctx =>
        FormRunner.hasHTMLMediatype(
          findControlByName(target.name).toList.flatMap(FormRunner.findControlOrSeparateLabelElem)
        )
      }
    }
  }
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
              Success(
                FormDefinition(
                  formDefinition   = formDefinition,
                  metadataRootElem = metadataRootElem,
                  resourceRootElem = resourceRootElem,
                  selectedLang     = selectedLang,
                  formOps          = formOps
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
      else               formDataDiffs      (olderDataMigrated,            newerDataMigrated,            formDefinition.formOps)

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

  private def formDataDiffs(
    olderData: MigratedDataWithStage,
    newerData: MigratedDataWithStage,
    formOps  : FormDefinitionWithSectionTemplatesOps
  ): Option[Diffs] = {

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
      )

    val stageDiffOpt =
      if (olderData.stageOpt != newerData.stageOpt)
        Some(StageDiff(from = olderData.stageOpt.getOrElse(""), to = newerData.stageOpt.getOrElse("")))
      else
        None

    if (formDiffs.isEmpty && stageDiffOpt.isEmpty) None
    else FormDataDiffs(formDiffs, stageDiffOpt).some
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

            // Determine difference type, as well as specific attributes and sub-elements
            val (diffType, atts, subElems) =
              formDiff match {
                case ValueChanged    (_, from, to) => ("value-changed"    , Nil                            , List("from" -> truncate(from), "to" -> truncate(to)))
                case IterationAdded  (_, count)    => ("iteration-added"  , List("count" -> count.toString), Nil)
                case IterationRemoved(_, count)    => ("iteration-removed", List("count" -> count.toString), Nil)
                case ElementAdded    (_)           => ("element-added"    , Nil                            , Nil)
                case ElementRemoved  (_)           => ("element-removed"  , Nil                            , Nil)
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

              subElems.foreach { case (localName, text) =>
                element(localName, text = text)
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
