/**
 * Copyright (C) 2013 Orbeon, Inc.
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

import cats.syntax.option.*
import org.orbeon.connection.ConnectionResult
import org.orbeon.dom.QName
import org.orbeon.oxf.externalcontext.ExternalContext
import org.orbeon.oxf.fr.FormRunnerCommon.*
import org.orbeon.oxf.fr.definitions.ControlValue
import org.orbeon.oxf.fr.library.FRComponentParamSupport
import org.orbeon.oxf.util.*
import org.orbeon.oxf.util.CollectionUtils.*
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.PathUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.action.XFormsAPI.topLevelInstance
import org.orbeon.oxf.xforms.analysis.ElementAnalysis
import org.orbeon.oxf.xforms.analysis.controls.{ComponentControl, RepeatControl}
import org.orbeon.oxf.xforms.analysis.model.StaticBind
import org.orbeon.oxf.xforms.control.*
import org.orbeon.oxf.xforms.control.controls.{XFormsOutputControl, XFormsSelect1Control, XFormsSelectControl, XFormsUploadControl}
import org.orbeon.oxf.xforms.event.EventCollector.ErrorEventCollector
import org.orbeon.oxf.xforms.function.XFormsFunction
import org.orbeon.oxf.xforms.itemset.ItemsetSupport
import org.orbeon.oxf.xforms.model.{BindIteration, BindNode, BindVariableResolver, InstanceData, RuntimeBind, XFormsModel}
import org.orbeon.oxf.xforms.submission.SubmissionUtils
import org.orbeon.oxf.xforms.xbl.XBLContainer
import org.orbeon.oxf.xforms.{ControlTree, NodeInfoFactory, StaticStateGlobalOps, XFormsContainingDocument}
import org.orbeon.saxon.om.{Item, NodeInfo, SequenceIterator}
import org.orbeon.saxon.value.SequenceExtent
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.NodeInfoConversions
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xbl.OpenSelectSupport
import org.orbeon.xforms.xbl.Scope
import org.orbeon.xforms.{XFormsId, XFormsNames}
import shapeless.syntax.typeable.typeableOps

import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.util.Try


trait FormRunnerActionsOps extends FormRunnerBaseOps {

  import FormRunnerActionsOpsPrivate.*

  // Resolve target data nodes from an action source and a target control.
  //
  // Must be called from an XPath expression.
  //
  // As of 2014-01-31:
  //
  // - the source of an action is a concrete
  //     - control
  //     - or model
  // - the target
  //     - is a control name
  //     - which must correspond to an existing control (statically)
  //     - the control must be a value control (or at least a single-node binding control)
  //
  // We first try to resolve a concrete target control based on the source and the control name. If that works, great,
  // we then find the bound nodes if any. This returns:
  //
  // - 0 to n node if `followIndexes = false` (2018-12-13: that seems to be the case based on the code!)
  // - 0 to n nodes if `followIndexes = true` (since 2016-02-25).
  //
  // If no node is returned above, this means that no target controls are relevant. We fall back to searching binds.
  // We first identify a bind for the source, if any. Then resolve the target bind. This returns 0 to n nodes. The
  // `followIndexes` is ignored when searching binds.
  //
  // Other considerations:
  //
  // - in the implementation below, the source can also directly refer to a bind
  // - if the source is not found, the target is resolved from the enclosing model
  //
  // If would be good if the "find closest" algorithm was written once only for both binds and controls! Currently
  // (2016-02-29) it's not the case.
  //
  //@XPathFunction
  def resolveTargetRelativeToActionSource(
    actionSourceAbsoluteId : String,
    targetControlName      : String,
    followIndexes          : Boolean,
    libraryName            : String
  ): SequenceIterator =
    resolveTargetRelativeToActionSource(
      actionSourceAbsoluteId,
      targetControlName,
      followIndexes,
      libraryName,
      sectionName = null
    )

  //@XPathFunction
  def resolveTargetRelativeToActionSource(
    actionSourceAbsoluteId : String,
    targetControlName      : String,
    followIndexes          : Boolean,
    libraryName            : String,
    sectionName            : String
  ): SequenceIterator = {
    implicit val xfc: XFormsFunction.Context = XFormsFunction.context
    resolveTargetRelativeToActionSourceOpt(
      actionSourceAbsoluteId,
      targetControlName,
      followIndexes,
      Option(sectionName).flatMap(_.trimAllToOpt).map(Right.apply)
        .orElse(Option(libraryName).flatMap(_.trimAllToOpt).map(Left.apply))
    ).map(_.toList) // https://github.com/orbeon/orbeon-forms/issues/6016
  }

  //@XPathFunction
  def resolveTargetRelativeToActionSourceFromBinds(
    actionSourceAbsoluteId : String,
    targetControlName      : String
  ): SequenceIterator = {

    val xfc = XFormsFunction.context

    resolveTargetRelativeToActionSourceFromControlsFromBindOpt(
      xfc.container,
      xfc.modelOpt,
      xfc.sourceEffectiveId,
      actionSourceAbsoluteId,
      targetControlName
    ).map(_.toList) // https://github.com/orbeon/orbeon-forms/issues/6016
  }

  //@XPathFunction
  def resolveTargetRelativeToActionSourceFromBinds(
    actionSourceAbsoluteId : String,
    targetControlName      : String,
    at                     : String
  ): SequenceIterator = {

    val xfc = XFormsFunction.context

    resolveTargetRelativeToActionSourceFromControlsFromBindWithAtOpt(
      xfc.container,
      xfc.modelOpt,
      xfc.sourceEffectiveId,
      actionSourceAbsoluteId,
      targetControlName,
      at
    ).map(_.toList)
  }

  //@XPathFunction
  def resolveTargetControlIdsRelativeToActionSource(
    actionSourceAbsoluteId : String,
    targetControlStaticId  : String,
    at                     : String
  ): SequenceIterator =
    resolveTargetControlIdsRelativeToActionSource(
      actionSourceAbsoluteId,
      targetControlStaticId,
      at,
      ""
    )

  //@XPathFunction
  def resolveTargetControlIdsRelativeToActionSource(
    actionSourceAbsoluteId : String,
    targetControlStaticId  : String,
    at                     : String,
    sectionName            : String
  ): SequenceIterator = {

    val xfc = XFormsFunction.context
    val doc = xfc.containingDocument

    doc.synchronizeAndRefresh()

    val ops  = doc.staticOps
    val tree = doc.controls.getCurrentControlTree

    val tokens =
      Option(at)
        .map(_.trimAllToEmpty.splitTo[List]().map(TargetPosition.fromString))
        .getOrElse(Nil)

    val resolvedAbsoluteIds: List[String] =
      if (tree.children.isEmpty) {
        Nil
      } else {
        Option(targetControlStaticId).flatMap(_.trimAllToOpt).toList.flatMap { staticId =>
          Option(sectionName).flatMap(_.trimAllToOpt) match {
            case Some(secName) =>
              tree.getSectionTemplateControls.iterator
                .filter(st => FRComponentParamSupport.closestAncestorSectionName(st).contains(secName))
                .flatMap(_.innerRootControlOpt)
                .toList
                .flatMap { root =>
                  Option(root.container.innerScope.prefixedIdForStaticId(staticId)).toList.flatMap { targetPrefixedId =>
                    val effectiveIds =
                      if (tokens.isEmpty) {
                        Controls.resolveControlsEffectiveIds(
                          ops               = ops,
                          tree              = tree,
                          sourceEffectiveId = root.effectiveId,
                          targetPrefixedId  = targetPrefixedId,
                          followIndexes     = true
                        )
                      } else {
                        resolveControlEffectiveIdsWithAt(
                          ops                    = ops,
                          tree                   = tree,
                          container              = root.container,
                          actionSourceAbsoluteId = root.absoluteId,
                          sourceEffectiveId      = root.effectiveId,
                          targetPrefixedId       = targetPrefixedId,
                          targetStaticId         = staticId,
                          tokens                 = tokens,
                          at                     = at
                        )
                      }
                    effectiveIds.map(XFormsId.effectiveIdToAbsoluteId)
                  }
                }
            case None =>
              val rawSourceEffectiveId =
                Option(actionSourceAbsoluteId)
                  .flatMap(_.trimAllToOpt)
                  .filter(XFormsId.isAbsoluteId)
                  .map(XFormsId.absoluteIdToEffectiveId)
                  .getOrElse(xfc.sourceEffectiveId)

              val targetPrefixedIdOpt =
                Option(xfc.container.innerScope.prefixedIdForStaticId(staticId))
                  .orElse {
                    Try(ops.scopeForPrefixedId(XFormsId.getPrefixedId(rawSourceEffectiveId)))
                      .toOption
                      .flatMap(s => Option(s.prefixedIdForStaticId(staticId)))
                  }

              targetPrefixedIdOpt.toList.flatMap { targetPrefixedId =>
                val targetScope = ops.scopeForPrefixedId(targetPrefixedId)
                val sourceEffectiveId =
                  Try(ops.scopeForPrefixedId(XFormsId.getPrefixedId(rawSourceEffectiveId)))
                    .toOption
                    .filter(_ == targetScope)
                    .map(_ => rawSourceEffectiveId)
                    .orElse(xfc.container.associatedControlOpt.map(_.effectiveId))
                    .getOrElse(rawSourceEffectiveId)

                val effectiveIds =
                  if (tokens.isEmpty) {
                    Controls.resolveControlsEffectiveIds(
                      ops               = ops,
                      tree              = tree,
                      sourceEffectiveId = sourceEffectiveId,
                      targetPrefixedId  = targetPrefixedId,
                      followIndexes     = true
                    )
                  } else {
                    resolveControlEffectiveIdsWithAt(
                      ops                    = ops,
                      tree                   = tree,
                      container              = xfc.container,
                      actionSourceAbsoluteId = actionSourceAbsoluteId,
                      sourceEffectiveId      = sourceEffectiveId,
                      targetPrefixedId       = targetPrefixedId,
                      targetStaticId         = staticId,
                      tokens                 = tokens,
                      at                     = at
                    )
                  }

                effectiveIds.map(XFormsId.effectiveIdToAbsoluteId)
              }
          }
        }
      }

    resolvedAbsoluteIds
  }

  //@XPathFunction
  def controlVariableValue(
    targetControlName : String,
    libraryName       : String
  ): SequenceIterator = {
    implicit val xfc: XFormsFunction.Context = XFormsFunction.context
    resolveTargetRelativeToActionSourceOpt(
      actionSourceAbsoluteId  = XFormsId.effectiveIdToAbsoluteId(XFormsFunction.context.sourceEffectiveId),
      targetControlName       = targetControlName,
      followIndexes           = false,
      libraryOrSectionNameOpt = libraryName.trimAllToOpt.map(Left.apply)
    ).map(_.toList) // https://github.com/orbeon/orbeon-forms/issues/6016
  }

  def resolveActionSourceAbsoluteId(
    actionSourceOrActionId: String
  )(implicit
    xfc                   : XFormsFunction.Context
  ): String =
    if (XFormsId.isAbsoluteId(actionSourceOrActionId))
      actionSourceOrActionId
    else
      xfc.containingDocument.getAttribute(actionSourceOrActionId, "action-source") match {
        case Some(v: SequenceExtent) if v.getLength > 0 => v.itemAt(0).getStringValue
        case Some(v: Item)                              => v.getStringValue
        case _                                          => actionSourceOrActionId
      }

  // https://github.com/orbeon/orbeon-forms/issues/6837
  //@XPathFunction
  def controlVariableValueForAction(
    actionSourceOrActionId: String,
    targetControlName     : String,
    libraryName           : String
  ): SequenceIterator = {
    implicit val xfc: XFormsFunction.Context = XFormsFunction.context
    resolveTargetRelativeToActionSourceOpt(
      actionSourceAbsoluteId  = resolveActionSourceAbsoluteId(actionSourceOrActionId),
      targetControlName       = targetControlName,
      followIndexes           = false,
      libraryOrSectionNameOpt = libraryName.trimAllToOpt.map(Left.apply)
    ).map(_.toList) // https://github.com/orbeon/orbeon-forms/issues/6016
  }

  def findControlValue(control: XFormsControl, collector: ErrorEventCollector): Option[ControlValue] =
    control
      .narrowTo[XFormsSingleNodeControl]
      .filter(_.isRelevant)
      .collect {
      case c: XFormsSelectControl  =>
        val selectedItems = c.findSelectedItems(collector)
        ControlValue.MultipleControlValue(
          storageValue    = c.getValue(collector),
          formattedValues = selectedItems.map(_.label.label),
          isHtml          = selectedItems.exists(_.label.isHTML)
        )
      case c: XFormsSelect1Control =>
        val selectedItemOpt = c.findSelectedItem(collector)
        ControlValue.SingleControlValue(
          storageValue   = c.getValue(collector),
          formattedValue = selectedItemOpt.map(_.label.label),
          isHtml         = selectedItemOpt.exists(_.label.isHTML)
        )
      case c: XFormsValueComponentControl if c.staticControl.commonBinding.modeSelection =>
        ItemsetSupport.findSelectionControl(c) match {
          case Some(selectControl: XFormsSelectControl) =>
            val storageValue = c.getValue(collector)
            if (isOpenSelection(c, collector)) {
              val itemsetItemsByValue =
                selectControl
                  .getItemset(collector)
                  .allItemsWithValueIterator(reverse = false)
                  .collect { case (item, Left(v)) => v -> item }
                  .toMap
              val tokens = storageValue.splitTo[List]()
              ControlValue.MultipleControlValue(
                storageValue    = storageValue,
                formattedValues = tokens.map(v => itemsetItemsByValue.get(v).map(_.label.label).getOrElse(OpenSelectSupport.decodeToken(v))),
                isHtml          = tokens.exists(v => itemsetItemsByValue.get(v).exists(_.label.isHTML))
              )
            } else {
              val selectedItems = selectControl.findSelectedItems(collector)
              ControlValue.MultipleControlValue(
                storageValue    = storageValue,
                formattedValues = selectedItems.map(_.label.label),
                isHtml          = selectedItems.exists(_.label.isHTML)
              )
            }
          case Some(select1Control) =>
            val storageValue = c.getValue(collector)
            if (c.staticControl.format.isDefined) {
              ControlValue.SingleControlValue(
                storageValue   = storageValue,
                formattedValue = c.getFormattedValue(collector).orElse("".some),
                isHtml         = false
              )
            } else {
              // HACK for https://github.com/orbeon/orbeon-forms/issues/4042
              val itemOpt =
                if (c.staticControl.qName == QName("dropdown-select1", XMLNames.FRNamespace))
                  select1Control.findSelectedItem(collector) filter (_.value match {
                    case Left(v) if v.nonAllBlank => true
                    case _                        => false
                  })
                else
                  select1Control.findSelectedItem(collector)

              val openFallbackOpt =
                Option.when(itemOpt.isEmpty && storageValue.nonAllBlank && isOpenSelection(c, collector))(storageValue)

              ControlValue.SingleControlValue(
                storageValue   = storageValue,
                formattedValue = itemOpt.map(_.label.label).orElse(openFallbackOpt).orElse("".some), // use a blank string so we get `N/A` in the end
                isHtml         = itemOpt.exists(_.label.isHTML)
              )
            }
          case None =>
            throw new IllegalStateException
        }
      case c: XFormsOutputControl =>
        // Special case: if there is a "Calculated Value" control, but which has a blank value in the
        // instance and no initial/calculated expressions, then consider that this control doesn't have
        // a formatted value.
        val noCalculationAndIsEmpty =
          ! c.bind.get.staticBind.hasDefaultOrCalculateBind && c.getValue(collector).trimAllToOpt.isEmpty

        val formattedValue =
          if (noCalculationAndIsEmpty)
            None
          else
            c.getFormattedValue(collector) orElse Option(c.getValue(collector))

        ControlValue.SingleControlValue(c.getValue(collector), formattedValue, isHtml = isHtmlValueControl(c))
      case c if frc.isAttachmentControl(c.staticControl) =>
        if (frc.isMultipleAttachmentControl(c.staticControl)) {
          val items = c.boundNodeOpt.toList.flatMap(_.child("_")).filter(_.getStringValue.nonAllBlank)
          ControlValue.MultipleControlValue(
            storageValue    = items.map(_.getStringValue).mkString(" "),
            formattedValues = items.flatMap(_.attValueOpt("filename")),
            isHtml          = false
          )
        } else {
          ControlValue.SingleControlValue(
            storageValue   = c.boundNodeOpt.map(_.getStringValue).getOrElse(""),
            formattedValue = c.boundNodeOpt.flatMap(_.attValueOpt("filename")),
            isHtml         = false
          )
        }
      case c: XFormsValueControl =>
        ControlValue.SingleControlValue(
          storageValue   = c.getValue(collector),
          formattedValue = c.getFormattedValue(collector) orElse Option(c.getValue(collector)),
          isHtml         = isHtmlValueControl(c)
        )
    }

  // Is the control a formatted text control or a control with a "text/html" media type?
  private def isHtmlValueControl(c: XFormsControl): Boolean =
    c.staticControl.qName == TinymceQName ||
    c.staticControl.attributeValueOpt(XFormsNames.MEDIATYPE_QNAME).contains(ContentTypes.HtmlContentType)

  private val TinymceQName = QName("tinymce", XMLNames.FRNamespace)

  private def resolveTargetRelativeToActionSourceFromControlsUseSectionNameOpt(
    container        : XBLContainer,
    targetControlName: String,
    followIndexes    : Boolean,
    sectionName      : String
  ): Option[Iterator[NodeInfo]] = {

    val resolvedSectionsIt =
      container.containingDocument.controls.getCurrentControlTree.getSectionTemplateControls.iterator collect {
        case st if FRComponentParamSupport.closestAncestorSectionName(st).contains(sectionName) => st
      }

    val nestedIt =
      resolvedSectionsIt map { section =>

        section.innerRootControlOpt.flatMap( root =>
          resolveTargetRelativeToActionSourceFromControlsOpt(
            container              = root.container,
            actionSourceAbsoluteId = root.absoluteId,
            targetControlName      = targetControlName,
            followIndexes          = followIndexes
          )
        )
      }

    val it = nestedIt.flatten.flatten

    it.nonEmpty option it
  }

  private def resolveTargetRelativeToActionSourceFromControlsUseLibraryOpt(
    container              : XBLContainer,
    actionSourceAbsoluteId : String,
    targetControlName      : String,
    followIndexes          : Boolean,
    libraryName            : String
  ): Option[Iterator[NodeInfo]] = {

    // Use "library name" because this becomes the section name in the XBL component:
    //
    // - `component:my-address`
    // - `xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/(orbeon|acme)/library"`
    //
    // We obviously don't know the enclosing form's enclosing section name when producing the section
    // template XBL. So we can only rely on the component name.
    //
    // What we'd like to say is "get the value from a section component coming from library `acme`'s
    // section `my-address". But since control names are unique in the library, we don't need to
    // specify the section name. So we only need to specify the library name.
    //
    // However we could still find multiple *instances* of a given control:
    //
    // - in repeats
    // - and/or when multiple instances of a same section template are present in the form

    val libraryUri = FormRunner.libraryUriFromName(libraryName)

    // All the section template controls from the given library
    val allSectionTemplateControlsForLibrary =
      container.containingDocument.controls.getCurrentControlTree.getSectionTemplateControls.toList collect {
        case s if s.staticControl.namespaceURI == libraryUri && s.isRelevant => s
      }

    val uniqueSectionTemplateControlsForLibraryStaticIds =
      allSectionTemplateControlsForLibrary.map(_.staticControl.staticId).to(mutable.LinkedHashSet)

    // The function can be called from multiple places, but we expect that it can be called:
    //
    // 1. from within a library section
    // 2. from the top-level scope
    //
    val resolvingSourceControlEffectiveId = {

      val containingSectionTemplateControlAndAppOpt =
        container.ancestorsIterator.flatMap(_.associatedControlOpt).flatMap(control =>
          frc.findAppFromSectionTemplateUri(control.staticControl.namespaceURI).map(control ->)).nextOption()

      containingSectionTemplateControlAndAppOpt match {
        case Some((containingSection, _)) => containingSection.effectiveId
        case None                         => XFormsId.absoluteIdToEffectiveId(actionSourceAbsoluteId)
        // TODO: CHECK container.associatedControlOpt.getOrElse(container.containingDocument)
      }
    }

    val resolvedSectionsIt =
      uniqueSectionTemplateControlsForLibraryStaticIds.iterator flatMap { uniqueSectionTemplateControlsStaticId =>
        Controls.resolveControlsById(
          containingDocument       = container.containingDocument,
          sourceControlEffectiveId = resolvingSourceControlEffectiveId,
          targetStaticId           = uniqueSectionTemplateControlsStaticId,
          followIndexes            = followIndexes
        ).iterator.collect { case section: XFormsComponentControl => section }
      }

    val nestedIt =
      resolvedSectionsIt map { section =>

        section.innerRootControlOpt.flatMap(root =>
          resolveTargetRelativeToActionSourceFromControlsOpt(
            container              = root.container,
            actionSourceAbsoluteId = root.absoluteId,
            targetControlName      = targetControlName,
            followIndexes          = followIndexes
          )
        )
      }

    val it = nestedIt.flatten.flatten

    it.nonEmpty option it
  }

  def resolveTargetRelativeToActionSourceFromControlsOpt(
    container              : XBLContainer,
    actionSourceAbsoluteId : String,
    targetControlName      : String,
    followIndexes          : Boolean
  ): Option[Iterator[NodeInfo]] = {

    val findControls =
      Controls.resolveControlsById(
        containingDocument       = container.containingDocument,
        sourceControlEffectiveId = XFormsId.absoluteIdToEffectiveId(actionSourceAbsoluteId),
        targetStaticId           = controlId(targetControlName),
        followIndexes            = followIndexes
      )

    val boundNodes =
      findControls
        .collect { case control: XFormsSingleNodeControl if control.isRelevant => control.boundNodeOpt }
        .flatten

    boundNodes.nonEmpty option boundNodes.iterator
  }

  def resolveTargetRelativeToActionSourceFromControlsFromBindOpt(
    container              : XBLContainer,
    modelOpt               : Option[XFormsModel],
    sourceEffectiveId      : String,
    actionSourceAbsoluteId : String,
    targetControlName      : String
  ): Option[Iterator[Item]] = {

      def findBindForSource =
        container
          .resolveObjectByIdInScope(sourceEffectiveId, actionSourceAbsoluteId)
          .collect {
            case control: XFormsSingleNodeControl if control.isRelevant => control.bind
            case runtimeBind: RuntimeBind                               => Some(runtimeBind)
          }
          .flatten

      def findBindNodeForSource =
        for (sourceRuntimeBind <- findBindForSource)
        yield
          sourceRuntimeBind.getOrCreateBindNode(1) // a control bound via `bind` always binds to the first item

      for {
        model             <- modelOpt
        modelBinds        <- model.modelBindsOpt
        targetStaticBind  <- model.staticModel.bindsById.get(bindId(targetControlName))
        value             <- BindVariableResolver.resolveClosestBind(modelBinds, findBindNodeForSource, targetStaticBind)
      } yield
        value
    }

  def resolveTargetRelativeToActionSourceFromControlsFromBindWithAtOpt(
    container              : XBLContainer,
    modelOpt               : Option[XFormsModel],
    sourceEffectiveId      : String,
    actionSourceAbsoluteId : String,
    targetControlName      : String,
    at                     : String
  ): Option[Iterator[Item]] = {
    val tokens = at.trimAllToEmpty.splitTo[List]().map(TargetPosition.fromString)

    if (tokens.isEmpty) {
      resolveTargetRelativeToActionSourceFromControlsFromBindOpt(
        container,
        modelOpt,
        sourceEffectiveId,
        actionSourceAbsoluteId,
        targetControlName
      )
    } else {
      modelOpt.flatMap { model =>
        model.modelBindsOpt.flatMap { modelBinds =>
          model.staticModel.bindsById.get(bindId(targetControlName)).map { targetStaticBind =>
            val targetAncestorOrSelf = targetStaticBind.ancestorOrSelfBinds.reverse
            val targetControlAnalysisOpt =
              Option(container.innerScope.prefixedIdForStaticId(controlId(targetControlName)))
                .flatMap(container.partAnalysis.findControlAnalysis)

            val targetRepeatsRootToLeaf =
              targetControlAnalysisOpt.toList.flatMap(a =>
                a.ancestorRepeats.filter(_.scope == a.scope).reverse
              )

            val repeatIterationBindIds =
              findRepeatIterationBindIds(targetAncestorOrSelf, targetRepeatsRootToLeaf, targetControlAnalysisOpt.map(_.scope))

            if (repeatIterationBindIds.isEmpty) {
              val allItems =
                searchDescendantRuntimeBindsWithAt(targetAncestorOrSelf, modelBinds.topLevelBinds, Map.empty)
                  .flatMap(_.items.asScala.iterator)
                  .toList
              if (tokens.size == 1)
                selectItemsAtPosition(allItems, tokens.head)
              else
                throw new IllegalArgumentException(s"too many `at` tokens (`$at`) specified for control `$targetControlName`")
            } else {
              val totalDepth = repeatIterationBindIds.size
              if (tokens.size > totalDepth)
                throw new IllegalArgumentException(s"too many `at` tokens (`$at`) specified for control `$targetControlName`")

              val commonIndexesRootToLeaf =
                targetControlAnalysisOpt
                  .map(a => findCommonRepeatIndexes(container, actionSourceAbsoluteId, targetRepeatsRootToLeaf, a.scope))
                  .getOrElse(Nil)

              val commonDepth    = commonIndexesRootToLeaf.size
              val remainingDepth = totalDepth - commonDepth

              val positions =
                if (tokens.size <= remainingDepth)
                  commonIndexesRootToLeaf.map(TargetPosition.Specific.apply) ::: padTargetPositions(tokens, remainingDepth)
                else
                  padTargetPositions(tokens, totalDepth)

              val positionByBindId = repeatIterationBindIds.zip(positions).toMap

              searchDescendantRuntimeBindsWithAt(targetAncestorOrSelf, modelBinds.topLevelBinds, positionByBindId)
                .flatMap(_.items.asScala.iterator)
            }
          }
        }
      }
    }
  }

  def resolveTargetRelativeToActionSourceOpt(
    actionSourceAbsoluteId : String,
    targetControlName      : String,
    followIndexes          : Boolean,
    libraryOrSectionNameOpt: Option[Either[String, String]]
  )(implicit
    xfc                    : XFormsFunction.Context
  ): Option[Iterator[Item]] = {

    val container = xfc.container

    val result = {
      libraryOrSectionNameOpt match {
        case Some(Left(libraryName)) =>
          resolveTargetRelativeToActionSourceFromControlsUseLibraryOpt(
            container,
            actionSourceAbsoluteId,
            targetControlName,
            followIndexes,
            libraryName
          )
        case Some(Right(sectionName)) if sectionName.isAllBlank =>
          resolveTargetRelativeToActionSourceFromControlsOpt(
            xfc.containingDocument,
            XFormsId.effectiveIdToAbsoluteId(Names.FormModel),
            targetControlName,
            followIndexes
          )
        case Some(Right(sectionName)) =>
          resolveTargetRelativeToActionSourceFromControlsUseSectionNameOpt(
            container,
            targetControlName,
            followIndexes,
            sectionName.trimAllToEmpty
          )
        case None =>
          resolveTargetRelativeToActionSourceFromControlsOpt(
            container,
            actionSourceAbsoluteId,
            targetControlName,
            followIndexes
          )
      }
    } orElse
      resolveTargetRelativeToActionSourceFromControlsFromBindOpt(
        container,
        xfc.modelOpt,
        xfc.sourceEffectiveId,
        actionSourceAbsoluteId,
        targetControlName
      )

    result
  }

  // Find the node which must store itemset map information
  //
  // - if the target is not under a repeat rooted at a common ancestor, there is no node to return
  // - otherwise, if there is a common ancestor repeat, return the node to which the common iteration binds
  // - otherwise, return the root element of the instance
  //
  //@XPathFunction
  def findItemsetMapNode(
    actionSourceAbsoluteId : String,
    targetControlName      : String,
    formInstance           : NodeInfo
  ): Option[NodeInfo] = {

    val doc = XFormsFunction.context.containingDocument

    val sourceEffectiveId = XFormsId.absoluteIdToEffectiveId(actionSourceAbsoluteId)
    val sourcePrefixedId  = XFormsId.getPrefixedId(sourceEffectiveId)
    val scope             = doc.staticOps.scopeForPrefixedId(sourcePrefixedId)
    val targetPrefixedId  = scope.prefixedIdForStaticId(controlId(targetControlName))

    val (ancestorRepeatPrefixedIdOpt, commonIndexesLeafToRoot, remainingRepeatPrefixedIdsLeafToRoot) =
      Controls.getStaticRepeatDetails(
        ops               = doc .staticOps,
        sourceEffectiveId = sourceEffectiveId,
        targetPrefixedId  = targetPrefixedId
      )

    remainingRepeatPrefixedIdsLeafToRoot.lastOption match {
      case None =>
        None
      case Some(_) =>
        ancestorRepeatPrefixedIdOpt match {
          case Some(ancestorRepeatPrefixedId) =>

            val tree = doc.controls.getCurrentControlTree

            val repeat =
              tree.findRepeatControl(ancestorRepeatPrefixedId + Controls.buildSuffix(commonIndexesLeafToRoot.tail.reverse)) getOrElse
                (throw new IllegalStateException)

            val iterationBoundNode = repeat.children(commonIndexesLeafToRoot.head - 1).boundNodeOpt

            // For section templates we must make sure we don't return a node which is not within the template instance
            iterationBoundNode filter (_.root == formInstance.root) orElse Some(formInstance)

          case None =>
            Some(formInstance)
        }
    }
  }

  //@XPathFunction
  def findRepeatedControlsForTarget(actionSourceAbsoluteId: String, targetControlName: String): List[String] = {

    val controlsIt =
      Controls.iterateAllRepeatedControlsForTarget(
        XFormsFunction.context.containingDocument,
        XFormsId.absoluteIdToEffectiveId(actionSourceAbsoluteId),
        controlId(targetControlName)
      )

    controlsIt.map(_.effectiveId).map(XFormsId.effectiveIdToAbsoluteId).toList
  }

  //@XPathFunction
  def addToItemsetMap(map: String, controlName: String, itemsetId: String): String =
    encodeSimpleQuery((controlName -> itemsetId) :: decodeSimpleQuery(removeFromItemsetMap(map, controlName)))

  //@XPathFunction
  def removeFromItemsetMap(map: String, controlName: String): String =
    encodeSimpleQuery(decodeSimpleQuery(map) filterNot (_._1 == controlName))

  // Check all ancestors of `startNode` to find all itemset mappings. If the result is not empty, update elements
  // with matching names in the given template to add an `fr:itemsetid` attribute.
  //@XPathFunction
  def updateTemplateFromInScopeItemsetMaps(startNode: NodeInfo, template: NodeInfo): NodeInfo = {

    import XMLNames.*

    val allMappings =
      (startNode ancestor *).toList    flatMap // `toList` for `keepDistinctBy`, see comments
      (_ attValueOpt FRItemsetMapTest) flatMap
      decodeSimpleQuery                keepDistinctBy // for a given name, keep the first (from leaf to root) mapping
      (_._1)

    if (allMappings.isEmpty) {
      template
    } else {
      val newDoc = NodeInfoConversions.extractAsMutableDocument(template)

      val map = allMappings.toMap
      val allNames = map.keySet

      newDoc descendant * filter { e =>
        allNames(e.localname)
      } foreach { e =>
        XFormsAPI.insert(
          into   = e,
          origin = NodeInfoFactory.attributeInfo(FRItemsetIdQName, map(e.localname))
        )
      }

      newDoc
    }
  }

  // All itemset ids referenced either by `@fr:itemsetid` or `@fr:itemsetmap`
  def itemsetIdsInUse(instance: NodeInfo): Set[String] = {

    def attributesValues(test: Test) =
      instance.rootElement descendantOrSelf * att test map (_.stringValue)

    val uniqueIdsFromItemsetIds  = attributesValues(XMLNames.FRItemsetId).to(Set)
    val uniqueIdsFromItemsetMaps = (attributesValues(XMLNames.FRItemsetMap) flatMap (mapValue => decodeSimpleQuery(mapValue) map (_._2))).to(Set)

    uniqueIdsFromItemsetIds ++ uniqueIdsFromItemsetMaps
  }

  //@XPathFunction
  def garbageCollectMetadataItemsets(instance: NodeInfo): Unit =
    (instance.rootElement child XMLNames.FRMetadata).headOption.foreach { metadataElem =>

      val uniqueIdsInUse = itemsetIdsInUse(instance)

      XFormsAPI.delete(metadataElem child "itemset" filterNot (uniqueIdsInUse contains _.id))

      if (! metadataElem.hasChildElement)
        XFormsAPI.delete(metadataElem)
    }

  // Candidate for Scala 3 enums!
  sealed trait PositionType
  object PositionType {
    case object Start            extends PositionType
    case object End              extends PositionType
    case object None             extends PositionType
    case class  Specific(p: Int) extends PositionType

    def fromString(s: String): PositionType =
      s match {
        case "start"  => Start
        case "end"    => End
        case "none"   => None
        case maybeInt => maybeInt.toIntOption map Specific.apply getOrElse (throw new IllegalArgumentException(maybeInt))
      }

    def asString(p: PositionType): String =
      p match {
        case Start       => "start"
        case End         => "end"
        case None        => "none"
        case Specific(i) => i.toString
      }
  }

  private def findChildElemAtPosition(contextElem: NodeInfo, position: PositionType): Option[NodeInfo] = {
    val children = contextElem child *
    position match {
      case PositionType.Start       => children.headOption
      case PositionType.End         => children.lastOption
      case PositionType.None        => None
      case PositionType.Specific(i) => children.lift(i - 1)
    }
  }

  private def findInsertDeleteElem(containerDetailsString: String): Option[(NodeInfo, String, PositionType)] = {

    def processOne(startElem: NodeInfo, name: String, isRepeat: Boolean, position: PositionType): Option[NodeInfo] = {
      val childOpt = (startElem child name).headOption
      if (isRepeat)
        childOpt flatMap (findChildElemAtPosition(_, position))
      else
        childOpt
    }

    val containerDetails =
      containerDetailsString.splitTo[List]().grouped(3).to(List) map {
        case name :: isRepeat :: position :: Nil => (name, isRepeat.toBoolean, PositionType.fromString(position))
        case _                                   => throw new IllegalArgumentException
      }

    val currentModelOpt =
      Option(XFormsFunction.context).flatMap(_.modelOpt)

    val currentInstanceOpt =
      currentModelOpt.flatMap(_.findInstance(Names.FormInstance)) orElse
        topLevelInstance(Names.FormModel, Names.FormInstance)

    val parentContextElemOpt =
      currentInstanceOpt.flatMap { currentInstance =>
        containerDetails.init.foldLeft(currentInstance.rootElement.some) {
          case (Some(elem), (name, isRepeat, position)) => processOne(elem, name, isRepeat, position)
          case (None, _)                                => None
        }
      }

    parentContextElemOpt flatMap { parentContextElem =>
      val (repeatName, _, position) = containerDetails.last
      (parentContextElem child repeatName).headOption map
        (repeatContextElem => (repeatContextElem, repeatName, position))
    }
  }

  //@XPathFunction
  def repeatAddIteration(containerDetailsString: String, applyDefaults: Boolean): Unit =
    for {
      (repeatContextElem, repeatName, position) <- findInsertDeleteElem(containerDetailsString)
      currentModelOpt                           =  Option(XFormsFunction.context).flatMap(_.modelOpt)
      templateInstance                          <- currentModelOpt.flatMap(_.findInstance(templateId(repeatName))) orElse
                                                     topLevelInstance(Names.FormModel, templateId(repeatName))
      repeatTemplate                            =  templateInstance.rootElement
    } locally {
      XFormsAPI.insert(
        origin               = updateTemplateFromInScopeItemsetMaps(startNode = repeatContextElem, template = repeatTemplate),
        into                 = repeatContextElem,
        before               = if (position == PositionType.Start) findChildElemAtPosition(repeatContextElem, position).toList else Nil,
        after                = findChildElemAtPosition(repeatContextElem, position).toList,
        requireDefaultValues = applyDefaults
      )
    }

  //@XPathFunction
  def repeatRemoveIteration(containerDetailsString: String): Unit =
    for {
      (repeatContextElem, _, position) <- findInsertDeleteElem(containerDetailsString)
    } locally {
      XFormsAPI.delete(ref = findChildElemAtPosition(repeatContextElem, position).toList)
    }

  //@XPathFunction
  def repeatClear(containerDetailsString: String): Unit =
    for {
      (repeatContextElem, _, _) <- findInsertDeleteElem(containerDetailsString)
    } locally {
      XFormsAPI.delete(ref = repeatContextElem child *)
    }

  // This function gathers information from the source of the form definition which are harder to obtain at
  // runtime when actually running the `fr:repeat-add-iteration` and other similar actions.
  //@XPathFunction
  def findContainerDetailsCompileTime(
    inDoc                     : NodeInfo,
    repeatedGridOrSectionName : String,
    atOrNull                  : String,
    lastIsNone                : Boolean // for `fr:repeat-clear` where the last position must not be specified
  ): SequenceIterator =
    findContainerDetailsCompileTimeImpl(inDoc, repeatedGridOrSectionName, atOrNull, lastIsNone)(new InDocFormRunnerDocContext(inDoc)).toList
    // https://github.com/orbeon/orbeon-forms/issues/6016

  def findContainerDetailsCompileTimeImpl(
    inDoc                     : NodeInfo,
    repeatedGridOrSectionName : String,
    atOrNull                  : String,
    lastIsNone                : Boolean // for `fr:repeat-clear` where the last position must not be specified
  )(implicit
    ctx                       : FormRunnerDocContext
  ): Iterator[String] = {

    val controlOpt =
      frc.findControlByNameUnderXPath(repeatedGridOrSectionName, inDoc) orElse
      frc.findControlByName(repeatedGridOrSectionName)

    val namesWithIsRepeat =
      controlOpt.toList  flatMap
        (frc.findAncestorContainersLeafToRoot(_, includeSelf = true)) map
        (e => (frc.controlNameFromId(e.id), frc.isRepeat(e)))

    val repeatDepth = namesWithIsRepeat count (_._2)

    val positionsIt = {

      val tokens    = atOrNull.trimAllToEmpty.splitTo[List]()
      val maxTokens = if (lastIsNone) repeatDepth - 1 else repeatDepth

      if (tokens.size > maxTokens)
        throw new IllegalArgumentException(s"too many `at` tokens (`${tokens.mkString(" ")}`) specified for control `$repeatedGridOrSectionName`")

      val positionsWithPadding =
        (tokens map PositionType.fromString).reverse.padTo(maxTokens, PositionType.End).reverse :::
          (lastIsNone list PositionType.None)

      positionsWithPadding.iterator
    }

    namesWithIsRepeat.reverseIterator flatMap {
      case (name, isRepeat @ true)  => Iterator(name, isRepeat.toString, PositionType.asString(positionsIt.next()))
      case (name, isRepeat @ false) => Iterator(name, isRepeat.toString, "none")
    }
  }

  val ActionBindingSuffix = "-binding"

  //@XPathFunction
  def actionNameFromBindingId(bindingId: String): String =
    bindingId.substring(0, bindingId.length - ActionBindingSuffix.length)

  //@XPathFunction
  def serviceCallHeaderContext(useIterationContext: Boolean): SequenceIterator =
    XFormsFunction.context.containingDocument
      .getAttribute("fr-service-call-header-context", if (useIterationContext) "iteration" else "original")
      .collect {
        case v: SequenceExtent if v.getLength > 0 => v.itemAt(0)
        case v: Item                              => v
      }
      .toList

  def functionContextForFormRunnerContainingDocument(xfcd: XFormsContainingDocument) =
    XFormsFunction.Context(
      container         = xfcd,
      bindingContext    = formModelOpt.get.getDefaultEvaluationContext,
      sourceEffectiveId = xfcd.effectiveId,
      modelOpt          = formModelOpt,
      bindNodeOpt       = None
    )

  def setServiceRequestValueFromControl(
    actionSourceOrActionId: String,
    targetControlName     : String,
    libraryName           : String,
    destinationNodes      : SequenceIterator,
    metadata              : String,
    isJson                : Boolean
  ): Unit = {

    implicit val xfc: XFormsFunction.Context = XFormsFunction.context

    val destElems =
      Option(destinationNodes)
        .toList
        .flatMap(it => asScalaIterator(it).collect { case n: NodeInfo => n })

    destElems.headOption.foreach { targetElem =>

      val effectiveActionSource =
        Option(actionSourceOrActionId)
          .flatMap(_.trimAllToOpt)
          .map(resolveActionSourceAbsoluteId)
          .getOrElse(XFormsId.effectiveIdToAbsoluteId(xfc.sourceEffectiveId))

      val libraryNameOpt = Option(libraryName).flatMap(_.trimAllToOpt)

      val holders =
        resolveTargetRelativeToActionSourceOpt(
          actionSourceAbsoluteId  = effectiveActionSource,
          targetControlName       = targetControlName,
          followIndexes           = true,
          libraryOrSectionNameOpt = libraryNameOpt.map(Left.apply)
        )
        .toList
        .flatMap(_.collect { case n: NodeInfo => n })

      val staticControlOpt =
        findStaticControlAnalysisOpt(effectiveActionSource, targetControlName, libraryNameOpt)

      staticControlOpt.filter(frc.isAttachmentControl) match {
        case None =>
          XFormsAPI.setvalue(List(targetElem), holders.headOption.map(_.getStringValue).getOrElse(""))
        case Some(staticControl) =>
          val metadataTokens =
            Option(metadata)
              .toList
              .flatMap(_.splitTo[List]())
              .filter(FormRunnerPersistence.AttachmentAttributeNames.contains)
              .distinct

          XFormsAPI.delete(ref = (targetElem / Node).toList)
          XFormsAPI.delete(ref = (targetElem /@ @*).filterNot(_.localname == "name").toList)

          if (! frc.isMultipleAttachmentControl(staticControl)) {
            val holderAndBase64Opt =
              holders.headOption.flatMap(h => holderToBase64Opt(h).map(h -> _))

            holderAndBase64Opt match {
              case None =>
                if (isJson)
                  XFormsAPI.insert(
                    into   = List(targetElem),
                    origin = List(NodeInfoFactory.attributeInfo(QName("type"), "null"))
                  )
              case Some((holder, b64)) =>
                if (metadataTokens.isEmpty) {
                  XFormsAPI.setvalue(List(targetElem), b64)
                } else if (! isJson) {
                  XFormsAPI.insert(
                    into   = List(targetElem),
                    origin = metadataAttributes(holder, metadataTokens)
                  )
                  XFormsAPI.setvalue(List(targetElem), b64)
                } else {
                  XFormsAPI.insert(
                    into   = List(targetElem),
                    origin = NodeInfoFactory.attributeInfo(QName("type"), "object") +:
                      jsonContentAndMetadataChildren(holder, b64, metadataTokens)
                  )
                }
            }
          } else {
            val itemElems =
              holders
                .headOption
                .toList
                .flatMap(_ / "_")
                .filter(_.getStringValue.nonAllBlank)
                .flatMap(h => holderToBase64Opt(h).map(h -> _))
                .map { case (itemHolder, b64) =>
                  if (metadataTokens.isEmpty)
                    NodeInfoFactory.elementInfo(QName("_"), textContent(b64))
                  else if (! isJson)
                    NodeInfoFactory.elementInfo(
                      QName("_"),
                      metadataAttributes(itemHolder, metadataTokens) ++ textContent(b64)
                    )
                  else
                    NodeInfoFactory.elementInfo(
                      QName("_"),
                      NodeInfoFactory.attributeInfo(QName("type"), "object") +:
                        jsonContentAndMetadataChildren(itemHolder, b64, metadataTokens)
                    )
                }

            val toInsert =
              (if (isJson) List(NodeInfoFactory.attributeInfo(QName("type"), "array")) else Nil) ++ itemElems

            if (toInsert.nonEmpty)
              XFormsAPI.insert(
                into   = List(targetElem),
                origin = toInsert
              )
          }
      }
    }
  }

  private object FormRunnerActionsOpsPrivate {

    def findStaticControlAnalysisOpt(
      actionSourceAbsoluteId: String,
      targetControlName     : String,
      libraryNameOpt        : Option[String]
    )(implicit
      xfc                   : XFormsFunction.Context
    ): Option[ElementAnalysis] = {
      val targetStaticId = controlId(targetControlName)

      libraryNameOpt match {
        case Some(libName) =>
          val libraryUri = FormRunner.libraryUriFromName(libName)

          val fromControlTreeOpt =
            xfc.containingDocument.controls.getCurrentControlTree.getSectionTemplateControls
              .iterator
              .filter(_.staticControl.namespaceURI == libraryUri)
              .flatMap(_.innerRootControlOpt)
              .flatMap { root =>
                Option(root.container.innerScope.prefixedIdForStaticId(targetStaticId))
                  .flatMap(root.container.partAnalysis.findControlAnalysis)
              }
              .nextOption()

          fromControlTreeOpt.orElse {
            xfc.container.partAnalysis.controlAnalysisMap.valuesIterator
              .collect { case c: ComponentControl if c.namespaceURI == libraryUri => c }
              .flatMap(_.bindingOpt)
              .flatMap(b => Option(b.innerScope.prefixedIdForStaticId(targetStaticId)))
              .flatMap(xfc.container.partAnalysis.findControlAnalysis)
              .nextOption()
          }

        case None =>
          Option(xfc.container.innerScope.prefixedIdForStaticId(targetStaticId))
            .flatMap(xfc.container.partAnalysis.findControlAnalysis)
            .orElse {
              val sourcePrefixedId = XFormsId.getPrefixedId(XFormsId.absoluteIdToEffectiveId(actionSourceAbsoluteId))
              Try(xfc.containingDocument.staticOps.scopeForPrefixedId(sourcePrefixedId))
                .toOption
                .flatMap(s => Option(s.prefixedIdForStaticId(targetStaticId)))
                .flatMap(xfc.containingDocument.staticOps.findControlAnalysis)
            }
            .orElse(xfc.container.partAnalysis.findControlAnalysis(targetStaticId))
      }
    }

    def holderToBase64Opt(holder: NodeInfo)(implicit xfc: XFormsFunction.Context): Option[String] = {
      val tmpFileOpt = (holder /@ "*:tmp-file").headOption.flatMap(_.stringValue.trimAllToOpt)
      val valueOpt   = tmpFileOpt.orElse(holder.getStringValue.trimAllToOpt)

      valueOpt.map { value =>
        if (tmpFileOpt.isEmpty && Option(InstanceData.getType(holder)).exists(XFormsUploadControl.Base64BinaryQNames)) {
          value
        } else {
          implicit val externalContext: ExternalContext          = CoreCrossPlatformSupport.externalContext
          implicit val xfcd           : XFormsContainingDocument = xfc.containingDocument
          implicit val indentedLogger : IndentedLogger           = xfcd.indentedLogger

          val dataBasePaths =
            FormRunnerParamsOpt().toList.flatMap { params =>
              List(
                frc.createFormDataBasePath(params.app, params.form, params.isDraft.getOrElse(false), params.document.getOrElse("")) -> params.formVersion,
                frc.createFormDefinitionBasePath(params.app, params.form) -> params.formVersion
              )
            }

          val extraHeaders =
            if ((holder /@ FormRunnerPersistence.AttachmentEncryptedAttributeName).stringValue == "true")
              Map(FormRunnerPersistence.OrbeonDecryptHeader -> List("true"))
            else
              Map.empty[String, List[String]]

          ConnectionResult.withSuccessConnection(
            frc.readAttachmentSync(dataBasePaths, value, extraHeaders),
            closeOnSuccess = true
          ) { is =>
            Base64.encode(SubmissionUtils.inputStreamToByteArray(is), useLineBreaks = false)
          }
        }
      }
    }

    def textContent(s: String): List[Item] =
      if (s.isEmpty) Nil else List(stringToStringValue(s))

    def metadataAttributes(holder: NodeInfo, metadataTokens: List[String]): List[NodeInfo] =
      metadataTokens.map { token =>
        NodeInfoFactory.attributeInfo(QName(token), holder.attValueOpt(token).getOrElse(""))
      }

    def jsonContentAndMetadataChildren(holder: NodeInfo, b64: String, metadataTokens: List[String]): List[NodeInfo] =
      NodeInfoFactory.elementInfo(QName("content"), textContent(b64)) ::
        metadataTokens.map {
          case "size" =>
            holder.attValueOpt("size").flatMap(_.trimAllToOpt).filter(_.toLongOption.isDefined) match {
              case Some(numericSize) =>
                NodeInfoFactory.elementInfo(
                  QName("size"),
                  NodeInfoFactory.attributeInfo(QName("type"), "number") +: textContent(numericSize)
                )
              case None =>
                NodeInfoFactory.elementInfo(
                  QName("size"),
                  List(NodeInfoFactory.attributeInfo(QName("type"), "null"))
                )
            }
          case token =>
            NodeInfoFactory.elementInfo(
              QName(token),
              textContent(holder.attValueOpt(token).getOrElse(""))
            )
        }

    sealed trait TargetPosition
    object TargetPosition {
      case object Start            extends TargetPosition
      case object End              extends TargetPosition
      case object All              extends TargetPosition
      case class  Specific(p: Int) extends TargetPosition

      def fromString(s: String): TargetPosition =
        s match {
          case "start"  => Start
          case "end"    => End
          case "all"    => All
          case maybeInt =>
            maybeInt.toIntOption
              .filter(_ > 0)
              .map(Specific.apply)
              .getOrElse(throw new IllegalArgumentException(s"invalid `at` token: `$maybeInt`"))
        }
    }

    def padTargetPositions(tokens: List[TargetPosition], depth: Int): List[TargetPosition] =
      if (tokens == List(TargetPosition.All))
        List.fill(depth)(TargetPosition.All)
      else
        tokens.reverse.padTo(depth, TargetPosition.End).reverse

    def findRepeatIterationBindIds(
      targetAncestorOrSelf   : List[StaticBind],
      targetRepeatsRootToLeaf: List[RepeatControl],
      targetScopeOpt         : Option[Scope]
    ): List[String] = {
      val pathBindIds     = targetAncestorOrSelf.map(_.staticId)
      val pathBindIdIndex = pathBindIds.zipWithIndex.toMap

      targetRepeatsRootToLeaf.flatMap { repeatControl =>
        val candidateElems =
          (Iterator.single[ElementAnalysis](repeatControl) ++
            ElementAnalysis.ancestorsIterator(repeatControl, includeSelf = false)
              .takeWhile(! _.isInstanceOf[RepeatControl]))
            .filter(elem => targetScopeOpt.contains(elem.scope))

        candidateElems.flatMap { elem =>
          elem.bind
            .filter(pathBindIdIndex.contains)
            .orElse(frc.controlNameFromIdOpt(elem.staticId).map(bindId).filter(pathBindIdIndex.contains))
            .map { containerBindId =>
              val idx = pathBindIdIndex(containerBindId)
              if (elem.attributeValueOpt("repeat").contains(frc.RepeatContentToken) && idx + 1 < pathBindIds.size - 1)
                pathBindIds(idx + 1)
              else
                containerBindId
            }
        }.nextOption()
      }.distinct
    }

    def findCommonRepeatIndexes(
      container              : XBLContainer,
      actionSourceAbsoluteId : String,
      targetRepeatsRootToLeaf: List[RepeatControl],
      targetScope            : Scope
    ): List[Int] =
      Option(actionSourceAbsoluteId)
        .flatMap(_.trimAllToOpt)
        .filter(XFormsId.isAbsoluteId)
        .map(XFormsId.absoluteIdToEffectiveId)
        .toList
        .flatMap { sourceEffId =>
          val sourceRepeatsAll =
            container.containingDocument.staticOps
              .findControlAnalysis(XFormsId.getPrefixedId(sourceEffId))
              .toList
              .flatMap(_.ancestorRepeatsAcrossParts)
              .reverse
          val sourceParts = XFormsId.getEffectiveIdSuffixParts(sourceEffId)

          sourceRepeatsAll
            .zip(sourceParts)
            .filter(_._1.scope == targetScope)
            .zip(targetRepeatsRootToLeaf)
            .takeWhile { case ((sr, _), tr) => sr.prefixedId == tr.prefixedId }
            .map(_._1._2)
        }

    def selectBindNodesAtPosition(nodes: collection.Seq[BindNode], position: TargetPosition): Iterator[BindNode] =
      position match {
        case TargetPosition.Start       => nodes.headOption.iterator
        case TargetPosition.End         => nodes.lastOption.iterator
        case TargetPosition.All         => nodes.iterator
        case TargetPosition.Specific(p) => nodes.lift(p - 1).iterator
      }

    def selectItemsAtPosition(items: List[Item], position: TargetPosition): Iterator[Item] =
      position match {
        case TargetPosition.Start       => items.headOption.iterator
        case TargetPosition.End         => items.lastOption.iterator
        case TargetPosition.All         => items.iterator
        case TargetPosition.Specific(p) => items.lift(p - 1).iterator
      }

    def selectRepeatIndexes(size: Int, position: TargetPosition): List[Int] =
      if (size <= 0)
        Nil
      else
        position match {
          case TargetPosition.Start       => List(1)
          case TargetPosition.End         => List(size)
          case TargetPosition.All         => (1 to size).toList
          case TargetPosition.Specific(p) => if (p <= size) List(p) else Nil
        }

    def resolveOuterRepeatIndexes(
      tree                   : ControlTree,
      container              : XBLContainer,
      sourceEffectiveId      : String,
      outerRepeatsRootToLeaf : List[RepeatControl]
    ): List[Int] =
      if (outerRepeatsRootToLeaf.isEmpty) {
        Nil
      } else {
        val candidateEffIds =
          container.associatedControlOpt.map(_.effectiveId).toList :+ sourceEffectiveId

        val fromCandidateOpt =
          candidateEffIds
            .iterator
            .flatMap { effId =>
              val repeats =
                container.containingDocument.staticOps
                  .findControlAnalysis(XFormsId.getPrefixedId(effId))
                  .toList
                  .flatMap(_.ancestorRepeatsAcrossParts)
                  .reverse
              val pairs = repeats.zip(XFormsId.getEffectiveIdSuffixParts(effId))
              if (outerRepeatsRootToLeaf.forall(or => pairs.exists(_._1.prefixedId == or.prefixedId)))
                Some(outerRepeatsRootToLeaf.flatMap(or => pairs.find(_._1.prefixedId == or.prefixedId).map(_._2)))
              else
                None
            }
            .nextOption()

        fromCandidateOpt match {
          case Some(indexesRootToLeaf) =>
            indexesRootToLeaf.reverse
          case None =>
            outerRepeatsRootToLeaf.foldLeft(List.empty[Int]) { (indexesLeafToRoot, repeat) =>
              tree.findRepeatControl(repeat.prefixedId + Controls.buildSuffix(indexesLeafToRoot)) match {
                case Some(repeatControl) if repeatControl.getSize > 0 =>
                  repeatControl.getIndex :: indexesLeafToRoot
                case _ =>
                  indexesLeafToRoot
              }
            }
        }
      }

    def resolveControlEffectiveIdsWithAt(
      ops                    : StaticStateGlobalOps,
      tree                   : ControlTree,
      container              : XBLContainer,
      actionSourceAbsoluteId : String,
      sourceEffectiveId      : String,
      targetPrefixedId       : String,
      targetStaticId         : String,
      tokens                 : List[TargetPosition],
      at                     : String
    ): List[String] = {
      val targetScope          = ops.scopeForPrefixedId(targetPrefixedId)
      val allRepeatsRootToLeaf = ops.findControlAnalysis(targetPrefixedId).toList.flatMap(_.ancestorRepeatsAcrossParts).reverse
      val (outerRepeatsRootToLeaf, sameScopeRepeatsRootToLeaf) =
        allRepeatsRootToLeaf.span(_.scope != targetScope)

      val outerIndexesLeafToRoot =
        resolveOuterRepeatIndexes(tree, container, sourceEffectiveId, outerRepeatsRootToLeaf)

      if (sameScopeRepeatsRootToLeaf.isEmpty) {
        if (tokens.size == 1) {
          val candidate = targetPrefixedId + Controls.buildSuffix(outerIndexesLeafToRoot)
          tokens.head match {
            case TargetPosition.Start | TargetPosition.End | TargetPosition.All | TargetPosition.Specific(1) =>
              List(candidate)
            case TargetPosition.Specific(_) =>
              Nil
          }
        } else {
          throw new IllegalArgumentException(s"too many `at` tokens (`$at`) specified for control `$targetStaticId`")
        }
      } else {
        val totalDepth = sameScopeRepeatsRootToLeaf.size
        if (tokens.size > totalDepth)
          throw new IllegalArgumentException(s"too many `at` tokens (`$at`) specified for control `$targetStaticId`")

        val commonIndexesRootToLeaf =
          findCommonRepeatIndexes(container, actionSourceAbsoluteId, sameScopeRepeatsRootToLeaf, targetScope)

        val remainingDepth = totalDepth - commonIndexesRootToLeaf.size

        val positions =
          if (tokens.size <= remainingDepth)
            commonIndexesRootToLeaf.map(TargetPosition.Specific.apply) ::: padTargetPositions(tokens, remainingDepth)
          else
            padTargetPositions(tokens, totalDepth)

        def searchNextRepeatLevel(
          indexes      : List[Int],
          repeatLevels : List[(String, TargetPosition)]
        ): List[List[Int]] =
          repeatLevels match {
            case Nil =>
              List(indexes)
            case (repeatPrefixedId, position) :: tail =>
              tree.findRepeatControl(repeatPrefixedId + Controls.buildSuffix(indexes)) match {
                case None =>
                  Nil
                case Some(repeatControl) =>
                  selectRepeatIndexes(repeatControl.getSize, position)
                    .flatMap(i => searchNextRepeatLevel(i :: indexes, tail))
              }
          }

        searchNextRepeatLevel(
          indexes      = outerIndexesLeafToRoot,
          repeatLevels = sameScopeRepeatsRootToLeaf.map(_.prefixedId).zip(positions)
        ).map(indexes => targetPrefixedId + Controls.buildSuffix(indexes))
      }
    }

    def searchDescendantRuntimeBindsWithAt(
      targetAncestorOrSelf: List[StaticBind],
      rootBinds           : Seq[RuntimeBind],
      positionByBindId    : Map[String, TargetPosition]
    ): Iterator[RuntimeBind] = {

      def nextNodes(binds: Iterator[RuntimeBind], path: List[String]): Iterator[RuntimeBind] =
        path match {
          case Nil =>
            Iterator.empty
          case nextId :: pathTail =>
            binds.find(_.staticId == nextId) match {
              case None =>
                Iterator.empty
              case Some(nextBind) =>
                if (pathTail.isEmpty) {
                  Iterator.single(nextBind)
                } else {
                  val selectedBindNodes =
                    positionByBindId.get(nextId) match {
                      case Some(pos) => selectBindNodesAtPosition(nextBind.bindNodes, pos)
                      case None      => nextBind.bindNodes.iterator
                    }
                  selectedBindNodes.collect { case iteration: BindIteration => iteration }
                    .flatMap(iteration => nextNodes(iteration.childrenBinds.iterator, pathTail))
                }
            }
        }

      nextNodes(rootBinds.iterator, targetAncestorOrSelf.map(_.staticId))
    }

    private val SelectionQName = QName("selection")

    def isOpenSelection(c: XFormsComponentControl, collector: ErrorEventCollector): Boolean = {
      val staticControl = c.staticControl

      val boundElementAtts: QName => Option[String] =
        staticControl.bindingOpt
          .map(_.boundElementAtts.lift)
          .orElse(Option(staticControl.rootElem).map(elem => (qName: QName) => elem.attributeValueOpt(qName)))
          .getOrElse(staticControl.attributeValueOpt)

      def fromMetadataAndPropertiesOpt: Option[String] =
        FRComponentParamSupport
          .fromMetadataAndProperties(
            partAnalysis  = c.container.partAnalysis,
            directNameOpt = staticControl.commonBinding.directName.orElse(staticControl.qName.some),
            paramName     = SelectionQName,
            property      = CoreCrossPlatformSupport.properties
              .getPropertyOpt(_, c.containingDocument.staticState.propertyProfileOpt)
              .map(p => stringToStringValue(p.stringValue))
          )
          .map(_.getStringValue)

      boundElementAtts(SelectionQName)
        .orElse(fromMetadataAndPropertiesOpt)
        .flatMap(c.evaluateAvt(_, collector))
        .contains("open")
    }
  }
}
