/**
 *  Copyright (C) 2011 Orbeon, Inc.
 *
 *  This program is free software; you can redistribute it and/or modify it under the terms of the
 *  GNU Lesser General Public License as published by the Free Software Foundation; either version
 *  2.1 of the License, or (at your option) any later version.
 *
 *  This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 *  without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 *  See the GNU Lesser General Public License for more details.
 *
 *  The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
 */
package org.orbeon.oxf.xforms.analysis

import org.orbeon.oxf.common.Version
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.oxf.xml.dom.Converter.*
import org.scalatest.funspec.AnyFunSpecLike


class VariableDependenciesTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike {

  describe("variable with intermediate control") {

    val TestDoc =
      <xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
           xmlns:xf="http://www.w3.org/2002/xforms"
           xmlns:ev="http://www.w3.org/2001/xml-events"
           xmlns:xs="http://www.w3.org/2001/XMLSchema"
           xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
        <xh:head>
          <xf:model id="model" xxf:encrypt-item-values="false" xxf:xpath-analysis="true">
            <xf:instance id="instance">
              <form>
                <lang>en</lang>
                <label lang="en">Name</label>
                <label lang="fr">Nom</label>
              </form>
            </xf:instance>
          </xf:model>
        </xh:head>
        <xh:body>
          <xf:var id="my-var" name="lang" value="label[@lang = ../lang]"/>

          <xf:input id="my-input" ref="lang"/>

          <xf:output id="my-output" value="''">
            <xf:label ref="$lang"/>
          </xf:output>
        </xh:body>
      </xh:html>.toDocument

    it("must pass all checks") {
      assume(Version.isPE)
      withTestExternalContext { _ =>
        withActionAndDoc(setupDocument(TestDoc)) {

          assert(getControl("my-output").getLabel(EventCollector.Throw).contains("Name"))

          setControlValue("my-input", "fr")

          assert(getControl("my-output").getLabel(EventCollector.Throw).contains("Nom"))
        }
      }
    }
  }

  describe("#7982: variable with context-dependent function without argument") {

    val TestDoc =
      <xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
           xmlns:xf="http://www.w3.org/2002/xforms"
           xmlns:ev="http://www.w3.org/2001/xml-events"
           xmlns:xs="http://www.w3.org/2001/XMLSchema"
           xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
        <xh:head>
          <xf:model id="model" xxf:encrypt-item-values="false" xxf:xpath-analysis="true">
            <xf:instance id="instance">
              <form>
                <checkboxes>1</checkboxes>
              </form>
            </xf:instance>
            <xf:var name="checkboxes" value="checkboxes"/>
          </xf:model>
        </xh:head>
        <xh:body>
          <xf:input id="my-input" ref="checkboxes"/>
          <xf:output id="my-output" value="$checkboxes/xxf:split() = '2'"/>
        </xh:body>
      </xh:html>.toDocument

    it("must update output when variable dependency changes") {
      assume(Version.isPE)
      withTestExternalContext { _ =>
        withActionAndDoc(setupDocument(TestDoc)) {

          assert(getControlValue("my-output") == "false")

          setControlValue("my-input", "1 2")

          assert(getControlValue("my-output") == "true")
        }
      }
    }
  }

  describe("refresh from the model of a component, between a structural change and a value change in the outer model") {

    val TestDoc =
      <xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
           xmlns:xf="http://www.w3.org/2002/xforms"
           xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
           xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
           xmlns:xbl="http://www.w3.org/ns/xbl"
           xmlns:xxbl="http://orbeon.org/oxf/xml/xbl">
        <xh:head>
          <xf:model id="model" xxf:xpath-analysis="true">
            <xf:instance id="instance">
              <_>
                <items/>
                <value>before</value>
              </_>
            </xf:instance>
          </xf:model>
          <xbl:xbl>
            <xbl:binding id="fr-foo" element="fr|foo" xxbl:mode="binding">
              <xbl:handlers>
                <xbl:handler event="fr-update" phase="target">
                  <xf:insert context="xxf:binding('fr-foo')" origin="xf:element('item')"/>
                  <xf:refresh/>
                  <xf:setvalue ref="xxf:binding('fr-foo')/../value" value="'after'"/>
                </xbl:handler>
              </xbl:handlers>
              <xbl:implementation>
                <xf:model id="foo-model">
                  <xf:instance id="foo-instance">
                    <_/>
                  </xf:instance>
                </xf:model>
              </xbl:implementation>
              <xbl:template>
                <xf:group/>
              </xbl:template>
            </xbl:binding>
          </xbl:xbl>
        </xh:head>
        <xh:body>
          <fr:foo id="my-foo" ref="items"/>
          <xf:output id="my-output" value="value"/>
        </xh:body>
      </xh:html>.toDocument

    it("must update the output with the value set after the refresh") {
      assume(Version.isPE)
      withTestExternalContext { _ =>
        withActionAndDoc(setupDocument(TestDoc)) {

          assert(getControlValue("my-output") == "before")

          document.withOutermostActionHandler {
            dispatch(name = "fr-update", effectiveId = "my-foo")
          }

          assert(getControlValue("my-output") == "after")
        }
      }
    }
  }
}
