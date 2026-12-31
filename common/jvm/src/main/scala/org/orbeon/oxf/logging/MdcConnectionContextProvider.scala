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
package org.orbeon.oxf.logging

import org.orbeon.connection.ConnectionContextProvider
import org.slf4j.MDC

import java.net.URI
import java.util as ju


case class MdcConnectionContext(contextMapOpt: Option[ju.Map[String, String]])

/**
 * Propagates SLF4J MDC context across asynchronous HTTP connections (`Connection.connectAsync`).
 */
class MdcConnectionContextProvider extends ConnectionContextProvider[MdcConnectionContext] {

  private val previousMaps = new ThreadLocal[List[Option[ju.Map[String, String]]]]

  def getContext(extension: ju.Map[String, Any]): MdcConnectionContext =
    MdcConnectionContext(LoggingContextSupport.snapshotContext())

  def pushContext(
    ctx      : MdcConnectionContext,
    url      : URI,
    method   : String,
    headers  : ju.Map[String, Array[String]],
    extension: ju.Map[String, Any]
  ): Unit = {
    val prev = Option(MDC.getCopyOfContextMap).filter(! _.isEmpty)
    val tail = Option(previousMaps.get()).getOrElse(Nil)
    previousMaps.set(prev :: tail)
    LoggingContextSupport.restoreMap(ctx.contextMapOpt.orNull)
  }

  def popContext(ctx: MdcConnectionContext): Unit =
    Option(previousMaps.get()) match {
      case Some(prev :: tail) =>
        if (tail.isEmpty)
          previousMaps.remove()
        else
          previousMaps.set(tail)
        LoggingContextSupport.restoreMap(prev.orNull)
      case _ =>
        previousMaps.remove()
        MDC.clear()
    }
}
