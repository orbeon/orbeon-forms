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


trait LoggingContextSupportTrait {

  type ContextSnapshot

  val KeyPrefix: String = "orbeon."

  def orbeonKey(name: String): String =
    KeyPrefix + name

  def snapshotContext(): ContextSnapshot

  def withContextSnapshot[T](snapshot: ContextSnapshot)(body: => T): T

  def withMdc[T](
    entries   : Iterable[(String, String)],
    removeKeys: Iterable[String] = Nil
  )(
    body      : => T
  ): T

  def withOrbeonContext[T](
    pairs      : Iterable[(String, String)],
    removeNames: Iterable[String] = Nil
  )(
    body       : => T
  ): T =
    if (pairs.isEmpty && removeNames.isEmpty)
      body
    else
      withMdc(
        entries    = pairs.map { case (k, v) => orbeonKey(k) -> v },
        removeKeys = removeNames.map(orbeonKey)
      )(body)

  def putOrbeonContext(
    pairs      : Iterable[(String, String)],
    removeNames: Iterable[String] = Nil
  ): Unit

  def currentOrbeonValueOpt(name: String): Option[String]
}

object LoggingContextSupport extends LoggingContextSupportPlatform with LoggingContextSupportTrait
