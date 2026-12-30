/**
 * Copyright (C) 2011 Orbeon, Inc.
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

import org.orbeon.datatypes.Coordinate1
import org.orbeon.dom.QName
import org.orbeon.oxf.fb.UndoAction.*
import org.orbeon.oxf.fb.XMLNames.*
import org.orbeon.oxf.fr.FormRunner.*
import org.orbeon.oxf.fr.NodeInfoCell.*
import org.orbeon.oxf.fr.XMLNames.*
import org.orbeon.oxf.fr.pdf.PdfHeaderFooterXML
import org.orbeon.oxf.fr.process.ProcessEditorParams.{ActionDefsByName, ParamControlKind, ValueMode, containsAvtBraces, resolveUnnamedParamName}
import org.orbeon.oxf.fr.process.ProcessParser.{ActionNode, ConditionNode, ExprNode, GroupNode}
import org.orbeon.oxf.fr.process.{ProcessEditorUI, ProcessInterpreter, ProcessParser}
import org.orbeon.oxf.fr.{Cell, FormRunner, FormRunnerRename, FormRunnerTemplatesOps, Names}
import org.orbeon.oxf.util.ContentTypes.HtmlContentType
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.NodeInfoFactory.*
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.action.XFormsAPI.*
import org.orbeon.oxf.xforms.analysis.controls.LHHA
import org.orbeon.oxf.xforms.analysis.model.MipName
import org.orbeon.oxf.xforms.control.XFormsControl
import org.orbeon.oxf.xforms.xbl.{BindingDescriptor, BindingIndex}
import org.orbeon.oxf.xml.SaxonUtils
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.Constants.ComponentSeparator
import org.orbeon.xforms.XFormsNames.*
import org.orbeon.xforms.{Namespaces, XFormsId}
import org.orbeon.xml.NamespaceMapping

import scala.annotation.tailrec
import scala.collection.mutable
import scala.collection.mutable.ListBuffer
import scala.util.Try


/*
 * Form Builder: operations on controls.
 */
trait ControlOps extends ResourcesOps {

  self: GridOps => // funky dependency, to resolve at some point

  private val MIPsToRewrite =
    MipName.AllMipNames - MipName.Type - MipName.Required - MipName.Whitespace - MipName.NonRelevant

  private val RewrittenMIPs =
    MIPsToRewrite
      .map(mip => mip -> QName(mip.name, XMLNames.FBPrefix, XMLNames.FB))
      .toMap

  private val FRResourceElemLocalNamesToQNames =
    List(FRTextQName, FRShortLabelQName, FRIterationLabelQName, FRAddIterationLabelQName, FRRemoveIterationLabelQName)
      .map(v => v.localName -> v)
      .toMap

  private val PossibleResourcePointerNames: Set[String] =
    (LHHA.values map (_.entryName)).to(Set) ++
      FRResourceElemLocalNamesToQNames.keys +
      "itemset"

  def controlLHHATQName(lhhaName: String): QName =
    FRResourceElemLocalNamesToQNames.get(lhhaName)         orElse
    (LHHA.withNameOption(lhhaName) map LHHA.QNameForValue) getOrElse
    (throw new IllegalArgumentException(lhhaName))

  private val TopLevelBindTemplate: NodeInfo =
    <xf:bind
      id={Names.FormBinds}
      ref="instance('fr-form-instance')"
      xmlns:xf={Namespaces.XF}/>

  def getControlCellAndGrid(controlElem: NodeInfo): (NodeInfo, NodeInfo) = {
    val cell = controlElem parent CellTest head
    val grid = findAncestorContainersLeafToRoot(cell).head

    assert(cell.localname == "c")
    assert(grid.localname == "grid")

    cell -> grid
  }

  def precedingBoundControlNameInSectionForControl(controlElem: NodeInfo): Option[String] = {

    val (cell, grid) = getControlCellAndGrid(controlElem)

    val precedingCellsInGrid = cell precedingSibling CellTest

    def fromPrecedingNamesInGrid = precedingCellsInGrid flatMap (_ firstChildOpt * flatMap getControlNameOpt) headOption

    def fromPrecedingGrids =
      if (grid.hasAtt(BIND_QNAME))
        None
      else
        precedingBoundControlNameInSectionForGrid(grid, includeSelf = false)

    fromPrecedingNamesInGrid orElse fromPrecedingGrids
  }

  def precedingBoundControlNameInSectionForGrid(gridElem: NodeInfo, includeSelf: Boolean): Option[String] = {

    // If a container has a `bind`, then use its name, otherwise it is an unbound grid so find its last control
    // with a name (there might not be one).
    val boundControls =
      precedingSiblingOrSelfContainers(gridElem, includeSelf) flatMap {
        case grid if ! grid.hasAtt(BIND_QNAME) => grid descendant CellTest child * filter hasName lastOption
        case boundSectionOrGrid                => Some(boundSectionOrGrid)
      }

    // Take the first result
    boundControls.headOption flatMap getControlNameOpt
  }

  // Ensure that a tree of bind exists
  def ensureBinds(names: Seq[String])(implicit ctx: FormBuilderDocContext): NodeInfo = {

    // Insert bind container if needed
    val topLevelBind = ctx.topLevelBindElemOpt match {
      case Some(bind) =>
        bind
      case None =>
        insert(
          into   = ctx.modelElem,
          after  = ctx.dataInstanceElem,
          origin = TopLevelBindTemplate
        ).head
    }

    // Insert a bind into one level
    @tailrec def ensureBind(containerElem: NodeInfo, names: Iterator[String]): NodeInfo = {
      if (names.hasNext) {
        val bindName = names.next()
        val isLast   = ! names.hasNext
        val bind = containerElem / XFBindTest filter (isBindForName(_, bindName)) match {
          case Seq(bind: NodeInfo, _*) => bind
          case _ =>

            val newBind: collection.Seq[NodeInfo] =
              <xf:bind
                id={bindId(bindName)}
                ref={bindName}
                name={bindName}
                xmlns:xf={Namespaces.XF}/>

            insert(into = containerElem, after = containerElem / XFBindTest, origin = newBind).head
        }
        ensureBind(bind, names)
      } else
        containerElem
    }

    // Start with top-level
    ensureBind(topLevelBind, names.iterator)
  }

  def reorderBindsForGrid(gridElem: NodeInfo)(implicit ctx: FormBuilderDocContext): Seq[String] = {

    val controlNamesInDocOrder =
      findGridControls(gridElem)
        .flatMap(c => controlNameFromIdOpt(c.id))
        .toList

    reorderBindsInGrid(controlNamesInDocOrder)
    controlNamesInDocOrder
  }

  private def reorderBindsInGrid(controlNamesInDocOrder: Seq[String])(implicit ctx: FormBuilderDocContext): Unit = {

    val parentBind =
      controlNamesInDocOrder
        .headOption // all grid binds must have the same parent, so we just take the first one
        .flatMap(findBindByName)
        .flatMap(_.parentOption)
        .toList

    val allBindsInOrder =
      controlNamesInDocOrder
        .flatMap(findBindByName)

    delete(allBindsInOrder)
    insert(into = parentBind, after = parentBind / *, origin = allBindsInOrder)
  }

  // Iterate over the given bind followed by all of its descendants, depth-first
  def iterateSelfAndDescendantBinds(rootBind: NodeInfo): Iterator[NodeInfo] =
    rootBind descendantOrSelf XFBindTest iterator

  def iterateSelfAndDescendantBindsReversed(rootBind: NodeInfo): Iterator[NodeInfo] =
    (rootBind descendantOrSelf XFBindTest).reverseIterator

  // Iterate over the given holder and descendants in reverse depth-first order
  def iterateSelfAndDescendantHoldersReversed(rootHolder: NodeInfo): Iterator[NodeInfo] =
    (rootHolder descendantOrSelf *).reverseIterator

  def controlPosition(controlElem: NodeInfo): ControlPosition = {

    val cellElem = controlElem.parentUnsafe

    ControlPosition(
      gridName   = findAncestorContainersLeafToRoot(controlElem, includeSelf = false).headOption flatMap getControlNameOpt get,
      coordinate = Coordinate1(NodeInfoCellOps.x(cellElem).get, NodeInfoCellOps.y(cellElem).get)
    )
  }

  def deleteControlWithinCell(
    cellElem        : NodeInfo,
    updateTemplates : Boolean = false
  )(implicit
    ctx             : FormBuilderDocContext
  ): Option[UndoAction] =
    cellElem firstChildOpt * flatMap { childElem =>
      if (FormRunner.isSeparateLhhaElem(childElem)) {
        val targetControlOpt =
          childElem
            .attValueOpt("for")
            .flatMap(forId => findInViewTryIndex(forId).orElse((childElem.rootElement descendant *).find(_.idOpt.contains(forId))))

        targetControlOpt match {
          case Some(targetControl) =>
            FormBuilder.moveControlLabelToTop(targetControl)
          case None =>
            delete(childElem)
            delete(cellElem /@ "horizontal-align")
            None
        }
      } else {
        val xcvOpt           = ToolboxOps.controlOrContainerElemToXcv(childElem)
        val separateLabelOpt = FormRunner.findSeparateLabelForControl(childElem)

        separateLabelOpt.foreach { separateLabelElem =>
          val labelCellElem = separateLabelElem.parentUnsafe
          val gridElem      = FormBuilder.getContainingGrid(cellElem)
          val shouldMerge   =
            FormBuilder.getContainingGrid(labelCellElem) == gridElem && {
              val gridModel = Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false)
              (for {
                cOrigin <- Cell.findOriginCell(gridModel, cellElem)
                lOrigin <- Cell.findOriginCell(gridModel, labelCellElem)
              } yield lOrigin.x + lOrigin.w == cOrigin.x && lOrigin.y == cOrigin.y && lOrigin.h == cOrigin.h).contains(true)
            }

          delete(separateLabelElem)

          if (shouldMerge) {
            val lx = NodeInfoCellOps.x(labelCellElem).get
            val lw = NodeInfoCellOps.w(labelCellElem).getOrElse(1)
            val cw = NodeInfoCellOps.w(cellElem).getOrElse(1)
            NodeInfoCellOps.updateX(cellElem, lx)
            NodeInfoCellOps.updateW(cellElem, lw + cw)
            delete(labelCellElem)
          }
        }

        val pos                    = controlPosition(childElem)
        val prevHorizontalAlignOpt = FormBuilder.cellHorizontalAlign(cellElem)

        controlElementsToDelete(childElem) foreach (delete(_))
        delete(cellElem /@ "horizontal-align")

        if (updateTemplates)
          self.updateTemplatesCheckContainers(findAncestorRepeatNames(cellElem).to(Set))(FormBuilderDocContext())

        xcvOpt.map(DeleteControl(pos, _, prevHorizontalAlignOpt))
      }
    }

  // Find all associated elements to delete for a given control element
  def controlElementsToDelete(controlElem: NodeInfo)(implicit ctx: FormBuilderDocContext): List[NodeInfo] = {

    // Holders, bind, templates, resources if the control has a name
    val holders = getControlNameOpt(controlElem).toList flatMap { controlName =>

      val buffer = mutable.ListBuffer[NodeInfo]()

      buffer ++=
        findDataHolders     (controlName) ++=
        findBindByName      (controlName) ++=
        findTemplateInstance(ctx.formDefinitionRootElem, controlName) ++=
        findResourceHolders (controlName)

      buffer.result()
    }

    // Prepend control element
    controlElem :: holders
  }

  // Rename a control with its holders, binds, etc. but *not* its nested iteration if any
  def renameControlIfNeeded(oldName: String, newName: String)(implicit ctx: FormBuilderDocContext): Option[Rename] =
    oldName != newName option {

      // Get the control id before changing it in the form, so we can pass it to `renameControlReferences()`
      val oldControlIdOpt = findControlIdByName(oldName)

      require(! newName.endsWith(DefaultIterationSuffix), s"control cannot end with `$DefaultIterationSuffix` (#3359)")

      // Maybe rename section template content
      findControlByName(oldName)
        .filter(FormRunner.isSectionWithTemplateContent)
        .foreach(_ => renameControlIfNeeded(oldName + TemplateContentSuffix, newName + TemplateContentSuffix))

      findDataHolders(oldName)     foreach (rename(_, newName))
      findResourceHolders(oldName) foreach (rename(_, newName))

      renameBinds   (oldName, newName)
      renameControl (oldName, newName)
      renameTemplate(oldName, newName)

      findControlByName(newName) foreach { newControl =>
        updateTemplatesCheckContainers(findAncestorRepeatNames(newControl).to(Set))
      }

      renameControlReferences(oldName, newName, oldControlIdOpt)

      Rename(oldName, newName)
    }

  def renameControlIterationIfNeeded(
    oldControlName      : String,
    newControlName      : String,
    oldChildElementName : Option[String],
    newChildElementName : Option[String]
  )(implicit
    ctx                 : FormBuilderDocContext
  ): Unit = {

    if (findControlByName(oldControlName) exists controlRequiresNestedIterationElement) {

      val oldName = oldChildElementName getOrElse defaultIterationName(oldControlName)
      val newName = newChildElementName getOrElse defaultIterationName(newControlName)

      if (oldName != newName) {
        findDataHolders(oldName) foreach (rename(_, newName))
        renameBinds(oldName, newName)
        import ctx.bindingIndex
        FormRunnerTemplatesOps.updateTemplates(None)
      }
    }
  }

  def renameControl(oldName: String, newName: String)(implicit ctx: FormBuilderDocContext): Unit = {
    import ctx.bindingIndex
    findControlByName(oldName) foreach
      (renameControlByElement(_, newName))
  }

  // Rename the control (but NOT its holders, binds, etc.)
  def renameControlByElement(
    controlElement: NodeInfo,
    newName       : String
  )(implicit
    index         : BindingIndex[BindingDescriptor]
  ): Unit = {

    val separateLabelOpt = FormRunner.findSeparateLabelForControl(controlElement)

    // Produce `section-` and `grid-` for sections and grids
    val newControlId =
      if (IsSection(controlElement))
        sectionId(newName)
      else if (IsGrid(controlElement))
        gridId(newName)
      else
        controlId(newName)

    // Set @id in any case, @ref value if present, @bind value if present
    ensureAttribute(controlElement, "id", newControlId)
    if (! isSectionTemplateContent(controlElement) && (! IsGrid(controlElement) || controlElement.hasAtt(BIND_QNAME)))
      ensureAttribute(controlElement, BIND_QNAME.localName, bindId(newName))

    separateLabelOpt.foreach(FormBuilder.renameSeparateLabelByElement(_, newName))

    // Make the control point to its template if @template (or legacy @origin) is present
    for (attName <- List("template", "origin"))
      setvalue(controlElement /@ attName, makeInstanceExpression(templateId(newName)))

    // Set `xf:label`, `xf:hint`, `xf:help` and `xf:alert` `@ref` if present.
    // NOTE: Just after an insert, for example of `fr:explanation`, we have `<fr:text ref=""/>`, so we must handle
    // the case where the `ref` is blank.
    for {
      childElem        <- controlElement child *
      childName        = childElem.localname
      if PossibleResourcePointerNames(childName)
      ref              <- childElem.att("ref").headOption
      explicitIndexOpt <- FormBuilder.findZeroBasedIndexFromAlertRefHandleBlankRef(ref.stringValue, childName)
    } locally {
      setvalue(List(ref), FormBuilder.buildResourcePointer(newName, childName, explicitIndexOpt))
    }

    // If using a static itemset editor, set `xf:itemset/@ref` value
    // TODO: Does this work if the itemset points to the data?
    if (hasEditor(controlElement, "static-itemset")) {
      val isGrouped = (controlElement / "*:itemset" /@ "ref").exists(_.stringValue.endsWith("//item"))
      setvalue(controlElement / "*:itemset" /@ "ref", FormBuilder.buildItemsetResourcePointer(newName, isGrouped))
    }
  }

  // Rename a bind
  def renameBindElement(bindElement: NodeInfo, newName: String): Unit = {
    ensureAttribute(bindElement, "id",   bindId(newName))
    ensureAttribute(bindElement, "name", newName)
    ensureAttribute(bindElement, "ref",  newName)
  }

  // Rename a bind
  def renameBinds(oldName: String, newName: String)(implicit ctx: FormBuilderDocContext): Unit =
    findBindByName(oldName) foreach (renameBindElement(_, newName))

  // Find or create a data holder for the given hierarchy of names
  private def ensureContainers(rootElem: NodeInfo, holders: Seq[(() => NodeInfo, Option[String])]): Seq[NodeInfo] = {

    @tailrec def ensure(parents: Seq[NodeInfo], names: Iterator[(() => NodeInfo, Option[String])]): Seq[NodeInfo] =
      if (names.hasNext) {
        val (getHolder, precedingHolderName) = names.next()
        val holder = getHolder() // not ideal: this might create a NodeInfo just to check the name of the holder

        val children =
          for {
            parent <- parents
          } yield
            parent / * filter (_.name == holder.name) match {
              case Seq() =>
                // No holder exists so insert one
                insert(
                  into   = parent,
                  after  = parent / * filter (_.name == precedingHolderName.getOrElse("")),
                  origin = holder
                )
              case existing =>
                // At least one holder exists (can be more than one for repeats)
                existing
            }

        ensure(children.flatten, names)
      } else
        parents

    ensure(List(rootElem), holders.iterator)
  }

  // Insert data and resource holders for all languages
  def insertHolderForAllLang(
    controlElement       : NodeInfo,
    dataHolder           : NodeInfo,
    resourceHolder       : NodeInfo,
    precedingControlName : Option[String])(implicit
    ctx                  : FormBuilderDocContext
  ): Unit = {

    // Create one holder per existing language
    val resourceHolders = (allResources(ctx.resourcesRootElem) attValue XMLLangQName) map (_ -> List(resourceHolder))
    insertHolders(controlElement, List(dataHolder), resourceHolders, precedingControlName)
  }

  // Insert data and resource holders for all languages
  def insertHolders(
    controlElement       : NodeInfo,
    dataHolders          : Iterable[NodeInfo],
    resourceHolders      : collection.Seq[(String, collection.Seq[NodeInfo])],
    precedingControlName : Option[String])(implicit
    ctx                  : FormBuilderDocContext
  ): Unit = {

    // First we ensure all the containers
    val containers =
      ensureContainers(
        ctx.dataRootElem,
        findContainerNamesForModel(controlElement) map (name => (() => elementInfo(name), None))
      )

    // Then we create the holders within the containers
    // The idea is that we try to fill with the provided holders. If we don't have enough holders
    // provided, then we use the first holder. This also handles the case where we have only one
    // template holder, of course.
    // See https://github.com/orbeon/orbeon-forms/issues/3781
    val holdersIt =
      dataHolders.iterator ++ Iterator.continually(dataHolders.head)

    containers foreach { container =>
      insert(
        into   = container,
        after  = container / * filter (_.name == precedingControlName.getOrElse("")),
        origin = holdersIt.next()
      )
    }

    // Insert resources placeholders for all languages
    if (resourceHolders.nonEmpty) {
      val resourceHoldersMap = resourceHolders.toMap
      allResources(ctx.resourcesRootElem) foreach { resource =>
        val lang    = resource attValue XMLLangQName
        val holders = resourceHoldersMap.getOrElse(lang, resourceHolders.head._2)
        insert(
          into   = resource,
          after  = resource / * filter (_.name == precedingControlName.getOrElse("")),
          origin = holders
        )
      }
    }
  }

  // Update a mip for the given control, grid or section id
  // The bind is created if needed
  def writeAndNormalizeMip(
    controlNameOpt : Option[String],
    mip            : MipName, // `CalculateMIP | ValidateMIP` depending on caller
    mipValue       : String,
    iteration      : Boolean)(implicit
    ctx            : FormBuilderDocContext
  ): Unit = {

    val controlBindElemOpt =
      controlNameOpt match {
        case Some(controlName) =>
          findControlByName(controlName) map { control =>
            ensureBinds(findContainerNamesForModel(control) :+ controlName)
          }
        case None =>
          FormRunner.findInBindsTryIndex(Names.FormBinds)
      }

    val bindElemOpt = if (iteration) controlBindElemOpt.flatMap(_ / XFBindTest headOption) else controlBindElemOpt

    bindElemOpt foreach { bindElem =>
      val valueOpt =
        normalizeMipValue(
          mip          = mip,
          mipValue     = mipValue,
          hasCalculate = hasCalculate(bindElem),
          isTypeString = isTypeStringUpdateNsIfNeeded(bindElem, _)
        )

      toggleAttribute(bindElem, mipToFBMIPQNames(mip)._1, valueOpt)
    }
  }

  // Return `(attQName, elemQName)`
  def mipToFBMIPQNames(mip: MipName): (QName, QName) =
    RewrittenMIPs.get(mip) match {
      case Some(qn) => qn        -> qn
      case None     => mip.aName -> mip.eName
    }

  def getAllNamesInUse(implicit ctx: FormBuilderDocContext): Set[String] =
    iterateNamesInUseCtx.toSet

  // Finds if a control uses a particular type of editor (say "static-itemset")
  def hasEditor(
    controlElement: NodeInfo,
    editor        : String
  )(implicit
    index         : BindingIndex[BindingDescriptor]
  ): Boolean =
    FormBuilder.controlElementHasEditor(controlElement, editor)

  // Find the control by effective id or static id (resolved from the top-level form model `fr-form-model`)
  def findConcreteControlByEffectiveId(
    controlEffectiveId: String
  )(implicit
    ctx               : FormBuilderDocContext
  ): Option[XFormsControl] =
    controlEffectiveId.trimAllToOpt.flatMap { id =>
      val doc = inScopeContainingDocument
      doc.findControlByEffectiveId(id) orElse
        buildFormBuilderControlEffectiveId(XFormsId.getStaticIdFromId(id)).flatMap(doc.findControlByEffectiveId) orElse {
          val staticId = XFormsId.getStaticIdFromId(id)
          doc.controls.getCurrentControlTree.effectiveIdsToControls.values.find(_.getId == staticId)
        }
    }

  def setControlLabelHintHelpOrText(
    controlName : String,
    lhht        : String,
    value       : String,
    params      : Option[collection.Seq[NodeInfo]], // `None` means don't update the params
    isHTML      : Boolean
  )(implicit
    ctx         : FormBuilderDocContext
  ): Boolean = {
    val resourceChanged  = setControlResource(controlName, lhht, value.trimAllToEmpty)
    val mediatypeChanged = setControlLhhatMediatype(controlName, lhht, isHTML)
    val paramsChanged    = params exists (setControlLHHATParams(controlName, lhht, _))

    resourceChanged || mediatypeChanged || paramsChanged
  }

  def lhhatChildrenParams(lhhatNodes: collection.Seq[NodeInfo]): NodeColl =
    lhhatNodes child FRParamTest

  def setControlLHHATParams(
    controlName : String,
    lhha        : String,
    params      : collection.Seq[NodeInfo])(implicit
    ctx         : FormBuilderDocContext
  ): Boolean = {

    val lhhaNodes      = getControlLhhat(controlName, lhha)
    val existingParams = lhhatChildrenParams(lhhaNodes)

    val changed = {

      val sizeChanged = params.lengthCompare(existingParams.size) != 0
      val bothEmpty   = ! sizeChanged && params.isEmpty && existingParams.isEmpty

      sizeChanged || ! bothEmpty && {

        val someNode = params.headOption orElse existingParams.headOption get
        val config   = someNode.getConfiguration

        !SaxonUtils.deepCompare(config, params.iterator, existingParams.iterator, excludeWhitespaceTextNodes = false)
      }
    }

    if (changed) {
      XFormsAPI.delete(ref = existingParams)
      XFormsAPI.insert(into = lhhaNodes, after = lhhaNodes / *, origin = params)
    }

    changed
  }

  // Find a control's LHHAT (there can be more than one for alerts)
  def getControlLhhat(controlName: String, lhhaName: String)(implicit ctx: FormBuilderDocContext): NodeColl =
    if (lhhaName == "label")
      findControlByName(controlName).to(LazyList).flatMap(FormRunner.findControlOrSeparateLabelElem)
    else
      findControlByName(controlName).toList child controlLHHATQName(lhhaName)

  // For a given control and LHHAT type, whether the mediatype on the LHHAT is HTML
  def isControlLhhatHtmlMediatype(controlName: String, lhha: String)(implicit ctx: FormBuilderDocContext): Boolean =
    hasHTMLMediatype(getControlLhhat(controlName, lhha))

  def isControlLhhatAutomatic(controlName: String, lhha: String)(implicit ctx: FormBuilderDocContext): Option[Boolean] = {
    val lhhat             = getControlLhhat(controlName, lhha)
    val automaticValueOpt = lhhat.flatMap(_.attValueOpt(FRAutomaticQName)).headOption
    automaticValueOpt.flatMap(_.toBooleanOption)
  }

  // For a given control and LHHA type, set the mediatype on the LHHA to be HTML or plain text
  def setControlLhhatMediatype(controlName: String, lhha: String, isHTML: Boolean)(implicit ctx: FormBuilderDocContext): Boolean = {

    val changed = isHTML != isControlLhhatHtmlMediatype(controlName, lhha)

    if (changed)
      setHTMLMediatype(getControlLhhat(controlName, lhha), isHTML)

    changed
  }

  // For a given control, whether the mediatype on itemset labels is HTML
  def isItemsetHTMLMediatype(controlName: String)(implicit ctx: FormBuilderDocContext): Boolean =
    hasHTMLMediatype(findControlByName(controlName).toList child "itemset" child "label")

  def setHTMLMediatype(lhhaElems: Iterable[NodeInfo], isHTML: Boolean): Unit =
    lhhaElems foreach { lhhaElem =>
      if (isHTML)
        insert(into = lhhaElem, origin = attributeInfo(MEDIATYPE_QNAME, HtmlContentType))
      else
        delete(lhhaElem /@ MEDIATYPE_QNAME)
    }

  def setAutomatic(lhhaElems: Iterable[NodeInfo], isAutomaticOpt: Option[Boolean]): Unit =
    lhhaElems foreach { lhhaElem =>
      isAutomaticOpt match {
        case Some(value) => insert(into = lhhaElem, origin = attributeInfo(FRAutomaticQName, value.toString))
        case None        => delete(lhhaElem /@ FRAutomaticQName)
      }
    }

  def ensureCleanLHHAElements(
    controlName : String,
    lhhaName    : String,
    count       : Int,
    replace     : Boolean,
    keepParams  : Boolean)(implicit
    ctx         : FormBuilderDocContext
  ): collection.Seq[NodeInfo] = {

    val control   = findControlByName(controlName).get
    val existing  = getControlLhhat(controlName, lhhaName)
    val params    = if (keepParams) lhhatChildrenParams(existing) else LazyList.empty
    val lhhaQName = controlLHHATQName(lhhaName)

    if (replace)
      delete(existing)

    // Try to insert in the right position wrt other LHHA elements. If none, will be inserted as first
    // element.

    if (count > 0) {

      val newTemplates =
        if (count == 1) {
          List(
            elementInfo(
              lhhaQName,
              attributeInfo("ref", FormBuilder.buildResourcePointer(controlName, lhhaName, None)) +: params
            )
          )
        } else {

          def newTemplate(zeroBasedIndex: Int) =
            elementInfo(
              lhhaQName,
              attributeInfo("ref", FormBuilder.buildResourcePointer(controlName, lhhaName, Some(zeroBasedIndex))) +: params
            )

          0 until count map newTemplate
        }

      insertElementsImposeOrder(into = control, origin = newTemplates, LHHAInOrder)

    } else
      Nil
  }

  def setControlLabelHintHelpOrTextForAllLangs(
    controlName  : String,
    lhht         : String,
    langValues   : collection.Seq[(String, Seq[String])],
    params       : collection.Seq[NodeInfo],
    isHTML       : Boolean,
    automatic    : Option[Boolean],
    forceOptional: Boolean
  ): Unit =
    FormBuilderXPathApi.settingControlLabelHintHelpOrText(controlName, lhht, forceOptional) { implicit ctx: FormBuilderDocContext =>
      FormBuilder.setControlResourcesWithLang(controlName, lhht, langValues)
      setControlLHHATParams(controlName, lhht, params)
      val lhhaElems = getControlLhhat(controlName, lhht)
      setHTMLMediatype(lhhaElems, isHTML)
      setAutomatic(lhhaElems, automatic)
    }

  // Build a namespaced id for a given static id or return null (the empty sequence)
  def buildFormBuilderControlNamespacedIdOrEmpty(staticId: String)(implicit ctx: FormBuilderDocContext): String = {
    val effectiveId  = buildFormBuilderControlEffectiveId(staticId)
    val namespacedId = effectiveId.map(XFormsAPI.inScopeContainingDocument.namespaceId)
    namespacedId.orNull
  }

  def buildFormBuilderControlAbsoluteIdOrEmpty(staticId: String)(implicit ctx: FormBuilderDocContext): String =
    buildFormBuilderControlEffectiveId(staticId) map XFormsId.effectiveIdToAbsoluteId orNull

  def buildFormBuilderControlEffectiveId(staticId: String)(implicit ctx: FormBuilderDocContext): Option[String] =
    findInViewTryIndex(staticId) map (DynamicControlId + ComponentSeparator + buildControlEffectiveId(_))

  // Set the control's items for all languages (supporting optional 1-level `<item group="true">` headers)
  def setControlItems(controlName: String, items: NodeInfo)(implicit ctx: FormBuilderDocContext): Unit = {

    import ctx.bindingIndex

    val addHints  = FormBuilder.hasItemHintEditor(controlName)
    val rawItems  = (items / "item").toList
    val hasGroups = rawItems.exists(_.attValue("group") == "true")

    // Partition sequential flat editor rows into top-level choices (`Left`) and 1-level groups (`Right`)
    val structured = new ListBuffer[Either[NodeInfo, (NodeInfo, ListBuffer[NodeInfo])]]
    rawItems.foreach { item =>
      if (item.attValue("group") == "true") {
        structured += Right((item, new ListBuffer[NodeInfo]))
      } else {
        structured.lastOption match {
          case Some(Right((_, groupChildren))) => groupChildren += item
          case _                               => structured += Left(item)
        }
      }
    }

    val values = new ListBuffer[String]
    rawItems.filterNot(_.attValue("group") == "true").foreach { choice =>
      values += (choice / "value").stringValue
    }

    def renderChoiceElem(choice: NodeInfo, lang: String): scala.xml.Elem =
      <item>
        <label>{(choice / "label" filter (_.attValue("lang") == lang)).stringValue}</label>
        {
          if (addHints)
            <hint>{(choice / "hint" filter (_.attValue("lang") == lang)).stringValue}</hint>
        }
        <value>{(choice / "value").stringValue}</value>
      </item>

    for ((lang, holder) <- FormRunner.findResourceHoldersWithLang(controlName, resourcesRoot)) {

      delete(holder / "item")

      val newItemElems =
        structured.toList.map {
          case Left(choice) =>
            renderChoiceElem(choice, lang)
          case Right((groupElem, children)) =>
            <item>
              <label>{(groupElem / "label" filter (_.attValue("lang") == lang)).stringValue}</label>
              { children.toList.map(renderChoiceElem(_, lang)) }
            </item>
        }

      insert(into = holder, after = holder / *, origin = newItemElems map elemToNodeInfo)
    }

    // Update `xf:itemset/@ref` between `/item` (flat) and `//item` (grouped) when pointing at `$form-resources/`,
    // and ensure `<xf:hint ref="hint"/>` is present on older controls once non-blank item hints are authored
    for {
      controlElem <- findControlByName(controlName)
      itemsetElem <- (controlElem / "*:itemset").headOption
      refAttr     <- (itemsetElem /@ "ref").headOption
      if refAttr.stringValue.startsWith("$form-resources/")
    } {
      setvalue(List(refAttr), FormBuilder.buildItemsetResourcePointer(controlName, hasGroups))
      if (addHints && rawItems.exists(i => (i / "hint").exists(_.stringValue.nonAllBlank)) && (itemsetElem / "*:hint").isEmpty)
        insert(into = itemsetElem, after = itemsetElem / *, origin = elementInfo(XF -> "hint", List(attributeInfo("ref", "hint"))))
    }

    // Remove or clear no longer allowed values in the data
    // https://github.com/orbeon/orbeon-forms/issues/6043
    val dataHolders      = FormRunner.findDataHolders(controlName)
    val isMultiple       = findControlByName(controlName).exists(e => isMultipleSelectionControl(e.localname))
    val allowedValuesSet = values.toSet

    if (isMultiple) {
      dataHolders.foreach { dataHolder =>
        val remainingValues = dataHolder.stringValue.trimAllToEmpty.splitTo[List]().filter(allowedValuesSet)
        setvalue(dataHolder, remainingValues.mkString(" "))
      }
    } else {
      dataHolders.foreach { dataHolder =>
        if (! allowedValuesSet(dataHolder.stringValue.trimAllToEmpty))
          setvalue(dataHolder, "")
      }
    }
  }

  // Build an effective id for a given static id
  //
  // This assumes a certain hierarchy:
  //
  // - zero or more `*:section` containers
  // - zero or more `fr:grid` containers
  // - the only repeats are containers
  // - all containers must have stable (not automatically-generated by XForms) ids
  //
  def buildControlEffectiveId(control: NodeInfo): String = {
    val staticId = control.id

    // Ancestors from root to leaf except fb-body group if present
    val ancestorContainers =
      findAncestorContainersLeafToRoot(control, includeSelf = false).reverse filterNot isFBBody

    val containerIds = ancestorContainers map (_.id)
    val repeatDepth  = ancestorContainers count isRepeat

    XFormsId(staticId, containerIds.toList, 1 to repeatDepth map (_ => 1) toList).toEffectiveId
  }

  def findNewActions(modelElemOpt: Option[NodeInfo]): NodeColl =
    modelElemOpt.toList child (FRActionTest || FBActionTest)

  def findNewListeners(modelElemOpt: Option[NodeInfo]): NodeColl =
    modelElemOpt.toList child (FRListenerTest || FBListenerTest)

  def findLegacyActions(modelElemOpt: Option[NodeInfo]): NodeColl =
    modelElemOpt.toList child FBActionTest filter (_.id.endsWith("-binding"))

  // Trait to restrict the context we need for renaming
  trait RenameContext {
    def modelElemOpt        : Option[NodeInfo] // for actions and services
    def containerBindElemOpt: Option[NodeInfo]
    def metadataRootElemOpt : Option[NodeInfo] // for template parameters
    def viewContainerElem   : NodeInfo
  }

  def renameControlReferences(
    oldName        : String,
    newName        : String,
    oldControlIdOpt: Option[String] = None // for renaming legacy actions
  )(implicit
    ctx            : FormBuilderDocContext
  ): Int =
    renameControlReferencesWithRenameCtx(
      oldName         = oldName,
      newName         = newName,
      oldControlIdOpt = oldControlIdOpt
    )(
      new RenameContext {
        def modelElemOpt        : Option[NodeInfo] = Some(ctx.modelElem)
        def containerBindElemOpt: Option[NodeInfo] = ctx.topLevelBindElemOpt
        def metadataRootElemOpt : Option[NodeInfo] = ctx.metadataRootElemOpt
        def viewContainerElem   : NodeInfo         = ctx.bodyElem
      }
    )

  // See also `controls.xsl` for the handling of `replaceVarReferencesWithFunctionCallsFromString()`. Unfortunately there is
  // duplication of logic here.
  def renameControlReferencesWithRenameCtx(
    oldName        : String,
    newName        : String,
    oldControlIdOpt: Option[String] = None // for renaming legacy actions
  )(implicit
    ctx            : RenameContext
  ): Int = {

    val functionLibrary = inScopeContainingDocument.partAnalysis.functionLibrary

    var countOfUpdatedValues = 0

    def updateNode(newValue: String)(node: NodeInfo): Unit =
      if (XFormsAPI.setvalue(node, newValue).exists(_._2))
        countOfUpdatedValues += 1

    def renameNodeContent(elemOrAtt: NodeInfo, avt: Boolean): Unit =
      FormRunnerRename.replaceVarAndFnReferences(
        xpathString      = elemOrAtt.stringValue,
        namespaceMapping = NamespaceMapping(elemOrAtt.namespaceMappings.toMap),
        functionLibrary  = functionLibrary,
        avt              = avt,
        oldName          = oldName,
        newName          = newName
      ) foreach { newValue =>
        updateNode(newValue)(elemOrAtt)
      }

    // Replace formulas in binds
    locally {
      val bindElems = ctx.containerBindElemOpt.toList descendantOrSelf *

      bindElems att XMLNames.FormulaTest foreach (renameNodeContent(_, avt = false))

      bindElems child NestedBindElemTest att ValueTest foreach (renameNodeContent(_, avt = false))
    }

    // Replace references in template parameters
    locally {

      // Below we use local name tests because within metadata, email templates now use non-namespaced elements for
      // template parameters, while in other places we used namespaced elements.
      val params =
        (ctx.viewContainerElem :: ctx.metadataRootElemOpt.toList ++ (ctx.modelElemOpt.toList / SubmissionTest)) descendant "param"

      params child "controlName"   filter
        (_.stringValue == oldName) foreach
        updateNode(newName)

      params child "expr" foreach
        (renameNodeContent(_, avt = false))
    }

    val emailTemplates = ctx.metadataRootElemOpt.toList / "email" / "templates" / "template"

    // Update email headers
    // https://github.com/orbeon/orbeon-forms/issues/6741
    locally {
      (emailTemplates / "headers" / "header")
        .filter(_.attValueOpt("type").contains("control-value"))
        .filter(_.stringValue == oldName)
        .foreach(updateNode(newName))
    }

    // Update 'enable-if-true' expressions in email templates
    // https://github.com/orbeon/orbeon-forms/issues/6897
    locally {
      (emailTemplates / "enable-if-true").foreach(renameNodeContent(_, avt = false))
    }

    // Update PDF header/footer control references and formulas in form metadata
    // https://github.com/orbeon/orbeon-forms/issues/5660
    locally {
      val pdfHeaderFooters = ctx.metadataRootElemOpt.toList / PdfHeaderFooterXML.RootElemName

      for (paramElem <- pdfHeaderFooters / "parameters" / "param") {
        paramElem.attValueOpt("type").flatMap(_.trimAllToOpt) match {
          case Some("control-value") =>
            (paramElem /@ "control-name")
              .filter(_.stringValue == oldName)
              .foreach(updateNode(newName))
          case Some("formula") =>
            (paramElem /@ "value").find(_.stringValue.nonAllBlank) match {
              case Some(valueAtt) => renameNodeContent(valueAtt, avt = false)
              case None           => renameNodeContent(paramElem, avt = false)
            }
          case _ =>
        }
      }

      (pdfHeaderFooters / "pages" / * / * / * /@ "visible")
        .foreach(renameNodeContent(_, avt = false))
    }

    // Update process control/section references and XPath/AVT expressions in form metadata
    // https://github.com/orbeon/orbeon-forms/issues/7871
    locally {
      for {
        procElem  <- ctx.metadataRootElemOpt.toList / "processes" / "process"
        source    <- procElem.stringValue.trimAllToOpt
        rootGroup <- Try(ProcessParser.parse(source)).toOption
      } locally {
        val processXPathNamespaces =
          NamespaceMapping(procElem.namespaceMappings.toMap ++ ProcessEditorUI.ProcessNamespaceMapping)
        val processAvtNamespaces =
          NamespaceMapping(procElem.namespaceMappings.toMap ++ ProcessInterpreter.StandardNamespaceMapping.mapping)

        def renameExprStr(raw: String, ns: NamespaceMapping, avt: Boolean): Option[String] =
          Try(
            FormRunnerRename.replaceVarAndFnReferences(
              xpathString      = raw,
              namespaceMapping = ns,
              functionLibrary  = functionLibrary,
              avt              = avt,
              oldName          = oldName,
              newName          = newName
            )
          ).toOption.flatten

        def rewriteExpr(expr: ExprNode): (ExprNode, Boolean) = expr match {
          case GroupNode(first, rest) =>
            val (newFirst, firstChanged) = rewriteExpr(first)
            var anyChanged = firstChanged
            val newRest = rest.map { case (comb, child) =>
              val (newChild, childChanged) = rewriteExpr(child)
              if (childChanged) anyChanged = true
              (comb, newChild)
            }
            (if (anyChanged) GroupNode(newFirst, newRest) else expr, anyChanged)

          case ConditionNode(xpath, thenBranch, elseBranch) =>
            val newXpathOpt              = renameExprStr(xpath, processXPathNamespaces, avt = false)
            val (newThen, thenChanged)   = rewriteExpr(thenBranch)
            val (newElse, elseChanged)   =
              elseBranch match {
                case Some(e) =>
                  val (ne, ec) = rewriteExpr(e)
                  (Some(ne), ec)
                case None =>
                  (None, false)
              }
            val changed = newXpathOpt.isDefined || thenChanged || elseChanged
            (if (changed) ConditionNode(newXpathOpt.getOrElse(xpath), newThen, newElse) else expr, changed)

          case ActionNode(actionName, params) =>
            val actionDefOpt = ActionDefsByName.get(actionName)
            val presentNames =
              params.map {
                case (Some(pName), _) => pName
                case (None, pVal)     => resolveUnnamedParamName(actionName, pVal)
              }.filter(_.nonEmpty).toSet

            var anyChanged = false
            val newParams = params.map { case (keyOpt, pVal) =>
              val pName       = keyOpt.getOrElse(resolveUnnamedParamName(actionName, pVal))
              val paramDefOpt = actionDefOpt.flatMap(_.paramsByName.get(pName))
              val valueMode   =
                paramDefOpt
                  .map(_.valueMode)
                  .getOrElse(if (actionDefOpt.exists(_.allowsCustomParams)) ValueMode.Avt else ValueMode.Literal)

              val newValOpt: Option[String] =
                if (valueMode == ValueMode.XPath && pVal.nonAllBlank) {
                  renameExprStr(pVal, processXPathNamespaces, avt = false)
                } else if (valueMode == ValueMode.Avt && containsAvtBraces(pVal)) {
                  renameExprStr(pVal, processAvtNamespaces, avt = true)
                } else {
                  paramDefOpt.map(_.kind) match {
                    case Some(ParamControlKind.ControlNameSelect)
                        if ! (presentNames - pName).contains("section-name") && pVal.trimAllToEmpty == oldName =>
                      Some(newName)
                    case Some(ParamControlKind.SectionNameSelect)
                        if pVal.trimAllToEmpty == oldName =>
                      Some(newName)
                    case _ =>
                      None
                  }
                }

              newValOpt match {
                case Some(newVal) =>
                  anyChanged = true
                  (keyOpt, newVal)
                case None =>
                  (keyOpt, pVal)
              }
            }
            (if (anyChanged) ActionNode(actionName, newParams) else expr, anyChanged)
        }

        val (rewrittenRoot, changed) = rewriteExpr(rootGroup)
        if (changed) {
          val serialized = rewrittenRoot match {
            case GroupNode(first, rest) =>
              if (rest.isEmpty)
                first.serialize
              else
                first.serialize + " " +
                  rest.flatMap { case (comb, e) => List(comb.name, e.serialize) }.mkString(" ")
            case other =>
              other.serialize
          }
          updateNode(serialized)(procElem)
        }
      }
    }

    // Update Summary control column ordering in form metadata
    locally {
      val summaryControlCols =
        ctx.metadataRootElemOpt.toList /
          org.orbeon.oxf.fr.FormRunnerSummaryOrder.SummaryControlColumnsElemName /
          org.orbeon.oxf.fr.FormRunnerSummaryOrder.ColumnElemName

      // Top-level `@control` (skip when `@section-name` targets a section template)
      summaryControlCols
        .filter(_.attValueNonBlankOpt(org.orbeon.oxf.fr.FormRunnerSummaryOrder.SectionNameAttName).isEmpty)
        .flatMap(_ /@ org.orbeon.oxf.fr.FormRunnerSummaryOrder.ControlAttName)
        .filter(_.stringValue == oldName)
        .foreach(updateNode(newName))

      // Section template host `@section-name`
      summaryControlCols
        .flatMap(_ /@ org.orbeon.oxf.fr.FormRunnerSummaryOrder.SectionNameAttName)
        .filter(_.stringValue == oldName)
        .foreach(updateNode(newName))
    }

    // Update new actions
    locally {

      val newActions = findNewActions(ctx.modelElemOpt)

      // `fr:action//(@control | @repeat | @left | @right)` (skip `@control` when `@section-name` targets a section template)
      newActions descendant * att
        (ControlTest || RepeatTest || LeftTest || RightTest) filter
        (att => att.stringValue == oldName && ! (att.localname == "control" && att.parentOption.exists(_.attValue("section-name").trimAllToOpt.isDefined))) foreach
        updateNode(newName)

      // `fr:action//@section-name`
      newActions descendant * att
        "section-name" filter
        (_.stringValue == oldName) foreach
        updateNode(newName)

      // `fr:listener/@controls`
      findNewListeners(ctx.modelElemOpt) att ControlsTest foreach { att =>

        val newTokens = att.stringValue.splitTo[List]() map {
          case `oldName` => newName
          case other     => other
        }

        updateNode(newTokens mkString " ")(att)
      }

      // Attributes that can contain (non-AVT) XPath expressions
      newActions descendant * att
        (ValueTest || RefTest || ItemsTest || LabelTest || HintTest || ConditionTest) foreach
        (renameNodeContent(_, avt = false))

      newActions descendant * att
        (QName("location") || QName("message")) foreach
        (renameNodeContent(_, avt = true))

      val syncActions =
        ctx.modelElemOpt.toList child ((FR -> "synchronize-repeated-content") || (FB -> "synchronize-repeated-content"))

      syncActions descendantOrSelf * att
        (LeftTest || RightTest) filter
        (_.stringValue == oldName) foreach
        updateNode(newName)
    }

    // Update legacy actions
    locally {
      val legacyActions = findLegacyActions(ctx.modelElemOpt)

      oldControlIdOpt foreach { oldControlId =>

        val newControlId = newName + oldControlId.substringAfter(oldName)

        // `<xf:action event="xforms-value-changed" ev:observer="foo-control" if="true()">`
        legacyActions                     child
          XFActionTest                    att
          "observer"                      filter // when using a String we match on any namespace (for better or for worse)
          (_.stringValue == oldControlId) foreach
          updateNode(newControlId)
      }

      // `<xf:var name="control-name" value="'foo'"/>`
      legacyActions                            descendant
        XFORMS_VAR_QNAME                       filter
        (_.attValue("name") == "control-name") att
        VALUE_QNAME                            filter
        (_.stringValue == s"'$oldName'")       foreach
        updateNode(s"'$newName'")

      // `<xf:var name="response-items" value="//item"/>`
      // `<xf:var name="item-label"     value="@label"/>`
      // `<xf:var name="item-value"     value="@value"/>`
      // `<xf:var name="item-hint"      value="@hint"/>`
      legacyActions                                          descendant
        XFORMS_VAR_QNAME                                     filter
        (elem => ExpressionsVarNames(elem.attValue("name"))) flatMap
        (_.att(VALUE_QNAME))                                 foreach
        (renameNodeContent(_, avt = false))
    }

    def renameInNode(nodeInfo: NodeInfo, renameMappings: List[(Test, NodeInfo => Boolean, List[String], List[String])]): Unit =
      renameMappings foreach { case (test, filter, avtAtts, atts) =>
        nodeInfo descendant test filter filter foreach { elem =>
          avtAtts foreach { avtAtt =>
            elem.att(avtAtt).foreach(renameNodeContent(_, avt = true))
          }
          atts foreach { att =>
            elem.att(att).foreach(renameNodeContent(_, avt = false))
          }
        }
      }

    // In model (submissions)
    ctx.modelElemOpt.foreach(renameInNode(_, ModelRenameMappings))

    ctx.modelElemOpt.toList / SubmissionTest / ((XF -> "header") || (FB -> "header")) / (XFValueTest || (FB -> "value")) att ValueTest foreach
      (renameNodeContent(_, avt = false))

    // In body (controls)
    renameInNode(ctx.viewContainerElem, BodyRenameMappings)

    // Update Repeat choices source `@repeat`, `@label-control`, `@value-control`, `@hint-control` references on `xf:itemset`
    for (attName <- List("repeat", "label-control", "value-control", "hint-control"))
      (ctx.viewContainerElem descendant XFItemsetTest att attName)
        .filter(_.stringValue == oldName)
        .foreach(updateNode(newName))

    // Keep design-time `@data-fb-choices-detail` in sync after renaming a repeat or `$var` in `fb:itemset-ref`
    for {
      ctrl   <- ctx.viewContainerElem descendant *
      source <- ctrl.attValueOpt("data-fb-choices-source")
      is     <- (ctrl / XFItemsetTest).headOption
    } source match {
      case "repeat" =>
        is.attValueOpt(QName("repeat", FBNamespace)).foreach { v =>
          setvalue(ctrl /@ "data-fb-choices-detail", v.replace("{", "{{").replace("}", "}}"))
        }
      case "xpath" =>
        is.attValueOpt(QName("itemset-ref", FBNamespace)).foreach { v =>
          setvalue(ctrl /@ "data-fb-choices-detail", v.replace("{", "{{").replace("}", "}}"))
        }
      case _ =>
    }

    countOfUpdatedValues
  }

  private val ExpressionsVarNames = Set("control-value", "response-items", "item-label", "item-value", "item-hint")

  private val SubmissionTest: Test = FBSubmissionTest || (XF -> "submission")

  private val ModelRenameMappings: List[(Test, NodeInfo => Boolean, List[String], List[String])] = List(
    (SubmissionTest                                                       , _ => true, List("resource")                                                     , Nil),
  )

  private val BodyRenameMappings: List[(Test, NodeInfo => Boolean, List[String], List[String])] = List(
    // These should match what's in `controls.xsl`
    (FRContainerTest                                                      , isRepeat,  List("min", "max", "freeze", "remove-constraint", "clear-constraint"), Nil),
    (FRNumberTest || FRCurrencyTest || FRPercentageTest                   , _ => true, List("prefix", "suffix")                                             , Nil),
    ((FRRangeQName: Test) || xfQName("range")                             , _ => true, List("start", "end", "step", "prefix", "suffix")                     , Nil),
    (FRRatingQName                                                        , _ => true, List("max")                                                          , Nil),
    (FRScaleQName                                                         , _ => true, List("start", "end", "start-label", "end-label")                     , Nil),
    (FRHyperlinkQName                                                     , _ => true, List("href")                                                         , Nil),
    (FRQrCodeQName || FRBarcodeQName                                      , _ => true, List("content")                                                      , Nil),
    (FRDataboundSelect1QName || FRDataboundSelect1SearchQName || QName("databound-select", FRNamespace) || QName("databound-select-search", FRNamespace), _ => true, List("resource"), Nil),
    (*                                                                    , _ => true, List("selection")                                                    , Nil),
    // These are a little different from `controls.xsl` as in the XSLT we use a mode, `within-databound-itemset`, and
    // then match on the attributes. So instead we have a different setup below, mostly not not 100% equivalent.
    (XFItemsetTest || XFItemTest || XFChoicesTest                         , _ => true, Nil                                                                  , List("ref", "value", "label", "hint", "itemset-ref", "label-ref", "value-ref", "hint-ref")),
    (XFLabelTest || XFHelpTest || XFHintTest || XFAlertTest || XFValueTest, _ => true, Nil                                                                  , List("ref", "value")),
  )
}
