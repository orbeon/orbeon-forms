package org.orbeon.oxf.fr.importexport

import org.orbeon.oxf.fr.FormRunner.FalseExpr
import org.orbeon.oxf.fr.SimpleDataMigration.FormOps
import org.orbeon.oxf.fr.{FormRunner, InDocFormRunnerDocContext, Names, XMLNames}
import org.orbeon.saxon.om
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.XFormsNames.{XFORMS_BIND_QNAME, XFORMS_INSTANCE_QNAME}


object FormDefinitionOps {

  def templateIterationNamesToRootElems(modelElem: om.NodeInfo): Map[String, om.NodeInfo] =
    (
      for {
        instance         <- modelElem.child(XFORMS_INSTANCE_QNAME)
        instanceId       = instance.id
        if FormRunner.isTemplateId(instanceId)
        instanceRootElem <- instance.firstChildOpt(*)
      } yield
        instanceRootElem.localname -> instanceRootElem
    ).toMap
}

class FormDefinitionOps(form: om.NodeInfo) extends FormOps {

  type DocType  = om.DocumentInfo
  type BindType = om.NodeInfo

  private val ctx = new InDocFormRunnerDocContext(form.rootElement)

  def findFormBindsRoot: Option[BindType] =
    ctx.topLevelBindElemOpt

  lazy val templateIterationNamesToRootElems: Map[String, om.NodeInfo] =
    FormDefinitionOps.templateIterationNamesToRootElems(ctx.modelElem)

  def bindChildren(bind: BindType): List[BindType] =
    bind.child(XFORMS_BIND_QNAME).toList

  def bindNameOpt(bind: BindType): Option[String] =
    bind.attValueOpt("name")

  def bindPersist(bind: om.NodeInfo): Boolean =
    ! bind.attValueOpt(XMLNames.FRPersistQName).contains(FalseExpr)
}

case class SectionTemplateScope(
  sectionName           : String,
  xblCtx                : InDocFormRunnerDocContext,
  templateIterationNames: Set[String]
)

case class ScopedBind(
  bindElem  : om.NodeInfo,
  sectionOpt: Option[SectionTemplateScope]
)

class FormDefinitionWithSectionTemplatesOps(form: om.NodeInfo) extends FormOps {

  type DocType  = om.DocumentInfo
  type BindType = ScopedBind

  val topLevelCtx: InDocFormRunnerDocContext = new InDocFormRunnerDocContext(form.rootElement)

  lazy val templateIterationNamesToRootElems: Map[String, om.NodeInfo] =
    topLevelCtx.modelElemOpt
      .map(FormDefinitionOps.templateIterationNamesToRootElems)
      .getOrElse(Map.empty)

  private lazy val (scopesByHolderBind, scopesByName): (Map[om.NodeInfo, SectionTemplateScope], Map[String, SectionTemplateScope]) = {

    val xblDetailsByQName: Map[URIQualifiedName, (InDocFormRunnerDocContext, Set[String])] =
      topLevelCtx.formDefinitionRootElem
        .firstChildOpt(XMLNames.XHHeadTest)
        .map(head => FormRunner.sectionTemplateXBLBindingsByURIQualifiedName(head / XMLNames.XBLXBLTest))
        .getOrElse(Map.empty)
        .map { case (qName, xblDoc) =>
          val xblCtx = new InDocFormRunnerDocContext(xblDoc)
          val iterNames =
            xblCtx.modelElemOpt
              .map(FormDefinitionOps.templateIterationNamesToRootElems(_).keySet)
              .getOrElse(Set.empty)
          qName -> (xblCtx, iterNames)
        }

    val entries =
      for {
        section             <- FormRunner.findSectionsWithTemplates(topLevelCtx).toList
        sectionName         <- FormRunner.getControlNameOpt(section).toList
        sectionBind         <- FormRunner.findBindByName(sectionName)(topLevelCtx).toList
        holderBind          <- (
          if (FormRunner.isRepeat(section))
            sectionBind.firstChildOpt(XMLNames.XFBindTest)
          else
            Some(sectionBind)
        ).toList
        bindingQName        <- FormRunner.sectionTemplateBindingName(section).toList
        (xblCtx, iterNames) <- xblDetailsByQName.get(bindingQName).toList
      } yield {
        val scope = SectionTemplateScope(
          sectionName            = sectionName,
          xblCtx                 = xblCtx,
          templateIterationNames = iterNames
        )
        (holderBind -> scope, sectionName -> scope)
      }

    (entries.map(_._1).toMap, entries.map(_._2).toMap)
  }

  def sectionScopesByName: Map[String, SectionTemplateScope] =
    scopesByName

  def findFormBindsRoot: Option[ScopedBind] =
    topLevelCtx.topLevelBindElemOpt.map(ScopedBind(_, None))

  override def isRepeatIterationBind(bind: ScopedBind): Boolean =
    bindNameOpt(bind).exists { name =>
      bind.sectionOpt match {
        case Some(scope) => scope.templateIterationNames.contains(name)
        case None        => templateIterationNamesToRootElems.contains(name)
      }
    }

  def bindChildren(bind: ScopedBind): List[ScopedBind] = {
    val directChildren = bind.bindElem.child(XFORMS_BIND_QNAME).toList
    bind.sectionOpt match {
      case Some(scope) =>
        directChildren.map(ScopedBind(_, Some(scope)))
      case None if directChildren.nonEmpty =>
        directChildren.map(ScopedBind(_, None))
      case None =>
        scopesByHolderBind.get(bind.bindElem) match {
          case Some(scope) =>
            (scope.xblCtx.modelElemOpt.toList / XMLNames.XFBindTest)
              .filter(_.id == Names.FormBinds)
              .flatMap(_.child(XFORMS_BIND_QNAME))
              .map(ScopedBind(_, Some(scope)))
              .toList
          case None =>
            Nil
        }
    }
  }

  def bindNameOpt(bind: ScopedBind): Option[String] =
    bind.bindElem.attValueOpt("name")

  def bindPersist(bind: ScopedBind): Boolean =
    ! bind.bindElem.attValueOpt(XMLNames.FRPersistQName).contains(FalseExpr)
}