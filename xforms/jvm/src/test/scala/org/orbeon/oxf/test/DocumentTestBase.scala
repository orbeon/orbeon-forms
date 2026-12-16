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
package org.orbeon.oxf.test

import org.orbeon.dom
import org.orbeon.oxf.processor.ProcessorUtils
import org.orbeon.oxf.util.IndentedLogger
import org.orbeon.oxf.xforms.analysis.PartAnalysisBuilder
import org.orbeon.oxf.xforms.state.XFormsStateManager
import org.orbeon.oxf.xforms.{XFormsContainingDocument, XFormsContainingDocumentBuilder, XFormsStaticStateImpl}
import org.scalatest.{Args, Outcome, Status, TestSuite}


abstract class DocumentTestBase
  extends XFormsSupport
     with XMLSupport
     with TestSuite {

  // FIXME: change to avoid global document
  private var _document: XFormsContainingDocument = _
  implicit def document: XFormsContainingDocument = _document

  def setupDocument(documentURL: String): XFormsContainingDocument =
    setupDocument(ProcessorUtils.createDocumentFromURL(documentURL, null))

  def setupDocument(xhtml: dom.Document, setupBeforeExternalEvents: Boolean = true): XFormsContainingDocument = {

    // Initialize once
    ResourceManagerSupportInitializer

    implicit val indentedLogger: IndentedLogger = XFormsStateManager.newIndentedLogger

    val staticState = PartAnalysisBuilder.createFromDocument(xhtml)._2
    staticState match {
      case impl: XFormsStaticStateImpl => impl.trimAfterServerCompilation()
      case _                           =>
    }
    val doc = XFormsContainingDocumentBuilder(staticState, None, None, mustInitialize = true)

    doc.afterInitialResponse()
    if (setupBeforeExternalEvents)
      doc.beforeExternalEvents(null, submissionIdOpt = None)

    _document = doc

    doc
  }

  def setupDocument(doc: XFormsContainingDocument): Unit = {

    doc.afterInitialResponse()
    doc.beforeExternalEvents(null, submissionIdOpt = None)

    _document = doc
  }

  override def run(testName: Option[String], args: Args): Status =
    try {
      super.run(testName, args)
    } finally {
      ResourceManagerSupport.clearAllCaches()
    }

  override def withFixture(test: NoArgTest): Outcome =
    try {
      super.withFixture(test)
    } finally {
      disposeDocument()
    }

  def disposeDocument(): Unit = {
    if (_document ne null) {
      val doc = _document
      _document = null
      disposeDocument(doc)
    }
  }

  private def disposeDocument(doc: XFormsContainingDocument): Unit = {
    doc.afterExternalEvents(submissionIdOpt = None)
    doc.afterUpdateResponse()
  }

  def withXFormsDocument[T](xhtml: dom.Document)(thunk: XFormsContainingDocument => T): T =
      PipelineSupport.withPipelineContextAndTestExternalContext(
        XFormsStateManager.sessionCreated,
        XFormsStateManager.sessionDestroyed
      ) { (_, _) =>
      val doc = setupDocument(xhtml)
      try
        thunk(doc)
      finally
        disposeDocument(doc)
    }
}