<!--
  Copyright (C) 2010 Orbeon, Inc.

  This program is free software; you can redistribute it and/or modify it under the terms of the
  GNU Lesser General Public License as published by the Free Software Foundation; either version
  2.1 of the License, or (at your option) any later version.

  This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  See the GNU Lesser General Public License for more details.

  The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
  -->
<!--

  This stylesheet is called from error-document.xpl / error.xpl and is used to format Orbeon and Java stack traces.
  Developers can customize this at will.

-->
<xsl:stylesheet version="2.0"
                saxon:allow-all-built-in-types="yes"
                xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
                xmlns:xs="http://www.w3.org/2001/XMLSchema"
                xmlns:xh="http://www.w3.org/1999/xhtml"
                xmlns:f="http://orbeon.org/oxf/xml/formatting"
                xmlns:saxon="http://saxon.sf.net/"
                xmlns="http://www.w3.org/1999/xhtml">

    <xsl:variable name="servlet-classes" as="xs:string+" select="('org.orbeon.oxf.servlet.OPSServlet', 'org.orbeon.oxf.servlet.OXFServlet')"/>
    <xsl:variable name="portlet-classes" as="xs:string+" select="('org.orbeon.oxf.portlet.OPSPortlet', 'org.orbeon.oxf.portlet.OPSPortlet')"/>
    <xsl:variable name="title" as="xs:string" select="'An Error Has Occurred'"/>

    <xsl:variable
        name="version"
        as="xs:string?"
        select="version:versionStringIfAllowedOrEmpty()"
        xmlns:version="java:org.orbeon.oxf.common.Version"/>

    <!-- Format the XForms error panel message body. This must return a single root element. -->
    <xsl:template name="format-xforms-error-panel-body" as="element()">
        <xsl:param name="exceptions" as="element(exception)*"/>
        <div class="orbeon-error-panel-body">
            <p class="orbeon-error-panel-message">
                <xsl:call-template name="format-message">
                    <xsl:with-param name="exceptions" select="$exceptions"/>
                </xsl:call-template>
            </p>
            <div class="orbeon-error-panel-call-stack">
                <xsl:call-template name="format-orbeon-call-stack">
                    <xsl:with-param name="exceptions" select="$exceptions"/>
                </xsl:call-template>
            </div>
        </div>
    </xsl:template>

    <!-- Format the regular HTML error page. -->
    <xsl:template match="/">
        <xsl:variable name="has-exceptions" as="xs:boolean" select="exists(/exceptions/exception)"/>
        <xsl:processing-instruction name="orbeon-serializer">status-code="500"</xsl:processing-instruction>
        <html lang="en" data-orbeon-theme="plain">
            <head>
                <meta name="viewport" content="width=device-width, initial-scale=1"/>
                <title><xsl:value-of select="concat($title, ' &#8212; Orbeon Forms')"/></title>
                <link rel="icon" href="/ops/images/orbeon-icon.svg" type="image/svg+xml"/>
                <link rel="icon" href="/ops/images/orbeon-icon-16.png" type="image/png"/>
                <link rel="stylesheet" href="/config/theme/status-page.css" type="text/css" media="all"/>
            </head>
            <body class="orbeon-status-page-body">
                <main class="{string-join(('orbeon-status-page', if ($has-exceptions) then 'orbeon-status-page-with-details' else ()), ' ')}">
                    <div class="orbeon-status-card">
                        <img class="orbeon-status-logo" src="/ops/images/orbeon-icon.svg" alt="Orbeon Forms"/>
                        <p class="orbeon-status-code">500</p>
                        <h1 class="orbeon-status-title"><xsl:value-of select="$title"/></h1>
                        <p class="orbeon-status-message">
                            We are sorry, an unexpected error occurred while processing your request.
                            You can try reloading the page or returning home.
                        </p>
                        <xsl:if test="$has-exceptions">
                            <div class="orbeon-status-error-message">
                                <xsl:call-template name="format-message">
                                    <xsl:with-param name="exceptions" select="/exceptions/exception"/>
                                </xsl:call-template>
                            </div>
                        </xsl:if>
                        <div class="orbeon-status-actions">
                            <a class="orbeon-status-button orbeon-status-button-secondary" href="" f:url-norewrite="true">Try Again</a>
                            <a class="orbeon-status-button" href="/">Go to Home</a>
                        </div>
                    </div>

                    <!-- Only output the technical details if exceptions are present -->
                    <xsl:if test="$has-exceptions">
                        <details class="orbeon-status-details">
                            <summary class="orbeon-status-details-summary">Technical details</summary>
                            <div class="orbeon-status-details-body">
                                <!-- Call stack -->
                                <h2>Orbeon Forms Call Stack</h2>
                                <div class="orbeon-status-table-wrap">
                                    <xsl:call-template name="format-orbeon-call-stack">
                                        <xsl:with-param name="exceptions" select="/exceptions/exception"/>
                                    </xsl:call-template>
                                </div>

                                <!-- Java exception -->
                                <h2>Java Exception</h2>
                                <p>
                                    Java exceptions are the native mechanism by which Orbeon Forms reports errors.
                                    Usually the innermost exception below along with the Orbeon Forms Call Stack
                                    above provide enough information to track down an issue.
                                </p>
                                <xsl:for-each select="/exceptions/exception[last()]">
                                    <div class="orbeon-status-table-wrap">
                                        <table class="orbeon-error-table">
                                            <tbody>
                                                <tr>
                                                    <th>Exception Class</th>
                                                    <td class="orbeon-status-code-cell">
                                                        <xsl:value-of select="type"/>
                                                    </td>
                                                </tr>
                                                <tr>
                                                    <th>Message</th>
                                                    <td class="orbeon-status-exception-message">
                                                        <xsl:call-template name="htmlize-line-breaks">
                                                            <xsl:with-param name="message" select="string(message)"/>
                                                        </xsl:call-template>
                                                    </td>
                                                </tr>
                                                <xsl:for-each select="location[1]">
                                                    <tr>
                                                        <th>Resource URL</th>
                                                        <td class="orbeon-status-code-cell">
                                                            <xsl:value-of select="system-id"/>
                                                        </td>
                                                    </tr>
                                                    <tr>
                                                        <th>Line</th>
                                                        <td class="orbeon-status-code-cell">
                                                            <xsl:value-of select="if (line castable as xs:positiveInteger) then line else 'N/A'"/>
                                                        </td>
                                                    </tr>
                                                    <tr>
                                                        <th>Column</th>
                                                        <td class="orbeon-status-code-cell">
                                                            <xsl:value-of select="if (column castable as xs:positiveInteger) then column else 'N/A'"/>
                                                        </td>
                                                    </tr>
                                                </xsl:for-each>

                                                <xsl:variable name="has-portlet-servlet" as="xs:boolean"
                                                        select="stack-trace-elements/element/class-name = $servlet-classes and stack-trace-elements/element/class-name = $portlet-classes"/>

                                                <xsl:variable name="portlet-stack-trace" as="element()*"
                                                              select="if ($has-portlet-servlet) then stack-trace-elements/element[class-name = $portlet-classes]/(., preceding-sibling::element) else ()"/>

                                                <xsl:variable name="servlet-stack-trace" as="element()*"
                                                              select="if ($has-portlet-servlet) then stack-trace-elements/element[class-name = $portlet-classes]/following-sibling::element else stack-trace-elements/element"/>

                                                <xsl:if test="$has-portlet-servlet">
                                                    <xsl:for-each-group select="$portlet-stack-trace" group-ending-with="element[class-name = $portlet-classes]">
                                                        <tr>
                                                            <th>Portlet Stack Trace<br/>(<xsl:value-of select="count(current-group())"/> method calls)</th>
                                                            <td>
                                                                <xsl:choose>
                                                                    <xsl:when test="current-group()">
                                                                        <xsl:call-template name="format-java-stack-trace">
                                                                            <xsl:with-param name="elements" select="current-group()"/>
                                                                        </xsl:call-template>
                                                                    </xsl:when>
                                                                    <xsl:otherwise>
                                                                        <code>
                                                                            <xsl:value-of select="stack-trace"/>
                                                                        </code>
                                                                    </xsl:otherwise>
                                                                </xsl:choose>
                                                            </td>
                                                        </tr>
                                                    </xsl:for-each-group>
                                                </xsl:if>
                                                <xsl:for-each-group select="$servlet-stack-trace" group-ending-with="element[class-name = $servlet-classes]">
                                                    <tr>
                                                        <th>Servlet Stack Trace<br/>(<xsl:value-of select="count(current-group())"/> method calls)</th>
                                                        <td>
                                                            <xsl:choose>
                                                                <xsl:when test="current-group()">
                                                                    <xsl:call-template name="format-java-stack-trace">
                                                                        <xsl:with-param name="elements" select="current-group()"/>
                                                                    </xsl:call-template>
                                                                </xsl:when>
                                                                <xsl:otherwise>
                                                                    <code>
                                                                        <xsl:value-of select="stack-trace"/>
                                                                    </code>
                                                                </xsl:otherwise>
                                                            </xsl:choose>
                                                        </td>
                                                    </tr>
                                                </xsl:for-each-group>
                                            </tbody>
                                        </table>
                                    </div>
                                </xsl:for-each>
                            </div>
                        </details>
                    </xsl:if>

                    <xsl:if test="$version">
                        <p class="orbeon-status-version"><xsl:value-of select="$version"/></p>
                    </xsl:if>
                </main>
            </body>
        </html>
    </xsl:template>

    <xsl:template name="format-java-stack-trace">
        <xsl:param name="elements" as="element()*"/>
        <div class="orbeon-status-table-wrap">
            <table class="orbeon-error-table">
                <thead>
                    <tr>
                        <th>Class Name</th>
                        <th>Method Name</th>
                        <th>File Name</th>
                        <th class="orbeon-status-num-cell">Line</th>
                    </tr>
                </thead>
                <tbody>
                    <xsl:for-each select="$elements[position() le 10]">
                        <xsl:call-template name="format-java-stack-trace-row"/>
                    </xsl:for-each>
                </tbody>
            </table>
        </div>
        <xsl:variable name="remaining" select="$elements[position() gt 10]"/>
        <xsl:if test="exists($remaining)">
            <details class="orbeon-status-more-frames">
                <summary>Show <xsl:value-of select="count($remaining)"/> more frames</summary>
                <div class="orbeon-status-table-wrap">
                    <table class="orbeon-error-table">
                        <thead>
                            <tr>
                                <th>Class Name</th>
                                <th>Method Name</th>
                                <th>File Name</th>
                                <th class="orbeon-status-num-cell">Line</th>
                            </tr>
                        </thead>
                        <tbody>
                            <xsl:for-each select="$remaining">
                                <xsl:call-template name="format-java-stack-trace-row"/>
                            </xsl:for-each>
                        </tbody>
                    </table>
                </div>
            </details>
        </xsl:if>
    </xsl:template>

    <xsl:template name="format-java-stack-trace-row">
        <tr>
            <td class="{string-join(('orbeon-status-code-cell', if (contains(class-name, 'org.orbeon') and not(contains(class-name, 'org.orbeon.saxon'))) then 'orbeon-status-frame-orbeon' else ()), ' ')}">
                <xsl:value-of select="class-name"/>
            </td>
            <td class="orbeon-status-code-cell"><xsl:value-of select="method-name"/></td>
            <td class="orbeon-status-code-cell"><xsl:value-of select="file-name"/></td>
            <td class="orbeon-status-num-cell">
                <xsl:choose>
                    <xsl:when test="line-number castable as xs:positiveInteger">
                        <xsl:value-of select="line-number"/>
                    </xsl:when>
                    <xsl:otherwise>
                        N/A
                    </xsl:otherwise>
                </xsl:choose>
            </td>
        </tr>
    </xsl:template>

    <xsl:template name="htmlize-line-breaks">
        <xsl:param name="message"/>
        <xsl:for-each select="tokenize($message, '&#xa;')">
            <xsl:if test="position() > 1">
                <br/>
            </xsl:if>
            <xsl:value-of select="."/>
        </xsl:for-each>
    </xsl:template>

    <xsl:template name="format-orbeon-call-stack">
        <xsl:param name="exceptions" as="element(exception)*"/>
        <table class="orbeon-error-table">
            <thead>
                <tr>
                    <th>Resource URL</th>
                    <th class="orbeon-status-num-cell">Line</th>
                    <th class="orbeon-status-num-cell">Column</th>
                    <th>Description</th>
                    <th>XML Element</th>
                </tr>
            </thead>
            <tbody>
                <!-- Group so that if by any chance multiple location data for the same point occur, we show only one -->
                <xsl:variable name="location-exceptions"
                              select="$exceptions[location][1]/location[normalize-space(system-id) != '' and line castable as xs:integer]"/>
                <xsl:choose>
                    <xsl:when test="$location-exceptions">
                        <xsl:for-each-group
                                select="$location-exceptions"
                                group-by="concat(system-id, '-', line, '-', column)">
                            <tr>
                                <td class="orbeon-error-panel-url-cell"><xsl:value-of select="system-id"/></td>
                                <td class="orbeon-error-panel-line-cell"><xsl:value-of select="if (line castable as xs:positiveInteger) then line else 'N/A'"/></td>
                                <td class="orbeon-error-panel-column-cell"><xsl:value-of select="if (column castable as xs:positiveInteger) then column else 'N/A'"/></td>
                                <td class="orbeon-error-panel-description-cell">
                                    <xsl:for-each select="current-group()[description != '']">
                                        <div>
                                            <xsl:value-of select="description"/>
                                            <xsl:if test="parameters/parameter[value != '']">
                                                <div class="orbeon-error-panel-param-block">
                                                    <xsl:for-each select="parameters/parameter[value != '']">
                                                        <xsl:if test="position() > 1">
                                                            <br/>
                                                        </xsl:if>
                                                        <xsl:value-of select="concat(name, ' &#8594; ', value, '')"/>
                                                    </xsl:for-each>
                                                </div>
                                            </xsl:if>
                                        </div>
                                    </xsl:for-each>
                                </td>
                                <td class="orbeon-error-panel-xml-cell">
                                    <!-- Display unique XML element -->
                                    <xsl:for-each-group select="current-group()[element != '']" group-by="string(element)">
                                        <xsl:value-of select="current-group()[1]/element"/>
                                    </xsl:for-each-group>
                                </td>
                            </tr>
                        </xsl:for-each-group>
                    </xsl:when>
                    <xsl:otherwise>
                        <tr>
                            <td colspan="5">
                                <i>There is no Orbeon Forms call stack available for this error.</i>
                            </td>
                        </tr>
                    </xsl:otherwise>
                </xsl:choose>
            </tbody>
        </table>
    </xsl:template>

    <xsl:template name="format-message">
        <xsl:param name="exceptions" as="element(exception)*"/>

        <xsl:variable name="message" as="xs:string" select="string(($exceptions[last()]/message, '')[1])"/>
        <xsl:choose>
            <xsl:when test="normalize-space($message) != ''">
                <xsl:choose>
                    <xsl:when test="starts-with($message, 'Condition failed for every branch of choose') and contains($message, '/request/request-path,')">
                        <!-- Handle specific message for PFC -->
                        <xsl:text>Requested path doesn't match any existing page flow entry:</xsl:text>
                        <xsl:variable name="parts1" select="tokenize(substring-after($message, '('), '\)[^\)]+\(')" as="xs:string*"/>
                        <xsl:variable name="parts2" select="for $i in $parts1 return concat(if (contains($i, ',')) then 'Suffix: ' else 'Path: ', substring-before(substring-after($i, ''''), ''''))"/>
                        <ul>
                            <xsl:for-each select="$parts2">
                                <li>
                                    <xsl:value-of select="."/>
                                </li>
                            </xsl:for-each>
                        </ul>
                    </xsl:when>
                    <xsl:otherwise>
                        <!-- Handle any other message -->
                        <xsl:call-template name="htmlize-line-breaks">
                            <xsl:with-param name="message" select="$message"/>
                        </xsl:call-template>
                    </xsl:otherwise>
                </xsl:choose>
            </xsl:when>
            <xsl:otherwise>
                <i>[No error message provided.]</i>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:template>

</xsl:stylesheet>
