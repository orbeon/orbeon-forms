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
    xmlns:ev="http://www.w3.org/2001/xml-events"
    xmlns:xf="http://www.w3.org/2002/xforms"
    xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
    xmlns:xbl="http://www.w3.org/ns/xbl"
    xmlns:xmlutils="java:org.orbeon.oxf.xml.XMLUtils"
    xmlns:saxon="http://saxon.sf.net/"
    xmlns:array="http://www.w3.org/2005/xpath-functions/array"
    xmlns:map="http://www.w3.org/2005/xpath-functions/map">

    <xsl:import href="oxf:/oxf/xslt/utils/copy-modes.xsl"/>

    <!-- ======== Persistent migrations of the form definition ======== -->

    <!-- NOTE: Requires`$model` defined by the including stylesheet. -->

    <xsl:variable name="bindings-doc" select="doc('input:bindings')/root()"/>
    <xsl:variable name="bindings"     select="$bindings-doc/*/xbl:xbl/xbl:binding"/>

    <xsl:variable
        xmlns:fbf="java:org.orbeon.oxf.fb.FormBuilderXPathApi"
        name="instance"
        select="fbf:findDataInstanceElem(/)"/>

    <!-- All unneeded help elements AND resources -->
    <xsl:variable
        xmlns:fbf="java:org.orbeon.oxf.fb.FormBuilderXPathApi"
        name="unneeded-elements"
        select="fbf:findBlankHelpHoldersAndElements(/)/generate-id()"/>

    <!-- Migrate constraints, see https://github.com/orbeon/orbeon-forms/issues/1829 -->
    <xsl:variable
        name="ids-of-alert-validations"
        select="//xf:alert/@validation/string()"/>

    <xsl:variable
        name="ids-of-binds-with-constraint-attribute-and-custom-alert"
        select="$model//xf:bind[@constraint and @id = $ids-of-alert-validations]/@id/string()"/>

    <xsl:variable
        xmlns:fbf="java:org.orbeon.oxf.fb.FormBuilderXPathApi"
        name="new-validation-ids"
        select="fbf:nextValidationIds(/, count($ids-of-binds-with-constraint-attribute-and-custom-alert))"/>

    <!-- Only look at templates which are actually for repeats, in case form author manually added
     template instances. -->
    <xsl:variable
        xmlns:migration="java:org.orbeon.oxf.fb.FormBuilderMigrationXPathApi"
        name="template-ids"
        select="
            for $name in migration:findAllRepeatNames(/)
            return $model/xf:instance[@id = concat($name, '-template')]/generate-id()
        "/>

    <!-- Identify the range of nodes which contain the service instances.
         NOTE: We also try to prune text nodes between the two service instances and one text node after,
         but that doesn't seem to work -->
    <xsl:variable
        name="service-instances"
        select="
            $model/
                xf:instance[
                    @id = (
                        'fr-service-request-instance',
                        'fr-service-response-instance'
                    )
                ]"/>

    <xsl:variable
        name="service-instance-comment"
        select="
            $service-instances/
                preceding-sibling::comment()[
                    normalize-space() = 'Utility instances for services'
                ]"/>

    <xsl:variable
        name="service-instance-after"
        select="$service-instances/following-sibling::node()[1]/self::text()"/>

    <xsl:variable
        name="service-nodes"
        select="$service-instance-comment | $service-instances | $service-instance-after"/>

    <xsl:variable
        name="service-nodes-all"
        select="
            $service-nodes[1],
            (
                $service-nodes[1]/following-sibling::node() intersect
                $service-nodes[last()]/preceding-sibling::node()
            ),
            $service-nodes[last()]"/>

    <xsl:variable
        name="service-nodes-all-ids"
        select="$service-nodes-all/generate-id()"/>

    <xsl:template match="/*">
        <xsl:copy>
            <!-- https://github.com/orbeon/orbeon-forms/issues/4508 -->
            <xsl:if test="not(in-scope-prefixes(.) = 'math')">
                <xsl:namespace name="math" select="'http://www.w3.org/2005/xpath-functions/math'"/>
            </xsl:if>
            <xsl:apply-templates select="@* | node()"/>
        </xsl:copy>
    </xsl:template>

    <!-- `nodeset` → `ref` -->
    <xsl:template match="xf:*/@nodeset" mode="#all">
        <xsl:attribute name="ref" select="."/>
    </xsl:template>

    <!-- Convert constraint attributes to nested elements, see https://github.com/orbeon/orbeon-forms/issues/1829  -->
    <xsl:template match="xf:bind[@constraint and @id = $ids-of-binds-with-constraint-attribute-and-custom-alert]"
                  mode="within-model">
        <xsl:copy>
            <xsl:apply-templates select="@* except @constraint" mode="#current"/>
            <xsl:variable name="bind-id" select="@id/string()"/>
            <xsl:variable name="validation-id" select="$new-validation-ids[index-of($ids-of-binds-with-constraint-attribute-and-custom-alert, $bind-id)]"/>
            <fb:constraint id="{$validation-id}" value="{@constraint}" level="error"/>
        </xsl:copy>
    </xsl:template>
    <xsl:template match="xf:alert[@validation and @validation = $ids-of-binds-with-constraint-attribute-and-custom-alert]"
                  mode="within-body">
        <xsl:copy>
            <xsl:apply-templates select="@* except @validation" mode="#current"/>
            <xsl:variable name="bind-id" select="@validation"/>
            <xsl:attribute name="validation" select="$new-validation-ids[index-of($ids-of-binds-with-constraint-attribute-and-custom-alert, $bind-id)]"/>
        </xsl:copy>
    </xsl:template>

    <xsl:template match="xf:model/xf:instance[generate-id() = generate-id($instance)]"
                  mode="within-model">
        <xsl:copy>
            <xsl:apply-templates select="@*" mode="#current"/>
            <!-- Enable indexing by id so that itemsets can resolve -->
            <xsl:attribute name="xxf:index" select="'id'"/>
            <xsl:apply-templates select="node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <!--
        Update all templates.

        We recreate all templates because some form definitions might have been migrated with incorrect templates, see:

            https://github.com/orbeon/orbeon-forms/issues/2440

        Also ensure `xxf:exclude-result-prefixes` attribute on repeat templates, see:

            https://github.com/orbeon/orbeon-forms/issues/2278

        NOTE: In the future, we could have annotate.xpl create all templates, and deannotate.xpl remove all of them.
    -->
    <xsl:template match="xf:model/xf:instance[generate-id() = $template-ids]"
                  mode="within-model">
        <xsl:copy>
            <xsl:attribute name="xxf:exclude-result-prefixes" select="'#all'"/>
            <xsl:apply-templates select="@*" mode="#current"/>

            <xsl:variable
                name="new-template"
                select="fbf:createTemplateContentFromBindName(/, frf:controlNameFromId(@id), $bindings)/*[1]"
                xmlns:frf="java:org.orbeon.oxf.fr.FormRunner"
                xmlns:fbf="java:org.orbeon.oxf.fb.FormBuilderXPathApi"/>

            <xsl:choose>
                <xsl:when test="exists($new-template/self::*)">
                    <xsl:copy-of select="$new-template"/>
                </xsl:when>
                <xsl:otherwise>
                    <!--
                        Handle further cases where form author manually added template instances, in which case we might not get any
                        elements to copy. So the assumption is that `createTemplateContentFromBindName()` will not return a node
                        containing elements if generating the template fail.
                    -->
                    <xsl:apply-templates select="node()"/>
                </xsl:otherwise>
            </xsl:choose>
        </xsl:copy>
    </xsl:template>

    <!-- For a while (not in a release) we supported xf:validation/@* (but not custom MIPs on them) -->
    <xsl:template match="xf:bind/xf:validation[@relevant | @readonly | @constraint | @calculate | @xxf:default]"
                  mode="within-model">

        <xsl:variable
            name="validation"
            select="."/>

        <xsl:variable
            name="atts"
            select="@relevant | @readonly | @constraint | @calculate | @xxf:default"/>

        <!-- XForms supported more than one attribute, but FB only generated one -->
        <xsl:for-each select="$atts[1]">
            <xsl:element name="fb:{local-name()}">
                <xsl:attribute name="value" select="."/>
                <xsl:apply-templates select="$validation/@* except $atts" mode="#current"/>
            </xsl:element>
        </xsl:for-each>
    </xsl:template>

    <xsl:template match="xf:bind/xf:validation[@type]"
                  mode="within-model">
        <xsl:element name="xf:type">
            <xsl:apply-templates select="@* except @type" mode="#current"/>
            <!-- https://github.com/orbeon/orbeon-forms/issues/6252 -->
            <xsl:if test="not(@type = ('xf:string', 'xs:string'))">
                <xsl:value-of select="@type"/>
            </xsl:if>
        </xsl:element>
    </xsl:template>

    <xsl:template match="xf:bind/xf:validation[@required]"
                  mode="within-model">
        <xsl:element name="xf:required">
            <xsl:attribute name="value" select="@required"/>
            <xsl:apply-templates select="@* except @required" mode="#current"/>
        </xsl:element>
    </xsl:template>

    <!-- https://github.com/orbeon/orbeon-forms/issues/6252 -->
    <xsl:template match="xf:bind/xf:type[. = ('xf:string', 'xs:string')]"
                  mode="within-model">
        <xsl:copy>
            <xsl:apply-templates select="@*"/>
        </xsl:copy>
    </xsl:template>

    <!-- Remove unneeded help elements -->
    <xsl:template match="xf:help[generate-id() = $unneeded-elements]"
                  mode="within-body"/>

    <xsl:template match="help[generate-id() = $unneeded-elements]"
                  mode="within-model"/>
    <!-- `origin` → `template` on `fr:grid` and `fr:section` -->
    <xsl:template match="fr:grid/@origin | fr:section/@origin"
                  mode="within-body">
        <xsl:attribute name="template" select="."/>
    </xsl:template>

    <!-- `repeat="true"` → `repeat="content" on `fr:grid` and `fr:section` -->
    <xsl:template match="fr:grid/@repeat[. = 'true'] | fr:section/@repeat[. = 'true']"
                  mode="within-body">
        <xsl:attribute name="repeat" select="'content'"/>
    </xsl:template>

    <!-- `minOccurs` → `min` on `fr:grid` and `fr:section` -->
    <xsl:template match="fr:grid/@minOccurs | fr:section/@minOccurs"
                  mode="within-body">
        <xsl:attribute name="min" select="."/>
    </xsl:template>

    <!-- `maxOccurs` → `max` on `fr:grid` and `fr:section` -->
    <xsl:template match="fr:grid/@maxOccurs | fr:section/@maxOccurs"
                  mode="within-body">
        <xsl:attribute name="max" select="."/>
    </xsl:template>

    <!-- Convert minimal `xf:select1` to `fr:dropdown-select1` -->
    <xsl:template match="xf:select1[@appearance = 'minimal']"
                  mode="within-body">
        <fr:dropdown-select1>
            <xsl:apply-templates select="@* except @appearance | node() except xf:item[xf:value = '']" mode="#current"/>
        </fr:dropdown-select1>
    </xsl:template>

    <xsl:variable name="date-types" select="QName('http://www.w3.org/2002/xforms', 'date'), QName('http://www.w3.org/2001/XMLSchema', 'date')"/>
    <xsl:variable name="time-types" select="QName('http://www.w3.org/2002/xforms', 'time'), QName('http://www.w3.org/2001/XMLSchema', 'time')"/>

    <!-- Convert `xf:input` of type date to `fr:date` -->
    <xsl:template
        mode="within-body"
        match="
            xf:input[
                exists(
                    for $bind-id in @bind return
                    $model//xf:bind[
                        @id = $bind-id and
                        (for $a in (@type, xf:type) return resolve-QName($a, .)) = $date-types
                    ]
                )
            ]">
        <fr:date>
            <xsl:apply-templates select="@* | node()" mode="#current"/>
        </fr:date>
    </xsl:template>

    <!-- Convert `xf:input` of type time to `fr:time` -->
    <xsl:template
        mode="within-body"
        match="
            xf:input[
                exists(
                    for $bind-id in @bind return
                    $model//xf:bind[
                        @id = $bind-id and
                        (for $a in (@type, xf:type) return resolve-QName($a, .)) = $time-types
                    ]
                )
            ]">
        <fr:time>
            <xsl:apply-templates select="@* | node()" mode="#current"/>
        </fr:time>
    </xsl:template>

    <!-- Convert `xf:output[@mediatype = 'image/*']` to `fr:image` -->
    <xsl:template match="xf:output[@mediatype = 'image/*']"
                  mode="within-body">
        <fr:image>
            <xsl:apply-templates select="@* except @mediatype | node()" mode="#current"/>
        </fr:image>
    </xsl:template>

    <!-- Convert Autocomplete to Dynamic Dropdown with Search -->
    <xsl:template match="fr:autocomplete"
                  mode="within-body">
        <fr:databound-select1 appearance="search"
                              service-performs-search="true"
                              service-supports-paging="false"
                              is-last-page="">
            <xsl:apply-templates select="@* except (@appearance, @labelref) | node()" mode="#current"/>
        </fr:databound-select1>
    </xsl:template>

    <!-- Upgrade "form load" actions from `xforms-ready` to `fr-run-form-load-action-after-controls` -->
    <!-- See https://github.com/orbeon/orbeon-forms/issues/3126 -->
    <xsl:template
        match="
            xf:model/xf:action[
                ends-with(@id, '-binding')
            ]//xf:action/@*:event[. = 'xforms-ready']"
        mode="within-model">
        <xsl:attribute name="fb:{local-name()}" select="'fr-run-form-load-action-after-controls'"/>
    </xsl:template>

    <!-- Fix regression in 2024.1.1, see https://github.com/orbeon/orbeon-forms/issues/6959 -->
    <xsl:template
        match="
            xf:model/xf:action[
                ends-with(@id, '-binding')
            ]/xf:action[
                p:split(@*:event) =
                ('xforms-value-changed', 'xforms-enabled', 'xforms-disabled', 'DOMActivate')
            ]/@ev:observer[not(ends-with(., '-control'))]"
        mode="within-model">
        <xsl:attribute name="ev:observer" select="concat(., '-control')"/>
    </xsl:template>
    <xsl:template
        match="
            xf:model/xf:action[
                ends-with(@id, '-binding')
            ]//xf:action[
                p:has-class('fr-set-service-value-action') or
                p:has-class('fr-set-control-value-action')
            ]/xf:var[
                @name = 'control-name' and
                not(starts-with(@value, '''') and ends-with(@value, ''''))
            ]/@value"
        mode="within-model">
        <xsl:attribute name="value" select="concat('''', ., '''')"/>
    </xsl:template>

    <!-- Remove service instances, comment, and newlines in the middle -->
    <xsl:template match="xf:model/node()[generate-id() = $service-nodes-all-ids]" mode="within-model"/>

    <xsl:variable
        name="get-delete-service-instance-ids"
        select="
            for $s in $model/xf:submission[
                ends-with(@id, '-submission') and
                @method = ('get', 'delete')
            ]
            return
                concat(substring($s/@id, 1, string-length($s/@id) - string-length('-submission')), '-instance')"/>

    <!-- Migrate GET/DELETE service parameters from `<params><my-name>value</my-name></params>` to
         `<params><param name="my-name">value</param></params>`. -->
    <xsl:template
        match="
            xf:model/xf:instance[
                p:has-class('fr-service') and
                @id = $get-delete-service-instance-ids
            ]/body"
        mode="within-model">
        <xsl:variable name="params-root" select="if (normalize-space(.) != '') then saxon:parse(string(.))/params else ()"/>
        <xsl:choose>
            <xsl:when test="exists($params-root/*[empty(@name)])">
                <xsl:variable name="migrated-params">
                    <params>
                        <xsl:for-each select="$params-root/*">
                            <param name="{(@name, local-name())[1]}"><xsl:value-of select="."/></param>
                        </xsl:for-each>
                    </params>
                </xsl:variable>
                <xsl:variable name="serialization-options">
                    <xsl:element name="xsl:output" namespace="http://www.w3.org/1999/XSL/Transform">
                        <xsl:attribute name="method" select="'xml'"/>
                        <xsl:attribute name="omit-xml-declaration" select="'yes'"/>
                    </xsl:element>
                </xsl:variable>
                <xsl:copy>
                    <xsl:copy-of select="@*"/>
                    <xsl:value-of select="saxon:serialize($migrated-params/*, $serialization-options/*)"/>
                </xsl:copy>
            </xsl:when>
            <xsl:otherwise>
                <xsl:next-match/>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:template>

    <!--
        Remove actions implementations as they are unneeded (and can be out of date). See also:

        - services-and-actions-xf.xsl
        - https://github.com/orbeon/orbeon-forms/issues/1019
    -->
    <xsl:template
        match="
            xf:model/xf:action[
                ends-with(@id, '-binding')
            ]//xf:action[
                true() = (
                    for $c in (
                        'fr-set-service-value-action',
                        'fr-set-database-service-value-action',
                        'fr-set-control-value-action',
                        'fr-itemset-action',
                        'fr-save-to-dataset-action'
                    )
                    return
                        p:has-class($c)
                )
            ]"
        mode="within-model">
        <xsl:copy>
            <xsl:apply-templates
                select="@*"
                mode="#current"/>

            <xsl:variable
                name="vars1"
                select="
                    (*:variable | *:var)[
                        @name = (
                            'control-name',
                            'source-path',
                            'control-value',
                            'path',
                            'header-name',
                            'parameter-name',
                            'parameter',
                            'response-items',
                            'item-label',
                            'item-value',
                            'item-hint',
                            'dataset-name'
                        )
                    ]"/>

            <!-- These two variables may be nested for forms generated with an older inline implementation of the action -->
            <xsl:variable
                name="vars2"
                select="
                    if (p:has-class('fr-itemset-action')) then
                        *//(*:variable | *:var)[
                            @name = (
                                'item-label',
                                'item-value',
                                'item-hint'
                            )
                        ]
                    else
                        ()"/>

            <xsl:apply-templates
                select="$vars1 | $vars2"
                mode="#current"/>

        </xsl:copy>
    </xsl:template>

    <!-- Migrate email definition to current format -->

    <!-- Migrate email metadata -->
    <xsl:template
        xmlns:frf="java:org.orbeon.oxf.fr.FormRunner"
        match="xf:instance[@id = 'fr-form-metadata']/metadata"
        mode="within-model">
        <xsl:copy>
            <xsl:apply-templates select="@* | node() except email" mode="#current"/>
            <xsl:copy-of select="frf:serializeEmailMetadata(frf:parseEmailMetadata(email, /*))"/>
        </xsl:copy>
    </xsl:template>

    <!-- Remove the `fr-email-` classes -->
    <xsl:template
        mode="within-body"
        match="
            @class[
                some $class in p:split()
                satisfies starts-with($class, 'fr-email-')
            ]">
        <xsl:variable
            name="filtered-classes"
            select="
                p:split()[
                    not(starts-with(., 'fr-email-'))
                ]"/>
        <xsl:if test="exists($filtered-classes)">
            <xsl:attribute name="class" select="string-join($filtered-classes, ' ')"/>
        </xsl:if>
    </xsl:template>

    <!-- Migrate control settings from classes to sub-elements -->
    <xsl:variable name="control-classes-to-migrate"  select="('fr-index', 'fr-summary', 'fr-search', 'fr-encrypt')"/>
    <xsl:template
            mode="within-body"
            match="*[@class[some $class in p:split() satisfies $class = $control-classes-to-migrate]]"
            priority="10">
        <xsl:variable name="has-summary" select="p:has-class('fr-summary')"/>
        <xsl:variable name="has-search"  select="p:has-class('fr-search')"/>
        <xsl:variable name="has-index"   select="p:has-class('fr-index') or $has-summary or $has-search"/>
        <xsl:variable name="has-encrypt" select="p:has-class('fr-encrypt')"/>
        <xsl:variable
            name="filtered-classes"
            select="p:split(@class)[not (. = $control-classes-to-migrate)]"/>
        <xsl:variable name="output">
            <xsl:copy>
                <xsl:if test="exists($filtered-classes)">
                    <xsl:attribute
                        name="{if (xmlutils:maybeAVT(string-join($filtered-classes, ' '))) then 'fb:class' else 'class'}"
                        select="string-join($filtered-classes, ' ')"/>
                </xsl:if>
                <xsl:copy-of select="@* except @class | node() except (fr:index | fr:encrypt)"/>
                <xsl:if test="$has-index">
                    <fr:index>
                        <xsl:if test="$has-summary or $has-search">
                            <fr:summary-show>
                                <xsl:if test="not($has-summary)">
                                    <xsl:attribute name="column" select="'false'"/>
                                </xsl:if>
                                <xsl:if test="not($has-search)">
                                    <xsl:attribute name="search" select="'false'"/>
                                </xsl:if>
                            </fr:summary-show>
                        </xsl:if>
                    </fr:index>
                </xsl:if>
                <xsl:if test="$has-encrypt">
                    <fr:encrypt/>
                </xsl:if>
            </xsl:copy>
        </xsl:variable>

        <xsl:apply-templates select="$output" mode="#current"/>
    </xsl:template>

    <!-- Migrate control settings from fr:summary-* sub-elements to fr:summary-show / fr:allow-bulk-edit -->
    <xsl:template
            mode="within-body"
            match="*[fr:index/(fr:summary-search | fr:summary-edit)]"
            priority="10">
        <xsl:variable name="has-show"   select="fr:index/fr:summary-show"/>
        <xsl:variable name="has-search" select="fr:index/fr:summary-search"/>
        <xsl:variable name="has-edit"   select="fr:index/fr:summary-edit"/>
        <xsl:variable name="output">
            <xsl:copy>
                <xsl:copy-of select="@* | node() except fr:index"/>
                <fr:index>
                    <xsl:if test="$has-show or $has-search">
                        <fr:summary-show>
                            <xsl:if test="not($has-show)">
                                <xsl:attribute name="column" select="'false'"/>
                            </xsl:if>
                            <xsl:if test="not($has-search)">
                                <xsl:attribute name="search" select="'false'"/>
                            </xsl:if>
                            <xsl:if test="fr:index/fr:summary-show/@require-role or fr:index/fr:summary-search/@require-role">
                                <xsl:attribute
                                    name="require-role"
                                    select="string-join((fr:index/fr:summary-show/@require-role, fr:index/fr:summary-search/@require-role), ' ')"/>
                            </xsl:if>
                        </fr:summary-show>
                    </xsl:if>
                    <xsl:if test="$has-edit">
                        <fr:allow-bulk-edit>
                            <xsl:if test="fr:index/fr:summary-edit/@require-role">
                                <xsl:attribute name="require-role" select="fr:index/fr:summary-edit/@require-role"/>
                            </xsl:if>
                        </fr:allow-bulk-edit>
                    </xsl:if>
                </fr:index>
            </xsl:copy>
        </xsl:variable>

        <xsl:apply-templates select="$output" mode="#current"/>
    </xsl:template>

    <xsl:template match="xf:model/@xxf:upload.max-size-aggregate" mode="within-model">
        <xsl:attribute name="xxf:upload.max-size-aggregate-per-form">
            <xsl:value-of select="."/>
        </xsl:attribute>
    </xsl:template>

    <xsl:template match="xf:model/@xxf:upload.max-size" mode="within-model">
        <xsl:attribute name="xxf:upload.max-size-per-file">
            <xsl:value-of select="."/>
        </xsl:attribute>
    </xsl:template>

    <xsl:template match="xf:constraint/@value[contains(., 'xxf:upload-max-size(')]" mode="within-model">
        <xsl:attribute name="{name()}">
            <xsl:value-of select="replace(., 'xxf:upload-max-size\(', 'xxf:upload-max-size-per-file(')"/>
        </xsl:attribute>
    </xsl:template>

    <xsl:template match="xf:bind[contains(@constraint, 'xxf:upload-max-size(')]" mode="within-model" priority="10">
        <xsl:variable name="output">
            <xsl:copy>
                <xsl:copy-of select="@* except @constraint"/>
                <xsl:attribute name="constraint">
                    <xsl:value-of select="replace(@constraint, 'xxf:upload-max-size\(', 'xxf:upload-max-size-per-file(')"/>
                </xsl:attribute>
                <xsl:copy-of select="node()"/>
            </xsl:copy>
        </xsl:variable>

        <xsl:apply-templates select="$output" mode="#current"/>
    </xsl:template>

    <!-- Migrate legacy `field-width` (on controls and `<metadata><xbl>`) to `fr:c/@horizontal-align` (#6706) -->
    <xsl:variable
        name="top-level-metadata-elem"
        as="element()?"
        select="($model/xf:instance[@id = 'fr-form-metadata']/*)[1]"/>

    <xsl:template match="fr:c[empty(@horizontal-align) and count(*) = 1]" mode="within-body within-xbl">
        <xsl:variable name="control" select="*[1]" as="element()"/>
        <xsl:variable
            name="effective-metadata"
            as="element()*"
            select="(ancestor::xbl:binding[1]/xbl:implementation/xf:model/xf:instance[@id = 'fr-form-metadata']/*, $top-level-metadata-elem)"/>
        <xsl:variable
            name="legacy-field-width-opt"
            as="xs:string?"
            select="
                (
                    $control/@field-width[. = ('natural', 'full')]/string(),
                    if (namespace-uri($control) = 'http://orbeon.org/oxf/xml/form-runner') then
                        for $m in $effective-metadata
                        return $m/xbl/fr:*[local-name() = local-name($control)]/@field-width[. = ('natural', 'full')]/string()
                    else
                        ()
                )[1]"/>
        <xsl:copy>
            <xsl:apply-templates select="@*" mode="#current"/>
            <xsl:choose>
                <xsl:when test="$legacy-field-width-opt = 'natural' and empty($control/self::fr:number-stepper)">
                    <xsl:attribute name="horizontal-align" select="'left'"/>
                </xsl:when>
                <xsl:when test="$legacy-field-width-opt = 'full' and exists($control/self::fr:number-stepper)">
                    <xsl:attribute name="horizontal-align" select="'full'"/>
                </xsl:when>
            </xsl:choose>
            <xsl:apply-templates select="node()" mode="#current"/>
        </xsl:copy>
    </xsl:template>

    <xsl:template match="fr:c/*/@field-width" mode="within-body within-xbl"/>

    <xsl:template
        match="xf:instance[@id = 'fr-form-metadata']/metadata/xbl[exists(fr:*/@field-width) and (every $e in * satisfies (exists($e/self::fr:*) and empty($e/*) and empty($e/(@* except $e/@field-width))))]"
        mode="within-model within-xbl"/>

    <xsl:template
        match="xf:instance[@id = 'fr-form-metadata']/metadata/xbl/fr:*[exists(@field-width) and empty(*) and count(@*) = 1]"
        mode="within-model within-xbl"/>

    <xsl:template
        match="xf:instance[@id = 'fr-form-metadata']/metadata/xbl/fr:*/@field-width"
        mode="within-model within-xbl"/>
</xsl:stylesheet>
