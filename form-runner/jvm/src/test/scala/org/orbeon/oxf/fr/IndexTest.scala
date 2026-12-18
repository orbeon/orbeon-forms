package org.orbeon.oxf.fr

import org.orbeon.oxf.fr.datamigration.MigrationSupport
import org.orbeon.oxf.fr.persistence.relational.index.Index
import org.orbeon.oxf.fr.persistence.relational.{IndexedControl, RelationalUtils, SummarySettings}
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, IndentedLogger}
import org.orbeon.scaxon.NodeConversions.*
import org.scalatest.funspec.AnyFunSpecLike


class IndexTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike {

  describe("The `searchableValues` function") {

    implicit val indentedLogger: IndentedLogger = RelationalUtils.newIndentedLogger
    implicit val propertySet   : PropertySet    = CoreCrossPlatformSupport.properties

    val formElem48 =
      <xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
               xmlns:xf="http://www.w3.org/2002/xforms"
               xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
               xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
               xmlns:fb="http://orbeon.org/oxf/xml/form-builder">
        <xh:head>
          <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">

            <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
              <form>
                <my-section>
                  <in-summary/>
                  <in-search/>
                  <in-both/>
                  <in-none/>
                  <date/>
                  <repeat>
                    <repeat-iteration>
                      <in-repeat/>
                    </repeat-iteration>
                  </repeat>
                </my-section>
              </form>
            </xf:instance>

            <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
              <xf:bind id="my-section-bind" name="my-section" ref="my-section">
                <xf:bind id="in-summary-bind" name="in-summary" ref="in-summary" xxf:whitespace="trim"/>
                <xf:bind id="in-search-bind" ref="in-search" name="in-search" xxf:whitespace="trim"/>
                <xf:bind id="in-both-bind" ref="in-both" name="in-both" xxf:whitespace="trim"/>
                <xf:bind id="in-none-bind" ref="in-none" name="in-none" xxf:whitespace="trim"/>
                <xf:bind id="date-bind" ref="date" name="date" xxf:whitespace="trim" type="xf:date"/>
                <xf:bind id="repeat-bind" ref="repeat" name="repeat">
                  <xf:bind id="repeat-iteration-bind" ref="repeat-iteration" name="repeat-iteration">
                    <xf:bind id="in-repeat-bind" ref="in-repeat" name="in-repeat" xxf:whitespace="trim"/>
                  </xf:bind>
                </xf:bind>
              </xf:bind>
            </xf:bind>

            <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
              <metadata>
                <application-name>test</application-name>
                <form-name>index</form-name>
                <title xml:lang="en">Untitled Form</title>
                <description xml:lang="en"/>
                <created-with-version>2018.2.3.201905172253 PE</created-with-version>
                <migration version="4.8.0">
                  [
                    {{
                      "path": "my-section/repeat",
                      "iteration-name": "repeat-iteration"
                    }}
                  ]
                </migration>
              </metadata>
            </xf:instance>

            <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
              <attachments/>
            </xf:instance>

            <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
              <resources>
                <resource xml:lang="en">
                </resource>
              </resources>
            </xf:instance>
            <xf:instance xxf:readonly="true" id="repeat-template" xxf:exclude-result-prefixes="#all">
              <repeat-iteration>
                <in-repeat/>
              </repeat-iteration>
            </xf:instance>
          </xf:model>
        </xh:head>
        <xh:body>
          <fr:view>
            <fr:body>
              <fr:section id="my-section-section" bind="my-section-bind">
                <xf:label ref="$form-resources/my-section/label"/>
                <fr:grid id="my-grid-grid">
                  <fr:c y="1" x="1" w="6">
                    <xf:input id="in-summary-control" bind="in-summary-bind" class="fr-summary">
                      <xf:label ref="$form-resources/in-summary/label" mediatype="text/html"/>
                      <xf:hint ref="$form-resources/in-summary/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c y="1" x="7" w="6">
                    <xf:input id="in-search-control" bind="in-search-bind" class="fr-search">
                      <xf:label ref="$form-resources/in-search/label"/>
                      <xf:hint ref="$form-resources/in-search/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c x="1" y="2" w="6">
                    <xf:input id="in-both-control" bind="in-both-bind" class="fr-summary fr-search">
                      <xf:label ref="$form-resources/in-both/label"/>
                      <xf:hint ref="$form-resources/in-both/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c x="7" y="2" w="6">
                    <xf:input id="in-none-control" bind="in-none-bind">
                      <xf:label ref="$form-resources/in-none/label"/>
                      <xf:hint ref="$form-resources/in-none/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c x="1" y="3" w="6">
                    <fr:date id="date-control" bind="date-bind" class="fr-summary fr-search">
                      <xf:label ref="$form-resources/date/label"/>
                      <xf:hint ref="$form-resources/date/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </fr:date>
                  </fr:c>
                  <fr:c x="7" y="3" w="6"/>
                </fr:grid>
                <fr:grid id="repeat-grid" bind="repeat-bind" repeat="content" min="1"
                         template="instance('repeat-template')"
                         apply-defaults="true"
                         fb:initial-iterations="first">
                  <fr:c x="1" y="1" w="6">
                    <xf:input id="in-repeat-control" bind="in-repeat-bind" class="fr-summary fr-search">
                      <xf:label ref="$form-resources/in-repeat/label"/>
                      <xf:hint ref="$form-resources/in-repeat/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c x="7" y="1" w="6"/>
                </fr:grid>
              </fr:section>
            </fr:body>
          </fr:view>
        </xh:body>
      </xh:html>

    val formElem20191=
      <xh:html xmlns:xh="http://www.w3.org/1999/xhtml"
               xmlns:xf="http://www.w3.org/2002/xforms"
               xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
               xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
               xmlns:fb="http://orbeon.org/oxf/xml/form-builder">
        <xh:head>
          <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">

            <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
              <form>
                <my-section>
                  <my-grid>
                    <in-summary/>
                    <in-search/>
                    <in-both/>
                    <in-none/>
                    <date/>
                  </my-grid>
                  <repeat>
                    <repeat-iteration>
                      <in-repeat/>
                    </repeat-iteration>
                  </repeat>
                </my-section>
              </form>
            </xf:instance>

            <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
              <xf:bind id="my-section-bind" name="my-section" ref="my-section">
                <xf:bind id="my-grid-bind" ref="my-grid" name="my-grid">
                  <xf:bind id="in-summary-bind" name="in-summary" ref="in-summary" xxf:whitespace="trim"/>
                  <xf:bind id="in-search-bind" ref="in-search" name="in-search" xxf:whitespace="trim"/>
                  <xf:bind id="in-both-bind" ref="in-both" name="in-both" xxf:whitespace="trim"/>
                  <xf:bind id="in-none-bind" ref="in-none" name="in-none" xxf:whitespace="trim"/>
                  <xf:bind id="date-bind" ref="date" name="date" xxf:whitespace="trim" type="xf:date"/>
                </xf:bind>
                <xf:bind id="repeat-bind" ref="repeat" name="repeat">
                  <xf:bind id="repeat-iteration-bind" ref="repeat-iteration" name="repeat-iteration">
                    <xf:bind id="in-repeat-bind" ref="in-repeat" name="in-repeat" xxf:whitespace="trim"/>
                  </xf:bind>
                </xf:bind>
              </xf:bind>
            </xf:bind>

            <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
              <metadata>
                <application-name>test</application-name>
                <form-name>index</form-name>
                <title xml:lang="en">Untitled Form</title>
                <description xml:lang="en"/>
                <created-with-version>2018.2.3.201905172253 PE</created-with-version>
                <migration version="4.8.0">
                  [
                    {{
                    "path": "my-section/repeat",
                    "iteration-name": "repeat-iteration"
                    }}
                  ]
                </migration>
                <migration version="2019.1.0">
                  {{
                    "migrations": [
                      {{
                        "containerPath": [
                          {{
                            "value": "my-section"
                          }}
                        ],
                        "newGridElem": {{
                          "value": "my-grid"
                        }},
                        "afterElem": null,
                        "content": [
                          {{
                            "value": "in-summary"
                          }},
                          {{
                            "value": "in-search"
                          }},
                          {{
                            "value": "in-both"
                          }},
                          {{
                            "value": "in-none"
                          }},
                          {{
                            "value": "date"
                          }}
                        ],
                        "topLevel" : true
                      }}
                    ]
                  }}
                </migration>
              </metadata>
            </xf:instance>

            <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
              <attachments/>
            </xf:instance>

            <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
              <resources>
                <resource xml:lang="en">
                </resource>
              </resources>
            </xf:instance>
            <xf:instance xxf:readonly="true" xxf:exclude-result-prefixes="#all" id="repeat-template">
              <repeat-iteration>
                <in-repeat/>
              </repeat-iteration>
            </xf:instance>
          </xf:model>
        </xh:head>
        <xh:body>
          <fr:view>
            <fr:body>
              <fr:section id="my-section-section" bind="my-section-bind">
                <xf:label ref="$form-resources/my-section/label"/>
                <fr:grid id="my-grid-grid" bind="my-grid-bind">
                  <fr:c y="1" x="1" w="6">
                    <xf:input id="in-summary-control" bind="in-summary-bind" class="fr-summary">
                      <xf:label ref="$form-resources/in-summary/label" mediatype="text/html"/>
                      <xf:hint ref="$form-resources/in-summary/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c y="1" x="7" w="6">
                    <xf:input id="in-search-control" bind="in-search-bind" class="fr-search">
                      <xf:label ref="$form-resources/in-search/label"/>
                      <xf:hint ref="$form-resources/in-search/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c x="1" y="2" w="6">
                    <xf:input id="in-both-control" bind="in-both-bind" class="fr-summary fr-search">
                      <xf:label ref="$form-resources/in-both/label"/>
                      <xf:hint ref="$form-resources/in-both/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c x="7" y="2" w="6">
                    <xf:input id="in-none-control" bind="in-none-bind">
                      <xf:label ref="$form-resources/in-none/label"/>
                      <xf:hint ref="$form-resources/in-none/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c x="1" y="3" w="6">
                    <fr:date id="date-control" bind="date-bind" class="fr-summary fr-search">
                      <xf:label ref="$form-resources/date/label"/>
                      <xf:hint ref="$form-resources/date/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </fr:date>
                  </fr:c>
                  <fr:c x="7" y="3" w="6"/>
                </fr:grid>
                <fr:grid id="repeat-grid" bind="repeat-bind" repeat="content" min="1"
                         template="instance('repeat-template')"
                         apply-defaults="true"
                         fb:initial-iterations="first">
                  <fr:c x="1" y="1" w="6">
                    <xf:input id="in-repeat-control" bind="in-repeat-bind" class="fr-summary fr-search">
                      <xf:label ref="$form-resources/in-repeat/label"/>
                      <xf:hint ref="$form-resources/in-repeat/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c x="7" y="1" w="6"/>
                </fr:grid>
              </fr:section>
            </fr:body>
          </fr:view>
        </xh:body>
      </xh:html>

    val expected40 =
      List(
        IndexedControl("in-summary", "my-section/in-summary",       "xs:string", "input", SummarySettings(search = false, show = true,  edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = true,  resources = Nil),
        IndexedControl("in-search",  "my-section/in-search",        "xs:string", "input", SummarySettings(search = true,  show = false, edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil),
        IndexedControl("in-both",    "my-section/in-both",          "xs:string", "input", SummarySettings(search = true,  show = true,  edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil),
        IndexedControl("date",       "my-section/date",             "xf:date"  , "date",  SummarySettings(search = true,  show = true,  edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil),
        IndexedControl("in-repeat",  "my-section/repeat/in-repeat", "xs:string", "input", SummarySettings(search = true,  show = true,  edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil)
      )

    val expected48 =
      List(
        IndexedControl("in-summary", "my-section/in-summary",                        "xs:string", "input", SummarySettings(search = false, show = true,  edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = true,  resources = Nil),
        IndexedControl("in-search",  "my-section/in-search",                         "xs:string", "input", SummarySettings(search = true,  show = false, edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil),
        IndexedControl("in-both",    "my-section/in-both",                           "xs:string", "input", SummarySettings(search = true,  show = true,  edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil),
        IndexedControl("date",       "my-section/date",                              "xf:date"  , "date",  SummarySettings(search = true,  show = true,  edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil),
        IndexedControl("in-repeat",  "my-section/repeat/repeat-iteration/in-repeat", "xs:string", "input", SummarySettings(search = true,  show = true,  edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil)
      )

    val expected20191 =
      List(
        IndexedControl("in-summary", "my-section/my-grid/in-summary",                "xs:string", "input", SummarySettings(search = false, show = true,  edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = true,  resources = Nil),
        IndexedControl("in-search",  "my-section/my-grid/in-search",                 "xs:string", "input", SummarySettings(search = true,  show = false, edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil),
        IndexedControl("in-both",    "my-section/my-grid/in-both",                   "xs:string", "input", SummarySettings(search = true,  show = true,  edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil),
        IndexedControl("date",       "my-section/my-grid/date",                      "xf:date"  , "date",  SummarySettings(search = true,  show = true,  edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil),
        IndexedControl("in-repeat",  "my-section/repeat/repeat-iteration/in-repeat", "xs:string", "input", SummarySettings(search = true,  show = true,  edit = false, editProcess = None, sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil)
      )

    val appForm = AppForm("test", "index")

    for {
      (srcVersion, elem)     <- List(DataFormatVersion.V480 -> formElem48, DataFormatVersion.V20191 -> formElem20191)
      (dstVersion, expected) <- List(DataFormatVersion.V400 -> expected40, DataFormatVersion.V480 -> expected48, DataFormatVersion.V20191 -> expected20191)
      if ! MigrationSupport.isMigrateUp(srcVersion, dstVersion)
    } locally {
      it(s"must find the expected indexed controls for source ${srcVersion.entryName} and destination ${dstVersion.entryName}") {
        assert(
          expected == Index.searchableValues(
            formDoc                   = elemToDocumentInfo(elem),
            appForm                   = appForm,
            searchVersionOpt          = None,
            databaseDataFormatVersion = dstVersion
          ).controls
        )
      }
    }

    val formWithSummarySettings =
      <xh:html xmlns:xh="http://www.w3.org/1999/xhtml" xmlns:xf="http://www.w3.org/2002/xforms"
               xmlns:xs="http://www.w3.org/2001/XMLSchema"
               xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
               xmlns:ev="http://www.w3.org/2001/xml-events"
               xmlns:xi="http://www.w3.org/2001/XInclude"
               xmlns:xxi="http://orbeon.org/oxf/xml/xinclude"
               xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
               xmlns:map="http://www.w3.org/2005/xpath-functions/map"
               xmlns:array="http://www.w3.org/2005/xpath-functions/array"
               xmlns:math="http://www.w3.org/2005/xpath-functions/math"
               xmlns:exf="http://www.exforms.org/exf/1-0"
               xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
               xmlns:saxon="http://saxon.sf.net/"
               xmlns:sql="http://orbeon.org/oxf/xml/sql"
               xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"
               xmlns:fb="http://orbeon.org/oxf/xml/form-builder">
        <xh:head>
          <xh:title>Untitled Form</xh:title>
          <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
            <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
              <form>
                <section-1>
                  <grid-1>
                    <control-1/>
                    <control-2/>
                    <control-3/>
                    <control-4/>
                    <control-5/>
                    <control-6/>
                    <control-7/>
                  </grid-1>
                </section-1>
              </form>
            </xf:instance>
            <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
              <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                <xf:bind id="grid-1-bind" ref="grid-1" name="grid-1">
                  <xf:bind id="control-1-bind" name="control-1" ref="control-1" xxf:whitespace="trim"/>
                  <xf:bind id="control-2-bind" ref="control-2" name="control-2" xxf:whitespace="trim"/>
                  <xf:bind id="control-3-bind" ref="control-3" name="control-3" xxf:whitespace="trim"/>
                  <xf:bind id="control-4-bind" ref="control-4" name="control-4" xxf:whitespace="trim"/>
                  <xf:bind id="control-5-bind" ref="control-5" name="control-5" xxf:whitespace="trim"/>
                  <xf:bind id="control-6-bind" ref="control-6" name="control-6" xxf:whitespace="trim"/>
                  <xf:bind id="control-7-bind" ref="control-7" name="control-7" xxf:whitespace="trim"/>
                </xf:bind>
              </xf:bind>
            </xf:bind>
            <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
              <metadata>
                <application-name>test</application-name>
                <form-name>index</form-name>
                <title xml:lang="en">Untitled Form</title>
                <description xml:lang="en"/>
                <created-with-version>2022.1-SNAPSHOT PE</created-with-version>
                <email>
                  <templates>
                    <template name="default">
                      <form-fields/>
                    </template>
                  </templates>
                  <parameters/>
                </email>
                <grid-tab-order>default</grid-tab-order>
                <library-versions>
                  <orbeon>1</orbeon>
                </library-versions>
              </metadata>
            </xf:instance>
            <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
              <attachments/>
            </xf:instance>
            <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
              <resources>
                <resource xml:lang="en">
                </resource>
              </resources>
            </xf:instance>
          </xf:model>
        </xh:head>
        <xh:body>
          <fr:view>
            <fr:body xmlns:xbl="http://www.w3.org/ns/xbl" xmlns:p="http://www.orbeon.com/oxf/pipeline"
                     xmlns:oxf="http://www.orbeon.com/oxf/processors">
              <fr:section id="section-1-section" bind="section-1-bind">
                <xf:label ref="$form-resources/section-1/label"/>
                <fr:grid id="grid-1-grid" bind="grid-1-bind">
                  <fr:c y="1" x="1" w="6">
                    <xf:input id="control-1-control" bind="control-1-bind">
                      <fr:index/>
                      <xf:label ref="$form-resources/control-1/label"/>
                      <xf:hint ref="$form-resources/control-1/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c y="1" x="7" w="6">
                    <xf:input id="control-2-control" bind="control-2-bind">
                      <fr:index>
                        <fr:summary-show search="false"/>
                      </fr:index>
                      <xf:label ref="$form-resources/control-2/label"/>
                      <xf:hint ref="$form-resources/control-2/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c x="1" y="2" w="6">
                    <xf:input id="control-3-control" bind="control-3-bind">
                      <fr:index>
                        <fr:summary-show column="false"/>
                      </fr:index>
                      <xf:label ref="$form-resources/control-3/label"/>
                      <xf:hint ref="$form-resources/control-3/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c x="7" y="2" w="6">
                    <xf:input id="control-4-control" bind="control-4-bind">
                      <fr:index>
                        <fr:allow-bulk-edit/>
                      </fr:index>
                      <xf:label ref="$form-resources/control-4/label"/>
                      <xf:hint ref="$form-resources/control-4/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c x="1" y="3" w="6">
                    <xf:input id="control-5-control" bind="control-5-bind">
                      <fr:index>
                        <fr:summary-show/>
                        <fr:allow-bulk-edit/>
                      </fr:index>
                      <xf:label ref="$form-resources/control-5/label"/>
                      <xf:hint ref="$form-resources/control-5/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c x="7" y="3" w="6">
                    <xf:input id="control-6-control" bind="control-6-bind">
                      <fr:encrypt/>
                      <xf:label ref="$form-resources/control-6/label"/>
                      <xf:hint ref="$form-resources/control-6/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c x="1" y="4" w="6">
                    <xf:input id="control-7-control" bind="control-7-bind">
                      <fr:index>
                        <fr:summary-show/>
                        <fr:allow-bulk-edit process="process-name"/>
                      </fr:index>
                      <xf:label ref="$form-resources/control-7/label"/>
                      <xf:hint ref="$form-resources/control-7/hint"/>
                      <xf:alert ref="$fr-resources/detail/labels/alert"/>
                    </xf:input>
                  </fr:c>
                  <fr:c x="7" y="4" w="6"/>
                </fr:grid>
              </fr:section>
            </fr:body>
          </fr:view>
        </xh:body>
      </xh:html>

    val expectedIndexedControls =
      List(
        IndexedControl("control-1", "section-1/grid-1/control-1", "xs:string", "input", SummarySettings(show = false, search = false,  edit = false, editProcess = None                , sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil),
        IndexedControl("control-2", "section-1/grid-1/control-2", "xs:string", "input", SummarySettings(show = true,  search = false,  edit = false, editProcess = None                , sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil),
        IndexedControl("control-3", "section-1/grid-1/control-3", "xs:string", "input", SummarySettings(show = false, search = true,   edit = false, editProcess = None                , sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil),
        IndexedControl("control-4", "section-1/grid-1/control-4", "xs:string", "input", SummarySettings(show = false, search = false,  edit = false, editProcess = None                , sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil),
        IndexedControl("control-5", "section-1/grid-1/control-5", "xs:string", "input", SummarySettings(show = true,  search = true,   edit = true , editProcess = None                , sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil),
        IndexedControl("control-7", "section-1/grid-1/control-7", "xs:string", "input", SummarySettings(show = true,  search = true,   edit = true , editProcess = Some("process-name"), sortDirection = None), staticallyRequired = false, htmlLabel = false, resources = Nil)
      )

    it("must find the expected indexed controls when using sub-elements instead of classes") {
      assert(
        expectedIndexedControls == Index.searchableValues(
          formDoc                   = elemToDocumentInfo(formWithSummarySettings),
          appForm                   = appForm,
          searchVersionOpt          = None,
          databaseDataFormatVersion = FormRunnerPersistence.providerDataFormatVersionOrThrow(appForm)
        ).controls
      )
    }
  }

  describe("Dynamic Summary search items for open-selection single controls") {

    it("must detect open-selection single controls and exclude regular or multi-selection controls") {
      val openSearchSelect1 =
        elemToNodeInfo(<xf:select1 xmlns:xf="http://www.w3.org/2002/xforms" appearance="search" selection="open"/>)
      val suggestExistingSelect1 =
        elemToNodeInfo(<xf:select1 xmlns:xf="http://www.w3.org/2002/xforms" appearance="search" suggest-existing="true"/>)
      val closedSelect1 =
        elemToNodeInfo(<xf:select1 xmlns:xf="http://www.w3.org/2002/xforms" appearance="search"/>)
      val openMultiSelect =
        elemToNodeInfo(<xf:select xmlns:xf="http://www.w3.org/2002/xforms" selection="open"/>)
      val inputSuggestExisting =
        elemToNodeInfo(<xf:input xmlns:xf="http://www.w3.org/2002/xforms" suggest-existing="true"/>)

      assert(Index.isOpenSelectionSingleControl(openSearchSelect1))
      assert(Index.isOpenSelectionSingleControl(suggestExistingSelect1))
      assert(! Index.isOpenSelectionSingleControl(closedSelect1))
      assert(! Index.isOpenSelectionSingleControl(openMultiSelect))
      assert(! Index.isOpenSelectionSingleControl(inputSuggestExisting))
    }

    it("must populate distinct DB values when preserving or replacing static items") {
      val emptyResource =
        "en" -> elemToNodeInfo(
          <brand>
            <label>Brand</label>
          </brand>
        )

      val withStaticItemsResource =
        "en" -> elemToNodeInfo(
          <brand>
            <label>Brand</label>
            <item>
              <label>Hermes (Switzerland)</label>
              <value>Hermes</value>
            </item>
          </brand>
        )

      def extractItems(res: collection.Seq[(String, org.orbeon.saxon.om.NodeInfo)]): Seq[(String, String)] = {
        val elem = nodeInfoToElem(res.head._2)
        (elem \ "item").map(i => ((i \ "label").text, (i \ "value").text))
      }

      // Open-selection with no static items: injects non-empty distinct values
      val populatedEmpty = Index.withDynamicItems(
        resources           = List(emptyResource),
        distinctValues      = List("", "Alpina", "Hermes"),
        preserveStaticItems = true
      )
      assert(extractItems(populatedEmpty) == Seq("Alpina" -> "Alpina", "Hermes" -> "Hermes"))

      // Open-selection with static items: preserves static item label and avoids duplicates
      val preservedStatic = Index.withDynamicItems(
        resources           = List(withStaticItemsResource),
        distinctValues      = List("Alpina", "Hermes", "Olivetti", ""),
        preserveStaticItems = true
      )
      assert(
        extractItems(preservedStatic) == Seq(
          "Hermes (Switzerland)" -> "Hermes",
          "Alpina"               -> "Alpina",
          "Olivetti"             -> "Olivetti"
        )
      )

      // Databound control (`preserveStaticItems = false`): replaces static items
      val replacedStatic = Index.withDynamicItems(
        resources           = List(withStaticItemsResource),
        distinctValues      = List("Alpina", "Olivetti"),
        preserveStaticItems = false
      )
      assert(extractItems(replacedStatic) == Seq("Alpina" -> "Alpina", "Olivetti" -> "Olivetti"))
    }
  }

  describe("Custom `<summary-control-columns>` ordering in `searchableValues`") {

    implicit val indentedLogger: IndentedLogger = RelationalUtils.newIndentedLogger

    it("must reorder top-level and section-template indexed controls, append unlisted controls in document order, and ignore stale entries") {
      val formWithCustomOrder =
        <xh:html
          xmlns:xh="http://www.w3.org/1999/xhtml"
          xmlns:xf="http://www.w3.org/2002/xforms"
          xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
          xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
          xmlns:xbl="http://www.w3.org/ns/xbl"
          xmlns:my="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
          <xh:head>
            <xf:model id="fr-form-model">
              <xf:instance id="fr-form-instance">
                <form>
                  <main>
                    <first/>
                    <second/>
                    <third/>
                  </main>
                  <addr-a><city/></addr-a>
                  <addr-b><city/></addr-b>
                </form>
              </xf:instance>
              <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                <xf:bind id="main-bind" name="main" ref="main">
                  <xf:bind id="first-bind" name="first" ref="first"/>
                  <xf:bind id="second-bind" name="second" ref="second"/>
                  <xf:bind id="third-bind" name="third" ref="third"/>
                </xf:bind>
                <xf:bind id="addr-a-bind" name="addr-a" ref="addr-a"/>
                <xf:bind id="addr-b-bind" name="addr-b" ref="addr-b"/>
              </xf:bind>
              <xf:instance id="fr-form-metadata" xxf:readonly="true">
                <metadata>
                  <application-name>acme</application-name>
                  <form-name>ordered</form-name>
                  <summary-control-columns>
                    <column section-name="addr-b" control="city"/>
                    <column control="deleted-control"/>
                    <column control="second"/>
                    <column section-name="addr-a" control="city"/>
                  </summary-control-columns>
                </metadata>
              </xf:instance>
              <xf:instance id="fr-form-resources" xxf:readonly="true">
                <resources>
                  <resource xml:lang="en">
                    <main><label>Main</label></main>
                    <first><label>First</label></first>
                    <second><label>Second</label></second>
                    <third><label>Third</label></third>
                    <addr-a><label>Address A</label></addr-a>
                    <addr-b><label>Address B</label></addr-b>
                  </resource>
                </resources>
              </xf:instance>
            </xf:model>
            <xbl:xbl>
              <xbl:binding id="acme-addr-component" element="my|addr" class="fr-section-component">
                <xbl:implementation>
                  <xf:model id="addr-model">
                    <xf:instance id="fr-form-template"><addr><city/></addr></xf:instance>
                    <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                      <xf:bind id="city-bind" name="city" ref="city"/>
                    </xf:bind>
                    <xf:instance id="fr-form-resources" xxf:readonly="true">
                      <resources>
                        <resource xml:lang="en"><city><label>City</label></city></resource>
                      </resources>
                    </xf:instance>
                  </xf:model>
                </xbl:implementation>
                <xbl:template>
                  <xf:group appearance="xxf:internal" model="addr-model">
                    <fr:grid id="addr-grid">
                      <fr:c x="1" y="1" w="12">
                        <xf:input id="city-control" bind="city-bind">
                          <fr:index><fr:summary-show/></fr:index>
                          <xf:label ref="$form-resources/city/label"/>
                        </xf:input>
                      </fr:c>
                    </fr:grid>
                  </xf:group>
                </xbl:template>
              </xbl:binding>
            </xbl:xbl>
          </xh:head>
          <xh:body>
            <fr:view>
              <fr:body>
                <fr:section id="main-section" bind="main-bind">
                  <fr:grid id="main-grid">
                    <fr:c x="1" y="1" w="4">
                      <xf:input id="first-control" bind="first-bind">
                        <fr:index><fr:summary-show/></fr:index>
                        <xf:label ref="$form-resources/first/label"/>
                      </xf:input>
                    </fr:c>
                    <fr:c x="5" y="1" w="4">
                      <xf:input id="second-control" bind="second-bind">
                        <fr:index><fr:summary-show/></fr:index>
                        <xf:label ref="$form-resources/second/label"/>
                      </xf:input>
                    </fr:c>
                    <fr:c x="9" y="1" w="4">
                      <xf:input id="third-control" bind="third-bind">
                        <fr:index/>
                        <xf:label ref="$form-resources/third/label"/>
                      </xf:input>
                    </fr:c>
                  </fr:grid>
                </fr:section>
                <fr:section id="addr-a-section" bind="addr-a-bind">
                  <my:addr id="addr-a-content-control"/>
                </fr:section>
                <fr:section id="addr-b-section" bind="addr-b-bind">
                  <my:addr id="addr-b-content-control"/>
                </fr:section>
              </fr:body>
            </fr:view>
          </xh:body>
        </xh:html>

      val result =
        Index.searchableValues(
          formDoc                   = elemToDocumentInfo(formWithCustomOrder),
          appForm                   = AppForm("acme", "ordered"),
          searchVersionOpt          = None,
          databaseDataFormatVersion = DataFormatVersion.V20191
        ).controls

      assert(
        result.map(c => c.xpath -> c.sectionNameOpt) == List(
          "addr-b/city" -> Some("addr-b"),
          "main/second" -> None,
          "addr-a/city" -> Some("addr-a"),
          "main/first"  -> None,
          "main/third"  -> None
        )
      )
    }

    it("must classify match mode for text-like, exact, and selection controls") {
      assert(Index.matchForControl("input")             == "substring")
      assert(Index.matchForControl("textarea")          == "substring")
      assert(Index.matchForControl("output")            == "substring")
      assert(Index.matchForControl("masked-input")      == "substring")
      assert(Index.matchForControl("lei")               == "substring")
      assert(Index.matchForControl("us-phone")          == "substring")
      assert(Index.matchForControl("number")            == "exact")
      assert(Index.matchForControl("currency")          == "exact")
      assert(Index.matchForControl("date")              == "exact")
      assert(Index.matchForControl("yesno-input")       == "exact")
      assert(Index.matchForControl("checkbox-input")    == "exact")
      assert(Index.matchForControl("dropdown-select1")  == "exact")
      assert(Index.matchForControl("open-select1")      == "exact")
      assert(Index.matchForControl("select")            == "token")
      assert(Index.matchForControl("open-select")       == "token")
    }
  }
}
