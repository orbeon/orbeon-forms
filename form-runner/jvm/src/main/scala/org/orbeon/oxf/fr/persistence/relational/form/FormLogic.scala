/**
 * Copyright (C) 2024 Orbeon, Inc.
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
package org.orbeon.oxf.fr.persistence.relational.form

import cats.implicits.catsSyntaxOptionId
import org.orbeon.oxf.externalcontext.ExternalContext
import org.orbeon.oxf.fr.persistence.relational.Statement.{Setter, StatementPart, executeQuery}
import org.orbeon.oxf.fr.persistence.relational.form.adt.*
import org.orbeon.oxf.fr.persistence.relational.{Provider, RelationalUtils}
import org.orbeon.oxf.fr.{AppForm, FormDefinitionVersion, Names}
import org.orbeon.oxf.util.{IndentedLogger, XPath}
import org.orbeon.scaxon.SimplePath.NodeInfoOps
import org.orbeon.xforms.XFormsCrossPlatformSupport

import scala.collection.immutable.ListMap

object FormLogic {

  private val MaxAppFormsPerQuery = 400

  def forms(
    provider         : Provider,
    formRequest      : FormRequest,
    datasourceNameOpt: Option[String] = None
  )(implicit
    externalContext  : ExternalContext,
    indentedLogger   : IndentedLogger
  ): FormResponse = {

    val appFormChunks: List[Option[Seq[AppForm]]] =
      formRequest.appForms.distinct match {
        case Seq()    => List(None)
        case nonEmpty => nonEmpty.grouped(MaxAppFormsPerQuery).map(Some.apply).toList
      }

    def withConn[T](thunk: java.sql.Connection => T): T =
      datasourceNameOpt match {
        case Some(ds) => RelationalUtils.withConnectionForDatasource(provider, ds)(thunk)
        case None     => RelationalUtils.withConnection(provider)(thunk)
      }

    withConn { connection =>
      val allForms = appFormChunks.flatMap { appFormsChunkOpt =>

        // At the moment, the only things we filter at the SQL level are exact app/form names, excluded exact app names, and batched (app, form) pairs
        val innerWhereClauses: List[(String, List[Setter])] = List(
          formRequest.exactAppOpt .map(app  => (s"app =  ?", List[Setter](_.setString(_, app )))),
          formRequest.exactFormOpt.map(form => (s"form = ?", List[Setter](_.setString(_, form)))),
          Option.when(formRequest.excludedExactApps.nonEmpty) {
            val apps    = formRequest.excludedExactApps
            val sql     = s"app NOT IN (${apps.map(_ => "?").mkString(", ")})"
            val setters = apps.toList.map(app => ((ps, idx) => ps.setString(idx, app)): Setter)
            (sql, setters)
          },
          appFormsChunkOpt.map { chunk =>
            val sql     = chunk.map(_ => "(app = ? AND form = ?)").mkString("(", " OR ", ")")
            val setters = chunk.toList.flatMap { af =>
              List[Setter]((_.setString(_, af.app)), (_.setString(_, af.form)))
            }
            (sql, setters)
          }
        ).flatten

        val setters = innerWhereClauses.flatMap(_._2)

        val innerWhere = Some(innerWhereClauses).filter(_.nonEmpty).map(_.map(_._1).mkString(" AND ")).map { innerWhere =>
          s"""
             |WHERE
             |    $innerWhere
             |""".stripMargin
        }.mkString

        val latestOnly = formRequest.latestFormVersionQueryOpt.isDefined
        val orderByClause =
          if (latestOnly)
            "ORDER BY d.app, d.form, d.form_version DESC"
          else
            ""

        val query =
          s"""SELECT
             |    d.app                application_name,
             |    d.form               form_name,
             |    d.form_version       form_version,
             |    d.form_metadata      form_metadata,
             |    d.last_modified_time last_modified_time,
             |    d.last_modified_by   last_modified_by,
             |    d.created            created
             |FROM
             |    orbeon_form_definition d,
             |    (
             |        SELECT
             |            app,
             |            form,
             |            form_version,
             |            MAX(last_modified_time) last_modified_time
             |        FROM
             |            orbeon_form_definition
             |        $innerWhere
             |        GROUP BY
             |            app, form, form_version
             |    ) app_form_version_last_time
             |WHERE
             |    d.app                = app_form_version_last_time.app                AND
             |    d.form               = app_form_version_last_time.form               AND
             |    d.form_version       = app_form_version_last_time.form_version       AND
             |    d.last_modified_time = app_form_version_last_time.last_modified_time AND
             |    d.deleted = 'N'
             |$orderByClause
             |""".stripMargin

        val statementPart = StatementPart(query, setters)

        executeQuery(connection, statementPart.sql, List(statementPart)) { resultSet =>
          var lastSeenAppForm: AppForm = null
          val buf = List.newBuilder[Form]

          while (resultSet.next()) {
            val appForm = AppForm(
              app  = resultSet.getString("application_name"),
              form = resultSet.getString("form_name")
            )

            // When only the latest published version is requested, skip older versions before reading/parsing `form_metadata`
            if (! latestOnly || appForm != lastSeenAppForm) {
              lastSeenAppForm = appForm

              val (title, available, permissions, sourceDocumentIdOpt, contentHashOpt, libraryVersions) =
                Option(resultSet.getString("form_metadata")).map(_.trim).filter(_.nonEmpty).map { formMetadata =>
                  val xml = XFormsCrossPlatformSupport.stringToTinyTree(
                    configuration  = XPath.GlobalConfiguration,
                    string         = formMetadata,
                    handleXInclude = false,
                    handleLexical  = false
                  ).rootElement

                  // Extract title, availability, permissions, publish provenance/hash, and library versions from form metadata
                  val title               = ListMap.from((xml / "title").map { title =>
                    title.attValue("*:lang") -> title.stringValue
                  })
                  val available           = xml.elemValueOpt("available").map(_.toBoolean).getOrElse(true)
                  val permissions         = xml.child("permissions").headOption
                  val sourceDocumentIdOpt = xml.elemValueOpt("source-document-id").map(_.trim).filter(_.nonEmpty)
                  val contentHashOpt      = xml.elemValueOpt("content-hash").map(_.trim).filter(_.nonEmpty)
                  val libraryVersions     = FormMetadata.extractLibraryVersions(xml)

                  (title, available, permissions, sourceDocumentIdOpt, contentHashOpt, libraryVersions)
                } getOrElse {
                  (ListMap.empty[String, String], true, None, None, None, ListMap.empty[String, LibraryVersionMetadata])
                }

              val localMetadataOpt = FormMetadata(
                title               = title,
                lastModifiedTime    = resultSet.getTimestamp("last_modified_time").toInstant,
                lastModifiedByOpt   = Option(resultSet.getString("last_modified_by")),
                created             = Some(resultSet.getTimestamp("created").toInstant),
                available           = available,
                permissionsOpt      = permissions,
                operations          = OperationsList(Nil),
                sourceDocumentIdOpt = sourceDocumentIdOpt,
                contentHashOpt      = contentHashOpt,
                libraryVersions     = libraryVersions
              ).some

              buf += Form(
                appForm          = appForm,
                version          = FormDefinitionVersion.Specific(resultSet.getInt("form_version")),
                localMetadataOpt = localMetadataOpt,
                remoteMetadata   = Map.empty
              )
            }
          }

          buf.result()
        }
      }

      // No paging for now, return all results
      FormResponse(allForms, searchTotal = allForms.size)
    }
  }

  def hasAnyFormsForApps(
    provider         : Provider,
    apps             : Seq[String],
    datasourceNameOpt: Option[String] = None
  )(implicit
    externalContext  : ExternalContext,
    indentedLogger   : IndentedLogger
  ): Boolean =
    apps.nonEmpty &&
    hasAnyForms(
      provider          = provider,
      includeApps       = apps,
      excludeApps       = Nil,
      excludeLibrary    = true,
      datasourceNameOpt = datasourceNameOpt
    )

  def hasAnyForms(
    provider         : Provider,
    includeApps      : Seq[String]    = Nil,
    excludeApps      : Seq[String]    = Nil,
    excludeLibrary   : Boolean        = true,
    datasourceNameOpt: Option[String] = None
  )(implicit
    externalContext  : ExternalContext,
    indentedLogger   : IndentedLogger
  ): Boolean = {
    def withConn[T](thunk: java.sql.Connection => T): T =
      datasourceNameOpt match {
        case Some(ds) => RelationalUtils.withConnectionForDatasource(provider, ds)(thunk)
        case None     => RelationalUtils.withConnection(provider)(thunk)
      }

    val distinctIncludeApps = includeApps.distinct
    val distinctExcludeApps = excludeApps.distinct

    val innerWhereClauses: List[(String, List[Setter])] = List(
      Option.when(distinctIncludeApps.nonEmpty) {
        val placeholders = distinctIncludeApps.map(_ => "?").mkString(", ")
        val setters      = distinctIncludeApps.toList.map(app => ((ps, idx) => ps.setString(idx, app)): Setter)
        (s"app IN ($placeholders)", setters)
      },
      Option.when(distinctIncludeApps.isEmpty && distinctExcludeApps.nonEmpty) {
        val placeholders = distinctExcludeApps.map(_ => "?").mkString(", ")
        val setters      = distinctExcludeApps.toList.map(app => ((ps, idx) => ps.setString(idx, app)): Setter)
        (s"app NOT IN ($placeholders)", setters)
      },
      Option.when(excludeLibrary) {
        ("form <> ?", List[Setter](_.setString(_, Names.LibraryFormName)))
      }
    ).flatten

    val setters = innerWhereClauses.flatMap(_._2)
    val innerWhere =
      if (innerWhereClauses.nonEmpty)
        s"""
           |WHERE
           |    ${innerWhereClauses.map(_._1).mkString(" AND ")}
           |""".stripMargin
      else
        ""

    withConn { connection =>
      val sql =
        s"""SELECT 1
           |FROM
           |    orbeon_form_definition d,
           |    (
           |        SELECT
           |            app,
           |            form,
           |            form_version,
           |            MAX(last_modified_time) last_modified_time
           |        FROM
           |            orbeon_form_definition
           |        $innerWhere
           |        GROUP BY
           |            app, form, form_version
           |    ) app_form_version_last_time
           |WHERE
           |    d.app                = app_form_version_last_time.app                AND
           |    d.form               = app_form_version_last_time.form               AND
           |    d.form_version       = app_form_version_last_time.form_version       AND
           |    d.last_modified_time = app_form_version_last_time.last_modified_time AND
           |    d.deleted = 'N'
           |""".stripMargin

      executeQuery(connection, sql, List(StatementPart(sql, setters))) { resultSet =>
        resultSet.next()
      }
    }
  }
}
