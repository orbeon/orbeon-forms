package org.orbeon.io

import org.orbeon.oxf.util.PathUtils

import java.net.URI


object UriUtils {

  def removeQueryAndFragment(uri: URI): URI =
    if (uri.isOpaque)
      new URI(uri.getScheme, PathUtils.splitQuery(uri.getSchemeSpecificPart)._1, null)
    else
      new URI(uri.getScheme, uri.getAuthority, uri.getPath, null)

  def removeUserInfo(uri: URI): URI =
    if (uri.isOpaque || uri.getRawUserInfo == null)
      uri
    else {
      val schemePart    = Option(uri.getScheme).map(_ + ":").getOrElse("")
      val authorityPart = Option(uri.getRawAuthority).map(a => "//" + a.stripPrefix(s"${uri.getRawUserInfo}@")).getOrElse("")
      val pathPart      = Option(uri.getRawPath).getOrElse("")
      val queryPart     = Option(uri.getRawQuery).map("?" + _).getOrElse("")
      val fragmentPart  = Option(uri.getRawFragment).map("#" + _).getOrElse("")
      new URI(s"$schemePart$authorityPart$pathPart$queryPart$fragmentPart")
    }
}
