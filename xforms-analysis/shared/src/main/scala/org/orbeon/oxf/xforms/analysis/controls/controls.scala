package org.orbeon.oxf.xforms.analysis.controls

import org.orbeon.dom.{Element, QName}
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.xforms.analysis.{ElementAnalysis, SingleItemBinding, WithChildrenTrait}
import org.orbeon.oxf.xforms.event.XFormsEvents.*
import org.orbeon.oxf.xforms.itemset.Itemset
import org.orbeon.xforms.EventNames
import org.orbeon.xforms.XFormsNames.*
import org.orbeon.xforms.xbl.Scope
import org.orbeon.xml.NamespaceMapping


abstract class CoreControl(
  index            : Int,
  elem             : Element,
  parent           : Option[ElementAnalysis],
  preceding        : Option[ElementAnalysis],
  staticId         : String,
  prefixedId       : String,
  namespaceMapping : NamespaceMapping,
  scope            : Scope,
  containerScope   : Scope
) extends ElementAnalysis(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope)
     with ViewTrait
     with StaticLHHASupport {
  override def allowMinimalLabelHint: Boolean = false
}

abstract class ValueControl(
  index            : Int,
  elem             : Element,
  parent           : Option[ElementAnalysis],
  preceding        : Option[ElementAnalysis],
  staticId         : String,
  prefixedId       : String,
  namespaceMapping : NamespaceMapping,
  scope            : Scope,
  containerScope   : Scope
) extends CoreControl(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope)
     with ValueTrait
     with WithChildrenTrait
     with FormatTrait

class InputValueControl(
  index            : Int,
  elem             : Element,
  parent           : Option[ElementAnalysis],
  preceding        : Option[ElementAnalysis],
  staticId         : String,
  prefixedId       : String,
  namespaceMapping : NamespaceMapping,
  scope            : Scope,
  containerScope   : Scope
) extends ValueControl(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope)
     with RequiredSingleNode {
  override protected def externalEventsDef: Set[String] = super.externalEventsDef ++ InputValueControl.ExternalEvents
  override val externalEvents = externalEventsDef
}

private object InputValueControl {
  val ExternalEvents: Set[String] =
    TriggerControl.ExternalEvents + EventNames.XXFormsValue
}

class SelectionControl(
  index                : Int,
  elem                 : Element,
  parent               : Option[ElementAnalysis],
  preceding            : Option[ElementAnalysis],
  staticId             : String,
  prefixedId           : String,
  namespaceMapping     : NamespaceMapping,
  scope                : Scope,
  containerScope       : Scope
)(
  val staticItemset    : Option[Itemset],
  val singleItemItemset: Boolean,
  val useCopy          : Boolean,
  val mustEncodeValues : Option[Boolean]
) extends InputValueControl(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope)
     with SelectionControlTrait {

  override protected val allowedExtensionAttributes = (! isMultiple && isFull set XXFORMS_GROUP_QNAME) + XXFORMS_TITLE_QNAME
}

class TriggerControl(
  index            : Int,
  elem             : Element,
  parent           : Option[ElementAnalysis],
  preceding        : Option[ElementAnalysis],
  staticId         : String,
  prefixedId       : String,
  namespaceMapping : NamespaceMapping,
  scope            : Scope,
  containerScope   : Scope
) extends CoreControl(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope)
     with OptionalSingleNode
     with TriggerAppearanceTrait
     with WithChildrenTrait {
  override protected def externalEventsDef: Set[String] = super.externalEventsDef ++ TriggerControl.ExternalEvents
  override val externalEvents              = externalEventsDef

  override protected val allowedExtensionAttributes = appearances(XFORMS_MINIMAL_APPEARANCE_QNAME) set XXFORMS_TITLE_QNAME
}

private object TriggerControl {
  val ExternalEvents: Set[String] =
    Set(
      XFORMS_FOCUS,
      XXFORMS_BLUR,
      XFORMS_HELP,
      DOM_ACTIVATE
    )
}

trait WithFileMetadata extends ElementAnalysis{
  self: ElementAnalysis =>

  val mediatypeBinding    : Option[SingleItemBinding]
  val filenameBinding     : Option[SingleItemBinding]
  val sizeBinding         : Option[SingleItemBinding]
  val hashAlgorithmBinding: Option[SingleItemBinding]
  val hashValueBinding    : Option[SingleItemBinding]
}

class UploadControl(
  index            : Int,
  elem             : Element,
  parent           : Option[ElementAnalysis],
  preceding        : Option[ElementAnalysis],
  staticId         : String,
  prefixedId       : String,
  namespaceMapping : NamespaceMapping,
  scope            : Scope,
  containerScope   : Scope
)(
  val multiple            : Boolean,
  val mediatypeBinding    : Option[SingleItemBinding],
  val filenameBinding     : Option[SingleItemBinding],
  val sizeBinding         : Option[SingleItemBinding],
  val hashAlgorithmBinding: Option[SingleItemBinding],
  val hashValueBinding    : Option[SingleItemBinding],
) extends InputValueControl(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope) with WithFileMetadata {

  override protected def externalEventsDef: Set[String] = super.externalEventsDef ++ UploadControl.ExternalEvents
  override val externalEvents = externalEventsDef

  override protected def allowedExtensionAttributes: Set[QName] = UploadControl.AllowedExtensionAttributes
}

private object UploadControl {

  // NOTE: `xxforms-upload-done` is a trusted server event so doesn't need to be listed here
  val ExternalEvents: Set[String] =
    Set(
      XFORMS_SELECT,
      EventNames.XXFormsUploadStart,
      EventNames.XXFormsUploadProgress,
      EventNames.XXFormsUploadCancel,
      EventNames.XXFormsUploadError
    )

  val AllowedExtensionAttributes: Set[QName] =
    Set(
      ACCEPT_QNAME,
      MEDIATYPE_QNAME,
      XXFORMS_TITLE_QNAME
    )
}

class InputControl(
  index            : Int,
  elem             : Element,
  parent           : Option[ElementAnalysis],
  preceding        : Option[ElementAnalysis],
  staticId         : String,
  prefixedId       : String,
  namespaceMapping : NamespaceMapping,
  scope            : Scope,
  containerScope   : Scope
) extends InputValueControl(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope) {
  override def allowMinimalLabelHint: Boolean = true
  override protected def allowedExtensionAttributes: Set[QName] = InputControl.AllowedExtensionAttributes
}

private object InputControl {
  val AllowedExtensionAttributes: Set[QName] =
    Set(
      XXFORMS_SIZE_QNAME,
      XXFORMS_MAXLENGTH_QNAME,
      XXFORMS_AUTOCOMPLETE_QNAME,
      XXFORMS_ARIA_DESCRIBEDBY_QNAME,
      XXFORMS_TITLE_QNAME,
      XXFORMS_PATTERN_QNAME,
    )
}

class SecretControl(
  index            : Int,
  elem             : Element,
  parent           : Option[ElementAnalysis],
  preceding        : Option[ElementAnalysis],
  staticId         : String,
  prefixedId       : String,
  namespaceMapping : NamespaceMapping,
  scope            : Scope,
  containerScope   : Scope
) extends InputValueControl(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope) {
  override def allowMinimalLabelHint: Boolean = true
  override protected def allowedExtensionAttributes: Set[QName] = SecretControl.AllowedExtensionAttributes
}

private object SecretControl {
  val AllowedExtensionAttributes: Set[QName] =
    Set(
      XXFORMS_SIZE_QNAME,
      XXFORMS_MAXLENGTH_QNAME,
      XXFORMS_AUTOCOMPLETE_QNAME
    )
}

class TextareaControl(
  index            : Int,
  elem             : Element,
  parent           : Option[ElementAnalysis],
  preceding        : Option[ElementAnalysis],
  staticId         : String,
  prefixedId       : String,
  namespaceMapping : NamespaceMapping,
  scope            : Scope,
  containerScope   : Scope
) extends InputValueControl(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope) {
  override def allowMinimalLabelHint: Boolean = true
  override protected def allowedExtensionAttributes: Set[QName] = TextareaControl.AllowedExtensionAttributes
}

private object TextareaControl {
  val AllowedExtensionAttributes: Set[QName] =
    Set(
      XXFORMS_MAXLENGTH_QNAME,
      XXFORMS_COLS_QNAME,
      XXFORMS_ROWS_QNAME
    )
}

class SwitchControl(
  index            : Int,
  elem             : Element,
  parent           : Option[ElementAnalysis],
  preceding        : Option[ElementAnalysis],
  staticId         : String,
  prefixedId       : String,
  namespaceMapping : NamespaceMapping,
  scope            : Scope,
  containerScope   : Scope
) extends ContainerControl(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope)
     with OptionalSingleNode
     with StaticLHHASupport
     with AppearanceTrait {

  override def allowMinimalLabelHint: Boolean = false

  val caseref           = attributeValueOpt(CASEREF_QNAME)
  val hasFullUpdate     = attributeValueOpt(XXFORMS_UPDATE_QNAME).contains(XFORMS_FULL_UPDATE)

  override protected def synthesizedUnprefixedAttributeValue(local: String): String =
    if (local == "caseref") caseref.orNull else super.synthesizedUnprefixedAttributeValue(local)

  override protected def extraSynthesizedAttributes: List[(QName, String)] =
    super.extraSynthesizedAttributes      :::
      caseref.map(CASEREF_QNAME -> _).toList :::
      (if (hasFullUpdate) List(XXFORMS_UPDATE_QNAME -> XFORMS_FULL_UPDATE) else Nil)

  override protected def isPrunedAttribute(attQName: QName): Boolean =
    super.isPrunedAttribute(attQName) || attQName == CASEREF_QNAME || attQName == XXFORMS_UPDATE_QNAME

  lazy val caseControls = children collect { case c: CaseControl => c }
  lazy val caseIds      = caseControls map (_.staticId) toSet
}

class CaseControl(
  index               : Int,
  elem                : Element,
  parent              : Option[ElementAnalysis],
  preceding           : Option[ElementAnalysis],
  staticId            : String,
  prefixedId          : String,
  namespaceMapping    : NamespaceMapping,
  scope               : Scope,
  containerScope      : Scope,
  val valueExpression : Option[String],
  val valueLiteral    : Option[String]
) extends ContainerControl(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope)
     with OptionalSingleNode
     with StaticLHHASupport {

  override def allowMinimalLabelHint: Boolean = false

  val selected: Option[String] = attributeValueOpt(SELECTED_QNAME)

  override protected def synthesizedUnprefixedAttributeValue(local: String): String =
    if (local == "selected") selected.orNull else super.synthesizedUnprefixedAttributeValue(local)

  override protected def extraSynthesizedAttributes: List[(QName, String)] =
    super.extraSynthesizedAttributes ::: selected.map(SELECTED_QNAME -> _).toList

  override protected def isPrunedAttribute(attQName: QName): Boolean =
    super.isPrunedAttribute(attQName) || attQName == SELECTED_QNAME
}

class GroupControl(
  index            : Int,
  elem             : Element,
  parent           : Option[ElementAnalysis],
  preceding        : Option[ElementAnalysis],
  staticId         : String,
  prefixedId       : String,
  namespaceMapping : NamespaceMapping,
  scope            : Scope,
  containerScope   : Scope
) extends ContainerControl(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope)
     with OptionalSingleNode
     with StaticLHHASupport {

  override def allowMinimalLabelHint: Boolean = false

  // Extension attributes depend on the name of the element
  override protected val allowedExtensionAttributes: Set[QName] =
    elementQName match {
      case Some(elementQName) if Set("td", "th")(elementQName.localName) =>
        Set(QName("rowspan"), QName("colspan"))
      case Some(elementQName) if elementQName.localName == "input" =>
        Set(QName("autocomplete"), QName("placeholder"), QName("pattern"), QName("min"), QName("max"), QName("step"), QName("minlength"), QName("maxlength"))
      case _ =>
        Set.empty
    }

  override val externalEvents = super.externalEvents + DOM_ACTIVATE
}

class DialogControl(
  index            : Int,
  elem             : Element,
  parent           : Option[ElementAnalysis],
  preceding        : Option[ElementAnalysis],
  staticId         : String,
  prefixedId       : String,
  namespaceMapping : NamespaceMapping,
  scope            : Scope,
  containerScope   : Scope
) extends ContainerControl(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope)
   with OptionalSingleNode
   with StaticLHHASupport {

  override def allowMinimalLabelHint: Boolean = false

  override protected val allowedExtensionAttributes: Set[QName] = Set(CLOSE_QNAME)

  override val externalEvents =
    super.externalEvents + XXFORMS_DIALOG_CLOSE // allow xxforms-dialog-close
}

class PropertyControl(
  index            : Int,
  elem             : Element,
  parent           : Option[ElementAnalysis],
  preceding        : Option[ElementAnalysis],
  staticId         : String,
  prefixedId       : String,
  namespaceMapping : NamespaceMapping,
  scope            : Scope,
  containerScope   : Scope
) extends ElementAnalysis(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope) {
  val constantValueOpt: Option[String] =
    if (VariableAnalysis.valueOrSelectAttribute(elem).isEmpty)
      Option(elem.getStringValue).filter(_.nonEmpty)
    else
      None
}

class HeaderControl(
  index            : Int,
  elem             : Element,
  parent           : Option[ElementAnalysis],
  preceding        : Option[ElementAnalysis],
  staticId         : String,
  prefixedId       : String,
  namespaceMapping : NamespaceMapping,
  scope            : Scope,
  containerScope   : Scope
) extends ElementAnalysis(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope)
     with WithChildrenTrait

class NestedNameOrValueControl(
  index                    : Int,
  elem                     : Element,
  parent                   : Option[ElementAnalysis],
  preceding                : Option[ElementAnalysis],
  staticId                 : String,
  prefixedId               : String,
  namespaceMapping         : NamespaceMapping,
  scope                    : Scope,
  containerScope           : Scope,
  val expressionOrConstant : Either[String, String],
) extends ElementAnalysis(index, elem, parent, preceding, staticId, prefixedId, namespaceMapping, scope, containerScope)
     with OptionalSingleNode
     with WithExpressionOrConstantTrait
