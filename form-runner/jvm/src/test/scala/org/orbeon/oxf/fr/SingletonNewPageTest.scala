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
import org.orbeon.oxf.externalcontext.{Credentials, UserAndGroup}
import org.orbeon.oxf.http.{Headers, StatusCode}
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport}
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike


class SingletonNewPageTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  describe("#8254: New page of a singleton form and drafts") {

    val TestAppForm = AppForm("issue", "7343")

    val SavedId      = "b1a724db78a99a060adfd169db1ce31e0eb41f01"
    val OtherSavedId = "b1a724db78a99a060adfd169db1ce31e0eb41f02"
    val NeverSavedId = "b1a724db78a99a060adfd169db1ce31e0eb41f03"

    // Drafts are only returned by the search for a user who is logged in
    val alice: Option[Credentials] = Credentials(UserAndGroup("alice", None), Nil, Nil).some

    // Drafts don't count: the page only looks at the saved documents
    val Expected = List[(String, List[String], List[String], Option[String], String)](
      // description, saved documents, drafts, document the page redirects to, message
      ("no document",                       Nil,                         Nil,                None,         ""),
      ("a saved document",                  List(SavedId),               Nil,                SavedId.some, ""),
      ("a saved document and its draft",    List(SavedId),               List(SavedId),      SavedId.some, ""),
      ("a draft of a never saved document", Nil,                         List(NeverSavedId), None,         ""),
      ("two saved documents",               List(SavedId, OtherSavedId), Nil,                None,         "found-singleton"),
      ("two saved documents and a draft",   List(SavedId, OtherSavedId), List(SavedId),      None,         "found-singleton")
    )

    for ((description, savedIds, draftIds, expectedRedirectOpt, expectedMessage) <- Expected)
      it(s"must ${if (expectedRedirectOpt.isDefined) "redirect to the saved document" else "stay on the New page"}: $description") {
        withTempSQLite { connection =>

          savedIds.foreach(insertFormData(connection, TestAppForm, _, "alice".some))
          draftIds.foreach(insertFormData(connection, TestAppForm, _, "alice".some, isDraft = true))

          DynamicTestPropertyProvider.withOverrides("oxf.fr.detail.singleton.enabled.issue.7343" -> ("boolean", "true")) {

            val (processorService, docOpt, _, response) =
              runFormRunnerReturnAll(
                app         = TestAppForm.app,
                form        = TestAppForm.form,
                mode        = "new",
                credentials = alice
              )

            expectedRedirectOpt match {
              case Some(expectedDocumentId) =>
                assert(response.statusCode == StatusCode.Found)
                assert(Headers.firstItemIgnoreCase(response.headers, Headers.Location).exists(_.endsWith(s"/edit/$expectedDocumentId")))
              case None =>
                assert(response.statusCode == StatusCode.Ok)
                val doc = docOpt.get
                withTestExternalContext { _ =>
                  withFormRunnerDocument(processorService, doc) {
                    assert(
                      (FormRunner.persistenceInstance.rootElement / "found-document-message-to-show").stringValue == expectedMessage
                    )
                  }
                }
            }
          }
        }
      }
  }
}
