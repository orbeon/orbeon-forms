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
package org.orbeon.oxf.fr

import org.apache.logging.log4j.Level
import org.apache.logging.log4j.core.impl.Log4jLogEvent
import org.apache.logging.log4j.core.layout.PatternLayout
import org.apache.logging.log4j.message.SimpleMessage
import org.apache.logging.log4j.util.SortedArrayStringMap
import org.mockito.Mockito
import org.orbeon.oxf.externalcontext.*
import org.orbeon.oxf.fr.process.SimpleProcess
import org.orbeon.oxf.http.HttpMethod.{GET, POST, PUT}
import org.orbeon.oxf.http.HttpMethod
import org.orbeon.oxf.logging.{LifecycleLogger, LoggingContextConfig, LoggingContextSupport, MdcConnectionContextProvider, RequestLoggingContextSupport}
import org.orbeon.oxf.servlet.*
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport, XFormsSupport}
import org.scalatest.funspec.AnyFunSpecLike
import org.slf4j.MDC

import java.net.URI
import java.util as ju
import scala.collection.mutable
import scala.jdk.CollectionConverters.*


class LoggingContextTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport
     with XFormsSupport {

  import Private.*

  describe("Scoped MDC and `MdcConnectionContextProvider` (#7801)") {

    it("must nest, update, unwind on exception, and leave MDC clean") {
      MDC.clear()
      assert(Option(MDC.getCopyOfContextMap).forall(_.isEmpty))

      LoggingContextSupport.withOrbeonContext(List("request" -> "10", "path" -> "/xforms-server")) {
        assert(MDC.get("orbeon.request") == "10")
        assert(MDC.get("orbeon.path") == "/xforms-server")

        intercept[IllegalStateException] {
          LoggingContextSupport.withOrbeonContext(List("app" -> "acme", "form" -> "order")) {
            LoggingContextSupport.putOrbeonContext(List("version" -> "2"))
            assert(MDC.get("orbeon.app") == "acme")
            assert(MDC.get("orbeon.version") == "2")
            throw new IllegalStateException("expected")
          }
        }

        assert(MDC.get("orbeon.app") == null)
        assert(MDC.get("orbeon.version") == null)
        assert(MDC.get("orbeon.request") == "10")
      }

      assert(Option(MDC.getCopyOfContextMap).forall(_.isEmpty))
    }

    it("must snapshot and restore MDC stacks in `MdcConnectionContextProvider`") {
      MDC.clear()
      val provider = new MdcConnectionContextProvider
      val uri      = URI.create("/fr/service/custom/echo")

      val captured1 =
        LoggingContextSupport.withOrbeonContext(List("app" -> "app1", "form" -> "form1")) {
          provider.getContext(ju.Collections.emptyMap())
        }
      val captured2 =
        LoggingContextSupport.withOrbeonContext(List("app" -> "app2", "form" -> "form2")) {
          provider.getContext(ju.Collections.emptyMap())
        }

      assert(MDC.get("orbeon.app") == null)

      provider.pushContext(captured1, uri, "POST", ju.Collections.emptyMap(), ju.Collections.emptyMap())
      assert(MDC.get("orbeon.app") == "app1")
      assert(MDC.get("orbeon.form") == "form1")

      provider.pushContext(captured2, uri, "POST", ju.Collections.emptyMap(), ju.Collections.emptyMap())
      assert(MDC.get("orbeon.app") == "app2")
      assert(MDC.get("orbeon.form") == "form2")

      provider.popContext(captured2)
      assert(MDC.get("orbeon.app") == "app1")

      provider.popContext(captured1)
      assert(Option(MDC.getCopyOfContextMap).forall(_.isEmpty))
    }
  }

  describe("Request and Form Runner URL MDC population (#7801)") {

    it("must populate consistent `orbeon.*` keys across Form Runner pages, CRUD services, and nested internal requests") {
      MDC.clear()

      // 1. Form Runner detail URL
      val detailReq = newTestRequest("/fr/acme/order/edit/doc-123", GET, params = Map("draft" -> List("true")))
      RequestLoggingContextSupport.withRequest(detailReq) {
        val expectedReqId = LifecycleLogger.getOrSetRequestId(detailReq)
        assert(MDC.get("orbeon.request") == expectedReqId)
        assert(MDC.get("orbeon.path") == "/fr/acme/order/edit/doc-123")
        assert(MDC.get("orbeon.method") == "GET")
        assert(MDC.get("orbeon.app") == "acme")
        assert(MDC.get("orbeon.form") == "order")
        assert(MDC.get("orbeon.mode") == "edit")
        assert(MDC.get("orbeon.document") == "doc-123")
        assert(MDC.get("orbeon.draft") == "true")
      }
      assert(Option(MDC.getCopyOfContextMap).forall(_.isEmpty))

      // 2. Wildcard system page (`/fr/`) omits `app`, `form`, `version`
      val landingReq = newTestRequest("/fr/", GET)
      RequestLoggingContextSupport.withRequest(landingReq) {
        assert(MDC.get("orbeon.mode") == "landing")
        assert(MDC.get("orbeon.app") == null)
        assert(MDC.get("orbeon.form") == null)
        assert(MDC.get("orbeon.version") == null)
      }

      // 3. Persistence CRUD request with `Orbeon-Form-Definition-Version`
      val crudReq = newTestRequest(
        path    = "/fr/service/persistence/crud/acme/order/data/doc-456/data.xml",
        method  = PUT,
        headers = Map(Version.OrbeonFormDefinitionVersion -> Array("3"))
      )
      RequestLoggingContextSupport.withRequest(crudReq) {
        assert(MDC.get("orbeon.app") == "acme")
        assert(MDC.get("orbeon.form") == "order")
        assert(MDC.get("orbeon.version") == "3")
        assert(MDC.get("orbeon.document") == "doc-456")
        assert(MDC.get("orbeon.draft") == "false")
      }

      // 4. Nested internal requests: generic service keeps caller app/form/uuid, while cross-form CRUD overrides and restores
      val ajaxReq = newTestRequest("/xforms-server", POST)
      RequestLoggingContextSupport.withRequest(ajaxReq) {
        LoggingContextSupport.withOrbeonContext(
          List(
            "uuid"     -> "fb-uuid-1",
            "app"      -> "orbeon",
            "form"     -> "builder",
            "version"  -> "1",
            "document" -> "fb-doc-99",
            "mode"     -> "edit"
          )
        ) {
          // 4a. Generic service without URL app/form preserves caller's `orbeon/builder` context
          val dbSubReq = newTestRequest("/fr/service/custom/orbeon/database", POST)
          RequestLoggingContextSupport.withRequest(dbSubReq) {
            assert(MDC.get("orbeon.path") == "/fr/service/custom/orbeon/database")
            assert(MDC.get("orbeon.uuid") == "fb-uuid-1")
            assert(MDC.get("orbeon.app") == "orbeon")
            assert(MDC.get("orbeon.form") == "builder")
            assert(MDC.get("orbeon.document") == "fb-doc-99")
            assert(MDC.get("orbeon.mode") == "edit")
          }

          // 4b. Publish sub-request targeting `acme/order` overrides app/form and clears builder's doc/mode until exit
          val publishSubReq = newTestRequest(
            path    = "/fr/service/persistence/crud/acme/order/form/form.xhtml",
            method  = PUT,
            headers = Map(Version.OrbeonFormDefinitionVersion -> Array("2"))
          )
          RequestLoggingContextSupport.withRequest(publishSubReq) {
            assert(MDC.get("orbeon.path") == "/fr/service/persistence/crud/acme/order/form/form.xhtml")
            assert(MDC.get("orbeon.uuid") == "fb-uuid-1")
            assert(MDC.get("orbeon.app") == "acme")
            assert(MDC.get("orbeon.form") == "order")
            assert(MDC.get("orbeon.version") == "2")
            assert(MDC.get("orbeon.document") == null)
            assert(MDC.get("orbeon.mode") == null)
          }

          // Caller context restored intact
          assert(MDC.get("orbeon.path") == "/xforms-server")
          assert(MDC.get("orbeon.app") == "orbeon")
          assert(MDC.get("orbeon.form") == "builder")
          assert(MDC.get("orbeon.document") == "fb-doc-99")
          assert(MDC.get("orbeon.mode") == "edit")
        }
      }

      assert(Option(MDC.getCopyOfContextMap).forall(_.isEmpty))
    }
  }

  describe("Form Runner XForms document consistency with #7907 and property controls (#7801)") {

    it("must expose the exact same Form Runner keys in MDC as `SimpleProcess.findErrorContext` (#7907)") {
      MDC.clear()
      val (processorService, docOpt, _) = runFormRunner(
        app        = "orbeon",
        form       = "pta-remittance",
        mode       = "edit",
        documentId = Some("aed126ad8341b629f3b19ee7f3e9d4f7c83ebfe5")
      )

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, docOpt.get) {
          val errorContext = SimpleProcess.findErrorContext
          assert(errorContext.nonEmpty)

          // Every `(k, v)` in `#7907`'s `findErrorContext` is present under `orbeon.<k>` in MDC
          errorContext.foreach { case (k, v) =>
            assert(MDC.get(s"orbeon.$k") == v)
          }
          assert(MDC.get("orbeon.uuid") == docOpt.get.uuid)
        }
      }

      assert(MDC.get("orbeon.uuid") == null)
      assert(MDC.get("orbeon.app") == null)
    }

    it("must gate `orbeon.session` and `orbeon.username` behind `oxf.logging.context.sensitive` and honor `oxf.logging.context.enable`") {
      MDC.clear()
      val creds = Credentials(UserAndGroup("alice", None), List(SimpleRole("admin")), Nil)
      val req   = newTestRequest("/fr/acme/order/new", GET, sessionIdOpt = Some("sess-secret-42"), credentialsOpt = Some(creds))

      // Default: sensitive = false
      RequestLoggingContextSupport.withRequest(req, cachePropertiesOnRequest = false) {
        assert(MDC.get("orbeon.app") == "acme")
        assert(MDC.get("orbeon.session") == null)
        assert(MDC.get("orbeon.username") == null)
      }

      // Sensitive enabled
      DynamicTestPropertyProvider.withOverrides(
        LoggingContextConfig.SensitiveProperty -> ("boolean", "true")
      ) {
        RequestLoggingContextSupport.withRequest(req, cachePropertiesOnRequest = false) {
          assert(MDC.get("orbeon.app") == "acme")
          assert(MDC.get("orbeon.session") == "sess-secret-42")
          assert(MDC.get("orbeon.username") == "alice")
        }
      }

      // Context disabled altogether
      DynamicTestPropertyProvider.withOverrides(
        LoggingContextConfig.EnableProperty    -> ("boolean", "false"),
        LoggingContextConfig.SensitiveProperty -> ("boolean", "true")
      ) {
        RequestLoggingContextSupport.withRequest(req, cachePropertiesOnRequest = false) {
          assert(Option(MDC.getCopyOfContextMap).forall(_.isEmpty))
        }
      }
    }

    it("must scope and clean up incoming HTTP headers in `FormRunnerAuthFilter` for both new and legacy properties") {
      MDC.clear()

      for (propName <- List(LoggingContextConfig.HttpHeadersProperty, LoggingContextConfig.LegacyHttpHeadersProperty)) {
        DynamicTestPropertyProvider.withOverrides(
          propName -> ("boolean", "true")
        ) {
          val filter       = new FormRunnerAuthFilterImpl
          val mockReq      = newMockFilterRequest("/fr/service/persistence/form", Map("X-Request-Trace" -> List("trace-123")))
          val mockRes      = Mockito.mock(classOf[HttpServletResponse])
          var capturedHdr  = Option.empty[String]

          val chain: FilterChain = (_, _) => {
            capturedHdr = Option(MDC.get("orbeon-incoming-http-header-x-request-trace"))
          }

          filter.doFilter(mockReq, mockRes, chain)

          assert(capturedHdr.contains("trace-123"))
          assert(MDC.get("orbeon-incoming-http-header-x-request-trace") == null)
        }
      }
    }

    it("must format the commented `log4j2.xml` example `PatternLayout` cleanly with and without context") {
      val examplePattern =
        "%level %logger{1}%notEmpty{ - [req=%X{orbeon.request}]}%notEmpty{ [%X{orbeon.method} %X{orbeon.path}]}%notEmpty{ [%X{orbeon.app}%notEmpty{/%X{orbeon.form}}%notEmpty{ v%X{orbeon.version}}]}%notEmpty{ [mode=%X{orbeon.mode}]}%notEmpty{ [doc=%X{orbeon.document}]}%notEmpty{ [uuid=%X{orbeon.uuid}]} - %message"

      val layout = PatternLayout.newBuilder().withPattern(examplePattern).build()

      def render(mdc: Map[String, String], msg: String): String = {
        val contextData = new SortedArrayStringMap()
        mdc.foreach { case (k, v) => contextData.putValue(k, v) }
        val event =
          Log4jLogEvent.newBuilder()
            .setLoggerName("org.orbeon.oxf.xforms.processor.XFormsServer")
            .setLevel(Level.ERROR)
            .setMessage(new SimpleMessage(msg))
            .setContextData(contextData)
            .build()
        layout.toSerializable(event)
      }

      // Startup / background log with empty MDC: no empty brackets or dangling separators
      assert(render(Map.empty, "Started") == "ERROR XFormsServer - Started")

      // App-only custom service: no trailing slash
      assert(
        render(
          Map("orbeon.request" -> "7", "orbeon.method" -> "GET", "orbeon.path" -> "/fr/service/custom/acme/ping", "orbeon.app" -> "acme"),
          "Ping failed"
        ) == "ERROR XFormsServer - [req=7] [GET /fr/service/custom/acme/ping] [acme] - Ping failed"
      )

      // Full Form Runner Ajax error
      assert(
        render(
          Map(
            "orbeon.request"  -> "36",
            "orbeon.method"   -> "POST",
            "orbeon.path"     -> "/xforms-server",
            "orbeon.app"      -> "acme",
            "orbeon.form"     -> "order",
            "orbeon.version"  -> "2",
            "orbeon.mode"     -> "edit",
            "orbeon.document" -> "doc-99",
            "orbeon.uuid"     -> "uuid-abc"
          ),
          "submission error 404"
        ) == "ERROR XFormsServer - [req=36] [POST /xforms-server] [acme/order v2] [mode=edit] [doc=doc-99] [uuid=uuid-abc] - submission error 404"
      )
    }
  }

  private object Private {

    def newTestRequest(
      path          : String,
      method        : HttpMethod,
      headers       : Map[String, Array[String]] = Map.empty,
      params        : Map[String, List[String]]  = Map.empty,
      sessionIdOpt  : Option[String]             = None,
      credentialsOpt: Option[Credentials]        = None
    ): ExternalContext.Request = {
      val attrs = new ju.HashMap[String, AnyRef]()
      val sessOpt =
        sessionIdOpt.map { sid =>
          val mockSess = Mockito.mock(classOf[ExternalContext.Session])
          Mockito.when(mockSess.getId).thenReturn(sid)
          mockSess
        }

      new RequestAdapter {
        override def getRequestPath              : String                         = path
        override def getMethod                   : HttpMethod                     = method
        override def getAttributesMap            : ju.Map[String, AnyRef]         = attrs
        override def getHeaderValuesMap          : ju.Map[String, Array[String]]  = headers.asJava
        override def getParameterMap             : ju.Map[String, Array[AnyRef]]  = params.view.mapValues(_.toArray[AnyRef]).toMap.asJava
        override def credentials                 : Option[Credentials]            = credentialsOpt
        override def getSession(create: Boolean) : ExternalContext.Session        = {
          assert(! create, "Logging context must never force session creation")
          sessOpt.orNull
        }
      }
    }

    def newMockFilterRequest(
      path   : String,
      headers: Map[String, List[String]]
    ): HttpServletRequest = {
      val requestAttributes = mutable.Map[String, AnyRef]()
      new HttpServletRequestWrapper(Mockito.mock(classOf[HttpServletRequest])) {
        override def getAttribute(name: String)            : AnyRef                      = requestAttributes.get(name).orNull
        override def setAttribute(name: String, o: AnyRef) : Unit                        = requestAttributes += (name -> o)
        override def removeAttribute(name: String)         : Unit                        = requestAttributes -= name
        override def getHeader(name: String)               : String                      = headers.get(name).flatMap(_.headOption).orNull
        override def getHeaders(name: String)              : ju.Enumeration[String]      =
          headers.get(name).map(_.iterator).getOrElse(Iterator.empty).asJavaEnumeration
        override def getHeaderNames                        : ju.Enumeration[String]      = headers.keysIterator.asJavaEnumeration
        override def getPathInfo                           : String                      = path
        override def getRequestPathInfo                    : String                      = path
      }
    }
  }
}
