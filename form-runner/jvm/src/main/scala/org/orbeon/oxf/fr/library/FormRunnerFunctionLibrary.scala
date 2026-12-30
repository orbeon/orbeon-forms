/**
 * Copyright (C) 2014 Orbeon, Inc.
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
package org.orbeon.oxf.fr.library

import cats.syntax.option.*
import org.jsoup.Jsoup
import org.orbeon.dom.QName
import org.orbeon.dom.saxon.TypedNodeWrapper.TypedValueException
import org.orbeon.oxf.common.Version
import org.orbeon.oxf.externalcontext.ExternalContext
import org.orbeon.oxf.fr.FormRunner.*
import org.orbeon.oxf.fr.FormRunnerCommon.frc
import org.orbeon.oxf.fr.FormRunnerFunctionContext.*
import org.orbeon.oxf.fr.definitions.ModeType
import org.orbeon.oxf.fr.email.{EmailMetadataParsing, EvaluatedParams}
import org.orbeon.oxf.fr.process.{SimpleProcess, *}
import org.orbeon.oxf.fr.{XMLNames, *}
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, ExternalContextSupport, IndentedLogger, JvmUrlEncoderDecoder, PathUtils, StaticXPath}
import org.orbeon.oxf.xforms.NodeInfoFactory.{attributeInfo, elementInfo}
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.analysis.ElementAnalysis.ancestorsIterator
import org.orbeon.oxf.xforms.analysis.ElementAnalysisTreeXPathAnalyzer.SimplePathMapContext
import org.orbeon.oxf.xforms.analysis.controls.ComponentControl
import org.orbeon.oxf.xforms.analysis.model.StaticBind
import org.orbeon.oxf.xforms.contentfilter.ContentFilter
import org.orbeon.oxf.xforms.control.XFormsValueControl
import org.orbeon.oxf.xforms.control.controls.XFormsUploadControl
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.oxf.xforms.function.XFormsFunction.getPathMapContext
import org.orbeon.oxf.xforms.function.xxforms.{EvaluateSupport, XXFormsLangSupport, XXFormsResource}
import org.orbeon.oxf.xforms.function.{Instance, XFormsFunction}
import org.orbeon.oxf.xforms.library.XFormsFunctionLibrary
import org.orbeon.oxf.xforms.{NonFatalCheckTypedValueExceptionNoLogging, XFormsContainingDocument, function}
import org.orbeon.oxf.xml.*
import org.orbeon.xml.NamespaceMapping
import org.orbeon.saxon
import org.orbeon.saxon.`type`.BuiltInAtomicType.*
import org.orbeon.saxon.`type`.Type
import org.orbeon.saxon.`type`.Type.ITEM_TYPE
import org.orbeon.saxon.expr.*
import org.orbeon.saxon.expr.PathMap.PathMapNodeSet
import org.orbeon.saxon.expr.StaticProperty.*
import org.orbeon.saxon.function.*
import org.orbeon.saxon.functions.SystemFunction
import org.orbeon.saxon.om.*
import org.orbeon.saxon.pattern.NameTest
import org.orbeon.saxon.value.*
import org.orbeon.saxon.{ArrayFunctions, MapFunctions}
import org.orbeon.scaxon.Implicits
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.SimplePath.{NodeInfoOps, NodeInfoSeqOps}
import org.orbeon.xbl.{DateRangeSupport, ErrorSummary, PartialDateSupport, QuantitySupport, Wizard}
import org.orbeon.xforms.XFormsId
import org.orbeon.xforms.XFormsNames.XFORMS_NAMESPACE_URI
import org.orbeon.xforms.analysis.model.ValidationLevel.ErrorLevel

import scala.jdk.CollectionConverters.*


object FormRunnerFunctionLibrary extends OrbeonFunctionLibrary {

  import FormRunnerFunctions.*

  Namespace(List(XMLNames.FR)) {

    // Register simple string functions
    for {
      ((name, _), index) <- StringGettersByName.zipWithIndex
    } locally {
      Fun(name, classOf[StringFunction], index, 0, STRING, ALLOWS_ZERO_OR_ONE)
    }

    // Register simple boolean functions
    for {
      ((name, _), index) <- BooleanGettersByName.zipWithIndex
    } locally {
      Fun(name, classOf[BooleanFunction], index, 0, BOOLEAN, ALLOWS_ZERO_OR_ONE)
    }

    // Register simple dateTime functions
    for {
      ((name, _), index) <- DateTimeGettersByName.zipWithIndex
    } locally {
      Fun(name, classOf[DateTimeFunction], index, 0, DATE_TIME, ALLOWS_ZERO_OR_ONE)
    }

    // Process date/time function (constant within a process execution)
    Fun("process-dateTime", classOf[FRProcessDateTime], op = 0, min = 0, DATE_TIME, ALLOWS_ZERO_OR_ONE)

    Fun("workflow-stage-value",        classOf[FRWorkflowStageValue],   op = 0, min = 0, STRING, ALLOWS_ZERO_OR_ONE)
    Fun("lang",                        classOf[FRLang],                 op = 0, min = 0, STRING, EXACTLY_ONE)
    Fun("fr-lang",                     classOf[FRFrLang],               op = 0, min = 0, STRING, EXACTLY_ONE)
    Fun("r",                           classOf[FRResource],             op = 0, min = 1, STRING, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, EXACTLY_ONE),
      Arg(ITEM_TYPE, ALLOWS_ZERO_OR_ONE),
      Arg(ITEM_TYPE, ALLOWS_ZERO_OR_MORE)
    )

    // Form runner parameter functions
    Fun("mode",                        classOf[FRMode],                 op = 0, min = 0, STRING, EXACTLY_ONE)
    Fun("app-name",                    classOf[FRAppName],              op = 0, min = 0, STRING, EXACTLY_ONE)
    Fun("form-name",                   classOf[FRFormName],             op = 0, min = 0, STRING, EXACTLY_ONE)
    Fun("document-id",                 classOf[FRDocumentId],           op = 0, min = 0, STRING, ALLOWS_ZERO_OR_ONE)

    Fun("is-draft",                    classOf[FRIsDraft],              op = 0, min = 0, BOOLEAN, ALLOWS_ZERO_OR_ONE)
    Fun("is-form-builder",             classOf[FRIsFormBuilder],        op = 0, min = 0, BOOLEAN, ALLOWS_ZERO_OR_ONE)
    Fun("is-design-time",              classOf[FRIsDesignTime],         op = 0, min = 0, BOOLEAN, ALLOWS_ZERO_OR_ONE)
    Fun("is-readonly-mode",            classOf[FRIsReadonlyMode],       op = 0, min = 0, BOOLEAN, ALLOWS_ZERO_OR_ONE)
    Fun("is-form-data-saved",          classOf[FRIsFormDataSaved],      op = 0, min = 0, BOOLEAN, EXACTLY_ONE)
    Fun("data-status",                 classOf[FRDataStatus],           op = 0, min = 0, STRING,  EXACTLY_ONE)

    Fun("form-version",                classOf[FRFormVersion],          op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE)
    Fun("attachment-form-version",     classOf[FRAttachmentFormVersion], op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE)

    // Other functions
    Fun("user-roles",                  classOf[UserRoles],             op = 0, min = 0, STRING, ALLOWS_ZERO_OR_MORE)
    Fun("user-organizations",          classOf[UserOrganizations],     op = 0, min = 0, STRING, ALLOWS_ZERO_OR_MORE)

    Fun("user-ancestor-organizations", classOf[AncestorOrganizations], op = 0, min = 1, STRING, ALLOWS_ZERO_OR_MORE,
      Arg(STRING, EXACTLY_ONE)
    )

    Fun("run-process-by-name", classOf[FRRunProcessByName], op = 0, min = 2, BOOLEAN, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, EXACTLY_ONE),
      Arg(STRING, EXACTLY_ONE)
    )

    Fun("run-process", classOf[FRRunProcess], op = 0, min = 2, BOOLEAN, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, EXACTLY_ONE),
      Arg(STRING, EXACTLY_ONE)
    )

    Fun("dataset", classOf[FRDataset], op = 0, min = 1, Type.NODE_TYPE, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, EXACTLY_ONE)
    )

    Fun("control-string-value", classOf[FRControlStringValue], op = 0, min = 1, STRING, ALLOWS_ZERO_OR_MORE,
      Arg(STRING, EXACTLY_ONE),
      Arg(BOOLEAN, EXACTLY_ONE),
      Arg(STRING, ALLOWS_ZERO_OR_ONE),
      Arg(STRING, ALLOWS_ZERO_OR_ONE)
    )

    Fun("control-typed-value", classOf[FRControlTypedValue], op = 0, min = 1, ANY_ATOMIC, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, EXACTLY_ONE),
      Arg(BOOLEAN, EXACTLY_ONE),
      Arg(STRING, ALLOWS_ZERO_OR_ONE),
      Arg(STRING, ALLOWS_ZERO_OR_ONE)
    )

    Fun("component-param-value", classOf[FRComponentParam], op = 0, min = 1, ANY_ATOMIC, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, EXACTLY_ONE),
      Arg(STRING, EXACTLY_ONE)
    )

    Fun("component-param-value-by-type", classOf[FRComponentParamByType], op = 0, min = 2, ANY_ATOMIC, ALLOWS_ZERO_OR_ONE,
      Arg(QNAME, EXACTLY_ONE),
      Arg(QNAME, EXACTLY_ONE)
    )

    Fun("pdf-templates", classOf[FRListPdfTemplates], op = 0, min = 0, ANY_ATOMIC, ALLOWS_ZERO_OR_MORE)

    Fun("use-pdf-template", classOf[FRUsePdfTemplate], op = 0, min = 0, BOOLEAN, EXACTLY_ONE)

    Fun("pdf-template-name", classOf[FRPdfTemplateName], op = 0, min = 0, STRING, ALLOWS_ZERO_OR_ONE)

    Fun("created-with-or-newer", classOf[FRCreatedWithOrNewer], op = 0, min = 1, BOOLEAN, EXACTLY_ONE,
      Arg(STRING, EXACTLY_ONE)
    )

    Fun("is-content-clean", classOf[FRIsContentClean], op = 0, min = 1, BOOLEAN, EXACTLY_ONE,
      Arg(STRING, ALLOWS_ZERO_OR_ONE),
      Arg(STRING, ALLOWS_ZERO_OR_ONE)
    )

    Fun("content-filter-highlight-html", classOf[FRContentFilterHighlightHtml], op = 0, min = 1, STRING, EXACTLY_ONE,
      Arg(STRING, ALLOWS_ZERO_OR_ONE),
      Arg(STRING, ALLOWS_ZERO_OR_ONE)
    )

    Fun("transform-uploaded-image", classOf[FRTransformUploadedImage], op = 0, min = 1, ANY_ATOMIC, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, EXACTLY_ONE),
      Arg(ITEM_TYPE, EXACTLY_ONE),
      Arg(STRING, ALLOWS_ZERO_OR_ONE),
      Arg(STRING, ALLOWS_ZERO_OR_ONE),
      Arg(STRING, ALLOWS_ZERO_OR_ONE),
      Arg(STRING, ALLOWS_ZERO_OR_ONE),
    )

    Fun("form-runner-link", classOf[FRFormRunnerLink], op = 0, min = 1, STRING, EXACTLY_ONE,
      Arg(STRING, EXACTLY_ONE),
      Arg(BOOLEAN, EXACTLY_ONE)
    )

    Fun("is-embedded", classOf[FRIsEmbedded], op = 0, min = 0, BOOLEAN, EXACTLY_ONE,
      Arg(STRING, EXACTLY_ONE)
    )

    Fun("secret", classOf[FRSecret], op = 0, min = 1, STRING, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, EXACTLY_ONE)
    )

    Fun("evaluate-from-property", classOf[FREvaluateFromProperty], op = saxon.functions.Evaluate.EVALUATE, min = 2, ITEM_TYPE, ALLOWS_ZERO_OR_MORE,
      Arg(ITEM_TYPE, ALLOWS_ZERO_OR_ONE),
      Arg(STRING, EXACTLY_ONE),
      Arg(STRING, EXACTLY_ONE)
    )

    Fun("evaluate-from-node", classOf[FREvaluateFromNode], op = saxon.functions.Evaluate.EVALUATE, min = 2, ITEM_TYPE, ALLOWS_ZERO_OR_MORE,
      Arg(ITEM_TYPE, ALLOWS_ZERO_OR_ONE),
      Arg(Type.NODE_TYPE, ALLOWS_ZERO_OR_ONE),
      Arg(STRING, EXACTLY_ONE)
    )

    // Attachment functions

    Fun("attachment-id", classOf[FRAttachmentId], op = 0, min = 0, STRING, ALLOWS_ZERO_OR_MORE,
      Arg(STRING, ALLOWS_ZERO_OR_MORE)
    )

    Fun("attachment-filename", classOf[FRAttachmentFilename], op = 0, min = 0, STRING, ALLOWS_ZERO_OR_MORE,
      Arg(STRING, ALLOWS_ZERO_OR_MORE)
    )

    Fun("attachment-mediatype", classOf[FRAttachmentMediatype], op = 0, min = 0, STRING, ALLOWS_ZERO_OR_MORE,
      Arg(STRING, ALLOWS_ZERO_OR_MORE)
    )

    Fun("attachment-size", classOf[FRAttachmentSize], op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_MORE,
      Arg(STRING, ALLOWS_ZERO_OR_MORE)
    )

    Fun("attachment-control-name", classOf[FRAttachmentControlName], op = 0, min = 0, STRING, ALLOWS_ZERO_OR_MORE,
      Arg(STRING, ALLOWS_ZERO_OR_MORE)
    )

    Fun("attachment-form-max-size",       classOf[FRAttachmentFormMaxSize],       op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE)
    Fun("attachment-form-size",           classOf[FRAttachmentFormSize],          op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE)
    Fun("attachment-form-remaining-size", classOf[FRAttachmentFormRemainingSize], op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE)

    Fun("attachment-max-size-per-file", classOf[FRAttachmentMaxSizePerFile], op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE,
      Arg(ITEM_TYPE, ALLOWS_ZERO_OR_ONE)
    )
    Fun("attachment-max-size-aggregate", classOf[FRAttachmentMaxSizeAggregate], op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE,
      Arg(ITEM_TYPE, ALLOWS_ZERO_OR_ONE)
    )
    Fun("attachment-control-size", classOf[FRAttachmentControlSize], op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE,
      Arg(ITEM_TYPE, ALLOWS_ZERO_OR_ONE)
    )
    Fun("attachment-remaining-size", classOf[FRAttachmentRemainingSize], op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE,
      Arg(ITEM_TYPE, ALLOWS_ZERO_OR_ONE)
    )
    Fun("attachment-count", classOf[FRAttachmentCount], op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE,
      Arg(ITEM_TYPE, ALLOWS_ZERO_OR_ONE)
    )
    Fun("attachment-max-files", classOf[FRAttachmentMaxFiles], op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE,
      Arg(ITEM_TYPE, ALLOWS_ZERO_OR_ONE)
    )
    Fun("attachment-min-files", classOf[FRAttachmentMinFiles], op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE,
      Arg(ITEM_TYPE, ALLOWS_ZERO_OR_ONE)
    )
    Fun("attachment-remaining-files", classOf[FRAttachmentRemainingFiles], op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE,
      Arg(ITEM_TYPE, ALLOWS_ZERO_OR_ONE)
    )
    Fun("attachment-automatic-hint", classOf[FRAttachmentAutomaticHint], op = 0, min = 0, STRING, ALLOWS_ZERO_OR_ONE,
      Arg(ITEM_TYPE, ALLOWS_ZERO_OR_ONE),
      Arg(BOOLEAN, ALLOWS_ZERO_OR_ONE)
    )

    Fun("save-state", classOf[FRSaveState], op = 0, min = 0, BOOLEAN, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, EXACTLY_ONE),
      Arg(STRING, EXACTLY_ONE),
      Arg(BOOLEAN, EXACTLY_ONE),
    )

    Fun("process-template", classOf[FRProcessTemplate], op = 0, min = 0, STRING, EXACTLY_ONE,
      Arg(STRING, EXACTLY_ONE),
      Arg(ITEM_TYPE, ALLOWS_ZERO_OR_MORE),
      Arg(BOOLEAN, ALLOWS_ZERO_OR_ONE),
    )

    Fun("rendered-format-url", classOf[FRRenderedFormatUrl], op = 0, min = 3, STRING, EXACTLY_ONE,
      Arg(STRING, EXACTLY_ONE),
      Arg(BOOLEAN, EXACTLY_ONE),
      Arg(STRING, ALLOWS_ZERO_OR_ONE),
      Arg(BOOLEAN, EXACTLY_ONE),
    )

    Fun("rendered-format-filename", classOf[FRRenderedFormatFilename], op = 0, min = 0, STRING, EXACTLY_ONE,
      Arg(STRING, EXACTLY_ONE),
    )

    Fun("errors", classOf[FRErrors], op = 0, min = 0, ITEM_TYPE, ALLOWS_ZERO_OR_MORE)
    Fun("validation-errors-to-csv", classOf[FRValidationErrorsToCSV], op = 0, min = 1, STRING, EXACTLY_ONE,
      Arg(ITEM_TYPE, EXACTLY_ONE),
      Arg(STRING, ALLOWS_ZERO_OR_ONE)
    )

    Fun("date-range-start", classOf[FRDateRangeStart], op = 0, min = 1, DATE, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, ALLOWS_ZERO_OR_ONE)
    )
    Fun("date-range-end", classOf[FRDateRangeEnd], op = 0, min = 1, DATE, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, ALLOWS_ZERO_OR_ONE)
    )
    Fun("date-range-days", classOf[FRDateRangeDays], op = 0, min = 1, INTEGER, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, ALLOWS_ZERO_OR_ONE)
    )
    Fun("partial-date-earliest", classOf[FRPartialDateEarliest], op = 0, min = 1, DATE, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, ALLOWS_ZERO_OR_ONE)
    )
    Fun("partial-date-latest", classOf[FRPartialDateLatest], op = 0, min = 1, DATE, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, ALLOWS_ZERO_OR_ONE)
    )
    Fun("partial-date-year", classOf[FRPartialDateYear], op = 0, min = 1, INTEGER, ALLOWS_ZERO_OR_ONE,
      Arg(STRING, ALLOWS_ZERO_OR_ONE)
    )
    Fun("quantity-convert", classOf[FRQuantityConvert], op = 0, min = 2, DECIMAL, ALLOWS_ZERO_OR_ONE,
      Arg(Type.NODE_TYPE, ALLOWS_ZERO_OR_ONE),
      Arg(STRING, EXACTLY_ONE)
    )
    Fun("quantity-unit", classOf[FRQuantityUnit], op = 0, min = 1, STRING, ALLOWS_ZERO_OR_ONE,
      Arg(Type.NODE_TYPE, ALLOWS_ZERO_OR_ONE)
    )

    // Import functions
    Fun("import-form-version",   classOf[FRImportFormVersion],   op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE)
    Fun("import-filename",       classOf[FRImportFilename],      op = 0, min = 0, STRING,  ALLOWS_ZERO_OR_ONE)
    Fun("import-file-format",    classOf[FRImportFileFormat],    op = 0, min = 0, STRING,  ALLOWS_ZERO_OR_ONE)
    Fun("import-total-count",    classOf[FRImportTotalCount],    op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE)
    Fun("import-imported-count", classOf[FRImportImportedCount], op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE)
    Fun("import-skipped-count",  classOf[FRImportSkippedCount],  op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE)
    Fun("import-valid-count",    classOf[FRImportValidCount],    op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE)
    Fun("import-invalid-count",  classOf[FRImportInvalidCount],  op = 0, min = 0, INTEGER, ALLOWS_ZERO_OR_ONE)
    Fun("import-cancel-uri",     classOf[FRImportCancelUri],     op = 0, min = 0, STRING,  ALLOWS_ZERO_OR_ONE)
    Fun("import-complete-uri",   classOf[FRImportCompleteUri],   op = 0, min = 0, STRING,  ALLOWS_ZERO_OR_ONE)
  }

  Namespace(List("http://orbeon.org/oxf/xml/form-builder")) {
    Fun("lang", classOf[FBLang], op = 0, min = 0, STRING, ALLOWS_ZERO_OR_ONE)
  }
}

private object FormRunnerFunctions {

  val StringGettersByName: Seq[(String, () => Option[String])] = List(
    "form-title"                  -> (() => FormRunner.formTitleFromMetadata),
    "username"                    -> (() => ExternalContextSupport.externalContext.getRequest.credentials map     (_.userAndGroup.username)),
    "user-group"                  -> (() => ExternalContextSupport.externalContext.getRequest.credentials flatMap (_.userAndGroup.groupname)),
    "relevant-form-values-string" -> (() => Some(FormRunnerMetadata.findAllControlsWithValues(outputIsHtml = false, Nil))),
    "wizard-current-page-name"    -> (() => Wizard.wizardCurrentPageNameOpt),
    "wizard-toc-position"         -> (() => Wizard.wizardTocPositionOpt)
  )

  val BooleanGettersByName = List(
    "is-browser-environment"      -> (() => CoreCrossPlatformSupport.isJsEnv),
    "is-pe"                       -> (() => Version.isPE),
    "is-service-path"             -> (() => FormRunner.isServicePath(XFormsFunction.context)),
    "is-keep-form-session"        -> (() => FormRunner.isKeepFormSession(XFormsFunction.context)),
    "is-background"               -> (() => FormRunner.isBackground(XFormsFunction.context, FormRunnerParams())),
    "is-noscript"                 -> (() => false),
    "is-form-data-valid"          -> (() => countValidationsByLevel(ErrorLevel) == 0),
    "is-wizard-toc-shown"         -> (() => Wizard.isWizardTocShown),
    "is-wizard-body-shown"        -> (() => Wizard.isWizardBodyShown),
    "is-wizard-first-page"        -> (() => Wizard.isWizardFirstPage),
    "is-wizard-last-page"         -> (() => Wizard.isWizardLastPage),
    "is-wizard-separate-toc"      -> (() => Wizard.isWizardSeparateToc),
    "can-create"                  -> (() => FormRunner.canCreate),
    "can-read"                    -> (() => FormRunner.canRead),
    "can-update"                  -> (() => FormRunner.canUpdate),
    "can-delete"                  -> (() => FormRunner.canDelete),
    "can-list"                    -> (() => FormRunner.canList),
    "owns-lease-or-none-required" -> (() => FormRunner.userOwnsLeaseOrNoneRequired)
  )

  val DateTimeGettersByName = List(
    "created-dateTime"            -> (() => FormRunner.documentCreatedDateAsInstant.map(_.toEpochMilli)),
    "modified-dateTime"           -> (() => FormRunner.documentModifiedDateAsInstant.map(_.toEpochMilli)),
  )

  private val IndexedStringFunctions = (
    for {
      ((_, fun), index) <- StringGettersByName.zipWithIndex
    } yield
      index -> fun
  ).toMap

  private val IndexedBooleanFunctions = (
    for {
      ((_, fun), index) <- BooleanGettersByName.zipWithIndex
    } yield
      index -> fun
  ).toMap

  private val IndexedDateTimeFunctions = (
    for {
      ((_, fun), index) <- DateTimeGettersByName.zipWithIndex
    } yield
      index -> fun
  ).toMap

  class StringFunction extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(xpathContext: XPathContext): StringValue =
      IndexedStringFunctions(operation).apply()
  }

  class BooleanFunction extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(xpathContext: XPathContext): BooleanValue =
      IndexedBooleanFunctions(operation).apply()
  }

  class DateTimeFunction extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(xpathContext: XPathContext): DateTimeValue =
      IndexedDateTimeFunctions(operation).apply() map
        (new java.util.Date(_))                   map
        DateTimeValue.fromJavaDate                orNull
  }

  class FRProcessDateTime extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(xpathContext: XPathContext): DateTimeValue =
      SimpleProcess.runningProcessDateTime match {
        case Some(instant) => DateTimeValue.fromJavaDate(java.util.Date.from(instant))
        case None          => throw new IllegalStateException("fr:process-dateTime() called outside of a process context")
      }
  }

  class FRRunProcessByName extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(context: XPathContext): BooleanValue = {
      val isCallerRestricted = Option(XFormsFunction.context).exists(_.isFunctionsRestricted)
      SimpleProcess.runProcessByName(
        scope              = stringArgument(0)(context),
        name               = stringArgument(1)(context),
        isCallerRestricted = isCallerRestricted
      ).left.toOption.map(_.isSuccess)
    }
  }

  class FRRunProcess extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(context: XPathContext): BooleanValue = {
      val isCallerRestricted = Option(XFormsFunction.context).exists(_.isFunctionsRestricted)
      SimpleProcess.runProcess(
        scope        = stringArgument(0)(context),
        process      = stringArgument(1)(context),
        isRestricted = isCallerRestricted
      ).left.toOption.map(_.isSuccess)
    }
  }

  class FRDataset extends SystemFunction {

    // Rewrite `fr:dataset($arg1)` into `instance(concat('fr-dataset-', $arg1))`
    override def simplify(visitor: ExpressionVisitor): Expression = {

      simplifyArguments(visitor)

      val concatFn =
        SystemFunction.makeSystemFunction(
          "concat",
          Array(new StringLiteral("fr-dataset-"), getArguments()(0))
        )

      // From `Expression.java`: "The rule is that an implementation of simplify(), typeCheck(), or optimize()
      // that returns a value other than `this` is required to set the location information and parent pointer
      // in the new child expression."
      concatFn.setContainer(getContainer)
      ExpressionTool.copyLocationInfo(this, concatFn)

      val instanceFn = new function.Instance
      instanceFn.setDetails(XFormsFunctionLibrary.getEntry(XFORMS_NAMESPACE_URI, "instance", 1).get)
      instanceFn.setFunctionName(new StructuredQName("", XFORMS_NAMESPACE_URI, "instance"))
      instanceFn.setArguments(Array(concatFn))

      instanceFn.setContainer(getContainer)
      ExpressionTool.copyLocationInfo(this, instanceFn)

      instanceFn.simplify(visitor)

      instanceFn
    }
  }

  class FRControlStringValue extends FunctionSupport with RuntimeDependentFunction with ControlValuePathMapSupport {

    override def iterate(context: XPathContext): SequenceIterator = {

      implicit val xpc: XPathContext           = context
      implicit val xfc: XFormsFunction.Context = XFormsFunction.context

      FormRunner.resolveTargetRelativeToActionSourceOpt(
        actionSourceAbsoluteId  = XFormsId.effectiveIdToAbsoluteId(XFormsFunction.context.sourceEffectiveId),
        targetControlName       = stringArgument(0),
        followIndexes           = booleanArgumentOpt(1) getOrElse false,
        libraryOrSectionNameOpt = stringArgumentOpt(2).map(_.trimAllToEmpty).map(Right.apply)
      ) map {
        _.map(_.getStringValue).toList // https://github.com/orbeon/orbeon-forms/issues/6016
      }
    }
  }

  class FRControlTypedValue extends FunctionSupport with RuntimeDependentFunction with ControlValuePathMapSupport {

    override def evaluateItem(context: XPathContext): Item = {

      implicit val xpc: XPathContext           = context
      implicit val xfc: XFormsFunction.Context = XFormsFunction.context

      val resolvedItems =
        FormRunner.resolveTargetRelativeToActionSourceOpt(
          actionSourceAbsoluteId  = XFormsId.effectiveIdToAbsoluteId(XFormsFunction.context.sourceEffectiveId),
          targetControlName       = stringArgument(0),
          followIndexes           = booleanArgumentOpt(1) getOrElse false,
          libraryOrSectionNameOpt = stringArgumentOpt(2).map(_.trimAllToEmpty).map(Right.apply)
        ) getOrElse
          Iterator.empty

      val allItems =
        resolvedItems map { item =>
          try {
            // `TypedNodeWrapper.getTypedValue` *should* return a single value or throw
            Option(item.getTypedValue.next()) getOrElse EmptySequence.getInstance
          } catch {
            case _: TypedValueException => EmptySequence.getInstance
          }
        }

      ArrayFunctions.createValue(allItems.to(Vector))
    }
  }

  trait ControlValuePathMapSupport {

    self: FunctionSupport =>

    override def addToPathMap(
      pathMap       : PathMap,
      pathMapNodeSet: PathMapNodeSet
    ): PathMapNodeSet = {
      arguments.head match {
        case s: StringLiteral =>

          val controlName = s.getStringValue

          implicit val pathMapCtx   : SimplePathMapContext = getPathMapContext(pathMap)
          implicit val exprContainer: Container            = getContainer

          // for example `my-section-section`
          val sectionNameOpt =
            arguments.lift.apply(2)
              .collect { case s: StringLiteral => s.getStringValue }
              .map(_.trimAllToEmpty)

          val instancePathOpt =
            sectionNameOpt match {
              case Some("") =>
                // Explicitly search the top-level scope (of the part, but for now we don't specify what should happen
                // across parts.
                PathMapSupport.findInstancePathInScope(pathMapCtx.partAnalysisCtx.startScope, controlName)
              case Some(sectionName) =>

                // The section can be a top-level one or a nested section, but it must be in the top-level scope
                for {
                  sectionTemplateComponent <- PathMapSupport.findSectionTemplateComponent(s"$sectionName-content-control")
                  concreteBinding          <- sectionTemplateComponent.bindingOpt
                  componentMainModelId     = s"${sectionTemplateComponent.localName}-model"
                  instancePath             <- PathMapSupport.findInstancePath(concreteBinding.innerScope, componentMainModelId, controlName)
                } yield
                  instancePath

              case None =>
                // No section specified, search in the current context, that is in the same scope as the context
                // expression. This can either be the top-level scope, or a section template scope.
                PathMapSupport.findInstancePathInScope(pathMapCtx.element.scope, controlName)
            }

          instancePathOpt match {
            case Some((instancePrefixedId, path)) =>
              PathMapSupport.addAbsoluteInstancePath(
                pathMap,
                instancePrefixedId,
                path,
                isAttribute = false
              )
            case None =>
              // If we cannot determine the dependency, we conservatively invalidate
              pathMap.setInvalidated(true)
          }
        case _ =>
          // Control name is not a literal, so we cannot determine the dependency
          pathMap.setInvalidated(true)
      } // match
      null
    } // addToPathMap
  }// class FRControlStringValue

  // For instance, `fr:component-param-value('decimal-separator')`
  //
  // This searches bound element attributes, the `fr-form-metadata` instance, and properties.
  //
  // We search `fr-form-metadata` statically, since we know that it is readonly and inline.
  //
  class FRComponentParam extends FunctionSupport with RuntimeDependentFunction {

    override def evaluateItem(xPathContext: XPathContext): AtomicValue = {

      implicit val xpc: XPathContext           = xPathContext
      implicit val xfc: XFormsFunction.Context = XFormsFunction.context

      FRComponentParamSupport.componentParamValue(
        paramName            = QName(stringArgument(0)),
        sourceComponentIdOpt = stringArgumentOpt(1),
        property             = Property.property(_, xfc.containingDocument.staticState.propertyProfileOpt, _)
      ).orNull
    }

    override def addToPathMap(
      pathMap        : PathMap,
      pathMapNodeSet : PathMapNodeSet
    ): PathMapNodeSet =
      arguments.head match {
        case s: StringLiteral =>

          val paramName = s.getStringValue

          val context = getPathMapContext(pathMap)

          val boundElemOpt =
            ancestorsIterator(context.element, includeSelf = false)
              .collectFirst { case c: ComponentControl => c }
              .orElse {
                context.element match {
                  case staticBind: StaticBind =>
                    staticBind.nameOpt
                      .orElse(frc.controlNameFromIdOpt(staticBind.staticId))
                      .map(controlName => staticBind.scope.prefixedIdForStaticId(frc.controlId(controlName)))
                      .flatMap(context.partAnalysisCtx.findControlAnalysis)
                      .collect { case c: ComponentControl => c }
                      .orElse {
                        context.partAnalysisCtx.iterateControlsNoModels.collectFirst {
                          case c: ComponentControl
                            if c.scope == staticBind.scope && (
                              c.bind.contains(staticBind.staticId) ||
                              (c.bind.isEmpty && c.ref.isDefined && c.ref == staticBind.ref)
                            ) => c
                        }
                      }
                  case _ =>
                    None
                }
              }

          // The following causes the use of `fr:component-param-value()` to be invalidated only if there is an
          // attribute and it might be an AVT. If the parameter is a literal, this makes sense, as it will never change.
          // Any dependency on `fr-form-metadata` does not need to be handled, as that is an immutable instance.
          //
          // TODO: handle AVT dependencies
          val hasAttributeAndIsNotAvt =
            boundElemOpt.exists(_.attributeValueOpt(paramName).exists(v => ! XMLUtils.maybeAVT(v)))

          val doesNotHaveAttribute =
            boundElemOpt.exists(_.attributeValueOpt(paramName).isEmpty)

          if (hasAttributeAndIsNotAvt || doesNotHaveAttribute) {
            pathMapNodeSet
          } else {
            pathMap.setInvalidated(true)
            null
          }
        case _ =>
          pathMap.setInvalidated(true)
          null
      }
  }

  class FRComponentParamByType extends FunctionSupport with RuntimeDependentFunction {

    override def evaluateItem(xPathContext: XPathContext): AtomicValue = {

      implicit val xpc: XPathContext           = xPathContext
      implicit val xfc: XFormsFunction.Context = XFormsFunction.context

      FRComponentParamSupport.componentParamValueByType(
        paramName  = qNameArgument(0),
        directName = qNameArgument(1),
        property   = Property.property(_, xfc.containingDocument.staticState.propertyProfileOpt)
      ).orNull
    }
  }

  class FRListPdfTemplates extends FunctionSupport with RuntimeDependentFunction {
    override def iterate(context: XPathContext): SequenceIterator =
      FormRunnerRenderedFormat.listPdfTemplates map { template =>
        MapFunctions.createValue(
          Map[AtomicValue, ValueRepresentation](
            (SaxonUtils.fixStringValue("path"), template.path),
            (SaxonUtils.fixStringValue("name"), template.nameOpt map stringToStringValue getOrElse EmptySequence.getInstance),
            (SaxonUtils.fixStringValue("lang"), template.langOpt map stringToStringValue getOrElse EmptySequence.getInstance)
          )
        )
      }
  }

  class FRUsePdfTemplate extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(context: XPathContext): BooleanValue =
      FormRunnerRenderedFormat.usePdfTemplate(ExternalContextSupport.externalContext.getRequest)
  }

  class FRPdfTemplateName extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(context: XPathContext): StringValue = {
      // Extract the PDF template name from the function context
      Option(XFormsFunction.context).flatMap(_.pdfTemplateNameOpt)
    }
  }

  class FRCreatedWithOrNewer extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(context: XPathContext): BooleanValue =
      FRCreatedWithOrNewerSupport.isCreatedWithOrNewer(XFormsFunction.context.container, stringArgument(0)(context))
  }

  class FRIsContentClean extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(context: XPathContext): BooleanValue = {
      val text = stringArgumentOpt(0)(context).getOrElse("")
      val lang = stringArgumentOpt(1)(context).getOrElse("")
      ContentFilter.isContentClean(text, lang)
    }
  }

  class FRContentFilterHighlightHtml extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(context: XPathContext): StringValue = {
      val text = stringArgumentOpt(0)(context).getOrElse("")
      val lang = stringArgumentOpt(1)(context).getOrElse("")
      ContentFilter.highlightContent(text, lang)
    }
  }

  class FRFormRunnerLink extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(context: XPathContext): StringValue =
      FormRunner.buildLinkBackToFormRunnerUsePageName(
        stringArgument(0)(context),
        booleanArgumentOpt(1)(context).getOrElse(false)
      )
  }

  class FRIsEmbedded extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(context: XPathContext): BooleanValue =
      FormRunner.isEmbedded(stringArgumentOpt(0)(context))
  }

  class FRSecret extends FunctionSupport with RuntimeDependentFunction with AddToPathMap {
    override def evaluateItem(context: XPathContext): StringValue =
      FormRunnerSecretAccess.resolveSecret(stringArgument(0)(context))
  }

  class FREvaluateFromProperty extends DefaultFunctionSupport with RuntimeDependentFunction {
    override def iterate(xpathContext: XPathContext): SequenceIterator = {

      implicit val xpc   : XPathContext           = xpathContext
      implicit val xfc   : XFormsFunction.Context = XFormsFunction.context
      implicit val logger: IndentedLogger         = FormRunner.newIndentedLogger

      val profileOpt                 = xfc.containingDocument.staticState.propertyProfileOpt
      val paramsOpt                  = FormRunnerParamsOpt()
      val isInternalUnrestrictedForm = paramsOpt.exists(p => FormRunner.isFormBuilder(p) || FormRunner.isFormConfiguration(p))
      val nonBootLibOpt =
        if (isInternalUnrestrictedForm)
          None
        else {
          val allowed =
            paramsOpt match {
              case Some(params) if params.app != "*" && params.form != "*" =>
                FormRunnerAllowedFunctions.allowedFunctions(params.app, params.form, profileOpt).withCompilerHelpers
              case _ =>
                AllowedFunctions.Default.withCompilerHelpers
            }
          Some(WhitelistedFunctionLibrary(FormRunner.componentsFunctionLibrary, allowed))
        }

      FormRunnerRename.replaceVarReferencesWithFunctionCallsFromPropertyAsExpr(
        propertyName              = stringArgument(1),
        avt                       = false,
        libraryName               = None,
        norewrite                 = Set.empty,
        profileOpt                = profileOpt,
        functionLibrary           = FormRunner.componentsFunctionLibrary,
        nonBootFunctionLibraryOpt = nonBootLibOpt
      )
      .map { rewrittenXPathExpr =>
        try
          EvaluateSupport.evaluateInContextFromXPathExpr(
            expr               = rewrittenXPathExpr,
            exprVarEffectiveId = stringArgument(2),
            exprContextItem    = itemArgument(0),
            xfcd               = xfc.containingDocument
          ).toList
        catch {
          case NonFatalCheckTypedValueExceptionNoLogging((_, true)) =>
            List(BooleanValue.FALSE)
        }
      }
    }
  }

  class FREvaluateFromNode extends DefaultFunctionSupport with RuntimeDependentFunction {
    override def iterate(xpathContext: XPathContext): SequenceIterator = {

      implicit val xpc   : XPathContext           = xpathContext
      implicit val xfc   : XFormsFunction.Context = XFormsFunction.context
      implicit val logger: IndentedLogger         = FormRunner.newIndentedLogger

      val compiledExprOpt =
        for {
          nodeInfo <- itemArgumentOpt(1).collect { case ni: NodeInfo => ni }
          rawExpr  <- nodeInfo.stringValue.trimAllToOpt
        } yield {
          val nsElem =
            if (nodeInfo.isAttribute)
              Option(nodeInfo.getParent).getOrElse(nodeInfo)
            else
              nodeInfo
          val namespaceMapping =
            NamespaceMapping(
              ProcessEditorUI.ProcessNamespaceMapping ++
              nsElem.namespaceMappings.toMap +
              ("frf" -> "java:org.orbeon.oxf.fr.FormRunner")
            )
          val rewritten =
            FormRunnerRename.replaceVarReferencesWithFunctionCalls(
              xpathString      = rawExpr,
              namespaceMapping = namespaceMapping,
              library          = FormRunner.componentsFunctionLibrary,
              avt              = false,
              libraryNameOpt   = None,
              norewrite        = Set.empty
            )
          StaticXPath.compileExpression(
            xpathString      = rewritten,
            namespaceMapping = namespaceMapping,
            locationData     = null,
            functionLibrary  = FormRunner.componentsFunctionLibrary,
            avt              = false
          )
        }

      compiledExprOpt.map { rewrittenXPathExpr =>
        try
          EvaluateSupport.evaluateInContextFromXPathExpr(
            expr               = rewrittenXPathExpr,
            exprVarEffectiveId = stringArgument(2),
            exprContextItem    = itemArgument(0),
            xfcd               = xfc.containingDocument
          ).toList
        catch {
          case NonFatalCheckTypedValueExceptionNoLogging((_, true)) =>
            List(BooleanValue.FALSE)
        }
      }
    }
  }

  trait FRParamsFunction[R >: Null <: AtomicValue] extends FunctionSupport with RuntimeDependentFunction {

    val elemNames: List[String]
    def fromParams(params: FormRunnerParams): Option[R]

    override def evaluateItem(context: XPathContext): R =
      FormRunnerParamsOpt().flatMap(fromParams).orNull

    override def addToPathMap(pathMap: PathMap, pathMapNodeSet: PathMapNodeSet): PathMapNodeSet = {

      def newInstanceExpression: Instance = {
        val instanceExpression = new Instance

        instanceExpression.setFunctionName(new StructuredQName("", NamespaceConstant.FN, "instance"))
        instanceExpression.setArguments(Array(new StringLiteral("fr-parameters-instance")))

        instanceExpression.setContainer(getContainer)

        instanceExpression
      }

      elemNames.foreach { elemName =>
        new AxisExpression(
          Axis.CHILD,
          new NameTest(Type.ELEMENT, "", elemName, getExecutable.getConfiguration.getNamePool)
        )
        .addToPathMap(
          pathMap,
          new PathMap.PathMapNodeSet(pathMap.makeNewRoot(newInstanceExpression))
        )
        .setAtomized()
      }

      null
    }
  }

  // Can change, for example between `new` and `edit`
  class FRMode extends FRParamsFunction[StringValue] {
    override val elemNames: List[String] = List("mode")
    override def fromParams(params: FormRunnerParams): Option[StringValue] = Some(params.mode)
  }

  // Cannot change over the course of the form's lifetime
  class FRAppName extends DefaultFunctionSupport with AddToPathMap {
    override def evaluateItem(context: XPathContext): StringValue = FormRunnerParams().app
  }

  // Cannot change over the course of the form's lifetime
  class FRFormName extends DefaultFunctionSupport with AddToPathMap {
    override def evaluateItem(context: XPathContext): StringValue = FormRunnerParams().form
  }

  // Can change when creating a new document id
  class FRDocumentId extends FRParamsFunction[StringValue] {
    override val elemNames: List[String] = List("document")
    override def fromParams(params: FormRunnerParams): Option[StringValue] = params.document.map(stringToStringValue)
  }

  // Can change between draft and non-draft
  class FRIsDraft extends FRParamsFunction[BooleanValue] {
    override val elemNames: List[String] = List("draft")
    override def fromParams(params: FormRunnerParams): Option[BooleanValue] = Some(booleanToBooleanValue(params.isDraft.getOrElse(false)))
  }

  // Cannot change between form-builder and non-form-builder over the course of the form's lifetime
  class FRIsFormBuilder extends DefaultFunctionSupport with AddToPathMap {
    override def evaluateItem(context: XPathContext): BooleanValue =
      FormRunnerParamsOpt().exists(FormRunner.isFormBuilder(_))
  }

  // Cannot change between design-time and non-design-time over the course of the form's lifetime
  class FRIsDesignTime extends DefaultFunctionSupport with AddToPathMap {
    override def evaluateItem(context: XPathContext): BooleanValue = {
      implicit val xfc: XFormsFunction.Context = XFormsFunction.context
      FormRunnerParamsOpt().exists(FormRunner.isDesignTime(_, xfc))
    }
  }

  // Cannot change between readonly and non-readonly mode over the course of the form's lifetime
  class FRIsReadonlyMode extends DefaultFunctionSupport with AddToPathMap {
    override def evaluateItem(context: XPathContext): BooleanValue =
      FormRunnerParamsOpt().exists(p => FormRunner.isReadonlyMode(p))
  }

  // A given form version does not change over the course of the form's lifetime
  class FRFormVersion extends DefaultFunctionSupport with AddToPathMap {
    override def evaluateItem(context: XPathContext): IntegerValue =
      FormRunnerParamsOpt().map(p => Int64Value.makeIntegerValue(p.formVersion)).orNull
  }

  // A given attachment form version does not change over the course of the form's lifetime
  class FRAttachmentFormVersion extends DefaultFunctionSupport with AddToPathMap {
    override def evaluateItem(context: XPathContext): IntegerValue = {
      implicit val xfc: XFormsFunction.Context = XFormsFunction.context
      FormRunnerParamsOpt().map { implicit frp =>
        Int64Value.makeIntegerValue(FRComponentParamSupport.attachmentFormVersion)
      }.orNull
    }
  }

  class FRAttachmentId extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(xpathContext: XPathContext): StringValue = {
      // Extract the attachment ID from the function context
      Option(XFormsFunction.context).flatMap(_.attachmentIdOpt)
    }
  }

  class FRAttachmentControlName extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(xpathContext: XPathContext): StringValue =
      itemArgumentOrContextOpt(0)(xpathContext).collect { case nodeInfo: NodeInfo =>
        if (nodeInfo.localname == "_") nodeInfo.getParent.localname else nodeInfo.localname
      }
  }

  trait FRAttachmentFunction extends FunctionSupport with RuntimeDependentFunction {
    def attribute: String

    def value(xpathContext: XPathContext): Option[String] =
      itemArgumentOrContextOpt(0)(xpathContext).collect { case nodeInfo: NodeInfo =>
        (nodeInfo /@ attribute).stringValue
      }
  }

  class FRAttachmentFilename extends FRAttachmentFunction {
    override val attribute = "filename"
    override def evaluateItem(xpathContext: XPathContext): StringValue =
      value(xpathContext)
  }

  class FRAttachmentMediatype extends FRAttachmentFunction {
    override val attribute = "mediatype"
    override def evaluateItem(xpathContext: XPathContext): StringValue =
      value(xpathContext)
  }

  class FRAttachmentSize extends FRAttachmentFunction {
    override val attribute = "size"
    override def evaluateItem(xpathContext: XPathContext): Int64Value =
      value(xpathContext).map(string => new Int64Value(string.toLong)).orNull
  }

  class FRAttachmentFormMaxSize extends DefaultFunctionSupport with AddToPathMap {
    override def evaluateItem(xpathContext: XPathContext): Int64Value =
      FRAttachmentQuotaSupport.formMaxSizeOpt(XFormsFunction.context.containingDocument).map(new Int64Value(_)).orNull
  }

  class FRAttachmentFormSize extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(xpathContext: XPathContext): Int64Value =
      FRAttachmentQuotaSupport.formCurrentSizeOpt(XFormsFunction.context.containingDocument).map(new Int64Value(_)).orNull
  }

  class FRAttachmentFormRemainingSize extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(xpathContext: XPathContext): Int64Value =
      FRAttachmentQuotaSupport.formRemainingSizeOpt(XFormsFunction.context.containingDocument).map(new Int64Value(_)).orNull
  }

  trait FRAttachmentControlQuotaFunction[R >: Null <: AtomicValue] extends FunctionSupport with RuntimeDependentFunction {
    protected def fromQuota(quota: FRAttachmentQuotaSupport.ControlQuota): Option[R]

    override def evaluateItem(xpathContext: XPathContext): R = {
      implicit val xpc: XPathContext           = xpathContext
      implicit val xfc: XFormsFunction.Context = XFormsFunction.context
      FRAttachmentQuotaSupport.resolveAttachmentTarget(itemArgumentOpt(0), None)
        .map { case (boundNode, isMultiple) => FRAttachmentQuotaSupport.controlQuota(xfc.containingDocument, boundNode, isMultiple) }
        .flatMap(fromQuota)
        .orNull
    }
  }

  class FRAttachmentMaxSizePerFile extends FRAttachmentControlQuotaFunction[Int64Value] {
    protected def fromQuota(quota: FRAttachmentQuotaSupport.ControlQuota): Option[Int64Value] =
      quota.maxSizePerFile match {
        case org.orbeon.datatypes.MaximumSize.LimitedSize(n) => Some(new Int64Value(n))
        case org.orbeon.datatypes.MaximumSize.UnlimitedSize  => None
      }
  }

  class FRAttachmentMaxSizeAggregate extends FRAttachmentControlQuotaFunction[Int64Value] {
    protected def fromQuota(quota: FRAttachmentQuotaSupport.ControlQuota): Option[Int64Value] =
      quota.maxSizeAggregateControl match {
        case org.orbeon.datatypes.MaximumSize.LimitedSize(n) => Some(new Int64Value(n))
        case org.orbeon.datatypes.MaximumSize.UnlimitedSize  => None
      }
  }

  class FRAttachmentControlSize extends FRAttachmentControlQuotaFunction[Int64Value] {
    protected def fromQuota(quota: FRAttachmentQuotaSupport.ControlQuota): Option[Int64Value] =
      Some(new Int64Value(quota.currentSizeControl))
  }

  class FRAttachmentRemainingSize extends FRAttachmentControlQuotaFunction[Int64Value] {
    protected def fromQuota(quota: FRAttachmentQuotaSupport.ControlQuota): Option[Int64Value] =
      quota.effectiveRemainingSize match {
        case org.orbeon.datatypes.MaximumSize.LimitedSize(n) => Some(new Int64Value(n))
        case org.orbeon.datatypes.MaximumSize.UnlimitedSize  => None
      }
  }

  class FRAttachmentCount extends FRAttachmentControlQuotaFunction[Int64Value] {
    protected def fromQuota(quota: FRAttachmentQuotaSupport.ControlQuota): Option[Int64Value] =
      Some(new Int64Value(quota.currentFiles.toLong))
  }

  class FRAttachmentMaxFiles extends FRAttachmentControlQuotaFunction[Int64Value] {
    protected def fromQuota(quota: FRAttachmentQuotaSupport.ControlQuota): Option[Int64Value] =
      quota.maxFiles match {
        case org.orbeon.datatypes.MaximumFiles.LimitedFiles(n) => Some(new Int64Value(n.toLong))
        case org.orbeon.datatypes.MaximumFiles.UnlimitedFiles  => None
      }
  }

  class FRAttachmentMinFiles extends FRAttachmentControlQuotaFunction[Int64Value] {
    protected def fromQuota(quota: FRAttachmentQuotaSupport.ControlQuota): Option[Int64Value] =
      quota.minFilesOpt.map(n => new Int64Value(n.toLong))
  }

  class FRAttachmentRemainingFiles extends FRAttachmentControlQuotaFunction[Int64Value] {
    protected def fromQuota(quota: FRAttachmentQuotaSupport.ControlQuota): Option[Int64Value] =
      quota.remainingFilesOpt.map(n => new Int64Value(n.toLong))
  }

  class FRAttachmentAutomaticHint extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(xpathContext: XPathContext): StringValue = {
      implicit val xpc: XPathContext           = xpathContext
      implicit val xfc: XFormsFunction.Context = XFormsFunction.context
      FRAttachmentQuotaSupport.resolveAttachmentTarget(itemArgumentOpt(0), booleanArgumentOpt(1))
        .flatMap { case (boundNode, isMultiple) =>
          FRAttachmentQuotaSupport.automaticHint(xfc.containingDocument, boundNode, isMultiple)
        }
        .map(stringToStringValue)
        .orNull
    }
  }

  class FRSaveState extends FunctionSupport with RuntimeDependentFunction {
    override def evaluateItem(xpathContext: XPathContext): StringValue = {
      implicit val xpc: XPathContext           = xpathContext
      implicit val xfc: XFormsFunction.Context = XFormsFunction.context

      implicit val formRunnerParams: FormRunnerParams = FormRunnerParams()

      val modePublicName =
        stringArgumentOpt(0).getOrElse(formRunnerParams.mode)

      val workflowStageOpt =
        stringArgumentOpt(1, emptySequenceIsNone = true).flatMap(_.trimAllToOpt)

      val preserveRenderedFormats =
        booleanArgumentOpt(2).getOrElse(false)

      val continuationMode =
        ModeType.modeFromPublicName(
          modePublicName,
          excludeSecondaryModes = true,
          FormRunner.customModes
        )
        .getOrElse(throw new IllegalArgumentException(s"Unknown mode requested: `$modePublicName`"))

      FormRunnerExternalMode.saveState(
        data                = FormRunner.formInstance.root,
        currentLang         = FormRunner.currentLang,
        embeddable          = xfc.containingDocument.isEmbeddedFromUrlParam,
        continuationMode    = continuationMode,
        privateModeMetadata = {
          val privateModeMetadata =
            SimpleProcess.privateModeMetadataFromCurrent(preserveRenderedFormats)
          workflowStageOpt match {
            case Some(workflowStage) =>
              privateModeMetadata.copy(workflowStage = workflowStage.some)
            case None =>
              privateModeMetadata
          }
        },
        urlParameters       = xfc.containingDocument.getRequestParameters,
      )
    }
  }
}

class FRProcessTemplate extends FunctionSupport with RuntimeDependentFunction {
  override def evaluateItem(xpathContext: XPathContext): StringValue = {

    implicit val xpc   : XPathContext             = xpathContext
    implicit val xfcd  : XFormsContainingDocument = XFormsFunction.context.containingDocument
    implicit val logger: IndentedLogger           = FormRunner.newIndentedLogger

    // Create new function context based on the containing document, because that's what `EvaluatedParams` needs to
    // resolve binds
    implicit val xfc: XFormsFunction.Context = FormRunner.functionContextForFormRunnerContainingDocument(xfcd)

    val templateString =  stringArgument(0)

    // xxx lang?

    // Are we outputting HTML? This was previously hardcoded to true, so we keep true as a default value.
    val outputIsHtml = booleanArgumentOpt(2).getOrElse(true)

    val paramElems = Implicits.asScalaIterator(itemsArgument(1)).collect {
      case nodeInfo: NodeInfo if nodeInfo.getNodeKind == Type.ELEMENT =>
        nodeInfo
    }

    val params = EmailMetadataParsing.parseParameters(paramElems.to(Iterable))

    EvaluatedParams.fromEmailMetadataUsingContainingDocument(params.toList, Nil)
      .processedTemplate(outputIsHtml, templateString)
  }
}

class FRRenderedFormatUrl extends FunctionSupport with RuntimeDependentFunction {
  override def evaluateItem(xpathContext: XPathContext): StringValue = {

    implicit val xpc             : XPathContext     = xpathContext
    implicit val formRunnerParams: FormRunnerParams = FormRunnerParams()
    implicit val externalContext : ExternalContext  = ExternalContextSupport.externalContext

    import FormRunnerRenderedFormat.*

    val usePdfTemplate          = booleanArgument(1, default = true)
    val pdfTemplateNameOpt      = stringArgumentOpt(2).flatMap(_.trimAllToOpt)
    val createHardLinkIfPresent = booleanArgumentOpt(3).getOrElse(false)

    val currentFormLang = FormRunner.currentLang

    val request =
      RenderedFormat.withName(stringArgument(0)) match {
        case format: RenderedFormat.Print =>
          PrintRequest(
            format,
            PdfRendering.templateOrAutomatic(
              frFormAttachmentsRootElemOpt = FormRunnerActionsCommon.findFrFormAttachmentsRootElem,
              usePdfTemplate               = usePdfTemplate,
              pdfTemplateNameOpt           = pdfTemplateNameOpt,
              pdfTemplateLangOpt           = None, // Not passed to the function
              automatic                    = PdfRendering.Automatic(currentFormLang),
              defaultLang                  = currentFormLang
            )
          )
        case format: RenderedFormat.Export =>
          ExportRequest(format)
      }

    SimpleProcess.tryCreateRenderedFormatIfNeeded(
      request                 = request,
      createHardLinkIfPresent = createHardLinkIfPresent
    )
    .toOption
    .map(_._1.toString)
    .map(XFormsUploadControl.hmacURL(_, None, None, None)) // add HMAC so we can allow access via download
  }
}

class FRRenderedFormatFilename extends FunctionSupport with RuntimeDependentFunction {
  override def evaluateItem(xpathContext: XPathContext): StringValue = {
    implicit val xpc             : XPathContext     = xpathContext
    implicit val formRunnerParams: FormRunnerParams = FormRunnerParams()
    FormRunnerActionsSupport.filenameForRenderedFormat(RenderedFormat.withName(stringArgument(0)))
  }
}

class FRWorkflowStageValue extends FunctionSupport with RuntimeDependentFunction {

  override def evaluateItem(context: XPathContext): StringValue =
   FormRunner.documentWorkflowStage

  override def addToPathMap(
    pathMap        : PathMap,
    pathMapNodeSet : PathMapNodeSet
  ): PathMapNodeSet = {

    implicit val exprContainer: Container            = getContainer

    PathMapSupport.addAbsoluteInstancePath(
      pathMap            = pathMap,
      instancePrefixedId = "fr-document-metadata",
      path               = List(QName("workflow-stage")),
      isAttribute        = true
    )

    null
  }
}

class FRIsFormDataSaved extends FunctionSupport with RuntimeDependentFunction {

  override def evaluateItem(context: XPathContext): BooleanValue =
    FormRunner.isFormDataSaved

  override def addToPathMap(
    pathMap        : PathMap,
    pathMapNodeSet : PathMapNodeSet
  ): PathMapNodeSet = {

    implicit val exprContainer: Container = getContainer

    PathMapSupport.addAbsoluteInstancePath(
      pathMap            = pathMap,
      instancePrefixedId = Names.PersistenceInstance,
      path               = List(QName("data-status")),
      isAttribute        = false
    )

    null
  }
}

class FRDataStatus extends FunctionSupport with RuntimeDependentFunction {

  override def evaluateItem(context: XPathContext): StringValue =
    FormRunner.formDataStatus.entryName

  override def addToPathMap(
    pathMap        : PathMap,
    pathMapNodeSet : PathMapNodeSet
  ): PathMapNodeSet = {

    implicit val exprContainer: Container = getContainer

    List(
      List(QName("data-status")),
      List(QName("saved")),
      List(QName("autosave"), QName("status")),
    ).foreach { path =>
      PathMapSupport.addAbsoluteInstancePath(
        pathMap            = pathMap,
        instancePrefixedId = Names.PersistenceInstance,
        path               = path,
        isAttribute        = false
      )
    }

    null
  }
}

class FRLang extends FunctionSupport with RuntimeDependentFunction {

  override def evaluateItem(xpathContext: XPathContext): StringValue =
    FormRunner.currentLang

  override def addToPathMap(
    pathMap        : PathMap,
    pathMapNodeSet : PathMapNodeSet
  ): PathMapNodeSet = {

    implicit val exprContainer: Container = getContainer

    PathMapSupport.addAbsoluteInstancePath(
      pathMap            = pathMap,
      instancePrefixedId = "fr-language-instance",
      path               = Nil,
      isAttribute        = false
    )

    null
  }
}

class FRFrLang extends FunctionSupport with RuntimeDependentFunction {

  override def evaluateItem(xpathContext: XPathContext): StringValue =
    FormRunner.currentFRLang

  override def addToPathMap(
    pathMap        : PathMap,
    pathMapNodeSet : PathMapNodeSet
  ): PathMapNodeSet = {

    implicit val exprContainer: Container = getContainer

    PathMapSupport.addAbsoluteInstancePath(
      pathMap            = pathMap,
      instancePrefixedId = "fr-fr-language-instance",
      path               = Nil,
      isAttribute        = false
    )

    null
  }
}

class FBLang extends FunctionSupport with RuntimeDependentFunction {

  override def evaluateItem(xpathContext: XPathContext): StringValue =
    FormRunner.currentFBLang

  override def addToPathMap(
    pathMap        : PathMap,
    pathMapNodeSet : PathMapNodeSet
  ): PathMapNodeSet = {

    implicit val exprContainer: Container = getContainer

    PathMapSupport.addAbsoluteInstancePath(
      pathMap            = pathMap,
      instancePrefixedId = "fb-language-instance",
      path               = Nil,
      isAttribute        = false
    )

    null
  }
}

class FRResource extends FunctionSupport with RuntimeDependentFunction {

  override def evaluateItem(xpathContext: XPathContext): StringValue = {

    implicit val ctx: XPathContext           = xpathContext
    implicit val xfc: XFormsFunction.Context = XFormsFunction.context

    FRResourceSupport.r(
      resourceKey        = stringArgument(0),
      instanceOpt        = stringArgumentOpt(1),
      fallbackLangOpt    = xfc.containingDocument.rFallbackLang
    )
  }

  override def addToPathMap(
    pathMap        : PathMap,
    pathMapNodeSet : PathMapNodeSet
  ): PathMapNodeSet = {

    XXFormsResource.updatePathMap(
      getExecutable.getConfiguration.getNamePool,
      arguments,
      pathMap,
      pathMapNodeSet
    )

    null
  }
}

object ErrorAlertSupport {

  def extractAlerts(alert: String): List[String] =
    alert.trimAllToOpt match {
      case Some(trimmed) if trimmed.startsWith("<ul>") && trimmed.endsWith("</ul>") =>
        val doc = Jsoup.parseBodyFragment(trimmed)
        val lis = doc.select("body > ul > li")
        if (! lis.isEmpty) {
          val extracted = lis.asScala.flatMap(_.text().trimAllToOpt).toList
          if (extracted.nonEmpty) extracted else List(alert)
        } else
          List(alert)
      case _ =>
        List(alert)
    }
}

class FRErrors extends FunctionSupport with RuntimeDependentFunction {
  override def iterate(context: XPathContext): SequenceIterator = {

    implicit val xfc: XFormsFunction.Context = XFormsFunction.context

    ErrorSummary.allErrors(onlyErrors = false).flatMap { errorNode =>
      val id          = errorNode.attValue("id")
      val effectiveId = if (XFormsId.isAbsoluteId(id)) XFormsId.absoluteIdToEffectiveId(id) else id
      val controlOpt  = xfc.containingDocument.findControlByEffectiveId(effectiveId)
      val controlName =
        ErrorSummary.controlNameForControlIdOpt(id, xfc.containingDocument)
          .getOrElse(throw new IllegalStateException(s"Could not find control name for effective id: `$effectiveId`"))
      val dataEnteredOpt =
        controlOpt
          .flatMap {
            case vc: XFormsValueControl => vc.valueOpt(EventCollector.Throw)
            case _                      => None
          }

      val rawAlert = errorNode.attValue("alert")
      val alerts   = ErrorAlertSupport.extractAlerts(rawAlert)

      alerts.map { alert =>
        elementInfo(
          "error",
          List(
            attributeInfo("id",      id),
            attributeInfo("name",    controlName),
            attributeInfo("label",   errorNode.attValue("label")),
            attributeInfo("alert",   alert),
            attributeInfo("level",   errorNode.attValue("level")),
            attributeInfo("section", errorNode.attValue("section-name")),
            attributeInfo("value",   dataEnteredOpt.getOrElse(""))
          )
        )
      }
    }
  }
}

class FRValidationErrorsToCSV extends FunctionSupport with RuntimeDependentFunction {
  override def evaluateItem(context: XPathContext): StringValue = {
    implicit val xpc: XPathContext = context
    implicit val xfc: XFormsFunction.Context = XFormsFunction.context

    val invalidRowsNode = itemArgument(0).asInstanceOf[NodeInfo]
    val fileFormat      = stringArgumentOpt(1).getOrElse("excel-headings")
    val isHeadings      = fileFormat == "excel-headings"

    def r(key: String, default: String): String =
      XXFormsLangSupport.r(key, Some("|fr-fr-resources|"), None, xfc.containingDocument.rFallbackLang).getOrElse(default)

    val rowHeader         = r("import.validation-details.row", "Row")
    val labelHeader       = r("import.validation-details.label", "Label")
    val nameHeader        = r("import.validation-details.name", "Name")
    val typeHeader        = r("import.validation-details.validation-type", "Validation Type")
    val reasonHeader      = r("import.validation-details.reason", "Reason")
    val dataEnteredHeader = r("import.validation-details.data-entered", "Data Entered")

    val headers =
      if (isHeadings)
        List(rowHeader, labelHeader, nameHeader, typeHeader, reasonHeader, dataEnteredHeader)
      else
        List(labelHeader, nameHeader, typeHeader, reasonHeader, dataEnteredHeader)

    def levelToString(level: String): String = level match {
      case "error"   => r("import.validation-details.error", "Error")
      case "warning" => r("import.validation-details.warning", "Warning")
      case "info"    => r("import.validation-details.info", "Info")
      case other     => other.capitalize
    }

    val rowNodes =
      if (invalidRowsNode.localname == "invalid-rows")
        (invalidRowsNode / "row").toList
      else if (invalidRowsNode.localname == "stats")
        (invalidRowsNode / "invalid-rows" / "row").toList
      else if (invalidRowsNode.isDocument)
        invalidRowsNode.rootElement.descendant("row").toList
      else
        (invalidRowsNode / "row").toList

    val rows: List[List[String]] =
      rowNodes.flatMap { rowNode =>
        val excelRow = rowNode.attValueOpt("excel-row").orElse(rowNode.attValueOpt("index")).getOrElse("")
        (rowNode / "error").toList.flatMap { errorNode =>
          val label       = errorNode.attValueOpt("label").getOrElse("")
          val name        = errorNode.attValueOpt("name").getOrElse("")
          val level       = levelToString(errorNode.attValueOpt("level").getOrElse("error"))
          val dataEntered = errorNode.attValueOpt("value").getOrElse("")
          val rawAlert    = errorNode.attValueOpt("alert").getOrElse("")
          val alerts      = ErrorAlertSupport.extractAlerts(rawAlert)

          alerts.map { reason =>
            if (isHeadings)
              List(excelRow, label, name, level, reason, dataEntered)
            else
              List(label, name, level, reason, dataEntered)
          }
        }
      }

    def escapeCsvField(field: String): String =
      if (field.contains(',') || field.contains('"') || field.contains('\n') || field.contains('\r'))
        "\"" + field.replace("\"", "\"\"") + "\""
      else
        field

    val allLines = headers :: rows
    val csvContent = "\uFEFF" + allLines.map(line => line.map(escapeCsvField).mkString(",")).mkString("\r\n")
    val base64 = java.util.Base64.getEncoder.encodeToString(csvContent.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    new StringValue(s"data:text/csv;charset=utf-8;base64,$base64")
  }
}

class FRDateRangeStart extends FunctionSupport with DefaultFunctionSupport {
  override def evaluateItem(xpathContext: XPathContext): DateValue = {
    implicit val xpc: XPathContext = xpathContext
    stringArgumentOpt(0)
      .flatMap(DateRangeSupport.startIsoDateOpt)
      .map(iso => new DateValue(iso.toIsoString))
      .orNull
  }
}

class FRDateRangeEnd extends FunctionSupport with DefaultFunctionSupport {
  override def evaluateItem(xpathContext: XPathContext): DateValue = {
    implicit val xpc: XPathContext = xpathContext
    stringArgumentOpt(0)
      .flatMap(DateRangeSupport.endIsoDateOpt)
      .map(iso => new DateValue(iso.toIsoString))
      .orNull
  }
}

class FRDateRangeDays extends FunctionSupport with DefaultFunctionSupport {
  override def evaluateItem(xpathContext: XPathContext): Int64Value = {
    implicit val xpc: XPathContext = xpathContext
    stringArgumentOpt(0)
      .flatMap(DateRangeSupport.daysBetweenOpt)
      .map(new Int64Value(_))
      .orNull
  }
}

class FRPartialDateEarliest extends FunctionSupport with DefaultFunctionSupport {
  override def evaluateItem(xpathContext: XPathContext): DateValue = {
    implicit val xpc: XPathContext = xpathContext
    stringArgumentOpt(0)
      .flatMap(PartialDateSupport.earliestIsoDateOpt)
      .map(iso => new DateValue(iso.toIsoString))
      .orNull
  }
}

class FRPartialDateLatest extends FunctionSupport with DefaultFunctionSupport {
  override def evaluateItem(xpathContext: XPathContext): DateValue = {
    implicit val xpc: XPathContext = xpathContext
    stringArgumentOpt(0)
      .flatMap(PartialDateSupport.latestIsoDateOpt)
      .map(iso => new DateValue(iso.toIsoString))
      .orNull
  }
}

class FRPartialDateYear extends FunctionSupport with DefaultFunctionSupport {
  override def evaluateItem(xpathContext: XPathContext): Int64Value = {
    implicit val xpc: XPathContext = xpathContext
    stringArgumentOpt(0)
      .flatMap(PartialDateSupport.exactYearOpt)
      .map(y => new Int64Value(y.toLong))
      .orNull
  }
}

class FRQuantityConvert extends FunctionSupport with DefaultFunctionSupport {
  override def evaluateItem(xpathContext: XPathContext): DecimalValue = {
    implicit val xpc: XPathContext = xpathContext
    val targetUnit = stringArgument(1)
    (for {
      item     <- itemArgumentOpt(0)
      node     <- item match { case n: NodeInfo => Some(n); case _ => None }
      raw      <- node.getStringValue.trimAllToOpt
      fromUnit <- node.attValueOpt("unit").flatMap(_.trimAllToOpt)
      bd       <- scala.util.Try(BigDecimal(raw)).toOption
      conv     <- QuantitySupport.convert(bd, fromUnit, targetUnit)
    } yield
      new DecimalValue(conv.bigDecimal)).orNull
  }
}

class FRQuantityUnit extends FunctionSupport with DefaultFunctionSupport {
  override def evaluateItem(xpathContext: XPathContext): StringValue = {
    implicit val xpc: XPathContext = xpathContext
    (for {
      item <- itemArgumentOpt(0)
      node <- item match { case n: NodeInfo => Some(n); case _ => None }
      unit <- node.attValueOpt("unit").flatMap(_.trimAllToOpt)
    } yield
      StringValue.makeStringValue(unit)).orNull
  }
}

object ImportFunctionSupport {

  def containingDocumentOpt: Option[XFormsContainingDocument] =
    Option(XFormsFunction.context).map(_.containingDocument).orElse(XFormsAPI.inScopeContainingDocumentOpt)

  def formInstanceRootOpt: Option[NodeInfo] =
    containingDocumentOpt
      .flatMap(xfcd => XFormsAPI.topLevelInstance(Names.FormModel, Names.FormInstance)(xfcd))
      .map(_.rootElement)

  private def intElemOpt(parentOpt: Option[NodeInfo], elemName: String): Option[Int] =
    parentOpt
      .flatMap(p => (p / elemName).headOption)
      .flatMap(_.stringValue.trimAllToOpt)
      .flatMap(_.toIntOption)

  def formVersionOpt: Option[Int] =
    intElemOpt(formInstanceRootOpt.flatMap(r => (r / "version").headOption), "selected-version")

  def filenameOpt: Option[String] =
    formInstanceRootOpt
      .flatMap(r => (r / "upload" / "file").headOption)
      .flatMap(_.attValueOpt("filename"))
      .flatMap(_.trimAllToOpt)

  def fileFormatOpt: Option[String] =
    formInstanceRootOpt
      .flatMap(r => (r / "upload" / "file-format").headOption)
      .flatMap(_.stringValue.trimAllToOpt)

  def totalCountOpt: Option[Int] = {
    val rootOpt = formInstanceRootOpt
    intElemOpt(rootOpt.flatMap(r => (r / "import"   / "stats").headOption), "total")
      .orElse(intElemOpt(rootOpt.flatMap(r => (r / "validate" / "stats").headOption), "total"))
  }

  def importedCountOpt: Option[Int] =
    intElemOpt(formInstanceRootOpt.flatMap(r => (r / "import" / "stats").headOption), "succeeded")

  def skippedCountOpt: Option[Int] = {
    val statsOpt = formInstanceRootOpt.flatMap(r => (r / "import" / "stats").headOption)
    for {
      processed <- intElemOpt(statsOpt, "processed")
      succeeded <- intElemOpt(statsOpt, "succeeded")
    } yield processed - succeeded
  }

  def validCountOpt: Option[Int] =
    intElemOpt(formInstanceRootOpt.flatMap(r => (r / "validate" / "stats").headOption), "succeeded")

  def invalidCountOpt: Option[Int] = {
    val statsOpt = formInstanceRootOpt.flatMap(r => (r / "validate" / "stats").headOption)
    for {
      processed <- intElemOpt(statsOpt, "processed")
      succeeded <- intElemOpt(statsOpt, "succeeded")
    } yield processed - succeeded
  }

  private def splitFragment(url: String): (String, Option[String]) = {
    val hashIndex = url.indexOf('#')
    if (hashIndex == -1)
      (url, None)
    else
      (url.substring(0, hashIndex), Some(url.substring(hashIndex + 1)))
  }

  private def forwardedRequestParams(
    xfcd       : XFormsContainingDocument,
    propertySet: PropertySet
  )(implicit
    p          : FormRunnerParams
  ): List[(String, String)] = {
    val paramNames =
      frc.formRunnerRawProperty("oxf.fr.import.forward-parameters", p.appForm, propertySet = propertySet)
        .map(_.stringValue)
        .toList
        .flatMap(_.splitTo[List]())
    val reqParams = xfcd.getRequestParameters
    for {
      name   <- paramNames
      values <- reqParams.get(name).toList
      value  <- values
    } yield name -> value
  }

  def resolveImportUri(
    propertyName: String,
    extraParams : => List[(String, String)],
    propertySet : PropertySet = CoreCrossPlatformSupport.properties
  ): Option[String] =
    containingDocumentOpt.flatMap { xfcd =>
      XFormsAPI.withContainingDocument(xfcd) {
        FormRunnerParamsOpt().flatMap { implicit p =>
          frc.formRunnerRawProperty(propertyName, p.appForm, propertySet = propertySet)
            .map(_.stringValue)
            .map(SimpleProcess.evaluateValueTemplate)
            .flatMap(_.trimAllToOpt)
            .map { evaluatedUri =>
              val (withoutFragment, fragmentOpt) = splitFragment(evaluatedUri)
              val (_, existingParams)            = PathUtils.splitQueryDecodeParams(withoutFragment)
              val existingNames                  = existingParams.map(_._1).toSet
              val extraParamsList                = extraParams.filterNot { case (name, _) => existingNames.contains(name) }
              val blockedNames                   = existingNames ++ extraParamsList.map(_._1)
              val forwardedList                  = forwardedRequestParams(xfcd, propertySet).filterNot { case (name, _) => blockedNames.contains(name) }
              val recombined                     = PathUtils.recombineQuery(withoutFragment, extraParamsList ::: forwardedList)
              fragmentOpt.fold(recombined)(frag => s"$recombined#$frag")
            }
        }
      }
    }
}

class FRImportFormVersion extends FunctionSupport with RuntimeDependentFunction {
  override def evaluateItem(context: XPathContext): Int64Value =
    ImportFunctionSupport.formVersionOpt.map(new Int64Value(_)).orNull
}

class FRImportFilename extends FunctionSupport with RuntimeDependentFunction {
  override def evaluateItem(context: XPathContext): StringValue =
    ImportFunctionSupport.filenameOpt
}

class FRImportFileFormat extends FunctionSupport with RuntimeDependentFunction {
  override def evaluateItem(context: XPathContext): StringValue =
    ImportFunctionSupport.fileFormatOpt
}

class FRImportTotalCount extends FunctionSupport with RuntimeDependentFunction {
  override def evaluateItem(context: XPathContext): Int64Value =
    ImportFunctionSupport.totalCountOpt.map(new Int64Value(_)).orNull
}

class FRImportImportedCount extends FunctionSupport with RuntimeDependentFunction {
  override def evaluateItem(context: XPathContext): Int64Value =
    ImportFunctionSupport.importedCountOpt.map(new Int64Value(_)).orNull
}

class FRImportSkippedCount extends FunctionSupport with RuntimeDependentFunction {
  override def evaluateItem(context: XPathContext): Int64Value =
    ImportFunctionSupport.skippedCountOpt.map(new Int64Value(_)).orNull
}

class FRImportValidCount extends FunctionSupport with RuntimeDependentFunction {
  override def evaluateItem(context: XPathContext): Int64Value =
    ImportFunctionSupport.validCountOpt.map(new Int64Value(_)).orNull
}

class FRImportInvalidCount extends FunctionSupport with RuntimeDependentFunction {
  override def evaluateItem(context: XPathContext): Int64Value =
    ImportFunctionSupport.invalidCountOpt.map(new Int64Value(_)).orNull
}

class FRImportCancelUri extends FunctionSupport with RuntimeDependentFunction {
  override def evaluateItem(context: XPathContext): StringValue =
    ImportFunctionSupport.resolveImportUri(
      propertyName = "oxf.fr.import.cancel.uri",
      extraParams  = Nil
    )
}

class FRImportCompleteUri extends FunctionSupport with RuntimeDependentFunction {
  override def evaluateItem(context: XPathContext): StringValue =
    ImportFunctionSupport.resolveImportUri(
      propertyName = "oxf.fr.import.complete.uri",
      extraParams  = List(
        "total"    -> ImportFunctionSupport.totalCountOpt,
        "imported" -> ImportFunctionSupport.importedCountOpt,
        "skipped"  -> ImportFunctionSupport.skippedCountOpt
      ).collect { case (k, Some(v)) => k -> v.toString }
    )
}