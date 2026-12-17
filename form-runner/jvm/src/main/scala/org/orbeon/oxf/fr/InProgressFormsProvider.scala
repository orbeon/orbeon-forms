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

import org.orbeon.oxf.util.IndentedLogger

import java.time.Instant
import java.util.ServiceLoader
import scala.jdk.CollectionConverters.*


case class InProgressFormSummary(
  documentId       : String,
  app              : String,
  form             : String,
  titleOpt         : Option[String],
  createdTimeOpt   : Option[Instant],
  lastModifiedTime : Instant,
  lastModifiedByOpt: Option[String],
  contentHashOpt   : Option[String],
  editHrefOpt      : Option[String],
  viewHrefOpt      : Option[String]
) {
  def authoringHrefOpt: Option[(String, String)] =
    editHrefOpt.map(_ -> "edit").orElse(viewHrefOpt.map(_ -> "view"))
}

/**
 * Service provider interface allowing an authoring layer (such as Form Builder) to supply authorized
 * in-progress form definitions to Form Runner's Landing page without introducing a compile-time or
 * convention-based dependency from Form Runner to Form Builder.
 */
trait InProgressFormsProvider {

  def isAuthorized: Boolean

  def listInProgressForms(
    appOpt          : Option[String],
    excludeApps     : Set[String],
    includeLibraries: Boolean,
    lang            : String
  )(implicit
    indentedLogger  : IndentedLogger
  ): List[InProgressFormSummary]

  def hasAnyInProgressForms(
    appOpt          : Option[String],
    excludeApps     : Set[String],
    includeLibraries: Boolean,
    lang            : String
  )(implicit
    indentedLogger  : IndentedLogger
  ): Boolean =
    isAuthorized &&
    listInProgressForms(
      appOpt           = appOpt,
      excludeApps      = excludeApps,
      includeLibraries = includeLibraries,
      lang             = lang
    ).nonEmpty

  def summaryHref(appOpt: Option[String]): String
}

object InProgressFormsProvider {

  lazy val providerOpt: Option[InProgressFormsProvider] =
    ServiceLoader
      .load(classOf[InProgressFormsProvider], getClass.getClassLoader)
      .iterator()
      .asScala
      .nextOption()
}
