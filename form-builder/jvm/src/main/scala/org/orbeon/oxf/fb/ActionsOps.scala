package org.orbeon.oxf.fb

import org.orbeon.oxf.fb.FormBuilder.findNewActions
import org.orbeon.oxf.fb.XMLNames.{FBInstanceTest, FBSubmissionTest}
import org.orbeon.oxf.fr.XMLNames.FRServiceCallTest
import org.orbeon.oxf.xforms.action.XFormsAPI
import org.orbeon.scaxon.SimplePath.*
import org.orbeon.xforms.XFormsNames.XFORMS_VAR_QNAME


trait ActionsOps {

  def renameServiceReferences(
    oldName          : String,
    newName          : String
  )(implicit
    ctx              : FormBuilderDocContext
  ): Unit =
    renameServicesReferences(Map(oldName -> newName))

  def renameServicesReferences(
    renames          : Map[String, String]
  )(implicit
    ctx              : FormBuilderDocContext
  ): Unit = {

    val effectiveRenames =
      renames.collect {
        case (oldName, newName)
          if oldName != null && newName != null && oldName.trim.nonEmpty && newName.trim.nonEmpty && oldName.trim != newName.trim =>
          oldName.trim -> newName.trim
      }

    if (effectiveRenames.nonEmpty) {
      val submissionIdRenames       = effectiveRenames.map { case (k, v) => s"$k-submission" -> s"$v-submission" }
      val instanceIdRenames         = effectiveRenames.map { case (k, v) => s"$k-instance"   -> s"$v-instance"   }
      val quotedInstanceIdRenames   = instanceIdRenames.map { case (k, v) => s"'$k'"         -> s"'$v'"          }

      // Rename submission and instance ids in a single pass so swaps do not collide
      (ctx.modelElem / FBSubmissionTest).foreach { e =>
        submissionIdRenames.get(e.id).foreach(newId => XFormsAPI.setvalue(e.idAtt, newId))
      }
      (ctx.modelElem / FBInstanceTest).foreach { e =>
        instanceIdRenames.get(e.id).foreach(newId => XFormsAPI.setvalue(e.idAtt, newId))
      }

      val legacyActions = FormBuilder.findLegacyActions(Some(ctx.modelElem))

      // Rename legacy service calls
      (legacyActions descendant * att ("submission" || "observer")).foreach { att =>
        submissionIdRenames.get(att.stringValue).foreach(newId => XFormsAPI.setvalue(List(att), newId))
      }

      legacyActions
        .descendant(XFORMS_VAR_QNAME)
        .filter(_.attValueOpt("name").contains("request-instance-name"))
        .flatMap(_.attOpt("value"))
        .foreach { valueAtt =>
          quotedInstanceIdRenames.get(valueAtt.stringValue).foreach(newVal => XFormsAPI.setvalue(List(valueAtt), newVal))
        }

      // Rename action syntax service calls
      (findNewActions(Some(ctx.modelElem)) descendant FRServiceCallTest att "service").foreach { serviceAtt =>
        effectiveRenames.get(serviceAtt.stringValue).foreach(newName => XFormsAPI.setvalue(List(serviceAtt), newName))
      }
    }
  }
}
