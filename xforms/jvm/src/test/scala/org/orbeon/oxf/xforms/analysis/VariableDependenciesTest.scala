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
import org.orbeon.xforms.XFormsId.buildEffectiveId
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

  describe("#7506: component with nested model inside repeat") {

    def makeTestDoc =
      <xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
           xmlns:xf="http://www.w3.org/2002/xforms"
           xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
           xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
           xmlns:xbl="http://www.w3.org/ns/xbl"
           xmlns:xxbl="http://orbeon.org/oxf/xml/xbl">
        <xh:head>
          <xf:model id="model" xxf:xpath-analysis="true" xxf:encrypt-item-values="false">
            <xf:instance id="instance">
              <_>
                <show>true</show>
                <shared>init</shared>
                <item>one</item>
                <item>two</item>
                <item>three</item>
              </_>
            </xf:instance>
            <xf:delete event="test-delete-first" ref="item[1]"/>
            <xf:delete event="test-delete-last"  ref="item[last()]"/>
            <xf:delete event="test-delete-all"   ref="item"/>
            <xf:insert event="test-insert-four"  context="instance('instance')" ref="item" origin="xf:element('item', 'four')"/>
            <xf:setvalue event="test-set-shared" ref="shared" value="'updated'"/>
            <xf:setvalue event="test-hide"       ref="show"   value="'false'"/>
            <xf:setvalue event="test-show"       ref="show"   value="'true'"/>
          </xf:model>
          <xbl:xbl>
            <!-- Component without cross-model dependency: only the removed iteration's model is structurally modified -->
            <xbl:binding id="fr-local-comp" element="fr|local-comp" xxbl:mode="binding">
              <xbl:handlers>
                <xbl:handler event="fr-mutate-and-delete-first" phase="target">
                  <xf:insert model="local-model" context="instance('local-instance')" ref="opt" origin="xf:element('opt', 'c')"/>
                  <xf:delete xxbl:scope="outer" ref="instance('instance')/item[1]"/>
                </xbl:handler>
              </xbl:handlers>
              <xbl:implementation>
                <xf:model id="local-model">
                  <xf:instance id="local-instance">
                    <_>
                      <local>local-val</local>
                      <opt>a</opt>
                      <opt>b</opt>
                    </_>
                  </xf:instance>
                  <xf:insert
                    event="xforms-disabled"
                    observer="local-group"
                    context="instance('local-instance')"
                    origin="xf:attribute('disabled', 'true')"/>
                </xf:model>
              </xbl:implementation>
              <xbl:template>
                <xf:group id="local-group" model="local-model">
                  <xf:var name="inner-local" value="instance('local-instance')/local"/>
                  <xf:output id="local-output" value="$inner-local">
                    <xf:label ref="instance('local-instance')/local"/>
                  </xf:output>
                  <xf:select1 id="local-select" ref="instance('local-instance')/local">
                    <xf:itemset ref="instance('local-instance')/opt">
                      <xf:label ref="."/>
                      <xf:value ref="."/>
                    </xf:itemset>
                  </xf:select1>
                </xf:group>
              </xbl:template>
            </xbl:binding>

            <!-- Component with cross-model dependency (#7492) on outer `instance` -->
            <xbl:binding id="fr-cross-comp" element="fr|cross-comp" xxbl:mode="binding">
              <xbl:implementation>
                <xf:model id="cross-model">
                  <xf:instance id="cross-instance">
                    <_>
                      <local>cross-val</local>
                    </_>
                  </xf:instance>
                  <xf:insert
                    event="xforms-disabled"
                    observer="cross-group"
                    context="instance('cross-instance')"
                    origin="xf:attribute('disabled', 'true')"/>
                </xf:model>
              </xbl:implementation>
              <xbl:template>
                <xf:group id="cross-group" model="cross-model">
                  <xf:var name="outer-item"   value="xxf:binding('fr-cross-comp')"/>
                  <xf:var name="outer-shared" value="xxf:instance('instance')/shared"/>
                  <xf:var name="inner-local"  value="instance('cross-instance')/local"/>
                  <xf:output id="cross-output" value="concat($outer-item, ':', $inner-local, ':', $outer-shared)"/>
                </xf:group>
              </xbl:template>
            </xbl:binding>
          </xbl:xbl>
        </xh:head>
        <xh:body>
          <xf:group ref=".[show = 'true']">
            <xf:repeat id="item-repeat" ref="item">
              <fr:local-comp id="my-local" ref="."/>
              <fr:cross-comp id="my-cross" ref="."/>
            </xf:repeat>
          </xf:group>
        </xh:body>
      </xh:html>.toDocument

    it("must remove first and last iterations without crashing and keep dependent values updated") {
      assume(Version.isPE)
      withTestExternalContext { _ =>
        withActionAndDoc(setupDocument(makeTestDoc)) {

          def localOutId(i: Int)    = buildEffectiveId("my-local≡local-output", List(i))
          def localSelectId(i: Int) = buildEffectiveId("my-local≡local-select", List(i))
          def crossOutId(i: Int)    = buildEffectiveId("my-cross≡cross-output", List(i))

          for ((expectedItem, idx) <- List("one", "two", "three").zipWithIndex) {
            val i = idx + 1
            assert(getControlValue(localOutId(i)) == "local-val")
            assert(getControl(localOutId(i)).getLabel(EventCollector.Throw).contains("local-val"))
            assert(getItemset(localSelectId(i)) == """[{"label":"a","value":"a"},{"label":"b","value":"b"}]""")
            assert(getControlValue(crossOutId(i)) == s"$expectedItem:cross-val:init")
          }

          // Delete first iteration (3 -> 2): iterations 2 and 3 shift to 1 and 2
          document.withOutermostActionHandler {
            dispatch(name = "test-delete-first", effectiveId = "model")
          }

          assert(document.findControlByEffectiveId(localOutId(3)).isEmpty)
          assert(getControlValue(localOutId(1)) == "local-val")
          assert(getControl(localOutId(1)).getLabel(EventCollector.Throw).contains("local-val"))
          assert(getItemset(localSelectId(1)) == """[{"label":"a","value":"a"},{"label":"b","value":"b"}]""")
          assert(getControlValue(crossOutId(1)) == "two:cross-val:init")
          assert(getControlValue(crossOutId(2)) == "three:cross-val:init")

          // Delete last iteration (2 -> 1): iteration 1 remains in place
          document.withOutermostActionHandler {
            dispatch(name = "test-delete-last", effectiveId = "model")
          }

          assert(document.findControlByEffectiveId(localOutId(2)).isEmpty)
          assert(getControlValue(crossOutId(1)) == "two:cross-val:init")

          // Cross-model value update still propagates to surviving iteration
          document.withOutermostActionHandler {
            dispatch(name = "test-set-shared", effectiveId = "model")
          }

          assert(getControlValue(crossOutId(1)) == "two:cross-val:updated")
        }
      }
    }

    it("must mutate inner model structurally and delete its iteration in the same action block without crashing") {
      assume(Version.isPE)
      withTestExternalContext { _ =>
        withActionAndDoc(setupDocument(makeTestDoc)) {

          document.withOutermostActionHandler {
            dispatch(name = "fr-mutate-and-delete-first", effectiveId = buildEffectiveId("my-local", List(1)))
          }

          assert(document.findControlByEffectiveId(buildEffectiveId("my-local≡local-select", List(3))).isEmpty)
          assert(getItemset(buildEffectiveId("my-local≡local-select", List(1))) == """[{"label":"a","value":"a"},{"label":"b","value":"b"}]""")
          assert(getControlValue(buildEffectiveId("my-cross≡cross-output", List(1))) == "two:cross-val:init")
        }
      }
    }

    it("must destroy nested XBL containers and models when repeat becomes empty or non-relevant") {
      withTestExternalContext { _ =>
        withActionAndDoc(setupDocument(makeTestDoc)) {

          def modelCount(staticId: String): Int =
            document.allModels.count(_.getId == staticId)

          assert(modelCount("local-model") == 3)
          assert(modelCount("cross-model") == 3)

          // Remove all iterations (3 -> 0)
          document.withOutermostActionHandler {
            dispatch(name = "test-delete-all", effectiveId = "model")
          }

          assert(modelCount("local-model") == 0)
          assert(modelCount("cross-model") == 0)

          // Update outer shared value while empty, then insert a new iteration (0 -> 1)
          document.withOutermostActionHandler {
            dispatch(name = "test-set-shared", effectiveId = "model")
            dispatch(name = "test-insert-four", effectiveId = "model")
          }

          assert(modelCount("local-model") == 1)
          assert(modelCount("cross-model") == 1)
          assert(getControlValue(buildEffectiveId("my-cross≡cross-output", List(1))) == "four:cross-val:updated")

          // Make enclosing group non-relevant (1 -> 0) and then relevant again (0 -> 1)
          document.withOutermostActionHandler {
            dispatch(name = "test-hide", effectiveId = "model")
          }

          assert(modelCount("local-model") == 0)
          assert(modelCount("cross-model") == 0)

          document.withOutermostActionHandler {
            dispatch(name = "test-show", effectiveId = "model")
          }

          assert(modelCount("local-model") == 1)
          assert(modelCount("cross-model") == 1)
          assert(getControlValue(buildEffectiveId("my-cross≡cross-output", List(1))) == "four:cross-val:updated")
        }
      }
    }
  }
}
