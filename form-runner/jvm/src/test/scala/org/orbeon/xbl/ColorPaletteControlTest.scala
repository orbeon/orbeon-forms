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

import org.orbeon.oxf.properties.Properties
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, XFormsSupport}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.analysis.controls.AttributeControl
import org.orbeon.oxf.xforms.control.controls.XXFormsAttributeControl
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.oxf.xml.dom.Converter.*
import org.scalatest.funspec.AnyFunSpecLike


class ColorPaletteControlTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with XFormsSupport {

  describe("Shared color-palette resolution across fr:color, fr:wpaint, and fr:tinymce") {

    it("resolves default oxf.fr.color-palette and respects per-control color-palette attribute overrides") {
      val expectedDefault =
        Properties.instance.getPropertySet.getString("oxf.fr.color-palette.*.*", "").trimAllToEmpty
      assert(expectedDefault.splitTo[List]().size == 24)

      val customPalette = "#111111 #222222 #333333"

      val xhtml =
        <xh:html
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model
              id="fr-form-model"
              xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary">
              <xf:instance id="fr-form-instance">
                <form>
                  <color-default/>
                  <color-custom/>
                  <wpaint-default/>
                  <wpaint-custom/>
                  <tinymce-default/>
                  <tinymce-custom/>
                </form>
              </xf:instance>
            </xf:model>
            <xf:model id="fr-parameters-model">
              <xf:instance id="fr-parameters-instance">
                <request>
                  <app>acme</app>
                  <form>palette-test</form>
                  <form-version>1</form-version>
                  <document/>
                  <mode>new</mode>
                </request>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:color id="color-default" ref="color-default"/>
            <fr:color id="color-custom" ref="color-custom" color-palette={customPalette}/>
            <fr:wpaint id="wpaint-default" ref="wpaint-default"/>
            <fr:wpaint id="wpaint-custom" ref="wpaint-custom" color-palette={customPalette}/>
            <xf:textarea id="tinymce-default" mediatype="text/html" ref="tinymce-default"/>
            <xf:textarea id="tinymce-custom" mediatype="text/html" ref="tinymce-custom" color-palette={customPalette}/>
          </xh:body>
        </xh:html>.toDocument

      withTestExternalContext { implicit ec =>
        withXFormsDocument(xhtml) { doc =>
          def paletteAttrFor(controlId: String): Option[String] =
            doc.controls.getCurrentControlTree.effectiveIdsToControls.values
              .collectFirst {
                case a: XXFormsAttributeControl
                  if a.effectiveId.startsWith(s"$controlId≡") &&
                     a.staticControl.asInstanceOf[AttributeControl].attributeName == "data-color-palette" =>
                    a.getValue(EventCollector.Throw)
              }

          assert(paletteAttrFor("color-default").contains(expectedDefault))
          assert(paletteAttrFor("color-custom").contains(customPalette))
          assert(paletteAttrFor("wpaint-default").contains(expectedDefault))
          assert(paletteAttrFor("wpaint-custom").contains(customPalette))
          assert(paletteAttrFor("tinymce-default").contains(expectedDefault))
          assert(paletteAttrFor("tinymce-custom").contains(customPalette))
        }
      }
    }
  }
}
