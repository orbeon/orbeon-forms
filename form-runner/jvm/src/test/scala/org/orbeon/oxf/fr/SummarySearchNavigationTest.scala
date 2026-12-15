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

import cats.implicits.catsSyntaxOptionId
import org.orbeon.oxf.externalcontext.{Credentials, SimpleRole, UserAndGroup}
import org.orbeon.oxf.fr.SummarySearchContext.AroundDoc
import org.orbeon.oxf.fr.permission.{AnyOperation, Operation, Operations, SpecificOperations}
import org.orbeon.oxf.fr.persistence.api.PersistenceApi
import org.orbeon.oxf.fr.persistence.api.PersistenceApi.{SearchNeighbor, SearchNeighbors}
import org.orbeon.oxf.fr.process.SimpleProcess
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.model.XFormsInstance
import org.orbeon.scaxon.NodeConversions
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import scala.util.Success


class SummarySearchNavigationTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  private val appForm = AppForm("acme", "order")
  private val encoded = "e30"

  describe("SummarySearchNavigation.buildNeighborHref") {

    it("keeps edit mode when update is allowed and falls back to view when only read is allowed") {
      val editable = SearchNeighbor("doc-2", isDraft = false, Some(AnyOperation), position = 2)
      assert(
        SummarySearchNavigation.buildNeighborHref(appForm, "edit", editable, encoded)
          .contains("/fr/acme/order/edit/doc-2?fr-search=e30&fr-search-pos=2")
      )

      val readOnly = SearchNeighbor("doc-3", isDraft = false, Some(SpecificOperations(Set(Operation.Read))), position = 3)
      assert(
        SummarySearchNavigation.buildNeighborHref(appForm, "edit", readOnly, encoded)
          .contains("/fr/acme/order/view/doc-3?fr-search=e30&fr-search-pos=3")
      )

      val noAccess = SearchNeighbor("doc-4", isDraft = false, Some(SpecificOperations(Set.empty)), position = 4)
      assert(SummarySearchNavigation.buildNeighborHref(appForm, "edit", noAccess, encoded).isEmpty)
    }

    it("keeps view mode when currently in view mode and includes draft=true for drafts") {
      val draftNeighbor = SearchNeighbor("doc-5", isDraft = true, Some(AnyOperation), position = 5)
      assert(
        SummarySearchNavigation.buildNeighborHref(appForm, "view", draftNeighbor, encoded)
          .contains("/fr/acme/order/view/doc-5?draft=true&fr-search=e30&fr-search-pos=5")
      )
    }
  }

  describe("PersistenceApi.findNeighborsInPagedResponses (custom persistence fallback)") {

    def pageDoc(total: Int, docs: Seq[(String, Boolean)]): org.orbeon.oxf.util.StaticXPath.DocumentNodeInfoType =
      NodeConversions.elemToDocumentInfo(
        <documents search-total={total.toString}>{
          docs.map { case (id, draft) =>
            <document name={id} draft={draft.toString} operations="*"/>
          }
        }</documents>
      )

    it("finds neighbors across page boundaries and stops scanning early") {
      var fetchedPages = List.empty[Int]
      val p1 = pageDoc(5, List("d1" -> false, "d2" -> false))
      val p2 = pageDoc(5, List("d3" -> false, "d4" -> false))
      val p3 = pageDoc(5, List("d5" -> false))

      val result = PersistenceApi.findNeighborsInPagedResponses(
        firstPage     = p1,
        around        = AroundDoc("d2", isDraft = false, fallbackPosition = Some(2)),
        fetchNextPage = { p =>
          fetchedPages = fetchedPages :+ p
          Success(if (p == 2) p2 else p3)
        }
      ).get

      assert(result.total == 5)
      assert(result.currentPosition.contains(2))
      assert(result.first.map(n => (n.documentId, n.position)).contains(("d1", 1)))
      assert(result.previous.map(n => (n.documentId, n.position)).contains(("d1", 1)))
      assert(result.next.map(n => (n.documentId, n.position)).contains(("d3", 3)))
      assert(result.last.isEmpty) // did not fetch page 3 when fetchLast = false
      assert(fetchedPages == List(2)) // did not fetch page 3

      // When fetchLast = true, jumps directly to the last page
      var fetchedPagesWithLast = List.empty[Int]
      val resultWithLast = PersistenceApi.findNeighborsInPagedResponses(
        firstPage     = p1,
        around        = AroundDoc("d2", isDraft = false, fallbackPosition = Some(2)),
        fetchNextPage = { p =>
          fetchedPagesWithLast = fetchedPagesWithLast :+ p
          Success(if (p == 2) p2 else p3)
        },
        fetchLast     = true
      ).get
      assert(resultWithLast.first.map(n => (n.documentId, n.position)).contains(("d1", 1)))
      assert(resultWithLast.last.map(n => (n.documentId, n.position)).contains(("d5", 5)))
      assert(fetchedPagesWithLast == List(2, 3))
    }

    it("uses fallbackPosition when the current document is no longer in search results") {
      val p1 = pageDoc(4, List("d1" -> false, "d2" -> false, "d4" -> false, "d5" -> false))

      val result = PersistenceApi.findNeighborsInPagedResponses(
        firstPage     = p1,
        around        = AroundDoc("d3", isDraft = false, fallbackPosition = Some(3)),
        fetchNextPage = _ => fail("Should not fetch another page")
      ).get

      assert(result.total == 4)
      assert(result.currentPosition.isEmpty)
      assert(result.first.map(n => (n.documentId, n.position)).contains(("d1", 1)))
      assert(result.previous.map(n => (n.documentId, n.position)).contains(("d2", 2)))
      assert(result.next.map(n => (n.documentId, n.position)).contains(("d4", 3)))
      assert(result.last.map(n => (n.documentId, n.position)).contains(("d5", 4)))
    }

    it("handles first and last positions cleanly") {
      val p1 = pageDoc(2, List("d1" -> false, "d2" -> false))

      val first = PersistenceApi.findNeighborsInPagedResponses(
        p1, AroundDoc("d1", isDraft = false, None), _ => fail("unexpected")
      ).get
      assert(first.currentPosition.contains(1))
      assert(first.first.isEmpty)
      assert(first.previous.isEmpty)
      assert(first.next.map(_.documentId).contains("d2"))
      assert(first.last.map(_.documentId).contains("d2"))

      val last = PersistenceApi.findNeighborsInPagedResponses(
        p1, AroundDoc("d2", isDraft = false, None), _ => fail("unexpected")
      ).get
      assert(last.currentPosition.contains(2))
      assert(last.first.map(_.documentId).contains("d1"))
      assert(last.previous.map(_.documentId).contains("d1"))
      assert(last.next.isEmpty)
      assert(last.last.isEmpty)
    }
  }

  describe("Detail page mode change and request parameter handling with `fr-search`") {

    it("preserves single `fr-search` / `fr-search-pos` across `edit` -> `review` mode change and tolerates duplicate params") {
      withTempSQLite { connection =>
        val docId      = "b1a724db78a99a060adfd169db1ce31e0eb41f4f"
        val encodedCtx = SummarySearchContext.encode(SummarySearchContext(version = Some(1), lang = Some("en")))

        insertFormData(connection, AppForm("issue", "7343"), docId)

        // 1. Open in `edit` mode with `fr-search` & `fr-search-pos` and verify mode-change query params do not duplicate them
        val (processorService, editDocOpt, _) =
          runFormRunner(
            app        = "issue",
            form       = "7343",
            mode       = "edit",
            documentId = Some(docId),
            query      = List(
              SummarySearchContext.SearchParamName    -> encodedCtx,
              SummarySearchContext.SearchPosParamName -> "1"
            )
          )

        val editDoc = editDocOpt.get
        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService, editDoc) {
            implicit val frParams: FormRunnerParams = FormRunnerParams()
            val navRoot = editDoc.findObjectByEffectiveId("fr-search-navigation-instance").get.asInstanceOf[XFormsInstance].rootElement
            val searchNavParams = List(
              SummarySearchContext.SearchParamName    -> navRoot.elemValue("search-param"),
              SummarySearchContext.SearchPosParamName -> "3" // simulate updated fallback-position after save
            )
            val queryParams = SimpleProcess.buildModeChangeQueryParams(
              currentDataFormatVersion = DataFormatVersion.Edge,
              preserveRenderedFormats  = false,
              extraParams              = searchNavParams,
              paramsToExclude          = Set(SummarySearchContext.SearchParamName, SummarySearchContext.SearchPosParamName)
            )
            assert(queryParams.filter(_._1 == SummarySearchContext.SearchParamName)    == List(SummarySearchContext.SearchParamName -> encodedCtx))
            assert(queryParams.filter(_._1 == SummarySearchContext.SearchPosParamName) == List(SummarySearchContext.SearchPosParamName -> "3"))
          }
        }

        // 2. Also verify loading Detail directly with duplicate `fr-search` / `fr-search-pos` parameters does not fail
        //    and places `.fr-navbar-search-navigation` in `.navbar .container-fluid` outside `.navbar-nav`
        val (_, bufferedContent, _) =
          runFormRunnerReturnContent(
            app        = "issue",
            form       = "7343",
            mode       = "view",
            documentId = Some(docId),
            query      = List(
              SummarySearchContext.SearchParamName    -> encodedCtx,
              SummarySearchContext.SearchParamName    -> encodedCtx,
              SummarySearchContext.SearchPosParamName -> "1",
              SummarySearchContext.SearchPosParamName -> "1"
            )
          )

        val htmlString = new String(bufferedContent.body, org.orbeon.io.CharsetNames.Utf8)
        assert(htmlString.contains("fr-navbar-start"))
        assert(htmlString.contains("fr-navbar-search-navigation"))
        assert(htmlString.contains("fr-search-nav-first"))
        assert(htmlString.contains("fr-search-nav-prev"))
        assert(htmlString.contains("fr-search-nav-next"))
        assert(htmlString.contains("fr-search-nav-last"))
        val searchNavIdx  = htmlString.indexOf("fr-navbar-search-navigation")
        val navbarNavIdx  = htmlString.indexOf("navbar-nav")
        assert(searchNavIdx > 0 && navbarNavIdx > searchNavIdx)
      }
    }
  }

  describe("#8239: Detail page navigation and the `list` permission") {

    // Documents of the form, with their owner and the group of their owner
    val Documents = List(
      ("b1a724db78a99a060adfd169db1ce31e0eb41f01", "alice", "sales"),
      ("b1a724db78a99a060adfd169db1ce31e0eb41f02", "alice", "sales"),
      ("b1a724db78a99a060adfd169db1ce31e0eb41f03", "bob",   "sales"),
      ("b1a724db78a99a060adfd169db1ce31e0eb41f04", "carol", "support")
    )

    val anonymous: Option[Credentials] = None
    val alice    : Option[Credentials] = Credentials(UserAndGroup("alice", "sales".some), List(SimpleRole("clerk")), Nil).some
    val bob      : Option[Credentials] = Credentials(UserAndGroup("bob",   "sales".some), Nil,                       Nil).some

    // The user opens the first document, which the permissions always let them read. With the `list` permission,
    // the navigation covers the documents that the user can read. Without it, there is no navigation.
    val Expected = List[(String, Option[String], Option[Credentials], Option[Int])](
      // The user can read, but `list` was removed
      ("role with `read` only",                     """{"roles": {"clerk": ["read"]}}""".some,                              alice,     None),
      ("owner with `read` only",                    """{"owner": ["read"]}""".some,                                         alice,     None),
      ("group member with `read` only",             """{"group-member": ["read"]}""".some,                                  bob,       None),
      ("anonymous user with `read` only",           """{"anyone": ["read"]}""".some,                                        anonymous, None),
      // As on the Summary page, `list` for the owner doesn't count
      ("`list` for the owner only",                 """{"owner": ["read", "list"]}""".some,                                 alice,     None),
      // The user can list
      ("no permissions",                            None,                                                                   anonymous, 4.some),
      ("`list` for anyone",                         """{"anyone": ["read", "list"]}""".some,                                anonymous, 4.some),
      ("`list` for the role",                       """{"roles": {"clerk": ["read", "list"]}}""".some,                      alice,     4.some),
      ("`list` for the role, `read` for the owner", """{"owner": ["read"], "roles": {"clerk": ["list"]}}""".some,           alice,     2.some),
      ("`list` for the role, `read` for the group", """{"group-member": ["read"], "roles": {"clerk": ["list"]}}""".some,    alice,     3.some)
    )

    val encodedCtx = SummarySearchContext.encode(SummarySearchContext(version = Some(1), lang = Some("en")))

    for ((description, permissionsOpt, credentialsOpt, expectedTotalOpt) <- Expected)
      it(s"must ${if (expectedTotalOpt.isDefined) "" else "not "}let the user navigate: $description") {
        withTempSQLite { connection =>

          Documents.foreach { case (documentId, username, group) =>
            insertFormData(connection, AppForm("issue", "7343"), documentId, username.some, group.some)
          }

          DynamicTestPropertyProvider.withOverrides(
            permissionsOpt.toList.map(permissions => "oxf.fr.permissions.issue.7343" -> ("string", permissions))*
          ) {
            val (processorService, docOpt, _, _) =
              runFormRunnerReturnAll(
                app         = "issue",
                form        = "7343",
                mode        = "view",
                documentId  = Documents.head._1.some,
                query       = List(SummarySearchContext.SearchParamName -> encodedCtx),
                credentials = credentialsOpt
              )

            val doc = docOpt.get
            withTestExternalContext { _ =>
              withFormRunnerDocument(processorService, doc) {

                val navRoot =
                  doc.findObjectByEffectiveId("fr-search-navigation-instance").get.asInstanceOf[XFormsInstance].rootElement

                // The navigation bar shows only if the search parameter is kept
                assert(navRoot.elemValue("search-param").nonAllBlank == expectedTotalOpt.isDefined)
                assert(navRoot.elemValue("total")                    == expectedTotalOpt.getOrElse(0).toString)
                assert(navRoot.elemValue("position").nonAllBlank     == expectedTotalOpt.isDefined)
                assert(
                  List("has-first", "has-previous", "has-next", "has-last").exists(navRoot.elemValue(_) == "true") ==
                    expectedTotalOpt.isDefined
                )
              }
            }
          }
        }
      }
  }
}
