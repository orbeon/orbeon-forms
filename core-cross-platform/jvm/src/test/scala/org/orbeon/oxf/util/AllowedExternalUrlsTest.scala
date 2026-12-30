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
package org.orbeon.oxf.util

import org.scalatest.funspec.AnyFunSpecLike

import java.net.URI


class AllowedExternalUrlsTest extends AnyFunSpecLike {

  private val ServicePrefix = "http://localhost:8080/orbeon"

  private def findInternalUrl(uri: URI, prefix: String): Option[String] = {
    val s = uri.toString
    if (s.startsWith(prefix)) {
      val rest = s.substring(prefix.length)
      Some(if (rest.startsWith("/")) rest else "/" + rest)
    } else {
      None
    }
  }

  private val DefaultInternalPolicy: AllowedInternalPaths =
    AllowedInternalPaths.parse("/fr/service/custom/** -/fr/service/custom/orbeon/builder/** -/fr/service/custom/*/crud/**")

  describe("AllowedExternalUrls parsing and URL matching") {

    it("must deny all external URLs by default while delegating internal servicePrefix URLs to AllowedInternalPaths") {
      val policy = AllowedExternalUrls.DenyAll
      assert(! policy.isExternalUrlAllowed(URI.create("https://api.example.com/v1/users")))
      assert(! policy.isUrlAllowed(URI.create("https://api.example.com/v1/users"), ServicePrefix, findInternalUrl, DefaultInternalPolicy))
      assert(policy.isUrlAllowed(URI.create("http://localhost:8080/orbeon/fr/service/custom/orbeon/echo"), ServicePrefix, findInternalUrl, DefaultInternalPolicy))
      assert(! policy.isUrlAllowed(URI.create("http://localhost:8080/orbeon/fr/service/s3/crud/a/b/data/1/f"), ServicePrefix, findInternalUrl, DefaultInternalPolicy))
      assert(! policy.isUrlAllowed(URI.create("http://127.0.0.1:8080/orbeon/fr/service/custom/orbeon/echo"), ServicePrefix, findInternalUrl, DefaultInternalPolicy))
    }

    it("must match URL prefixes with exact scheme, host, port, and path-segment boundaries") {
      val policy = AllowedExternalUrls.parse("https://api.example.com/v1/ https://custom.example.org:8443/api")

      assert(policy.isExternalUrlAllowed(URI.create("https://api.example.com/v1")))
      assert(policy.isExternalUrlAllowed(URI.create("https://api.example.com/v1/")))
      assert(policy.isExternalUrlAllowed(URI.create("https://API.EXAMPLE.COM:443/v1/customers?page=2")))
      assert(! policy.isExternalUrlAllowed(URI.create("http://api.example.com/v1/customers")))
      assert(! policy.isExternalUrlAllowed(URI.create("https://api.example.com:8443/v1/customers")))
      assert(! policy.isExternalUrlAllowed(URI.create("https://api.example.com/v10/customers")))
      assert(! policy.isExternalUrlAllowed(URI.create("https://api.example.com/v2/customers")))

      assert(policy.isExternalUrlAllowed(URI.create("https://custom.example.org:8443/api/items")))
      assert(! policy.isExternalUrlAllowed(URI.create("https://custom.example.org/api/items")))
    }

    it("must support *, scheme wildcards, subdomain wildcards, port wildcards, path globs, and - exclusions") {
      val policy = AllowedExternalUrls.parse(
        "https://*.example.com -https://admin.example.com https://partner.org:*/v1/*/orders"
      )

      assert(policy.isExternalUrlAllowed(URI.create("https://api.example.com/foo")))
      assert(policy.isExternalUrlAllowed(URI.create("https://eu.api.example.com/bar")))
      assert(! policy.isExternalUrlAllowed(URI.create("https://example.com/foo")))
      assert(! policy.isExternalUrlAllowed(URI.create("https://badexample.com/foo")))
      assert(! policy.isExternalUrlAllowed(URI.create("https://admin.example.com/foo")))

      assert(policy.isExternalUrlAllowed(URI.create("https://partner.org:9443/v1/acme/orders")))
      assert(policy.isExternalUrlAllowed(URI.create("https://partner.org/v1/acme/orders")))
      assert(! policy.isExternalUrlAllowed(URI.create("https://partner.org/v1/acme/invoices")))

      val httpsOnly = AllowedExternalUrls.parse("https://*")
      assert(httpsOnly.isExternalUrlAllowed(URI.create("https://any.public.org:8443/anything")))
      assert(! httpsOnly.isExternalUrlAllowed(URI.create("http://any.public.org/anything")))
      // Non-public hosts remain blocked even under `https://*` or `*` when `allowPrivateIps = false`
      assert(! httpsOnly.isExternalUrlAllowed(URI.create("https://127.0.0.1/anything")))
      assert(! AllowedExternalUrls.parse("*").isExternalUrlAllowed(URI.create("http://169.254.169.254/latest/meta-data/")))
      assert(! AllowedExternalUrls.parse("*").isExternalUrlAllowed(URI.create("http://localhost:9200/_all")))

      // `allowPrivateIps = true` permits private/loopback targets that also match the URL allowlist
      val bootWithPrivate = AllowedExternalUrls.parse("http://localhost:8084 http://127.0.0.1:*", allowPrivateIps = true)
      assert(bootWithPrivate.isExternalUrlAllowed(URI.create("http://localhost:8084/headers")))
      assert(bootWithPrivate.isExternalUrlAllowed(URI.create("http://127.0.0.1:54321/test")))
      assert(! bootWithPrivate.isExternalUrlAllowed(URI.create("http://169.254.169.254/latest/meta-data/")))
    }

    it("must reject path traversal, encoded slashes, backslashes, and authority confusion attacks") {
      val policy = AllowedExternalUrls.parse("https://api.example.com/v1")

      assert(! policy.isExternalUrlAllowed(URI.create("https://api.example.com/v1/../admin")))
      assert(! policy.isExternalUrlAllowed(URI.create("https://api.example.com/v1/%2e%2e/admin")))
      assert(! policy.isExternalUrlAllowed(URI.create("https://api.example.com/v1%2f..%2fadmin")))
      assert(! policy.isExternalUrlAllowed(URI.create("https://evil.com%40api.example.com/v1")))
      assert(! policy.isExternalUrlAllowed(URI.create("oxf:/config/properties-local.xml")))
      assert(! policy.isExternalUrlAllowed(URI.create("file:///etc/passwd")))
    }

    it("must validate configuration property tokens strictly") {
      assert(AllowedExternalUrls.isValidPropertyValue(""))
      assert(AllowedExternalUrls.isValidPropertyValue("*"))
      assert(AllowedExternalUrls.isValidPropertyValue("https://*, -http://*"))
      assert(AllowedExternalUrls.isValidPropertyValue("https://api.example.com/v1 https://*.example.org:8443/api/**"))
      assert(! AllowedExternalUrls.isValidPropertyValue("ftp://files.example.com"))
      assert(! AllowedExternalUrls.isValidPropertyValue("/fr/service/custom/foo"))
      assert(! AllowedExternalUrls.isValidPropertyValue("https://user:pass@api.example.com/v1"))
      assert(! AllowedExternalUrls.isValidPropertyValue("https://api.example.com/v1/../v2"))
      assert(! AllowedExternalUrls.isValidPropertyValue("https://api.example.com/v1#frag"))
    }
  }

  describe("AllowedExternalUrls design-time AVT validation") {

    it("must validate static URLs and static prefixes of AVTs while allowing dynamic leading expressions") {
      val externalPolicy = AllowedExternalUrls.parse("https://api.example.com/v1 https://rickandmortyapi.com/api/character")

      def check(avt: String, allowEcho: Boolean = true): Boolean =
        AllowedExternalUrls.isResourceAvtAllowedForAuthoring(
          rawAvt               = avt,
          allowedInternalPaths = DefaultInternalPolicy,
          allowedExternalUrls  = externalPolicy,
          allowEchoScheme      = allowEcho,
          servicePrefixOpt     = Some(ServicePrefix)
        )

      // Internal custom services (static and AVT)
      assert(check("/fr/service/custom/orbeon/echo"))
      assert(check("/fr/service/custom/orbeon/controls/countries?country-name={$fr-search-value}"))
      assert(check("/fr/service/custom/{$app}/lookup"))
      assert(! check("/fr/service/s3/crud/{$app}/{$form}/data/{$id}/att.bin"))
      assert(! check("/fr/service/persistence/search/acme/customers"))

      // Echo scheme
      assert(check("echo:", allowEcho = true))
      assert(! check("echo:", allowEcho = false))

      // External static & AVT URLs
      assert(check("https://api.example.com/v1/users/{$user-id}"))
      assert(check("https://rickandmortyapi.com/api/character?name={$fr-search-value}&page={$fr-search-page}", allowEcho = false))
      assert(! check("https://api.example.com/v2/users/{$user-id}"))
      assert(! check("https://evil.example.com/users/{$user-id}"))
      assert(! check("http://127.0.0.1:8080/api/{$id}"))
      assert(! check("http://169.254.169.254/latest/{$path}"))
      assert(! check("oxf:/config/{$file}"))

      // Fully dynamic AVT starting with `{`
      assert(check("{$dynamic-service-url}/items"))
    }
  }
}
