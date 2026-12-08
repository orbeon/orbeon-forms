package org.orbeon.oxf.cache

import org.orbeon.dom
import java.util.concurrent.locks.Lock


/**
 * Interface that cacheable objects can optionally implement to support callback methods.
 */
trait Cacheable {
  /**
   * Called when the object is added to the cache.
   */
  def added(): Unit

  /**
   * Called when the object is explicitly removed from the cache.
   */
  def removed(): Unit

  /**
   * Optional lock the cache must obtain to evict the item from cache.
   *
   * @return lock or null
   */
  def getEvictionLock: Lock

  /**
   * Called when the object is being evicted from cache.
   */
  def evicted(): Unit
}

/**
 * Optional interface that cached objects can implement to report an estimated retained heap footprint in bytes
 * (excluding globally shared singletons or shared static state).
 */
trait SizedCacheable {
  def estimatedMemoryBytes: Long
}

object DomMemorySizeEstimator {

  private val SharedAnalysisAttLocalNames = Set("id", "ref", "nodeset", "bind", "context", "value")

  def estimateStringBytes(s: String): Long =
    if (s eq null) 0L
    else 40L + ((s.length.toLong + 7L) & ~7L)

  def estimateRawAttributesArray(rawAtts: Array[AnyRef]): Long =
    if ((rawAtts eq null) || rawAtts.isEmpty) {
      0L
    } else {
      val arrBytes = (16L + rawAtts.length.toLong * 4L + 7L) & ~7L
      var strBytes = 0L
      var i        = 0
      while (i < rawAtts.length) {
        val qn = rawAtts(i).asInstanceOf[dom.QName]
        if (qn.namespace.uri.isEmpty && SharedAnalysisAttLocalNames.contains(qn.localName)) {
          // String reference is already retained on `ElementAnalysis` (`staticId`, `ref`, `bind`, `context`, `value`)
        } else {
          strBytes += estimateStringBytes(rawAtts(i + 1).asInstanceOf[String])
        }
        i += 2
      }
      arrBytes + strBytes
    }

  def estimateCompactElement(elem: org.orbeon.dom.tree.CompactElement): Long =
    24L + estimateRawAttributesArray(elem.rawAtts)

  def estimateOrbeonDomDocument(doc: dom.Document, maxElements: Int = 25000): Long =
    if (doc eq null) 0L
    else {
      val rootOpt = Option(doc.getRootElement)
      64L + rootOpt.map(estimateOrbeonDomElement(_, maxElements)).getOrElse(0L)
    }

  def estimateOrbeonDomElement(root: dom.Element, maxElements: Int = 25000): Long =
    root match {
      case null =>
        0L
      case compact: org.orbeon.dom.tree.CompactElement =>
        estimateCompactElement(compact)
      case _ =>
        var totalBytes   = 0L
        var visitedElems = 0
        // Avoid `java.util.ArrayDeque`: Scala.js's implementation has a wraparound bug with `push`/`pop`
        val stack        = new scala.collection.mutable.ArrayBuffer[dom.Element](64)
        stack += root

        while (stack.nonEmpty && visitedElems < maxElements) {
          val elem = stack.remove(stack.length - 1)
          visitedElems += 1

          elem match {
            case compactChild: org.orbeon.dom.tree.CompactElement =>
              totalBytes += estimateCompactElement(compactChild)
            case _ =>
              totalBytes += (if (elem.getData ne null) 136L else 88L)

              val attCount = elem.attributeCount
              var i        = 0
              while (i < attCount) {
                val att = elem.attribute(i)
                totalBytes += 48L + estimateStringBytes(att.getValue)
                i += 1
              }

              val contentCount = elem.nodeCount
              var j            = 0
              while (j < contentCount) {
                elem.node(j) match {
                  case childElem: dom.Element =>
                    stack += childElem
                  case text: dom.Text =>
                    totalBytes += 32L + estimateStringBytes(text.getText)
                  case _: dom.Namespace =>
                    totalBytes += 32L
                  case other: dom.Node =>
                    totalBytes += 40L + estimateStringBytes(other.getText)
                }
                j += 1
              }
          }
        }

        if (stack.nonEmpty && visitedElems > 0) {
          val avgPerElem = totalBytes / visitedElems
          totalBytes + stack.size.toLong * avgPerElem * 2L
        } else {
          totalBytes
        }
    }
}