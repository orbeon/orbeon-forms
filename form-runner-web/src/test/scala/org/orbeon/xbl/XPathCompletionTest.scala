package org.orbeon.xbl

import org.orbeon.xbl.XPathCompletion.ListPlacement
import org.scalatest.funspec.AnyFunSpecLike


class XPathCompletionTest extends AnyFunSpecLike {

  describe("Placement of the completion list") {

    def placement(left: Double, lineTop: Double, listHeight: Double): ListPlacement =
      XPathCompletion.computeListPlacement(
        left           = left,
        lineTop        = lineTop,
        lineBottom     = lineTop + 20,
        listWidth      = 200,
        listHeight     = listHeight,
        viewportWidth  = 1000,
        viewportHeight = 800
      )

    it("is below the line of the caret when there is enough space") {
      assert(placement(left = 100, lineTop = 100, listHeight = 300) == ListPlacement(left = 100, top = 120, maxHeight = 672))
    }

    it("is above the line of the caret when the list only fits there") {
      assert(placement(left = 100, lineTop = 700, listHeight = 300) == ListPlacement(left = 100, top = 396, maxHeight = 688))
    }

    it("stays below, with a limited height, when there is less space above") {
      assert(placement(left = 100, lineTop = 300, listHeight = 600) == ListPlacement(left = 100, top = 320, maxHeight = 472))
    }

    it("stays above, with a limited height, when the list fits nowhere") {
      assert(placement(left = 100, lineTop = 500, listHeight = 600) == ListPlacement(left = 100, top = 8, maxHeight = 488))
    }

    it("doesn't go over the right edge of the window") {
      assert(placement(left = 900, lineTop = 100, listHeight = 300).left == 792)
    }
  }
}
