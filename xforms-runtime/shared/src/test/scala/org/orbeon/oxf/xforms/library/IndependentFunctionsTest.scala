package org.orbeon.oxf.xforms.library

import org.orbeon.dom
import org.orbeon.dom.saxon.TypedDocumentWrapper
import org.orbeon.oxf.util.{IndentedLogger, LoggerFactory, StaticXPath, XPath}
import org.orbeon.oxf.xforms.model.InstanceData
import org.orbeon.oxf.xml.XMLConstants
import org.orbeon.saxon.om
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.XFormsNames
import org.orbeon.xml.NamespaceMapping
import org.scalatest.funspec.AnyFunSpecLike

import java.util as ju


class IndependentFunctionsTest extends AnyFunSpecLike {

  private implicit val logger: IndentedLogger =
    new IndentedLogger(LoggerFactory.createLogger(classOf[IndependentFunctionsTest]))

  private val Namespaces = NamespaceMapping(Map(
    "xs"  -> XMLConstants.XSD_URI,
    "xf"  -> XFormsNames.XFORMS_NAMESPACE_URI,
    "xxf" -> XFormsNames.XXFORMS_NAMESPACE_URI
  ))

  private def evalBoolean(expr: String, contextItemOpt: Option[om.Item]): Boolean = {
    val compiled = StaticXPath.compileExpression(
      xpathString      = expr,
      namespaceMapping = Namespaces,
      locationData     = null,
      functionLibrary  = TestFunctionLibrary.instance,
      avt              = false
    )
    val items: ju.List[om.Item] = contextItemOpt match {
      case Some(item) => ju.Collections.singletonList(item)
      case None       => ju.Collections.emptyList()
    }
    XPath.evaluateSingle(
      contextItems       = items,
      contextPosition    = if (items.isEmpty) 0 else 1,
      compiledExpression = compiled,
      functionContext    = null,
      variableResolver   = (_, _) => throw new IllegalStateException
    )(null).asInstanceOf[Boolean]
  }

  describe("xxf:is-blank() and xxf:non-blank()") {

    it("must evaluate typed nodes without atomizing") {
      val rootElem    = dom.Element("form")
      val validElem   = dom.Element("pages")
      validElem.setText("1225")
      val blankElem   = dom.Element("blank-pages")
      blankElem.setText("")
      val spacesElem  = dom.Element("spaces-pages")
      spacesElem.setText("  \u00a0 ")
      val invalidElem = dom.Element("invalid-pages")
      invalidElem.setText("abc")

      rootElem.add(validElem)
      rootElem.add(blankElem)
      rootElem.add(spacesElem)
      rootElem.add(invalidElem)

      val doc        = dom.Document(rootElem)
      val docWrapper = new TypedDocumentWrapper(doc, null, XPath.GlobalConfiguration)
      val rootInfo   = docWrapper / "form" head

      val validInfo   = rootInfo / "pages" head
      val blankInfo   = rootInfo / "blank-pages" head
      val spacesInfo  = rootInfo / "spaces-pages" head
      val invalidInfo = rootInfo / "invalid-pages" head

      val xfInteger = dom.QName("integer", dom.Namespace("xf", XFormsNames.XFORMS_NAMESPACE_URI))
      List(validInfo, blankInfo, spacesInfo, invalidInfo).foreach(InstanceData.setBindType(_, xfInteger))

      // Valid integer node (0-arg and 1-arg)
      assert(! evalBoolean("xxf:is-blank()", Some(validInfo)))
      assert(! evalBoolean("xxf:is-blank(.)", Some(validInfo)))
      assert(evalBoolean("xxf:non-blank()", Some(validInfo)))
      assert(evalBoolean("xxf:non-blank(.)", Some(validInfo)))
      assert(evalBoolean("xxf:is-blank(.) or xs:integer(.) gt 0", Some(validInfo)))

      // Blank typed integer node (must not throw TypedValueException)
      assert(evalBoolean("xxf:is-blank()", Some(blankInfo)))
      assert(evalBoolean("xxf:is-blank(.)", Some(blankInfo)))
      assert(! evalBoolean("xxf:non-blank()", Some(blankInfo)))
      assert(! evalBoolean("xxf:non-blank(.)", Some(blankInfo)))
      assert(evalBoolean("xxf:is-blank(.) or xs:integer(.) gt 0", Some(blankInfo)))

      // Whitespace-only typed integer node
      assert(evalBoolean("xxf:is-blank(.)", Some(spacesInfo)))
      assert(! evalBoolean("xxf:non-blank(.)", Some(spacesInfo)))

      // Invalid typed integer node
      assert(! evalBoolean("xxf:is-blank(.)", Some(invalidInfo)))
      assert(evalBoolean("xxf:non-blank(.)", Some(invalidInfo)))

      // Sequences of typed nodes
      assert(evalBoolean("xxf:is-blank((blank-pages, spaces-pages))", Some(rootInfo)))
      assert(! evalBoolean("xxf:non-blank((blank-pages, spaces-pages))", Some(rootInfo)))
      assert(! evalBoolean("xxf:is-blank((blank-pages, pages))", Some(rootInfo)))
      assert(evalBoolean("xxf:non-blank((blank-pages, pages))", Some(rootInfo)))
    }

    it("must evaluate atomic values, empty sequences, and missing context item") {
      assert(evalBoolean("xxf:is-blank(())", None))
      assert(! evalBoolean("xxf:non-blank(())", None))

      assert(evalBoolean("xxf:is-blank()", None))
      assert(! evalBoolean("xxf:non-blank()", None))

      assert(! evalBoolean("xxf:is-blank(1225)", None))
      assert(evalBoolean("xxf:non-blank(1225)", None))

      assert(! evalBoolean("xxf:is-blank(xs:date('2026-12-06'))", None))
      assert(evalBoolean("xxf:non-blank(xs:date('2026-12-06'))", None))

      assert(evalBoolean("xxf:is-blank(('', '   '))", None))
      assert(! evalBoolean("xxf:non-blank(('', '   '))", None))

      assert(! evalBoolean("xxf:is-blank(('', 0))", None))
      assert(evalBoolean("xxf:non-blank(('', 0))", None))
    }
  }
}
