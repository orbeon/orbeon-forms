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

import org.orbeon.io.CharsetNames
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.scalatest.funspec.AnyFunSpecLike


class AccessibleNamesTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with FormRunnerSupport
     with AnyFunSpecLike {

  private def renderWizardTestForm(): String = {
    val (_, content, _) = runFormRunnerReturnContent("tests", "wizard", "new")
    new String(content.body, CharsetNames.Utf8)
  }

  private def buttonMarkup(html: String, staticId: String): String =
    s"""(?s)<button id="[^"]*$staticId[^"]*"[^>]*>.*?</button>""".r.findFirstIn(html).getOrElse(fail(s"no `$staticId` button"))

  describe("#4393: compact wizard navigation") {
    it("gives the previous and next buttons an accessible name") {
      val html = renderWizardTestForm()
      assert(buttonMarkup(html, "fr-wizard-prev").contains("""<span class="visually-hidden">Previous</span>"""))
      assert(buttonMarkup(html, "fr-wizard-next").contains("""<span class="visually-hidden">Next</span>"""))
    }
  }

  describe("Status icons") {
    it("doesn't hide the focusable \"No errors\" icon from screen readers") {
      val html = renderWizardTestForm()
      val icon = """<i [^>]*fr-status-valid[^>]*>""".r.findFirstIn(html).getOrElse(fail("no `fr-status-valid` icon"))
      assert(icon.contains("""tabindex="0""""))
      assert(icon.contains("""aria-hidden="false""""))
    }
  }
}
