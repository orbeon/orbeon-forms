/**
 * Copyright (C) 2026 Orbeon, Inc.
 *
 * This program is free software; you can redistribute it and/or modify it under the terms of the
 * GNU Lesser General Public License as published by the Free Software Foundation; either version
 * 2.1 of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU Lesser General Public License for more details.
 *
 * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
 */
package org.orbeon.oxf.fr.pdf

import org.orbeon.io.IOUtils.useAndClose
import org.orbeon.oxf.fr.pdf.definitions20231.*
import org.orbeon.oxf.test.ResourceManagerSupport
import org.orbeon.oxf.xml.XMLConstants
import org.orbeon.oxf.xml.dom.IOSupport
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike


class PdfHeaderFooterEditorUITest
  extends ResourceManagerSupport
     with AnyFunSpecLike {

  describe("PdfHeaderFooterXML metadata serialization and parsing (#5660)") {

    it("must round-trip all page variants, cell modes, and parameter types between JSON and metadata XML") {
      val sampleJson =
        """{
          |  "pages": {
          |    "all": {
          |      "header": {
          |        "left": {
          |          "values": {
          |            "_": "{$custom-logo}"
          |          },
          |          "visible": "not(fr:mode() = 'test')"
          |        },
          |        "center": {
          |          "values": {
          |            "en": "Order {$order-no}",
          |            "fr": "Commande {$order-no}",
          |            "_": "Order {$order-no}"
          |          },
          |          "css": "font-weight: bold"
          |        },
          |        "right": "none"
          |      },
          |      "footer": {
          |        "center": {
          |          "values": {
          |            "_": "{$p-num} / {$p-cnt}"
          |          }
          |        }
          |      }
          |    },
          |    "first": {
          |      "header": {
          |        "left": "none"
          |      }
          |    },
          |    "even": {
          |      "footer": {
          |        "left": {
          |          "values": {
          |            "_": "{$view-link}"
          |          }
          |        }
          |      }
          |    },
          |    "odd": {
          |      "footer": {
          |        "right": {
          |          "values": {
          |            "_": "{$submitted-at}"
          |          }
          |        }
          |      }
          |    }
          |  },
          |  "parameters": {
          |    "custom-logo": {
          |      "type": "image",
          |      "url": "https://example.org/logo.png"
          |    },
          |    "order-no": {
          |      "type": "control-value",
          |      "control-name": "order-number"
          |    },
          |    "css-field": {
          |      "type": "control-value",
          |      "control-css-class": "pdf-summary-code"
          |    },
          |    "submitted-at": {
          |      "type": "formula",
          |      "value": "format-date(current-date(), '[Y]-[M01]-[D01]')"
          |    },
          |    "p-num": {
          |      "type": "page-number",
          |      "format": "upper-roman"
          |    },
          |    "p-cnt": {
          |      "type": "page-count",
          |      "format": "decimal-leading-zero"
          |    },
          |    "title-param": {
          |      "type": "form-title"
          |    },
          |    "view-link": {
          |      "type": "link-to-view-page"
          |    },
          |    "pdf-link": {
          |      "type": "link-to-pdf"
          |    }
          |  }
          |}""".stripMargin

      val metadataNode = PdfHeaderFooterXML.jsonToMetadataXml(sampleJson)
      assert(metadataNode ne null)
      assert(metadataNode.localname == "pdf-header-footer")

      val roundTrippedJson = PdfHeaderFooterXML.metadataXmlToJson(metadataNode)
      assert(PdfConfig20231.decode(roundTrippedJson).get == PdfConfig20231.decode(sampleJson).get)

      // Empty override must still serialize to `<pdf-header-footer/>` so Custom mode persists in Form Settings
      val emptyMetadataNode = PdfHeaderFooterXML.jsonToMetadataXml(PdfHeaderFooterEditorUI.EmptyOverrideJson)
      assert(emptyMetadataNode ne null)
      assert(emptyMetadataNode.localname == "pdf-header-footer")
      assert((emptyMetadataNode / *).isEmpty)
      assert(PdfConfig20231.decode(PdfHeaderFooterXML.metadataXmlToJson(emptyMetadataNode)).get == PdfConfig20231.EmptyConfig)
    }

    it("must merge `<metadata><pdf-header-footer>` on top of resolved properties in PdfConfig20231") {
      val metadataElem =
        <metadata>
          <pdf-header-footer>
            <pages>
              <all>
                <header>
                  <right css="color: green">
                    <value>Ref: {{$ref-code}}</value>
                  </right>
                </header>
              </all>
              <first>
                <header>
                  <left type="none"/>
                </header>
              </first>
            </pages>
            <parameters>
              <param name="ref-code" type="control-value" control-name="reference-number"/>
            </parameters>
          </pdf-header-footer>
        </metadata>

      val configDoc = PdfConfig20231.getHeaderFooterConfigXml("orbeon", "bookshelf", elemToNodeInfo(metadataElem), null)
      assert(configDoc ne null)

      val root = configDoc.rootElement
      // Inherited default `all/header/center` (`{$fr-form-title}`) must still be present
      assert((root / "pages" / "all" / "header" / "center" / "values" / "_").stringValue == "{$fr-form-title}")
      // Metadata `all/header/right` and `first/header/left` must be merged on top
      assert((root / "pages" / "all" / "header" / "right" / "values" / "_").stringValue == "Ref: {$ref-code}")
      assert((root / "pages" / "all" / "header" / "right" / "css").stringValue == "color: green")
      assert((root / "pages" / "first" / "header" / "left").stringValue == "none")
      assert((root / "parameters" / "ref-code" / "control-name").stringValue == "reference-number")
    }
  }

  describe("PdfHeaderFooterEditorUI JSON <-> UI XML model and validation (#5660)") {

    it("must round-trip UI XML to JSON and compute parameter usage and unknown placeholders") {
      val localJson =
        """{
          |  "pages": {
          |    "all": {
          |      "header": {
          |        "right": {
          |          "values": {
          |            "en": "Ref {$doc-id} / {$missing-one}",
          |            "fr": "Réf {$doc-id}"
          |          },
          |          "visible": "$show-ref = 'true'",
          |          "css": "font-style: italic"
          |        }
          |      }
          |    },
          |    "first": {
          |      "header": {
          |        "left": "none"
          |      }
          |    }
          |  },
          |  "parameters": {
          |    "doc-id": {
          |      "type": "control-value",
          |      "control-name": "document-id"
          |    }
          |  }
          |}""".stripMargin

      val inheritedJson = PdfConfig20231.configToJsonStringIndented(PdfHeaderFooterEditorUI.BuiltInDefaultConfig)
      val uiRoot        = PdfHeaderFooterEditorUI.jsonToUiXml(localJson, inheritedJson, "en fr")

      // `editor` root must carry standard XForms/Form Runner namespaces so `type="xxf:XPath2"` validates `xxf:`/`fr:` calls
      val uiNsMap = uiRoot.namespaceMappings.toMap
      assert(uiNsMap.contains("xxf"))
      assert(uiNsMap.contains("fr"))

      // Inherited parameters are populated separately from local parameters
      val inhParamNames = (uiRoot / "inherited-params" / "param" /@ "name").map(_.stringValue).toList
      assert(inhParamNames == List("fr-logo", "fr-form-title", "fr-page-number", "fr-page-count"))

      // Unknown parameter detection on `all/header/right`
      val allHeaderRight =
        (uiRoot / "pages" / "page")
          .find(_.attValue("type") == "all").get
          ./("band").find(_.attValue("type") == "header").get
          ./("cell").find(_.attValue("pos") == "right").get

      assert(PdfHeaderFooterEditorUI.unknownParamsInCell(allHeaderRight, uiRoot).toList == List("missing-one"))

      // `doc-id` is used directly on `all/header/right` AND inherited by `first`, `even`, `odd` header/right -> 4 cells
      assert(PdfHeaderFooterEditorUI.paramUsageCount("doc-id", uiRoot) == 4)
      // `fr-logo` is on `all/header/left` (inherited), hidden on `first/header/left` (`none`), inherited on `even` & `odd` -> 3 cells
      assert(PdfHeaderFooterEditorUI.paramUsageCount("fr-logo", uiRoot) == 3)

      val serializedJson = PdfHeaderFooterEditorUI.uiXmlToJson(uiRoot)
      assert(PdfConfig20231.decode(serializedJson).get == PdfConfig20231.decode(localJson).get)
    }

    it("must validate PDF header/footer JSON syntax, parameter identifiers, and XPath 2.0 formulas") {
      assert(PdfHeaderFooterEditorUI.isValidPdfHeaderFooterJson(""))
      assert(PdfHeaderFooterEditorUI.isValidPdfHeaderFooterJson(PdfHeaderFooterEditorUI.EmptyOverrideJson))
      assert(PdfHeaderFooterEditorUI.isValidPdfHeaderFooterJson(
        PdfConfig20231.configToJsonStringIndented(PdfHeaderFooterEditorUI.BuiltInDefaultConfig)
      ))

      // Malformed JSON
      assert(! PdfHeaderFooterEditorUI.isValidPdfHeaderFooterJson("{bad json"))

      // Invalid parameter identifier (starts with digit / contains space)
      assert(! PdfHeaderFooterEditorUI.isValidPdfHeaderFooterJson(
        """{"pages": {}, "parameters": {"123-bad": {"type": "form-title"}}}"""
      ))
      assert(! PdfHeaderFooterEditorUI.isValidPdfHeaderFooterJson(
        """{"pages": {}, "parameters": {"bad name": {"type": "form-title"}}}"""
      ))

      // Missing control target on `control-value`
      assert(! PdfHeaderFooterEditorUI.isValidPdfHeaderFooterJson(
        """{"pages": {}, "parameters": {"my-ctrl": {"type": "control-value", "control-name": ""}}}"""
      ))

      // Invalid XPath in `formula` parameter
      assert(! PdfHeaderFooterEditorUI.isValidPdfHeaderFooterJson(
        """{"pages": {}, "parameters": {"my-expr": {"type": "formula", "value": "concat('a', "}}}"""
      ))

      // Invalid XPath in cell `visible`
      assert(! PdfHeaderFooterEditorUI.isValidPdfHeaderFooterJson(
        """{
          |  "pages": {
          |    "all": {
          |      "header": {
          |        "left": {
          |          "values": {"_": "Hi"},
          |          "visible": "1 + )"
          |        }
          |      }
          |    }
          |  },
          |  "parameters": {}
          |}""".stripMargin
      ))
    }

    it("must provide complete XBL resource translations for all 20 Form Runner languages") {
      val expectedLangs = List(
        "ar", "ca", "da", "de", "en", "es", "fi", "fr", "hu", "it",
        "ja", "nl", "no", "pl", "pt", "ru", "sv", "tr", "zh-Hans", "zh-Hant"
      )

      val xblIs = getClass.getResourceAsStream("/xbl/orbeon/pdf-header-footer-editor/pdf-header-footer-editor.xbl")
      assert(xblIs ne null)
      val xblDoc = useAndClose(xblIs)(IOSupport.readOrbeonDom)

      val resourceBlocks =
        xblDoc.getRootElement
          .element("binding")
          .element("implementation")
          .element("model")
          .elements("instance")
          .find(_.attributeValue("id") == "orbeon-resources")
          .get
          .element("_")
          .elements("resource")

      val byLang = resourceBlocks.map(r => r.attributeValue(XMLConstants.XML_LANG_QNAME) -> r).toMap
      assert(byLang.keySet == expectedLangs.toSet)

      val enKeys = byLang("en").elements.map(_.getName)
      assert(enKeys.nonEmpty)

      for (lang <- expectedLangs) {
        val elems = byLang(lang).elements
        assert(elems.map(_.getName) == enKeys, s"Mismatched resource keys for language $lang")
        for (el <- elems)
          assert(el.getText.trim.nonEmpty, s"Empty translation for ${el.getName} in $lang")
      }
    }
  }
}
