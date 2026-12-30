/**
 *  Copyright (C) 2012 Orbeon, Inc.
 *
 *  This program is free software; you can redistribute it and/or modify it under the terms of the
 *  GNU Lesser General Public License as published by the Free Software Foundation; either version
 *  2.1 of the License, or (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 *  without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 *  See the GNU Lesser General Public License for more details.
 *
 *  The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
 *  package org.orbeon.oxf.util
 */
package org.orbeon.oxf.util

import org.orbeon.oxf.http.Headers.*
import org.scalatest.funspec.AnyFunSpec


class HeadersTest extends AnyFunSpec {

  describe("Capitalize headers") {

    val Expected = List(
      "Accept"       -> "aCcEpT",
      "Content-Type" -> "cOnTeNt-tYpE",
      "SOAPAction"   -> "sOaPaCtIoN",
      "TE"           -> "tE",
      "Content-MD5"  -> "cOnTeNt-Md5"
    )

    for ((capitalized, original) <- Expected)
      it(s"must capitalize to `$capitalized") {
        assert(capitalized == capitalizeCommonOrSplitHeader(original))
      }
  }

  describe("Filter and capitalize headers") {

    val arrays = List("Foo" -> Array("foo1", "foo2"), "Bar" -> Array("bar1", "bar2"))
    val lists  = List("Foo" -> List("foo1", "foo2"),  "Bar" -> List("bar1", "bar2"))

    it("must handle `Array` and `List`") {
      assert(lists.sameElements(proxyAndCapitalizeHeaders(arrays.view.map{ case (k, v) => k -> v.toSeq}, request = true) map { case (k, v) => k -> v.to(List)}))
      assert(lists == proxyAndCapitalizeHeaders(lists, request = true))
    }

    it("must filter request headers") {
      val toFilterInRequest =
        (RequestHeadersToRemove map (_ -> List("NOT!"))) ++
        List("Orbeon-Token" -> List("NOT!"), "ORBEON-TOKEN" -> List("NOT!"))
      assert(lists == proxyAndCapitalizeHeaders(lists ++ toFilterInRequest, request = true))
    }

    it("must filter response headers") {
      val toFilterInResponse = ResponseHeadersToRemove map (_ -> List("NOT!"))
      assert(lists == proxyAndCapitalizeHeaders(lists ++ toFilterInResponse, request = false))
    }
  }

  describe("Sanitize authentication headers for debug") {
    it("must sanitize sensitive headers and keep others") {

      val originalHeaders = List(
        "Authorization"       -> List("Bearer abc", "Basic def", "Digest ghi", "Custom jkl", "NoSchemeAuth"),
        "Cookie"              -> List("session=xyz"),
        "Set-Cookie"          -> List("id=123; HttpOnly"),
        "Proxy-Authorization" -> List("Basic def"),
        "Content-Type"        -> List("application/json"),
        "User-Agent"          -> List("test-client")
      )

      val sanitizedHeaders = List(
        "Authorization"       -> "Bearer ********,Basic ********,Digest ********,Custom ********,********",
        "Cookie"              -> "session=xyz",
        "Set-Cookie"          -> "id=123; HttpOnly",
        "Proxy-Authorization" -> "Basic ********",
        "Content-Type"        -> "application/json",
        "User-Agent"          -> "test-client"
      )


      assert(sanitizedHeaders == sanitizeHeadersForDebug(originalHeaders))
    }
  }
}
