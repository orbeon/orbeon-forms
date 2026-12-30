package org.orbeon.fr

import com.microsoft.playwright.*
import com.microsoft.playwright.options.{ColorScheme, Cookie, SelectOption, WaitForSelectorState}
import org.orbeon.fr.DockerSupport.{BaseDirectory, eventually, eventuallyAsTry, removeContainerByName, runContainer}
import org.orbeon.oxf.externalcontext.Credentials
import org.orbeon.oxf.util.StringUtils.*
import org.scalatest.Suite

import java.io.File
import java.net.{HttpCookie, URI}
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.{Files, Path, Paths, StandardCopyOption}
import java.nio.file.attribute.PosixFilePermissions
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.Try
import scala.util.control.NonFatal


class DocumentApi(page: Page) {

  def getValue(controlId: String): Option[String] =
    Option(
      page.evaluate(
        "([id]) => ORBEON.xforms.Document.getValue(id)",
        java.util.Arrays.asList(controlId)
      ).asInstanceOf[String]
    )

  def setValue(controlId: String, newValue: Any): Unit =
    page.evaluate(
      "([id, v]) => ORBEON.xforms.Document.setValue(id, v)",
      java.util.Arrays.asList(controlId, newValue)
    )
}

class AjaxServer(page: Page) {
  def waitForAllEventsProcessed(): Unit =
    page.evaluate("() => ORBEON.xforms.AjaxClient.allEventsProcessedP()")
}

class FormRunnerWizardAPI(page: Page) {
  def focus(controlName: String): Unit =
    page.evaluate(
      "([name]) => ORBEON.fr.API.wizard.focus(name)",
      java.util.Arrays.asList(controlName)
    )
}

class FormRunnerForm(page: Page) {

  def findControlsByName(controlName: String): List[ElementHandle] = {
    val arrayHandle = page.evaluateHandle(
      "([name]) => ORBEON.fr.API.getForm().findControlsByName(name)",
      java.util.Arrays.asList(controlName)
    )
    arrayHandle.getProperties.values().asScala.flatMap(h => Option(h.asElement())).toList
  }

  def setControlValue(controlName: String, controlValue: Any, index: Option[Int] = None): Option[Unit] = {
    val resolved = page.evaluate(
      """([name, value, idx]) => {
        |  const p = ORBEON.fr.API.getForm().setControlValue(name, value, idx !== null ? idx : undefined);
        |  return p !== undefined ? p.then(() => true) : false;
        |}""".stripMargin,
      java.util.Arrays.asList(controlName, controlValue, index.map(Int.box).orNull)
    ).asInstanceOf[Boolean]
    if (resolved) Some(()) else None
  }

  def setControlValue(controlName: String, controlValue: Any, index: Int): Option[Unit] =
    setControlValue(controlName, controlValue, Some(index))

  def activateControl(controlName: String, index: Option[Int] = None): Option[Unit] = {
    val resolved = page.evaluate(
      """([name, idx]) => {
        |  const p = ORBEON.fr.API.getForm().activateControl(name, idx !== null ? idx : undefined);
        |  return p !== undefined ? p.then(() => true) : false;
        |}""".stripMargin,
      java.util.Arrays.asList(controlName, index.map(Int.box).orNull)
    ).asInstanceOf[Boolean]
    if (resolved) Some(()) else None
  }

  def activateControl(controlName: String, index: Int): Option[Unit] =
    activateControl(controlName, Some(index))

  def getControlValue(controlName: String, index: Option[Int] = None): Option[String] =
    Option(
      page.evaluate(
        """([name, idx]) => {
          |  const v = ORBEON.fr.API.getForm().getControlValue(name, idx !== null ? idx : undefined);
          |  return v !== undefined ? v : null;
          |}""".stripMargin,
        java.util.Arrays.asList(controlName, index.map(Int.box).orNull)
      ).asInstanceOf[String]
    )

  def getControlValue(controlName: String, index: Int): Option[String] =
    getControlValue(controlName, Some(index))
}

class FormRunnerApi(page: Page) {
  def getForm: FormRunnerForm = new FormRunnerForm(page)
  def isSameFormReference: Boolean =
    page.evaluate("() => ORBEON.fr.API.getForm() === ORBEON.fr.API.getForm()").asInstanceOf[Boolean]
  val wizard: FormRunnerWizardAPI = new FormRunnerWizardAPI(page)
}

case class XFormsWindow(page: Page, documentAPI: DocumentApi, ajaxServer: AjaxServer) {
  def close(): Unit = page.context().close()
}

object XFormsWindow {
  def apply(page: Page): XFormsWindow =
    XFormsWindow(
      page        = page,
      documentAPI = new DocumentApi(page),
      ajaxServer  = new AjaxServer(page)
    )
}

case class FormRunnerWindow(xformsWindow: XFormsWindow, formRunnerApi: FormRunnerApi)

object FormRunnerWindow {
  def apply(page: Page): FormRunnerWindow =
    FormRunnerWindow(
      xformsWindow  = XFormsWindow(page),
      formRunnerApi = new FormRunnerApi(page)
    )
}

object PlaywrightDomSupport {

  implicit class ElementHandleOps(private val elem: ElementHandle) extends AnyVal {
    def querySelectorT(selector: String): ElementHandle =
      Option(elem.querySelector(selector)).get

    def querySelectorOpt(selector: String): Option[ElementHandle] =
      Option(elem.querySelector(selector))

    def querySelectorAllT(selector: String): List[ElementHandle] =
      elem.querySelectorAll(selector).asScala.toList

    def hasClass(className: String): Boolean =
      elem.evaluate("(el, c) => el.classList.contains(c)", className).asInstanceOf[Boolean]

    def id: String =
      Option(elem.getAttribute("id")).getOrElse("")

    def value: String =
      elem.inputValue()

    def value_=(v: String): Unit =
      elem.evaluate("(el, v) => { el.value = v; }", v)

    def blur(): Unit =
      elem.evaluate("el => el.blur()")
  }

  implicit class PageOps(private val page: Page) extends AnyVal {
    def querySelectorT(selector: String): ElementHandle =
      Option(page.querySelector(selector)).get

    def querySelectorOpt(selector: String): Option[ElementHandle] =
      Option(page.querySelector(selector))

    def querySelectorAllT(selector: String): List[ElementHandle] =
      page.querySelectorAll(selector).asScala.toList
  }
}

object PlaywrightRuntimeConfig {

  import Private.*

  def externalServerUrlOpt: Option[String] =
    propOrEnv("orbeon.test.external-url", "ORBEON_TEST_EXTERNAL_URL")

  def browserName: String =
    propOrEnv("orbeon.test.browser", "ORBEON_TEST_BROWSER").map(_.toLowerCase).getOrElse("chromium")

  def headless: Boolean =
    propOrEnv("orbeon.test.headless", "ORBEON_TEST_HEADLESS").forall(_.toBoolean)

  def slowMoMs: Double =
    propOrEnv("orbeon.test.slowmo", "ORBEON_TEST_SLOWMO").flatMap(_.toDoubleOption).getOrElse(0.0)

  // Values: "on-failure" (default), "always", "off"
  def traceMode: String =
    propOrEnv("orbeon.test.trace", "ORBEON_TEST_TRACE").map(_.toLowerCase).getOrElse("on-failure")

  def tracingEnabled: Boolean =
    traceMode != "off"

  // Values: "off" (default), "on-failure", "always" (with "true" -> "always" and "false" -> "off" aliases)
  def videoMode: String =
    propOrEnv("orbeon.test.video", "ORBEON_TEST_VIDEO").map(_.toLowerCase) match {
      case None | Some("off" | "false") => "off"
      case Some("on-failure")           => "on-failure"
      case Some("always" | "true")      => "always"
      case Some(other)                  =>
        throw new IllegalArgumentException(
          s"Unsupported `orbeon.test.video`: `$other` (expected off, on-failure, or always)"
        )
    }

  def videoEnabled: Boolean =
    videoMode != "off"

  def launchBrowser(pw: Playwright): Browser = {
    val launchOptions = new BrowserType.LaunchOptions()
      .setHeadless(headless)
    if (slowMoMs > 0.0)
      launchOptions.setSlowMo(slowMoMs)

    browserName match {
      case "chromium" => pw.chromium().launch(launchOptions)
      case "firefox"  => pw.firefox().launch(launchOptions)
      case "webkit"   => pw.webkit().launch(launchOptions)
      case other      => throw new IllegalArgumentException(s"Unsupported `orbeon.test.browser`: `$other` (expected chromium, firefox, or webkit)")
    }
  }

  def createIsolatedSqliteCopyIfPresent(): Option[Path] = {
    val sourceSqlite = Paths.get(BaseDirectory, "orbeon-war", "jvm", "target", "webapp", "WEB-INF", "orbeon-demo.sqlite")
    if (Files.exists(sourceSqlite)) {
      val tempDir    = Files.createTempDirectory("orbeon-playwright-sqlite-")
      val tempSqlite = tempDir.resolve("orbeon-demo.sqlite")
      Files.copy(sourceSqlite, tempSqlite, StandardCopyOption.REPLACE_EXISTING)
      Try(Files.setPosixFilePermissions(tempDir,    PosixFilePermissions.fromString("rwxrwxrwx")))
      Try(Files.setPosixFilePermissions(tempSqlite, PosixFilePermissions.fromString("rw-rw-rw-")))
      Some(tempSqlite)
    } else {
      None
    }
  }

  def deleteIsolatedSqliteCopy(sqlitePathOpt: Option[Path]): Unit =
    sqlitePathOpt.foreach { sqlitePath =>
      Try(Files.deleteIfExists(sqlitePath))
      Option(sqlitePath.getParent).foreach(dir => Try(Files.deleteIfExists(dir)))
    }

  private object Private {
    def propOrEnv(propName: String, envName: String): Option[String] =
      sys.props.get(propName).orElse(sys.env.get(envName)).flatMap(_.trimAllToOpt)
  }
}

trait ClientTestSupport {

  self: Suite =>

  import Private.*

  val TomcatImageName         = "tomcat:9.0.109-jdk17-temurin-noble"
  val LocalResourcesDir       = "$BASE_DIRECTORY/orbeon-war/jvm/src/test/resources"
  val LocalOrbeonResourcesDir = s"$LocalResourcesDir/resources"
  val ImageTomcatDir          = "/usr/local/tomcat"
  val ImageResourcesDir       = s"$ImageTomcatDir/webapps/orbeon/WEB-INF/resources"
  val DefaultConfigDirectory  = "config"
  val E2eConfigDirectory      = "config-e2e"

  val CookieTimeout           = 300.seconds
  val RequestTimeout          = 120.seconds
  val PageLoadTimeout         = 120.seconds
  val ActionTimeout           = 20.seconds

  def externalServerUrlOpt: Option[String] =
    PlaywrightRuntimeConfig.externalServerUrlOpt

  def defaultLocalServerPort: Int =
    ServerExternalPort

  def resolvedOrbeonServerUrl: String =
    externalServerUrlOpt.getOrElse(s"http://localhost:$defaultLocalServerPort/orbeon")

  protected def sharedBrowserOpt: Option[Browser] = None

  def withFormRunnerSession[T](body: => T): T = {
    val sessionCookie = waitForServerCookie(None, resolvedOrbeonServerUrl)
    assert(sessionCookie.isSuccess)
    body
  }

  /**
    * Open an isolated `BrowserContext` + `Page` (with optional `My-Credentials-Header` authentication,
    * viewport, color scheme, and automatic failure trace capture) without navigating automatically,
    * so callers can attach `onDialog` / `onPageError` handlers, check `403`/`404` status responses,
    * or hold multiple concurrent user contexts open simultaneously.
    */
  def withBrowserPage[T](
    credentialsOpt : Option[Credentials] = None,
    extraHeaders   : Map[String, String] = Map.empty,
    viewportOpt    : Option[(Int, Int)]  = Some((1440, 900)),
    colorSchemeOpt : Option[ColorScheme] = None,
    hasTouch       : Boolean             = false,
    acceptDownloads: Boolean             = true,
    label          : String              = "page"
  )(
    body          : Page => T
  ): T = {
    assert(waitForServerCookie(None, resolvedOrbeonServerUrl).isSuccess)

    val browser        = sharedBrowserOpt.getOrElse(ensureBrowser())
    val contextOptions = new Browser.NewContextOptions()
      .setTimezoneId("America/Los_Angeles")
      .setAcceptDownloads(acceptDownloads)

    if (hasTouch)
      contextOptions.setHasTouch(true)
    viewportOpt.foreach { case (w, h) => contextOptions.setViewportSize(w, h) }
    colorSchemeOpt.foreach(contextOptions.setColorScheme)
    val videoTempDirOpt = configureVideoRecordingIfEnabled(contextOptions, viewportOpt)

    val mergedHeaders =
      extraHeaders ++ credentialsOpt.map(c => TestCredentials.toHeaderPair(c)).toMap
    if (mergedHeaders.nonEmpty)
      contextOptions.setExtraHTTPHeaders(mergedHeaders.asJava)

    val context = browser.newContext(contextOptions)
    videoTempDirOpt.foreach(dir => contextVideoTempDirs.put(context, dir))

    if (PlaywrightRuntimeConfig.tracingEnabled)
      context.tracing().start(
        new Tracing.StartOptions()
          .setScreenshots(true)
          .setSnapshots(true)
      )

    val page = context.newPage()
    page.setDefaultTimeout(ActionTimeout.toMillis.toDouble)
    page.setDefaultNavigationTimeout(PageLoadTimeout.toMillis.toDouble)
    page.onConsoleMessage(msg => println(s"[Browser Console] ${msg.text()}"))
    page.onPageError(err => println(s"[Browser PageError] $err"))

    var failed = false
    try {
      body(page)
    } catch {
      case NonFatal(t) =>
        failed = true
        throw t
    } finally {
      stopTracingAndCloseContext(context, s"${self.suiteName}-$label", failed)
    }
  }

  def navigateToXFormsPage(page: Page, pathToLoad: String): (Response, XFormsWindow) = {
    val response = navigateGetWithTransientRetry(page, resolvedOrbeonServerUrl + pathToLoad)
    page.waitForSelector(".orbeon")
    page.waitForFunction("() => typeof ORBEON !== 'undefined' && typeof ORBEON.xforms !== 'undefined'")
    val xformsWindow = XFormsWindow(page)
    xformsWindow.ajaxServer.waitForAllEventsProcessed()
    (response, xformsWindow)
  }

  def withFormReady[T](
    app            : String,
    form           : String,
    mode           : String              = "new",
    queryStringOpt : Option[String]      = None,
    timezoneIdOpt  : Option[String]      = None,
    credentialsOpt : Option[Credentials] = None,
    extraHeaders   : Map[String, String] = Map.empty,
    viewportOpt    : Option[(Int, Int)]  = None,
    colorSchemeOpt : Option[ColorScheme] = None
  )(
    body           : FormRunnerWindow => T
  ): T = {
    // Only pre-seed an unauthenticated `/xforms-espresso/` cookie when running unauthenticated;
    // authenticated contexts should establish their session with `My-Credentials-Header` from the first request.
    val sessionCookieOpt =
      if (credentialsOpt.isDefined) {
        assert(waitForServerCookie(None, resolvedOrbeonServerUrl).isSuccess)
        None
      } else {
        val sessionCookie = waitForServerCookie(None, resolvedOrbeonServerUrl)
        assert(sessionCookie.isSuccess)
        sessionCookie.toOption
      }

    val path   = s"/fr/$app/$form/$mode" + queryStringOpt.map(qs => s"?$qs").getOrElse("")
    val page   = loadDocumentViaPlaywright(
      pathToLoad     = path,
      serverUrl      = resolvedOrbeonServerUrl,
      sessionCookie  = sessionCookieOpt,
      timezoneIdOpt  = timezoneIdOpt,
      credentialsOpt = credentialsOpt,
      extraHeaders   = extraHeaders,
      viewportOpt    = viewportOpt,
      colorSchemeOpt = colorSchemeOpt
    )
    val window = FormRunnerWindow(page)

    var failed = false
    try {
      // Wait until there is a form returned by the API
      eventually(1.second, 10.seconds) {
        assert(page.evaluate("() => Boolean(ORBEON.fr && ORBEON.fr.API && ORBEON.fr.API.getForm())").asInstanceOf[Boolean])
      }
      body(window)
    } catch {
      case NonFatal(t) =>
        failed = true
        throw t
    } finally {
      stopTracingAndCloseContext(page.context(), s"${self.suiteName}-$app-$form-$mode", failed)
    }
  }

  protected def defaultFormBuilderCredentialsOpt: Option[Credentials] = None

  def withNewFormBuilderForm[T](body: FormRunnerWindow => T): T =
    withNewFormBuilderForm(
      appNameOpt     = None,
      formNameOpt    = None,
      titleOpt       = None,
      credentialsOpt = defaultFormBuilderCredentialsOpt
    )(body)

  def withNewFormBuilderForm[T](
    appNameOpt    : Option[String],
    formNameOpt   : Option[String],
    titleOpt      : Option[String]      = None,
    credentialsOpt: Option[Credentials] = defaultFormBuilderCredentialsOpt
  )(
    body          : FormRunnerWindow => T
  ): T =
    withFormReady(
      app            = "orbeon",
      form           = "builder",
      mode           = "new",
      credentialsOpt = credentialsOpt,
      viewportOpt    = Some((1440, 900))
    ) { window =>
      val page       = window.xformsWindow.page
      val ajaxServer = window.xformsWindow.ajaxServer

      ajaxServer.waitForAllEventsProcessed()

      val newFormDialog = page.locator("dialog.fb-dialog-form-settings[open]")
      newFormDialog.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE))

      // If metadata was supplied and the template chooser is active, advance to the form name & details tab first
      if (appNameOpt.nonEmpty || formNameOpt.nonEmpty || titleOpt.nonEmpty) {
        val detailsBtn = newFormDialog.locator("[id*='fb-form-details-button'] button").first()
        if (detailsBtn.isVisible) {
          detailsBtn.click()
          ajaxServer.waitForAllEventsProcessed()
        }

        appNameOpt.foreach { appName =>
          val appInput   = newFormDialog.locator("[id*='fb-app-name-input'] input").first()
          val appSelect1 = newFormDialog.locator("[id*='fb-app-name-select1'] select").first()
          if (appInput.isVisible) {
            appInput.fill(appName)
            appInput.blur()
            ajaxServer.waitForAllEventsProcessed()
          } else if (appSelect1.isVisible) {
            appSelect1.focus()
            appSelect1.selectOption(new SelectOption().setLabel(appName))
            appSelect1.blur()
            ajaxServer.waitForAllEventsProcessed()
          }
        }
        formNameOpt.foreach { formName =>
          val formInput = newFormDialog.locator("[id*='fb-form-name-input'] input").first()
          if (formInput.isVisible) {
            formInput.fill(formName)
            formInput.blur()
            ajaxServer.waitForAllEventsProcessed()
          }
        }
        titleOpt.foreach { title =>
          val titleInput = newFormDialog.locator("[id*='fb-title-input'] input").first()
          if (titleInput.isVisible) {
            titleInput.fill(title)
            titleInput.blur()
            ajaxServer.waitForAllEventsProcessed()
          }
        }
      }

      newFormDialog.locator("[id*='fb-continue-button'] button").first().click()
      ajaxServer.waitForAllEventsProcessed()
      newFormDialog.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN))

      // `dialog-form-settings` opens on top of `fr-found-document-dialog` in the HTML `<dialog>` top layer,
      // so dismiss any autosaved-drafts prompt once `dialog-form-settings` closes.
      val foundDocDialog = page.locator("dialog[id*='fr-found-document-dialog'][open]")
      if (foundDocDialog.isVisible) {
        foundDocDialog
          .locator(".xforms-case-selected button")
          .filter(new Locator.FilterOptions().setHasText("Start from scratch"))
          .first()
          .click()
        ajaxServer.waitForAllEventsProcessed()
        foundDocDialog.waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN))
      }

      page.locator(".fr-grid-td").first().waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.VISIBLE))

      body(window)
    }

  protected def runTomcatContainer(
    containerName    : String,
    port             : Int,
    checkImageRunning: Boolean,
    network          : Option[String],
    configDirectory  : String,
    isolateSqlite    : Boolean = true
  ): Try[List[String]] = {

    val sqliteMountList =
      if (isolateSqlite) {
        val copiedOpt = PlaywrightRuntimeConfig.createIsolatedSqliteCopyIfPresent()
        copiedOpt.foreach(p => isolatedSqlitePaths = p :: isolatedSqlitePaths)
        copiedOpt.toList.map { tempSqlite =>
          mount(tempSqlite.toAbsolutePath.toString, s"$ImageTomcatDir/webapps/orbeon/WEB-INF/orbeon-demo.sqlite", ro = false)
        }
      } else {
        Nil
      }

    val mounts =
      List(
        mount(s"$$BASE_DIRECTORY/orbeon-war/jvm/target/webapp"                       , s"$ImageTomcatDir/webapps/orbeon", ro = false),
        mount(s"$$BASE_DIRECTORY/orbeon-war/jvm/src/test/resources/tomcat/orbeon.xml", s"$ImageTomcatDir/conf/Catalina/localhost/orbeon.xml"),
        mount(s"$LocalOrbeonResourcesDir/forms"                                      , s"$ImageTomcatDir/webapps/orbeon/WEB-INF/test-resources/forms"),
        mount(s"$LocalOrbeonResourcesDir/$configDirectory"                           , s"$ImageTomcatDir/webapps/orbeon/WEB-INF/test-resources/config"),
        mount(s"$LocalResourcesDir/tomcat/server.xml"                                , s"$ImageTomcatDir/conf/server.xml"),
        mount(s"$LocalResourcesDir/tomcat/setenv.sh"                                 , s"$ImageTomcatDir/bin/setenv.sh"),
      ) ::: sqliteMountList ::: (if (licenseFileExists) List(mount(LicensePath, "/root/.orbeon/license.xml")) else Nil)

    val args = (
      network.map(n => s"--network=$n").toList :::
      List("-it")                              :::
      mounts                                   :::
      List(s"-p $port:8080")
    ).mkString(" ")

    runContainer(
      TomcatImageName,
      containerName,
      args,
      checkImageRunning
    )
  }

  protected def cleanupIsolatedSqliteCopies(): Unit = {
    isolatedSqlitePaths.foreach(p => PlaywrightRuntimeConfig.deleteIsolatedSqliteCopy(Some(p)))
    isolatedSqlitePaths = Nil
  }

  def withRunTomcatContainer[T](containerName: String, port: Int, checkImageRunning: Boolean, network: Option[String])(block: => T): T = {
    val r = runTomcatContainer(containerName, port, checkImageRunning, network, configDirectory = DefaultConfigDirectory)
    assert(r.isSuccess)
    try {
      block
    } finally {
      removeContainerByName(containerName)
      cleanupIsolatedSqliteCopies()
    }
  }

  def withRunContainer[T](image: String, containerName: String, params: String, checkImageRunning: Boolean)(block: => T): T = {
    val r = runContainer(image, containerName, params, checkImageRunning)
    assert(r.isSuccess, s"Failed to start `$containerName`: ${r.failed.toOption.map(_.getMessage).getOrElse("")}")
    try {
      block
    } finally {
      removeContainerByName(containerName)
    }
  }

  def simpleServerRequest(
    urlToLoad     : String,
    sessionCookie : Option[String]      = None,
    extraHeaders  : Map[String, String] = Map.empty
  ): HttpResponse[String] = {
    val client = HttpClient.newBuilder()
      .followRedirects(HttpClient.Redirect.NORMAL)
      .connectTimeout(java.time.Duration.ofSeconds(RequestTimeout.toSeconds))
      .build()

    val requestBuilder = HttpRequest.newBuilder()
      .uri(URI.create(urlToLoad))
      .timeout(java.time.Duration.ofSeconds(RequestTimeout.toSeconds))
      .GET()

    sessionCookie.foreach(c => requestBuilder.header("Cookie", c))
    extraHeaders.foreach { case (k, v) => requestBuilder.header(k, v) }

    val response = client.send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString())
    assert(response.statusCode() == 200)
    response
  }

  def loadDocumentViaPlaywright(
    pathToLoad    : String,
    serverUrl     : String,
    sessionCookie : Option[String]      = None,
    timezoneIdOpt : Option[String]      = None,
    credentialsOpt: Option[Credentials] = None,
    extraHeaders  : Map[String, String] = Map.empty,
    viewportOpt   : Option[(Int, Int)]  = None,
    colorSchemeOpt: Option[ColorScheme] = None
  ): Page = {
    val browser = sharedBrowserOpt.getOrElse(ensureBrowser())
    val contextOptions = new Browser.NewContextOptions()
      .setTimezoneId(timezoneIdOpt.getOrElse("America/Los_Angeles"))

    viewportOpt.foreach { case (w, h) => contextOptions.setViewportSize(w, h) }
    colorSchemeOpt.foreach(contextOptions.setColorScheme)
    val videoTempDirOpt = configureVideoRecordingIfEnabled(contextOptions, viewportOpt)

    val mergedHeaders =
      extraHeaders ++ credentialsOpt.map(c => TestCredentials.toHeaderPair(c)).toMap
    if (mergedHeaders.nonEmpty)
      contextOptions.setExtraHTTPHeaders(mergedHeaders.asJava)

    val context = browser.newContext(contextOptions)
    videoTempDirOpt.foreach(dir => contextVideoTempDirs.put(context, dir))

    if (PlaywrightRuntimeConfig.tracingEnabled)
      context.tracing().start(
        new Tracing.StartOptions()
          .setScreenshots(true)
          .setSnapshots(true)
      )

    try {
      sessionCookie.foreach { cookieHeader =>
        HttpCookie.parse(cookieHeader).asScala.headOption.foreach { httpCookie =>
          val serverUri   = URI.create(serverUrl)
          val defaultPath = Option(serverUri.getPath).flatMap(_.trimAllToOpt).getOrElse("/orbeon")
          val pwCookie    = new Cookie(httpCookie.getName, httpCookie.getValue)
            .setDomain(serverUri.getHost)
            .setPath(Option(httpCookie.getPath).getOrElse(defaultPath))
          context.addCookies(java.util.Collections.singletonList(pwCookie))
        }
      }

      val page = context.newPage()
      page.setDefaultTimeout(ActionTimeout.toMillis.toDouble)
      page.setDefaultNavigationTimeout(PageLoadTimeout.toMillis.toDouble)
      page.onConsoleMessage(msg => println(s"[Browser Console] ${msg.text()}"))
      page.onPageError(err => println(s"[Browser PageError] $err"))

      navigateGetWithTransientRetry(page, serverUrl + pathToLoad)
      page.waitForSelector(".orbeon")
      page.waitForFunction("() => typeof ORBEON !== 'undefined' && typeof ORBEON.xforms !== 'undefined'")
      page
    } catch {
      case NonFatal(t) =>
        stopTracingAndCloseContext(context, s"${self.suiteName}-load-failure", failed = true)
        throw t
    }
  }

  protected def stopTracingAndCloseContext(context: BrowserContext, label: String, failed: Boolean): Unit = {
    val timestamp     = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS"))
    val sanitizedName = label.replaceAll("[^a-zA-Z0-9._-]+", "_")

    try {
      if (PlaywrightRuntimeConfig.tracingEnabled) {
        val shouldSaveTrace =
          PlaywrightRuntimeConfig.traceMode == "always" ||
            (PlaywrightRuntimeConfig.traceMode == "on-failure" && failed)

        if (shouldSaveTrace) {
          val tracesDir = Paths.get(BaseDirectory, "orbeon-war", "jvm", "target", "playwright-traces")
          Files.createDirectories(tracesDir)
          val tracePath = tracesDir.resolve(s"$sanitizedName-$timestamp.zip")
          context.tracing().stop(new Tracing.StopOptions().setPath(tracePath))
          println(s"[Playwright Trace] Saved trace to ${tracePath.toAbsolutePath}")
        } else {
          context.tracing().stop()
        }
      }
    } finally {
      // Playwright flushes and finalizes `.webm` video files only when the `BrowserContext` closes
      Try(context.close())
      finalizeRecordedVideos(context, sanitizedName, timestamp, failed)
    }
  }

  protected def closePlaywright(): Unit = {
    browserOpt.foreach(b => Try(b.close()))
    playwrightOpt.foreach(pw => Try(pw.close()))
    browserOpt    = None
    playwrightOpt = None
    cleanupIsolatedSqliteCopies()
    cleanupVideoTempDirs()
  }

  // NOTE: While we retry new server sessions may be created if we hit another server
  def waitForServerCookie(serverPrefix: Option[String], serverUrl: String): Try[String] =
    eventuallyAsTry(interval = 5.seconds, timeout = CookieTimeout) {
      val res              = simpleServerRequest(s"$serverUrl/xforms-espresso/")
      val setCookieHeaders = collectSetCookieHeaders(res)
      val HeaderStart      = s"JSESSIONID=${serverPrefix.map(_ + '~').getOrElse("")}"

      setCookieHeaders
        .find(_.startsWith(HeaderStart))
        .getOrElse(throw new NoSuchElementException(s"No `$HeaderStart` header found"))
    }

  private object Private {

    val ServerExternalPort = 8888
    val LicensePath        = s"${System.getProperty("user.home")}/.orbeon/license.xml"

    var playwrightOpt       : Option[Playwright]                       = None
    var browserOpt          : Option[Browser]                          = None
    var isolatedSqlitePaths : List[Path]                               = Nil
    val contextVideoTempDirs: java.util.Map[BrowserContext, Path]      = new java.util.IdentityHashMap[BrowserContext, Path]()

    def configureVideoRecordingIfEnabled(
      contextOptions: Browser.NewContextOptions,
      viewportOpt   : Option[(Int, Int)]
    ): Option[Path] =
      if (PlaywrightRuntimeConfig.videoEnabled) {
        val tempDir = Files.createTempDirectory("orbeon-playwright-video-")
        contextOptions.setRecordVideoDir(tempDir)
        val (videoWidth, videoHeight) = viewportOpt.getOrElse((1280, 720))
        contextOptions.setRecordVideoSize(videoWidth, videoHeight)
        Some(tempDir)
      } else {
        None
      }

    def finalizeRecordedVideos(
      context      : BrowserContext,
      sanitizedName: String,
      timestamp    : String,
      failed       : Boolean
    ): Unit =
      Option(contextVideoTempDirs.remove(context)).foreach { tempDir =>
        try {
          val shouldSaveVideo =
            PlaywrightRuntimeConfig.videoMode == "always" ||
              (PlaywrightRuntimeConfig.videoMode == "on-failure" && failed)

          if (shouldSaveVideo && Files.isDirectory(tempDir)) {
            val recordedFiles = {
              val stream = Files.list(tempDir)
              try {
                stream.iterator().asScala.toList
                  .filter(p => Files.isRegularFile(p) && p.getFileName.toString.endsWith(".webm"))
                  .sortBy(p => Try(Files.getLastModifiedTime(p).toMillis).getOrElse(0L))
              } finally {
                stream.close()
              }
            }

            if (recordedFiles.nonEmpty) {
              val videosDir = Paths.get(BaseDirectory, "orbeon-war", "jvm", "target", "playwright-videos")
              Files.createDirectories(videosDir)
              recordedFiles.zipWithIndex.foreach { case (srcWebm, idx) =>
                val tabSuffix = if (recordedFiles.size > 1) s"-tab${idx + 1}" else ""
                val destPath  = videosDir.resolve(s"$sanitizedName-$timestamp$tabSuffix.webm")
                Files.move(srcWebm, destPath, StandardCopyOption.REPLACE_EXISTING)
                println(s"[Playwright Video] Saved video to ${destPath.toAbsolutePath}")
              }
            }
          }
        } finally {
          deleteDirectoryQuietly(tempDir)
        }
      }

    def cleanupVideoTempDirs(): Unit = {
      contextVideoTempDirs.values().asScala.toList.foreach(deleteDirectoryQuietly)
      contextVideoTempDirs.clear()
    }

    def deleteDirectoryQuietly(dir: Path): Unit =
      if (Files.exists(dir)) {
        val streamOpt = Try(Files.list(dir)).toOption
        streamOpt.foreach { stream =>
          try {
            stream.iterator().asScala.toList.foreach(p => Try(Files.deleteIfExists(p)))
          } finally {
            stream.close()
          }
        }
        Try(Files.deleteIfExists(dir))
      }

    def ensureBrowser(): Browser =
      browserOpt.getOrElse {
        val pw = Playwright.create()
        val br = PlaywrightRuntimeConfig.launchBrowser(pw)
        playwrightOpt = Some(pw)
        browserOpt    = Some(br)
        br
      }

    def licenseFileExists: Boolean =
      new File(LicensePath).exists()

    def mount(src: String, dst: String, ro: Boolean = true): String =
      s"--mount type=bind,src=$src,dst=$dst${if (ro) ",ro" else ""}"

    def collectSetCookieHeaders(res: HttpResponse[?]): List[String] =
      res.headers().allValues("Set-Cookie").asScala.toList ++
        res.previousResponse().toScala.toList.flatMap(collectSetCookieHeaders)

    private val TransientNavigationErrors: List[String] =
      List(
        "net::ERR_ABORTED",
        "net::ERR_EMPTY_RESPONSE",
        "net::ERR_SOCKET_NOT_CONNECTED",
        "net::ERR_CONNECTION_RESET"
      )

    /**
      * Retry an idempotent initial `GET` page navigation on transient Chromium/Docker socket aborts
      * (such as headed Chromium cancelling an immediate `goto` while committing a new window's initial
      * `about:blank` document with video screencast recording active).
      */
    def navigateGetWithTransientRetry(page: Page, targetUrl: String, maxAttempts: Int = 3): Response = {
      var attempt = 1
      while (true) {
        try {
          return page.navigate(targetUrl)
        } catch {
          case e: PlaywrightException
              if attempt < maxAttempts &&
                 Option(e.getMessage).exists(msg => TransientNavigationErrors.exists(msg.contains)) =>
            println(s"[Playwright Retry] Transient navigation failure on `$targetUrl` (attempt $attempt/$maxAttempts): ${e.getMessage.linesIterator.nextOption().getOrElse("")}")
            attempt += 1
            page.waitForTimeout(250.0)
        }
      }
      throw new IllegalStateException("Unreachable")
    }
  }
}
