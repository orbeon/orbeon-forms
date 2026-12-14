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

import org.orbeon.oxf.fr.permission.{Operation, Operations}
import org.orbeon.oxf.fr.persistence.api.PersistenceApi
import org.orbeon.oxf.fr.persistence.api.PersistenceApi.DataDetails
import org.orbeon.oxf.fr.{AppForm, FormBuilderPermissionsOps, FormRunner, InProgressFormSummary, InProgressFormsProvider, Names, SearchVersion}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, IndentedLogger, PathUtils}
import org.orbeon.saxon.om.DocumentInfo
import org.orbeon.scaxon.NodeConversions.elemToDocumentInfo
import org.orbeon.scaxon.SimplePath.*

import java.net.URLEncoder
import java.nio.charset.StandardCharsets


class FormBuilderInProgressFormsProvider extends InProgressFormsProvider {

  import FormBuilderInProgressFormsProvider.*

  def isAuthorized: Boolean =
    FormBuilderPermissionsOps.isFormBuilderAvailable &&
    FormBuilderPermissionsOps.isFormBuilderAuthorized

  def listInProgressForms(
    appOpt          : Option[String],
    excludeApps     : Set[String],
    includeLibraries: Boolean,
    lang            : String
  )(implicit
    indentedLogger  : IndentedLogger
  ): List[InProgressFormSummary] = {
    if (! isAuthorized) {
      Nil
    } else {
      val searchQueryDoc =
        elemToDocumentInfo(
          <search xmlns="" xmlns:xh="http://www.w3.org/1999/xhtml" xmlns:xf="http://www.w3.org/2002/xforms">
            <query/>
            <query name="application-name" path={AppNamePath}     match="exact">{appOpt.getOrElse("")}</query>
            <query name="form-name"        path={FormNamePath}/>
            <query name="title"            path={TitlePath}/>
            <query name="content-hash"     path={ContentHashPath}/>
            <drafts>exclude</drafts>
            <page-size>{SearchPageSize}</page-size>
            <page-number>1</page-number>
            <lang>{lang}</lang>
          </search>
        )

      implicit val coreCrossPlatformSupport: CoreCrossPlatformSupport.type = CoreCrossPlatformSupport

      val docs =
        PersistenceApi.search(
          appForm             = AppForm.FormBuilder,
          searchVersion       = SearchVersion.Specific(1),
          isInternalAdminUser = false,
          searchQueryOpt      = Some(searchQueryDoc),
          returnDetails       = true,
          firstPageOnly       = false,
          pageSize            = SearchPageSize
        )

      filterAndMapDocuments(
        docs             = docs,
        fbConfigOpt      = FormBuilderPermissionsOps.formBuilderPermissionsConfiguration,
        incomingRoles    = FormRunner.orbeonRolesFromCurrentRequest,
        appOpt           = appOpt,
        excludeApps      = excludeApps,
        includeLibraries = includeLibraries
      )
    }
  }

  def summaryHref(appOpt: Option[String]): String = {
    val base = s"/fr/${AppForm.FormBuilder.app}/${AppForm.FormBuilder.form}/summary"
    appOpt.flatMap(_.trimAllToOpt) match {
      case Some(app) => PathUtils.appendQueryString(base, s"fr-search-app=exact:${URLEncoder.encode(app, StandardCharsets.UTF_8)}")
      case None      => base
    }
  }
}

object FormBuilderInProgressFormsProvider {

  private val SearchPageSize     = 1000
  private val MetadataPathPrefix = "xh:head/xf:model[@id = 'fr-form-model']/xf:instance[@id = 'fr-form-metadata']/*"
  private val AppNamePath        = s"$MetadataPathPrefix/application-name"
  private val FormNamePath       = s"$MetadataPathPrefix/form-name"
  private val TitlePath          = s"$MetadataPathPrefix/title"
  private val ContentHashPath    = s"$MetadataPathPrefix/content-hash"

  private[fb] def filterAndMapDocuments(
    docs            : IterableOnce[DataDetails],
    fbConfigOpt     : Option[DocumentInfo],
    incomingRoles   : Set[String],
    appOpt          : Option[String],
    excludeApps     : Set[String],
    includeLibraries: Boolean
  ): List[InProgressFormSummary] = {
    val hasFbRoles    = fbConfigOpt.exists(cfg => (cfg.root / * / "role").nonEmpty)
    val fbPermissions = FormBuilderPermissionsOps.formBuilderPermissions(fbConfigOpt, incomingRoles)

    docs.iterator.flatMap { doc =>
      val app      = doc.details.lift(0).map(_.trim).getOrElse("")
      val form     = doc.details.lift(1).map(_.trim).getOrElse("")
      val titleOpt = doc.details.lift(2).flatMap(_.trimAllToOpt)
      val hashOpt  = doc.details.lift(3).flatMap(_.trimAllToOpt)

      val matchesAppFilter =
        appOpt.forall(_ == app) &&
        (appOpt.isDefined || ! excludeApps.contains(app))

      val matchesLibraryFilter =
        includeLibraries || form != Names.LibraryFormName

      val hasFbRoleAccess =
        ! hasFbRoles ||
        FormBuilderPermissionsOps.hasFormBuilderPermissionForAppForm(fbPermissions, AppForm(app, form))

      val canEdit = doc.operations.exists(Operations.allows(_, Operation.Update))
      val canView = doc.operations.exists(Operations.allows(_, Operation.Read))

      val editHrefOpt = Option.when(canEdit)(s"/fr/${AppForm.FormBuilder.app}/${AppForm.FormBuilder.form}/edit/${doc.documentId}")
      val viewHrefOpt = Option.when(canView)(s"/fr/${AppForm.FormBuilder.app}/${AppForm.FormBuilder.form}/view/${doc.documentId}")

      if (matchesAppFilter && matchesLibraryFilter && hasFbRoleAccess && (editHrefOpt.isDefined || viewHrefOpt.isDefined)) {
        Some(
          InProgressFormSummary(
            documentId        = doc.documentId,
            app               = app,
            form              = form,
            titleOpt          = titleOpt,
            createdTimeOpt    = Some(doc.createdTime),
            lastModifiedTime  = doc.modifiedTime,
            lastModifiedByOpt = doc.lastModifiedBy,
            contentHashOpt    = hashOpt,
            editHrefOpt       = editHrefOpt,
            viewHrefOpt       = viewHrefOpt
          )
        )
      } else {
        None
      }
    }.toList
  }
}
