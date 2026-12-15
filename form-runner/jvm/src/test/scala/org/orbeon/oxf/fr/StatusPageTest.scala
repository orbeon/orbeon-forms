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

import org.apache.commons.io.IOUtils
import org.orbeon.connection.BufferedContent
import org.orbeon.io.CharsetNames
import org.orbeon.oxf.externalcontext.ExternalContext.Session
import org.orbeon.oxf.externalcontext.SimpleSession
import org.orbeon.oxf.http.{HttpMethod, StatusCode}
import org.orbeon.oxf.pipeline.Transform
import org.orbeon.oxf.processor.XPLConstants
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, TestHttpClient}
import org.orbeon.oxf.util.{IndentedLogger, LoggerFactory}
import org.orbeon.oxf.xml.dom.IOSupport
import org.scalatest.funspec.AnyFunSpecLike


class StatusPageTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike {

  private def get(
    url            : String,
    headers        : Map[String, List[String]] = Map.empty,
    providedSession: Option[Session]           = None
  ): (Int, String, Option[Session]) = {
    val (_, response, sessionOpt, _) =
      TestHttpClient.connect(
        url             = url,
        method          = HttpMethod.GET,
        headers         = headers,
        content         = None,
        providedSession = providedSession
      )
    val body = new String(BufferedContent(response.content)(IOUtils.toByteArray).body, CharsetNames.Utf8)
    (response.statusCode, body, sessionOpt)
  }

  private val H1Regex = "<h1\\b".r

  describe("HTTP status pages (#2270)") {

    val standaloneCases = List(
      ("/not-found",                  StatusCode.NotFound,            "404", "Page Not Found"),
      ("/does-not-exist",             StatusCode.NotFound,            "404", "Page Not Found"),
      ("/fr/does-not-exist",          StatusCode.NotFound,            "404", "Page Not Found"),
      ("/fr/service/does-not-exist",  StatusCode.NotFound,            "404", "Page Not Found"),
      ("/unauthorized",               StatusCode.Forbidden,           "403", "Unauthorized"),
      ("/error",                      StatusCode.InternalServerError, "500", "An Error Has Occurred")
    )

    for ((path, expectedStatus, expectedCode, expectedTitle) <- standaloneCases) {
      it(s"must return $expectedStatus with a single styled heading, default light scheme, and configured logo for `$path`") {
        val (status, body, _) = get(path)

        assert(status == expectedStatus)
        assert(H1Regex.findAllMatchIn(body).size == 1)
        assert(body.contains(expectedTitle))
        assert(body.contains(s">$expectedCode<"))
        assert(body.contains("/config/theme/status-page.css"))
        assert(body.contains("/apps/fr/style/orbeon-logo.svg"))
        assert(body.contains("""data-orbeon-color-scheme="light""""))
        assert(! body.contains("navbar-inverse"))
        assert(! body.contains("/config/theme/examples.css"))
      }
    }

    it("must include Try Again and Go to Home actions without legacy error markup on `/error`") {
      val (status, body, _) = get("/error")

      assert(status == StatusCode.InternalServerError)
      assert(body.contains("""href="">Try Again</a>"""))
      assert(body.contains("""Go to Home</a>"""))
      assert(! body.contains("orbeon-error-panel"))
      assert(! body.contains("Internet Explorer"))
      assert(! body.contains("/config/theme/error.css"))
      assert(! body.contains("<script"))
    }

    val embeddableCases = List(
      ("/not-found?orbeon-embeddable=true",          StatusCode.NotFound,            "404", "Page Not Found"),
      ("/fr/does-not-exist?orbeon-embeddable=true",  StatusCode.NotFound,            "404", "Page Not Found"),
      ("/unauthorized?orbeon-embeddable=true",       StatusCode.Forbidden,           "403", "Unauthorized"),
      ("/error?orbeon-embeddable=true",              StatusCode.InternalServerError, "500", "An Error Has Occurred")
    )

    for ((path, expectedStatus, expectedCode, expectedTitle) <- embeddableCases) {
      it(s"must return $expectedStatus embeddable fragment with a single heading for `$path`") {
        val (status, body, _) = get(path)

        assert(status == expectedStatus)
        assert(! body.toLowerCase.contains("<!doctype"))
        assert(body.contains("orbeon-portlet-body"))
        assert(H1Regex.findAllMatchIn(body).size == 1)
        assert(body.contains(expectedTitle))
        assert(body.contains(s">$expectedCode<"))
        assert(body.contains("/config/theme/status-page.css"))
        assert(body.contains("/apps/fr/style/orbeon-logo.svg"))
        assert(body.contains("""data-orbeon-color-scheme="light""""))
        assert(! body.contains("navbar-inverse"))
        assert(! body.contains("/config/theme/examples.css"))
      }
    }

    describe("color scheme resolution (light / dark / system)") {

      for (scheme <- List("light", "dark", "system")) {
        it(s"must pick up `$scheme` from `fr-color-scheme` query parameter") {
          val (status, body, _) = get(s"/not-found?fr-color-scheme=$scheme")
          assert(status == StatusCode.NotFound)
          assert(body.contains(s"""data-orbeon-color-scheme="$scheme""""))
        }
      }

      it("must fall back to `light` for invalid `fr-color-scheme` parameter") {
        val (status, body, _) = get("/not-found?fr-color-scheme=invalid")
        assert(status == StatusCode.NotFound)
        assert(body.contains("""data-orbeon-color-scheme="light""""))
      }

      it("must pick up scheme from `orbeon-color-scheme` cookie header") {
        val (status, body, _) = get("/not-found", headers = Map("Cookie" -> List("orbeon-color-scheme=dark")))
        assert(status == StatusCode.NotFound)
        assert(body.contains("""data-orbeon-color-scheme="dark""""))
      }

      it("must prefer `fr-color-scheme` query parameter over cookie") {
        val (status, body, _) = get(
          "/not-found?fr-color-scheme=system",
          headers = Map("Cookie" -> List("orbeon-color-scheme=dark"))
        )
        assert(status == StatusCode.NotFound)
        assert(body.contains("""data-orbeon-color-scheme="system""""))
      }

      it("must pick up scheme from existing session attribute") {
        val session = new SimpleSession("test-status-page-session")
        session.setAttribute(FormRunner.ColorSchemeCookieName, "dark")
        val (status, body, _) = get("/unauthorized", providedSession = Some(session))
        assert(status == StatusCode.Forbidden)
        assert(body.contains("""data-orbeon-color-scheme="dark""""))
      }

      it("must propagate color scheme in embeddable mode") {
        val (status, body, _) = get("/not-found?orbeon-embeddable=true&fr-color-scheme=dark")
        assert(status == StatusCode.NotFound)
        assert(body.contains("""data-orbeon-color-scheme="dark""""))
      }

      it("must pick up color scheme on `/error` in standalone and embeddable modes") {
        val (status1, body1, _) = get("/error?fr-color-scheme=dark")
        assert(status1 == StatusCode.InternalServerError)
        assert(body1.contains("""data-orbeon-color-scheme="dark""""))

        val (status2, body2, _) = get("/error?orbeon-embeddable=true&fr-color-scheme=system")
        assert(status2 == StatusCode.InternalServerError)
        assert(body2.contains("""data-orbeon-color-scheme="system""""))
      }
    }

    describe("error page technical details (`error.xsl`)") {

      it("must render error message, call stack, and collapsible stack trace frames without inline script") {
        implicit val logger: IndentedLogger = new IndentedLogger(LoggerFactory.createLogger(classOf[StatusPageTest]))

        val framesXml = (1 to 12).map { i =>
          val cls = if (i == 1) "org.orbeon.oxf.fr.FormRunner" else s"java.lang.Frame$i"
          s"""<element>
             |  <class-name>$cls</class-name>
             |  <method-name>method$i</method-name>
             |  <file-name>File$i.scala</file-name>
             |  <line-number>${100 + i}</line-number>
             |</element>""".stripMargin
        }.mkString("\n")

        val exceptionsXml =
          s"""<exceptions>
             |  <exception>
             |    <type>org.orbeon.oxf.common.ValidationException</type>
             |    <message>Sample boom message</message>
             |    <location>
             |      <system-id>oxf:/apps/fr/example.xpl</system-id>
             |      <line>42</line>
             |      <column>10</column>
             |      <description>executing pipeline</description>
             |      <element>&lt;p:processor name="oxf:xslt"/&gt;</element>
             |    </location>
             |    <stack-trace-elements>
             |      $framesXml
             |    </stack-trace-elements>
             |  </exception>
             |</exceptions>""".stripMargin

        val resultDoc = Transform.transformDocument(
          transform      = Transform.FileReadDocument("/config/error.xsl"),
          inputs         = List("data" -> Some(Transform.InlineReadDocument("input.xml", IOSupport.readOrbeonDom(exceptionsXml), 0L))),
          transformQName = XPLConstants.UNSAFE_XSLT_PROCESSOR_QNAME
        )

        val html = resultDoc.getRootElement.serializeToString()
        assert(html.contains("orbeon-status-page-with-details"))
        assert(html.contains("orbeon-status-error-message"))
        assert(html.contains("Sample boom message"))
        assert(html.contains("orbeon-status-details"))
        assert(html.contains("Orbeon Forms Call Stack"))
        assert(html.contains("oxf:/apps/fr/example.xpl"))
        assert(html.contains("orbeon-status-frame-orbeon"))
        assert(html.contains("Show 2 more frames"))
        assert(! html.contains("<script"))
        assert(! html.contains("style="))
      }
    }
  }
}
