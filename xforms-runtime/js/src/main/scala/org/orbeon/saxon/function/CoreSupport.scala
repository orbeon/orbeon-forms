package org.orbeon.saxon.function

import org.orbeon.oxf.externalcontext.UrlRewriteMode
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.CoreCrossPlatformSupport
import org.orbeon.oxf.xml.SaxonUtils
import org.orbeon.saxon.value.AtomicValue
import shapeless.syntax.typeable.*

object CoreSupport {

  // Also in `object Property` in `core`
  def property(propertyName: String, profileOpt: Option[String], checkSensitive: Boolean = true): Option[AtomicValue] =
    if (checkSensitive && PropertySet.isSensitivePropertyName(propertyName))
      None
    else {
      val ps = CoreCrossPlatformSupport.properties
      if (checkSensitive && ps.isSensitiveProperty(propertyName, profileOpt))
        None
      else
        ps.getObjectOpt(propertyName, profileOpt)
          .map(SaxonUtils.convertJavaObjectToSaxonObject)
          .flatMap(_.cast[AtomicValue])
    }

  def propertyAsString(propertyName: String, profileOpt: Option[String]): Option[String] =
    property(propertyName, profileOpt).map(_.getStringValue)

  def propertiesStartsWith(propertyName: String): List[AtomicValue] = {
    val ps = CoreCrossPlatformSupport.properties
    for {
      property <- ps.propertiesStartsWith(propertyName)
      if ! ps.isSensitiveProperty(property)
    } yield
      SaxonUtils.convertJavaObjectToSaxonObject(property).asInstanceOf[AtomicValue]
  }

  def rewriteResourceURI(uri: String, absolute: Boolean): String =
    CoreCrossPlatformSupport.externalContext.getResponse.rewriteResourceURL(
      uri,
      if (absolute)
        UrlRewriteMode.Absolute
      else
        UrlRewriteMode.AbsolutePathOrRelative
    )
}
