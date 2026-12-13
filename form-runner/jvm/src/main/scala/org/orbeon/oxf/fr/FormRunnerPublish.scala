/**
  * Copyright (C) 2017 Orbeon, Inc.
  *
  * This program is free software; you can redistribute it and/or modify it under the terms of the
  * GNU Lesser General Public License as published by the Free Software Foundation; either version
  *  2.1 of the License, or (at your option) any later version.
  *
  * This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
  * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
  * See the GNU Lesser General Public License for more details.
  *
  * The full text of the license is available at http://www.gnu.org/copyleft/lesser.html
  */
package org.orbeon.oxf.fr

import cats.syntax.option.*
import org.orbeon.connection.ConnectionContextSupport
import org.orbeon.connection.ConnectionContextSupport.ConnectionContexts
import org.orbeon.dom.Element
import org.orbeon.dom.saxon.NodeWrapper
import org.orbeon.oxf.externalcontext.SafeRequestContext
import org.orbeon.oxf.fr.FormRunner.*
import org.orbeon.oxf.fr.FormRunnerPersistence.FormXhtml
import org.orbeon.oxf.fr.library.FRComponentParamSupport
import org.orbeon.oxf.fr.persistence.api.PersistenceApi
import org.orbeon.oxf.util.*
import org.orbeon.oxf.util.CoreCrossPlatformSupport.runtime
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.PathUtils.*
import org.orbeon.oxf.util.StaticXPath.DocumentNodeInfoType
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.XFormsContainingDocument
import org.orbeon.oxf.xforms.action.XFormsAPI.inScopeContainingDocument
import org.orbeon.oxf.xml.SaxonUtils
import org.orbeon.saxon.MapFunctions
import org.orbeon.saxon.om.{Item, NodeInfo, ValueRepresentation}
import org.orbeon.saxon.value.AtomicValue
import org.orbeon.scaxon.Implicits.*
import org.orbeon.scaxon.SimplePath.*

import scala.concurrent.Await
import scala.concurrent.duration.Duration
import scala.util.{Failure, Success}


trait FormRunnerPublish {

  //@XPathFunction
  def publish(
    xhtml             : NodeInfo,
    toBaseURI         : String,
    app               : String,
    form              : String,
    documentIdOrEmpty : String,
    username          : String,
    password          : String,
    forceAttachments  : Boolean,
    formVersion       : String // `Option["next" | Int]`
  ): Item =
    publish(
      xhtml                 = xhtml,
      toBaseURI             = toBaseURI,
      app                   = app,
      form                  = form,
      documentIdOrEmpty     = documentIdOrEmpty,
      username              = username,
      password              = password,
      forceAttachments      = forceAttachments,
      formVersion           = formVersion,
      upgradeFormDefinition = true
    )

  //@XPathFunction
  def publish(
    xhtml                : NodeInfo,
    toBaseURI            : String,
    app                  : String,
    form                 : String,
    documentIdOrEmpty    : String,
    username             : String,
    password             : String,
    forceAttachments     : Boolean,
    formVersion          : String, // `Option["next" | Int]`
    upgradeFormDefinition: Boolean
  ): Item = {

    val documentIdOpt = documentIdOrEmpty.trimAllToOpt

    val dstFormVersionTrimmedOpt = formVersion.trimAllToOpt
    val dstFormVersion           = Version(None, None, dstFormVersionTrimmedOpt)

    val fromBasePathWithVersionOpt =
      documentIdOpt match {
        case Some(documentId) =>
          (createFormDataBasePath(AppForm.FormBuilder.app, AppForm.FormBuilder.form, isDraft = false, documentId), 1).some
        case None           =>
          dstFormVersion match {
            case Version.Unspecified | Version.Next => None
            case Version.Specific(version)          => (createFormDefinitionBasePath(app, form), version).some
            case Version.ForDocument(_, _)          => throw new IllegalStateException
          }
      }

    // `xhtml` must always be a form definition and must have form metadata
    val frDocCtx: FormRunnerDocContext = new InDocFormRunnerDocContext(xhtml.rootElement)

    val (globalLibraryVersionOpt, specialLibraryVersionOpt, appLibraryVersionOpt) =
      FRComponentParamSupport.findLibraryVersions(frDocCtx.metadataRootElem)

    val globalLibraryVersion  = globalLibraryVersionOpt .getOrElse(1)
    val specialLibraryVersion = specialLibraryVersionOpt.getOrElse(1)
    val appLibraryVersion     = appLibraryVersionOpt    .getOrElse(1)

    val basePathsWithVersions =
      fromBasePathWithVersionOpt.toList ::: List(
        (FormRunner.createFormDefinitionBasePath(Names.GlobalLibraryAppName,  Names.LibraryFormName), globalLibraryVersion),
        (FormRunner.createFormDefinitionBasePath(Names.SpecialLibraryAppName, Names.LibraryFormName), specialLibraryVersion),
        (FormRunner.createFormDefinitionBasePath(app,                         Names.LibraryFormName), appLibraryVersion),
      )

    implicit val coreCrossPlatformSupport: CoreCrossPlatformSupportTrait                      = CoreCrossPlatformSupport
    implicit val safeRequestCtx          : SafeRequestContext                                 = SafeRequestContext(CoreCrossPlatformSupport.externalContext)
    implicit val connectionCtx           : ConnectionContexts                                 = ConnectionContextSupport.findContext(Map.empty)
    implicit val xfcd                    : XFormsContainingDocument                           = inScopeContainingDocument
    implicit val indentedLogger          : IndentedLogger                                     = xfcd.getIndentedLogger("form-builder")

    // When upgrading/inlining section templates, record each used library's current `<content-hash>` as a
    // `@content-hash` attribute on `<metadata><library-versions>/*` so same-version library republishes can be detected.
    // When `upgradeFormDefinition == false` (e.g. Admin availability toggle), preserve existing attributes untouched.
    val usedLibraryHashesByScope: Map[String, (Int, String)] =
      if (upgradeFormDefinition) {
        val usedLibraryApps: Set[String] =
          (xhtml.rootElement / XMLNames.XHHeadTest / XMLNames.XBLXBLTest / XMLNames.XBLBindingTest)
            .filter(b => b.attClasses("fr-section-component") && b.hasAtt("element"))
            .flatMap(b => findAppFromSectionTemplateUri(bindingFirstURIQualifiedName(b).uri))
            .toSet

        if (usedLibraryApps.isEmpty) {
          Map.empty
        } else {
          val libAppForms = usedLibraryApps.toSeq.map(AppForm(_, Names.LibraryFormName))
          PersistenceApi.readFormsMetadataForAppForms(libAppForms, allForms = true) match {
            case Success(formsDoc) =>
              val hashesByAppAndVersion: Map[(String, Int), String] =
                (for {
                  formElem <- (formsDoc.rootElement / "form").toList
                  libApp   <- (formElem / "application-name").stringValue.trimAllToOpt
                  libForm  <- (formElem / "form-name")       .stringValue.trimAllToOpt
                  if libForm == Names.LibraryFormName
                  ver      = (formElem / "form-version").stringValue.trimAllToOpt.flatMap(_.toIntOption).getOrElse(1)
                  hash     <- (formElem / FormDefinitionHash.ContentHashElementName).stringValue.trimAllToOpt
                } yield (libApp, ver) -> hash).toMap

              usedLibraryApps.flatMap { libApp =>
                val scope  = elemNameForSectionTemplateApp(libApp)
                val libVer =
                  scope match {
                    case Names.GlobalLibraryVersionElemName => globalLibraryVersion
                    case Names.OrbeonLibraryVersionElemName => specialLibraryVersion
                    case _                                  => appLibraryVersion
                  }
                hashesByAppAndVersion.get((libApp, libVer)).map(hash => scope -> (libVer, hash))
              }.toMap

            case Failure(t) =>
              warn(s"error reading section library metadata while publishing $app/$form: ${t.getMessage}")
              Map.empty
          }
        }
      } else {
        Map.empty
      }

    def updateUsedLibraryHashes(preparedDoc: DocumentNodeInfoType): Unit =
      if (upgradeFormDefinition) {
        for {
          metadataNode <- FormRunner.metadataInstanceRootOpt(preparedDoc)
          nodeWrapper  <- metadataNode match { case nw: NodeWrapper => Some(nw); case _ => None }
          metadataElem <- nodeWrapper.getUnderlyingNode match { case e: Element => Some(e); case _ => None }
        } locally {
          // Strip stale `@content-hash` attributes from existing `<library-versions>/*` children first
          Option(metadataElem.element(Names.LibraryVersionsElemName)).foreach { libVersionsElem =>
            libVersionsElem.elements.foreach { childElem =>
              Option(childElem.attribute(FormDefinitionHash.ContentHashElementName)).foreach(childElem.remove)
            }
          }

          if (usedLibraryHashesByScope.nonEmpty) {
            val libVersionsElem =
              Option(metadataElem.element(Names.LibraryVersionsElemName))
                .getOrElse(metadataElem.addElement(Names.LibraryVersionsElemName))

            usedLibraryHashesByScope.toList.sortBy(_._1).foreach { case (scope, (libVer, libHash)) =>
              val scopeElem =
                Option(libVersionsElem.element(scope)).getOrElse {
                  val created = libVersionsElem.addElement(scope)
                  created.setText(libVer.toString)
                  created
                }
              scopeElem.addAttribute(FormDefinitionHash.ContentHashElementName, libHash)
            }
          }
        }
      }

    val putWithAttachmentsResult = {
      Await.result(
        putWithAttachments(
          liveData          = xhtml.root,
          migrate           = Option.when(upgradeFormDefinition)(FormDefinitionWhitespace.stripWhitespace(_, stripComments = true)),
          toBaseURI         = toBaseURI,
          fromBasePaths     = basePathsWithVersions,
          toBasePath        = createFormDefinitionBasePath(app, form),
          filename          = FormXhtml,
          commonQueryString = documentIdOpt map (documentId => encodeSimpleQuery(List("document" -> documentId))) getOrElse "",
          forceAttachments  = forceAttachments,
          username          = username.trimAllToOpt,
          password          = password.trimAllToOpt,
          formVersion       = dstFormVersionTrimmedOpt,
          workflowStage     = None,
          beforeSave        = updateUsedLibraryHashes
        ).unsafeToFuture(),
        Duration.Inf
      )
    }

    // Update, in this thread, the attachment paths
    updateAttachments(xhtml.root, putWithAttachmentsResult.savedAttachments, setTmpFileAtt = false)

    // Update the response instance, optionally used by the publish dialog
    setCreateUpdateResponse(putWithAttachmentsResult.stringOpt.getOrElse(""))

    MapFunctions.createValue(
      Map[AtomicValue, ValueRepresentation](
        (SaxonUtils.fixStringValue("published-attachments"), putWithAttachmentsResult.savedAttachments.size),
        (SaxonUtils.fixStringValue("published-version"),     putWithAttachmentsResult.versionOpt.getOrElse(1): Int)
      )
    )
  }
}
