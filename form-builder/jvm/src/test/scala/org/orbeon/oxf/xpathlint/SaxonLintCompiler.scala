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
package org.orbeon.oxf.xpathlint

import org.orbeon.oxf.fr.FormRunner
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{IndentedLogger, LoggerFactory, StaticXPath, XPath}
import org.orbeon.oxf.xml.{ShareableXPathStaticContext, TransformerUtils}
import org.orbeon.saxon.{Configuration, FeatureKeys, TransformerFactoryImpl}
import org.orbeon.saxon.functions.{FunctionLibrary, FunctionLibraryList}
import org.orbeon.saxon.trans.XPathException
import org.orbeon.xml.NamespaceMapping
import org.xml.sax.XMLReader

import java.{util as ju}
import javax.xml.transform.{ErrorListener, Source, TransformerException, URIResolver}
import scala.collection.mutable.ListBuffer
import scala.util.control.NonFatal


object SaxonLintCompiler {

  final case class StylesheetError(
    systemIdOpt: Option[String],
    line       : Int,
    col        : Int,
    message    : String
  )

  private implicit val Logger: IndentedLogger =
    new IndentedLogger(LoggerFactory.createLogger(SaxonLintCompiler.getClass))

  val XFormsFunctionLibrary: FunctionLibrary =
    FormRunner.componentsFunctionLibrary

  val PipelineFunctionLibrary: FunctionLibrary =
    org.orbeon.oxf.pipeline.api.FunctionLibrary

  def withExtraFunctionLibrary(base: FunctionLibrary, extraClassNameOpt: Option[String]): FunctionLibrary =
    extraClassNameOpt.flatMap(_.trimAllToOpt) match {
      case None => base
      case Some(className) =>
        loadFunctionLibrary(className) match {
          case Some(extra) =>
            new FunctionLibraryList |!>
              (_.addFunctionLibrary(base)) |!>
              (_.addFunctionLibrary(extra))
          case None =>
            base
        }
    }

  def compileXPath(
    xpathString     : String,
    namespaceMapping: NamespaceMapping,
    functionLibrary : FunctionLibrary,
    avt             : Boolean
  ): Either[String, Unit] =
    try {
      val staticContext = new ShareableXPathStaticContext(
        config           = XPath.GlobalConfiguration,
        namespaceMapping = namespaceMapping,
        functionLibrary  = functionLibrary
      )
      StaticXPath.compileExpressionWithStaticContext(
        staticContext = staticContext,
        xpathString   = xpathString,
        avt           = avt
      )
      Right(())
    } catch {
      case xpe: XPathException =>
        Left(cleanMessage(xpe))
      case NonFatal(t) =>
        Left(cleanMessage(t))
    }

  def compileStylesheet(
    source                : Source,
    allowExternalFunctions: Boolean,
    uriResolver           : URIResolver
  ): List[StylesheetError] = {
    val errors = ListBuffer.empty[StylesheetError]

    val errorListener = new ErrorListener {
      private def record(e: TransformerException): Unit = {
        val loc = Option(e.getLocator)
        errors += StylesheetError(
          systemIdOpt = loc.flatMap(l => Option(l.getSystemId)).flatMap(_.trimAllToOpt),
          line        = loc.map(_.getLineNumber).getOrElse(-1),
          col         = loc.map(_.getColumnNumber).getOrElse(-1),
          message     = cleanMessage(e)
        )
      }
      override def warning(e: TransformerException)   : Unit = ()
      override def error(e: TransformerException)     : Unit = record(e)
      override def fatalError(e: TransformerException): Unit = record(e)
    }

    val config = createXsltConfiguration(allowExternalFunctions)
    val attrs  = new ju.HashMap[String, AnyRef]()

    try {
      TransformerUtils.getTemplates(
        source,
        classOf[TransformerFactoryImpl].getName,
        attrs,
        config,
        errorListener,
        uriResolver
      )
    } catch {
      case NonFatal(t) =>
        if (errors.isEmpty) {
          val locOpt = t match {
            case te: TransformerException => Option(te.getLocator)
            case _                        => None
          }
          errors += StylesheetError(
            systemIdOpt = locOpt.flatMap(l => Option(l.getSystemId)).flatMap(_.trimAllToOpt),
            line        = locOpt.map(_.getLineNumber).getOrElse(-1),
            col         = locOpt.map(_.getColumnNumber).getOrElse(-1),
            message     = cleanMessage(t)
          )
        }
    }

    errors.toList
  }

  private def createXsltConfiguration(allowExternalFunctions: Boolean): Configuration = {
    val config = new Configuration {
      setNamePool(XPath.GlobalConfiguration.getNamePool)
      setDocumentNumberAllocator(XPath.GlobalConfiguration.getDocumentNumberAllocator)
      override def getSourceParser: XMLReader = XmlLocationReader.newXmlReader()
      override def getStyleParser : XMLReader = XmlLocationReader.newXmlReader()
      override def reuseSourceParser(parser: XMLReader): Unit = ()
      override def reuseStyleParser(parser: XMLReader) : Unit = ()
    }
    // Keep `allowExternalFunctions = true` on the Saxon `Configuration` so `PipelineFunctionLibrary` (`p:*`)
    // remains callable in safe `oxf:xslt`, while only binding `JavaExtensionLibrary` (`java:*`) when
    // `allowExternalFunctions == true` (`oxf:unsafe-xslt`).
    config.setAllowExternalFunctions(true)

    // Copy external object models (Scala/DOM converters) from `XPath.newConfiguration`
    val templateConfig = XPath.newConfiguration
    val models         = templateConfig.getExternalObjectModels
    var idx            = 0
    while (idx < models.size()) {
      config.registerExternalObjectModel(models.get(idx).asInstanceOf[org.orbeon.saxon.om.ExternalObjectModel])
      idx += 1
    }

    val javaFunctionLibrary = config.getExtensionBinder("java")
    val functionLibraryList = new FunctionLibraryList
    if (allowExternalFunctions)
      functionLibraryList.addFunctionLibrary(javaFunctionLibrary)
    functionLibraryList.addFunctionLibrary(PipelineFunctionLibrary)
    config.setExtensionBinder("java", functionLibraryList)

    config
  }

  private def loadFunctionLibrary(className: String): Option[FunctionLibrary] =
    try {
      // Scala `object` singleton ends with `$`
      val objClass =
        try Class.forName(className + "$")
        catch { case _: ClassNotFoundException => Class.forName(className) }

      val instance =
        try objClass.getField("MODULE$").get(null)
        catch { case _: NoSuchFieldException => objClass.getDeclaredConstructor().newInstance() }

      instance match {
        case fl: FunctionLibrary => Some(fl)
        case _                   => None
      }
    } catch {
      case NonFatal(_) => None
    }

  private def cleanMessage(t: Throwable): String = {
    val raw = Option(t.getMessage).orElse(Option(t.getCause).flatMap(c => Option(c.getMessage))).getOrElse(t.toString)
    raw.trimAllToEmpty.replaceAll("""\s+""", " ")
  }
}
