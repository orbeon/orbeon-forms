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
package org.orbeon.oxf.xforms.submission

import cats.effect.IO
import cats.syntax.option.*
import org.orbeon.connection.{ConnectionResult, ConnectionResultT, StreamedContent}
import org.orbeon.oxf.externalcontext.SafeRequestContext
import org.orbeon.oxf.http.{Headers, StatusCode}
import org.orbeon.oxf.util.*
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.StaticXPath.{DocumentNodeInfoType, VirtualNodeType}
import org.orbeon.oxf.xforms.XFormsServerSharedInstancesCache
import org.orbeon.oxf.xforms.event.events.{ErrorType, XFormsSubmitErrorEvent}
import org.orbeon.oxf.xforms.model.{InstanceCaching, XFormsInstance}
import org.orbeon.xforms.XFormsCrossPlatformSupport

import java.net.URI
import scala.util.control.NonFatal


private object CacheableSubmission {
  private class ThrowableWrapper(val throwable: Throwable) extends RuntimeException
}

class CacheableSubmission(submission: XFormsModelSubmission)
  extends BaseSubmission(submission) {

  val submissionType = "cacheable"

  def isMatch(submissionParameters: SubmissionParameters, serializationParameters: SerializationParameters): Boolean =
    submissionParameters.replaceType == ReplaceType.Instance && submissionParameters.isCache

  def connect(
    submissionParameters   : SubmissionParameters,
    serializationParameters: SerializationParameters
  )(implicit
    refContext             : RefContext,
    indentedLogger         : IndentedLogger
  ): Option[ConnectResult Either IO[AsyncConnectResult]] = {

    val detailsLogger = submission.getDetailsLogger

    val absoluteResolvedURLString =
      getAbsoluteSubmissionURL(
        submissionParameters.actionOrResource,
        serializationParameters.queryString,
        submissionParameters.urlNorewrite,
        submissionParameters.urlType
      )

    val externalContext    = XFormsCrossPlatformSupport.externalContext
    val safeRequestCtx     = SafeRequestContext(externalContext)
    val effectivePolicyOpt = BaseSubmission.effectiveServicePolicyOpt(submission)

    BaseSubmission.checkServiceUrlAllowed(
      submission           = submission,
      submissionParameters = submissionParameters,
      absoluteResolvedURL  = URI.create(absoluteResolvedURLString),
      servicePrefix        = safeRequestCtx.servicePrefix,
      policyOpt            = effectivePolicyOpt
    )

    val submissionEffectiveId = submission.effectiveId

    // Find and check replacement location
    val instanceToUpdate = checkInstanceToUpdate(detailsLogger, submissionParameters)
    val staticInstance   = instanceToUpdate.instance
    val instanceCaching  = InstanceCaching.fromValues(
        timeToLive     = submissionParameters.timeToLive,
        handleXInclude = submissionParameters.isHandleXInclude,
        sourceURI      = absoluteResolvedURLString,
        method         = submissionParameters.httpMethod,
        requestContent = serializationParameters.messageBody.map(_ -> serializationParameters.actualRequestMediatype)
      )
    val instanceStaticId = staticInstance.staticId

    def createReplacerAndConnectionResult(document: DocumentNodeInfoType): ConnectResult = {

      val connectionResult =
        ConnectionResult(
          absoluteResolvedURLString,
          StatusCode.Ok,
          Headers.EmptyHeaders,
          StreamedContent.Empty,
          dontHandleResponse = false
        )

      ConnectResultT.Success(
        submissionEffectiveId,
        new DirectInstanceReplacer((document, instanceCaching)),
        connectionResult
      )
    }

    // xxx todo reduce duplication
    def createReplacerAndConnectionResult2(document: DocumentNodeInfoType): AsyncConnectResult = {

      val connectionResult =
        ConnectionResultT(
          absoluteResolvedURLString,
          StatusCode.Ok,
          Headers.EmptyHeaders,
          StreamedContent(fs2.Stream.empty[IO], None, None),
          hasContent = false,
          dontHandleResponse = false
        )

      ConnectResultT.Success(
        submissionEffectiveId,
        new DirectInstanceReplacer((document, instanceCaching)),
        connectionResult
      )
    }

    // As an optimization, try from cache first
    // The purpose of this is to avoid starting a new thread in asynchronous mode if the instance is already in cache
    XFormsServerSharedInstancesCache.findContent(instanceCaching, submissionParameters.isReadonly, staticInstance.exposeXPathTypes)(detailsLogger) match {
      case Some(cachedDocumentInfo) =>
        Left(createReplacerAndConnectionResult(cachedDocumentInfo)).some
      case None =>
        // NOTE: somebody else could put an instance in cache between now and the obtaining of the result below
        debug(
          "did not find instance in cache",
          ("id" -> instanceStaticId) :: instanceCaching.debugPairs
        )(detailsLogger)
        // Create deferred evaluation for synchronous or asynchronous loading
        maybeWithDebug(
          "running asynchronous submission",
          List("id" -> submission.effectiveId, "cacheable" -> "true"),
          condition = submissionParameters.isAsynchronous
        ) {
          try {
            if (submissionParameters.isAsynchronous) {

              val newDocumentInfoIo =
                XFormsServerSharedInstancesCache.findContentOrLoadAsync(
                  instanceCaching,
                  submissionParameters.isReadonly,
                  staticInstance.exposeXPathTypes,
                  loadFn(submissionParameters, serializationParameters, effectivePolicyOpt)
                )(IndentedLogger.withNewIndentation(detailsLogger))

              // xxx probably not?
              Right(newDocumentInfoIo.map(createReplacerAndConnectionResult2)).some
            } else {

              val newDocumentInfo =
                XFormsServerSharedInstancesCache.findContentOrLoad(
                  instanceCaching,
                  submissionParameters.isReadonly,
                  staticInstance.exposeXPathTypes,
                  loadFn(submissionParameters, serializationParameters, effectivePolicyOpt)
                )(detailsLogger)

              // xxx probably not?
              Left(createReplacerAndConnectionResult(newDocumentInfo)).some
            }
          } catch {
            case throwableWrapper: CacheableSubmission.ThrowableWrapper =>
              // The ThrowableWrapper was thrown within the inner load() method above
              Some(Left(ConnectResultT.Failure(
                submissionEffectiveId,
                throwableWrapper.throwable,
                None
              )))
            case NonFatal(throwable) =>
              // Any other throwable
              Some(Left(ConnectResultT.Failure(
                submissionEffectiveId,
                throwable, None
              )))
          }
        }
    } // match
  }

  private def checkInstanceToUpdate(
    indentedLogger      : IndentedLogger,
    submissionParameters: SubmissionParameters
  )(implicit
    refContext          : RefContext
  ): XFormsInstance = {

    val destinationNodeInfoOpt =
      submission.evaluateTargetRef(
        refContext.xpathContext,
        submission.findReplaceInstanceNoTargetref(refContext.refInstanceOpt).orNull,
        refContext.submissionElementContextItem
      )

    destinationNodeInfoOpt match {
      case Some(destinationNodeInfo) =>
        submission.containingDocument.instanceForNodeOpt(destinationNodeInfo) match {
          case Some(updatedInstance) if updatedInstance.rootElement.isSameNodeInfo(destinationNodeInfo) =>
            debug(
              "using instance from application shared instance cache",
              List("instance" -> updatedInstance.effectiveId)
            )(indentedLogger)
            updatedInstance
          case _ =>
            // Only support replacing the root element of an instance
            // TODO: in the future, check on resolvedXXFormsReadonly to implement this restriction only when using a readonly instance
            throw new XFormsSubmissionException(
              submission,
              "targetref attribute must point to an instance root element when using cached/shared instance replacement.",
              "processing targetref attribute",
              null,
              new XFormsSubmitErrorEvent(
                submission, ErrorType.TargetError,
                None,
                submissionParameters.tunnelProperties
              )
            )
        }
      case None =>
        // Throw target-error
        // XForms 1.1: "If the processing of the targetref attribute fails,
        // then submission processing ends after dispatching the event
        // xforms-submit-error with an error-type of target-error."
        throw new XFormsSubmissionException(
          submission,
          "targetref attribute doesn't point to an element for replace=\"instance\".", "processing targetref attribute",
          null,
          new XFormsSubmitErrorEvent(
            submission,
            ErrorType.TargetError,
            None,
            submissionParameters.tunnelProperties
          )
        )
    }
  }

  private def loadFn(
    submissionParameters   : SubmissionParameters,
    serializationParameters: SerializationParameters,
    effectivePolicyOpt     : Option[BaseSubmission.EffectiveServicePolicy]
  )(
    instanceCaching        : InstanceCaching
  )(implicit
    refContext          : RefContext,
    indentedLogger      : IndentedLogger
  ): DocumentNodeInfoType =
    try {
      // Run `RegularSubmission` but force:
      // - synchronous execution
      // - readonly result
      val updatedSubmissionParameters = submissionParameters.copy(isAsynchronous = false, isReadonly = true)

      def runRegularConnect =
        new RegularSubmission(submission).connect(updatedSubmissionParameters, serializationParameters) match {
          case Some(Left(connectResult)) => connectResult
          case _                         => throw new IllegalStateException
        }

      val submissionResult =
        effectivePolicyOpt match {
          case Some(policy) =>
            InternalServiceRestrictionContext.withRestrictedPolicy(
              policy.allowedInternalPaths,
              policy.allowedExternalUrls
            )(runRegularConnect)
          case None =>
            InternalServiceRestrictionContext.withUnrestrictedIf(true)(runRegularConnect)
        }

      submissionResult match {
        case ConnectResultT.Success(_, replacer @ InstanceReplacer, cxr) =>
          // `load()` requires an immutable `TinyTree`
          // Since we forced `isReadonly` above, the result must also be a readonly instance
          replacer.deserialize(submission, cxr, updatedSubmissionParameters) match {
            case Right((_: VirtualNodeType, _)) => throw new IllegalStateException
            case Right((documentInfo: DocumentNodeInfoType, _))       => documentInfo
            case Left(Left(_))                  => throw new IllegalStateException
            case Left(Right(documentInfo: DocumentNodeInfoType))      => documentInfo
          }
        case ConnectResultT.Failure(_, throwable, _) =>
          throw new CacheableSubmission.ThrowableWrapper(throwable)
        case _ =>
          // Must not happen
          throw new IllegalStateException
      }
    } catch {
      case throwableWrapper: CacheableSubmission.ThrowableWrapper =>
        // In case we just threw it above, just propagate
        throw throwableWrapper
      case NonFatal(throwable) =>
        // Exceptions are handled further down
        throw new CacheableSubmission.ThrowableWrapper(throwable)
    }
}