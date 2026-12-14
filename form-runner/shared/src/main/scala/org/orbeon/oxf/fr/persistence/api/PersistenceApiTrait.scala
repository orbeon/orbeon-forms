package org.orbeon.oxf.fr.persistence.api

import cats.syntax.option.*
import org.orbeon.connection.{ConnectionResult, StreamedContent}
import org.orbeon.io.CharsetNames
import org.orbeon.oxf.externalcontext.ExternalContext.Request
import org.orbeon.oxf.externalcontext.{ExternalContext, RequestAdapter, SafeRequestContext, UrlRewriteMode}
import org.orbeon.oxf.fr.*
import org.orbeon.oxf.fr.FormRunner.{createFormDataBasePath, providerPropertyAsBoolean}
import org.orbeon.oxf.fr.FormRunnerParams.AppFormVersion
import org.orbeon.oxf.fr.FormRunnerPersistence.*
import org.orbeon.oxf.fr.Version.OrbeonFormDefinitionVersion
import org.orbeon.oxf.fr.permission.Operations
import org.orbeon.oxf.http.*
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.*
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.StaticXPath.DocumentNodeInfoType
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.saxon.om
import org.orbeon.scaxon.NodeInfoConversions
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.XFormsCrossPlatformSupport

import java.net.URI
import java.time.Instant
import java.util as ju
import scala.util.Try


// Provide a simple API to access the persistence layer from Scala
//
// This uses `Connection.connectNow()`, through `connectPersistence()`, which creates an internal `Connection`. This
// results eventually in calling a page flow and then `PersistenceProxyProcessor`. So there is overhead. Possibly
// `connectPersistence()` could call directly `PersistenceProxyProcessor` instead.
trait PersistenceApiTrait {

  val LastModifiedTimeParam = "last-modified-time"
  val ForceDeleteParam      = "force-delete"
  val PageSizeParam         = "page-size"
  val PageNumberParam       = "page-number"

  def isForceDelete(request: Request, alsoMatchHead: Boolean): Boolean =
    (request.getMethod == HttpMethod.DELETE || alsoMatchHead && request.getMethod == HttpMethod.HEAD) &&
      request.getFirstParamAsString(ForceDeleteParam).flatMap(_.trimAllToOpt).contains(true.toString)

  val SearchPageSize = 100

  case class DataDetails(
    createdTime       : Instant,
    createdBy         : Option[String],
    createdByGroupname: Option[String],
    modifiedTime      : Instant,
    lastModifiedBy    : Option[String],
    workflowStage     : Option[String],
    documentId        : String,
    isDraft           : Boolean,
    operations        : Option[Operations],
    details           : List[String],
  )

  case class SearchNeighbor(
    documentId: String,
    isDraft   : Boolean,
    operations: Option[Operations],
    position  : Int
  )

  case class SearchNeighbors(
    total          : Int,
    currentPosition: Option[Int],
    first          : Option[SearchNeighbor],
    previous       : Option[SearchNeighbor],
    next           : Option[SearchNeighbor],
    last           : Option[SearchNeighbor]
  )

  case class DistinctValues(
   controls      : Seq[Control],
   createdBy     : Seq[String],
   lastModifiedBy: Seq[String],
   workflowStage : Seq[String]
  )

  case class Control(path: String, distinctValues: Seq[String])

  case class DataHistoryDetails(

    total              : Int,
    minLastModifiedTime: Option[Instant],
    maxLastModifiedTime: Option[Instant],

    modifiedTime       : Instant,
    modifiedUsername   : Option[String],
    ownerUsername      : Option[String],
    ownerGroup         : Option[String],
    stage              : Option[String],
    isDeleted          : Boolean
  )

  private def documentsXmlTry(
    servicePath             : String,
    queryXml                : Array[Byte],
    searchVersion           : SearchVersion
  )(implicit
    logger                  : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Try[DocumentNodeInfoType] =
    ConnectionResult.tryWithSuccessConnection(
      connectPersistence(
        method             = HttpMethod.POST,
        pathQuery          = servicePath,
        requestBodyContent = StreamedContent.fromBytes(queryXml, ContentTypes.XmlContentType.some).some,
        formVersionOpt     = Right(searchVersion).some,
      ),
      closeOnSuccess = true
    ) { is =>
      XFormsCrossPlatformSupport.readTinyTree(
        XPath.GlobalConfiguration,
        is,
        servicePath,
        handleXInclude = false,
        handleLexical = false
      )
    }

  // Largely more time than needed for an internal request to come through
  private val DefaultTokenValidity = java.time.Duration.ofSeconds(20)

  def createInternalAdminUserTokenParam(
    isInternalAdminUser: Boolean
  )(implicit
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Option[(String, String)] =
    isInternalAdminUser
      .flatOption(
        createInternalAdminUserToken(coreCrossPlatformSupport.externalContext.getRequest.getRequestPath)
          .map(FormRunner.InternalAdminTokenParam -> _)
      )

  def createInternalAdminUserToken(requestPath: String): Option[String] = {

    // Only whitelisted callers can use this function
    requestPath match {
      case "/fr/admin"         =>
      case _                   => throw HttpStatusCodeException(StatusCode.Forbidden)
    }

    FormRunnerAdminToken.encryptToken(
      validity            = DefaultTokenValidity,
      isInternalAdminUser = true
    )
  }

  def search(
    appForm                 : AppForm,
    searchVersion           : SearchVersion,
    isInternalAdminUser     : Boolean,
    searchQueryOpt          : Option[DocumentNodeInfoType],
    returnDetails           : Boolean,
    firstPageOnly           : Boolean,
    pageSize                : Int = SearchPageSize
  )(implicit
    logger                  : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Iterator[DataDetails] = {

    debug(s"calling search for `$appForm`/`$searchVersion`")

    def readPage(pageNumber: Int): Try[DocumentNodeInfoType] = {

      debug(s"reading search page `$pageNumber`")

      val servicePathQuery =
        PathUtils.recombineQuery(
          s"/fr/service/persistence/search/${appForm.app}/${appForm.form}",
          createInternalAdminUserTokenParam(isInternalAdminUser).toList,
          overwrite = true
        )

      def fromIncomingSearchQuery: Option[Array[Byte]] =
        searchQueryOpt.map { searchQuery =>

          val searchElem = NodeInfoConversions.extractAsMutableDocument(searchQuery).rootElement

          XFormsAPI.setvalue(searchElem / "page-size", pageSize.toString)
          XFormsAPI.setvalue(searchElem / "page-number", pageNumber.toString)

          StaticXPath.tinyTreeToString(searchElem).getBytes(CharsetNames.Utf8)
        }

      def fromBasicSearchQuery: Array[Byte] =
        <search>
            <query/>
            <page-size>{pageSize}</page-size>
            <page-number>{pageNumber}</page-number>
        </search>.toString.getBytes(CharsetNames.Utf8)

      documentsXmlTry(servicePathQuery, fromIncomingSearchQuery.getOrElse(fromBasicSearchQuery), searchVersion)
    }

    def pageToDataDetails(page: DocumentNodeInfoType): (Iterator[DataDetails], Int, Int) =
      (
        (page.rootElement / "document").iterator map { documentElem =>
          DataDetails(
            createdTime        = Instant.parse(documentElem.attValue("created")),
            createdBy          = documentElem.attValueNonBlankOpt("created-by"),
            createdByGroupname = documentElem.attValueNonBlankOpt("created-by-groupname"),
            modifiedTime       = Instant.parse(documentElem.attValue("last-modified")),
            lastModifiedBy     = documentElem.attValueNonBlankOpt("last-modified-by"),
            workflowStage      = documentElem.attValueNonBlankOpt("workflow-stage"),
            documentId         = documentElem.attValue("name"),
            isDraft            = documentElem.attValue("draft") == "true",
            operations         = Operations.parseFromString(documentElem.attValue("operations")),
            details            = if (returnDetails) (documentElem / "details" / "detail").map(_.getStringValue).toList else Nil,
          )
        },
        page.rootElement.attValue("search-total").toInt,
        (page.rootElement / "document").size
      )

    callPagedService(firstPageOnly, pageNumber => readPage(pageNumber).map(pageToDataDetails))
  }

  def searchAround(
    appForm                 : AppForm,
    searchContext           : SummarySearchContext,
    around                  : SummarySearchContext.AroundDoc,
    fetchLast               : Boolean = false,
    isInternalAdminUser     : Boolean = false
  )(implicit
    logger                  : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Try[SearchNeighbors] = {

    val searchVersion = searchContext.searchVersion
    debug(s"calling searchAround for `$appForm`/`$searchVersion`, doc=`${around.documentId}` (draft=${around.isDraft})")

    val servicePathQuery =
      PathUtils.recombineQuery(
        s"/fr/service/persistence/search/${appForm.app}/${appForm.form}",
        createInternalAdminUserTokenParam(isInternalAdminUser).toList,
        overwrite = true
      )

    def fetchPage(pageNumber: Int, includeAround: Boolean): Try[DocumentNodeInfoType] =
      documentsXmlTry(
        servicePath   = servicePathQuery,
        queryXml      = searchContext.toSearchXmlBytes(if (includeAround) Some(around) else None, SearchPageSize, pageNumber),
        searchVersion = searchVersion
      )

    fetchPage(1, includeAround = true).flatMap { firstPage =>
      val root = firstPage.rootElement
      if (root.attValueOpt("around-document-supported").contains("true")) {
        scala.util.Success(parseAroundResponse(root))
      } else {
        findNeighborsInPagedResponses(
          firstPage     = firstPage,
          around        = around,
          fetchNextPage = pageNumber => fetchPage(pageNumber, includeAround = false),
          fetchLast     = fetchLast
        )
      }
    }
  }

  private def parseAroundResponse(root: om.NodeInfo): SearchNeighbors = {
    val total           = root.attValueNonBlankOpt("search-total").flatMap(_.toIntOption).getOrElse(0)
    val currentPosition = root.attValueNonBlankOpt("current-position").flatMap(_.toIntOption)

    def parseNeighbor(relation: String): Option[SearchNeighbor] =
      (root / "document")
        .find(_.attValueOpt("relation").contains(relation))
        .map { el =>
          SearchNeighbor(
            documentId = el.attValue("name"),
            isDraft    = el.attValue("draft") == "true",
            operations = Operations.parseFromString(el.attValue("operations")),
            position   = el.attValue("position").toInt
          )
        }

    SearchNeighbors(
      total           = total,
      currentPosition = currentPosition,
      first           = parseNeighbor("first"),
      previous        = parseNeighbor("previous"),
      next            = parseNeighbor("next"),
      last            = parseNeighbor("last")
    )
  }

  def findNeighborsInPagedResponses(
    firstPage    : DocumentNodeInfoType,
    around       : SummarySearchContext.AroundDoc,
    fetchNextPage: Int => Try[DocumentNodeInfoType],
    fetchLast    : Boolean = false
  ): Try[SearchNeighbors] = {
    val total = firstPage.rootElement.attValueNonBlankOpt("search-total").flatMap(_.toIntOption).getOrElse(0)
    if (total == 0) {
      scala.util.Success(SearchNeighbors(0, None, None, None, None, None))
    } else {
      val fallbackPrevPosOpt = around.fallbackPosition.map(fp => (fp - 1).min(total)).filter(_ >= 1)
      val fallbackNextPosOpt = around.fallbackPosition.filter(fp => fp >= 1 && fp <= total)

      var pageNumber           = 1
      var firstPageSize        = 0
      var currentPageTry       = scala.util.Success(firstPage): Try[DocumentNodeInfoType]
      var globalIndex          = 0
      var firstCandidateOpt    = Option.empty[SearchNeighbor]
      var lastCandidateOpt     = Option.empty[SearchNeighbor]
      var prevCandidate        = Option.empty[SearchNeighbor]
      var foundPosOpt          = Option.empty[Int]
      var foundPrevOpt         = Option.empty[SearchNeighbor]
      var foundNextOpt         = Option.empty[SearchNeighbor]
      var fallbackPrevOpt      = Option.empty[SearchNeighbor]
      var fallbackNextOpt      = Option.empty[SearchNeighbor]
      var done                 = false

      while (! done && currentPageTry.isSuccess) {
        val docs = (currentPageTry.get.rootElement / "document").toVector
        if (pageNumber == 1)
          firstPageSize = docs.size
        if (docs.isEmpty) {
          done = true
        } else {
          val iter = docs.iterator
          while (iter.hasNext && ! done) {
            val el = iter.next()
            globalIndex += 1
            val neighbor = SearchNeighbor(
              documentId = el.attValue("name"),
              isDraft    = el.attValue("draft") == "true",
              operations = Operations.parseFromString(el.attValue("operations")),
              position   = globalIndex
            )

            if (globalIndex == 1)
              firstCandidateOpt = Some(neighbor)
            if (globalIndex == total)
              lastCandidateOpt = Some(neighbor)

            if (fallbackPrevPosOpt.contains(globalIndex))
              fallbackPrevOpt = Some(neighbor)
            if (fallbackNextPosOpt.contains(globalIndex))
              fallbackNextOpt = Some(neighbor)

            if (foundPosOpt.isDefined) {
              foundNextOpt = Some(neighbor)
              done = true
            } else if (neighbor.documentId == around.documentId && neighbor.isDraft == around.isDraft) {
              foundPosOpt  = Some(globalIndex)
              foundPrevOpt = prevCandidate
              if (globalIndex >= total)
                done = true
            } else {
              prevCandidate = Some(neighbor)
            }
          }

          if (! done) {
            if (globalIndex >= total) {
              done = true
            } else {
              pageNumber += 1
              currentPageTry = fetchNextPage(pageNumber)
            }
          }
        }
      }

      currentPageTry.flatMap { _ =>
        val (prevOpt, nextOpt) =
          foundPosOpt match {
            case Some(_) => (foundPrevOpt, foundNextOpt)
            case None    => (fallbackPrevOpt, fallbackNextOpt)
          }

        val resolvedLastTry: Try[Option[SearchNeighbor]] =
          if (nextOpt.isEmpty) {
            scala.util.Success(None)
          } else if (lastCandidateOpt.isDefined || ! fetchLast || firstPageSize <= 0) {
            scala.util.Success(lastCandidateOpt)
          } else {
            val lastPageNum = ((total - 1) / firstPageSize) + 1
            fetchNextPage(lastPageNum).map { lastPageDoc =>
              (lastPageDoc.rootElement / "document").lastOption.map { el =>
                SearchNeighbor(
                  documentId = el.attValue("name"),
                  isDraft    = el.attValue("draft") == "true",
                  operations = Operations.parseFromString(el.attValue("operations")),
                  position   = total
                )
              }
            }
          }

        resolvedLastTry.map { resolvedLastOpt =>
          SearchNeighbors(
            total           = total,
            currentPosition = foundPosOpt,
            first           = prevOpt.flatMap(_ => firstCandidateOpt),
            previous        = prevOpt,
            next            = nextOpt,
            last            = resolvedLastOpt
          )
        }
      }
    }
  }

  def distinctValues(
    appForm                 : AppForm,
    searchVersion           : SearchVersion,
    controlPaths            : Seq[String]
  )(implicit
    logger                  : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): DistinctValues = {

    debug(s"calling distinct values for `$appForm`/`$searchVersion`")

    implicit val propertySet: PropertySet = coreCrossPlatformSupport.properties

    val provider = findProvider(appForm, FormOrData.Data).get

    if (providerPropertyAsBoolean(provider, "distinct", default  = false)) {
      val servicePath = s"/fr/service/persistence/distinct-values/${appForm.app}/${appForm.form}"

      // Ideally, we'd like to use the distinct values ADT, but we don't depend on it from here
      val CreatedBy      = "created-by"
      val LastModifiedBy = "last-modified-by"
      val WorkflowStage  = "workflow-stage"

      val metadataValues = Seq(CreatedBy, LastModifiedBy, WorkflowStage)

      val queryXml =
        <distinct-values>{
          controlPaths.map { controlPath =>
            <query path={controlPath}/>
          } ++
          metadataValues.map { metadata =>
            <query metadata={metadata}/>
          }
        }</distinct-values>

      val result = documentsXmlTry(servicePath, queryXml.toString.getBytes(CharsetNames.Utf8), searchVersion).get

      val controls = for {
        query <- result / * / "query"
        path  <- query.attValueOpt("path")
      } yield Control(
        path           = path,
        distinctValues = (query / "value").map(_.getStringValue)
      )

      val metadata = (for {
        query    <- result / * / "query"
        metadata <- query.attValueOpt("metadata")
        if metadataValues.contains(metadata)
      } yield metadata -> (query / "value").map(_.getStringValue)).toMap

      DistinctValues(
        controls       = controls,
        createdBy      = metadata.getOrElse(CreatedBy     , Seq.empty),
        lastModifiedBy = metadata.getOrElse(LastModifiedBy, Seq.empty),
        workflowStage  = metadata.getOrElse(WorkflowStage , Seq.empty))
    } else {
      // For providers that don't support distinct values, we return empty lists
      DistinctValues(
        controls       = Seq.empty,
        createdBy      = Seq.empty,
        lastModifiedBy = Seq.empty,
        workflowStage  = Seq.empty)
      }
  }

  def dataHistory(
    appForm              : AppForm,
    documentId           : String,
    attachmentFilenameOpt: Option[String],
    isInternalAdminUser  : Boolean,
    firstPageOnly        : Boolean
  )(implicit
    logger                  : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Iterator[DataHistoryDetails] = {

    debug(s"calling data history for `$appForm`/`$documentId`")

    val servicePathQuery =
      PathUtils.recombineQuery(
        s"/fr/service/persistence/history/${appForm.app}/${appForm.form}/$documentId${attachmentFilenameOpt.map(f => s"/$f").getOrElse("")}",
        createInternalAdminUserTokenParam(isInternalAdminUser).toList,
        overwrite = true
      )

    def readPage(pageNumber: Int): Try[DocumentNodeInfoType] = {

      debug(s"reading data history page `$pageNumber`")

      val servicePathParams =
        PathUtils.recombineQuery(
          servicePathQuery,
          List(
            PersistenceApi.PageSizeParam   -> SearchPageSize.toString,
            PersistenceApi.PageNumberParam -> pageNumber.toString
          )
        )

      val documentsXmlTry =
        ConnectionResult.tryWithSuccessConnection(
          connectPersistence(
            method         = HttpMethod.GET,
            pathQuery      = servicePathParams,
            formVersionOpt = None
          ),
          closeOnSuccess = true
        ) { is =>
          XFormsCrossPlatformSupport.readTinyTree(
            XPath.GlobalConfiguration,
            is,
            servicePathParams,
            handleXInclude = false,
            handleLexical  = false
          )
        }

      documentsXmlTry
    }

    def pageToDataDetails(page: DocumentNodeInfoType): (Iterator[DataHistoryDetails], Int, Int) = {

      val rootElem = page.rootElement

      val total        = rootElem.attValue("total").toInt
      val minLastModifiedTime = rootElem.attValue("min-last-modified-time").trimAllToOpt
      val maxLastModifiedTime = rootElem.attValue("max-last-modified-time").trimAllToOpt

      val currentTotal = (rootElem / "document").size

      (
        (page.rootElement / "document").iterator map { documentElem =>
          DataHistoryDetails(
            total               = total,
            minLastModifiedTime = minLastModifiedTime.map(Instant.parse),
            maxLastModifiedTime = maxLastModifiedTime.map(Instant.parse),
            modifiedTime        = Instant.parse(documentElem.attValue("modified-time")),
            modifiedUsername    = documentElem.attValueOpt("modified-username").flatMap(_.trimAllToOpt),
            ownerUsername       = documentElem.attValueOpt("owner-username").flatMap(_.trimAllToOpt),
            ownerGroup          = documentElem.attValueOpt("owner-group").flatMap(_.trimAllToOpt),
            stage               = documentElem.attValueOpt("stage").flatMap(_.trimAllToOpt),
            isDeleted           = documentElem.attValue("deleted") == true.toString,
          )
        },
        total,
        currentTotal
      )
    }

    callPagedService(firstPageOnly, pageNumber => readPage(pageNumber).map(pageToDataDetails))
  }

  def readFormData(
    appFormVersion     : AppFormVersion,
    documentId         : String,
    lastModifiedTime   : Option[Instant],
    isInternalAdminUser: Boolean,
  )(implicit
    logger                  : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Try[((Map[String, List[String]], DocumentNodeInfoType), String)] = {

    debug(s"reading form data for `$appFormVersion`/`$documentId`/`$lastModifiedTime`")

    val path = PathUtils.recombineQuery(
      FormRunner.createFormDataBasePath(appFormVersion._1.app, appFormVersion._1.form, isDraft = false, documentId) + DataXml,
      lastModifiedTime.toList.map(PersistenceApi.LastModifiedTimeParam -> _.toString) :::
      createInternalAdminUserTokenParam(isInternalAdminUser).toList,
      overwrite = true
    )

    readHeadersAndDocument(path, Some(Left(FormDefinitionVersion.Specific(appFormVersion._2)))).map(_ -> path)
  }

  def readDocumentFormVersion(
    appName         : String,
    formName        : String,
    documentId      : String,
    isDraft         : Boolean
  )(implicit
    logger                  : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Option[Int] = {
    val path = createFormDataBasePath(appName, formName, isDraft, documentId) + DataXml
    val headers = readHeaders(path, Map.empty)
    headers.get(Version.OrbeonFormDefinitionVersion).map(_.head).map(_.toInt)
  }

  // Retrieves a form definition from the persistence layer
  def readPublishedFormDefinition(
    appName  : String,
    formName : String,
    version  : FormDefinitionVersion
  )(implicit
    logger                  : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Try[((Map[String, List[String]], DocumentNodeInfoType), String)] = {

    debug(s"reading published form definition for `$appName`/`$formName`/`$version`")

    val path = FormRunner.createFormDefinitionBasePath(appName, formName) + FormXhtml

    readHeadersAndDocument(path, Some(Left(version))).map(_ -> path)
  }

  // xxx see todo below
  // TODO: This should return a `Try`. Right now it throws if the document cannot be read.
  // Retrieves from the persistence layer the metadata for a form, return an `Option[<form>]`
  def readFormMetadataOpt(
    appForm : AppForm,
    version : FormDefinitionVersion
  )(implicit
    logger                  : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): (Map[String, List[String]], Option[om.NodeInfo]) = {

    val formsDocTry =
      readHeadersAndDocument(
        FormRunner.createFormMetadataPathAndQuery(
          app         = appForm.app,
          form        = appForm.form,
          allVersions = version != FormDefinitionVersion.Latest,
          allForms    = true
        ),
        None
      )

    formsDocTry map { case (headers, formsDoc) =>
      val formElements = formsDoc / "forms" / "form"
      val formByVersion = version match {
        case FormDefinitionVersion.Specific(v) =>
          formElements.find(_.child("form-version").stringValue == v.toString)
        case FormDefinitionVersion.Latest =>
          None
      }

      headers -> formByVersion.orElse(formElements.headOption)
    }
  } .get

  def readFormsMetadataForAppForms(
    appForms                : collection.Seq[AppForm],
    allForms                : Boolean = true
  )(implicit
    logger                  : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Try[DocumentNodeInfoType] = {

    val distinctAppForms = appForms.distinct
    if (distinctAppForms.isEmpty) {
      Try(
        XFormsCrossPlatformSupport.stringToTinyTree(
          XPath.GlobalConfiguration,
          """<forms search-total="0"/>""",
          handleXInclude = false,
          handleLexical  = false
        )
      )
    } else {
      val searchElem =
        <search all-forms={allForms.toString}>{
          distinctAppForms.map(af => <app-form app={af.app} form={af.form}/>)
        }</search>

      val queryBytes  = searchElem.toString.getBytes(CharsetNames.Utf8)
      val servicePath = "/fr/service/persistence/form"

      ConnectionResult.tryWithSuccessConnection(
        connectPersistence(
          method             = HttpMethod.POST,
          pathQuery          = servicePath,
          requestBodyContent = StreamedContent.fromBytes(queryBytes, ContentTypes.XmlContentType.some).some,
          formVersionOpt     = None
        ),
        closeOnSuccess = true
      ) { is =>
        XFormsCrossPlatformSupport.readTinyTree(
          XPath.GlobalConfiguration,
          is,
          servicePath,
          handleXInclude = false,
          handleLexical  = false
        )
      }
    }
  }

  def doDelete(
    path                       : String,
    modifiedTimeOpt            : Option[Instant],
    forceDelete                : Boolean,
    isInternalAdminUser        : Boolean,
    requireLastModificationDate: Boolean
  )(implicit
    logger                  : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Option[Instant] = { // `None` indicates that the document was not found

    // xxx TODO: see what proxy will do wrt version and checking existence of previous doc

    val pathWithParams =
      PathUtils.recombineQuery(
        path,
        (forceDelete list (PersistenceApi.ForceDeleteParam -> true.toString)) :::
        createInternalAdminUserTokenParam(isInternalAdminUser).toList         :::
        modifiedTimeOpt.toList.map(modifiedTime => PersistenceApi.LastModifiedTimeParam -> modifiedTime.toString),
        // Overwrite last-modified-time parameter (might already exist if we got the URL from the history API)
        overwrite = true
      )

    val cxr =
      connectPersistence(
        method         = HttpMethod.DELETE,
        pathQuery      = pathWithParams,
        formVersionOpt = None // unneeded for `DELETE`
      )

    if (cxr.statusCode == StatusCode.NotFound) {
      cxr.close()
      None
    } else {
      val lastModificationDateOpt = ConnectionResult.tryWithSuccessConnection(cxr, closeOnSuccess = true) { _ =>
        headerFromRFC1123OrIso(cxr.headers, Headers.OrbeonLastModified, Headers.LastModified)
      }.get // can throw

      if (lastModificationDateOpt.isEmpty && requireLastModificationDate) {
        // require implementation to return modified date, unless we're force deleting
        throw HttpStatusCodeException(StatusCode.InternalServerError)
      }

      lastModificationDateOpt
    }
  }

  def headerFromRFC1123OrIso(
    headers          : Map[String, List[String]],
    isoHeaderName    : String,
    rfc1123HeaderName: String
  ): Option[Instant] =
    Headers.firstItemIgnoreCase(headers, isoHeaderName).map(Instant.parse)
      .orElse(DateHeaders.firstDateHeaderIgnoreCase(headers, rfc1123HeaderName).map(Instant.ofEpochMilli))

  // TODO: call proxy directly?
  // Works also for absolute URLs
  def connectPersistence(
    method            : HttpMethod,
    pathQuery         : String,
    formVersionOpt    : Option[Either[FormDefinitionVersion, SearchVersion]],
    requestBodyContent: Option[StreamedContent]   = None,
    customHeaders     : Map[String, List[String]] = Map.empty
  )(implicit
    logger                  : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): ConnectionResult = {

    implicit val ec: ExternalContext = coreCrossPlatformSupport.externalContext
    implicit val safeRequestCtx: SafeRequestContext = SafeRequestContext(ec)

    // Unneeded for persistence API, as this is called generally independently from a containing document
    implicit val resourceResolver: Option[ResourceResolver] = None

    val resolvedUri =
      URI.create(
        URLRewriterUtils.rewriteServiceURL(
          ec.getRequest,
          pathQuery,
          UrlRewriteMode.Absolute
        )
      )

    val versionHeaderValueOpt =
      formVersionOpt.flatMap {
        case Left(FormDefinitionVersion.Latest)      => None
        case Left(FormDefinitionVersion.Specific(v)) => Some(v.toString)
        case Right(v)                                => SearchVersion.toHeaderString(v)
      }

    val allHeaders =
      Connection.buildConnectionHeadersCapitalizedIfNeeded(
        url              = resolvedUri,
        hasCredentials   = false,
        customHeaders    = customHeaders ++ versionHeaderValueOpt.toList.map(v => OrbeonFormDefinitionVersion -> List(v)),
        headersToForward = Connection.headersToForwardFromProperty,
        cookiesToForward = Connection.cookiesToForwardFromProperty,
        getHeader        = Connection.getHeaderFromRequest(ec.getRequest)
      )

    Connection.connectNow(
      method      = method,
      url         = resolvedUri,
      credentials = None,
      content     = requestBodyContent,
      headers     = allHeaders,
      loadState   = true,
      saveState   = true,
      logBody     = false
    )
  }

  protected def makeOutgoingRequest(
    method : HttpMethod,
    headers: ju.Map[String, Array[String]],
    params : Iterable[(String, String)]
  ): Request =
    new RequestAdapter {
      override def getMethod: HttpMethod = method
      override def getHeaderValuesMap: ju.Map[String, Array[String]] = headers
      override def incomingCookies: Iterable[(String, String)] = Nil
      override def parameters: collection.Map[String, Array[AnyRef]] =
        params.map{ case (k, v) => k -> Array(v: AnyRef) }.toMap
    }

  // Reads a document forwarding headers. The URL is rewritten, and is expected to be like "/fr/…"
  private def readHeadersAndDocument(
    urlString               : String,
    formVersionOpt          : Option[Either[FormDefinitionVersion, SearchVersion]]
  )(implicit
    logger                  : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Try[(Map[String, List[String]], DocumentNodeInfoType)] =
    withDebug("reading document", List("url" -> urlString, "version" -> formVersionOpt.toString)) {

    val cxr =
      connectPersistence(
        method         = HttpMethod.GET,
        pathQuery      = urlString,
        formVersionOpt = formVersionOpt
      )

    // Libraries are typically not present. In that case, the persistence layer should return a 404 (thus the test
    // on status code),  but the MySQL persistence layer returns a [200 with an empty body][1] (thus a body is
    // required).
    //   [1]: https://github.com/orbeon/orbeon-forms/issues/771
    ConnectionResult.tryWithSuccessConnection(cxr, closeOnSuccess = true) { is =>
      (
        cxr.headers,
        XFormsCrossPlatformSupport.readTinyTree(
          XPath.GlobalConfiguration,
          is,
          urlString,
          handleXInclude = true, // do process XInclude, so Form Builder's model gets included
          handleLexical  = false
        )
      )
    }
  }

  private def readHeaders(
    urlString    : String,
    customHeaders: Map[String, List[String]]
  )(implicit
    logger                  : IndentedLogger,
    coreCrossPlatformSupport: CoreCrossPlatformSupportTrait
  ): Map[String, List[String]] =
    connectPersistence(
     method         = HttpMethod.HEAD,
     pathQuery      = urlString,
     formVersionOpt = None,
     customHeaders  = customHeaders
    ).headers

  private def callPagedService[R](
    firstPageOnly: Boolean,
    readPage     : Int => Try[(Iterator[R], Int, Int)]
  )(implicit
    logger  : IndentedLogger
  ): Iterator[R] = {

    var searchTotal: Option[Int] = None
    var currentPage  = 1
    var currentCount = 0

    Iterator.continually[Option[Iterator[R]]]({
      searchTotal.isEmpty || searchTotal.exists(currentCount < _) flatOption {
        val (it, total, count) = readPage(currentPage).get// can throw
        count > 0 option {
          if (searchTotal.isEmpty) {
            debug(s"search total is `$total`")
            searchTotal = total.some
          }
          // If firstPageOnly, always fetch the first page. This is used for purging. In that case, the first page will
          // always contain the next batch of entries to purge.
          if (! firstPageOnly) {
            currentPage += 1
          }
          currentCount += count
          it
        }
      }
    }).takeWhile(_.isDefined).flatten.flatten
  }
}
