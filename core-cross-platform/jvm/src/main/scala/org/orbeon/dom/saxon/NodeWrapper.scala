package org.orbeon.dom.saxon

import org.orbeon.dom.*
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.saxon.Configuration
import org.orbeon.saxon.`type`.Type
import org.orbeon.saxon.event.Receiver
import org.orbeon.saxon.om.*
import org.orbeon.saxon.pattern.{AnyNodeTest, NodeTest}
import org.orbeon.saxon.value.{AtomicValue, StringValue, UntypedAtomicValue, Value}

/**
 * A node in the XML parse tree representing an XML element, character content, or attribute.
 * This is the implementation of the NodeInfo interface used as a wrapper for Orbeon DOM nodes.
 *
 * History: this started life as the NodeWrapper for JDOM nodes; it was then modified by the
 * Orbeon team to act as a wrapper for DOM4J nodes, and was shipped with the Orbeon product;
 * it has now been absorbed back into Saxon. And it is now back to its own life.
 *
 * And now it's again it's own thing for the Orbeon DOM. -Erik
 *
 *
 * @author Michael H. Kay
 * @author Orbeon
 */
private object NodeWrapper {

  def makeWrapperImpl(node: Node, docWrapper: DocumentWrapper, parent: NodeWrapper): NodeWrapper =
    node match {
      case _: Document => docWrapper
      case _           => new NodeWrapper(node, parent) |!> (_.docWrapper = docWrapper)
    }

  def getStringValue(node: Node): String =
    node.getStringValue
}

/**
 * This constructor is protected: nodes should be created using the wrap
 * factory method on the DocumentWrapper class
 *
 * @param node   The node to be wrapped
 * @param parent The NodeWrapper that wraps the parent of this node
 */
class NodeWrapper protected (
  val node   : Node,
  var parent : NodeWrapper // `null` means unknown OR detached
) extends NodeInfo
     with VirtualNode
     with SiblingCountingNode {

  protected var docWrapper: DocumentWrapper = null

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
   *   and degraded Saxon's `DocumentOrderIterator` quicksort (`O(N log N)` comparisons via `GlobalOrderComparer` ->
   *   `Navigator.compareOrder` -> `getSiblingPosition`) to `O(N^2 log N)`, making `ContentListFacade.get` /
   *   `getSiblingPosition` a top CPU hotspot on large forms.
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
   *   extra fields on `org.orbeon.dom.Node`. It is also safe under concurrent reads of shared read-only DOMs because
   *   `Int` reads/writes are atomic and every reader verifies `eq node` before returning `hint`.
   * - If a mutation before `node` shifted its index, verification misses and `findChildIndex` searches outward from
   *   `hint` (`hint + 1`, `hint - 1`, `hint + 2`, `hint - 2`, ...), self-healing `siblingIndexHint` in `O(|delta|)`
   *   (`O(1)` for single inserts/deletes, `O(N)` worst-case) and restoring `O(1)` hits for subsequent comparisons.
   * - `ChildEnumeration` and `AttributeEnumeration` pre-seed `siblingIndexHint` while iterating by index so wrappers
   *   produced by axis steps hit the `O(1)` fast path even on their very first `getSiblingPosition` call.
   */
  private[saxon] var siblingIndexHint: Int = -1

  /**
   * Factory method to wrap a node with a wrapper that implements the Saxon
   * NodeInfo interface.
   *
   * @param node       The node
   * @param docWrapper The wrapper for the Document containing this node
   * @return The new wrapper for the supplied node
   */
  protected def makeWrapper(node: Node, docWrapper: DocumentWrapper): NodeWrapper =
    makeWrapper(node, docWrapper, null)

  /**
   * Factory method to wrap a node with a wrapper that implements the Saxon
   * NodeInfo interface.
   *
   * @param node       The node
   * @param docWrapper The wrapper for the Document containing this node
   * @param parent     The wrapper for the parent of the node
   * @return The new wrapper for the supplied node
   */
  protected def makeWrapper(
    node       : Node,
    docWrapper : DocumentWrapper,
    parent     : NodeWrapper
  ): NodeWrapper = NodeWrapper.makeWrapperImpl(node, docWrapper, parent)

  def getUnderlyingNode: Node = node

  def getNamePool: NamePool = docWrapper.getNamePool

  // ORBEON: Should profile to see whether this is called often compared with the previous
  // implementation where the node type was directly stored into each underlying node.
  // Try to go from most frequently used to least
  def getNodeKind: Int =
    node match {
      case _: Element               => Type.ELEMENT
      case _: Attribute             => Type.ATTRIBUTE
      case _: Text                  => Type.TEXT
      case _: Document              => Type.DOCUMENT
      case _: Comment               => Type.COMMENT
      case _: ProcessingInstruction => Type.PROCESSING_INSTRUCTION
      case _: Namespace             => Type.NAMESPACE
      case _                        => throw new IllegalStateException
    }

  def getTypedValue: SequenceIterator = SingletonIterator.makeIterator(atomize.asInstanceOf[AtomicValue])

  def atomize: Value =
    node match {
      case _: Comment | _: ProcessingInstruction => new StringValue(getStringValueCS)
      case _                                     => new UntypedAtomicValue(getStringValueCS)
    }

  // UNTYPED or UNTYPED_ATOMIC
  def getTypeAnnotation: Int =
    node match {
      case _: Attribute => StandardNames.XS_UNTYPED_ATOMIC
      case _            => StandardNames.XS_UNTYPED
    }

  def getSystemId: String = docWrapper.baseURI

  def setSystemId(uri: String): Unit =
    docWrapper.baseURI = uri

  // In this model, base URIs are held only an the document level. We don't currently take any account of xml:base attributes.
  def getBaseURI: String = {

    if (node.isInstanceOf[Namespace])
      return null

    var n = this
    if (! node.isInstanceOf[Element])
      n = n.getParent

    // Look for an `xml:base` attribute
    while (n ne null) {
      val xmlbase = n.getAttributeValue(StandardNames.XML_BASE)
      if (xmlbase ne null)
        return xmlbase
      n = n.getParent
    }
    // if not found, return the base URI of the document node
    docWrapper.baseURI
  }

  def getLineNumber: Int = -1
  def getColumnNumber: Int = -1
  def compareOrder(other: NodeInfo): Int = Navigator.compareOrder(this, other.asInstanceOf[SiblingCountingNode])
  def getStringValue: String = NodeWrapper.getStringValue(node)
  def getStringValueCS: String = NodeWrapper.getStringValue(node)

  def getNameCode: Int = getNodeKind match {
    case Type.ELEMENT | Type.ATTRIBUTE | Type.PROCESSING_INSTRUCTION | Type.NAMESPACE =>
      docWrapper.getNamePool.allocate(getPrefix, getURI, getLocalPart)
    case _ =>
      -1
  }

  def getFingerprint: Int = getNameCode & 0xfffff

  def getLocalPart: String = node match {
    case _: Element | _: Attribute          => node.getName
    case _: Text | _: Comment | _: Document => ""
    case n: ProcessingInstruction           => n.getTarget
    case n: Namespace                       => n.prefix
    case _                                  => null
  }

  def getPrefix: String = node match {
    case elem: Element  => elem.getNamespacePrefix
    case att: Attribute => att.getNamespacePrefix
    case _              => ""
  }

  def getURI: String = node match {
    case elem: Element  => elem.getNamespaceURI
    case att: Attribute => att.getNamespaceURI
    case _              => ""
  }

  def getDisplayName: String = node match {
    case n: Element                              => n.getQualifiedName
    case n: Attribute                            => n.getQualifiedName
    case _: ProcessingInstruction | _: Namespace => getLocalPart
    case _                                       => ""
  }

  def getParent: NodeWrapper = {
    node match {
      case elem: Element =>
        val liveParent: Branch = {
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
          parent = makeWrapper(liveParent, docWrapper)

      case _: Text | _: Comment | _: ProcessingInstruction =>
        val p = node.getParent
        if (p ne null) {
          if ((parent eq null) || (parent.node ne p))
            parent = makeWrapper(p, docWrapper)
        } else if ((parent ne null) && parent.node.isInstanceOf[Document]) {
          // Top-level Comment/PI (or RTF Text) under Document: `WithParent.getParent` is null on the DOM node,
          // so keep `parent` pointing to `docWrapper` as long as the node is still in the Document's content list.
          if (! parent.node.asInstanceOf[Document].jContent.contains(node))
            parent = null
        } else if ((docWrapper ne null) && docWrapper.doc.jContent.contains(node)) {
          parent = docWrapper
        } else {
          parent = null
        }

      case _: Attribute =>
        val p = node.getParent
        if (p eq null)
          parent = null
        else if ((parent eq null) || (parent.node ne p))
          parent = makeWrapper(p, docWrapper)

      case _: Document =>
        parent = null

      case _: Namespace =>
        // `Namespace` nodes don't carry a parent reference in `org.orbeon.dom`; `NamespaceEnumeration` sets
        // `parent` on the wrapper when enumerating the `namespace::` axis.
        if (parent eq null)
          throw new UnsupportedOperationException("Cannot find parent of a Namespace node")

      case _ =>
        throw new IllegalStateException
    }
    parent
  }

  private def getSiblingPositionForIterator(iter: AxisIterator): Int = {
    var ix = 0
    while (true) {
      val n = iter.next.asInstanceOf[NodeInfo]
      if (n eq null)
        throw new IllegalStateException("DOM node not linked to parent node")
      if (n.isSameNodeInfo(this))
        return ix
      ix += 1
    }
    throw new IllegalStateException("DOM node not linked to parent node")
  }

  private def adjustedChildCount(p: NodeWrapper): Int =
    p.node match {
      case document: Document =>
        // Workaround for an Orbeon DOM quirk where `document.jContent` could be empty while `getRootElement` is non-null.
        // 2020-08-31: Confirming that removing this check causes tests to fail.
        val count = document.nodeCount
        if (count == 0 && (document.getRootElement ne null)) 1 else count
      case element: Element =>
        element.nodeCount // NOTE: content may contain `Namespace` nodes
      case _ =>
        0
    }

  private def adjustedChildAt(p: NodeWrapper, index: Int): Node =
    p.node match {
      case document: Document =>
        if (document.nodeCount == 0) {
          val root = document.getRootElement
          if ((root ne null) && index == 0) root else null
        } else {
          document.node(index)
        }
      case element: Element =>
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

    val elem = p.node.asInstanceOf[Element]
    val size = elem.attributeCount
    val hint = siblingIndexHint

    if (hint >= 0 && hint < size) {
      val candidate = elem.attribute(hint)
      if ((candidate eq node) || ((candidate ne null) && candidate.getQName == node.asInstanceOf[Attribute].getQName))
        return hint
    }

    val targetQName = node.asInstanceOf[Attribute].getQName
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

  // Get the index position of this node among its siblings (starting from 0)
  def getSiblingPosition: Int =
    getNodeKind match {
      case Type.ELEMENT | Type.TEXT | Type.COMMENT | Type.PROCESSING_INSTRUCTION =>
        findChildIndex(getParent)
      case Type.ATTRIBUTE =>
        findAttributeIndex(getParent)
      case Type.NAMESPACE =>
        getSiblingPositionForIterator(getParent.iterateAxis(Axis.NAMESPACE))
      case Type.DOCUMENT =>
        0
      case _ =>
        // Should probably not happen, right?
        0
    }

  def iterateAxis(axisNumber: Byte): AxisIterator = iterateAxis(axisNumber, AnyNodeTest.getInstance)

  def iterateAxis(axisNumber: Byte, nodeTest: NodeTest): AxisIterator = {
    val nodeKind = getNodeKind
    axisNumber match {
      case Axis.ANCESTOR =>
        if (nodeKind == Type.DOCUMENT)
          EmptyIterator.getInstance
        else
          new Navigator.AxisFilter(new Navigator.AncestorEnumeration(this, false), nodeTest)
      case Axis.ANCESTOR_OR_SELF =>
        if (nodeKind == Type.DOCUMENT)
          Navigator.filteredSingleton(this, nodeTest)
        else
          new Navigator.AxisFilter(new Navigator.AncestorEnumeration(this, true), nodeTest)
      case Axis.ATTRIBUTE =>
        if (nodeKind != Type.ELEMENT)
          EmptyIterator.getInstance
        else
          new Navigator.AxisFilter(new AttributeEnumeration(this), nodeTest)
      case Axis.CHILD =>
        if (hasChildNodes)
          new Navigator.AxisFilter(new ChildEnumeration(this, true, true), nodeTest)
        else
          EmptyIterator.getInstance
      case Axis.DESCENDANT =>
        if (hasChildNodes)
          new Navigator.AxisFilter(new Navigator.DescendantEnumeration(this, false, true), nodeTest)
        else
          EmptyIterator.getInstance
      case Axis.DESCENDANT_OR_SELF =>
        new Navigator.AxisFilter(new Navigator.DescendantEnumeration(this, true, true), nodeTest)
      case Axis.FOLLOWING =>
        new Navigator.AxisFilter(new Navigator.FollowingEnumeration(this), nodeTest)
      case Axis.FOLLOWING_SIBLING =>
        nodeKind match {
          case Type.DOCUMENT | Type.ATTRIBUTE | Type.NAMESPACE =>
            EmptyIterator.getInstance
          case _ =>
            new Navigator.AxisFilter(new ChildEnumeration(this, false, true), nodeTest)
        }
      case Axis.NAMESPACE =>
        if (nodeKind != Type.ELEMENT)
          EmptyIterator.getInstance
        else
          new Navigator.AxisFilter(new NamespaceEnumeration(this), nodeTest)
      case Axis.PARENT =>
        Navigator.filteredSingleton(getParent, nodeTest)
      case Axis.PRECEDING =>
        new Navigator.AxisFilter(new Navigator.PrecedingEnumeration(this, false), nodeTest)
      case Axis.PRECEDING_SIBLING =>
        nodeKind match {
          case Type.DOCUMENT | Type.ATTRIBUTE | Type.NAMESPACE =>
            EmptyIterator.getInstance
          case _ =>
            new Navigator.AxisFilter(new ChildEnumeration(this, false, false), nodeTest)
        }
      case Axis.SELF =>
        Navigator.filteredSingleton(this, nodeTest)
      case Axis.PRECEDING_OR_ANCESTOR =>
        new Navigator.AxisFilter(new Navigator.PrecedingEnumeration(this, true), nodeTest)
      case _ =>
        throw new IllegalArgumentException("Unknown axis number " + axisNumber)
    }
  }

  def getAttributeValue(fingerprint: Int): String =
    node match {
      case elem: Element =>
        val list = elem.jAttributes.iterator
        val pool = docWrapper.getNamePool
        while (list.hasNext) {
          val att = list.next()
          val nameCode = pool.allocate(att.getNamespacePrefix, att.getNamespaceURI, att.getName)
          if (fingerprint == (nameCode & 0xfffff))
            return att.getValue
        }
        null
      case _ =>
        null
    }

  def getRoot: NodeInfo = docWrapper
  def getDocumentRoot: DocumentInfo = docWrapper

  def hasChildNodes: Boolean =
    node match {
      case _: Document   => true
      case elem: Element => elem.regularNodeIterator.nonEmpty
      case _             => false
    }

  def generateId(buffer: FastStringBuffer): Unit =
    Navigator.appendSequentialKey(this, buffer, true)

  // NOTE: We used to call getParent().getDocumentNumber(), but all other implementations use
  // docWrapper.getDocumentNumber() so we now harmonize with them.
  // This also has another benefit: if a node gets detached from its parent, and getParent() has not yet been
  // cached, getParent() can return null and getDocumentNumber() fails. By using docWrapper.getDocumentNumber()
  // we avoid this issue, although arguably 1) a detached node should not point back to a DocumentWrapper and 2)
  // one should not keep using a NodeInfo created to a node which is then detached.
  def getDocumentNumber: Int =
    docWrapper.getDocumentNumber

  def copy(out: Receiver, whichNamespaces: Int, copyAnnotations: Boolean, locationId: Int): Unit =
    Navigator.copy(this, out, docWrapper.getNamePool, whichNamespaces, copyAnnotations, locationId)

  def isId = false
  def isIdref = false
  def isNilled = false

  final private class AttributeEnumeration private[saxon](val start: NodeWrapper) extends Navigator.BaseEnumeration {

    private val elem     = start.node.asInstanceOf[Element]
    private val attCount = elem.attributeCount
    private var ix       = 0

    def advance(): Unit =
      if (ix < attCount) {
        val idx = ix
        ix += 1
        val w = makeWrapper(elem.attribute(idx), docWrapper, start)
        w.siblingIndexHint = idx
        current = w
      } else {
        current = null
      }

    def getAnother: SequenceIterator = new AttributeEnumeration(start)
  }

  final private class NamespaceEnumeration private[saxon](var start: NodeWrapper) extends Navigator.BaseEnumeration {

    private val namespaceIterator = start.node.asInstanceOf[Element].allInScopeNamespacesAsNodes.valuesIterator

    def advance(): Unit =
      if (namespaceIterator.hasNext)
        current = makeWrapper(namespaceIterator.next(), docWrapper, start)
      else
        current = null

    def getAnother: SequenceIterator = new NamespaceEnumeration(start)

    // NB: namespace nodes in the implementation do not support all
    // XPath functions, for example namespace nodes have no parent.
  }

  /**
   * The class ChildEnumeration handles not only the child axis, but also the
   * following-sibling and preceding-sibling axes. It can also iterate the children
   * of the start node in reverse order, something that is needed to support the
   * preceding and preceding-or-ancestor axes (the latter being used by xsl:number)
   */
  final private class ChildEnumeration private[saxon](
    val start     : NodeWrapper,
    val downwards : Boolean, // iterate children of start node (not siblings)
    val forwards  : Boolean  // iterate in document order (not reverse order)
  ) extends Navigator.BaseEnumeration {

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

    def advance(): Unit = {
      val step  = if (forwards) 1 else -1
      var found = false
      while (! found && nextIndex >= 0 && nextIndex < childCount) {
        val idx       = nextIndex
        nextIndex    += step
        val nextChild = adjustedChildAt(commonParent, idx)
        if (! nextChild.isInstanceOf[Namespace]) {
          val w = makeWrapper(nextChild, docWrapper, commonParent)
          w.siblingIndexHint = idx
          current = w
          found = true
        }
      }
      if (! found)
        current = null
    }

    def getAnother: SequenceIterator = new ChildEnumeration(start, downwards, forwards)
  }

  def isSameNodeInfo(other: NodeInfo): Boolean =
    other match {
      case otherWrapper: NodeWrapper =>
        node match {
          case ns: Namespace =>
            otherWrapper.node match {
              case otherNamespace: Namespace =>
                // `Namespace` doesn't have a parent, but when `Namespace` is wrapped within `NodeWrapper`
                // a parent is set on the wrapper, so we can compare the parents' identity.
                ns.prefix == otherNamespace.prefix && getParent.isSameNodeInfo(otherWrapper.getParent)
              case _ => false
            }
          case _ =>
            // This check that `this.node eq other.node`
            node eq otherWrapper.node
        }
      case _ => false
    }

  def getConfiguration: Configuration = docWrapper.getConfiguration

  /**
   * Get all namespace undeclarations and undeclarations defined on this element.
   *
   * @param buffer If this is non-null, and the result array fits in this buffer, then the result
   *               may overwrite the contents of this array, to avoid the cost of allocating a new array on the heap.
   * @return An array of integers representing the namespace declarations and undeclarations present on
   *         this element. For a node other than an element, return null. Otherwise, the returned array is a
   *         sequence of namespace codes, whose meaning may be interpreted by reference to the name pool. The
   *         top half word of each namespace code represents the prefix, the bottom half represents the URI.
   *         If the bottom half is zero, then this is a namespace undeclaration rather than a declaration.
   *         The XML namespace is never included in the list. If the supplied array is larger than required,
   *         then the first unused entry will be set to -1.
   *
   *         For a node other than an element, the method returns null.
   */
  // 2020-11-09: Mmh, this returns all in-scope namespaces. Not sure our implementation is correct. It's different with
  // Saxon 10.
  def getDeclaredNamespaces(buffer: Array[Int]): Array[Int] =
    node match {
      case elem: Element =>

        val nsIt = elem.declaredNamespacesIterator

        if (nsIt.isEmpty)
          NodeInfo.EMPTY_NAMESPACE_LIST
        else {

          val count = elem.declaredNamespacesIterator.size
          val result =
            if ((buffer eq null) || count > buffer.length)
              new Array[Int](count)
            else
              buffer
          val pool = getNamePool
          var n = 0
          while (nsIt.hasNext) {
            val namespace = nsIt.next()
            result(n) = pool.allocateNamespaceCode(namespace.prefix, namespace.uri)
            n += 1
          }
          if (count < result.length)
            result(count) = -1
          result
        }
      case _ => null
    }

  override def equals(other: Any): Boolean =
    other match {
      case node: NodeInfo => isSameNodeInfo(node)
      case _ => false
    }

  override def hashCode: Int = node.hashCode
}