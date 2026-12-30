/**
 * Copyright (C) 2016 Orbeon, Inc.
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
package org.orbeon.oxf.xforms.analysis

import org.mockito.{ArgumentMatchers, Mockito}
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.processor.ProcessorUtils
import org.orbeon.oxf.test.ResourceManagerSupport
import org.orbeon.oxf.xforms.*
import org.orbeon.oxf.xforms.analysis.controls.{LHHA, SelectionControlTrait}
import org.orbeon.oxf.xforms.model.{XFormsInstance, XFormsModel}
import org.orbeon.oxf.xforms.state.XFormsStateManager
import org.orbeon.oxf.xml.dom.Converter.*
import org.orbeon.xforms.XFormsId
import org.orbeon.xforms.XFormsId.buildEffectiveId
import org.scalatest.funspec.AnyFunSpecLike


object XFormsStaticStateTest {

  def getStaticState(documentURL: String): XFormsStaticState =
    PartAnalysisBuilder.createFromDocument(ProcessorUtils.createDocumentFromURL(documentURL, null))(XFormsStateManager.newIndentedLogger)._2

  def withRefresh[T](thunk: => T)(implicit dependencies: XPathDependencies): T = {
    dependencies.refreshStart()
    val result = thunk
    dependencies.refreshDone()
    result
  }
}

class XFormsStaticStateTest extends ResourceManagerSupport with AnyFunSpecLike {

  import XFormsStaticStateTest.*

  private val EmptyNamespaces = Map("" -> "")

  // Mock document with just what's required by PathMapXPathDependencies
  private def mockDocument(staticState: XFormsStaticState): XFormsContainingDocument = {
    val mockDocument = Mockito.mock(classOf[XFormsContainingDocument])
    val mockControls = Mockito.mock(classOf[XFormsControls])

    Mockito.when(mockDocument.indentedLogger).thenReturn(staticState.getIndentedLogger)

    val ops = new StaticStateGlobalOps(staticState.topLevelPart)

    Mockito.when(mockDocument.staticOps).thenReturn(ops)
    Mockito.when(mockDocument.controls).thenReturn(mockControls)
    Mockito.when(mockDocument.getIndentedLogger(ArgumentMatchers.anyString)).thenReturn(staticState.getIndentedLogger)

    Mockito.when(mockControls.indentedLogger).thenReturn(staticState.getIndentedLogger)

    mockDocument
  }

  private def mockModel(effectiveId: String, sequenceNumber: Int) = {
    val mockModel = Mockito.mock(classOf[XFormsModel])
    Mockito.when(mockModel.getPrefixedId).thenReturn(XFormsId.getPrefixedId(effectiveId))
    Mockito.when(mockModel.effectiveId).thenReturn(effectiveId)
    Mockito.when(mockModel.effectiveId).thenReturn(effectiveId)
    Mockito.when(mockModel.sequenceNumber).thenReturn(sequenceNumber)
    mockModel
  }

  private def mockInstance(effectiveId: String, model: XFormsModel) = {
    val mockInstance = Mockito.mock(classOf[XFormsInstance])
    Mockito.when(mockInstance.getPrefixedId).thenReturn(XFormsId.getPrefixedId(effectiveId))
    Mockito.when(mockInstance.effectiveId).thenReturn(effectiveId)
    Mockito.when(mockInstance.model).thenReturn(model)
    mockInstance
  }

  private def requireBindingUpdate(effectiveId: String)(implicit dependencies: XPathDependencies, partAnalysis: PartAnalysis): Boolean =
    dependencies.requireBindingUpdate(partAnalysis.getControlAnalysis(XFormsId.getPrefixedId(effectiveId)), XFormsId.getEffectiveIdSuffixParts(effectiveId))

  private def requireValueUpdate(effectiveId: String)(implicit dependencies: XPathDependencies, partAnalysis: PartAnalysis): Boolean =
    dependencies.requireValueUpdate(partAnalysis.getControlAnalysis(XFormsId.getPrefixedId(effectiveId)), XFormsId.getEffectiveIdSuffixParts(effectiveId))

  private def requireLHHAUpdate(effectiveId: String, lhha: LHHA)(implicit dependencies: XPathDependencies, partAnalysis: PartAnalysis): Boolean =
    dependencies.requireLHHAUpdate(partAnalysis.getControlAnalysis(XFormsId.getPrefixedId(effectiveId)), lhha, XFormsId.getEffectiveIdSuffixParts(effectiveId))

  private def requireItemsetUpdate(effectiveId: String)(implicit dependencies: XPathDependencies, partAnalysis: PartAnalysis): Boolean =
    dependencies.requireItemsetUpdate(partAnalysis.getControlAnalysis(XFormsId.getPrefixedId(effectiveId)).asInstanceOf[SelectionControlTrait], XFormsId.getEffectiveIdSuffixParts(effectiveId))

  describe("XForms static state analysis") {

    it("must analyze LHHA") {
      assume(Version.isPE)

      // TODO
      // val staticState = getStaticState("oxf:/org/orbeon/oxf/xforms/analysis/lhha.xhtml")
    }

    it("must analyze binds") {
      assume(Version.isPE)

      val partAnalysis = getStaticState("oxf:/org/orbeon/oxf/xforms/analysis/binds.xhtml").topLevelPart

      // TODO: test computedBindExpressionsInstances and validationBindInstances
      locally {
        val model1 = partAnalysis.findModel("model1").getOrElse(throw new IllegalStateException)
        assert(model1.figuredAllBindRefAnalysis)
        assert(model1.bindInstances.contains("instance11"))
        assert(model1.bindInstances.contains("instance12"))
        assert(model1.bindInstances.contains("instance13"))
      }

      locally {
        val model2 = partAnalysis.findModel("model2").getOrElse(throw new IllegalStateException)
        assert(model2.figuredAllBindRefAnalysis)
        assert(! model2.bindInstances.contains("instance21"))
      }

      locally {
        val model3 = partAnalysis.findModel("model3").getOrElse(throw new IllegalStateException)
        assert(model3.figuredAllBindRefAnalysis)
        assert(! model3.bindInstances.contains("instance31"))
        assert(model3.bindInstances.contains("instance32"))
      }

      locally {
        val model4 = partAnalysis.findModel("model4").getOrElse(throw new IllegalStateException)
        assert(model4.figuredAllBindRefAnalysis)
        assert(model4.bindInstances.contains("instance41"))
        assert(! model4.bindInstances.contains("instance42"))
      }

      locally {
        val model5 = partAnalysis.findModel("model5").getOrElse(throw new IllegalStateException)
        assert(model5.figuredAllBindRefAnalysis)
        assert(model5.validationBindInstances.contains("instance51"))
        assert(! model5.computedBindExpressionsInstances.contains("instance51"))
        assert(! model5.validationBindInstances.contains("instance52"))
        assert(model5.computedBindExpressionsInstances.contains("instance52"))
      }
    }

    it("must analyze XPath dependencies") {
      assume(Version.isPE)

    val staticState = getStaticState("oxf:/org/orbeon/oxf/xforms/analysis/form.xhtml")

    implicit val dependencies = new PathMapXPathDependencies(mockDocument(staticState))
    implicit val partAnalysis = staticState.topLevelPart

    val model1 = mockModel("model1", 1)
    val instanceDefault = mockInstance("default", model1)

    val model2 = mockModel("model2", 2)
    val instance2 = mockInstance("instance2", model2)

    // == Value change to default ==================================================================================
    dependencies.markValueChangedTest(instanceDefault, EmptyNamespaces, "a")

    withRefresh {
      assert(! requireBindingUpdate("trigger1"))
      assert(! requireBindingUpdate("trigger2"))
      assert(! requireBindingUpdate("select1"))
      assert(requireValueUpdate("select1"))
      assert(requireBindingUpdate("group2"))
      assert(requireBindingUpdate("select2"))
      assert(requireValueUpdate("select2"))
      assert(! requireBindingUpdate("group3"))
      assert(! requireBindingUpdate("select3"))
      assert(! requireValueUpdate("select3"))
      assert(! requireBindingUpdate("group4"))
      assert(! requireBindingUpdate("select4"))
      assert(! requireValueUpdate("select4"))
    }

    // == Value change to default ==================================================================================
    dependencies.markValueChangedTest(instanceDefault, EmptyNamespaces, "b")

    withRefresh {
      assert(! requireBindingUpdate("trigger1"))
      assert(! requireBindingUpdate("trigger2"))
      assert(! requireBindingUpdate("select1"))
      assert(! requireValueUpdate("select1"))
      assert(! requireBindingUpdate("group2"))
      assert(! requireBindingUpdate("select2"))
      assert(requireValueUpdate("select2"))
      assert(! requireBindingUpdate("group3"))
      assert(! requireBindingUpdate("select3"))
      assert(! requireValueUpdate("select3"))
      assert(! requireBindingUpdate("group4"))
      assert(! requireBindingUpdate("select4"))
      assert(! requireValueUpdate("select4"))
    }

    // == Value change to instance2 ================================================================================
    dependencies.markValueChangedTest(instance2, EmptyNamespaces, "a")

    withRefresh {
      assert(! requireBindingUpdate("trigger1"))
      assert(! requireBindingUpdate("trigger2"))
      assert(! requireBindingUpdate("select1"))
      assert(! requireValueUpdate("select1"))
      assert(! requireBindingUpdate("group2"))
      assert(! requireBindingUpdate("select2"))
      assert(! requireValueUpdate("select2"))
      assert(! requireBindingUpdate("group3"))
      assert(! requireBindingUpdate("select3"))
      assert(requireValueUpdate("select3"))
      assert(requireBindingUpdate("group4"))
      assert(requireBindingUpdate("select4"))
      assert(requireValueUpdate("select4"))
    }

    // == Value change to instance2 ================================================================================
    dependencies.markValueChangedTest(instance2, EmptyNamespaces, "b")

    withRefresh {
      assert(! requireBindingUpdate("trigger1"))
      assert(! requireBindingUpdate("trigger2"))
      assert(! requireBindingUpdate("select1"))
      assert(! requireValueUpdate("select1"))
      assert(! requireBindingUpdate("group2"))
      assert(! requireBindingUpdate("select2"))
      assert(! requireValueUpdate("select2"))
      assert(! requireBindingUpdate("group3"))
      assert(! requireBindingUpdate("select3"))
      assert(! requireValueUpdate("select3"))
      assert(! requireBindingUpdate("group4"))
      assert(! requireBindingUpdate("select4"))
      assert(requireValueUpdate("select4"))
    }

    // == Structural change to model1 ==============================================================================
    dependencies.markStructuralChangeTest(model1)

    withRefresh {
      assert(requireBindingUpdate("trigger1"))
      assert(! requireBindingUpdate("trigger2"))
      assert(requireBindingUpdate("select1"))
      assert(requireValueUpdate("select1"))
      assert(requireBindingUpdate("group2"))
      assert(requireBindingUpdate("select2"))
      assert(requireValueUpdate("select2"))
      assert(! requireBindingUpdate("group3"))
      assert(! requireBindingUpdate("select3"))
      assert(! requireValueUpdate("select3"))
      assert(! requireBindingUpdate("group4"))
      assert(! requireBindingUpdate("select4"))
      assert(! requireValueUpdate("select4"))
    }

    // == Structural change to model2 ==============================================================================
    dependencies.markStructuralChangeTest(model2)

    withRefresh {
      assert(! requireBindingUpdate("trigger1"))
      assert(requireBindingUpdate("trigger2"))
      assert(! requireBindingUpdate("select1"))
      assert(! requireValueUpdate("select1"))
      assert(! requireBindingUpdate("group2"))
      assert(! requireBindingUpdate("select2"))
      assert(! requireValueUpdate("select2"))
      assert(requireBindingUpdate("group3"))
      assert(requireBindingUpdate("select3"))
      assert(requireValueUpdate("select3"))
      assert(requireBindingUpdate("group4"))
      assert(requireBindingUpdate("select4"))
      assert(requireValueUpdate("select4"))
    }
  }

    it("must analyze variables") {
      assume(Version.isPE)

    val staticState = getStaticState("oxf:/org/orbeon/oxf/xforms/analysis/variables.xhtml")

    implicit val dependencies = new PathMapXPathDependencies(mockDocument(staticState))
    implicit val partAnalysis = staticState.topLevelPart

    val model1 = mockModel("model1", 1)
    val instanceDefault = mockInstance("default", model1)

    // == Value change to default ==================================================================================
    dependencies.markValueChangedTest(instanceDefault, EmptyNamespaces, "value")

    withRefresh {
      assert(! requireBindingUpdate("values"))
      assert(requireValueUpdate("values"))
      assert(! requireBindingUpdate("repeat"))
      assert(! requireBindingUpdate("value"))
      assert(requireValueUpdate("value"))
      assert(! requireBindingUpdate("input"))
      assert(requireValueUpdate("input"))
    }
  }

    it("must analyze model variables") {
      assume(Version.isPE)

    val staticState = getStaticState("oxf:/org/orbeon/oxf/xforms/analysis/model-variables.xhtml")

    implicit val dependencies = new PathMapXPathDependencies(mockDocument(staticState))
    implicit val partAnalysis = staticState.topLevelPart

    val model1 = mockModel("model1", 1)
    val instance1 = mockInstance("instance1", model1)

    val model2 = mockModel("model2", 2)
    val instance2 = mockInstance("instance2", model2)

    // == Value change to instance1 ============================================================================

    dependencies.markValueChangedTest(instance1, EmptyNamespaces, "")

    withRefresh {
      // No binding update
      assert(! requireBindingUpdate("output1"))
      assert(! requireBindingUpdate("group2"))
      assert(! requireBindingUpdate("output2a"))
      assert(! requireBindingUpdate("output2b"))
      assert(! requireBindingUpdate("group3"))
      assert(! requireBindingUpdate("output3a"))
      assert(! requireBindingUpdate("output3b"))
      assert(! requireBindingUpdate("group4"))
      assert(! requireBindingUpdate("output4a"))
      assert(! requireBindingUpdate("output4b"))

      // $mv pointing to model1 must update their value
      assert(requireValueUpdate("output1"))
      assert(requireValueUpdate("output2b"))
      assert(requireValueUpdate("output3a"))
      assert(requireValueUpdate("output3b"))
      assert(requireValueUpdate("output4a"))
      assert(requireValueUpdate("output4b"))
      assert(requireValueUpdate("output5a"))

      // $mv pointing to model2 must not update
      assert(! requireValueUpdate("output2a"))
      assert(! requireValueUpdate("output3c"))
      assert(! requireValueUpdate("output4c"))
      assert(! requireValueUpdate("output5b"))
    }

    // == Value change to instance2 ============================================================================

    dependencies.markValueChangedTest(instance2, EmptyNamespaces, "")

    withRefresh {
      // No binding update
      assert(! requireBindingUpdate("output1"))
      assert(! requireBindingUpdate("group2"))
      assert(! requireBindingUpdate("output2a"))
      assert(! requireBindingUpdate("output2b"))
      assert(! requireBindingUpdate("group3"))
      assert(! requireBindingUpdate("output3a"))
      assert(! requireBindingUpdate("output3b"))
      assert(! requireBindingUpdate("group4"))
      assert(! requireBindingUpdate("output4a"))
      assert(! requireBindingUpdate("output4b"))

      // $mv pointing to model1 must not update their value
      assert(! requireValueUpdate("output1"))
      assert(! requireValueUpdate("output2b"))
      assert(! requireValueUpdate("output3a"))
      assert(! requireValueUpdate("output3b"))
      assert(! requireValueUpdate("output4a"))
      assert(! requireValueUpdate("output4b"))
      assert(! requireValueUpdate("output5a"))

      // $mv pointing to model2 must update
      assert(requireValueUpdate("output2a"))
      assert(requireValueUpdate("output3c"))
      assert(requireValueUpdate("output4c"))
      assert(requireValueUpdate("output5b"))
    }
  }

    it("must analyze repeated models") {
      assume(Version.isPE)

    val staticState = getStaticState("oxf:/org/orbeon/oxf/xforms/analysis/repeated-models.xhtml")

    implicit val dependencies = new PathMapXPathDependencies(mockDocument(staticState))
    implicit val partAnalysis = staticState.topLevelPart

    object ModelSeq {
      private var seq = 0
      def nextSeq() = {
        seq += 1
        seq
      }
    }

    import ModelSeq.*

    val topLevelModel    = mockModel("model", nextSeq())
    val topLevelInstance = mockInstance("instance", topLevelModel)

    val acmeFooModel1    = mockModel(buildEffectiveId("foo-1≡acme-foo-model", List(1)), nextSeq())
    val acmeFooInstance1 = mockInstance(buildEffectiveId("foo-1≡acme-foo-instance", List(1)), acmeFooModel1)

    val acmeFooModel2    = mockModel(buildEffectiveId("foo-1≡acme-foo-model", List(2)), nextSeq())
    val acmeFooInstance2 = mockInstance(buildEffectiveId("foo-1≡acme-foo-instance", List(2)), acmeFooModel2)

    def assertMatrix(expectedValues: List[Boolean]) =
      withRefresh {
        assert(8 === expectedValues.size)

        val results =
          for {
            prefixedId  <- List("foo-1≡acme-foo-input", "foo-1≡acme-foo-output")
            iteration   <- 1 to 2
            fn          <- List(requireBindingUpdate(_), requireValueUpdate(_))
            effectiveId = buildEffectiveId(prefixedId, List(iteration))
          } yield
            fn(effectiveId)

        assert(8 === results.size)

        for ((e, a) <- expectedValues.zip(results))
          assert(e === a)
      }

    def assertNoUpdates() = {
      assertMatrix(List.fill(8)(false))
    }

    assertNoUpdates()

    // Value in model within iteration 1
    dependencies.markValueChangedTest(acmeFooInstance1, EmptyNamespaces, "")

    assertMatrix(List(false, true, false, false, false, true, false, false))
    assertNoUpdates()

    // Value in model within iteration 2
    dependencies.markValueChangedTest(acmeFooInstance2, EmptyNamespaces, "")

    assertMatrix(List(false, false, false, true, false, false, false, true))

    // Value in model within iteration 1 and 2
    dependencies.markValueChangedTest(acmeFooInstance1, EmptyNamespaces, "")
    dependencies.markValueChangedTest(acmeFooInstance2, EmptyNamespaces, "")

    assertMatrix(List(false, true, false, true, false, true, false, true))

    // Structural change in model within iteration 1
    dependencies.markStructuralChangeTest(acmeFooModel1)

    assertMatrix(List(true, true, false, false, true, true, false, false))

    // Structural change in model within iteration 2
    dependencies.markStructuralChangeTest(acmeFooModel2)

    assertMatrix(List(false, false, true, true, false, false, true, true))

    // Structural change in model within iteration 1 and 2
    dependencies.markStructuralChangeTest(acmeFooModel1)
    dependencies.markStructuralChangeTest(acmeFooModel2)

    assertMatrix(List(true, true, true, true, true, true, true, true))

    // Change to outer value
    dependencies.markValueChangedTest(topLevelInstance, EmptyNamespaces, "company/employee")

    assertMatrix(List(false, false, false, false, false, true, false, true))
  }

    it("must clean up destroyed repeated models in XPath dependencies (#7506)") {
      assume(Version.isPE)

      val doc =
        <xh:html
            xmlns:xf="http://www.w3.org/2002/xforms"
            xmlns:xh="http://www.w3.org/1999/xhtml"
            xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
            xmlns:xbl="http://www.w3.org/ns/xbl"
            xmlns:xxbl="http://orbeon.org/oxf/xml/xbl"
            xmlns:acme="http://www.acme.com/xbl">
          <xh:head>
            <xf:model id="model" xxf:xpath-analysis="true">
              <xf:instance id="instance">
                <instance>
                  <item/>
                </instance>
              </xf:instance>
            </xf:model>
            <xbl:xbl>
              <xbl:binding id="acme-bar" element="acme|bar" xxbl:mode="binding">
                <xbl:implementation>
                  <xf:model id="acme-bar-model">
                    <xf:instance id="acme-bar-instance">
                      <bar>
                        <val/>
                        <opt/>
                      </bar>
                    </xf:instance>
                  </xf:model>
                </xbl:implementation>
                <xbl:template>
                  <xf:group model="acme-bar-model">
                    <xf:input ref="val" id="acme-bar-input">
                      <xf:label ref="../val"/>
                    </xf:input>
                    <xf:select1 ref="val" id="acme-bar-select">
                      <xf:itemset ref="../opt">
                        <xf:label ref="."/>
                        <xf:value ref="."/>
                      </xf:itemset>
                    </xf:select1>
                  </xf:group>
                </xbl:template>
              </xbl:binding>
            </xbl:xbl>
          </xh:head>
          <xh:body>
            <xf:repeat ref="item" id="item-repeat">
              <acme:bar ref="." id="bar-1"/>
            </xf:repeat>
          </xh:body>
        </xh:html>.toDocument

      val staticState = PartAnalysisBuilder.createFromDocument(doc)(XFormsStateManager.newIndentedLogger)._2

      implicit val dependencies: PathMapXPathDependencies = new PathMapXPathDependencies(mockDocument(staticState))
      implicit val partAnalysis: PartAnalysis             = staticState.topLevelPart

      var seq = 0
      def nextSeq(): Int = {
        seq += 1
        seq
      }

      def newRepeatedModel(iteration: Int): (XFormsModel, XFormsInstance) = {
        val m    = mockModel(buildEffectiveId("bar-1≡acme-bar-model", List(iteration)), nextSeq())
        val inst = mockInstance(buildEffectiveId("bar-1≡acme-bar-instance", List(iteration)), m)
        Mockito.when(m.instancesIterator).thenReturn(Iterator.single(inst))
        (m, inst)
      }

      def moveRepeatedModel(m: XFormsModel, inst: XFormsInstance, newIteration: Int): Unit = {
        Mockito.when(m.effectiveId).thenReturn(buildEffectiveId("bar-1≡acme-bar-model", List(newIteration)))
        Mockito.when(inst.effectiveId).thenReturn(buildEffectiveId("bar-1≡acme-bar-instance", List(newIteration)))
      }

      def checkUpdatesAt(iteration: Int): List[Boolean] = {
        val inputId  = buildEffectiveId("bar-1≡acme-bar-input", List(iteration))
        val selectId = buildEffectiveId("bar-1≡acme-bar-select", List(iteration))
        List(
          requireBindingUpdate(inputId),
          requireValueUpdate(inputId),
          requireLHHAUpdate(inputId, LHHA.Label),
          requireItemsetUpdate(selectId)
        )
      }

      // 1. Only destroyed iteration's model was marked structurally changed, then destroyed while iteration 2 shifts to 1
      locally {
        val (m1, _)     = newRepeatedModel(1)
        val (m2, inst2) = newRepeatedModel(2)

        dependencies.markStructuralChangeTest(m1)
        dependencies.modelDestruct(m1)
        moveRepeatedModel(m2, inst2, 1)

        withRefresh {
          assert(checkUpdatesAt(1) == List(false, false, false, false))
        }
      }

      // 2. Both repeated models marked structurally changed, then first destroyed and second shifted to 1
      locally {
        val (m1, _)     = newRepeatedModel(1)
        val (m2, inst2) = newRepeatedModel(2)

        dependencies.markStructuralChangeTest(m1)
        dependencies.markStructuralChangeTest(m2)
        dependencies.modelDestruct(m1)
        moveRepeatedModel(m2, inst2, 1)

        withRefresh {
          assert(checkUpdatesAt(1) == List(true, true, true, true))
        }
      }

      // 3. Both repeated models marked structurally changed, then second destroyed (exercises opposite HashSet ordering)
      locally {
        val (m1, _) = newRepeatedModel(1)
        val (m2, _) = newRepeatedModel(2)

        dependencies.markStructuralChangeTest(m1)
        dependencies.markStructuralChangeTest(m2)
        dependencies.modelDestruct(m2)

        withRefresh {
          assert(checkUpdatesAt(1) == List(true, true, true, true))
        }
      }

      // 4. Value change on destroyed iteration's instance, then destroyed while iteration 2 shifts to 1
      locally {
        val (m1, inst1) = newRepeatedModel(1)
        val (m2, inst2) = newRepeatedModel(2)

        dependencies.markValueChangedTest(inst1, EmptyNamespaces, "val")
        dependencies.markValueChangedTest(inst1, EmptyNamespaces, "opt")
        dependencies.modelDestruct(m1)
        moveRepeatedModel(m2, inst2, 1)

        withRefresh {
          assert(checkUpdatesAt(1) == List(false, false, false, false))
        }
      }
    }
  }
}