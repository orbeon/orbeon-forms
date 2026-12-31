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
package org.orbeon.oxf.fr

import cats.syntax.option._
import org.orbeon.oxf.externalcontext.{Credentials, SimpleRole, UserAndGroup}
import org.orbeon.oxf.fr.library.FRComponentParamSupport
import org.orbeon.oxf.fr.process.SimpleProcess
import org.orbeon.oxf.http.HttpMethod.GET
import org.orbeon.oxf.test.{DocumentTestBase, DynamicTestPropertyProvider, ResourceManagerSupport, TestHttpClient}
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, IndentedLogger}
import org.orbeon.oxf.xforms.action.XFormsAPI.topLevelInstance
import org.orbeon.oxf.xforms.control.XFormsValueControl
import org.orbeon.oxf.xforms.event.EventCollector
import org.orbeon.oxf.xml.AllowedFunctions
import org.orbeon.saxon.function.EnvironmentVariable
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import java.util as ju


class FormRunnerRestrictedFunctionsTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  describe("Restricted XPath Functions in Form Runner (#7266)") {

    it("must allow standard whitelisted functions (concat, math:pow, string-length)") {
      val (processorService, docOpt, _) =
        runFormRunner("tests", "restricted-functions-allowed", "new")

      assert(docOpt.isDefined)
      val doc = docOpt.get

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, doc) {
          val greetingControl = resolveObject[XFormsValueControl]("greeting-control").get
          assert(greetingControl.elementAnalysis.isFunctionsRestricted)
          assert(greetingControl.getValue(EventCollector.Throw) == "Hello, World")

          val mathControl = resolveObject[XFormsValueControl]("math-result-control").get
          assert(mathControl.elementAnalysis.isFunctionsRestricted)
          assert(mathControl.getValue(EventCollector.Throw) == "8")

          val lengthControl = resolveObject[XFormsValueControl]("length-result-control").get
          assert(lengthControl.elementAnalysis.isFunctionsRestricted)
          assert(lengthControl.getValue(EventCollector.Throw) == "5")

          val amountControl = resolveObject[XFormsValueControl]("amount-control").get
          assert(amountControl.elementAnalysis.isFunctionsRestricted)
          assert(amountControl.getValue(EventCollector.Throw) == "1234.56")
          assert(amountControl.getFormattedValue(EventCollector.Throw).contains("1,234.56"))
          assert(amountControl.getExternalValue(EventCollector.Throw).nonEmpty)
        }
      }
    }

    it("must reject disallowed standard functions like fn:doc") {
      val (_, docOpt, _) =
        runFormRunner("tests", "restricted-functions-disallowed-doc", "new")

      assert(docOpt.isEmpty)
    }

    it("must reject fn:environment-variable by default, and allow non-ORBEON_CRYPTO_* variables solely via allowed-functions") {
      EnvironmentVariable.withTestEnvironment(
        Map(
          "ORBEON_APP_REGION"           -> "eu-west-1",
          "ORBEON_CRYPTO_ROOT_KEY" -> "top-secret-root-key"
        )
      ) {
        // 1. Denied by default via `oxf.fr.detail.formula.allowed-functions.private`
        val (_, defaultDocOpt, _) =
          runFormRunner("tests", "restricted-functions-environment-variable", "new")

        assert(defaultDocOpt.isEmpty)

        // 2. Re-allowing `+fn:environment-variable` for this form works immediately without setting deprecated
        //    `oxf.xpath.environment-variable.enabled`, while `ORBEON_CRYPTO_*` variables remain permanently blocked
        assert(CoreCrossPlatformSupport.properties.getBooleanOpt(EnvironmentVariable.DeprecatedEnabledProperty).isEmpty)

        DynamicTestPropertyProvider.withDefinitionOverrides(
          DynamicTestPropertyProvider.PropertyDef(
            getName       = "oxf.fr.detail.formula.allowed-functions.tests.restricted-functions-environment-variable",
            getValue      = "+fn:environment-variable",
            getType       = "string",
            getNamespaces = ju.Collections.singletonMap("fn", AllowedFunctions.DefaultFunctionNamespace)
          )
        ) {
          val (processorService, allowedDocOpt, _) =
            runFormRunner("tests", "restricted-functions-environment-variable", "new")

          assert(allowedDocOpt.isDefined)

          withTestExternalContext { _ =>
            withFormRunnerDocument(processorService, allowedDocOpt.get) {
              val regionControl = resolveObject[XFormsValueControl]("region-control").get
              assert(regionControl.elementAnalysis.isFunctionsRestricted)
              assert(regionControl.getValue(EventCollector.Throw) == "eu-west-1")

              val cryptoKekControl = resolveObject[XFormsValueControl]("crypto-kek-control").get
              assert(cryptoKekControl.elementAnalysis.isFunctionsRestricted)
              assert(cryptoKekControl.getValue(EventCollector.Throw) == "")
            }
          }
        }
      }
    }

    it("must not allow non-boot allowed-functions overrides to re-enable host-escape functions like fn:doc or java:*") {
      DynamicTestPropertyProvider.withDefinitionOverrides(
        DynamicTestPropertyProvider.PropertyDef(
          getName       = "oxf.fr.detail.formula.allowed-functions.tests.restricted-functions-disallowed-doc",
          getValue      = "+fn:doc -* *",
          getType       = "string",
          getNamespaces = ju.Collections.singletonMap("fn", AllowedFunctions.DefaultFunctionNamespace)
        ),
        DynamicTestPropertyProvider.PropertyDef(
          getName       = "oxf.fr.detail.formula.allowed-functions.tests.restricted-functions-disallowed-java",
          getValue      = "+java:* -* *",
          getType       = "string"
        )
      ) {
        val (_, docFormOpt, _)  = runFormRunner("tests", "restricted-functions-disallowed-doc",  "new")
        val (_, javaFormOpt, _) = runFormRunner("tests", "restricted-functions-disallowed-java", "new")
        assert(docFormOpt.isEmpty)
        assert(javaFormOpt.isEmpty)
      }
    }

    it("must enforce the form's whitelistedFunctionLibrary on non-boot form-scoped AVTs and processes while keeping boot sub-processes unrestricted") {
      val sysNs = ju.Collections.singletonMap("sys", "java:java.lang.System")
      val fnNs  = ju.Collections.singletonMap("fn",  AllowedFunctions.DefaultFunctionNamespace)

      EnvironmentVariable.withTestEnvironment(
        Map(
          "ORBEON_UI_SCHEME"            -> "dark",
          "ORBEON_CRYPTO_ROOT_KEY" -> "top-secret-root-key"
        )
      ) {
        val (processorService, defaultDocOpt, _) =
          runFormRunner("tests", "restricted-functions-allowed", "new")

        assert(defaultDocOpt.isDefined)

        // 1. Under default `allowed-functions`, non-boot form-scoped AVTs (`fromMetadataAndPropertiesEvaluateAvt`)
        //    and non-boot processes allow safe XPath/AVTs, reject `environment-variable()` / `java:*` / `unparsed-text()`,
        //    and still allow calling built-in boot sub-processes (such as `save-progress` or `collapse-all`)
        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService, defaultDocOpt.get) {
            val xfcd = defaultDocOpt.get
            implicit val indentedLogger: IndentedLogger = xfcd.getIndentedLogger("form-runner")

            DynamicTestPropertyProvider.withDefinitionOverrides(
              DynamicTestPropertyProvider.PropertyDef(
                getName  = "oxf.fr.style.color-scheme.tests.restricted-functions-allowed",
                getValue = "{if (1 + 1 = 2) then 'dark' else 'light'}",
                getType  = "string"
              ),
              DynamicTestPropertyProvider.PropertyDef(
                getName  = "oxf.fr.detail.process.safe-db-proc.tests.restricted-functions-allowed",
                getValue = """if ("1 + 1 = 2") then xf:setvalue(ref = "//greeting", value = "concat('Updated-', 42)")""",
                getType  = "string"
              ),
              DynamicTestPropertyProvider.PropertyDef(
                getName  = "oxf.fr.detail.process.env-db-proc.tests.restricted-functions-allowed",
                getValue = """xf:setvalue(ref = "//greeting", value = "string(environment-variable('ORBEON_UI_SCHEME'))")""",
                getType  = "string"
              ),
              DynamicTestPropertyProvider.PropertyDef(
                getName       = "oxf.fr.detail.process.java-db-proc.tests.restricted-functions-allowed",
                getValue      = """xf:setvalue(ref = "//greeting", value = "sys:getenv('ORBEON_UI_SCHEME')")""",
                getType       = "string",
                getNamespaces = sysNs
              )
            ) {
              assert(
                FRComponentParamSupport.fromMetadataAndPropertiesEvaluateAvt(
                  xfcd         = xfcd,
                  featureName  = "color-scheme",
                  propertyName = "oxf.fr.style.color-scheme"
                ).contains("dark")
              )

              assert(SimpleProcess.runProcessByName("oxf.fr.detail.process", "safe-db-proc").left.exists(_.isSuccess))
              assert((topLevelInstance(Names.FormModel, Names.FormInstance).get.rootElement / "section-1" / "greeting").stringValue == "Updated-42")

              assert(SimpleProcess.runProcessByName("oxf.fr.detail.process", "env-db-proc").left.exists(_.isFailure))
              assert(SimpleProcess.runProcessByName("oxf.fr.detail.process", "java-db-proc").left.exists(_.isFailure))
            }

            DynamicTestPropertyProvider.withDefinitionOverrides(
              DynamicTestPropertyProvider.PropertyDef(
                getName  = "oxf.fr.style.color-scheme.tests.restricted-functions-allowed",
                getValue = "{environment-variable('ORBEON_UI_SCHEME')}",
                getType  = "string"
              )
            ) {
              intercept[Exception] {
                FRComponentParamSupport.fromMetadataAndPropertiesEvaluateAvt(
                  xfcd         = xfcd,
                  featureName  = "color-scheme",
                  propertyName = "oxf.fr.style.color-scheme"
                )
              }
            }

            DynamicTestPropertyProvider.withDefinitionOverrides(
              DynamicTestPropertyProvider.PropertyDef(
                getName       = "oxf.fr.style.color-scheme.tests.restricted-functions-allowed",
                getValue      = "{sys:getenv('ORBEON_UI_SCHEME')}",
                getType       = "string",
                getNamespaces = sysNs
              )
            ) {
              intercept[Exception] {
                FRComponentParamSupport.fromMetadataAndPropertiesEvaluateAvt(
                  xfcd         = xfcd,
                  featureName  = "color-scheme",
                  propertyName = "oxf.fr.style.color-scheme"
                )
              }
            }
          }
        }

        // 2. When `+fn:environment-variable` is enabled for the form via non-boot `allowed-functions`,
        //    `{environment-variable('ORBEON_UI_SCHEME')}` works in both non-boot form-scoped AVTs and non-boot processes,
        //    while `ORBEON_CRYPTO_*` still returns empty and `java:*` remains blocked
        DynamicTestPropertyProvider.withDefinitionOverrides(
          DynamicTestPropertyProvider.PropertyDef(
            getName       = "oxf.fr.detail.formula.allowed-functions.tests.restricted-functions-allowed",
            getValue      = "+fn:environment-variable +java:*",
            getType       = "string",
            getNamespaces = fnNs
          ),
          DynamicTestPropertyProvider.PropertyDef(
            getName  = "oxf.fr.style.color-scheme.tests.restricted-functions-allowed",
            getValue = "{environment-variable('ORBEON_UI_SCHEME')}",
            getType  = "string"
          ),
          DynamicTestPropertyProvider.PropertyDef(
            getName  = "oxf.fr.detail.process.env-db-proc.tests.restricted-functions-allowed",
            getValue = """xf:setvalue(ref = "//greeting", value = "concat(string(environment-variable('ORBEON_UI_SCHEME')), ':', string(environment-variable('ORBEON_CRYPTO_ROOT_KEY')))")""",
            getType  = "string"
          ),
          DynamicTestPropertyProvider.PropertyDef(
            getName       = "oxf.fr.detail.process.java-db-proc.tests.restricted-functions-allowed",
            getValue      = """xf:setvalue(ref = "//greeting", value = "sys:getenv('ORBEON_UI_SCHEME')")""",
            getType       = "string",
            getNamespaces = sysNs
          )
        ) {
          val (psAllowed, envDocOpt, _) =
            runFormRunner("tests", "restricted-functions-allowed", "new")

          assert(envDocOpt.isDefined)

          withTestExternalContext { _ =>
            withFormRunnerDocument(psAllowed, envDocOpt.get) {
              val xfcd = envDocOpt.get
              implicit val indentedLogger: IndentedLogger = xfcd.getIndentedLogger("form-runner")

              assert(
                FRComponentParamSupport.fromMetadataAndPropertiesEvaluateAvt(
                  xfcd         = xfcd,
                  featureName  = "color-scheme",
                  propertyName = "oxf.fr.style.color-scheme"
                ).contains("dark")
              )

              assert(SimpleProcess.runProcessByName("oxf.fr.detail.process", "env-db-proc").left.exists(_.isSuccess))
              assert((topLevelInstance(Names.FormModel, Names.FormInstance).get.rootElement / "section-1" / "greeting").stringValue == "dark:")

              // `+java:*` in non-boot `allowed-functions` was clamped, so `java:*` in DB process still fails
              assert(SimpleProcess.runProcessByName("oxf.fr.detail.process", "java-db-proc").left.exists(_.isFailure))
            }
          }
        }
      }
    }

    it("must reject disallowed Java extension function calls") {
      val (_, docOpt, _) =
        runFormRunner("tests", "restricted-functions-disallowed-java", "new")

      assert(docOpt.isEmpty)
    }

    it("must not allow form definitions to bypass restriction with author xxf:functions attributes") {
      val (_, docOpt, _) =
        runFormRunner("tests", "restricted-functions-bypass-attempt", "new")

      assert(docOpt.isEmpty)
    }

    it("must strip user-defined inline XBL components and disallowed xxbl:* attributes/elements in <xh:head> (#5746)") {
      val (processorService, docOpt, _) =
        runFormRunner("tests", "restricted-functions-inline-xbl-stripped", "new")

      assert(docOpt.isDefined)
      val doc = docOpt.get

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, doc) {
          val secretControl = resolveObject[XFormsValueControl]("secret-control").get
          assert(secretControl.getValue(EventCollector.Throw) == "safe")

          // Neither the user-defined `acme:evil` XBL component nor `<xxbl:global>` must have been instantiated
          assert(resolveObject[XFormsValueControl]("evil-control").isEmpty)
          assert(resolveObject[XFormsValueControl]("evil-global").isEmpty)
        }
      }
    }

    it("must reject disallowed functions in tampered <xbl:handler> inside a section-template binding (#5746)") {
      val (_, docOpt, _) =
        runFormRunner("tests", "restricted-functions-inline-xbl-handler-disallowed", "new")

      assert(docOpt.isEmpty)
    }

    it("must allow whitelisted functions in user actions") {
      val (processorService, docOpt, _) =
        runFormRunner("tests", "restricted-functions-action-allowed", "new")

      assert(docOpt.isDefined)
      val doc = docOpt.get

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, doc) {
          val targetControl = resolveObject[XFormsValueControl]("target-control").get
          assert(targetControl.getValue(EventCollector.Throw) == "Action Executed")

          val target20182Control = resolveObject[XFormsValueControl]("target-20182-control").get
          assert(target20182Control.getValue(EventCollector.Throw) == "Input Processed")
        }
      }
    }

    it("must reject disallowed functions in user actions") {
      val (_, docOpt, _) =
        runFormRunner("tests", "restricted-functions-action-disallowed", "new")

      assert(docOpt.isEmpty)
    }

    it("must reject non-whitelisted internal helper functions (like frf:bindId) in 2018.2 user actions") {
      val (_, docOpt, _) =
        runFormRunner("tests", "restricted-functions-action-20182-disallowed-internal", "new")

      assert(docOpt.isEmpty)
    }

    it("must reject non-NCName @left/@right in fr:synchronize-repeated-content at compile time") {
      val (_, docOpt, _) =
        runFormRunner("tests", "restricted-functions-sync-disallowed", "new")

      assert(docOpt.isEmpty)
    }

    it("must allow Summary page to load without restrictions") {
      val (_, docOpt, _) =
        runFormRunner("tests", "restricted-functions-allowed", "summary")

      assert(docOpt.isDefined)
    }

    it("must allow Landing page to load without restrictions") {
      val (_, response, _, _) =
        TestHttpClient.connect(
          url     = "/fr/",
          method  = GET,
          headers = Map.empty,
          content = None
        )

      assert(response.statusCode == 200)
    }

    it("must allow Forms and Admin pages to load without restrictions") {
      val (_, formsResponse, _, _) =
        TestHttpClient.connect(
          url     = "/fr/forms",
          method  = GET,
          headers = Map.empty,
          content = None
        )

      assert(formsResponse.statusCode == 200)

      // Admin page runs the same home/home.xhtml model, executing frf:* extension functions (including frf:sendError(403))
      val (_, adminResponse, _, _) =
        TestHttpClient.connect(
          url     = "/fr/admin",
          method  = GET,
          headers = Map.empty,
          content = None
        )

      assert(adminResponse.statusCode == 403)
    }
  }
}
