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
package org.orbeon.oxf.test

import org.orbeon.oxf.properties.PropertyLoader
import org.orbeon.oxf.util.CoreCrossPlatformSupport
import org.orbeon.properties.api

import java.util as ju
import java.util.concurrent.atomic.AtomicLong
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*


object DynamicTestPropertyProvider {

  case class PropertyDef(
    getName                        : String,
    getValue                       : String,
    getType                        : String,
    getNamespaces                  : ju.Map[String, String] = ju.Collections.emptyMap[String, String](),
    getCategory                    : ju.Optional[String]    = ju.Optional.empty(),
    getProfiles                    : ju.Collection[String]  = ju.Collections.emptyList[String](),
    override val isEncrypted       : Boolean                = false,
    override val getExtensionAttributes: ju.Map[String, String] = ju.Collections.emptyMap[String, String]()
  ) extends api.PropertyDefinition

  val ProviderClassName: String = classOf[DynamicTestPropertyProvider].getName

  @volatile
  private var currentOverrides: Map[(String, List[String]), PropertyDef] = Map.empty

  private val version = new AtomicLong(0L)

  def withOverrides[T](overrides: (String, (String, String))*)(thunk: => T): T =
    withDefinitionOverrides(
      overrides.map { case (name, (typeName, value)) =>
        PropertyDef(getName = name, getValue = value, getType = typeName)
      }*
    )(thunk)

  def withDefinitionOverrides[T](overrides: PropertyDef*)(thunk: => T): T = {
    val previous = currentOverrides
    val mapped   = overrides.map(d => (d.getName, d.getProfiles.asScala.toList) -> d)
    currentOverrides = previous ++ mapped
    version.incrementAndGet()
    invalidateCache()
    try {
      thunk
    } finally {
      currentOverrides = previous
      version.incrementAndGet()
      invalidateCache()
    }
  }

  private def invalidateCache(): Unit = {
    val requestOpt = Option(CoreCrossPlatformSupport.externalContext).flatMap(ec => Option(ec.getRequest))
    PropertyLoader.invalidateProviderCache(ProviderClassName, requestOpt)
  }
}

class DynamicTestPropertyProvider extends api.PropertyProvider {

  import DynamicTestPropertyProvider.*

  def getPropertiesIfNeeded(
    cacheKey   : ju.Optional[api.CacheKey],
    eTag       : ju.Optional[api.ETag],
    request    : ju.Optional[api.Request],
    credentials: ju.Optional[api.Credentials],
    session    : ju.Optional[api.Session],
    extension  : ju.Map[String, Any]
  ): ju.Optional[api.PropertyDefinitionsWithETag] = {
    val currentETag = version.get().toString
    if (eTag.toScala.contains(currentETag)) {
      ju.Optional.empty()
    } else {
      val defs: api.PropertyDefinitions =
        currentOverrides.values.map(d => d: api.PropertyDefinition).asJavaCollection

      ju.Optional.of(
        new api.PropertyDefinitionsWithETag {
          val getProperties: api.PropertyDefinitions = defs
          val getETag      : api.ETag                = currentETag
        }
      )
    }
  }
}
