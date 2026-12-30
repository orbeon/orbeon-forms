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
package org.orbeon.oxf.fr

import org.orbeon.oxf.fr.FormRunnerCommon.*
import org.orbeon.oxf.properties.{Property, PropertySet}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, LoggerFactory}

import scala.collection.mutable.ListBuffer
import scala.util.matching.Regex


case class AllowedProcesses(rules: List[AllowedProcesses.Rule]) {

  import AllowedProcesses.*

  def isAllowed(name: String): Boolean = {
    val trimmed = Option(name).map(_.trimAllToEmpty).getOrElse("")
    isValidProcessName(trimmed) &&
      rules.foldLeft(false) { (allowed, rule) =>
        if (rule.pattern.matches(trimmed)) rule.allow else allowed
      }
  }

  def allowsAllWildcard: Boolean =
    rules.exists(r => r.allow && r.pattern == ProcessPattern.All)

  def explicitAllowedNames: List[String] = {
    val seen = ListBuffer.empty[String]
    rules.foreach {
      case Rule(true, ProcessPattern.Name(name)) if isAllowed(name) && ! seen.contains(name) =>
        seen += name
      case _ =>
    }
    seen.toList
  }

  def allowedNamesFrom(candidates: Iterable[String]): List[String] = {
    val base = explicitAllowedNames
    if (allowsAllWildcard)
      (base ++ candidates.filter(isAllowed)).distinct
    else
      base
  }

  def update(updatesSpec: String): AllowedProcesses =
    AllowedProcesses.parse(updatesSpec, base = Some(this))

  def toSpecString: String =
    if (rules.isEmpty)
      "-*"
    else
      rules.map(_.toToken).mkString(" ")
}

object AllowedProcesses {

  import Private.*

  val ReservedProcessPropertySegment: String = "allowed-processes"
  val WildcardToken                 : String = "*"
  val ProcessNameRegex              : Regex  = """^[A-Za-z_\-][A-Za-z0-9_\-]*$""".r

  sealed trait ProcessPattern {
    def matches(name: String): Boolean
    def toPatternString: String
  }

  object ProcessPattern {
    case object All extends ProcessPattern {
      def matches(name: String): Boolean = true
      val toPatternString: String = WildcardToken
    }

    case class Name(name: String) extends ProcessPattern {
      def matches(candidate: String): Boolean = candidate == name
      def toPatternString: String = name
    }
  }

  case class Rule(allow: Boolean, pattern: ProcessPattern) {
    def toToken: String =
      (if (allow) "+" else "-") + pattern.toPatternString
  }

  val DenyAll : AllowedProcesses = AllowedProcesses(Nil)
  val AllowAll: AllowedProcesses = AllowedProcesses(List(Rule(allow = true, ProcessPattern.All)))

  def isValidProcessName(name: String): Boolean =
    Option(name).exists(s => s != ReservedProcessPropertySegment && ProcessNameRegex.matches(s))

  def isValidToken(token: String): Boolean =
    Option(token).exists(t => t.nonEmpty && parseToken(t).isDefined)

  def isValidPropertyValue(raw: String): Boolean =
    splitTokens(raw).forall(parseToken(_).isDefined)

  def parse(
    spec: String,
    base: Option[AllowedProcesses] = None
  ): AllowedProcesses = {
    val rulesBuf = ListBuffer.empty[Rule]
    base.foreach(b => rulesBuf ++= b.rules)

    splitTokens(spec).foreach { token =>
      parseToken(token) match {
        case Some(ParsedToken.ClearAll) =>
          rulesBuf.clear()
        case Some(ParsedToken.AddRule(rule)) =>
          rulesBuf += rule
        case None =>
          Logger.warn(s"Ignoring invalid allowed process rule token `$token`")
      }
    }

    AllowedProcesses(rulesBuf.toList)
  }

  private object Private {

    val Logger = LoggerFactory.createLogger(classOf[AllowedProcesses])

    sealed trait ParsedToken
    object ParsedToken {
      case object ClearAll             extends ParsedToken
      case class  AddRule(rule: Rule)  extends ParsedToken
    }

    def splitTokens(raw: String): List[String] =
      Option(raw)
        .getOrElse("")
        .replace(',', ' ')
        .splitTo[List]()

    def parseToken(token: String): Option[ParsedToken] = {
      val (allow, rawPattern) =
        if (token.startsWith("+"))
          (true, token.substring(1))
        else if (token.startsWith("-"))
          (false, token.substring(1))
        else
          (true, token)

      if (rawPattern == WildcardToken) {
        if (allow)
          Some(ParsedToken.AddRule(Rule(allow = true, ProcessPattern.All)))
        else
          Some(ParsedToken.ClearAll)
      } else if (isValidProcessName(rawPattern)) {
        Some(ParsedToken.AddRule(Rule(allow = allow, ProcessPattern.Name(rawPattern))))
      } else {
        None
      }
    }
  }
}

object FormRunnerAllowedProcesses {

  import Private.*

  val ReservedProcessPropertySegment      = AllowedProcesses.ReservedProcessPropertySegment
  val AllowedProcessesPrivatePropertyName = "oxf.fr.detail.process.allowed-processes.private"
  val AllowedProcessesPropertyName        = "oxf.fr.detail.process.allowed-processes"

  val DefaultSpec: String =
    """require-uploads
      |require-valid
      |validate-all
      |validate
      |review-messages
      |collapse-all
      |expand-all
      |clear
      |reset-form-data
      |new-to-edit
      |wizard-prev
      |wizard-next
      |wizard-toc
      |save-progress
      |save-final
      |save-overwrite
      |save
      |review
      |edit
      |close
      |summary
      |home
      |form-runner-home
      |orbeon-home
      |new
      |pdf
      |tiff
      |excel-export
      |xml-export
      |reupload""".stripMargin

  lazy val Default: AllowedProcesses = AllowedProcesses.parse(DefaultSpec)

  def allowedProcesses(
    app               : String,
    form              : String,
    propertyProfileOpt: Option[String] = None,
    propertySet       : PropertySet    = CoreCrossPlatformSupport.properties
  ): AllowedProcesses =
    resolvePolicy(
      appForm              = AppForm(app, form),
      propertyProfileOpt   = propertyProfileOpt,
      useInScopeProfile    = true,
      propertySet          = propertySet
    )

  def allowedProcesses(implicit p: FormRunnerParams): AllowedProcesses =
    allowedProcesses(p.app, p.form)

  def allowedProcessesForAuthoring(
    appForm           : AppForm,
    propertyProfileOpt: Option[String] = None,
    propertySet       : PropertySet    = CoreCrossPlatformSupport.properties
  ): AllowedProcesses = {
    val lookupAppForm =
      AppForm(
        app  = Option(appForm.app).flatMap(_.trimAllToOpt).getOrElse(PropertySet.StarToken),
        form = Option(appForm.form).flatMap(_.trimAllToOpt).getOrElse(PropertySet.StarToken)
      )
    resolvePolicy(
      appForm            = lookupAppForm,
      propertyProfileOpt = propertyProfileOpt,
      useInScopeProfile  = false,
      propertySet        = propertySet
    )
  }

  def availablePropertyProcessNamesForAuthoring(
    appForm              : AppForm,
    propertyProfileOpt   : Option[String]   = None,
    builtinCandidateNames: Iterable[String] = Nil,
    propertySet          : PropertySet      = CoreCrossPlatformSupport.properties
  ): List[String] = {
    val policy = allowedProcessesForAuthoring(appForm, propertyProfileOpt, propertySet)
    val names =
      if (policy.allowsAllWildcard) {
        val lookupApp  = Option(appForm.app).flatMap(_.trimAllToOpt).getOrElse(PropertySet.StarToken)
        val lookupForm = Option(appForm.form).flatMap(_.trimAllToOpt).getOrElse(PropertySet.StarToken)
        val discovered =
          propertySet
            .propertiesStartsWith(DetailProcessPrefix)
            .flatMap { propName =>
              propName.stripPrefix(DetailProcessPrefix).splitTo[List](".") match {
                case List(procName, pApp, pForm)
                  if AllowedProcesses.isValidProcessName(procName) &&
                     (pApp == PropertySet.StarToken || pApp == lookupApp) &&
                     (pForm == PropertySet.StarToken || pForm == lookupForm) &&
                     propertySet.getPropertyOpt(s"$DetailProcessPrefix$procName.$lookupApp.$lookupForm", propertyProfileOpt).isDefined =>
                  Some(procName)
                case _ =>
                  None
              }
            }
        policy.allowedNamesFrom(builtinCandidateNames ++ discovered)
      } else {
        policy.explicitAllowedNames
      }
    names.distinct.sorted
  }

  private object Private {

    val Logger              = LoggerFactory.createLogger(FormRunnerAllowedProcesses.getClass)
    val DetailProcessPrefix = "oxf.fr.detail.process."

    def rawPropertyOpt(
      name              : String,
      appForm           : AppForm,
      propertyProfileOpt: Option[String],
      useInScopeProfile : Boolean,
      propertySet       : PropertySet
    ): Option[Property] =
      if (useInScopeProfile)
        frc.formRunnerRawProperty(name, appForm, propertyProfileOpt, propertySet)
          .orElse(propertySet.getPropertyOpt(name, propertyProfileOpt))
      else
        propertySet.getPropertyOpt(frc.buildPropertyName(name, appForm), propertyProfileOpt)
          .orElse(propertySet.getPropertyOpt(name, propertyProfileOpt))

    def resolvePolicy(
      appForm           : AppForm,
      propertyProfileOpt: Option[String],
      useInScopeProfile : Boolean,
      propertySet       : PropertySet
    ): AllowedProcesses = {
      val base =
        rawPropertyOpt(AllowedProcessesPrivatePropertyName, appForm, propertyProfileOpt, useInScopeProfile, propertySet) match {
          case Some(prop: Property) if prop.fromBootProvider =>
            prop.associatedValue { _ =>
              AllowedProcesses.parse(prop.stringValue)
            }
          case Some(prop: Property) =>
            Logger.warn(s"Ignoring non-boot property `${prop.name}`; allowed processes baseline is boot-only")
            Default
          case None =>
            Default
        }

      rawPropertyOpt(AllowedProcessesPropertyName, appForm, propertyProfileOpt, useInScopeProfile, propertySet) match {
        case Some(prop: Property) if prop.stringValue.nonAllBlank =>
          AllowedProcesses.parse(prop.stringValue, base = Some(base))
        case _ =>
          base
      }
    }
  }
}
