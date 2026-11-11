package org.orbeon.saxon.function

import org.orbeon.oxf.externalcontext.UrlRewriteMode
import org.orbeon.oxf.util.CollectionUtils.collectByErasedType
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.CoreCrossPlatformSupport
import org.orbeon.oxf.xml.SaxonUtils
import org.orbeon.saxon.value.AtomicValue


object CoreSupport {

  def property(propertyName: String): Option[AtomicValue] =
    property(propertyName, checkSensitive = true)

  def property(propertyName: String, checkSensitive: Boolean): Option[AtomicValue] =
    if (checkSensitive && PropertySet.isSensitivePropertyName(propertyName))
      None
    else {
      CoreCrossPlatformSupport.properties.getObjectOpt(propertyName) map
      SaxonUtils.convertJavaObjectToSaxonObject                      flatMap
      collectByErasedType[AtomicValue]
    }

  def propertyAsString(propertyName: String): Option[String] =
    property(propertyName) map (_.getStringValue)

  def propertiesStartsWith(propertyName: String): List[AtomicValue] =
    for {
      property <- CoreCrossPlatformSupport.properties.propertiesStartsWith(propertyName)
      if ! PropertySet.isSensitivePropertyName(property)
    } yield
      SaxonUtils.convertJavaObjectToSaxonObject(property).asInstanceOf[AtomicValue]

  def rewriteResourceURI(uri: String, absolute: Boolean): String =
    CoreCrossPlatformSupport.externalContext.getResponse.rewriteResourceURL(
      uri,
      if (absolute)
        UrlRewriteMode.Absolute
      else
        UrlRewriteMode.AbsolutePathOrRelative
    )
}
