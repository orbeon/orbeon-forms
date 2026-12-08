package org.orbeon.dom.saxon

import org.orbeon.dom
import org.orbeon.saxon.model.{Type, UType}
import org.orbeon.saxon.om
import org.orbeon.saxon.om.AxisInfo
import org.orbeon.saxon.pattern.{AnyNodeTest, NameTest, NodeTest}
import org.orbeon.saxon.tree.iter.{AxisIterator, LookaheadIterator}
import org.orbeon.saxon.tree.util.{FastStringBuffer, Navigator, SteppingNode}
import org.orbeon.saxon.tree.wrapper.{AbstractNodeWrapper, SiblingCountingNode}
import org.orbeon.saxon.utils.Configuration

import java.util.function.Predicate
import java.util as ju


trait NodeWrapper
  extends AbstractNodeWrapper
     with SiblingCountingNode
     with SteppingNode[NodeWrapper] {

  val node       : dom.Node
  val docWrapper : DocumentWrapper
  var parent     : NodeWrapper // `null` means unknown OR detached

  /**
   * Optimistic sibling-position hint (0-based index within the parent's child or attribute list, or `-1` if unknown).
   *
   * History & rationale:
   * - `NodeWrapper` originally cached its sibling `index` unconditionally (inherited from Saxon's JDOM/DOM4J wrappers,
   *   which assume the underlying tree is immutable for the lifetime of XPath evaluation).
   * - In Orbeon Forms, XForms keeps `NodeWrapper` (`NodeInfo`) references alive across DOM mutations (in
   *   `BindingContext`, `Variable` values, `RuntimeBind`, repeat items, etc.) while actions (`xf:insert`, `xf:delete`,
   *   DOM APIs) mutate the underlying `org.orbeon.dom` tree — inserting, deleting, reordering, detaching, or moving
   *   nodes. Because `org.orbeon.dom.Node` carries no back-references to its wrappers, push-invalidation was not
   *   possible, and stale cached indices caused recurring bugs in document-order comparisons and sibling axes.
   * - Caching was subsequently removed in favor of linearly scanning `parent.jContent.listIterator` from index `0` on
   *   every `getSiblingPosition` call. However, that allocated a `ContentListFacade` + `ListIterator` on every call
   *   and degraded Saxon's `DocumentOrderIterator` quicksort (`O(N log N)` comparisons) to `O(N^2 log N)`.
   *
   * How this self-verifying hint works:
   * - `siblingIndexHint` is treated strictly as a hint, never as ground truth, and `getParent` also validates its
   *   cached `parent` wrapper against the node's live DOM parent (`getParent` / `getDocument`).
   * - Every `getSiblingPosition` call verifies the hint in `O(1)` directly via `Branch.nodeCount` and
   *   `Branch.node(hint)` (bypassing `ContentListFacade` and `ListIterator` allocations):
   *     `hint >= 0 && hint < size && (adjustedChildAt(p, hint) eq node)`
   * - Because each child `Node` instance (`Element`, `Text`, `Comment`, `ProcessingInstruction`) has unique object
   *   identity (`eq`) within its parent's `_internalContent` `ArrayList` (and attributes have unique identity/`QName`
   *   in `_attributes`), this `O(1)` check can never return a false positive under any sequence of insertions,
   *   deletions, reorderings, detachments, or moves to another parent — with zero `modCount` bookkeeping and zero
   *   extra fields on `org.orbeon.dom.Node`.
   * - If a mutation before `node` shifted its index, verification misses and `findChildIndex` searches outward from
   *   `hint` (`hint + 1`, `hint - 1`, `hint + 2`, `hint - 2`, ...), self-healing `siblingIndexHint` in `O(|delta|)`
   *   (`O(1)` for single inserts/deletes, `O(N)` worst-case) and restoring `O(1)` hits for subsequent comparisons.
   * - `ChildEnumeration` and `AttributeEnumeration` pre-seed `siblingIndexHint` while iterating by index so wrappers
   *   produced by axis steps hit the `O(1)` fast path even on their very first `getSiblingPosition` call.
   */
  private[saxon] var siblingIndexHint: Int = -1

  override def getConfiguration: Configuration = docWrapper.getConfiguration

  protected def makeWrapper(
    node       : dom.Node,
    docWrapper : DocumentWrapper,
    parent     : NodeWrapper
  ): NodeWrapper =
    ConcreteNodeWrapper.makeWrapper(node, docWrapper, parent)

  // From `AbstractNodeWrapper`
  def getNextSibling: NodeWrapper =
    iterateSiblings(AnyNodeTest.getInstance, forwards = true).next().asInstanceOf[NodeWrapper]

  def getPreviousSibling: NodeWrapper =
    iterateSiblings(AnyNodeTest.getInstance, forwards = false).next().asInstanceOf[NodeWrapper]

  def getFirstChild: NodeWrapper =
    iterateChildren(AnyNodeTest.getInstance).next().asInstanceOf[NodeWrapper]

//  def getSuccessorElement2(anchor: NodeWrapper, uri: String, local: String): NodeWrapper = {
//
//    val stop = if (anchor eq null) null else anchor.node
//
//    var next = node
//
//    node.
//
//  }

  def getSuccessorElement(anchor: NodeWrapper, uri: String, local: String): NodeWrapper = {

    val stop = if (anchor eq null) null else anchor.node
    var next = node

    do next = getSuccessorNode(next, stop)
    while (
      (next ne null) &&
      ! (
        next.isInstanceOf[dom.Element]           &&
        (local == null || local == next.getName) &&
        (uri   == null || uri   == next.asInstanceOf[dom.Element].getNamespaceURI)
      )
    )

    if (next eq null)
      null
    else
      makeWrapper(next, docWrapper, null)
  }

  private def getSuccessorNode(start: dom.Node, anchor: dom.Node): dom.Node = {

//    val firstChild = getFirstChild
//    if (firstChild ne null)
//      return firstChild
//
//    // Don't go past of the root of the subtree specifed by `anchor`
//    if ((anchor ne null) && (start eq anchor))
//      return null
//
//    var p: dom.Node = start
//    while (true) {
//      val s = p.getNextSibling
//      if (s ne null)
//        return s
//      p = p.getParent
//      if ((p eq null) || ((anchor ne null) && (start eq anchor))) {
//        return null
//      }
//    }
//    null
    throw new NotImplementedError("getSuccessorNode")
  }

  // From `VirtualNode`
  def getUnderlyingNode: dom.Node = node

  // New implementation

  // 2021-05-03: We noticed that doing a pattern match with JavaScript is costly.
  def getNodeKind: Int = node.getType

  override def equals(other: Any): Boolean =
    other match {
      case node: NodeWrapper => isSameNodeInfo(node)
      case _ => false
    }

  override def hashCode: Int = node.hashCode

  override def isSameNodeInfo(other: om.NodeInfo): Boolean =
    other match {
      case otherWrapper: NodeWrapper =>
        node match {
          case ns: dom.Namespace =>
            otherWrapper.node match {
              case otherNamespace: dom.Namespace =>
                // `Namespace` doesn't have a parent, but when `Namespace` is wrapped within `NodeWrapper`
                // a parent is set on the wrapper, so we can compare the parents' identity.
                ns.prefix == otherNamespace.prefix && getParent.isSameNodeInfo(otherWrapper.getParent)
              case _ => false
            }
          case _ =>
            node eq otherWrapper.node
        }
      case _ => false
    }

  def getLocalPart: String = node match {
    case _: dom.Element | _: dom.Attribute              => node.getName
    case _: dom.Text | _: dom.Comment | _: dom.Document => ""
    case n: dom.ProcessingInstruction                   => n.getTarget
    case n: dom.Namespace                               => n.prefix
    case _                                              => null
  }

  def getURI: String = node match {
    case elem: dom.Element  => elem.getNamespaceURI
    case att: dom.Attribute => att.getNamespaceURI
    case _                  => ""
  }

  def getPrefix: String = node match {
    case elem: dom.Element  => elem.getNamespacePrefix
    case att: dom.Attribute => att.getNamespacePrefix
    case _                  => ""
  }

  def getSiblingPosition: Int =
    getNodeKind match {
      case Type.ELEMENT | Type.TEXT | Type.COMMENT | Type.PROCESSING_INSTRUCTION =>
        findChildIndex(getParent)
      case Type.ATTRIBUTE =>
        findAttributeIndex(getParent)
      case Type.NAMESPACE =>
        getSiblingPositionForIterator(getParent.iterateAxis(om.AxisInfo.NAMESPACE))
      case Type.DOCUMENT =>
        0
      case _ =>
        // Should probably not happen, right?
        0
    }

  override def getDisplayName: String = node match {
    case n: dom.Element                                  => n.getQualifiedName
    case n: dom.Attribute                                => n.getQualifiedName
    case _: dom.ProcessingInstruction | _: dom.Namespace => getLocalPart
    case _                                               => ""
  }

  def iterateAttributes(nodeTest: Predicate[? >: om.NodeInfo]): AxisIterator = {
    var iter: AxisIterator = new AttributeEnumeration(this)
    if (nodeTest != AnyNodeTest.getInstance)
      iter = new Navigator.AxisFilter(iter, nodeTest)
    iter
  }

  def iterateChildren(nodeTest: Predicate[? >: om.NodeInfo]): AxisIterator = {
    val elementOnly = isElementOnly(nodeTest)
    var iter: AxisIterator =
      new Navigator.EmptyTextFilter(new ChildEnumeration(this, downwards = true, forwards = true, elementsOnly = elementOnly))
    if (nodeTest != AnyNodeTest.getInstance)
      iter = new Navigator.AxisFilter(iter, nodeTest)
    iter
  }

  def iterateSiblings(nodeTest: Predicate[? >: om.NodeInfo], forwards: Boolean): AxisIterator = {
    val elementOnly = isElementOnly(nodeTest)
    var iter: AxisIterator =
      new Navigator.EmptyTextFilter(new ChildEnumeration(this, downwards = false, forwards = forwards, elementsOnly = elementOnly))
    if (nodeTest != AnyNodeTest.getInstance)
      iter = new Navigator.AxisFilter(iter, nodeTest)
    iter
  }

  override def hasChildNodes: Boolean =
    node match {
      case _: dom.Document   => true
      case elem: dom.Element => elem.regularNodeIterator.nonEmpty
      case _                 => false
    }

  private def isElementOnly(nodeTest: Predicate[? >: om.NodeInfo]): Boolean =
    nodeTest.isInstanceOf[NodeTest] && nodeTest.asInstanceOf[NodeTest].getUType == UType.ELEMENT

  // Use generic way
  def compareOrder(other: om.NodeInfo): Int =
    Navigator.compareOrder(this, other.asInstanceOf[SiblingCountingNode])

  // NOTE: Could directly call `attributeValue` on element, but we need to pass the URI/localname.
  // So instead we do like in `DOMNodeWrapper`.
  override def getAttributeValue(uri: String, local: String): String = {
    val test = new NameTest(Type.ATTRIBUTE, uri, local, getNamePool)
    val iterator = iterateAxis(AxisInfo.ATTRIBUTE, test)
    val attribute = iterator.next()
    if (attribute == null)
      null
    else
      attribute.getStringValue
  }

  def generateId(buffer: FastStringBuffer): Unit =
    Navigator.appendSequentialKey(this, buffer, addDocNr = true)

  // ORBEON: This doesn't appear to be used by Saxon XPath
  override def getDeclaredNamespaces(buffer: Array[om.NamespaceBinding]): Array[om.NamespaceBinding] =
    throw new NotImplementedError("getDeclaredNamespaces")

  override def getAllNamespaces: om.NamespaceMap =
    node match {
      case elem: dom.Element =>
        val namespaces = elem.allInScopeNamespacesAsStrings
        if (namespaces.isEmpty) {
          om.NamespaceMap.emptyMap
        } else {
          val namespaceMap = new om.NamespaceMap
          namespaces foreach {
            case (prefix, uri) => namespaceMap.put(prefix, uri)
          }
          namespaceMap
        }
      case _ => null
    }

  def getStringValueCS: CharSequence = node.getStringValue

  override def getRoot: om.NodeInfo = docWrapper

  final private class AttributeEnumeration private[saxon](val start: NodeWrapper)
    extends AxisIterator with LookaheadIterator {

    private val elem     = start.node.asInstanceOf[dom.Element]
    private val attCount = elem.attributeCount
    private var ix       = 0

    def next(): om.NodeInfo =
      if (ix < attCount) {
        val idx = ix
        ix += 1
        val w = makeWrapper(elem.attribute(idx), docWrapper, start)
        w.siblingIndexHint = idx
        w
      } else {
        null
      }

    def hasNext: Boolean =
      ix < attCount
  }

  /**
   * The class ChildEnumeration handles not only the child axis, but also the
   * following-sibling and preceding-sibling axes. It can also iterate the children
   * of the start node in reverse order, something that is needed to support the
   * preceding and preceding-or-ancestor axes (the latter being used by xsl:number)
   */
  private class ChildEnumeration(
    val start        : NodeWrapper,
    val downwards    : Boolean, // iterate children of start node (not siblings)
    val forwards     : Boolean, // iterate in document order (not reverse order)
    val elementsOnly : Boolean // xxx TODO filter?
  ) extends AxisIterator
      with LookaheadIterator {

    private val commonParent =
      if (downwards)
        start
      else
        start.getParent

    private val childCount =
      if (commonParent ne null) adjustedChildCount(commonParent) else 0

    private var nextIndex =
      if (downwards) {
        if (forwards) 0 else childCount - 1
      } else {
        val startIx = start.getSiblingPosition
        if (forwards) startIx + 1 else startIx - 1
      }

    private var current: om.NodeInfo = null

    // Initial advance
    advance()

    def advance(): Unit = {
      val step  = if (forwards) 1 else -1
      var found = false
      while (! found && nextIndex >= 0 && nextIndex < childCount) {
        val idx       = nextIndex
        nextIndex    += step
        val nextChild = adjustedChildAt(commonParent, idx)
        if (! nextChild.isInstanceOf[dom.Namespace]) {
          val w = makeWrapper(nextChild, docWrapper, commonParent)
          w.siblingIndexHint = idx
          current = w
          found = true
        }
      }
      if (! found)
        current = null
    }

    def next(): om.NodeInfo = {
      val r = current
      advance()
      r
    }

    def hasNext: Boolean =
      current ne null
  }

  def getParent: NodeWrapper = {
    node match {
      case elem: dom.Element =>
        val liveParent: dom.Branch = {
          val p = elem.getParent
          if (p ne null)
            p
          else if (elem.isRootElement)
            elem.getDocument
          else
            null
        }
        if (liveParent eq null)
          parent = null
        else if ((parent eq null) || (parent.node ne liveParent))
          parent = makeWrapper(liveParent, docWrapper, null)

      case _: dom.Text | _: dom.Comment | _: dom.ProcessingInstruction =>
        val p = node.getParent
        if (p ne null) {
          if ((parent eq null) || (parent.node ne p))
            parent = makeWrapper(p, docWrapper, null)
        } else if ((parent ne null) && parent.node.isInstanceOf[dom.Document]) {
          if (! parent.node.asInstanceOf[dom.Document].jContent.contains(node))
            parent = null
        } else if ((docWrapper ne null) && docWrapper.doc.jContent.contains(node)) {
          parent = docWrapper
        } else {
          parent = null
        }

      case _: dom.Attribute =>
        val p = node.getParent
        if (p eq null)
          parent = null
        else if ((parent eq null) || (parent.node ne p))
          parent = makeWrapper(p, docWrapper, null)

      case _: dom.Document =>
        parent = null

      case _: dom.Namespace =>
        if (parent eq null)
          throw new UnsupportedOperationException("Cannot find parent of a Namespace node")

      case _ =>
        throw new IllegalStateException
    }
    parent
  }

  private def adjustedChildCount(p: NodeWrapper): Int =
    p.node match {
      case document: dom.Document =>
        // Workaround for an Orbeon DOM quirk where `document.jContent` could be empty while `getRootElement` is non-null.
        // 2020-08-31: Confirming that removing this check causes tests to fail.
        val count = document.nodeCount
        if (count == 0 && (document.getRootElement ne null)) 1 else count
      case element: dom.Element =>
        element.nodeCount // NOTE: content may contain `Namespace` nodes
      case _ =>
        0
    }

  private def adjustedChildAt(p: NodeWrapper, index: Int): dom.Node =
    p.node match {
      case document: dom.Document =>
        if (document.nodeCount == 0) {
          val root = document.getRootElement
          if ((root ne null) && index == 0) root else null
        } else {
          document.node(index)
        }
      case element: dom.Element =>
        element.node(index)
      case _ =>
        null
    }

  private def findChildIndex(p: NodeWrapper): Int = {
    if (p eq null)
      throw new IllegalStateException("DOM node not linked to parent node")

    val size = adjustedChildCount(p)
    val hint = siblingIndexHint

    if (hint >= 0 && hint < size && (adjustedChildAt(p, hint) eq node))
      return hint

    if (hint >= 0 && size > 0) {
      val center = if (hint < size) hint else size - 1
      if (center != hint && (adjustedChildAt(p, center) eq node)) {
        siblingIndexHint = center
        return center
      }
      var offset = 1
      while (center - offset >= 0 || center + offset < size) {
        val right = center + offset
        if (right < size && (adjustedChildAt(p, right) eq node)) {
          siblingIndexHint = right
          return right
        }
        val left = center - offset
        if (left >= 0 && (adjustedChildAt(p, left) eq node)) {
          siblingIndexHint = left
          return left
        }
        offset += 1
      }
    } else {
      var ix = 0
      while (ix < size) {
        if (adjustedChildAt(p, ix) eq node) {
          siblingIndexHint = ix
          return ix
        }
        ix += 1
      }
    }

    throw new IllegalStateException("DOM node not linked to parent node")
  }

  private def findAttributeIndex(p: NodeWrapper): Int = {
    if (p eq null)
      throw new IllegalStateException("DOM node not linked to parent node")

    val elem = p.node.asInstanceOf[dom.Element]
    val size = elem.attributeCount
    val hint = siblingIndexHint

    if (hint >= 0 && hint < size) {
      val candidate = elem.attribute(hint)
      if ((candidate eq node) || ((candidate ne null) && candidate.getQName == node.asInstanceOf[dom.Attribute].getQName))
        return hint
    }

    val targetQName = node.asInstanceOf[dom.Attribute].getQName
    var ix = 0
    while (ix < size) {
      val candidate = elem.attribute(ix)
      if ((candidate eq node) || ((candidate ne null) && candidate.getQName == targetQName)) {
        siblingIndexHint = ix
        return ix
      }
      ix += 1
    }

    throw new IllegalStateException("DOM node not linked to parent node")
  }

  private def getSiblingPositionForIterator(iter: AxisIterator): Int = {
    var ix = 0
    while (true) {
      val n = iter.next()
      if (n eq null)
        throw new IllegalStateException("DOM node not linked to parent node")
      if (n.isSameNodeInfo(this))
        return ix
      ix += 1
    }
    throw new IllegalStateException("DOM node not linked to parent node")
  }
}