/**
  * Copyright (C) 2026 Orbeon, Inc.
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
package org.orbeon.fr.e2e

import com.microsoft.playwright.{Browser, Playwright}
import org.orbeon.fr.DockerSupport
import org.orbeon.fr.DockerSupport.{eventuallyAsTry, removeContainerByName, runContainer}
import org.orbeon.fr.{ClientTestSupport, PlaywrightRuntimeConfig, TestCredentials}
import org.orbeon.oxf.externalcontext.Credentials
import org.scalatest.{BeforeAndAfterAll, Outcome}
import org.scalatest.funspec.{AnyFunSpecLike, FixtureAnyFunSpecLike}

import java.io.File
import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.Path
import java.util.UUID
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.jdk.OptionConverters.*
import scala.util.Try


/**
  * Shared container + Playwright coordinator for `EndToEndTest` (`E2e`).
  *
  * Starts at most one `E2eFormRunnerTomcat` container (with an isolated copy of `orbeon-demo.sqlite`
  * and `config-e2e`) and one Playwright `Browser` across all `E2eSpec` suites in a single test run,
  * and tears them down once via SBT's `Tests.Cleanup` (or JVM shutdown hook when invoked from an IDE).
  */
object E2eEnvironment {

  import Private.*

  val ContainerName: String =
    WorktreeSlotOpt.fold("E2eFormRunnerTomcat")(slot => s"E2eFormRunnerTomcat-$slot")

  val E2eServerExternalPort: Int =
    WorktreeSlotOpt.fold(8890)(slot => 8900 + (math.abs(slot.hashCode) % 80))

  val E2eSmtpPort        = 30250
  val E2eHttpCapturePort = 30251
  val TomcatImageName    = "tomcat:9.0.109-jdk17-temurin-noble"

  def serverUrl: String =
    PlaywrightRuntimeConfig.externalServerUrlOpt
      .getOrElse(s"http://localhost:$E2eServerExternalPort/orbeon")

  def browserOpt: Option[Browser] = synchronized {
    sharedBrowserOpt
  }

  def freshFormBuilderAdminCredentials(): Credentials =
    TestCredentials(
      username = s"fb-admin-${UUID.randomUUID()}",
      roles    = List("admin", "orbeon-admin", "orbeon-user")
    )

  def ensureStarted(): Unit = synchronized {
    PlaywrightRuntimeConfig.validateTargetConfig()
    registerShutdownHookOnce()

    if (! containerReady) {
      if (PlaywrightRuntimeConfig.externalServerUrlOpt.isEmpty) {
        val webappDir     = PlaywrightRuntimeConfig.acquireWebappDir()
        val tempSqliteOpt = PlaywrightRuntimeConfig.createIsolatedSqliteCopyIfPresent(webappDir)
        isolatedSqliteOpt = tempSqliteOpt

        val sqliteMount = tempSqliteOpt.toList.map { p =>
          mount(p.toAbsolutePath.toString, s"$ImageTomcatDir/webapps/orbeon/WEB-INF/orbeon-demo.sqlite", ro = false)
        }

        val mounts =
          List(
            mount(webappDir.toAbsolutePath.toString                                      , s"$ImageTomcatDir/webapps/orbeon", ro = false),
            mount(s"$$BASE_DIRECTORY/orbeon-war/jvm/src/test/resources/tomcat/orbeon.xml", s"$ImageTomcatDir/conf/Catalina/localhost/orbeon.xml"),
            mount(s"$LocalOrbeonResourcesDir/forms"                                      , s"$ImageTomcatDir/webapps/orbeon/WEB-INF/test-resources/forms"),
            mount(s"$LocalOrbeonResourcesDir/config-e2e"                                 , s"$ImageTomcatDir/webapps/orbeon/WEB-INF/test-resources/config"),
            mount(s"$LocalResourcesDir/tomcat/server.xml"                                , s"$ImageTomcatDir/conf/server.xml"),
            mount(s"$LocalResourcesDir/tomcat/setenv.sh"                                 , s"$ImageTomcatDir/bin/setenv.sh"),
          ) ::: sqliteMount ::: (if (new File(LicensePath).exists()) List(mount(LicensePath, "/root/.orbeon/license.xml")) else Nil)

        val tomcatXmx =
          sys.props.get("orbeon.test.tomcat-xmx")
            .orElse(sys.env.get("ORBEON_TEST_TOMCAT_XMX"))
            .map(_.trim)
            .filter(_.nonEmpty)
            .getOrElse("3g")

        val args = (
          List("-it", "--add-host=host.docker.internal:host-gateway", s"-e ORBEON_TOMCAT_XMX=$tomcatXmx") :::
          mounts                                                                                          :::
          List(s"-p $E2eServerExternalPort:8080")
        ).mkString(" ")
        val res  = runContainer(TomcatImageName, ContainerName, args, checkImageRunning = true)
        assert(res.isSuccess, s"Failed to start `$ContainerName`: ${res.failed.toOption.map(_.getMessage).getOrElse("")}")
        managedContainerStarted = true
      }

      val ready = waitForReady(serverUrl)
      assert(ready.isSuccess, s"Server at `$serverUrl` did not become ready: ${ready.failed.toOption.map(_.getMessage).getOrElse("")}")
      containerReady = true
    }

    if (sharedBrowserOpt.isEmpty) {
      val pw = Playwright.create()
      val br = PlaywrightRuntimeConfig.launchBrowser(pw)
      sharedPlaywrightOpt = Some(pw)
      sharedBrowserOpt    = Some(br)
    }
  }

  def shutdown(): Unit = synchronized {
    sharedBrowserOpt.foreach(b => Try(b.close()))
    sharedPlaywrightOpt.foreach(pw => Try(pw.close()))
    sharedBrowserOpt    = None
    sharedPlaywrightOpt = None

    if (managedContainerStarted) {
      Try(removeContainerByName(ContainerName))
      managedContainerStarted = false
    }

    PlaywrightRuntimeConfig.deleteIsolatedSqliteCopy(isolatedSqliteOpt)
    isolatedSqliteOpt = None
    PlaywrightRuntimeConfig.cleanupExtractedWebapp()
    containerReady    = false
  }

  private object Private {

    val WorktreeSlotOpt: Option[String] = {
      val normalized = DockerSupport.BaseDirectory.replace('\\', '/')
      val marker     = "/.worktrees/"
      val idx        = normalized.indexOf(marker)
      if (idx >= 0) {
        val name      = normalized.substring(idx + marker.length).takeWhile(_ != '/')
        val sanitized = name.replaceAll("[^A-Za-z0-9_-]", "-")
        Option.when(sanitized.nonEmpty)(sanitized)
      } else
        None
    }

    val LocalResourcesDir       = "$BASE_DIRECTORY/orbeon-war/jvm/src/test/resources"
    val LocalOrbeonResourcesDir = s"$LocalResourcesDir/resources"
    val ImageTomcatDir          = "/usr/local/tomcat"
    val LicensePath             = s"${System.getProperty("user.home")}/.orbeon/license.xml"

    var shutdownHookRegistered  = false
    var containerReady          = false
    var managedContainerStarted = false
    var isolatedSqliteOpt       : Option[Path]       = None
    var sharedPlaywrightOpt     : Option[Playwright] = None
    var sharedBrowserOpt        : Option[Browser]    = None

    def registerShutdownHookOnce(): Unit =
      if (! shutdownHookRegistered) {
        Runtime.getRuntime.addShutdownHook(new Thread(() => shutdown(), "orbeon-e2e-shutdown"))
        shutdownHookRegistered = true
      }

    def mount(src: String, dst: String, ro: Boolean = true): String =
      s"--mount type=bind,src=$src,dst=$dst${if (ro) ",ro" else ""}"

    def collectSetCookieHeaders(res: HttpResponse[?]): List[String] =
      res.headers().allValues("Set-Cookie").asScala.toList ++
        res.previousResponse().toScala.toList.flatMap(collectSetCookieHeaders)

    def waitForReady(targetServerUrl: String): Try[String] =
      eventuallyAsTry(interval = 5.seconds, timeout = 300.seconds) {
        val client = HttpClient.newBuilder()
          .followRedirects(HttpClient.Redirect.NORMAL)
          .connectTimeout(java.time.Duration.ofSeconds(30))
          .build()

        val request = HttpRequest.newBuilder()
          .uri(URI.create(s"$targetServerUrl/xforms-espresso/"))
          .timeout(java.time.Duration.ofSeconds(30))
          .GET()
          .build()

        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        assert(response.statusCode() == 200)
        collectSetCookieHeaders(response)
          .find(_.startsWith("JSESSIONID="))
          .getOrElse(throw new NoSuchElementException("No `JSESSIONID=` header found"))
      }
  }
}

abstract class E2eSpec
  extends FixtureAnyFunSpecLike
  with BeforeAndAfterAll
  with ClientTestSupport {

  type FixtureParam = Unit

  override def defaultLocalServerPort: Int =
    E2eEnvironment.E2eServerExternalPort

  override protected def sharedBrowserOpt: Option[Browser] =
    E2eEnvironment.browserOpt

  override protected def defaultFormBuilderCredentialsOpt: Option[Credentials] =
    Some(E2eEnvironment.freshFormBuilderAdminCredentials())

  override protected def beforeAll(): Unit = {
    super.beforeAll()
    E2eEnvironment.ensureStarted()
  }

  def withFixture(test: OneArgTest): Outcome =
    withFixture(test.toNoArgTest(()))
}

abstract class E2eFunSpec
  extends AnyFunSpecLike
  with BeforeAndAfterAll
  with ClientTestSupport {

  override def defaultLocalServerPort: Int =
    E2eEnvironment.E2eServerExternalPort

  override protected def sharedBrowserOpt: Option[Browser] =
    E2eEnvironment.browserOpt

  override protected def defaultFormBuilderCredentialsOpt: Option[Credentials] =
    Some(E2eEnvironment.freshFormBuilderAdminCredentials())

  override protected def beforeAll(): Unit = {
    super.beforeAll()
    E2eEnvironment.ensureStarted()
  }
}
