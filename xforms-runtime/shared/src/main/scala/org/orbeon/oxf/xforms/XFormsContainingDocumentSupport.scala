/**
 * Copyright (C) 2014 Orbeon, Inc.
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
package org.orbeon.oxf.xforms

import cats.effect.IO
import cats.syntax.option.*
import org.log4s
import org.log4s.LogLevel
import org.orbeon.datatypes.{MaximumCurrentFiles, MaximumFiles, MaximumSize}
import org.orbeon.oxf.cache.Cacheable
import org.orbeon.oxf.common.{OXFException, ValidationException}
import org.orbeon.oxf.externalcontext.{ExternalContext, UrlRewriteMode}
import org.orbeon.oxf.http.{Headers, SessionExpiredException}
import org.orbeon.oxf.logging.LifecycleLogger
import org.orbeon.oxf.util.*
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.StaticXPath.CompiledExpression
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.XFormsProperties.*
import org.orbeon.oxf.xforms.action.actions.XFormsDispatchAction
import org.orbeon.oxf.xforms.analysis.ElementAnalysis
import org.orbeon.oxf.xforms.analysis.controls.LHHA
import org.orbeon.oxf.xforms.analytics.{RequestStats, RequestStatsImpl}
import org.orbeon.oxf.xforms.control.{XFormsControl, XFormsSingleNodeControl}
import org.orbeon.oxf.xforms.event.*
import org.orbeon.oxf.xforms.event.ClientEvents.*
import org.orbeon.oxf.xforms.event.EventCollector.ErrorEventCollector
import org.orbeon.oxf.xforms.event.XFormsEvent.*
import org.orbeon.oxf.xforms.event.XFormsEvents.*
import org.orbeon.oxf.xforms.function.xxforms.ValidationFunctionNames
import org.orbeon.oxf.xforms.logging.XFormsLoggingContextSupport
import org.orbeon.oxf.xforms.model.{InstanceData, XFormsModel}
import org.orbeon.oxf.xforms.processor.ScriptBuilder
import org.orbeon.oxf.xforms.state.{LockResponse, RequestParameters, XFormsStateManager}
import org.orbeon.oxf.xforms.submission.{AsyncConnectResult, TwoPassSubmissionParameters}
import org.orbeon.oxf.xforms.upload.{AllowedMediatypes, UploadCheckerLogic, UploadSupport}
import org.orbeon.oxf.xforms.xbl.XBLContainer
import org.orbeon.oxf.xml.XMLConstants
import org.orbeon.oxf.xml.dom.Extensions.*
import org.orbeon.xforms.*
import org.orbeon.xforms.Constants.FormId
import org.orbeon.xforms.runtime.{DelayedEvent, XFormsObject}
import shapeless.syntax.typeable.*

import java.net.URI
import java.util.concurrent.locks.Lock
import scala.annotation.tailrec
import scala.collection.{immutable, mutable}
import shapeless.Typeable
import scala.util.{Failure, Success, Try}


object XFormsContainingDocumentSupport {

  def withDocumentAcquireLock[T](uuid: String, timeout: Long)(block: XFormsContainingDocument => T): Try[T] =
    withLock(RequestParameters(uuid, None, None, None, None), timeout) {
      case Some(containingDocument) =>
        withUpdateResponse(containingDocument, ignoreSequence = true)(block(containingDocument))
      case None =>
        // This happens if the timeout expires!
        throw new IllegalStateException
    }

  def withLock[T](params: RequestParameters, timeout: Long)(block: Option[XFormsContainingDocument] => T): Try[T] =
    XFormsLoggingContextSupport.withUuid(params.uuid) {

      implicit val ec: ExternalContext = XFormsCrossPlatformSupport.externalContext

      LifecycleLogger.eventAssumingRequest("xforms", "before document lock", List("uuid" -> params.uuid, "sequence" -> params.sequenceOpt.toString))

      XFormsStateManager.acquireDocumentLock(params.uuid, timeout) match {
        case LockResponse.Success(lock) =>

          LifecycleLogger.eventAssumingRequest(
            "xforms",
            "got document lock",
            LifecycleLogger.basicRequestDetailsAssumingRequest(
              List(
                "uuid"     -> params.uuid,
                "sequence" -> params.sequenceOpt.toString,
                "wait"     -> LifecycleLogger.formatDelay(System.currentTimeMillis)
              )
            )
          )

          XFormsStateManager.beforeUpdate(params, disableDocumentCache = false) match {
            case some @ Some(containingDocument) =>
              XFormsLoggingContextSupport.withDocument(containingDocument) {
                try {
                  def afterUpdate(keepDocument: Boolean): Unit =
                    XFormsStateManager.afterUpdate(containingDocument, keepDocument, disableDocumentCache = false)
                  try {
                    val result = block(some)
                    afterUpdate(keepDocument = true)
                    Success(result)
                  } catch {
                    // On failure, remove document from the session unless caused by an unexpected sequence number
                    // For UnexpectedSequenceNumberException, we keep the document's sequence number unchanged
                    // but still need to call afterUpdate to put the document back in the cache
                    case e: UnexpectedSequenceNumberException => afterUpdate(keepDocument = true) ; Failure(e)
                    case t: Throwable                         => afterUpdate(keepDocument = false); Failure(t)
                  }
                } finally {
                  XFormsStateManager.unregisterInFlightDocument(containingDocument.uuid)
                  XFormsStateManager.releaseDocumentLock(lock)
                }
              }
            case None =>
              // https://github.com/orbeon/orbeon-forms/issues/5402
              Failure(SessionExpiredException("Document not found in store. Unable to process incoming request."))
          }
        case LockResponse.Busy =>
          LifecycleLogger.eventAssumingRequest("xforms", "document lock busy (zero timeout)", List("uuid" -> params.uuid, "sequence" -> params.sequenceOpt.toString))
          Success(block(None))
        case LockResponse.Timeout =>
          LifecycleLogger.eventAssumingRequest("xforms", "document lock timeout", List("uuid" -> params.uuid, "sequence" -> params.sequenceOpt.toString))
          Success(block(None))
        case LockResponse.Failure(t) =>
          Failure(t)
      }
    }

  def withUpdateResponse[T](containingDocument: XFormsContainingDocument, ignoreSequence: Boolean)(block: => T): T = {
    XFormsStateManager.beforeUpdateResponse(containingDocument, ignoreSequence = ignoreSequence)
    val result = block
    XFormsStateManager.afterUpdateResponse(containingDocument)
    result
  }
}

abstract class XFormsContainingDocumentSupport
  extends XBLContainer(
    _effectiveId         = Constants.DocumentId,
    prefixedId           = Constants.DocumentId,
    fullPrefix           = "",
    parentXBLContainer   = None,
    associatedControlOpt = None,
    innerScope           = null
  ) with ContainingDocumentLogging
    with ContainingDocumentTransientState
    with ContainingDocumentMisc
    with ContainingDocumentUpload
    with ContainingDocumentEvent
    with ContainingDocumentProperties
    with ContainingDocumentRequestStats
    with ContainingDocumentRequest
    with ContainingDocumentDelayedEvents
    with ContainingDocumentClientState
    with XFormsDocumentLifecycle[ExternalContext.Response]
    with ContainingDocumentCacheable
    with ContainingDocumentAttributes
    with XFormsObject {

  self: XFormsContainingDocument =>
}


trait ContainingDocumentTransientState {

  self: XBLContainer & ContainingDocumentDelayedEvents =>

  import CollectionUtils.*

  def getShowMaxRecoverableErrors: Int
  def findControlByEffectiveId(effectiveId: String): Option[XFormsControl]

  private class TransientState {

    var byName                   : Map[String, Any] = Map.empty[String, Any]

    var nonJavaScriptLoadsToRun  : Vector[Load] = Vector.empty
    var scriptsToRun             : Vector[Either[Load, Either[ScriptInvocation, CallbackInvocation]]] = Vector.empty

    var replaceAllFuture         : Option[IO[AsyncConnectResult]] = None
    var gotSubmissionReplaceAll  : Boolean = false
    var gotSubmissionRedirect    : Boolean = false

    var messagesToRun            : Vector[Message] = Vector.empty
    var serverErrors             : Vector[ServerError] = Vector.empty

    var helpEffectiveControlId   : Option[String] = None
  }

  private var transientState: TransientState = new TransientState

  def setTransientState[T](name: String, value: T): Unit =
    transientState.byName += name -> value

  def getTransientState[T: Typeable](name: String): Option[T] =
    transientState.byName.get(name) flatMap (_.cast[T])

  def removeTransientState(name: String): Unit =
    transientState.byName -= name

  def clearTransientState(): Unit =
    transientState = new TransientState

  def addScriptToRun(scriptInvocation: ScriptInvocation): Unit =
    transientState.scriptsToRun :+= Right(Left(scriptInvocation))

  def addCallbackToRun(scriptInvocation: CallbackInvocation): Unit =
    transientState.scriptsToRun :+= Right(Right(scriptInvocation))

  def getScriptsToRun: immutable.Seq[Either[Load, Either[ScriptInvocation, CallbackInvocation]]] = transientState.scriptsToRun

  def addLoadToRun(load: Load): Unit =
    findTwoPassSubmitEvents match {
      case Nil =>
        if (load.isJavaScript)
          transientState.scriptsToRun :+= Left(load)
        else
          transientState.nonJavaScriptLoadsToRun :+= load
      case _ =>
        throw new OXFException("Unable to run a two-pass submission and `xf:load` within a same action sequence.") // TODO: we could in some cases!
    }

  def getNonJavaScriptLoadsToRun: immutable.Seq[Load] = transientState.nonJavaScriptLoadsToRun

  def getReplaceAllFuture: Option[IO[AsyncConnectResult]] = transientState.replaceAllFuture

  def setReplaceAllFuture(eval: IO[AsyncConnectResult]): Unit =
    transientState.replaceAllFuture = Some(eval.ensuring(_ ne null))

  def setGotSubmissionReplaceAll(): Unit = {
    if (transientState.gotSubmissionReplaceAll)
      throw new OXFException("Unable to run a second submission with `replace=\"all\"` within a same action sequence.")
    transientState.gotSubmissionReplaceAll = true
  }

  def isGotSubmissionReplaceAll: Boolean = transientState.gotSubmissionReplaceAll

  def setGotSubmissionRedirect(): Unit = {
    if (transientState.gotSubmissionRedirect)
      throw new OXFException("Unable to run a second submission with `replace=\"all\"` redirection within a same action sequence.")
    transientState.gotSubmissionRedirect = true
  }

  def isGotSubmissionRedirect: Boolean = transientState.gotSubmissionRedirect

  // Add an XForms message to send to the client.
  def addMessageToRun(message: String, level: String): Unit =
    transientState.messagesToRun :+= Message(message, level)

  def getMessagesToRun: immutable.Seq[Message] = transientState.messagesToRun

  def addServerError(serverError: ServerError): Unit = {
    val maxErrors = getShowMaxRecoverableErrors
    if (maxErrors > 0 && transientState.serverErrors.size < maxErrors)
      transientState.serverErrors :+= serverError
  }

  def getServerErrors: immutable.Seq[ServerError] = transientState.serverErrors

  // Tell the client that help must be shown for the given effective control id.
  // This can be called several times, but only the last control id is remembered.
  def setClientHelpEffectiveControlId(effectiveControlId: String): Unit =
    transientState.helpEffectiveControlId = Option(effectiveControlId)

  def getClientHelpControlEffectiveId: Option[String] =
    for {
      controlId         <- transientState.helpEffectiveControlId
      xformsControl     <- findControlByEffectiveId(controlId)
      singleNodeControl <- xformsControl.narrowTo[XFormsSingleNodeControl]
      if singleNodeControl.isRelevant
    } yield
      controlId
}

trait ContainingDocumentUpload {

  def controls       : XFormsControls
  def staticState    : XFormsStaticState
  def getDefaultModel: XFormsModel
  def getRequestStats: RequestStats
  def uploadSupport  : UploadSupport

  def getUploadChecker: UploadCheckerLogic = UploadChecker

  // NOTE: The control no longer loads `NCName` custom MIPs during refresh. So we go to the
  // bound node instead.
  // See also https://github.com/orbeon/orbeon-forms/issues/3721.
  private def customMipForControl(controlEffectiveId: String, mipName: String) =
    controls.getCurrentControlTree.findControl(controlEffectiveId) flatMap
      (_.cast[XFormsSingleNodeControl])    flatMap
      (_.boundNodeOpt) flatMap (InstanceData.findCustomMip(_, mipName))

  private object UploadChecker extends UploadCheckerLogic {

    def attachmentMaxSizeValidationMipFor(controlEffectiveId: String, validationFunctionName: String): Option[String] = {
      // Try an optional old validation name first, for backward compatibility
      ValidationFunctionNames.oldName(validationFunctionName).flatMap(customMipForControl(controlEffectiveId, _)) orElse
      customMipForControl(controlEffectiveId, validationFunctionName)
    }

    def currentUploadSizeAggregateForControl(controlEffectiveId: String): Option[Long] =
      uploadSupport.currentUploadSizeAggregateForControl(controls, controlEffectiveId)

    def currentUploadFilesForControl(controlEffectiveId: String): Option[Int] =
      uploadSupport.currentUploadFilesForControl(controls, controlEffectiveId)


    def currentUploadSizeAggregateForForm: Option[Long] =
      uploadSupport.currentUploadSizeAggregateForForm(controls)

    def uploadMaxSizePerFileProperty: MaximumSize             = staticState.uploadMaxSizePerFile
    def uploadMaxSizeAggregatePerControlProperty: MaximumSize = staticState.uploadMaxSizeAggregatePerControl
    def uploadMaxSizeAggregatePerFormProperty: MaximumSize    = staticState.uploadMaxSizeAggregatePerForm
    override def uploadMaxFilesPerControlProperty: MaximumFiles =
      staticState.staticStringProperty(UploadMaxFilesPerControlProperty).trimAllToOpt
        .flatMap(MaximumFiles.unapply)
        .getOrElse(MaximumFiles.UnlimitedFiles)
  }

  def getUploadConstraintsForControl(controlEffectiveId: String): (MaximumSize, MaximumCurrentFiles, AllowedMediatypes) = {

    val allowedMediatypesMaybeRange = {

      def fromCommonConstraint =
        customMipForControl(controlEffectiveId, ValidationFunctionNames.UploadMediatypes) flatMap
          AllowedMediatypes.unapply

      def fromFormSetting =
        staticState.staticStringProperty(UploadMediatypesProperty).trimAllToOpt flatMap
          AllowedMediatypes.unapply

      fromCommonConstraint orElse
        fromFormSetting    getOrElse
        AllowedMediatypes.AllowedAnyMediatype
    }

    val allowedFiles =
      UploadChecker.uploadMaxFilesForControl(controlEffectiveId) match {
        case MaximumFiles.LimitedFiles(max) =>
          val currentFiles = UploadChecker.currentUploadFilesForControl(controlEffectiveId)
          MaximumCurrentFiles.LimitedFiles(currentFiles.getOrElse(0), max)
        case MaximumFiles.UnlimitedFiles    =>
          MaximumCurrentFiles.UnlimitedFiles
      }

    (
      UploadChecker.uploadMaxSizeForControl(controlEffectiveId),
      allowedFiles,
      allowedMediatypesMaybeRange
    )
  }
}

trait ContainingDocumentMisc {

  self: XBLContainer =>

  protected def initializeModels(): Unit = {
    initializeModels(List(XFORMS_MODEL_CONSTRUCT))
    XFormsLoggingContextSupport.refreshDocumentContext(containingDocument)
    initializeModels(List(XFORMS_MODEL_CONSTRUCT_DONE, XFORMS_READY))
    XFormsLoggingContextSupport.refreshDocumentContext(containingDocument)
  }

  // A sequence number used for dependencies
  // This doesn't need to be serialized/deserialized as it's only used internally
  private var _lastModelSequenceNumber = 0
  def nextModelSequenceNumber() = {
    _lastModelSequenceNumber += 1
    _lastModelSequenceNumber
  }
}

trait ContainingDocumentEvent {

  self: XBLContainer =>

  private var eventStack: List[XFormsEvent] = Nil

  // The top-level document/model container must have at least one model
  def getDefaultModel: XFormsModel =
    findDefaultModel.getOrElse(throw new IllegalStateException)

  def startHandleEvent(event: XFormsEvent): Unit                = eventStack ::= event
  def endHandleEvent()                    : Unit                = eventStack = eventStack.tail
  def currentEventOpt                     : Option[XFormsEvent] = eventStack.headOption

  def withOutermostActionHandler[T](block: => T): T = {
    val r = block
    if (isRelevant)
      synchronizeAndRefresh()
    r
  }

  def maybeWithOutermostActionHandler[T](cond: Boolean)(block: => T): T =
    if (cond)
      withOutermostActionHandler(block)
    else
      block
}

trait ContainingDocumentProperties {

  def staticState    : XFormsStaticState
  def getDefaultModel: XFormsModel
  def getRequestStats: RequestStats

  def disableUpdates: Boolean
  def initializing: Boolean

  // Whether the document supports updates
  private lazy val _supportUpdates = ! (disableUpdates || isNoUpdates)
  def supportUpdates = _supportUpdates

  // Used by the `property()` function
  // Returns: `Int | Boolean | String`
  def getProperty(propertyName: String): Any =
    propertyName match {
      case ReadonlyAppearanceProperty => if (staticReadonly) ReadonlyAppearanceStaticValue else ReadonlyAppearanceDynamicValue
      case NoscriptProperty           => false
      case EncryptItemValuesProperty  => encodeItemValues
      case OrderProperty              => lhhacOrder // `(List[String], List[String])` FIXME
      case _                          => staticState.propertyMaybeAsExpression(propertyName).left.getOrElse(throw new IllegalArgumentException) // `Int | Boolean | String`
    }

  private object Memo {
    private val cache = mutable.Map.empty[String, Any]

    private def memo[T](name: String, get: => T) =
      cache.getOrElseUpdate(name, get).asInstanceOf[T]

    def staticStringProperty (name: String) = memo(name, staticState.staticStringProperty(name))
    def staticBooleanProperty(name: String) = memo(name, staticState.staticBooleanProperty(name))
    def staticIntProperty    (name: String) = memo(name, staticState.staticIntProperty(name))

    def staticBooleanProperty[T](name: String, pred: T => Boolean) =
      memo(name, pred(staticState.staticProperty(name).asInstanceOf[T]))

    def dynamicProperty[T](name: String, convert: String => T) =
      memo[T](
        name,
        convert(
          staticState.propertyMaybeAsExpression(name) match {
            case Left(value) => value.toString
            case Right(expr) => evaluateStringPropertyAVT(expr)
          }
        )
      )

    def evaluateStringPropertyAVT(expr: CompiledExpression) = {
      val defaultModel   = getDefaultModel
      val bindingContext = defaultModel.getDefaultEvaluationContext
      XPath.evaluateAsString(
        contextItems       = bindingContext.nodeset,
        contextPosition    = bindingContext.position,
        compiledExpression = expr,
        functionContext    = defaultModel.getContextStack.getFunctionContext(defaultModel.effectiveId, bindingContext),
        variableResolver   = defaultModel.variableResolver
      )(getRequestStats.getReporter)
    }
  }

  import Memo.*

  // Dynamic properties
  def staticReadonly: Boolean =
    dynamicProperty(
      ReadonlyAppearanceProperty,
      _ == ReadonlyAppearanceStaticValue
    )

  def encodeItemValues: Boolean =
    dynamicProperty(
      EncryptItemValuesProperty,
      _.toBoolean
    )

  def lhhacOrder: (List[String], List[String]) =
    dynamicProperty(
      OrderProperty,
      LHHA.getBeforeAfterOrderTokens
    )

  def staticReadonlyHint: Boolean =
    dynamicProperty(
      StaticReadonlyHintProperty,
      _.toBoolean
    )

  def staticReadonlyAlert: Boolean =
    dynamicProperty(
      StaticReadonlyAlertProperty,
      _.toBoolean
    )

  def hostLanguage: String =
    dynamicProperty(
      HostLanguage,
      identity
    )

  def rFallbackLang: Option[String] =
    dynamicProperty(
      RFallbackLang,
      _.trimAllToOpt
    )

  def isNoUpdates: Boolean =
    dynamicProperty(
      NoUpdates,
      _.toBoolean
    )

  // Static properties
  def isOptimizeGetAllSubmission            = staticBooleanProperty(OptimizeGetAllProperty)
  def isExposeXPathTypes                    = staticBooleanProperty(ExposeXpathTypesProperty)
  def isSessionHeartbeat                    = staticBooleanProperty(SessionHeartbeatProperty)
  def isXForms11Switch                      = staticBooleanProperty(Xforms11SwitchProperty)
  def isClientStateHandling                 = staticBooleanProperty[String](StateHandlingProperty, _ == StateHandlingClientValue)
  def isReadonlyAppearanceStaticSelectFull  = staticBooleanProperty[String](ReadonlyAppearanceStaticSelectProperty, _ == "full")
  def isReadonlyAppearanceStaticSelect1Full = staticBooleanProperty[String](ReadonlyAppearanceStaticSelect1Property, _ ==  "full")

  def getLabelElementName                   = staticStringProperty(LabelElementNameProperty)
  def getHintElementName                    = staticStringProperty(HintElementNameProperty)
  def getHelpElementName                    = staticStringProperty(HelpElementNameProperty)
  def getAlertElementName                   = staticStringProperty(AlertElementNameProperty)
  def getLabelAppearances                   = staticStringProperty(LabelAppearanceProperty).tokenizeToSet
  def getHintAppearances                    = staticStringProperty(HintAppearanceProperty).tokenizeToSet
  def getHelpAppearance                     = staticStringProperty(HelpAppearanceProperty)
  def getDateFormatInput                    = staticStringProperty(DateFormatInputProperty)
  def a11yFocusOnGroups                     = staticBooleanProperty(A11yFocusOnGroupsProperty)

  def getShowMaxRecoverableErrors           = staticIntProperty(ShowRecoverableErrorsProperty)
  def getSubmissionPollDelay                = staticIntProperty(AsyncSubmissionPollDelay)
  def getAjaxFullUpdateThreshold            = staticIntProperty(AjaxUpdateFullThreshold)

  def isLocalSubmissionForward =
    staticBooleanProperty(LocalSubmissionForwardProperty) &&
    staticBooleanProperty(OptimizeLocalSubmissionReplaceAllProperty)

  import ContainingDocumentProperties.*

  def getTypeOutputFormat(typeName: String) =
    SupportedTypesForOutputFormat(typeName) option
      staticStringProperty(TypeOutputFormatPropertyPrefix + typeName)

  def getTypeInputFormat(typeName: String) = {
    require(SupportedTypesForInputFormat(typeName))
    staticStringProperty(TypeInputFormatPropertyPrefix + typeName)
  }
}

private object ContainingDocumentProperties {
  val SupportedTypesForOutputFormat = Set("date", "time", "dateTime", "decimal", "integer", "float", "double")
  val SupportedTypesForInputFormat  = Set("date", "time")
}

trait ContainingDocumentLogging {

  self: XBLContainer =>

  private final val indentation        = new IndentedLogger.Indentation
  private final val indentedLoggersMap = mutable.HashMap[String, IndentedLogger]()

  // Q: Why do we use different instances of `IndentedLogger` for different categories, since the indentation is
  // shared? A: Because the `IndentedLogger` instance contains whether debug logging is enabled for the category.
  // But could there be a more straightforward way to do this?
  //
  // Categories:
  // - "submission"
  // - "event"
  // - "form-builder"
  // - "form-runner"
  // - "action"
  // - "model"
  // - "dependencies"
  // - "rpc"
  // - "process"
  // - "document"
  // - "control"
  def getIndentedLogger(loggingCategory: String): IndentedLogger =
    indentedLoggersMap.getOrElseUpdate(
      loggingCategory,
      Loggers.newIndentedLogger(loggingCategory, indentation)
    )

  val indentedLogger: IndentedLogger = getIndentedLogger("document")

  private val loggersMap = mutable.HashMap[String, log4s.Logger]()

  def logMessage(name: String, level: LogLevel, message: String, collector: ErrorEventCollector): Unit = {

    val logger = loggersMap.getOrElseUpdate(name, LoggerFactory.createLogger(name))

    level match {
      case log4s.Trace => logger.trace(message)
      case log4s.Debug => logger.debug(message)
      case log4s.Info  => logger.info(message)
      case log4s.Warn  => logger.warn(message)
      case log4s.Error => logger.error(message)
    }

    self.findObjectByEffectiveId("fr-console-server") foreach { inspector =>
      XFormsDispatchAction.dispatch(
        eventName       = "xxforms-log",
        target          = inspector.asInstanceOf[XFormsEventTarget],
        bubbles         = false,
        cancelable      = false,
        properties      = Map(
          "level"   -> level.toString.some,
          "message" -> message.some
        ),
        delayOpt        = None,
        showProgress    = false,
        allowDuplicates = false,
        collector       = collector
      )
    }
  }
}

trait ContainingDocumentRequestStats {

  private var _requestStats = RequestStatsImpl()
  def getRequestStats = _requestStats

  def clearRequestStats(): Unit =
    _requestStats = RequestStatsImpl()
}

trait ContainingDocumentRequest {

  def staticState : XFormsStaticState

  private var _requestInformation: RequestInformation = null

  def getDeploymentType        = _requestInformation.deploymentType
  def getRequestMethod         = _requestInformation.requestMethod
  def getRequestContextPath    = _requestInformation.requestContextPath
  def getRequestPath           = _requestInformation.requestPath
  def getRequestHeaders        = _requestInformation.requestHeaders
  def getRequestParameters     = _requestInformation.requestParameters
  def getContainerType         = _requestInformation.containerType
  def getContainerNamespace    = _requestInformation.containerNamespace // always "" for servlets.
  def getVersionedPathMatchers = _requestInformation.versionedPathMatchers

  def getRequestUri: URI = {
    val queryString = PathUtils.encodeSimpleQuery(getRequestParameters.iterator.flatMap { case (k, v) => v.iterator.map(k -> _) })
    new URI(null, null, getRequestPath, queryString, null)
  }

  def headersGetter: String => Option[List[String]] = getRequestHeaders.get
  def getFirstHeaderIgnoreCase(name: String): Option[String] = Headers.firstItemIgnoreCase(getRequestHeaders, name)
  def getFirstParamAsString   (name: String): Option[String] = getRequestParameters.get(name).flatMap(_.headOption)

  def isPortletContainer       = _requestInformation.containerType == "portlet"
  def embeddingTypeFromHeaders = _requestInformation.embeddingType

  def isEmbeddedFromUrlParam: Boolean =
    _requestInformation.requestParameters.get(ExternalContext.EmbeddableParam) map (_.head) contains true.toString

  def isEmbeddedFromHeaderOrUrlParam: Boolean = embeddingTypeFromHeaders.isDefined || isEmbeddedFromUrlParam

  def isServeInlineResources   = staticState.isInlineResources || _requestInformation.forceInlineResources

  // Was `protected[xforms]` but we need to call from offline. Find better solution.
  def setRequestInformation(requestInformation: RequestInformation): Unit =
    this._requestInformation = requestInformation

  def getRequestInformation: RequestInformation =
    _requestInformation

  def namespaceId(id: CharSequence): String =
    if (id == null)
      null
    else
      getContainerNamespace + id

  def deNamespaceId(id: String): String = {
    if (id == null)
      return null
    val containerNamespace = getContainerNamespace
    if (containerNamespace.nonEmpty && id.startsWith(containerNamespace))
      id.substring(containerNamespace.length)
    else
      id
  }

  def getNamespacedFormId: String =
    namespaceId(FormId)

  /**
   * Resolve a URI string against an element, taking into account ancestor xml:base attributes for
   * the resolution, and using the document's request URL as a base.
   *
   * @param analysis           element analysis used to start resolution (if null, no resolution takes place)
   * @param uri                URI to resolve
   * @return resolved URI
   */
  def resolveXMLBase(analysis: ElementAnalysis, uri: String): URI =
    try {
      if (analysis eq null) {
        URI.create(uri)
      } else {
        analysis.compileElementOpt match {
          case Some(elem) =>
            elem.resolveXMLBase(Option(getRequestPath), uri)
          case None =>
            val xmlBaseValuesLeafToRootIt =
              ElementAnalysis.ancestorsIterator(analysis, includeSelf = true)
                .flatMap(_.attributeValueOpt(XMLConstants.XML_BASE_QNAME))

            val urisRootToLeaf =
              Option(getRequestPath).iterator ++
                xmlBaseValuesLeafToRootIt.toArray.reverseIterator ++
                Iterator.single(uri)

            urisRootToLeaf.foldLeft(null: URI) { (r, s) =>
              val currentURI = URI.create(s)
              if (r eq null) currentURI else r.resolve(currentURI)
            }
        }
      }
    } catch {
      case e: IllegalArgumentException =>
        throw new ValidationException(
          s"Error while resolving URI: `$uri`",
          e,
          if (analysis ne null)
            analysis.locationData
          else
            null
        )
    }
}

trait ContainingDocumentDelayedEvents {

  self: XBLContainer & ContainingDocumentEvent =>

  private val _delayedEvents = mutable.ListBuffer[DelayedEvent]()
  private var _newTwoPassSubmissionIds = Set.empty[String]

  def addTwoPassSubmitEvent(p: TwoPassSubmissionParameters): Unit = {
    val submissionId = CoreCrossPlatformSupport.randomHexId
    _delayedEvents += DelayedEvent(
      eventName              = XFormsEvents.XXFORMS_SUBMIT,
      targetEffectiveId      = p.submissionEffectiveId,
      bubbles                = true,
      cancelable             = false,
      time                   = None,
      showProgress           = p.submissionParameters.xxfShowProgress,
      browserTarget          = p.submissionParameters.xxfTargetOpt,
      submissionId           = submissionId.some,
      isResponseResourceType = p.submissionParameters.resolvedIsResponseResourceType,
      stringProperties       = Nil, // `submissionParameters` is used instead
      submissionParameters   = p.submissionParameters.some
    )

    // Ids of two-pass submit events created during the current request. This is to avoid resending an
    // `<xxf:submission>` on a subsequent `xxforms-poll`, which can trigger the browser doing the 2nd-phase
    // POST twice, resulting in a blank page.
    _newTwoPassSubmissionIds += submissionId
  }

  def findTwoPassSubmitEvents: List[DelayedEvent] =
    _delayedEvents.filter(_.eventName == XFormsEvents.XXFORMS_SUBMIT).toList // also `_.time.isEmpty && _.submissionId.nonEmpty`

  def findNewTwoPassSubmitEvents: List[DelayedEvent] =
    findTwoPassSubmitEvents.filter(_.submissionId.exists(_newTwoPassSubmissionIds))

  def clearNewTwoPassSubmitEvents(): Unit =
    _newTwoPassSubmissionIds = Set.empty

  // This excludes events where `time == None`, which means it doesn't return the `xxforms-submit` event.
  def findEarliestPendingDelayedEvent: Option[DelayedEvent] =
    _delayedEvents.filter(_.time.nonEmpty).sortBy(_.time).headOption

  // Schedule an event for delayed execution, following `xf:dispatch/@delay` semantics
  def addDelayedEvent(
    eventName         : String,
    targetEffectiveId : String,
    bubbles           : Boolean,
    cancelable        : Boolean,
    time              : Long,
    showProgress      : Boolean,
    allowDuplicates   : Boolean, // 2020-07-24: used by `xf:dispatch` and `false` for `xxforms-poll`
    properties        : SimpleProperties
  ): Unit = {

    // For `xxforms-poll`, we *could* attempt to preserve the earlier time. But currently,
    // `addClientPollEventIfNeeded()` for async submissions is called only once.
    def isDuplicate(e: DelayedEvent) =
      e.eventName == eventName && e.targetEffectiveId == targetEffectiveId

    if (allowDuplicates || ! (_delayedEvents exists isDuplicate))
      _delayedEvents += DelayedEvent(
        eventName              = eventName,
        targetEffectiveId      = targetEffectiveId,
        bubbles                = bubbles,
        cancelable             = cancelable,
        time                   = time.some,
        showProgress           = showProgress,
        browserTarget          = None,
        submissionId           = None,
        isResponseResourceType = false,
        stringProperties       = properties,
        submissionParameters   = None
      )
  }

  def delayedEvents: List[DelayedEvent] =
    _delayedEvents.toList

  def processDueDelayedEvents(submissionIdOpt: Option[String], excludePollEvents: Boolean): Unit = {

    implicit val logger = self.containingDocument.getIndentedLogger(LOGGING_CATEGORY)

    @tailrec
    def processRemainingBatchesRecursively(): Unit = {

      // Get a fresh time for every batch because processing a batch can take time
      val currentTime = System.currentTimeMillis()

      val (dueEvents, futureEvents) =
        submissionIdOpt match {
          case Some(submissionId) =>
            val eventOpt  = delayedEvents find (e => e.time.isEmpty && e.submissionId.contains(submissionId))
            val remaining = delayedEvents filterNot (e => eventOpt.exists(_ eq e))

            if (eventOpt.isEmpty)
              warn(s"no delayed event found for submission id $submissionId")

            (eventOpt.toList, remaining)
          case None =>
            delayedEvents partition
              (e => e.time.exists(_ <= currentTime) && ! (excludePollEvents && e.eventName == EventNames.XXFormsPoll))
        }

      if (dueEvents.nonEmpty) {

        _delayedEvents.clear()
        _delayedEvents ++= futureEvents

        dueEvents foreach { dueEvent =>

          withOutermostActionHandler {
            self.findObjectByEffectiveId(dueEvent.targetEffectiveId) match {
              case Some(eventTarget: XFormsEventTarget) =>
                ClientEvents.processEvent(
                  self.containingDocument,
                  XFormsEventFactory.createEvent(
                    eventName  = dueEvent.eventName,
                    target     = eventTarget,
                    properties = dueEvent.properties,
                    bubbles    = dueEvent.bubbles,
                    cancelable = dueEvent.cancelable
                  )
                )
              case _ =>
                debug(
                  "ignoring delayed event with invalid target id",
                  List(
                    "target id"  -> dueEvent.targetEffectiveId,
                    "event name" -> dueEvent.eventName
                  )
                )
            }
          }
        }

        // Try again in case there are new events available
        if (submissionIdOpt.isEmpty)
          processRemainingBatchesRecursively()
      }
    }

    processRemainingBatchesRecursively()
  }

  protected def restoreDelayedEvents(delayedEvents: immutable.Seq[DelayedEvent]): Unit =
    _delayedEvents ++= delayedEvents // Q: Why `++=` and not just `=`?
}

trait ContainingDocumentClientState {

  self: XFormsContainingDocument =>

  private var _initializationData : Option[(Option[String], String, Option[String])] = None

  def getInitializationData: Option[(Option[String], String, Option[String])] = _initializationData

  def setInitializationData(): Unit = {

    implicit val externalContext: ExternalContext = XFormsCrossPlatformSupport.externalContext

    val response = externalContext.getResponse

    val initializationScripts =
      ScriptBuilder.findOtherScriptInvocations(this)

    val topLevelScriptDigests =
      staticState.topLevelPart.uniqueJsScripts.iterator.map(_.digest).toSet

    val dynamicPartScripts =
      staticOps.uniqueJsScripts.filterNot(s => topLevelScriptDigests(s.digest))

    val dynamicShareableScriptsOpt =
      if (dynamicPartScripts.nonEmpty) {
        val sb = new StringBuilder
        ScriptBuilder.writeScripts(dynamicPartScripts, sb.append(_))
        Some(sb.toString)
      } else {
        None
      }

    val jsonInitializationData =
      ScriptBuilder.buildJsonInitializationData(
        containingDocument        = this,
        rewriteResource           = response.rewriteResourceURL(_: String, UrlRewriteMode.AbsolutePathOrRelative),
        rewriteAction             = response.rewriteActionURL,
        controlsToInitialize      = controls.getCurrentControlTree.rootOpt map (ScriptBuilder.gatherJavaScriptInitializations(_, includeValue = true)) getOrElse Nil,
        versionedResources        = URLRewriterUtils.isResourcesVersioned,
        maxInactiveIntervalMillis = XFormsStateManager.getMaxInactiveIntervalMillis(this, externalContext),
        sessionId                 = externalContext.getSessionOpt(create = false).map(_.getId).getOrElse("")
      )

    _initializationData = (initializationScripts, jsonInitializationData, dynamicShareableScriptsOpt).some
  }

  def clearInitialClientScript(): Unit =
    _initializationData = None
}

trait ContainingDocumentCacheable extends Cacheable {

  self: XFormsContainingDocument =>

  def added(): Unit =
    XFormsStateManager.onAddedToCache(uuid)

  // WARNING: This can be called while another threads owns this document lock
  def removed(): Unit =
    XFormsStateManager.onRemovedFromCache(uuid)

  // Return lock or `null` in case session just expired
  def getEvictionLock: Lock =
    XFormsStateManager.getDocumentLock(uuid).orNull

  // Called when cache expires this document from the document cache.
  // WARNING: This could have been called while another threads owns this document lock, but the cache now obtains
  // the lock on the document first and will not evict us if we have the lock. This means that this will be called
  // only if no thread is dealing with this document.
  def evicted(): Unit =
    XFormsStateManager.onEvictedFromCache(self)
}

// 2023-03-16: Currently there is no serialization of these attributes. They were introduced for
// https://github.com/orbeon/orbeon-forms/issues/5484.
trait ContainingDocumentAttributes {

  private val _attributes = mutable.Map[String, mutable.Map[String, Any]]()

  def setAttribute(ns: String, key: String, value: Any): Unit =
    _attributes.getOrElseUpdate(ns, mutable.Map()) += key -> value

  def getAttribute(ns: String, key: String): Option[Any] =
    _attributes.get(ns).flatMap(_.get(key))

  def removeAttribute(ns: String, key: String): Unit =
    _attributes.get(ns).foreach(_ -= key)

  def removeAttributes(ns: String): Unit =
    _attributes -= ns
}