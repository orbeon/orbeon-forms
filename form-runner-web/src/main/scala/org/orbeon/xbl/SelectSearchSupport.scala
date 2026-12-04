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

import scala.scalajs.js


object SelectSearchSupport {

  import Private.*

  def normalizeText(s: String): String =
    Option(s).getOrElse("")
      .asInstanceOf[js.Dynamic]
      .normalize("NFD")
      .asInstanceOf[String]
      .replaceAll("[\\u0300-\\u036f]", "")
      .toLowerCase
      .replace("’", "'")
      .replace("ø", "o")
      .replace("ł", "l")
      .replace("ß", "ss")
      .replace("æ", "ae")
      .replace("œ", "oe")
      .trimAllToEmpty

  // Use `Char.isSurrogate` rather than a `[\uD83C][\uDDE6-\uDDFF]` regex because Scala.js compiles `Regex` with the JS
  // `/u` flag, which decodes surrogate pairs into single supplementary code points outside `0xD800..0xDFFF`.
  def stripLeadingEmoji(s: String): String =
    Option(s).getOrElse("").dropWhile(c => c.isSurrogate || c.isWhitespace)

  def extractLeadingEmoji(s: String): Option[String] =
    Option(s).getOrElse("").takeWhile(c => c.isSurrogate || c.isWhitespace).trimAllToOpt

  def aliasesForCountryCode(codeUpper: String): List[String] =
    CountryAliases.getOrElse(codeUpper, Nil)

  def callingCodeForLabel(label: String): Option[String] =
    CallingCodeRegex.findFirstMatchIn(Option(label).getOrElse("")).map(_.group(2).stripPrefix("+"))

  def formatPhoneCountryLabel(text: String): String = {
    val safeText = Option(text).getOrElse("")
    val flagOpt  = extractLeadingEmoji(safeText)
    CallingCodeRegex.findFirstMatchIn(safeText) match {
      case Some(m) =>
        val isoCodeOpt  = Option(m.group(1)).map(_.toUpperCase)
        val callingCode = m.group(2)
        List(flagOpt, isoCodeOpt, Some(callingCode)).flatten.mkString(" ")
      case None =>
        safeText
    }
  }

  private object Private {

    val CallingCodeRegex = "\\((?:([A-Za-z]{2}),\\s*)?(\\+\\d+)\\)\\s*$".r

    // Common country aliases, endonyms, exonyms, and ISO alpha-3 codes keyed by ISO 3166-1 alpha-2 code
    val CountryAliases: Map[String, List[String]] = Map(
      "AE" -> List("uae", "are", "united arab emirates", "emirates", "dubai"),
      "AT" -> List("aut", "austria", "osterreich"),
      "AU" -> List("aus", "australia"),
      "BE" -> List("bel", "belgium", "belgique", "belgie", "belgien"),
      "BA" -> List("bih", "bosnia", "herzegovina"),
      "BR" -> List("bra", "brazil", "brasil"),
      "CA" -> List("can", "canada"),
      "CD" -> List("cod", "drc", "dr congo", "democratic republic of the congo", "zaire"),
      "CG" -> List("cog", "republic of the congo", "congo-brazzaville"),
      "CH" -> List("che", "switzerland", "suisse", "schweiz", "svizzera", "svizra", "swiss"),
      "CI" -> List("civ", "ivory coast", "cote d'ivoire"),
      "CL" -> List("chl", "chile"),
      "CN" -> List("chn", "china", "prc"),
      "CV" -> List("cpv", "cape verde", "cabo verde"),
      "CZ" -> List("cze", "czechia", "czech republic", "cesko"),
      "DE" -> List("deu", "germany", "deutschland", "allemagne", "alemania"),
      "DK" -> List("dnk", "denmark", "danmark"),
      "DO" -> List("dom", "dominican republic"),
      "DZ" -> List("dza", "algeria", "algerie"),
      "EG" -> List("egy", "egypt", "egypte", "misr"),
      "ES" -> List("esp", "spain", "espana", "espagne"),
      "FI" -> List("fin", "finland", "suomi"),
      "FK" -> List("flk", "falkland islands", "malvinas"),
      "FM" -> List("fsm", "micronesia"),
      "FR" -> List("fra", "france"),
      "GB" -> List("uk", "gbr", "united kingdom", "great britain", "britain", "england", "scotland", "wales", "northern ireland", "royaume-uni"),
      "GR" -> List("grc", "greece", "hellas", "ellada"),
      "HK" -> List("hkg", "hong kong"),
      "HR" -> List("hrv", "croatia", "hrvatska"),
      "HU" -> List("hun", "hungary", "magyarorszag"),
      "ID" -> List("idn", "indonesia"),
      "IE" -> List("irl", "ireland", "eire"),
      "IL" -> List("isr", "israel"),
      "IN" -> List("ind", "india", "bharat"),
      "IR" -> List("irn", "iran", "persia"),
      "IS" -> List("isl", "iceland", "island"),
      "IT" -> List("ita", "italy", "italia", "italie"),
      "JP" -> List("jpn", "japan", "nippon", "nihon"),
      "KP" -> List("prk", "north korea", "dprk"),
      "KR" -> List("kor", "south korea", "korea", "rok", "hanguk"),
      "LA" -> List("lao", "laos"),
      "LU" -> List("lux", "luxembourg", "luxemburg"),
      "MA" -> List("mar", "morocco", "maroc"),
      "MD" -> List("mda", "moldova"),
      "MK" -> List("mkd", "north macedonia", "macedonia"),
      "MM" -> List("mmr", "myanmar", "burma"),
      "MO" -> List("mac", "macau", "macao"),
      "MX" -> List("mex", "mexico", "mexique"),
      "MY" -> List("mys", "malaysia"),
      "NL" -> List("nld", "netherlands", "holland", "nederland", "pays-bas"),
      "NO" -> List("nor", "norway", "norge", "noreg"),
      "NZ" -> List("nzl", "new zealand", "aotearoa"),
      "PH" -> List("phl", "philippines"),
      "PL" -> List("pol", "poland", "polska", "pologne"),
      "PS" -> List("pse", "palestine"),
      "PT" -> List("prt", "portugal"),
      "RO" -> List("rou", "romania"),
      "RS" -> List("srb", "serbia", "srbija"),
      "RU" -> List("rus", "russia", "russian federation"),
      "SA" -> List("sau", "saudi arabia", "ksa"),
      "SE" -> List("swe", "sweden", "sverige"),
      "SG" -> List("sgp", "singapore"),
      "SI" -> List("svn", "slovenia", "slovenija"),
      "SK" -> List("svk", "slovakia", "slovensko"),
      "SY" -> List("syr", "syria"),
      "SZ" -> List("swz", "eswatini", "swaziland"),
      "TH" -> List("tha", "thailand", "siam"),
      "TL" -> List("tls", "timor-leste", "east timor"),
      "TR" -> List("tur", "turkiye", "turkey", "turquie"),
      "TW" -> List("twn", "taiwan", "roc", "formosa"),
      "TZ" -> List("tza", "tanzania"),
      "UA" -> List("ukr", "ukraine"),
      "US" -> List("usa", "united states", "united states of america", "america", "etats-unis", "estados unidos", "vereinigte staaten"),
      "VA" -> List("vat", "vatican", "vatican city", "holy see", "saint-siege"),
      "VE" -> List("ven", "venezuela"),
      "VG" -> List("vgb", "british virgin islands", "bvi"),
      "VI" -> List("vir", "us virgin islands", "usvi"),
      "VN" -> List("vnm", "vietnam", "viet nam"),
      "ZA" -> List("zaf", "south africa", "rsa")
    )
  }
}
