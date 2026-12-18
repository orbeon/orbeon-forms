package org.orbeon.oxf.fr.persistence.relational

import cats.Eval
import org.orbeon.oxf.fr.FormRunnerParams.AppFormVersion
import org.orbeon.oxf.fr.datamigration.PathElem
import org.orbeon.oxf.fr.persistence.relational.FormStorageDetails.IndexInfo
import org.orbeon.oxf.fr.persistence.relational.index.Index.matchForControl
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*

import scala.xml.Elem


sealed trait StageHeader
object StageHeader {

  case object Unspecified                extends StageHeader
  case class  Specific    (name: String) extends StageHeader

  val HeaderName      = "Orbeon-Workflow-Stage"
  val HeaderNameLower = HeaderName.toLowerCase
}

// Only keep the information needed, also avoiding pointing to underlying `NodeInfo`
case class FormStorageDetails(
  encryptedControlsPaths : Eval[List[List[PathElem]]],
  indexedControlsXPaths  : Eval[IndexInfo],
  maskedInputMasksByPath : Eval[Map[String, String]],
  isSingleton            : Boolean
) {
  def maskedInputMasks: List[String] =
    maskedInputMasksByPath.value.values.toList.distinct
}

object FormStorageDetails {
  type IndexInfo = Map[String, IndexedDatatype] // should be top-level with Scala 3
}

sealed trait IndexedDatatype
object IndexedDatatype {

  case object Text    extends IndexedDatatype
  case object Decimal extends IndexedDatatype

  private val DecimalLocalNames: Set[String] = Set(
    "decimal",
    "integer",
    "int",
    "long",
    "short",
    "byte",
    "nonNegativeInteger",
    "positiveInteger",
    "nonPositiveInteger",
    "negativeInteger",
    "unsignedLong",
    "unsignedInt",
    "unsignedShort",
    "unsignedByte"
  )

  def fromXsType(xsType: String): IndexedDatatype =
    if (xsType.splitTo[List](":").lastOption.exists(DecimalLocalNames))
      Decimal
    else
      Text
}

sealed trait WhatToReindex
object WhatToReindex {
  case object AllData                                                               extends WhatToReindex
  case class  DataForDocumentId(documentId: String, appFormVersion: AppFormVersion) extends WhatToReindex
  case class  DataForForm(appFormVersion: AppFormVersion)                           extends WhatToReindex
}

case class SummarySettings(
  show          : Boolean,
  search        : Boolean,
  edit          : Boolean,
  editProcess   : Option[String],
  sortDirection : Option[String]
)

case class SearchableValues(
  controls       : Seq[IndexedControl],
  createdBy      : Seq[String],
  lastModifiedBy : Seq[String],
  workflowStage  : Seq[String]
) {
  def toXML: NodeInfo =
    <searchable-values>{
      controls.map(_.toXML) ++
        <created-by>{createdBy.map(value => <value>{value}</value>)}</created-by> ++
        <last-modified-by>{lastModifiedBy.map(value => <value>{value}</value>)}</last-modified-by> ++
        <workflow-stage>{workflowStage.map(value => <value>{value}</value>)}</workflow-stage>
    }</searchable-values>
}

case class IndexedControl(
  name               : String,
  xpath              : String,
  xsType             : String,
  control            : String,
  summarySettings    : SummarySettings,
  staticallyRequired : Boolean,
  htmlLabel          : Boolean,
  resources          : List[(String, NodeInfo)],
  controlElem        : Option[NodeInfo] = None,
  sectionNameOpt     : Option[String]   = None
) {
  def toXML: Elem =
    <query
      name={name}
      path={xpath}
      type={xsType}
      control={control}
      summary-show={summarySettings.show.toString}
      summary-search={summarySettings.search.toString}
      summary-edit={summarySettings.edit.toString}
      summary-edit-process={summarySettings.editProcess.getOrElse("")}
      summary-sort-direction={summarySettings.sortDirection.orNull}
      statically-required={staticallyRequired.toString}
      match={matchForControl(control)}
      html-label={htmlLabel.toString}>{
      for ((lang, resourceHolder) <- resources)
        yield
          <resources lang={lang}>{
            val labelElemOpt =
              resourceHolder elemValueOpt "label" map { label =>
                  if (htmlLabel)
                    <label mediatype="text/html">{label}</label>
                  else
                    <label>{label}</label>
                }

            val itemElems = (resourceHolder descendant "item").filter(i => (i / "value").nonEmpty).map { item =>
              <item>{
                <label>{item elemValue "label"}</label>
                <value>{item elemValue "value"}</value>
              }</item>
            }

            labelElemOpt.toList ++ itemElems
          }</resources>
    }</query>
}