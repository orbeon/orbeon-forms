/**
 * Copyright (C) 2013 Orbeon, Inc.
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
package org.orbeon.oxf.fr.process

import cats.effect.IO
import org.orbeon.oxf.fr.process.ProcessInterpreter.*
import org.orbeon.oxf.fr.process.ProcessParser.*
import org.orbeon.oxf.fr.process.TestProcessInterpreter.ConstantProcessId
import org.orbeon.oxf.fr.{FormRunner, FormRunnerSupport, Names}
import org.orbeon.oxf.http.{HttpStatusCodeException, StatusCode}
import org.orbeon.oxf.test.{DocumentTestBase, ResourceManagerSupport, XFormsSupport, XMLSupport}
import org.orbeon.oxf.util.CoreCrossPlatformSupport.{executionContext, runtime}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{FunctionContext, IndentedLogger, LoggerFactory}
import org.orbeon.oxf.xforms.XFormsContainingDocument
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.oxf.xforms.event.events.{ErrorType, XFormsSubmitErrorEvent}
import org.orbeon.oxf.xforms.library.XFormsFunctionLibrary
import org.orbeon.saxon.functions.FunctionLibrary
import org.orbeon.saxon.om.{Item, NodeInfo}
import org.orbeon.saxon.value.BooleanValue
import org.orbeon.scaxon.NodeConversions.{elemToDocumentInfo, nodeInfoToElem}
import org.orbeon.scaxon.SimplePath.*
import org.parboiled2.ParseError
import org.scalatest.funspec.AnyFunSpecLike

import java.time.Instant
import java.util.concurrent.ConcurrentLinkedQueue
import scala.collection.mutable
import scala.concurrent.duration.Duration
import scala.concurrent.{Await, Future, Promise}
import scala.util.{Failure, Success, Try}


object TestProcessInterpreter {
    val ConstantProcessId = "9fbcdd2e3caf46045e2d545c26d54ffd5b241e97"
}

trait TestProcessInterpreter extends ProcessInterpreter {

  implicit val logger: IndentedLogger = new IndentedLogger(LoggerFactory.createLogger(classOf[TestProcessInterpreter]), true)

  def currentXFormsDocumentId = ""
  def findProcessByName(scope: String, name: String): Option[String] = None
  def processError(t: Throwable) = ()
  var xpathContext: Item = null
  val xpathFunctionLibrary: FunctionLibrary = XFormsFunctionLibrary
  def xpathFunctionContext: FunctionContext = null

  // Just store the continuation locally
  def clearSuspendedProcess(): Unit = _suspendedProcess = None
  def writeSuspendedProcess(processId: String, process: String): Unit = _suspendedProcess = Some(processId -> process)
  def readSuspendedProcess: Try[(String, String)] = Try(_suspendedProcess.get)

  def submitContinuation[T, U](
    message     : String,
    computation : IO[T],
    continuation: (XFormsContainingDocument, Try[T]) => Either[Try[U], Future[U]]
  ): Future[U] = ???

  // Constant so that we can test properly
  override def createUniqueProcessId: String = ConstantProcessId

  def transactionStart(): Unit = ()
  def transactionRollback(): Unit = ()

  private var _suspendedProcess: Option[(String, String)] = None
  def savedProcess: Option[(String, String)] = _suspendedProcess

  def withRunProcess[T](scope: String, name: String)(body: => T): T = body

  // a1-a20 successful actions which log a trace of their execution
  override def extensionActions: Iterable[(String, Action)] =
    (1 to 20 map ("a" + _) map (name => name -> mySuccessAction(name) _))

  protected val _trace = mutable.ListBuffer[String]()
  def trace: String = _trace mkString " "

  def mySuccessAction(name: String)(params: ActionParams): ActionResult =
    ActionResult.trySync {
      _trace += name
    }
}

class SimpleProcessTest
extends DocumentTestBase
   with ResourceManagerSupport // access to resources is needed because `XPathCache` needs the default cache size
   with AnyFunSpecLike
   with FormRunnerSupport
   with XMLSupport
   with XFormsSupport {

  describe("Serialization") {

    val processes = Seq(
      """save""",
      """save("draft")""",
      """visit-all then captcha then validate("error") recover (visit-all then expand-all then error-message("form-validation-error") then success)""",
      """if ("//secret = 42") then success-message(message = "yea") else error-message(message = "nay")"""
    )

    // Because `parse()` creates a top-leve group
    def parenthesize(s: String): String = "(" + s.trimAllToEmpty + ")"

    for (p <- processes)
      it(s"must pass with `$p`") {
        assert(parenthesize(p) == parse(p).serialize)
      }
  }

  describe("Invalid processes") {
    val processes = Seq(
      """if ("xpath") then a1 then a2 else a3""",
      """if ("xpath") a1 then a2"""
    )

    for (p <- processes)
      it(s"must pass with `$p`") {
        intercept[ParseError](parse(p))
      }
  }

  describe("`suspend`/`resume`") {

    val interpreter = new TestProcessInterpreter {

      override def beforeProcess(isContinuation: Boolean): Try[Any] = {
        _trace.clear()
        Success(())
      }

      val processes = Map(
        "p1"  -> """a1 then a2 then suspend then a3""",
        "p2"  -> """a1 then (a2 then (a3 then if (". = true()") then (a4 then suspend then (a5 then a6)) else (a7 then suspend then (a8 then a9)) then a10) then a11) then a12""",
        "p3"  -> """a13 then if ("true()") then p2 else p1 then a14""",
        "p4"  -> """a1 then suspend""",
        "p5"  -> """a2 then p4 then a3""",
        "p6"  -> """a1 then a2 then suspend then a3 recover a4""",
        "p7"  -> """p2 recover a15""",
      )

      override def findProcessByName(scope: String, name: String) = processes.get(name)
    }

    val expected = Seq(
      ("p1", null,               """nop then a3""",                                                  "a1 a2",           "a3",                    ""),
      ("p2", BooleanValue.TRUE,  """nop then (a5 then a6) then a10 then a11 then a12""",             "a1 a2 a3 a4",     "a5 a6 a10 a11 a12",     ""),
      ("p2", BooleanValue.FALSE, """nop then (a8 then a9) then a10 then a11 then a12""",             "a1 a2 a3 a7",     "a8 a9 a10 a11 a12",     ""),
      ("p3", BooleanValue.TRUE,  """nop then (a5 then a6) then a10 then a11 then a12 then a14""",    "a13 a1 a2 a3 a4", "a5 a6 a10 a11 a12 a14", ""),
      ("p3", BooleanValue.FALSE, """nop then (a8 then a9) then a10 then a11 then a12 then a14""",    "a13 a1 a2 a3 a7", "a8 a9 a10 a11 a12 a14", ""),
      ("p5", null,               """nop then a3""",                                                  "a2 a1",           "a3",                    ""),
      ("p6", null,               """nop then a3 recover a4""",                                       "a1 a2",           "a3",                    "a4"),
      ("p7", BooleanValue.TRUE,  """nop then (a5 then a6) then a10 then a11 then a12 recover a15""", "a1 a2 a3 a4",     "a5 a6 a10 a11 a12",     "a15"),
      ("p7", BooleanValue.FALSE, """nop then (a8 then a9) then a10 then a11 then a12 recover a15""", "a1 a2 a3 a7",     "a8 a9 a10 a11 a12",     "a15"),
    )

    for {
      (process, context, continuation, trace1, trace2, trace3) <- expected
      (resumeActions, trace) <- Seq(Seq("resume", "resume-with-success") -> trace2, Seq("resume-with-failure") -> trace3)
      resumeAction <- resumeActions
    } locally {
      it(s"must pass with `$process/$context/$resumeAction`") {
        interpreter.xpathContext = context
        interpreter.runProcessByName("", process)
        assert(interpreter.savedProcess.contains((ConstantProcessId, continuation)))
        assert(trace1 == interpreter.trace)
        interpreter.runProcess("", resumeAction) match {
          case Left(_) if resumeAction == "resume-with-failure"  => assertThrows[Throwable] _
          case Left(t)                                           => t.get
          case Right(_)                                          => throw new IllegalStateException
        }
        assert(trace == interpreter.trace)
      }
    }

    it("must resume a process with a condition containing double quotes") {
      interpreter.runProcess("", """suspend then if('"reproduce" = "reproduce"') then a1 else a2""")
      interpreter.runProcess("", "resume")
      assert(interpreter.trace == "a1")
    }
  }

  describe("Rendered format parameters selection") {

    import FormRunnerRenderedFormat.*
    import org.orbeon.scaxon.NodeConversions.*

    val Tests = List[(String, NodeInfo, ActionParams, String, List[(String, String)])](
      (
        "no attachment",
        <attachments/>,
        Map.empty,
        "en",
        List(
          s"fr-$UsePdfTemplateParam" -> "false",
          "fr-remember-language"     -> "false",
          "fr-language"              -> "en"
        )
      ),
      (
        "legacy attachment with no name or language",
        <attachments>
          <pdf>data:,</pdf>
        </attachments>,
        Map.empty,
        "en",
        List(
          s"fr-$UsePdfTemplateParam" -> "true"
        )
      ),
      (
        "empty name but languages, using default language",
        <attachments>
          <pdf name="" lang="en">data:,</pdf>
          <pdf name="" lang="fr">data:,</pdf>
        </attachments>,
        Map.empty,
        "fr",
        List(
          s"fr-$UsePdfTemplateParam"  -> "true",
          s"fr-$PdfTemplateLangParam" -> "fr"
        )
      ),
      (
        "empty name but languages, specifying language",
        <attachments>
          <pdf name="" lang="en">data:,</pdf>
          <pdf name="" lang="fr">data:,</pdf>
        </attachments>,
        Map(Some(PdfTemplateLangParam) -> "fr"),
        "en",
        List(
          s"fr-$UsePdfTemplateParam"  -> "true",
          s"fr-$PdfTemplateLangParam" -> "fr"
        )
      ),
      (
        "names and languages, using default language",
        <attachments>
          <pdf name="foo" lang="en">data:,</pdf>
          <pdf name="foo" lang="fr">data:,</pdf>
          <pdf name="bar" lang="en">data:,</pdf>
          <pdf name="bar" lang="fr">data:,</pdf>
        </attachments>,
        Map(Some(PdfTemplateNameParam) -> "bar"),
        "fr",
        List(
          s"fr-$UsePdfTemplateParam"  -> "true",
          s"fr-$PdfTemplateNameParam" -> "bar",
          s"fr-$PdfTemplateLangParam" -> "fr"
        )
      ),
      (
        "names and languages, specifying language",
        <attachments>
          <pdf name="foo" lang="en">data:,</pdf>
          <pdf name="foo" lang="fr">data:,</pdf>
          <pdf name="bar" lang="en">data:,</pdf>
          <pdf name="bar" lang="fr">data:,</pdf>
        </attachments>,
        Map(Some(PdfTemplateNameParam) -> "bar", Some(PdfTemplateLangParam) -> "fr"),
        "en",
        List(
          s"fr-$UsePdfTemplateParam"  -> "true",
          s"fr-$PdfTemplateNameParam" -> "bar",
          s"fr-$PdfTemplateLangParam" -> "fr"
        )
      ),
      (
        "legacy empty attachment",
        <attachments>
          <pdf mediatype="application/pdf" filename="" size=""/>
        </attachments>,
        Map.empty,
        "en",
        List(
          s"fr-$UsePdfTemplateParam" -> "false",
          "fr-remember-language"     -> "false",
          "fr-language"              -> "en"
        )
      )
    )

    for ((description, elem, params, defaultLang, expected) <- Tests)
      it(s"must pass with $description") {
        assert(
          expected ==
            createPdfOrTiffParams(
              PdfRendering.fromActionParams(params, Some(elem), defaultLang)
            )
        )
      }
  }

  describe("#7854: PDF rendering per PDF template") {

    import FormRunnerRenderedFormat.*
    import org.orbeon.scaxon.NodeConversions.*

    val Attachments: NodeInfo =
      <attachments>
        <pdf name="a" lang="en">data:,</pdf>
        <pdf name="a" lang="fr">data:,</pdf>
        <pdf name="b" lang="en">data:,</pdf>
        <pdf name="b" lang="fr">data:,</pdf>
        <pdf name="c" lang="en">data:,</pdf>
      </attachments>

    def pdfRenderings(params: ActionParams): List[PdfRendering] =
      PdfRendering.fromActionParamsPerPdfTemplate(params, Some(Attachments), "en")

    val Tests = List[(String, ActionParams, List[Option[String]])](
      ("no parameter",       Map.empty,                                                                       List(Some("a"))),
      ("singular only",      Map(Some(PdfTemplateNameParam)  -> "b"),                                         List(Some("b"))),
      ("plural only",        Map(Some(PdfTemplateNamesParam) -> " a  b "),                                    List(Some("a"), Some("b"))),
      ("singular first",     Map(Some(PdfTemplateNameParam)  -> "b", Some(PdfTemplateNamesParam) -> "a c"),   List(Some("b"), Some("a"), Some("c"))),
      ("duplicates removed", Map(Some(PdfTemplateNameParam)  -> "a", Some(PdfTemplateNamesParam) -> "a b a"), List(Some("a"), Some("b"))),
    )

    for ((description, params, expected) <- Tests)
      it(s"must pass with $description") {
        assert(expected == pdfRenderings(params).map(_.pdfTemplateOpt.flatMap(_.nameOpt)))
      }

    it("must select the requested language for each PDF template") {
      val params: ActionParams = Map(Some(PdfTemplateNamesParam) -> "a b", Some(PdfTemplateLangParam) -> "fr")
      assert(
        pdfRenderings(params) ==
          List(
            PdfRendering.Template(PdfTemplate("data:,", Some("a"), Some("fr"))),
            PdfRendering.Template(PdfTemplate("data:,", Some("b"), Some("fr")))
          )
      )
    }

    it("must produce a single automatic rendering when PDF templates are not used") {
      val params: ActionParams = Map(Some(PdfTemplateNamesParam) -> "a b", Some(UsePdfTemplateParam) -> "false", Some("show-hints") -> "true")
      assert(pdfRenderings(params) == List(PdfRendering.Automatic("en", showHintsOpt = Some(true))))
    }
  }

  describe("`submitContinuation()` function") {

    val MyAsyncSuccessAction = "my-async-success"
    val MyAsyncFailureAction = "my-async-failure"

    val MyProcesses = Map(
      "my-process"              -> s"""a1 then a2 then $MyAsyncSuccessAction(v = "after a2") then a3 then $MyAsyncSuccessAction(v = "after a3") then a4""",
      "my-process-with-failure" -> s"""a1 then a2 then $MyAsyncFailureAction(v = "after a2") then a3 then $MyAsyncSuccessAction(v = "after a3") then a4 recover $MyAsyncSuccessAction(v = "after a4") then a5 then a6""",
    )

    class ContinuationTestProcessInterpreter extends TestProcessInterpreter {

      override def findProcessByName(scope: String, name: String): Option[String] = MyProcesses.get(name)

      override def extensionActions: List[(String, Action)] =
        super.extensionActions ++: (
          (MyAsyncSuccessAction -> myASyncAction(MyAsyncSuccessAction, Success(())) _) ::
          (MyAsyncFailureAction -> myASyncAction(MyAsyncFailureAction, Failure(new IllegalArgumentException)) _) ::
          Nil
        )

      val completionQueue = new ConcurrentLinkedQueue[((XFormsContainingDocument, Try[Any]) => Either[Try[Any], Future[Any]], Promise[Any], Try[Any])]
      var pendingList     = List.empty[Future[Any]]

      override def submitContinuation[T, U](
        message     : String,
        computation : IO[T],
        continuation: (XFormsContainingDocument, Try[T]) => Either[Try[U], Future[U]]
      ): Future[U] = {

        val p = Promise[U]()

        def preProcessFutureCompletion(result: Try[T]): Try[T] = {
          // Make sure we add to the completion queue before the `Future` in the pendingList is completed
          completionQueue.add(
            (
              continuation.asInstanceOf[(XFormsContainingDocument, Try[Any]) => Either[Try[Any], Future[Any]]],
              p.asInstanceOf[Promise[Any]],
              result
            )
          )
          result
        }

        pendingList ::= computation.unsafeToFuture().transform(preProcessFutureCompletion)

        p.future
      }

      def awaitResultAndProcessSingleBatch(): Unit = {

        val batch = pendingList
        pendingList = Nil

        Await.ready(Future.sequence(batch), Duration.Inf)

        // Do it only once
        Option(completionQueue.poll()).foreach {
          case (continuation, callerPromise, resultTry) =>
            continuation(null /* will not be used in these tests */, resultTry) match {
              case Left(t) =>
                callerPromise.complete(t)
              case Right(future) =>
                future.onComplete(result => callerPromise.complete(result))
            }
        }
      }

      def myASyncAction[T](name: String, continuationResult: Try[T])(params: ActionParams): ActionResult =
        ActionResult.tryAsync {

          _trace += s"$name-start"

          val io = IO(params.getOrElse(Some("v"), throw new IllegalArgumentException))

          def continuation(xfcd: XFormsContainingDocument, t: Try[String]): Try[Any] = {
            _trace += s"$name-continuation($t)"
            continuationResult
          }

          (io, continuation _)
        }
    }

    it(s"must pass process with async action and continuations that return a `Success`") {

      val Interpreter = new ContinuationTestProcessInterpreter

      Interpreter.xpathContext = null
      Interpreter.runProcessByName("", "my-process")

      assert(s"a1 a2 $MyAsyncSuccessAction-start" == Interpreter.trace)
      assert(Interpreter.pendingList.nonEmpty)

      Interpreter.awaitResultAndProcessSingleBatch()
      assert(s"a1 a2 $MyAsyncSuccessAction-start $MyAsyncSuccessAction-continuation(Success(after a2)) a3 $MyAsyncSuccessAction-start" == Interpreter.trace)
      assert(Interpreter.pendingList.nonEmpty)

      Interpreter.awaitResultAndProcessSingleBatch()
      assert(s"a1 a2 $MyAsyncSuccessAction-start $MyAsyncSuccessAction-continuation(Success(after a2)) a3 $MyAsyncSuccessAction-start $MyAsyncSuccessAction-continuation(Success(after a3)) a4" == Interpreter.trace)
      assert(Interpreter.pendingList.isEmpty)
    }

    it(s"must pass process with async action and continuations that returns a `Failure`") {

      val Interpreter = new ContinuationTestProcessInterpreter

      Interpreter.xpathContext = null
      Interpreter.runProcessByName("", "my-process-with-failure")

      assert(s"a1 a2 $MyAsyncFailureAction-start" == Interpreter.trace)
      assert(Interpreter.pendingList.nonEmpty)

      Interpreter.awaitResultAndProcessSingleBatch()
      assert(s"a1 a2 $MyAsyncFailureAction-start $MyAsyncFailureAction-continuation(Success(after a2)) $MyAsyncSuccessAction-start" == Interpreter.trace)
      assert(Interpreter.pendingList.nonEmpty)

      Interpreter.awaitResultAndProcessSingleBatch()
      assert(s"a1 a2 $MyAsyncFailureAction-start $MyAsyncFailureAction-continuation(Success(after a2)) $MyAsyncSuccessAction-start $MyAsyncSuccessAction-continuation(Success(after a4)) a5 a6" == Interpreter.trace)
      assert(Interpreter.pendingList.isEmpty)
    }
  }

  describe("Use of variables") {

    def testSetValueWith(ref: String): Unit = {

      val (processorService, docOpt, _) = runFormRunner(
        app        = "orbeon",
        form       = "pta-remittance",
        mode       = "edit",
        documentId = Some("aed126ad8341b629f3b19ee7f3e9d4f7c83ebfe5")
      )
      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, docOpt.get) {

          val InitialName        = "Homer Simpson"
          val NewName            = "Marge Simpson"
          val formData           = FormRunner.formInstance.root
          def submitterName      = formData.descendant("submitter-name").stringValue

          assert(submitterName == InitialName)

          XFormsAPI.dispatch(
            name       = "my-run-process",
            targetId   = Names.FormModel,
            properties = Map(
              "process" -> Some(
                s"""xf:setvalue(
                   |    ref   = "$ref",
                   |    value = "'$NewName'"
                   |)""".stripMargin
              )
            )
          )
          assert(submitterName == NewName)
        }
      }
    }

    val refs = List(
      "//submitter-name",
      "$submitter-name"
    )

    refs.foreach { ref =>
      it(s"""must set control value using `xxf:setvalue(ref = "$ref")`""") {
        testSetValueWith(ref)
      }
    }
  }

  describe("`runningProcessDateTime`") {

    class DateTimeCapturingInterpreter extends TestProcessInterpreter {

      var capturedDateTime1: Option[Instant] = None
      var capturedDateTime2: Option[Instant] = None

      override def extensionActions: Iterable[(String, Action)] =
        super.extensionActions ++ List(
          "readProcessDateTime1" -> ((_: ActionParams) => ActionResult.trySync { capturedDateTime1 = runningProcessDateTime }),
          "readProcessDateTime2" -> ((_: ActionParams) => ActionResult.trySync { capturedDateTime2 = runningProcessDateTime })
        )
    }

    val interpreter = new DateTimeCapturingInterpreter

    it("must return None outside of a process context") {
      assert(interpreter.runningProcessDateTime.isEmpty)

      interpreter.runProcess("", "a1 then a2")

      assert(interpreter.runningProcessDateTime.isEmpty)
    }

    it("must return a constant date/time within a process execution") {

      interpreter.capturedDateTime1 = None
      interpreter.capturedDateTime2 = None

      interpreter.runProcess("", "readProcessDateTime1 then readProcessDateTime2")

      // Both must have captured a value
      assert(interpreter.capturedDateTime1.isDefined)
      assert(interpreter.capturedDateTime2.isDefined)

      // Both must be the same (i.e. constant within the process)
      assert(interpreter.capturedDateTime1 == interpreter.capturedDateTime2)

      // Value must be reasonable
      val now = Instant.now()
      assert(interpreter.capturedDateTime1.get.toEpochMilli > 0)
      assert(interpreter.capturedDateTime1.get.compareTo(now) <= 0)
    }

    it("must return different values for separate process executions") {

      interpreter.capturedDateTime1 = None
      interpreter.capturedDateTime2 = None

      interpreter.runProcess("", "readProcessDateTime1")
      Thread.sleep(10)
      interpreter.runProcess("", "readProcessDateTime2")

      assert(interpreter.capturedDateTime1.isDefined)
      assert(interpreter.capturedDateTime2.isDefined)
      assert(interpreter.capturedDateTime1.get.compareTo(interpreter.capturedDateTime2.get) <= 0)
    }
  }

  describe("Error logging and classification (#7907, #7908)") {

    class ErrorCapturingInterpreter extends TestProcessInterpreter {

      val loggedErrors = mutable.ListBuffer[(String, List[(String, String)])]()

      override def findErrorContext: List[(String, String)] =
        List("app" -> "my-app", "form" -> "my-form")

      override def error(message: => String, parameters: => Seq[(String, String)])(implicit logger: IndentedLogger): Unit =
        loggedErrors += ((message, parameters.toList))

      val subProcesses = Map(
        "sub-with-unexpected-failure" -> """a1 then fail-unexpected(param = "v1")""",
        "sub-nested"                  -> """sub-with-unexpected-failure"""
      )

      override def findProcessByName(scope: String, name: String): Option[String] =
        subProcesses.get(name)

      override def extensionActions: Iterable[(String, Action)] =
        super.extensionActions ++ List(
          "fail-unexpected" -> ((_: ActionParams) => ActionResult.trySync { throw new IllegalStateException("boom") }),
          "fail-expected"   -> ((_: ActionParams) => ActionResult.trySync { throw ProcessError.normal("expected failure") }),
          "fail-database"   -> ((_: ActionParams) => ActionResult.trySync {
            throw ProcessError.fromThrowable(HttpStatusCodeException(StatusCode.InternalServerError), defaultErrorType = ProcessErrorType.Database)
          }),
          "fail-db-perm"    -> ((_: ActionParams) => ActionResult.trySync {
            throw ProcessError.fromThrowable(HttpStatusCodeException(StatusCode.Forbidden), defaultErrorType = ProcessErrorType.Database)
          }),
          "fail-email"      -> ((_: ActionParams) => ActionResult.trySync {
            throw ProcessError.fromThrowable(new RuntimeException("SMTP failure"), defaultErrorType = ProcessErrorType.Email)
          })
        )
    }

    it("must log unexpected action failure with context, error-type, and action, even when recovered") {
      val interpreter = new ErrorCapturingInterpreter

      val result = interpreter.runProcess("", """a1 then fail-unexpected(param = "v1") recover a2""")
      assert(result.left.exists(_.isSuccess))
      assert(interpreter.trace == "a1 a2")

      assert(interpreter.loggedErrors.size == 1)
      val (msg, params) = interpreter.loggedErrors.head
      assert(msg == "process: error")
      val paramsMap = params.toMap
      assert(paramsMap.get("app").contains("my-app"))
      assert(paramsMap.get("form").contains("my-form"))
      assert(paramsMap.get("error-type").contains("internal"))
      assert(paramsMap.get("action").contains("""fail-unexpected(param = "v1")"""))
      assert(paramsMap.get("throwable").exists(_.contains("boom")))
    }

    it("must not log expected `ProcessErrorType.Normal` actions at error level") {
      val interpreter = new ErrorCapturingInterpreter

      interpreter.runProcess("", """fail-expected recover a1""")
      interpreter.runProcess("", """continue-with-failure recover a2""")
      val termResult = interpreter.runProcess("", """terminate-with-failure""")

      assert(termResult match {
        case Left(Failure(ProcessError(ProcessErrorType.Normal, _, _, _, _, _))) => true
        case _                                                                   => false
      })
      assert(interpreter.loggedErrors.isEmpty)
    }

    it("must log only the failing inner action once when a sub-process fails") {
      val interpreter = new ErrorCapturingInterpreter

      interpreter.runProcess("", """sub-nested recover a2""")
      assert(interpreter.trace == "a1 a2")

      assert(interpreter.loggedErrors.size == 1)
      val (_, params) = interpreter.loggedErrors.head
      assert(params.toMap.get("action").contains("""fail-unexpected(param = "v1")"""))
    }

    it("must log sub-process action when sub-process lookup fails") {
      val interpreter = new ErrorCapturingInterpreter

      interpreter.runProcess("", """non-existing-sub-process recover a1""")
      assert(interpreter.trace == "a1")

      assert(interpreter.loggedErrors.size == 1)
      val (_, params) = interpreter.loggedErrors.head
      assert(params.toMap.get("action").contains("non-existing-sub-process"))
      assert(params.toMap.get("error-type").contains("internal"))
      assert(params.toMap.get("throwable").exists(_.contains("Non-existing process: non-existing-sub-process")))
    }

    it("must log only the failing inner action once when a resumed continuation fails") {
      val interpreter = new ErrorCapturingInterpreter

      interpreter.runProcess("", """a1 then suspend then fail-unexpected(param = "in-resume")""")
      assert(interpreter.loggedErrors.isEmpty)

      interpreter.runProcess("", """resume recover a2""")
      assert(interpreter.loggedErrors.size == 1)
      val (_, params) = interpreter.loggedErrors.head
      assert(params.toMap.get("action").contains("""fail-unexpected(param = "in-resume")"""))

      interpreter.loggedErrors.clear()
      interpreter.runProcess("", """a1 then suspend then a2 recover a3""")
      interpreter.runProcess("", """resume-with-failure""")
      assert(interpreter.loggedErrors.isEmpty)
    }

    it("must log condition failure with context and serialized condition") {
      val interpreter = new ErrorCapturingInterpreter

      interpreter.runProcess("", """if ("invalid xpath ()(") then a1 else a2 recover a3""")

      assert(interpreter.loggedErrors.size == 1)
      val (msg, params) = interpreter.loggedErrors.head
      assert(msg == "process: error")
      val paramsMap = params.toMap
      assert(paramsMap.get("app").contains("my-app"))
      assert(paramsMap.get("form").contains("my-form"))
      assert(paramsMap.get("error-type").contains("internal"))
      assert(paramsMap.get("condition").contains("""if ("invalid xpath ()(") then a1 else a2"""))
      assert(paramsMap.contains("throwable"))
    }

    it("must include app/form in `SimpleProcess.findErrorContext` and use `ProcessErrorType.Normal` for empty `navigate`") {
      val (processorService, docOpt, _) = runFormRunner(
        app        = "orbeon",
        form       = "pta-remittance",
        mode       = "edit",
        documentId = Some("aed126ad8341b629f3b19ee7f3e9d4f7c83ebfe5")
      )
      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, docOpt.get) {
          assert(
            SimpleProcess.findErrorContext ==
              List(
                "app"      -> "orbeon",
                "form"     -> "pta-remittance",
                "version"  -> "1",
                "document" -> "aed126ad8341b629f3b19ee7f3e9d4f7c83ebfe5",
                "draft"    -> "false",
                "mode"     -> "edit"
              )
          )

          val navResult = SimpleProcess.tryNavigate(Map(None -> "oxf.fr.detail.close.uri"))
          assert(navResult match {
            case ActionResult.Sync(Failure(ProcessError(ProcessErrorType.Normal, _, _, _, _, _))) => true
            case _                                                                                => false
          })
        }
      }
    }

    it("must classify and log `Database`, `Permissions`, `Network`, `Email`, and `Internal` errors (#7908)") {
      val interpreter = new ErrorCapturingInterpreter

      val dbResult = interpreter.runProcess("", """fail-database""")
      assert(dbResult match {
        case Left(Failure(ProcessError(ProcessErrorType.Database, _, Some(500), Some("fail-database"), _, _))) => true
        case _                                                                                                 => false
      })
      assert(interpreter.loggedErrors.last._2.toMap.get("error-type").contains("database"))
      assert(interpreter.loggedErrors.last._2.toMap.get("status-code").contains("500"))

      val permResult = interpreter.runProcess("", """fail-db-perm""")
      assert(permResult match {
        case Left(Failure(ProcessError(ProcessErrorType.Permissions, _, Some(403), Some("fail-db-perm"), _, _))) => true
        case _                                                                                                   => false
      })
      assert(interpreter.loggedErrors.last._2.toMap.get("error-type").contains("permissions"))
      assert(interpreter.loggedErrors.last._2.toMap.get("status-code").contains("403"))

      val emailResult = interpreter.runProcess("", """fail-email""")
      assert(emailResult match {
        case Left(Failure(ProcessError(ProcessErrorType.Email, _, None, Some("fail-email"), _, _))) => true
        case _                                                                                      => false
      })
      assert(interpreter.loggedErrors.last._2.toMap.get("error-type").contains("email"))
    }

    it("must classify `SubmitException` errors accurately via `ProcessError.fromThrowable` (#7908)") {
      val (processorService, docOpt, _) = runFormRunner(
        app        = "orbeon",
        form       = "pta-remittance",
        mode       = "edit",
        documentId = Some("aed126ad8341b629f3b19ee7f3e9d4f7c83ebfe5")
      )
      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, docOpt.get) {
          val target = docOpt.get.models.head

          val submit401 = new XFormsAPI.SubmitException(
            new XFormsSubmitErrorEvent(target, Some("http://example.org"), ErrorType.ResourceError, StatusCode.Unauthorized, None)
          )
          val pe401 = ProcessError.fromThrowable(submit401)
          assert(pe401.errorType == ProcessErrorType.Permissions)
          assert(pe401.statusCodeOpt.contains(StatusCode.Unauthorized))

          val submit502 = new XFormsAPI.SubmitException(
            new XFormsSubmitErrorEvent(target, Some("http://example.org"), ErrorType.ResourceError, StatusCode.BadGateway, None)
          )
          val pe502 = ProcessError.fromThrowable(submit502)
          assert(pe502.errorType == ProcessErrorType.Network)
          assert(pe502.statusCodeOpt.contains(StatusCode.BadGateway))

          val peRelinquish502 = ProcessError.fromThrowable(submit502, defaultErrorType = ProcessErrorType.Database)
          assert(peRelinquish502.errorType == ProcessErrorType.Database)
          assert(peRelinquish502.statusCodeOpt.contains(StatusCode.BadGateway))

          val submitValidationError = new XFormsAPI.SubmitException(
            new XFormsSubmitErrorEvent(target, ErrorType.ValidationError, None, None)
          )
          val peValidation = ProcessError.fromThrowable(submitValidationError)
          assert(peValidation.errorType == ProcessErrorType.Internal)
          assert(peValidation.statusCodeOpt.isEmpty)
        }
      }
    }
  }

  describe("Processes in metadata instance") {

    it("must resolve and execute process from form metadata") {
      val (processorService, docOpt, _) = runFormRunner(
        app        = "orbeon",
        form       = "pta-remittance",
        mode       = "edit",
        documentId = Some("aed126ad8341b629f3b19ee7f3e9d4f7c83ebfe5")
      )
      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, docOpt.get) {
          val metadataInstance = FormRunner.metadataInstance.get
          val currentMetadataElem = nodeInfoToElem(metadataInstance.rootElement)
          val processesXml =
            <processes>
              <process name="my-meta-process">
                xf:setvalue(ref = "$submitter-name", value = "'Bart Simpson'")
              </process>
            </processes>
          val updatedMetadataElem = currentMetadataElem.copy(child = currentMetadataElem.child :+ processesXml)

          metadataInstance.update(
            instanceCaching = None,
            documentInfo    = elemToDocumentInfo(updatedMetadataElem),
            readonly        = true
          )

          assert(SimpleProcess.findProcessByName("oxf.fr.detail.process", "my-meta-process").isDefined)

          SimpleProcess.runProcessByName("oxf.fr.detail.process", "my-meta-process")

          val submitterName = FormRunner.formInstance.root.descendant("submitter-name").stringValue
          assert(submitterName == "Bart Simpson")
        }
      }
    }

    it("process in form metadata must override property configuration") {
      val (processorService, docOpt, _) = runFormRunner(
        app        = "orbeon",
        form       = "pta-remittance",
        mode       = "edit",
        documentId = Some("aed126ad8341b629f3b19ee7f3e9d4f7c83ebfe5")
      )
      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, docOpt.get) {
          val metadataInstance = FormRunner.metadataInstance.get
          val currentMetadataElem = nodeInfoToElem(metadataInstance.rootElement)
          val processesXml =
            <processes>
              <process name="collapse-all">
                xf:setvalue(ref = "$submitter-name", value = "'Overridden Value'")
              </process>
            </processes>
          val updatedMetadataElem = currentMetadataElem.copy(child = currentMetadataElem.child :+ processesXml)

          metadataInstance.update(
            instanceCaching = None,
            documentInfo    = elemToDocumentInfo(updatedMetadataElem),
            readonly        = true
          )

          val found = SimpleProcess.findProcessByName("oxf.fr.detail.process", "collapse-all")
          assert(found.exists(_.contains("Overridden Value")))

          SimpleProcess.runProcessByName("oxf.fr.detail.process", "collapse-all")

          val submitterName = FormRunner.formInstance.root.descendant("submitter-name").stringValue
          assert(submitterName == "Overridden Value")
        }
      }
    }

    it("must fallback to property when not defined in form metadata") {
      val (processorService, docOpt, _) = runFormRunner(
        app        = "orbeon",
        form       = "pta-remittance",
        mode       = "edit",
        documentId = Some("aed126ad8341b629f3b19ee7f3e9d4f7c83ebfe5")
      )
      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, docOpt.get) {
          val found = SimpleProcess.findProcessByName("oxf.fr.detail.process", "collapse-all")
          assert(found.contains("collapse-all"))
        }
      }
    }

    it("must preserve explicit state parameters (`form-version`, `fr-language`) in `navigate` (#7073)") {
      val (processorService, docOpt, _) = runFormRunner(
        app        = "orbeon",
        form       = "pta-remittance",
        mode       = "edit",
        documentId = Some("aed126ad8341b629f3b19ee7f3e9d4f7c83ebfe5")
      )
      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, docOpt.get) {
          val doc = docOpt.get
          val res = SimpleProcess.tryNavigate(Map(Some("uri") -> "/fr/orbeon/pta-remittance/summary?form-version=2&fr-language=fr&custom=1"))
          assert(res.isInstanceOf[ActionResult.Sync] && res.asInstanceOf[ActionResult.Sync].value.isSuccess)
          assert(doc.getNonJavaScriptLoadsToRun.map(_.resource) == List("/orbeon/fr/orbeon/pta-remittance/summary?fr-language=fr&form-version=2&custom=1"))
        }
      }
    }

    it("must resolve `oxf.fr.import.process` processes and fall back to `oxf.fr.detail.process` (#3249)") {
      val (processorService, docOpt, _) = runFormRunner(
        app        = "orbeon",
        form       = "pta-remittance",
        mode       = "edit",
        documentId = Some("aed126ad8341b629f3b19ee7f3e9d4f7c83ebfe5")
      )
      withTestExternalContext { _ =>
        withFormRunnerDocument(processorService, docOpt.get) {
          // Dedicated import processes
          val cancelProc   = SimpleProcess.findProcessByName("oxf.fr.import.process", "cancel")
          val completeProc = SimpleProcess.findProcessByName("oxf.fr.import.process", "complete")
          val summaryProc  = SimpleProcess.findProcessByName("oxf.fr.import.process", "summary")

          assert(cancelProc.exists(_.contains("fr:import-cancel-uri()")))
          assert(completeProc.exists(_.contains("fr:import-complete-uri()")))
          assert(summaryProc.exists(_.contains("fr:import-form-version()")))

          // Fallback to `oxf.fr.detail.process` for shared processes
          val closeProc      = SimpleProcess.findProcessByName("oxf.fr.import.process", "close")
          val wizardNextProc = SimpleProcess.findProcessByName("oxf.fr.import.process", "wizard-next")
          val reuploadProc   = SimpleProcess.findProcessByName("oxf.fr.import.process", "reupload")

          assert(closeProc.exists(_.contains("oxf.fr.detail.close.uri")))
          assert(wizardNextProc.exists(_.contains("wizard-next")))
          assert(reuploadProc.exists(_.contains("fr-reupload")))
        }
      }
    }

    it("must navigate to configured or fallback pages from the Import page (#3249)") {
      assume(org.orbeon.oxf.common.Version.isPE)

      withTempSQLite { connection =>

        val InsertFormSql =
          """|INSERT INTO orbeon_form_definition (
             |    created, last_modified_time, app, form, form_version, form_metadata, deleted, xml
             |) VALUES (
             |    ?, ?, ?, ?, ?, ?, 'N', ?
             |)""".stripMargin

        val now = new java.sql.Timestamp(System.currentTimeMillis())
        for (formName <- List("import-default", "import-configured")) {
          val metadataXml = s"<metadata><application-name>sqlite</application-name><form-name>$formName</form-name><title xml:lang='en'>Test</title></metadata>"
          val formXml     = s"<xh:html xmlns:xh='http://www.w3.org/1999/xhtml' xmlns:xf='http://www.w3.org/2002/xforms' xmlns:fr='http://orbeon.org/oxf/xml/form-runner'><xh:head><xf:model id='fr-form-model'><xf:instance id='fr-form-instance'><form><section-1><c1/></section-1></form></xf:instance><xf:instance id='fr-form-metadata'>$metadataXml</xf:instance></xf:model></xh:head><xh:body><fr:view><fr:body><fr:section id='section-1-section'><fr:grid><fr:c x='1' y='1' w='12'><xf:input id='c1-control' ref='section-1/c1'/></fr:c></fr:grid></fr:section></fr:body></fr:view></xh:body></xh:html>"
          org.orbeon.io.IOUtils.useAndClose(connection.prepareStatement(InsertFormSql)) { ps =>
            ps.setTimestamp(1, now)
            ps.setTimestamp(2, now)
            ps.setString   (3, "sqlite")
            ps.setString   (4, formName)
            ps.setInt      (5, 2)
            ps.setString   (6, metadataXml)
            ps.setString   (7, formXml)
            ps.executeUpdate()
          }
        }

        // 1. Unconfigured app/form (`sqlite/import-default`, version 2): `cancel` and `complete` fall back to Summary with `?form-version=2`
        locally {
          val (processorService, docOpt, _) = runFormRunner(
            app  = "sqlite",
            form = "import-default",
            mode = "import"
          )
          withTestExternalContext { _ =>
            withFormRunnerDocument(processorService, docOpt.get) {
              val doc = docOpt.get

              val cancelBtn = XFormsAPI.resolveAs[org.orbeon.oxf.xforms.control.XFormsSingleNodeControl]("fr-button-cancel")
              assert(cancelBtn.exists(c => c.isRelevant && ! c.isReadonly))
              assert(org.orbeon.oxf.fr.library.ImportFunctionSupport.formVersionOpt.contains(2))

              SimpleProcess.runProcessByName("oxf.fr.import.process", "cancel")
              assert(doc.getNonJavaScriptLoadsToRun.map(_.resource) == List("/orbeon/fr/sqlite/import-default/summary?form-version=2"))

              val statsElem = (FormRunner.formInstance.rootElement / "import" / "stats").head
              XFormsAPI.setvalue(statsElem / "total",     "6")
              XFormsAPI.setvalue(statsElem / "processed", "6")
              XFormsAPI.setvalue(statsElem / "succeeded", "4")
              XFormsAPI.setvalue(FormRunner.formInstance.rootElement / "import" / "importing", "succeeded")

              SimpleProcess.runProcessByName("oxf.fr.import.process", "complete")
              assert(
                doc.getNonJavaScriptLoadsToRun.map(_.resource) ==
                  List(
                    "/orbeon/fr/sqlite/import-default/summary?form-version=2",
                    "/orbeon/fr/sqlite/import-default/summary?form-version=2"
                  )
              )
            }
          }
        }

        // 2. Configured app/form (`sqlite/import-configured`, version 2): `cancel` and `complete` navigate to configured URIs with parameters
        locally {
          val (processorService, docOpt, _) = runFormRunner(
            app   = "sqlite",
            form  = "import-configured",
            mode  = "import",
            query = List("tenant" -> "acme", "unused" -> "skip")
          )
          withTestExternalContext { _ =>
            withFormRunnerDocument(processorService, docOpt.get) {
              val doc = docOpt.get

              SimpleProcess.runProcessByName("oxf.fr.import.process", "cancel")
              assert(doc.getNonJavaScriptLoadsToRun.map(_.resource) == List("/orbeon/portal/sqlite/canceled?tenant=acme"))

              val statsElem = (FormRunner.formInstance.rootElement / "import" / "stats").head
              XFormsAPI.setvalue(statsElem / "total",     "6")
              XFormsAPI.setvalue(statsElem / "processed", "6")
              XFormsAPI.setvalue(statsElem / "succeeded", "4")
              XFormsAPI.setvalue(FormRunner.formInstance.rootElement / "import" / "importing", "succeeded")

              SimpleProcess.runProcessByName("oxf.fr.import.process", "complete")
              assert(
                doc.getNonJavaScriptLoadsToRun.map(_.resource) ==
                  List(
                    "/orbeon/portal/sqlite/canceled?tenant=acme",
                    "/orbeon/portal/sqlite/done?version=2&total=6&imported=4&skipped=2&tenant=acme"
                  )
              )
            }
          }
        }
      }
    }

    describe("Recursive process AST safety check (`isProcessAllowed`) for `test` mode") {

      def makeInterpreter(subProcesses: Map[String, String], suspendedOpt: Option[String] = None): TestProcessInterpreter =
        new TestProcessInterpreter {
          suspendedOpt.foreach(cont => writeSuspendedProcess("test-id", cont))

          override def extensionActions: Iterable[(String, Action)] =
            (SimpleProcessCommon.SafeTestModeActions ++ Set("save", "send", "navigate", "review", "xf:send"))
              .map(_ -> ((_: ActionParams) => ActionResult.Sync(Success(()))))

          override def findProcessByName(scope: String, name: String): Option[String] =
            subProcesses.get(name)
        }

      it("must allow safe primitive and transitive subprocess chains and reject unsafe primitives, cycles, AVTs, and unsafe continuations") {
        val interp = makeInterpreter(
          Map(
            "safe-leaf"      -> """control-setvalue(control = "first-name", value = "'Alice'") then collapse-all""",
            "safe-chain"     -> """process("safe-leaf") then expand-all""",
            "unsafe-leaf"    -> """validate("error") then send(uri = "http://example.org/hook")""",
            "unsafe-chain"   -> """safe-chain then process(name = "unsafe-leaf")""",
            "cycle-a"        -> """collapse-all then cycle-b""",
            "cycle-b"        -> """expand-all then process("cycle-a")""",
            "save"           -> """collapse-all""" // shadowed by primitive `save` action!
          )
        )

        val isSafe = SimpleProcessCommon.SafeTestModeActions.contains _

        // Safe direct & transitive processes
        assert(interp.isProcessAllowed("oxf.fr.detail.process", "", isSafe))
        assert(interp.isProcessAllowed("oxf.fr.detail.process", "collapse-all then expand-all", isSafe))
        assert(interp.isProcessAllowed("oxf.fr.detail.process", """if ("true()") then safe-chain else collapse-all""", isSafe))
        assert(interp.isProcessAllowed("oxf.fr.detail.process", """xf:show("fr-clear-confirm-dialog") then suspend then xf:dispatch(name = "fr-clear", targetid = "fr-persistence-model")""", isSafe))

        // Unsafe primitives (including `save` shadowing a subprocess named `save`)
        assert(! interp.isProcessAllowed("oxf.fr.detail.process", "save", isSafe))
        assert(! interp.isProcessAllowed("oxf.fr.detail.process", """navigate("/fr/")""", isSafe))
        assert(! interp.isProcessAllowed("oxf.fr.detail.process", "review", isSafe))
        assert(! interp.isProcessAllowed("oxf.fr.detail.process", """xf:send("my-submission")""", isSafe))

        // Transitive unsafe subprocess, cycles, missing subprocess, syntax error, and dynamic AVTs
        assert(! interp.isProcessAllowed("oxf.fr.detail.process", "unsafe-chain", isSafe))
        assert(! interp.isProcessAllowed("oxf.fr.detail.process", """if ("false()") then unsafe-chain else collapse-all""", isSafe))
        assert(! interp.isProcessAllowed("oxf.fr.detail.process", "cycle-a", isSafe))
        assert(! interp.isProcessAllowed("oxf.fr.detail.process", "non-existent-subprocess", isSafe))
        assert(! interp.isProcessAllowed("oxf.fr.detail.process", "then invalid syntax", isSafe))
        assert(! interp.isProcessAllowed("oxf.fr.detail.process", """process("{//dynamic-step}")""", isSafe))
        assert(! interp.isProcessAllowed("oxf.fr.detail.process", """process(name = "step-{//num}")""", isSafe))

        // `resume` with safe vs. unsafe suspended continuation
        val safeResumeInterp   = makeInterpreter(Map.empty, suspendedOpt = Some("nop then collapse-all"))
        val unsafeResumeInterp = makeInterpreter(Map.empty, suspendedOpt = Some("nop then save"))
        assert(safeResumeInterp.isProcessAllowed("oxf.fr.detail.process", "resume", isSafe))
        assert(! unsafeResumeInterp.isProcessAllowed("oxf.fr.detail.process", "resume", isSafe))
      }

      it("must approve built-in UI/validation/wizard processes and reject persistence/export/navigation processes on a live Form Runner document") {
        val (processorService, docOpt, _) = runFormRunner("issue", "2238", "new")
        withTestExternalContext { _ =>
          withFormRunnerDocument(processorService, docOpt.get) {
            def isButtonAllowed(name: String): Boolean =
              SimpleProcess.findResolvedProcessByName("oxf.fr.detail.process", name).exists { resolved =>
                SimpleProcess.isProcessAllowed(
                  "oxf.fr.detail.process",
                  resolved.source,
                  SimpleProcess.isSafeTestModeAction,
                  Set("oxf.fr.detail.process" -> name)
                )
              }

            for (safeBtn <- List("clear", "validate", "collapse-all", "expand-all", "wizard-prev", "wizard-next", "wizard-toc", "approve"))
              assert(isButtonAllowed(safeBtn), s"expected `$safeBtn` to be allowed in test mode")

            for (unsafeBtn <- List("save-final", "save-progress", "save", "submit", "review", "edit", "summary", "home", "close", "new", "pdf", "tiff", "excel-export", "xml-export", "send", "email"))
              assert(! isButtonAllowed(unsafeBtn), s"expected `$unsafeBtn` to be blocked in test mode")
          }
        }
      }
    }
  }
}
