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
package org.orbeon.oxf.fr.process

import org.orbeon.oxf.fr.{AllowedProcesses, AppForm, FormRunnerSecretAccess}
import org.orbeon.oxf.fr.process.ProcessEditorParams.*
import org.orbeon.oxf.fr.process.ProcessParser.*
import org.orbeon.oxf.util.MarkupUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.XPath
import org.orbeon.oxf.xml.TransformerUtils
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.XFormsCrossPlatformSupport

import scala.util.{Failure, Success, Try}


object ProcessEditorUI {

  val CustomParamSentinel = "__custom__"

  val ProcessNamespaceMapping: Map[String, String] =
    (ProcessInterpreter.StandardNamespaceMapping.mapping - "xml") +
      ("frf" -> "java:org.orbeon.oxf.fr.FormRunner")

  private val ProcessNamespaceDeclsXml: String =
    ProcessNamespaceMapping
      .toList
      .sortBy(_._1)
      .map { case (prefix, uri) => s"""xmlns:$prefix="${uri.escapeXmlForAttribute}"""" }
      .mkString(" ")

  def xmlStringToMutableNodeInfoRootElem(xml: String): NodeInfo = {
    val doc = XFormsCrossPlatformSupport.stringToTinyTree(XPath.GlobalConfiguration, xml, handleXInclude = false, handleLexical = false)
    TransformerUtils.extractAsMutableDocument(doc).rootElement
  }

  /*@XPathFunction*/
  def availableActionsXml(): NodeInfo = {
    val itemsXml = ActionDefinitions.map { a =>
      val paramsXml = a.params.map { p =>
        val choicesXml = p.kind.choices.map { c =>
          s"""<item label="${c.escapeXmlForAttribute}" value="${c.escapeXmlForAttribute}"/>"""
        }.mkString
        s"""<param
           | name="${p.name.escapeXmlForAttribute}"
           | tier="${p.tier.entryName}"
           | value-mode="${p.valueMode.entryName}"
           | kind="${p.kind.entryName}"
           | has-widget="${p.kind.hasConstrainedWidget}"
           | initial="${p.initialValue.escapeXmlForAttribute}"
           | default="${p.initialValue.escapeXmlForAttribute}"
           | allow-blank="${p.allowBlank}"
           | deprecated="${p.deprecated}"
           | placeholder="${p.placeholder.escapeXmlForAttribute}"
           | placeholder-key="${p.placeholderKey.escapeXmlForAttribute}">$choicesXml</param>""".stripMargin.replace('\n', ' ')
      }.mkString
      s"""<action
         | name="${a.name.escapeXmlForAttribute}"
         | label="${a.label.escapeXmlForAttribute}"
         | category="${a.category.entryName}"
         | keywords="${a.keywords.escapeXmlForAttribute}"
         | allows-custom-params="${a.allowsCustomParams}"
         | deprecated="${a.deprecated}">$paramsXml</action>""".stripMargin.replace('\n', ' ')
    }.mkString
    val subProcessesXml = BuiltinSubProcesses.map { sp =>
      s"""<sub-process name="${sp.name.escapeXmlForAttribute}" deprecated="${sp.deprecated}"/>"""
    }.mkString
    xmlStringToMutableNodeInfoRootElem(s"""<actions>$itemsXml$subProcessesXml</actions>""")
  }

  /*@XPathFunction*/
  def actionParamsXml(actionName: String): NodeInfo = {
    val paramsXml = actionParamsXmlString(actionName)
    xmlStringToMutableNodeInfoRootElem(s"""<params>$paramsXml</params>""")
  }

  private val EmptyHeaderRowXml: String =
    """<header name="" type="text" value="" formula="" secret-name="" secret-format="raw"/>"""

  private def structuredHeaderToXml(h: StructuredProcessHeader): String = h match {
    case StructuredProcessHeader.TextHeader(n, v) =>
      s"""<header name="${n.escapeXmlForAttribute}" type="text" value="${v.escapeXmlForAttribute}" formula="" secret-name="" secret-format="raw"/>"""
    case StructuredProcessHeader.FormulaHeader(n, f) =>
      s"""<header name="${n.escapeXmlForAttribute}" type="formula" value="" formula="${f.escapeXmlForAttribute}" secret-name="" secret-format="raw"/>"""
    case StructuredProcessHeader.SecretHeader(n, sn, fmt) =>
      s"""<header name="${n.escapeXmlForAttribute}" type="secret" value="" formula="" secret-name="${sn.escapeXmlForAttribute}" secret-format="${fmt.entryName.escapeXmlForAttribute}"/>"""
  }

  private def serializeHeaderElem(headerElem: NodeInfo): Option[String] = {
    val hName = headerElem.attValueOpt("name").map(_.trim).getOrElse("")
    if (hName.isEmpty) {
      None
    } else {
      val hType = headerElem.attValueOpt("type").map(_.trim).filter(_.nonEmpty).getOrElse("text")
      val hVal =
        hType match {
          case "formula" =>
            headerElem.attValueOpt("formula").map(_.trim).filter(_.nonEmpty).map(f => s"{$f}").getOrElse("")
          case "secret" =>
            val sName = headerElem.attValueOpt("secret-name").map(_.trim).getOrElse("")
            val sFmt  = FormRunnerSecretAccess.SecretHeaderFormat.fromString(headerElem.attValueOpt("secret-format").getOrElse("raw"))
            FormRunnerSecretAccess.formatSecretHeaderAvtExpression(sName, sFmt)
          case _ =>
            escapePlainAvtText(headerElem.attValueOpt("value").getOrElse(""))
        }
      Some(if (hVal.nonEmpty) s"$hName: $hVal" else s"$hName:")
    }
  }

  private def repeatAtItemToXml(repeatName: String, token: StructuredRepeatAtToken): String =
    s"""<at-item repeat="${repeatName.escapeXmlForAttribute}" type="${token.atType.escapeXmlForAttribute}" index="${token.index.escapeXmlForAttribute}"/>"""

  private def serializeRepeatAtItem(atItemElem: NodeInfo): String =
    atItemElem.attValueOpt("type").map(_.trim).getOrElse("end") match {
      case "index" => atItemElem.attValueOpt("index").map(_.trim).getOrElse("")
      case other   => other
    }

  private def repeatAtItemsXmlString(
    controlName    : String,
    rawAtValue     : String,
    formContextOpt : Option[NodeInfo]
  ): String = {
    import StructuredRepeatAtToken.*

    val trimmedControlName = Option(controlName).flatMap(_.trimAllToOpt).filterNot(containsAvtBraces)
    val controlItemOpt =
      for {
        fc    <- formContextOpt
        cName <- trimmedControlName
        item  <- (fc / "controls" / "item").find(_.attValueOpt("value").contains(cName))
      } yield item

    val targetRepeats: List[String] =
      controlItemOpt
        .flatMap(_.attValueOpt("ancestor-repeats"))
        .map(_.splitTo[List]())
        .getOrElse(Nil)

    val tokens: List[StructuredRepeatAtToken] =
      parseStructuredRepeatAt(rawAtValue).getOrElse(List(End))

    if (targetRepeats.nonEmpty) {
      val depth = targetRepeats.size
      val alignedTokens =
        if (tokens.size == depth)
          tokens
        else if (tokens.size < depth)
          if (tokens == List(All))
            List.fill(depth)(All)
          else
            List.fill(depth - tokens.size)(End) ::: tokens
        else
          tokens.takeRight(depth)
      targetRepeats.zip(alignedTokens).map { case (rep, tok) => repeatAtItemToXml(rep, tok) }.mkString
    } else if (controlItemOpt.isDefined) {
      // Control is known in form context to have no enclosing repeats: keep a single slot
      repeatAtItemToXml("", tokens.last)
    } else {
      // No form context or dynamic control name: preserve all tokens losslessly
      tokens.map(tok => repeatAtItemToXml("", tok)).mkString
    }
  }

  private def paramElementXml(
    paramName      : String,
    rawValue       : String,
    kindOpt        : Option[ParamControlKind],
    avtMode        : Boolean,
    isCustom       : Boolean,
    unnamed        : Boolean          = false,
    controlNameOpt : Option[String]   = None,
    formContextOpt : Option[NodeInfo] = None
  ): String = {
    val unnamedAttr = if (unnamed) """ unnamed="true"""" else ""
    if (kindOpt.contains(ParamControlKind.HttpHeaders)) {
      val normalized = normalizeHeadersLineBreaks(rawValue)
      if (! avtMode) {
        val childrenXml =
          parseStructuredHeaders(normalized)
            .filter(_.nonEmpty)
            .map(_.map(structuredHeaderToXml).mkString)
            .getOrElse(EmptyHeaderRowXml)
        s"""<param name="${paramName.escapeXmlForAttribute}" avt-mode="false" custom="$isCustom"$unnamedAttr>$childrenXml</param>"""
      } else {
        s"""<param name="${paramName.escapeXmlForAttribute}" avt-mode="true" custom="$isCustom"$unnamedAttr>${normalized.escapeXmlMinimal}</param>"""
      }
    } else if (! avtMode && kindOpt.contains(ParamControlKind.RepeatAtInput)) {
      val childrenXml = repeatAtItemsXmlString(controlNameOpt.getOrElse(""), rawValue, formContextOpt)
      s"""<param name="${paramName.escapeXmlForAttribute}" avt-mode="false" custom="$isCustom"$unnamedAttr>$childrenXml</param>"""
    } else if (! avtMode && kindOpt.contains(ParamControlKind.DurationInput)) {
      val (amount, unit) = splitDurationLiteral(rawValue).getOrElse((rawValue, "ms"))
      s"""<param name="${paramName.escapeXmlForAttribute}" avt-mode="false" custom="$isCustom"$unnamedAttr unit="${unit.escapeXmlForAttribute}">${amount.escapeXmlMinimal}</param>"""
    } else {
      s"""<param name="${paramName.escapeXmlForAttribute}" avt-mode="$avtMode" custom="$isCustom"$unnamedAttr>${rawValue.escapeXmlMinimal}</param>"""
    }
  }

  private def effectiveParamValue(paramElem: NodeInfo): String = {
    val avtMode     = paramElem.attValueOpt("avt-mode").contains("true")
    val headerElems = (paramElem / "header").toList
    val atItemElems = (paramElem / "at-item").toList
    if (! avtMode && headerElems.nonEmpty) {
      headerElems.flatMap(serializeHeaderElem).mkString("\n")
    } else if (! avtMode && atItemElems.nonEmpty) {
      atItemElems.map(serializeRepeatAtItem).mkString(" ")
    } else {
      val rawText = paramElem.stringValue
      val unitOpt = paramElem.attValueOpt("unit").flatMap(_.trimAllToOpt)
      if (! avtMode && rawText.nonAllBlank && unitOpt.isDefined)
        s"${rawText.trim}${unitOpt.get}"
      else
        rawText
    }
  }

  private def actionParamsXmlString(actionName: String): String =
    ActionDefsByName.get(actionName) match {
      case Some(actionDef) =>
        actionDef.params.filter(_.shownByDefault).map { p =>
          paramElementXml(p.name, p.initialValue, Some(p.kind), avtMode = false, isCustom = false)
        }.mkString
      case None =>
        ""
    }

  /*@XPathFunction*/
  def singleParamTemplateXml(actionName: String, paramName: String): NodeInfo =
    singleParamTemplateXml(actionName, paramName, "", null)

  /*@XPathFunction*/
  def singleParamTemplateXml(
    actionName      : String,
    paramName       : String,
    controlName     : String,
    formContextElem : NodeInfo
  ): NodeInfo =
    if (paramName == CustomParamSentinel) {
      xmlStringToMutableNodeInfoRootElem("""<param name="" avt-mode="false" custom="true"/>""")
    } else {
      val paramDefOpt = ActionDefsByName.get(actionName).flatMap(_.paramsByName.get(paramName))
      val initialVal  = paramDefOpt.map(_.initialValue).getOrElse("")
      xmlStringToMutableNodeInfoRootElem(
        paramElementXml(
          paramName      = paramName,
          rawValue       = initialVal,
          kindOpt        = paramDefOpt.map(_.kind),
          avtMode        = false,
          isCustom       = false,
          controlNameOpt = Option(controlName).flatMap(_.trimAllToOpt),
          formContextOpt = Option(formContextElem)
        )
      )
    }

  /*@XPathFunction*/
  def repeatAtItemsXml(
    controlName     : String,
    rawAtValue      : String,
    formContextElem : NodeInfo
  ): NodeInfo =
    xmlStringToMutableNodeInfoRootElem(
      s"<at-items>${repeatAtItemsXmlString(controlName, rawAtValue, Option(formContextElem))}</at-items>"
    )

  /*@XPathFunction*/
  def serializeRepeatAtParam(paramElem: NodeInfo): String =
    effectiveParamValue(paramElem)

  /*@XPathFunction*/
  def defaultValueWhenLeavingAvtMode(actionName: String, paramName: String, currentValue: String): String =
    ActionDefsByName.get(actionName).flatMap(_.paramsByName.get(paramName)) match {
      case Some(paramDef) =>
        if (shouldStartInAvtMode(actionName, paramName, currentValue))
          paramDef.initialValue
        else
          currentValue
      case None =>
        currentValue
    }

  /*@XPathFunction*/
  def durationAmountWhenLeavingAvtMode(currentValue: String): String =
    splitDurationLiteral(currentValue).map(_._1).getOrElse("1000")

  /*@XPathFunction*/
  def durationUnitWhenLeavingAvtMode(currentValue: String): String =
    splitDurationLiteral(currentValue).map(_._2).getOrElse("ms")

  /*@XPathFunction*/
  def emptyHeaderTemplateXml(): NodeInfo =
    xmlStringToMutableNodeInfoRootElem(EmptyHeaderRowXml)

  /*@XPathFunction*/
  def serializeHeadersParam(paramElem: NodeInfo): String =
    effectiveParamValue(paramElem)

  /*@XPathFunction*/
  def parseHeadersParamToXml(rawHeaders: String): NodeInfo = {
    val childrenXml =
      parseStructuredHeaders(rawHeaders)
        .filter(_.nonEmpty)
        .map(_.map(structuredHeaderToXml).mkString)
        .getOrElse(EmptyHeaderRowXml)
    xmlStringToMutableNodeInfoRootElem(s"<headers>$childrenXml</headers>")
  }

  /*@XPathFunction*/
  def isValidHttpHeaderName(name: String): Boolean =
    ProcessEditorParams.isValidHttpHeaderName(name)

  /*@XPathFunction*/
  def isValidSecretName(name: String): Boolean =
    FormRunnerSecretAccess.isValidSecretName(name)

  /*@XPathFunction*/
  def isSecretHeaderExpression(expr: String): Boolean =
    FormRunnerSecretAccess.parseSecretHeaderExpression(expr).isDefined

  /*@XPathFunction*/
  def parseSecretHeaderName(expr: String): String =
    FormRunnerSecretAccess.parseSecretHeaderExpression(expr).map(_._1).getOrElse("")

  /*@XPathFunction*/
  def parseSecretHeaderFormat(expr: String): String =
    FormRunnerSecretAccess.parseSecretHeaderExpression(expr).map(_._2.entryName).getOrElse("raw")

  /*@XPathFunction*/
  def formatSecretHeaderExpression(secretName: String, format: String): String =
    FormRunnerSecretAccess.formatSecretHeaderExpression(
      secretName,
      FormRunnerSecretAccess.SecretHeaderFormat.fromString(format)
    )

  /*@XPathFunction*/
  def configurationFormContextXml(
    configRoot         : NodeInfo,
    selectedScopeId    : String,
    customProcessNames : String
  ): NodeInfo = {
    val activeOverrideOpt =
      Option(configRoot)
        .toList
        .flatMap(r => (r / "app-form-overrides" / "override").toList)
        .find(_.attValueOpt("id").contains(Option(selectedScopeId).getOrElse("")))

    val (effApp, effForm, scopeChain) =
      activeOverrideOpt match {
        case Some(ov) =>
          val app  = ov.attValueOpt("app").flatMap(_.trimAllToOpt).getOrElse("*")
          val form = ov.attValueOpt("form").flatMap(_.trimAllToOpt).getOrElse("*")
          val parentAppOverrides =
            if (app != "*" && form != "*")
              (configRoot / "app-form-overrides" / "override")
                .filter { p =>
                  ! (p isSameNodeInfo ov) &&
                  p.attValueOpt("app").contains(app) &&
                  p.attValueOpt("form").contains("*") &&
                  p.attValueOpt("profiles").forall(_.trimAllToOpt.isEmpty)
                }
                .toList
            else
              Nil
          (app, form, ov :: (parentAppOverrides :+ configRoot))

        case None =>
          ("*", "*", Option(configRoot).toList)
      }

    var seenSecretNames = Set.empty[String]
    var uiAllowed       = Set.empty[String]
    var uiBlocked       = Set.empty[String]

    scopeChain.foreach { scopeElem =>
      (scopeElem / "secrets" / "secret").foreach { secElem =>
        val sName = secElem.attValueOpt("name").map(_.trim).getOrElse("")
        if (FormRunnerSecretAccess.isValidSecretName(sName) && ! seenSecretNames(sName)) {
          seenSecretNames += sName
          val access = secElem.attValueOpt("access").map(_.trim).getOrElse("none")
          if (access == "service" || access == "xpath")
            uiAllowed += sName
          else
            uiBlocked += sName
        }
      }
    }

    val persistedSecrets =
      FormRunnerSecretAccess
        .availableSecretNamesForAppForm(AppForm(effApp, effForm))
        .filterNot(uiBlocked)

    val allSecretsXml =
      (uiAllowed ++ persistedSecrets)
        .toList
        .sorted
        .map(n => s"""<item label="${n.escapeXmlForAttribute}" value="${n.escapeXmlForAttribute}"/>""")
        .mkString

    val processesXml =
      Option(customProcessNames)
        .getOrElse("")
        .splitTo[List]()
        .distinct
        .map(n => s"""<item value="${n.escapeXmlForAttribute}"/>""")
        .mkString

    xmlStringToMutableNodeInfoRootElem(
      s"""<form-context>
         |  <processes>$processesXml</processes>
         |  <secrets>$allSecretsXml</secrets>
         |</form-context>""".stripMargin
    )
  }

  /*@XPathFunction*/
  def newActionTemplateXml(name: String, combinator: String): NodeInfo = {
    val paramsXml = actionParamsXmlString(name)
    xmlStringToMutableNodeInfoRootElem(
      s"""<step
         |    type="action"
         |    combinator="${combinator.trimAllToOpt.getOrElse("then").escapeXmlForAttribute}"
         |    name="${name.escapeXmlForAttribute}"
         |    _add-param="">$paramsXml</step>""".stripMargin
    )
  }

  /*@XPathFunction*/
  def newGroupTemplateXml(combinator: String): NodeInfo =
    xmlStringToMutableNodeInfoRootElem(
      s"""<step
         |    type="group"
         |    combinator="${combinator.trimAllToOpt.getOrElse("then").escapeXmlForAttribute}"/>""".stripMargin
    )

  /*@XPathFunction*/
  def newConditionTemplateXml(combinator: String): NodeInfo =
    xmlStringToMutableNodeInfoRootElem(
      s"""<step
         |    type="condition"
         |    combinator="${combinator.trimAllToOpt.getOrElse("then").escapeXmlForAttribute}"
         |    condition="true()">
         |    <then/>
         |</step>""".stripMargin
    )

  /*@XPathFunction*/
  def newElseTemplateXml(): NodeInfo =
    xmlStringToMutableNodeInfoRootElem(
      s"""<else>
         |    <step type="action" combinator="then" name="" _add-param=""/>
         |</else>""".stripMargin
    )

  private def formProcessContextFromXml(
    rootProcessesOpt : Option[NodeInfo],
    formContextOpt   : Option[NodeInfo]
  ): FormProcessContext = {
    val localProcessNames =
      rootProcessesOpt.toList
        .flatMap(r => (r / "process").toList)
        .flatMap(_.attValueOpt("name"))
        .flatMap(_.trimAllToOpt)
        .toSet

    val extraProcessNames =
      formContextOpt.toList
        .flatMap(fc => (fc / "processes" / "item").toList)
        .map(_.attValue("value"))
        .filter(_.nonEmpty)
        .toSet

    val formProcessNames = localProcessNames ++ extraProcessNames

    formContextOpt match {
      case Some(fc) if (fc / *).nonEmpty || fc.attValueOpt("has-doc-context").contains("true") =>
        val controlItems = (fc / "controls" / "item").map(_.attValue("value")).filter(_.nonEmpty).toSet
        val sectionItems = (fc / "sections" / "item").map(_.attValue("value")).filter(_.nonEmpty).toSet
        val emailItems   = (fc / "email-templates" / "item").map(_.attValue("value")).filter(_.nonEmpty).toSet
        val pdfItems     = (fc / "pdf-templates" / "item").map(_.attValue("value")).filter(_.nonEmpty).toSet
        val modeItems    = (fc / "custom-modes" / "item").map(_.attValue("value")).filter(_.nonEmpty).toSet

        // Only enforce control/section set membership when `formContextXml` ran in a Form Builder doc context.
        val hasDocCtx =
          controlItems.nonEmpty || sectionItems.nonEmpty || fc.attValueOpt("has-doc-context").contains("true")

        val allowedProcessesOpt =
          (fc / "allowed-processes").headOption.map { elem =>
            AllowedProcesses.parse(elem.attValueOpt("spec").getOrElse(""))
          }

        FormProcessContext(
          controlNames        = if (hasDocCtx) Some(controlItems) else None,
          sectionNames        = if (hasDocCtx) Some(sectionItems) else None,
          emailTemplates      = emailItems,
          pdfTemplates        = pdfItems,
          customModes         = modeItems,
          formProcessNames    = formProcessNames,
          allowedProcessesOpt = allowedProcessesOpt
        )

      case _ =>
        FormProcessContext(formProcessNames = formProcessNames)
    }
  }

  /*@XPathFunction*/
  def paramValueMode(paramElem: NodeInfo): String = {
    val actionName = paramElem.parentOption.flatMap(_.attValueOpt("name")).getOrElse("")
    val paramName  = paramElem.attValueOpt("name").getOrElse("")
    ActionDefsByName.get(actionName) match {
      case Some(actionDef) =>
        actionDef.paramsByName.get(paramName) match {
          case Some(paramDef) => paramDef.valueMode.entryName
          case None           => if (actionDef.allowsCustomParams) ValueMode.Avt.entryName else ValueMode.Literal.entryName
        }
      case None =>
        ValueMode.Literal.entryName
    }
  }

  /*@XPathFunction*/
  def isCustomParamNameValid(paramElem: NodeInfo): Boolean = {
    val stepOpt   = paramElem.parentOption
    val actionOpt = stepOpt.flatMap(_.attValueOpt("name")).flatMap(ActionDefsByName.get)
    val paramName = paramElem.attValueOpt("name").flatMap(_.trimAllToOpt).getOrElse("")

    if (! isValidParamIdentifier(paramName)) {
      false
    } else {
      val collidesWithKnown =
        actionOpt.exists(_.paramsByName.contains(paramName))
      val duplicateCount =
        stepOpt.toList
          .flatMap(s => (s child "param").toList)
          .count(p => p.attValueOpt("name").flatMap(_.trimAllToOpt).contains(paramName))
      duplicateCount <= 1 && ! collidesWithKnown
    }
  }

  private def computeParamStaticError(
    paramElem      : NodeInfo,
    formContextOpt : Option[NodeInfo]
  ): Option[ParamValidationError] = {
    val stepOpt          = paramElem.parentOption
    val actionName       = stepOpt.flatMap(_.attValueOpt("name")).getOrElse("")
    val paramName        = paramElem.attValueOpt("name").getOrElse("")
    val rawValue         = effectiveParamValue(paramElem)
    val siblingNames     =
      stepOpt.toList
        .flatMap(s => (s child "param").toList)
        .filterNot(_ isSameNodeInfo paramElem)
        .flatMap(_.attValueOpt("name"))
        .filter(_.nonEmpty)
        .toSet
    val enclosingProcess = paramElem.ancestor("process").headOption.flatMap(_.attValueOpt("name")).flatMap(_.trimAllToOpt)
    val processesRootOpt = paramElem.ancestor("processes").headOption
    val ctx              = formProcessContextFromXml(processesRootOpt, formContextOpt)

    validateParamStaticValue(
      actionName        = actionName,
      paramName         = paramName,
      rawValue          = rawValue,
      siblingParamNames = siblingNames,
      enclosingProcess  = enclosingProcess,
      ctx               = ctx
    )
  }

  /*@XPathFunction*/
  def isParamValueValid(paramElem: NodeInfo, formContextElem: NodeInfo): Boolean =
    (! paramElem.attValueOpt("avt-mode").contains("true") && ((paramElem / "header").nonEmpty || (paramElem / "at-item").nonEmpty)) ||
      computeParamStaticError(paramElem, Option(formContextElem)).isEmpty

  private val DefaultAlertMessages: Map[String, String] = Map(
    "required"          -> "Value is required",
    "action-required"   -> "An action is required",
    "invalid-xpath"     -> "Incorrect XPath expression",
    "invalid-avt"       -> "Incorrect XPath value template",
    "invalid-boolean"   -> "Must be \"true\", \"false\", or an AVT expression",
    "invalid-choice"    -> "Invalid parameter value",
    "invalid-token"     -> "Contains an unsupported value",
    "invalid-duration"  -> "Must be a valid duration with unit (e.g. 1000ms or 5s)",
    "invalid-at"        -> "Must be \"start\", \"end\", \"all\", or a positive integer",
    "invalid-mode"      -> "Unsupported target mode",
    "invalid-ncname"    -> "Must be a valid XML identifier",
    "unknown-control"   -> "Unknown control name",
    "unknown-section"   -> "Unknown section name",
    "unknown-process"   -> "Unknown sub-process name",
    "disallowed-process"-> "Sub-process is not allowed for this form",
    "self-process"      -> "A process cannot call itself",
    "unknown-param"     -> "Unsupported parameter for this action",
    "invalid-param-name"-> "A unique, valid parameter name is required"
  )

  private def lookupAlert(resourcesElem: NodeInfo, key: String): Option[String] =
    Option(resourcesElem)
      .flatMap(res => (res / "alerts" / key).headOption.orElse((res / "dialog-process-editor" / "alerts" / key).headOption))
      .flatMap(_.stringValue.trimAllToOpt)

  /*@XPathFunction*/
  def paramAlertMessage(paramElem: NodeInfo, resourcesElem: NodeInfo, formContextElem: NodeInfo): String = {
    val key =
      computeParamStaticError(paramElem, Option(formContextElem))
        .map(_.alertKey)
        .getOrElse {
          paramValueMode(paramElem) match {
            case "xpath" => "invalid-xpath"
            case "avt"   => "invalid-avt"
            case _       => "invalid-choice"
          }
        }

    lookupAlert(resourcesElem, key)
      .getOrElse(DefaultAlertMessages.getOrElse(key, "Invalid value"))
  }

  private def formatStepValidationError(err: StepValidationError, resourcesElem: NodeInfo): String = {
    import StepValidationError.*

    def joinWithAnd(items: List[String]): String = {
      val andWord = lookupAlert(resourcesElem, "list-and").getOrElse("and")
      val quoted  = items.map(p => s""""$p"""")
      quoted match {
        case Nil          => ""
        case List(single) => single
        case List(a, b)   => s"$a $andWord $b"
        case many         => s"${many.init.mkString(", ")} $andWord ${many.last}"
      }
    }

    err match {
      case UnknownAction(actionName) =>
        lookupAlert(resourcesElem, "step-unknown-action")
          .map(_.replace("{action}", actionName))
          .getOrElse(err.details)

      case DisallowedProcess(processName) =>
        lookupAlert(resourcesElem, "step-disallowed-process")
          .map(_.replace("{action}", processName))
          .getOrElse(err.details)

      case SelfProcessCall(processName) =>
        lookupAlert(resourcesElem, "step-self-process")
          .map(_.replace("{process}", processName))
          .getOrElse(err.details)

      case SubProcessWithParams(actionName) =>
        lookupAlert(resourcesElem, "step-subprocess-params")
          .map(_.replace("{action}", actionName))
          .getOrElse(err.details)

      case MissingRequiredParam(actionName, paramName) =>
        lookupAlert(resourcesElem, "step-missing-required")
          .map(_.replace("{action}", actionName).replace("{param}", paramName))
          .getOrElse(err.details)

      case MissingRequiredOneOf(actionName, group) =>
        val paramsList = group.map(p => s""""$p"""").mkString(", ")
        lookupAlert(resourcesElem, "step-missing-one-of")
          .map(_.replace("{action}", actionName).replace("{params}", paramsList))
          .getOrElse(err.details)

      case MutuallyExclusiveParams(actionName, group) =>
        val paramsList = joinWithAnd(group)
        lookupAlert(resourcesElem, "step-mutually-exclusive")
          .map(_.replace("{action}", actionName).replace("{params}", paramsList))
          .getOrElse(err.details)

      case DuplicateParams(actionName, paramName) =>
        lookupAlert(resourcesElem, "step-duplicate-param")
          .map(_.replace("{action}", actionName).replace("{param}", paramName))
          .getOrElse(err.details)

      case UnknownParam(actionName, paramName) =>
        lookupAlert(resourcesElem, "step-unknown-param")
          .map(_.replace("{action}", actionName).replace("{param}", paramName))
          .getOrElse(err.details)
    }
  }

  private def computeDialogStepErrors(
    stepElem       : NodeInfo,
    formContextOpt : Option[NodeInfo]
  ): List[StepValidationError] = {
    val actionName       = stepElem.attValueOpt("name").getOrElse("")
    val paramElems       = (stepElem child "param").toList
    val presentNames     = paramElems.flatMap(_.attValueOpt("name")).filter(_.nonEmpty).toSet
    val params           = paramElems.map { p =>
      val unnamed = p.attValueOpt("unnamed").contains("true")
      val pName   = p.attValueOpt("name").getOrElse("")
      val keyOpt  = if (unnamed && pName.isEmpty) None else Some(pName)
      (keyOpt, effectiveParamValue(p))
    }
    val enclosingProcess = stepElem.ancestor("process").headOption.flatMap(_.attValueOpt("name")).flatMap(_.trimAllToOpt)
    val processesRootOpt = stepElem.ancestor("processes").headOption
    val ctx              = formProcessContextFromXml(processesRootOpt, formContextOpt)

    // Filter out errors already reported directly on child `<param>` controls so `<fr:error-summary>` never duplicates them
    validateActionStep(actionName, params, enclosingProcess, ctx).filterNot {
      case StepValidationError.MissingRequiredParam(_, pName) if presentNames.contains(pName)          => true
      case StepValidationError.MissingRequiredOneOf(_, group) if group.exists(presentNames.contains)   => true
      case StepValidationError.UnknownParam(_, _)             if paramElems.nonEmpty                   => true
      case _                                                                                           => false
    }
  }

  /*@XPathFunction*/
  def isActionStepValid(stepElem: NodeInfo, formContextElem: NodeInfo): Boolean =
    stepElem.attValueOpt("name").forall(_.trimAllToOpt.isEmpty) ||
      computeDialogStepErrors(stepElem, Option(formContextElem)).isEmpty

  /*@XPathFunction*/
  def actionStepAlertMessage(stepElem: NodeInfo, resourcesElem: NodeInfo, formContextElem: NodeInfo): String =
    if (stepElem.attValueOpt("name").forall(_.trimAllToOpt.isEmpty)) {
      lookupAlert(resourcesElem, "action-required")
        .getOrElse(DefaultAlertMessages.getOrElse("action-required", "An action is required"))
    } else {
      computeDialogStepErrors(stepElem, Option(formContextElem)).headOption match {
        case Some(err) =>
          formatStepValidationError(err, resourcesElem)
        case None =>
          Option(resourcesElem)
            .flatMap(res => (res / "process-definition" / "alert").headOption.orElse((res / "dialog-process-editor" / "process-definition" / "alert").headOption))
            .flatMap(_.stringValue.trimAllToOpt)
            .getOrElse("Invalid action configuration")
      }
    }

  // AST ExprNode to XML String
  def exprNodeToXmlString(expr: ExprNode, combinator: String, formContextOpt: Option[NodeInfo] = None): String = expr match {
    case ActionNode(name, params) if ! ActionDefsByName.contains(name) && params.isEmpty =>
      // Normalize bare sub-process calls (e.g. `require-uploads` or `my-helper`) into `process(name = "...")`
      // so the editor presents a single unified "Call Process" UI.
      val paramXml = s"""<param name="name" avt-mode="false" custom="false">${name.escapeXmlMinimal}</param>"""
      s"""<step type="action" combinator="${combinator.escapeXmlForAttribute}" name="process" _add-param="">$paramXml</step>"""

    case ActionNode(name, params) =>
      val actionDefOpt = ActionDefsByName.get(name)
      val canonicalIndex: Map[String, Int] =
        actionDefOpt.map(_.params.map(_.name).zipWithIndex.toMap).getOrElse(Map.empty)

      val resolvedEntries =
        params.toList.zipWithIndex.map {
          case ((Some(pName), pVal), idx) =>
            val isCustom = actionDefOpt.exists(ad => ad.allowsCustomParams && ! ad.paramsByName.contains(pName))
            val avtMode  = shouldStartInAvtMode(name, pName, pVal)
            val sortKey  = canonicalIndex.getOrElse(pName, 1000 + idx)
            (sortKey, pName, false, isCustom, avtMode, pVal)

          case ((None, pVal), idx) =>
            val defaultName = resolveUnnamedParamName(name, pVal)
            val avtMode     = shouldStartInAvtMode(name, defaultName, pVal)
            val sortKey     = canonicalIndex.getOrElse(defaultName, idx)
            (sortKey, defaultName, true, false, avtMode, pVal)
        }.sortBy(_._1)

      val controlNameOpt =
        actionDefOpt.flatMap { ad =>
          ad.params.find(_.kind == ParamControlKind.ControlNameSelect).flatMap { ctrlParam =>
            resolvedEntries.collectFirst { case (_, pName, _, _, _, pVal) if pName == ctrlParam.name => pVal }
          }
        }

      val paramsXml = resolvedEntries.map {
        case (_, pName, unnamed, isCustom, avtMode, pVal) =>
          val kindOpt = actionDefOpt.flatMap(_.paramsByName.get(pName)).map(_.kind)
          paramElementXml(pName, pVal, kindOpt, avtMode, isCustom, unnamed, controlNameOpt, formContextOpt)
      }.mkString

      s"""<step type="action" combinator="${combinator.escapeXmlForAttribute}" name="${name.escapeXmlForAttribute}" _add-param="">$paramsXml</step>"""

    case GroupNode(first, rest) =>
      val childrenXml = (("then", first) :: rest.map { case (c, e) => (c.name, e) }).map {
        case (comb, childExpr) => exprNodeToXmlString(childExpr, comb, formContextOpt)
      }.mkString
      s"""<step type="group" combinator="${combinator.escapeXmlForAttribute}">$childrenXml</step>"""

    case ConditionNode(xpath, thenBranch, elseBranch) =>
      val thenStepsXml = thenBranch match {
        case GroupNode(first, rest) =>
          (("then", first) :: rest.map { case (c, e) => (c.name, e) }).map {
            case (comb, childExpr) => exprNodeToXmlString(childExpr, comb, formContextOpt)
          }.mkString
        case single =>
          exprNodeToXmlString(single, "then", formContextOpt)
      }
      val elseXml = elseBranch match {
        case Some(GroupNode(first, rest)) =>
          val elseSteps = (("then", first) :: rest.map { case (c, e) => (c.name, e) }).map {
            case (comb, childExpr) => exprNodeToXmlString(childExpr, comb, formContextOpt)
          }.mkString
          s"""<else>$elseSteps</else>"""
        case Some(single) =>
          s"""<else>${exprNodeToXmlString(single, "then", formContextOpt)}</else>"""
        case None =>
          ""
      }
      s"""<step type="condition" combinator="${combinator.escapeXmlForAttribute}" condition="${xpath.escapeXmlForAttribute}"><then>$thenStepsXml</then>$elseXml</step>"""
  }

  // Parse process string into XML String for <process>
  def processStringToXmlString(processString: String, formContextOpt: Option[NodeInfo] = None): String = {
    if (processString.trim.isEmpty) {
      """<step type="action" combinator="then" name="" _add-param=""/>"""
    } else {
      Try(ProcessParser.parse(processString)) match {
        case Success(rootGroup) =>
          val steps = ("then", rootGroup.expr) :: rootGroup.rest.map { case (c, e) => (c.name, e) }
          steps.map { case (comb, expr) => exprNodeToXmlString(expr, comb, formContextOpt) }.mkString
        case Failure(_) =>
          // Fallback if parsing fails: create a single empty action step
          """<step type="action" combinator="then" name="" _add-param=""/>"""
      }
    }
  }

  /*@XPathFunction*/
  def processStringToXml(processString: String): NodeInfo =
    processStringToXml(processString, null)

  /*@XPathFunction*/
  def processStringToXml(processString: String, formContextElem: NodeInfo): NodeInfo =
    xmlStringToMutableNodeInfoRootElem(s"""<process $ProcessNamespaceDeclsXml>${processStringToXmlString(processString, Option(formContextElem))}</process>""")

  private val IndentSpaces = "    "

  private def serializeAction(step: NodeInfo): String = {
    val name   = step attValueOpt "name" getOrElse ""
    val params = (step child "param").toList
    if (params.isEmpty) {
      name
    } else {
      val multiParam = params.size > 1
      val paramsStr = params.map { p =>
        val pName          = p attValueOpt "name" getOrElse ""
        val unnamed        = (p attValueOpt "unnamed").contains("true")
        val pVal           = effectiveParamValue(p)
        val canKeepUnnamed =
          unnamed &&
            ! multiParam &&
            ! containsAvtBraces(pVal) &&
            resolveUnnamedParamName(name, pVal) == pName
        if (pName.nonEmpty && ! canKeepUnnamed)
          s"""$pName = ${ProcessParser.quote(pVal)}"""
        else
          ProcessParser.quote(pVal)
      }.mkString(", ")
      s"$name($paramsStr)"
    }
  }

  // Serialize a single step NodeInfo back to process syntax
  def serializeStep(step: NodeInfo): String = {
    val stepType = step attValueOpt "type" getOrElse "action"
    stepType match {
      case "action" =>
        serializeAction(step)

      case "group" =>
        val childSteps = (step child "step").toList
        val serializedChildren = serializeStepSequence(childSteps)
        s"($serializedChildren)"

      case "condition" =>
        val conditionXPath = step attValueOpt "condition" getOrElse "true()"
        val thenSteps = (step / "then" / "step").toList
        val thenStr =
          if (thenSteps.isEmpty) "continue-with-success"
          else if (thenSteps.size == 1) serializeStep(thenSteps.head)
          else s"(${serializeStepSequence(thenSteps)})"

        val elseSteps = (step / "else" / "step").toList
        val elseStr =
          if (elseSteps.isEmpty) ""
          else if (elseSteps.size == 1) s" else ${serializeStep(elseSteps.head)}"
          else s" else (${serializeStepSequence(elseSteps)})"

        s"if (${ProcessParser.quote(conditionXPath)}) then $thenStr$elseStr"

      case _ =>
        ""
    }
  }

  def serializeStepSequence(steps: List[NodeInfo]): String =
    steps match {
      case Nil => ""
      case first :: rest =>
        val firstStr = serializeStep(first)
        val restStr = rest.map { s =>
          val comb = s attValueOpt "combinator" getOrElse "then"
          s" $comb ${serializeStep(s)}"
        }.mkString
        firstStr + restStr
    }

  def serializeIndentedStep(step: NodeInfo, indentLevel: Int, isFirst: Boolean): String = {
    val prefix     = IndentSpaces * indentLevel
    val combOpt    = if (isFirst) None else Some(step attValueOpt "combinator" getOrElse "then")
    val combPrefix = combOpt.map(_ + " ").getOrElse("")
    val stepType   = step attValueOpt "type" getOrElse "action"

    stepType match {
      case "action" =>
        s"$prefix$combPrefix${serializeAction(step)}"

      case "group" =>
        val childSteps = (step child "step").toList
        if (childSteps.isEmpty) {
          s"$prefix$combPrefix()"
        } else {
          val header = s"$prefix$combPrefix("
          val body   = serializeIndentedStepSequence(childSteps, indentLevel + 1)
          val footer = s"$prefix)"
          s"$header\n$body\n$footer"
        }

      case "condition" =>
        val conditionXPath = step attValueOpt "condition" getOrElse "true()"
        val quotedCond     = ProcessParser.quote(conditionXPath)
        val condHeader     = s"$prefix${combPrefix}if ($quotedCond) then"

        val rawThenSteps = (step / "then" / "step").toList
        val (thenSteps, isThenGroup) =
          if (rawThenSteps.size == 1 && (rawThenSteps.head attValueOpt "type").contains("group"))
            ((rawThenSteps.head child "step").toList, true)
          else
            (rawThenSteps, rawThenSteps.size > 1)

        val thenStr =
          if (thenSteps.isEmpty) {
            s"$condHeader\n$prefix${IndentSpaces}continue-with-success"
          } else if (isThenGroup) {
            val thenHeader = s"$condHeader ("
            val thenBody   = serializeIndentedStepSequence(thenSteps, indentLevel + 1)
            val thenFooter = s"$prefix)"
            s"$thenHeader\n$thenBody\n$thenFooter"
          } else {
            val singleStep = thenSteps.head
            s"$condHeader\n" + serializeIndentedStep(singleStep, indentLevel + 1, isFirst = true)
          }

        val rawElseBranch = (step child "else").toList
        val rawElseSteps  = rawElseBranch.flatMap(e => (e child "step").toList)

        val elseStrOpt =
          if (rawElseSteps.isEmpty) {
            None
          } else {
            val (elseSteps, isElseGroup) =
              if (rawElseSteps.size == 1 && (rawElseSteps.head attValueOpt "type").contains("group"))
                ((rawElseSteps.head child "step").toList, true)
              else
                (rawElseSteps, rawElseSteps.size > 1)

            if (isElseGroup) {
              val elseHeader = s"${prefix}else ("
              val elseBody   = serializeIndentedStepSequence(elseSteps, indentLevel + 1)
              val elseFooter = s"$prefix)"
              Some(s"$elseHeader\n$elseBody\n$elseFooter")
            } else {
              val singleStep   = elseSteps.head
              val isNestedCond = (singleStep attValueOpt "type").contains("condition")
              if (isNestedCond) {
                val nestedCondStr = serializeIndentedStep(singleStep, indentLevel, isFirst = true)
                Some(s"${prefix}else " + nestedCondStr.drop(prefix.length))
              } else {
                Some(s"${prefix}else\n" + serializeIndentedStep(singleStep, indentLevel + 1, isFirst = true))
              }
            }
          }

        thenStr + elseStrOpt.map("\n" + _).getOrElse("")

      case _ =>
        ""
    }
  }

  def serializeIndentedStepSequence(steps: List[NodeInfo], indentLevel: Int): String =
    steps.zipWithIndex.map { case (step, idx) =>
      serializeIndentedStep(step, indentLevel, isFirst = idx == 0)
    }.filter(_.nonEmpty).mkString("\n")

  /*@XPathFunction*/
  def xmlToProcessString(processElem: NodeInfo): String =
    xmlToProcessString(processElem, indent = false)

  /*@XPathFunction*/
  def xmlToProcessString(processElem: NodeInfo, indent: Boolean): String = {
    val steps =
      if (processElem.localname == "step")
        List(processElem)
      else
        (processElem child "step").toList
    if (indent)
      serializeIndentedStepSequence(steps, indentLevel = 0)
    else
      serializeStepSequence(steps)
  }

  /*@XPathFunction*/
  def xmlToIndentedProcessString(processElem: NodeInfo): String =
    xmlToProcessString(processElem, indent = true)

  /*@XPathFunction*/
  def formatProcessString(processString: String): String =
    processString.trimAllToOpt match {
      case None => ""
      case Some(trimmed) =>
        Try(ProcessParser.parse(trimmed)) match {
          case Success(_) => xmlToIndentedProcessString(processStringToXml(trimmed))
          case Failure(_) => trimmed
        }
    }

  /*@XPathFunction*/
  def xmlToHighlightedProcessHtml(processElem: NodeInfo): String =
    ProcessSyntaxHighlighter.highlightToHtml(xmlToIndentedProcessString(processElem))

  /*@XPathFunction*/
  def formatProcessStringToHtml(processString: String): String =
    ProcessSyntaxHighlighter.highlightToHtml(formatProcessString(processString))

  /*@XPathFunction*/
  def isProcessSyntaxValid(processString: String): Boolean =
    processString.trimAllToOpt.exists(s => Try(ProcessParser.parse(s)).isSuccess)

  /*@XPathFunction*/
  def isVisualEmpty(processElem: NodeInfo): Boolean = {
    val topSteps = (processElem child "step").toList
    topSteps match {
      case Nil =>
        true
      case List(single) =>
        val stepType = single.attValueOpt("type").getOrElse("action")
        stepType == "action" &&
          single.attValueOpt("name").forall(_.trimAllToOpt.isEmpty) &&
          (single child "param").isEmpty
      case _ =>
        false
    }
  }

  private def isStepStructurallyValid(step: NodeInfo): Boolean =
    step.attValueOpt("type").getOrElse("action") match {
      case "action" =>
        step.attValueOpt("name").flatMap(_.trimAllToOpt).exists(! ProcessParser.Keywords.contains(_)) &&
          (step child "param").forall { p =>
            ! p.attValueOpt("custom").contains("true") || isCustomParamNameValid(p)
          }
      case "group" =>
        val children = (step child "step").toList
        children.nonEmpty && children.forall(isStepStructurallyValid)
      case "condition" =>
        val thenSteps = (step / "then" / "step").toList
        val elseElems = (step child "else").toList
        thenSteps.nonEmpty &&
          thenSteps.forall(isStepStructurallyValid) &&
          elseElems.forall { elseElem =>
            val elseSteps = (elseElem child "step").toList
            elseSteps.nonEmpty && elseSteps.forall(isStepStructurallyValid)
          }
      case _ =>
        false
    }

  /*@XPathFunction*/
  def canSwitchToCode(processElem: NodeInfo): Boolean =
    isVisualEmpty(processElem) || {
      val topSteps = (processElem child "step").toList
      topSteps.nonEmpty && topSteps.forall(isStepStructurallyValid)
    }

  /*@XPathFunction*/
  def processSyntaxErrorMessage(processString: String, resourcesElem: NodeInfo): String =
    processString.trimAllToOpt match {
      case None =>
        Option(resourcesElem)
          .flatMap(res => (res / "alerts" / "required").headOption)
          .flatMap(_.stringValue.trimAllToOpt)
          .getOrElse(DefaultAlertMessages.getOrElse("required", "Value is required"))
      case Some(trimmed) =>
        Try(ProcessParser.parse(trimmed)) match {
          case Success(_) => ""
          case Failure(_) =>
            Option(resourcesElem)
              .flatMap(res => (res / "process-definition" / "alert").headOption)
              .flatMap(_.stringValue.trimAllToOpt)
              .getOrElse("Process syntax is invalid")
        }
    }

  /*@XPathFunction*/
  def deserializeProcesses(configNode: NodeInfo): NodeInfo =
    deserializeProcesses(configNode, null)

  /*@XPathFunction*/
  def deserializeProcesses(configNode: NodeInfo, formContextElem: NodeInfo): NodeInfo = {
    val formContextOpt = Option(formContextElem)
    val processes      = Option(configNode).toList.flatMap(c => (c / "process").toList)
    val processesXml =
      if (processes.isEmpty) {
        """<process name="" _view-mode="visual"><_text/><step type="action" combinator="then" name="" _add-param=""/></process>"""
      } else {
        processes.map { p =>
          val name     = p attValueOpt "name" getOrElse ""
          val source   = p.stringValue
          val stepsXml = processStringToXmlString(source, formContextOpt)
          s"""<process name="${name.escapeXmlForAttribute}" _view-mode="visual"><_text/>$stepsXml</process>"""
        }.mkString
      }
    xmlStringToMutableNodeInfoRootElem(s"""<processes $ProcessNamespaceDeclsXml>$processesXml</processes>""")
  }

  /*@XPathFunction*/
  def serializeProcesses(processesNode: NodeInfo): NodeInfo = {
    val processes = (processesNode / "process").toList
    val serializedProcessesXml = processes.map { p =>
      val name = p attValueOpt "name" getOrElse ""
      val serialized =
        if ((p attValueOpt "_view-mode").contains("text"))
          xmlToProcessString(processStringToXml((p / "_text").stringValue))
        else
          xmlToProcessString(p)
      s"""<process name="${name.escapeXmlForAttribute}">${serialized.escapeXmlMinimal}</process>"""
    }.mkString
    xmlStringToMutableNodeInfoRootElem(s"""<processes>$serializedProcessesXml</processes>""")
  }
}
