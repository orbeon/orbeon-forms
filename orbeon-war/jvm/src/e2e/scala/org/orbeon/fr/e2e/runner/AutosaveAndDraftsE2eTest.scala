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
package org.orbeon.fr.e2e.runner

import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.fr.RestSeedSupport.{SeedField, SeedSection}
import org.orbeon.fr.{FormRunnerPage, FormRunnerWindow, PlaywrightLocatorSupport, RestSeedSupport, SummaryPage, TestCredentials}
import org.orbeon.fr.e2e.E2eFunSpec

import scala.concurrent.duration.*


class AutosaveAndDraftsE2eTest extends E2eFunSpec {

  import Private.*

  describe("Form Runner autosave, draft resumption, and group-scoped draft visibility") {

    it("skips autosave for anonymous users, prompts for 1 vs 2+ never-saved drafts on `/new`, and cleans up drafts on final save") {
      RestSeedSupport.publishFormDefinition(
        serverUrl         = resolvedOrbeonServerUrl,
        app               = "e2e-autosave",
        form              = "never-saved",
        titleEn           = "E2E Never-Saved Drafts",
        sections          = AutosaveSections,
        permissionsXmlOpt = Some(OwnerAndGroupPermissionsXml)
      )

      // 1. Anonymous user: editing on `/new` and waiting past the 1.5s autosave delay does NOT create a draft
      withBrowserPage(credentialsOpt = None, label = "autosave-anon") { anonPage =>
        val (res1, _) = navigateToXFormsPage(anonPage, "/fr/e2e-autosave/never-saved/new")
        assert(res1.status() == 200)
        val frAnon = new FormRunnerPage(FormRunnerWindow(anonPage))
        PlaywrightLocatorSupport.suppressBeforeUnload(anonPage)

        frAnon.fillInput("entry-title", "Anonymous Unsaved Work")
        Thread.sleep(2200L)
        frAnon.ajaxServer.waitForAllEventsProcessed()

        val (res2, _) = navigateToXFormsPage(anonPage, "/fr/e2e-autosave/never-saved/new")
        assert(res2.status() == 200)
        assert(! anonPage.locator(".xbl-fr-found-document .fr-callout.fr-top-alert").isVisible)
      }

      // 2. Authenticated user `a1` (group `group-a`): creates 1st never-saved draft, resumes it, creates 2nd draft,
      //    navigates via `View autosaved documents`, and promotes draft via final Save.
      val userA1 = TestCredentials(username = "a1", groupOpt = Some("group-a"))

      withBrowserPage(credentialsOpt = Some(userA1), label = "autosave-never-saved-a1") { page =>
        val (res1, _) = navigateToXFormsPage(page, "/fr/e2e-autosave/never-saved/new")
        assert(res1.status() == 200)
        val frPage = new FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        frPage.fillInput("entry-title", "First Never-Saved Draft")
        Thread.sleep(2300L)
        frPage.ajaxServer.waitForAllEventsProcessed()

        // Reloading `/new` with 1 draft shows `found-draft-for-never-saved` banner ("Open autosaved document" / "Start from scratch")
        val (_, xfWin2) = navigateToXFormsPage(page, "/fr/e2e-autosave/never-saved/new")
        PlaywrightLocatorSupport.suppressBeforeUnload(page)
        val frReloaded1 = new FormRunnerPage(FormRunnerWindow(page))
        val banner1     = PlaywrightLocatorSupport.waitForVisible(frReloaded1.foundDocumentTopBanner)
        assert(banner1.innerText().contains("An autosaved document for this form is available"))

        frReloaded1.clickFoundDocumentAction("Open autosaved document")
        xfWin2.ajaxServer.waitForAllEventsProcessed()
        val frResumed = new FormRunnerPage(FormRunnerWindow(page))
        eventually(200.millis, 10.seconds) {
          assert(frResumed.inputByName("entry-title").inputValue() == "First Never-Saved Draft")
        }

        // Open `/new` again, choose "Start from scratch", and create a 2nd never-saved draft
        val (_, xfWin3) = navigateToXFormsPage(page, "/fr/e2e-autosave/never-saved/new")
        PlaywrightLocatorSupport.suppressBeforeUnload(page)
        val frReloaded2 = new FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.waitForVisible(frReloaded2.foundDocumentTopBanner)
        frReloaded2.clickFoundDocumentAction("Start from scratch")
        xfWin3.ajaxServer.waitForAllEventsProcessed()

        val frSecond = new FormRunnerPage(FormRunnerWindow(page))
        eventually(200.millis, 5.seconds) {
          assert(frSecond.inputByName("entry-title").isVisible)
        }
        frSecond.fillInput("entry-title", "Second Never-Saved Draft")
        Thread.sleep(2300L)
        frSecond.ajaxServer.waitForAllEventsProcessed()

        // Opening `/new` with 2 never-saved drafts shows `found-drafts-for-never-saved` -> "View autosaved documents"
        navigateToXFormsPage(page, "/fr/e2e-autosave/never-saved/new")
        PlaywrightLocatorSupport.suppressBeforeUnload(page)
        val frReloadedMulti = new FormRunnerPage(FormRunnerWindow(page))
        val bannerMulti     = PlaywrightLocatorSupport.waitForVisible(frReloadedMulti.foundDocumentTopBanner)
        assert(bannerMulti.innerText().contains("Several autosaved documents for this form are available"))

        frReloadedMulti.clickFoundDocumentAction("View autosaved documents")
        PlaywrightLocatorSupport.waitForUrlContaining(page, "drafts-for-never-saved-document=true")
        page.waitForFunction("() => typeof ORBEON !== 'undefined' && typeof ORBEON.xforms !== 'undefined'")
        val xfSummary = FormRunnerWindow(page).xformsWindow
        xfSummary.ajaxServer.waitForAllEventsProcessed()
        val summary = new SummaryPage(xfSummary)

        eventually(200.millis, 10.seconds) {
          val resultsText = summary.resultsText
          assert(resultsText.contains("First Never-Saved Draft"))
          assert(resultsText.contains("Second Never-Saved Draft"))
        }

        // Open "First Never-Saved Draft" from Summary and click final `Save` -> draft becomes saved record
        summary.clickRowContaining("First Never-Saved Draft")

        PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/e2e-autosave/never-saved/edit/")
        page.waitForFunction("() => typeof ORBEON !== 'undefined' && typeof ORBEON.xforms !== 'undefined'")
        val frDraftEdit = new FormRunnerPage(FormRunnerWindow(page))
        frDraftEdit.ajaxServer.waitForAllEventsProcessed()
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        frDraftEdit.clickProcessButtonByClass("fr-save-final-button")
        eventually(200.millis, 10.seconds) {
          assert(page.locator("body").innerText().contains("Document saved successfully!"))
        }

        // Now only 1 never-saved draft ("Second Never-Saved Draft") remains, so `/new` reverts to the single-draft prompt
        navigateToXFormsPage(page, "/fr/e2e-autosave/never-saved/new")
        val singleAgainBanner = PlaywrightLocatorSupport.waitForVisible(page.locator(".xbl-fr-found-document .fr-callout.fr-top-alert"))
        assert(singleAgainBanner.innerText().contains("An autosaved document for this form is available"))
      }
    }

    it("prompts between saved vs autosaved revisions, enforces group-scoped draft visibility, and cascade-deletes drafts from Summary") {
      RestSeedSupport.publishFormDefinition(
        serverUrl         = resolvedOrbeonServerUrl,
        app               = "e2e-autosave",
        form              = "saved-doc-drafts",
        titleEn           = "E2E Saved Document Drafts",
        sections          = AutosaveSections,
        permissionsXmlOpt = Some(OwnerAndGroupPermissionsXml)
      )

      val userA1 = TestCredentials(username = "a1", groupOpt = Some("group-a"))
      val userA2 = TestCredentials(username = "a2", groupOpt = Some("group-a"))
      val userB1 = TestCredentials(username = "b1", groupOpt = Some("group-b"))

      var savedDocId = ""

      // 1. `a1` saves V1 explicitly, then edits V2 without saving so an autosaved draft is recorded against `savedDocId`
      withBrowserPage(credentialsOpt = Some(userA1), label = "autosave-saved-a1-create") { page =>
        val (res, _) = navigateToXFormsPage(page, "/fr/e2e-autosave/saved-doc-drafts/new")
        assert(res.status() == 200)
        val frPage = new FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.suppressBeforeUnload(page)

        frPage.fillInput("entry-title", "Explicitly Saved V1")
        frPage.clickProcessButtonByClass("fr-save-final-button")

        val savedUrl = PlaywrightLocatorSupport.waitForUrlContaining(page, "/fr/e2e-autosave/saved-doc-drafts/edit/")
        val marker   = "/edit/"
        savedDocId   = savedUrl.substring(savedUrl.indexOf(marker) + marker.length).takeWhile(c => c != '?' && c != '#')

        frPage.fillInput("entry-title", "Autosaved Draft V2")
        Thread.sleep(2300L)
        frPage.ajaxServer.waitForAllEventsProcessed()
      }

      // 2. `b1` (different group `group-b`) sees neither saved doc nor draft on Summary, and gets 403 on `/edit/<savedDocId>`
      withBrowserPage(credentialsOpt = Some(userB1), label = "autosave-other-group-b1") { b1Page =>
        val (sumRes, xfB1Sum) = navigateToXFormsPage(b1Page, "/fr/e2e-autosave/saved-doc-drafts/summary")
        assert(sumRes.status() == 200)
        val b1Summary = new SummaryPage(xfB1Sum)
        assert(b1Summary.rows.count() == 0)
        assert(b1Page.locator(".fr-no-form-data").isVisible)

        val editRes = b1Page.navigate(resolvedOrbeonServerUrl + s"/fr/e2e-autosave/saved-doc-drafts/edit/$savedDocId")
        assert(editRes.status() == 403)
      }

      // 3. `a2` (same group `group-a`) sees BOTH saved V1 and autosaved V2 on Summary via `<group-member/>`
      withBrowserPage(credentialsOpt = Some(userA2), label = "autosave-same-group-a2") { a2Page =>
        val (sumRes, xfA2Sum) = navigateToXFormsPage(a2Page, "/fr/e2e-autosave/saved-doc-drafts/summary")
        assert(sumRes.status() == 200)
        val a2Summary = new SummaryPage(xfA2Sum)
        eventually(200.millis, 10.seconds) {
          val text = a2Summary.resultsText
          assert(text.contains("Explicitly Saved V1"))
          assert(text.contains("Autosaved Draft V2"))
          assert(text.contains("Autosaved"))
        }
      }

      // 4. `a1` re-opens `/edit/<savedDocId>`, switches between "Open explicitly saved document" vs "Open autosaved document",
      //    then deletes the saved document on Summary and verifies cascade deletion removes the draft too.
      withBrowserPage(credentialsOpt = Some(userA1), label = "autosave-resume-and-cascade-a1") { page =>
        val (_, xfEdit1) = navigateToXFormsPage(page, s"/fr/e2e-autosave/saved-doc-drafts/edit/$savedDocId")
        PlaywrightLocatorSupport.suppressBeforeUnload(page)
        val frEdit1 = new FormRunnerPage(FormRunnerWindow(page))
        val banner1 = PlaywrightLocatorSupport.waitForVisible(frEdit1.foundDocumentTopBanner)
        assert(banner1.innerText().contains("After this document was saved, a document was autosaved"))

        frEdit1.clickFoundDocumentAction("Open explicitly saved document")
        xfEdit1.ajaxServer.waitForAllEventsProcessed()
        val frSaved = new FormRunnerPage(FormRunnerWindow(page))
        eventually(200.millis, 10.seconds) {
          assert(frSaved.inputByName("entry-title").inputValue() == "Explicitly Saved V1")
        }

        // Re-open `/edit/<savedDocId>` and choose "Open autosaved document"
        val (_, xfEdit2) = navigateToXFormsPage(page, s"/fr/e2e-autosave/saved-doc-drafts/edit/$savedDocId")
        PlaywrightLocatorSupport.suppressBeforeUnload(page)
        val frEdit2 = new FormRunnerPage(FormRunnerWindow(page))
        PlaywrightLocatorSupport.waitForVisible(frEdit2.foundDocumentTopBanner)
        frEdit2.clickFoundDocumentAction("Open autosaved document")
        xfEdit2.ajaxServer.waitForAllEventsProcessed()
        val frDraft = new FormRunnerPage(FormRunnerWindow(page))
        eventually(200.millis, 10.seconds) {
          assert(frDraft.inputByName("entry-title").inputValue() == "Autosaved Draft V2")
        }

        // Navigate to Summary, select ONLY the explicitly saved row ("Explicitly Saved V1"), and delete it
        val (_, xfSum) = navigateToXFormsPage(page, "/fr/e2e-autosave/saved-doc-drafts/summary")
        val summary    = new SummaryPage(xfSum)
        eventually(200.millis, 10.seconds) {
          assert(summary.rows.count() == 2)
        }

        summary.selectRowContaining("Explicitly Saved V1")

        page.locator(".fr-buttons .fr-delete-button button").first().click()
        summary.ajaxServer.waitForAllEventsProcessed()
        val confirmDialog = PlaywrightLocatorSupport.waitForVisible(page.locator("dialog[id*='delete-confirmation-dialog'][open]"))
        confirmDialog.locator("button:has-text('Yes')").first().click()
        summary.ajaxServer.waitForAllEventsProcessed()

        // Both the saved document AND its autosaved draft are deleted
        eventually(200.millis, 10.seconds) {
          assert(page.locator(".fr-no-form-data").isVisible)
        }
      }
    }
  }

  private object Private {

    val AutosaveSections: List[SeedSection] = List(
      SeedSection(
        name    = "entry-section",
        labelEn = "Draft Entry",
        fields  = List(
          SeedField(name = "entry-title", labelEn = "Entry Title", required = true)
        )
      )
    )

    val OwnerAndGroupPermissionsXml: String =
      """<permissions>
        |  <permission operations="create"/>
        |  <permission operations="read update delete list"><owner/></permission>
        |  <permission operations="read update list"><group-member/></permission>
        |</permissions>""".stripMargin
  }
}
