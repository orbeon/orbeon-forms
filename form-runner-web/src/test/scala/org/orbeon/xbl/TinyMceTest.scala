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
package org.orbeon.xbl

import org.orbeon.facades.TinyMce
import org.orbeon.facades.TinyMce.TinyMceDefaultConfig
import org.scalatest.funspec.AnyFunSpecLike


class TinyMceTest extends AnyFunSpecLike {

  describe("TinyMceDefaultConfig") {

    it("uses paragraph as the default root block") {
      assert(TinyMceDefaultConfig.forced_root_block.toOption.contains("p"))
    }
  }

  describe("TinyMce.normalizeContent") {

    it("normalizes empty paragraph and div placeholders to an empty string") {
      assert(TinyMce.normalizeContent("")               == "")
      assert(TinyMce.normalizeContent("<p>\u00a0</p>")  == "")
      assert(TinyMce.normalizeContent("<div>\u00a0</div>") == "")
    }

    it("preserves non-empty HTML content") {
      val html = "<p>Lead-in:</p><ul><li>First</li><li>Second</li></ul>"
      assert(TinyMce.normalizeContent(html) == html)
    }
  }
}
