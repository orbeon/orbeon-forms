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

import org.orbeon.oxf.externalcontext.{Credentials, CredentialsSerializer, Organization, ParametrizedRole, SimpleRole, UserAndGroup, UserRole}


object TestCredentials {

  val DefaultCredentialsHeaderName = "My-Credentials-Header"

  def apply(
    username         : String,
    roles            : List[String]           = Nil,
    groupOpt         : Option[String]         = None,
    organizations    : List[List[String]]     = Nil,
    parametrizedRoles: List[(String, String)] = Nil
  ): Credentials = {
    val allRoles: List[UserRole] =
      roles.map(SimpleRole.apply) ++
        parametrizedRoles.map { case (roleName, orgName) => ParametrizedRole(roleName, orgName) }

    Credentials(
      userAndGroup  = UserAndGroup(username, groupOpt),
      roles         = allRoles,
      organizations = organizations.map(Organization.apply)
    )
  }

  def toHeaderPair(
    credentials: Credentials,
    headerName : String = DefaultCredentialsHeaderName
  ): (String, String) =
    headerName -> CredentialsSerializer.serializeCredentials(credentials, encodeForHeader = true)

  val Admin : Credentials = apply(username = "admin",        roles = List("admin", "orbeon-admin", "orbeon-user"))
  val Clerk : Credentials = apply(username = "clerk",        roles = List("clerk"))
  val Sales : Credentials = apply(username = "orbeon-sales", roles = List("orbeon-user", "orbeon-sales"))
  val User  : Credentials = apply(username = "orbeon-user",  roles = List("orbeon-user"))
}
