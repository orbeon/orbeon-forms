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

import org.orbeon.oxf.externalcontext.{Credentials, LocalRequest, SafeRequestContext, SimpleRole, UserAndGroup}
import org.orbeon.oxf.fr.process.SimpleProcess
import org.orbeon.oxf.http.{Headers, HttpMethod}
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.properties.PropertySet.PropertyParams
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.util.AllowedInternalPaths
import org.orbeon.oxf.xforms.action.XFormsAPI.{sendThrowOnError, topLevelInstance}
import org.orbeon.oxf.xforms.control.XFormsComponentControl
import org.orbeon.oxf.xforms.event.XFormsEvent.PropertyValue
import org.orbeon.oxf.xforms.submission.{InternalServiceRestrictionContext, XFormsModelSubmission}
import org.orbeon.oxf.xml.XMLConstants
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import scala.jdk.CollectionConverters.*
import scala.util.Try


class FormRunnerAllowedInternalPathsTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike
     with FormRunnerSupport {

  describe("FormRunnerAllowedInternalPaths property resolution") {

    it("must resolve default private baseline allowing custom services except builder and custom crud") {
      val ap = FormRunnerAllowedInternalPaths.allowedInternalPaths("acme", "my-form")
      assert(ap.isPathAllowed("/fr/service/custom/orbeon/echo"))
      assert(ap.isPathAllowed("/fr/service/custom/orbeon/controls/countries?all=true"))
      assert(ap.isPathAllowed("/fr/service/custom/orbeon/database"))
      assert(! ap.isPathAllowed("/fr/service/custom/orbeon/builder/toolbox"))
      assert(! ap.isPathAllowed("/fr/service/custom/acme/crud/a/b/data/1/data.xml"))
      assert(! ap.isPathAllowed("/fr/service/s3/crud/a/b/data/1/att.bin"))
      assert(! ap.isPathAllowed("/fr/service/postgresql/crud/a/b/data/1/data.xml"))
      assert(! ap.isPathAllowed("/fr/service/persistence/search/acme/customers"))
      assert(! ap.isPathAllowed("/fr/service/persistence/crud/acme/my-form/data/1/data.xml"))
      assert(! ap.isPathAllowed("/fr/service/publish"))
    }

    it("must apply boot per-form overrides on top of private baseline and ignore non-boot overrides") {
      val ps = PropertySet.forTests(List(
        PropertyParams(
          namespaces       = Map.empty,
          name             = FormRunnerAllowedInternalPaths.AllowedInternalPathsPrivatePropertyName,
          typeQName        = XMLConstants.XS_STRING_QNAME,
          stringValue      = "/fr/service/custom/** -/fr/service/custom/orbeon/builder/** -/fr/service/custom/*/crud/**",
          fromBootProvider = true
        ),
        PropertyParams(
          namespaces       = Map.empty,
          name             = s"${FormRunnerAllowedInternalPaths.AllowedInternalPathsPropertyName}.acme.search-form",
          typeQName        = XMLConstants.XS_STRING_QNAME,
          stringValue      = "+/fr/service/persistence/search/acme/customers",
          fromBootProvider = true
        ),
        PropertyParams(
          namespaces       = Map.empty,
          name             = s"${FormRunnerAllowedInternalPaths.AllowedInternalPathsPropertyName}.acme.non-boot-form",
          typeQName        = XMLConstants.XS_STRING_QNAME,
          stringValue      = "*",
          fromBootProvider = false
        )
      ))

      val searchFormPolicy = FormRunnerAllowedInternalPaths.allowedInternalPaths("acme", "search-form", None, ps)
      assert(searchFormPolicy.isPathAllowed("/fr/service/persistence/search/acme/customers"))
      assert(! searchFormPolicy.isPathAllowed("/fr/service/persistence/search/acme/other"))
      assert(searchFormPolicy.isPathAllowed("/fr/service/custom/orbeon/echo"))

      // Non-boot override must be ignored completely
      val nonBootPolicy = FormRunnerAllowedInternalPaths.allowedInternalPaths("acme", "non-boot-form", None, ps)
      assert(! nonBootPolicy.isPathAllowed("/fr/service/s3/crud/a/b/data/1/att.bin"))
      assert(! nonBootPolicy.isPathAllowed("/fr/service/persistence/search/acme/customers"))
      assert(nonBootPolicy.isPathAllowed("/fr/service/custom/orbeon/echo"))
    }
  }

  describe("LocalRequest credential header stripping") {

    it("must strip spoofed credential headers when caller is anonymous or lacks roles/group") {
      withTestExternalContext { ec =>
        val baseCtx = SafeRequestContext(ec)
        val anonCtx = baseCtx.copy(credentials = None)(baseCtx.webAppContext, None)
        val anonReq = LocalRequest(
          safeRequestCtx          = anonCtx,
          pathQuery               = "/fr/service/persistence/search/acme/customers",
          method                  = HttpMethod.POST,
          headersMaybeCapitalized = Map(
            Headers.OrbeonCredentials -> List("""{"username":"admin"}"""),
            Headers.OrbeonUsername    -> List("admin"),
            Headers.OrbeonRoles       -> List("orbeon-admin"),
            Headers.OrbeonGroup       -> List("admins"),
            Headers.OrbeonOrganization -> List("HQ"),
            "X-Safe-Header"           -> List("ok")
          ),
          content                 = None
        )

        val anonHeaders = anonReq.getHeaderValuesMap.asScala
        assert(! anonHeaders.contains(Headers.OrbeonCredentialsLower))
        assert(! anonHeaders.contains(Headers.OrbeonUsernameLower))
        assert(! anonHeaders.contains(Headers.OrbeonRolesLower))
        assert(! anonHeaders.contains(Headers.OrbeonGroupLower))
        assert(! anonHeaders.contains(Headers.OrbeonOrganization.toLowerCase))
        assert(anonHeaders.get("x-safe-header").exists(_.toList == List("ok")))

        val userNoRolesOrGroup = Credentials(
          userAndGroup  = UserAndGroup("alice", None),
          roles         = Nil,
          organizations = Nil
        )
        val authCtx = baseCtx.copy(credentials = Some(userNoRolesOrGroup))(baseCtx.webAppContext, None)
        val authReq = LocalRequest(
          safeRequestCtx          = authCtx,
          pathQuery               = "/fr/service/persistence/search/acme/customers",
          method                  = HttpMethod.POST,
          headersMaybeCapitalized = Map(
            Headers.OrbeonUsername -> List("spoofed-admin"),
            Headers.OrbeonRoles    -> List("orbeon-admin"),
            Headers.OrbeonGroup    -> List("spoofed-group")
          ),
          content                 = None
        )

        val authHeaders = authReq.getHeaderValuesMap.asScala
        assert(authHeaders.get(Headers.OrbeonUsernameLower).exists(_.toList == List("alice")))
        assert(! authHeaders.contains(Headers.OrbeonRolesLower))
        assert(! authHeaders.contains(Headers.OrbeonGroupLower))
      }
    }
  }

  describe("End-to-end internal service restrictions in Form Runner user forms") {

    it("must block disallowed external instance URIs (e.g. oxf:) during form initialization") {
      val (_, docOpt, _) =
        runFormRunner("tests", "restricted-internal-services-disallowed-instance", "new")

      assert(docOpt.isEmpty)
    }

    it("must enforce internal path allowlist across submissions, cached submissions, external instances, databound controls, and processes") {
      val (processorService, docOpt, _) =
        runFormRunner("tests", "restricted-internal-services", "new")

      assert(docOpt.isDefined)
      val doc = docOpt.get

      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, doc) {
          val formData = topLevelInstance("fr-form-model", "fr-form-instance").get.rootElement

          // 1. Author-provided `xxf:allowed-internal-paths="*"` and `xxf:internal-services="none"` were stripped
          assert(! doc.staticState.topLevelPart.allowedInternalPaths.isPathAllowed("/fr/service/s3/crud/a/b/data/1/att.bin"))
          assert(doc.staticState.topLevelPart.allowedInternalPaths.isPathAllowed("/fr/service/custom/orbeon/echo"))

          // 2. Allowed external instance loaded successfully and is marked restricted
          val allowedExtInst = topLevelInstance("fr-form-model", "allowed-custom-instance").get
          assert(allowedExtInst.instance.isInternalServicesRestricted)
          assert((allowedExtInst.rootElement / "country").nonEmpty)

          // 3. Databound select1: allowed custom service succeeded; disallowed S3 service failed
          val allowedDropdownStatus =
            resolveObject[XFormsComponentControl]("dropdown-allowed-control").get
              .nestedContainerOpt.get
              .findInstance("status").get.rootElement.attValue("submission-status")
          val blockedDropdownStatus =
            resolveObject[XFormsComponentControl]("dropdown-blocked-control").get
              .nestedContainerOpt.get
              .findInstance("status").get.rootElement.attValue("submission-status")

          assert(allowedDropdownStatus == "success")
          assert(blockedDropdownStatus == "failure")

          // 4. Dynamic submission: allowed custom service succeeds
          sendThrowOnError(
            "dynamic-target-submission",
            List(
              PropertyValue("method", Some("post"),   tunnel = false),
              PropertyValue("uri",    Some("/fr/service/custom/orbeon/echo"), tunnel = false)
            )
          )
          assert((formData / "section-1" / "result").stringValue == "done")
          assert(topLevelInstance("fr-form-model", "response-payload").get.rootElement.stringValue == "hello")

          // 5. Disallowed internal paths, traversal attempts, and non-HTTP schemes are all blocked with 403 resource-error
          val blockedTargets = List(
            "get"  -> "/fr/service/s3/crud/a/b/data/1/att.bin",
            "get"  -> "/fr/service/filesystem/crud/a/b/data/1/att.bin",
            "get"  -> "/fr/service/postgresql/crud/a/b/data/1/data.xml",
            "post" -> "/fr/service/persistence/search/acme/customers",
            "get"  -> "/fr/service/persistence/crud/tests/restricted-internal-services/form/form.xhtml",
            "get"  -> "/fr/service/custom/orbeon/builder/toolbox",
            "get"  -> "/fr/service/custom/acme/crud/a/b/data/1/data.xml",
            "get"  -> "/fr/service/custom/../s3/crud/a/b/data/1/att.bin",
            "get"  -> "/fr/service/custom/%2e%2e/s3/crud/a/b/data/1/att.bin",
            "get"  -> "oxf:/config/properties-local.xml",
            "get"  -> "oxf:/apps/fr/i18n/languages.xml"
          )

          for ((method, uri) <- blockedTargets) {
            val res = Try(
              sendThrowOnError(
                "dynamic-target-submission",
                List(
                  PropertyValue("method", Some(method), tunnel = false),
                  PropertyValue("uri",    Some(uri),    tunnel = false)
                )
              )
            )
            assert(res.isFailure, s"Expected `$method $uri` to fail")
            assert((formData / "section-1" / "result").stringValue == "error", s"Expected `$method $uri` to dispatch xforms-submit-error")
            assert((formData / "section-1" / "error-type").stringValue == "resource-error", s"Expected resource-error for `$uri`")
            assert((formData / "section-1" / "error-status").stringValue == "403", s"Expected 403 for `$uri`")
          }

          // 6. Cached submission is also blocked before shared cache lookup
          val cachedRes = Try(
            sendThrowOnError(
              "cached-target-submission",
              List(
                PropertyValue("uri", Some("oxf:/apps/fr/i18n/languages.xml"), tunnel = false)
              )
            )
          )
          assert(cachedRes.isFailure)
          assert((formData / "section-1" / "result").stringValue == "error")
          assert((formData / "section-1" / "error-type").stringValue == "resource-error")
          assert((formData / "section-1" / "error-status").stringValue == "403")

          // 7. Extra author model submission is also marked restricted
          val extraSubmission =
            doc.findObjectByEffectiveId("extra-model-submission").get.asInstanceOf[XFormsModelSubmission]
          assert(extraSubmission.staticSubmission.isInternalServicesRestricted)

          // 8. Direct rogue dispatch to `fr-send-submission` is restricted by default
          val frSendSubmission =
            doc.findObjectByEffectiveId("fr-send-submission").get.asInstanceOf[XFormsModelSubmission]
          assert(frSendSubmission.staticSubmission.isInternalServicesRestricted)
          val rogueSendResult = Try(
            sendThrowOnError(
              "fr-send-submission",
              List(
                PropertyValue("uri",                    Some("/fr/service/s3/crud/a/b/data/1/att.bin"), tunnel = false),
                PropertyValue("method",                 Some("get"),    tunnel = false),
                PropertyValue("nonrelevant",            Some("keep"),   tunnel = false),
                PropertyValue("annotate",               Some(""),       tunnel = false),
                PropertyValue("keep-mip",               Some(""),       tunnel = false),
                PropertyValue("serialization",          Some("none"),   tunnel = false),
                PropertyValue("mediatype",              Some(""),       tunnel = false),
                PropertyValue("content",                Some("xml"),    tunnel = false),
                PropertyValue("binary-content-url",     Some(""),       tunnel = false),
                PropertyValue("data-format-version",    Some("4.0.0"),  tunnel = false),
                PropertyValue("prune-metadata",         Some("false"),  tunnel = false),
                PropertyValue("prune-tmp-att-metadata", Some("true"),   tunnel = false),
                PropertyValue("replace",                Some("none"),   tunnel = false),
                PropertyValue("show-progress",          Some("false"),  tunnel = false),
                PropertyValue("formtarget",             Some(""),       tunnel = false),
                PropertyValue("response-is-resource",   Some("false"),  tunnel = false),
                PropertyValue("headers",                Some(""),       tunnel = false)
              )
            )
          )
          assert(rogueSendResult.isFailure)

          // 9. Restricted process in form metadata: disallowed target fails, allowed custom target succeeds
          val disallowedProcResult = SimpleProcess.runProcessByName("oxf.fr.detail.process", "meta-send-disallowed")
          assert(disallowedProcResult.left.exists(_.isFailure))

          val allowedProcResult = SimpleProcess.runProcessByName("oxf.fr.detail.process", "meta-send-allowed")
          assert(allowedProcResult.left.exists(_.isSuccess))

          // 10. Dynamic `InternalServiceRestrictionContext.withRestrictedPolicy` (used by Form Builder Test button)
          //     enforces a tighter policy even on an otherwise permitted path
          InternalServiceRestrictionContext.withRestrictedPolicy(AllowedInternalPaths.DenyAll) {
            val restrictedTestRes = Try(
              sendThrowOnError(
                "dynamic-target-submission",
                List(
                  PropertyValue("method", Some("post"),                           tunnel = false),
                  PropertyValue("uri",    Some("/fr/service/custom/orbeon/echo"), tunnel = false)
                )
              )
            )
            assert(restrictedTestRes.isFailure)
            assert((formData / "section-1" / "result").stringValue == "error")
            assert((formData / "section-1" / "error-status").stringValue == "403")
          }
        }
      }
    }
  }
}
