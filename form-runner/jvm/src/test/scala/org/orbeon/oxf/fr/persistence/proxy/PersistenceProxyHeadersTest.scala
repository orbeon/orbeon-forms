/**
 * Copyright (C) 2026 Orbeon, Inc.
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

import com.sun.net.httpserver.{HttpExchange, HttpServer}
import org.mockito.Mockito
import org.orbeon.connection.StreamedContent
import org.orbeon.io.CharsetNames
import org.orbeon.oxf.externalcontext.*
import org.orbeon.oxf.fr.Version
import org.orbeon.oxf.fr.persistence.proxy.PersistenceProxy.OutgoingRequest
import org.orbeon.oxf.http.{BasicCredentials, Headers, HttpMethod, StatusCode}
import org.orbeon.oxf.properties.PropertyLoader
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport, TestHttpClient}
import org.orbeon.oxf.util.{ContentTypes, IndentedLogger}
import org.scalatest.funspec.AnyFunSpecLike

import java.net.{InetSocketAddress, URI}
import java.nio.charset.StandardCharsets
import java.util as ju
import java.util.Base64
import java.util.concurrent.ConcurrentLinkedQueue
import scala.collection.mutable
import scala.jdk.CollectionConverters.*


object PersistenceProxyHeadersTest {
  private final case class RecordedRequest(
    method : String,
    path   : String,
    headers: Map[String, List[String]]
  ) {
    def headerValuesIgnoreCase(name: String): List[String] =
      Headers.allItemsIgnoreCase(headers, name).toList
  }
}

class PersistenceProxyHeadersTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike {

  import PersistenceProxyHeadersTest.*

  private val OrbeonBaseUrl = URI.create("http://localhost:8080/orbeon")

  private def newExternalContext(
    incomingHeaders    : Map[String, List[String]],
    incomingCookiesList: List[(String, String)]          = Nil,
    externalSessionOpt : Option[ExternalContext.Session] = None,
    webAppToken        : String                          = "real-webapp-token"
  ): ExternalContext = {

    val req = new RequestAdapter {
      override val getHeaderValuesMap: ju.Map[String, Array[String]] =
        incomingHeaders.map { case (k, v) => k -> v.toArray }.asJava
      override val getScheme: String      = OrbeonBaseUrl.getScheme
      override val getServerName: String  = OrbeonBaseUrl.getHost
      override val getServerPort: Int     = OrbeonBaseUrl.getPort
      override val getContextPath: String = OrbeonBaseUrl.getPath
      override def getClientContextPath(urlString: String): String = getContextPath
      override val servicePrefix: String  = OrbeonBaseUrl.toString
      override def getSession(create: Boolean): ExternalContext.Session = externalSessionOpt.orNull
      override def incomingCookies: Iterable[(String, String)] = incomingCookiesList
      override val getAttributesMap: ju.Map[String, AnyRef] = new ju.HashMap
    }

    PropertyLoader.getPropertyStore(Some(req))

    val webAppContext = Mockito.mock(classOf[WebAppContext])
    Mockito.when(webAppContext.attributes).thenReturn(
      mutable.Map[String, AnyRef](Headers.OrbeonTokenLower -> webAppToken)
    )

    val ec = Mockito.mock(classOf[ExternalContext])
    Mockito.when(ec.getRequest).thenReturn(req)
    Mockito.when(ec.getWebAppContext).thenReturn(webAppContext)
    ec
  }

  private def withEmbeddedHttpServer[T](
    responseBodyByPath: String => String
  )(
    body: (String, ConcurrentLinkedQueue[RecordedRequest]) => T
  ): T = {
    val recorded = new ConcurrentLinkedQueue[RecordedRequest]()
    val server   = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/", (exchange: HttpExchange) => {
      val headerMap =
        exchange.getRequestHeaders.entrySet().asScala.map { entry =>
          entry.getKey -> Option(entry.getValue).map(_.asScala.toList).getOrElse(Nil)
        }.toMap

      val drain = exchange.getRequestBody
      while (drain.read() != -1) ()
      drain.close()

      val path = exchange.getRequestURI.getPath

      recorded.add(
        RecordedRequest(
          method  = exchange.getRequestMethod,
          path    = path,
          headers = headerMap
        )
      )

      val responseBytes = responseBodyByPath(path).getBytes(CharsetNames.Utf8)
      exchange.getResponseHeaders.add("Content-Type", "application/xml; charset=utf-8")
      exchange.sendResponseHeaders(StatusCode.Ok, responseBytes.length.toLong)
      val os = exchange.getResponseBody
      os.write(responseBytes)
      os.close()
    })
    server.start()
    try {
      val port = server.getAddress.getPort
      body(s"http://127.0.0.1:$port", recorded)
    } finally {
      server.stop(0)
    }
  }

  describe("PersistenceProxy.buildOutgoingUrlAndHeaders") {

    val IncomingHeaders = Map(
      "orbeon-token"                   -> List("incoming-or-forged-token"),
      "authorization"                  -> List("Basic bG9jYWw6cGFzcw=="),
      "orbeon-credentials"             -> List("""{"username":"alice","groups":[],"roles":[],"organizations":[]}"""),
      "orbeon-form-definition-version" -> List("2"),
      "x-custom-header"                -> List("custom-val"),
      "cookie"                         -> List("JSESSIONID=session-123; OTHER=ignored")
    )

    it("must replace incoming `Orbeon-Token` with webapp token for internal providers and omit it for external providers") {
      DynamicTestPropertyProvider.withOverrides(
        "oxf.http.forward-cookies" -> ("string", "JSESSIONID")
      ) {
        val session = new SimpleSession("session-123")
        implicit val ec: ExternalContext    = newExternalContext(
          incomingHeaders = IncomingHeaders,
          incomingCookiesList = List("JSESSIONID" -> "session-123"),
          externalSessionOpt = Some(session),
          webAppToken     = "webapp-secret-token"
        )
        implicit val logger: IndentedLogger = ResourceManagerSupport.newIndentedLogger

        val outgoingReq = OutgoingRequest(HttpMethod.GET, IncomingHeaders)

        // 1. Internal provider URI -> carries real webapp `Orbeon-Token`, forwarded cookie, and incoming `Authorization`
        val (_, internalHeaders) =
          PersistenceProxy.buildOutgoingUrlAndHeaders(
            request     = outgoingReq,
            uri         = "/fr/service/postgresql/crud/acme/order/data/1/data.xml",
            headers     = Map("Orbeon-Datasource" -> "postgresql"),
            credentials = None
          )

        assert(Headers.allItemsIgnoreCase(internalHeaders, Headers.OrbeonToken).toList == List("webapp-secret-token"))
        assert(Headers.firstItemIgnoreCase(internalHeaders, Headers.Authorization).contains("Basic bG9jYWw6cGFzcw=="))
        assert(Headers.firstItemIgnoreCase(internalHeaders, Headers.Cookie).contains("JSESSIONID=session-123"))
        assert(Headers.firstItemIgnoreCase(internalHeaders, Headers.OrbeonCredentials).isDefined)
        assert(Headers.firstItemIgnoreCase(internalHeaders, Version.OrbeonFormDefinitionVersion).contains("2"))
        assert(Headers.firstItemIgnoreCase(internalHeaders, "Orbeon-Datasource").contains("postgresql"))
        assert(Headers.firstItemIgnoreCase(internalHeaders, "X-Custom-Header").contains("custom-val"))

        // 2. External provider URI without explicit credentials -> `Orbeon-Token` stripped
        val (_, externalHeaders) =
          PersistenceProxy.buildOutgoingUrlAndHeaders(
            request     = outgoingReq,
            uri         = "https://persistence.example.com/crud/acme/order/data/1/data.xml",
            headers     = Map("Orbeon-Datasource" -> "ext"),
            credentials = None
          )

        assert(Headers.allItemsIgnoreCase(externalHeaders, Headers.OrbeonToken).isEmpty)
        assert(Headers.firstItemIgnoreCase(externalHeaders, Headers.Authorization).contains("Basic bG9jYWw6cGFzcw=="))
        assert(Headers.firstItemIgnoreCase(externalHeaders, Headers.Cookie).contains("JSESSIONID=session-123"))
        assert(Headers.firstItemIgnoreCase(externalHeaders, Headers.OrbeonCredentials).isDefined)
        assert(Headers.firstItemIgnoreCase(externalHeaders, Version.OrbeonFormDefinitionVersion).contains("2"))
        assert(Headers.firstItemIgnoreCase(externalHeaders, "X-Custom-Header").contains("custom-val"))
      }
    }

    it("must omit `Orbeon-Token`, incoming `Authorization`, and forwarded session cookies when explicit `BasicCredentials` are provided") {
      DynamicTestPropertyProvider.withOverrides(
        "oxf.http.forward-cookies" -> ("string", "JSESSIONID")
      ) {
        val session = new SimpleSession("session-123")
        implicit val ec: ExternalContext    = newExternalContext(
          incomingHeaders = IncomingHeaders,
          incomingCookiesList = List("JSESSIONID" -> "session-123"),
          externalSessionOpt = Some(session),
          webAppToken     = "webapp-secret-token"
        )
        implicit val logger: IndentedLogger = ResourceManagerSupport.newIndentedLogger

        val outgoingReq       = OutgoingRequest(HttpMethod.POST, IncomingHeaders)
        val remoteCredentials = BasicCredentials("remote-user", Some("remote-pass"), preemptiveAuth = true, domain = None)

        val (_, remoteHeaders) =
          PersistenceProxy.buildOutgoingUrlAndHeaders(
            request     = outgoingReq,
            uri         = "https://remote-orbeon.example.com/orbeon/fr/service/persistence/form",
            headers     = Map.empty,
            credentials = Some(remoteCredentials)
          )

        assert(Headers.allItemsIgnoreCase(remoteHeaders, Headers.OrbeonToken).isEmpty)
        assert(Headers.allItemsIgnoreCase(remoteHeaders, Headers.Authorization).isEmpty)
        assert(Headers.allItemsIgnoreCase(remoteHeaders, Headers.Cookie).isEmpty)
        assert(Headers.firstItemIgnoreCase(remoteHeaders, Headers.OrbeonCredentials).isDefined)
        assert(Headers.firstItemIgnoreCase(remoteHeaders, "X-Custom-Header").contains("custom-val"))
      }
    }
  }

  describe("End-to-end PersistenceProxy outbound HTTP headers") {

    it("must not send `Orbeon-Token` over HTTP to an external persistence provider") {
      withEmbeddedHttpServer(_ => """<documents search-total="0"/>""") { (baseUrl, recorded) =>
        DynamicTestPropertyProvider.withOverrides(
          "oxf.fr.persistence.provider.ext-app.*.data" -> ("string", "ext-prov"),
          "oxf.fr.persistence.ext-prov.uri"            -> ("anyURI", s"$baseUrl/ext-prov")
        ) {
          val searchBody = "<search><query/><page-size>10</page-size><page-number>1</page-number></search>"
          val (_, resp, _, _) =
            TestHttpClient.connect(
              url     = "/fr/service/persistence/search/ext-app/my-form",
              method  = HttpMethod.POST,
              headers = Map(
                Headers.ContentType                 -> List(ContentTypes.XmlContentType),
                Version.OrbeonFormDefinitionVersion -> List("1"),
                "X-Trace-Id"                        -> List("trace-42")
              ),
              content = Some(StreamedContent.fromBytes(searchBody.getBytes(StandardCharsets.UTF_8), Some(ContentTypes.XmlContentType)))
            )
          try assert(resp.statusCode == StatusCode.Ok)
          finally resp.disconnect()

          val reqs = recorded.asScala.toList
          assert(reqs.size == 1)
          val extReq = reqs.head
          assert(extReq.method == "POST")
          assert(extReq.path == "/ext-prov/search/ext-app/my-form")
          assert(extReq.headerValuesIgnoreCase(Headers.OrbeonToken).isEmpty)
          assert(extReq.headerValuesIgnoreCase(Version.OrbeonFormDefinitionVersion) == List("1"))
          assert(extReq.headerValuesIgnoreCase("X-Trace-Id") == List("trace-42"))
        }
      }
    }

    it("must send remote `BasicCredentials` without `Orbeon-Token`, incoming `Authorization`, or local session cookies to remote Form Runner servers") {
      withEmbeddedHttpServer(_ => "<forms/>") { (baseUrl, recorded) =>
        val remoteOrbeonUrl = s"$baseUrl/remote-orbeon"
        DynamicTestPropertyProvider.withOverrides(
          "oxf.fr.persistence.provider.*.*.form" -> ("string", "resource"),
          "oxf.fr.home.remote-servers"           -> ("string", s"""[{"name":"prod","label":"Prod","url":"$remoteOrbeonUrl"}]"""),
          "oxf.http.forward-cookies"             -> ("string", "JSESSIONID")
        ) {
          val formSearchXml =
            s"""<search><remote-server url="$remoteOrbeonUrl" username="remote-admin" password="remote-secret"/></search>"""

          val localBasicAuth  = "Basic " + Base64.getEncoder.encodeToString("local-user:local-secret".getBytes(StandardCharsets.UTF_8))
          val remoteBasicAuth = "Basic " + Base64.getEncoder.encodeToString("remote-admin:remote-secret".getBytes(StandardCharsets.UTF_8))
          val localSession    = new SimpleSession("local-jsession-999")

          val (_, resp, _, _) =
            TestHttpClient.connect(
              url             = "/fr/service/persistence/form",
              method          = HttpMethod.POST,
              headers         = Map(
                Headers.ContentType   -> List(ContentTypes.XmlContentType),
                Headers.Authorization -> List(localBasicAuth),
                Headers.Cookie        -> List("JSESSIONID=local-jsession-999")
              ),
              content         = Some(StreamedContent.fromBytes(formSearchXml.getBytes(StandardCharsets.UTF_8), Some(ContentTypes.XmlContentType))),
              providedSession = Some(localSession)
            )
          try assert(resp.statusCode == StatusCode.Ok)
          finally resp.disconnect()

          val reqs = recorded.asScala.toList
          assert(reqs.size == 1)
          val remoteReq = reqs.head
          assert(remoteReq.method == "POST")
          assert(remoteReq.path == "/remote-orbeon/fr/service/persistence/form")
          assert(remoteReq.headerValuesIgnoreCase(Headers.OrbeonToken).isEmpty)
          assert(remoteReq.headerValuesIgnoreCase(Headers.Cookie).isEmpty)
          assert(remoteReq.headerValuesIgnoreCase(Headers.Authorization) == List(remoteBasicAuth))
        }
      }
    }
  }
}
