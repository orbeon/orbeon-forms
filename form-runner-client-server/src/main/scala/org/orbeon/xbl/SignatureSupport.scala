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
package org.orbeon.xbl

import org.orbeon.oxf.util.StringUtils.*


object SignatureSupport {

  def normalizeSignatureText(s: String): String =
    if (s eq null) "" else s.splitTo[List]().mkString(" ")

  // Blank `value` is considered valid here so that optional signature fields remain valid when empty;
  // requiredness is enforced separately by the `required` MIP.
  def isValidTypedSignature(value: String, expectedValue: String): Boolean = {
    val actual   = normalizeSignatureText(value)
    val expected = normalizeSignatureText(expectedValue)
    actual.isEmpty || expected.isEmpty || actual == expected
  }

  // An agreement checkbox must be checked (`"true"`) whenever its `required` MIP evaluates to `true`.
  def isValidAgreementCheckbox(isRequired: Boolean, value: String): Boolean =
    ! isRequired || ((value ne null) && value.trimAllToEmpty == "true")
}

object SignatureSupportJava {

  //@XPathFunction
  def normalizeSignatureText(s: String): String =
    SignatureSupport.normalizeSignatureText(s)

  //@XPathFunction
  def isValidTypedSignature(value: String, expectedValue: String): Boolean =
    SignatureSupport.isValidTypedSignature(value, expectedValue)

  //@XPathFunction
  def isValidAgreementCheckbox(isRequired: Boolean, value: String): Boolean =
    SignatureSupport.isValidAgreementCheckbox(isRequired, value)
}
