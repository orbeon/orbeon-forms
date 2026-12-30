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

import com.sun.net.httpserver.{HttpExchange, HttpServer}
import org.orbeon.io.CharsetNames
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport}
import org.orbeon.oxf.util.{AllowedExternalUrls, AllowedInternalPaths}
import org.orbeon.oxf.xforms.action.XFormsAPI.{sendThrowOnError, setvalue, topLevelInstance}
import org.orbeon.oxf.xforms.event.XFormsEvent.PropertyValue
import org.orbeon.oxf.xforms.submission.InternalServiceRestrictionContext
import org.orbeon.oxf.xml.XMLConstants
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import java.net.{InetSocketAddress, URI}
import java.util.concurrent.ConcurrentLinkedQueue
import scala.util.Try


class FormRunnerAllowedExternalUrlsTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  import Private.*

  describe("FormRunnerAllowedExternalUrls property resolution") {

    it("must deny external URLs by default while keeping demo form overrides for orbeon-features") {
      val defaultPolicy = FormRunnerAllowedExternalUrls.allowedExternalUrls("acme", "my-form")
      assert(! defaultPolicy.allowPrivateIps)
      assert(! defaultPolicy.isExternalUrlAllowed(URI.create("https://api.nobelprize.org/2.1/nobelPrizes?nobelPrizeYear=2023")))
      assert(! defaultPolicy.isExternalUrlAllowed(URI.create("https://rickandmortyapi.com/api/character?name=rick")))

      val nobelPolicy = FormRunnerAllowedExternalUrls.allowedExternalUrls("orbeon-features", "nobel-prizes")
      assert(nobelPolicy.isExternalUrlAllowed(URI.create("https://api.nobelprize.org/2.1/nobelPrizes?nobelPrizeYear=2023")))
      assert(! nobelPolicy.isExternalUrlAllowed(URI.create("https://rickandmortyapi.com/api/character")))

      val controlsPolicy = FormRunnerAllowedExternalUrls.allowedExternalUrls("orbeon-features", "controls")
      assert(controlsPolicy.isExternalUrlAllowed(URI.create("https://rickandmortyapi.com/api/character?name=rick&page=1")))
      assert(! controlsPolicy.isExternalUrlAllowed(URI.create("https://api.nobelprize.org/2.1/nobelPrizes")))
    }

    it("must honor non-boot allowed-urls but ignore non-boot allow-private-ips") {
      val nonBootPs = PropertySet.forTests(List(
        PropertyParams(
          namespaces       = Map.empty,
          name             = s"${FormRunnerAllowedExternalUrls.AllowedExternalUrlsPropertyName}.acme.claim",
          typeQName        = XMLConstants.XS_STRING_QNAME,
          stringValue      = "https://api.acme.example.com/v1 http://127.0.0.1:9999",
          fromBootProvider = false
        ),
        PropertyParams(
          namespaces       = Map.empty,
          name             = s"${FormRunnerAllowedExternalUrls.AllowPrivateIpsPropertyName}.acme.claim",
          typeQName        = XMLConstants.XS_BOOLEAN_QNAME,
          stringValue      = "true",
          fromBootProvider = false
        )
      ))

      val nonBootPolicy = FormRunnerAllowedExternalUrls.allowedExternalUrls("acme", "claim", None, nonBootPs)
      assert(! nonBootPolicy.allowPrivateIps)
      assert(nonBootPolicy.isExternalUrlAllowed(URI.create("https://api.acme.example.com/v1/orders")))
      assert(! nonBootPolicy.isExternalUrlAllowed(URI.create("http://127.0.0.1:9999/orders")))

      val bootPs = PropertySet.forTests(List(
        PropertyParams(
          namespaces       = Map.empty,
          name             = s"${FormRunnerAllowedExternalUrls.AllowedExternalUrlsPropertyName}.acme.claim",
          typeQName        = XMLConstants.XS_STRING_QNAME,
          stringValue      = "http://127.0.0.1:9999",
          fromBootProvider = true
        ),
        PropertyParams(
          namespaces       = Map.empty,
          name             = s"${FormRunnerAllowedExternalUrls.AllowPrivateIpsPropertyName}.acme.claim",
          typeQName        = XMLConstants.XS_BOOLEAN_QNAME,
          stringValue      = "true",
          fromBootProvider = true
        )
      ))

      val bootPolicy = FormRunnerAllowedExternalUrls.allowedExternalUrls("acme", "claim", None, bootPs)
      assert(bootPolicy.allowPrivateIps)
      assert(bootPolicy.isExternalUrlAllowed(URI.create("http://127.0.0.1:9999/orders")))
    }
  }

  describe("End-to-end external HTTP service restrictions, SSRF IP clamping, and redirect validation") {

    it("must enforce external URL allowlist, block non-boot loopback/private IPs, block redirect SSRF, and block binary/multipart anyURI exfiltration") {
      withEmbeddedRedirectServer { (baseUrl, hitPaths) =>
        val (processorService, docOpt, _) =
          runFormRunner("tests", "restricted-external-services", "new")

        assert(docOpt.isDefined)
        val doc = docOpt.get

        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService, doc) {
            val formData = topLevelInstance("fr-form-model", "fr-form-instance").get.rootElement

            // 1. Author-injected `xxf:allowed-external-urls="*"` and `xxf:allow-private-ips="true"` were stripped
            assert(doc.staticState.topLevelPart.allowedExternalUrls.rules.isEmpty)
            assert(! doc.staticState.topLevelPart.allowedExternalUrls.allowPrivateIps)

            // 2. Internal custom service still works out of the box
            sendThrowOnError(
              "dynamic-external-submission",
              List(
                PropertyValue("method", Some("post"),                           tunnel = false),
                PropertyValue("uri",    Some("/fr/service/custom/orbeon/echo"), tunnel = false)
              )
            )
            assert((formData / "section-1" / "result").stringValue == "done")

            // 3. External URLs (public and loopback) are blocked by default with 403 resource-error
            hitPaths.clear()
            for (blockedUri <- List("https://api.example.com/v1/data", s"$baseUrl/allowed/ok", "http://169.254.169.254/latest/meta-data/")) {
              val res = Try(
                sendThrowOnError(
                  "dynamic-external-submission",
                  List(
                    PropertyValue("method", Some("get"),        tunnel = false),
                    PropertyValue("uri",    Some(blockedUri),   tunnel = false)
                  )
                )
              )
              assert(res.isFailure, s"Expected `$blockedUri` to be blocked")
              assert((formData / "section-1" / "result").stringValue == "error")
              assert((formData / "section-1" / "error-type").stringValue == "resource-error")
              assert((formData / "section-1" / "error-status").stringValue == "403")
            }
            assert(hitPaths.isEmpty)

            // 4. Cached submission is also blocked before cache lookup
            val cachedBlocked = Try(
              sendThrowOnError(
                "cached-external-submission",
                List(PropertyValue("uri", Some(s"$baseUrl/allowed/xml"), tunnel = false))
              )
            )
            assert(cachedBlocked.isFailure)
            assert((formData / "section-1" / "error-status").stringValue == "403")
            assert(hitPaths.isEmpty)

            // 5. Binary `application/octet-stream` and `multipart/form-data` `xs:anyURI` exfiltration via `echo:` are blocked
            for (exfilUri <- List("oxf:/config/properties-form-runner.xml", "file:///etc/hosts", s"$baseUrl/allowed/ok", "http://169.254.169.254/latest/meta-data/")) {
              setvalue(formData / "section-1" / "anyuri-source", exfilUri)
              val octetRes = Try(sendThrowOnError("octet-stream-echo-submission"))
              assert(octetRes.isFailure, s"Expected octet-stream exfiltration of `$exfilUri` to fail")
              assert((formData / "section-1" / "error-type").stringValue == "resource-error")
              assert((formData / "section-1" / "error-status").stringValue == "403")

              val mpRoot = topLevelInstance("fr-form-model", "multipart-payload").get.rootElement
              setvalue(mpRoot / "file", exfilUri)
              val mpRes = Try(sendThrowOnError("multipart-echo-submission"))
              assert(mpRes.isFailure, s"Expected multipart anyURI exfiltration of `$exfilUri` to fail")
              assert((formData / "section-1" / "error-type").stringValue == "resource-error")
              assert((formData / "section-1" / "error-status").stringValue == "403")
            }
            assert(hitPaths.isEmpty)

            // 6. When `allowPrivateIps = false` (simulating non-boot / Configuration UI `*`), loopback server is STILL blocked
            val defaultInternal = doc.staticState.topLevelPart.allowedInternalPaths
            InternalServiceRestrictionContext.withRestrictedPolicy(
              allowedInternalPaths = defaultInternal,
              allowedExternalUrls  = AllowedExternalUrls.parse("*", allowPrivateIps = false)
            ) {
              val loopbackBlocked = Try(
                sendThrowOnError(
                  "dynamic-external-submission",
                  List(
                    PropertyValue("method", Some("get"),                    tunnel = false),
                    PropertyValue("uri",    Some(s"$baseUrl/allowed/ok"),   tunnel = false)
                  )
                )
              )
              assert(loopbackBlocked.isFailure)
              assert((formData / "section-1" / "error-type").stringValue == "resource-error")
              assert((formData / "section-1" / "error-status").stringValue == "403")
              assert(hitPaths.isEmpty)
            }

            // 7. With boot `allowPrivateIps = true` and prefix `$baseUrl/allowed`:
            //    - `$baseUrl/allowed/ok` succeeds
            //    - `$baseUrl/allowed/redirect-allowed` (302 -> `$baseUrl/allowed/ok`) succeeds
            //    - `$baseUrl/forbidden/secret` is blocked upfront
            //    - `$baseUrl/allowed/redirect-forbidden` (302 -> `$baseUrl/forbidden/secret`) is blocked BEFORE following the redirect!
            //    - `$baseUrl/allowed/redirect-imds` (302 -> `http://169.254.169.254/latest/meta-data/`) is blocked BEFORE following the redirect!
            val scopedBootExternal = AllowedExternalUrls.parse(s"$baseUrl/allowed", allowPrivateIps = true)
            InternalServiceRestrictionContext.withRestrictedPolicy(
              allowedInternalPaths = AllowedInternalPaths.DenyAll,
              allowedExternalUrls  = scopedBootExternal
            ) {
              hitPaths.clear()
              sendThrowOnError(
                "dynamic-external-submission",
                List(
                  PropertyValue("method", Some("get"),                  tunnel = false),
                  PropertyValue("uri",    Some(s"$baseUrl/allowed/ok"), tunnel = false)
                )
              )
              assert((formData / "section-1" / "result").stringValue == "done")
              assert(topLevelInstance("fr-form-model", "response-payload").get.rootElement.stringValue == "allowed-payload")
              assert(hitPaths.toArray.toList == List("/allowed/ok"))

              // Allowed -> Allowed 302 redirect succeeds
              hitPaths.clear()
              sendThrowOnError(
                "dynamic-external-submission",
                List(
                  PropertyValue("method", Some("get"),                                tunnel = false),
                  PropertyValue("uri",    Some(s"$baseUrl/allowed/redirect-allowed"), tunnel = false)
                )
              )
              assert((formData / "section-1" / "result").stringValue == "done")
              assert(hitPaths.toArray.toList == List("/allowed/redirect-allowed", "/allowed/ok"))

              // Allowed -> Disallowed path 302 redirect is blocked BEFORE `/forbidden/secret` is requested
              hitPaths.clear()
              val redirectForbiddenRes = Try(
                sendThrowOnError(
                  "dynamic-external-submission",
                  List(
                    PropertyValue("method", Some("get"),                                  tunnel = false),
                    PropertyValue("uri",    Some(s"$baseUrl/allowed/redirect-forbidden"), tunnel = false)
                  )
                )
              )
              assert(redirectForbiddenRes.isFailure)
              assert((formData / "section-1" / "result").stringValue == "error")
              assert((formData / "section-1" / "error-type").stringValue == "resource-error")
              assert((formData / "section-1" / "error-status").stringValue == "403")
              assert(hitPaths.toArray.toList == List("/allowed/redirect-forbidden"))

              // Allowed -> Cloud IMDS 302 redirect is blocked BEFORE connecting to 169.254.169.254
              hitPaths.clear()
              val redirectImdsRes = Try(
                sendThrowOnError(
                  "dynamic-external-submission",
                  List(
                    PropertyValue("method", Some("get"),                             tunnel = false),
                    PropertyValue("uri",    Some(s"$baseUrl/allowed/redirect-imds"), tunnel = false)
                  )
                )
              )
              assert(redirectImdsRes.isFailure)
              assert((formData / "section-1" / "error-type").stringValue == "resource-error")
              assert((formData / "section-1" / "error-status").stringValue == "403")
              assert(hitPaths.toArray.toList == List("/allowed/redirect-imds"))
            }
          }
        }
      }
    }
  }

  private object Private {

    def withEmbeddedRedirectServer[T](body: (String, ConcurrentLinkedQueue[String]) => T): T = {
      val hitPaths = new ConcurrentLinkedQueue[String]()
      val server   = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)
      val port     = server.getAddress.getPort
      val baseUrl  = s"http://127.0.0.1:$port"

      server.createContext("/", (exchange: HttpExchange) => {
        val drain = exchange.getRequestBody
        while (drain.read() != -1) ()
        drain.close()

        val path = exchange.getRequestURI.getPath
        hitPaths.add(path)

        path match {
          case "/allowed/ok" =>
            val bytes = "allowed-payload".getBytes(CharsetNames.Utf8)
            exchange.getResponseHeaders.add("Content-Type", "text/plain; charset=utf-8")
            exchange.sendResponseHeaders(200, bytes.length.toLong)
            val os = exchange.getResponseBody
            os.write(bytes)
            os.close()

          case "/allowed/xml" =>
            val bytes = "<ok/>".getBytes(CharsetNames.Utf8)
            exchange.getResponseHeaders.add("Content-Type", "application/xml; charset=utf-8")
            exchange.sendResponseHeaders(200, bytes.length.toLong)
            val os = exchange.getResponseBody
            os.write(bytes)
            os.close()

          case "/allowed/redirect-allowed" =>
            exchange.getResponseHeaders.add("Location", s"$baseUrl/allowed/ok")
            exchange.sendResponseHeaders(302, -1L)
            exchange.close()

          case "/allowed/redirect-forbidden" =>
            exchange.getResponseHeaders.add("Location", s"$baseUrl/forbidden/secret")
            exchange.sendResponseHeaders(302, -1L)
            exchange.close()

          case "/allowed/redirect-imds" =>
            exchange.getResponseHeaders.add("Location", "http://169.254.169.254/latest/meta-data/")
            exchange.sendResponseHeaders(302, -1L)
            exchange.close()

          case _ =>
            val bytes = "forbidden-payload".getBytes(CharsetNames.Utf8)
            exchange.getResponseHeaders.add("Content-Type", "text/plain; charset=utf-8")
            exchange.sendResponseHeaders(200, bytes.length.toLong)
            val os = exchange.getResponseBody
            os.write(bytes)
            os.close()
        }
      })

      server.start()
      try body(baseUrl, hitPaths)
      finally server.stop(0)
    }
  }
}
