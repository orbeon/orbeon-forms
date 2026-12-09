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

import org.orbeon.fr.{PreviewDevice, PreviewDeviceCategory, PreviewDevicesJSON}
import org.scalatest.funspec.AnyFunSpecLike


class ThemeEditorTest extends AnyFunSpecLike {

  private val Phone   = PreviewDevice("phone",   "Phone",   400,  800, PreviewDeviceCategory.Mobile)
  private val Laptop  = PreviewDevice("laptop",  "Laptop",  1280, 800, PreviewDeviceCategory.Desktop)
  private val Devices = List(Phone, Laptop)

  describe("Options of the preview kept in the browser") {

    it("must keep what is stored if it is still a choice, else the defaults") {
      assert(
        ThemeEditor.validOptions(Map("scheme" -> "dark", "device" -> "phone", "zoom" -> "0.75"), Devices, "light") ==
          ThemeEditor.Options("dark", "phone", "0.75")
      )
      assert(
        ThemeEditor.validOptions(Map("scheme" -> "sepia", "device" -> "gone", "zoom" -> "3"), Devices, "dark") ==
          ThemeEditor.Options("dark", "laptop", "fit")
      )
      assert(ThemeEditor.validOptions(Map("device" -> "responsive"), Devices, "light").device == "responsive")
      assert(ThemeEditor.validOptions(Map.empty, List(Phone), "light") == ThemeEditor.Options("light", "responsive", "fit"))
    }
  }

  describe("Layout of the preview of a device") {

    it("must scale a phone down to fit the width and the height of the space, and never up") {
      assert(ThemeEditor.frameLayout(Phone, "fit", 200, 2000) == ThemeEditor.FrameLayout(400, 800, 0.5, 0.5))
      assert(ThemeEditor.frameLayout(Phone, "fit", 2000, 200) == ThemeEditor.FrameLayout(400, 800, 0.25, 0.25))
      assert(ThemeEditor.frameLayout(Phone, "fit", 2000, 2000) == ThemeEditor.FrameLayout(400, 800, 1, 1))
    }

    it("must give a desktop the height of the space, and fit its width only") {
      assert(ThemeEditor.frameLayout(Laptop, "fit", 640, 600) == ThemeEditor.FrameLayout(1280, 1200, 0.5, 0.5))
      assert(ThemeEditor.frameLayout(Laptop, "fit", 1280, 300) == ThemeEditor.FrameLayout(1280, 800, 1, 1))
    }

    it("must use the zoom chosen instead of the scale which fits") {
      assert(ThemeEditor.frameLayout(Phone, "0.75", 200, 2000) == ThemeEditor.FrameLayout(400, 800, 0.75, 0.5))
      assert(ThemeEditor.frameLayout(Laptop, "1.25", 640, 1000) == ThemeEditor.FrameLayout(1280, 800, 1.25, 0.5))
    }

    it("must take the usual device of a category, else its first device") {
      assert(PreviewDevicesJSON.defaultDevice(PreviewDevicesJSON.DefaultDevices, PreviewDeviceCategory.Tablet).map(_.id).contains("ipad-air"))
      assert(PreviewDevicesJSON.defaultDevice(Devices, PreviewDeviceCategory.Mobile).contains(Phone))
      assert(PreviewDevicesJSON.defaultDevice(Devices, PreviewDeviceCategory.Tablet).isEmpty)
    }
  }

  describe("Contrast of two colors") {

    it("must give the WCAG 2 ratio, whatever the order of the colors") {
      assert(math.abs(ThemeEditor.contrastRatio("#000000", "#ffffff") - 21) < 1e-9)
      assert(ThemeEditor.contrastRatio("#ffffff", "#000000") == ThemeEditor.contrastRatio("#000000", "#ffffff"))
      assert(ThemeEditor.contrastRatio("#777777", "#777777") == 1.0)
      // 4.54:1, the usual example of a gray which just passes AA on white
      assert(math.abs(ThemeEditor.contrastRatio("#767676", "#ffffff") - 4.54) < 0.01)
      assert(ThemeEditor.contrastRatio("#767676", "#ffffff") >= ThemeEditor.AA)
      assert(ThemeEditor.contrastRatio("#777777", "#ffffff") <  ThemeEditor.AA)
    }

    it("must tell a color with an alpha from an opaque one") {
      assert(  ThemeEditor.isOpaque("#1043a8"))
      assert(! ThemeEditor.isOpaque("#1043a880"))
    }
  }
}
