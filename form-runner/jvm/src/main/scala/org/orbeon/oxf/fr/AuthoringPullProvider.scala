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
package org.orbeon.oxf.fr

import org.orbeon.saxon.om.NodeInfo

import java.util.ServiceLoader
import scala.jdk.CollectionConverters.*


/**
 * Service provider interface allowing an authoring layer (such as Form Builder) to expose
 * published-form pull capabilities to Form Runner UIs (Admin, Summary, shared dialog) without
 * introducing compile-time or convention-based dependencies from Form Runner to Form Builder.
 */
trait AuthoringPullProvider {

  def isAvailable: Boolean
  def isAuthorized: Boolean
  def isAuthorizedFor(app: String, form: String): Boolean

  def listServicePath: String
  def pullServicePath(app: String, form: String): String

  def resolveSummaryTargetAppForm(summaryDocument: NodeInfo): Option[AppForm]
  def canPullSummaryDocument(summaryDocument: NodeInfo): Boolean
}

object AuthoringPullProvider {

  lazy val providerOpt: Option[AuthoringPullProvider] =
    ServiceLoader
      .load(classOf[AuthoringPullProvider], getClass.getClassLoader)
      .iterator()
      .asScala
      .nextOption()
}
