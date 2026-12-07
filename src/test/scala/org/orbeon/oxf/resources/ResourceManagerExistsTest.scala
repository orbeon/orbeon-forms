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
package org.orbeon.oxf.resources

import org.orbeon.oxf.externalcontext.WebAppContext
import org.scalatest.funspec.AnyFunSpecLike

import java.io.{ByteArrayInputStream, InputStream}
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util as ju
import scala.collection.mutable


class ResourceManagerExistsTest extends AnyFunSpecLike {

  private def withTempDir[T](body: java.nio.file.Path => T): T = {
    val dir = Files.createTempDirectory("orbeon-rm-exists-test-")
    try {
      body(dir)
    } finally {
      Files.walk(dir)
        .sorted(java.util.Comparator.reverseOrder())
        .forEach(p => Files.deleteIfExists(p))
    }
  }

  describe("FilesystemResourceManagerImpl.exists") {
    it("must return true for readable files and false for directories and missing paths") {
      withTempDir { tempDir =>
        val subDir = Files.createDirectories(tempDir.resolve("xbl/orbeon/example"))
        Files.write(subDir.resolve("example.xbl"), "<xbl/>".getBytes(StandardCharsets.UTF_8))
        Files.write(subDir.resolve("file with spaces.xml"), "<a/>".getBytes(StandardCharsets.UTF_8))

        val props = new ju.HashMap[String, AnyRef]()
        props.put(FilesystemResourceManagerFactory.SANDBOX_DIRECTORY_PROPERTY, tempDir.toAbsolutePath.toString)
        val rm = new FilesystemResourceManagerImpl(props)

        assert(rm.exists("/xbl/orbeon/example/example.xbl"))
        assert(rm.exists("/xbl/orbeon/example/file%20with%20spaces.xml"))
        assert(! rm.exists("/xbl/orbeon/example"))
        assert(! rm.exists("/xbl/orbeon/missing/missing.xbl"))
      }
    }
  }

  describe("WebAppResourceManagerImpl.exists") {
    it("must check real-path files and directories without opening streams") {
      withTempDir { tempDir =>
        val resourcesRoot = Files.createDirectories(tempDir.resolve("WEB-INF/resources/xbl/orbeon/foo"))
        Files.write(resourcesRoot.resolve("foo.xbl"), "<xbl/>".getBytes(StandardCharsets.UTF_8))

        var streamCalls = 0

        val ctx = new WebAppContext {
          def getContextPath: String = ""
          def getRealPath(s: String): String =
            tempDir.resolve(s.stripPrefix("/")).toAbsolutePath.toString
          def getResource(s: String): URL = null
          def getResourceAsStream(s: String): InputStream = {
            streamCalls += 1
            null
          }
          val initParameters: Map[String, String] = Map.empty
          val attributes: mutable.Map[String, AnyRef] = mutable.LinkedHashMap.empty
          def log(message: String, throwable: Throwable): Unit = ()
          def log(message: String): Unit = ()
        }

        val props = new ju.HashMap[String, AnyRef]()
        props.put(WebAppResourceManagerImpl.WEB_APP_CONTEXT_KEY, ctx)
        props.put(WebAppResourceManagerImpl.ROOT_DIR, "/WEB-INF/resources")
        val rm = new WebAppResourceManagerImpl(props)

        assert(rm.exists("/xbl/orbeon/foo/foo.xbl"))
        assert(! rm.exists("/xbl/orbeon/foo"))
        assert(! rm.exists("/xbl/orbeon/missing/missing.xbl"))
        assert(streamCalls == 0)
      }
    }

    it("must fall back to WebAppContext.getResource when getRealPath returns null (packed WAR)") {
      val existingPath = "/WEB-INF/resources/xbl/orbeon/packed/packed.xbl"
      val dirPath      = "/WEB-INF/resources/xbl/orbeon/packed"

      val ctx = new WebAppContext {
        def getContextPath: String = ""
        def getRealPath(s: String): String = null
        def getResource(s: String): URL =
          s match {
            case `existingPath` => new URL("file:/virtual/packed.xbl")
            case `dirPath`      => new URL("file:/virtual/packed/")
            case _              => null
          }
        def getResourceAsStream(s: String): InputStream =
          s match {
            case `existingPath` => new ByteArrayInputStream("<xbl/>".getBytes(StandardCharsets.UTF_8))
            case _              => null
          }
        val initParameters: Map[String, String] = Map.empty
        val attributes: mutable.Map[String, AnyRef] = mutable.LinkedHashMap.empty
        def log(message: String, throwable: Throwable): Unit = ()
        def log(message: String): Unit = ()
      }

      val props = new ju.HashMap[String, AnyRef]()
      props.put(WebAppResourceManagerImpl.WEB_APP_CONTEXT_KEY, ctx)
      props.put(WebAppResourceManagerImpl.ROOT_DIR, "/WEB-INF/resources")
      val rm = new WebAppResourceManagerImpl(props)

      assert(rm.exists("/xbl/orbeon/packed/packed.xbl"))
      assert(! rm.exists("/xbl/orbeon/packed"))
      assert(! rm.exists("/xbl/orbeon/packed/missing.xbl"))
    }
  }

  describe("ClassLoaderResourceManagerImpl.exists") {
    it("must handle classpath files, JAR entries, directories, and missing resources") {
      val rm = new ClassLoaderResourceManagerImpl(new ju.HashMap[String, AnyRef]())

      // Classpath file from compiled classes
      assert(rm.exists("/org/orbeon/oxf/resources/ClassLoaderResourceManagerImpl.class"))
      // Directory on classpath must return false
      assert(! rm.exists("/org/orbeon/oxf/resources"))
      // Entry inside a dependency JAR on the classpath (ScalaTest)
      assert(rm.exists("/org/scalatest/funspec/AnyFunSpecLike.class"))
      // Directory inside a dependency JAR on the classpath must return false
      assert(! rm.exists("/org/scalatest/funspec"))
      // Non-existent resource
      assert(! rm.exists("/org/orbeon/oxf/resources/DoesNotExist12345.xml"))
    }
  }
}
