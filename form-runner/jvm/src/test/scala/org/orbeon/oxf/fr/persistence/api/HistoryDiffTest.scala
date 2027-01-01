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
package org.orbeon.oxf.fr.persistence.api

import org.orbeon.oxf.common.Version
import org.orbeon.oxf.fr.importexport.FormDefinitionWithSectionTemplatesOps
import org.orbeon.oxf.fr.persistence.api.HistoryDiff.MigratedDataWithStage
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport}
import org.orbeon.oxf.util.CoreUtils.BooleanOps
import org.orbeon.oxf.util.{IndentedLogger, LoggerFactory, StaticXPath}
import org.orbeon.oxf.xml.XMLReceiverSupport.*
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.NodeConversions.*
import org.orbeon.scaxon.SimplePath.*
import org.scalatest.funspec.AnyFunSpecLike

import java.time.Instant
import scala.xml.NodeSeq


class HistoryDiffTest
  extends DocumentTestBase
     with ResourceManagerSupport
     with AnyFunSpecLike {

  private implicit val Logger: IndentedLogger =
    new IndentedLogger(LoggerFactory.createLogger(classOf[HistoryDiffTest]), true)

  private val FormDef: NodeInfo =
    <xh:html
        xmlns:xh="http://www.w3.org/1999/xhtml"
        xmlns:xf="http://www.w3.org/2002/xforms"
        xmlns:xs="http://www.w3.org/2001/XMLSchema"
        xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
        xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
        xmlns:xbl="http://www.w3.org/ns/xbl"
        xmlns:acme="http://acme.example.org/xbl"
        xmlns:component="http://orbeon.org/oxf/xml/form-builder/component/acme/library">
        <xh:head>
            <xf:model id="fr-form-model">
                <xf:instance id="fr-form-instance">
                    <form>
                        <section-1>
                            <plain-input/>
                            <iban-field/>
                            <ein-field/>
                            {if (Version.isPE) <typed-sig/> else NodeSeq.Empty}
                            <secret-field/>
                            <ssn-field/>
                            <hidden-field/>
                            {if (Version.isPE) <signature-field/> else NodeSeq.Empty}
                            <wpaint-field>
                                <image filename="" mediatype="" size=""/>
                                <annotation/>
                            </wpaint-field>
                            <single-attach filename="" mediatype="" size=""/>
                            <multi-attach/>
                            <image-attach filename="" mediatype="" size=""/>
                            <audio-attach filename="" mediatype="" size=""/>
                            <video-attach filename="" mediatype="" size=""/>
                            <static-image filename="" mediatype=""/>
                            <raw-upload/>
                            <binary-field/>
                            <encrypted-input/>
                            <encrypted-class-input/>
                            <encrypted-iban/>
                            <custom-redacted/>
                            <control-opt-out/>
                            <secret-opt-in/>
                            <repeated-secrets>
                                <repeated-secrets-iteration>
                                    <grid-secret/>
                                </repeated-secrets-iteration>
                            </repeated-secrets>
                        </section-1>
                        <tpl-section/>
                    </form>
                </xf:instance>
                <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                    <xf:bind id="section-1-bind" name="section-1" ref="section-1">
                        <xf:bind id="plain-input-bind"           name="plain-input"           ref="plain-input"/>
                        <xf:bind id="iban-field-bind"            name="iban-field"            ref="iban-field"/>
                        <xf:bind id="ein-field-bind"             name="ein-field"             ref="ein-field"/>
                        {if (Version.isPE) <xf:bind id="typed-sig-bind"       name="typed-sig"       ref="typed-sig"/> else NodeSeq.Empty}
                        <xf:bind id="secret-field-bind"          name="secret-field"          ref="secret-field"/>
                        <xf:bind id="ssn-field-bind"             name="ssn-field"             ref="ssn-field"/>
                        <xf:bind id="hidden-field-bind"          name="hidden-field"          ref="hidden-field"/>
                        {if (Version.isPE) <xf:bind id="signature-field-bind" name="signature-field" ref="signature-field" type="xf:anyURI"/> else NodeSeq.Empty}
                        <xf:bind id="wpaint-field-bind"          name="wpaint-field"          ref="wpaint-field"/>
                        <xf:bind id="single-attach-bind"         name="single-attach"         ref="single-attach"         type="xf:anyURI"/>
                        <xf:bind id="multi-attach-bind"          name="multi-attach"          ref="multi-attach"/>
                        <xf:bind id="image-attach-bind"          name="image-attach"          ref="image-attach"          type="xf:anyURI"/>
                        <xf:bind id="audio-attach-bind"          name="audio-attach"          ref="audio-attach"          type="xf:anyURI"/>
                        <xf:bind id="video-attach-bind"          name="video-attach"          ref="video-attach"          type="xf:anyURI"/>
                        <xf:bind id="static-image-bind"          name="static-image"          ref="static-image"          type="xf:anyURI"/>
                        <xf:bind id="raw-upload-bind"            name="raw-upload"            ref="raw-upload"            type="xf:anyURI"/>
                        <xf:bind id="binary-field-bind"          name="binary-field"          ref="binary-field"          type="xs:base64Binary"/>
                        <xf:bind id="encrypted-input-bind"       name="encrypted-input"       ref="encrypted-input"/>
                        <xf:bind id="encrypted-class-input-bind" name="encrypted-class-input" ref="encrypted-class-input"/>
                        <xf:bind id="encrypted-iban-bind"        name="encrypted-iban"        ref="encrypted-iban"/>
                        <xf:bind id="custom-redacted-bind"       name="custom-redacted"       ref="custom-redacted"/>
                        <xf:bind id="control-opt-out-bind"       name="control-opt-out"       ref="control-opt-out"/>
                        <xf:bind id="secret-opt-in-bind"         name="secret-opt-in"         ref="secret-opt-in"/>
                        <xf:bind id="repeated-secrets-bind"      name="repeated-secrets"      ref="repeated-secrets">
                            <xf:bind id="repeated-secrets-iteration-bind" name="repeated-secrets-iteration" ref="repeated-secrets-iteration">
                                <xf:bind id="grid-secret-bind" name="grid-secret" ref="grid-secret"/>
                            </xf:bind>
                        </xf:bind>
                    </xf:bind>
                    <xf:bind id="tpl-section-bind" name="tpl-section" ref="tpl-section"/>
                </xf:bind>
                <xf:instance id="repeated-secrets-template" xxf:readonly="true">
                    <repeated-secrets-iteration>
                        <grid-secret/>
                    </repeated-secrets-iteration>
                </xf:instance>
                <xf:instance id="fr-form-metadata" xxf:readonly="true">
                    <metadata>
                        <application-name>acme</application-name>
                        <form-name>test</form-name>
                    </metadata>
                </xf:instance>
                <xf:instance id="fr-form-resources" xxf:readonly="true">
                    <resources>
                        <resource xml:lang="en">
                            <plain-input><label>Plain Input</label></plain-input>
                            <iban-field><label>IBAN</label></iban-field>
                            <ein-field><label>EIN</label></ein-field>
                            {if (Version.isPE) <typed-sig><label>Typed Signature</label></typed-sig> else NodeSeq.Empty}
                            <secret-field><label>Password</label></secret-field>
                            <ssn-field><label>SSN</label></ssn-field>
                            <hidden-field><label>Hidden</label></hidden-field>
                            {if (Version.isPE) <signature-field><label>Signature</label></signature-field> else NodeSeq.Empty}
                            <wpaint-field><label>Diagram</label></wpaint-field>
                            <single-attach><label>Single File</label></single-attach>
                            <multi-attach><label>Multiple Files</label></multi-attach>
                            <image-attach><label>Image</label></image-attach>
                            <audio-attach><label>Audio</label></audio-attach>
                            <video-attach><label>Video</label></video-attach>
                            <static-image><label>Static Image</label></static-image>
                            <raw-upload><label>Upload</label></raw-upload>
                            <binary-field><label>Binary</label></binary-field>
                            <encrypted-input><label>Encrypted Input</label></encrypted-input>
                            <encrypted-class-input><label>Legacy Encrypted</label></encrypted-class-input>
                            <encrypted-iban><label>Encrypted IBAN</label></encrypted-iban>
                            <custom-redacted><label>Custom Redacted</label></custom-redacted>
                            <control-opt-out><label>Opt-Out Input</label></control-opt-out>
                            <secret-opt-in><label>Opt-In Secret</label></secret-opt-in>
                            <grid-secret><label>Grid Secret</label></grid-secret>
                        </resource>
                    </resources>
                </xf:instance>
            </xf:model>
            <xbl:xbl>
                <xbl:binding id="acme-secret-pin" element="acme|secret-pin" fr:revision-history-values="false">
                    <xbl:template/>
                </xbl:binding>
            </xbl:xbl>
            <xbl:xbl>
                <xbl:binding id="acme-tpl-component" element="component|tpl" class="fr-section-component">
                    <xbl:implementation>
                        <xf:model id="tpl-model">
                            <xf:instance id="fr-form-template">
                                <tpl>
                                    <tpl-secret/>
                                    <tpl-ssn/>
                                    <tpl-plain/>
                                </tpl>
                            </xf:instance>
                            <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
                                <xf:bind id="tpl-secret-bind" name="tpl-secret" ref="tpl-secret"/>
                                <xf:bind id="tpl-ssn-bind"    name="tpl-ssn"    ref="tpl-ssn"/>
                                <xf:bind id="tpl-plain-bind"  name="tpl-plain"  ref="tpl-plain"/>
                            </xf:bind>
                            <xf:instance id="fr-form-resources" xxf:readonly="true">
                                <resources>
                                    <resource xml:lang="en">
                                        <tpl-secret><label>Template Secret</label></tpl-secret>
                                        <tpl-ssn><label>Template SSN</label></tpl-ssn>
                                        <tpl-plain><label>Template Plain</label></tpl-plain>
                                    </resource>
                                </resources>
                            </xf:instance>
                        </xf:model>
                    </xbl:implementation>
                    <xbl:template>
                        <fr:grid>
                            <fr:c x="1" y="1" w="4">
                                <xf:secret id="tpl-secret-control" bind="tpl-secret-bind"/>
                            </fr:c>
                            <fr:c x="5" y="1" w="4">
                                <fr:us-ssn id="tpl-ssn-control" bind="tpl-ssn-bind"/>
                            </fr:c>
                            <fr:c x="9" y="1" w="4">
                                <xf:input id="tpl-plain-control" bind="tpl-plain-bind"/>
                            </fr:c>
                        </fr:grid>
                    </xbl:template>
                </xbl:binding>
            </xbl:xbl>
        </xh:head>
        <xh:body>
            <fr:view>
                <fr:body>
                    <fr:section id="section-1-section" bind="section-1-bind">
                        <fr:grid id="grid-1-grid">
                            <fr:c x="1" y="1" w="12">
                                <xf:input id="plain-input-control" bind="plain-input-bind"/>
                                <fr:iban id="iban-field-control" bind="iban-field-bind"/>
                                <fr:us-ein id="ein-field-control" bind="ein-field-bind"/>
                                {if (Version.isPE) <fr:typed-signature id="typed-sig-control" bind="typed-sig-bind"/> else NodeSeq.Empty}
                                <xf:secret id="secret-field-control" bind="secret-field-bind"/>
                                <fr:us-ssn id="ssn-field-control" bind="ssn-field-bind"><fr:encrypt/></fr:us-ssn>
                                <fr:hidden id="hidden-field-control" bind="hidden-field-bind"/>
                                {if (Version.isPE) <fr:handwritten-signature id="signature-field-control" bind="signature-field-bind"/> else NodeSeq.Empty}
                                <fr:wpaint id="wpaint-field-control" bind="wpaint-field-bind"/>
                                <fr:attachment id="single-attach-control" bind="single-attach-bind" class="fr-attachment"/>
                                <fr:attachment id="multi-attach-control" bind="multi-attach-bind" multiple="true" class="fr-attachment"/>
                                <fr:image-attachment id="image-attach-control" bind="image-attach-bind" class="fr-attachment"/>
                                <fr:audio-attachment id="audio-attach-control" bind="audio-attach-bind" class="fr-attachment"/>
                                <fr:video-attachment id="video-attach-control" bind="video-attach-bind" class="fr-attachment"/>
                                <fr:image id="static-image-control" bind="static-image-bind" class="fr-static-attachment"/>
                                <xf:upload id="raw-upload-control" bind="raw-upload-bind"/>
                                <xf:input id="binary-field-control" bind="binary-field-bind"/>
                                <xf:input id="encrypted-input-control" bind="encrypted-input-bind"><fr:encrypt/></xf:input>
                                <xf:input id="encrypted-class-input-control" bind="encrypted-class-input-bind" class="fr-encrypt"/>
                                <fr:iban id="encrypted-iban-control" bind="encrypted-iban-bind"><fr:encrypt/></fr:iban>
                                <acme:secret-pin id="custom-redacted-control" bind="custom-redacted-bind"/>
                                <xf:input id="control-opt-out-control" bind="control-opt-out-bind" fr:revision-history-values="false"/>
                                <xf:secret id="secret-opt-in-control" bind="secret-opt-in-bind" fr:revision-history-values="true"/>
                            </fr:c>
                        </fr:grid>
                        <fr:grid id="repeated-secrets-grid" bind="repeated-secrets-bind" repeat="content">
                            <fr:c x="1" y="1" w="12">
                                <xf:secret id="grid-secret-control" bind="grid-secret-bind"/>
                            </fr:c>
                        </fr:grid>
                    </fr:section>
                    <fr:section id="tpl-section-section" bind="tpl-section-bind">
                        <component:tpl/>
                    </fr:section>
                </fr:body>
            </fr:view>
        </xh:body>
    </xh:html>

  private val OlderData: NodeInfo =
    <form>
        <section-1>
            <plain-input>Alice</plain-input>
            <iban-field>DE89370400440532013000</iban-field>
            <ein-field>12-3456789</ein-field>
            {if (Version.isPE) <typed-sig>Alice Smith</typed-sig> else NodeSeq.Empty}
            <secret-field>old-password</secret-field>
            <ssn-field>123-45-6789</ssn-field>
            <hidden-field>token-1</hidden-field>
            {if (Version.isPE) <signature-field>data:image/png;base64,OLD</signature-field> else NodeSeq.Empty}
            <wpaint-field>
                <image filename="" mediatype="" size=""/>
                <annotation/>
            </wpaint-field>
            <single-attach filename="a.pdf" mediatype="application/pdf" size="10">/fr/service/persistence/crud/acme/test/data/1/old.bin</single-attach>
            <multi-attach/>
            <image-attach filename="a.png" mediatype="image/png" size="10">/fr/service/persistence/crud/acme/test/data/1/img1.bin</image-attach>
            <audio-attach filename="a.mp3" mediatype="audio/mpeg" size="10">/fr/service/persistence/crud/acme/test/data/1/aud1.bin</audio-attach>
            <video-attach filename="a.mp4" mediatype="video/mp4" size="10">/fr/service/persistence/crud/acme/test/data/1/vid1.bin</video-attach>
            <static-image filename="logo1.png" mediatype="image/png">/fr/service/persistence/crud/acme/test/form/logo1.bin</static-image>
            <raw-upload>/fr/service/persistence/crud/acme/test/data/1/up1.bin</raw-upload>
            <binary-field>AQID</binary-field>
            <encrypted-input>enc-old</encrypted-input>
            <encrypted-class-input>legacy-old</encrypted-class-input>
            <encrypted-iban>DE89370400440532013000</encrypted-iban>
            <custom-redacted>pin-1111</custom-redacted>
            <control-opt-out>private-old</control-opt-out>
            <secret-opt-in>opt-in-old</secret-opt-in>
            <repeated-secrets>
                <repeated-secrets-iteration>
                    <grid-secret>row1-old</grid-secret>
                </repeated-secrets-iteration>
                <repeated-secrets-iteration>
                    <grid-secret>row2-old</grid-secret>
                </repeated-secrets-iteration>
            </repeated-secrets>
        </section-1>
        <tpl-section>
            <tpl-secret>tpl-pw-old</tpl-secret>
            <tpl-ssn>111-11-1111</tpl-ssn>
            <tpl-plain>tpl-old</tpl-plain>
        </tpl-section>
    </form>

  private val NewerData: NodeInfo =
    <form>
        <section-1>
            <plain-input>Bob</plain-input>
            <iban-field>FR7630006000011234567890189</iban-field>
            <ein-field>98-7654321</ein-field>
            {if (Version.isPE) <typed-sig>Bob Jones</typed-sig> else NodeSeq.Empty}
            <secret-field>new-password</secret-field>
            <ssn-field>987-65-4321</ssn-field>
            <hidden-field>token-2</hidden-field>
            {if (Version.isPE) <signature-field>data:image/png;base64,NEW</signature-field> else NodeSeq.Empty}
            <wpaint-field>
                <image filename="bg.png" mediatype="image/png" size="50">/fr/service/persistence/crud/acme/test/data/1/bg.bin</image>
                <annotation>data:image/png;base64,ANNOTATED</annotation>
            </wpaint-field>
            <single-attach filename="b.pdf" mediatype="application/pdf" size="20">/fr/service/persistence/crud/acme/test/data/1/new.bin</single-attach>
            <multi-attach>
                <_ filename="x.pdf" mediatype="application/pdf" size="30">/fr/service/persistence/crud/acme/test/data/1/x.bin</_>
            </multi-attach>
            <image-attach filename="b.png" mediatype="image/png" size="20">/fr/service/persistence/crud/acme/test/data/1/img2.bin</image-attach>
            <audio-attach filename="b.mp3" mediatype="audio/mpeg" size="20">/fr/service/persistence/crud/acme/test/data/1/aud2.bin</audio-attach>
            <video-attach filename="b.mp4" mediatype="video/mp4" size="20">/fr/service/persistence/crud/acme/test/data/1/vid2.bin</video-attach>
            <static-image filename="logo2.png" mediatype="image/png">/fr/service/persistence/crud/acme/test/form/logo2.bin</static-image>
            <raw-upload>/fr/service/persistence/crud/acme/test/data/1/up2.bin</raw-upload>
            <binary-field>BAUG</binary-field>
            <encrypted-input>enc-new</encrypted-input>
            <encrypted-class-input>legacy-new</encrypted-class-input>
            <encrypted-iban>FR7630006000011234567890189</encrypted-iban>
            <custom-redacted>pin-2222</custom-redacted>
            <control-opt-out>private-new</control-opt-out>
            <secret-opt-in>opt-in-new</secret-opt-in>
            <repeated-secrets>
                <repeated-secrets-iteration>
                    <grid-secret>row1-new</grid-secret>
                </repeated-secrets-iteration>
                <repeated-secrets-iteration>
                    <grid-secret>row2-new</grid-secret>
                </repeated-secrets-iteration>
            </repeated-secrets>
        </section-1>
        <tpl-section>
            <tpl-secret>tpl-pw-new</tpl-secret>
            <tpl-ssn>222-22-2222</tpl-ssn>
            <tpl-plain>tpl-new</tpl-plain>
        </tpl-section>
    </form>

  private def serializeDiffs(showEncryptedValues: Boolean): NodeInfo = {
    val formOps          = new FormDefinitionWithSectionTemplatesOps(FormDef)
    val ctx              = formOps.topLevelCtx
    val resourceRootElem = (ctx.resourcesRootElem / "resource").head
    val formDefinition   =
      HistoryDiff.FormDefinition(
        formDefinition      = FormDef,
        metadataRootElem    = ctx.metadataRootElem,
        resourceRootElem    = resourceRootElem,
        selectedLang        = "en",
        formOps             = formOps,
        showEncryptedValues = showEncryptedValues
      )

    val diffsOpt =
      HistoryDiff.formDataDiffs(
        olderData      = MigratedDataWithStage(OlderData.rootElement, None),
        newerData      = MigratedDataWithStage(NewerData.rootElement, None),
        formDefinition = formDefinition
      )

    val (receiver, result) = StaticXPath.newTinyTreeReceiver
    implicit val r         = receiver
    withDocument {
      Diffs.serializeToSAX(
        diffsOpt             = diffsOpt,
        olderModifiedTime    = Instant.parse("2026-01-01T00:00:00Z"),
        newerModifiedTimeOpt = Some(Instant.parse("2026-01-02T00:00:00Z")),
        formDefinition       = formDefinition,
        truncationSizeOpt    = None
      )
    }
    result().rootElement
  }

  describe("HistoryDiff value redaction (#7356)") {

    it("omits <from> and <to> for confidential, graphical, attachment, hidden, binary, and encrypted controls by default") {
      val diffsElem = serializeDiffs(showEncryptedValues = false)
      val diffsByName =
        (diffsElem / "diff").map(d => (d.attValue("name"), d.attValueOpt("section-name")) -> d).toMap

      val expectedVisible: Map[(String, Option[String]), (String, String)] =
        Map(
          ("plain-input",   None)                -> ("Alice", "Bob"),
          ("iban-field",    None)                -> ("DE89370400440532013000", "FR7630006000011234567890189"),
          ("ein-field",     None)                -> ("12-3456789", "98-7654321"),
          ("secret-opt-in", None)                -> ("opt-in-old", "opt-in-new"),
          ("tpl-plain",     Some("tpl-section")) -> ("tpl-old", "tpl-new")
        ) ++ Version.isPE.list(("typed-sig", None) -> ("Alice Smith", "Bob Jones"))

      val expectedRedacted: List[(String, Option[String])] =
        List(
          ("secret-field",          None),
          ("ssn-field",             None),
          ("hidden-field",          None),
          ("wpaint-field",          None),
          ("single-attach",         None),
          ("multi-attach",          None),
          ("image-attach",          None),
          ("audio-attach",          None),
          ("video-attach",          None),
          ("static-image",          None),
          ("raw-upload",            None),
          ("binary-field",          None),
          ("encrypted-input",       None),
          ("encrypted-class-input", None),
          ("encrypted-iban",        None),
          ("custom-redacted",       None),
          ("control-opt-out",       None),
          ("grid-secret",           None),
          ("tpl-secret",            Some("tpl-section")),
          ("tpl-ssn",               Some("tpl-section"))
        ) ::: Version.isPE.list(("signature-field", None))

      for ((key, (expectedFrom, expectedTo)) <- expectedVisible) {
        val diff = diffsByName.getOrElse(key, fail(s"Missing diff for $key"))
        assert(diff.attValue("type") == "value-changed")
        assert((diff / "from").headOption.map(_.stringValue).contains(expectedFrom), s"Unexpected <from> for $key")
        assert((diff / "to"  ).headOption.map(_.stringValue).contains(expectedTo),   s"Unexpected <to> for $key")
      }

      for (key <- expectedRedacted) {
        val diff = diffsByName.getOrElse(key, fail(s"Missing diff for $key"))
        assert(diff.attValue("type") == "value-changed", s"Unexpected type for $key")
        assert((diff / "from").isEmpty, s"Expected <from> to be omitted for $key")
        assert((diff / "to"  ).isEmpty, s"Expected <to> to be omitted for $key")
      }

      // Repeated grid with 2 modified secret rows must be deduplicated into 1 diff element
      assert((diffsElem / "diff").count(_.attValue("name") == "grid-secret") == 1)
    }

    it("shows values for encrypted controls when showEncryptedValues is enabled, while still hiding inherently redacted controls like fr:us-ssn") {
      val diffsElem = serializeDiffs(showEncryptedValues = true)
      val diffsByName =
        (diffsElem / "diff").map(d => (d.attValue("name"), d.attValueOpt("section-name")) -> d).toMap

      val expectedNowVisible: Map[(String, Option[String]), (String, String)] = Map(
        ("encrypted-input",       None) -> ("enc-old", "enc-new"),
        ("encrypted-class-input", None) -> ("legacy-old", "legacy-new"),
        ("encrypted-iban",        None) -> ("DE89370400440532013000", "FR7630006000011234567890189")
      )

      for ((key, (expectedFrom, expectedTo)) <- expectedNowVisible) {
        val diff = diffsByName.getOrElse(key, fail(s"Missing diff for $key"))
        assert((diff / "from").headOption.map(_.stringValue).contains(expectedFrom), s"Expected <from> for $key")
        assert((diff / "to"  ).headOption.map(_.stringValue).contains(expectedTo),   s"Expected <to> for $key")
      }

      // `fr:us-ssn` has `<fr:encrypt/>` AND `fr:revision-history-values="false"` on its XBL binding, so it stays redacted
      val ssnDiff = diffsByName(("ssn-field", None))
      assert((ssnDiff / "from").isEmpty)
      assert((ssnDiff / "to"  ).isEmpty)
    }
  }
}
