<!--
  Copyright (C) 2017 Orbeon, Inc.

  This program is free software; you can redistribute it and/or modify it under the terms of the
  GNU Lesser General Public License as published by the Free Software Foundation; either version
  2.1 of the License, or (at your option) any later version.

  This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  See the GNU Lesser General Public License for more details.

  The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
  -->
<xsl:stylesheet version="2.0"
    xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
    xmlns:xs="http://www.w3.org/2001/XMLSchema"
    xmlns:p="http://www.orbeon.com/oxf/pipeline"
    xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
    xmlns:fb="http://orbeon.org/oxf/xml/form-builder"
    xmlns:xh="http://www.w3.org/1999/xhtml"
    xmlns:xf="http://www.w3.org/2002/xforms"
    xmlns:ev="http://www.w3.org/2001/xml-events"
    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
    xmlns:xbl="http://www.w3.org/ns/xbl"
    xmlns:frf="java:org.orbeon.oxf.fr.FormRunner"
    xmlns:xmlutils="java:org.orbeon.oxf.xml.XMLUtils"
    xmlns:array="http://www.w3.org/2005/xpath-functions/array"
    xmlns:map="http://www.w3.org/2005/xpath-functions/map">

    <xsl:import href="oxf:/oxf/xslt/utils/copy-modes.xsl"/>

    <!-- ======== Migrations only needed at design-time and reverted with `deannotate.xpl` ======== -->

    <xsl:variable name="xbl-ids"  select="/*/xh:head/xbl:xbl/generate-id()"/>
    <xsl:variable name="body"     select="/*/xh:body"/>

    <xsl:variable
        name="is-readonly-mode"
        select="doc('input:is-readonly-mode')/* = 'true'"/>

    <!-- Whether we have "many" controls -->
    <xsl:variable
        name="many-controls"
        select="count($body//*:td[exists(*)] | $body//*:c[exists(*)]) ge p:property('oxf.fb.section.close')"/>

    <!-- Temporarily mark read-only instances as read-write -->
    <!-- Except `fr-form-metadata`, see https://github.com/orbeon/orbeon-forms/issues/3822 -->
    <xsl:template match="xf:model/xf:instance[not(@id = 'fr-form-metadata')]/@xxf:readonly[. = 'true']" mode="within-model">
        <xsl:attribute name="fb:readonly" select="'true'"/><!-- so we remember to set the value back -->
    </xsl:template>

    <!-- Remove migrations as they are recreated at publish time -->
    <xsl:template match="metadata[generate-id() = $metadata-root-id]/migration" mode="within-model"/>

    <!-- Update namespace on actions and services so that they don't run at design time -->
    <!-- NOTE: We disable all event handlers below so this is probably not needed anymore, but Form Builder
         currently (2015-07-06) depends on the fb:* prefixes on the elements. -->
    <xsl:template
            match="
                xf:model/xf:*[p:classes() = ('fr-service', 'fr-database-service')] |
                xf:model/xf:action[ends-with(@id, '-binding')] |
                xf:model/fr:action[@version = '2018.2'] |
                xf:model/fr:listener[@version = '2018.2']"
            mode="within-model">
        <xsl:element name="fb:{local-name()}">
            <xsl:apply-templates select="@* | node()" mode="#current"/>
        </xsl:element>
    </xsl:template>

    <!-- Disable all event handlers at design time... -->
    <xsl:template match="@ev:event | @event" mode="#all">
        <xsl:attribute name="fb:{local-name()}" select="."/>
    </xsl:template>
    <!--  ...except those under xbl:xbl which must be preserved -->
    <xsl:template
            match="@event[../@class = 'fr-design-time-preserve']"
            mode="within-xbl">
        <xsl:copy-of select="."/>
    </xsl:template>

    <!-- Mark section template binds and view as restricted for XPath functions -->
    <xsl:template
        match="
            xbl:binding[p:has-class('fr-section-component')]/xbl:implementation/xf:model/xf:bind[@id = 'fr-form-binds'] |
            xbl:binding[p:has-class('fr-section-component')]/xbl:template/xf:group[@id = 'fr-section-template-view']"
        mode="within-xbl">
        <xsl:copy>
            <xsl:apply-templates select="@*" mode="#current"/>
            <xsl:attribute name="xxf:functions" select="'restricted'"/>
            <xsl:apply-templates select="node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <!-- fr:section → fr:section/(@edit-ref, @xxf:update) -->
    <xsl:template match="fr:section" mode="within-body">
        <xsl:param name="section-level" as="xs:integer" tunnel="yes" select="1"/>
        <xsl:copy>
            <xsl:attribute name="edit-ref"/>
            <xsl:attribute name="xxf:update" select="'full'"/>
            <!-- Save current value of attributes that must not operate at design-time -->
            <xsl:for-each select="@open | @readonly | @page-size">
                <xsl:attribute name="fb:{local-name(.)}" select="."/>
            </xsl:for-each>
            <!-- Save current value of `@collapsible` as `@fb:collapsible` (converting from `@collapse` as well) -->
            <xsl:if test="exists(@collapse | @collapsible)"><xsl:attribute name="fb:collapsible" select="(@collapse | @collapsible)[1]"/></xsl:if>
            <!-- If "many" controls close all sections but the first -->
            <xsl:choose>
                <xsl:when test="$many-controls and empty(preceding::fr:section)">
                    <xsl:attribute name="open" select="'true'"/>
                </xsl:when>
                <xsl:when test="$many-controls and exists(preceding::fr:section)">
                    <xsl:attribute name="open" select="'false'"/>
                </xsl:when>
                <xsl:otherwise>
                    <!-- Q: Is this right? We save `@open` above, but should it operate at design-time? -->
                    <xsl:apply-templates select="@open"/>
                </xsl:otherwise>
            </xsl:choose>

            <xsl:attribute name="level" select="$section-level"/>
            <xsl:attribute name="base-level" select="1"/>

            <xsl:apply-templates select="(@* except (@level | @base-level | @open | @readonly | @page-size | @collapse | @collapsible)) | node()" mode="#current">
                <xsl:with-param name="section-level" select="$section-level + 1" tunnel="yes"/>
            </xsl:apply-templates>
        </xsl:copy>
    </xsl:template>

    <xsl:template match="fr:section/*[frf:isSectionTemplateContent(.)]" mode="within-body">
        <xsl:param name="section-level" as="xs:integer" tunnel="yes"/>
        <xsl:copy>
            <xsl:attribute name="base-level" select="$section-level"/>
            <xsl:apply-templates select="(@* except @base-level) | node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <xsl:template match="fr:grid" mode="within-body">
        <xsl:copy>
            <xsl:attribute name="edit-ref"/>
            <xsl:for-each select="@readonly">
                <xsl:attribute name="fb:{local-name(.)}" select="."/>
            </xsl:for-each>
            <xsl:apply-templates select="(@* except @readonly) | node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <!--
        - In read-only mode, mark top-level `xf:bind` elements as `readonly="true()"` (#5056)
        - Mark `fr-form-binds` (or first top-level `xf:bind`) as restricted for XPath functions (#7266)
    -->
    <xsl:template
        match="xf:bind[@id = 'fr-form-binds' or parent::xf:model]"
        mode="within-model">
        <!-- If there is an existing `readonly` formula, this will be handled by `xsl:apply-templates` below,
             which will cause `readonly` to be annotated as `fb:readonly`. -->
        <xsl:copy>
            <xsl:apply-templates select="@*" mode="#current"/>
            <xsl:if test="$is-readonly-mode and parent::xf:model">
                <xsl:attribute name="readonly">true()</xsl:attribute>
            </xsl:if>
            <xsl:if test="@id = 'fr-form-binds' or (parent::xf:model and empty(preceding-sibling::xf:bind))">
                <xsl:attribute name="xxf:functions" select="'restricted'"/>
            </xsl:if>
            <xsl:apply-templates select="node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <!-- Convert MIP names (attributes and nested elements) -->
    <!-- NOTE: We leave custom MIPs as they are. The user must not use fb:* custom MIPs. -->
    <xsl:template match="xf:bind/@relevant
                       | xf:bind/@readonly
                       | xf:bind/@constraint
                       | xf:bind/@calculate
                       | xf:bind/@xxf:default
                       | xf:bind/@fr:persist"
                  mode="within-model">
        <xsl:attribute name="fb:{local-name()}" select="."/>
    </xsl:template>

    <xsl:template match="xf:bind/xf:relevant
                       | xf:bind/xf:readonly
                       | xf:bind/xf:constraint
                       | xf:bind/xf:calculate
                       | xf:bind/xxf:default"
                  mode="within-model">
        <xsl:element name="fb:{local-name()}">
            <xsl:apply-templates select="@* | node()" mode="#current"/>
        </xsl:element>
    </xsl:template>

    <!-- https://github.com/orbeon/orbeon-forms/issues/6648 -->
    <xsl:template match="@class[xmlutils:maybeAVT(.)]" mode="within-body">
        <xsl:attribute name="fb:{local-name()}" select="."/>
    </xsl:template>

    <!-- Prevent fr:buttons from showing/running -->
    <xsl:template match="fr:buttons">
        <xf:group class="fr-buttons" ref="()">
            <xsl:apply-templates select="node()"/>
        </xf:group>
    </xsl:template>

    <xsl:template match="xbl:xbl[generate-id() = $xbl-ids]">
        <xsl:copy>
            <xsl:apply-templates select="@* | node()" mode="within-xbl"/>
        </xsl:copy>
    </xsl:template>

    <xsl:template match="xbl:binding" mode="within-xbl">
        <xsl:copy>
            <xsl:apply-templates select="@* | node()" mode="#current">
                <xsl:with-param
                    tunnel="yes"
                    name="library-name"
                    select="frf:findAppFromSectionTemplateUri(namespace-uri-for-prefix('component', .))"/>
            </xsl:apply-templates>
        </xsl:copy>
    </xsl:template>

    <xsl:template
        match="
            fr:databound-select1[@selection]        |
            fr:databound-select1-search[@selection] |
            fr:databound-select[@selection]         |
            fr:databound-select-search[@selection]"
        mode="within-body">
        <xsl:copy>
            <xsl:attribute name="fb:selection" select="@selection"/>
            <xsl:apply-templates select="@* except (@selection) | node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <xsl:template match="@selection[xmlutils:maybeAVT(.)]" mode="within-body">
        <xsl:attribute name="fb:selection" select="."/>
    </xsl:template>

    <!-- Mark non-databound selection controls whose choices come from a Dataset, Repeat, or custom XPath expression
         so Form Builder can display a muted source indicator inside empty inline choice containers -->
    <xsl:template
        match="
            *[
                empty(self::fr:databound-select1 | self::fr:databound-select1-search | self::fr:databound-select | self::fr:databound-select-search | self::fr:autocomplete) and
                exists(
                    xf:itemset[
                        exists(@fr:dataset | @fr:repeat) or (
                            exists(@ref) and
                            p:non-blank(@ref) and
                            not(starts-with(@ref, '$form-resources/'))
                        )
                    ]
                )
            ]"
        mode="within-body"
        priority="-0.25">
        <xsl:variable
            name="dyn-itemset"
            as="element(xf:itemset)"
            select="
                xf:itemset[
                    exists(@fr:dataset | @fr:repeat) or (
                        exists(@ref) and
                        p:non-blank(@ref) and
                        not(starts-with(@ref, '$form-resources/'))
                    )
                ][1]"/>
        <xsl:variable
            name="choices-source"
            as="xs:string"
            select="
                if (exists($dyn-itemset/@fr:dataset)) then
                    'dataset'
                else if (exists($dyn-itemset/@fr:repeat)) then
                    'repeat'
                else
                    'xpath'"/>
        <xsl:variable
            name="raw-detail"
            as="xs:string"
            select="
                if ($choices-source = 'dataset') then
                    normalize-space($dyn-itemset/@fr:dataset)
                else if ($choices-source = 'repeat') then
                    normalize-space($dyn-itemset/@fr:repeat)
                else
                    normalize-space($dyn-itemset/@ref)"/>
        <xsl:copy>
            <xsl:apply-templates select="@* except (@data-fb-choices-source, @data-fb-choices-detail)" mode="#current"/>
            <xsl:attribute name="data-fb-choices-source" select="$choices-source"/>
            <xsl:attribute name="data-fb-choices-detail" select="replace(replace($raw-detail, '\{', '{{'), '\}', '}}')"/>
            <xsl:apply-templates select="node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <!-- Stash Dataset, Repeat, and custom XPath `<xf:itemset>` attributes under `fb:*` at design time so the canvas
         does not evaluate runtime `$control` variables or `fr:dataset()` calls -->
    <xsl:template
        match="
            xf:itemset[
                exists(@fr:dataset | @fr:repeat) or (
                    exists(@ref) and
                    p:non-blank(@ref) and
                    not(starts-with(@ref, '$form-resources/')) and
                    empty(parent::fr:databound-select1 | parent::fr:databound-select1-search | parent::fr:databound-select | parent::fr:databound-select-search | parent::fr:autocomplete)
                )
            ]"
        mode="within-body">
        <xf:itemset ref="()">
            <xsl:if test="exists(@fr:dataset)">
                <xsl:attribute name="fb:dataset" select="@fr:dataset"/>
            </xsl:if>
            <xsl:if test="exists(@fr:repeat)">
                <xsl:attribute name="fb:repeat"        select="@fr:repeat"/>
                <xsl:attribute name="fb:label-control" select="@fr:label-control"/>
                <xsl:attribute name="fb:value-control" select="@fr:value-control"/>
                <xsl:if test="exists(@fr:hint-control)">
                    <xsl:attribute name="fb:hint-control" select="@fr:hint-control"/>
                </xsl:if>
            </xsl:if>
            <xsl:if test="empty(@fr:repeat)">
                <xsl:attribute name="fb:itemset-ref" select="@ref"/>
                <xsl:attribute name="fb:label-ref"   select="(xf:label/@value, xf:label/@ref)[1]"/>
                <xsl:attribute name="fb:value-ref"   select="(xf:value/@value, xf:value/@ref)[1]"/>
                <xsl:if test="exists(xf:hint)">
                    <xsl:attribute name="fb:hint-ref" select="(xf:hint/@value, xf:hint/@ref)[1]"/>
                </xsl:if>
            </xsl:if>
            <xf:label ref="label"/>
            <xf:value ref="value"/>
        </xf:itemset>
    </xsl:template>

    <!-- https://github.com/orbeon/orbeon-forms/issues/7291 -->
    <xsl:template
        match="@class"
        mode="within-xbl">
        <xsl:param name="library-name" as="xs:string?" tunnel="yes"/>
        <xsl:attribute
            name="class"
            select="
                (: Can happen for elements nested within `xbl:xbl` which are not nested within `xbl:binding`, as
                   we scope it above when matching on `xbl:binding`. :)
                if (exists($library-name)) then
                    frf:replaceVarReferencesWithFunctionCallsFromString(., ., true(), $library-name, ())
                else
                    ."/>
    </xsl:template>

    <xsl:template match="fr:section" mode="within-xbl">
        <xsl:param name="section-level" as="xs:integer" tunnel="yes" select="1"/>
        <xsl:copy>
            <xsl:attribute name="level" select="$section-level"/>
            <xsl:attribute name="xbl:attr" select="'base-level'"/>
            <xsl:apply-templates select="(@* except (@level | @xbl:attr)) | node()" mode="#current">
                <xsl:with-param name="section-level" select="$section-level + 1" tunnel="yes"/>
            </xsl:apply-templates>
        </xsl:copy>
    </xsl:template>

    <xsl:template match="fr:section/*[frf:isSectionTemplateContent(.)]" mode="within-xbl">
        <xsl:param name="section-level" as="xs:integer" tunnel="yes"/>
        <xsl:copy>
            <xsl:apply-templates select="@* except @base-level" mode="#current"/>
            <xsl:attribute name="base-level" select="$section-level"/>
            <xsl:apply-templates select="node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

</xsl:stylesheet>