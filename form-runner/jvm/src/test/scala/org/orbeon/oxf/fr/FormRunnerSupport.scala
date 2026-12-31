/**
 * Copyright (C) 2007 Orbeon, Inc.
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

import cats.data.NonEmptyList
import cats.syntax.option.*
import org.apache.commons.io.IOUtils
import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.apache.pdfbox.text.{PDFTextStripper, TextPosition}
import org.orbeon.connection.{BufferedContent, StreamedContent}
import org.orbeon.fr.FormRunnerPath
import org.orbeon.io.CharsetNames
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.externalcontext.Credentials
import org.orbeon.oxf.externalcontext.ExternalContext.Session
import org.orbeon.oxf.fr.FormRunnerSupport.*
import org.orbeon.oxf.fr.persistence.relational.SqlReader
import org.orbeon.oxf.http.HttpMethod.{GET, POST}
import org.orbeon.oxf.http.HttpResponse
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.properties.{CombinedPropertyStore, PropertyLoader, PropertySet, SimplePropertyStore}
import org.orbeon.oxf.test.TestHttpClient.CacheEvent
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, TestHttpClient}
import org.orbeon.oxf.webapp.ProcessorService
import org.orbeon.oxf.xforms.XFormsContainingDocument
import org.orbeon.oxf.xforms.action.XFormsAPI.*
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.control.{XFormsComponentControl, XFormsControl}
import org.orbeon.oxf.xforms.state.XFormsDocumentCache

import java.sql.{Connection, DriverManager, Timestamp}
import scala.collection.mutable.ListBuffer


object FormRunnerSupport {
  private val FindUUIDInHTMLBodyRE        = """<script src="\/orbeon\/xforms-server\/form\/dynamic\/([^.]+)\.js"""".r
  private val SqliteAppFormColumnDefRegex = """(?i)\b(app|form)(\s+VARCHAR\(255\)(?:\s+NOT\s+NULL)?)""".r

  def makeSqliteDdlCaseInsensitiveAppForm(statements: Seq[String]): Seq[String] =
    statements.map(SqliteAppFormColumnDefRegex.replaceAllIn(_, "$1$2 COLLATE NOCASE"))
}

trait FormRunnerSupport extends DocumentTestBase {

  def withFormRunnerDocument[T](processorService: ProcessorService, doc: XFormsContainingDocument)(thunk: => T): T =
    ProcessorService.withProcessorService(processorService) {
      setupDocument(doc) // FIXME: to make it available to XFormsSupport
      withContainingDocument(doc) {
        try {
          thunk
        } finally {
          disposeDocument()
        }
      }
    }

  def pdfTextPositions(pdf: Array[Byte]): List[TextPosition] =
    useAndClose(Loader.loadPDF(new RandomAccessReadBuffer(pdf))) { pdd =>
      val positions = ListBuffer[TextPosition]()
      new PDFTextStripper {
        override protected def processTextPosition(position: TextPosition): Unit =
          positions += position
      }.getText(pdd)
      positions.toList
    }

  def withTempSQLite[T](thunk: Connection => T): T =
    withTempSQLite(caseInsensitiveAppForm = false)(thunk)

  def withTempSQLite[T](caseInsensitiveAppForm: Boolean)(thunk: Connection => T): T = {
    val sqliteFile = java.nio.file.Files.createTempFile("orbeon-bg-sqlite-", ".sqlite")
    System.setProperty("orbeon.test.sqlite.path", sqliteFile.toAbsolutePath.toString)
    DynamicTestPropertyProvider.withOverrides("oxf.fr.persistence.sqlite.active" -> ("boolean", "true")) {
      org.orbeon.oxf.fr.persistence.PersistencePropertyProvider.invalidateCache()
      try {
        Class.forName("org.sqlite.JDBC")
        useAndClose(DriverManager.getConnection(s"jdbc:sqlite:${sqliteFile.toAbsolutePath}?busy_timeout=60000")) { connection =>
          val rawStatements = SqlReader.read("2026.1/sqlite-2026_1.sql")
          val statements    =
            if (caseInsensitiveAppForm)
              makeSqliteDdlCaseInsensitiveAppForm(rawStatements)
            else
              rawStatements
          useAndClose(connection.createStatement()) { sqlStatement =>
            statements.foreach(sqlStatement.executeUpdate)
          }
          thunk(connection)
        }
      } finally {
        System.clearProperty("orbeon.test.sqlite.path")
        org.orbeon.oxf.fr.persistence.PersistencePropertyProvider.invalidateCache()
        java.nio.file.Files.deleteIfExists(sqliteFile)
      }
    }
  }

  // Insert the data or the draft of a document, with its row in the index, which the search reads
  def insertFormData(
    connection : Connection,
    appForm    : AppForm,
    documentId : String,
    usernameOpt: Option[String] = None,
    groupOpt   : Option[String] = None,
    isDraft    : Boolean        = false
  ): Unit = {

    val now = new Timestamp(System.currentTimeMillis())

    def setCommonColumns(ps: java.sql.PreparedStatement): Unit = {
      ps.setTimestamp(1, now)
      ps.setTimestamp(2, now)
      ps.setString   (3, usernameOpt.orNull)
      ps.setString   (4, groupOpt.orNull)
      ps.setString   (5, appForm.app)
      ps.setString   (6, appForm.form)
      ps.setInt      (7, 1)
      ps.setString   (8, documentId)
      ps.setString   (9, if (isDraft) "Y" else "N")
    }

    val addDataSql =
      """|INSERT INTO orbeon_form_data (
         |    created, last_modified_time, username, groupname,
         |    app, form, form_version, document_id, draft,
         |    deleted, xml
         |) VALUES (
         |    ?, ?, ?, ?,
         |    ?, ?, ?, ?, ?,
         |    ?, ?
         |)""".stripMargin
    useAndClose(connection.prepareStatement(addDataSql)) { ps =>
      setCommonColumns(ps)
      ps.setString(10, "N")
      ps.setString(11, """<form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0"><file/></form>""")
      ps.executeUpdate()
    }

    val addIndexSql =
      """|INSERT INTO orbeon_i_current (
         |    created, last_modified_time, username, groupname,
         |    app, form, form_version, document_id, draft,
         |    data_id
         |) VALUES (
         |    ?, ?, ?, ?,
         |    ?, ?, ?, ?, ?,
         |    (SELECT max(id) FROM orbeon_form_data)
         |)""".stripMargin
    useAndClose(connection.prepareStatement(addIndexSql)) { ps =>
      setCommonColumns(ps)
      ps.executeUpdate()
    }
  }

  def performSectionAction(sectionControl: XFormsControl, action: String, row: Option[Int] = None): Unit = {
    // NOTE: We can't yet just dispatch `fr-insert-below` to the section, so find the nested repeater.
    val repeater =
      ControlsIterator(sectionControl, includeSelf = false) collectFirst {
        case c: XFormsComponentControl if c.localName == "repeater" =>  c
      } get

    document.withOutermostActionHandler {
      dispatch(name = action, effectiveId = repeater.effectiveId, properties = row.map("row" -> _.toString.some).toMap)
    }
  }

  def performGridAction(gridControl: XFormsControl, action: String, row: Option[Int] = None): Unit =
    document.withOutermostActionHandler {
      dispatch(name = action, effectiveId = gridControl.effectiveId, properties = row.map("row" -> _.toString.some).toMap)
    }

  def setFormRunnerLanguage(lang: String): Unit =
    setControlValueWithEventSearchNested("fr-language-selector-select", lang)

  // Override global properties for a single request: pass the result as the `attributes` parameter of `runFormRunner*()`
  def propertiesOverride(properties: PropertyParams*): Map[String, AnyRef] =
    Map(
      PropertyLoader.RequestPropertiesAttributeName ->
        CombinedPropertyStore.combine(NonEmptyList.of(
          Some(PropertyLoader.getPropertyStore(None)),
          Some(SimplePropertyStore(PropertySet.forTests(properties), Map.empty))
        )).get
    )

  def runFormRunner(
    app        : String,
    form       : String,
    mode       : String,
    formVersion: String                         = "", // not used yet
    documentId : Option[String]                 = None,
    query      : IterableOnce[(String, String)] = Nil,
    content    : Option[StreamedContent]        = None,
    attributes : Map[String, AnyRef]            = Map.empty,
    background : Boolean                        = false

  ): (ProcessorService, Option[XFormsContainingDocument], List[CacheEvent]) = {

    val (processorService, docOpt, events, _) =
      runFormRunnerReturnAll(
        app,
        form,
        mode,
        formVersion,
        documentId,
        query,
        content,
        attributes,
        background = background
      )

    (processorService, docOpt, events)
  }

  def runFormRunnerReturnContent(
    app        : String,
    form       : String,
    mode       : String,
    formVersion: String                         = "", // not used yet
    documentId : Option[String]                 = None,
    query      : IterableOnce[(String, String)] = Nil,
    content    : Option[StreamedContent]        = None,
    attributes : Map[String, AnyRef]            = Map.empty,
    headers    : Map[String, List[String]]      = Map.empty,
    background : Boolean                        = false
  ): (ProcessorService, BufferedContent, HttpResponse) = {

    val (processorService, _, _, response) =
      runFormRunnerReturnAll(
        app,
        form,
        mode,
        formVersion,
        documentId,
        query,
        content,
        attributes,
        headers,
        background = background
      )

    (processorService, BufferedContent(response.content)(IOUtils.toByteArray), response)
  }

  def runFormRunnerReturnAll(
    app            : String,
    form           : String,
    mode           : String,
    formVersion    : String                         = "", // not used yet
    documentId     : Option[String]                 = None,
    query          : IterableOnce[(String, String)] = Nil,
    content        : Option[StreamedContent]        = None,
    attributes     : Map[String, AnyRef]            = Map.empty,
    headers        : Map[String, List[String]]      = Map.empty,
    credentials    : Option[Credentials]            = None,
    background     : Boolean                        = false,
    providedSession: Option[Session]                = None
  ): (ProcessorService, Option[XFormsContainingDocument], List[CacheEvent], HttpResponse) =
    runPathReturnAll(
      path            = FormRunnerPath.formRunnerPath(app, form, mode, documentId, query, background),
      content         = content,
      attributes      = attributes,
      headers         = headers,
      credentials     = credentials,
      providedSession = providedSession
    )

  // For pages which are not the page of a form, like the Landing page
  def runPathReturnAll(
    path           : String,
    content        : Option[StreamedContent]   = None,
    attributes     : Map[String, AnyRef]       = Map.empty,
    headers        : Map[String, List[String]] = Map.empty,
    credentials    : Option[Credentials]       = None,
    providedSession: Option[Session]           = None
  ): (ProcessorService, Option[XFormsContainingDocument], List[CacheEvent], HttpResponse) = {

    val (processorService, response, sessionOpt, events) =
      TestHttpClient.connect(
        url             = path,
        method          = if (content.isDefined) POST else GET,
        headers         = headers,
        content         = content,
        credentials     = credentials,
        attributes      = attributes,
        providedSession = providedSession
      )

    val responseContent = BufferedContent(response.content)(IOUtils.toByteArray)

    val uuidOpt = FindUUIDInHTMLBodyRE.findFirstMatchIn(new String(responseContent.body, CharsetNames.Utf8)) map (_.group(1))
    val docOpt = uuidOpt flatMap XFormsDocumentCache.peekForTests

    (
      processorService,
      docOpt,
      events,
      // Recreate a response with the buffered content for further processing
      new HttpResponse {
        def statusCode  : Int                       = response.statusCode
        def headers     : Map[String, List[String]] = response.headers
        def lastModified: Option[Long]              = response.lastModified
        def content     : StreamedContent           = StreamedContent(responseContent)
        def disconnect(): Unit                      = response.disconnect()
      }
    )
  }
}