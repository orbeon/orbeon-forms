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

import org.scalatest.funspec.AnyFunSpecLike


class IpAddressClassifierTest extends AnyFunSpecLike {

  describe("IpAddressClassifier") {

    it("must classify public IPv4, IPv6, and domain names as allowed") {
      val publicHosts = List(
        "api.example.com",
        "localhost.example.com",
        "notlocalhost.org",
        "93.184.216.34",
        "8.8.8.8",
        "1.1.1.1",
        "172.15.255.255",
        "172.32.0.1",
        "100.63.255.255",
        "100.128.0.1",
        "192.169.0.1",
        "[2606:2800:220:1:248:1893:25c8:1946]",
        "[2001:4860:4860::8888]",
        "[::ffff:93.184.216.34]"
      )
      for (host <- publicHosts)
        assert(! IpAddressClassifier.isKnownNonPublicHost(host), s"Expected `$host` to be classified as public")
    }

    it("must classify loopback, link-local/IMDS, private RFC 1918, CGNAT, multicast, and reserved IPv4 addresses as non-public") {
      val nonPublicIpv4 = List(
        "0.0.0.0",
        "0.1.2.3",
        "127.0.0.1",
        "127.255.255.254",
        "10.0.0.1",
        "10.255.255.255",
        "100.64.0.1",
        "100.100.100.200",
        "100.127.255.254",
        "169.254.169.254",
        "169.254.0.1",
        "172.16.0.1",
        "172.31.255.255",
        "192.0.0.1",
        "192.168.0.1",
        "192.168.255.254",
        "198.18.0.1",
        "198.19.255.254",
        "224.0.0.1",
        "240.0.0.1",
        "255.255.255.255"
      )
      for (host <- nonPublicIpv4)
        assert(IpAddressClassifier.isKnownNonPublicHost(host), s"Expected `$host` to be classified as non-public")
    }

    it("must classify obfuscated shorthand, octal, hex, and integer IPv4 SSRF literals as non-public") {
      val obfuscatedNonPublic = List(
        "127.1",
        "127.0.1",
        "2130706433",     // 127.0.0.1
        "0x7f000001",     // 127.0.0.1
        "0177.0.0.1",     // 127.0.0.1
        "0177.0000.0000.0001",
        "2852039166",     // 169.254.169.254
        "0xa9fea9fe",     // 169.254.169.254
        "169.254.43518",  // 169.254.169.254
        "0"               // 0.0.0.0
      )
      for (host <- obfuscatedNonPublic)
        assert(IpAddressClassifier.isKnownNonPublicHost(host), s"Expected obfuscated `$host` to be classified as non-public")
    }

    it("must classify IPv6 loopback, link-local, ULA, multicast, and IPv4-embedded IPv6 forms as non-public") {
      val nonPublicIpv6 = List(
        "[::]",
        "[::1]",
        "[0:0:0:0:0:0:0:1]",
        "[fe80::1]",
        "[fe80::1%25eth0]",
        "[fec0::1]",
        "[fc00::1]",
        "[fd12:3456:789a::1]",
        "[ff02::1]",
        "[::ffff:127.0.0.1]",
        "[::ffff:169.254.169.254]",
        "[::ffff:a9fe:a9fe]",
        "[::ffff:10.0.0.1]",
        "[::127.0.0.1]",
        "[64:ff9b::169.254.169.254]",
        "[64:ff9b::a9fe:a9fe]",
        "[2002:7f00:1::1]"
      )
      for (host <- nonPublicIpv6)
        assert(IpAddressClassifier.isKnownNonPublicHost(host), s"Expected `$host` to be classified as non-public")
    }

    it("must classify localhost and *.localhost (RFC 6761) as non-public") {
      val localhostForms = List(
        "localhost",
        "LOCALHOST",
        "localhost.",
        "api.localhost",
        "a.b.localhost."
      )
      for (host <- localhostForms)
        assert(IpAddressClassifier.isKnownNonPublicHost(host), s"Expected `$host` to be classified as non-public")
    }
  }
}
