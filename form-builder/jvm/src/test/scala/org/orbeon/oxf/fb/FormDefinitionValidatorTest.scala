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
package org.orbeon.oxf.fb

import java.io.{File, FileInputStream}
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.fb.FormDefinitionValidator.*
import org.orbeon.oxf.fb.ValidationIssue.*
import org.orbeon.oxf.fr.SimpleDataMigration.DataMigrationBehavior
import org.orbeon.oxf.fr.XMLNames.{XBL, XH}
import org.orbeon.oxf.fr.permission.Operation
import org.orbeon.oxf.fr.{FormDefinitionHash, Names}
import org.orbeon.oxf.test.{DynamicTestPropertyProvider, ResourceManagerSupport}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.XPath
import org.orbeon.oxf.xml.TransformerUtils
import org.orbeon.oxf.xml.dom.Converter.*
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike


class FormDefinitionValidatorTest
  extends ResourceManagerSupport
     with AnyFunSpecLike {

  private def toRootElem(elem: scala.xml.Elem): NodeInfo =
    elemToNodeInfo(elem)

  describe("Circular dependency detection (#3602)") {

    it("must report no circular dependency for a valid DAG") {
      val form = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <a/>
                    <b/>
                    <c/>
                    <d/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a"/>
                  <xf:bind id="b-bind" name="b" ref="b" calculate="$a + 1"/>
                  <xf:bind id="c-bind" name="c" ref="c" calculate="$a + 2"/>
                  <xf:bind id="d-bind" name="d" ref="d" calculate="$b + $c"/>
                </xf:bind>
              </xf:bind>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="3"><xf:input id="a-control" bind="a-bind"/></fr:c>
                    <fr:c x="4" y="1" w="3"><xf:input id="b-control" bind="b-bind"/></fr:c>
                    <fr:c x="7" y="1" w="3"><xf:input id="c-control" bind="c-bind"/></fr:c>
                    <fr:c x="10" y="1" w="3"><xf:input id="d-control" bind="d-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      assert(validateFormDefinition(form).isEmpty)
    }

    it("must detect a direct self-dependency in calculate") {
      val form = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form><section-1><a/></section-1></form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a" calculate="$a + 1"/>
                </xf:bind>
              </xf:bind>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12"><xf:input id="a-control" bind="a-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val issues = validateFormDefinition(form)
      assert(issues == List(CircularDependency("calculate", List("a"))))
      assert(issues.head.blocking)
    }

    it("must detect a multi-control cycle in calculate and default (including fb: annotated attributes)") {
      val form = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:fb="http://orbeon.org/oxf/xml/form-builder">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <a/>
                    <b/>
                    <c/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a" fb:calculate="$b + 1" fb:default="$c"/>
                  <xf:bind id="b-bind" name="b" ref="b" fb:calculate="$c + 1" fb:default="$a"/>
                  <xf:bind id="c-bind" name="c" ref="c" fb:calculate="$a + 1" fb:default="$b"/>
                </xf:bind>
              </xf:bind>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="4"><xf:input id="a-control" bind="a-bind"/></fr:c>
                    <fr:c x="5" y="1" w="4"><xf:input id="b-control" bind="b-bind"/></fr:c>
                    <fr:c x="9" y="1" w="4"><xf:input id="c-control" bind="c-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val issues = validateFormDefinition(form)
      assert(issues == List(
        CircularDependency("calculate", List("a", "b", "c")),
        CircularDependency("default",   List("a", "b", "c"))
      ))

      assert(hasCircularDependencyForControl(form, "a", "calculate", Some("$b + 1")))
      assert(! hasCircularDependencyForControl(form, "a", "calculate", Some("42")))
    }
  }

  describe("Formula XPath syntax and variable/control reference checks (#5746)") {

    it("must detect invalid XPath syntax, unresolved variables, and unresolved control references") {
      val form = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:var name="my-model-var" value="42"/>
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <a/>
                    <b/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind
                    id="a-bind"
                    name="a"
                    ref="a"
                    calculate="$b + $my-model-var + (let $local := 1 return $local)"
                    relevant="$missing-var = 'yes'"/>
                  <xf:bind
                    id="b-bind"
                    name="b"
                    ref="b"
                    readonly="1 + * 2"
                    calculate="fr:control-string-value('missing-ctrl', false())"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata>
                  <email>
                    <templates>
                      <template name="default">
                        <headers>
                          <header name="To" type="control-value">missing-email-ctrl</header>
                        </headers>
                        <exclude-from-all-control-values>
                          <control>missing-excluded-ctrl</control>
                        </exclude-from-all-control-values>
                        <attach>
                          <control>missing-attach-ctrl</control>
                        </attach>
                      </template>
                    </templates>
                  </email>
                </metadata>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <a class="label">
                      <label>Label A</label>
                      <fr:param type="ControlValueParam">
                        <fr:name>p1</fr:name>
                        <fr:controlName>missing-param-ctrl</fr:controlName>
                      </fr:param>
                      <fr:param type="ExpressionParam">
                        <fr:name>p2</fr:name>
                        <fr:expr>$missing-expr-var</fr:expr>
                      </fr:param>
                    </a>
                  </resource>
                </resources>
              </xf:instance>
              <fr:listener
                version="2018.2"
                events="value-changed"
                controls="a missing-listener-ctrl"
                actions="my-action"/>
              <fr:action name="my-action" version="2018.2">
                <fr:control-setvalue value="$missing-action-var" control="missing-target-ctrl"/>
              </fr:action>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="6"><xf:input id="a-control" bind="a-bind"/></fr:c>
                    <fr:c x="7" y="1" w="6"><xf:input id="b-control" bind="b-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val issues = validateFormDefinition(form)

      assert(issues.contains(UnresolvedVariableReference(Some("a"), "relevant", "missing-var")))
      assert(issues.contains(InvalidXPathExpression(Some("b"), "readonly", "1 + * 2")))
      assert(issues.contains(UnresolvedControlReference(Some("b"), "calculate", "missing-ctrl")))
      assert(issues.contains(UnresolvedControlReference(Some("a"), "param:p1", "missing-param-ctrl")))
      assert(issues.contains(UnresolvedVariableReference(Some("a"), "param:p2", "missing-expr-var")))
      assert(issues.contains(UnresolvedControlReference(None, "email-template:default", "missing-email-ctrl")))
      assert(issues.contains(UnresolvedControlReference(None, "email-template:default", "missing-excluded-ctrl")))
      assert(issues.contains(UnresolvedControlReference(None, "email-template:default", "missing-attach-ctrl")))
      assert(issues.contains(UnresolvedControlReference(None, "listener", "missing-listener-ctrl")))
      assert(issues.contains(UnresolvedControlReference(None, "action:my-action", "missing-target-ctrl")))
      assert(issues.contains(UnresolvedVariableReference(None, "action:my-action", "missing-action-var")))

      // Valid variables ($b, $my-model-var, $local) must not be reported
      assert(! issues.exists {
        case UnresolvedVariableReference(_, _, v) => Set("b", "my-model-var", "local").contains(v)
        case _                                    => false
      })
    }

    it("must allow section-template control names and validate section-name on new actions (#8108)") {
      val form = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <a/>
                  </section-1>
                  <address-us/>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a"/>
                </xf:bind>
                <xf:bind id="address-us-bind" name="address-us" ref="address-us"/>
              </xf:bind>
              <fr:action name="valid-section-template-action" version="2018.2">
                <fr:control-setvalue control="us-address-street-1" value="'1600 Amphitheatre Parkway'" section-name="address-us"/>
                <fr:control-clear control="us-address-city" section-name="address-us"/>
              </fr:action>
              <fr:action name="invalid-section-template-action" version="2018.2">
                <fr:control-setvalue control="us-address-street-1" value="'x'" section-name="missing-section"/>
                <fr:control-setvalue control="us-address-city" value="'y'" section-name="a"/>
                <fr:control-setvalue control="missing-control" value="'z'" section-name=""/>
              </fr:action>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12"><xf:input id="a-control" bind="a-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
                <fr:section id="address-us-section" bind="address-us-bind"/>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val issues = validateFormDefinition(form)

      assert(
        issues == List(
          UnresolvedControlReference(None, "action:invalid-section-template-action", "missing-control"),
          UnresolvedControlReference(None, "action:invalid-section-template-action", "missing-section"),
          UnresolvedControlReference(None, "action:invalid-section-template-action", "a")
        )
      )
    }
  }

  describe("Token permission warning checks (#5437)") {

    it("must warn when a link parameter or function uses a token without corresponding anyone-with-token permissions") {
      val formWithoutTokenPermissions = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form><section-1><a/></section-1></form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a" calculate="fr:form-runner-link('edit', true())"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata>
                  <permissions>
                    <permission operations="create read update">
                      <owner/>
                    </permission>
                  </permissions>
                  <email>
                    <templates>
                      <template name="default">
                        <body>
                          <fr:param type="LinkToViewPageParam">
                            <fr:name>view-link</fr:name>
                            <fr:token>true</fr:token>
                          </fr:param>
                        </body>
                      </template>
                    </templates>
                  </email>
                </metadata>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12"><xf:input id="a-control" bind="a-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      // Note: `<anyone-with-token/>` is lowercase in Form Runner permissions XML; `<AnyoneWithToken/>` is not recognized, so permissions will be missing.
      val issues1 = validateFormDefinition(formWithoutTokenPermissions)
      assert(issues1.contains(TokenWithoutPermissions(Some("a"), "calculate", "edit", Set(Operation.Read, Operation.Update))))
      assert(issues1.contains(TokenWithoutPermissions(Some("default"), "param:view-link", "view", Set(Operation.Read))))

      // Now with proper `<anyone-with-token/>` permissions for `read` and `update`:
      val formWithTokenPermissions = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form><section-1><a/></section-1></form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a" calculate="fr:form-runner-link('edit', true())"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata>
                  <permissions>
                    <permission operations="read update">
                      <anyone-with-token/>
                    </permission>
                  </permissions>
                  <email>
                    <templates>
                      <template name="default">
                        <body>
                          <fr:param type="LinkToViewPageParam">
                            <fr:name>view-link</fr:name>
                            <fr:token>true</fr:token>
                          </fr:param>
                        </body>
                      </template>
                    </templates>
                  </email>
                </metadata>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12"><xf:input id="a-control" bind="a-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val issues2 = validateFormDefinition(formWithTokenPermissions)
      assert(issues2.isEmpty)
    }
  }

  describe("Data compatibility comparison when overwriting a published version (#3985)") {

    val baseForm = toRootElem(
      <xh:html
        xmlns:xh="http://www.w3.org/1999/xhtml"
        xmlns:xf="http://www.w3.org/2002/xforms"
        xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
        xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
        <xh:head>
          <xf:model id="fr-form-model">
            <xf:instance id="fr-form-instance">
              <form>
                <section-1>
                  <a/>
                  <b/>
                  <grid-2>
                    <grid-2-iteration>
                      <rep-field/>
                    </grid-2-iteration>
                  </grid-2>
                </section-1>
                <section-2>
                  <c/>
                </section-2>
              </form>
            </xf:instance>
            <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
              <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                <xf:bind id="a-bind" name="a" ref="a" type="xf:integer"/>
                <xf:bind id="b-bind" name="b" ref="b" type="xf:date"/>
                <xf:bind id="grid-2-bind" name="grid-2" ref="grid-2">
                  <xf:bind id="grid-2-iteration-bind" name="grid-2-iteration" ref="grid-2-iteration">
                    <xf:bind id="rep-field-bind" name="rep-field" ref="rep-field"/>
                  </xf:bind>
                </xf:bind>
              </xf:bind>
              <xf:bind id="section-2-bind" name="section-2" ref="section-2">
                <xf:bind id="c-bind" name="c" ref="c"/>
              </xf:bind>
            </xf:bind>
            <xf:instance id="grid-2-template">
              <grid-2-iteration>
                <rep-field/>
              </grid-2-iteration>
            </xf:instance>
          </xf:model>
        </xh:head>
        <xh:body>
          <fr:view>
            <fr:body>
              <fr:section id="section-1-section" bind="section-1-bind">
                <fr:grid id="grid-1-grid">
                  <fr:c x="1" y="1" w="6"><xf:input id="a-control" bind="a-bind"/></fr:c>
                  <fr:c x="7" y="1" w="6"><xf:input id="b-control" bind="b-bind"/></fr:c>
                </fr:grid>
                <fr:grid id="grid-2-grid" bind="grid-2-bind" repeat="content">
                  <fr:c x="1" y="1" w="12"><xf:input id="rep-field-control" bind="rep-field-bind"/></fr:c>
                </fr:grid>
              </fr:section>
              <fr:section id="section-2-section" bind="section-2-bind">
                <fr:grid id="grid-3-grid">
                  <fr:c x="1" y="1" w="12"><xf:input id="c-control" bind="c-bind"/></fr:c>
                </fr:grid>
              </fr:section>
            </fr:body>
          </fr:view>
        </xh:body>
      </xh:html>
    )

    it("must report Compatible when structure and datatypes are unchanged or widened") {
      val widenedForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <a/>
                    <b/>
                    <non-persisted/>
                    <grid-2>
                      <grid-2-iteration>
                        <rep-field/>
                      </grid-2-iteration>
                    </grid-2>
                  </section-1>
                  <section-2>
                    <c/>
                  </section-2>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a" type="xf:decimal"/>
                  <xf:bind id="b-bind" name="b" ref="b" type="xf:string"/>
                  <xf:bind id="non-persisted-bind" name="non-persisted" ref="non-persisted" fr:persist="false()"/>
                  <xf:bind id="grid-2-bind" name="grid-2" ref="grid-2">
                    <xf:bind id="grid-2-iteration-bind" name="grid-2-iteration" ref="grid-2-iteration">
                      <xf:bind id="rep-field-bind" name="rep-field" ref="rep-field"/>
                    </xf:bind>
                  </xf:bind>
                </xf:bind>
                <xf:bind id="section-2-bind" name="section-2" ref="section-2">
                  <xf:bind id="c-bind" name="c" ref="c"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="grid-2-template">
                <grid-2-iteration>
                  <rep-field/>
                </grid-2-iteration>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="4"><xf:input id="a-control" bind="a-bind"/></fr:c>
                    <fr:c x="5" y="1" w="4"><xf:input id="b-control" bind="b-bind"/></fr:c>
                    <fr:c x="9" y="1" w="4"><xf:output id="non-persisted-control" bind="non-persisted-bind"/></fr:c>
                  </fr:grid>
                  <fr:grid id="grid-2-grid" bind="grid-2-bind" repeat="content">
                    <fr:c x="1" y="1" w="12"><xf:input id="rep-field-control" bind="rep-field-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
                <fr:section id="section-2-section" bind="section-2-bind">
                  <fr:grid id="grid-3-grid">
                    <fr:c x="1" y="1" w="12"><xf:input id="c-control" bind="c-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val (status, issues) = compareFormDefinitions(baseForm, widenedForm)
      assert(status == DataCompatibilityStatus.Compatible)
      assert(issues.isEmpty)
    }

    it("must distinguish MigrationEnabled, MigrationDataLoss, MigrationDisabled, and MigrationUnavailable based on changes and Simple Data Migration config (#5620)") {
      def formWithChanges(
        includeRemovedFieldC : Boolean,
        createdWithVersionOpt: Option[String] = None,
        dataMigrationMetaOpt : Option[String] = None,
        appName              : String         = "acme",
        formName             : String         = "order"
      ): NodeInfo =
        toRootElem(
          <xh:html
            xmlns:xh="http://www.w3.org/1999/xhtml"
            xmlns:xf="http://www.w3.org/2002/xforms"
            xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
            xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
            <xh:head>
              <xf:model id="fr-form-model">
                <xf:instance id="fr-form-instance">
                  <form>
                    <section-1>
                      <a/>
                      <new-field/>
                      <grid-2>
                        <grid-2-iteration>
                          <rep-field/>
                        </grid-2-iteration>
                      </grid-2>
                    </section-1>
                    <section-2>
                      <b/>
                      {if (includeRemovedFieldC) <c/> else scala.xml.NodeSeq.Empty}
                    </section-2>
                  </form>
                </xf:instance>
                <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                  <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                    <xf:bind id="a-bind" name="a" ref="a" type="xf:integer"/>
                    <xf:bind id="new-field-bind" name="new-field" ref="new-field"/>
                    <xf:bind id="grid-2-bind" name="grid-2" ref="grid-2">
                      <xf:bind id="grid-2-iteration-bind" name="grid-2-iteration" ref="grid-2-iteration">
                        <xf:bind id="rep-field-bind" name="rep-field" ref="rep-field"/>
                      </xf:bind>
                    </xf:bind>
                  </xf:bind>
                  <xf:bind id="section-2-bind" name="section-2" ref="section-2">
                    <xf:bind id="b-bind" name="b" ref="b" type="xf:date"/>
                    {if (includeRemovedFieldC) <xf:bind id="c-bind" name="c" ref="c"/> else scala.xml.NodeSeq.Empty}
                  </xf:bind>
                </xf:bind>
                <xf:instance id="fr-form-metadata">
                  <metadata>
                    <application-name>{appName}</application-name>
                    <form-name>{formName}</form-name>
                    {createdWithVersionOpt.map(v => <created-with-version>{v}</created-with-version>).toSeq}
                    {dataMigrationMetaOpt.map(v => <data-migration>{v}</data-migration>).toSeq}
                  </metadata>
                </xf:instance>
                <xf:instance id="grid-2-template">
                  <grid-2-iteration>
                    <rep-field/>
                  </grid-2-iteration>
                </xf:instance>
              </xf:model>
            </xh:head>
            <xh:body>
              <fr:view>
                <fr:body>
                  <fr:section id="section-1-section" bind="section-1-bind">
                    <fr:grid id="grid-1-grid">
                      <fr:c x="1" y="1" w="6"><xf:input id="a-control" bind="a-bind"/></fr:c>
                      <fr:c x="7" y="1" w="6"><xf:input id="new-field-control" bind="new-field-bind"/></fr:c>
                    </fr:grid>
                    <fr:grid id="grid-2-grid" bind="grid-2-bind" repeat="content">
                      <fr:c x="1" y="1" w="12"><xf:input id="rep-field-control" bind="rep-field-bind"/></fr:c>
                    </fr:grid>
                  </fr:section>
                  <fr:section id="section-2-section" bind="section-2-bind">
                    <fr:grid id="grid-3-grid">
                      <fr:c x="1" y="1" w="6"><xf:input id="b-control" bind="b-bind"/></fr:c>
                      {if (includeRemovedFieldC) <fr:c x="7" y="1" w="6"><xf:input id="c-control" bind="c-bind"/></fr:c> else scala.xml.NodeSeq.Empty}
                    </fr:grid>
                  </fr:section>
                </fr:body>
              </fr:view>
            </xh:body>
          </xh:html>
        )

      // 1. Legacy form without `<created-with-version>` or `<data-migration>` -> default AVT evaluates to `disabled` -> MigrationDisabled
      val legacyWithRemoval = formWithChanges(includeRemovedFieldC = false)
      val (legacyStatus, legacyIssues) = compareFormDefinitions(baseForm, legacyWithRemoval, isPE = true)
      assert(legacyStatus == DataCompatibilityStatus.MigrationDisabled)
      assert(legacyIssues == List(DataMigrationRequired(
        addedNames   = List("new-field"),
        removedNames = List("c"),
        movedNames   = List("b")
      )))

      // 2. Pre-2024.1 `<created-with-version>` without explicit `<data-migration>` -> default AVT evaluates to `disabled`
      val pre2024Form = formWithChanges(includeRemovedFieldC = true, createdWithVersionOpt = Some("2023.1 PE"))
      val (pre2024Status, pre2024Issues) = compareFormDefinitions(baseForm, pre2024Form, isPE = true)
      assert(pre2024Status == DataCompatibilityStatus.MigrationDisabled)
      assert(pre2024Issues == List(DataMigrationRequired(
        addedNames   = List("new-field"),
        removedNames = Nil,
        movedNames   = List("b")
      )))

      // 3. 2024.1+ `<created-with-version>` with lossless additions + moves -> default AVT evaluates to `enabled` -> MigrationEnabled (Info issue)
      val modernLosslessForm = formWithChanges(includeRemovedFieldC = true, createdWithVersionOpt = Some("2026.1-SNAPSHOT PE"))
      val (modernLosslessStatus, modernLosslessIssues) = compareFormDefinitions(baseForm, modernLosslessForm, isPE = true)
      assert(modernLosslessStatus == DataCompatibilityStatus.MigrationEnabled)
      assert(modernLosslessIssues == List(DataMigrationInfo(
        addedNames = List("new-field"),
        movedNames = List("b")
      )))
      assert(modernLosslessIssues.forall(_.severity == ValidationSeverity.Info))

      // 4. 2024.1+ `<created-with-version>` with removed/renamed control (`-c`, `+new-field`) -> MigrationDataLoss (Warning issue)
      val modernDataLossForm = formWithChanges(includeRemovedFieldC = false, createdWithVersionOpt = Some("2026.1-SNAPSHOT PE"))
      val (modernLossStatus, modernLossIssues) = compareFormDefinitions(baseForm, modernDataLossForm, isPE = true)
      assert(modernLossStatus == DataCompatibilityStatus.MigrationDataLoss)
      assert(modernLossIssues == List(DataMigrationDataLoss(
        addedNames   = List("new-field"),
        removedNames = List("c"),
        movedNames   = List("b")
      )))
      assert(modernLossIssues.forall(_.severity == ValidationSeverity.Warning))

      // 5. Explicit `<data-migration>disabled</data-migration>` or `<data-migration>error</data-migration>` overrides 2024.1+ default
      val explicitDisabledForm = formWithChanges(
        includeRemovedFieldC  = true,
        createdWithVersionOpt = Some("2026.1 PE"),
        dataMigrationMetaOpt  = Some("disabled")
      )
      assert(compareFormDefinitions(baseForm, explicitDisabledForm, isPE = true)._1 == DataCompatibilityStatus.MigrationDisabled)

      val explicitErrorForm = formWithChanges(
        includeRemovedFieldC  = true,
        createdWithVersionOpt = Some("2026.1 PE"),
        dataMigrationMetaOpt  = Some("error")
      )
      assert(compareFormDefinitions(baseForm, explicitErrorForm, isPE = true)._1 == DataCompatibilityStatus.MigrationDisabled)

      // 6. Property override `oxf.fr.detail.data-migration.acme.order = enabled` enables migration on pre-2024.1 form
      DynamicTestPropertyProvider.withOverrides(
        "oxf.fr.detail.data-migration.acme.order" -> ("string", "enabled")
      ) {
        assert(compareFormDefinitions(baseForm, pre2024Form, isPE = true)._1 == DataCompatibilityStatus.MigrationEnabled)
      }

      // 7. `HolesOnly`: covers additions-only losslessly, but flags moves or removals as MigrationDisabled
      val additionsOnlyForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a" type="xf:integer"/>
                  <xf:bind id="b-bind" name="b" ref="b" type="xf:date"/>
                  <xf:bind id="added-bind" name="added" ref="added"/>
                  <xf:bind id="grid-2-bind" name="grid-2" ref="grid-2">
                    <xf:bind id="grid-2-iteration-bind" name="grid-2-iteration" ref="grid-2-iteration">
                      <xf:bind id="rep-field-bind" name="rep-field" ref="rep-field"/>
                    </xf:bind>
                  </xf:bind>
                </xf:bind>
                <xf:bind id="section-2-bind" name="section-2" ref="section-2">
                  <xf:bind id="c-bind" name="c" ref="c"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="grid-2-template"><grid-2-iteration><rep-field/></grid-2-iteration></xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="4"><xf:input id="a-control" bind="a-bind"/></fr:c>
                    <fr:c x="5" y="1" w="4"><xf:input id="b-control" bind="b-bind"/></fr:c>
                    <fr:c x="9" y="1" w="4"><xf:input id="added-control" bind="added-bind"/></fr:c>
                  </fr:grid>
                  <fr:grid id="grid-2-grid" bind="grid-2-bind" repeat="content">
                    <fr:c x="1" y="1" w="12"><xf:input id="rep-field-control" bind="rep-field-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
                <fr:section id="section-2-section" bind="section-2-bind">
                  <fr:grid id="grid-3-grid">
                    <fr:c x="1" y="1" w="12"><xf:input id="c-control" bind="c-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )
      assert(
        compareFormDefinitions(
          baseForm,
          additionsOnlyForm,
          isPE                             = true,
          dataMigrationBehaviorOverrideOpt = Some(DataMigrationBehavior.HolesOnly)
        )._1 == DataCompatibilityStatus.MigrationEnabled
      )
      assert(
        compareFormDefinitions(
          baseForm,
          modernLosslessForm,
          isPE                             = true,
          dataMigrationBehaviorOverrideOpt = Some(DataMigrationBehavior.HolesOnly)
        )._1 == DataCompatibilityStatus.MigrationDisabled
      )

      // 8. Orbeon Forms CE (`isPE = false`) -> MigrationUnavailable even when `<data-migration>enabled</data-migration>`
      val (ceStatus, ceIssues) = compareFormDefinitions(baseForm, modernLosslessForm, isPE = false)
      assert(ceStatus == DataCompatibilityStatus.MigrationUnavailable)
      assert(ceIssues == List(DataMigrationRequired(
        addedNames   = List("new-field"),
        removedNames = Nil,
        movedNames   = List("b")
      )))
    }

    it("must report Incompatible when repeat status, repeat ancestry, or datatype changes incompatibly") {
      val incompatibleForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <a/>
                    <grid-2>
                      <grid-2-iteration>
                        <rep-field/>
                        <b/>
                      </grid-2-iteration>
                    </grid-2>
                  </section-1>
                  <section-2>
                    <section-2-iteration>
                      <c/>
                    </section-2-iteration>
                  </section-2>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a" type="xf:boolean"/>
                  <xf:bind id="grid-2-bind" name="grid-2" ref="grid-2">
                    <xf:bind id="grid-2-iteration-bind" name="grid-2-iteration" ref="grid-2-iteration">
                      <xf:bind id="rep-field-bind" name="rep-field" ref="rep-field"/>
                      <xf:bind id="b-bind" name="b" ref="b" type="xf:date"/>
                    </xf:bind>
                  </xf:bind>
                </xf:bind>
                <xf:bind id="section-2-bind" name="section-2" ref="section-2">
                  <xf:bind id="section-2-iteration-bind" name="section-2-iteration" ref="section-2-iteration">
                    <xf:bind id="c-bind" name="c" ref="c"/>
                  </xf:bind>
                </xf:bind>
              </xf:bind>
              <xf:instance id="grid-2-template">
                <grid-2-iteration>
                  <rep-field/>
                  <b/>
                </grid-2-iteration>
              </xf:instance>
              <xf:instance id="section-2-template">
                <section-2-iteration>
                  <c/>
                </section-2-iteration>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12"><xf:input id="a-control" bind="a-bind"/></fr:c>
                  </fr:grid>
                  <fr:grid id="grid-2-grid" bind="grid-2-bind" repeat="content">
                    <fr:c x="1" y="1" w="6"><xf:input id="rep-field-control" bind="rep-field-bind"/></fr:c>
                    <fr:c x="7" y="1" w="6"><xf:input id="b-control" bind="b-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
                <fr:section id="section-2-section" bind="section-2-bind" repeat="content">
                  <fr:grid id="grid-3-grid">
                    <fr:c x="1" y="1" w="12"><xf:input id="c-control" bind="c-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val (status, issues) = compareFormDefinitions(baseForm, incompatibleForm)
      assert(status == DataCompatibilityStatus.Incompatible)
      assert(issues.contains(IncompatibleDatatypeChange("a", "integer", "boolean")))
      assert(issues.contains(ControlRepeatAncestryChanged("b", Nil, List("grid-2-iteration"))))
      assert(issues.contains(ContainerRepeatStatusChanged("section-2", wasRepeated = false, isRepeated = true)))
    }

    it("must detect attachment multiplicity, attachment-vs-scalar, control-vs-container, container repeat-boundary moves, and cross-namespace schema type changes (#5620)") {
      val publishedEdgeForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:ord="http://acme.example/schema/v1">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="main-bind" name="main" ref="main">
                  <xf:bind id="grid-1-bind" name="grid-1" ref="grid-1">
                    <xf:bind id="single-to-multi-bind" name="single-to-multi" ref="single-to-multi" type="xf:anyURI"/>
                    <xf:bind id="multi-to-single-bind" name="multi-to-single" ref="multi-to-single"/>
                    <xf:bind id="att-to-text-bind" name="att-to-text" ref="att-to-text" type="xf:anyURI"/>
                    <xf:bind id="att-to-image-bind" name="att-to-image" ref="att-to-image" type="xf:anyURI"/>
                    <xf:bind id="leaf-to-container-bind" name="leaf-to-container" ref="leaf-to-container"/>
                    <xf:bind id="code-diff-ns-bind" name="code-diff-ns" ref="code-diff-ns" type="ord:code"/>
                    <xf:bind id="code-same-ns-bind" name="code-same-ns" ref="code-same-ns" type="ord:code"/>
                  </xf:bind>
                  <xf:bind id="empty-sub-bind" name="empty-sub" ref="empty-sub"/>
                </xf:bind>
                <xf:bind id="rep-sec-bind" name="rep-sec" ref="rep-sec">
                  <xf:bind id="rep-sec-iteration-bind" name="rep-sec-iteration" ref="rep-sec-iteration">
                    <xf:bind id="rep-grid-bind" name="rep-grid" ref="rep-grid"/>
                  </xf:bind>
                </xf:bind>
              </xf:bind>
              <xf:instance id="rep-sec-template"><rep-sec-iteration><rep-grid/></rep-sec-iteration></xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="main-section" bind="main-bind">
                  <fr:grid id="grid-1-grid" bind="grid-1-bind">
                    <fr:c x="1" y="1" w="4"><fr:attachment id="single-to-multi-control" bind="single-to-multi-bind" class="fr-attachment"/></fr:c>
                    <fr:c x="5" y="1" w="4"><fr:attachment id="multi-to-single-control" bind="multi-to-single-bind" multiple="true" class="fr-attachment"/></fr:c>
                    <fr:c x="9" y="1" w="4"><fr:attachment id="att-to-text-control" bind="att-to-text-bind" class="fr-attachment"/></fr:c>
                    <fr:c x="1" y="2" w="3"><fr:attachment id="att-to-image-control" bind="att-to-image-bind" class="fr-attachment"/></fr:c>
                    <fr:c x="4" y="2" w="3"><xf:input id="leaf-to-container-control" bind="leaf-to-container-bind"/></fr:c>
                    <fr:c x="7" y="2" w="3"><xf:input id="code-diff-ns-control" bind="code-diff-ns-bind"/></fr:c>
                    <fr:c x="10" y="2" w="3"><xf:input id="code-same-ns-control" bind="code-same-ns-bind"/></fr:c>
                  </fr:grid>
                  <fr:section id="empty-sub-section" bind="empty-sub-bind"/>
                </fr:section>
                <fr:section id="rep-sec-section" bind="rep-sec-bind" repeat="content">
                  <fr:grid id="rep-grid-grid" bind="rep-grid-bind"/>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val updatedEdgeForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:ord="http://acme.example/schema/v2"
          xmlns:ordv1="http://acme.example/schema/v1">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="main-bind" name="main" ref="main">
                  <xf:bind id="grid-1-bind" name="grid-1" ref="grid-1">
                    <xf:bind id="single-to-multi-bind" name="single-to-multi" ref="single-to-multi"/>
                    <xf:bind id="multi-to-single-bind" name="multi-to-single" ref="multi-to-single" type="xf:anyURI"/>
                    <xf:bind id="att-to-text-bind" name="att-to-text" ref="att-to-text" type="xf:string"/>
                    <xf:bind id="att-to-image-bind" name="att-to-image" ref="att-to-image" type="xf:anyURI"/>
                    <xf:bind id="code-diff-ns-bind" name="code-diff-ns" ref="code-diff-ns" type="ord:code"/>
                    <xf:bind id="code-same-ns-bind" name="code-same-ns" ref="code-same-ns" type="ordv1:code"/>
                  </xf:bind>
                  <xf:bind id="leaf-to-container-bind" name="leaf-to-container" ref="leaf-to-container"/>
                </xf:bind>
                <xf:bind id="rep-sec-bind" name="rep-sec" ref="rep-sec">
                  <xf:bind id="rep-sec-iteration-bind" name="rep-sec-iteration" ref="rep-sec-iteration">
                    <xf:bind id="rep-grid-bind" name="rep-grid" ref="rep-grid"/>
                    <xf:bind id="empty-sub-bind" name="empty-sub" ref="empty-sub"/>
                  </xf:bind>
                </xf:bind>
              </xf:bind>
              <xf:instance id="rep-sec-template"><rep-sec-iteration><rep-grid/><empty-sub/></rep-sec-iteration></xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="main-section" bind="main-bind">
                  <fr:grid id="grid-1-grid" bind="grid-1-bind">
                    <fr:c x="1" y="1" w="4"><fr:attachment id="single-to-multi-control" bind="single-to-multi-bind" multiple="true" class="fr-attachment"/></fr:c>
                    <fr:c x="5" y="1" w="4"><fr:attachment id="multi-to-single-control" bind="multi-to-single-bind" class="fr-attachment"/></fr:c>
                    <fr:c x="9" y="1" w="4"><xf:input id="att-to-text-control" bind="att-to-text-bind"/></fr:c>
                    <fr:c x="1" y="2" w="4"><fr:image-attachment id="att-to-image-control" bind="att-to-image-bind" class="fr-attachment"/></fr:c>
                    <fr:c x="5" y="2" w="4"><xf:input id="code-diff-ns-control" bind="code-diff-ns-bind"/></fr:c>
                    <fr:c x="9" y="2" w="4"><xf:input id="code-same-ns-control" bind="code-same-ns-bind"/></fr:c>
                  </fr:grid>
                  <fr:section id="leaf-to-container-section" bind="leaf-to-container-bind"/>
                </fr:section>
                <fr:section id="rep-sec-section" bind="rep-sec-bind" repeat="content">
                  <fr:grid id="rep-grid-grid" bind="rep-grid-bind"/>
                  <fr:section id="empty-sub-section" bind="empty-sub-bind"/>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val (status, issues) = compareFormDefinitions(publishedEdgeForm, updatedEdgeForm, isPE = true)
      assert(status == DataCompatibilityStatus.Incompatible)

      // 1. Single <-> Multiple attachment & Attachment -> Text Field
      assert(issues.contains(ControlStorageKindChanged("single-to-multi", BindStorageKind.SingleAttachment, BindStorageKind.MultipleAttachment)))
      assert(issues.contains(ControlStorageKindChanged("multi-to-single", BindStorageKind.MultipleAttachment, BindStorageKind.SingleAttachment)))
      assert(issues.contains(ControlStorageKindChanged("att-to-text", BindStorageKind.SingleAttachment, BindStorageKind.ScalarValue)))

      // 2. Single File Attachment -> Single Image Attachment stays compatible
      assert(! issues.exists(_.controlName.contains("att-to-image")))

      // 3. Leaf control -> Section container of the same name
      assert(issues.contains(ControlStorageKindChanged("leaf-to-container", BindStorageKind.ScalarValue, BindStorageKind.Container)))

      // 4. Empty container moved into repeated section
      assert(issues.contains(ContainerRepeatAncestryChanged("empty-sub", Nil, List("rep-sec-iteration"))))

      // 5. Same QName prefix `ord:code` pointing to a different XML Schema namespace URI is flagged,
      //    while prefix rename `ord:code` -> `ordv1:code` in the same namespace URI is compatible
      assert(issues.contains(IncompatibleDatatypeChange("code-diff-ns", "{http://acme.example/schema/v1}code", "{http://acme.example/schema/v2}code")))
      assert(! issues.exists(_.controlName.contains("code-same-ns")))
    }

    it("must inspect section template binds for template updates, multiple instances, merged templates, and missing bindings (#5620)") {
      def addrBinding(
        streetType    : String  = "xf:string",
        includeApt    : Boolean = false,
        includeStreet2: Boolean = true,
        streetLabel   : String  = "Street"
      ): scala.xml.Elem =
        <xbl:binding
          xmlns:xbl="http://www.w3.org/ns/xbl"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library"
          id="acme-addr-component"
          element="component|addr"
          class="fr-section-component">
          <xbl:implementation>
            <xf:model id="addr-model">
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="grid-1-bind" name="grid-1" ref="grid-1">
                  <xf:bind id="street-bind" name="street" ref="street" type={streetType}/>
                  {if (includeStreet2) <xf:bind id="street2-bind" name="street2" ref="street2"/> else scala.xml.NodeSeq.Empty}
                  {if (includeApt) <xf:bind id="apt-bind" name="apt" ref="apt"/> else scala.xml.NodeSeq.Empty}
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-resources">
                <resources><resource xml:lang="en"><street><label>{streetLabel}</label></street></resource></resources>
              </xf:instance>
            </xf:model>
          </xbl:implementation>
          <xbl:template>
            <xf:group id="fr-section-template-view">
              <fr:grid id="grid-1-grid" bind="grid-1-bind">
                <fr:c x="1" y="1" w="6"><xf:input id="street-control" bind="street-bind"/></fr:c>
                {if (includeStreet2) <fr:c x="7" y="1" w="6"><xf:input id="street2-control" bind="street2-bind"/></fr:c> else scala.xml.NodeSeq.Empty}
                {if (includeApt) <fr:c x="1" y="2" w="6"><xf:input id="apt-control" bind="apt-bind"/></fr:c> else scala.xml.NodeSeq.Empty}
              </fr:grid>
            </xf:group>
          </xbl:template>
        </xbl:binding>

      val publishedWithTwoTemplateSections = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:xbl="http://www.w3.org/ns/xbl"
          xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="billing-bind" name="billing" ref="billing"/>
                <xf:bind id="shipping-bind" name="shipping" ref="shipping"/>
              </xf:bind>
              <xf:instance id="fr-form-metadata">
                <metadata>
                  <application-name>acme</application-name>
                  <form-name>order</form-name>
                  <data-migration>enabled</data-migration>
                </metadata>
              </xf:instance>
            </xf:model>
            <xbl:xbl>{addrBinding()}</xbl:xbl>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="billing-section" bind="billing-bind"><component:addr/></fr:section>
                <fr:section id="shipping-section" bind="shipping-bind"><component:addr/></fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val deannotatedCurrentForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="billing-bind" name="billing" ref="billing"/>
                <xf:bind id="shipping-bind" name="shipping" ref="shipping"/>
              </xf:bind>
              <xf:instance id="fr-form-metadata">
                <metadata>
                  <application-name>acme</application-name>
                  <form-name>order</form-name>
                  <data-migration>enabled</data-migration>
                </metadata>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="billing-section" bind="billing-bind"><component:addr/></fr:section>
                <fr:section id="shipping-section" bind="shipping-bind"><component:addr/></fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      def toolbox(binding: scala.xml.Elem): NodeInfo =
        toRootElem(<components xmlns:xbl="http://www.w3.org/ns/xbl"><xbl:xbl>{binding}</xbl:xbl></components>)

      // 1. Label-only update in library section template -> Compatible
      assert(
        compareFormDefinitions(
          publishedWithTwoTemplateSections,
          deannotatedCurrentForm,
          currentToolboxOpt = Some(toolbox(addrBinding(streetLabel = "Street Line 1"))),
          isPE              = true
        ) == (DataCompatibilityStatus.Compatible, Nil)
      )

      // 2. Added control `apt` in library section template -> MigrationEnabled with both section scopes listed
      assert(
        compareFormDefinitions(
          publishedWithTwoTemplateSections,
          deannotatedCurrentForm,
          currentToolboxOpt = Some(toolbox(addrBinding(includeApt = true))),
          isPE              = true
        ) == (
          DataCompatibilityStatus.MigrationEnabled,
          List(DataMigrationInfo(addedNames = List("billing/apt", "shipping/apt"), movedNames = Nil))
        )
      )

      // 3. Removed control `street2` in library section template -> MigrationDataLoss
      assert(
        compareFormDefinitions(
          publishedWithTwoTemplateSections,
          deannotatedCurrentForm,
          currentToolboxOpt = Some(toolbox(addrBinding(includeStreet2 = false))),
          isPE              = true
        ) == (
          DataCompatibilityStatus.MigrationDataLoss,
          List(DataMigrationDataLoss(addedNames = Nil, removedNames = List("billing/street2", "shipping/street2"), movedNames = Nil))
        )
      )

      // 4. Incompatible datatype change inside library section template -> Incompatible
      val (incompatStatus, incompatIssues) =
        compareFormDefinitions(
          publishedWithTwoTemplateSections,
          deannotatedCurrentForm,
          currentToolboxOpt = Some(toolbox(addrBinding(streetType = "xf:integer"))),
          isPE              = true
        )
      assert(incompatStatus == DataCompatibilityStatus.Incompatible)
      assert(incompatIssues == List(
        IncompatibleDatatypeChange("billing/street", "string", "integer"),
        IncompatibleDatatypeChange("shipping/street", "string", "integer")
      ))

      // 5. Missing section template binding in toolbox -> Incompatible (never false Compatible)
      val emptyToolbox = toRootElem(<components xmlns:xbl="http://www.w3.org/ns/xbl"><xbl:xbl/></components>)
      val (missingStatus, missingIssues) =
        compareFormDefinitions(
          publishedWithTwoTemplateSections,
          deannotatedCurrentForm,
          currentToolboxOpt = Some(emptyToolbox),
          isPE              = true
        )
      assert(missingStatus == DataCompatibilityStatus.Incompatible)
      assert(missingIssues == List(
        SectionTemplateBindingMissing("billing", "addr"),
        SectionTemplateBindingMissing("shipping", "addr")
      ))

      // 6. Merging `billing` section template into inline controls without prefix/suffix preserves XML structure -> Compatible;
      //    merging `shipping` with prefix `ship_` renames controls -> MigrationDataLoss
      val mergedUnprefixedForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="billing-bind" name="billing" ref="billing">
                  <xf:bind id="grid-1-bind" name="grid-1" ref="grid-1">
                    <xf:bind id="street-bind" name="street" ref="street"/>
                    <xf:bind id="street2-bind" name="street2" ref="street2"/>
                  </xf:bind>
                </xf:bind>
                <xf:bind id="shipping-bind" name="shipping" ref="shipping"/>
              </xf:bind>
              <xf:instance id="fr-form-metadata">
                <metadata><data-migration>enabled</data-migration></metadata>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="billing-section" bind="billing-bind">
                  <fr:grid id="grid-1-grid" bind="grid-1-bind">
                    <fr:c x="1" y="1" w="6"><xf:input id="street-control" bind="street-bind"/></fr:c>
                    <fr:c x="7" y="1" w="6"><xf:input id="street2-control" bind="street2-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
                <fr:section id="shipping-section" bind="shipping-bind"><component:addr/></fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )
      assert(
        compareFormDefinitions(
          publishedWithTwoTemplateSections,
          mergedUnprefixedForm,
          currentToolboxOpt = Some(toolbox(addrBinding())),
          isPE              = true
        ) == (DataCompatibilityStatus.Compatible, Nil)
      )

      val mergedPrefixedForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="billing-bind" name="billing" ref="billing">
                  <xf:bind id="bill-grid-1-bind" name="bill-grid-1" ref="bill-grid-1">
                    <xf:bind id="bill-street-bind" name="bill-street" ref="bill-street"/>
                    <xf:bind id="bill-street2-bind" name="bill-street2" ref="bill-street2"/>
                  </xf:bind>
                </xf:bind>
                <xf:bind id="shipping-bind" name="shipping" ref="shipping"/>
              </xf:bind>
              <xf:instance id="fr-form-metadata">
                <metadata><data-migration>enabled</data-migration></metadata>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="billing-section" bind="billing-bind">
                  <fr:grid id="bill-grid-1-grid" bind="bill-grid-1-bind">
                    <fr:c x="1" y="1" w="6"><xf:input id="bill-street-control" bind="bill-street-bind"/></fr:c>
                    <fr:c x="7" y="1" w="6"><xf:input id="bill-street2-control" bind="bill-street2-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
                <fr:section id="shipping-section" bind="shipping-bind"><component:addr/></fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )
      assert(
        compareFormDefinitions(
          publishedWithTwoTemplateSections,
          mergedPrefixedForm,
          currentToolboxOpt = Some(toolbox(addrBinding())),
          isPE              = true
        )._1 == DataCompatibilityStatus.MigrationDataLoss
      )
    }
  }

  describe("Structural validation for Edit Source (#816)") {

    it("must pass on a structurally valid form definition") {
      val validForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <a/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <a><label>Control A</label><hint/></a>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12">
                      <xf:input id="a-control" bind="a-bind">
                        <xf:label ref="$form-resources/a/label"/>
                        <xf:hint ref="$form-resources/a/hint"/>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      assert(validateFormStructure(validForm).isEmpty)
    }

    it("must detect structural errors in edited form source") {
      val invalidForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <a/>
                    <!-- missing <b/> data holder -->
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a"/>
                  <xf:bind id="b-bind" name="b" ref="b"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <a><label>Control A</label></a>
                  </resource>
                  <resource xml:lang="fr">
                    <section-1><label>Section 1</label></section-1>
                    <!-- missing <a> in French resources -->
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <p>Unprefixed HTML paragraph in no namespace</p>
                <fr:section id="section-1-section" bind="section-1-bind" repeat="content">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="20">
                      <xf:input id="a-control" bind="a-bind">
                        <xf:label ref="$form-resources/a/label"/>
                      </xf:input>
                      <xf:input id="b-control" bind="non-existent-bind">
                        <xf:label ref="$form-resources/missing-res/label"/>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val codes = validateFormStructure(invalidForm).map(_.code).toSet

      assert(codes.contains("inconsistent-resources"))
      assert(codes.contains("element-without-namespace"))
      assert(codes.contains("multiple-controls-in-cell"))
      assert(codes.contains("invalid-cell-coordinates"))
      assert(codes.contains("missing-bind-reference"))
      assert(codes.contains("missing-repeat-template"))
      assert(codes.contains("missing-data-holder"))
      assert(codes.contains("mismatched-resource-name"))
      assert(codes.contains("missing-resource-holder"))
    }

    it("must detect when a control resource reference does not match the control name even if the resource holder exists") {
      val formWithMismatchedResourceName = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <contact-information>
                    <first-name/>
                  </contact-information>
                  <billing-information>
                    <card-number/>
                  </billing-information>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="contact-information-bind" name="contact-information" ref="contact-information">
                  <xf:bind id="first-name-bind" name="first-name" ref="first-name"/>
                </xf:bind>
                <xf:bind id="billing-information-bind" name="billing-information" ref="billing-information">
                  <xf:bind id="card-number-bind" name="card-number" ref="card-number"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <contact-information><label>Contact Information</label></contact-information>
                    <first-name><label>First Name</label></first-name>
                    <billing-information><label>Billing Information</label></billing-information>
                    <card-number><label>Card Number</label></card-number>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="contact-information-section" bind="contact-information-bind">
                  <xf:label ref="$form-resources/contact-information/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12">
                      <xf:input id="first-name-control" bind="first-name-bind">
                        <xf:label ref="$form-resources/first-name/label"/>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                </fr:section>
                <fr:section id="billing-information-section" bind="billing-information-bind">
                  <xf:label ref="$form-resources/contact-information/label"/>
                  <fr:grid id="grid-2-grid">
                    <fr:c x="1" y="1" w="12">
                      <xf:input id="card-number-control" bind="card-number-bind">
                        <xf:label ref="$form-resources/card-number/label"/>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val structureIssues = validateFormStructure(formWithMismatchedResourceName)
      assert(structureIssues.exists(i => i.code == "mismatched-resource-name" && i.controlName.contains("billing-information")))

      val formIssues = validateFormDefinition(formWithMismatchedResourceName)
      assert(formIssues.exists(i => i.code == "mismatched-resource-name" && i.controlName.contains("billing-information")))
    }

    it("must treat legacy @columns values (other than 24) as 12-column grids and include structure checks in validateFormAsXml") {
      val formWithLegacyColumns = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <details>
                    <details-grid>
                      <title/>
                      <author/>
                    </details-grid>
                    <review-grid>
                      <review/>
                    </review-grid>
                  </details>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="details-bind" name="details" ref="details">
                  <xf:bind id="details-grid-bind" name="details-grid" ref="details-grid">
                    <xf:bind id="title-bind" name="title" ref="title"/>
                    <xf:bind id="author-bind" name="author" ref="author"/>
                  </xf:bind>
                  <xf:bind id="review-grid-bind" name="review-grid" ref="review-grid">
                    <xf:bind id="review-bind" name="review" ref="review"/>
                  </xf:bind>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <details><label>Details</label></details>
                    <title><label>Title</label></title>
                    <author><label>Author</label></author>
                    <review><label>Review</label></review>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="details-section" bind="details-bind">
                  <xf:label ref="$form-resources/details/label"/>
                  <fr:grid columns="3" id="details-grid-grid" bind="details-grid-bind">
                    <fr:c y="1" x="1" w="4">
                      <xf:input id="title-control" bind="title-bind">
                        <xf:label ref="$form-resources/title/label"/>
                      </xf:input>
                    </fr:c>
                    <fr:c y="1" x="5" w="8">
                      <xf:input id="author-control" bind="author-bind">
                        <xf:label ref="$form-resources/author/label"/>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                  <fr:grid columns="1" id="review-grid-grid" bind="review-grid-bind">
                    <fr:c y="1" x="1" w="12">
                      <xf:textarea id="review-control" bind="review-bind">
                        <xf:label ref="$form-resources/review/label"/>
                      </xf:textarea>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      assert(validateFormStructure(formWithLegacyColumns).isEmpty)
      val xmlResult = validateFormAsXml(formWithLegacyColumns)
      assert(xmlResult.attValue("valid") == "true")
    }

    it("must validate AVT expressions on fr:hyperlink/@href") {
      def hyperlinkForm(hrefAttr: String) = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <details>
                    <order-id/>
                    <order-link/>
                  </details>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="details-bind" name="details" ref="details">
                  <xf:bind id="order-id-bind" name="order-id" ref="order-id"/>
                  <xf:bind id="order-link-bind" name="order-link" ref="order-link" fr:persist="false()"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <details><label>Details</label></details>
                    <order-id><label>Order ID</label></order-id>
                    <order-link><label>Open Order</label></order-link>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="details-section" bind="details-bind">
                  <xf:label ref="$form-resources/details/label"/>
                  <fr:grid id="details-grid-grid">
                    <fr:c y="1" x="1" w="6">
                      <xf:input id="order-id-control" bind="order-id-bind">
                        <xf:label ref="$form-resources/order-id/label"/>
                      </xf:input>
                    </fr:c>
                    <fr:c y="1" x="7" w="6">
                      <fr:hyperlink id="order-link-control" bind="order-link-bind" href={hrefAttr}>
                        <xf:label ref="$form-resources/order-link/label"/>
                      </fr:hyperlink>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val validForm   = hyperlinkForm("https://example.com/orders/{$order-id}")
      val invalidForm = hyperlinkForm("https://example.com/orders/{$missing-control}")

      assert((validateFormStructure(validForm) ++ validateFormDefinition(validForm)).isEmpty)
      val invalidIssues = validateFormDefinition(invalidForm)
      assert(invalidIssues.nonEmpty)
    }

    it("must validate AVT expressions on fr:range start/end/step/prefix/suffix attributes") {
      def rangeForm(endAttr: String) = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
              <xf:instance id="fr-form-instance">
                <form>
                  <details>
                    <max-score>100</max-score>
                    <score/>
                  </details>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="details-bind" name="details" ref="details">
                  <xf:bind id="max-score-bind" name="max-score" ref="max-score" type="xf:decimal"/>
                  <xf:bind id="score-bind" name="score" ref="score" type="fr:range"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata>
                  <application-name>acme</application-name>
                  <form-name>slider-test</form-name>
                  <title xml:lang="en">Slider Test</title>
                </metadata>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="true">
                <resources>
                  <resource xml:lang="en">
                    <details><label>Details</label></details>
                    <max-score><label>Max Score</label></max-score>
                    <score><label>Score</label></score>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="details-section" bind="details-bind">
                  <xf:label ref="$form-resources/details/label"/>
                  <fr:grid id="details-grid-grid">
                    <fr:c y="1" x="1" w="6">
                      <xf:input id="max-score-control" bind="max-score-bind">
                        <xf:label ref="$form-resources/max-score/label"/>
                      </xf:input>
                    </fr:c>
                    <fr:c y="1" x="7" w="6">
                      <fr:range id="score-control" bind="score-bind" start="0" end={endAttr} step="5" suffix="pts">
                        <xf:label ref="$form-resources/score/label"/>
                      </fr:range>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val validForm   = rangeForm("{$max-score}")
      val invalidForm = rangeForm("{$non-existent-max}")

      assert((validateFormStructure(validForm) ++ validateFormDefinition(validForm)).isEmpty)
      val invalidIssues = validateFormDefinition(invalidForm)
      assert(invalidIssues.nonEmpty)
    }

    it("must validate AVT expressions on fr:rating and fr:scale attributes") {
      def ratingScaleForm(maxStarsAttr: String, scaleEndAttr: String) = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
              <xf:instance id="fr-form-instance">
                <form>
                  <details>
                    <max-score>10</max-score>
                    <stars/>
                    <nps/>
                  </details>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="details-bind" name="details" ref="details">
                  <xf:bind id="max-score-bind" name="max-score" ref="max-score" type="xf:integer"/>
                  <xf:bind id="stars-bind" name="stars" ref="stars" type="fr:rating"/>
                  <xf:bind id="nps-bind" name="nps" ref="nps" type="fr:scale"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata>
                  <application-name>acme</application-name>
                  <form-name>rating-scale-test</form-name>
                  <title xml:lang="en">Rating Scale Test</title>
                </metadata>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="true">
                <resources>
                  <resource xml:lang="en">
                    <details><label>Details</label></details>
                    <max-score><label>Max Score</label></max-score>
                    <stars><label>Stars</label></stars>
                    <nps><label>NPS</label></nps>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="details-section" bind="details-bind">
                  <xf:label ref="$form-resources/details/label"/>
                  <fr:grid id="details-grid-grid">
                    <fr:c y="1" x="1" w="4">
                      <xf:input id="max-score-control" bind="max-score-bind">
                        <xf:label ref="$form-resources/max-score/label"/>
                      </xf:input>
                    </fr:c>
                    <fr:c y="1" x="5" w="4">
                      <fr:rating id="stars-control" bind="stars-bind" max={maxStarsAttr}>
                        <xf:label ref="$form-resources/stars/label"/>
                      </fr:rating>
                    </fr:c>
                    <fr:c y="1" x="9" w="4">
                      <fr:scale id="nps-control" bind="nps-bind" start="0" end={scaleEndAttr} start-label="Low" end-label="High">
                        <xf:label ref="$form-resources/nps/label"/>
                      </fr:scale>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val validForm   = ratingScaleForm("{$max-score}", "{$max-score}")
      val invalidForm = ratingScaleForm("{$unknown-max}", "{$unknown-end}")

      assert((validateFormStructure(validForm) ++ validateFormDefinition(validForm)).isEmpty)
      val invalidIssues = validateFormDefinition(invalidForm)
      assert(invalidIssues.size == 2)
    }

    it("must validate all demo forms under data/orbeon/fr/orbeon/builder/data") {
      val builderDataDir =
        List(
          new File("data/orbeon/fr/orbeon/builder/data"),
          new File("../data/orbeon/fr/orbeon/builder/data")
        ).find(_.isDirectory).getOrElse(fail("Could not find `data/orbeon/fr/orbeon/builder/data` directory"))

      val dataFiles =
        Option(builderDataDir.listFiles)
          .toList
          .flatten
          .filter(_.isDirectory)
          .sortBy(_.getName)
          .map(new File(_, "data.xml"))
          .filter(_.isFile)

      assert(dataFiles.nonEmpty)

      val problems =
        for {
          dataFile <- dataFiles
          doc      = useAndClose(new FileInputStream(dataFile)) { is =>
            TransformerUtils.readTinyTree(XPath.GlobalConfiguration, is, dataFile.toURI.toString, false, false)
          }
          rootElem = doc.rootElement
          issues   = (validateFormStructure(rootElem) ++ validateFormDefinition(rootElem)).distinct
          if issues.nonEmpty
        } yield
          s"${dataFile.getParentFile.getName}/data.xml:\n" +
            issues.map(i => s"  - [${i.severity.entryName}/${i.code}] ${formatIssueMessage(i)}").mkString("\n")

      assert(problems.isEmpty, problems.mkString("\n", "\n\n", "\n"))
    }

    it("must validate all published demo forms under data/orbeon/fr and Form Builder templates") {
      val frDataDir =
        List(
          new File("data/orbeon/fr"),
          new File("../data/orbeon/fr")
        ).find(_.isDirectory).getOrElse(fail("Could not find `data/orbeon/fr` directory"))

      val publishedFormFiles =
        for {
          appDir   <- Option(frDataDir.listFiles).toList.flatten.filter(_.isDirectory).sortBy(_.getName)
          formDir  <- Option(appDir.listFiles).toList.flatten.filter(_.isDirectory).sortBy(_.getName)
          formFile =  new File(new File(formDir, "form"), "form.xhtml")
          if formFile.isFile
        } yield
          formFile

      val templateDir =
        List(
          new File("form-builder/jvm/src/main/resources/forms/orbeon/builder/form"),
          new File("jvm/src/main/resources/forms/orbeon/builder/form")
        ).find(_.isDirectory).getOrElse(fail("Could not find Form Builder templates directory"))

      val templateFiles =
        Option(templateDir.listFiles)
          .toList
          .flatten
          .filter(f => f.isFile && f.getName.startsWith("template-") && f.getName.endsWith(".xml"))
          .sortBy(_.getName)

      val allFiles = publishedFormFiles ++ templateFiles
      assert(publishedFormFiles.nonEmpty)
      assert(templateFiles.nonEmpty)

      val problems =
        for {
          file     <- allFiles
          doc      = useAndClose(new FileInputStream(file)) { is =>
            TransformerUtils.readTinyTree(XPath.GlobalConfiguration, is, file.toURI.toString, false, false)
          }
          rootElem = doc.rootElement
          issues   = (validateFormStructure(rootElem) ++ validateFormDefinition(rootElem)).distinct.filterNot {
            // `template-blank.xml` intentionally starts with empty `xml:lang=""` until Form Builder initializes the language
            case i if file.getName == "template-blank.xml" && i.code == "missing-resource-lang" => true
            case _ => false
          }
          if issues.nonEmpty
        } yield
          s"${file.getPath}:\n" +
            issues.map(i => s"  - [${i.severity.entryName}/${i.code}] ${formatIssueMessage(i)}").mkString("\n")

      assert(problems.isEmpty, problems.mkString("\n", "\n\n", "\n"))
    }

    it("must have valid content hashes, provenance, and library hashes on all demo forms under data/orbeon/fr (#1795)") {
      val frDataDir =
        List(
          new File("data/orbeon/fr"),
          new File("../data/orbeon/fr")
        ).find(_.isDirectory).getOrElse(fail("Could not find `data/orbeon/fr` directory"))

      val builderDataDir = new File(frDataDir, "orbeon/builder/data")
      assert(builderDataDir.isDirectory)

      def readDoc(file: File) =
        useAndClose(new FileInputStream(file)) { is =>
          TransformerUtils.readTinyTree(XPath.GlobalConfiguration, is, file.toURI.toString, false, false)
        }

      def metadataElem(root: NodeInfo): NodeInfo =
        (root descendant "metadata").headOption.getOrElse(fail("Missing `<metadata>` element"))

      val ComponentUriR = """^http://orbeon\.org/oxf/xml/form-builder/component/([^/]+)/library$""".r

      val problems = scala.collection.mutable.ListBuffer.empty[String]

      // 1. Validate Form Builder `data.xml` files
      val fbFiles =
        Option(builderDataDir.listFiles).toList.flatten
          .filter(_.isDirectory)
          .sortBy(_.getName)
          .map(d => (d.getName, new File(d, "data.xml")))
          .filter(_._2.isFile)

      assert(fbFiles.nonEmpty)

      val fbByAppForm = scala.collection.mutable.Map.empty[(String, String), (String, String)]
      for ((docId, dataFile) <- fbFiles) {
        val doc        = readDoc(dataFile)
        val meta       = metadataElem(doc.rootElement)
        val app        = meta.elemValue("application-name").trimAllToEmpty
        val form       = meta.elemValue("form-name").trimAllToEmpty
        val storedHash = meta.elemValue(FormDefinitionHash.ContentHashElementName).trimAllToEmpty
        val actualHash = FormDefinitionHash.canonicalFormContentHash(doc)

        if (storedHash != actualHash)
          problems += s"orbeon/builder/data/$docId/data.xml ($app/$form): `<content-hash>` is `$storedHash`, expected `$actualHash`"

        fbByAppForm((app, form)) = (docId, actualHash)
      }

      // 2. Validate published `form.xhtml` files
      val publishedForms =
        for {
          appDir   <- Option(frDataDir.listFiles).toList.flatten.filter(_.isDirectory).sortBy(_.getName)
          formDir  <- Option(appDir.listFiles).toList.flatten.filter(_.isDirectory).sortBy(_.getName)
          formFile =  new File(new File(formDir, "form"), "form.xhtml")
          if formFile.isFile
        } yield
          (appDir.getName, formDir.getName, formFile)

      assert(publishedForms.nonEmpty)

      val publishedDocs =
        publishedForms.map { case (app, form, file) =>
          val doc        = readDoc(file)
          val meta       = metadataElem(doc.rootElement)
          val storedHash = meta.elemValue(FormDefinitionHash.ContentHashElementName).trimAllToEmpty
          val actualHash = FormDefinitionHash.canonicalFormContentHash(doc)
          (app, form, file, doc, meta, storedHash, actualHash)
        }

      val publishedHashByAppForm =
        publishedDocs.map { case (app, form, _, _, _, _, actualHash) => (app, form) -> actualHash }.toMap

      for ((app, form, _, doc, meta, storedHash, actualHash) <- publishedDocs) {
        val label = s"$app/$form/form/form.xhtml"

        if (storedHash != actualHash)
          problems += s"$label: `<content-hash>` is `$storedHash`, expected `$actualHash`"

        fbByAppForm.get((app, form)).foreach { case (fbDocId, fbHash) =>
          val storedSourceDocId = meta.elemValue(FormDefinitionHash.SourceDocumentIdElementName).trimAllToEmpty
          if (storedSourceDocId != fbDocId)
            problems += s"$label: `<source-document-id>` is `$storedSourceDocId`, expected `$fbDocId`"
          if (actualHash != fbHash)
            problems += s"$label: published hash `$actualHash` does not match Form Builder `data.xml` hash `$fbHash`"
        }

        // 3. Validate section template library `@content-hash` attributes on `<library-versions>/*`
        val usedLibraryApps: Set[String] =
          (for {
            binding <- doc.rootElement / (XH -> "head") / (XBL -> "xbl") / (XBL -> "binding")
            if binding.attTokens("class")("fr-section-component")
            elemAtt <- binding.attValueOpt("element")
            prefix  <- elemAtt.splitTo[List]("|").headOption
            uri     <- binding.namespaceMappings.toMap.get(prefix)
            libApp  <- uri match {
              case ComponentUriR(a) => Some(a)
              case _                => None
            }
          } yield libApp).toSet

        val expectedScopeHashes: Map[String, String] =
          usedLibraryApps.flatMap { libApp =>
            val scopeName =
              if (libApp == Names.GlobalLibraryAppName) Names.GlobalLibraryAppName
              else if (libApp == Names.SpecialLibraryAppName) Names.SpecialLibraryAppName
              else "app"
            publishedHashByAppForm.get((libApp, Names.LibraryFormName)).map(scopeName -> _)
          }.toMap

        val libVersionsChildren =
          (meta / Names.LibraryVersionsElemName / *).map { elem =>
            elem.localname -> elem.attValueOpt(FormDefinitionHash.ContentHashElementName).flatMap(_.trimAllToOpt)
          }.toMap

        for ((scope, expectedHash) <- expectedScopeHashes) {
          libVersionsChildren.get(scope).flatten match {
            case Some(h) if h == expectedHash => // ok
            case other =>
              problems += s"$label: `<library-versions><$scope content-hash=...>` is `$other`, expected `Some($expectedHash)`"
          }
        }

        for ((scope, Some(recordedHash)) <- libVersionsChildren if ! expectedScopeHashes.contains(scope)) {
          problems += s"$label: unexpected `@content-hash` (`$recordedHash`) on unused `<library-versions><$scope>`"
        }
      }

      assert(problems.isEmpty, problems.mkString("\n", "\n", "\n"))
    }
  }

  describe("Process definition validation (#7871)") {

    def formWithProcesses(processesElem: scala.xml.Elem): NodeInfo =
      toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <first-name/>
                    <amount/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="first-name-bind" name="first-name" ref="first-name"/>
                  <xf:bind id="amount-bind" name="amount" ref="amount"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata>
                  <application-name>acme</application-name>
                  <form-name>order</form-name>
                  {processesElem}
                </metadata>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="6"><xf:input id="first-name-control" bind="first-name-bind"/></fr:c>
                    <fr:c x="7" y="1" w="6"><xf:input id="amount-control" bind="amount-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

    it("must accept valid processes with XPath, AVTs, sub-processes, section-template setvalue, and custom XForms params") {
      val form = formWithProcesses(
        <processes>
          <process name="helper">
            control-setvalue(control-name = "first-name", value = "upper-case($first-name)")
            then control-setvalue(control-name = "inner-ctrl", value = "'ok'", section-name = "section-1")
            then xf:dispatch(name = "my-custom-event", targetid = "fr-form-model", custom-prop = "{{$amount + 1}}")
          </process>
          <process name="main">
            require-uploads
            then validate("warning")
            then if ("$amount gt 0 and xxf:non-blank($first-name)") then (
              helper
              then process(name = "helper")
              then send(uri = "https://example.org/items/{{$first-name}}", method = "post", content = "xml metadata")
              then sleep(duration = "500ms")
              then save(draft = "false")
            ) else
              error-message(message = "Invalid amount: {{$amount}}")
          </process>
        </processes>
      )

      assert(validateFormDefinition(form).isEmpty)
    }

    it("must report syntax, parameter domain, required-one-of, mutual-exclusion, XPath/AVT, reference, and cycle errors") {
      val form = formWithProcesses(
        <processes>
          <process name="bad-syntax">validate then (save</process>
          <process name="bad-params">
            save(draft = "maybe", bogus = "1")
            then validate(level = "")
            then send(method = "POST")
            then send(uri = "https://example.org/{{1 + }}", content = "xml nope")
            then sleep(duration = "1000")
            then change-mode(mode = "pdf")
            then xf:send(submission = "bad id")
            then control-setvalue(control-name = "missing-ctrl", value = "$missing-var + ")
            then control-setvalue(control-name = "first-name", value = "'x'", at = "0")
            then control-setvalue(control-name = "first-name", value = "'x'", at = "all", section-name = "missing-sec")
            then if ("1 + * 2") then unknown-action else process(name = "bad-params")
          </process>
          <process name="cycle-a">cycle-b</process>
          <process name="cycle-b">process(name = "cycle-a")</process>
          <process name="my.dotted">save</process>
          <process name="1leading-digit">save</process>
          <process name="xf:colon">save</process>
        </processes>
      )

      val issues = validateFormDefinition(form)

      assert(issues.contains(InvalidProcess("my.dotted", "Invalid process name")))
      assert(issues.contains(InvalidProcess("1leading-digit", "Invalid process name")))
      assert(issues.contains(InvalidProcess("xf:colon", "Invalid process name")))

      assert(issues.contains(InvalidProcess("bad-syntax", "Process syntax is invalid")))
      assert(issues.exists { case InvalidProcess("bad-params", d) => d.contains("does not support parameter \"bogus\""); case _ => false })
      assert(issues.exists { case InvalidProcess("bad-params", d) => d.contains("Parameter \"draft\""); case _ => false })
      assert(issues.exists { case InvalidProcess("bad-params", d) => d.contains("Parameter \"level\" of action \"validate\" requires a non-empty value"); case _ => false })
      assert(issues.exists { case InvalidProcess("bad-params", d) => d.contains("Action \"send\" requires at least one of"); case _ => false })
      assert(issues.exists { case InvalidProcess("bad-params", d) => d.contains("Unsupported value in parameter \"content\""); case _ => false })
      assert(issues.exists { case InvalidProcess("bad-params", d) => d.contains("Invalid duration \"1000\""); case _ => false })
      assert(issues.exists { case InvalidProcess("bad-params", d) => d.contains("Unsupported mode \"pdf\""); case _ => false })
      assert(issues.exists { case InvalidProcess("bad-params", d) => d.contains("Invalid identifier \"bad id\""); case _ => false })
      assert(issues.exists { case InvalidProcess("bad-params", d) => d.contains("Invalid \"at\" value \"0\""); case _ => false })
      assert(issues.exists { case InvalidProcess("bad-params", d) => d.contains("cannot specify both \"at\" and \"section-name\""); case _ => false })
      assert(issues.exists { case InvalidProcess("bad-params", d) => d.contains("Unknown action or sub-process \"unknown-action\""); case _ => false })
      assert(issues.exists { case InvalidProcess("bad-params", d) => d.contains("Process \"bad-params\" cannot call itself"); case _ => false })

      // XPath & AVT compilation errors + unresolved control/section references
      assert(issues.contains(InvalidXPathExpression(None, "process:bad-params", "https://example.org/{1 + }")))
      assert(issues.contains(InvalidXPathExpression(None, "process:bad-params", "$missing-var +")))
      assert(issues.contains(InvalidXPathExpression(None, "process:bad-params", "1 + * 2")))
      assert(issues.contains(UnresolvedControlReference(None, "process:bad-params", "missing-ctrl")))
      assert(issues.contains(UnresolvedControlReference(None, "process:bad-params", "missing-sec")))

      // Mutual sub-process cycle detection
      assert(issues.contains(InvalidProcess("cycle-a", """Circular sub-process call involving "cycle-a"""")))
      assert(issues.contains(InvalidProcess("cycle-b", """Circular sub-process call involving "cycle-b"""")))
    }
  }

  describe("XML Schema type validation (#816/#5746)") {

    it("must accept valid schema types with and without targetNamespace as well as component predefined types") {
      val withNsForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xs="http://www.w3.org/2001/XMLSchema"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:bk="http://example.org/books">
          <xh:head>
            <xf:model id="fr-form-model">
              <xs:schema targetNamespace="http://example.org/books" xmlns:bk="http://example.org/books">
                <xs:simpleType name="rating">
                  <xs:restriction base="xs:integer">
                    <xs:minInclusive value="1"/>
                    <xs:maxInclusive value="5"/>
                  </xs:restriction>
                </xs:simpleType>
              </xs:schema>
              <xf:instance id="fr-form-instance">
                <form><section-1><book-rating/><iban/></section-1></form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="book-rating-bind" name="book-rating" ref="book-rating" type="bk:rating"/>
                  <xf:bind id="iban-bind" name="iban" ref="iban" type="fr:iban"/>
                </xf:bind>
              </xf:bind>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="6"><xf:input id="book-rating-control" bind="book-rating-bind"/></fr:c>
                    <fr:c x="7" y="1" w="6"><fr:iban id="iban-control" bind="iban-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      assert(validateFormDefinition(withNsForm).isEmpty)
    }

    it("must report UnresolvedSchemaType when schema is missing, type is undefined, or prefix is undeclared") {
      val noSchemaForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xs="http://www.w3.org/2001/XMLSchema"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:bk="http://example.org/books">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form><section-1><rating-ctrl/><year-ctrl/><nested-ctrl/></section-1></form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="rating-ctrl-bind" name="rating-ctrl" ref="rating-ctrl" type="rating"/>
                  <xf:bind id="year-ctrl-bind" name="year-ctrl" ref="year-ctrl" type="undeclared:year"/>
                  <xf:bind id="nested-ctrl-bind" name="nested-ctrl" ref="nested-ctrl">
                    <xf:type id="v-1">bk:missing-type</xf:type>
                  </xf:bind>
                </xf:bind>
              </xf:bind>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="4"><xf:input id="rating-ctrl-control" bind="rating-ctrl-bind"/></fr:c>
                    <fr:c x="5" y="1" w="4"><xf:input id="year-ctrl-control" bind="year-ctrl-bind"/></fr:c>
                    <fr:c x="9" y="1" w="4"><xf:input id="nested-ctrl-control" bind="nested-ctrl-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val issues = validateFormDefinition(noSchemaForm)
      assert(issues.contains(UnresolvedSchemaType("rating-ctrl", "rating")))
      assert(issues.contains(UnresolvedSchemaType("year-ctrl", "undeclared:year")))
      assert(issues.contains(UnresolvedSchemaType("nested-ctrl", "bk:missing-type")))

      val validationXml = validateFormAsXml(noSchemaForm, includeStructureCheck = false)
      assert(validationXml.attValue("error-count") == "3")
      val issueTexts = (validationXml / "issue").map(_.stringValue)
      assert(issueTexts.contains("""Control "rating-ctrl" uses unknown XML Schema type "rating""""))
    }
  }

  describe("Detail buttons XPath validation in metadata (#2238)") {

    it("must accept valid button visible/enabled XPath expressions and report syntax or unresolved variable errors") {
      val validButtonsForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xs="http://www.w3.org/2001/XMLSchema"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form><section-1><amount/></section-1></form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="amount-bind" name="amount" ref="amount" type="xs:decimal"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                <metadata>
                  <detail-buttons>
                    <bar name="edit">save-final approve</bar>
                    <button name="approve" visible="$amount gt 100 and fr:mode() = 'edit'" enabled="not(fr:is-wizard-first-page())"/>
                  </detail-buttons>
                </metadata>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12"><xf:input id="amount-control" bind="amount-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      assert(validateFormDefinition(validButtonsForm).isEmpty)

      val invalidButtonsForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xs="http://www.w3.org/2001/XMLSchema"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form><section-1><amount/></section-1></form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="amount-bind" name="amount" ref="amount" type="xs:decimal"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                <metadata>
                  <detail-buttons>
                    <button name="approve" visible="$missing-control = 'yes'" enabled="1 + )"/>
                  </detail-buttons>
                </metadata>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12"><xf:input id="amount-control" bind="amount-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val issues = validateFormDefinition(invalidButtonsForm)
      assert(issues.contains(UnresolvedVariableReference(None, "button:approve/@visible", "missing-control")))
      assert(issues.exists {
        case InvalidXPathExpression(None, "button:approve/@enabled", _) => true
        case _                                                         => false
      })
    }

    it("must validate `<pdf-header-footer>` parameters and cell visibility formulas in form metadata (#5660)") {
      val validPdfForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xs="http://www.w3.org/2001/XMLSchema"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form><section-1><order-number/></section-1></form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="order-number-bind" name="order-number" ref="order-number"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                <metadata>
                  <pdf-header-footer>
                    <pages>
                      <all>
                        <header>
                          <right visible="xxf:non-blank($order-number)">
                            <value>Order {{$ord-num}} ({{$printed-on}})</value>
                          </right>
                        </header>
                      </all>
                    </pages>
                    <parameters>
                      <param name="ord-num" type="control-value" control-name="order-number"/>
                      <param name="printed-on" type="formula" value="format-date(current-date(), '[Y]-[M01]-[D01]')"/>
                    </parameters>
                  </pdf-header-footer>
                </metadata>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12"><xf:input id="order-number-control" bind="order-number-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      assert(validateFormDefinition(validPdfForm).isEmpty)

      val invalidPdfForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xs="http://www.w3.org/2001/XMLSchema"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form><section-1><order-number/></section-1></form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="order-number-bind" name="order-number" ref="order-number"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
                <metadata>
                  <pdf-header-footer>
                    <pages>
                      <all>
                        <header>
                          <right visible="1 + )">
                            <value>Order</value>
                          </right>
                        </header>
                      </all>
                    </pages>
                    <parameters>
                      <param name="ord-num" type="control-value" control-name="nonexistent-control"/>
                      <param name="bad-var" type="formula" value="concat('Ref: ', $missing-var)"/>
                    </parameters>
                  </pdf-header-footer>
                </metadata>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12"><xf:input id="order-number-control" bind="order-number-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val pdfIssues = validateFormDefinition(invalidPdfForm)
      assert(pdfIssues.contains(UnresolvedControlReference(None, "pdf-header-footer:param:ord-num", "nonexistent-control")))
      assert(pdfIssues.contains(UnresolvedVariableReference(None, "pdf-header-footer:param:bad-var/@value", "missing-var")))
      assert(pdfIssues.exists {
        case InvalidXPathExpression(None, "pdf-header-footer:all/header/right/@visible", _) => true
        case _                                                                              => false
      })
    }
  }

  describe("Stronger structural grammar and generic component validation") {

    it("must reject unknown/misplaced elements such as fr:foo in place of fr:section or inside grid cells") {
      val badForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:fb="http://orbeon.org/oxf/xml/form-builder">
          <xh:head>
            <xf:model id="fr-form-model">
              <fr:bogus-model-child/>
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <a/>
                    <b/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a" fb:calculate="'leaked'"/>
                  <xf:bind id="b-bind" name="b" ref="b">
                    <fr:bogus-bind-child/>
                  </xf:bind>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <a><label>A</label></a>
                    <b><label>B</label></b>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:foo id="section-1-section" bind="section-1-bind"/>
                <fr:section id="section-2-section" bind="section-1-bind">
                  <fr:c x="1" y="1" w="12"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="6">
                      <fr:foo id="a-control" bind="a-bind">
                        <xf:label ref="$form-resources/a/label"/>
                      </fr:foo>
                    </fr:c>
                    <fr:c x="7" y="1" w="6">
                      <xf:input id="b-control" bind="b-bind">
                        <fr:bogus-ctrl-child/>
                        <xf:label ref="$form-resources/b/label"/>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val issues = validateFormStructure(badForm)
      val codes  = issues.map(_.code).toSet
      assert(codes.contains("unexpected-element"))
      assert(codes.contains("unknown-component"))
      assert(codes.contains("unexpected-fb-annotation"))
      assert(issues.exists(_.message.contains("<fr:foo> inside <fr:body>")))
      assert(issues.exists(_.message.contains("<fr:foo> inside grid cell")))

      // Structural errors must also block validateFormAsXml (used by Publish)
      val pubXml = validateFormAsXml(badForm)
      assert(pubXml.attValue("blocking") == "true")
    }

    it("must accept auto-loaded XBL components, toolbox-indexed XBL components, and fb:initial-iterations") {
      val toolboxBinding = toRootElem(
        <xbl:xbl xmlns:xbl="http://www.w3.org/ns/xbl" xmlns:acme="http://example.org/acme">
          <xbl:binding id="acme-widget" element="acme|widget"/>
        </xbl:xbl>
      )
      val toolboxIndex =
        org.orbeon.oxf.xforms.xbl.BindingDescriptor.buildIndexFromBindingDescriptors(
          org.orbeon.oxf.xforms.xbl.BindingDescriptor.getAllRelevantDescriptors((toolboxBinding / (XBL -> "binding")).toList)
        )

      val validCustomForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:fb="http://orbeon.org/oxf/xml/form-builder"
          xmlns:acme="http://example.org/acme">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <grid-1>
                      <grid-1-iteration>
                        <plate/>
                        <widget/>
                      </grid-1-iteration>
                    </grid-1>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="grid-1-bind" name="grid-1" ref="grid-1">
                    <xf:bind id="grid-1-iteration-bind" name="grid-1-iteration" ref="grid-1-iteration">
                      <xf:bind id="plate-bind" name="plate" ref="plate"/>
                      <xf:bind id="widget-bind" name="widget" ref="widget"/>
                    </xf:bind>
                  </xf:bind>
                </xf:bind>
              </xf:bind>
              <xf:instance id="grid-1-template">
                <grid-1-iteration>
                  <plate/>
                  <widget/>
                </grid-1-iteration>
              </xf:instance>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <plate><label>Plate</label></plate>
                    <widget><label>Widget</label></widget>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid" bind="grid-1-bind" repeat="content" fb:initial-iterations="first">
                    <fr:c x="1" y="1" w="6">
                      <fr:california-plate id="plate-control" bind="plate-bind">
                        <xf:label ref="$form-resources/plate/label"/>
                      </fr:california-plate>
                    </fr:c>
                    <fr:c x="7" y="1" w="6">
                      <acme:widget id="widget-control" bind="widget-bind">
                        <xf:label ref="$form-resources/widget/label"/>
                      </acme:widget>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      assert((validateFormStructure(validCustomForm, Some(toolboxIndex)) ++ validateFormDefinition(validCustomForm)).isEmpty)
    }

    it("must detect duplicate IDs/names, overlapping grid cells, bad repeat templates, view/bind hierarchy mismatch, and duplicate resource langs") {
      val badIntegrityForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <a/>
                    <b/>
                  </section-1>
                  <section-2>
                    <rep-grid>
                      <rep-grid-iteration>
                        <c/>
                      </rep-grid-iteration>
                    </rep-grid>
                  </section-2>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a"/>
                  <xf:bind id="b-bind" name="b" ref="b"/>
                </xf:bind>
                <xf:bind id="section-2-bind" name="section-2" ref="section-2">
                  <xf:bind id="rep-grid-bind" name="rep-grid" ref="rep-grid">
                    <xf:bind id="rep-grid-iteration-bind" name="rep-grid-iteration" ref="rep-grid-iteration">
                      <xf:bind id="c-bind" name="c" ref="c"/>
                    </xf:bind>
                  </xf:bind>
                </xf:bind>
              </xf:bind>
              <xf:instance id="rep-grid-template">
                <wrong-root>
                  <c/>
                </wrong-root>
              </xf:instance>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>S1</label></section-1>
                    <section-2><label>S2</label></section-2>
                    <a><label>A</label></a>
                    <b><label>B</label></b>
                    <c><label>C</label></c>
                  </resource>
                  <resource xml:lang="en">
                    <section-1><label>S1 dup</label></section-1>
                    <section-2><label>S2 dup</label></section-2>
                    <a><label>A</label></a>
                    <b><label>B</label></b>
                    <c><label>C</label></c>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="8" h="2">
                      <xf:input id="a-control" bind="a-bind">
                        <xf:label ref="$form-resources/a/label"/>
                      </xf:input>
                    </fr:c>
                    <fr:c x="5" y="1" w="6" h="abc">
                      <xf:input id="a-control" bind="b-bind">
                        <xf:label ref="$form-resources/a/label"/>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                </fr:section>
                <fr:section id="section-2-section" bind="section-2-bind">
                  <xf:label ref="$form-resources/section-2/label"/>
                  <fr:grid id="rep-grid-grid" bind="rep-grid-bind" repeat="content">
                    <fr:c x="1" y="1" w="6">
                      <xf:input id="c-control" bind="c-bind">
                        <xf:label ref="$form-resources/c/label"/>
                      </xf:input>
                    </fr:c>
                    <fr:c x="4" y="1" w="6">
                      <xf:input id="b-control" bind="b-bind">
                        <xf:label ref="$form-resources/b/label"/>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val codes = validateFormStructure(badIntegrityForm).map(_.code).toSet
      assert(codes.contains("duplicate-id"))
      assert(codes.contains("duplicate-control-name"))
      assert(codes.contains("duplicate-resource-lang"))
      assert(codes.contains("invalid-cell-coordinates"))
      assert(codes.contains("overlapping-grid-cells"))
      assert(codes.contains("mismatched-bind-name"))
      assert(codes.contains("mismatched-bind-hierarchy"))
      assert(codes.contains("mismatched-repeat-template"))
    }
  }

  describe("Phase 2 semantic cross-references, schema compilation, metadata, orphans, and Edit Source warnings") {

    it("must detect dangling @validation, separate label issues, listener/service refs, sync refs, bad XSD/permissions, metadata/template issues, and orphans") {
      val form = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xs="http://www.w3.org/2001/XMLSchema"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xs:schema>
                <xs:simpleType name="bad">
                  <xs:restriction base="xs:nonExistentBaseType"/>
                </xs:simpleType>
              </xs:schema>
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <a/>
                    <unused-bind-ctrl/>
                    <orphan-data/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a">
                    <xf:relevant value="$missing-nested-var"/>
                  </xf:bind>
                  <xf:bind id="unused-bind-ctrl-bind" name="unused-bind-ctrl" ref="unused-bind-ctrl"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata>
                  <wizard>maybe</wizard>
                  <available-from dateTime="not-a-date"/>
                  <permissions>
                    <permission operations="bogus-op">
                      <anyone/>
                    </permission>
                  </permissions>
                  <detail-buttons>
                    <bar name="edit">save-final nonexistent-btn</bar>
                  </detail-buttons>
                  <email>
                    <templates>
                      <template name="default">
                        <subject>Hello {{$undeclared-email-param}}</subject>
                      </template>
                    </templates>
                  </email>
                  <pdf-header-footer>
                    <pages>
                      <all>
                        <header>
                          <left>
                            <value>{{$undeclared-pdf-param}}</value>
                          </left>
                        </header>
                      </all>
                    </pages>
                  </pdf-header-footer>
                </metadata>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <a><label>Control A</label></a>
                    <ghost><label>Ghost</label></ghost>
                    <orphan-res><label>Orphan</label></orphan-res>
                  </resource>
                </resources>
              </xf:instance>
              <fr:listener version="2018.2" events="value-changed" controls="a" actions="missing-action"/>
              <fr:action name="my-action" version="2018.2">
                <fr:service-call service="missing-svc"/>
              </fr:action>
              <fr:synchronize-repeated-content left="missing-left" right="missing-right" version="2018.2">
                <fr:map left="missing-map-l" right="missing-map-r"/>
              </fr:synchronize-repeated-content>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind" class="{if ($bad-class-var) then 'x' else 'y'}">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="4">
                      <xf:label id="a-label" for="a-control" ref="$form-resources/a/label"/>
                    </fr:c>
                    <fr:c x="5" y="1" w="4">
                      <xf:label id="ghost-label" for="ghost-control" ref="$form-resources/ghost/label"/>
                    </fr:c>
                    <fr:c x="9" y="1" w="4">
                      <xf:input id="a-control" bind="a-bind">
                        <xf:label ref="$form-resources/a/label"/>
                        <xf:hint ref="$form-resources/a/hint"/>
                        <xf:alert validation="missing-val-id"/>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val issues = validateFormDefinition(form)
      val codes  = issues.map(_.code).toSet

      assert(codes.contains("invalid-xml-schema"))
      assert(codes.contains("invalid-permissions"))
      assert(codes.contains("unresolved-validation"))
      assert(codes.contains("unresolved-separate-label"))
      assert(codes.contains("duplicate-control-label"))
      assert(codes.contains("unresolved-action"))
      assert(codes.contains("unresolved-service"))
      assert(codes.contains("unknown-detail-button"))
      assert(codes.contains("unresolved-template-param"))
      assert(codes.contains("invalid-metadata-value"))
      assert(codes.contains("orphan-bind"))
      assert(codes.contains("orphan-data-holder"))
      assert(codes.contains("orphan-resource-holder"))
      assert(codes.contains("missing-resource-subelement"))
      assert(issues.contains(UnresolvedVariableReference(Some("a"), "relevant", "missing-nested-var")))
      assert(issues.contains(UnresolvedVariableReference(Some("section-1"), "class", "bad-class-var")))
      assert(issues.contains(UnresolvedControlReference(None, "synchronize-repeated-content/@left", "missing-left")))
      assert(issues.contains(UnresolvedControlReference(None, "synchronize-repeated-content/map/@right", "missing-map-r")))

      // Edit Source (`validateFormStructureAsXml`) must report these semantic issues as non-blocking warnings
      val editSourceXml = validateFormStructureAsXml(form)
      assert(editSourceXml.attValue("blocking") == "false")
      assert(editSourceXml.attValue("error-count") == "0")
      assert(editSourceXml.attValue("warning-count").toInt > 0)
      assert((editSourceXml / "issue").forall(_.attValue("severity") == "warning"))
    }

    it("must accept fr:encrypt, model xxf actions, cross-section trigger actions, and dialogs, and warn on unregistered external components") {
      val validEdgeCaseForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <secret-field/>
                    <btn/>
                  </section-1>
                  <section-2>
                    <target-field/>
                  </section-2>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="secret-field-bind" name="secret-field" ref="secret-field"/>
                  <xf:bind id="btn-bind" name="btn" ref="btn"/>
                </xf:bind>
                <xf:bind id="section-2-bind" name="section-2" ref="section-2">
                  <xf:bind id="target-field-bind" name="target-field" ref="target-field"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <section-2><label>Section 2</label></section-2>
                    <secret-field><label>Secret</label></secret-field>
                    <btn><label>Update</label></btn>
                    <target-field><label>Target</label></target-field>
                  </resource>
                </resources>
              </xf:instance>
              <xxf:show event="xforms-model-construct-done" dialog="my-dialog"/>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="6">
                      <xf:input id="secret-field-control" bind="secret-field-bind">
                        <xf:label ref="$form-resources/secret-field/label"/>
                        <fr:encrypt/>
                      </xf:input>
                    </fr:c>
                    <fr:c x="7" y="1" w="6">
                      <xf:trigger id="btn-control" bind="btn-bind">
                        <xf:label ref="$form-resources/btn/label"/>
                        <xf:setvalue event="DOMActivate" bind="target-field-bind">updated</xf:setvalue>
                      </xf:trigger>
                    </fr:c>
                  </fr:grid>
                  <fr:alert-dialog id="section-alert-dialog">
                    <fr:label>Alert</fr:label>
                    <fr:message>Confirm?</fr:message>
                  </fr:alert-dialog>
                </fr:section>
                <fr:section id="section-2-section" bind="section-2-bind">
                  <xf:label ref="$form-resources/section-2/label"/>
                  <fr:grid id="grid-2-grid">
                    <fr:c x="1" y="1" w="12">
                      <xf:input id="target-field-control" bind="target-field-bind">
                        <xf:label ref="$form-resources/target-field/label"/>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                </fr:section>
                <xxf:dialog id="my-dialog">
                  <xf:output ref="instance('fr-form-instance')/section-2/target-field"/>
                </xxf:dialog>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val edgeStructureIssues = validateFormStructure(validEdgeCaseForm)
      assert(edgeStructureIssues.size == 1)
      assert(edgeStructureIssues.head.code == "custom-model-action")
      assert(edgeStructureIssues.head.severity == ValidationSeverity.Info)
      assert(! edgeStructureIssues.head.blocking)
      assert(validateFormDefinition(validEdgeCaseForm).isEmpty)

      val edgeEditSourceXml = validateFormStructureAsXml(validEdgeCaseForm)
      assert(edgeEditSourceXml.attValue("valid") == "true")
      assert(edgeEditSourceXml.attValue("blocking") == "false")
      assert(edgeEditSourceXml.attValue("error-count") == "0")
      assert(edgeEditSourceXml.attValue("warning-count") == "0")
      assert(edgeEditSourceXml.attValue("info-count") == "1")

      val externalComponentForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:ext="http://example.org/unregistered">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <custom-field/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="custom-field-bind" name="custom-field" ref="custom-field"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <custom-field><label>Custom</label></custom-field>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12">
                      <ext:custom-widget id="custom-field-control" bind="custom-field-bind">
                        <xf:label ref="$form-resources/custom-field/label"/>
                      </ext:custom-widget>
                    </fr:c>
                  </fr:grid>
                  <ext:custom-block/>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val extIssues = validateFormStructure(externalComponentForm)
      assert(extIssues.size == 2)
      assert(extIssues.forall(_.code == "unknown-external-component"))
      assert(extIssues.forall(_.severity == ValidationSeverity.Warning))
      assert(extIssues.forall(! _.blocking))

      val extEditSourceXml = validateFormStructureAsXml(externalComponentForm)
      assert(extEditSourceXml.attValue("blocking") == "false")
      assert(extEditSourceXml.attValue("error-count") == "0")
      assert(extEditSourceXml.attValue("warning-count") == "2")
    }

    it("must validate allowed ID suffixes on sections, grids, controls, separate labels, and binds") {
      val badSuffixForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <contact-information>
                    <a/>
                  </contact-information>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="contact-information-bind" name="contact-information" ref="contact-information">
                  <xf:bind id="a-bnd" name="a" ref="a"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <contact-information><label>Contact</label></contact-information>
                    <a><label>A</label></a>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="contact-information-sectionx" bind="contact-information-bind">
                  <xf:label ref="$form-resources/contact-information/label"/>
                  <fr:grid id="grid-1-gridx">
                    <fr:c x="1" y="1" w="6">
                      <xf:label id="a-lbl" for="a-ctrl" ref="$form-resources/a/label"/>
                    </fr:c>
                    <fr:c x="7" y="1" w="6">
                      <xf:input id="a-ctrl" bind="a-bnd"/>
                    </fr:c>
                  </fr:grid>
                </fr:section>
                <fr:section>
                  <xf:label ref="$form-resources/contact-information/label"/>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val badIssues = validateFormStructure(badSuffixForm).filter(_.code == "invalid-control-id")
      assert(badIssues.size == 6)
      assert(badIssues.forall(_.blocking))
      assert(badIssues.exists(_.message.contains("contact-information-sectionx")))
      assert(badIssues.exists(_.message.contains("grid-1-gridx")))
      assert(badIssues.exists(_.message.contains("a-lbl")))
      assert(badIssues.exists(_.message.contains("a-ctrl")))
      assert(badIssues.exists(_.message.contains("a-bnd")))
      assert(badIssues.exists(_.message.contains("missing an id attribute")))

      // Historical valid suffixes (-control on section/grid, -repeat on grid) must be accepted
      val legacySuffixForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <contact-information>
                    <a/>
                  </contact-information>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="contact-information-bind" name="contact-information" ref="contact-information">
                  <xf:bind id="a-bind" name="a" ref="a"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <contact-information><label>Contact</label></contact-information>
                    <a><label>A</label></a>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="contact-information-control" bind="contact-information-bind">
                  <xf:label ref="$form-resources/contact-information/label"/>
                  <fr:grid id="grid-1-control">
                    <fr:c x="1" y="1" w="6">
                      <xf:label id="a-label" for="a-control" ref="$form-resources/a/label"/>
                    </fr:c>
                    <fr:c x="7" y="1" w="6">
                      <xf:input id="a-control" bind="a-bind"/>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      assert((validateFormStructure(legacySuffixForm) ++ validateFormDefinition(legacySuffixForm)).isEmpty)
    }

    it("must validate LHHA @ref values and alert index bounds") {
      val badLhhaForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <a/>
                    <b/>
                    <expl/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a"/>
                  <xf:bind id="b-bind" name="b" ref="b"/>
                  <xf:bind id="expl-bind" name="expl" ref="expl"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <a><label>A</label><hint>Hint</hint><alert>Alert 1</alert></a>
                    <b><label>B</label><alert>Alert 1</alert></b>
                    <expl><text>Explanation</text></expl>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="4">
                      <xf:input id="a-control" bind="a-bind">
                        <xf:label ref="$form-resources/a/labelx"/>
                        <xf:hint ref="$form-resources/a/label"/>
                        <xf:alert ref="$fr-resources/detail/labels/alertx"/>
                        <xf:alert ref="$form-resources/a/alert[0]"/>
                      </xf:input>
                    </fr:c>
                    <fr:c x="5" y="1" w="4">
                      <xf:label id="b-label" for="b-control" ref="$form-resources/b/labelx"/>
                    </fr:c>
                    <fr:c x="9" y="1" w="4">
                      <xf:input id="b-control" bind="b-bind">
                        <xf:alert ref="$form-resources/b/alert[2]"/>
                      </xf:input>
                    </fr:c>
                    <fr:c x="1" y="2" w="12">
                      <fr:explanation id="expl-control" bind="expl-bind">
                        <fr:text ref="$form-resources/expl"/>
                      </fr:explanation>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val structIssues = validateFormStructure(badLhhaForm).filter(_.code == "invalid-lhha-ref")
      assert(structIssues.size == 6)
      assert(structIssues.forall(_.blocking))
      assert(structIssues.exists(_.message.contains("$fr-resources/detail/labels/alertx")))
      assert(structIssues.exists(_.message.contains("$form-resources/a/labelx")))
      assert(structIssues.exists(_.message.contains("$form-resources/a/label")))
      assert(structIssues.exists(_.message.contains("$form-resources/a/alert[0]")))
      assert(structIssues.exists(_.message.contains("$form-resources/b/labelx")))
      assert(structIssues.exists(_.message.contains("$form-resources/expl")))

      val defIssues = validateFormDefinition(badLhhaForm)
      assert(defIssues.contains(MissingResourceSubElement("b", "alert[2]")))
    }

    it("must validate vertical-align attribute on grid cells (#6706)") {
      val form = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <a/>
                    <b/>
                    <c/>
                    <d/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a"/>
                  <xf:bind id="b-bind" name="b" ref="b"/>
                  <xf:bind id="c-bind" name="c" ref="c"/>
                  <xf:bind id="d-bind" name="d" ref="d"/>
                </xf:bind>
              </xf:bind>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="3" vertical-align="top"><xf:input id="a-control" bind="a-bind"/></fr:c>
                    <fr:c x="4" y="1" w="3" vertical-align="middle"><xf:input id="b-control" bind="b-bind"/></fr:c>
                    <fr:c x="7" y="1" w="3" vertical-align="bottom"><xf:input id="c-control" bind="c-bind"/></fr:c>
                    <fr:c x="10" y="1" w="3" vertical-align="baseline"><xf:input id="d-control" bind="d-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val issues = validateFormStructure(form).filter(_.code == "invalid-cell-vertical-align")
      assert(issues.size == 1)
      assert(issues.head.message.contains("""vertical-align="baseline""""))
    }

    it("must validate horizontal-align attribute on grid cells (#6706)") {
      val form = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <a/>
                    <b/>
                    <c/>
                    <d/>
                    <e/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="a-bind" name="a" ref="a"/>
                  <xf:bind id="b-bind" name="b" ref="b"/>
                  <xf:bind id="c-bind" name="c" ref="c"/>
                  <xf:bind id="d-bind" name="d" ref="d"/>
                  <xf:bind id="e-bind" name="e" ref="e"/>
                </xf:bind>
              </xf:bind>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1"  y="1" w="2" horizontal-align="left"><fr:date id="a-control" bind="a-bind"/></fr:c>
                    <fr:c x="3"  y="1" w="2" horizontal-align="center"><fr:date id="b-control" bind="b-bind"/></fr:c>
                    <fr:c x="5"  y="1" w="2" horizontal-align="right"><fr:date id="c-control" bind="c-bind"/></fr:c>
                    <fr:c x="7"  y="1" w="3" horizontal-align="full"><fr:number-stepper id="d-control" bind="d-bind"/></fr:c>
                    <fr:c x="10" y="1" w="3" horizontal-align="justify"><xf:input id="e-control" bind="e-bind"/></fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val issues = validateFormStructure(form).filter(_.code == "invalid-cell-horizontal-align")
      assert(issues.size == 1)
      assert(issues.head.message.contains("""horizontal-align="justify""""))
    }

    it("must validate <xf:itemset> $form-resources/@ref paths and static itemset child @refs") {
      val badItemsetForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <c1/>
                    <c2/>
                    <c3/>
                    <c4/>
                    <c5/>
                    <c6/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="c1-bind" name="c1" ref="c1"/>
                  <xf:bind id="c2-bind" name="c2" ref="c2"/>
                  <xf:bind id="c3-bind" name="c3" ref="c3"/>
                  <xf:bind id="c4-bind" name="c4" ref="c4"/>
                  <xf:bind id="c5-bind" name="c5" ref="c5"/>
                  <xf:bind id="c6-bind" name="c6" ref="c6"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <c1><label>C1</label><item><label>One</label><value>1</value></item></c1>
                    <c2><label>C2</label><item><label>One</label><value>1</value></item></c2>
                    <c3><label>C3</label><item><label>One</label><value>1</value></item></c3>
                    <c4><label>C4</label><item><label>One</label><value>1</value></item></c4>
                    <c5><label>C5</label><item><label>One</label><value>1</value></item></c5>
                    <c6><label>C6</label><item><label>One</label><value>1</value><hint>H</hint></item></c6>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="6">
                      <xf:select1 id="c1-control" bind="c1-bind">
                        <xf:label ref="$form-resources/c1/label"/>
                        <xf:itemset ref="$form-resources/c1/itemx">
                          <xf:label ref="label"/>
                          <xf:value ref="value"/>
                        </xf:itemset>
                      </xf:select1>
                    </fr:c>
                    <fr:c x="7" y="1" w="6">
                      <xf:select1 id="c2-control" bind="c2-bind">
                        <xf:label ref="$form-resources/c2/label"/>
                        <xf:itemset ref="$form-resources/c2">
                          <xf:label ref="label"/>
                          <xf:value ref="value"/>
                        </xf:itemset>
                      </xf:select1>
                    </fr:c>
                    <fr:c x="1" y="2" w="6">
                      <xf:select1 id="c3-control" bind="c3-bind">
                        <xf:label ref="$form-resources/c3/label"/>
                        <xf:itemset ref="$form-resources/c3/item/extra">
                          <xf:label ref="label"/>
                          <xf:value ref="value"/>
                        </xf:itemset>
                      </xf:select1>
                    </fr:c>
                    <fr:c x="7" y="2" w="6">
                      <xf:select1 id="c4-control" bind="c4-bind">
                        <xf:label ref="$form-resources/c4/label"/>
                        <xf:itemset ref="$form-resources/c4/item[value != '1']">
                          <xf:label ref="label"/>
                          <xf:value ref="value"/>
                        </xf:itemset>
                      </xf:select1>
                    </fr:c>
                    <fr:c x="1" y="3" w="6">
                      <xf:select1 id="c5-control" bind="c5-bind">
                        <xf:label ref="$form-resources/c5/label"/>
                        <xf:itemset ref="$fr-resources/c5/item">
                          <xf:label ref="label"/>
                          <xf:value ref="value"/>
                        </xf:itemset>
                      </xf:select1>
                    </fr:c>
                    <fr:c x="7" y="3" w="6">
                      <xf:select1 id="c6-control" bind="c6-bind">
                        <xf:label ref="$form-resources/c6/label"/>
                        <xf:itemset ref="$form-resources/c6/item">
                          <xf:label ref="labelx"/>
                          <xf:value ref="valuex"/>
                          <xf:hint ref="hintx"/>
                        </xf:itemset>
                      </xf:select1>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val badIssues = validateFormStructure(badItemsetForm).filter(_.code == "invalid-itemset-ref")
      assert(badIssues.size == 8)
      assert(badIssues.forall(_.blocking))
      assert(badIssues.exists(_.message.contains("$form-resources/c1/itemx")))
      assert(badIssues.exists(_.message.contains("$form-resources/c2")))
      assert(badIssues.exists(_.message.contains("$form-resources/c3/item/extra")))
      assert(badIssues.exists(_.message.contains("$form-resources/c4/item[value != '1']")))
      assert(badIssues.exists(_.message.contains("$fr-resources/c5/item")))
      assert(badIssues.exists(_.message.contains("""ref="labelx"""")))
      assert(badIssues.exists(_.message.contains("""ref="valuex"""")))
      assert(badIssues.exists(_.message.contains("""ref="hintx"""")))

      val validItemsetForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <flat/>
                    <grouped/>
                    <svc/>
                    <ds/>
                    <xpath-ctrl/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="flat-bind" name="flat" ref="flat"/>
                  <xf:bind id="grouped-bind" name="grouped" ref="grouped"/>
                  <xf:bind id="svc-bind" name="svc" ref="svc"/>
                  <xf:bind id="ds-bind" name="ds" ref="ds"/>
                  <xf:bind id="xpath-ctrl-bind" name="xpath-ctrl" ref="xpath-ctrl"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <flat><label>Flat</label><item><label>A</label><value>a</value><hint>H</hint></item></flat>
                    <grouped><label>Grouped</label><item><label>G</label><item><label>A</label><value>a</value></item></item></grouped>
                    <svc><label>Service</label></svc>
                    <ds><label>Dataset</label></ds>
                    <xpath-ctrl><label>XPath</label></xpath-ctrl>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="6">
                      <xf:select1 id="flat-control" bind="flat-bind">
                        <xf:label ref="$form-resources/flat/label"/>
                        <xf:itemset ref="$form-resources/flat/item">
                          <xf:label ref="label"/>
                          <xf:value ref="value"/>
                          <xf:hint ref="hint"/>
                        </xf:itemset>
                      </xf:select1>
                    </fr:c>
                    <fr:c x="7" y="1" w="6">
                      <xf:select1 id="grouped-control" bind="grouped-bind">
                        <xf:label ref="$form-resources/grouped/label"/>
                        <xf:itemset ref="$form-resources/grouped//item">
                          <xf:label ref="label"/>
                          <xf:value ref="value"/>
                        </xf:itemset>
                      </xf:select1>
                    </fr:c>
                    <fr:c x="1" y="2" w="4">
                      <fr:databound-select1 id="svc-control" bind="svc-bind" resource="/fr/service/custom/orbeon/controls/countries">
                        <xf:label ref="$form-resources/svc/label"/>
                        <xf:itemset ref="/countries/country">
                          <xf:label ref="name"/>
                          <xf:value ref="us-code"/>
                        </xf:itemset>
                      </fr:databound-select1>
                    </fr:c>
                    <fr:c x="5" y="2" w="4">
                      <xf:select1 id="ds-control" bind="ds-bind">
                        <xf:label ref="$form-resources/ds/label"/>
                        <xf:itemset ref="/*/state" fr:dataset="us-states">
                          <xf:label ref="name"/>
                          <xf:value ref="code"/>
                        </xf:itemset>
                      </xf:select1>
                    </fr:c>
                    <fr:c x="9" y="2" w="4">
                      <xf:select1 id="xpath-ctrl-control" bind="xpath-ctrl-bind">
                        <xf:label ref="$form-resources/xpath-ctrl/label"/>
                        <xf:itemset ref="for $x in ('a', 'b') return $x">
                          <xf:label ref="."/>
                          <xf:value ref="."/>
                        </xf:itemset>
                      </xf:select1>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      assert((validateFormStructure(validItemsetForm) ++ validateFormDefinition(validItemsetForm)).isEmpty)
    }
  }

  describe("Incompatible control appearance and mediatype detection") {

    it("must warn on incompatible textarea appearance and mediatype combinations") {
      val badForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <html-autosize/>
                    <html-mixed/>
                    <md-autosize/>
                    <md-counter/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="html-autosize-bind" name="html-autosize" ref="html-autosize"/>
                  <xf:bind id="html-mixed-bind" name="html-mixed" ref="html-mixed"/>
                  <xf:bind id="md-autosize-bind" name="md-autosize" ref="md-autosize"/>
                  <xf:bind id="md-counter-bind" name="md-counter" ref="md-counter"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <html-autosize><label>HTML Autosize</label></html-autosize>
                    <html-mixed><label>HTML Mixed</label></html-mixed>
                    <md-autosize><label>Markdown Autosize</label></md-autosize>
                    <md-counter><label>Markdown Counter</label></md-counter>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="6">
                      <xf:textarea id="html-autosize-control" bind="html-autosize-bind" mediatype="text/html" appearance="xxf:autosize">
                        <xf:label ref="$form-resources/html-autosize/label"/>
                      </xf:textarea>
                    </fr:c>
                    <fr:c x="7" y="1" w="6">
                      <xf:textarea id="html-mixed-control" bind="html-mixed-bind" mediatype="text/html" appearance="character-counter xxf:autosize">
                        <xf:label ref="$form-resources/html-mixed/label"/>
                      </xf:textarea>
                    </fr:c>
                    <fr:c x="1" y="2" w="6">
                      <xf:textarea id="md-autosize-control" bind="md-autosize-bind" mediatype="text/markdown" appearance="xxf:autosize">
                        <xf:label ref="$form-resources/md-autosize/label"/>
                      </xf:textarea>
                    </fr:c>
                    <fr:c x="7" y="2" w="6">
                      <xf:textarea id="md-counter-control" bind="md-counter-bind" mediatype="text/markdown" appearance="character-counter">
                        <xf:label ref="$form-resources/md-counter/label"/>
                      </xf:textarea>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      val issues = validateFormDefinition(badForm)
      assert(issues == List(
        IncompatibleControlAppearance("html-autosize", "xxf:autosize",      "text/html"),
        IncompatibleControlAppearance("html-mixed",    "xxf:autosize",      "text/html"),
        IncompatibleControlAppearance("md-autosize",   "xxf:autosize",      "text/markdown"),
        IncompatibleControlAppearance("md-counter",    "character-counter", "text/markdown")
      ))
      assert(issues.forall(_.severity == ValidationSeverity.Warning))
      assert(issues.forall(! _.blocking))

      val checkXml = validateFormAsXml(badForm)
      assert(checkXml.attValue("blocking") == "false")
      assert(checkXml.attValue("warning-count") == "4")
      assert((checkXml / "issue").map(_.attValue("code")).toSet == Set("incompatible-control-appearance"))

      val editSourceXml = validateFormStructureAsXml(badForm)
      assert(editSourceXml.attValue("blocking") == "false")
      assert(editSourceXml.attValue("warning-count") == "4")
    }

    it("must accept valid textarea appearance and mediatype combinations") {
      val validForm = toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <plain-autosize/>
                    <plain-both/>
                    <html-plain/>
                    <html-counter/>
                    <md-plain/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="plain-autosize-bind" name="plain-autosize" ref="plain-autosize"/>
                  <xf:bind id="plain-both-bind" name="plain-both" ref="plain-both"/>
                  <xf:bind id="html-plain-bind" name="html-plain" ref="html-plain"/>
                  <xf:bind id="html-counter-bind" name="html-counter" ref="html-counter"/>
                  <xf:bind id="md-plain-bind" name="md-plain" ref="md-plain"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata/>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <plain-autosize><label>Plain Autosize</label></plain-autosize>
                    <plain-both><label>Plain Both</label></plain-both>
                    <html-plain><label>HTML Plain</label></html-plain>
                    <html-counter><label>HTML Counter</label></html-counter>
                    <md-plain><label>Markdown Plain</label></md-plain>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="6">
                      <xf:textarea id="plain-autosize-control" bind="plain-autosize-bind" appearance="xxf:autosize">
                        <xf:label ref="$form-resources/plain-autosize/label"/>
                      </xf:textarea>
                    </fr:c>
                    <fr:c x="7" y="1" w="6">
                      <xf:textarea id="plain-both-control" bind="plain-both-bind" appearance="xxf:autosize character-counter">
                        <xf:label ref="$form-resources/plain-both/label"/>
                      </xf:textarea>
                    </fr:c>
                    <fr:c x="1" y="2" w="4">
                      <xf:textarea id="html-plain-control" bind="html-plain-bind" mediatype="text/html">
                        <xf:label ref="$form-resources/html-plain/label"/>
                      </xf:textarea>
                    </fr:c>
                    <fr:c x="5" y="2" w="4">
                      <xf:textarea id="html-counter-control" bind="html-counter-bind" mediatype="text/html" appearance="character-counter">
                        <xf:label ref="$form-resources/html-counter/label"/>
                      </xf:textarea>
                    </fr:c>
                    <fr:c x="9" y="2" w="4">
                      <xf:textarea id="md-plain-control" bind="md-plain-bind" mediatype="text/markdown">
                        <xf:label ref="$form-resources/md-plain/label"/>
                      </xf:textarea>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

      assert((validateFormStructure(validForm) ++ validateFormDefinition(validForm)).isEmpty)
    }
  }

  describe("Database services policy validation") {

    def formWithDbService(app: String, form: String, datasource: String): NodeInfo =
      toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form><section-1><field-1/></section-1></form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="field-1-bind" name="field-1" ref="field-1"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata">
                <metadata>
                  <application-name>{app}</application-name>
                  <form-name>{form}</form-name>
                </metadata>
              </xf:instance>
              <xf:instance id="fr-form-resources">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <field-1><label>Field 1</label></field-1>
                  </resource>
                </resources>
              </xf:instance>
              <xf:instance id="lookup-instance" class="fr-database-service" xxf:exclude-result-prefixes="#all">
                <body>{s"""<sql:config xmlns:sql="http://orbeon.org/oxf/xml/sql"><sql:datasource>$datasource</sql:datasource><sql:query>SELECT 1</sql:query></sql:config>"""}</body>
              </xf:instance>
              <xf:submission id="lookup-submission" class="fr-database-service" resource="/fr/service/custom/orbeon/database" method="post" serialization="application/xml"/>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12">
                      <xf:input id="field-1-control" bind="field-1-bind">
                        <xf:label ref="$form-resources/field-1/label"/>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

    it("must report DatabaseServicesDisabled when database services are disabled for the form") {
      val issues = validateFormDefinition(formWithDbService("acme", "order", "hr"))
      assert(issues == List(DatabaseServicesDisabled("lookup")))
    }

    it("must report DisallowedDatabaseServiceDatasource when datasource is not allowed and no issue when allowed") {
      DynamicTestPropertyProvider.withOverrides(
        "oxf.fr.service.database.enable.acme.*"      -> ("boolean", "true"),
        "oxf.fr.service.database.datasources.acme.*" -> ("string",  "hr crm")
      ) {
        assert(
          validateFormDefinition(formWithDbService("acme", "order", "sqlite")) ==
            List(DisallowedDatabaseServiceDatasource("lookup", "sqlite"))
        )
        assert(validateFormDefinition(formWithDbService("acme", "order", "hr")).isEmpty)
      }
    }
  }

  describe("HTTP services and databound control URL policy validation (#8320)") {

    def formWithHttpAndDatabound(
      app             : String,
      form            : String,
      serviceUrl      : String,
      dropdownUrl     : String,
      externalInstOpt : Option[String] = None
    ): NodeInfo =
      toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form><section-1><country/></section-1></form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="country-bind" name="country" ref="country"/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata">
                <metadata>
                  <application-name>{app}</application-name>
                  <form-name>{form}</form-name>
                </metadata>
              </xf:instance>
              <xf:instance id="fr-form-resources">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <country><label>Country</label></country>
                  </resource>
                </resources>
              </xf:instance>
              {
                externalInstOpt.toSeq.map { src =>
                  <xf:instance id="ext-catalog" src={src}/>
                }
              }
              <xf:instance id="fetch-orders-instance" class="fr-service" xxf:exclude-result-prefixes="#all">
                <body>&lt;params/&gt;</body>
              </xf:instance>
              <xf:submission id="fetch-orders-submission" class="fr-service" resource={serviceUrl} method="get" serialization="none"/>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12">
                      <fr:databound-select1 id="country-control" bind="country-bind" resource={dropdownUrl}>
                        <xf:label ref="$form-resources/country/label"/>
                        <xf:itemset ref="/items/item">
                          <xf:label ref="label"/>
                          <xf:value ref="value"/>
                        </xf:itemset>
                      </fr:databound-select1>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

    it("must allow internal custom services by default and report DisallowedHttpServiceUrl on external or internal-admin URLs") {
      val internalOk =
        formWithHttpAndDatabound(
          app         = "acme",
          form        = "order",
          serviceUrl  = "/fr/service/custom/orbeon/echo",
          dropdownUrl = "/fr/service/custom/orbeon/controls/countries?country-name={$country}"
        )
      assert(validateFormDefinition(internalOk).isEmpty)

      val externalAndS3Disallowed =
        formWithHttpAndDatabound(
          app             = "acme",
          form            = "order",
          serviceUrl      = "https://api.acme.example.com/v1/orders/{$country}",
          dropdownUrl     = "/fr/service/s3/crud/acme/order/data/1/att.bin",
          externalInstOpt = Some("https://evil.example.org/catalog.xml")
        )
      assert(
        validateFormDefinition(externalAndS3Disallowed) == List(
          DisallowedHttpServiceUrl("fetch-orders", "https://api.acme.example.com/v1/orders/{$country}"),
          DisallowedHttpServiceUrl("ext-catalog",  "https://evil.example.org/catalog.xml"),
          DisallowedHttpServiceUrl("country",      "/fr/service/s3/crud/acme/order/data/1/att.bin", Some("country"))
        )
      )
    }

    it("must allow allowlisted external URLs and AVTs while still rejecting non-public literal hosts without allow-private-ips") {
      DynamicTestPropertyProvider.withOverrides(
        "oxf.fr.service.http.allowed-urls.acme.order" -> ("string", "https://api.acme.example.com/v1 https://*.catalog.example.org")
      ) {
        val allowedForm =
          formWithHttpAndDatabound(
            app             = "acme",
            form            = "order",
            serviceUrl      = "https://api.acme.example.com/v1/orders/{$country}",
            dropdownUrl     = "https://eu.catalog.example.org/countries?q={$country}",
            externalInstOpt = Some("https://us.catalog.example.org/static.xml")
          )
        assert(validateFormDefinition(allowedForm).isEmpty)

        val privateIpAttempt =
          formWithHttpAndDatabound(
            app         = "acme",
            form        = "order",
            serviceUrl  = "http://169.254.169.254/latest/meta-data/",
            dropdownUrl = "https://eu.catalog.example.org/countries"
          )
        assert(
          validateFormDefinition(privateIpAttempt) == List(
            DisallowedHttpServiceUrl("fetch-orders", "http://169.254.169.254/latest/meta-data/")
          )
        )
      }
    }
  }

  describe("Inline XBL rejection and allowed XPath functions validation (#5746 / #7266)") {

    def formWithHeadXbl(xblNodes: scala.xml.NodeSeq, calculateExprOpt: Option[String] = None): NodeInfo =
      toRootElem(
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:xbl="http://www.w3.org/ns/xbl"
          xmlns:xxbl="http://orbeon.org/oxf/xml/xbl"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:acme="http://example.org/acme"
          xmlns:sys="java:java.lang.System"
          xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <field-1/>
                  </section-1>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                  <xf:bind id="field-1-bind" name="field-1" ref="field-1" calculate={calculateExprOpt.orNull}/>
                </xf:bind>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata>
                  <application-name>acme</application-name>
                  <form-name>inline-xbl-check</form-name>
                </metadata>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="false">
                <resources>
                  <resource xml:lang="en">
                    <section-1><label>Section 1</label></section-1>
                    <field-1><label>Field 1</label></field-1>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
            {xblNodes}
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="section-1-section" bind="section-1-bind">
                  <xf:label ref="$form-resources/section-1/label"/>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12">
                      <xf:input id="field-1-control" bind="field-1-bind">
                        <xf:label ref="$form-resources/field-1/label"/>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>
      )

    it("must reject user-defined inline XBL components and tampered section-template bindings as blocking structural errors") {
      val disallowedCases: List[(String, scala.xml.NodeSeq)] = List(
        "user-defined inline XBL component" ->
          <xbl:xbl xmlns:xbl="http://www.w3.org/ns/xbl" xmlns:acme="http://example.org/acme">
            <xbl:binding id="acme-widget" element="acme|widget">
              <xbl:template/>
            </xbl:binding>
          </xbl:xbl>,
        "empty xbl:xbl" ->
          <xbl:xbl xmlns:xbl="http://www.w3.org/ns/xbl"/>,
        "xbl:script inside xbl:xbl" ->
          <xbl:xbl xmlns:xbl="http://www.w3.org/ns/xbl">
            <xbl:script>alert(1)</xbl:script>
          </xbl:xbl>,
        "fr-section-component outside section-template library namespace" ->
          <xbl:xbl xmlns:xbl="http://www.w3.org/ns/xbl" xmlns:acme="http://example.org/acme">
            <xbl:binding id="acme-sec-component" element="acme|sec" class="fr-section-component">
              <xbl:implementation/>
              <xbl:template/>
            </xbl:binding>
          </xbl:xbl>,
        "multi-selector smuggling on fr-section-component" ->
          <xbl:xbl
            xmlns:xbl="http://www.w3.org/ns/xbl"
            xmlns:acme="http://example.org/acme"
            xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
            <xbl:binding id="acme-sec-component" element="component|sec, acme|evil" class="fr-section-component">
              <xbl:implementation/>
              <xbl:template/>
            </xbl:binding>
          </xbl:xbl>,
        "xxbl:format on fr-section-component" ->
          <xbl:xbl
            xmlns:xbl="http://www.w3.org/ns/xbl"
            xmlns:xxbl="http://orbeon.org/oxf/xml/xbl"
            xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
            <xbl:binding
              id="acme-sec-component"
              element="component|sec"
              class="fr-section-component"
              xxbl:format="doc('secret.xml')">
              <xbl:implementation/>
              <xbl:template/>
            </xbl:binding>
          </xbl:xbl>,
        "xxbl:transform on fr-section-component xbl:template" ->
          <xbl:xbl
            xmlns:xbl="http://www.w3.org/ns/xbl"
            xmlns:xxbl="http://orbeon.org/oxf/xml/xbl"
            xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
            <xbl:binding id="acme-sec-component" element="component|sec" class="fr-section-component">
              <xbl:implementation/>
              <xbl:template xxbl:transform="oxf:unsafe-xslt"/>
            </xbl:binding>
          </xbl:xbl>,
        "xxbl:global inside fr-section-component" ->
          <xbl:xbl
            xmlns:xbl="http://www.w3.org/ns/xbl"
            xmlns:xxbl="http://orbeon.org/oxf/xml/xbl"
            xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
            <xbl:binding id="acme-sec-component" element="component|sec" class="fr-section-component">
              <xxbl:global/>
              <xbl:implementation/>
              <xbl:template/>
            </xbl:binding>
          </xbl:xbl>,
        "custom xbl:handler action inside fr-section-component" ->
          <xbl:xbl
            xmlns:xbl="http://www.w3.org/ns/xbl"
            xmlns:xf="http://www.w3.org/2002/xforms"
            xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
            <xbl:binding id="acme-sec-component" element="component|sec" class="fr-section-component">
              <xbl:handlers>
                <xbl:handler event="xforms-enabled">
                  <xf:setvalue ref="instance()" value="doc('secret.xml')"/>
                </xbl:handler>
              </xbl:handlers>
              <xbl:implementation/>
              <xbl:template/>
            </xbl:binding>
          </xbl:xbl>
      )

      for ((label, xblNode) <- disallowedCases) {
        val form   = formWithHeadXbl(xblNode)
        val issues = validateFormStructure(form)
        assert(issues.exists(i => i.code == "disallowed-inline-xbl" && i.blocking), s"Expected blocking disallowed-inline-xbl for: $label (got: $issues)")

        val editSourceXml = validateFormStructureAsXml(form)
        assert(editSourceXml.attValue("blocking") == "true", s"Expected Edit Source blocking=true for: $label")

        val checkFormXml = validateFormAsXml(form)
        assert(checkFormXml.attValue("blocking") == "true", s"Expected Publish/Check Form blocking=true for: $label")
      }
    }

    it("must accept untampered section-template xbl:binding elements with 2018.2 listeners and legacy action dispatches") {
      val validSectionTemplateXbl =
        <xbl:xbl
          xmlns:xbl="http://www.w3.org/ns/xbl"
          xmlns:xxbl="http://orbeon.org/oxf/xml/xbl"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:frf="java:org.orbeon.oxf.fr.FormRunner"
          xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
          <xbl:binding id="acme-sec-component" element="component|sec" class="fr-section-component">
            <xbl:handlers>
              <fr:listener version="2018.2" events="value-changed" controls="inner" actions="my-action"/>
              <xbl:handler
                xxbl:scope="outer"
                xxf:phantom="true"
                observer="fr-view-component"
                event="xforms-value-changed"
                if="frf:controlMatchesNameAndLibrary(event('xxf:absolute-targetid'), ('inner'), 'acme')">
                <xf:dispatch xxbl:scope="inner" name="fr-call-user-legacy-action" targetid="sec-model">
                  <xf:property name="action-source" value="event('xxf:absolute-targetid')"/>
                </xf:dispatch>
              </xbl:handler>
            </xbl:handlers>
            <xbl:implementation>
              <xf:model id="sec-model"/>
            </xbl:implementation>
            <xbl:template>
              <xf:group id="fr-section-template-view"/>
            </xbl:template>
          </xbl:binding>
        </xbl:xbl>

      assert(validateFormStructure(formWithHeadXbl(validSectionTemplateXbl)).isEmpty)
    }

    it("must report DisallowedXPathFunction on disallowed functions and honor per-form allowed-functions overrides") {
      val docAttempt = formWithHeadXbl(scala.xml.NodeSeq.Empty, Some("doc('secret.xml')"))
      assert(validateFormDefinition(docAttempt) == List(DisallowedXPathFunction(Some("field-1"), "calculate", "doc")))

      val xxfInstanceAttempt = formWithHeadXbl(scala.xml.NodeSeq.Empty, Some("xxf:instance('fr-form-metadata')/*"))
      assert(validateFormDefinition(xxfInstanceAttempt) == List(DisallowedXPathFunction(Some("field-1"), "calculate", "xxf:instance")))

      val javaAttempt = formWithHeadXbl(scala.xml.NodeSeq.Empty, Some("sys:getenv('PATH')"))
      assert(validateFormDefinition(javaAttempt) == List(DisallowedXPathFunction(Some("field-1"), "calculate", "sys:getenv")))

      val envAttempt = formWithHeadXbl(scala.xml.NodeSeq.Empty, Some("environment-variable('ORBEON_APP_REGION')"))
      assert(validateFormDefinition(envAttempt) == List(DisallowedXPathFunction(Some("field-1"), "calculate", "environment-variable")))

      DynamicTestPropertyProvider.withDefinitionOverrides(
        DynamicTestPropertyProvider.PropertyDef(
          getName       = "oxf.fr.detail.formula.allowed-functions.acme.inline-xbl-check",
          getValue      = "+fn:environment-variable",
          getType       = "string",
          getNamespaces = java.util.Collections.singletonMap("fn", org.orbeon.oxf.xml.AllowedFunctions.DefaultFunctionNamespace)
        )
      ) {
        assert(validateFormDefinition(envAttempt).isEmpty)
        assert(validateFormDefinition(docAttempt) == List(DisallowedXPathFunction(Some("field-1"), "calculate", "doc")))
      }
    }
  }
}
