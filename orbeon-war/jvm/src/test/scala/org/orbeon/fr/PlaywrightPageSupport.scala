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
package org.orbeon.fr

import com.microsoft.playwright.{Locator, Mouse, Page}
import com.microsoft.playwright.options.{FilePayload, WaitForSelectorState}
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.oxf.externalcontext.Credentials
import org.orbeon.oxf.util.StringUtils.*

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.Files
import java.time.Duration
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*


object PlaywrightLocatorSupport {

  def hasClass(locator: Locator, className: String): Boolean =
    Option(locator.getAttribute("class"))
      .exists(_.splitTo[Set]().contains(className))

  def waitForVisible(locator: Locator, timeoutMsOpt: Option[Double] = None): Locator = {
    val opts = new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE)
    timeoutMsOpt.foreach(opts.setTimeout)
    locator.waitFor(opts)
    locator
  }

  def waitForHidden(locator: Locator, timeoutMsOpt: Option[Double] = None): Unit = {
    val opts = new Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN)
    timeoutMsOpt.foreach(opts.setTimeout)
    locator.waitFor(opts)
  }

  def switchTabbableTab(tabbableRoot: Locator, ajaxServer: AjaxServer, tabLabel: String): Unit = {
    val liLocator = tabbableRoot
      .locator(".nav-tabs > li")
      .filter(new Locator.FilterOptions().setHasText(tabLabel))
      .first()
    val aLocator = liLocator.locator("a[data-toggle='tabbable']")

    eventually(200.millis, 10.seconds) {
      if (! hasClass(liLocator, "active")) {
        aLocator.click()
        ajaxServer.waitForAllEventsProcessed()
      }
      assert(hasClass(liLocator, "active"), s"Expected tab `$tabLabel` to become active")
    }
  }

  // Multipart uploads run asynchronously via `/xforms-server-upload` before firing `xxforms-upload-done`
  def uploadMultipartPayload(
    fileInput        : Locator,
    payload          : FilePayload,
    ajaxServer       : AjaxServer,
    timeout          : FiniteDuration = 30.seconds
  )(
    assertUploadReady: => Unit
  ): Unit = {
    fileInput.setInputFiles(payload)
    eventually(200.millis, timeout) {
      assertUploadReady
    }
    ajaxServer.waitForAllEventsProcessed()
  }

  def suppressBeforeUnload(page: Page): Unit = {
    val _ = page.evaluate(
      """() => {
        |  window.addEventListener('beforeunload', e => e.stopImmediatePropagation(), true);
        |  window.onbeforeunload = null;
        |}""".stripMargin
    )
  }

  def assertNoXFormsErrorDialog(page: Page): Unit =
    assert(page.locator("dialog.xforms-error-panel[open]").count() == 0)

  def waitForDownloadBytes(page: Page)(trigger: => Unit): (String, Array[Byte]) = {
    val download = page.waitForDownload(() => trigger)
    val path     = download.path()
    assert(path ne null, "Expected downloaded file path to be available")
    (download.suggestedFilename(), Files.readAllBytes(path))
  }

  /**
    * Simulate realistic multi-step human pointer movement for `DropIndicatorDnD` interactions,
    * allowing optional mid-drag assertions (e.g. `.fr-dnd-source`, `.fr-dnd-drop-indicator-line`)
    * before releasing the pointer.
    */
  def dragWithSteps(
    page      : Page,
    source    : Locator,
    targetX   : Double,
    targetY   : Double,
    steps     : Int    = 15
  )(
    beforeDrop: => Unit = ()
  ): Unit = {
    source.scrollIntoViewIfNeeded()
    val box = source.boundingBox()
    assert(box ne null, "Expected drag source boundingBox to be non-null")

    val startX = box.x + box.width  / 2.0
    val startY = box.y + box.height / 2.0

    page.mouse().move(startX, startY)
    page.mouse().down()
    try {
      page.mouse().move(targetX, targetY, new Mouse.MoveOptions().setSteps(steps))
      beforeDrop
    } finally {
      page.mouse().up()
    }
  }
}

object SelectPickerSupport {

  def singleTrigger(page: Page, controlIdSuffix: String): Locator =
    page.locator(s"[id$$='$controlIdSuffix'] .fr-select1-picker-trigger").first()

  def openPopoverLocator(page: Page): Locator =
    page.locator(".fr-select1-picker-popover:popover-open").first()

  def openSinglePopover(page: Page, trigger: Locator): Locator = {
    trigger.scrollIntoViewIfNeeded()
    trigger.click()
    PlaywrightLocatorSupport.waitForVisible(openPopoverLocator(page))
  }

  def openMultiPopover(page: Page, controlIdSuffix: String): Locator = {
    val caret = page.locator(s"[id$$='$controlIdSuffix'] .fr-select1-picker-caret").first()
    caret.scrollIntoViewIfNeeded()
    caret.click()
    PlaywrightLocatorSupport.waitForVisible(openPopoverLocator(page))
  }

  def closeOpenPopover(page: Page): Unit = {
    val popover = openPopoverLocator(page)
    if (popover.isVisible) {
      page.keyboard().press("Escape")
      PlaywrightLocatorSupport.waitForHidden(popover)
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
}

class FormBuilderPage(val page: Page, val ajaxServer: AjaxServer) {

  def switchToolboxTab(tabLabel: String): Unit =
    PlaywrightLocatorSupport.switchTabbableTab(page.locator("#fb-toolbox-tabs"), ajaxServer, tabLabel)

  // Click away from center to avoid the centered empty-cell quick-insert '+' button (#8126)
  def selectGridCell(cellIndex: Int = 0): Locator = {
    val cell = page.locator(".fr-grid-td").nth(cellIndex)
    cell.click(new Locator.ClickOptions().setPosition(5, 5))
    ajaxServer.waitForAllEventsProcessed()
    cell
  }

  def insertControlByTitle(controlTitle: String): Unit = {
    val btn = page.locator(s"#fb-toolbox-tabs button[title='$controlTitle']")
    PlaywrightLocatorSupport.waitForVisible(btn)
    btn.click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def openControlSettings(cellIndex: Int = 0): Locator = {
    page.locator(".fr-grid-td").nth(cellIndex).hover()
    page.locator(".fb-control-editor-left .fa-cog, [title*='Control Settings']").first().click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForVisible(page.locator("dialog.fb-dialog-control-settings[open]"))
  }

  def applyControlSettings(csDialog: Locator): Unit = {
    csDialog.locator(".fr-dialog-buttons button:has-text('Apply')").first().click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForHidden(csDialog)
  }

  def cancelControlSettings(csDialog: Locator): Unit = {
    csDialog.locator(".fr-dialog-buttons a:has-text('Cancel'), .fr-dialog-buttons button:has-text('Cancel')").first().click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForHidden(csDialog)
  }

  def openSchemaDialog(): Locator = {
    page.locator(".fb-schema-toolbox-button button").click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForVisible(page.locator("#fb-schema-upload-dialog"))
  }

  def openPdfDialog(): Locator = {
    page.locator(".fb-pdf-toolbox-button button").click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForVisible(page.locator("dialog.fb-pdf-dialog[open]"))
  }

  def openCheckFormDialog(): Locator = {
    page.locator(".fb-check-form-button button").click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForVisible(page.locator("#fb-check-form-dialog"))
  }

  def closeCheckFormDialog(checkDialog: Locator): Unit = {
    checkDialog.locator("#fb-check-form-close button").click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForHidden(checkDialog)
  }

  def openPublishDialog(): Locator = {
    page.locator(".fr-publish-button button").first().click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForVisible(page.locator("dialog#fb-publish-dialog[open]"))
  }
}

object FormBuilderPage {
  def apply(window: FormRunnerWindow): FormBuilderPage =
    new FormBuilderPage(window.xformsWindow.page, window.xformsWindow.ajaxServer)
}

class FormRunnerPage(val window: FormRunnerWindow) {

  def page: Page             = window.xformsWindow.page
  def ajaxServer: AjaxServer = window.xformsWindow.ajaxServer

  def controlByName(controlName: String): Locator =
    page.locator(s"[id$$='$controlName-control']").first()

  def fillInput(controlName: String, value: String): Unit = {
    val input = controlByName(controlName).locator("input, textarea").first()
    input.fill(value)
    input.blur()
    ajaxServer.waitForAllEventsProcessed()
  }

  def clickProcessButtonByLabel(label: String): Unit = {
    page.locator(".fr-buttons button").filter(new Locator.FilterOptions().setHasText(label)).first().click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def clickProcessButtonByClass(buttonClassName: String): Unit = {
    page.locator(s".fr-buttons .$buttonClassName button").first().click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def errorSummaryItems: Locator =
    page.locator(".fr-error-summary .fr-error-list li")
}

class WizardPage(val window: FormRunnerWindow) {

  def page: Page             = window.xformsWindow.page
  def ajaxServer: AjaxServer = window.xformsWindow.ajaxServer

  def selectTocSection(sectionTitle: String): Unit = {
    page.locator(".fr-wizard-toc button.btn-link")
      .filter(new Locator.FilterOptions().setHasText(sectionTitle))
      .first()
      .click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def clickNext(): Unit = {
    page.locator(".fr-wizard-next button").first().click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def clickPrev(): Unit = {
    page.locator(".fr-wizard-prev button").first().click()
    ajaxServer.waitForAllEventsProcessed()
  }
}

class SummaryPage(val window: FormRunnerWindow) {

  def page: Page             = window.xformsWindow.page
  def ajaxServer: AjaxServer = window.xformsWindow.ajaxServer

  def rows: Locator =
    page.locator(".fr-summary-table-div tbody tr")

  def searchFreeText(query: String): Unit = {
    val input = page.locator(".fr-search-free input").first()
    input.fill(query)
    page.locator(".fr-search-button button").first().click()
    ajaxServer.waitForAllEventsProcessed()
  }
}

object RestSeedSupport {

  def putXml(
    serverUrl     : String,
    crudPath      : String,
    xmlBody       : String,
    formVersionOpt: Option[Int]         = None,
    credentialsOpt: Option[Credentials] = Some(TestCredentials.Admin)
  ): Int = {
    val client = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(30))
      .build()

    val builder = HttpRequest.newBuilder()
      .uri(URI.create(serverUrl + crudPath))
      .timeout(Duration.ofSeconds(30))
      .header("Content-Type", "application/xml; charset=utf-8")
      .PUT(HttpRequest.BodyPublishers.ofString(xmlBody))

    formVersionOpt.foreach(v => builder.header("Orbeon-Form-Definition-Version", v.toString))
    credentialsOpt.map(c => TestCredentials.toHeaderPair(c)).foreach { case (k, v) => builder.header(k, v) }

    client.send(builder.build(), HttpResponse.BodyHandlers.discarding()).statusCode()
  }
}
