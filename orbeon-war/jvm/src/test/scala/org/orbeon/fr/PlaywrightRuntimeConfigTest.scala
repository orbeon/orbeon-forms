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
package org.orbeon.fr

import org.orbeon.oxf.common.Version
import org.scalatest.funspec.AnyFunSpecLike

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.zip.{ZipEntry, ZipOutputStream}
import scala.util.Using


class PlaywrightRuntimeConfigTest extends AnyFunSpecLike {

  import Private.*

  describe("PlaywrightRuntimeConfig external WAR, distribution ZIP, and webapp directory resolution") {

    it("extracts a direct `.war` archive (including from a path with spaces), isolates its SQLite DB, and cleans up") {
      withTempSandbox { sandbox =>
        val dirWithSpaces = Files.createDirectories(sandbox.resolve("ci download folder"))
        val warFile       = dirWithSpaces.resolve("orbeon.war")
        Files.write(warFile, buildWarBytes(sqlitePayload = "ci-war-sqlite-bytes"))

        val resolved = PlaywrightRuntimeConfig.resolveOrExtractWebapp(warFile)
        try {
          assert(resolved.temporaryRootOpt.contains(resolved.webappDir))
          assert(! resolved.webappDir.toString.exists(_.isWhitespace))
          assert(Files.isRegularFile(resolved.webappDir.resolve("WEB-INF/web.xml")))
          assert(Files.isDirectory(resolved.webappDir.resolve("WEB-INF/test-resources/forms")))
          assert(Files.isDirectory(resolved.webappDir.resolve("WEB-INF/test-resources/config")))

          val isolatedSqliteOpt = PlaywrightRuntimeConfig.createIsolatedSqliteCopyIfPresent(resolved.webappDir)
          try {
            assert(isolatedSqliteOpt.isDefined)
            val sqliteContent = Files.readString(isolatedSqliteOpt.get, StandardCharsets.UTF_8)
            assert(sqliteContent == "ci-war-sqlite-bytes")
          } finally {
            PlaywrightRuntimeConfig.deleteIsolatedSqliteCopy(isolatedSqliteOpt)
          }
        } finally {
          resolved.temporaryRootOpt.foreach(PlaywrightRuntimeConfig.deleteRecursivelyQuietly)
        }

        assert(! Files.exists(resolved.webappDir))
      }
    }

    it("extracts `orbeon.war` nested inside a CI distribution `.zip` archive") {
      withTempSandbox { sandbox =>
        val distZip = sandbox.resolve("orbeon-2026.1.202612310123-PE.zip")
        val warBytes = buildWarBytes(sqlitePayload = "dist-zip-sqlite-bytes")
        writeZipFile(
          distZip,
          List(
            "orbeon-2026.1.202612310123-PE/README.md"            -> "Orbeon Forms".getBytes(StandardCharsets.UTF_8),
            "orbeon-2026.1.202612310123-PE/orbeon-embedding.war" -> "not-the-main-war".getBytes(StandardCharsets.UTF_8),
            "orbeon-2026.1.202612310123-PE/orbeon.war"           -> warBytes
          )
        )

        val resolved = PlaywrightRuntimeConfig.resolveOrExtractWebapp(distZip)
        try {
          assert(resolved.temporaryRootOpt.contains(resolved.webappDir))
          assert(Files.isRegularFile(resolved.webappDir.resolve("WEB-INF/web.xml")))
          assert(
            Files.readString(resolved.webappDir.resolve("WEB-INF/orbeon-demo.sqlite"), StandardCharsets.UTF_8) ==
              "dist-zip-sqlite-bytes"
          )
        } finally {
          resolved.temporaryRootOpt.foreach(PlaywrightRuntimeConfig.deleteRecursivelyQuietly)
        }

        assert(! Files.exists(resolved.webappDir))
      }
    }

    it("uses an already-exploded webapp directory in place without marking it for deletion") {
      withTempSandbox { sandbox =>
        val exploded = Files.createDirectories(sandbox.resolve("exploded-webapp"))
        Files.createDirectories(exploded.resolve("WEB-INF"))
        Files.writeString(exploded.resolve("WEB-INF/web.xml"), "<web-app/>", StandardCharsets.UTF_8)

        val resolved = PlaywrightRuntimeConfig.resolveOrExtractWebapp(exploded)
        assert(resolved.webappDir == exploded.toAbsolutePath.normalize())
        assert(resolved.temporaryRootOpt.isEmpty)
        assert(Files.isDirectory(exploded.resolve("WEB-INF/test-resources/forms")))
        assert(Files.isDirectory(exploded.resolve("WEB-INF/test-resources/config")))
      }
    }

    it("detects edition and version metadata from `WEB-INF/lib/orbeon-core.jar`") {
      withTempSandbox { sandbox =>
        // 1. Real `BuildInfo` classes copied from the current classpath
        val realBuildInfoDir = Files.createDirectories(sandbox.resolve("webapp-buildinfo/WEB-INF/lib"))
        val buildInfoEntries =
          List(
            "org/orbeon/oxf/common/BuildInfo.class",
            "org/orbeon/oxf/common/BuildInfo$.class"
          ).flatMap { res =>
            Option(getClass.getClassLoader.getResourceAsStream(res)).map { in =>
              res -> Using.resource(in)(_.readAllBytes())
            }
          }
        assert(buildInfoEntries.size == 2)
        writeZipFile(realBuildInfoDir.resolve("orbeon-core.jar"), buildInfoEntries)

        val detectedReal = PlaywrightRuntimeConfig.detectWebappBuildInfoOpt(sandbox.resolve("webapp-buildinfo"))
        assert(detectedReal.contains((Version.VersionNumber, Version.Edition)))

        // 2. Fallback edition detection when only `CEVersion.class` or `PEVersion.class` is present
        val ceLibDir = Files.createDirectories(sandbox.resolve("webapp-ce/WEB-INF/lib"))
        writeZipFile(
          ceLibDir.resolve("orbeon-core.jar"),
          List("org/orbeon/oxf/common/CEVersion.class" -> Array[Byte](0))
        )
        assert(PlaywrightRuntimeConfig.detectWebappBuildInfoOpt(sandbox.resolve("webapp-ce")).exists(_._2 == "CE"))

        val peLibDir = Files.createDirectories(sandbox.resolve("webapp-pe/WEB-INF/lib"))
        writeZipFile(
          peLibDir.resolve("orbeon-core.jar"),
          List(
            "org/orbeon/oxf/common/CEVersion.class" -> Array[Byte](0),
            "org/orbeon/oxf/common/PEVersion.class" -> Array[Byte](0)
          )
        )
        assert(PlaywrightRuntimeConfig.detectWebappBuildInfoOpt(sandbox.resolve("webapp-pe")).exists(_._2 == "PE"))
      }
    }

    it("caches `acquireResolvedWebapp`, respects `isTargetPE` for CE WARs, and cleans up via `cleanupExtractedWebapp`") {
      withTempSandbox { sandbox =>
        val ceWar = sandbox.resolve("orbeon-ce.war")
        val coreJarBytes = buildZipBytes(
          List("org/orbeon/oxf/common/CEVersion.class" -> Array[Byte](0))
        )
        writeZipFile(
          ceWar,
          List(
            "WEB-INF/web.xml"            -> "<web-app/>".getBytes(StandardCharsets.UTF_8),
            "WEB-INF/lib/orbeon-core.jar" -> coreJarBytes
          )
        )

        withSystemProperties(Map("orbeon.test.war" -> Some(ceWar.toString), "orbeon.test.external-url" -> None)) {
          try {
            val first  = PlaywrightRuntimeConfig.acquireResolvedWebapp()
            val second = PlaywrightRuntimeConfig.acquireResolvedWebapp()
            assert(first.webappDir == second.webappDir)
            assert(Files.isDirectory(first.webappDir))
            assert(! PlaywrightRuntimeConfig.isTargetPE("http://localhost:8890/orbeon"))

            PlaywrightRuntimeConfig.cleanupExtractedWebapp()
            assert(! Files.exists(first.webappDir))
          } finally {
            PlaywrightRuntimeConfig.cleanupExtractedWebapp()
          }
        }
      }
    }

    it("rejects missing paths, non-WAR directories/archives, zip-slip entries, and conflicting target properties") {
      withTempSandbox { sandbox =>
        assertThrows[IllegalArgumentException] {
          PlaywrightRuntimeConfig.resolveOrExtractWebapp(sandbox.resolve("does-not-exist.war"))
        }

        val emptyDir = Files.createDirectories(sandbox.resolve("empty-dir"))
        assertThrows[IllegalArgumentException] {
          PlaywrightRuntimeConfig.resolveOrExtractWebapp(emptyDir)
        }

        val unrelatedZip = sandbox.resolve("unrelated.zip")
        writeZipFile(unrelatedZip, List("hello.txt" -> "world".getBytes(StandardCharsets.UTF_8)))
        assertThrows[IllegalArgumentException] {
          PlaywrightRuntimeConfig.resolveOrExtractWebapp(unrelatedZip)
        }

        val zipSlipWar = sandbox.resolve("zip-slip.war")
        writeZipFile(
          zipSlipWar,
          List(
            "WEB-INF/web.xml" -> "<web-app/>".getBytes(StandardCharsets.UTF_8),
            "../escaped.txt"  -> "nope".getBytes(StandardCharsets.UTF_8)
          )
        )
        assertThrows[IllegalArgumentException] {
          PlaywrightRuntimeConfig.resolveOrExtractWebapp(zipSlipWar)
        }
        assert(! Files.exists(sandbox.resolve("escaped.txt")))

        withSystemProperties(
          Map(
            "orbeon.test.war"          -> Some(unrelatedZip.toString),
            "orbeon.test.external-url" -> Some("http://localhost:8890/orbeon")
          )
        ) {
          assertThrows[IllegalArgumentException] {
            PlaywrightRuntimeConfig.validateTargetConfig()
          }
        }
      }
    }
  }

  private object Private {

    def withTempSandbox[T](body: Path => T): T = {
      val dir = Files.createTempDirectory("orbeon-playwright-config-test-")
      try {
        body(dir)
      } finally {
        PlaywrightRuntimeConfig.deleteRecursivelyQuietly(dir)
      }
    }

    def withSystemProperties[T](overrides: Map[String, Option[String]])(body: => T): T = {
      val previous = overrides.keys.map(k => k -> sys.props.get(k)).toMap
      try {
        overrides.foreach {
          case (k, Some(v)) => sys.props.put(k, v)
          case (k, None)    => sys.props.remove(k)
        }
        body
      } finally {
        previous.foreach {
          case (k, Some(v)) => sys.props.put(k, v)
          case (k, None)    => sys.props.remove(k)
        }
      }
    }

    def buildZipBytes(entries: List[(String, Array[Byte])]): Array[Byte] = {
      val baos = new ByteArrayOutputStream()
      Using.resource(new ZipOutputStream(baos)) { zos =>
        entries.foreach { case (name, bytes) =>
          zos.putNextEntry(new ZipEntry(name))
          zos.write(bytes)
          zos.closeEntry()
        }
      }
      baos.toByteArray
    }

    def writeZipFile(path: Path, entries: List[(String, Array[Byte])]): Unit =
      Files.write(path, buildZipBytes(entries))

    def buildWarBytes(sqlitePayload: String): Array[Byte] =
      buildZipBytes(
        List(
          "WEB-INF/web.xml"            -> "<web-app/>".getBytes(StandardCharsets.UTF_8),
          "WEB-INF/orbeon-demo.sqlite" -> sqlitePayload.getBytes(StandardCharsets.UTF_8)
        )
      )
  }
}
