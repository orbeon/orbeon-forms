/**
 * Copyright (C) 2010 Orbeon, Inc.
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
package org.orbeon.oxf.xml.dom

import org.orbeon.dom.{Document, Element}
import org.scalatest.funspec.AnyFunSpec


class ComparatorUtilsTest extends AnyFunSpec {

  describe("IOSupport DOM serialization") {

    it("must serialize DOM in normal, pretty, and compact formats") {
      val document    = Document()
      val rootElement = Element("div")
      document.setRootElement(rootElement)

      rootElement.addText("    ")
      val bElement = Element("b")
      bElement.addText("bold")
      rootElement.add(bElement)
      rootElement.addText("    ")

      // Normal output
      assert("<div>    <b>bold</b>    </div>" === IOSupport.domToStringJava(document))

      // Formatted output
      assert("\n<div>\n    <b>bold</b>\n</div>" === IOSupport.domToPrettyStringJava(document))

      // Compact output
      assert("<div><b>bold</b></div>" === IOSupport.domToCompactStringJava(document))
    }
  }
}
