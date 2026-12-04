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

import io.circe.parser
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, XFormsSupport}
import org.orbeon.oxf.xforms.analysis.controls.AttributeControl
import org.orbeon.oxf.xforms.control.controls.XXFormsAttributeControl
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.oxf.xml.dom.Converter.*
import org.scalatest.funspec.AnyFunSpecLike


class TinyMceConfigTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with XFormsSupport {

  describe("Default HugeRTE configuration properties (#8152)") {

    for {
      (desc, app, form) <- List(
        ("Form Runner default (oxf.xforms.xbl.fr.tinymce.config)",                "acme",   "sample"),
        ("Form Builder (oxf.xforms.xbl.fr.tinymce.config.orbeon.builder)", "orbeon", "builder")
      )
    } {
      it(s"passes valid JSON with forced_root_block 'p' for $desc") {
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
                    <rich-text/>
                  </form>
                </xf:instance>
              </xf:model>
              <xf:model id="fr-parameters-model">
                <xf:instance id="fr-parameters-instance">
                  <request>
                    <app>{app}</app>
                    <form>{form}</form>
                    <form-version>1</form-version>
                    <document/>
                    <mode>new</mode>
                  </request>
                </xf:instance>
              </xf:model>
            </xh:head>
            <xh:body>
              <fr:tinymce id="my-tinymce" ref="rich-text"/>
            </xh:body>
          </xh:html>.toDocument

        withTestExternalContext { implicit ec =>
          withXFormsDocument(xhtml) { doc =>
            val configAttrOpt =
              doc.controls.getCurrentControlTree.effectiveIdsToControls.values
                .collectFirst {
                  case a: XXFormsAttributeControl
                    if a.effectiveId.startsWith("my-tinymce≡") &&
                       a.staticControl.asInstanceOf[AttributeControl].attributeName == "data-tinymce-config" =>
                      a.getValue(EventCollector.Throw)
                }

            assert(configAttrOpt.isDefined)
            val parsed = parser.parse(configAttrOpt.get)
            assert(parsed.isRight)
            assert(parsed.toOption.flatMap(_.hcursor.get[String]("forced_root_block").toOption).contains("p"))
          }
        }
      }
    }
  }
}
