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

import cats.effect.IO
import io.circe.{Json, parser}
import org.orbeon.builder.FormBuilderPreferences
import org.orbeon.builder.rpc.FormBuilderRpcApiImpl
import org.orbeon.css.CSSSelectorParser
import org.orbeon.datatypes.{AboveBelow, Direction, MediatypeRange}
import org.orbeon.oxf.fb.FormBuilder.*
import org.orbeon.oxf.fb.Undo.UndoOrRedo
import org.orbeon.oxf.fb.UndoAction.*
import org.orbeon.oxf.fr
import org.orbeon.oxf.fr.*
import org.orbeon.oxf.fr.FormRunner.{allLangs, findControlByName, formRunnerProperty}
import org.orbeon.oxf.fr.Names.FormBinds
import org.orbeon.oxf.fr.NodeInfoCell.*
import org.orbeon.oxf.fr.XMLNames.{FRServiceCallTest, XFBindTest, XFInstanceTest, XFSendTest}
import org.orbeon.oxf.fr.permission.*
import org.orbeon.oxf.fr.process.{ProcessEditorParams, ProcessEditorUI, SimpleProcessCommon}
import org.orbeon.oxf.fr.process.SimpleProcess.{currentXFormsDocumentId, evaluateString}
import org.orbeon.oxf.externalcontext.SafeRequestContext
import org.orbeon.oxf.http.Headers
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.MarkupUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{AllowedExternalUrls, ContentTypes, CoreCrossPlatformSupport, Mediatypes, PathUtils}
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.action.XFormsAPI.*
import org.orbeon.oxf.xforms.action.actions.XXFormsInvalidateInstanceAction
import org.orbeon.oxf.xforms.analysis.controls.LHHA
import org.orbeon.oxf.xforms.analysis.model.{MipName, Types}
import org.orbeon.oxf.xforms.control.XFormsSingleNodeControl
import org.orbeon.oxf.xforms.control.controls.XFormsUploadControl
import org.orbeon.oxf.xforms.event.XFormsEvent.PropertyValue
import org.orbeon.oxf.xforms.event.events.XFormsSubmitEvent
import org.orbeon.oxf.xforms.event.{Dispatch, EventCollector}
import org.orbeon.oxf.xforms.function.XFormsFunction
import org.orbeon.oxf.xforms.model.XFormsModelSchemaValidator
import org.orbeon.oxf.xforms.submission.{InternalServiceRestrictionContext, XFormsModelSubmission}
import org.orbeon.oxf.xforms.xbl.BindingDescriptor.*
import org.orbeon.oxf.xforms.xbl.BindingIndex.DatatypeMatch
import org.orbeon.oxf.xforms.xbl.{BindingDescriptor, BindingIndex}
import org.orbeon.oxf.xforms.{NodeInfoFactory, XFormsContainingDocument}
import org.orbeon.oxf.xml.dom.Converter.*
import org.orbeon.oxf.xml.dom.Extensions.*
import org.orbeon.oxf.xml.{SaxonUtils, TransformerUtils, XMLConstants}
import org.orbeon.dom.saxon.DocumentWrapper
import org.orbeon.io.IOUtils
import org.orbeon.saxon.ArrayFunctions
import org.orbeon.saxon.function.Property
import org.orbeon.saxon.om.{NodeInfo, SequenceIterator}
import org.orbeon.saxon.value.QNameValue
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.scaxon.{NodeConversions, NodeInfoConversions}
import org.orbeon.xforms.XFormsNames.XFORMS_VAR_QNAME
import org.orbeon.xforms.{XFormsCrossPlatformSupport, XFormsId, XFormsNames}
import org.orbeon.xml.NamespaceMapping

import java.io.InputStream
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Base64
import scala.collection.immutable.SortedSet
import scala.util.control.NonFatal
import scala.util.{Failure, Success, Try}


object FormBuilderXPathApi {

  //@XPathFunction
  def containerMove(directionString: String): Unit = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    findSelectedCell
      .map(FormRunner.findAncestorContainersLeafToRoot(_, includeSelf = false))
      .flatMap(_.headOption)
      .foreach { container =>
        FormBuilder.moveSection(
          container,
          Direction.withName(directionString)
        ) foreach
          Undo.pushUserUndoAction
      }
  }

  //@XPathFunction
  def gridRowMove(
    currentCellElem: NodeInfo,
    direction      : String,
  ): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    val ops      = implicitly[CellOps[NodeInfo]]
    val gridElem = ops.gridForCell(currentCellElem)
    val allCells = Cell.analyze12ColumnGridAndFillHoles(gridElem, simplify = false, transpose = false).cells
    val bands    = Cell.rowBands(allCells)
    val cellY0   = ops.y(currentCellElem).getOrElse(1) - 1
    val fromIdx  = bands.indexWhere(_.contains(cellY0))
    val toIdx    = if (Direction.withName(direction) == Direction.Up) fromIdx - 1 else fromIdx + 1

    if (bands.indices.contains(fromIdx) && bands.indices.contains(toIdx))
      FormBuilder
        .rowMove(
          gridId      = gridElem.id,
          fromRowPos0 = bands(fromIdx).startRow0,
          toRowPos0   = bands(toIdx).startRow0
        )
        .foreach(Undo.pushUserUndoAction)
  }

  def doPublish(
    doc                  : NodeInfo,
    documentId           : String,
    formDefinitionVersion: String,
    versionComment       : String,
    available            : Boolean,
    upgradeFormDefinition: Boolean,
    formName             : String
  ): (Option[Int], Option[Int]) = {

    XFormsAPI.sendThrowOnError(
      "fb-publish-submission",
      List(
        PropertyValue("doc", Some(doc)),
        PropertyValue("document-id", Some(documentId)),
        PropertyValue("form-definition-version", Some(formDefinitionVersion)),
        PropertyValue("version-comment", Some(versionComment)),
        PropertyValue("available", Some(available)),
        PropertyValue("upgrade-form-definition", Some(upgradeFormDefinition))
      )
    )

    if (formName == "library")
      XXFormsInvalidateInstanceAction.doInvalidateInstance(
        resourceURI       = "/fr/service/custom/orbeon/builder/toolbox",
        handleXInclude    = None,
        ignoreQueryString = true
      )

    val ctx = FormBuilderDocContext()
    val responseElemOpt = ctx.formBuilderModel.flatMap(_.findInstance("fb-publish-response-instance")).map(_.rootElement)
    val publishedVersion = responseElemOpt.flatMap(e => (e / "published-version").headOption).flatMap(_.stringValue.toIntOption)
    val publishedAttachments = responseElemOpt.flatMap(e => (e / "published-attachments").headOption).flatMap(_.stringValue.toIntOption)

    (publishedVersion, publishedAttachments)
  }

  //@XPathFunction
  def publishedVersionsSummaryHtml(
    documents                  : Array[NodeInfo],
    currentDocument            : NodeInfo,
    app                        : String,
    form                       : String,
    popoverTitle               : String,
    notPublishedLabel          : String,
    pillTooltipPrefix          : String,
    openSummaryLabel           : String,
    openNewLabel               : String,
    modifiedLabel              : String,
    modifiedTooltipTemplate    : String,
    modifiedMultipleNote       : String,
    modifiedContentTooltip     : String,
    divergedLabel              : String,
    divergedTooltip            : String,
    divergedMatchesOlderTooltip: String,
    libraryUpdatedLabel        : String,
    libraryUpdatedTooltip      : String,
    availableLabel             : String,
    unavailableLabel           : String,
    lang                       : String
  ): String =
    FormBuilderSummarySupport.publishedVersionsSummaryHtml(
      documents                   = documents,
      currentDocument             = currentDocument,
      app                         = app,
      form                        = form,
      popoverTitle                = popoverTitle,
      notPublishedLabel           = notPublishedLabel,
      pillTooltipPrefix           = pillTooltipPrefix,
      openSummaryLabel            = openSummaryLabel,
      openNewLabel                = openNewLabel,
      modifiedLabel               = modifiedLabel,
      modifiedTooltipTemplate     = modifiedTooltipTemplate,
      modifiedMultipleNote        = modifiedMultipleNote,
      modifiedContentTooltip      = modifiedContentTooltip,
      divergedLabel               = divergedLabel,
      divergedTooltip             = divergedTooltip,
      divergedMatchesOlderTooltip = divergedMatchesOlderTooltip,
      libraryUpdatedLabel         = libraryUpdatedLabel,
      libraryUpdatedTooltip       = libraryUpdatedTooltip,
      availableLabel              = availableLabel,
      unavailableLabel            = unavailableLabel,
      lang                        = lang
    )

  //@XPathFunction
  def canonicalFormHash(doc: NodeInfo): String =
    FormBuilderSaveSupport.canonicalFormHash(doc)

  //@XPathFunction
  def compareWithPublished(
    fbDeannotatedForm  : NodeInfo,
    fbDocumentId       : String,
    app                : String,
    form               : String,
    selectedVersion    : String,
    latestVersion      : Int,
    versioningSupported: Boolean,
    formsMetadataOrNull: NodeInfo,
    publishedFormOrNull: NodeInfo
  ): NodeInfo =
    FormBuilderPublishComparison.compareWithPublishedAsXml(
      fbDeannotatedForm   = fbDeannotatedForm,
      fbDocumentId        = fbDocumentId,
      app                 = app,
      form                = form,
      selectedVersion     = selectedVersion,
      latestVersion       = latestVersion,
      versioningSupported = versioningSupported,
      formsMetadataOrNull = formsMetadataOrNull,
      publishedFormOrNull = publishedFormOrNull
    )

  //@XPathFunction
  def publishForm(
    doc                  : NodeInfo,
    documentId           : String,
    formDefinitionVersion: String,
    versionComment       : String,
    available            : Boolean,
    formName             : String
  ): Unit =
    publishForm(
      doc                   = doc,
      documentId            = documentId,
      formDefinitionVersion = formDefinitionVersion,
      versionComment        = versionComment,
      available             = available,
      upgradeFormDefinition = true,
      formName              = formName
    )

  //@XPathFunction
  def publishForm(
    doc                  : NodeInfo,
    documentId           : String,
    formDefinitionVersion: String,
    versionComment       : String,
    available            : Boolean,
    upgradeFormDefinition: Boolean,
    formName             : String
  ): Unit =
    saveThenContinue("publishForm()") {
      doPublish(
        doc                   = doc,
        documentId            = documentId,
        formDefinitionVersion = formDefinitionVersion,
        versionComment        = versionComment,
        available             = available,
        upgradeFormDefinition = upgradeFormDefinition,
        formName              = formName
      )
    }

  //@XPathFunction
  def saveThenExport(exportFormat: String): Unit =
    saveThenContinue("saveThenExport()") {
      justExport(exportFormat)
    }

  //@XPathFunction
  def justExport(exportFormat: String): Unit =
    XFormsAPI.sendThrowOnError(
      "fb-export-submission",
      List(
        PropertyValue("export-format", Some(exportFormat))
      )
    )

  //@XPathFunction
  def saveAs(documentId: String): Unit =
    saveThenContinue("saveThenExport()") {
      // TODO: 2024-06-02: This is not used but should be modified if `save-as` is implemented.
      //  https://github.com/orbeon/orbeon-forms/issues/6342
      <xf:action type="javascript">
        <xf:param name="documentId" value="fr:document-id()"/>
        <xf:body>ORBEON.builder.private.API.updateLocationDocumentId(documentId)</xf:body>
      </xf:action>
      ???
    }

  private def saveThenContinue(description: String)(body: => Unit): Unit = {

    def continuation(xfcd: XFormsContainingDocument, t: Try[Any]): Either[Try[Unit], Nothing] = t match {
      case Failure(t) => Left(Failure(t))
      case Success(_) => Left(Try(body))
    }

    process.SimpleProcess.runProcessByName("oxf.fr.detail.process", "save") match {
      case Left(t)       => continuation(null /* not used in our continuation above */, t)
      case Right(future) => process.SimpleProcess.submitContinuation(s"continuation of `$description`", IO.fromFuture(IO.pure(future)), continuation)
    }
  }

  //@XPathFunction
  def isProcessValid(processString: String): Boolean =
    trimAllToOpt(processString).exists(s => Try(process.ProcessParser.parse(s)).isSuccess)

  // Used by Form Builder: `form-definition-xhtml`, `test-pdf`
  //@XPathFunction
  def buildContentDispositionHeader(doc: NodeInfo, formatName: String, propertyProfileOrNull: String): String = {

    // TODO: Use namespaces from appropriate scope.
    // TODO: Ideally the expression would have access to various aspects of the form, e.g. the form title in a
    //  structured way. For now, we pass a reference to the root element of the edited form's metadata, which gives a
    //  little flexibility.
    val filenameProperty      = s"oxf.fr.detail.$formatName.filename"
    val filenamePropertyValue = formRunnerProperty(filenameProperty, AppForm.FormBuilder, propertyProfileOrNull.trimAllToOpt).flatMap(trimAllToOpt)
    val filenameFromProperty  = filenamePropertyValue.map(evaluateString(_, FormBuilderDocContext(doc).metadataRootElem)).flatMap(trimAllToOpt)
    val filename              = filenameFromProperty.getOrElse(currentXFormsDocumentId)

    val filenameWithExt =
      PathUtils.findExtension(filename) match {
        case Some(_) => filename
        case None    => s"$filename.${Mediatypes.getExtensionForMediatypeOrThrow(ContentTypes.XhtmlContentType)}"
      }

    Headers.buildContentDispositionHeader(s"$filenameWithExt")._2
  }

  // This is called when the user adds/removes an iteration, as we want to update the templates in this case in order
  // to adjust the default number of iterations. See https://github.com/orbeon/orbeon-forms/issues/2379
  //@XPathFunction
  def updateTemplatesFromDynamicIterationChange(controlName: String): Unit = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    FormRunner.findControlByName(FormRunner.controlNameFromId(controlName)) foreach { controlElem =>
      assert(FormRunner.isRepeat(controlElem))
      updateTemplatesCheckContainers(FormRunner.findAncestorRepeatNames(controlElem).to(Set))
    }
  }

  // Rename a control's nested iteration if any
  //@XPathFunction
  def renameControlIterationIfNeeded(
    oldControlName             : String,
    newControlName             : String,
    oldChildElementNameOrBlank : String,
    newChildElementNameOrBlank : String
  ): Unit =
    FormBuilder.renameControlIterationIfNeeded(
      oldControlName,
      newControlName,
      oldChildElementNameOrBlank.trimAllToOpt,
      newChildElementNameOrBlank.trimAllToOpt
    )(FormBuilderDocContext())

  //@XPathFunction
  def renameControlIfNeeded(oldName: String, newName: String, addToUndoStack: Boolean): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    FormBuilder.renameControlIfNeeded(oldName, newName) filter
      (_ => addToUndoStack) foreach
      Undo.pushUserUndoAction
  }

  //@XPathFunction
  def renameServiceIfNeeded(oldNameOrBlank: String, newName: String): Unit =
    Option(oldNameOrBlank)
      .flatMap(_.trimAllToOpt)
      .filter(_ != newName)
      .foreach { oldName =>
      implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
      FormBuilder.renameServiceReferences(oldName, newName)
    }

  // Get the normalized value of a computed MIP for the given control name and computed MIP name
  // If `controlName` is `null`, try the top-level bind (`fr-form-binds`).
  //@XPathFunction
  def readDenormalizedCalculatedMip(controlName: String, mipName: String): String =
    readDenormalizedCalculatedMip(controlName, mipName, iteration = false)

  //@XPathFunction
  def readDenormalizedCalculatedMipForIteration(controlName: String, mipName: String): String =
    readDenormalizedCalculatedMip(controlName, mipName, iteration = true)

  private def readDenormalizedCalculatedMip(controlName: String, mipName: String, iteration: Boolean): String = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    val resultOpt =
      for {
        mip             <- MipName.AllComputedMipsByName.get(mipName)
        controlBindElem <-
          if (controlName ne null)
            FormRunner.findBindByName(controlName)
          else
            FormRunner.findInBindsTryIndex(FormBinds)
        bindElem        <- if (iteration) controlBindElem / XFBindTest headOption else Some(controlBindElem)
      } yield
        FormRunner.readDenormalizedCalculatedMip(bindElem, mip, mipToFBMIPQNames(mip)._1)

    resultOpt getOrElse (throw new IllegalArgumentException)
  }

  //@XPathFunction
  def writeAndNormalizeCalculatedMip(controlName: String, mipName: String, mipValue: String): Unit =
    writeAndNormalizeCalculatedMip(controlName, mipName, mipValue, iteration = false)

  //@XPathFunction
  def writeAndNormalizeCalculatedMipForIteration(controlName: String, mipName: String, mipValue: String): Unit =
    writeAndNormalizeCalculatedMip(controlName, mipName, mipValue, iteration = true)

  private def writeAndNormalizeCalculatedMip(
    controlName: String,
    mipName    : String,
    mipValue   : String,
    iteration  : Boolean
  ): Unit = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    val resultOpt =
      for {
        mip <- MipName.AllComputedMipsByName.get(mipName)
      } yield
        FormBuilder.writeAndNormalizeMip(Option(controlName), mip, mipValue, iteration = iteration)

    resultOpt getOrElse (throw new IllegalArgumentException)
  }

  //@XPathFunction
  def setRepeatProperties(
    controlName          : String,
    repeat               : Boolean,
    userCanAddRemove     : Boolean,
    numberRows           : Boolean,
    usePaging            : Boolean,
    min                  : String,
    max                  : String,
    freeze               : String,
    iterationNameOrEmpty : String,
    applyDefaults        : Boolean,
    initialIterations    : String
  ): Unit =
    FormBuilder.setRepeatProperties(
      controlName          = controlName,
      repeat               = repeat,
      userCanAddRemove     = userCanAddRemove,
      numberRows           = numberRows,
      usePaging            = usePaging,
      min                  = min,
      max                  = max,
      freeze               = freeze,
      iterationNameOrEmpty = iterationNameOrEmpty,
      applyDefaults        = applyDefaults,
      initialIterations    = initialIterations
    )(FormBuilderDocContext())

  //@XPathFunction
  def selectCellForControlId(controlId: String): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    FormRunner.findControlByName(FormRunner.controlNameFromId(controlId)).toList flatMap
      (_ parent CellTest) foreach selectCell
  }

  //@XPathFunction
  def findControlIdByName(inDoc: NodeInfo, controlName: String): Option[String] =
    FormRunner.findControlIdByName(controlName )(new InDocFormRunnerDocContext(inDoc))

  //@XPathFunction
  def findRepeatIterationNameOrEmpty(inDoc: NodeInfo, controlName: String): String = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext(inDoc)
    FormRunner.findRepeatIterationName(controlName) getOrElse ""
  }

  //@XPathFunction
  def getCurrentlySelectedCell: NodeInfo =
    findSelectedCell(FormBuilderDocContext()).orNull

  //@XPathFunction
  def getStartingCell: NodeInfo =
    findStartingCell(FormBuilderDocContext()).orNull

  // Write back everything
  //@XPathFunction
  def writeAlertsAndValidationsAsXML(
    controlName      : String,
    newAppearance    : String,
    defaultAlertElem : NodeInfo,
    validationElems  : Array[NodeInfo]
  ): Unit =
    writeAlertsAndValidationsAsXML(
      controlName        = controlName,
      newAppearance      = newAppearance,
      defaultAlertElem   = defaultAlertElem,
      validationElems    = validationElems,
      controlElemUpdated = false
    )

  //@XPathFunction
  def writeAlertsAndValidationsAsXML(
    controlName       : String,
    newAppearance     : String,
    defaultAlertElem  : NodeInfo,
    validationElems   : Array[NodeInfo],
    controlElemUpdated: Boolean
  ): Unit =
    FormBuilder.writeAlertsAndValidationsAsXML(
      controlName,
      newAppearance,
      defaultAlertElem,
      validationElems.to(List),
      controlElemUpdated
    )(FormBuilderDocContext())

  //@XPathFunction
  def writeAlertsAndValidationsAsXML(
    controlName           : String,
    newAppearance         : String,
    defaultAlertElem      : NodeInfo,
    validationElems       : Array[NodeInfo],
    controlElemUpdated    : Boolean,
    skipControlElemRename : Boolean
  ): Unit =
    FormBuilder.writeAlertsAndValidationsAsXML(
      controlName,
      newAppearance,
      defaultAlertElem,
      validationElems.to(List),
      controlElemUpdated,
      skipControlElemRename
    )(FormBuilderDocContext())

  //@XPathFunction
  def setControlLHHAMediatype(controlName: String, lhha: String, isHTML: Boolean): Unit =
    FormBuilder.setControlLhhatMediatype(controlName, lhha, isHTML)(FormBuilderDocContext())

  // Do the pre/post insertions/deletions needed for optional LHHT elements
  def settingControlLabelHintHelpOrText[T](
    controlName  : String,
    lhht         : String,
    forceOptional: Boolean
  )(
    controlSetter: FormBuilderDocContext => T
  ): T = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    val isOptionalLHHAT = {
      forceOptional                                          ||
      lhht == LHHA.Help.entryName                            ||
      lhht == fr.XMLNames.FRShortLabelQName.localName        ||
      lhht == fr.XMLNames.FRIterationLabelQName.localName    ||
      lhht == fr.XMLNames.FRAddIterationLabelQName.localName ||
      lhht == fr.XMLNames.FRRemoveIterationLabelQName.localName
    }

    // Make sure an optional element is present while we set content or attributes
    if (isOptionalLHHAT)
      FormBuilder.ensureCleanLHHAElements(controlName, lhht, count = 1, replace = true, keepParams = true)

    val t = controlSetter(ctx)

    // If an optional element turns out to be empty, then remove it
    if (isOptionalLHHAT) {
      val (doDelete, holders) =
        holdersToRemoveIfHasBlankOrMissingLHHAForAllLangs(controlName, FormBuilder.getControlLhhat(controlName, lhht).toList, lhht)

      if (doDelete) {
        delete(holders)
        delete(findControlByName(controlName).toList child controlLHHATQName(lhht))
      }
    }

    t
  }

  // Called by `dialog-container-settings.xbl`.
  //@XPathFunction
  def setControlLabelHintHelpOrText(
    controlName : String,
    lhht        : String,
    value       : String,
    params      : Array[NodeInfo],
    isHTML      : Boolean
  ): Unit =
    settingControlLabelHintHelpOrText(controlName, lhht, forceOptional = lhht == LHHA.Label.entryName) { implicit ctx: FormBuilderDocContext =>
      FormBuilder.setControlLabelHintHelpOrText(controlName, lhht, value, Some(params), isHTML)
    }

  //@XPathFunction
  def setControlLabelHintHelpOrTextForAllLangs(
    controlName : String,
    lhht        : String,
    values      : Array[NodeInfo],
    params      : Array[NodeInfo],
    isHTML      : Boolean,
    automatic   : String
  ): Unit =
    FormBuilder.setControlLabelHintHelpOrTextForAllLangs(
      controlName   = controlName,
      lhht          = lhht,
      langValues    = values.map { nodeInfo =>
        val lang = nodeInfo.attValue("lang")
        val value = nodeInfo.getStringValue
        lang -> Seq(value)
      },
      params        = params,
      isHTML        = isHTML,
      automatic     = automatic.toBooleanOption,
      forceOptional = false
    )

  // Set the control's items for all languages
  //@XPathFunction
  def setControlItems(controlName: String, items: NodeInfo): Unit =
    FormBuilder.setControlItems(controlName, items)(FormBuilderDocContext())

  // For a given control, set the mediatype on the itemset labels to be HTML or plain text
  //@XPathFunction
  def setItemsetHTMLMediatype(controlName: String, isHTML: Boolean): Unit = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    if (isHTML != FormBuilder.isItemsetHTMLMediatype(controlName)) {
      val itemsetEl = FormRunner.findControlByName(controlName).toList child "itemset"
      val labelHintEls = Seq("label", "hint") flatMap (itemsetEl.child(_))
      setHTMLMediatype(labelHintEls, isHTML)
    }
  }

  //@XPathFunction
  def isItemsetHTMLMediatype(controlName: String): Boolean =
    FormBuilder.isItemsetHTMLMediatype(controlName)(FormBuilderDocContext())

  //@XPathFunction
  def initializeGrids(doc: NodeInfo): Unit = {

    // Create context explicitly based on the document passed, as the node might not be
    // in the main Form Builder instance yet.
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext(doc)

    // 1. Annotate all the grid and grid cells of the given document with unique ids,
    // if they don't have them already. We do this so that ids are stable as we move
    // things around, otherwise if the XForms document is recreated new automatic ids
    // are generated for objects without id.
    FormBuilder.annotateGridsAndCells(ctx.bodyElem)

    // 2. Select the first td if any
    ctx.bodyElem descendant GridTest descendant CellTest take 1 foreach selectCell
  }

  //@XPathFunction
  def findModelElem(doc: NodeInfo): NodeInfo =
    FormBuilderDocContext(doc).modelElem

  //@XPathFunction
  def findDataInstanceElem(doc: NodeInfo): NodeInfo =
    FormBuilderDocContext(doc).dataInstanceElem

  //@XPathFunction
  def findMetadataInstanceElem(doc: NodeInfo): NodeInfo =
    FormBuilderDocContext(doc).metadataInstanceElem

  // Create template content from a bind name
  // Called from XSLT in `annotate-migrate.xbl`
  // FIXME: Saxon can pass null as `bindings`.
  //@XPathFunction
  def createTemplateContentFromBindName(inDoc: NodeInfo, name: String, bindingsOrNull: List[NodeInfo]): Option[NodeInfo] = {
    val bindings = Option(bindingsOrNull) getOrElse Nil
    // Don't use `ctx.bindingIndex`, which won't work as there is no live Form Builder document yet given that this is
    // called during XSLT form migration. Instead, the caller passes an explicit list of bindings.
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext(inDoc)
    implicit val index: BindingIndex[BindingDescriptor] =
      buildIndexFromBindingDescriptors(getAllRelevantDescriptors(bindings))
    FormRunnerTemplatesOps.createTemplateContentFromBindName(name)
  }

  // See: https://github.com/orbeon/orbeon-forms/issues/633
  // See: https://github.com/orbeon/orbeon-forms/issues/3073
  //@XPathFunction
  def updateSectionTemplateContentHolders(inDoc: NodeInfo): Unit = {

    // Create context explicitly based on the document passed, as the node might not be
    // in the main Form Builder instance yet.
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext(inDoc)

    // Find data holders for all section templates
    val holdersWithRoots =
      for {
        sectionElem   <- FormRunner.findSectionsWithTemplates
        isRepeated    = FormRunner.isContentRepeat(sectionElem)
        sectionName   <- FormRunner.getControlNameOpt(sectionElem).toList
        holder        <- FormRunner.findDataHolders(sectionName)
        componentElem <- FormRunner.findComponentElemForSection(sectionElem)
        bindingElem   <- FormRunner.findXblBinding(ctx.bodyElem, componentElem.uriQualifiedName)
        instance      <- FormRunner.findXblInstance(bindingElem, fr.Names.FormTemplate)
        instanceRoot  <- instance / * headOption
      } yield
        (holder, instanceRoot, isRepeated)

    // Content of the holder, copied from the template instance without the namespace declarations in scope in the
    // XBL, see #7619
    def holderContent(instanceRoot: NodeInfo, holder: NodeInfo): collection.Seq[NodeInfo] =
      (instanceRoot / *).map(NodeInfoFactory.copyElementInfoWithoutExtraNamespaces(_, Some(holder)))

    holdersWithRoots foreach {
      case (holder, instanceRoot, false) =>
        delete(holder / *)
        insert(into = holder, origin = holderContent(instanceRoot, holder))
      case (holder, instanceRoot, true) =>
        // https://github.com/orbeon/orbeon-forms/issues/7352
        holder / * foreach { iterationHolder =>
          delete(iterationHolder / *)
          insert(into = iterationHolder, origin = holderContent(instanceRoot, iterationHolder))
        }
    }
  }

  // Remove the unneeded namespace declarations which previous versions of Form Builder introduced into the form
  // definition, for example on `fr:body`, on controls, and in the data holders of section templates. Only the body
  // and the data instances are processed, and declarations used by names, QNames, or XPath expressions are kept.
  //@XPathFunction
  def removeUnneededNamespaceDeclarationsFromForm(inDoc: NodeInfo): Unit = {

    // Create context explicitly based on the document passed, as the node might not be
    // in the main Form Builder instance yet.
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext(inDoc)

    val instanceRootElems =
      ctx.modelElem / XFInstanceTest filter { instanceElem =>
        instanceElem.id == fr.Names.FormInstance || FormRunner.isTemplateId(instanceElem.id)
      } child *

    (ctx.bodyElemOpt.toList ++ instanceRootElems) foreach { elem =>
      val domElem = NodeInfoConversions.unsafeUnwrapElement(elem)
      domElem.removeUnneededNamespaceDeclarations(
        domElem.parentElemOpt.map(_.allInScopeNamespacesAsStrings).getOrElse(Map.empty)
      )
    }
  }

  // Find all resource holders and elements which are unneeded because the resources are blank
  //@XPathFunction
  def findBlankHelpHoldersAndElements(inDoc: NodeInfo): Iterable[NodeInfo] = {

    // Create context explicitly based on the document passed, as the node might not be
    // in the main Form Builder instance yet.
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext(inDoc)

    val lhha = LHHA.Help

    val lhhaTest: Test = LHHA.QNameForValue(lhha)

    val allHelpElementsWithControlNames =
      ctx.bodyElem
        .descendant(lhhaTest)
        .map(lhhaElem => lhhaElem -> lhhaElem.attValue("ref"))
        .collect { case (lhhaElem, HelpRefMatcher(controlName)) => lhhaElem -> controlName }

    allHelpElementsWithControlNames flatMap { case (lhhaElement, controlName) =>

      val (doDelete, holders) =
        holdersToRemoveIfHasBlankOrMissingLHHAForAllLangs(controlName, List(lhhaElement), lhha.entryName)

      if (doDelete)
        holders :+ lhhaElement
      else
        Nil
    }
  }

  //@XPathFunction
  def nextValidationIds(inDoc: NodeInfo, count: Int): Iterable[String] =
    FormBuilder.nextTmpIds(token = Names.Validation, count = count)(FormBuilderDocContext(inDoc))

  //@XPathFunction
  def hasCustomIterationName(controlName: String): Boolean = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    FormRunner.findRepeatIterationName(controlName) exists (isCustomIterationName(controlName, _))
  }

  // NOTE: Value can be a simple AVT
  //@XPathFunction
  def getNormalizedMin(doc: NodeInfo, gridName: String): String =
    FormBuilder.getNormalizedMin(doc, gridName)(new InDocFormRunnerDocContext(doc))

  //@XPathFunction
  def getNormalizedFreeze(doc: NodeInfo, gridName: String): String =
    FormBuilder.getNormalizedFreeze(doc, gridName)(new InDocFormRunnerDocContext(doc))

  // Get the grid's normalized max attribute, the empty sequence if no maximum
  //@XPathFunction
  def getNormalizedMaxOrEmpty(doc: NodeInfo, gridName: String): String =
    FormBuilder.getNormalizedMax(doc, gridName)(new InDocFormRunnerDocContext(doc)).orNull

  //@XPathFunction
  def getAllNamesInUseAsString: String = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    FormBuilder.getAllNamesInUse.mkString(" ")
  }

  //@XPathFunction
  def controlsWithSorting(currentControlName: String): String = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    val currentControlNameOpt               = Option(currentControlName)

    FormRunner
      .getAllControlsWithIdsExcludeContainers
      .filter(control => (control / "*:index" / "*:default-sort-column").nonEmpty)
      .map(FormRunner.getControlName)
      .filterNot(currentControlNameOpt.contains)
      .mkString(" ")
  }

  //@XPathFunction
  def findNextContainer(controlName: String, previousOrNext: String): Option[NodeInfo] = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    val allContainersWithSettings = FormBuilder.getAllContainerControlsWithIds filter FormRunner.hasContainerSettings

    previousOrNext match {
      case "previous" => allContainersWithSettings takeWhile (n => FormRunner.getControlName(n) != controlName) lastOption
      case "next"     => allContainersWithSettings dropWhile (n => FormRunner.getControlName(n) != controlName) drop 1 headOption
    }
  }

  // From a control element (say `<fr:autocomplete>`), returns the corresponding `<xbl:binding>`
  //@XPathFunction
  def bindingForControlElementOrEmpty(controlElement: NodeInfo): NodeInfo = {
    implicit val index: BindingIndex[BindingDescriptor] = FormBuilderDocContext().bindingIndex
    FormBuilder.bindingForControlElement(controlElement).orNull
  }

  //@XPathFunction
  def hasViewTemplateSupportElementFor(binding: NodeInfo, name: String): Boolean =
    FormBuilder.hasViewTemplateSupportElementFor(binding, name)

  //@XPathFunction
  def containerById(containerId: String): NodeInfo =
    FormBuilder.containerById(containerId)(FormBuilderDocContext())

  // Return the first default alert for the given control, or a blank template if none exists
  //@XPathFunction
  def readDefaultAlertAsXML(controlName: String): NodeInfo = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    AlertDetails.fromForm(controlName)(FormBuilderDocContext())              find
      (_.default)                                                            getOrElse
      AlertDetails(None, Nil, global = true, params = Nil) toXML
  }

  // Return all validations as XML for the given control
  //@XPathFunction
  def readValidationsAsXML(controlName: String): Array[NodeInfo] =
    FormBuilder.readValidationsAsXML(controlName)(FormBuilderDocContext()).toArray

  //@XPathFunction
  def getControlLhhOrEmpty(controlName: String, lhh: String): String =
    FormBuilder.getControlResourceOrEmpty(controlName, lhh)(FormBuilderDocContext())

  //@XPathFunction
  def getControlLhhValuesForAllLangs(controlName: String, lhh: String): Iterable[NodeInfo] = {

    val langs = allLangs(resourcesRoot)

    val valuesForExistingLangs = for {
      (lang, nodeInfos) <- FormBuilder.getControlResourcesWithLang(controlName, lhh, langs)(FormBuilderDocContext())
      nodeInfo <- nodeInfos.headOption
    } yield lang -> nodeInfo.getStringValue

    val existingLangs = valuesForExistingLangs.map(_._1).toSet

    val valuesForMissingLangs = langs.filterNot(existingLangs).map(lang => lang -> "")

    for {
      (lang, value) <- valuesForExistingLangs ++ valuesForMissingLangs
    } yield NodeConversions.elemToNodeInfo(<value lang={ lang }>{ value }</value>)
  }

  //@XPathFunction
  def getControlLhhtParams(controlName: String, lhh: String): Iterable[NodeInfo] =
    lhhatChildrenParams(FormBuilder.getControlLhhat(controlName, lhh)(FormBuilderDocContext()))

  //@XPathFunction
  def isControlLhhatHtmlMediatype(controlName: String, lhha: String): Boolean =
    FormBuilder.isControlLhhatHtmlMediatype(controlName, lhha)(FormBuilderDocContext())

  //@XPathFunction
  def controlLhhatAutomatic(controlName: String, lhha: String): String =
    FormBuilder.isControlLhhatAutomatic(controlName, lhha)(FormBuilderDocContext()) match {
      case Some(value) => value.toString
      case None        => "default"
    }

  //@XPathFunction
  def findNextControlId(controlName: String, leftOrRight: String): Option[String] = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    FormRunner.findControlByName(controlName) flatMap { control =>

      // Make sure we don't go outside the body when looking for cells
      // https://github.com/orbeon/orbeon-forms/issues/5073
      val firstCellWithChild =
        (control parent CellTest)
          .headOption
          .flatMap(findCellsByDirection(_, None, Direction.withName(leftOrRight), allowEmptyCell = false).headOption)

      firstCellWithChild flatMap (_ child * map (_.id) headOption)
    }
  }

  //@XPathFunction
  def selectNextOrPreviousCell(
    currentCellElem: NodeInfo,
    startCellElem  : NodeInfo,
    direction      : String,
    allowEmptyCell : Boolean
  ): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    findCellsByDirection(
      currentCellElem,
      Option(startCellElem),
      Direction.withName(direction),
      allowEmptyCell
    ).headOption.foreach { td =>
      selectCell(td)
    }
  }

  //@XPathFunction
  def formInstanceRoot: NodeInfo =
    FormBuilderDocContext().dataRootElem

  // Find data holders (there can be more than one with repeats)
  //@XPathFunction
  def findDataHolders(controlName: String): List[NodeInfo] =
    FormRunner.findDataHolders(controlName)(FormBuilderDocContext())

  //@XPathFunction
  def possibleAppearancesByControlNameAsXML(
    controlName       : String,
    isInitialLoad     : Boolean,
    controlElemAtts   : NodeInfo,
    newDatatypeOrEmpty: String,
    desiredAppearance : String // relevant only if `isInitialLoad == false`
  ): Array[NodeInfo] =
    FormBuilder.possibleAppearancesByControlNameAsXML(
      controlName,
      isInitialLoad,
      controlElemAtts,
      newDatatypeOrEmpty,
      desiredAppearance
    )(FormBuilderDocContext()).to(Array)

  // Used by `dialog-form-settings.xbl`
  //@XPathFunction
  def directNameFromBinding(
    bindingElem: NodeInfo
  ): QNameValue = {

    import org.orbeon.scaxon.SimplePath.*

    val selectors =
      CSSSelectorParser.parseSelectors(bindingElem.attValue(XFormsNames.ELEMENT_QNAME))

    val bindingNs = NamespaceMapping(bindingElem.namespaceMappings.toMap)

    val directNameOpt =
      selectors
        .collectFirst(BindingDescriptor.directBindingPF(bindingNs, None))
        .flatMap(_.elementName)

    val updatedDirectNameOpt =
      for {
        directName <- directNameOpt
        uri        =  directName.namespace.uri
        newPrefix  <- bindingNs.mapping collectFirst { case (p, `uri`) => p }
      } yield
        new QNameValue(newPrefix, uri, directName.localName)

    updatedDirectNameOpt.orNull
  }

  //@XPathFunction
  def isValidListOfMediatypeRanges(s: String): Boolean = {

    val mediatypeRanges =
      s.splitTo[List](" ,") flatMap { token =>
        token.trimAllToOpt
      } map { trimmed =>
          MediatypeRange.unapply(trimmed).isDefined
      }

    mediatypeRanges forall identity
  }

  //@XPathFunction
  def findSchemaOrEmpty(inDoc: NodeInfo) =
    SchemaOps.findSchema(inDoc).orNull

  //@XPathFunction
  def findSchemaPrefixOrEmpty(inDoc: NodeInfo) =
    SchemaOps.findSchemaPrefix(inDoc).orNull

  private val SchemaIncludeElementNames: Set[String] = Set("import", "include", "redefine")

  //@XPathFunction
  def parseUploadedSchema(uriOrBlank: String): NodeInfo =
    uriOrBlank.trimAllToOpt match {
      case Some(uri) if XFormsUploadControl.isUploadedFileURL(uri) =>
        try {
          val cleanUri = URI.create(PathUtils.removeQueryString(uri))
          IOUtils.useAndClose(XFormsCrossPlatformSupport.openUrlStream(cleanUri)) { is =>
            parseSchemaFromInputStream(is, cleanUri.toString)
          }
        } catch {
          case NonFatal(_) =>
            elemToNodeInfo(<parsed-schema valid="false" error-type="malformed-xml" error-message="" has-includes="false"/>)
        }
      case _ =>
        elemToNodeInfo(<parsed-schema valid="false" error-type="malformed-xml" error-message="" has-includes="false"/>)
    }

  def parseSchemaFromInputStream(is: InputStream, systemId: String): NodeInfo = {
    val parsedDocOpt =
      try {
        Some(
          XFormsCrossPlatformSupport.readOrbeonDom(
            inputStream    = is,
            systemId       = systemId,
            handleXInclude = false,
            handleLexical  = false
          )
        )
      } catch {
        case NonFatal(_) => None
      }

    parsedDocOpt match {
      case None =>
        elemToNodeInfo(<parsed-schema valid="false" error-type="malformed-xml" error-message="" has-includes="false"/>)

      case Some(doc) =>
        val rootElem = doc.getRootElement
        if ((rootElem eq null) || rootElem.getQName != XMLConstants.XML_SCHEMA_QNAME) {
          elemToNodeInfo(<parsed-schema valid="false" error-type="not-a-schema" error-message="" has-includes="false"/>)
        } else {
          val includeElems =
            rootElem.elements.filter { e =>
              e.getNamespaceURI == XMLConstants.XSD_URI && SchemaIncludeElementNames(e.getName)
            }
          val hasIncludes = includeElems.nonEmpty
          includeElems.foreach(rootElem.remove)

          // Verify with Orbeon's MSV XML Schema validator that the sanitized schema compiles cleanly
          val schemaCompileErrorOpt =
            try {
              val dummyModel = org.orbeon.dom.Element(org.orbeon.dom.QName("model", XFormsNames.XFORMS_NAMESPACE))
              dummyModel.add(rootElem.createCopy)
              val validator = new XFormsModelSchemaValidator(dummyModel, null)
              validator.loadSchemas(null)
              if (validator.hasSchema) None else Some("")
            } catch {
              case NonFatal(t) =>
                Some(Option(t.getMessage).flatMap(_.trimAllToOpt).getOrElse(""))
            }

          schemaCompileErrorOpt match {
            case Some(errMsg) =>
              elemToNodeInfo(
                <parsed-schema
                  valid="false"
                  error-type="invalid-schema"
                  error-message={errMsg}
                  has-includes="false"/>
              )
            case None =>
              val wrapperElem = org.orbeon.dom.Element("parsed-schema")
              wrapperElem.addAttribute("valid", "true")
              wrapperElem.addAttribute("error-type", "")
              wrapperElem.addAttribute("error-message", "")
              wrapperElem.addAttribute("has-includes", hasIncludes.toString)
              wrapperElem.add(rootElem.createCopy)
              val wrapperDoc = org.orbeon.dom.Document(wrapperElem)
              new DocumentWrapper(wrapperDoc, null, org.orbeon.oxf.util.XPath.GlobalConfiguration).rootElement
          }
        }
    }
  }

  //@XPathFunction
  def schemaInfoAsXml(formDefinitionRootElem: NodeInfo, schemaElemOrNull: NodeInfo): NodeInfo = {
    val schemaOpt        = Option(schemaElemOrNull)
    val targetNsOpt      = schemaOpt.flatMap(SchemaOps.findSchemaNamespaceForSchema)
    val prefixOpt        = schemaOpt.flatMap(SchemaOps.findSchemaPrefixForSchema)
    val simpleTypes      = schemaOpt.toList.flatMap(SchemaOps.findSimpleTypes)
    val allUsages        = SchemaOps.findControlSchemaTypeUsages(formDefinitionRootElem)
    val orphanedUsages   = SchemaOps.findDanglingSchemaTypeUsages(formDefinitionRootElem, schemaOpt)
    val targetNsOrEmpty  = targetNsOpt.getOrElse("")
    val orphanedControls = orphanedUsages.map(_.controlName).distinct

    elemToNodeInfo(
      <schema-info
        has-schema={schemaOpt.isDefined.toString}
        target-namespace={targetNsOrEmpty}
        prefix={prefixOpt.getOrElse("")}
        simple-types-count={simpleTypes.size.toString}
        orphaned-controls-count={orphanedControls.size.toString}
        orphaned-summary={orphanedUsages.map(u => s"${u.controlName} (${u.rawType})").mkString(", ")}>
        <simple-types>
          {
            simpleTypes.map { st =>
              val usedByControls =
                allUsages.filter { u =>
                  u.resolvedOpt match {
                    case Some(q) =>
                      q.namespace.uri == targetNsOrEmpty && q.localName == st.localName
                    case None =>
                      val (p, l) = SaxonUtils.parseQName(u.rawType)
                      p.nonEmpty && prefixOpt.contains(p) && l == st.localName
                  }
                }.map(_.controlName).distinct

              <simple-type
                name={st.localName}
                qualified-name={st.qualifiedName}
                restriction={st.restrictionSummary}
                used-count={usedByControls.size.toString}
                used-by={usedByControls.mkString(", ")}/>
            }
          }
        </simple-types>
        <orphaned-usages>
          {
            orphanedUsages.map { u =>
              <usage control-name={u.controlName} schema-type={u.rawType}/>
            }
          }
        </orphaned-usages>
      </schema-info>
    )
  }

  //@XPathFunction
  def schemaToDownloadUri(schemaElemOrNull: NodeInfo): String =
    Option(schemaElemOrNull) match {
      case None =>
        ""
      case Some(schemaNode) =>
        val domDoc      = TransformerUtils.tinyTreeToOrbeonDom(schemaNode)
        val rootElem    = domDoc.getRootElement
        // Remove inherited Form Builder / XHTML wrapper namespaces that are not used inside `<xs:schema>`
        val usedPrefixes = {
          def collectFromElem(el: org.orbeon.dom.Element): Set[String] = {
            val ownPrefix = Option(el.getNamespacePrefix).filter(_.nonEmpty).toSet
            val attPrefixes =
              el.attributes.flatMap { att =>
                val attPrefix = Option(att.getNamespacePrefix).filter(_.nonEmpty).toList
                val valPrefix = {
                  val v = att.getValue
                  val colonIdx = v.indexOf(':')
                  if (colonIdx > 0 && ! v.contains("://")) List(v.substring(0, colonIdx)) else Nil
                }
                attPrefix ++ valPrefix
              }.toSet
            ownPrefix ++ attPrefixes ++ el.elements.flatMap(collectFromElem)
          }
          val targetNsPrefixes =
            Option(rootElem.attributeValue("targetNamespace"))
              .toSet
              .flatMap((tns: String) => rootElem.declaredNamespacesIterator.filter(_.uri == tns).map(_.prefix))
          collectFromElem(rootElem) ++ targetNsPrefixes + "xs" + "xsd"
        }
        rootElem.declaredNamespacesIterator.toList.foreach { ns =>
          if (ns.prefix.nonEmpty && ! usedPrefixes(ns.prefix))
            rootElem.remove(ns)
        }
        val xmlBytes = domDoc.serializeToString(org.orbeon.dom.io.XMLWriter.PrettyFormat).getBytes(StandardCharsets.UTF_8)
        val base64   = Base64.getEncoder.encodeToString(xmlBytes)
        s"data:application/xml;charset=utf-8;base64,$base64"
    }

  //@XPathFunction
  def resetOrphanedSchemaTypes(schemaElemOrNull: NodeInfo): Int = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    resetOrphanedSchemaTypesInDoc(Option(schemaElemOrNull))
  }

  def resetOrphanedSchemaTypesInDoc(schemaOpt: Option[NodeInfo])(implicit ctx: FormBuilderDocContext): Int = {
    val orphanedControlNames =
      SchemaOps.findDanglingSchemaTypeUsages(ctx.formDefinitionRootElem, schemaOpt)
        .map(_.controlName)
        .distinct

    orphanedControlNames.foreach { controlName =>
      val existingDtOpt = Try(FormBuilder.DatatypeValidation.fromForm(controlName)).toOption
      val updatedDatatype =
        FormBuilder.DatatypeValidation.datatypeQNameFromStrings(
          controlName    = controlName,
          builtinTypeOpt = Some("string" -> false),
          schemaTypeOpt  = None
        )
      val newDt =
        existingDtOpt
          .map(_.copy(datatype = updatedDatatype))
          .getOrElse(FormBuilder.DatatypeValidation(None, updatedDatatype, None))

      Try(newDt.renameControlIfNeeded(controlName, newAppearanceOpt = None))
      FormBuilder.writeValidations(controlName, MipName.Type, List(newDt))
    }

    orphanedControlNames.size
  }

  //@XPathFunction
  def countSections        (inDoc: NodeInfo): Int = FormRunner.getAllControlsWithIds(new InDocFormRunnerDocContext(inDoc)) count FormRunner.IsSection
  def countAllGrids        (inDoc: NodeInfo): Int = FormRunner.getFormRunnerBodyElem(inDoc) descendant *                   count FormRunner.IsGrid
  def countRepeats         (inDoc: NodeInfo): Int = FormRunner.getAllControlsWithIds(new InDocFormRunnerDocContext(inDoc)) count FormRunner.isRepeat
  def countSectionTemplates(inDoc: NodeInfo): Int = FormRunner.getFormRunnerBodyElem(inDoc) descendant *                   count FormRunner.isSectionTemplateContent

  def countGrids           (inDoc: NodeInfo): Int = countAllGrids(inDoc) - countRepeats(inDoc)
  def countAllNonContainers(inDoc: NodeInfo): Int = FormRunner.getAllControlsWithIdsExcludeContainers(new InDocFormRunnerDocContext(inDoc)).size
  def countAllContainers   (inDoc: NodeInfo): Int = getAllContainerControls(inDoc).size
  def countAllControls     (inDoc: NodeInfo): Int = countAllContainers(inDoc) + countAllNonContainers(inDoc) + countSectionTemplates(inDoc)

  //@XPathFunction
  def countImpactedActions(inDoc: NodeInfo, serviceName: String): Int = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext(inDoc)

    val newServiceCalls =
      findNewActions(Some(ctx.modelElem)) descendant FRServiceCallTest filter (_.attValue("service") == serviceName)

    val legacyServiceCalls =
      findLegacyActions(Some(ctx.modelElem)) descendant XFSendTest filter (_.attValue("submission") == s"$serviceName-submission")

    legacyServiceCalls.size + newServiceCalls.size
  }

  // Find the control's bound item if any (resolved from the top-level form model `fr-form-model`)
  //@XPathFunction
  def findControlBoundNodeByEffectiveId(controlEffectiveId: String): Option[NodeInfo] = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    findConcreteControlByEffectiveId(controlEffectiveId)
      .collect { case c: XFormsSingleNodeControl => c }
      .flatMap(_.boundNodeOpt)
  }

  //@XPathFunction
  def currentLang: String =
    FormBuilder.currentLang(FormBuilderDocContext())

  //@XPathFunction
  def currentResources: NodeInfo =
    FormBuilderDocContext().formBuilderModel.get.unsafeGetVariableAsNodeInfo("current-resources")

  //@XPathFunction
  def getAllControlsWithIds: Iterable[NodeInfo] =
    FormRunner.getAllControlsWithIdsExcludeContainers(FormBuilderDocContext())

  //@XPathFunction
  def getControlsLabelValueItemset(): Iterable[NodeInfo] = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    val someResourcesMap =
      Some(FormBuilder.currentResources.child(*).map(r => r.localname -> r).toMap) // accelerate resources lookups

    FormRunner.getAllControlsWithIdsExcludeContainers.map { controlElem =>
      val controlId       = controlElem.id
      val controlName     = FormRunner.controlNameFromId(controlId)
      val controlLabel    =
        FormBuilder.getControlResourceOrEmpty(
          controlName,
          "label",
          removeHtmlTags  = true,
          resourcesMapOpt = someResourcesMap
        )
      val ancestorRepeats =
        FormRunner.findAncestorRepeatNames(controlElem, includeSelf = false).reverse.mkString(" ")
      val isAttachment =
        (controlElem.attClasses ++ controlElem.attValueOpt(org.orbeon.oxf.fb.XMLNames.FBClass).toList.flatMap(_.splitTo[Set]()))
          .contains(FormRunner.AttachmentClassName) ||
          controlElem.resolveQName(controlElem.name) == XFormsNames.XFORMS_UPLOAD_QNAME
      <item
        label={s"$controlLabel ($controlName)"}
        value={controlName}
        local-name={controlElem.localname}
        is-attachment={isAttachment.toString}
        ancestor-repeats={ancestorRepeats}/>
    }.map(elemToNodeInfo)
  }

  //@XPathFunction
  def getSectionTemplateControlsLabelValueItemset(): Iterable[NodeInfo] = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    val currentLang      = FormBuilder.currentLang
    val someResourcesMap =
      Some(FormBuilder.currentResources.child(*).map(r => r.localname -> r).toMap)

    for {
      sectionElem   <- FormRunner.findSectionsWithTemplates
      sectionName   <- FormRunner.getControlNameOpt(sectionElem).toList
      componentElem <- FormRunner.findComponentElemForSection(sectionElem).toList
      bindingElem   <- FormRunner.findXblBinding(ctx.bodyElem, componentElem.uriQualifiedName).toList
      sectionLabel   = FormBuilder.getControlResourceOrEmpty(
                         sectionName,
                         "label",
                         removeHtmlTags  = true,
                         resourcesMapOpt = someResourcesMap
                       )
      tmplResources  = FormRunner.findXblInstance(bindingElem, fr.Names.FormResources)
                         .flatMap { inst =>
                           val allLangRes = inst / * / *
                           allLangRes.find(_.attValueOpt(XMLConstants.XML_LANG_QNAME).contains(currentLang))
                             .orElse(allLangRes.headOption)
                         }
                         .map(r => (r / *).map(h => h.localname -> h).toMap)
                         .getOrElse(Map.empty)
      controlElem   <- (bindingElem / org.orbeon.oxf.fr.XMLNames.XBLTemplateTest descendant *)
                         .filter(e => FormRunner.IsControl(e) && ! FormRunner.IsContainer(e) && e.hasId)
      controlName    = FormRunner.controlNameFromId(controlElem.id)
    } yield {
      val controlLabel =
        tmplResources.get(controlName)
          .flatMap(_.child("label").headOption)
          .map { e =>
            if (e.attValueOpt("mediatype").contains("text/html"))
              FormRunner.removeHtmlTags(e.stringValue)
            else
              e.stringValue
          }
          .getOrElse("")
      val sectionPrefix = if (sectionLabel.nonEmpty) s"$sectionLabel / " else ""
      elemToNodeInfo(
        <item
          label={s"$sectionPrefix$controlLabel ($sectionName / $controlName)"}
          value={s"$sectionName/$controlName"}
          section-name={sectionName}
          control-name={controlName}
          local-name={controlElem.localname}/>
      )
    }
  }

  //@XPathFunction
  def getRepeatsLabelValueItemset(): Iterable[NodeInfo] = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    val someResourcesMap =
      Some(FormBuilder.currentResources.child(*).map(r => r.localname -> r).toMap)

    FormRunner.getAllContainersWithIds
      .filter(FormRunner.isRepeat)
      .flatMap { repeatElem =>
        FormRunner.getControlNameOpt(repeatElem).map { repeatName =>
          val repeatLabel =
            FormBuilder.getControlResourceOrEmpty(
              repeatName,
              "label",
              removeHtmlTags  = true,
              resourcesMapOpt = someResourcesMap
            )
          val label = if (repeatLabel.nonEmpty) s"$repeatLabel ($repeatName)" else repeatName
          val ancestorRepeats =
            FormRunner.findAncestorRepeatNames(repeatElem, includeSelf = false).reverse.mkString(" ")
          <item
            label={label}
            value={repeatName}
            ancestor-repeats={ancestorRepeats}/>
        }
      }.map(elemToNodeInfo)
  }

  //@XPathFunction
  def getControlItemsGroupedByValue(controlName: String): Iterable[NodeInfo] = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    import ctx.bindingIndex
    FormBuilder.getControlItemsGroupedByValue(controlName)
  }

  //@XPathFunction
  def resourcesRoot: NodeInfo =
    FormBuilder.resourcesRoot(FormBuilderDocContext())

  //@XPathFunction
  def iterateSelfAndDescendantBindsResourceHolders(
    rootBind          : NodeInfo,
    lang              : String,
    resourcesRootElem : NodeInfo
  ): SequenceIterator =
    FormBuilder.iterateSelfAndDescendantBindsResourceHolders(rootBind, lang, resourcesRootElem).toList // https://github.com/orbeon/orbeon-forms/issues/6016

   // Return all classes that need to be added to an editable grid
  // TODO: Consider whether the client can test for grid deletion directly so we don't have to place CSS classes.
  //@XPathFunction
  def gridCanDoClasses(gridId: String): List[String] = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    val container = containerById(gridId)

    val directionClasses =
      ContainerDirectionCheck collect { case (direction, check) if check(container) => "fb-can-move-" + direction.entryName }

    "fr-editable"                                          ::
      directionClasses                                     :::
      (canDeleteContainer(container) list "fb-can-delete") :::
      (canDeleteRow      (container) list "fb-can-delete-row")
  }

  // Return all classes that need to be added to an editable section
  //@XPathFunction
  def sectionCanDoClasses(container: NodeInfo): Iterable[String] = {

    val directionClasses =
      ContainerDirectionCheck collect { case (direction, check) if check(container) => "fb-can-move-" + direction.entryName }

    val deleteClasses =
      canDeleteContainer(container) list "fb-can-delete"

    "fr-section-container" :: deleteClasses ::: directionClasses
  }

  //@XPathFunction
  def hasEditor(controlElement: NodeInfo, editor: String): Boolean =
    (controlElement ne null) && {
      implicit val index: BindingIndex[BindingDescriptor] = FormBuilderDocContext().bindingIndex
      FormBuilder.hasEditor(controlElement, editor)
    }

  //@XPathExpression
  def alwaysShowRoles: List[String] =
    Property.propertyAsString("oxf.fb.permissions.role.always-show", inScopeContainingDocument.staticState.propertyProfileOpt) match {
      case Some(rolesJson) =>
        parser.parse(rolesJson).flatMap(_.as[List[String]]).getOrElse(throw new IllegalArgumentException(rolesJson))
      case None =>
        Nil
    }

  //@XPathFunction
  def alwaysShowRolesJson: String =
    Property.propertyAsString("oxf.fb.permissions.role.always-show", inScopeContainingDocument.staticState.propertyProfileOpt)
      .getOrElse("")

  //@XPathFunction
  def propertyProfiles: List[String] =
    CoreCrossPlatformSupport.properties.allProfiles.toList.sorted

  //@XPathFunction
  def normalizePermissionsHandleList(permissionsElOrNull: NodeInfo): NodeInfo =
    PermissionsXML.serialize(PermissionsXML.parse(Option(permissionsElOrNull)), normalized = true)
      .map(NodeConversions.elemToNodeInfo).orNull

  //@XPathFunction
  def convertPermissionsFromUiToFormDefinitionFormat(permissionsEl: NodeInfo): NodeInfo =
    PermissionsEditorUI.uiXmlToFormDefinitionXml(permissionsEl)

  //@XPathFunction
  def buildFormBuilderControlEffectiveIdOrEmpty(staticId: String): String =
    FormBuilder.buildFormBuilderControlEffectiveId(staticId)(FormBuilderDocContext()).getOrElse(staticId)

  //@XPathFunction
  def buildFormBuilderControlNamespacedIdOrEmpty(staticId: String): String =
    FormBuilder.buildFormBuilderControlNamespacedIdOrEmpty(staticId)(FormBuilderDocContext())

  //@XPathFunction
  def findControlByNameOrEmpty(controlName: String): NodeInfo =
    FormRunner.findControlByNameOrEmpty(controlName)(FormBuilderDocContext())

  //@XPathFunction
  def findBindByNameOrEmpty(name: String): NodeInfo =
    FormRunner.findBindByName(name)(FormBuilderDocContext()).orNull

  //@XPathFunction
  def findNewControlBinding(
    controlName        : String,
    controlElemAtts    : NodeInfo,
    builtinTypeOrBlank : String,
    builtinTypeRequired: Boolean,
    schemaTypeOrBlank  : String,
    appearanceOpt      : Option[String]
  ): Option[NodeInfo] = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    import ctx.bindingIndex

    val atts = BindingDescriptor.getAtts(controlElemAtts)

    val newDatatype =
      DatatypeValidation.datatypeQNameFromStrings(
        controlName    = controlName,
        builtinTypeOpt = builtinTypeOrBlank.trimAllToOpt.map(_ -> builtinTypeRequired),
        schemaTypeOpt  = schemaTypeOrBlank.trimAllToOpt
      ).fold(_._1, identity)

    val searchAtts = updateAttAppearance(atts, appearanceOpt)

    val (virtualName, _) =
      findVirtualNameAndAppearance(
        searchElemName = controlElemAtts.uriQualifiedName,
        searchDatatype = newDatatype,
        searchAtts     = searchAtts
      )

    for {
      descriptor <-
        findMostSpecificBindingUseEqualOrToken(
          searchElemName = virtualName,
          datatypeMatch  = DatatypeMatch.makeExcludeStringMatch(newDatatype),
          searchAtts     = searchAtts
        )
      binding    <- descriptor.binding
    } yield
      binding
  }

  //@XPathFunction
  def updateControlElemAtts(
    controlName            : String,
    controlElemAtts        : NodeInfo,
    previousDatatypeOrEmpty: String,
    newDatatypeOrEmpty     : String,
    appearanceOrEmpty      : String
  ): NodeInfo =
    FormBuilder.updatedControlElemAtts(
      controlName             = controlName,
      controlElemAtts         = controlElemAtts,
      previousDatatypeOrEmpty = previousDatatypeOrEmpty,
      newDatatypeOrEmpty      = newDatatypeOrEmpty,
      appearanceOrEmpty       = appearanceOrEmpty
    )(FormBuilderDocContext())

  //@XPathFunction
  def saveControlElemAtts(
    controlName         : String,
    controlElemAtts     : NodeInfo,
    keepCurrentAtts     : Boolean,
    newAppearanceOrEmpty: String,
    newDatatypeOrEmpty  : String
  ): Unit =
    FormBuilder.saveControlElemAtts(
      controlName          = controlName,
      controlElemAtts      = controlElemAtts,
      keepCurrentAtts      = keepCurrentAtts,
      newAppearanceOrEmpty = newAppearanceOrEmpty,
      newDatatypeOrEmpty   = newDatatypeOrEmpty
    )(FormBuilderDocContext())

  private def renamingDetailsToXPath(renamingDetails: Option[Seq[(String, String, Boolean)]]): SequenceIterator =
    renamingDetails.toList.flatten map {
      case (oldId, newId, isAutomaticId) =>
        ArrayFunctions.createValue(
          Vector(
            SaxonUtils.fixStringValue(oldId),
            SaxonUtils.fixStringValue(newId),
            isAutomaticId
          )
        )
    }

  // See also `buildPDFFieldNameFromHTML`.
  //@XPathFunction
  def findPdfFieldName(controlName: String, currentControlName: String): Option[String] = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    FormRunner.findControlByName(controlName) map { controlElem =>

      val containerNames =
        FormRunner.findContainerNamesForModel(
          controlElem,
          includeSelf              = false,
          includeIterationElements = false,
          includeNonRepeatedGrids  = false // https://github.com/orbeon/orbeon-forms/issues/4099
        )

      val suffix =
        XFormsId.getEffectiveIdSuffix(buildControlEffectiveId(controlElem)).trimAllToOpt.toList

      containerNames ++: (currentControlName :: suffix) mkString FormRunner.PdfFieldSeparator
    }
  }

  //@XPathFunction
  def getExcelRangeName(currentControlName: String): String = {
    import org.orbeon.oxf.fr.importexport.ImportExportSupport
    ImportExportSupport.controlNameToNamedRangeName(currentControlName)(ImportExportSupport.DefaultExcelNameManglingConfig)
  }

  //@XPathFunction
  def namesToRenameForMergingSectionTemplate(
    containerId : String,
    prefix      : String,
    suffix      : String
  ): SequenceIterator = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    renamingDetailsToXPath(ToolboxOps.namesToRenameForMergingSectionTemplate(containerId, prefix, suffix))
  }

  //@XPathFunction
  def namesToRenameForClipboard(
    prefix      : String,
    suffix      : String
  ): SequenceIterator = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    renamingDetailsToXPath(ToolboxOps.namesToRenameForClipboard(prefix, suffix))
  }

  //@XPathFunction
  def containerMerge(
    containerId : String,
    prefix      : String,
    suffix      : String
  ): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    implicit val formRunnerParams: FormRunnerParams = FormRunnerParams()
    ToolboxOps.containerMerge(containerId, prefix, suffix) foreach Undo.pushUserUndoAction
  }

  //@XPathFunction
  def pasteSectionGridFromClipboard(
    prefix      : String,
    suffix      : String
  ): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    implicit val formRunnerParams: FormRunnerParams = FormRunnerParams()
    pasteSectionGridFromClipboardImpl(prefix, suffix)
  }

  def pasteSectionGridFromClipboardImpl(
    prefix          : String,
    suffix          : String)(implicit
    ctx             : FormBuilderDocContext,
    formRunnerParams: FormRunnerParams
  ): Unit =
    ToolboxOps.readXcvFromClipboardAndClone flatMap
      (ToolboxOps.pasteSectionGridFromXcv(_, prefix, suffix, None, Set.empty, copyAttachments = true)) foreach
      Undo.pushUserUndoAction

  //@XPathFunction
  def saveControlToUndoStack(oldName: String, newName: String): Unit = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    for {
      control <- FormRunner.findControlByName(oldName)
      xcv     <- ToolboxOps.controlOrContainerElemToXcv(control)
    } locally {
      val cellVerticalAlignOpt =
        if (FormRunner.IsContainer(control)) None
        else control.parentOption.flatMap(FormBuilder.cellVerticalAlign)
      val cellHorizontalAlignOpt =
        if (FormRunner.IsContainer(control)) None
        else control.parentOption.flatMap(FormBuilder.cellHorizontalAlign)
      Undo.pushUserUndoAction(ControlSettings(oldName, newName, xcv, cellVerticalAlignOpt, cellHorizontalAlignOpt))
    }
  }

  //@XPathFunction
  def getItemsetAsTsv(items: Array[NodeInfo], lang: String): String = {

    def escapeTsvCell(s: String): String =
      if (s.contains('"') || s.contains('\t') || s.contains('\n') || s.contains('\r')) {
        "\"" + s.replace("\"", "\"\"") + "\""
      } else {
        s
      }

    items.map { itemElem =>
      val label = itemElem.child("label").find(_.attValue("lang") == lang).map(_.stringValue).getOrElse("")
      if (itemElem.attValue("group") == "true") {
        s"${escapeTsvCell(label)}\t\t"
      } else {
        val value = itemElem.elemValue("value")
        val hint  = itemElem.child("hint").find(_.attValue("lang") == lang).map(_.stringValue).getOrElse("")
        s"${escapeTsvCell(label)}\t${escapeTsvCell(value)}\t${escapeTsvCell(hint)}"
      }
    }.mkString("\r\n")
  }

  //@XPathFunction
  def undoAction(): Unit =
    undoActionImpl()(FormBuilderDocContext(), FormRunnerParams())

  def undoActionImpl()(implicit ctx: FormBuilderDocContext, formRunnerParams: FormRunnerParams): Unit =
    for {
      undoAction <- Undo.popUndoAction()
      redoAction <- processUndoRedoAction(undoAction)
    } locally {
      Undo.pushAction(UndoOrRedo.Redo, redoAction, undoAction.name)
    }

  def undoActionWith(undoAction: UndoAction)(implicit ctx: FormBuilderDocContext, formRunnerParams: FormRunnerParams): Unit =
    processUndoRedoAction(undoAction)

  //@XPathFunction
  def redoAction(): Unit =
    redoActionImpl()(FormBuilderDocContext(), FormRunnerParams())

  def redoActionImpl()(implicit ctx: FormBuilderDocContext, formRunnerParams: FormRunnerParams): Unit =
    for {
      redoAction <- Undo.popRedoAction()
      undoAction <- processUndoRedoAction(redoAction)
    } locally {
      Undo.pushAction(UndoOrRedo.Undo, undoAction, undoAction.name)
    }

  //@XPathFunction
  def migrateGridColumns(gridElem: NodeInfo, from: Int, to: Int): Unit =
    FormBuilder.migrateGridColumns(gridElem, from, to) // foreach Undo.pushUserUndoAction

  //@XPathFunction
  def canMigrateGridColumns(gridElem: NodeInfo, from: Int, to: Int): Boolean =
    FormBuilder.findGridColumnMigrationType(gridElem, from, to).isDefined

  //@XPathFunction
  def hasUnresolvedVariableReferences(
    elemOrAtt   : NodeInfo,
    avt         : Boolean,
    originalName: String,
    newName     : String
  ): Boolean =
    if (elemOrAtt.stringValue.trimAllToOpt.nonEmpty)
      Try {
        implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
        FormRunnerRename.findUnresolvedVariableReferences(
          elemOrAtt      = elemOrAtt,
          avt            = avt,
          validBindNames = (
            FormBuilder.iterateNamesInUseCtx
              .filterNot(_ == originalName)
              .concat(
                Iterator(
                  newName,
                  "form-resources", // Issue #5909
                  "fr-mode"         // Issue #6220
                )
              )
              .concat(              // Issue #6145
                ctx.modelElem / XFORMS_VAR_QNAME attValue "name"
              )
          ).toSet
        )
      } match {
        case Success(it) if it.nonEmpty => true
        case Success(_)                 => false
        case Failure(_)                 => false // The user expression can be incorrect in the UI. We ignore it
                                                 // here and UI validation should inform the user.
      }
    else
      false

  //@XPathFunction
  def hasCircularDependency(
    elemOrAtt   : NodeInfo,
    mipName     : String,
    originalName: String,
    newName     : String
  ): Boolean =
    if (elemOrAtt.stringValue.trimAllToOpt.nonEmpty)
      Try {
        implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
        FormDefinitionValidator.hasCircularDependencyForControl(
          formDefinitionRootElem = ctx.formDefinitionRootElem,
          controlName            = newName.trimAllToOpt.getOrElse(originalName),
          mipName                = mipName,
          expressionOpt          = elemOrAtt.stringValue.trimAllToOpt,
          originalControlNameOpt = originalName.trimAllToOpt
        )
      }.getOrElse(false)
    else
      false

  //@XPathFunction
  def validateForm(
    formDefinitionRootElem               : NodeInfo,
    publishedFormDefinitionRootElemOrNull: NodeInfo,
    resourcesElemOrNull                  : NodeInfo
  ): NodeInfo = {
    val publishedOpt = Option(publishedFormDefinitionRootElemOrNull)
    val currentToolboxOpt =
      if (publishedOpt.isDefined && formDefinitionRootElem != null) {
        val usedTemplates = FormBuilderPublishComparison.findUsedSectionTemplateQNames(formDefinitionRootElem)
        val inlineBindings =
          FormBuilderPublishComparison.indexSectionTemplateBindings(
            formDefinitionRootElem.rootElement / fr.XMLNames.XHHeadTest / fr.XMLNames.XBLXBLTest
          )
        if ((usedTemplates -- inlineBindings.keySet).nonEmpty) {
          val (app, form) = extractEditedAppForm(formDefinitionRootElem)
          val indentedLogger: org.orbeon.oxf.util.IndentedLogger =
            XFormsAPI.inScopeContainingDocumentOpt
              .map(_.getIndentedLogger("form-builder"))
              .getOrElse(new org.orbeon.oxf.util.IndentedLogger(FormBuilderPublishComparison.FallbackLogger))
          FormBuilderPublishComparison
            .fetchFreshToolbox(app, form, formDefinitionRootElem)(indentedLogger)
            .toOption
            .map(_.rootElement)
            .orElse {
              Try {
                val bindings = FormBuilderDocContext().componentBindings
                if (bindings.nonEmpty)
                  Some(elemToNodeInfo(<components xmlns:xbl="http://www.w3.org/ns/xbl"><xbl:xbl>{bindings}</xbl:xbl></components>))
                else
                  None
              }.toOption.flatten
            }
        } else {
          None
        }
      } else {
        None
      }

    FormDefinitionValidator.validateFormAsXml(
      formDefinitionRootElem         = formDefinitionRootElem,
      publishedFormDefinitionRootOpt = publishedOpt,
      resourcesElemOpt               = Option(resourcesElemOrNull),
      includeStructureCheck          = true,
      bindingIndexOpt                = Try(FormBuilderDocContext().bindingIndex).toOption,
      currentToolboxOpt              = currentToolboxOpt
    )
  }

  //@XPathFunction
  def validateFormStructure(
    formDefinitionRootElem: NodeInfo,
    resourcesElemOrNull   : NodeInfo
  ): NodeInfo =
    FormDefinitionValidator.validateFormStructureAsXml(
      formDefinitionRootElem = formDefinitionRootElem,
      resourcesElemOpt       = Option(resourcesElemOrNull),
      bindingIndexOpt        = Try(FormBuilderDocContext().bindingIndex).toOption
    )

  // Simple suggestion logic from a text label to a control name
  //@XPathFunction
  def controlNameSuggestionFromLabel(
    controlNameMaybeUpdated: String,
    updates                : String,
    label                  : String,
  ): String = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    val updatesSet = updates.tokenizeToSet
    val toRemove   = updatesSet.filter(_.startsWith("-")).map(_.substring(1)).headOption
    val toAdd      = updatesSet.filter(_.startsWith("+")).map(_.substring(1)).headOption

    val formControl = findControlByName(toRemove.getOrElse(controlNameMaybeUpdated))

    // TODO: Do better than ASCII letters and numbers. Other characters are allowed.
    val cleaned    = label.replaceAll("[^a-zA-Z0-9\\-_\\s]", "_")
    val suggestion = {
      val replaced = cleaned.trim.replaceAll("\\s+", "-").toLowerCase
      if (! SaxonUtils.isValidNCName(replaced))
        s"_$replaced"
      else
        replaced
    }

    // TODO:
    //  - consider using section name, vs. numeric suffix
    //      - my-section-email
    //      - email2
    //      - email-2
    //      - if section doesn't have a nice label, what about using the section label as well? what about grid label?
    //  - maybe return multiple suggestions

    val availableControlNames =
      FormBuilder.iterateNamesInUseCtx.toList

    Iterator.iterate((suggestion, None: Option[Int])) { case (base, indexOpt) =>
      val index = indexOpt.getOrElse(0) + 1
      (base, Some(index))
    }
    .collectFirst {
      case (base, None)        if ! availableControlNames.contains(base)            => base
      case (base, Some(index)) if ! availableControlNames.contains(s"$base-$index") => s"$base-$index"
    }
    .orNull
  }

  //@XPathFunction
  def renameControlReferences(
    elemsOrAtts: SequenceIterator,
    avt        : Boolean,
    oldName    : String,
    newName    : String
  ): Int = {

    val functionLibrary = inScopeContainingDocument.partAnalysis.functionLibrary

    var countOfUpdatedValues = 0

    def updateNode(newValue: String)(node: NodeInfo): Unit =
      if (XFormsAPI.setvalue(node, newValue).exists(_._2))
        countOfUpdatedValues += 1

    elemsOrAtts filter (_.getStringValue.nonAllBlank) foreach {
      case elemOrAtt: NodeInfo =>
        Try(
          FormRunnerRename.replaceVarAndFnReferences(
            xpathString      = elemOrAtt.stringValue,
            namespaceMapping = NamespaceMapping(elemOrAtt.namespaceMappings.toMap),
            functionLibrary  = functionLibrary,
            avt              = avt,
            oldName          = oldName,
            newName          = newName
          )
        ) match {
          case Success(Some(newValue)) =>
            updateNode(newValue)(elemOrAtt)
          case Success(None) | Failure(_) =>
            // The user expression can be incorrect in the UI. We ignore it here and UI validation should inform the user.
            // We could count the number of failed expressions, but it's not really useful.
        }
      case _ =>
        throw new IllegalArgumentException
    }

    countOfUpdatedValues
  }

  //@XPathFunction
  def findPdfFields(pathOrTmpFileUri: String): NodeInfo =
    FormBuilder.findPdfFields(pathOrTmpFileUri)

  //@XPathFunction
  def controlNameCompletionsJson(text: String, limit: Int, updates: String): String = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    val updatesSet = updates.tokenizeToSet
    val toRemove   = updatesSet.filter(_.startsWith("-")).map(_.substring(1)).headOption
    val toAdd      = updatesSet.filter(_.startsWith("+")).map(_.substring(1)).headOption

    val namesIt =
      text.trimAllToOpt match {
        case Some(t) =>
          FormBuilder.iterateNamesInUseCtx.filter(_.startsWith(t))
        case None =>
          FormBuilder.iterateNamesInUseCtx
      }

    Json.fromValues(
      namesIt
        .filterNot(toRemove.contains)
        .concat(toAdd)
        .to(SortedSet)
        .iterator
        .take(limit)
        .map { name =>
          Json.obj(
            "v" -> Json.fromString(name),
            "l" -> Json.fromString(
              FormBuilder.getControlResourceOrEmpty(
                if (toAdd.contains(name)) toRemove.head else name,
                "label",
                removeHtmlTags = true
              )
            )
          )
        }
        .toList
    ).noSpaces
  }

  //@XPathFunction
  def readControlRequiredMode(controlName: String): String = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    FormBuilder.RequiredValidation.fromForm(controlName).required match {
      case Left(true)  => "true"
      case Left(false) =>
        FormBuilder.DatatypeValidation.fromForm(controlName).datatype match {
          case Left((_, true)) => "true"
          case _               => "false"
        }
      case Right(_)    => "formula"
    }
  }

  //@XPathFunction
  def setControlRequired(controlName: String, required: Boolean): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    if (readControlRequiredMode(controlName) != required.toString) {
      saveControlToUndoStack(controlName, controlName)
      val existingReq = FormBuilder.RequiredValidation.fromForm(controlName)
      val updatedReq  = existingReq.copy(required = Left(required))
      FormBuilder.writeValidations(controlName, MipName.Required, List(updatedReq))
      val existingDt  = FormBuilder.DatatypeValidation.fromForm(controlName)
      existingDt.datatype match {
        case Left((qName, oldReq)) if oldReq != required =>
          val updatedDatatype =
            FormBuilder.DatatypeValidation.datatypeQNameFromStrings(
              controlName    = controlName,
              builtinTypeOpt = Some(qName.localName -> required),
              schemaTypeOpt  = None
            )
          FormBuilder.writeValidations(controlName, MipName.Type, List(existingDt.copy(datatype = updatedDatatype)))
        case _ =>
      }
    }
  }

  //@XPathFunction
  def setControlCalculatedMipFromToolbar(controlName: String, mipName: String, mipValue: String): Unit =
    if (readDenormalizedCalculatedMip(controlName, mipName) != mipValue) {
      saveControlToUndoStack(controlName, controlName)
      writeAndNormalizeCalculatedMip(controlName, mipName, mipValue)
    }

  //@XPathFunction
  def buildSummaryControlColumnsXml(): NodeInfo = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    SummaryOrderOps.buildSummaryControlColumnsXml
  }

  //@XPathFunction
  def controlSummaryPositionInfo(controlName: String): NodeInfo = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    SummaryOrderOps.controlSummaryPositionInfo(controlName)
  }

  //@XPathFunction
  def isControlSummaryShow(controlName: String): Boolean = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    FormRunner.findControlByName(controlName).exists { controlElem =>
      (controlElem / "*:index" / "*:summary-show").headOption.exists { summaryShow =>
        ! (summaryShow.attValueOpt("column").contains("false") && summaryShow.attValueOpt("search").contains("false"))
      }
    }
  }

  //@XPathFunction
  def setControlSummaryShow(controlName: String, enabled: Boolean): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    if (isControlSummaryShow(controlName) != enabled) {
      FormRunner.findControlByName(controlName).foreach { controlElem =>
        saveControlToUndoStack(controlName, controlName)
        if (enabled) {
          val indexElem =
            (controlElem / "*:index").headOption.getOrElse {
              insert(into = controlElem, origin = <fr:index xmlns:fr="http://orbeon.org/oxf/xml/form-runner"/>: NodeInfo).head
            }
          delete(indexElem / "*:summary-show")
          insert(into = indexElem, origin = <fr:summary-show xmlns:fr="http://orbeon.org/oxf/xml/form-runner"/>: NodeInfo)
          FormRunner.findBindByName(controlName).foreach { bindElem =>
            delete(bindElem /@ "*:persist")
          }
        } else {
          (controlElem / "*:index").headOption.foreach { indexElem =>
            delete(indexElem / "*:summary-show")
            if ((indexElem / *).isEmpty)
              delete(indexElem)
          }
        }
      }
    }
  }

  //@XPathFunction
  def possibleAppearancesForToolbarAsXML(controlName: String): Array[NodeInfo] = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    (
      for {
        controlElem <- FormRunner.findControlByName(controlName).toList
        _           <- FormRunner.findBindByName(controlName).toList
        dt          = FormBuilder.DatatypeValidation.fromForm(controlName)
        datatypeStr = dt.datatype.fold(_._1.localName, _.qualifiedName)
        elem        <- FormBuilder.possibleAppearancesByControlNameAsXML(
          controlName        = controlName,
          isInitialLoad      = true,
          controlElemAtts    = controlElem,
          newDatatypeOrEmpty = datatypeStr,
          desiredAppearance  = ""
        )
        if elem.localname == "description" ||
           (elem.localname == "appearance" && (elem.attValue("deprecated") != "true" || elem.attValue("current") == "true"))
      } yield elem
    ).toArray
  }

  //@XPathFunction
  def setControlAppearanceFromToolbar(controlName: String, newAppearance: String): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    if (FormRunner.findBindByName(controlName).isDefined) {
      val currentAppearances = possibleAppearancesForToolbarAsXML(controlName)
      val currentAppearance  =
        currentAppearances
          .find(e => e.localname == "appearance" && e.attValue("current") == "true")
          .orElse(currentAppearances.find(_.localname == "appearance"))
          .map(_.elemValue("value"))
          .getOrElse("")
      if (currentAppearance != newAppearance) {
        saveControlToUndoStack(controlName, controlName)
        val dt = FormBuilder.DatatypeValidation.fromForm(controlName)
        dt.renameControlIfNeeded(controlName, newAppearance.trimAllToOpt)
      }
    }
  }

  //@XPathFunction
  def findPossibleControlConversions(
    controlName       : String,
    controlElemAtts   : NodeInfo,
    newDatatypeOrEmpty: String,
    desiredAppearance : String,
    lang              : String,
    includeAllControls: Boolean
  ): Array[NodeInfo] = {

    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()

    FormBuilder.findPossibleControlConversions(
      controlName,
      controlElemAtts,
      newDatatypeOrEmpty,
      desiredAppearance,
      lang,
      includeAllControls
    ).toArray
  }

  private def processUndoRedoAction(
    undoAction      : UndoAction)(implicit
    ctx             : FormBuilderDocContext,
    formRunnerParams: FormRunnerParams
  ): Option[UndoAction] =
    undoAction match {
      case DeleteContainer(position, xcvElem) =>
        ToolboxOps.pasteSectionGridFromXcv(
          TransformerUtils.extractAsMutableDocument(xcvElem).rootElement,
          "",
          "",
          Some(position),
          Set.empty,
          copyAttachments = false
        )
      case DeleteControl(position, xcvElem, cellHorizontalAlignOpt) =>
        val insertOpt =
          ToolboxOps.pasteSingleControlFromXcv(
            TransformerUtils.extractAsMutableDocument(xcvElem).rootElement,
            Some(position),
            copyAttachments = false
          )
        insertOpt.foreach {
          case InsertControl(controlId) =>
            FormRunner.findControlByName(FormRunner.controlNameFromId(controlId))
              .flatMap(_.parentOption)
              .foreach(FormBuilder.setCellHorizontalAlign(_, cellHorizontalAlignOpt))
          case _ =>
        }
        insertOpt
      case DeleteRow(gridId, xcvElem, rowPos) =>

        val containerPosition = FormBuilder.containerPosition(gridId)

        FormBuilder.deleteContainerById(_ => true, gridId)

        ToolboxOps.pasteSectionGridFromXcv(
          TransformerUtils.extractAsMutableDocument(xcvElem).rootElement,
          "",
          "",
          Some(containerPosition),
          Set.empty,
          copyAttachments = false
        )

        Some(UndeleteRow(gridId, rowPos))
      case UndeleteRow(gridId, rowPos) =>
        FormBuilder.rowDelete(gridId, rowPos)
      case MoveRow(gridId, fromRowPos, toRowPos) =>
        FormBuilder.rowMove(gridId, toRowPos, fromRowPos)
      case InsertRow(gridId, rowPos, AboveBelow.Above) =>
        FormBuilder.rowDelete(gridId, rowPos)
      case InsertRow(gridId, rowPos, AboveBelow.Below) =>
        FormBuilder.rowDelete(gridId, rowPos + 1)
      case Rename(oldName, newName) =>
        if (FormRunner.findControlByName(newName).exists(c => FormRunner.isRepeat(c) && ! hasCustomIterationName(newName)))
          FormBuilder.renameControlIterationIfNeeded(newName, oldName, None, None)
        FormBuilder.renameControlIfNeeded(newName, oldName)
      case InsertControl(controlId) =>
        FormRunner.findControlByName(FormRunner.controlNameFromId(controlId)) map
          (_.parentUnsafe) flatMap
          (FormBuilder.deleteControlWithinCell(_))
      case InsertSection(sectionId) =>
        FormBuilder.deleteSectionByIdIfPossible(sectionId)
      case InsertGrid(gridId) =>
        FormBuilder.deleteGridByIdIfPossible(gridId)
      case MoveControl(insert, delete) =>
        for {
          newUndoDeleteAction <- processUndoRedoAction(delete)
          newUndoInsertAction <- processUndoRedoAction(insert)
        } yield
          MoveControl(newUndoDeleteAction, newUndoInsertAction)
      case MoveContainer(containerId, position) =>
        FormBuilder.moveContainerTo(FormBuilder.containerById(containerId), position)
      case InsertSectionTemplate(sectionId) =>
        FormBuilder.deleteSectionByIdIfPossible(sectionId)
      case MergeSectionTemplate(sectionId, xcvElem, prefix, suffix) =>

        val containerPosition = FormBuilder.containerPosition(sectionId)

        FormBuilder.deleteContainerById(_ => true, sectionId)

        ToolboxOps.pasteSectionGridFromXcv(
          TransformerUtils.extractAsMutableDocument(xcvElem).rootElement,
          "",
          "",
          Some(containerPosition),
          Set.empty,
          copyAttachments = false
        )

        Some(UnmergeSectionTemplate(sectionId, prefix, suffix))
      case UnmergeSectionTemplate(sectionId, prefix, suffix) =>
        ToolboxOps.containerMerge(sectionId, prefix, suffix)
      case ControlSettings(oldName, newName, xcvElem, cellVerticalAlignOpt, cellHorizontalAlignOpt) =>
        for {
          controlElem <- FormRunner.findControlByName(newName)
          newXcvElem  <- ToolboxOps.controlOrContainerElemToXcv(controlElem)
        } yield {

          val currentCellVerticalAlignOpt =
            if (FormRunner.IsContainer(controlElem)) None
            else controlElem.parentOption.flatMap(FormBuilder.cellVerticalAlign)

          val currentCellHorizontalAlignOpt =
            if (FormRunner.IsContainer(controlElem)) None
            else controlElem.parentOption.flatMap(FormBuilder.cellHorizontalAlign)

          if (FormRunner.IsContainer(controlElem)) {
            // NOTE: It is a bit costly to do this for entire sections or grids. We could do
            // better and create a smaller set of information but it would be more work.
            val containerId = controlElem.id

            val containerPosition = FormBuilder.containerPosition(containerId)

            FormBuilder.deleteContainerById(_ => true, containerId)

            ToolboxOps.pasteSectionGridFromXcv(
              TransformerUtils.extractAsMutableDocument(xcvElem).rootElement,
              "",
              "",
              Some(containerPosition),
              Set.empty,
              copyAttachments = false
            )

          } else {
            val cellElem     = controlElem.parentUnsafe
            val fallbackPos  = FormBuilder.controlPosition(controlElem)
            val deletedPos   =
              FormBuilder.deleteControlWithinCell(cellElem) match {
                case Some(DeleteControl(pos, _, _)) => pos
                case _                              => fallbackPos
              }

            ToolboxOps.pasteSingleControlFromXcv(
              TransformerUtils.extractAsMutableDocument(xcvElem).rootElement,
              Some(deletedPos),
              copyAttachments = false
            )

            FormBuilder.setCellVerticalAlign(cellElem, cellVerticalAlignOpt)
            FormBuilder.setCellHorizontalAlign(cellElem, cellHorizontalAlignOpt)
          }

          ControlSettings(newName, oldName, newXcvElem, currentCellVerticalAlignOpt, currentCellHorizontalAlignOpt)
        }
      case MoveWall(cellId, startSide, target) =>
        FormBuilder.moveWall(FormBuilderRpcApiImpl.resolveId(cellId).get, startSide, target)
      case SplitCell(cellId, direction) =>
        FormBuilder.merge(FormBuilderRpcApiImpl.resolveId(cellId).get, direction)
      case MergeCell(cellId, direction, size) =>
        FormBuilder.split(FormBuilderRpcApiImpl.resolveId(cellId).get, direction, Some(size))
      case MigrateGridColumns(gridId, from, to) =>
        FormBuilder.migrateGridColumns(FormBuilderRpcApiImpl.resolveId(gridId).get, to, from)
      case ControlLhha(controlName, lhht, values, isOptional) =>
        val langs = values.map(_._1)
        val currentMap = FormBuilder.getControlResourcesWithLang(controlName, lhht, langs).toMap
        val currentValues = langs.map { lang =>
          lang -> currentMap.get(lang).flatMap(_.headOption).map(_.getStringValue).getOrElse("")
        }
        settingControlLabelHintHelpOrText(controlName, lhht, forceOptional = isOptional) { implicit ctx =>
          FormBuilder.setControlResourcesWithLang(
            controlName  = controlName,
            resourceName = lhht,
            langValues   = values.map { case (l, v) => l -> Seq(v) }
          )
        }
        Some(ControlLhha(controlName, lhht, currentValues, isOptional))
      case action: MoveControlLabel =>
        FormBuilder.applyMoveControlLabelUndo(action)
      case action: MoveSeparateLhha =>
        FormBuilder.applyMoveSeparateLhhaUndo(action)
      case CellVerticalAlign(cellId, verticalAlignOpt) =>
        FormBuilderRpcApiImpl.resolveId(cellId).flatMap(FormBuilder.setCellVerticalAlign(_, verticalAlignOpt))
      case CellHorizontalAlign(cellId, horizontalAlignOpt) =>
        FormBuilderRpcApiImpl.resolveId(cellId).flatMap(FormBuilder.setCellHorizontalAlign(_, horizontalAlignOpt))
      case FormTitle(lang, titleOpt) =>
        FormBuilder.restoreFormTitle(lang, titleOpt)
      case ControlSettingsBatch(actions) =>
        val redoActions = actions.reverse.flatMap(processUndoRedoAction)
        if (redoActions.nonEmpty) Some(ControlSettingsBatch(redoActions)) else None
    }

  //@XPathFunction
  def getControlCellVerticalAlign(controlElem: NodeInfo): String =
    if (controlElem ne null)
      controlElem.parentOption.flatMap(FormBuilder.cellVerticalAlign).getOrElse("top")
    else
      "top"

  //@XPathFunction
  def setControlCellVerticalAlign(controlName: String, verticalAlign: String): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    for {
      controlElem <- FormRunner.findControlByName(controlName)
      cellElem    <- controlElem.parentOption
    } locally {
      FormBuilder.setCellVerticalAlign(cellElem, Option(verticalAlign).flatMap(_.trimAllToOpt))
    }
  }

  //@XPathFunction
  def cellHorizontalAlignClasses(cellElem: NodeInfo): List[String] =
    if (cellElem eq null) {
      Nil
    } else {
      implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
      val resolvedCell = cellElem.idOpt.flatMap(FormBuilderRpcApiImpl.resolveId).getOrElse(cellElem)
      val cap          = FormBuilder.cellHorizontalAlignCapability(resolvedCell)
      if (! cap.supportsAlign) {
        Nil
      } else {
        "fb-can-halign" ::
          (cap.supportsFull list "fb-can-halign-full") :::
          List(s"fb-halign-default-${cap.defaultAlign}")
      }
    }

  //@XPathFunction
  def getControlHorizontalAlignCapability(controlElem: NodeInfo): String =
    if (controlElem ne null) {
      implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
      controlElem.parentOption.map(FormBuilder.cellHorizontalAlignCapability(_).capabilityName).getOrElse("none")
    } else {
      "none"
    }

  //@XPathFunction
  def getControlCellHorizontalAlign(controlElem: NodeInfo): String =
    if (controlElem ne null) {
      implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
      controlElem.parentOption.map(FormBuilder.effectiveCellHorizontalAlign).getOrElse("full")
    } else {
      "full"
    }

  //@XPathFunction
  def horizontalAlignInfoFromBinding(bindingElem: NodeInfo): Array[String] = {
    val cap = FormBuilder.horizontalAlignCapabilityFromBinding(Option(bindingElem))
    Array(cap.capabilityName, cap.defaultAlign)
  }

  //@XPathFunction
  def previewSelectionHorizontalAlignInfo(settingsElem: NodeInfo): Array[String] =
    if (settingsElem ne null)
      FormBuilder.previewSelectionHorizontalAlignInfo(settingsElem)
    else
      Array("none", "full")

  //@XPathFunction
  def previewControlHorizontalAlignInfo(
    controlName       : String,
    controlElemAtts   : NodeInfo,
    newDatatypeOrEmpty: String,
    desiredAppearance : String
  ): Array[String] = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    val cap =
      FormBuilder.horizontalAlignCapabilityForPreview(
        controlName       = controlName,
        controlElemAtts   = controlElemAtts,
        newDatatypeOrEmpty = newDatatypeOrEmpty,
        desiredAppearance = desiredAppearance
      )
    Array(cap.capabilityName, cap.defaultAlign)
  }

  //@XPathFunction
  def setControlCellHorizontalAlign(controlName: String, horizontalAlign: String): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    for {
      controlElem <- FormRunner.findControlByName(controlName)
      cellElem    <- controlElem.parentOption
    } locally {
      FormBuilder.setCellHorizontalAlign(cellElem, Option(horizontalAlign).flatMap(_.trimAllToOpt))
    }
  }

  //@XPathFunction
  def canHaveSeparateLabel(controlElem: NodeInfo): Boolean =
    FormBuilder.canHaveSeparateLabel(controlElem)(FormBuilderDocContext())

  //@XPathFunction
  def hasSeparateLabel(controlElem: NodeInfo): Boolean =
    (controlElem ne null) && FormBuilder.hasSeparateLabel(controlElem)

  //@XPathFunction
  def canMoveLabelLeft(controlElem: NodeInfo): Boolean =
    FormBuilder.canMoveLabelLeft(controlElem)(FormBuilderDocContext())

  //@XPathFunction
  def moveControlLabelToLeft(controlName: String): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    FormRunner.findControlByName(controlName).foreach(FormBuilder.moveControlLabelToLeft(_, None))
  }

  //@XPathFunction
  def moveControlLabelToTop(controlName: String): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    FormRunner.findControlByName(controlName).foreach(FormBuilder.moveControlLabelToTop(_))
  }

  //@XPathFunction
  def canGridMoveLabelsLeft(gridElem: NodeInfo): Boolean =
    FormBuilder.canGridMoveLabelsLeft(gridElem)(FormBuilderDocContext())

  //@XPathFunction
  def canGridMoveLabelsTop(gridElem: NodeInfo): Boolean =
    FormBuilder.canGridMoveLabelsTop(gridElem)

  //@XPathFunction
  def moveGridLabelsToLeft(gridElem: NodeInfo): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    FormBuilder.moveGridLabelsToLeft(gridElem)
  }

  //@XPathFunction
  def moveGridLabelsToTop(gridElem: NodeInfo): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext()
    FormBuilder.moveGridLabelsToTop(gridElem)
  }

  //@XPathFunction
  def buildControlOverviewXml(fbLang: String, isReadonlyMode: Boolean): NodeInfo =
    FormBuilder.buildControlOverviewXml(fbLang, isReadonlyMode)(FormBuilderDocContext())

  //@XPathFunction
  def suggestControlNameForOverviewRow(overviewElem: NodeInfo, rowId: String, lang: String): String =
    FormBuilder.suggestControlNameForOverviewRow(overviewElem, rowId, lang).orNull

  //@XPathFunction
  def suggestAllDefaultControlNames(overviewElem: NodeInfo, lang: String): Int =
    FormBuilder.suggestAllDefaultControlNames(overviewElem, lang)

  //@XPathFunction
  def applyControlOverviewChanges(overviewElem: NodeInfo): Int =
    FormBuilder.applyControlOverviewChanges(overviewElem)(FormBuilderDocContext())

  //@XPathFunction
  def controlOverviewToCsvDownloadUri(overviewElem: NodeInfo, currentLang: String): String =
    FormBuilder.controlOverviewToCsvDownloadUri(overviewElem, currentLang)

  //@XPathFunction
  def initializeToolbarFromPreferences(toolbarElem: NodeInfo): Unit = {
    import org.orbeon.oxf.util.JvmUrlEncoderDecoder

    val xfcd = inScopeContainingDocument

    val fromIncomingCookies =
      Option(CoreCrossPlatformSupport.externalContext)
        .flatMap(ec => Option(ec.getRequest))
        .flatMap(req => Option(req.incomingCookies))
        .flatMap(_.find(_._1 == FormBuilderPreferences.PreferencesCookieName).map(_._2.trimAllToEmpty))
        .flatMap(FormBuilderPreferences.fromCookieValue)

    val fromCookieHeader =
      xfcd.getFirstHeaderIgnoreCase(Headers.Cookie)
        .flatMap(FormBuilderPreferences.fromCookieHeader)

    val prefs = fromIncomingCookies.orElse(fromCookieHeader).getOrElse(FormBuilderPreferences.Default)

    setvalue(toolbarElem /@ "visible",          prefs.controlSettingsToolbarVisible.toString)
    setvalue(toolbarElem /@ "show-cell-badges", prefs.showCellBadges.toString)
    setvalue(toolbarElem /@ "outline-visible",  prefs.outlineVisible.toString)
    setvalue(toolbarElem /@ "toolbox-tab",      prefs.toolboxTab.entryName)
  }

  //@XPathFunction
  def isRationalizedSelectionControl(controlElemOpt: Option[NodeInfo]): Boolean =
    FormBuilder.isRationalizedSelectionControl(controlElemOpt)

  //@XPathFunction
  def readSelectionSettingsAsXML(controlName: String): NodeInfo =
    FormBuilder.readSelectionSettingsAsXML(controlName)(FormBuilderDocContext())

  //@XPathFunction
  def writeSelectionSettings(controlName: String, settingsElem: NodeInfo): String =
    FormBuilder.writeSelectionSettings(controlName, settingsElem)(FormBuilderDocContext())

  //@XPathFunction
  def writeChoicesSettings(controlName: String, choicesSettingsElem: NodeInfo): String =
    FormBuilder.writeChoicesSettings(controlName, choicesSettingsElem)(FormBuilderDocContext())

  //@XPathFunction
  def getOrTemplateControlItemsGroupedByValue(controlName: String): collection.Seq[NodeInfo] =
    FormBuilder.getOrTemplateControlItemsGroupedByValue(controlName)(FormBuilderDocContext())

  //@XPathFunction
  def findAllDatasetsAsXML(): NodeInfo =
    FormBuilder.findAllDatasetsAsXML(FormBuilderDocContext())

  //@XPathFunction
  def findAllRepeatsAsXML(lang: String): NodeInfo =
    FormBuilder.findAllRepeatsAsXML(lang)(FormBuilderDocContext())

  //@XPathFunction
  def findRepeatItemControlsAsXML(repeatName: String, lang: String): NodeInfo =
    FormBuilder.findRepeatItemControlsAsXML(repeatName, lang)(FormBuilderDocContext())

  //@XPathFunction
  def isValidSecretName(secretName: String): Boolean =
    FormRunnerSecretAccess.isValidSecretName(secretName)

  //@XPathFunction
  def isSecretHeaderExpression(expr: String): Boolean =
    FormRunnerSecretAccess.parseSecretHeaderExpression(expr).isDefined

  //@XPathFunction
  def parseSecretHeaderName(expr: String): String =
    FormRunnerSecretAccess.parseSecretHeaderExpression(expr).map(_._1).getOrElse("")

  //@XPathFunction
  def parseSecretHeaderFormat(expr: String): String =
    FormRunnerSecretAccess.parseSecretHeaderExpression(expr).map(_._2.entryName).getOrElse(FormRunnerSecretAccess.SecretHeaderFormat.Raw.entryName)

  //@XPathFunction
  def formatSecretHeaderExpression(secretName: String, format: String): String =
    FormRunnerSecretAccess.formatSecretHeaderExpression(
      secretName,
      FormRunnerSecretAccess.SecretHeaderFormat.fromString(format)
    )

  //@XPathFunction
  def isSecretAvtExpression(avt: String): Boolean =
    FormRunnerSecretAccess.parseSecretAvtExpression(avt).isDefined

  //@XPathFunction
  def parseSecretAvtName(avt: String): String =
    FormRunnerSecretAccess.parseSecretAvtExpression(avt).getOrElse("")

  //@XPathFunction
  def formatSecretAvtExpression(secretName: String): String =
    FormRunnerSecretAccess.formatSecretAvtExpression(secretName)

  //@XPathFunction
  def availableSecretNamesItemset(formOrModelElem: NodeInfo): NodeInfo = {
    val secretNames =
      if (! FormBuilderPermissionsOps.isFormBuilderAuthorized) {
        Nil
      } else {
        val (rawApp, rawForm) = extractEditedAppForm(formOrModelElem)
        val candidateAppForm =
          if (AppForm(rawApp, rawForm).isSpecificAppForm && FormBuilderPermissionsOps.isFormBuilderPublishAuthorized(rawApp, rawForm))
            AppForm(rawApp, rawForm)
          else if (rawApp.nonEmpty && rawApp != "*" && FormBuilderPermissionsOps.isFormBuilderPublishAuthorized(rawApp, "*"))
            AppForm(rawApp, "*")
          else
            AppForm("*", "*")

        FormRunnerSecretAccess.availableSecretNamesForAppForm(candidateAppForm)
      }

    val itemsXml = secretNames.map(n => s"""<secret name="${n.escapeXmlMinimal}"/>""").mkString
    ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(s"<secrets>$itemsXml</secrets>")
  }

  //@XPathFunction
  def deletedServicesInUseXml(inDoc: NodeInfo, serviceClass: String, submissionsRootElem: NodeInfo): NodeInfo =
    ServiceEditorUI.deletedServicesInUseXml(inDoc, serviceClass, submissionsRootElem)

  //@XPathFunction
  def newHttpServiceTemplateXml(): NodeInfo =
    ServiceEditorUI.newHttpServiceTemplateXml()

  //@XPathFunction
  def loadHttpServicesXml(inDoc: NodeInfo, isReadonlyMode: Boolean): NodeInfo =
    ServiceEditorUI.loadHttpServicesXml(inDoc, isReadonlyMode)

  //@XPathFunction
  def saveHttpServices(inDoc: NodeInfo, submissionsRootElem: NodeInfo): Unit =
    ServiceEditorUI.saveHttpServices(inDoc, submissionsRootElem)

  //@XPathFunction
  def databaseServicePolicyXml(formOrModelElem: NodeInfo): NodeInfo = {
    val policy = resolveDatabaseServicePolicyForAuthoring(formOrModelElem)
    ServiceEditorUI.databaseServicePolicyXml(policy)
  }

  //@XPathFunction
  def isDatabaseServiceAllowedForForm(formOrModelElem: NodeInfo): Boolean =
    resolveDatabaseServicePolicyForAuthoring(formOrModelElem).isAllowed

  //@XPathFunction
  def isValidDatabaseServiceDatasource(name: String): Boolean =
    FormRunnerDatabaseServiceAccess.isValidDatasourceName(Option(name).map(_.trimAllToEmpty).getOrElse(""))

  private def resolveDatabaseServicePolicyForAuthoring(
    formOrModelElem: NodeInfo
  ): FormRunnerDatabaseServiceAccess.DatabaseServicePolicy =
    if (! FormBuilderPermissionsOps.isFormBuilderAuthorized) {
      FormRunnerDatabaseServiceAccess.DatabaseServicePolicy(
        enabled            = false,
        allowedDatasources = FormRunnerDatabaseServiceAccess.AllowedDatasources.None
      )
    } else {
      val (rawApp, rawForm) = extractEditedAppForm(formOrModelElem)
      val candidateAppForm =
        if (AppForm(rawApp, rawForm).isSpecificAppForm && FormBuilderPermissionsOps.isFormBuilderPublishAuthorized(rawApp, rawForm))
          AppForm(rawApp, rawForm)
        else if (rawApp.nonEmpty && rawApp != "*" && FormBuilderPermissionsOps.isFormBuilderPublishAuthorized(rawApp, "*"))
          AppForm(rawApp, "*")
        else
          AppForm("*", "*")

      FormRunnerDatabaseServiceAccess.policyForAuthoring(candidateAppForm)
    }

  //@XPathFunction
  def newDatabaseServiceTemplateXml(): NodeInfo =
    ServiceEditorUI.newDatabaseServiceTemplateXml()

  //@XPathFunction
  def newDatabaseServiceTemplateXml(defaultDatasource: String): NodeInfo =
    ServiceEditorUI.newDatabaseServiceTemplateXml(defaultDatasource)

  //@XPathFunction
  def loadDatabaseServicesXml(inDoc: NodeInfo, isReadonlyMode: Boolean): NodeInfo =
    ServiceEditorUI.loadDatabaseServicesXml(inDoc, isReadonlyMode)

  //@XPathFunction
  def loadDatabaseServicesXml(
    inDoc            : NodeInfo,
    isReadonlyMode   : Boolean,
    defaultDatasource: String,
    allowEmptyNew    : Boolean
  ): NodeInfo =
    ServiceEditorUI.loadDatabaseServicesXml(inDoc, isReadonlyMode, defaultDatasource, allowEmptyNew)

  //@XPathFunction
  def saveDatabaseServices(inDoc: NodeInfo, submissionsRootElem: NodeInfo): Unit =
    ServiceEditorUI.saveDatabaseServices(inDoc, submissionsRootElem)

  //@XPathFunction
  def testHttpService(submissionId: String, formOrModelElem: NodeInfo): Unit = {
    val xfc = XFormsFunction.context
    val submissionOpt =
      xfc.container
        .resolveObjectByIdInScope(xfc.sourceEffectiveId, submissionId, None)
        .collect { case s: XFormsModelSubmission => s }

    submissionOpt.foreach { submission =>
      val (rawApp, rawForm) = extractEditedAppForm(formOrModelElem)
      val editedAppForm     = AppForm(rawApp, rawForm)
      val canScopeToEdited  =
        editedAppForm.isSpecificAppForm                  &&
          FormBuilderPermissionsOps.isFormBuilderAuthorized &&
          FormBuilderPermissionsOps.isFormBuilderPublishAuthorized(rawApp, rawForm)

      val effectiveAllowedInternalPaths =
        if (canScopeToEdited)
          FormRunnerAllowedInternalPaths.allowedInternalPaths(rawApp, rawForm)
        else
          FormRunnerAllowedInternalPaths.allowedInternalPaths("*", "*")

      val effectiveAllowedExternalUrls =
        if (canScopeToEdited)
          FormRunnerAllowedExternalUrls.allowedExternalUrls(rawApp, rawForm)
        else
          FormRunnerAllowedExternalUrls.allowedExternalUrls("*", "*")

      def doSubmit(): Unit =
        InternalServiceRestrictionContext.withRestrictedPolicy(
          effectiveAllowedInternalPaths,
          effectiveAllowedExternalUrls
        ) {
          Dispatch.dispatchEvent(new XFormsSubmitEvent(submission), EventCollector.Throw)
        }

      if (canScopeToEdited)
        FormRunnerSecretAccess.withEffectiveAppForm(editedAppForm)(doSubmit())
      else
        doSubmit()
    }
  }

  //@XPathFunction
  def isHttpServiceResourceAllowedForForm(formOrModelElem: NodeInfo, rawResourceAvt: String): Boolean =
    isServiceResourceAllowedForForm(formOrModelElem, rawResourceAvt, allowEchoScheme = true)

  //@XPathFunction
  def isChoicesServiceResourceAllowedForForm(rawResourceAvt: String): Boolean =
    isServiceResourceAllowedForForm(FormBuilderDocContext().formDefinitionRootElem, rawResourceAvt, allowEchoScheme = false)

  private def isServiceResourceAllowedForForm(
    formOrModelElem: NodeInfo,
    rawResourceAvt : String,
    allowEchoScheme: Boolean
  ): Boolean = {
    val (rawApp, rawForm) = extractEditedAppForm(formOrModelElem)
    val effApp            = rawApp.trimAllToOpt.getOrElse(PropertySet.StarToken)
    val effForm           = rawForm.trimAllToOpt.getOrElse(PropertySet.StarToken)
    val internalPolicy    = FormRunnerAllowedInternalPaths.allowedInternalPaths(effApp, effForm)
    val externalPolicy    = FormRunnerAllowedExternalUrls.allowedExternalUrlsForAuthoring(AppForm(rawApp, rawForm))
    val servicePrefixOpt  =
      scala.util.Try(SafeRequestContext(CoreCrossPlatformSupport.externalContext).servicePrefix).toOption
    AllowedExternalUrls.isResourceAvtAllowedForAuthoring(
      rawAvt               = rawResourceAvt,
      allowedInternalPaths = internalPolicy,
      allowedExternalUrls  = externalPolicy,
      allowEchoScheme      = allowEchoScheme,
      servicePrefixOpt     = servicePrefixOpt
    )
  }

  //@XPathFunction
  def allowedPropertyProcessesXml(formOrModelElem: NodeInfo): NodeInfo = {
    val (rawApp, rawForm, propertyProfileOpt) = extractEditedAppFormAndProfile(formOrModelElem)
    val appForm = AppForm(rawApp, rawForm)
    val policy  = FormRunnerAllowedProcesses.allowedProcessesForAuthoring(appForm, propertyProfileOpt)
    val names =
      FormRunnerAllowedProcesses.availablePropertyProcessNamesForAuthoring(
        appForm               = appForm,
        propertyProfileOpt    = propertyProfileOpt,
        builtinCandidateNames = ProcessEditorParams.BuiltinSubProcesses.filterNot(_.deprecated).map(_.name)
      )
    val itemsXml = names.map(n => s"""<sub-process name="${n.escapeXmlForAttribute}"/>""").mkString
    ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
      s"""<allowed-processes spec="${policy.toSpecString.escapeXmlForAttribute}">$itemsXml</allowed-processes>"""
    )
  }

  //@XPathFunction
  def isProcessCallAllowedForForm(formOrModelElem: NodeInfo, scope: String, processName: String): Boolean = {
    val trimmedName  = Option(processName).map(_.trimAllToEmpty).getOrElse("")
    val trimmedScope = Option(scope).flatMap(_.trimAllToOpt).getOrElse(SimpleProcessCommon.DetailProcessScope)
    if (trimmedName.isEmpty) {
      true
    } else {
      val metadataRootOpt = extractMetadataRootOpt(formOrModelElem)
      val formProcessNames =
        metadataRootOpt.toList
          .flatMap(m => (m / "processes" / "process").toList)
          .flatMap(_.attValueOpt("name"))
          .flatMap(_.trimAllToOpt)
          .toSet
      if (formProcessNames(trimmedName)) {
        true
      } else if (trimmedScope != SimpleProcessCommon.DetailProcessScope) {
        false
      } else {
        val (rawApp, rawForm, propertyProfileOpt) = extractEditedAppFormAndProfile(formOrModelElem)
        FormRunnerAllowedProcesses
          .allowedProcessesForAuthoring(AppForm(rawApp, rawForm), propertyProfileOpt)
          .isAllowed(trimmedName)
      }
    }
  }

  private def extractMetadataRootOpt(formOrModelElem: NodeInfo): Option[NodeInfo] =
    Option(formOrModelElem).flatMap { elem =>
      elem
        .descendantOrSelf(XFInstanceTest)
        .find(_.id == Names.MetadataInstance)
        .flatMap(inst => (inst / *).headOption)
    }

  private def extractEditedAppForm(formOrModelElem: NodeInfo): (String, String) = {
    val (app, form, _) = extractEditedAppFormAndProfile(formOrModelElem)
    (app, form)
  }

  private def extractEditedAppFormAndProfile(formOrModelElem: NodeInfo): (String, String, Option[String]) = {
    val metadataRootOpt = extractMetadataRootOpt(formOrModelElem)
    val app             = metadataRootOpt.flatMap(m => (m / "application-name").headOption).map(_.stringValue.trimAllToEmpty).getOrElse("")
    val form            = metadataRootOpt.flatMap(m => (m / "form-name").headOption).map(_.stringValue.trimAllToEmpty).getOrElse("")
    val profileOpt      = metadataRootOpt.flatMap(m => (m / "property-profile").headOption).flatMap(_.stringValue.trimAllToOpt)
    (app, form, profileOpt)
  }
}
