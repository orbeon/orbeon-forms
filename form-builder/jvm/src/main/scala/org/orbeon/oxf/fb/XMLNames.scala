/**
  * Copyright (C) 2017 Orbeon, Inc.
  *
  * This program is free software; you can redistribute it and/or modify it under the terms of the
  * GNU Lesser General Public License as published by the Free Software Foundation; either version
  *  2.1 of the License, or (at your option) any later version.
  *
  * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  * See the GNU Lesser General Public License for more details.
  *
  * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
  */
package org.orbeon.oxf.fb

import org.orbeon.dom.{Namespace, QName}
import org.orbeon.xforms.XFormsNames.XFORMS_NAMESPACE_URI as XF
import org.orbeon.scaxon.SimplePath.Test
import org.orbeon.xforms.XFormsNames

object XMLNames {

  val FBPrefix = "fb"
  val FB       = "http://orbeon.org/oxf/xml/form-builder"

  val FBNamespace                 : Namespace = Namespace(FBPrefix, FB)

  val FBMetadataTest              : Test  = FB -> "metadata"
  val FBTemplateTest              : Test  = FB -> "template"
  val FBTemplatesTest             : Test  = FB -> "templates"
  val FBInstanceTest              : Test  = FB -> "instance"
  val FBViewTest                  : Test  = FB -> "view"
  val FBResourcesTest             : Test  = FB -> "resources"
  val FBDatatypeTest              : Test  = FB -> "datatype"
  val FBBindTest                  : Test  = FB -> "bind"
  val FBSubmissionTest            : Test  = FB -> "submission"
  val FBConversionsTest           : Test  = FB -> "conversions"
  val FBLayoutTest                : Test  = FB -> "layout"

  val FBEnclosingSectionTemplatesTest: Test  = FB -> "enclosing-section-templates"

  val FBRelevantTest              : Test  = FB -> "relevant"
  val FBReadonlyTest              : Test  = FB -> "readonly"
  val FBRequiredTest              : Test  = FB -> "required"
  val FBConstraintTest            : Test  = FB -> "constraint"
  val FBCalculateTest             : Test  = FB -> "calculate"
  val FBDefaultTest               : Test  = FB -> "default"

  val FBActionTest                : Test  = FB -> "action"
  val FBListenerTest              : Test  = FB -> "listener"

  val FBEditorsTest               : Test  = FB -> "editors"
  val FBDisplayNameTest           : Test  = FB -> "display-name"
  val FBAppearanceDisplayNameTest : Test  = FB -> "appearance-display-name"
  val FBIconTest                  : Test  = FB -> "icon"
  val FBIconClassTest             : Test  = FB -> "icon-class"
  val FBSmallIconTest             : Test  = FB -> "small-icon"
  val FBToolboxTest               : Test  = FB -> "toolbox"

  val FBReadonly                  : QName = QName("readonly",           FBPrefix, FB)
  val FBPageSize                  : QName = QName("page-size",          FBPrefix, FB)
  val FBInitialIterations         : QName = QName("initial-iterations", FBPrefix, FB)
  val FBClass                     : QName = QName("class",              FBPrefix, FB)
  val FBOpen                      : QName = QName("open",               FBPrefix, FB)
  val FBCollapsible               : QName = QName("collapsible",        FBPrefix, FB)

  val XFConstraintTest            : Test = XF -> "constraint"
  val XFTypeTest                  : Test = XF -> "type"
  val XFRequiredTest              : Test = XF -> "required"

  // NOTE: `fb:constraint` when annotated and `xf:constraint` when not (eg. coming from a section template)
  val NestedBindElemTest: Test =
    FBConstraintTest ||
    XFConstraintTest ||
    XFTypeTest       ||
    XFRequiredTest

  val FormulaTest: Test =
    FBConstraintTest ||
    FBDefaultTest    ||
    FBRelevantTest   ||
    FBCalculateTest  ||
    FBReadonlyTest   ||
    FBRequiredTest   ||
    XFormsNames.REQUIRED_QNAME
}
