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
package org.orbeon.oxf.xpathlint

import org.scalatest.funspec.AnyFunSpec

import java.io.File


// Statically compiles all XPath expressions and XSLT stylesheets across XForms, XBL, XSLT, XPL,
// Page Flow Controller, configuration properties, and demo forms using Saxon 9.1.
class XPathLintTest extends AnyFunSpec {

  describe("Static XPath and XSLT linting across the repository") {

    it("must find zero XPath or XSLT compilation errors") {
      val repoRoot =
        XPathLinterRunner
          .findRepoRoot(new File(".").getAbsoluteFile)
          .getOrElse(fail("repository root (`build.sbt`) not found"))

      val start   = System.currentTimeMillis()
      val summary = XPathLinterRunner.lintRepository(repoRoot)
      val elapsed = System.currentTimeMillis() - start

      assert(summary.filesScanned > 0,        "expected repository files to be scanned")
      assert(summary.expressionsChecked > 0,  "expected XPath/AVT expressions to be checked")
      assert(summary.stylesheetsCompiled > 0, "expected XSLT stylesheets to be compiled")

      if (summary.issues.nonEmpty)
        fail(summary.formatReport(elapsed))
    }
  }
}
