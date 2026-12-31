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

import org.slf4j.MDC

import java.util as ju


trait LoggingContextSupportPlatform extends LoggingContextSupportTrait {

  type ContextSnapshot = Option[ju.Map[String, String]]

  def snapshotContext(): ContextSnapshot =
    Option(MDC.getCopyOfContextMap).filter(! _.isEmpty)

  def withContextSnapshot[T](snapshot: ContextSnapshot)(body: => T): T = {
    val prevMap = MDC.getCopyOfContextMap
    restoreMap(snapshot.orNull)
    try
      body
    finally
      restoreMap(prevMap)
  }

  def withMdc[T](
    entries   : Iterable[(String, String)],
    removeKeys: Iterable[String] = Nil
  )(
    body      : => T
  ): T =
    if (entries.isEmpty && removeKeys.isEmpty) {
      body
    } else {
      val prevMap = MDC.getCopyOfContextMap
      applyUpdates(entries, removeKeys)
      try
        body
      finally
        restoreMap(prevMap)
    }

  def putOrbeonContext(
    pairs      : Iterable[(String, String)],
    removeNames: Iterable[String] = Nil
  ): Unit =
    if (pairs.nonEmpty || removeNames.nonEmpty)
      applyUpdates(
        entries    = pairs.map { case (k, v) => orbeonKey(k) -> v },
        removeKeys = removeNames.map(orbeonKey)
      )

  def currentOrbeonValueOpt(name: String): Option[String] =
    Option(MDC.get(orbeonKey(name)))

  private[logging] def restoreMap(mapOrNull: ju.Map[String, String]): Unit =
    if ((mapOrNull eq null) || mapOrNull.isEmpty)
      MDC.clear()
    else
      MDC.setContextMap(mapOrNull)

  private def applyUpdates(
    entries   : Iterable[(String, String)],
    removeKeys: Iterable[String]
  ): Unit = {
    removeKeys.foreach { k =>
      if (k ne null)
        MDC.remove(k)
    }
    entries.foreach { case (k, v) =>
      if ((k ne null) && (v ne null))
        MDC.put(k, v)
    }
  }
}
