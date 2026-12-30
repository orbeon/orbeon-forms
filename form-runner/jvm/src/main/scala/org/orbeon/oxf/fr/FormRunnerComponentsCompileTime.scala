package org.orbeon.oxf.fr

import org.log4s.Logger
import org.orbeon.dom.QName
import org.orbeon.oxf.fr.library.FormRunnerFunctionLibrary
import org.orbeon.oxf.properties.PropertySet
import org.orbeon.oxf.util.CoreUtils.{BooleanOps, PipeOps}
import org.orbeon.oxf.util.StringUtils.*
import org.orbeon.oxf.util.{CoreCrossPlatformSupport, IndentedLogger, LoggerFactory}
import org.orbeon.oxf.xforms.library.XFormsFunctionLibrary
import org.orbeon.oxf.xforms.xbl.BindingDescriptor.EmptySet
import org.orbeon.oxf.xforms.xbl.{BindingDescriptor, XBLBindingBuilder}
import org.orbeon.oxf.xml.{WhitelistedFunctionLibrary, XMLConstants}
import org.orbeon.saxon.functions.{FunctionLibrary, FunctionLibraryList}
import org.orbeon.saxon.om
import org.orbeon.saxon.om.NodeInfo
import org.orbeon.scaxon.NodeConversions
import org.orbeon.scaxon.SimplePath.NodeInfoOps
import org.orbeon.xforms.XFormsNames
import org.orbeon.xml.NamespaceMapping


trait FormRunnerComponentsCompileTime {

  // Called from XSLT only (from XBL templates during shadow tree generation)
  //@XPathFunction
  def isDesignTimeTopLevelScope: Boolean =
    XBLBindingBuilder.currentTransformContextOpt.exists { ctx =>
      ctx.partAnalysisCtx.isDesignTimePart &&
      ctx.boundElementScope == ctx.partAnalysisCtx.startScope
    }

  // Called from XSLT only
  //@XPathFunction
  def bindingClassNameForToolbox(bindingElem: om.NodeInfo): String = {

    val relatedDescriptors = BindingDescriptor.getAllRelevantDescriptors(List(bindingElem))

    def buildName(name: QName, datatype: Option[QName], appearance: Option[String]): String = {

      def sanitizeToken(s: String): String = s.replace(':', '-').replace(' ', '-')
      def replaceXsXfPrefix(qName: QName): String = {
        val uri = qName.namespace.uri
        if (uri == XMLConstants.XSD_URI || uri == XFormsNames.XFORMS_NAMESPACE_URI)
          qName.localName
        else
          sanitizeToken(qName.qualifiedName)
      }

      val nameToken       = sanitizeToken(name.qualifiedName)
      val datatypeToken   = datatype.map(replaceXsXfPrefix)
      val appearanceToken = appearance.map(sanitizeToken).map("appearance-" + _)

      (nameToken :: datatypeToken.toList ::: appearanceToken.toList ::: Nil).mkString("-")
    }

    val sortedDescriptors =
      relatedDescriptors.toList.sortBy(- _.appearances.size)

    def findByNameAndDatatypeAndAppearance: Option[String] =
      sortedDescriptors collectFirst {
        case
          BindingDescriptor(
            Some(name),
            d @ Some(_),
            appearances,
            _
          ) if BindingDescriptor.appearanceValueOpt(appearances).isDefined =>
            buildName(name, d, BindingDescriptor.appearanceValueOpt(appearances))
      }

    def findByNameAndDatatype: Option[String] =
      sortedDescriptors collectFirst {
        case
          BindingDescriptor(
            Some(name),
            d @ Some(_),
            EmptySet(),
            _
          ) => buildName(name, d, None)
      }

    def findByNameAndAppearance: Option[String] =
      sortedDescriptors collectFirst {
        case
          BindingDescriptor(
            Some(name),
            None,
            appearances,
            _
          ) if BindingDescriptor.appearanceValueOpt(appearances).isDefined =>
            buildName(name, None, BindingDescriptor.appearanceValueOpt(appearances))
      }

    def findDirect: Option[String] =
      sortedDescriptors collectFirst {
        case
          BindingDescriptor(
            Some(name),
            None,
            EmptySet(),
            EmptySet()
          ) => buildName(name, None, None)
      }

    (
      findByNameAndDatatypeAndAppearance orElse
        findByNameAndDatatype            orElse
        findByNameAndAppearance          orElse
        findDirect
    ).orNull
  }

  // Called from XSLT only
  // In an XPath expression, replace non-local variable references.
  //@XPathFunction
  def replaceVarReferencesWithFunctionCallsFromString(
    elemOrAtt   : NodeInfo,
    xpathString : String,
    avt         : Boolean,
    libraryName : String,
    norewrite   : Array[String]
  ): String =
    FormRunnerRename.replaceVarReferencesWithFunctionCalls(
      xpathString      = xpathString,
      namespaceMapping = namespaceMappingForNode(elemOrAtt),
      library          = componentsFunctionLibrary,
      avt              = avt,
      libraryNameOpt   = libraryName.trimAllToOpt,
      norewrite        = norewrite.toSet
    )(newIndentedLogger)

  // Called from XSLT only — rewrites `$name` to `xxf:bind('name-bind')` so XForms `PathMap` tracks dependencies
  //@XPathFunction
  def replaceVarReferencesWithBindCallsFromString(
    elemOrAtt   : NodeInfo,
    xpathString : String,
    avt         : Boolean,
    norewrite   : Array[String]
  ): String =
    FormRunnerRename.replaceVarReferencesWithBindCalls(
      xpathString      = xpathString,
      namespaceMapping = namespaceMappingForNode(elemOrAtt),
      library          = componentsFunctionLibrary,
      avt              = avt,
      norewrite        = norewrite.toSet
    )(newIndentedLogger)

  // Called from XSLT only
  // https://github.com/orbeon/orbeon-forms/issues/6837
  //@XPathFunction
  def replaceVarReferencesWithFunctionCallsForAction(
    elemOrAtt             : NodeInfo,
    xpathString           : String,
    avt                   : Boolean,
    libraryName           : String,
    norewrite             : Array[String],
    actionSourceExprOrNull: String
  ): String =
    FormRunnerRename.replaceVarReferencesWithFunctionCallsForAction(
      xpathString      = xpathString,
      namespaceMapping = namespaceMappingForNode(elemOrAtt),
      library          = componentsFunctionLibrary,
      avt              = avt,
      libraryNameOpt   = libraryName.trimAllToOpt,
      norewrite        = norewrite.toSet,
      actionSourceExpr = actionSourceExprOrNull.trimAllToOpt.getOrElse(FormRunnerRename.DefaultActionSourceExpr)
    )(newIndentedLogger)

  // Called from XSLT only
  //@XPathFunction
  def replaceVarReferencesWithFunctionCallsFromPropertyAsString(
    propertyName : String,
    avt          : Boolean,
    libraryName  : String,
    norewrite    : Array[String],
    profileOrNull: String
  ): String =
    replaceVarReferencesWithFunctionCallsFromPropertyAsString(
      propertyName     = propertyName,
      avt              = avt,
      libraryName      = libraryName,
      norewrite        = norewrite,
      profileOrNull    = profileOrNull,
      app              = "",
      form             = "",
      isRestrictedForm = false
    )

  // Called from XSLT only
  //@XPathFunction
  def replaceVarReferencesWithFunctionCallsFromPropertyAsString(
    propertyName    : String,
    avt             : Boolean,
    libraryName     : String,
    norewrite       : Array[String],
    profileOrNull   : String,
    app             : String,
    form            : String,
    isRestrictedForm: Boolean
  ): String = {
    val profileOpt = profileOrNull.trimAllToOpt
    val nonBootLibOpt =
      Option.when(isRestrictedForm && app.nonAllBlank && form.nonAllBlank)(
        WhitelistedFunctionLibrary(
          componentsFunctionLibrary,
          FormRunnerAllowedFunctions.allowedFunctions(app, form, profileOpt).withCompilerHelpers
        )
      )
    FormRunnerRename.replaceVarReferencesWithFunctionCallsFromPropertyAsString(
      propertyName              = propertyName,
      avt                       = avt,
      libraryName               = libraryName.trimAllToOpt,
      norewrite                 = norewrite.toSet,
      profileOpt                = profileOpt,
      functionLibrary           = componentsFunctionLibrary,
      nonBootFunctionLibraryOpt = nonBootLibOpt
    )(newIndentedLogger).getOrElse("") // xxx should be null, so result is empty sequence, right?
  }

  // Used by:
  //
  // - `components.xsl`: `theme`
  // - `view.xsl`: `html-page-layout`, `buttons-bar-position`
  // - Form Builder form.xhtml:
  //   - `html-page-layout`
  //   - `density`
  // - `print-pdf-notemplate.xsl`:
  //   - `rendered-page-orientation`
  //   - `rendered-page-size`
  //
  //@XPathFunction
  def optionFromMetadataOrPropertiesXPath(
    metadataInstanceRootElemOrNull: NodeInfo,
    featureName                   : String,
    propertyNameOrNull            : String,
    app                           : String,
    form                          : String,
    mode                          : String,
    propertyProfileOrNull         : String
  ): Option[String] =
    FormRunner.optionFromMetadataOrProperties(
      metadataInstanceRootElemOpt = Option(metadataInstanceRootElemOrNull),
      featureName                 = featureName,
      propertyName                = propertyNameOrNull.trimAllToOpt,
      propertyProfileOpt          = propertyProfileOrNull.trimAllToOpt

    )(
      formRunnerParams            = FormRunnerParams(app, form, Some(1), None, None, mode)
    )

  // The `css-uri` attribute has the CSS file of the theme, and the text the CSS which gives the variables of that file the
  // values of the theme and of its bases
  //@XPathFunction
  def themeStyle(themeName: String, propertyProfile: String): NodeInfo = {

    implicit val propertySet: PropertySet = CoreCrossPlatformSupport.properties
    val profileOpt = propertyProfile.trimAllToOpt

    val theme     = StyleVariables.resolveTheme(themeName, profileOpt)
    val cssUriOpt = theme.cssUri.orElse(StyleVariables.fallbackCssUri(profileOpt))

    val themeVariablesOpt =
      (! theme.isEmpty).flatOption(cssUriOpt.flatMap(StyleVariables.themeVariablesForPath))

    // Only a warning, as a custom CSS file can also declare the variable
    val unknownVariableWarnings =
      for {
        cssUri          <- cssUriOpt.toList
        themeVariables  <- themeVariablesOpt.toList
        (name, variant) <-
          StyleVariables.unknownVariables(
            themeVariables = themeVariables.all,
            variables      = List(None -> theme.light, Some(StyleVariables.DarkVariant) -> theme.dark, Some(StyleVariables.PrintVariant) -> theme.print)
          )
      } yield
        s"Theme '$themeName' sets `--orbeon-$name`${variant.map(v => s" ($v)").getOrElse("")}, which `$cssUri` doesn't declare"

    (
      StyleVariables.cssFileWarnings(themeName, theme) :::
      StyleVariables.ignoredPropertyWarnings(theme)    :::
      unknownVariableWarnings
    ).foreach(FormRunnerLogger.warn(_))

    // If the CSS of the theme can't be read, the light values are not in a layer, so they keep their effect
    val cssOpt =
      StyleVariables.toCss(theme.light, theme.dark, theme.print, hasLightLayer = themeVariablesOpt.exists(_.hasLightLayer))

    NodeConversions.elemToNodeInfo(<theme css-uri={cssUriOpt.orNull}>{cssOpt.getOrElse("")}</theme>)
  }

  // Used by components.xsl
  //@XPathFunction
  def allowedFunctionsProperty(
    app                   : String,
    form                  : String,
    propertyProfileOrNull : String
  ): Option[String] =
    FormRunnerAllowedFunctions.allowedFunctionsPropertyAsUriQualifiedNames(
      app,
      form,
      propertyProfileOrNull.trimAllToOpt
    )

  // Used by components.xsl
  //@XPathFunction
  def allowedInternalPathsProperty(
    app                   : String,
    form                  : String,
    propertyProfileOrNull : String
  ): String =
    FormRunnerAllowedInternalPaths.allowedInternalPathsPropertyAsSpec(
      app,
      form,
      propertyProfileOrNull.trimAllToOpt
    )

  // Used by components.xsl
  //@XPathFunction
  def allowedExternalUrlsProperty(
    app                   : String,
    form                  : String,
    propertyProfileOrNull : String
  ): String =
    FormRunnerAllowedExternalUrls.allowedExternalUrlsPropertyAsSpec(
      app,
      form,
      propertyProfileOrNull.trimAllToOpt
    )

  // Used by components.xsl
  //@XPathFunction
  def allowPrivateIpsProperty(
    app                   : String,
    form                  : String,
    propertyProfileOrNull : String
  ): Boolean =
    FormRunnerAllowedExternalUrls.allowPrivateIps(
      app,
      form,
      propertyProfileOrNull.trimAllToOpt
    )

  def componentsFunctionLibrary: FunctionLibrary =
    new FunctionLibraryList                         |!>
      (_.addFunctionLibrary(XFormsFunctionLibrary)) |!>
      (_.addFunctionLibrary(FormRunnerFunctionLibrary))

  def newIndentedLogger: IndentedLogger =
    new IndentedLogger(FormRunnerLogger)

  private val FormRunnerLogger: Logger = LoggerFactory.createLogger(FormRunner.getClass)

  private def namespaceMappingForNode(elemOrAtt: NodeInfo): NamespaceMapping =
    NamespaceMapping(elemOrAtt.namespaceMappings.toMap)
}
