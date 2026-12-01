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
import org.orbeon.oxf.http.{HttpMethod, StatusCode}
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, TestHttpClient}
import org.scalatest.funspec.AnyFunSpecLike


class StatusPageTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike {

  private def get(url: String): (Int, String) = {
    val (_, response, _, _) =
      TestHttpClient.connect(
        url     = url,
        method  = HttpMethod.GET,
        headers = Map.empty,
        content = None
      )
    val body = new String(BufferedContent(response.content)(IOUtils.toByteArray).body, CharsetNames.Utf8)
    (response.statusCode, body)
  }

  private val H1Regex = "<h1\\b".r

  describe("HTTP status pages (#2270)") {

    val standaloneCases = List(
      ("/not-found",                  StatusCode.NotFound,  "404", "Page Not Found"),
      ("/does-not-exist",             StatusCode.NotFound,  "404", "Page Not Found"),
      ("/fr/does-not-exist",          StatusCode.NotFound,  "404", "Page Not Found"),
      ("/fr/service/does-not-exist",  StatusCode.NotFound,  "404", "Page Not Found"),
      ("/unauthorized",               StatusCode.Forbidden, "403", "Unauthorized")
    )

    for ((path, expectedStatus, expectedCode, expectedTitle) <- standaloneCases) {
      it(s"must return $expectedStatus with a single styled heading for `$path`") {
        val (status, body) = get(path)

        assert(status == expectedStatus)
        assert(H1Regex.findAllMatchIn(body).size == 1)
        assert(body.contains(expectedTitle))
        assert(body.contains(s">$expectedCode<"))
        assert(body.contains("/config/theme/status-page.css"))
        assert(! body.contains("navbar-inverse"))
        assert(! body.contains("/config/theme/examples.css"))
      }
    }

    val embeddableCases = List(
      ("/not-found?orbeon-embeddable=true",          StatusCode.NotFound,  "404", "Page Not Found"),
      ("/fr/does-not-exist?orbeon-embeddable=true",  StatusCode.NotFound,  "404", "Page Not Found"),
      ("/unauthorized?orbeon-embeddable=true",       StatusCode.Forbidden, "403", "Unauthorized")
    )

    for ((path, expectedStatus, expectedCode, expectedTitle) <- embeddableCases) {
      it(s"must return $expectedStatus embeddable fragment with a single heading for `$path`") {
        val (status, body) = get(path)

        assert(status == expectedStatus)
        assert(! body.toLowerCase.contains("<!doctype"))
        assert(body.contains("orbeon-portlet-body"))
        assert(H1Regex.findAllMatchIn(body).size == 1)
        assert(body.contains(expectedTitle))
        assert(body.contains(s">$expectedCode<"))
        assert(body.contains("/config/theme/status-page.css"))
        assert(! body.contains("navbar-inverse"))
        assert(! body.contains("/config/theme/examples.css"))
      }
    }
  }
}
