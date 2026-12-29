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

import org.orbeon.oxf.fb.XMLNames.{FB, FBInstanceTest, FBSubmissionTest}
import org.orbeon.oxf.fr.FormRunnerDatabaseServiceAccess.DatabaseServicePolicy
import org.orbeon.oxf.fr.XMLNames.{FR, XFInstanceTest}
import org.orbeon.oxf.fr.process.ProcessEditorUI
import org.orbeon.oxf.util.MarkupUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.XPath
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xml.TransformerUtils
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.{XFormsCrossPlatformSupport, XFormsNames}

import scala.util.Try


object ServiceEditorUI {

  import Private.*

  val HttpServiceClass     = "fr-service"
  val DatabaseServiceClass = "fr-database-service"

  def deletedServicesInUseXml(
    inDoc               : NodeInfo,
    serviceClass        : String,
    submissionsRootElem : NodeInfo
  ): NodeInfo = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext(inDoc)

    val existingNames =
      findServiceSubmissions(ctx.modelElem, serviceClass)
        .map(_.id.stripSuffix("-submission"))

    val retainedOrNewNames =
      Option(submissionsRootElem)
        .toList
        .flatMap(root => (root / "submission").toList)
        .flatMap { sub =>
          val initOpt = (sub / "initial-name").headOption.flatMap(_.stringValue.trimAllToOpt)
          val newOpt  = (sub / "name").headOption.flatMap(_.stringValue.trimAllToOpt)
          initOpt.toList ++ newOpt.toList
        }
        .toSet

    val itemsXml =
      existingNames
        .filterNot(retainedOrNewNames)
        .flatMap { deletedName =>
          val count = FormBuilderXPathApi.countImpactedActions(inDoc, deletedName)
          Option.when(count > 0)(
            s"""<service name="${deletedName.escapeXmlForAttribute}" impacted-actions="$count"/>"""
          )
        }
        .mkString

    ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(s"<deleted-services>$itemsXml</deleted-services>")
  }

  def newHttpServiceTemplateXml(): NodeInfo =
    ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(emptyHttpServiceSubmissionXml)

  def loadHttpServicesXml(inDoc: NodeInfo, isReadonlyMode: Boolean): NodeInfo = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext(inDoc)

    val existingSubmissions = findServiceSubmissions(ctx.modelElem, HttpServiceClass)
    val submissionsXml =
      if (existingSubmissions.isEmpty) {
        if (isReadonlyMode) "" else emptyHttpServiceSubmissionXml
      } else {
        existingSubmissions.map(sub => deserializeHttpSubmissionXml(ctx.modelElem, sub)).mkString
      }

    ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
      s"""<submissions xmlns:fr="$FR">$submissionsXml</submissions>"""
    )
  }

  def saveHttpServices(inDoc: NodeInfo, submissionsRootElem: NodeInfo): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext(inDoc)

    val entries =
      Option(submissionsRootElem)
        .toList
        .flatMap(root => (root / "submission").toList)
        .filter(sub => (sub / "name").headOption.exists(_.stringValue.nonAllBlank))

    val renames = collectRenames(entries)
    FormBuilder.renameServicesReferences(renames)

    val existingSubmissions = findServiceSubmissions(ctx.modelElem, HttpServiceClass)
    val classesBySubId =
      existingSubmissions.map(s => s.id -> s.attValueOpt("class").filter(_.nonAllBlank).getOrElse(HttpServiceClass)).toMap

    val existingInstances = findServiceInstances(ctx.modelElem, HttpServiceClass, existingSubmissions)

    val newPairNodes =
      entries.flatMap { sub =>
        val name     = (sub / "name").stringValue.trim
        val subId    = s"$name-submission"
        val subClass = classesBySubId.getOrElse(subId, HttpServiceClass)
        serializeHttpServicePair(sub, name, subClass)
      }

    replaceServiceNodes(ctx.modelElem, existingInstances, existingSubmissions, newPairNodes)
  }

  def newDatabaseServiceTemplateXml(): NodeInfo =
    newDatabaseServiceTemplateXml("")

  def newDatabaseServiceTemplateXml(defaultDatasource: String): NodeInfo =
    ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(emptyDatabaseServiceSubmissionXml(defaultDatasource))

  def databaseServicePolicyXml(policy: DatabaseServicePolicy): NodeInfo = {
    val datasourcesXml =
      policy.specificDatasourceNames
        .map(ds => s"<datasource>${ds.escapeXmlMinimal}</datasource>")
        .mkString
    ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(
      s"""<database-service-policy enabled="${policy.enabled}" mode="${policy.authoringMode.entryName}">$datasourcesXml</database-service-policy>"""
    )
  }

  def extractDatabaseServiceDatasourceOpt(modelElem: NodeInfo, serviceName: String): Option[String] = {
    val instBodyStrOpt =
      ((modelElem / FBInstanceTest) ++ (modelElem / XFInstanceTest))
        .find(_.id == s"$serviceName-instance")
        .flatMap(i => (i / *).headOption)
        .map(_.stringValue)

    instBodyStrOpt.flatMap(parseXmlOpt).flatMap { sqlConfig =>
      (sqlConfig / (SQL -> "datasource")).headOption.map(_.stringValue.trimAllToEmpty)
    }
  }

  def loadDatabaseServicesXml(inDoc: NodeInfo, isReadonlyMode: Boolean): NodeInfo =
    loadDatabaseServicesXml(inDoc, isReadonlyMode, defaultDatasource = "", allowEmptyNew = true)

  def loadDatabaseServicesXml(
    inDoc            : NodeInfo,
    isReadonlyMode   : Boolean,
    defaultDatasource: String,
    allowEmptyNew    : Boolean
  ): NodeInfo = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext(inDoc)

    val existingSubmissions = findServiceSubmissions(ctx.modelElem, DatabaseServiceClass)
    val submissionsXml =
      if (existingSubmissions.isEmpty) {
        if (isReadonlyMode || ! allowEmptyNew) "" else emptyDatabaseServiceSubmissionXml(defaultDatasource)
      } else {
        existingSubmissions.map(sub => deserializeDatabaseSubmissionXml(ctx.modelElem, sub)).mkString
      }

    ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(s"<submissions>$submissionsXml</submissions>")
  }

  def saveDatabaseServices(inDoc: NodeInfo, submissionsRootElem: NodeInfo): Unit = {
    implicit val ctx: FormBuilderDocContext = FormBuilderDocContext(inDoc)

    val entries =
      Option(submissionsRootElem)
        .toList
        .flatMap(root => (root / "submission").toList)
        .filter(sub => (sub / "name").headOption.exists(_.stringValue.nonAllBlank))

    val renames = collectRenames(entries)
    FormBuilder.renameServicesReferences(renames)

    val existingSubmissions = findServiceSubmissions(ctx.modelElem, DatabaseServiceClass)
    val existingInstances   = findServiceInstances(ctx.modelElem, DatabaseServiceClass, existingSubmissions)

    val newPairNodes =
      entries.flatMap { sub =>
        val name = (sub / "name").stringValue.trim
        serializeDatabaseServicePair(sub, name)
      }

    replaceServiceNodes(ctx.modelElem, existingInstances, existingSubmissions, newPairNodes)
  }

  private object Private {

    val XF     = XFormsNames.XFORMS_NAMESPACE_URI
    val XXF    = XFormsNames.XXFORMS_NAMESPACE_URI
    val SQL    = "http://orbeon.org/oxf/xml/sql"
    val XS_URI = "http://www.w3.org/2001/XMLSchema"

    val DefaultSqlQuery: String =
      """SELECT * FROM customers
        |WHERE first_name = <sql:param type="xs:string" select=""/>""".stripMargin

    def emptyResponseXml: String =
      """<response><error-type/><resource-uri/><status-code/><headers/><body><original/><json/><xml/></body></response>"""

    def emptyHttpServiceSubmissionXml: String =
      s"""<submission>
         |  <name/>
         |  <initial-name/>
         |  <request>
         |    <method>get</method>
         |    <serialization>application/xml</serialization>
         |    <resource/>
         |    <is-soap>false</is-soap>
         |    <soap-action/>
         |    <is-auth>false</is-auth>
         |    <username/>
         |    <password-type>password</password-type>
         |    <password/>
         |    <password-secret/>
         |    <mediatype/>
         |    <body/>
         |    <params/>
         |    <headers/>
         |    <is-binary-response>false</is-binary-response>
         |  </request>
         |  $emptyResponseXml
         |</submission>""".stripMargin

    def emptyDatabaseServiceSubmissionXml(defaultDatasource: String): String =
      s"""<submission>
         |  <name/>
         |  <initial-name/>
         |  <datasource>${Option(defaultDatasource).map(_.trimAllToEmpty).getOrElse("").escapeXmlMinimal}</datasource>
         |  <query>${DefaultSqlQuery.escapeXmlMinimal}</query>
         |  <query-xml/>
         |</submission>""".stripMargin

    def hasClass(elem: NodeInfo, cls: String): Boolean =
      elem.attValueOpt("class").exists(_.splitTo[List]().contains(cls))

    def findServiceSubmissions(modelElem: NodeInfo, serviceClass: String): List[NodeInfo] =
      (modelElem / FBSubmissionTest)
        .filter(s => s.id.endsWith("-submission") && hasClass(s, serviceClass))
        .toList

    def findServiceInstances(
      modelElem   : NodeInfo,
      serviceClass: String,
      submissions : List[NodeInfo]
    ): List[NodeInfo] = {
      val pairedInstanceIds = submissions.map(s => s"${s.id.stripSuffix("-submission")}-instance").toSet
      (modelElem / FBInstanceTest)
        .filter(i => (i.id.endsWith("-instance") && hasClass(i, serviceClass)) || pairedInstanceIds(i.id))
        .toList
    }

    def collectRenames(entries: List[NodeInfo]): Map[String, String] =
      entries.flatMap { sub =>
        for {
          initName <- (sub / "initial-name").headOption.flatMap(_.stringValue.trimAllToOpt)
          newName  <- (sub / "name").headOption.flatMap(_.stringValue.trimAllToOpt)
          if initName != newName
        } yield initName -> newName
      }.toMap

    def replaceServiceNodes(
      modelElem           : NodeInfo,
      existingInstances   : List[NodeInfo],
      existingSubmissions : List[NodeInfo],
      newNodes            : List[NodeInfo]
    ): Unit = {
      if (newNodes.nonEmpty) {
        val anchorOpt =
          existingSubmissions.lastOption
            .orElse((modelElem / FBSubmissionTest).lastOption)
            .orElse((modelElem / XFInstanceTest).lastOption)
            .orElse((modelElem / *).lastOption)

        anchorOpt match {
          case Some(anchor) => XFormsAPI.insert(into = List(modelElem), after = List(anchor), origin = newNodes)
          case None         => XFormsAPI.insert(into = List(modelElem), origin = newNodes)
        }
      }

      val toDelete = existingInstances ++ existingSubmissions
      if (toDelete.nonEmpty)
        XFormsAPI.delete(toDelete)
    }

    def parseXmlOpt(rawXml: String): Option[NodeInfo] =
      rawXml.trimAllToOpt.flatMap { trimmed =>
        Try {
          val doc = XFormsCrossPlatformSupport.stringToTinyTree(
            XPath.GlobalConfiguration,
            trimmed,
            handleXInclude = false,
            handleLexical  = false
          )
          doc.rootElement
        }.toOption
      }

    def deserializeHttpSubmissionXml(modelElem: NodeInfo, sub: NodeInfo): String = {
      val name           = sub.id.stripSuffix("-submission")
      val method         = sub.attValueOpt("method").flatMap(_.trimAllToOpt).getOrElse("get")
      val serialization  = sub.attValueOpt("serialization").flatMap(_.trimAllToOpt).getOrElse("application/xml")
      val resource       = sub.attValueOpt("resource").getOrElse("")
      val hasRequestBody = ! (method == "get" || method == "delete")

      val instBodyStr =
        (modelElem / FBInstanceTest)
          .find(_.id == s"$name-instance")
          .flatMap(i => (i / *).headOption)
          .map(_.stringValue)
          .getOrElse("")

      val (paramsXml, bodyText) =
        if (! hasRequestBody) {
          val pXml =
            parseXmlOpt(instBodyStr)
              .toList
              .flatMap(root => (root / "param").toList)
              .map { p =>
                val pName = p.attValueOpt("name").getOrElse("")
                val pVal  = p.stringValue
                s"""<param name="${pName.escapeXmlForAttribute}" value="${pVal.escapeXmlForAttribute}"/>"""
              }
              .mkString
          (pXml, "")
        } else {
          ("", instBodyStr)
        }

      val mediatypeAttr = sub.attValueOpt("mediatype").getOrElse("")
      val isSoap        = mediatypeAttr.contains("application/soap+xml")
      val soapAction =
        if (isSoap)
          mediatypeAttr
            .split(';')
            .iterator
            .map(_.trim)
            .find(_.startsWith("action="))
            .map(_.stripPrefix("action=").trim)
            .getOrElse("")
        else
          ""

      val usernameOpt  = sub.attValueOpt(XFormsNames.XXFORMS_USERNAME_QNAME)
      val passwordOpt  = sub.attValueOpt(XFormsNames.XXFORMS_PASSWORD_QNAME)
      val isAuth       = usernameOpt.isDefined || passwordOpt.isDefined
      val username     = usernameOpt.getOrElse("")
      val rawPassword  = passwordOpt.getOrElse("")
      val isSecretPass = FormBuilderXPathApi.isSecretAvtExpression(rawPassword)
      val passwordType = if (isSecretPass) "secret" else "password"
      val password     = if (isSecretPass) "" else rawPassword
      val passwordSec  = if (isSecretPass) FormBuilderXPathApi.parseSecretAvtName(rawPassword) else ""
      val isBinaryResp = sub.attValueOpt("replace").contains("xxf:binary")

      val headersXml =
        (sub / (XF -> "header")).map { h =>
          val hName       = (h / (XF -> "name")).stringValue
          val valElemOpt  = (h / (XF -> "value")).headOption
          val exprAttrOpt = valElemOpt.flatMap(_.attValueOpt("value"))
          val isSecretHdr = exprAttrOpt.exists(FormBuilderXPathApi.isSecretHeaderExpression)
          val hdrType     = if (isSecretHdr) "secret" else if (exprAttrOpt.isDefined) "formula" else "text"
          val hdrTextVal  = if (hdrType == "text") valElemOpt.map(_.stringValue).getOrElse("") else ""
          val hdrFormula  = if (hdrType == "formula") exprAttrOpt.getOrElse("") else ""
          val hdrSecName  = if (isSecretHdr) FormBuilderXPathApi.parseSecretHeaderName(exprAttrOpt.get) else ""
          val hdrSecFmt   = if (isSecretHdr) FormBuilderXPathApi.parseSecretHeaderFormat(exprAttrOpt.get) else "raw"

          s"""<header name="${hName.escapeXmlForAttribute}" type="$hdrType" value="${hdrTextVal.escapeXmlForAttribute}" formula="${hdrFormula.escapeXmlForAttribute}" secret-name="${hdrSecName.escapeXmlForAttribute}" secret-format="${hdrSecFmt.escapeXmlForAttribute}"/>"""
        }.mkString

      val frParamsXml =
        (sub / (FR -> "param")).map(serializeSimpleFrParam).mkString

      s"""<submission>
         |  <name>${name.escapeXmlMinimal}</name>
         |  <initial-name>${name.escapeXmlMinimal}</initial-name>
         |  <request>
         |    $frParamsXml
         |    <method>${method.escapeXmlMinimal}</method>
         |    <serialization>${serialization.escapeXmlMinimal}</serialization>
         |    <resource>${resource.escapeXmlMinimal}</resource>
         |    <is-soap>$isSoap</is-soap>
         |    <soap-action>${soapAction.escapeXmlMinimal}</soap-action>
         |    <is-auth>$isAuth</is-auth>
         |    <username>${username.escapeXmlMinimal}</username>
         |    <password-type>$passwordType</password-type>
         |    <password>${password.escapeXmlMinimal}</password>
         |    <password-secret>${passwordSec.escapeXmlMinimal}</password-secret>
         |    <mediatype/>
         |    <body>${bodyText.escapeXmlMinimal}</body>
         |    <params>$paramsXml</params>
         |    <headers>$headersXml</headers>
         |    <is-binary-response>$isBinaryResp</is-binary-response>
         |  </request>
         |  $emptyResponseXml
         |</submission>""".stripMargin
    }

    def serializeSimpleFrParam(paramElem: NodeInfo): String = {
      val attrs =
        (paramElem /@ @*)
          .filterNot(_.namespaceURI == "http://www.w3.org/2000/xmlns/")
          .map(a => s"""${a.localname}="${a.stringValue.escapeXmlForAttribute}"""")
          .mkString(" ")
      val attrsPart = if (attrs.isEmpty) "" else s" $attrs"
      val children =
        (paramElem / *).map { child =>
          val cPrefix = if (child.namespaceURI == FR) "fr:" else ""
          s"<$cPrefix${child.localname}>${child.stringValue.escapeXmlMinimal}</$cPrefix${child.localname}>"
        }.mkString
      if (children.isEmpty && paramElem.stringValue.isEmpty)
        s"<fr:param$attrsPart/>"
      else if (children.nonEmpty)
        s"<fr:param$attrsPart>$children</fr:param>"
      else
        s"<fr:param$attrsPart>${paramElem.stringValue.escapeXmlMinimal}</fr:param>"
    }

    def serializeHttpServicePair(subElem: NodeInfo, name: String, subClass: String): List[NodeInfo] = {
      val reqOpt         = (subElem / "request").headOption
      val method         = reqOpt.flatMap(r => (r / "method").headOption).map(_.stringValue.trim).filter(_.nonEmpty).getOrElse("get")
      val hasRequestBody = ! (method == "get" || method == "delete")
      val serialization  = reqOpt.flatMap(r => (r / "serialization").headOption).map(_.stringValue.trim).filter(_.nonEmpty).getOrElse(if (hasRequestBody) "application/xml" else "none")
      val resource       = reqOpt.flatMap(r => (r / "resource").headOption).map(_.stringValue.trim).getOrElse("")
      val mediatype      = reqOpt.flatMap(r => (r / "mediatype").headOption).map(_.stringValue).getOrElse("")
      val isAuth         = reqOpt.flatMap(r => (r / "is-auth").headOption).exists(_.stringValue.trim == "true")
      val username       = reqOpt.flatMap(r => (r / "username").headOption).map(_.stringValue.trim).getOrElse("")
      val passwordType   = reqOpt.flatMap(r => (r / "password-type").headOption).map(_.stringValue.trim).getOrElse("password")
      val password       = reqOpt.flatMap(r => (r / "password").headOption).map(_.stringValue.trim).getOrElse("")
      val passwordSecret = reqOpt.flatMap(r => (r / "password-secret").headOption).map(_.stringValue.trim).getOrElse("")
      val isBinaryResp   = reqOpt.flatMap(r => (r / "is-binary-response").headOption).exists(_.stringValue.trim == "true")

      val serializedInstanceBody =
        if (! hasRequestBody) {
          val params = reqOpt.toList.flatMap(r => (r / "params" / "param").toList)
          if (params.isEmpty) {
            "<params/>"
          } else {
            val items = params.map { p =>
              val pName = p.attValueOpt("name").getOrElse("")
              val pVal  = p.attValueOpt("value").getOrElse("")
              if (pVal.isEmpty)
                s"""    <param name="${pName.escapeXmlForAttribute}"/>"""
              else
                s"""    <param name="${pName.escapeXmlForAttribute}">${pVal.escapeXmlMinimal}</param>"""
            }.mkString("\n")
            s"<params>\n$items\n</params>"
          }
        } else {
          reqOpt.flatMap(r => (r / "body").headOption).map(_.stringValue).getOrElse("")
        }

      val authAttrs =
        if (isAuth) {
          val serializedPwd =
            if (passwordType == "secret")
              FormBuilderXPathApi.formatSecretAvtExpression(passwordSecret)
            else
              password
          s""" xxf:username="${username.escapeXmlForAttribute}" xxf:password="${serializedPwd.escapeXmlForAttribute}""""
        } else {
          ""
        }

      val replaceAttr =
        if (isBinaryResp) """ replace="xxf:binary"""" else ""

      val frParamsXml =
        reqOpt.toList.flatMap(r => (r / (FR -> "param")).toList).map(serializeSimpleFrParam).mkString

      val xfHeadersXml =
        reqOpt.toList.flatMap(r => (r / "headers" / "header").toList).map { h =>
          val hName  = h.attValueOpt("name").getOrElse("")
          val hType  = h.attValueOpt("type").getOrElse("text")
          val valXml =
            hType match {
              case "secret" =>
                val sName = h.attValueOpt("secret-name").getOrElse("")
                val sFmt  = h.attValueOpt("secret-format").getOrElse("raw")
                val expr  = FormBuilderXPathApi.formatSecretHeaderExpression(sName, sFmt)
                s"""<xf:value value="${expr.escapeXmlForAttribute}"/>"""
              case "formula" =>
                val expr = h.attValueOpt("formula").getOrElse("")
                s"""<xf:value value="${expr.escapeXmlForAttribute}"/>"""
              case _ =>
                val textVal = h.attValueOpt("value").getOrElse("")
                if (textVal.isEmpty) "<xf:value/>" else s"<xf:value>${textVal.escapeXmlMinimal}</xf:value>"
            }
          s"<xf:header><xf:name>${hName.escapeXmlMinimal}</xf:name>$valXml</xf:header>"
        }.mkString

      val wrapperXml =
        s"""<wrapper xmlns:fb="$FB" xmlns:xf="$XF" xmlns:xxf="$XXF" xmlns:fr="$FR">
           |  <fb:instance id="${s"$name-instance".escapeXmlForAttribute}" class="$HttpServiceClass" xxf:exclude-result-prefixes="#all"><body>${serializedInstanceBody.escapeXmlMinimal}</body></fb:instance>
           |  <fb:submission id="${s"$name-submission".escapeXmlForAttribute}" class="${subClass.escapeXmlForAttribute}" resource="${resource.escapeXmlForAttribute}" method="${method.escapeXmlForAttribute}" serialization="${serialization.escapeXmlForAttribute}" mediatype="${mediatype.escapeXmlForAttribute}"$authAttrs$replaceAttr>$frParamsXml$xfHeadersXml</fb:submission>
           |</wrapper>""".stripMargin

      (ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(wrapperXml) / *).toList
    }

    def extractInnerXml(elem: NodeInfo): String = {
      val raw = TransformerUtils.tinyTreeToString(elem)
      // Strip outer opening tag `<...>` (handling quoted attributes) and closing tag `</...>`
      var i       = 0
      var inQuote = '\u0000'
      while (i < raw.length) {
        val c = raw.charAt(i)
        if (inQuote != '\u0000') {
          if (c == inQuote) inQuote = '\u0000'
        } else if (c == '"' || c == '\'') {
          inQuote = c
        } else if (c == '>') {
          if (i > 0 && raw.charAt(i - 1) == '/')
            return "" // self-closing empty element
          val afterOpen = raw.substring(i + 1)
          val lastOpen  = afterOpen.lastIndexOf("</")
          return if (lastOpen >= 0) afterOpen.substring(0, lastOpen) else afterOpen
        }
        i += 1
      }
      ""
    }

    def deserializeDatabaseSubmissionXml(modelElem: NodeInfo, sub: NodeInfo): String = {
      val name = sub.id.stripSuffix("-submission")

      val instBodyStr =
        (modelElem / FBInstanceTest)
          .find(_.id == s"$name-instance")
          .flatMap(i => (i / *).headOption)
          .map(_.stringValue)
          .getOrElse("")

      val (datasource, query) =
        parseXmlOpt(instBodyStr) match {
          case Some(sqlConfig) =>
            val ds = (sqlConfig / (SQL -> "datasource")).headOption.map(_.stringValue).getOrElse("")
            val q  = (sqlConfig / (SQL -> "query")).headOption.map(extractInnerXml).getOrElse("")
            (ds, q)
          case None =>
            ("", DefaultSqlQuery)
        }

      s"""<submission>
         |  <name>${name.escapeXmlMinimal}</name>
         |  <initial-name>${name.escapeXmlMinimal}</initial-name>
         |  <datasource>${datasource.escapeXmlMinimal}</datasource>
         |  <query>${query.escapeXmlMinimal}</query>
         |  <query-xml/>
         |</submission>""".stripMargin
    }

    def serializeDatabaseServicePair(subElem: NodeInfo, name: String): List[NodeInfo] = {
      val datasource = (subElem / "datasource").headOption.map(_.stringValue.trim).getOrElse("")
      val rawQuery   = (subElem / "query").headOption.map(_.stringValue).getOrElse("")

      val sqlConfigXml =
        s"""<sql:config xmlns:sql="$SQL">
           |    <sql:datasource>${datasource.escapeXmlMinimal}</sql:datasource>
           |    <sql:query xmlns:xs="$XS_URI">$rawQuery</sql:query>
           |</sql:config>""".stripMargin

      val wrapperXml =
        s"""<wrapper xmlns:fb="$FB" xmlns:xxf="$XXF">
           |  <fb:instance id="${s"$name-instance".escapeXmlForAttribute}" class="$DatabaseServiceClass" xxf:exclude-result-prefixes="#all"><body>${sqlConfigXml.escapeXmlMinimal}</body></fb:instance>
           |  <fb:submission id="${s"$name-submission".escapeXmlForAttribute}" class="$DatabaseServiceClass" resource="/fr/service/custom/orbeon/database" method="post" serialization="application/xml"/>
           |</wrapper>""".stripMargin

      (ProcessEditorUI.xmlStringToMutableNodeInfoRootElem(wrapperXml) / *).toList
    }
  }
}
