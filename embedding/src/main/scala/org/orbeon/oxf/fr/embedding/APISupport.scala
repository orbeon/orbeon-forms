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
package org.orbeon.oxf.fr.embedding

import cats.data.NonEmptyList
import org.apache.commons.io.IOUtils
import org.apache.hc.client5.http.cookie.{BasicCookieStore, CookieStore}
import org.orbeon.connection.ConnectionContextSupport.EmptyConnectionContexts
import org.orbeon.connection.{BufferedContent, Content, StreamedContent}
import org.orbeon.fr.FormRunnerPath
import org.orbeon.io.IOUtils.*
import org.orbeon.oxf.externalcontext.ExternalContext
import org.orbeon.oxf.fr.embedding.servlet.ServletEmbeddingContextWithResponse
import org.orbeon.oxf.http.*
import org.orbeon.oxf.http.Headers.*
import org.orbeon.oxf.http.HttpMethod.{GET, POST}
import org.orbeon.oxf.servlet.{HttpServletRequest, HttpServletResponse}
import org.orbeon.oxf.util.*
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.MarkupUtils.*
import org.orbeon.oxf.util.PathUtils.*
import org.orbeon.wsrp.WSRPSupport
import org.orbeon.xforms.Constants
import org.slf4j.LoggerFactory

import java.io.{BufferedWriter, OutputStreamWriter, Writer}
import scala.util.matching.Regex


object APISupport {

  import Private.*

  val Logger = LoggerFactory.getLogger(List("org", "orbeon", "embedding") mkString ".") // so JARJAR doesn't touch this!

  case class Redirect(
    location   : String,
    exitPortal : Boolean = false
  ) {
    require(location ne null, "Missing redirect location")
  }

  type StreamedContentOrRedirect = StreamedContent Either Redirect
  type BufferedContentOrRedirect = BufferedContent Either Redirect

  def proxyPage(
    baseURL      : String,
    path         : String,
    headers      : List[(String, String)],
    params       : List[(String, String)]
  )(implicit
    ctx          : EmbeddingContextWithResponse
  ): Unit = {

    Logger.debug(s"proxying page for path = `$path`")

    val url = FormRunnerPath.formRunnerURL(baseURL, path, embeddable = true)

    callService(RequestDetails(None, url, path, headers, params))._1 match {
      case Left(content: StreamedContent) =>
        useAndClose(content)(writeResponseBody(mustRewriteForMediatype))
      case Right(Redirect(_, _)) =>
        throw new UnsupportedOperationException
    }
  }

  def proxyServletResources(
    req          : HttpServletRequest,
    res          : HttpServletResponse,
    namespace    : String,
    resourcePath : String
  ): Unit =
    withSettings(req, res.getWriter) { settings =>

      implicit val ctx = new ServletEmbeddingContextWithResponse(
        req,
        Right(res),
        namespace,
        settings.orbeonPrefix,
        settings.httpClient
      )

      APISupport.sanitizeResourceId(resourcePath, settings.FormRunnerResourcePathRegex) match {
        case Some(sanitizedResourcePath) =>

          val url = FormRunnerPath.formRunnerURL(settings.formRunnerURL, sanitizedResourcePath, embeddable = false)

          val contentFromRequest =
            req.getMethod == "POST" option
              StreamedContent(
                req.getInputStream,
                Option(req.getContentType),
                Some(req.getContentLength.toLong) filter (_ >= 0L),
                None
              )

          proxyResource(
            RequestDetails(
              content = contentFromRequest,
              url     = url,
              path    = sanitizedResourcePath,
              headers = browserHeadersToForward(req),
              params  = Option(req.getQueryString).map(decodeSimpleQuery).getOrElse(Nil),
              canUpdateRemoteSession = false
            )
          )

        case None =>
          ctx.setStatusCode(StatusCode.NotFound)
      }
    }

  def proxySubmission(
    req : HttpServletRequest,
    res : HttpServletResponse
  ): Unit =
    withSettings(req, res.getWriter) { settings =>

      Logger.debug("proxying submission")

      implicit val ctx = new ServletEmbeddingContextWithResponse(
        req,
        Right(res),
        Constants.NamespacePrefix + "0",
        settings.orbeonPrefix,
        settings.httpClient
      )

      val contentFromRequest =
        StreamedContent(
          inputStream   = req.getInputStream,
          contentType   = Option(req.getContentType),
          contentLength = Some(req.getContentLength.toLong).filter(_ >= 0),
          title         = None
        )

      val (contentOrRedirect, httpResponse) =
        APISupport.callService(RequestDetails(
          content = Some(contentFromRequest),
          url     = settings.formRunnerURL.dropTrailingSlash + Constants.XFormsServerSubmit,
          path    = Constants.XFormsServerSubmit,
          headers = browserHeadersToForward(req),
          params  = Nil,
          canUpdateRemoteSession = false
        ))

      contentOrRedirect match {
        case Right(Redirect(location, true)) =>
          res.sendRedirect(location)
        case Right(Redirect(_, false)) =>
          throw new NotImplementedError
        case Left(content: StreamedContent) =>

          ctx.setStatusCode(httpResponse.statusCode)
          httpResponse.content.contentType foreach (ctx.setHeader(Headers.ContentType, _))

          proxyCapitalizeAndCombineHeaders(httpResponse.headers, request = false).foreach((ctx.setHeader _).tupled)

          useAndClose(content)(APISupport.writeResponseBody(mustRewriteForMediatype))
      }
    }

  def proxyResource(requestDetails: RequestDetails)(implicit ctx: EmbeddingContextWithResponse): Unit = {

    Logger.debug(s"proxying resource for URL = `${requestDetails.url}`")

    val res = connectURL(requestDetails)

    ctx.setStatusCode(res.statusCode)
    res.content.contentType foreach (ctx.setHeader(Headers.ContentType, _))

    proxyCapitalizeAndCombineHeaders(res.headers, request = false).foreach((ctx.setHeader _).tupled)

    useAndClose(res.content)(writeResponseBody(mediatype => mustRewriteForMediatype(mediatype) || mustRewriteForPath(requestDetails.path)))
  }

  // Match on headers in a case-insensitive way, but the header we sent follows the capitalization of the
  // header specified in the init parameter.
  def headersToForward(clientHeaders: List[(String, NonEmptyList[String])], configuredHeaders: Map[String, String]): Iterable[(String, String)] =
    for {
      (name, value) <- proxyAndCombineRequestHeaders(clientHeaders)
      originalName  <- configuredHeaders.get(name.toLowerCase)
    } yield
      originalName -> value

  // Call the Orbeon service at the other end
  def callService(requestDetails: RequestDetails)(implicit ctx: EmbeddingContext): (StreamedContentOrRedirect, HttpResponse) = {

    Logger.debug(s"calling service for URL = `${requestDetails.url}`")

    val cx = connectURL(requestDetails)

    val redirectOrContent =
      if (StatusCode.isRedirectCode(cx.statusCode)) {
        // https://github.com/orbeon/orbeon-forms/issues/2967
        val location = cx.headers("Location").head
        Right(Redirect(location, exitPortal = urlHasProtocol(location)))
      } else
        Left(cx.content)

    redirectOrContent -> cx
  }

  def mustRewriteForMediatype(mediatype: String): Boolean =
    ContentTypes.isTextOrXMLOrJSONContentType(mediatype)

  def mustRewriteForPath(path: String): Boolean =
    path match {
      case Constants.FormDynamicResourcesRegex(_) => true
      case _                                      => false
    }

  def writeResponseBody(doRewrite: String => Boolean)(content: Content)(implicit ctx: EmbeddingContextWithResponse): Unit =
    content.contentType.flatMap(ContentTypes.getContentTypeMediaType) match {
      case Some(mediatype) if doRewrite(mediatype) =>
        // Text/JSON/XML content type: rewrite response content
        val encoding        = content.contentType.flatMap(ContentTypes.getContentTypeCharset).getOrElse(ExternalContext.StandardCharacterEncoding)
        val contentAsString = useAndClose(content.stream)(IOUtils.toString(_, encoding))
        val encodeForXML    = ContentTypes.isXMLMediatype(mediatype)

        def decodeURL(encoded: String) = {
          val decodedURL = ctx.decodeURL(encoded)
          if (encodeForXML) decodedURL.escapeXmlMinimal else decodedURL
        }

        // `Writer` is only used for `embedPageJava()`
        useAndClose(ctx.output.fold(identity, os => new BufferedWriter(new OutputStreamWriter(os, encoding)))) { writer =>
          WSRPSupport.decodeWSRPContent(
            content   = contentAsString,
            ns        = ctx.namespace,
            decodeURL = decodeURL,
            writer    = writer
          )
        }
      case other =>
        // All other types: just copy
        Logger.debug(s"using ctx.outputStream for mediatype = `$other`")
        ctx.output match {
          case Right(os) =>
            useAndClose(content.stream)(IOUtils.copy(_, os): Unit)
          case Left(writer)  =>
            Logger.warn(s"unable to obtain `OutputStream` possibly because of a missing mediatype downstream")
            writer.write("unable to provide content")
        }
    }

  def scopeSettings[T](req: HttpServletRequest, settings: EmbeddingSettings)(body: => T): T = {
    req.setAttribute(SettingsKey, settings)
    try body
    finally req.removeAttribute(SettingsKey)
  }

  def withSettings[T](req: HttpServletRequest, writer: => Writer)(body: EmbeddingSettings => T): Unit =
    Option(req.getAttribute(SettingsKey).asInstanceOf[EmbeddingSettings]) match {
      case Some(settings) =>
        body(settings): Unit
      case None =>
        val msg = "ERROR: Orbeon Forms embedding filter is not configured."
        Logger.error(msg)
        writer.write(msg)
    }

  def nextNamespace(req: HttpServletRequest) = {

    val newValue =
      Option(req.getAttribute(LastNamespaceIndexKey).asInstanceOf[Integer]) match {
        case Some(value) => value + 1
        case None        => 0
      }

    req.setAttribute(LastNamespaceIndexKey, newValue: Integer)

    Constants.NamespacePrefix + newValue
  }

  val DefaultFormRunnerResourcePath =
    """(?xi)
      (
        # XForms server paths
        (?:
          /xforms-server
          (?:
            (?:
              |
              /upload
              |
              /dynamic/[^/^.]+
              |
              -submit
            )
            |
            (?:
              /.+[.]
              (?:
                css|js
              )
            )
          )
        )
        |
        # PDF/TIFF service paths
        (?:
          /fr/service/
          [^/^.]+
          /
          [^/^.]+
          /
          (?:
            pdf|tiff
          )
          /
          [^/^.]+
          /
          [0-9A-Za-z\-]+
          (?:
            /[^/]+
          )?
          [.]
          (?:
            pdf|tiff
          )
        )
        |
        # PDF/TIFF resource paths
        (?:
          /fr/
          [^/^.]+
          /
          [^/^.]+
          /
          (?:
            pdf|tiff
          )
          /
          [^/^.]+
        )
        |
        # Other asset paths
        (?:
          # Optional versioned resources token
          (?:
            /
            # https://github.com/orbeon/orbeon-forms/issues/6833
            [^/]+
          )?
          /
          (?:
            apps/fr/style
            |
            ops
            |
            xbl
            |
            forms/orbeon/builder/images
            |
            webjars
          )
          /
          .+
          [.]
          (?:
            gif|css|pdf|js|map|png|jpg|ico|svg|ttf|eot|woff|woff2
          )
        )
      )
    """

  // First level of sanitation: parse, normalize and keep the path only
  def sanitizeAsUrlNoParents(s: String): Option[String] = {

    def sanitizeResourcePath(s: String): String =
      new java.net.URI(s).normalize().getPath

    def hasNoParent(s: String): Boolean =
      ! s.contains("/..") && ! s.contains("../")

    Option(s).map(sanitizeResourcePath).filter(hasNoParent)
  }

  // Resources are whitelisted to prevent unauthorized access to pages
  def sanitizeResourceId(s: String, FormRunnerResourcePath: Regex): Option[String] =
    sanitizeAsUrlNoParents(s).collect {
      case FormRunnerResourcePath(resourcePath) => resourcePath
    }

  private object Private {

    val SettingsKey           = "orbeon.form-runner.filter-settings"
    val RemoteSessionIdKey    = "orbeon.form-runner.remote-session-id"
    val LastNamespaceIndexKey = "orbeon.form-runner.last-namespace-index"

    val CredentialsHeaderNamesLower = Set(OrbeonUsernameLower, OrbeonGroupLower, OrbeonRolesLower, OrbeonCredentialsLower)

    def browserHeadersToForward(req: HttpServletRequest): List[(String, String)] =
      proxyCapitalizeAndCombineHeaders(req.headerNamesWithValues, request = true)
        .filterNot { case (name, _) => CredentialsHeaderNamesLower(name.toLowerCase) }
        .toList

    // POST when we get RequestDetails for:
    //
    // - actions requests
    // - resources requests: Ajax requests, form posts, and uploads
    //
    // GET otherwise for:
    //
    // - render requests
    // - resources: typically image, CSS, JavaScript, etc.
    def connectURL(requestDetails: RequestDetails)(implicit ctx: EmbeddingContext): HttpResponse =
      ctx.httpClient.connect(
        url         = recombineQuery(requestDetails.url, requestDetails.params),
        credentials = None,
        cookieStore =
          if (requestDetails.canUpdateRemoteSession)
            getOrCreateCookieStore
          else
            copyOfCookieStore,
        method      = if (requestDetails.content.isEmpty) GET else POST,
        headers     = requestDetails.headersMapWithContentType + (Headers.OrbeonClient -> List(ctx.client)),
        content     = requestDetails.content
      )(
        requestCtx  = None
      )

    private def findCookieStore(implicit ctx: EmbeddingContext): Option[CookieStore] =
      ctx.getSessionAttribute(RemoteSessionIdKey).map(_.asInstanceOf[CookieStore])

    private def getOrCreateCookieStore(implicit ctx: EmbeddingContext): CookieStore =
      findCookieStore.getOrElse {
        val newCookieStore = new BasicCookieStore
        ctx.setSessionAttribute(RemoteSessionIdKey, newCookieStore)
        newCookieStore
      }

    private def copyOfCookieStore(implicit ctx: EmbeddingContext): CookieStore = {
      val newCookieStore = new BasicCookieStore
      findCookieStore.foreach(_.getCookies.forEach(newCookieStore.addCookie))
      newCookieStore
    }
  }
}
