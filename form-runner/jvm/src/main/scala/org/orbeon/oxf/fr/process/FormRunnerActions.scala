/**
 *  Copyright (C) 2013 Orbeon, Inc.
 *
 *  This program is free software; you can redistribute it and/or modify it under the terms of the
 *  GNU Lesser General Public License as published by the Free Software Foundation; either version
 *  2.1 of the License, or (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 *  without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 *  See the GNU Lesser General Public License for more details.
 *
 *  The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
 */
package org.orbeon.oxf.fr.process

import cats.syntax.option.*
import org.orbeon.connection.StreamedContent
import org.orbeon.io.{CharsetNames, UriUtils}
import org.orbeon.oxf.externalcontext.{ExternalContext, UrlRewriteMode}
import org.orbeon.oxf.externalcontext.ExternalContext.EmbeddableParam
import org.orbeon.oxf.fr.*
import org.orbeon.oxf.fr.FormRunner.*
import org.orbeon.oxf.fr.analytics.{InMemoryFormSessionAnalyticsStore, ProcessOutcome}
import org.orbeon.oxf.fr.FormRunnerCommon.frc
import org.orbeon.oxf.fr.FormRunnerPersistence.*
import org.orbeon.oxf.fr.Names.*
import org.orbeon.oxf.fr.SimpleDataMigration.DataMigrationBehavior
import org.orbeon.oxf.fr.definitions.{FormRunnerDetailMode, ModeType}
import org.orbeon.oxf.fr.email.EmailMetadata.TemplateMatch
import org.orbeon.oxf.fr.email.{EmailContent, EmailTransport}
import org.orbeon.oxf.fr.permission.Operations
import org.orbeon.oxf.fr.persistence.api.PersistenceApi
import org.orbeon.oxf.fr.process.FormRunnerExternalMode.PrivateModeMetadata
import org.orbeon.oxf.fr.process.ProcessInterpreter.*
import org.orbeon.oxf.fr.s3.{S3, S3Config}
import org.orbeon.oxf.http.{Headers, HttpMethod}
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.*
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.MarkupUtils.*
import org.orbeon.oxf.util.PathUtils.*
import org.orbeon.oxf.util.StaticXPath.{DocumentNodeInfoType, tinyTreeToOrbeonDom}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.XFormsContainingDocument
import org.orbeon.oxf.xforms.action.XFormsAPI.*
import org.orbeon.oxf.xforms.event.XFormsEvent.PropertyValue
import org.orbeon.oxf.xforms.event.events.XFormsSubmitDoneEvent
import org.orbeon.oxf.xforms.submission.{InternalServiceRestrictionContext, OutboundHttpSubmissionContext, ReplaceType}
import org.orbeon.saxon.functions.EscapeURI
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.RelevanceHandling
import org.orbeon.xforms.XFormsNames.*
import org.orbeon.xforms.route.XFormsAssetServerRoute
import org.orbeon.xml.NamespaceMapping
import software.amazon.awssdk.core.exception.SdkException
import software.amazon.awssdk.services.s3.S3Client
import software.amazon.awssdk.services.s3.model.S3Exception

import java.net.URI
import scala.language.postfixOps
import scala.util.{Failure, Try}


trait FormRunnerActions
  extends FormRunnerActionsCommon
     with SimpleProcessCommon {

  self: ProcessInterpreter & XFormsActions => // for `tryCallback`

  import FormRunnerRenderedFormat.*

  val AllowedFormRunnerActions: Map[String, Action] =
    CommonAllowedFormRunnerActions                          +
      ("email"                  -> trySendEmail          _) +
      ("send"                   -> trySend               _) +
      ("send-s3"                -> trySendS3             _) +
      ("review"                 -> tryNavigateToReview   _) +
      ("edit"                   -> tryNavigateToEdit     _) +
      ("change-mode"            -> tryChangeMode         _) +
      ("open-rendered-format"   -> tryOpenRenderedFormat _) +
      ("search-first"           -> tryNavigateSearchFirst _) +
      ("search-prev"            -> tryNavigateSearchPrev  _) +
      ("search-next"            -> tryNavigateSearchNext  _) +
      ("search-last"            -> tryNavigateSearchLast  _)

  override protected def onAnalyticsValidationFailed(xfcd: XFormsContainingDocument): Unit =
    InMemoryFormSessionAnalyticsStore.extractFormRunnerDocInfo(xfcd).foreach { info =>
      FormRunnerAnalytics.store.recordFormProcessOutcome(
        uuid       = xfcd.uuid,
        appForm    = info.appForm,
        outcome    = ProcessOutcome.ValidationError,
        durationMs = 0L,
        atMs       = System.currentTimeMillis()
      )
    }

  override protected def onAnalyticsSaveCompleted(
    xfcd       : XFormsContainingDocument,
    appForm    : AppForm,
    version    : Int,
    isDraft    : Boolean,
    durationMs : Long,
    succeeded  : Boolean
  ): Unit =
    if (appForm.form != Names.LibraryFormName && appForm != AppForm("orbeon", "builder") && appForm != AppForm("orbeon", "configuration"))
      FormRunnerAnalytics.store.recordFormSave(
        uuid       = xfcd.uuid,
        appForm    = appForm,
        version    = version,
        isDraft    = isDraft,
        durationMs = durationMs,
        succeeded  = succeeded,
        atMs       = System.currentTimeMillis()
      )

  private def withAnalyticsProcessTiming[T](outcomeOnSuccess: ProcessOutcome)(body: => T): T = {
    val startNs = System.nanoTime()
    val xfcdOpt = Option(inScopeContainingDocument)
    val infoOpt = xfcdOpt.flatMap(InMemoryFormSessionAnalyticsStore.extractFormRunnerDocInfo)
    try {
      val res = body
      for {
        xfcd <- xfcdOpt
        info <- infoOpt
      } FormRunnerAnalytics.store.recordFormProcessOutcome(
        uuid       = xfcd.uuid,
        appForm    = info.appForm,
        outcome    = outcomeOnSuccess,
        durationMs = math.max(0L, (System.nanoTime() - startNs) / 1000000L),
        atMs       = System.currentTimeMillis()
      )
      res
    } catch {
      case scala.util.control.NonFatal(t) =>
        for {
          xfcd <- xfcdOpt
          info <- infoOpt
        } FormRunnerAnalytics.store.recordFormProcessOutcome(
          uuid       = xfcd.uuid,
          appForm    = info.appForm,
          outcome    = ProcessOutcome.ProcessError,
          durationMs = math.max(0L, (System.nanoTime() - startNs) / 1000000L),
          atMs       = System.currentTimeMillis()
        )
        throw t
    }
  }

  case class SendActionParams(
    uri                   : String,
    method                : HttpMethod,
    relevanceHandling     : RelevanceHandling,
    annotateWith          : Set[String],
    keepNonPersistedValues: Boolean,
    showProgress          : Boolean,
    responseIsResource    : Boolean, // TODO: Should this be a parameter?
    formTargetOpt         : Option[String],
    contentToSend         : ContentToSend,
    dataFormatVersion     : DataFormatVersion,
    pruneMetadata         : Boolean,
    pruneTmpAttMetadata   : Boolean,
    replace               : ReplaceType,
    headersOpt            : Option[String],
    serialization         : String, // TODO: type
    binaryContentUrlOpt   : Option[URI],
    contentTypeOpt        : Option[String],
    isModeChange          : Boolean
  ) {
     def toPropertyValues: List[PropertyValue] =
      List(
        PropertyValue("uri"                   , uri.some),
        PropertyValue("method"                , method.entryName.toUpperCase.some),
        PropertyValue(NonRelevantName         , relevanceHandling.entryName.toLowerCase.some),
        PropertyValue("annotate"              , annotateWith.mkString(" ").some),
        PropertyValue("keep-mip"              , (! keepNonPersistedValues).option(XMLNames.FRPersistQName.qualifiedName)),
        PropertyValue("show-progress"         , showProgress.toString.some),
        PropertyValue("response-is-resource"  , responseIsResource.toString.some),
        PropertyValue("formtarget"            , formTargetOpt.getOrElse("").some),
        PropertyValue("content"               , ContentToSend.toStringOpt(contentToSend)),
        PropertyValue(DataFormatVersionName   , dataFormatVersion.entryName.some),
        PropertyValue(PruneMetadataName       , pruneMetadata.toString.some),
        PropertyValue("prune-tmp-att-metadata", pruneTmpAttMetadata.toString.some),
        PropertyValue("replace"               , replace.entryName.some),
        PropertyValue("serialization"         , serialization.some),
        PropertyValue("binary-content-url"    , binaryContentUrlOpt.map(_.toString)),
        PropertyValue("mediatype"             , contentTypeOpt),
        PropertyValue("headers"               , headersOpt),
        PropertyValue("is-mode-change"        , isModeChange.toString.some),
      )

    override def toString: String = {
      val redactedHeadersOpt =
        headersOpt.map { h =>
          h.split("\r?\n")
            .iterator
            .map(_.trim)
            .filter(_.nonEmpty)
            .map { line =>
              val colonIdx = line.indexOf(':')
              if (colonIdx >= 0) s"${line.substring(0, colonIdx).trim}: <redacted>"
              else "<redacted>"
            }
            .mkString(", ")
        }
      List[Any](
        uri,
        method,
        relevanceHandling,
        annotateWith,
        keepNonPersistedValues,
        showProgress,
        responseIsResource,
        formTargetOpt,
        contentToSend,
        dataFormatVersion,
        pruneMetadata,
        pruneTmpAttMetadata,
        replace,
        redactedHeadersOpt,
        serialization,
        binaryContentUrlOpt,
        contentTypeOpt,
        isModeChange
      ).mkString("SendActionParams(", ",", ")")
    }
  }

  def trySendEmail(params: ActionParams): ActionResult =
    ActionResult.trySync {
      withAnalyticsProcessTiming(ProcessOutcome.EmailSent) {

        implicit val formRunnerParams: FormRunnerParams         = FormRunnerParams()
        implicit val xfcd            : XFormsContainingDocument = inScopeContainingDocument

        // https://github.com/orbeon/orbeon-forms/issues/5911
        val emailDataFormatVersion =
          paramByNameUseAvt(params, DataFormatVersionName)
            .map(DataFormatVersion.withName)
            .getOrElse(DataFormatVersion.V400)

        // Match first or all templates
        val templateMatch =
          paramByNameUseAvt(params, "match")
            .map(TemplateMatch.withName)
            .getOrElse(TemplateMatch.First)

        val emailContentsFromTemplates = emailsToSend(
          emailDataFormatVersion = emailDataFormatVersion,
          templateMatch          = templateMatch,
          language               = paramByNameUseAvt(params, "lang").getOrElse(FormRunner.currentLang),
          templateNameOpt        = paramByNameUseAvt(params, "template"),
          pdfRenderings          =
            PdfRendering.fromActionParamsPerPdfTemplate(
              params                       = params,
              frFormAttachmentsRootElemOpt = FormRunnerActionsCommon.findFrFormAttachmentsRootElem,
              defaultLang                  = FormRunner.currentLang
            )
        )

        // S3 tests disable the actual sending of email (this parameter is not documented)
        val sendEmail = booleanParamByNameUseAvt(params, "send-email", default = true)

        if (sendEmail)
          emailContentsFromTemplates.headOption.foreach { emailContent =>
            EmailTransport
              .send(emailContent)
              .recoverWith { case t =>
                Failure(ProcessError.fromThrowable(t, defaultErrorType = ProcessErrorType.Email))
              }
              .get
          }

        val s3Store = booleanParamByNameUseAvt(params, "s3-store", default = false)

        // Only store email contents to S3 if enabled by parameter
        if (s3Store)
          storeEmailContentsToS3(params, emailContentsFromTemplates).get
      }
    }

  def emailsToSend(
    emailDataFormatVersion: DataFormatVersion,
    templateMatch         : TemplateMatch,
    language              : String,
    templateNameOpt       : Option[String],
    pdfRenderings         : List[PdfRendering]
  )(implicit
    formRunnerParams      : FormRunnerParams,
    xfcd                  : XFormsContainingDocument,
  ): List[EmailContent] = {

    implicit val coreCrossPlatformSupport: CoreCrossPlatformSupportTrait = CoreCrossPlatformSupport

    ensureDataCalculationsAreUpToDate()

    val formDefinition =
      PersistenceApi.readPublishedFormDefinition(
        appName  = formRunnerParams.app,
        formName = formRunnerParams.form,
        version  = FormDefinitionVersion.Specific(formRunnerParams.formVersion)
      )
      .recoverWith { case t =>
        Failure(ProcessError.fromThrowable(t, defaultErrorType = ProcessErrorType.Database))
      }
      .get._1._2

    implicit val ctx            : InDocFormRunnerDocContext = new InDocFormRunnerDocContext(formDefinition)
    implicit val externalContext: ExternalContext           = CoreCrossPlatformSupport.externalContext

    val emailMetadataNodeOpt = frc.metadataInstanceRootOpt(formDefinition).flatMap(metadata => (metadata / "email").headOption)
    val emailMetadata        = parseEmailMetadata(emailMetadataNodeOpt, formDefinition)

    implicit val namespaceMapping: NamespaceMapping = topLevelModel(FormModel).get.staticModel.namespaceMapping

    val matchingEmailTemplates =
      EmailContent.findMatchingEmailTemplates(
        emailMetadata   = emailMetadata,
        templateMatch   = templateMatch,
        language        = language,
        templateNameOpt = templateNameOpt
      )

    val selectedRenderFormats =
      RenderedFormat.values filter {
        case format @ RenderedFormat.Pdf =>
          if (matchingEmailTemplates.exists(_.attachPdf.contains(true)) )
            true
          else if (matchingEmailTemplates.forall(_.attachPdf.contains(false)))
            false
          else
            booleanFormRunnerProperty(s"oxf.fr.email.attach-${format.entryName}")
        case format => booleanFormRunnerProperty(s"oxf.fr.email.attach-${format.entryName}")
      }

    // We can have one or more PDF renderings (PDF/TIFF); exports are included once (Excel/XML)
    val renderedFormatRequests =
      selectedRenderFormats.toList.flatMap {
        case format: RenderedFormat.Print  => pdfRenderings.map(PrintRequest(format, _))
        case format: RenderedFormat.Export => List(ExportRequest(format))
      }

    val renderedFormatUris =
      renderedFormatRequests.map { request =>
        request -> tryCreateRenderedFormatIfNeeded(request, createHardLinkIfPresent = false).get._1
      }

    val formDataMaybeMigrated = formDataMaybeMigratedFromEdge(
      dataFormatVersion = emailDataFormatVersion,
      pruneMetadata     = false
    )

    matchingEmailTemplates.map { template =>
      EmailContent(
        template              = template,
        parameters            = emailMetadata.params,
        formDataMaybeMigrated = formDataMaybeMigrated,
        renderedFormatUris    = renderedFormatUris
      )
    }
  }

  private def formDataMaybeMigratedFromEdge(
    dataFormatVersion: DataFormatVersion,
    pruneMetadata    : Boolean
  )(implicit
    formRunnerParams : FormRunnerParams
  ): DocumentNodeInfoType =
    GridDataMigration.dataMaybeMigratedFromEdge(
      app                        = formRunnerParams.app,
      form                       = formRunnerParams.form,
      data                       = frc.formInstance.root,
      metadataOpt                = frc.metadataInstance.map(_.root),
      dstDataFormatVersionString = dataFormatVersion.entryName,
      pruneMetadata              = pruneMetadata,
      pruneTmpAttMetadata        = true
    )

  private def paramFromParamsOrProperties(
    params           : ActionParams,
    propertyPrefix   : String,
    name             : String,
    default          : String,
    defaultNamespaces: NamespaceMapping = ProcessInterpreter.StandardNamespaceMapping
  )(implicit
    formRunnerParams : FormRunnerParams
  ): (String, NamespaceMapping, Boolean) = {
    val isInternalUnrestrictedForm = frc.isFormBuilder || frc.isFormConfiguration
    paramByNameUseAvt(params, name)
      .map((_, defaultNamespaces, false))
      .orElse(
        formRunnerRawProperty(s"oxf.fr.$propertyPrefix.$name").map { p =>
          (p.stringValue, p.namespaceMapping, ! p.fromBootProvider && ! isInternalUnrestrictedForm)
        }
      )
      .getOrElse((default, defaultNamespaces, false))
  }

  private def withS3FromProperties[T](s3ConfigName: String)(body: (S3Config, S3Client) => Try[T]): Try[T] =
    for {
      s3Config <- S3Config.fromProperties(s3ConfigName)
      result   <-
        Try(S3.withS3Client(body(s3Config, _))(s3Config))
          .flatten
          .recoverWith {
            case e: S3Exception =>
              val statusCodeOpt = Option(e.statusCode()).filter(_ > 0)
              Failure(
                ProcessError(
                  errorType     =
                    if (statusCodeOpt.exists(ProcessError.isPermissionStatusCode))
                      ProcessErrorType.Permissions
                    else
                      ProcessErrorType.Network,
                  statusCodeOpt = statusCodeOpt,
                  causeOpt      = Some(e)
                )
              )
            case e: SdkException =>
              Failure(
                ProcessError(
                  errorType = ProcessErrorType.Network,
                  causeOpt  = Some(e)
                )
              )
          }
    } yield result

  private def storeEmailContentsToS3(
    params                    : ActionParams,
    emailContentsFromTemplates: List[EmailContent],
  )(implicit
    formRunnerParams          : FormRunnerParams
  ): Try[Unit] = {

    val formData = frc.formInstance.root

    val (s3ConfigName, _, _                             ) = paramFromParamsOrProperties(params, propertyPrefix = "email", name = "s3-config", default = "default")
    val (s3Path      , s3PathNamespaces, s3PathRestricted) = paramFromParamsOrProperties(params, propertyPrefix = "email", name = "s3-path"  , default = "")

    def s3PathPrefixTry: Try[String] = Try {
      // Evaluate S3 path prefix
      s3Path
        .trimAllToOpt
        .flatMap { expr =>
          process.SimpleProcess.withRestrictedEvaluation(s3PathRestricted) {
            process.SimpleProcess.evaluateString(expr, formData, s3PathNamespaces)
          }.trimAllToOpt
        }
        .map(_.appendSlash)
        .getOrElse("")
    }

    withS3FromProperties(s3ConfigName) { (s3Config, s3Client) =>
      TryUtils.sequenceLazily(emailContentsFromTemplates) { emailContent =>
        for {
          // Evaluate the s3-path parameter/property for each email, as the evaluation might return a different
          // value for each call (e.g. date/time function)
          s3PathPrefix <- s3PathPrefixTry
          _            <- emailContent.storeToS3(s3PathPrefix)(s3Config, s3Client)
        } yield ()
      }.map(_ => ())
    }
  }

  def trySendS3(params: ActionParams): ActionResult =
    ActionResult.trySync {

      implicit val formRunnerParams: FormRunnerParams = FormRunnerParams()

      ensureDataCalculationsAreUpToDate()

      // Only "xml" supported for now (default)
      val contentToSend = paramByNameUseAvt(params, "content").getOrElse("xml")
      if (contentToSend != "xml")
        throw new IllegalArgumentException(s"content parameter only supports 'xml', got '$contentToSend'")

      // S3 parameters
      val (s3ConfigName , _, _                              ) = paramFromParamsOrProperties(params, propertyPrefix = "send-s3"                , name = "s3-config", default = "default")
      val (s3Path       , s3PathNamespaces, s3PathRestricted) = paramFromParamsOrProperties(params, propertyPrefix = s"send-s3.$contentToSend", name = "s3-path"  , default = "")

      // Data format version for migration
      val dataFormatVersion =
        paramByNameUseAvt(params, DataFormatVersionName)
          .map(DataFormatVersion.withName)
          .getOrElse(DataFormatVersion.V400)

      // Metadata pruning logic (same as "send" action)
      val pruneMetadata =
        paramFromParamsOrProperties(params, propertyPrefix = "send-s3", name = PruneMetadataName, default = "")
          ._1
          .some
          .flatMap(_.trimAllToOpt)
          .map(_.toBoolean)
          .getOrElse(dataFormatVersion != DataFormatVersion.Edge)

      // Migrate data if needed
      val formDataMaybeMigrated = formDataMaybeMigratedFromEdge(
        dataFormatVersion = dataFormatVersion,
        pruneMetadata     = pruneMetadata
      )

      // Evaluate S3 path
      val s3Key =
        s3Path
          .trimAllToOpt
          .flatMap { expr =>
            process.SimpleProcess.withRestrictedEvaluation(s3PathRestricted) {
              process.SimpleProcess.evaluateString(expr, frc.formInstance.root, s3PathNamespaces)
            }.trimAllToOpt
          }
          .getOrElse(throw new IllegalArgumentException("s3-path parameter or property is required"))

      // Serialize XML data
      val contentType = ContentTypes.makeContentTypeCharset(ContentTypes.XmlContentType, Some(CharsetNames.Utf8))
      val xmlBytes    = tinyTreeToOrbeonDom(formDataMaybeMigrated).serializeToString().getBytes(CharsetNames.Utf8)
      val s3Content   = StreamedContent.fromBytes(xmlBytes, contentType.some)

      // Write to S3
      withAnalyticsProcessTiming(ProcessOutcome.SubmittedSend) {
        withS3FromProperties(s3ConfigName) { (s3Config, s3Client) =>
          S3.write(s3Key, s3Content)(s3Config, s3Client).map(_ => ())
        }.get
      }
    }

  def trySend(params: ActionParams): ActionResult =
    ActionResult.trySync {

      implicit val formRunnerParams: FormRunnerParams = FormRunnerParams()
      val FormRunnerParams(currentApp, currentForm, _, currentDocumentOpt, currentIsDraft, _) = formRunnerParams
      val currentFormVersion = formRunnerParams.formVersion

      implicit val xfcd           : XFormsContainingDocument = inScopeContainingDocument
      implicit val propertySet    : PropertySet              = CoreCrossPlatformSupport.properties
      implicit val externalContext: ExternalContext          = CoreCrossPlatformSupport.externalContext

      val propertyPrefixOpt = paramByNameOrDefaultUseAvt(params, "property")

      def findParamValue(name: String): Option[String] = {

        def fromParam    = paramByNameUseAvt(params, name)
        def fromProperty = propertyPrefixOpt.flatMap(prefix => formRunnerProperty(prefix + "." + name))

        fromParam.orElse(fromProperty).map(evaluateValueTemplate)
      }

      def updateUri(uri: String, parameters: List[String], dataFormatVersionNoneIfEdge: Option[DataFormatVersion]) = {

        object SendProcessParams extends ProcessParams {
          def runningProcessId  : String  = self.runningProcessId.get
          def app               : String  = currentApp
          def form              : String  = currentForm
          def formVersion       : Int     = currentFormVersion
          def document          : String  = currentDocumentOpt.get
          def valid             : Boolean = FormRunner.dataValid
          def language          : String  = FormRunner.currentLang
          def dataFormatVersion : String  = dataFormatVersionNoneIfEdge.map(_.entryName).getOrElse("edge")
          def workflowStage     : String  = FormRunner.documentWorkflowStage.getOrElse("")
        }

        FormRunnerActionsSupport.updateUriWithParams(
          processParams       = SendProcessParams,
          uri                 = uri,
          requestedParamNames = parameters
        )
      }

      // `ProcessParser` should handle all the escapes, but it doesn't right now. So, specifically for
      // `headers`, we handle line breaks here.
      // https://github.com/orbeon/orbeon-forms/issues/4295
      def updateLineBreaks(s: String) =
        s.replace("\\r\\n", "\n").replace("\\n", "\n")

      val dataFormatVersionNoneIfEdge = findParamValue(DataFormatVersionName).map(DataFormatVersion.withNameNoneIfEdge)            .getOrElse(DataFormatVersion.V400.some)
      val parameters                  = findParamValue("parameters").map(_.splitTo[List]())                                        .getOrElse(List("app", "form", "form-version", "document", "valid", "language", "process", DataFormatVersionName))

      val uri                         = findParamValue("uri").map(updateUri(_, parameters, dataFormatVersionNoneIfEdge))           .getOrElse(throw new IllegalArgumentException("uri"))
      val method                      = findParamValue("method").map(HttpMethod.withNameInsensitive)                               .getOrElse(HttpMethod.POST)
      val resolvedTargetUrlForHeaders =
        Try(
          URLRewriterUtils.rewriteServiceURL(
            externalContext.getRequest,
            uri.encodeHRRI(processSpace = true),
            UrlRewriteMode.Absolute
          )
        ).toOption.getOrElse(uri)
      val headersOpt                  =
        OutboundHttpSubmissionContext.withTargetUrlStringIfHttp(resolvedTargetUrlForHeaders) {
          findParamValue("headers").map(updateLineBreaks)
        }
      val serializationOpt            = findParamValue("serialization")
      val pruneMetadataOpt            = findParamValue(PruneMetadataName).map(_.toBoolean)
      val contentTypeOpt              = findParamValue(Headers.ContentTypeLower)
      val showProgress                = findParamValue(ShowProgressName).map(_.toBoolean)                                          .getOrElse(true)
      val formTargetOpt               = findParamValue(FormTargetName)
      val pruneOpt                    = findParamValue("prune").map(_.toBoolean) // for backward compatibility
      val relevanceHandling           = findParamValue(NonRelevantName).map(RelevanceHandling.withNameInsensitive)                 .getOrElse(RelevanceHandling.Remove)
      val annotateWith                = findParamValue("annotate").map(_.splitTo[Set]())                                           .getOrElse(Set.empty)
      val keepNonPersistedValues      = booleanParamByNameUseAvt(params, "keep-non-persisted-values", default = false)
      val replace                     = findParamValue("replace")                                                                  .getOrElse(XFORMS_SUBMIT_REPLACE_NONE)
      val contentToSend               = findParamValue("content").map(ContentToken.fromString).map(ContentToSend.fromContentTokens).getOrElse(ContentToSend.Single(ContentToken.Xml))

      val distinctRenderedFormats = contentToSend match {
        case ContentToSend.Single(ContentToken.Rendered(format, _)) => Set(format)
        case ContentToSend.Multipart(parts)                         => parts collect { case ContentToken.Rendered(format, _) => format } toSet
        case ContentToSend.NoContent | ContentToSend.Single(_)      => Set.empty[RenderedFormat]
      }

      // Handle defaults which depend on other properties
      def getDefaultSerialization(method: HttpMethod): String =
        (method, contentToSend) match {
          case (HttpMethod.POST | HttpMethod.PUT, sd: SerializationDefaults) => sd.defaultSerialization
          case _                                                             => "none"
        }

      def findDefaultContentType(method: HttpMethod): Option[String] =
        (method, contentToSend) match {
          case (HttpMethod.POST | HttpMethod.PUT, sd: SerializationDefaults) => Some(sd.defaultContentType)
          case _                                                             => None
        }

      val effectiveSerialization =
        serializationOpt.getOrElse(getDefaultSerialization(method))

      val effectiveContentTypeOpt =
        contentTypeOpt.orElse(findDefaultContentType(method))

      val effectivePruneMetadata =
        pruneMetadataOpt.getOrElse(dataFormatVersionNoneIfEdge.nonEmpty) // default: `edge` -> `None` -> `false`, else `true`

      // Allow `prune` to override `nonrelevant` for backward compatibility
      val effectiveRelevanceHandling =
        pruneOpt match {
          case Some(false) => RelevanceHandling.Keep
          case Some(true)  => RelevanceHandling.Remove
          case None        => relevanceHandling
        }

      // Create rendered format if needed
      val renderedFormatTmpFileUris =
        distinctRenderedFormats map { format =>
          tryCreateRenderedFormatIfNeeded(
            renderedFormatRequest(params, format),
            createHardLinkIfPresent = false
          ).get._1 -> format
        }

      // Create multipart if needed
      val multipartTmpFileUriOpt =
        contentToSend match {
          case ContentToSend.Multipart(parts) =>

            def maybeMigrateData(originalData: DocumentNodeInfoType): DocumentNodeInfoType =
              GridDataMigration.dataMaybeMigratedFromEdge(
                app                        = currentApp,
                form                       = currentForm,
                data                       = originalData,
                metadataOpt                = frc.metadataInstanceImplicit.map(_.root),
                dstDataFormatVersionString = FormRunnerPersistence.providerDataFormatVersionOrThrow(formRunnerParams.appForm).entryName,
                pruneMetadata              = effectivePruneMetadata,
                pruneTmpAttMetadata        = true
              )

            val basePath =
              frc.createFormDataBasePath(
                app               = currentApp,
                form              = currentForm,
                isDraft           = currentIsDraft.contains(true),
                documentIdOrEmpty = currentDocumentOpt.getOrElse("")
              )

            Some(
              FormRunnerActionsSupport.buildMultipartEntity(
                dataMaybeLiveMaybeMigrated = maybeMigrateData(frc.formInstance.root),
                parts                      = parts,
                renderedFormatTmpFileUris  = renderedFormatTmpFileUris,
                dataBasePaths              = List(basePath -> currentFormVersion),
                relevanceHandling          = effectiveRelevanceHandling,
                annotateWith               = annotateWith,
                headersGetter              = xfcd.headersGetter
              )
            )
          case _ => None
        }

      // If submitting binary (from the `xf:submission`'s point of view) find the URL
      // For rendered formats, if there are multiple of them, we fall under the multipart case
      def binaryContentUrlOpt =
        multipartTmpFileUriOpt
          .map(_._1)
          .orElse {
            renderedFormatTmpFileUris.headOption.flatMap { case (uri, format) =>
              val isUrlOnly = contentToSend match {
                case ContentToSend.Single(ContentToken.Rendered(_, true)) => true
                case _                                                    => false
              }
              if (isUrlOnly && uri.getScheme == "file") {
                if (Try(Option(externalContext.getRequest.getSession(true))).toOption.flatten.isEmpty)
                  throw new IllegalStateException("Session is required when sending `pdf-url` or `tiff-url`")

                XFormsAssetServerRoute.proxyURI(
                  urlString   = uri.toString,
                  contentType = RenderedFormat.SupportedRenderFormatsMediatypes(format).some
                )
              } else
                uri.some
            }
          }

      // Add the `boundary` parameter to the mediatype if needed
      def multipartContentTypeOpt =
        multipartTmpFileUriOpt.flatMap { case (_, boundary) => effectiveContentTypeOpt.map(ct => s"$ct; boundary=$boundary") }

      val sendActionParams =
        SendActionParams(
          uri                    = uri,
          method                 = method,
          relevanceHandling      = effectiveRelevanceHandling,
          annotateWith           = annotateWith,
          keepNonPersistedValues = keepNonPersistedValues,
          showProgress           = showProgress,
          responseIsResource     = false,
          formTargetOpt          = formTargetOpt,
          contentToSend          = contentToSend,
          dataFormatVersion      = dataFormatVersionNoneIfEdge.getOrElse(DataFormatVersion.Edge),
          pruneMetadata          = effectivePruneMetadata,
          pruneTmpAttMetadata    = true,
          replace                = ReplaceType.withName(replace),
          headersOpt             = headersOpt,
          serialization          = effectiveSerialization,
          binaryContentUrlOpt    = binaryContentUrlOpt,
          contentTypeOpt         = multipartContentTypeOpt.orElse(effectiveContentTypeOpt),
          isModeChange           = false,
        )

      debug(s"`send` action sending submission", List("params" -> sendActionParams.toString))
      withAnalyticsProcessTiming(ProcessOutcome.SubmittedSend) {
        trySendImpl(sendActionParams)
      }
    }

  def trySendImpl(params: SendActionParams): Option[XFormsSubmitDoneEvent] = {

    ensureDataCalculationsAreUpToDate()

    // Set `data-safe-override` as we know we are not losing data upon navigation. This happens:
    // - with changing mode (`tryChangeMode()`)
    // - when navigating away using the `send` action
    if (params.replace == ReplaceType.All)
      setvalue(persistenceInstance.rootElement / "data-safe-override", "true")

    Try(
      InternalServiceRestrictionContext.withUnrestrictedIf(params.isModeChange || ! isCurrentProcessRestricted) {
        sendThrowOnError(
          s"fr-send-submission",
          params.toPropertyValues
        )
      }
    ).recoverWith {
      case se: SubmitException if params.isModeChange =>
        val statusCodeOpt = se.e.statusCodeOpt
        Failure(
          ProcessError(
            errorType     =
              if (statusCodeOpt.exists(ProcessError.isPermissionStatusCode))
                ProcessErrorType.Permissions
              else
                ProcessErrorType.Internal,
            statusCodeOpt = statusCodeOpt,
            causeOpt      = Some(se)
          )
        )
    }.get
  }

  private[fr] def buildModeChangeQueryParams(
    currentDataFormatVersion: DataFormatVersion,
    preserveRenderedFormats : Boolean,
    extraParams             : List[(String, String)],
    paramsToExclude         : Set[String] = Set.empty,
  )(implicit
    formRunnerParams        : FormRunnerParams
  ): List[(String, String)] = {
    val excludedNames = paramsToExclude ++ extraParams.map(_._1)
    buildPublicStateParamsFromCurrent :::
    buildUserAndStandardParamsForModeChangeFromCurrent(currentDataFormatVersion, preserveRenderedFormats)
      .filterNot { case (name, _) => excludedNames(name) } :::
    extraParams
  }

  private def tryChangeModeImpl(
    replace                : ReplaceType,
    pathQuery              : PathWithParams, // may include rendered format or search navigation params
    sourceModeType         : ModeType,
    formTargetOpt          : Option[String] = None,
    showProgress           : Boolean        = true,
    responseIsResource     : Boolean        = false,
    preserveRenderedFormats: Boolean        = false,
    paramsToExclude        : Set[String]    = Set.empty,
  )(implicit
    formRunnerParams   : FormRunnerParams
  ): Option[XFormsSubmitDoneEvent] = {

    val currentDataFormatVersion = getOrGuessFormDataFormatVersion(frc.metadataInstance.map(_.rootElement))

    val (path, extraParams) = pathQuery

    val queryParams =
      buildModeChangeQueryParams(
        currentDataFormatVersion = currentDataFormatVersion,
        preserveRenderedFormats  = preserveRenderedFormats,
        extraParams              = extraParams,
        paramsToExclude          = paramsToExclude,
      )

    trySendImpl(
      SendActionParams(
        uri                    = PathUtils.recombineQuery(path, queryParams),
        method                 = HttpMethod.POST,
        relevanceHandling      = RelevanceHandling.Keep,
        annotateWith           = Set.empty,
        keepNonPersistedValues = true, // keep non-persisted values for mode change
        showProgress           = showProgress,
        responseIsResource     = responseIsResource,
        formTargetOpt          = formTargetOpt,
        contentToSend          = ContentToSend.Single(ContentToken.Xml),
        dataFormatVersion      = currentDataFormatVersion,
        pruneMetadata          = false,
        pruneTmpAttMetadata    = false,
        replace                = replace,
        headersOpt             = None,
        serialization          = ContentTypes.XmlContentType,
        binaryContentUrlOpt    = None,
        contentTypeOpt         = ContentTypes.XmlContentType.some,
        isModeChange           = true,
      )
    )
  }

  def tryNavigateToReview(params: ActionParams): ActionResult =
    tryChangeMode(Map(Some("mode") -> "view"))

  def tryNavigateToEdit(params: ActionParams): ActionResult =
    tryChangeMode(Map(Some("mode") -> "edit"))

  def tryChangeMode(params: ActionParams): ActionResult =
    ActionResult.trySync {
      implicit val formRunnerParams @ FormRunnerParams(app, form, _, Some(document), _, _) = FormRunnerParams()

      val modePublicNameString    = requiredParamByNameUseAvt(params, "change-mode", "mode")
      val preserveRenderedFormats = booleanParamByNameUseAvt (params, "preserve-rendered-formats", default = false)

      // For now, we don't exclude particular modes, but note:
      // - `new` -> `view` -> `new` should make sense
      // - `tiff` is excluded as it is a secondary mode
      // - `pdf` is explicitly excluded by symmetry with `tiff`

      if (! isSupportedDetailMode(modePublicNameString, excludeSecondaryModes = true) || modePublicNameString == FormRunnerDetailMode.Pdf.publicName)
        throw new IllegalArgumentException(s"Unsupported detail mode navigation for mode: `$modePublicNameString`")

      val searchNavInstanceOpt = topLevelInstance(PersistenceModel, "fr-search-navigation-instance")

      val searchNavParams =
        searchNavInstanceOpt
          .map(_.rootElement)
          .toList
          .flatMap { navRoot =>
            val searchParamOpt = navRoot.elemValueOpt("search-param").flatMap(_.trimAllToOpt)
            val posParamOpt    = navRoot.elemValueOpt("fallback-position").flatMap(_.trimAllToOpt)
            searchParamOpt.toList.map(SummarySearchContext.SearchParamName -> _) :::
              posParamOpt.toList.filter(_ => searchParamOpt.isDefined).map(SummarySearchContext.SearchPosParamName -> _)
          }

      tryChangeModeImpl(
        ReplaceType.All,
        s"/fr/$app/$form/$modePublicNameString/$document" -> searchNavParams,
        formRunnerParams.modeType(frc.customModes),
        preserveRenderedFormats = preserveRenderedFormats,
        paramsToExclude         =
          if (searchNavInstanceOpt.isDefined)
            Set(SummarySearchContext.SearchParamName, SummarySearchContext.SearchPosParamName)
          else
            Set.empty
      )
    }

  def tryNavigateSearchFirst(params: ActionParams): ActionResult =
    tryNavigateSearchNeighbor(SummarySearchNavigation.Direction.First)

  def tryNavigateSearchPrev(params: ActionParams): ActionResult =
    tryNavigateSearchNeighbor(SummarySearchNavigation.Direction.Previous)

  def tryNavigateSearchNext(params: ActionParams): ActionResult =
    tryNavigateSearchNeighbor(SummarySearchNavigation.Direction.Next)

  def tryNavigateSearchLast(params: ActionParams): ActionResult =
    tryNavigateSearchNeighbor(SummarySearchNavigation.Direction.Last)

  private def tryNavigateSearchNeighbor(direction: SummarySearchNavigation.Direction): ActionResult =
    ActionResult.trySync {
      implicit val formRunnerParams @ FormRunnerParams(app, form, _, Some(document), _, mode) = FormRunnerParams()

      val navInstanceOpt = topLevelInstance(PersistenceModel, "fr-search-navigation-instance")

      val encodedSearchOpt =
        navInstanceOpt
          .flatMap(_.rootElement.elemValueOpt("search-param"))
          .flatMap(_.trimAllToOpt)

      encodedSearchOpt.foreach { encodedSearch =>
        val fallbackPosOpt =
          navInstanceOpt
            .flatMap(_.rootElement.elemValueOpt("fallback-position"))
            .flatMap(SummarySearchNavigation.parsePositionOpt)

        val isDraft =
          formRunnerParams.isDraft.getOrElse(false)

        val appForm      = AppForm(app, form)
        val neighborsOpt =
          SummarySearchNavigation.resolveNeighbors(
            appForm             = appForm,
            documentId          = document,
            isDraft             = isDraft,
            encodedSearch       = encodedSearch,
            fallbackPositionOpt = fallbackPosOpt,
            fetchLast           = direction == SummarySearchNavigation.Direction.Last
          )

        // Update fr-search-navigation-instance with fresh state
        navInstanceOpt.foreach { navInstance =>
          val freshXml =
            SummarySearchNavigation.toNavigationXml(
              appForm             = appForm,
              currentMode         = mode,
              encodedSearch       = encodedSearch,
              fallbackPositionOpt = fallbackPosOpt,
              neighborsOpt        = neighborsOpt
            )
          insert(into = Nil, after = navInstance.rootElement, origin = freshXml)
        }

        val targetNeighborOpt =
          neighborsOpt.flatMap { neighbors =>
            direction match {
              case SummarySearchNavigation.Direction.First    => neighbors.first
              case SummarySearchNavigation.Direction.Previous => neighbors.previous
              case SummarySearchNavigation.Direction.Next     => neighbors.next
              case SummarySearchNavigation.Direction.Last     => neighbors.last
            }
          }

        val targetHrefOpt =
          targetNeighborOpt.flatMap(SummarySearchNavigation.buildNeighborHref(appForm, mode, _, encodedSearch))

        targetHrefOpt match {
          case Some(href) =>
            tryNavigate(Map(Some("uri") -> href))
          case None =>
            val resourceName =
              direction match {
                case SummarySearchNavigation.Direction.First | SummarySearchNavigation.Direction.Previous => "no-previous-document"
                case SummarySearchNavigation.Direction.Next  | SummarySearchNavigation.Direction.Last     => "no-next-document"
              }
            trySuccessMessage(Map(Some("resource") -> resourceName))
        }
      }
    }

  def tryOpenRenderedFormat(params: ActionParams): ActionResult =
    ActionResult.trySync {
      implicit val frParams: FormRunnerParams = FormRunnerParams()

      ensureDataCalculationsAreUpToDate()

      val renderedFormat =
        paramByNameUseAvt(params, "format")
          .flatMap(trimAllToOpt)
          .flatMap(RenderedFormat.withNameOption)
          .getOrElse(RenderedFormat.Pdf)

      // Q: Noticing we use `EscapeURI`, while `buildContentDispositionHeader` uses `URLEncoder.encode`. Any good
      // reason for this?
      val filename =
        EscapeURI.escape(FormRunnerActionsSupport.filenameForRenderedFormat(renderedFormat), "-_.~").toString

      val pathQuery =
        buildRenderedFormatPathWithParams(
          request      = renderedFormatRequest(params, renderedFormat),
          fullFilename = Some(filename)
        )

      val formTargetOpt =
        renderedFormat match {
          case RenderedFormat.Pdf | RenderedFormat.Tiff                                     => Some("_blank")
          case RenderedFormat.ExcelWithNamedRanges | RenderedFormat.XmlFormStructureAndData => None
        }

      withAnalyticsProcessTiming(ProcessOutcome.PdfCreated) {
        tryChangeModeImpl(
          replace            = ReplaceType.All,
          pathQuery          = pathQuery,
          sourceModeType     = frParams.modeType(frc.customModes),
          showProgress       = false,
          formTargetOpt      = formTargetOpt,
          responseIsResource = true
        )
      }
    }

  def clearRenderedFormatsResources(): Try[Unit] =
    Try {

      val childElems = FormRunnerActionsCommon.findUrlsInstanceRootElem.toList child *

      // Remove resource and temporary file if any
      childElems.map(_.stringValue).flatMap(trimAllToOpt).foreach { path =>
        XFormsAssetServerRoute.tryToRemoveDynamicResource(path, removeFile = true)
      }

      // Clear stored paths
      delete(childElems)
    }

  private val ParamsToExcludeUponModeChange: Set[String] =
    StateParamNames                   +
    DataMigrationBehaviorName         +
    DataFormatVersionName             +
    InternalStateParam

  private def buildPublicStateParamsFromCurrent(implicit frParams : FormRunnerParams): List[(String, String)] =
    buildPublicStateParams(
      lang        = frc.currentLang,
      embeddable  = inScopeContainingDocument.isEmbeddedFromUrlParam,
      formVersion = frParams.formVersion,
    )

  // Propagating these parameters is essential when switching modes and navigating between Form Runner pages, as they
  // are part of the state the user expects to be kept.
  //
  // We didn't use to propagate `fr-language`, as the current language is kept in the session. But this caused an issue,
  // see https://github.com/orbeon/orbeon-forms/issues/2110. So now we keep it when switching mode only.
  def buildPublicStateParams(
    lang       : String,
    embeddable : Boolean,
    formVersion: Int
  ): List[(String, String)] =
    List(
      frc.LanguageParam    -> lang,
      EmbeddableParam      -> embeddable.toString,
      frc.FormVersionParam -> formVersion.toString
    )

  private def buildUserAndStandardParamsForModeChangeFromCurrent(
    dataFormatVersion      : DataFormatVersion,
    preserveRenderedFormats: Boolean
  ): List[(String, String)] =
    buildUserAndStandardParamsForModeChange(
      userParams          = inScopeContainingDocument.getRequestParameters,
      dataFormatVersion   = dataFormatVersion,
      privateModeMetadata = privateModeMetadataFromCurrent(preserveRenderedFormats)
    )

  def privateModeMetadataFromCurrent(preserveRenderedFormats: Boolean) =
    PrivateModeMetadata(
      authorizedOperations = Operations.parseFromString(FormRunner.authorizedOperationsString),
      workflowStage        = FormRunner.documentWorkflowStage,
      created              = FormRunner.documentCreatedDateAsInstant,
      lastModified         = FormRunner.documentModifiedDateAsInstant,
      eTag                 = FormRunner.documentEtag,
      dataStatus           = if (FormRunner.isFormDataSaved) DataStatus.Clean else DataStatus.Dirty,
      autosaveStatus       = if (FormRunner.isFormDataAutosaved) DataStatus.Clean else DataStatus.Dirty,
      saved                = FormRunner.isDocumentSaved,
      renderedFormats      = if (preserveRenderedFormats) renderedFormatsMap(createHardLinks = true) else Map.empty
    )

  def filterParamsToExcludeUponModeChange[T](p: Iterable[(String, T)]): Iterable[(String, T)] =
    p filterNot { case (name, _) => ParamsToExcludeUponModeChange(name) }

  def buildUserAndStandardParamsForModeChange(
    userParams         : Iterable[(String, List[String])],
    dataFormatVersion  : DataFormatVersion,
    privateModeMetadata: PrivateModeMetadata,
  ): List[(String, String)] = {

    val standardParams =
      buildStandardParamsForModeChange(
        dataFormatVersion   = dataFormatVersion,
        privateModeMetadata = privateModeMetadata,
      )

    val filteredUserParams =
      for {
        (name, values) <- filterParamsToExcludeUponModeChange(userParams)
        value          <- values
      } yield
        name -> value

    standardParams ::: filteredUserParams.toList
  }

  // https://github.com/orbeon/orbeon-forms/issues/2999
  // https://github.com/orbeon/orbeon-forms/issues/5437
  // https://github.com/orbeon/orbeon-forms/issues/7157
  def buildStandardParamsForModeChange(
    dataFormatVersion    : DataFormatVersion,
    privateModeMetadata  : PrivateModeMetadata,
  ): List[(String, String)] =
    (DataMigrationBehaviorName -> DataMigrationBehavior.Disabled.entryName)                               ::
    (DataFormatVersionName     -> dataFormatVersion.entryName)                                            ::
    (InternalStateParam        -> FormRunnerExternalMode.encryptPrivateModeMetadata(privateModeMetadata)) ::
    Nil

  private def renderedFormatRequest(params: ActionParams, format: RenderedFormat): RenderedFormatRequest =
    RenderedFormatRequest.fromActionParams(
      params                       = params,
      format                       = format,
      frFormAttachmentsRootElemOpt = FormRunnerActionsCommon.findFrFormAttachmentsRootElem,
      defaultLang                  = frc.currentLang
    )

  private def buildRenderedFormatPathWithParams(
    request     : RenderedFormatRequest,
    fullFilename: Option[String]
  )(implicit
    frParams    : FormRunnerParams
  ): PathWithParams = {

    val FormRunnerParams(app, form, _, Some(document), _, _) = frParams

    val filenameParams = fullFilename.toList.map("fr-rendered-filename" ->)

    def pathPrefix(usePagePath: Boolean) =
      s"/fr/${if (usePagePath) "" else "service/"}$app/$form"

    request match {
      case PrintRequest(format, pdfRendering) =>
        val urlParams = filenameParams ::: createPdfOrTiffParams(pdfRendering)
        s"${pathPrefix(usePagePath = fullFilename.isDefined)}/${format.entryName}/$document" -> urlParams
      case ExportRequest(format) =>
        s"${pathPrefix(usePagePath = false)}/export/$document?export-format=${format.entryName}" -> filenameParams
    }
  }

  private def renderedFormatsMap(createHardLinks: Boolean): Map[String, URI] =
    FormRunnerActionsCommon
      .findUrlsInstanceRootElem
      .toList
      .child(*)
      .collect { case elem if elem.stringValue.nonAllBlank => elem.localname -> URI.create(elem.stringValue)}
      .map { case (format, fileUri) =>
        val fileUriMaybeHardLink =
          if (createHardLinks)
            FileItemSupport.createHardLinkForTmpFileExpireWithSession(fileUri)
          else
            fileUri

        format -> fileUriMaybeHardLink
      }
      .toMap

  // Create if needed and return the element key name
  def tryCreateRenderedFormatIfNeeded(
    request                : RenderedFormatRequest,
    createHardLinkIfPresent: Boolean
  )(implicit
    frParams               : FormRunnerParams,
    externalContext        : ExternalContext
  ): Try[(URI, String)] =
    Try {

      val currentFormLang = frc.currentLang

      renderedFormatPathOpt(
        urlsInstanceRootElem = FormRunnerActionsCommon.findUrlsInstanceRootElem.get,
        request              = request,
        defaultLang          = currentFormLang
      ) match {
        case Some(pathToTmpFileWithKey) if java.nio.file.Path.of(pathToTmpFileWithKey._1).toFile.exists() && createHardLinkIfPresent =>
          // The file exists, but we must create a hard link to it and return that instead of the original path/URI
          FileItemSupport.createHardLinkForTmpFileExpireWithSession(pathToTmpFileWithKey._1) -> pathToTmpFileWithKey._2
        case Some(pathToTmpFileWithKey) if java.nio.file.Path.of(pathToTmpFileWithKey._1).toFile.exists() =>
          // The file exists, and we return the original path/URI
          pathToTmpFileWithKey
        case Some(_) | None =>
          // The file doesn't exist, create/update it and return the path/URI

          val hasOrCanCreateSession =
            Try(Option(externalContext.getRequest.getSession(true))).toOption.flatten.isDefined

          if (! hasOrCanCreateSession)
            XFormsAssetServerRoute.ensureRequestDynamicResources(externalContext.getRequest)

          val pathQuery =
            buildRenderedFormatPathWithParams(
              request      = request,
              fullFilename = None
            )

          tryChangeModeImpl(
            replace        =
              request match {
                case _: PrintRequest  => ReplaceType.Instance
                case _: ExportRequest => ReplaceType.Binary
              },
            pathQuery      = pathQuery,
            sourceModeType = frParams.modeType(frc.customModes)
          ).get

          locally {

            val responseInstance = topLevelInstance(FormModel, "fr-send-submission-response").get

            val node =
              getOrCreateRenderedFormatPathElemOpt(
                urlsInstanceRootElem = FormRunnerActionsCommon.findUrlsInstanceRootElem.get,
                request              = request,
                defaultLang          = currentFormLang,
                create               = true
              ).get

            responseInstance.rootElement.stringValue.trimAllToOpt.foreach { pathToTmpFileOrDynamic =>

              val pathToTmpFile =
                XFormsAssetServerRoute
                  .findDynamicResource(pathToTmpFileOrDynamic)
                  .map(_.uri.toString)
                  .getOrElse(pathToTmpFileOrDynamic)

              if (! hasOrCanCreateSession) {
                val fileUri = URI.create(pathToTmpFile)
                if (fileUri.getScheme == "file")
                  FileItemSupport.deleteFileOnRequestEnd(java.nio.file.Path.of(UriUtils.removeQueryAndFragment(fileUri)).toFile)
              }

              setvalue(
                ref   = node,
                value = pathToTmpFile
              )
            }

            URI.create(node.stringValue) -> node.localname
          }
      }
    }
}
