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

import org.orbeon.oxf.externalcontext.{ExternalContext, TestExternalContext}
import org.orbeon.oxf.processor.ProcessorUtils
import org.orbeon.oxf.test.{DocumentTestBase, PipelineSupport, ResourceManagerSupport}
import org.orbeon.oxf.util.CoreCrossPlatformSupport
import org.orbeon.oxf.xforms.action.XFormsAPI.setvalue
import org.orbeon.oxf.xforms.model.XFormsInstance
import org.orbeon.oxf.xml.dom.Converter.*
import org.orbeon.saxon.om
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike


class XFormsInspectorTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike {

  private def inspectorForm =
    <xh:html
      xmlns:xh="http://www.w3.org/1999/xhtml"
      xmlns:xf="http://www.w3.org/2002/xforms"
      xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
      xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
      <xh:head>
        <xf:model id="model-1" xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary">
          <xf:instance id="instance-1"><a/></xf:instance>
          <xf:instance id="instance-2"><b/></xf:instance>
        </xf:model>
        <xf:model id="model-2">
          <xf:instance id="instance-3"><c/></xf:instance>
        </xf:model>
      </xh:head>
      <xh:body>
        <fr:xforms-inspector id="orbeon-inspector"/>
      </xh:body>
    </xh:html>.toDocument

  private def exerciseInspector(): Unit = {
    val inspectorInstance =
      document.findObjectByEffectiveId("orbeon-inspector≡inspector-instance")
        .getOrElse(fail("inspector-instance not found"))
        .asInstanceOf[XFormsInstance]

    assert((inspectorInstance.rootElement / "layout").stringValue == "closed")
    assert((inspectorInstance.rootElement / "current-model").stringValue == "|model-1|")
    assert((inspectorInstance.rootElement / "current-instance").stringValue == "|instance-1|")

    // Toggle inspector open (`DOMActivate` -> `xxf:set-session-attribute(..., false())`)
    withAction {
      dispatch(name = "DOMActivate", effectiveId = "orbeon-inspector≡inspector-toggle-trigger")
    }
    assert((inspectorInstance.rootElement / "layout").stringValue == "open")

    // Switch model (`xforms-value-changed` -> `xxf:set-session-attribute(..., false())` + clears `current-instance` -> recalculated to `|instance-3|`)
    withAction {
      setvalue(inspectorInstance.rootElement / "current-model", "|model-2|")
    }
    assert((inspectorInstance.rootElement / "current-model").stringValue == "|model-2|")
    assert((inspectorInstance.rootElement / "current-instance").stringValue == "|instance-3|")

    // Switch back to `model-1` and change instance (`xforms-value-changed` -> `xxf:set-session-attribute(..., false())`)
    withAction {
      setvalue(inspectorInstance.rootElement / "current-model", "|model-1|")
    }
    assert((inspectorInstance.rootElement / "current-model").stringValue == "|model-1|")
    assert((inspectorInstance.rootElement / "current-instance").stringValue == "|instance-1|")

    withAction {
      setvalue(inspectorInstance.rootElement / "current-instance", "|instance-2|")
    }
    assert((inspectorInstance.rootElement / "current-instance").stringValue == "|instance-2|")
  }

  describe("`fr:xforms-inspector`") {

    it("must work within a view with restricted functions, and find the external input instance") {

      val restrictedForm =
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          <xh:head>
            <xf:model id="model-1" xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary">
              <xf:instance id="instance-1"><a/></xf:instance>
              <xf:instance id="instance-2"><b/></xf:instance>
            </xf:model>
            <xf:model id="model-2">
              <xf:instance id="instance-3"><c/></xf:instance>
              <xf:instance id="fr-xforms-inspector-input"><input/></xf:instance>
            </xf:model>
          </xh:head>
          <xh:body>
            <xf:group xxf:functions="restricted">
              <fr:xforms-inspector id="orbeon-inspector"/>
            </xf:group>
          </xh:body>
        </xh:html>.toDocument

      withTestExternalContext { _ =>
        withActionAndDoc(setupDocument(restrictedForm)) {
          exerciseInspector()

          val inspectorInstance =
            document.findObjectByEffectiveId("orbeon-inspector≡inspector-instance").get.asInstanceOf[XFormsInstance]
          val externalInput =
            document.findObjectByEffectiveId("fr-xforms-inspector-input").get.asInstanceOf[XFormsInstance]

          withAction {
            setvalue(inspectorInstance.rootElement / "input", "foo")
          }
          assert(externalInput.rootElement.stringValue == "foo")
        }
      }
    }

    it("must not force session creation when updating layout, model, or instance") {

      var getSessionCreateTrueCalled = false

      PipelineSupport.withPipelineContextAndTestExternalContext() { (pipelineContext, _) =>
        val statelessExternalContext =
          new TestExternalContext(
            pipelineContext,
            ProcessorUtils.createDocumentFromURL(PipelineSupport.DefaultRequestUrl, null)
          ) {
            override def getSession(create: Boolean): ExternalContext.Session =
              if (create) {
                getSessionCreateTrueCalled = true
                throw new IllegalStateException("Session creation is disabled for Form Runner service calls")
              } else {
                null
              }
          }

        CoreCrossPlatformSupport.withExternalContext(statelessExternalContext) {
          withActionAndDoc(setupDocument(inspectorForm)) {
            exerciseInspector()
            assert(! getSessionCreateTrueCalled)
          }
        }
      }
    }

    it("must still persist layout, model, and instance when a session already exists") {
      PipelineSupport.withPipelineContextAndTestExternalContext() { (_, ec) =>
        val session = ec.getSession(create = true)
        def sessionAttrString(name: String): Option[String] =
          session.getAttribute(name).collect { case item: om.Item => item.getStringValue }

        withActionAndDoc(setupDocument(inspectorForm)) {
          exerciseInspector()
          assert(sessionAttrString("fr-orbeon-form-runner-inspector-layout").contains("open"))
          assert(sessionAttrString("fr-orbeon-form-runner-inspector-current-model").contains("|model-1|"))
          assert(sessionAttrString("fr-orbeon-form-runner-inspector-current-instance").contains("|instance-2|"))
        }
      }
    }
  }
}
