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
package org.orbeon.oxf.fr.persistence.relational.search.part

import org.orbeon.oxf.fr.persistence.relational.Provider
import org.orbeon.oxf.fr.persistence.relational.Statement.*
import org.orbeon.oxf.fr.persistence.relational.search.adt.SearchRequest

object freeTextFilterPart {

  def apply(request: SearchRequest): StatementPart =
    request.freeTextSearchTerms match {

      case Nil =>
        NilPart

      case terms =>
        val xmlContainsClause = Provider.xmlContains(request.provider)
        val conditionSql =
          terms match {
            case _ :: Nil => xmlContainsClause
            case _        => terms.map(_ => xmlContainsClause).mkString("(", " OR ", ")")
          }
        StatementPart(
          sql =
            s"""|AND d.id = c.data_id
                |AND $conditionSql
                |""".stripMargin,
          setters =
            terms.map { term =>
              val param = Provider.xmlContainsParam(request.provider, term)
              ((ps, i) => ps.setString(i, param)): Setter
            }
        )
    }
}
