<xsl:stylesheet
    version="2.0"
    xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
    xmlns:xs="http://www.w3.org/2001/XMLSchema"
    xmlns:xf="http://www.w3.org/2002/xforms"
    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
    xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
    xmlns:xh="http://www.w3.org/1999/xhtml"
    xmlns:xbl="http://www.w3.org/ns/xbl"
    xmlns:frf="java:org.orbeon.oxf.fr.FormRunner"
    xmlns:p="http://www.orbeon.com/oxf/pipeline"
    xmlns:map="http://www.w3.org/2005/xpath-functions/map"
    xmlns:array="http://www.w3.org/2005/xpath-functions/array">

    <xsl:import href="functions.xsl"/>

    <!-- Legacy `field-width` is translated to `fr:c/@horizontal-align` in `section-and-grid.xsl` -->
    <xsl:template match="fr:c/*/@field-width" mode="within-grid"/>

    <xsl:variable
        name="controls-roots-for-pdf-appearance"
        select="
            if ($is-pdf-mode and not($use-pdf-template)) then
                (
                    $body,
                    /xh:html/xh:head/xbl:xbl/xbl:binding[p:has-class('fr-section-component')]/xbl:template
                )
            else
                ()"/>

    <!-- For now only support `xf:select1[appearance ~= dropdown]` and `xf:select1[appearance ~= search]`. The databound
         controls (`fr:databound-select1` and `fr:databound-select1-search`) don't currently have an `xf:select1`
         representation. -->
    <xsl:variable
        name="controls-to-check-for-pdf-appearance"
        select="$controls-roots-for-pdf-appearance//(
            fr:dropdown-select1         | (: output as `fr:dropdown-select1` or `xf:select1[appearance ~= dropdown]` :)
            fr:dropdown-select1-search  | (: output as `xf:select1[appearance ~= search]`                            :)
            fr:dropdown-select-search   | (: output as `xf:select[appearance ~= search]`                             :)
            xf:select1[
                p:split(@appearance) = ('dropdown', 'search')
            ] |
            xf:select[
                p:split(@appearance) = 'search'
            ]
        )[
            exists(@fr:pdf-appearance) or
            exists(
                map:get(
                    $select1-pdf-appearances,
                    fr:direct-name-for-select1-element(.)
                )
            )
        ]"/>

    <xsl:variable
        name="controls-to-check-for-pdf-appearance-ids"
        select="$controls-to-check-for-pdf-appearance/generate-id()"/>

    <!-- Convert `xf:input` of type `date` and `time` to `fr:date` and `fr:time` -->
    <xsl:template
        mode="within-grid"
        match="xf:input[@bind]">
        <xsl:param name="binds-root" tunnel="yes"/>
        <xsl:variable name="bind-id" select="@bind"/>
        <xsl:choose>
            <xsl:when test="
                exists(
                    $binds-root//xf:bind[
                        @id = $bind-id and (
                            (@type, xf:type) = ('xf:date', 'xs:date')
                        )
                    ]
                )">
                <fr:date>
                    <xsl:choose>
                        <xsl:when test="$is-static-readonly and ($is-pdf-mode or not($date-native-picker = 'always'))">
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
                    <!-- See other comment further "Q: Do we really need this?" -->
                    <xsl:if test="empty(xf:alert)">
                        <xf:alert ref="xxf:r('detail.labels.alert', '|fr-fr-resources|')"/>
                    </xsl:if>
                </fr:date>
            </xsl:when>
            <xsl:when test="
                exists(
                    $binds-root//xf:bind[
                        @id = $bind-id and
                        (@type, xf:type) = ('xf:time', 'xs:time')
                    ]
                )">
                <fr:time>
                    <xsl:choose>
                        <xsl:when test="$is-static-readonly and ($is-pdf-mode or not($time-native-picker = 'always'))">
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
                    <!-- See other comment further "Q: Do we really need this?" -->
                    <xsl:if test="empty(xf:alert)">
                        <xf:alert ref="xxf:r('detail.labels.alert', '|fr-fr-resources|')"/>
                    </xsl:if>
                </fr:time>
            </xsl:when>
            <xsl:otherwise>
                <xsl:next-match/>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:template>

    <!-- NOTE: The `xf:label` rule below matches `select1` controls and if it matches this one won't match. But we shouldn't have
         common cases where the `xf:label` is missing as Form Builder adds that element. -->
    <xsl:template
        match="
            fr:*      [generate-id() = $controls-to-check-for-pdf-appearance-ids] |
            xf:select1[generate-id() = $controls-to-check-for-pdf-appearance-ids] |
            xf:select [generate-id() = $controls-to-check-for-pdf-appearance-ids]"
        mode="within-grid">
        <xsl:element name="{if (frf:isMultipleSelectionControl(local-name(.))) then 'xf:select' else 'xf:select1'}">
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
            <xsl:apply-templates select="@* except (@appearance, @fr:pdf-appearance)" mode="#current"/>
            <xsl:attribute name="appearance" select="(@fr:pdf-appearance, map:get($select1-pdf-appearances, fr:direct-name-for-select1-element(.)))[1]"/>
            <xsl:apply-templates select="node()" mode="#current"/>
        </xsl:element>
    </xsl:template>

    <!--
        This should not conflict with other rules, which apply to:

        1. PDF modes and
        2. dynamic selection controls

        We add an alert, and we need to target:

        - controls with static items but that are NOT open selection
        - Boolean selection controls
        - controls that can be the target of itemset actions, INCLUDING open selection

        The combination of those is included in `$choice-validation-selection-control-names`.

        See https://github.com/orbeon/orbeon-forms/issues/6008

        Set priority a little higher, see https://github.com/orbeon/orbeon-forms/issues/6709.
     -->
    <xsl:template
        mode="within-grid"
        match="*[$validate-selection-controls-choices and frf:isMaybeSelectionControl(.)]"
        priority="10"
    >
        <xsl:param name="choice-validation-selection-control-names" tunnel="yes"/>
        <xsl:variable name="is-multiple" select="frf:isMultipleSelectionControl(local-name(.))"/>
        <xsl:choose>
            <xsl:when test="frf:controlNameFromId(@id) = $choice-validation-selection-control-names">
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
                        <xf:alert
                            ref="
                                xxf:format-message(
                                    xxf:r(
                                        'detail.labels.alert-out-of-range{'-multiple'[$is-multiple]}',
                                        '|fr-fr-resources|'
                                    ),
                                    (
                                        string(.)
                                    )
                                )"
                            validation="{frf:controlNameFromId(@id)}-choice-constraint"/>
                </xsl:copy>
                <xf:trigger
                    class="fr-clear-out-of-range"
                    appearance="xxf:mini"
                    ref=".[xxf:visited('{@id}') and xxf:failed-validations(xxf:binding('{@id}')) = concat(frf:controlNameFromId('{@id}'), '-choice-constraint')]">
                    <xf:label ref="xxf:r('detail.labels.clear-out-of-range', '|fr-fr-resources|')"/>
                    <xf:action event="DOMActivate">
                        <xsl:choose>
                            <xsl:when test="$is-multiple">
                                <xf:setvalue
                                    ref="xxf:binding('{@id}')"
                                    value="
                                        let $itemset-values := xxf:itemset('{@id}', 'xml')//value/string()
                                        return
                                            string-join(
                                                xxf:split(string(.))[
                                                    . = $itemset-values
                                                ],
                                                ' '
                                            )"/>
                            </xsl:when>
                            <xsl:otherwise>
                                <xf:setvalue
                                    ref="xxf:binding('{@id}')"/>
                            </xsl:otherwise>
                        </xsl:choose>
                    </xf:action>
                </xf:trigger>
            </xsl:when>
            <xsl:otherwise>
                <xsl:next-match/>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:template>

    <xsl:template
        match="xf:output[(exists(xf:label) or (exists(@id) and exists(ancestor::fr:grid[1]/fr:c/xf:label[@for = current()/@id]))) and empty(@appearance) and empty(@mediatype)]"
        mode="within-grid">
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
            <xsl:for-each select="$calculated-value-appearance[. != 'full']"><!-- `full` is the default so don't bother adding the attribute in this case -->
                <xsl:attribute name="appearance" select="."/>
            </xsl:for-each>
            <xsl:apply-templates select="@* | node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <!-- See also `fb.ControlOps` for the renaming part -->
    <xsl:template
        match="fr:number[exists(@prefix | @suffix)] | fr:currency[exists(@prefix | @suffix)] | fr:percentage[exists(@prefix | @suffix)]"
        mode="within-grid">
        <xsl:param name="library-name" as="xs:string?" tunnel="yes"/>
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
            <xsl:for-each select="@prefix | @suffix">
                <xsl:attribute name="{name(.)}" select="frf:replaceVarReferencesWithFunctionCallsFromString(., ., true(), $library-name, ())"/>
            </xsl:for-each>
            <xsl:apply-templates select="@* except (@prefix | @suffix) | node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <!-- See also `fb.ControlOps` for the renaming part -->
    <xsl:template
        match="fr:range[exists(@start | @end | @step | @prefix | @suffix)] | xf:range[exists(@start | @end | @step | @prefix | @suffix)]"
        mode="within-grid">
        <xsl:param name="library-name" as="xs:string?" tunnel="yes"/>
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
            <!-- As calls below can generate `frf:controlVariableValue()` -->
            <xsl:namespace name="frf" select="'java:org.orbeon.oxf.fr.FormRunner'"/>
            <xsl:for-each select="@start | @end | @step | @prefix | @suffix">
                <xsl:attribute name="{name(.)}" select="frf:replaceVarReferencesWithFunctionCallsFromString(., ., true(), $library-name, ())"/>
            </xsl:for-each>
            <xsl:apply-templates select="@* except (@start | @end | @step | @prefix | @suffix) | node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <!-- See also `fb.ControlOps` for the renaming part -->
    <xsl:template
        match="fr:rating[exists(@max)]"
        mode="within-grid">
        <xsl:param name="library-name" as="xs:string?" tunnel="yes"/>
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
            <!-- As calls below can generate `frf:controlVariableValue()` -->
            <xsl:namespace name="frf" select="'java:org.orbeon.oxf.fr.FormRunner'"/>
            <xsl:attribute name="max" select="frf:replaceVarReferencesWithFunctionCallsFromString(@max, @max, true(), $library-name, ())"/>
            <xsl:apply-templates select="@* except @max | node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <!-- See also `fb.ControlOps` for the renaming part -->
    <xsl:template
        match="fr:scale[exists(@start | @end | @start-label | @end-label)]"
        mode="within-grid">
        <xsl:param name="library-name" as="xs:string?" tunnel="yes"/>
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
            <!-- As calls below can generate `frf:controlVariableValue()` -->
            <xsl:namespace name="frf" select="'java:org.orbeon.oxf.fr.FormRunner'"/>
            <xsl:for-each select="@start | @end | @start-label | @end-label">
                <xsl:attribute name="{name(.)}" select="frf:replaceVarReferencesWithFunctionCallsFromString(., ., true(), $library-name, ())"/>
            </xsl:for-each>
            <xsl:apply-templates select="@* except (@start | @end | @start-label | @end-label) | node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <!-- See also `fb.ControlOps` for the renaming part -->
    <xsl:template
        match="fr:hyperlink[exists(@href)]"
        mode="within-grid">
        <xsl:param name="library-name" as="xs:string?" tunnel="yes"/>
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
            <!-- As calls below can generate `frf:controlVariableValue()` -->
            <xsl:namespace name="frf" select="'java:org.orbeon.oxf.fr.FormRunner'"/>
            <xsl:attribute name="href" select="frf:replaceVarReferencesWithFunctionCallsFromString(@href, @href, true(), $library-name, ())"/>
            <xsl:apply-templates select="@* except @href | node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <!-- See also `fb.ControlOps` for the renaming part -->
    <xsl:template
        match="fr:qr-code[exists(@content)] | fr:barcode[exists(@content)]"
        mode="within-grid">
        <xsl:param name="library-name" as="xs:string?" tunnel="yes"/>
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
            <!-- As calls below can generate `frf:controlVariableValue()` -->
            <xsl:namespace name="frf" select="'java:org.orbeon.oxf.fr.FormRunner'"/>
            <xsl:attribute name="content" select="frf:replaceVarReferencesWithFunctionCallsFromString(@content, @content, true(), $library-name, ())"/>
            <xsl:apply-templates select="@* except @content | node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <!-- See also `fb.ControlOps` for the renaming part -->
    <xsl:template
        match="fr:databound-select1 | fr:databound-select1-search | fr:databound-select | fr:databound-select-search"
        mode="within-grid">
        <xsl:param name="library-name" as="xs:string?" tunnel="yes"/>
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
            <xsl:if test="exists(@resource | @selection)">
                <!-- As calls below can generate `frf:controlVariableValue()` -->
                <xsl:namespace name="frf" select="'java:org.orbeon.oxf.fr.FormRunner'"/>
            </xsl:if>
            <xsl:for-each select="@resource | @selection">
                <xsl:attribute name="{name(.)}" select="frf:replaceVarReferencesWithFunctionCallsFromString(., ., true(), $library-name, ('fr-search-value', 'fr-search-page'))"/>
            </xsl:for-each>
            <xsl:apply-templates select="@* except (@resource | @selection) | node() except (xf:itemset, xf:item, xf:choices)" mode="#current"/>
            <xsl:apply-templates select="xf:itemset | xf:item | xf:choices" mode="within-databound-itemset"/>
        </xsl:copy>
    </xsl:template>

    <!-- See also `fb.ControlOps` for the renaming part -->
    <xsl:template
        match="@ref | @value | @label | @hint"
        mode="within-databound-itemset">
        <xsl:param name="library-name" as="xs:string?" tunnel="yes"/>
        <xsl:attribute name="{name(.)}" select="frf:replaceVarReferencesWithFunctionCallsFromString(., ., false(), $library-name, ())"/>
    </xsl:template>

    <!-- Resolve relative XPath from a repeat's iteration bind down to a descendant control's bind -->
    <xsl:function name="fr:relative-bind-path-under-iteration" as="xs:string?">
        <xsl:param name="iteration-bind" as="element(xf:bind)?"/>
        <xsl:param name="field-name"     as="xs:string?"/>
        <xsl:variable
            name="trimmed-name"
            as="xs:string?"
            select="p:trim($field-name)[p:non-blank()]"/>
        <xsl:variable
            name="target-bind"
            as="element(xf:bind)?"
            select="
                if (exists($iteration-bind) and exists($trimmed-name)) then
                    $iteration-bind//xf:bind[@id = concat($trimmed-name, '-bind') or @name = $trimmed-name][1]
                else
                    ()"/>
        <xsl:sequence
            select="
                if (exists($target-bind)) then
                    string-join(
                        for $b in ($target-bind/ancestor-or-self::xf:bind intersect $iteration-bind//xf:bind)
                        return ($b/@ref, $b/@nodeset)[1]/string(),
                        '/'
                    )
                else
                    ()"/>
    </xsl:function>

    <!-- Names of all binds in `$binds-root` (empty outside `<fr:body>` / section templates, e.g. in dialog `<fr:grid>`s) -->
    <xsl:function name="fr:bind-names-for-binds-root" as="xs:string*">
        <xsl:param name="binds-root" as="element(xf:bind)?"/>
        <xsl:sequence
            select="
                if (exists($binds-root)) then
                    distinct-values((
                        $binds-root//xf:bind/@name/string(),
                        for $id in $binds-root//xf:bind/@id[ends-with(., '-bind')]/string()
                        return substring($id, 1, string-length($id) - 5)
                    ))[p:non-blank()]
                else
                    ()"/>
    </xsl:function>

    <xsl:function name="fr:norewrite-vars-for-xpath" as="xs:string*">
        <xsl:param name="node"       as="node()"/>
        <xsl:param name="expr"       as="xs:string"/>
        <xsl:param name="bind-names" as="xs:string*"/>
        <xsl:variable
            name="referenced-vars"
            as="xs:string*"
            select="
                for $chunk in subsequence(tokenize($expr, '\$'), 2)[matches(., '^[A-Za-z_][A-Za-z0-9_.-]*')]
                return replace($chunk, '^([A-Za-z_][A-Za-z0-9_.-]*).*$', '$1', 's')"/>
        <xsl:sequence
            select="
                distinct-values((
                    $fr-form-model-vars,
                    $node/ancestor::*/preceding-sibling::xf:var/@name/string(),
                    $referenced-vars[not(. = $bind-names)]
                ))"/>
    </xsl:function>

    <!-- Dataset-backed choices source (`<xf:itemset fr:dataset="..." ref="...">`) -->
    <xsl:template
        match="xf:itemset[exists(@fr:dataset)]"
        mode="within-grid">
        <xsl:param name="binds-root" as="element(xf:bind)?" tunnel="yes"/>
        <xsl:variable name="bind-names" as="xs:string*" select="fr:bind-names-for-binds-root($binds-root)"/>
        <xf:choices context="fr:dataset('{replace(@fr:dataset, '''', '''''')}')">
            <xf:itemset ref="{frf:replaceVarReferencesWithBindCallsFromString(@ref, @ref, false(), fr:norewrite-vars-for-xpath(., @ref, $bind-names))}">
                <xsl:apply-templates select="@* except (@fr:dataset, @ref) | node()" mode="within-xpath-itemset">
                    <xsl:with-param name="bind-names" select="$bind-names" tunnel="yes"/>
                </xsl:apply-templates>
            </xf:itemset>
        </xf:choices>
    </xsl:template>

    <!-- Repeated Grid / Section choices source (`<xf:itemset fr:repeat="..." fr:label-control="..." .../>`) -->
    <xsl:template
        match="xf:itemset[exists(@fr:repeat)]"
        mode="within-grid">
        <xsl:param name="binds-root" as="element(xf:bind)?" tunnel="yes"/>
        <xsl:variable
            name="repeat-name"
            as="xs:string?"
            select="p:trim(@fr:repeat)[p:non-blank()]"/>
        <xsl:variable
            name="repeat-bind"
            as="element(xf:bind)?"
            select="
                if (exists($binds-root) and exists($repeat-name)) then
                    $binds-root//xf:bind[@id = concat($repeat-name, '-bind') or @name = $repeat-name][1]
                else
                    ()"/>
        <xsl:variable
            name="iteration-bind"
            as="element(xf:bind)?"
            select="$repeat-bind/xf:bind[1]"/>
        <xsl:variable
            name="label-path"
            as="xs:string?"
            select="fr:relative-bind-path-under-iteration($iteration-bind, @fr:label-control)"/>
        <xsl:variable
            name="value-ctrl"
            as="xs:string?"
            select="(p:trim(@fr:value-control)[p:non-blank()], p:trim(@fr:label-control)[p:non-blank()])[1]"/>
        <xsl:variable
            name="value-path"
            as="xs:string?"
            select="fr:relative-bind-path-under-iteration($iteration-bind, $value-ctrl)"/>
        <xsl:variable
            name="hint-path"
            as="xs:string?"
            select="fr:relative-bind-path-under-iteration($iteration-bind, @fr:hint-control)"/>
        <xsl:variable
            name="is-multiple-control"
            as="xs:boolean"
            select="exists(..[frf:isMultipleSelectionControl(local-name(.))])"/>
        <xsl:choose>
            <xsl:when test="exists($repeat-bind/@id) and exists($label-path) and exists($value-path)">
                <xf:itemset
                    ref="xxf:bind('{replace($repeat-bind/@id, '''', '''''')}')/*[xxf:non-blank({$label-path}) and xxf:non-blank({$value-path})]">
                    <xf:label value="{$label-path}"/>
                    <xf:value
                        value="{
                            if ($is-multiple-control) then
                                concat(
                                    'replace(replace(replace(normalize-space(string(',
                                    $value-path,
                                    ')), ''%'', ''%25''), ''\+'', ''%2B''), '' '', ''+'')'
                                )
                            else
                                $value-path
                        }"/>
                    <xsl:if test="exists($hint-path)">
                        <xf:hint value="{$hint-path}"/>
                    </xsl:if>
                </xf:itemset>
            </xsl:when>
            <xsl:otherwise>
                <xf:itemset ref="()">
                    <xf:label value="''"/>
                    <xf:value value="''"/>
                </xf:itemset>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:template>

    <!-- Custom XPath choices source (`<xf:itemset ref="$items/...">`) -->
    <xsl:template
        match="
            xf:itemset[
                empty(@fr:dataset) and
                empty(@fr:repeat) and
                exists(@ref) and
                not(starts-with(@ref, '$form-resources/')) and
                empty(parent::fr:databound-select1 | parent::fr:databound-select1-search | parent::fr:databound-select | parent::fr:databound-select-search)
            ]"
        mode="within-grid">
        <xsl:param name="binds-root" as="element(xf:bind)?" tunnel="yes"/>
        <xsl:variable
            name="binds-model-id"
            as="xs:string"
            select="($binds-root/parent::xf:model/@id/string(), 'fr-form-model')[1]"/>
        <xsl:choose>
            <xsl:when test="exists($binds-root) and empty(ancestor-or-self::*[@model][1]/@model[. != $binds-model-id])">
                <xsl:variable name="bind-names" as="xs:string*" select="fr:bind-names-for-binds-root($binds-root)"/>
                <xf:itemset ref="{frf:replaceVarReferencesWithBindCallsFromString(@ref, @ref, false(), fr:norewrite-vars-for-xpath(., @ref, $bind-names))}">
                    <xsl:apply-templates select="@* except @ref | node()" mode="within-xpath-itemset">
                        <xsl:with-param name="bind-names" select="$bind-names" tunnel="yes"/>
                    </xsl:apply-templates>
                </xf:itemset>
            </xsl:when>
            <xsl:otherwise>
                <xsl:next-match/>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:template>

    <xsl:template
        match="@ref | @value | @label | @hint"
        mode="within-xpath-itemset">
        <xsl:param name="bind-names" as="xs:string*" tunnel="yes"/>
        <xsl:attribute name="{name(.)}" select="frf:replaceVarReferencesWithBindCallsFromString(., ., false(), fr:norewrite-vars-for-xpath(., string(.), $bind-names))"/>
    </xsl:template>

    <xsl:template
        match="node() | @*"
        mode="within-xpath-itemset"
        priority="-10">
        <xsl:copy>
            <xsl:apply-templates select="@* | node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <xsl:template
        match="@class"
        mode="within-grid">
        <xsl:param name="library-name" as="xs:string?" tunnel="yes"/>
        <xsl:attribute name="class" select="frf:replaceVarReferencesWithFunctionCallsFromString(., ., true(), $library-name, ())"/>
    </xsl:template>

    <xsl:template
        match="@selection[contains(., '{')]"
        mode="within-grid">
        <xsl:param name="binds-root" as="element(xf:bind)?" tunnel="yes"/>
        <xsl:variable
            name="binds-model-id"
            as="xs:string"
            select="($binds-root/parent::xf:model/@id/string(), 'fr-form-model')[1]"/>
        <xsl:choose>
            <xsl:when test="exists($binds-root) and empty(ancestor::*[@model][1]/@model[. != $binds-model-id])">
                <xsl:variable name="bind-names" as="xs:string*" select="fr:bind-names-for-binds-root($binds-root)"/>
                <xsl:attribute
                    name="selection"
                    select="frf:replaceVarReferencesWithBindCallsFromString(., ., true(), fr:norewrite-vars-for-xpath(., string(.), $bind-names))"/>
            </xsl:when>
            <xsl:otherwise>
                <xsl:next-match/>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:template>

    <!-- Process dynamic LHHA with parameters -->
    <xsl:template
        match="
            *[
                (
                    self::xf:label               or
                    self::xf:help                or
                    self::xf:hint                or
                    self::xf:alert               or
                    self::fr:text                or
                    self::fr:short-label         or
                    self::fr:iteration-label     or
                    self::fr:add-iteration-label
                ) and
                exists(fr:param)
            ]
        "
        mode="within-controls within-grid">

        <xsl:param name="library-name" as="xs:string?" tunnel="yes"/>

        <xsl:copy>
            <xsl:apply-templates select="@*" mode="#current"/>
            <xsl:variable name="xxf-r-path" select="
                (: For instance: `$form-resources/control/alert[2]` → `control.alert.1` :)
                let
                    $without-prefix := substring-after(@ref, '$form-resources/'),
                    $dot            := replace($without-prefix, '/', '.'),
                    $indexed        := replace($dot, '\[(\d+)\]', '.$1'),
                    $split-on-dot   := tokenize($indexed, '\.'),
                    $adjust-index   := for $part in $split-on-dot return
                                       if ($part castable as xs:integer)
                                       then string(xs:integer($part) - 1)
                                       else $part,
                    $merge          := string-join($adjust-index, '.')
                return $merge
            "/>
            <xsl:attribute
                name="ref"
                select="
                    concat(
                        'xxf:r(''',
                            $xxf-r-path,
                            ''',''fr-form-resources'',',
                            fr:build-template-param-map(
                                fr:param,
                                $library-name,
                                false(),                  (: for-pdf :)
                                @mediatype = 'text/html', (: for-text-html-mediatype :)
                                ()
                            ),
                        ')'
                    )"/>
        </xsl:copy>
    </xsl:template>

    <xsl:template match="*[p:has-class('fr-attachment')]/xf:hint[exists(@ref) and empty(text()[p:non-blank()])]" mode="within-grid" priority="10">
        <xsl:param name="library-name" as="xs:string?" tunnel="yes"/>
        <xsl:copy>
            <xsl:if test="exists(fr:param)">
                <xsl:namespace name="frf" select="'java:org.orbeon.oxf.fr.FormRunner'"/>
                <xsl:namespace name="map" select="'http://www.w3.org/2005/xpath-functions/map'"/>
            </xsl:if>
            <xsl:apply-templates select="@* except (@ref, @fr:automatic)" mode="#current"/>
            <xsl:variable name="control"     select=".."/>
            <xsl:variable name="is-multiple" select="$control/@multiple = 'true'"/>

            <xsl:variable
                name="base-ref"
                as="xs:string"
                select="
                    if (exists(fr:param)) then
                        let
                            $without-prefix := substring-after(@ref, '$form-resources/'),
                            $dot            := replace($without-prefix, '/', '.'),
                            $indexed        := replace($dot, '\[(\d+)\]', '.$1'),
                            $split-on-dot   := tokenize($indexed, '\.'),
                            $adjust-index   := for $part in $split-on-dot return
                                               if ($part castable as xs:integer)
                                               then string(xs:integer($part) - 1)
                                               else $part,
                            $merge          := string-join($adjust-index, '.')
                        return
                            concat(
                                'xxf:r(''',
                                    $merge,
                                    ''',''fr-form-resources'',',
                                    fr:build-template-param-map(
                                        fr:param,
                                        $library-name,
                                        false(),                  (: for-pdf :)
                                        @mediatype = 'text/html', (: for-text-html-mediatype :)
                                        ()
                                    ),
                                ')'
                            )
                    else
                        @ref"/>

            <xsl:variable
                name="automatic-hint-enabled"
                as="xs:boolean"
                select="
                    @fr:automatic = 'true' or
                    (
                        not(@fr:automatic = 'false') and
                        (
                            $fr-form-metadata/automatic-hints = 'true' or (
                                not($fr-form-metadata/automatic-hints = 'false') and
                                p:property(string-join(('oxf.fr.detail.hint.automatic', $app, $form), '.'), $property-profile-opt) = true()
                            )
                        )
                    )"/>

            <!-- Generate `@ref` possibly combining dynamic automatic hint with form author provided hint -->
            <xsl:attribute
                name="ref"
                select="
                    if ($automatic-hint-enabled) then
                        concat(
                            'string-join((fr:attachment-automatic-hint(., ',
                            $is-multiple,
                            '()), ',
                            $base-ref,
                            ')[xxf:non-blank()], '' '')'
                        )
                    else
                        $base-ref"/>
        </xsl:copy>
    </xsl:template>

    <!-- Annotate remaining (most) controls with `fr:static-readonly`/`fr:pdf-template` if needed -->
    <xsl:template
        mode="within-grid"
        match="*[(parent::fr:c or parent::xh:td) and empty(self::xf:label)]"
        priority="-10">
        <xsl:copy>
            <xsl:choose>
                <xsl:when test="
                    $is-static-readonly and (
                        $is-pdf-mode or (
                            (: `view` mode :)
                            not(
                                (exists(self::fr:date) and (@native-picker/string(), $date-native-picker)[1] = 'always') or
                                (exists(self::fr:time) and (@native-picker/string(), $time-native-picker)[1] = 'always')
                            )
                        )
                    )
                ">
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

    <!-- Add a default xf:alert for those fields which don't have one. Only do this within grids and dialogs. -->
    <!-- Q: Do we really need this? -->
    <!-- NOTE: Lower priority so that `xf:input[@bind]` rules match. -->
    <xsl:template
        mode="within-grid"
        match="xf:*[local-name() = ('input', 'textarea', 'select', 'select1', 'upload', 'secret') and not(xf:alert)]"
        priority="-20">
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
            <xf:alert ref="xxf:r('detail.labels.alert', '|fr-fr-resources|')"/>
        </xsl:copy>
    </xsl:template>

</xsl:stylesheet>
