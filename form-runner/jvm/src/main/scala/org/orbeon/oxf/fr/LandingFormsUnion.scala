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
package org.orbeon.oxf.fr

import org.orbeon.oxf.fr.persistence.relational.form.adt.*
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.NodeConversions.elemToNodeInfo

import java.time.Instant
import scala.collection.mutable
import scala.collection.mutable.ListBuffer


object LandingFormsUnion {

  import Private.*

  case class UnifiedFormRow(
    publishedOpt         : Option[Form],
    inProgressOpt        : Option[InProgressFormSummary],
    hasUnpublishedChanges: Boolean
  ) {
    def isPublished: Boolean = publishedOpt.isDefined

    def app: String =
      publishedOpt.map(_.appForm.app).orElse(inProgressOpt.map(_.app)).getOrElse("")

    def form: String =
      publishedOpt.map(_.appForm.form).orElse(inProgressOpt.map(_.form)).getOrElse("")

    def effectiveLastModifiedOpt: Option[Instant] =
      (publishedOpt.flatMap(_.localMetadataOpt.map(_.lastModifiedTime)), inProgressOpt.map(_.lastModifiedTime)) match {
        case (Some(p), Some(f)) => Some(if (f.isAfter(p)) f else p)
        case (p @ Some(_), None) => p
        case (None, f @ Some(_)) => f
        case (None, None)        => None
      }

    def effectiveCreatedOpt: Option[Instant] =
      publishedOpt
        .flatMap(_.localMetadataOpt.flatMap(_.created))
        .orElse(inProgressOpt.flatMap(_.createdTimeOpt))

    def effectiveLastModifiedByOpt: Option[String] =
      (publishedOpt.flatMap(_.localMetadataOpt), inProgressOpt) match {
        case (Some(pm), Some(f)) if f.lastModifiedTime.isAfter(pm.lastModifiedTime) =>
          f.lastModifiedByOpt.orElse(pm.lastModifiedByOpt)
        case (Some(pm), Some(f)) =>
          pm.lastModifiedByOpt.orElse(f.lastModifiedByOpt)
        case (Some(pm), None) =>
          pm.lastModifiedByOpt
        case (None, Some(f)) =>
          f.lastModifiedByOpt
        case (None, None) =>
          None
      }

    def effectiveVersion: Int =
      publishedOpt.map(_.version.version).getOrElse(0)

    def effectiveTitle(lang: String): String = {
      val publishedTitleOpt =
        publishedOpt.flatMap(_.localMetadataOpt).flatMap { m =>
          m.title.get(lang).flatMap(_.trimAllToOpt)
            .orElse(m.title.values.flatMap(_.trimAllToOpt).headOption)
        }
      publishedTitleOpt
        .orElse(inProgressOpt.flatMap(_.titleOpt).flatMap(_.trimAllToOpt))
        .getOrElse(form)
    }

    def allTitles: Iterable[String] =
      publishedOpt.flatMap(_.localMetadataOpt).toList.flatMap(_.title.values).filter(_.nonAllBlank) ++
      inProgressOpt.flatMap(_.titleOpt).filter(_.nonAllBlank).toList
  }

  case class UnifiedFormsResponse(
    rows             : Seq[UnifiedFormRow],
    searchTotal      : Int,
    latestModifiedOpt: Option[Instant]
  ) {
    def toElem(lang: String, includeAuthoringLinks: Boolean): xml.Elem = {
      val baseElem =
        <forms search-total={searchTotal.toString}>{
          rows.map(rowToXml(_, lang, includeAuthoringLinks))
        }</forms>

      latestModifiedOpt.fold(baseElem)(dt => baseElem % Form.attribute("latest-modified", dt.toString))
    }

    def toXML(lang: String, includeAuthoringLinks: Boolean): NodeInfo =
      elemToNodeInfo(toElem(lang, includeAuthoringLinks))
  }

  def mergeAndPaginate(
    publishedForms       : Seq[Form],
    inProgressForms      : Seq[InProgressFormSummary],
    includeInProgress    : Boolean,
    includeAuthoringLinks: Boolean,
    queryOpt             : Option[String],
    sortQuery            : SortQuery[?],
    languageOpt          : Option[String],
    paginationOpt        : Option[Pagination]
  ): UnifiedFormsResponse = {

    val lang        = languageOpt.flatMap(_.trimAllToOpt).getOrElse("en")
    val matchableFb = if (includeInProgress || includeAuthoringLinks) inProgressForms else Nil

    val consumedIds = mutable.Set.empty[String]
    val fbByDocId   = matchableFb.map(f => f.documentId -> f).toMap
    val fbByAppForm = matchableFb.groupBy(f => (f.app, f.form))

    // Pass 1: Exact provenance match (`<source-document-id>` + matching `(app, form)`)
    val pass1Matched = mutable.Map.empty[Int, InProgressFormSummary]
    publishedForms.zipWithIndex.foreach { case (pub, idx) =>
      for {
        meta        <- pub.localMetadataOpt
        sourceDocId <- meta.sourceDocumentIdOpt
        fb          <- fbByDocId.get(sourceDocId)
        if ! consumedIds.contains(fb.documentId) && fb.app == pub.appForm.app && fb.form == pub.appForm.form
      } locally {
        consumedIds += fb.documentId
        pass1Matched += idx -> fb
      }
    }

    // Pass 2: Legacy match (forms published without `<source-document-id>`)
    val pass2Matched = mutable.Map.empty[Int, InProgressFormSummary]
    publishedForms.zipWithIndex.foreach { case (pub, idx) =>
      if (! pass1Matched.contains(idx)) {
        val hasSourceDocId = pub.localMetadataOpt.exists(_.sourceDocumentIdOpt.isDefined)
        if (! hasSourceDocId) {
          val candidates =
            fbByAppForm
              .getOrElse((pub.appForm.app, pub.appForm.form), Nil)
              .filterNot(f => consumedIds.contains(f.documentId))

          if (candidates.nonEmpty) {
            val pubHashOpt = pub.localMetadataOpt.flatMap(_.contentHashOpt)
            val best =
              pubHashOpt
                .flatMap(ph => candidates.find(_.contentHashOpt.contains(ph)))
                .getOrElse(candidates.maxBy(_.lastModifiedTime))

            consumedIds += best.documentId
            pass2Matched += idx -> best
          }
        }
      }
    }

    // Pass 3: Emit all published rows (merged when matched, published-only otherwise)
    val mergedRows = ListBuffer.empty[UnifiedFormRow]
    publishedForms.zipWithIndex.foreach { case (pub, idx) =>
      val matchedFbOpt = pass1Matched.get(idx).orElse(pass2Matched.get(idx))
      val modified     = matchedFbOpt.exists(fb => hasUnpublishedEdits(pub, fb))
      mergedRows += UnifiedFormRow(
        publishedOpt          = Some(pub),
        inProgressOpt         = matchedFbOpt,
        hasUnpublishedChanges = modified
      )
    }

    // Pass 4: Emit remaining unconsumed in-progress rows when union mode is enabled
    if (includeInProgress) {
      matchableFb.foreach { fb =>
        if (! consumedIds.contains(fb.documentId)) {
          mergedRows += UnifiedFormRow(
            publishedOpt          = None,
            inProgressOpt         = Some(fb),
            hasUnpublishedChanges = false
          )
        }
      }
    }

    // Filter by free-text query (matching published title, FB title, app, or form)
    val loweredQueryOpt = queryOpt.flatMap(_.trimAllToOpt).map(_.toLowerCase)
    val filteredRows =
      loweredQueryOpt match {
        case None =>
          mergedRows.toList
        case Some(q) =>
          mergedRows.toList.filter { row =>
            row.app.toLowerCase.contains(q)  ||
            row.form.toLowerCase.contains(q) ||
            row.allTitles.exists(_.toLowerCase.contains(q))
          }
      }

    // Compute latest modification timestamp across the full filtered union before pagination
    val latestModifiedOpt =
      filteredRows.flatMap(_.effectiveLastModifiedOpt).reduceOption((a, b) => if (b.isAfter(a)) b else a)

    // Sort
    val sortedRows = filteredRows.sorted(rowOrdering(sortQuery, lang))

    // Paginate
    val paginatedRows =
      paginationOpt match {
        case Some(pagination) => sortedRows.slice(pagination.startIndex, pagination.endIndex)
        case None             => sortedRows
      }

    UnifiedFormsResponse(
      rows              = paginatedRows,
      searchTotal       = sortedRows.size,
      latestModifiedOpt = latestModifiedOpt
    )
  }

  private object Private {

    def hasUnpublishedEdits(pub: Form, fb: InProgressFormSummary): Boolean =
      (pub.localMetadataOpt.flatMap(_.contentHashOpt), fb.contentHashOpt) match {
        case (Some(pubHash), Some(fbHash)) =>
          pubHash != fbHash
        case _ =>
          pub.localMetadataOpt.exists(pm => fb.lastModifiedTime.isAfter(pm.lastModifiedTime))
      }

    def rowOrdering(sortQuery: SortQuery[?], lang: String): Ordering[UnifiedFormRow] = {
      val baseOrdering: Ordering[UnifiedFormRow] =
        sortQuery.metadata match {
          case Metadata.AppName =>
            Ordering.by(r => (r.app.toLowerCase, r.form.toLowerCase))
          case Metadata.FormName =>
            Ordering.by(r => (r.form.toLowerCase, r.app.toLowerCase))
          case Metadata.FormVersion =>
            Ordering.by(_.effectiveVersion)
          case Metadata.Created =>
            Ordering.fromLessThan((a, b) => compareOptInstant(a.effectiveCreatedOpt, b.effectiveCreatedOpt) < 0)
          case Metadata.LastModified =>
            Ordering.fromLessThan((a, b) => compareOptInstant(a.effectiveLastModifiedOpt, b.effectiveLastModifiedOpt) < 0)
          case Metadata.LastModifiedBy =>
            Ordering.by(_.effectiveLastModifiedByOpt.map(_.toLowerCase).getOrElse(""))
          case Metadata.Title =>
            Ordering.by(r => (r.effectiveTitle(lang).toLowerCase, r.app.toLowerCase, r.form.toLowerCase))
          case _ =>
            Ordering.fromLessThan((a, b) => compareOptInstant(a.effectiveLastModifiedOpt, b.effectiveLastModifiedOpt) < 0)
        }

      sortQuery.orderDirection match {
        case OrderDirection.Ascending  => baseOrdering
        case OrderDirection.Descending => baseOrdering.reverse
      }
    }

    def compareOptInstant(aOpt: Option[Instant], bOpt: Option[Instant]): Int =
      (aOpt, bOpt) match {
        case (None, None)       => 0
        case (None, Some(_))    => -1
        case (Some(_), None)    => 1
        case (Some(a), Some(b)) => a.compareTo(b)
      }

    def rowToXml(row: UnifiedFormRow, lang: String, includeAuthoringLinks: Boolean): xml.Elem = {
      val appNameElem = <application-name>{row.app}</application-name>
      val formNameElem = <form-name>{row.form}</form-name>

      val versionElemOpt =
        row.publishedOpt.map(p => <form-version>{p.version.version}</form-version>)

      val titleElems: Seq[xml.Elem] =
        row.publishedOpt.flatMap(_.localMetadataOpt) match {
          case Some(pm) if pm.title.nonEmpty =>
            pm.title.toSeq.map { case (l, t) => <title xml:lang={l}>{t}</title> }
          case _ =>
            row.inProgressOpt.flatMap(_.titleOpt).filter(_.nonAllBlank).toSeq.map { t =>
              <title xml:lang={lang}>{t}</title>
            }
        }

      val lastModElemOpt =
        row.effectiveLastModifiedOpt.map(dt => <last-modified-time>{dt}</last-modified-time>)

      val authoringElems: Seq[xml.Elem] =
        row.inProgressOpt match {
          case Some(fb) if ! row.isPublished || includeAuthoringLinks =>
            fb.authoringHrefOpt.toSeq.flatMap { case (href, mode) =>
              Seq(
                <authoring-href>{href}</authoring-href>,
                <authoring-mode>{mode}</authoring-mode>
              )
            } ++ (
              if (row.hasUnpublishedChanges)
                Seq(<has-unpublished-changes>true</has-unpublished-changes>)
              else
                Nil
            )
          case _ =>
            Nil
        }

      val operationsStr =
        row.publishedOpt
          .flatMap(_.localMetadataOpt)
          .map(_.operations.ops.mkString(" "))
          .getOrElse("")

      val baseFormElem =
        <form>{
          Seq(appNameElem, formNameElem) ++
          versionElemOpt.toSeq ++
          titleElems ++
          lastModElemOpt.toSeq ++
          authoringElems
        }</form>

      baseFormElem %
        Form.attribute("operations", operationsStr) %
        Form.attribute("published", row.isPublished.toString)
    }
  }
}
