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

import org.scalatest.funspec.AnyFunSpecLike


class LandingInitialTabTest extends AnyFunSpecLike {

  describe("FormRunner.resolveLandingInitialTab") {

    it("must select the only available tab when only one group has cards") {
      var workspaceChecked = false
      def checkWorkspace(): Boolean = { workspaceChecked = true; true }

      assert(
        FormRunner.resolveLandingInitialTab(
          urlTabParamOpt      = Some("workspace"),
          defaultTabProperty  = "workspace",
          hasWorkspaceCards   = false,
          hasDemoCards        = true,
          hasWorkspaceContent = checkWorkspace()
        ) == "demos"
      )
      assert(
        FormRunner.resolveLandingInitialTab(
          urlTabParamOpt      = Some("demos"),
          defaultTabProperty  = "demos",
          hasWorkspaceCards   = true,
          hasDemoCards        = false,
          hasWorkspaceContent = checkWorkspace()
        ) == "workspace"
      )
      assert(
        FormRunner.resolveLandingInitialTab(
          urlTabParamOpt      = Some("demos"),
          defaultTabProperty  = "demos",
          hasWorkspaceCards   = false,
          hasDemoCards        = false,
          hasWorkspaceContent = checkWorkspace()
        ) == "workspace"
      )
      assert(! workspaceChecked)
    }

    it("must honor explicit URL tab parameter over default-tab property and skip workspace emptiness check") {
      var workspaceChecked = false
      def checkWorkspace(): Boolean = { workspaceChecked = true; false }

      assert(
        FormRunner.resolveLandingInitialTab(
          urlTabParamOpt      = Some("demos"),
          defaultTabProperty  = "workspace",
          hasWorkspaceCards   = true,
          hasDemoCards        = true,
          hasWorkspaceContent = checkWorkspace()
        ) == "demos"
      )
      assert(
        FormRunner.resolveLandingInitialTab(
          urlTabParamOpt      = Some("  WORKSPACE  "),
          defaultTabProperty  = "demos",
          hasWorkspaceCards   = true,
          hasDemoCards        = true,
          hasWorkspaceContent = checkWorkspace()
        ) == "workspace"
      )
      assert(
        FormRunner.resolveLandingInitialTab(
          urlTabParamOpt      = Some("Demos"),
          defaultTabProperty  = "auto",
          hasWorkspaceCards   = true,
          hasDemoCards        = true,
          hasWorkspaceContent = checkWorkspace()
        ) == "demos"
      )
      assert(! workspaceChecked)
    }

    it("must honor explicit default-tab property (`demos` or `workspace`) without checking workspace emptiness") {
      var workspaceChecked = false
      def checkWorkspace(): Boolean = { workspaceChecked = true; true }

      assert(
        FormRunner.resolveLandingInitialTab(
          urlTabParamOpt      = None,
          defaultTabProperty  = "demos",
          hasWorkspaceCards   = true,
          hasDemoCards        = true,
          hasWorkspaceContent = checkWorkspace()
        ) == "demos"
      )
      assert(
        FormRunner.resolveLandingInitialTab(
          urlTabParamOpt      = Some("invalid-tab"),
          defaultTabProperty  = "  DEMOS ",
          hasWorkspaceCards   = true,
          hasDemoCards        = true,
          hasWorkspaceContent = checkWorkspace()
        ) == "demos"
      )
      assert(
        FormRunner.resolveLandingInitialTab(
          urlTabParamOpt      = None,
          defaultTabProperty  = "workspace",
          hasWorkspaceCards   = true,
          hasDemoCards        = true,
          hasWorkspaceContent = checkWorkspace()
        ) == "workspace"
      )
      assert(! workspaceChecked)
    }

    it("must auto-select `demos` when workspace is empty and `workspace` when workspace has content") {
      for (prop <- List("auto", "  AUTO ", "", "unknown-value")) {
        assert(
          FormRunner.resolveLandingInitialTab(
            urlTabParamOpt      = None,
            defaultTabProperty  = prop,
            hasWorkspaceCards   = true,
            hasDemoCards        = true,
            hasWorkspaceContent = false
          ) == "demos"
        )
        assert(
          FormRunner.resolveLandingInitialTab(
            urlTabParamOpt      = None,
            defaultTabProperty  = prop,
            hasWorkspaceCards   = true,
            hasDemoCards        = true,
            hasWorkspaceContent = true
          ) == "workspace"
        )
      }
    }
  }
}
