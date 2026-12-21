/**
 * Copyright (C) 2019 Orbeon, Inc.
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
package org.orbeon.oxf.fr.persistence.test

import cats.implicits.catsSyntaxOptionId
import org.orbeon.dom.Document
import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.externalcontext.SafeRequestContext
import org.orbeon.oxf.fr.Version
import org.orbeon.oxf.fr.Version.{Specific, Unspecified}
import org.orbeon.oxf.fr.persistence.db.Connect
import org.orbeon.oxf.fr.persistence.http.HttpCall.{Check, assertCall}
import org.orbeon.oxf.fr.persistence.http.{HttpAssert, HttpCall}
import org.orbeon.oxf.fr.persistence.relational.Provider
import org.orbeon.oxf.http.HttpMethod.POST
import org.orbeon.oxf.http.{HttpMethod, StatusCode}
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, XFormsSupport}
import org.orbeon.oxf.util.{ContentTypes, IndentedLogger, LoggerFactory}
import org.orbeon.oxf.xml.dom.Converter.*
import org.orbeon.oxf.xml.dom.IOSupport
import org.orbeon.scaxon.NodeConversions
import org.scalatest.concurrent.Eventually.eventually
import org.scalatest.concurrent.Futures.{interval, timeout}
import org.scalatest.funspec.AnyFunSpecLike
import org.scalatest.time.{Second, Seconds, Span}

import java.io.ByteArrayInputStream
import java.time.Instant


class SearchTest
    extends DocumentTestBase
     with XFormsSupport
     with ResourceManagerSupport
     with AnyFunSpecLike {

  private implicit val Logger: IndentedLogger = new IndentedLogger(LoggerFactory.createLogger(classOf[SearchTest]), true)

  private val controlPath = "section-1/control-1"

  describe("Search API") {
    val baseParams =
      <_>
        <query/>
        <drafts>include</drafts>
        <page-size>10</page-size>
        <page-number>1</page-number>
        <lang>en</lang>
      </_>

    it("matches Masked Input values as displayed in free-text search (#8244)") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("masked input free-text search") { (_, provider) =>
          val crudPrefix = HttpCall.crudURLPrefix(provider)
          val version    = Specific(1)

          val formDef =
            <xh:html
              xmlns:xh="http://www.w3.org/1999/xhtml"
              xmlns:xf="http://www.w3.org/2002/xforms"
              xmlns:xs="http://www.w3.org/2001/XMLSchema"
              xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
              <xh:head>
                <xf:model id="fr-form-model">
                  <xf:instance id="fr-form-instance">
                    <form>
                      <section-1>
                        <policy-number/>
                        <notes/>
                      </section-1>
                    </form>
                  </xf:instance>
                  <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                    <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                      <xf:bind id="policy-number-bind" name="policy-number" ref="policy-number" type="fr:masked-input"/>
                      <xf:bind id="notes-bind" name="notes" ref="notes"/>
                    </xf:bind>
                  </xf:bind>
                  <xf:instance id="fr-form-metadata" readonly="true">
                    <metadata>
                      <application-name>{provider.entryName}</application-name>
                      <form-name>my-form</form-name>
                      <title xml:lang="en">Masked Input Test</title>
                    </metadata>
                  </xf:instance>
                  <xf:instance id="fr-form-resources" readonly="true">
                    <resources>
                      <resource xml:lang="en">
                        <section-1><label>Section 1</label></section-1>
                        <policy-number><label>Policy Number</label></policy-number>
                        <notes><label>Notes</label></notes>
                      </resource>
                    </resources>
                  </xf:instance>
                </xf:model>
              </xh:head>
              <xh:body>
                <fr:view>
                  <fr:body>
                    <fr:section id="section-1-section" bind="section-1-bind">
                      <fr:grid id="grid-1-grid">
                        <fr:c x="1" y="1" w="6">
                          <fr:masked-input id="policy-number-control" bind="policy-number-bind" mask="POL-999999" class="fr-summary fr-search">
                            <xf:label ref="$form-resources/policy-number/label"/>
                          </fr:masked-input>
                        </fr:c>
                        <fr:c x="7" y="1" w="6">
                          <xf:input id="notes-control" bind="notes-bind" class="fr-summary fr-search">
                            <xf:label ref="$form-resources/notes/label"/>
                          </xf:input>
                        </fr:c>
                      </fr:grid>
                    </fr:section>
                  </fr:body>
                </fr:view>
              </xh:body>
            </xh:html>.toDocument

          val doc1 =
            <form>
              <section-1>
                <policy-number>894127</policy-number>
                <notes>Rear-end collision</notes>
              </section-1>
            </form>.toDocument

          val doc2 =
            <form>
              <section-1>
                <policy-number>123456</policy-number>
                <notes>Hail damage</notes>
              </section-1>
            </form>.toDocument

          HttpAssert.put(crudPrefix + "form/form.xhtml", version, HttpCall.XML(formDef), StatusCode.Created)
          HttpAssert.put(crudPrefix + "data/doc-1/data.xml", version, HttpCall.XML(doc1), StatusCode.Created)
          HttpAssert.put(crudPrefix + "data/doc-2/data.xml", version, HttpCall.XML(doc2), StatusCode.Created)

          def searchFree(q: String): Set[String] = {
            val req =
              <search>
                <query>{q}</query>
                <query path="section-1/policy-number"/>
                <drafts>include</drafts>
                <page-size>10</page-size>
                <page-number>1</page-number>
                <lang>en</lang>
              </search>.toDocument
            var docNames = Set.empty[String]
            assertCall(
              actualRequest = HttpCall.SolicitedRequest(
                path    = HttpCall.searchURL(provider),
                version = Unspecified,
                method  = POST,
                body    = Some(HttpCall.XML(req))
              ),
              assertResponse = actualResponse => {
                val root = IOSupport.readOrbeonDom(new ByteArrayInputStream(actualResponse.body)).getRootElement
                docNames = root.elements("document").map(_.attribute("name").getValue).toSet
              }
            )
            docNames
          }

          def searchColumn(q: String, matchMode: String): Set[String] = {
            val req =
              <search>
                <query/>
                <query path="section-1/policy-number" match={matchMode}>{q}</query>
                <drafts>include</drafts>
                <page-size>10</page-size>
                <page-number>1</page-number>
                <lang>en</lang>
              </search>.toDocument
            var docNames = Set.empty[String]
            assertCall(
              actualRequest = HttpCall.SolicitedRequest(
                path    = HttpCall.searchURL(provider),
                version = Unspecified,
                method  = POST,
                body    = Some(HttpCall.XML(req))
              ),
              assertResponse = actualResponse => {
                val root = IOSupport.readOrbeonDom(new ByteArrayInputStream(actualResponse.body)).getRootElement
                docNames = root.elements("document").map(_.attribute("name").getValue).toSet
              }
            )
            docNames
          }

          eventually(timeout(Span(10, Seconds)), interval(Span(1, Second))) {
            assert(searchFree("894127")       == Set("doc-1"))
            assert(searchFree("POL-894127")   == Set("doc-1"))
            assert(searchFree("pol-894127")   == Set("doc-1"))
            // Part of a displayed value: found by the substring search of MySQL, SQLite and DB2 only, as the
            // full-text indexes of Oracle, SQL Server and PostgreSQL match whole words (`894` doesn't match `894127`)
            if (provider != Provider.PostgreSQL)
              assert(searchFree("POL-894")    == Set("doc-1"))
            assert(searchFree("POL-999999")   == Set.empty)
            assert(searchFree("123 Main St")  == Set.empty)
            assert(searchFree("Hail")         == Set("doc-2"))

            assert(searchColumn("894127",     "substring") == Set("doc-1"))
            assert(searchColumn("894",        "substring") == Set("doc-1"))
            assert(searchColumn("POL-894127", "substring") == Set("doc-1"))
            assert(searchColumn("pol-894127", "substring") == Set("doc-1"))
            assert(searchColumn("POL-894",    "substring") == Set("doc-1"))
            assert(searchColumn("POL-999999", "substring") == Set.empty)
            assert(searchColumn("POL-894127", "exact")     == Set("doc-1"))
            assert(searchColumn("894127",     "exact")     == Set("doc-1"))
            assert(searchColumn("POL-894",    "exact")     == Set.empty)
          }
        }
      }
    }

    it("returns an empty result when there are no documents") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition") { (connection, provider) =>

          val SearchURL = HttpCall.searchURL(provider)

          val searchRequest =
            <search>
                <query/>
                <drafts>include</drafts>
                <page-size>10</page-size>
                <page-number>1</page-number>
                <lang>en</lang>
            </search>.toDocument

          val searchResult =
            <documents search-total="0" search-drafts-total="0"/>.toDocument

          HttpCall.assertCall(
            HttpCall.SolicitedRequest(
              path    = SearchURL,
              version = Specific(1),
              method  = POST,
              body    = Some(HttpCall.XML(searchRequest))
            ),
            HttpCall.ExpectedResponse(
              code = StatusCode.Ok,
              body = Some(HttpCall.XML(searchResult))
            )
          )
        }
      }
    }

    it("returns correct results with underscores and other special characters (free-text search)") {
      for {
        // TODO: investigate why < and > don't work at all with MySQL
        // TODO: investigate why & and \ don't work at all with SQL Server
        character <- Seq("\\", "%", "_", "*", "'")
      } locally {
        val lookingFor    = s"test$character"
        val notLookingFor = "tests"

        val searchRequest =
          <search>
            <query>{lookingFor}</query>
            <query path={controlPath}/>
            <drafts>include</drafts>
            <page-size>10</page-size>
            <page-number>1</page-number>
            <lang>en</lang>
          </search>.toDocument

        testWithSimpleValues(
          searchRequest         = _ => searchRequest,
          expectedDocumentNames = List("1"),
          testDocumentOrder     = false,
          formData              = Seq(FormData("1", lookingFor), FormData("2", notLookingFor))
        )
      }
    }

    it("returns correct results with underscores and multiple search terms (free-text search)") {
      val searchRequest =
        <search>
          <query>t_st3 *test4*</query>
          <query path={controlPath}/>
          <drafts>include</drafts>
          <page-size>10</page-size>
          <page-number>1</page-number>
          <lang>en</lang>
        </search>.toDocument

      // Test Oracle and SQL Server's AND logic (see Provider.xmlContainsParam)

      testWithSimpleValues(
        searchRequest         = _ => searchRequest,
        expectedDocumentNames = List("3"),
        testDocumentOrder     = false,
        formData              = Seq(
          FormData("1", "*test1*"),
          FormData("2", "*test2*"),
          FormData("3", "*t_st3* *test4* *test5*")
        ),
        // TODO: add test for other databases as well
        providers             = Some(List())
      )
    }

    it("returns correct results with underscores (structured text, substring)") {
      val searchRequest =
        <search>
          <query/>
          <query path={controlPath} match="substring">t_st</query>
          <drafts>include</drafts>
          <page-size>10</page-size>
          <page-number>1</page-number>
          <lang>en</lang>
        </search>.toDocument

      testWithSimpleValues(
        searchRequest         = _ => searchRequest,
        expectedDocumentNames = List("3"),
        testDocumentOrder     = false,
        formData              = Seq(
          FormData("1", "*test1*"),
          FormData("2", "*test2*"),
          FormData("3", "*t_st3*")
        )
      )
    }

    it("returns correct results with underscores (structured text, exact)") {
      val searchRequest =
        <search>
          <query/>
          <query path={controlPath} match="exact">t_st</query>
          <drafts>include</drafts>
          <page-size>10</page-size>
          <page-number>1</page-number>
          <lang>en</lang>
        </search>.toDocument

      testWithSimpleValues(
        searchRequest         = _ => searchRequest,
        expectedDocumentNames = List("3"),
        testDocumentOrder     = false,
        formData              = Seq(
          FormData("1", "t1st"),
          FormData("2", "t2st"),
          FormData("3", "t_st"),
          FormData("4", "*t_st*")
        )
      )
    }

    it("returns correct results with underscores (structured text, token)") {
      val formData = Seq(
        FormData("1", "t1st"),
        FormData("2", "t1st t2st"),
        FormData("3", "t1st t2st t3st"),
        FormData("4", "t_st t2st t3st"),
        FormData("5", "t1st t_st t3st"),
        FormData("6", "t1st t2st t_st"),
        FormData("7", "t1st t2st *t_st*")
      )

      val searchRequest1 =
        <search>
          <query/>
          <query path={controlPath} match="token">t_st</query>
          <drafts>include</drafts>
          <page-size>10</page-size>
          <page-number>1</page-number>
          <lang>en</lang>
        </search>.toDocument

      testWithSimpleValues(
        searchRequest         = _ => searchRequest1,
        expectedDocumentNames = List("4", "5", "6"),
        testDocumentOrder     = false,
        formData              = formData
      )

      val searchRequest2 =
        <search>
          <query/>
          <query path={controlPath} match="token">t3st t_st</query>
          <drafts>include</drafts>
          <page-size>10</page-size>
          <page-number>1</page-number>
          <lang>en</lang>
        </search>.toDocument

      testWithSimpleValues(
        searchRequest         = _ => searchRequest2,
        expectedDocumentNames = List("4", "5"),
        testDocumentOrder     = false,
        formData              = formData
      )
    }

    it("returns correct results with uppercase (structured text, substring)") {
      val searchRequest =
        <search>
          <query/>
          <query path={controlPath} match="substring">TEST</query>
          <drafts>include</drafts>
          <page-size>10</page-size>
          <page-number>1</page-number>
          <lang>en</lang>
        </search>.toDocument

      testWithSimpleValues(
        searchRequest         = _ => searchRequest,
        expectedDocumentNames = List("1", "3"),
        testDocumentOrder     = false,
        formData              = Seq(
          FormData("1", "*test1*"),
          FormData("2", "other"),
          FormData("3", "preTESTpost")
        )
      )
    }

    it("returns correct results with created by, last modified by, and workflow stage") {

      def searchRequest(
        createdByOpt     : Option[String] = None,
        lastModifiedByOpt: Option[String] = None,
        workflowStageOpt : Option[String] = None
      ): Document =
        <search>{
          baseParams.child ++
            <query path={controlPath} match="substring">test</query> ++
            createdByOpt     .map(createdBy      => <query metadata="created-by"       match="exact">{createdBy     }</query>).getOrElse(Seq.empty) ++
            lastModifiedByOpt.map(lastModifiedBy => <query metadata="last-modified-by" match="exact">{lastModifiedBy}</query>).getOrElse(Seq.empty) ++
            workflowStageOpt .map(workflowStage  => <query metadata="workflow-stage"   match="exact">{workflowStage }</query>).getOrElse(Seq.empty)
        }</search>.toDocument

      val formData = Seq(
        FormData("1", "test1", createdBy = "created-by-1", lastModifiedByOpt = "last-modified-by-1".some, workflowStageOpt = "stage-1".some),
        FormData("2", "test2", createdBy = "created-by-2", lastModifiedByOpt = "last-modified-by-2".some, workflowStageOpt = "stage-2".some),
        FormData("3", "test3", createdBy = "created-by-3", lastModifiedByOpt = "last-modified-by-3".some, workflowStageOpt = "stage-3".some),
        FormData("4", "test4", createdBy = "created-by-4", lastModifiedByOpt = "last-modified-by-4".some, workflowStageOpt = "stage-4".some)
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest(createdByOpt = "created-by-1".some),
        expectedDocumentNames = List("1"),
        testDocumentOrder     = false,
        formData              = formData
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest(lastModifiedByOpt = "last-modified-by-2".some),
        expectedDocumentNames = List("2"),
        testDocumentOrder     = false,
        formData              = formData
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest(workflowStageOpt = "stage-3".some),
        expectedDocumentNames = List("3"),
        testDocumentOrder     = false,
        formData              = formData
      )
    }

    it("returns correct results with creation and modification dates") {
      def searchRequest(
         createdGteOpt     : Option[Instant] = None,
         createdLtOpt      : Option[Instant] = None,
         lastModifiedGteOpt: Option[Instant] = None,
         lastModifiedLtOpt : Option[Instant] = None
       ) =
        <search>{
          baseParams.child ++
            <query path={controlPath} match="substring">test</query> ++
            createdGteOpt     .map(createdGte      => <query metadata="created"       match="gte">{createdGte     }</query>).getOrElse(Seq.empty) ++
            createdLtOpt      .map(createdLt       => <query metadata="created"       match="lt" >{createdLt      }</query>).getOrElse(Seq.empty) ++
            lastModifiedGteOpt.map(lastModifiedGte => <query metadata="last-modified" match="gte">{lastModifiedGte}</query>).getOrElse(Seq.empty) ++
            lastModifiedLtOpt .map(lastModifiedLt  => <query metadata="last-modified" match="lt" >{lastModifiedLt }</query>).getOrElse(Seq.empty)
          }</search>.toDocument

      val formData = Seq(
        FormData("1", "test1", createdBy = "created-by-1"),
        FormData("2", "test2", createdBy = "created-by-2", lastModifiedByOpt = "last-modified-by-2".some),
        FormData("3", "test3", createdBy = "created-by-3"),
        FormData("4", "test4", createdBy = "created-by-4", lastModifiedByOpt = "last-modified-by-4".some)
      )

      testWithSimpleValues(
        // >= creation date of document 3
        searchRequest         = formDataAndDates => searchRequest(createdGteOpt = Some(formDataAndDates.map(_._2).apply(2).createdBy)),
        expectedDocumentNames = List("3", "4"),
        testDocumentOrder     = false,
        formData              = formData
      )

      testWithSimpleValues(
        // < creation date of document 3
        searchRequest         = formDataAndDates => searchRequest(createdLtOpt = Some(formDataAndDates.map(_._2).apply(2).createdBy)),
        expectedDocumentNames = List("1", "2"),
        testDocumentOrder     = false,
        formData              = formData
      )

      testWithSimpleValues(
        // >= modification date of document 2
        searchRequest         = formDataAndDates => searchRequest(lastModifiedGteOpt = Some(formDataAndDates.map(_._2).apply(1).lastModifiedBy)),
        expectedDocumentNames = List("2", "3", "4"),
        testDocumentOrder     = false,
        formData              = formData
      )

      testWithSimpleValues(
        // < modification date of document 4
        searchRequest         = formDataAndDates => searchRequest(lastModifiedLtOpt = Some(formDataAndDates.map(_._2).apply(3).lastModifiedBy)),
        expectedDocumentNames = List("1", "2", "3"),
        testDocumentOrder     = false,
        formData              = formData
      )
    }

    it("returns correct results when sorting") {
      def searchRequest(columnToSort: String, direction: String) =
        <search>{
            if (columnToSort == controlPath)
              baseParams.child ++
                <query path={controlPath} match="substring" sort={direction}>test</query>
            else
              baseParams.child ++
                <query path={controlPath} match="substring">test</query> ++
                <query metadata={columnToSort} sort={direction}/>
        }</search>.toDocument

      val formData = Seq(
        FormData("1", "test2", createdBy = "created-by-4", lastModifiedByOpt = "last-modified-by-4".some, workflowStageOpt = "workflow-stage-3".some),
        FormData("2", "test3", createdBy = "created-by-2", lastModifiedByOpt = "last-modified-by-1".some, workflowStageOpt = "workflow-stage-4".some),
        FormData("3", "test4", createdBy = "created-by-1", lastModifiedByOpt = "last-modified-by-3".some, workflowStageOpt = "workflow-stage-2".some),
        FormData("4", "test1", createdBy = "created-by-3", lastModifiedByOpt = "last-modified-by-2".some, workflowStageOpt = "workflow-stage-1".some)
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest("created", "asc"),
        expectedDocumentNames = List("1", "2", "3", "4"),
        testDocumentOrder     = true,
        formData              = formData
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest("created", "desc"),
        expectedDocumentNames = List("4", "3", "2", "1"),
        testDocumentOrder     = true,
        formData              = formData
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest("last-modified", "asc"),
        expectedDocumentNames = List("1", "2", "3", "4"),
        testDocumentOrder     = true,
        formData              = formData
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest("last-modified", "desc"),
        expectedDocumentNames = List("4", "3", "2", "1"),
        testDocumentOrder     = true,
        formData              = formData
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest("created-by", "asc"),
        expectedDocumentNames = List("3", "2", "4", "1"),
        testDocumentOrder     = true,
        formData              = formData
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest("created-by", "desc"),
        expectedDocumentNames = List("1", "4", "2", "3"),
        testDocumentOrder     = true,
        formData              = formData
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest("last-modified-by", "asc"),
        expectedDocumentNames = List("2", "4", "3", "1"),
        testDocumentOrder     = true,
        formData              = formData
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest("last-modified-by", "desc"),
        expectedDocumentNames = List("1", "3", "4", "2"),
        testDocumentOrder     = true,
        formData              = formData
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest("workflow-stage", "asc"),
        expectedDocumentNames = List("4", "3", "1", "2"),
        testDocumentOrder     = true,
        formData              = formData
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest("workflow-stage", "desc"),
        expectedDocumentNames = List("2", "1", "3", "4"),
        testDocumentOrder     = true,
        formData              = formData
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest(controlPath, "asc"),
        expectedDocumentNames = List("4", "1", "2", "3"),
        testDocumentOrder     = true,
        formData              = formData
      )

      testWithSimpleValues(
        searchRequest         = _ => searchRequest(controlPath, "desc"),
        expectedDocumentNames = List("3", "2", "1", "4"),
        testDocumentOrder     = true,
        formData              = formData
      )
    }

    it("returns correct results when sorting by a repeated control") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition") { (_, provider) =>

          val testForm     = TestForm(provider, controls = Seq(TestForm.Control("control 1"), TestForm.Control("control 2", repeated = true)))
          val control1Path = testForm.controlPath(0)
          val control2Path = testForm.controlPath(1)
          val version      = Specific(1)

          testForm.putFormDefinition(version)

          val documents = Seq(
            "1" -> Seq(Seq("one"),   Seq("a2", "a1")),
            "2" -> Seq(Seq("two"),   Seq("d", "b")),
            "3" -> Seq(Seq("three"), Seq("c")),
            "4" -> Seq(Seq("four"),  Seq("e1", "e2"))
          )

          documents.foreach { case (id, valuesPerControl) =>
            testForm.putSingleFormDataRepeated(
              version          = version,
              id               = id,
              valuesPerControl = valuesPerControl,
              update           = false,
              credentialsOpt   = TestForm.credentials("user").some
            )
          }

          def searchRequest(direction: String, pageNumber: Int): Document =
            <search>
              <query/>
              <query path={control1Path}/>
              <query path={control2Path} sort={direction}/>
              <drafts>include</drafts>
              <page-size>2</page-size>
              <page-number>{pageNumber}</page-number>
              <lang>en</lang>
            </search>.toDocument

          def assertSearch(direction: String, pageNumber: Int, expectedDocuments: List[(String, List[String])]): Unit =
            eventually(timeout(Span(10, Seconds)), interval(Span(1, Second))) {
              assertCall(
                actualRequest = HttpCall.SolicitedRequest(
                  path    = HttpCall.searchURL(provider),
                  version = Unspecified,
                  method  = POST,
                  body    = Some(HttpCall.XML(searchRequest(direction, pageNumber)))
                ),
                assertResponse = actualResponse => {
                  assert(actualResponse.code == StatusCode.Ok)
                  val root = IOSupport.readOrbeonDom(new ByteArrayInputStream(actualResponse.body)).getRootElement
                  assert(root.attributeValue("search-total") == "4")
                  val actualDocuments =
                    root.elements("document").map { doc =>
                      doc.attributeValue("name") -> doc.element("details").elements("detail").map(_.getText).toList
                    }.toList
                  assert(actualDocuments == expectedDocuments)
                }
              )
            }

          assertSearch("asc",  pageNumber = 1, List("1" -> List("one",   "a2, a1"), "2" -> List("two",   "d, b")))
          assertSearch("asc",  pageNumber = 2, List("3" -> List("three", "c"),      "4" -> List("four",  "e1, e2")))
          assertSearch("desc", pageNumber = 1, List("4" -> List("four",  "e1, e2"), "2" -> List("two",   "d, b")))
          assertSearch("desc", pageNumber = 2, List("3" -> List("three", "c"),      "1" -> List("one",   "a2, a1")))
        }
      }
    }

    it("sorts decimal controls by numeric value (#8241)") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition") { (_, provider) =>

          val testForm   = TestForm(provider, controls = Seq(TestForm.Control("amount", xsType = Some("xf:decimal"))))
          val amountPath = testForm.controlPath(0)
          val version    = Specific(1)
          val invalidId  = "6"

          testForm.putFormDefinition(version)

          val documents = Seq(
            "1"       -> "1350",
            "2"       -> "24600",
            "3"       -> "2890",
            "4"       -> "-5",
            "5"       -> "0.75",
            invalidId -> "abc"
          )

          documents.foreach { case (id, value) =>
            testForm.putSingleFormData(
              version        = version,
              id             = id,
              values         = Seq(value),
              update         = false,
              credentialsOpt = TestForm.credentials("user").some
            )
          }

          def searchRequest(direction: String): Document =
            <search>
              <query/>
              <query path={amountPath} sort={direction}/>
              <drafts>include</drafts>
              <page-size>10</page-size>
              <page-number>1</page-number>
              <lang>en</lang>
            </search>.toDocument

          def assertSearch(direction: String, expectedValidIds: List[String]): Unit =
            eventually(timeout(Span(10, Seconds)), interval(Span(1, Second))) {
              assertCall(
                actualRequest = HttpCall.SolicitedRequest(
                  path    = HttpCall.searchURL(provider),
                  version = Unspecified,
                  method  = POST,
                  body    = Some(HttpCall.XML(searchRequest(direction)))
                ),
                assertResponse = actualResponse => {
                  assert(actualResponse.code == StatusCode.Ok)
                  val root      = IOSupport.readOrbeonDom(new ByteArrayInputStream(actualResponse.body)).getRootElement
                  val actualIds = root.elements("document").map(_.attributeValue("name")).toList
                  assert(root.attributeValue("search-total") == documents.size.toString)
                  assert(actualIds.filterNot(_ == invalidId) == expectedValidIds)
                  assert(actualIds.headOption.contains(invalidId) || actualIds.lastOption.contains(invalidId))
                }
              )
            }

          assertSearch("asc",  List("4", "5", "1", "3", "2"))
          assertSearch("desc", List("2", "3", "1", "5", "4"))
        }
      }
    }

    it("returns search-drafts-total across paginated results") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition") { (_, provider) =>

          val testForm    = TestForm(provider, controls = Seq(TestForm.Control("control 1")))
          val controlPath = testForm.controlPath(0)
          val version     = Specific(1)
          val userCreds   = TestForm.credentials("user").some

          testForm.putFormDefinition(version)

          testForm.putSingleFormData(version, id = "1", values = Seq("alpha"), update = false, credentialsOpt = userCreds)
          testForm.putSingleFormData(version, id = "2", values = Seq("beta"),  update = false, credentialsOpt = userCreds)
          HttpAssert.put(
            url          = HttpCall.crudURLPrefix(testForm.appForm) + "draft/3/data.xml",
            version      = version,
            body         = HttpCall.XML(testForm.formDataRepeated(Seq(Seq("gamma")))),
            expectedCode = StatusCode.Created,
            credentials  = userCreds
          )

          def assertCounts(draftsMode: String, pageNumber: Int, expectedTotal: Int, expectedDraftsTotal: Int, expectedDraftOnPage: Boolean): Unit =
            eventually(timeout(Span(10, Seconds)), interval(Span(1, Second))) {
              val req =
                <search>
                  <query/>
                  <query path={controlPath} sort="asc"/>
                  <drafts>{draftsMode}</drafts>
                  <page-size>1</page-size>
                  <page-number>{pageNumber}</page-number>
                  <lang>en</lang>
                </search>.toDocument

              assertCall(
                actualRequest = HttpCall.SolicitedRequest(
                  path        = HttpCall.searchURL(provider),
                  version     = Unspecified,
                  method      = POST,
                  body        = Some(HttpCall.XML(req)),
                  credentials = userCreds
                ),
                assertResponse = actualResponse => {
                  assert(actualResponse.code == StatusCode.Ok)
                  val root = IOSupport.readOrbeonDom(new ByteArrayInputStream(actualResponse.body)).getRootElement
                  assert(root.attributeValue("search-total").toInt == expectedTotal)
                  assert(root.attributeValue("search-drafts-total").toInt == expectedDraftsTotal)
                  val hasDraftOnPage = root.elements("document").exists(_.attributeValue("draft") == "true")
                  assert(hasDraftOnPage == expectedDraftOnPage)
                }
              )
            }

          // Page 1 ("alpha") and Page 2 ("beta") have no draft rows on the page, yet still report `search-drafts-total="1"`
          assertCounts("include", pageNumber = 1, expectedTotal = 3, expectedDraftsTotal = 1, expectedDraftOnPage = false)
          assertCounts("include", pageNumber = 2, expectedTotal = 3, expectedDraftsTotal = 1, expectedDraftOnPage = false)
          assertCounts("include", pageNumber = 3, expectedTotal = 3, expectedDraftsTotal = 1, expectedDraftOnPage = true)
          assertCounts("exclude", pageNumber = 1, expectedTotal = 2, expectedDraftsTotal = 0, expectedDraftOnPage = false)
        }
      }
    }

    def expectStatusCode(
      path          : String,
      searchRequest : Document,
      code          : Int,
      contentType   : Check[String] = Check.Ignore
    )(implicit
      safeRequestCtx: SafeRequestContext
    ): Unit =
      HttpCall.assertCall(
        HttpCall.SolicitedRequest(
          path    = path,
          version = Specific(1),
          method  = POST,
          body    = Some(HttpCall.XML(searchRequest))
        ),
        HttpCall.ExpectedResponse(code = code, contentType = contentType)
      )

    it("returns an error when specifying an invalid metadata attribute") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition") { (connection, provider) =>

          val SearchURL = HttpCall.searchURL(provider)

          val searchRequest =
            <search>{
              baseParams.child ++
                <query path={controlPath} match="substring">test</query> ++
                <query metadata="invalid-metadata" match="exact">test</query>
            }</search>.toDocument

          expectStatusCode(SearchURL, searchRequest, StatusCode.BadRequest)
        }
      }
    }

    it("returns an error when specifying an invalid match attribute") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition") { (connection, provider) =>

          val SearchURL = HttpCall.searchURL(provider)

          def searchRequest(metadata: String, `match`: String, value: String) =
            <search>{
              baseParams.child ++
                <query path={controlPath} match="substring">test</query> ++
                <query metadata={metadata} match={`match`}>{value}</query>
              }</search>.toDocument

          val TestString = "string"

          for (metadata <- Seq("created-by", "last-modified-by", "workflow-stage")) {
            expectStatusCode(SearchURL, searchRequest(metadata, "gte",   TestString), code = StatusCode.BadRequest)
            expectStatusCode(SearchURL, searchRequest(metadata, "lt",    TestString), code = StatusCode.BadRequest)
            expectStatusCode(SearchURL, searchRequest(metadata, "exact", TestString), code = StatusCode.Ok, contentType = Check.Some(ContentTypes.XmlContentType))
          }

          val TestDateTime = "2024-12-31T01:30:00.000Z"

          for (metadata <- Seq("created", "last-modified")) {
            expectStatusCode(SearchURL, searchRequest(metadata, "gte",   TestDateTime), code = StatusCode.Ok, contentType = Check.Some(ContentTypes.XmlContentType))
            expectStatusCode(SearchURL, searchRequest(metadata, "lt",    TestDateTime), code = StatusCode.Ok, contentType = Check.Some(ContentTypes.XmlContentType))
            expectStatusCode(SearchURL, searchRequest(metadata, "exact", TestDateTime), code = StatusCode.BadRequest)
          }
        }
      }
    }

    it("returns an error when specifying an invalid sort attribute") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition") { (connection, provider) =>

          val SearchURL = HttpCall.searchURL(provider)

          val searchRequest =
            <search>{
              baseParams.child ++
                <query path={controlPath} match="substring" sort="sort">test</query>
              }</search>.toDocument

          expectStatusCode(SearchURL, searchRequest, code = StatusCode.BadRequest)
        }
      }
    }

    it("returns an error when specifying more than one sort attributes") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition") { (connection, provider) =>

          val SearchURL = HttpCall.searchURL(provider)

          val searchRequestSortByControl =
            <search>{
              baseParams.child ++
                <query path={controlPath} match="substring" sort="desc">test</query> ++
                <query metadata="created-by" match="exact">test</query>
              }</search>.toDocument

          expectStatusCode(SearchURL, searchRequestSortByControl, code = StatusCode.Ok, contentType = Check.Some(ContentTypes.XmlContentType))

          val searchRequestSortByMetadata =
            <search>{
              baseParams.child ++
                <query path={controlPath} match="substring">test</query> ++
                <query metadata="created-by" match="exact" sort="asc">test</query>
              }</search>.toDocument

          expectStatusCode(SearchURL, searchRequestSortByMetadata, code = StatusCode.Ok, contentType = Check.Some(ContentTypes.XmlContentType))

          val searchRequestSortByBoth =
            <search>{
              baseParams.child ++
                <query path={controlPath} match="substring" sort="asc">test</query> ++
                <query metadata="created-by" match="exact" sort="desc">test</query>
              }</search>.toDocument

          expectStatusCode(SearchURL, searchRequestSortByBoth, code = StatusCode.BadRequest)
        }
      }
    }

    it("returns an error when specifying a metadata query value without a match operator") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition") { (connection, provider) =>

          val SearchURL = HttpCall.searchURL(provider)

          val searchRequestSortOnly =
            <search>{
              baseParams.child ++
                <query path={controlPath} match="substring">test</query> ++
                <query metadata="created-by" sort="asc"/>
              }</search>.toDocument

          expectStatusCode(SearchURL, searchRequestSortOnly, code = StatusCode.Ok, contentType = Check.Some(ContentTypes.XmlContentType))

          val searchRequestValueOnly =
            <search>{
              baseParams.child ++
                <query path={controlPath} match="substring">test</query> ++
                <query metadata="created-by">test</query>
              }</search>.toDocument

          expectStatusCode(SearchURL, searchRequestValueOnly, code = StatusCode.BadRequest)

          val searchRequestBoth =
            <search>{
              baseParams.child ++
                <query path={controlPath} match="substring">test</query> ++
                <query metadata="created-by" sort="desc">test</query>
              }</search>.toDocument

          expectStatusCode(SearchURL, searchRequestBoth, code = StatusCode.BadRequest)
        }
      }
    }
  }

  describe("Indexing") {

    it("must clear or rebuild the index when the form definition is deleted or recreated (#6915)") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition") { (connection, provider) =>

          val testForm  = TestForm(provider, controls = Seq(TestForm.Control("control label")))
          val SpecificVersion1   = Version.Specific(1)

          def readCount(tableName: String, deleted: Option[Boolean] = None): Int = {
            val sql =
              s"""SELECT count(*) count
                 |  FROM $tableName
                 | WHERE app          = '${testForm.appForm.app}'
                 |   AND form         = '${testForm.appForm.form}'
                 |   AND form_version = ${SpecificVersion1.version}
                 |   ${deleted match {
                   case Some(d) => s"AND deleted = '${if (d) "Y" else "N"}'"
                   case None    => ""
                 }}
               """.stripMargin
            useAndClose(connection.prepareStatement(sql)) { ps =>
              useAndClose(ps.executeQuery()) { rs =>
                rs.next()
                rs.getInt("count")
              }
            }
          }

          def readCountFromIndex: Int = {
            val sql =
              s"""SELECT count(*) count
                 |  FROM orbeon_i_control_text
                 | WHERE data_id in (
                 |   SELECT data_id FROM orbeon_i_current
                 |   WHERE app          = '${testForm.appForm.app}'
                 |     AND form         = '${testForm.appForm.form}'
                 |     AND form_version = ${SpecificVersion1.version}
                 | )
               """.stripMargin
            useAndClose(connection.prepareStatement(sql)) { ps =>
              useAndClose(ps.executeQuery()) { rs =>
                rs.next()
                rs.getInt("count")
              }
            }
          }

          val DataCount = 225

          testForm.putFormDefinition(SpecificVersion1)
          testForm.putFormData(SpecificVersion1, 1 to DataCount map (i => FormData(i.toString, s"v$i")))

          // 1. Test that form data is indexed
          assert(readCount("orbeon_i_current") == DataCount)
          assert(readCount("orbeon_form_data") == DataCount)
          assert(readCountFromIndex == DataCount)

          // 2. Delete form definition
          val formURL = HttpCall.crudURLPrefix(provider) + "form/form.xhtml"
          HttpAssert.del(formURL, SpecificVersion1, StatusCode.NoContent)

          // 3. Test that index tables are now empty, but the data is still there
          assert(readCount("orbeon_i_current") == 0)
          assert(readCount("orbeon_form_data") == DataCount)
          assert(readCountFromIndex == 0)

          // 4. Put form definition again and test that data is indexed again
          testForm.putFormDefinition(SpecificVersion1)

          assert(readCount("orbeon_i_current") == DataCount)
          assert(readCount("orbeon_form_data") == DataCount)
          assert(readCountFromIndex == DataCount)

          // 5. Call indexing API to rebuild the index
          assertCall(
            actualRequest = HttpCall.SolicitedRequest(
              path    = HttpCall.reindexURL(provider, testForm.appForm.form),
              version = SpecificVersion1,
              method  = HttpMethod.POST
            ),
            assertResponse = actualResponse => {
              assert(actualResponse.code == StatusCode.Ok)
            }
          )

          // 6. Test that data is still indexed (should not change, would be nice to have a way to check that the index was rebuilt)
          assert(readCount("orbeon_i_current") == DataCount)
          assert(readCount("orbeon_form_data") == DataCount)
          assert(readCountFromIndex == DataCount)

          // 7. Batch delete data
          assertCall(
            actualRequest = HttpCall.SolicitedRequest(
              path    = HttpCall.batchDeleteURL(provider, testForm.appForm.form),
              version = SpecificVersion1,
              method  = HttpMethod.DELETE
            ),
            assertResponse = actualResponse => {
              assert(actualResponse.code == StatusCode.Ok)
            }
          )

          assert(readCount("orbeon_i_current") == 0)
          assert(readCount("orbeon_form_data", deleted = Some(false)) == DataCount)
          assert(readCountFromIndex == 0)
        }
      }
    }

    it("must support around-document neighbor lookup and fallback position") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("around-document search") { (_, provider) =>
          val testForm = TestForm(provider, controls = Seq(TestForm.Control("label")))
          val version  = Specific(1)

          testForm.putFormDefinition(version)

          val docs = List(
            FormData(id = "doc-a", singleControlValue = "Alpha"),
            FormData(id = "doc-b", singleControlValue = "Bravo"),
            FormData(id = "doc-c", singleControlValue = "Charlie"),
            FormData(id = "doc-d", singleControlValue = "Delta")
          )
          testForm.putFormData(version, docs)

          def aroundSearch(docId: String, fallbackPosOpt: Option[Int] = None, filterOpt: Option[String] = None): Document =
            NodeConversions.elemToOrbeonDom(
              <search>
                <query path="section-1/control-1" match="substring" sort="asc">{filterOpt.getOrElse("")}</query>
                <around-document id={docId} draft="false" position={fallbackPosOpt.map(_.toString).orNull}/>
                <page-size>10</page-size>
                <page-number>1</page-number>
              </search>
            )

          def assertAround(
            req              : Document,
            expectedTotal    : Int,
            expectedCurrent  : Option[Int],
            expectedFirst    : Option[(String, Int)],
            expectedPrev     : Option[(String, Int)],
            expectedNext     : Option[(String, Int)],
            expectedLast     : Option[(String, Int)]
          ): Unit =
            assertCall(
              actualRequest = HttpCall.SolicitedRequest(
                path    = HttpCall.searchURL(provider),
                version = Unspecified,
                method  = POST,
                body    = Some(HttpCall.XML(req))
              ),
              assertResponse = actualResponse => {
                assert(actualResponse.code == StatusCode.Ok)
                val root = IOSupport.readOrbeonDom(new ByteArrayInputStream(actualResponse.body)).getRootElement
                assert(root.attributeValue("around-document-supported") == "true")
                assert(root.attributeValue("search-total").toInt == expectedTotal)
                assert(Option(root.attributeValue("current-position")).map(_.toInt) == expectedCurrent)

                val byRel = root.elements("document").map { e =>
                  e.attributeValue("relation") -> (e.attributeValue("name"), e.attributeValue("position").toInt)
                }.toMap

                assert(byRel.get("first")    == expectedFirst)
                assert(byRel.get("previous") == expectedPrev)
                assert(byRel.get("next")     == expectedNext)
                assert(byRel.get("last")     == expectedLast)
              }
            )

          // First item (Alpha): no first/prev, next is Bravo (pos 2), last is Delta (pos 4)
          assertAround(aroundSearch("doc-a"), 4, Some(1), None, None, Some("doc-b" -> 2), Some("doc-d" -> 4))

          // Middle item (Bravo): first/prev is Alpha (1), next is Charlie (3), last is Delta (4)
          assertAround(aroundSearch("doc-b"), 4, Some(2), Some("doc-a" -> 1), Some("doc-a" -> 1), Some("doc-c" -> 3), Some("doc-d" -> 4))

          // Last item (Delta): first is Alpha (1), prev is Charlie (3), no next/last
          assertAround(aroundSearch("doc-d"), 4, Some(4), Some("doc-a" -> 1), Some("doc-c" -> 3), None, None)

          // Filtered search ("l" matches Alpha, Charlie, Delta): Charlie is pos 2 of 3
          assertAround(aroundSearch("doc-c", filterOpt = Some("l")), 3, Some(2), Some("doc-a" -> 1), Some("doc-a" -> 1), Some("doc-d" -> 3), Some("doc-d" -> 3))

          // Missing document with fallback position 2: first/prev is pos 1 (Alpha), next is pos 2 (Bravo), last is pos 4 (Delta)
          assertAround(aroundSearch("doc-missing", fallbackPosOpt = Some(2)), 4, None, Some("doc-a" -> 1), Some("doc-a" -> 1), Some("doc-b" -> 2), Some("doc-d" -> 4))

          // Missing document with fallback position past end (5): first is pos 1 (Alpha), prev is pos 4 (Delta), no next/last
          assertAround(aroundSearch("doc-missing", fallbackPosOpt = Some(5)), 4, None, Some("doc-a" -> 1), Some("doc-d" -> 4), None, None)
        }
      }
    }

    it("indexes multiple-attachment <_> child elements as separate values") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("multiple-attachment <_> indexing") { (_, provider) =>
          val testForm = TestForm(provider, controls = Seq(TestForm.Control("Gallery")))
          val version  = Specific(1)

          testForm.putFormDefinition(version)

          val uri1 = s"/fr/service/persistence/crud/${provider.entryName}/form/data/doc-multi/img-1.bin"
          val uri2 = s"/fr/service/persistence/crud/${provider.entryName}/form/data/doc-multi/img-2.bin"
          val uri3 = s"/fr/service/persistence/crud/${provider.entryName}/form/data/doc-multi/img-3.bin"

          val multiDoc =
            <form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0">
              <section-1>
                <control-1>
                  <_ filename="one.webp" mediatype="image/webp" size="100">{uri1}</_>
                  <_ filename="two.webp" mediatype="image/webp" size="200">{uri2}</_>
                  <_ filename="three.webp" mediatype="image/webp" size="300">{uri3}</_>
                </control-1>
              </section-1>
            </form>.toDocument

          HttpAssert.put(
            url          = testForm.formDataURL("doc-multi"),
            version      = version,
            body         = HttpCall.XML(multiDoc),
            expectedCode = StatusCode.Created
          )

          val searchRequest =
            <search>
              <query/>
              <query path="section-1/control-1"/>
              <drafts>include</drafts>
              <page-size>10</page-size>
              <page-number>1</page-number>
              <lang>en</lang>
            </search>.toDocument

          eventually(timeout(Span(10, Seconds)), interval(Span(1, Second))) {
            assertCall(
              actualRequest = HttpCall.SolicitedRequest(
                path    = HttpCall.searchURL(provider),
                version = Unspecified,
                method  = POST,
                body    = Some(HttpCall.XML(searchRequest))
              ),
              assertResponse = actualResponse => {
                assert(actualResponse.code == StatusCode.Ok)
                val root   = IOSupport.readOrbeonDom(new ByteArrayInputStream(actualResponse.body)).getRootElement
                val detail = root.element("document").element("details").element("detail").getText
                assert(detail == s"$uri1, $uri2, $uri3")
              }
            )
          }
        }
      }
    }

    it("supports localized indexed values with specific lang, fallback, sorting, wildcard `*`, and empty lang (#8192)") {
      withTestSafeRequestContext { implicit safeRequestCtx =>
        Connect.withOrbeonTables("form definition") { (_, provider) =>
          val testForm = TestForm(
            provider,
            controls = Seq(
              TestForm.Control("control-1"),
              TestForm.Control("control-2")
            )
          )
          val version = Specific(1)
          testForm.putFormDefinition(version)

          val docs = Seq(
            "doc-1" ->
              <form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0">
                <section-1>
                  <control-1 xml:lang="en">Zebra</control-1>
                  <control-1 xml:lang="fr">Abeille</control-1>
                  <control-2>plain-1</control-2>
                </section-1>
              </form>.toDocument,
            "doc-2" ->
              <form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0">
                <section-1>
                  <control-1 xml:lang="en">Apple</control-1>
                  <control-1 xml:lang="fr">Zèbre</control-1>
                  <control-2>plain-2</control-2>
                </section-1>
              </form>.toDocument,
            "doc-3" ->
              <form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0">
                <section-1>
                  <control-1 xml:lang="de">Mitte</control-1>
                  <control-1 xml:lang="fr"/>
                  <control-2>plain-3</control-2>
                </section-1>
              </form>.toDocument
          )

          docs.foreach { case (docId, doc) =>
            HttpAssert.put(
              url          = testForm.formDataURL(docId),
              version      = version,
              body         = HttpCall.XML(doc),
              expectedCode = StatusCode.Created
            )
          }

          def runSearch(
            langElem    : scala.xml.Elem,
            sortOpt     : Option[String] = None,
            filterOpt   : Option[String] = None
          ): List[(String, List[(String, Option[String], String)])] = {
            val queryElem =
              <query
                path="section-1/control-1"
                match={filterOpt.map(_ => "substring").orNull}
                sort={sortOpt.orNull}>{filterOpt.getOrElse("")}</query>

            val searchRequest =
              <search>
                <query/>
                {queryElem}
                <query path="section-1/control-2"/>
                <drafts>include</drafts>
                <page-size>10</page-size>
                <page-number>1</page-number>
                {langElem}
              </search>.toDocument

            var parsed: List[(String, List[(String, Option[String], String)])] = Nil

            assertCall(
              actualRequest = HttpCall.SolicitedRequest(
                path    = HttpCall.searchURL(provider),
                version = Unspecified,
                method  = POST,
                body    = Some(HttpCall.XML(searchRequest))
              ),
              assertResponse = actualResponse => {
                assert(actualResponse.code == StatusCode.Ok)
                val root = IOSupport.readOrbeonDom(new ByteArrayInputStream(actualResponse.body)).getRootElement
                parsed = root.elements("document").map { docElem =>
                  val name    = docElem.attributeValue("name")
                  val details = docElem.element("details").elements("detail").map { detailElem =>
                    val path    = detailElem.attributeValue("path")
                    val langOpt = Option(detailElem.attributeValue(org.orbeon.oxf.xml.XMLConstants.XML_LANG_QNAME))
                    (path, langOpt, detailElem.getText)
                  }.toList
                  name -> details
                }.toList
              }
            )
            parsed
          }

          // 1. Specific language `en` + ascending sort
          val enAsc = runSearch(<lang>en</lang>, sortOpt = Some("asc"))
          assert(enAsc.map(_._1) == List("doc-2", "doc-3", "doc-1"))
          assert(enAsc.toMap.apply("doc-1") == List(("section-1/control-1", Some("en"), "Zebra"), ("section-1/control-2", None, "plain-1")))
          assert(enAsc.toMap.apply("doc-2") == List(("section-1/control-1", Some("en"), "Apple"), ("section-1/control-2", None, "plain-2")))
          assert(enAsc.toMap.apply("doc-3") == List(("section-1/control-1", Some("de"), "Mitte"), ("section-1/control-2", None, "plain-3")))

          // 2. Specific language `fr` + ascending and descending sort (blank `fr` on doc-3 falls back to `de`)
          val frAsc = runSearch(<lang>fr</lang>, sortOpt = Some("asc"))
          assert(frAsc.map(_._1) == List("doc-1", "doc-3", "doc-2"))
          assert(frAsc.toMap.apply("doc-1") == List(("section-1/control-1", Some("fr"), "Abeille"), ("section-1/control-2", None, "plain-1")))
          assert(frAsc.toMap.apply("doc-2") == List(("section-1/control-1", Some("fr"), "Zèbre"),   ("section-1/control-2", None, "plain-2")))
          assert(frAsc.toMap.apply("doc-3") == List(("section-1/control-1", Some("de"), "Mitte"),   ("section-1/control-2", None, "plain-3")))

          val frDesc = runSearch(<lang>fr</lang>, sortOpt = Some("desc"))
          assert(frDesc.map(_._1) == List("doc-2", "doc-3", "doc-1"))

          // 3. Wildcard `*` returns all languages separately with `xml:lang`, while non-localized control stays untagged
          val allLangs = runSearch(<lang>*</lang>).toMap
          assert(allLangs("doc-1") == List(
            ("section-1/control-1", Some("en"), "Zebra"),
            ("section-1/control-1", Some("fr"), "Abeille"),
            ("section-1/control-2", None,       "plain-1")
          ))
          assert(allLangs("doc-2") == List(
            ("section-1/control-1", Some("en"), "Apple"),
            ("section-1/control-1", Some("fr"), "Zèbre"),
            ("section-1/control-2", None,       "plain-2")
          ))
          assert(allLangs("doc-3") == List(
            ("section-1/control-1", Some("de"), "Mitte"),
            ("section-1/control-2", None,       "plain-3")
          ))

          // 4. Empty `<lang/>` preserves legacy comma-joined output without `xml:lang`
          val noLang = runSearch(<lang/>).toMap
          assert(noLang("doc-1") == List(("section-1/control-1", None, "Zebra, Abeille"), ("section-1/control-2", None, "plain-1")))
          assert(noLang("doc-3") == List(("section-1/control-1", None, "Mitte"),          ("section-1/control-2", None, "plain-3")))

          // 5. Column filter matches across languages (including fallback-displayed values)
          val filterFallback = runSearch(<lang>fr</lang>, filterOpt = Some("Mitte"))
          assert(filterFallback.map(_._1) == List("doc-3"))

          val filterOtherLang = runSearch(<lang>fr</lang>, filterOpt = Some("Zebra"))
          assert(filterOtherLang.map(_._1) == List("doc-1"))
          assert(filterOtherLang.head._2.head == ("section-1/control-1", Some("fr"), "Abeille"))
        }
      }
    }
  }

  def testWithSimpleValues(
    searchRequest        : Seq[(FormData, FormDataDates)] => Document,
    expectedDocumentNames: List[String],
    testDocumentOrder    : Boolean,
    formData             : Seq[FormData],
    providers            : Option[List[Provider]] = None
  ): Unit =
    withTestSafeRequestContext { implicit safeRequestCtx =>
      Connect.withOrbeonTables("form definition") { (connection, provider) =>
        if (providers.forall(_.contains(provider))) {
          val testForm  = TestForm(provider, controls = Seq(TestForm.Control("control label")))
          val version   = Specific(1)

          testForm.putFormDefinition(version)

          // Create the form data and retrieve creation/modification dates
          val formDataDates = testForm.putFormData(version, formData, returnDates = true)

          // Use `eventually` clause mainly for SQL Server, which doesn't update its indexes during several seconds after
          // the form data has been created
          eventually(timeout(Span(10, Seconds)), interval(Span(1, Second))) {
            assertCall(
              actualRequest = HttpCall.SolicitedRequest(
                path              = HttpCall.searchURL(provider),
                version           = Unspecified,
                method            = POST,
                body              = Some(HttpCall.XML(searchRequest(formData.zip(formDataDates)))),
                xmlResponseFilter = Some(searchResultFilter)
              ),
              assertResponse = actualResponse => {
                // Extract document names from the response
                val resultDoc     = IOSupport.readOrbeonDom(new ByteArrayInputStream(actualResponse.body))
                val root          = resultDoc.getRootElement
                val documentNames = root.elements("document").map(_.attribute("name").getValue).toList

                if (testDocumentOrder) {
                  assert(documentNames == expectedDocumentNames)
                } else {
                  assert(documentNames.toSet == expectedDocumentNames.toSet)
                }

                for {
                  document <- root.elements("document")
                  name      = document.attribute("name").getValue
                  details  <- document.elements("details")
                  detail   <- details.elements("detail")
                  value     = detail.getText
                } {
                  // Make sure the returned values are correct
                  assert(formData.find(_.id == name).get.singleControlValue == value)
                }
              }
            )
          }
        }
      }
    }

  // Filter the search results by removing the date attributes on the 'document' elements and by sorting the 'document'
  // elements by name
  def searchResultFilter(document: Document): Document = {
    import scala.xml.*

    def withFilteredAttributes(elem: Elem): Elem = {
      val attributesToRemove =
        Set("created", "last-modified", "operations", "created-by", "last-modified-by", "workflow-stage")

      val filteredAttributes = elem.attributes.filter {
        case Attribute(key, _, _) if attributesToRemove.contains(key) => false
        case _                                                        => true
      }
      elem.copy(attributes = filteredAttributes)
    }

    def sortedByNameAttribute(elems: Seq[Elem]): Seq[Elem] =
      elems.sortBy {
        _.attribute("name") match {
          case Some(attributeSeq) if attributeSeq.nonEmpty => attributeSeq.head.text
          case _                                           => ""
        }
      }

    val rootElem                = XML.loadString(document.getRootElement.serializeToString())
    val filteredResultDocuments = sortedByNameAttribute(rootElem.child.collect { case elem: Elem => elem }.map(withFilteredAttributes))

    NodeConversions.elemToOrbeonDom(rootElem.copy(child = filteredResultDocuments))
  }
}
