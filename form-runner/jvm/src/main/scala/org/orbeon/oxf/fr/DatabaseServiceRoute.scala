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

import org.log4s.Logger
import org.orbeon.datatypes.MaximumSize
import org.orbeon.dom.{Document, Element, Namespace, QName}
import org.orbeon.oxf.controller.XmlNativeRoute
import org.orbeon.oxf.externalcontext.{ExternalContext, LocalRequest}
import org.orbeon.oxf.http.{HttpStatusCodeException, StatusCode}
import org.orbeon.oxf.pipeline.api.PipelineContext
import org.orbeon.oxf.processor.ProcessorImpl
import org.orbeon.oxf.processor.generator.DOMGenerator
import org.orbeon.oxf.processor.sql.SQLProcessor
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, LoggerFactory, PipelineUtils}
import org.orbeon.oxf.xml.XMLConstants

import scala.util.control.NonFatal


/**
 * Internal Form Runner route handling `POST /fr/service/custom/orbeon/database`.
 * Enforces per-form database service enablement and datasource allowlisting using unspoofable
 * in-JVM Form Runner caller context before delegating execution to `SQLProcessor`.
 */
object DatabaseServiceRoute extends XmlNativeRoute {

  import Private.*

  def process()(implicit pc: PipelineContext, ec: ExternalContext): Unit = {

    val callerAppFormOpt = resolveCallerAppFormOpt(ec)

    if (callerAppFormOpt.isEmpty) {
      logger.warn(s"Denying database service call: ${FormRunnerDatabaseServiceAccess.DenialReason.MissingCallerContext.logMessage}")
      throw HttpStatusCodeException(StatusCode.Forbidden)
    }

    val requestDoc =
      try
        readRequestBodyAsDomDocument(MaximumSize.UnlimitedSize)
      catch {
        case NonFatal(t) =>
          logger.warn(s"Rejecting database service call with malformed XML body: ${t.getMessage}")
          throw HttpStatusCodeException(StatusCode.BadRequest)
      }

    val (rawDatasource, queryElem, extraNamespaces) =
      extractConfigParts(requestDoc) match {
        case Right(parts) =>
          parts
        case Left(errorMsg) =>
          logger.warn(s"Rejecting database service call: $errorMsg")
          throw HttpStatusCodeException(StatusCode.BadRequest)
      }

    val propertySet = CoreCrossPlatformSupport.properties

    val allowedDatasource =
      FormRunnerDatabaseServiceAccess.authorize(
        appFormOpt    = callerAppFormOpt,
        rawDatasource = rawDatasource,
        propertySet   = propertySet
      ) match {
        case Right(ds) =>
          ds
        case Left(reason) =>
          logger.warn(s"Denying database service call: ${reason.logMessage}")
          throw HttpStatusCodeException(StatusCode.Forbidden)
      }

    val callerAppForm = callerAppFormOpt.get

    FormRunnerDatabaseServiceAccess.validateSqlQuery(
      appForm     = callerAppForm,
      datasource  = allowedDatasource,
      queryElem   = queryElem,
      propertySet = propertySet
    ) match {
      case Right(()) =>
      case Left(errorMsg) =>
        logger.warn(s"Denying database service call: $errorMsg")
        throw HttpStatusCodeException(StatusCode.Forbidden)
    }

    val sqlConfigDoc = buildSqlConfigDocument(allowedDatasource, queryElem, extraNamespaces)

    val configGenerator = new DOMGenerator(
      sqlConfigDoc,
      "database-service-config",
      DOMGenerator.ZeroValidity,
      DOMGenerator.DefaultContext
    )
    val dataGenerator = new DOMGenerator(
      buildNullDataDocument(),
      "database-service-data",
      DOMGenerator.ZeroValidity,
      DOMGenerator.DefaultContext
    )

    val sqlProcessor = new SQLProcessor
    PipelineUtils.connect(configGenerator, ProcessorImpl.OUTPUT_DATA, sqlProcessor, ProcessorImpl.INPUT_CONFIG)
    PipelineUtils.connect(dataGenerator,   ProcessorImpl.OUTPUT_DATA, sqlProcessor, ProcessorImpl.INPUT_DATA)

    sqlProcessor.reset(pc)
    val output = sqlProcessor.createOutput(ProcessorImpl.OUTPUT_DATA)
    output.read(pc, getResponseXmlReceiverSetContentType)
  }

  private object Private {

    val logger: Logger = LoggerFactory.createLogger("org.orbeon.fr.database-service")

    val SqlNs        : Namespace = Namespace("sql", SQLProcessor.SQL_NAMESPACE_URI)
    val XsNs         : Namespace = Namespace(XMLConstants.XSD_PREFIX, XMLConstants.XSD_URI)
    val XsiNs        : Namespace = Namespace(XMLConstants.XSI_PREFIX, XMLConstants.XSI_URI)

    val SqlConfigQName      : QName = QName("config",       SqlNs)
    val SqlConnectionQName  : QName = QName("connection",   SqlNs)
    val SqlDatasourceQName  : QName = QName("datasource",   SqlNs)
    val SqlExecuteQName     : QName = QName("execute",      SqlNs)
    val SqlQueryQName       : QName = QName("query",        SqlNs)
    val SqlResultSetQName   : QName = QName("result-set",   SqlNs)
    val SqlRowIteratorQName : QName = QName("row-iterator", SqlNs)
    val SqlGetColumnsQName  : QName = QName("get-columns",  SqlNs)

    def resolveCallerAppFormOpt(ec: ExternalContext): Option[AppForm] =
      FormRunnerConnectionContextProvider.currentAppFormOpt
        .filter(_.isSpecificAppForm)
        .orElse {
          if (ec.getRequest.isInstanceOf[LocalRequest])
            FormRunnerParamsOpt().map(_.appForm).filter(_.isSpecificAppForm)
          else
            None
        }

    def extractConfigParts(doc: Document): Either[String, (String, Element, List[Namespace])] = {
      val root = doc.getRootElement
      if (root eq null) {
        Left("empty request document")
      } else {
        val datasources = root.elements(SqlDatasourceQName).toList
        val queries     = root.elements(SqlQueryQName).toList
        if (datasources.size != 1)
          Left(s"expected exactly one `sql:datasource` element, found ${datasources.size}")
        else if (queries.size != 1)
          Left(s"expected exactly one `sql:query` element, found ${queries.size}")
        else {
          val extraNamespaces =
            root.declaredNamespacesIterator.toList.filter(ns =>
              ns.prefix.nonEmpty && ns.prefix != "sql" && ns.prefix != "xs"
            )
          Right((datasources.head.getStringValue.trimAllToEmpty, queries.head, extraNamespaces))
        }
      }
    }

    def buildSqlConfigDocument(
      datasource     : String,
      queryElem      : Element,
      extraNamespaces: List[Namespace]
    ): Document = {
      val configElem = Element(SqlConfigQName)
      configElem.add(SqlNs)
      configElem.add(XsNs)
      extraNamespaces.foreach(configElem.add)

      val responseElem    = Element("response")
      val connectionElem  = Element(SqlConnectionQName)
      val datasourceElem  = Element(SqlDatasourceQName)
      datasourceElem.setText(datasource)

      val executeElem     = Element(SqlExecuteQName)
      val copiedQueryElem = queryElem.createCopy
      val resultSetElem   = Element(SqlResultSetQName)
      val rowIterElem     = Element(SqlRowIteratorQName)
      val rowElem         = Element("row")
      val getColumnsElem  = Element(SqlGetColumnsQName)
      getColumnsElem.addAttribute("format", "xml")

      rowElem.add(getColumnsElem)
      rowIterElem.add(rowElem)
      resultSetElem.add(rowIterElem)

      executeElem.add(copiedQueryElem)
      executeElem.add(resultSetElem)

      connectionElem.add(datasourceElem)
      connectionElem.add(executeElem)

      responseElem.add(connectionElem)
      configElem.add(responseElem)

      Document(configElem)
    }

    def buildNullDataDocument(): Document = {
      val nullElem = Element("null")
      nullElem.add(XsiNs)
      nullElem.addAttribute(QName("nil", XsiNs), "true")
      Document(nullElem)
    }
  }
}
