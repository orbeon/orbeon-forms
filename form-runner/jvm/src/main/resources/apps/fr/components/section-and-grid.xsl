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
<xsl:stylesheet
    version="2.0"
    xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
    xmlns:xs="http://www.w3.org/2001/XMLSchema"
    xmlns:xf="http://www.w3.org/2002/xforms"
    xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
    xmlns:xh="http://www.w3.org/1999/xhtml"
    xmlns:xbl="http://www.w3.org/ns/xbl"
    xmlns:p="http://www.orbeon.com/oxf/pipeline"
    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
    xmlns:frf="java:org.orbeon.oxf.fr.FormRunner">

    <xsl:variable name="starting-section-level" select="2"/>

    <!-- 2021-10-07: Not quite true, at least not for all cases. We could easily implement something like `keep-if-param-non-blank`.
         This needs to be done at the XBL processing level, since the components use XSLT to produce different content, at least
         with `collapsible`. So for example `keep-if-param-is` and `keep-if-param-is-not`. For `animate` this creates and attribute
         and we'd need some extra support. Other changes are probably not possible via parameters. -->
    <xsl:template match="fr:section" mode="within-controls">

        <xsl:param name="section-level"                tunnel="yes" select="1"/>
        <xsl:param name="library-name" as="xs:string?" tunnel="yes"/>
        <xsl:param name="binds-root"                   tunnel="yes"/>

        <xsl:variable name="bind-id-opt" as="xs:string?" select="@bind"/>

        <xsl:variable name="page-size-opt"                        as="xs:integer?" select="xs:integer(@page-size[. castable as xs:integer])"/>

        <xsl:variable name="use-wizard-repeat-paging-in-new-edit" as="xs:boolean"  select="$use-wizard-in-new-edit and frf:isRepeat(.) and $page-size-opt = 1 and not(@wizard-paging = 'false')"/>
        <xsl:variable name="use-wizard-repeat-paging"             as="xs:boolean"  select="$view-appearance-opt = 'fr:wizard' and $use-wizard-repeat-paging-in-new-edit"/>

        <xsl:variable
            name="use-pager"
            as="xs:boolean"
            select="
                frf:isRepeat(.)        and                     (: must be a repeat        :)
                exists($page-size-opt) and                     (: must have a page size   :)
                not($is-pdf-mode)      and                     (: never in PDF mode       :)
                not(@standalone-paging = 'false') and (        (: not explicitly disabled :)
                    @standalone-paging = 'true' or             (: explicitly enabled      :)
                    not($use-wizard-repeat-paging-in-new-edit) (: disabled by default in all modes for backward compatibility if we use the wizard paging in new/edit :)
                )"/>

        <xsl:copy>
            <xsl:if test="parent::xf:group/@id = 'fr-section-template-view'">
                <xsl:attribute name="xxf:functions" select="'restricted'"/>
            </xsl:if>
            <xsl:if test="frf:isRepeat(.) and empty(@iteration-name) and exists($bind-id-opt)">
                <xsl:for-each select="$binds-root//xf:bind[@id = $bind-id-opt]/xf:bind/@name">
                    <xsl:attribute name="iteration-name" select="."/>
                </xsl:for-each>
            </xsl:if>
            <xsl:if test="empty(@collapse) and empty(@collapsible)">
                <xsl:attribute name="collapsible" select="$is-section-collapsible"/>
            </xsl:if>
            <xsl:if test="empty(@animate) ">
                <xsl:attribute name="animate"  select="$is-animate-sections"/>
            </xsl:if>
            <!-- Set repeat appearance if available and needed -->
            <xsl:if
                test="
                    frf:isRepeat(.)             and
                    empty(@appearance)          and
                    exists($section-appearance) and
                    $section-appearance != 'full'">
                <xsl:attribute name="appearance" select="$section-appearance"/>
            </xsl:if>
            <xsl:if
                test="
                    frf:isRepeat(.)             and
                    empty(@insert)              and
                    exists($section-insert)     and
                    $section-insert != 'index'">
                <xsl:attribute name="insert" select="$section-insert"/>
            </xsl:if>

            <!-- For https://github.com/orbeon/orbeon-forms/issues/3011 -->
            <xsl:attribute name="level" select="$section-level"/>
            <xsl:choose>
                <xsl:when test="empty(ancestor::xbl:*)">
                    <xsl:attribute name="base-level" select="$starting-section-level - 1"/>
                </xsl:when>
                <xsl:otherwise>
                    <xsl:attribute name="xbl:attr" select="'base-level'"/>
                </xsl:otherwise>
            </xsl:choose>

            <xsl:if test="$sync-actions/@right = frf:controlNameFromId(@id)">
                <xsl:attribute name="readonly">true</xsl:attribute>
            </xsl:if>

            <xsl:if test="$use-wizard-repeat-paging">
                <xsl:copy-of select="@page-size"/>
                <xsl:attribute name="fr-use-wizard-repeat-paging">true</xsl:attribute>
            </xsl:if>
            <xsl:if test="$use-pager">
                <xsl:copy-of select="@page-size"/>
                <xsl:attribute name="fr-use-pager">true</xsl:attribute>
            </xsl:if>

            <xsl:for-each select="@min | @max | @freeze | @remove-constraint | @clear-constraint | @class">
                <xsl:attribute
                    name="{name(.)}"
                    select="frf:replaceVarReferencesWithFunctionCallsFromString(., ., true(), $library-name, ())"/>
            </xsl:for-each>

            <xsl:apply-templates
                select="@* except (@page-size | @fr-use-wizard-repeat-paging | @fr-use-pager | @min | @max | @freeze | @remove-constraint | @clear-constraint | @class)"
                mode="#current"/>

            <xsl:apply-templates select="node()" mode="#current">
                <xsl:with-param name="section-level" select="$section-level + 1" tunnel="yes"/>
            </xsl:apply-templates>

        </xsl:copy>
    </xsl:template>

    <!-- For https://github.com/orbeon/orbeon-forms/issues/3011 -->
    <xsl:template match="fr:section/*[frf:isSectionTemplateContent(.)]" mode="within-controls">
        <xsl:param name="section-level" tunnel="yes"/><!-- must be nested within `fr:section` -->
        <xsl:copy>
            <xsl:apply-templates select="@*" mode="#current"/>
            <xsl:attribute name="base-level" select="$section-level - 1 + $starting-section-level - 1"/>
            <xsl:apply-templates select="node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <!-- https://github.com/orbeon/orbeon-forms/issues/7114 -->
    <xsl:template match="fr:section/*[not(frf:isSectionTemplateContent(.)) and empty(self::xf:* | self::fr:*) ]" mode="within-controls">
        <xsl:copy>
             <xsl:choose>
                <xsl:when test="$is-static-readonly">
                    <xsl:attribute name="fr:static-readonly">true</xsl:attribute>
                    <xsl:if test="$is-pdf-mode and $has-pdf-automatic-binding">
                        <xsl:attribute name="fr:pdf-automatic">true</xsl:attribute>
                    </xsl:if>
                </xsl:when>
                <xsl:when test="$use-pdf-template">
                    <xsl:attribute name="fr:pdf-template">true</xsl:attribute>
                </xsl:when>
            </xsl:choose>
            <xsl:apply-templates select="@* | node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <xsl:template match="fr:grid" mode="within-controls within-dialogs">
        <xsl:param name="library-name" as="xs:string?" tunnel="yes"/>
        <xsl:param name="binds-root"                   tunnel="yes"/>

        <xsl:variable name="bind-id-opt" as="xs:string?" select="@bind"/>

        <xsl:copy>
            <xsl:if test="parent::xf:group/@id = 'fr-section-template-view'">
                <xsl:attribute name="xxf:functions" select="'restricted'"/>
            </xsl:if>

            <xsl:if test="frf:isRepeat(.) and empty(@iteration-name) and exists($bind-id-opt)">
                <xsl:for-each select="$binds-root//xf:bind[@id = $bind-id-opt]/xf:bind/@name">
                    <xsl:attribute name="iteration-name" select="."/>
                </xsl:for-each>
            </xsl:if>

            <xsl:attribute
                name="markup"
                select="
                    if ($is-pdf-mode) then
                        'html-table' (: CSS grids are not supported by the PDF renderer as of 2022-10-11 :)
                    else if (exists(@markup)) then
                        @markup      (: local attribute takes precedence :)
                    else
                        $grid-markup (: otherwise use form/property/default :)"/>

            <xsl:if test="empty(@tab-order)">
                <xsl:attribute name="tab-order" select="$grid-tab-order"/>
            </xsl:if>

            <!-- Set repeat appearance if available and needed -->
            <xsl:if test="frf:isRepeat(.)">
                <xsl:if
                    test="
                        empty(@appearance)       and
                        exists($grid-appearance) and
                        $grid-appearance != 'full'">
                    <xsl:attribute name="appearance" select="$grid-appearance"/>
                </xsl:if>
                <xsl:if
                    test="
                        frf:isRepeat(.)          and
                        empty(@insert)           and
                        exists($grid-insert)     and
                        $grid-insert != 'index'">
                    <xsl:attribute name="insert" select="$grid-insert"/>
                </xsl:if>
            </xsl:if>

            <xsl:for-each select="@min | @max | @freeze | @remove-constraint | @clear-constraint | @class">
                <xsl:attribute name="{name(.)}" select="frf:replaceVarReferencesWithFunctionCallsFromString(., ., true(), $library-name, ())"/>
            </xsl:for-each>

            <xsl:apply-templates select="@* except (@min | @max | @freeze | @remove-constraint | @clear-constraint | @markup | @class) | node()" mode="within-grid"/>

        </xsl:copy>
    </xsl:template>

    <!-- Translate legacy `field-width` (control attribute, `<metadata><xbl>`, property, or pre-2018.2 default) to `fr:c/@horizontal-align` -->
    <xsl:template match="fr:c[empty(@horizontal-align) and count(*) = 1]" mode="within-grid">
        <xsl:param name="binds-root" tunnel="yes"/>

        <xsl:variable name="control" select="*[1]" as="element()"/>
        <xsl:variable
            name="effective-metadata"
            as="element()*"
            select="(ancestor::xbl:binding[1]/xbl:implementation/xf:model/xf:instance[@id = 'fr-form-metadata']/*, $fr-form-metadata)"/>
        <xsl:variable
            name="effective-fr-name-opt"
            as="xs:string?"
            select="
                if (namespace-uri($control) = 'http://orbeon.org/oxf/xml/form-runner') then
                    local-name($control)
                else if ($control/self::xf:input[@bind]) then
                    let $bind := $binds-root//xf:bind[@id = $control/@bind][1]
                    return
                        if (($bind/@type, $bind/xf:type) = ('xf:date', 'xs:date')) then
                            'date'
                        else if (($bind/@type, $bind/xf:type) = ('xf:time', 'xs:time')) then
                            'time'
                        else
                            ()
                else
                    ()"/>
        <xsl:variable
            xmlns:version="java:org.orbeon.oxf.common.Version"
            name="legacy-field-width-opt"
            as="xs:string?"
            select="
                (
                    $control/@field-width[. = ('natural', 'full')]/string(),
                    for $name in $effective-fr-name-opt
                    return (
                        (for $m in $effective-metadata return $m/xbl/fr:*[local-name() = $name]/@field-width[. = ('natural', 'full')]/string()),
                        p:property(string-join(('oxf.xforms.xbl.fr', $name, 'field-width', $app, $form), '.'), $property-profile-opt)[. = ('natural', 'full')],
                        if (
                            $is-restricted-form and
                            $name = ('number', 'currency', 'percentage', 'date', 'time', 'datetime', 'us-phone') and
                            not(
                                some $v in $effective-metadata[1]/created-with-version[normalize-space()]/normalize-space()
                                satisfies version:compare($v, '2018.2') ge 0
                            )
                        ) then
                            'natural'
                        else
                            ()
                    )
                )[1]"/>

        <xsl:copy>
            <xsl:apply-templates select="@*" mode="#current"/>
            <xsl:choose>
                <xsl:when test="$legacy-field-width-opt = 'natural'">
                    <xsl:attribute name="horizontal-align" select="'left'"/>
                </xsl:when>
                <xsl:when test="$legacy-field-width-opt = 'full'">
                    <xsl:attribute name="horizontal-align" select="'full'"/>
                </xsl:when>
            </xsl:choose>
            <xsl:apply-templates select="node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

</xsl:stylesheet>
