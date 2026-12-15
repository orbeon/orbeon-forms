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

import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.RestSeedSupport.{SeedField, SeedSection}
import org.orbeon.fr.{FormRunnerPage, FormRunnerWindow, PlaywrightLocatorSupport, RestSeedSupport, TestCredentials}
import org.orbeon.fr.e2e.E2eFunSpec
import org.orbeon.oxf.common.Version

import java.time.Instant
import scala.concurrent.duration.*


class LeaseE2eTest extends E2eFunSpec {

  import Private.*

  describe("Form Runner edit leases (PE)") {

    it("enforces multi-user lease contention, `manager` role duration override, relinquish/acquire handoff, and read-only view fallback") {
      assume(Version.isPE, "Edit leases require Orbeon Forms PE")

      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-lease",
        form      = "standard",
        titleEn   = "E2E Standard Lease",
        sections  = LeaseSections
      )
      val docId  = "lease-doc-001"
      val status = RestSeedSupport.seedFormData(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-lease",
        form      = "standard",
        documentId = docId,
        sections  = LeaseSections,
        values    = Map("item-name" -> "Initial Seeded Value")
      )
      assert(status == 201 || status == 204)

      val burnsManager = TestCredentials(username = "cburns", roles = List("manager"))
      val homer        = TestCredentials(username = "hsimpson")
      val marge        = TestCredentials(username = "msimpson")

      // 1. Verify `manager` role receives the 15-minute lease duration override (`14:xx` or `15:00`), then relinquishes
      withBrowserPage(credentialsOpt = Some(burnsManager), label = "lease-manager") { burnsPage =>
        val (res, _) = navigateToXFormsPage(burnsPage, s"/fr/e2e-lease/standard/edit/$docId")
        assert(res.status() == 200)
        val frBurns = new FormRunnerPage(FormRunnerWindow(burnsPage))
        PlaywrightLocatorSupport.suppressBeforeUnload(burnsPage)

        val banner = PlaywrightLocatorSupport.waitForVisible(frBurns.leaseTopBanner)
        eventually(200.millis, 5.seconds) {
          val text = banner.innerText()
          assert(text.contains("You own a lease on this document for another "))
          assert(text.contains("14:") || text.contains("15:00"), s"Expected 15m manager countdown, got: $text")
        }

        banner.locator("button:has-text('Relinquish lease')").first().click()
        frBurns.ajaxServer.waitForAllEventsProcessed()
        eventually(200.millis, 5.seconds) {
          assert(banner.innerText().contains("You don't own a lease on this document anymore."))
        }
      }

      // 2. Open two concurrent browser contexts for Homer and Marge
      withBrowserPage(credentialsOpt = Some(homer), label = "lease-homer") { homerPage =>
        withBrowserPage(credentialsOpt = Some(marge), label = "lease-marge") { margePage =>
          val (hRes, _) = navigateToXFormsPage(homerPage, s"/fr/e2e-lease/standard/edit/$docId")
          assert(hRes.status() == 200)
          val frHomer = new FormRunnerPage(FormRunnerWindow(homerPage))
          PlaywrightLocatorSupport.suppressBeforeUnload(homerPage)

          // Homer acquires the default 10-minute lease (`9:xx` or `10:00`)
          val homerBanner = PlaywrightLocatorSupport.waitForVisible(frHomer.leaseTopBanner)
          eventually(200.millis, 5.seconds) {
            val text = homerBanner.innerText()
            assert(text.contains("You own a lease on this document for another "))
            assert(text.contains("9:") || text.contains("10:00"), s"Expected 10m default countdown, got: $text")
          }

          // Marge opens the same document concurrently -> blocked with `hsimpson` lock-owner message
          val (mRes, xfMarge) = navigateToXFormsPage(margePage, s"/fr/e2e-lease/standard/edit/$docId")
          assert(mRes.status() == 200)
          PlaywrightLocatorSupport.suppressBeforeUnload(margePage)

          val margeBanner = PlaywrightLocatorSupport.waitForVisible(margePage.locator(".xbl-fr-lease .fr-callout.fr-top-alert"))
          assert(margeBanner.innerText().contains("""Another user, with username "hsimpson", currently owns a lease on this document."""))
          assert(margePage.locator("[id$='item-name-control'] input:visible").count() == 0)

          // Marge tries to acquire the lease while Homer still holds it -> still blocked
          margeBanner.locator("button:has-text('Try to acquire lease')").first().click()
          xfMarge.ajaxServer.waitForAllEventsProcessed()
          assert(margeBanner.innerText().contains("""Another user, with username "hsimpson", currently owns a lease on this document."""))

          // Homer updates data, saves, and relinquishes the lease
          frHomer.fillInput("item-name", "Updated by Homer")
          frHomer.clickProcessButtonByClass("fr-save-final-button")
          homerBanner.locator("button:has-text('Relinquish lease')").first().click()
          frHomer.ajaxServer.waitForAllEventsProcessed()
          eventually(200.millis, 5.seconds) {
            assert(homerBanner.innerText().contains("You don't own a lease on this document anymore."))
          }

          // Marge clicks "Try to acquire lease" -> acquires lock and loads Homer's newly saved data!
          margeBanner.locator("button:has-text('Try to acquire lease')").first().click()
          xfMarge.ajaxServer.waitForAllEventsProcessed()
          val frMarge = new FormRunnerPage(FormRunnerWindow(margePage))

          eventually(200.millis, 10.seconds) {
            assert(margeBanner.innerText().contains("You own a lease on this document for another "))
            assert(frMarge.inputByName("item-name").inputValue() == "Updated by Homer")
          }

          frMarge.fillInput("item-name", "Updated by Marge")
          frMarge.clickProcessButtonByClass("fr-save-final-button")

          // Homer clicks "Show in read-only mode" while Marge holds the lease -> opens `/view/<docId>` with Marge's data
          homerBanner.locator("button:has-text('Show in read-only mode')").first().click()
          PlaywrightLocatorSupport.waitForUrlContaining(homerPage, s"/fr/e2e-lease/standard/view/$docId")
          homerPage.waitForFunction("() => typeof ORBEON !== 'undefined' && typeof ORBEON.xforms !== 'undefined'")
          assert(homerPage.locator("[id$='item-name-control']").first().innerText().contains("Updated by Marge"))
        }
      }
    }

    it("auto-renews the lease upon field edits past `renew-threshold` and prompts with the renewal dialog on expiring leases") {
      assume(Version.isPE, "Edit leases require Orbeon Forms PE")

      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-lease",
        form      = "auto-renew",
        titleEn   = "E2E Auto-Renew Lease",
        sections  = LeaseSections
      )
      RestSeedSupport.publishFormDefinition(
        serverUrl = resolvedOrbeonServerUrl,
        app       = "e2e-lease",
        form      = "short-lease",
        titleEn   = "E2E Short Expiring Lease",
        sections  = LeaseSections
      )

      val autoDocId  = "lease-autorenew-001"
      val shortDocId = "lease-short-001"
      assert(RestSeedSupport.seedFormData(resolvedOrbeonServerUrl, "e2e-lease", "auto-renew", autoDocId, LeaseSections, Map("item-name" -> "Before Auto Renew")) < 300)
      assert(RestSeedSupport.seedFormData(resolvedOrbeonServerUrl, "e2e-lease", "short-lease", shortDocId, LeaseSections, Map("item-name" -> "Short Lease Doc")) < 300)

      val homer = TestCredentials(username = "hsimpson")

      // 1. Auto-renew (`renew-threshold = 0`): editing a field advances `.fr-countdown-end-time`
      withBrowserPage(credentialsOpt = Some(homer), label = "lease-auto-renew") { page =>
        val (res, _) = navigateToXFormsPage(page, s"/fr/e2e-lease/auto-renew/edit/$autoDocId")
        assert(res.status() == 200)
        val frPage = new FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        PlaywrightLocatorSupport.waitForVisible(frPage.leaseTopBanner)
        val endTimeLoc = page.locator(".xbl-fr-lease .fr-countdown-end-time").first()
        val initialEnd = Instant.parse(endTimeLoc.innerText().trim)

        Thread.sleep(1200L)
        frPage.fillInput("item-name", "After Auto Renew")

        eventually(200.millis, 10.seconds) {
          val updatedEnd = Instant.parse(endTimeLoc.innerText().trim)
          assert(updatedEnd.isAfter(initialEnd), s"Expected lease end time to advance after edit ($initialEnd -> $updatedEnd)")
        }
      }

      // 2. Short lease (`duration = 1m`, `alert-threshold = 1m`): `#fr-lease-renew-dialog` opens on first countdown tick
      withBrowserPage(credentialsOpt = Some(homer), label = "lease-short-dialog") { page =>
        val (res, xfWin) = navigateToXFormsPage(page, s"/fr/e2e-lease/short-lease/edit/$shortDocId")
        assert(res.status() == 200)
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        val renewDialog = PlaywrightLocatorSupport.waitForVisible(
          page.locator("dialog[id*='fr-lease-renew-dialog'][open]"),
          timeoutMsOpt = Some(15000.0)
        )
        assert(renewDialog.innerText().contains("Your lease is about to expire"))

        renewDialog.locator("button:has-text('Yes')").first().click()
        xfWin.ajaxServer.waitForAllEventsProcessed()
        PlaywrightLocatorSupport.waitForHidden(renewDialog)
        assert(page.locator(".xbl-fr-lease .fr-callout.fr-top-alert").innerText().contains("You own a lease on this document"))
      }
    }
  }

  private object Private {

    val LeaseSections: List[SeedSection] = List(
      SeedSection(
        name    = "lease-section",
        labelEn = "Lease Item",
        fields  = List(
          SeedField(name = "item-name", labelEn = "Item Name", required = true)
        )
      )
    )
  }
}
