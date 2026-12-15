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

import org.scalatest.funspec.FixtureAnyFunSpecLike

import scala.collection.mutable.ListBuffer


trait FormBuilderSmokeTests {
  this: FixtureAnyFunSpecLike & ClientTestSupport =>

  describe("Form Builder smoke test") {
    it("must load Form Builder, insert a Text Field control on the canvas, and report no errors") { _ =>
      withNewFormBuilderForm { window =>
        val page       = window.xformsWindow.page
        val pageErrors = ListBuffer.empty[String]
        page.onPageError(err => pageErrors += err)

        val fb = FormBuilderPage(window)
        fb.switchToolboxTab("Controls")
        fb.selectGridCell(0)
        fb.insertControlByTitle("Text Field")

        PlaywrightLocatorSupport.waitForVisible(
          page.locator("[id='fb≡section-1-section≡grid-1-grid≡control-1-control']")
        )
        PlaywrightLocatorSupport.assertNoXFormsErrorDialog(page)
        assert(pageErrors.isEmpty, s"Unexpected browser page errors: ${pageErrors.mkString(", ")}")
      }
    }
  }
}
