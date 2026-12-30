package org.orbeon.oxf.fr

import cats.syntax.option.*
import org.orbeon.oxf.fr.process.FormRunnerActionApi
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, XFormsSupport}
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.util.{IndentedLogger, LoggerFactory}
import org.orbeon.oxf.xforms.control.Controls.ControlsIterator
import org.orbeon.oxf.xforms.control.{Focus, XFormsComponentControl, XFormsControl, XFormsValueControl}
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.oxf.xforms.function.XFormsFunction
import org.scalatest.funspec.AnyFunSpecLike


class SectionTemplatesTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport
     with XFormsSupport {

  private val Logger = LoggerFactory.createLogger(classOf[SectionTemplatesTest])

  describe("#7492: form with repeated section templates with dependent values") {

    it("must update the top-level and section template controls when the workflow stage changes") {
      assume(Version.isPE) // cross-model dependency analysis requires PE

      val (processorService, Some(xfcd), _) =
        runFormRunner("issue", "7492", "new")

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, xfcd) {
          for (workflowStage <- List("approved", "rejected")) {
            FormRunner.documentWorkflowStage = workflowStage.some
            xfcd.synchronizeAndRefresh()

            assert(
              resolveObject[XFormsValueControl](
                staticOrAbsoluteId = "top-level-current-workflow-stage-control"
              ).get.getValue(EventCollector.Throw) == workflowStage
            )

            for (index <- 1 to 2)
              assert(
                resolveObjectInsideComponent[XFormsValueControl](
                  componentStaticOrAbsoluteId = "my-repeated-workflow-stage-section-content-control",
                  targetStaticOrAbsoluteId    = "current-workflow-stage-control",
                  targetIndexes               = List(index)
                ).get.getValue(EventCollector.Throw) == workflowStage
              )
          }
        }
      }
    }
  }

  describe("#7427: Section templates: value dependencies") {

    it("must update control values in all top-level and section template dependencies") {
      assume(Version.isPE) // cross-model dependency analysis requires PE

      val (processorService, Some(xfcd), _) =
        runFormRunner("issue", "7427", "new")

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, xfcd) {

          implicit val fnCtx: XFormsFunction.Context = XFormsFunction.Context(xfcd)
          implicit val logger: IndentedLogger        = new IndentedLogger(Logger)

          locally {

            val Sections =
              List(
                None,
                s"issue-7427-s2".some,
                s"issue-7427-s3".some,
                None,
              )

            for ((sectionNameOpt, sectionIndex0) <- Sections.zipWithIndex) {

              val sectionIndex1 = sectionIndex0 + 1
              val controlName   = s"s$sectionIndex1-in"
              val valueToSet    = s"v$sectionIndex1"

              document.withOutermostActionHandler {
                FormRunnerActionApi.controlSetvalue(
                  controlName    = controlName,
                  valueExpr      = s"'$valueToSet'",
                  sectionNameOpt = sectionNameOpt,
                  atOpt          = None,
                )
              }

              val TopLevelControls =
                List(
                  s"s1-s$sectionIndex1-out-control",
                  s"s4-s$sectionIndex1-out-control",
                )

              for (topLevelControlStaticId <- TopLevelControls)
                assert(
                  resolveObject[XFormsValueControl]( // TODO: would be good to have Form Runner API for that
                    staticOrAbsoluteId = topLevelControlStaticId
                  ).get.getValue(EventCollector.Throw) == valueToSet
                )

              val NestedControls =
                List(
                  "issue-7427-s2-content-control" -> s"s2-s$sectionIndex1-out-control",
                  "issue-7427-s3-content-control" -> s"s3-s$sectionIndex1-out-control"
                )

              for ((sectionTemplateComponentStaticId, controlStaticId) <- NestedControls)
                assert(
                  resolveObjectInsideComponent[XFormsValueControl]( // TODO: would be good to have Form Runner API for that
                    componentStaticOrAbsoluteId = sectionTemplateComponentStaticId,
                    targetStaticOrAbsoluteId    = controlStaticId,
                    targetIndexes               = Nil
                  ).get.getValue(EventCollector.Throw) == valueToSet
                )
            }
          }
        }
      }
    }
  }

  describe("#7905: Section template readonly propagation") {

    it("must make controls inside a section template readonly when the enclosing section is readonly") {
      assume(Version.isPE)

      val (processorService, Some(xfcd), _) =
        runFormRunner("issue", "7905", "new")

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, xfcd) {

          val readonlyControl =
            resolveObjectInsideComponent[XFormsValueControl](
              componentStaticOrAbsoluteId = "section-readonly-content-control",
              targetStaticOrAbsoluteId    = "text-field-control"
            ).get

          val editableControl =
            resolveObjectInsideComponent[XFormsValueControl](
              componentStaticOrAbsoluteId = "section-editable-content-control",
              targetStaticOrAbsoluteId    = "text-field-control"
            ).get

          assert(readonlyControl.isReadonly)
          assert(!editableControl.isReadonly)
        }
      }
    }
  }

  describe("`<fr:if>` in section template actions") {

    it("must execute all `<fr:if>` branches and continuations inside a section template") {

      val (processorService, Some(xfcd), _) =
        runFormRunner("tests", "section-template-actions", "new")

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, xfcd) {

          def resolveInSection(staticId: String): XFormsValueControl =
            resolveObjectInsideComponent[XFormsValueControl](
              componentStaticOrAbsoluteId = "my-section-content-control",
              targetStaticOrAbsoluteId    = staticId
            ).get

          val choiceControl  = resolveInSection("choice-control")
          val outControl     = resolveInSection("out-control")
          val afterIfControl = resolveInSection("after-if-control")

          List(
            ("1", "one", "done-1"),
            ("2", "two", "done-2"),
            ("3", "",    "done-3")
          ).foreach { case (choice, expectedOut, expectedAfterIf) =>
            setControlValueWithEventSearchNested(choiceControl.effectiveId, choice)
            assert(outControl.getValue(EventCollector.Throw) == expectedOut)
            assert(afterIfControl.getValue(EventCollector.Throw) == expectedAfterIf)
          }
        }
      }
    }
  }

  describe("`<fr:control-setvalue>` and `<fr:control-clear>` with `section-name`") {

    it("must target controls inside the specified section template instance") {

      val (processorService, Some(xfcd), _) =
        runFormRunner("tests", "section-template-setvalue", "new")

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, xfcd) {

          def valueInSection(componentStaticId: String, controlStaticId: String): String =
            resolveObjectInsideComponent[XFormsValueControl](
              componentStaticOrAbsoluteId = componentStaticId,
              targetStaticOrAbsoluteId    = controlStaticId
            ).get.getValue(EventCollector.Throw)

          assert(valueInSection("my-section-1-content-control", "first-name-control") == "Alice")
          assert(valueInSection("my-section-1-content-control", "last-name-control")  == "Smith")
          assert(valueInSection("my-section-2-content-control", "first-name-control") == "Bob")
          assert(valueInSection("my-section-2-content-control", "last-name-control")  == "")
        }
      }
    }
  }

  describe("`<fr:repeat-*>` actions in section template") {

    it("must add, remove, and clear iterations of a repeated grid inside a section template") {

      val (processorService, Some(xfcd), _) =
        runFormRunner("tests", "section-template-repeat-actions", "new")

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, xfcd) {

          def repControlExists(index: Int): Boolean =
            resolveObjectInsideComponent[XFormsValueControl](
              componentStaticOrAbsoluteId = "my-section-content-control",
              targetStaticOrAbsoluteId    = "rep-control-control",
              targetIndexes               = List(index)
            ).isDefined

          val choiceControl =
            resolveObjectInsideComponent[XFormsValueControl](
              componentStaticOrAbsoluteId = "my-section-content-control",
              targetStaticOrAbsoluteId    = "choice-control"
            ).get

          assert(repControlExists(1))
          assert(! repControlExists(2))

          setControlValueWithEventSearchNested(choiceControl.effectiveId, "add")
          assert(repControlExists(2))

          setControlValueWithEventSearchNested(choiceControl.effectiveId, "remove")
          assert(! repControlExists(2))
          assert(repControlExists(1))

          setControlValueWithEventSearchNested(choiceControl.effectiveId, "clear")
          assert(! repControlExists(1))
        }
      }
    }
  }

  describe("#7506: repeated section templates with iteration removal") {

    it("must add, clear, and remove first and last repetitions without crashing, including nested repeated grids and focus") {
      assume(Version.isPE)

      val (processorService, Some(xfcd), _) =
        runFormRunner("issue", "7506", "new")

      withTestExternalContext { implicit ec =>
        withFormRunnerDocument(processorService, xfcd) {

          val addressSectionId   = "repeated-address-section-section"
          val addressComponentId = "repeated-address-section-content-control"

          def addressSection: XFormsControl =
            resolveObject[XFormsControl](addressSectionId).get

          def addressIterationExists(sectionIndex: Int): Boolean =
            resolveObject[XFormsComponentControl](addressComponentId, indexes = List(sectionIndex)).isDefined

          def cityControl(sectionIndex: Int): XFormsValueControl =
            resolveObjectInsideComponent[XFormsValueControl](
              componentStaticOrAbsoluteId = addressComponentId,
              componentIndexes            = List(sectionIndex),
              targetStaticOrAbsoluteId    = "city-control"
            ).get

          def phonesGrid(sectionIndex: Int): XFormsControl =
            resolveObjectInsideComponent[XFormsControl](
              componentStaticOrAbsoluteId = addressComponentId,
              componentIndexes            = List(sectionIndex),
              targetStaticOrAbsoluteId    = "phones-grid-grid"
            ).get

          def phoneControl(sectionIndex: Int, phoneIndex: Int): XFormsValueControl =
            resolveObjectInsideComponent[XFormsValueControl](
              componentStaticOrAbsoluteId = addressComponentId,
              componentIndexes            = List(sectionIndex),
              targetStaticOrAbsoluteId    = "phone-control",
              targetIndexes               = List(sectionIndex, phoneIndex)
            ).get

          // Populate iteration 1 with two phone rows
          setControlValueWithEventSearchNested(cityControl(1).effectiveId, "Portland")
          setControlValueWithEventSearchNested(phoneControl(1, 1).effectiveId, "503-0001")
          performGridAction(phonesGrid(1), "fr-insert-below", row = 1.some)
          separateClientEvents()
          setControlValueWithEventSearchNested(phoneControl(1, 2).effectiveId, "503-0002")

          // Insert iteration 2 and populate
          performSectionAction(addressSection, "fr-insert-below", row = 1.some)
          separateClientEvents()
          setControlValueWithEventSearchNested(cityControl(2).effectiveId, "Seattle")
          setControlValueWithEventSearchNested(phoneControl(2, 1).effectiveId, "206-0001")

          // Insert iteration 3 and populate
          performSectionAction(addressSection, "fr-insert-below", row = 2.some)
          separateClientEvents()
          setControlValueWithEventSearchNested(cityControl(3).effectiveId, "Eugene")
          setControlValueWithEventSearchNested(phoneControl(3, 1).effectiveId, "541-0001")

          // Focus a control inside iteration 1 before removing iteration 1 (3 -> 2)
          document.withOutermostActionHandler {
            Focus.focusWithEvents(cityControl(1))
          }
          separateClientEvents()

          performSectionAction(addressSection, "fr-remove", row = 1.some)
          separateClientEvents()

          assert(! addressIterationExists(3))
          assert(cityControl(1).getValue(EventCollector.Throw) == "Seattle")
          assert(phoneControl(1, 1).getValue(EventCollector.Throw) == "206-0001")
          assert(cityControl(2).getValue(EventCollector.Throw) == "Eugene")
          assert(phoneControl(2, 1).getValue(EventCollector.Throw) == "541-0001")

          // Remove last iteration (2 -> 1) with focus inside removed iteration 2
          document.withOutermostActionHandler {
            Focus.focusWithEvents(cityControl(2))
          }
          separateClientEvents()

          performSectionAction(addressSection, "fr-remove", row = 2.some)
          separateClientEvents()

          assert(! addressIterationExists(2))
          assert(cityControl(1).getValue(EventCollector.Throw) == "Seattle")
          assert(phoneControl(1, 1).getValue(EventCollector.Throw) == "206-0001")

          // Insert iteration 2, clear iteration 1 (`fr-clear`), then remove iteration 1 (`fr-remove`)
          performSectionAction(addressSection, "fr-insert-below", row = 1.some)
          separateClientEvents()
          setControlValueWithEventSearchNested(cityControl(2).effectiveId, "Boise")

          performSectionAction(addressSection, "fr-clear", row = 1.some)
          separateClientEvents()
          assert(cityControl(1).getValue(EventCollector.Throw) == "")
          assert(cityControl(2).getValue(EventCollector.Throw) == "Boise")

          performSectionAction(addressSection, "fr-remove", row = 1.some)
          separateClientEvents()
          assert(! addressIterationExists(2))
          assert(cityControl(1).getValue(EventCollector.Throw) == "Boise")
        }
      }
    }

    it("must handle cross-model dependencies and destroy nested models when all repetitions are removed (1 -> 0 -> 1)") {
      assume(Version.isPE)

      val (processorService, Some(xfcd), _) =
        runFormRunner("issue", "7506", "new")

      withTestExternalContext { implicit ec =>
        withFormRunnerDocument(processorService, xfcd) {

          val depSectionId   = "optional-dep-section-section"
          val depComponentId = "optional-dep-section-content-control"

          def depSection: XFormsControl =
            resolveObject[XFormsControl](depSectionId).get

          def depIterationExists(sectionIndex: Int): Boolean =
            resolveObject[XFormsComponentControl](depComponentId, indexes = List(sectionIndex)).isDefined

          def depModelCount: Int =
            xfcd.allModels.count(_.getId == "dep-section-model")

          def noteControl(sectionIndex: Int): XFormsValueControl =
            resolveObjectInsideComponent[XFormsValueControl](
              componentStaticOrAbsoluteId = depComponentId,
              componentIndexes            = List(sectionIndex),
              targetStaticOrAbsoluteId    = "note-control"
            ).get

          def mirroredTopControl(sectionIndex: Int): XFormsValueControl =
            resolveObjectInsideComponent[XFormsValueControl](
              componentStaticOrAbsoluteId = depComponentId,
              componentIndexes            = List(sectionIndex),
              targetStaticOrAbsoluteId    = "mirrored-top-control"
            ).get

          val topValueControl = resolveObject[XFormsValueControl]("top-value-control").get

          assert(depModelCount == 1)
          assert(mirroredTopControl(1).getValue(EventCollector.Throw) == "initial-top")

          // Add second iteration (1 -> 2) and set distinct notes
          performSectionAction(depSection, "fr-insert-below", row = 1.some)
          separateClientEvents()

          assert(depModelCount == 2)
          setControlValueWithEventSearchNested(noteControl(1).effectiveId, "n1")
          setControlValueWithEventSearchNested(noteControl(2).effectiveId, "n2")
          assert(mirroredTopControl(1).getValue(EventCollector.Throw) == "initial-top")
          assert(mirroredTopControl(2).getValue(EventCollector.Throw) == "initial-top")

          // Remove first iteration (2 -> 1) and verify cross-model updates still propagate
          performSectionAction(depSection, "fr-remove", row = 1.some)
          separateClientEvents()

          assert(depModelCount == 1)
          assert(! depIterationExists(2))
          assert(noteControl(1).getValue(EventCollector.Throw) == "n2")

          setControlValueWithEventSearchNested(topValueControl.effectiveId, "updated-top-1")
          assert(mirroredTopControl(1).getValue(EventCollector.Throw) == "updated-top-1")

          // Remove last remaining iteration (`min="0"`, 1 -> 0): nested XBL container/model must be destroyed
          performSectionAction(depSection, "fr-remove", row = 1.some)
          separateClientEvents()

          assert(! depIterationExists(1))
          assert(depModelCount == 0)

          // Update top-level control while repeated section has 0 iterations, then add an iteration back (0 -> 1)
          setControlValueWithEventSearchNested(topValueControl.effectiveId, "updated-top-2")

          val repeaterAddId =
            ControlsIterator(depSection, includeSelf = false)
              .collectFirst { case c if c.staticControl.staticId == "fr-repeater-add" => c.effectiveId }
              .get

          activateControlWithEvent(repeaterAddId)
          separateClientEvents()

          assert(depIterationExists(1))
          assert(depModelCount == 1)
          assert(mirroredTopControl(1).getValue(EventCollector.Throw) == "updated-top-2")
        }
      }
    }
  }
}
