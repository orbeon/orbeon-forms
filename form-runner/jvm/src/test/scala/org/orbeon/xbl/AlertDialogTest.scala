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

import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, XFormsSupport}
import org.orbeon.oxf.xforms.control.XFormsComponentControl
import org.orbeon.oxf.xforms.control.controls.XXFormsDialogControl
import org.orbeon.oxf.xforms.event.{Dispatch, EventCollector}
import org.orbeon.oxf.xforms.event.events.XXFormsDialogCloseEvent
import org.orbeon.oxf.xml.dom.Converter.*
import org.scalatest.funspec.AnyFunSpecLike


class AlertDialogTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with XFormsSupport {

  describe("fr:alert-dialog") {

    it("must reopen after being closed via xxforms-dialog-close (e.g. Escape) and handle queued dialogs") {

      val xhtml =
        <xh:html
          xml:lang="en"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model>
              <xf:instance id="fr-form-instance">
                <form/>
              </xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <fr:alert-dialog id="confirm-dialog" close="true">
              <fr:label>Confirm</fr:label>
              <fr:negative-choice>
                <fr:label>No</fr:label>
              </fr:negative-choice>
              <fr:positive-choice>
                <fr:label>Yes</fr:label>
              </fr:positive-choice>
            </fr:alert-dialog>
          </xh:body>
        </xh:html>.toDocument

      withTestExternalContext { _ =>
        withXFormsDocument(xhtml) { doc =>

          val alertComponent =
            doc.resolveObjectByIdInScope("#document", "confirm-dialog", None).get.asInstanceOf[XFormsComponentControl]

          val innerDialog =
            alertComponent.nestedContainerOpt.get
              .resolveObjectByIdInScope(alertComponent.innerRootControl.effectiveId, "dialog", None).get
              .asInstanceOf[XXFormsDialogControl]

          def closeViaClientEscape(): Unit =
            Dispatch.dispatchEvent(new XXFormsDialogCloseEvent(innerDialog), EventCollector.Throw)

          assert(! innerDialog.isDialogVisible)

          // 1. Open dialog via `fr-show`
          dispatch(name = "fr-show", effectiveId = "confirm-dialog", properties = Map("message" -> Some("First")))
          assert(innerDialog.isDialogVisible)

          // 2. Close inner dialog via `xxforms-dialog-close` (simulates Escape)
          closeViaClientEscape()
          assert(! innerDialog.isDialogVisible)

          // 3. Reopen via `fr-show`: must become visible again
          dispatch(name = "fr-show", effectiveId = "confirm-dialog", properties = Map("message" -> Some("Second")))
          assert(innerDialog.isDialogVisible)

          // 4. Close via `fr-hide` (normal button path) and reopen again
          dispatch(name = "fr-hide", effectiveId = "confirm-dialog")
          assert(! innerDialog.isDialogVisible)

          // 5. Queue two dialogs, close the first via `xxforms-dialog-close`: second must remain visible
          dispatch(name = "fr-show", effectiveId = "confirm-dialog", properties = Map("message" -> Some("Queued 1")))
          dispatch(name = "fr-show", effectiveId = "confirm-dialog", properties = Map("message" -> Some("Queued 2")))
          assert(innerDialog.isDialogVisible)

          closeViaClientEscape()
          assert(innerDialog.isDialogVisible)

          closeViaClientEscape()
          assert(! innerDialog.isDialogVisible)

          // 6. Can still reopen after draining queued dialogs via Escape
          dispatch(name = "fr-show", effectiveId = "confirm-dialog", properties = Map("message" -> Some("After queue")))
          assert(innerDialog.isDialogVisible)
        }
      }
    }
  }
}
