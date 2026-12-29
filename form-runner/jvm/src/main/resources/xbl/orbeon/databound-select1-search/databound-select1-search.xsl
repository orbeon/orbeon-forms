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
    xmlns:OpenSelectSupport="java:org.orbeon.xbl.OpenSelectSupportJava">

    <xsl:template match="/*">

        <xsl:variable name="is-multiple" select="local-name(.) = ('databound-select', 'databound-select-search')"/>
        <xsl:variable name="binding-id"  select="if ($is-multiple) then 'fr-databound-select-search' else 'fr-databound-select1-search'"/>

        <xf:group appearance="xxf:internal" id="view">
            <xsl:copy-of select="namespace::*"/>
            <xf:model>

                <xf:instance id="local">
                    <_>
                        <resource-attr><xsl:value-of select="@resource"/></resource-attr>
                        <resource/>
                        <label/>
                        <service-supports-paging><xsl:value-of select="@service-supports-paging"/></service-supports-paging>
                        <is-last-page-ref><xsl:value-of select="@is-last-page"/></is-last-page-ref>
                        <itemset-ref><xsl:value-of select="xf:itemset/@ref"/></itemset-ref>
                        <label-ref><xsl:value-of select="xf:itemset/xf:label/@ref"/></label-ref>
                        <value-ref><xsl:value-of select="xf:itemset/xf:value/@ref"/></value-ref>
                        <hint-ref><xsl:value-of select="xf:itemset/xf:hint/@ref"/></hint-ref>
                        <submission-status/>
                    </_>
                </xf:instance>

                <xf:instance id="result-raw" ><_/></xf:instance>
                <xf:instance id="result-json"><_/></xf:instance>

                <xf:var name="binding"                   value="xxf:binding('{$binding-id}')"/>
                <xf:var name="auto-select-unique-choice" value="xxf:component-param-value('auto-select-unique-choice') = 'true'"/>
                <xf:var name="service-performs-search"   value="xxf:component-param-value('service-performs-search') = 'true'"/>
                <xf:var name="open-selection"            value="xxf:component-param-value('selection')"/>
                <xf:var name="is-open-selection"         value="$open-selection = 'open'"/>
                <xf:var name="is-multiple"               value="{if ($is-multiple) then 'true()' else 'false()'}"/>

                <xf:submission
                    id="get-result"
                    xxf:internal-services="restricted"
                    method="get"
                    resource="{{event('fr-resource')}}"
                    replace="instance"
                    instance="result-raw"
                    serialization="none"
                    mode="{{if (fr:is-browser-environment()) then 'asynchronous' else 'synchronous'}}">
                    <xf:header>
                        <xf:name>User-Agent</xf:name>
                        <xf:value>OrbeonForms</xf:value>
                    </xf:header>

                    <xf:action event="xforms-submit-done">
                        <xf:setvalue ref="instance('local')/submission-status">success</xf:setvalue>
                    </xf:action>
                    <xf:action event="xforms-submit-error">
                        <xf:var
                            name="is-search-not-found"
                            value="$service-performs-search and event('fr-for') = 'fr-search' and event('response-status-code') = 404"/>
                        <xf:action if="$is-search-not-found">
                            <xf:setvalue ref="instance('local')/submission-status">success</xf:setvalue>
                            <xf:insert ref="instance('result-raw')" origin="xf:element('_')"/>
                        </xf:action>
                        <xf:action if="not($is-search-not-found)">
                            <xf:setvalue ref="instance('local')/submission-status">failure</xf:setvalue>
                            <xf:action type="xpath">
                                fr:run-process-by-name('oxf.fr.detail.process', 'action-action-error')
                            </xf:action>
                        </xf:action>
                        <xf:action if="event('fr-for') = 'fr-search'" type="javascript">
                            <xf:body>
                                var i = ORBEON.xforms.XBL.instanceForControl(this);
                                if (i) i.updateSuggestions('[]', 'true');
                            </xf:body>
                        </xf:action>
                    </xf:action>

                    <xf:action event="xforms-submit-done" if="event('fr-for') = 'enabled-or-changed'">

                        <!-- Set or clear the initial value and label if needed upon initial load or resource URL change -->
                        <xf:var name="label-from" value="event('label-from')"/>

                        <xf:var name="items"               value="instance('result-raw')/xxf:evaluate(instance('local')/itemset-ref)"/>
                        <xf:var name="current-item"        value="$items[xxf:evaluate(instance('local')/value-ref) = $binding]"/>
                        <xf:var name="current-impossible"  value="not($is-open-selection) and
                                                                  not($is-multiple) and
                                                                  xxf:non-blank($binding) and
                                                                  empty($current-item)"/>
                        <xf:var name="current-label"       value="($current-item/xxf:evaluate(instance('local')/label-ref)[xxf:non-blank()], string($binding)[$is-open-selection])[1]"/>
                        <xf:var name="unique-choice"       value="count($items) = 1 and
                                                                  $auto-select-unique-choice and
                                                                  (not($is-open-selection) or xxf:is-blank($binding))
                                                                  and not(xxf:readonly($binding))"/>
                        <xf:var name="unique-choice-value" value="if ($unique-choice) then $items/xxf:evaluate(instance('local')/value-ref) else ()"/>
                        <xf:var name="unique-choice-label" value="if ($unique-choice) then $items/xxf:evaluate(instance('local')/label-ref) else ()"/>

                        <xf:action if="$label-from = 'service' and not($is-multiple)">
                            <xf:setvalue ref="$binding/@label"         value="$current-label" if="not(xxf:readonly($binding))"/>
                            <xf:setvalue ref="instance('local')/label" value="$current-label"/>
                        </xf:action>
                        <xf:action if="not(xxf:readonly($binding)) and $current-impossible">
                            <xf:setvalue ref="$binding"/>
                            <xf:setvalue ref="$binding/@label"/>
                            <xf:setvalue ref="instance('local')/label"/>
                        </xf:action>
                        <xf:action if="$unique-choice">
                            <xf:setvalue ref="$binding"                value="$unique-choice-value"/>
                            <xf:setvalue ref="$binding/@label"         value="$unique-choice-label"/>
                            <xf:setvalue ref="instance('local')/label" value="$unique-choice-label"/>
                        </xf:action>
                    </xf:action>

                    <xf:action event="xforms-submit-done" if="event('fr-for') = 'fr-search'">

                        <!-- Build JSON array of suggestions for PopoverSelectPicker -->
                        <xf:delete ref="instance('result-json')/*"/>
                        <xf:var name="items" value="instance('result-raw')/xxf:evaluate(instance('local')/itemset-ref)"/>
                        <xf:insert
                            ref="instance('result-json')"
                            origin="
                                xf:element(
                                    '_',
                                    (
                                        xf:attribute('type', 'array'),
                                        for $item in $items return
                                            xf:element(
                                                '_',
                                                (
                                                    xf:attribute('type', 'object'),
                                                    xf:element  ('id'  , string($item/xxf:evaluate(instance('local')/value-ref))),
                                                    xf:element  ('text', string($item/xxf:evaluate(instance('local')/label-ref))),
                                                    let $hint-ref   := instance('local')/hint-ref,
                                                        $hint-value := if (xxf:non-blank($hint-ref)) then $item/xxf:evaluate($hint-ref) else ()
                                                    return
                                                        if (xxf:non-blank($hint-value)) then
                                                            xf:element('hint', string($hint-value))
                                                        else ()
                                                )
                                            )
                                    )
                                )"/>

                        <xf:var
                            name="is-last-page"
                            value="
                                if (instance('local')/service-supports-paging = 'true')
                                then instance('result-raw')/xxf:evaluate(instance('local')/is-last-page-ref)
                                else 'true'"/>

                        <xf:action type="javascript">
                            <xf:param name="results"    value="xxf:xml-to-json(instance('result-json'))"/>
                            <xf:param name="isLastPage" value="$is-last-page"/>
                            <xf:body>
                                var i = ORBEON.xforms.XBL.instanceForControl(this);
                                if (i) i.updateSuggestions(results, isLastPage);
                            </xf:body>
                        </xf:action>
                    </xf:action>

                </xf:submission>

            </xf:model>

            <!-- Maintain `instance('local')/label` and do auto-selection -->
            <xf:group appearance="xxf:internal">
                <xf:var
                    name="maybe-open-selection"
                    value="{
                        if (exists(@selection) and string(xf:itemset/xf:label/@ref) = string(xf:itemset/xf:value/@ref))
                        then 'true()'
                        else 'false()'
                    }"/>
                <xf:var
                    name="label-from"
                    value="
                             if (exists($binding/@label)) then 'bound-label' (: means `$service-performs-search or $store-label` :)
                        else if ($maybe-open-selection)   then 'bound-value'
                        else                                   'service'"/>
                <xf:var
                    name="bound-label-or-value"
                    value="
                             if ($label-from = 'bound-label') then $binding/@label
                        else if ($label-from = 'bound-value') then $binding
                        else                                       ()">
                    <xf:action
                        if="exists($bound-label-or-value)"
                        event="xforms-value-changed xforms-enabled">
                        <xf:setvalue
                            ref="$binding/@label"
                            value="$bound-label-or-value"/>
                        <xf:setvalue
                            ref="instance('local')/label"
                            value="$bound-label-or-value"/>
                    </xf:action>
                </xf:var>
                <xf:group appearance="xxf:internal" xxbl:scope="outer">
                    <xf:var name="fr-search-value"/>
                    <xf:var name="fr-search-page"/>
                    <xf:var name="resource-attr"  ><xxf:value xxbl:scope="inner" value="instance('local')/resource-attr"/></xf:var>
                    <xf:var name="resource"                                      value="if (fr:is-design-time()) then () else xxf:evaluate-avt($resource-attr)">
                        <xf:action event="xforms-value-changed xforms-enabled">

                            <xf:action xxbl:scope="inner" if="xxf:is-blank($binding)">
                                <xf:setvalue ref="$binding/@label" if="not(xxf:readonly($binding))"/>
                                <xf:setvalue ref="instance('local')/label"/>
                            </xf:action>

                            <!-- Call service upon initialization if needed -->
                            <xf:action xxbl:scope="inner">

                                <xf:var
                                    name="must-run-service"
                                    value="
                                        not(fr:is-design-time()) and
                                        not(
                                            xxf:non-blank($binding) and exists($binding/@label[xxf:non-blank()])
                                        ) and
                                        not(
                                            xxf:non-blank($binding) and $label-from = 'bound-value'
                                        ) and
                                        not(
                                            xxf:is-blank($binding) and not($auto-select-unique-choice)
                                        ) and
                                        not(
                                            xxf:is-blank($binding) and xxf:readonly($binding)
                                        )"/>

                                <xf:action if="$must-run-service">
                                    <xf:var name="resource"><xxf:value xxbl:scope="outer" value="$resource"/></xf:var>
                                    <xf:send submission="get-result">
                                        <xf:property name="fr-resource" value="$resource"/>
                                        <xf:property name="fr-for"      value="'enabled-or-changed'" xxf:tunnel="true"/>
                                        <xf:property name="label-from"  value="$label-from"          xxf:tunnel="true"/>
                                    </xf:send>
                                </xf:action>
                            </xf:action>
                        </xf:action>
                    </xf:var>
                </xf:group>
            </xf:group>

            <xf:action event="fr-update-resource">
                <xf:action xxbl:scope="outer">
                    <xf:var name="fr-search-value"><xxf:value xxbl:scope="inner" value="event('fr-search-value')"/></xf:var>
                    <xf:var name="fr-search-page" ><xxf:value xxbl:scope="inner" value="event('fr-search-page')"/></xf:var>
                    <xf:var name="resource-attr"  ><xxf:value xxbl:scope="inner" value="instance('local')/resource-attr"/></xf:var>
                    <xf:var name="resource"                                      value="xxf:evaluate-avt($resource-attr)"/>
                    <xf:action xxbl:scope="inner">
                        <xf:var name="resource"><xxf:value xxbl:scope="outer" value="$resource"/></xf:var>
                        <xf:setvalue ref="instance('local')/resource" value="$resource"/>
                    </xf:action>
                </xf:action>
            </xf:action>

            <xsl:variable name="service-performs-search" select="@service-performs-search/string() = 'true'"/>
            <xf:var       name="binding"                 value="xxf:binding('{$binding-id}')"/>
            <xf:var       name="view"                    value="xxf:is-control-static-readonly('{$binding-id}') or fr:mode() = ('view', 'pdf')"/>
            <xf:var       name="disable-placeholder"     value="fr:component-param-value('disable-placeholder') = 'true'"/>
            <xf:var       name="min-input-length"        value="fr:component-param-value('min-input-length')"/>
            <xf:var       name="show-value"              value="fr:component-param-value('show-value') = 'true'"/>
            <xf:var
                name="selected-items-json"
                value="
                    xxf:xml-to-json(
                        xf:element('_', (
                            xf:attribute('type', 'array'),
                            if ($is-multiple) then (
                                let $result-items := instance('result-raw')/xxf:evaluate(instance('local')/itemset-ref)
                                return
                                    for $v in xxf:split($binding)
                                    return
                                        let $matched := $result-items[xxf:evaluate(instance('local')/value-ref) = $v]
                                        return
                                            if (exists($matched)) then
                                                xf:element('_', (
                                                    xf:attribute('type', 'object'),
                                                    xf:element('id',   string($matched[1]/xxf:evaluate(instance('local')/value-ref))),
                                                    xf:element('text', string($matched[1]/xxf:evaluate(instance('local')/label-ref)))
                                                ))
                                            else if ($is-open-selection) then
                                                xf:element('_', (
                                                    xf:attribute('type', 'object'),
                                                    xf:element('id',   $v),
                                                    xf:element('text', OpenSelectSupport:decodeToken($v))
                                                ))
                                            else ()
                            ) else if (xxf:non-blank($binding)) then
                                (: For single selection, use `instance('local')/label`, which might come from
                                   the stored `@label` attribute, if available, without a service call. :)
                                xf:element('_', (
                                    xf:attribute('type', 'object'),
                                    xf:element('id',   string($binding)),
                                    xf:element('text', (string(instance('local')/label)[xxf:non-blank()], string($binding))[1])
                                ))
                            else ()
                        ))
                    )
                "/>

            <!-- Internal `xf:select1` / `xf:select` so form author can access the itemset with `xxf:itemset()` -->
            <xf:var name="result-raw" xxbl:scope="outer">
                <xf:action event="xforms-value-changed" propagate="stop"/>
                <xxf:value value="instance('result-raw')" xxbl:scope="inner"/>
            </xf:var>
            <xsl:element name="{if ($is-multiple) then 'xf:select' else 'xf:select1'}">
                <xsl:attribute name="id">internal-select1</xsl:attribute>
                <xsl:attribute name="ref">$binding</xsl:attribute>
                <xsl:attribute name="appearance">xxf:internal</xsl:attribute>
                <xf:choices context="$result-raw" xxbl:scope="outer">
                    <xbl:content includes=":root > xf|itemset, :root > xf|item, :root > xf|choices"/>
                </xf:choices>
            </xsl:element>

            <!-- Update the label when the itemset changes, e.g. on language change -->
            <xf:var
                name="current-label-from-itemset"
                value="(xxf:itemset('internal-select1', 'xml')/itemset/choices/item[value = $binding]/label/string()[xxf:non-blank()], string($binding)[$is-open-selection])[1]">
                <xf:action event="xforms-value-changed">
                    <xf:setvalue if="exists($binding/@label) and not(xxf:readonly($binding))"
                                 ref="$binding/@label"         value="$current-label-from-itemset"/>
                    <xf:setvalue ref="instance('local')/label" value="$current-label-from-itemset"/>
                </xf:action>
            </xf:var>

            <xf:group
                ref="if (not($view)) then . else ()"
                xxf:element="span"
                class="{{'fr-service-error'[instance('local')/submission-status = 'failure']}}"
                data-placeholder="{{
                    if (xxf:label-appearance('{$binding-id}') = 'minimal') then
                        xxf:label('{$binding-id}')
                    else if ($disable-placeholder) then
                        ''
                    else
                        xxf:r('components.labels.please-select', '|fr-fr-resources|')
                }}"
                data-service-performs-search="{$service-performs-search}"
                data-is-multiple="{$is-multiple}"
                data-min-input-length="{{$min-input-length}}"
                data-show-value="{{$show-value}}"
                data-selected-items="{{$selected-items-json}}"
                data-is-open-selection="{{$is-open-selection}}"
                data-search-placeholder="{{xxf:r('components.select-picker.search-placeholder', '|fr-fr-resources|')}}"
                data-open-search-placeholder="{{xxf:r('components.select-picker.open-search-placeholder', '|fr-fr-resources|')}}"
                data-no-results="{{xxf:r('components.select-picker.no-results', '|fr-fr-resources|')}}"
                data-all-label="{{xxf:r('components.select-picker.all', '|fr-fr-resources|')}}"
                data-loading-label="{{xxf:r('components.select-picker.loading', '|fr-fr-resources|')}}"
                data-load-more-label="{{xxf:r('components.select-picker.load-more', '|fr-fr-resources|')}}"
                data-min-input-label="{{xxf:r('components.select-picker.min-input-length', '|fr-fr-resources|')}}"
                data-clear-label="{{xxf:r('components.select-picker.clear', '|fr-fr-resources|')}}">

                <xh:select id="select1"/>

            </xf:group>
            <xsl:choose>
                <xsl:when test="$is-multiple">
                    <xh:div class="fr-databound-select-pills-container{{' xforms-hidden'[not($view)]}}">
                        <xh:span class="fr-databound-select-static-pills">
                            <xf:repeat ref="xxf:split(string($binding))[$view]">
                                <xf:var name="v" value="."/>
                                <xh:span class="fr-databound-select-pill">
                                    <xf:output
                                        class="fr-databound-select-pill-label"
                                        value="(xxf:itemset('internal-select1', 'xml')/itemset/choices/item[value = $v]/label/string(), OpenSelectSupport:decodeToken($v))[1]"/>
                                </xh:span>
                            </xf:repeat>
                        </xh:span>
                    </xh:div>
                </xsl:when>
                <xsl:otherwise>
                    <xf:input ref="if ($view) then instance('local')/label/string() else ()"/>
                </xsl:otherwise>
            </xsl:choose>
        </xf:group>
    </xsl:template>

</xsl:transform>
