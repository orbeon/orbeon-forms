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

import org.jsoup.Jsoup
import org.orbeon.io.CharsetNames
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xml.XMLConstants.{XS_INTEGER_QNAME, XS_STRING_QNAME}
import org.scalatest.funspec.AnyFunSpecLike

import scala.jdk.CollectionConverters.*


class TocTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with FormRunnerSupport
     with AnyFunSpecLike {

  describe("Non-wizard Table of Contents") {

    it("must render section links in static readonly view mode") {

      val tocAttrs = propertiesOverride(
        PropertyParams(Map.empty, "oxf.fr.detail.toc.modes.tests.wizard",        XS_STRING_QNAME,  "view"),
        PropertyParams(Map.empty, "oxf.fr.detail.toc.min-sections.tests.wizard", XS_INTEGER_QNAME, "1"),
        PropertyParams(Map.empty, "oxf.fr.detail.toc.position.tests.wizard",     XS_STRING_QNAME,  "left")
      )

      val (_, content, response) =
        runFormRunnerReturnContent(
          app        = "tests",
          form       = "wizard",
          mode       = "view",
          attributes = tocAttrs
        )

      assert(response.statusCode == 200)

      val doc = Jsoup.parse(new String(content.body, CharsetNames.Utf8))

      assert(doc.selectFirst(".fr-toc-with-body.fr-toc-position-left") != null)

      val tocTitles =
        doc
          .select(".fr-toc .nav > li > span.xforms-trigger:not(.xforms-disabled) > .btn-link > .fr-toc-title")
          .asScala
          .map(_.text().trim)
          .toList

      assert(tocTitles == List("Section 1", "Section 2", "Section 3"))
    }
  }
}
