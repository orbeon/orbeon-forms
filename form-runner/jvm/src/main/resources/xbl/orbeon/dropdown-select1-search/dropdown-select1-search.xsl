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
<xsl:transform
    version="2.0"
    xmlns:xh="http://www.w3.org/1999/xhtml"
    xmlns:xf="http://www.w3.org/2002/xforms"
    xmlns:xs="http://www.w3.org/2001/XMLSchema"
    xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
    xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
    xmlns:frf="java:org.orbeon.oxf.fr.FormRunner"
    xmlns:xbl="http://www.w3.org/ns/xbl"
    xmlns:xxbl="http://orbeon.org/oxf/xml/xbl"
    xmlns:OpenSelectSupport="java:org.orbeon.xbl.OpenSelectSupportJava"
    xmlns:OpenSelect1SearchSupport="java:org.orbeon.xbl.OpenSelect1SearchSupportJava">

    <xsl:template match="/*">
        <xsl:variable
            name="is-multiple"
            select="local-name(.) = ('select', 'dropdown-select-search', 'open-select')"/>
        <xsl:variable
            name="binding-id"
            select="if ($is-multiple) then 'fr-dropdown-select-search' else 'fr-dropdown-select1-search'"/>
        <xsl:variable
            name="select-id"
            select="if ($is-multiple) then 'select' else 'select1'"/>
        <xsl:variable
            name="is-open-elem"
            select="local-name(.) = ('open-select1-search', 'open-select1', 'open-select')"/>
        <xsl:variable
            name="has-open"
            select="$is-open-elem or exists(@selection)"/>
        <xsl:variable
            name="has-suggest-existing"
            select="@suggest-existing = 'true'"/>
        <xsl:variable
            name="has-open-or-suggest"
            select="$has-open or $has-suggest-existing"/>

        <xf:group id="root-group" appearance="xxf:internal">
            <xsl:copy-of select="namespace::*"/>

            <xsl:if test="$has-suggest-existing">
                <xf:model id="existing-values-model">
                    <xf:instance id="existing-values" xxf:exclude-result-prefixes="#all">
                        <_/>
                    </xf:instance>
                </xf:model>
            </xsl:if>

            <xf:var name="binding"             value="xxf:binding('{$binding-id}')"/>
            <xf:var name="disable-placeholder" value="fr:component-param-value('disable-placeholder') = 'true'"/>
            <xf:var name="placeholder"         value="fr:component-param-value('placeholder')"/>
            <xf:var name="min-input-length"    value="fr:component-param-value('min-input-length')"/>
            <xf:var name="show-value"          value="fr:component-param-value('show-value') = 'true'"/>
            <xf:var
                name="is-view-mode"
                value="
                    xxf:is-control-static-readonly('{$binding-id}'){
                        if ($is-multiple) then ' or fr:mode() = (''view'', ''pdf'')' else ''
                    }"/>
            <xf:var
                name="is-open-selection"
                value="{
                    if ($is-open-elem) then
                        'true()'
                    else if (exists(@selection)) then
                        'xxf:component-param-value(''selection'') = ''open'''
                    else
                        'false()'
                }"/>

            <xsl:if test="$has-suggest-existing">
                <xf:var name="suggest-init" value="not(fr:is-design-time())">
                    <xf:action event="xforms-enabled" if="$suggest-init and empty(instance('existing-values')/value)">
                        <xf:var
                            name="path-edge"
                            value="string-join($binding/ancestor-or-self::*[ancestor::form]/local-name(), '/')"/>
                        <xf:var
                            name="distinct-vals"
                            value="
                                OpenSelect1SearchSupport:distinctValuesForControl(
                                    fr:app-name(),
                                    fr:form-name(),
                                    string(fr:form-version()),
                                    $path-edge
                                )"/>
                        <xsl:choose>
                            <xsl:when test="$is-multiple">
                                <xf:insert
                                    context="instance('existing-values')"
                                    origin="
                                        for $v in distinct-values(for $raw in $distinct-vals return xxf:split($raw))
                                        return xf:element('value', (xf:attribute('label', OpenSelectSupport:decodeToken($v)), $v))"/>
                            </xsl:when>
                            <xsl:otherwise>
                                <xf:insert
                                    context="instance('existing-values')"
                                    origin="for $v in $distinct-vals return xf:element('value', $v)"/>
                            </xsl:otherwise>
                        </xsl:choose>
                    </xf:action>
                </xf:var>
            </xsl:if>

            <!-- Internal selection control needed when open/suggest deduplication is active -->
            <xsl:if test="$has-open-or-suggest">
                <xsl:element name="{if ($is-multiple) then 'xf:select' else 'xf:select1'}">
                    <xsl:attribute name="id">internal-select1</xsl:attribute>
                    <xsl:attribute name="ref">$binding</xsl:attribute>
                    <xsl:attribute name="appearance">xxf:internal</xsl:attribute>
                    <xbl:content includes=":root > xf|itemset, :root > xf|item, :root > xf|choices"/>
                </xsl:element>

                <xf:var name="static-items"        value="xxf:itemset('internal-select1', 'xml')//item[exists(value)]"/>
                <xf:var name="static-values-lower" value="$static-items/value/lower-case(string(.))"/>
                <xf:var name="static-labels-lower" value="$static-items/label/lower-case(string(.))"/>
                <xf:var
                    name="existing-items"
                    value="{
                        if ($has-suggest-existing) then
                            'instance(''existing-values'')/value[not(lower-case(string((@label, .)[1])) = ($static-values-lower, $static-labels-lower)) and not(lower-case(string(.)) = $static-values-lower)]'
                        else
                            '()'
                    }"/>
                <xf:var
                    name="all-known-values"
                    value="($static-items/value/string(.), $existing-items/string(.))"/>

                <xf:action event="fr-apply-change" observer="root-group" target="root-group">
                    <xf:var name="incoming" value="string(event('fr-value'))"/>
                    <xsl:choose>
                        <xsl:when test="$is-multiple">
                            <xf:setvalue
                                ref="$binding"
                                value="
                                    if ($is-open-selection) then
                                        $incoming
                                    else
                                        string-join(xxf:split($incoming)[. = $all-known-values], ' ')"/>
                        </xsl:when>
                        <xsl:otherwise>
                            <xf:setvalue
                                if="$is-open-selection or xxf:is-blank($incoming) or $incoming = $all-known-values"
                                ref="$binding"
                                value="$incoming"/>
                        </xsl:otherwise>
                    </xsl:choose>
                </xf:action>
            </xsl:if>

            <!-- Interactive native <select> (hidden on client and replaced by PopoverSelectPicker) -->
            <xsl:element name="{if ($is-multiple) then 'xf:select' else 'xf:select1'}">
                <xsl:attribute name="appearance">minimal</xsl:attribute>
                <xsl:attribute name="ref">
                    <xsl:value-of select="if ($is-multiple) then '$binding[not($is-view-mode)]' else '$binding'"/>
                </xsl:attribute>
                <xsl:attribute name="id"><xsl:value-of select="$select-id"/></xsl:attribute>
                <xsl:choose>
                    <xsl:when test="$has-open-or-suggest">
                        <xsl:attribute name="xxf:encrypt-item-values">false</xsl:attribute>
                        <xsl:attribute name="xbl:attr">autocomplete xxf:readonly-appearance</xsl:attribute>
                        <xsl:attribute name="data-use-fr-change">true</xsl:attribute>
                        <xsl:attribute name="data-is-open-selection">{$is-open-selection}</xsl:attribute>
                    </xsl:when>
                    <xsl:otherwise>
                        <xsl:attribute name="xbl:attr">xxf:encrypt-item-values autocomplete xxf:readonly-appearance</xsl:attribute>
                    </xsl:otherwise>
                </xsl:choose>
                <xsl:if test="$is-multiple">
                    <xsl:attribute name="data-is-multiple">true</xsl:attribute>
                </xsl:if>
                <xsl:attribute name="data-placeholder">{
                    if ($disable-placeholder) then
                        ''
                    else if (xxf:non-blank($placeholder)) then
                        $placeholder
                    else if (xxf:label-appearance('<xsl:value-of select="$select-id"/>') = 'minimal') then
                        xxf:label('<xsl:value-of select="$select-id"/>')
                    else
                        xxf:r('components.labels.please-select', '|fr-fr-resources|')
                }</xsl:attribute>
                <xsl:attribute name="data-min-input-length">{$min-input-length}</xsl:attribute>
                <xsl:attribute name="data-show-value">{$show-value}</xsl:attribute>

                <xsl:if test="not($is-multiple)">
                    <xf:itemset ref="''[not($disable-placeholder)]">
                        <xf:label/>
                        <xf:value/>
                    </xf:itemset>
                </xsl:if>

                <xbl:content includes=":root > xf|itemset, :root > xf|item, :root > xf|choices"/>

                <xsl:if test="$has-suggest-existing">
                    <xf:itemset ref="$existing-items">
                        <xf:label ref="(@label, .)[1]"/>
                        <xf:value ref="."/>
                    </xf:itemset>
                </xsl:if>

                <xsl:if test="$has-open and not($is-multiple)">
                    <xf:itemset ref="$binding[$is-open-selection and xxf:non-blank() and not(string(.) = $all-known-values)]">
                        <xf:label ref="."/>
                        <xf:value ref="."/>
                    </xf:itemset>
                </xsl:if>

                <!-- Forward events -->
                <xf:dispatch
                    event="xforms-select xforms-deselect"
                    propagate="stop"
                    targetid="{$binding-id}"
                    name="{{event('xxf:type')}}">
                    <xf:property name="xxf:item-value" value="event('xxf:item-value')"/>
                </xf:dispatch>
            </xsl:element>

            <!-- Static pills in view / PDF mode for multiple selection -->
            <xsl:if test="$is-multiple">
                <xsl:if test="not($has-open-or-suggest)">
                    <xf:select id="internal-select1" ref="$binding[$is-view-mode]" appearance="xxf:internal">
                        <xbl:content includes=":root > xf|itemset, :root > xf|item, :root > xf|choices"/>
                    </xf:select>
                </xsl:if>
                <xh:div class="fr-select-static-pills-container{{' xforms-hidden'[not($is-view-mode)]}}">
                    <xh:span class="fr-databound-select-static-pills">
                        <xf:repeat ref="xxf:split(string($binding))[$is-view-mode]">
                            <xf:var name="v" value="."/>
                            <xh:span class="fr-databound-select-pill">
                                <xf:output
                                    class="fr-databound-select-pill-label"
                                    value="(xxf:itemset('internal-select1', 'xml')//item[value = $v]/label/string(), OpenSelectSupport:decodeToken($v))[1]"/>
                            </xh:span>
                        </xf:repeat>
                    </xh:span>
                </xh:div>
            </xsl:if>

            <xf:group ref="$binding[not($is-view-mode)]" appearance="xxf:internal">
                <xh:span
                    class="fr-select1-picker-data xforms-hidden"
                    hidden="hidden"
                    data-itemset="{{xxf:itemset('{$select-id}', 'json', false())}}"
                    data-raw-values="{{
                        if ($show-value) then
                            concat(
                                '[',
                                string-join(
                                    for $v in xxf:itemset('{$select-id}', 'xml', false())//item[exists(value)]/value/string()
                                    return concat('&quot;', replace(replace($v, '\\', '\\\\'), '&quot;', '\\&quot;'), '&quot;'),
                                    ','
                                ),
                                ']'
                            )
                        else
                            ''
                    }}"
                    data-bound-value="{if ($has-open-or-suggest) then '{string($binding)}' else ''}"
                    data-is-open-selection="{{$is-open-selection}}"
                    data-search-placeholder="{{xxf:r('components.select-picker.search-placeholder', '|fr-fr-resources|')}}"
                    data-open-search-placeholder="{{xxf:r('components.select-picker.open-search-placeholder', '|fr-fr-resources|')}}"
                    data-no-results="{{xxf:r('components.select-picker.no-results', '|fr-fr-resources|')}}"
                    data-all-label="{{xxf:r('components.select-picker.all', '|fr-fr-resources|')}}"
                    data-min-input-label="{{xxf:r('components.select-picker.min-input-length', '|fr-fr-resources|')}}"
                    data-clear-label="{{xxf:r('components.select-picker.clear', '|fr-fr-resources|')}}"/>
            </xf:group>

        </xf:group>
    </xsl:template>

</xsl:transform>
