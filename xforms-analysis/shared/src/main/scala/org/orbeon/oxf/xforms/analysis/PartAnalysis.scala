package org.orbeon.oxf.xforms.analysis

import cats.syntax.option.*
import org.orbeon.dom
import org.orbeon.oxf.util.{AllowedExternalUrls, AllowedInternalPaths}
import org.orbeon.oxf.xforms.PartGlobalOps
import org.orbeon.oxf.xforms.analysis.model.*
import org.orbeon.oxf.xml.{AllowedFunctions, SAXStore}
import org.orbeon.saxon.functions.FunctionLibrary
import org.orbeon.saxon.om
import org.orbeon.xforms.xbl.Scope
import org.orbeon.xml.NamespaceMapping

import scala.collection.mutable


case class Global(templateTree: SAXStore, compactShadowTree: dom.Document)

trait TopLevelPartAnalysis
  extends PartAnalysis {

  def bindingIncludes: Set[String]
  def bindingsIncludesAreUpToDate: Boolean
  def debugOutOfDateBindingsIncludes: String

  // The top-level document part must have at least one model
  def getDefaultModel: Model = findDefaultModel.getOrElse(throw new IllegalStateException)
}

trait PartAnalysisForStaticMetadataAndProperties {
  def startScope: Scope
  def findControlAnalysis(prefixedId: String): Option[ElementAnalysis]
  def ancestorIterator      : Iterator[PartAnalysis]
  def ancestorOrSelfIterator: Iterator[PartAnalysis]
}

trait PartAnalysis
  extends PartAnalysisRuntimeOps
     with PartAnalysisForStaticMetadataAndProperties
     with PartEventHandlerAnalysis {

  private def partAnalysisIterator(start: Option[PartAnalysis]): Iterator[PartAnalysis] =
    new Iterator[PartAnalysis] {

      private var theNext = start

      def hasNext: Boolean = theNext.isDefined

      def next(): PartAnalysis = {
        val newResult = theNext.get
        theNext = newResult.parent
        newResult
      }
    }

  def ancestorIterator      : Iterator[PartAnalysis] = partAnalysisIterator(parent)
  def ancestorOrSelfIterator: Iterator[PartAnalysis] = partAnalysisIterator(this.some)

  // TODO for serialization
  val controlAnalysisMap: mutable.LinkedHashMap[String, ElementAnalysis]
}

trait PartAnalysisRuntimeOps extends PartGlobalOps {

  def parent: Option[PartAnalysis]
  def startScope: Scope
  def isTopLevelPart: Boolean
  def isDesignTimePart: Boolean

  def iterateGlobals: Iterator[Global]
  def iterateModels: Iterator[Model]

  def functionLibrary: FunctionLibrary
  def allowedFunctions: AllowedFunctions = AllowedFunctions.Default
  def allowedInternalPaths: AllowedInternalPaths = AllowedInternalPaths.DenyAll
  def allowedExternalUrls: AllowedExternalUrls = AllowedExternalUrls.DenyAll
  def whitelistedFunctionLibrary: FunctionLibrary = functionLibrary
  def functionLibrary(isRestricted: Boolean): FunctionLibrary =
    if (isRestricted) whitelistedFunctionLibrary
    else functionLibrary

  def getNamespaceMapping(prefixedId: String): Option[NamespaceMapping]
  def hasControls: Boolean
  def findDefaultModel: Option[Model]
  def findModel(prefixedId: String): Option[Model]
  def getTopLevelControls: List[ElementAnalysis]
  def observerHasHandlerForEvent(observerPrefixedId: String, eventName: String): Boolean
  def controlElement(prefixedId: String): Option[om.NodeInfo]
  def getNamespaceMapping(prefix: String, element: dom.Element): NamespaceMapping

  def getNamespaceMapping(scope: Scope, id: String): NamespaceMapping =
    getNamespaceMapping(scope.prefixedIdForStaticId(id)) getOrElse
      (throw new IllegalStateException(s"namespace mappings not cached for scope `$scope` on element with id `$id`"))

  def iterateControls: Iterator[ElementAnalysis] =
    getTopLevelControls.iterator flatMap
      (ElementAnalysis.iterateDescendants(_, includeSelf = true))
}
