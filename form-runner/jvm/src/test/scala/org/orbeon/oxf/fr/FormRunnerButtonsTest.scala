package org.orbeon.oxf.fr

import org.orbeon.connection.StreamedContent
import org.orbeon.dom.QName
import org.orbeon.io.CharsetNames
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.externalcontext.ExternalContext
import org.orbeon.oxf.fr.XMLNames.{FR, FRPrefix}
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.XFormsContainingDocument
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.control.{XFormsComponentControl, XFormsControl, XFormsSingleNodeControl, XFormsValueControl}
import org.orbeon.oxf.xforms.control.controls.XFormsSwitchControl
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xbl.Wizard
import org.orbeon.xforms.XFormsNames
import org.scalatest.funspec.AnyFunSpecLike


class FormRunnerButtonsTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with FormRunnerSupport
     with AnyFunSpecLike {

  describe("Form Runner buttons") {

    describe("#6542: `oxf.fr.detail.button.$button.visible` doesn't support `fr:control-string-value()`") {

      val (processorService, docOpt, _) =
        runFormRunner("issue", "6542", "new")

      // Before fix for #6544, this throws as the document initialization fails
      val doc = docOpt.get

      val ButtonComponentQNames = Set(
        QName("ladda-button", FRPrefix, FR),
        QName("trigger",      FRPrefix, FR),
      )

      def findButtonControl(name: String): Option[XFormsSingleNodeControl] =
        ControlsIterator(doc.controls.getCurrentControlTree)
          .collectFirst {
            case control: XFormsSingleNodeControl
              if ButtonComponentQNames(control.staticControl.qName) &&
                control.extensionAttributeValue(XFormsNames.CLASS_QNAME).exists(_.splitTo[List]().contains(s"fr-$name-button")) =>
              control
          }

      it("show/hide, disable/enable the `save-final` button depending on a control value") {
        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService, doc) {
            assert(findButtonControl("save-final").isEmpty)
            setControlValueWithEventSearchNested("section-1-section≡grid-1-grid≡my-field-control", "show-enabled")
            assert(findButtonControl("save-final").nonEmpty)
            assert(findButtonControl("save-final").exists(! _.isReadonly))
            setControlValueWithEventSearchNested("section-1-section≡grid-1-grid≡my-field-control", "show-disabled")
            assert(findButtonControl("save-final").nonEmpty)
            assert(findButtonControl("save-final").exists(_.isReadonly))
            setControlValueWithEventSearchNested("section-1-section≡grid-1-grid≡my-field-control", "show-enabled")
            assert(findButtonControl("save-final").nonEmpty)
            assert(findButtonControl("save-final").exists(! _.isReadonly))
            setControlValueWithEventSearchNested("section-1-section≡grid-1-grid≡my-field-control", "")
            assert(findButtonControl("save-final").isEmpty)
          }
        }
      }
    }

    describe("#2238: form-level Detail Page buttons in `fr-form-metadata`") {

      val ButtonComponentQNames = Set(
        QName("ladda-button", FRPrefix, FR),
        QName("trigger",      FRPrefix, FR),
      )

      def findButtonControl(doc: org.orbeon.oxf.xforms.XFormsContainingDocument, name: String): Option[XFormsSingleNodeControl] =
        ControlsIterator(doc.controls.getCurrentControlTree)
          .collectFirst {
            case control: XFormsSingleNodeControl
              if ButtonComponentQNames(control.staticControl.qName) &&
                control.extensionAttributeValue(XFormsNames.CLASS_QNAME).exists(_.splitTo[List]().contains(s"fr-$name-button")) =>
              control
          }

      it("must honor overridden edit/inner bars, button labels, XPath visible/enabled formulas, loading indicators, and processes from metadata") {
        val (processorService, docOpt, _) = runFormRunner("issue", "2238", "new")
        val doc = docOpt.get

        withTestExternalContext { implicit ec =>
          withFormRunnerDocument(processorService, doc) {
            // 1. Overridden edit bar (`clear save-final approve`) + inner bar (`validate`), omitting default `summary` / `review`
            assert(findButtonControl(doc, "clear").isDefined)
            assert(findButtonControl(doc, "save-final").isDefined)
            assert(findButtonControl(doc, "validate").isDefined)
            assert(findButtonControl(doc, "review").isEmpty)

            // 2. `save-final` loading-indicator="" overrides property default `inline`, so it renders as `fr:trigger` instead of `fr:ladda-button`
            assert(findButtonControl(doc, "save-final").get.staticControl.qName.localName == "trigger")

            // 3. `approve` and `escalate` (whose `$amount gt 1000` references an initially-blank `xf:decimal` control)
            //    are initially hidden without breaking the rest of the button bar
            assert(findButtonControl(doc, "approve").isEmpty)
            assert(findButtonControl(doc, "escalate").isEmpty)

            // 4. Typed `xf:decimal` control (`amount`) transitions `escalate` from hidden -> disabled -> enabled -> hidden on invalid input
            val amountCtrl = resolveObject[org.orbeon.oxf.xforms.control.XFormsValueControl]("amount-control").get
            setControlValueWithEventSearchNested(amountCtrl.effectiveId, "2500")
            assert(findButtonControl(doc, "escalate").exists(_.isReadonly))
            setControlValueWithEventSearchNested(amountCtrl.effectiveId, "6000")
            assert(findButtonControl(doc, "escalate").exists(! _.isReadonly))
            setControlValueWithEventSearchNested(amountCtrl.effectiveId, "not-a-decimal")
            assert(findButtonControl(doc, "escalate").isEmpty)
            assert(findButtonControl(doc, "clear").isDefined)
            assert(findButtonControl(doc, "save-final").isDefined)

            // 5. Setting `my-field` to `locked` makes `approve` visible (`$my-field = ('ready', 'locked')`) but disabled (`$my-field = 'ready'`)
            val myFieldCtrl = resolveObject[org.orbeon.oxf.xforms.control.XFormsValueControl]("my-field-control").get
            setControlValueWithEventSearchNested(myFieldCtrl.effectiveId, "locked")
            val lockedApprove = findButtonControl(doc, "approve")
            assert(lockedApprove.isDefined)
            assert(lockedApprove.get.isReadonly)
            assert(lockedApprove.get.getLabel(org.orbeon.oxf.xforms.event.EventCollector.Throw).exists(_.contains("Approve Claim")))
            assert(lockedApprove.get.extensionAttributeValue(XFormsNames.CLASS_QNAME).exists(_.contains("xforms-trigger-appearance-modal")))

            // 5. Setting `my-field` to `ready` enables `approve`, and activating it runs the metadata process
            setControlValueWithEventSearchNested(myFieldCtrl.effectiveId, "ready")
            val readyApprove = findButtonControl(doc, "approve")
            assert(readyApprove.exists(! _.isReadonly))

            val innerTrigger =
              ControlsIterator(readyApprove.get, includeSelf = false)
                .collectFirst { case c: org.orbeon.oxf.xforms.control.XFormsControl if c.staticControl.localName == "trigger" => c }
                .getOrElse(readyApprove.get)
            activateControlWithEvent(innerTrigger.effectiveId)

            val resultCtrl = resolveObject[org.orbeon.oxf.xforms.control.XFormsValueControl]("action-result-control").get
            assert(resultCtrl.getValue(org.orbeon.oxf.xforms.event.EventCollector.Throw) == "approved")
          }
        }
      }

      it("must honor overridden view bar from metadata") {
        val (processorService, docOpt, _) = runFormRunner("issue", "2238", "view")
        val doc = docOpt.get

        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService, doc) {
            // `view` bar is overridden to `edit` only (omitting `pdf`)
            assert(findButtonControl(doc, "pdf").isEmpty)
          }
        }
      }
    }

    describe("Form Builder `test` mode buttons and process safety gate") {

      val ButtonComponentQNames = Set(
        QName("ladda-button", FRPrefix, FR),
        QName("trigger",      FRPrefix, FR),
      )

      def findButtonControl(doc: XFormsContainingDocument, name: String): Option[XFormsSingleNodeControl] =
        ControlsIterator(doc.controls.getCurrentControlTree)
          .collectFirst {
            case control: XFormsSingleNodeControl
              if ButtonComponentQNames(control.staticControl.qName) &&
                control.extensionAttributeValue(XFormsNames.CLASS_QNAME).exists(_.splitTo[List]().contains(s"fr-$name-button")) =>
              control
          }

      def findProcessButtonWrapper(doc: XFormsContainingDocument, name: String): Option[XFormsComponentControl] =
        ControlsIterator(doc.controls.getCurrentControlTree)
          .collectFirst {
            case control: XFormsComponentControl
              if control.staticControl.qName == QName("process-button", FRPrefix, FR) &&
                ControlsIterator(control, includeSelf = false).exists {
                  case c: XFormsSingleNodeControl =>
                    c.extensionAttributeValue(XFormsNames.CLASS_QNAME).exists(_.splitTo[List]().contains(s"fr-$name-button"))
                  case _ => false
                } =>
              control
          }

      def activateButton(buttonCtrl: XFormsSingleNodeControl)(implicit ec: ExternalContext): Unit = {
        val innerTrigger =
          ControlsIterator(buttonCtrl, includeSelf = false)
            .collectFirst { case c: XFormsControl if c.staticControl.localName == "trigger" => c }
            .getOrElse(buttonCtrl)
        activateControlWithEvent(innerTrigger.effectiveId)
      }

      def testWizardFormXml(includeMetadataButtons: Boolean): String = {
        val metadataButtonsAndProcesses =
          if (includeMetadataButtons)
            """<detail-buttons>
              |    <bar name="edit">summary clear wizard-prev wizard-next fill-sample unsafe-hook save-final review</bar>
              |    <bar name="inner">collapse-all</bar>
              |</detail-buttons>
              |<processes>
              |    <process name="fill-sample">xf:setvalue(ref = "//field-1", value = "'Sample'")</process>
              |    <process name="unsafe-hook">send(uri = "http://example.org/hook")</process>
              |    <process name="wizard-next">save-progress then wizard-next</process>
              |</processes>
              |<resources>
              |    <resource xml:lang="*">
              |        <buttons>
              |            <button name="fill-sample" html="false">Fill Sample</button>
              |            <button name="unsafe-hook" html="false">Unsafe Hook</button>
              |        </buttons>
              |    </resource>
              |</resources>""".stripMargin
          else
            ""

        s"""<?xml version="1.0" encoding="UTF-8"?>
           |<xh:html
           |    xmlns:xh="http://www.w3.org/1999/xhtml"
           |    xmlns:xf="http://www.w3.org/2002/xforms"
           |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
           |    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
           |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
           |    <xh:head>
           |        <xh:title>Test Mode Buttons</xh:title>
           |        <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
           |            <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
           |                <form>
           |                    <section-1>
           |                        <grid-1>
           |                            <field-1/>
           |                        </grid-1>
           |                    </section-1>
           |                    <section-2>
           |                        <grid-2>
           |                            <field-2/>
           |                        </grid-2>
           |                    </section-2>
           |                </form>
           |            </xf:instance>
           |            <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
           |                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
           |                    <xf:bind id="grid-1-bind" name="grid-1" ref="grid-1">
           |                        <xf:bind id="field-1-bind" name="field-1" ref="field-1" required="true()"/>
           |                    </xf:bind>
           |                </xf:bind>
           |                <xf:bind id="section-2-bind" name="section-2" ref="section-2">
           |                    <xf:bind id="grid-2-bind" name="grid-2" ref="grid-2">
           |                        <xf:bind id="field-2-bind" name="field-2" ref="field-2"/>
           |                    </xf:bind>
           |                </xf:bind>
           |            </xf:bind>
           |            <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
           |                <metadata>
           |                    <application-name>acme</application-name>
           |                    <form-name>test-buttons</form-name>
           |                    <title xml:lang="en">Test Mode Buttons</title>
           |                    <wizard>true</wizard>
           |                    $metadataButtonsAndProcesses
           |                </metadata>
           |            </xf:instance>
           |            <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all"><attachments/></xf:instance>
           |            <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
           |                <resources>
           |                    <resource xml:lang="en">
           |                        <field-1><label>Field 1</label><hint/></field-1>
           |                        <field-2><label>Field 2</label><hint/></field-2>
           |                        <section-1><label>Section 1</label></section-1>
           |                        <section-2><label>Section 2</label></section-2>
           |                    </resource>
           |                </resources>
           |            </xf:instance>
           |        </xf:model>
           |    </xh:head>
           |    <xh:body>
           |        <fr:view>
           |            <fr:body>
           |                <fr:section id="section-1-section" bind="section-1-bind">
           |                    <xf:label ref="$$form-resources/section-1/label"/>
           |                    <fr:grid id="grid-1-grid" bind="grid-1-bind">
           |                        <fr:c y="1" x="1" w="12">
           |                            <xf:input id="field-1-control" bind="field-1-bind">
           |                                <xf:label ref="$$form-resources/field-1/label"/>
           |                                <xf:hint ref="$$form-resources/field-1/hint"/>
           |                            </xf:input>
           |                        </fr:c>
           |                    </fr:grid>
           |                </fr:section>
           |                <fr:section id="section-2-section" bind="section-2-bind">
           |                    <xf:label ref="$$form-resources/section-2/label"/>
           |                    <fr:grid id="grid-2-grid" bind="grid-2-bind">
           |                        <fr:c y="1" x="1" w="12">
           |                            <xf:input id="field-2-control" bind="field-2-bind">
           |                                <xf:label ref="$$form-resources/field-2/label"/>
           |                                <xf:hint ref="$$form-resources/field-2/hint"/>
           |                            </xf:input>
           |                        </fr:c>
           |                    </fr:grid>
           |                </fr:section>
           |            </fr:body>
           |        </fr:view>
           |    </xh:body>
           |</xh:html>""".stripMargin
      }

      it("must render metadata-configured buttons in `test` mode, run safe actions, block unsafe actions with an info toast, fall back on overridden wizard navigation, and handle `fr-test-validate`") {
        val formBytes = testWizardFormXml(includeMetadataButtons = true).getBytes(CharsetNames.Utf8)
        val (processorService, docOpt, _) =
          runFormRunner(
            app     = "acme",
            form    = "test-buttons",
            mode    = "test",
            content = Some(StreamedContent.fromBytes(formBytes, Some("application/xml")))
          )
        val doc = docOpt.get

        withTestExternalContext { implicit ec =>
          withFormRunnerDocument(processorService, doc) {
            // 1. All configured edit + inner buttons render (including `summary`, which depends on `fr:can-list()`)
            for (btn <- List("summary", "clear", "wizard-prev", "wizard-next", "fill-sample", "unsafe-hook", "save-final", "review", "collapse-all"))
              assert(findButtonControl(doc, btn).isDefined, s"expected `$btn` button to be rendered in test mode")

            // `save-final` uses `fr:trigger` (loading indicator suppressed in online `test` mode)
            assert(findButtonControl(doc, "save-final").get.staticControl.qName.localName == "trigger")

            // Last button (`review`) gets `xxforms-primary` (not `xxforms-inverse`)
            val reviewWrapperClasses =
              findProcessButtonWrapper(doc, "review")
                .flatMap(_.extensionAttributeValue(XFormsNames.CLASS_QNAME))
                .getOrElse("")
            assert(reviewWrapperClasses.contains("xforms-trigger-appearance-xxforms-primary"))
            assert(! reviewWrapperClasses.contains("xforms-trigger-appearance-xxforms-inverse"))

            // 2. Dispatching `fr-test-validate` while required `field-1` is empty opens `fr-validation-dialog`
            dispatch(name = "fr-test-validate", effectiveId = "fr-form-model")
            val validationDialog = resolveObject[XFormsControl]("fr-validation-dialog").get
            assert(validationDialog.isRelevant)
            XFormsAPI.hide("fr-validation-dialog")

            // 3. Activating unsafe buttons (`save-final`, `unsafe-hook`, `summary`) is suppressed and displays `fr-message-info`
            for (unsafeBtn <- List("save-final", "unsafe-hook", "summary")) {
              activateButton(findButtonControl(doc, unsafeBtn).get)
              assert(doc.getNonJavaScriptLoadsToRun.isEmpty)
              assert((FormRunner.persistenceInstance.rootElement / "message").stringValue == "This button's action does not run in Test mode.")
              val messagesSwitch =
                ControlsIterator(doc.controls.getCurrentControlTree)
                  .collectFirst {
                    case s: XFormsSwitchControl if s.extensionAttributeValue(XFormsNames.CLASS_QNAME).exists(_.contains("fr-messages")) => s
                  }
              assert(messagesSwitch.exists(_.selectedCaseIfRelevantOpt.exists(_.getId == "fr-message-info")))
            }

            // 4. Activating safe custom button `fill-sample` runs its `xf:setvalue` process
            activateButton(findButtonControl(doc, "fill-sample").get)
            val field1Ctrl = resolveObject[XFormsValueControl]("field-1-control").get
            assert(field1Ctrl.getValue(EventCollector.Throw) == "Sample")

            // 5. Overridden `wizard-next` (`save-progress then wizard-next`) falls back to built-in `wizard-next` so Section 2 becomes active
            assert(Wizard.isWizardFirstPage && ! Wizard.isWizardLastPage)
            activateButton(findButtonControl(doc, "wizard-next").get)
            assert(! Wizard.isWizardFirstPage && Wizard.isWizardLastPage)
          }
        }
      }

      it("must render property-configured buttons (Configuration editor) in `test` mode and block overridden standard buttons that invoke unsafe actions") {
        DynamicTestPropertyProvider.withOverrides(
          "oxf.fr.detail.buttons.acme.test-buttons"       -> ("string", "summary clear email save-final"),
          "oxf.fr.detail.process.clear.acme.test-buttons" -> ("string", """send(uri = "http://example.org/audit") then reset-form-data""")
        ) {
          val formBytes = testWizardFormXml(includeMetadataButtons = false).getBytes(CharsetNames.Utf8)
          val (processorService, docOpt, _) =
            runFormRunner(
              app     = "acme",
              form    = "test-buttons",
              mode    = "test",
              content = Some(StreamedContent.fromBytes(formBytes, Some("application/xml")))
            )
          val doc = docOpt.get

          withTestExternalContext { implicit ec =>
            withFormRunnerDocument(processorService, doc) {
              for (btn <- List("summary", "clear", "email", "save-final"))
                assert(findButtonControl(doc, btn).isDefined, s"expected property-configured `$btn` to render in test mode")
              assert(findButtonControl(doc, "review").isEmpty)

              val saveWrapperClasses =
                findProcessButtonWrapper(doc, "save-final")
                  .flatMap(_.extensionAttributeValue(XFormsNames.CLASS_QNAME))
                  .getOrElse("")
              assert(saveWrapperClasses.contains("xforms-trigger-appearance-xxforms-primary"))

              // Populate `field-1`, then click `clear` (overridden with `send(...) then reset-form-data`): must be blocked!
              val field1Ctrl = resolveObject[XFormsValueControl]("field-1-control").get
              setControlValueWithEventSearchNested(field1Ctrl.effectiveId, "Keep Me")

              activateButton(findButtonControl(doc, "clear").get)
              assert(field1Ctrl.getValue(EventCollector.Throw) == "Keep Me")
              assert((FormRunner.persistenceInstance.rootElement / "message").stringValue == "This button's action does not run in Test mode.")
            }
          }
        }
      }
    }

    describe("`orbeon-features/controls` `review` button enabled state") {

      val ButtonComponentQNames = Set(
        QName("ladda-button", FRPrefix, FR),
        QName("trigger",      FRPrefix, FR),
      )

      def findButtonControl(doc: XFormsContainingDocument, name: String): Option[XFormsSingleNodeControl] =
        ControlsIterator(doc.controls.getCurrentControlTree)
          .collectFirst {
            case control: XFormsSingleNodeControl
              if ButtonComponentQNames(control.staticControl.qName) &&
                control.extensionAttributeValue(XFormsNames.CLASS_QNAME).exists(_.splitTo[List]().contains(s"fr-$name-button")) =>
              control
          }

      def activateButton(buttonCtrl: XFormsSingleNodeControl)(implicit ec: ExternalContext): Unit = {
        val innerTrigger =
          ControlsIterator(buttonCtrl, includeSelf = false)
            .collectFirst { case c: XFormsControl if c.staticControl.localName == "trigger" => c }
            .getOrElse(buttonCtrl)
        activateControlWithEvent(innerTrigger.effectiveId)
      }

      val controlsWizardFormXml =
        """<?xml version="1.0" encoding="UTF-8"?>
          |<xh:html
          |    xmlns:xh="http://www.w3.org/1999/xhtml"
          |    xmlns:xf="http://www.w3.org/2002/xforms"
          |    xmlns:xs="http://www.w3.org/2001/XMLSchema"
          |    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          |    xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          |    <xh:head>
          |        <xh:title>All Form Controls</xh:title>
          |        <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
          |            <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
          |                <form>
          |                    <section-1>
          |                        <grid-1>
          |                            <field-1>valid</field-1>
          |                        </grid-1>
          |                    </section-1>
          |                    <section-2>
          |                        <grid-2>
          |                            <field-2>42</field-2>
          |                        </grid-2>
          |                    </section-2>
          |                </form>
          |            </xf:instance>
          |            <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
          |                <xf:bind id="section-1-bind" name="section-1" ref="section-1">
          |                    <xf:bind id="grid-1-bind" name="grid-1" ref="grid-1">
          |                        <xf:bind id="field-1-bind" name="field-1" ref="field-1" required="true()">
          |                            <xf:constraint id="warning-1" level="warning" value=". != 'warn'"/>
          |                        </xf:bind>
          |                    </xf:bind>
          |                </xf:bind>
          |                <xf:bind id="section-2-bind" name="section-2" ref="section-2">
          |                    <xf:bind id="grid-2-bind" name="grid-2" ref="grid-2">
          |                        <xf:bind id="field-2-bind" name="field-2" ref="field-2" required="true()" constraint=". = '42'"/>
          |                    </xf:bind>
          |                </xf:bind>
          |            </xf:bind>
          |            <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
          |                <metadata>
          |                    <application-name>orbeon-features</application-name>
          |                    <form-name>controls</form-name>
          |                    <title xml:lang="en">All Form Controls</title>
          |                    <wizard>true</wizard>
          |                    <wizard-mode>free</wizard-mode>
          |                </metadata>
          |            </xf:instance>
          |            <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all"><attachments/></xf:instance>
          |            <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
          |                <resources>
          |                    <resource xml:lang="en">
          |                        <field-1><label>Field 1</label><hint/></field-1>
          |                        <field-2><label>Field 2</label><hint/></field-2>
          |                        <section-1><label>Section 1</label></section-1>
          |                        <section-2><label>Section 2</label></section-2>
          |                    </resource>
          |                </resources>
          |            </xf:instance>
          |        </xf:model>
          |    </xh:head>
          |    <xh:body>
          |        <fr:view>
          |            <fr:body>
          |                <fr:section id="section-1-section" bind="section-1-bind">
          |                    <xf:label ref="$form-resources/section-1/label"/>
          |                    <fr:grid id="grid-1-grid" bind="grid-1-bind">
          |                        <fr:c y="1" x="1" w="12">
          |                            <xf:input id="field-1-control" bind="field-1-bind">
          |                                <xf:label ref="$form-resources/field-1/label"/>
          |                                <xf:hint ref="$form-resources/field-1/hint"/>
          |                                <xf:alert ref="$fr-resources/detail/labels/alert"/>
          |                            </xf:input>
          |                        </fr:c>
          |                    </fr:grid>
          |                </fr:section>
          |                <fr:section id="section-2-section" bind="section-2-bind">
          |                    <xf:label ref="$form-resources/section-2/label"/>
          |                    <fr:grid id="grid-2-grid" bind="grid-2-bind">
          |                        <fr:c y="1" x="1" w="12">
          |                            <xf:input id="field-2-control" bind="field-2-bind">
          |                                <xf:label ref="$form-resources/field-2/label"/>
          |                                <xf:hint ref="$form-resources/field-2/hint"/>
          |                                <xf:alert ref="$fr-resources/detail/labels/alert"/>
          |                            </xf:input>
          |                        </fr:c>
          |                    </fr:grid>
          |                </fr:section>
          |            </fr:body>
          |        </fr:view>
          |    </xh:body>
          |</xh:html>""".stripMargin

      it("must be enabled on any wizard page unless there is a validation error") {
        val formBytes = controlsWizardFormXml.getBytes(CharsetNames.Utf8)
        val (processorService, docOpt, _) =
          runFormRunner(
            app     = "orbeon-features",
            form    = "controls",
            mode    = "test",
            content = Some(StreamedContent.fromBytes(formBytes, Some("application/xml")))
          )
        val doc = docOpt.get

        withTestExternalContext { implicit ec =>
          withFormRunnerDocument(processorService, doc) {
            // Initially on page 1 (not last page) with valid data: Review button is enabled
            assert(Wizard.isWizardFirstPage && ! Wizard.isWizardLastPage)
            assert(findButtonControl(doc, "review").exists(! _.isReadonly))

            // Warning alone does not disable Review
            val field1Ctrl = resolveObject[XFormsValueControl]("field-1-control").get
            setControlValueWithEventSearchNested(field1Ctrl.effectiveId, "warn")
            assert(findButtonControl(doc, "review").exists(! _.isReadonly))

            // Validation error on page 1 disables Review
            setControlValueWithEventSearchNested(field1Ctrl.effectiveId, "")
            assert(findButtonControl(doc, "review").exists(_.isReadonly))

            // Fixing validation error re-enables Review
            setControlValueWithEventSearchNested(field1Ctrl.effectiveId, "ok")
            assert(findButtonControl(doc, "review").exists(! _.isReadonly))

            // Move to page 2, introduce validation error there, then move back to page 1: Review stays disabled
            activateButton(findButtonControl(doc, "wizard-next").get)
            assert(Wizard.isWizardLastPage)
            assert(findButtonControl(doc, "review").exists(! _.isReadonly))

            val field2Ctrl = resolveObject[XFormsValueControl]("field-2-control").get
            setControlValueWithEventSearchNested(field2Ctrl.effectiveId, "99")
            assert(findButtonControl(doc, "review").exists(_.isReadonly))

            activateButton(findButtonControl(doc, "wizard-prev").get)
            assert(Wizard.isWizardFirstPage)
            assert(findButtonControl(doc, "review").exists(_.isReadonly))

            // Fix validation error on page 2: Review becomes enabled again
            activateButton(findButtonControl(doc, "wizard-next").get)
            setControlValueWithEventSearchNested(field2Ctrl.effectiveId, "42")
            assert(findButtonControl(doc, "review").exists(! _.isReadonly))
          }
        }
      }
    }

    describe("#7867: `fr:data-status()` and `fr:is-form-data-saved()`") {

      val ButtonComponentQNames = Set(
        QName("ladda-button", FRPrefix, FR),
        QName("trigger",      FRPrefix, FR),
      )

      def findButtonControl(doc: XFormsContainingDocument, name: String): Option[XFormsSingleNodeControl] =
        ControlsIterator(doc.controls.getCurrentControlTree)
          .collectFirst {
            case control: XFormsSingleNodeControl
              if ButtonComponentQNames(control.staticControl.qName) &&
                control.extensionAttributeValue(XFormsNames.CLASS_QNAME).exists(_.splitTo[List]().contains(s"fr-$name-button")) =>
              control
          }

      it("must drive button visibility and enabled state across `new`, `unsafe`, `autosaved`, and `safe` states") {
        val (processorService, docOpt, _) = runFormRunner("issue", "7867", "new")
        val doc = docOpt.get

        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService, doc) {
            val persistenceRoot = FormRunner.persistenceInstance.rootElement

            // 1. Initial `new` state: `fr:data-status() = 'new'`, `fr:is-form-data-saved() = true()`
            assert(FormRunner.formDataStatus == FormDataStatus.New)
            assert(FormRunner.isFormDataSaved)
            assert(findButtonControl(doc, "publish-when-safe").isEmpty)
            assert(findButtonControl(doc, "only-when-clean").exists(! _.isReadonly))

            // 2. User edits a field -> `unsafe`
            val myFieldCtrl = resolveObject[XFormsValueControl]("my-field-control").get
            setControlValueWithEventSearchNested(myFieldCtrl.effectiveId, "hello")
            assert(FormRunner.formDataStatus == FormDataStatus.Unsafe)
            assert(! FormRunner.isFormDataSaved)
            assert(findButtonControl(doc, "publish-when-safe").exists(_.isReadonly))
            assert(findButtonControl(doc, "only-when-clean").exists(_.isReadonly))

            // 3. Draft autosave completes -> `autosaved`
            doc.withOutermostActionHandler {
              XFormsAPI.setvalue(persistenceRoot / "autosave" / "status", "clean")
            }
            doc.synchronizeAndRefresh()
            assert(FormRunner.formDataStatus == FormDataStatus.Autosaved)
            assert(! FormRunner.isFormDataSaved)
            assert(findButtonControl(doc, "publish-when-safe").exists(_.isReadonly))
            assert(findButtonControl(doc, "only-when-clean").exists(_.isReadonly))

            // 4. Explicit save completes -> `safe`
            doc.withOutermostActionHandler {
              XFormsAPI.setvalue(persistenceRoot / "saved",       "true")
              XFormsAPI.setvalue(persistenceRoot / "data-status", "clean")
            }
            doc.synchronizeAndRefresh()
            assert(FormRunner.formDataStatus == FormDataStatus.Safe)
            assert(FormRunner.isFormDataSaved)
            assert(findButtonControl(doc, "publish-when-safe").exists(! _.isReadonly))
            assert(findButtonControl(doc, "only-when-clean").exists(! _.isReadonly))

            // 5. Subsequent edit -> `unsafe` (button remains visible, becomes disabled)
            setControlValueWithEventSearchNested(myFieldCtrl.effectiveId, "world")
            assert(FormRunner.formDataStatus == FormDataStatus.Unsafe)
            assert(findButtonControl(doc, "publish-when-safe").exists(_.isReadonly))
            assert(findButtonControl(doc, "only-when-clean").exists(_.isReadonly))
          }
        }
      }

      it("must recalculate `fr-form-model` MIPs and outputs using `fr:data-status()` and `fr:is-form-data-saved()` when persistence state changes") {
        assume(Version.isPE) // cross-model dependency analysis requires PE

        val (processorService, docOpt, _) = runFormRunner("issue", "7867", "new")
        val doc = docOpt.get

        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService, doc) {
            val persistenceRoot  = FormRunner.persistenceInstance.rootElement
            def statusOutput     = resolveObject[XFormsValueControl]("status-output-control").get.getValue(EventCollector.Throw)
            def isSavedOutput    = resolveObject[XFormsValueControl]("is-saved-output-control").get.getValue(EventCollector.Throw)
            def safeOnlyControl  = resolveObject[XFormsSingleNodeControl]("safe-only-field-control").get
            def cleanOnlyControl = resolveObject[XFormsSingleNodeControl]("clean-only-field-control").get

            assert(statusOutput  == "new")
            assert(isSavedOutput == "true")
            assert(! safeOnlyControl.isRelevant)
            assert(! cleanOnlyControl.isReadonly)

            val myFieldCtrl = resolveObject[XFormsValueControl]("my-field-control").get
            setControlValueWithEventSearchNested(myFieldCtrl.effectiveId, "edited")
            assert(statusOutput  == "unsafe")
            assert(isSavedOutput == "false")
            assert(safeOnlyControl.isRelevant)
            assert(safeOnlyControl.isReadonly)
            assert(cleanOnlyControl.isReadonly)

            // Mutate only `fr-persistence-instance` (in `fr-persistence-model`), without touching `fr-form-instance`
            doc.withOutermostActionHandler {
              XFormsAPI.setvalue(persistenceRoot / "autosave" / "status", "clean")
            }
            doc.synchronizeAndRefresh()
            assert(statusOutput  == "autosaved")
            assert(isSavedOutput == "false")
            assert(safeOnlyControl.isRelevant)
            assert(safeOnlyControl.isReadonly)
            assert(cleanOnlyControl.isReadonly)

            doc.withOutermostActionHandler {
              XFormsAPI.setvalue(persistenceRoot / "data-status", "clean")
            }
            doc.synchronizeAndRefresh()
            assert(statusOutput  == "new")
            assert(isSavedOutput == "true")
            assert(! safeOnlyControl.isRelevant)
            assert(! cleanOnlyControl.isReadonly)

            doc.withOutermostActionHandler {
              XFormsAPI.setvalue(persistenceRoot / "saved", "true")
            }
            doc.synchronizeAndRefresh()
            assert(statusOutput  == "safe")
            assert(isSavedOutput == "true")
            assert(safeOnlyControl.isRelevant)
            assert(! safeOnlyControl.isReadonly)
            assert(! cleanOnlyControl.isReadonly)
          }
        }
      }
    }
  }
}

