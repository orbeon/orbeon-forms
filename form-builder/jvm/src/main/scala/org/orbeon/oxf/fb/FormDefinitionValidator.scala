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

import java.text.MessageFormat
import java.time.OffsetDateTime
import enumeratum.EnumEntry.{Hyphencase, Lowercase}
import enumeratum.*
import org.orbeon.dom.QName
import org.orbeon.oxf.common.{Version, VersionSupport}
import org.orbeon.oxf.fb.XMLNames.*
import org.orbeon.oxf.fr.FormRunnerCommon.frc
import org.orbeon.oxf.fr.SimpleDataMigration.DataMigrationBehavior
import org.orbeon.oxf.fr.XMLNames.*
import org.orbeon.oxf.fr.permission.*
import org.orbeon.oxf.fr.process.{ProcessEditorParams, ProcessEditorUI, ProcessInterpreter, ProcessParser, SimpleProcessCommon}
import org.orbeon.oxf.fr.process.ProcessEditorParams.*
import org.orbeon.oxf.fr.process.ProcessParser.{ActionNode, ConditionNode, ExprNode, GroupNode}
import org.orbeon.oxf.fr.{AppForm, ButtonsEditorUI, FormRunner, FormRunnerAllowedExternalUrls, FormRunnerAllowedFunctions, FormRunnerAllowedInternalPaths, FormRunnerAllowedProcesses, FormRunnerDatabaseServiceAccess, FormRunnerDocContext, Names, NodeInfoCell, SchemaOps}
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{AllowedExternalUrls, CoreCrossPlatformSupport, IndentedLogger, LoggerFactory, XPath, XPathCache}
import org.orbeon.oxf.xforms.action.XFormsAPI.inScopeContainingDocumentOpt
import org.orbeon.oxf.xforms.analysis.model.DependencyAnalyzer
import org.orbeon.oxf.xforms.analysis.model.DependencyAnalyzer.BindNode
import org.orbeon.oxf.xforms.model.XFormsModelSchemaValidator
import org.orbeon.oxf.xforms.xbl.{BindingDescriptor, BindingIndex, BindingLoader, GlobalBindingIndex}
import org.orbeon.oxf.xml.dom.Converter.*
import org.orbeon.oxf.xml.{SaxonUtils, ShareableXPathStaticContext, TransformerUtils, WhitelistedFunctionLibrary, XMLConstants}
import org.orbeon.saxon.expr.{Expression, Literal, StringLiteral}
import org.orbeon.saxon.functions.FunctionLibrary
import org.orbeon.saxon.om.{NodeInfo, StructuredQName}
import org.orbeon.saxon.value.BooleanValue
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.{URIQualifiedName, *}
import org.orbeon.xforms.XFormsNames
import org.orbeon.xforms.XFormsNames.*
import org.orbeon.xml.NamespaceMapping
import org.xml.sax.helpers.AttributesImpl

import scala.collection.immutable
import scala.util.control.NonFatal
import scala.util.{Failure, Success, Try}


sealed trait ValidationSeverity extends EnumEntry with Lowercase

object ValidationSeverity extends Enum[ValidationSeverity] {

  val values: immutable.IndexedSeq[ValidationSeverity] = findValues

  case object Error   extends ValidationSeverity
  case object Warning extends ValidationSeverity
  case object Info    extends ValidationSeverity
}

sealed trait DataCompatibilityStatus extends EnumEntry with Hyphencase

object DataCompatibilityStatus extends Enum[DataCompatibilityStatus] {

  val values: immutable.IndexedSeq[DataCompatibilityStatus] = findValues

  case object Compatible           extends DataCompatibilityStatus
  case object MigrationEnabled     extends DataCompatibilityStatus
  case object MigrationDataLoss    extends DataCompatibilityStatus
  case object MigrationDisabled    extends DataCompatibilityStatus
  case object MigrationUnavailable extends DataCompatibilityStatus
  case object Incompatible         extends DataCompatibilityStatus
}

sealed trait BindStorageKind extends EnumEntry with Hyphencase

object BindStorageKind extends Enum[BindStorageKind] {

  val values: immutable.IndexedSeq[BindStorageKind] = findValues

  case object Container          extends BindStorageKind
  case object ScalarValue        extends BindStorageKind
  case object SingleAttachment   extends BindStorageKind
  case object MultipleAttachment extends BindStorageKind
}

sealed trait ValidationIssue {
  def severity   : ValidationSeverity
  def blocking   : Boolean
  def code       : String
  def controlName: Option[String]
}

object ValidationIssue {

  case class CircularDependency(
    mipName     : String,
    controlNames: List[String]
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Error
    val blocking   : Boolean            = true
    val code       : String             = s"circular-dependency-$mipName"
    val controlName: Option[String]     = controlNames.headOption
  }

  case class InvalidXPathExpression(
    controlName: Option[String],
    location   : String,
    expression : String
  ) extends ValidationIssue {
    val severity: ValidationSeverity = ValidationSeverity.Error
    val blocking: Boolean            = false
    val code    : String             = "invalid-xpath"
  }

  case class DisallowedXPathFunction(
    controlName : Option[String],
    location    : String,
    functionName: String
  ) extends ValidationIssue {
    val severity: ValidationSeverity = ValidationSeverity.Error
    val blocking: Boolean            = false
    val code    : String             = "disallowed-xpath-function"
  }

  case class UnresolvedVariableReference(
    controlName : Option[String],
    location    : String,
    variableName: String
  ) extends ValidationIssue {
    val severity: ValidationSeverity = ValidationSeverity.Error
    val blocking: Boolean            = false
    val code    : String             = "unresolved-variable"
  }

  case class UnresolvedControlReference(
    controlName          : Option[String],
    location             : String,
    referencedControlName: String
  ) extends ValidationIssue {
    val severity: ValidationSeverity = ValidationSeverity.Error
    val blocking: Boolean            = false
    val code    : String             = "unresolved-control"
  }

  case class TokenWithoutPermissions(
    controlName      : Option[String],
    location         : String,
    mode             : String,
    missingOperations: Set[Operation]
  ) extends ValidationIssue {
    val severity: ValidationSeverity = ValidationSeverity.Warning
    val blocking: Boolean            = false
    val code    : String             = "token-without-permissions"
  }

  case class ContainerRepeatStatusChanged(
    containerName: String,
    wasRepeated  : Boolean,
    isRepeated   : Boolean
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "container-repeat-changed"
    val controlName: Option[String]     = Some(containerName)
  }

  case class ContainerRepeatAncestryChanged(
    containerName: String,
    fromRepeats  : List[String],
    toRepeats    : List[String]
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "container-repeat-ancestry-changed"
    val controlName: Option[String]     = Some(containerName)
  }

  case class ControlRepeatAncestryChanged(
    controlNameValue: String,
    fromRepeats     : List[String],
    toRepeats       : List[String]
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "control-repeat-ancestry-changed"
    val controlName: Option[String]     = Some(controlNameValue)
  }

  case class ControlStorageKindChanged(
    controlNameValue: String,
    fromKind        : BindStorageKind,
    toKind          : BindStorageKind
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "control-storage-kind-changed"
    val controlName: Option[String]     = Some(controlNameValue)
  }

  case class IncompatibleDatatypeChange(
    controlNameValue: String,
    fromDatatype    : String,
    toDatatype      : String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "incompatible-datatype-change"
    val controlName: Option[String]     = Some(controlNameValue)
  }

  case class SectionTemplateBindingMissing(
    sectionName : String,
    templateName: String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "section-template-binding-missing"
    val controlName: Option[String]     = Some(sectionName)
  }

  case class DataMigrationInfo(
    addedNames: List[String],
    movedNames: List[String]
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Info
    val blocking   : Boolean            = false
    val code       : String             = "data-migration-info"
    val controlName: Option[String]     = None
  }

  case class DataMigrationDataLoss(
    addedNames  : List[String],
    removedNames: List[String],
    movedNames  : List[String]
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "data-migration-data-loss"
    val controlName: Option[String]     = None
  }

  case class DataMigrationRequired(
    addedNames  : List[String],
    removedNames: List[String],
    movedNames  : List[String]
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "data-migration-required"
    val controlName: Option[String]     = None
  }

  case class StructuralValidationError(
    message         : String,
    code            : String             = "structural-error",
    controlName     : Option[String]     = None,
    severity        : ValidationSeverity = ValidationSeverity.Error,
    blocking        : Boolean            = true
  ) extends ValidationIssue

  case class InvalidProcess(
    processName: String,
    details    : String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Error
    val blocking   : Boolean            = false
    val code       : String             = "invalid-process"
    val controlName: Option[String]     = None
  }

  case class UnresolvedSchemaType(
    controlNameValue: String,
    schemaType      : String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Error
    val blocking   : Boolean            = false
    val code       : String             = "unresolved-schema-type"
    val controlName: Option[String]     = Some(controlNameValue)
  }

  case class UnresolvedValidationReference(
    controlName : Option[String],
    validationId: String
  ) extends ValidationIssue {
    val severity: ValidationSeverity = ValidationSeverity.Error
    val blocking: Boolean            = false
    val code    : String             = "unresolved-validation"
  }

  case class UnresolvedSeparateLabelTarget(
    controlName: Option[String],
    targetId   : String
  ) extends ValidationIssue {
    val severity: ValidationSeverity = ValidationSeverity.Error
    val blocking: Boolean            = false
    val code    : String             = "unresolved-separate-label"
  }

  case class DuplicateControlLabel(
    controlNameValue: String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "duplicate-control-label"
    val controlName: Option[String]     = Some(controlNameValue)
  }

  case class UnresolvedActionReference(
    listenerDesc: String,
    actionName  : String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Error
    val blocking   : Boolean            = false
    val code       : String             = "unresolved-action"
    val controlName: Option[String]     = None
  }

  case class UnresolvedServiceReference(
    actionName : String,
    serviceName: String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Error
    val blocking   : Boolean            = false
    val code       : String             = "unresolved-service"
    val controlName: Option[String]     = None
  }

  case class DatabaseServicesDisabled(
    serviceName: String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Error
    val blocking   : Boolean            = false
    val code       : String             = "database-services-disabled"
    val controlName: Option[String]     = None
  }

  case class DisallowedDatabaseServiceDatasource(
    serviceName: String,
    datasource : String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Error
    val blocking   : Boolean            = false
    val code       : String             = "disallowed-database-service-datasource"
    val controlName: Option[String]     = None
  }

  case class DisallowedHttpServiceUrl(
    targetName    : String,
    resource      : String,
    controlNameOpt: Option[String] = None
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Error
    val blocking   : Boolean            = false
    val code       : String             = "disallowed-http-service-url"
    val controlName: Option[String]     = controlNameOpt
  }

  case class DisallowedProcessCall(
    targetName : String,
    processName: String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Error
    val blocking   : Boolean            = false
    val code       : String             = "disallowed-process-call"
    val controlName: Option[String]     = None
  }

  case class InvalidXmlSchema(
    details: String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Error
    val blocking   : Boolean            = false
    val code       : String             = "invalid-xml-schema"
    val controlName: Option[String]     = None
  }

  case class InvalidPermissions(
    details: String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Error
    val blocking   : Boolean            = false
    val code       : String             = "invalid-permissions"
    val controlName: Option[String]     = None
  }

  case class UnknownDetailButton(
    barName   : String,
    buttonName: String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "unknown-detail-button"
    val controlName: Option[String]     = None
  }

  case class UnresolvedTemplateParam(
    location : String,
    paramName: String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "unresolved-template-param"
    val controlName: Option[String]     = None
  }

  case class InvalidMetadataValue(
    elementName: String,
    value      : String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "invalid-metadata-value"
    val controlName: Option[String]     = None
  }

  case class OrphanBind(
    bindName: String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "orphan-bind"
    val controlName: Option[String]     = Some(bindName)
  }

  case class OrphanDataHolder(
    holderName: String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "orphan-data-holder"
    val controlName: Option[String]     = Some(holderName)
  }

  case class OrphanResourceHolder(
    holderName: String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "orphan-resource-holder"
    val controlName: Option[String]     = Some(holderName)
  }

  case class MissingResourceSubElement(
    controlNameValue: String,
    subElementName  : String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "missing-resource-subelement"
    val controlName: Option[String]     = Some(controlNameValue)
  }

  case class IncompatibleControlAppearance(
    controlNameValue: String,
    appearance      : String,
    mediatype       : String
  ) extends ValidationIssue {
    val severity   : ValidationSeverity = ValidationSeverity.Warning
    val blocking   : Boolean            = false
    val code       : String             = "incompatible-control-appearance"
    val controlName: Option[String]     = Some(controlNameValue)
  }
}

object FormDefinitionValidator {

  implicit private val Logger: IndentedLogger =
    new IndentedLogger(LoggerFactory.createLogger(FormDefinitionValidator.getClass))

  val ValidationSeverity     : org.orbeon.oxf.fb.ValidationSeverity.type      = org.orbeon.oxf.fb.ValidationSeverity
  val DataCompatibilityStatus: org.orbeon.oxf.fb.DataCompatibilityStatus.type = org.orbeon.oxf.fb.DataCompatibilityStatus
  val BindStorageKind        : org.orbeon.oxf.fb.BindStorageKind.type         = org.orbeon.oxf.fb.BindStorageKind
  val ValidationIssue        : org.orbeon.oxf.fb.ValidationIssue.type         = org.orbeon.oxf.fb.ValidationIssue
  import ValidationIssue.*

  private val ParamElemTest      : Test = "param"       || (FR -> "param")
  private val NameElemTest       : Test = "name"        || (FR -> "name")
  private val ControlNameElemTest: Test = "controlName" || (FR -> "controlName")
  private val ExprElemTest       : Test = "expr"        || (FR -> "expr")
  private val TokenElemTest      : Test = "token"       || (FR -> "token")
  private val TypeElemTest       : Test = "type"        || (FR -> "type")

  private val FRControlStringValueName = new StructuredQName(FRPrefix, FR, "control-string-value")
  private val FRControlTypedValueName  = new StructuredQName(FRPrefix, FR, "control-typed-value")
  private val FRFormRunnerLinkName     = new StructuredQName(FRPrefix, FR, "form-runner-link")

  private val StandardVariableNames: Set[String] = Set(
    "form-resources",
    "fr-resources",
    "fr-mode",
    "fr-lang",
    "fr-search-value",
    "fr-search-page"
  )

  private val LegacyActionExpressionVarNames: Set[String] = Set(
    "control-value",
    "response-items",
    "item-label",
    "item-value",
    "item-hint"
  )

  private val BindFormulaAttTest: Test =
    FormulaTest                       ||
    XFormsNames.CONSTRAINT_QNAME      ||
    XFormsNames.XXFORMS_DEFAULT_QNAME ||
    QName("default")                  ||
    XFormsNames.RELEVANT_QNAME        ||
    XFormsNames.CALCULATE_QNAME       ||
    XFormsNames.READONLY_QNAME

  private val NestedBindFormulaElemTest: Test =
    FBConstraintTest     ||
    XFConstraintTest     ||
    FBRequiredTest       ||
    XFRequiredTest       ||
    FBRelevantTest       ||
    (XF -> "relevant")   ||
    FBReadonlyTest       ||
    (XF -> "readonly")   ||
    FBCalculateTest      ||
    (XF -> "calculate")  ||
    FBDefaultTest        ||
    (XXF -> "default")

  private val ServiceSubmissionTest: Test =
    FBSubmissionTest || (XF -> "submission")

  private val ModelVarTest: Test =
    (XF -> "var") || (XF -> "variable") || (XXF -> "var") || (XXF -> "variable")

  private val LhhaResourceElemTest: Test =
    XFLabelTest                 ||
    XFHintTest                  ||
    XFHelpTest                  ||
    XFAlertTest                 ||
    FRTextQName                 ||
    FRShortLabelQName           ||
    FRIterationLabelQName       ||
    FRAddIterationLabelQName    ||
    FRRemoveIterationLabelQName

  private val StaticItemsetChildElemTest: Test =
    XFLabelTest || XFValueTest || XFHintTest

  private val ResourcePointerElemTest: Test =
    LhhaResourceElemTest ||
    XFItemsetTest

  private val StandardAlertRef               = "$fr-resources/detail/labels/alert"
  private val LhhaFormResourceRefRegex       = """^\$form-resources/([^/]+)/([a-z-]+)$""".r
  private val AlertFormResourceRefRegex      = """^\$form-resources/([^/]+)/alert(?:\[(\d+)\])?$""".r
  private val ItemsetFormResourceRefRegex    = """^\$form-resources/([^/]+)//?item$""".r
  private val FormResourceRefRegex           = """\$form-resources/([^/\s'"]+)/""".r
  private val FormResourceSubElemRefRegex    = """\$form-resources/([^/\s'"]+)/([A-Za-z0-9_\-.]+)(?:\[(\d+)\])?""".r
  private val TemplateParamPlaceholderRegex  = """\{\$([A-Za-z_][A-Za-z0-9_\-.]*)\}""".r
  private val BuiltInPdfHeaderFooterParams   = Set("fr-form-title", "fr-page-number", "fr-page-count")
  private val StandardDetailButtonNames      = ButtonsEditorUI.StandardDetailButtons.map(_.name).toSet
  private val SchemaIncludeElementNames      = Set("include", "import", "redefine")
  private val CheckedResourceSubElements     = Set(
    "label", "hint", "help", "alert", "text",
    "short-label", "iteration-label", "add-iteration-label", "remove-iteration-label"
  )

  private val IncompatibleTextareaMediatypeAppearances: Map[String, Set[String]] = Map(
    "text/html"     -> Set("xxf:autosize", "clipboard-copy", "content-filter", "xpath-completion"),
    "text/markdown" -> Set("xxf:autosize", "character-counter", "clipboard-copy", "content-filter", "xpath-completion")
  )

  private val MetadataEnumValues: Map[String, Set[String]] = Map(
    "wizard"                     -> Set("true", "false"),
    "wizard-mode"                -> Set("free", "lax", "strict"),
    "wizard-toc-position"        -> Set("left", "top", "none"),
    "wizard-subsections-nav"     -> Set("true", "false"),
    "wizard-subsections-toc"     -> Set("all", "active", "none", "true", "false"),
    "wizard-separate-toc"        -> Set("true", "false"),
    "wizard-section-status"      -> Set("true", "false"),
    "density"                    -> Set("compact", "comfortable", "roomy"),
    "buttons-bar-position"       -> Set("sticky", "inline"),
    "grid-tab-order"             -> Set("default", "rows", "columns"),
    "grid-markup"                -> Set("css-grid", "html-table"),
    "html-page-layout"           -> Set("fixed", "fluid"),
    "data-migration"             -> Set("enabled", "disabled", "error"),
    "singleton"                  -> Set("true", "false"),
    "allow-template-use"         -> Set("true", "false"),
    "available"                  -> Set("true", "false"),
    "readonly-disable-calculate" -> Set("true", "false")
  )

  // Safe context wrapper over a form definition root element
  private class SafeFormDocContext(val formDefinitionRootElem: NodeInfo) extends FormRunnerDocContext {
    lazy val viewContainerElemOpt: Option[NodeInfo] = bodyElemOpt
    lazy val formInstanceElemOpt : Option[NodeInfo] =
      modelElemOpt.flatMap(frc.instanceElemFromModelElem(_, Names.FormInstance))
  }

  def validateFormDefinition(formDefinitionRootElem: NodeInfo): List[ValidationIssue] = {
    val ctx = new SafeFormDocContext(formDefinitionRootElem.rootElement)

    (
      checkCircularDependencies(ctx) ++
      checkFormulasAndReferences(ctx) ++
      checkResourcePointerControlNames(ctx) ++
      checkSchemaTypes(ctx) ++
      checkInlineXmlSchema(ctx) ++
      checkSemanticCrossReferences(ctx) ++
      checkControlAttributes(ctx) ++
      checkMetadataValues(ctx) ++
      checkOrphansAndMissingResourceSubElements(ctx)
    ).distinct
  }

  private def checkControlAttributes(ctx: SafeFormDocContext): List[IncompatibleControlAppearance] =
    for {
      viewBody       <- ctx.viewContainerElemOpt.toList
      textarea       <- viewBody descendant (XF -> "textarea")
      if ! FormRunner.isSectionTemplateContent(textarea)
      mediatype      <- textarea.attValueOpt("mediatype").flatMap(_.trimAllToOpt).toList
      badAppearances <- IncompatibleTextareaMediatypeAppearances.get(mediatype).toList
      rawAppearance  <- textarea.attValueOpt(APPEARANCE_QNAME).flatMap(_.trimAllToOpt).toList
      appearance     <- rawAppearance.splitTo[List]()
      if badAppearances(appearance)
    } yield {
      val controlName =
        textarea.idOpt
          .flatMap(frc.controlNameFromIdOpt)
          .orElse(textarea.idOpt)
          .getOrElse(textarea.localname)
      IncompatibleControlAppearance(controlName, appearance, mediatype)
    }

  private def checkSchemaTypes(ctx: SafeFormDocContext): List[UnresolvedSchemaType] = {
    val rootElem  = ctx.formDefinitionRootElem
    val schemaOpt = SchemaOps.findSchema(rootElem)
    SchemaOps.findDanglingSchemaTypeUsages(rootElem, schemaOpt).map { usage =>
      UnresolvedSchemaType(usage.controlName, usage.rawType)
    }
  }

  private def checkInlineXmlSchema(ctx: SafeFormDocContext): List[InvalidXmlSchema] =
    ctx.modelElemOpt.toList.flatMap(m => (m / XSSchemaTest).toList).flatMap { schemaNode =>
      try {
        val domDoc  = TransformerUtils.tinyTreeToOrbeonDom(schemaNode)
        val rootEl  = domDoc.getRootElement
        // Strip external include/import/redefine so validation does not attempt network/file I/O
        rootEl.elements.filter { e =>
          e.getNamespaceURI == XMLConstants.XSD_URI && SchemaIncludeElementNames(e.getName)
        }.foreach(rootEl.remove)

        val dummyModel = org.orbeon.dom.Element(org.orbeon.dom.QName("model", XFormsNames.XFORMS_NAMESPACE))
        dummyModel.add(rootEl.createCopy)
        val validator = new XFormsModelSchemaValidator(dummyModel, null)
        validator.loadSchemas(null)
        if (validator.hasSchema) Nil
        else List(InvalidXmlSchema("Inline XML Schema could not be compiled"))
      } catch {
        case NonFatal(t) =>
          List(InvalidXmlSchema(Option(t.getMessage).flatMap(_.trimAllToOpt).getOrElse(t.getClass.getSimpleName)))
      }
    }

  // Check whether setting `mipName` (`"calculate"` or `"default"`) on `originalControlNameOpt` (possibly renamed to `controlName`)
  // to `expressionOpt` introduces a circular dependency involving this control.
  def hasCircularDependencyForControl(
    formDefinitionRootElem: NodeInfo,
    controlName           : String,
    mipName               : String,
    expressionOpt         : Option[String],
    originalControlNameOpt: Option[String] = None
  ): Boolean = {
    val ctx           = new SafeFormDocContext(formDefinitionRootElem.rootElement)
    val effectiveName = controlName.trimAllToOpt.orElse(originalControlNameOpt.flatMap(_.trimAllToOpt)).getOrElse(controlName)
    val origName      = originalControlNameOpt.flatMap(_.trimAllToOpt).getOrElse(effectiveName)
    findCircularDependencyForMip(
      ctx         = ctx,
      mipName     = mipName,
      overrideOpt = Some((origName, effectiveName, expressionOpt))
    ).exists(_.contains(effectiveName))
  }

  def checkCircularDependencies(formDefinitionRootElem: NodeInfo): List[CircularDependency] =
    checkCircularDependencies(new SafeFormDocContext(formDefinitionRootElem.rootElement))

  private def checkCircularDependencies(ctx: SafeFormDocContext): List[CircularDependency] =
    List("calculate", "default").flatMap { mipName =>
      findCircularDependencyForMip(ctx, mipName, overrideOpt = None).map(CircularDependency(mipName, _))
    }

  private def findCircularDependencyForMip(
    ctx        : SafeFormDocContext,
    mipName    : String,
    overrideOpt: Option[(String, String, Option[String])]
  ): Option[List[String]] = {

    val allBinds = ctx.topLevelBindElemOpt.toList descendant (XFBindTest || FBBindTest)

    def rawMipValueOpt(bindElem: NodeInfo): Option[String] =
      mipName match {
        case "calculate" =>
          bindElem.attValueOpt(XFormsNames.CALCULATE_QNAME)
            .orElse(bindElem.attValueOpt(QName("calculate", FBNamespace)))
        case "default" =>
          bindElem.attValueOpt(XFormsNames.XXFORMS_DEFAULT_QNAME)
            .orElse(bindElem.attValueOpt(QName("default", FBNamespace)))
            .orElse(bindElem.attValueOpt("default"))
        case _ =>
          None
      }

    val fnLibrary = currentFunctionLibrary

    val bindNodes: List[BindNode[String]] =
      allBinds.flatMap { bindElem =>
        val rawNameOpt =
          bindElem.attValueOpt("name")
            .flatMap(_.trimAllToOpt)
            .orElse(frc.controlNameFromIdOpt(bindElem.id))

        val (effectiveNameOpt, exprStringOpt) =
          overrideOpt match {
            case Some((origName, newName, overrideExprOpt)) if rawNameOpt.contains(origName) =>
              (Some(newName), overrideExprOpt.flatMap(_.trimAllToOpt))
            case _ =>
              (rawNameOpt, rawMipValueOpt(bindElem).flatMap(_.trimAllToOpt))
          }

        for {
          bindName   <- effectiveNameOpt
          exprString <- exprStringOpt
        } yield {
          val refs =
            Try(
              compileExpression(
                xpathString      = exprString,
                namespaceMapping = NamespaceMapping(bindElem.namespaceMappings.toMap),
                functionLibrary  = fnLibrary,
                avt              = false
              )
            ).toOption.toList
              .flatMap(expr => SaxonUtils.iterateExternalVariableReferences(expr))
              .map { refName =>
                overrideOpt match {
                  case Some((origName, newName, _)) if refName == origName => newName
                  case _                                                   => refName
                }
              }
              .toSet

          BindNode(bindName, Some(bindName), refs)
        }
      }.toList

    DependencyAnalyzer.sortTopologically(bindNodes).left.toOption
  }

  private def checkFormulasAndReferences(ctx: SafeFormDocContext): List[ValidationIssue] = {

    val formApp                = ctx.metadataRootElemOpt.flatMap(m => (m / "application-name").headOption).map(_.stringValue.trimAllToEmpty).getOrElse("")
    val formName               = ctx.metadataRootElemOpt.flatMap(m => (m / "form-name").headOption).map(_.stringValue.trimAllToEmpty).getOrElse("")
    val formPropertyProfileOpt = ctx.metadataRootElemOpt.flatMap(m => (m / "property-profile").headOption).flatMap(_.stringValue.trimAllToOpt)
    val allowedFunctions       = FormRunnerAllowedFunctions.allowedFunctionsForAuthoring(AppForm(formApp, formName), formPropertyProfileOpt).withCompilerHelpers
    val fnLibrary              = WhitelistedFunctionLibrary(currentFunctionLibrary, allowedFunctions)

    val validControlNames: Set[String] = {
      val namesFromBodyIds =
        ctx.viewContainerElemOpt.toList
          .descendantOrSelf(*)
          .flatMap(_.idOpt)
          .flatMap(frc.controlNameFromIdOpt)
          .filterNot(_.endsWith(frc.DefaultIterationSuffix))

      val namesFromBinds =
        ctx.topLevelBindElemOpt.toList
          .descendant(XFBindTest || FBBindTest)
          .flatMap { bind =>
            bind.attValueOpt("name").flatMap(_.trimAllToOpt)
              .orElse(frc.controlNameFromIdOpt(bind.id))
          }
          .filterNot(_.endsWith(frc.DefaultIterationSuffix))

      (namesFromBodyIds ++ namesFromBinds).toSet
    }

    val validSectionNames: Set[String] =
      ctx.viewContainerElemOpt.toList
        .descendant(FRSectionTest)
        .flatMap(_.idOpt)
        .flatMap(frc.controlNameFromIdOpt)
        .toSet

    val allBindNames: Set[String] =
      ctx.topLevelBindElemOpt.toList
        .descendant(XFBindTest || FBBindTest)
        .flatMap { bind =>
          bind.attValueOpt("name").flatMap(_.trimAllToOpt)
            .orElse(frc.controlNameFromIdOpt(bind.id))
        }
        .toSet

    val modelVarNames: Set[String] =
      (ctx.modelElemOpt.toList / ModelVarTest).flatMap(_.attValueOpt("name")).flatMap(_.trimAllToOpt).toSet

    val validVariableNames: Set[String] =
      validControlNames ++ allBindNames ++ StandardVariableNames ++ modelVarNames

    val permissionsParseTry =
      Try(PermissionsXML.parse(ctx.metadataRootElemOpt.flatMap(_.child("permissions").headOption)))

    val permissions: Permissions =
      permissionsParseTry match {
        case Success(defined: Permissions.Defined) => Permissions.normalizePermissions(defined)
        case Success(undefined)                    => undefined
        case Failure(_)                            => Permissions.Undefined
      }

    def checkTokenPermission(
      controlNameOpt: Option[String],
      location      : String,
      mode          : String
    ): Option[TokenWithoutPermissions] = {
      val requiredOps: Set[Operation] =
        mode match {
          case "edit"         => Set(Operation.Read, Operation.Update)
          case "view" | "pdf" => Set(Operation.Read)
          case _              => Set.empty
        }

      if (requiredOps.isEmpty) {
        None
      } else {
        val grantedTokenOps = PermissionsAuthorization.possiblyAllowedTokenOperations(permissions, Some(requiredOps))
        val missingOps      = requiredOps.filterNot(op => Operations.allows(grantedTokenOps, op))
        missingOps.nonEmpty.option(
          TokenWithoutPermissions(
            controlName       = controlNameOpt,
            location          = location,
            mode              = mode,
            missingOperations = missingOps
          )
        )
      }
    }

    def localAncestorVars(elemOrAtt: NodeInfo): Set[String] = {
      val startElem = if (elemOrAtt.isAttribute) elemOrAtt.parentUnsafe else elemOrAtt
      startElem
        .ancestorOrSelf(*)
        .flatMap(ancestor => (ancestor precedingSibling ModelVarTest) ++ (ancestor / ModelVarTest))
        .flatMap(_.attValueOpt("name"))
        .flatMap(_.trimAllToOpt)
        .toSet
    }

    def validateRawExpression(
      rawValue        : String,
      namespaceMapping: NamespaceMapping,
      contextElem     : NodeInfo,
      avt             : Boolean,
      controlNameOpt  : Option[String],
      location        : String,
      extraValidVars  : Set[String] = Set.empty
    ): List[ValidationIssue] =
      rawValue.trimAllToOpt match {
        case None =>
          Nil
        case Some(xpathString) if avt && ! xpathString.contains("{") && ! xpathString.contains("}") =>
          Nil
        case Some(xpathString) =>
          Try(
            compileExpression(
              xpathString      = xpathString,
              namespaceMapping = namespaceMapping,
              functionLibrary  = fnLibrary,
              avt              = avt
            )
          ) match {
            case Failure(t) =>
              WhitelistedFunctionLibrary.extractDisallowedFunctionNameOpt(t, namespaceMapping) match {
                case Some(fnName) => List(DisallowedXPathFunction(controlNameOpt, location, fnName))
                case None         => List(InvalidXPathExpression(controlNameOpt, location, xpathString))
              }
            case Success(expr) =>
              val inScopeVars = validVariableNames ++ extraValidVars ++ localAncestorVars(contextElem)

              val unresolvedVars =
                if (xpathString.contains("$"))
                  DependencyAnalyzer
                    .findMissingVariableReferences(expr, inScopeVars)
                    .toList
                    .distinct
                    .map(UnresolvedVariableReference(controlNameOpt, location, _))
                else
                  Nil

              val unresolvedFnControls =
                (SaxonUtils.iterateFunctions(expr, FRControlStringValueName) ++
                  SaxonUtils.iterateFunctions(expr, FRControlTypedValueName))
                  .toList
                  .flatMap { fn =>
                    val args = fn.getArguments
                    if (args.length == 1) {
                      args(0) match {
                        case s: StringLiteral => List(s.getStringValue)
                        case _                => Nil
                      }
                    } else if (args.length == 2) {
                      (args(0), args(1)) match {
                        case (s: StringLiteral, l: Literal) if l.getValue == BooleanValue.FALSE =>
                          List(s.getStringValue)
                        case (s: StringLiteral, _) if args(1).toString == "false()" =>
                          List(s.getStringValue)
                        case _ =>
                          Nil
                      }
                    } else if (args.length == 3) {
                      // 3rd argument is section template container name in the main form
                      args(2) match {
                        case s: StringLiteral => List(s.getStringValue)
                        case _                => Nil
                      }
                    } else {
                      Nil
                    }
                  }
                  .distinct
                  .filterNot(validControlNames)
                  .map(UnresolvedControlReference(controlNameOpt, location, _))

              val tokenIssues =
                SaxonUtils
                  .iterateFunctions(expr, FRFormRunnerLinkName)
                  .toList
                  .flatMap { fn =>
                    val args = fn.getArguments
                    val hasToken =
                      args.length >= 2 && (
                        args(1) match {
                          case l: Literal if l.getValue == BooleanValue.TRUE => true
                          case _                                             => false
                        }
                      )
                    if (hasToken) {
                      val modes =
                        SaxonUtils
                          .iterateExpressionTree(args(0))
                          .collect { case s: StringLiteral => s.getStringValue }
                          .filter(Set("edit", "view", "pdf"))
                          .toList
                          .distinct
                      modes.flatMap(checkTokenPermission(controlNameOpt, location, _))
                    } else {
                      Nil
                    }
                  }

              unresolvedVars ++ unresolvedFnControls ++ tokenIssues
          }
      }

    def validateExpression(
      elemOrAtt     : NodeInfo,
      avt           : Boolean,
      controlNameOpt: Option[String],
      location      : String,
      extraValidVars: Set[String] = Set.empty
    ): List[ValidationIssue] =
      validateRawExpression(
        rawValue         = elemOrAtt.stringValue,
        namespaceMapping = NamespaceMapping(elemOrAtt.namespaceMappings.toMap),
        contextElem      = elemOrAtt,
        avt              = avt,
        controlNameOpt   = controlNameOpt,
        location         = location,
        extraValidVars   = extraValidVars
      )

    def checkControlName(
      controlNameOpt       : Option[String],
      location             : String,
      referencedControlName: String
    ): List[ValidationIssue] =
      referencedControlName.trimAllToOpt match {
        case Some(cn) if ! validControlNames(cn) =>
          List(UnresolvedControlReference(controlNameOpt, location, cn))
        case _ =>
          Nil
      }

    val issues = scala.collection.mutable.ListBuffer[ValidationIssue]()

    permissionsParseTry match {
      case Failure(t) =>
        issues += InvalidPermissions(Option(t.getMessage).flatMap(_.trimAllToOpt).getOrElse(t.getClass.getSimpleName))
      case Success(_) =>
    }

    // 1. Binds
    for {
      topLevelBind <- ctx.topLevelBindElemOpt.toList
      bindElem     <- topLevelBind descendantOrSelf (XFBindTest || FBBindTest)
    } locally {
      val bindControlNameOpt =
        frc.controlNameFromIdOpt(bindElem.id)
          .orElse(bindElem.attValueOpt("name").flatMap(_.trimAllToOpt))
          .map(_.stripSuffix(frc.DefaultIterationSuffix))

      for (att <- bindElem /@ BindFormulaAttTest)
        issues ++= validateExpression(att, avt = false, bindControlNameOpt, att.localname)

      for {
        nestedElem <- bindElem / NestedBindFormulaElemTest
        valueAtt   <- nestedElem /@ ValueTest
      } locally {
        issues ++= validateExpression(valueAtt, avt = false, bindControlNameOpt, nestedElem.localname)
      }
    }

    // 2. Template parameters (`*:param` in view and model, including `fr-form-resources` and `fr-form-metadata`)
    val allParamRoots = ctx.viewContainerElemOpt.toList ++ ctx.modelElemOpt.toList
    for (param <- allParamRoots descendant ParamElemTest) {
      val enclosingControlNameOpt =
        param.ancestor(*).flatMap(e => e.idOpt.flatMap(frc.controlNameFromIdOpt)).headOption
          .orElse(param.ancestor(*).find(_.parentOption.exists(_.localname == "resource")).map(_.localname))
          .orElse(param.ancestor("template").headOption.flatMap(_.attValueOpt("name")).flatMap(_.trimAllToOpt))

      val paramName = (param / NameElemTest).stringValue.trimAllToOpt.getOrElse("param")
      val location  = s"param:$paramName"

      for (controlNameElem <- param / ControlNameElemTest)
        issues ++= checkControlName(enclosingControlNameOpt, location, controlNameElem.stringValue)

      for (exprElem <- param / ExprElemTest)
        issues ++= validateExpression(exprElem, avt = false, enclosingControlNameOpt, location)

      val paramType =
        param.attValueOpt("type")
          .orElse((param / TypeElemTest).headOption.map(_.stringValue))
          .map(_.splitTo[List]("(").head)
          .getOrElse("")

      val hasToken = (param / TokenElemTest).exists(_.stringValue.trimAllToEmpty == "true")
      if (hasToken) {
        val modeOpt =
          paramType match {
            case "LinkToEditPageParam" | "link-to-edit-page" => Some("edit")
            case "LinkToViewPageParam" | "link-to-view-page" => Some("view")
            case "LinkToPdfParam"      | "link-to-pdf"       => Some("pdf")
            case _                                           => None
          }
        for {
          mode  <- modeOpt
          issue <- checkTokenPermission(enclosingControlNameOpt, location, mode)
        } locally {
          issues += issue
        }
      }
    }

    // 3. Email and confirmation templates in metadata
    val emailContainerParamNames: Map[String, Set[String]] =
      List("email", "confirmation").map { containerName =>
        val paramNames =
          (ctx.metadataRootElemOpt.toList / containerName / "parameters" / ParamElemTest / NameElemTest)
            .flatMap(_.stringValue.trimAllToOpt)
            .toSet
        containerName -> paramNames
      }.toMap

    val emailTemplates =
      (ctx.metadataRootElemOpt.toList / "email" / "templates" / "template").map("email" -> _) ++
        (ctx.metadataRootElemOpt.toList / "confirmation" / "templates" / "template").map("confirmation" -> _)

    for ((containerName, template) <- emailTemplates) {
      val templateName = template.attValueOpt("name").flatMap(_.trimAllToOpt).getOrElse("default")
      val location     = s"$containerName-template:$templateName"

      for (header <- template / "headers" / "header") {
        header.attValueOpt("type") match {
          case Some("control-value") | None if header.attValueOpt("section-template").isEmpty =>
            issues ++= checkControlName(None, location, header.stringValue)
          case Some("expression") =>
            issues ++= validateExpression(header, avt = false, None, location)
          case _ =>
        }
      }

      for {
        controlElem <- (template / "attach" / "control") ++ (template / "exclude-from-all-control-values" / "control")
        if controlElem.attValueOpt("section-template").isEmpty
      } locally {
        issues ++= checkControlName(None, location, controlElem.stringValue)
      }

      for (enableIfTrue <- template / "enable-if-true")
        issues ++= validateExpression(enableIfTrue, avt = false, None, location)

      val inlineParamNames =
        ((template descendant ParamElemTest) / NameElemTest).flatMap(_.stringValue.trimAllToOpt).toSet
      val declaredParams = emailContainerParamNames.getOrElse(containerName, Set.empty) ++ inlineParamNames

      for {
        textElem <- (template / "subject") ++ (template / "body")
        m        <- TemplateParamPlaceholderRegex.findAllMatchIn(textElem.stringValue)
        pName    = m.group(1)
        if ! declaredParams(pName)
      } locally {
        issues += UnresolvedTemplateParam(s"$location/${textElem.localname}", pName)
      }
    }

    // 4. New actions & listeners
    for {
      listener    <- FormBuilder.findNewListeners(ctx.modelElemOpt)
      controlsAtt <- listener /@ ControlsTest
      controlName <- controlsAtt.stringValue.splitTo[List]()
    } locally {
      issues ++= checkControlName(None, "listener", controlName)
    }

    for (action <- FormBuilder.findNewActions(ctx.modelElemOpt)) {
      val actionName = action.attValueOpt("name").orElse(action.idOpt.map(_.stripSuffix("-binding"))).getOrElse("action")
      val location   = s"action:$actionName"

      for {
        att <- action descendant * att (ControlTest || RepeatTest || LeftTest || RightTest)
        if ! (att.localname == "control" && att.parentOption.exists(_.attValue("section-name").trimAllToOpt.isDefined))
      } locally {
        issues ++= checkControlName(None, location, att.stringValue)
      }

      for {
        att         <- action descendant * att "section-name"
        sectionName <- att.stringValue.trimAllToOpt
        if ! validSectionNames(sectionName)
      } locally {
        issues += UnresolvedControlReference(None, location, sectionName)
      }

      for (att <- action descendant * att (ValueTest || RefTest || ItemsTest || LabelTest || HintTest || ConditionTest))
        issues ++= validateExpression(att, avt = false, None, location)

      for (att <- action descendant * att (QName("location") || QName("message")))
        issues ++= validateExpression(att, avt = true, None, location)
    }

    // 5. Legacy actions
    for (legacyAction <- FormBuilder.findLegacyActions(ctx.modelElemOpt)) {
      val actionName = legacyAction.idOpt.map(_.stripSuffix("-binding")).getOrElse("action")
      val location   = s"action:$actionName"

      for {
        observerAtt <- legacyAction child XFActionTest att "observer"
        observerId  <- observerAtt.stringValue.trimAllToOpt
        if observerId.endsWith("-control")
        controlName <- frc.controlNameFromIdOpt(observerId)
      } locally {
        issues ++= checkControlName(None, location, controlName)
      }

      for {
        varElem  <- legacyAction descendant XFORMS_VAR_QNAME
        if varElem.attValue("name") == "control-name"
        valueAtt <- varElem /@ VALUE_QNAME
        rawVal   = valueAtt.stringValue.trimAllToEmpty
        if rawVal.startsWith("'") && rawVal.endsWith("'") && rawVal.length >= 2
      } locally {
        issues ++= checkControlName(None, location, rawVal.substring(1, rawVal.length - 1))
      }

      for {
        varElem  <- legacyAction descendant XFORMS_VAR_QNAME
        if LegacyActionExpressionVarNames(varElem.attValue("name"))
        valueAtt <- varElem /@ VALUE_QNAME
      } locally {
        issues ++= validateExpression(valueAtt, avt = false, None, location)
      }
    }

    // 6. Service submissions
    for {
      modelElem   <- ctx.modelElemOpt.toList
      submission  <- modelElem descendant ServiceSubmissionTest
      resourceAtt <- submission /@ "resource"
    } locally {
      val serviceName = submission.idOpt.map(_.stripSuffix("-submission")).getOrElse("service")
      val paramNames  = (submission / "param" / "name").flatMap(_.stringValue.trimAllToOpt).toSet
      issues ++= validateExpression(resourceAtt, avt = true, None, s"service:$serviceName", extraValidVars = paramNames)
    }

    // 7. Body controls & containers
    for (viewElem <- ctx.viewContainerElemOpt.toList) {
      for ((test, filter, avtAtts, atts) <- BodyValidationMappings) {
        for (elem <- viewElem descendant test filter filter) {
          val enclosingControlNameOpt =
            elem.ancestorOrSelf(*).flatMap(e => e.idOpt.flatMap(frc.controlNameFromIdOpt)).headOption

          for {
            avtAtt <- avtAtts
            att    <- elem /@ avtAtt
          } locally {
            issues ++= validateExpression(att, avt = true, enclosingControlNameOpt, avtAtt)
          }

          for {
            attName <- atts
            att     <- elem /@ attName
          } locally {
            issues ++= validateExpression(att, avt = false, enclosingControlNameOpt, attName)
          }
        }
      }

      // Itemset filter formulas (`xf:itemset/fr:filter/fr:expr`)
      for {
        itemsetElem <- viewElem descendant XFItemsetTest
        exprElem    <- itemsetElem / (FR -> "filter") / FRExprTest
      } locally {
        val enclosingControlNameOpt =
          itemsetElem.ancestor(*).flatMap(e => e.idOpt.flatMap(frc.controlNameFromIdOpt)).headOption
        issues ++= validateExpression(exprElem, avt = false, enclosingControlNameOpt, "filter")
      }

      // AVTs on `@class` (or `@fb:class` if annotated) in `<fr:body>`
      for {
        elem     <- viewElem descendant *
        classAtt <- elem /@ (QName("class") || FBClass)
        if classAtt.stringValue.contains("{") || classAtt.stringValue.contains("}")
      } locally {
        val enclosingControlNameOpt =
          elem.ancestorOrSelf(*).flatMap(e => e.idOpt.flatMap(frc.controlNameFromIdOpt)).headOption
        issues ++= validateExpression(classAtt, avt = true, enclosingControlNameOpt, "class")
      }
    }

    // 8. Processes in metadata (`fr-form-metadata/processes/process`)
    val processElems = (ctx.metadataRootElemOpt.toList / "processes" / "process").toList
    if (processElems.nonEmpty) {
      val rawNames = processElems.map(_.attValueOpt("name").flatMap(_.trimAllToOpt))

      for (nameOpt <- rawNames) {
        nameOpt match {
          case None =>
            issues += InvalidProcess("(unnamed)", "Process name is required")
          case Some(name) if ! ProcessNameRegex.matches(name) =>
            issues += InvalidProcess(name, "Invalid process name")
          case _ =>
        }
      }

      rawNames.flatten
        .groupBy(identity)
        .collect { case (name, occurrences) if occurrences.size > 1 => name }
        .toList
        .sorted
        .foreach { dupName =>
          issues += InvalidProcess(dupName, "Duplicate process name")
        }

      val formProcessNames = rawNames.flatten.toSet
      val procFormApp      = ctx.metadataRootElemOpt.flatMap(m => (m / "application-name").headOption).map(_.stringValue.trimAllToEmpty).getOrElse("")
      val procFormName     = ctx.metadataRootElemOpt.flatMap(m => (m / "form-name").headOption).map(_.stringValue.trimAllToEmpty).getOrElse("")
      val procProfileOpt   = ctx.metadataRootElemOpt.flatMap(m => (m / "property-profile").headOption).flatMap(_.stringValue.trimAllToOpt)
      val allowedProcs     = FormRunnerAllowedProcesses.allowedProcessesForAuthoring(AppForm(procFormApp, procFormName), procProfileOpt)
      val procCtx = FormProcessContext(
        controlNames        = Some(validControlNames),
        sectionNames        = Some(validSectionNames),
        formProcessNames    = formProcessNames,
        allowedProcessesOpt = Some(allowedProcs)
      )

      val parsedProcesses: List[(NodeInfo, String, GroupNode)] =
        processElems.flatMap { procElem =>
          val procName = procElem.attValueOpt("name").flatMap(_.trimAllToOpt).getOrElse("(unnamed)")
          procElem.stringValue.trimAllToOpt match {
            case None =>
              issues += InvalidProcess(procName, "Process definition is empty")
              None
            case Some(source) =>
              Try(ProcessParser.parse(source)) match {
                case Failure(_) =>
                  issues += InvalidProcess(procName, "Process syntax is invalid")
                  None
                case Success(rootGroup) =>
                  Some((procElem, procName, rootGroup))
              }
          }
        }

      def collectCalledFormProcesses(expr: ExprNode): Set[String] = expr match {
        case GroupNode(first, rest) =>
          collectCalledFormProcesses(first) ++ rest.flatMap { case (_, e) => collectCalledFormProcesses(e) }
        case ConditionNode(_, thenBranch, elseBranch) =>
          collectCalledFormProcesses(thenBranch) ++ elseBranch.toList.flatMap(collectCalledFormProcesses)
        case ActionNode("process", paramsMap) =>
          paramsMap.get(Some("name")).orElse(paramsMap.get(None))
            .filterNot(containsAvtBraces)
            .flatMap(_.trimAllToOpt)
            .filter(formProcessNames)
            .toSet
        case ActionNode(actionName, _) =>
          if (! ActionDefsByName.contains(actionName) && formProcessNames(actionName)) Set(actionName) else Set.empty
      }

      val callGraph: Map[String, Set[String]] =
        parsedProcesses
          .groupBy(_._2)
          .view
          .mapValues(_.flatMap { case (_, _, g) => collectCalledFormProcesses(g) }.toSet)
          .toMap

      def reaches(start: String, current: String, visited: Set[String]): Boolean = {
        val nexts = callGraph.getOrElse(current, Set.empty) - current
        nexts.contains(start) ||
          nexts.diff(visited).exists(n => reaches(start, n, visited + n))
      }

      for ((_, procName, _) <- parsedProcesses.distinctBy(_._2)) {
        if (reaches(procName, procName, Set.empty))
          issues += InvalidProcess(procName, s"""Circular sub-process call involving "$procName"""")
      }

      for ((procElem, procName, rootGroup) <- parsedProcesses) {
        val processXPathNamespaces =
          NamespaceMapping(procElem.namespaceMappings.toMap ++ ProcessEditorUI.ProcessNamespaceMapping)
        val processAvtNamespaces =
          NamespaceMapping(procElem.namespaceMappings.toMap ++ ProcessInterpreter.StandardNamespaceMapping.mapping)
        val procLocation = s"process:$procName"

        def validateProcessNode(expr: ExprNode): Unit = expr match {
          case GroupNode(first, rest) =>
            validateProcessNode(first)
            rest.foreach { case (_, child) => validateProcessNode(child) }

          case ConditionNode(xpath, thenBranch, elseBranch) =>
            if (xpath.trimAllToOpt.isEmpty)
              issues += InvalidProcess(procName, "Condition expression is required")
            else
              issues ++= validateRawExpression(
                rawValue         = xpath,
                namespaceMapping = processXPathNamespaces,
                contextElem      = procElem,
                avt              = false,
                controlNameOpt   = None,
                location         = procLocation
              )
            validateProcessNode(thenBranch)
            elseBranch.foreach(validateProcessNode)

          case ActionNode(actionName, paramsMap) =>
            val paramsList = paramsMap.toList
            validateActionStep(actionName, paramsList, Some(procName), procCtx).foreach {
              case StepValidationError.DisallowedProcess(calledName) =>
                issues += DisallowedProcessCall(procLocation, calledName)
              case err =>
                issues += InvalidProcess(procName, err.details)
            }

            val resolvedParams: List[(String, String)] =
              paramsList.map {
                case (Some(pName), pVal) => (pName, pVal)
                case (None, pVal)        => (resolveUnnamedParamName(actionName, pVal), pVal)
              }
            val presentNames = resolvedParams.map(_._1).filter(_.nonEmpty).toSet
            val actionDefOpt = ActionDefsByName.get(actionName)

            for ((pName, pVal) <- resolvedParams if pName.nonEmpty) {
              val paramDefOpt = actionDefOpt.flatMap(_.paramsByName.get(pName))

              validateParamStaticValue(
                actionName        = actionName,
                paramName         = pName,
                rawValue          = pVal,
                siblingParamNames = presentNames - pName,
                enclosingProcess  = Some(procName),
                ctx               = procCtx
              ).foreach {
                case ParamValidationError.UnknownControl | ParamValidationError.UnknownSection =>
                  issues += UnresolvedControlReference(None, procLocation, pVal.trimAllToEmpty)
                case ParamValidationError.DisallowedProcess =>
                  issues += DisallowedProcessCall(procLocation, pVal.trimAllToEmpty)
                case ParamValidationError.UnknownParameter =>
                  () // Already reported by `validateActionStep`
                case ParamValidationError.RequiredValue if paramDefOpt.exists(_.tier == ParamTier.Required) =>
                  () // Already reported by `validateActionStep`
                case otherErr =>
                  issues += InvalidProcess(procName, otherErr.describe(actionName, pName, pVal.trimAllToEmpty))
              }

              val valueMode =
                paramDefOpt
                  .map(_.valueMode)
                  .getOrElse(if (actionDefOpt.exists(_.allowsCustomParams)) ValueMode.Avt else ValueMode.Literal)

              valueMode match {
                case ValueMode.XPath if pVal.nonAllBlank =>
                  issues ++= validateRawExpression(
                    rawValue         = pVal,
                    namespaceMapping = processXPathNamespaces,
                    contextElem      = procElem,
                    avt              = false,
                    controlNameOpt   = None,
                    location         = procLocation
                  )
                case ValueMode.Avt if containsAvtBraces(pVal) =>
                  issues ++= validateRawExpression(
                    rawValue         = pVal,
                    namespaceMapping = processAvtNamespaces,
                    contextElem      = procElem,
                    avt              = true,
                    controlNameOpt   = None,
                    location         = procLocation
                  )
                case _ =>
              }
            }
        }

        validateProcessNode(rootGroup)
      }
    }

    // 9. Detail buttons in metadata (`fr-form-metadata/detail-buttons`)
    val formProcessNamesForButtons: Set[String] =
      (ctx.metadataRootElemOpt.toList / "processes" / "process")
        .flatMap(_.attValueOpt("name").flatMap(_.trimAllToOpt))
        .toSet

    for (detailButtonsElem <- ctx.metadataRootElemOpt.toList / "detail-buttons") {
      val customButtonNames =
        (detailButtonsElem / "button").flatMap(_.attValueOpt("name").flatMap(_.trimAllToOpt)).toSet
      val knownButtonNames = StandardDetailButtonNames ++ customButtonNames ++ formProcessNamesForButtons

      for {
        barElem <- detailButtonsElem / "bar"
        barName = barElem.attValueOpt("name").flatMap(_.trimAllToOpt).getOrElse("(unnamed)")
        token   <- barElem.stringValue.splitTo[List]()
        btnName <- token.splitTo[List]("|")
        if btnName.nonEmpty && ! knownButtonNames(btnName)
      } locally {
        issues += UnknownDetailButton(barName, btnName)
      }

      for {
        btnElem <- detailButtonsElem / "button"
        btnName =  btnElem.attValueOpt("name").flatMap(_.trimAllToOpt).getOrElse("(unnamed)")
        attName <- List("visible", "enabled")
        rawExpr <- btnElem.attValueOpt(attName).flatMap(_.trimAllToOpt)
      } locally {
        val buttonXPathNamespaces =
          NamespaceMapping(ProcessEditorUI.ProcessNamespaceMapping ++ btnElem.namespaceMappings.toMap)
        issues ++= validateRawExpression(
          rawValue         = rawExpr,
          namespaceMapping = buttonXPathNamespaces,
          contextElem      = btnElem,
          avt              = false,
          controlNameOpt   = None,
          location         = s"button:$btnName/@$attName"
        )
      }
    }

    // 10. PDF header/footer in metadata (`fr-form-metadata/pdf-header-footer`)
    for (pdfElem <- ctx.metadataRootElemOpt.toList / "pdf-header-footer") {
      val declaredPdfParams =
        (pdfElem / "parameters" / "param").flatMap(_.attValueOpt("name").flatMap(_.trimAllToOpt)).toSet ++
          BuiltInPdfHeaderFooterParams

      for (paramElem <- pdfElem / "parameters" / "param") {
        val pName = paramElem.attValueOpt("name").flatMap(_.trimAllToOpt).getOrElse("(unnamed)")
        val pType = paramElem.attValueOpt("type").flatMap(_.trimAllToOpt).getOrElse("")
        pType match {
          case "control-value" =>
            for (cn <- paramElem.attValueOpt("control-name").flatMap(_.trimAllToOpt))
              issues ++= checkControlName(None, s"pdf-header-footer:param:$pName", cn)
          case "formula" =>
            val exprOpt =
              paramElem.attValueOpt("value").flatMap(_.trimAllToOpt)
                .orElse(paramElem.stringValue.trimAllToOpt)
            for (rawExpr <- exprOpt) {
              val pdfXPathNamespaces =
                NamespaceMapping(ProcessEditorUI.ProcessNamespaceMapping ++ paramElem.namespaceMappings.toMap)
              issues ++= validateRawExpression(
                rawValue         = rawExpr,
                namespaceMapping = pdfXPathNamespaces,
                contextElem      = paramElem,
                avt              = false,
                controlNameOpt   = None,
                location         = s"pdf-header-footer:param:$pName/@value"
              )
            }
          case _ =>
        }
      }

      for {
        pageElem <- pdfElem / "pages" / *
        bandElem <- pageElem / *
        cellElem <- bandElem / *
      } locally {
        val cellLocation = s"pdf-header-footer:${pageElem.localname}/${bandElem.localname}/${cellElem.localname}"

        for (rawVis <- cellElem.attValueOpt("visible").flatMap(_.trimAllToOpt)) {
          val pdfXPathNamespaces =
            NamespaceMapping(ProcessEditorUI.ProcessNamespaceMapping ++ cellElem.namespaceMappings.toMap)
          issues ++= validateRawExpression(
            rawValue         = rawVis,
            namespaceMapping = pdfXPathNamespaces,
            contextElem      = cellElem,
            avt              = false,
            controlNameOpt   = None,
            location         = s"$cellLocation/@visible"
          )
        }

        for {
          valElem <- cellElem / "value"
          m       <- TemplateParamPlaceholderRegex.findAllMatchIn(valElem.stringValue)
          pName   = m.group(1)
          if ! declaredPdfParams(pName)
        } locally {
          issues += UnresolvedTemplateParam(cellLocation, pName)
        }
      }
    }

    issues.toList
  }

  private def checkSemanticCrossReferences(ctx: SafeFormDocContext): List[ValidationIssue] = {
    val issues = scala.collection.mutable.ListBuffer[ValidationIssue]()

    // 1. `<xf:alert validation="...">` references under `<fr:body>`
    val bindAndValidationIds: Set[String] =
      ctx.topLevelBindElemOpt.toList
        .descendantOrSelf(*)
        .flatMap(_.idOpt)
        .toSet

    for {
      viewBody <- ctx.viewContainerElemOpt.toList
      alert    <- viewBody descendant XFAlertTest
      valAtt   <- alert.attValueOpt("validation").flatMap(_.trimAllToOpt)
      valId    <- valAtt.splitTo[List]()
      if ! bindAndValidationIds.contains(valId)
    } locally {
      val controlNameOpt = alert.ancestor(*).flatMap(e => e.idOpt.flatMap(frc.controlNameFromIdOpt)).headOption
      issues += UnresolvedValidationReference(controlNameOpt, valId)
    }

    // 2. Separate `<xf:label for="...">` references and duplicate labels
    for {
      viewBody <- ctx.viewContainerElemOpt.toList
      gridElem <- viewBody descendant FRGridTest
    } locally {
      val controlsByIdInGrid: Map[String, NodeInfo] =
        (gridElem descendant *)
          .flatMap(e => e.idOpt.map(_ -> e))
          .toMap

      for {
        sepLabel <- gridElem descendant XFLabelTest
        targetId <- sepLabel.attValueOpt("for").flatMap(_.trimAllToOpt)
      } locally {
        val labelControlNameOpt =
          sepLabel.idOpt.flatMap(org.orbeon.oxf.fr.ControlOps.controlNameFromSeparateLabelIdOpt)
            .orElse(frc.controlNameFromIdOpt(targetId))

        controlsByIdInGrid.get(targetId) match {
          case None =>
            issues += UnresolvedSeparateLabelTarget(labelControlNameOpt, targetId)
          case Some(targetCtrl) =>
            if ((targetCtrl / XFLabelTest).nonEmpty)
              issues += DuplicateControlLabel(frc.controlNameFromIdOpt(targetId).getOrElse(targetId))
        }
      }
    }

    // 3. `<fr:listener actions="...">` -> `<fr:action name="...">`
    val definedActionNames: Set[String] =
      FormBuilder.findNewActions(ctx.modelElemOpt)
        .flatMap(_.attValueOpt("name").flatMap(_.trimAllToOpt))
        .toSet

    for {
      listener   <- FormBuilder.findNewListeners(ctx.modelElemOpt)
      actionsAtt <- listener.attValueOpt("actions").flatMap(_.trimAllToOpt)
      actionName <- actionsAtt.splitTo[List]()
      if ! definedActionNames.contains(actionName)
    } locally {
      val listenerDesc = listener.attValueOpt("controls").flatMap(_.trimAllToOpt).getOrElse("listener")
      issues += UnresolvedActionReference(listenerDesc, actionName)
    }

    // 4. `<fr:service-call service="...">` -> `<xf:submission id="<service>-submission">`
    val definedServiceNames: Set[String] =
      ctx.modelElemOpt.toList
        .flatMap(m => (m / ServiceSubmissionTest).toList)
        .flatMap(_.idOpt)
        .filter(_.endsWith("-submission"))
        .map(_.stripSuffix("-submission"))
        .toSet

    for {
      action      <- FormBuilder.findNewActions(ctx.modelElemOpt)
      actionName  = action.attValueOpt("name").orElse(action.idOpt).getOrElse("action")
      serviceCall <- action descendant FRServiceCallTest
      serviceName <- serviceCall.attValueOpt("service").flatMap(_.trimAllToOpt)
      if ! definedServiceNames.contains(serviceName)
    } locally {
      issues += UnresolvedServiceReference(actionName, serviceName)
    }

    // 4b. Database services access control (enablement and datasource allowlist)
    val formApp  = ctx.metadataRootElemOpt.flatMap(m => (m / "application-name").headOption).map(_.stringValue.trimAllToEmpty).getOrElse("")
    val formName = ctx.metadataRootElemOpt.flatMap(m => (m / "form-name").headOption).map(_.stringValue.trimAllToEmpty).getOrElse("")
    val dbPolicy = FormRunnerDatabaseServiceAccess.policyForAuthoring(AppForm(formApp, formName))

    for {
      modelElem <- ctx.modelElemOpt.toList
      sub       <- (modelElem / ServiceSubmissionTest).toList
      isDbService =
        sub.attValueOpt("class").exists(_.splitTo[List]().contains(ServiceEditorUI.DatabaseServiceClass)) ||
          sub.attValueOpt("resource").exists(_.trimAllToEmpty.endsWith("/fr/service/custom/orbeon/database"))
      if isDbService
    } locally {
      val serviceName =
        sub.idOpt
          .map(_.stripSuffix("-submission"))
          .getOrElse("database-service")

      if (! dbPolicy.isAllowed) {
        issues += DatabaseServicesDisabled(serviceName)
      } else {
        ServiceEditorUI.extractDatabaseServiceDatasourceOpt(modelElem, serviceName).foreach { ds =>
          if (ds.nonEmpty && ! dbPolicy.allowsDatasource(ds))
            issues += DisallowedDatabaseServiceDatasource(serviceName, ds)
        }
      }
    }

    // 4c. HTTP service submissions, databound controls, and external instances URL policy
    val lookupApp         = formApp.trimAllToOpt.getOrElse(PropertySet.StarToken)
    val lookupForm        = formName.trimAllToOpt.getOrElse(PropertySet.StarToken)
    val internalUrlPolicy = FormRunnerAllowedInternalPaths.allowedInternalPaths(lookupApp, lookupForm)
    val externalUrlPolicy = FormRunnerAllowedExternalUrls.allowedExternalUrlsForAuthoring(AppForm(formApp, formName))

    val allHeadModels =
      (ctx.formDefinitionRootElem / (XH -> "head") descendant (XF -> "model")).toList

    for {
      modelElem <- allHeadModels
      sub       <- (modelElem / ServiceSubmissionTest).toList
      isDbService =
        sub.attValueOpt("class").exists(_.splitTo[List]().contains(ServiceEditorUI.DatabaseServiceClass)) ||
          sub.attValueOpt("resource").exists(_.trimAllToEmpty.endsWith("/fr/service/custom/orbeon/database"))
      if ! isDbService
      rawRes    <- sub.attValueOpt("resource").orElse(sub.attValueOpt("action")).flatMap(_.trimAllToOpt)
      if ! AllowedExternalUrls.isResourceAvtAllowedForAuthoring(
        rawAvt               = rawRes,
        allowedInternalPaths = internalUrlPolicy,
        allowedExternalUrls  = externalUrlPolicy,
        allowEchoScheme      = true
      )
    } locally {
      val serviceName =
        sub.idOpt
          .map(_.stripSuffix("-submission"))
          .getOrElse("http-service")
      issues += DisallowedHttpServiceUrl(serviceName, rawRes)
    }

    for {
      modelElem <- allHeadModels
      inst      <- (modelElem / (FBInstanceTest || XFInstanceTest)).toList
      rawRes    <- inst.attValueOpt("src").orElse(inst.attValueOpt("resource")).flatMap(_.trimAllToOpt)
      if ! AllowedExternalUrls.isResourceAvtAllowedForAuthoring(
        rawAvt               = rawRes,
        allowedInternalPaths = internalUrlPolicy,
        allowedExternalUrls  = externalUrlPolicy,
        allowEchoScheme      = false
      )
    } locally {
      val instName = inst.idOpt.getOrElse("instance")
      issues += DisallowedHttpServiceUrl(instName, rawRes)
    }

    val DataboundControlTest: Test = (FR -> "databound-select1") || (FR -> "databound-select1-search")
    for {
      viewBody <- ctx.viewContainerElemOpt.toList
      elem     <- (viewBody descendant DataboundControlTest).toList
      if ! FormRunner.isSectionTemplateContent(elem)
      rawRes   <- elem.attValueOpt("resource").flatMap(_.trimAllToOpt)
      if ! AllowedExternalUrls.isResourceAvtAllowedForAuthoring(
        rawAvt               = rawRes,
        allowedInternalPaths = internalUrlPolicy,
        allowedExternalUrls  = externalUrlPolicy,
        allowEchoScheme      = false
      )
    } locally {
      val ctrlName =
        elem.idOpt
          .flatMap(frc.controlNameFromIdOpt)
          .orElse(elem.idOpt)
          .getOrElse(elem.localname)
      issues += DisallowedHttpServiceUrl(ctrlName, rawRes, Some(ctrlName))
    }

    // 4d. `<fr:process-call>` process allowlist
    val formPropertyProfileOpt =
      ctx.metadataRootElemOpt.flatMap(m => (m / "property-profile").headOption).flatMap(_.stringValue.trimAllToOpt)
    val allowedProcessesPolicy =
      FormRunnerAllowedProcesses.allowedProcessesForAuthoring(AppForm(formApp, formName), formPropertyProfileOpt)
    val metadataProcessNames =
      (ctx.metadataRootElemOpt.toList / "processes" / "process")
        .flatMap(_.attValueOpt("name"))
        .flatMap(_.trimAllToOpt)
        .toSet
    val FRProcessCallTest: Test = FR -> "process-call"
    for {
      action      <- FormBuilder.findNewActions(ctx.modelElemOpt)
      actionName  = action.attValueOpt("name").orElse(action.idOpt).getOrElse("action")
      processCall <- action descendant FRProcessCallTest
      procName    <- processCall.attValueOpt("name").flatMap(_.trimAllToOpt)
      procScope   = processCall.attValueOpt("scope").flatMap(_.trimAllToOpt).getOrElse(SimpleProcessCommon.DetailProcessScope)
      if ! metadataProcessNames(procName) &&
         (procScope != SimpleProcessCommon.DetailProcessScope || ! allowedProcessesPolicy.isAllowed(procName))
    } locally {
      issues += DisallowedProcessCall(actionName, procName)
    }

    // 5. `<fr:synchronize-repeated-content left="..." right="...">` and `<fr:map left="..." right="..."/>`
    val validControlNames: Set[String] =
      (
        ctx.viewContainerElemOpt.toList
          .descendantOrSelf(*)
          .flatMap(_.idOpt)
          .flatMap(frc.controlNameFromIdOpt) ++
        ctx.topLevelBindElemOpt.toList
          .descendant(XFBindTest || FBBindTest)
          .flatMap(b => b.attValueOpt("name").flatMap(_.trimAllToOpt).orElse(frc.controlNameFromIdOpt(b.id)))
      ).filterNot(_.endsWith(frc.DefaultIterationSuffix)).toSet

    val repeatedContainerNames: Set[String] =
      ctx.viewContainerElemOpt.toList
        .descendant(FRContainerTest)
        .filter(FormRunner.isRepeat)
        .flatMap(_.idOpt)
        .flatMap(frc.controlNameFromIdOpt)
        .toSet

    for {
      modelElem <- ctx.modelElemOpt.toList
      syncElem  <- modelElem / ((FR -> "synchronize-repeated-content") || (FB -> "synchronize-repeated-content"))
    } locally {
      val location = "synchronize-repeated-content"
      for (side <- List("left", "right")) {
        syncElem.attValueOpt(side).flatMap(_.trimAllToOpt) match {
          case Some(name) if ! SaxonUtils.isValidNCName(name) || ! repeatedContainerNames.contains(name) =>
            issues += UnresolvedControlReference(None, s"$location/@$side", name)
          case _ =>
        }
      }
      for {
        mapElem <- syncElem / (FR -> "map")
        side    <- List("left", "right")
        name    <- mapElem.attValueOpt(side).flatMap(_.trimAllToOpt)
        if ! SaxonUtils.isValidNCName(name) || ! validControlNames.contains(name)
      } locally {
        issues += UnresolvedControlReference(None, s"$location/map/@$side", name)
      }
    }

    issues.toList
  }

  private def checkMetadataValues(ctx: SafeFormDocContext): List[ValidationIssue] = {
    val issues = scala.collection.mutable.ListBuffer[ValidationIssue]()

    for (metadataRoot <- ctx.metadataRootElemOpt.toList) {
      for {
        child       <- metadataRoot / *
        allowedVals <- MetadataEnumValues.get(child.localname)
        rawVal      <- child.stringValue.trimAllToOpt
        if ! allowedVals.contains(rawVal)
      } locally {
        issues += InvalidMetadataValue(child.localname, rawVal)
      }

      for {
        elemName <- List("available-from", "available-to")
        elem     <- metadataRoot / elemName
        rawDt    <- elem.attValueOpt("dateTime").flatMap(_.trimAllToOpt)
        if Try(OffsetDateTime.parse(rawDt)).isFailure
      } locally {
        issues += InvalidMetadataValue(s"$elemName/@dateTime", rawDt)
      }
    }

    issues.toList
  }

  private def checkOrphansAndMissingResourceSubElements(ctx: SafeFormDocContext): List[ValidationIssue] = {
    val issues = scala.collection.mutable.ListBuffer[ValidationIssue]()

    val viewBodyOpt = ctx.viewContainerElemOpt

    val templateIterationNames: Set[String] =
      (
        for {
          modelElem        <- ctx.modelElemOpt.toList
          instance         <- modelElem / XFORMS_INSTANCE_QNAME
          if FormRunner.isTemplateId(instance.id)
          instanceRootElem <- instance.firstChildOpt(*)
        } yield
          instanceRootElem.localname
      ).toSet

    def isIterationBindName(name: String): Boolean =
      templateIterationNames(name) || name.endsWith(frc.DefaultIterationSuffix)

    val referencedBindIds: Set[String] =
      viewBodyOpt.toList
        .descendant(*)
        .filterNot(FormRunner.isSectionTemplateContent)
        .flatMap(_.attValueOpt("bind").flatMap(_.trimAllToOpt))
        .toSet

    val sectionTemplateSectionNames: Set[String] =
      viewBodyOpt.toList
        .descendant(FRSectionTest)
        .filter(FormRunner.isSectionWithTemplateContent)
        .flatMap(_.idOpt)
        .flatMap(frc.controlNameFromIdOpt)
        .toSet

    // 1. Orphan binds (excluding iteration binds)
    for {
      topLevelBind <- ctx.topLevelBindElemOpt.toList
      bindElem     <- topLevelBind descendant (XFBindTest || FBBindTest)
    } locally {
      val bindNameOpt =
        bindElem.attValueOpt("name").flatMap(_.trimAllToOpt)
          .orElse(frc.controlNameFromIdOpt(bindElem.id))
      val bindIdOpt = bindElem.idOpt.flatMap(_.trimAllToOpt)

      val isIter = bindNameOpt.exists(isIterationBindName)
      val isReferenced =
        bindIdOpt.exists(referencedBindIds.contains) ||
        bindNameOpt.exists(n => referencedBindIds.contains(frc.bindId(n)))

      if (! isIter && ! isReferenced) {
        for (bindName <- bindNameOpt)
          issues += OrphanBind(bindName)
      }
    }

    // 2. Orphan data holders in fr-form-instance (excluding subtrees inside section templates)
    for {
      topLevelBind <- ctx.topLevelBindElemOpt
      dataRoot     <- ctx.formInstanceElemOpt.flatMap(_.firstChildOpt(*))
    } locally {
      def checkHolders(dataParent: NodeInfo, bindParent: NodeInfo): Unit = {
        val childBinds = (bindParent / (XFBindTest || FBBindTest)).toList
        val childBindsByRef: Map[String, NodeInfo] =
          childBinds.flatMap { b =>
            val refOpt =
              b.attValueOpt("ref")
                .orElse(b.attValueOpt("nodeset"))
                .flatMap(_.trimAllToOpt)
                .orElse(b.attValueOpt("name").flatMap(_.trimAllToOpt))
                .orElse(frc.controlNameFromIdOpt(b.id))
            refOpt.map(_ -> b)
          }.toMap

        for (holder <- dataParent / *) {
          val hName = holder.localname
          childBindsByRef.get(hName) match {
            case None =>
              issues += OrphanDataHolder(hName)
            case Some(matchingBind) =>
              // Only descend into container binds (those with child binds) and skip section-template sections;
              // leaf control data holders can legitimately contain structured sub-elements (e.g. wpaint, multi-attachment).
              val hasChildBinds = (matchingBind / (XFBindTest || FBBindTest)).nonEmpty
              if (hasChildBinds && ! sectionTemplateSectionNames.contains(hName))
                checkHolders(holder, matchingBind)
          }
        }
      }

      checkHolders(dataRoot, topLevelBind)
    }

    // 3. Orphan resource holders & missing resource sub-elements
    val firstLangResourceOpt =
      ctx.resourcesInstanceElemOpt.flatMap(res => (res / "resources" / "resource").headOption)

    for (firstLangRes <- firstLangResourceOpt) {
      val viewControlNames: Set[String] =
        viewBodyOpt.toList
          .descendantOrSelf(*)
          .flatMap(_.idOpt)
          .flatMap(frc.controlNameFromIdOpt)
          .toSet

      val referencedResourceNames: Set[String] =
        (viewBodyOpt.toList ++ ctx.metadataRootElemOpt.toList)
          .flatMap(root => (root descendantOrSelf *).flatMap(e => (e /@ @*).map(_.stringValue) ++ List(e.stringValue)))
          .flatMap(s => FormResourceRefRegex.findAllMatchIn(s).map(_.group(1)))
          .toSet

      val holdersByName: Map[String, Map[String, Int]] =
        (firstLangRes / *).map { holder =>
          holder.localname -> (holder / *).groupBy(_.localname).view.mapValues(_.size).toMap
        }.toMap

      for (holderName <- holdersByName.keys.toList.sorted) {
        if (! viewControlNames.contains(holderName) && ! referencedResourceNames.contains(holderName))
          issues += OrphanResourceHolder(holderName)
      }

      // Missing resource sub-elements referenced by `$form-resources/<name>/<subelem>` (or `alert[N]`)
      for {
        viewBody <- viewBodyOpt.toList
        elem     <- viewBody descendant *
        lhha     <- elem / ResourcePointerElemTest
        refValue <- lhha.attValueOpt("ref")
        m        <- FormResourceSubElemRefRegex.findFirstMatchIn(refValue)
        resName  = m.group(1)
        subElem  = m.group(2)
        idxOpt   = Option(m.group(3)).flatMap(_.toIntOption)
        if CheckedResourceSubElements.contains(subElem)
        subElemCounts <- holdersByName.get(resName)
      } locally {
        val controlName = elem.idOpt.flatMap(frc.controlNameFromIdOpt).getOrElse(resName)
        val count       = subElemCounts.getOrElse(subElem, 0)
        idxOpt match {
          case Some(idx) if idx >= 1 && count < idx =>
            issues += MissingResourceSubElement(controlName, s"$subElem[$idx]")
          case None if count == 0 =>
            issues += MissingResourceSubElement(controlName, subElem)
          case _ =>
        }
      }
    }

    issues.toList
  }

  private val BodyValidationMappings: List[(Test, NodeInfo => Boolean, List[String], List[String])] = List(
    (FRContainerTest                                                      , FormRunner.isRepeat, List("min", "max", "freeze", "remove-constraint", "clear-constraint"), Nil),
    (FRNumberTest || FRCurrencyTest || FRPercentageTest                   , _ => true,           List("prefix", "suffix")                                             , Nil),
    ((FRRangeQName: Test) || xfQName("range")                             , _ => true,           List("start", "end", "step", "prefix", "suffix")                     , Nil),
    (FRRatingQName                                                        , _ => true,           List("max")                                                          , Nil),
    (FRScaleQName                                                         , _ => true,           List("start", "end", "start-label", "end-label")                     , Nil),
    (FRHyperlinkQName                                                     , _ => true,           List("href")                                                         , Nil),
    (FRQrCodeQName || FRBarcodeQName                                      , _ => true,           List("content")                                                      , Nil),
    (FRDataboundSelect1QName || FRDataboundSelect1SearchQName || QName("databound-select", FRNamespace) || QName("databound-select-search", FRNamespace), _ => true, List("resource"), Nil),
    (*                                                                    , _ => true,           List("selection")                                                    , Nil),
    (XFItemsetTest || XFItemTest || XFChoicesTest                         , _ => true,           Nil                                                                  , List("ref", "value", "label", "hint", "itemset-ref", "label-ref", "value-ref", "hint-ref")),
    (XFLabelTest || XFHelpTest || XFHintTest || XFAlertTest || XFValueTest, _ => true,           Nil                                                                  , List("ref", "value")),
  )

  private def currentFunctionLibrary: FunctionLibrary =
    inScopeContainingDocumentOpt
      .map(_.partAnalysis.functionLibrary)
      .getOrElse(FormRunner.componentsFunctionLibrary)

  private def compileExpression(
    xpathString     : String,
    namespaceMapping: NamespaceMapping,
    functionLibrary : FunctionLibrary,
    avt             : Boolean
  ): Expression =
    XPath.compileExpressionMinimal(
      staticContext = new ShareableXPathStaticContext(
        XPath.GlobalConfiguration,
        namespaceMapping,
        functionLibrary
      ),
      xpathString   = xpathString,
      avt           = avt
    )

  // --- Data Compatibility Comparison (#3985 / #5620) ---

  private val BuiltInDatatypeNamespaces: Set[String] = Set(
    "",
    XF,
    XS
  )

  private case class NormalizedDatatype(
    customNamespaceOpt: Option[String],
    localName         : String,
    rawDisplay        : String
  ) {
    def displayAgainst(other: NormalizedDatatype): String =
      if (rawDisplay != other.rawDisplay)
        rawDisplay
      else
        customNamespaceOpt.map(ns => s"{$ns}$localName").getOrElse(localName)
  }

  private case class BindDescriptor(
    name          : String,
    parentNameOpt : Option[String],
    repeatAncestry: List[String],
    storageKind   : BindStorageKind,
    isRepeated    : Boolean,
    datatype      : NormalizedDatatype,
    persist       : Boolean
  ) {
    def isContainer: Boolean = storageKind == BindStorageKind.Container
  }

  private case class ScopedComparisonDiff(
    incompatibleIssues: List[ValidationIssue],
    addedNames        : List[String],
    removedNames      : List[String],
    movedNames        : List[String]
  )

  private val CreatedWithOrNewerCallRegex =
    """(?:[A-Za-z_][A-Za-z0-9_.\-]*:)?created-with-or-newer\(\s*(?:'([^']*)'|"([^"]*)")\s*\)""".r

  def resolveEffectiveDataMigrationBehavior(
    currentFormRootElem             : NodeInfo,
    isPE                            : Boolean                       = Version.isPE,
    dataMigrationBehaviorOverrideOpt: Option[DataMigrationBehavior] = None
  ): Option[DataMigrationBehavior] =
    if (! isPE) {
      None
    } else if (dataMigrationBehaviorOverrideOpt.isDefined) {
      dataMigrationBehaviorOverrideOpt
    } else {
      val curCtx          = new SafeFormDocContext(currentFormRootElem.rootElement)
      val metadataRootOpt = curCtx.metadataRootElemOpt

      val fromMetadataOpt =
        metadataRootOpt
          .flatMap(_.elemValueOpt("data-migration"))
          .flatMap(_.trimAllToOpt)
          .flatMap(DataMigrationBehavior.withNameOption)

      fromMetadataOpt.orElse {
        val app            = metadataRootOpt.flatMap(_.elemValueOpt(Names.AppName)).flatMap(_.trimAllToOpt).getOrElse(PropertySet.StarToken)
        val form           = metadataRootOpt.flatMap(_.elemValueOpt(Names.FormName)).flatMap(_.trimAllToOpt).getOrElse(PropertySet.StarToken)
        val profileOpt     = metadataRootOpt.flatMap(_.elemValueOpt("property-profile")).flatMap(_.trimAllToOpt)
        val createdWithOpt = metadataRootOpt.flatMap(_.elemValueOpt(Names.CreatedWithVersion)).flatMap(_.trimAllToOpt)

        val propOpt =
          Try(
            FormRunner.formRunnerRawProperty(
              name               = "oxf.fr.detail.data-migration",
              appForm            = AppForm(app, form),
              propertyProfileOpt = profileOpt
            )
          ).toOption.flatten

        val evaluatedOpt =
          propOpt.flatMap { prop =>
            val raw = prop.stringValue.trimAllToEmpty
            DataMigrationBehavior.withNameOption(raw).orElse {
              if (raw.contains("{")) {
                val substituted =
                  CreatedWithOrNewerCallRegex.replaceAllIn(
                    raw,
                    m => {
                      val targetVer = Option(m.group(1)).getOrElse(m.group(2))
                      val matches   = createdWithOpt.exists(v => VersionSupport.compare(v, targetVer).exists(_ >= 0))
                      if (matches) "true()" else "false()"
                    }
                  )
                Try(
                  XPathCache.evaluateAsAvt(
                    contextItem        = currentFormRootElem.rootElement,
                    xpathString        = substituted,
                    namespaceMapping   = prop.namespaceMapping,
                    variableToValueMap = null,
                    functionLibrary    = currentFunctionLibrary,
                    functionContext    = null,
                    baseURI            = null,
                    locationData       = null,
                    reporter           = null
                  )
                ).toOption
                  .map(_.trimAllToEmpty)
                  .flatMap(DataMigrationBehavior.withNameOption)
              } else {
                None
              }
            }
          }

        Some(evaluatedOpt.getOrElse(DataMigrationBehavior.Disabled))
      }
    }

  def compareFormDefinitions(
    publishedFormRootElem           : NodeInfo,
    currentFormRootElem             : NodeInfo,
    currentToolboxOpt               : Option[NodeInfo]              = None,
    isPE                            : Boolean                       = Version.isPE,
    dataMigrationBehaviorOverrideOpt: Option[DataMigrationBehavior] = None
  ): (DataCompatibilityStatus, List[ValidationIssue]) = {

    val pubRoot = publishedFormRootElem.rootElement
    val curRoot = currentFormRootElem.rootElement
    val pubCtx  = new SafeFormDocContext(pubRoot)
    val curCtx  = new SafeFormDocContext(curRoot)

    val pubSectionTemplates: Map[String, URIQualifiedName] = extractSectionTemplateMap(pubCtx)
    val curSectionTemplates: Map[String, URIQualifiedName] = extractSectionTemplateMap(curCtx)

    val pubTopLevelPreview =
      extractBindDescriptorsFromScope(
        modelElemOpt                = pubCtx.modelElemOpt,
        topLevelBindElemOpt         = pubCtx.topLevelBindElemOpt,
        viewContainerElemOpt        = pubCtx.viewContainerElemOpt,
        excludedSubtreeSectionNames = Set.empty
      ).filter(_.persist)

    val curTopLevelPreview =
      extractBindDescriptorsFromScope(
        modelElemOpt                = curCtx.modelElemOpt,
        topLevelBindElemOpt         = curCtx.topLevelBindElemOpt,
        viewContainerElemOpt        = curCtx.viewContainerElemOpt,
        excludedSubtreeSectionNames = Set.empty
      ).filter(_.persist)

    val pubPreviewByName = pubTopLevelPreview.map(d => d.name -> d).toMap
    val curPreviewByName = curTopLevelPreview.map(d => d.name -> d).toMap

    // Sections present as persisted containers in both forms where at least one side uses a section template:
    // compare their inner binds within that section's isolated scope rather than in the top-level pool.
    val sharedTemplatedSections: List[String] =
      curTopLevelPreview
        .map(_.name)
        .filter { sectionName =>
          (pubSectionTemplates.contains(sectionName) || curSectionTemplates.contains(sectionName)) &&
          pubPreviewByName.get(sectionName).exists(_.isContainer) &&
          curPreviewByName.get(sectionName).exists(_.isContainer)
        }

    val sharedTemplatedSectionSet = sharedTemplatedSections.toSet

    val pubMainDescriptors =
      if (sharedTemplatedSectionSet.isEmpty)
        pubTopLevelPreview
      else
        extractBindDescriptorsFromScope(
          modelElemOpt                = pubCtx.modelElemOpt,
          topLevelBindElemOpt         = pubCtx.topLevelBindElemOpt,
          viewContainerElemOpt        = pubCtx.viewContainerElemOpt,
          excludedSubtreeSectionNames = sharedTemplatedSectionSet
        ).filter(_.persist)

    val curMainDescriptors =
      if (sharedTemplatedSectionSet.isEmpty)
        curTopLevelPreview
      else
        extractBindDescriptorsFromScope(
          modelElemOpt                = curCtx.modelElemOpt,
          topLevelBindElemOpt         = curCtx.topLevelBindElemOpt,
          viewContainerElemOpt        = curCtx.viewContainerElemOpt,
          excludedSubtreeSectionNames = sharedTemplatedSectionSet
        ).filter(_.persist)

    val mainDiff = compareScopedDescriptors(pubMainDescriptors, curMainDescriptors, namePrefix = "")

    val pubBindings: Map[URIQualifiedName, NodeInfo] =
      FormBuilderPublishComparison.indexSectionTemplateBindings(pubRoot / XHHeadTest / XBLXBLTest)

    val curBindings: Map[URIQualifiedName, NodeInfo] = {
      val fromInline = FormBuilderPublishComparison.indexSectionTemplateBindings(curRoot / XHHeadTest / XBLXBLTest)
      val fromToolbox =
        currentToolboxOpt
          .map { tb =>
            val root = tb.rootElement
            FormBuilderPublishComparison.indexSectionTemplateBindings((root / XHHeadTest / XBLXBLTest) ++ (root / XBLXBLTest))
          }
          .getOrElse(Map.empty)
      fromInline ++ fromToolbox
    }

    val sectionTemplateIssues  = scala.collection.mutable.ListBuffer[ValidationIssue]()
    val sectionTemplateAdded   = scala.collection.mutable.ListBuffer[String]()
    val sectionTemplateRemoved = scala.collection.mutable.ListBuffer[String]()
    val sectionTemplateMoved   = scala.collection.mutable.ListBuffer[String]()

    // Also flag newly added templated sections whose XBL binding cannot be resolved
    for {
      (sectionName, compQName) <- curSectionTemplates.toList.sortBy(_._1)
      if ! sharedTemplatedSectionSet(sectionName)
      if curPreviewByName.contains(sectionName)
      if ! curBindings.contains(compQName)
    } locally {
      sectionTemplateIssues += SectionTemplateBindingMissing(sectionName, compQName.localName)
    }

    for (sectionName <- sharedTemplatedSections) {
      val pubSectionDesc = pubPreviewByName(sectionName)
      val curSectionDesc = curPreviewByName(sectionName)

      val sectionContainerCompatible =
        pubSectionDesc.isRepeated == curSectionDesc.isRepeated &&
          pubSectionDesc.repeatAncestry == curSectionDesc.repeatAncestry

      if (sectionContainerCompatible) {
        val pubInnerEither = resolveSectionInnerDescriptors(
          ctx              = pubCtx,
          sectionName      = sectionName,
          templateQNameOpt = pubSectionTemplates.get(sectionName),
          bindings         = pubBindings
        )
        val curInnerEither = resolveSectionInnerDescriptors(
          ctx              = curCtx,
          sectionName      = sectionName,
          templateQNameOpt = curSectionTemplates.get(sectionName),
          bindings         = curBindings
        )

        (pubInnerEither, curInnerEither) match {
          case (_, Left(missingCurTemplate)) =>
            sectionTemplateIssues += SectionTemplateBindingMissing(sectionName, missingCurTemplate)
          case (Left(missingPubTemplate), _) =>
            sectionTemplateIssues += SectionTemplateBindingMissing(sectionName, missingPubTemplate)
          case (Right(pubInner), Right(curInner)) =>
            val scopedDiff = compareScopedDescriptors(pubInner, curInner, namePrefix = s"$sectionName/")
            sectionTemplateIssues  ++= scopedDiff.incompatibleIssues
            sectionTemplateAdded   ++= scopedDiff.addedNames
            sectionTemplateRemoved ++= scopedDiff.removedNames
            sectionTemplateMoved   ++= scopedDiff.movedNames
        }
      }
    }

    val allIncompatibleIssues = mainDiff.incompatibleIssues ++ sectionTemplateIssues.toList
    val allAddedNames         = mainDiff.addedNames         ++ sectionTemplateAdded.toList
    val allRemovedNames       = mainDiff.removedNames       ++ sectionTemplateRemoved.toList
    val allMovedNames         = mainDiff.movedNames         ++ sectionTemplateMoved.toList

    val hasStructuralChanges =
      allAddedNames.nonEmpty || allRemovedNames.nonEmpty || allMovedNames.nonEmpty

    if (allIncompatibleIssues.nonEmpty) {
      val migrationIssueOpt =
        hasStructuralChanges.option(DataMigrationRequired(allAddedNames, allRemovedNames, allMovedNames))
      (DataCompatibilityStatus.Incompatible, allIncompatibleIssues ++ migrationIssueOpt.toList)
    } else if (! hasStructuralChanges) {
      (DataCompatibilityStatus.Compatible, Nil)
    } else {
      val effectiveBehaviorOpt =
        resolveEffectiveDataMigrationBehavior(
          currentFormRootElem              = curRoot,
          isPE                             = isPE,
          dataMigrationBehaviorOverrideOpt = dataMigrationBehaviorOverrideOpt
        )

      effectiveBehaviorOpt match {
        case None =>
          // Orbeon Forms CE: Simple Data Migration is unavailable
          (
            DataCompatibilityStatus.MigrationUnavailable,
            List(DataMigrationRequired(allAddedNames, allRemovedNames, allMovedNames))
          )

        case Some(DataMigrationBehavior.Enabled) =>
          if (allRemovedNames.nonEmpty)
            (
              DataCompatibilityStatus.MigrationDataLoss,
              List(DataMigrationDataLoss(allAddedNames, allRemovedNames, allMovedNames))
            )
          else
            (
              DataCompatibilityStatus.MigrationEnabled,
              List(DataMigrationInfo(allAddedNames, allMovedNames))
            )

        case Some(DataMigrationBehavior.HolesOnly) if allRemovedNames.isEmpty && allMovedNames.isEmpty =>
          (
            DataCompatibilityStatus.MigrationEnabled,
            List(DataMigrationInfo(allAddedNames, Nil))
          )

        case Some(_) =>
          // `Disabled`, `Error`, or `HolesOnly` with moves/removals
          (
            DataCompatibilityStatus.MigrationDisabled,
            List(DataMigrationRequired(allAddedNames, allRemovedNames, allMovedNames))
          )
      }
    }
  }

  private def compareScopedDescriptors(
    pubDescriptors: List[BindDescriptor],
    curDescriptors: List[BindDescriptor],
    namePrefix    : String
  ): ScopedComparisonDiff = {

    def prefixed(name: String): String = s"$namePrefix$name"

    val pubByName = pubDescriptors.map(d => d.name -> d).toMap
    val curByName = curDescriptors.map(d => d.name -> d).toMap

    val incompatibleIssues         = scala.collection.mutable.ListBuffer[ValidationIssue]()
    val incompatibleNames          = scala.collection.mutable.Set[String]()

    for {
      cur <- curDescriptors
      pub <- pubByName.get(cur.name)
    } locally {
      val displayName = prefixed(cur.name)
      if (pub.storageKind != cur.storageKind) {
        incompatibleIssues += ControlStorageKindChanged(displayName, pub.storageKind, cur.storageKind)
        incompatibleNames  += cur.name
      } else if (cur.isContainer) {
        if (pub.isRepeated != cur.isRepeated) {
          incompatibleIssues += ContainerRepeatStatusChanged(displayName, pub.isRepeated, cur.isRepeated)
          incompatibleNames  += cur.name
        }
        if (pub.repeatAncestry != cur.repeatAncestry) {
          incompatibleIssues += ContainerRepeatAncestryChanged(displayName, pub.repeatAncestry, cur.repeatAncestry)
          incompatibleNames  += cur.name
        }
      } else {
        if (pub.repeatAncestry != cur.repeatAncestry) {
          incompatibleIssues += ControlRepeatAncestryChanged(displayName, pub.repeatAncestry, cur.repeatAncestry)
          incompatibleNames  += cur.name
        }
        if (cur.storageKind == BindStorageKind.ScalarValue && ! isDatatypeChangeCompatible(pub.datatype, cur.datatype)) {
          incompatibleIssues += IncompatibleDatatypeChange(
            displayName,
            pub.datatype.displayAgainst(cur.datatype),
            cur.datatype.displayAgainst(pub.datatype)
          )
          incompatibleNames += cur.name
        }
      }
    }

    val addedNames =
      curDescriptors
        .filterNot(d => pubByName.contains(d.name))
        .map(d => prefixed(d.name))

    val removedNames =
      pubDescriptors
        .filterNot(d => curByName.contains(d.name))
        .map(d => prefixed(d.name))

    val movedNames =
      curDescriptors.flatMap { cur =>
        pubByName.get(cur.name).collect {
          case pub
            if pub.repeatAncestry == cur.repeatAncestry &&
               pub.parentNameOpt  != cur.parentNameOpt  &&
               ! incompatibleNames(cur.name) =>
            prefixed(cur.name)
        }
      }

    ScopedComparisonDiff(
      incompatibleIssues = incompatibleIssues.toList,
      addedNames         = addedNames,
      removedNames       = removedNames,
      movedNames         = movedNames
    )
  }

  private def extractSectionTemplateMap(ctx: SafeFormDocContext): Map[String, URIQualifiedName] =
    (
      for {
        viewBody    <- ctx.viewContainerElemOpt.toList
        sectionElem <- viewBody.descendant(FRSectionTest)
        sectionName <- FormRunner.getControlNameOpt(sectionElem).toList
        compElem    <- FormRunner.findComponentElemForSection(sectionElem).toList
      } yield
        sectionName -> compElem.uriQualifiedName
    ).toMap

  private def resolveSectionInnerDescriptors(
    ctx             : SafeFormDocContext,
    sectionName     : String,
    templateQNameOpt: Option[URIQualifiedName],
    bindings        : Map[URIQualifiedName, NodeInfo]
  ): Either[String, List[BindDescriptor]] =
    templateQNameOpt match {
      case Some(compQName) =>
        bindings.get(compQName) match {
          case None =>
            Left(compQName.localName)
          case Some(bindingElem) =>
            val modelElemOpt        = (bindingElem / XBLImplementationTest / XFModelTest).headOption
            val topLevelBindElemOpt = modelElemOpt.flatMap(m => (m / (XFBindTest || FBBindTest)).find(_.idOpt.contains(Names.FormBinds)))
            val viewContainerOpt    = (bindingElem / (XBL -> "template")).headOption
            Right(
              extractBindDescriptorsFromScope(
                modelElemOpt                = modelElemOpt,
                topLevelBindElemOpt         = topLevelBindElemOpt,
                viewContainerElemOpt        = viewContainerOpt,
                excludedSubtreeSectionNames = Set.empty
              ).filter(_.persist)
            )
        }
      case None =>
        // Inline section (e.g. merged from or replaced by a section template): extract binds relative to `sectionName`
        val sectionBindOpt =
          ctx.topLevelBindElemOpt.toList
            .flatMap(_.descendant(XFBindTest || FBBindTest))
            .find { b =>
              b.attValueOpt("name").flatMap(_.trimAllToOpt)
                .orElse(frc.controlNameFromIdOpt(b.id))
                .contains(sectionName)
            }
        val sectionIterationNames: Set[String] =
          (
            for {
              modelElem        <- ctx.modelElemOpt.toList
              instance         <- modelElem / XFORMS_INSTANCE_QNAME
              if instance.id == frc.templateId(sectionName)
              instanceRootElem <- instance.firstChildOpt(*)
            } yield
              instanceRootElem.localname
          ).toSet + s"$sectionName${frc.DefaultIterationSuffix}"

        // If `sectionName` itself is repeated, unwrap its own iteration bind so inner descriptors stay relative to `sectionName`
        val effectiveRootBindOpt =
          sectionBindOpt.map { sb =>
            val directChildren = (sb / (XFBindTest || FBBindTest)).toList
            directChildren match {
              case List(onlyChild)
                if onlyChild.attValueOpt("name").flatMap(_.trimAllToOpt)
                  .orElse(frc.controlNameFromIdOpt(onlyChild.id))
                  .exists(sectionIterationNames.contains) =>
                onlyChild
              case _ =>
                sb
            }
          }
        val sectionElemOpt =
          ctx.viewContainerElemOpt.toList
            .flatMap(_.descendant(FRSectionTest))
            .find(s => FormRunner.getControlNameOpt(s).contains(sectionName))

        Right(
          extractBindDescriptorsFromScope(
            modelElemOpt                = ctx.modelElemOpt,
            topLevelBindElemOpt         = effectiveRootBindOpt,
            viewContainerElemOpt        = sectionElemOpt,
            excludedSubtreeSectionNames = Set.empty
          ).filter(_.persist)
        )
    }

  private def extractBindDescriptorsFromScope(
    modelElemOpt               : Option[NodeInfo],
    topLevelBindElemOpt        : Option[NodeInfo],
    viewContainerElemOpt       : Option[NodeInfo],
    excludedSubtreeSectionNames: Set[String]
  ): List[BindDescriptor] = {

    val templateIterationNames: Set[String] =
      (
        for {
          modelElem        <- modelElemOpt.toList
          instance         <- modelElem / XFORMS_INSTANCE_QNAME
          if FormRunner.isTemplateId(instance.id)
          instanceRootElem <- instance.firstChildOpt(*)
        } yield
          instanceRootElem.localname
      ).toSet

    val rootViewIdOpt = viewContainerElemOpt.flatMap(_.idOpt)

    val containerElemsInBody: List[NodeInfo] =
      viewContainerElemOpt.toList
        .descendant(FRContainerTest)
        .filterNot(e => rootViewIdOpt.isDefined && e.idOpt == rootViewIdOpt)
        .toList

    val containerNamesInBody: Set[String] =
      containerElemsInBody
        .flatMap(e => e.idOpt.flatMap(frc.controlNameFromIdOpt))
        .toSet

    val repeatedContainerNamesInBody: Set[String] =
      containerElemsInBody
        .filter(FormRunner.isRepeat)
        .flatMap(e => e.idOpt.flatMap(frc.controlNameFromIdOpt))
        .toSet

    val nonContainerControlsInBody: List[NodeInfo] =
      viewContainerElemOpt.toList
        .descendant(*)
        .filterNot(FormRunner.IsContainer)
        .filter(e => e.idOpt.exists(frc.isIdForControl))
        .toList

    val multipleAttachmentNamesInBody: Set[String] =
      nonContainerControlsInBody
        .filter(frc.isMultipleAttachmentControl)
        .flatMap(e => e.idOpt.flatMap(frc.controlNameFromIdOpt))
        .toSet

    val singleAttachmentNamesInBody: Set[String] =
      nonContainerControlsInBody
        .filter(e => frc.isAttachmentControl(e) && ! frc.isMultipleAttachmentControl(e))
        .flatMap(e => e.idOpt.flatMap(frc.controlNameFromIdOpt))
        .toSet

    def bindNameOpt(bind: NodeInfo): Option[String] =
      bind.attValueOpt("name").flatMap(_.trimAllToOpt)
        .orElse(frc.controlNameFromIdOpt(bind.id))

    def isIterationBind(bindName: String): Boolean =
      templateIterationNames(bindName) || bindName.endsWith(frc.DefaultIterationSuffix)

    def normalizeDatatype(bind: NodeInfo): NormalizedDatatype =
      bind.attValueOpt("type").flatMap(_.trimAllToOpt) match {
        case None =>
          NormalizedDatatype(None, "string", "string")
        case Some(raw) =>
          val resolvedOpt = Try(Option(bind.resolveQName(raw))).toOption.flatten
          resolvedOpt match {
            case Some(qn) =>
              val uri       = Option(qn.namespace.uri).getOrElse("")
              val localName = qn.localName
              if (BuiltInDatatypeNamespaces(uri))
                NormalizedDatatype(None, localName, localName)
              else
                NormalizedDatatype(Some(uri), localName, raw)
            case None =>
              val idx       = raw.indexOf(':')
              val localName = if (idx >= 0) raw.substring(idx + 1) else raw
              NormalizedDatatype(None, localName, raw)
          }
      }

    def isPersist(bind: NodeInfo): Boolean =
      ! (
        bind.attValueOpt(FRPersistQName).contains(FormRunner.FalseExpr) ||
        bind.attValueOpt(QName("persist", FBNamespace)).contains(FormRunner.FalseExpr)
      )

    def walkBinds(
      binds         : List[NodeInfo],
      parentNameOpt : Option[String],
      repeatAncestry: List[String]
    ): List[BindDescriptor] =
      binds.flatMap { bind =>
        bindNameOpt(bind) match {
          case None =>
            Nil
          case Some(bindName) =>
            val childBinds = (bind / (XFBindTest || FBBindTest)).toList
            if (isIterationBind(bindName)) {
              walkBinds(
                binds          = childBinds,
                parentNameOpt  = parentNameOpt,
                repeatAncestry = bindName :: repeatAncestry
              )
            } else {
              val isRepeated =
                childBinds.exists(cb => bindNameOpt(cb).exists(isIterationBind)) ||
                  repeatedContainerNamesInBody(bindName)
              val isContainer =
                childBinds.nonEmpty || containerNamesInBody(bindName)
              val storageKind =
                if (isContainer)
                  BindStorageKind.Container
                else if (multipleAttachmentNamesInBody(bindName))
                  BindStorageKind.MultipleAttachment
                else if (singleAttachmentNamesInBody(bindName))
                  BindStorageKind.SingleAttachment
                else
                  BindStorageKind.ScalarValue
              val descriptor =
                BindDescriptor(
                  name           = bindName,
                  parentNameOpt  = parentNameOpt,
                  repeatAncestry = repeatAncestry,
                  storageKind    = storageKind,
                  isRepeated     = isRepeated,
                  datatype       = normalizeDatatype(bind),
                  persist        = isPersist(bind)
                )
              if (excludedSubtreeSectionNames(bindName))
                List(descriptor)
              else
                descriptor :: walkBinds(
                  binds          = childBinds,
                  parentNameOpt  = Some(bindName),
                  repeatAncestry = repeatAncestry
                )
            }
        }
      }

    val topLevelChildBinds =
      topLevelBindElemOpt.toList.flatMap(b => (b / (XFBindTest || FBBindTest)).toList)

    walkBinds(topLevelChildBinds, parentNameOpt = None, repeatAncestry = Nil)
  }

  private val WideningNumericTypes: Set[String] = Set("decimal", "double", "float")

  private def isDatatypeChangeCompatible(fromDatatype: NormalizedDatatype, toDatatype: NormalizedDatatype): Boolean =
    (fromDatatype.customNamespaceOpt == toDatatype.customNamespaceOpt && fromDatatype.localName == toDatatype.localName) ||
      (toDatatype.customNamespaceOpt.isEmpty && toDatatype.localName == "string")                                        ||
      (fromDatatype.customNamespaceOpt.isEmpty && fromDatatype.localName == "integer" && toDatatype.customNamespaceOpt.isEmpty && WideningNumericTypes(toDatatype.localName))

  // --- Structural Validation (canonical deannotated form definition) ---

  private val AllowedHtmlChildNames: Set[(String, String)] = Set(
    XH -> "head",
    XH -> "body"
  )

  private val AllowedHeadChildNames: Set[(String, String)] = Set(
    XH  -> "title",
    XH  -> "style",
    XH  -> "link",
    XH  -> "meta",
    XH  -> "script",
    XF  -> "model",
    XBL -> "xbl"
  )

  private val AllowedDialogNames: Set[(String, String)] = Set(
    XXF -> "dialog",
    FR  -> "alert-dialog"
  )

  private val AllowedXhtmlBodyChildNames: Set[(String, String)] = Set(
    FR  -> "view",
    XH  -> "script",
    XH  -> "style"
  ) ++ AllowedDialogNames

  private val AllowedFrViewChildNames: Set[(String, String)] = Set(
    FR  -> "body",
    FR  -> "buttons",
    FR  -> "inner-buttons",
    XF  -> "label"
  ) ++ AllowedDialogNames

  private val AllowedModelChildNames: Set[(String, String)] = Set(
    XF  -> "instance",
    XF  -> "bind",
    XF  -> "submission",
    XF  -> "action",
    XF  -> "var",
    XF  -> "variable",
    XXF -> "var",
    XXF -> "variable",
    XS  -> "schema",
    FR  -> "listener",
    FR  -> "action",
    FR  -> "synchronize-repeated-content"
  )

  private val DiscouragedModelActionChildNames: Set[(String, String)] = Set(
    XF  -> "dispatch",
    XF  -> "setvalue",
    XF  -> "send",
    XF  -> "insert",
    XF  -> "delete",
    XF  -> "rebuild",
    XF  -> "recalculate",
    XF  -> "revalidate",
    XF  -> "refresh",
    XF  -> "reset",
    XF  -> "message",
    XF  -> "load",
    XF  -> "toggle",
    XF  -> "setfocus",
    XF  -> "setindex",
    XXF -> "show",
    XXF -> "hide",
    XXF -> "setvisited",
    XXF -> "log",
    XXF -> "script"
  )

  private val AllowedBindChildNames: Set[(String, String)] = Set(
    XF  -> "bind",
    XF  -> "constraint",
    XF  -> "type",
    XF  -> "required",
    XF  -> "relevant",
    XF  -> "readonly",
    XF  -> "calculate",
    XXF -> "default",
    XF  -> "var",
    XF  -> "variable",
    XXF -> "var",
    XXF -> "variable"
  )

  private val AllowedSectionLabelChildNames: Set[(String, String)] = Set(
    XF -> "label",
    XF -> "help",
    XF -> "hint",
    FR -> "short-label",
    FR -> "iteration-label",
    FR -> "add-iteration-label",
    FR -> "remove-iteration-label",
    FR -> "buttons"
  )

  private val AllowedGridLabelChildNames: Set[(String, String)] = Set(
    XF -> "label",
    FR -> "iteration-label",
    FR -> "add-iteration-label",
    FR -> "remove-iteration-label"
  )

  private val CoreXFormsControlNames: Set[(String, String)] = Set(
    XF  -> "input",
    XF  -> "textarea",
    XF  -> "secret",
    XF  -> "select",
    XF  -> "select1",
    XF  -> "output",
    XF  -> "trigger",
    XF  -> "submit",
    XF  -> "upload",
    XF  -> "range",
    XF  -> "group",
    XF  -> "switch",
    XF  -> "repeat",
    XXF -> "text"
  )

  private val SeparateLhhaLocalNames: Set[String] = Set("label", "hint", "help", "alert")

  private val DisallowedCellContainerNames: Set[(String, String)] = Set(
    FR -> "section",
    FR -> "grid",
    FR -> "view",
    FR -> "body",
    FR -> "c",
    FR -> "buttons",
    FR -> "inner-buttons"
  )

  private val CheckedControlChildNamespaces: Set[String] = Set(XF, FR, XXF)

  private val AllowedControlChildNames: Set[(String, String)] = Set(
    XF  -> "label",
    XF  -> "hint",
    XF  -> "help",
    XF  -> "alert",
    XF  -> "itemset",
    XF  -> "item",
    XF  -> "choices",
    XF  -> "value",
    XF  -> "copy",
    XF  -> "filename",
    XF  -> "mediatype",
    XF  -> "action",
    XF  -> "var",
    XF  -> "variable",
    XF  -> "setvalue",
    XF  -> "dispatch",
    XF  -> "send",
    XF  -> "insert",
    XF  -> "delete",
    XF  -> "toggle",
    XF  -> "setfocus",
    XF  -> "setindex",
    XF  -> "load",
    XF  -> "message",
    XF  -> "rebuild",
    XF  -> "recalculate",
    XF  -> "revalidate",
    XF  -> "refresh",
    XF  -> "reset",
    XXF -> "size",
    XXF -> "var",
    XXF -> "variable",
    XXF -> "show",
    XXF -> "hide",
    XXF -> "setvisited",
    XXF -> "log",
    XXF -> "script",
    FR  -> "text",
    FR  -> "index",
    FR  -> "param",
    FR  -> "short-label",
    FR  -> "filter",
    FR  -> "encrypt",
    FR  -> "label",
    FR  -> "hint",
    FR  -> "help",
    FR  -> "alert",
    FR  -> "value"
  )

  private val ValidRepeatAttributeValues: Set[String] = Set("content", "true")

  private val AllowedPersistedFbAttributes: Set[String] = Set("initial-iterations")

  private val AllowedSectionIdSuffixes: Set[String] = Set("section", "control")
  private val AllowedGridIdSuffixes   : Set[String] = Set("grid", "repeat", "control")
  private val AllowedControlIdSuffixes: Set[String] = Set("control")
  private val AllowedBindIdSuffixes   : Set[String] = Set("bind")

  private val StrictCheckedNamespaces: Set[String] = Set(XH, XF, FR, FB, XXF)

  private val AllowedSectionTemplateBindingChildNames: Set[(String, String)] = Set(
    XBL -> "handlers",
    XBL -> "implementation",
    XBL -> "template"
  )

  private val SectionTemplateElementSelectorRegex =
    """^([A-Za-z_][A-Za-z0-9_.\-]*)\|([A-Za-z_][A-Za-z0-9_.\-]*)$""".r

  private val LegacyHandlerControlMatchIfRegex =
    """^frf:controlMatchesNameAndLibrary\(event\('xxf:absolute-targetid'\),\s*\((?:'[^']*'(?:\s*,\s*'[^']*')*)?\),\s*'[^']*'\)$""".r

  private val DisallowedXblHandlerXPathAttNames: Set[String] = Set(
    "while", "iterate", "ref", "bind", "context", "type"
  )

  private val DisallowedXblDispatchXPathAttNames: Set[String] = Set(
    "if", "while", "iterate", "ref", "bind", "context", "targetref", "delay"
  )

  private def isLegacySectionTemplateDispatchHandler(handlerElem: NodeInfo): Boolean = {
    val ifAllowed =
      handlerElem.attValueOpt("if").flatMap(_.trimAllToOpt).forall(LegacyHandlerControlMatchIfRegex.matches)
    val noDisallowedHandlerAtts =
      ! (handlerElem /@ @*).exists(a => a.namespaceURI.isEmpty && DisallowedXblHandlerXPathAttNames(a.localname))
    val handlerKids = (handlerElem / *).toList

    ifAllowed &&
      noDisallowedHandlerAtts &&
      handlerKids.nonEmpty &&
      handlerKids.forall { d =>
        val dispatchName = d.attValue("name")
        val noDisallowedDispatchAtts =
          ! (d /@ @*).exists(a => a.namespaceURI.isEmpty && DisallowedXblDispatchXPathAttNames(a.localname))
        val propKids = (d / *).toList
        d.namespaceURI == XF &&
          d.localname == "dispatch" &&
          dispatchName.startsWith("fr-call-user-") &&
          dispatchName.endsWith("-action") &&
          noDisallowedDispatchAtts &&
          propKids.forall { p =>
            val pName = p.attValue("name")
            val pVal  = p.attValue("value").trimAllToEmpty
            val noDisallowedPropAtts =
              ! (p /@ @*).exists(a => a.namespaceURI.isEmpty && DisallowedXblDispatchXPathAttNames(a.localname))
            p.namespaceURI == XF &&
              p.localname == "property" &&
              (p / *).isEmpty &&
              noDisallowedPropAtts && (
                (pName == "action-source" && pVal == "event('xxf:absolute-targetid')") ||
                (pName == "fr-action-id"  && pVal == "concat('fr-action-', secure:randomHexId())")
              )
          }
      }
  }

  def validateFormStructure(
    formDefinitionRootElem: NodeInfo,
    bindingIndexOpt       : Option[BindingIndex[BindingDescriptor]] = None
  ): List[StructuralValidationError] = {

    val errors  = scala.collection.mutable.ListBuffer[StructuralValidationError]()
    val root    = formDefinitionRootElem.rootElement
    val ctx     = new SafeFormDocContext(root)

    // Lazy XBL component resolution (Form Builder BindingIndex and BindingLoader; user-defined inline <xbl:xbl> is disallowed)
    var loaderStateOpt: Option[(BindingIndex[org.orbeon.oxf.xforms.xbl.IndexableBinding], Set[String])] = None
    var loaderInitialized = false

    def toSaxAttributes(elem: NodeInfo): AttributesImpl = {
      val atts = new AttributesImpl
      for (att <- elem /@ @*) {
        atts.addAttribute(att.namespaceURI, att.localname, att.name, "CDATA", att.stringValue)
      }
      atts
    }

    def matchesDescriptorIndex(elem: NodeInfo, index: BindingIndex[BindingDescriptor]): Boolean = {
      val qName = elem.qName
      val atts  = BindingDescriptor.getAtts(elem)
      BindingDescriptor
        .findMostSpecificBinding(qName, BindingIndex.DatatypeMatch.Exclude, atts)(index)
        .isDefined ||
        index.iterateDescriptors.exists { d =>
          d.elementName.exists(n => n.namespace.uri == elem.namespaceURI && n.localName == elem.localname)
        }
    }

    def isKnownXblComponent(elem: NodeInfo): Boolean =
      bindingIndexOpt.exists(matchesDescriptorIndex(elem, _)) || {
          if (! loaderInitialized) {
            loaderInitialized = true
            loaderStateOpt =
              Try {
                val (idx, checkedPaths, _) =
                  BindingLoader.getUpToDateLibraryAndBaseline(GlobalBindingIndex.currentIndex, checkUpToDate = false)
                (idx, checkedPaths)
              }.toOption
          }
          loaderStateOpt match {
            case Some((idx, checkedPaths)) =>
              Try {
                val (newIdx, newCheckedPaths, bindingOpt) =
                  BindingLoader.findMostSpecificBinding(
                    checkedPaths = Some(checkedPaths),
                    uri          = elem.namespaceURI,
                    localname    = elem.localname,
                    atts         = toSaxAttributes(elem)
                  )(idx, Logger)
                loaderStateOpt = Some((newIdx, newCheckedPaths))
                bindingOpt.isDefined
              }.getOrElse(false)
            case None =>
              false
          }
        }

    // 1. Root <xh:html>, <xh:head>, <xh:body> and top-level skeleton
    if (root.localname != "html" || root.namespaceURI != XH)
      errors += StructuralValidationError(
        message = "Root element must be <xh:html> in namespace \"http://www.w3.org/1999/xhtml\".",
        code    = "missing-html-root"
      )
    else {
      for (child <- root / *) {
        if (! AllowedHtmlChildNames.contains(child.namespaceURI -> child.localname))
          errors += StructuralValidationError(
            message = s"Unexpected element <${child.name}> under <xh:html>.",
            code    = "unexpected-element"
          )
      }
    }

    val headElemOpt = (root / (XH -> "head")).headOption
    if (headElemOpt.isEmpty)
      errors += StructuralValidationError(
        message = "Missing <xh:head> element under <xh:html>.",
        code    = "missing-head"
      )
    else {
      for (headElem <- headElemOpt.toList) {
        for {
          child <- headElem / *
          if StrictCheckedNamespaces.contains(child.namespaceURI) || child.namespaceURI.isEmpty
          if ! AllowedHeadChildNames.contains(child.namespaceURI -> child.localname)
        } locally {
          errors += StructuralValidationError(
            message = s"Unexpected element <${child.name}> inside <xh:head>.",
            code    = "unexpected-element"
          )
        }

        // Prevent user-defined inline XBL components in <xh:head> (#5746): only untampered section-template
        // `<xbl:binding class="fr-section-component">` elements from a section template library namespace are allowed.
        for (xblElem <- headElem / (XBL -> "xbl")) {
          val xblChildren = (xblElem / *).toList
          if (xblChildren.isEmpty) {
            errors += StructuralValidationError(
              message = "Empty <xbl:xbl> element is not allowed in <xh:head>; user-defined inline XBL components are not permitted.",
              code    = "disallowed-inline-xbl"
            )
          } else {
            for (child <- xblChildren) {
              if ((child.namespaceURI -> child.localname) != (XBL -> "binding")) {
                errors += StructuralValidationError(
                  message = s"Element <${child.name}> is not allowed inside <xbl:xbl> in <xh:head>; user-defined inline XBL components are not permitted.",
                  code    = "disallowed-inline-xbl"
                )
              } else {
                val isSectionComponent = child.attClasses("fr-section-component")
                val hasValidSectionTemplateSelector =
                  child.attValueOpt("element").map(_.trimAllToEmpty).exists {
                    case SectionTemplateElementSelectorRegex(prefix, _) =>
                      child.namespaceMappings.toMap.get(prefix).exists(uri => FormRunner.findAppFromSectionTemplateUri(uri).isDefined)
                    case _ =>
                      false
                  }
                val hasXxblAttOnBinding =
                  (child /@ @*).exists(_.namespaceURI == XXBL_NAMESPACE_URI)
                val bindingKids = (child / *).toList
                val hasOnlyAllowedKids =
                  bindingKids.forall(k => AllowedSectionTemplateBindingChildNames.contains(k.namespaceURI -> k.localname))
                val implElems = (child / (XBL -> "implementation")).toList
                val tmplElems = (child / (XBL -> "template")).toList
                val hasXxblAttOnTemplate =
                  tmplElems.exists(t => (t /@ @*).exists(_.namespaceURI == XXBL_NAMESPACE_URI))
                val handlersValid =
                  (child / (XBL -> "handlers") / *).forall { h =>
                    ((h.namespaceURI -> h.localname) == (FR -> "listener") && h.attValue("version") == "2018.2") ||
                    ((h.namespaceURI -> h.localname) == (XBL -> "handler") && isLegacySectionTemplateDispatchHandler(h))
                  }

                if (
                  ! isSectionComponent          ||
                  ! hasValidSectionTemplateSelector ||
                  hasXxblAttOnBinding           ||
                  ! hasOnlyAllowedKids          ||
                  implElems.size != 1           ||
                  tmplElems.size != 1           ||
                  hasXxblAttOnTemplate          ||
                  ! handlersValid
                ) {
                  val desc = child.attValueOpt("element").orElse(child.idOpt).map(v => s" \"$v\"").getOrElse("")
                  errors += StructuralValidationError(
                    message = s"User-defined inline XBL binding$desc in <xh:head> is not allowed.",
                    code    = "disallowed-inline-xbl"
                  )
                }
              }
            }
          }
        }
      }
    }

    val xhtmlBodyElemOpt = (root / (XH -> "body")).headOption
    if (xhtmlBodyElemOpt.isEmpty)
      errors += StructuralValidationError(
        message = "Missing <xh:body> element under <xh:html>.",
        code    = "missing-body"
      )

    // 2. <xf:model id="fr-form-model">, model grammar, and required instances & binds
    ctx.modelElemOpt match {
      case None =>
        errors += StructuralValidationError(
          message = "Missing <xf:model id=\"fr-form-model\"> element in <xh:head>.",
          code    = "missing-model"
        )
      case Some(modelElem) =>
        for {
          child <- modelElem / *
          if StrictCheckedNamespaces.contains(child.namespaceURI) || child.namespaceURI.isEmpty
          pair = child.namespaceURI -> child.localname
          if ! AllowedModelChildNames.contains(pair)
        } locally {
          if (DiscouragedModelActionChildNames.contains(pair))
            errors += StructuralValidationError(
              message  = s"Custom XForms action <${child.name}> directly inside <xf:model id=\"fr-form-model\"> is discouraged; prefer Form Builder actions (<fr:listener>/<fr:action>) when possible.",
              code     = "custom-model-action",
              severity = ValidationSeverity.Info,
              blocking = false
            )
          else
            errors += StructuralValidationError(
              message = s"Unexpected element <${child.name}> inside <xf:model id=\"fr-form-model\">.",
              code    = "unexpected-element"
            )
        }

        ctx.formInstanceElemOpt match {
          case None =>
            errors += StructuralValidationError(
              message = "Missing <xf:instance id=\"fr-form-instance\"> in model.",
              code    = "missing-form-instance"
            )
          case Some(formInstance) =>
            if ((formInstance / *).headOption.isEmpty)
              errors += StructuralValidationError(
                message = "<xf:instance id=\"fr-form-instance\"> must contain a root element.",
                code    = "empty-form-instance"
              )
        }

        if (ctx.metadataInstanceElemOpt.isEmpty)
          errors += StructuralValidationError(
            message = "Missing <xf:instance id=\"fr-form-metadata\"> in model.",
            code    = "missing-metadata-instance"
          )

        ctx.resourcesInstanceElemOpt match {
          case None =>
            errors += StructuralValidationError(
              message = "Missing <xf:instance id=\"fr-form-resources\"> in model.",
              code    = "missing-resources-instance"
            )
          case Some(resInstance) =>
            val resourceElems = (resInstance / "resources" / "resource").toList
            if (resourceElems.isEmpty) {
              errors += StructuralValidationError(
                message = "<xf:instance id=\"fr-form-resources\"> must contain at least one <resource xml:lang=\"...\"> element.",
                code    = "missing-resource-elements"
              )
            } else {
              val seenLangs = scala.collection.mutable.Set[String]()
              for (resElem <- resourceElems) {
                resElem.attValueOpt(XMLLangQName).flatMap(_.trimAllToOpt) match {
                  case None =>
                    errors += StructuralValidationError(
                      message = "<resource> element in <fr-form-resources> is missing an xml:lang attribute.",
                      code    = "missing-resource-lang"
                    )
                  case Some(lang) =>
                    if (! seenLangs.add(lang))
                      errors += StructuralValidationError(
                        message = s"Duplicate language \"$lang\" in <fr-form-resources>.",
                        code    = "duplicate-resource-lang"
                      )
                }
              }

              if (resourceElems.size > 1) {
                val firstLangHolderNames = (resourceElems.head / *).map(_.localname).toSet
                for {
                  resElem <- resourceElems.tail
                  lang    = resElem.attValueOpt(XMLLangQName).getOrElse("")
                  names   = (resElem / *).map(_.localname).toSet
                  missing = firstLangHolderNames -- names
                  extra   = names -- firstLangHolderNames
                  diff    <- (missing ++ extra).toList.sorted
                } locally {
                  errors += StructuralValidationError(
                    message     = s"Resource holder <$diff> is inconsistent across languages (in language \"$lang\").",
                    code        = "inconsistent-resources",
                    controlName = Some(diff)
                  )
                }
              }
            }
        }

        ctx.topLevelBindElemOpt match {
          case None =>
            errors += StructuralValidationError(
              message = "Missing <xf:bind id=\"fr-form-binds\"> in model.",
              code    = "missing-form-binds"
            )
          case Some(topLevelBind) =>
            for {
              bindElem <- topLevelBind descendantOrSelf XFBindTest
              child    <- bindElem / *
              if ! AllowedBindChildNames.contains(child.namespaceURI -> child.localname)
            } locally {
              val bindNameOpt = bindElem.attValueOpt("name").flatMap(_.trimAllToOpt).orElse(frc.controlNameFromIdOpt(bindElem.id))
              errors += StructuralValidationError(
                message     = s"Unexpected element <${child.name}> inside <xf:bind${bindElem.idOpt.map(id => s" id=\"$id\"").getOrElse("")}>.",
                code        = "unexpected-element",
                controlName = bindNameOpt
              )
            }
        }
    }

    // 3. <xh:body>/<fr:view>/<fr:body> strict hierarchy
    val frViewElemOpt: Option[NodeInfo] =
      xhtmlBodyElemOpt.flatMap(b => (b / (FR -> "view")).headOption)

    for (xhtmlBody <- xhtmlBodyElemOpt) {
      if (frViewElemOpt.isEmpty)
        errors += StructuralValidationError(
          message = "Missing <fr:view> element under <xh:body>.",
          code    = "missing-fr-view"
        )
      for {
        child <- xhtmlBody / *
        if ! AllowedXhtmlBodyChildNames.contains(child.namespaceURI -> child.localname)
      } locally {
        errors += StructuralValidationError(
          message = s"Unexpected element <${child.name}> inside <xh:body>.",
          code    = "unexpected-element"
        )
      }
    }

    val strictFrBodyElemOpt: Option[NodeInfo] =
      frViewElemOpt.flatMap(v => (v / (FR -> "body")).headOption)

    for (frView <- frViewElemOpt) {
      if (strictFrBodyElemOpt.isEmpty)
        errors += StructuralValidationError(
          message = "Missing <fr:body> element inside <xh:body>/<fr:view>.",
          code    = "missing-fr-body"
        )
      for {
        child <- frView / *
        if ! AllowedFrViewChildNames.contains(child.namespaceURI -> child.localname)
      } locally {
        errors += StructuralValidationError(
          message = s"Unexpected element <${child.name}> inside <fr:view>.",
          code    = "unexpected-element"
        )
      }
    }

    // 4. Unprefixed (no-namespace) elements inside <xh:body> & leaked fb:* design-time annotations
    for {
      xhtmlBody <- xhtmlBodyElemOpt.toList
      elem      <- xhtmlBody descendant *
      if elem.namespaceURI.isEmpty && elem.ancestor(XFORMS_INSTANCE_QNAME).isEmpty
    } locally {
      errors += StructuralValidationError(
        message = s"Element <${elem.localname}> inside <xh:body> has no XML namespace.",
        code    = "element-without-namespace"
      )
    }

    val fbCheckRoots = ctx.modelElemOpt.toList ++ xhtmlBodyElemOpt.toList
    for {
      checkRoot <- fbCheckRoots
      elem      <- checkRoot descendantOrSelf *
      if elem.ancestor(XFORMS_INSTANCE_QNAME).isEmpty && elem.ancestor(XSSchemaTest).isEmpty
    } locally {
      if (elem.namespaceURI == FB) {
        errors += StructuralValidationError(
          message = s"Unexpected Form Builder annotation element <${elem.name}> in form definition.",
          code    = "unexpected-fb-annotation"
        )
      }
      for {
        att <- elem /@ @*
        if att.namespaceURI == FB && ! AllowedPersistedFbAttributes.contains(att.localname)
      } locally {
        errors += StructuralValidationError(
          message = s"Unexpected Form Builder annotation attribute ${att.name} on <${elem.name}>.",
          code    = "unexpected-fb-annotation"
        )
      }
    }

    // 5. Strict view element grammar & generic component resolution inside <fr:body>
    def validateControlChildren(controlElem: NodeInfo, controlNameOpt: Option[String]): Unit =
      for {
        child <- controlElem / *
        if CheckedControlChildNamespaces.contains(child.namespaceURI)
        if ! AllowedControlChildNames.contains(child.namespaceURI -> child.localname)
      } locally {
        errors += StructuralValidationError(
          message     = s"Unexpected element <${child.name}> inside <${controlElem.name}>.",
          code        = "unexpected-element",
          controlName = controlNameOpt
        )
      }

    def validateCellContent(cellElem: NodeInfo, gridNameOpt: Option[String]): Unit = {
      val childControls = (cellElem / *).toList
      if (childControls.size > 1)
        errors += StructuralValidationError(
          message     = s"Grid cell in ${gridNameOpt.map(n => s"\"$n\"").getOrElse("grid")} contains ${childControls.size} controls (at most 1 is allowed).",
          code        = "multiple-controls-in-cell",
          controlName = gridNameOpt
        )

      for (ctrl <- childControls) {
        if (ctrl.namespaceURI.nonEmpty) {
          val ctrlNameOpt = ctrl.idOpt.flatMap(frc.controlNameFromIdOpt)
          val pair        = ctrl.namespaceURI -> ctrl.localname
          val isSeparateLhha =
            ctrl.namespaceURI == XF && SeparateLhhaLocalNames.contains(ctrl.localname) && ctrl.hasAtt("for")

          if (DisallowedCellContainerNames.contains(pair)) {
            errors += StructuralValidationError(
              message     = s"Element <${ctrl.name}> is not allowed inside a grid cell.",
              code        = "unexpected-element",
              controlName = ctrlNameOpt.orElse(gridNameOpt)
            )
          } else if (CoreXFormsControlNames.contains(pair) || isSeparateLhha || isKnownXblComponent(ctrl)) {
            validateControlChildren(ctrl, ctrlNameOpt)
          } else if (! StrictCheckedNamespaces.contains(ctrl.namespaceURI)) {
            errors += StructuralValidationError(
              message     = s"Unknown external component <${ctrl.name}> (namespace \"${ctrl.namespaceURI}\") inside grid cell.",
              code        = "unknown-external-component",
              controlName = ctrlNameOpt.orElse(gridNameOpt),
              severity    = ValidationSeverity.Warning,
              blocking    = false
            )
          } else {
            errors += StructuralValidationError(
              message     = s"Unknown component or element <${ctrl.name}> inside grid cell.",
              code        = "unknown-component",
              controlName = ctrlNameOpt.orElse(gridNameOpt)
            )
          }
        }
      }
    }

    def validateGrid(gridElem: NodeInfo): Unit = {
      val gridNameOpt = gridElem.idOpt.flatMap(frc.controlNameFromIdOpt)
      val maxColumns  = NodeInfoCell.NodeInfoCellOps.maxGridWidth(gridElem)
      val directKids  = (gridElem / *).toList
      val cCells      = directKids.filter(c => c.namespaceURI == FR && c.localname == "c")
      val trRows      = directKids.filter(c => c.namespaceURI == XH && c.localname == "tr")

      if (cCells.nonEmpty && trRows.nonEmpty)
        errors += StructuralValidationError(
          message     = s"Grid ${gridNameOpt.map(n => s"\"$n\"").getOrElse("")} mixes <fr:c> cells and legacy <xh:tr> rows.",
          code        = "mixed-grid-markup",
          controlName = gridNameOpt
        )

      for (child <- directKids) {
        val pair = child.namespaceURI -> child.localname
        if (pair != (FR -> "c") && pair != (XH -> "tr") && ! AllowedGridLabelChildNames.contains(pair)) {
          errors += StructuralValidationError(
            message     = s"Unexpected element <${child.name}> inside <fr:grid>.",
            code        = "unexpected-element",
            controlName = gridNameOpt
          )
        }
      }

      // 12/24-column <fr:c> cells: coordinates, bounds, overlap, and content
      val occupiedSlots = scala.collection.mutable.Set[(Int, Int)]()
      for (cell <- cCells) {
        validateCellContent(cell, gridNameOpt)

        cell.attValueOpt("vertical-align").foreach { rawVal =>
          val trimmed = rawVal.trimAllToEmpty
          if (! FormBuilder.AllowedVerticalAlignValues.contains(trimmed))
            errors += StructuralValidationError(
              message     = s"Grid cell in ${gridNameOpt.map(n => s"\"$n\"").getOrElse("grid")} has invalid vertical-align=\"$rawVal\" (expected \"top\", \"middle\", or \"bottom\").",
              code        = "invalid-cell-vertical-align",
              controlName = gridNameOpt
            )
        }

        cell.attValueOpt("horizontal-align").foreach { rawVal =>
          val trimmed = rawVal.trimAllToEmpty
          if (! FormBuilder.AllowedHorizontalAlignValues.contains(trimmed))
            errors += StructuralValidationError(
              message     = s"Grid cell in ${gridNameOpt.map(n => s"\"$n\"").getOrElse("grid")} has invalid horizontal-align=\"$rawVal\" (expected \"left\", \"center\", \"right\", or \"full\").",
              code        = "invalid-cell-horizontal-align",
              controlName = gridNameOpt
            )
        }

        val xOpt = cell.attValueOpt("x").flatMap(_.trimAllToOpt).flatMap(_.toIntOption)
        val yOpt = cell.attValueOpt("y").flatMap(_.trimAllToOpt).flatMap(_.toIntOption)
        val wOpt = cell.attValueOpt("w").flatMap(_.trimAllToOpt) match {
          case None    => Some(1)
          case Some(s) => s.toIntOption
        }
        val hOpt = cell.attValueOpt("h").flatMap(_.trimAllToOpt) match {
          case None    => Some(1)
          case Some(s) => s.toIntOption
        }

        (xOpt, yOpt, wOpt, hOpt) match {
          case (Some(x), Some(y), Some(w), Some(h))
            if x >= 1 && y >= 1 && w >= 1 && h >= 1 && (x + w - 1) <= maxColumns =>
            var overlapped = false
            for {
              iy <- y until (y + h)
              ix <- x until (x + w)
            } locally {
              if (! occupiedSlots.add((ix, iy)))
                overlapped = true
            }
            if (overlapped)
              errors += StructuralValidationError(
                message     = s"Grid cell (x=\"$x\", y=\"$y\", w=\"$w\", h=\"$h\") overlaps another cell in ${gridNameOpt.map(n => s"grid \"$n\"").getOrElse("grid")}.",
                code        = "overlapping-grid-cells",
                controlName = gridNameOpt
              )
          case _ =>
            errors += StructuralValidationError(
              message     = s"Grid cell in ${gridNameOpt.map(n => s"\"$n\"").getOrElse("grid")} has invalid coordinates (x=\"${cell.attValue("x")}\", y=\"${cell.attValue("y")}\", w=\"${cell.attValue("w")}\"${cell.attValueOpt("h").map(h => s", h=\"$h\"").getOrElse("")}).",
              code        = "invalid-cell-coordinates",
              controlName = gridNameOpt
            )
        }
      }

      // Legacy <xh:tr>/<xh:td> rows
      for (tr <- trRows) {
        for (trChild <- tr / *) {
          if (trChild.namespaceURI == XH && trChild.localname == "td") {
            validateCellContent(trChild, gridNameOpt)
          } else {
            errors += StructuralValidationError(
              message     = s"Unexpected element <${trChild.name}> inside <xh:tr> in grid.",
              code        = "unexpected-element",
              controlName = gridNameOpt
            )
          }
        }
      }
    }

    def validateSection(sectionElem: NodeInfo): Unit = {
      val sectionNameOpt    = sectionElem.idOpt.flatMap(frc.controlNameFromIdOpt)
      val directKids        = (sectionElem / *).toList
      val hasTemplateChild  = directKids.exists(FormRunner.isSectionTemplateContent)
      val hasGridOrSection  = directKids.exists(c => (c.namespaceURI == FR) && (c.localname == "grid" || c.localname == "section"))

      if (hasTemplateChild && hasGridOrSection)
        errors += StructuralValidationError(
          message     = s"Section ${sectionNameOpt.map(n => s"\"$n\"").getOrElse("")} cannot mix section template content with grids or nested sections.",
          code        = "mixed-section-template-content",
          controlName = sectionNameOpt
        )

      for (child <- directKids) {
        val pair = child.namespaceURI -> child.localname
        if (pair == (FR -> "grid")) {
          validateGrid(child)
        } else if (pair == (FR -> "section")) {
          validateSection(child)
        } else if (AllowedSectionLabelChildNames.contains(pair) || AllowedDialogNames.contains(pair)) {
          // Valid section label/help/hint/buttons or dialog
        } else if (FormRunner.isSectionTemplateContent(child)) {
          // Valid section template content element
        } else if (! StrictCheckedNamespaces.contains(child.namespaceURI) && child.namespaceURI.nonEmpty) {
          if (! isKnownXblComponent(child))
            errors += StructuralValidationError(
              message     = s"Unknown external component <${child.name}> (namespace \"${child.namespaceURI}\") inside <fr:section>.",
              code        = "unknown-external-component",
              controlName = sectionNameOpt,
              severity    = ValidationSeverity.Warning,
              blocking    = false
            )
        } else {
          errors += StructuralValidationError(
            message     = s"Unexpected element <${child.name}> inside <fr:section>.",
            code        = "unexpected-element",
            controlName = sectionNameOpt
          )
        }
      }
    }

    for (viewBody <- strictFrBodyElemOpt) {
      for (child <- viewBody / *) {
        val pair = child.namespaceURI -> child.localname
        if (pair == (FR -> "section")) {
          validateSection(child)
        } else if (AllowedDialogNames.contains(pair)) {
          // Valid dialog inside <fr:body>
        } else {
          errors += StructuralValidationError(
            message = s"Unexpected element <${child.name}> inside <fr:body> (expected <fr:section>).",
            code    = "unexpected-element"
          )
        }
      }
    }

    // 6. Duplicate IDs, allowed ID suffixes, duplicate control/bind names, and invalid NCNames
    def isDialogElem(elem: NodeInfo): Boolean =
      AllowedDialogNames.contains(elem.namespaceURI -> elem.localname)

    def isInsideDialog(elem: NodeInfo): Boolean =
      elem.ancestor(*).exists(isDialogElem)

    def isDirectGridCellChild(elem: NodeInfo): Boolean =
      elem.parentOption.exists { p =>
        (p.namespaceURI == FR && p.localname == "c") ||
        (p.namespaceURI == XH && p.localname == "td")
      }

    def hasAllowedIdSuffix(id: String, allowedSuffixes: Set[String]): Boolean = {
      val idx = id.lastIndexOf('-')
      idx > 0 && allowedSuffixes.contains(id.substring(idx + 1))
    }

    val seenIds = scala.collection.mutable.Set[String]()
    for {
      idRoot <- ctx.modelElemOpt.toList ++ xhtmlBodyElemOpt.toList
      elem   <- idRoot descendantOrSelf *
      if elem.ancestor(XFORMS_INSTANCE_QNAME).isEmpty && elem.ancestor(XSSchemaTest).isEmpty && elem.ancestor(XBLXBLTest).isEmpty
      idVal  <- elem.idOpt.flatMap(_.trimAllToOpt)
    } locally {
      if (! seenIds.add(idVal))
        errors += StructuralValidationError(
          message     = s"Duplicate id \"$idVal\" in form definition.",
          code        = "duplicate-id",
          controlName = frc.controlNameFromIdOpt(idVal)
        )
    }

    val seenControlNames = scala.collection.mutable.Set[String]()
    for {
      viewBody <- strictFrBodyElemOpt.toList
      elem     <- viewBody descendant *
      if ! FormRunner.isSectionTemplateContent(elem)
    } locally {
      if (! isInsideDialog(elem)) {
        if (FormRunner.IsSection(elem)) {
          elem.idOpt.map(_.trimAllToEmpty) match {
            case None | Some("") =>
              errors += StructuralValidationError(
                message = "Section <fr:section> is missing an id attribute.",
                code    = "invalid-control-id"
              )
            case Some(idVal) if ! hasAllowedIdSuffix(idVal, AllowedSectionIdSuffixes) =>
              errors += StructuralValidationError(
                message = s"Section id \"$idVal\" must end with \"-section\" (or \"-control\").",
                code    = "invalid-control-id"
              )
            case _ =>
          }
        } else if (FormRunner.IsGrid(elem)) {
          for (idVal <- elem.idOpt.map(_.trimAllToEmpty) if ! hasAllowedIdSuffix(idVal, AllowedGridIdSuffixes))
            errors += StructuralValidationError(
              message = s"Grid id \"$idVal\" must end with \"-grid\" (or \"-repeat\", \"-control\").",
              code    = "invalid-control-id"
            )
        } else if (isDirectGridCellChild(elem)) {
          val isSeparateLhha =
            elem.namespaceURI == XF && SeparateLhhaLocalNames.contains(elem.localname) && elem.hasAtt("for")
          if (isSeparateLhha) {
            for (idVal <- elem.idOpt.map(_.trimAllToEmpty) if ! hasAllowedIdSuffix(idVal, Set(elem.localname)))
              errors += StructuralValidationError(
                message = s"Separate ${elem.localname} id \"$idVal\" must end with \"-${elem.localname}\".",
                code    = "invalid-control-id"
              )
          } else {
            for (idVal <- elem.idOpt.map(_.trimAllToEmpty) if ! hasAllowedIdSuffix(idVal, AllowedControlIdSuffixes))
              errors += StructuralValidationError(
                message = s"Control id \"$idVal\" must end with \"-control\".",
                code    = "invalid-control-id"
              )
          }
        }
      }

      for (controlName <- elem.idOpt.flatMap(frc.controlNameFromIdOpt)) {
        if (! SaxonUtils.isValidNCName(controlName))
          errors += StructuralValidationError(
            message     = s"Control name \"$controlName\" is not a valid XML NCName.",
            code        = "invalid-control-name",
            controlName = Some(controlName)
          )
        else if (controlName.endsWith(frc.DefaultIterationSuffix))
          errors += StructuralValidationError(
            message     = s"Control name \"$controlName\" must not end with \"${frc.DefaultIterationSuffix}\".",
            code        = "invalid-control-name",
            controlName = Some(controlName)
          )
        else if (! seenControlNames.add(controlName))
          errors += StructuralValidationError(
            message     = s"Duplicate control name \"$controlName\" in form body.",
            code        = "duplicate-control-name",
            controlName = Some(controlName)
          )
      }
    }

    val seenBindNames = scala.collection.mutable.Set[String]()
    for {
      topLevelBind <- ctx.topLevelBindElemOpt.toList
      bindElem     <- topLevelBind descendant XFBindTest
    } locally {
      for (idVal <- bindElem.idOpt.map(_.trimAllToEmpty) if ! hasAllowedIdSuffix(idVal, AllowedBindIdSuffixes))
        errors += StructuralValidationError(
          message = s"Bind id \"$idVal\" must end with \"-bind\".",
          code    = "invalid-control-id"
        )

      val bindIdNameOpt   = bindElem.idOpt.flatMap(frc.controlNameFromIdOpt)
      val bindNameAttrOpt = bindElem.attValueOpt("name").flatMap(_.trimAllToOpt)
      val bindRefAttrOpt  = bindElem.attValueOpt("ref").orElse(bindElem.attValueOpt("nodeset")).flatMap(_.trimAllToOpt)
      val effectiveNameOpt = bindNameAttrOpt.orElse(bindIdNameOpt)

      for (bName <- effectiveNameOpt) {
        if (! SaxonUtils.isValidNCName(bName))
          errors += StructuralValidationError(
            message     = s"Bind name \"$bName\" is not a valid XML NCName.",
            code        = "invalid-control-name",
            controlName = Some(bName)
          )
        else if (! seenBindNames.add(bName))
          errors += StructuralValidationError(
            message     = s"Duplicate bind name \"$bName\" in <fr-form-binds>.",
            code        = "duplicate-bind-name",
            controlName = Some(bName)
          )
      }

      // Check consistency among @id, @name, and simple-NCName @ref on the same <xf:bind>
      for {
        idName   <- bindIdNameOpt
        nameAttr <- bindNameAttrOpt
        if idName != nameAttr
      } locally {
        errors += StructuralValidationError(
          message     = s"Bind id \"${bindElem.id}\" does not match @name=\"$nameAttr\".",
          code        = "mismatched-bind-attributes",
          controlName = Some(nameAttr)
        )
      }

      for {
        nameAttr <- bindNameAttrOpt
        refAttr  <- bindRefAttrOpt
        if SaxonUtils.isValidNCName(refAttr) && refAttr != nameAttr
      } locally {
        errors += StructuralValidationError(
          message     = s"Bind @name=\"$nameAttr\" does not match @ref=\"$refAttr\".",
          code        = "mismatched-bind-attributes",
          controlName = Some(nameAttr)
        )
      }
    }

    // 7. @bind resolution, repeat consistency, and View <-> Bind consistency
    val allBindsById: Map[String, NodeInfo] =
      ctx.topLevelBindElemOpt.toList
        .descendantOrSelf(XFBindTest)
        .flatMap(b => b.idOpt.map(_ -> b))
        .toMap

    val templateInstancesById: Map[String, NodeInfo] =
      (ctx.modelElemOpt.toList / XFORMS_INSTANCE_QNAME)
        .flatMap(i => i.idOpt.filter(FormRunner.isTemplateId).map(_ -> i))
        .toMap

    val templateIterationRootByName: Map[String, NodeInfo] =
      (
        for {
          (_, instance)    <- templateInstancesById
          instanceRootElem <- instance.firstChildOpt(*)
        } yield
          instanceRootElem.localname -> instanceRootElem
      ).toMap

    def isIterationBindElem(bind: NodeInfo): Boolean = {
      val bNameOpt = bind.attValueOpt("name").flatMap(_.trimAllToOpt).orElse(frc.controlNameFromIdOpt(bind.id))
      bNameOpt.exists(n => templateIterationRootByName.contains(n) || n.endsWith(frc.DefaultIterationSuffix))
    }

    for {
      viewBody <- strictFrBodyElemOpt.toList
      elem     <- viewBody descendant *
    } locally {
      val controlNameOpt    = elem.idOpt.flatMap(frc.controlNameFromIdOpt)
      val isContainer       = FormRunner.IsSection(elem) || FormRunner.IsGrid(elem)
      val isManagedBindElem = ! isInsideDialog(elem) && (isContainer || isDirectGridCellChild(elem))

      if (isManagedBindElem && ! FormRunner.isSectionTemplateContent(elem)) {
        for (bindId <- elem.attValueOpt("bind").flatMap(_.trimAllToOpt)) {
          allBindsById.get(bindId) match {
            case None =>
              errors += StructuralValidationError(
                message     = s"Control ${controlNameOpt.map(n => s"\"$n\"").getOrElse(elem.localname)} references non-existent bind \"$bindId\".",
                code        = "missing-bind-reference",
                controlName = controlNameOpt
              )
            case Some(targetBind) =>
              // Control @id name and @bind name must match
              for {
                cName <- controlNameOpt
                bName <- frc.controlNameFromIdOpt(bindId)
                if cName != bName
              } locally {
                errors += StructuralValidationError(
                  message     = s"Control \"$cName\" references mismatched bind \"$bindId\" (expected \"${frc.bindId(cName)}\").",
                  code        = "mismatched-bind-name",
                  controlName = Some(cName)
                )
              }

              // View container ancestry vs. bind ancestry
              val expectedAncestorBindIds: List[String] =
                elem.ancestor(*)
                  .filter(a => FormRunner.IsSection(a) || FormRunner.IsGrid(a))
                  .flatMap(_.attValueOpt("bind").flatMap(_.trimAllToOpt))
                  .toList
                  .reverse

              val actualAncestorBindIds: List[String] =
                targetBind.ancestor(XFBindTest)
                  .filterNot(_.idOpt.contains(Names.FormBinds))
                  .filterNot(isIterationBindElem)
                  .flatMap(_.idOpt)
                  .toList
                  .reverse

              if (expectedAncestorBindIds != actualAncestorBindIds)
                errors += StructuralValidationError(
                  message     = s"Bind \"$bindId\" nesting in <fr-form-binds> does not match container hierarchy of ${controlNameOpt.map(n => s"\"$n\"").getOrElse(elem.localname)} in <fr:body>.",
                  code        = "mismatched-bind-hierarchy",
                  controlName = controlNameOpt
                )
          }
        }
      }

      // Validate @repeat attribute values and repeat structure on sections & grids
      if (! isInsideDialog(elem) && (FormRunner.IsSection(elem) || FormRunner.IsGrid(elem))) {
        for (rawRepeat <- elem.attValueOpt("repeat").flatMap(_.trimAllToOpt)) {
          if (! ValidRepeatAttributeValues.contains(rawRepeat))
            errors += StructuralValidationError(
              message     = s"Invalid repeat=\"$rawRepeat\" attribute on <${elem.name}> (expected \"content\").",
              code        = "invalid-repeat-attribute",
              controlName = controlNameOpt
            )
        }

        if (FormRunner.isRepeat(elem)) {
          val repeatBindIdOpt = elem.attValueOpt("bind").flatMap(_.trimAllToOpt)
          if (repeatBindIdOpt.isEmpty)
            errors += StructuralValidationError(
              message     = s"Repeated container ${controlNameOpt.map(n => s"\"$n\"").getOrElse(elem.localname)} is missing a @bind attribute.",
              code        = "missing-repeat-bind",
              controlName = controlNameOpt
            )

          val iterBindOpt: Option[NodeInfo] =
            repeatBindIdOpt.flatMap(allBindsById.get).flatMap { containerBind =>
              val childBinds = (containerBind / XFBindTest).toList
              if (childBinds.size != 1) {
                errors += StructuralValidationError(
                  message     = s"Repeated container ${controlNameOpt.map(n => s"\"$n\"").getOrElse(elem.localname)} must have exactly one iteration <xf:bind> inside \"${containerBind.id}\".",
                  code        = "missing-repeat-iteration-bind",
                  controlName = controlNameOpt
                )
                None
              } else {
                Some(childBinds.head)
              }
            }

          for (containerName <- controlNameOpt) {
            val expectedTemplateId = frc.templateId(containerName)
            templateInstancesById.get(expectedTemplateId) match {
              case None =>
                errors += StructuralValidationError(
                  message     = s"Repeated container \"$containerName\" is missing template instance \"$expectedTemplateId\".",
                  code        = "missing-repeat-template",
                  controlName = Some(containerName)
                )
              case Some(templateInst) =>
                val tmplRootOpt = templateInst.firstChildOpt(*)
                if (tmplRootOpt.isEmpty) {
                  errors += StructuralValidationError(
                    message     = s"Repeat template instance \"$expectedTemplateId\" is empty.",
                    code        = "mismatched-repeat-template",
                    controlName = Some(containerName)
                  )
                } else {
                  for {
                    tmplRoot     <- tmplRootOpt
                    iterBind     <- iterBindOpt
                    iterRefName  <- iterBind.attValueOpt("ref").orElse(iterBind.attValueOpt("name")).flatMap(_.trimAllToOpt)
                    if SaxonUtils.isValidNCName(iterRefName) && tmplRoot.localname != iterRefName
                  } locally {
                    errors += StructuralValidationError(
                      message     = s"Repeat template \"$expectedTemplateId\" root element <${tmplRoot.localname}> does not match iteration bind \"$iterRefName\".",
                      code        = "mismatched-repeat-template",
                      controlName = Some(containerName)
                    )
                  }
                }
            }
          }
        }
      }
    }

    // 8. Check that every <xf:bind> under <fr-form-binds> has a corresponding data holder in <fr-form-instance> or its repeat template instance
    def checkBindDataHolders(binds: List[NodeInfo], parentHolders: List[NodeInfo]): Unit =
      for (bind <- binds) {
        val bindRefOpt =
          bind.attValueOpt("ref")
            .orElse(bind.attValueOpt("nodeset"))
            .flatMap(_.trimAllToOpt)
            .orElse(bind.attValueOpt("name").flatMap(_.trimAllToOpt))
            .orElse(frc.controlNameFromIdOpt(bind.id))

        for (bindRef <- bindRefOpt if SaxonUtils.isValidNCName(bindRef)) {
          val childBinds = (bind / XFBindTest).toList
          templateIterationRootByName.get(bindRef) match {
            case Some(templateRoot) =>
              checkBindDataHolders(childBinds, List(templateRoot))
            case None =>
              val matchingHolders = parentHolders.flatMap(p => (p / bindRef).toList)
              if (matchingHolders.isEmpty && parentHolders.nonEmpty) {
                errors += StructuralValidationError(
                  message     = s"Bind \"${bind.idOpt.getOrElse(bindRef)}\" is missing data holder element <$bindRef> in instance data.",
                  code        = "missing-data-holder",
                  controlName = Some(bindRef)
                )
              } else {
                checkBindDataHolders(childBinds, matchingHolders)
              }
          }
        }
      }

    for {
      topLevelBind <- ctx.topLevelBindElemOpt
      dataRoot     <- ctx.formInstanceElemOpt.flatMap(_.firstChildOpt(*))
    } locally {
      checkBindDataHolders((topLevelBind / XFBindTest).toList, List(dataRoot))
    }

    // 9. Validate LHHA @ref values and check that controls referencing $form-resources/<name>
    //    have a <name> matching the control name and a <name> holder in <fr-form-resources>
    val managedLhhaWithOwner: List[(NodeInfo, Option[String])] =
      for {
        viewBody <- strictFrBodyElemOpt.toList
        elem     <- viewBody descendant *
        if ! isInsideDialog(elem) && ! FormRunner.isSectionTemplateContent(elem)
        pair     <- {
          val isContainer   = FormRunner.IsSection(elem) || FormRunner.IsGrid(elem)
          val isCellChild   = isDirectGridCellChild(elem)
          val isSepLhha     = isCellChild && elem.namespaceURI == XF && SeparateLhhaLocalNames.contains(elem.localname) && elem.hasAtt("for")
          if (isSepLhha) {
            val ownerOpt =
              elem.attValueOpt("for").flatMap(frc.controlNameFromIdOpt)
                .orElse(elem.idOpt.flatMap(org.orbeon.oxf.fr.ControlOps.controlNameFromSeparateLabelIdOpt))
            List(elem -> ownerOpt)
          } else if (isContainer || isCellChild) {
            val ownerOpt = elem.idOpt.flatMap(frc.controlNameFromIdOpt)
            (elem / LhhaResourceElemTest).toList.map(_ -> ownerOpt)
          } else {
            Nil
          }
        }
      } yield pair

    for {
      (lhha, ownerNameOpt) <- managedLhhaWithOwner
      rawRef               <- lhha.attValueOpt("ref").map(_.trimAllToEmpty)
    } locally {
      val ownerDesc = ownerNameOpt.map(n => s"Control \"$n\"").getOrElse("Element")
      if (lhha.namespaceURI == XF && lhha.localname == "alert") {
        val valid =
          rawRef == StandardAlertRef || (rawRef match {
            case AlertFormResourceRefRegex(resName, idxOrNull) =>
              SaxonUtils.isValidNCName(resName) && (idxOrNull == null || idxOrNull.toIntOption.exists(_ >= 1))
            case _ =>
              false
          })
        if (! valid)
          errors += StructuralValidationError(
            message     = s"$ownerDesc has invalid <${lhha.name}> ref=\"$rawRef\" (expected \"$StandardAlertRef\" or \"$$form-resources/<name>/alert\").",
            code        = "invalid-lhha-ref",
            controlName = ownerNameOpt
          )
      } else {
        val valid =
          rawRef match {
            case LhhaFormResourceRefRegex(resName, subElem) =>
              SaxonUtils.isValidNCName(resName) && subElem == lhha.localname
            case _ =>
              false
          }
        if (! valid)
          errors += StructuralValidationError(
            message     = s"$ownerDesc has invalid <${lhha.name}> ref=\"$rawRef\" (expected \"$$form-resources/<name>/${lhha.localname}\").",
            code        = "invalid-lhha-ref",
            controlName = ownerNameOpt
          )
      }
    }

    // Validate `<xf:itemset>` resource references (`$form-resources/<name>/item` or `//item`) and their child `@ref`s
    for {
      viewBody <- strictFrBodyElemOpt.toList
      elem     <- viewBody descendant *
      if isDirectGridCellChild(elem) && ! isInsideDialog(elem) && ! FormRunner.isSectionTemplateContent(elem)
      itemset  <- elem / XFItemsetTest
      rawRef   <- itemset.attValueOpt("ref").map(_.trimAllToEmpty)
      if rawRef.startsWith("$form-resources/") || rawRef == "$form-resources" ||
         rawRef.startsWith("$fr-resources/")   || rawRef == "$fr-resources"
    } locally {
      val ownerNameOpt = elem.idOpt.flatMap(frc.controlNameFromIdOpt)
      val ownerDesc    = ownerNameOpt.map(n => s"Control \"$n\"").getOrElse("Element")

      val validItemsetRef =
        rawRef match {
          case ItemsetFormResourceRefRegex(resName) => SaxonUtils.isValidNCName(resName)
          case _                                    => false
        }

      if (! validItemsetRef) {
        errors += StructuralValidationError(
          message     = s"$ownerDesc has invalid <${itemset.name}> ref=\"$rawRef\" (expected \"$$form-resources/<name>/item\" or \"$$form-resources/<name>//item\").",
          code        = "invalid-itemset-ref",
          controlName = ownerNameOpt
        )
      } else {
        for {
          child    <- itemset / StaticItemsetChildElemTest
          childRef <- child.attValueOpt("ref").map(_.trimAllToEmpty)
          if childRef != child.localname
        } locally {
          errors += StructuralValidationError(
            message     = s"$ownerDesc has invalid <${child.name}> ref=\"$childRef\" inside <${itemset.name}> (expected \"${child.localname}\").",
            code        = "invalid-itemset-ref",
            controlName = ownerNameOpt
          )
        }
      }
    }

    errors ++= checkResourcePointerControlNames(ctx)

    // Also check separate LHHA elements (direct children of <fr:c>/<xh:td> with @for) for mismatched resource name
    for {
      (lhha, Some(ownerName)) <- managedLhhaWithOwner
      if lhha.namespaceURI == XF && SeparateLhhaLocalNames.contains(lhha.localname) && lhha.hasAtt("for")
      refValue                <- lhha.attValueOpt("ref")
      m                       <- FormResourceRefRegex.findFirstMatchIn(refValue)
      resName                 = m.group(1)
      if resName != ownerName
    } locally {
      errors += StructuralValidationError(
        message     = s"Control \"$ownerName\" has <${lhha.name}> referencing resource \"$resName\" instead of \"$ownerName\" (ref=\"$refValue\").",
        code        = "mismatched-resource-name",
        controlName = Some(ownerName)
      )
    }

    val resourceHolderNamesFirstLang: Set[String] =
      ctx.resourcesInstanceElemOpt.toList
        .flatMap(res => (res / "resources" / "resource").headOption.toList)
        .flatMap(r => (r / *).map(_.localname))
        .toSet

    if (resourceHolderNamesFirstLang.nonEmpty) {
      val allResourcePointers: List[(NodeInfo, Option[String])] =
        (
          for {
            viewBody <- strictFrBodyElemOpt.toList
            elem     <- viewBody descendant *
            lhha     <- elem / ResourcePointerElemTest
          } yield lhha -> elem.idOpt.flatMap(frc.controlNameFromIdOpt)
        ) ++ managedLhhaWithOwner.filter { case (lhha, _) =>
          lhha.namespaceURI == XF && SeparateLhhaLocalNames.contains(lhha.localname) && lhha.hasAtt("for")
        }

      for {
        (lhha, controlNameOpt) <- allResourcePointers
        refValue               <- lhha.attValueOpt("ref")
        m                      <- FormResourceRefRegex.findFirstMatchIn(refValue)
        resName                = m.group(1)
        if ! resourceHolderNamesFirstLang.contains(resName)
      } locally {
        errors += StructuralValidationError(
          message     = s"Control \"${controlNameOpt.getOrElse(resName)}\" references $$form-resources/$resName, which is missing from <fr-form-resources>.",
          code        = "missing-resource-holder",
          controlName = controlNameOpt.orElse(Some(resName))
        )
      }
    }

    errors.toList.distinct
  }

  private def checkResourcePointerControlNames(ctx: SafeFormDocContext): List[StructuralValidationError] =
    for {
      viewBody    <- ctx.viewContainerElemOpt.toList
      elem        <- viewBody descendant *
      controlName <- elem.idOpt.flatMap(frc.controlNameFromIdOpt).toList
      lhha        <- elem / ResourcePointerElemTest
      refValue    <- lhha.attValueOpt("ref")
      m           <- FormResourceRefRegex.findFirstMatchIn(refValue)
      resName     = m.group(1)
      if resName != controlName
    } yield
      StructuralValidationError(
        message     = s"Control \"$controlName\" has <${lhha.name}> referencing resource \"$resName\" instead of \"$controlName\" (ref=\"$refValue\").",
        code        = "mismatched-resource-name",
        controlName = Some(controlName)
      )

  // --- Formatting & XML Serialization for XForms UI ---

  def formatIssueMessage(
    issue           : ValidationIssue,
    resourcesElemOpt: Option[NodeInfo] = None
  ): String = {

    def resourcePatternOpt(key: String): Option[String] =
      for {
        res  <- resourcesElemOpt
        elem <- (res / "dialog-check-form" / "issue" / key).headOption
        text <- elem.stringValue.trimAllToOpt
      } yield
        text

    def formatWith(key: String, defaultPattern: String, args: AnyRef*): String = {
      val pattern = resourcePatternOpt(key).getOrElse(defaultPattern)
      Try(MessageFormat.format(pattern, args*)).getOrElse(defaultPattern)
    }

    issue match {
      case CircularDependency(mipName, controlNames) =>
        val defaultPattern =
          if (mipName == "default")
            "Circular dependency in Initial Value formulas involving controls: {0}"
          else
            "Circular dependency in Calculated Value formulas involving controls: {0}"
        formatWith(s"circular-dependency-$mipName", defaultPattern, controlNames.mkString(", "))

      case InvalidXPathExpression(controlNameOpt, location, expression) =>
        formatWith(
          "invalid-xpath",
          "Invalid XPath expression in {0} ({1}): {2}",
          controlNameOpt.getOrElse("-"),
          location,
          expression
        )

      case DisallowedXPathFunction(controlNameOpt, location, functionName) =>
        formatWith(
          "disallowed-xpath-function",
          "XPath expression in {0} ({1}) calls disallowed function \"{2}\"",
          controlNameOpt.getOrElse("-"),
          location,
          functionName
        )

      case UnresolvedVariableReference(controlNameOpt, location, variableName) =>
        formatWith(
          "unresolved-variable",
          "Reference to unknown variable \"${2}\" in {0} ({1})",
          controlNameOpt.getOrElse("-"),
          location,
          variableName
        )

      case UnresolvedControlReference(controlNameOpt, location, referencedControlName) =>
        formatWith(
          "unresolved-control",
          "Reference to unknown control \"{2}\" in {0} ({1})",
          controlNameOpt.getOrElse("-"),
          location,
          referencedControlName
        )

      case TokenWithoutPermissions(controlNameOpt, location, mode, missingOperations) =>
        formatWith(
          "token-without-permissions",
          "Link with token for \"{2}\" mode in {0} ({1}) requires \"Require token\" permission for: {3}",
          controlNameOpt.getOrElse("-"),
          location,
          mode,
          missingOperations.map(_.entryName).toList.sorted.mkString(", ")
        )

      case ContainerRepeatStatusChanged(containerName, wasRepeated, isRepeated) =>
        formatWith(
          "container-repeat-changed",
          "Container \"{0}\" changed repeat setting ({1} to {2})",
          containerName,
          if (wasRepeated) "repeated" else "non-repeated",
          if (isRepeated)  "repeated" else "non-repeated"
        )

      case ContainerRepeatAncestryChanged(containerName, fromRepeats, toRepeats) =>
        formatWith(
          "container-repeat-ancestry-changed",
          "Container \"{0}\" moved across repeat boundaries ({1} to {2})",
          containerName,
          if (fromRepeats.isEmpty) "non-repeated" else fromRepeats.reverse.mkString("/"),
          if (toRepeats.isEmpty)   "non-repeated" else toRepeats.reverse.mkString("/")
        )

      case ControlRepeatAncestryChanged(controlNameValue, fromRepeats, toRepeats) =>
        formatWith(
          "control-repeat-ancestry-changed",
          "Control \"{0}\" moved across repeat boundaries ({1} to {2})",
          controlNameValue,
          if (fromRepeats.isEmpty) "non-repeated" else fromRepeats.reverse.mkString("/"),
          if (toRepeats.isEmpty)   "non-repeated" else toRepeats.reverse.mkString("/")
        )

      case ControlStorageKindChanged(controlNameValue, fromKind, toKind) =>
        formatWith(
          "control-storage-kind-changed",
          "Element \"{0}\" changed structure from \"{1}\" to \"{2}\"",
          controlNameValue,
          fromKind.entryName,
          toKind.entryName
        )

      case IncompatibleDatatypeChange(controlNameValue, fromDatatype, toDatatype) =>
        formatWith(
          "incompatible-datatype-change",
          "Control \"{0}\" changed data type from \"{1}\" to \"{2}\"",
          controlNameValue,
          fromDatatype,
          toDatatype
        )

      case SectionTemplateBindingMissing(sectionName, templateName) =>
        formatWith(
          "section-template-binding-missing",
          "Section \"{0}\" uses section template \"{1}\" whose library definition could not be loaded",
          sectionName,
          templateName
        )

      case DataMigrationInfo(addedNames, movedNames) =>
        val details =
          List(
            addedNames.nonEmpty.option(s"+${addedNames.mkString(", ")}"),
            movedNames.nonEmpty.option(s"moved: ${movedNames.mkString(", ")}")
          ).flatten.mkString("; ")
        formatWith(
          "data-migration-info",
          "Data structure changes handled by Simple Data Migration ({0})",
          details
        )

      case DataMigrationDataLoss(addedNames, removedNames, movedNames) =>
        val details =
          List(
            addedNames.nonEmpty.option(s"+${addedNames.mkString(", ")}"),
            removedNames.nonEmpty.option(s"-${removedNames.mkString(", ")}"),
            movedNames.nonEmpty.option(s"moved: ${movedNames.mkString(", ")}")
          ).flatten.mkString("; ")
        formatWith(
          "data-migration-data-loss",
          "Data structure changes with removed or renamed controls ({0})",
          details
        )

      case DataMigrationRequired(addedNames, removedNames, movedNames) =>
        val details =
          List(
            addedNames.nonEmpty.option(s"+${addedNames.mkString(", ")}"),
            removedNames.nonEmpty.option(s"-${removedNames.mkString(", ")}"),
            movedNames.nonEmpty.option(s"moved: ${movedNames.mkString(", ")}")
          ).flatten.mkString("; ")
        formatWith(
          "data-migration-required",
          "Data structure changes compared to published version ({0})",
          details
        )

      case StructuralValidationError(message, _, _, _, _) =>
        message

      case InvalidProcess(processName, details) =>
        formatWith(
          "invalid-process",
          "Invalid process \"{0}\": {1}",
          processName,
          details
        )

      case UnresolvedSchemaType(controlNameValue, schemaType) =>
        formatWith(
          "unresolved-schema-type",
          "Control \"{0}\" uses unknown XML Schema type \"{1}\"",
          controlNameValue,
          schemaType
        )

      case UnresolvedValidationReference(controlNameOpt, validationId) =>
        formatWith(
          "unresolved-validation",
          "Alert on {0} references unknown validation \"{1}\"",
          controlNameOpt.getOrElse("-"),
          validationId
        )

      case UnresolvedSeparateLabelTarget(controlNameOpt, targetId) =>
        formatWith(
          "unresolved-separate-label",
          "Separate label on {0} references unknown control id \"{1}\"",
          controlNameOpt.getOrElse("-"),
          targetId
        )

      case DuplicateControlLabel(controlNameValue) =>
        formatWith(
          "duplicate-control-label",
          "Control \"{0}\" has both an inline label and a separate label",
          controlNameValue
        )

      case UnresolvedActionReference(listenerDesc, actionName) =>
        formatWith(
          "unresolved-action",
          "Listener ({0}) references unknown action \"{1}\"",
          listenerDesc,
          actionName
        )

      case UnresolvedServiceReference(actionName, serviceName) =>
        formatWith(
          "unresolved-service",
          "Action \"{0}\" references unknown service \"{1}\"",
          actionName,
          serviceName
        )

      case DatabaseServicesDisabled(serviceName) =>
        formatWith(
          "database-services-disabled",
          "Database service \"{0}\" is not allowed because database services are disabled for this form",
          serviceName
        )

      case DisallowedDatabaseServiceDatasource(serviceName, datasource) =>
        formatWith(
          "disallowed-database-service-datasource",
          "Database service \"{0}\" references datasource \"{1}\", which is not allowed for this form",
          serviceName,
          datasource
        )

      case DisallowedHttpServiceUrl(targetName, resource, _) =>
        formatWith(
          "disallowed-http-service-url",
          "HTTP service or control \"{0}\" references URL \"{1}\", which is not allowed for this form",
          targetName,
          resource
        )

      case DisallowedProcessCall(targetName, processName) =>
        formatWith(
          "disallowed-process-call",
          "Action or process \"{0}\" calls process \"{1}\", which is not allowed for this form",
          targetName,
          processName
        )

      case InvalidXmlSchema(details) =>
        formatWith(
          "invalid-xml-schema",
          "Invalid inline XML Schema: {0}",
          details
        )

      case InvalidPermissions(details) =>
        formatWith(
          "invalid-permissions",
          "Invalid permissions configuration: {0}",
          details
        )

      case UnknownDetailButton(barName, buttonName) =>
        formatWith(
          "unknown-detail-button",
          "Button bar \"{0}\" references unknown button \"{1}\"",
          barName,
          buttonName
        )

      case UnresolvedTemplateParam(location, paramName) =>
        formatWith(
          "unresolved-template-param",
          "Template ({0}) references undeclared parameter \"${1}\"",
          location,
          paramName
        )

      case InvalidMetadataValue(elementName, value) =>
        formatWith(
          "invalid-metadata-value",
          "Invalid value \"{1}\" for metadata setting \"{0}\"",
          elementName,
          value
        )

      case OrphanBind(bindName) =>
        formatWith(
          "orphan-bind",
          "Unused bind \"{0}\" is not referenced by any control or container",
          bindName
        )

      case OrphanDataHolder(holderName) =>
        formatWith(
          "orphan-data-holder",
          "Unused data element \"{0}\" in form data has no matching bind",
          holderName
        )

      case OrphanResourceHolder(holderName) =>
        formatWith(
          "orphan-resource-holder",
          "Unused resource entry \"{0}\" in form resources is not referenced by any control",
          holderName
        )

      case MissingResourceSubElement(controlNameValue, subElementName) =>
        formatWith(
          "missing-resource-subelement",
          "Control \"{0}\" references missing \"{1}\" resource",
          controlNameValue,
          subElementName
        )

      case IncompatibleControlAppearance(controlNameValue, appearance, mediatype) =>
        formatWith(
          "incompatible-control-appearance",
          "Control \"{0}\" uses appearance \"{1}\" which is incompatible with mediatype \"{2}\"",
          controlNameValue,
          appearance,
          mediatype
        )
    }
  }

  def validateFormAsXml(
    formDefinitionRootElem          : NodeInfo,
    publishedFormDefinitionRootOpt  : Option[NodeInfo]                       = None,
    resourcesElemOpt                : Option[NodeInfo]                       = None,
    includeStructureCheck           : Boolean                                = true,
    bindingIndexOpt                 : Option[BindingIndex[BindingDescriptor]] = None,
    currentToolboxOpt               : Option[NodeInfo]                       = None,
    isPE                            : Boolean                                = Version.isPE,
    dataMigrationBehaviorOverrideOpt: Option[DataMigrationBehavior]          = None
  ): NodeInfo = {

    val structureIssues =
      if (includeStructureCheck)
        validateFormStructure(formDefinitionRootElem, bindingIndexOpt)
      else
        Nil

    val definitionIssues =
      validateFormDefinition(formDefinitionRootElem)

    val (compatibilityStatusOpt, compatibilityIssues) =
      publishedFormDefinitionRootOpt match {
        case Some(publishedRoot) =>
          val (status, issues) =
            compareFormDefinitions(
              publishedFormRootElem            = publishedRoot,
              currentFormRootElem              = formDefinitionRootElem,
              currentToolboxOpt                = currentToolboxOpt,
              isPE                             = isPE,
              dataMigrationBehaviorOverrideOpt = dataMigrationBehaviorOverrideOpt
            )
          (Some(status), issues)
        case None =>
          (None, Nil)
      }

    val allIssues    = (structureIssues ++ definitionIssues ++ compatibilityIssues).distinct
    val errorCount   = allIssues.count(_.severity == ValidationSeverity.Error)
    val warningCount = allIssues.count(_.severity == ValidationSeverity.Warning)
    val infoCount    = allIssues.count(_.severity == ValidationSeverity.Info)
    val blocking     = allIssues.exists(_.blocking)

    elemToNodeInfo(
      <validation
        valid={(errorCount == 0 && warningCount == 0).toString}
        blocking={blocking.toString}
        error-count={errorCount.toString}
        warning-count={warningCount.toString}
        info-count={infoCount.toString}
        data-compatibility={compatibilityStatusOpt.map(_.entryName).getOrElse("")}>
        {
          allIssues.map { issue =>
            <issue
              severity={issue.severity.entryName}
              blocking={issue.blocking.toString}
              code={issue.code}
              control-name={issue.controlName.getOrElse("")}>{formatIssueMessage(issue, resourcesElemOpt)}</issue>
          }
        }
      </validation>
    )
  }

  def validateFormStructureAsXml(
    formDefinitionRootElem: NodeInfo,
    resourcesElemOpt      : Option[NodeInfo]                       = None,
    bindingIndexOpt       : Option[BindingIndex[BindingDescriptor]] = None
  ): NodeInfo = {
    val structureIssues = validateFormStructure(formDefinitionRootElem, bindingIndexOpt)
    val (blockingStructureIssues, nonBlockingStructureIssues) = structureIssues.partition(_.blocking)
    val (infoStructureIssues, warningStructureIssues) =
      nonBlockingStructureIssues.partition(_.severity == ValidationSeverity.Info)
    val circularIssues  = checkCircularDependencies(formDefinitionRootElem)
    val blockingIssues  = (blockingStructureIssues ++ circularIssues).distinct

    // Non-blocking structural warnings + semantic issues are surfaced as warnings in Edit Source
    val semanticWarnings =
      (
        warningStructureIssues ++
        validateFormDefinition(formDefinitionRootElem)
          .filterNot(i => i.isInstanceOf[CircularDependency] || i.isInstanceOf[StructuralValidationError])
      ).distinct

    val infoIssues   = infoStructureIssues.distinct
    val errorCount   = blockingIssues.size
    val warningCount = semanticWarnings.size
    val infoCount    = infoIssues.size

    elemToNodeInfo(
      <validation
        valid={(errorCount == 0 && warningCount == 0).toString}
        blocking={(errorCount > 0).toString}
        error-count={errorCount.toString}
        warning-count={warningCount.toString}
        info-count={infoCount.toString}
        data-compatibility="">
        {
          blockingIssues.map { issue =>
            <issue
              severity="error"
              blocking="true"
              code={issue.code}
              control-name={issue.controlName.getOrElse("")}>{formatIssueMessage(issue, resourcesElemOpt)}</issue>
          } ++
          semanticWarnings.map { issue =>
            <issue
              severity="warning"
              blocking="false"
              code={issue.code}
              control-name={issue.controlName.getOrElse("")}>{formatIssueMessage(issue, resourcesElemOpt)}</issue>
          } ++
          infoIssues.map { issue =>
            <issue
              severity="info"
              blocking="false"
              code={issue.code}
              control-name={issue.controlName.getOrElse("")}>{formatIssueMessage(issue, resourcesElemOpt)}</issue>
          }
        }
      </validation>
    )
  }
}
