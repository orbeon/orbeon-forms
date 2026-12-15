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
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport}
import org.orbeon.oxf.xforms.control.XFormsComponentControl
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike


class LandingFormDataCardTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  describe("#8239: Landing page data card and the `list` permission") {

    val TestAppForm = AppForm("issue", "7343")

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

    // With the `list` permission, the card shows the documents that the user can read. Without it, the card runs no
    // search and shows no data.
    val Expected = List[(String, Option[String], Option[Credentials], Option[Int])](
      // The user can read, but `list` was removed
      ("role with `read` only",                     """{"roles": {"clerk": ["read"]}}""".some,                           alice,     None),
      ("owner with `read` only",                    """{"owner": ["read"]}""".some,                                      alice,     None),
      ("group member with `read` only",             """{"group-member": ["read"]}""".some,                               bob,       None),
      ("anonymous user with `read` only",           """{"anyone": ["read"]}""".some,                                     anonymous, None),
      // As on the Summary page, `list` for the owner doesn't count
      ("`list` for the owner only",                 """{"owner": ["read", "list"]}""".some,                              alice,     None),
      // The user can list
      ("no permissions",                            None,                                                                anonymous, 4.some),
      ("`list` for anyone",                         """{"anyone": ["read", "list"]}""".some,                             anonymous, 4.some),
      ("`list` for the role",                       """{"roles": {"clerk": ["read", "list"]}}""".some,                   alice,     4.some),
      ("`list` for the role, `read` for the owner", """{"owner": ["read"], "roles": {"clerk": ["list"]}}""".some,        alice,     2.some),
      ("`list` for the role, `read` for the group", """{"group-member": ["read"], "roles": {"clerk": ["list"]}}""".some, alice,     3.some)
    )

    val LandingCards =
      s"""[{ "card-type": "form-data", "app": "${TestAppForm.app}", "form": "${TestAppForm.form}", "version": 1 }]"""

    for ((description, permissionsOpt, credentialsOpt, expectedTotalOpt) <- Expected)
      it(s"must ${if (expectedTotalOpt.isDefined) "" else "not "}show the data of the form: $description") {
        withTempSQLite { connection =>

          Documents.foreach { case (documentId, username, group) =>
            insertFormData(connection, TestAppForm, documentId, username.some, group.some)
          }

          val properties =
            List("oxf.fr.landing.cards" -> ("string", LandingCards)) ++
              permissionsOpt.map(permissions => "oxf.fr.permissions.issue.7343" -> ("string", permissions))

          DynamicTestPropertyProvider.withOverrides(properties*) {
            val (processorService, docOpt, _, response) =
              runPathReturnAll(path = "/fr/", credentials = credentialsOpt)

            assert(response.statusCode == 200)

            val doc = docOpt.get
            withTestExternalContext { _ =>
              withFormRunnerDocument(processorService, doc) {

                // The search of the card is asynchronous
                doc.findAsynchronousSubmissionManager.foreach(_.awaitAllAsynchronousSubmissions(doc))

                val cardContainer =
                  doc.controls.getCurrentControlTree.effectiveIdsToControls.values
                    .collectFirst { case c: XFormsComponentControl if c.localName == "card-form-data" => c }
                    .flatMap(_.nestedContainerOpt)
                    .get

                val state   = cardContainer.findInstance("fr-state-instance").get.rootElement
                val results = cardContainer.findInstance("fr-search-results-instance").get.rootElement

                // The card is done loading and shows no error, with or without the `list` permission
                assert(state.attValue("source-form-loaded") == "true")
                assert(state.attValue("state")              == "done")
                assert(state.attValue("has-loaded")         == "true")

                assert(state.attValue("unfiltered-total") == expectedTotalOpt.getOrElse(0).toString)
                assert(results.child("document").size     == expectedTotalOpt.getOrElse(0))
              }
            }
          }
        }
      }
  }
}
