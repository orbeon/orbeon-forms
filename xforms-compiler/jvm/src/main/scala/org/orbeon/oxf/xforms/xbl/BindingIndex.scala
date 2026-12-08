/**
 * Copyright (C) 2015 Orbeon, Inc.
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
package org.orbeon.oxf.xforms.xbl

import org.orbeon.dom.QName
import org.orbeon.oxf.xforms.analysis.model.Types.StringQNames
import org.orbeon.oxf.xforms.xbl.BindingDescriptor.EmptySet

import java.util as ju
import scala.collection.mutable


case class BindingIndex[+T](
  nameAndAttSelectors : List[(BindingDescriptor, T)],
  attOnlySelectors    : List[(BindingDescriptor, T)],
  nameOnlySelectors   : List[(BindingDescriptor, T)]
) {
  def iterateRelatedDescriptors(bindingDescriptor: BindingDescriptor): Iterator[BindingDescriptor] =
    iterateDescriptors.filter(_.binding == bindingDescriptor.binding)

  def iterateDescriptors: Iterator[BindingDescriptor] =
    (nameAndAttSelectors.iterator ++ attOnlySelectors ++ nameOnlySelectors).map(_._1)

  def iterateDescriptors2: Iterator[(BindingDescriptor, T)] =
    nameAndAttSelectors.iterator ++ attOnlySelectors ++ nameOnlySelectors
}

// Implementation strategy: all the functions take an immutable index and return a new immutable index. The global index
// can be retrieved and updated atomically. There is no lock on the index. This assumes that the index is only a cache
// and that there are not too many concurrent operations on the index.
object BindingIndex {

  sealed trait DatatypeMatch

  object DatatypeMatch {
    case object Exclude             extends DatatypeMatch
    case class  Match(qName: QName) extends DatatypeMatch

    def makeExcludeStringMatch(qName: QName): DatatypeMatch =
      if (StringQNames(qName))
        Exclude
      else
        Match(qName)
  }

  def stats(index: BindingIndex[IndexableBinding]) = List(
    "name and attribute selectors" -> index.nameAndAttSelectors.size.toString,
    "attribute only selectors"     -> index.attOnlySelectors.size.toString,
    "name only selectors"          -> index.nameOnlySelectors.size.toString,
    "distinct bindings"            -> distinctBindings(index).size.toString
  )

  def distinctBindingsForPath(index: BindingIndex[IndexableBinding], path: String): List[IndexableBinding] = {
    val somePath = Some(path)
    val seen     = ju.Collections.newSetFromMap(new ju.IdentityHashMap[IndexableBinding, java.lang.Boolean]())
    val builder  = List.newBuilder[IndexableBinding]
    val it       = index.iterateDescriptors2

    while (it.hasNext) {
      val binding = it.next()._2
      if (binding.path == somePath && seen.add(binding))
        builder += binding
    }

    builder.result()
  }

  def distinctBindingsByPath(
    index: BindingIndex[IndexableBinding],
    paths: Set[String]
  ): Map[String, List[IndexableBinding]] =
    if (paths.isEmpty) {
      Map.empty
    } else {
      val seen      = ju.Collections.newSetFromMap(new ju.IdentityHashMap[IndexableBinding, java.lang.Boolean]())
      val byPathMap = mutable.LinkedHashMap.empty[String, mutable.ListBuffer[IndexableBinding]]
      val it        = index.iterateDescriptors2

      while (it.hasNext) {
        val binding = it.next()._2
        binding.path match {
          case Some(p) if paths.contains(p) && seen.add(binding) =>
            byPathMap.getOrElseUpdate(p, mutable.ListBuffer.empty) += binding
          case _ =>
        }
      }

      byPathMap.iterator.map { case (p, buf) => p -> buf.result() }.toMap
    }

  def distinctBindings[T <: AnyRef](index: BindingIndex[T]): List[T] = {
    val seen    = ju.Collections.newSetFromMap(new ju.IdentityHashMap[T, java.lang.Boolean]())
    val builder = List.newBuilder[T]
    val it      = index.iterateDescriptors2

    while (it.hasNext) {
      val binding = it.next()._2
      if (seen.add(binding))
        builder += binding
    }

    builder.result()
  }

  def distinctBindingsBy[T <: AnyRef, U <: AnyRef](index: BindingIndex[T], fn: T => U): List[T] = {
    val seen    = mutable.HashSet.empty[U]
    val builder = List.newBuilder[T]
    val it      = index.iterateDescriptors2

    while (it.hasNext) {
      val binding = it.next()._2
      if (seen.add(fn(binding)))
        builder += binding
    }

    builder.result()
  }

  def indexBinding(
    index                      : BindingIndex[IndexableBinding],
    binding                    : IndexableBinding
  ): BindingIndex[IndexableBinding] = {

    val ns = binding.namespaceMapping

    val attDescriptors      = binding.selectors.iterator collect BindingDescriptor.attributeBindingPF(ns, None, includeBindingsWithDatatype = false)
    val nameOnlyDescriptors = binding.selectors.iterator collect BindingDescriptor.directBindingPF(ns, None)

    (attDescriptors ++ nameOnlyDescriptors).foldLeft(index) { case (index, bindingDescriptor) =>
      indexBindingDescriptor(index, binding, bindingDescriptor, includeBindingsWithDatatype = false)
    }
  }

  def indexBindingDescriptor[T](
    index                      : BindingIndex[T],
    value                      : T,
    bindingDescriptor          : BindingDescriptor,
    includeBindingsWithDatatype: Boolean
  ): BindingIndex[T] =
    bindingDescriptor match {
      case b @ BindingDescriptor(Some(_), datatypeOpt, EmptySet(), EmptySet())
        if includeBindingsWithDatatype || datatypeOpt.isEmpty =>
          index.copy(nameOnlySelectors   = (b -> value) :: index.nameOnlySelectors)
      case b @ BindingDescriptor(Some(_), datatypeOpt, _, _)
        if includeBindingsWithDatatype || datatypeOpt.isEmpty =>
          index.copy(nameAndAttSelectors = (b -> value) :: index.nameAndAttSelectors)
      case b @ BindingDescriptor(None, datatypeOpt, _, _)
        if includeBindingsWithDatatype || datatypeOpt.isEmpty =>
          index.copy(attOnlySelectors    = (b -> value) :: index.attOnlySelectors)
      case _ =>
        index
    }

  def deIndexBinding(
    index   : BindingIndex[IndexableBinding],
    binding : IndexableBinding
  ): BindingIndex[IndexableBinding] =
    index.copy(
      nameAndAttSelectors = index.nameAndAttSelectors filterNot (_._2 eq binding),
      attOnlySelectors    = index.attOnlySelectors    filterNot (_._2 eq binding),
      nameOnlySelectors   = index.nameOnlySelectors   filterNot (_._2 eq binding)
    )

  def deIndexBindingByPath(index: BindingIndex[IndexableBinding], path: String): BindingIndex[IndexableBinding] = {

    val somePath = Some(path)

    index.copy(
      nameAndAttSelectors = index.nameAndAttSelectors filterNot (_._2.path == somePath),
      attOnlySelectors    = index.attOnlySelectors    filterNot (_._2.path == somePath),
      nameOnlySelectors   = index.nameOnlySelectors   filterNot (_._2.path == somePath)
    )
  }

  private val abstractPF: PartialFunction[(BindingDescriptor, IndexableBinding), (BindingDescriptor, AbstractBinding)] =
    { case (d, b: AbstractBinding) =>  d -> b }

  private val pathsPF: PartialFunction[(BindingDescriptor, IndexableBinding), (BindingDescriptor, AbstractBinding)] =
    { case (d, b: AbstractBinding) if b.path.isDefined =>  d -> b }

  def keepAbstractBindingsOnly(index: BindingIndex[IndexableBinding]): BindingIndex[AbstractBinding] =
    index.copy(
      nameAndAttSelectors = index.nameAndAttSelectors collect abstractPF,
      attOnlySelectors    = index.attOnlySelectors    collect abstractPF,
      nameOnlySelectors   = index.nameOnlySelectors   collect abstractPF
    )

  def keepBindingsWithPathOnly(index: BindingIndex[IndexableBinding]): BindingIndex[AbstractBinding] =
    index.copy(
      nameAndAttSelectors = index.nameAndAttSelectors collect pathsPF,
      attOnlySelectors    = index.attOnlySelectors    collect pathsPF,
      nameOnlySelectors   = index.nameOnlySelectors   collect pathsPF
    )
}

object GlobalBindingIndex {

  val Empty = BindingIndex[AbstractBinding](Nil, Nil, Nil)

  // The immutable, shared index, which is updated atomically each time a form has completed compilation
  @volatile private var _index: Option[BindingIndex[AbstractBinding]] = None

  def currentIndex: Option[BindingIndex[AbstractBinding]] = _index
  def updateIndex(index: BindingIndex[AbstractBinding]): Unit = _index = Some(index)
}
