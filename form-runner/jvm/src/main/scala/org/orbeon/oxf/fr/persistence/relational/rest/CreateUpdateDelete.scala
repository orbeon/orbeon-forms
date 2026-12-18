/**
 * Copyright (C) 2013 Orbeon, Inc.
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
package org.orbeon.oxf.fr.persistence.relational.rest

import cats.implicits.{catsSyntaxOptionId, catsSyntaxUnorderedFoldableOps}
import org.orbeon.io.IOUtils.*
import org.orbeon.io.StringBuilderWriter
import org.orbeon.oxf.externalcontext.ExternalContext
import org.orbeon.oxf.fr.FormRunnerMetadataSupport.*
import org.orbeon.oxf.fr.Version.*
import org.orbeon.oxf.fr.persistence.PersistenceMetadataSupport
import org.orbeon.oxf.fr.persistence.relational.*
import org.orbeon.oxf.fr.persistence.relational.FormStorageDetails.IndexInfo
import org.orbeon.oxf.fr.persistence.relational.index.{Index, IndexedControlsResult}
import org.orbeon.oxf.fr.persistence.relational.rest.SqlSupport.*
import org.orbeon.oxf.fr.persistence.relational.search.SearchLogic
import org.orbeon.oxf.fr.persistence.relational.search.adt.{Drafts, SearchRequest}
import org.orbeon.oxf.fr.{FormDefinitionVersion, FormRunner, Names}
import org.orbeon.oxf.http.{Headers, HttpStatusCodeException, StatusCode}
import org.orbeon.oxf.pipeline.api.TransformerXMLReceiver
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.{DateUtils, IndentedLogger, XPath}
import org.orbeon.oxf.xml.*
import org.orbeon.saxon.event.SaxonOutputKeys
import org.orbeon.saxon.om.DocumentInfo
import org.xml.sax.InputSource

import java.io.{ByteArrayInputStream, InputStream, Writer}
import java.sql.{Array as _, *}
import java.time.Instant
import javax.xml.transform.OutputKeys
import javax.xml.transform.sax.{SAXResult, SAXSource}
import javax.xml.transform.stream.StreamResult
import scala.collection.mutable
import scala.util.Try
import scala.util.control.NonFatal


object RequestReader {

  case class Body(bytes: Array[Byte])

  private def requestInputStream(bodyOpt: Option[Body]): Option[InputStream] =
    bodyOpt.map(b => new ByteArrayInputStream(b.bytes))

  // Used by FlatView
  def xmlDocument(bodyOpt: Option[Body]): Option[DocumentInfo] =
    requestInputStream(bodyOpt).map { is =>
      TransformerUtils.readTinyTree(XPath.GlobalConfiguration, is, "", false, false)
    }

  def dataAndMetadataAsString(bodyOpt: Option[Body], provider: Provider, metadata: Boolean)(implicit propertySet: PropertySet): (Option[String], Option[String]) =
    requestInputStream(bodyOpt).map { is =>
      val (data, metadataOpt) = dataAndMetadataAsString(provider, is, metadata)
      (Some(data), metadataOpt)
    }.getOrElse {
      (None, None)
    }

  def dataAndMetadataAsString(
    provider   : Provider,
    inputStream: InputStream,
    metadata   : Boolean
  )(implicit
    propertySet: PropertySet
  ): (String, Option[String]) = {

    def newTransformer =
      TransformerUtils.getXMLIdentityTransformer |!>
        (_.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes"))

    def newIdentityReceiver(writer: Writer): TransformerXMLReceiver = {
      val receiver    = TransformerUtils.getIdentityTransformerHandler

      // Configure the receiver's transformer
      locally {
        val transformer = receiver.getTransformer
        transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION     , "yes")
        transformer.setOutputProperty(OutputKeys.INDENT                   , "no")
        transformer.setOutputProperty(SaxonOutputKeys.INCLUDE_CONTENT_TYPE, "no")
        val escapeNonAsciiCharacters = FormRunner.providerPropertyAsBoolean(
          provider = provider.entryName,
          property = "escape-non-ascii-characters",
          default = false
        )
        if (escapeNonAsciiCharacters)
          transformer.setOutputProperty(OutputKeys.ENCODING, "US-ASCII")
      }

      receiver.setResult(new StreamResult(writer))
      receiver
    }

    val metadataWriterAndReceiver = metadata option {
      val metadataWriter = new StringBuilderWriter()
      (
        metadataWriter,
        newInstanceFilter(newIdentityReceiver(metadataWriter), isMetadataElement, MetadataElementsToKeep))
    }

    val source     = new SAXSource(XMLParsing.newXMLReader(ParserConfiguration.Plain), new InputSource(inputStream))
    val dataWriter = new StringBuilderWriter()

    val resultReceiver = metadataWriterAndReceiver match {
      case Some((_, metadataFilter)) =>
        new TeeXMLReceiver(newIdentityReceiver(dataWriter), metadataFilter)
      case None =>
        newIdentityReceiver(dataWriter)
    }

    newTransformer.transform(source, new SAXResult(resultReceiver))

    (dataWriter.result, metadataWriterAndReceiver map (_._1.result))
  }
}

trait CreateUpdateDelete {

  // NOTE: Gets the first organization if there are multiple organization roots
  private def currentUserOrganization(connection: java.sql.Connection, req: CrudRequest): Option[OrganizationId] =
    req.credentials
      .flatMap(_.defaultOrganization)
      .map(OrganizationSupport.createIfNecessary(connection, req.provider, _))

  private case class StoreResult(idOpt: Option[Int], lastModifiedOpt: Option[Instant])

  private def store(
    connection  : java.sql.Connection,
    req         : CrudRequest,
    reqBodyOpt  : Option[RequestReader.Body],
    delete      : Boolean,
    versionToSet: Int
  )(implicit
    propertySet : PropertySet
  ): StoreResult = {

    val table = SqlSupport.tableName(req)

    def doDelete(
      table          : String,
      documentId     : String,
      isDraft        : Boolean,
      lastModifiedOpt: Option[Instant],
      filenameOpt    : Option[String]
    ): Unit = {

      val fromPart =
        s"FROM $table"

      val iControlTextWhere =
          s"""|WHERE data_id IN
              |    (
              |        SELECT id
              |          FROM orbeon_form_data
              |         WHERE document_id = ?   AND
              |               draft       = ?
              |    )
              |""".stripMargin

      val otherTableWhere =
        s"""|WHERE document_id = ?   AND
            |      draft       = ?
            |""".stripMargin

      val wherePart =
        if (table == "orbeon_i_control_text")
          iControlTextWhere
        else
          otherTableWhere

      val lastModifiedPart = lastModifiedOpt.map(_ => "AND last_modified_time = ?").getOrElse("")
      val filenamePart     = filenameOpt    .map(_ => "AND file_name          = ?").getOrElse("")

      val orderByPart =
        if (table == "orbeon_i_control_text")
          Nil
        else
          req.provider match {
            case Provider.MySQL => List("ORDER BY last_modified_time")
            case _              => Nil
          }

      val selectParts = List("SELECT count(*) count", fromPart, wherePart, lastModifiedPart, filenamePart)
      val deleteParts = List("DELETE",                fromPart, wherePart, lastModifiedPart, filenamePart) ::: orderByPart

      def setParams(ps: PreparedStatement): Unit = {
        val position = Iterator.from(1)
        ps.setString(position.next(), documentId)
        ps.setString(position.next(), if (isDraft) "Y" else "N")
        lastModifiedOpt.foreach(lastModified => ps.setTimestamp(position.next(), Timestamp.from(lastModified)))
        filenameOpt    .foreach(filename     => ps.setString(position.next(), filename))
      }

      val count =
        useAndClose(connection.prepareStatement(selectParts.mkString(" "))) { ps =>
          setParams(ps)
          useAndClose(ps.executeQuery()) { rs =>
            rs.next()
            rs.getInt("count")
          }
        }
      if (count > 0)
        useAndClose(connection.prepareStatement(deleteParts.mkString(" "))) { ps =>
          setParams(ps)
          ps.executeUpdate()
        }
    }

    def doDeleteDraftDataAndAttachments(dataPart: DataPart): Unit = {
      // See https://github.com/orbeon/orbeon-forms/issues/2980: when saving the data for a draft, we don't want to
      // remove draft attachments from `orbeon_form_data_attach`, otherwise the attachments which were just saved are
      // immediately removed! So we remove draft attachments from `from orbeon_form_data_attach` only when we are
      // saving data which is not for a draft. Note that there is no garbage collection for attachments.

      // See https://github.com/orbeon/orbeon-forms/issues/7049: we also want to delete draft attachments in the case
      // where we're explicitly deleting a draft. Before the fix for #7049, we had:
      //
      //  val deleteDraftAttachments = ! dataPart.isDraft
      //
      // Now, with both conditions, we have:
      //
      //  val deleteDraftAttachments = ! dataPart.isDraft || (dataPart.isDraft && delete)
      //                             = ! dataPart.isDraft || delete

      val deleteDraftAttachments = ! dataPart.isDraft || delete

      val tablesToDeleteDraftsFrom =
        "orbeon_i_control_text"                                 ::
        (deleteDraftAttachments list "orbeon_form_data_attach") :::
        "orbeon_i_current"                                      ::
        "orbeon_form_data"                                      ::
        Nil

      tablesToDeleteDraftsFrom.foreach { table =>
        doDelete(table, dataPart.documentId, isDraft = true, lastModifiedOpt = None, filenameOpt = None)
      }
    }

    def doForceDelete(dataPart: DataPart): Unit = {

      assert(delete)

      // Force delete, AKA purge, historical data and/or attachments

      req.filename match {
        case None if req.lastModifiedOpt.isEmpty =>
          // For data but missing last modified time
          throw HttpStatusCodeException(StatusCode.BadRequest)
        case None =>
          // For data
          doDelete("orbeon_form_data", dataPart.documentId, isDraft = false, req.lastModifiedOpt, filenameOpt = None)
        case someFilename =>
          // For attachment
          // Here we delete all data matching the document id and filename, regardless of the last modified time
          doDelete("orbeon_form_data_attach", dataPart.documentId, isDraft = false, None, someFilename)
      }
    }

    def doInsert(): StoreResult = {

      val currentTimestamp = new Timestamp(System.currentTimeMillis())

      val includedCols = insertCols(req, reqBodyOpt, delete, versionToSet, currentTimestamp, currentUserOrganization(connection, req))
      val colNames     = includedCols.map(_.name).mkString(", ")
      val colValues    =
        includedCols
          .map(_.placeholder)
          .mkString(", ")

      val insertSql =
        s"""|INSERT INTO $table
            |            ( $colNames  )
            |     VALUES ( $colValues )
            |""".stripMargin

      val cleanups = mutable.ListBuffer.empty[() => Unit]

      val idOpt =
        try {
          Provider.executeUpdateAndReturnGeneratedId(
            connection = connection,
            provider   = req.provider,
            table      = table,
            sql        = insertSql
          ) { ps =>

            // Set parameters in prepared statement for the dynamic values
            includedCols
              .map(_.paramSetter)
              .zipWithIndex
              .foreach { case (paramSetter, index) =>
                cleanups += paramSetter(connection, ps, index + 1)
              }
          }
        } finally {
          cleanups.foreach(cleanup => try cleanup() catch { case NonFatal(_) => })
        }

      StoreResult(idOpt, currentTimestamp.toInstant.some)
    }

    req.dataPart.collect {
      case dataPart if ! req.forAttachment =>
        doDeleteDraftDataAndAttachments(dataPart)
    }

    req.dataPart match {
      case Some(dataPart) if dataPart.forceDelete =>
        doForceDelete(dataPart)
      case _ =>
    }

    val deletingDataDraft = delete && req.dataPart.exists(_.isDraft)
    val forceDelete       = delete && req.dataPart.exists(_.forceDelete)

    if (! deletingDataDraft && ! forceDelete)
      doInsert()
    else
      StoreResult(idOpt = None, lastModifiedOpt = None)
  }

  def change(
    req            : CrudRequest,
    delete         : Boolean
  )(implicit
    externalContext: ExternalContext,
    indentedLogger : IndentedLogger,
    propertySet    : PropertySet

  ): Unit =
    try {
      debug("CRUD: handling change request", List("delete" -> delete.toString, "request" -> req.toString))

      val versionToSet =
        req.version.getOrElse(throw HttpStatusCodeException(StatusCode.BadRequest))

      val appFormVersion = (req.appForm, versionToSet)

      val isFormDefinitionPut =
        req.forFormNotAttachment && ! delete

      val createFlatView: Boolean =
        isFormDefinitionPut                               &&
        req.flatView                                      &&
        Provider.FlatViewSupportedProviders(req.provider) &&
        req.appForm.form != Names.LibraryFormName

      // Cache the request content if we need it for multiple reads (XML form definitions and XML form data).
      // For attachments, stream `req.bodyStreamOpt` directly via `PreparedStatement.setBinaryStream`.
      val reqBodyOpt: Option[RequestReader.Body] =
        (! req.forAttachment)
          .flatOption(req.bodyStreamOpt)
          .map(is => RequestReader.Body(useAndClose(is)(_.readAllBytes())))

    val deletingDataDraft = delete && req.dataPart.exists(_.isDraft)
    val forceDelete       = delete && req.dataPart.exists(_.forceDelete)

    val mightReindex =
      ! req.forAttachment && // https://github.com/orbeon/orbeon-forms/issues/6913
      ! deletingDataDraft && // https://github.com/orbeon/orbeon-forms/issues/8034
      ! forceDelete          // no need to reindex as we only `DELETE` historical data, which is not indexed

    sealed trait ReindexAction
    object ReindexAction {
      sealed trait SomeAction extends ReindexAction { def clearOnly: Boolean }
      case class  FormDefinitionPutNoChange   (formStorageDetails: FormStorageDetails)                                     extends ReindexAction
      case class  FormDefinitionPutWithChanges(formStorageDetails: FormStorageDetails)                                     extends ReindexAction with SomeAction { val clearOnly: Boolean = false } // reindexing of data will be needed
      case object FormDefinitionDelete                                                                                     extends ReindexAction with SomeAction { val clearOnly: Boolean = true  } // don't reindex data, see https://github.com/orbeon/orbeon-forms/issues/6915
      case class  DataPutOrDelete             (documentId: String, newIndexInfoOpt: Option[IndexInfo], clearOnly: Boolean) extends ReindexAction with SomeAction
    }

    def getReindexAction(beforeIndexInfoOpt: Option[IndexInfo]): ReindexAction = {
      assert(mightReindex)
      assert(! req.forAttachment)
      req.dataPart match {
        case None if ! delete =>
          // For `PUT` of form definition, compare the current list of controls to index with the previous list
          // https://github.com/orbeon/orbeon-forms/issues/6914

          // Don't call `Index.indexedControlsXPaths()`, because it opens a connection, and we might already be in a
          // connection, which can lead to nested connections and deadlocks. So we use the form definition document we
          // already have, and compute the indexed controls XPaths from it and update the cache.
          val formDefinitionDoc =
            RequestReader
              .xmlDocument(reqBodyOpt)
              .getOrElse(throw HttpStatusCodeException(StatusCode.BadRequest)) // request must contain parsable XML

          val afterStoreIndexInfo =
            Try(PersistenceMetadataSupport.buildPublishedFormStorageDetails(formDefinitionDoc, appFormVersion._1))
              .getOrElse(throw HttpStatusCodeException(StatusCode.BadRequest)) // can fail only if form definition provided in request is not valid

          if (beforeIndexInfoOpt.map(_.keySet).contains_(afterStoreIndexInfo.indexedControlsXPaths.value.keySet)) {
            debug("CRUD: indexed controls XPaths are the same, skipping reindexing for form definition `PUT`")
            ReindexAction.FormDefinitionPutNoChange(afterStoreIndexInfo)
          } else {
            debug("CRUD: indexed controls XPaths have changed, reindexing for form definition `PUT`")
            ReindexAction.FormDefinitionPutWithChanges(afterStoreIndexInfo)
          }
        case None =>
          // Form definition `DELETE`
          debug("CRUD: reindexing for form definition `DELETE`")
          ReindexAction.FormDefinitionDelete // don't reindex data, see https://github.com/orbeon/orbeon-forms/issues/6915
        case Some(dataPart) =>
          // Data `PUT` or `DELETE` (but not `DELETE` of draft or historical data, see `mightReindex` above)
          debug("CRUD: reindexing for data `PUT` or `DELETE`")
          ReindexAction.DataPutOrDelete(dataPart.documentId, beforeIndexInfoOpt, clearOnly = delete) // don't reindex data if we `DELETE`
      }
    }

    def maybeReindexAfterStore(
      reindexConnectionOpt               : Option[Connection],
      precomputedIndexedControlsXPathsOpt: Option[IndexInfo],
    )(implicit
      propertySet         : PropertySet
    ): Unit =
      if (mightReindex)
        getReindexAction(precomputedIndexedControlsXPathsOpt) match {
          case ReindexAction.FormDefinitionPutNoChange(formStorageDetails) =>
            // Update the cache (e.g. encrypted controls or singleton setting might have changed)
            PersistenceMetadataSupport.updatePublishedFormStorageDetailsCache(appFormVersion._1, FormDefinitionVersion.Specific(appFormVersion._2), formStorageDetails)
            // Avoid reindexing as the list of indexed controls haven't changed
          case otherAction: ReindexAction.SomeAction =>
            // Update the index, whether by clearing it only, or clearing and then reindexing data

            val (whatToReindex, newOrPrecomputedIndexedControlsXPathsOpt) =
              otherAction match {
                case ReindexAction.FormDefinitionPutWithChanges(formStorageDetails) =>
                  // Update the cache with the new indexed controls XPaths
                  PersistenceMetadataSupport.updatePublishedFormStorageDetailsCache(appFormVersion._1, FormDefinitionVersion.Specific(appFormVersion._2), formStorageDetails)
                  (WhatToReindex.DataForForm(appFormVersion), formStorageDetails.indexedControlsXPaths.value.some)
                case ReindexAction.FormDefinitionDelete =>
                  // Invalidate the cache as there is no more form definition
                  // TODO: could there be a race condition between store/read/cache?
                  PersistenceMetadataSupport.maybeInvalidateCachesFor(appFormVersion)
                  (WhatToReindex.DataForForm(appFormVersion), None)
                case ReindexAction.DataPutOrDelete(documentId, someIndexInfo, _) =>
                  (WhatToReindex.DataForDocumentId(documentId, appFormVersion), someIndexInfo)
              }

            val newIndexedControlsXPathsWithAppFormVersionOpt =
              newOrPrecomputedIndexedControlsXPathsOpt.map(appFormVersion -> _)

            withDebug(
              "CRUD: reindexing",
              List(
                "provider"                                 -> req.provider.toString,
                "what"                                     -> whatToReindex.toString,
                "clearOnly"                                -> otherAction.clearOnly.toString,
                "newOrPrecomputedIndexedControlsXPathsOpt" -> newIndexedControlsXPathsWithAppFormVersionOpt.toString,

              )
            ) {
              Index.reindex(
                provider                 = req.provider,
                whatToReindex            = whatToReindex,
                clearOnly                = otherAction.clearOnly,
                reindexConnectionOpt     = reindexConnectionOpt,
                indexedControlsXPathsOpt = newIndexedControlsXPathsWithAppFormVersionOpt
              )
            }
        }

    def findIndexedControlsXPathsIfNeeded: Option[IndexedControlsResult] =
      (isFormDefinitionPut || (mightReindex && req.forData && ! delete))
        .option(Index.indexedControlsXPaths(appFormVersion))

    // Pre-fetch the indexed controls XPaths before opening a database connection, to avoid nested
    // connections when calling `readPublishedFormStorageDetails` during reindex.
    // https://github.com/orbeon/orbeon-forms/issues/7564
    // Also do it for `PUT` of form definition.
    val precomputedIndexedControlsXPathsIfNeeded: Option[IndexInfo] =
      findIndexedControlsXPathsIfNeeded
        .flatMap {
          case IndexedControlsResult.Success(v) => Some(v)
          case IndexedControlsResult.Failure(t) => throw t
          case IndexedControlsResult.NotFound   => None
        }

    // `true` if request is for a singleton form's XML data creation `PUT`. This doesn't apply to drafts: when editing
    // existing data, the first draft doesn't have a row yet, but the search finds the existing data.
    val allowCreateOnlyIfSearchEmpty =
      req.forData                      &&
      ! req.dataPart.exists(_.isDraft) &&
      ! delete                         &&
      req.existingRow.isEmpty          &&
      req.singleton.getOrElse(false)

    // Update database
    val storeResult =
      if (allowCreateOnlyIfSearchEmpty) {
        // https://github.com/orbeon/orbeon-forms/issues/7164
        try {
          RelationalUtils.withConnection(req.provider) { connection =>

            connection.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE)

            val (_, counts) = SearchLogic.doSearch(
              request = SearchRequest(
                provider            = req.provider,
                appForm             = req.appForm,
                version             = req.version.map(FormDefinitionVersion.Specific.apply).getOrElse(FormDefinitionVersion.Latest),
                credentials         = req.credentials,
                isInternalAdminUser = false,
                pageSize            = 1,
                pageNumber          = 1,
                queries             = Nil,
                drafts              = Drafts.ExcludeDrafts,
                freeTextSearch      = None,
                anyOfOperations     = None
              ),
              connectionOpt = Some(connection)
            )
            if (counts.total > 0)
              throw HttpStatusCodeException(StatusCode.Conflict)

            val storeResult = store(connection, req, reqBodyOpt, delete, versionToSet)
            maybeReindexAfterStore(Some(connection), precomputedIndexedControlsXPathsIfNeeded)
            storeResult
          }
        } catch {
          case _: java.sql.SQLException =>
            // See https://github.com/orbeon/orbeon-forms/issues/7164
            // If we get an error with `allowCreateOnlyIfSearchEmpty == true` we assume that it is a conflict.
            // Can we do better?
            throw HttpStatusCodeException(StatusCode.Conflict)
        }
      } else if (req.forData) {
        // We must reindex only the data for a single document, so do it in the same transaction
        RelationalUtils.withConnection(req.provider) { connection =>
          val storeResult = store(connection, req, reqBodyOpt, delete, versionToSet)
          maybeReindexAfterStore(Some(connection), precomputedIndexedControlsXPathsIfNeeded)
          storeResult
        }
      } else {
        // Other cases: form definition `PUT` and `DELETE`, form definition attachment `PUT` and `DELETE`
        val storeResult =
          RelationalUtils.withConnection(req.provider) { connection =>
            store(connection, req, reqBodyOpt, delete, versionToSet)
          }
        maybeReindexAfterStore(None, precomputedIndexedControlsXPathsIfNeeded)
        storeResult
    }

    if (createFlatView)
      doCreateFlatView(req, reqBodyOpt, versionToSet)

    val httpResponse = externalContext.getResponse

    // Inform caller of the form definition version used
    httpResponse.setHeader(OrbeonFormDefinitionVersion, versionToSet.toString)
    // Inform caller of the last modified time of the resource
    //
    // This is compatible with RFC7231, see sections 6.3.2, 6.3.5, and 7.2. But note that here we return the last
    // known modified time associated with the resource, which for a `PUT` is definitely correct, however in the case
    // of a `DELETE` this means the date the resource was *marked* as deleted. We could argue that this should return
    // the last modified time of the resource when it was extant. However, for our callers (purge API), it is
    // necessary to know the last modified time of the resource when it was marked as deleted, so we return that.
    //
    // This is currently `None` for a force `DELETE`, but we could also try to return the information in that case,
    // although we don't have a use for it at the moment.
    storeResult.lastModifiedOpt.foreach { lastModified =>
      httpResponse.setHeader(Headers.LastModified,       DateUtils.formatRfc1123DateTimeGmt(lastModified))
      httpResponse.setHeader(Headers.OrbeonLastModified, DateUtils.formatIsoDateTimeUtc(lastModified))
    }

    if (req.forDataNotAttachment) {
      for {
        id           <- storeResult.idOpt
        lastModified <- storeResult.lastModifiedOpt
      } {
        httpResponse.setHeader(
          Headers.ETag,
          ETag.eTag(tableName = SqlSupport.tableName(req), id = id, lastModified = lastModified)
        )
      }
    }

    // "If the target resource does not have a current representation and the PUT successfully creates one, then the
    // origin server MUST inform the user agent by sending a 201 (Created) response. If the target resource does have
    // a current representation and that representation is successfully modified in accordance with the state of the
    // enclosed representation, then the origin server MUST send either a 200 (OK) or a 204 (No Content) response to
    // indicate successful completion of the request." (https://www.rfc-editor.org/rfc/rfc9110#name-put)
    httpResponse.setStatus(
      if (delete)
        StatusCode.NoContent
      else if (req.existingRow.isDefined)
        StatusCode.NoContent
      else
        StatusCode.Created
    )
    } finally {
      req.bodyStreamOpt.foreach(is => runQuietly(is.close()))
    }

  private def doCreateFlatView(
    req            : CrudRequest,
    reqBodyOpt     : Option[RequestReader.Body],
    versionToSet   : Int
  )(implicit
    externalContext: ExternalContext,
    indentedLogger : IndentedLogger,
    propertySet    : PropertySet
  ): Unit =
    withDebug("CRUD: creating flat view") {
      RelationalUtils.withConnection(req.provider) { connection =>

        val prefixesInMainViewColumnNames = FormRunner.providerPropertyAsBoolean(
          req.provider.entryName,
          "flat-view.prefixes-in-main-view-column-names",
          default = true
        )

        val maxIdentifierLength = FormRunner.providerPropertyAsInteger(
          req.provider.entryName,
          "flat-view.max-identifier-length",
          default = FlatView.CompatibilityMaxIdentifierLength
        )

        FlatView.createFlatViews(req, reqBodyOpt, versionToSet, connection, prefixesInMainViewColumnNames, maxIdentifierLength)
      }
    }
}
