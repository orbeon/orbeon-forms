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
import org.scalajs.dom.{KeyboardEvent, KeyboardEventInit, html}
import org.scalatest.funspec.AnyFunSpecLike

import scala.scalajs.js


class DropdownMenuKeysTest extends AnyFunSpecLike with CleanDocumentBody {

  DropdownMenuKeys.init()

  // Bootstrap is not there: the menu is open from the start
  private def addMenu(items: String, toggleAttribute: String = "data-orbeon-bs-toggle", menuClass: String = "dropdown-menu show"): html.Element = {
    dom.document.body.innerHTML =
      s"""<div class="dropdown">
         |  <button id="toggle" $toggleAttribute="dropdown">Menu</button>
         |  <ul class="$menuClass">$items</ul>
         |</div>""".stripMargin
    // jsdom has no layout: say which elements are visible
    dom.document.querySelectorAllT("li a, li button").foreach { elem =>
      val rects = if (elem.closestOpt(".xforms-hidden").isEmpty) js.Array(new js.Object) else js.Array[js.Object]()
      elem.asInstanceOf[js.Dynamic].getClientRects = (() => rects): js.Function0[js.Array[js.Object]]
    }
    val toggle = dom.document.getElementByIdT("toggle")
    toggle.focus()
    toggle
  }

  // Returns the id of the element which has the focus after each key
  private def press(keys: String*): List[String] =
    keys.toList.map { k =>
      dom.document.activeElement.dispatchEvent(
        new KeyboardEvent("keydown", new KeyboardEventInit { key = k; bubbles = true; cancelable = true })
      )
      dom.document.activeElement.id
    }

  private val TriggerItems =
    """<li class="dropdown-header">Group</li>
      |<li class="dropdown-item"><span class="xforms-trigger"><button id="a">A</button></span></li>
      |<li class="dropdown-item disabled"><span class="xforms-trigger"><button id="b">B</button></span></li>
      |<li class="dropdown-item xforms-hidden"><span class="xforms-trigger"><button id="c">C</button></span></li>
      |<li class="dropdown-divider"></li>
      |<li><span class="xforms-trigger"><button id="help" class="xforms-help"></button><button id="d">D</button></span></li>
      |<li class="dropdown-item"><span class="xforms-trigger"><button id="e" disabled="disabled">E</button></span></li>
      |<li class="dropdown-item"><span class="xforms-trigger"><button id="f">F</button></span></li>""".stripMargin

  describe("Keys in the dropdown menus") {

    it("must move the focus between the enabled and visible items") {
      addMenu(TriggerItems)
      assert(press("ArrowDown", "ArrowDown", "ArrowDown", "ArrowDown") == List("a", "d", "f", "f"))
      assert(press("ArrowUp", "ArrowUp", "ArrowUp")                    == List("d", "a", "a"))
      assert(press("End", "Home")                                      == List("f", "a"))
    }

    it("must move the focus from the button to the last item with the up arrow key") {
      addMenu(TriggerItems)
      assert(press("ArrowUp") == List("f"))
    }

    it("must support links without the `dropdown-item` class") {
      addMenu("""<li><a id="a" href="#" tabindex="-1">A</a></li><li class="disabled"><a id="b" href="#">B</a></li><li><a id="c" href="#">C</a></li>""")
      assert(press("ArrowDown", "ArrowDown", "Home") == List("a", "c", "a"))
    }

    it("must ignore Home and End on the button, and the other keys") {
      addMenu(TriggerItems)
      assert(press("Home", "End", "a", "Enter") == List("toggle", "toggle", "toggle", "toggle"))
    }

    it("must ignore closed menus, and the menus of another copy of Bootstrap") {
      addMenu(TriggerItems, menuClass = "dropdown-menu")
      assert(press("ArrowDown") == List("toggle"))
      addMenu(TriggerItems, toggleAttribute = "data-bs-toggle")
      assert(press("ArrowDown") == List("toggle"))
    }
  }
}
