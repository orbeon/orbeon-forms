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
package org.orbeon.oxf.fr.persistence.relational.search

import org.orbeon.oxf.fr.persistence.relational.search.adt.{ControlQuery, Document, SearchLang, SearchRequest}
import org.orbeon.oxf.util.Logging.*
import org.orbeon.oxf.util.{DateUtils, IndentedLogger}
import org.orbeon.oxf.xml.XMLReceiver
import org.orbeon.scaxon.NodeConversions


object SearchResult {

  def outputResult(
    request   : SearchRequest,
    documents : List[Document],
    counts    : SearchLogic.SearchCounts,
    receiver  : XMLReceiver
  )(implicit
    indentedLogger: IndentedLogger
  ): Unit = {

    // Produce XML result
    val documentsElem =
      <documents search-total={counts.total.toString} search-drafts-total={counts.drafts.toString}>{
        documents.map(doc =>
          <document
            created             ={DateUtils.formatIsoDateTimeUtc(doc.metadata.createdTime.toInstant)}
            last-modified       ={DateUtils.formatIsoDateTimeUtc(doc.metadata.lastModifiedTime.toInstant)}
            created-by          ={doc.metadata.createdBy.map(_.username).map(xml.Text(_))}
            created-by-groupname={doc.metadata.createdBy.flatMap(_.groupname).map(xml.Text(_))}
            last-modified-by    ={doc.metadata.lastModifiedBy.map(_.username).map(xml.Text(_))}
            workflow-stage      ={doc.metadata.workflowStage.map(xml.Text(_))}
            name                ={doc.metadata.documentId}
            draft               ={doc.metadata.draft.toString}
            operations          ={doc.operations}>{

            <details>{
              request.queries.collect { case controlQuery: ControlQuery =>
                val controlValues = doc.values
                  // For all the values for the current doc, get the ones for the current column
                  .filter(_.control == controlQuery.path)
                  // Sort them in the order in which they appear in the document
                  .sortBy(_.pos)

                if (! controlValues.exists(_.lang.isDefined)) {
                  // Non-localized control (or repeated grid / un-reindexed data): comma-separated list
                  // to be compatible with 2016.1 and earlier
                  List(<detail path={controlQuery.path}>{controlValues.map(_.value).mkString(", ")}</detail>)
                } else {
                  request.lang match {
                    case SearchLang.None =>
                      List(<detail path={controlQuery.path}>{controlValues.map(_.value).mkString(", ")}</detail>)
                    case SearchLang.Specific(requestedLang) =>
                      val matching = controlValues.filter(_.lang.exists(_.equalsIgnoreCase(requestedLang)))
                      val selected =
                        if (matching.nonEmpty) {
                          matching
                        } else {
                          val firstLangOpt = controlValues.head.lang
                          controlValues.filter(_.lang == firstLangOpt)
                        }
                      val selectedLangOpt = selected.headOption.flatMap(_.lang)
                      List(
                        <detail path={controlQuery.path} xml:lang={selectedLangOpt.map(xml.Text(_))}>{
                          selected.map(_.value).mkString(", ")
                        }</detail>
                      )
                    case SearchLang.All =>
                      val langsInOrder = controlValues.map(_.lang).distinct
                      langsInOrder.map { langOpt =>
                        val columnValue = controlValues.filter(_.lang == langOpt).map(_.value).mkString(", ")
                        <detail path={controlQuery.path} xml:lang={langOpt.map(xml.Text(_))}>{columnValue}</detail>
                      }
                  }
                }
              }.flatten
            }</details>

          }</document>
        )
      }</documents>

    debug(s"search result: ${documentsElem.toString}")

    NodeConversions.elemToSAX(documentsElem, receiver)
  }

  def outputAroundResult(
    aroundResult: SearchLogic.AroundSearchResult,
    receiver    : XMLReceiver
  )(implicit
    indentedLogger: IndentedLogger
  ): Unit = {

    def docElem(relation: String, positioned: SearchLogic.PositionedDocument): xml.Elem = {
      val doc = positioned.document
      <document
        relation            ={relation}
        position            ={positioned.position.toString}
        created             ={DateUtils.formatIsoDateTimeUtc(doc.metadata.createdTime.toInstant)}
        last-modified       ={DateUtils.formatIsoDateTimeUtc(doc.metadata.lastModifiedTime.toInstant)}
        created-by          ={doc.metadata.createdBy.map(_.username).map(xml.Text(_))}
        created-by-groupname={doc.metadata.createdBy.flatMap(_.groupname).map(xml.Text(_))}
        last-modified-by    ={doc.metadata.lastModifiedBy.map(_.username).map(xml.Text(_))}
        workflow-stage      ={doc.metadata.workflowStage.map(xml.Text(_))}
        name                ={doc.metadata.documentId}
        draft               ={doc.metadata.draft.toString}
        operations          ={doc.operations}/>
    }

    val entries =
      aroundResult.first   .map(docElem("first",    _)).toList :::
      aroundResult.previous.map(docElem("previous", _)).toList :::
      aroundResult.current .map(docElem("current",  _)).toList :::
      aroundResult.next    .map(docElem("next",     _)).toList :::
      aroundResult.last    .map(docElem("last",     _)).toList

    val documentsElem =
      <documents
        search-total           ={aroundResult.total.toString}
        around-document-supported="true"
        current-position       ={aroundResult.currentPosition.map(_.toString).map(xml.Text(_))}>{
        entries
      }</documents>

    debug(s"search around result: ${documentsElem.toString}")

    NodeConversions.elemToSAX(documentsElem, receiver)
  }
}
