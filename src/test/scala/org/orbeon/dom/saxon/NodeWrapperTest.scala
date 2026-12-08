/**
  * Copyright (C) 2018 Orbeon, Inc.
  *
  * This program is free software; you can redistribute it and/or modify it under the terms of the
  * GNU Lesser General Public License as published by the Free Software Foundation; either version
  *  2.1 of the License, or (at your option) any later version.
  *
  * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  * See the GNU Lesser General Public License for more details.
  *
  * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
  */
package org.orbeon.dom.saxon

import org.orbeon.dom
import org.orbeon.dom.Namespace
import org.orbeon.oxf.util.XPath
import org.orbeon.saxon.om.{Axis, SiblingCountingNode}
import org.scalatest.funspec.AnyFunSpec

class NodeWrapperTest extends AnyFunSpec {

  val XS = Namespace("xs", "http://www.w3.org/2001/XMLSchema")
  val XF = Namespace("xf", "http://www.w3.org/2002/xforms")

  describe("Sibling position") {

    val doc = dom.Document("root")

    val rootElem = doc.getRootElement

    rootElem.add(XS)
    rootElem.add(XF)

    import org.orbeon.oxf.util.CoreUtils.*

    val text1  = dom.Text("before")          |!> rootElem.add
    val child1 = dom.Element("elem1")        |!> rootElem.add
    val text2  = dom.Text("between")         |!> rootElem.add
    val child2 = dom.Element("elem2")        |!> rootElem.add
    val text3  = dom.Text("after")           |!> rootElem.add

    val att1   = dom.Attribute("att1", "v1") |!> child1.add
    val att2   = dom.Attribute("att2", "v2") |!> child1.add

    val att3   = dom.Attribute("att3", "v3") |!> child2.add
    val att4   = dom.Attribute("att4", "v4") |!> child2.add

    val expected = List(
      (doc     , 0),
      (rootElem, 0),

      (text1   , 2),
      (child1  , 3), // 2 namespace nodes before (BAD!)
      (text2   , 4),
      (child2  , 5),
      (text3   , 6),

      (att1    , 0),
      (att2    , 1),

      (att3    , 0),
      (att4    , 1)
    )

    val docWrapper = new DocumentWrapper(doc, null, XPath.GlobalConfiguration)

    for (((node, expected), index) <- expected.zipWithIndex)
      it(s"for index $index") {
        assert(docWrapper.wrap(node).asInstanceOf[SiblingCountingNode].getSiblingPosition === expected)
      }
  }

  describe("Self-verifying sibling index hint across DOM mutations") {

    it("must keep sibling positions and document order accurate when wrappers outlive insertions, deletions, and reorderings") {
      val doc        = dom.Document("root")
      val root       = doc.getRootElement
      val a          = dom.Element("a")
      val b          = dom.Element("b")
      val c          = dom.Element("c")
      root.add(a)
      root.add(b)
      root.add(c)

      val docWrapper = new DocumentWrapper(doc, null, XPath.GlobalConfiguration)

      // Obtain wrappers via Axis.CHILD so `siblingIndexHint` is pre-seeded
      val rootW = docWrapper.wrap(root).asInstanceOf[NodeWrapper]
      val childIt = rootW.iterateAxis(Axis.CHILD)
      val aW = childIt.next().asInstanceOf[NodeWrapper]
      val bW = childIt.next().asInstanceOf[NodeWrapper]
      val cW = childIt.next().asInstanceOf[NodeWrapper]
      assert(childIt.next() === null)

      assert(aW.getSiblingPosition === 0)
      assert(bW.getSiblingPosition === 1)
      assert(cW.getSiblingPosition === 2)
      assert(aW.compareOrder(cW) < 0)

      // 1. Insert new node at index 0 -> shifts all existing live wrappers by +1
      val pre = dom.Element("pre")
      root.jContent.add(0, pre)
      val preW = docWrapper.wrap(pre).asInstanceOf[NodeWrapper]

      assert(preW.getSiblingPosition === 0)
      assert(aW.getSiblingPosition   === 1)
      assert(bW.getSiblingPosition   === 2)
      assert(cW.getSiblingPosition   === 3)
      assert(preW.compareOrder(aW) < 0)

      // 2. Append node at the end -> existing hints remain valid in O(1)
      val post = dom.Element("post")
      root.add(post)
      val postW = docWrapper.wrap(post).asInstanceOf[NodeWrapper]

      assert(aW.getSiblingPosition    === 1)
      assert(cW.getSiblingPosition    === 3)
      assert(postW.getSiblingPosition === 4)

      // 3. Delete preceding nodes (`pre` and `b`) -> `postW`'s old hint (4) is now >= size (3) and must self-heal
      root.remove(pre)
      root.remove(b)

      assert(aW.getSiblingPosition    === 0)
      assert(cW.getSiblingPosition    === 1)
      assert(postW.getSiblingPosition === 2)
      assert(aW.compareOrder(cW) < 0)
      assert(cW.compareOrder(postW) < 0)

      // 4. Reorder: detach `post` from end and re-insert at index 0 while keeping `postW` alive
      post.detach()
      root.jContent.add(0, post)

      assert(postW.getSiblingPosition === 0)
      assert(aW.getSiblingPosition    === 1)
      assert(cW.getSiblingPosition    === 2)
      assert(postW.compareOrder(aW) < 0)

      // Check sibling axes from mutated wrappers
      val followingIt = postW.iterateAxis(Axis.FOLLOWING_SIBLING)
      assert((followingIt.next().asInstanceOf[NodeWrapper].node eq a))
      assert((followingIt.next().asInstanceOf[NodeWrapper].node eq c))
      assert(followingIt.next() === null)

      val precedingIt = cW.iterateAxis(Axis.PRECEDING_SIBLING)
      assert((precedingIt.next().asInstanceOf[NodeWrapper].node eq a))
      assert((precedingIt.next().asInstanceOf[NodeWrapper].node eq post))
      assert(precedingIt.next() === null)
    }

    it("must update parent and sibling position when a wrapped node is moved to another parent or detached") {
      val doc  = dom.Document("root")
      val root = doc.getRootElement
      val p1   = dom.Element("p1")
      val p2   = dom.Element("p2")
      val x    = dom.Element("x")
      val y    = dom.Element("y")
      val z    = dom.Element("z")

      root.add(p1)
      root.add(p2)
      p1.add(x)
      p1.add(y)
      p2.add(z)

      val docWrapper = new DocumentWrapper(doc, null, XPath.GlobalConfiguration)
      val yW = docWrapper.wrap(y).asInstanceOf[NodeWrapper]
      val zW = docWrapper.wrap(z).asInstanceOf[NodeWrapper]

      // Force parent + siblingIndexHint caching while `y` is under `p1` at index 1
      assert(yW.getParent.node eq p1)
      assert(yW.getSiblingPosition === 1)
      assert(yW.compareOrder(zW) < 0)

      // Move `y` from `p1` to the end of `p2` (after `z`)
      y.detach()
      p2.add(y)

      assert(yW.getParent.node eq p2)
      assert(yW.getSiblingPosition === 1)
      assert(zW.compareOrder(yW) < 0)

      // Move `y` to index 0 of `p2` (before `z`)
      y.detach()
      p2.jContent.add(0, y)

      assert(yW.getParent.node eq p2)
      assert(yW.getSiblingPosition === 0)
      assert(zW.getSiblingPosition === 1)
      assert(yW.compareOrder(zW) < 0)

      // Finally detach `y` completely
      y.detach()
      assert(yW.getParent === null)
      intercept[IllegalStateException] {
        yW.getSiblingPosition
      }
    }

    it("must keep attribute sibling positions accurate across attribute removals and detached attributes") {
      val doc  = dom.Document("root")
      val elem = doc.getRootElement
      val a1   = dom.Attribute("a1", "1")
      val a2   = dom.Attribute("a2", "2")
      val a3   = dom.Attribute("a3", "3")
      elem.add(a1)
      elem.add(a2)
      elem.add(a3)

      val docWrapper = new DocumentWrapper(doc, null, XPath.GlobalConfiguration)
      val elemW = docWrapper.wrap(elem).asInstanceOf[NodeWrapper]
      val attIt = elemW.iterateAxis(Axis.ATTRIBUTE)
      val a1W = attIt.next().asInstanceOf[NodeWrapper]
      val a2W = attIt.next().asInstanceOf[NodeWrapper]
      val a3W = attIt.next().asInstanceOf[NodeWrapper]

      assert(a1W.getSiblingPosition === 0)
      assert(a2W.getSiblingPosition === 1)
      assert(a3W.getSiblingPosition === 2)

      // Remove `a1` -> `a2W` and `a3W` shift down by 1
      elem.remove(a1)
      assert(a2W.getSiblingPosition === 0)
      assert(a3W.getSiblingPosition === 1)
      assert(a1W.getParent === null)
      intercept[IllegalStateException] {
        a1W.getSiblingPosition
      }
    }

    it("must handle top-level comments and processing instructions on Document across mutations") {
      val doc     = dom.Document()
      val comment = dom.Comment("c1")
      val pi      = dom.ProcessingInstruction("target", "data")
      val root    = dom.Element("root")
      doc.add(comment)
      doc.add(pi)
      doc.add(root)

      val docWrapper = new DocumentWrapper(doc, null, XPath.GlobalConfiguration)
      val childIt    = docWrapper.iterateAxis(Axis.CHILD)
      val commentW   = childIt.next().asInstanceOf[NodeWrapper]
      val piW        = childIt.next().asInstanceOf[NodeWrapper]
      val rootW      = childIt.next().asInstanceOf[NodeWrapper]

      assert(commentW.getParent eq docWrapper)
      assert(commentW.getSiblingPosition === 0)
      assert(piW.getSiblingPosition      === 1)
      assert(rootW.getSiblingPosition    === 2)

      doc.remove(comment)
      assert(piW.getSiblingPosition   === 0)
      assert(rootW.getSiblingPosition === 1)
      assert(commentW.getParent === null)
      intercept[IllegalStateException] {
        commentW.getSiblingPosition
      }
    }
  }
}
