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

import com.microsoft.playwright.{Download, Locator, Mouse, Page, Response}
import com.microsoft.playwright.options.{FilePayload, WaitForSelectorState}
import org.orbeon.fr.DockerSupport.eventually
import org.orbeon.oxf.externalcontext.Credentials
import org.orbeon.oxf.util.StringUtils.*

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Try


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

  /**
    * Read `window.location.href` over the Playwright wire protocol rather than `page.url()`,
    * ensuring Playwright Java's single-threaded connection pumps pending navigation events.
    */
  def liveUrl(page: Page): String =
    page.evaluate("() => window.location.href").asInstanceOf[String]

  def waitForUrlContaining(
    page     : Page,
    substring: String,
    timeout  : FiniteDuration = 15.seconds
  ): String =
    eventually(200.millis, timeout) {
      val current = liveUrl(page)
      assert(current.contains(substring), s"Expected URL `$current` to contain `$substring`")
      current
    }

  def waitForDownloadBytes(page: Page)(trigger: => Unit): (String, Array[Byte]) = {
    val download = page.waitForDownload(() => trigger)
    val path     = download.path()
    assert(path ne null, "Expected downloaded file path to be available")
    (download.suggestedFilename(), Files.readAllBytes(path))
  }

  def isPdfBytes(bytes: Array[Byte]): Boolean =
    (bytes ne null) &&
      bytes.length >= 5 &&
      bytes(0) == '%'.toByte &&
      bytes(1) == 'P'.toByte &&
      bytes(2) == 'D'.toByte &&
      bytes(3) == 'F'.toByte &&
      bytes(4) == '-'.toByte

  def isTiffBytes(bytes: Array[Byte]): Boolean =
    (bytes ne null) &&
      bytes.length >= 4 && (
        (bytes(0) == 'I'.toByte && bytes(1) == 'I'.toByte && bytes(2) == 0x2A.toByte && bytes(3) == 0x00.toByte) ||
        (bytes(0) == 'M'.toByte && bytes(1) == 'M'.toByte && bytes(2) == 0x00.toByte && bytes(3) == 0x2A.toByte)
      )

  /**
    * Capture the genuine `%PDF-` binary payload (plus HTTP URL / `Content-Disposition` metadata) produced by
    * Form Runner's `open-rendered-format(format = "pdf")` (`target="_blank"`, `disposition-type="inline"`).
    *
    * Works identically in headless and headed (`-Dorbeon.test.headless=false`) Chromium: in headed mode,
    * Chromium's built-in PDF Viewer extension intercepts the initial `http(s)://` `application/pdf` response
    * (replacing its `res.body()` with a 601-byte `<!doctype html>` wrapper while preserving its URL and
    * `Content-Disposition` headers) and then loads the actual `%PDF-` bytes in a follow-up `chrome-extension://`
    * `application/pdf` response.
    */
  def capturePdfResponse(page: Page, timeoutMs: Long = 60000L)(trigger: => Unit): (String, Array[Byte]) = {
    val context          = page.context()
    val pagesBefore      = context.pages().asScala.toSet
    val httpMetaRef      = new AtomicReference[Option[String]](None)
    val httpGetUrlAtRef  = new AtomicReference[Option[(String, Long)]](None)
    val pdfBytesRef      = new AtomicReference[Option[(String, Array[Byte])]](None)

    val responseListener: java.util.function.Consumer[Response] = { (res: Response) =>
      val ct = Option(res.headers().get("content-type")).getOrElse("").toLowerCase
      if (ct.contains("application/pdf")) {
        val url = res.url()
        if (url.startsWith("http://") || url.startsWith("https://")) {
          if (httpMetaRef.get().isEmpty) {
            val cd   = Option(res.headers().get("content-disposition")).getOrElse("")
            val meta = if (cd.nonEmpty) s"$url#$cd" else url
            httpMetaRef.compareAndSet(None, Some(meta))
          }
          if (res.request().method().equalsIgnoreCase("GET") && httpGetUrlAtRef.get().isEmpty)
            httpGetUrlAtRef.compareAndSet(None, Some((url, System.currentTimeMillis())))
        }
        if (pdfBytesRef.get().isEmpty) {
          Try(res.body()).toOption.filter(isPdfBytes).foreach { bytes =>
            pdfBytesRef.compareAndSet(None, Some((url, bytes)))
          }
        }
      }
    }
    val downloadListener: java.util.function.Consumer[Download] = { (dl: Download) =>
      if (pdfBytesRef.get().isEmpty) {
        Try(Option(dl.path()).map(Files.readAllBytes)).toOption.flatten.filter(isPdfBytes).foreach { bytes =>
          pdfBytesRef.compareAndSet(None, Some((s"${dl.url()}#${dl.suggestedFilename()}", bytes)))
        }
      }
    }
    val popupListener: java.util.function.Consumer[Page] = { (popup: Page) =>
      popup.onDownload(downloadListener)
    }

    context.onResponse(responseListener)
    context.onPage(popupListener)
    page.onDownload(downloadListener)
    try {
      trigger
      val deadline       = System.currentTimeMillis() + timeoutMs
      var triedApiGetUrl = false
      while (pdfBytesRef.get().isEmpty && System.currentTimeMillis() < deadline) {
        page.waitForTimeout(200.0)
        // In headed Chromium, `GET /fr/<app>/<form>/pdf/<docId>` opened in a popup tab is intercepted by the
        // PDF Viewer extension in a stream whose CDP `Network.getResponseBody` buffer is immediately evicted;
        // fetching that idempotent GET URL via the same authenticated `BrowserContext` retrieves the `%PDF-` bytes.
        if (! triedApiGetUrl && pdfBytesRef.get().isEmpty) {
          httpGetUrlAtRef.get().foreach { case (getUrl, seenAtMs) =>
            if (System.currentTimeMillis() - seenAtMs >= 1000L) {
              triedApiGetUrl = true
              Try(context.request().get(getUrl).body()).toOption.filter(isPdfBytes).foreach { bytes =>
                pdfBytesRef.compareAndSet(None, Some((getUrl, bytes)))
              }
            }
          }
        }
      }
      assert(pdfBytesRef.get().isDefined, "Timed out waiting for `%PDF-` response or download")
      val (fallbackMeta, bytes) = pdfBytesRef.get().get
      (httpMetaRef.get().getOrElse(fallbackMeta), bytes)
    } finally {
      context.offResponse(responseListener)
      context.offPage(popupListener)
      page.offDownload(downloadListener)
      context.pages().asScala.foreach { p =>
        if (! pagesBefore.contains(p) && ! p.isClosed)
          Try(p.close())
      }
    }
  }

  /**
    * Capture the binary `image/tiff` payload (plus HTTP URL / `Content-Disposition` or download filename metadata)
    * produced by Form Runner's `tiff` button (`open-rendered-format(format = "tiff")` or Summary `fr-summary-export`).
    */
  def captureTiffResponse(page: Page, timeoutMs: Long = 60000L)(trigger: => Unit): (String, Array[Byte]) = {
    val context      = page.context()
    val pagesBefore  = context.pages().asScala.toSet
    val httpMetaRef  = new AtomicReference[Option[String]](None)
    val tiffBytesRef = new AtomicReference[Option[(String, Array[Byte])]](None)

    val responseListener: java.util.function.Consumer[Response] = { (res: Response) =>
      val ct  = Option(res.headers().get("content-type")).getOrElse("").toLowerCase
      val url = res.url()
      if (ct.contains("image/tiff") || url.contains("/tiff")) {
        if ((url.startsWith("http://") || url.startsWith("https://")) && httpMetaRef.get().isEmpty) {
          val cd   = Option(res.headers().get("content-disposition")).getOrElse("")
          val meta = if (cd.nonEmpty) s"$url#$cd" else url
          httpMetaRef.compareAndSet(None, Some(meta))
        }
        if (tiffBytesRef.get().isEmpty) {
          Try(res.body()).toOption.filter(isTiffBytes).foreach { bytes =>
            tiffBytesRef.compareAndSet(None, Some((url, bytes)))
          }
        }
      }
    }
    val downloadListener: java.util.function.Consumer[Download] = { (dl: Download) =>
      if (tiffBytesRef.get().isEmpty) {
        Try(Option(dl.path()).map(Files.readAllBytes)).toOption.flatten.filter(isTiffBytes).foreach { bytes =>
          tiffBytesRef.compareAndSet(None, Some((s"${dl.url()}#${dl.suggestedFilename()}", bytes)))
        }
      }
    }
    val popupListener: java.util.function.Consumer[Page] = { (popup: Page) =>
      popup.onDownload(downloadListener)
    }

    context.onResponse(responseListener)
    context.onPage(popupListener)
    page.onDownload(downloadListener)
    try {
      trigger
      val deadline = System.currentTimeMillis() + timeoutMs
      while (tiffBytesRef.get().isEmpty && System.currentTimeMillis() < deadline)
        page.waitForTimeout(200.0)
      assert(tiffBytesRef.get().isDefined, "Timed out waiting for `image/tiff` response or download")
      val (fallbackMeta, bytes) = tiffBytesRef.get().get
      (httpMetaRef.get().getOrElse(fallbackMeta), bytes)
    } finally {
      context.offResponse(responseListener)
      context.offPage(popupListener)
      page.offDownload(downloadListener)
      context.pages().asScala.foreach { p =>
        if (! pagesBefore.contains(p) && ! p.isClosed)
          Try(p.close())
      }
    }
  }

  /**
    * Capture a file download triggered either directly on `page` or inside a `target="_blank"` (`show="new"`) popup tab
    * (e.g. Form Builder's `Excel Export` or Detail `excel-export`), closing any popup tab afterwards.
    */
  def capturePopupOrPageDownloadBytes(page: Page, timeoutMs: Long = 60000L)(trigger: => Unit): (String, Array[Byte]) = {
    val context     = page.context()
    val pagesBefore = context.pages().asScala.toSet
    val resultRef   = new AtomicReference[Option[(String, Array[Byte])]](None)

    val downloadListener: java.util.function.Consumer[Download] = { (dl: Download) =>
      if (resultRef.get().isEmpty) {
        Try(Option(dl.path()).map(Files.readAllBytes)).toOption.flatten.foreach { bytes =>
          resultRef.compareAndSet(None, Some((dl.suggestedFilename(), bytes)))
        }
      }
    }
    val popupListener: java.util.function.Consumer[Page] = { (popup: Page) =>
      popup.onDownload(downloadListener)
    }

    context.onPage(popupListener)
    page.onDownload(downloadListener)
    try {
      trigger
      val deadline = System.currentTimeMillis() + timeoutMs
      while (resultRef.get().isEmpty && System.currentTimeMillis() < deadline)
        page.waitForTimeout(200.0)
      assert(resultRef.get().isDefined, "Timed out waiting for page or popup download")
      resultRef.get().get
    } finally {
      context.offPage(popupListener)
      page.offDownload(downloadListener)
      context.pages().asScala.foreach { p =>
        if (! pagesBefore.contains(p) && ! p.isClosed)
          Try(p.close())
      }
    }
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

  /**
    * Draw a smooth multi-step curved stroke across a `<canvas>` element (e.g. `fr:handwritten-signature` or `fr:wpaint`).
    */
  def drawSmoothStrokeOnCanvas(
    page  : Page,
    canvas: Locator,
    steps : Int = 14
  ): Unit = {
    canvas.scrollIntoViewIfNeeded()
    val box = canvas.boundingBox()
    assert(box ne null, "Expected canvas boundingBox to be non-null")

    val startX = box.x + box.width  * 0.20
    val startY = box.y + box.height * 0.65
    val midX   = box.x + box.width  * 0.50
    val midY   = box.y + box.height * 0.30
    val endX   = box.x + box.width  * 0.80
    val endY   = box.y + box.height * 0.60

    page.mouse().move(startX, startY)
    page.mouse().down()
    try {
      page.mouse().move(midX, midY, new Mouse.MoveOptions().setSteps(steps / 2))
      page.mouse().move(endX, endY, new Mouse.MoveOptions().setSteps(steps / 2))
    } finally {
      page.mouse().up()
    }
  }
}

object SelectPickerSupport {

  import Private.*

  def singleTrigger(page: Page, controlIdSuffix: String): Locator =
    page.locator(scopedSelector(controlIdSuffix, ".fr-select1-picker-trigger")).first()

  def openPopoverLocator(page: Page): Locator =
    page.locator(".fr-select1-picker-popover:popover-open").first()

  def openSinglePopover(page: Page, trigger: Locator): Locator = {
    trigger.scrollIntoViewIfNeeded()
    trigger.click()
    PlaywrightLocatorSupport.waitForVisible(openPopoverLocator(page))
  }

  def openMultiPopover(page: Page, controlIdSuffix: String): Locator = {
    val caret = page.locator(scopedSelector(controlIdSuffix, ".fr-select1-picker-caret")).first()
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
    page.locator(scopedSelector(controlIdSuffix, ".fr-pill-label")).allInnerTexts().asScala.toList.map(_.trimAllToEmpty)

  def dataSelectedItemsAttr(page: Page, controlIdSuffix: String): String =
    Option(page.locator(scopedSelector(controlIdSuffix, "[data-selected-items]")).first().getAttribute("data-selected-items"))
      .getOrElse("[]")

  private object Private {
    def scopedSelector(controlIdSuffix: String, descendantSelector: String): String =
      s"[id$$='$controlIdSuffix'] $descendantSelector, [id*='${controlIdSuffix}⊙'] $descendantSelector"
  }
}

class FormBuilderPage(val page: Page, val ajaxServer: AjaxServer) {

  def switchToolboxTab(tabLabel: String): Unit =
    PlaywrightLocatorSupport.switchTabbableTab(page.locator("#fb-toolbox-tabs"), ajaxServer, tabLabel)

  def canvasCells: Locator =
    page.locator(".fb-body .fr-grid-td")

  // Offset away from center to avoid the centered empty-cell quick-insert '+' button (#8126) on empty cells
  def hoverCanvasCell(cellIndex: Int = 0): Locator = {
    val cell = canvasCells.nth(cellIndex)
    cell.hover(new Locator.HoverOptions().setPosition(5, 5))
    cell
  }

  // Click away from center to avoid the centered empty-cell quick-insert '+' button (#8126)
  def selectGridCell(cellIndex: Int = 0): Locator = {
    val cell = canvasCells.nth(cellIndex)
    cell.click(new Locator.ClickOptions().setPosition(5, 5))
    ajaxServer.waitForAllEventsProcessed()
    cell
  }

  def insertControlByTitle(controlTitle: String): Unit = {
    val btn = page.locator(s"#fb-toolbox-tabs button[title='$controlTitle'], #fb-toolbox-tabs button[data-orbeon-bs-original-title='$controlTitle']").first()
    PlaywrightLocatorSupport.waitForVisible(btn)
    btn.click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def openControlSettings(cellIndex: Int = 0): Locator = {
    // Non-empty cells have no `.fb-cell-quick-insert-btn`; hovering the cell center avoids any inline
    // `.fb-label-editor` input at the top-left, and `.fb-control-editor-right .fb-control-edit-details`
    // avoids bottom-docked toolbar buttons that can overlap `.fb-bottom` Undo/Redo toast messages.
    canvasCells.nth(cellIndex).hover()
    val editDetailsBtn = PlaywrightLocatorSupport.waitForVisible(page.locator(".fb-control-editor-right .fb-control-edit-details").first())
    editDetailsBtn.click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForVisible(page.locator("dialog.fb-dialog-control-settings[open]"))
  }

  def dismissItemsetsDialogIfOpen(): Unit = {
    val itemsetsDialog = page.locator("dialog.fb-dialog-itemsets[open]")
    if (itemsetsDialog.isVisible) {
      itemsetsDialog.locator("[id*='cancel-trigger'] button").first().click()
      ajaxServer.waitForAllEventsProcessed()
      PlaywrightLocatorSupport.waitForHidden(itemsetsDialog)
    }
  }

  def applyControlSettings(csDialog: Locator): Unit = {
    csDialog.locator("[id$='save-button'] button").first().click()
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
    switchToolboxTab("Advanced")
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
    val dlg = PlaywrightLocatorSupport.waitForVisible(page.locator("dialog#fb-publish-dialog[open]"))
    PlaywrightLocatorSupport.waitForVisible(dlg.locator("#fb-publish-publish button"))
    ajaxServer.waitForAllEventsProcessed()
    dlg
  }

  def insertNewSection(): Unit = {
    switchToolboxTab("Controls")
    page.locator("[id$='insert-new-section-trigger'] button").first().click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def insertNewGrid(): Unit = {
    switchToolboxTab("Controls")
    page.locator("[id$='insert-new-grid-trigger'] button").first().click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def insertNewRepeatedGrid(): Unit = {
    switchToolboxTab("Controls")
    page.locator("[id$='insert-new-repeated-grid-trigger'] button").first().click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def openEnclosingSectionSettings(): Locator = {
    page.locator("#fb-control-settings-toolbar .fb-toolbar-container-pill:has(.fb-toolbar-section-label) button").first().click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForVisible(page.locator("dialog[id*='dialog-container-settings'][open]"))
  }

  def openEnclosingRepeatedGridSettings(): Locator = {
    page.locator("#fb-control-settings-toolbar .fb-toolbar-container-pill:has(.fb-toolbar-grid-label) button").first().click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForVisible(page.locator("dialog[id*='dialog-container-settings'][open]"))
  }

  def applyContainerSettings(containerDialog: Locator): Unit = {
    containerDialog.locator("[id*='save-button'] button, .fr-dialog-buttons button:has-text('Apply')").first().click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForHidden(containerDialog)
  }

  def dismissFoundDocumentDialogIfOpen(): Unit = {
    val foundDocDialog = page.locator("dialog[id*='fr-found-document-dialog'][open]")
    if (foundDocDialog.isVisible) {
      foundDocDialog
        .locator(".xforms-case-selected button")
        .filter(new Locator.FilterOptions().setHasText("Start from scratch"))
        .first()
        .click()
      ajaxServer.waitForAllEventsProcessed()
      PlaywrightLocatorSupport.waitForHidden(foundDocDialog)
    }
  }

  def openEditSourceDialog(): Locator = {
    switchToolboxTab("Advanced")
    page.locator(".fb-edit-source-button button").first().click()
    ajaxServer.waitForAllEventsProcessed()
    val dlg = PlaywrightLocatorSupport.waitForVisible(page.locator("dialog.fb-edit-source-dialog[open]"))
    PlaywrightLocatorSupport.waitForVisible(dlg.locator(".CodeMirror"))
    dlg
  }

  def readEditSourceXml(editSourceDialog: Locator): String = {
    val _ = editSourceDialog
    page.evaluate(
      """() => {
        |  const cmEl = document.querySelector('dialog.fb-edit-source-dialog[open] .CodeMirror');
        |  return cmEl && cmEl.CodeMirror ? cmEl.CodeMirror.getValue() : '';
        |}""".stripMargin
    ).asInstanceOf[String]
  }

  def writeEditSourceXmlAndApply(editSourceDialog: Locator, newXml: String): Unit = {
    editSourceDialog.locator(".CodeMirror").first().click()
    page.evaluate(
      """(xml) => {
        |  const cmEl = document.querySelector('dialog.fb-edit-source-dialog[open] .CodeMirror');
        |  if (!cmEl || !cmEl.CodeMirror) throw new Error('CodeMirror instance not found in Edit Source dialog');
        |  const cm = cmEl.CodeMirror;
        |  cm.focus();
        |  cm.replaceRange(xml, { line: 0, ch: 0 }, { line: cm.lineCount(), ch: 0 }, '+input');
        |}""".stripMargin,
      newXml
    )
    // Click the dialog header to trigger a real browser `focusout` from `.xbl-fr-code-mirror`, flushing the value to XForms
    editSourceDialog.locator(".xxforms-dialog-head").first().click()
    ajaxServer.waitForAllEventsProcessed()

    val applyBtn = editSourceDialog.locator("[id*='apply-trigger'] button").first()
    applyBtn.click()
    ajaxServer.waitForAllEventsProcessed()

    // `dialog-edit-source.xbl` asks for a second click on Apply when non-blocking structure warnings are shown
    if (editSourceDialog.isVisible && editSourceDialog.locator(".fb-validation-error").count() == 0) {
      applyBtn.click()
      ajaxServer.waitForAllEventsProcessed()
    }
    PlaywrightLocatorSupport.waitForHidden(editSourceDialog)
  }

  def closeEditSourceCancel(editSourceDialog: Locator): Unit = {
    editSourceDialog.locator("[id*='cancel-trigger'] button, .fr-dialog-buttons button:has-text('Cancel')").first().click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForHidden(editSourceDialog)
  }

  def openControlOverviewDialog(): Locator = {
    page.locator("[id$='open-controls-trigger'] button").first().click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForVisible(page.locator("dialog.fb-dialog-controls[open]"))
  }

  def openFormSettingsDialog(): Locator = {
    page.locator("[id$='open-form-settings-trigger'] button").first().click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForVisible(page.locator("dialog.fb-dialog-form-settings[open]"))
  }

  def openHttpServicesDialog(): Locator = {
    switchToolboxTab("Advanced")
    page.locator("[id$='open-http-services-trigger'] button").first().click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForVisible(page.locator("dialog[id*='dialog-http-services'][open]"))
  }

  def openDatabaseServicesDialog(): Locator = {
    switchToolboxTab("Advanced")
    page.locator("[id$='open-database-services-trigger'] button").first().click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForVisible(page.locator("dialog#fb-database-service-dialog[open]"))
  }

  def openActionsDialog(): Locator = {
    switchToolboxTab("Advanced")
    page.locator("[id$='open-actions-trigger'] button").first().click()
    ajaxServer.waitForAllEventsProcessed()
    PlaywrightLocatorSupport.waitForVisible(page.locator("dialog#fb-action-dialog[open]"))
  }

  def undoButton: Locator =
    page.locator("#undo-trigger button").first()

  def redoButton: Locator =
    page.locator("#redo-trigger button").first()

  def clickUndo(): Unit = {
    undoButton.click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def clickRedo(): Unit = {
    redoButton.click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def clickCut(): Unit = {
    page.locator("#cut-trigger button").first().click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def clickCopy(): Unit = {
    page.locator("#copy-trigger button").first().click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def clickPaste(): Unit = {
    page.locator("#paste-trigger button").first().click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def saveFormDefinition(): Unit = {
    page.locator(".fr-buttons .fr-save-button button").first().click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def setTinyMceHtml(scope: Locator, htmlContent: String): Unit = {
    val editorDiv = PlaywrightLocatorSupport.waitForVisible(scope.locator(".xbl-fr-tinymce-div.mce-content-body").first())
    val divId     = editorDiv.getAttribute("id")
    assert((divId ne null) && divId.nonEmpty, "Expected `.xbl-fr-tinymce-div` to have a non-empty id")
    eventually(200.millis, 10.seconds) {
      val applied = page.evaluate(
        """([id, html]) => {
          |  const ed = window.hugerte && window.hugerte.get(id);
          |  if (!ed || !ed.initialized) return false;
          |  ed.setContent(html);
          |  ed.fire('blur');
          |  return true;
          |}""".stripMargin,
        java.util.Arrays.asList(divId, htmlContent)
      ).asInstanceOf[Boolean]
      assert(applied, s"Expected HugeRTE editor `$divId` to be initialized")
    }
    ajaxServer.waitForAllEventsProcessed()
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

  def inputByName(controlName: String): Locator =
    controlByName(controlName).locator("input, textarea").first()

  def fillInput(controlName: String, value: String): Unit = {
    val input = inputByName(controlName)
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
    page.locator(".xbl-fr-error-summary ol.fr-error-group > li")

  def errorSummaryItemsByLevel(level: String): Locator =
    page.locator(s".xbl-fr-error-summary ol.fr-error-group > li.fr-level-$level")

  def leaseTopBanner: Locator =
    page.locator(".xbl-fr-lease .fr-callout.fr-top-alert")

  def foundDocumentTopBanner: Locator =
    page.locator(".xbl-fr-found-document .fr-callout.fr-top-alert")

  def clickFoundDocumentAction(buttonLabel: String): Unit =
    foundDocumentTopBanner
      .locator(".xforms-case-selected button")
      .filter(new Locator.FilterOptions().setHasText(buttonLabel))
      .first()
      .click()
}

object FormRunnerPage {
  def apply(window: FormRunnerWindow): FormRunnerPage = new FormRunnerPage(window)
}

class WizardPage(val window: FormRunnerWindow) {

  def page: Page             = window.xformsWindow.page
  def ajaxServer: AjaxServer = window.xformsWindow.ajaxServer

  def tocEntries: Locator =
    page.locator(".fr-wizard-toc li")

  def selectTocSection(sectionTitle: String): Unit = {
    page.locator(".fr-wizard-toc button, .fr-wizard-toc a")
      .filter(new Locator.FilterOptions().setHasText(sectionTitle))
      .first()
      .click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def nextButton: Locator =
    page.locator(".fr-wizard-next button, .fr-buttons .fr-wizard-next-button button").first()

  def prevButton: Locator =
    page.locator(".fr-wizard-prev button, .fr-buttons .fr-wizard-prev-button button").first()

  def tocButtonForSection(sectionTitle: String): Locator =
    page.locator(".fr-wizard-toc button, .fr-wizard-toc a")
      .filter(new Locator.FilterOptions().setHasText(sectionTitle))
      .first()

  def clickNext(): Unit = {
    nextButton.click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def clickPrev(): Unit = {
    prevButton.click()
    ajaxServer.waitForAllEventsProcessed()
  }

  def activeSectionTitleText: String =
    page.locator(".fr-wizard-body .xforms-case-selected .fr-section-title").first().innerText().trimAllToEmpty
}

class SummaryPage(val xformsWindow: XFormsWindow) {

  def this(window: FormRunnerWindow) = this(window.xformsWindow)

  def page: Page             = xformsWindow.page
  def ajaxServer: AjaxServer = xformsWindow.ajaxServer

  def rows: Locator =
    page.locator(".fr-search-results.fr-table-frame tbody tr[class*='fr-summary-row-']")

  def resultsText: String =
    page.locator(".fr-search-results.fr-table-frame").first().innerText()

  def totalCountText: String =
    page.locator(".fr-search-count").first().innerText().trimAllToEmpty

  def pagingNumbersText: String =
    page.locator(".xbl-fr-pager li.fr-paging-numbers:not(.xforms-group-begin-end)").first().innerText().trimAllToEmpty

  def clickRowContaining(text: String): Unit =
    rows
      .filter(new Locator.FilterOptions().setHasText(text))
      .first()
      .locator("a.fr-summary-cell-link:visible")
      .first()
      .click()

  def selectRowContaining(text: String): Unit = {
    val checkbox =
      rows
        .filter(new Locator.FilterOptions().setHasText(text))
        .first()
        .locator("input[type='checkbox']")
        .first()
    if (! checkbox.isChecked) {
      checkbox.click()
      ajaxServer.waitForAllEventsProcessed()
    }
  }

  def searchFreeText(query: String): Unit = {
    val input = page.locator("[id$='fr-search-free-input'] input, .fr-search-free-input input").first()
    input.fill(query)
    input.blur()
    ajaxServer.waitForAllEventsProcessed()
    page.locator(".fr-search-button button").first().click()
    ajaxServer.waitForAllEventsProcessed()
  }
}

object SummaryPage {
  def apply(window: FormRunnerWindow): SummaryPage  = new SummaryPage(window)
  def apply(xformsWindow: XFormsWindow): SummaryPage = new SummaryPage(xformsWindow)
}

object RestSeedSupport {

  import Private.*

  case class SeedConstraint(
    id     : String,
    level  : String, // "error", "warning", or "info"
    xpath  : String,
    alertEn: String
  )

  case class SeedField(
    name        : String,
    labelEn     : String,
    labelFrOpt  : Option[String]       = None,
    required    : Boolean              = false,
    xsdTypeOpt  : Option[String]       = None,
    defaultValue: String               = "",
    inSummary   : Boolean              = true,
    constraints : List[SeedConstraint] = Nil
  )

  case class SeedSection(
    name       : String,
    labelEn    : String,
    labelFrOpt : Option[String]    = None,
    fields     : List[SeedField]   = Nil,
    subsections: List[SeedSection] = Nil,
    relevantOpt: Option[String]    = None
  )

  def putXml(
    serverUrl     : String,
    crudPath      : String,
    xmlBody       : String,
    formVersionOpt: Option[Int]         = None,
    credentialsOpt: Option[Credentials] = Some(TestCredentials.Admin)
  ): Int = {
    val builder = HttpRequest.newBuilder()
      .uri(URI.create(serverUrl + crudPath))
      .timeout(Duration.ofSeconds(30))
      .header("Content-Type", "application/xml; charset=utf-8")
      .PUT(HttpRequest.BodyPublishers.ofString(xmlBody))

    formVersionOpt.foreach(v => builder.header("Orbeon-Form-Definition-Version", v.toString))
    credentialsOpt.map(c => TestCredentials.toHeaderPair(c)).foreach { case (k, v) => builder.header(k, v) }

    newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.discarding()).statusCode()
  }

  def putBinary(
    serverUrl     : String,
    crudPath      : String,
    contentType   : String,
    bytes         : Array[Byte],
    formVersionOpt: Option[Int]         = None,
    credentialsOpt: Option[Credentials] = Some(TestCredentials.Admin)
  ): Int = {
    val builder = HttpRequest.newBuilder()
      .uri(URI.create(serverUrl + crudPath))
      .timeout(Duration.ofSeconds(30))
      .header("Content-Type", contentType)
      .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))

    formVersionOpt.foreach(v => builder.header("Orbeon-Form-Definition-Version", v.toString))
    credentialsOpt.map(c => TestCredentials.toHeaderPair(c)).foreach { case (k, v) => builder.header(k, v) }

    newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.discarding()).statusCode()
  }

  def getBytes(
    serverUrl     : String,
    pathAndQuery  : String,
    credentialsOpt: Option[Credentials] = Some(TestCredentials.Admin)
  ): (Int, String, Array[Byte]) = {
    val builder = HttpRequest.newBuilder()
      .uri(URI.create(serverUrl + pathAndQuery))
      .timeout(Duration.ofSeconds(60))
      .GET()

    credentialsOpt.map(c => TestCredentials.toHeaderPair(c)).foreach { case (k, v) => builder.header(k, v) }

    val response    = newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofByteArray())
    val contentType = response.headers().firstValue("Content-Type").orElse("")
    (response.statusCode(), contentType, response.body())
  }

  def getXml(
    serverUrl     : String,
    crudPath      : String,
    credentialsOpt: Option[Credentials] = Some(TestCredentials.Admin)
  ): (Int, String) = {
    val builder = HttpRequest.newBuilder()
      .uri(URI.create(serverUrl + crudPath))
      .timeout(Duration.ofSeconds(30))
      .GET()

    credentialsOpt.map(c => TestCredentials.toHeaderPair(c)).foreach { case (k, v) => builder.header(k, v) }

    val response = newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.ofString())
    (response.statusCode(), response.body())
  }

  def deleteResource(
    serverUrl     : String,
    crudPath      : String,
    formVersionOpt: Option[Int]         = None,
    credentialsOpt: Option[Credentials] = Some(TestCredentials.Admin)
  ): Int = {
    val builder = HttpRequest.newBuilder()
      .uri(URI.create(serverUrl + crudPath))
      .timeout(Duration.ofSeconds(30))
      .DELETE()

    formVersionOpt.foreach(v => builder.header("Orbeon-Form-Definition-Version", v.toString))
    credentialsOpt.map(c => TestCredentials.toHeaderPair(c)).foreach { case (k, v) => builder.header(k, v) }

    newHttpClient().send(builder.build(), HttpResponse.BodyHandlers.discarding()).statusCode()
  }

  def publishFormDefinition(
    serverUrl        : String,
    app              : String,
    form             : String,
    sections         : List[SeedSection],
    titleEn          : String,
    titleFrOpt       : Option[String] = None,
    permissionsXmlOpt: Option[String] = None,
    singleton        : Boolean        = false,
    wizard           : Boolean        = false,
    wizardSubsections: Boolean        = false,
    available        : Boolean        = true,
    formVersion      : Int            = 1
  ): Unit = {
    val xhtml = buildFormXhtml(
      app               = app,
      form              = form,
      sections          = sections,
      titleEn           = titleEn,
      titleFrOpt        = titleFrOpt,
      permissionsXmlOpt = permissionsXmlOpt,
      singleton         = singleton,
      wizard            = wizard,
      wizardSubsections = wizardSubsections,
      available         = available
    )
    val status = putXml(
      serverUrl      = serverUrl,
      crudPath       = s"/fr/service/persistence/crud/$app/$form/form/form.xhtml",
      xmlBody        = xhtml,
      formVersionOpt = Some(formVersion),
      credentialsOpt = Some(TestCredentials.Admin)
    )
    assert(status == 201 || status == 204, s"Expected 201 or 204 publishing `$app/$form`, got $status")
  }

  def publishRawFormDefinition(
    serverUrl  : String,
    app        : String,
    form       : String,
    xhtml      : String,
    formVersion: Int = 1
  ): Unit = {
    val status = putXml(
      serverUrl      = serverUrl,
      crudPath       = s"/fr/service/persistence/crud/$app/$form/form/form.xhtml",
      xmlBody        = xhtml,
      formVersionOpt = Some(formVersion),
      credentialsOpt = Some(TestCredentials.Admin)
    )
    assert(status == 201 || status == 204, s"Expected 201 or 204 publishing raw `$app/$form`, got $status")
  }

  def putFormData(
    serverUrl     : String,
    app           : String,
    form          : String,
    documentId    : String,
    dataXml       : String,
    formVersion   : Int                 = 1,
    isDraft       : Boolean             = false,
    credentialsOpt: Option[Credentials] = Some(TestCredentials.Admin)
  ): Int = {
    val segment = if (isDraft) "draft" else "data"
    putXml(
      serverUrl      = serverUrl,
      crudPath       = s"/fr/service/persistence/crud/$app/$form/$segment/$documentId/data.xml",
      xmlBody        = dataXml,
      formVersionOpt = Some(formVersion),
      credentialsOpt = credentialsOpt
    )
  }

  def seedFormData(
    serverUrl     : String,
    app           : String,
    form          : String,
    documentId    : String,
    sections      : List[SeedSection],
    values        : Map[String, String],
    formVersion   : Int                 = 1,
    isDraft       : Boolean             = false,
    credentialsOpt: Option[Credentials] = Some(TestCredentials.Admin)
  ): Int =
    putFormData(
      serverUrl      = serverUrl,
      app            = app,
      form           = form,
      documentId     = documentId,
      dataXml        = buildFormDataXml(sections, values),
      formVersion    = formVersion,
      isDraft        = isDraft,
      credentialsOpt = credentialsOpt
    )

  def buildFormDataXml(
    sections: List[SeedSection],
    values  : Map[String, String]
  ): String = {
    def renderDataSection(sec: SeedSection): String = {
      val fieldsXml = sec.fields.map { f =>
        val v = values.getOrElse(f.name, f.defaultValue)
        s"<${f.name}>${escapeXml(v)}</${f.name}>"
      }.mkString("\n")
      val subsXml = sec.subsections.map(renderDataSection).mkString("\n")
      s"""<${sec.name}>
         |$fieldsXml
         |$subsXml
         |</${sec.name}>""".stripMargin
    }

    s"""<?xml version="1.0" encoding="UTF-8"?>
       |<form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0">
       |${sections.map(renderDataSection).mkString("\n")}
       |</form>""".stripMargin
  }

  def deleteFormData(
    serverUrl     : String,
    app           : String,
    form          : String,
    documentId    : String,
    isDraft       : Boolean             = false,
    credentialsOpt: Option[Credentials] = Some(TestCredentials.Admin)
  ): Int = {
    val segment = if (isDraft) "draft" else "data"
    deleteResource(
      serverUrl      = serverUrl,
      crudPath       = s"/fr/service/persistence/crud/$app/$form/$segment/$documentId/data.xml",
      credentialsOpt = credentialsOpt
    )
  }

  private object Private {

    def newHttpClient(): HttpClient =
      HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(30))
        .build()

    def escapeXml(s: String): String =
      s.replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    def renderInstanceSection(sec: SeedSection): String = {
      val gridXml =
        if (sec.fields.nonEmpty) {
          val fieldsXml = sec.fields.map(f => s"<${f.name}>${escapeXml(f.defaultValue)}</${f.name}>").mkString("\n")
          s"""<${sec.name}-grid>
             |$fieldsXml
             |</${sec.name}-grid>""".stripMargin
        } else {
          ""
        }
      val subsXml = sec.subsections.map(renderInstanceSection).mkString("\n")
      s"""<${sec.name}>
         |$gridXml
         |$subsXml
         |</${sec.name}>""".stripMargin
    }

    def renderBindSection(sec: SeedSection): String = {
      val relevantAttr = sec.relevantOpt.map(r => s""" relevant="${escapeXml(r)}"""").getOrElse("")
      val gridBindXml  =
        if (sec.fields.nonEmpty) {
          val fieldBinds = sec.fields.map { f =>
            val reqAttr  = if (f.required) """ required="true()"""" else ""
            val typeAttr = f.xsdTypeOpt.map(t => s""" type="$t"""").getOrElse("")
            if (f.constraints.isEmpty) {
              s"""<xf:bind id="${f.name}-bind" name="${f.name}" ref="${f.name}"$reqAttr$typeAttr/>"""
            } else {
              val constraintsXml = f.constraints.map { c =>
                val levelAttr = if (c.level == "error") "" else s""" level="${c.level}""""
                s"""<xf:constraint id="${c.id}"$levelAttr value="${escapeXml(c.xpath)}"/>"""
              }.mkString("\n")
              s"""<xf:bind id="${f.name}-bind" name="${f.name}" ref="${f.name}"$reqAttr$typeAttr>
                 |$constraintsXml
                 |</xf:bind>""".stripMargin
            }
          }.mkString("\n")
          s"""<xf:bind id="${sec.name}-grid-bind" name="${sec.name}-grid" ref="${sec.name}-grid">
             |$fieldBinds
             |</xf:bind>""".stripMargin
        } else {
          ""
        }
      val subBindsXml = sec.subsections.map(renderBindSection).mkString("\n")
      s"""<xf:bind id="${sec.name}-bind" name="${sec.name}" ref="${sec.name}"$relevantAttr>
         |$gridBindXml
         |$subBindsXml
         |</xf:bind>""".stripMargin
    }

    def collectAllSections(sections: List[SeedSection]): List[SeedSection] =
      sections.flatMap(s => s :: collectAllSections(s.subsections))

    def renderBodySection(sec: SeedSection): String = {
      val gridBodyXml =
        if (sec.fields.nonEmpty) {
          val cellsXml = sec.fields.zipWithIndex.map { case (f, idx) =>
            val y        = idx + 1
            val indexXml = if (f.inSummary) "<fr:index><fr:summary-show/></fr:index>" else ""
            val alertsXml =
              if (f.constraints.isEmpty) {
                """<xf:alert ref="$fr-resources/detail/labels/alert"/>"""
              } else {
                f.constraints.zipWithIndex.map { case (c, cIdx) =>
                  s"""<xf:alert ref="$$form-resources/${f.name}/alert[${cIdx + 1}]" validation="${c.id}"/>"""
                }.mkString("\n") + "\n<xf:alert ref=\"$fr-resources/detail/labels/alert\"/>"
              }
            s"""<fr:c x="1" y="$y" w="12">
               |  <xf:input id="${f.name}-control" bind="${f.name}-bind">
               |    $indexXml
               |    <xf:label ref="$$form-resources/${f.name}/label"/>
               |    <xf:hint ref="$$form-resources/${f.name}/hint"/>
               |    $alertsXml
               |  </xf:input>
               |</fr:c>""".stripMargin
          }.mkString("\n")
          s"""<fr:grid id="${sec.name}-grid-grid" bind="${sec.name}-grid-bind">
             |$cellsXml
             |</fr:grid>""".stripMargin
        } else {
          ""
        }
      val subsBodyXml = sec.subsections.map(renderBodySection).mkString("\n")
      s"""<fr:section id="${sec.name}-section" bind="${sec.name}-bind">
         |  <xf:label ref="$$form-resources/${sec.name}/label"/>
         |  $gridBodyXml
         |  $subsBodyXml
         |</fr:section>""".stripMargin
    }

    def renderResourcesForLang(sections: List[SeedSection], isFrench: Boolean): String = {
      val allSecs = collectAllSections(sections)
      val secRes  = allSecs.map { s =>
        val lbl = if (isFrench) s.labelFrOpt.getOrElse(s.labelEn) else s.labelEn
        s"""<${s.name}><label>${escapeXml(lbl)}</label></${s.name}>"""
      }.mkString("\n")
      val fieldRes = allSecs.flatMap(_.fields).map { f =>
        val lbl = if (isFrench) f.labelFrOpt.getOrElse(f.labelEn) else f.labelEn
        val alerts =
          if (f.constraints.isEmpty) "<alert/>"
          else f.constraints.map(c => s"<alert>${escapeXml(c.alertEn)}</alert>").mkString("\n")
        s"""<${f.name}>
           |  <label>${escapeXml(lbl)}</label>
           |  <hint/>
           |  $alerts
           |</${f.name}>""".stripMargin
      }.mkString("\n")
      s"$secRes\n$fieldRes"
    }

    def renderMigrationsJson(sections: List[SeedSection], parentPath: List[String] = Nil): List[String] =
      sections.flatMap { sec =>
        val currentPath = parentPath :+ sec.name
        val selfMigrationOpt =
          if (sec.fields.nonEmpty) {
            val containerPathJson = currentPath.map(p => s"""{"value":"$p"}""").mkString(",")
            val contentJson       = sec.fields.map(f => s"""{"value":"${f.name}"}""").mkString(",")
            Some(
              s"""{"containerPath":[$containerPathJson],"newGridElem":{"value":"${sec.name}-grid"},"afterElem":null,"content":[$contentJson],"topLevel":true}"""
            )
          } else {
            None
          }
        selfMigrationOpt.toList ++ renderMigrationsJson(sec.subsections, currentPath)
      }

    def buildFormXhtml(
      app              : String,
      form             : String,
      sections         : List[SeedSection],
      titleEn          : String,
      titleFrOpt       : Option[String],
      permissionsXmlOpt: Option[String],
      singleton        : Boolean,
      wizard           : Boolean,
      wizardSubsections: Boolean,
      available        : Boolean
    ): String = {
      val instanceSectionsXml = sections.map(renderInstanceSection).mkString("\n")
      val bindSectionsXml     = sections.map(renderBindSection).mkString("\n")
      val bodySectionsXml     = sections.map(renderBodySection).mkString("\n")
      val enResourcesXml      = renderResourcesForLang(sections, isFrench = false)
      val frResourceBlock     = titleFrOpt.map { _ =>
        s"""<resource xml:lang="fr">
           |${renderResourcesForLang(sections, isFrench = true)}
           |</resource>""".stripMargin
      }.getOrElse("")
      val frTitleXml          = titleFrOpt.map(t => s"""<title xml:lang="fr">${escapeXml(t)}</title>""").getOrElse("")
      val permissionsXml      = permissionsXmlOpt.getOrElse("")
      val singletonXml        = if (singleton) "<singleton>true</singleton>" else ""
      val wizardXml           =
        if (wizard) {
          val subXml = if (wizardSubsections) "<wizard-subsections-nav>true</wizard-subsections-nav><wizard-subsections-toc>all</wizard-subsections-toc>" else ""
          s"<wizard>true</wizard><wizard-section-status>true</wizard-section-status>$subXml"
        } else {
          ""
        }
      val availableXml        = if (available) "" else "<available>false</available>"
      val migrationEntries    = renderMigrationsJson(sections)
      val migrationXml        =
        if (migrationEntries.nonEmpty)
          s"""<migration version="2019.1.0">${escapeXml(s"""{"migrations":[${migrationEntries.mkString(",")}]}""")}</migration>"""
        else
          ""

      s"""<?xml version="1.0" encoding="UTF-8"?>
         |<xh:html
         |    xmlns:xh="http://www.w3.org/1999/xhtml"
         |    xmlns:xf="http://www.w3.org/2002/xforms"
         |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
         |    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         |    xmlns:ev="http://www.w3.org/2001/xml-events"
         |    xmlns:xi="http://www.w3.org/2001/XInclude"
         |    xmlns:xxi="http://orbeon.org/oxf/xml/xinclude"
         |    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
         |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
         |    xmlns:fb="http://orbeon.org/oxf/xml/form-builder">
         |  <xh:head>
         |    <xh:title>${escapeXml(titleEn)}</xh:title>
         |    <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
         |      <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
         |        <form>
         |          $instanceSectionsXml
         |        </form>
         |      </xf:instance>
         |      <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
         |        $bindSectionsXml
         |      </xf:bind>
         |      <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
         |        <metadata>
         |          <application-name>${escapeXml(app)}</application-name>
         |          <form-name>${escapeXml(form)}</form-name>
         |          <title xml:lang="en">${escapeXml(titleEn)}</title>
         |          $frTitleXml
         |          <created-with-version>2026.1-SNAPSHOT PE</created-with-version>
         |          $availableXml
         |          $singletonXml
         |          $wizardXml
         |          $permissionsXml
         |          $migrationXml
         |        </metadata>
         |      </xf:instance>
         |      <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
         |        <attachments/>
         |      </xf:instance>
         |      <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
         |        <resources>
         |          <resource xml:lang="en">
         |            $enResourcesXml
         |          </resource>
         |          $frResourceBlock
         |        </resources>
         |      </xf:instance>
         |    </xf:model>
         |  </xh:head>
         |  <xh:body>
         |    <fr:view>
         |      <fr:body>
         |        $bodySectionsXml
         |      </fr:body>
         |    </fr:view>
         |  </xh:body>
         |</xh:html>""".stripMargin
    }
  }
}
