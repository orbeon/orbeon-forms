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

import org.orbeon.oxf.externalcontext.ExternalContext
import org.orbeon.oxf.http.Headers
import org.orbeon.oxf.logging.{LoggingContextSupport, RequestLoggingContextProvider}
import org.orbeon.oxf.util.{JvmUrlEncoderDecoder, PathUtils}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.logging.DocumentLoggingContextProvider
import org.orbeon.oxf.xforms.{XFormsContainingDocument, XFormsStaticStateImpl}

import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal


class FormRunnerLoggingContextProvider
  extends RequestLoggingContextProvider
     with DocumentLoggingContextProvider {

  def requestContextValues(request: ExternalContext.Request): (List[(String, String)], List[String]) =
    FormRunnerLoggingContextProvider.extractFromRequest(request)

  def documentContextValues(containingDocument: XFormsContainingDocument): (List[(String, String)], List[String]) =
    FormRunnerLoggingContextProvider.extractFromDocument(containingDocument)
}

object FormRunnerLoggingContextProvider {

  import Private.*

  val AllFormRunnerKeys: List[String] =
    List("app", "form", "version", "document", "draft", "mode")

  def extractFromDocument(doc: XFormsContainingDocument): (List[(String, String)], List[String]) =
    doc.findInstance("fr-parameters-instance").map(inst => FormRunnerParams(inst.rootElement)) match {
      case Some(params) =>
        val pairs = pairsFromFormRunnerParams(params)
        (pairs, removeMissingFormRunnerKeys(pairs))
      case None =>
        doc.staticState match {
          case ss: XFormsStaticStateImpl =>
            ss.formRunnerStaticStateMetadataOpt match {
              case Some(meta) =>
                val appOpt     = meta.appOpt.flatMap(_.trimAllToOpt).filter(_ != "*")
                val formOpt    = meta.formOpt.flatMap(_.trimAllToOpt).filter(_ != "*")
                val versionOpt =
                  if (appOpt.isDefined && formOpt.isDefined)
                    meta.versionOpt.filter(_ > 0).map(_.toString)
                  else
                    None
                val pairs =
                  appOpt.map("app" -> _).toList   :::
                  formOpt.map("form" -> _).toList :::
                  versionOpt.map("version" -> _).toList
                // Do not clear `mode` or `document` here, as the incoming `/fr/...` request URL may already have set them.
                (pairs, Nil)
              case None =>
                (Nil, Nil)
            }
          case _ =>
            (Nil, Nil)
        }
    }

  def extractFromRequest(request: ExternalContext.Request): (List[(String, String)], List[String]) = {

    lazy val headerVersionOpt =
      Option(request.getHeaderValuesMap)
        .flatMap(m => Headers.firstItemIgnoreCase(m.asScala, Version.OrbeonFormDefinitionVersion))
        .flatMap(_.trimAllToOpt)
        .flatMap(_.toIntOption)
        .filter(_ > 0)
        .map(_.toString)

    // Read parameters from the raw URL query string only (`getQueryString`), never `getParameterMap`: calling
    // `getParameterMap` before the request handler runs consumes the request body stream on `multipart/form-data`
    // (breaking `/xforms-server/upload` and other multipart endpoints) and on `application/x-www-form-urlencoded`
    // `POST` requests (SRV.3.1.1).
    lazy val queryParams: List[(String, String)] =
      try
        request.queryStringOpt
          .flatMap(_.trimAllToOpt)
          .map(PathUtils.decodeSimpleQuery)
          .getOrElse(Nil)
      catch {
        case NonFatal(_) => Nil
      }

    def queryParamOpt(name: String): Option[String] =
      queryParams
        .collectFirst { case (`name`, value) => value }
        .flatMap(_.trimAllToOpt)

    lazy val versionOpt =
      headerVersionOpt.orElse(
        queryParamOpt("form-version")
          .flatMap(_.toIntOption)
          .filter(_ > 0)
          .map(_.toString)
      )

    lazy val paramDraftOpt =
      queryParamOpt("draft").collect {
        case "true"  => "true"
        case "false" => "false"
      }

    val matchedPairsOpt: Option[List[(String, String)]] =
      Option(request.getRequestPath).getOrElse("").splitTo[List]("/") match {
        case "fr" :: "service" :: serviceRest =>
          extractFromServiceSegments(serviceRest, versionOpt, paramDraftOpt)
        case "fr" :: pageRest =>
          extractFromPageSegments(pageRest, versionOpt, paramDraftOpt)
        case _ =>
          None
      }

    matchedPairsOpt match {
      case Some(pairs) =>
        (pairs, removeMissingFormRunnerKeys(pairs))
      case None =>
        FormRunnerConnectionContextProvider.currentAppFormOpt
          .filter(_.isSpecificAppForm)
          .filter(_ => LoggingContextSupport.currentOrbeonValueOpt("app").isEmpty) match {
          case Some(appForm) =>
            (List("app" -> appForm.app, "form" -> appForm.form), Nil)
          case None =>
            (Nil, Nil)
        }
    }
  }

  private object Private {

    val ReservedServiceFirstSegments: Set[String] = Set(
      "persistence",
      "i18n",
      "custom",
      "landing",
      "builder",
      "ai",
      "publish",
      "export",
      "push-to-remote",
      "pull-from-remote"
    )

    val ReservedFrPageSegments: Set[String] = Set(
      "service",
      "style",
      "resources",
      "mcp",
      "page",
      "auth",
      "logout",
      "not-found",
      "error",
      "callback"
    )

    def isValidSegment(s: String): Boolean =
      s.nonEmpty && s != "*" && ! s.contains('.')

    def removeMissingFormRunnerKeys(pairs: List[(String, String)]): List[String] = {
      val present = pairs.map(_._1).toSet
      AllFormRunnerKeys.filterNot(present)
    }

    def pairsFromFormRunnerParams(params: FormRunnerParams): List[(String, String)] = {
      val appOpt     = params.app.trimAllToOpt.filter(_ != "*")
      val formOpt    = params.form.trimAllToOpt.filter(_ != "*")
      val versionOpt =
        if (appOpt.isDefined && formOpt.isDefined)
          params.formVersionOpt.filter(_ > 0).map(_.toString)
        else
          None

      List(
        "app"      -> appOpt,
        "form"     -> formOpt,
        "version"  -> versionOpt,
        "document" -> params.document.flatMap(_.trimAllToOpt),
        "draft"    -> params.isDraft.map(_.toString),
        "mode"     -> params.mode.trimAllToOpt,
      ).collect { case (k, Some(v)) => k -> v }
    }

    def crudPairs(
      app       : String,
      form      : String,
      tail      : List[String],
      versionOpt: => Option[String]
    ): Option[List[(String, String)]] =
      Option.when(isValidSegment(app) && isValidSegment(form)) {
        val docAndDraft =
          tail match {
            case (kind @ ("data" | "draft")) :: doc :: _ if doc.nonEmpty =>
              List("document" -> doc, "draft" -> (kind == "draft").toString)
            case _ =>
              Nil
          }
        List("app" -> app, "form" -> form) :::
          versionOpt.map("version" -> _).toList :::
          docAndDraft
      }

    def extractFromServiceSegments(
      rest      : List[String],
      versionOpt: => Option[String],
      draftOpt  : => Option[String]
    ): Option[List[(String, String)]] =
      rest match {
        case "custom" :: _ :: "crud" :: app :: form :: tail =>
          crudPairs(app, form, tail, versionOpt)

        case _ :: "crud" :: app :: form :: tail =>
          crudPairs(app, form, tail, versionOpt)

        case provider :: ("search" | "distinct-values" | "reencrypt" | "reindex") :: app :: form :: _
          if provider != "custom" && isValidSegment(app) && isValidSegment(form) =>
          Some(List("app" -> app, "form" -> form) ::: versionOpt.map("version" -> _).toList)

        case provider :: "history" :: app :: form :: doc :: _
          if provider != "custom" && isValidSegment(app) && isValidSegment(form) && doc.nonEmpty =>
          Some(List("app" -> app, "form" -> form) ::: versionOpt.map("version" -> _).toList ::: List("document" -> doc))

        case provider :: "form" :: app :: tail
          if provider != "custom" && isValidSegment(app) =>
          val formOpt = tail.headOption.filter(isValidSegment)
          Some(
            ("app" -> app) ::
            formOpt.map("form" -> _).toList :::
            (if (formOpt.isDefined) versionOpt.map("version" -> _).toList else Nil)
          )

        case "i18n" :: "fr-resources" :: app :: form :: _
          if isValidSegment(app) && isValidSegment(form) =>
          Some(List("app" -> app, "form" -> form) ::: versionOpt.map("version" -> _).toList)

        case "orbeon" :: "builder" :: ("publish" | "export" | "excel-export") :: doc :: _
          if doc.nonEmpty =>
          Some(List("app" -> "orbeon", "form" -> "builder", "document" -> doc))

        case "orbeon" :: "builder" :: "pull" :: app :: form :: _
          if isValidSegment(app) && isValidSegment(form) =>
          Some(List("app" -> app, "form" -> form) ::: versionOpt.map("version" -> _).toList)

        case ("push-to-remote" | "pull-from-remote") :: app :: form :: _
          if isValidSegment(app) && isValidSegment(form) =>
          Some(List("app" -> app, "form" -> form) ::: versionOpt.map("version" -> _).toList)

        case "custom" :: "orbeon" :: "database" :: Nil =>
          None

        case "custom" :: app :: form :: service :: Nil
          if isValidSegment(app) && isValidSegment(form) && isValidSegment(service) =>
          Some(List("app" -> app, "form" -> form))

        case "custom" :: app :: service :: Nil
          if isValidSegment(app) && isValidSegment(service) =>
          Some(List("app" -> app))

        case app :: form :: mode :: tail
          if ! ReservedServiceFirstSegments(app) && isValidSegment(app) && isValidSegment(form) && isValidSegment(mode) =>
          val docOpt = tail.headOption.filter(_.nonEmpty)
          Some(
            List("app" -> app, "form" -> form)    :::
            versionOpt.map("version" -> _).toList :::
            docOpt.map("document" -> _).toList    :::
            draftOpt.map("draft" -> _).toList     :::
            List("mode" -> mode)
          )

        case _ =>
          None
      }

    def extractFromPageSegments(
      rest      : List[String],
      versionOpt: => Option[String],
      draftOpt  : => Option[String]
    ): Option[List[(String, String)]] =
      rest match {
        case Nil =>
          Some(List("mode" -> "landing"))

        case ("admin" | "forms" | "login" | "logout-done" | "login-error") :: Nil =>
          Some(List("mode" -> "home"))

        case "console" :: Nil =>
          Some(List("mode" -> "console"))

        case "analytics" :: Nil =>
          Some(List("mode" -> "analytics"))

        case "page" :: "custom" :: app :: form :: page :: Nil
          if isValidSegment(app) && isValidSegment(form) && isValidSegment(page) =>
          Some(List("app" -> app, "form" -> form))

        case "page" :: "custom" :: app :: page :: Nil
          if isValidSegment(app) && isValidSegment(page) =>
          Some(List("app" -> app))

        case first :: _ if ReservedFrPageSegments(first) =>
          None

        case app :: form :: "analytics" :: Nil
          if isValidSegment(app) && isValidSegment(form) =>
          Some(
            List("app" -> app, "form" -> form)    :::
            versionOpt.map("version" -> _).toList :::
            List("mode" -> "form-analytics")
          )

        case app :: form :: mode :: tail
          if isValidSegment(app) && isValidSegment(form) && isValidSegment(mode) =>
          val docOpt = tail.headOption.filter(_.nonEmpty)
          Some(
            List("app" -> app, "form" -> form)    :::
            versionOpt.map("version" -> _).toList :::
            docOpt.map("document" -> _).toList    :::
            draftOpt.map("draft" -> _).toList     :::
            List("mode" -> mode)
          )

        case _ =>
          None
      }
  }
}
