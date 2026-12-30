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


/**
 * Cross-platform classifier for non-public (loopback, link-local / cloud metadata, private RFC 1918,
 * Carrier-Grade NAT, IPv6 ULA, unspecified, multicast, and reserved) IP addresses and hostnames.
 */
object IpAddressClassifier {

  import Private.*

  def isKnownNonPublicHost(rawHost: String): Boolean = {
    val cleaned = normalizeHost(rawHost)
    if (cleaned.isEmpty)
      true
    else if (cleaned == "localhost" || cleaned.endsWith(".localhost"))
      true
    else
      parseIpLiteralBytesOpt(cleaned).exists(isNonPublicIpBytes)
  }

  def parseIpLiteralBytesOpt(rawHost: String): Option[Array[Byte]] = {
    val trimmed = Option(rawHost).map(_.trimAllToEmpty).getOrElse("")
    if (trimmed.isEmpty)
      None
    else if (trimmed.startsWith("[") && trimmed.endsWith("]"))
      parseIpv6BytesOpt(stripIpv6Zone(trimmed.substring(1, trimmed.length - 1)))
    else if (trimmed.indexOf(':') >= 0)
      parseIpv6BytesOpt(stripIpv6Zone(trimmed))
    else {
      val noTrailingDot = stripTrailingDots(trimmed)
      parseIpv4BytesFlexibleOpt(noTrailingDot)
    }
  }

  def isNonPublicIpBytes(bytes: Array[Byte]): Boolean =
    if (bytes eq null)
      true
    else if (bytes.length == 4)
      isNonPublicIpv4(
        bytes(0) & 0xff,
        bytes(1) & 0xff,
        bytes(2) & 0xff,
        bytes(3) & 0xff
      )
    else if (bytes.length == 16)
      isNonPublicIpv6(bytes)
    else
      true

  private object Private {

    def stripTrailingDots(s: String): String = {
      var end = s.length
      while (end > 0 && s.charAt(end - 1) == '.')
        end -= 1
      if (end == s.length) s else s.substring(0, end)
    }

    def stripIpv6Zone(s: String): String = {
      val pctIdx = s.indexOf('%')
      if (pctIdx >= 0) s.substring(0, pctIdx) else s
    }

    def normalizeHost(rawHost: String): String = {
      val trimmed = Option(rawHost).map(_.trimAllToEmpty.toLowerCase).getOrElse("")
      if (trimmed.startsWith("[") && trimmed.endsWith("]"))
        trimmed
      else
        stripTrailingDots(trimmed)
    }

    def isNonPublicIpv4(b0: Int, b1: Int, b2: Int, b3: Int): Boolean = {
      val _ = b3
      // 0.0.0.0/8 ("this network" / unspecified)
      b0 == 0                                          ||
      // 10.0.0.0/8 (RFC 1918 private)
      b0 == 10                                         ||
      // 100.64.0.0/10 (RFC 6598 Carrier-Grade NAT / cloud internal metadata)
      (b0 == 100 && (b1 & 0xc0) == 64)                 ||
      // 127.0.0.0/8 (Loopback)
      b0 == 127                                        ||
      // 169.254.0.0/16 (Link-local / Cloud IMDS 169.254.169.254)
      (b0 == 169 && b1 == 254)                         ||
      // 172.16.0.0/12 (RFC 1918 private)
      (b0 == 172 && (b1 & 0xf0) == 16)                 ||
      // 192.0.0.0/24 (IETF protocol assignments)
      (b0 == 192 && b1 == 0 && b2 == 0)                ||
      // 192.168.0.0/16 (RFC 1918 private)
      (b0 == 192 && b1 == 168)                         ||
      // 198.18.0.0/15 (RFC 2544 benchmarking)
      (b0 == 198 && (b1 & 0xfe) == 18)                 ||
      // 224.0.0.0/4 (Multicast) and 240.0.0.0/4 (Reserved / Broadcast)
      (b0 & 0xe0) == 224
    }

    def isNonPublicIpv6(bytes: Array[Byte]): Boolean = {
      val b0 = bytes(0) & 0xff
      val b1 = bytes(1) & 0xff

      // Unspecified `::/128` or Loopback `::1/128`
      val first15Zero = (0 until 15).forall(i => bytes(i) == 0)
      if (first15Zero && ((bytes(15) & 0xff) == 0 || (bytes(15) & 0xff) == 1))
        return true

      // IPv4-mapped `::ffff:0:0/96`
      val isIpv4Mapped =
        (0 until 10).forall(i => bytes(i) == 0) &&
        (bytes(10) & 0xff) == 0xff              &&
        (bytes(11) & 0xff) == 0xff
      if (isIpv4Mapped)
        return isNonPublicIpv4(bytes(12) & 0xff, bytes(13) & 0xff, bytes(14) & 0xff, bytes(15) & 0xff)

      // IPv4-translated `::ffff:0:0:0/96`
      val isIpv4Translated =
        (0 until 8).forall(i => bytes(i) == 0) &&
        (bytes(8) & 0xff) == 0xff              &&
        (bytes(9) & 0xff) == 0xff              &&
        bytes(10) == 0                         &&
        bytes(11) == 0
      if (isIpv4Translated)
        return isNonPublicIpv4(bytes(12) & 0xff, bytes(13) & 0xff, bytes(14) & 0xff, bytes(15) & 0xff)

      // Deprecated IPv4-compatible `::a.b.c.d/96`
      val isIpv4Compatible = (0 until 12).forall(i => bytes(i) == 0)
      if (isIpv4Compatible)
        return isNonPublicIpv4(bytes(12) & 0xff, bytes(13) & 0xff, bytes(14) & 0xff, bytes(15) & 0xff)

      // NAT64 `64:ff9b::/96` and `64:ff9b:1::/48`
      val isNat64WellKnown =
        b0 == 0x00 && b1 == 0x64 && (bytes(2) & 0xff) == 0xff && (bytes(3) & 0xff) == 0x9b &&
        (4 until 12).forall(i => bytes(i) == 0)
      val isNat64LocalUse =
        b0 == 0x00 && b1 == 0x64 && (bytes(2) & 0xff) == 0xff && (bytes(3) & 0xff) == 0x9b &&
        bytes(4) == 0 && (bytes(5) & 0xff) == 1
      if (isNat64WellKnown || isNat64LocalUse)
        return isNonPublicIpv4(bytes(12) & 0xff, bytes(13) & 0xff, bytes(14) & 0xff, bytes(15) & 0xff)

      // 6to4 `2002::/16` (embeds IPv4 in bytes 2..5)
      if (b0 == 0x20 && b1 == 0x02)
        return isNonPublicIpv4(bytes(2) & 0xff, bytes(3) & 0xff, bytes(4) & 0xff, bytes(5) & 0xff)

      // Unique Local `fc00::/7`
      if ((b0 & 0xfe) == 0xfc)
        return true

      // Link-local `fe80::/10` or deprecated site-local `fec0::/10`
      if (b0 == 0xfe && (b1 & 0x80) == 0x80)
        return true

      // Multicast `ff00::/8`
      if (b0 == 0xff)
        return true

      false
    }

    def splitByCharPreserveEmpty(s: String, sep: Char): Array[String] = {
      val buf   = scala.collection.mutable.ArrayBuffer.empty[String]
      var start = 0
      val len   = s.length
      var i     = 0
      while (i < len) {
        if (s.charAt(i) == sep) {
          buf += s.substring(start, i)
          start = i + 1
        }
        i += 1
      }
      buf += s.substring(start)
      buf.toArray
    }

    // Parses standard dotted-decimal IPv4 as well as shorthand/octal/hex forms accepted by BSD/OS `inet_aton`
    // (`127.1`, `127.0.1`, `2130706433`, `0x7f000001`, `0177.0.0.1`).
    def parseIpv4BytesFlexibleOpt(host: String): Option[Array[Byte]] = {
      if (host.isEmpty)
        return None

      val parts = splitByCharPreserveEmpty(host, '.')
      if (parts.length < 1 || parts.length > 4 || parts.exists(_.isEmpty))
        return None

      val nums = new Array[Long](parts.length)
      var i    = 0
      while (i < parts.length) {
        parseUnsignedComponentOpt(parts(i)) match {
          case Some(v) => nums(i) = v
          case None    => return None
        }
        i += 1
      }

      val value32: Long =
        parts.length match {
          case 1 =>
            if (nums(0) > 0xffffffffL) return None
            nums(0)
          case 2 =>
            if (nums(0) > 0xffL || nums(1) > 0xffffffL) return None
            (nums(0) << 24) | nums(1)
          case 3 =>
            if (nums(0) > 0xffL || nums(1) > 0xffL || nums(2) > 0xffffL) return None
            (nums(0) << 24) | (nums(1) << 16) | nums(2)
          case 4 =>
            if (nums(0) > 0xffL || nums(1) > 0xffL || nums(2) > 0xffL || nums(3) > 0xffL) return None
            (nums(0) << 24) | (nums(1) << 16) | (nums(2) << 8) | nums(3)
          case _ =>
            return None
        }

      Some(
        Array(
          ((value32 >>> 24) & 0xffL).toByte,
          ((value32 >>> 16) & 0xffL).toByte,
          ((value32 >>>  8) & 0xffL).toByte,
          ( value32         & 0xffL).toByte
        )
      )
    }

    def parseUnsignedComponentOpt(part: String): Option[Long] = {
      if (part.isEmpty || part.length > 16)
        return None

      val (radix, startIdx) =
        if (part.startsWith("0x") || part.startsWith("0X"))
          (16, 2)
        else if (part.length > 1 && part.charAt(0) == '0')
          (8, 1)
        else
          (10, 0)

      if (startIdx >= part.length)
        return None

      var acc = 0L
      var i   = startIdx
      while (i < part.length) {
        val c = part.charAt(i)
        val digit =
          if (c >= '0' && c <= '9')      c - '0'
          else if (c >= 'a' && c <= 'f') c - 'a' + 10
          else if (c >= 'A' && c <= 'F') c - 'A' + 10
          else                           -1
        if (digit < 0 || digit >= radix)
          return None
        acc = acc * radix + digit
        if (acc > 0xffffffffL)
          return None
        i += 1
      }
      Some(acc)
    }

    def parseStrictDottedIpv4Opt(s: String): Option[Array[Byte]] = {
      val parts = splitByCharPreserveEmpty(s, '.')
      if (parts.length != 4)
        return None
      val out = new Array[Byte](4)
      var i   = 0
      while (i < 4) {
        val p = parts(i)
        if (p.isEmpty || p.length > 3 || ! p.forall(c => c >= '0' && c <= '9') || (p.length > 1 && p.charAt(0) == '0'))
          return None
        val v = p.toInt
        if (v < 0 || v > 255)
          return None
        out(i) = v.toByte
        i += 1
      }
      Some(out)
    }

    def parseIpv6BytesOpt(raw: String): Option[Array[Byte]] = {
      if (raw.isEmpty)
        return None

      // Handle embedded trailing IPv4 (e.g. `::ffff:169.254.169.254`)
      val normalized =
        if (raw.indexOf('.') >= 0) {
          val lastColon = raw.lastIndexOf(':')
          if (lastColon < 0)
            return None
          val ipv4Part = raw.substring(lastColon + 1)
          parseStrictDottedIpv4Opt(ipv4Part) match {
            case Some(v4) =>
              val hi = ((v4(0) & 0xff) << 8) | (v4(1) & 0xff)
              val lo = ((v4(2) & 0xff) << 8) | (v4(3) & 0xff)
              s"${raw.substring(0, lastColon + 1)}${Integer.toHexString(hi)}:${Integer.toHexString(lo)}"
            case None =>
              return None
          }
        } else {
          raw
        }

      val doubleColonIdx = normalized.indexOf("::")
      if (doubleColonIdx >= 0 && normalized.indexOf("::", doubleColonIdx + 2) >= 0)
        return None

      val (headGroups, tailGroups) =
        if (doubleColonIdx >= 0) {
          val left  = normalized.substring(0, doubleColonIdx)
          val right = normalized.substring(doubleColonIdx + 2)
          val lList = if (left.isEmpty)  Array.empty[String] else splitByCharPreserveEmpty(left, ':')
          val rList = if (right.isEmpty) Array.empty[String] else splitByCharPreserveEmpty(right, ':')
          if (lList.length + rList.length > 7)
            return None
          (lList, rList)
        } else {
          val groups = splitByCharPreserveEmpty(normalized, ':')
          if (groups.length != 8)
            return None
          (groups, Array.empty[String])
        }

      val out = new Array[Byte](16)
      var pos = 0

      var i = 0
      while (i < headGroups.length) {
        parseHex16Opt(headGroups(i)) match {
          case Some(v) =>
            out(pos)     = ((v >>> 8) & 0xff).toByte
            out(pos + 1) = (v & 0xff).toByte
            pos += 2
          case None =>
            return None
        }
        i += 1
      }

      if (doubleColonIdx >= 0) {
        val zeroGroups = 8 - (headGroups.length + tailGroups.length)
        pos += zeroGroups * 2
      }

      var j = 0
      while (j < tailGroups.length) {
        parseHex16Opt(tailGroups(j)) match {
          case Some(v) =>
            out(pos)     = ((v >>> 8) & 0xff).toByte
            out(pos + 1) = (v & 0xff).toByte
            pos += 2
          case None =>
            return None
        }
        j += 1
      }

      if (pos == 16) Some(out) else None
    }

    def parseHex16Opt(group: String): Option[Int] = {
      if (group.isEmpty || group.length > 4)
        return None
      var acc = 0
      var i   = 0
      while (i < group.length) {
        val c = group.charAt(i)
        val d =
          if (c >= '0' && c <= '9')      c - '0'
          else if (c >= 'a' && c <= 'f') c - 'a' + 10
          else if (c >= 'A' && c <= 'F') c - 'A' + 10
          else                           -1
        if (d < 0)
          return None
        acc = (acc << 4) | d
        i += 1
      }
      Some(acc)
    }
  }
}
