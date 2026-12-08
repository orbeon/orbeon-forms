/**
 * Copyright (C) 2007 Orbeon, Inc.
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
package org.orbeon.oxf.xforms

import java.util as ju
import org.orbeon.datatypes.LocationData
import org.orbeon.oxf.common.ValidationException
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.StaticXPath.ValueRepresentationType
import org.orbeon.oxf.xforms.analysis.ElementAnalysis
import org.orbeon.oxf.xforms.control.XFormsControlFactory
import org.orbeon.oxf.xforms.model.{RuntimeBind, XFormsInstance, XFormsModel}
import org.orbeon.xforms.xbl.Scope
import org.orbeon.saxon.om

import scala.jdk.CollectionConverters.*
import scala.language.postfixOps

// Represent the XPath binding of an XForms object (control, action, etc.)
case class BindingContext(
  parent                    : BindingContext,
  modelOpt                  : Option[XFormsModel],
  bind                      : RuntimeBind,
  nodeset                   : ju.List[om.Item],
  position                  : Int,
  elementId                 : String,
  newBind                   : Boolean,
  controlAnalysis           : ElementAnalysis, // only used to determine if it's a repeat or a grouping element
  private val _locationData : LocationData,
  hasOverriddenContext      : Boolean,
  contextItem               : om.Item,
  scope                     : Scope
) {

  self =>

  require(scope ne null)
  require(nodeset ne null)

  // Location data associated with the XForms element (typically, a control) associated with the binding. If location
  // data was passed during construction, pass that, otherwise try to get location data from passed element.
  val locationData: LocationData =
    Option(_locationData) orElse (Option(controlAnalysis) flatMap (a => Option(a.locationData))) orNull

  private var _variable: Option[VariableNameValue] = None
  def variable: Option[VariableNameValue] = _variable

  // Constructor for scoping a variable
  def this(
    parent          : BindingContext,
    base            : BindingContext,
    controlAnalysis : ElementAnalysis,
    locationData    : LocationData,
    variableName    : String,
    variableValue   : ValueRepresentationType,
    scope           : Scope
  ) = {
    this(
      parent               = parent,
      modelOpt             = base.modelOpt,
      bind                 = null,
      nodeset              = base.nodeset,
      position             = base.position,
      elementId            = base.elementId,
      newBind              = false,
      controlAnalysis      = controlAnalysis,
      _locationData        = locationData,
      hasOverriddenContext = false,
      contextItem          = base.contextItem,
      scope                = scope
    )

    _variable = Some(VariableNameValue(variableName, variableValue))
  }

  // Create a copy with a new variable in scope
  def pushVariable(variableElement: ElementAnalysis, name: String, value: ValueRepresentationType, scope: Scope): BindingContext = {

    def ancestorOrSelfInScope(scope: Scope) =
      new AncestorIterator(includeSelf = true) find (_.scope == scope) getOrElse (throw new IllegalStateException)

    new BindingContext(this, ancestorOrSelfInScope(scope), variableElement, variableElement.locationData, name, value, scope)
  }

  def contextItemOpt: Option[om.Item] = Option(contextItem)

  def singleItemOpt: Option[om.Item] =
    ! nodeset.isEmpty option nodeset.get(position - 1)

  def singleNodeOpt: Option[om.NodeInfo] =
    singleItemOpt collect { case node: om.NodeInfo => node }

  // TODO: remove
  def getSingleItemOrNull: om.Item =
    singleItemOpt.orNull

  private var _cachedViewVariables     : ju.Map[String, ValueRepresentationType] = null
  private var _cachedModelVariablesRef : Map[String, ValueRepresentationType]    = null
  private var _cachedAllVariables      : ju.Map[String, ValueRepresentationType] = null

  private def getViewVariables: ju.Map[String, ValueRepresentationType] = {
    if (_cachedViewVariables eq null) {
      // Find nearest ancestor in the same scope
      var ancestorInScope = parent
      while ((ancestorInScope ne null) && ancestorInScope.scope != scope)
        ancestorInScope = ancestorInScope.parent

      val parentViewVars =
        if (ancestorInScope ne null) ancestorInScope.getViewVariables
        else ju.Collections.emptyMap[String, ValueRepresentationType]()

      _cachedViewVariables =
        _variable match {
          case Some(VariableNameValue(name, value)) =>
            val map = new ju.HashMap[String, ValueRepresentationType]((parentViewVars.size + 1) * 4 / 3 + 1)
            if (! parentViewVars.isEmpty)
              map.putAll(parentViewVars)
            // Inner variable shadows any outer variable with the same name
            map.put(name, value)
            new BindingContext.CachedVariablesMap(map)
          case None =>
            parentViewVars
        }
    }
    _cachedViewVariables
  }

  def getInScopeVariables: ju.Map[String, ValueRepresentationType] = getInScopeVariables(scopeModelVariables = true)

  def getInScopeVariables(scopeModelVariables: Boolean = true): ju.Map[String, ValueRepresentationType] = {
    if (! scopeModelVariables)
      return getViewVariables

    val modelVars =
      modelOpt match {
        case Some(model) => model.getTopLevelVariables
        case None        => null
      }

    if ((modelVars eq null) || modelVars.isEmpty)
      return getViewVariables

    if ((_cachedAllVariables ne null) && (_cachedModelVariablesRef eq modelVars))
      return _cachedAllVariables

    val result =
      if (_variable.isEmpty && (parent ne null) && parent.scope == scope && parent.modelOpt == modelOpt) {
        parent.getInScopeVariables(scopeModelVariables = true)
      } else {
        val viewVars = getViewVariables
        val map = new ju.HashMap[String, ValueRepresentationType]((viewVars.size + modelVars.size) * 4 / 3 + 1)
        if (! viewVars.isEmpty)
          map.putAll(viewVars)
        for ((name, value) <- modelVars)
          if (! map.containsKey(name))
            map.put(name, value)
        new BindingContext.CachedVariablesMap(map)
      }

    _cachedModelVariablesRef = modelVars
    _cachedAllVariables      = result
    result
  }

  /*
  def scopeVariable(staticVariable: VariableAnalysisTrait, sourceEffectiveId: String, handleNonFatal: Boolean): VariableInfo = {

    // Create variable object
    val variable = new Variable(staticVariable, this)

    // Find variable scope
    val newScope = staticVariable.scope

    // Push the variable on the context stack. Note that we do as if each variable was a "parent" of the
    // following controls and variables.

    // NOTE: The value is computed immediately. We should use Expression objects and do lazy evaluation
    // in the future.

    // NOTE: We used to simply add variables to the current bindingContext, but this could cause issues
    // because getVariableValue() can itself use variables declared previously. This would work at first,
    // but because BindingContext caches variables in scope, after a first request for in-scope variables,
    // further variables values could not be added. The method below temporarily adds more elements on the
    // stack but it is safer.
    getFunctionContext(sourceEffectiveId)
    val result = pushVariable(staticVariable.element, variable.getVariableName, variable.getVariableValue(sourceEffectiveId, true, handleNonFatal), newScope)

    assert(result.variables.size == 1)
    result.variables.get(0)
  }

  private def scopeModelVariables(model: XFormsModel): Unit = {

    val variableInfos =
    for (variable <- model.getStaticModel.variablesSeq)
      yield scopeVariable(variable, model.getEffectiveId, true)

    val indentedLogger = containingDocument.getIndentedLogger(XFormsModel.LOGGING_CATEGORY)
    if (indentedLogger.isDebugEnabled)
      indentedLogger.logDebug("", "evaluated model variables", "count", Integer.toString(variableInfos.size))

    setVariables(variableInfos)
  }
  */

  // NOTE: This is as of 2018-05-15 used only to determine the submission instance based on a submission node.
  def instance: Option[XFormsInstance] =
    singleNodeOpt flatMap { node =>
      modelOpt flatMap (_.containingDocument.instanceForNodeOpt(node))
    }

  // We don't have a bound element, but the parent is bound to xf:repeat
  def isRepeatIterationBindingContext: Boolean =
    (parent ne null) && (controlAnalysis eq null) && parent.isRepeatBindingContext

  def isRepeatBindingContext: Boolean =
    (controlAnalysis ne null) && controlAnalysis.localName == "repeat"

  // Return the closest enclosing repeat id, throw if not found
  def enclosingRepeatId: String =
    // Handle case where we are within a repeat iteration, as well as case where we are directly within the repeat
    // container object
    new AncestorIterator(includeSelf = true) collectFirst {
      case binding if binding.isRepeatIterationBindingContext || binding.isRepeatBindingContext =>
        binding.parent.elementId
    } getOrElse {
      throw new ValidationException("Enclosing xf:repeat not found.", locationData)
    }

  // Get the current repeat sequence for the given repeat id
  def repeatItems(repeatId: String): ju.List[om.Item] =
    new AncestorIterator(includeSelf = true) collectFirst {
      case binding if repeatId == binding.elementId && (binding.controlAnalysis ne null) && binding.controlAnalysis.localName == "repeat" =>
        binding.nodeset
    } getOrElse {
      throw new ValidationException(s"No enclosing xf:repeat found for id $repeatId", locationData)
    }

  // Obtain the single-node binding for an enclosing xf:group, xf:switch, or xf:repeat. It takes one mandatory string
  // parameter containing the id of an enclosing grouping XForms control. For xf:repeat, the context returned is the
  // context of the current iteration.
  def contextForId(contextId: String): om.Item = {

    def matchesContainer(binding: BindingContext) =
      (binding.controlAnalysis ne null) &&
      XFormsControlFactory.isContainerControl(binding.controlAnalysis.namespaceURI, binding.controlAnalysis.localName) &&
      binding.elementId == contextId

    def matchesRepeat(binding: BindingContext) =
      (binding.controlAnalysis eq null) &&
      binding.isRepeatIterationBindingContext && binding.parent.elementId == contextId

    new AncestorIterator(includeSelf = true) collectFirst {
      case binding if matchesContainer(binding) || matchesRepeat(binding) => binding.getSingleItemOrNull
    } getOrElse {
      throw new ValidationException(s"No enclosing container XForms control found for id $contextId", locationData)
    }
  }

  def repeatPositions: Iterator[Int] =
    new AncestorIterator(includeSelf = true) collect {
      case binding if binding.isRepeatIterationBindingContext => binding
    } map
      (_.position)

  def enclosingRepeatIterationBindingContext(repeatId: Option[String]): BindingContext = {

    def matches(binding: BindingContext) =
      binding.isRepeatIterationBindingContext && (repeatId.isEmpty || binding.parent.elementId == repeatId.get)

    new AncestorIterator(includeSelf = true) collectFirst {
      case binding if matches(binding) => binding
    } getOrElse {
      val message =
        repeatId match {
          case Some(id) => s"No enclosing xf:repeat found for repeat id $id"
          case None     =>  "No enclosing xf:repeat found"
        }

      throw new ValidationException(message, locationData)
    }
  }

  def currentBindingContextForModel(modelOpt: Option[XFormsModel]): Option[BindingContext]  =
    modelOpt match {
      case Some(model) => new AncestorIterator(includeSelf = true) find (_.modelOpt exists (_ eq model))
      case None        => None
    }

  // Get the current binding for the given model.
  def currentNodeset(modelOpt: Option[XFormsModel]): ju.List[om.Item] =
    modelOpt match {
      case Some(model) =>
        currentBindingContextForModel(modelOpt) match {
          case Some(bindingContext) =>
            bindingContext.nodeset
          case None =>
            model.defaultInstanceOpt match {
              case Some(defaultInstance) =>
                ju.Collections.singletonList(defaultInstance.rootElement.asInstanceOf[om.Item])
              case None =>
                ju.Collections.emptyList[om.Item]
            }
        }
      case None =>
        ju.Collections.emptyList[om.Item]
  }

  class AncestorIterator(includeSelf: Boolean) extends Iterator[BindingContext] {
    private var _next = if (includeSelf) self else parent
    def hasNext: Boolean = _next ne null
    def next(): BindingContext = {
      val result = _next
      _next = _next.parent
      result
    }
  }
}

// Hold a variable name/value
case class VariableNameValue(name: String, value: ValueRepresentationType)

object BindingContext {

  // Read-only Map wrapper over a HashMap whose `keySet().hashCode()` is cached in O(1),
  // avoiding repeated iteration over variable names on every XPath cache lookup.
  private final class CachedVariablesMap(
    private val underlying: ju.HashMap[String, ValueRepresentationType]
  ) extends ju.AbstractMap[String, ValueRepresentationType] {

    private val cachedKeySet: ju.Set[String] = new ju.AbstractSet[String] {
      private val underlyingKeys = underlying.keySet
      private var cachedHash     = 0
      private var hashComputed   = false

      override def size(): Int                     = underlyingKeys.size()
      override def isEmpty: Boolean                = underlyingKeys.isEmpty
      override def contains(o: Any): Boolean       = underlyingKeys.contains(o)
      override def iterator(): ju.Iterator[String] = ju.Collections.unmodifiableSet(underlyingKeys).iterator()

      override def hashCode(): Int = {
        if (! hashComputed) {
          cachedHash   = underlyingKeys.hashCode()
          hashComputed = true
        }
        cachedHash
      }

      override def equals(o: Any): Boolean =
        (o.asInstanceOf[AnyRef] eq this) || underlyingKeys.equals(o)
    }

    override def size(): Int                                                     = underlying.size()
    override def isEmpty: Boolean                                                = underlying.isEmpty
    override def containsKey(key: Any): Boolean                                  = underlying.containsKey(key)
    override def get(key: Any): ValueRepresentationType                          = underlying.get(key)
    override def keySet(): ju.Set[String]                                        = cachedKeySet
    override def entrySet(): ju.Set[ju.Map.Entry[String, ValueRepresentationType]] =
      ju.Collections.unmodifiableSet(underlying.entrySet())
  }

  // NOTE: Ideally, we would like the empty context to be a constant, as nobody should use it! Or, the binding context
  // should simply be `None`.
  def empty(bindingAnalysis: ElementAnalysis, scope: Scope): BindingContext =
    BindingContext(
      parent               = null,
      modelOpt             = None,
      bind                 = null,
      nodeset              = Nil.asJava,
      position             = 0,
      elementId            = null,
      newBind              = false,
      controlAnalysis      = bindingAnalysis,
      _locationData        = null,
      hasOverriddenContext = false,
      contextItem          = null,
      scope                = scope
    )
}