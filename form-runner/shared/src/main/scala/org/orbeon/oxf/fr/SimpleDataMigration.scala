/**
  * Copyright (C) 2018 Orbeon, Inc.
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

import cats.data.NonEmptyList
import enumeratum.EnumEntry.Lowercase
import org.log4s
import org.orbeon.oxf.fr.FormRunnerCommon.*
import org.orbeon.oxf.fr.SimpleDataMigration.FormOps
import org.orbeon.oxf.fr.datamigration.MigrationSupport
import org.orbeon.oxf.fr.library.FRComponentParamSupport.fromMetadataAndPropertiesEvaluateAvt
import org.orbeon.oxf.http.StatusCode
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{IndentedLogger, LoggerFactory, XPath}
import org.orbeon.oxf.xforms.XFormsContainingDocument
import org.orbeon.oxf.xforms.action.XFormsAPI.{delete, inScopeContainingDocument, insert}
import org.orbeon.oxf.xforms.analysis.model.{MipName, StaticBind}
import org.orbeon.oxf.xforms.model.{DataModel, XFormsModel}
import org.orbeon.oxf.xml.SaxonUtils
import org.orbeon.saxon.expr.StringLiteral
import org.orbeon.saxon.om
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.XFormsId
import shapeless.syntax.typeable.*

import scala.collection.mutable.ListBuffer
import scala.reflect.ClassTag


object SimpleDataMigration {

  import Private.*
  import enumeratum.*

  sealed trait DataMigrationBehavior extends EnumEntry with Lowercase

  object DataMigrationBehavior extends Enum[DataMigrationBehavior] {

    val values = findValues

    case object Enabled   extends DataMigrationBehavior
    case object Disabled  extends DataMigrationBehavior
    case object HolesOnly extends DataMigrationBehavior
    case object Error     extends DataMigrationBehavior
  }

  sealed trait DataMigrationOp

  object DataMigrationOp {

    type Ancestry = (String, List[String])

    private def findClosestIterationElem(elem: om.NodeInfo, repeats: List[String]): Option[NodeInfo] =
      elem.ancestor(*).sliding(2) collectFirst {
        case Seq(pen, last) if repeats.headOption.contains(last.localname) => pen
      }

    sealed trait InsertOrDelete extends DataMigrationOp {
      def ancestry: Ancestry
      def findClosestRepeatIteration: Option[NodeInfo]
    }

    case class Insert(
      parentElem : om.NodeInfo,
      after      : Option[String],
      template   : om.NodeInfo,
      repeats    : List[String],
      bindPersist: Boolean
    ) extends InsertOrDelete {
      def ancestry: Ancestry = template.localname -> repeats
      def findClosestRepeatIteration: Option[NodeInfo] =
        if (repeats.isEmpty)
          None
        else
          findClosestIterationElem(parentElem, repeats)
    }

    case class Delete(
      elem   : om.NodeInfo,
      repeats: List[String]
    ) extends InsertOrDelete {
      def ancestry: Ancestry = elem.localname -> repeats
      def findClosestRepeatIteration: Option[NodeInfo] =
        if (repeats.isEmpty)
          None
        else
          findClosestIterationElem(elem, repeats)
    }

    case class Move(delete: Delete, insert: Insert) extends DataMigrationOp
  }

  trait FormOps {

    type DocType
    type BindType

    def findFormBindsRoot: Option[BindType]
    def templateIterationNamesToRootElems: Map[String, om.NodeInfo]
    def isRepeatIterationBind(bind: BindType): Boolean =
      bindNameOpt(bind).exists(templateIterationNamesToRootElems.contains)
    def bindChildren(bind: BindType): List[BindType]
    def bindNameOpt(bind: BindType): Option[String]
    def bindPersist(bind: BindType): Boolean
  }

  sealed trait FormDiff[BindType] { val bind: BindType }
  object FormDiff {
    case class ValueChanged             [BindType](bind: BindType, from: String, to: String) extends FormDiff[BindType]
    case class ValueChangedWithoutValues[BindType](bind: BindType)                           extends FormDiff[BindType]
    case class IterationAdded           [BindType](bind: BindType, count: Int)               extends FormDiff[BindType]
    case class IterationRemoved         [BindType](bind: BindType, count: Int)               extends FormDiff[BindType]
    case class ElementAdded             [BindType](bind: BindType)                           extends FormDiff[BindType]
    case class ElementRemoved           [BindType](bind: BindType)                           extends FormDiff[BindType]
  }

  // Attempt to fill/remove holes in an instance given:
  //
  // - the enclosing model
  // - the main template instance
  // - the data to update
  //
  // The function returns the root element of the updated data if there was any update, or the
  // empty sequence if there was no data to update.
  //
  //@XPathFunction
  def dataMaybeWithSimpleMigration(
    enclosingModelAbsoluteId : String,
    templateInstanceRootElem : om.NodeInfo,
    dataToMigrateRootElem    : om.NodeInfo
  ): Option[om.NodeInfo] =
    dataMaybeWithSimpleMigrationWithBehavior(
      enclosingModelAbsoluteId,
      templateInstanceRootElem,
      dataToMigrateRootElem,
      getConfiguredDataMigrationBehavior(inScopeContainingDocument).entryName,
      isSubmit = false
    )

  //@XPathFunction
  def dataMaybeWithSimpleMigrationWithBehavior(
    enclosingModelAbsoluteId : String,
    templateInstanceRootElem : om.NodeInfo,
    dataToMigrateRootElem    : om.NodeInfo,
    dataMigrationBehavior    : String,
    isSubmit                 : Boolean
  ): Option[om.NodeInfo] = {

    val maybeMigrated =
      dataMaybeWithSimpleMigrationUseOps(
        enclosingModelAbsoluteId = enclosingModelAbsoluteId,
        templateInstanceRootElem = templateInstanceRootElem,
        dataToMigrateRootElem    = dataToMigrateRootElem,
        dataMigrationBehavior    = DataMigrationBehavior.withName(dataMigrationBehavior))(
        formOps                  = new ContainingDocumentOps(inScopeContainingDocument, enclosingModelAbsoluteId)
      )

    maybeMigrated map {
      case Left(ops)  =>
        logger.error(migrationErrorMessage(ops, DataMigrationBehavior.withName(dataMigrationBehavior)))
        frc.sendError(if (isSubmit) StatusCode.BadRequest else StatusCode.InternalServerError)
      case Right(v) => v
    }
  }

  def dataMaybeWithSimpleMigrationUseOps(
    enclosingModelAbsoluteId : String,
    templateInstanceRootElem : om.NodeInfo,
    dataToMigrateRootElem    : om.NodeInfo,
    dataMigrationBehavior    : DataMigrationBehavior
  )(implicit
    formOps                  : FormOps
  ): Option[NonEmptyList[DataMigrationOp] Either om.NodeInfo] = {

    require(XFormsId.isAbsoluteId(enclosingModelAbsoluteId))
    require(templateInstanceRootElem.isElement)
    require(dataToMigrateRootElem.isElement)

    val dataToMigrateRootElemMutable =
      MigrationSupport.copyDocumentKeepInstanceData(dataToMigrateRootElem.root).rootElement

    val allOps =
      gatherMigrationOps(
        enclosingModelAbsoluteId = enclosingModelAbsoluteId,
        templateInstanceRootElem = templateInstanceRootElem,
        dataToMigrateRootElem    = dataToMigrateRootElemMutable
      )

    dataMigrationBehavior match {
      case DataMigrationBehavior.Disabled =>

        // Only process missing elements that have `fr:persist="false()"`
        NonEmptyList.fromList(
          allOps.collect {
            case insert @ DataMigrationOp.Insert(_, _, _, _, bindPersist) if ! bindPersist => insert
          }
        )
        .map { nonPersistedElemsInsertOpsToPerformNel =>
          performMigrationOps(nonPersistedElemsInsertOpsToPerformNel.toList)
          Right(dataToMigrateRootElemMutable)
        }

      case DataMigrationBehavior.Enabled | DataMigrationBehavior.HolesOnly =>

        lazy val deleteAndMoveOps =
          allOps collect {
            case op: DataMigrationOp.Delete => op
            case op: DataMigrationOp.Move   => op
          }

        val mustMigrate =
          allOps.nonEmpty && (
            dataMigrationBehavior == DataMigrationBehavior.Enabled ||
            dataMigrationBehavior == DataMigrationBehavior.HolesOnly && deleteAndMoveOps.isEmpty
          )

        if (mustMigrate) {
          performMigrationOps(allOps)
          Some(Right(dataToMigrateRootElemMutable))
        } else {

          val deleteAndMoveOpsIfMustRaiseError =
            if (dataMigrationBehavior == DataMigrationBehavior.HolesOnly)
              NonEmptyList.fromList(deleteAndMoveOps)
            else
              None

          deleteAndMoveOpsIfMustRaiseError.map(Left.apply)
        }

      case DataMigrationBehavior.Error =>

        // Only process missing elements that have `fr:persist="false()"`, raise an error if there are any other ops
        val (nonPersistedElemsInsertOpsToPerform, otherOps) =
          allOps.partition {
            case DataMigrationOp.Insert(_, _, _, _, bindPersist) if ! bindPersist => true
            case _ => false
          }

        if (otherOps.isEmpty)
          NonEmptyList.fromList(nonPersistedElemsInsertOpsToPerform).map { nonPersistedElemsInsertOpsToPerformNel =>
            performMigrationOps(nonPersistedElemsInsertOpsToPerformNel.toList)
            Right(dataToMigrateRootElemMutable)
          }
        else
          NonEmptyList.fromList(otherOps).map(Left.apply)
    }
  }

  private def migrationErrorMessage(
    ops                  : NonEmptyList[DataMigrationOp],
    dataMigrationBehavior: DataMigrationBehavior
  ): String = {

    lazy val deleteAndMoveOps =
      ops collect {
        case op: DataMigrationOp.Delete => op
        case op: DataMigrationOp.Move   => op
      }

    def gatherMessages(ops: Iterator[DataMigrationOp]): Iterator[String] =
      ops.map {
        case DataMigrationOp.Insert(parent, _, template, _, _) =>
          s"missing element with name `${template.name}` within `${parent.name}`"
        case DataMigrationOp.Delete(elem, _) =>
          s"extra element with name `${elem.name}` within `${elem.parentUnsafe.name}`"
        case DataMigrationOp.Move(delete, insert) =>
          s"moved element with name `${delete.elem.name}` from within `${delete.elem.parentUnsafe.name}` to within `${insert.template.name}`"
      }

    val messagesIt =
      dataMigrationBehavior match {
        case DataMigrationBehavior.HolesOnly if deleteAndMoveOps.nonEmpty =>
          gatherMessages(deleteAndMoveOps.iterator)
        case DataMigrationBehavior.Error =>
          gatherMessages(ops.iterator)
        case _ =>
          throw new IllegalArgumentException
      }

    val messages = messagesIt.mkString("- ", "\n- ", "\n")

    s"Simple data migration failed because the following issues were found in the data:\n\n$messages"
  }

  // This is used in `form-to-xbl.xsl`, see:
  // https://github.com/orbeon/orbeon-forms/issues/3829
  //@XPathFunction
  def iterateBinds(
    enclosingModelAbsoluteId : String,
    dataRootElem             : om.NodeInfo
  ): om.SequenceIterator = {

    val ops = new ContainingDocumentOps(inScopeContainingDocument, enclosingModelAbsoluteId)

    def processLevel(
      parents          : List[om.NodeInfo],
      binds            : Seq[StaticBind],
      path             : List[String]
    ): List[om.NodeInfo] = {

      def findOps(prevBindOpt: Option[StaticBind], bind: StaticBind, bindName: String): List[om.NodeInfo] =
        parents flatMap { parent =>

          val nestedElems =
            (parent / bindName).toList

          nestedElems ::: processLevel(
            parents = nestedElems,
            binds   = bind.childrenBinds,
            path    = bindName :: path
          )
        }

      scanBinds(ops)(binds, findOps)
    }

    ops.findFormBindsRoot.toList flatMap { bind =>
      processLevel(
        parents = List(dataRootElem),
        binds   = bind.childrenBinds,
        path    = Nil
      )
    }
  }

  // Merge two XML documents based on binds.
  // See https://github.com/orbeon/orbeon-forms/issues/4980
  // This doesn't handle attributes at all. This is probably ok for now because we don't have the use case
  // of being able to update file attachments metadata, in particular. But in the future we should support
  // that.
  def mergeXmlFromBindSchema(
    srcDocRootElem          : om.NodeInfo,
    dstDocRootElem          : om.NodeInfo,
    isElementReadonly       : om.NodeInfo => Boolean,
    ignoreBlankData         : Boolean,
    allowMissingElemInSource: Boolean
  )(
    formOps                 : FormOps
  ): (Int, Int) = {

    val templateIterationNamesToRootElems = formOps.templateIterationNamesToRootElems

    var allValuesCount = 0
    var setValuesCount = 0

    def processLevel(
      parentBind            : formOps.BindType,
      leftElem              : om.NodeInfo,
      rightElem             : om.NodeInfo,
      currentIgnoreBlankData: Boolean
    ): Unit = {

      formOps.bindChildren(parentBind) match {
        case Nil =>
          // Leaf node

          // Data can be copied if there are no nested elements. Specific case are:
          //
          // - section template content
          // - multiple attachment using a nested array (`<_>`)
          if (! rightElem.hasChildElement && ! leftElem.hasChildElement) {

            allValuesCount += 1

            val value = leftElem.getStringValue

            if ((! currentIgnoreBlankData || value.nonAllBlank) && ! isElementReadonly(rightElem)) {
              DataModel.setValue(rightElem, value, onError = r => throw new IllegalArgumentException(r.message))
              setValuesCount += 1
            }
          }

        case childrenBinds =>

          childrenBinds foreach { childBind =>

            formOps.bindNameOpt(childBind) foreach { bindName =>

              templateIterationNamesToRootElems.get(bindName) match {
                case Some(repeatTemplateInstanceRootElem) =>
                  // We are a repeated container element (that is, an iteration)

                  // Adjust iterations
                  val leftSize  = (leftElem / bindName).size
                  val rightSize = (rightElem / bindName).size

                  // Two different ways to handle new iterations:
                  //
                  // - `false`: insert repeat templates then recurse down and copy values only
                  // - `true`: copy incoming data for new iterations as is and don't recurse
                  //
                  // `true` would be more efficient, but there is a risk that unwanted attributes could be copied,
                  // in particular.
                  val CopyNewIterations = false

                  if (CopyNewIterations) {

                    if (leftSize > rightSize)
                      insert(
                        into   = List(rightElem),
                        after  = rightElem / *,
                        origin = leftElem / bindName drop rightSize
                      )

                    // Recurse into each iteration
                    (leftElem / bindName take rightSize).zip(rightElem / bindName) foreach { case (childLeft, childRight) =>
                      processLevel(
                        parentBind             = childBind,
                        leftElem               = childLeft,
                        rightElem              = childRight,
                        currentIgnoreBlankData = currentIgnoreBlankData
                      )
                    }

                  } else {

                    if (leftSize > rightSize)
                      insert(
                        into   = List(rightElem),
                        after  = rightElem / *,
                        origin = (1 to (leftSize - rightSize)).map(_ => repeatTemplateInstanceRootElem)
                      )

                    // Recurse into each iteration
                    (leftElem / bindName).zip(rightElem / bindName).zipWithIndex foreach { case ((childLeft, childRight), index) =>
                      processLevel(
                        parentBind             = childBind,
                        leftElem               = childLeft,
                        rightElem              = childRight,
                        currentIgnoreBlankData = if (index < rightSize) currentIgnoreBlankData else false // data in new iterations always wins
                      )
                    }
                  }
                case None =>
                  // We are a non-repeated container element: just recurse

                  leftElem firstChildOpt bindName match {
                    case Some(leftChildElem) =>
                      processLevel(
                        parentBind             = childBind,
                        leftElem               = leftChildElem,
                        rightElem              = (rightElem firstChildOpt bindName).getOrElse(throw new IllegalArgumentException(s"missing element in destination: `$bindName`")),
                        currentIgnoreBlankData = currentIgnoreBlankData
                      )
                    case None if ! allowMissingElemInSource =>
                      (leftElem firstChildOpt bindName).getOrElse(throw new IllegalArgumentException(s"missing element in source: `$bindName`"))
                    case None =>
                  }
              }
            }
          }
      }
    }

    formOps.findFormBindsRoot foreach { bind =>
      processLevel(
        parentBind             = bind,
        leftElem               = srcDocRootElem,
        rightElem              = dstDocRootElem,
        currentIgnoreBlankData = ignoreBlankData
      )
    }

    (allValuesCount, setValuesCount)
  }

  def diffSimilarXmlData[T](
    srcDocRootElem   : om.NodeInfo,
    dstDocRootElem   : om.NodeInfo,
    isElementReadonly: om.NodeInfo => Boolean,
    formOps          : FormOps
  )(
    mapBind          : formOps.BindType => T
  ): List[FormDiff[T]] = {

    val changes = ListBuffer.empty[FormDiff[T]]

    def processLevel(
      parentBind            : formOps.BindType,
      leftElem              : om.NodeInfo,
      rightElem             : om.NodeInfo
    ): Unit = {

      formOps.bindChildren(parentBind) match {
        case Nil =>
          // Leaf node

          if (! rightElem.hasChildElement && ! leftElem.hasChildElement) {
            val leftValue  = leftElem.getStringValue
            val rightValue = rightElem.getStringValue
            if (leftValue != rightValue)
              changes += FormDiff.ValueChanged(mapBind(parentBind), leftValue, rightValue)
          } else {
            // Composite leaf element (e.g. multiple attachments with `<_>` children, or `fr:wpaint` with `<image>`/`<annotation>`)
            val same =
              SaxonUtils.deepCompare(
                XPath.GlobalConfiguration,
                Iterator(leftElem),
                Iterator(rightElem),
                excludeWhitespaceTextNodes = false
              )
            if (! same)
              changes += FormDiff.ValueChangedWithoutValues(mapBind(parentBind))
          }

        case childrenBinds =>

          childrenBinds foreach { childBind =>

            formOps.bindNameOpt(childBind) foreach { bindName =>

              if (formOps.isRepeatIterationBind(childBind)) {
                // We are a repeated container element (that is, an iteration)

                // Adjust iterations
                val leftSize  = (leftElem / bindName).size
                val rightSize = (rightElem / bindName).size

                if (rightSize > leftSize)
                  changes += FormDiff.IterationAdded(mapBind(parentBind), rightSize - leftSize)
                else if (leftSize > rightSize)
                  changes += FormDiff.IterationRemoved(mapBind(parentBind), leftSize - rightSize)

                // Recurse into shared iterations
                (leftElem / bindName).zip(rightElem / bindName) foreach { case (childLeft, childRight) =>
                  processLevel(
                    parentBind = childBind,
                    leftElem   = childLeft,
                    rightElem  = childRight
                  )
                }
              } else {
                // We are a non-repeated container element: just recurse

                leftElem firstChildOpt bindName match {
                  case Some(leftChildElem) =>
                    rightElem firstChildOpt bindName match {
                      case Some(rightChildElem) =>
                        processLevel(
                          parentBind = childBind,
                          leftElem   = leftChildElem,
                          rightElem  = rightChildElem
                        )
                      case None =>
                        changes += FormDiff.ElementRemoved(mapBind(childBind))
                    }
                  case None =>
                    rightElem firstChildOpt bindName match {
                      case Some(_) =>
                        changes += FormDiff.ElementAdded(mapBind(childBind))
                      case None =>
                    }
                }
              }
            }
          }
      }
    }

    formOps.findFormBindsRoot foreach { bind =>
      processLevel(
        parentBind             = bind,
        leftElem               = srcDocRootElem,
        rightElem              = dstDocRootElem
      )
    }

    changes.toList
  }

  private object Private {

    val logger: log4s.Logger = LoggerFactory.createLogger("org.orbeon.fr.data-migration")

    val DataMigrationFeatureName  = "data-migration"
    val DataMigrationPropertyName = s"oxf.fr.detail.$DataMigrationFeatureName"

    def getConfiguredDataMigrationBehavior(xfcd: XFormsContainingDocument): DataMigrationBehavior = {

      implicit val formRunnerParams = FormRunnerParams()
      implicit val indentedLogger   = new IndentedLogger(logger)

      val behavior =
        if (frc.isFormBuilder || frc.isFormConfiguration) // case of Form Builder / Configuration itself, as well as form being edited within Form Builder
          DataMigrationBehavior.Disabled
        else
          fromMetadataAndPropertiesEvaluateAvt(
            xfcd,
            DataMigrationFeatureName,
            DataMigrationPropertyName
          )
          .flatMap(DataMigrationBehavior.withNameOption)
          .getOrElse(DataMigrationBehavior.Disabled)

      def isFeatureEnabled =
        xfcd.staticState.isPEFeatureEnabled(
          featureRequested = true,
          "Form Runner simple data migration"
        )

      if ((behavior == DataMigrationBehavior.Enabled || behavior == DataMigrationBehavior.HolesOnly) && ! isFeatureEnabled)
        DataMigrationBehavior.Error
      else
        behavior
    }

    def scanBinds[T](
      ops   : FormOps
    )(
      binds : Seq[ops.BindType],
      find  : (Option[ops.BindType], ops.BindType, String) => List[T]
    ): List[T] = {

      var result: List[T] = Nil

      binds.scanLeft(None: Option[ops.BindType]) { case (prevBindOpt, bind) =>
        ops.bindNameOpt(bind) foreach { bindName =>
          result = find(prevBindOpt, bind, bindName) ::: result
        }
        Some(bind)
      }

      result
    }

    def gatherMigrationOps(
      enclosingModelAbsoluteId : String,
      templateInstanceRootElem : om.NodeInfo,
      dataToMigrateRootElem    : om.NodeInfo
    )(implicit
      formOps                  : FormOps
    ): List[DataMigrationOp] = {

      val templateIterationNamesToRootElems = formOps.templateIterationNamesToRootElems

      // How this works:
      //
      // - The source of truth is the bind tree.
      // - We iterate binds from root to leaf.
      // - Repeated elements are identified by the existence of a template instance, so
      //   we don't need to look at the static tree of controls.
      // - Element templates are searched first in the form instance and then, as we enter
      //   repeats, the relevant template instances.
      // - We use the bind hierarchy to look for templates, instead of just searching for the first
      //   matching element, because the top-level instance can contain data from section templates,
      //   and those are not guaranteed to be unique. Se we could find an element template coming
      //   from section template data, which would be the wrong element template. By following binds,
      //   and taking paths from them, we avoid finding incorrect element templates in section template
      //   data.
      // - NOTE: We never need to identify a template for a repeat iteration, because repeat
      //   iterations are optional!

      def findElementTemplate(templateRootElem: om.NodeInfo, path: List[String]): Option[om.NodeInfo] =
        path.foldRight(Option(templateRootElem)) {
          case (_, None)          => None
          case (name, Some(node)) => node firstChildOpt name
        }

      // NOTE: We work with `List`, which is probably the most optimal thing. Tried with `Iterator` but
      // it is messy and harder to get right.
      def processLevel(
        parents          : List[om.NodeInfo],
        binds            : List[formOps.BindType], // use `List` to ensure eager evaluation
        templateRootElem : om.NodeInfo,
        path             : List[String],
        repeats          : List[String],
      ): List[DataMigrationOp.InsertOrDelete] = {

        val allBindNames = binds.flatMap(formOps.bindNameOpt).toSet

        def findOps(
          prevBindOpt: Option[formOps.BindType],
          bind       : formOps.BindType,
          bindName   : String
        ): List[DataMigrationOp.InsertOrDelete] =
          parents flatMap { parent =>
            (parent / bindName).toList match {
              case Nil =>
                // 2022-08-24: Don't create an `Insert` operation if, for some reason (error?) we can't find the
                // template. We were not making use of the `Insert` in that case anyway.
                findElementTemplate(templateRootElem, bindName :: path).toList.map { template =>
                  DataMigrationOp.Insert(
                    parentElem  = parent,
                    after       = prevBindOpt.flatMap(formOps.bindNameOpt),
                    template    = template,
                    repeats     = repeats,
                    bindPersist = formOps.bindPersist(bind)
                  )
                }
              case nodes =>

                // If we get a `Some(_)` it means that this bind is for a repeat iteration
                val newTemplateRootElem =
                  templateIterationNamesToRootElems.get(bindName)

                // Recurse
                processLevel(
                  parents          = nodes,
                  binds            = formOps.bindChildren(bind),
                  templateRootElem = newTemplateRootElem getOrElse templateRootElem,
                  path             = if (newTemplateRootElem.isDefined) Nil else bindName :: path,
                  repeats          = if (newTemplateRootElem.isDefined) bindName :: repeats else repeats,
                )
            }
          }

        // https://github.com/orbeon/orbeon-forms/issues/5041
        // Only delete if there are no nested binds, for backward compatibility first. But is this wrong? If we don't do
        // this, we will delete `<_>` for multiple attachments as well as the nested grids in section template data.
        // However, this probably also means that we'll not delete extra elements nested within other leaves.
        val deleteOps =
          if (binds.nonEmpty)
            parents / * filter (e => e.namespaceURI == "" && ! allBindNames(e.localname)) map { e =>
              DataMigrationOp.Delete(
                elem    = e,
                repeats = repeats
              )
            }
          else
            Nil

        deleteOps ++: scanBinds(formOps)(binds, findOps)
      } // end `processLevel`

      inferMoveOps(
        formOps.findFormBindsRoot.toList flatMap { bind =>
          processLevel(
            parents          = List(dataToMigrateRootElem),
            binds            = formOps.bindChildren(bind),
            templateRootElem = templateInstanceRootElem,
            path             = Nil,
            repeats          = Nil
          )
        }
      )
    }

    // From `Delete` and `Insert` operations, infer `Move` operations. Only handle moves of controls where both the
    // source AND the destination are not repeated, or are within the same repeat iteration, as it's unclear what should
    // happen in other cases.
    def inferMoveOps(migrationOps: List[DataMigrationOp.InsertOrDelete]): List[DataMigrationOp] = {

      import DataMigrationOp.*

      val moves = {

        def collectAncestry[Op <: InsertOrDelete : ClassTag](ops: List[DataMigrationOp]): Map[Ancestry, List[Op]] =
          (ops collect { case op: Op => (op.ancestry, op) })
            .groupBy(_._1) collect { case (ancestry, ops) => ancestry -> ops.map(_._2) }

        val deletesByAncestry: Map[Ancestry, List[Delete]] = collectAncestry[Delete](migrationOps)
        val insertsByAncestry: Map[Ancestry, List[Insert]] = collectAncestry[Insert](migrationOps)

        val commonAncestries: Set[Ancestry] =
          deletesByAncestry.keySet.intersect(insertsByAncestry.keySet)

        commonAncestries.toList flatMap { ancestry =>

          def collectSingleOps[Op <: InsertOrDelete](ops: List[Op]): Map[Option[NodeInfo], Op] =
            ops.groupBy(_.findClosestRepeatIteration) collect { case (nodeOpt, List(op)) => nodeOpt -> op }

          val deletesByIteration: Map[Option[NodeInfo], Delete] = collectSingleOps(deletesByAncestry(ancestry))
          val insertsByIteration: Map[Option[NodeInfo], Insert] = collectSingleOps(insertsByAncestry(ancestry))

          for {
            (nodeOpt, delete) <- deletesByIteration.toList
            insert            <- insertsByIteration.get(nodeOpt)
          } yield
            Move(delete, insert)
        }
      }

      val remainingOps =
        migrationOps filter (op => ! moves.exists(move => (op eq move.delete) || (op eq move.insert)))

      remainingOps ::: moves
    }

    def performMigrationOps(migrationOps: List[DataMigrationOp]): Unit =
      migrationOps foreach {
        case DataMigrationOp.Delete(elem, _) =>

          logger.debug(s"removing element `${elem.localname}` from `${elem.getParent.localname}`")
          delete(elem)

        case DataMigrationOp.Insert(parentElem, after, template, _, _) =>

          logger.debug(s"inserting element `${template.localname}` into `${parentElem.localname}` after `$after`")

          insert(
            into   = parentElem,
            after  = after.toList flatMap (parentElem / _),
            origin = template.toList
          )

        case DataMigrationOp.Move(DataMigrationOp.Delete(elem, _), DataMigrationOp.Insert(parentElem, after, _, _, _)) =>

          // TODO: Attributes on moved element should be compatible, somehow. For example, form author might have moved
          //  a form control, and then changed its control type. Ideally, we'd know if the types are compatible.

          logger.debug(s"moving element `${elem.localname}` into `${parentElem.localname}` after `$after`")

          delete(elem)

          insert(
            into   = parentElem,
            after  = after.toList flatMap (parentElem / _),
            origin = elem
          )
      }
  }
}

class ContainingDocumentOps(doc: XFormsContainingDocument, enclosingModelAbsoluteId: String) extends FormOps {

  type DocType = XFormsContainingDocument
  type BindType = StaticBind

  private val enclosingModel =
    doc.findObjectByEffectiveId(XFormsId.absoluteIdToEffectiveId(enclosingModelAbsoluteId)) flatMap
      (_.narrowTo[XFormsModel])                                                             getOrElse
      (throw new IllegalStateException)

  def findFormBindsRoot: Option[StaticBind] =
    enclosingModel.staticModel.bindsById.get(Names.FormBinds)

  def templateIterationNamesToRootElems: Map[String, om.NodeInfo] =
    (
      for {
        instance   <- enclosingModel.instancesIterator
        instanceId = instance.getId
        if frc.isTemplateId(instanceId)
      } yield
        instance.rootElement.localname -> instance.rootElement
    ).toMap

  def bindChildren(bind: StaticBind): List[StaticBind] =
    bind.childrenBinds

  def bindNameOpt(bind: StaticBind): Option[String] =
    bind.nameOpt

  def bindPersist(bind: StaticBind): Boolean =
    ! bind
      .customMipNameToXPathMIP
      .get(MipName.Custom(XMLNames.FRPersistQName))
      .flatMap(_.headOption)                                                // there should be at most one such MIP
      .map(_.compiledExpression.expression.getInternalExpression)
      .exists {
        case s: StringLiteral if s.getStringValue == false.toString => true // assumes expression is optimized
        case _ => false
      }
}
