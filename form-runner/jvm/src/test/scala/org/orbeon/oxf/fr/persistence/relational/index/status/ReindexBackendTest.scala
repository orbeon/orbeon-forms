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
package org.orbeon.oxf.fr.persistence.relational.index.status

import org.orbeon.oxf.util.{IndentedLogger, LoggerFactory}
import org.scalatest.funspec.AnyFunSpecLike

import scala.collection.mutable


class ReindexBackendTest extends AnyFunSpecLike {

  private implicit val Logger: IndentedLogger =
    new IndentedLogger(LoggerFactory.createLogger(classOf[ReindexBackendTest]))

  describe("Backend.reindexingProviders") {

    it("must transition through Indexing for each provider and finish in Stopped") {
      val observedStatuses = mutable.ListBuffer.empty[(String, Status)]

      Backend.reindexingProviders(List("sqlite", "postgresql"), provider => {
        observedStatuses += ((provider, StatusStore.getStatus))
      })

      assert(observedStatuses.toList == List(
        "sqlite"     -> Status.Indexing("sqlite",     Count(current = 1, total = 2), documentCount = None),
        "postgresql" -> Status.Indexing("postgresql", Count(current = 2, total = 2), documentCount = None)
      ))
      assert(StatusStore.getStatus == Status.Stopped)
    }

    it("must skip remaining providers when Stopping is requested and finish in Stopped") {
      val indexedProviders = mutable.ListBuffer.empty[String]

      Backend.reindexingProviders(List("sqlite", "postgresql"), provider => {
        indexedProviders += provider
        StatusStore.setStatus(Status.Stopping)
      })

      assert(indexedProviders.toList == List("sqlite"))
      assert(StatusStore.getStatus == Status.Stopped)
    }

    it("must reset StatusStore to Stopped when indexProvider throws an exception") {
      val failure = new RuntimeException("SQLITE_BUSY")

      val caught = intercept[RuntimeException] {
        Backend.reindexingProviders(List("sqlite", "postgresql"), _ => throw failure)
      }

      assert(caught eq failure)
      assert(StatusStore.getStatus == Status.Stopped)
    }
  }
}
