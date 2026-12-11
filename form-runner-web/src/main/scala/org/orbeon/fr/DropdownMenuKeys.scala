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

import org.orbeon.web.DomEventNames
import org.orbeon.web.DomSupport.*
import org.scalajs.dom
import org.scalajs.dom.html


// Arrow keys, Home, and End in the Bootstrap dropdown menus. Bootstrap opens and closes the menus, but it can only move
// the focus to a .dropdown-item. In our menus this class is on the li, which can't get the focus, or is not there.
object DropdownMenuKeys {

  private val ToggleSelector   = "[data-orbeon-bs-toggle = 'dropdown']"
  private val MenuSelector     = ".dropdown-menu"
  private val OpenMenuSelector = s"$MenuSelector.show"

  // With :scope, the li is in the menu. Without it, the li can also be around the menu, as in the navbar.
  private val ItemSelector     = ":scope li:not(.disabled) :is(a, button):not(:disabled, .xforms-help)"

  // Bootstrap also listens to the document in the capture phase. Its listener comes first, so the menu is already open
  // when an arrow key is pressed on the button.
  def init(): Unit =
    dom.document.addEventListener(DomEventNames.KeyDown, (e: dom.KeyboardEvent) => onKeyDown(e), useCapture = true)

  private def onKeyDown(e: dom.KeyboardEvent): Unit =
    e.target match {
      case target: html.Element if ! target.matches("input, textarea") =>
        openMenuOpt(target).foreach { menu =>
          val items = menu.querySelectorAllT(ItemSelector).filter(_.isVisible)
          val index = items.indexWhere(_.contains(target))
          val last  = items.size - 1

          val nextOpt =
            e.key match {
              case "ArrowDown"                     => Some(math.min(index + 1, last))
              case "ArrowUp"                       => Some(if (index == -1) last else math.max(index - 1, 0))
              case "Home" if menu.contains(target) => Some(0)
              case "End"  if menu.contains(target) => Some(last)
              case _                               => None
            }

          nextOpt.filter(items.indices.contains).foreach { next =>
            e.preventDefault()
            items(next).focus()
          }
        }
      case _ =>
    }

  private def openMenuOpt(elem: html.Element): Option[html.Element] =
    elem.closestOpt(ToggleSelector)
      .orElse(elem.closestOpt(MenuSelector).flatMap(_.previousElementSiblings(ToggleSelector).nextOption()))
      .flatMap(_.nextElementSiblings(OpenMenuSelector).nextOption())
}
