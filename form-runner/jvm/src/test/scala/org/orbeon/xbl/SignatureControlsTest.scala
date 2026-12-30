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

import org.orbeon.oxf.common.Version
import org.orbeon.oxf.fr.FormRunnerAllowedFunctions
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, XFormsSupport}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.analysis.PartAnalysisBuilder
import org.orbeon.oxf.xforms.control.{XFormsComponentControl, XFormsValueControl}
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.oxf.xforms.processor.handlers.XHTMLOutput
import org.orbeon.oxf.xforms.state.{AnnotatedTemplate, XFormsStateManager}
import org.orbeon.oxf.xml.dom.Converter.*
import org.orbeon.oxf.xml.dom.Extensions.*
import org.orbeon.oxf.xml.dom.LocationSAXContentHandler
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike


class SignatureControlsTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with XFormsSupport {

  describe("SignatureSupport") {

    it("must normalize whitespace in signature text") {
      assert(SignatureSupport.normalizeSignatureText(null)                  == "")
      assert(SignatureSupport.normalizeSignatureText("")                    == "")
      assert(SignatureSupport.normalizeSignatureText("   \t\n  ")           == "")
      assert(SignatureSupport.normalizeSignatureText("  Erik   Bruchez \n") == "Erik Bruchez")
    }

    it("must validate typed signature against expected value (whitespace-insensitive, case-sensitive)") {
      // Blank value or blank expected value passes constraint (requiredness is checked separately)
      assert(SignatureSupport.isValidTypedSignature("", "Erik Bruchez"))
      assert(SignatureSupport.isValidTypedSignature("   ", "Erik Bruchez"))
      assert(SignatureSupport.isValidTypedSignature("Erik Bruchez", ""))
      assert(SignatureSupport.isValidTypedSignature("Erik Bruchez", "   "))

      // Exact and whitespace-normalized matches
      assert(SignatureSupport.isValidTypedSignature("Erik Bruchez", "Erik Bruchez"))
      assert(SignatureSupport.isValidTypedSignature("  Erik   Bruchez ", "Erik Bruchez"))
      assert(SignatureSupport.isValidTypedSignature("Erik Bruchez", " Erik\tBruchez "))

      // Case-sensitive and different names fail
      assert(! SignatureSupport.isValidTypedSignature("erik bruchez", "Erik Bruchez"))
      assert(! SignatureSupport.isValidTypedSignature("ERIK BRUCHEZ", "Erik Bruchez"))
      assert(! SignatureSupport.isValidTypedSignature("Erik", "Erik Bruchez"))
    }

    it("must validate agreement checkbox based on required state") {
      assert(! SignatureSupport.isValidAgreementCheckbox(isRequired = true,  value = "false"))
      assert(! SignatureSupport.isValidAgreementCheckbox(isRequired = true,  value = ""))
      assert(! SignatureSupport.isValidAgreementCheckbox(isRequired = true,  value = null))
      assert(SignatureSupport.isValidAgreementCheckbox(isRequired   = true,  value = "true"))
      assert(SignatureSupport.isValidAgreementCheckbox(isRequired   = true,  value = " true "))

      assert(SignatureSupport.isValidAgreementCheckbox(isRequired   = false, value = "false"))
      assert(SignatureSupport.isValidAgreementCheckbox(isRequired   = false, value = ""))
      assert(SignatureSupport.isValidAgreementCheckbox(isRequired   = false, value = "true"))
    }
  }

  describe("fr:typed-signature XBL control") {

    it("must validate expected-value AVT dynamically, render cursive preview, and link aria-describedby") {
      assume(Version.isPE)

      val xhtml =
        <xh:html
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:xs="http://www.w3.org/2001/XMLSchema"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model
              xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary"
              xxf:analysis.calculate="true">
              <xf:instance id="fr-form-instance">
                <form>
                  <first-name>Erik</first-name>
                  <last-name>Bruchez</last-name>
                  <waiver/>
                  <sig-free/>
                  <sig-matched/>
                  <sig-readonly>  Erik   Bruchez </sig-readonly>
                  <sig-plain-readonly>Erik Bruchez</sig-plain-readonly>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="sig-free-bind"           ref="sig-free"           type="fr:typed-signature" required="true()" xxf:whitespace="trim"/>
                <xf:bind id="sig-matched-bind"        ref="sig-matched"        type="fr:typed-signature" required="true()" xxf:whitespace="trim"/>
                <xf:bind id="sig-readonly-bind"       ref="sig-readonly"       type="fr:typed-signature"/>
                <xf:bind id="sig-plain-readonly-bind" ref="sig-plain-readonly" type="fr:typed-signature"/>
              </xf:bind>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:explanation id="waiver-control" ref="waiver">
              <fr:text value="'By entering my name, I agree to the waiver.'"/>
            </fr:explanation>

            <fr:typed-signature id="sig-free-control" bind="sig-free-bind" described-by="waiver">
              <xf:label>Enter your full name</xf:label>
              <xf:hint>Legal full name</xf:hint>
            </fr:typed-signature>

            <fr:typed-signature
              id="sig-matched-control"
              bind="sig-matched-bind"
              expected-value="{/form/first-name} {/form/last-name}">
              <xf:label>Confirm your full name</xf:label>
            </fr:typed-signature>

            <fr:typed-signature id="sig-readonly-control" bind="sig-readonly-bind" fr:static-readonly="true">
              <xf:label>Signed by</xf:label>
            </fr:typed-signature>

            <fr:typed-signature id="sig-plain-readonly-control" bind="sig-plain-readonly-bind" show-preview="false" fr:static-readonly="true">
              <xf:label>Signed by (plain)</xf:label>
            </fr:typed-signature>
          </xh:body>
        </xh:html>.toDocument

      withTestExternalContext { _ =>
        withXFormsDocument(xhtml) { doc =>
          withActionAndDoc(doc) {
            // 1. Free signature: initially empty and invalid because required
            assert(! isValid("sig-free-control"))
            setControlValueWithEventSearchNested("sig-free-control", "Jane Doe")
            assert(isValid("sig-free-control"))

            // Check that inner <xh:input> has autocomplete="name" and merges hint + described-by explanation IDs
            val freeInput = doc.getControlByEffectiveId("sig-free-control≡input").asInstanceOf[XFormsValueControl]
            assert(freeInput.evaluatedExtensionAttributes.values.exists(_ == "name"))
            assert(freeInput.evaluatedExtensionAttributes.values.exists(_.contains("waiver-control")))

            // 2. Matched signature: must match "Erik Bruchez" (whitespace-insensitive, case-sensitive)
            assert(! isValid("sig-matched-control"))

            setControlValueWithEventSearchNested("sig-matched-control", "erik bruchez")
            assert(! isValid("sig-matched-control"))

            setControlValueWithEventSearchNested("sig-matched-control", "Erik   Bruchez")
            assert(isValid("sig-matched-control"))

            // Changing `/form/first-name` dynamically re-evaluates `xxbl:constraint`
            withAction {
              XFormsAPI.setvalue(doc.findInstance("fr-form-instance").get.rootElement / "first-name", "Alex")
            }
            assert(! isValid("sig-matched-control"))

            withAction {
              XFormsAPI.setvalue(doc.findInstance("fr-form-instance").get.rootElement / "last-name", "Vernet")
            }
            setControlValueWithEventSearchNested("sig-matched-control", "Alex Vernet")
            assert(isValid("sig-matched-control"))

            // 3. Static read-only outputs
            val readonlyOut = doc.getControlByEffectiveId("sig-readonly-control≡output").asInstanceOf[XFormsValueControl]
            assert(readonlyOut.getFormattedValue(EventCollector.Throw).contains("Erik Bruchez"))

            val plainReadonlyOut = doc.getControlByEffectiveId("sig-plain-readonly-control≡output").asInstanceOf[XFormsValueControl]
            assert(plainReadonlyOut.getFormattedValue(EventCollector.Throw).contains("Erik Bruchez"))
          }
        }
      }
    }

    it("must evaluate expected-value with frf:controlVariableValue under restricted Form Runner functions (#7266)") {
      assume(Version.isPE)

      val allowedFunctionsSpec =
        FormRunnerAllowedFunctions.allowedFunctionsPropertyAsUriQualifiedNames("tests", "simple-signatures", None).getOrElse("")

      val xhtml =
        <xh:html
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:xs="http://www.w3.org/2001/XMLSchema"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:frf="java:org.orbeon.oxf.fr.FormRunner">
          <xh:head>
            <xf:model
              id="fr-form-model"
              xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary"
              xxf:allowed-functions={allowedFunctionsSpec}
              xxf:analysis.calculate="true">
              <xf:instance id="fr-form-instance">
                <form>
                  <section-1>
                    <first-name>Erik</first-name>
                    <last-name>Bruchez</last-name>
                  </section-1>
                  <section-2>
                    <signature/>
                  </section-2>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')" xxf:functions="restricted">
                <xf:bind id="section-1-bind" ref="section-1" name="section-1">
                  <xf:bind id="first-name-bind" ref="first-name" name="first-name"/>
                  <xf:bind id="last-name-bind"  ref="last-name"  name="last-name"/>
                </xf:bind>
                <xf:bind id="section-2-bind" ref="section-2" name="section-2">
                  <xf:bind id="signature-bind" ref="signature" name="signature" type="fr:typed-signature" required="true()" xxf:whitespace="trim"/>
                </xf:bind>
              </xf:bind>
            </xf:model>
          </xh:head>
          <xh:body>
            <xf:group ref="instance('fr-form-instance')" xxf:functions="restricted">
              <xf:input id="first-name-control" bind="first-name-bind">
                <xf:label>First Name</xf:label>
              </xf:input>
              <xf:input id="last-name-control" bind="last-name-bind">
                <xf:label>Last Name</xf:label>
              </xf:input>
              <fr:typed-signature
                id="signature-control"
                bind="signature-bind"
                expected-value="{frf:controlVariableValue('first-name', ())} {frf:controlVariableValue('last-name', ())}">
                <xf:label>Enter your full name</xf:label>
              </fr:typed-signature>
            </xf:group>
          </xh:body>
        </xh:html>.toDocument

      withTestExternalContext { _ =>
        withXFormsDocument(xhtml) { doc =>
          withActionAndDoc(doc) {
            assert(! isValid("signature-control"))

            setControlValueWithEventSearchNested("signature-control", "Erik Wrong")
            assert(! isValid("signature-control"))

            setControlValueWithEventSearchNested("signature-control", "Erik Bruchez")
            assert(isValid("signature-control"))

            setControlValueWithEventSearchNested("first-name-control", "Alex")
            assert(! isValid("signature-control"))

            setControlValueWithEventSearchNested("signature-control", "Alex Bruchez")
            assert(isValid("signature-control"))
          }
        }
      }
    }
  }

  describe("fr:agreement-checkbox XBL control") {

    it("must require being checked when required and react to dynamic required formulas") {

      val xhtml =
        <xh:html
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:xs="http://www.w3.org/2001/XMLSchema"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model
              xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary"
              xxf:analysis.calculate="true"
              xxf:expose-xpath-types="true">
              <xf:instance id="fr-form-instance">
                <form>
                  <must-consent>false</must-consent>
                  <mandatory-consent>false</mandatory-consent>
                  <conditional-consent>false</conditional-consent>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="mandatory-consent-bind"   ref="mandatory-consent"   type="fr:agreement-checkbox" required="true()"/>
                <xf:bind id="conditional-consent-bind" ref="conditional-consent" type="fr:agreement-checkbox" required="../must-consent = 'true'"/>
              </xf:bind>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:agreement-checkbox id="mandatory-consent-control" bind="mandatory-consent-bind">
              <xf:label>I agree to the terms and conditions</xf:label>
            </fr:agreement-checkbox>

            <fr:agreement-checkbox id="conditional-consent-control" bind="conditional-consent-bind">
              <xf:label>I consent to parental waiver</xf:label>
            </fr:agreement-checkbox>
          </xh:body>
        </xh:html>.toDocument

      withTestExternalContext { _ =>
        withXFormsDocument(xhtml) { doc =>
          withActionAndDoc(doc) {
            // 1. Mandatory agreement checkbox starts unchecked ("false") and invalid
            assert(getControlValue("mandatory-consent-control") == "false")
            assert(! isValid("mandatory-consent-control"))

            // Checking (item index "0") makes it valid and sets bound value to "true"
            setControlValueWithEventSearchNested("mandatory-consent-control", "0")
            assert(getControlValue("mandatory-consent-control") == "true")
            assert(isValid("mandatory-consent-control"))

            // Unchecking returns value to "false" and makes it invalid again
            setControlValueWithEventSearchNested("mandatory-consent-control", "")
            assert(getControlValue("mandatory-consent-control") == "false")
            assert(! isValid("mandatory-consent-control"))

            // 2. Conditional agreement checkbox: valid when not required, invalid once required becomes true
            assert(isValid("conditional-consent-control"))

            withAction {
              XFormsAPI.setvalue(doc.findInstance("fr-form-instance").get.rootElement / "must-consent", "true")
            }
            assert(! isValid("conditional-consent-control"))

            setControlValueWithEventSearchNested("conditional-consent-control", "0")
            assert(isValid("conditional-consent-control"))
          }
        }
      }
    }
  }

  describe("xxf:aria-describedby extension attribute on xf:input") {

    it("must merge and deduplicate hint and custom aria-describedby tokens and omit blank attributes") {

      val xhtml =
        <xh:html
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
          <xh:head>
            <xf:model>
              <xf:instance id="main">
                <form>
                  <v1/>
                  <v2/>
                </form>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <xf:input id="with-hint-input" ref="v1" xxf:aria-describedby="ext-1  ext-2 ext-1">
              <xf:label>With Hint</xf:label>
              <xf:hint>Field hint</xf:hint>
            </xf:input>
            <xf:input id="blank-ext-input" ref="v2" xxf:aria-describedby="   ">
              <xf:label>Blank Extension</xf:label>
            </xf:input>
          </xh:body>
        </xh:html>.toDocument

      withTestExternalContext { implicit ec =>
        withXFormsDocument(xhtml) { doc =>
          val template = AnnotatedTemplate(PartAnalysisBuilder.createFromDocument(xhtml)(XFormsStateManager.newIndentedLogger)._1)
          val receiver = new LocationSAXContentHandler
          XHTMLOutput.send(doc, template, ec)(receiver)

          val allInputs =
            receiver.getDocument.getRootElement
              .descendantElementIterator(includeSelf = true)
              .filter(_.getName == "input")
              .toList

          val withHintHtmlInput = allInputs.find(e => Option(e.attributeValue("id")).exists(_.startsWith("with-hint-input"))).get
          assert(withHintHtmlInput.attributeValue("aria-describedby") == "with-hint-input≡≡t ext-1 ext-2")

          val blankExtHtmlInput = allInputs.find(e => Option(e.attributeValue("id")).exists(_.startsWith("blank-ext-input"))).get
          assert(blankExtHtmlInput.attributeValue("aria-describedby") == null)
        }
      }
    }
  }
}
