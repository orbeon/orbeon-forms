package org.orbeon.fr

import org.orbeon.fr.DockerSupport.removeContainerByName
import org.scalatest.*
import org.scalatest.funspec.FixtureAnyFunSpecLike


class AllClientTest
  extends FixtureAnyFunSpecLike
  with BeforeAndAfterAll
  with ClientTestSupport
  with FormRunnerApiTests
  with NumberControlTests
  with AttachmentTests
  with FormBuilderSmokeTests {

  val ContainerName      = "FormRunnerTomcat"
  val ServerExternalPort = 8888
  val OrbeonServerUrl    = externalServerUrlOpt.getOrElse(s"http://localhost:$ServerExternalPort/orbeon")

  type FixtureParam = Unit

  override protected def beforeAll(): Unit = {
    super.beforeAll()
    if (externalServerUrlOpt.isEmpty) {
      val r = runTomcatContainer(
        containerName     = ContainerName,
        port              = ServerExternalPort,
        checkImageRunning = true,
        network           = None,
        configDirectory   = DefaultConfigDirectory
      )
      assert(r.isSuccess)
    }
    assert(waitForServerCookie(None, OrbeonServerUrl).isSuccess)
  }

  override protected def afterAll(): Unit =
    try {
      closePlaywright()
      if (externalServerUrlOpt.isEmpty)
        removeContainerByName(ContainerName)
      PlaywrightRuntimeConfig.cleanupExtractedWebapp()
    } finally {
      super.afterAll()
    }

  def withFixture(test: OneArgTest): Outcome =
    withFixture(test.toNoArgTest(()))
}
