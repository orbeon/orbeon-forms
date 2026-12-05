/**
 * Copyright (C) 2016 Orbeon, Inc.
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
package org.orbeon.oxf.fr.persistence.test

import org.orbeon.io.IOUtils.*
import org.orbeon.oxf.externalcontext.Organization
import org.orbeon.oxf.fr.persistence.db.Connect
import org.orbeon.oxf.fr.persistence.relational.rest
import org.orbeon.oxf.test.{ResourceManagerSupport, XMLSupport}
import org.orbeon.oxf.util.{IndentedLogger, LoggerFactory}
import org.scalatest.funspec.AnyFunSpecLike

import java.sql.Connection

// Test organization-related code used by the REST API
class OrganizationTest extends ResourceManagerSupport with XMLSupport with AnyFunSpecLike {

  val CA = Organization(List("usa", "ca"))
  val SF = Organization(List("usa", "ca", "sf"))
  val PA = Organization(List("usa", "ca", "pa"))

  private implicit val Logger: IndentedLogger = new IndentedLogger(LoggerFactory.createLogger(classOf[OrganizationTest]), true)

  def recordsCount(connection: Connection): Int = {
    val Sql = "SELECT count(*) FROM orbeon_organization"
    useAndClose(connection.prepareStatement(Sql)) { statement =>
      useAndClose(statement.executeQuery()) { resultSet =>
        resultSet.next()
        resultSet.getInt(1)
      }
    }
  }

  def assertRecordsCountIs(connection: Connection, count: Int): Unit =
    assert(recordsCount(connection) === count)

  describe("Organization persistence") {

    // Basic test: write organization and read it back
    it("must create and read organizations") {
    Connect.withOrbeonTables("create and read") { (connection, provider) =>
      List(CA, SF).foreach { writtenOrganization =>
        val orgId = rest.OrganizationSupport.createIfNecessary(connection, provider, writtenOrganization)
        val readOrganization = rest.OrganizationSupport.read(connection, orgId)
        assert(readOrganization.get === writtenOrganization)
      }
    }
  }

    it("must return empty when organization is not found") {
    Connect.withOrbeonTables("create and read") { (connection, provider) =>
      rest.OrganizationSupport.createIfNecessary(connection, provider, CA)
      val read = rest.OrganizationSupport.read(connection, rest.OrganizationId(42))
      assert(read.isEmpty)
    }
  }

    // We reuse the record for an organization
    it("must reuse existing organization records") {
    Connect.withOrbeonTables("create read") { (connection, provider) =>

      rest.OrganizationSupport.createIfNecessary(connection, provider, CA)
      assertRecordsCountIs(connection, 2)

      // Testing the "if necessary" part
      rest.OrganizationSupport.createIfNecessary(connection, provider, CA)
      assertRecordsCountIs(connection, 2)
    }
  }
  }
}
