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

import org.orbeon.oxf.test.ResourceManagerSupport
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.NodeConversions.*
import org.scalatest.funspec.AnyFunSpecLike


class FormRunnerHomePullTest extends ResourceManagerSupport with AnyFunSpecLike {

  private object TestHome extends FormRunnerHome

  private def stubProvider(
    available    : Boolean = true,
    authorized   : Boolean = true,
    allowedApps  : Set[String] = Set("acme")
  ): AuthoringPullProvider = new AuthoringPullProvider {
    def isAvailable: Boolean = available
    def isAuthorized: Boolean = authorized
    def isAuthorizedFor(app: String, form: String): Boolean = allowedApps.contains(app)
    def listServicePath: String = "/fr/service/orbeon/builder/pull"
    def pullServicePath(app: String, form: String): String = s"/fr/service/orbeon/builder/pull/$app/$form"
    def resolveSummaryTargetAppForm(summaryDocument: NodeInfo): Option[AppForm] = None
    def canPullSummaryDocument(summaryDocument: NodeInfo): Boolean = false
  }

  private lazy val sampleForms: List[NodeInfo] = List(
    elemToNodeInfo(
      <form operations="*">
        <application-name>acme</application-name>
        <form-name>order</form-name>
        <form-version>2</form-version>
        <available>true</available>
        <last-modified-time>2026-01-02T10:00:00.000Z</last-modified-time>
      </form>
    ),
    elemToNodeInfo(
      <form operations="*">
        <application-name>acme</application-name>
        <form-name>order</form-name>
        <form-version>1</form-version>
        <available>false</available>
        <last-modified-time>2026-01-01T10:00:00.000Z</last-modified-time>
      </form>
    ),
    elemToNodeInfo(
      <form operations="*">
        <application-name>other</application-name>
        <form-name>secret</form-name>
        <form-version>1</form-version>
        <available>true</available>
        <last-modified-time>2026-01-01T10:00:00.000Z</last-modified-time>
      </form>
    ),
    elemToNodeInfo(
      <form operations="*">
        <application-name>acme</application-name>
        <form-name>remote-only</form-name>
        <form-version>1</form-version>
        <remote-server>
          <available>true</available>
          <last-modified-time>2026-01-01T10:00:00.000Z</last-modified-time>
        </remote-server>
      </form>
    )
  )

  describe("FormRunnerHome.canPullToAuthoringWith") {
    it("allows pulling a single selected local available or unavailable authorized form") {
      val provider = Some(stubProvider())
      assert(TestHome.canPullToAuthoringWith("acme/order/2", sampleForms, provider))
      assert(TestHome.canPullToAuthoringWith("acme/order/1", sampleForms, provider))
    }

    it("rejects unauthorized app/form, remote-only forms, empty selection, or multi-selection") {
      val provider = Some(stubProvider())
      assert(! TestHome.canPullToAuthoringWith("other/secret/1", sampleForms, provider))
      assert(! TestHome.canPullToAuthoringWith("acme/remote-only/1", sampleForms, provider))
      assert(! TestHome.canPullToAuthoringWith("", sampleForms, provider))
      assert(! TestHome.canPullToAuthoringWith("acme/order/2 acme/order/1", sampleForms, provider))
    }

    it("rejects when provider is absent, unavailable, or unauthorized") {
      assert(! TestHome.canPullToAuthoringWith("acme/order/2", sampleForms, None))
      assert(! TestHome.canPullToAuthoringWith("acme/order/2", sampleForms, Some(stubProvider(available = false))))
      assert(! TestHome.canPullToAuthoringWith("acme/order/2", sampleForms, Some(stubProvider(authorized = false))))
    }
  }
}
