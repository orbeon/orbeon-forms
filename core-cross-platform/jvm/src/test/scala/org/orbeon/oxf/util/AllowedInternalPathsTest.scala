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


class AllowedInternalPathsTest extends AnyFunSpecLike {

  private val ServicePrefix = "http://localhost:8080/orbeon/"

  private def findInternalUrl(normalizedUrl: URI, servicePrefix: String): Option[String] = {
    val s = normalizedUrl.toString
    if (s.startsWith(servicePrefix))
      Some("/" + s.substring(servicePrefix.length).stripPrefix("/"))
    else
      None
  }

  describe("AllowedInternalPaths parser and rules") {

    it("must deny everything when empty (`DenyAll`)") {
      assert(! AllowedInternalPaths.DenyAll.isPathAllowed("/fr/service/custom/orbeon/echo"))
      assert(! AllowedInternalPaths.DenyAll.isPathAllowed("/"))
    }

    it("must allow all valid normalized paths with `*` or `/**`") {
      for (spec <- List("*", "/**", "+*", "+/**")) {
        val ap = AllowedInternalPaths.parse(spec)
        assert(ap.isPathAllowed("/fr/service/custom/orbeon/echo"))
        assert(ap.isPathAllowed("/fr/service/s3/crud/a/b/data/1/f"))
        assert(ap.isPathAllowed("/"))
      }
    }

    it("must match single-segment `*` and multi-segment `**` globs accurately") {
      val ap = AllowedInternalPaths.parse(
        """/fr/service/custom/**
          |-/fr/service/custom/orbeon/builder/**
          |-/fr/service/custom/*/crud/**
          |+/fr/service/persistence/search/acme/*""".stripMargin
      )

      // Allowed custom services
      assert(ap.isPathAllowed("/fr/service/custom/orbeon/echo"))
      assert(ap.isPathAllowed("/fr/service/custom/orbeon/controls/countries?all=true"))
      assert(ap.isPathAllowed("/fr/service/custom/orbeon/database"))
      assert(ap.isPathAllowed("/fr/service/custom/acme/my-form/lookup#frag"))
      assert(ap.isPathAllowed("/fr/service/custom"))
      assert(ap.isPathAllowed("/fr/service/custom/"))

      // Denied custom subtrees
      assert(! ap.isPathAllowed("/fr/service/custom/orbeon/builder/toolbox"))
      assert(! ap.isPathAllowed("/fr/service/custom/orbeon/builder"))
      assert(! ap.isPathAllowed("/fr/service/custom/orbeon/builder/"))
      assert(! ap.isPathAllowed("/fr/service/custom/acme/crud/a/b/data/1/data.xml"))
      assert(! ap.isPathAllowed("/fr/service/custom/acme/crud"))
      assert(! ap.isPathAllowed("/fr/service/custom/acme/crud/"))

      // Single-segment wildcard for search
      assert(ap.isPathAllowed("/fr/service/persistence/search/acme/customers"))
      assert(! ap.isPathAllowed("/fr/service/persistence/search/acme/"))
      assert(! ap.isPathAllowed("/fr/service/persistence/search/acme/customers/extra"))
      assert(! ap.isPathAllowed("/fr/service/persistence/search/other/customers"))

      // Other internal services denied by default
      assert(! ap.isPathAllowed("/fr/service/s3/crud/a/b/data/1/att.bin"))
      assert(! ap.isPathAllowed("/fr/service/postgresql/crud/a/b/data/1/data.xml"))
      assert(! ap.isPathAllowed("/fr/service/persistence/crud/a/b/data/1/data.xml"))
      assert(! ap.isPathAllowed("/fr/service/publish"))
      assert(! ap.isPathAllowed("/fr/mcp/builder"))
    }

    it("must evaluate ordered last-match-wins updates and `-*` resets") {
      val base = AllowedInternalPaths.parse(
        """/fr/service/custom/**
          |-/fr/service/custom/orbeon/builder/**""".stripMargin
      )

      // Tighten then selectively re-allow
      val tightened = base.update("-/fr/service/custom/** +/fr/service/custom/orbeon/zip-states")
      assert(tightened.isPathAllowed("/fr/service/custom/orbeon/zip-states"))
      assert(! tightened.isPathAllowed("/fr/service/custom/orbeon/echo"))

      // Reset with -* then allow only search
      val reset = base.update("-* +/fr/service/persistence/search/acme/customers")
      assert(reset.isPathAllowed("/fr/service/persistence/search/acme/customers"))
      assert(! reset.isPathAllowed("/fr/service/custom/orbeon/echo"))

      // Roundtrip via toSpecString
      val roundtripped = AllowedInternalPaths.parse(tightened.toSpecString)
      assert(roundtripped.isPathAllowed("/fr/service/custom/orbeon/zip-states"))
      assert(! roundtripped.isPathAllowed("/fr/service/custom/orbeon/echo"))
      assert(! AllowedInternalPaths.parse(AllowedInternalPaths.DenyAll.toSpecString).isPathAllowed("/fr/service/custom/orbeon/echo"))
    }

    it("must reject path traversal, encoded slashes, backslashes, repeated slashes, and control characters") {
      val allowAll = AllowedInternalPaths.AllowAll
      val disallowedPaths = List(
        "/fr/service/custom/../s3/crud/a/b/data/1/f",
        "/fr/service/custom/./echo",
        "/fr/service/custom/%2e%2e/s3/crud/a/b/data/1/f",
        "/fr/service/custom/%2E%2E/s3/crud/a/b/data/1/f",
        "/fr/service/custom/..%2fs3/crud/a/b/data/1/f",
        "/fr/service/custom/foo%2fbar",
        "/fr/service/custom/foo%2Fbar",
        "/fr/service/custom/foo\\bar",
        "/fr/service/custom/foo%5cbar",
        "/fr/service/custom/foo%5Cbar",
        "/fr/service/custom//echo",
        "/fr/service/custom/foo%00bar",
        "/fr/service/custom/foo%2",
        "/fr/service/custom/foo%ZZbar",
        "/fr/service/custom/foo\nbar",
        "relative/path",
        ""
      )

      for (path <- disallowedPaths)
        assert(! allowAll.isPathAllowed(path), s"Expected `$path` to be rejected")
    }

    it("must ignore invalid pattern tokens without failing open") {
      val ap = AllowedInternalPaths.parse("relative/path /foo/../bar /foo//bar /foo*bar /ok/path")
      assert(ap.isPathAllowed("/ok/path"))
      assert(! ap.isPathAllowed("/foo/bar"))
    }
  }

  describe("AllowedInternalPaths URL and scheme checks") {

    val policy = AllowedInternalPaths.parse("/fr/service/custom/** -/fr/service/custom/orbeon/builder/**")

    it("must allow external http/https URLs") {
      assert(policy.isUrlAllowed(URI.create("https://api.example.com/v1/items"), ServicePrefix, findInternalUrl))
      assert(policy.isUrlAllowed(URI.create("http://example.org/data"), ServicePrefix, findInternalUrl))
    }

    it("must block non-http/https URI schemes") {
      val blockedUris = List(
        "oxf:/config/properties-local.xml",
        "file:///tmp/secret.xml",
        "data:text/xml,%3Ca/%3E",
        "input:instance",
        "ftp://example.com/file.xml"
      )
      for (u <- blockedUris) {
        assert(! policy.isUrlAllowed(URI.create(u), ServicePrefix, findInternalUrl), s"Expected `$u` to be blocked")
        assert(! AllowedInternalPaths.AllowAll.isUrlAllowed(URI.create(u), ServicePrefix, findInternalUrl), s"Expected `$u` to be blocked even under AllowAll")
      }
    }

    it("must check internal URLs matching servicePrefix including traversal attempts") {
      assert(policy.isUrlAllowed(URI.create(s"${ServicePrefix}fr/service/custom/orbeon/echo"), ServicePrefix, findInternalUrl))
      assert(! policy.isUrlAllowed(URI.create(s"${ServicePrefix}fr/service/s3/crud/a/b/data/1/f"), ServicePrefix, findInternalUrl))
      assert(! policy.isUrlAllowed(URI.create(s"${ServicePrefix}fr/service/custom/../s3/crud/a/b/data/1/f"), ServicePrefix, findInternalUrl))
      assert(! policy.isUrlAllowed(URI.create(s"${ServicePrefix}fr/service/custom/%2e%2e/s3/crud/a/b/data/1/f"), ServicePrefix, findInternalUrl))
      assert(! policy.isUrlAllowed(URI.create(s"${ServicePrefix}fr/service/custom/orbeon/../orbeon/echo"), ServicePrefix, findInternalUrl))
    }
  }

  describe("AllowedInternalPaths custom header filtering") {

    it("must strip privileged Orbeon-* custom headers while keeping safe and non-Orbeon headers") {
      val input = Map(
        "Orbeon-Token"                   -> List("forged"),
        "Orbeon-Credentials"             -> List("""{"username":"admin"}"""),
        "orbeon-username"                -> List("admin"),
        "ORBEON-ROLES"                   -> List("orbeon-admin"),
        "Orbeon-Group"                   -> List("admins"),
        "Orbeon-Organization"            -> List("HQ"),
        "Orbeon-Datasource"              -> List("postgresql"),
        "Orbeon-Client"                  -> List("embedded"),
        "Orbeon-Remote-Address"          -> List("127.0.0.1"),
        "Orbeon-Form-Definition-Version" -> List("2"),
        "Accept"                         -> List("application/xml"),
        "X-Custom-Header"                -> List("hello")
      )

      val filtered = AllowedInternalPaths.filterInternalCustomHeaders(input)
      assert(filtered == Map(
        "Orbeon-Form-Definition-Version" -> List("2"),
        "Accept"                         -> List("application/xml"),
        "X-Custom-Header"                -> List("hello")
      ))
    }
  }
}
