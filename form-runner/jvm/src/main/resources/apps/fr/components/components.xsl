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
<xsl:stylesheet version="2.0"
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
        xmlns:p="http://www.orbeon.com/oxf/pipeline"
        xmlns:frf="java:org.orbeon.oxf.fr.FormRunner"
        xmlns:map="http://www.w3.org/2005/xpath-functions/map"
        xmlns:Wizard="java:org.orbeon.xbl.Wizard"
        xmlns:mediatypes="java:org.orbeon.oxf.util.Mediatypes">

    <xsl:import href="oxf:/oxf/xslt/utils/copy-modes.xsl"/>
    <xsl:import href="services-and-actions-xf.xsl"/>
    <xsl:import href="services-and-actions-fr.xsl"/>

    <!-- Import components -->
    <xsl:import href="view.xsl"/>
    <xsl:import href="controls.xsl"/>
    <xsl:import href="buttons.xsl"/>
    <xsl:import href="section-and-grid.xsl"/> <!-- pass properties -->
    <xsl:import href="legacy-repeat.xsl"/>    <!-- convert legacy fr:repeat to fr:grid -->

    <!-- Global variables -->
    <xsl:variable name="app"          select="doc('input:form-runner-config')/*/app"                        as="xs:string"/>
    <xsl:variable name="form"         select="doc('input:form-runner-config')/*/form"                       as="xs:string"/>
    <xsl:variable name="form-version" select="doc('input:form-runner-config')/*/form-version[p:non-blank()]" as="xs:string?"/>

    <xsl:variable name="major-mode" select="doc('input:form-runner-config')/*/major-mode" as="xs:string"/>

    <xsl:variable
        name="mode-namespace-uri-opt"
        select="doc('input:form-runner-config')/*/mode-namespace-uri-opt"
        as="xs:string?"/>

    <xsl:variable
        name="is-pdf-mode"
        select="exists(doc('input:form-runner-config')/*/is-pdf[. = 'true'])"
        as="xs:boolean"/>

    <xsl:variable
        name="is-test-mode"
        select="exists(doc('input:form-runner-config')/*/is-test[. = 'true'])"
        as="xs:boolean"/>

    <xsl:variable
        name="is-readonly-mode"
        as="xs:boolean"
        select="exists(doc('input:form-runner-config')/*/is-readonly-mode[. = 'true'])"/>

    <!-- Either the model with id fr-form-model, or the first model -->
    <xsl:variable name="fr-form-model"       select="/xh:html/xh:head/(xf:model[@id = 'fr-form-model'], xf:model[1])[1]"/>
    <xsl:variable name="fr-form-model-id"    select="generate-id($fr-form-model)"/>
    <xsl:variable name="fr-form-model-vars"  select="$fr-form-model/xf:var/@name/string()"/>

    <xsl:variable name="property-profile-opt" select="$fr-form-model/@xxf:property-profile[p:non-blank()]/p:trim()"/>

    <xsl:variable name="fr-form-metadata"    select="($fr-form-model/xf:instance[@id = 'fr-form-metadata']/*)[1]"/>
    <xsl:variable name="fr-form-resources"   select="($fr-form-model/xf:instance[@id = 'fr-form-resources']/*)[1]"/>
    <xsl:variable name="fr-form-attachments" select="($fr-form-model/xf:instance[@id = 'fr-form-attachments']/*)[1]"/>

    <xsl:variable name="is-detail"           select="$major-mode = 'detail'"                as="xs:boolean"/>
    <xsl:variable name="is-summary"          select="$major-mode = 'summary'"               as="xs:boolean"/>
    <xsl:variable name="is-landing"          select="$major-mode = 'landing'"               as="xs:boolean"/>
    <xsl:variable name="is-home"             select="$major-mode = 'home'"                  as="xs:boolean"/>
    <xsl:variable name="is-console"          select="$major-mode = 'console'"               as="xs:boolean"/>
    <xsl:variable name="is-analytics"        select="$major-mode = 'analytics'"             as="xs:boolean"/>
    <xsl:variable name="is-form-analytics"   select="$major-mode = 'form-analytics'"        as="xs:boolean"/>
    <xsl:variable name="is-import"           select="$major-mode = 'import'"                as="xs:boolean"/>
    <xsl:variable name="is-import-page"      select="exists(doc('input:form-runner-config')/*/is-import-page[. = 'true'])" as="xs:boolean"/>
    <xsl:variable name="is-validate"         select="$major-mode = 'validate'"              as="xs:boolean"/>

    <xsl:variable name="is-form-builder"       select="$app = 'orbeon' and $form = 'builder'"       as="xs:boolean"/>
    <xsl:variable name="is-form-configuration" select="$app = 'orbeon' and $form = 'configuration'" as="xs:boolean"/>
    <xsl:variable name="is-theme-preview"      select="$app = 'orbeon' and $form = 'theme-preview'" as="xs:boolean"/>

    <!-- Function restrictions apply only to user forms, excluding internal pages: Form Builder, Form Configuration and the preview of its theme editor, Landing, Summary, Forms/Admin, Console, Analytics, Import page -->
    <xsl:variable
        name="is-restricted-form"
        select="not($is-form-builder or $is-form-configuration or $is-theme-preview or $is-landing or $is-summary or $is-home or $is-console or $is-analytics or $is-form-analytics or $is-import-page)"
        as="xs:boolean"/>

    <xsl:variable name="input-data" select="/*" as="element(xh:html)"/>

    <xsl:variable
        name="use-pdf-template"
        select="exists(doc('input:form-runner-config')/*/use-pdf-template[. = 'true'])"
        as="xs:boolean"/>

    <xsl:variable
        name="has-pdf-automatic-binding"
        select="exists(doc('input:form-runner-config')/*/has-pdf-automatic-binding[. = 'true'])"
        as="xs:boolean"/>

    <xsl:variable
        name="is-static-readonly"
        select="exists(doc('input:form-runner-config')/*/is-static-readonly[. = 'true'])"
        as="xs:boolean"/>

    <!-- Actions -->
    <xsl:variable
        name="actions-async"
        as="xs:boolean"
        select="
            $fr-form-metadata/actions/async = 'true' or (
                not($fr-form-metadata/actions/async = 'false') and
                p:property(string-join(('oxf.fr.detail.actions.async', $app, $form), '.'), $property-profile-opt) = true()
            )"/>
    <xsl:variable
        name="actions-response-must-await-opt"
        as="xs:string?"
        select="
            (
                $fr-form-metadata/actions/response-must-await/xs:string(.)[p:non-blank()],
                p:property(string-join(('oxf.fr.detail.actions.response-must-await', $app, $form), '.'), $property-profile-opt)[p:non-blank()]
            )[1]"/>

    <!-- MIP filtering -->
    <xsl:variable
        name="disable-relevant"
        select="exists(doc('input:form-runner-config')/*/disable-relevant[.  = 'true'])"
        as="xs:boolean"/>

    <xsl:variable
        name="disable-default"
        select="exists(doc('input:form-runner-config')/*/disable-default[.  = 'true'])" as="xs:boolean"/>

    <xsl:variable
        name="disable-calculate"
        select="exists(doc('input:form-runner-config')/*/disable-calculate[.  = 'true'])"
        as="xs:boolean"/>

    <xsl:variable
        name="nonrelevant-policy"
        as="xs:string"
        select="
            if ($disable-relevant or $disable-calculate) then
                'keep'
            else
                (
                    $fr-form-metadata/nonrelevant[. = ('keep', 'empty')],
                    p:property(string-join(('oxf.fr.detail.nonrelevant', $app, $form), '.'), $property-profile-opt)[. = ('keep', 'empty')],
                    'keep'
                )[1]"/>

    <!-- Itemset validation -->
    <xsl:variable
        name="validate-selection-controls-choices"
        select="exists(doc('input:form-runner-config')/*/validate-selection-controls-choices[.  = 'true'])"
        as="xs:boolean"/>

    <!-- Properties -->
    <xsl:variable
        name="version"
        as="xs:string?"
        select="version:versionStringIfAllowedOrEmpty()"
        xmlns:version="java:org.orbeon.oxf.common.Version"/>

    <xsl:variable
        name="toc-position-opt"
        as="xs:string?"
        select="doc('input:form-runner-config')/*/toc-position[p:non-blank()]"/>

    <xsl:variable name="error-summary"        select="p:property(string-join(('oxf.fr.detail.error-summary', $app, $form), '.'), $property-profile-opt)"                      as="xs:string?"/>
    <xsl:variable name="default-logo-uri"     select="p:trim(p:property(string-join(('oxf.fr.default-logo.uri', $app, $form), '.'), $property-profile-opt))[p:non-blank()]"   as="xs:string?"/>
    <xsl:variable name="favicon-uri"          select="p:trim(p:property(string-join(('oxf.fr.favicon.uri', $app, $form), '.'), $property-profile-opt))[p:non-blank()]"        as="xs:string?"/>
    <xsl:variable
        name="favicon-type"
        select="
            let $clean-path := lower-case(tokenize($favicon-uri, '\?|#')[1])
            let $mediatype  := mediatypes:findMediatypeForPathJava($clean-path)
            return
                $mediatype[starts-with(., 'image/')]"
        as="xs:string?"/>
    <xsl:variable name="hide-logo"            select="p:property(string-join(('oxf.fr.detail.hide-logo', $app, $form), '.'), $property-profile-opt)"                          as="xs:boolean?"/>
    <xsl:variable name="hide-footer"          select="p:property(string-join(('oxf.fr.detail.hide-footer', $app, $form), '.'), $property-profile-opt)"                        as="xs:boolean?"/>
    <xsl:variable name="hide-buttons-bar"     select="p:property(string-join(('oxf.fr.detail.hide-buttons-bar', $app, $form), '.'), $property-profile-opt)"                   as="xs:boolean?"/>

    <xsl:variable
        name="inner-buttons"
        as="xs:string*"
        select="
            if (exists($fr-form-metadata/detail-buttons/bar[@name = 'inner'])) then
                p:split(string($fr-form-metadata/detail-buttons/bar[@name = 'inner'][1]))
            else
                p:split(p:property(string-join(('oxf.fr.detail.buttons.inner', $app, $form), '.'), $property-profile-opt))"/>

    <xsl:variable name="error-summary-top"    select="normalize-space($error-summary) = ('top', 'both')"                                               as="xs:boolean"/>
    <xsl:variable name="error-summary-bottom" select="normalize-space($error-summary) = ('', 'bottom', 'both')"                                        as="xs:boolean"/>

    <xsl:variable name="messages-appearance"       select="p:property(string-join(('oxf.fr.detail.messages.appearance', $app, $form), '.'), $property-profile-opt)" as="xs:string?"/>
    <xsl:variable name="messages-toast"            select="empty($messages-appearance) or normalize-space($messages-appearance) = 'toast'" as="xs:boolean"/>
    <xsl:variable name="messages-position"         select="(p:property(string-join(('oxf.fr.detail.messages.position', $app, $form), '.'), $property-profile-opt), 'top-right')[1]" as="xs:string"/>
    <xsl:variable name="messages-position-classes" select="
        let $pos := normalize-space($messages-position)
        return
            if ($pos = 'bottom-right') then 'bottom-0 justify-content-end'
            else if ($pos = 'bottom-left') then 'bottom-0 justify-content-start'
            else if ($pos = 'top-right') then 'top-0 justify-content-end'
            else if ($pos = 'top-left') then 'top-0 justify-content-start'
            else if ($pos = 'top-center') then 'top-0 justify-content-center'
            else if ($pos = 'bottom-center') then 'bottom-0 justify-content-center'
            else if ($pos != '') then $pos
            else 'bottom-0 end-0'
    " as="xs:string"/>
    <xsl:variable name="messages-delay-prop"       select="p:property(string-join(('oxf.fr.detail.messages.delay', $app, $form), '.'), $property-profile-opt)" as="xs:integer?"/>
    <xsl:variable name="messages-delay"            select="if (exists($messages-delay-prop)) then xs:integer($messages-delay-prop) else 10000" as="xs:integer"/>

    <xsl:function name="fr:get-uris-from-properties" as="xs:string*">
        <xsl:param name="name" as="xs:string"/>

        <xsl:sequence
            select="
                p:split(
                    normalize-space(
                        p:property(string-join(('oxf.fr', $name, $app, $form), '.'), $property-profile-opt)
                    )
                )"/>

        <xsl:if test="$is-detail or $is-summary">
            <xsl:sequence
                select="
                    p:split(
                        normalize-space(
                            p:property(string-join(('oxf.fr', if ($is-detail) then 'detail' else 'summary', $name, $app, $form), '.'), $property-profile-opt)
                        )
                    )"/>
        </xsl:if>
    </xsl:function>

    <xsl:variable
        name="css-uri"
        as="xs:string*"
        select="fr:get-uris-from-properties('css.uri'), fr:get-uris-from-properties('css.custom.uri')"/>
    <xsl:variable
        name="js-uri"
        as="xs:string*"
        select="fr:get-uris-from-properties('js.uri'), fr:get-uris-from-properties('js.custom.uri')"/>

    <xsl:variable
        name="allowed-functions"
        as="xs:string?"
        select="frf:allowedFunctionsProperty($app, $form, $property-profile-opt)"/>
    <xsl:variable
        name="allowed-internal-paths"
        as="xs:string"
        select="frf:allowedInternalPathsProperty($app, $form, $property-profile-opt)"/>
    <xsl:variable
        name="allowed-external-urls"
        as="xs:string"
        select="frf:allowedExternalUrlsProperty($app, $form, $property-profile-opt)"/>
    <xsl:variable
        name="allow-private-ips"
        as="xs:boolean"
        select="frf:allowPrivateIpsProperty($app, $form, $property-profile-opt)"/>

    <!-- Theme selection -->
    <xsl:variable
        name="theme"
        as="xs:string"
        select="
            (
                frf:optionFromMetadataOrPropertiesXPath(
                    (: metadataInstanceRootElemOrNull :) frf:metadataInstanceRootOpt($fr-form-model),
                    (: featureName                    :) 'theme',
                    (: propertyNameOrNull             :) 'oxf.fr.style.theme',
                    (: app                            :) $app,
                    (: form                           :) $form,
                    (: mode                           :) $major-mode,
                    (: propertyProfileOrNull          :) $property-profile-opt
                ),
                '2026'
            )[1]"/>
    <!-- The preview of the theme editor gets the CSS file and the values of the theme from the editor -->
    <xsl:variable
        name="theme-style"
        as="element()?"
        select="if ($is-theme-preview) then () else frf:themeStyle($theme, $property-profile-opt)"/>
    <xsl:variable
        name="theme-css-uri"
        as="xs:string?"
        select="$theme-style/@css-uri/string()"/>
    <xsl:variable
        name="style-variables-css"
        as="xs:string?"
        select="$theme-style/string()[. != '']"/>

    <xsl:variable
        name="assets-baseline-updates"
        as="xs:string"
        select="
            let $updates :=
                for $update in (
                    'fr',
                     'fb'[$is-form-builder and $is-detail]
                 )
                return p:property(concat('oxf.xforms.assets.baseline.updates.', $update), $property-profile-opt)
            return string-join($updates, ' ')
        "/>
    <xsl:variable
        name="label-appearance"
        as="xs:string"
        select="
            (
                p:property(string-join(('oxf.fr.detail.label.appearance', $app, $form), '.'), $property-profile-opt)[. = ('full', 'minimal')],
                'full'
            )[1]"/>

    <xsl:variable
        name="hint-appearance"
        as="xs:string"
        select="
            (
                (: Deprecated property for backward compatibility only :)
                'full'   [p:property(string-join(('oxf.fr.detail.hints.inline', $app, $form), '.'), $property-profile-opt) = true()],
                'tooltip'[p:property(string-join(('oxf.fr.detail.hints.inline', $app, $form), '.'), $property-profile-opt) = false()],
                (: New property :)
                p:property(string-join(('oxf.fr.detail.hint.appearance', $app, $form), '.'), $property-profile-opt)[. = ('full', 'minimal', 'tooltip')],
                (: Default :)
                'full'
            )[1]"/>

    <xsl:variable
        name="valid-attachment-max-size-per-file-or-empty"
        as="xs:string?"
        select="
            for $v in (
                (: Backward compatibility :)
                p:property(string-join(('oxf.fr.detail.attachment.max-size', $app, $form), '.'), $property-profile-opt)[
                    (: Allow -1 to mean 'unlimited' :)
                    . castable as xs:integer and xs:integer(.) ge -1
                ],
                p:property(string-join(('oxf.fr.detail.attachment.max-size-per-file', $app, $form), '.'), $property-profile-opt)[
                    (: Allow -1 to mean 'unlimited' :)
                    . castable as xs:integer and xs:integer(.) ge -1
                ]
            )[1]
            return string($v)"/>

    <xsl:variable
        name="valid-attachment-max-size-aggregate-per-control-or-empty"
        as="xs:string?"
        select="
            for $v in p:property(string-join(('oxf.fr.detail.attachment.max-size-aggregate-per-control', $app, $form), '.'), $property-profile-opt)[
                (: Allow -1 to mean 'unlimited' :)
                . castable as xs:integer and xs:integer(.) ge -1
            ][1]
            return string($v)"/>

    <xsl:variable
        name="valid-attachment-max-size-aggregate-per-form-or-empty"
        as="xs:string?"
        select="
            for $v in (
                (: Backward compatibility :)
                p:property(string-join(('oxf.fr.detail.attachment.max-size-aggregate', $app, $form), '.'), $property-profile-opt)[
                    (: Allow -1 to mean 'unlimited' :)
                    . castable as xs:integer and xs:integer(.) ge -1
                ],
                p:property(string-join(('oxf.fr.detail.attachment.max-size-aggregate-per-form', $app, $form), '.'), $property-profile-opt)[
                    (: Allow -1 to mean 'unlimited' :)
                    . castable as xs:integer and xs:integer(.) ge -1
                ]
            )[1]
            return string($v)"/>

    <xsl:variable
        name="valid-attachment-max-files-per-control-or-empty"
        as="xs:string?"
        select="
            for $v in p:property(string-join(('oxf.fr.detail.attachment.max-files-per-control', $app, $form), '.'), $property-profile-opt)[
                (: Allow -1 to mean 'unlimited' :)
                . castable as xs:integer and (xs:integer(.) ge 1 or xs:integer(.) = -1)
            ][1]
            return string($v)"/>

    <xsl:variable
        name="attachment-mediatypes"
        as="xs:string"
        select="p:property(string-join(('oxf.fr.detail.attachment.mediatypes', $app, $form), '.'), $property-profile-opt)"/>

    <xsl:variable
        name="view-appearance-opt"
        as="xs:string?"
        select="doc('input:form-runner-config')/*/view-appearance"/>

    <xsl:variable
        name="use-wizard-in-new-edit"
        as="xs:boolean"
        select="exists(doc('input:form-runner-config')/*/use-wizard-in-new-edit[. = 'true'])"/>

    <xsl:variable
        name="wizard-mode"
        as="xs:string"
        select="
            (
                $fr-form-metadata/wizard-mode[
                    . = ('free', 'lax', 'strict')
                ],
                p:property(string-join(('oxf.xforms.xbl.fr.wizard.validate', $app, $form), '.'), $property-profile-opt)[
                    . = (
                        'free', 'lax', 'strict',
                        'true' (: for backward compatibility :)
                    )
                ],
                'free'
            )[1]"/>

    <xsl:variable
        name="wizard-subsections-nav"
        as="xs:boolean"
        select="
            (
                xs:boolean(
                    $fr-form-metadata/wizard-subsections-nav[
                        . = ('true', 'false')
                    ]
                ),
                p:property(string-join(('oxf.xforms.xbl.fr.wizard.subsections-nav', $app, $form), '.'), $property-profile-opt),
                false()
            )[1]"/>

    <xsl:variable
        name="wizard-subsections-toc"
        as="xs:string"
        select="
            (
                $fr-form-metadata/wizard-subsections-toc[
                    . = ('active', 'all', 'none')
                ],
                p:property(string-join(('oxf.xforms.xbl.fr.wizard.subsections-toc', $app, $form), '.'), $property-profile-opt)[
                    . = ('active', 'all', 'none')
                ],
                'active'
            )[1]"/>

    <xsl:variable
        name="wizard-toc-position"
        as="xs:string"
        select="
            frf:resolveWizardTocPosition(
                $app,
                $form,
                string($fr-form-metadata/wizard-toc-position),
                string($fr-form-metadata/wizard-separate-toc),
                $property-profile-opt
            )"/>

    <xsl:variable
        name="wizard-separate-toc"
        as="xs:boolean"
        select="$wizard-toc-position = 'separate'"/>

    <xsl:variable
        name="wizard-section-status"
        as="xs:boolean"
        select="
            (
                xs:boolean(
                    $fr-form-metadata/wizard-section-status[
                        . = ('true', 'false')
                    ]
                ),
                p:property(string-join(('oxf.xforms.xbl.fr.wizard.section-status', $app, $form), '.'), $property-profile-opt),
                false()
            )[1]"/>

    <xsl:variable
        name="wizard-full-update"
        as="xs:boolean"
        select="
            (
                p:property(string-join(('oxf.xforms.xbl.fr.wizard.full-update', $app, $form), '.'), $property-profile-opt),
                true()
            )[1]"/>

    <xsl:variable
        name="captcha-location"
        as="xs:string"
        select="
            (
                p:property(string-join(('oxf.fr.detail.captcha.location', $app, $form), '.'), $property-profile-opt),
                true()
            )[1]"/>

    <xsl:variable
        name="captcha-visible"
        as="xs:string"
        select="
            (
                frf:replaceVarReferencesWithFunctionCallsFromPropertyAsString(
                    (: propertyName     :) string-join(('oxf.fr.detail.captcha.visible', $app, $form), '.'),
                    (: avt              :) true(),
                    (: libraryName      :) (), (: Ok to be empty since this the XPath is not used inside a section template :)
                    (: norewrite        :) (),
                    (: profileOpt       :) $property-profile-opt,
                    (: app              :) $app,
                    (: form             :) $form,
                    (: isRestrictedForm :) $is-restricted-form
                ),
                true()
            )[1]"/>

    <xsl:variable
        name="grid-markup"
        as="xs:string"
        select="
            (
                $fr-form-metadata/grid-markup[
                    . = ('html-table', 'css-grid')
                ],
                p:property(string-join(('oxf.xforms.xbl.fr.grid.markup', $app, $form), '.'), $property-profile-opt)[
                    . = ('html-table', 'css-grid')
                ],
                'html-table'
            )[1]"/>

    <xsl:variable
        name="grid-tab-order"
        as="xs:string"
        select="
        (
            $fr-form-metadata/grid-tab-order[
                . = ('rows', 'columns')
            ],
            p:property(string-join(('oxf.xforms.xbl.fr.grid.tab-order', $app, $form), '.'), $property-profile-opt)[
                . = ('rows', 'columns')
            ],
            'rows'
        )[1]"/>

    <xsl:variable
        name="validation-mode"
        as="xs:string"
        select="
            (
                p:property(string-join(('oxf.fr.detail.validation-mode', $app, $form), '.'), $property-profile-opt)[
                    . = ('incremental', 'explicit')
                ],
                'incremental'
            )[1]"/>

    <xsl:variable
        name="is-full-update"
        as="xs:boolean"
        select="p:property(string-join(('oxf.fr.detail.view.full-update', $app, $form), '.'), $property-profile-opt)"/>

    <xsl:variable
        name="custom-model"
        as="xs:anyURI?"
        select="p:property(string-join(('oxf.fr.detail.model.custom', $app, $form), '.'), $property-profile-opt)"/>

    <xsl:variable
        name="enable-initial-focus"
        as="xs:boolean"
        select="
            (
                xs:boolean(
                    $fr-form-metadata/initial-focus[
                        . = ('true', 'false')
                    ]
                ),
                p:property(string-join(('oxf.fr.detail.initial-focus', $app, $form), '.'), $property-profile-opt),
                true()
            )[1]"/>

    <!-- fr:section and fr:grid configuration -->
    <xsl:variable
        name="is-ajax-section-animate"
        select="not(p:property(string-join(('oxf.fr.detail.ajax.section.animate', $app, $form), '.'), $property-profile-opt) = false())"
        as="xs:boolean"/>

    <xsl:variable
        name="is-fr-section-animate"
        as="xs:boolean"
        select="not(p:property(string-join(('oxf.xforms.xbl.fr.section.animate', $app, $form), '.'), $property-profile-opt) = false())"/>

    <xsl:variable
        name="is-animate-sections"
        as="xs:boolean"
        select="$is-ajax-section-animate and $is-fr-section-animate"/>

    <xsl:variable
        name="is-ajax-section-collapse"
        as="xs:boolean"
        select="not(p:property(string-join(('oxf.fr.detail.ajax.section.collapse', $app, $form), '.'), $property-profile-opt) = false())"/>

    <xsl:variable
        name="is-fr-section-collapsible"
        as="xs:boolean"
        select="not(p:property(string-join(('oxf.xforms.xbl.fr.section.collapsible', $app, $form), '.'), $property-profile-opt) = false())"/>

    <xsl:variable
        name="is-section-collapsible"
        as="xs:boolean"
        select="$is-ajax-section-collapse and $is-fr-section-collapsible"/>

    <xsl:variable
        name="section-appearance"
        as="xs:string?"
        select="p:property(string-join(('oxf.xforms.xbl.fr.section.appearance', $app, $form), '.'), $property-profile-opt)[normalize-space()]"/>

    <xsl:variable
        name="grid-appearance"
        as="xs:string?"
        select="p:property(string-join(('oxf.xforms.xbl.fr.grid.appearance', $app, $form), '.'), $property-profile-opt)[normalize-space()]"/>

    <xsl:variable
        xmlns:version="java:org.orbeon.oxf.common.Version"
        name="calculated-value-appearance"
        as="xs:string"
        select="
            (
                (: Consider this a pseudo-XBL component called `fr:calculated-value` :)
                $fr-form-metadata/xbl/fr:calculated-value/@appearance[normalize-space()],
                p:property(string-join(('oxf.xforms.xbl.fr.calculated-value.appearance', $app, $form), '.'), $property-profile-opt)[normalize-space()],
                for $created-version in $fr-form-metadata/created-with-version[normalize-space()]/normalize-space()
                    return
                        if (version:compare($created-version, '2018.2') ge 0) then
                            'full'
                        else
                            'minimal',
                'minimal'
            )[1]"/>

    <!-- Map of XBL direct names to form-level `pdf-appearance` values if any -->
    <xsl:variable
        name="select1-pdf-appearances"
        select="
            if ($is-pdf-mode) then
                map:merge(
                    for $name in (
                        (: Use direct names :)
                        'dropdown-select1',
                        'dropdown-select1-search'
                    ) return
                        map:entry(
                            $name,
                            (
                                (: From form metadata :)
                                $fr-form-metadata/xbl/fr:*[local-name() = $name]/@fr:pdf-appearance[normalize-space()]/string(),
                                (: From properties :)
                                p:property(
                                    string-join(
                                        (
                                            'oxf.xforms.xbl.fr',
                                            $name,
                                            'pdf-appearance',
                                            $app,
                                            $form
                                        ),
                                        '.'
                                    ),
                                    $property-profile-opt
                                )[normalize-space()]
                            )[1]
                        )
                )
            else
                map:merge(())"/>

    <!-- TODO: should have `frf:` function for this -->
    <xsl:variable
        name="date-native-picker"
        as="xs:string?"
        select="
            (
                (: From form metadata :)
                $fr-form-metadata/xbl/fr:date/@native-picker/string(),
                (: From properties :)
                p:property(
                    string-join(
                        (
                            'oxf.xforms.xbl.fr.date.native-picker',
                            $app,
                            $form
                        ),
                        '.'
                    ),
                    $property-profile-opt
                )[normalize-space()]
            )[1]"/>

    <xsl:variable
        name="time-native-picker"
        as="xs:string?"
        select="
            (
                (: From form metadata :)
                $fr-form-metadata/xbl/fr:time/@native-picker/string(),
                (: From properties :)
                p:property(
                    string-join(
                        (
                            'oxf.xforms.xbl.fr.time.native-picker',
                            $app,
                            $form
                        ),
                        '.'
                    ),
                    $property-profile-opt
                )[normalize-space()]
            )[1]"/>

    <xsl:variable
        name="section-insert"
        as="xs:string?"
        select="p:property(string-join(('oxf.xforms.xbl.fr.section.insert', $app, $form), '.'), $property-profile-opt)[normalize-space()]"/>

    <xsl:variable
        name="grid-insert"
        as="xs:string?"
        select="p:property(string-join(('oxf.xforms.xbl.fr.grid.insert', $app, $form), '.'), $property-profile-opt)[normalize-space()]"/>

    <xsl:variable
        name="allow-revision-history"
        as="xs:boolean"
        select="
            $is-detail and
            p:property(string-join(('oxf.fr.navbar.revision-history.enable', $app, $form), '.'), $property-profile-opt)"/>

     <xsl:variable
        name="allow-navbar-workflow-stage"
        as="xs:boolean"
        select="
            $is-detail and
            p:property(string-join(('oxf.fr.navbar.workflow-stage.enable', $app, $form), '.'), $property-profile-opt)"/>

    <xsl:variable
        name="allow-navbar-attachment-quota"
        as="xs:boolean"
        select="
            $is-detail and
            p:property(string-join(('oxf.fr.navbar.attachment-quota.enable', $app, $form), '.'), $property-profile-opt)"/>

    <xsl:template match="/xh:html">
        <!-- Handle document language -->
        <xh:html lang="{{xxf:instance('fr-language-instance')}}"
                 xml:lang="{{xxf:instance('fr-language-instance')}}">
            <xsl:apply-templates select="@*"/>

            <!-- Title from the current page's xf:output under HTML title -->
            <xsl:choose>
                <xsl:when test="xh:head/xh:title/xf:output">
                    <xf:var
                        name="title-from-output"
                        model="fr-form-model"
                        value="string()">
                        <xsl:apply-templates select="(xh:head/xh:title/xf:output)[1]/(@bind | @model | @context | @ref | @value)"/>
                    </xf:var>
                </xsl:when>
                <xsl:otherwise>
                    <xf:var name="title-from-output"/>
                </xsl:otherwise>
            </xsl:choose>

            <!-- Form title based on metadata or HTML title -->
            <xf:var
                name="title"
                model="fr-form-model"
                value="
                    string(
                        (
                            fr:form-title(),
                            $title-from-output,
                            '{replace(xh:head/xh:title, '''', '''''')}',
                            xxf:r('untitled-form', '|fr-fr-resources|')
                        )[
                            normalize-space()
                        ][1]
                    )"/>

            <xsl:apply-templates select="node()"/>
        </xh:html>
    </xsl:template>

    <!-- Insert stylesheets -->
    <xsl:template match="xh:head[not(exists(parent::*/parent::xf:instance))]">
        <xsl:copy>
            <xsl:apply-templates select="@*"/>

            <!-- Set XHTML title -->
            <xh:title>
                <xsl:apply-templates select="xh:title/@*"/>

                <!-- Display localized errors count and form title -->
                <xf:output
                    model="fr-form-model"
                    value="xxf:format-message(
                               xxf:r('errors.form-title', '|fr-fr-resources|'),
                               (
                                   xxf:instance('fr-error-summary-instance')/visible-counts/(if (count((@error, @warning, @info)[. gt 0]) gt 1) then 3 else if (@error gt 0) then 0 else if (@warning gt 0) then 1 else if (@info gt 0) then 2 else 4),
                                   xxf:instance('fr-error-summary-instance')/visible-counts/xs:integer(@alert),
                                   $title
                               )
                           )"/>
            </xh:title>

            <!-- Viewport -->
            <xsl:if test="not(xh:meta[@name = 'viewport'])">
                <xh:meta name="viewport" content="width=device-width, initial-scale=1, user-scalable=yes"/>
            </xsl:if>

            <!-- Orbeon Forms version -->
            <xsl:if test="$version">
                <xh:meta name="generator" content="{$version}"/>
            </xsl:if>

            <!-- Favicon -->
            <xsl:choose>
                <xsl:when test="xh:link[@rel = 'icon']">
                    <!-- Keep existing favicon from form definition -->
                    <xsl:for-each select="xh:link[@rel = 'icon']">
                        <xsl:element name="xh:{local-name()}" namespace="{namespace-uri()}">
                            <xsl:apply-templates select="@*|node()"/>
                        </xsl:element>
                    </xsl:for-each>
                </xsl:when>
                <xsl:when test="exists($favicon-uri)">
                    <xh:link rel="icon" href="{$favicon-uri}">
                        <xsl:if test="exists($favicon-type)">
                            <xsl:attribute name="type" select="$favicon-type"/>
                        </xsl:if>
                    </xh:link>
                </xsl:when>
            </xsl:choose>

            <!-- Theme CSS (selected via `oxf.fr.style.theme.*.*` -> `oxf.fr.style.themes.<name>.css-uri`) -->
            <xsl:if test="exists($theme-css-uri)">
                <xh:link rel="stylesheet" href="{$theme-css-uri}" type="text/css" media="all"/>
            </xsl:if>

            <!-- Form Runner CSS (standard and custom) -->
            <xsl:for-each select="$css-uri">
                <xh:link rel="stylesheet" href="{.}" type="text/css" media="all"/>
            </xsl:for-each>

            <!-- Values which the theme gives to the variables of its CSS file via `oxf.fr.style.themes.<theme>.*` -->
            <xsl:if test="exists($style-variables-css)">
                <xh:style type="text/css"><xsl:value-of select="$style-variables-css"/></xh:style>
            </xsl:if>

            <!-- Handle existing stylesheets -->
            <xsl:for-each select="xh:link[not(@rel = 'icon')] | xh:style">
                <xsl:element name="xh:{local-name()}" namespace="{namespace-uri()}">
                    <xsl:apply-templates select="@*|node()"/>
                </xsl:element>
            </xsl:for-each>

            <!-- Process the rest -->
            <xsl:apply-templates select="node() except (xh:title | xh:link | xh:style)"/>

            <!-- Form Runner JavaScript (standard and custom) -->
            <xsl:for-each select="$js-uri">
                <xh:script type="text/javascript" src="{.}"/>
            </xsl:for-each>
        </xsl:copy>
    </xsl:template>

    <!-- Add Form Runner models and scripts before the main model -->
    <xsl:template match="/xh:html/xh:head/xf:model[generate-id() = $fr-form-model-id]">

        <xsl:variable
            name="copy-custom-model"
            select="$is-detail and normalize-space($custom-model)"
            as="xs:boolean"/>

        <!-- Model receiving input parameters -->
        <xf:model
            id="fr-parameters-model"
            xxf:readonly-appearance="{
                if ($is-static-readonly) then
                    'static'
                else
                    'dynamic'
            }"
            xxf:encrypt-item-values="{not($use-pdf-template)}"
            xxf:order="{{
                xxf:property(
                    string-join(
                        (
                            'oxf.fr.detail.lhha-order',
                            fr:app-name(),
                            fr:form-name()
                        ),
                        '.'
                    )
                )
            }}"
            xxf:host-language="{{
                for $mode in fr:mode()
                return
                    if ($mode = 'controls') then
                        'xml'
                    else
                        'xhtml'
            }}"
            xxf:no-updates="{{
                (:
                    This covers at least: 'pdf', 'test-pdf', 'tiff', 'controls', 'validate', 'import',
                    'schema', 'duplicate', 'attachments', 'publish', but also 'new' and 'edit' when used in background
                    mode, see https://github.com/orbeon/orbeon-forms/issues/3318, as well as exports.
                    The idea is that all services and exports are non-interactive.
                :)
                (fr:is-service-path() and not(fr:is-keep-form-session())) or
                fr:mode() = ('pdf', 'tiff') or (: 'tiff' shouldn't be needed due to mode normalization :)
                (: TODO: logic duplicated with `is-export` in `persistence-model.xml` :)
                matches(
                    xxf:get-request-path(),
                    '^/fr/(service/)?([^/]+)/([^/]+)/(excel-export|export)(/([^/]+))?$'
                )
            }}"
            xxf:external-events="{
                string-join(
                    (
                        @xxf:external-events,
                        (: Make sure to use `p:doc()` in order to allow caching :)
                        if ($copy-custom-model) then p:doc($custom-model)/*/@xxf:external-events else (),
                        'fr-rpc-request',
                        'fr-test-validate',
                        'fr-clear-message',
                        'fb-test-pdf-prepare-data'
                    ),
                    ' '
                )
            }"
            xxf:function-library="org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary"
            xxf:xbl-support="org.orbeon.oxf.fr.xbl.FormRunnerXblSupport"
            xxf:upload-support="org.orbeon.oxf.fr.FormRunnerUploadSupport"
            xxf:xforms11-switch="false"
            xxf:xpath-analysis="true"
            xxf:r-fallback-lang="{{fr:fr-lang()}}"
            xxf:label.appearance="{$label-appearance}"
            xxf:hint.appearance="{$hint-appearance}"
            xxf:assets.baseline.updates="{$assets-baseline-updates}"
            xxf:static-readonly-hint="{
                if ($is-test-mode and $is-pdf-mode) then
                    '{
                        let $use-pdf-template := fr:use-pdf-template()
                        return
                            if ($use-pdf-template) then
                                false()
                            else
                                (fr:is-service-path() or xxf:get-request-method() = ''POST'') and xxf:get-request-parameter(''fr-pdf-show-hints'') = ''true''
                    }'
                else
                    '{
                        let $mode := fr:mode(),
                            $use-pdf-template := $mode = ''pdf'' and fr:use-pdf-template(),
                            $p :=
                                xxf:property(
                                    string-join(
                                        (
                                            ''oxf.fr.detail.static-readonly-hint'',
                                            fr:app-name(),
                                            fr:form-name()
                                        ),
                                        ''.''
                                    )
                                ),
                            $param-opt := xxf:get-request-parameter(''fr-pdf-show-hints'')[(fr:is-service-path() or xxf:get-request-method() = ''POST'') and . = (''false'', ''true'')]
                        return
                            if ($use-pdf-template) then
                                false()
                            else if (exists($param-opt)) then
                                $param-opt
                            else if ($p instance of xs:boolean) then
                                $p
                            else
                                xxf:evaluate-avt(string($p))
                    }'
            }"
            xxf:static-readonly-alert="{
                if ($is-test-mode and $is-pdf-mode) then
                    '{
                        let $use-pdf-template := fr:use-pdf-template()
                        return
                            if ($use-pdf-template) then
                                false()
                            else
                                (fr:is-service-path() or xxf:get-request-method() = ''POST'') and xxf:get-request-parameter(''fr-pdf-show-alerts'') = ''true''
                    }'
                else
                    '{
                        let $mode := fr:mode(),
                            $use-pdf-template := $mode = ''pdf'' and fr:use-pdf-template(),
                            $p :=
                                xxf:property(
                                    string-join(
                                        (
                                            ''oxf.fr.detail.static-readonly-alert'',
                                            fr:app-name(),
                                            fr:form-name()
                                        ),
                                        ''.''
                                    )
                                ),
                            $param-opt := xxf:get-request-parameter(''fr-pdf-show-alerts'')[(fr:is-service-path() or xxf:get-request-method() = ''POST'') and . = (''false'', ''true'')]
                        return
                            if ($use-pdf-template) then
                                false()
                            else if (exists($param-opt)) then
                                $param-opt
                            else if ($p instance of xs:boolean) then
                                $p
                            else
                                xxf:evaluate-avt(string($p))
                    }'
            }"
            xxf:single-use-static-state="{$is-test-mode}"
            xxf:allow-error-recovery-on-init="{$is-test-mode}"
        >

            <xsl:if test="$is-restricted-form and exists($allowed-functions)">
                <xsl:attribute name="xxf:allowed-functions" select="$allowed-functions"/>
            </xsl:if>

            <xsl:attribute
                name="xxf:allowed-internal-paths"
                select="if ($is-restricted-form) then $allowed-internal-paths else '*'"/>
            <xsl:attribute
                name="xxf:allowed-external-urls"
                select="if ($is-restricted-form) then $allowed-external-urls else '*'"/>
            <xsl:attribute
                name="xxf:allow-private-ips"
                select="if ($is-restricted-form) then $allow-private-ips else true()"/>

            <!-- Override if specified -->
            <xsl:copy-of select="@xxf:xpath-analysis"/>
            <xsl:copy-of select="@xxf:no-updates"/><!-- for unit tests -->
            <xsl:copy-of select="@xxf:encrypt-item-values"/>
            <xsl:copy-of select="@xxf:label.appearance"/>
            <xsl:copy-of select="@xxf:hint.appearance"/>

            <xsl:choose>
                <xsl:when test="exists(@xxf:upload.max-size)">
                    <!-- Use if explicitly specified (backward compatibility) -->
                    <xsl:attribute name="xxf:upload.max-size-per-file" select="@xxf:upload.max-size"/>
                </xsl:when>
                <xsl:when test="exists(@xxf:upload.max-size-per-file)">
                    <!-- Use if explicitly specified -->
                    <xsl:copy-of select="@xxf:upload.max-size-per-file"/>
                </xsl:when>
                <xsl:when test="exists($valid-attachment-max-size-per-file-or-empty)">
                    <!-- Else use Form Runner property if specified and valid -->
                    <xsl:attribute name="xxf:upload.max-size-per-file" select="$valid-attachment-max-size-per-file-or-empty"/>
                </xsl:when>
            </xsl:choose>

            <xsl:choose>
                <xsl:when test="exists(@xxf:upload.max-size-aggregate-per-control)">
                    <!-- Use if explicitly specified -->
                    <xsl:copy-of select="@xxf:upload.max-size-aggregate-per-control"/>
                </xsl:when>
                <xsl:when test="exists($valid-attachment-max-size-aggregate-per-control-or-empty)">
                    <!-- Else use Form Runner property if specified and valid -->
                    <xsl:attribute name="xxf:upload.max-size-aggregate-per-control" select="$valid-attachment-max-size-aggregate-per-control-or-empty"/>
                </xsl:when>
            </xsl:choose>

            <xsl:choose>
                <xsl:when test="exists(@xxf:upload.max-size-aggregate)">
                    <!-- Use if explicitly specified (backward compatibility) -->
                    <xsl:attribute name="xxf:upload.max-size-aggregate-per-form" select="@xxf:upload.max-size-aggregate"/>
                </xsl:when>
                <xsl:when test="exists(@xxf:upload.max-size-aggregate-per-form)">
                    <!-- Use if explicitly specified -->
                    <xsl:copy-of select="@xxf:upload.max-size-aggregate-per-form"/>
                </xsl:when>
                <xsl:when test="exists($valid-attachment-max-size-aggregate-per-form-or-empty)">
                    <!-- Else use Form Runner property if specified and valid -->
                    <xsl:attribute name="xxf:upload.max-size-aggregate-per-form" select="$valid-attachment-max-size-aggregate-per-form-or-empty"/>
                </xsl:when>
            </xsl:choose>

            <xsl:choose>
                <xsl:when test="exists(@xxf:upload.max-files-per-control)">
                    <!-- Use if explicitly specified -->
                    <xsl:copy-of select="@xxf:upload.max-files-per-control"/>
                </xsl:when>
                <xsl:when test="exists($valid-attachment-max-files-per-control-or-empty)">
                    <!-- Else use Form Runner property if specified and valid -->
                    <xsl:attribute name="xxf:upload.max-files-per-control" select="$valid-attachment-max-files-per-control-or-empty"/>
                </xsl:when>
            </xsl:choose>

            <xsl:choose>
                <xsl:when test="exists(@xxf:upload.mediatypes)">
                    <!-- Use if explicitly specified -->
                    <xsl:copy-of select="@xxf:upload.mediatypes"/>
                </xsl:when>
                <xsl:otherwise>
                    <!-- Else use Form Runner property (blank is the same as `*/*`) -->
                    <xsl:attribute name="xxf:upload.mediatypes" select="$attachment-mediatypes"/>
                </xsl:otherwise>
            </xsl:choose>

            <!-- Compile-time Form Runner diagnostic metadata for `/fr/console` (`XFormsStaticStateImpl`) -->
            <xsl:attribute name="fr:major-mode" select="$major-mode"/>
            <xsl:if test="not($is-landing or $is-home or $is-console or $is-analytics or $is-form-analytics or ($is-summary and not($is-form-builder))) and $app != '*'">
                <xsl:attribute name="fr:app"  select="$app"/>
                <xsl:attribute name="fr:form" select="$form"/>
                <xsl:if test="not($is-form-builder) and exists($form-version)">
                    <xsl:attribute name="fr:form-version" select="$form-version"/>
                </xsl:if>
            </xsl:if>
            <xsl:variable
                name="fr-config-traits"
                as="xs:string*"
                select="(
                    if ($is-pdf-mode and $use-pdf-template)                 then 'pdf-template'
                    else if ($is-pdf-mode and $has-pdf-automatic-binding)   then 'pdf'
                    else if ($is-readonly-mode and $is-static-readonly)     then 'readonly'
                    else if ($is-readonly-mode)                             then 'dynamic-readonly'
                    else (),
                    if ($is-test-mode)                                      then 'test'             else (),
                    if ($is-import and not($is-import-page))                then 'service'          else (),
                    for $va in $view-appearance-opt[p:non-blank()]
                    return
                        if (starts-with($va, 'fr:')) then substring-after($va, 'fr:') else $va,
                    for $toc in $toc-position-opt[p:non-blank()]
                    return concat('toc:', $toc),
                    if ($disable-calculate)                                 then 'no-calculate'     else (),
                    if ($disable-relevant)                                  then 'no-relevant'      else (),
                    if ($disable-default)                                   then 'no-default'       else (),
                    if ($validate-selection-controls-choices)               then 'validate-choices' else ()
                )"/>
            <xsl:if test="exists($fr-config-traits)">
                <xsl:attribute name="fr:config-traits" select="string-join($fr-config-traits, ' ')"/>
            </xsl:if>

            <!-- Parameters passed to this page -->
            <!-- NOTE: the `<document>` and `mode` elements may be modified, so we don't set this as read-only -->
            <xf:instance id="fr-parameters-instance" src="input:instance"/>
            <!-- Internally, at the XForms level, normalize modes so as to avoid checking everywhere for a new mode -->
            <xf:bind
                ref="instance('fr-parameters-instance')/mode"
                xxf:default="
                    if (. = ('tiff', 'test-pdf')) then
                        'pdf'
                    else if (. = ('export', 'excel-export') and xxf:is-blank(../document)) then
                        'new'
                    else if (. = ('export', 'excel-export') and xxf:non-blank(../document)) then
                        'edit'
                    else
                        ."/>

        </xf:model>

        <!-- This model handles global actions on form sections -->
        <xf:model id="fr-sections-model">

            <xsl:variable name="section-ids" select="$input-data//fr:section/@id" as="xs:string*"/>
            <xsl:variable name="section-ids-sequence" select="concat('(', string-join(for $s in $section-ids return concat('''', $s, ''''), ','), ')')" as="xs:string*"/>

            <!-- Collapse or expand all sections -->
            <xf:dispatch ev:event="fr-collapse-all" iterate="{$section-ids-sequence}" name="fr-collapse" targetid="{{.}}"/>
            <xf:dispatch ev:event="fr-expand-all"   iterate="{$section-ids-sequence}" name="fr-expand"   targetid="{{.}}"/>
        </xf:model>
        <!-- This model handles document persistence -->
        <xi:include href="oxf:/apps/fr/includes/persistence/persistence-model.xml" xxi:omit-xml-base="true"/>
        <!-- This model handles i18n resources -->
        <!-- Placed:
               - After  fr-persistence-model,    as it needs the list of available form languages
               - Before fr-form-model,           as that model needs the language set.
               - Before fr-error-summary-model,  as on language change resources need to update
                                                 before the error summary, which uses the resources,
                                                 see https://github.com/orbeon/orbeon-forms/issues/2505-->
        <xi:include href="oxf:/apps/fr/i18n/resources-model.xml" xxi:omit-xml-base="true"/>
        <!-- This model handles global error summary information -->
        <xf:model id="fr-error-summary-model">
            <xf:instance id="fr-error-summary-instance" xxf:expose-xpath-types="true">
                <error-summary>
                    <!-- For form builder we disable the error summary and say that the form is always valid -->
                    <valid><xsl:value-of select="$is-form-builder"/></valid>
                    <counts         alert="0" error="0" warning="0" info="0"/>
                    <visible-counts alert="0" error="0" warning="0" info="0"/>
                </error-summary>
            </xf:instance>

            <xf:bind ref="valid" type="xs:boolean"/>
            <xf:bind ref="counts/@* | visible-counts/@*" type="xs:integer"/>

            <!-- Mark all controls as unvisited -->
            <xf:action ev:event="fr-unvisit-all">
                <xf:dispatch name="fr-unvisit-all" targetid="error-summary-control-bottom"/>
            </xf:action>

            <!-- Mark all controls as visited -->
            <xf:action ev:event="fr-visit-all fr-show-relevant-errors">

                <!-- When the wizard is in use, we don't want to visit *all* controls. -->
                <!-- See https://github.com/orbeon/orbeon-forms/issues/3178 -->
                <xxf:setvisited
                    control="fr-captcha"
                    visited="true"
                    recurse="true"/>

                <xf:dispatch
                    name="fr-show-relevant-errors"
                    targetid="fr-view-component"/>
            </xf:action>

            <!-- The error summary must be notified when the language changes so that alerts/errors can be updated -->
            <xf:action observer="fr-language-selector" event="xforms-value-changed">
                <!-- Dispatch to the appropriate error summaries -->
                <!-- Don't dispatch to top error-summary if not present; but always dispatch to bottom error summary as it is always included -->
                <xsl:if test="$error-summary-top">
                    <xf:dispatch name="fr-update-lang" targetid="error-summary-control-top"/>
                </xsl:if>
                <xf:dispatch name="fr-update-lang" targetid="error-summary-control-bottom"/>
            </xf:action>

            <xf:action observer="fr-view-component" event="fr-toc-shown" if="event('separate-toc')">
                <xsl:if test="$error-summary-top">
                    <xf:dispatch name="fr-hide" targetid="error-summary-control-top"/>
                </xsl:if>
                <xf:dispatch name="fr-hide" targetid="error-summary-control-bottom"/>
            </xf:action>

            <xf:action observer="fr-view-component" event="fr-section-shown">
                <xsl:if test="$error-summary-top">
                    <xf:dispatch name="fr-show" targetid="error-summary-control-top">
                        <xf:property name="section-name" value="event('section-name')[event('separate-toc')]"/>
                    </xf:dispatch>
                </xsl:if>
                <xf:dispatch name="fr-show" targetid="error-summary-control-bottom">
                    <xf:property name="section-name" value="event('section-name')[event('separate-toc')]"/>
                </xf:dispatch>
            </xf:action>

        </xf:model>

        <!-- Common actions implementation -->
        <xsl:if test="$fr-form-model-id = $models-with-actions-model-ids">
            <xf:model id="fr-actions-model">
                <xsl:call-template name="action-common-impl">
                    <xsl:with-param name="model" select="."/>
                </xsl:call-template>
            </xf:model>
        </xsl:if>

        <!-- Copy and annotate existing main model -->
        <xsl:copy>
            <xsl:apply-templates select="@*"/>

            <!-- If the first model doesn't have an id, add fr-form-model -->
            <xsl:if test="not(@id)">
                <xsl:attribute name="id" select="'fr-form-model'"/>
            </xsl:if>

            <!-- Scope variables for resources -->
            <xf:var
                name="fr-resources"
                value="xxf:get-variable('fr-resources-model', 'fr-fr-resources')"
                as="element(resource)?"/>
            <xf:var
                name="form-resources"
                value="xxf:get-variable('fr-resources-model', 'fr-form-resources')"
                as="element(resource)?"/>

            <!-- Focus on the first control supporting input on load. Place this before custom model content. Form
                 Builder for example can open a dialog upon load. Another possible fix would be to fix setfocus to
                 understand that if a modal dialog is currently visible, setting focus to a control outside that dialog
                 should not have any effect. See https://github.com/orbeon/orbeon-forms/issues/2010  -->
            <xsl:if test="$enable-initial-focus and $wizard-toc-position != 'separate'">
                <xf:setfocus
                    xmlns:frf="java:org.orbeon.oxf.fr.FormRunner"
                    event="xforms-ready"
                    control="fr-view-component"
                    includes="{{frf:xpathFormRunnerStringProperty('oxf.fr.detail.focus.includes')}}"
                    excludes="{{frf:xpathFormRunnerStringProperty('oxf.fr.detail.focus.excludes')}}"/>
            </xsl:if>

            <!-- Custom model content -->
            <xsl:apply-templates select="node()"/>

            <!-- Variable exposing all the user roles -->

            <xf:var name="fr-roles" value="fr:user-roles()"/>

            <!-- Variable exposing the form app/form/mode -->
            <!-- NOTE: This is no longer the preferred way now that we have `fr:` functions. -->
            <xf:var name="fr-app"  value="fr:app-name()"/>
            <xf:var name="fr-form" value="fr:form-name()"/>
            <xf:var name="fr-mode" value="fr:mode()"/>

            <!-- Bind to set the form instance read-only when necessary -->
            <xf:bind ref="instance('fr-form-instance')" readonly="fr:is-readonly-mode()"/>

            <!-- Custom XForms model content to include -->
            <xsl:if test="$copy-custom-model">
                <!-- Make sure to use `p:doc()` in order to allow caching -->
                <xsl:copy-of select="p:doc($custom-model)/*/node()"/>
            </xsl:if>

            <!-- "Universal" submission. We scope this in fr-form-model so that variables are accessible with
                 xxf:evaluate-avt(). See https://github.com/orbeon/orbeon-forms/issues/1300 -->
            <xsl:copy-of select="doc('universal-submission.xml')/*/node()"/>

            <!-- Common actions implementation -->
            <xsl:if test="$fr-form-model-id = $models-with-itemset-actions-models-ids">
                <xsl:copy-of select="fr:itemset-action-common-impl('fr-form-model')"/>
            </xsl:if>
            <xsl:copy-of select="fr:common-dataset-actions-impl(.)"/>
            <xsl:copy-of select="fr:common-service-actions-impl(.)"/>

            <!-- Show relevant errors if requested and allowed
                 https://github.com/orbeon/orbeon-forms/issues/5722 -->
            <xf:action
                type="xpath"
                event="xforms-ready"
                if="(fr:is-service-path() or xxf:get-request-method() = 'POST') and
                    fr:mode() = ('new', 'edit')                                 and
                    xxf:get-request-parameter('fr-show-relevant-errors') = 'true'">
                fr:run-process('oxf.fr.detail.process', 'show-relevant-errors')
            </xf:action>

            <!-- RPC entry point -->
            <xf:action
                event="fr-rpc-request"
                observer="#document"
                type="xpath">
                frf:processRequest(event('id'), event('path'), event('args'))
            </xf:action>

            <xf:action
                event="fr-rpc-response"
                observer="#document"
                type="javascript">
                <xf:param
                    name="id"
                    value="event('id')"/>
                <xf:param
                    name="response"
                    value="event('response')"/>
                <xf:body>
                    ORBEON.fr.private.API.processRpcResponse(id, response);
                </xf:body>
            </xf:action>

            <!-- Built-in validation trigger for `test` mode -->
            <xf:action
                event="fr-test-validate"
                if="fr:mode() = 'test'"
                type="xpath">
                fr:run-process(
                    'oxf.fr.detail.process',
                    'show-relevant-errors
                     then validate("error")
                     recover (
                         show-relevant-errors
                         then expand-invalid
                         then xf:show(dialog = "fr-validation-dialog")
                         then suspend
                         then xf:dispatch(name = "fr-focus-first-error", targetid = "error-summary-control-bottom")
                         then terminate-with-failure
                     )
                     then (
                         validate("warning")
                         then validate("info")
                         recover (
                             xf:show(dialog = "fr-validation-dialog")
                             then suspend
                         )
                     )'
                )
            </xf:action>

            <!-- Helper for Form Builder test only -->
            <xf:action
                event="fb-test-pdf-prepare-data"
                if="fr:mode() = 'test'"
                type="javascript">
                <xf:param
                    name="data"
                    value="if (event('use-form-data') = 'true') then frf:encodeFormDataToSubmit(instance('fr-form-instance')) else ''"/>
                <xf:param
                    name="lang"
                    value="fr:lang()"/>
                <xf:body>
                    window.parent.ORBEON.xforms.Document.dispatchEvent(
                        {
                            targetId:   'fr-form-model',
                            form: window.parent.document.querySelector('form'),
                            eventName:  'fb-test-pdf-with-data',
                            properties: { 'fr-form-data': data, 'language': lang }
                        }
                    );
                </xf:body>
            </xf:action>

        </xsl:copy><!-- main model -->

    </xsl:template>

    <xsl:template match="/xh:html/xh:head/xf:model[generate-id() = $fr-form-model-id]/xf:instance[1]">
        <xsl:copy>
            <xsl:apply-templates select="@*"/>

            <!-- If there is no instance with fr-form-instance consider the first one is it -->
            <xsl:if test="not(exists(../xf:instance[@id = 'fr-form-instance']))">
                <xsl:attribute name="id" select="'fr-form-instance'"/>
            </xsl:if>

            <xsl:if test="$is-restricted-form and exists(@src | @resource)">
                <xsl:attribute name="xxf:internal-services" select="'restricted'"/>
            </xsl:if>

            <xsl:apply-templates select="node()"/>

        </xsl:copy>
    </xsl:template>

    <xsl:function name="fr:is-valid-section-template-binding" as="xs:boolean">
        <xsl:param name="binding" as="element(xbl:binding)"/>
        <xsl:variable name="elem-att" select="normalize-space($binding/@element)"/>
        <xsl:sequence select="
            p:split($binding/@class) = 'fr-section-component' and
            matches($elem-att, '^[A-Za-z_][A-Za-z0-9_.\-]*\|[A-Za-z_][A-Za-z0-9_.\-]*$') and
            exists(frf:findAppFromSectionTemplateUri(namespace-uri-for-prefix(substring-before($elem-att, '|'), $binding))) and
            count($binding/xbl:implementation) = 1 and
            count($binding/xbl:template) = 1"/>
    </xsl:function>

    <xsl:function name="fr:is-legacy-section-template-dispatch-handler" as="xs:boolean">
        <xsl:param name="handler" as="element(xbl:handler)"/>
        <xsl:sequence select="
            (
                empty($handler/@if) or
                matches(
                    normalize-space($handler/@if),
                    '^frf:controlMatchesNameAndLibrary\(event\(''xxf:absolute-targetid''\),\s*\((''[^'']*''(\s*,\s*''[^'']*'')*)?\),\s*''[^'']*''\)$'
                )
            ) and
            empty($handler/(@while | @iterate | @ref | @bind | @context | @type)) and
            exists($handler/*) and
            (
                every $d in $handler/* satisfies (
                    $d/self::xf:dispatch and
                    starts-with($d/@name, 'fr-call-user-') and
                    ends-with($d/@name, '-action') and
                    empty($d/(@if | @while | @iterate | @ref | @bind | @context | @targetref | @delay)) and
                    (
                        every $p in $d/* satisfies (
                            $p/self::xf:property and
                            empty($p/*) and
                            empty($p/(@if | @while | @iterate | @ref | @bind | @context)) and (
                                ($p/@name = 'action-source' and normalize-space($p/@value) = 'event(''xxf:absolute-targetid'')') or
                                ($p/@name = 'fr-action-id'  and normalize-space($p/@value) = 'concat(''fr-action-'', secure:randomHexId())')
                            )
                        )
                    )
                )
            )"/>
    </xsl:function>

    <!--
        1. Remove built-in `fr|*` XBL components which older versions of Orbeon Forms might inline by mistake (pre-4.0, #2395).
        2. On restricted forms (#5746), strip user-defined inline XBL components and any disallowed XBL children/attributes
           so inline XBL in `<xh:head>` cannot be used to bypass XPath function allow-lists.
    -->
    <xsl:template
        xmlns:xxbl="http://orbeon.org/oxf/xml/xbl"
        match="
            /xh:html/xh:head/xbl:xbl/xbl:binding[starts-with(@element, 'fr|')] |
            /xh:html/xh:head/xbl:xbl[empty(xbl:binding[fr:is-valid-section-template-binding(.)])][$is-restricted-form] |
            /xh:html/xh:head/xbl:xbl/*[not(self::xbl:binding[fr:is-valid-section-template-binding(.)])][$is-restricted-form] |
            /xh:html/xh:head/xbl:xbl/xbl:binding/*[not(self::xbl:handlers | self::xbl:implementation | self::xbl:template)][$is-restricted-form] |
            /xh:html/xh:head/xbl:xbl/xbl:binding/xbl:handlers/*[not(self::xbl:handler | self::fr:listener[@version = '2018.2'])][$is-restricted-form] |
            /xh:html/xh:head/xbl:xbl/xbl:binding/@xxbl:*[$is-restricted-form] |
            /xh:html/xh:head/xbl:xbl/xbl:binding/xbl:template/@xxbl:*[$is-restricted-form]"/>

    <!-- Enforce function restrictions on any non-legacy-dispatch `<xbl:handler>` inside a section template binding -->
    <xsl:template
        match="/xh:html/xh:head/xbl:xbl/xbl:binding[fr:is-valid-section-template-binding(.)]/xbl:handlers/xbl:handler[$is-restricted-form and not(fr:is-legacy-section-template-dispatch-handler(.))]">
        <xsl:copy>
            <xsl:apply-templates select="@*"/>
            <xsl:attribute name="xxf:functions" select="'restricted'"/>
            <xsl:apply-templates select="node()"/>
        </xsl:copy>
    </xsl:template>

    <!-- Handle transformations of section template controls -->
    <xsl:template match="/xh:html/xh:head/xbl:xbl/xbl:binding[p:has-class('fr-section-component')]/xbl:template">
        <xsl:copy>
            <xsl:apply-templates select="@*"/>
            <xsl:variable
                 name="xbl-model"
                 select="../xbl:implementation/xf:model"/>
            <xsl:variable
                name="itemset-action-control-names"
                select="
                    if (not($is-form-builder)) then
                        fr:choices-validation-selection-controls(., $xbl-model, false())/frf:controlNameFromId(@id)
                    else
                        ()"/>
            <xsl:variable
                name="choice-validation-selection-control-names"
                select="
                    if ($validate-selection-controls-choices) then
                        distinct-values(
                            (
                                fr:choices-validation-selection-controls(., $xbl-model, true())/frf:controlNameFromId(@id),
                                $itemset-action-control-names,
                                fr:find-boolean-selection-controls(., $xbl-model)/frf:controlNameFromId(@id)
                            )
                        )
                    else
                        ()"/>
            <xsl:apply-templates select="node()" mode="within-controls">
                <xsl:with-param
                    name="library-name"
                    select="frf:findAppFromSectionTemplateUri(namespace-uri-for-prefix('component', ..))"
                    tunnel="yes"/>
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
                    select="$xbl-model/xf:bind[@id = 'fr-form-binds']"
                    tunnel="yes"/>
            </xsl:apply-templates>
        </xsl:copy>
    </xsl:template>

    <!-- Scope `$library-name` for `xbl:handlers` -->
    <xsl:template
            match="
            /xh:html/xh:head/xbl:xbl/xbl:binding[p:has-class('fr-section-component')]/xbl:handlers |
            /xh:html/xh:head/xbl:xbl/xbl:binding[p:has-class('fr-section-component')]/xbl:implementation">
        <xsl:copy>
            <xsl:apply-templates select="@*"/>
            <xsl:apply-templates select="node()">
                <xsl:with-param
                    name="library-name"
                    select="frf:findAppFromSectionTemplateUri(namespace-uri-for-prefix('component', ..))"
                    tunnel="yes"/>
            </xsl:apply-templates>
        </xsl:copy>
    </xsl:template>

    <!-- MIP filtering -->

    <xsl:template
        match="xf:bind/@relevant[$disable-relevant and not(. = ('false()', 'true()'))]"
        mode="filter-mips"/>

    <xsl:template
        match="xf:bind/@xxf:default[$disable-default]"
        mode="filter-mips"/>

    <xsl:template
        match="xf:bind/@calculate[$disable-calculate]"
        mode="filter-mips"/>

    <xsl:template
        match="xf:bind/@xxf:nonrelevant[$disable-relevant or $disable-calculate]"
        mode="#all"/>

    <!-- Strip any author-provided xxf:functions, xxf:allowed-functions, xxf:internal-services, xxf:allowed-internal-paths, xxf:allowed-external-urls, or xxf:allow-private-ips attribute -->
    <xsl:template
        match="
            @xxf:functions[$is-restricted-form]              |
            @xxf:allowed-functions[$is-restricted-form]      |
            @xxf:internal-services[$is-restricted-form]      |
            @xxf:allowed-internal-paths[$is-restricted-form] |
            @xxf:allowed-external-urls[$is-restricted-form]  |
            @xxf:allow-private-ips[$is-restricted-form]"
        mode="#all"/>

    <!-- User actions in candidate models -->
    <xsl:template
        match="
            /xh:html/xh:head//xf:model[generate-id() = $candidate-action-models-ids]/xf:action[
                not((@event, @ev:event)[1] = ('xforms-model-construct-done', 'fr-call-itemset-action', 'xforms-submit-error', 'xxforms-action-error')) and
                not(p:has-class('fr-design-time-preserve'))
            ]"
        priority="-10">
        <xsl:copy>
            <xsl:apply-templates select="@*"/>
            <xsl:if test="$is-restricted-form">
                <xsl:attribute name="xxf:functions" select="'restricted'"/>
            </xsl:if>
            <xsl:apply-templates select="node()"/>
        </xsl:copy>
    </xsl:template>

    <!-- User submissions in any author model (excluding batch import/validation models and service submissions handled in services-and-actions-xf.xsl) -->
    <xsl:template
        match="
            /xh:html/xh:head//xf:model[
                not(($is-import or $is-validate) and @id = ('fr-batch-import-model', 'fr-batch-validation-model'))
            ]/xf:submission[
                not(generate-id() = $service-submissions-ids)
            ]"
        priority="-10">
        <xsl:copy>
            <xsl:apply-templates select="@*"/>
            <xsl:if test="$is-restricted-form">
                <xsl:if test="generate-id(parent::xf:model) = $candidate-action-models-ids and not(starts-with(@id, 'fr-'))">
                    <xsl:attribute name="xxf:functions" select="'restricted'"/>
                </xsl:if>
                <xsl:attribute name="xxf:internal-services" select="'restricted'"/>
            </xsl:if>
            <xsl:apply-templates select="node()"/>
        </xsl:copy>
    </xsl:template>

    <!-- User external instances in any author model (excluding batch import/validation models) -->
    <xsl:template
        match="
            /xh:html/xh:head//xf:model[
                not(($is-import or $is-validate) and @id = ('fr-batch-import-model', 'fr-batch-validation-model'))
            ]/xf:instance[
                exists(@src | @resource)
            ]"
        priority="-10">
        <xsl:copy>
            <xsl:apply-templates select="@*"/>
            <xsl:if test="$is-restricted-form">
                <xsl:attribute name="xxf:internal-services" select="'restricted'"/>
            </xsl:if>
            <xsl:apply-templates select="node()"/>
        </xsl:copy>
    </xsl:template>

    <xsl:template
        match="
            /xh:html/xh:head//
                xf:model[
                    generate-id() = $candidate-action-models-ids
                ]/xf:bind[@id = 'fr-form-binds' or position() = 1]">

        <xsl:variable name="model" select="parent::xf:model"/>

        <xsl:copy>
            <xsl:apply-templates select="@*"/>
            <xsl:if test="$is-restricted-form">
                <xsl:attribute name="xxf:functions" select="'restricted'"/>
            </xsl:if>
            <xsl:if test="$nonrelevant-policy = 'empty' and empty(@xxf:nonrelevant)">
                <xsl:attribute name="xxf:nonrelevant" select="'empty'"/>
            </xsl:if>

            <xsl:variable
                name="controls-root"
                select="fr:find-view-for-model(parent::xf:model, $body)"/>

            <xsl:variable
                name="itemset-action-control-names"
                select="
                    if (not($is-form-builder)) then
                        fr:choices-validation-selection-controls(
                            $controls-root,
                            $model,
                            false()
                        )/frf:controlNameFromId(@id)
                    else
                        ()"/>

            <xsl:variable
                name="static-choice-validation-selection-controls"
                select="
                    if ($validate-selection-controls-choices) then
                        fr:choices-validation-selection-controls(
                            $controls-root,
                            $model,
                            true()
                        )
                    else
                        ()"/>

            <xsl:choose>
                <xsl:when test="$disable-relevant or $disable-default or $disable-calculate">
                    <xsl:apply-templates select="node()" mode="filter-mips">
                        <xsl:with-param
                            name="static-choice-validation-selection-controls"
                            select="$static-choice-validation-selection-controls"
                            tunnel="yes"/>
                        <xsl:with-param
                            name="itemset-action-control-names"
                            select="$itemset-action-control-names"
                            tunnel="yes"/>
                        <xsl:with-param
                            name="single-selection-control-names"
                            select="
                                fr:find-single-selection-controls(
                                    $controls-root,
                                    true()
                                )/frf:controlNameFromId(@id)"
                            tunnel="yes"/>
                        <xsl:with-param
                            name="boolean-selection-control-names"
                            select="
                                fr:find-boolean-selection-controls(
                                    $controls-root,
                                    $model
                                )/frf:controlNameFromId(@id)"
                            tunnel="yes"/>
                    </xsl:apply-templates>
                </xsl:when>
                <xsl:when test="$validate-selection-controls-choices">
                    <xsl:apply-templates select="node()" mode="augment-mips">
                        <xsl:with-param
                            name="static-choice-validation-selection-controls"
                            select="$static-choice-validation-selection-controls"
                            tunnel="yes"/>
                        <xsl:with-param
                            name="itemset-action-control-names"
                            select="$itemset-action-control-names"
                            tunnel="yes"/>
                        <xsl:with-param
                            name="single-selection-control-names"
                            select="
                                fr:find-single-selection-controls(
                                    $controls-root,
                                    true()
                                )/frf:controlNameFromId(@id)"
                            tunnel="yes"/>
                        <xsl:with-param
                            name="boolean-selection-control-names"
                            select="
                                fr:find-boolean-selection-controls(
                                    $controls-root,
                                    $model
                                )/frf:controlNameFromId(@id)"
                            tunnel="yes"/>
                    </xsl:apply-templates>
                </xsl:when>
                <xsl:otherwise>
                    <xsl:apply-templates select="node()"/>
                </xsl:otherwise>
            </xsl:choose>
        </xsl:copy>

    </xsl:template>

    <!-- Static selection control validation -->
    <!-- https://github.com/orbeon/orbeon-forms/issues/6008 -->
    <xsl:template
        match="xf:bind[$validate-selection-controls-choices]"
        mode="filter-mips augment-mips">

        <xsl:param name="itemset-action-control-names"                as="xs:string*" tunnel="yes"/>
        <xsl:param name="static-choice-validation-selection-controls" as="element()*" tunnel="yes"/>
        <xsl:param name="single-selection-control-names"              as="xs:string*" tunnel="yes"/>
        <xsl:param name="boolean-selection-control-names"             as="xs:string*" tunnel="yes"/>

        <xsl:variable
            name="bind-name"
            select="@name"/>

        <xsl:variable
            name="static-choice-validation-selection-control"
            select="$static-choice-validation-selection-controls[frf:controlNameFromId(@id) = $bind-name]"/>

        <xsl:variable
            name="is-for-itemset-action"
            select="$bind-name = $itemset-action-control-names"/>

        <xsl:variable
            name="is-for-boolean-selection-control"
            select="$bind-name = $boolean-selection-control-names"/>

        <xsl:variable
            name="must-validate-choices"
            select="exists($static-choice-validation-selection-control) or $is-for-itemset-action or $is-for-boolean-selection-control"/>

        <xsl:variable
            name="is-for-single-selection-control"
            select="$must-validate-choices and $bind-name = $single-selection-control-names"/>

        <!-- Real life scenario: itemset points to shared set of items in resources. So we use the
             name as extracted from the itemset ref. -->

        <xsl:variable
            name="itemset-resource-name"
            select="$static-choice-validation-selection-control/frf:findItemsetResourceName(.)"/>

        <xsl:choose>
            <xsl:when test="$must-validate-choices and $is-for-itemset-action and $is-for-single-selection-control">
                <!-- Both static choices and itemset actions are possible -->
                <xsl:copy>
                    <xsl:apply-templates select="@* | node()"/>
                    <xf:constraint
                        id="{$bind-name}-choice-constraint"
                        value="
                            xxf:is-blank() or (
                                let $values :=
                                    if (empty(@fr:itemsetid)) then
                                        instance('fr-form-resources')/resource[1]/{$itemset-resource-name}/item/value/string()
                                    else
                                        id(@fr:itemsetid)[1]/choices[1]/item/value/string()
                                return
                                    string(.) = $values
                            )"/>
                </xsl:copy>
            </xsl:when>
            <xsl:when test="$must-validate-choices and $is-for-boolean-selection-control">
                <!--
                    Boolean selection controls:
                    - can't be the target of `fr:control-setitems`
                    - don't have a static itemset
                -->
                <xsl:copy>
                    <xsl:apply-templates select="@* | node()"/>
                    <xf:constraint
                        id="{$bind-name}-choice-constraint"
                        value="xxf:is-blank() or string(.) = ('false', 'true')"/>
                </xsl:copy>
            </xsl:when>
            <xsl:when test="$must-validate-choices and $is-for-single-selection-control">
                <!-- Only the case of static choices is possible -->
                <xsl:copy>
                    <xsl:apply-templates select="@* | node()"/>
                    <xf:constraint
                        id="{$bind-name}-choice-constraint"
                        value="
                            xxf:is-blank() or (
                                let $values :=
                                    instance('fr-form-resources')/resource[1]/{$itemset-resource-name}/item/value/string()
                                return
                                    string(.) = $values
                            )"/>
                </xsl:copy>
            </xsl:when>
            <xsl:when test="$must-validate-choices and $is-for-itemset-action">
                <!-- Both static choices and itemset actions are possible -->
                <xsl:copy>
                    <xsl:apply-templates select="@* | node()"/>
                    <xf:constraint
                        id="{$bind-name}-choice-constraint"
                        value="
                            xxf:is-blank() or (
                                let $values :=
                                    if (empty(@fr:itemsetid)) then
                                        instance('fr-form-resources')/resource[1]/{$itemset-resource-name}/item/value/string()
                                    else
                                        id(@fr:itemsetid)[1]/choices[1]/item/value/string()
                                return
                                    (every $v in xxf:split(string(.)) satisfies $v = $values)
                            )"/>
                </xsl:copy>
            </xsl:when>
            <xsl:when test="$must-validate-choices">
                <!-- Only the case of static choices is possible -->
                <xsl:copy>
                    <xsl:apply-templates select="@* | node()"/>
                    <xf:constraint
                        id="{$bind-name}-choice-constraint"
                        value="
                            xxf:is-blank() or (
                                let $values :=
                                    instance('fr-form-resources')/resource[1]/{$itemset-resource-name}/item/value/string()
                                return
                                    (every $v in xxf:split(string(.)) satisfies $v = $values)
                            )"/>
                </xsl:copy>
            </xsl:when>
            <xsl:otherwise>
                <xsl:next-match/>
            </xsl:otherwise>
        </xsl:choose>
    </xsl:template>

    <!--
        Fix forms that have a missing `name` attribute for section or grid `<xf:bind>`.
        These are unlikely to be binds that are in the `filter-mips augment-mips` modes.
        https://github.com/orbeon/orbeon-forms/issues/6860
    -->
    <xsl:template
        match="xf:bind[empty(@name) and exists(@id) and exists(@ref) and @id = concat(@ref, '-bind')]">
        <xsl:copy>
            <xsl:apply-templates select="@*"/>
            <xsl:attribute name="name" select="@ref"/>
            <xsl:apply-templates select="node()"/>
        </xsl:copy>
    </xsl:template>

</xsl:stylesheet>
