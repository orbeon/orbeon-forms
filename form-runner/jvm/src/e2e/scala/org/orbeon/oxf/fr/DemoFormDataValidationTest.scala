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

import org.apache.commons.io.FilenameUtils
import org.orbeon.connection.StreamedContent
import org.orbeon.oxf.fr.FormRunnerCommon.frc
import org.orbeon.oxf.http.{Headers, HttpMethod, StatusCode}
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport, TestHttpClient}
import org.orbeon.oxf.util.ContentTypes
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.XFormsContainingDocument
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.action.actions.XXFormsUpdateValidityAction
import org.orbeon.oxf.xforms.control.{XFormsControl, XFormsValueControl}
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.oxf.xforms.model.InstanceData
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xbl.ErrorSummary
import org.orbeon.xforms.XFormsId
import org.orbeon.xforms.analysis.model.ValidationLevel
import org.scalatest.funspec.AnyFunSpecLike

import java.io.File
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*


class DemoFormDataValidationTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  import Private.*

  describe("Demo form data validation") {

    it("must validate all demo form data under data/orbeon/fr") {
      val frDataDir = findDemoFrDataDir()
      val entries   = collectDemoDataEntries(frDataDir)
      assert(entries.nonEmpty, s"Expected demo form data entries under ${frDataDir.getPath}")

      val formsWithData = entries.map(e => (e.app, e.form)).toSet
      val appsToSqlite  = (entries.map(_.app).toSet + "_").toList.sorted
      val overrides     = appsToSqlite.map(app => s"oxf.fr.persistence.provider.$app.*.*" -> ("string", "sqlite"))

      withTempSQLite { _ =>
        DynamicTestPropertyProvider.withOverrides(overrides*) {
          importDemoFilesIntoPersistence(frDataDir.toPath, formsWithData)

          val results = entries.map(validateDemoDataEntry)
          val failed  = results.flatMap(_.failureMessage)
          val warned  = results.flatMap(_.warningSummary)

          if (warned.nonEmpty)
            info(s"Demo form data with warnings/infos (${warned.size}):\n" + warned.mkString("\n"))

          assert(
            failed.isEmpty,
            s"${failed.size} of ${entries.size} demo form data files failed validation:\n\n" +
              failed.mkString("\n\n")
          )
        }
      }
    }
  }

  private object Private {

    case class DemoDataEntry(
      app       : String,
      form      : String,
      documentId: String,
      dataFile  : File
    )

    case class ValidationOutcome(
      entry         : DemoDataEntry,
      failureMessage: Option[String],
      warningSummary: Option[String]
    )

    def findDemoFrDataDir(): File =
      List(
        new File("data/orbeon/fr"),
        new File("../data/orbeon/fr"),
        new File("../../data/orbeon/fr")
      ).find(_.isDirectory).getOrElse(fail("Could not find `data/orbeon/fr` directory"))

    def collectDemoDataEntries(frDataDir: File): List[DemoDataEntry] =
      for {
        appDir   <- listSubdirs(frDataDir)
        app      =  appDir.getName
        formDir  <- listSubdirs(appDir)
        form     =  formDir.getName
        if ! (app == "orbeon" && form == "builder")
        dataDir  =  new File(formDir, "data")
        if dataDir.isDirectory
        docDir   <- listSubdirs(dataDir)
        dataFile =  new File(docDir, "data.xml")
        if dataFile.isFile
      } yield
        DemoDataEntry(
          app        = app,
          form       = form,
          documentId = docDir.getName,
          dataFile   = dataFile
        )

    def listSubdirs(dir: File): List[File] =
      Option(dir.listFiles).toList.flatten.filter(_.isDirectory).sortBy(_.getName)

    def isIgnoredFile(path: Path): Boolean = {
      val name      = path.getFileName.toString
      val baseName  = FilenameUtils.getBaseName(name)
      val extension = FilenameUtils.getExtension(name)
      name == ".DS_Store" || baseName.contains("copy") || extension.endsWith("~")
    }

    def importDemoFilesIntoPersistence(frDataPath: Path, formsWithData: Set[(String, String)]): Unit = {
      val filesToImport =
        Files.walk(frDataPath).iterator().asScala
          .filter(Files.isRegularFile(_))
          .filterNot(isIgnoredFile)
          .filter { file =>
            val rel = frDataPath.relativize(file)
            if (rel.getNameCount >= 4) {
              val app  = rel.getName(0).toString
              val form = rel.getName(1).toString
              val kind = rel.getName(2).toString
              (form == "library" && kind == "form") || formsWithData.contains((app, form))
            } else {
              false
            }
          }
          .toList
          .sortBy { file =>
            val rel          = frDataPath.relativize(file)
            val kind         = rel.getName(2).toString
            val isData       = kind == "data"
            val fileName     = file.getFileName.toString
            val isAttachment = fileName != FormRunnerPersistence.FormXhtml && fileName != "data.xml"
            (isData, file.getParent.toString, isAttachment, fileName)
          }

      filesToImport.foreach { file =>
        val relPath = frDataPath.relativize(file).toString.replace(File.separatorChar, '/')
        val url     = FormRunnerPersistence.CRUDBasePath + "/" + relPath
        val ext     = FilenameUtils.getExtension(file.getFileName.toString).toLowerCase
        val mediaType = ext match {
          case "jpg" | "jpeg"  => "image/jpeg"
          case "png"           => "image/png"
          case "webp"          => "image/webp"
          case "xml" | "xhtml" => ContentTypes.XmlContentType
          case _               => ContentTypes.OctetStreamContentType
        }

        val content = StreamedContent.fromBytes(Files.readAllBytes(file), Some(mediaType))
        val (_, response, _, _) =
          TestHttpClient.connect(
            url     = url,
            method  = HttpMethod.PUT,
            headers = Map(
              Headers.ContentType                 -> List(mediaType),
              Version.OrbeonFormDefinitionVersion -> List("1")
            ),
            content = Some(content)
          )
        try {
          assert(
            StatusCode.isSuccessCode(response.statusCode),
            s"Failed to import `$relPath` into temp SQLite persistence: HTTP ${response.statusCode}"
          )
        } finally {
          response.disconnect()
        }
      }
    }

    def validateDemoDataEntry(entry: DemoDataEntry): ValidationOutcome = {
      val (processorService, docOpt, _, response) =
        runFormRunnerReturnAll(
          app        = entry.app,
          form       = entry.form,
          mode       = "edit",
          documentId = Some(entry.documentId)
        )

      try {
        if (! StatusCode.isSuccessCode(response.statusCode)) {
          ValidationOutcome(
            entry          = entry,
            failureMessage = Some(s"${entry.app}/${entry.form}/data/${entry.documentId}: HTTP ${response.statusCode} when opening in edit mode"),
            warningSummary = None
          )
        } else {
          docOpt match {
            case None =>
              ValidationOutcome(
                entry          = entry,
                failureMessage = Some(s"${entry.app}/${entry.form}/data/${entry.documentId}: no XFormsContainingDocument created"),
                warningSummary = None
              )
            case Some(doc) =>
              withTestExternalContext { _ =>
                withFormRunnerDocument(processorService, doc) {
                  runValidationAndCollect(entry, doc)
                }
              }
          }
        }
      } finally {
        response.disconnect()
      }
    }

    def runValidationAndCollect(entry: DemoDataEntry, doc: XFormsContainingDocument): ValidationOutcome = {
      frc.formInstance.model.doRebuildRecalculateRevalidateIfNeeded()
      doc.synchronizeAndRefresh()
      XFormsAPI.resolveAs[XFormsControl](Names.ViewComponent).foreach { viewCtrl =>
        XXFormsUpdateValidityAction.updateValidity(viewCtrl, recurse = true, EventCollector.Throw)
      }
      XFormsAPI.dispatch(name = "fr-show-relevant-errors", targetId = Names.ErrorSummaryModel)
      doc.synchronizeAndRefresh()

      val dataValid      = frc.dataValid
      val errorCount     = frc.countValidationsByLevel(ValidationLevel.ErrorLevel)
      val allAlertElems  = ErrorSummary.allErrors(onlyErrors = false)
      val errorElems     = allAlertElems.filter(_.attValue("level") == ValidationLevel.ErrorLevel.entryName)
      val nonErrorElems  = allAlertElems.filterNot(_.attValue("level") == ValidationLevel.ErrorLevel.entryName)
      val invalidNodes   =
        (frc.formInstance.rootElement descendantOrSelf *).filter { node =>
          InstanceData.getInheritedRelevant(node) && ! InstanceData.getValid(node)
        }.toList

      val failureMessage =
        if (! dataValid || errorCount > 0 || errorElems.nonEmpty || invalidNodes.nonEmpty) {
          val header =
            s"${entry.app}/${entry.form}/data/${entry.documentId}/data.xml " +
              s"(dataValid=$dataValid, errorCount=$errorCount, errorElems=${errorElems.size}, invalidModelNodes=${invalidNodes.size}):"
          val errorDetails = errorElems.map(formatAlertElem(doc, _))
          val modelDetails =
            if (errorElems.isEmpty && invalidNodes.nonEmpty)
              invalidNodes.map { node =>
                val path = (node ancestorOrSelf *).reverse.map(_.localname).mkString("/")
                val req  = InstanceData.getRequired(node)
                val v    = node.stringValue
                val vStr = if (v.length > 60) v.take(60) + "..." else v
                s"  - [model-invalid] path=$path (required=$req, value='$vStr')"
              }
            else
              Nil
          Some((header :: errorDetails ::: modelDetails).mkString("\n"))
        } else {
          None
        }

      val warningSummary =
        if (nonErrorElems.nonEmpty) {
          val header  = s"  ${entry.app}/${entry.form}/data/${entry.documentId} (${nonErrorElems.size} warning/info):"
          val details = nonErrorElems.map(e => "  " + formatAlertElem(doc, e))
          Some((header :: details).mkString("\n"))
        } else {
          None
        }

      ValidationOutcome(entry, failureMessage, warningSummary)
    }

    def formatAlertElem(doc: XFormsContainingDocument, elem: NodeInfo): String = {
      val absId         = elem.attValue("id")
      val effId         = XFormsId.absoluteIdToEffectiveId(absId)
      val controlOpt    = doc.findControlByEffectiveId(effId)
      val controlName   = controlOpt.flatMap(c => FormRunner.controlNameFromIdOpt(c.getId)).getOrElse(XFormsId.getStaticIdFromId(effId))
      val sectionName   = elem.attValueOpt("section-name").flatMap(_.trimAllToOpt).getOrElse("-")
      val level         = elem.attValue("level")
      val label         = elem.attValueOpt("label").flatMap(_.trimAllToOpt).getOrElse("")
      val alert         = elem.attValueOpt("alert").flatMap(_.trimAllToOpt).getOrElse("")
      val requiredEmpty = elem.attValueOpt("required-empty").contains("true")
      val valueOpt      = controlOpt.collect { case vc: XFormsValueControl => vc.getValue(EventCollector.Throw) }
      val valueStr      = valueOpt.map(v => s", value=${if (v.length > 60) v.take(60) + "..." else v}").getOrElse("")
      val reqStr        = if (requiredEmpty) ", required-empty=true" else ""
      s"  - [$level] control=$controlName (id=$effId, section=$sectionName, label='$label'$reqStr$valueStr): $alert"
    }
  }
}
