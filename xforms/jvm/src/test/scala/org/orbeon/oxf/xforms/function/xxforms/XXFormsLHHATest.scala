/**
 * Copyright (C) 2011 Orbeon, Inc.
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
package org.orbeon.oxf.xforms.function.xxforms

import org.orbeon.oxf.test.{DocumentTestBase, PipelineContextSupport, ResourceManagerSupport}
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.oxf.xml.dom.Converter.*
import org.scalatest.funspec.AnyFunSpecLike

class XXFormsLHHATest extends DocumentTestBase with ResourceManagerSupport with PipelineContextSupport with AnyFunSpecLike {

  describe("LHHA functions") {

    it("must evaluate xxf:label/help/hint/alert functions") {

    this setupDocument
      <xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
         xmlns:xf="http://www.w3.org/2002/xforms"
         xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
         xmlns:ev="http://www.w3.org/2001/xml-events">
        <xh:head>
          <xf:model>
            <xf:instance>
              <value label="My label" help="My help" hint="My hint" alert="My alert"/>
            </xf:instance>

            <xf:bind ref="instance()" constraint="false()"/>

            <xf:instance id="results">
              <results label="" help="" hint="" alert=""/>
            </xf:instance>

            <xf:action ev:event="xforms-ready" context="instance('results')">
              <xf:setvalue ref="@label" value="xxf:label('my-input')"/>
              <xf:setvalue ref="@help" value="xxf:help('my-input')"/>
              <xf:setvalue ref="@hint" value="xxf:hint('my-input')"/>
              <xf:setvalue ref="@alert" value="xxf:alert('my-input')"/>
            </xf:action>
          </xf:model>
        </xh:head>
        <xh:body>
          <xf:input id="my-input" ref=".">
            <xf:label ref="@label"/>
            <xf:help ref="@help"/>
            <xf:hint ref="@hint"/>
            <xf:alert ref="@alert"/>
          </xf:input>

          <xf:output id="label" ref="instance('results')/@label"/>
          <xf:output id="help" ref="instance('results')/@help"/>
          <xf:output id="hint" ref="instance('results')/@hint"/>
          <xf:output id="alert" ref="instance('results')/@alert"/>
        </xh:body>
      </xh:html>.toDocument

    // NOTE: Make the control invalid so that the alert message is not empty
    for (lhha <- Seq("label", "help", "hint", "alert"))
      assert(getValueControl(lhha).getValue(EventCollector.Throw) === "My " + lhha)
  }

    it("must evaluate external LHHA functions and classes") {

    this setupDocument
      <xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
         xmlns:xf="http://www.w3.org/2002/xforms"
         xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
        <xh:head>
          <xf:model>
            <xf:instance>
              <_>
                <val required="true" readonly="false"/>
                <label>&lt;b&gt;External label&lt;/b&gt;</label>
                <help>External help</help>
                <hint>External hint</hint>
                <alert>External alert</alert>
              </_>
            </xf:instance>

            <xf:bind ref="val" required="@required = 'true'" readonly="@readonly = 'true'" constraint="false()"/>

            <xf:instance id="results">
              <results label="" help="" hint="" alert=""/>
            </xf:instance>

            <xf:action event="xforms-ready" context="instance('results')">
              <xf:setvalue ref="@label" value="xxf:label('my-input')"/>
              <xf:setvalue ref="@help"  value="xxf:help('my-input')"/>
              <xf:setvalue ref="@hint"  value="xxf:hint('my-input')"/>
              <xf:setvalue ref="@alert" value="xxf:alert('my-input')"/>
            </xf:action>
          </xf:model>
        </xh:head>
        <xh:body>
          <xf:label id="ext-label" for="my-input" ref="label" mediatype="text/html"/>
          <xf:help  id="ext-help"  for="my-input" ref="help"/>
          <xf:hint  id="ext-hint"  for="my-input" ref="hint"/>
          <xf:alert id="ext-alert" for="my-input" ref="alert"/>

          <xf:input id="my-input" ref="val"/>

          <xf:output id="label" ref="instance('results')/@label"/>
          <xf:output id="help"  ref="instance('results')/@help"/>
          <xf:output id="hint"  ref="instance('results')/@hint"/>
          <xf:output id="alert" ref="instance('results')/@alert"/>
        </xh:body>
      </xh:html>.toDocument

    assert(getValueControl("label").getValue(EventCollector.Throw) === "<b>External label</b>")
    assert(getValueControl("help").getValue(EventCollector.Throw)  === "External help")
    assert(getValueControl("hint").getValue(EventCollector.Throw)  === "External hint")
    assert(getValueControl("alert").getValue(EventCollector.Throw) === "External alert")

    val inputControl = getSingleNodeControl("my-input")
    assert(inputControl.getLabel(EventCollector.Throw).contains("<b>External label</b>"))
    assert(inputControl.isHTMLLabel)

    val extLabelControl = getSingleNodeControl("ext-label").asInstanceOf[org.orbeon.oxf.xforms.control.controls.XFormsLHHAControl]
    assert(extLabelControl.associatedControlsRequired)
    assert(extLabelControl.associatedControlsEmpty.contains(true))
    assert(! extLabelControl.associatedControlsReadonly)

    setControlValueWithEventSearchNested("my-input", "Alice")
    val extLabelAfterFill = getSingleNodeControl("ext-label").asInstanceOf[org.orbeon.oxf.xforms.control.controls.XFormsLHHAControl]
    assert(extLabelAfterFill.associatedControlsRequired)
    assert(extLabelAfterFill.associatedControlsEmpty.contains(false))
  }

    it("#8284: must expose label/help/hint via xxbl:label-for on UI events without inheriting outer alert") {

      this setupDocument
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:xbl="http://www.w3.org/ns/xbl"
          xmlns:xxbl="http://orbeon.org/oxf/xml/xbl"
          xmlns:my="http://example.org/my">
          <xh:head>
            <xf:model>
              <xf:instance>
                <_>
                  <v1/>
                  <v2/>
                </_>
              </xf:instance>
              <xf:bind ref="v1" constraint="false()"/>
              <xf:bind ref="v2" constraint="false()"/>

              <xf:instance id="results">
                <results
                  label1="" help1="" hint1="" alert1=""
                  label2="" help2="" hint2="" alert2=""/>
              </xf:instance>
            </xf:model>

            <xbl:xbl>
              <xbl:binding
                id="my-with-inner-alert"
                element="my|with-inner-alert"
                xxbl:mode="binding lhha value"
                xxbl:label-for="inner">
                <xbl:implementation>
                  <xf:model id="m1">
                    <xf:instance id="local"><_><v/></_></xf:instance>
                    <xf:bind ref="v" constraint="false()"/>
                  </xf:model>
                </xbl:implementation>
                <xbl:template>
                  <xf:input id="inner" ref="instance('local')/v">
                    <xf:alert>Inner alert</xf:alert>
                  </xf:input>
                </xbl:template>
              </xbl:binding>

              <xbl:binding
                id="my-without-inner-alert"
                element="my|without-inner-alert"
                xxbl:mode="binding lhha value"
                xxbl:label-for="inner">
                <xbl:template>
                  <xf:input id="inner" ref="xxf:binding('my-without-inner-alert')"/>
                </xbl:template>
              </xbl:binding>
            </xbl:xbl>
          </xh:head>
          <xh:body>
            <xf:group id="g1">
              <xf:action event="xforms-invalid" xxf:phantom="true" phase="capture" if="event('xxf:targetid') = 'inner'">
                <xf:setvalue ref="instance('results')/@label1" value="event('xxf:label')"/>
                <xf:setvalue ref="instance('results')/@help1"  value="event('xxf:help')"/>
                <xf:setvalue ref="instance('results')/@hint1"  value="event('xxf:hint')"/>
                <xf:setvalue ref="instance('results')/@alert1" value="event('xxf:alert')"/>
              </xf:action>
              <my:with-inner-alert id="c1" ref="v1">
                <xf:label>Outer Label 1</xf:label>
                <xf:help>Outer Help 1</xf:help>
                <xf:hint>Outer Hint 1</xf:hint>
                <xf:alert>Outer Alert 1</xf:alert>
              </my:with-inner-alert>
            </xf:group>

            <xf:group id="g2">
              <xf:action event="xforms-invalid" xxf:phantom="true" phase="capture" if="event('xxf:targetid') = 'inner'">
                <xf:setvalue ref="instance('results')/@label2" value="event('xxf:label')"/>
                <xf:setvalue ref="instance('results')/@help2"  value="event('xxf:help')"/>
                <xf:setvalue ref="instance('results')/@hint2"  value="event('xxf:hint')"/>
                <xf:setvalue ref="instance('results')/@alert2" value="event('xxf:alert')"/>
              </xf:action>
              <my:without-inner-alert id="c2" ref="v2">
                <xf:label>Outer Label 2</xf:label>
                <xf:help>Outer Help 2</xf:help>
                <xf:hint>Outer Hint 2</xf:hint>
                <xf:alert>Outer Alert 2</xf:alert>
              </my:without-inner-alert>
            </xf:group>

            <xf:output id="label1" ref="instance('results')/@label1"/>
            <xf:output id="help1"  ref="instance('results')/@help1"/>
            <xf:output id="hint1"  ref="instance('results')/@hint1"/>
            <xf:output id="alert1" ref="instance('results')/@alert1"/>
            <xf:output id="label2" ref="instance('results')/@label2"/>
            <xf:output id="help2"  ref="instance('results')/@help2"/>
            <xf:output id="hint2"  ref="instance('results')/@hint2"/>
            <xf:output id="alert2" ref="instance('results')/@alert2"/>
          </xh:body>
        </xh:html>.toDocument

      assert(getValueControl("label1").getValue(EventCollector.Throw) === "Outer Label 1")
      assert(getValueControl("help1").getValue(EventCollector.Throw)  === "Outer Help 1")
      assert(getValueControl("hint1").getValue(EventCollector.Throw)  === "Outer Hint 1")
      assert(getValueControl("alert1").getValue(EventCollector.Throw) === "Inner alert")

      assert(getValueControl("label2").getValue(EventCollector.Throw) === "Outer Label 2")
      assert(getValueControl("help2").getValue(EventCollector.Throw)  === "Outer Help 2")
      assert(getValueControl("hint2").getValue(EventCollector.Throw)  === "Outer Hint 2")
      assert(getValueControl("alert2").getValue(EventCollector.Throw) === "")
    }
  }
}