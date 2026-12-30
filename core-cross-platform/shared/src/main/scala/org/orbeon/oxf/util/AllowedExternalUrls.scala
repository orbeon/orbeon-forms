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

import java.net.URI
import scala.util.Try


// Holds external HTTP/HTTPS URL allowlist/denylist rules for restricted user forms.
//
// Rules are whitespace- or comma-separated and evaluated in order (last matching rule wins, default deny):
// - `+` (or no prefix) adds an allow rule
// - `-` adds a deny rule
// - `*` matches any valid external `http` or `https` URL (`-*` clears all prior rules)
// - scheme wildcard (`https:` or `http:` followed by `://` and `*`) matches any host on that scheme
// - `https://*.example.com[/path]` matches any subdomain of `example.com` on default port 443
// - `https://api.example.com[:port|:*][/path][?queryPrefix]` matches exact host, effective port,
//   path-segment prefix (or segment glob when `*` / `**` path segments are used), and optional query prefix.
//
// Paths are strictly validated and percent-decoded before matching; path traversal (`..`, `.`),
// encoded slashes (`%2f`), backslashes (`\`, `%5c`), NUL/control characters, and repeated slashes
// (`//`) are always rejected.
case class AllowedExternalUrls(
  rules          : List[AllowedExternalUrls.Rule],
  allowPrivateIps: Boolean = false
) {

  import AllowedExternalUrls.*
  import Private.*

  def withAllowPrivateIps(allow: Boolean): AllowedExternalUrls =
    copy(allowPrivateIps = allow)

  def isExternalUrlAllowed(url: URI): Boolean =
    extractCleanTargetUrl(url) match {
      case None =>
        false
      case Some(target) =>
        if (! allowPrivateIps && IpAddressClassifier.isKnownNonPublicHost(target.hostLower))
          false
        else {
          var allowed = false
          for (rule <- rules) {
            if (rule.pattern.matches(target))
              allowed = rule.allow
          }
          allowed
        }
    }

  def isUrlAllowed(
    url                 : URI,
    servicePrefix       : String,
    findInternalUrl     : (URI, String) => Option[String],
    allowedInternalPaths: AllowedInternalPaths
  ): Boolean =
    if (! AllowedInternalPaths.isHttpOrHttpsScheme(url)) {
      false
    } else {
      val normalizedUrl = url.normalize
      val isInternal =
        findInternalUrl(normalizedUrl, servicePrefix).isDefined ||
        findInternalUrl(url, servicePrefix).isDefined
      if (isInternal)
        allowedInternalPaths.isUrlAllowed(url, servicePrefix, findInternalUrl)
      else
        isExternalUrlAllowed(url)
    }

  def update(updatesSpec: String): AllowedExternalUrls =
    AllowedExternalUrls.parse(updatesSpec, base = Some(this), allowPrivateIps = allowPrivateIps)

  def toSpecString: String =
    if (rules.isEmpty)
      "-*"
    else
      rules.map(_.toToken).mkString(" ")
}

object AllowedExternalUrls {

  import Private.*

  case class CleanTargetUrl(
    schemeLower : String,
    hostLower   : String,
    port        : Int,
    pathSegments: List[String],
    rawQueryOpt : Option[String]
  )

  sealed trait HostMatcher {
    def matches(hostLower: String): Boolean
    def toPatternString: String
  }

  object HostMatcher {
    case object AnyHost extends HostMatcher {
      def matches(hostLower: String): Boolean = hostLower.nonEmpty
      def toPatternString: String = "*"
    }

    case class Subdomain(baseDomainLower: String) extends HostMatcher {
      private val suffix = "." + baseDomainLower
      def matches(hostLower: String): Boolean =
        hostLower.length > suffix.length && hostLower.endsWith(suffix)
      def toPatternString: String = s"*.$baseDomainLower"
    }

    case class Exact(hostLower: String) extends HostMatcher {
      def matches(hostLowerCandidate: String): Boolean =
        hostLowerCandidate == hostLower
      def toPatternString: String = hostLower
    }
  }

  sealed trait PortMatcher {
    def matches(port: Int): Boolean
    def toSuffix(schemeLower: String): String
  }

  object PortMatcher {
    case object AnyPort extends PortMatcher {
      def matches(port: Int): Boolean = port >= 1 && port <= 65535
      def toSuffix(schemeLower: String): String = ":*"
    }

    case class ExactPort(port: Int) extends PortMatcher {
      def matches(candidatePort: Int): Boolean = candidatePort == port
      def toSuffix(schemeLower: String): String =
        if (port == defaultPortForScheme(schemeLower)) "" else s":$port"
    }
  }

  sealed trait PathMatcher {
    def matches(segments: List[String]): Boolean
    def canPossiblyMatchPrefix(staticPrefixSegments: List[String]): Boolean
    def toPathString: String
  }

  object PathMatcher {
    case object AnyPath extends PathMatcher {
      def matches(segments: List[String]): Boolean = true
      def canPossiblyMatchPrefix(staticPrefixSegments: List[String]): Boolean = true
      def toPathString: String = ""
    }

    case class Prefix(prefixSegments: List[String]) extends PathMatcher {
      def matches(segments: List[String]): Boolean =
        segments.length >= prefixSegments.length &&
        segments.take(prefixSegments.length) == prefixSegments

      def canPossiblyMatchPrefix(staticPrefixSegments: List[String]): Boolean = {
        val commonLen = math.min(prefixSegments.length, staticPrefixSegments.length)
        prefixSegments.take(commonLen) == staticPrefixSegments.take(commonLen)
      }

      def toPathString: String =
        if (prefixSegments.isEmpty) ""
        else "/" + prefixSegments.mkString("/")
    }

    case class Glob(patternSegments: List[String]) extends PathMatcher {
      def matches(segments: List[String]): Boolean =
        matchGlobSegments(patternSegments, segments)

      def canPossiblyMatchPrefix(staticPrefixSegments: List[String]): Boolean =
        canGlobMatchPrefix(patternSegments, staticPrefixSegments)

      def toPathString: String =
        if (patternSegments.isEmpty) "/"
        else "/" + patternSegments.mkString("/")
    }
  }

  sealed trait UrlPattern {
    def matches(target: CleanTargetUrl): Boolean
    def toPatternString: String
  }

  object UrlPattern {
    case object All extends UrlPattern {
      def matches(target: CleanTargetUrl): Boolean = true
      def toPatternString: String = "*"
    }

    case class Scoped(
      schemeLower   : String,
      hostMatcher   : HostMatcher,
      portMatcher   : PortMatcher,
      pathMatcher   : PathMatcher,
      queryPrefixOpt: Option[String]
    ) extends UrlPattern {

      def matches(target: CleanTargetUrl): Boolean =
        target.schemeLower == schemeLower          &&
        hostMatcher.matches(target.hostLower)      &&
        portMatcher.matches(target.port)           &&
        pathMatcher.matches(target.pathSegments)   &&
        queryPrefixOpt.forall { prefixQuery =>
          target.rawQueryOpt.exists { targetQuery =>
            targetQuery == prefixQuery || targetQuery.startsWith(prefixQuery + "&")
          }
        }

      def toPatternString: String = {
        val portPart =
          (hostMatcher, portMatcher) match {
            case (HostMatcher.AnyHost, PortMatcher.AnyPort) => ""
            case _                                          => portMatcher.toSuffix(schemeLower)
          }
        val queryPart = queryPrefixOpt.map("?" + _).getOrElse("")
        s"$schemeLower://${hostMatcher.toPatternString}$portPart${pathMatcher.toPathString}$queryPart"
      }
    }
  }

  case class Rule(allow: Boolean, pattern: UrlPattern) {
    def toToken: String =
      (if (allow) "+" else "-") + pattern.toPatternString
  }

  val DenyAll : AllowedExternalUrls = AllowedExternalUrls(Nil)
  val AllowAll: AllowedExternalUrls = AllowedExternalUrls(List(Rule(allow = true, UrlPattern.All)))

  def isValidPropertyValue(raw: String): Boolean =
    splitTokens(raw).forall(parseToken(_).isDefined)

  def parse(
    spec           : String,
    base           : Option[AllowedExternalUrls] = None,
    allowPrivateIps: Boolean                     = false
  ): AllowedExternalUrls = {
    val rulesBuf = scala.collection.mutable.ListBuffer.empty[Rule]
    base.foreach(b => rulesBuf ++= b.rules)

    for (token <- splitTokens(spec)) {
      parseToken(token) match {
        case Some(ParsedToken.ClearAll) =>
          rulesBuf.clear()
        case Some(ParsedToken.AddRule(rule)) =>
          rulesBuf += rule
        case None =>
          Logger.warn(s"Ignoring invalid external URL allowlist rule token `$token`")
      }
    }

    AllowedExternalUrls(rulesBuf.toList, allowPrivateIps = allowPrivateIps)
  }

  /**
   * Design-time validator for `<xf:submission resource="...">`, `<fr:databound-select1 resource="...">`,
   * and `<xf:instance src/resource="...">` attributes (which may be static URLs or XPath Value Templates).
   *
   * Never performs DNS resolution. Rejects static URLs and static URL prefixes that cannot possibly match
   * the form's combined internal + external service policies, while allowing dynamic `{...}` expressions
   * whose target host/path is not yet known at design time (runtime strictly validates the evaluated URL).
   */
  def isResourceAvtAllowedForAuthoring(
    rawAvt              : String,
    allowedInternalPaths: AllowedInternalPaths,
    allowedExternalUrls : AllowedExternalUrls,
    allowEchoScheme     : Boolean,
    servicePrefixOpt    : Option[String] = None
  ): Boolean = {
    val trimmed = Option(rawAvt).map(_.trimAllToEmpty).getOrElse("")
    if (trimmed.isEmpty)
      return false

    val braceIdx = trimmed.indexOf('{')
    if (braceIdx < 0) {
      // Static resource URL/path
      if (allowEchoScheme && (trimmed == "echo:" || trimmed.startsWith("echo:") || trimmed == "test:" || trimmed.startsWith("test:")))
        true
      else if (trimmed.startsWith("/"))
        allowedInternalPaths.isPathAllowed(trimmed)
      else
        Try(URI.create(trimmed)).toOption.exists { uri =>
          if (! AllowedInternalPaths.isHttpOrHttpsScheme(uri))
            false
          else
            servicePrefixOpt.flatMap(sp => findInternalPathOpt(uri.normalize, sp).orElse(findInternalPathOpt(uri, sp))) match {
              case Some(_) =>
                allowedInternalPaths.isUrlAllowed(uri, servicePrefixOpt.get, findInternalPathOpt)
              case None =>
                allowedExternalUrls.isExternalUrlAllowed(uri)
            }
        }
    } else if (braceIdx == 0) {
      // Leading `{...}` expression: could resolve to an allowed internal or external URL unless both are empty
      allowedInternalPaths.rules.nonEmpty || allowedExternalUrls.rules.nonEmpty
    } else {
      val staticPrefix = trimmed.substring(0, braceIdx)
      if (allowEchoScheme && (staticPrefix.startsWith("echo:") || staticPrefix.startsWith("test:"))) {
        true
      } else if (staticPrefix.startsWith("/")) {
        canInternalPathPrefixMatch(staticPrefix, allowedInternalPaths)
      } else {
        val lowerPrefix = staticPrefix.toLowerCase
        if (lowerPrefix.startsWith("http://") || lowerPrefix.startsWith("https://")) {
          canExternalUrlPrefixMatch(staticPrefix, allowedInternalPaths, allowedExternalUrls, servicePrefixOpt)
        } else {
          // Non-HTTP scheme with AVT (e.g. `oxf:/{$x}`, `file:/{$x}`) or malformed prefix
          false
        }
      }
    }
  }

  private object Private {

    val Logger = LoggerFactory.createLogger(classOf[AllowedExternalUrls])

    sealed trait ParsedToken
    object ParsedToken {
      case object ClearAll           extends ParsedToken
      case class  AddRule(rule: Rule) extends ParsedToken
    }

    def splitTokens(raw: String): List[String] =
      Option(raw)
        .getOrElse("")
        .replace(',', ' ')
        .splitTo[List]()

    def defaultPortForScheme(schemeLower: String): Int =
      if (schemeLower == "https") 443 else 80

    def findInternalPathOpt(uri: URI, servicePrefix: String): Option[String] = {
      val s = uri.toString
      if (s.startsWith(servicePrefix)) {
        val rest = s.substring(servicePrefix.length)
        Some(if (rest.startsWith("/")) rest else "/" + rest)
      } else {
        None
      }
    }

    def parseToken(token: String): Option[ParsedToken] = {
      if ((token eq null) || token.isEmpty)
        return None

      val (allow, rawPattern) =
        if (token.startsWith("+"))
          (true, token.substring(1))
        else if (token.startsWith("-"))
          (false, token.substring(1))
        else
          (true, token)

      if (rawPattern.isEmpty)
        return None

      if (rawPattern == "*") {
        if (allow)
          Some(ParsedToken.AddRule(Rule(allow = true, UrlPattern.All)))
        else
          Some(ParsedToken.ClearAll)
      } else {
        parseScopedPattern(rawPattern).map(p => ParsedToken.AddRule(Rule(allow = allow, pattern = p)))
      }
    }

    def parseScopedPattern(raw: String): Option[UrlPattern.Scoped] = {
      if (raw.contains("#") || raw.contains("\\") || raw.exists(c => c <= ' ' || c == 0x7f))
        return None

      val schemeSep = raw.indexOf("://")
      if (schemeSep <= 0)
        return None

      val schemeLower = raw.substring(0, schemeSep).toLowerCase
      if (schemeLower != "http" && schemeLower != "https")
        return None

      val afterScheme = raw.substring(schemeSep + 3)
      if (afterScheme.isEmpty)
        return None

      val qIdx = afterScheme.indexOf('?')
      val (authorityAndPath, queryPrefixOpt) =
        if (qIdx >= 0) {
          val q = afterScheme.substring(qIdx + 1)
          if (q.isEmpty)
            return None
          (afterScheme.substring(0, qIdx), Some(q))
        } else {
          (afterScheme, None)
        }

      val slashIdx = authorityAndPath.indexOf('/')
      val (rawAuthority, rawPathOpt) =
        if (slashIdx >= 0)
          (authorityAndPath.substring(0, slashIdx), Some(authorityAndPath.substring(slashIdx)))
        else
          (authorityAndPath, None)

      // Disallow userinfo (`@`) in allowlist rule patterns
      if (rawAuthority.isEmpty || rawAuthority.contains("@"))
        return None

      for {
        (hostMatcher, portMatcher) <- parseAuthorityPattern(schemeLower, rawAuthority)
        pathMatcher                <- parsePathPattern(rawPathOpt)
      } yield
        UrlPattern.Scoped(
          schemeLower    = schemeLower,
          hostMatcher    = hostMatcher,
          portMatcher    = portMatcher,
          pathMatcher    = pathMatcher,
          queryPrefixOpt = queryPrefixOpt
        )
    }

    def parseAuthorityPattern(schemeLower: String, rawAuthority: String): Option[(HostMatcher, PortMatcher)] = {
      val (rawHost, rawPortOpt) =
        if (rawAuthority.startsWith("[")) {
          val closeIdx = rawAuthority.indexOf(']')
          if (closeIdx < 0)
            return None
          val hostPart = rawAuthority.substring(0, closeIdx + 1)
          val rest     = rawAuthority.substring(closeIdx + 1)
          if (rest.isEmpty)
            (hostPart, None)
          else if (rest.startsWith(":"))
            (hostPart, Some(rest.substring(1)))
          else
            return None
        } else {
          val colonIdx = rawAuthority.indexOf(':')
          if (colonIdx >= 0) {
            if (rawAuthority.indexOf(':', colonIdx + 1) >= 0)
              return None
            (rawAuthority.substring(0, colonIdx), Some(rawAuthority.substring(colonIdx + 1)))
          } else {
            (rawAuthority, None)
          }
        }

      val hostMatcherOpt: Option[HostMatcher] =
        if (rawHost == "*") {
          Some(HostMatcher.AnyHost)
        } else if (rawHost.startsWith("*.")) {
          val domain = stripTrailingDotLower(rawHost.substring(2))
          if (isValidDomainName(domain)) Some(HostMatcher.Subdomain(domain)) else None
        } else if (rawHost.contains("*")) {
          None
        } else if (rawHost.startsWith("[") && rawHost.endsWith("]")) {
          IpAddressClassifier.parseIpLiteralBytesOpt(rawHost).map(_ => HostMatcher.Exact(rawHost.toLowerCase))
        } else {
          val hostLower = stripTrailingDotLower(rawHost)
          if (isValidHostnameOrIpv4(hostLower)) Some(HostMatcher.Exact(hostLower)) else None
        }

      val portMatcherOpt: Option[PortMatcher] =
        rawPortOpt match {
          case None =>
            if (rawHost == "*")
              Some(PortMatcher.AnyPort)
            else
              Some(PortMatcher.ExactPort(defaultPortForScheme(schemeLower)))
          case Some("*") =>
            Some(PortMatcher.AnyPort)
          case Some(portStr) if portStr.nonEmpty && portStr.length <= 5 && portStr.forall(c => c >= '0' && c <= '9') =>
            val port = portStr.toInt
            if (port >= 1 && port <= 65535) Some(PortMatcher.ExactPort(port)) else None
          case _ =>
            None
        }

      for {
        hm <- hostMatcherOpt
        pm <- portMatcherOpt
      } yield (hm, pm)
    }

    def stripTrailingDotLower(s: String): String = {
      val lower = s.toLowerCase
      if (lower.endsWith(".") && lower.length > 1) lower.dropRight(1) else lower
    }

    def isValidDomainName(domainLower: String): Boolean =
      domainLower.nonEmpty               &&
      ! domainLower.startsWith(".")      &&
      ! domainLower.endsWith(".")        &&
      ! domainLower.contains("..")       &&
      domainLower.forall(c => (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '-' || c == '.' || c == '_')

    def isValidHostnameOrIpv4(hostLower: String): Boolean =
      isValidDomainName(hostLower)

    def parsePathPattern(rawPathOpt: Option[String]): Option[PathMatcher] =
      rawPathOpt match {
        case None | Some("") | Some("/") | Some("/**") =>
          Some(PathMatcher.AnyPath)
        case Some(rawPath) =>
          if (! rawPath.startsWith("/") || rawPath.contains("//"))
            None
          else {
            val trimmedPath =
              if (rawPath.length > 1 && rawPath.endsWith("/")) rawPath.dropRight(1) else rawPath
            val rawSegments = splitSlashPreserveEmpty(trimmedPath.substring(1))
            if (rawSegments.exists(s => s.isEmpty || s == "." || s == ".."))
              None
            else if (rawSegments.exists(s => s.contains("*") && s != "*" && s != "**"))
              None
            else if (rawSegments.exists(s => s == "*" || s == "**"))
              Some(PathMatcher.Glob(rawSegments))
            else
              AllowedInternalPaths.normalizeAndSplitPath(trimmedPath).map { cleanSegs =>
                val nonTrailingEmpty = dropTrailingEmpty(cleanSegs)
                if (nonTrailingEmpty.isEmpty) PathMatcher.AnyPath else PathMatcher.Prefix(nonTrailingEmpty)
              }
          }
      }

    def dropTrailingEmpty(segments: List[String]): List[String] =
      if (segments.nonEmpty && segments.last.isEmpty) segments.dropRight(1) else segments

    def splitSlashPreserveEmpty(s: String): List[String] = {
      val buf   = scala.collection.mutable.ListBuffer.empty[String]
      var start = 0
      val len   = s.length
      var i     = 0
      while (i < len) {
        if (s.charAt(i) == '/') {
          buf += s.substring(start, i)
          start = i + 1
        }
        i += 1
      }
      buf += s.substring(start)
      buf.toList
    }

    def extractCleanTargetUrl(url: URI): Option[CleanTargetUrl] = {
      if ((url eq null) || ! AllowedInternalPaths.isHttpOrHttpsScheme(url))
        return None

      val rawStr = url.toString
      if (rawStr.exists(c => c <= ' ' || c == 0x7f || c == '\\'))
        return None

      val schemeLower = url.getScheme.toLowerCase
      val rawHost     = Option(url.getHost).map(_.trimAllToEmpty).getOrElse("")
      if (rawHost.isEmpty)
        return None

      // Guard against authority confusion tricks (encoded `@`, `/`, `\` in raw authority)
      val rawAuthority = Option(url.getRawAuthority).getOrElse("")
      val rawAuthorityLower = rawAuthority.toLowerCase
      if (
        rawAuthorityLower.contains("%40") ||
        rawAuthorityLower.contains("%2f") ||
        rawAuthorityLower.contains("%5c")
      )
        return None

      val hostLower =
        if (rawHost.startsWith("[") && rawHost.endsWith("]"))
          rawHost.toLowerCase
        else
          stripTrailingDotLower(rawHost)

      val rawPort = url.getPort
      if (rawPort < -1 || rawPort == 0 || rawPort > 65535)
        return None
      val effectivePort = if (rawPort == -1) defaultPortForScheme(schemeLower) else rawPort

      val rawPath = Option(url.getRawPath).filter(_.nonEmpty).getOrElse("/")
      AllowedInternalPaths.normalizeAndSplitPath(rawPath).map { cleanSegs =>
        CleanTargetUrl(
          schemeLower  = schemeLower,
          hostLower    = hostLower,
          port         = effectivePort,
          pathSegments = dropTrailingEmpty(cleanSegs),
          rawQueryOpt  = Option(url.getRawQuery)
        )
      }
    }

    def canInternalPathPrefixMatch(
      staticPrefix        : String,
      allowedInternalPaths: AllowedInternalPaths
    ): Boolean = {
      val qIdx = staticPrefix.indexOf('?')
      val fIdx = staticPrefix.indexOf('#')
      val queryOrFragIdx =
        if (qIdx >= 0 && fIdx >= 0) math.min(qIdx, fIdx)
        else if (qIdx >= 0) qIdx
        else fIdx

      if (queryOrFragIdx >= 0) {
        // The entire path before `?`/`#` is static
        allowedInternalPaths.isPathAllowed(staticPrefix.substring(0, queryOrFragIdx))
      } else {
        // `{` occurs inside the path; validate the complete static segments preceding `{`
        val lastSlash = staticPrefix.lastIndexOf('/')
        val completePathPrefix =
          if (lastSlash <= 0) "/" else staticPrefix.substring(0, lastSlash)
        AllowedInternalPaths.normalizeAndSplitPath(completePathPrefix) match {
          case None =>
            false
          case Some(prefixSegs) =>
            val cleanPrefix = dropTrailingEmpty(prefixSegs)
            allowedInternalPaths.rules.exists { rule =>
              rule.allow && (
                rule.pattern match {
                  case AllowedInternalPaths.PathPattern.All =>
                    true
                  case AllowedInternalPaths.PathPattern.Segments(patSegs) =>
                    canGlobMatchPrefix(patSegs, cleanPrefix)
                }
              )
            }
        }
      }
    }

    def canExternalUrlPrefixMatch(
      staticPrefix        : String,
      allowedInternalPaths: AllowedInternalPaths,
      allowedExternalUrls : AllowedExternalUrls,
      servicePrefixOpt    : Option[String]
    ): Boolean = {
      if (staticPrefix.contains("\\") || staticPrefix.exists(c => c <= ' ' || c == 0x7f))
        return false

      val schemeSep   = staticPrefix.indexOf("://")
      val schemeLower = staticPrefix.substring(0, schemeSep).toLowerCase
      val afterScheme = staticPrefix.substring(schemeSep + 3)

      val qIdx = afterScheme.indexOf('?')
      val fIdx = afterScheme.indexOf('#')
      val queryOrFragIdx =
        if (qIdx >= 0 && fIdx >= 0) math.min(qIdx, fIdx)
        else if (qIdx >= 0) qIdx
        else fIdx

      if (queryOrFragIdx >= 0) {
        // Authority and path are 100% static; `{` is only in the query/fragment
        val staticBaseUriStr = s"$schemeLower://${afterScheme.substring(0, queryOrFragIdx)}"
        Try(URI.create(staticBaseUriStr)).toOption.exists { baseUri =>
          servicePrefixOpt.flatMap(sp => findInternalPathOpt(baseUri.normalize, sp).orElse(findInternalPathOpt(baseUri, sp))) match {
            case Some(internalPath) =>
              allowedInternalPaths.isPathAllowed(internalPath)
            case None =>
              extractCleanTargetUrl(baseUri).exists { cleanBase =>
                if (! allowedExternalUrls.allowPrivateIps && IpAddressClassifier.isKnownNonPublicHost(cleanBase.hostLower))
                  false
                else
                  canCleanTargetMatchPossiblyDynamicQuery(cleanBase, staticPrefix, allowedExternalUrls)
              }
          }
        }
      } else {
        val slashIdx = afterScheme.indexOf('/')
        if (slashIdx < 0) {
          // `{` is inside the host/authority itself (e.g. `https://{$env}.example.com/api`):
          // allowed at design time only if at least one external rule allows this scheme (or `servicePrefix` uses it)
          servicePrefixOpt.exists(_.toLowerCase.startsWith(s"$schemeLower://")) ||
          allowedExternalUrls.rules.exists {
            case Rule(true, UrlPattern.All)                       => true
            case Rule(true, s: UrlPattern.Scoped)                 => s.schemeLower == schemeLower
            case _                                                => false
          }
        } else {
          // Authority is 100% static; `{` is inside the path
          val staticAuthority = afterScheme.substring(0, slashIdx)
          val partialPath     = afterScheme.substring(slashIdx)
          val lastSlash       = partialPath.lastIndexOf('/')
          val completePath    = if (lastSlash <= 0) "/" else partialPath.substring(0, lastSlash)
          val probeUriStr     = s"$schemeLower://$staticAuthority$completePath"

          Try(URI.create(probeUriStr)).toOption.exists { probeUri =>
            servicePrefixOpt.flatMap(sp => findInternalPathOpt(probeUri.normalize, sp)) match {
              case Some(internalPathPrefix) =>
                canInternalPathPrefixMatch(internalPathPrefix + "/x", allowedInternalPaths) ||
                allowedInternalPaths.isPathAllowed(internalPathPrefix)
              case None =>
                extractCleanTargetUrl(probeUri).exists { cleanProbe =>
                  if (! allowedExternalUrls.allowPrivateIps && IpAddressClassifier.isKnownNonPublicHost(cleanProbe.hostLower))
                    false
                  else {
                    // Check if at least one allow rule can match this static `(scheme, host, port)` + path prefix,
                    // without being unconditionally overridden by a later blanket deny rule on the same host & prefix.
                    var possiblyAllowed = false
                    for (rule <- allowedExternalUrls.rules) {
                      rule.pattern match {
                        case UrlPattern.All =>
                          possiblyAllowed = rule.allow
                        case scoped: UrlPattern.Scoped =>
                          val hostAndPortMatch =
                            scoped.schemeLower == cleanProbe.schemeLower &&
                            scoped.hostMatcher.matches(cleanProbe.hostLower) &&
                            scoped.portMatcher.matches(cleanProbe.port)
                          if (hostAndPortMatch) {
                            if (rule.allow) {
                              if (scoped.pathMatcher.canPossiblyMatchPrefix(cleanProbe.pathSegments))
                                possiblyAllowed = true
                            } else {
                              // Only clear `possiblyAllowed` if this deny rule unconditionally covers ALL extensions of `cleanProbe`
                              val coversAllExtensions =
                                scoped.queryPrefixOpt.isEmpty && (
                                  scoped.pathMatcher match {
                                    case PathMatcher.AnyPath =>
                                      true
                                    case PathMatcher.Prefix(denyPrefix) =>
                                      cleanProbe.pathSegments.length >= denyPrefix.length &&
                                      cleanProbe.pathSegments.take(denyPrefix.length) == denyPrefix
                                    case PathMatcher.Glob(_) =>
                                      false
                                  }
                                )
                              if (coversAllExtensions)
                                possiblyAllowed = false
                            }
                          }
                      }
                    }
                    possiblyAllowed
                  }
                }
            }
          }
        }
      }
    }

    def canCleanTargetMatchPossiblyDynamicQuery(
      cleanBase          : CleanTargetUrl,
      staticPrefix       : String,
      allowedExternalUrls: AllowedExternalUrls
    ): Boolean = {
      val qIdx             = staticPrefix.indexOf('?')
      val staticQuerySoFar = if (qIdx >= 0) staticPrefix.substring(qIdx + 1) else ""
      var possiblyAllowed  = false
      for (rule <- allowedExternalUrls.rules) {
        rule.pattern match {
          case UrlPattern.All =>
            possiblyAllowed = rule.allow
          case scoped: UrlPattern.Scoped =>
            val baseMatches =
              scoped.schemeLower == cleanBase.schemeLower       &&
              scoped.hostMatcher.matches(cleanBase.hostLower)   &&
              scoped.portMatcher.matches(cleanBase.port)        &&
              scoped.pathMatcher.matches(cleanBase.pathSegments)
            if (baseMatches) {
              if (rule.allow) {
                val queryCompatible =
                  scoped.queryPrefixOpt.forall { reqQuery =>
                    val commonLen = math.min(reqQuery.length, staticQuerySoFar.length)
                    reqQuery.substring(0, commonLen) == staticQuerySoFar.substring(0, commonLen)
                  }
                if (queryCompatible)
                  possiblyAllowed = true
              } else if (scoped.queryPrefixOpt.isEmpty) {
                possiblyAllowed = false
              }
            }
        }
      }
      possiblyAllowed
    }

    // Standard O(P * S) DP matcher for glob path segments (`*` = single segment, `**` = zero or more segments)
    def matchGlobSegments(pattern: List[String], path: List[String]): Boolean = {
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
              curr(si) = if (pat == "*") seg.nonEmpty else pat == seg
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

    // Returns true if `pattern` can match some path `prefix ++ rest` for any `rest: List[String]`
    def canGlobMatchPrefix(pattern: List[String], prefix: List[String]): Boolean = {
      val pArr = pattern.toArray
      val sArr = prefix.toArray
      val pLen = pArr.length
      val sLen = sArr.length

      // `dp(pi)(si)` = pattern[0..pi) can match prefix[0..si)
      val dp = Array.ofDim[Boolean](pLen + 1, sLen + 1)
      dp(0)(0) = true

      var pi = 1
      while (pi <= pLen) {
        val pat = pArr(pi - 1)
        if (pat == "**") {
          var si = 0
          while (si <= sLen) {
            dp(pi)(si) = dp(pi - 1)(si) || (si > 0 && dp(pi)(si - 1))
            si += 1
          }
        } else {
          var si = 1
          while (si <= sLen) {
            if (dp(pi - 1)(si - 1)) {
              val seg = sArr(si - 1)
              dp(pi)(si) = if (pat == "*") seg.nonEmpty else pat == seg
            }
            si += 1
          }
        }
        pi += 1
      }

      // Pattern can match `prefix ++ rest` iff SOME pattern prefix `0..pi` consumed ALL of `prefix` (`sLen`)
      // (meaning remaining pattern tokens `pi..pLen` can match `rest`), OR the entire pattern `pLen` ends with `**`
      // after matching a prefix of `prefix`.
      (0 to pLen).exists(k => dp(k)(sLen))
    }
  }
}
