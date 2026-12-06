package org.orbeon.oxf.xforms.function.xxforms

import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xml.dom.Converter.*
import org.scalatest.funspec.AnyFunSpecLike


class ValidationFunctionsTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike {

  describe("xxf:max-length() and xxf:min-length()") {
    it("counts the text content for xf:HTMLFragment") {

      val doc =
        <xh:html
            xmlns:xh="http://www.w3.org/1999/xhtml"
            xmlns:xf="http://www.w3.org/2002/xforms"
            xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
            <xh:head>
                <xf:model id="my-model">
                    <xf:instance id="my-instance">
                        <_ xmlns="">
                            <max-html>&lt;p&gt;12345&lt;/p&gt;</max-html>
                            <min-html>&lt;p&gt;12345&lt;/p&gt;</min-html>
                            <inner-text/>
                        </_>
                    </xf:instance>
                    <xf:bind ref="max-html" type="xf:HTMLFragment" constraint="xxf:max-length(5)"/>
                    <xf:bind ref="min-html" type="xf:HTMLFragment" constraint="xxf:min-length(5)"/>
                    <xf:bind ref="inner-text" calculate="xxf:inner-text(../max-html)"/>
                </xf:model>
            </xh:head>
            <xh:body>
                <xf:input id="max-html-input" ref="max-html">
                    <xf:label>HTML</xf:label>
                </xf:input>
                <xf:input id="min-html-input" ref="min-html">
                    <xf:label>HTML</xf:label>
                </xf:input>
                <xf:output id="inner-text-output" ref="inner-text">
                    <xf:label>Inner text</xf:label>
                </xf:output>
            </xh:body>
        </xh:html>.toDocument

      withTestExternalContext { _ =>
        withActionAndDoc(setupDocument(doc)) {
          assert(isValid("max-html-input"))
          assert(isValid("min-html-input"))
          assert(getControlValue("inner-text-output") == "12345")

          setControlValue("max-html-input", "<p>123456</p>")
          setControlValue("min-html-input", "<p>1234</p>")

          assert(! isValid("max-html-input"))
          assert(! isValid("min-html-input"))
        }
      }
    }
  }

  describe("xxf:is-blank() and xxf:non-blank() on typed nodes and sequences") {
    it("evaluates without atomization errors and tracks value dependencies") {

      val doc =
        <xh:html
            xmlns:xh="http://www.w3.org/1999/xhtml"
            xmlns:xf="http://www.w3.org/2002/xforms"
            xmlns:xs="http://www.w3.org/2001/XMLSchema"
            xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
            <xh:head>
                <xf:model id="my-model" xxf:expose-xpath-types="true" xxf:xpath-analysis="true">
                    <xf:instance id="my-instance">
                        <_ xmlns="">
                            <pages>1225</pages>
                            <item/>
                            <item>  </item>
                            <pages-blank/>
                            <pages-non-blank/>
                            <items-blank/>
                            <items-non-blank/>
                        </_>
                    </xf:instance>
                    <xf:bind id="pages-bind" name="pages" ref="pages" type="xf:integer" constraint="xxf:is-blank(.) or xs:integer(.) gt 0"/>
                    <xf:bind ref="item" type="xf:integer"/>
                    <xf:bind ref="pages-blank"     calculate="xxf:is-blank($pages)"/>
                    <xf:bind ref="pages-non-blank" calculate="xxf:non-blank($pages)"/>
                    <xf:bind ref="items-blank"     calculate="xxf:is-blank(../item)"/>
                    <xf:bind ref="items-non-blank" calculate="xxf:non-blank(../item)"/>
                </xf:model>
            </xh:head>
            <xh:body>
                <xf:input id="pages-input" bind="pages-bind">
                    <xf:label>Pages</xf:label>
                </xf:input>
                <xf:output id="pages-blank-output"     ref="pages-blank"/>
                <xf:output id="pages-non-blank-output" ref="pages-non-blank"/>
                <xf:output id="items-blank-output"     ref="items-blank"/>
                <xf:output id="items-non-blank-output" ref="items-non-blank"/>
            </xh:body>
        </xh:html>.toDocument

      withTestExternalContext { _ =>
        withActionAndDoc(setupDocument(doc)) {
          // Valid positive integer
          assert(isValid("pages-input"))
          assert(getControlValue("pages-blank-output")     == "false")
          assert(getControlValue("pages-non-blank-output") == "true")

          // Sequence of two blank/whitespace typed nodes
          assert(getControlValue("items-blank-output")     == "true")
          assert(getControlValue("items-non-blank-output") == "false")

          // Blank optional integer must remain valid and trigger recalculation via PathMap
          setControlValue("pages-input", "")
          assert(isValid("pages-input"))
          assert(getControlValue("pages-blank-output")     == "true")
          assert(getControlValue("pages-non-blank-output") == "false")

          // Zero and negative integers must fail the constraint
          setControlValue("pages-input", "0")
          assert(! isValid("pages-input"))
          assert(getControlValue("pages-blank-output")     == "false")
          assert(getControlValue("pages-non-blank-output") == "true")

          setControlValue("pages-input", "-5")
          assert(! isValid("pages-input"))

          // Non-integer string must fail type/constraint without unhandled XPath errors
          setControlValue("pages-input", "abc")
          assert(! isValid("pages-input"))
          assert(getControlValue("pages-blank-output")     == "false")
          assert(getControlValue("pages-non-blank-output") == "true")
        }
      }
    }
  }
}
