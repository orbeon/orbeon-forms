package org.orbeon.oxf.fr

import org.log4s
import org.orbeon.dom.{Element, QName}
import org.orbeon.dom.saxon.NodeWrapper
import org.orbeon.oxf.controller.Authorizer
import org.orbeon.oxf.externalcontext.ExternalContext
import org.orbeon.oxf.fr.permission.Operations
import org.orbeon.oxf.fr.persistence.relational.{Provider, RelationalUtils}
import org.orbeon.oxf.fr.persistence.relational.form.FormLogic
import org.orbeon.oxf.fr.process.{FormRunnerActionsCommon, FormRunnerExternalMode, FormRunnerRenderedFormat}
import org.orbeon.oxf.http.Headers
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.PathUtils.PathOps
import org.orbeon.oxf.util.StaticXPath.DocumentNodeInfoType
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, DateUtils, IndentedLogger, SecureUtils}
import org.orbeon.oxf.xforms.NodeInfoFactory.attributeInfo
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.function.XFormsFunction
import org.orbeon.saxon.om
import org.orbeon.scaxon.SimplePath.*

import scala.util.control.NonFatal


trait FormRunnerPlatformJVM extends FormRunnerPlatform {

  import Private.*

  def configCheck(): Set[(String, log4s.LogLevel)] = {

    implicit val logger     : IndentedLogger = RelationalUtils.newIndentedLogger
    implicit val propertySet: PropertySet    = CoreCrossPlatformSupport.properties

    val passwordGeneral         = (! SecureUtils.checkPasswordForKeyUsage(SecureUtils.KeyUsage.General)        ).set("password.general",          log4s.Error)
    val passwordToken           = (! SecureUtils.checkPasswordForKeyUsage(SecureUtils.KeyUsage.Token)          ).set("password.token",            log4s.Info)
    val passwordMcpToken        = (! SecureUtils.checkPasswordForKeyUsage(SecureUtils.KeyUsage.McpToken)       ).set("password.mcp-token",        log4s.Info)
    val passwordFieldEncryption = (! SecureUtils.checkPasswordForKeyUsage(SecureUtils.KeyUsage.FieldEncryption)).set("password.field-encryption", log4s.Info)
    val databaseConfiguration   = (! RelationalUtils.databaseConfigurationPresent()                            ).set("database.configuration",    log4s.Error)

    passwordGeneral ++ passwordToken ++ passwordFieldEncryption ++ databaseConfiguration
  }

  private val CreatedLowerQName      = QName(Headers.CreatedLower)
  private val LastModifiedLowerQName = QName(Headers.LastModifiedLower)
  private val ETagLowerQName         = QName(Headers.ETagLower)

  //@XPathFunction
  def updateDocumentMetadata(
    encryptedPrivateModeMetadataOrNull: String,
    persistenceInstanceElem           : om.NodeInfo,
    documentMetadataElem              : om.NodeInfo
  ): Unit =
    encryptedPrivateModeMetadataOrNull
      .trimAllToOpt
      .flatMap(FormRunnerExternalMode.decryptPrivateModeMetadata(_).toOption).foreach {
        privateModeMetadata =>

          XFormsAPI.setvalue(
            ref   = List(persistenceInstanceElem) / "initial-data-status",
            value = privateModeMetadata.dataStatus.entryName
          )

          XFormsAPI.setvalue(
            ref   = List(persistenceInstanceElem) / "initial-autosave-status",
            value = privateModeMetadata.autosaveStatus.entryName
          )

          XFormsAPI.setvalue(
            ref   = List(persistenceInstanceElem) / "saved",
            value = privateModeMetadata.saved.toString
          )

          val documentMetadataElemAsList = List(documentMetadataElem)

          // 2025-10-24: Reproducing the logic we had in `persistence-model.xml`. It's unclear why we set the value
          // of `workflow-stage`, but we delete and create the other attributes. Shouldn't this be done consistently?
          XFormsAPI.setvalue(
            ref   = documentMetadataElemAsList /@ Names.WorkflowStage,
            value = privateModeMetadata.workflowStage.getOrElse("")
          )

          XFormsAPI.delete(
            ref = documentMetadataElemAsList /@ @* filter (_.name != Names.WorkflowStage)
          )

          XFormsAPI.insert(
            into    = documentMetadataElemAsList,
            origin  =
              List(
                privateModeMetadata.created     .map(DateUtils.formatRfc1123DateTimeGmt).map(attributeInfo(CreatedLowerQName,      _)),
                privateModeMetadata.lastModified.map(DateUtils.formatRfc1123DateTimeGmt).map(attributeInfo(LastModifiedLowerQName, _)),
                privateModeMetadata.eTag.map(attributeInfo(ETagLowerQName, _))
              ).flatten
          )

        FormRunnerActionsCommon.findUrlsInstanceRootElem.foreach { urlsInstanceRootElem =>
          privateModeMetadata.renderedFormats.foreach { case (key, uri) =>
            FormRunnerRenderedFormat.updateOrCreateRenderedFormatPathElem(urlsInstanceRootElem, key, uri)
          }
        }
      }

  protected def decryptPrivateModeOperations(encryptedPrivateModeMetadataOpt: Option[String]): Option[Operations] =
    encryptedPrivateModeMetadataOpt
      .flatMap(FormRunnerExternalMode.decryptPrivateModeMetadata(_).toOption)
      .flatMap(_.authorizedOperations)

  protected def isKeepFormSessionAuthorized(xfc: XFormsFunction.Context): Boolean =
    Option(CoreCrossPlatformSupport.externalContext).exists { ec =>
      Authorizer.authorizedWithToken(
        header    = name => xfc.containingDocument.getRequestHeaders.collectFirst { case (k, v) if k.equalsIgnoreCase(name) => v.toArray },
        attribute = name => Option(ec.getWebAppContext).flatMap(_.attributes.get(name))
      )
    }

  private lazy val controlNameCompletionsProviderOpt: Option[ControlNameCompletionsProvider] = {
    import scala.jdk.CollectionConverters.*
    java.util.ServiceLoader.load(classOf[ControlNameCompletionsProvider], getClass.getClassLoader).iterator().asScala.nextOption()
  }

  //@XPathFunction
  def controlNameCompletionsJson(text: String, limit: Int, updates: String): String =
    controlNameCompletionsProviderOpt.map(_.controlNameCompletionsJson(text, limit, updates)).getOrElse("[]")

  override def refreshFormContentHashIfPresent(doc: DocumentNodeInfoType): Unit =
    for {
      metadataElem    <- FormRunner.metadataInstanceRootOpt(doc)
      contentHashNode <- (metadataElem / FormDefinitionHash.ContentHashElementName).headOption
      nodeWrapper     <- contentHashNode match { case nw: NodeWrapper => Some(nw); case _ => None }
      domElem         <- nodeWrapper.getUnderlyingNode match { case e: Element => Some(e); case _ => None }
    } locally {
      domElem.setText(FormDefinitionHash.canonicalFormContentHash(doc))
    }

  //@XPathFunction
  def authoringSummaryHrefOpt(app: String): Option[String] =
    InProgressFormsProvider.providerOpt
      .filter(_.isAuthorized)
      .map(_.summaryHref(Option(app).flatMap(_.trimAllToOpt)))

  //@XPathFunction
  def stripFormDefinitionWhitespace(doc: om.NodeInfo): om.DocumentInfo =
    FormDefinitionWhitespace.stripWhitespaceNode(doc, stripComments = false)

  //@XPathFunction
  def formatFormDefinitionXml(doc: om.NodeInfo, omitXmlDeclaration: Boolean): String =
    FormDefinitionWhitespace.formatXml(doc, omitXmlDeclaration)

  //@XPathFunction
  def isAuthoringPullAvailable: Boolean =
    AuthoringPullProvider.providerOpt.exists(p => p.isAvailable && p.isAuthorized)

  //@XPathFunction
  def authoringPullListServicePathOpt: Option[String] =
    AuthoringPullProvider.providerOpt
      .filter(p => p.isAvailable && p.isAuthorized)
      .map(_.listServicePath)

  //@XPathFunction
  def authoringPullServicePathOpt(app: String, form: String): Option[String] =
    for {
      trimmedApp  <- Option(app).flatMap(_.trimAllToOpt)
      trimmedForm <- Option(form).flatMap(_.trimAllToOpt)
      provider    <- AuthoringPullProvider.providerOpt
      if provider.isAvailable && provider.isAuthorized
    } yield
      provider.pullServicePath(trimmedApp, trimmedForm)

  //@XPathFunction
  def resolveAuthoringPullSummaryAppOpt(summaryDocument: om.NodeInfo): Option[String] =
    for {
      doc      <- Option(summaryDocument)
      provider <- AuthoringPullProvider.providerOpt
      appForm  <- provider.resolveSummaryTargetAppForm(doc)
    } yield
      appForm.app

  //@XPathFunction
  def resolveAuthoringPullSummaryFormOpt(summaryDocument: om.NodeInfo): Option[String] =
    for {
      doc      <- Option(summaryDocument)
      provider <- AuthoringPullProvider.providerOpt
      appForm  <- provider.resolveSummaryTargetAppForm(doc)
    } yield
      appForm.form

  //@XPathFunction
  def canPullAuthoringSummaryDocument(summaryDocument: om.NodeInfo): Boolean =
    Option(summaryDocument).exists { doc =>
      AuthoringPullProvider.providerOpt.exists(p => p.isAvailable && p.isAuthorized && p.canPullSummaryDocument(doc))
    }

  //@XPathFunction
  def hasAnyPublishedFormsForApps(appsSpaceSeparated: String): Boolean = {
    val apps = Option(appsSpaceSeparated).toList.flatMap(_.splitTo[List]()).distinct
    apps.nonEmpty && hasAnyPublishedForms(includeApps = apps, excludeApps = Nil)
  }

  //@XPathFunction
  def landingInitialTab(
    urlTabParam                  : String,
    hasWorkspaceCards            : Boolean,
    hasDemoCards                 : Boolean,
    hasWorkspaceNonPublishedCards: Boolean,
    lang                         : String
  ): String = {
    implicit val propertySet: PropertySet = CoreCrossPlatformSupport.properties

    val defaultTabProp =
      propertySet.getNonBlankString("oxf.fr.landing.default-tab").getOrElse("auto")

    resolveLandingInitialTab(
      urlTabParamOpt      = Option(urlTabParam),
      defaultTabProperty  = defaultTabProp,
      hasWorkspaceCards   = hasWorkspaceCards,
      hasDemoCards        = hasDemoCards,
      hasWorkspaceContent =
        hasWorkspaceNonPublishedCards ||
        hasAnyWorkspacePublishedOrInProgressForms(Option(lang).flatMap(_.trimAllToOpt).getOrElse("en"))
    )
  }

  def resolveLandingInitialTab(
    urlTabParamOpt     : Option[String],
    defaultTabProperty : String,
    hasWorkspaceCards  : Boolean,
    hasDemoCards       : Boolean,
    hasWorkspaceContent: => Boolean
  ): String =
    if (! hasWorkspaceCards && hasDemoCards) {
      "demos"
    } else if (! hasDemoCards) {
      "workspace"
    } else {
      val explicitParamOpt =
        urlTabParamOpt
          .flatMap(_.trimAllToOpt)
          .map(_.toLowerCase)
          .filter(t => t == "workspace" || t == "demos")

      explicitParamOpt.getOrElse {
        Option(defaultTabProperty).flatMap(_.trimAllToOpt).map(_.toLowerCase) match {
          case Some("demos")     => "demos"
          case Some("workspace") => "workspace"
          case _                 => if (hasWorkspaceContent) "workspace" else "demos"
        }
      }
    }

  private object Private {

    val DemoApps = Set("orbeon-demos", "orbeon-features")

    def hasAnyWorkspacePublishedOrInProgressForms(lang: String): Boolean =
      try {
        implicit val propertySet   : PropertySet      = CoreCrossPlatformSupport.properties
        implicit val indentedLogger: IndentedLogger   = RelationalUtils.newIndentedLogger
        implicit val params        : FormRunnerParams = FormRunnerParams(AppForm("*", "*"), "landing")

        val workspacePublishedCards =
          FormRunner.landingCards.toList.flatMap(_._1).collect {
            case c: LandingCard.PublishedForms if ! c.app.exists(DemoApps) => c
          }

        workspacePublishedCards.exists { card =>
          hasAnyPublishedForms(
            includeApps = card.app.toList,
            excludeApps = card.excludeApps
          ) || (
            card.includeInProgress &&
            InProgressFormsProvider.providerOpt.exists(
              _.hasAnyInProgressForms(
                appOpt           = card.app,
                excludeApps      = card.excludeApps.toSet,
                includeLibraries = false,
                lang             = lang
              )
            )
          )
        }
      } catch {
        case NonFatal(_) =>
          true
      }

    def hasAnyPublishedForms(
      includeApps: Seq[String],
      excludeApps: Seq[String]
    ): Boolean =
      try {
        implicit val propertySet    : PropertySet     = CoreCrossPlatformSupport.properties
        implicit val externalContext: ExternalContext = CoreCrossPlatformSupport.externalContext
        implicit val indentedLogger : IndentedLogger  = RelationalUtils.newIndentedLogger

        if (FormRunnerHome.remoteServers.nonEmpty) {
          true
        } else if (includeApps.nonEmpty) {
          val appsByProvider =
            includeApps.distinct
              .flatMap { app =>
                FormRunnerPersistence
                  .getProviders(Some(app), None, FormOrData.Form)
                  .filterNot(_ == RelationalUtils.ResourceProvider)
                  .map(_ -> app)
              }
              .groupMap(_._1)(_._2)

          appsByProvider.exists { case (providerName, providerApps) =>
            checkRelationalProviderHasForms(
              providerName = providerName,
              includeApps  = providerApps,
              excludeApps  = Nil
            )
          }
        } else {
          val providers =
            FormRunnerPersistence
              .getProviders(None, None, FormOrData.Form)
              .filterNot(_ == RelationalUtils.ResourceProvider)
              .distinct

          providers.exists { providerName =>
            checkRelationalProviderHasForms(
              providerName = providerName,
              includeApps  = Nil,
              excludeApps  = excludeApps
            )
          }
        }
      } catch {
        case NonFatal(_) =>
          true
      }

    def checkRelationalProviderHasForms(
      providerName: String,
      includeApps : Seq[String],
      excludeApps : Seq[String]
    )(implicit
      propertySet    : PropertySet,
      externalContext: ExternalContext,
      indentedLogger : IndentedLogger
    ): Boolean = {
      val (providerURI, providerHeaders) = FormRunnerPersistence.getPersistenceURLHeadersFromProvider(providerName)
      val normalizedProviderURI          = providerURI.dropTrailingSlash
      val datasourceNameOpt              = providerHeaders.collectFirst { case (k, v) if k.equalsIgnoreCase("orbeon-datasource") => v }
      (Provider.withNameOption(providerName), datasourceNameOpt) match {
        case (Some(relationalProvider), Some(datasourceName)) if normalizedProviderURI == s"/fr/service/${relationalProvider.entryName}" =>
          FormLogic.hasAnyForms(
            provider          = relationalProvider,
            includeApps       = includeApps,
            excludeApps       = excludeApps,
            excludeLibrary    = true,
            datasourceNameOpt = Some(datasourceName)
          )
        case _ =>
          true // External or custom provider: keep tab available rather than hiding prematurely
      }
    }
  }
}
