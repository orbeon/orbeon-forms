/**
 * Copyright (C) 2009 Orbeon, Inc.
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
package org.orbeon.oxf.properties

import cats.syntax.option.*
import org.orbeon.dom.QName
import org.orbeon.oxf.common.{OXFException, ValidationException}
import org.orbeon.oxf.http.Headers
import org.orbeon.oxf.properties.PropertySet.*
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.MarkupUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xml.XMLConstants.*
import org.orbeon.oxf.xml.dom.Extensions
import org.orbeon.oxf.xml.{SaxonUtils, XMLConstants}
import org.orbeon.properties.api
import org.orbeon.xml.NamespaceMapping
import shapeless.syntax.typeable.*

import java.net.URI
import java.util.regex.Pattern
import java.{lang as jl, util as ju}
import scala.collection.mutable
import scala.util.control.NonFatal
import scala.jdk.CollectionConverters.*


case class Property(
  typ                : QName,
  value              : AnyRef,
  namespaces         : Map[String, String],
  name               : String,
  profiles           : List[String]       = Nil,
  encrypted          : Boolean            = false,
  extensionAttributes: Map[QName, String] = Map.empty,
  fromBootProvider   : Boolean            = false
) {

  private var _associatedValue: Option[Any] = None

  def associatedValue[U](evaluate: Property => U): U = {
    if (_associatedValue.isEmpty)
      _associatedValue = Option(evaluate(this))
    _associatedValue.get.asInstanceOf[U]
  }

  def associateValue[U](associatedValue: U): Unit =
    _associatedValue = Option(associatedValue)

  def namespaceMapping: NamespaceMapping = NamespaceMapping(namespaces)

  def stringValue        : String         = value.toString
  def nonBlankStringValue: Option[String] = stringValue.trimAllToOpt
}

/**
 * Represent a set of properties.
 *
 * A property name can be exact, e.g. foo.bar.gaga, or it can contain wildcards, like ".*.bar.gaga", "foo.*.gaga", or
 * "foo.bar.*", or "*.bar.*", etc.
 */
object PropertySet {

  import Private.*

  val StarToken = "*"

  private val SensitiveWords = Set("password", "credential", "api-key", "accesskey", "secretaccesskey", "private-key")

  def isSensitivePropertyName(propertyName: String): Boolean =
    SensitiveWords.exists(word => propertyName.toLowerCase.contains(word))

  def isSensitiveProperty(property: Property): Boolean =
    property.encrypted || isSensitivePropertyName(property.name)

  trait PropertyNodeT {
    def defaultProperty: Option[Property]
    def profileProperty(profile: String): Option[Property]
    def property: Option[Property] = defaultProperty
    def property(profileOpt: Option[String]): Option[Property] =
      profileOpt match {
        case Some(profile) => profileProperty(profile).orElse(defaultProperty)
        case None          => defaultProperty
      }
    def hasChildren: Boolean
    def get(segment: PropertySegment): Option[PropertyNodeT]
    def get(k: String): Option[PropertyNodeT] = get(PropertySegment.StringSegment(k))
    def iterable: Iterable[(PropertySegment, PropertyNodeT)] // xxx or iterator? iterate?; for propertiesMatching/propertiesStartsWith
  }

  sealed trait PropertySegment {
    def asString: String
  }

  object PropertySegment {

    case class StringSegment(name: String) extends PropertySegment {
      def asString: String = name
      override def toString: String = name
    }

    case class QNameSegment(qName: QName) extends PropertySegment {
      def asString: String = qName.qualifiedName
      override def toString: String = qName.qualifiedName
    }

    val StarSegment: PropertySegment = StringSegment(StarToken)

    def parseSegment(segment: String, namespaces: Map[String, String]): PropertySegment =
      segment.indexOf(':') match {
        case -1 =>
          StringSegment(segment)
        case colonIndex if colonIndex > 0 && colonIndex < segment.length - 1 && segment.indexOf(':', colonIndex + 1) == -1 =>
          val prefix    = segment.substring(0, colonIndex)
          val localName = segment.substring(colonIndex + 1)
          if (SaxonUtils.isValidNCName(prefix) && SaxonUtils.isValidNCName(localName)) {
            namespaces.get(prefix) match {
              case Some(uri) => QNameSegment(QName(localName, prefix, uri))
              case None      => StringSegment(segment)
            }
          } else {
            StringSegment(segment)
          }
        case _ =>
          StringSegment(segment)
      }

    def parseSegments(propertyName: String, namespaces: Map[String, String]): List[PropertySegment] =
      propertyName.splitTo[List](".").map(parseSegment(_, namespaces))
  }

  val StarSegment: PropertySegment = PropertySegment.StarSegment

  case class MutablePropertyNode(
    var defaultProperty  : Option[Property] = None,
    val profileProperties: mutable.Map[String, Property] = mutable.LinkedHashMap[String, Property](),
    children             : mutable.Map[PropertySegment, MutablePropertyNode] = mutable.LinkedHashMap[PropertySegment, MutablePropertyNode]()
  ) extends PropertyNodeT {
      def hasChildren: Boolean = children.nonEmpty
      def get(segment: PropertySegment): Option[PropertyNodeT] = children.get(segment)
      def iterable: Iterable[(PropertySegment, PropertyNodeT)] = children.view

      def profileProperty(profile: String): Option[Property] = profileProperties.get(profile)
    }

  private[properties] val SomeXsStringQname   = XMLConstants.XS_STRING_QNAME.some
  private[properties] val SomeXsIntegerQname  = XMLConstants.XS_INTEGER_QNAME.some
  private[properties] val SomeXsBooleanQname  = XMLConstants.XS_BOOLEAN_QNAME.some
  private[properties] val SomeXsNmtokensQname = XMLConstants.XS_NMTOKENS_QNAME.some
  private[properties] val SomeXsDateQname     = XMLConstants.XS_DATE_QNAME.some
  private[properties] val SomeXsDatetimeQname = XMLConstants.XS_DATETIME_QNAME.some
  private[properties] val SomeXsQnameQname    = XMLConstants.XS_QNAME_QNAME.some

  val empty: PropertySet = apply(Nil, "")

  case class PropertyParams(
    namespaces         : Map[String, String],
    name               : String,
    typeQName          : QName,
    stringValue        : String,
    profiles           : List[String]       = Nil, // default param because there are many calls in tests
    encrypted          : Boolean            = false,
    extensionAttributes: Map[QName, String] = Map.empty,
    fromBootProvider   : Boolean            = false
  )

  def forTests(globalProperties: Iterable[PropertyParams]): PropertySet =
    apply(
      globalProperties,
      eTag =
        if (globalProperties.isEmpty)
          ""
        else
          scala.util.hashing.MurmurHash3.seqHash(globalProperties.toSeq).toHexString
    ) // prefer to keep a non-default parameter and use a special method for tests

  def apply(globalProperties: Iterable[PropertyParams], eTag: api.ETag): PropertySet = {

    val allPropertiesBuffer = mutable.ListBuffer[Property]()
    var propertiesByName    = Map[String, Property]()
    val propertiesTree      = MutablePropertyNode()

    def setProperty(
      namespaces         : Map[String, String],
      name               : String,
      typeQName          : QName,
      value              : AnyRef,
      profiles           : List[String],
      encrypted          : Boolean,
      extensionAttributes: Map[QName, String],
      fromBootProvider   : Boolean
    ): Unit = {

      val property =
        Property(
          typ                 = typeQName,
          value               = value,
          namespaces          = if (namespaces eq null) Map.empty else namespaces,
          name                = name,
          profiles            = profiles,
          encrypted           = encrypted,
          extensionAttributes = if (extensionAttributes eq null) Map.empty else extensionAttributes,
          fromBootProvider    = fromBootProvider
        )

      allPropertiesBuffer += property

      // Store exact property name anyway
      if (profiles.isEmpty || ! propertiesByName.contains(name))
        propertiesByName += name -> property

      // Also store in tree (in all cases, not only when contains wildcard, so we get find all the properties
      // that start with some token)
      var currentNode = propertiesTree
      for (currentSegment <- PropertySegment.parseSegments(name, property.namespaces))
        currentNode = currentNode.children.getOrElseUpdate(currentSegment, MutablePropertyNode())

      // Store value
      if (profiles.isEmpty)
        currentNode.defaultProperty = property.some
      else
        for (profile <- profiles)
          currentNode.profileProperties += (profile -> property)
    }

    globalProperties.foreach { case PropertyParams(namespaces, name, typ, stringValue, profiles, encrypted, extensionAttributes, fromBootProvider) =>
      setProperty(namespaces, name, typ, getObjectFromStringValue(name, stringValue, typ, namespaces), profiles, encrypted, extensionAttributes, fromBootProvider)
    }

    val allProperties = allPropertiesBuffer.toList
    val allProfiles   = allProperties.flatMap(_.profiles).toSet

    new PropertySetImpl(allProperties, propertiesByName, propertiesTree, allProfiles, eTag)
  }

  def isSupportedType(typeQName: QName): Boolean =
    SupportedTypes.contains(typeQName)

  private object Private {

    val SupportedTypes =
      Map[QName, (String, Map[String, String]) => AnyRef](
        XS_STRING_QNAME             -> convertString,
        XS_INTEGER_QNAME            -> convertInteger,
        XS_BOOLEAN_QNAME            -> convertBoolean,
        XS_DECIMAL_QNAME            -> convertDecimal,
//        XS_DATE_QNAME               -> convertDate,
//        XS_DATETIME_QNAME           -> convertDate,
        XS_QNAME_QNAME              -> convertQName,
        XS_ANYURI_QNAME             -> convertURI,
        XS_NCNAME_QNAME             -> convertNCName,
        XS_NMTOKEN_QNAME            -> convertNMTOKEN,
        XS_NMTOKENS_QNAME           -> convertNMTOKENS,
//        XS_NONNEGATIVEINTEGER_QNAME -> convertNonNegativeInteger
      )

    def getObjectFromStringValue(propertyName: String, stringValue: String, typ: QName, namespaces: Map[String, String]): AnyRef =
      try {
        SupportedTypes.get(typ).map(_(stringValue, namespaces)).orNull
      } catch {
        case NonFatal(e) =>
          throw new OXFException(
            s"Error converting value for property `$propertyName` " +
            s"of type `${typ.qualifiedName}` (${e.toString})"
          )
      }

    def convertString (value: String, namespaces: Map[String, String]) = value
    def convertInteger(value: String, namespaces: Map[String, String]) = jl.Integer.valueOf(value)
    def convertBoolean(value: String, namespaces: Map[String, String]) = jl.Boolean.valueOf(value)
    def convertDecimal(value: String, namespaces: Map[String, String]) = jl.Double.valueOf(value)
//    def convertDate   (value: String, namespaces: Map[String, String]) = new ju.Date(DateUtilsUsingSaxon.parseISODateOrDateTime(value))

    def convertQName(value: String, namespaces: Map[String, String]): QName =
      Extensions.resolveQName(namespaces.get, value, unprefixedIsNoNamespace = true) getOrElse
        (throw new ValidationException("QName value not found ", null))

    def convertURI(value: String, namespaces: Map[String, String]): URI =
      try {
        URI.create(value)
      } catch {
        case e: IllegalArgumentException =>
          throw new ValidationException(e, null)
      }

    def convertNCName(value: String, namespaces: Map[String, String]): String = {
      if (! SaxonUtils.isValidNCName(value))
        throw new ValidationException("Not an NCName: " + value, null)
      value
    }

    def convertNMTOKEN(value: String, namespaces: Map[String, String]): String = {
      if (! SaxonUtils.isValidNmtoken(value))
        throw new ValidationException("Not an NMTOKEN: " + value, null)
      value
    }

    def convertNMTOKENS(value: String, namespaces: Map[String, String]): ju.Set[String] = {
      val tokens = value.splitTo[Set]()
      for (token <- tokens)
        if (! SaxonUtils.isValidNmtoken(token))
          throw new ValidationException(s"Not an NMTOKENS: $value" , null)
      tokens.asJava
    }
  }
}

class PropertySetImpl private[properties] (
  val allProperties                           : Iterable[Property],
  protected[orbeon] val propertiesByName      : collection.Map[String, Property],
  protected[orbeon] val propertiesTree        : PropertyNodeT,  // this contains mutable nodes, but they don't mutate after construction
  val allProfiles                             : Set[String],
                    val eTag                  : api.ETag
) extends PropertySet {
  protected[orbeon] val encryptedPropertyNames: Set[String] =
    allProperties.iterator.filter(_.encrypted).map(_.name).toSet
}

trait PropertySet extends PropertySetFunctions {
  val eTag         : api.ETag
  def allProperties: Iterable[Property]
  def allProfiles  : Set[String]

  def isSameSource(other: PropertySet): Boolean =
    this eq other
}

trait PropertySetFunctions extends PropertySetGetters {

  def allProperties: Iterable[Property]
  def allProfiles  : Set[String]
  protected[orbeon] def propertiesByName      : collection.Map[String, Property]
  protected[orbeon] def propertiesTree        : PropertyNodeT
  protected[orbeon] def encryptedPropertyNames: Set[String]

  def isSensitiveProperty(propertyName: String, profileOpt: Option[String] = None): Boolean =
    PropertySet.isSensitivePropertyName(propertyName) || (
      encryptedPropertyNames.nonEmpty && (
        encryptedPropertyNames.contains(propertyName) ||
        getPropertyOpt(propertyName, profileOpt).exists(_.encrypted)
      )
    )

  def keySet: collection.Set[String] = propertiesByName.keySet
  def size: Int = propertiesByName.size
  def isEmpty: Boolean = size == 0

  // For form compilation
  def propertyParams: Iterable[PropertyParams] =
    propertyParams(_ => true)

  def propertyParams(predicate: String => Boolean): Iterable[PropertyParams] =
    allProperties.collect { case prop if ! PropertySet.isSensitiveProperty(prop) && predicate(prop.name) =>

      // Custom serialization to String, not ideal
      val stringValue = {
        prop.value match {
          case v: ju.Set[_] => v.asScala map (_.toString) mkString " "
          case v            => v.toString
        }
      }

      PropertyParams(prop.namespaces, prop.name, prop.typ, stringValue, prop.profiles, prop.encrypted, prop.extensionAttributes, prop.fromBootProvider)
    }

  def allPropertiesAsJson: String = {

    val jsonProperties =
      for {
        (name, prop) <- propertiesByName.toList.sortBy(_._1)
        propType     = prop.typ.toString
        propValue    = if (isSensitiveProperty(name)) Headers.PasswordPlaceholder else prop.stringValue
      } yield
          s"""|  "$name": {
              |    "type": "${propType.escapeJavaScript}",
              |    "value": "${propValue.escapeJavaScript}"
              |  }""".stripMargin

    jsonProperties mkString ("{\n", ",\n", "\n}")
  }

  // Return an unmodifiable `Map[String, Boolean]` of all exact Boolean properties
  def getBooleanProperties: ju.Map[String, jl.Boolean] = {
    val tuples =
      for {
        key          <- propertiesByName.keys
        value        <- getObjectOpt(key)
        booleanValue <- value.cast[java.lang.Boolean]
      } yield
        key -> booleanValue

    tuples.toMap.asJava
  }

  // Return all the properties starting with the given name
  def propertiesStartsWith(
    incomingPropertyName : String,
    matchWildcards       : Boolean = true,
    namespaces           : Map[String, String] = Map.empty
  ): List[String] = {

    if (incomingPropertyName.contains(StarToken))
      println(s"propertiesStartsWith: incomingPropertyName=$incomingPropertyName, matchWildcards=$matchWildcards")

    val result = mutable.Buffer[String]()

    def processNode(propertyNode: PropertyNodeT, foundTokens: List[PropertySegment], incomingTokens: List[PropertySegment]): Unit =
      (incomingTokens.headOption, propertyNode.hasChildren) match {
        case (None, false) =>
          result += foundTokens.reverse.map(_.asString).mkString(".")
        case (None, true) | (Some(StarSegment), _) =>
          for ((key, value) <- propertyNode.iterable)
            processNode(value, key :: foundTokens, incomingTokens.drop(1))
        case (Some(currentToken), _) =>
          def findChild(t: PropertySegment): List[(PropertySegment, PropertyNodeT)] =
            propertyNode.get(t).map(t -> _).toList
          for ((key, value) <- findChild(currentToken) ::: (matchWildcards flatList findChild(StarSegment)))
            processNode(value, key :: foundTokens, incomingTokens.drop(1))
      }
    processNode(propertiesTree, Nil, PropertySegment.parseSegments(incomingPropertyName, namespaces))

    result.toList
  }

  def propertiesMatching(incomingPropertyName: String): List[Property] =
    propertiesMatching(incomingPropertyName, None, Map.empty)

  def propertiesMatching(incomingPropertyName: String, profileOpt: Option[String]): List[Property] =
    propertiesMatching(incomingPropertyName, profileOpt, Map.empty)

  def propertiesMatching(
    incomingPropertyName : String,
    profileOpt           : Option[String],
    namespaces           : Map[String, String]
  ): List[Property] = {

    val allIncomingTokens = PropertySegment.parseSegments(incomingPropertyName, namespaces)

    def processNode(
      incomingTokens: List[PropertySegment],
      currentNode   : PropertyNodeT,
    ): LazyList[(Property, Boolean)] =
      (incomingTokens.headOption, currentNode.property(profileOpt), currentNode.hasChildren) match {
        case (None, Some(property), _) =>
          // Found

          val incomingAlwaysMatches =
            PropertySegment.parseSegments(property.name, property.namespaces).zip(allIncomingTokens)
              .forall { case (t1, incoming) =>
                t1 == incoming || t1 == StarSegment
              }

          LazyList(property -> incomingAlwaysMatches)
        case (Some(_), _, false) =>
          // Not found because requested property is longer
          LazyList.empty
        case (None, _, true) =>
          // Not found because requested property is shorter
          LazyList.empty
        case (Some(StarSegment), _, _) =>
          // Return all branches, but first the ones that are not wildcard if any, so that the resulting list is sorted
          (currentNode.iterable.filter(_._1 != StarSegment) ++ currentNode.iterable.filter(_._1 == StarSegment))
            .map(_._2)
            .flatMap(newNode => processNode(incomingTokens.drop(1), newNode))
            .to(LazyList)
        case (Some(currentToken), _, _) =>
          // Return an exact branch if any and a wildcard branch if any
          (currentNode.get(currentToken) #:: currentNode.get(StarSegment) #:: LazyList.empty)
            .flatten
            .flatMap(newNode => processNode(incomingTokens.drop(1), newNode))
        case (None, None, false) =>
          // Can this happen?
          LazyList.empty
      }

    val allMatchingProperties =
      processNode(allIncomingTokens, propertiesTree)

    // Take the shortest prefix ending with a property that swallows the input
    (allMatchingProperties.takeWhile(! _._2) ++ allMatchingProperties.dropWhile(! _._2).take(1))
      .map(_._1)
      .toList
  }

  protected def getPropertyOptThrowIfTypeMismatch(
    name       : String,
    typeToCheck: Option[QName],
    profileOpt : Option[String]
  ): Option[Property] =
    getPropertyOptThrowIfTypeMismatch(name, typeToCheck, profileOpt, Map.empty)

  protected def getPropertyOptThrowIfTypeMismatch(
    name       : String,
    typeToCheck: Option[QName],
    profileOpt : Option[String],
    namespaces : Map[String, String]
  ): Option[Property] = {

    def wildcardSearch(
      propertyNodeOpt : Option[PropertyNodeT],
      tokens          : List[PropertySegment]
    ): Option[Property] =
      propertyNodeOpt match {
        case None               => None
        case Some(propertyNode) =>
          tokens match {
            case Nil =>
              propertyNode.property(profileOpt)
            case head :: tail if propertyNode.hasChildren =>
              if (head == StarSegment)
                wildcardSearch(propertyNode.get(StarSegment), tail)
              else
                wildcardSearch(propertyNode.get(head), tail) orElse wildcardSearch(propertyNode.get(StarSegment), tail)
            case _ =>
              None
          }
      }

    def getWildcard: Option[Property] =
      wildcardSearch(Some(propertiesTree), PropertySegment.parseSegments(name, namespaces))

    def checkType(p: Property): Property =
      typeToCheck match {
        case Some(t) if t != p.typ =>
            throw new OXFException(
              s"Invalid attribute type requested for property `$name`: expected `${t.qualifiedName}`, found `${p.typ.qualifiedName}`"
            )
        case _ =>
          p
      }

    getWildcard map checkType
  }
}

trait PropertySetGetters {

  protected def getPropertyOptThrowIfTypeMismatch(
    name       : String,
    typeToCheck: Option[QName],
    profileOpt : Option[String],
    namespaces : Map[String, String]
  ): Option[Property]

  def getPropertyOpt(
    name       : String,
    profileOpt : Option[String] = None,
    namespaces : Map[String, String] = Map.empty
  ): Option[Property] =
    getPropertyOptThrowIfTypeMismatch(name, None, profileOpt, namespaces)

  def getPropertyOrThrow(
    name       : String,
    profileOpt : Option[String] = None,
    namespaces : Map[String, String] = Map.empty
  ): Property =
    getPropertyOpt(name, profileOpt, namespaces).getOrElse(throw new OXFException(s"property `$name` not found"))

  def getStringOrURIAsStringOpt(name: String, allowEmpty: Boolean = false, profileOpt: Option[String] = None): Option[String] =
    getObjectOpt(name, profileOpt).flatMap {
      case p: String if allowEmpty => Some(p.trimAllToEmpty)
      case p: String               => p.trimAllToOpt
      case p: URI    if allowEmpty => Some(p.toString.trimAllToEmpty)
      case p: URI                  => p.toString.trimAllToOpt
      case _                       => throw new OXFException(s"Invalid attribute type requested for property `$name`: expected `${XMLConstants.XS_STRING_QNAME.qualifiedName}` or `${XMLConstants.XS_ANYURI_QNAME.qualifiedName}`")
    }

  // Should be `getNonBlankString`
  def getString             (name: String, default: String,                              profileOpt: Option[String] = None): String  = getNonBlankString(name, profileOpt).getOrElse(default)
  def getStringOrURIAsString(name: String, default: String, allowEmpty: Boolean = false, profileOpt: Option[String] = None): String  = getStringOrURIAsStringOpt(name, allowEmpty, profileOpt).getOrElse(default)
  def getInteger            (name: String, default: Int,                                 profileOpt: Option[String] = None): Int     = getIntOpt(name, profileOpt).map(_.intValue).getOrElse(default)
  def getBoolean            (name: String, default: Boolean,                             profileOpt: Option[String] = None): Boolean = getBooleanOpt(name, profileOpt).getOrElse(default)
  def getQName              (name: String, default: QName,                               profileOpt: Option[String] = None): QName   = getQNameOpt(name, profileOpt).getOrElse(default)
  def getObject             (name: String, default: Any,                                 profileOpt: Option[String] = None): Any     = getObjectOpt(name, profileOpt).getOrElse(default)

  // Should be `getNonBlankStringOpt`
  def getNonBlankString(
    name       : String,
    profileOpt : Option[String] = None,
    namespaces : Map[String, String] = Map.empty
  ): Option[String] =
    getPropertyValueOpt(name, SomeXsStringQname, profileOpt, namespaces).flatMap(_.asInstanceOf[String].trimAllToOpt)

  def getIntOpt        (name: String, profileOpt: Option[String] = None): Option[Int]            = getPropertyValueOpt(name, SomeXsIntegerQname, profileOpt).map(_.asInstanceOf[jl.Integer].intValue)
  def getBooleanOpt    (name: String, profileOpt: Option[String] = None): Option[Boolean]        = getPropertyValueOpt(name, SomeXsBooleanQname, profileOpt).map(_.asInstanceOf[jl.Boolean].booleanValue)
  def getNmtokensOpt   (name: String, profileOpt: Option[String] = None): Option[ju.Set[String]] = getPropertyValueOpt(name, SomeXsNmtokensQname, profileOpt).map(_.asInstanceOf[ju.Set[String]])
  def getDateOpt       (name: String, profileOpt: Option[String] = None): Option[ju.Date]        = getPropertyValueOpt(name, SomeXsDateQname, profileOpt).map(_.asInstanceOf[ju.Date])
  def getDateTimeOpt   (name: String, profileOpt: Option[String] = None): Option[ju.Date]        = getPropertyValueOpt(name, SomeXsDatetimeQname, profileOpt).map(_.asInstanceOf[ju.Date])
  def getQNameOpt      (name: String, profileOpt: Option[String] = None): Option[QName]          = getPropertyValueOpt(name, SomeXsQnameQname, profileOpt).map(_.asInstanceOf[QName])
  def getObjectOpt     (name: String, profileOpt: Option[String] = None): Option[AnyRef]         = getPropertyValueOpt(name, None, profileOpt)

  def getPattern(propertyName: String, default: String, profileOpt: Option[String] = None): Pattern =
    getPatternOpt(propertyName, profileOpt)
    .getOrElse(Pattern.compile(default))

  def getPatternOpt(propertyName: String, profileOpt: Option[String] = None): Option[Pattern] =
    getPropertyOpt(propertyName, profileOpt)
    .flatMap(_.associatedValue(_.nonBlankStringValue.map(Pattern.compile)))

  private def getPropertyValueOpt(
    name        : String,
    typeToCheck : Option[QName],
    profileOpt  : Option[String],
    namespaces  : Map[String, String] = Map.empty
  ): Option[AnyRef] =
    getPropertyOptThrowIfTypeMismatch(name, typeToCheck, profileOpt, namespaces).map(_.value)

  // 2024-03-18: 14 legacy Java callers
  def getString(name: String): String =
    getPropertyValueOrNull(name, SomeXsStringQname).asInstanceOf[String].trimAllToNull

  // 2024-03-18: 1 legacy Java caller
  def getInteger(name: String): jl.Integer =
    getPropertyValueOrNull(name, SomeXsIntegerQname).asInstanceOf[jl.Integer]

  // 2024-03-18: 1 legacy Java caller
  def getBoolean(name: String): jl.Boolean =
    getPropertyValueOrNull(name, SomeXsBooleanQname).asInstanceOf[jl.Boolean]

  private def getPropertyValueOrNull(name: String, typeToCheck: Option[QName]): AnyRef =
    getPropertyValueOpt(name, typeToCheck, profileOpt = None).orNull
}