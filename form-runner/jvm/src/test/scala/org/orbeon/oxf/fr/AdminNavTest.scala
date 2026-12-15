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

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.orbeon.io.IOUtils
import org.orbeon.oxf.externalcontext.{Credentials, SimpleRole, UserAndGroup}
import org.orbeon.oxf.http.HttpMethod.GET
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport, TestHttpClient}
import org.orbeon.oxf.xml.XMLConstants.{XS_BOOLEAN_QNAME, XS_STRING_QNAME}
import org.scalatest.funspec.AnyFunSpecLike

import java.io.InputStreamReader
import java.nio.charset.StandardCharsets


class AdminNavTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  private val AnalystCreds =
    Credentials(UserAndGroup("dana", Some("analysts")), List(SimpleRole("acme-analyst")), Nil)

  private val AnalyticsRoleProperty =
    PropertyParams(Map.empty, "oxf.fr.analytics.roles.acme.*", XS_STRING_QNAME, "acme-analyst")

  private def fetchAdminNavOpt(
    url        : String,
    credentials: Option[Credentials],
    properties : PropertyParams*
  ): Option[Element] = {
    val (_, resp, _, _) =
      TestHttpClient.connect(
        url         = url,
        method      = GET,
        headers     = Map.empty,
        content     = None,
        credentials = credentials,
        attributes  = if (properties.nonEmpty) propertiesOverride(properties*) else Map.empty
      )
    val html =
      try {
        assert(resp.statusCode == 200)
        IOUtils.useAndClose(resp.content.stream) { is =>
          IOUtils.readStreamAsStringAndClose(new InputStreamReader(is, StandardCharsets.UTF_8))
        }
      } finally {
        resp.disconnect()
      }
    Option(Jsoup.parse(html).selectFirst(".fr-admin-nav"))
  }

  private def fetchAdminNav(
    url        : String,
    credentials: Option[Credentials],
    properties : PropertyParams*
  ): Element = {
    val adminNavOpt = fetchAdminNavOpt(url, credentials, properties*)
    assert(adminNavOpt.isDefined)
    adminNavOpt.get
  }

  describe("Navbar Admin menu across Form Runner pages") {

    it("must show on Published Forms, Summary, and Detail when authorized, and hide when unauthorized or disabled") {
      val pages = List(
        "/fr/forms",
        "/fr/tests/wizard/summary",
        "/fr/tests/wizard/new"
      )

      for (url <- pages) {
        // Unauthorized user: Admin menu is present in DOM but disabled
        val unauthNav = fetchAdminNav(url, credentials = None, AnalyticsRoleProperty)
        assert(unauthNav.hasClass("xforms-disabled"), s"Expected .fr-admin-nav to be disabled for unauthorized user on $url")

        // Authorized user (analytics role): Admin menu is visible on all pages
        val authNav = fetchAdminNav(url, credentials = Some(AnalystCreds), AnalyticsRoleProperty)
        assert(! authNav.hasClass("xforms-disabled"), s"Expected .fr-admin-nav to be enabled for authorized user on $url")

        // None of these non-admin pages should mark any Admin menu item as current
        assert(authNav.selectFirst("a[aria-current=\"page\"]") == null, s"Expected no aria-current=page item on $url")
        if (url == "/fr/forms") {
          val adminLink = authNav.selectFirst("li.dropdown-item a[href*=\"/fr/admin\"]")
          assert(adminLink.attr("aria-current") == "false")
        }

        // Analytics-only role exposes Forms Analytics and hides admin-only items
        val analyticsLink = authNav.selectFirst("li.dropdown-item a[href*=\"/fr/analytics\"]")
        assert(analyticsLink != null)
        assert(! analyticsLink.parent().hasClass("xforms-hidden"))
        assert(authNav.selectFirst("li.dropdown-item a[href*=\"/fr/admin\"]").parent().hasClass("xforms-hidden"))
        assert(authNav.selectFirst("li.dropdown-item a[href*=\"/fr/orbeon/configuration/new\"]").parent().hasClass("xforms-hidden"))
        assert(authNav.selectFirst("li.dropdown-item a[href*=\"/fr/console\"]").parent().hasClass("xforms-hidden"))

        // Explicitly disabling the navbar admin menu hides it even for authorized users
        val disabledNav = fetchAdminNav(
          url,
          credentials = Some(AnalystCreds),
          AnalyticsRoleProperty,
          PropertyParams(Map.empty, "oxf.fr.navbar.admin-menu.enable", XS_BOOLEAN_QNAME, "false")
        )
        assert(disabledNav.hasClass("xforms-disabled"), s"Expected .fr-admin-nav to be disabled when property is false on $url")
      }
    }

    it("must always omit Admin menu on Theme Preview even when authorized") {
      val configCreds =
        Credentials(UserAndGroup("alice", None), List(SimpleRole("config-admin")), Nil)

      DynamicTestPropertyProvider.withOverrides(
        FormBuilderPermissionsOps.ConfigurationRolesPropertyName -> ("string", "config-admin")
      ) {
        val configNav = fetchAdminNav("/fr/orbeon/configuration/new", credentials = Some(configCreds))
        assert(! configNav.hasClass("xforms-disabled"))

        assert(fetchAdminNavOpt("/fr/orbeon/theme-preview/new", credentials = Some(configCreds)).isEmpty)
      }
    }
  }
}
