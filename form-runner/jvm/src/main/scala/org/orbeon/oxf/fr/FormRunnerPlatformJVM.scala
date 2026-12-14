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
  def hasAnyPublishedFormsForApps(appsSpaceSeparated: String): Boolean = {
    val apps = Option(appsSpaceSeparated).toList.flatMap(_.splitTo[List]()).distinct
    if (apps.isEmpty) {
      false
    } else {
      try {
        implicit val propertySet    : PropertySet     = CoreCrossPlatformSupport.properties
        implicit val externalContext: ExternalContext = CoreCrossPlatformSupport.externalContext
        implicit val indentedLogger : IndentedLogger  = RelationalUtils.newIndentedLogger

        if (FormRunnerHome.remoteServers.nonEmpty) {
          true
        } else {
          val appsByProvider =
            apps
              .flatMap { app =>
                FormRunnerPersistence
                  .getProviders(Some(app), None, FormOrData.Form)
                  .filterNot(_ == RelationalUtils.ResourceProvider)
                  .map(_ -> app)
              }
              .groupMap(_._1)(_._2)

          appsByProvider.exists { case (providerName, providerApps) =>
            val (providerURI, providerHeaders) = FormRunnerPersistence.getPersistenceURLHeadersFromProvider(providerName)
            val normalizedProviderURI          = providerURI.dropTrailingSlash
            val datasourceNameOpt              = providerHeaders.collectFirst { case (k, v) if k.equalsIgnoreCase("orbeon-datasource") => v }
            (Provider.withNameOption(providerName), datasourceNameOpt) match {
              case (Some(relationalProvider), Some(datasourceName)) if normalizedProviderURI == s"/fr/service/${relationalProvider.entryName}" =>
                FormLogic.hasAnyFormsForApps(relationalProvider, providerApps, Some(datasourceName))
              case _ =>
                true // External or custom provider: keep tab available rather than hiding prematurely
            }
          }
        }
      } catch {
        case NonFatal(_) =>
          true
      }
    }
  }
}
