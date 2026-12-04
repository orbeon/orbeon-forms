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

import org.scalatest.funspec.AnyFunSpecLike


class SelectSearchSupportTest extends AnyFunSpecLike {

  describe("SelectSearchSupport.normalizeText") {

    it("must fold diacritics, special European ligatures, smart apostrophes, casing, and whitespace") {
      assert(SelectSearchSupport.normalizeText("  Côte d’Ivoire  ") == "cote d'ivoire")
      assert(SelectSearchSupport.normalizeText("Zürich / Genève")   == "zurich / geneve")
      assert(SelectSearchSupport.normalizeText("København")         == "kobenhavn")
      assert(SelectSearchSupport.normalizeText("Łódź")              == "lodz")
      assert(SelectSearchSupport.normalizeText("Straße")            == "strasse")
      assert(SelectSearchSupport.normalizeText("Ærø & Œuvre")       == "aero & oeuvre")
      assert(SelectSearchSupport.normalizeText(null)                == "")
      assert(SelectSearchSupport.normalizeText("   ")               == "")
    }
  }

  describe("SelectSearchSupport.stripLeadingEmoji and extractLeadingEmoji") {

    it("must strip and extract leading regional-indicator flag emoji surrogate pairs") {
      val fr = "\uD83C\uDDEB\uD83C\uDDF7 France"
      val ch = "\uD83C\uDDE8\uD83C\uDDED Switzerland (CH, +41)"

      assert(SelectSearchSupport.stripLeadingEmoji(fr)   == "France")
      assert(SelectSearchSupport.extractLeadingEmoji(fr).contains("\uD83C\uDDEB\uD83C\uDDF7"))

      assert(SelectSearchSupport.stripLeadingEmoji(ch)   == "Switzerland (CH, +41)")
      assert(SelectSearchSupport.extractLeadingEmoji(ch).contains("\uD83C\uDDE8\uD83C\uDDED"))

      assert(SelectSearchSupport.stripLeadingEmoji("Canada") == "Canada")
      assert(SelectSearchSupport.extractLeadingEmoji("Canada").isEmpty)
    }
  }

  describe("SelectSearchSupport country and phone helpers") {

    it("must return multilingual aliases and ISO-3 codes for country codes") {
      val chAliases = SelectSearchSupport.aliasesForCountryCode("CH")
      assert(chAliases.contains("suisse"))
      assert(chAliases.contains("schweiz"))
      assert(chAliases.contains("svizzera"))
      assert(chAliases.contains("che"))

      val gbAliases = SelectSearchSupport.aliasesForCountryCode("GB")
      assert(gbAliases.contains("uk"))
      assert(gbAliases.contains("england"))

      assert(SelectSearchSupport.aliasesForCountryCode("ZZ").isEmpty)
    }

    it("must extract calling codes and format compact phone trigger labels") {
      val frPhone = "\uD83C\uDDEB\uD83C\uDDF7 France (FR, +33)"
      val usPhone = "\uD83C\uDDFA\uD83C\uDDF8 United States (US, +1)"
      val rawCode = "International (+882)"

      assert(SelectSearchSupport.callingCodeForLabel(frPhone).contains("33"))
      assert(SelectSearchSupport.callingCodeForLabel(usPhone).contains("1"))
      assert(SelectSearchSupport.callingCodeForLabel(rawCode).contains("882"))
      assert(SelectSearchSupport.callingCodeForLabel("France").isEmpty)

      assert(SelectSearchSupport.formatPhoneCountryLabel(frPhone) == "\uD83C\uDDEB\uD83C\uDDF7 FR +33")
      assert(SelectSearchSupport.formatPhoneCountryLabel(usPhone) == "\uD83C\uDDFA\uD83C\uDDF8 US +1")
      assert(SelectSearchSupport.formatPhoneCountryLabel(rawCode) == "+882")
      assert(SelectSearchSupport.formatPhoneCountryLabel("Plain") == "Plain")
    }
  }
}
