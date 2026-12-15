/**
  * Copyright (C) 2026 Orbeon, Inc.
  *
  * This program is free software; you can redistribute it and/or modify it under the terms of the
  * GNU Lesser General Public License as published by the Free Software Foundation; either version
  *  2.1 of the License, or (at your option) any later version.
  *
  * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  * See the GNU Lesser General Public License for more details.
  *
  * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
  */
package org.orbeon.fr.e2e.security

import com.microsoft.playwright.Locator
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.RestSeedSupport.{SeedField, SeedSection}
import org.orbeon.fr.{FormRunnerPage, FormRunnerWindow, PlaywrightLocatorSupport, RestSeedSupport, SummaryPage, TestCredentials}
import org.orbeon.fr.e2e.E2eFunSpec

import scala.concurrent.duration.*


class PermissionsAndSingletonE2eTest extends E2eFunSpec {

  import Private.*

  describe("Form Runner data-capture permissions, hierarchical organizations, and singleton forms") {

    it("enforces anonymous, owner, clerk, and admin permissions across `/new`, `/view`, `/edit`, and `/summary`") {
      RestSeedSupport.publishFormDefinition(
        serverUrl         = resolvedOrbeonServerUrl,
        app               = "e2e-security",
        form              = "data-capture",
        titleEn           = "E2E Data Capture Permissions",
        sections          = TicketSections,
        permissionsXmlOpt = Some(DataCapturePermissionsXml)
      )

      // 1. Anonymous user: `/summary` -> 403; `/new` -> can create & save, and remains on `/new` (`!canUpdate`)
      withBrowserPage(credentialsOpt = None, label = "datacapture-anon") { anonPage =>
        val summaryRes = anonPage.navigate(resolvedOrbeonServerUrl + "/fr/e2e-security/data-capture/summary")
        assert(summaryRes.status() == 403, s"Expected 403 on `/summary` for anonymous user, got ${summaryRes.status()}")

        val (newRes, _) = navigateToXFormsPage(anonPage, "/fr/e2e-security/data-capture/new")
        assert(newRes.status() == 200)
        val frPage = new FormRunnerPage(FormRunnerWindow(anonPage))
        PlaywrightLocatorSupport.suppressBeforeUnload(anonPage)

        frPage.fillInput("ticket-title", "Anon Ticket 001")
        frPage.clickProcessButtonByClass("fr-save-final-button")

        eventually(200.millis, 10.seconds) {
          assert(anonPage.locator("body").innerText().contains("Document saved successfully!"))
        }
        assert(PlaywrightLocatorSupport.liveUrl(anonPage).contains("/fr/e2e-security/data-capture/new"))
      }

      var anonDocIdOpt: Option[String] = None

      // 2. Clerk user: sees anonymous record on `/summary`, opens it in `/view` (read-only), gets 403 on `/edit/<anonId>`,
      //    and can create + edit their own record via `<owner/>` permission (without delete rights).
      withBrowserPage(credentialsOpt = Some(TestCredentials.Clerk), label = "datacapture-clerk") { clerkPage =>
        val (sumRes, xfSum) = navigateToXFormsPage(clerkPage, "/fr/e2e-security/data-capture/summary")
        assert(sumRes.status() == 200)
        val summary = new SummaryPage(xfSum)

        eventually(200.millis, 10.seconds) {
          assert(summary.resultsText.contains("Anon Ticket 001"))
        }

        // Clicking the anonymous ticket row navigates to `/view/<docId>` because clerk only has `read` (not `update`)
        summary.clickRowContaining("Anon Ticket 001")

        val clerkViewUrl = PlaywrightLocatorSupport.waitForUrlContaining(clerkPage, "/fr/e2e-security/data-capture/view/")
        val anonDocId    = extractDocumentId(clerkViewUrl, "view")
        anonDocIdOpt     = Some(anonDocId)

        // Direct navigation to `/edit/<anonDocId>` by clerk must return 403
        val editAnonRes = clerkPage.navigate(resolvedOrbeonServerUrl + s"/fr/e2e-security/data-capture/edit/$anonDocId")
        assert(editAnonRes.status() == 403, s"Expected 403 when clerk tries `/edit/$anonDocId`, got ${editAnonRes.status()}")

        // Clerk creates their own record -> transitions `/new` -> `/edit/<clerkDocId>` via `<owner/>` `read update`
        val (clerkNewRes, _) = navigateToXFormsPage(clerkPage, "/fr/e2e-security/data-capture/new")
        assert(clerkNewRes.status() == 200)
        val frClerk = new FormRunnerPage(FormRunnerWindow(clerkPage))
        PlaywrightLocatorSupport.suppressBeforeUnload(clerkPage)

        frClerk.fillInput("ticket-title", "Clerk Own Ticket")
        frClerk.clickProcessButtonByClass("fr-save-final-button")

        PlaywrightLocatorSupport.waitForUrlContaining(clerkPage, "/fr/e2e-security/data-capture/edit/")

        frClerk.fillInput("ticket-title", "Clerk Own Ticket Updated")
        frClerk.clickProcessButtonByClass("fr-save-final-button")

        // On Summary, clerk does NOT have delete permission (`fr-delete-button` is absent or disabled even when selected)
        val (_, xfSum2) = navigateToXFormsPage(clerkPage, "/fr/e2e-security/data-capture/summary")
        val summary2    = new SummaryPage(xfSum2)
        selectSummaryRowContaining(summary2, "Clerk Own Ticket Updated")
        val deleteButtons = clerkPage.locator(".fr-buttons .fr-delete-button button:visible:not([disabled])")
        assert(deleteButtons.count() == 0, "Expected clerk to have no enabled Delete button on Summary")
      }

      // 3. Admin user: can edit AND delete the anonymous user's document
      val anonDocId = anonDocIdOpt.getOrElse(fail("Expected `anonDocId` to be captured"))
      withBrowserPage(credentialsOpt = Some(TestCredentials.Admin), label = "datacapture-admin") { adminPage =>
        val (editRes, _) = navigateToXFormsPage(adminPage, s"/fr/e2e-security/data-capture/edit/$anonDocId")
        assert(editRes.status() == 200)
        val frAdmin = new FormRunnerPage(FormRunnerWindow(adminPage))
        PlaywrightLocatorSupport.suppressBeforeUnload(adminPage)

        frAdmin.fillInput("ticket-title", "Anon Ticket Approved by Admin")
        frAdmin.clickProcessButtonByClass("fr-save-final-button")

        val (_, xfAdminSum) = navigateToXFormsPage(adminPage, "/fr/e2e-security/data-capture/summary")
        val adminSummary    = new SummaryPage(xfAdminSum)
        eventually(200.millis, 10.seconds) {
          assert(adminSummary.resultsText.contains("Anon Ticket Approved by Admin"))
        }

        selectSummaryRowContaining(adminSummary, "Anon Ticket Approved by Admin")
        adminPage.locator(".fr-buttons .fr-delete-button button").first().click()
        adminSummary.ajaxServer.waitForAllEventsProcessed()

        val confirmDialog = PlaywrightLocatorSupport.waitForVisible(adminPage.locator("dialog[id*='delete-confirmation-dialog'][open]"))
        confirmDialog.locator("button:has-text('Yes')").first().click()
        adminSummary.ajaxServer.waitForAllEventsProcessed()

        eventually(200.millis, 10.seconds) {
          assert(! adminSummary.resultsText.contains("Anon Ticket Approved by Admin"))
        }
      }
    }

    it("scopes `Organization Owner` visibility across sibling and parent branches of an organization hierarchy") {
      RestSeedSupport.publishFormDefinition(
        serverUrl         = resolvedOrbeonServerUrl,
        app               = "e2e-security",
        form              = "organizations",
        titleEn           = "E2E Hierarchical Organizations",
        sections          = TicketSections,
        permissionsXmlOpt = Some(OrganizationPermissionsXml)
      )

      val fcEmployee = TestCredentials(
        username      = "fc-employee",
        organizations = List(List("Orbeon World", "Orbeon California", "Orbeon Foster City"))
      )
      val scEmployee = TestCredentials(
        username      = "sc-employee",
        organizations = List(List("Orbeon World", "Orbeon California", "Orbeon San Carlos"))
      )
      val fcManager = TestCredentials(
        username          = "fc-manager",
        organizations     = List(List("Orbeon World", "Orbeon California", "Orbeon Foster City")),
        parametrizedRoles = List("Organization Owner" -> "Orbeon Foster City")
      )
      val caDirector = TestCredentials(
        username          = "ca-director",
        organizations     = List(List("Orbeon World", "Orbeon California")),
        parametrizedRoles = List("Organization Owner" -> "Orbeon California")
      )

      // Create one record in Foster City and one in San Carlos
      List(
        (fcEmployee, "Foster City Expense Report"),
        (scEmployee, "San Carlos Expense Report")
      ).foreach { case (creds, title) =>
        withFormReady(app = "e2e-security", form = "organizations", credentialsOpt = Some(creds)) { window =>
          val frPage = new FormRunnerPage(window)
          PlaywrightLocatorSupport.suppressBeforeUnload(frPage.page)
          frPage.fillInput("ticket-title", title)
          frPage.clickProcessButtonByClass("fr-save-final-button")
          PlaywrightLocatorSupport.waitForUrlContaining(frPage.page, "/fr/e2e-security/organizations/edit/")
        }
      }

      // Foster City manager sees Foster City record, NOT sibling San Carlos record
      withBrowserPage(credentialsOpt = Some(fcManager), label = "org-fc-manager") { page =>
        val (res, xfSum) = navigateToXFormsPage(page, "/fr/e2e-security/organizations/summary")
        assert(res.status() == 200)
        val summary = new SummaryPage(xfSum)
        eventually(200.millis, 10.seconds) {
          val text = summary.resultsText
          assert(text.contains("Foster City Expense Report"))
          assert(! text.contains("San Carlos Expense Report"))
        }
      }

      // Parent California director sees BOTH Foster City and San Carlos records
      withBrowserPage(credentialsOpt = Some(caDirector), label = "org-ca-director") { page =>
        val (res, xfSum) = navigateToXFormsPage(page, "/fr/e2e-security/organizations/summary")
        assert(res.status() == 200)
        val summary = new SummaryPage(xfSum)
        eventually(200.millis, 10.seconds) {
          val text = summary.resultsText
          assert(text.contains("Foster City Expense Report"))
          assert(text.contains("San Carlos Expense Report"))
        }
      }
    }

    it("enforces owner-scoped singleton behavior per user on `/new` and `/summary`") {
      RestSeedSupport.publishFormDefinition(
        serverUrl         = resolvedOrbeonServerUrl,
        app               = "e2e-security",
        form              = "singleton-profile",
        titleEn           = "E2E Owner Singleton Profile",
        sections          = TicketSections,
        singleton         = true,
        permissionsXmlOpt = Some(SingletonOwnerPermissionsXml)
      )

      val alice = TestCredentials(username = "alice")
      val bob   = TestCredentials(username = "bob")

      var aliceDocId = ""

      // 1. Alice creates her initial singleton record
      withBrowserPage(credentialsOpt = Some(alice), label = "singleton-alice") { alicePage =>
        val (newRes, _) = navigateToXFormsPage(alicePage, "/fr/e2e-security/singleton-profile/new")
        assert(newRes.status() == 200)
        val frAlice = new FormRunnerPage(FormRunnerWindow(alicePage))
        PlaywrightLocatorSupport.suppressBeforeUnload(alicePage)

        assert(! frAlice.foundDocumentTopBanner.isVisible)
        frAlice.fillInput("ticket-title", "Alice Singleton Profile")
        frAlice.clickProcessButtonByClass("fr-save-final-button")

        val aliceEditUrl = PlaywrightLocatorSupport.waitForUrlContaining(alicePage, "/fr/e2e-security/singleton-profile/edit/")
        aliceDocId       = extractDocumentId(aliceEditUrl, "edit")

        // On Summary, Alice sees her record and the `New` button is hidden
        val (sumRes, xfAliceSum) = navigateToXFormsPage(alicePage, "/fr/e2e-security/singleton-profile/summary")
        assert(sumRes.status() == 200)
        val aliceSummary = new SummaryPage(xfAliceSum)
        eventually(200.millis, 10.seconds) {
          assert(aliceSummary.resultsText.contains("Alice Singleton Profile"))
        }
        assert(alicePage.locator(".fr-buttons .fr-new-button button:visible").count() == 0)

        // Visiting `/new` again when 1 singleton record exists automatically 302-redirects directly to `/edit/<aliceDocId>`
        val (newAgainRes, _) = navigateToXFormsPage(alicePage, "/fr/e2e-security/singleton-profile/new")
        assert(newAgainRes.status() == 200)
        assert(PlaywrightLocatorSupport.liveUrl(alicePage).contains(s"/fr/e2e-security/singleton-profile/edit/$aliceDocId"))
        val frAliceAgain = new FormRunnerPage(FormRunnerWindow(alicePage))
        assert(frAliceAgain.inputByName("ticket-title").inputValue() == "Alice Singleton Profile")
      }

      var bobDocId = ""

      // 2. Bob gets his own independent singleton instance (and revisiting `/new` redirects Bob to `/edit/<bobDocId>`)
      withBrowserPage(credentialsOpt = Some(bob), label = "singleton-bob") { bobPage =>
        val (newRes, _) = navigateToXFormsPage(bobPage, "/fr/e2e-security/singleton-profile/new")
        assert(newRes.status() == 200)
        val frBob = new FormRunnerPage(FormRunnerWindow(bobPage))
        PlaywrightLocatorSupport.suppressBeforeUnload(bobPage)

        assert(! frBob.foundDocumentTopBanner.isVisible)
        frBob.fillInput("ticket-title", "Bob Independent Singleton")
        frBob.clickProcessButtonByClass("fr-save-final-button")

        val bobEditUrl = PlaywrightLocatorSupport.waitForUrlContaining(bobPage, "/fr/e2e-security/singleton-profile/edit/")
        bobDocId       = extractDocumentId(bobEditUrl, "edit")
        assert(bobDocId != aliceDocId, "Expected Bob to receive an independent singleton document ID")

        val (bobNewAgainRes, _) = navigateToXFormsPage(bobPage, "/fr/e2e-security/singleton-profile/new")
        assert(bobNewAgainRes.status() == 200)
        assert(PlaywrightLocatorSupport.liveUrl(bobPage).contains(s"/fr/e2e-security/singleton-profile/edit/$bobDocId"))
      }

      // 3. Admin sees >1 singleton records (`aliceDocId` + `bobDocId`), so `/new` prompts with `found-singleton`
      //    and clicking `Access existing form data` navigates to `/summary`.
      withBrowserPage(credentialsOpt = Some(TestCredentials.Admin), label = "singleton-admin-multi") { adminPage =>
        val (newRes, _) = navigateToXFormsPage(adminPage, "/fr/e2e-security/singleton-profile/new")
        assert(newRes.status() == 200)
        val frAdmin = new FormRunnerPage(FormRunnerWindow(adminPage))
        val banner  = PlaywrightLocatorSupport.waitForVisible(frAdmin.foundDocumentTopBanner)
        assert(banner.innerText().contains("Creating new data is disabled for this form"))

        frAdmin.clickFoundDocumentAction("Access existing form data")
        PlaywrightLocatorSupport.waitForUrlContaining(adminPage, "/fr/e2e-security/singleton-profile/summary")
        adminPage.waitForFunction("() => typeof ORBEON !== 'undefined' && typeof ORBEON.xforms !== 'undefined'")
        val xfSum = FormRunnerWindow(adminPage).xformsWindow
        xfSum.ajaxServer.waitForAllEventsProcessed()
        val adminSummary = new SummaryPage(xfSum)
        eventually(200.millis, 10.seconds) {
          val text = adminSummary.resultsText
          assert(text.contains("Alice Singleton Profile"))
          assert(text.contains("Bob Independent Singleton"))
        }
      }
    }
  }

  private object Private {

    val TicketSections: List[SeedSection] = List(
      SeedSection(
        name    = "ticket-section",
        labelEn = "Ticket Details",
        fields  = List(
          SeedField(name = "ticket-title", labelEn = "Ticket Title", required = true)
        )
      )
    )

    val DataCapturePermissionsXml: String =
      """<permissions>
        |  <permission operations="create -list"/>
        |  <permission operations="read update -list"><owner/></permission>
        |  <permission operations="read list"><user-role any-of="clerk"/></permission>
        |  <permission operations="read update delete list"><user-role any-of="admin"/></permission>
        |</permissions>""".stripMargin

    val OrganizationPermissionsXml: String =
      """<permissions>
        |  <permission operations="create -list"/>
        |  <permission operations="read update -list"><owner/></permission>
        |  <permission operations="read update list"><user-role any-of="Organization%20Owner"/></permission>
        |</permissions>""".stripMargin

    val SingletonOwnerPermissionsXml: String =
      """<permissions>
        |  <permission operations="create"><any-authenticated-user/></permission>
        |  <permission operations="read update"><owner/></permission>
        |  <permission operations="read update list"><user-role any-of="admin"/></permission>
        |</permissions>""".stripMargin

    def extractDocumentId(url: String, mode: String): String = {
      val marker = s"/$mode/"
      val idx    = url.indexOf(marker)
      assert(idx >= 0, s"Expected URL `$url` to contain `$marker`")
      url.substring(idx + marker.length).takeWhile(ch => ch != '?' && ch != '#')
    }

    def selectSummaryRowContaining(summary: SummaryPage, text: String): Unit = {
      val row = summary.rows.filter(new Locator.FilterOptions().setHasText(text)).first()
      row.locator("input[type='checkbox']").first().click()
      summary.ajaxServer.waitForAllEventsProcessed()
    }
  }
}
