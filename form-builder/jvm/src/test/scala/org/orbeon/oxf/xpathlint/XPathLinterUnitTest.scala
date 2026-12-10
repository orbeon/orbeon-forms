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

import org.scalatest.funspec.AnyFunSpec

import java.io.File


class XPathLinterUnitTest extends AnyFunSpec {

  private lazy val repoRoot: File =
    XPathLinterRunner
      .findRepoRoot(new File(".").getAbsoluteFile)
      .getOrElse(fail("repository root (`build.sbt`) not found"))

  private lazy val uriResolver: RepoUriResolver =
    RepoUriResolver.forRepoRoot(repoRoot)

  private def lintXForms(xml: String): XFormsLinter.XFormsLintResult = {
    val doc = XmlLocationReader.readString(xml, "test.xhtml").fold(err => fail(err.formatted), identity)
    XFormsLinter.lintDocument(doc, "test.xhtml")
  }

  private def lintXpl(xml: String): (XplLinter.XplLintResult, XsltLinter.XsltLintResult) = {
    val doc  = XmlLocationReader.readString(xml, "test.xpl").fold(err => fail(err.formatted), identity)
    val file = new File(repoRoot, "test.xpl")
    val xpl  = XplLinter.lintDocument(doc, file, "test.xpl", uriResolver)
    val xslt = XsltLinter.lintAll(Nil, xpl.embeddedStylesheets, xpl.externalXslRefs, uriResolver, repoRoot)
    (xpl, xslt)
  }

  private def lintPageFlow(xml: String): PageFlowLinter.PageFlowLintResult = {
    val doc = XmlLocationReader.readString(xml, "page-flow.xml").fold(err => fail(err.formatted), identity)
    PageFlowLinter.lintDocument(doc, "page-flow.xml")
  }

  private def lintProperties(xml: String): PropertiesLinter.PropertiesLintResult = {
    val doc = XmlLocationReader.readString(xml, "properties-test.xml").fold(err => fail(err.formatted), identity)
    PropertiesLinter.lintDocument(doc, "properties-test.xml")
  }

  describe("XFormsLinter") {

    it("accepts valid XForms expressions, AVTs, java: calls, and ignores instance data and regex patterns") {
      val res = lintXForms(
        """<xh:html
          |  xmlns:xh="http://www.w3.org/1999/xhtml"
          |  xmlns:xf="http://www.w3.org/2002/xforms"
          |  xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          |  xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          |  xmlns:version="java:org.orbeon.oxf.common.Version">
          |  <xh:head>
          |    <xf:model id="m">
          |      <xf:instance id="i">
          |        <data ref="not xpath (((" value="{{{broken}}}">{not an avt}</data>
          |      </xf:instance>
          |      <xf:bind ref="instance('i')/a" relevant="true()" readonly="false()" calculate="concat('x', fr:app-name())" xxf:whitespace="trim"/>
          |      <xf:submission id="s" resource="/fr/{fr:app-name()}/data" method="get" relevant="true" replace="instance"/>
          |      <xf:action event="xforms-ready" if="version:isPE()" type="xpath">
          |        xxf:set-session-attribute('k', 'v')
          |      </xf:action>
          |    </xf:model>
          |  </xh:head>
          |  <xh:body>
          |    <xh:div class="box {'active'}">
          |      <xf:input ref="a" xxf:pattern="[0-9]{4}"/>
          |      <xf:output value="concat($foo, 'bar')"/>
          |    </xh:div>
          |  </xh:body>
          |</xh:html>""".stripMargin
      )
      assert(res.expressionsChecked >= 7)
      assert(res.issues.isEmpty)
    }

    it("detects syntax errors, unknown functions, undeclared prefixes, bad java: methods, invalid AVTs, and invalid xpath action bodies") {
      val res = lintXForms(
        """<xh:html
          |  xmlns:xh="http://www.w3.org/1999/xhtml"
          |  xmlns:xf="http://www.w3.org/2002/xforms"
          |  xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          |  xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          |  xmlns:frf="java:org.orbeon.oxf.fr.FormRunner">
          |  <xh:head>
          |    <xf:model id="m">
          |      <xf:bind ref="a[" calculate="fr:does-not-exist()"/>
          |      <xf:submission id="s" resource="/fr/{1 + }"/>
          |      <xf:action event="xforms-ready" type="xpath">
          |        frf:nonExistentMethod()
          |      </xf:action>
          |    </xf:model>
          |  </xh:head>
          |  <xh:body>
          |    <xh:div class="{unknownPrefix:foo()}"/>
          |  </xh:body>
          |</xh:html>""".stripMargin
      )
      assert(res.issues.size == 5)
    }

    it("validates xi:include xpointer xpath(...)") {
      val bad = lintXForms(
        """<xh:html xmlns:xh="http://www.w3.org/1999/xhtml" xmlns:xi="http://www.w3.org/2001/XInclude">
          |  <xi:include href="foo.xml" xpointer="xpath(/a/b[)"/>
          |</xh:html>""".stripMargin
      )
      assert(bad.issues.size == 1)
      assert(bad.issues.head.category == LintCategory.XInclude)
    }
  }

  describe("XsltLinter") {

    it("detects XSLT XPath errors, undefined XSLT variables, and forbidden java: calls in safe oxf:xslt") {
      val badXslt =
        """<xsl:stylesheet version="2.0"
          |  xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
          |  xmlns:version="java:org.orbeon.oxf.common.Version">
          |  <xsl:template match="/">
          |    <out val="{$undeclared-var}" dt="{version:isPE()}"/>
          |  </xsl:template>
          |</xsl:stylesheet>""".stripMargin

      val resUnsafe = XsltLinter.lintStandaloneString(badXslt, "bad.xsl", allowExternalFunctions = true, uriResolver, repoRoot)
      assert(resUnsafe.issues.exists(_.message.contains("undeclared-var")))

      val safeWithJava =
        """<xsl:stylesheet version="2.0"
          |  xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
          |  xmlns:version="java:org.orbeon.oxf.common.Version">
          |  <xsl:template match="/">
          |    <out dt="{version:isPE()}"/>
          |  </xsl:template>
          |</xsl:stylesheet>""".stripMargin

      val resSafe = XsltLinter.lintStandaloneString(safeWithJava, "safe.xsl", allowExternalFunctions = false, uriResolver, repoRoot)
      assert(resSafe.issues.nonEmpty)

      val resUnsafeOk = XsltLinter.lintStandaloneString(safeWithJava, "unsafe.xsl", allowExternalFunctions = true, uriResolver, repoRoot)
      assert(resUnsafeOk.issues.isEmpty)
    }

    it("lints static XForms XPath and AVTs inside XSLT literal result elements while skipping dynamic XSLT AVTs") {
      val xslt =
        """<xsl:stylesheet version="2.0"
          |  xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
          |  xmlns:xf="http://www.w3.org/2002/xforms"
          |  xmlns:fr="http://orbeon.org/oxf/xml/form-runner">
          |  <xsl:param name="dyn" select="'x'"/>
          |  <xsl:template match="/">
          |    <xf:output value="fr:app-name()"/>
          |    <xf:output value="concat({$dyn}, 'ok')"/>
          |    <xf:output value="fr:typo-fn()"/>
          |    <fr:foo bar="{{fr:bad-avt-fn()}}"/>
          |  </xsl:template>
          |</xsl:stylesheet>""".stripMargin

      val res = XsltLinter.lintStandaloneString(xslt, "xforms-in-xslt.xsl", allowExternalFunctions = true, uriResolver, repoRoot)
      val xformsIssues = res.issues.filter(_.category == LintCategory.XFormsInXslt)
      assert(xformsIssues.size == 2)
    }
  }

  describe("XplLinter") {

    it("validates p:when, p:for-each, and embedded XSLT (including simplified xsl:version stylesheets)") {
      val (xplRes, xsltRes) = lintXpl(
        """<p:config xmlns:p="http://www.orbeon.com/oxf/pipeline"
          |          xmlns:oxf="http://www.orbeon.com/oxf/processors"
          |          xmlns:xsl="http://www.w3.org/1999/XSL/Transform">
          |  <p:choose href="#data">
          |    <p:when test="p:non-blank(/a)">
          |      <p:processor name="oxf:xslt">
          |        <p:input name="config">
          |          <out xsl:version="2.0">
          |            <xsl:value-of select="p:non-blank(/a)"/>
          |          </out>
          |        </p:input>
          |      </p:processor>
          |    </p:when>
          |    <p:when test="p:no-such-fn(/a)">
          |      <p:for-each href="#data" select="/items/item["/>
          |    </p:when>
          |  </p:choose>
          |</p:config>""".stripMargin
      )
      assert(xplRes.issues.size == 2)
      assert(xsltRes.issues.isEmpty)
    }
  }

  describe("PageFlowLinter") {

    it("validates setvalue/@ref and action/@when while ignoring regex group placeholders") {
      val res = lintPageFlow(
        """<controller xmlns="http://www.orbeon.com/oxf/controller" matcher="regexp">
          |  <page path="/fr/([^/]+)/([^/]+)" view="apps/${1}/view.xhtml">
          |    <setvalue ref="/*/app" matcher-group="1"/>
          |    <setvalue ref="/*/bad["/>
          |    <action when="/*/ok = 'true'">
          |      <result when="bad-fn-xyz()"/>
          |    </action>
          |  </page>
          |</controller>""".stripMargin
      )
      assert(res.issues.size == 2)
    }
  }

  describe("PropertiesLinter") {

    it("validates processes, button visible/enabled XPath, and AVT properties") {
      val res = lintProperties(
        """<properties xmlns:xs="http://www.w3.org/2001/XMLSchema"
          |            xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          |            xmlns:xxf="http://orbeon.org/oxf/xml/xforms">
          |  <property as="xs:string" name="oxf.fr.detail.button.save.visible.*.*" value="not(fr:is-readonly-mode())"/>
          |  <property as="xs:string" name="oxf.fr.detail.button.bad.visible.*.*"  value="fr:does-not-exist()"/>
          |  <property as="xs:string" name="oxf.fr.authentication.user-menu.uri.login" value="/fr/auth?source={1 + }"/>
          |  <property as="xs:string" name="oxf.fr.detail.process.ok.*.*">
          |    if ("fr:is-readonly-mode()") then navigate(uri = "/fr/{fr:app-name()}") else save
          |  </property>
          |  <property as="xs:string" name="oxf.fr.detail.process.bad-cond.*.*">
          |    if ("fr:nope()") then save
          |  </property>
          |</properties>""".stripMargin
      )
      assert(res.issues.size == 3)
    }
  }
}
