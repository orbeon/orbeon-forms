<!--
  Copyright (C) 2026 Orbeon, Inc.

  This program is free software; you can redistribute it and/or modify it under the terms of the
  GNU Lesser General Public License as published by the Free Software Foundation; either version
  2.1 of the License, or (at your option) any later version.

  This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  See the GNU Lesser General Public License for more details.

  The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
  -->
<xsl:stylesheet
    version="2.0"
    xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
    xmlns:xs="http://www.w3.org/2001/XMLSchema"
    xmlns:xh="http://www.w3.org/1999/xhtml"
    xmlns:p="http://www.orbeon.com/oxf/pipeline"
    xmlns:frf="java:org.orbeon.oxf.fr.FormRunner">

    <xsl:variable
        name="color-scheme"
        as="xs:string"
        select="frf:effectiveColorSchemeForRequest()"/>

    <xsl:variable
        name="default-logo-uri"
        as="xs:string?"
        select="p:trim(string(p:property('oxf.fr.default-logo.uri.*.*')))[p:non-blank()]"/>

    <xsl:variable
        name="hide-logo"
        as="xs:boolean"
        select="p:property('oxf.fr.detail.hide-logo.*.*') = true()"/>

    <xsl:template match="xh:body[p:split(@class) = 'orbeon-status-page-body'] | xh:main[p:split(@class) = 'orbeon-status-page']">
        <xsl:copy>
            <xsl:apply-templates select="@* except @data-orbeon-color-scheme"/>
            <xsl:attribute name="data-orbeon-color-scheme" select="$color-scheme"/>
            <xsl:apply-templates select="node()"/>
        </xsl:copy>
    </xsl:template>

    <xsl:template match="xh:img[p:split(@class) = 'orbeon-status-logo']">
        <xsl:if test="not($hide-logo) and exists($default-logo-uri)">
            <xsl:copy>
                <xsl:apply-templates select="@* except @src"/>
                <xsl:attribute name="src" select="$default-logo-uri"/>
                <xsl:apply-templates select="node()"/>
            </xsl:copy>
        </xsl:if>
    </xsl:template>

    <xsl:template match="@* | node()">
        <xsl:copy>
            <xsl:apply-templates select="@* | node()"/>
        </xsl:copy>
    </xsl:template>

</xsl:stylesheet>
