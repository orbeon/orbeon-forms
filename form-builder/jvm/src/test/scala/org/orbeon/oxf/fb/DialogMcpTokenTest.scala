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

import cats.data.NonEmptyList
import org.orbeon.oxf.fr.FormRunnerMcpToken
import org.orbeon.oxf.fr.permission.Operation
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.properties.{CombinedPropertyStore, PropertyLoader, PropertySet, SimplePropertyStore}
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.control.XFormsComponentControl
import org.orbeon.oxf.xforms.control.controls.{XFormsSelect1Control, XXFormsDialogControl}
import org.orbeon.oxf.xforms.event.{ClientEvents, EventCollector}
import org.orbeon.oxf.xforms.event.events.{DOMActivateEvent, XXFormsDialogCloseEvent}
import org.orbeon.oxf.xml.XMLConstants.{XS_INTEGER_QNAME, XS_STRING_QNAME}
import org.orbeon.scaxon.NodeConversions
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike


class DialogMcpTokenTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike {

  describe("Form Builder MCP token dialog (`#8252`)") {

    it("must clear its generated token and selection state on close without errors, and re-initialize cleanly on reopen") {
      withTestExternalContext { implicit ec =>
        val testPassword  = "ForTestsOnly!7X2v9xK2uGocMAjmUAkr"
        val combinedStore =
          CombinedPropertyStore.combine(
            NonEmptyList.of(
              Some(PropertyLoader.getPropertyStore(None)),
              Some(
                SimplePropertyStore(
                  PropertySet.forTests(
                    Seq(
                      PropertyParams(Map.empty, "oxf.fb.mcp.token.password", XS_STRING_QNAME,  testPassword),
                      PropertyParams(Map.empty, "oxf.fr.mcp.token.password", XS_STRING_QNAME,  testPassword),
                      PropertyParams(Map.empty, "oxf.fr.mcp.token.validity", XS_INTEGER_QNAME, "10080")
                    )
                  ),
                  Map.empty
                )
              )
            )
          ).get
        ec.getRequest.getAttributesMap.put(PropertyLoader.RequestPropertiesAttributeName, combinedStore)

        val hostDoc =
          NodeConversions.elemToOrbeonDom(
            <xh:html
              xmlns:xh="http://www.w3.org/1999/xhtml"
              xmlns:xf="http://www.w3.org/2002/xforms"
              xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
              xmlns:fb="http://orbeon.org/oxf/xml/form-builder">
              <xh:head>
                <xf:model
                  id="fr-form-model"
                  xxf:expose-xpath-types="true"
                  xxf:show-recoverable-errors="10"
                  xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary">
                  <xf:instance id="fr-language-instance"><language>en</language></xf:instance>
                  <xf:instance
                    id="fr-fr-resources"
                    src="oxf:/apps/fr/i18n/resources.xml"
                    xxf:readonly="true"
                    xxf:cache="true"
                    xxf:xinclude="true"/>
                </xf:model>
              </xh:head>
              <xh:body>
                <fb:dialog-mcp-token id="dialog-mcp-token"/>
              </xh:body>
            </xh:html>
          )

        val doc = setupDocument(hostDoc)
        withActionAndDoc(doc) {
          def dialogComponent: XFormsComponentControl =
            resolveObject[XFormsComponentControl]("dialog-mcp-token").get

          def localRoot =
            dialogComponent.nestedContainerOpt.get.models.head.findInstance("local").get.rootElement

          def dialogControl: XXFormsDialogControl =
            ControlsIterator(dialogComponent, includeSelf = false)
              .collectFirst { case d: XXFormsDialogControl => d }
              .get

          // 0. Initial closed state is empty
          assert(! dialogControl.isDialogVisible)
          assert((localRoot / "selected-operations").stringValue == "")
          assert((localRoot / "token").stringValue == "")

          // 1. Open dialog -> defaults to read-only token
          doc.withOutermostActionHandler {
            dispatch(name = "fb-show-dialog", effectiveId = "dialog-mcp-token")
          }
          assert(doc.getServerErrors.isEmpty)
          assert(dialogControl.isDialogVisible)
          assert((localRoot / "selected-operations").stringValue == "read")

          val readOnlyBearer = (localRoot / "token").stringValue
          assert(readOnlyBearer.startsWith("Bearer "))
          val readOnlyOps =
            FormRunnerMcpToken
              .decryptTokenPayloadCheckExpiration((), readOnlyBearer.stripPrefix("Bearer "))
              .get
              ._1
              .toSet
          assert(readOnlyOps == Set(Operation.Read))

          // 2. Switch operations dropdown to Read/Write (`read update`) -> mints read-write token
          val opsSelect1 =
            ControlsIterator(dialogComponent, includeSelf = false)
              .collectFirst { case s: XFormsSelect1Control => s }
              .get
          val rwItem =
            opsSelect1
              .getItemset(EventCollector.Throw)
              .allItemsWithValueIterator(reverse = false)
              .find(_._2 == Left("read update"))
              .get
              ._1
          setControlValueWithEventSearchNested(opsSelect1.effectiveId, rwItem.externalValue(opsSelect1.mustEncodeValues))
          assert((localRoot / "selected-operations").stringValue == "read update")

          val readWriteBearer = (localRoot / "token").stringValue
          assert(readWriteBearer.startsWith("Bearer ") && readWriteBearer != readOnlyBearer)
          val readWriteOps =
            FormRunnerMcpToken
              .decryptTokenPayloadCheckExpiration((), readWriteBearer.stripPrefix("Bearer "))
              .get
              ._1
              .toSet
          assert(readWriteOps == Set(Operation.Read, Operation.Update))

          // 3. Activate Close button -> must not record `Unable to set value on disallowed node`, and must clear both leaf nodes
          val closeButton =
            ControlsIterator(dialogComponent, includeSelf = false)
              .find(_.staticControl.staticId == "close-button")
              .get
          val serverErrorsOnClose = {
            doc.withExternalEvents(ec.getResponse, None) {
              ClientEvents.processEvent(doc, new DOMActivateEvent(closeButton))
            }
            val errors = doc.getServerErrors
            doc.afterUpdateResponse()
            errors
          }
          assert(serverErrorsOnClose.isEmpty)
          assert(! dialogControl.isDialogVisible)
          assert((localRoot / "selected-operations").stringValue == "")
          assert((localRoot / "token").stringValue == "")

          // 4. Reopen dialog -> resets to `read` and mints a fresh read-only token
          doc.withOutermostActionHandler {
            dispatch(name = "fb-show-dialog", effectiveId = "dialog-mcp-token")
          }
          assert(doc.getServerErrors.isEmpty)
          assert(dialogControl.isDialogVisible)
          assert((localRoot / "selected-operations").stringValue == "read")
          val reopenedBearer = (localRoot / "token").stringValue
          assert(reopenedBearer.startsWith("Bearer "))
          val reopenedOps =
            FormRunnerMcpToken
              .decryptTokenPayloadCheckExpiration((), reopenedBearer.stripPrefix("Bearer "))
              .get
              ._1
              .toSet
          assert(reopenedOps == Set(Operation.Read))

          // 5. Close dialog directly via `xxforms-dialog-close` (`×` / Escape) -> also clears cleanly without errors
          val serverErrorsOnDirectClose = {
            doc.withExternalEvents(ec.getResponse, None) {
              ClientEvents.processEvent(doc, new XXFormsDialogCloseEvent(dialogControl))
            }
            val errors = doc.getServerErrors
            doc.afterUpdateResponse()
            errors
          }
          assert(serverErrorsOnDirectClose.isEmpty)
          assert(! dialogControl.isDialogVisible)
          assert((localRoot / "selected-operations").stringValue == "")
          assert((localRoot / "token").stringValue == "")
        }
      }
    }
  }
}
