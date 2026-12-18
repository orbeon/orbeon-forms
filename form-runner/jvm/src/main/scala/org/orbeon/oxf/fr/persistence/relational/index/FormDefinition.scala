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
package org.orbeon.oxf.fr.persistence.relational.index

import org.orbeon.dom.QName
import org.orbeon.oxf.fr.*
import org.orbeon.oxf.fr.FormRunnerCommon.*
import org.orbeon.oxf.fr.XMLNames.*
import org.orbeon.oxf.fr.datamigration.PathElem
import org.orbeon.oxf.fr.importexport.ImportExportSupport.isBindRequired
import org.orbeon.oxf.fr.permission.SimpleConstraint
import org.orbeon.oxf.fr.persistence.api.PersistenceApi
import org.orbeon.oxf.fr.persistence.relational.{IndexedControl, SearchableValues, SummarySettings}
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.StaticXPath.DocumentNodeInfoType
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, IndentedLogger, LoggerFactory}
import org.orbeon.saxon.om
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.XFormsCrossPlatformSupport

import java.net.URI


trait FormDefinition {

  // Legacy classes
  private val FRIndex         = "fr-index"
  private val FRSummaryShow   = "fr-summary"
  private val FRSummarySearch = "fr-search"

  private val ClassesPredicate = Set(FRIndex, FRSummaryShow, FRSummarySearch)

  private val databoundControlLocalNames =
    Set(
      FRDataboundSelect1QName.localName,
      FRDataboundSelect1SearchQName.localName,
      "databound-select",
      "databound-select-search"
    )

  private def isDataboundControl(control: NodeInfo): Boolean =
    databoundControlLocalNames.contains(control.localname)

  private[fr] def isOpenSelectionSingleControl(control: NodeInfo): Boolean =
    FormRunner.isSingleSelectionControl(control.localname) &&
      (control.attValueOpt("selection").contains("open") || control.attValueOpt("suggest-existing").contains("true"))

  private def effectiveIndexedControlName(control: NodeInfo): String =
    if (control.attValueOpt("selection").exists(_.nonEmpty)) {
      if (FormRunner.isSingleSelectionControl(control.localname))
        "open-select1"
      else if (FormRunner.isMultipleSelectionControl(control.localname))
        "open-select"
      else
        control.localname
    } else {
      control.localname
    }

  private          val logger                   = LoggerFactory.createLogger(classOf[FormDefinition])
//  private implicit val indentedLogger           = new IndentedLogger(logger)
  private implicit val coreCrossPlatformSupport: CoreCrossPlatformSupport.type = CoreCrossPlatformSupport

  private[fr] def withDynamicItems(
    resources          : collection.Seq[(String, NodeInfo)],
    distinctValues     : Seq[String],
    preserveStaticItems: Boolean
  ): collection.Seq[(String, NodeInfo)] =
    // Inject items retrieved from database into resources
    for ((lang, resourceHolder) <- resources) yield {
      val resourceElem = nodeInfoToElem(resourceHolder)
      val existingValues =
        if (preserveStaticItems)
          resourceElem.child.filter(_.label == "item").map(item => (item \ "value").text).toSet
        else
          Set.empty[String]

      // Remove empty values as they're not allowed for dropdown values and use them as labels
      val items = distinctValues.filter(v => v.nonEmpty && ! existingValues(v)).map { value =>
        <item>
          <label>{value}</label>
          <value>{value}</value>
        </item>
      }

      val baseChildren =
        if (preserveStaticItems) resourceElem.child
        else                     resourceElem.child.filterNot(_.label == "item")

      lang -> (resourceElem.copy(child = baseChildren ++ items): NodeInfo)
    }



  // Returns the controls and other values that are searchable from a form definition
  def searchableValues(
    formDoc                     : DocumentNodeInfoType,
    appForm                     : AppForm,
    searchVersionOpt            : Option[SearchVersion],
    databaseDataFormatVersion   : DataFormatVersion,
    includeControlElem          : Boolean          = false,
    providedResourcesRootElemOpt: Option[NodeInfo] = None // present for the Form Builder Summary page only
  )(implicit
    indentedLogger: IndentedLogger
  ): SearchableValues = {

    if (appForm == AppForm.FormConfiguration)
      return SearchableValues(Nil, Nil, Nil, Nil)

    implicit val ctx = new InDocFormRunnerDocContext(formDoc) {
      override lazy val bodyElemOpt: Option[om.NodeInfo] = {

        // For "Form Builder as form definition". This is used by the Summary page and the `reindex()` feature.
        frc.findFormRunnerBodyElem(formDoc) orElse
          (formDoc.rootElement / "*:body" / "*:div" find (_.id == "fb-pseudo-body"))
      }

      // Support override for the Form Builder Summary page
      override lazy val resourcesRootElemOpt: Option[om.NodeInfo] = {

        def fromSrc: Option[NodeInfo] =
          resourcesInstanceElemOpt
            .flatMap(_.attValueOpt("src"))
            .map(URI.create)
            .map(XFormsCrossPlatformSupport.readTinyTreeFromUrl(_, handleXInclude = true))
            .map(_.rootElement)

        def fromInline: Option[NodeInfo] =
          resourcesInstanceElemOpt.flatMap(_.firstChildOpt(*))

        providedResourcesRootElemOpt
          .orElse(fromSrc)
          .orElse(fromInline)
      }
    }

    def pathString(path: List[PathElem]) = path.map(_.value).mkString("/")

    // Look for indexed controls with fr:index sub-element, fr-index/fr-summary/fr-search classes (legacy),
    // or suggest-existing="true" (for Searchable Combobox distinct-values suggestions)
    val indexedControlBindPathHolders = {
      val bySubElementOrClass =
        FormRunner.searchControlsInFormByControlPredicateWithSectionTemplate(
          controlPredicate  = nodeInfo => (nodeInfo / "*:index").nonEmpty,
          dataFormatVersion = databaseDataFormatVersion
        ) ++
        FormRunner.searchControlsInFormByControlPredicateWithSectionTemplate(
          controlPredicate  = frc.hasAnyClassPredicate(ClassesPredicate),
          dataFormatVersion = databaseDataFormatVersion
        )

      val alreadyIndexedPaths = bySubElementOrClass.map { case (c, _) => pathString(c.path) }.toSet

      val bySuggestExisting =
        FormRunner.searchControlsInFormByControlPredicateWithSectionTemplate(
          controlPredicate  = _.attValueOpt("suggest-existing").contains("true"),
          dataFormatVersion = databaseDataFormatVersion
        ).filterNot { case (c, _) => alreadyIndexedPaths.contains(pathString(c.path)) }

      bySubElementOrClass ++ bySuggestExisting
    }

    val distinctValuesOpt = searchVersionOpt.toSeq.map { searchVersion =>
      val dynamicControlPaths = indexedControlBindPathHolders.filter { case (controlInfo, _) =>
        // Is the control databound/dynamic or open-selection single control (e.g. Searchable Combobox)?
        isDataboundControl(controlInfo.control) || isOpenSelectionSingleControl(controlInfo.control)
      }.map { case (controlInfo, _) =>
        pathString(controlInfo.path)
      }

      // Retrieve distinct values for all dynamic controls
      PersistenceApi.distinctValues(appForm, searchVersion, dynamicControlPaths)
    }

    val distinctValuesByControlPath = distinctValuesOpt.flatMap(_.controls).map { controlDetails =>
      controlDetails.path -> controlDetails.distinctValues
    }.toMap

    val rawControls = indexedControlBindPathHolders map {
      case (ControlBindPathHoldersResources(control, bind, path, _, resources), sectionNameOpt) =>
        val controlName = FormRunner.getControlName(control)
        val controlPath = pathString(path)

        val resourcesWithDynamicItems = distinctValuesByControlPath.get(controlPath) match {
          case Some(distinctValues) =>
            withDynamicItems(resources, distinctValues, preserveStaticItems = isOpenSelectionSingleControl(control))
          case None =>
            resources
        }

        IndexedControl(
          name               = controlName,
          xpath              = controlPath,
          xsType             = (bind /@ "type" map (_.stringValue)).headOption getOrElse "xs:string",
          control            = effectiveIndexedControlName(control),
          summarySettings    = summarySettings(control),
          staticallyRequired = isBindRequired(bind),
          htmlLabel          = FormRunner.hasHTMLMediatype(FormRunner.findControlOrSeparateLabelElem(control)),
          resources          = resourcesWithDynamicItems.toList,
          controlElem        = includeControlElem option control,
          sectionNameOpt     = sectionNameOpt
        )
    }

    val customOrder = FormRunnerSummaryOrder.readSummaryControlColumns(ctx.metadataRootElemOpt)
    val controls    =
      FormRunnerSummaryOrder.sortBySummaryOrder(rawControls, customOrder) { ic =>
        FormRunnerSummaryOrder.SummaryControlColumn(ic.name, ic.sectionNameOpt)
      }

    SearchableValues(
      controls        = controls,
      createdBy       = distinctValuesOpt.flatMap(_.createdBy),
      lastModifiedBy  = distinctValuesOpt.flatMap(_.lastModifiedBy),
      workflowStage   = distinctValuesOpt.flatMap(_.workflowStage)
    )
  }

  private val ExactMatchControls = Set(
    "number",
    "currency",
    "percentage",
    "date",
    "time",
    "datetime",
    "dropdown-date",
    "fields-date",
    "yesno-input",
    "checkbox-input"
  )

  def matchForControl(control: String): String =
    if (FormRunner.isMultipleSelectionControl(control))
      "token"
    else if (FormRunner.isSingleSelectionControl(control) || ExactMatchControls(control))
      "exact"
    else
      "substring"

  def summarySettings(control: NodeInfo): SummarySettings = {

    // Check the presence/absence of a given sub-element for a given control
    def setting(control: NodeInfo, elementName: String, attOpt: Option[String] = None): Boolean =
      (control / elementName).headOption match {
        // An optional attribute is checked (default value: true)
        case Some(element) if attOpt.forall(element.attValueNonBlankOpt(_).forall(_ == "true")) =>

          SimpleConstraint.satisfiedForUserRolesFromCurrentSession(
            rolesOpt      = element.attValueNonBlankOpt("require-role"),
            constraintOpt = element.attValueNonBlankOpt("require-role-constraint")
          )

        case _ =>
          false
      }

    (control / "*:index").headOption match {
      case Some(index) =>
        // Look for settings in control sub-elements (current and legacy format)
        val show   = setting(index, "*:summary-show",    Some("column"))
        val search = setting(index, "*:summary-show",    Some("search")) || setting(index, "*:summary-search")
        val edit   = setting(index, "*:allow-bulk-edit", None          ) || setting(index, "*:summary-edit")

        SummarySettings(
          // #5994: keep show/search separate for now (for compatibility reasons), but we'd like to have a single setting ideally
          show          = show,
          search        = search,
          // #6010: edit setting enabled only if show and/or search enabled as well
          edit          = (show || search) && edit,
          editProcess   = (index / "*:allow-bulk-edit"     /@ "process"  ).headOption.map(_.stringValue),
          sortDirection = (index / "*:default-sort-column" /@ "direction").headOption.map(_.stringValue)
        )

      case None =>
        // Control sub-elements not present, use control classes (legacy)
        SummarySettings(
          show          = control.attClasses(FRSummaryShow),
          search        = control.attClasses(FRSummarySearch),
          edit          = false,
          editProcess   = None,
          sortDirection = None
        )
    }
  }
}
