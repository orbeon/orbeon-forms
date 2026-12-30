/**
 * Copyright (C) 2010 Orbeon, Inc.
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
package org.orbeon.oxf.xforms.model

import cats.syntax.option.*
import org.orbeon.connection.{ConnectionResult, StreamedContent}
import org.orbeon.datatypes.LocationData
import org.orbeon.oxf.common.{OXFException, OrbeonLocationException, ValidationException}
import org.orbeon.oxf.externalcontext.{ExternalContext, SafeRequestContext, UrlRewriteMode}
import org.orbeon.oxf.http.{Headers, HttpMethod}
import org.orbeon.oxf.util.*
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.StaticXPath.{DocumentNodeInfoType, ValueRepresentationType}
import org.orbeon.oxf.xforms.*
import org.orbeon.oxf.xforms.analysis.ElementAnalysis
import org.orbeon.oxf.xforms.analysis.model.{Instance, Model, Submission}
import org.orbeon.oxf.xforms.control.{Controls, XFormsComponentControl}
import org.orbeon.oxf.xforms.event.*
import org.orbeon.oxf.xforms.event.EventCollector.ErrorEventCollector
import org.orbeon.oxf.xforms.event.events.*
import org.orbeon.oxf.xforms.function.XFormsFunction
import org.orbeon.oxf.xforms.state.InstanceState
import org.orbeon.oxf.xforms.submission.{BaseSubmission, SubmissionUtils, XFormsModelSubmission}
import org.orbeon.oxf.xforms.xbl.XBLContainer
import org.orbeon.oxf.xml.SaxonUtils
import org.orbeon.oxf.xml.dom.XmlExtendedLocationData
import org.orbeon.saxon.expr.XPathContext
import org.orbeon.saxon.om
import org.orbeon.saxon.value.SequenceExtent
import org.orbeon.xforms.runtime.XFormsObject
import org.orbeon.xforms.xbl.Scope
import org.orbeon.xforms.{XFormsCrossPlatformSupport, XFormsId, XFormsNames}

import java.net.URI
import java.util as ju
import scala.jdk.CollectionConverters.*
import scala.util.control.NonFatal


class XFormsModel(
  val container   : XBLContainer,
  var effectiveId : String, // not final because can change if model within repeat iteration
  val staticModel : Model
) extends XFormsModelRebuildRecalculateRevalidate
     with XFormsModelVariables
     with XFormsModelInstances
     with XFormsModelEventTarget {

  selfModel =>

  def containingDocument: XFormsContainingDocument = container.containingDocument
  val modelOpt: Option[XFormsModel] = this.some
  def elementAnalysis: ElementAnalysis = staticModel

  val sequenceNumber: Int = containingDocument.nextModelSequenceNumber()

  implicit val indentedLogger: IndentedLogger = containingDocument.getIndentedLogger(XFormsModel.LoggingCategory)

  def getResolutionScope: Scope = container.partAnalysis.scopeForPrefixedId(getPrefixedId)

  private val _submissions: Map[String, XFormsModelSubmission] =
    Map(
      (
        for {
          staticSubmission <- staticModel.submissions
        } yield
          (staticSubmission.staticId, new XFormsModelSubmission(selfModel.container, staticSubmission, selfModel))
        )*
    )

  private val _actions: Map[String, XFormsModelAction] =
    Map(
      (
        for {
          staticEventHandler <- staticModel.eventHandlers
          parent             =
            staticEventHandler.parent match {
              case Some(staticSubmission: Submission) => _submissions(staticSubmission.staticId)
              case _                                  => selfModel
            }
        } yield
          (staticEventHandler.staticId, new XFormsModelAction(parent, staticEventHandler))
      )*
    )

  val modelBindsOpt: Option[XFormsModelBinds] = XFormsModelBinds(selfModel)

  def findObjectByEffectiveId(effectiveId: String): Option[XFormsObject] = {

    // If prefixes or suffixes don't match, object can't be found here
    if (
      ! (container.fullPrefix == XFormsId.getEffectiveIdPrefix(effectiveId)) ||
        !(XFormsId.getEffectiveIdSuffix(container.effectiveId) == XFormsId.getEffectiveIdSuffix(effectiveId)))
      return None

    // Find by static id
    findObjectById(XFormsId.getStaticIdFromId(effectiveId), None)
  }

  def findObjectById(targetStaticId: String, contextItemOpt: Option[om.Item]): Option[XFormsObject] = {

    if (XFormsId.isEffectiveId(targetStaticId) || XFormsId.isAbsoluteId(targetStaticId))
      throw new OXFException(s"target id must be a static id: `$targetStaticId`")

    (targetStaticId == getId option selfModel) orElse
      findInstance(targetStaticId)             orElse
      _submissions.get(targetStaticId)         orElse
      _actions.get(targetStaticId)             orElse
      (modelBindsOpt flatMap (_.resolveBind(targetStaticId, contextItemOpt)))
  }

  // Restore the state of the model when the model object was just recreated
  def restoreState(deferRRR: Boolean): Unit = {

    // Ensure schema are loaded
    schemaValidator

    // Refresh binds, but do not recalculate (only evaluate "computed expression binds")
    // TODO: We used to not redo recalculations upon state restore. Does this cause a problem? Shouldn't
    // recalculations not depend on the number of times they run anyway?
    deferredActionContext.markStructuralChange(DefaultsStrategy.None, None)
    if (! deferRRR)
      doRebuildRecalculateRevalidateIfNeeded()
  }

  def performDefaultAction(event: XFormsEvent, collector: ErrorEventCollector): Unit =
    event match {
      case ev: XFormsModelConstructEvent =>
        // 4.2.1 The xforms-model-construct Event
        // Bubbles: Yes / Cancelable: No / Context Info: None
        doModelConstruct(ev.rrr)
      case _: XFormsReadyEvent =>
        // This is called after xforms-ready events have been dispatched to all models
        doAfterReady()
      case _: XFormsModelConstructDoneEvent =>
        // 4.2.2 The xforms-model-construct-done Event
        // TODO: implicit lazy instance construction
      case _: XFormsRebuildEvent =>
        // 4.3.7 The xforms-rebuild Event
        // Bubbles: Yes / Cancelable: Yes / Context Info: None
        doRebuildIfNeeded()
      case _: XFormsModelDestructEvent =>
        containingDocument.xpathDependencies.modelDestruct(selfModel)
      case _: XFormsRecalculateEvent | _: XFormsRevalidateEvent =>
        // 4.3.5 The xforms-revalidate Event
        // 4.3.6 The xforms-recalculate Event
        // Recalculate and revalidate are unified
        // See https://github.com/orbeon/orbeon-forms/issues/1650
        doRebuildRecalculateRevalidateIfNeeded()
      case _: XFormsRefreshEvent =>
        // 4.3.4 The xforms-refresh Event
        doRefresh()
      case _: XFormsResetEvent =>
        // 4.3.8 The xforms-reset Event
        doReset()
      case ev: XFormsLinkExceptionEvent =>
        // 4.5.2 The xforms-link-exception Event
        // Bubbles: Yes / Cancelable: No / Context Info: The URI that failed to load (xsd:anyURI)
        // The default action for this event results in the following: Fatal error.
        ev.throwable match {
          case e: RuntimeException => throw e
          case t => throw new ValidationException(s"Received fatal error event: `${ev.name}`", t, getLocationData)
        }
      case ev: XXFormsXPathErrorEvent =>
        XFormsError.handleNonFatalXPathError(container, ev.throwableOpt, ev.combinedMessage)
      case ev: XXFormsBindingErrorEvent =>
        XFormsError.handleNonFatalBindingError(selfModel, Option(ev.locationData), ev.reasonOpt)
      case ev: XXFormsActionErrorEvent =>
        XFormsError.handleNonFatalActionError(selfModel, ev.throwableOpt)
      case _ => // NOP
    }

  private def doReset(): Unit = {
    // TODO
    // "The instance data is reset to the tree structure and values it had immediately
    // after having processed the xforms-ready event."
    // "Then, the events xforms-rebuild, xforms-recalculate, xforms-revalidate and
    // xforms-refresh are dispatched to the model element in sequence."
    Dispatch.dispatchEvent(new XFormsRebuildEvent(selfModel), EventCollector.ToReview)
    Dispatch.dispatchEvent(new XFormsRecalculateEvent(selfModel), EventCollector.ToReview)
    Dispatch.dispatchEvent(new XFormsRefreshEvent(selfModel), EventCollector.ToReview)
  }

  private def doAfterReady(): Unit = ()

  private def doModelConstruct(rrr: Boolean): Unit = {

    // 1. The XML Schemas, if any, are loaded
    try schemaValidator
    catch {
      case NonFatal(t) =>
        val schemaAttribute = staticModel.attributeValue(XFormsNames.SCHEMA_QNAME)
        Dispatch.dispatchEvent(new XFormsLinkExceptionEvent(selfModel, schemaAttribute, t), EventCollector.ToReview)
    }

    // 2. For each instance element, an XPath data model is constructed
    for ((staticInstance, instancePosition) <- staticModel.instances.values.zipWithIndex) {
      // Skip processing in case somebody has already set this particular instance
      // FIXME: can this ever happen?
      if (! isInstanceDefined(instancePosition)) {
        // Load instance. This might throw an exception event (and therefore a Java exception) in case of fatal problem.
        loadInitialInstance(staticInstance)
      }
    }

    deferredActionContext.markStructuralChange(DefaultsStrategy.None, None)

    // So that variables are up-to-date in the handler for `xxforms-instances-ready`
    // https://github.com/orbeon/orbeon-forms/issues/6544
    EventCollector.withBufferCollector { collector =>
      resetAndEvaluateVariables(collector)
    }

    // Custom event after instances are ready
    Dispatch.dispatchEvent(new XXFormsInstancesReadyEvent(selfModel), EventCollector.ToReview)

    // 3. A rebuild, recalculate, and revalidate are then performed in sequence for this mode
    if (rrr)
      doRebuildRecalculateRevalidateIfNeeded()
  }
}

trait XFormsModelEventTarget
  extends XFormsEventTarget
     with ListenersTrait  {

  selfModel: XFormsModel =>

  def scope: Scope = staticModel.scope

  def getId: String = staticModel.staticId
  def getPrefixedId: String = staticModel.prefixedId

  def getLocationData: LocationData = staticModel.locationData

  // There is no point for events to propagate beyond the model
  // NOTE: This could change in the future once models are more integrated in the components hierarchy
  def parentEventObserver: XFormsEventTarget = null

  def performTargetAction(event: XFormsEvent, collector: ErrorEventCollector): Unit = ()

  // Don't allow any external events
  def allowExternalEvent(eventName: String) = false
}

trait XFormsModelVariables {

  selfModel: XFormsModel =>

  private var topLevelVariables: Map[String, ValueRepresentationType] = Map.empty
  def getTopLevelVariables: Map[String, ValueRepresentationType] = topLevelVariables

  private val contextStack: XFormsContextStack = new XFormsContextStack(container)
  def getContextStack: XFormsContextStack = contextStack

  def getVariable(variableName: String): om.SequenceIterator =
    SaxonUtils.valueAsIterator(topLevelVariables.get(variableName).orNull)

  def unsafeGetVariableAsNodeInfo(variableName: String): om.NodeInfo =
    getVariable(variableName).next().asInstanceOf[om.NodeInfo]

  def setTopLevelVariables(topLevelVariables: Map[String, ValueRepresentationType]): Unit =
    selfModel.topLevelVariables = topLevelVariables

  // Temporarily initialize the evaluation context to an empty context, so that handlers upon `xforms-model-construct` can work
  private var defaultEvaluationContext: BindingContext =
    XFormsContextStack.defaultContext(null, container, selfModel.some)

  def getDefaultEvaluationContext: BindingContext = defaultEvaluationContext

  // Evaluate all top-level variables
  def resetAndEvaluateVariables(collector: ErrorEventCollector): Unit = {
    // NOTE: This method is called during RRR and by submission processing. Need to do dependency handling.
    // Reset context to this model, including evaluating the model variables
    contextStack.resetBindingContext(selfModel.some, collector)
    // Remember context and variables
    defaultEvaluationContext = contextStack.getCurrentBindingContext
  }

  val variableResolver: (om.StructuredQName, XPathContext) => ValueRepresentationType =
    (variableQName: om.StructuredQName, xpathContext: XPathContext) =>
      staticModel.bindsByName.get(SaxonUtils.getStructuredQNameLocalPart(variableQName)) match {
        case Some(targetStaticBind) =>
          // Variable value is a bind nodeset to resolve
          BindVariableResolver.resolveClosestBind(
            modelBinds          = modelBindsOpt.get, // TODO XXX
            contextBindNodeOpt  = XFormsFunction.context.bindNodeOpt,
            targetStaticBind    = targetStaticBind
          ) map (itemsIt => new SequenceExtent(itemsIt.toList.asJava)) getOrElse // https://github.com/orbeon/orbeon-forms/issues/6016
            (throw new IllegalStateException)
        case None =>
          // Try top-level model variables
          val modelVariables = getDefaultEvaluationContext.getInScopeVariables
          // NOTE: With XPath analysis on, variable scope has been checked statically
          Option(modelVariables.get(SaxonUtils.getStructuredQNameLocalPart(variableQName))) getOrElse
            (throw new ValidationException("Undeclared variable in XPath expression: $" + variableQName.getClarkName, staticModel.locationData))
      }
}

trait XFormsModelInstances {

  selfModel: XFormsModel =>

  private val (_instanceIds: Seq[String], _instances: Array[XFormsInstance], _instancesMap: ju.Map[String, XFormsInstance]) =
    (
      staticModel.instances.values map (_.staticId),
      Array.ofDim[XFormsInstance](staticModel.instances.size),
      new ju.HashMap[String, XFormsInstance](staticModel.instances.size)
    )

  def isInstanceDefined(position: Int): Boolean =
    _instances(position) ne null

  def defaultInstanceOpt: Option[XFormsInstance] =
    _instances.find(_ ne null)

  // Iterate over all initialized instances
  def instancesIterator: Iterator[XFormsInstance] =
    _instances.iterator filter (_ ne null)

  // Return the XFormsInstance with given id, null if not found
  def getInstance(instanceStaticId: String): XFormsInstance =
    _instancesMap.get(instanceStaticId)

  // For Java callers
  def getDefaultInstance: XFormsInstance =
    defaultInstanceOpt.orNull

  def findInstance(instanceStaticId: String): Option[XFormsInstance] =
    Option(getInstance(instanceStaticId))

  // Return the XFormsInstance object containing the given node
  def findInstanceForNode(nodeInfo: om.NodeInfo): Option[XFormsInstance] =
    container.isRelevant flatOption { // NOTE: We shouldn't even be called if the parent control is not relevant.
      val documentInfo = nodeInfo.getRoot
      instancesIterator find (_.documentInfo.isSameNodeInfo(documentInfo))
    }

  def getInstanceForNode(nodeInfo: om.NodeInfo): XFormsInstance =
    findInstanceForNode(nodeInfo).orNull

  // Set an instance. The id of the instance must exist in the model.
  def indexInstance(instance: XFormsInstance): Unit = {
    val instanceId = instance.instance.staticId
    val instancePosition = _instanceIds.indexOf(instanceId)
    _instances(instancePosition) = instance
    _instancesMap.put(instanceId, instance)
    containingDocument.invalidateCachedInstancesBytes()
  }

  // Restore all the instances serialized as children of the given container element.
  def restoreInstances(instances: List[InstanceState]): Unit = {

    val instanceStatesIt =
      instances.iterator.filter(_.modelEffectiveId == effectiveId)

    instanceStatesIt foreach { state =>

      XFormsInstance.restoreInstanceFromState(selfModel, state, loadInstance)
      debug(
        "restore: restoring instance from dynamic state",
        List(
          "model effective id"    -> effectiveId,
          "instance effective id" -> state.effectiveId
        )
      )
    }

    // Then get missing instances from static state if necessary
    // This can happen if the instance is not replaced, readonly and inline
    val missingInstancesIt =
      for {
        instance <- container.partAnalysis.getInstances(getPrefixedId).iterator
        if _instancesMap.get(instance.staticId) eq null
      } yield
        instance

    missingInstancesIt foreach { instance =>
      loadInitialInstance(instance)
    }
  }

  private def loadInstance(instanceCaching: InstanceCaching): DocumentNodeInfoType = {

    implicit val externalContext: ExternalContext = XFormsCrossPlatformSupport.externalContext
    implicit val resourceResolver: Option[ResourceResolver] = containingDocument.staticState.resourceResolverOpt

    SubmissionUtils.readTinyTree(
      headersGetter       = containingDocument.headersGetter,
      resolvedAbsoluteUrl = URI.create(
        URLRewriterUtils.rewriteServiceURL(
          externalContext.getRequest,
          instanceCaching.pathOrAbsoluteURI,
          UrlRewriteMode.Absolute
        )
      ),
      handleXInclude      = instanceCaching.handleXInclude,
      method              = instanceCaching.method,
      content             = instanceCaching.requestContent.map(StreamedContent.apply)
    )._1
  }

  // Set instance and associated information if everything went well
  private def setInlineInstance(instance: Instance): Unit = {

    assert(instance.useInlineContent)

    val inlineContent =
      instance.constantContent getOrElse
        XFormsInstanceSupport.extractDocument(
          instance.inlineRootElemOpt.get, // FIXME: `get`
          instance.excludeResultPrefixes,
          instance.readonly,
          instance.exposeXPathTypes,
          removeInstanceData = false
        )

    indexInstance(XFormsInstance(selfModel, instance, inlineContent))
  }

  protected def loadInitialInstance(instance: Instance): Unit =
    withDebug("loading instance", List("instance id" -> instance.staticId)) {
      if (instance.useExternalContent) {
        // Load from `@src` or `@resource`
        loadInitialExternalInstanceFromCacheIfNeeded(instance)
      } else if (instance.useInlineContent) {
        // Load from inline content
        try
          setInlineInstance(instance)
        catch {
          case NonFatal(_) =>
            Dispatch.dispatchEvent(
              new XFormsLinkExceptionEvent(
                selfModel,
                null,
                new ValidationException(
                  "Error extracting or setting inline instance",
                  instance.extendedLocationData("processing XForms instance")
                )
              ),
              EventCollector.ToReview
            )
        }
      } else {
        // Everything missing
        Dispatch.dispatchEvent(
          new XFormsLinkExceptionEvent(
            selfModel,
            "",
            new ValidationException(
              s"Required @src attribute, @resource attribute, or inline content for instance: `${instance.staticId}`",
              instance.extendedLocationData("processing XForms instance")
            )
          ),
          EventCollector.ToReview
        )
      }
    }

  private def resolveInstanceURL(instance: Instance): String =
    XFormsCrossPlatformSupport.resolveServiceURL(
      containingDocument,
      instance,
      instance.instanceSource.get,
      UrlRewriteMode.Absolute
    )

  private def effectiveInstanceOutboundPolicyOpt(
    instance      : Instance,
    safeRequestCtx: SafeRequestContext
  ): Option[org.orbeon.oxf.http.OutboundHttpRestriction.Policy] =
    if (instance.isInternalServicesRestricted) {
      val allowedPaths = container.partAnalysis.allowedInternalPaths
      val allowedExt   = container.partAnalysis.allowedExternalUrls
      Some(
        org.orbeon.oxf.http.OutboundHttpRestriction.Policy(
          isUriAllowed    = allowedExt.isUrlAllowed(_, safeRequestCtx.servicePrefix, Connection.findInternalUrl, allowedPaths),
          allowPrivateIps = allowedExt.allowPrivateIps
        )
      )
    } else {
      None
    }

  private def checkExternalInstanceUrlAllowed(
    instance         : Instance,
    absoluteURLString: String,
    safeRequestCtx   : SafeRequestContext
  ): Unit =
    if (instance.isInternalServicesRestricted) {
      val resolvedUri  = URI.create(absoluteURLString)
      val allowedPaths = container.partAnalysis.allowedInternalPaths
      val allowedExt   = container.partAnalysis.allowedExternalUrls
      if (! allowedExt.isUrlAllowed(resolvedUri, safeRequestCtx.servicePrefix, Connection.findInternalUrl, allowedPaths)) {
        warn(
          "blocking restricted external instance to disallowed service URL or URI scheme",
          List(
            "instance id" -> instance.staticId,
            "url"         -> absoluteURLString
          )
        )
        throw new OXFException(s"External instance URI `$absoluteURLString` is not allowed by HTTP services policy")
      }
    }

  private def loadInitialExternalInstanceFromCacheIfNeeded(instance: Instance): Unit = {
    val instanceResource = instance.instanceSource.get
    try {
      val absoluteURLString = resolveInstanceURL(instance)
      val safeRequestCtx    = SafeRequestContext(XFormsCrossPlatformSupport.externalContext)
      checkExternalInstanceUrlAllowed(instance, absoluteURLString, safeRequestCtx)
      val outboundPolicyOpt = effectiveInstanceOutboundPolicyOpt(instance, safeRequestCtx)

      org.orbeon.oxf.http.OutboundHttpRestriction.withPolicyOpt(outboundPolicyOpt) {
        if (instance.cache && ! Instance.isProcessorInputScheme(instanceResource)) {
          // Instance 1) has `cache` hint and 2) is not `input:*`, so it can be cached
          // NOTE: We don't allow sharing for `input:*` URLs as the data will likely differ per request
          val caching = InstanceCaching.fromValues(instance.timeToLive, instance.handleXInclude, absoluteURLString, HttpMethod.GET, None)
          val documentInfo = XFormsServerSharedInstancesCache.findContentOrLoad(caching, instance.readonly, instance.exposeXPathTypes, loadInstance)
          indexInstance(new XFormsInstance(selfModel, instance, Some(caching), documentInfo, instance.readonly, _modified = false, valid = true))
        } else {
          // Instance cannot be cached
          // NOTE: Optimizing with `include()` for servlets has limitations, in particular
          // the proper split between servlet path and path info is not done.
          // TODO: Temporary. Use `XFormsModelSubmission` to load instances instead
          if (! PathUtils.urlHasProtocol(instanceResource) && containingDocument.isPortletContainer)
            throw new UnsupportedOperationException("<xf:instance src=\"\"> with relative path within a portlet")

          // Use full resolved resource URL
          // - absolute URL, e.g. http://example.org/instance.xml
          // - absolute path relative to server root, e.g. /orbeon/foo/bar/instance.xml
          loadNonCachedExternalInstance(instance)
        }
      }
    } catch {
      case NonFatal(e) =>
        Dispatch.dispatchEvent(
          new XFormsLinkExceptionEvent(
            selfModel,
            instanceResource,
            OrbeonLocationException.wrapException(
              e,
              instance.extendedLocationData("reading external instance")
            )
          ),
          EventCollector.ToReview
        )
    }
  }

  // Load an external instance using an absolute URL.
  private def loadNonCachedExternalInstance(instance: Instance): Unit = {

    val absoluteURLString = resolveInstanceURL(instance)

    val instanceDocument =
      containingDocument.uriResolver match {
        case None =>
          // Connect directly if there is no resolver or if the instance is globally cached
          // NOTE: If there is no resolver, URLs of the form input:* are not allowed
          assert(! Instance.isProcessorInputScheme(absoluteURLString))

          debug("getting document from URI", List("URI" -> absoluteURLString))

          val absoluteResolvedUrl = URI.create(absoluteURLString)

          implicit val ec              : ExternalContext          = XFormsCrossPlatformSupport.externalContext
          implicit val resourceResolver: Option[ResourceResolver] = containingDocument.staticState.resourceResolverOpt
          implicit val safeRequestCtx  : SafeRequestContext       = SafeRequestContext(ec)

          val headers = Connection.buildConnectionHeadersCapitalizedIfNeeded(
            url              = absoluteResolvedUrl,
            hasCredentials   = instance.credentials.isDefined,
            customHeaders    = Headers.EmptyHeaders,
            headersToForward = Connection.headersToForwardFromProperty,
            cookiesToForward = Nil,
            getHeader        = containingDocument.headersGetter
          )

          val connectionResult =
            Connection.connectNow(
              method      = HttpMethod.GET,
              url         = absoluteResolvedUrl,
              credentials = instance.credentials,
              content     = None,
              headers     = headers,
              loadState   = true,
              saveState   = true,
              logBody     = BaseSubmission.isLogBody
            )

          ConnectionResult.withSuccessConnection(connectionResult, closeOnSuccess = true) { is =>
            // Read result as XML
            // TODO: use submission code?
            if (! instance.readonly)
              Left(XFormsCrossPlatformSupport.readOrbeonDom(is, connectionResult.url, handleXInclude = instance.handleXInclude, handleLexical = true))
            else
              Right(XFormsCrossPlatformSupport.readTinyTree(XPath.GlobalConfiguration, is, connectionResult.url, handleXInclude = instance.handleXInclude, handleLexical = true))
          }
        case Some(uriResolver) =>
          // Optimized case that uses the provided resolver
          debug("getting document from resolver", List("URI" -> absoluteURLString))

          if (! instance.readonly)
            Left(uriResolver.readAsOrbeonDom(absoluteURLString, instance.credentials.orNull, instance.handleXInclude))
          else
            Right(uriResolver.readAsTinyTree(XPath.GlobalConfiguration, absoluteURLString, instance.credentials.orNull, instance.handleXInclude))
      }

    indexInstance(
      XFormsInstance(
        model        = selfModel,
        instance     = instance,
        documentInfo = XFormsInstance.createDocumentInfo(instanceDocument, instance.exposeXPathTypes)
      )
    )
  }
}

object XFormsModel {

  val LoggingCategory = "model"

  def findAllConcreteModels(staticModel: Model)(containingDocument: XFormsContainingDocument): List[XFormsModel] =
    if (staticModel.scope.isTopLevelScope) {

      val modelOpt =
        containingDocument
          .findObjectByEffectiveId(staticModel.prefixedId) // `prefixedId` is the same as the effective id for top-level models
          .collect { case m: XFormsModel => m }

      require(modelOpt.isDefined)

      modelOpt.toList
    } else {
      val associatedControlPrefixedId = staticModel.scope.scopeId

      val associatedStaticControl =
        containingDocument
          .staticOps
          .findControlAnalysis(associatedControlPrefixedId)
          .getOrElse(throw new IllegalStateException(s"`markValueChanged()`: no control found for dependent model `${staticModel.prefixedId}` with associated control prefixed id `$associatedControlPrefixedId`"))

      Controls.resolveControlsEffectiveIds(
        containingDocument.staticOps,
        containingDocument.controls.getCurrentControlTree,
        containingDocument.effectiveId,
        associatedStaticControl.prefixedId,
        followIndexes = false // we want all repetitions
      )
      .flatMap { associatedControlEffectiveId =>
        containingDocument
          .findControlByEffectiveId(associatedControlEffectiveId)
          .collect { case c: XFormsComponentControl if c.isRelevant => c }
          .flatMap(_.nestedContainerOpt)
          .flatMap(_.models.find(_.getPrefixedId == staticModel.prefixedId))
      }
    }
}