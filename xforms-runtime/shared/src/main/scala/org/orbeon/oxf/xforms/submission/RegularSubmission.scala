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
import org.orbeon.connection.{ConnectionContextSupport, ConnectionResultT, StreamedContent}
import org.orbeon.oxf.externalcontext.SafeRequestContext
import org.orbeon.oxf.http.Headers.{ContentType, firstItemIgnoreCase}
import org.orbeon.oxf.http.HttpMethod.HttpMethodsWithRequestBody
import org.orbeon.oxf.http.{OutboundHttpRestriction, StatusCode}
import org.orbeon.oxf.logging.LoggingContextSupport
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.{AllowedInternalPaths, Connection, IndentedLogger}
import org.orbeon.oxf.xforms.analytics.{SubmissionCategory, XFormsAnalyticsSupport}
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.xforms.XFormsCrossPlatformSupport

import java.net.URI
import scala.util.control.NonFatal


/**
  * Regular remote submission going through a protocol handler.
  */
class RegularSubmission(submission: XFormsModelSubmission)
  extends BaseSubmission(submission) {

  val submissionType = "regular"

  def isMatch(
    submissionParameters   : SubmissionParameters,
    serializationParameters: SerializationParameters
  ) = true

  def connect(
    submissionParameters   : SubmissionParameters,
    serializationParameters: SerializationParameters
  )(implicit
    refContext             : RefContext,
    indentedLogger         : IndentedLogger
  ): Option[ConnectResult Either IO[AsyncConnectResult]] = {

    val detailsLogger   = submission.getDetailsLogger
    val externalContext = XFormsCrossPlatformSupport.externalContext
    val safeRequestCtx  = SafeRequestContext(externalContext)

    val absoluteResolvedURL =
      URI.create(
        getAbsoluteSubmissionURL(
          submissionParameters.actionOrResource,
          serializationParameters.queryString,
          submissionParameters.urlNorewrite,
          submissionParameters.urlType
        )
      )

    val effectivePolicyOpt = BaseSubmission.effectiveServicePolicyOpt(submission)

    BaseSubmission.checkServiceUrlAllowed(
      submission           = submission,
      submissionParameters = submissionParameters,
      absoluteResolvedURL  = absoluteResolvedURL,
      servicePrefix        = safeRequestCtx.servicePrefix,
      policyOpt            = effectivePolicyOpt
    )

    val outboundHttpPolicyOpt =
      effectivePolicyOpt.map(_.toOutboundHttpPolicy(safeRequestCtx.servicePrefix))

    val evaluatedCustomHeaders =
      OutboundHttpSubmissionContext.withTargetUriIfHttp(absoluteResolvedURL) {
        SubmissionUtils.evaluateHeaders(
          submission,
          submissionParameters.replaceType == ReplaceType.All,
          EventCollector.Throw
        )
      }

    val filteredCustomHeaders =
      if (
        effectivePolicyOpt.isDefined &&
        Connection.findInternalUrl(absoluteResolvedURL.normalize, safeRequestCtx.servicePrefix).isDefined
      )
        AllowedInternalPaths.filterInternalCustomHeaders(evaluatedCustomHeaders)
      else
        evaluatedCustomHeaders

    val headers =
      Connection.buildConnectionHeadersCapitalizedWithSOAPIfNeeded(
        url             = absoluteResolvedURL,
        method          = submissionParameters.httpMethod,
        hasCredentials  = submissionParameters.credentialsOpt.isDefined,
        mediatypeOpt    = serializationParameters.actualRequestMediatype.some,
        encodingForSOAP = submissionParameters.encoding,
        customHeaders   = filteredCustomHeaders,
        headersToForward= Connection.headersToForwardFromProperty,
        getHeader       = submission.containingDocument.headersGetter
      )(
        logger          = detailsLogger,
        safeRequestCtx  = safeRequestCtx
      )

    val submissionEffectiveId = submission.effectiveId

    val messageBody: Option[Array[Byte]] =
      if (HttpMethodsWithRequestBody(submissionParameters.httpMethod))
        serializationParameters.messageBody orElse Some(Array.emptyByteArray)
      else
        None

    def createConnectResult[S](cxr: ConnectionResultT[S])(implicit indentedLogger: IndentedLogger): ConnectResultT[S] =
      withDebug("creating connect result") {
        try {
          ConnectResultT.Success(
            submissionEffectiveId,
            submission.getReplacer(cxr, submissionParameters)(indentedLogger),
            cxr
          )
        } catch {
          case NonFatal(throwable) =>
            ConnectResultT.Failure(
              submissionEffectiveId,
              throwable,
              Some(cxr)
          )
        } finally {
          if (submissionParameters.isAsynchronous)
            debugResults(
              List(
                "id"           -> submissionEffectiveId,
                "asynchronous" -> submissionParameters.isAsynchronous.toString
              )
            )
        }
      }

    val targetUriStr = absoluteResolvedURL.toString
    val category     = SubmissionCategory.fromUri(targetUriStr)

    def recordAnalytics(startNs: Long, succeeded: Boolean): Unit =
      if (category != SubmissionCategory.Other)
        XFormsAnalyticsSupport.withListener(
          _.onSubmissionCompleted(
            docOpt     = Some(submission.containingDocument),
            targetUri  = targetUriStr,
            category   = category,
            durationMs = math.max(0L, (System.nanoTime() - startNs) / 1000000L),
            succeeded  = succeeded
          )
        )

    def isSuccessResult[S](res: ConnectResultT[S], cxr: ConnectionResultT[S]): Boolean =
      res.isInstanceOf[ConnectResultT.Success[?]] && StatusCode.isSuccessCode(cxr.statusCode)

    Some(
      if (submissionParameters.isAsynchronous || submissionParameters.isDeferredSubmission) {
        // Capture thread-bound connection context (`ProcessorService.currentProcessorService`, etc.), request
        // context, and logger state synchronously on the incoming request thread before shifting to `IO` fibers.
        // Use independent `IndentedLogger` instances so concurrent async submissions do not share mutable
        // operation stacks or indentation levels.
        val asyncIndentedLogger = IndentedLogger.withNewIndentation(indentedLogger)
        val asyncDetailsLogger  = IndentedLogger.withNewIndentation(detailsLogger)
        val loggingCtxSnapshot  = LoggingContextSupport.snapshotContext()

        val connectIo =
          OutboundHttpRestriction.withPolicyOpt(outboundHttpPolicyOpt) {
            Connection.connectAsync(
              method           = submissionParameters.httpMethod,
              url              = absoluteResolvedURL,
              credentials      = submissionParameters.credentialsOpt,
              content          = messageBody.map(StreamedContent.asyncFromBytes(_, firstItemIgnoreCase(headers, ContentType))),
              headers          = headers,
              loadState        = true,
              logBody          = BaseSubmission.isLogBody
            )(
              logger           = asyncDetailsLogger,
              safeRequestCtx   = safeRequestCtx,
              connectionCtx    = ConnectionContextSupport.findContext(Map.empty),
              resourceResolver = submission.containingDocument.staticState.resourceResolverOpt
            )
          }

        Right(
          IO.defer {
            val startNs = System.nanoTime()
            connectIo.attempt.flatMap {
              case Right(cxr) =>
                val res =
                  LoggingContextSupport.withContextSnapshot(loggingCtxSnapshot) {
                    createConnectResult(cxr)(asyncIndentedLogger)
                  }
                recordAnalytics(startNs, isSuccessResult(res, cxr))
                IO.pure(res)
              case Left(t) =>
                recordAnalytics(startNs, succeeded = false)
                IO.raiseError(
                  LoggingContextSupport.withContextSnapshot(loggingCtxSnapshot) {
                    BaseSubmission.mapOutboundBlockedException(
                      submission           = submission,
                      submissionParameters = submissionParameters,
                      fallbackUri          = absoluteResolvedURL,
                      throwable            = t
                    )(asyncIndentedLogger)
                  }
                )
            }
          }
        )
      } else {
        val startNs = System.nanoTime()
        try {
          val cxr =
            OutboundHttpRestriction.withPolicyOpt(outboundHttpPolicyOpt) {
              Connection.connectNow(
                method           = submissionParameters.httpMethod,
                url              = absoluteResolvedURL,
                credentials      = submissionParameters.credentialsOpt,
                content          = messageBody.map(StreamedContent.fromBytes(_, firstItemIgnoreCase(headers, ContentType))),
                headers          = headers,
                loadState        = true,
                saveState        = true,
                logBody          = BaseSubmission.isLogBody
              )(
                logger           = detailsLogger,
                externalContext  = externalContext,
                resourceResolver = submission.containingDocument.staticState.resourceResolverOpt
              )
            }
          val res = createConnectResult(cxr)
          recordAnalytics(startNs, isSuccessResult(res, cxr))
          Left(res)
        } catch {
          case NonFatal(t) =>
            recordAnalytics(startNs, succeeded = false)
            throw BaseSubmission.mapOutboundBlockedException(
              submission           = submission,
              submissionParameters = submissionParameters,
              fallbackUri          = absoluteResolvedURL,
              throwable            = t
            )
        }
      }
    )
  }
}