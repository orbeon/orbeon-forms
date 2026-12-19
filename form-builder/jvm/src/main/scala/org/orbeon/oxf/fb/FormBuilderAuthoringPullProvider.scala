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

import org.orbeon.oxf.fr.{AppForm, AuthoringPullProvider, FormBuilderPermissionsOps}
import org.orbeon.oxf.util.PathUtils
import org.orbeon.saxon.om.NodeInfo


class FormBuilderAuthoringPullProvider extends AuthoringPullProvider {

  def isAvailable: Boolean =
    FormBuilderPermissionsOps.isFormBuilderAvailable

  def isAuthorized: Boolean =
    FormBuilderPermissionsOps.isFormBuilderAuthorized

  def isAuthorizedFor(app: String, form: String): Boolean =
    FormBuilderPermissionsOps.isFormBuilderPublishAuthorized(app, form)

  def listServicePath: String =
    "/fr/service/orbeon/builder/pull"

  def pullServicePath(app: String, form: String): String =
    s"/fr/service/orbeon/builder/pull/${PathUtils.encodePathSegment(app)}/${PathUtils.encodePathSegment(form)}"

  def resolveSummaryTargetAppForm(summaryDocument: NodeInfo): Option[AppForm] =
    FormBuilderSummarySupport.extractAppForm(summaryDocument)

  def canPullSummaryDocument(summaryDocument: NodeInfo): Boolean =
    resolveSummaryTargetAppForm(summaryDocument).exists { appForm =>
      isAuthorizedFor(appForm.app, appForm.form) &&
        FormBuilderSummarySupport.hasPublishedVersions(appForm)
    }
}
