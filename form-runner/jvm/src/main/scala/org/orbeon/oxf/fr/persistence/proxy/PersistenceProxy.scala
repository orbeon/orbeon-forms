/**
 * Copyright (C) 2019 Orbeon, Inc.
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
package org.orbeon.oxf.fr.persistence.proxy

import io.circe.Encoder
import io.circe.syntax.*
import org.log4s
import org.orbeon.connection.{ConnectionResult, StreamedContent}
import org.orbeon.io.IOUtils
import org.orbeon.oxf.common.OXFException
import org.orbeon.oxf.controller.{Authorizer, NativeRoute}
import org.orbeon.oxf.externalcontext.*
import org.orbeon.oxf.externalcontext.ExternalContext.{Request, Response}
import org.orbeon.oxf.fr.*
import org.orbeon.oxf.fr.FormRunnerPersistence.*
import org.orbeon.oxf.fr.permission.*
import org.orbeon.oxf.fr.permission.PermissionsAuthorization.findCurrentCredentialsFromSession
import org.orbeon.oxf.fr.persistence.PersistenceMetadataSupport
import org.orbeon.oxf.fr.persistence.api.PersistenceApi
import org.orbeon.oxf.fr.persistence.proxy.PersistenceProxyPermissions.ResponseHeaders
import org.orbeon.oxf.fr.persistence.relational.form.FormProxyLogic
import org.orbeon.oxf.fr.persistence.relational.index.status.Backend
import org.orbeon.oxf.http.*
import org.orbeon.oxf.http.Headers.*
import org.orbeon.oxf.pipeline.api.PipelineContext
import org.orbeon.oxf.processor.generator.RequestGenerator
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.*
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.PathUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.NodeInfoFactory.elementInfo
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xml.{ElementFilterXMLReceiver, ParserConfiguration, TransformerUtils, XMLParsing}
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.NodeConversions.elemToNodeInfo
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.RelevanceHandling
import org.orbeon.xforms.RelevanceHandling.*

import java.io.{ByteArrayInputStream, ByteArrayOutputStream, InputStream, OutputStream}
import java.net.URI
import java.nio.charset.StandardCharsets
import javax.xml.transform.stream.StreamResult
import scala.annotation.tailrec
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal
import scala.util.{Failure, Success, Try}


/**
 * The persistence proxy processor:
 *
 * - proxies GET, PUT, DELETE and POST to the appropriate persistence implementation
 * - sets persistence implementation headers
 * - calls all active persistence implementations to aggregate form metadata
 */
object PersistenceProxyRoute extends NativeRoute {

  import PersistenceProxy.*

  def process()(implicit pc: PipelineContext, ec: ExternalContext): Unit = {
    implicit val propertySet   : PropertySet    = CoreCrossPlatformSupport.properties
    implicit val indentedLogger: IndentedLogger = new IndentedLogger(PersistenceProxy.Logger)
    proxyRequest(ec.getRequest, ec.getResponse)
  }
}

private[persistence] object PersistenceProxy extends FormProxyLogic {

  val RawDataFormatVersion           = "raw"
  val AllowedDataFormatVersionParams = Set() ++ (DataFormatVersion.values map (_.entryName)) + RawDataFormatVersion

  val SupportedMethods               = Set[HttpMethod](HttpMethod.GET, HttpMethod.HEAD, HttpMethod.DELETE, HttpMethod.PUT, HttpMethod.POST, HttpMethod.LOCK, HttpMethod.UNLOCK)
  val GetOrPutMethods                = Set[HttpMethod](HttpMethod.GET, HttpMethod.PUT)
  private val HashHeadersLower       = Set(OrbeonHashAlgorithm.toLowerCase, OrbeonHashValue.toLowerCase)

  val Logger: log4s.Logger = LoggerFactory.createLogger(PersistenceProxy.getClass)

  case class OutgoingRequest(
    method : HttpMethod,
    headers: Map[String, List[String]]
  )

  private[persistence] object OutgoingRequest {
    def apply(request: Request): OutgoingRequest =
      OutgoingRequest(
        request.getMethod,
        headersFromRequest(request)
      )

    def headersFromRequest(request: Request): Map[String, List[String]] =
      request.getHeaderValuesMap.asScala.view.mapValues(_.toList).toMap
  }

  sealed trait VersionAction
  private object VersionAction {
    case class  Reject                (reason: String)              extends VersionAction
    case class  AcceptForData         (v: Option[Version.Specific]) extends VersionAction
    case class  AcceptAndUseForForm   (v: Version.Specific)         extends VersionAction
    case class  HeadDataForFormGetOnly(v: Version.ForDocument)      extends VersionAction
    case object LatestForm                                          extends VersionAction
    case object NextForFormPutOnly                                  extends VersionAction
    case object Ignore                                              extends VersionAction
  }

  private val VersionActionMap: Map[HttpMethod, Map[FormOrData, Version => VersionAction]] = Map(
    HttpMethod.GET -> Map(
      FormOrData.Form ->
        {
          case v @ Version.ForDocument(_, _) => VersionAction.HeadDataForFormGetOnly(v) // only for this case
          case     Version.Unspecified       => VersionAction.LatestForm
          case v @ Version.Specific(_)       => VersionAction.AcceptAndUseForForm(v)
          case     Version.Next              => VersionAction.Reject("form GET for next version")
        },
      FormOrData.Data ->
        {
          case     Version.ForDocument(_, _) => VersionAction.Reject("data GET for document version")
          case     Version.Unspecified       => VersionAction.AcceptForData(None)
          case v @ Version.Specific(_)       => VersionAction.AcceptForData(Some(v))
          case     Version.Next              => VersionAction.Reject("data GET for next version")
        }
    ),
    HttpMethod.PUT -> Map(
      FormOrData.Form ->
        {
          case     Version.ForDocument(_, _) => VersionAction.Reject("form PUT for document version")
          case     Version.Unspecified       => VersionAction.LatestForm
          case v @ Version.Specific(_)       => VersionAction.AcceptAndUseForForm(v)
          case     Version.Next              => VersionAction.NextForFormPutOnly // only for this case
        },
      FormOrData.Data ->
        {
          case     Version.ForDocument(_, _) => VersionAction.Reject("data PUT for document version")
          case     Version.Unspecified       => VersionAction.AcceptForData(None)
          case v @ Version.Specific(_)       => VersionAction.AcceptForData(Some(v))
          case     Version.Next              => VersionAction.Reject("data PUT for next version")
        }
    ),
    HttpMethod.DELETE -> Map(
      FormOrData.Form ->
        {
          case     Version.ForDocument(_, _) => VersionAction.Reject("form DELETE for document version")
          case     Version.Unspecified       => VersionAction.LatestForm
          case v @ Version.Specific(_)       => VersionAction.AcceptAndUseForForm(v)
          case     Version.Next              => VersionAction.Reject("form DELETE for next version")
        },
      FormOrData.Data ->
        {
          case     Version.ForDocument(_, _) => VersionAction.Reject("data DELETE for document version")
          case     Version.Unspecified       => VersionAction.AcceptForData(None)
          case v @ Version.Specific(_)       => VersionAction.AcceptForData(Some(v))// could disallow (used to)
          case     Version.Next              => VersionAction.Reject("data DELETE for next version")
        }
    ),
    HttpMethod.LOCK -> Map(
      FormOrData.Form -> (_ => VersionAction.Ignore),
      FormOrData.Data -> (_ => VersionAction.Ignore),
    ),
    HttpMethod.UNLOCK -> Map(
      FormOrData.Form -> (_ => VersionAction.Ignore),
      FormOrData.Data -> (_ => VersionAction.Ignore),
    )
  )

  // TODO: Could just pass `ec` and no separate `request`/`response`
  // Proxy the request to the appropriate persistence implementation
  def proxyRequest(
    request        : Request,
    response       : Response
  )(implicit
    propertySet    : PropertySet,
    externalContext: ExternalContext,
    indentedLogger : IndentedLogger
  ): Unit = {

    import HttpMethod.{DELETE, GET, POST}

    (request.getMethod, request.getRequestPath) match {
      case (_,      FormPath(path, app, form, _))                                 => proxyRequest               (request, response, AppForm(app, form), FormOrData.Form, isDraft = false,                  None          , path)
      case (_,      DataPath(path, app, form, dataOrDraft, documentId, filename)) => proxyRequest               (request, response, AppForm(app, form), FormOrData.Data, isDraft = dataOrDraft == "draft", Some(filename), path, Some(documentId))
      case (DELETE, DataCollectionPath(_, app, form))                             => BatchDelete.process        (request, response, AppForm(app, form))
      case (POST,   SearchPath(path, app, form))                                  => proxySimpleRequest         (request, response, AppForm(app, form), FormOrData.Data, path)
      case (POST,   ReEncryptAppFormPath(path, app, form))                        =>
        if (
          Authorizer.authorizedWithToken(externalContext) &&
          FormRunner.hasAnyConfiguredFormsAdminOrFormBuilderRoles() &&
          ! FormRunner.hasFormsAdminPermissionForAppForm(app, form)
        )
          throw HttpStatusCodeException(StatusCode.Forbidden)
        proxySimpleRequest(request, response, AppForm(app, form), FormOrData.Data, path)
      case (GET,    HistoryPath(path, app, form, _, _))                           => proxySimpleRequest         (request, response, AppForm(app, form), FormOrData.Data, path)
      case (POST,   DistinctValuesPath(path, app, form))                          => proxySimpleRequest         (request, response, AppForm(app, form), FormOrData.Data, path)
      case (_,      DistinctAppsPath())                                           => proxyDistinctApps          (request, response)
      case (_,      DistinctFormsPath(app))                                       => proxyDistinctForms         (request, response, Option(app))
      case (_,      DistinctVersionsPath(app, form))                              => proxyDistinctVersions      (request, response, app, form)
      case (_,      PublishedFormsMetadataPath(_, app, form))                     => proxyPublishedFormsMetadata(request, response, AppFormOpt(Option(app), Option(form)))
      case (GET,    ReindexPath(null, null))                                      => proxyReindex               (request, response, None)
      case (POST,   ReindexPath(app, form))                                       => proxyReindex               (request, response, AppForm(Option(app), Option(form)))
      case (GET,    ReEncryptStatusPath)                                          => proxyReEncryptStatus       (request, response)
      case (m,      VerifyEncryptionPath) if m == GET || m == POST                => proxyVerifyEncryption      (request, response)
      case (_,      incomingPath)                                                 => throw new OXFException(s"Unsupported path: $incomingPath") // TODO: bad request?
    }
  }

  // TODO: test
  private def proxySimpleRequest(
    request       : Request,
    response      : Response,
    appForm       : AppForm,
    formOrData    : FormOrData, // for finding the provider
    path          : String
  )(implicit
    propertySet   : PropertySet,
    indentedLogger: IndentedLogger
  ): Unit = {

    val (persistenceBaseURL, outgoingPersistenceHeaders) =
      getPersistenceURLHeaders(appForm, formOrData)

    val serviceURI = PathUtils.appendQueryString(
      persistenceBaseURL.dropTrailingSlash + PathUtils.encodePath(path),
      PathUtils.encodeQueryString(request.parameters)
    )

    // Proxy the request body
    val (bodyContentOpt, _) =
      bodyContent(
        request          = request,
        isDataXmlRequest = false,
        isFormBuilder    = false,
        appForm          = appForm,
        encrypt          = false
      )

    // Proxy the version header
    val incomingVersionHeaderOpt =
      request.getFirstHeaderIgnoreCase(Version.OrbeonFormDefinitionVersion)

    val outgoingVersionHeaderOpt =
      incomingVersionHeaderOpt.map(v => Version.OrbeonFormDefinitionVersion -> v)

    proxyRequestImpl(
      proxyEstablishConnection(
        OutgoingRequest(request),
        bodyContentOpt,
        serviceURI,
        outgoingPersistenceHeaders ++ outgoingVersionHeaderOpt
      ),
      request,
      response,
      Nil,
      None
    )
  }

  // Proxy the request depending on app/form name and whether we are accessing form or data
  private def proxyRequest(
    request        : Request,
    response       : Response,
    appForm        : AppForm,
    formOrData     : FormOrData,
    isDraft        : Boolean,
    filename       : Option[String],
    path           : String,
    documentIdOpt  : Option[String] = None
  )(implicit
    propertySet    : PropertySet,
    externalContext: ExternalContext,
    indentedLogger : IndentedLogger
  ): Unit = {

    val isDataXmlRequest    = formOrData == FormOrData.Data && filename.contains(DataXml)
    val isFormBuilder       = appForm == AppForm.FormBuilder
    val isFormConfiguration = appForm == AppForm.FormConfiguration
    val isAttachment        = ! isDataXmlRequest && filename.isDefined

    if (
      isFormConfiguration &&
      Authorizer.authorizedWithToken(externalContext) &&
      ! PersistenceMetadataSupport.isInternalAdminUser(request.getFirstParamAsString) &&
      ! FormRunner.isConfigurationAuthorized
    ) {
      throw HttpStatusCodeException(StatusCode.Forbidden)
    }

    // Throws if there is an incompatibility
    checkDataFormatVersionIfNeeded(indentedLogger, request, appForm, isDataXmlRequest)

    // Get persistence implementation target URL and configuration headers
    //
    // Headers example:
    //
    // - `Orbeon-Versioning` -> true
    // - `Orbeon-Reencrypt`  -> true
    // - `Orbeon-Reindex`    -> true
    // - `Orbeon-Lease`      -> true
    // - `Orbeon-Datasource` -> mysql
    val (persistenceBaseURL, outgoingPersistenceHeaders) = getPersistenceURLHeaders(appForm, formOrData)

    val isVersioningSupported = FormRunner.isFormDefinitionVersioningSupported(appForm.app, appForm.form)

    def buildServiceUri(path: String): String =
      PathUtils.appendQueryString(
        persistenceBaseURL.dropTrailingSlash + PathUtils.encodePath(path),
        PathUtils.encodeQueryString(request.parameters)
      )
    val serviceUri           = buildServiceUri(path)

    // TODO: what about permissions for the attachments? is that a thing?
    val (cxrOpt, effectiveFormDefinitionVersionOpt, responseHeadersOpt) =
      request.getMethod match {
        case crudMethod: HttpMethod.CrudMethod
          if formOrData == FormOrData.Form && filename.isEmpty || formOrData == FormOrData.Data && filename.isDefined =>

          // Do not move this outside of the match/case, as it might lead to trying to deserialize 'all' as a Version
          // instead of a SearchVersion, which will lead to an exception (see #6017)
          val incomingVersion =
            Version(
              documentId = request.getFirstHeaderIgnoreCase(Version.OrbeonForDocumentId), // this gets precedence
              isDraft    = request.getFirstHeaderIgnoreCase(Version.OrbeonForDocumentIsDraft),
              version    = request.getFirstHeaderIgnoreCase(Version.OrbeonFormDefinitionVersion),
            )

          // CRUD operations on form definitions or data

          val versionAction =
            VersionActionMap.getOrElse(
              if (crudMethod == HttpMethod.HEAD) HttpMethod.GET else crudMethod,
              throw HttpStatusCodeException(StatusCode.MethodNotAllowed)
            ).getOrElse(
              formOrData,
              throw HttpStatusCodeException(StatusCode.InternalServerError)
            )(incomingVersion)

          val incomingTokenOpt = request.getFirstParamAsString(FormRunner.AccessTokenParam)

          def queryForToken: List[(String, String)] =
            incomingTokenOpt
              .flatMap(_.trimAllToOpt)
              .map(FormRunner.AccessTokenParam ->).toList

          def throw400ForUnsupportedVersion(v: Int): Nothing = {
            indentedLogger.logInfo("", s"400 Bad Request: request for version $v, but versioning not supported")
            throw HttpStatusCodeException(StatusCode.BadRequest)
          }

          versionAction match {
            case VersionAction.Reject(reason) =>
              indentedLogger.logInfo("", s"400 Bad Request: $reason")
              throw HttpStatusCodeException(StatusCode.BadRequest)
            case VersionAction.AcceptAndUseForForm(v) =>

              if (! isVersioningSupported && v.version != 1)
                throw400ForUnsupportedVersion(v.version)

              val responseHeadersOpt =
                connectToObtainHeadersAndCheckPreconditionsPutOrDelete(
                  request                     = OutgoingRequest(request),
                  serviceUri                  = serviceUri,
                  outgoingPersistenceHeaders  = outgoingPersistenceHeaders,
                  specificIncomingVersionOpt  = Some(v.version),
                  queryForToken               = queryForToken,
                  mustFilterVersioningHeaders = false
                )._2

              (None, Some(v.version), responseHeadersOpt)

            case VersionAction.AcceptForData(vOpt) =>

              if (! isVersioningSupported)
                vOpt.foreach { v =>
                  if (v.version != 1)
                    throw400ForUnsupportedVersion(v.version)
                }

              val (cxrOpt, effectiveFormDefinitionVersion, responseHeadersOpt) =
                connectToObtainHeadersAndCheckPreconditions(
                  request                    = OutgoingRequest(request),
                  serviceUri                 = serviceUri,
                  outgoingPersistenceHeaders = outgoingPersistenceHeaders,
                  specificIncomingVersionOpt = vOpt.map(_.version),
                  queryForToken              = queryForToken
                )

              val responseHeadersForPermissionsOpt =
                if (isAttachment && ! PersistenceApi.isForceDelete(request, alsoMatchHead = false)) {
                  // Always use username/groupname from data.xml to determine permissions on attachments if not force-deleting
                  val dataXmlPath = path.substring(0, path.lastIndexOf('/') + 1) + DataXml
                  val dataXmlServiceUri = buildServiceUri(dataXmlPath)
                  val dataResult = connectToObtainHeadersAndCheckPreconditions(
                    request                    = OutgoingRequest(request),
                    serviceUri                 = dataXmlServiceUri,
                    outgoingPersistenceHeaders = outgoingPersistenceHeaders,
                    specificIncomingVersionOpt = vOpt.map(_.version),
                    queryForToken              = queryForToken
                  )
                  dataResult._3
                } else {
                  responseHeadersOpt
                }

              // 2024-07-23: Here, we read the form permissions by calling `/fr/service/persistence/form`, then we
              // extract the `<permissions>` element if any, and obtain a `Permissions` object. I wondered why we
              // couldn't just use the `operations` attribute from the form metadata, and the answer is that we have
              // two ways of obtaining operations: one "without data" (see `authorizedOperationsForNoData()`), and one
              // with data. The latter is used here, and it requires the availability of the `<permissions>` element.
              val operations =
                try {
                  val formPermissions =
                    PersistenceMetadataSupport.readFormPermissionsMaybeWithAdminSupport(
                      PersistenceMetadataSupport.isInternalAdminUser(request.getFirstParamAsString),
                      appForm,
                      FormDefinitionVersion.Specific(effectiveFormDefinitionVersion)
                    )

                  PersistenceProxyPermissions.findAuthorizedOperationsOrThrow(
                    formPermissions    = formPermissions,
                    credentialsOpt     = findCurrentCredentialsFromSession,
                    crudMethod         = crudMethod,
                    appFormVersion     = (appForm, effectiveFormDefinitionVersion),
                    documentId         = documentIdOpt.getOrElse(throw new IllegalArgumentException), // for data there must be a `documentId`,
                    incomingTokenOpt   = incomingTokenOpt,
                    responseHeadersOpt = responseHeadersForPermissionsOpt, // `None` in case of non-existing data,
                    isAttachment       = isAttachment
                  )
                } catch {
                  case NonFatal(t) =>
                    // We must close any `ConnectionResult` if permissions are not ok
                    cxrOpt.foreach(_.close())
                    throw t
                }

              response.setHeader(
                FormRunnerPersistence.OrbeonOperations,
                Operations.serialize(operations, normalized = true).mkString(" ")
              )

              (cxrOpt, Some(effectiveFormDefinitionVersion), responseHeadersOpt)

            case VersionAction.HeadDataForFormGetOnly(v) =>

              // Create path directly to the correct provider so we avoid a callback to the proxy through the PFC
              val (persistenceBaseUrl, dataOutgoingPersistenceHeaders) = getPersistenceURLHeaders(appForm, FormOrData.Data)

              val dataServiceUri =
                PathUtils.recombineQuery(
                  persistenceBaseUrl.dropTrailingSlash                                                      ::
                    "crud"                                                                                  ::
                    FormRunner.createFormDataBasePathNoPrefix(appForm, None, v.isDraft, Some(v.documentId)) ::
                    DataXml                                                                                 ::
                    Nil mkString "/",
                  queryForToken
                )

              // This can throw if the connection fails (it is usually internal but can be external)
              // This can throw an `HttpStatusCodeException`, including for a 404
              val (cxr, effectiveFormDefinitionVersion, responseHeaders) =
                connectToObtainResponseHeadersAndCheckVersionGetOrHead(
                  request                    = OutgoingRequest(HttpMethod.HEAD, filterVersioningHeaders(OutgoingRequest.headersFromRequest(request))),
                  serviceUri                 = dataServiceUri,
                  outgoingPersistenceHeaders = dataOutgoingPersistenceHeaders,
                  specificIncomingVersionOpt = None
                )

              IOUtils.useAndClose(cxr)(identity)

              (None, Some(effectiveFormDefinitionVersion), Some(responseHeaders))
            case VersionAction.LatestForm if ! isVersioningSupported =>
              (None, Some(1), None)
            case VersionAction.NextForFormPutOnly if ! isVersioningSupported =>
              indentedLogger.logInfo("", s"400 Bad Request: request for next version and versioning not supported")
              throw HttpStatusCodeException(StatusCode.BadRequest)
            case VersionAction.NextForFormPutOnly =>
              PersistenceMetadataSupport.readLatestVersion(appForm) match {
                case Some(versionFromMetadata) =>
                  // There is at least one published form, and we will create the next version. We don't need to do a
                  // `HEAD` on this form, since it doesn't exist: either it was never created in the database, or it
                  // was but was deleted, in which case it is ok to start over with a new creator, etc. This behavior
                  // might be different from when we were reading the `existingRow` in the provider upon `PUT`.
                  (None, Some(versionFromMetadata + 1), None)
                case None =>
                  // No form published, start with 1
                  (None, Some(1), None)
              }
            case VersionAction.LatestForm =>
              PersistenceMetadataSupport.readLatestVersion(appForm) match {
                case Some(versionFromMetadata) if crudMethod == HttpMethod.GET || crudMethod == HttpMethod.HEAD =>
                  // There is at least one published form
                  // We now know the version and return it, but we let the rest of the proxying happen further below
                  (None, Some(versionFromMetadata), None)
                case Some(versionFromMetadata) =>
                  // There is at least one published form
                  // We need to obtain the response headers which tell us the existing metadata, so that we can pass
                  // it down to the provider, so that the `PUT`/`DELETE` can propagate the metadata.

                  val (persistenceBaseUrl, dataOutgoingPersistenceHeaders) = getPersistenceURLHeaders(appForm, FormOrData.Form)

                  val serviceUri =
                    PathUtils.recombineQuery(
                      persistenceBaseUrl.dropTrailingSlash                             ::
                        "crud"                                                         ::
                        FormRunner.createFormDefinitionBasePathNoPrefix(appForm, None) ::
                        FormXhtml                                                      ::
                        Nil mkString "/",
                      queryForToken
                    )

                  val outgoingVersionHeader =
                    Version.OrbeonFormDefinitionVersion -> versionFromMetadata.toString

                  val (cxr, _, responseHeaders) =
                    connectToObtainResponseHeadersAndCheckVersionGetOrHead(
                      request                    = OutgoingRequest(HttpMethod.HEAD, filterVersioningHeaders(OutgoingRequest.headersFromRequest(request))),
                      serviceUri                 = serviceUri,
                      outgoingPersistenceHeaders = dataOutgoingPersistenceHeaders + outgoingVersionHeader,
                      specificIncomingVersionOpt = Some(versionFromMetadata)
                    )

                  IOUtils.useAndClose(cxr)(identity)

                  (None, Some(versionFromMetadata), Some(responseHeaders))
                case None =>
                  // No form published, start with 1
                  (None, Some(1), None)
              }
            case VersionAction.Ignore =>
              (None, None, None)
          }
        case _ =>
          (None, None, None)
      }

    def maybeMigrateFormDefinition: Option[(InputStream, OutputStream) => Unit] =
      request.getFirstParamAsString(FormDefinitionFormatVersionName).map(DataFormatVersion.withName) map { dstVersion =>
        Transforms.migrateFormDefinition(
          dstVersion,
          appForm
        )
      }

    val responseTransforms =
      if (formOrData == FormOrData.Data && request.getMethod == HttpMethod.GET) {
        if (isDataXmlRequest && ! isFormBuilder && ! isFormConfiguration) {

          // Prune non-relevant nodes, if we're asked to do it
          // https://doc.orbeon.com/form-runner/apis/persistence-api/crud#url-parameters
          val removeNonRelevantTransform = {
            val nonrelevantParamValue      = request.getFirstParamAsString(NonRelevantName)
            val requestedRelevanceHandling = nonrelevantParamValue.flatMap(RelevanceHandling.withNameLowercaseOnlyOption)
            requestedRelevanceHandling match {
              case Some(Keep)      | None => None
              case Some(Remove)           => Some(parsePruneAndSerializeXmlData _)
              case Some(r @ Empty)        => throw new UnsupportedOperationException(s"${r.entryName}")
            }
          }

          // Decrypt data
          val decryptTransform = Some(FieldEncryption.decryptDataXmlTransform _)

          List(removeNonRelevantTransform, decryptTransform).flatten

        } else if (isDataXmlRequest && isFormBuilder) {
          maybeMigrateFormDefinition.toList
        } else if (isDataXmlRequest && isFormConfiguration) {
          Nil
        } else {
          // Decrypt attachment if we're told to do so
          filename.isDefined.flatList {
            val decryptHeader     = request.getFirstHeaderIgnoreCase(FormRunnerPersistence.OrbeonDecryptHeader)
            val isEncryptedAtRest = decryptHeader.contains(true.toString)
            isEncryptedAtRest.list(FieldEncryption.decryptAttachmentTransform _)
          }
        }
      } else if (formOrData == FormOrData.Form && request.getMethod == HttpMethod.GET) {
        maybeMigrateFormDefinition.toList
      } else {
        Nil
      }

    val outgoingVersionHeaderOpt =
      effectiveFormDefinitionVersionOpt.map(v => Version.OrbeonFormDefinitionVersion -> v.toString)

    // https://github.com/orbeon/orbeon-forms/issues/5741
    val existingFormOrDataHeaders =
      responseHeadersOpt.map(ResponseHeaders.toHeaders).getOrElse(Nil)
    
    if (
      request.getMethod == HttpMethod.PUT &&
      isAttachment &&
      responseHeadersOpt.isDefined
    ) {
      // Drain the request body before returning so HTTP/2 clients don't stall on flow control or receive RST_STREAM
      IOUtils.copyStreamAndClose(request.getInputStream, OutputStream.nullOutputStream())
      // Don't create a duplicate if the attachment already exists
      response.setStatus(StatusCode.NoContent)
    } else {

      val (bodyContentOpt, didEncrypt) =
        bodyContent(
          request          = request,
          isDataXmlRequest = isDataXmlRequest,
          isFormBuilder    = isFormBuilder,
          appForm          = appForm,
          encrypt          = formOrData match {
            case FormOrData.Form                                         => false // don't encrypt form definitions
            case FormOrData.Data if isFormBuilder || isFormConfiguration => false // don't encrypt Form Builder or Configuration form data
            case FormOrData.Data                                         => true
          }
        )

      // Don't forward plaintext hash headers when encrypting an attachment (#7192)
      val outgoingRequest =
        if (isAttachment && didEncrypt)
          OutgoingRequest(
            request.getMethod,
            OutgoingRequest.headersFromRequest(request).view.filterKeys(k => ! HashHeadersLower(k.toLowerCase)).toMap
          )
        else
          OutgoingRequest(request)

      def establishConnection(bodyContent: Option[StreamedContent]): ConnectionResult = {
        val passSingletonHeader = isDataXmlRequest && request.getMethod == HttpMethod.PUT
        val singletonHeaderOpt  = passSingletonHeader.flatOption(getSingletonHeader(appForm, effectiveFormDefinitionVersionOpt))
        val allHeaders          =
          outgoingPersistenceHeaders ++
          outgoingVersionHeaderOpt   ++
          singletonHeaderOpt         ++
          existingFormOrDataHeaders

        proxyEstablishConnection(
          outgoingRequest,
          bodyContent,
          serviceUri,
          allHeaders
        )
      }

      lazy val attachmentsProviderCxrOpt: Option[ConnectionResult] =
        attachmentsProviderCxr(
          isAttachment,
          outgoingRequest,
          appForm,
          formOrData,
          path,
          bodyContentOpt,
          outgoingVersionHeaderOpt
        )

      if (request.getMethod == HttpMethod.GET && isAttachment && findAttachmentsProvider(appForm, formOrData).isDefined) {
        // For reading an attachment with an attachment provider: only call the attachment provider if relational
        // doesn't return a body
        val cxr                    = cxrOpt.getOrElse(establishConnection(bodyContentOpt)) // `bodyContentOpt == None` for GET
        val useAttachmentsProvider = StatusCode.isSuccessCode(cxr.statusCode) && ! cxr.hasContent
        proxyRequestImpl(cxr, request, response, responseTransforms, useAttachmentsProvider.flatOption(attachmentsProviderCxrOpt))
      } else {
        // For all other cases: establish attachments provider connection upfront
        val useBodyContentOpt = ! (attachmentsProviderCxrOpt.isDefined && request.getMethod == HttpMethod.PUT)
        val cxr               = cxrOpt.getOrElse(establishConnection(useBodyContentOpt.flatOption(bodyContentOpt)))
        proxyRequestImpl(cxr, request, response, responseTransforms, attachmentsProviderCxrOpt)
      }

      // The following logic matches the logic for attachment deletion found in CreateUpdateDelete
      if (
        Set[HttpMethod](HttpMethod.DELETE, HttpMethod.POST, HttpMethod.PUT).contains(request.getMethod) &&
        formOrData == FormOrData.Data                                                                   &&
        ! isAttachment                                                                                  &&
        (! isDraft || request.getMethod == HttpMethod.DELETE)                                           &&
        StatusCode.isSuccessCode(response.getStatus)
      ) {
        // Delete filesystem/S3 draft attachments if needed
        val deleteDraftsCxrOpt = deleteAttachmentsProviderDraftsCxr(
          request,
          appForm,
          formOrData,
          documentIdOpt,
          outgoingVersionHeaderOpt
        )

        for {
          deleteDraftsCxr <- deleteDraftsCxrOpt
          if ! StatusCode.isSuccessCode(deleteDraftsCxr.statusCode)
        } {
          indentedLogger.logError("", s"${deleteDraftsCxr.statusCode}: Failed to delete draft attachments")
          response.setStatus(deleteDraftsCxr.statusCode)
        }
      }
    }
  }

  private def bodyContent(
    request         : Request,
    isDataXmlRequest: Boolean,
    isFormBuilder   : Boolean,
    appForm         : AppForm,
    encrypt         : Boolean
  )(implicit
    indentedLogger  : IndentedLogger,
    propertySet     : PropertySet
  ): (Option[StreamedContent], Boolean) =
    if (HttpMethod.HttpMethodsWithRequestBody(request.getMethod)) {
      val withEncryptionOpt =
        encrypt.flatOption {
          FieldEncryption.encryptDataIfNecessary(
            request,
            appForm,
            isDataXmlRequest
          )
        }

      val (bodyInputStream, bodyContentLength) =
        withEncryptionOpt.getOrElse(request.getInputStream -> request.contentLengthOpt)

      Some(
        StreamedContent(
          bodyInputStream,
          Option(request.getContentType),
          bodyContentLength,
          None
        )
      ) -> withEncryptionOpt.isDefined
    } else {
      None -> false
    }

  private def getSingletonHeader(
    appForm                 : AppForm,
    formDefinitionVersionOpt: Option[Int]
  )(implicit
    indentedLogger          : IndentedLogger,
    propertySet             : PropertySet
  ): Option[(String, String)] =
    // Only attempt to check singleton status when we have a form version
    formDefinitionVersionOpt.flatMap { versionInt =>
      val version               = FormDefinitionVersion.Specific(versionInt)
      val formStorageDetailsTry = PersistenceMetadataSupport.readPublishedFormStorageDetails(appForm, version)
      formStorageDetailsTry.toOption.flatMap { formStorageDetails =>
        formStorageDetails.isSingleton.option(Headers.OrbeonSingleton -> "true")
      }
    }

  private def attachmentsProviderCxr(
    isAttachment            : Boolean,
    outgoingRequest         : OutgoingRequest,
    appForm                 : AppForm,
    formOrData              : FormOrData,
    path                    : String,
    streamedContent         : Option[StreamedContent],
    outgoingVersionHeaderOpt: Option[(String, String)]
  )(implicit
    propertySet             : PropertySet,
    indentedLogger          : IndentedLogger
  ): Option[ConnectionResult] =
    if (isAttachment) {
      findAttachmentsProvider(appForm, formOrData).map { provider =>
        val (baseURI, headers) = getPersistenceURLHeadersFromProvider(provider)
        val serviceURI         = baseURI + PathUtils.encodePath(path)

        proxyEstablishConnection(outgoingRequest, streamedContent, serviceURI, headers ++ outgoingVersionHeaderOpt)
      }
    } else {
      None
    }

  private def deleteAttachmentsProviderDraftsCxr(
    request                 : Request,
    appForm                 : AppForm,
    formOrData              : FormOrData,
    documentIdOpt           : Option[String],
    outgoingVersionHeaderOpt: Option[(String, String)]
  )(implicit
    propertySet             : PropertySet,
    indentedLogger          : IndentedLogger
  ): Option[ConnectionResult] =
    findAttachmentsProvider(appForm, formOrData).map { provider =>
      val (baseURI, headers) = getPersistenceURLHeadersFromProvider(provider)
      val outgoingRequest    = OutgoingRequest(HttpMethod.DELETE, OutgoingRequest.headersFromRequest(request))

      // Version is included as header, not in path
      val serviceURI =
        baseURI.dropTrailingSlash                                                                         ::
        "crud"                                                                                            ::
        FormRunner.createFormDataBasePathNoPrefix(appForm, version = None, isDraft = true, documentIdOpt) ::
        Nil mkString "/"

      proxyEstablishConnection(outgoingRequest, requestContent = None, serviceURI, headers ++ outgoingVersionHeaderOpt)
    }

  private def compareVersionAgainstIncomingIfNeeded(
    indentedLogger                    : IndentedLogger,
    effectiveFormDefinitionVersionOpt : Option[Int],
    responseHeaders                   : ResponseHeaders
  ): Int = {
    val versionFromProvider = responseHeaders.formVersion.getOrElse(1)
    effectiveFormDefinitionVersionOpt.foreach { incomingVersion =>
      if (incomingVersion != versionFromProvider) {
        indentedLogger.logInfo("",
          s"400 Bad Request: incoming version ($incomingVersion) " +
          s"doesn't match version from provider ($versionFromProvider)")
        throw HttpStatusCodeException(StatusCode.BadRequest)
      }
    }
    versionFromProvider
  }

  private def connectToObtainHeadersAndCheckPreconditions(
    request                    : OutgoingRequest,
    serviceUri                 : String,
    outgoingPersistenceHeaders : Map[String, String],
    specificIncomingVersionOpt : Option[Int],
    queryForToken              : List[(String, String)]
  )(implicit
    indentedLogger             : IndentedLogger
  ): (Option[ConnectionResult], Int, Option[ResponseHeaders]) =
    request.method match {
      case HttpMethod.GET | HttpMethod.HEAD =>

        val (cxr, versionFromProvider, responseHeaders) =
          connectToObtainResponseHeadersAndCheckVersionGetOrHead(
            request                    = request,
            serviceUri                 = serviceUri,
            outgoingPersistenceHeaders = outgoingPersistenceHeaders,
            specificIncomingVersionOpt = specificIncomingVersionOpt
          )

        (Some(cxr), versionFromProvider, Some(responseHeaders))
      case HttpMethod.PUT | HttpMethod.DELETE =>

        val (versionForPutOrDelete, responseHeadersOpt) =
          connectToObtainHeadersAndCheckPreconditionsPutOrDelete(
            request                     = request,
            serviceUri                  = serviceUri,
            outgoingPersistenceHeaders  = outgoingPersistenceHeaders,
            specificIncomingVersionOpt  = specificIncomingVersionOpt,
            queryForToken               = queryForToken,
            mustFilterVersioningHeaders = true
          )

        (None, versionForPutOrDelete, responseHeadersOpt)
      case other =>
        throw new IllegalStateException(other.entryName)
    }

  private def connectToObtainResponseHeadersAndCheckVersionGetOrHead(
    request                    : OutgoingRequest,
    serviceUri                 : String,
    outgoingPersistenceHeaders : Map[String, String],
    specificIncomingVersionOpt : Option[Int]
  )(implicit
    indentedLogger             : IndentedLogger
  ): (ConnectionResult, Int, ResponseHeaders) = {

    val cxr =
      ConnectionResult.trySuccessConnection(
        proxyEstablishConnection(request, None, serviceUri, outgoingPersistenceHeaders)
      ).get // throws `HttpStatusCodeException` if not successful, including `NotFound`

    val responseHeaders     = ResponseHeaders.fromHeaders(cxr.getFirstHeaderIgnoreCase)
    val versionFromProvider = compareVersionAgainstIncomingIfNeeded(indentedLogger, specificIncomingVersionOpt, responseHeaders)

    (cxr, versionFromProvider, responseHeaders)
  }

  private def connectToObtainHeadersAndCheckPreconditionsPutOrDelete(
    request                    : OutgoingRequest,
    serviceUri                 : String,
    outgoingPersistenceHeaders : Map[String, String],
    specificIncomingVersionOpt : Option[Int],
    queryForToken              : List[(String, String)],
    mustFilterVersioningHeaders: Boolean // will be `true` for data, `false` for form
  )(implicit
    indentedLogger             : IndentedLogger
  ): (Int, Option[ResponseHeaders]) = { // `ResponseHeaders` are `None` in case of non-existing data

      // The call to `HEAD` will require permissions so we need to forward the token
      val headServiceUri =
        PathUtils.recombineQuery(serviceUri, queryForToken)

      getHeadersFromHeadCallProviderViaProxy(
        request.headers,
        headServiceUri,
        outgoingPersistenceHeaders,
        mustFilterVersioningHeaders
      ) match {
        case Success(responseHeaders) =>
          // Existing data

          // Check If-Match header against ETag
          request.headers.get(Headers.IfMatchLower).flatMap(_.headOption).foreach { ifMatch =>
            responseHeaders.etag.foreach { etag =>
              if (ifMatch != etag && ifMatch != "*") {
                indentedLogger.logInfo("", s"412 Precondition Failed: ${Headers.IfMatch} header ($ifMatch) doesn't match ${Headers.ETag} ($etag)")
                throw HttpStatusCodeException(StatusCode.PreconditionFailed)
              }
            }
          }

          val versionFromProvider = compareVersionAgainstIncomingIfNeeded(indentedLogger, specificIncomingVersionOpt, responseHeaders)
          // NOTE: If we get here, we have already passed successful permissions checks for `GET`/`HEAD` AKA
          // `Read` and we must have the allowed operations. However here we are doing a `PUT`/`DELETE` AKA
          // `Update`/`Delete` and we need to check operations again below. But we could skip actually getting
          // the permissions! We also need `ResponseHeaders` to include `Orbeon-Operations`.
          // TODO: Check above optimization.
          (versionFromProvider, Some(responseHeaders))
        case Failure(HttpStatusCodeException(statusCode @ (StatusCode.NotFound | StatusCode.Gone), _, _)) =>
          // Non-existing data
          specificIncomingVersionOpt match {
            case Some(version) if request.method == HttpMethod.PUT =>
              (version, None)
            case None if request.method == HttpMethod.PUT =>
              indentedLogger.logInfo("", s"400 Bad Request: can't write new data without knowing the version")
              throw HttpStatusCodeException(StatusCode.BadRequest)
            case _ =>
              // We wouldn't need a version to delete data *except* that we need to get form permissions!
              throw HttpStatusCodeException(statusCode)
          }
        case Failure(t) =>
          throw t
      }
    }

  private def checkDataFormatVersionIfNeeded(
    indentedLogger  : IndentedLogger,
    request         : Request,
    appForm         : AppForm,
    isDataXmlRequest: Boolean
  )(implicit
    propertySet     : PropertySet
  ): Unit =
    if (isDataXmlRequest && GetOrPutMethods(request.getMethod))
      // https://github.com/orbeon/orbeon-forms/issues/4861
      request.getFirstParamAsString(DataFormatVersionName) foreach { incomingVersion =>

        val dataFormatVersionSupportedByProvider =
          providerDataFormatVersionOrThrow(appForm).entryName

        require(
          AllowedDataFormatVersionParams(incomingVersion),
          s"`$FormRunnerPersistence.DataFormatVersionName` parameter must be one of ${AllowedDataFormatVersionParams mkString ", "}"
        )

        // We can remove this once we are able to perform conversions here, see:
        // https://github.com/orbeon/orbeon-forms/issues/3110
        if (! Set(RawDataFormatVersion, dataFormatVersionSupportedByProvider)(incomingVersion)) {
          indentedLogger.logInfo("",
            s"400 Bad Request: incoming data format version ($incomingVersion) is neither `raw`" +
            s"nor the data format version supported by the provider ($dataFormatVersionSupportedByProvider)")
          throw HttpStatusCodeException(StatusCode.BadRequest)
        }
      }

  private def parsePruneAndSerializeXmlData(
    is: InputStream,
    os: OutputStream
  ): Unit = {

    val receiver = TransformerUtils.getIdentityTransformerHandler
    receiver.setResult(new StreamResult(os))

    IOUtils.useAndClose(is) { is =>
      IOUtils.useAndClose(os) { _ =>
        XMLParsing.inputStreamToSAX(
          is,
          null,
          new ElementFilterXMLReceiver(
            xmlReceiver = receiver,
            keep        = (_, _, _, atts) =>
              atts.getValue(XMLNames.FRRelevantQName.namespace.uri, XMLNames.FRRelevantQName.localName) != "false"
          ),
          ParserConfiguration.Plain,
          handleLexical = true,
          null
        )
      }
    }
  }

  private def proxyRequestImpl(
    cxr                       : ConnectionResult,
    request                   : Request,
    response                  : Response,
    responseTransforms        : List[(InputStream, OutputStream) => Unit],
    attachmentsProviderCxrOpt : Option[ConnectionResult]
  ): Unit = {
    var transferredMainStream        = false
    var transferredAttachmentsStream = false

    try {
      // Proxy status code
      response.setStatus(cxr.statusCode)

      // Proxy incoming headers
      proxyCapitalizeAndCombineHeaders(cxr.headers, request = false) foreach (response.setHeader _).tupled

      // If an attachments provider is available, forward its headers and status
      request.getMethod match {
        case HttpMethod.GET | HttpMethod.HEAD if StatusCode.isSuccessCode(cxr.statusCode) =>
          attachmentsProviderCxrOpt.foreach { attachmentsProviderCxr =>
            // Forward HTTP range headers, content length/type, and status to client
            HttpRanges.forwardResponseHeaders(attachmentsProviderCxr, response)
            response.setStatus(attachmentsProviderCxr.statusCode)
          }

        case _ =>
      }

      // Proxy content type
      val responseContentType = cxr.content.contentType
      responseContentType.foreach(response.setHeader(Headers.ContentType, _))

      @tailrec
      def applyTransforms(
        startInputStream: InputStream,
        endOutputStream : OutputStream,
        transforms      : List[(InputStream, OutputStream) => Unit]
      ): Unit = {
        transforms match {
          case Nil                             => IOUtils.copyStreamAndClose(startInputStream, endOutputStream)
          case List(transform)                 => transform(startInputStream, endOutputStream)
          case headTransform :: tailTransforms =>
            val intermediateOutputStream = new ByteArrayOutputStream
            headTransform(startInputStream, intermediateOutputStream)
            val intermediateInputStream = new ByteArrayInputStream(intermediateOutputStream.toByteArray)
            applyTransforms(intermediateInputStream, endOutputStream, tailTransforms)
        }
      }

      val effectiveTransforms =
        if (cxr.statusCode == StatusCode.Ok) responseTransforms else Nil

      val useAttachmentsStream =
        attachmentsProviderCxrOpt.isDefined &&
        request.getMethod == HttpMethod.GET &&
        StatusCode.isSuccessCode(cxr.statusCode)

      if (effectiveTransforms.isEmpty) {
        if (useAttachmentsStream) {
          response.sendInputStream(attachmentsProviderCxrOpt.get.content.stream)
          transferredAttachmentsStream = true
        } else {
          response.sendInputStream(cxr.content.stream)
          transferredMainStream = true
        }
      } else {
        val inputStream =
          if (useAttachmentsStream)
            attachmentsProviderCxrOpt.get.content.stream
          else
            cxr.content.stream

        applyTransforms(inputStream, response.getOutputStream, effectiveTransforms)
      }
    } finally {
      if (! transferredMainStream)
        cxr.close()
      if (! transferredAttachmentsStream)
        attachmentsProviderCxrOpt.foreach(_.close())
    }
  }

  // Unneeded for JVM platform
  private implicit val resourceResolver: Option[ResourceResolver] = None

  private[proxy] def buildOutgoingUrlAndHeaders(
    request        : OutgoingRequest,
    uri            : String,
    headers        : Map[String, String],
    credentials    : Option[BasicCredentials]
  )(implicit
    externalContext: ExternalContext,
    indentedLogger : IndentedLogger
  ): (URI, Map[String, List[String]]) = {

    implicit val safeRequestCtx: SafeRequestContext = SafeRequestContext(externalContext)

    val outgoingURL =
      URI.create(URLRewriterUtils.rewriteServiceURL(externalContext.getRequest, uri, UrlRewriteMode.Absolute))

    val hasCredentials = credentials.isDefined

    val persistenceHeaders =
      for ((name, value) <- headers)
      yield capitalizeCommonOrSplitHeader(name) -> List(value)

    // Forwards all incoming headers, with exceptions like connection headers, cookie headers, and `Orbeon-Token`
    val proxiedHeaders =
      proxyAndCapitalizeHeaders(request.headers, request = true)
        .filterNot { case (name, _) => hasCredentials && name.equalsIgnoreCase(Headers.Authorization) }

    val allHeaders =
      Connection.buildConnectionHeadersCapitalizedIfNeeded(
        url              = outgoingURL,
        hasCredentials   = hasCredentials,
        customHeaders    = proxiedHeaders.toMap ++ persistenceHeaders, // give precedence to persistence headers
        headersToForward = Set.empty,                                  // handled by proxyAndCapitalizeHeaders()
        cookiesToForward = Connection.cookiesToForwardFromProperty,    // NOT handled by proxyAndCapitalizeHeaders()
        getHeader        = request.headers.get
      )

    (outgoingURL, allHeaders)
  }

  protected def proxyEstablishConnection(
    request        : OutgoingRequest,
    requestContent : Option[StreamedContent],
    uri            : String,
    headers        : Map[String, String],
    credentials    : Option[BasicCredentials] = None
  )(implicit
    indentedLogger : IndentedLogger
  ): ConnectionResult = {

    implicit val externalContext: ExternalContext = NetUtils.getExternalContext

    val (outgoingURL, allHeaders) =
      buildOutgoingUrlAndHeaders(request, uri, headers, credentials)

    if (! SupportedMethods(request.method))
      throw HttpStatusCodeException(StatusCode.MethodNotAllowed)

    Connection.connectNow(
      method      = request.method,
      url         = outgoingURL,
      credentials = credentials,
      content     = requestContent,
      headers     = allHeaders,
      loadState   = true,
      saveState   = true,
      logBody     = false
    )
  }

  /**
   * Proxies the request to every configured persistence layer to get the list of the forms, and aggregates the
   * results. So the response is not simply proxied, unlike for other persistence layer calls.
   */
  private def proxyPublishedFormsMetadata(
    request          : Request, // for params, headers, and method
    response         : Response,
    appFormFromUrlOpt: Option[AppFormOpt]
  )(implicit
    properties       : PropertySet,
    indentedLogger   : IndentedLogger
  ): Unit =
    if (request.getMethod == HttpMethod.GET || request.getMethod == HttpMethod.POST) {
      Try(localAndRemoteFormsMetadata(request, appFormFromUrlOpt)) match {
        case Success(nodeInfo) =>
          streamDocument(nodeInfo, response)

        case Failure(t) =>
          // TODO: the API should return detailed error messages in the body itself
          indentedLogger.logError("", s"Form Metadata API error: ${t.getMessage}")
          throw t
      }
    } else {
      throw HttpStatusCodeException(StatusCode.MethodNotAllowed)
    }

  private def streamJson(
    jsonString: String,
    response  : Response
  ): Unit = {
    response.setContentType(ContentTypes.JsonContentType)
    val bytes = jsonString.getBytes(StandardCharsets.UTF_8)
    response.setContentLength(bytes.length)
    val os = response.getOutputStream
    os.write(bytes)
    os.flush()
  }

  private def proxyDistinct[T: Encoder](
    request       : Request,
    response      : Response,
    valuesSupplier: => collection.Seq[T]
  )(implicit
    indentedLogger: IndentedLogger
  ): Unit =
    if (request.getMethod == HttpMethod.GET) {
      Try(valuesSupplier) match {
        case Success(values) =>

          val acceptHeaders =
            Option(request.getHeaderValuesMap).toList.flatMap { map =>
              map.asScala.collect {
                case (k, values) if k.equalsIgnoreCase(Headers.Accept) && values != null => values
              }.flatten
            }

          if (Headers.allowsJsonOverXml(acceptHeaders.mkString(","))) {
            streamJson(values.asJson.spaces2, response)
          } else {
            val xml: NodeInfo =
              <_>{
                values.map(v => <_>{v.toString}</_>)
              }</_>
            streamDocument(xml, response)
          }

        case Failure(t) =>
          indentedLogger.logError("", s"Distinct API error: ${t.getMessage}")
          throw t
      }
    } else {
      throw HttpStatusCodeException(StatusCode.MethodNotAllowed)
    }

  private def proxyDistinctApps(
    request       : Request,
    response      : Response
  )(implicit
    properties    : PropertySet,
    indentedLogger: IndentedLogger
  ): Unit =
    proxyDistinct(
      request,
      response,
      localAndRemoteFormsResponse(request, None).forms.map(_.appForm.app).distinct.sorted
    )

  private def proxyDistinctForms(
    request       : Request,
    response      : Response,
    appOpt        : Option[String]
  )(implicit
    properties    : PropertySet,
    indentedLogger: IndentedLogger
  ): Unit =
    proxyDistinct(
      request,
      response,
      localAndRemoteFormsResponse(request, AppFormOpt(appOpt, None)).forms.map(_.appForm.form).distinct.sorted
    )

  private def proxyDistinctVersions(
    request       : Request,
    response      : Response,
    app           : String,
    form          : String
  )(implicit
    properties    : PropertySet,
    indentedLogger: IndentedLogger
  ): Unit =
    proxyDistinct(
      request,
      response,
      localAndRemoteFormsResponse(request, AppFormOpt(Option(app), Option(form)), allVersionsDefault = true).forms.map(_.version.version).distinct.sorted
    )

  private def proxyReindex(
    request       : Request,
    response      : Response,
    appFormOpt    : Option[AppForm],
  )(implicit
    propertySet    : PropertySet,
    externalContext: ExternalContext,
    indentedLogger : IndentedLogger
  ): Unit = {

    if (Authorizer.authorizedWithToken(externalContext)) {
      appFormOpt match {
        case None =>
          if (! FormRunner.isGlobalReindexAuthorized)
            throw HttpStatusCodeException(StatusCode.Forbidden)
        case Some(appForm) =>
          if (
            FormRunner.hasAnyConfiguredFormsAdminOrFormBuilderRoles() &&
            ! FormRunner.hasFormsAdminPermissionForAppForm(appForm.app, appForm.form)
          )
            throw HttpStatusCodeException(StatusCode.Forbidden)
      }
    }

    val dataProvidersWithIndexSupport =
      getProviders(appOpt = appFormOpt.map(_.app), formOpt = appFormOpt.map(_.form), FormOrData.Data)
        .filter { provider =>
          FormRunner.providerPropertyAsBoolean(provider, "reindex", default = false)
        }

    Backend.reindexingProviders(
      dataProvidersWithIndexSupport, p => {

        val (baseURI, outgoingPersistenceHeaders) = getPersistenceURLHeadersFromProvider(p)

        val serviceURI =
          appFormOpt match {
            case Some(appForm) => s"$baseURI/reindex/${appForm.app}/${appForm.form}" // form version will be forwarded with headers
            case None          => s"$baseURI/reindex"
          }

        proxyRequestImpl(
          proxyEstablishConnection(OutgoingRequest(request), None, serviceURI, outgoingPersistenceHeaders),
          request,
          response,
          Nil,
          None
        )
      }
    )
  }

  private def proxyReEncryptStatus(
    request       : Request,
    response      : Response
  )(implicit
    propertySet   : PropertySet,
    indentedLogger: IndentedLogger
  ): Unit = {

    val dataProviders = getProviders(appOpt = None, formOpt = None, FormOrData.Data)

    val dataProvidersWithReEncryptSupport =
      dataProviders.filter { provider =>
        FormRunner.providerPropertyAsBoolean(provider, "reencrypt", default = false)
      }

    streamDocument(
      aggregateDocument(
        root    = "forms",
        content =
          dataProvidersWithReEncryptSupport.flatMap { provider =>
            val (baseURI, headers) = getPersistenceURLHeadersFromProvider(provider)
            val serviceURI         = baseURI + "/reencrypt"
            val cxr                = proxyEstablishConnection(OutgoingRequest(request), None, serviceURI, headers)
            ConnectionResult.withSuccessConnection(cxr, closeOnSuccess = true) { is =>
              val forms = TransformerUtils.readTinyTree(XPath.GlobalConfiguration, is, serviceURI, false, false)
              forms / "forms" / "form"
            }
          }
      ),
      response
    )
  }

  private def proxyVerifyEncryption(
    request        : Request,
    response       : Response
  )(implicit
    propertySet    : PropertySet,
    externalContext: ExternalContext,
    indentedLogger : IndentedLogger
  ): Unit = {

    if (Authorizer.authorizedWithToken(externalContext) && ! FormRunner.isConfigurationAuthorized)
      throw HttpStatusCodeException(StatusCode.Forbidden)

    val dataProvidersWithReEncryptSupport =
      getProviders(appOpt = None, formOpt = None, FormOrData.Data)
        .distinct
        .filter(provider => FormRunner.providerPropertyAsBoolean(provider, "reencrypt", default = false))

    final case class ProviderSummary(
      state     : String,
      checked   : Int,
      total     : Int,
      activeOnly: Int,
      fallback  : Int,
      unreadable: Int,
      error     : String,
      forms     : List[(String, String, Int, Int, Int, Int)]
    )

    val summaries: List[ProviderSummary] =
      dataProvidersWithReEncryptSupport.map { provider =>
        val (baseURI, headers) = getPersistenceURLHeadersFromProvider(provider)
        val serviceURI =
          PathUtils.appendQueryString(
            baseURI.dropTrailingSlash + "/verify-encryption",
            PathUtils.encodeQueryString(request.parameters)
          )
        try {
          val cxr = proxyEstablishConnection(OutgoingRequest(request), None, serviceURI, headers)
          ConnectionResult.withSuccessConnection(cxr, closeOnSuccess = true) { is =>
            val doc  = TransformerUtils.readTinyTree(XPath.GlobalConfiguration, is, serviceURI, false, false)
            val root = doc.rootElement
            val forms =
              (root / "form").toList.map { f =>
                (
                  f.attValue("app"),
                  f.attValue("form"),
                  f.attValueOpt("version").flatMap(_.toIntOption).getOrElse(1),
                  f.attValueOpt("active-only-documents").flatMap(_.toIntOption).getOrElse(0),
                  f.attValueOpt("fallback-documents").flatMap(_.toIntOption).getOrElse(0),
                  f.attValueOpt("unreadable-documents").flatMap(_.toIntOption).getOrElse(0)
                )
              }
            ProviderSummary(
              state      = root.attValueOpt("state").getOrElse("completed"),
              checked    = root.attValueOpt("checked-documents").flatMap(_.toIntOption).getOrElse(0),
              total      = root.attValueOpt("total-documents").flatMap(_.toIntOption).getOrElse(0),
              activeOnly = root.attValueOpt("active-only-documents").flatMap(_.toIntOption).getOrElse(0),
              fallback   = root.attValueOpt("fallback-documents").flatMap(_.toIntOption).getOrElse(0),
              unreadable = root.attValueOpt("unreadable-documents").flatMap(_.toIntOption).getOrElse(0),
              error      = root.attValueOpt("error").getOrElse(""),
              forms      = forms
            )
          }
        } catch {
          case scala.util.control.NonFatal(t) =>
            ProviderSummary(
              state      = "error",
              checked    = 0,
              total      = 0,
              activeOnly = 0,
              fallback   = 0,
              unreadable = 0,
              error      = s"$provider: ${Option(t.getMessage).getOrElse(t.getClass.getSimpleName)}",
              forms      = Nil
            )
        }
      }

    val states = summaries.map(_.state)
    val aggregatedState =
      if (summaries.isEmpty)
        "completed"
      else if (states.contains("running"))
        "running"
      else if (states.contains("missing-active-key"))
        "missing-active-key"
      else if (states.contains("error"))
        "error"
      else if (states.contains("cancelled"))
        "cancelled"
      else if (states.forall(_ == "idle"))
        "idle"
      else
        "completed"

    val mergedForms =
      summaries
        .flatMap(_.forms)
        .groupMapReduce { case (app, form, version, _, _, _) => (app, form, version) } {
          case (_, _, _, a, fb, u) => (a, fb, u)
        } {
          case ((a1, fb1, u1), (a2, fb2, u2)) => (a1 + a2, fb1 + fb2, u1 + u2)
        }
        .toList
        .sortBy(_._1)

    val errors = summaries.map(_.error.trim).filter(_.nonEmpty)

    val xmlElem =
      <encryption-verification
        state={aggregatedState}
        providers-count={summaries.size.toString}
        checked-documents={summaries.map(_.checked).sum.toString}
        total-documents={summaries.map(_.total).sum.toString}
        active-only-documents={summaries.map(_.activeOnly).sum.toString}
        fallback-documents={summaries.map(_.fallback).sum.toString}
        unreadable-documents={summaries.map(_.unreadable).sum.toString}
        error={errors.mkString("; ")}>
        {
          mergedForms.map { case ((app, form, version), (act, fb, unr)) =>
            <form
              app={app}
              form={form}
              version={version.toString}
              active-only-documents={act.toString}
              fallback-documents={fb.toString}
              unreadable-documents={unr.toString}/>
          }
        }
      </encryption-verification>

    streamDocument(elemToNodeInfo(xmlElem), response)
  }

  private def aggregateDocument(
    root   : String,
    content: List[NodeInfo]
  ): NodeInfo = {
    val documentElement = elementInfo(root)
    XFormsAPI.insert(into = documentElement, origin = content)
    documentElement
  }

  private def streamDocument(
    documentElement: NodeInfo,
    response       : Response
  ): Unit = {
    response.setContentType(ContentTypes.XmlContentType)
    TransformerUtils.getXMLIdentityTransformer.transform(documentElement, new StreamResult(response.getOutputStream))
  }

  private def getHeadersFromHeadCallProviderViaProxy(
    requestHeaders             : Map[String, List[String]],
    serviceURI                 : String,
    outgoingPersistenceHeaders : Map[String, String],
    mustFilterVersioningHeaders: Boolean // will be `true` for data, `false` for form
  )(implicit
    indentedLogger             : IndentedLogger
  ): Try[ResponseHeaders] = {

    val headRequest =
      OutgoingRequest(
        method  = HttpMethod.HEAD,
        headers =
          if (mustFilterVersioningHeaders)
            filterVersioningHeaders(requestHeaders) // case of data: filter out incoming versioning headers as we want to hit the `Version.Unspecified` case
          else
            requestHeaders
      )

    // `HEAD` directly through the proxy!
    val getHeaderIgnoreCaseFromHeadResponseTry =
      IOUtils.useAndClose(proxyEstablishConnection(headRequest, None, serviceURI, outgoingPersistenceHeaders)) { cxr =>
        ConnectionResult.trySuccessConnection(cxr).map(cxr => cxr.getFirstHeaderIgnoreCase _)
      }

    getHeaderIgnoreCaseFromHeadResponseTry match {
      case Success(getHeaderIgnoreCaseFromHeadResponse) =>
        Success(ResponseHeaders.fromHeaders(getHeaderIgnoreCaseFromHeadResponse))
      case Failure(t @ HttpStatusCodeException(StatusCode.NotFound | StatusCode.Gone, _, _)) =>
        Failure(t)
      case Failure(t) =>
        Failure(t)
    }
  }

  private def filterVersioningHeaders(headers: Map[String, List[String]]): Map[String, List[String]] =
    headers.view.filterKeys(k => ! Version.AllVersionHeadersLower(k.toLowerCase)).to(Map)

  private[persistence] def requestInputStream(request: => Request): InputStream =
    RequestGenerator.getRequestBody(PipelineContext.get) match {
      case Some(bodyURL) => NetUtils.uriToInputStream(bodyURL)
      case None          => request.getInputStream
    }
}
