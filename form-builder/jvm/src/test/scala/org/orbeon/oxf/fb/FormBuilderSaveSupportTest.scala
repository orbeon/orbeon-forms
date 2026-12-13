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

import cats.syntax.option.*
import io.circe.{Json, parser}
import org.orbeon.connection.StreamedContent
import org.orbeon.dom.Element
import org.orbeon.dom.saxon.{DocumentWrapper, NodeWrapper}
import org.orbeon.fr.FormRunnerPath
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.common.Defaults
import org.orbeon.oxf.externalcontext.ExternalContext.Session
import org.orbeon.oxf.fr.persistence.relational.{Provider, RelationalUtils}
import org.orbeon.oxf.fr.{AppForm, FormRunnerSupport, Version}
import org.orbeon.oxf.http.{Headers, HttpMethod, StatusCode}
import org.orbeon.oxf.processor.ProcessorUtils
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, TestHttpClient}
import org.orbeon.oxf.util.ContentTypes.XmlContentType
import org.orbeon.oxf.util.{ContentTypes, IndentedLogger, XPath}
import org.orbeon.oxf.xml.XMLConstants.XS_STRING_QNAME
import org.orbeon.oxf.xml.dom.Converter.ScalaElemConverterOps
import org.orbeon.oxf.xml.dom.Extensions.*
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.Namespaces.XXF
import org.orbeon.xforms.XFormsCrossPlatformSupport
import org.scalatest.funspec.AnyFunSpecLike

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.sql.{Connection, Timestamp}


class FormBuilderSaveSupportTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  private implicit val indentedLogger: IndentedLogger = RelationalUtils.newIndentedLogger

  private val SampleFormUrl = "oxf:/org/orbeon/oxf/fb/template-with-sections-repeats.xhtml"

  private def buildSampleFormBytes(app: String, form: String): Array[Byte] = {
    val doc        = org.orbeon.dom.Document(ProcessorUtils.createDocumentFromURL(SampleFormUrl, null).getRootElement.createCopy)
    val docWrapper = new DocumentWrapper(doc, null, XPath.GlobalConfiguration)
    (docWrapper.rootElement descendant "application-name").head.asInstanceOf[NodeWrapper].getUnderlyingNode.asInstanceOf[Element].setText(app)
    (docWrapper.rootElement descendant "form-name")       .head.asInstanceOf[NodeWrapper].getUnderlyingNode.asInstanceOf[Element].setText(form)
    doc.getRootElement.serializeToString().getBytes(StandardCharsets.UTF_8)
  }

  private def saveInitialFormInSqlite(documentId: String, formBytes: Array[Byte], attributes: Map[String, AnyRef]): Unit = {
    val (_, response, _, _) =
      TestHttpClient.connect(
        url        = s"/fr/service/persistence/crud/orbeon/builder/data/$documentId/data.xml",
        method     = HttpMethod.PUT,
        headers    = Map(
          Headers.ContentType                 -> List(ContentTypes.XmlContentType),
          Version.OrbeonFormDefinitionVersion -> List("1")
        ),
        content    = Some(StreamedContent.fromBytes(formBytes, Some(ContentTypes.XmlContentType))),
        attributes = attributes
      )
    try {
      assert(response.statusCode == StatusCode.Created)
    } finally {
      response.disconnect()
    }
  }

  private def countFormDataRowsAndMaxModified(connection: Connection, documentId: String): (Int, Timestamp) =
    useAndClose(
      connection.prepareStatement(
        "SELECT COUNT(*), MAX(last_modified_time) FROM orbeon_form_data WHERE app = 'orbeon' AND form = 'builder' AND document_id = ? AND draft = 'N'"
      )
    ) { ps =>
      ps.setString(1, documentId)
      useAndClose(ps.executeQuery()) { rs =>
        assert(rs.next())
        (rs.getInt(1), rs.getTimestamp(2))
      }
    }

  private def sendRpc(
    formSessionId: String,
    seq          : Int,
    path         : String,
    argsJson     : Json,
    sessionOpt   : Option[Session],
    attributes   : Map[String, AnyRef]
  ): Json = {
    val reqDoc =
      <xxf:event-request xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
        <xxf:uuid>{formSessionId}</xxf:uuid>
        <xxf:sequence>{seq}</xxf:sequence>
        <xxf:action>
          <xxf:event name="fb-rpc-request" source-control-id="#document">
            <xxf:property name="id">{seq}</xxf:property>
            <xxf:property name="path">{path}</xxf:property>
            <xxf:property name="args">{argsJson.noSpaces}</xxf:property>
          </xxf:event>
        </xxf:action>
      </xxf:event-request>.toDocument

    val reqBytes =
      XFormsCrossPlatformSupport.serializeToByteArray(
        document           = reqDoc,
        method             = "xml",
        encoding           = Defaults.DefaultEncodingForModernUse,
        versionOpt         = None,
        indent             = false,
        omitXmlDeclaration = false,
        standaloneOpt      = None
      )

    val (_, response, _, _) =
      TestHttpClient.connect(
        url             = "/xforms-server",
        method          = HttpMethod.POST,
        headers         = Map.empty,
        content         = Some(StreamedContent.fromBytes(reqBytes, XmlContentType.some)),
        providedSession = sessionOpt,
        attributes      = attributes
      )

    assert(response.statusCode == StatusCode.Ok)
    val body = response.content.stream.readAllBytes()
    response.disconnect()

    val root =
      XFormsCrossPlatformSupport.readTinyTree(
        configuration  = XPath.GlobalConfiguration,
        inputStream    = new ByteArrayInputStream(body),
        systemId       = "/xforms-server",
        handleXInclude = false,
        handleLexical  = false
      ).rootElement

    val params =
      root
        .child(XXF -> "action")
        .child(XXF -> "script")
        .filter(_.attValue("target-id") == "#document")
        .child(XXF -> "param")
        .map(_.stringValue)
        .toList

    params match {
      case _ :: responseJsonStr :: _ =>
        parser.parse(responseJsonStr).fold(err => fail(s"Invalid RPC JSON: $err"), identity)
      case other =>
        fail(s"Unexpected RPC params: $other")
    }
  }

  describe("FormBuilderSaveSupport.canonicalFormHash") {

    it("must be invariant to attribute order, namespace declaration placement, and `<updated-with-version>`") {
      val base =
        elemToDocumentInfo(
          <xh:html xmlns:xh="http://www.w3.org/1999/xhtml" xmlns:xf="http://www.w3.org/2002/xforms">
            <xh:head>
              <xf:model id="fr-form-model">
                <xf:instance id="fr-form-metadata">
                  <metadata>
                    <application-name>acme</application-name>
                    <form-name>order</form-name>
                    <created-with-version>2026.1</created-with-version>
                  </metadata>
                </xf:instance>
              </xf:model>
            </xh:head>
            <xh:body>
              <xf:input id="c1-control" bind="c1-bind" class="a b">
                <xf:label>Name</xf:label>
              </xf:input>
            </xh:body>
          </xh:html>
        )

      val reorderedAndWithUpdatedVersion =
        elemToDocumentInfo(
          <html xmlns="http://www.w3.org/1999/xhtml">
            <head>
              <model xmlns="http://www.w3.org/2002/xforms" id="fr-form-model">
                <instance id="fr-form-metadata">
                  <metadata xmlns="">
                    <application-name>acme</application-name>
                    <form-name>order</form-name>
                    <created-with-version>2026.1</created-with-version>
                    <updated-with-version>2026.1-SNAPSHOT PE</updated-with-version>
                  </metadata>
                </instance>
              </model>
            </head>
            <body>
              <xf:input xmlns:xf="http://www.w3.org/2002/xforms" class="a b" bind="c1-bind" id="c1-control">
                <xf:label>Name</xf:label>
              </xf:input>
            </body>
          </html>
        )

      val editedLabel =
        elemToDocumentInfo(
          <xh:html xmlns:xh="http://www.w3.org/1999/xhtml" xmlns:xf="http://www.w3.org/2002/xforms">
            <xh:head>
              <xf:model id="fr-form-model">
                <xf:instance id="fr-form-metadata">
                  <metadata>
                    <application-name>acme</application-name>
                    <form-name>order</form-name>
                    <created-with-version>2026.1</created-with-version>
                  </metadata>
                </xf:instance>
              </xf:model>
            </xh:head>
            <xh:body>
              <xf:input id="c1-control" bind="c1-bind" class="a b">
                <xf:label>Full Name</xf:label>
              </xf:input>
            </xh:body>
          </xh:html>
        )

      val hBase     = FormBuilderSaveSupport.canonicalFormHash(base)
      val hReordered = FormBuilderSaveSupport.canonicalFormHash(reorderedAndWithUpdatedVersion)
      val hEdited   = FormBuilderSaveSupport.canonicalFormHash(editedLabel)

      assert(hBase.length == 64)
      assert(hBase == hReordered)
      assert(hBase != hEdited)
      assert(FormBuilderSaveSupport.canonicalFormHash(null) == "")
    }

    it("must normalize publish-only metadata, head xbl bindings, and CRUD attachment paths in `FormDefinitionHash.canonicalFormContentHash`") {
      val fbSaved =
        elemToDocumentInfo(
          <xh:html xmlns:xh="http://www.w3.org/1999/xhtml" xmlns:xf="http://www.w3.org/2002/xforms">
            <xh:head>
              <xf:model id="fr-form-model">
                <xf:instance id="fr-form-metadata">
                  <metadata>
                    <application-name>acme</application-name>
                    <form-name>order</form-name>
                    <thumbnail filename="thumb.png" mediatype="image/png" size="67">/fr/service/persistence/crud/orbeon/builder/data/doc-123/abc123.bin</thumbnail>
                    <library-versions><app>1</app><orbeon>1</orbeon></library-versions>
                    <content-hash>old-hash</content-hash>
                  </metadata>
                </xf:instance>
              </xf:model>
            </xh:head>
            <xh:body>
              <xf:input id="c1-control" bind="c1-bind"><xf:label>Name</xf:label></xf:input>
              <component:addr xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library"/>
            </xh:body>
          </xh:html>
        )

      val publishedWithExtras =
        elemToDocumentInfo(
          <xh:html xmlns:xh="http://www.w3.org/1999/xhtml" xmlns:xf="http://www.w3.org/2002/xforms" xmlns:xbl="http://www.w3.org/ns/xbl">
            <xh:head>
              <xf:model id="fr-form-model">
                <xf:instance id="fr-form-metadata">
                  <metadata>
                    <application-name>acme</application-name>
                    <form-name>order</form-name>
                    <thumbnail filename="thumb.png" mediatype="image/png" size="67">/fr/service/persistence/crud/acme/order/form/abc123.bin</thumbnail>
                    <library-versions><orbeon>2</orbeon></library-versions>
                    <available>false</available>
                    <version-comment>Initial release</version-comment>
                    <updated-with-version>2026.1 PE</updated-with-version>
                    <migration version="2019.1.0">{{"migrations":[]}}</migration>
                    <source-document-id>doc-123</source-document-id>
                    <content-hash>other-hash</content-hash>
                  </metadata>
                </xf:instance>
              </xf:model>
              <xbl:xbl>
                <xbl:binding element="component|section-1" class="fr-section-component"/>
              </xbl:xbl>
            </xh:head>
            <xh:body>
              <xf:input id="c1-control" bind="c1-bind"><xf:label>Name</xf:label></xf:input>
              <component:addr xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library"/>
            </xh:body>
          </xh:html>
        )

      val differentLibraryVersion =
        elemToDocumentInfo(
          <xh:html xmlns:xh="http://www.w3.org/1999/xhtml" xmlns:xf="http://www.w3.org/2002/xforms">
            <xh:head>
              <xf:model id="fr-form-model">
                <xf:instance id="fr-form-metadata">
                  <metadata>
                    <application-name>acme</application-name>
                    <form-name>order</form-name>
                    <thumbnail filename="thumb.png" mediatype="image/png" size="67">/fr/service/persistence/crud/orbeon/builder/data/doc-123/abc123.bin</thumbnail>
                    <library-versions><app>2</app></library-versions>
                  </metadata>
                </xf:instance>
              </xf:model>
            </xh:head>
            <xh:body>
              <xf:input id="c1-control" bind="c1-bind"><xf:label>Name</xf:label></xf:input>
              <component:addr xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library"/>
            </xh:body>
          </xh:html>
        )

      val differentAttachment =
        elemToDocumentInfo(
          <xh:html xmlns:xh="http://www.w3.org/1999/xhtml" xmlns:xf="http://www.w3.org/2002/xforms">
            <xh:head>
              <xf:model id="fr-form-model">
                <xf:instance id="fr-form-metadata">
                  <metadata>
                    <application-name>acme</application-name>
                    <form-name>order</form-name>
                    <thumbnail filename="thumb.png" mediatype="image/png" size="67">/fr/service/persistence/crud/orbeon/builder/data/doc-123/different999.bin</thumbnail>
                    <library-versions><app>1</app></library-versions>
                  </metadata>
                </xf:instance>
              </xf:model>
            </xh:head>
            <xh:body>
              <xf:input id="c1-control" bind="c1-bind"><xf:label>Name</xf:label></xf:input>
              <component:addr xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library"/>
            </xh:body>
          </xh:html>
        )

      val hFb      = org.orbeon.oxf.fr.FormDefinitionHash.canonicalFormContentHash(fbSaved)
      val hPub     = org.orbeon.oxf.fr.FormDefinitionHash.canonicalFormContentHash(publishedWithExtras)
      val hDiff    = org.orbeon.oxf.fr.FormDefinitionHash.canonicalFormContentHash(differentAttachment)
      val hDiffLib = org.orbeon.oxf.fr.FormDefinitionHash.canonicalFormContentHash(differentLibraryVersion)

      assert(hFb.length == 32)
      assert(hFb == hPub)
      assert(hFb != hDiff)
      assert(hFb != hDiffLib)
    }

    it("must normalize `<metadata>` child order and inter-element whitespace while preserving leaf and mixed-content whitespace") {
      val base =
        elemToDocumentInfo(
          <xh:html xmlns:xh="http://www.w3.org/1999/xhtml" xmlns:xf="http://www.w3.org/2002/xforms">
            <xh:head>
              <xf:model id="fr-form-model">
                <xf:instance id="fr-form-instance">
                  <form>
                    <section-1>
                      <grid-1>
                        <control-1><image>a</image><annotation>b</annotation></control-1>
                        <first-name/>
                      </grid-1>
                    </section-1>
                  </form>
                </xf:instance>
                <xf:instance id="fr-form-metadata">
                  <metadata>
                    <application-name>acme</application-name>
                    <form-name>order</form-name>
                    <email><templates><template name="default"/></templates></email>
                    <thumbnail>thumb</thumbnail>
                  </metadata>
                </xf:instance>
              </xf:model>
            </xh:head>
            <xh:body>
              <xh:p><xh:b>Hello</xh:b> <xh:i>world</xh:i></xh:p>
              <xh:pre><xh:span>a</xh:span> <xh:span>b</xh:span></xh:pre>
              <xf:input id="c1-control"><xf:label>Name</xf:label></xf:input>
            </xh:body>
          </xh:html>
        )

      val reorderedMetadataAndReindented =
        elemToDocumentInfo(
          <xh:html xmlns:xh="http://www.w3.org/1999/xhtml" xmlns:xf="http://www.w3.org/2002/xforms"><xh:head><xf:model id="fr-form-model">

                <xf:instance id="fr-form-instance"><form><section-1><grid-1><control-1>
                  <image>a</image>
                  <annotation>b</annotation>
                </control-1><first-name/></grid-1></section-1></form></xf:instance>
                <xf:instance id="fr-form-metadata"><metadata>
                    <thumbnail>thumb</thumbnail>
                    <application-name>acme</application-name>
                    <form-name>order</form-name>
                    <email><templates><template name="default"/></templates></email>
                  </metadata></xf:instance>
              </xf:model></xh:head><xh:body>
              <xh:p><xh:b>Hello</xh:b> <xh:i>world</xh:i></xh:p>
              <xh:pre><xh:span>a</xh:span> <xh:span>b</xh:span></xh:pre>
              <xf:input id="c1-control"><xf:label>Name</xf:label></xf:input>
            </xh:body></xh:html>
        )

      val leafSpaceChanged =
        elemToDocumentInfo(
          <xh:html xmlns:xh="http://www.w3.org/1999/xhtml" xmlns:xf="http://www.w3.org/2002/xforms">
            <xh:head>
              <xf:model id="fr-form-model">
                <xf:instance id="fr-form-instance">
                  <form>
                    <section-1>
                      <grid-1>
                        <control-1><image>a</image><annotation>b</annotation></control-1>
                        <first-name> </first-name>
                      </grid-1>
                    </section-1>
                  </form>
                </xf:instance>
                <xf:instance id="fr-form-metadata">
                  <metadata>
                    <application-name>acme</application-name>
                    <form-name>order</form-name>
                    <email><templates><template name="default"/></templates></email>
                    <thumbnail>thumb</thumbnail>
                  </metadata>
                </xf:instance>
              </xf:model>
            </xh:head>
            <xh:body>
              <xh:p><xh:b>Hello</xh:b> <xh:i>world</xh:i></xh:p>
              <xh:pre><xh:span>a</xh:span> <xh:span>b</xh:span></xh:pre>
              <xf:input id="c1-control"><xf:label>Name</xf:label></xf:input>
            </xh:body>
          </xh:html>
        )

      val mixedContentSpaceRemoved =
        elemToDocumentInfo(
          <xh:html xmlns:xh="http://www.w3.org/1999/xhtml" xmlns:xf="http://www.w3.org/2002/xforms">
            <xh:head>
              <xf:model id="fr-form-model">
                <xf:instance id="fr-form-instance">
                  <form>
                    <section-1>
                      <grid-1>
                        <control-1><image>a</image><annotation>b</annotation></control-1>
                        <first-name/>
                      </grid-1>
                    </section-1>
                  </form>
                </xf:instance>
                <xf:instance id="fr-form-metadata">
                  <metadata>
                    <application-name>acme</application-name>
                    <form-name>order</form-name>
                    <email><templates><template name="default"/></templates></email>
                    <thumbnail>thumb</thumbnail>
                  </metadata>
                </xf:instance>
              </xf:model>
            </xh:head>
            <xh:body>
              <xh:p><xh:b>Hello</xh:b><xh:i>world</xh:i></xh:p>
              <xh:pre><xh:span>a</xh:span> <xh:span>b</xh:span></xh:pre>
              <xf:input id="c1-control"><xf:label>Name</xf:label></xf:input>
            </xh:body>
          </xh:html>
        )

      val preSpaceRemoved =
        elemToDocumentInfo(
          <xh:html xmlns:xh="http://www.w3.org/1999/xhtml" xmlns:xf="http://www.w3.org/2002/xforms">
            <xh:head>
              <xf:model id="fr-form-model">
                <xf:instance id="fr-form-instance">
                  <form>
                    <section-1>
                      <grid-1>
                        <control-1><image>a</image><annotation>b</annotation></control-1>
                        <first-name/>
                      </grid-1>
                    </section-1>
                  </form>
                </xf:instance>
                <xf:instance id="fr-form-metadata">
                  <metadata>
                    <application-name>acme</application-name>
                    <form-name>order</form-name>
                    <email><templates><template name="default"/></templates></email>
                    <thumbnail>thumb</thumbnail>
                  </metadata>
                </xf:instance>
              </xf:model>
            </xh:head>
            <xh:body>
              <xh:p><xh:b>Hello</xh:b> <xh:i>world</xh:i></xh:p>
              <xh:pre><xh:span>a</xh:span><xh:span>b</xh:span></xh:pre>
              <xf:input id="c1-control"><xf:label>Name</xf:label></xf:input>
            </xh:body>
          </xh:html>
        )

      val hBase       = org.orbeon.oxf.fr.FormDefinitionHash.canonicalFormContentHash(base)
      val hNormalized = org.orbeon.oxf.fr.FormDefinitionHash.canonicalFormContentHash(reorderedMetadataAndReindented)
      val hLeafSpace  = org.orbeon.oxf.fr.FormDefinitionHash.canonicalFormContentHash(leafSpaceChanged)
      val hMixed      = org.orbeon.oxf.fr.FormDefinitionHash.canonicalFormContentHash(mixedContentSpaceRemoved)
      val hPre        = org.orbeon.oxf.fr.FormDefinitionHash.canonicalFormContentHash(preSpaceRemoved)

      assert(hBase == hNormalized)
      assert(hBase != hLeafSpace)
      assert(hBase != hMixed)
      assert(hBase != hPre)
    }
  }

  describe("Form Builder no-op save protection (#8205)") {

    it("must skip redundant DB writes on clean save (Layer 1), edit-then-revert save (Layer 2), and publish pre-save") {
      assume(org.orbeon.oxf.common.Version.isPE) // background Form Builder RPC endpoint requires PE
      withTempSQLite { connection =>
        val sqliteOverrides =
          propertiesOverride(
            PropertyParams(Map.empty, "oxf.fr.persistence.provider.orbeon.builder.data", XS_STRING_QNAME, "sqlite"),
            PropertyParams(Map.empty, "oxf.fr.persistence.provider.sqlite.*.form",       XS_STRING_QNAME, "sqlite")
          )

        val documentId = "8205000000000000000000000000000000000001"
        saveInitialFormInSqlite(documentId, buildSampleFormBytes("sqlite", "oversave-test"), sqliteOverrides)

        val (rows0, ts0) = countFormDataRowsAndMaxModified(connection, documentId)
        assert(rows0 == 1)

        val editPath =
          FormRunnerPath.formRunnerPath(
            app        = AppForm.FormBuilder.app,
            form       = AppForm.FormBuilder.form,
            mode       = "edit",
            documentId = Some(documentId),
            query      = List("fr-keep-form-session" -> "true"),
            background = true
          )

        val (_, openResponse, sessionOpt, _) =
          TestHttpClient.connect(
            url        = editPath,
            method     = HttpMethod.POST,
            headers    = Map.empty,
            content    = None,
            attributes = sqliteOverrides
          )

        assert(openResponse.statusCode == StatusCode.Ok)
        val openBody = openResponse.content.stream.readAllBytes()
        openResponse.disconnect()

        val openRoot =
          XFormsCrossPlatformSupport.readTinyTree(
            configuration  = XPath.GlobalConfiguration,
            inputStream    = new ByteArrayInputStream(openBody),
            systemId       = editPath,
            handleXInclude = false,
            handleLexical  = false
          ).rootElement

        assert(openRoot.elemValue("document-id") == documentId)
        val formSessionId = openRoot.elemValue("form-session-id")
        assert(formSessionId.nonEmpty)

        var seq = 0
        def nextSeq(): Int = { seq += 1; seq }

        def callSave(): Unit = {
          val res =
            sendRpc(
              formSessionId = formSessionId,
              seq           = nextSeq(),
              path          = "FormBuilderMcpRpcApi/formSave",
              argsJson      = Json.arr(Json.fromString(formSessionId), Json.fromBoolean(false)),
              sessionOpt    = sessionOpt,
              attributes    = sqliteOverrides
            )
          assert(res.asString.contains(documentId))
        }

        def setControlLabel(controlName: String, label: String): Unit = {
          val res =
            sendRpc(
              formSessionId = formSessionId,
              seq           = nextSeq(),
              path          = "FormBuilderMcpRpcApi/sectionControlSetLabel",
              argsJson      = Json.arr(
                Json.fromString(formSessionId),
                Json.fromString(controlName),
                Json.obj("values" -> Json.obj("en" -> Json.fromString(label)))
              ),
              sessionOpt    = sessionOpt,
              attributes    = sqliteOverrides
            )
          assert(res.hcursor.downField("error").as[String].isLeft)
        }

        // 1. Layer 1: immediate save right after opening an unmodified form must be skipped
        Thread.sleep(25L)
        callSave()
        val (rowsAfterCleanSave, tsAfterCleanSave) = countFormDataRowsAndMaxModified(connection, documentId)
        assert(rowsAfterCleanSave == 1)
        assert(tsAfterCleanSave == ts0)

        // 2. Real edit + save must write a new row and advance `last_modified_time`
        Thread.sleep(25L)
        setControlLabel("control-1", "Edited Label")
        callSave()
        val (rowsAfterEditSave, tsAfterEditSave) = countFormDataRowsAndMaxModified(connection, documentId)
        assert(rowsAfterEditSave == 2)
        assert(tsAfterEditSave.after(ts0))

        // 3. Layer 1: immediate second save (double Cmd+S) must be skipped
        Thread.sleep(25L)
        callSave()
        val (rowsAfterDoubleSave, tsAfterDoubleSave) = countFormDataRowsAndMaxModified(connection, documentId)
        assert(rowsAfterDoubleSave == 2)
        assert(tsAfterDoubleSave == tsAfterEditSave)

        // 4. Layer 2: edit and revert back to the saved value (dirty in XForms, identical deannotated XML) must be skipped
        Thread.sleep(25L)
        setControlLabel("control-1", "Temporary Label")
        setControlLabel("control-1", "Edited Label")
        callSave()
        val (rowsAfterRevertSave, tsAfterRevertSave) = countFormDataRowsAndMaxModified(connection, documentId)
        assert(rowsAfterRevertSave == 2)
        assert(tsAfterRevertSave == tsAfterEditSave)

        // 5. Publish after save must NOT insert a redundant `orbeon_form_data` row, and a subsequent Cmd+S must also skip
        Thread.sleep(25L)
        val publishRes =
          sendRpc(
            formSessionId = formSessionId,
            seq           = nextSeq(),
            path          = "FormBuilderMcpRpcApi/formPublish",
            argsJson      = Json.arr(Json.fromString(formSessionId), Json.fromString("next"), Json.fromBoolean(true), Json.Null),
            sessionOpt    = sessionOpt,
            attributes    = sqliteOverrides
          )
        assert(publishRes.hcursor.downField("publishedVersion").as[Int] == Right(1))

        val (rowsAfterPublish, tsAfterPublish) = countFormDataRowsAndMaxModified(connection, documentId)
        assert(rowsAfterPublish == 2)
        assert(tsAfterPublish == tsAfterEditSave)

        Thread.sleep(25L)
        callSave()
        val (rowsAfterPostPublishSave, tsAfterPostPublishSave) = countFormDataRowsAndMaxModified(connection, documentId)
        assert(rowsAfterPostPublishSave == 2)
        assert(tsAfterPostPublishSave == tsAfterEditSave)

        // 6. Reopen the Form Builder-saved document in a fresh session, edit and revert without saving first -> Layer 2 must skip using `fr-data-ready` hash
        val (_, reopenResponse, sessionOpt2, _) =
          TestHttpClient.connect(
            url        = editPath,
            method     = HttpMethod.POST,
            headers    = Map.empty,
            content    = None,
            attributes = sqliteOverrides
          )
        assert(reopenResponse.statusCode == StatusCode.Ok)
        val reopenBody = reopenResponse.content.stream.readAllBytes()
        reopenResponse.disconnect()

        val reopenRoot =
          XFormsCrossPlatformSupport.readTinyTree(
            configuration  = XPath.GlobalConfiguration,
            inputStream    = new ByteArrayInputStream(reopenBody),
            systemId       = editPath,
            handleXInclude = false,
            handleLexical  = false
          ).rootElement
        val formSessionId2 = reopenRoot.elemValue("form-session-id")
        assert(formSessionId2.nonEmpty)

        Thread.sleep(25L)
        val editRes2 =
          sendRpc(
            formSessionId = formSessionId2,
            seq           = 1,
            path          = "FormBuilderMcpRpcApi/sectionControlSetLabel",
            argsJson      = Json.arr(
              Json.fromString(formSessionId2),
              Json.fromString("control-1"),
              Json.obj("values" -> Json.obj("en" -> Json.fromString("Temp In Session 2")))
            ),
            sessionOpt    = sessionOpt2,
            attributes    = sqliteOverrides
          )
        assert(editRes2.hcursor.downField("error").as[String].isLeft)

        val revertRes2 =
          sendRpc(
            formSessionId = formSessionId2,
            seq           = 2,
            path          = "FormBuilderMcpRpcApi/sectionControlSetLabel",
            argsJson      = Json.arr(
              Json.fromString(formSessionId2),
              Json.fromString("control-1"),
              Json.obj("values" -> Json.obj("en" -> Json.fromString("Edited Label")))
            ),
            sessionOpt    = sessionOpt2,
            attributes    = sqliteOverrides
          )
        assert(revertRes2.hcursor.downField("error").as[String].isLeft)

        val saveRes2 =
          sendRpc(
            formSessionId = formSessionId2,
            seq           = 3,
            path          = "FormBuilderMcpRpcApi/formSave",
            argsJson      = Json.arr(Json.fromString(formSessionId2), Json.fromBoolean(false)),
            sessionOpt    = sessionOpt2,
            attributes    = sqliteOverrides
          )
        assert(saveRes2.asString.contains(documentId))

        val (rowsAfterReopenRevert, tsAfterReopenRevert) = countFormDataRowsAndMaxModified(connection, documentId)
        assert(rowsAfterReopenRevert == 2)
        assert(tsAfterReopenRevert == tsAfterEditSave)

        // 7. Summary page must NOT show a false-positive `Modified` badge after publish + no-op Cmd+S / reopen-revert
        val (_, summaryResponse, _, _) =
          TestHttpClient.connect(
            url        = "/fr/orbeon/builder/summary",
            method     = HttpMethod.GET,
            headers    = Map.empty,
            content    = None,
            attributes = sqliteOverrides
          )
        try {
          assert(summaryResponse.statusCode == StatusCode.Ok)
          val html = useAndClose(summaryResponse.content.stream)(is => new String(is.readAllBytes(), StandardCharsets.UTF_8))
          assert(html.contains("oversave-test"))
          assert(html.contains(">v1<"))
          assert(! html.contains("fr-pills-trailing-badge"))
        } finally {
          summaryResponse.disconnect()
        }

        // 8. Tier 2: Edit + save in Session 2, then simulate `/fr/admin` availability toggle on v1 (which bumps v1's
        //    `last_modified_time` AFTER the FB save). Tier 2 hash/provenance must STILL show `Modified`!
        Thread.sleep(25L)
        val editRes3 =
          sendRpc(
            formSessionId = formSessionId2,
            seq           = 4,
            path          = "FormBuilderMcpRpcApi/sectionControlSetLabel",
            argsJson      = Json.arr(
              Json.fromString(formSessionId2),
              Json.fromString("control-1"),
              Json.obj("values" -> Json.obj("en" -> Json.fromString("Unpublished Edit")))
            ),
            sessionOpt    = sessionOpt2,
            attributes    = sqliteOverrides
          )
        assert(editRes3.hcursor.downField("error").as[String].isLeft)

        val saveRes3 =
          sendRpc(
            formSessionId = formSessionId2,
            seq           = 5,
            path          = "FormBuilderMcpRpcApi/formSave",
            argsJson      = Json.arr(Json.fromString(formSessionId2), Json.fromBoolean(false)),
            sessionOpt    = sessionOpt2,
            attributes    = sqliteOverrides
          )
        assert(saveRes3.asString.contains(documentId))

        // Verify #1715: Form Builder save writes whitespace-stripped XML while preserving XML comments
        val (_, getSavedFbResp, _, _) =
          TestHttpClient.connect(
            url        = s"/fr/service/persistence/crud/orbeon/builder/data/$documentId/data.xml",
            method     = HttpMethod.GET,
            headers    = Map.empty,
            content    = None,
            attributes = sqliteOverrides
          )
        val savedFbXml =
          try {
            assert(getSavedFbResp.statusCode == StatusCode.Ok)
            useAndClose(getSavedFbResp.content.stream)(is => new String(is.readAllBytes(), StandardCharsets.UTF_8))
          } finally {
            getSavedFbResp.disconnect()
          }
        assert(! savedFbXml.contains("\n    "))
        assert(savedFbXml.contains("<!--"))

        // Read published v1 and re-publish via `/fr/service/publish` with empty `document-id` & `available=false` (as `/fr/admin` does)
        Thread.sleep(25L)
        val (_, getPubResp, _, _) =
          TestHttpClient.connect(
            url        = "/fr/service/persistence/crud/sqlite/oversave-test/form/form.xhtml",
            method     = HttpMethod.GET,
            headers    = Map(Version.OrbeonFormDefinitionVersion -> List("1")),
            content    = None,
            attributes = sqliteOverrides
          )
        val pubV1Bytes =
          try {
            assert(getPubResp.statusCode == StatusCode.Ok)
            useAndClose(getPubResp.content.stream)(_.readAllBytes())
          } finally {
            getPubResp.disconnect()
          }
        // Verify #1715: Published form is whitespace-stripped and has XML comments removed
        val pubV1Xml = new String(pubV1Bytes, StandardCharsets.UTF_8)
        assert(! pubV1Xml.contains("\n    "))
        assert(! pubV1Xml.contains("<!--"))

        val (_, adminToggleResp, _, _) =
          TestHttpClient.connect(
            url        = "/fr/service/publish?document-id=&form-definition-version=1&available=false&upgrade-form-definition=false",
            method     = HttpMethod.POST,
            headers    = Map(Headers.ContentType -> List(ContentTypes.XmlContentType)),
            content    = Some(StreamedContent.fromBytes(pubV1Bytes, Some(ContentTypes.XmlContentType))),
            attributes = sqliteOverrides
          )
        try {
          assert(adminToggleResp.statusCode == StatusCode.Ok)
        } finally {
          adminToggleResp.disconnect()
        }

        // Also create a second FB document with the same `(sqlite, oversave-test)` and different content -> must show `Diverged`
        val otherDocId = "8205000000000000000000000000000000000002"
        val otherBytes = {
          val doc        = org.orbeon.dom.Document(ProcessorUtils.createDocumentFromURL(SampleFormUrl, null).getRootElement.createCopy)
          val docWrapper = new DocumentWrapper(doc, null, XPath.GlobalConfiguration)
          val metadata   = (docWrapper.rootElement descendant "metadata").head.asInstanceOf[NodeWrapper].getUnderlyingNode.asInstanceOf[Element]
          (docWrapper.rootElement descendant "application-name").head.asInstanceOf[NodeWrapper].getUnderlyingNode.asInstanceOf[Element].setText("sqlite")
          (docWrapper.rootElement descendant "form-name")       .head.asInstanceOf[NodeWrapper].getUnderlyingNode.asInstanceOf[Element].setText("oversave-test")
          metadata.addElement("content-hash").setText(org.orbeon.oxf.fr.FormDefinitionHash.canonicalFormContentHash(docWrapper))
          doc.getRootElement.serializeToString().getBytes(StandardCharsets.UTF_8)
        }
        saveInitialFormInSqlite(otherDocId, otherBytes, sqliteOverrides)

        val (_, summaryAfterToggleResp, _, _) =
          TestHttpClient.connect(
            url        = "/fr/orbeon/builder/summary",
            method     = HttpMethod.GET,
            headers    = Map.empty,
            content    = None,
            attributes = sqliteOverrides
          )
        try {
          assert(summaryAfterToggleResp.statusCode == StatusCode.Ok)
          val html = useAndClose(summaryAfterToggleResp.content.stream)(is => new String(is.readAllBytes(), StandardCharsets.UTF_8))
          // Doc 1 still shows Tier 2 `Modified` despite v1's Admin availability toggle having a newer timestamp!
          assert(html.contains("Form Builder has unpublished changes compared to v1"))
          assert(html.contains(">Modified<"))
          // Doc 2 shows Tier 2 `Diverged` (`.fr-pill-info`) because v1 was published from Doc 1 with different content!
          assert(html.contains("Differs from latest published v1, which was published from another source."))
          assert(html.contains("fr-table-pill fr-pill-info fr-pills-trailing-badge"))
          assert(html.contains(">Diverged<"))
        } finally {
          summaryAfterToggleResp.disconnect()
        }
      }
    }
  }
}
