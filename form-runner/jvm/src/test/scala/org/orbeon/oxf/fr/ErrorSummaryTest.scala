/**
 *  Copyright (C) 2014 Orbeon, Inc.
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
package org.orbeon.oxf.fr

import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xforms.action.XFormsAPI.*
import org.orbeon.oxf.xforms.control.XFormsComponentControl
import org.orbeon.oxf.xforms.control.controls.XFormsTriggerControl
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.oxf.xml.dom.Converter.*
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xbl.ErrorSummary
import org.scalatest.funspec.AnyFunSpecLike

class ErrorSummaryTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike {

  describe("fr:error-summary") {

    it("#1689: show errors when placed before observed") {
      withTestExternalContext { _ =>

        val doc = this setupDocument
          <xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
              xmlns:xf="http://www.w3.org/2002/xforms"
              xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
              xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
            <xh:head>
              <xf:model xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary">
                <xf:instance>
                  <invalid/>
                </xf:instance>
                <xf:bind ref="." constraint="false()"/>
                <xf:dispatch
                  event="xforms-ready"
                  name="fr-show-relevant-errors"
                  targetid="error-summary"/>
              </xf:model>
            </xh:head>
            <xh:body>
              <fr:error-summary id="error-summary" observer="my-group"/>
              <xf:group id="my-group">
                <xf:input ref="." id="my-input">
                  <xf:alert>alert</xf:alert>
                </xf:input>
              </xf:group>
            </xh:body>
          </xh:html>.toDocument

        withContainingDocument(doc) {
          val errorSummary           = resolveObject[XFormsComponentControl]("error-summary").get
          val stateInstance          = errorSummary.nestedContainerOpt.get.models.head.getInstance("fr-state-instance").documentInfo
          val visibleAlertCountAttr  = stateInstance / * / "visible-counts" /@ "alert"
          val visibleAlertCountValue = visibleAlertCountAttr.headOption.map(_.stringValue).getOrElse("")

          assert(visibleAlertCountValue === "1")
        }
      }
    }

    it("#8284: Content Filter errors include label, sequential numbers, clickable links, and control names") {
      withTestExternalContext { _ =>

        val doc = this setupDocument
          <xh:html
            xmlns:xh="http://www.w3.org/1999/xhtml"
            xmlns:xf="http://www.w3.org/2002/xforms"
            xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
            xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
            xml:lang="en">
            <xh:head>
              <xf:model
                xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary"
                xxf:xbl-support="org.orbeon.oxf.fr.xbl.FormRunnerXblSupport">
                <xf:instance id="fr-form-instance">
                  <form>
                    <first/>
                    <input-content-filter>Look at that ass</input-content-filter>
                    <textarea-content-filter>Some f-u-c-k text</textarea-content-filter>
                    <last/>
                  </form>
                </xf:instance>
                <xf:instance id="results">
                  <results names="" labels=""/>
                </xf:instance>
                <xf:bind ref="first" required="true()"/>
                <xf:bind ref="last"  required="true()"/>
                <xf:action event="xforms-ready">
                  <xf:dispatch
                    name="fr-show-relevant-errors"
                    targetid="error-summary-control-bottom"/>
                  <xf:setvalue ref="instance('results')/@names"  value="string-join(for $e in fr:errors() return string($e/@name), ',')"/>
                  <xf:setvalue ref="instance('results')/@labels" value="string-join(for $e in fr:errors() return string($e/@label), '|')"/>
                </xf:action>
              </xf:model>
            </xh:head>
            <xh:body>
              <xf:group id="my-group">
                <xf:input id="first-control" ref="first">
                  <xf:label>First Field</xf:label>
                  <xf:alert>Missing value</xf:alert>
                </xf:input>
                <xf:input id="input-content-filter-control" ref="input-content-filter" appearance="content-filter">
                  <xf:label>Text Field with Content Filter</xf:label>
                  <xf:alert>Missing or incorrect value</xf:alert>
                </xf:input>
                <xf:textarea id="textarea-content-filter-control" ref="textarea-content-filter" appearance="content-filter">
                  <xf:label>Plain Text Area with Content Filter</xf:label>
                  <xf:alert>Missing or incorrect value</xf:alert>
                </xf:textarea>
                <xf:input id="last-control" ref="last">
                  <xf:label>Last Field</xf:label>
                  <xf:alert>Missing value</xf:alert>
                </xf:input>
              </xf:group>
              <xf:output id="fr-errors-names"  ref="instance('results')/@names"/>
              <xf:output id="fr-errors-labels" ref="instance('results')/@labels"/>
              <fr:error-summary id="error-summary-control-bottom" observer="my-group"/>
            </xh:body>
          </xh:html>.toDocument

        withContainingDocument(doc) {
          val errorSummary   = resolveObject[XFormsComponentControl]("error-summary-control-bottom").get
          val model          = errorSummary.nestedContainerOpt.get.models.head
          val errorsInstance = model.getInstance("fr-errors-instance").documentInfo
          val errorElems     = (errorsInstance / * / "error").toList

          assert(errorElems.size === 4)
          assert(errorElems.map(_.attValue("label")) === List(
            "First Field",
            "Text Field with Content Filter",
            "Plain Text Area with Content Filter",
            "Last Field"
          ))
          assert(errorElems.map(_.attValue("alert")) === List(
            "Missing value",
            "This content appears to use inappropriate language.",
            "This content appears to use inappropriate language.",
            "Missing value"
          ))
          assert(errorElems.map(e => ErrorSummary.controlNameForControlIdOpt(e.attValue("id"), doc)) === List(
            Some("first"),
            Some("input-content-filter"),
            Some("textarea-content-filter"),
            Some("last")
          ))

          val triggerLabels =
            ControlsIterator(errorSummary, includeSelf = false)
              .collect { case t: XFormsTriggerControl if t.isRelevant => t.getLabel(EventCollector.Throw).getOrElse("") }
              .toList

          assert(triggerLabels === List(
            """<span class="fr-error-number" aria-hidden="true">1. </span><div class="fr-error-label">First Field</div><div class="fr-error-alert fr-error-alert-error">Missing value</div>""",
            """<span class="fr-error-number" aria-hidden="true">2. </span><div class="fr-error-label">Text Field with Content Filter</div><div class="fr-error-alert fr-error-alert-error">This content appears to use inappropriate language.</div>""",
            """<span class="fr-error-number" aria-hidden="true">3. </span><div class="fr-error-label">Plain Text Area with Content Filter</div><div class="fr-error-alert fr-error-alert-error">This content appears to use inappropriate language.</div>""",
            """<span class="fr-error-number" aria-hidden="true">4. </span><div class="fr-error-label">Last Field</div><div class="fr-error-alert fr-error-alert-error">Missing value</div>"""
          ))

          assert(getValueControl("fr-errors-names").getValue(EventCollector.Throw) === "first,input-content-filter,textarea-content-filter,last")
          assert(getValueControl("fr-errors-labels").getValue(EventCollector.Throw) === "First Field|Text Field with Content Filter|Plain Text Area with Content Filter|Last Field")
        }
      }
    }
  }
}
