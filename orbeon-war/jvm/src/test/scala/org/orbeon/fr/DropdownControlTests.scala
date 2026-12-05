package org.orbeon.fr

import com.microsoft.playwright.{Locator, Page}
import com.microsoft.playwright.options.{SelectOption, WaitForSelectorState}
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.oxf.util.StringUtils.*
import org.scalatest.funspec.FixtureAnyFunSpecLike

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*


trait DropdownControlTests {
  this: FixtureAnyFunSpecLike & ClientTestSupport =>

  import Private.*

  describe("Searchable and dynamic dropdown controls") {

    it("must support grouped value-badge search, open combobox free entry, multiselect pills, and service-performed search") { _ =>
      withFormReady(app = "orbeon-features", form = "controls") {
        case FormRunnerWindow(xformsWindow, _) =>

        val page       = xformsWindow.page
        val ajaxServer = xformsWindow.ajaxServer

        page.setDefaultTimeout(20000)
        page.setViewportSize(1400, 1000)

        // Navigate to the `Selection Controls` wizard section (`dropdown-controls-section` subsection)
        page.locator(".fr-wizard-toc button.btn-link").filter(new Locator.FilterOptions().setHasText("Selection Controls")).first().click()
        ajaxServer.waitForAllEventsProcessed()
        singleTrigger(page, "dropdown-with-search-control").waitFor(
          new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE).setTimeout(10000)
        )

        // Ensure Select2 is completely absent from the DOM
        assert(page.locator("[class*='select2']").count() == 0)

        // 1. Grouped `Dropdown with Search` (`show-value="true"` + category filter pills)
        locally {
          val trigger = singleTrigger(page, "dropdown-with-search-control")
          val popover = openSinglePopover(page, trigger)

          val catPills = popover.locator("[data-cat-pill]").allInnerTexts().asScala.toList.map(_.trimAllToEmpty)
          assert(catPills.contains("All"))
          assert(catPills.contains("Events & Training"))

          // Filter by category pill, then reset to All and search by choice code ("6410")
          popover.locator("[data-cat-pill]").filter(new Locator.FilterOptions().setHasText("Events & Training")).first().click()
          val eventsLabels = popoverItemLabels(popover)
          assert(eventsLabels == List("Conferences & Seminars", "Training & Certifications"))

          popover.locator("[data-cat-pill]").filter(new Locator.FilterOptions().setHasText("All")).first().click()
          searchInput(popover).fill("6410")

          eventually(100.millis, 5.seconds) {
            assert(popoverItemLabels(popover) == List("Training & Certifications"))
          }
          assert(popover.locator(".fr-process-picker-item .fr-process-picker-item-token").first().innerText().trimAllToEmpty == "6410-TRG")

          popover.locator(".fr-process-picker-item").first().click()
          ajaxServer.waitForAllEventsProcessed()

          assert(trigger.locator(".fr-select1-picker-trigger-label").innerText().trimAllToEmpty == "Training & Certifications")
          assert(trigger.locator(".fr-select1-picker-trigger-badge").innerText().trimAllToEmpty == "6410-TRG")
        }

        // 2. Open Searchable Dropdown (`searchable-combobox-control`, `selection="open"`)
        locally {
          val trigger = singleTrigger(page, "searchable-combobox-control")
          val popover = openSinglePopover(page, trigger)

          searchInput(popover).fill("Custom Team Offsite")
          val freeEntry = popover.locator(".fr-process-picker-item.is-free-entry")
          freeEntry.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE))
          freeEntry.click()
          ajaxServer.waitForAllEventsProcessed()

          assert(trigger.locator(".fr-select1-picker-trigger-label").innerText().trimAllToEmpty == "Custom Team Offsite")
        }

        // 3. Open Static Multiselect (`dropdown-multiple-with-search-control`): multi-word custom choice encoding
        locally {
          val popover = openMultiPopover(page, "dropdown-multiple-with-search-control")
          searchInput(popover).fill("Oat Milk")

          val freeEntry = popover.locator(".fr-process-picker-item.is-free-entry")
          freeEntry.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE))
          freeEntry.click()
          ajaxServer.waitForAllEventsProcessed()

          // Multiselect popover stays open after toggling an item
          assert(popover.isVisible)
          assert(pillLabels(page, "dropdown-multiple-with-search-control").contains("Oat Milk"))

          closeOpenPopover(page)
        }

        // 4. Dynamic Dropdown with Multiple Selection (`dynamic-multiselect-control`)
        locally {
          assert(pillLabels(page, "dynamic-multiselect-control") == List("Canada", "Mexico", "United States"))

          // Remove "Canada" via its pill 'x' button
          page.locator("[id$='dynamic-multiselect-control'] .fr-pill-remove").first().click()
          ajaxServer.waitForAllEventsProcessed()
          assert(pillLabels(page, "dynamic-multiselect-control") == List("Mexico", "United States"))

          // Open via caret, add "France" (popover stays open) and "Switzerland"
          val popover = openMultiPopover(page, "dynamic-multiselect-control")
          eventually(100.millis, 10.seconds) {
            assert(popover.locator(".fr-process-picker-item").count() > 0)
          }

          searchInput(popover).fill("France")
          popoverItemWithText(popover, "France").click()
          ajaxServer.waitForAllEventsProcessed()
          assert(popover.isVisible)

          searchInput(popover).fill("Switzerland")
          popoverItemWithText(popover, "Switzerland").click()
          ajaxServer.waitForAllEventsProcessed()
          closeOpenPopover(page)

          assert(pillLabels(page, "dynamic-multiselect-control") == List("Mexico", "United States", "France", "Switzerland"))

          // Backspace on focused multiselect box removes the last pill ("Switzerland")
          val multiBox = page.locator("[id$='dynamic-multiselect-control'] .fr-select-picker-box")
          multiBox.focus()
          page.keyboard().press("Backspace")
          ajaxServer.waitForAllEventsProcessed()
          assert(pillLabels(page, "dynamic-multiselect-control") == List("Mexico", "United States", "France"))

          // Re-add "Switzerland"
          val popoverAgain = openMultiPopover(page, "dynamic-multiselect-control")
          searchInput(popoverAgain).fill("Switzerland")
          popoverItemWithText(popoverAgain, "Switzerland").click()
          ajaxServer.waitForAllEventsProcessed()
          closeOpenPopover(page)
          assert(pillLabels(page, "dynamic-multiselect-control") == List("Mexico", "United States", "France", "Switzerland"))
        }

        // 5. Dynamic Dropdown with service-performed search (`dynamic-dropdown-with-search-by-service-control`)
        locally {
          val trigger = singleTrigger(page, "dynamic-dropdown-with-search-by-service-control")
          val popover = openSinglePopover(page, trigger)

          searchInput(popover).fill("swi")
          val switzerlandItem = popoverItemWithText(popover, "Switzerland")
          switzerlandItem.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE))
          switzerlandItem.click()
          ajaxServer.waitForAllEventsProcessed()
          assert(trigger.locator(".fr-select1-picker-trigger-label").innerText().trimAllToEmpty == "Switzerland")

          // Enter an unlisted custom country (`open-selection-2`)
          page.locator("[id$='open-selection-2-control'] input[type='checkbox']").check(new Locator.CheckOptions().setForce(true))
          ajaxServer.waitForAllEventsProcessed()

          val openPopover = openSinglePopover(page, trigger)
          searchInput(openPopover).fill("Atlantis Republic")
          val freeEntry = openPopover.locator(".fr-process-picker-item.is-free-entry")
          freeEntry.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE))
          freeEntry.click()
          ajaxServer.waitForAllEventsProcessed()

          assert(trigger.locator(".fr-select1-picker-trigger-label").innerText().trimAllToEmpty == "Atlantis Republic")
          assert(dataSelectedItemsAttr(page, "dynamic-dropdown-with-search-by-service-control").contains("Atlantis Republic"))
        }
      }
    }

    it("must support Country localized alias and diacritic-insensitive search and Phone calling-code search") { _ =>
      withFormReady(
        app            = "orbeon-features",
        form           = "controls",
        queryStringOpt = Some("fr-wizard-page=international-controls")
      ) { case FormRunnerWindow(xformsWindow, _) =>

        val page       = xformsWindow.page
        val ajaxServer = xformsWindow.ajaxServer

        // 1. `fr:country`: localized alias ("suisse" -> Switzerland) & diacritic-insensitive ("cote d'ivoire" -> Côte d’Ivoire)
        val countryTrigger = singleTrigger(page, "country-control")
        val countryPopover = openSinglePopover(page, countryTrigger)

        searchInput(countryPopover).fill("suisse")
        eventually(100.millis, 5.seconds) {
          assert(popoverItemLabels(countryPopover).exists(_.contains("Switzerland")))
        }

        searchInput(countryPopover).fill("cote d'ivoire")
        eventually(100.millis, 5.seconds) {
          assert(popoverItemLabels(countryPopover).exists(_.contains("Ivoire")))
        }

        countryPopover.locator(".fr-process-picker-item").first().click()
        ajaxServer.waitForAllEventsProcessed()
        val selectedCountryLabel = countryTrigger.locator(".fr-select1-picker-trigger-label").innerText()
        assert(selectedCountryLabel.contains("Ivoire"))
        assert(selectedCountryLabel.contains("(CI)"))

        // 2. `fr:phone`: calling-code search ("+41" -> Switzerland +41)
        val phoneTrigger = singleTrigger(page, "phone-control")
        val phonePopover = openSinglePopover(page, phoneTrigger)

        searchInput(phonePopover).fill("+41")
        eventually(100.millis, 5.seconds) {
          assert(popoverItemLabels(phonePopover).exists(_.contains("Switzerland")))
        }

        phonePopover.locator(".fr-process-picker-item").first().click()
        ajaxServer.waitForAllEventsProcessed()
        assert(phoneTrigger.innerText().contains("+41"))
      }
    }

    it("must cascade State, City, and Zip dependent dropdowns and clear downstream values on upstream change") { _ =>
      withFormReady(app = "orbeon-features", form = "dependent-dropdowns") {
        case FormRunnerWindow(xformsWindow, _) =>

          val page       = xformsWindow.page
          val ajaxServer = xformsWindow.ajaxServer

          // 1. Select California in State dropdown
          val stateSelect = page.locator("[id$='state-control'] select")
          stateSelect.selectOption(new SelectOption().setLabel("CA - California"))
          ajaxServer.waitForAllEventsProcessed()

          // 2. Select "Mountain View" in City dropdown via keyboard Enter
          val cityTrigger = singleTrigger(page, "city-control")
          val cityPopover = openSinglePopover(page, cityTrigger)
          eventually(100.millis, 10.seconds) {
            assert(cityPopover.locator(".fr-process-picker-item").count() > 10)
          }
          searchInput(cityPopover).fill("Mountain View")
          eventually(100.millis, 5.seconds) {
            assert(popoverItemLabels(cityPopover).contains("Mountain View"))
          }
          page.keyboard().press("Enter")
          ajaxServer.waitForAllEventsProcessed()
          assert(cityTrigger.locator(".fr-select1-picker-trigger-label").innerText().trimAllToEmpty == "Mountain View")
          assert(dataSelectedItemsAttr(page, "city-control").contains("Mountain View"))

          // 3. Select "94043" in Zip dropdown
          val zipTrigger = singleTrigger(page, "zip-control")
          val zipPopover = openSinglePopover(page, zipTrigger)
          eventually(100.millis, 10.seconds) {
            assert(popoverItemLabels(zipPopover).contains("94043"))
          }
          popoverItemWithText(zipPopover, "94043").click()
          ajaxServer.waitForAllEventsProcessed()
          assert(zipTrigger.locator(".fr-select1-picker-trigger-label").innerText().trimAllToEmpty == "94043")
          assert(dataSelectedItemsAttr(page, "zip-control").contains("94043"))

          // 4. Changing State to New York clears downstream City & Zip and reloads New York cities
          stateSelect.selectOption(new SelectOption().setLabel("NY - New York"))
          ajaxServer.waitForAllEventsProcessed()
          eventually(100.millis, 10.seconds) {
            assert(dataSelectedItemsAttr(page, "city-control") == "[]")
            assert(dataSelectedItemsAttr(page, "zip-control") == "[]")
          }

          val nyCityPopover = openSinglePopover(page, cityTrigger)
          eventually(100.millis, 10.seconds) {
            assert(popoverItemLabels(nyCityPopover).contains("New York"))
          }
          closeOpenPopover(page)
      }
    }

    it("must populate, reactively update, and Review/Edit round-trip suggest-existing, Dataset, Repeated Grid, and XPath dropdown sources") { _ =>
      withFormReady(app = "orbeon-features", form = "selection-controls") {
        case FormRunnerWindow(xformsWindow, _) =>

          val page       = xformsWindow.page
          val ajaxServer = xformsWindow.ajaxServer

          page.setDefaultTimeout(20000)
          page.setViewportSize(1400, 1000)

          // 1. `suggest-existing="true"` (`series-tag-control`) populated from the 3 seeded records
          locally {
            val trigger = singleTrigger(page, "series-tag-control")
            val popover = openSinglePopover(page, trigger)
            eventually(100.millis, 10.seconds) {
              val suggestions = popoverItemLabels(popover)
              assert(suggestions.contains("Developer Summit"))
              assert(suggestions.contains("Architecture Day"))
              assert(suggestions.contains("Cloud Workshop"))
            }
            closeOpenPopover(page)
          }

          // 2. `Repeated Grid / Section` itemset (`speakers-grid` -> `keynote-speaker-control` & `closing-panelists-control`)
          locally {
            assert(pillLabels(page, "closing-panelists-control") == List("Ada Lovelace", "Grace Hopper"))

            val keynoteTrigger = singleTrigger(page, "keynote-speaker-control")
            val keynotePopover = openSinglePopover(page, keynoteTrigger)
            assert(popoverItemLabels(keynotePopover) == List("Ada Lovelace", "Grace Hopper", "Katherine Johnson"))
            closeOpenPopover(page)

            // Rename 3rd speaker in repeated grid and verify live itemset update
            val thirdSpeakerInput = page.locator("[id*='speaker-name-control'] input").nth(2)
            thirdSpeakerInput.fill("Margaret Hamilton")
            thirdSpeakerInput.blur()
            ajaxServer.waitForAllEventsProcessed()

            val updatedPopover = openSinglePopover(page, keynoteTrigger)
            eventually(100.millis, 5.seconds) {
              assert(popoverItemLabels(updatedPopover) == List("Ada Lovelace", "Grace Hopper", "Margaret Hamilton"))
            }
            closeOpenPopover(page)
          }

          // 3. Shared `Dataset` itemset (`us-states` -> `primary-us-hub-control` & `watch-party-states-control`) + dynamic `Open selection` formula (`venue-country-control`)
          locally {
            val hubTrigger = singleTrigger(page, "primary-us-hub-control")
            eventually(100.millis, 10.seconds) {
              assert(hubTrigger.locator(".fr-select1-picker-trigger-label").innerText().trimAllToEmpty == "California")
              assert(hubTrigger.locator(".fr-select1-picker-trigger-badge").innerText().trimAllToEmpty == "CA")
            }
            assert(pillLabels(page, "watch-party-states-control") == List("Massachusetts", "New York", "Washington"))

            // `venue-country-control` uses rationalized `selection` formula `$allow-unlisted-venue = true()`:
            // closed while `allow-unlisted-venue` is unchecked, open once checked
            val venueTrigger = singleTrigger(page, "venue-country-control")
            val closedVenuePopover = openSinglePopover(page, venueTrigger)
            searchInput(closedVenuePopover).fill("Atlantis Republic")
            eventually(100.millis, 5.seconds) {
              assert(closedVenuePopover.locator(".fr-process-picker-item.is-free-entry").count() == 0)
            }
            closeOpenPopover(page)

            page.locator("[id$='allow-unlisted-venue-control'] input[type='checkbox']").check(new Locator.CheckOptions().setForce(true))
            ajaxServer.waitForAllEventsProcessed()

            val openVenuePopover = openSinglePopover(page, venueTrigger)
            searchInput(openVenuePopover).fill("Atlantis Republic")
            val venueFreeEntry = openVenuePopover.locator(".fr-process-picker-item.is-free-entry")
            venueFreeEntry.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE))
            venueFreeEntry.click()
            ajaxServer.waitForAllEventsProcessed()
            assert(venueTrigger.locator(".fr-select1-picker-trigger-label").innerText().trimAllToEmpty == "Atlantis Republic")
          }

          // 4. `XPath Expression` itemsets (`workshop-day-control` & `recorded-rooms-control`)
          locally {
            val dayTrigger = singleTrigger(page, "workshop-day-control")
            val dayPopover3 = openSinglePopover(page, dayTrigger)
            assert(popoverItemLabels(dayPopover3).size == 3)
            closeOpenPopover(page)

            // Switch `duration-days-control` segmented button from "3 days" to "5 days" -> 5 computed dates
            page.locator("[id$='duration-days-control'] label").filter(new Locator.FilterOptions().setHasText("5 days")).first().click()
            ajaxServer.waitForAllEventsProcessed()

            val dayPopover5 = openSinglePopover(page, dayTrigger)
            eventually(100.millis, 5.seconds) {
              assert(popoverItemLabels(dayPopover5).size == 5)
            }
            closeOpenPopover(page)

            // Append a room to comma-separated `breakout-rooms-control` -> live update in `recorded-rooms-control`
            assert(pillLabels(page, "recorded-rooms-control") == List("Ada Hall", "Hopper Lab"))
            val roomsInput = page.locator("[id$='breakout-rooms-control'] input")
            roomsInput.fill("Ada Hall, Hopper Lab, Turing Studio, Shannon Room, Lovelace Theater")
            roomsInput.blur()
            ajaxServer.waitForAllEventsProcessed()

            val roomsPopover = openMultiPopover(page, "recorded-rooms-control")
            eventually(100.millis, 5.seconds) {
              assert(popoverItemLabels(roomsPopover).contains("Lovelace Theater"))
            }
            closeOpenPopover(page)
          }

          // 5. Edit -> Review (view mode) -> Edit round-trip across static, open, service, repeat, dataset, and XPath dropdowns
          locally {
            suppressBeforeUnload(page)

            val reviewButton = page.locator(".fr-buttons button").filter(new Locator.FilterOptions().setHasText("Review")).first()
            reviewButton.click()

            val editButton = page.locator(".fr-buttons button").filter(new Locator.FilterOptions().setHasText("Edit")).first()
            editButton.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE))
            ajaxServer.waitForAllEventsProcessed()

            assert(page.locator("[id$='venue-country-control']").innerText().contains("Atlantis Republic"))
            assert(page.locator("[id$='closing-panelists-control']").innerText().contains("Ada Lovelace"))
            assert(page.locator("[id$='closing-panelists-control']").innerText().contains("Grace Hopper"))
            val viewLivestreamPills = page.locator("[id$='livestream-countries-control'] .fr-databound-select-pill-label").allInnerTexts().asScala.toList.map(_.trimAllToEmpty)
            assert(viewLivestreamPills.contains("Switzerland"))

            suppressBeforeUnload(page)
            editButton.click()

            singleTrigger(page, "venue-country-control").waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE))
            ajaxServer.waitForAllEventsProcessed()

            assert(singleTrigger(page, "venue-country-control").locator(".fr-select1-picker-trigger-label").innerText().trimAllToEmpty == "Atlantis Republic")
            assert(pillLabels(page, "closing-panelists-control") == List("Ada Lovelace", "Grace Hopper"))
            assert(pillLabels(page, "watch-party-states-control") == List("Massachusetts", "New York", "Washington"))
          }
      }
    }
  }

  private object Private {

    def singleTrigger(page: Page, controlIdSuffix: String): Locator =
      page.locator(s"[id$$='$controlIdSuffix'] .fr-select1-picker-trigger").first()

    def openPopoverLocator(page: Page): Locator =
      page.locator(".fr-select1-picker-popover:popover-open").first()

    def openSinglePopover(page: Page, trigger: Locator): Locator = {
      trigger.scrollIntoViewIfNeeded()
      trigger.click()
      val popover = openPopoverLocator(page)
      popover.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE))
      popover
    }

    def openMultiPopover(page: Page, controlIdSuffix: String): Locator = {
      val caret = page.locator(s"[id$$='$controlIdSuffix'] .fr-select1-picker-caret").first()
      caret.scrollIntoViewIfNeeded()
      caret.click()
      val popover = openPopoverLocator(page)
      popover.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE))
      popover
    }

    def closeOpenPopover(page: Page): Unit = {
      val popover = openPopoverLocator(page)
      if (popover.isVisible) {
        page.keyboard().press("Escape")
        popover.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN))
      }
    }

    def searchInput(popover: Locator): Locator =
      popover.locator(".fr-process-picker-search-input").first()

    def popoverItemLabels(popover: Locator): List[String] =
      popover.locator(".fr-process-picker-item .fr-process-picker-item-label").allInnerTexts().asScala.toList.map(_.trimAllToEmpty)

    def popoverItemWithText(popover: Locator, text: String): Locator =
      popover.locator(".fr-process-picker-item").filter(new Locator.FilterOptions().setHasText(text)).first()

    def pillLabels(page: Page, controlIdSuffix: String): List[String] =
      page.locator(s"[id$$='$controlIdSuffix'] .fr-pill-label").allInnerTexts().asScala.toList.map(_.trimAllToEmpty)

    def dataSelectedItemsAttr(page: Page, controlIdSuffix: String): String =
      Option(page.locator(s"[id$$='$controlIdSuffix'] [data-selected-items]").first().getAttribute("data-selected-items"))
        .getOrElse("[]")

    def suppressBeforeUnload(page: Page): Unit = {
      val _ = page.evaluate(
        """() => {
          |  window.addEventListener('beforeunload', e => e.stopImmediatePropagation(), true);
          |  window.onbeforeunload = null;
          |}""".stripMargin
      )
    }
  }
}
