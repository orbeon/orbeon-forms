<!--
  Copyright (C) 2011 Orbeon, Inc.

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
        xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
        xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
        xmlns:xh="http://www.w3.org/1999/xhtml"
        xmlns:xi="http://www.w3.org/2001/XInclude"
        xmlns:xxi="http://orbeon.org/oxf/xml/xinclude"
        xmlns:ev="http://www.w3.org/2001/xml-events"
        xmlns:xbl="http://www.w3.org/ns/xbl"
        xmlns:frf="java:org.orbeon.oxf.fr.FormRunner"
        xmlns:p="http://www.orbeon.com/oxf/pipeline"
        xmlns:map="http://www.w3.org/2005/xpath-functions/map"
        xmlns:array="http://www.w3.org/2005/xpath-functions/array"
        xmlns:d="DAV:">

    <xsl:import href="toc.xsl"/>

    <xsl:variable name="metadata"      select="if ($is-detail) then frf:metadataInstanceRootOpt($fr-form-model) else ()"/>

    <!-- Mode is not used by `frf:optionFromMetadataOrPropertiesXPath()`  -->
    <xsl:variable
        name="page-layout"
        select="
            if ($is-detail) then
                frf:optionFromMetadataOrPropertiesXPath(
                    (: metadataInstanceRootElemOrNull :) $metadata,
                    (: featureName                    :) 'html-page-layout',
                    (: propertyNameOrNull             :) (),
                    (: app                            :) $app,
                    (: form                           :) $form,
                    (: mode                           :) 'view',
                    (: propertyProfileOrNull          :) $property-profile-opt
                )
            else
                ()"/>

    <xsl:variable
        name="buttons-bar-position"
        select="
            if ($is-detail) then
                frf:optionFromMetadataOrPropertiesXPath(
                    (: metadataInstanceRootElemOrNull :) $metadata,
                    (: featureName                    :) 'buttons-bar-position',
                    (: propertyNameOrNull             :) 'oxf.fr.detail.buttons-bar.position',
                    (: app                            :) $app,
                    (: form                           :) $form,
                    (: mode                           :) 'view',
                    (: propertyProfileOrNull          :) $property-profile-opt
                )
            else
                ()"/>

    <xsl:variable name="view"                 select="(/xh:html/xh:body/fr:view)[1]"                   as="element(fr:view)?"/>
    <xsl:variable name="fluid"                select="$view/@fluid = 'true' or $page-layout = 'fluid'" as="xs:boolean"/>
    <xsl:variable name="buttons-bar-inline"   select="$buttons-bar-position = 'inline'"                as="xs:boolean"/>
    <xsl:variable name="body"                 select="($view/fr:body, $view)[1]"                       as="element()?"/>
    <xsl:variable name="custom-buttons"       select="$view/fr:buttons"                                as="element()*"/>
    <xsl:variable name="custom-inner-buttons" select="$view/fr:inner-buttons"                          as="element()*"/>

    <!-- Template for the default layout of a form -->
    <xsl:variable name="default-page-template" as="element(*)*">
        <fr:navbar/>

        <fr:config-check/>

        <fr:description/>

        <!-- Error summary (if at top) -->
        <xsl:if test="$error-summary-top">
            <fr:error-summary position="top"/>
        </xsl:if>

        <xsl:if test="$allow-revision-history">
            <fr:revision-history
                id="fr-revision-history"
                ref=".[fr:mode() = ('edit', 'view')]"
                app="{{fr:app-name()}}"
                form="{{fr:form-name()}}"
                form-version="{{fr:form-version()}}"
                document="{{fr:document-id()}}"/>
        </xsl:if>
        <fr:row>
            <fr:top-messages/>
        </fr:row>
        <fr:row class="{if (exists($toc-position-opt)) then concat('fr-toc-with-body fr-toc-position-', $toc-position-opt) else ()}">
            <fr:toc/>
            <fr:body/>
        </fr:row>
        <xsl:if test="$is-test-mode and not($is-pdf-mode)">
            <fr:row>
                <fr:console-server id="fr-console-server"/>
            </fr:row>
        </xsl:if>
        <xsl:if test="p:property(string-join(('oxf.fr.detail.captcha.location', $app, $form), '.'), $property-profile-opt) = 'form-bottom'">
            <fr:row>
                <fr:captcha id="fr-captcha" namespace-name="{frf:captchaComponent($app, $form)}" captcha-visible="{$captcha-visible}"/>
            </fr:row>
        </xsl:if>

        <!-- Error summary (if at bottom) -->
        <!-- If the configuration tells us the bottom error summary should not be shown, still include it but hide it with 'display: none'.
             This is necessary because the persistence model relies on the error summary to know if the data is valid. -->
        <xh:div>
            <xsl:if test="not($error-summary-bottom)">
                <xsl:attribute name="class">xforms-hidden</xsl:attribute>
            </xsl:if>
            <fr:error-summary position="bottom"/>
        </xh:div>

        <xsl:choose>
            <xsl:when test="$messages-toast">
                <fr:messages/>
            </xsl:when>
            <xsl:otherwise>
                <fr:row>
                    <fr:messages/>
                </fr:row>
            </xsl:otherwise>
        </xsl:choose>
        <fr:row>
            <fr:version/>
        </fr:row>
        <fr:template-buttons-bar/>
        <fr:pdf-header-footer/>
    </xsl:variable>

    <xsl:template match="fr:row">
        <xh:div class="row{if ($fluid) then '-fluid' else '', @class}">
            <xh:div class="span12">
                <xsl:apply-templates select="node()"/>
            </xh:div>
        </xh:div>
    </xsl:template>

    <xsl:template match="fr:top-messages">

        <!--
            We can have 3 types of messages shown at the top of the form:

            1. Time window
            2. Found document
            3. Lease

            At most one of the 3 should be shown, following a priority order as listed above. I.e. is both the
            "availability" and "found document" messages apply, on the "availability" one is shown.
         -->

        <!-- Time window message -->
        <xf:group
            ref=".[$_fr-document-available-too-early-or-late]"
            class="fr-callout fr-callout-info fr-top-alert"
            xxf:element="div">

            <xh:div class="fr-top-icon">
                <xh:i class="fa fa-clock" aria-hidden="true"/>
            </xh:div>
            <xf:output
                class="fr-top-text"
                mediatype="text/html"
                value="
                    if   ($_fr-document-available-too-early)
                    then ($_fr-document-available-from-elem-opt/message/string(), xxf:r('detail.available-from.message', '|fr-fr-resources|'))[1]
                    else ($_fr-document-available-to-elem-opt  /message/string(), xxf:r('detail.available-to.message'  , '|fr-fr-resources|'))[1]
                "/>
        </xf:group>

        <!-- Found document messages -->
        <fr:found-document
            ref="
                .[
                    not($_fr-document-available-too-early-or-late) and
                    xxf:non-blank($_fr-persistence-instance/found-document-message-to-show)
                ]"
            fr-resources-ref="$fr-resources"
        />

        <!-- Lease message -->
        <fr:lease
            ref="
                .[
                    not($_fr-document-available-too-early-or-late) and
                    xxf:is-blank($_fr-persistence-instance/found-document-message-to-show)
                ]"
            fr-resources-ref="$fr-resources"
        />

    </xsl:template>

    <xsl:template name="fr-detail-page-global-variables">

        <xf:var name="_fr-persistence-instance"                 as="element(_)"                 value="xxf:instance('fr-persistence-instance')"/>
        <xf:var name="_fr-lease-enabled"                        as="xs:boolean"                 value="$_fr-persistence-instance/lease-enabled = 'true'"/>
        <xf:var name="_fr-lease-state"                          as="xs:string"                  value="$_fr-persistence-instance/lease-state/string()"/>
        <xf:var name="_fr-document-available-from-elem-opt"     as="element(available-from)?"   value="xxf:instance('fr-form-metadata')/available-from"/>
        <xf:var name="_fr-document-available-to-elem-opt"       as="element(available-to)?"     value="xxf:instance('fr-form-metadata')/available-to"/>
        <xf:var name="_fr-document-available-from-dateTime-opt" as="xs:string?"                 value="if (exists($_fr-document-available-from-elem-opt))
                                                                                                       then $_fr-document-available-from-elem-opt/@dateTime/string()
                                                                                                       else xxf:property(string-join(('oxf.fr.detail.available-from.dateTime', fr:app-name(), fr:form-name()), '.'))"/>
        <xf:var name="_fr-document-available-to-dateTime-opt"   as="xs:string?"                 value="if (exists($_fr-document-available-to-elem-opt))
                                                                                                       then $_fr-document-available-to-elem-opt/@dateTime/string()
                                                                                                       else xxf:property(string-join(('oxf.fr.detail.available-to.dateTime', fr:app-name(), fr:form-name()), '.'))"/>
        <xf:var name="_fr-document-available-too-early"         as="xs:boolean"                 value="fr:mode() = 'new' and
                                                                                                       xxf:non-blank($_fr-document-available-from-dateTime-opt) and
                                                                                                       current-dateTime() lt xs:dateTime($_fr-document-available-from-dateTime-opt)"/>
        <xf:var name="_fr-document-available-too-late"          as="xs:boolean"                 value="fr:mode() = 'new' and
                                                                                                       xxf:non-blank($_fr-document-available-to-dateTime-opt) and
                                                                                                       current-dateTime() gt xs:dateTime($_fr-document-available-to-dateTime-opt)"/>
        <xf:var name="_fr-document-available-too-early-or-late" as="xs:boolean"                 value="$_fr-document-available-too-early or $_fr-document-available-too-late"/>

        <xf:var name="_fr-show-form-data"
                as="xs:boolean"
                value="
                    (: No draft message is showing :)
                    xxf:is-blank($_fr-persistence-instance/found-document-message-to-show) and
                    (: Either we don't need a lease or we have the lease :)
                    (not($_fr-lease-enabled) or $_fr-lease-state = 'current-user') and
                    (: Either the form is not available yet or not available anymore :)
                    not($_fr-document-available-too-early) and not($_fr-document-available-too-late)
                "/>

    </xsl:template>

    <xsl:template match="fr:body[not($is-detail or $is-import or $is-validate)]">
        <xf:group
            id="fr-form-group"
            class="fr-body"
            model="fr-form-model"
            ref="instance('fr-form-instance')"
        >
            <!-- FIXME: `<a name>` is deprecated in favor of `id`. -->
            <xh:a name="fr-form"/>
            <xf:group id="fr-view-component" class="fr-view-appearance-full">

                <xsl:apply-templates
                    select="$body/(node() except fr:buttons)"
                    mode="within-controls">
                    <xsl:with-param
                        name="choice-validation-selection-control-names"
                        select="()"
                        tunnel="yes"/>
                    <xsl:with-param
                        name="itemset-action-control-names"
                        select="()"
                        tunnel="yes"/>
                    <!--
                        As of 2023-11-08, `$binds-root` is used for:

                        - converting legacy date/time controls
                        - adding automatic hints to attachment controls

                        This is probably not needed for `not($is-detail)`, but if we need it at
                        some point we could pass relevant information here.
                    -->
                    <xsl:with-param
                        name="binds-root"
                        select="()"
                        tunnel="yes"/>
                </xsl:apply-templates>

            </xf:group>
        </xf:group>
    </xsl:template>

    <xsl:template match="fr:body[$is-detail or $is-import or $is-validate]">

        <!--
            Form content. Set context on form instance and define this group as `#fr-form-group` as observers will refer to it.
            NOTE: Use `fr-view-component` whenever possible instead since Orbeon Forms 2017.1.
        -->
        <xf:group
            id="fr-form-group"
            class="{
                'fr-body',
                concat('fr-validation-mode-', $validation-mode)
            }"
            model="fr-form-model"
            ref="instance('fr-form-instance')[$_fr-show-form-data]"
            xxf:validation-mode="{$validation-mode}"
        >
            <xsl:if test="$is-restricted-form">
                <xsl:attribute name="xxf:functions" select="'restricted'"/>
            </xsl:if>
            <xsl:if test="$is-full-update">
                <xsl:attribute name="xxf:update">full</xsl:attribute>
            </xsl:if>

            <xsl:variable
                name="itemset-action-control-names"
                select="
                    if (not($is-form-builder)) then
                        fr:choices-validation-selection-controls($body, $fr-form-model, false())/frf:controlNameFromId(@id)
                    else
                        ()"/>

            <xsl:variable
                name="choice-validation-selection-control-names"
                select="
                    if ($validate-selection-controls-choices) then
                        distinct-values(
                            (
                                fr:choices-validation-selection-controls($body, $fr-form-model, true())/frf:controlNameFromId(@id),
                                $itemset-action-control-names,
                                fr:find-boolean-selection-controls($body, $fr-form-model)/frf:controlNameFromId(@id)
                            )
                        )
                    else
                        ()"/>

            <!-- FIXME: `<a name>` is deprecated in favor of `id`. -->
            <xh:a name="fr-form"/>
            <xsl:choose>
                <xsl:when test="empty($view-appearance-opt)">
                    <xf:group id="fr-view-component" class="fr-view-appearance-full">
                        <xsl:apply-templates
                            select="if ($body) then $body/(node() except fr:buttons) else node()"
                            mode="within-controls">
                            <xsl:with-param
                                name="choice-validation-selection-control-names"
                                select="$choice-validation-selection-control-names"
                                tunnel="yes"/>
                            <xsl:with-param
                                name="itemset-action-control-names"
                                select="$itemset-action-control-names"
                                tunnel="yes"/>
                            <xsl:with-param
                                name="binds-root"
                                select="$fr-form-model/xf:bind[@id = 'fr-form-binds']"
                                tunnel="yes"/>
                        </xsl:apply-templates>

                        <!-- Keep markup even in `view` mode for form caching. -->
                        <xxf:setvisited
                            event="fr-visit-all fr-show-relevant-errors"
                            target="#observer"

                            control="fr-view-component"
                            visited="true"
                            recurse="true"/>

                    </xf:group>
                </xsl:when>
                <xsl:otherwise>
                    <!-- Insert appropriate XBL component -->
                    <!-- NOTE: Once we support XBL matching on @appearance, use instead
                         <fr:view appearance="{$view-appearance}">. -->
                    <xsl:element
                        name="{$view-appearance-opt}"
                        namespace="{$mode-namespace-uri-opt}">
                        <xsl:attribute name="id"              select="'fr-view-component'"/>
                        <xsl:attribute name="class"           select="concat('fr-view-appearance-', replace($view-appearance-opt, ':', '-'))"/>

                        <xsl:attribute name="app"             select="$app"/>
                        <xsl:attribute name="form"            select="$form"/>

                        <xsl:for-each select="('strict'[$is-import or $is-validate], $wizard-mode)[1]">
                            <!--
                                We'd prefer `mode` to match the term used in the documentation, or maybe
                                `forward-validation-mode`. But `validate` is how the property was named.
                            -->
                            <xsl:attribute name="validate" select="."/>
                        </xsl:for-each>

                        <xsl:attribute name="subsections-nav"        select="$wizard-subsections-nav"/>
                        <xsl:attribute name="subsections-toc"        select="$wizard-subsections-toc"/>
                        <xsl:attribute name="toc-position"           select="$wizard-toc-position"/>
                        <xsl:attribute name="separate-toc"           select="$wizard-separate-toc"/>
                        <xsl:attribute name="section-status"         select="$wizard-section-status"/>
                        <xsl:attribute name="initial-focus"          select="$enable-initial-focus"/>
                        <xsl:attribute name="full-update"            select="$wizard-full-update"/>
                        <xsl:attribute name="captcha-location"       select="$captcha-location"/>
                        <xsl:attribute name="captcha-visible"        select="$captcha-visible"/>
                        <xsl:attribute name="captcha-namespace-name" select="frf:captchaComponent($app, $form)"/>

                        <!--
                            This is the `incremental|explicit` Form Runner validation mode, which is passed to the wizard but
                            is also used separately from the wizard. Here too the name should be clearer.
                        -->
                        <xsl:attribute name="validation-mode" select="$validation-mode"/>

                        <xsl:apply-templates
                            select="if ($body) then $body/(node() except fr:buttons) else node()"
                            mode="within-controls">
                            <xsl:with-param
                                name="choice-validation-selection-control-names"
                                select="$choice-validation-selection-control-names"
                                tunnel="yes"/>
                            <xsl:with-param
                                name="itemset-action-control-names"
                                select="$itemset-action-control-names"
                                tunnel="yes"/>
                            <xsl:with-param
                                name="binds-root"
                                select="$fr-form-model/xf:bind[@id = 'fr-form-binds']"
                                tunnel="yes"/>
                        </xsl:apply-templates>
                        <!-- Optional inner buttons -->
                        <xsl:choose>
                            <xsl:when test="exists($custom-inner-buttons)">
                                <xh:span class="fr-buttons">
                                    <xsl:apply-templates select="$custom-inner-buttons/node()"/>
                                </xh:span>
                            </xsl:when>
                            <xsl:when test="exists($inner-buttons)">
                                <xsl:call-template name="fr-buttons-bar">
                                    <xsl:with-param name="buttons-property"  select="'oxf.fr.detail.buttons.inner'" tunnel="yes"/>
                                    <xsl:with-param name="highlight-primary" select="true()"                        tunnel="yes"/>
                                    <xsl:with-param name="inverse"           select="false()"                       tunnel="yes"/>
                                </xsl:call-template>
                            </xsl:when>
                        </xsl:choose>
                    </xsl:element>
                </xsl:otherwise>
            </xsl:choose>
        </xf:group>
    </xsl:template>

    <!-- Main entry point -->
    <xsl:template match="xh:body[not(exists(parent::*/parent::xf:instance))]">
        <xsl:copy>
            <!-- .orbeon is here to scope all Orbeon CSS rules -->
            <xsl:attribute
                name="class"
                select="
                    string-join(
                        (
                            'orbeon',
                            'xforms-disable-alert-as-tooltip',
                            @class
                        ),
                        ' '
                    )"/>
            <xsl:apply-templates select="@* except @class"/>
            <xsl:variable
                name="has-navbar"
                select="(($is-detail or $is-import or $is-validate) and not($is-form-builder)) or exists(fr:view/fr:navbar)"/>
            <xf:group
                model="fr-form-model"
                id="fr-view"
                data-r-loading="{{xxf:r('loading', '|fr-fr-resources|')}}"
                data-r-loading-complete="{{xxf:r('loading-complete', '|fr-fr-resources|')}}"
                class="container{
                    '-fluid'[$fluid]
                } fr-view fr-mode-{{
                    replace(fr:mode(), ':', '-')
                }}{{
                    ' fr-mode-custom'[contains(frf:modeQualifiedName(fr:app-name(), fr:form-name(), fr:mode()), ':')]
                }}{{
                    ' fr-static-readonly-required'[
                        fr:is-readonly-mode() and (
                            let $property-opt := xxf:property(string-join(('oxf.fr.detail.static-readonly-required', fr:app-name(), fr:form-name()), '.'))[. = (true(), false())],
                                $param-opt    := xxf:get-request-parameter('fr-pdf-show-required')[. = ('true', 'false')]
                            return
                                if ((fr:is-service-path() or xxf:get-request-method() = 'POST') and exists($param-opt)) then
                                    xs:boolean($param-opt)    (: for PDF/TIFF :)
                                else if (exists($property-opt)) then
                                    xs:boolean($property-opt) (: also for the `view` mode :)
                                else
                                    false()
                        )
                    ]
                }}{{
                    (: In theory, this could be done statically, as this doesn't change for a given form, but we don't
                       have code to do this that is able to handle AVTs. :)
                    if (
                        not(fr:is-form-builder()) and
                        not(fr:mode() = ('summary', 'home', 'landing', 'console', 'analytics', ''))
                    ) then
                        let $density-opt := frf:optionFromMetadataOrPropertiesDynamicXPath('density', 'compact')[. = ('compact', 'comfortable', 'roomy')]
                        return
                            if (exists($density-opt)) then
                                concat(' fr-density-', $density-opt)
                            else
                                ''
                    else
                        ()
                }}{{
                    ' fr-keyboard-shortcuts-hidden'[
                        not(xxf:property(string-join(('oxf.fr.keyboard-shortcuts.show-hints', fr:app-name(), fr:form-name()), '.')) = true())
                    ]
                }}{{
                    ' fr-pdf-no-private-use-glyphs'[xxf:property('oxf.fr.pdf.pdf/a') = ('2a', '3a')]
                }}{{
                    let $color-scheme-opt := frf:effectiveColorScheme()[. = ('light', 'dark', 'system')]
                    return
                        if (exists($color-scheme-opt)) then
                            concat(' fr-color-scheme-', $color-scheme-opt)
                        else
                            ''
                }}"
                xxf:element="div">
                <xsl:if test="not($has-navbar)">
                    <xsl:attribute name="role">main</xsl:attribute>
                </xsl:if>
                <xsl:choose>
                    <xsl:when test="($is-detail or $is-import or $is-validate) and not($is-form-builder)">
                        <xsl:call-template name="fr-detail-page-global-variables"/>
                        <xsl:apply-templates select="$default-page-template[self::fr:navbar]"/>
                        <xh:div id="fr-main-content" role="main" tabindex="-1">
                            <xsl:apply-templates select="$default-page-template[not(self::fr:navbar)]"/>
                        </xh:div>
                    </xsl:when>
                    <xsl:otherwise>
                        <xsl:apply-templates select="node()"/>
                    </xsl:otherwise>
                </xsl:choose>
                <xsl:call-template name="fr-hidden-controls"/>
                <xsl:call-template name="fr-dialogs"/>
            </xf:group>
        </xsl:copy>
    </xsl:template>

    <xsl:template match="fr:view[exists(fr:navbar)]">
        <xsl:apply-templates select="fr:navbar"/>
        <xh:div id="fr-main-content" role="main" tabindex="-1">
            <xsl:apply-templates select="node() except fr:navbar"/>
        </xh:div>
    </xsl:template>

    <xsl:template match="fr:navbar" name="fr-navbar">
        <xf:group
            xxf:element="nav"
            model="fr-form-model"
            ref=".[not(xxf:property(string-join(('oxf.fr.detail.hide-header', fr:app-name(), fr:form-name()), '.')))]"
            class="navbar navbar-expand fixed-top">
            <xsl:call-template name="fr-goto-content"/>
            <xh:div class="container-fluid">
                <xsl:variable name="default-objects" as="element()+">
                    <!-- These are typically to the left -->
                    <xh:div class="fr-navbar-start">
                        <fr:logo/>
                        <fr:title/>
                    </xh:div>
                    <fr:navbar-search-navigation/>
                    <xh:button class="navbar-toggler" type="button" data-orbeon-bs-toggle="collapse" data-orbeon-bs-target="#navbarSupportedContent" aria-controls="navbarSupportedContent" aria-expanded="false" aria-label="Toggle navigation">
                        <xh:span class="navbar-toggler-icon"></xh:span>
                    </xh:button>
                    <xh:div class="collapse navbar-collapse" id="navbarSupportedContent">
                        <xh:ul class="navbar-nav ms-auto">
                            <xsl:if test="not($is-theme-preview)">
                                <xh:li class="nav-item px-0 py-1 py-lg-1 d-flex align-items-center">
                                    <fr:admin-nav/>
                                </xh:li>
                            </xsl:if>
                            <xh:li class="nav-item px-0 py-1 py-lg-1 d-flex align-items-center">
                                <fr:language-selector appearance="bootstrap5" fr:dropdown-align="right"/>
                            </xh:li>
                            <xh:li class="nav-item px-0 py-1 py-lg-1 d-flex align-items-center">
                                <fr:color-scheme-selector/>
                            </xh:li>
                            <!-- Optional items; each hides itself when disabled/non-relevant, and the CSS collapses
                                 the then-empty <li> -->
                            <xh:li class="nav-item px-0 py-1 py-lg-1 d-flex align-items-center">
                                <fr:navbar-workflow-stage/>
                            </xh:li>
                            <xh:li class="nav-item px-0 py-1 py-lg-1 d-flex align-items-center">
                                <fr:navbar-attachment-quota/>
                            </xh:li>
                            <xh:li class="nav-item px-0 py-1 py-lg-1 d-flex align-items-center">
                                <fr:share-icon/>
                            </xh:li>
                            <xh:li class="nav-item px-0 py-1 py-lg-1 d-flex align-items-center">
                                <fr:revision-history-icon/>
                            </xh:li>
                            <xsl:if test="not($is-form-configuration)">
                                <xh:li class="nav-item px-0 py-1 py-lg-1 d-flex align-items-center">
                                    <fr:status-icons/>
                                </xh:li>
                            </xsl:if>
                            <xh:li class="nav-item px-0 py-1 py-lg-1 d-flex align-items-center">
                                <fr:user-nav/>
                            </xh:li>
                            <xh:li class="nav-item px-0 py-1 py-lg-1 d-flex align-items-center">
                                <fr:navbar-home-link/>
                            </xh:li>
                        </xh:ul>
                    </xh:div>
                </xsl:variable>

                <xsl:apply-templates select="$default-objects"/>
            </xh:div>
        </xf:group>
    </xsl:template>

    <xsl:template match="fr:hidden-controls" name="fr-hidden-controls">
        <xh:span class="xforms-hidden">

            <!-- Communicate to the client whether the data is safe -->
            <xf:var
                name  = "fr-data-safe"
                id    = "fr-data-safe"
                model = "fr-persistence-model"
                ref   = "instance('fr-persistence-instance')/data-safe"
                value = "data(.)"/>
            <xf:var
                name  = "fr-warn-when-data-unsafe"
                id    = "fr-warn-when-data-unsafe"
                value ="
                    let $property :=
                        xxf:property(
                            string-join(
                                ('oxf.fr.detail.warn-when-data-unsafe', fr:app-name(), fr:form-name()),
                                '.'
                            )
                        )
                    return
                        (: Support boolean property for backward compatibility :)
                        if   ($property instance of xs:boolean)
                        then $property
                        else xxf:evaluate-avt($property) = 'true'
                    "/>
            <xsl:if test="$is-detail and not($is-import or $is-validate)">
                <xf:action
                    event    = "xforms-enabled xforms-value-changed"
                    observer = "fr-warn-when-data-unsafe">
                    <xf:action type="javascript">
                        <xf:param name="uuid"    value="xxf:document-id()"/>
                        <xf:param name="enabled" value="$fr-warn-when-data-unsafe"/>
                        <xf:body>ORBEON.fr.private.API.enableClientDataStatus(uuid, enabled == "true")</xf:body>
                    </xf:action>
                </xf:action>
            </xsl:if>
            <xf:action
                event    = "xforms-enabled xforms-value-changed"
                observer = "fr-data-safe fr-warn-when-data-unsafe">
                <xf:action type="javascript">
                    <xf:param name="uuid" value="xxf:document-id()"/>
                    <xf:param name="safe" value="$fr-data-safe = 'true' or not($fr-warn-when-data-unsafe)"/>
                    <xf:body>ORBEON.fr.private.API.setDataStatus(uuid, safe == "true")</xf:body>
                </xf:action>
            </xf:action>

            <!-- Expose document id to JavaScript -->
            <xf:output id="fr-parameters-instance-document" ref="fr:document-id()" class="xforms-hidden"/>

            <!-- When the mode changes to `edit` after a save from `/new`, attempt to change the URL. -->
            <!-- NOTE: Keep `xxf:instance()`, see https://github.com/orbeon/orbeon-forms/issues/2872 -->
            <xf:var name="mode-for-save" value="fr:mode()">
                <xf:action
                    type="javascript"
                    event="xforms-value-changed"
                    if="$mode-for-save = 'edit'">
                    <xf:param name="documentId" value="fr:document-id()"/>
                    <xf:param name="isDraft"    value="fr:is-draft()"/>
                    <xf:body>ORBEON.fr.private.API.newToEdit(documentId, isDraft)</xf:body>
                </xf:action>
                <xf:action
                    type="javascript"
                    event="xforms-value-changed"
                    if="$mode-for-save = 'new'">
                    <xf:body>ORBEON.fr.private.API.editToNew()</xf:body>
                </xf:action>
            </xf:var>

            <!-- This is a HACK for Form Builder only: place non-relevant instances of all toolbox controls so that
                 xxf:dynamic will have all the JavaScript and CSS resources available on the client.
                 See: https://github.com/orbeon/orbeon-forms/issues/31 -->
            <xsl:if
                test="$is-form-builder and $is-detail"
                xmlns:p="http://www.orbeon.com/oxf/pipeline"
                xmlns:fb="http://orbeon.org/oxf/xml/form-builder">

                <xsl:variable
                    name="property-names"
                    select="p:properties-start-with('oxf.fb.toolbox.group')"
                    as="xs:string*"/>

                <xsl:variable
                    name="resources-names"
                    select="distinct-values(for $n in $property-names return p:split(p:property($n, $property-profile-opt)))"
                    as="xs:string*"/>

                <!-- Make sure to use `p:doc()` in order to allow caching -->
                <xsl:variable
                    name="resources"
                    select="for $uri in $resources-names return p:doc($uri)"
                    as="document-node()*"/>

                <xsl:if test="$resources">
                    <!-- Non-relevant group -->
                    <xf:group ref="()">
                        <xsl:apply-templates
                            select="$resources/*/xbl:binding/fb:metadata/(fb:template | fb:templates/fb:view)/*"
                            mode="filter-fb-template"/>
                        <!-- So that the xxbl:global for repeated sections is included -->
                        <fr:repeater ref="()"/>
                    </xf:group>
                </xsl:if>
                <!-- This part of the hack is to cause the initialization of the grid menus in Form Builder, as
                     some dialogs still use the older grid, which doesn't make a distinction between repeated and
                     non-repeated. We could use `javascript-lifecycle` and initialize the menus for the legacy
                     grids as well but decided not to. We should update the repeated grids in Form Builder to
                     use the non-legacy grids and then remove this. -->
                <fr:grid repeat="content" ref="xf:element('_')" template="()"/>
            </xsl:if>
        </xh:span>
    </xsl:template>

    <!-- Remove id elements on Form Builder templates -->
    <xsl:template match="@id | @bind" mode="filter-fb-template"/>
    <xsl:template match="@ref[not(normalize-space())] | @nodeset[not(normalize-space())]" mode="filter-fb-template">
        <xsl:attribute name="{name()}" select="'()'"/>
    </xsl:template>

    <xsl:template match="fr:title" name="fr-title">
        <!-- Q: Why do we need @ref here? -->
        <xh:h1 class="fr-navbar-title">
            <xsl:if test="empty(@ref)">
                <xsl:choose>
                    <xsl:when test="$is-landing">
                        <xh:img
                            src="/apps/fr/style/images/orbeon/landing.svg"
                            alt=""
                            class="fr-navbar-title-icon img-invertible"/>
                    </xsl:when>
                    <xsl:when test="$is-home">
                        <xh:img
                            src="{{let $p := xxf:get-request-path() return if ($p = '/fr/admin') then '/apps/fr/style/images/orbeon/cogwheels.svg' else if ($p = ('/fr/login', '/fr/logout-done', '/fr/login-error')) then '/apps/fr/style/images/orbeon/login.svg' else '/apps/fr/style/images/orbeon/book.svg'}}"
                            alt=""
                            class="fr-navbar-title-icon img-invertible"/>
                    </xsl:when>
                    <xsl:when test="$is-console">
                        <xh:img
                            src="/apps/fr/style/images/orbeon/console.svg"
                            alt=""
                            class="fr-navbar-title-icon img-invertible"/>
                    </xsl:when>
                    <xsl:when test="$is-analytics">
                        <xh:img
                            src="/apps/fr/style/images/orbeon/analytics.svg"
                            alt=""
                            class="fr-navbar-title-icon img-invertible"/>
                    </xsl:when>
                    <xsl:when test="$is-form-configuration">
                        <xh:img
                            src="/apps/fr/style/images/orbeon/configuration.svg"
                            alt=""
                            class="fr-navbar-title-icon img-invertible"/>
                    </xsl:when>
                    <xsl:when test="$is-form-builder and $is-summary">
                        <xh:img
                            src="/apps/fr/style/images/orbeon/library.svg"
                            alt=""
                            class="fr-navbar-title-icon img-invertible"/>
                    </xsl:when>
                    <xsl:when test="$is-summary">
                        <xh:img
                            src="/apps/fr/style/images/orbeon/summary.svg"
                            alt=""
                            class="fr-navbar-title-icon img-invertible"/>
                    </xsl:when>
                    <xsl:when test="$is-import-page">
                        <xh:img
                            src="/apps/fr/style/images/orbeon/import.svg"
                            alt=""
                            class="fr-navbar-title-icon img-invertible"/>
                    </xsl:when>
                    <xsl:when test="$is-detail and not($is-form-builder) and not($is-test-mode)">
                        <xh:img
                            src="/apps/fr/style/images/orbeon/detail.svg"
                            alt=""
                            class="fr-navbar-title-icon img-invertible"/>
                    </xsl:when>
                </xsl:choose>
            </xsl:if>
            <xf:output value="{if (exists(@ref)) then @ref else '$title'}"/>
        </xh:h1>
    </xsl:template>

    <xsl:template match="fr:config-check" name="fr-config-check">
        <xh:div class="row{if ($fluid) then '-fluid' else ''}">
            <xf:var name="config-check" value="frf:configCheckJava()"/>
            <xh:div class="span12">
                <xf:group
                    xxf:element="div"
                    ref=".[$config-check = ('password.general', 'database.configuration')]"
                    class="fr-callout fr-callout-error fr-config-check">
                    <xh:i class="fa fa-circle-exclamation fr-callout-icon" aria-hidden="true"/>
                    <xh:div class="fr-callout-content">
                        <xf:output
                            mediatype="text/html"
                            value="
                                xxf:r(
                                    'common.messages.incomplete-configuration',
                                    '|fr-fr-resources|'
                                )"/>
                    </xh:div>
                </xf:group>
            </xh:div>
        </xh:div>
    </xsl:template>

    <!-- Description in chosen language or first one if not found -->
    <xsl:template match="fr:description" name="fr-description">
        <xsl:if test="not($view-appearance-opt = 'fr:formula-debugger')">
            <xh:div class="row{if ($fluid) then '-fluid' else ''}">
                <xh:div class="span12">

                    <xf:var
                        name="description"
                        value="
                            (
                                xxf:instance('fr-form-metadata')/description[@xml:lang = xxf:instance('fr-language-instance')],
                                xxf:instance('fr-form-metadata')/description
                            )[1]"/>

                    <xf:var
                        name="form-title"
                        value="
                            (
                                xxf:instance('fr-form-metadata')/title[@xml:lang = xxf:instance('fr-language-instance')],
                                xxf:instance('fr-form-metadata')/title
                            )[1]"/>

                    <xf:var
                        name="thumbnail"
                        value="xxf:instance('fr-form-metadata')/thumbnail[xxf:non-blank()]"/>

                    <xf:var
                        name="show-thumbnail-card"
                        value="
                            not(fr:mode() = ('pdf', 'tiff', 'test-pdf')) and
                            xxf:property(string-join(('oxf.fr.detail.show-thumbnail', fr:app-name(), fr:form-name()), '.')) = true() and
                            exists($thumbnail) and
                            xxf:is-blank($_fr-persistence-instance/found-document-message-to-show)"/>

                    <!-- Option B: Compact Split Header Card when detail thumbnail is enabled -->
                    <xf:group
                        xxf:element="div"
                        ref=".[$show-thumbnail-card]"
                        class="fr-form-header-card">
                        <xh:div class="fr-form-header-thumbnail">
                            <xf:output mediatype="image/*" ref="$thumbnail" xxf:alt=""/>
                        </xh:div>
                        <xh:div class="fr-form-header-content">
                            <xf:group xxf:element="h2" ref=".[xxf:non-blank($form-title)]" class="fr-form-header-title">
                                <xf:output value="$form-title"/>
                            </xf:group>
                            <xf:group xxf:element="div" ref=".[xxf:non-blank($description)]" class="fr-form-header-description">
                                <xf:var name="is-html" value="$description/@mediatype = 'text/html'"/>
                                <xf:output ref=".[$is-html]"      value="$description" mediatype="text/html"/>
                                <xf:output ref=".[not($is-html)]" value="$description"/>
                            </xf:group>
                        </xh:div>
                    </xf:group>

                    <xf:group
                        xxf:element="div"
                        ref=".[
                            not($show-thumbnail-card) and
                            xxf:non-blank($description) and
                            xxf:is-blank($_fr-persistence-instance/found-document-message-to-show)
                        ]"
                        class="alert fr-form-description">
                        <!-- Don't allow closing as that removes the markup and the XForms engine might attempt to update the nested
                             xf:output, which will cause an error. -->
                        <xf:var name="is-html" value="$description/@mediatype = 'text/html'"/>
                        <xf:output ref=".[$is-html]"      value="$description" mediatype="text/html"/>
                        <xf:output ref=".[not($is-html)]" value="$description"/>
                    </xf:group>
                </xh:div>
            </xh:div>
        </xsl:if>
    </xsl:template>

    <xsl:template match="fr:logo">
        <xsl:if test="not($hide-logo) and exists($default-logo-uri)">
            <xh:div class="navbar-brand">
                <xsl:choose>
                    <xsl:when test="ends-with($default-logo-uri, '.svg')">
                        <xh:picture>
                            <xh:source srcset="{$default-logo-uri}" type="image/svg+xml"/>
                            <xh:img src="{replace($default-logo-uri, '\.svg$', '.png')}" alt=""/>
                        </xh:picture>
                    </xsl:when>
                    <xsl:otherwise>
                        <xh:img src="{$default-logo-uri}" alt=""/>
                    </xsl:otherwise>
                </xsl:choose>
            </xh:div>
        </xsl:if>
    </xsl:template>

    <xsl:template match="fr:language-selector">
        <xf:group xxf:element="div" model="fr-form-model" class="fr-language-choice nav-item">
            <!-- Put default language first, then other languages -->
            <xf:var
                name="available-languages"
                model="fr-resources-model"
                value="frf:getFormLangSelection($app, $form, $fr-selector-resources/resource/@xml:lang/string())"/>

            <!-- NOTE: Resolve model here, as for now model within XBL component won't resolve -->
            <xf:group
                id="fr-language-selector"
                model="fr-resources-model"
                ref="
                    .[
                        xxf:property('oxf.fr.navbar.language-selector.enable') and
                        not(fr:is-readonly-mode())
                    ]">
                <fr:language-choice
                    id="fr-language-selector-select"
                    ref="$fr-selector-lang"
                    languages-ref="$available-languages"
                    appearance="{(@appearance, 'bootstrap')[1]}"
                    fr:dropdown-align="right"/>
            </xf:group>
        </xf:group>
    </xsl:template>

    <xsl:template match="fr:goto-content" name="fr-goto-content">
        <xsl:if test="not($is-theme-preview)">
            <xf:group
                model="fr-form-model"
                xxf:element="div"
                class="fr-goto-content"
                ref=".[
                    xxf:property('oxf.fr.navbar.skip-to-main-content.enable') and
                    not(fr:is-embedded())
                ]">
                <xh:a class="fr-skip-to-main-content" href="#fr-main-content">
                    <xf:output value="xxf:r('summary.labels.goto-content', '|fr-fr-resources|')"/>
                </xh:a>
            </xf:group>
        </xsl:if>
    </xsl:template>

    <xsl:template name="fr-user-nav-dropdown-content">
        <xh:a
            id="menu-button"
            href="#"
            class="btn btn-secondary dropdown-toggle"
            data-orbeon-bs-toggle="dropdown"
            aria-label="{{xxf:r('authentication.menu.label', '|fr-fr-resources|')}}">
            <xh:i class="fa fa-user"/>
        </xh:a>
        <xh:ul class="dropdown-menu dropdown-menu-end" role="menu" aria-labelledBy="menu-button">

            <xf:var name="is-logged-in"  value="exists(fr:username())"/>

            <!-- Who is logged in -->
            <xf:var
                name="logged-in-class"
                value="
                    if ($is-logged-in)
                    then ''
                    else 'xforms-hidden'
                "/>
            <xh:li role="presentation" class="dropdown-item disabled {{$logged-in-class}}">
                <xh:a role="menuitem" href="#" class="btn-link">
                    <xf:output value="
                        xxf:format-message(
                            xxf:r(
                                'authentication.menu.logged-in-as',
                                '|fr-fr-resources|'
                            ),
                            fr:username()
                        )"/>
                </xh:a>
            </xh:li>

            <xh:li role="presentation" class="dropdown-divider {{$logged-in-class}}"/>

            <!-- Logout -->
            <xf:var
                name="logout-url"
                value="xxf:evaluate-avt(xxf:property('oxf.fr.authentication.user-menu.uri.logout'))"/>
            <xf:var
                name="logout-class"
                value="
                    if ($is-logged-in and $logout-url != '')
                    then ''
                    else 'xforms-hidden'
                "/>
            <xh:li role="presentation" class="dropdown-item {{$logout-class}}">
                <xh:a role="menuitem" href="{{$logout-url}}" class="btn-link fr-logout-link">
                    <xf:output value="
                        xxf:r(
                            'authentication.menu.logout',
                            '|fr-fr-resources|'
                        )"/>
                </xh:a>
            </xh:li>

            <!-- Login -->
            <xf:var
                name="login-url"
                value="xxf:evaluate-avt(xxf:property('oxf.fr.authentication.user-menu.uri.login'))"/>
            <xf:var
                name="login-class"
                value="
                    if (not($is-logged-in) and $login-url != '')
                    then ''
                    else 'xforms-hidden'
                "/>
            <xh:li role="presentation" class="dropdown-item {{$login-class}}">
                <xh:a role="menuitem" href="{{$login-url}}" class="btn-link">
                    <xf:output value="
                        xxf:r(
                            'authentication.menu.login',
                            '|fr-fr-resources|'
                        )"/>
                </xh:a>
            </xh:li>

            <!-- Register -->
            <xf:var
                name="register-url"
                value="xxf:evaluate-avt(xxf:property('oxf.fr.authentication.user-menu.uri.register'))"/>
            <xf:var
                name="register-class"
                value="
                    if (not($is-logged-in) and $register-url != '')
                    then ''
                    else 'xforms-hidden'
                "/>
            <xh:li role="presentation" class="dropdown-item {{$register-class}}">
                <xh:a role="menuitem" href="{{$register-url}}" class="btn-link">
                    <xf:output value="
                        xxf:r(
                            'authentication.menu.register',
                            '|fr-fr-resources|'
                        )"/>
                </xh:a>
            </xh:li>

        </xh:ul>
    </xsl:template>

    <xsl:template match="fr:share-icon">
        <xf:group
            class="fr-share-nav"
            ref=".[
                xxf:property(string-join(('oxf.fr.navbar.share-button.enable', fr:app-name(), fr:form-name()), '.')) and
                not(fr:is-embedded())                                                                                and
                xxf:non-blank(xxf:instance('fr-share-dialog-instance')/possible-operations)                          and
                fr:mode() = (
                    'edit',
                    'view'
                )
            ]">

            <xf:trigger appearance="minimal" class="fr-share-button">
                <xf:label><xh:i class="fa fa-fw fa-share-nodes"/></xf:label>
                <xxf:show
                    event="DOMActivate"
                    dialog="fr-share-dialog"/>
            </xf:trigger>
        </xf:group>
    </xsl:template>

    <xsl:template match="fr:navbar-search-navigation">
        <xf:group
            class="fr-navbar-search-navigation"
            ref=".[
                xxf:property(string-join(('oxf.fr.navbar.search-navigation.enable', fr:app-name(), fr:form-name()), '.')) and
                not(fr:is-embedded())                                                                                    and
                not(fr:is-form-builder())                                                                                and
                fr:mode() = ('edit', 'view')                                                                             and
                xxf:non-blank(xxf:instance('fr-search-navigation-instance')/search-param)
            ]">
            <xf:var name="nav"   value="xxf:instance('fr-search-navigation-instance')"/>
            <xf:var name="pos"   value="$nav/position/string()"/>
            <xf:var name="total" value="xs:integer(($nav/total[. castable as xs:integer], 0)[1])"/>

            <xf:trigger
                appearance="minimal"
                xxf:readonly-appearance="dynamic"
                class="fr-search-nav-first"
                ref="xxf:instance('fr-triggers-instance')/search-first"
                xxf:title="{{xxf:r('detail.labels.search-first', '|fr-fr-resources|')}}">
                <xf:label>
                    <xh:i class="fa fa-fw fa-step-backward" aria-hidden="true"/>
                    <xh:span class="visually-hidden"><xf:output value="xxf:r('detail.labels.search-first', '|fr-fr-resources|')"/></xh:span>
                </xf:label>
                <xf:action event="DOMActivate" type="xpath">
                    fr:run-process('oxf.fr.detail.process', 'search-first')
                </xf:action>
            </xf:trigger>

            <xf:trigger
                appearance="minimal"
                xxf:readonly-appearance="dynamic"
                class="fr-search-nav-prev"
                ref="xxf:instance('fr-triggers-instance')/search-prev"
                xxf:title="{{xxf:r('detail.labels.search-prev', '|fr-fr-resources|')}}">
                <xf:label>
                    <xh:i class="fa fa-fw fa-chevron-left" aria-hidden="true"/>
                    <xh:span class="visually-hidden"><xf:output value="xxf:r('detail.labels.search-prev', '|fr-fr-resources|')"/></xh:span>
                </xf:label>
                <xf:action event="DOMActivate" type="xpath">
                    fr:run-process('oxf.fr.detail.process', 'search-prev')
                </xf:action>
            </xf:trigger>

            <xf:output
                class="fr-search-nav-position"
                ref=".[$total gt 0]"
                value="concat(if (xxf:non-blank($pos)) then $pos else '–', ' / ', $total)"/>

            <xf:trigger
                appearance="minimal"
                xxf:readonly-appearance="dynamic"
                class="fr-search-nav-next"
                ref="xxf:instance('fr-triggers-instance')/search-next"
                xxf:title="{{xxf:r('detail.labels.search-next', '|fr-fr-resources|')}}">
                <xf:label>
                    <xh:i class="fa fa-fw fa-chevron-right" aria-hidden="true"/>
                    <xh:span class="visually-hidden"><xf:output value="xxf:r('detail.labels.search-next', '|fr-fr-resources|')"/></xh:span>
                </xf:label>
                <xf:action event="DOMActivate" type="xpath">
                    fr:run-process('oxf.fr.detail.process', 'search-next')
                </xf:action>
            </xf:trigger>

            <xf:trigger
                appearance="minimal"
                xxf:readonly-appearance="dynamic"
                class="fr-search-nav-last"
                ref="xxf:instance('fr-triggers-instance')/search-last"
                xxf:title="{{xxf:r('detail.labels.search-last', '|fr-fr-resources|')}}">
                <xf:label>
                    <xh:i class="fa fa-fw fa-step-forward" aria-hidden="true"/>
                    <xh:span class="visually-hidden"><xf:output value="xxf:r('detail.labels.search-last', '|fr-fr-resources|')"/></xh:span>
                </xf:label>
                <xf:action event="DOMActivate" type="xpath">
                    fr:run-process('oxf.fr.detail.process', 'search-last')
                </xf:action>
            </xf:trigger>
        </xf:group>
    </xsl:template>

    <xsl:template match="fr:navbar-workflow-stage[$allow-navbar-workflow-stage]">
        <xf:output
            class="fr-workflow-stage"
            appearance="minimal"
            ref="fr:workflow-stage-value()[xxf:non-blank()]">
            <xf:label ref="xxf:r('detail.workflow-stage.label', '|fr-fr-resources|')"/>
        </xf:output>
    </xsl:template>

    <xsl:template match="fr:navbar-attachment-quota[$allow-navbar-attachment-quota]">
        <xf:var name="max-bytes" value="fr:attachment-form-max-size()"/>
        <xf:group
            class="fr-navbar-attachment-quota"
            ref=".[
                not(fr:is-embedded()) and
                not(fr:is-form-builder()) and
                fr:mode() = ('new', 'edit', 'test') and
                exists($max-bytes)
            ]">
            <xf:var name="used-bytes"      value="(fr:attachment-form-size(), 0)[1]"/>
            <xf:var name="remaining-bytes" value="(fr:attachment-form-remaining-size(), 0)[1]"/>
            <xf:var
                name="used-pct"
                value="
                    if ($max-bytes gt 0) then
                        min((100, xs:integer(round(($used-bytes * 100) div $max-bytes))))
                    else
                        100"/>
            <xf:var name="is-exhausted" value="$remaining-bytes le 0"/>
            <xh:span
                class="fr-navbar-attachment-quota-inner{{if ($is-exhausted) then ' fr-navbar-attachment-quota-exhausted' else ''}}"
                title="{{
                    xxf:format-message(
                        xxf:r('detail.attachment-quota.navbar-title', '|fr-fr-resources|'),
                        (
                            xxf:format-bytes($used-bytes),
                            xxf:format-bytes($max-bytes),
                            xxf:format-bytes($remaining-bytes)
                        )
                    )
                }}">
                <xh:i class="fa fa-fw fa-paperclip" aria-hidden="true"/>
                <xh:span class="fr-navbar-attachment-quota-bar" aria-hidden="true">
                    <xh:span class="fr-navbar-attachment-quota-fill" style="width: {{$used-pct}}%"/>
                </xh:span>
                <xf:output
                    class="fr-navbar-attachment-quota-text"
                    value="
                        xxf:format-message(
                            xxf:r('detail.attachment-quota.navbar-label', '|fr-fr-resources|'),
                            (
                                xxf:format-bytes($remaining-bytes),
                                xxf:format-bytes($max-bytes)
                            )
                        )"/>
            </xh:span>
        </xf:group>
    </xsl:template>

    <xsl:template match="fr:revision-history-icon[$allow-revision-history]">
        <xf:group
            class="fr-revision-history"
            ref=".[
                not(fr:is-embedded()) and
                fr:mode() = ('edit', 'view')
            ]">

            <xf:trigger appearance="minimal" class="fr-revision-history-button" xxf:title="{{xxf:r('components.revision-history.label', '|fr-fr-resources|')}}">
                <xf:label><xh:i class="fa fa-fw fa-history"/></xf:label>
                <xf:dispatch
                    event="DOMActivate"
                    name="fr-open"
                    targetid="fr-revision-history"/>
            </xf:trigger>
        </xf:group>
    </xsl:template>

    <xsl:template match="fr:color-scheme-selector">
        <xf:group
            class="fr-color-scheme-nav"
            ref=".[
                not(fr:mode() = 'test') and
                not(fr:is-embedded())   and (
                        fr:mode() = ('forms', 'admin', 'landing', 'console', 'analytics')  and xxf:property('oxf.fr.navbar.color-scheme-selector.enable') or
                    not(fr:mode() = ('forms', 'admin', 'landing', 'console', 'analytics')) and xxf:property(string-join(('oxf.fr.navbar.color-scheme-selector.enable', fr:app-name(), fr:form-name()), '.'))
                )
            ]">
            <xh:div class="dropdown">
                <xh:a
                    id="fr-color-scheme-toggle"
                    href="#"
                    class="btn btn-secondary dropdown-toggle"
                    data-orbeon-bs-toggle="dropdown"
                    aria-expanded="false"
                    title="{{xxf:r('components.color-scheme.toggle-theme', '|fr-fr-resources|')}}"
                    aria-label="{{xxf:r('components.color-scheme.toggle-theme', '|fr-fr-resources|')}}">
                    <xh:i class="fa fa-fw fa-circle-half-stroke fr-color-scheme-icon-active"/>
                </xh:a>
                <xh:ul class="dropdown-menu dropdown-menu-end" role="menu" aria-labelledby="fr-color-scheme-toggle">
                    <xh:li role="presentation" class="dropdown-item">
                        <xh:button type="button" role="menuitemradio" class="btn-link" data-orbeon-color-scheme="light">
                            <xh:i class="fa fa-fw fa-sun me-2"/>
                            <xf:output value="xxf:r('components.color-scheme.light', '|fr-fr-resources|')"/>
                        </xh:button>
                    </xh:li>
                    <xh:li role="presentation" class="dropdown-item">
                        <xh:button type="button" role="menuitemradio" class="btn-link" data-orbeon-color-scheme="dark">
                            <xh:i class="fa fa-fw fa-moon me-2"/>
                            <xf:output value="xxf:r('components.color-scheme.dark', '|fr-fr-resources|')"/>
                        </xh:button>
                    </xh:li>
                    <xh:li role="presentation" class="dropdown-item">
                        <xh:button type="button" role="menuitemradio" class="btn-link" data-orbeon-color-scheme="system">
                            <xh:i class="fa fa-fw fa-circle-half-stroke me-2"/>
                            <xf:output value="xxf:r('components.color-scheme.system', '|fr-fr-resources|')"/>
                        </xh:button>
                    </xh:li>
                </xh:ul>
            </xh:div>
        </xf:group>
    </xsl:template>

    <xsl:template match="fr:admin-nav">
        <xsl:if test="not($is-theme-preview)">
            <xf:group
                class="fr-admin-nav"
                ref=".[
                    not(fr:mode() = 'test')                         and
                    not(fr:is-embedded())                           and
                    xxf:property('oxf.fr.navbar.admin-menu.enable') and
                    (
                        frf:isFormsAdminAuthorized() or
                        ({if (frf:isConfigurationAvailable()) then 'frf:isConfigurationAuthorized()' else 'false()'}) or
                        ({if (frf:isAdminConsoleAvailable())  then 'frf:isConsoleAuthorized()'       else 'false()'}) or
                        frf:isAnalyticsAuthorized()
                    )
                ]">
                <xf:var name="show-forms-admin"   value="frf:isFormsAdminAuthorized()"/>
                <xf:var name="show-configuration" value="{if (frf:isConfigurationAvailable()) then 'frf:isConfigurationAuthorized()' else 'false()'}"/>
                <xf:var name="show-console"       value="{if (frf:isAdminConsoleAvailable())  then 'frf:isConsoleAuthorized()'       else 'false()'}"/>
                <xf:var name="show-analytics"     value="frf:isAnalyticsAuthorized()"/>

                <xh:div class="dropdown">
                    <xh:button
                        id="fr-admin-menu-button"
                        type="button"
                        class="btn btn-secondary dropdown-toggle"
                        data-orbeon-bs-toggle="dropdown"
                        aria-expanded="false"
                        title="{{xxf:r('landing.titles.admin', '|fr-fr-resources|')}}"
                        aria-label="{{xxf:r('landing.titles.admin', '|fr-fr-resources|')}}">
                        <xh:i class="fa fa-fw fa-sliders fr-admin-nav-icon" aria-hidden="true"/>
                        <xh:span class="fr-admin-nav-label">
                            <xf:output value="xxf:r('landing.titles.admin', '|fr-fr-resources|')"/>
                        </xh:span>
                    </xh:button>
                    <xh:ul class="dropdown-menu dropdown-menu-end" aria-labelledby="fr-admin-menu-button">
                        <xh:li class="dropdown-item {{'xforms-hidden'[not($show-forms-admin)]}}">
                            <xh:a href="/fr/admin" class="btn-link">
                                <xsl:if test="$is-home">
                                    <xsl:attribute name="aria-current">{if (xxf:get-request-path() = '/fr/admin') then 'page' else 'false'}</xsl:attribute>
                                </xsl:if>
                                <xh:i class="fa fa-fw fa-sliders me-2" aria-hidden="true"/>
                                <xf:output value="xxf:r('landing.titles.form-runner-admin', '|fr-fr-resources|')"/>
                                <xh:i class="fa fa-fw fa-check fr-admin-nav-check" aria-hidden="true"/>
                            </xh:a>
                        </xh:li>
                        <xh:li class="dropdown-item {{'xforms-hidden'[not($show-configuration)]}}">
                            <xh:a href="/fr/orbeon/configuration/new" class="btn-link">
                                <xsl:if test="$is-form-configuration">
                                    <xsl:attribute name="aria-current">page</xsl:attribute>
                                </xsl:if>
                                <xh:i class="fa fa-fw fa-gear me-2" aria-hidden="true"/>
                                <xf:output value="xxf:r('landing.titles.configuration', '|fr-fr-resources|')"/>
                                <xh:i class="fa fa-fw fa-check fr-admin-nav-check" aria-hidden="true"/>
                            </xh:a>
                        </xh:li>
                        <xh:li class="dropdown-item {{'xforms-hidden'[not($show-console)]}}">
                            <xh:a href="/fr/console" class="btn-link">
                                <xsl:if test="$is-console">
                                    <xsl:attribute name="aria-current">page</xsl:attribute>
                                </xsl:if>
                                <xh:i class="fa fa-fw fa-gauge-high me-2" aria-hidden="true"/>
                                <xf:output value="xxf:r('landing.titles.admin-console', '|fr-fr-resources|')"/>
                                <xh:i class="fa fa-fw fa-check fr-admin-nav-check" aria-hidden="true"/>
                            </xh:a>
                        </xh:li>
                        <xh:li class="dropdown-item {{'xforms-hidden'[not($show-analytics)]}}">
                            <xh:a class="btn-link">
                                <xsl:attribute name="href">
                                    <xsl:choose>
                                        <xsl:when test="$is-form-analytics">/fr/analytics?app={{encode-for-uri(fr:app-name())}}&amp;form={{encode-for-uri(fr:form-name())}}</xsl:when>
                                        <xsl:otherwise>/fr/analytics</xsl:otherwise>
                                    </xsl:choose>
                                </xsl:attribute>
                                <xsl:if test="$is-analytics">
                                    <xsl:attribute name="aria-current">page</xsl:attribute>
                                </xsl:if>
                                <xh:i class="fa fa-fw fa-chart-column me-2" aria-hidden="true"/>
                                <xf:output value="xxf:r('landing.titles.forms-analytics', '|fr-fr-resources|')"/>
                                <xh:i class="fa fa-fw fa-check fr-admin-nav-check" aria-hidden="true"/>
                            </xh:a>
                        </xh:li>
                    </xh:ul>
                </xh:div>
            </xf:group>
        </xsl:if>
    </xsl:template>

    <xsl:template match="fr:user-nav">
        <xf:group
            class="fr-user-nav"
            ref=".[
                not(fr:mode() = 'test')                                and
                xxf:property('oxf.fr.authentication.user-menu.enable') and (: Q: Why is this not by app/form? :)
                not(fr:is-embedded())
            ]">
            <xh:div class="dropdown">
                <xsl:call-template name="fr-user-nav-dropdown-content"/>
            </xh:div>
        </xf:group>
    </xsl:template>

    <xsl:template match="fr:navbar-home-link">
        <xf:switch
            class="fr-navbar-home-link"
            xxf:update="full"
            caseref="
                not(fr:mode() = ('test', 'landing'))           and
                xxf:property('oxf.fr.navbar.home-link.enable') and
                not(fr:is-embedded())">
            <xf:case value="true()">
                <xh:a href="/fr/" title="{{xxf:r('landing.title', '|fr-fr-resources|')}}"><xh:i class="fa fa-th"/></xh:a>
            </xf:case>
            <xf:case value="false()"/>
        </xf:switch>
    </xsl:template>

    <xsl:template match="fr:version">
        <xsl:if test="$version">
            <fr:row>
                <xh:div class="fr-orbeon-version"><xsl:value-of select="$version"/></xh:div>
            </fr:row>
        </xsl:if>
    </xsl:template>

    <!-- Content handled separately -->
    <xsl:template match="fr:dialogs"/>

    <xsl:template name="fr-dialogs">
        <!-- Copy custom dialogs under fr:dialogs only (other dialogs will be left in place) -->
        <xsl:apply-templates select=".//fr:dialogs//xxf:dialog" mode="within-dialogs"/>

        <!-- Misc standard dialogs -->
        <xi:include href="oxf:/apps/fr/includes/clear-dialog.xhtml"      xxi:omit-xml-base="true"/>
        <xi:include href="oxf:/apps/fr/includes/submission-dialog.xhtml" xxi:omit-xml-base="true"/>
        <xi:include href="oxf:/apps/fr/includes/validation-dialog.xhtml" xxi:omit-xml-base="true"/>
        <xi:include href="oxf:/apps/fr/includes/conflict-dialog.xhtml"   xxi:omit-xml-base="true"/>

        <!-- Include dialogs from property -->
        <xsl:variable
            name="custom-dialogs"
            select="p:split(p:property(string-join(('oxf.fr.detail.dialogs.custom', $app, $form), '.'), $property-profile-opt))"/>
        <xsl:for-each select="$custom-dialogs">
            <!-- Make sure to use `p:doc()` in order to allow caching -->
            <xsl:copy-of select="p:doc(.)"/>
        </xsl:for-each>

        <!-- Error dialog -->
        <fr:alert-dialog id="fr-error-dialog">
            <fr:label ref="$fr-resources/detail/messages/error-dialog-title"/>
            <fr:neutral-choice/>
        </fr:alert-dialog>

        <!-- Generic confirmation dialog (message must be passed dynamically) -->
        <fr:alert-dialog id="fr-confirmation-dialog">
            <fr:label ref="$fr-resources/detail/messages/confirmation-dialog-title"/>
            <fr:negative-choice>
                <xf:action event="DOMActivate" type="xpath">
                    fr:run-process('oxf.fr.detail.process', 'abort')
                </xf:action>
            </fr:negative-choice>
            <fr:positive-choice>
                <xf:action event="DOMActivate" type="xpath">
                    fr:run-process('oxf.fr.detail.process', 'resume')
                </xf:action>
            </fr:positive-choice>
        </fr:alert-dialog>

        <!-- Action continuation dialog -->
        <fr:alert-dialog id="fr-action-continuation-dialog">
            <fr:label ref="$fr-resources/detail/messages/confirmation-dialog-title"/>
            <fr:negative-choice/>
            <fr:positive-choice/>
        </fr:alert-dialog>

        <xxf:dialog
            id="fr-share-dialog"
            class="fr-dialog-share"
            model="fr-persistence-model"
            level="modal"
            close="true"
            draggable="true">
            <xf:label ref="xxf:r('share-dialog.label', '|fr-fr-resources|')"/>

            <xf:action event="xxforms-dialog-open">
                <xf:setvalue
                    ref="instance('fr-share-dialog-instance')/selected-operations"
                    value="'read'"/>
            </xf:action>

            <xf:action event="xxforms-dialog-close">
                <xf:setvalue
                    iterate="instance('fr-share-dialog-instance')"
                    ref="."/>
            </xf:action>

            <fr:grid ref="instance('fr-share-dialog-instance')">
                <fr:c x="1" w="12" y="1">
                    <xf:output value="xxf:r('share-dialog.body', '|fr-fr-resources|')" mediatype="text/html"/>
                </fr:c>
                <fr:c x="1" w="12" y="2">
                    <xf:output
                        id="my-output"
                        appearance="clipboard-copy"
                        ref="link">
                        <xf:label appearance="minimal" ref="xxf:r('share-dialog.link', '|fr-fr-resources|')"/>
                    </xf:output>
                </fr:c>
                <fr:c x="1" w="4" y="3">
                     <xf:select1 appearance="minimal" ref="selected-operations">
                        <xf:label appearance="minimal" ref="xxf:r('share-dialog.select-operations', '|fr-fr-resources|')"/>
                        <xf:item>
                            <xf:label ref="xxf:r('share-dialog.readonly', '|fr-fr-resources|')"/>
                            <xf:value>read</xf:value>
                        </xf:item>
                        <xf:item>
                            <xf:label ref="xxf:r('share-dialog.readwrite', '|fr-fr-resources|')"/>
                            <xf:value>read update</xf:value>
                        </xf:item>
                        <xf:setvalue
                            event="xforms-enabled xforms-value-changed"
                            ref="instance('fr-share-dialog-instance')/link"
                            value="
                                fr:form-runner-link(
                                    if (instance('fr-share-dialog-instance')/selected-operations = 'read') then
                                        'view'
                                    else if (instance('fr-share-dialog-instance')/selected-operations = 'read update') then
                                        'edit'
                                    else
                                        error(),
                                    true()
                                )"/>
                    </xf:select1>
                </fr:c>
            </fr:grid>

            <xh:div class="fr-dialog-buttons">
                <xf:trigger appearance="xxf:primary">
                    <xf:label ref="xxf:r('buttons.close', '|fr-fr-resources|')" mediatype="text/html"/>
                    <xf:action event="DOMActivate">
                        <xxf:hide dialog="fr-share-dialog"/>
                    </xf:action>
                </xf:trigger>
            </xh:div>
        </xxf:dialog>

        <xf:action
            ev:event="xxforms-upload-done"
            ev:observer="fr-view-component"
            ev:defaultAction="cancel"
            xxf:phantom="true"
            if="not(fr:is-browser-environment()) (: https://github.com/orbeon/orbeon-forms/issues/6171 :)"
            type="xpath">
            frf:successMessage(
                xxf:r(
                    'detail.messages.upload-done',
                    '|fr-fr-resources|'
                )
            )
        </xf:action>

        <xf:var
            name="session-expiration-dialog-enabled"
            value="xxf:property(string-join(('oxf.fr.detail.session-expiration-dialog.enabled', fr:app-name(), fr:form-name()), '.'))"/>

        <!-- Session about to expire or expired dialog, when the heartbeat is disabled -->
        <xh:dialog class="xforms-dialog fr-session-expiration-dialog fr-feature-{{ if ($session-expiration-dialog-enabled) then 'enabled' else 'disabled' }}">
            <xh:div class="xxforms-dialog-head">
                <xf:output value="$fr-resources/detail/session-expiration/title/expiring"/>
                <xf:output value="$fr-resources/detail/session-expiration/title/expired"/>
            </xh:div>
            <xh:div class="xxforms-dialog-body">
                <xf:output mediatype="text/html" value="$fr-resources/detail/session-expiration/message/expiring"/>
                <xf:output mediatype="text/html" value="$fr-resources/detail/session-expiration/message/expired"/>
                <xh:div class="fr-dialog-buttons">
                    <xh:button class="btn btn-primary fr-renew-button">
                        <xf:output value="$fr-resources/detail/session-expiration/renew-button"/>
                    </xh:button>
                    <xh:button class="btn btn-primary fr-reload-button ladda-button" data-style="slide-left">
                        <xf:output value="$fr-resources/detail/session-expiration/reload-button"/>
                    </xh:button>
                </xh:div>
            </xh:div>
        </xh:dialog>

        <!-- Duplicate tab dialog -->
        <xh:dialog class="xforms-dialog fr-duplicate-tab-dialog">
            <xh:div class="xxforms-dialog-head">
                <xf:output value="$fr-resources/detail/tab-duplication/title"/>
            </xh:div>
            <xh:div class="xxforms-dialog-body">
                <xf:output mediatype="text/html" value="$fr-resources/detail/tab-duplication/message"/>
            </xh:div>
        </xh:dialog>

    </xsl:template>

    <!-- Error summary added by Form Runner -->
    <xsl:template match="fr:error-summary[@position]">
        <xsl:variable name="position" select="@position" as="xs:string"/>

        <!-- NOTE: We used to only handle events coming from controls bound to "fr-form-instance" instance, but this
             doesn't work with "section templates". We now use the observer mechanism of fr:error-summary -->

        <!-- For form builder we disable the error summary and say that the form is always valid -->
        <xsl:if test="not($is-form-builder)">
            <fr:row>
                <fr:error-summary
                    id="error-summary-control-{$position}"
                    observer="fr-view-component fr-captcha"
                    model="fr-error-summary-model"
                    alerts-count-ref="counts/@alert"
                    errors-count-ref="counts/@error"
                    warnings-count-ref="counts/@warning"
                    infos-count-ref="counts/@info"
                    visible-alerts-count-ref="visible-counts/@alert"
                    visible-errors-count-ref="visible-counts/@error"
                    visible-warnings-count-ref="visible-counts/@warning"
                    visible-infos-count-ref="visible-counts/@info"
                    valid-ref="valid"
                >
                    <fr:label>
                        <!-- If there are e.g. some errors AND warnings, the formatter will display a generic word such as "message" -->
                        <xf:output
                            value="
                                xxf:format-message(
                                    xxf:r('errors.summary-title', '|fr-fr-resources|'),
                                    (
                                        xxf:instance('fr-error-summary-instance')/visible-counts/(
                                            if (count((@error, @warning, @info)[. gt 0]) gt 1) then
                                                3
                                            else if (@error gt 0) then
                                                0
                                            else if (@warning gt 0) then
                                                1
                                            else if (@info gt 0) then
                                                2
                                            else
                                                4
                                        ),
                                        xxf:instance('fr-error-summary-instance')/visible-counts/xs:integer(@alert)
                                    )
                                )"/>
                    </fr:label>
                    <xsl:if test="$position = 'bottom'">
                        <fr:header/>
                    </xsl:if>
                    <xsl:if test="$position = 'top'">
                        <fr:footer/>
                    </xsl:if>
                </fr:error-summary>
            </fr:row>
        </xsl:if>

    </xsl:template>

    <xsl:template match="fr:status-icons" name="fr-status-icons">
        <!-- Status icons for detail page -->

        <xsl:if test="not($is-form-configuration)">
        <xf:group
            model="fr-form-model"
            ref=".[not($fr-mode = ('summary', 'home', 'landing', 'console', 'analytics'))]"
            class="fr-status-icons nav-item">

            <xf:group model="fr-error-summary-model" ref=".[visible-counts/@alert gt 0]">
                <!-- Form has error or warning messages -->
                <xf:repeat ref="visible-counts/(@error, @warning, @info)[. gt 0]">
                    <xf:var name="level" value="name()"/>
                    <xf:var name="count" value="xs:integer(.)"/>
                    <xf:var name="title" value="xxf:format-message(xxf:r(concat('detail.validity-status.', $level, '.title'), '|fr-fr-resources|'), ($count))"/>
                    <xf:var name="body"  value="xxf:format-message(xxf:r(concat('detail.validity-status.', $level, '.body'),  '|fr-fr-resources|'), ($count))"/>
                    <xh:span
                        class="fr-validity-badge"
                        tabindex="0"
                        role="button"
                        aria-label="{{$title}}"
                        data-orbeon-title="{{$title}}"
                        data-orbeon-content="{{$body}}">
                        <xh:span class="badge badge-{{if ($level = 'error') then 'important' else if ($level = 'warning') then 'warning' else 'info'}}">
                            <xf:output value="$count"/>
                        </xh:span>
                    </xh:span>
                </xf:repeat>
            </xf:group>
            <xf:group model="fr-error-summary-model" ref=".[visible-counts/@alert = 0]" class="fr-validity-icon">
                <!-- Form has no error or warning messages -->
                <xf:group model="fr-form-model">
                    <!-- Without aria-hidden="false", this focusable icon gets aria-hidden="true", like any xh:i with class fa -->
                    <xh:i
                        class="fa fa-check fa-fw fr-status-valid"
                        tabindex="0"
                        role="button"
                        aria-hidden="false"
                        aria-label="{{$fr-resources/detail/validity-status/valid/title}}"
                        data-orbeon-title="{{$fr-resources/detail/validity-status/valid/title}}"
                        data-orbeon-content="{{$fr-resources/detail/validity-status/valid/body}}"/>
                </xf:group>
            </xf:group>
            <xsl:if test="not($view-appearance-opt = 'fr:formula-debugger')">
                <xf:group
                    model="fr-persistence-model"
                    ref="instance('fr-persistence-instance')"
                    class="fr-data-icon fr-data-status-{{data-display-status}}">
                    <xf:group model="fr-form-model">
                        <xh:i
                            class="fa-regular fa-file fa-fw fr-status-new"
                            tabindex="0"
                            role="button"
                            aria-label="{{$fr-resources/detail/data-status/new/title}}"
                            data-orbeon-title="{{$fr-resources/detail/data-status/new/title}}"
                            data-orbeon-content="{{$fr-resources/detail/data-status/new/body}}"/>
                        <xh:i
                            class="fa-solid fa-file-circle-check fa-fw fr-status-safe"
                            tabindex="0"
                            role="button"
                            aria-label="{{$fr-resources/detail/data-status/safe/title}}"
                            data-orbeon-title="{{$fr-resources/detail/data-status/safe/title}}"
                            data-orbeon-content="{{$fr-resources/detail/data-status/safe/body}}"/>
                        <xh:i
                            class="fa-solid fa-file-pen fa-fw fr-status-autosaved"
                            tabindex="0"
                            role="button"
                            aria-label="{{$fr-resources/detail/data-status/autosaved/title}}"
                            data-orbeon-title="{{$fr-resources/detail/data-status/autosaved/title}}"
                            data-orbeon-content="{{$fr-resources/detail/data-status/autosaved/body}}"/>
                        <xh:i
                            class="fa-solid fa-file-circle-exclamation fa-fw fr-status-unsafe"
                            tabindex="0"
                            role="button"
                            aria-label="{{$fr-resources/detail/data-status/unsafe/title}}"
                            data-orbeon-title="{{$fr-resources/detail/data-status/unsafe/title}}"
                            data-orbeon-content="{{$fr-resources/detail/data-status/unsafe/body}}"/>
                    </xf:group>
                </xf:group>
            </xsl:if>
        </xf:group>
        </xsl:if>
    </xsl:template>

    <!-- Success and ephemeral error messages -->
    <xsl:template match="fr:messages" name="fr-messages">
        <xsl:choose>
            <xsl:when test="$messages-toast">
                <xf:switch
                    class="fr-messages"
                    model="fr-persistence-model"
                    ref=".[instance('fr-persistence-instance')/message != '']"
                    xh:aria-live="polite">

                    <xf:case id="fr-message-none">
                        <xh:span/>
                    </xf:case>
                    <xf:case id="fr-message-success">
                        <xsl:if test="$messages-delay gt 0">
                            <xf:action event="xforms-select">
                                <xf:dispatch name="fr-clear-message" targetid="fr-persistence-model" delay="{$messages-delay}">
                                    <xf:property name="seq" value="instance('fr-persistence-instance')/message/@seq/string()"/>
                                </xf:dispatch>
                            </xf:action>
                        </xsl:if>
                        <xf:action event="xforms-select" type="javascript">
                            <xf:body><![CDATA[
                                document.querySelectorAll('.fr-messages-toast-container .toast').forEach(function(t) {
                                    t.classList.add('show');
                                });
                            ]]></xf:body>
                        </xf:action>
                        <xh:div class="toast-container position-fixed {$messages-position-classes} p-3 fr-messages-toast-container">
                            <xh:div class="toast fr-callout fr-callout-success fr-message-toast-success fade show" role="alert" aria-live="assertive" aria-atomic="true">
                                <xh:i class="fa fa-circle-check fr-callout-icon" aria-hidden="true"/>
                                <xh:div class="toast-body fr-callout-content">
                                    <xf:output value="instance('fr-persistence-instance')/message" mediatype="text/html" class="fr-message-success"/>
                                </xh:div>
                                <xh:button type="button" class="btn-close" data-orbeon-bs-dismiss="toast" aria-label="{{xxf:r('buttons.close-message', '|fr-fr-resources|')}}" onclick="ORBEON.xforms.Document.dispatchEvent('fr-persistence-model', 'fr-clear-message');"/>
                            </xh:div>
                        </xh:div>
                    </xf:case>
                    <xf:case id="fr-message-error">
                        <xsl:if test="$messages-delay gt 0">
                            <xf:action event="xforms-select">
                                <xf:dispatch name="fr-clear-message" targetid="fr-persistence-model" delay="{$messages-delay}">
                                    <xf:property name="seq" value="instance('fr-persistence-instance')/message/@seq/string()"/>
                                </xf:dispatch>
                            </xf:action>
                        </xsl:if>
                        <xf:action event="xforms-select" type="javascript">
                            <xf:body><![CDATA[
                                document.querySelectorAll('.fr-messages-toast-container .toast').forEach(function(t) {
                                    t.classList.add('show');
                                });
                            ]]></xf:body>
                        </xf:action>
                        <xh:div class="toast-container position-fixed {$messages-position-classes} p-3 fr-messages-toast-container">
                            <xh:div class="toast fr-callout fr-callout-error fr-message-toast-error fade show" role="alert" aria-live="assertive" aria-atomic="true">
                                <xh:i class="fa fa-circle-exclamation fr-callout-icon" aria-hidden="true"/>
                                <xh:div class="toast-body fr-callout-content">
                                    <xf:output value="instance('fr-persistence-instance')/message" mediatype="text/html" class="fr-message-error"/>
                                </xh:div>
                                <xh:button type="button" class="btn-close" data-orbeon-bs-dismiss="toast" aria-label="{{xxf:r('buttons.close-message', '|fr-fr-resources|')}}" onclick="ORBEON.xforms.Document.dispatchEvent('fr-persistence-model', 'fr-clear-message');"/>
                            </xh:div>
                        </xh:div>
                    </xf:case>
                    <xf:case id="fr-message-info">
                        <xsl:if test="$messages-delay gt 0">
                            <xf:action event="xforms-select">
                                <xf:dispatch name="fr-clear-message" targetid="fr-persistence-model" delay="{$messages-delay}">
                                    <xf:property name="seq" value="instance('fr-persistence-instance')/message/@seq/string()"/>
                                </xf:dispatch>
                            </xf:action>
                        </xsl:if>
                        <xf:action event="xforms-select" type="javascript">
                            <xf:body><![CDATA[
                                document.querySelectorAll('.fr-messages-toast-container .toast').forEach(function(t) {
                                    t.classList.add('show');
                                });
                            ]]></xf:body>
                        </xf:action>
                        <xh:div class="toast-container position-fixed {$messages-position-classes} p-3 fr-messages-toast-container">
                            <xh:div class="toast fr-callout fr-callout-info fr-message-toast-info fade show" role="status" aria-live="polite" aria-atomic="true">
                                <xh:i class="fa fa-circle-info fr-callout-icon" aria-hidden="true"/>
                                <xh:div class="toast-body fr-callout-content">
                                    <xf:output value="instance('fr-persistence-instance')/message" mediatype="text/html" class="fr-message-info"/>
                                </xh:div>
                                <xh:button type="button" class="btn-close" data-orbeon-bs-dismiss="toast" aria-label="{{xxf:r('buttons.close-message', '|fr-fr-resources|')}}" onclick="ORBEON.xforms.Document.dispatchEvent('fr-persistence-model', 'fr-clear-message');"/>
                            </xh:div>
                        </xh:div>
                    </xf:case>

                </xf:switch>
            </xsl:when>
            <xsl:otherwise>
                <xf:switch
                    class="fr-messages"
                    model="fr-persistence-model"
                    ref=".[instance('fr-persistence-instance')/message != '']"
                    xh:aria-live="polite">

                    <xf:case id="fr-message-none">
                        <xh:span/>
                    </xf:case>
                    <xf:case id="fr-message-success">
                        <xf:output value="instance('fr-persistence-instance')/message" mediatype="text/html" class="fr-message-success alert alert-success"/>
                    </xf:case>
                    <xf:case id="fr-message-error">
                        <xf:output value="instance('fr-persistence-instance')/message" mediatype="text/html" class="fr-message-error alert alert-error"/>
                    </xf:case>
                    <xf:case id="fr-message-info">
                        <xf:output value="instance('fr-persistence-instance')/message" mediatype="text/html" class="fr-message-info alert alert-info"/>
                    </xf:case>

                </xf:switch>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:template>

    <xsl:template match="fr:template-buttons-bar" name="fr-buttons-bar">

        <xsl:param name="buttons-property"  tunnel="yes" as="xs:string*"  select="()"/>
        <xsl:param name="highlight-primary" tunnel="yes" as="xs:boolean?" select="()"/>
        <xsl:param name="inverse"           tunnel="yes" as="xs:boolean?" select="()"/>

        <!-- Nothing below must statically depend on the mode -->
        <xsl:choose>
            <xsl:when test="exists($custom-buttons) and empty($buttons-property)">
                <xh:span class="fr-buttons{' fr-buttons-inline'[$buttons-bar-inline]}">
                    <xsl:apply-templates select="$custom-buttons/node()"/>
                </xh:span>
            </xsl:when>
            <xsl:when test="not($hide-buttons-bar)">
                <xf:var
                    name="hide-buttons-bar"
                    value="xxf:non-blank($_fr-persistence-instance/found-document-message-to-show) or
                           $_fr-document-available-too-early-or-late"/>
                <xf:group
                    model="fr-form-model"
                    class="fr-buttons{' fr-buttons-inline'[$buttons-bar-inline and empty($buttons-property)]}"
                    ref=".[not($hide-buttons-bar)]">
                    <fr:buttons-bar
                        buttons-property="{$buttons-property}"
                        highlight-primary="{$highlight-primary}"
                        inverse="{$inverse}"/>
                </xf:group>
            </xsl:when>
            <xsl:otherwise/>
        </xsl:choose>
    </xsl:template>

    <xsl:template match="fr:pdf-header-footer[$is-readonly-mode]">

        <xsl:variable
            xmlns:FormRunnerPdfConfig="java:org.orbeon.oxf.fr.pdf.PdfConfig20231"
            name="pdf-header-footer-config-elem"
            select="FormRunnerPdfConfig:getHeaderFooterConfigXml($app, $form, $metadata, $property-profile-opt)/*"/>

        <xsl:if test="exists($pdf-header-footer-config-elem/pages/*/*/*/values)">
            <xf:group ref="instance('fr-form-instance')[fr:mode() = 'pdf']" class="fr-pdf-header-footer-details xforms-hidden">

                <!-- We need this in XForms as well, so we can handle the choice of language dynamically -->
                <xf:var
                    xmlns:FormRunnerPdfConfig="java:org.orbeon.oxf.fr.pdf.PdfConfig20231"
                    name="pdf-header-footer-config-elem"
                    value="FormRunnerPdfConfig:getHeaderFooterConfigXml(fr:app-name(), fr:form-name(), xxf:instance('fr-form-metadata'), ())/*"/>

                <!-- Poor man's hashmap until we use XSLT 3 -->
                <xsl:variable
                    name="custom-css-class-to-control-names-map"
                    as="element(_)"
                    select="frf:buildCustomCssClassToControlNamesMapDocument($body)"/>

                <!-- Parameters are shared among all settings -->
                <!-- TODO: Error in comparison when the variable contains a `map()` -->
    <!--            <xf:var-->
    <!--                name="template-params"-->
    <!--                value="{fr:build-template-param-map($pdf-header-footer-config-elem/parameters/_, ())}"/>-->

                <xsl:for-each select="$pdf-header-footer-config-elem/pages/*/*/*[exists(values)]">
                    <xf:output
                        class="fr-{../../name()}-{../name()}-{name()}"
                        ref=".[{(visible[not(@type = 'null')], 'true()')[1]}]"
                        value="
                            let $current  := $pdf-header-footer-config-elem/pages/{../../name()}/{../name()}/{name()},
                                $template := $current/values/(*[name() = fr:lang()], *[name() = '_'], *)[1]
                            return
                                if (exists($template)) then
                                    concat(
                                        '&quot;',
                                        xxf:process-template(
                                            replace($template, '&quot;', '\\&quot;'),
                                            'en', (: unused! :)
                                            {
                                                fr:build-template-param-map(
                                                    $pdf-header-footer-config-elem/parameters/*,
                                                    (),
                                                    true(),
                                                    false(),
                                                    $custom-css-class-to-control-names-map
                                                )
                                            }
                                        ),
                                        '&quot;'
                                    )
                                else
                                    ''"/>
                </xsl:for-each>

            </xf:group>
        </xsl:if>

    </xsl:template>

    <xsl:template match="fr:toc[exists($toc-position-opt)]" name="fr-toc">
        <!-- This is statically built in XSLT instead of using XForms -->
        <xf:group
            model="fr-form-model"
            ref="instance('fr-form-instance')[$_fr-show-form-data]"
            class="fr-toc sidebar-nav"
            xxf:element="div">
            <xh:ul class="nav">
                <xh:li class="nav-header"><xf:output ref="$fr-resources/summary/titles/toc"/></xh:li>
                <xsl:apply-templates select="$body" mode="fr-toc-sections">
                    <xsl:with-param name="is-wizard"              select="false()" tunnel="yes"/>
                    <xsl:with-param name="static-app"             select="$app"    tunnel="yes"/>
                    <xsl:with-param name="static-form"            select="$form"   tunnel="yes"/>
                    <xsl:with-param name="static-subsections-nav" select="true()"  tunnel="yes"/>
                    <xsl:with-param name="static-subsections-toc" select="'all'"   tunnel="yes"/>
                </xsl:apply-templates>
            </xh:ul>
        </xf:group>
    </xsl:template>

    <!-- Unroll configured Landing cards statically so each `<fr:card-form-data>` gets a distinct `prefixedId` for `<xxf:dynamic>` -->
    <xsl:template match="fr:landing-cards">
        <xsl:variable name="is-demos"   select="@group = 'demos'" as="xs:boolean"/>
        <xsl:variable name="id-prefix"  select="if ($is-demos) then 'demo' else 'workspace'" as="xs:string"/>
        <xsl:variable name="cards-var"  select="if ($is-demos) then '$demo-cards' else '$workspace-cards'" as="xs:string"/>
        <xsl:variable name="all-cards"  select="frf:landingCardsXml()/*/_" as="element()*"/>
        <xsl:variable
            name="group-cards"
            select="
                if ($is-demos) then
                    $all-cards[
                        card-type = ('published-forms', 'form-data') and app = ('orbeon-demos', 'orbeon-features')
                    ]
                else
                    $all-cards[
                        not(
                            card-type = ('published-forms', 'form-data') and app = ('orbeon-demos', 'orbeon-features')
                        )
                    ]"
            as="element()*"/>

        <xsl:for-each select="$group-cards">
            <xsl:variable name="pos" select="position()" as="xs:integer"/>
            <xsl:choose>
                <xsl:when test="card-type = 'quick-links'">
                    <fr:card-quick-links
                        id="{$id-prefix}-quick-links-card-{$pos}"
                        context="{$cards-var}[{$pos}]"
                        ref="."
                        links="{{string-join(if (links/@type = 'array') then links/_ else links, ' ')}}"
                        layout="{{layout}}"
                        filter="{{instance('fr-landing-ui-instance')/@filter}}"
                    >
                        <xf:label
                            ref="
                                if (title/@type = 'object') then
                                    title/(*[local-name() = xxf:lang()], *[local-name() = '_'], *)[1]
                                else if (xxf:non-blank(title)) then
                                    xxf:r(title, '|fr-fr-resources|')
                                else
                                    ()"/>
                        <xf:help
                            ref="
                                if (description/@type = 'object') then
                                    description/(*[local-name() = xxf:lang()], *[local-name() = '_'], *)[1]
                                else if (xxf:non-blank(description)) then
                                    xxf:r(description, '|fr-fr-resources|')
                                else
                                    ()"/>
                    </fr:card-quick-links>
                </xsl:when>
                <xsl:when test="card-type = 'published-forms'">
                    <fr:card-published-forms
                        id="{$id-prefix}-published-form-card-{$pos}"
                        context="{$cards-var}[{$pos}]"
                        ref="."
                        active="{if ($is-demos) then '{$has-demo-cards and (not($has-workspace-cards) or instance(''fr-landing-ui-instance'')/@demos-active = ''true'')}' else '{$has-workspace-cards and (not($has-demo-cards) or instance(''fr-landing-ui-instance'')/@workspace-active = ''true'')}'}"
                        app="{{app}}"
                        thumbnail="{{thumbnail}}"
                        sort-by="{{sort-by}}"
                        sort-direction="{{sort-direction}}"
                        link-to="{{link-to}}"
                        include-in-progress="{{include-in-progress}}"
                        show-edit-link="{{show-edit-link}}"
                        filter="{{instance('fr-landing-ui-instance')/@filter}}"
                        refresh-token="{{instance('fr-landing-ui-instance')/@{if ($is-demos) then 'demos-refresh-token' else 'workspace-refresh-token'}}}"
                    >
                        <xsl:choose>
                            <xsl:when test="$is-demos">
                                <xsl:attribute name="hide-when-empty" select="'true'"/>
                                <xsl:attribute name="strip-title-prefix" select="'^(Orbeon(\s+Forms)?\s+Demo|Démo\s+Orbeon(\s+Forms)?)\s*:\s*'"/>
                            </xsl:when>
                            <xsl:otherwise>
                                <xsl:attribute name="exclude-apps" select="'{string-join(if (exclude-apps/@type = ''array'') then exclude-apps/_ else exclude-apps, '' '')}'"/>
                                <xsl:attribute name="empty-action-href" select="'{if ($is-allow-form-builder and xxf:is-blank(app)) then ''/fr/orbeon/builder/new'' else ''''}'"/>
                                <xsl:attribute name="empty-action-label" select="'{if ($is-allow-form-builder and xxf:is-blank(app)) then $new-form-label else ''''}'"/>
                            </xsl:otherwise>
                        </xsl:choose>
                        <xf:label
                            ref="
                                if (title/@type = 'object') then
                                    title/(*[local-name() = xxf:lang()], *[local-name() = '_'], *)[1]
                                else if (xxf:non-blank(title)) then
                                    xxf:r(title, '|fr-fr-resources|')
                                else
                                    ()"/>
                        <xf:help
                            ref="
                                if (description/@type = 'object') then
                                    description/(*[local-name() = xxf:lang()], *[local-name() = '_'], *)[1]
                                else if (xxf:non-blank(description)) then
                                    xxf:r(description, '|fr-fr-resources|')
                                else
                                    ()"/>
                    </fr:card-published-forms>
                </xsl:when>
                <xsl:when test="card-type = 'form-data'">
                    <fr:card-form-data
                        id="{$id-prefix}-form-data-card-{$pos}"
                        context="{$cards-var}[{$pos}]"
                        ref="{if ($is-demos) then '.' else '.[$is-allow-form-builder or not(app = ''orbeon'' and form = ''builder'')]'}"
                        active="{if ($is-demos) then '{$has-demo-cards and (not($has-workspace-cards) or instance(''fr-landing-ui-instance'')/@demos-active = ''true'')}' else '{($is-allow-form-builder or not(app = ''orbeon'' and form = ''builder'')) and $has-workspace-cards and (not($has-demo-cards) or instance(''fr-landing-ui-instance'')/@workspace-active = ''true'')}'}"
                        app="{{app}}"
                        form="{{form}}"
                        version="{{version}}"
                        title-field="{{string-join(if (title-field/@type = 'array') then title-field/_ else title-field, ' ')}}"
                        pill-field="{{pill-field}}"
                        thumbnail="{{thumbnail}}"
                        filter="{{instance('fr-landing-ui-instance')/@filter}}"
                        refresh-token="{{instance('fr-landing-ui-instance')/@{if ($is-demos) then 'demos-refresh-token' else 'workspace-refresh-token'}}}"
                    >
                        <xsl:if test="$is-demos">
                            <xsl:attribute name="hide-when-empty" select="'true'"/>
                        </xsl:if>
                        <xf:label
                            ref="
                                if (title/@type = 'object') then
                                    title/(*[local-name() = xxf:lang()], *[local-name() = '_'], *)[1]
                                else if (xxf:non-blank(title)) then
                                    xxf:r(title, '|fr-fr-resources|')
                                else
                                    ()"/>
                        <xf:help
                            ref="
                                if (description/@type = 'object') then
                                    description/(*[local-name() = xxf:lang()], *[local-name() = '_'], *)[1]
                                else if (xxf:non-blank(description)) then
                                    xxf:r(description, '|fr-fr-resources|')
                                else
                                    ()"/>
                    </fr:card-form-data>
                </xsl:when>
            </xsl:choose>
        </xsl:for-each>
    </xsl:template>

</xsl:stylesheet>
