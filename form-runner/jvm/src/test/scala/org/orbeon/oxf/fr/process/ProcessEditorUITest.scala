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
package org.orbeon.oxf.fr.process

import org.orbeon.oxf.fr.FormRunnerSecretAccess
import org.orbeon.oxf.http.HttpMethod
import org.orbeon.oxf.resources.ResourceManagerWrapper
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.XPath
import org.orbeon.oxf.xforms.action.XFormsAPI.{delete, setvalue}
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.control.controls.{XFormsInputControl, XFormsOutputControl, XFormsTextareaControl}
import org.orbeon.oxf.xforms.control.{XFormsComponentControl, XFormsSingleNodeControl, XFormsValueControl}
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.oxf.xforms.submission.ReplaceType
import org.orbeon.oxf.xml.TransformerUtils
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.NodeConversions
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.{RelevanceHandling, XFormsNames}
import org.scalatest.funspec.AnyFunSpecLike

import java.util as ju


class ProcessEditorUITest extends DocumentTestBase with ResourceManagerSupport with AnyFunSpecLike {

  describe("ProcessUI XML conversion") {

    it("should round-trip simple actions") {
      val processStr = "validate then save"
      val xml = ProcessEditorUI.processStringToXml(processStr)
      val serialized = ProcessEditorUI.xmlToProcessString(xml)
      assert(serialized == processStr)
    }

    it("should round-trip actions with combinators and parameters") {
      val processStr = """validate then save recover error-message("error")"""
      val xml = ProcessEditorUI.processStringToXml(processStr)
      val steps = (xml child "step").toList
      assert(steps.size == 3)
      assert((steps(0) attValue "name") == "validate")
      assert((steps(1) attValue "name") == "save")
      assert((steps(1) attValue "combinator") == "then")
      assert((steps(2) attValue "name") == "error-message")
      assert((steps(2) attValue "combinator") == "recover")

      val serialized = ProcessEditorUI.xmlToProcessString(xml)
      assert(serialized == processStr)
    }

    it("should round-trip groups") {
      val processStr = "validate then (save recover error-message)"
      val xml = ProcessEditorUI.processStringToXml(processStr)
      val steps = (xml child "step").toList
      assert(steps.size == 2)
      assert((steps(0) attValue "name") == "validate")
      assert((steps(1) attValue "type") == "group")
      assert((steps(1) attValue "combinator") == "then")
      val groupChildren = (steps(1) child "step").toList
      assert(groupChildren.size == 2)
      assert((groupChildren(0) attValue "name") == "save")
      assert((groupChildren(1) attValue "name") == "error-message")
      assert((groupChildren(1) attValue "combinator") == "recover")

      val serialized = ProcessEditorUI.xmlToProcessString(xml)
      assert(serialized == processStr)
    }

    it("should round-trip conditions with `then` and `else`") {
      val processStr = """if ("$valid = true()") then save else error-message"""
      val xml = ProcessEditorUI.processStringToXml(processStr)
      val steps = (xml child "step").toList
      assert(steps.size == 1)
      assert((steps.head attValue "type") == "condition")
      assert((steps.head attValue "condition") == "$valid = true()")

      val serialized = ProcessEditorUI.xmlToProcessString(xml)
      assert(serialized == processStr)
    }

    it("should round-trip conditions with multiple steps in branches") {
      val processStr = """if ("$valid = true()") then (save then success-message("saved")) else error-message"""
      val xml = ProcessEditorUI.processStringToXml(processStr)
      val serialized = ProcessEditorUI.xmlToProcessString(xml)
      assert(serialized == processStr)
    }

    it("should deserialize and serialize `<processes>` metadata") {
      val xmlConfig = ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
        """<processes>
          |  <process name="save">validate then save</process>
          |  <process name="review">if ("true()") then review else edit</process>
          |</processes>""".stripMargin
      )

      val deserialized = ProcessEditorUI.deserializeProcesses(xmlConfig)
      val procList = (deserialized child "process").toList
      assert(procList.size == 2)
      assert((procList(0) attValue "name") == "save")
      assert((procList(0) child "step").toList.size == 2)
      assert((procList(1) attValue "name") == "review")
      assert((procList(1) child "step").toList.size == 1)

      val serialized = ProcessEditorUI.serializeProcesses(deserialized)
      val resProcList = (serialized child "process").toList
      assert(resProcList.size == 2)
      assert((resProcList(0) attValue "name") == "save")
      assert(resProcList(0).stringValue == "validate then save")
      assert((resProcList(1) attValue "name") == "review")
      assert(resProcList(1).stringValue == """if ("true()") then review else edit""")
    }

    it("should generate templates") {
      val actionXml = ProcessEditorUI.newActionTemplateXml("validate", "then")
      assert((actionXml attValue "type") == "action")
      assert((actionXml attValue "name") == "validate")
      assert((actionXml attValue "combinator") == "then")
      assert((actionXml child "param").nonEmpty)

      val groupXml = ProcessEditorUI.newGroupTemplateXml("recover")
      assert((groupXml attValue "type") == "group")
      assert((groupXml attValue "combinator") == "recover")

      val condXml = ProcessEditorUI.newConditionTemplateXml("then")
      assert((condXml attValue "type") == "condition")
      assert((condXml attValue "condition") == "true()")

      val blankActionXml = ProcessEditorUI.newActionTemplateXml("", "then")
      assert((blankActionXml attValue "type") == "action")
      assert((blankActionXml attValue "name") == "")
      assert((blankActionXml child "param").isEmpty)

      val elseXml = ProcessEditorUI.newElseTemplateXml()
      assert(elseXml.localname == "else")
      val elseSteps = (elseXml child "step").toList
      assert(elseSteps.size == 1)
      assert((elseSteps.head attValue "name") == "")

      val emptyProcXml = ProcessEditorUI.processStringToXml("")
      val emptySteps = (emptyProcXml child "step").toList
      assert(emptySteps.size == 1)
      assert((emptySteps.head attValue "name") == "")

      val actionsXml = ProcessEditorUI.availableActionsXml()
      assert(actionsXml.localname == "actions")
      assert((actionsXml child "action").nonEmpty)
    }

    describe("Indented process serialization") {

      it("should indent simple action sequences") {
        val xml = ProcessEditorUI.processStringToXml("""validate then save recover error-message("error")""")
        val expected =
          """validate
            |then save
            |recover error-message("error")""".stripMargin
        val indented = ProcessEditorUI.xmlToProcessString(xml, indent = true)
        assert(indented == expected)
        assert(ProcessEditorUI.xmlToIndentedProcessString(xml) == expected)
      }

      it("should not add newlines to a single action") {
        val xml = ProcessEditorUI.processStringToXml("save")
        assert(ProcessEditorUI.xmlToProcessString(xml, indent = true) == "save")
      }

      it("should indent groups") {
        val xml = ProcessEditorUI.processStringToXml("validate then (save recover error-message)")
        val expected =
          """validate
            |then (
            |    save
            |    recover error-message
            |)""".stripMargin
        val indented = ProcessEditorUI.xmlToProcessString(xml, indent = true)
        assert(indented == expected)
      }

      it("should indent conditions with single-step branches") {
        val xml = ProcessEditorUI.processStringToXml("""if ("$valid = true()") then save else error-message""")
        val expected =
          """if ("$valid = true()") then
            |    save
            |else
            |    error-message""".stripMargin
        val indented = ProcessEditorUI.xmlToProcessString(xml, indent = true)
        assert(indented == expected)
      }

      it("should indent conditions with multiple steps in branches") {
        val xml = ProcessEditorUI.processStringToXml("""if ("$valid = true()") then (save then success-message("saved")) else (error-message recover log)""")
        val expected =
          """if ("$valid = true()") then (
            |    save
            |    then success-message("saved")
            |)
            |else (
            |    error-message
            |    recover log
            |)""".stripMargin
        val indented = ProcessEditorUI.xmlToProcessString(xml, indent = true)
        assert(indented == expected)
      }

      it("should indent condition without else branch") {
        val xml = ProcessEditorUI.processStringToXml("""if ("$valid = true()") then (save then success-message("saved"))""")
        val expected =
          """if ("$valid = true()") then (
            |    save
            |    then success-message("saved")
            |)""".stripMargin
        val indented = ProcessEditorUI.xmlToProcessString(xml, indent = true)
        assert(indented == expected)
      }

      it("should indent nested groups and conditions") {
        val xml = ProcessEditorUI.processStringToXml(
          """(validate then if ("$valid = true()") then (save then success-message("saved")) else error-message then navigate)"""
        )
        val expected =
          """(
            |    validate
            |    then if ("$valid = true()") then (
            |        save
            |        then success-message("saved")
            |    )
            |    else
            |        error-message
            |    then navigate
            |)""".stripMargin
        val indented = ProcessEditorUI.xmlToProcessString(xml, indent = true)
        assert(indented == expected)
      }

      it("should indent chained conditions (else if)") {
        val xml = ProcessEditorUI.processStringToXml("""if ("$c1") then save else if ("$c2") then edit else review""")
        val expected =
          """if ("$c1") then
            |    save
            |else if ("$c2") then
            |    edit
            |else
            |    review""".stripMargin
        val indented = ProcessEditorUI.xmlToProcessString(xml, indent = true)
        assert(indented == expected)
      }

      it("indented process strings must parse and round-trip correctly") {
        val testProcesses = List(
          """validate then save recover error-message("error")""",
          """validate then (save recover error-message)""",
          """if ("$valid = true()") then save else error-message""",
          """if ("$valid = true()") then (save then success-message("saved")) else error-message""",
          """if ("$valid = true()") then (save then success-message("saved")) else (error-message recover log)""",
          """(validate then if ("$valid = true()") then (save then success-message("saved")) else error-message then navigate)""",
          """if ("$c1") then save else if ("$c2") then edit else review"""
        )
        for (proc <- testProcesses) {
          val xml = ProcessEditorUI.processStringToXml(proc)
          val indented = ProcessEditorUI.xmlToProcessString(xml, indent = true)
          val originalParsed = org.orbeon.oxf.fr.process.ProcessParser.parse(proc)
          val indentedParsed = org.orbeon.oxf.fr.process.ProcessParser.parse(indented)
          assert(indentedParsed == originalParsed)
        }
      }
    }

    describe("ProcessParams metadata and dialog validation helpers (#7871)") {

      it("should resolve unnamed default parameters matching runtime semantics") {
        assert(ProcessEditorParams.resolveUnnamedParamName("validate", "warning")              == "level")
        assert(ProcessEditorParams.resolveUnnamedParamName("success-message", "save-success")  == "resource")
        assert(ProcessEditorParams.resolveUnnamedParamName("error-message", "database-error")  == "resource")
        assert(ProcessEditorParams.resolveUnnamedParamName("confirm", "confirm-msg")           == "resource")
        assert(ProcessEditorParams.resolveUnnamedParamName("navigate", "/fr/orbeon/builder")   == "uri")
        assert(ProcessEditorParams.resolveUnnamedParamName("navigate", "https://orbeon.com")   == "uri")
        assert(ProcessEditorParams.resolveUnnamedParamName("navigate", "oxf.fr.detail.close")  == "property")
        assert(ProcessEditorParams.resolveUnnamedParamName("send", "oxf.fr.detail.send")       == "property")
        assert(ProcessEditorParams.resolveUnnamedParamName("process", "my-proc")               == "name")
        assert(ProcessEditorParams.resolveUnnamedParamName("rollback", "in-memory-form-data")  == "changes")
        assert(ProcessEditorParams.resolveUnnamedParamName("save", "true")                     == "")
      }

      it("should emit only Required and Common parameters by default and support singleParamTemplateXml") {
        // `save` has only Advanced parameters -> none inserted by default
        assert((ProcessEditorUI.actionParamsXml("save") child "param").isEmpty)

        // `result-dialog` takes no parameters
        assert((ProcessEditorUI.actionParamsXml("result-dialog") child "param").isEmpty)

        // `send` shows `uri` and `method` by default
        val sendDefaultNames = (ProcessEditorUI.actionParamsXml("send") child "param").map(_ attValue "name").toList
        assert(sendDefaultNames == List("uri", "method"))

        // `control-setvalue` shows `control-name` and `value` by default
        val setvalDefaultNames = (ProcessEditorUI.actionParamsXml("control-setvalue") child "param").map(_ attValue "name").toList
        assert(setvalDefaultNames == List("control-name", "value"))

        // `sleep` defaults to `1000` with `@unit="ms"` for `fr:quantity`
        val sleepParams = (ProcessEditorUI.actionParamsXml("sleep") child "param").toList
        assert(sleepParams.map(_ attValue "name") == List("duration"))
        assert(sleepParams.head.stringValue == "1000")
        assert((sleepParams.head attValue "unit") == "ms")

        // `sleep` duration deserializes into amount + `@unit` and serializes back to `<amount><unit>`
        val sleepXml = ProcessEditorUI.processStringToXml("""sleep(duration = "5s") then sleep(duration = "{$delay}")""")
        val sleepSteps = (sleepXml child "step").toList
        val staticDur  = (sleepSteps(0) child "param").head
        assert(staticDur.stringValue == "5")
        assert((staticDur attValue "unit") == "s")
        assert((staticDur attValue "avt-mode") == "false")
        val avtDur = (sleepSteps(1) child "param").head
        assert(avtDur.stringValue == "{$delay}")
        assert((avtDur attValue "avt-mode") == "true")
        assert(ProcessEditorUI.xmlToProcessString(sleepXml) == """sleep(duration = "5s") then sleep(duration = "{$delay}")""")

        // Adding an Advanced parameter vs a custom parameter
        val draftParam = ProcessEditorUI.singleParamTemplateXml("save", "draft")
        assert((draftParam attValue "name") == "draft")
        assert((draftParam attValue "custom") == "false")
        assert(draftParam.stringValue == "true")

        val customParam = ProcessEditorUI.singleParamTemplateXml("xf:dispatch", ProcessEditorUI.CustomParamSentinel)
        assert((customParam attValue "name") == "")
        assert((customParam attValue "custom") == "true")
      }

      it("should detect AVT mode on deserialization and switch to named syntax when an unnamed param becomes an AVT") {
        val xml = ProcessEditorUI.processStringToXml("""save(draft = "{$is-draft}") then validate("warning") then xf:dispatch(name = "my-event", my-prop = "{$val}")""")
        val steps = (xml child "step").toList

        val saveDraft = (steps(0) child "param").head
        assert((saveDraft attValue "name") == "draft")
        assert((saveDraft attValue "avt-mode") == "true")
        assert(ProcessEditorUI.defaultValueWhenLeavingAvtMode("save", "draft", "{$is-draft}") == "true")

        val validateLevel = (steps(1) child "param").head
        assert((validateLevel attValue "name") == "level")
        assert((validateLevel attValue "unnamed") == "true")
        assert((validateLevel attValue "avt-mode") == "false")

        // Mutating an unnamed param to an AVT must serialize as a named param so runtime evaluates the AVT
        org.orbeon.oxf.xforms.action.XFormsAPI.setvalue(Seq(validateLevel), "{$dyn-level}")
        val reserialized = ProcessEditorUI.xmlToProcessString(xml)
        assert(reserialized.contains("""validate(level = "{$dyn-level}")"""))

        // Custom param on `xf:dispatch`
        val dispatchParams = (steps(2) child "param").toList
        assert(dispatchParams.size == 2)
        assert((dispatchParams(1) attValue "name") == "my-prop")
        assert((dispatchParams(1) attValue "custom") == "true")
        assert(ProcessEditorUI.paramValueMode(dispatchParams(1)) == "avt")
        assert(ProcessEditorUI.isCustomParamNameValid(dispatchParams(1)))
      }

      it("should validate parameter static values, custom parameter names, and step-level rules") {
        val config = ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
          """<processes>
            |  <process name="p1">validate(level = "") then send(method = "POST") then control-setvalue(control-name = "c1", value = "1", at = "all", section-name = "s1")</process>
            |  <process name="p2">save(draft = "true")</process>
            |</processes>""".stripMargin
        )
        val deserialized = ProcessEditorUI.deserializeProcesses(config)
        val emptyContext = ProcessEditorUI.xmlStringToMutableNodeInfoRootElem("<form-context/>")

        val p1Steps = ((deserialized child "process").head child "step").toList

        // 1. `validate(level = "")`: `level` param itself is invalid, step is not double-flagged
        val levelParam = (p1Steps(0) child "param").head
        assert(! ProcessEditorUI.isParamValueValid(levelParam, emptyContext))
        assert(ProcessEditorUI.isActionStepValid(p1Steps(0), emptyContext))

        // 2. `send(method = "POST")`: neither `uri` nor `property` is present -> step-level error
        assert(! ProcessEditorUI.isActionStepValid(p1Steps(1), emptyContext))

        // 3. `control-setvalue` with both `at` and `section-name` -> mutually exclusive step-level error
        assert(! ProcessEditorUI.isActionStepValid(p1Steps(2), emptyContext))

        // 4. `serializeProcesses` must not leak namespace declarations onto `<processes>`
        val serialized = ProcessEditorUI.serializeProcesses(deserialized)
        val serializedStr = TransformerUtils.tinyTreeToString(serialized)
        assert(! serializedStr.contains("xmlns:"))

        // 5. `availableActionsXml` exposes the 8 UI action categories plus built-in `<sub-process>` entries
        val actionsDoc = ProcessEditorUI.availableActionsXml()
        val categories = (actionsDoc child "action").flatMap(_.attValueOpt("category")).toSet
        assert(
          categories == Set(
            "data-persistence",
            "validation-errors",
            "dialogs-messages",
            "navigation-modes",
            "sections-wizard",
            "integrations",
            "flow-control",
            "xforms"
          )
        )
        assert((actionsDoc child "action").exists(a => (a attValue "name") == "process" && (a attValue "category") == "flow-control"))
        assert((actionsDoc child "action").exists(a => (a attValue "name") == "open-rendered-format" && (a attValue "keywords").contains("pdf")))
        assert(! (actionsDoc child "action").exists(a => (a attValue "name") == "require-uploads"))
        assert((actionsDoc child "sub-process").exists(sp => (sp attValue "name") == "require-uploads" && (sp attValue "deprecated") == "false"))
      }

      it("should normalize bare sub-process calls into `process` steps and validate process names") {
        val xml = ProcessEditorUI.processStringToXml("""require-uploads then my-helper then process("other") then process(name = "{$dyn}")""")
        val steps = (xml child "step").toList
        assert(steps.size == 4)
        assert(steps.forall(s => (s attValue "name") == "process"))
        assert(steps.map(s => (s child "param").head.stringValue) == List("require-uploads", "my-helper", "other", "{$dyn}"))
        assert(((steps(3) child "param").head attValue "avt-mode") == "true")

        val serialized = ProcessEditorUI.xmlToProcessString(xml)
        assert(serialized == """process(name = "require-uploads") then process(name = "my-helper") then process("other") then process(name = "{$dyn}")""")

        // Process name syntax matches `ProcessParser.Name` (minus `:`)
        assert(ProcessEditorParams.ProcessNameRegex.matches("save-final"))
        assert(ProcessEditorParams.ProcessNameRegex.matches("_helper_2"))
        assert(ProcessEditorParams.ProcessNameRegex.matches("-custom"))
        assert(! ProcessEditorParams.ProcessNameRegex.matches("my.process"))
        assert(! ProcessEditorParams.ProcessNameRegex.matches("2026-submit"))
        assert(! ProcessEditorParams.ProcessNameRegex.matches("xf:custom"))
        assert(! ProcessEditorParams.ProcessNameRegex.matches("bad name"))
      }

      it("should syntax-highlight process definitions into safe HTML spans") {
        val html = ProcessSyntaxHighlighter.highlightToHtml(
          """if ("$a < 1 & $b") then
            |    sleep(duration = "1000ms")
            |else
            |    xf:dispatch(name = 'my-ev')""".stripMargin
        )
        assert(html.contains("""<span class="fr-proc-tok-keyword">if</span>"""))
        assert(html.contains("""<span class="fr-proc-tok-string">"$a &lt; 1 &amp; $b"</span>"""))
        assert(html.contains("""<span class="fr-proc-tok-keyword">then</span>"""))
        assert(html.contains("""<span class="fr-proc-tok-action">sleep</span>"""))
        assert(html.contains("""<span class="fr-proc-tok-param">duration</span>"""))
        assert(html.contains("""<span class="fr-proc-tok-string">"1000ms"</span>"""))
        assert(html.contains("""<span class="fr-proc-tok-keyword">else</span>"""))
        assert(html.contains("""<span class="fr-proc-tok-action">xf:dispatch</span>"""))
        assert(html.contains("""<span class="fr-proc-tok-param">name</span>"""))
        assert(html.contains("""<span class="fr-proc-tok-string">'my-ev'</span>"""))
        assert(html.contains("""<span class="fr-proc-tok-punct">(</span>"""))
        assert(html.contains("""<span class="fr-proc-tok-punct">=</span>"""))
      }

      it("should guard Visual-to-Code switching against structurally invalid visual trees") {
        def proc(innerXml: String) =
          ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(s"""<process name="" _view-mode="visual"><_text/>$innerXml</process>""")

        // Pristine empty states are allowed (0 steps or single blank action) and serialize to blank code
        val noSteps = proc("")
        assert(ProcessEditorUI.isVisualEmpty(noSteps))
        assert(ProcessEditorUI.canSwitchToCode(noSteps))
        assert(ProcessEditorUI.xmlToIndentedProcessString(noSteps) == "")

        val singleBlank = proc("""<step type="action" combinator="then" name="" _add-param=""/>""")
        assert(ProcessEditorUI.isVisualEmpty(singleBlank))
        assert(ProcessEditorUI.canSwitchToCode(singleBlank))
        assert(ProcessEditorUI.xmlToIndentedProcessString(singleBlank) == "")

        // Two blank steps (the bug case) must be blocked
        val twoBlanks = proc(
          """<step type="action" combinator="then" name="" _add-param=""/>
            |<step type="action" combinator="then" name="" _add-param=""/>""".stripMargin
        )
        assert(! ProcessEditorUI.isVisualEmpty(twoBlanks))
        assert(! ProcessEditorUI.canSwitchToCode(twoBlanks))

        // Valid step followed by blank step must be blocked
        val validThenBlank = proc(
          """<step type="action" combinator="then" name="save" _add-param=""/>
            |<step type="action" combinator="then" name="" _add-param=""/>""".stripMargin
        )
        assert(! ProcessEditorUI.canSwitchToCode(validThenBlank))

        // Empty group, empty `then`, and empty `else` must be blocked
        assert(! ProcessEditorUI.canSwitchToCode(proc("""<step type="group" combinator="then"/>""")))
        assert(! ProcessEditorUI.canSwitchToCode(proc("""<step type="condition" combinator="then" condition="true()"><then/></step>""")))
        assert(! ProcessEditorUI.canSwitchToCode(
          proc("""<step type="condition" combinator="then" condition="true()"><then><step type="action" combinator="then" name="save"/></then><else/></step>""")
        ))

        // Invalid custom parameter name must be blocked
        assert(! ProcessEditorUI.canSwitchToCode(
          proc("""<step type="action" combinator="then" name="xf:dispatch"><param name="name" avt-mode="false" custom="false">ev</param><param name="" avt-mode="false" custom="true">val</param></step>""")
        ))

        // Semantic/value errors (missing required param value, invalid XPath condition) are still allowed and round-trip cleanly
        val invalidParamVal = proc(
          """<step type="action" combinator="then" name="send"><param name="uri" avt-mode="false" custom="false"></param><param name="method" avt-mode="false" custom="false">POST</param></step>"""
        )
        assert(ProcessEditorUI.canSwitchToCode(invalidParamVal))
        assert(ProcessEditorUI.isProcessSyntaxValid(ProcessEditorUI.xmlToIndentedProcessString(invalidParamVal)))

        val invalidConditionXPath = proc(
          """<step type="condition" combinator="then" condition="1 +"><then><step type="action" combinator="then" name="save"/></then></step>"""
        )
        assert(ProcessEditorUI.canSwitchToCode(invalidConditionXPath))
        assert(ProcessEditorUI.isProcessSyntaxValid(ProcessEditorUI.xmlToIndentedProcessString(invalidConditionXPath)))

        // Reserved keywords are rejected by syntax validation
        assert(! ProcessEditorUI.isProcessSyntaxValid("then"))
        assert(! ProcessEditorUI.isProcessSyntaxValid("recover"))
        assert(! ProcessEditorUI.isProcessSyntaxValid("else"))
        assert(! ProcessEditorUI.isProcessSyntaxValid("if"))
      }

      it("should parse, round-trip, and validate `send(headers = ...)` structured Text / Formula / Secret rows, AVT fallback, and debug redaction (#2745)") {
        // 1. `SendActionParams.toString` must redact evaluated header values so plaintext secrets never leak into debug logs
        val dummySendParams =
          SimpleProcess.SendActionParams(
            uri                    = "https://api.example.com/hook",
            method                 = HttpMethod.POST,
            relevanceHandling      = RelevanceHandling.Remove,
            annotateWith           = Set.empty,
            keepNonPersistedValues = false,
            showProgress           = false,
            responseIsResource     = false,
            formTargetOpt          = None,
            contentToSend          = ContentToSend.NoContent,
            dataFormatVersion      = org.orbeon.oxf.fr.DataFormatVersion.V400,
            pruneMetadata          = true,
            pruneTmpAttMetadata    = true,
            replace                = ReplaceType.None,
            headersOpt             = Some("Authorization: Bearer super-secret-token\nX-Api-Key: second-secret"),
            serialization          = "none",
            binaryContentUrlOpt    = None,
            contentTypeOpt         = None,
            isModeChange           = false
          )
        val debugStr = dummySendParams.toString
        assert(! debugStr.contains("super-secret-token"))
        assert(! debugStr.contains("second-secret"))
        assert(debugStr.contains("Authorization: <redacted>, X-Api-Key: <redacted>"))

        // 2. Multi-header `send(headers = ...)` with Secret (bearer & raw), Formula, and Text (including escaped `{{...}}`)
        val processStr =
          """send(uri = "https://api.example.com/v1/orders", method = "POST", headers = "Authorization: Bearer {fr:secret('crm-token')}\nX-Api-Key: {fr:secret('raw-key')}\nX-User: {fr:username()}\nX-Json: {{\"ok\":true}}\nX-Client: orbeon-fr")"""

        val xml         = ProcessEditorUI.processStringToXml(processStr)
        val sendStep    = (xml child "step").head
        val headersElem = (sendStep child "param").find(_.attValue("name") == "headers").get
        assert(headersElem.attValue("avt-mode") == "false")

        val rows = (headersElem child "header").toList
        assert(rows.size == 5)
        assert(rows(0).attValue("name") == "Authorization")
        assert(rows(0).attValue("type") == "secret")
        assert(rows(0).attValue("secret-name") == "crm-token")
        assert(rows(0).attValue("secret-format") == "bearer")

        assert(rows(1).attValue("name") == "X-Api-Key")
        assert(rows(1).attValue("type") == "secret")
        assert(rows(1).attValue("secret-name") == "raw-key")
        assert(rows(1).attValue("secret-format") == "raw")

        assert(rows(2).attValue("name") == "X-User")
        assert(rows(2).attValue("type") == "formula")
        assert(rows(2).attValue("formula") == "fr:username()")

        assert(rows(3).attValue("name") == "X-Json")
        assert(rows(3).attValue("type") == "text")
        assert(rows(3).attValue("value") == """{"ok":true}""")

        assert(rows(4).attValue("name") == "X-Client")
        assert(rows(4).attValue("type") == "text")
        assert(rows(4).attValue("value") == "orbeon-fr")

        // Re-serializing (and running `formatProcessString` repeatedly) must NOT double-escape `\n` into `\\n`
        val reserialized = ProcessEditorUI.xmlToProcessString(xml)
        assert(reserialized == processStr)
        assert(ProcessEditorUI.formatProcessString(ProcessEditorUI.formatProcessString(processStr)) == processStr)

        // `{concat('Bearer ', fr:secret('crm-token'))}` is also recognized as Secret + Bearer token
        val concatBearerXml  = ProcessEditorUI.processStringToXml("""send(uri = "https://api.example.com", headers = "Authorization: {concat('Bearer ', fr:secret('crm-token'))}")""")
        val concatBearerRows = (((concatBearerXml child "step").head child "param").find(_.attValue("name") == "headers").get child "header").toList
        assert(concatBearerRows.size == 1)
        assert(concatBearerRows.head.attValue("type") == "secret")
        assert(concatBearerRows.head.attValue("secret-name") == "crm-token")
        assert(concatBearerRows.head.attValue("secret-format") == "bearer")

        // 3. Mixed multi-part AVT (`Prefix {a}-{b}`) opens in raw `{…}` AVT mode (`avt-mode="true"`) without data loss
        val mixedAvtProcess = """send(uri = "https://api.example.com", headers = "X-Trace: trace-{fr:lang()}-{fr:username()}\nX-Env: prod")"""
        val mixedXml        = ProcessEditorUI.processStringToXml(mixedAvtProcess)
        val mixedHeaders    = ((mixedXml child "step").head child "param").find(_.attValue("name") == "headers").get
        assert(mixedHeaders.attValue("avt-mode") == "true")
        assert((mixedHeaders child "header").isEmpty)
        assert(ProcessEditorUI.xmlToProcessString(mixedXml) == mixedAvtProcess)

        // 4. `configurationFormContextXml` merges live configuration UI overrides with persisted `PropertySet` secrets
        def secretDef(name: String, access: String): DynamicTestPropertyProvider.PropertyDef = {
          val extMap = new ju.LinkedHashMap[String, String]()
          extMap.put(FormRunnerSecretAccess.SecretAccessQName.uriQualifiedName, access)
          DynamicTestPropertyProvider.PropertyDef(
            getName                = name,
            getValue               = "val",
            getType                = "string",
            isEncrypted            = true,
            getExtensionAttributes = ju.Collections.unmodifiableMap(extMap)
          )
        }

        DynamicTestPropertyProvider.withDefinitionOverrides(
          secretDef("oxf.fr.secret.global-svc.*.*",      "service"),
          secretDef("oxf.fr.secret.shadowed-key.acme.*", "service"),
          secretDef("oxf.fr.secret.server-only.*.*",     "none"),
          secretDef("oxf.fr.secret.hr-only.hr.*",        "service")
        ) {
          val configInst =
            ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
              """<configuration>
                |  <secrets>
                |    <secret name="unsaved-global" access="service"/>
                |  </secrets>
                |  <app-form-overrides>
                |    <override id="ov-acme-app" app="acme" form="*" profiles="">
                |      <secrets>
                |        <secret name="unsaved-acme" access="xpath"/>
                |      </secrets>
                |    </override>
                |    <override id="ov-acme-claim" app="acme" form="claim" profiles="">
                |      <secrets>
                |        <secret name="unsaved-claim" access="service"/>
                |        <secret name="shadowed-key" access="none"/>
                |      </secrets>
                |    </override>
                |  </app-form-overrides>
                |</configuration>""".stripMargin
            )

          val claimCtx = ProcessEditorUI.configurationFormContextXml(configInst, "ov-acme-claim", "custom-p1 custom-p2")
          val claimSecrets = (claimCtx / "secrets" / "item").map(_.attValue("value")).toList
          assert(claimSecrets == List("global-svc", "unsaved-acme", "unsaved-claim", "unsaved-global"))
          assert((claimCtx / "processes" / "item").map(_.attValue("value")).toList == List("custom-p1", "custom-p2"))

          val globalCtx = ProcessEditorUI.configurationFormContextXml(configInst, "", "")
          val globalSecrets = (globalCtx / "secrets" / "item").map(_.attValue("value")).toList
          assert(globalSecrets == List("global-svc", "unsaved-global"))
        }

        // 5. End-to-end `<fr:dialog-process-editor>` XForms interaction: secret picker, open selection, `{…}` toggle, Visual <-> Code
        withTestExternalContext { _ =>
          val hostDoc =
            setupDocument(
              NodeConversions.elemToOrbeonDom(
                <xh:html
                  xmlns:xh="http://www.w3.org/1999/xhtml"
                  xmlns:xf="http://www.w3.org/2002/xforms"
                  xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
                  <xh:head>
                    <xf:model id="fr-form-model" xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary" xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
                      <xf:instance id="fr-form-instance"><form/></xf:instance>
                      <xf:instance id="fr-language-instance"><lang>en</lang></xf:instance>
                      <xf:instance id="fr-fr-resources" xxf:readonly="true" xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
                        <resources><resource xml:lang="en"><detail><labels><errors>Errors</errors></labels></detail></resource></resources>
                      </xf:instance>
                    </xf:model>
                  </xh:head>
                  <xh:body>
                    <fr:dialog-process-editor id="test-process-editor"/>
                  </xh:body>
                </xh:html>
              )
            )

          withActionAndDoc(hostDoc) {
            val initConfig =
              ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
                """<processes><process name="send-hook">send(uri = "https://api.example.com/hook", method = "POST", headers = "Authorization: Bearer {fr:secret('crm-token')}")</process></processes>"""
              )
            val initCtx =
              ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
                """<form-context><secrets><item label="crm-token" value="crm-token"/><item label="webhook-key" value="webhook-key"/></secrets></form-context>"""
              )

            hostDoc.withOutermostActionHandler {
              dispatch(
                name        = "fr-show-dialog",
                effectiveId = "test-process-editor",
                properties  = Map(
                  "config"       -> Some(initConfig),
                  "form-context" -> Some(initCtx),
                  "mode"         -> Some("single")
                )
              )
            }
            hostDoc.synchronizeAndRefresh()

            val comp   = ControlsIterator(hostDoc.controls.getCurrentControlTree).collectFirst { case c: XFormsComponentControl if c.staticControl.staticId == "test-process-editor" => c }.get
            val pModel = comp.nestedContainerOpt.get.models.find(_.getId == "model").get
            val secretSelectComp =
              ControlsIterator(comp, includeSelf = false)
                .collectFirst {
                  case c: XFormsComponentControl
                    if c.staticControl.commonBinding.bindingElemId.contains("fr-dropdown-select1-search") &&
                       c.boundNodeOpt.exists(_.getLocalPart == "secret-name") => c
                }
                .get

            // Enter an unconfigured open secret name via `fr-change`
            hostDoc.withOutermostActionHandler {
              dispatch(
                name        = "fr-change",
                effectiveId = secretSelectComp.effectiveId,
                properties  = Map("fr-value" -> Some("future-env-secret"))
              )
            }
            hostDoc.synchronizeAndRefresh()

            // Switch Visual -> Code -> Visual inside `<fr:dialog-process-editor>`
            val codeBtn   = ControlsIterator(comp, includeSelf = false).find(_.getLabel(EventCollector.Throw).contains("Code")).get
            val visualBtn = ControlsIterator(comp, includeSelf = false).find(_.getLabel(EventCollector.Throw).contains("Visual")).get

            hostDoc.withOutermostActionHandler {
              dispatch(name = "DOMActivate", effectiveId = codeBtn.effectiveId)
            }
            val codeText = (pModel.getDefaultInstance.rootElement / "process" / "_text").stringValue
            assert(codeText.contains("""headers = "Authorization: Bearer {fr:secret('future-env-secret')}""""))

            hostDoc.withOutermostActionHandler {
              dispatch(name = "DOMActivate", effectiveId = visualBtn.effectiveId)
            }
            val reloadedHeader = (pModel.getDefaultInstance.rootElement / "process" / "step" / "param" / "header").head
            assert(reloadedHeader.attValue("type") == "secret")
            assert(reloadedHeader.attValue("secret-name") == "future-env-secret")
            assert(reloadedHeader.attValue("secret-format") == "bearer")
          }
        }
      }

      it("should preserve multiline HTTP headers when toggling dynamic value template mode (#8308)") {
        withTestExternalContext { _ =>
          val hostDoc =
            setupDocument(
              NodeConversions.elemToOrbeonDom(
                <xh:html
                  xmlns:xh="http://www.w3.org/1999/xhtml"
                  xmlns:xf="http://www.w3.org/2002/xforms"
                  xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
                  <xh:head>
                    <xf:model id="fr-form-model" xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary" xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
                      <xf:instance id="fr-form-instance"><form/></xf:instance>
                      <xf:instance id="fr-language-instance"><lang>en</lang></xf:instance>
                      <xf:instance id="fr-fr-resources" xxf:readonly="true" xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
                        <resources><resource xml:lang="en"><detail><labels><errors>Errors</errors></labels></detail></resource></resources>
                      </xf:instance>
                    </xf:model>
                  </xh:head>
                  <xh:body>
                    <fr:dialog-process-editor id="test-process-editor-headers-avt"/>
                  </xh:body>
                </xh:html>
              )
            )

          withActionAndDoc(hostDoc) {
            val initConfig =
              ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
                """<processes><process name="send-multi">send(uri = "https://api.example.com/hook", method = "POST", headers = "X-Client: orbeon-fr\nX-User: {fr:username()}\nAuthorization: Bearer {fr:secret('crm-token')}")</process></processes>"""
              )
            val initCtx =
              ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
                """<form-context><secrets><item label="crm-token" value="crm-token"/></secrets></form-context>"""
              )

            hostDoc.withOutermostActionHandler {
              dispatch(
                name        = "fr-show-dialog",
                effectiveId = "test-process-editor-headers-avt",
                properties  = Map(
                  "config"       -> Some(initConfig),
                  "form-context" -> Some(initCtx),
                  "mode"         -> Some("single")
                )
              )
            }
            hostDoc.synchronizeAndRefresh()

            val comp   = ControlsIterator(hostDoc.controls.getCurrentControlTree).collectFirst { case c: XFormsComponentControl if c.staticControl.staticId == "test-process-editor-headers-avt" => c }.get
            val pModel = comp.nestedContainerOpt.get.models.find(_.getId == "model").get

            def headersParamElem: NodeInfo =
              (pModel.getDefaultInstance.rootElement / "process" / "step" / "param").find(_.attValue("name") == "headers").get

            def findHeadersAvtToggle =
              ControlsIterator(comp, includeSelf = false)
                .collectFirst {
                  case c: XFormsSingleNodeControl
                    if c.extensionAttributeValue(XFormsNames.CLASS_QNAME).exists(_.splitTo[Set]().contains("fr-process-avt-toggle")) &&
                       c.boundNodeOpt.exists(_.attValueOpt("name").contains("headers")) => c
                }
                .get

            // Toggle structured -> `{…}` AVT mode
            hostDoc.withOutermostActionHandler {
              dispatch(name = "DOMActivate", effectiveId = findHeadersAvtToggle.effectiveId)
            }
            hostDoc.synchronizeAndRefresh()

            assert(headersParamElem.attValue("avt-mode") == "true")
            assert(headersParamElem.stringValue == "X-Client: orbeon-fr\nX-User: {fr:username()}\nAuthorization: Bearer {fr:secret('crm-token')}")

            // The active AVT control for `headers` must be a multiline `<xf:textarea>` (not `<xf:input>`)
            val headersXpathComp =
              ControlsIterator(comp, includeSelf = false)
                .collectFirst {
                  case c: XFormsComponentControl
                    if c.isRelevant &&
                       c.staticControl.commonBinding.bindingElemId.contains("fr-xpath-completion") &&
                       c.boundNodeOpt.exists(_.attValueOpt("name").contains("headers")) => c
                }
                .get

            val innerTextareaOpt = ControlsIterator(headersXpathComp, includeSelf = false).collectFirst { case t: XFormsTextareaControl => t }
            val innerInputOpt    = ControlsIterator(headersXpathComp, includeSelf = false).collectFirst { case i: XFormsInputControl => i }
            assert(innerTextareaOpt.isDefined)
            assert(innerInputOpt.isEmpty)
            assert(innerTextareaOpt.get.getValue(EventCollector.Throw) == "X-Client: orbeon-fr\nX-User: {fr:username()}\nAuthorization: Bearer {fr:secret('crm-token')}")

            // Edit the multiline textarea value (modify a header and add another header)
            val editedHeaders = "X-Client: orbeon-updated\nX-User: {fr:username()}\nAuthorization: Bearer {fr:secret('crm-token')}\nX-Env: prod"
            setControlValue(innerTextareaOpt.get.effectiveId, editedHeaders)
            hostDoc.synchronizeAndRefresh()

            // Toggle `{…}` AVT mode -> structured mode
            hostDoc.withOutermostActionHandler {
              dispatch(name = "DOMActivate", effectiveId = findHeadersAvtToggle.effectiveId)
            }
            hostDoc.synchronizeAndRefresh()

            assert(headersParamElem.attValue("avt-mode") == "false")
            val rows = (headersParamElem / "header").toList
            assert(rows.size == 4)
            assert(rows(0).attValue("name") == "X-Client" && rows(0).attValue("type") == "text" && rows(0).attValue("value") == "orbeon-updated")
            assert(rows(1).attValue("name") == "X-User" && rows(1).attValue("type") == "formula" && rows(1).attValue("formula") == "fr:username()")
            assert(rows(2).attValue("name") == "Authorization" && rows(2).attValue("type") == "secret" && rows(2).attValue("secret-name") == "crm-token" && rows(2).attValue("secret-format") == "bearer")
            assert(rows(3).attValue("name") == "X-Env" && rows(3).attValue("type") == "text" && rows(3).attValue("value") == "prod")
          }
        }
      }

      it("should localize all action labels, tooltips, placeholders, and step validation alerts across all supported languages (#8314)") {
        val xblStream = ResourceManagerWrapper.instance.getContentAsStream("/xbl/orbeon/dialog-process-editor/dialog-process-editor.xbl")
        val xblDoc    =
          try TransformerUtils.readTinyTree(XPath.GlobalConfiguration, xblStream, "oxf:/xbl/orbeon/dialog-process-editor/dialog-process-editor.xbl", false, false)
          finally xblStream.close()

        val resourcesInstance = xblDoc.descendant("instance").find(_.attValue("id") == "orbeon-resources").get
        val resourcesByLang   = (resourcesInstance / "_" / "resource").map(r => r.attValue("*:lang") -> r).toMap

        val expectedLangs = Set(
          "ar", "ca", "da", "de", "en", "es", "fi", "fr", "hu", "it",
          "ja", "nl", "no", "pl", "ru", "pt", "sv", "tr", "zh-Hans", "zh-Hant"
        )
        assert(resourcesByLang.keySet == expectedLangs)

        val expectedActionNames = ProcessEditorParams.ActionDefinitions.map(_.name)
        val expectedPlaceholderKeys =
          Set("condition", "custom-param-name") ++
            ProcessEditorParams.ActionDefinitions.flatMap(_.params.map(_.placeholderKey)).filter(_.nonEmpty)
        val expectedStepActionKeys =
          List("move", "remove", "add-step", "group", "ungroup", "condition", "add-else", "remove-else")
        val expectedParamLabelKeys =
          List("parameter", "value", "name")
        val expectedStepAlerts: List[(String, List[String])] = List(
          "step-unknown-action"     -> List("{action}"),
          "step-self-process"       -> List("{process}"),
          "step-subprocess-params"  -> List("{action}"),
          "step-missing-required"   -> List("{action}", "{param}"),
          "step-missing-one-of"     -> List("{action}", "{params}"),
          "step-mutually-exclusive" -> List("{action}", "{params}"),
          "step-duplicate-param"    -> List("{action}", "{param}"),
          "step-unknown-param"      -> List("{action}", "{param}"),
          "list-and"                -> Nil
        )

        for ((lang, res) <- resourcesByLang) {
          // No `todo="true"` placeholders
          assert(res.descendant(*).forall(_.attValueOpt("todo").forall(_ != "true")), s"$lang has todo='true'")

          // Clear button label in action picker
          assert((res / "action-picker" / "clear").stringValue.nonAllBlank, s"$lang missing action-picker/clear")

          // All action labels (active and deprecated)
          val actionLabels = (res / "actions" / "action").map(a => a.attValue("name") -> a.stringValue).toMap
          for (actionName <- expectedActionNames)
            assert(actionLabels.get(actionName).exists(_.nonAllBlank), s"$lang missing action label for '$actionName'")

          // All step-row icon tooltips
          for (k <- expectedStepActionKeys)
            assert((res / "step-actions" / k).stringValue.nonAllBlank, s"$lang missing step-actions/$k")

          // All parameter summary fallback labels
          for (k <- expectedParamLabelKeys)
            assert((res / "param-labels" / k).stringValue.nonAllBlank, s"$lang missing param-labels/$k")

          // All prose placeholders
          for (k <- expectedPlaceholderKeys)
            assert((res / "placeholders" / k).stringValue.nonAllBlank, s"$lang missing placeholders/$k")

          // Repeat-at dropdown labels & positive-integer alert
          assert((res / "alerts" / "invalid-positive-integer").stringValue.nonAllBlank, s"$lang missing alerts/invalid-positive-integer")
          for (k <- List("label", "end", "start", "all", "index", "position"))
            assert((res / "repeat-at" / k).stringValue.nonAllBlank, s"$lang missing repeat-at/$k")

          // All step-level validation alert templates and substitution tokens
          for ((k, tokens) <- expectedStepAlerts) {
            val tmpl = (res / "alerts" / k).stringValue
            assert(tmpl.nonAllBlank, s"$lang missing alerts/$k")
            for (tok <- tokens)
              assert(tmpl.contains(tok), s"$lang alerts/$k missing token $tok: $tmpl")
          }
        }

        // Verify `actionStepAlertMessage` produces localized French messages
        val frRes        = resourcesByLang("fr")
        val enRes        = resourcesByLang("en")
        val emptyContext = ProcessEditorUI.xmlStringToMutableNodeInfoRootElem("<form-context/>")

        val config = ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
          """<processes>
            |  <process name="my-proc">
            |    control-setvalue(control-name = "c1", value = "'x'", at = "all", section-name = "s1")
            |    then send(method = "POST")
            |    then control-setvalue(control-name = "c1")
            |    then bogus-action(foo = "bar")
            |    then my-proc(a = "1")
            |    then require-uploads(a = "1")
            |    then save(draft = "true", draft = "false")
            |  </process>
            |</processes>""".stripMargin
        )
        val deserialized = ProcessEditorUI.deserializeProcesses(config)
        val steps        = ((deserialized child "process").head child "step").toList

        assert(
          ProcessEditorUI.actionStepAlertMessage(steps(0), frRes, emptyContext) ==
            """L’action « control-setvalue » ne peut pas spécifier à la fois "at" et "section-name""""
        )
        assert(
          ProcessEditorUI.actionStepAlertMessage(steps(0), enRes, emptyContext) ==
            """Action "control-setvalue" cannot specify both "at" and "section-name""""
        )
        assert(
          ProcessEditorUI.actionStepAlertMessage(steps(1), frRes, emptyContext) ==
            """L’action « send » requiert au moins l’un des paramètres suivants : "uri", "property""""
        )
        assert(
          ProcessEditorUI.actionStepAlertMessage(steps(2), frRes, emptyContext) ==
            """L’action « control-setvalue » requiert le paramètre « value »"""
        )
        assert(
          ProcessEditorUI.actionStepAlertMessage(steps(3), frRes, emptyContext) ==
            """Action ou sous-processus inconnu « bogus-action »"""
        )
        assert(
          ProcessEditorUI.actionStepAlertMessage(steps(4), frRes, emptyContext) ==
            """Le processus « my-proc » ne peut pas s’appeler lui-même"""
        )
        assert(
          ProcessEditorUI.actionStepAlertMessage(steps(5), frRes, emptyContext) ==
            """Le sous-processus « require-uploads » n’accepte pas de paramètres"""
        )
        val dupStep = ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
          """<step type="action" combinator="then" name="save"><param name="draft">true</param><param name="draft">false</param></step>"""
        )
        assert(
          ProcessEditorUI.actionStepAlertMessage(dupStep, frRes, emptyContext) ==
            """L’action « save » contient le paramètre « draft » en double"""
        )

        // End-to-end `<fr:dialog-process-editor>` in French
        withTestExternalContext { _ =>
          val hostDoc =
            setupDocument(
              NodeConversions.elemToOrbeonDom(
                <xh:html
                  xmlns:xh="http://www.w3.org/1999/xhtml"
                  xmlns:xf="http://www.w3.org/2002/xforms"
                  xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
                  <xh:head>
                    <xf:model id="fr-form-model" xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary" xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
                      <xf:instance id="fr-form-instance"><form/></xf:instance>
                      <xf:instance id="fr-language-instance"><lang>fr</lang></xf:instance>
                      <xf:instance id="fr-fr-resources" xxf:readonly="true" xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
                        <resources><resource xml:lang="fr"><detail><labels><errors>Erreurs</errors></labels></detail></resource></resources>
                      </xf:instance>
                    </xf:model>
                  </xh:head>
                  <xh:body>
                    <fr:dialog-process-editor id="test-process-editor-fr"/>
                  </xh:body>
                </xh:html>
              )
            )

          withActionAndDoc(hostDoc) {
            val initConfig =
              ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
                """<processes><process name="p-fr">if ("true()") then control-setvalue(control-name = "c1", value = "'x'", at = "all", section-name = "s1") then xf:dispatch(name = "my-ev", my-prop = "1")</process></processes>"""
              )

            hostDoc.withOutermostActionHandler {
              dispatch(
                name        = "fr-show-dialog",
                effectiveId = "test-process-editor-fr",
                properties  = Map(
                  "config" -> Some(initConfig),
                  "mode"   -> Some("single")
                )
              )
            }
            hostDoc.synchronizeAndRefresh()

            val comp = ControlsIterator(hostDoc.controls.getCurrentControlTree).collectFirst {
              case c: XFormsComponentControl if c.staticControl.staticId == "test-process-editor-fr" => c
            }.get

            val allControls        = ControlsIterator(comp, includeSelf = false).toList
            val singleNodeControls = allControls.collect { case c: XFormsSingleNodeControl => c }
            val valueControls      = allControls.collect { case c: XFormsValueControl => c }

            // Action row trigger displays localized French label
            assert(valueControls.exists(_.getValue(EventCollector.Throw) == "Définir la valeur d’un contrôle"))
            assert(valueControls.exists(_.getValue(EventCollector.Throw) == "XForms : Envoyer un événement"))

            // Condition input hint is localized (`appearance="xpath-completion"` is an XBL component control)
            val condInput = singleNodeControls.find(_.boundNodeOpt.exists(_.getLocalPart == "condition")).get
            assert(condInput.getHint(EventCollector.Throw).contains("Condition XPath"))

            // Custom parameter name hint is localized
            val customNameInput = singleNodeControls.find(c =>
              c.boundNodeOpt.exists(n => n.getLocalPart == "name" && n.parentOption.exists(_.attValueOpt("custom").contains("true")))
            ).get
            assert(customNameInput.getHint(EventCollector.Throw).contains("propriété"))

            // Parameter prose placeholder is localized (e.g. `control-setvalue` `value`)
            assert(allControls.exists(_.getHint(EventCollector.Throw).contains("Expression XPath (ex : 'valeur' ou $autre + 1)")))

            // `at` uses the localized repeat-at structured dropdown
            assert(
              allControls.collectFirst {
                case c: org.orbeon.oxf.xforms.control.controls.XFormsSelect1Control
                  if c.boundNodeOpt.exists(n => n.getLocalPart == "type" && n.parentOption.exists(_.localname == "at-item")) =>
                    c.getItemset(EventCollector.Throw).allItemsWithValueIterator(reverse = false).map(_._1.label.label).toList
              }.exists(_.contains("Toutes les itérations"))
            )

            // Step-level alert on `control-setvalue` with mutually exclusive `at` and `section-name` is localized
            val stepActionInputs = allControls.filter(_.staticControl.staticId == "fr-process-action-input")
            assert(
              stepActionInputs.exists(
                _.getAlert(EventCollector.Throw).contains(
                  """L’action « control-setvalue » ne peut pas spécifier à la fois "at" et "section-name""""
                )
              )
            )
          }
        }
      }
    }

    it("must report each empty container once in Error Summary and use minimal output appearance (#8312)") {
      withTestExternalContext { _ =>
        val hostDoc =
          setupDocument(
            NodeConversions.elemToOrbeonDom(
              <xh:html
                xmlns:xh="http://www.w3.org/1999/xhtml"
                xmlns:xf="http://www.w3.org/2002/xforms"
                xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
                <xh:head>
                  <xf:model id="fr-form-model" xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary" xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
                    <xf:instance id="fr-form-instance"><form/></xf:instance>
                    <xf:instance id="fr-language-instance"><lang>en</lang></xf:instance>
                    <xf:instance id="fr-fr-resources" xxf:readonly="true" xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
                      <resources><resource xml:lang="en"><detail><labels><errors>Errors</errors></labels></detail></resource></resources>
                    </xf:instance>
                  </xf:model>
                </xh:head>
                <xh:body>
                  <fr:dialog-process-editor id="test-process-editor-empty-containers"/>
                </xh:body>
              </xh:html>
            )
          )

        withActionAndDoc(hostDoc) {
          val initConfig =
            ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
              """<processes><process name="p1">(save) then if ("true()") then save else save</process></processes>"""
            )

          hostDoc.withOutermostActionHandler {
            dispatch(
              name        = "fr-show-dialog",
              effectiveId = "test-process-editor-empty-containers",
              properties  = Map(
                "config" -> Some(initConfig),
                "mode"   -> Some("single")
              )
            )
          }
          hostDoc.synchronizeAndRefresh()

          val comp = ControlsIterator(hostDoc.controls.getCurrentControlTree).collectFirst {
            case c: XFormsComponentControl if c.staticControl.staticId == "test-process-editor-empty-containers" => c
          }.get

          // Empty out the `group`, `if` (`then`), and `else` containers by deleting their child action steps
          val procModel    = comp.nestedContainerOpt.get.models.head
          val procInstance = procModel.defaultInstanceOpt.get
          val actionSteps  = (procInstance.rootElement descendant "step").filter(_.attValueOpt("type").contains("action")).toList
          assert(actionSteps.size == 3)

          hostDoc.withOutermostActionHandler {
            delete(actionSteps)
          }
          hostDoc.synchronizeAndRefresh()

          // Trigger Apply so the dialog controls are marked visited and Error Summary lists all errors
          val saveTrigger = ControlsIterator(comp, includeSelf = false)
            .find(_.staticControl.staticId == "fr-save-trigger")
            .get

          hostDoc.withOutermostActionHandler {
            dispatch(name = "DOMActivate", effectiveId = saveTrigger.effectiveId)
          }
          hostDoc.synchronizeAndRefresh()

          val errorSummaryComp = ControlsIterator(comp, includeSelf = false).collectFirst {
            case c: XFormsComponentControl if c.staticControl.staticId == "error-summary" => c
          }.get
          val errorsInstance = errorSummaryComp.nestedContainerOpt.get.findInstance("fr-errors-instance").get
          val errors = (errorsInstance.rootElement / "error").toList

          // Exactly one error per empty container (`group`, `if`/`then`, `else`) — no duplicates
          assert(errors.size == 3)
          assert(errors.forall(_.attValue("label") == "Process definition"))
          assert(errors.forall(_.attValue("alert") == "At least one step is required"))

          // Every relevant `.fr-process-container-alert` output uses `appearance="minimal"` so it doesn't render a `.xforms-field` box
          val containerAlertOutputs = ControlsIterator(comp, includeSelf = false).collect {
            case o: XFormsOutputControl
                if o.isRelevant &&
                  o.extensionAttributeValue(XFormsNames.CLASS_QNAME).exists(_.splitTo[Set]().contains("fr-process-container-alert")) =>
              o
          }.toList
          assert(containerAlertOutputs.size == 3)
          assert(containerAlertOutputs.forall(_.appearances.contains(XFormsNames.XFORMS_MINIMAL_APPEARANCE_QNAME)))
        }
      }
    }

    it("must insert inside an empty `group` or `if` (`then`) when clicking `+`, and as a sibling once non-empty (#8311)") {
      withTestExternalContext { _ =>
        val hostDoc =
          setupDocument(
            NodeConversions.elemToOrbeonDom(
              <xh:html
                xmlns:xh="http://www.w3.org/1999/xhtml"
                xmlns:xf="http://www.w3.org/2002/xforms"
                xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
                <xh:head>
                  <xf:model id="fr-form-model" xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary" xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
                    <xf:instance id="fr-form-instance"><form/></xf:instance>
                    <xf:instance id="fr-language-instance"><lang>en</lang></xf:instance>
                    <xf:instance id="fr-fr-resources" xxf:readonly="true" xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
                      <resources><resource xml:lang="en"><detail><labels><errors>Errors</errors></labels></detail></resource></resources>
                    </xf:instance>
                  </xf:model>
                </xh:head>
                <xh:body>
                  <fr:dialog-process-editor id="test-process-editor-add-into-empty"/>
                </xh:body>
              </xh:html>
            )
          )

        withActionAndDoc(hostDoc) {
          val initConfig =
            ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
              """<processes><process name="p1">(save) then if ("true()") then save else save</process></processes>"""
            )

          hostDoc.withOutermostActionHandler {
            dispatch(
              name        = "fr-show-dialog",
              effectiveId = "test-process-editor-add-into-empty",
              properties  = Map(
                "config" -> Some(initConfig),
                "mode"   -> Some("single")
              )
            )
          }
          hostDoc.synchronizeAndRefresh()

          val comp = ControlsIterator(hostDoc.controls.getCurrentControlTree).collectFirst {
            case c: XFormsComponentControl if c.staticControl.staticId == "test-process-editor-add-into-empty" => c
          }.get

          val procModel    = comp.nestedContainerOpt.get.models.head
          val procInstance = procModel.defaultInstanceOpt.get
          def procElem     = (procInstance.rootElement / "process").head

          def buttonsByClass(cls: String) =
            ControlsIterator(comp, includeSelf = false).collect {
              case c: XFormsSingleNodeControl
                  if c.isRelevant &&
                    c.extensionAttributeValue(XFormsNames.CLASS_QNAME).exists(_.splitTo[Set]().contains(cls)) =>
                c
            }.toList

          def clickButtonFor(cls: String, node: NodeInfo): Unit = {
            val trigger = buttonsByClass(cls).find(_.bindingContext.singleNodeOpt.exists(_ isSameNodeInfo node)).get
            hostDoc.withOutermostActionHandler {
              dispatch(name = "DOMActivate", effectiveId = trigger.effectiveId)
            }
            hostDoc.synchronizeAndRefresh()
          }

          val groupStep = (procElem / "step").head
          val condStep  = (procElem / "step")(1)
          val elseElem  = (condStep / "else").head

          // Remove the sole step inside each container via the UI `-` button
          clickButtonFor("fr-process-btn-remove", (groupStep / "step").head)
          clickButtonFor("fr-process-btn-remove", (condStep / "then" / "step").head)
          clickButtonFor("fr-process-btn-remove", (elseElem / "step").head)

          assert((groupStep / "step").isEmpty)
          assert((condStep / "then" / "step").isEmpty)
          assert((elseElem / "step").isEmpty)
          assert((procElem / "step").size == 2)

          // Clicking `+` on empty `group`, empty `if`, and empty `else` inserts a step inside each container
          clickButtonFor("fr-process-btn-add", groupStep)
          assert((groupStep / "step").size == 1)
          assert((procElem / "step").size == 2)

          clickButtonFor("fr-process-btn-add", condStep)
          assert((condStep / "then" / "step").size == 1)
          assert((procElem / "step").size == 2)

          clickButtonFor("fr-process-btn-add", elseElem)
          assert((elseElem / "step").size == 1)
          assert((procElem / "step").size == 2)

          // Clicking `+` on non-empty `group` and `if` inserts a sibling after the block; `else` still appends inside `else`
          clickButtonFor("fr-process-btn-add", groupStep)
          assert((groupStep / "step").size == 1)
          assert((procElem / "step").size == 3)
          assert((procElem / "step")(1).attValue("type") == "action")

          clickButtonFor("fr-process-btn-add", condStep)
          assert((condStep / "then" / "step").size == 1)
          assert((procElem / "step").size == 4)
          assert((procElem / "step")(3).attValue("type") == "action")

          clickButtonFor("fr-process-btn-add", elseElem)
          assert((elseElem / "step").size == 2)
          assert((procElem / "step").size == 4)
        }
      }
    }

    describe("Structured repeat-aware `at` parameter") {

      it("should parse, validate, default to `end`, and align `at` tokens with ancestor repeats") {
        // Multi-token validation
        assert(ProcessEditorParams.isValidRepeatAtLiteral("end"))
        assert(ProcessEditorParams.isValidRepeatAtLiteral("start"))
        assert(ProcessEditorParams.isValidRepeatAtLiteral("all"))
        assert(ProcessEditorParams.isValidRepeatAtLiteral("2"))
        assert(ProcessEditorParams.isValidRepeatAtLiteral("1 end"))
        assert(ProcessEditorParams.isValidRepeatAtLiteral("all 2 start"))
        assert(! ProcessEditorParams.isValidRepeatAtLiteral(""))
        assert(! ProcessEditorParams.isValidRepeatAtLiteral("0"))
        assert(! ProcessEditorParams.isValidRepeatAtLiteral("-1"))
        assert(! ProcessEditorParams.isValidRepeatAtLiteral("1 bogus"))

        // AVT mode detection
        assert(! ProcessEditorParams.shouldStartInAvtMode("control-setvalue", "at", "end"))
        assert(! ProcessEditorParams.shouldStartInAvtMode("control-setvalue", "at", "1 end"))
        assert(ProcessEditorParams.shouldStartInAvtMode("control-setvalue", "at", "{$row}"))
        assert(ProcessEditorParams.shouldStartInAvtMode("control-setvalue", "at", "1 {$col}"))
        assert(ProcessEditorParams.shouldStartInAvtMode("control-setvalue", "at", "bogus"))
        assert(ProcessEditorParams.shouldStartInAvtMode("control-setvalue", "at", ""))

        val formContext = ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
          """<form-context has-doc-context="true">
            |  <controls>
            |    <item label="Plain (plain)" value="plain" ancestor-repeats=""/>
            |    <item label="Item Name (item-name)" value="item-name" ancestor-repeats="items-repeat"/>
            |    <item label="Sub Value (sub-val)" value="sub-val" ancestor-repeats="outer-repeat inner-repeat"/>
            |  </controls>
            |  <repeats>
            |    <item label="Items (items-repeat)" value="items-repeat" ancestor-repeats=""/>
            |    <item label="Outer (outer-repeat)" value="outer-repeat" ancestor-repeats=""/>
            |    <item label="Inner (inner-repeat)" value="inner-repeat" ancestor-repeats="outer-repeat"/>
            |  </repeats>
            |</form-context>""".stripMargin
        )

        // Default template uses `end` and creates one `<at-item>` per enclosing repeat
        val defaultSingle = ProcessEditorUI.singleParamTemplateXml("control-setvalue", "at")
        assert((defaultSingle / "at-item").map(n => (n.attValue("repeat"), n.attValue("type"), n.attValue("index"))).toList == List(("", "end", "1")))

        val defaultNested = ProcessEditorUI.singleParamTemplateXml("control-setvalue", "at", "sub-val", formContext)
        assert(
          (defaultNested / "at-item").map(n => (n.attValue("repeat"), n.attValue("type"), n.attValue("index"))).toList ==
            List(("outer-repeat", "end", "1"), ("inner-repeat", "end", "1"))
        )
        assert(ProcessEditorUI.serializeRepeatAtParam(defaultNested) == "end end")

        // Runtime-consistent padding when fewer tokens are provided for nested repeats
        val paddedAll = ProcessEditorUI.repeatAtItemsXml("sub-val", "all", formContext)
        assert(
          (paddedAll / "at-item").map(n => (n.attValue("repeat"), n.attValue("type"))).toList ==
            List(("outer-repeat", "all"), ("inner-repeat", "all"))
        )

        val paddedStart = ProcessEditorUI.repeatAtItemsXml("sub-val", "start", formContext)
        assert(
          (paddedStart / "at-item").map(n => (n.attValue("repeat"), n.attValue("type"))).toList ==
            List(("outer-repeat", "end"), ("inner-repeat", "start"))
        )

        // Exact mapping for 2 tokens on 2 nested repeats (regardless of parameter order in process string)
        val nestedXml = ProcessEditorUI.processStringToXml(
          """control-setvalue(at = "2 start", control-name = "sub-val", value = "'x'")""",
          formContext
        )
        val atParam = (nestedXml / "step" / "param").find(_.attValue("name") == "at").get
        assert(atParam.attValue("avt-mode") == "false")
        assert(
          (atParam / "at-item").map(n => (n.attValue("repeat"), n.attValue("type"), n.attValue("index"))).toList ==
            List(("outer-repeat", "index", "2"), ("inner-repeat", "start", "1"))
        )
        assert(ProcessEditorUI.xmlToProcessString(nestedXml) == """control-setvalue(control-name = "sub-val", value = "'x'", at = "2 start")""")

        // Known non-repeating control collapses extra tokens to a single slot
        val plainItems = ProcessEditorUI.repeatAtItemsXml("plain", "2 start", formContext)
        assert((plainItems / "at-item").map(n => (n.attValue("repeat"), n.attValue("type"))).toList == List(("", "start")))

        // Dynamic/AVT control name or no form context preserves all tokens losslessly
        val avtCtrlItems = ProcessEditorUI.repeatAtItemsXml("{'foo'}", "2 start", formContext)
        assert(
          (avtCtrlItems / "at-item").map(n => (n.attValue("repeat"), n.attValue("type"), n.attValue("index"))).toList ==
            List(("", "index", "2"), ("", "start", "1"))
        )
      }

      it("should sync `at` repeat rows on `control-name` change, validate positive index, and round-trip AVT and Code modes") {
        withTestExternalContext { _ =>
          val hostDoc =
            setupDocument(
              NodeConversions.elemToOrbeonDom(
                <xh:html
                  xmlns:xh="http://www.w3.org/1999/xhtml"
                  xmlns:xf="http://www.w3.org/2002/xforms"
                  xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
                  <xh:head>
                    <xf:model id="fr-form-model" xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary" xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
                      <xf:instance id="fr-form-instance"><form/></xf:instance>
                      <xf:instance id="fr-language-instance"><lang>en</lang></xf:instance>
                      <xf:instance id="fr-fr-resources" xxf:readonly="true" xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
                        <resources><resource xml:lang="en"><detail><labels><errors>Errors</errors></labels></detail></resource></resources>
                      </xf:instance>
                    </xf:model>
                  </xh:head>
                  <xh:body>
                    <fr:dialog-process-editor id="test-process-editor-repeat-at"/>
                  </xh:body>
                </xh:html>
              )
            )

          withActionAndDoc(hostDoc) {
            val initConfig =
              ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
                """<processes><process name="set-nested">control-setvalue(control-name = "sub-val", value = "'hello'", at = "2 start")</process></processes>"""
              )
            val initCtx =
              ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
                """<form-context has-doc-context="true">
                  |  <controls>
                  |    <item label="Plain (plain)" value="plain" ancestor-repeats=""/>
                  |    <item label="Item Name (item-name)" value="item-name" ancestor-repeats="items-repeat"/>
                  |    <item label="Sub Value (sub-val)" value="sub-val" ancestor-repeats="outer-repeat inner-repeat"/>
                  |  </controls>
                  |  <repeats>
                  |    <item label="Items (items-repeat)" value="items-repeat" ancestor-repeats=""/>
                  |    <item label="Outer (outer-repeat)" value="outer-repeat" ancestor-repeats=""/>
                  |    <item label="Inner (inner-repeat)" value="inner-repeat" ancestor-repeats="outer-repeat"/>
                  |  </repeats>
                  |</form-context>""".stripMargin
              )

            hostDoc.withOutermostActionHandler {
              dispatch(
                name        = "fr-show-dialog",
                effectiveId = "test-process-editor-repeat-at",
                properties  = Map(
                  "config"       -> Some(initConfig),
                  "form-context" -> Some(initCtx),
                  "mode"         -> Some("single")
                )
              )
            }
            hostDoc.synchronizeAndRefresh()

            val comp   = ControlsIterator(hostDoc.controls.getCurrentControlTree).collectFirst { case c: XFormsComponentControl if c.staticControl.staticId == "test-process-editor-repeat-at" => c }.get
            val pModel = comp.nestedContainerOpt.get.models.find(_.getId == "model").get

            def atParamElem: NodeInfo =
              (pModel.getDefaultInstance.rootElement / "process" / "step" / "param").find(_.attValue("name") == "at").get

            // Initially loaded as 2 repeat-aware `<at-item>` rows
            assert(atParamElem.attValue("avt-mode") == "false")
            assert(
              (atParamElem / "at-item").map(n => (n.attValue("repeat"), n.attValue("type"), n.attValue("index"))).toList ==
                List(("outer-repeat", "index", "2"), ("inner-repeat", "start", "1"))
            )

            // Both repeat labels are rendered when there are multiple nested repeats
            val repeatLabels =
              ControlsIterator(comp, includeSelf = false)
                .collect {
                  case c: XFormsOutputControl
                    if c.extensionAttributeValue(XFormsNames.CLASS_QNAME).exists(_.splitTo[Set]().contains("fr-process-repeat-at-label")) && c.isRelevant =>
                      c.getValue(EventCollector.Throw)
                }
                .toList
            assert(repeatLabels == List("Outer (outer-repeat):", "Inner (inner-repeat):"))

            // Invalid index (`0`) is flagged on the `@index` input
            val indexInput =
              ControlsIterator(comp, includeSelf = false)
                .collectFirst {
                  case c: XFormsInputControl
                    if c.extensionAttributeValue(XFormsNames.CLASS_QNAME).exists(_.splitTo[Set]().contains("fr-process-repeat-at-index")) && c.isRelevant => c
                }
                .get
            hostDoc.withOutermostActionHandler {
              setvalue(Seq(indexInput.boundNodeOpt.get), "0")
            }
            hostDoc.synchronizeAndRefresh()
            assert(! indexInput.isValid)
            assert(indexInput.getAlert(EventCollector.Throw).contains("Must be a positive integer"))

            // Restore valid positive integer
            hostDoc.withOutermostActionHandler {
              setvalue(Seq(indexInput.boundNodeOpt.get), "3")
            }
            hostDoc.synchronizeAndRefresh()
            assert(indexInput.isValid)

            // Toggle `{…}` AVT mode ON -> serializes to `3 start`
            def findAtAvtToggle =
              ControlsIterator(comp, includeSelf = false)
                .collectFirst {
                  case c: XFormsSingleNodeControl
                    if c.extensionAttributeValue(XFormsNames.CLASS_QNAME).exists(_.splitTo[Set]().contains("fr-process-avt-toggle")) &&
                       c.boundNodeOpt.exists(_.attValueOpt("name").contains("at")) => c
                }
                .get

            hostDoc.withOutermostActionHandler {
              dispatch(name = "DOMActivate", effectiveId = findAtAvtToggle.effectiveId)
            }
            hostDoc.synchronizeAndRefresh()
            assert(atParamElem.attValue("avt-mode") == "true")
            assert((atParamElem / "at-item").isEmpty)
            assert(atParamElem.stringValue == "3 start")

            // Toggle `{…}` AVT mode OFF -> parses back into 2 structured `<at-item>` rows
            hostDoc.withOutermostActionHandler {
              dispatch(name = "DOMActivate", effectiveId = findAtAvtToggle.effectiveId)
            }
            hostDoc.synchronizeAndRefresh()
            assert(atParamElem.attValue("avt-mode") == "false")
            assert(
              (atParamElem / "at-item").map(n => (n.attValue("repeat"), n.attValue("type"), n.attValue("index"))).toList ==
                List(("outer-repeat", "index", "3"), ("inner-repeat", "start", "1"))
            )

            // Change `control-name` from 2-repeat `sub-val` to 1-repeat `item-name` -> `at-item`s sync to 1 row
            val ctrlSelectComp =
              ControlsIterator(comp, includeSelf = false)
                .collectFirst {
                  case c: XFormsComponentControl
                    if c.staticControl.commonBinding.bindingElemId.contains("fr-dropdown-select1-search") &&
                       c.boundNodeOpt.exists(_.attValueOpt("name").contains("control-name")) => c
                }
                .get

            hostDoc.withOutermostActionHandler {
              setvalue(Seq(ctrlSelectComp.boundNodeOpt.get), "item-name")
            }
            hostDoc.synchronizeAndRefresh()
            assert(
              (atParamElem / "at-item").map(n => (n.attValue("repeat"), n.attValue("type"))).toList ==
                List(("items-repeat", "start"))
            )

            // Change `control-name` from 1-repeat `item-name` to non-repeating `plain` -> single unlabeled slot
            hostDoc.withOutermostActionHandler {
              setvalue(Seq(ctrlSelectComp.boundNodeOpt.get), "plain")
            }
            hostDoc.synchronizeAndRefresh()
            assert(
              (atParamElem / "at-item").map(n => (n.attValue("repeat"), n.attValue("type"))).toList ==
                List(("", "start"))
            )

            // Change `control-name` back to 2-repeat `sub-val` -> expands to 2 repeat rows with left-padded `end`
            hostDoc.withOutermostActionHandler {
              setvalue(Seq(ctrlSelectComp.boundNodeOpt.get), "sub-val")
            }
            hostDoc.synchronizeAndRefresh()
            assert(
              (atParamElem / "at-item").map(n => (n.attValue("repeat"), n.attValue("type"))).toList ==
                List(("outer-repeat", "end"), ("inner-repeat", "start"))
            )

            // Switch Visual -> Code -> Visual preserves repeat-aware `<at-item>`
            val codeBtn   = ControlsIterator(comp, includeSelf = false).find(_.getLabel(EventCollector.Throw).contains("Code")).get
            val visualBtn = ControlsIterator(comp, includeSelf = false).find(_.getLabel(EventCollector.Throw).contains("Visual")).get

            hostDoc.withOutermostActionHandler {
              dispatch(name = "DOMActivate", effectiveId = codeBtn.effectiveId)
            }
            val codeText = (pModel.getDefaultInstance.rootElement / "process" / "_text").stringValue
            assert(codeText == """control-setvalue(control-name = "sub-val", value = "'hello'", at = "end start")""")

            hostDoc.withOutermostActionHandler {
              dispatch(name = "DOMActivate", effectiveId = visualBtn.effectiveId)
            }
            assert(
              (atParamElem / "at-item").map(n => (n.attValue("repeat"), n.attValue("type"))).toList ==
                List(("outer-repeat", "end"), ("inner-repeat", "start"))
            )
          }
        }
      }
    }
  }
}
