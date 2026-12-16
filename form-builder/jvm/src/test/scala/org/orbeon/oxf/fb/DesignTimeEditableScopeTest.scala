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

import org.orbeon.dom.Document
import org.orbeon.oxf.fr.Names
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.analysis.controls.ComponentControl
import org.orbeon.oxf.xforms.control.controls.XXFormsDynamicControl
import org.orbeon.oxf.xml.XMLReceiverAdapter
import org.orbeon.scaxon.NodeConversions
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike
import org.xml.sax.Attributes


class DesignTimeEditableScopeTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormBuilderSupport {

  private val SectionTemplatesDoc = "oxf:/org/orbeon/oxf/fb/template-with-section-templates.xhtml"
  private val SectionsRepeatsDoc  = "oxf:/org/orbeon/oxf/fb/template-with-sections-repeats.xhtml"

  private def fbDocWithDynamic(url: String): Document = {
    val doc  = formBuilderDoc(url)
    val body = doc.getRootElement.element("body")
    val dynamicElem = NodeConversions.elemToOrbeonDom(
      <xxf:dynamic xmlns:xxf="http://orbeon.org/oxf/xml/xforms" id="fb" ref="instance('fb-form-instance')"/>
    ).getRootElement.detach()
    body.add(dynamicElem)
    doc
  }

  private def templateClasses(component: ComponentControl): Set[String] = {
    val classes = scala.collection.mutable.Set[String]()
    component.bindingOpt.foreach { binding =>
      binding.templateTree.replay(new XMLReceiverAdapter {
        override def startElement(uri: String, localname: String, qName: String, attributes: Attributes): Unit =
          Option(attributes.getValue("class")).foreach { cls =>
            classes ++= cls.split("\\s+").filter(_.nonEmpty)
          }
      })
    }
    classes.toSet
  }

  describe("Design-time editable scope without @edit-ref (#3018)") {

    it("must mark form-body sections/grids editable and keep section-template sections/grids non-editable") {
      withTestExternalContext { _ =>
        val doc = setupDocument(fbDocWithDynamic(SectionTemplatesDoc))
        withActionAndDoc(doc) {
          val model = doc.models.find(_.getId == Names.FormModel).get
          val ctx   = FormBuilderDocContext(model)

          // No `@edit-ref` anywhere in the annotated form definition
          assert((ctx.formDefinitionRootElem descendant * flatMap (_.att("edit-ref"))).isEmpty)

          val fbDynamic  = XFormsAPI.resolveAs[XXFormsDynamicControl]("fb").get
          val nestedPart = fbDynamic.nested.get.partAnalysis

          val allComponents =
            nestedPart.controlAnalysisMap.values.collect { case c: ComponentControl => c }.toList

          val topLevelSections = allComponents.filter(c => c.localName == "section" && c.scope == nestedPart.startScope)
          val topLevelGrids    = allComponents.filter(c => c.localName == "grid"    && c.scope == nestedPart.startScope)

          val templateSections = allComponents.filter(c => c.localName == "section" && c.scope != nestedPart.startScope)
          val templateGrids    = allComponents.filter(c => c.localName == "grid"    && c.scope != nestedPart.startScope)

          assert(topLevelSections.nonEmpty)
          assert(topLevelGrids.nonEmpty)
          assert(templateSections.nonEmpty)
          assert(templateGrids.nonEmpty)

          // Top-level form-body sections have `$fb-can-do-classes` (i.e. `$editable = true`)
          for (sec <- topLevelSections) {
            val classes = templateClasses(sec)
            assert(classes.exists(_.contains("fb-can-do-classes")), s"expected editable section for ${sec.prefixedId}")
          }

          // Top-level form-body grids have `fr-editable` (i.e. `$is-editable = true`)
          for (grid <- topLevelGrids) {
            val classes = templateClasses(grid)
            assert(classes.contains("fr-editable"), s"expected editable grid for ${grid.prefixedId}")
          }

          // Sections inside section templates must NOT be editable
          for (sec <- templateSections) {
            val classes = templateClasses(sec)
            assert(! classes.exists(_.contains("fb-can-do-classes")), s"expected non-editable template section for ${sec.prefixedId}")
          }

          // Grids inside section templates must NOT be editable
          for (grid <- templateGrids) {
            val classes = templateClasses(grid)
            assert(! classes.contains("fr-editable"), s"expected non-editable template grid for ${grid.prefixedId}")
          }
        }
      }
    }

    it("must mark nested sections and grids inside repeated sections as editable") {
      withTestExternalContext { _ =>
        val doc = setupDocument(fbDocWithDynamic(SectionsRepeatsDoc))
        withActionAndDoc(doc) {
          val fbDynamic  = XFormsAPI.resolveAs[XXFormsDynamicControl]("fb").get
          val nestedPart = fbDynamic.nested.get.partAnalysis

          val allComponents =
            nestedPart.controlAnalysisMap.values.collect { case c: ComponentControl => c }.toList

          val sections = allComponents.filter(_.localName == "section")
          val grids    = allComponents.filter(_.localName == "grid")

          assert(sections.nonEmpty)
          assert(grids.nonEmpty)

          for (sec <- sections) {
            assert(sec.scope == nestedPart.startScope)
            assert(templateClasses(sec).exists(_.contains("fb-can-do-classes")))
          }

          for (grid <- grids) {
            assert(grid.scope == nestedPart.startScope)
            assert(templateClasses(grid).contains("fr-editable"))
          }
        }
      }
    }

    it("must keep sections and grids non-editable outside design time") {
      withTestExternalContext { _ =>
        val doc = setupDocument(
          NodeConversions.elemToOrbeonDom(
            <xh:html
              xmlns:xh="http://www.w3.org/1999/xhtml"
              xmlns:xf="http://www.w3.org/2002/xforms"
              xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
              xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
              <xh:head>
                <xf:model id="fr-form-model" xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary">
                  <xf:instance id="fr-form-instance">
                    <form>
                      <section-1>
                        <control-1/>
                      </section-1>
                    </form>
                  </xf:instance>
                  <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                    <xf:bind id="section-1-bind" ref="section-1">
                      <xf:bind id="control-1-bind" ref="control-1"/>
                    </xf:bind>
                  </xf:bind>
                </xf:model>
              </xh:head>
              <xh:body>
                <fr:section id="section-1-control" bind="section-1-bind">
                  <xf:label>Section 1</xf:label>
                  <fr:grid id="grid-1-grid">
                    <fr:c x="1" y="1" w="12">
                      <xf:input id="control-1-control" bind="control-1-bind">
                        <xf:label>Control 1</xf:label>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                </fr:section>
              </xh:body>
            </xh:html>
          )
        )

        val allComponents =
          doc.staticState.topLevelPart.controlAnalysisMap.values.collect { case c: ComponentControl => c }.toList

        val sections = allComponents.filter(_.localName == "section")
        val grids    = allComponents.filter(_.localName == "grid")

        assert(sections.nonEmpty)
        assert(grids.nonEmpty)

        for (sec <- sections)
          assert(! templateClasses(sec).exists(_.contains("fb-can-do-classes")))

        for (grid <- grids)
          assert(! templateClasses(grid).contains("fr-editable"))
      }
    }
  }
}
