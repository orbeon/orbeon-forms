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
package org.orbeon.fr

import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.CleanDocumentBody
import org.scalajs.dom
import org.scalajs.dom.html
import org.scalatest.funspec.AnyFunSpecLike

import scala.scalajs.js


class SearchResultsTableSupportTest extends AnyFunSpecLike with CleanDocumentBody {

  private def mockRect(elem: dom.Element, width: Double, height: Double = 32.0): Unit =
    elem.asInstanceOf[js.Dynamic].getBoundingClientRect = () =>
      js.Dynamic.literal(
        width  = width,
        height = height,
        top    = 0.0,
        left   = 0.0,
        right  = width,
        bottom = height
      )

  private def defineNumericProp(elem: dom.Element, prop: String, value: Int): Unit =
    js.Object.defineProperty(
      elem.asInstanceOf[js.Object],
      prop,
      js.Dynamic.literal(
        value        = value,
        configurable = true
      ).asInstanceOf[js.PropertyDescriptor]
    )

  private def buildSummaryDom(wrapperWidth: Int = 1200): (html.Element, html.Element) = {
    SearchResultsTableSupport.resetAllStates()
    dom.window.sessionStorage.clear()
    dom.document.body.innerHTML =
      """<form class="xforms-form">
        |  <div class="fr-dynamic">
        |    <div class="fr-search-results fr-table-frame" tabindex="0" role="region" aria-label="Summary">
        |      <table class="table table-condensed">
        |        <thead>
        |          <tr>
        |            <th class="fr-repeat-selection-checkbox" scope="col"></th>
        |            <th class="fr-repeat-labels xforms-hidden" scope="col"></th>
        |            <th class="xforms-repeat-begin-end" style="display: none;"></th>
        |            <th id="th-created" class="fr-created" scope="col">
        |              <span class="fr-sortable-th">
        |                <button class="btn-link" type="button">
        |                  <span class="xforms-output"><output class="xforms-output-output">Created</output></span>
        |                  <span class="caret-container hover-caret" aria-hidden="true">▼</span>
        |                </button>
        |              </span>
        |            </th>
        |            <th id="th-modified" class="fr-last-modified" scope="col" aria-sort="descending">
        |              <span class="fr-sortable-th">
        |                <button class="btn-link" type="button">
        |                  <span class="xforms-output"><output class="xforms-output-output">Modified</output></span>
        |                  <span class="caret-container active-caret" aria-hidden="true">▼</span>
        |                </button>
        |              </span>
        |            </th>
        |            <th id="th-app" scope="col">
        |              <span class="fr-sortable-th">
        |                <button class="btn-link" type="button">
        |                  <span class="xforms-output"><output class="xforms-output-output">Application Name</output></span>
        |                  <span class="caret-container hover-caret" aria-hidden="true">▲</span>
        |                </button>
        |              </span>
        |            </th>
        |            <th id="th-form" scope="col">
        |              <span class="fr-sortable-th">
        |                <button class="btn-link" type="button">
        |                  <span class="xforms-output"><output class="xforms-output-output">Form Name</output></span>
        |                  <span class="caret-container hover-caret" aria-hidden="true">▲</span>
        |                </button>
        |              </span>
        |            </th>
        |            <th id="th-empty" scope="col">
        |              <span class="fr-sortable-th">
        |                <button class="btn-link" type="button">
        |                  <span class="xforms-output"><output class="xforms-output-output">Ref</output></span>
        |                  <span class="caret-container hover-caret" aria-hidden="true">▲</span>
        |                </button>
        |              </span>
        |            </th>
        |            <th id="th-title" scope="col">
        |              <span class="fr-sortable-th">
        |                <button class="btn-link" type="button">
        |                  <span class="xforms-output"><output class="xforms-output-output">Form Title</output></span>
        |                  <span class="caret-container hover-caret" aria-hidden="true">▲</span>
        |                </button>
        |              </span>
        |            </th>
        |          </tr>
        |        </thead>
        |        <tbody>
        |          <tr>
        |            <td class="fr-repeat-selection-checkbox"><input type="checkbox"/></td>
        |            <td class="fr-repeat-labels xforms-hidden"></td>
        |            <td class="fr-created" style="padding-left: 10px; padding-right: 10px;">
        |              <a href="/fr/orbeon/bookshelf/edit/1" class="fr-summary-cell-link"><span class="xforms-output">09/13/22</span></a>
        |            </td>
        |            <td class="fr-modified">
        |              <a href="/fr/orbeon/bookshelf/edit/1" class="fr-summary-cell-link"><span class="xforms-output">6:41 pm</span></a>
        |            </td>
        |            <td class="fr-td">
        |              <a href="/fr/orbeon/bookshelf/edit/1" class="fr-summary-cell-link"></a>
        |              <div class="fr-summary-cell-value"><span>orbeon-features</span></div>
        |            </td>
        |            <td class="fr-td">
        |              <a href="/fr/orbeon/bookshelf/edit/1" class="fr-summary-cell-link"></a>
        |              <div class="fr-summary-cell-value"><span>emergency-medical-consent</span></div>
        |            </td>
        |            <td class="fr-td">
        |              <a href="/fr/orbeon/bookshelf/edit/1" class="fr-summary-cell-link"></a>
        |              <div class="fr-summary-cell-value"><span></span></div>
        |            </td>
        |            <td class="fr-td">
        |              <a href="/fr/orbeon/bookshelf/edit/1" class="fr-summary-cell-link"></a>
        |              <div class="fr-summary-cell-value"><span>Orbeon Demo: Consent for Emergency Medical Treatment</span></div>
        |            </td>
        |          </tr>
        |        </tbody>
        |      </table>
        |    </div>
        |  </div>
        |</form>""".stripMargin
    dom.document.body.className = "orbeon"

    val wrapper = dom.document.querySelectorT(".fr-search-results")
    val table   = dom.document.querySelectorT(".fr-search-results table")
    defineNumericProp(wrapper, "clientWidth", wrapperWidth)

    mockRect(table.querySelectorT(".fr-repeat-selection-checkbox"), 32.0)
    mockRect(table.querySelectorT("#th-created"),  92.0)
    mockRect(table.querySelectorT("#th-modified"), 88.0)
    mockRect(table.querySelectorT("#th-app"),      140.0)
    mockRect(table.querySelectorT("#th-form"),     210.0)
    mockRect(table.querySelectorT("#th-empty"),    52.0)
    mockRect(table.querySelectorT("#th-title"),    340.0)

    (wrapper, table)
  }

  private def publishedFormsMarkup(
    appName     : String  = "orbeon",
    formName    : String  = "bookshelf",
    title       : String  = "Orbeon Demo: Bookshelf",
    linked      : Boolean = true,
    showNewBtn  : Boolean = true
  ): String = {
    val linkClass = if (linked) "" else "xforms-hidden"
    val spanClass = if (linked) "xforms-hidden" else ""
    val newClass  = if (showNewBtn) "fr-row-action fr-row-action-new" else "fr-row-action fr-row-action-new xforms-hidden"
    s"""<div class="fr-search-results fr-table-frame" role="region" aria-label="Published Forms">
       |  <table class="fr-forms-table table table-condensed">
       |    <thead>
       |      <tr>
       |        <th id="th-title" class="fr-title" scope="col">
       |          <span class="fr-sortable-th">
       |            <button class="btn-link" type="button">
       |              <span class="xforms-output"><output class="xforms-output-output">Form Title</output></span>
       |              <span class="caret-container hover-caret" aria-hidden="true">▲</span>
       |            </button>
       |          </span>
       |        </th>
       |        <th id="th-app" class="fr-application-name" scope="col">
       |          <span class="fr-sortable-th">
       |            <button class="btn-link" type="button">
       |              <span class="xforms-output"><output class="xforms-output-output">Application Name</output></span>
       |              <span class="caret-container hover-caret" aria-hidden="true">▲</span>
       |            </button>
       |          </span>
       |        </th>
       |        <th id="th-form" class="fr-form-name" scope="col">
       |          <span class="fr-sortable-th">
       |            <button class="btn-link" type="button">
       |              <span class="xforms-output"><output class="xforms-output-output">Form Name</output></span>
       |              <span class="caret-container hover-caret" aria-hidden="true">▲</span>
       |            </button>
       |          </span>
       |        </th>
       |        <th id="th-version" class="fr-version" scope="col">
       |          <span class="fr-sortable-th">
       |            <button class="btn-link" type="button">
       |              <span class="xforms-output"><output class="xforms-output-output">Version</output></span>
       |              <span class="caret-container hover-caret" aria-hidden="true">▲</span>
       |            </button>
       |          </span>
       |        </th>
       |        <th id="th-modified" class="fr-last-modified" scope="col" aria-sort="descending">
       |          <span class="fr-sortable-th">
       |            <button class="btn-link" type="button">
       |              <span class="xforms-output"><output class="xforms-output-output">Modified</output></span>
       |              <span class="caret-container active-caret" aria-hidden="true">▼</span>
       |            </button>
       |          </span>
       |        </th>
       |        <th id="th-actions" class="fr-form-actions" scope="col">
       |          <span class="xforms-hidden">Operation</span>
       |        </th>
       |      </tr>
       |    </thead>
       |    <tbody>
       |      <tr>
       |        <td class="fr-title" style="padding: 0;">
       |          <a href="/fr/$appName/$formName/summary" class="$linkClass" style="padding-left: 16px; padding-right: 16px;">
       |            <span class="xforms-output"><output class="xforms-output-output">$title</output></span>
       |          </a>
       |          <span class="xforms-output $spanClass"><output class="xforms-output-output">$title</output></span>
       |        </td>
       |        <td class="fr-application-name" style="padding-left: 16px; padding-right: 16px;">
       |          <span class="xforms-trigger fr-table-pill fr-app-pill fr-pill-neutral">
       |            <button class="btn-link" type="button"><span class="xforms-output">$appName</span></button>
       |          </span>
       |        </td>
       |        <td class="fr-form-name" style="padding: 0;">
       |          <a href="/fr/$appName/$formName/summary" class="$linkClass" style="padding-left: 16px; padding-right: 16px;">
       |            <span class="fr-form-slug"><span class="xforms-output">$formName</span></span>
       |          </a>
       |          <span class="fr-form-slug $spanClass"><span class="xforms-output">$formName</span></span>
       |        </td>
       |        <td class="fr-version" style="padding-left: 16px; padding-right: 16px;">
       |          <span class="xforms-trigger fr-table-pill fr-version-badge fr-pill-neutral">
       |            <button class="btn-link" type="button"><span class="xforms-output">v1</span></button>
       |          </span>
       |        </td>
       |        <td class="fr-modified" style="padding: 0;">
       |          <a href="/fr/$appName/$formName/summary" class="$linkClass" style="padding-left: 16px; padding-right: 16px;">
       |            <span class="xforms-output">6:41 pm</span>
       |          </a>
       |        </td>
       |        <td class="fr-form-actions" style="padding-left: 16px; padding-right: 16px;">
       |          <div class="fr-row-actions">
       |            <a href="/fr/$appName/$formName/new" class="$newClass"><span>New</span></a>
       |            <a href="/fr/$appName/$formName/summary" class="fr-row-action fr-row-action-summary"><span>Summary</span></a>
       |          </div>
       |        </td>
       |      </tr>
       |    </tbody>
       |  </table>
       |</div>""".stripMargin
  }

  private def buildPublishedFormsDom(
    wrapperWidth : Int     = 1300,
    actionsWidth : Double  = 124.0,
    linked       : Boolean = true,
    showNewBtn   : Boolean = true
  ): (html.Element, html.Element) = {
    SearchResultsTableSupport.resetAllStates()
    dom.window.sessionStorage.clear()
    dom.document.body.innerHTML =
      s"""<form class="xforms-form">
         |  <div class="fr-published-forms" id="home-host">
         |    ${publishedFormsMarkup(linked = linked, showNewBtn = showNewBtn)}
         |  </div>
         |</form>""".stripMargin
    dom.document.body.className = "orbeon"

    val wrapper = dom.document.querySelectorT(".fr-search-results")
    val table   = dom.document.querySelectorT(".fr-forms-table")
    defineNumericProp(wrapper, "clientWidth", wrapperWidth)

    mockRect(table.querySelectorT("#th-title"),    320.0)
    mockRect(table.querySelectorT("#th-app"),      154.0)
    mockRect(table.querySelectorT("#th-form"),     165.0)
    mockRect(table.querySelectorT("#th-version"),  86.0)
    mockRect(table.querySelectorT("#th-modified"), 102.0)
    mockRect(table.querySelectorT("#th-actions"),  actionsWidth + 32.0)
    mockRect(table.querySelectorT(".fr-row-actions"), actionsWidth)

    (wrapper, table)
  }

  private def colWidthsByKey(table: html.Element): Map[String, String] =
    table
      .querySelectorAllT(s"colgroup.${SearchResultsTableSupport.ColgroupClass} > col")
      .map(col => col.getAttribute("data-fr-col") -> col.style.width)
      .toMap

  describe("SearchResultsTableSupport column-width locking") {

    it("must lock metadata and dynamic columns with headroom and keep widths invariant across paging and sorting") {
      val (_, table) = buildSummaryDom(wrapperWidth = 1400)

      SearchResultsTableSupport.syncTable(table)

      assert(table.hasClass(SearchResultsTableSupport.FixedTableClass))
      assert(table.style.tableLayout == "fixed")
      assert(table.style.width == "100%")

      val initialCols = colWidthsByKey(table)
      // 7 visible columns (`fr-repeat-labels` is `.xforms-hidden` and `xforms-repeat-begin-end` is `display: none`)
      assert(initialCols.size == 7)
      assert(initialCols("_selection") == "32px")
      // Metadata dates reserve at least `10.5 * 8 + 20 = 104px`
      assert(initialCols("meta:created") == "104px")
      assert(initialCols("meta:last-modified") == "104px")
      // Dynamic `app` (`140px`) gets `+2.5 * 8 = +20px` headroom -> `160px`
      assert(initialCols("dyn:0") == "160px")
      // Dynamic `form` (`210px`) gets `+20px` headroom -> `230px` (within `28 * 8 + 20 = 244px` cap)
      assert(initialCols("dyn:1") == "230px")
      // Blank Page-1 dynamic column `Ref` (`52px`) gets `12 * 8 + 20 = 116px` empty floor
      assert(initialCols("dyn:2") == "116px")
      // Trailing flex column (`Form Title`) stretches via `auto` when total widths fit the container
      assert(initialCols("dyn:3") == "auto")

      // Simulate paging to Page 2 where intrinsic widths would have shifted dramatically
      mockRect(table.querySelectorT("#th-modified"), 72.0)
      mockRect(table.querySelectorT("#th-app"),      158.0)
      mockRect(table.querySelectorT("#th-form"),     110.0)
      table.querySelectorAllT("tbody .fr-summary-cell-value > span")(0).textContent = "orbeon-screenshots"
      table.querySelectorAllT("tbody .fr-summary-cell-value > span")(1).textContent = "quantity"

      SearchResultsTableSupport.syncTable(table)
      assert(colWidthsByKey(table) == initialCols)

      // Simulate sorting by `Form Name` ascending (caret & aria-sort change, header labels stay the same)
      table.querySelectorT("#th-modified").removeAttribute("aria-sort")
      table.querySelectorT("#th-form").setAttribute("aria-sort", "ascending")
      table.querySelectorT("#th-form .caret-container").textContent = "▲"

      SearchResultsTableSupport.syncTable(table)
      assert(colWidthsByKey(table) == initialCols)
    }

    it("must switch trailing flex column to explicit px and expand table width when narrower than total locked widths") {
      val (_, table) = buildSummaryDom(wrapperWidth = 700)

      SearchResultsTableSupport.syncTable(table)

      val cols = colWidthsByKey(table)
      assert(cols("dyn:3") != "auto")
      assert(table.style.width.endsWith("px"))
      assert(table.style.width != "100%")
    }

    it("must handle `.fr-repeat-labels` becoming visible on a later page without shifting locked neighbor columns") {
      val (_, table) = buildSummaryDom(wrapperWidth = 1400)
      SearchResultsTableSupport.syncTable(table)
      val before = colWidthsByKey(table)
      assert(! before.contains("_labels"))

      // Page 2 introduces an Autosaved draft badge, unhiding `.fr-repeat-labels`
      val labelsTh = table.querySelectorT("th.fr-repeat-labels")
      val labelsTd = table.querySelectorT("td.fr-repeat-labels")
      labelsTh.classList.remove("xforms-hidden")
      labelsTd.classList.remove("xforms-hidden")
      labelsTd.innerHTML = """<span class="xforms-output label">Autosaved</span>"""
      mockRect(labelsTh, 68.0)
      defineNumericProp(labelsTd.firstElementChild, "scrollWidth", 64)

      // Even if other columns' natural rects changed on Page 2, their locked widths must not change
      mockRect(table.querySelectorT("#th-form"), 95.0)

      SearchResultsTableSupport.syncTable(table)
      val after = colWidthsByKey(table)
      assert(after.contains("_labels"))
      assert(after("meta:created") == before("meta:created"))
      assert(after("meta:last-modified") == before("meta:last-modified"))
      assert(after("dyn:0") == before("dyn:0"))
      assert(after("dyn:1") == before("dyn:1"))
      assert(after("dyn:2") == before("dyn:2"))
    }

    it("must reserve width for `.fr-repeat-labels` when visible with blank cells on Page 1 and widen if a later page has wider pills") {
      val (_, table) = buildSummaryDom(wrapperWidth = 1400)
      val labelsTh   = table.querySelectorT("th.fr-repeat-labels")
      val labelsTd   = table.querySelectorT("td.fr-repeat-labels")
      labelsTh.classList.remove("xforms-hidden")
      labelsTd.classList.remove("xforms-hidden")
      labelsTh.innerHTML = """<span class="fr-summary-th-label">Status</span>"""
      mockRect(labelsTh, 62.0)

      // Page 1 has no drafts on the page (column visible via search-wide draft count)
      SearchResultsTableSupport.syncTable(table)
      val page1Width = colWidthsByKey(table)("_labels").stripSuffix("px").toDouble
      assert(page1Width >= 100.0)

      // Page 2 shows a standard Autosaved pill that fits inside the reserved floor -> zero width jump
      labelsTd.innerHTML = """<span class="fr-status-pills"><span class="xforms-output fr-table-pill fr-pill-warning">Autosaved</span></span>"""
      val pill = labelsTd.querySelectorT(".fr-table-pill")
      mockRect(pill, 72.0)
      defineNumericProp(pill, "scrollWidth", 72)

      SearchResultsTableSupport.syncTable(table)
      assert(colWidthsByKey(table)("_labels").stripSuffix("px").toDouble == page1Width)

      // Page 3 shows a wider dual-pill row -> widens cleanly without clipping
      labelsTd.innerHTML =
        """<span class="fr-status-pills">""" +
        """<span class="xforms-output fr-table-pill fr-pill-warning">Autosaved</span>""" +
        """<span class="xforms-output fr-table-pill fr-pill-muted">Read-Only</span>""" +
        """</span>"""
      val pills = labelsTd.querySelectorAllT(".fr-table-pill")
      pills.foreach { p =>
        mockRect(p, 76.0)
        defineNumericProp(p, "scrollWidth", 76)
      }

      SearchResultsTableSupport.syncTable(table)
      val page3Width = colWidthsByKey(table)("_labels").stripSuffix("px").toDouble
      assert(page3Width > page1Width)
    }

    it("must unlock and re-measure un-resized dynamic columns on search reset while keeping manual column resizes") {
      val (_, table) = buildSummaryDom(wrapperWidth = 1400)
      SearchResultsTableSupport.syncTable(table)

      // Manually resize `Application Name` (`dyn:0`) via keyboard ArrowRight (+24px with Shift)
      val appTh      = table.querySelectorT("#th-app")
      val appResizer = appTh.querySelectorT(s".${SearchResultsTableSupport.ColResizerClass}")
      mockRect(appTh, 160.0)
      appResizer.dispatchEvent(
        new dom.KeyboardEvent(
          "keydown",
          new dom.KeyboardEventInit {
            key      = "ArrowRight"
            shiftKey = true
            bubbles  = true
          }
        )
      )
      assert(colWidthsByKey(table)("dyn:0") == "184px")

      // Run a new search (`markUnlockForNextSync` + `syncAll`) where `Form Name` (`dyn:1`) is much narrower (`120px`)
      mockRect(table.querySelectorT("#th-form"), 120.0)
      SearchResultsTableSupport.markUnlockForNextSync()
      SearchResultsTableSupport.syncAll()

      val afterSearch = colWidthsByKey(table)
      // Manual width on `dyn:0` is preserved
      assert(afterSearch("dyn:0") == "184px")
      // Un-resized `dyn:1` re-measured from new Page 1 (`120 + 20 = 140px`)
      assert(afterSearch("dyn:1") == "140px")
    }

    it("must mark overflowing `.fr-summary-cell-value` elements with `.fr-cell-truncated` and `--fr-cell-scroll-width`") {
      val (_, table) = buildSummaryDom(wrapperWidth = 1400)
      val titleCellValue = table.querySelectorAllT("tbody .fr-summary-cell-value").last
      defineNumericProp(titleCellValue, "clientWidth", 220)
      defineNumericProp(titleCellValue, "scrollWidth", 385)

      SearchResultsTableSupport.syncTable(table)

      assert(titleCellValue.hasClass(SearchResultsTableSupport.CellTruncatedClass))
      assert(titleCellValue.style.getPropertyValue(SearchResultsTableSupport.ScrollWidthCssVar) == "165")
      // Row has an active `.fr-summary-cell-link`, so no duplicate tabindex stop is added to `.fr-summary-cell-value`
      assert(! titleCellValue.hasAttribute("tabindex"))
    }

    it("must defer locking while `form.xforms-form` has `xforms-initially-hidden` and lock once revealed") {
      val (_, table) = buildSummaryDom(wrapperWidth = 1400)
      val formElem   = table.closestT("form.xforms-form")
      formElem.classList.add("xforms-initially-hidden")

      mockRect(table.querySelectorT("#th-app"), 0.0)
      SearchResultsTableSupport.syncTable(table)

      assert(! table.hasClass(SearchResultsTableSupport.FixedTableClass))

      formElem.classList.remove("xforms-initially-hidden")
      mockRect(table.querySelectorT("#th-app"), 140.0)
      SearchResultsTableSupport.syncTable(table)

      assert(table.hasClass(SearchResultsTableSupport.FixedTableClass))
      assert(colWidthsByKey(table)("dyn:0") == "160px")
    }

    it("must stretch leading `th.fr-title` on `/fr/forms` and keep columns locked across `xxf:update='full'` DOM replacements") {
      val (wrapper, table) = buildPublishedFormsDom(wrapperWidth = 1300, actionsWidth = 124.0)

      SearchResultsTableSupport.syncTable(table)

      // Wrapper receives `tabindex="0"` for keyboard horizontal scroll
      assert(wrapper.getAttribute("tabindex") == "0")

      val initialCols = colWidthsByKey(table)
      // `Form Title` (`dyn:0` with `fr-title`) is first column and stretches via `auto`!
      assert(initialCols("dyn:0") == "auto")
      // `Application Name` (`154px` + `2.5 * 8 = 20px`) -> `174px`
      assert(initialCols("dyn:1") == "174px")
      // `Form Name` (`165px` + `20px`) -> `185px`
      assert(initialCols("dyn:2") == "185px")
      // `Version` (`86px` + `1 * 8 = 8px`) -> `94px`
      assert(initialCols("meta:version") == "94px")
      // `Modified` (`10.5 * 8 + 32px` link padding = `116px` > `102px`) -> `116px`
      assert(initialCols("meta:last-modified") == "116px")
      // `Actions` (`124 + 32 + 2 = 158px`), non-resizable
      assert(initialCols("_actions") == "158px")
      assert(table.querySelectorOpt(s"#th-actions .${SearchResultsTableSupport.ColResizerClass}").isEmpty)

      // Simulate `xxf:update="full"` replacing the entire `.fr-search-results` & `<table>` DOM subtree on Page 2
      // where `Application Name` is `orbeon-screenshots` and `Actions` only has `Summary` (`62px` instead of `124px`)
      val host = dom.document.getElementById("home-host").asInstanceOf[html.Element]
      host.innerHTML = publishedFormsMarkup(
        appName    = "orbeon-screenshots",
        formName   = "quantity",
        title      = "Quantity Control Demo",
        showNewBtn = false
      )

      val newWrapper = host.querySelectorT(".fr-search-results")
      val newTable   = host.querySelectorT(".fr-forms-table")
      assert(newTable ne table)
      defineNumericProp(newWrapper, "clientWidth", 1300)
      mockRect(newTable.querySelectorT("#th-title"),    210.0)
      mockRect(newTable.querySelectorT("#th-app"),      182.0)
      mockRect(newTable.querySelectorT("#th-form"),     110.0)
      mockRect(newTable.querySelectorT("#th-version"),  86.0)
      mockRect(newTable.querySelectorT("#th-modified"), 88.0)
      mockRect(newTable.querySelectorT("#th-actions"),  94.0)
      mockRect(newTable.querySelectorT(".fr-row-actions"), 62.0)

      SearchResultsTableSupport.syncAll()

      assert(newWrapper.getAttribute("tabindex") == "0")
      assert(colWidthsByKey(newTable) == initialCols)
    }

    it("must monotonically widen `_actions` if Page 1 had single-button rows and Page 2 reveals `New` + `Summary`") {
      val (_, table) = buildPublishedFormsDom(wrapperWidth = 1300, actionsWidth = 64.0, showNewBtn = false)
      SearchResultsTableSupport.syncTable(table)

      val page1Cols = colWidthsByKey(table)
      assert(page1Cols("_actions") == "98px")

      // Page 2 has both `New` and `Summary` (`124px` + `32px` padding + `2px` = `158px`)
      mockRect(table.querySelectorT(".fr-row-actions"), 124.0)
      mockRect(table.querySelectorT("#th-app"), 190.0) // Neighbor natural width changes must still be ignored
      SearchResultsTableSupport.syncTable(table)

      val page2Cols = colWidthsByKey(table)
      assert(page2Cols("_actions") == "158px")
      assert(page2Cols("dyn:1") == page1Cols("dyn:1"))
      assert(page2Cols("dyn:2") == page1Cols("dyn:2"))
    }

    it("must skip `tr.header-groups` and disambiguate duplicate Local/Remote columns on `/fr/admin`") {
      SearchResultsTableSupport.resetAllStates()
      dom.window.sessionStorage.clear()
      dom.document.body.innerHTML =
        """<form class="xforms-form">
          |  <div class="fr-forms-admin">
          |    <div class="fr-search-results fr-table-frame" role="region" aria-label="Forms Admin">
          |      <table class="fr-forms-table table table-condensed">
          |        <thead>
          |          <tr class="header-groups">
          |            <th></th>
          |            <th colspan="2">Local</th>
          |            <th colspan="2">Remote</th>
          |            <th colspan="4">Form Identification</th>
          |          </tr>
          |          <tr>
          |            <th id="th-select" class="fr-home-select" scope="col"></th>
          |            <th id="th-local-status" class="fr-status" scope="col">
          |              <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Status</span></button></span>
          |            </th>
          |            <th id="th-local-mod" class="fr-last-modified" scope="col">
          |              <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Modified</span></button></span>
          |            </th>
          |            <th id="th-remote-status" class="fr-status" scope="col">
          |              <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Status</span></button></span>
          |            </th>
          |            <th id="th-remote-mod" class="fr-last-modified" scope="col">
          |              <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Modified</span></button></span>
          |            </th>
          |            <th id="th-title" class="fr-title" scope="col">
          |              <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Form Title</span></button></span>
          |            </th>
          |            <th id="th-app" class="fr-application-name" scope="col">
          |              <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Application Name</span></button></span>
          |            </th>
          |            <th id="th-form" class="fr-form-name" scope="col">
          |              <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Form Name</span></button></span>
          |            </th>
          |            <th id="th-ver" class="fr-version" scope="col">
          |              <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Version</span></button></span>
          |            </th>
          |          </tr>
          |        </thead>
          |        <tbody>
          |          <tr>
          |            <td class="fr-home-select"><input type="checkbox"/></td>
          |            <td class="fr-status" style="padding-left: 12px; padding-right: 12px;"><div class="fr-status-pills"><span>Available</span></div></td>
          |            <td class="fr-modified" style="padding-left: 12px; padding-right: 12px;"><span class="xforms-output">Nov 21</span></td>
          |            <td class="fr-status" style="padding-left: 12px; padding-right: 12px;"><div class="fr-status-pills"><span>Available</span><span>Newer</span></div></td>
          |            <td class="fr-modified" style="padding-left: 12px; padding-right: 12px;"><span class="xforms-output">Nov 22</span></td>
          |            <td class="fr-title" style="padding-left: 12px; padding-right: 12px;"><span class="xforms-output">Bookshelf</span></td>
          |            <td class="fr-application-name" style="padding-left: 12px; padding-right: 12px;"><span class="fr-table-pill">orbeon</span></td>
          |            <td class="fr-form-name" style="padding-left: 12px; padding-right: 12px;"><span class="fr-form-slug"><span class="xforms-output">bookshelf</span></span></td>
          |            <td class="fr-version" style="padding-left: 12px; padding-right: 12px;"><span class="fr-table-pill">v1</span></td>
          |          </tr>
          |        </tbody>
          |      </table>
          |    </div>
          |  </div>
          |</form>""".stripMargin
      dom.document.body.className = "orbeon"

      val wrapper = dom.document.querySelectorT(".fr-search-results")
      val table   = dom.document.querySelectorT(".fr-forms-table")
      defineNumericProp(wrapper, "clientWidth", 1500)

      mockRect(table.querySelectorT("#th-select"),        36.0)
      mockRect(table.querySelectorT("#th-local-status"),  98.0)
      mockRect(table.querySelectorT("#th-local-mod"),     96.0)
      mockRect(table.querySelectorT("#th-remote-status"), 180.0)
      mockRect(table.querySelectorT("#th-remote-mod"),    96.0)
      mockRect(table.querySelectorT("#th-title"),         260.0)
      mockRect(table.querySelectorT("#th-app"),           142.0)
      mockRect(table.querySelectorT("#th-form"),          152.0)
      mockRect(table.querySelectorT("#th-ver"),           82.0)

      SearchResultsTableSupport.syncTable(table)

      val cols = colWidthsByKey(table)
      assert(cols.size == 9)
      assert(cols("_selection") == "36px")
      // Local Status uses `14 * 8 + 24 = 136px` floor; Remote Status (`180 + 8 = 188px`) stays independent
      assert(cols("meta:status") == "136px")
      assert(cols("meta:status#1") == "188px")
      assert(cols("meta:last-modified") == "108px")
      assert(cols("meta:last-modified#1") == "108px")
      assert(cols("dyn:0") == "auto")
    }

    it("must detect truncated `.fr-form-slug` and `td.fr-title` cells with proper keyboard focusability") {
      // Linked `/fr/forms` row: `a` is already focusable so no duplicate `tabindex` is added
      val (_, linkedTable) = buildPublishedFormsDom(wrapperWidth = 1300, linked = true)
      val titleAnchor      = linkedTable.querySelectorT("tbody td.fr-title > a")
      val linkedSlug       = linkedTable.querySelectorT("tbody td.fr-form-name .fr-form-slug")
      defineNumericProp(titleAnchor, "clientWidth", 260)
      defineNumericProp(titleAnchor, "scrollWidth", 410)
      defineNumericProp(linkedSlug,  "clientWidth", 140)
      defineNumericProp(linkedSlug,  "scrollWidth", 230)

      SearchResultsTableSupport.syncTable(linkedTable)

      assert(titleAnchor.hasClass(SearchResultsTableSupport.CellTruncatedClass))
      assert(titleAnchor.style.getPropertyValue(SearchResultsTableSupport.ScrollWidthCssVar) == "150")
      assert(! titleAnchor.hasAttribute("tabindex"))
      assert(linkedSlug.hasClass(SearchResultsTableSupport.CellTruncatedClass))
      assert(! linkedSlug.hasAttribute("tabindex"))

      // Unlinked `/fr/admin` row: truncated `td.fr-title` and `.fr-form-slug` receive `tabindex="0"` for keyboard reveal
      val (_, unlinkedTable) = buildPublishedFormsDom(wrapperWidth = 1300, linked = false)
      val titleTd            = unlinkedTable.querySelectorT("tbody td.fr-title")
      val unlinkedSlug       = unlinkedTable.querySelectorT("tbody td.fr-form-name .fr-form-slug:not(.xforms-hidden)")
      defineNumericProp(titleTd,      "clientWidth", 260)
      defineNumericProp(titleTd,      "scrollWidth", 410)
      defineNumericProp(unlinkedSlug, "clientWidth", 140)
      defineNumericProp(unlinkedSlug, "scrollWidth", 230)

      SearchResultsTableSupport.syncTable(unlinkedTable)

      assert(titleTd.hasClass(SearchResultsTableSupport.CellTruncatedClass))
      assert(titleTd.getAttribute("tabindex") == "0")
      assert(unlinkedSlug.hasClass(SearchResultsTableSupport.CellTruncatedClass))
      assert(unlinkedSlug.getAttribute("tabindex") == "0")

      // Dynamic Summary cell containing `.fr-form-slug` inside `.fr-summary-cell-value`:
      // only `.fr-summary-cell-value` receives `.fr-cell-truncated`, not the nested `.fr-form-slug`
      SearchResultsTableSupport.resetAllStates()
      dom.window.sessionStorage.clear()
      dom.document.body.innerHTML =
        """<form class="xforms-form">
          |  <div class="fr-dynamic">
          |    <div class="fr-search-results fr-table-frame">
          |      <table class="table table-condensed">
          |        <thead>
          |          <tr>
          |            <th id="th-form" scope="col">
          |              <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Form Name</span></button></span>
          |            </th>
          |          </tr>
          |        </thead>
          |        <tbody>
          |          <tr>
          |            <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
          |              <a href="#edit-1" class="fr-summary-cell-link"></a>
          |              <div class="fr-summary-cell-value">
          |                <span class="fr-form-slug xforms-control xforms-output xforms-static">
          |                  <output class="xforms-output-output">pta-payment-authorization-request</output>
          |                </span>
          |              </div>
          |            </td>
          |          </tr>
          |        </tbody>
          |      </table>
          |    </div>
          |  </div>
          |</form>""".stripMargin

      val summaryWrapper = dom.document.querySelectorT(".fr-search-results")
      val summaryTable   = summaryWrapper.querySelectorT("table")
      val cellValue      = summaryTable.querySelectorT(".fr-summary-cell-value")
      val nestedSlug     = summaryTable.querySelectorT(".fr-summary-cell-value > .fr-form-slug")
      defineNumericProp(summaryWrapper, "clientWidth", 200)
      defineNumericProp(cellValue,  "clientWidth", 120)
      defineNumericProp(cellValue,  "scrollWidth", 220)
      defineNumericProp(nestedSlug, "clientWidth", 120)
      defineNumericProp(nestedSlug, "scrollWidth", 220)

      SearchResultsTableSupport.syncTable(summaryTable)

      assert(cellValue.hasClass(SearchResultsTableSupport.CellTruncatedClass))
      assert(! nestedSlug.hasClass(SearchResultsTableSupport.CellTruncatedClass))
    }

    it("must collapse overflowing `.fr-status-pills` using span/latest-preserving `+N` pill without `.fr-cell-truncated` and auto-fit on resizer dblclick") {
      SearchResultsTableSupport.resetAllStates()
      dom.window.sessionStorage.clear()
      dom.document.body.innerHTML =
        """<form class="xforms-form">
          |  <div class="fr-dynamic">
          |    <div class="fr-search-results fr-table-frame" role="region" aria-label="Form Builder Summary">
          |      <table class="table table-condensed">
          |        <thead>
          |          <tr>
          |            <th id="th-app" scope="col">
          |              <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Application Name</span></button></span>
          |            </th>
          |            <th id="th-form" scope="col">
          |              <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Form Name</span></button></span>
          |            </th>
          |            <th id="th-version" scope="col">
          |              <span><button class="btn-link" type="button"><span class="xforms-output">Version</span></button></span>
          |            </th>
          |            <th id="th-title" scope="col">
          |              <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Form Title</span></button></span>
          |            </th>
          |          </tr>
          |        </thead>
          |        <tbody>
          |          <tr id="row-unpub">
          |            <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
          |              <a href="#edit-1" class="fr-summary-cell-link"></a>
          |              <div class="fr-summary-cell-value"><span>hr</span></div>
          |            </td>
          |            <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
          |              <a href="#edit-1" class="fr-summary-cell-link"></a>
          |              <div class="fr-summary-cell-value"><span>onboarding</span></div>
          |            </td>
          |            <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
          |              <a href="#edit-1" class="fr-summary-cell-link"></a>
          |              <div id="ver-cell-unpub" class="fr-summary-cell-value"><span class="fr-version-empty" aria-hidden="true">—</span></div>
          |            </td>
          |            <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
          |              <a href="#edit-1" class="fr-summary-cell-link"></a>
          |              <div class="fr-summary-cell-value"><span>Onboarding</span></div>
          |            </td>
          |          </tr>
          |          <tr id="row-multi">
          |            <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
          |              <a href="#edit-2" class="fr-summary-cell-link"></a>
          |              <div class="fr-summary-cell-value"><span>acme</span></div>
          |            </td>
          |            <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
          |              <a href="#edit-2" class="fr-summary-cell-link"></a>
          |              <div class="fr-summary-cell-value"><span>sales-order</span></div>
          |            </td>
          |            <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
          |              <a id="row-2-ver-link" href="#edit-2" class="fr-summary-cell-link"></a>
          |              <div id="ver-cell-multi" class="fr-summary-cell-value">
          |                <span class="xforms-output xforms-mediatype-text-html xforms-static">
          |                  <span class="xforms-output-output">
          |                    <span class="fr-status-pills">
          |                      <span class="visually-hidden fr-pills-popover-title">Published versions</span>
          |                      <span id="p-v1" class="fr-table-pill fr-version-badge fr-pill-muted fr-pill-unavailable" title="Published version 1 — Unavailable">v1<span class="visually-hidden"> (Unavailable)</span></span>
          |                      <span id="p-v2" class="fr-table-pill fr-version-badge fr-pill-success" title="Published version 2 — Available">v2<span class="visually-hidden"> (Available)</span></span>
          |                      <span id="p-v3" class="fr-table-pill fr-version-badge fr-pill-success" title="Published version 3 — Available">v3<span class="visually-hidden"> (Available)</span></span>
          |                      <span id="p-v4" class="fr-table-pill fr-version-badge fr-pill-success" title="Published version 4 — Available">v4<span class="visually-hidden"> (Available)</span></span>
          |                      <span id="p-v5" class="fr-table-pill fr-version-badge fr-pill-success" title="Published version 5 — Available">v5<span class="visually-hidden"> (Available)</span></span>
          |                    </span>
          |                  </span>
          |                </span>
          |              </div>
          |            </td>
          |            <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
          |              <a href="#edit-2" class="fr-summary-cell-link"></a>
          |              <div class="fr-summary-cell-value"><span>Customer Sales Order</span></div>
          |            </td>
          |          </tr>
          |        </tbody>
          |      </table>
          |    </div>
          |  </div>
          |</form>""".stripMargin
      dom.document.body.className = "orbeon"

      val wrapper   = dom.document.querySelectorT(".fr-search-results")
      val table     = dom.document.querySelectorT(".fr-search-results table")
      val verCell   = dom.document.getElementById("ver-cell-multi").asInstanceOf[html.Element]
      val pillsElem = verCell.querySelectorT(".fr-status-pills")

      defineNumericProp(wrapper, "clientWidth", 1200)
      mockRect(table.querySelectorT("#th-app"),     130.0)
      mockRect(table.querySelectorT("#th-form"),    150.0)
      mockRect(table.querySelectorT("#th-version"), 76.0)
      mockRect(table.querySelectorT("#th-title"),   300.0)

      pillsElem.querySelectorAllT(".fr-table-pill").foreach(p => mockRect(p, 34.0))

      def visiblePillLabelsInVisualOrder(): List[String] =
        pillsElem
          .childrenT
          .zipWithIndex
          .filter { case (el, _) =>
            ! el.hasAttribute("hidden") &&
              ! el.hasClass("visually-hidden") &&
              ! el.hasClass(SearchResultsTableSupport.PillCollapsedClass)
          }
          .sortBy { case (el, domIdx) =>
            val orderNum = Option(el.style.getPropertyValue("order")).flatMap(_.toIntOption).getOrElse(0)
            (orderNum, domIdx)
          }
          .map { case (el, _) =>
            val clone = el.cloneNodeT(deep = true)
            clone.querySelectorAllT(".visually-hidden").foreach(_.remove())
            clone.textContent.trim
          }
          .toList

      // 1. Even though `#th-version` measured `76px`, status-pills column applies `PillsMinCh` (`15 * 8 + 20 = 140px`) floor
      defineNumericProp(verCell, "clientWidth", 120)
      defineNumericProp(verCell, "scrollWidth", 190)
      SearchResultsTableSupport.syncTable(table)

      assert(colWidthsByKey(table)("dyn:2") == "140px")
      assert(! verCell.hasClass(SearchResultsTableSupport.CellTruncatedClass))
      assert(verCell.style.getPropertyValue(SearchResultsTableSupport.ScrollWidthCssVar).isEmpty)

      // At `120px` content width (`34*2 + 34 + 2*5 = 112 <= 120`), 3 badges fit: `[v1] [+3] [v5]`
      assert(visiblePillLabelsInVisualOrder() == List("v1", "+3", "v5"))

      // 2. At `160px` content width (`34*3 + 34 + 3*5 = 151 <= 160`), 4 badges fit: `[v1] [+2] [v4] [v5]`
      defineNumericProp(verCell, "clientWidth", 160)
      SearchResultsTableSupport.syncTable(table)
      assert(visiblePillLabelsInVisualOrder() == List("v1", "+2", "v4", "v5"))

      // 3. At `80px` content width (`34 + 34 + 5 = 73 <= 80`), 2 badges fit: `[+4] [v5]`
      defineNumericProp(verCell, "clientWidth", 80)
      SearchResultsTableSupport.syncTable(table)
      assert(visiblePillLabelsInVisualOrder() == List("+4", "v5"))

      // 4. At `44px` content width (`< 73`), falls back to `[+5]`
      defineNumericProp(verCell, "clientWidth", 44)
      SearchResultsTableSupport.syncTable(table)
      assert(visiblePillLabelsInVisualOrder() == List("+5"))

      // 5. Popover interactions: click `+5` pins popover open with all 5 badges, without firing row link or duplicating IDs
      val triggerBtn = pillsElem.querySelectorT(s".${SearchResultsTableSupport.PillsOverflowTriggerClass}")
      var rowLinkClicked = false
      dom.document.getElementById("row-2-ver-link").addEventListener("click", (_: dom.Event) => rowLinkClicked = true)

      assert(triggerBtn.getAttribute("aria-expanded") == "false")
      triggerBtn.click()

      assert(! rowLinkClicked)
      assert(triggerBtn.getAttribute("aria-expanded") == "true")

      val popover = wrapper.querySelectorT(s".${SearchResultsTableSupport.PillsOverflowPopoverClass}")
      assert(popover.hasClass(SearchResultsTableSupport.PopoverOpenClass))
      assert(triggerBtn.getAttribute("aria-controls") == popover.id)

      val popHeader = popover.querySelectorOpt(s".${SearchResultsTableSupport.PillsPopoverHeaderClass}")
      assert(popHeader.map(_.textContent).contains("Published versions"))

      val popBody = popover.querySelectorT(s".${SearchResultsTableSupport.PillsPopoverBodyClass}")
      assert(popBody.hasClass(SearchResultsTableSupport.PillsGridClass))
      assert(popBody.style.getPropertyValue(SearchResultsTableSupport.PillsGridColsCssVar) == "5")

      val popBadges = popover.querySelectorAllT(".fr-table-pill")
      assert(popBadges.length == 5)
      assert(popBadges.head.hasClass("fr-pill-unavailable"))
      assert(popBadges.head.getAttribute("title") == "Published version 1 — Unavailable")
      assert(popBadges.head.querySelectorOpt(".visually-hidden").map(_.textContent).contains(" (Unavailable)"))
      assert(popover.querySelectorAllT("[id]").isEmpty)

      // Pressing Escape dismisses the popover and resets `aria-expanded`
      dom.document.dispatchEvent(
        new dom.KeyboardEvent(
          "keydown",
          new dom.KeyboardEventInit {
            key     = "Escape"
            bubbles = true
          }
        )
      )
      assert(! popover.hasClass(SearchResultsTableSupport.PopoverOpenClass))
      assert(triggerBtn.getAttribute("aria-expanded") == "false")

      // 6. Double-clicking `.fr-col-resizer` on `#th-version` measures uncollapsed `190px + 20px + 4px = 214px` and restores all 5 inline pills
      val verResizer = table.querySelectorT(s"#th-version .${SearchResultsTableSupport.ColResizerClass}")
      defineNumericProp(verCell, "clientWidth", 194)
      verResizer.dispatchEvent(new dom.MouseEvent("dblclick", new dom.MouseEventInit { bubbles = true }))

      assert(colWidthsByKey(table)("dyn:2") == "214px")
      assert(visiblePillLabelsInVisualOrder() == List("v1", "v2", "v3", "v4", "v5"))
      assert(triggerBtn.hasAttribute("hidden"))
    }

    it("must collapse overflowing non-version status pills in `td.fr-status` by preserving leading pills before `+N`") {
      SearchResultsTableSupport.resetAllStates()
      dom.window.sessionStorage.clear()
      dom.document.body.innerHTML =
        """<form class="xforms-form">
          |  <div class="fr-forms-admin">
          |    <div class="fr-search-results fr-table-frame" role="region" aria-label="Forms Admin">
          |      <table class="fr-forms-table table table-condensed">
          |        <thead>
          |          <tr>
          |            <th id="th-status" class="fr-status" scope="col">
          |              <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Status</span></button></span>
          |            </th>
          |            <th id="th-title" class="fr-title" scope="col">
          |              <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Form Title</span></button></span>
          |            </th>
          |          </tr>
          |        </thead>
          |        <tbody>
          |          <tr>
          |            <td id="td-status" class="fr-status" style="padding-left: 12px; padding-right: 12px;">
          |              <div class="fr-status-pills">
          |                <span id="p-avail" class="xforms-trigger fr-table-pill fr-pill-success">
          |                  <button class="btn-link" type="button"><span class="visually-hidden">Status: </span><span class="xforms-output">Available</span></button>
          |                </span>
          |                <span id="p-lib" class="xforms-trigger fr-table-pill fr-pill-info">
          |                  <button class="btn-link" type="button"><span class="visually-hidden">Form Name: </span><span class="xforms-output">Library</span></button>
          |                </span>
          |                <span id="p-newer" class="xforms-output fr-table-pill fr-pill-warning">
          |                  <output class="xforms-output-output">Newer</output>
          |                </span>
          |              </div>
          |            </td>
          |            <td class="fr-title" style="padding-left: 12px; padding-right: 12px;"><span class="xforms-output">Library Form</span></td>
          |          </tr>
          |        </tbody>
          |      </table>
          |    </div>
          |  </div>
          |</form>""".stripMargin
      dom.document.body.className = "orbeon"

      val wrapper   = dom.document.querySelectorT(".fr-search-results")
      val table     = dom.document.querySelectorT(".fr-forms-table")
      val statusTd  = dom.document.getElementById("td-status").asInstanceOf[html.Element]
      val pillsElem = statusTd.querySelectorT(".fr-status-pills")

      defineNumericProp(wrapper, "clientWidth", 1000)
      mockRect(table.querySelectorT("#th-status"), 98.0)
      mockRect(table.querySelectorT("#th-title"),  260.0)
      mockRect(dom.document.getElementById("p-avail"), 72.0)
      mockRect(dom.document.getElementById("p-lib"),   60.0)
      mockRect(dom.document.getElementById("p-newer"), 58.0)

      def visiblePillLabelsInVisualOrder(): List[String] =
        pillsElem
          .childrenT
          .zipWithIndex
          .filter { case (el, _) =>
            ! el.hasAttribute("hidden") &&
              ! el.hasClass("visually-hidden") &&
              ! el.hasClass(SearchResultsTableSupport.PillCollapsedClass)
          }
          .sortBy { case (el, domIdx) =>
            val orderNum = Option(el.style.getPropertyValue("order")).flatMap(_.toIntOption).getOrElse(0)
            (orderNum, domIdx)
          }
          .map { case (el, _) =>
            val clone = el.cloneNodeT(deep = true)
            clone.querySelectorAllT(".visually-hidden").foreach(_.remove())
            clone.textContent.trim
          }
          .toList

      // 1. At `136px` cell width (`112px` inner): keeps primary `Available` + `+2` (`72 + 5 + 34 = 111 <= 112`)
      defineNumericProp(statusTd, "clientWidth", 136)
      SearchResultsTableSupport.syncTable(table)
      assert(colWidthsByKey(table)("meta:status") == "136px")
      assert(visiblePillLabelsInVisualOrder() == List("Available", "+2"))

      // 2. At `204px` cell width (`180px` inner): keeps `Available` + `Library` + `+1` (`72 + 60 + 10 + 34 = 176 <= 180`)
      defineNumericProp(statusTd, "clientWidth", 204)
      SearchResultsTableSupport.syncTable(table)
      assert(visiblePillLabelsInVisualOrder() == List("Available", "Library", "+1"))

      // 3. At `230px` cell width (`206px` inner): all 3 pills fit inline (`72 + 60 + 58 + 10 = 200 <= 206`)
      defineNumericProp(statusTd, "clientWidth", 230)
      SearchResultsTableSupport.syncTable(table)
      assert(visiblePillLabelsInVisualOrder() == List("Available", "Library", "Newer"))

      // 4. At `100px` cell width (`76px` inner): falls back to `[+3]`
      defineNumericProp(statusTd, "clientWidth", 100)
      SearchResultsTableSupport.syncTable(table)
      assert(visiblePillLabelsInVisualOrder() == List("+3"))
    }

    it("must avoid layout thrashing and redundant measurements across many rows with 58 published versions") {
      SearchResultsTableSupport.resetAllStates()
      dom.window.sessionStorage.clear()

      def versionPillsMarkup(count: Int): String =
        (1 to count).map { v =>
          s"""<span class="fr-table-pill fr-version-badge fr-pill-success" title="Version: v$v — Available">v$v<span class="visually-hidden"> (Available)</span></span>"""
        }.mkString

      val rowsMarkup =
        (1 to 9).map { r =>
          s"""<tr id="row-$r">
             |  <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
             |    <div class="fr-summary-cell-value"><span>a</span></div>
             |  </td>
             |  <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
             |    <div id="ver-cell-$r" class="fr-summary-cell-value">
             |      <span class="xforms-output xforms-mediatype-text-html xforms-static">
             |        <span class="xforms-output-output">
             |          <span class="fr-status-pills">${versionPillsMarkup(58)}</span>
             |        </span>
             |      </span>
             |    </div>
             |  </td>
             |</tr>""".stripMargin
        }.mkString("\n")

      dom.document.body.innerHTML =
        s"""<form class="xforms-form">
           |  <div class="fr-dynamic">
           |    <div class="fr-search-results fr-table-frame">
           |      <table class="table table-condensed">
           |        <thead>
           |          <tr>
           |            <th id="th-app" scope="col"><span><button class="btn-link" type="button"><span class="xforms-output">App</span></button></span></th>
           |            <th id="th-version" scope="col"><span><button class="btn-link" type="button"><span class="xforms-output">Version</span></button></span></th>
           |          </tr>
           |        </thead>
           |        <tbody>$rowsMarkup</tbody>
           |      </table>
           |    </div>
           |  </div>
           |</form>""".stripMargin
      dom.document.body.className = "orbeon"

      val wrapper = dom.document.querySelectorT(".fr-search-results")
      val table   = dom.document.querySelectorT(".fr-search-results table")
      defineNumericProp(wrapper, "clientWidth", 1000)
      mockRect(table.querySelectorT("#th-app"),     100.0)
      mockRect(table.querySelectorT("#th-version"), 76.0)

      var pillRectReads = 0
      val allPills      = table.querySelectorAllT(".fr-version-badge")
      assert(allPills.length == 9 * 58)

      allPills.foreach { pill =>
        val w = if (pill.textContent.trim.startsWith("v1") && pill.textContent.trim.takeWhile(! _.isWhitespace).length >= 3 ||
                    pill.textContent.trim.takeWhile(! _.isWhitespace).length >= 3) 42.0 else 34.0
        pill.asInstanceOf[js.Dynamic].getBoundingClientRect = () => {
          pillRectReads += 1
          js.Dynamic.literal(width = w, height = 24.0, top = 0.0, left = 0.0, right = w, bottom = 24.0)
        }
      }

      (1 to 9).foreach { r =>
        val verCell = dom.document.getElementById(s"ver-cell-$r").asInstanceOf[html.Element]
        defineNumericProp(verCell, "clientWidth", 90)
      }

      SearchResultsTableSupport.syncTable(table)

      // Only 2 distinct `(charLen, isUnavailable)` shapes exist across all 522 badges (`v1`..`v9` and `v10`..`v58`)
      assert(pillRectReads == 2)

      (1 to 9).foreach { r =>
        val pillsElem = dom.document.querySelectorT(s"#ver-cell-$r .fr-status-pills")
        val visibleLabels =
          pillsElem
            .childrenT
            .zipWithIndex
            .filter { case (el, _) => ! el.hasAttribute("hidden") && ! el.hasClass(SearchResultsTableSupport.PillCollapsedClass) }
            .sortBy { case (el, idx) => (Option(el.style.getPropertyValue("order")).flatMap(_.toIntOption).getOrElse(0), idx) }
            .map { case (el, _) =>
              val clone = el.cloneNodeT(deep = true)
              clone.querySelectorAllT(".visually-hidden").foreach(_.remove())
              clone.textContent.trim
            }
            .toList
        assert(visibleLabels == List("+57", "v58"))

        // Collapsed badges do not receive redundant inline `order` styles
        val collapsedWithOrder =
          pillsElem
            .querySelectorAllT(s".${SearchResultsTableSupport.PillCollapsedClass}")
            .count(_.style.getPropertyValue("order").nonEmpty)
        assert(collapsedWithOrder == 0)
      }

      // A subsequent sync pass with unchanged geometry hits `pillsLayoutMemo` with zero additional badge reads
      SearchResultsTableSupport.syncTable(table)
      assert(pillRectReads == 2)
    }

    it("must prefer `.fr-col-primary` as flex column on cards and apply anti-flush-cut peeking plus sticky/scroll cues when overflowing") {
      // 1. Pure anti-flush-cut peek algorithm: when 3 columns `[220, 200, 180]` land flush at `600px`, compress slightly so column 4 peeks in
      val peekAdjusted =
        SearchResultsTableSupport.adjustWidthsForOverflowPeek(
          widths       = Vector(220.0, 200.0, 180.0, 90.0),
          floors       = Vector(150.0, 130.0, 130.0, 75.0),
          manualMask   = Vector(false, false, false, false),
          wrapperWidth = 600
        )
      val cum3 = peekAdjusted.take(3).sum
      // Column 4 now visibly peeks into the 600px viewport by ~42px instead of hiding at 0px
      assert(600.0 - cum3 >= 38.0)
      assert(peekAdjusted(3) == 90.0)

      // 2. Card table where 4 columns (`Title | Author | Status | Rating`) fit inside `660px`: `Title` (`.fr-col-primary`) gets `auto`, not `Rating`!
      SearchResultsTableSupport.resetAllStates()
      dom.window.sessionStorage.clear()
      dom.document.body.innerHTML =
        """<form class="xforms-form">
          |  <div class="card">
          |    <div class="fr-card-table-slot fr-dynamic">
          |      <div class="fr-search-results-wrap">
          |        <div class="fr-search-results" role="region" aria-label="Bookshelf">
          |          <table class="table table-condensed">
          |            <thead>
          |              <tr>
          |                <th id="th-title" class="fr-col-primary" scope="col">
          |                  <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Title</span></button></span>
          |                </th>
          |                <th id="th-author" scope="col">
          |                  <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Author</span></button></span>
          |                </th>
          |                <th id="th-status" scope="col">
          |                  <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Reading Status</span></button></span>
          |                </th>
          |                <th id="th-rating" scope="col">
          |                  <span class="fr-sortable-th"><button class="btn-link" type="button"><span class="xforms-output">Rating</span></button></span>
          |                </th>
          |              </tr>
          |            </thead>
          |            <tbody>
          |              <tr>
          |                <td id="td-title" class="fr-td fr-col-primary" style="padding-left: 14px; padding-right: 10px;">
          |                  <a href="#1" class="fr-summary-cell-link"></a>
          |                  <div class="fr-summary-cell-value"><span>One Hundred Years of Solitude</span></div>
          |                </td>
          |                <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
          |                  <a href="#1" class="fr-summary-cell-link"></a>
          |                  <div class="fr-summary-cell-value"><span>Gabriel García Márquez</span></div>
          |                </td>
          |                <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
          |                  <a href="#1" class="fr-summary-cell-link"></a>
          |                  <div class="fr-summary-cell-value"><span>Finished</span></div>
          |                </td>
          |                <td class="fr-td" style="padding-left: 10px; padding-right: 14px;">
          |                  <a href="#1" class="fr-summary-cell-link"></a>
          |                  <div class="fr-summary-cell-value"><span>★★★★★</span></div>
          |                </td>
          |              </tr>
          |            </tbody>
          |          </table>
          |        </div>
          |      </div>
          |    </div>
          |  </div>
          |</form>""".stripMargin
      dom.document.body.className = "orbeon"

      val cardWrapper = dom.document.querySelectorT(".fr-search-results")
      val cardTable   = dom.document.querySelectorT(".fr-search-results table")
      val titleTh     = cardTable.querySelectorT("#th-title")
      val titleTd     = cardTable.querySelectorT("#td-title")

      defineNumericProp(cardWrapper, "clientWidth", 660)
      defineNumericProp(cardWrapper, "scrollWidth", 660)
      defineNumericProp(cardWrapper, "scrollLeft",  0)
      mockRect(titleTh,                               195.0)
      mockRect(cardTable.querySelectorT("#th-author"), 155.0)
      mockRect(cardTable.querySelectorT("#th-status"), 115.0)
      mockRect(cardTable.querySelectorT("#th-rating"), 85.0)

      SearchResultsTableSupport.syncTable(cardTable)

      val fitCols = colWidthsByKey(cardTable)
      assert(fitCols("dyn:0") == "auto")
      assert(fitCols("dyn:3") == "105px")
      // Card headers do not attach manual drag resizers, and non-overflowing card wrapper adds no extra tab stop
      assert(cardTable.querySelectorOpt(s".${SearchResultsTableSupport.ColResizerClass}").isEmpty)
      assert(! cardWrapper.hasAttribute("tabindex"))
      assert(! titleTh.hasClass(SearchResultsTableSupport.StickyColClass))

      // 3. Narrower card (`460px` < total widths) activates sticky primary column, `tabindex="0"`, `.can-scroll-end`, and `.fr-sticky-edge` on scroll
      defineNumericProp(cardWrapper, "clientWidth", 460)
      defineNumericProp(cardWrapper, "scrollWidth", 590)
      SearchResultsTableSupport.syncTable(cardTable)

      assert(titleTh.hasClass(SearchResultsTableSupport.StickyColClass))
      assert(titleTd.hasClass(SearchResultsTableSupport.StickyColClass))
      assert(titleTh.style.getPropertyValue("inset-inline-start") == "0px")
      assert(! titleTh.hasClass(SearchResultsTableSupport.StickyEdgeClass))
      assert(cardWrapper.hasClass(SearchResultsTableSupport.CanScrollEndClass))
      assert(! cardWrapper.hasClass(SearchResultsTableSupport.ScrolledStartClass))
      assert(cardWrapper.getAttribute("tabindex") == "0")

      // Simulate scrolling horizontally (`scrollLeft = 48`)
      defineNumericProp(cardWrapper, "scrollLeft", 48)
      cardWrapper.dispatchEvent(new dom.Event("scroll"))

      assert(cardWrapper.hasClass(SearchResultsTableSupport.ScrolledStartClass))
      assert(cardWrapper.hasClass(SearchResultsTableSupport.CanScrollEndClass))
      assert(titleTh.hasClass(SearchResultsTableSupport.StickyEdgeClass))
      assert(titleTd.hasClass(SearchResultsTableSupport.StickyEdgeClass))
    }

    it("must reserve space for `.fr-pills-trailing-badge` next to `.fr-status-pills`, keep it pinned outside `+N`, and include it in resizer auto-fit") {
      SearchResultsTableSupport.resetAllStates()
      dom.window.sessionStorage.clear()
      dom.document.body.innerHTML =
        """<form class="xforms-form">
          |  <div class="fr-search-results-wrap">
          |    <div class="fr-search-results">
          |      <table class="table table-condensed">
          |        <thead>
          |          <tr>
          |            <th id="th-app" scope="col"><span class="fr-sortable-th"><button class="btn-link" type="button">App</button></span></th>
          |            <th id="th-published" scope="col"><span class="fr-th-has-hint"><button class="btn-link" type="button">Published</button></span></th>
          |            <th id="th-title" scope="col"><span class="fr-sortable-th"><button class="btn-link" type="button">Title</button></span></th>
          |          </tr>
          |        </thead>
          |        <tbody>
          |          <tr>
          |            <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
          |              <div class="fr-summary-cell-value"><span>acme</span></div>
          |            </td>
          |            <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
          |              <div id="pub-cell" class="fr-summary-cell-value">
          |                <span class="xforms-output xforms-mediatype-text-html xforms-static">
          |                  <span class="xforms-output-output">
          |                    <span class="fr-status-pills">
          |                      <span class="visually-hidden fr-pills-popover-title">Published versions</span>
          |                      <span class="fr-table-pill fr-version-badge fr-pill-success">v1</span>
          |                      <span class="fr-table-pill fr-version-badge fr-pill-success">v2</span>
          |                      <span class="fr-table-pill fr-version-badge fr-pill-success">v3</span>
          |                      <span class="fr-table-pill fr-version-badge fr-pill-success">v4</span>
          |                      <span class="fr-table-pill fr-version-badge fr-pill-success">v5</span>
          |                    </span>
          |                    <span id="mod-badge" class="fr-table-pill fr-pill-warning fr-pills-trailing-badge" title="Saved in Form Builder after latest publish">Modified</span>
          |                  </span>
          |                </span>
          |              </div>
          |            </td>
          |            <td class="fr-td" style="padding-left: 10px; padding-right: 10px;">
          |              <div class="fr-summary-cell-value"><span>Order Form</span></div>
          |            </td>
          |          </tr>
          |        </tbody>
          |      </table>
          |    </div>
          |  </div>
          |</form>""".stripMargin
      dom.document.body.className = "orbeon"

      val wrapper   = dom.document.querySelectorT(".fr-search-results")
      val table     = dom.document.querySelectorT(".fr-search-results table")
      val pubCell   = dom.document.getElementById("pub-cell").asInstanceOf[html.Element]
      val pillsElem = pubCell.querySelectorT(".fr-status-pills")
      val modBadge  = dom.document.getElementById("mod-badge").asInstanceOf[html.Element]

      defineNumericProp(wrapper, "clientWidth", 1000)
      mockRect(table.querySelectorT("#th-app"),       120.0)
      mockRect(table.querySelectorT("#th-published"), 90.0)
      mockRect(table.querySelectorT("#th-title"),    260.0)

      pillsElem.querySelectorAllT(".fr-version-badge").foreach(p => mockRect(p, 34.0))
      mockRect(modBadge, 65.0)

      def visibleVersionLabels(): List[String] =
        pillsElem
          .childrenT
          .zipWithIndex
          .filter { case (el, _) =>
            ! el.hasAttribute("hidden") &&
              ! el.hasClass("visually-hidden") &&
              ! el.hasClass(SearchResultsTableSupport.PillCollapsedClass)
          }
          .sortBy { case (el, idx) =>
            (Option(el.style.getPropertyValue("order")).flatMap(_.toIntOption).getOrElse(0), idx)
          }
          .map(_._1.textContent.trim)
          .toList

      // At `150px` cell width, `65 + 5 = 70px` is reserved for `Modified`, leaving `80px` for version pills -> `[+4] [v5]`
      defineNumericProp(pubCell, "clientWidth", 150)
      SearchResultsTableSupport.syncTable(table)
      assert(visibleVersionLabels() == List("+4", "v5"))
      assert(! modBadge.hasClass(SearchResultsTableSupport.PillCollapsedClass))
      assert(! modBadge.hasAttribute("hidden"))

      // Even at a very narrow `50px` cell width (< `70px` trailing badge), version pills collapse cleanly to `[+5]` instead of uncollapsing
      defineNumericProp(pubCell, "clientWidth", 50)
      SearchResultsTableSupport.syncTable(table)
      assert(visibleVersionLabels() == List("+5"))
      assert(! modBadge.hasClass(SearchResultsTableSupport.PillCollapsedClass))

      // Opening `+5` popover renders `.fr-pills-grid` with only the 5 version pills (not `Modified`) and keeps the caption header
      val triggerBtn = pillsElem.querySelectorT(s".${SearchResultsTableSupport.PillsOverflowTriggerClass}")
      triggerBtn.click()
      val popover = wrapper.querySelectorT(s".${SearchResultsTableSupport.PillsOverflowPopoverClass}")
      assert(popover.querySelectorOpt(s".${SearchResultsTableSupport.PillsPopoverHeaderClass}").map(_.textContent).contains("Published versions"))
      assert(popover.querySelectorT(s".${SearchResultsTableSupport.PillsPopoverBodyClass}").hasClass(SearchResultsTableSupport.PillsGridClass))
      assert(popover.querySelectorAllT(".fr-table-pill").length == 5)

      // Resizer dblclick auto-fit includes uncollapsed version pills (`5*34 + 4*5 = 190`) + trailing badge (`65 + 5 = 70`) + padding (`20`) + `4` = `284px`
      val resizer = table.querySelectorT(s"#th-published .${SearchResultsTableSupport.ColResizerClass}")
      resizer.dispatchEvent(new dom.MouseEvent("dblclick", new dom.MouseEventInit { bubbles = true }))
      assert(colWidthsByKey(table)("dyn:1") == "284px")
    }

    it("must preserve clickable link pills and non-clickable pills inside the `+N` overflow popover") {
      SearchResultsTableSupport.resetAllStates()
      dom.window.sessionStorage.clear()
      dom.document.body.innerHTML =
        """<form class="xforms-form">
          |  <div class="fr-search-results-wrap">
          |    <div class="fr-search-results">
          |      <table class="table table-condensed">
          |        <thead>
          |          <tr>
          |            <th id="th-app" scope="col"><span class="fr-sortable-th"><button class="btn-link" type="button">App</button></span></th>
          |            <th id="th-published" scope="col"><span class="fr-th-has-hint"><button class="btn-link" type="button">Published</button></span></th>
          |          </tr>
          |        </thead>
          |        <tbody>
          |          <tr>
          |            <td class="fr-td"><div class="fr-summary-cell-value"><span>acme</span></div></td>
          |            <td class="fr-td">
          |              <div id="pub-cell" class="fr-summary-cell-value">
          |                <span class="xforms-output xforms-mediatype-text-html xforms-static">
          |                  <span class="xforms-output-output">
          |                    <span class="fr-status-pills">
          |                      <span class="visually-hidden fr-pills-popover-title">Published versions</span>
          |                      <a class="fr-table-pill fr-version-badge fr-pill-success" href="/fr/acme/order/summary?form-version=1" title="Published version 1 — Available — Open Summary">v1<span class="visually-hidden"> (Available, Open Summary)</span></a>
          |                      <span class="fr-table-pill fr-version-badge fr-pill-muted fr-pill-unavailable" title="Published version 2 — Unavailable">v2<span class="visually-hidden"> (Unavailable)</span></span>
          |                      <a class="fr-table-pill fr-version-badge fr-pill-success" href="/fr/acme/order/new?form-version=3" title="Published version 3 — Available — Open New">v3<span class="visually-hidden"> (Available, Open New)</span></a>
          |                    </span>
          |                  </span>
          |                </span>
          |              </div>
          |            </td>
          |          </tr>
          |        </tbody>
          |      </table>
          |    </div>
          |  </div>
          |</form>""".stripMargin
      dom.document.body.className = "orbeon"

      val wrapper   = dom.document.querySelectorT(".fr-search-results")
      val table     = dom.document.querySelectorT(".fr-search-results table")
      val pubCell   = dom.document.getElementById("pub-cell").asInstanceOf[html.Element]
      val pillsElem = pubCell.querySelectorT(".fr-status-pills")

      defineNumericProp(wrapper, "clientWidth", 600)
      mockRect(table.querySelectorT("#th-app"),       120.0)
      mockRect(table.querySelectorT("#th-published"), 90.0)
      pillsElem.querySelectorAllT(".fr-version-badge").foreach(p => mockRect(p, 34.0))

      defineNumericProp(pubCell, "clientWidth", 70)
      SearchResultsTableSupport.syncTable(table)

      val triggerBtn = pillsElem.querySelectorT(s".${SearchResultsTableSupport.PillsOverflowTriggerClass}")
      triggerBtn.click()

      val popover = wrapper.querySelectorT(s".${SearchResultsTableSupport.PillsOverflowPopoverClass}")
      assert(popover.hasClass(SearchResultsTableSupport.PopoverOpenClass))
      assert(popover.attValueOpt("role").contains("group"))
      assert(popover.attValueOpt("aria-label").contains("Published versions"))

      val popPills = popover.querySelectorAllT(".fr-table-pill")
      assert(popPills.length == 3)

      assert(popPills(0).localName == "a")
      assert(popPills(0).attValueOpt("href").contains("/fr/acme/order/summary?form-version=1"))
      assert(popPills(0).attValueOpt("title").contains("Published version 1 — Available — Open Summary"))
      assert(popPills(0).hasClass("fr-pill-success"))

      assert(popPills(1).localName == "span")
      assert(popPills(1).attValueOpt("href").isEmpty)
      assert(popPills(1).hasClass("fr-pill-unavailable"))

      assert(popPills(2).localName == "a")
      assert(popPills(2).attValueOpt("href").contains("/fr/acme/order/new?form-version=3"))

      // Prevent jsdom navigation on click while still exercising the close handler
      popPills(0).addEventListener("click", (e: dom.MouseEvent) => e.preventDefault())
      popPills(0).click()
      assert(! popover.hasClass(SearchResultsTableSupport.PopoverOpenClass))
    }
  }
}
