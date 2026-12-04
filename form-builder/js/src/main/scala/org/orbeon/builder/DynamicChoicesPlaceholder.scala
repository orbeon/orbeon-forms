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
package org.orbeon.builder

import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.web.DomSupport.*
import org.orbeon.xforms.AjaxClient
import org.scalajs.dom.{document, html}


object DynamicChoicesPlaceholder {

  import Private.*

  def init(): Unit = {
    Option(document.body).foreach(syncAll)
    AjaxClient.ajaxResponseProcessed.add(_ => Option(document.body).foreach(syncAll))
  }

  private[builder] def syncAll(root: html.Element): Unit = {
    val datasetPrefix = messageText(root, ".fb-messages .fb-message-choices-dataset", "Choices from dataset")
    val repeatPrefix  = messageText(root, ".fb-messages .fb-message-choices-repeat",  "Choices from repeat")
    val xpathPrefix   = messageText(root, ".fb-messages .fb-message-choices-xpath",   "Choices from XPath")

    for {
      itemsEl <- root.querySelectorAllT(".fb-main .xforms-items[data-fb-choices-label]")
      if itemsEl.closestOpt("[data-fb-choices-source]").isEmpty
    } {
      itemsEl.removeAttribute("data-fb-choices-label")
      if (itemsEl.hasAttribute("data-fb-choices-title-set")) {
        itemsEl.removeAttribute("title")
        itemsEl.removeAttribute("data-fb-choices-title-set")
      }
    }

    for {
      ctrlEl <- root.querySelectorAllT(".fb-main [data-fb-choices-source]")
      source <- Option(ctrlEl.getAttribute("data-fb-choices-source")).flatMap(_.trimAllToOpt)
    } {
      val detailOpt = Option(ctrlEl.getAttribute("data-fb-choices-detail")).flatMap(_.trimAllToOpt)
      val prefix = source match {
        case "dataset" => datasetPrefix
        case "repeat"  => repeatPrefix
        case _         => xpathPrefix
      }
      val label = detailOpt match {
        case Some(detail) => s"$prefix: $detail"
        case None         => prefix
      }
      for (itemsEl <- ctrlEl.querySelectorAllT(".xforms-items")) {
        itemsEl.setAttribute("data-fb-choices-label", label)
        itemsEl.setAttribute("title", label)
        itemsEl.setAttribute("data-fb-choices-title-set", "true")
      }
    }
  }

  private object Private {

    def messageText(root: html.Element, selector: String, default: String): String =
      root
        .querySelectorOpt(selector)
        .flatMap(el => Option(el.textContent))
        .flatMap(_.trimAllToOpt)
        .getOrElse(default)
  }
}
