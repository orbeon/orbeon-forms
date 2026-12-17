package org.orbeon.oxf.fr.persistence.test

import cats.implicits.catsSyntaxOptionId
import org.orbeon.dom.Document
import org.orbeon.oxf.externalcontext.{Credentials, SafeRequestContext, UserAndGroup}
import org.orbeon.oxf.fr.FormRunnerPersistence.{DataXml, FormXhtml}
import org.orbeon.oxf.fr.persistence.api.PersistenceApi.headerFromRFC1123OrIso
import org.orbeon.oxf.fr.persistence.http.HttpCall.DefaultFormName
import org.orbeon.oxf.fr.persistence.http.{HttpAssert, HttpCall}
import org.orbeon.oxf.fr.persistence.relational.Provider
import org.orbeon.oxf.fr.workflow.definitions20201.Stage
import org.orbeon.oxf.fr.{AppForm, Version}
import org.orbeon.oxf.http.{Headers, StatusCode}
import org.orbeon.oxf.util.CoreUtils.*
import org.orbeon.oxf.util.IndentedLogger
import org.orbeon.oxf.xml.dom.Converter.ScalaElemConverterOps

import java.time.Instant


object TestForm {
  def apply(
    provider  : Provider,
    controls  : Seq[TestForm.Control],
    formName  : String = DefaultFormName,
    operations: Option[String] = None
  ): TestForm =
    TestForm(
      appForm          = AppForm(provider.entryName, formName),
      titlesByLanguage = Map("en" -> formName),
      controls         = controls,
      operations       = operations
    )

  def credentials(user: String): Credentials =
    Credentials(UserAndGroup(user, None), Nil, Nil)

  case class Control(label: String, repeated: Boolean = false, xsType: Option[String] = None)

  private def controlName(index: Int) = s"control-${index + 1}"
  private def repeatedGridName(index: Int) = s"grid-${index + 2}"
  private def repeatedGridIterationName(index: Int) = s"${repeatedGridName(index)}-iteration"

  private def elem(name: String, children: Seq[xml.Node]): xml.Elem =
    xml.Elem(
      prefix        = None.orNull,
      label         = name,
      attributes    = xml.Null,
      scope         = xml.TopScope,
      minimizeEmpty = true,
      child         = children*
    )

  private def controlElem(index: Int, children: Seq[xml.Node]): xml.Elem =
    elem(controlName(index), children)
}

case class FormData(
  id                : String,
  singleControlValue: String,
  createdBy         : String         = "user",
  lastModifiedByOpt : Option[String] = None,
  workflowStageOpt  : Option[String] = None
)

case class FormDataDates(createdBy: Instant, lastModifiedBy: Instant)

case class TestForm(
  appForm         : AppForm,
  titlesByLanguage: Map[String, String],
  controls        : Seq[TestForm.Control],
  operations      : Option[String]
) {

  def controlPath(index: Int): String =
    if (controls(index).repeated)
      s"section-1/${TestForm.repeatedGridName(index)}/${TestForm.controlName(index)}"
    else
      s"section-1/${TestForm.controlName(index)}"

  def formDefinitionURL: String       = HttpCall.crudURLPrefix(appForm) + s"form/$FormXhtml"
  def formDataURL(id: String): String = HttpCall.crudURLPrefix(appForm) + s"data/$id/$DataXml"

  def putFormDefinition(
    version       : Version,
    credentials   : Option[Credentials] = None,
    update        : Boolean = false
  )(implicit
    logger        : IndentedLogger,
    safeRequestCtx: SafeRequestContext
  ): Unit =
    HttpAssert.put(
      url          = formDefinitionURL,
      version      = version,
      body         = HttpCall.XML(formDefinition),
      expectedCode = if (update) StatusCode.NoContent else StatusCode.Created,
      credentials  = credentials
    )

  def putFormData(
    version            : Version,
    formData           : Seq[FormData],
    returnDates        : Boolean = false
  )(implicit
    logger             : IndentedLogger,
    safeRequestCtx: SafeRequestContext
  ): Seq[FormDataDates] =
    formData.flatMap { formData =>
      // Always create and update only if last modified by provided
      val create = List((false, formData.createdBy.some))
      val update = if (formData.lastModifiedByOpt.isDefined) List((true, formData.lastModifiedByOpt)) else Nil

      (create ::: update).flatMap { case (update, credentialsOpt) =>
        putSingleFormData(
          version          = version,
          id               = formData.id,
          values           = Seq(formData.singleControlValue),
          update           = update,
          credentialsOpt   = credentialsOpt.map(TestForm.credentials),
          workflowStageOpt = formData.workflowStageOpt,
          returnDates      = returnDates
        )
      }.lastOption
    }

  def putSingleFormData(
    version            : Version,
    id                 : String,
    values             : Seq[String],
    update             : Boolean,
    credentialsOpt     : Option[Credentials],
    workflowStageOpt   : Option[String] = None,
    returnDates        : Boolean = false
  )(implicit
    logger             : IndentedLogger,
    safeRequestCtx: SafeRequestContext
  ): Option[FormDataDates] =
    putSingleFormDataRepeated(
      version          = version,
      id               = id,
      valuesPerControl = values.map(Seq(_)),
      update           = update,
      credentialsOpt   = credentialsOpt,
      workflowStageOpt = workflowStageOpt,
      returnDates      = returnDates
    )

  def putSingleFormDataRepeated(
    version            : Version,
    id                 : String,
    valuesPerControl   : Seq[Seq[String]],
    update             : Boolean,
    credentialsOpt     : Option[Credentials],
    workflowStageOpt   : Option[String] = None,
    returnDates        : Boolean = false
  )(implicit
    logger             : IndentedLogger,
    safeRequestCtx: SafeRequestContext
  ): Option[FormDataDates] = {
    val url                = formDataURL(id)
    val body               = HttpCall.XML(formDataRepeated(valuesPerControl))
    val stageOpt           = workflowStageOpt.map(Stage( _, documentation = ""))
    val expectedStatusCode = if (update) StatusCode.NoContent else StatusCode.Created

    HttpAssert.put(url, version, body, expectedStatusCode, credentialsOpt, stageOpt)

    returnDates.option {
      val headers = HttpCall.get(url, version)._2

      val createdTime      = headerFromRFC1123OrIso(headers, Headers.OrbeonCreated, Headers.Created).get
      val lastModifiedTime = headerFromRFC1123OrIso(headers, Headers.OrbeonLastModified, Headers.LastModified).get

      FormDataDates(createdTime, lastModifiedTime)
    }
  }

  def formDefinition: Document = {
    val nonRepeatedControlIndices = controls.indices.filterNot(controls(_).repeated)
    val repeatedControlIndices    = controls.indices.filter(controls(_).repeated)

    def inputElem(index: Int): xml.Elem = {
      val controlName = TestForm.controlName(index)

      <xf:input id={s"$controlName-control"} bind={s"$controlName-bind"}>
        <fr:index>
          <fr:summary-show/>
        </fr:index>
        <xf:label ref={s"$$form-resources/$controlName/label"}/>
        <xf:hint ref={s"$$form-resources/$controlName/hint"}/>
        <xf:alert ref="$fr-resources/detail/labels/alert"/>
      </xf:input>
    }

    <xh:html
        xmlns:xh="http://www.w3.org/1999/xhtml"
        xmlns:xf="http://www.w3.org/2002/xforms"
        xmlns:xs="http://www.w3.org/2001/XMLSchema"
        xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
        xmlns:ev="http://www.w3.org/2001/xml-events"
        xmlns:xi="http://www.w3.org/2001/XInclude"
        xmlns:xxi="http://orbeon.org/oxf/xml/xinclude"
        xmlns:xxf="http://orbeon.org/oxf/xml/xforms"
        xmlns:map="http://www.w3.org/2005/xpath-functions/map"
        xmlns:array="http://www.w3.org/2005/xpath-functions/array"
        xmlns:math="http://www.w3.org/2005/xpath-functions/math"
        xmlns:exf="http://www.exforms.org/exf/1-0"
        xmlns:fr="http://orbeon.org/oxf/xml/form-runner"
        xmlns:saxon="http://saxon.sf.net/"
        xmlns:sql="http://orbeon.org/oxf/xml/sql"
        xmlns:soap="http://schemas.xmlsoap.org/soap/envelope/"
        xmlns:fb="http://orbeon.org/oxf/xml/form-builder">
      <xh:head>
        <xh:title>{titlesByLanguage.getOrElse("en", titlesByLanguage.headOption.getOrElse(""))}</xh:title>
        <xf:model id="fr-form-model" xxf:expose-xpath-types="true" xxf:analysis.calculate="true">
          <!-- Main instance -->
          <xf:instance id="fr-form-instance" xxf:exclude-result-prefixes="#all" xxf:index="id">
            <form>
              <section-1>{
                (nonRepeatedControlIndices.nonEmpty || repeatedControlIndices.isEmpty).list(
                  <grid-1>{nonRepeatedControlIndices.map(TestForm.controlElem(_, children = Seq()))}</grid-1>
                ) ++
                repeatedControlIndices.map { index =>
                  TestForm.elem(
                    TestForm.repeatedGridName(index),
                    Seq(TestForm.elem(TestForm.repeatedGridIterationName(index), Seq(TestForm.controlElem(index, children = Seq()))))
                  )
                }
              }</section-1>
            </form>
          </xf:instance>
          <!-- Bindings -->
          <xf:bind id="fr-form-binds" ref="instance('fr-form-instance')">
            <xf:bind id="section-1-bind" name="section-1" ref="section-1">{
              (nonRepeatedControlIndices.nonEmpty || repeatedControlIndices.isEmpty).list(
                <xf:bind id="grid-1-bind" ref="grid-1" name="grid-1">{
                  nonRepeatedControlIndices.map { index =>
                    val controlName = TestForm.controlName(index)
                    <xf:bind id={s"$controlName-bind"} name={controlName} ref={controlName} type={controls(index).xsType.orNull}/>
                  }
                }</xf:bind>
              ) ++
              repeatedControlIndices.map { index =>
                val gridName      = TestForm.repeatedGridName(index)
                val iterationName = TestForm.repeatedGridIterationName(index)
                val controlName   = TestForm.controlName(index)
                <xf:bind id={s"$gridName-bind"} ref={gridName} name={gridName}>
                  <xf:bind id={s"$iterationName-bind"} ref={iterationName} name={iterationName}>
                    <xf:bind id={s"$controlName-bind"} name={controlName} ref={controlName} type={controls(index).xsType.orNull}/>
                  </xf:bind>
                </xf:bind>
              }
            }</xf:bind>
          </xf:bind>
          <!-- Metadata -->
          <xf:instance id="fr-form-metadata" xxf:readonly="true" xxf:exclude-result-prefixes="#all">
            <metadata>
              <application-name>{appForm.app}</application-name>
              <form-name>{appForm.form}</form-name>{
                titlesByLanguage.map { case (language, title) =>
                  <title xml:lang={language}>{title}</title>
                }
              }
              <description xml:lang="en"></description>
              <created-with-version>2022.1-SNAPSHOT PE</created-with-version>{
                operations.toSeq.map { ops =>
                  <permissions>
                    <permission operations={ops}/>
                  </permissions>
                }
              }<email>
                <templates>
                  <template name="default">
                    <form-fields></form-fields>
                  </template>
                </templates>
                <parameters></parameters>
              </email>
              <grid-tab-order>default</grid-tab-order>
              <library-versions></library-versions>
              <updated-with-version>2022.1-SNAPSHOT PE</updated-with-version>{
                repeatedControlIndices.nonEmpty.list(
                  <migration version="4.8.0">{
                    val migrations = repeatedControlIndices.map { index =>
                      val gridName      = TestForm.repeatedGridName(index)
                      val iterationName = TestForm.repeatedGridIterationName(index)
                      s"""{"path":"section-1/$gridName","iteration-name":"$iterationName"}"""
                    }.mkString(",")
                    s"[$migrations]"
                  }</migration>
                ) ++
                (nonRepeatedControlIndices.nonEmpty || repeatedControlIndices.isEmpty).list(
                  <migration version="2019.1.0">{
                    val content = nonRepeatedControlIndices.map { index =>
                      val controlName = TestForm.controlName(index)
                      s"""{"value":"$controlName"}"""
                    }.mkString(",")

                    s"""{"migrations":[{"containerPath":[{"value":"section-1"}],"newGridElem":{"value":"grid-1"},"afterElem":null,"content":[$content],"topLevel":true}]}"""
                  }</migration>
                )
              }
            </metadata>
          </xf:instance>
          <!-- Attachments -->
          <xf:instance id="fr-form-attachments" xxf:exclude-result-prefixes="#all">
            <attachments></attachments>
          </xf:instance>
          <!-- All form resources -->
          <xf:instance xxf:readonly="true" id="fr-form-resources" xxf:exclude-result-prefixes="#all">
            <resources>
              <resource xml:lang="en">
                <section-1>
                  <label>Untitled Section</label>
                </section-1>{
                  controls.zipWithIndex.map { case (control, index) =>
                    TestForm.controlElem(index, children = Seq(<label>{control.label}</label>, <hint/>))
                  } ++
                  repeatedControlIndices.map { index =>
                    TestForm.elem(TestForm.repeatedGridName(index), Seq.empty)
                  }
              }</resource>
            </resources>
          </xf:instance>{
            repeatedControlIndices.map { index =>
              val gridName      = TestForm.repeatedGridName(index)
              val iterationName = TestForm.repeatedGridIterationName(index)
              <xf:instance xxf:readonly="true" xxf:exclude-result-prefixes="#all" id={s"$gridName-template"}>{
                TestForm.elem(iterationName, Seq(TestForm.controlElem(index, children = Seq())))
              }</xf:instance>
            }
          }
        </xf:model>
      </xh:head>
      <xh:body>
        <fr:view>
          <fr:body
              xmlns:p="http://www.orbeon.com/oxf/pipeline"
              xmlns:xbl="http://www.w3.org/ns/xbl"
              xmlns:oxf="http://www.orbeon.com/oxf/processors">
            <fr:section id="section-1-section" bind="section-1-bind">
              <xf:label ref="$form-resources/section-1/label"></xf:label>{
                (nonRepeatedControlIndices.nonEmpty || repeatedControlIndices.isEmpty).list(
                  <fr:grid id="grid-1-grid" bind="grid-1-bind">
                    <fr:c y="1" x="1" w="6">{nonRepeatedControlIndices.map(inputElem)}</fr:c>
                    <fr:c y="1" x="7" w="6"/>
                  </fr:grid>
                ) ++
                repeatedControlIndices.map { index =>
                  val gridName = TestForm.repeatedGridName(index)
                  <fr:grid id={s"$gridName-grid"} bind={s"$gridName-bind"} repeat="content" min="1" template={s"instance('$gridName-template')"}>
                    <fr:c y="1" x="1" w="12">{inputElem(index)}</fr:c>
                  </fr:grid>
                }
              }
            </fr:section>
          </fr:body>
        </fr:view>
      </xh:body>
    </xh:html>.toDocument
  }

  def formData(values: Seq[String]): Document =
    formDataRepeated(values.map(Seq(_)))

  def formDataRepeated(valuesPerControl: Seq[Seq[String]]): Document = {
    assert(controls.size == valuesPerControl.size)

    <form xmlns:fr="http://orbeon.org/oxf/xml/form-runner" fr:data-format-version="4.0.0">
      <section-1>{
        valuesPerControl.zipWithIndex.flatMap { case (controlValues, index) =>
          if (controls(index).repeated)
            controlValues.map { value =>
              TestForm.elem(TestForm.repeatedGridName(index), Seq(TestForm.controlElem(index, children = Seq(xml.Text(value)))))
            }
          else
            controlValues.map { value =>
              TestForm.controlElem(index, children = Seq(xml.Text(value)))
            }
        }
      }</section-1>
    </form>.toDocument
  }
}
