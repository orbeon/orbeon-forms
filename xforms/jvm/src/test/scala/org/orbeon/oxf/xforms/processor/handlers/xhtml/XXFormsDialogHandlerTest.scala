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
package org.orbeon.oxf.xforms.processor.handlers.xhtml

import org.orbeon.dom
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xforms.analysis.PartAnalysisBuilder
import org.orbeon.oxf.xforms.processor.handlers.XHTMLOutput
import org.orbeon.oxf.xforms.state.{AnnotatedTemplate, XFormsStateManager}
import org.orbeon.oxf.xml.dom.Converter.*
import org.orbeon.oxf.xml.dom.Extensions.*
import org.orbeon.oxf.xml.dom.LocationSAXContentHandler
import org.scalatest.funspec.AnyFunSpecLike


class XXFormsDialogHandlerTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike {

  describe("Accessible name of `xxf:dialog` (#8189)") {

    val doc =
      <xh:html
        xmlns:xh="http://www.w3.org/1999/xhtml"
        xmlns:xf="http://www.w3.org/2002/xforms"
        xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
        xmlns:xbl="http://www.w3.org/ns/xbl"
        xmlns:foo="http://example.org/foo">
        <xh:head>
          <xf:model>
            <xf:instance id="instance">
              <values>
                <title>Banana</title>
                <empty/>
                <titles>
                  <title>Apple</title>
                  <title>Cherry</title>
                </titles>
              </values>
            </xf:instance>
          </xf:model>
          <xbl:xbl>
            <xbl:binding id="foo-dialog" element="foo|dialog">
              <xbl:template>
                <xxf:dialog id="dialog">
                  <xf:label>Inner</xf:label>
                </xxf:dialog>
              </xbl:template>
            </xbl:binding>
          </xbl:xbl>
        </xh:head>
        <xh:body>
          <xxf:dialog id="static-dialog">
            <xf:label>Strawberry</xf:label>
          </xxf:dialog>
          <xxf:dialog id="bound-dialog">
            <xf:label ref="title"/>
          </xxf:dialog>
          <xxf:dialog id="empty-dialog">
            <xf:label ref="empty"/>
          </xxf:dialog>
          <xxf:dialog id="no-label-dialog"/>
          <xxf:dialog id="named-dialog" xh:aria-label="Name given by the author">
            <xf:label>Title</xf:label>
          </xxf:dialog>
          <xf:repeat id="repeat" ref="titles/title">
            <xxf:dialog id="repeated-dialog">
              <xf:label ref="."/>
            </xxf:dialog>
          </xf:repeat>
          <foo:dialog id="component"/>
        </xh:body>
      </xh:html>.toDocument

    def withRenderedRoot[T](body: dom.Element => T): T =
      withTestExternalContext { ec =>
        withXFormsDocument(doc) { xfcd =>
          val template = AnnotatedTemplate(PartAnalysisBuilder.createFromDocument(doc)(XFormsStateManager.newIndentedLogger)._1)
          val receiver = new LocationSAXContentHandler
          XHTMLOutput.send(xfcd, template, ec)(receiver)
          body(receiver.getDocument.getRootElement)
        }
      }

    def findById(root: dom.Element, id: String): Option[dom.Element] =
      root.descendantElementIterator(includeSelf = true).find(_.attributeValue("id") == id)

    def dialogAndHead(root: dom.Element, dialogId: String): (dom.Element, dom.Element) = {
      val dialog = findById(root, dialogId).get
      val head   = dialog.elements.head
      assert(dialog.getName == "dialog")
      assert(head.attributeValue("class") == "xxforms-dialog-head")
      (dialog, head)
    }

    // The dialog is named after the element which shows its label
    def assertNamedByHead(root: dom.Element, dialogId: String, expectedHeadId: String, expectedLabel: String): Unit = {
      val (dialog, head) = dialogAndHead(root, dialogId)
      assert(head.attributeValue("id") == expectedHeadId)
      assert(dialog.attributeValue("aria-labelledby") == expectedHeadId)
      assert(head.getStringValue.trim == expectedLabel)
    }

    it("must point `aria-labelledby` to the element which shows the label") {
      withRenderedRoot { root =>
        assertNamedByHead(root, "static-dialog", "static-dialog≡≡l", "Strawberry")
        assertNamedByHead(root, "bound-dialog",  "bound-dialog≡≡l",  "Banana")
      }
    }

    it("must use ids which stay unique in a repeat and in an XBL component") {
      withRenderedRoot { root =>
        assertNamedByHead(root, "repeated-dialog⊙1", "repeated-dialog≡≡l⊙1", "Apple")
        assertNamedByHead(root, "repeated-dialog⊙2", "repeated-dialog≡≡l⊙2", "Cherry")
        assertNamedByHead(root, "component≡dialog",  "component≡dialog≡≡l",  "Inner")

        val allIds = root.descendantElementIterator(includeSelf = true).flatMap(e => Option(e.attributeValue("id"))).toList
        assert(allIds.distinct == allIds)
      }
    }

    it("must keep the link when the label is empty, so that a later value names the dialog") {
      withRenderedRoot { root =>
        assertNamedByHead(root, "empty-dialog", "empty-dialog≡≡l", "")
      }
    }

    it("must not add `aria-labelledby` when the dialog has no label") {
      withRenderedRoot { root =>
        val (dialog, head) = dialogAndHead(root, "no-label-dialog")
        assert(dialog.attributeValue("aria-labelledby") == null)
        assert(head.attributeValue("id") == null)
      }
    }

    it("must keep a name given by the author") {
      withRenderedRoot { root =>
        val (dialog, head) = dialogAndHead(root, "named-dialog")
        assert(dialog.attributeValue("aria-label") == "Name given by the author")
        assert(dialog.attributeValue("aria-labelledby") == null)
        assert(head.getStringValue.trim == "Title")
      }
    }
  }
}
