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
package org.orbeon.oxf.fr.persistence.relational.rest

import org.orbeon.oxf.fr.persistence.relational.*
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.CoreUtils.*

import java.sql.{Connection, PreparedStatement, Timestamp}


object SqlSupport {

  def tableName(request: CrudRequest, master: Boolean = false): String =
    Seq(
      Some("orbeon_form"),
      request.forForm                   option "_definition",
      request.forData                   option "_data",
      request.forAttachment && ! master option "_attach"
    ).flatten.mkString

  // List of columns that identify a row
  def idColumns(req: CrudRequest): List[String] =
    List(
      Some("app"),
      Some("form"),
      req.forForm       option "form_version",
      req.forData       option "document_id",
      req.forData       option "draft",
      req.forAttachment option "file_name"
    ).flatten

  def joinColumns(cols: Seq[String], t1: String, t2: String): String =
    cols.map(c => s"$t1.$c = $t2.$c").mkString(" AND ")

  private val NoopCleanup: () => Unit = () => ()

  private type ParamSetterFunc = (Connection, PreparedStatement, Int) => (() => Unit)

  private def param[T](setter: PreparedStatement => (Int, T) => Unit, value: => T): ParamSetterFunc =
    (_, ps: PreparedStatement, i: Int) => {
      setter(ps)(i, value)
      NoopCleanup
    }

  case class Col(
    name                   : String,
    placeholder            : String,
    paramSetter            : ParamSetterFunc
  )

  def insertCols(
    req                    : CrudRequest,
    reqBodyOpt             : Option[RequestReader.Body],
    delete                 : Boolean,
    versionToSet           : Int,
    currentTimestamp       : Timestamp,
    currentUserOrganization: => Option[OrganizationId]
  )(implicit
    propertySet            : PropertySet
  ): List[Col]  = {

    val xmlCol = Provider.xmlColUpdate(req.provider)
    val xmlVal = Provider.xmlValUpdate(req.provider)
    val isFormDefinition = req.forForm && ! req.forAttachment
    val organizationToSet = req.forData match {
      case false => None
      case true  => req.existingRow match {
        case Some(row) => row.organization
        case None      => currentUserOrganization.map(_.underlying)
      }
    }

    val (xmlOpt, metadataOpt) =
      if (! delete && ! req.forAttachment) {
        RequestReader.dataAndMetadataAsString(reqBodyOpt, req.provider, metadata = !req.forData)
      } else {
        (None, None)
      }

    List(
      Col(
        name          = "created",
        placeholder   = "?",
        paramSetter   = param(_.setTimestamp, req.existingRow.map(_.createdTime).map(Timestamp.from).getOrElse(currentTimestamp))
      ),
      Col(
        name          = "last_modified_time",
        placeholder   = "?",
        paramSetter   = param(_.setTimestamp, currentTimestamp)
      ),
      Col(
        name          = "last_modified_by",
        placeholder   = "?",
        paramSetter   = param(_.setString, req.username.orNull)
      ),
      Col(
        name          = "app",
        placeholder   = "?",
        paramSetter   = param(_.setString, req.appForm.app)
      ),
      Col(
        name          = "form",
        placeholder   = "?",
        paramSetter   = param(_.setString, req.appForm.form)
      ),
      Col(
        name          = "form_version",
        placeholder   = "?",
        paramSetter   = param(_.setInt, versionToSet)
      )
    ) ::: (
      req.forData && req.dataPart.get.stage.isDefined list
        Col(
          name          = "stage",
          placeholder   = "?",
          paramSetter   = param(_.setString, req.dataPart.get.stage.get)
        )
    ) ::: (
      req.forData list
        Col(
          name          = "document_id",
          placeholder   = "?",
          paramSetter   = param(_.setString, req.dataPart.get.documentId)
        )
    ) ::: List(
      Col(
        name          = "deleted",
        placeholder   = "?",
        paramSetter   = param(_.setString, if (delete) "Y" else "N")
      )
    ) ::: (
      req.forData list
        Col(
          name          = "draft",
          placeholder   = "?",
          paramSetter   = param(_.setString, if (req.dataPart.get.isDraft) "Y" else "N")
        )
    ) ::: (
      req.forAttachment list
        Col(
          name          = "file_name",
          placeholder   = "?",
          paramSetter   = param(_.setString, req.filename.get)
        )
    ) ::: (
      req.forAttachment list
        Col(
          name          = "file_content",
          placeholder   = "?",
          paramSetter   = (_, ps: PreparedStatement, i: Int) => {
            if (delete) {
              ps.setBytes(i, null)
            } else {
              req.bodyStreamOpt match {
                case None =>
                  ps.setBytes(i, null)
                case Some(is) =>
                  req.contentLengthOpt match {
                    case Some(len) if (req.provider != Provider.SQLite && req.provider != Provider.PostgreSQL) || len <= Int.MaxValue =>
                      ps.setBinaryStream(i, is, len)
                    case _ =>
                      ps.setBinaryStream(i, is)
                  }
              }
            }
            NoopCleanup
          }
        )
    ) ::: (
      req.forAttachment list
        Col(
          name          = "hash_algorithm",
          placeholder   = "?",
          paramSetter   = param(_.setString, req.hashAlgorithm.orNull)
        )
    ) ::: (
      req.forAttachment list
        Col(
          name          = "hash_value",
          placeholder   = "?",
          paramSetter   = param(_.setString, req.hashValue.orNull)
        )
    ) ::: (
      isFormDefinition list
        Col(
          name          = "form_metadata",
          placeholder   = "?",
          paramSetter   = param(_.setString, metadataOpt.orNull)
        )
    ) ::: (
      req.forData list
        Col(
          name          = "username",
          placeholder   = "?",
          paramSetter   = param(_.setString, req.existingRow.flatMap(_.createdBy).map(_.username).getOrElse(req.username.orNull))
        )
    ) ::: (
      req.forData list
        Col(
          name          = "groupname",
          placeholder   = "?",
          paramSetter   = param(_.setString, req.existingRow.flatMap(_.createdBy).flatMap(_.groupname).getOrElse(req.groupname.orNull))
        )
    ) ::: (
      organizationToSet.isDefined list
        Col(
          name          = "organization_id",
          placeholder   = "?",
          paramSetter   = param(_.setInt, organizationToSet.get)
        )
    ) ::: (
      xmlOpt.toList.map { xml =>
        Col(
          name          = xmlCol,
          placeholder   = xmlVal,
          paramSetter   = (connection, ps, i) => Provider.setXmlUpdateParam(req.provider, connection, ps, i, xml)
        )
      }
    ) ::: Nil
  }
}
