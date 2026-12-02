package org.orbeon.oxf.fr

import org.orbeon.oxf.fr.pdf.PdfConfig20231
import org.orbeon.oxf.fr.pdf.definitions20231.*
import org.orbeon.oxf.test.{ResourceManagerSupport, XMLSupport}
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.NodeConversions.*
import org.scalatest.funspec.AnyFunSpecLike


class PdfConfig20231Test
  extends ResourceManagerSupport
     with AnyFunSpecLike
     with XMLSupport {

  describe("PDF header/footer configuration conversions between ADT/JSON/XML") {

    val defaultOrbeonFormsConfigAdt: PdfConfig20231.MyState =
      FormRunnerPdfConfigRoot(
        Map(
          HeaderFooterPageType.All -> Map(
            HeaderFooterType.Header -> Map(
              HeaderFooterPosition.Left -> PdfHeaderFooterCellConfig.Template(
                Map(
                  "_" -> "{$fr-logo}"
                ),
                Some("not(xxf:get-request-parameter('show-logo') = 'false')"),
                None
              ),
              HeaderFooterPosition.Center -> PdfHeaderFooterCellConfig.Template(
                Map(
                  "_" -> "{$fr-form-title}"
                ),
                None,
                None
              ),
              HeaderFooterPosition.Right -> PdfHeaderFooterCellConfig.None
            ),
            HeaderFooterType.Footer -> Map(
              HeaderFooterPosition.Left -> PdfHeaderFooterCellConfig.Template(
                Map(
                  "_" -> "{$fr-form-title}"
                ),
                None,
                None
              ),
              HeaderFooterPosition.Center -> PdfHeaderFooterCellConfig.Template(
                Map(
                  "en" -> "Page {$fr-page-number} of {$fr-page-count}",
                  "fr" -> "Page {$fr-page-number} sur {$fr-page-count}"
                ),
                None,
                None
              ),
              HeaderFooterPosition.Right -> PdfHeaderFooterCellConfig.None
            )
          )
        ),
        List(
          Param.ImageParam("fr-logo", None),
          Param.FormTitleParam("fr-form-title"),
          Param.PageNumberParam("fr-page-number", Some(CounterFormat.LowerRoman)),
          Param.PageCountParam("fr-page-count", Some(CounterFormat.LowerRoman))
        )
      )

    val defaultOrbeonFormsConfigXml: NodeInfo =
      <json type="object">
          <pages type="object">
              <all type="object">
                  <header type="object">
                      <left type="object">
                          <values type="object">
                              <_>{{$fr-logo}}</_>
                          </values>
                          <visible>not(xxf:get-request-parameter('show-logo') = 'false')</visible>
                      </left>
                      <center type="object">
                          <values type="object">
                              <_>{{$fr-form-title}}</_>
                          </values>
                      </center>
                      <right>none</right>
                  </header>
                  <footer type="object">
                      <left type="object">
                          <values type="object">
                              <_>{{$fr-form-title}}</_>
                          </values>
                      </left>
                      <center type="object">
                          <values type="object">
                              <en>Page {{$fr-page-number}} of {{$fr-page-count}}</en>
                              <fr>Page {{$fr-page-number}} sur {{$fr-page-count}}</fr>
                          </values>
                      </center>
                      <right>none</right>
                  </footer>
              </all>
          </pages>
          <parameters type="object">
              <fr-logo type="object">
                  <type>image</type>
                  <url type="null"/>
              </fr-logo>
              <fr-form-title type="object">
                  <type>form-title</type>
              </fr-form-title>
              <fr-page-number type="object">
                  <type>page-number</type>
                  <format>lower-roman</format>
              </fr-page-number>
              <fr-page-count type="object">
                  <type>page-count</type>
                  <format>lower-roman</format>
              </fr-page-count>
          </parameters>
      </json>

    val defaultOrbeonFormsConfigJson =
      """{
        |  "pages": {
        |    "all": {
        |      "header": {
        |        "left": {
        |          "values": {
        |            "_": "{$fr-logo}"
        |          },
        |          "visible": "not(xxf:get-request-parameter('show-logo') = 'false')"
        |        },
        |        "center": {
        |          "values": {
        |            "_": "{$fr-form-title}"
        |          }
        |        },
        |        "right": "none"
        |      },
        |      "footer": {
        |        "left": {
        |          "values": {
        |            "_": "{$fr-form-title}"
        |          }
        |        },
        |        "center": {
        |          "values": {
        |            "en": "Page {$fr-page-number} of {$fr-page-count}",
        |            "fr": "Page {$fr-page-number} sur {$fr-page-count}"
        |          }
        |        },
        |        "right": "none"
        |      }
        |    }
        |  },
        |  "parameters": {
        |    "fr-logo": {
        |      "type": "image"
        |    },
        |    "fr-form-title": {
        |      "type": "form-title"
        |    },
        |    "fr-page-number": {
        |      "type": "page-number",
        |      "format": "lower-roman"
        |    },
        |    "fr-page-count": {
        |      "type": "page-count",
        |      "format": "lower-roman"
        |    }
        |  }
        |}""".stripMargin

    val customConfigAdt: PdfConfig20231.MyState =
      FormRunnerPdfConfigRoot(
        Map(
          HeaderFooterPageType.All -> Map(
            HeaderFooterType.Header -> Map(
              HeaderFooterPosition.Right -> PdfHeaderFooterCellConfig.Template(
                Map(
                  "_" -> "Value from control referred to by CSS class: {$my-css-reference}"
                ),
                None,
                None
              ),
            ),
            HeaderFooterType.Footer -> Map(
              HeaderFooterPosition.Right -> PdfHeaderFooterCellConfig.Template(
                Map(
                  "en" -> "Submitted on: {$current-dateTime}",
                  "fr" -> "Envoyé le: {$current-dateTime}"
                ),
                None,
                Some("color: blue")
              )
            )
          )
        ),
        List(
          Param.ExpressionParam(
            "current-dateTime",
            "format-dateTime(current-dateTime(), '[D]/[M]/[Y] [h]:[m]:[s] [P,*-2]', xxf:lang(), (), ())"
          ),
          Param.ControlValueParam("my-css-reference", None, Some("my-css-class"))
        )
      )

    val customConfigXml: NodeInfo =
      <json type="object">
          <pages type="object">
              <all type="object">
                  <header type="object">
                      <right type="object">
                          <values type="object">
                              <_>Value from control referred to by CSS class: {{$my-css-reference}}</_>
                          </values>
                      </right>
                  </header>
                  <footer type="object">
                      <right type="object">
                          <values type="object">
                              <en>Submitted on: {{$current-dateTime}}</en>
                              <fr>Envoyé le: {{$current-dateTime}}</fr>
                          </values>
                          <css>color: blue</css>
                      </right>
                  </footer>
              </all>
          </pages>
          <parameters type="object">
              <current-dateTime type="object">
                  <type>formula</type>
                  <value>format-dateTime(current-dateTime(), '[D]/[M]/[Y] [h]:[m]:[s] [P,*-2]', xxf:lang(), (), ())</value>
              </current-dateTime>
              <my-css-reference type="object">
                  <type>control-value</type>
                  <control-css-class>my-css-class</control-css-class>
              </my-css-reference>
          </parameters>
      </json>

    val customConfigJson =
      """{
        |  "pages": {
        |    "all": {
        |      "header": {
        |        "right": {
        |          "values": {
        |            "_": "Value from control referred to by CSS class: {$my-css-reference}"
        |          }
        |        }
        |      },
        |      "footer": {
        |        "right": {
        |          "values": {
        |            "en": "Submitted on: {$current-dateTime}",
        |            "fr": "Envoyé le: {$current-dateTime}"
        |          },
        |          "css": "color: blue"
        |        }
        |      }
        |    }
        |  },
        |  "parameters": {
        |    "current-dateTime": {
        |      "type": "formula",
        |      "value": "format-dateTime(current-dateTime(), '[D]/[M]/[Y] [h]:[m]:[s] [P,*-2]', xxf:lang(), (), ())"
        |    },
        |    "my-css-reference": {
        |      "type": "control-value",
        |      "control-css-class": "my-css-class"
        |    }
        |  }
        |}""".stripMargin

    val mergedJson =
      """{
        |  "pages": {
        |    "all": {
        |      "header": {
        |        "left": {
        |          "values": {
        |            "_": "{$fr-logo}"
        |          },
        |          "visible": "not(xxf:get-request-parameter('show-logo') = 'false')"
        |        },
        |        "center": {
        |          "values": {
        |            "_": "{$fr-form-title}"
        |          }
        |        },
        |        "right": {
        |          "values": {
        |            "_": "Value from control referred to by CSS class: {$my-css-reference}"
        |          }
        |        }
        |      },
        |      "footer": {
        |        "left": {
        |          "values": {
        |            "_": "{$fr-form-title}"
        |          }
        |        },
        |        "center": {
        |          "values": {
        |            "en": "Page {$fr-page-number} of {$fr-page-count}",
        |            "fr": "Page {$fr-page-number} sur {$fr-page-count}"
        |          }
        |        },
        |        "right": {
        |          "values": {
        |            "en": "Submitted on: {$current-dateTime}",
        |            "fr": "Envoyé le: {$current-dateTime}"
        |          },
        |          "css": "color: blue"
        |        }
        |      }
        |    }
        |  },
        |  "parameters": {
        |    "fr-logo": {
        |      "type": "image"
        |    },
        |    "fr-form-title": {
        |      "type": "form-title"
        |    },
        |    "fr-page-number": {
        |      "type": "page-number",
        |      "format": "lower-roman"
        |    },
        |    "fr-page-count": {
        |      "type": "page-count",
        |      "format": "lower-roman"
        |    },
        |    "current-dateTime": {
        |      "type": "formula",
        |      "value": "format-dateTime(current-dateTime(), '[D]/[M]/[Y] [h]:[m]:[s] [P,*-2]', xxf:lang(), (), ())"
        |    },
        |    "my-css-reference": {
        |      "type": "control-value",
        |      "control-css-class": "my-css-class"
        |    }
        |  }
        |}""".stripMargin

    val Expected: List[(String, PdfConfig20231.MyState, NodeInfo, String)] = List(
      ("default Orbeon Forms config", defaultOrbeonFormsConfigAdt, defaultOrbeonFormsConfigXml, defaultOrbeonFormsConfigJson),
      ("custom config",               customConfigAdt,             customConfigXml,             customConfigJson),
    )

    for ((name, adt, xml, json) <- Expected)
      it(s"must pass for $name") {

//        import org.orbeon.oxf.xml.IntelliJ.tinyTreeToPrettyString
//        pprint.pprintln(PdfConfig20231.decode(json))
//        println(PdfConfig20231.configToJsonStringIndented(adt))
//        println(tinyTreeToPrettyString(PdfConfig20231.configToXml(adt)))

        assertXMLDocumentsIgnoreNamespacesInScope(
          xml.getDocumentRoot,
          PdfConfig20231.configToXml(adt)
        )
        assert(PdfConfig20231.decode(json).get == adt)
      }

    it("must merge configs") {

      val merged =
        PdfConfig20231.merge(
          defaultOrbeonFormsConfigAdt,
          customConfigAdt
        )

//      println(FormRunnerPdfConfig.encode(merged))

      assert(
        PdfConfig20231.decode(mergedJson).map(x => x.copy(parameters = x.parameters.sortBy(_.name))).get ==
          merged.copy(parameters = merged.parameters.sortBy(_.name))
      )
    }

    it("must deduplicate overridden parameter names when merging configs (#5660)") {
      val overridePageFormatAdt =
        FormRunnerPdfConfigRoot(
          pages = Map(
            HeaderFooterPageType.First -> Map(
              HeaderFooterType.Header -> Map(
                HeaderFooterPosition.Left   -> PdfHeaderFooterCellConfig.None,
                HeaderFooterPosition.Center -> PdfHeaderFooterCellConfig.Inherit
              )
            )
          ),
          parameters = List(
            Param.PageNumberParam("fr-page-number", Some(CounterFormat.DecimalLeadingZero)),
            Param.ControlValueParam("order-number", Some("order-num"), None)
          )
        )

      val merged = PdfConfig20231.merge(defaultOrbeonFormsConfigAdt, overridePageFormatAdt)

      val pageNumParams = merged.parameters.filter(_.name == "fr-page-number")
      assert(pageNumParams == List(Param.PageNumberParam("fr-page-number", Some(CounterFormat.DecimalLeadingZero))))
      assert(merged.parameters.map(_.name).distinct.size == merged.parameters.size)

      // First page header left is explicitly `none`, center (`inherit`) is omitted so runtime falls back to `all`
      assert(merged.pages(HeaderFooterPageType.First)(HeaderFooterType.Header).get(HeaderFooterPosition.Left).contains(PdfHeaderFooterCellConfig.None))
      assert(! merged.pages(HeaderFooterPageType.First)(HeaderFooterType.Header).contains(HeaderFooterPosition.Center))
      // All pages header left from base config remains intact
      assert(merged.pages(HeaderFooterPageType.All)(HeaderFooterType.Header).contains(HeaderFooterPosition.Left))
    }
  }
}
