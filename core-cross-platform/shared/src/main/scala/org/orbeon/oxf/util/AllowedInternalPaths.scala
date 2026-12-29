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
package org.orbeon.oxf.util

import org.orbeon.oxf.util.StringUtils.OrbeonStringOps

import java.io.ByteArrayOutputStream
import java.net.URI
import java.nio.charset.StandardCharsets


/**
 * Holds internal service path allowlist/denylist rules for restricted user forms.
 *
 * Rules are evaluated in order (last matching rule wins, default deny):
 * - `+` (or no prefix) adds an allow rule
 * - `-` adds a deny rule
 * - `*` or a root multi-segment glob matches all valid normalized internal paths (`-*` clears all prior rules)
 * - `*` as a path segment matches any single non-empty segment
 * - `**` as a path segment matches zero or more segments
 *
 * Paths are strictly validated and percent-decoded before matching; path traversal (`..`, `.`),
 * encoded slashes (`%2f`), backslashes (`\`, `%5c`), NUL/control characters, and repeated slashes
 * (`//`) are always rejected.
 */
case class AllowedInternalPaths(rules: List[AllowedInternalPaths.Rule]) {

  import AllowedInternalPaths.*

  def isPathAllowed(rawPathQuery: String): Boolean =
    normalizeAndSplitPath(rawPathQuery) match {
      case Some(segments) =>
        var allowed = false
        for (rule <- rules) {
          if (rule.pattern.matches(segments))
            allowed = rule.allow
        }
        allowed
      case None =>
        false
    }

  def isUrlAllowed(
    url            : URI,
    servicePrefix  : String,
    findInternalUrl: (URI, String) => Option[String]
  ): Boolean =
    if (! isHttpOrHttpsScheme(url)) {
      false
    } else {
      val normalizedUrl = url.normalize
      findInternalUrl(normalizedUrl, servicePrefix) match {
        case None =>
          // Also check the un-normalized URL in case normalization altered a path before prefix matching
          findInternalUrl(url, servicePrefix) match {
            case None                    => true
            case Some(internalPathQuery) => isPathAllowed(internalPathQuery)
          }
        case Some(internalPathQuery) =>
          // If the raw URL was also internal, reject if raw path contains traversal/encoded-slash tricks
          val rawPathOk =
            findInternalUrl(url, servicePrefix).forall(normalizeAndSplitPath(_).isDefined)
          rawPathOk && isPathAllowed(internalPathQuery)
      }
    }

  def update(updatesSpec: String): AllowedInternalPaths =
    AllowedInternalPaths.parse(updatesSpec, base = Some(this))

  def toSpecString: String =
    if (rules.isEmpty)
      "-*"
    else
      rules.map(_.toToken).mkString(" ")
}

object AllowedInternalPaths {

  import Private.*

  sealed trait PathPattern {
    def matches(segments: List[String]): Boolean
    def toPatternString: String
  }

  object PathPattern {

    case object All extends PathPattern {
      def matches(segments: List[String]): Boolean = true
      def toPatternString: String = "*"
    }

    case class Segments(patternSegments: List[String]) extends PathPattern {
      def matches(segments: List[String]): Boolean =
        matchSegments(patternSegments, segments)

      def toPatternString: String =
        if (patternSegments.isEmpty) "/"
        else "/" + patternSegments.mkString("/")
    }
  }

  case class Rule(allow: Boolean, pattern: PathPattern) {
    def toToken: String =
      (if (allow) "+" else "-") + pattern.toPatternString
  }

  val DenyAll : AllowedInternalPaths = AllowedInternalPaths(Nil)
  val AllowAll: AllowedInternalPaths = AllowedInternalPaths(List(Rule(allow = true, PathPattern.All)))

  val SafeInternalCustomHeadersLower: Set[String] = Set(
    "orbeon-form-definition-version"
  )

  def isHttpOrHttpsScheme(uri: URI): Boolean =
    (uri ne null) && {
      val scheme = Option(uri.getScheme).map(_.toLowerCase)
      scheme.contains("http") || scheme.contains("https")
    }

  def filterInternalCustomHeaders(customHeaders: Map[String, List[String]]): Map[String, List[String]] =
    customHeaders.filter { case (name, _) =>
      val lower = Option(name).map(_.toLowerCase).getOrElse("")
      SafeInternalCustomHeadersLower.contains(lower) || ! lower.startsWith("orbeon-")
    }

  def parse(
    spec: String,
    base: Option[AllowedInternalPaths] = None
  ): AllowedInternalPaths = {
    val rulesBuf = scala.collection.mutable.ListBuffer.empty[Rule]
    base.foreach(b => rulesBuf ++= b.rules)

    val tokens = Option(spec).map(_.splitTo[List]()).getOrElse(Nil)

    for (token <- tokens) {
      val (allow, rawPattern) =
        if (token.startsWith("+"))
          (true, token.substring(1))
        else if (token.startsWith("-"))
          (false, token.substring(1))
        else
          (true, token)

      if (rawPattern == "*" || rawPattern == "/**") {
        if (allow) {
          rulesBuf += Rule(allow = true, PathPattern.All)
        } else {
          rulesBuf.clear()
        }
      } else {
        parsePattern(rawPattern) match {
          case Some(pattern) =>
            rulesBuf += Rule(allow = allow, pattern = pattern)
          case None =>
            Logger.warn(s"Ignoring invalid internal path rule token `$token`")
        }
      }
    }

    AllowedInternalPaths(rulesBuf.toList)
  }

  def normalizeAndSplitPath(rawPathQuery: String): Option[List[String]] = {
    if ((rawPathQuery eq null) || rawPathQuery.isEmpty)
      return None

    val pathOnly = stripQueryAndFragment(rawPathQuery)
    if (! pathOnly.startsWith("/"))
      return None

    if (containsDisallowedRawCharsOrEscapes(pathOnly))
      return None

    decodePercentStrict(pathOnly).flatMap { decoded =>
      if (! decoded.startsWith("/") || decoded.contains("//") || containsDisallowedDecodedChars(decoded))
        None
      else if (decoded == "/")
        Some(Nil)
      else {
        val segments = splitPathSegments(decoded.substring(1))
        if (segments.exists(s => s == "." || s == ".."))
          None
        else if (segments.dropRight(1).exists(_.isEmpty))
          None
        else
          Some(segments)
      }
    }
  }

  private object Private {

    val Logger = LoggerFactory.createLogger(classOf[AllowedInternalPaths])

    def stripQueryAndFragment(s: String): String = {
      val qIdx = s.indexOf('?')
      val fIdx = s.indexOf('#')
      val end =
        if (qIdx >= 0 && fIdx >= 0) math.min(qIdx, fIdx)
        else if (qIdx >= 0) qIdx
        else if (fIdx >= 0) fIdx
        else s.length
      s.substring(0, end)
    }

    def containsDisallowedRawCharsOrEscapes(path: String): Boolean = {
      val len = path.length
      var i   = 0
      while (i < len) {
        val c = path.charAt(i)
        if (c < 0x20 || c == 0x7f || c == '\\')
          return true
        if (c == '%') {
          if (i + 2 >= len)
            return true
          val h1 = hexValue(path.charAt(i + 1))
          val h2 = hexValue(path.charAt(i + 2))
          if (h1 < 0 || h2 < 0)
            return true
          val byteVal = (h1 << 4) | h2
          // Reject encoded NUL, control chars, DEL, `/`, and `\`
          if (byteVal < 0x20 || byteVal == 0x7f || byteVal == '/' || byteVal == '\\')
            return true
          i += 3
        } else {
          i += 1
        }
      }
      false
    }

    def containsDisallowedDecodedChars(path: String): Boolean = {
      val len = path.length
      var i   = 0
      while (i < len) {
        val c = path.charAt(i)
        if (c < 0x20 || c == 0x7f || c == '\\')
          return true
        i += 1
      }
      false
    }

    def hexValue(c: Char): Int =
      if (c >= '0' && c <= '9')      c - '0'
      else if (c >= 'a' && c <= 'f') c - 'a' + 10
      else if (c >= 'A' && c <= 'F') c - 'A' + 10
      else                           -1

    def decodePercentStrict(path: String): Option[String] = {
      val len = path.length
      val out = new ByteArrayOutputStream(len)
      var i   = 0
      while (i < len) {
        val c = path.charAt(i)
        if (c == '%') {
          if (i + 2 >= len)
            return None
          val h1 = hexValue(path.charAt(i + 1))
          val h2 = hexValue(path.charAt(i + 2))
          if (h1 < 0 || h2 < 0)
            return None
          out.write((h1 << 4) | h2)
          i += 3
        } else if (c < 0x80) {
          out.write(c.toInt)
          i += 1
        } else {
          val bytes = path.substring(i, i + 1).getBytes(StandardCharsets.UTF_8)
          out.write(bytes, 0, bytes.length)
          i += 1
        }
      }
      Some(new String(out.toByteArray, StandardCharsets.UTF_8))
    }

    def splitPathSegments(withoutLeadingSlash: String): List[String] = {
      val buf   = scala.collection.mutable.ListBuffer.empty[String]
      var start = 0
      val len   = withoutLeadingSlash.length
      var i     = 0
      while (i < len) {
        if (withoutLeadingSlash.charAt(i) == '/') {
          buf += withoutLeadingSlash.substring(start, i)
          start = i + 1
        }
        i += 1
      }
      buf += withoutLeadingSlash.substring(start)
      buf.toList
    }

    def parsePattern(rawPattern: String): Option[PathPattern] = {
      if ((rawPattern eq null) || ! rawPattern.startsWith("/"))
        return None
      if (rawPattern.contains("?") || rawPattern.contains("#") || rawPattern.contains("//") || containsDisallowedDecodedChars(rawPattern))
        return None
      if (rawPattern == "/")
        return Some(PathPattern.Segments(Nil))

      val segments = splitPathSegments(rawPattern.substring(1))
      if (segments.exists(s => s == "." || s == ".."))
        return None
      if (segments.dropRight(1).exists(_.isEmpty))
        return None
      // Disallow partial wildcards inside a segment (e.g. `foo*bar`) unless pure `*` or `**`
      if (segments.exists(s => s.contains('*') && s != "*" && s != "**"))
        return None

      Some(PathPattern.Segments(segments))
    }

    // Standard O(P * S) DP matcher:
    // - `*` matches any single non-empty segment
    // - `**` matches zero or more segments
    // - literal matches exact segment
    def matchSegments(pattern: List[String], path: List[String]): Boolean = {
      val pArr = pattern.toArray
      val sArr = path.toArray
      val pLen = pArr.length
      val sLen = sArr.length

      var prev = new Array[Boolean](sLen + 1)
      var curr = new Array[Boolean](sLen + 1)
      prev(0) = true

      var pi = 0
      while (pi < pLen) {
        val pat = pArr(pi)
        java.util.Arrays.fill(curr, false)

        if (pat == "**") {
          var si = 0
          while (si <= sLen) {
            curr(si) = prev(si) || (si > 0 && curr(si - 1))
            si += 1
          }
        } else {
          var si = 1
          while (si <= sLen) {
            if (prev(si - 1)) {
              val seg = sArr(si - 1)
              if (pat == "*")
                curr(si) = seg.nonEmpty
              else
                curr(si) = pat == seg
            }
            si += 1
          }
        }

        val tmp = prev
        prev = curr
        curr = tmp
        pi += 1
      }

      prev(sLen)
    }
  }
}
