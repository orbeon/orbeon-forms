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

import java.io.File


object XPathLinterMain {

  def main(args: Array[String]): Unit = {
    val repoRoot =
      args.headOption
        .map(new File(_))
        .orElse(XPathLinterRunner.findRepoRoot(new File(".").getAbsoluteFile))
        .getOrElse {
          System.err.println("XPathLinterMain: repository root (`build.sbt`) not found.")
          sys.exit(2)
        }

    val start   = System.currentTimeMillis()
    val summary = XPathLinterRunner.lintRepository(repoRoot)
    val elapsed = System.currentTimeMillis() - start

    val report = summary.formatReport(elapsed)
    if (summary.issues.isEmpty) {
      println(report)
    } else {
      System.err.println(report)
      sys.exit(1)
    }
  }
}
