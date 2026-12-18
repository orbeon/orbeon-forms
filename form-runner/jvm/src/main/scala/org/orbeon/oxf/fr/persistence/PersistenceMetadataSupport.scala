package org.orbeon.oxf.fr.persistence

import cats.Eval
import org.orbeon.oxf.cache.{CacheApi, CacheSupport}
import org.orbeon.oxf.fr.*
import org.orbeon.oxf.fr.FormRunnerParams.AppFormVersion
import org.orbeon.oxf.fr.FormRunnerPersistence.PersistenceProxyPropertyPrefix
import org.orbeon.oxf.fr.permission.{Operation, Permission, Permissions, PermissionsXML, SpecificOperations}
import org.orbeon.oxf.fr.persistence.api.PersistenceApi
import org.orbeon.oxf.fr.persistence.proxy.FieldEncryption
import org.orbeon.oxf.fr.persistence.relational.{FormStorageDetails, IndexedDatatype}
import org.orbeon.oxf.fr.persistence.relational.index.Index
import org.orbeon.oxf.properties.{Properties, PropertySet}
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.StaticXPath.DocumentNodeInfoType
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.TryUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, IndentedLogger}
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.SimplePath.*

import scala.util.{Success, Try}


// This handles query the persistence layer for various metadata, including:
//
// - controls to encrypt
// - controls to index
// - querying the form version
//
// To increase performance, especially when writing to the persistence layer, we cache the results of these queries with
// a configurable time-to-live.
//
object PersistenceMetadataSupport {

  private def cacheEnabled = {
    val ps = Properties.instance.getPropertySet
    ps.getBooleanOpt(s"$PersistenceProxyPropertyPrefix.form-metadata-cache.enable") match {
      case Some(false) => false
      case _           => ! ps.getBooleanOpt(s"$PersistenceProxyPropertyPrefix.form-definition-cache.enable").contains(false)
    }
  }

  // Use `lazy val`s so we get an exception other than `ExceptionInInitializerError`
  private lazy val formDefinitionCache =
    cacheEnabled option CacheSupport.getOrElseThrow("fr.cache.form-metadata", store = false)

  private type CacheKey            = (String, String, Int)         // app/form/version
  private type PermissionsCacheKey = (String, String, Int, String) // app/form/version/"permissions"

  import Private.*

  // When publishing a form, we need to invalidate the caches. This doesn't cover cases where form definitions are
  // updated directly in the database, but it's the most frequent case.
  def maybeInvalidateCachesFor(appFormVersion: AppFormVersion)(implicit indentedLogger: IndentedLogger): Unit = {

    val cacheKey      : CacheKey            = (appFormVersion._1.app, appFormVersion._1.form, appFormVersion._2)
    val permissionsKey: PermissionsCacheKey = (appFormVersion._1.app, appFormVersion._1.form, appFormVersion._2, "permissions")

    def log(cache: CacheApi, key: Any)(removed: Boolean): Unit =
      if (removed)
        debug(s"removed entry from cache `${cache.getName}` for `$key`")

    formDefinitionCache.foreach { cache =>
      cache.remove(cacheKey).kestrel(log(cache, cacheKey))
      cache.remove(permissionsKey).kestrel(log(cache, permissionsKey))
    }
  }

  def readPublishedFormStorageDetails(
    appForm       : AppForm,
    version       : FormDefinitionVersion
  )(implicit
    indentedLogger: IndentedLogger,
    propertySet   : PropertySet
  ): Try[FormStorageDetails] =
    if (appForm == AppForm.FormConfiguration)
      Success(
        FormStorageDetails(
          encryptedControlsPaths = Eval.now(Nil),
          indexedControlsXPaths  = Eval.now(Map.empty),
          maskedInputMasksByPath = Eval.now(Map.empty),
          isSingleton            = true
        )
      )
    else
      readMaybeFromCache(appForm, version, formDefinitionCache, forceStore = false) {
        implicit val coreCrossPlatformSupport: CoreCrossPlatformSupport.type = CoreCrossPlatformSupport
        withDebug("reading published form for storage details") {
          PersistenceApi.readPublishedFormDefinition(appForm.app, appForm.form, version) map { case ((_, formDefinitionDoc), _) =>
            buildPublishedFormStorageDetails(formDefinitionDoc, appForm)
          }
        }
      }

  def updatePublishedFormStorageDetailsCache(
    appForm           : AppForm,
    version           : FormDefinitionVersion,
    formStorageDetails: FormStorageDetails
  )(implicit
    indentedLogger   : IndentedLogger
  ): Try[FormStorageDetails] = {
    version match {
      case FormDefinitionVersion.Specific(versionNumber) =>
        val permissionsKey: PermissionsCacheKey = (appForm.app, appForm.form, versionNumber, "permissions")
        formDefinitionCache.foreach(_.remove(permissionsKey))
      case FormDefinitionVersion.Latest =>
    }
    readMaybeFromCache(appForm, version, formDefinitionCache, forceStore = true) { // never get from cache but always read and store if possible
      withDebug("update published form storage details") {
        Try(formStorageDetails)
      }
    }
  }

  def buildPublishedFormStorageDetails(
    formDefinitionDoc: DocumentNodeInfoType,
    appForm          : AppForm,
  )(implicit
    indentedLogger   : IndentedLogger,
    propertySet      : PropertySet
  ): FormStorageDetails = {

    val formIsSingleton = {
      def singletonFromFormDefinition: Option[Boolean] =
        new InDocFormRunnerDocContext(formDefinitionDoc).metadataRootElemOpt
          .flatMap(_.firstChildOpt("singleton"))
          .map(_.stringValue == "true")
      def singletonFromProperty: Boolean =
        propertySet.getBoolean(
          name    = s"oxf.fr.detail.singleton.enabled.${appForm.app}.${appForm.form}",
          default = false
        )
      singletonFromFormDefinition
        .getOrElse(singletonFromProperty)
    }

    FormStorageDetails(
      encryptedControlsPaths = Eval.later(FieldEncryption.getControlsToEncrypt(formDefinitionDoc, appForm).map(_.path)),
      indexedControlsXPaths  = Eval.later(Index.searchableValues(
        formDefinitionDoc,
        appForm,
        // We only need the controls XPaths, no need to specify the version (used to call the distinct values API)
        searchVersionOpt = None,
        FormRunnerPersistence.providerDataFormatVersionOrThrow(appForm)
      ).controls.view.map(c => c.xpath -> IndexedDatatype.fromXsType(c.xsType)).toMap),
      maskedInputMasksByPath = Eval.later {
        val defaultMaskOpt =
          propertySet.getNonBlankString(s"oxf.xforms.xbl.fr.masked-input.mask.${appForm.app}.${appForm.form}")
        implicit val ctx: FormRunnerDocContext = new InDocFormRunnerDocContext(formDefinitionDoc)
        FormRunner.searchControlsInFormByControlPredicateWithSectionTemplate(
          controlPredicate  = elem => elem.localname == "masked-input" && elem.namespaceURI == XMLNames.FR,
          dataFormatVersion = FormRunnerPersistence.providerDataFormatVersionOrThrow(appForm)
        ).flatMap { case (cbphr, _) =>
          cbphr.control.attValueOpt("mask").flatMap(_.trimAllToOpt).orElse(defaultMaskOpt).map { mask =>
            cbphr.path.map(_.value).mkString("/") -> mask
          }
        }.toMap
      },
      isSingleton = formIsSingleton
    )
  }

  def readLatestVersion(appForm: AppForm)(implicit indentedLogger: IndentedLogger): Option[Int] =
    if (appForm == AppForm.FormConfiguration) {
      Some(1)
    } else {
      implicit val coreCrossPlatformSupport: CoreCrossPlatformSupport.type = CoreCrossPlatformSupport

      PersistenceApi.readFormMetadataOpt(appForm, FormDefinitionVersion.Latest)._2
        .flatMap(_.firstChildOpt(Names.FormVersion))
        .map(_.getStringValue.toInt)
    }

  def isInternalAdminUser(requestParam: String => Option[String]): Boolean =
    requestParam(FormRunner.InternalAdminTokenParam)
      .exists(param =>
        FormRunnerAdminToken.decryptTokenPayloadCheckExpiration((), param)
          .getOrElse(throw new IllegalArgumentException)
      )

  def readFormPermissionsMaybeWithAdminSupport(
    isInternalAdminUser: Boolean,
    appForm            : AppForm,
    version            : FormDefinitionVersion
  )(implicit
    indentedLogger     : IndentedLogger
  ): Permissions =
    (
      if (isInternalAdminUser)
        Permissions.Defined(List(Permission(Nil, SpecificOperations(Set(Operation.Read, Operation.Delete)))))
      else
        readFormPermissionsCached(appForm, version) match {
          case Some(perms) =>
            perms
          case None =>
            FormRunner.permissionsFromElemOrProperties(
              None,
              appForm,
              propertyProfileOpt = None /* TODO: from cached form definition metadata */
            )
        }
    ) |!>
      (formPermissions => debug("CRUD: form permissions", List("permissions" -> formPermissions.toString)))

  private def readFormPermissionsCached(appForm: AppForm, version: FormDefinitionVersion)(implicit indentedLogger: IndentedLogger): Option[Permissions] =
    if (appForm == AppForm.FormConfiguration) {
      None
    } else {
      def readFromPersistence: Option[Permissions] =
        readFormPermissions(appForm, version).map(elem => PermissionsXML.parse(Some(elem)))

      (version, formDefinitionCache) match {
        case (FormDefinitionVersion.Specific(versionNumber), Some(cache)) =>
          val key: PermissionsCacheKey = (appForm.app, appForm.form, versionNumber, "permissions")
          cache.get(key) match {
            case Some(cached) =>
              debug(s"found form permissions in cache `${cache.getName}` for `$key`")
              cached.asInstanceOf[Option[Permissions]]
            case None =>
              debug(s"did not find form permissions in cache `${cache.getName}` for `$key`")
              val permsOpt = readFromPersistence
              cache.put(key, permsOpt)
              permsOpt
          }
        case _ =>
          readFromPersistence
      }
    }

  private def readFormPermissions(appForm: AppForm, version: FormDefinitionVersion)(implicit indentedLogger: IndentedLogger): Option[NodeInfo] =
    if (appForm == AppForm.FormConfiguration) {
      None
    } else {
      implicit val coreCrossPlatformSupport: CoreCrossPlatformSupport.type = CoreCrossPlatformSupport
      PersistenceApi.readFormMetadataOpt(appForm, version)
        ._2
        .flatMap(_.firstChildOpt(Names.Permissions))
    }

  // The persistence proxy should pre-process and post-process the information, see:
  // https://github.com/orbeon/orbeon-forms/issues/5741
  // Used by search/distinct values only
  def getEffectiveFormVersionForSearchMaybeCallApi(
    appForm        : AppForm,
    incomingVersion: SearchVersion
  )(implicit
    indentedLogger : IndentedLogger
  ): FormDefinitionVersion =
    incomingVersion match {
      case SearchVersion.Unspecified  => PersistenceMetadataSupport.readLatestVersion(appForm).map(FormDefinitionVersion.Specific.apply).getOrElse(FormDefinitionVersion.Latest)
      case SearchVersion.All          => FormDefinitionVersion.Latest
      case SearchVersion.Specific(v)  => FormDefinitionVersion.Specific(v)
    }

  private object Private {

    def readMaybeFromCache[T <: Serializable](
      appForm   : AppForm,
      version   : FormDefinitionVersion,
      cacheOpt  : Option[CacheApi],
      forceStore: Boolean
    )(
      read      : => Try[T]
    )(implicit
      indentedLogger: IndentedLogger
    ): Try[T] =
      (version, cacheOpt) match {
        case (_, None) =>
          debug(s"cache is disabled, reading directly")
          read
        case (FormDefinitionVersion.Latest, Some(cache)) =>
          // We don't know the version number, so we can't try the cache. We could check the resulting version number
          // returned from headers and cache the document afterwards. Unclear if it helps.
          debug(s"version is `Latest`, not using cache `${cache.getName}`")
          read
        case (FormDefinitionVersion.Specific(versionNumber), Some(cache)) =>

          val cacheKey: CacheKey = (appForm.app, appForm.form, versionNumber)

          if (forceStore) {
            debug(s"skipping reading cache for `$cacheKey` from `${cache.getName}`, reading and updating cache")
            read |!> (t => cache.put(cacheKey, t))
          } else {
            cache.get(cacheKey) match {
              case Some(cacheElem) =>
                debug(s"got elem from cache for `$cacheKey` from `${cache.getName}`")
                Success(cacheElem.asInstanceOf[T])
              case None =>
                debug(s"did not get elem from cache for `$cacheKey` from `${cache.getName}`, reading and updating cache")
                read |!> (t => cache.put(cacheKey, t))
            }
          }
      }
  }
}
