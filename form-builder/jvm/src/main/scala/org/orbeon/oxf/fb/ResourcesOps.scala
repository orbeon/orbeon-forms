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
package org.orbeon.oxf.fb

import org.orbeon.dom.QName
import org.orbeon.oxf.fr.FormRunner
import org.orbeon.oxf.fr.FormRunner.*
import org.orbeon.oxf.fr.XMLNames.*
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.NodeInfoFactory.{attributeInfo, elementInfo}
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.action.XFormsAPI.*
import org.orbeon.oxf.xforms.xbl.{BindingDescriptor, BindingIndex}
import org.orbeon.saxon.om.{Item, NodeInfo}
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*


trait ResourcesOps extends BaseOps {

  val HelpRefMatcher = """\$form-resources/([^/]+)/help""".r

  private val MetadataHeaderOrder = List("application-name", "form-name", "title")

  def currentResources(implicit ctx: FormBuilderDocContext): NodeInfo = ctx.formBuilderModel.get.unsafeGetVariableAsNodeInfo("current-resources")
  def currentLang     (implicit ctx: FormBuilderDocContext): String   = currentResources attValue XMLLangQName
  def resourcesRoot   (implicit ctx: FormBuilderDocContext): NodeInfo = currentResources.parentUnsafe

  def findFormTitleElemForLang(lang: String)(implicit ctx: FormBuilderDocContext): Option[NodeInfo] =
    (ctx.metadataRootElem / "title").find { e =>
      e.attValueOpt(XMLLangQName).contains(lang) || (lang.isEmpty && (e /@ XMLLangQName).isEmpty)
    }

  def setFormTitle(value: String, langOpt: Option[String] = None)(implicit ctx: FormBuilderDocContext): Option[UndoAction] = {
    val lang = langOpt.getOrElse(currentLang)
    findFormTitleElemForLang(lang) match {
      case Some(elem) =>
        val oldValue = elem.stringValue
        Option.when(oldValue != value) {
          setvalue(elem, value)
          UndoAction.FormTitle(lang, Some(oldValue))
        }
      case None =>
        Option.when(value.nonEmpty) {
          val content: List[Item] = (if (lang.nonEmpty) List(attributeInfo(XMLLangQName, lang)) else Nil) :+ (value: Item)
          insertElementsImposeOrder(
            into   = List(ctx.metadataRootElem),
            origin = List(elementInfo("title", content)),
            order  = MetadataHeaderOrder
          )
          UndoAction.FormTitle(lang, None)
        }
    }
  }

  def restoreFormTitle(lang: String, titleOpt: Option[String])(implicit ctx: FormBuilderDocContext): Option[UndoAction] =
    (findFormTitleElemForLang(lang), titleOpt) match {
      case (Some(elem), Some(newValue)) =>
        val oldValue = elem.stringValue
        setvalue(elem, newValue)
        Some(UndoAction.FormTitle(lang, Some(oldValue)))
      case (Some(elem), None) =>
        val oldValue = elem.stringValue
        delete(elem)
        Some(UndoAction.FormTitle(lang, Some(oldValue)))
      case (None, Some(newValue)) =>
        val content: List[Item] = (if (lang.nonEmpty) List(attributeInfo(XMLLangQName, lang)) else Nil) :+ (newValue: Item)
        insertElementsImposeOrder(
          into   = List(ctx.metadataRootElem),
          origin = List(elementInfo("title", content)),
          order  = MetadataHeaderOrder
        )
        Some(UndoAction.FormTitle(lang, None))
      case (None, None) =>
        None
    }

  def resourcesElemForLangOrDefault(lang: String)(implicit ctx: FormBuilderDocContext): NodeInfo =
    allResources(resourcesRoot) find (_.attValue(XMLLangQName) == lang) getOrElse currentResources

  // Find the current resource holder for the given name
  def findCurrentResourceHolder(controlName: String)(implicit ctx: FormBuilderDocContext): Option[NodeInfo] =
    currentResources child controlName headOption

  // Get the control's resource value or blank
  def getControlResourceOrEmpty(
    controlName    : String,
    resourceName   : String,
    removeHtmlTags : Boolean                       = false,
    resourcesMapOpt: Option[Map[String, NodeInfo]] = None
  )(implicit
    ctx          : FormBuilderDocContext
  ): String =
    resourcesMapOpt.flatMap(_.get(controlName))
      .orElse(findCurrentResourceHolder(controlName))
      .flatMap(_ elemValueOpt resourceName)
      .map(v =>
        if (removeHtmlTags && FormBuilder.isControlLhhatHtmlMediatype(controlName, resourceName))
          FormRunner.removeHtmlTags(v)
        else
          v
      )
      .getOrElse("")

  // Get the control's resource holders (e.g. in the case of alerts there will be multiple of those
  def getControlResources(
    controlName  : String,
    resourceName : String
  )(implicit
    ctx          : FormBuilderDocContext
  ): List[NodeInfo] =
    findCurrentResourceHolder(controlName).toList flatMap
      (n => n / resourceName)

  // NOTE: Doesn't enforce that the same number of e.g. <alert> elements are present per lang
  def getControlResourcesWithLang(
    controlName  : String,
    resourceName : String,
    langs        : Iterable[String]
  )(implicit
    ctx          : FormBuilderDocContext
  ): collection.Seq[(String, collection.Seq[NodeInfo])] = {
    val langsSet = langs.toSet
    findResourceHoldersWithLang(controlName, resourcesRoot) collect {
      case (lang, holder) if langsSet(lang) => lang -> (holder child resourceName)
    }
  }

  // Set a control's resources given lang/values
  //
  // - only touches the specified languages
  // - simplicity and consistency, all existing resources are first deleted
  // - the maximum number of values across langs is determined to create a consistent number of resources
  // - if values are missing for a given lang, the remaining resources will exist but be empty
  //
  def setControlResourcesWithLang(
    controlName  : String,
    resourceName : String,
    langValues   : collection.Seq[(String, Seq[String])]
  )(implicit
    ctx          : FormBuilderDocContext
  ): Unit = {

    val maxResources = if (langValues.nonEmpty) langValues map (_._2.size) max else 0
    val langs        = langValues map (_._1)

    delete(getControlResourcesWithLang(controlName, resourceName, langs) flatMap (_._2))

    if (maxResources > 0) {
      val valuesMap = langValues.toMap
      for {
        (lang, holders) <- ensureResourceHoldersForLangs(controlName, resourceName, maxResources, langs)
        valuesForLang   <- valuesMap.get(lang)
        (holder, value) <- holders zip valuesForLang
      } locally {
        setvalue(holder, value)
      }
    }
  }

  def hasItemHintEditor(
    controlName: String
  )(implicit
    ctx        : FormBuilderDocContext,
    index      : BindingIndex[BindingDescriptor]
  ): Boolean =
    findControlByName(controlName) exists (e => FormBuilder.hasEditor(e, "item-hint"))

  def hasGroupedItemsInResources(
    controlName: String
  )(implicit
    ctx        : FormBuilderDocContext
  ): Boolean =
    findResourceHoldersWithLang(controlName, resourcesRoot).exists { case (_, holder) =>
      (holder / "item").exists(item => (item / "value").isEmpty)
    }

  def buildItemsetResourcePointer(
    controlName: String,
    grouped    : Boolean
  ): String =
    s"$$form-resources/$controlName${if (grouped) "//item" else "/item"}"

  // Get the control's items for all languages (flat choices and optional 1-level `<item>` groups)
  def getControlItemsGroupedByValue(
    controlName: String
  )(implicit
    ctx        : FormBuilderDocContext,
    index      : BindingIndex[BindingDescriptor]
  ): collection.Seq[NodeInfo] = {

    val localResourcesRoot = resourcesRoot

    val holdersWithLang = findResourceHoldersWithLang(controlName, localResourcesRoot)

    val allLangs =
      holdersWithLang map (_._1)

    val addHints = hasItemHintEditor(controlName)

    val anyGroups =
      holdersWithLang.exists { case (_, holder) =>
        (holder / "item").exists(item => (item / "value").isEmpty)
      }

    def findChoiceItemForValue(holder: NodeInfo, value: String): Option[NodeInfo] =
      (holder descendant "item").find(i => (i / "value").nonEmpty && (i / "value" === value))

    def lhhaForLangAndValue(lang: String, value: String, lhha: String): String =
      findResourceHolderForLang(controlName, lang, localResourcesRoot)
        .map(findChoiceItemForValue(_, value).toList / lhha stringValue)
        .getOrElse("")

    def choiceItemElem(value: String): scala.xml.Elem =
      <item>
        {
          for (lang <- allLangs)
          yield
            <label lang={lang}>{lhhaForLangAndValue(lang, value, "label")}</label> ::
            (addHints list <hint lang={lang}>{lhhaForLangAndValue(lang, value, "hint")}</hint>)
        }
        <value>{value}</value>
      </item>

    def groupItemElem(groupIdx: Int): scala.xml.Elem = {
      def groupLabelForLang(lang: String): String =
        findResourceHolderForLang(controlName, lang, localResourcesRoot)
          .flatMap { holder =>
            (holder / "item").filter(i => (i / "value").isEmpty).lift(groupIdx)
          }
          .map(_ / "label" stringValue)
          .getOrElse("")

      <item group="true">
        {
          for (lang <- allLangs)
          yield
            <label lang={lang}>{groupLabelForLang(lang)}</label> ::
            (addHints list <hint lang={lang}/>)
        }
        <value/>
      </item>
    }

    val newItemElems: Seq[scala.xml.Elem] =
      if (! anyGroups) {
        val distinctValues = (
          for {
            (_, holder) <- holdersWithLang
            item        <- holder / "item"
            if (item / "value").nonEmpty
          } yield
            item / "value" stringValue
        ).distinct

        distinctValues.map(choiceItemElem).toList
      } else {
        val seenValues = scala.collection.mutable.LinkedHashSet.empty[String]
        val buf        = scala.collection.mutable.ListBuffer.empty[scala.xml.Elem]

        holdersWithLang.headOption.foreach { case (_, primaryHolder) =>
          var groupIdx = 0
          (primaryHolder / "item").foreach { topItem =>
            if ((topItem / "value").nonEmpty) {
              val v = (topItem / "value").stringValue
              if (seenValues.add(v))
                buf += choiceItemElem(v)
            } else {
              val currentGroupIdx = groupIdx
              groupIdx += 1
              buf += groupItemElem(currentGroupIdx)

              // Collect choices in this group across all languages in appearance order
              for {
                (_, holder) <- holdersWithLang
                groupNode   <- (holder / "item").filter(i => (i / "value").isEmpty).lift(currentGroupIdx).toList
                childItem   <- groupNode / "item"
                if (childItem / "value").nonEmpty
              } {
                val v = (childItem / "value").stringValue
                if (seenValues.add(v))
                  buf += choiceItemElem(v)
              }
            }
          }
        }

        // Include any extra choice values that existed only in secondary language holders outside known groups
        for {
          (_, holder) <- holdersWithLang
          item        <- holder descendant "item"
          if (item / "value").nonEmpty
        } {
          val v = (item / "value").stringValue
          if (seenValues.add(v))
            buf += choiceItemElem(v)
        }

        buf.toList
      }

    def emptyItemElem =
      <item>
        {
          for (lang <- allLangs)
          yield
            <label lang={lang}/> :: (addHints list <hint lang={lang}/>)
        }
        <value/>
      </item>

    def itemElemsToReturn =
      if (newItemElems.nonEmpty) newItemElems else List(emptyItemElem)

    itemElemsToReturn map elemToNodeInfo
  }

  // Set a control's current resource for the current language
  // Return `true` if changed
  def setControlResource(
    controlName  : String,
    resourceName : String,
    value        : String
  )(implicit ctx: FormBuilderDocContext): Boolean = {
    val resourceHolder = ensureResourceHolder(controlName, resourceName)
    setvalue(resourceHolder, value) exists (_._2)
  }

  // Delete existing control resources and set new resource values
  // Unused as of 2017-10-12.
//  def setControlResources(controlName: String, resourceName: String, values: Seq[String]): Unit = {
//    // For simplicity and consistency, delete and recreate
//    delete(getControlResources(controlName, resourceName))
//    val resourceHolders = ensureResourceHoldersForCurrentLang(controlName, resourceName, values.size)
//    resourceHolders zip values foreach { case (holder, value) => setvalue(holder, value) }
//  }

  // Ensure the existence of the resource holder for the current language
  def ensureResourceHolder(
    controlName  : String,
    resourceName : String)(implicit
    ctx          : FormBuilderDocContext
  ): NodeInfo =
    ensureResourceHoldersForCurrentLang(controlName, resourceName, 1).head

  def ensureResourceHoldersForCurrentLang(
    controlName  : String,
    resourceName : String,
    count        : Int)(implicit
    ctx          : FormBuilderDocContext
  ): collection.Seq[NodeInfo] =
    ensureResourceHoldersForLang(controlName, resourceName, count, currentLang)

  def ensureResourceHoldersForLang(
    controlName  : String,
    resourceName : String,
    count        : Int,
    lang         : String)(implicit
    ctx          : FormBuilderDocContext
  ): collection.Seq[NodeInfo] = {

    val rootResourceElemForLang = resourcesElemForLangOrDefault(lang)

    // Create holder for control if missing
    if (rootResourceElemForLang / controlName isEmpty) {
      // TODO: Better order of elements? This will insert last.
      XFormsAPI.insert(
        into   = Seq(rootResourceElemForLang),
        after  = rootResourceElemForLang / *,
        origin = Seq(elementInfo(QName(controlName)))
      )
    }

    val controlHolder = findResourceHolderForLang(controlName, lang, resourcesRoot).get

    val existing = controlHolder child resourceName

    if (existing.size > count) {
      delete(existing drop count)
      existing take count
    } else if (existing.size == count)
      existing
    else
      insertElementsImposeOrder(
        into   = controlHolder,
        origin = 1 to count - existing.size map (_ => elementInfo(resourceName)),
        order  = LHHAInOrder
      )
  }

  def ensureResourceHoldersForLangs(
    controlName  : String,
    resourceName : String,
    count        : Int = 1,
    langs        : collection.Seq[String])(implicit // TODO: `langs` is not used. Oversight or correct?
    ctx          : FormBuilderDocContext
  ): collection.Seq[(String, collection.Seq[NodeInfo])] =
    allLangs(resourcesRoot) map
      (lang => lang -> ensureResourceHoldersForLang(controlName, resourceName, count, lang))

  def findResourceHolderForLang(
    controlName       : String,
    lang              : String,
    resourcesRootElem : NodeInfo
  ): Option[NodeInfo] =
    findResourceHoldersWithLang(controlName ensuring (_.nonAllBlank), resourcesRootElem) collectFirst
      { case (`lang`, holder) => holder }

  // Find control resource holders
  def findResourceHolders(controlName: String)(implicit ctx: FormBuilderDocContext): collection.Seq[NodeInfo] =
    findResourceHoldersWithLang(controlName, resourcesRoot) map (_._2)

  // For the given bind and lang, find all associated resource holders
  def iterateSelfAndDescendantBindsResourceHolders(
    rootBind          : NodeInfo,
    lang              : String,
    resourcesRootElem : NodeInfo
  ): Iterator[NodeInfo] =
    for {
      bindNode <- FormBuilder.iterateSelfAndDescendantBinds(rootBind)
      bindName <- findBindName(bindNode)
      holder   <- findResourceHolderForLang(bindName, lang, resourcesRootElem)
    } yield
      holder

  // NOTE: Also return `Nil` if there are any children `fr:param`.
  def holdersToRemoveIfHasBlankOrMissingLHHAForAllLangs(
    controlName  : String,
    lhhaElements : Iterable[NodeInfo],
    lhhaName     : String
  )(implicit
    ctx          : FormBuilderDocContext
  ): (Boolean, collection.Seq[NodeInfo]) = {

    val hasParams =
      lhhaElements exists (e => FormBuilder.lhhatChildrenParams(e).nonEmpty)

    if (hasParams) {
      false -> Nil
    } else {

      val holders = findResourceHoldersWithLangUseDocUseContext(controlName)

      val allBlankOrMissing =
        holders forall { case (_, controlHolder) => (controlHolder child lhhaName stringValue).isAllBlank }

      allBlankOrMissing -> (
        if (allBlankOrMissing)
          holders flatMap { case (_, controlHolder) => controlHolder child lhhaName}
        else
          Nil
      )
    }
  }
}
