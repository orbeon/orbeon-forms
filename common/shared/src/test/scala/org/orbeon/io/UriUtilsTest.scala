package org.orbeon.io

import org.scalatest.funspec.AnyFunSpec

import java.net.URI


class UriUtilsTest extends AnyFunSpec {

  describe("removeUserInfo") {

    val Expected = List(
      "https://example.org/api/search?q=Tom%26Jerry"                       -> "https://example.org/api/search?q=Tom%26Jerry",
      "https://example.org/api/search?q=a%3Db%2Bc%25d%20e%C3%BC"           -> "https://example.org/api/search?q=a%3Db%2Bc%25d%20e%C3%BC",
      "https://example.org/a%2Fb/c?q=Tom%26Jerry#sec%231"                  -> "https://example.org/a%2Fb/c?q=Tom%26Jerry#sec%231",
      "https://foo:bar@example.org/api/search?q=Tom%26Jerry"               -> "https://example.org/api/search?q=Tom%26Jerry",
      "https://user@example.org/a%2Fb/c?q=Tom%26Jerry#sec%231"             -> "https://example.org/a%2Fb/c?q=Tom%26Jerry#sec%231",
      "https://user%40domain:p%3Ass@example.org/api/search?q=Tom%26Jerry"  -> "https://example.org/api/search?q=Tom%26Jerry",
      "https://@example.org/api/search?q=Tom%26Jerry"                      -> "https://example.org/api/search?q=Tom%26Jerry",
      "http://foo:bar@localhost:8084/anything?q=Tom%26Jerry"               -> "http://localhost:8084/anything?q=Tom%26Jerry",
      "http://foo:bar@[::1]:8080/search?q=a%26b"                           -> "http://[::1]:8080/search?q=a%26b",
      "//foo:bar@example.org/search?q=a%26b"                               -> "//example.org/search?q=a%26b",
      "/api/search?q=Tom%26Jerry"                                          -> "/api/search?q=Tom%26Jerry",
      "https://foo:bar@example.org?q=Tom%26Jerry"                          -> "https://example.org?q=Tom%26Jerry",
      "https://foo:bar@example.org/path?#"                                 -> "https://example.org/path?#",
      "mailto:user@example.org"                                            -> "mailto:user@example.org",
    )

    Expected.foreach { case (input, expected) =>
      it(s"must preserve URI encoding and remove userInfo for `$input`") {
        assert(UriUtils.removeUserInfo(URI.create(input)).toString == expected)
      }
    }
  }
}
