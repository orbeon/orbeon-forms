package org.orbeon.oxf.xforms.state

import org.orbeon.oxf.externalcontext.ExternalContext
import org.orbeon.oxf.http.SessionExpiredException
import org.orbeon.oxf.util.IndentedLogger
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.xforms.{XFormsContainingDocument, XFormsProperties}

import java.util.concurrent.{ConcurrentHashMap, TimeUnit}
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.{Lock, ReentrantLock}
import scala.jdk.CollectionConverters.*


final case class InFlightDocumentInfo(
  uuid           : String,
  requestPath    : String,
  sequence       : Long,
  controlCount   : Int,
  estimatedBytes : Long
)

trait XFormsStateManagerTrait extends XFormsStateLifecycle {

  private final class InFlightEntry(
    val doc                  : XFormsContainingDocument,
    val initialRequestPath   : String,
    val initialSequence      : Long,
    val initialControlCount  : Int,
    val initialCachedBytesOpt: Option[Long],
    val lockOpt              : Option[ReentrantLock]
  ) {
    def toInfo: InFlightDocumentInfo =
      lockOpt match {
        case Some(lock) if lock.tryLock() =>
          try {
            InFlightDocumentInfo(
              uuid           = doc.uuid,
              requestPath    = Option(doc.getRequestPath).getOrElse(initialRequestPath),
              sequence       = doc.sequence,
              controlCount   = doc.liveControlCount,
              estimatedBytes = doc.estimatedMemoryBytes
            )
          } finally {
            lock.unlock()
          }
        case _ =>
          InFlightDocumentInfo(
            uuid           = doc.uuid,
            requestPath    = initialRequestPath,
            sequence       = initialSequence,
            controlCount   = initialControlCount,
            estimatedBytes =
              doc.cachedEstimatedMemoryBytesOpt
                .orElse(initialCachedBytesOpt)
                .getOrElse(2048L + initialControlCount.toLong * 516L)
          )
      }
  }

  private val activeLocksCounter = new AtomicInteger(0)
  private val inFlightDocuments  = new ConcurrentHashMap[String, InFlightEntry]()

  def activeDocumentLocksCount: Int = math.max(0, activeLocksCounter.get())

  def registerInFlightDocument(containingDocument: XFormsContainingDocument): Unit =
    if (! containingDocument.disableUpdates &&
        containingDocument.staticState.propertyMaybeAsExpression(XFormsProperties.NoUpdates).fold(_.toString != "true", _ => true)) {
      inFlightDocuments.put(
        containingDocument.uuid,
        new InFlightEntry(
          doc                   = containingDocument,
          initialRequestPath    = Option(containingDocument.getRequestPath).getOrElse(""),
          initialSequence       = containingDocument.sequence,
          initialControlCount   = containingDocument.liveControlCount,
          initialCachedBytesOpt = containingDocument.cachedEstimatedMemoryBytesOpt,
          lockOpt               = scala.util.Try(getDocumentLock(containingDocument.uuid)).toOption.flatten
        )
      )
    }

  def unregisterInFlightDocument(uuid: String): Unit =
    inFlightDocuments.remove(uuid)

  def inFlightDocumentsSnapshot: List[InFlightDocumentInfo] =
    inFlightDocuments.values().iterator().asScala.map(_.toInfo).toList

  // Require implementation
  def getDocumentLock(uuid: String): Option[ReentrantLock]
  def addDocumentToSession(uuid: String): Unit

  def cacheOrStore(
    containingDocument   : XFormsContainingDocument,
    isInitialState       : Boolean,
    disableDocumentCache : Boolean // for testing only
  )(implicit
    indentedLogger       : IndentedLogger
  ): Unit

  // Return the locked document lock. Must be called before `beforeUpdate()`.
  def acquireDocumentLock(uuid: String, timeout: Long): LockResponse =
    // Check that the session is associated with the requested UUID. This enforces the rule that an incoming request
    // for a given UUID must belong to the same session that created the document. If the session expires, the
    // key goes away as well, and the key won't be present. If we don't do this check, the XForms server might
    // handle requests for a given UUID within a separate session, therefore providing access to other sessions,
    // which is not desirable. Further, we now have a lock stored in the session.
    getDocumentLock(uuid ensuring (_ ne null)) match {
      case Some(lock) =>
        try {
          if (lock.tryLock(timeout, TimeUnit.MILLISECONDS)) {
            activeLocksCounter.incrementAndGet()
            LockResponse.Success(lock)
          } else if (timeout == 0L)
            LockResponse.Busy
          else
            LockResponse.Timeout
        } catch {
          case e: InterruptedException =>
            LockResponse.Failure(e)
        }
      case None =>
        LockResponse.Failure(SessionExpiredException("Unknown form document requested."))
    }

  // Release the given document lock. Must be called after afterUpdate() in a finally block.
  def releaseDocumentLock(lock: Lock): Unit = {
    activeLocksCounter.decrementAndGet()
    lock.unlock()
  }

  // Update the document's change sequence.
  def beforeUpdateResponse(containingDocument: XFormsContainingDocument, ignoreSequence: Boolean): Unit = {
    implicit val logger: IndentedLogger = containingDocument.getIndentedLogger("state")
    if (containingDocument.isDirtySinceLastRequest)
      debug("Document is dirty. Generating new dynamic state.")
    else
      debug("Document is not dirty. Keep existing dynamic state.")
    if (! ignoreSequence)
      containingDocument.incrementSequence()
  }

   /**
    * Called after the initial response is sent without error.
    *
    * Implementation: cache the document and/or store its initial state.
    */
  def afterInitialResponse(
    containingDocument   : XFormsContainingDocument,
    disableDocumentCache : Boolean
  )(implicit
    indentedLogger       : IndentedLogger
  ): Unit =
    if (! containingDocument.isNoUpdates) {
      addDocumentToSession(containingDocument.uuid)
      cacheOrStore(containingDocument, isInitialState = true, disableDocumentCache = disableDocumentCache)
    }

  // Cache the document and/or store its current state.
  def afterUpdateResponse(containingDocument: XFormsContainingDocument): Unit =
    containingDocument.afterUpdateResponse()

  /**
    * Called before an incoming update.
    *
    * If found in cache, document is removed from cache.
    *
    * @return document, either from cache or from state information
    */
  def beforeUpdate(parameters: RequestParameters, disableDocumentCache: Boolean): Option[XFormsContainingDocument] = {
    val docOpt =
      findOrRestoreDocument(
        parameters           = parameters,
        disableUpdates       = false,
        disableDocumentCache = disableDocumentCache
      )
    docOpt.foreach(registerInFlightDocument)
    docOpt
  }

  /**
    * Return the delay for the session heartbeat event.
    *
    * @return delay in ms, or -1 is not applicable
    */
  def getMaxInactiveIntervalMillis(containingDocument: XFormsContainingDocument, externalContext: ExternalContext): Long =
    if (containingDocument.staticState.isClientStateHandling)
      -1L
    else
      externalContext.getRequest.sessionOpt
        .map(_.getMaxInactiveInterval * 1000L)
        .getOrElse(-1L)

  // Ideally we wouldn't want to force session creation, but it's hard to implement the more elaborate expiration
  // strategy without session.
  protected val ForceSessionCreation = true
}
