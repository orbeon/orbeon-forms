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

import org.orbeon.oxf.http.{Headers, StatusCode}
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.scalatest.funspec.AnyFunSpecLike


class AuthRedirectTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  describe("#8280: `/fr/auth` redirects after logging in") {

    val Expected = List(
      // path, end of the `Location` header
      ("/fr/auth?source=/fr/orbeon/bookshelf/summary", "/fr/orbeon/bookshelf/summary"),
      ("/fr/auth",                                     "/fr/")
    )

    for ((path, expectedLocationEnd) <- Expected)
      it(s"must redirect `$path` to `$expectedLocationEnd`") {
        val (_, _, _, response) = runPathReturnAll(path = path)
        assert(response.statusCode == StatusCode.Found)
        assert(Headers.firstItemIgnoreCase(response.headers, Headers.Location).exists(_.endsWith(expectedLocationEnd)))
      }
  }
}
