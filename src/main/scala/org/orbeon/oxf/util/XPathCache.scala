/**
 * Copyright (C) 2010 Orbeon, Inc.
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

import scala.jdk.CollectionConverters.*
import java.util as ju
import java.util.{List as JList, Map as JMap, Objects}

import org.apache.commons.pool.{BasePoolableObjectFactory, ObjectPool}
import org.orbeon.datatypes.LocationData
import org.orbeon.oxf.cache.CacheKey
import org.orbeon.oxf.cache.ObjectCache
import org.orbeon.oxf.util.StaticXPath.makeStringExpression
import org.orbeon.xml.NamespaceMapping
import org.orbeon.oxf.xml.WhitelistedFunctionLibrary
import org.orbeon.saxon.Configuration
import org.orbeon.saxon.functions.FunctionLibrary
import org.orbeon.saxon.functions.FunctionLibraryList
import org.orbeon.saxon.om.{Item, ValueRepresentation}
import org.orbeon.saxon.sxpath.*
import org.orbeon.saxon.trans.XPathException
import org.orbeon.saxon.value.SequenceExtent

import scala.util.control.NonFatal


/**
 * XPath expressions cache.
 */
object XPathCache extends XPathCacheTrait {

  import XPath.*

  private val XPathCacheName = "core.cache.xpath"
  private val XPathCacheDefaultSize = 20000

  def getCacheForDiagnostics: org.orbeon.oxf.cache.Cache =
    ObjectCache.instance(XPathCacheName, XPathCacheDefaultSize)

  private val Logger = LoggerFactory.createLogger(getClass)

  def isDynamicXPathError(t: Throwable): Boolean = t match {
    case e: XPathException if ! e.isStaticError => true
    case _ => false
  }

  // Evaluate an XPath expression on the document and return a `List` of native Java objects, but `NodeInfo` wrappers
  // are preserved.
  //
  // The result can contain the following types:
  //
  // - NodeInfo       // for nodes
  // - ObjectValue    // for array, map
  // - String
  // - Boolean
  // - BigDecimal
  // - Long
  // - Double
  // - Float
  // - Date
  // - byte[]
  // - Item           // can this happen?
  // 2 external usages
  def evaluate(
    contextItems       : JList[Item],
    contextPosition    : Int,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableToValueMap : JMap[String, ValueRepresentation],
    functionLibrary    : FunctionLibrary,
    functionContext    : FunctionContext,
    baseURI            : String,
    locationData       : LocationData,
    reporter           : Reporter
  ): JList[Any] = {

    val xpathExpression =
      getXPathExpression(
        XPath.GlobalConfiguration,
        contextItems,
        contextPosition,
        xpathString,
        namespaceMapping,
        variableToValueMap,
        functionLibrary,
        baseURI,
        isAVT = false,
        locationData
      )

    withEvaluation(xpathString, xpathExpression, locationData, reporter) {
      xpathExpression.evaluateKeepNodeInfo(functionContext)
    }
  }

  // Evaluate an XPath expression on the document and keep Item objects in the result
  // 2 external usages
  def evaluateKeepItemsJava(
    contextItems       : JList[Item],
    contextPosition    : Int,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableToValueMap : JMap[String, ValueRepresentation],
    functionLibrary    : FunctionLibrary,
    functionContext    : FunctionContext,
    baseURI            : String,
    locationData       : LocationData,
    reporter           : Reporter
  ): JList[Item] = {

    val xpathExpression =
      getXPathExpression(
        XPath.GlobalConfiguration,
        contextItems,
        contextPosition,
        xpathString,
        namespaceMapping,
        variableToValueMap,
        functionLibrary,
        baseURI,
        isAVT = false,
        locationData
      )

    withEvaluation(xpathString, xpathExpression, locationData, reporter) {
      xpathExpression.evaluateKeepItemsJava(functionContext)
    }
  }

  def evaluateKeepItems(
    contextItems       : JList[Item],
    contextPosition    : Int,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableToValueMap : JMap[String, ValueRepresentation],
    functionLibrary    : FunctionLibrary,
    functionContext    : FunctionContext,
    baseURI            : String,
    locationData       : LocationData,
    reporter           : Reporter
  ): List[Item] = {

    val xpathExpression =
      getXPathExpression(
        XPath.GlobalConfiguration,
        contextItems,
        contextPosition,
        xpathString,
        namespaceMapping,
        variableToValueMap,
        functionLibrary,
        baseURI,
        isAVT = false,
        locationData
      )

    withEvaluation(xpathString, xpathExpression, locationData, reporter) {
      xpathExpression.evaluateKeepItems(functionContext)
    }
  }

  // Evaluate an XPath expression on the document and keep Item objects in the result
  // 1 external usage
  def evaluateSingleKeepItems(
    contextItems       : JList[Item],
    contextPosition    : Int,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableToValueMap : JMap[String, ValueRepresentation],
    functionLibrary    : FunctionLibrary,
    functionContext    : FunctionContext,
    baseURI            : String,
    locationData       : LocationData,
    reporter           : Reporter
  ): Item = {

    val xpathExpression =
      getXPathExpression(
        XPath.GlobalConfiguration,
        contextItems,
        contextPosition,
        xpathString,
        namespaceMapping,
        variableToValueMap,
        functionLibrary,
        baseURI,
        isAVT = false,
        locationData
      )

    withEvaluation(xpathString, xpathExpression, locationData, reporter) {
      xpathExpression.evaluateSingleKeepItemOrNull(functionContext)
    }
  }

  // Evaluate the expression as a variable value usable by Saxon in further XPath expressions
  // 1 external usage by `Variable`
  def evaluateAsExtent(
    contextItems       : JList[Item],
    contextPosition    : Int,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableToValueMap : JMap[String, ValueRepresentation],
    functionLibrary    : FunctionLibrary,
    functionContext    : FunctionContext,
    baseURI            : String,
    locationData       : LocationData,
    reporter           : Reporter
  ): SequenceExtent = {

    val xpathExpression =
      getXPathExpression(
        XPath.GlobalConfiguration,
        contextItems,
        contextPosition,
        xpathString,
        namespaceMapping,
        variableToValueMap,
        functionLibrary,
        baseURI,
        isAVT = false,
        locationData
      )

    withEvaluation(xpathString, xpathExpression, locationData, reporter) {
      xpathExpression.evaluateAsExtent(functionContext)
    }
  }

  // Evaluate an XPath expression on the document
  // 2 external usages
  def evaluateSingleWithContext(
    xpathContext : XPathContext,
    contextItem  : Item,
    xpathString  : String,
    reporter     : Reporter
  ): Any =
    evaluateSingle(
      Seq(contextItem).asJava,
      1,
      xpathString,
      xpathContext.namespaceMapping,
      xpathContext.variableToValueMap,
      xpathContext.functionLibrary,
      xpathContext.functionContext,
      xpathContext.baseURI,
      xpathContext.locationData,
      reporter
    )

  // Evaluate an XPath expression on the document
  // 2 external usages
  def evaluateSingle(
    contextItem        : Item,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableToValueMap : JMap[String, ValueRepresentation],
    functionLibrary    : FunctionLibrary,
    functionContext    : FunctionContext,
    baseURI            : String,
    locationData       : LocationData,
    reporter           : Reporter
  ): Any =
    evaluateSingle(
      Seq(contextItem).asJava,
      1,
      xpathString,
      namespaceMapping,
      variableToValueMap,
      functionLibrary,
      functionContext,
      baseURI,
      locationData,
      reporter
    )

  // Evaluate an XPath expression on the document
  // 2 external usages
  def evaluateSingle(
    contextItems       : JList[Item],
    contextPosition    : Int,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableToValueMap : JMap[String, ValueRepresentation],
    functionLibrary    : FunctionLibrary,
    functionContext    : FunctionContext,
    baseURI            : String,
    locationData       : LocationData,
    reporter           : Reporter
  ): Any = {

    val xpathExpression =
      getXPathExpression(
        XPath.GlobalConfiguration,
        contextItems,
        contextPosition,
        xpathString,
        namespaceMapping,
        variableToValueMap,
        functionLibrary,
        baseURI,
        isAVT = false,
        locationData
      )

    withEvaluation(xpathString, xpathExpression, locationData, reporter) {
      xpathExpression.evaluateSingleKeepNodeInfoOrNull(functionContext)
    }
  }

  // Evaluate an XPath expression on the document as an attribute value template, and return its string value
  // 1 external usage
  def evaluateAsAvt(xpathContext: XPathContext, contextItem: Item, xpathString: String, reporter: Reporter): String =
    evaluateAsAvt(
      Seq(contextItem).asJava,
      1,
      xpathString,
      xpathContext.namespaceMapping,
      xpathContext.variableToValueMap,
      xpathContext.functionLibrary,
      xpathContext.functionContext,
      xpathContext.baseURI,
      xpathContext.locationData,
      reporter
    )

  // Evaluate an XPath expression on the document as an attribute value template, and return its string value
  // 1 external usage
  def evaluateAsAvt(
    contextItem         : Item,
    xpathString         : String,
    namespaceMapping    : NamespaceMapping,
    variableToValueMap  : JMap[String, ValueRepresentation],
    functionLibrary     : FunctionLibrary,
    functionContext     : FunctionContext,
    baseURI             : String,
    locationData        : LocationData,
    reporter: Reporter
  ): String =
    evaluateAsAvt(
      Seq(contextItem).asJava,
      1,
      xpathString,
      namespaceMapping,
      variableToValueMap,
      functionLibrary,
      functionContext,
      baseURI,
      locationData,
      reporter
    )

  // Evaluate an XPath expression on the document as an attribute value template, and return its string value
  // 3 external usages
  def evaluateAsAvt(
    contextItems       : JList[Item],
    contextPosition    : Int,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableToValueMap : JMap[String, ValueRepresentation],
    functionLibrary    : FunctionLibrary,
    functionContext    : FunctionContext,
    baseURI            : String,
    locationData       : LocationData,
    reporter           : Reporter
  ) : String = {

    val xpathExpression =
      getXPathExpression(
        XPath.GlobalConfiguration,
        contextItems,
        contextPosition,
        xpathString,
        namespaceMapping,
        variableToValueMap,
        functionLibrary,
        baseURI,
        isAVT = true,
        locationData
      )

    withEvaluation(xpathString, xpathExpression, locationData, reporter) {
      Option(xpathExpression.evaluateSingleKeepNodeInfoOrNull(functionContext)) map (_.toString) orNull // FIXME: can ever return null?
    }
  }

  // Evaluate an XPath expression and return its string value
  // 3 external usages
  def evaluateAsString(
    contextItem        : Item,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableToValueMap : JMap[String, ValueRepresentation],
    functionLibrary    : FunctionLibrary,
    functionContext    : FunctionContext,
    baseURI            : String,
    locationData       : LocationData,
    reporter           : Reporter
  ): String =
    evaluateAsString(
      Seq(contextItem).asJava,
      1,
      xpathString,
      namespaceMapping,
      variableToValueMap,
      functionLibrary,
      functionContext,
      baseURI,
      locationData,
      reporter
    )

  // Evaluate an XPath expression and return its string value
  // 6 external usages
  def evaluateAsString(
    contextItems       : JList[Item],
    contextPosition    : Int,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableToValueMap : JMap[String, ValueRepresentation],
    functionLibrary    : FunctionLibrary,
    functionContext    : FunctionContext,
    baseURI            : String,
    locationData       : LocationData,
    reporter           : Reporter
  ): String =
    evaluateAsStringOpt(
      contextItems,
      contextPosition,
      xpathString,
      namespaceMapping,
      variableToValueMap,
      functionLibrary,
      functionContext,
      baseURI,
      locationData,
      reporter
    ).orNull

  def evaluateAsStringOpt(
    contextItems       : JList[Item],
    contextPosition    : Int,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableToValueMap : JMap[String, ValueRepresentation],
    functionLibrary    : FunctionLibrary,
    functionContext    : FunctionContext,
    baseURI            : String,
    locationData       : LocationData,
    reporter           : Reporter
  ): Option[String] = {

    val xpathExpression =
      getXPathExpression(
        XPath.GlobalConfiguration,
        contextItems,
        contextPosition,
        makeStringExpression(xpathString),
        namespaceMapping,
        variableToValueMap,
        functionLibrary,
        baseURI,
        isAVT = false,
        locationData
      )

    withEvaluation(xpathString, xpathExpression, locationData, reporter) {
      Option(xpathExpression.evaluateSingleKeepNodeInfoOrNull(functionContext)) map (_.toString)
    }
  }

  // No call from XForms
  def getXPathExpression(
    configuration : Configuration,
    contextItem   : Item,
    xpathString   : String,
    locationData  : LocationData
  ): PooledXPathExpression =
    getXPathExpression(configuration, contextItem, xpathString, null, null, null, null, locationData)

  // No call from XForms
  def getXPathExpression(
    configuration    : Configuration,
    contextItem      : Item,
    xpathString      : String,
    namespaceMapping : NamespaceMapping,
    locationData     : LocationData
  ): PooledXPathExpression =
    getXPathExpression(configuration, contextItem, xpathString, namespaceMapping, null, null, null, locationData)

  // No call from XForms
  def getXPathExpression(
    configuration      : Configuration,
    contextItem        : Item,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableToValueMap : JMap[String, ValueRepresentation],
    functionLibrary    : FunctionLibrary,
    baseURI            : String,
    locationData       : LocationData
  ): PooledXPathExpression =
    getXPathExpression(
      configuration,
      Seq(contextItem).asJava,
      1,
      xpathString,
      namespaceMapping,
      variableToValueMap,
      functionLibrary,
      baseURI,
      isAVT = false,
      locationData
    )

  private final class XPathCacheKey(
    val xpathString          : String,
    val hasFunctionLibrary   : Boolean,
    val functionLibraryHash  : Int,
    val namespaceMappingHash : String,
    val variableNames        : ju.Set[String],
    val isAVT                : Boolean
  ) extends CacheKey {

    private var cachedHash   : Int     = 0
    private var hashComputed : Boolean = false

    override def hashCode(): Int = {
      if (! hashComputed) {
        var h = Objects.hashCode(xpathString)
        h = 31 * h + (if (hasFunctionLibrary) 1231 else 1237)
        if (hasFunctionLibrary)
          h = 31 * h + functionLibraryHash
        h = 31 * h + Objects.hashCode(namespaceMappingHash)
        h = 31 * h + variableNames.hashCode
        h = 31 * h + (if (isAVT) 1231 else 1237)
        cachedHash = h
        hashComputed = true
      }
      cachedHash
    }

    override def equals(other: Any): Boolean = other match {
      case that: XPathCacheKey =>
        (this eq that) || (
          this.isAVT == that.isAVT &&
          this.hasFunctionLibrary == that.hasFunctionLibrary &&
          (! this.hasFunctionLibrary || this.functionLibraryHash == that.functionLibraryHash) &&
          Objects.equals(this.xpathString, that.xpathString) &&
          Objects.equals(this.namespaceMappingHash, that.namespaceMappingHash) &&
          this.variableNames.equals(that.variableNames)
        )
      case _ => false
    }

    // Copy variable names so the cache never retains a reference to `variableToValueMap`
    // (whose `keySet` holds a pointer to the map and its values, e.g. an XFormsContainingDocument).
    def detachedCopy(): XPathCacheKey =
      if (variableNames.isEmpty) {
        this
      } else {
        val detached = new XPathCacheKey(
          xpathString          = xpathString,
          hasFunctionLibrary   = hasFunctionLibrary,
          functionLibraryHash  = functionLibraryHash,
          namespaceMappingHash = namespaceMappingHash,
          variableNames        = new ju.HashSet[String](variableNames),
          isAVT                = isAVT
        )
        detached.cachedHash   = this.cachedHash
        detached.hashComputed = this.hashComputed
        detached
      }

    override def toString: String =
      s"XPathCacheKey[xpath=$xpathString, isAVT=$isAVT, vars=${variableNames.size}]"
  }

  private def getXPathExpression(
    configuration      : Configuration,
    contextItems       : JList[Item],
    contextPosition    : Int,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableToValueMap : JMap[String, ValueRepresentation],
    functionLibrary    : FunctionLibrary,
    baseURI            : String,
    isAVT              : Boolean,
    locationData       : LocationData
  ): PooledXPathExpression = {
    try {
      // Find pool from cache
      val validity = 0L
      val cache = ObjectCache.instance(XPathCacheName, XPathCacheDefaultSize)

      // NOTE: Mike Kay confirms on 2007-07-04 that compilation depends on the namespace context, so we need
      // to use it as part of the cache key. Hash is mandatory in NamespaceMapping.
      val hasFunctionLibrary   = functionLibrary ne null
      val functionLibraryHash  = if (hasFunctionLibrary) functionLibrary.hashCode else 0
      val namespaceMappingHash = if (namespaceMapping ne null) namespaceMapping.hash else null
      val variableNames =
        if ((variableToValueMap ne null) && ! variableToValueMap.isEmpty)
          variableToValueMap.keySet
        else
          ju.Collections.emptySet[String]()

      // TODO: Add baseURI to cache key (currently, baseURI is pretty much unused)
      val pooledXPathExpression = {
        val lookupKey = new XPathCacheKey(
          xpathString          = xpathString,
          hasFunctionLibrary   = hasFunctionLibrary,
          functionLibraryHash  = functionLibraryHash,
          namespaceMappingHash = namespaceMappingHash,
          variableNames        = variableNames,
          isAVT                = isAVT
        )
        var pool = cache.findValid(lookupKey, validity).asInstanceOf[ObjectPool[PooledXPathExpression]]
        if (pool eq null) {
          // Only copy variable names on cache miss; detachedCopy() ensures the cache key doesn't retain `variableToValueMap`.
          val variableNamesList = if (variableNames.isEmpty) Nil else variableNames.asScala.toList
          pool = createXPathPool(configuration, xpathString, namespaceMapping, variableNamesList, functionLibrary, baseURI, isAVT, locationData)
          cache.add(lookupKey.detachedCopy(), validity, pool)
        }
        // Get object from pool
        pool.borrowObject
      }

      // Set context items and position
      pooledXPathExpression.setContextItems(contextItems, contextPosition)

      // Set variables
      pooledXPathExpression.setVariables(variableToValueMap)

      pooledXPathExpression
    } catch {
      case NonFatal(t) => throw handleXPathException(t, xpathString, "preparing XPath expression", locationData)
    }
  }

  private def createXPathPool(
    xpathConfiguration : Configuration,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableNames      : List[String],
    functionLibrary    : FunctionLibrary,
    baseURI            : String,
    isAVT              : Boolean,
    locationData       : LocationData
  ): ObjectPool[PooledXPathExpression] = {

    require(xpathConfiguration ne null)

    // TODO: pool should have at least one hard reference
    val factory =
      new XPathCachePoolableObjectFactory(
        xpathConfiguration,
        xpathString,
        namespaceMapping,
        variableNames,
        functionLibrary,
        baseURI,
        isAVT,
        locationData
      )
    val pool = new SoftReferenceObjectPool(factory)
    factory.pool = pool
    pool
  }

  def createPoolableXPathExpression(
    independentContext : IndependentContext,
    xpathString        : String,
    isAVT              : Boolean,
    pool               : ObjectPool[PooledXPathExpression],
    variables          : List[(String, XPathVariable)]
  ): PooledXPathExpression =
    new PooledXPathExpression(
      compileExpressionWithStaticContext(independentContext, xpathString, isAVT),
      pool,
      variables
    )

  private class XPathCachePoolableObjectFactory(
    xpathConfiguration : Configuration,
    xpathString        : String,
    namespaceMapping   : NamespaceMapping,
    variableNames      : List[String],
    functionLibrary    : FunctionLibrary,
    baseURI            : String,
    isAVT              : Boolean,
    locationData       : LocationData
  ) extends BasePoolableObjectFactory[PooledXPathExpression] {

    // NOTE: storing the FunctionLibrary in cache is ok if it doesn't hold dynamic references (case of global XFormsFunctionLibrary)

    var pool: ObjectPool[PooledXPathExpression] = _

    // Create and compile an XPath expression object
    def makeObject: PooledXPathExpression = {
      if (Logger.isDebugEnabled)
        Logger.debug("makeObject(" + xpathString + ")")

      // Create context
      val independentContext = new IndependentContext(xpathConfiguration)
      independentContext.getConfiguration.setURIResolver(XPath.URIResolver)

      // Set the base URI if specified
      if (baseURI ne null)
        independentContext.setBaseURI(baseURI)

      // Declare namespaces
      if (namespaceMapping ne null)
        for ((prefix, uri) <- namespaceMapping.mapping)
          independentContext.declareNamespace(prefix, uri)

      // Declare variables (we don't use the values here, just the names)
      val variables =
        if (variableNames ne null)
          for {
            name <- variableNames
            variable = independentContext.declareVariable("", name)
          } yield
            name -> variable
        else
          Nil

      // Add function library
      if (functionLibrary ne null) {
        val flList = independentContext.getFunctionLibrary.asInstanceOf[FunctionLibraryList]
        functionLibrary match {
          case WhitelistedFunctionLibrary(delegate, allowedFunctions) =>
            if (delegate ne null)
              flList.libraryList.asInstanceOf[JList[FunctionLibrary]].add(0, delegate)
            independentContext.setFunctionLibrary(WhitelistedFunctionLibrary(flList, allowedFunctions))
          case _ =>
            flList.libraryList.asInstanceOf[JList[FunctionLibrary]].add(0, functionLibrary)
        }
      }

      createPoolableXPathExpression(independentContext, xpathString, isAVT, pool, variables)
    }

    override def destroyObject(o: PooledXPathExpression): Unit = ()
  }

  private def withEvaluation[T](xpathString: String, xpathExpression: PooledXPathExpression, locationData: LocationData, reporter: Reporter)(body: => T): T =
    try {
      if (reporter ne null) {

        val startTime = System.nanoTime

        val result = body

        val totalTimeMicroSeconds = (System.nanoTime - startTime) / 1000 // never smaller than 1000 ns on OS X
        if (totalTimeMicroSeconds > 0)
          reporter(xpathString, totalTimeMicroSeconds)

        result
      } else
        body
    } catch {
      case NonFatal(t) =>
        throw handleXPathException(t, xpathString, "evaluating XPath expression", locationData)
    } finally
      xpathExpression.returnToPool()
}