/**
 * Copyright (C) 2014 Orbeon, Inc.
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
package org.orbeon.oxf.fr


object Names {
  val Constraint          = "constraint"
  val Validation          = "validation"

  val ParametersModel     = "fr-parameters-model"
  val PersistenceModel    = "fr-persistence-model"
  val ResourcesModel      = "fr-resources-model"
  val FormModel           = "fr-form-model"
  val ErrorSummaryModel   = "fr-error-summary-model"
  val SectionsModel       = "fr-sections-model"
  val ViewComponent       = "fr-view-component"

  val FormInstance        = "fr-form-instance"
  val FormBinds           = "fr-form-binds"
  val MetadataInstance    = "fr-form-metadata"
  val AttachmentsInstance = "fr-form-attachments"
  val FormResources       = "fr-form-resources"
  val FormTemplate        = "fr-form-template" // for section templates
  val FormInitialInstance = "fr-initial-instance"
  val PersistenceInstance = "fr-persistence-instance"

  val Resource            = "resource"
  val Item                = "item"
  val Value               = "value"

  val AppName             = "application-name"
  val FormName            = "form-name"
  val FormVersion         = "form-version"
  val CreatedWithVersion  = "created-with-version"
  val WorkflowStage       = "workflow-stage"
  val Permissions         = "permissions"

  // We have the following app/form names for libraries:
  //
  // - `_/library`
  // - `orbeon/library`
  // - `my-app/library`
  //
  // And within the form metadata, we have:
  //
  //     <library-versions>
  //       <_>3</_>
  //       <orbeon>5</orbeon>
  //       <app>2</app>
  //     </library-versions>
  //
  val LibraryVersionsElemName      = "library-versions"
  val GlobalLibraryVersionElemName = "_"
  val OrbeonLibraryVersionElemName = "orbeon" // don't change this even if `OrbeonLibraryAppName` is customized as this is used in the form definition
  val AppLibraryVersionElemName    = "app"

  val LibraryFormName              = "library"
  val GlobalLibraryAppName: String = GlobalLibraryVersionElemName
  val SpecialLibraryAppName        = "orbeon" // this can, exceptionally, be customized by integrators (less useful with `GlobalLibraryAppName`)
}
