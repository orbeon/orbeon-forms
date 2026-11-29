import org.orbeon.sbt.OrbeonSupport.*
import org.orbeon.sbt.{OrbeonSupport, OrbeonWebappPlugin, WebJarPatcher}
import org.scalajs.jsenv.jsdomnodejs.JSDOMNodeJSEnv
import org.scalajs.linker.interface.ESVersion
import sbtcrossproject.CrossPlugin.autoImport.{crossProject, CrossType}

import scala.jdk.CollectionConverters.asScalaIteratorConverter
import scala.util.Properties.isJavaAtLeast

// For our GitHub packages
resolvers += Resolver.githubPackages("orbeon")
ThisBuild / githubOwner := "orbeon"

ThisBuild / evictionErrorLevel := Level.Info


lazy val scala213 = "2.13.18"
lazy val scala3   = "3.7.4"
lazy val mainScalaVersion       = scala213
lazy val supportedScalaVersions = List(scala213)

// For now, keep ad-hoc list for offline client
val TimezonesToInclude = Set(
  "America/Los_Angeles",
  "Asia/Kolkata",
  "Asia/Calcutta", // deprecated
)

val includeTimezone: String => Boolean = tz =>
  TimezonesToInclude(tz) || tz.startsWith("Australia/")

val DefaultOrbeonFormsVersion        = "2026.1-SNAPSHOT"
val DefaultOrbeonEdition             = "CE"

// Scala libraries for Scala.js only
val ScalaJsMacrotaskExecutor     = "1.1.1"
val SaxonJsVersion               = "10.9.0.4"
val XercesVersion                = "2.12.2.2"
val SaxVersion                   = "2.0.2.10-SNAPSHOT"
val ScalaJsDomVersion            = "2.8.1"
val ScalaJsJQueryVersion         = "3.4.0"
val ScalaJsStubsVersion          = "1.1.0" // can be different from Scala.js version
val ScalaJsWeakReferencesVersion = "1.0.0"
val ScalaJsSecureRandomVersion   = "1.0.0"
val ScalaJsTimeVersion           = "2.7.0" // 2.8.0+ requires Scala 3.8+ (incompatible with `CrossVersion.for2_13Use3`)
val ScalaJsLocalesVersion        = "1.5.4" // 1.6.0+ requires Scala 3.8+ (incompatible with `CrossVersion.for2_13Use3`)

// Scala libraries for Scala JVM only
val ScalaLoggingVersion              = "3.9.4"

// Shared Scala libraries
val CatsVersion                      = "2.13.0"
val CatsFs2Version                   = "3.14.0"
val CatsRetryVersion                 = "3.1.3"
val ScalaTestVersion                 = "3.2.20"
val CirceVersion                     = "0.14.17"
val EnumeratumVersion                = "1.9.8"
val EnumeratumCirceVersion           = "1.9.8"
val ShapelessVersion                 = "2.3.13"
val ScalaXmlVersion                  = "2.5.0"
val ScalaParallelCollectionsVersion  = "1.3.0"
val ScalaAsyncVersion                = "1.0.1"
val Parboiled2Version                = "2.5.1"
val SlothVersion                     = "0.8.0"
val ScalatagsVersion                 = "0.13.1"
val SbinaryVersion                   = "0.5.1"
val Log4sVersion                     = "1.10.0"
val PPrintVersion                    = "0.9.6"
val MsvVersion                       = "2026.1.1"

// Java libraries
val SaxonJvmVersion                  = "9.1.0.8.4"
val JUnitInterfaceVersion            = "0.13.3"
val Slf4jVersion                     = "2.0.20"
val HttpComponents5Version           = "5.6.5"
val Log4j2Version                    = "2.25.4"
val CommonsIoVersion                 = "2.15.1"
val OpenHtmlToPdfVersion             = "1.1.113"
val PdfBoxVersion                    = "3.0.8-orbeon.1" // Patched version with PDFBOX-6220 backport
val VeraPdfVersion                   = "1.30.3"
val JacksonVersion                   = "2.22.4"
val JavaMailApiVersion               = "2.1.3"
val AngusMailVersion                 = "2.0.5"
val JavaActivationVersion            = "2.0.1"
val AntVersion                       = "1.10.11"
val ThumbnailatorVersion             = "0.4.16"
val AwsSdkVersion                    = "2.57.13"
val AwsNettyVersion                  = "4.2.20.Final"
val InfinispanVersion                = "16.2.3"
val SqliteJdbcVersion                = "3.54.1.0"
val PostgresqlVersion                = "42.7.14"
val OracleJdbcVersion                = "23.26.4.0.0"
val JsoupVersion                     = "1.23.2"
val CommonMarkVersion                = "0.24.0"
val LibPhoneNumberVersion            = "9.0.42"
val PlaywrightVersion                = "1.65.0"

// Only on PE for now
val ApachePOIVersion                 = "5.5.1"
val SendGridVersion                  = "4.10.3"
val JolVersion                       = "0.17"

// Force patched version (PDFBOX-6220 backport)
ThisBuild / dependencyOverrides += "org.apache.pdfbox" % "pdfbox"  % PdfBoxVersion
ThisBuild / dependencyOverrides += "org.apache.pdfbox" % "fontbox" % PdfBoxVersion

// "Provided" Java libraries
val JavaxServletApiVersion           = "4.0.1"
val JakartaServletApiVersion         = "6.1.0"
val JavaxPortletApiVersion           = "3.0.1"
val JakartaPortletApiVersion         = "3.0.1.JAKARTA-LIFERAY-PATCHED-1"
val LiferayPortalServiceVersion      = "6.2.5"
val LiferayPortalKernelVersion       = "166.0.0"
val WildFlyElytronHttpOidcVersion    = "2.9.4.Final"

val WebJarDependencies = Seq(
  "org.webjars.npm" % "bowser"           % "1.9.4",
  "org.webjars.npm" % "chart.js"         % "4.6.1" intransitive(),
  "org.webjars"     % "clipboard.js"     % "2.0.11",
  "org.webjars.npm" % "codemirror"       % "5.65.20",
  "org.webjars.npm" % "dragula"          % "3.7.3",
  "org.webjars.npm" % "fflate"                % "0.6.10",
  "org.webjars.npm" % "google-libphonenumber" % "3.2.43",
  "org.webjars.npm" % "jquery"           % "3.6.1",
  "org.webjars.npm" % "jquery.fancytree" % "2.21.0",
  "org.webjars.npm" % "mousetrap"        % "1.6.5",
  "org.webjars"     % "nprogress"        % "0.2.0",
  "org.webjars.npm" % "orbeon__wpaint"   % "1.13.1-orbeon.1",
  "org.webjars.npm" % "select2"          % "4.0.13",
  "org.webjars.npm" % "hugerte"          % "1.0.15",
  "org.webjars.npm" % "tinymce-i18n"     % "25.6.2",
  "org.webjars.npm" % "whatwg-fetch"     % "3.0.0",
)

val CoreLibraryDependencies = Seq(
  "org.jsoup"                   % "jsoup"                           % JsoupVersion,
  "org.commonmark"              % "commonmark"                      % CommonMarkVersion,
  "org.commonmark"              % "commonmark-ext-gfm-tables"       % CommonMarkVersion,
  "org.commonmark"              % "commonmark-ext-gfm-strikethrough"% CommonMarkVersion,
  "org.commonmark"              % "commonmark-ext-autolink"         % CommonMarkVersion,
  "org.commonmark"              % "commonmark-ext-task-list-items"  % CommonMarkVersion,
  "com.googlecode.libphonenumber" % "libphonenumber"                % LibPhoneNumberVersion,
  "org.orbeon"                  % "saxon"                           % SaxonJvmVersion, // Java library!
  "com.beachape"                %% "enumeratum"                     % EnumeratumVersion,
  "com.beachape"                %% "enumeratum-circe"               % EnumeratumCirceVersion,
  "com.chuusai"                 %% "shapeless"                      % ShapelessVersion,
  "org.parboiled"               %% "parboiled"                      % Parboiled2Version,
  "org.scala-sbt"               %% "sbinary"                        % SbinaryVersion,
  "org.scala-lang.modules"      %% "scala-xml"                      % ScalaXmlVersion,
  "org.log4s"                   %% "log4s"                          % Log4sVersion,
  "javax.cache"                 % "cache-api"                       % "1.1.1",
  "org.infinispan"              % "infinispan-core"                 % InfinispanVersion,
  "net.sf.ehcache"              % "ehcache"                         % "2.10.9.2" % Provided,
  "org.ehcache"                 % "ehcache"                         % "3.10.8",
//  "jakarta.xml.bind"            % "jakarta.xml.bind-api"            % "4.0.2",
//  "com.sun.xml.bind"            % "jaxb-core"                       % "4.0.5",
//  "com.sun.xml.bind"            % "jaxb-impl"                       % "4.0.5",
  "com.sun.xml.bind"            % "jaxb-core"                       % "2.3.0.1", // for Ehcache 3
  "com.sun.xml.bind"            % "jaxb-impl"                       % "2.3.1",   // for Ehcache 3
  "javax.xml.bind"              % "jaxb-api"                        % "2.3.1",   // for Ehcache 3
  "commons-codec"               % "commons-codec"                   % "1.23.0",
  "org.apache.commons"          % "commons-collections4"            % "4.4",
  "commons-fileupload"          % "commons-fileupload"              % "1.6.0",
  "commons-io"                  % "commons-io"                      % CommonsIoVersion,
  "commons-pool"                % "commons-pool"                    % "1.6",
  "org.apache.ant"              % "ant"                             % AntVersion,
  "jakarta.mail"                % "jakarta.mail-api"                % JavaMailApiVersion,
  "org.eclipse.angus"           % "angus-mail"                      % AngusMailVersion,
  "com.sun.activation"          % "jakarta.activation"              % JavaActivationVersion,
  "com.sendgrid"                % "sendgrid-java"                   % SendGridVersion % Provided, // PE only
  "org.apache.httpcomponents.client5" % "httpclient5"               % HttpComponents5Version,
  "org.apache.httpcomponents.client5" % "httpclient5-cache"         % HttpComponents5Version,
  "org.apache.httpcomponents.client5" % "httpclient5-fluent"        % HttpComponents5Version,
  "org.slf4j"                   % "jcl-over-slf4j"                  % Slf4jVersion,
  "org.slf4j"                   % "slf4j-api"                       % Slf4jVersion,
  "org.apache.logging.log4j"    % "log4j-slf4j2-impl"               % Log4j2Version,
  "org.apache.logging.log4j"    % "log4j-api"                       % Log4j2Version,
  "org.apache.logging.log4j"    % "log4j-core"                      % Log4j2Version,
  "com.fasterxml.jackson.core"  % "jackson-databind"                % JacksonVersion, // for Sendgrid, Infinispan, also pulls `jackson-annotations` and `jackson-core`
  "me.gosimple"                 % "nbvcxz"                          % "1.5.1",
  "bsf"                         % "bsf"                             % "2.4.0"           % Test,
  "com.icegreen"                % "greenmail"                       % "2.1.3"           % Test,
  "org.apache.commons"          % "commons-exec"                    % "1.3"             % Test,
  "org.apache.commons"          % "commons-dbcp2"                   % "2.9.0"           % Test,
  "com.google.guava"            % "guava"                           % "30.0-jre"        % Test,
  "org.mockito"                 % "mockito-core"                    % "5.23.0"          % Test,
  "com.mysql"                       % "mysql-connector-j"            % "8.0.26"          % Test,
  "org.postgresql"              % "postgresql"                      % PostgresqlVersion % Test,
  "org.seleniumhq.selenium"     % "selenium-java"                   % "3.141.59"        % Test,
  "org.xerial"                  % "sqlite-jdbc"                     % SqliteJdbcVersion,
  "io.github.openhtmltopdf"     % "openhtmltopdf-core"              % OpenHtmlToPdfVersion,
  "io.github.openhtmltopdf"     % "openhtmltopdf-pdfbox"            % OpenHtmlToPdfVersion,
  "io.github.openhtmltopdf"     % "openhtmltopdf-java2d"            % OpenHtmlToPdfVersion,
  "org.apache.pdfbox"           % "pdfbox"                          % PdfBoxVersion,
  "com.github.librepdf"         % "openpdf"                         % "1.3.26",
  "org.bouncycastle"            % "bcpkix-jdk18on"                  % "1.87",   // for `openpdf`, also pulls `bcprov`
  "com.drewnoakes"              % "metadata-extractor"              % "2.19.0",
  "com.twelvemonkeys.imageio"   % "imageio-webp"                    % "3.12.0",
  "com.twelvemonkeys.imageio"   % "imageio-core"                    % "3.12.0",
  "com.twelvemonkeys.common"    % "common-image"                    % "3.12.0",
  "com.twelvemonkeys.common"    % "common-io"                       % "3.12.0",
  "net.coobird"                 % "thumbnailator"                   % ThumbnailatorVersion,
  "com.adobe.xmp"               % "xmpcore"                         % "6.1.11",
  "org.orbeon"                  % "kaptcha"                         % "2.3.3-SNAPSHOT",
  "org.openjdk.jol"             % "jol-core"                        % JolVersion,

  "javax.servlet"               % "javax.servlet-api"               % JavaxServletApiVersion   % Provided,
  "jakarta.servlet"             % "jakarta.servlet-api"             % JakartaServletApiVersion % Provided,
  "javax.portlet"               % "portlet-api"                     % JavaxPortletApiVersion   % Provided,
  "com.liferay"                 % "javax.portlet"                   % JakartaPortletApiVersion % Provided
) map
  (_.exclude("commons-logging", "commons-logging")) map // because we have jcl-over-slf4j
  (_.exclude("javax.servlet"  , "servlet-api")) map     // because `jcifs` depends on this and we want it provided
  (_.exclude("jakarta.servlet", "jakarta.servlet-api"))

val RedisLibraryDependencies = Seq(
  "org.redisson"                % "redisson-all"                    % "3.52.0",
  "org.redisson"                % "redisson-tomcat-9"               % "3.52.0",
  "org.apache.fury"             % "fury-core"                       % "0.10.3"
)

val ExplodedWarLibPath            = "build/orbeon-war/WEB-INF/lib"
val LiferayWarLibPath             = "/Users/ebruchez/OF/liferay-portal-6.2-ce-ga6/tomcat-7.0.62/webapps/proxy-portlet/WEB-INF/lib"
val DefaultLiferayDeployDir       = sys.props("user.home") + "/Downloads/liferay-dxp/deploy"
val DefaultLiferayFormRunnerUrl   = "http://localhost:9090/orbeon"
val DefaultLiferayPackages        = "jakarta"

val LocalResourcesPath            = "resources-local"

val FormBuilderResourcesPathInWar = "forms/orbeon/builder/resources"
val FormRunnerResourcesPathInWar  = "apps/fr/resources"
val XFormsResourcesPathInWar      = "ops/javascript"

val copyJarToExplodedWar           = taskKey[Option[File]]("Copy JAR file to local WEB-INF/lib for development.")
val copyDependenciesToExplodedWar  = taskKey[Unit]("Copy managed library JAR files to WEB-INF/lib.")
val fastOptJSToLocalResources      = taskKey[Unit]("Copy fast-optimized JavaScript files to local resources.")
val fullOptJSToLocalResources      = taskKey[Unit]("Copy full-optimized JavaScript files to local resources.")
val copyJarToLiferayWar            = taskKey[Option[File]]("Copy JAR file to Liferay WEB-INF/lib for development.")
val deployProxyPortletWar          = taskKey[File]("Package and copy the Form Runner proxy portlet WAR to the local Liferay deploy directory.")
val fullOptMinJS                   = taskKey[Attributed[File]]("Performs full Scala.js optimization and minifies the output with Terser.")
val fastOrFullOptJS                = taskKey[Attributed[File]]("Performs either fast or full Scala.js optimization.")
val terser                         = taskKey[com.typesafe.sbt.web.pipeline.Pipeline.Stage]("Minify JavaScript assets with Terser.")

val orbeonVersionFromProperties    = settingKey[String]("Orbeon Forms version from system properties.")
val orbeonEditionFromProperties    = settingKey[String]("Orbeon Forms edition from system properties.")
val preferFastOptJS                = settingKey[Boolean]("Prefer fast Scala.js-specific optimizations (for development).")
val skipUglify                     = settingKey[Boolean]("Skip JavaScript minification")
val lintCss                        = taskKey[Unit]("Lint compiled CSS with stylelint")
val skipLintCss                    = settingKey[Boolean]("Skip CSS linting with stylelint")
val liferayDeployDir               = settingKey[File]("Local Liferay deploy directory for publishing the proxy portlet WAR.")
val liferayFormRunnerUrl           = settingKey[String]("Local Form Runner URL configured in the proxy portlet WAR.")
val liferayPackages                = settingKey[String]("Packages to use in the proxy portlet WAR ('javax' or 'jakarta').")

// "ThisBuild is a Scope encompassing all projects"
ThisBuild / scalaVersion                := mainScalaVersion
ThisBuild / organization                := "org.orbeon"
ThisBuild / version                     := orbeonVersionFromProperties.value
ThisBuild / orbeonVersionFromProperties := sys.props.get("orbeon.version") getOrElse DefaultOrbeonFormsVersion
ThisBuild / orbeonEditionFromProperties := sys.props.get("orbeon.edition") getOrElse DefaultOrbeonEdition
ThisBuild / historyPath                 := Some((LocalRootProject / target).value / ".history")
ThisBuild / preferFastOptJS             := sys.props.get("orbeon.prefer-fast-opt-js").isDefined
ThisBuild / skipUglify                  := sys.props.get("orbeon.skip-uglify"       ).isDefined
ThisBuild / skipLintCss                 := sys.props.get("orbeon.skip-lint-css"     ).isDefined
ThisBuild / liferayDeployDir            := file(sys.props.getOrElse("orbeon.liferay.deploy-dir", DefaultLiferayDeployDir))
ThisBuild / liferayFormRunnerUrl        := sys.props.getOrElse("orbeon.liferay.form-runner-url", DefaultLiferayFormRunnerUrl)
ThisBuild / liferayPackages             := sys.props.getOrElse("orbeon.liferay.packages",        DefaultLiferayPackages)

// Restrict the number of concurrent linker processes so we don't run out of memory
Global / concurrentRestrictions += Tags.limit(ScalaJSTags.Link, 1)
Global / concurrentRestrictions += Tags.exclusive(ScalaJSTags.Link)
Assets / concurrentRestrictions += Tags.exclusive(Tags.All)
TestAssets / concurrentRestrictions += Tags.exclusive(Tags.All)
Global / parallelExecution := false

def minifyWithTerser(rootDir: File, cacheDir: File, inputFile: File, outputFile: File, log: Logger): File = {
  val cachedMinify = FileFunction.cached(cacheDir, FilesInfo.lastModified, FilesInfo.exists) { _ =>
    import scala.sys.process._
    IO.createDirectory(outputFile.getParentFile)
    val terserBin = (rootDir / "node_modules" / ".bin" / "terser").getAbsolutePath
    log.info(s"Minifying ${inputFile.name} with Terser...")
    val exitCode = Process(
      Seq(terserBin, inputFile.getAbsolutePath, "--compress", "--mangle", "--ecma", "2018", "--output", outputFile.getAbsolutePath),
      rootDir
    ).!
    if (exitCode != 0)
      throw new MessageOnlyException(s"Terser failed on ${inputFile.name} with exit code $exitCode")
    Set(outputFile)
  }
  cachedMinify(Set(inputFile))
  outputFile
}

def copyFilesToExplodedWarLib(files: Seq[Attributed[File]]): Unit =
  files map (_.data) foreach { file =>
    copyJarFile(file, ExplodedWarLibPath, _ contains "scalajs-", matchRawJarName = false)
  }

def scalaJsFiles(sourceFile: File, pathPrefix: String): Seq[(File, String)] = {

  val (prefix, optType) =
    sourceFile.name match { case MatchScalaJSFileNameFormatRE(_, prefix, optType) => prefix -> optType }

  val jsdepsName    = s"$prefix-jsdeps${if (optType == "opt") ".min" else ""}.js"
  val sourceMapName = s"${sourceFile.name}.map"

  val targetPath = pathPrefix + '/' + "scalajs"

  List(
    sourceFile                                 -> s"$prefix.js",
    (sourceFile.getParentFile / jsdepsName)    -> jsdepsName,
    (sourceFile.getParentFile / sourceMapName) -> sourceMapName
  ) map { case (f, p) => f -> (targetPath + '/' + p) }
}

def copyScalaJSToExplodedWar(sourceFile: File, rootDirectory: File, pathPrefix: String): Unit = {

  val targetDir =
    rootDirectory / LocalResourcesPath

  IO.createDirectory(targetDir)

  for {
    (sourceFile, newPath) <- scalaJsFiles(sourceFile, pathPrefix)
    if sourceFile.exists()
  } locally {
    val targetFile = targetDir / newPath
    println(s"Copying Scala.js file ${sourceFile.name} to ${targetFile.absolutePath}.")
    IO.copyFile(
      sourceFile           = sourceFile,
      targetFile           = targetFile,
      preserveLastModified = true
    )
  }
}

val JarFilesToExcludeFromWar = Set(
  "orbeon-form-builder-client",
  "orbeon-form-builder-shared",
  "orbeon-proxy-portlet"
)

val JarFilesToExcludeFromLiferayWar = Set(
  "orbeon-form-builder-client",
  "orbeon-form-builder-shared"
)

val TestResourceManagerPaths = List(
  "src/test/resources", // so that Java processor tests work
  "orbeon-war/jvm/src/main/webapp/WEB-INF/resources"
)

def resourceManagerProperties(buildBaseDirectory: File, resourceManagerPaths: List[String]): List[String] = {

  val pkg = "org.orbeon.oxf.resources"

  val props =
    for {
      (dir, i)    <- resourceManagerPaths.zipWithIndex
      absoluteDir = buildBaseDirectory / dir
    } yield
        s"-Doxf.resources.priority.${i + 1}=$pkg.FilesystemResourceManagerFactory"                   ::
        s"-Doxf.resources.priority.${i + 1}.oxf.resources.filesystem.sandbox-directory=$absoluteDir" ::
        Nil

  s"-Doxf.resources.factory=$pkg.PriorityResourceManagerFactory"                                     ::
    props.flatten                                                                                    :::
    s"-Doxf.resources.priority.${props.size + 1}=$pkg.ClassLoaderResourceManagerFactory"             ::
    Nil
}

def testJavaOptions(buildBaseDirectory: File) =
  List(
    "-ea",
    "-server",
    "-Djava.awt.headless=true",
    "-Xms256m",
    "-Xmx2G",
    // Some code uses the default time zone, which might different on different system, so we need to set it explicitly
    "-Duser.timezone=America/Los_Angeles",
    "-Doxf.resources.common.min-reload-interval=50",
    // Getting a JDK error, per http://stackoverflow.com/a/13575810/5295
    "-Djava.util.Arrays.useLegacyMergeSort=true"
  ) ++
    resourceManagerProperties(buildBaseDirectory, TestResourceManagerPaths)

def jUnitTestArguments(buildBaseDirectory: File) =
  List(
    //"-q",
    "-v",
    "-s",
    "-a",
    "-oF"
  ) ++
    resourceManagerProperties(buildBaseDirectory, TestResourceManagerPaths)

def jUnitTestOptions =
  List(
    libraryDependencies                += "com.github.sbt" % "junit-interface" % JUnitInterfaceVersion % Test,

    Test / testOptions                 += Tests.Argument(TestFrameworks.JUnit, jUnitTestArguments((ThisBuild / baseDirectory).value)*),
    Test / testOptions                 += Tests.Argument(TestFrameworks.ScalaTest, "-oF"),
    Test / testOptions                 += Tests.Filter(s => s.endsWith("Test")),
    Test / testOptions                 += Tests.Filter(s => s.endsWith("Test") && ! s.contains("ClientTest")),
    Test / parallelExecution           := false,
    Test / fork                        := true, // "By default, tests executed in a forked JVM are executed sequentially"
    Test / javaOptions                 ++= testJavaOptions((ThisBuild / baseDirectory).value),
    Test / javaOptions                 ++= (Test / managedClasspath).value
      .find(_.get(moduleID.key).exists(m => m.organization == "net.bytebuddy" && m.name == "byte-buddy-agent"))
      .map(entry => s"-javaagent:${entry.data.getAbsolutePath}")
      .toList,
    Test / baseDirectory               := Path.absolute(baseDirectory.value / "..")
  )

lazy val DebugTest         = config("debug-test") extend Test
lazy val DatabaseTest      = config("db")         extend Test
lazy val DebugDatabaseTest = config("debug-db")   extend Test
lazy val FipsTest          = config("fips")       extend Test

lazy val unmanagedJarsSettings = Seq(

  unmanagedBase                     := (ThisBuild / baseDirectory).value / "lib",

  (Runtime / unmanagedJars)         := myFindUnmanagedJars(
    Runtime,
    unmanagedBase.value,
    (unmanagedJars / includeFilter).value,
    (unmanagedJars / excludeFilter).value
  ),

  (Compile / unmanagedJars)         := (Runtime / unmanagedJars).value ++ myFindUnmanagedJars(
    Compile,
    unmanagedBase.value,
    (unmanagedJars / includeFilter).value,
    (unmanagedJars / excludeFilter).value
  ) ++ myFindUnmanagedJars(
    Provided,
    unmanagedBase.value,
    (unmanagedJars / includeFilter).value,
    (unmanagedJars / excludeFilter).value
  ),

  (Test / unmanagedJars)             := (Compile / unmanagedJars).value ++ myFindUnmanagedJars(
    Test,
    unmanagedBase.value,
    (unmanagedJars / includeFilter).value,
    (unmanagedJars / excludeFilter).value
  )
)

lazy val baseCommonSettings = Seq(

  jsEnv := new JSDOMNodeJSEnv(JSDOMNodeJSEnv.Config().withEnv(Map("TZ" -> "America/Los_Angeles"))), // env for Scala.js tests which depend on the timezone

  javacOptions ++= Seq(
    "-encoding", "utf8",
    "--release", "17"
  ),

  scalacOptions ++= Seq(
    "-encoding", "utf8",
    "-feature",
    "-language:postfixOps",
    "-language:reflectiveCalls",
    "-language:implicitConversions",
    "-language:higherKinds",
    "-language:existentials",
    "-deprecation",
  ),

  libraryDependencies ++= Seq(
    "org.scalactic"           %%% "scalactic"               % ScalaTestVersion    % Test,
    "org.scalatest"           %%% "scalatest"               % ScalaTestVersion    % Test,
  ),

  // This is so that assets added to JAR files are made available to dependent projects.
  // Without this, only classes and resources are made available.
  exportJars := true,

  copyJarToExplodedWar := copyJarFile((Compile / packageBin).value, ExplodedWarLibPath, JarFilesToExcludeFromWar.contains, matchRawJarName = true),
  copyJarToLiferayWar  := copyJarFile((Compile / packageBin).value, LiferayWarLibPath,  JarFilesToExcludeFromLiferayWar.contains, matchRawJarName = true)
)

lazy val scala2CommonSettings = baseCommonSettings ++ Seq(

  scalacOptions ++= Seq(
    "-Xasync",             // for `scala-async` 1.0.0 or greater
    "-Ymacro-annotations", // for Scala 2.13
    "-Ytasty-reader",      // for Scala 2.13 reading Scala 3 modules
    "-Xsource:3",          // for Scala 2.13 -> Scala 3 migration
    "-Wconf:cat=scala3-migration:w", // for Scala 2.13 -> Scala 3 migration
    "-Xsource-features:v2.13.14",
//    "-Wnonunit-statement",
    // Consider the following flags
//    "-feature",
//    "-unchecked",
//    "-Xfatal-warnings",
//    "-Xlint",
//    "-Yno-adapted-args",
//    "-Ywarn-dead-code",        // N.B. doesn't work well with the ??? hole
//    "-Ywarn-numeric-widen",
//    "-Ywarn-value-discard",
//    "-Xfuture",
  ),
)

lazy val scala3CommonSettings = baseCommonSettings ++ Seq(
  scalaVersion := scala3,
  scalacOptions ++= Seq(
  ),
)

lazy val commonScalaJvmSettings = Seq(
  libraryDependencies ++= Seq(
    "org.scalatestplus" %%% "junit-4-13"    % "3.2.20.0" % Test,
    "org.scalatestplus" %%% "mockito-5-23"  % "3.2.20.0" % Test,
    "org.scalatestplus" %%% "selenium-4-21" % "3.2.19.0" % Test,
  )
)

lazy val commonScalaJsSettings = Seq(

  libraryDependencies += "org.scala-js" %%% "scala-js-macrotask-executor" % ScalaJsMacrotaskExecutor,
  libraryDependencies += ("org.scala-js" %%% "scalajs-java-securerandom" % ScalaJsSecureRandomVersion).cross(CrossVersion.for3Use2_13),

  packageJSDependencies / skip   := false,
  scalaJSLinkerConfig            ~= (_.withSourceMap(false).withESFeatures(_.withESVersion(ESVersion.ES2018))),
  scalaJSLinkerConfig            ~= (_.withBatchMode(sys.env.contains("CI"))),

//  scalaJSLinkerConfig in (Compile, fastOrFullOptJS) ~= { _.withParallel(false) },
//  scalaJSLinkerConfig ~= { _.withOptimizer(false) },

  Compile / scalaJSUseMainModuleInitializer := true,
  Test    / scalaJSUseMainModuleInitializer := false,
  fullOptMinJS := {
    val linkedFileAttr = (Compile / fullOptJS).value
    val rootDir        = (ThisBuild / baseDirectory).value
    val cacheDir       = streams.value.cacheDirectory / "scalajs-terser"
    val log            = streams.value.log

    if (skipUglify.value) {
      linkedFileAttr
    } else {
      val linkedFile   = linkedFileAttr.data
      val minifiedFile = minifyWithTerser(rootDir, cacheDir, linkedFile, linkedFile.getParentFile / (linkedFile.base + ".min.js"), log)
      linkedFileAttr.map(_ => minifiedFile)
    }
  },
  fastOrFullOptJS := {
    if (preferFastOptJS.value)
      (Compile / fastOptJS).value
    else
      fullOptMinJS.value
  }
)

lazy val assetsSettings = Seq(

  // We require node anyway for Scala.js testing
  JsEngineKeys.engineType               := JsEngineKeys.EngineType.Node,

  // Less
  Assets / LessKeys.less / includeFilter   := "*.less",
  Assets / LessKeys.compress               := false,

  // Terser
  Assets / pipelineStages                  := { if (skipUglify.value) Seq() else Seq(terser) },

  // Minify all JavaScript files which are not minified/debug and which don't already have a minified version
  terser / includeFilter                   := "*.js" && FileHasNoMinifiedVersionFilter && -FileIsMinifiedVersionFilter,
  // 2022-06-15: Tried to write the filter using `Glob`, etc. but can't seem to be able to convert that to a
  // `FileFilter`. So doing this "by hand".
  terser / excludeFilter                   := HiddenFileFilter || "*.min.js" || "*-debug.js" || new SimpleFileFilter(f =>
    f.getPath.startsWith((Assets / WebKeys.webModuleDirectory).value.getPath)                        ||
    // Found out that: 1. `endsWith` is not type-safe 2. `Path.iterator` returns `Path`s :(
    f.toPath.iterator().asScala.map(_.toString).toList.endsWith("acme" :: "map" :: "map.js" :: Nil) ||
    f.toPath.iterator().asScala.map(_.toString).toList.endsWith("ponyfill.es2018.js" :: Nil)        ||
    f.toPath.iterator().asScala.map(_.toString).toList.endsWith("text-expander-element-bundle.js" :: Nil)
  ),
  terser := {
    val include   = (terser / includeFilter).value
    val exclude   = (terser / excludeFilter).value
    val rootDir   = (ThisBuild / baseDirectory).value
    val targetDir = (Assets / WebKeys.webTarget).value / "terser" / "main"
    val cacheDir  = streams.value.cacheDirectory / "assets-terser"
    val log       = streams.value.log

    mappings =>
      val minMappings =
        for {
          (file, relativePath) <- mappings
          if ! file.isDirectory && include.accept(file) && ! exclude.accept(file)
        } yield {
          val minPath      = relativePath.substring(0, relativePath.length - ".js".length) + ".min.js"
          val minifiedFile = minifyWithTerser(rootDir, cacheDir / relativePath, file, targetDir / minPath, log)
          minifiedFile -> minPath
        }

      mappings ++ minMappings
  },

  // CSS linting (after LESS compilation)
  lintCss := {
    if (!skipLintCss.value) {
      val log       = streams.value.log
      val _         = (Assets / LessKeys.less).value
      val rootDir   = (ThisBuild / baseDirectory).value
      val targetDir = (Assets / WebKeys.webTarget).value / "less" / "main"

      if (targetDir.exists()) {
        import scala.sys.process._
        val stylelint = (rootDir / "node_modules" / ".bin" / "stylelint").getAbsolutePath
        val exitCode  = Process(
          Seq(stylelint, s"${targetDir.getAbsolutePath}/**/*.css"),
          rootDir
        ).!
        if (exitCode != 0)
          throw new MessageOnlyException("stylelint found CSS errors in compiled LESS output")
        log.info(s"CSS lint passed")
      }
    }
  },

  // By default sbt-web places resources under META-INF/resources/webjars. We don't support this yet so we fix it back.
  // Also filter out a few things.
  Assets / WebKeys.exportedMappings := {

    lintCss.value

    val FullWebJarPrefix = s"${org.webjars.WebJarAssetLocator.WEBJARS_PATH_PREFIX}/${moduleName.value}/${version.value}/"

    def includePath(path: String) = {

      val lastPath = path.split("/").last
      val ext      = IO.split(lastPath)._2

      ext != "" && ext != "less" && path.startsWith(FullWebJarPrefix)
    }

    (Assets / WebKeys.exportedMappings).value collect {
      case (file, path) if includePath(path) => file -> path.substring(FullWebJarPrefix.length)
    }
  }
)

// This project contains utilities with few dependencies. It is mostly cross-JS/JVM platforms, with
// a few exceptions that are JS- or JVM-only. `common` is not a good name. On the other hand,
// `utils` is also very general. Can we find something more telling?
lazy val common = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Full) in file("common"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-common",
    libraryDependencies += ("org.typelevel"          %%% "cats-kernel"       % CatsVersion).cross(CrossVersion.for3Use2_13),
    libraryDependencies += ("org.typelevel"          %%% "cats-core"         % CatsVersion).cross(CrossVersion.for3Use2_13),
    libraryDependencies +=  "co.fs2"                 %%% "fs2-core"          % CatsFs2Version,
    libraryDependencies +=  "co.fs2"                 %%% "fs2-io"            % CatsFs2Version,
    libraryDependencies +=  "com.github.cb372"       %%% "cats-retry"        % CatsRetryVersion,
    libraryDependencies +=  "com.beachape"           %%% "enumeratum"        % EnumeratumVersion,
    libraryDependencies +=  "com.beachape"           %%% "enumeratum-circe"  % EnumeratumCirceVersion,
    libraryDependencies +=  "org.log4s"              %%% "log4s"             % Log4sVersion,
    libraryDependencies +=  "org.parboiled"          %%% "parboiled"         % Parboiled2Version,
    libraryDependencies +=  "com.lihaoyi"            %%% "pprint"            % PPrintVersion,
    libraryDependencies += ("org.orbeon"             %%% "msv"               % MsvVersion).cross(CrossVersion.for2_13Use3),
    crossScalaVersions := supportedScalaVersions
  )
  .jvmSettings(commonScalaJvmSettings)
  .jvmSettings(
    (Compile / unmanagedJars) := myFindUnmanagedJars(
      Runtime,
      unmanagedBase.value,
      (unmanagedJars / includeFilter).value,
      (unmanagedJars / excludeFilter).value
    ),
    libraryDependencies += "org.scala-js"                      %% "scalajs-stubs" % ScalaJsStubsVersion % Provided,
    libraryDependencies += "org.slf4j"                         %  "slf4j-api"     % Slf4jVersion,
    libraryDependencies += "org.apache.httpcomponents.client5" % "httpclient5"    % HttpComponents5Version,
  )
  .jsSettings(commonScalaJsSettings)
  .jsSettings(
    libraryDependencies += "org.scala-lang.modules" %%% "scala-async"           % ScalaAsyncVersion,
    libraryDependencies += ("io.github.cquiroz"      %%% "scala-java-time"       % ScalaJsTimeVersion % Test).cross(CrossVersion.for2_13Use3),
    libraryDependencies += ("io.github.cquiroz"      %%% "scala-java-time-tzdb"  % ScalaJsTimeVersion % Test).cross(CrossVersion.for2_13Use3),
    Compile / unmanagedJars := Nil
  )

lazy val commonJVM = common.jvm
lazy val commonJS  = common.js

// Custom DOM implementation. This must be cross-platform and have no dependencies.
lazy val dom = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Pure) in file("dom"))
  .settings(scala3CommonSettings*)
  .settings(
    name := "orbeon-dom",
    crossScalaVersions := scala3 :: supportedScalaVersions
  )
  .jsSettings(
    libraryDependencies += ("org.scala-js" %%% "scalajs-weakreferences" % ScalaJsWeakReferencesVersion).cross(CrossVersion.for3Use2_13)
  )

lazy val domJVM = dom.jvm.dependsOn(commonJVM)
lazy val domJS  = dom.js.dependsOn(commonJS)

lazy val webSupport = (project in file("web-support"))
  .dependsOn(commonJS)
  .settings(scala2CommonSettings*)
  .settings(commonScalaJsSettings)
  .enablePlugins(ScalaJSPlugin)
  .enablePlugins(JSDependenciesPlugin)
  .settings(
    Compile / unmanagedJars      := Nil,
    Compile / unmanagedClasspath := Nil
  )
  .settings(
    name := "orbeon-web-support",

    libraryDependencies ++= Seq(
      "org.scala-js"           %%% "scalajs-dom"     % ScalaJsDomVersion,
    ),
  )

lazy val embedding = (project in file("embedding"))
  .dependsOn(
    commonJVM,
    servletSupport,
    xformsClientServerJVM,
    formRunnerClientServerJVM,
  )
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-embedding",
    libraryDependencies += "javax.servlet"                     % "javax.servlet-api"   % JavaxServletApiVersion   % Provided,
    libraryDependencies += "jakarta.servlet"                   % "jakarta.servlet-api" % JakartaServletApiVersion % Provided,
    libraryDependencies += "commons-io"                        % "commons-io"          % CommonsIoVersion,
    libraryDependencies += "org.apache.httpcomponents.client5" % "httpclient5"         % HttpComponents5Version,
  )

lazy val embeddingWar = (project in file("embedding-war"))
  .settings(
    name := "orbeon-embedding-war",
  )
  .dependsOn(
    embedding
  )
  .settings(OrbeonWebappPlugin.projectSettings*)
  .settings(scala2CommonSettings*)
  .settings(
    Compile / resourceGenerators ++= Seq(
      EmbeddingAngularGenerator.task.taskValue,
      EmbeddingReactGenerator.task.taskValue
    ),
    clean := {
      clean.value

      // Delete dist/node_modules directories (JS builds)
      Seq(
        (Compile / sourceDirectory).value / "angular" / "dist",
        (Compile / sourceDirectory).value / "angular" / "node_modules",
        (Compile / sourceDirectory).value / "react" / "dist",
        (Compile / sourceDirectory).value / "react" / "node_modules"
      ).foreach(IO.delete)
    }
  )

lazy val xformsFilter = (project in file("xforms-filter"))
  .dependsOn(
    commonJVM,
    servletSupport
  )
  .settings(scala3CommonSettings*)
  .settings(
    name := "orbeon-xforms-filter",
    libraryDependencies += "javax.servlet"                     % "javax.servlet-api"   % JavaxServletApiVersion   % Provided,
    libraryDependencies += "jakarta.servlet"                   % "jakarta.servlet-api" % JakartaServletApiVersion % Provided,
    libraryDependencies += "commons-io"                        % "commons-io"          % CommonsIoVersion,
    libraryDependencies += "org.apache.httpcomponents.client5" % "httpclient5"         % HttpComponents5Version,
  )

lazy val xformsFilterWar = (project in file("xforms-filter-war"))
  .settings(
    name := "orbeon-xforms-filter-war",
  )
  .dependsOn(
    xformsFilter
  )
  .settings(OrbeonWebappPlugin.projectSettings*)
  .settings(scala2CommonSettings*)

lazy val authorizer = (project in file("authorizer"))
  .dependsOn(
    commonJVM,
    servletSupport
  )
  .settings(scala3CommonSettings*)
  .settings(
    name := "orbeon-authorizer",
    libraryDependencies += "javax.servlet"      % "javax.servlet-api"         % JavaxServletApiVersion      % Provided,
    libraryDependencies += "jakarta.servlet"    % "jakarta.servlet-api"       % JakartaServletApiVersion    % Provided
  )

lazy val authorizerWar = (project in file("authorizer-war"))
  .settings(
    name := "orbeon-authorizer-war",
  )
  .dependsOn(
    authorizer
  )
  .settings(OrbeonWebappPlugin.projectSettings*)
  .settings(scala2CommonSettings*)

lazy val fullPortlet = (project in file("full-portlet"))
  .dependsOn(
    portletSupport,
    core
  )
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-full-portlet",
    libraryDependencies += "javax.portlet"       % "portlet-api"               % JavaxPortletApiVersion      % Provided,
    libraryDependencies += "com.liferay"         % "javax.portlet"             % JakartaPortletApiVersion    % Provided,
    libraryDependencies += "javax.servlet"               % "javax.servlet-api"               % JavaxServletApiVersion      % Provided,
    libraryDependencies += "jakarta.servlet"             % "jakarta.servlet-api"             % JakartaServletApiVersion    % Provided,
    libraryDependencies += "com.liferay.portal"          % "portal-service"                  % LiferayPortalServiceVersion % Provided,
    libraryDependencies += "com.liferay.portal"          % "com.liferay.portal.kernel"       % LiferayPortalKernelVersion  % Provided
  )

lazy val formRunnerProxyPortlet = (project in file("proxy-portlet"))
  .dependsOn(
    portletSupport,
  )
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-proxy-portlet",

    libraryDependencies += "javax.portlet"       % "portlet-api"               % JavaxPortletApiVersion      % Provided,
    libraryDependencies += "com.liferay"         % "javax.portlet"             % JakartaPortletApiVersion    % Provided,
    libraryDependencies += "javax.servlet"               % "javax.servlet-api"               % JavaxServletApiVersion      % Provided,
    libraryDependencies += "jakarta.servlet"             % "jakarta.servlet-api"             % JakartaServletApiVersion    % Provided,
    libraryDependencies += "com.liferay.portal"          % "portal-service"                  % LiferayPortalServiceVersion % Provided,
    libraryDependencies += "com.liferay.portal"          % "com.liferay.portal.kernel"       % LiferayPortalKernelVersion  % Provided,
    libraryDependencies += "org.scala-lang.modules"      %% "scala-xml"                      % ScalaXmlVersion,
  )

lazy val formRunnerProxyPortletWar = (project in file("proxy-portlet-war"))
  .dependsOn(
    formRunnerProxyPortlet
  )
  .settings(OrbeonWebappPlugin.projectSettings*)
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-proxy-portlet-war",

    // Exclude log4j JAR files to avoid conflicts with Liferay's log4j
    Runtime / fullClasspath := (Runtime / fullClasspath).value.filterNot(_.data.getName.contains("log4j")),

    OrbeonWebappPlugin.autoImport.webappPostProcess := {
      val srcPortletXml = (OrbeonWebappPlugin.autoImport.webappPrepare / sourceDirectory).value / "WEB-INF" / "portlet.xml"
      val formRunnerUrl = liferayFormRunnerUrl.value
      val packages      = liferayPackages.value
      val log           = streams.value.log

      val (portletClass, filterClass) = packages.toLowerCase match {
        case "jakarta" =>
          (
            "org.orbeon.oxf.portlet.JakartaOrbeonProxyPortlet",
            "org.orbeon.oxf.portlet.liferay.JakartaAddLiferayUserHeadersFilter"
          )
        case "javax" =>
          (
            "org.orbeon.oxf.portlet.OrbeonProxyPortlet",
            "org.orbeon.oxf.portlet.liferay.AddLiferayUserHeadersFilter"
          )
        case other =>
          sys.error(s"Invalid `liferayPackages` value: '$other' (expected 'javax' or 'jakarta')")
      }

      webappTarget => {
        val targetPortletXml = webappTarget / "WEB-INF" / "portlet.xml"
        val srcContent       = IO.read(srcPortletXml)
        val updatedContent   =
          srcContent
            .replace(
              "<portlet-class>org.orbeon.oxf.portlet.OrbeonProxyPortlet</portlet-class>",
              s"<portlet-class>$portletClass</portlet-class>"
            )
            .replace(
              "<filter-class>org.orbeon.oxf.portlet.liferay.AddLiferayUserHeadersFilter</filter-class>",
              s"<filter-class>$filterClass</filter-class>"
            )
            .replaceAll(
              """(<name>form-runner-url</name>\s*<value>)[^<]*(</value>)""",
              s"$$1${scala.util.matching.Regex.quoteReplacement(formRunnerUrl)}$$2"
            )

        if (! targetPortletXml.exists() || IO.read(targetPortletXml) != updatedContent) {
          log.info(s"Updating ${targetPortletXml.absolutePath} (packages=$packages, form-runner-url=$formRunnerUrl)")
          IO.write(targetPortletXml, updatedContent)
        }
      }
    },

    deployProxyPortletWar := {
      val log       = streams.value.log
      val warFile   = (Keys.`package`).value
      val deployDir = liferayDeployDir.value

      if (! deployDir.exists())
        sys.error(s"Liferay deploy directory does not exist: ${deployDir.absolutePath}")

      val targetWarFile = deployDir / "orbeon-proxy-portlet.war"
      log.info(s"Deploying ${targetWarFile.absolutePath} (packages=${liferayPackages.value}, form-runner-url=${liferayFormRunnerUrl.value})")
      IO.copyFile(warFile, targetWarFile, preserveLastModified = false)
      targetWarFile
    }
  )

lazy val portletSupport = (project in file("portlet-support"))
  .dependsOn(embedding)
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-portlet-support",
    libraryDependencies += "javax.portlet"       % "portlet-api"               % JavaxPortletApiVersion      % Provided,
    libraryDependencies += "com.liferay"         % "javax.portlet"             % JakartaPortletApiVersion    % Provided,
    libraryDependencies += "javax.servlet"               % "javax.servlet-api"               % JavaxServletApiVersion      % Provided,
    libraryDependencies += "jakarta.servlet"             % "jakarta.servlet-api"             % JakartaServletApiVersion    % Provided,
    libraryDependencies += "com.liferay.portal"          % "portal-service"                  % LiferayPortalServiceVersion % Provided,
    libraryDependencies += "com.liferay.portal"          % "com.liferay.portal.kernel"       % LiferayPortalKernelVersion  % Provided
  )

lazy val formRunner = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Full) in file("form-runner"))
  .dependsOn(xpathFormatter)
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-form-runner",
    libraryDependencies += "com.github.cornerman" %%% "sloth" % SlothVersion,
  )

lazy val s3TestSettings = Seq(
  // If not on Travis and missing required environment variables, exclude S3 tests
  Test / testOptions += {
    val project       = thisProject.value.id
    val travis        = sys.env.contains("TRAVIS")
    val s3TestEnvVars = Seq(
      "S3_TEST_REGION",
      "S3_TEST_ACCESSKEY",
      "S3_TEST_SECRETACCESSKEY"
    ).forall(sys.env.contains)

    println(s"S3 configuration for $project: Travis=$travis, S3_TEST_* environment variables=$s3TestEnvVars")

    if (!travis && !s3TestEnvVars) Tests.Argument(TestFrameworks.ScalaTest, "-l", "S3")
    else                           Tests.Argument(TestFrameworks.ScalaTest)
  }
)

lazy val formRunnerJVM = formRunner.jvm
  .dependsOn(
    xformsJVM,
    core      % "test->test;compile->compile",
    xformsJVM % "test->test;compile->compile",
    portletSupport,
    formRunnerCommonJVM,
    formRunnerClientServerJVM
  )
  .enablePlugins(SbtWeb)
  .settings(assetsSettings*)
  .configs(DatabaseTest, DebugDatabaseTest, DebugTest, FipsTest)
  .settings(scala2CommonSettings*)
  .settings(inConfig(DatabaseTest)(Defaults.testSettings)*)
  .settings(inConfig(DebugDatabaseTest)(Defaults.testSettings)*)
  .settings(inConfig(DebugTest)(Defaults.testSettings)*)
  .settings(inConfig(FipsTest)(Defaults.testSettings)*)
  .settings(commonScalaJvmSettings)
  .settings(jUnitTestOptions*)
  .settings(s3TestSettings)
  .settings(
    Test / javaOptions += "-Dorbeon.test.pdfa-validator.classpath=" +
      (pdfaValidator / Runtime / fullClasspath).value.files.map(_.getAbsolutePath).mkString(java.io.File.pathSeparator)
  )
  .settings(
    DebugTest / sourceDirectory         := (Test / sourceDirectory).value,
    DebugTest / javaOptions             += "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=5005",

    DebugDatabaseTest / sourceDirectory := (DatabaseTest / sourceDirectory).value,
    DebugDatabaseTest / javaOptions     += "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=5005",

    FipsTest / javaOptions              += "-Dorg.bouncycastle.fips.approved_only=true",
    FipsTest / dependencyClasspath      := (FipsTest / dependencyClasspath).value.filterNot { attributed =>
      val name = attributed.data.getName
      name.startsWith("bcprov-") || name.startsWith("bcpkix-jdk") || name.startsWith("bcutil-jdk")
    }
  ).settings(
    libraryDependencies ++= Seq(
      "org.bouncycastle" % "bc-fips"     % "2.1.2"  % FipsTest,
      "org.bouncycastle" % "bcutil-fips" % "2.1.8"  % FipsTest,
      "org.bouncycastle" % "bcpkix-fips" % "2.1.13" % FipsTest
    ),
    libraryDependencies += "javax.servlet"        % "javax.servlet-api"         % JavaxServletApiVersion   % Provided,
    libraryDependencies += "jakarta.servlet"      % "jakarta.servlet-api"       % JakartaServletApiVersion % Provided,
    libraryDependencies += "javax.portlet"        % "portlet-api"               % JavaxPortletApiVersion   % Provided,
    libraryDependencies += "com.liferay"          % "javax.portlet"             % JakartaPortletApiVersion % Provided,

    libraryDependencies += "org.wildfly.security" % "wildfly-elytron-http-oidc" % WildFlyElytronHttpOidcVersion % Provided,

    libraryDependencies += "org.apache.poi"     % "poi"              % ApachePOIVersion % Provided, // PE only
    libraryDependencies += "org.apache.poi"     % "poi-ooxml"        % ApachePOIVersion % Provided, // PE only
    libraryDependencies += "org.apache.commons" % "commons-compress" % "1.28.0"         % Provided, // for POI, PE only

    libraryDependencies += "org.scala-lang.modules" %% "scala-parallel-collections" % ScalaParallelCollectionsVersion,

    libraryDependencies += "software.amazon.awssdk" % "s3"                            % AwsSdkVersion,
    libraryDependencies += "io.netty"               % "netty-codec-http"              % AwsNettyVersion,
    libraryDependencies += "io.netty"               % "netty-codec-http2"             % AwsNettyVersion,
    libraryDependencies += "io.netty"               % "netty-handler"                 % AwsNettyVersion,
    libraryDependencies += "io.netty"               % "netty-transport-classes-epoll" % AwsNettyVersion,

    libraryDependencies ++= Seq(
      "io.circe" %%% "circe-core",
      "io.circe" %%% "circe-generic",
      "io.circe" %%% "circe-parser"
    ).map(_ % CirceVersion),

    libraryDependencies ++= WebJarDependencies.map(_ % Test),
  )
  .settings(
    // Settings here as `.jvmSettings` above causes infinite recursion
    // Package Scala.js output into `orbeon-form-runner.jar`
    // This stores the optimized version. For development we need something else.
    (Compile / packageBin / mappings) ++= scalaJsFiles((formRunnerWeb / Compile / fastOrFullOptJS).value.data, FormRunnerResourcesPathInWar),
  )

lazy val formRunnerJS = formRunner.js
  .dependsOn(
    xformsRuntimeJS,
    formRunnerCommonJS,
    formRunnerClientServerJS,
    webFacades,
    formRunnerWeb % "test->compile"
  )
  .settings(commonScalaJsSettings)
  .enablePlugins(JSDependenciesPlugin)
  .settings(
    Compile / unmanagedJars      := Nil,
    Compile / unmanagedClasspath := Nil
  )
  .settings(

    Compile / scalaJSUseMainModuleInitializer := false,

    libraryDependencies            ++= Seq(
      "org.scala-js"           %%% "scalajs-dom"  % ScalaJsDomVersion,
      "io.udash"               %%% "udash-jquery" % ScalaJsJQueryVersion,
      "org.scala-lang.modules" %%% "scala-xml"    % ScalaXmlVersion
    ),

    jsDependencies                      += "org.webjars" % "jquery" % "3.6.4" / "jquery.js",
    Test / jsDependencies               += ProvidedJS / "ops/javascript/orbeon/util/jquery-orbeon.js" dependsOn "jquery.js",
    Test / unmanagedResourceDirectories += (xformsWeb / baseDirectory).value / "src" / "main" / "assets",

    fastOptJSToLocalResources := copyScalaJSToExplodedWar(
      (Compile / fastOptJS).value.data,
      (ThisBuild / baseDirectory).value,
      FormRunnerResourcesPathInWar
    ),

    fullOptJSToLocalResources := copyScalaJSToExplodedWar(
      (Compile / fullOptMinJS).value.data,
      (ThisBuild/ baseDirectory).value,
      FormRunnerResourcesPathInWar
    )
  )

lazy val formRunnerCommon = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Pure) in file("form-runner-common"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-form-runner-common"
  )

lazy val formRunnerCommonJVM = formRunnerCommon.jvm
  .dependsOn(
    commonJVM,
    xformsCommonJVM
  )

lazy val formRunnerCommonJS = formRunnerCommon.js
  .dependsOn(
    commonJS,
    xformsCommonJS
  )
  .settings(commonScalaJsSettings)
  .settings(
    Compile / unmanagedJars      := Nil,
    Compile / unmanagedClasspath := Nil
  )
  .settings(

    libraryDependencies            ++= Seq(
      "org.scala-js"           %%% "scalajs-dom"   % ScalaJsDomVersion,
      "io.udash"               %%% "udash-jquery"  % ScalaJsJQueryVersion,
      "org.scala-lang.modules" %%% "scala-xml"     % ScalaXmlVersion
    ),

    fastOptJSToLocalResources := copyScalaJSToExplodedWar(
      (Compile / fastOptJS).value.data,
      (ThisBuild / baseDirectory).value,
      FormRunnerResourcesPathInWar
    ),

    fullOptJSToLocalResources := copyScalaJSToExplodedWar(
      (Compile / fullOptMinJS).value.data,
      (ThisBuild/ baseDirectory).value,
      FormRunnerResourcesPathInWar
    )
  )

lazy val formRunnerClientServer = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Pure) in file("form-runner-client-server"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-form-runner-client-server",
  )

lazy val formRunnerClientServerJVM = formRunnerClientServer.jvm
  .dependsOn(
    commonJVM,
    xformsClientServerJVM
  )

lazy val formRunnerClientServerJS = formRunnerClientServer.js
  .dependsOn(
    commonJS,
    xformsClientServerJS
  )
  .settings(commonScalaJsSettings)
  .settings(
    Compile / unmanagedJars      := Nil,
    Compile / unmanagedClasspath := Nil
  )

lazy val xpathFormatter = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Pure) in file("xpath-formatter"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-xpath-formatter"
  )

lazy val xpathFormatterJVM = xpathFormatter.jvm

lazy val xpathFormatterJS = xpathFormatter.js
  .settings(commonScalaJsSettings)
  .settings(
    Test / jsEnv                 := new org.scalajs.jsenv.nodejs.NodeJSEnv(),
    Compile / unmanagedJars      := Nil,
    Compile / unmanagedClasspath := Nil
  )

lazy val formRunnerWeb = (project in file("form-runner-web"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-form-runner-web"
  )
  .dependsOn(
    commonJS,
    xformsWeb % "test->test;compile->compile",
    webFacades,
    formRunnerClientServerJS,
    contentFilterJS,
    xpathFormatterJS
  )
  .settings(commonScalaJsSettings)
  .enablePlugins(JSDependenciesPlugin)
  .settings(

    libraryDependencies            ++= Seq(
      "com.github.cornerman" %%% "sloth"           % SlothVersion,
      "org.scala-js"         %%% "scalajs-dom"     % ScalaJsDomVersion,
      "io.udash"             %%% "udash-jquery"    % ScalaJsJQueryVersion,
      "org.scala-lang.modules" %%% "scala-xml"     % ScalaXmlVersion
    ),

    fastOptJSToLocalResources := copyScalaJSToExplodedWar(
      (Compile / fastOptJS).value.data,
      (ThisBuild / baseDirectory).value,
      FormRunnerResourcesPathInWar
    ),

    fullOptJSToLocalResources := copyScalaJSToExplodedWar(
      (Compile / fullOptMinJS).value.data,
      (ThisBuild/ baseDirectory).value,
      FormRunnerResourcesPathInWar
    )
  )

lazy val formBuilder = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Full) in file("form-builder"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-form-builder"
  )

lazy val formBuilderJVM = formBuilder.jvm
  .enablePlugins(SbtWeb)
  .dependsOn(
    commonJVM,
    formRunnerJVM % "test->test;compile->compile",
    core          % "test->test;compile->compile"
  )
  .settings(commonScalaJvmSettings)
  .settings(jUnitTestOptions*)
  .settings(assetsSettings*)
  .settings(
    // Settings here as `.jvmSettings` above causes infinite recursion
    // Package Scala.js output into `orbeon-form-builder.jar`
    // This stores the optimized version. For development, we need something else.
    (Compile / packageBin / mappings) ++= scalaJsFiles((formBuilderJS / Compile / fastOrFullOptJS).value.data, FormBuilderResourcesPathInWar),
  )

lazy val formBuilderJS = formBuilder.js
  .dependsOn(
    commonJS,
    xformsWeb % "test->test;compile->compile",
    formRunnerWeb,
    coreCrossPlatformJS
  )
  .settings(commonScalaJsSettings)
  .enablePlugins(JSDependenciesPlugin)
  .settings(

    libraryDependencies ++= Seq(
      "com.github.cornerman" %%% "sloth"        % SlothVersion,
      "org.scala-js"         %%% "scalajs-dom"  % ScalaJsDomVersion
    ),

    fastOptJSToLocalResources := copyScalaJSToExplodedWar(
      (Compile / fastOptJS).value.data,
      (ThisBuild / baseDirectory).value,
      FormBuilderResourcesPathInWar
    ),

    fullOptJSToLocalResources := copyScalaJSToExplodedWar(
      (Compile / fullOptMinJS).value.data,
      (ThisBuild / baseDirectory).value,
      FormBuilderResourcesPathInWar
    )
  )

lazy val xforms = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Full) in file("xforms"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-xforms",

    libraryDependencies ++= Seq(
      "io.circe" %%% "circe-core",
      "io.circe" %%% "circe-generic",
      "io.circe" %%% "circe-parser"
    ).map(_ % CirceVersion)
  )

lazy val xformsJVM = xforms.jvm
  .dependsOn(
    commonJVM,
    xformsRuntimeJVM,
    xformsCommonJVM,
    contentFilterJVM,
    core % "test->test;compile->compile"
  )
  .enablePlugins(SbtWeb)
  .settings(assetsSettings*)
  .settings(commonScalaJvmSettings)
  .settings(jUnitTestOptions*)
  .settings(

    libraryDependencies += "javax.servlet"   % "javax.servlet-api"   % JavaxServletApiVersion   % Provided,
    libraryDependencies += "jakarta.servlet" % "jakarta.servlet-api" % JakartaServletApiVersion % Provided,

    // Add the path to the assets from the `xformsWeb` project so that they get processed in this project instead
    Assets / unmanagedSourceDirectories += (xformsWeb / baseDirectory).value / "src" / "main" / "assets",

    // Package Scala.js output into `orbeon-xforms.jar`
    // This stores the optimized version. For development, we need something else.
    (Compile / packageBin / mappings) ++= scalaJsFiles((xformsWeb     / Compile / fastOrFullOptJS).value.data, XFormsResourcesPathInWar),
  )

lazy val xformsJS = xforms.js
  .dependsOn(
    commonJS % "test->test;compile->compile",
    xformsCommonJS
  )
  .settings(commonScalaJsSettings)
  .settings(

    libraryDependencies ++= Seq(
      "org.scala-js"  %%% "scalajs-dom"      % ScalaJsDomVersion,
      "io.udash"      %%% "udash-jquery"     % ScalaJsJQueryVersion,
      "com.beachape"  %%% "enumeratum"       % EnumeratumVersion,
      "com.beachape"  %%% "enumeratum-circe" % EnumeratumCirceVersion,
    ),

    fastOptJSToLocalResources := copyScalaJSToExplodedWar(
      (Compile / fastOptJS).value.data,
      (ThisBuild / baseDirectory).value,
      XFormsResourcesPathInWar
    ),

    fullOptJSToLocalResources := copyScalaJSToExplodedWar(
      (Compile / fullOptMinJS).value.data,
      (ThisBuild / baseDirectory).value,
      XFormsResourcesPathInWar
    )
  )

lazy val xformsClientServer = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Pure) in file("xforms-client-server"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-xforms-client-server",
    libraryDependencies += "com.lihaoyi" %%% "scalatags" % ScalatagsVersion,
    libraryDependencies ++= Seq(
      "io.circe" %%% "circe-core",
      "io.circe" %%% "circe-generic",
      "io.circe" %%% "circe-parser"
    ).map(_ % CirceVersion)
  )

lazy val xformsClientServerJVM = xformsClientServer.jvm
  .dependsOn(
    commonJVM,
    domJVM
  )

lazy val xformsClientServerJS = xformsClientServer.js
  .dependsOn(
    commonJS,
    domJS
  )
  .settings(commonScalaJsSettings)
  .settings(
    Compile / unmanagedJars      := Nil,
    Compile / unmanagedClasspath := Nil
  )

lazy val xformsCommon = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Full) in file("xforms-common"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-xforms-common",
    libraryDependencies += "com.chuusai" %% "shapeless" % ShapelessVersion,
  )
  .settings(
    libraryDependencies ++= Seq(
      "org.scala-lang" % "scala-reflect" % mainScalaVersion,
    )
  )

lazy val xformsCommonJVM = xformsCommon.jvm
  .dependsOn(
    commonJVM,
    domJVM,
    xformsClientServerJVM,
    core,
    coreCrossPlatformJVM // implied
  )

lazy val xformsCommonJS = xformsCommon.js
  .dependsOn(
    commonJS,
    domJS,
    xformsClientServerJS,
    coreCrossPlatformJS
  )
  .settings(commonScalaJsSettings)
  .settings(
    Compile / unmanagedJars      := Nil,
    Compile / unmanagedClasspath := Nil
  )

lazy val xformsAnalysis = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Full) in file("xforms-analysis"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-xforms-analysis",

    libraryDependencies ++= Seq(
      "io.circe" %%% "circe-core",
      "io.circe" %%% "circe-generic",
      "io.circe" %%% "circe-parser"
    ).map(_ % CirceVersion)
  )

lazy val xformsAnalysisJVM = xformsAnalysis.jvm
  .dependsOn(
    xformsCommonJVM
  )

lazy val xformsAnalysisJS = xformsAnalysis.js
  .dependsOn(
    xformsCommonJS
  )
  .settings(commonScalaJsSettings)
  .settings(
    Compile / unmanagedJars      := Nil,
    Compile / unmanagedClasspath := Nil
  )

lazy val xformsCompiler = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Full) in file("xforms-compiler"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-xforms-compiler",

    libraryDependencies ++= Seq(
      "io.circe" %%% "circe-core",
      "io.circe" %%% "circe-generic",
      "io.circe" %%% "circe-parser"
    ).map(_ % CirceVersion)
  )

lazy val xformsCompilerJVM = xformsCompiler.jvm
  .dependsOn(
    xformsAnalysisJVM,
    core % "test->test;compile->compile",
    coreCrossPlatformJVM // implied
  )
  .settings(scala2CommonSettings*)
  .settings(jUnitTestOptions*)

lazy val xformsCompilerJS = xformsCompiler.js
  .dependsOn(
    xformsAnalysisJS,
    coreCrossPlatformJS
  )
  .settings(commonScalaJsSettings)

lazy val xformsRuntime = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Full) in file("xforms-runtime"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-xforms-runtime",

    libraryDependencies += "org.scala-lang.modules" %%% "scala-xml" % ScalaXmlVersion,
    libraryDependencies += "org.parboiled"          %%% "parboiled" % Parboiled2Version,

    libraryDependencies ++= Seq(
      "io.circe" %%% "circe-core",
      "io.circe" %%% "circe-generic",
      "io.circe" %%% "circe-parser"
    ).map(_ % CirceVersion)
  )

lazy val xformsRuntimeJVM = xformsRuntime.jvm
  .dependsOn(
    xformsCompilerJVM, // "real" compiler is only on JVM side
    xformsAnalysisJVM,
    core,
    coreCrossPlatformJVM // implied
  )

lazy val xformsRuntimeJS = xformsRuntime.js
  .dependsOn(
    xformsCompilerJS, // stubs and shared stuff
    xformsAnalysisJS,
    coreCrossPlatformJS
  )
  .settings(commonScalaJsSettings)
  .settings(
    Compile / unmanagedJars      := Nil,
    Compile / unmanagedClasspath := Nil
  )
  .settings(
    libraryDependencies ++= Seq(
      "org.scala-lang" % "scala-reflect" % mainScalaVersion,
    )
  )

lazy val xformsWeb = (project in file("xforms-web"))
  .settings(scala2CommonSettings*)
  .settings(commonScalaJsSettings)
  .enablePlugins(ScalaJSPlugin)
  .enablePlugins(JSDependenciesPlugin)
  .dependsOn(
    commonJS % "test->test;compile->compile",
    webSupport,
    webFacades,
    xformsClientServerJS,
  )
  .settings(
    Compile / unmanagedJars      := Nil,
    Compile / unmanagedClasspath := Nil
  )
  .settings(
    name := "orbeon-xforms-web",

    libraryDependencies            ++= Seq(
      "com.lihaoyi"            %%% "scalatags"        % ScalatagsVersion,
      "org.scala-lang.modules" %%% "scala-xml"        % ScalaXmlVersion,
      "org.log4s"              %%% "log4s"            % Log4sVersion,
      "org.scala-js"           %%% "scalajs-dom"      % ScalaJsDomVersion    withSources(),
      "io.udash"               %%% "udash-jquery"     % ScalaJsJQueryVersion withSources(),
      "com.beachape"           %%% "enumeratum"       % EnumeratumVersion,
      "com.beachape"           %%% "enumeratum-circe" % EnumeratumCirceVersion,
      ("io.github.cquiroz"      %%% "scala-java-time"  % ScalaJsTimeVersion).cross(CrossVersion.for2_13Use3),
    ),

    jsDependencies                      += "org.webjars" % "jquery" % "3.6.4" / "jquery.js",
    Test / jsDependencies               += ProvidedJS / "ops/javascript/orbeon/util/jquery-orbeon.js" dependsOn "jquery.js",
    Test / unmanagedResourceDirectories += baseDirectory.value / "src" / "main" / "assets",

    libraryDependencies ++= Seq(
      "io.circe" %%% "circe-core",
      "io.circe" %%% "circe-generic",
      "io.circe" %%% "circe-parser"
    ).map(_ % CirceVersion),

    fastOptJSToLocalResources := copyScalaJSToExplodedWar(
      (Compile / fastOptJS).value.data,
      (ThisBuild / baseDirectory).value,
      XFormsResourcesPathInWar
    ),

    fullOptJSToLocalResources := copyScalaJSToExplodedWar(
      (Compile / fullOptMinJS).value.data,
      (ThisBuild / baseDirectory).value,
      XFormsResourcesPathInWar
    )
  )

lazy val pdfaValidator = (project in file("pdfa-validator"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "pdfa-validator",
    libraryDependencies += "org.verapdf" % "validation-model" % VeraPdfVersion
  )

lazy val fileScanExample = (project in file("file-scan-example"))
  .dependsOn(xformsJVM)
  .settings(scala2CommonSettings*)
  .settings(
    name := "file-scan-example"
  )

lazy val fileScanExample2 = (project in file("file-scan-v2-example"))
  .dependsOn(xformsJVM)
  .settings(scala2CommonSettings*)
  .settings(
    name := "file-scan-v2-example"
  )

lazy val contentFilter = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Full) in file("content-filter"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-content-filter"
  )

lazy val contentFilterJVM = contentFilter.jvm
  .dependsOn(xformsRuntimeJVM)

lazy val contentFilterJS = contentFilter.js
  .dependsOn(commonJS)
  .settings(commonScalaJsSettings)
  .settings(
    Compile / unmanagedJars      := Nil,
    Compile / unmanagedClasspath := Nil
  )

lazy val webFacades = (project in file("web-facades"))
  .enablePlugins(ScalaJSPlugin)
  .dependsOn(commonJS)
  .settings(scala2CommonSettings*)
  .settings(commonScalaJsSettings*)
  .settings(
    name := "orbeon-web-facades",

    libraryDependencies ++= Seq(
      "org.scala-js" %%% "scalajs-dom"  % ScalaJsDomVersion,
      "io.udash"     %%% "udash-jquery" % ScalaJsJQueryVersion
    )
  )

lazy val coreCrossPlatform = (crossProject(JVMPlatform, JSPlatform).crossType(CrossType.Full) in file("core-cross-platform"))
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-core-cross-platform"
  )
  .settings(
    libraryDependencies ++= Seq(
      "org.parboiled"   %%% "parboiled"     % Parboiled2Version,
      "org.scala-lang"  %   "scala-reflect" % mainScalaVersion,
    ),

    libraryDependencies ++= Seq(
      "io.circe" %%% "circe-core",
      "io.circe" %%% "circe-generic",
      "io.circe" %%% "circe-parser"
    ).map(_ % CirceVersion)
  )

lazy val coreCrossPlatformJVM = coreCrossPlatform.jvm
  .dependsOn(
    commonJVM,
    domJVM
  )
  .settings(
    libraryDependencies ++= CoreLibraryDependencies
  )

lazy val coreCrossPlatformJS = coreCrossPlatform.js
  .dependsOn(commonJS)
  .dependsOn(domJS)
  .settings(commonScalaJsSettings)
  .settings(
    libraryDependencies ++= Seq(
      ("org.xml"     %%% "sax"         % SaxVersion).cross(CrossVersion.for2_13Use3),
      ("org.orbeon"  %%% "saxon-xpath" % SaxonJsVersion).cross(CrossVersion.for2_13Use3),
      ("org.orbeon"  %%% "xerces"      % XercesVersion).cross(CrossVersion.for2_13Use3),
      "com.chuusai"  %%  "shapeless"   % ShapelessVersion,
      "org.scala-js" %%% "scalajs-dom" % ScalaJsDomVersion,
    ),
    Compile / unmanagedJars      := Nil,
    Compile / unmanagedClasspath := Nil
  )

lazy val core = (project in file("src"))
  .enablePlugins(BuildInfoPlugin, SbtWeb)
  .dependsOn(
    coreCrossPlatformJVM,
    commonJVM,
    domJVM,
    servletSupport,
    xformsFilter // only for access to a constant
  )
  .configs(DebugTest)
  .settings(scala2CommonSettings*)
  .settings(unmanagedJarsSettings*)
  .settings(commonScalaJvmSettings)
  .settings(inConfig(DebugTest)(Defaults.testSettings)*)
  .settings(assetsSettings*)
  .settings(
    name                               := "orbeon-core",

    buildInfoPackage                   := "org.orbeon.oxf.common",
    buildInfoKeys                      := Seq[BuildInfoKey](
      "orbeonVersion" -> orbeonVersionFromProperties.value,
      "orbeonEdition" -> orbeonEditionFromProperties.value
    ),

    crossScalaVersions                 := Nil,
    defaultConfiguration               := Some(Compile),

    ThisProject / sourceDirectory      := baseDirectory.value // until we have a more standard layout
  )
  .settings(jUnitTestOptions*)
  .settings(
    DebugTest / javaOptions            += "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=5005",
    libraryDependencies                ++= CoreLibraryDependencies,
    libraryDependencies                 += "org.scala-lang.modules" %% "scala-parallel-collections" % ScalaParallelCollectionsVersion % Test,
    libraryDependencies                 += "org.scala-lang"         %  "scala-library"              % scalaVersion.value withSources() // Scala library sources to be automatically downloaded by IntelliJ
  )

// Common types for Javax and Jakarta servlets
lazy val servletSupport = (project in file("servlet-support"))
  .dependsOn(commonJVM)
  .settings(scala2CommonSettings*)
  .settings(
    name := "orbeon-servlet-support",
    libraryDependencies += "javax.servlet"    %   "javax.servlet-api"   % JavaxServletApiVersion      % Provided,
    libraryDependencies += "jakarta.servlet"  %   "jakarta.servlet-api" % JakartaServletApiVersion    % Provided,
    libraryDependencies += ("org.typelevel"    %%% "cats-kernel"         % CatsVersion).cross(CrossVersion.for3Use2_13),
    libraryDependencies += ("org.typelevel"    %%% "cats-core"           % CatsVersion).cross(CrossVersion.for3Use2_13),
  )

// JAR file for dynamic servlet instantiation
lazy val servletContainerInitializer = (project in file("servlet-container-initializer"))
  .dependsOn(formRunnerJVM)
  .settings(scala2CommonSettings*)
  .settings(
    name := "servlet-container-initializer",
    libraryDependencies += "javax.servlet"   % "javax.servlet-api"   % JavaxServletApiVersion   % Provided,
    libraryDependencies += "jakarta.servlet" % "jakarta.servlet-api" % JakartaServletApiVersion % Provided
  )

val DemoSqliteDatabaseResourceManagerPaths = List(
  "demo-sqlite-database/src/main/resources",
  "orbeon-war/jvm/src/main/webapp/WEB-INF/resources"
)

lazy val demoSqliteDatabase = (project in file("demo-sqlite-database"))
  .dependsOn(formBuilderJVM, formRunnerJVM % "compile->db; compile->test", core % "compile->test")
  .settings(scala2CommonSettings*)
  .settings(
    name := "demo-sqlite-database",
    javaOptions ++= resourceManagerProperties((ThisBuild / baseDirectory).value, DemoSqliteDatabaseResourceManagerPaths),
    // See #6104: to avoid reflection warnings, at the cost of a few resource leaks
    javaOptions ++= (if (isJavaAtLeast("17")) Seq() else Seq("--illegal-access=deny")),
    javaOptions ++= (if (isJavaAtLeast("17")) Seq("--enable-native-access=ALL-UNNAMED") else Seq()),
    javaOptions ++= (if (isJavaAtLeast("24")) Seq("--sun-misc-unsafe-memory-access=allow") else Seq()),
    //javaOptions += "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=61155",
    fork := true // Fork so that the Java options are taken into account
  )

lazy val orbeonWarJVM = (project in file("orbeon-war/jvm"))
  .dependsOn(
    commonJVM,
    domJVM,
    core,
    xformsJVM,
    formRunnerJVM,
    formBuilderJVM,
    servletContainerInitializer,
    contentFilterJVM,
  )
  .settings(OrbeonWebappPlugin.projectSettings*)
  .settings(scala2CommonSettings*)
  .settings(
    name       := "orbeon-war",
    exportJars := false
  )
  .settings(WebJarPatcher.settings*)
  .settings(
    Compile / resourceGenerators += DemoSqliteDatabaseGenerator.task.taskValue,

    libraryDependencies ++= WebJarDependencies,
    libraryDependencies += "com.microsoft.playwright" % "playwright" % PlaywrightVersion % Test,

    Test / sourceGenerators += Def.task {
      val file = (Test / sourceManaged).value / "org" / "orbeon" / "fr" / "TestParametersFromSbt.scala"
      IO.write(file, s"""package org.orbeon.fr\nobject TestParametersFromSbt { val baseDirectory: String = "${(ThisBuild / baseDirectory).value.getAbsolutePath}" }\n""")
      Seq(file)
    }.taskValue,

    Test / parallelExecution := false,
    Test / testOptions       += Tests.Argument(TestFrameworks.ScalaTest, "-oF"),
    Test / testOptions       += {
      val packageFile = (Keys.`package`).value
      Tests.Setup(() => OrbeonSupport.dummyDependency(packageFile))
    }
  )

lazy val orbeonRedisJars = (project in file("redis-jars-project"))
  .settings(
    name := "orbeon-redis-jars",
    scalaVersion := mainScalaVersion,
    libraryDependencies ++= RedisLibraryDependencies,

    Compile / packageBin := {
      val redisJarsZipFile = (ThisBuild / baseDirectory).value / "build" / "orbeon-redis-jars.zip"
      val classpath        = (Compile / externalDependencyClasspath).value
      val allJars          = classpath.files.filter(_.getName.endsWith(".jar"))
      val filteredJars     = allJars.filter { jar =>
        val jarName = jar.getName.toLowerCase
        jarName.startsWith("redisson-all-") ||
        jarName.startsWith("redisson-tomcat-") ||
        jarName.startsWith("guava-") ||
        jarName.startsWith("failureaccess-") ||
        jarName.startsWith("fury-core-")
      }

      val targetDir = redisJarsZipFile.getParentFile
      if (!targetDir.exists()) {
        targetDir.mkdirs()
      }

      IO.zip(
        filteredJars.map(jar => jar -> jar.getName),
        redisJarsZipFile,
        None
      )

      redisJarsZipFile
    }
  )

lazy val dbToS3AttachmentMigration = (project in file("tools/db-to-s3-attachment-migration"))
  .dependsOn(formRunnerJVM, formRunnerJVM % "db->db")
  .configs(DatabaseTest, DebugDatabaseTest)
  .settings(scala2CommonSettings*)
  .settings(inConfig(DatabaseTest)(Defaults.testSettings)*)
  .settings(inConfig(DebugDatabaseTest)(Defaults.testSettings)*)
  .settings(jUnitTestOptions*)
  .settings(s3TestSettings)
  .settings(
    name                                := "db-to-s3-attachment-migration",
    libraryDependencies                 += "org.typelevel"            %% "cats-core"           % CatsVersion,
    libraryDependencies                 += "org.postgresql"           % "postgresql"           % PostgresqlVersion,
    libraryDependencies                 += "org.xerial"               % "sqlite-jdbc"          % SqliteJdbcVersion,
    libraryDependencies                 += "com.mysql"                    % "mysql-connector-j" % "8.4.0"          % DatabaseTest,
    libraryDependencies                 += "com.oracle.database.jdbc" % "ojdbc11"              % OracleJdbcVersion % DatabaseTest,
    libraryDependencies                 += "com.ibm.db2"              % "jcc"                  % "12.1.5.0"        % DatabaseTest,
    libraryDependencies                 += "com.microsoft.sqlserver"  % "mssql-jdbc"           % "13.6.2.jre11"   % DatabaseTest,
    assembly / mainClass                := Some("org.orbeon.tools.s3migration.Main"),
    assembly / assemblyJarName          := s"db-to-s3-attachment-migration-${version.value}.jar",
    assembly / assemblyMergeStrategy    := {
      case PathList("META-INF", "services", xs*) => MergeStrategy.concat
      case PathList("META-INF", xs*)             => MergeStrategy.discard
      case PathList("module-info.class")         => MergeStrategy.discard
      case x                                     => MergeStrategy.first
    },
    TaskKey[File]("proguard") := {
      val log         = streams.value.log
      val fatJar      = assembly.value
      val shrunkJar   = fatJar.getParentFile / fatJar.getName.replace(".jar", "-shrunk.jar")
      val proguardJar = (ThisBuild / baseDirectory).value / "lib_ant" / "proguard-7.7.0.jar"
      val javaHome    = System.getProperty("java.home")
      val configFile  = baseDirectory.value / "proguard.conf"

      log.info(s"Running ProGuard on ${fatJar.getName}...")
      val exitCode = scala.sys.process.Process(Seq(
        "java", "-jar", proguardJar.getAbsolutePath, s"@${configFile.getAbsolutePath}",
        "-injars",      s"${fatJar.getAbsolutePath}(!META-INF/services/java.net.spi.URLStreamHandlerProvider)",
        "-outjars",     shrunkJar.getAbsolutePath,
        "-libraryjars", s"$javaHome/jmods/java.base.jmod(!**.jar;!module-info.class)",
        "-libraryjars", s"$javaHome/jmods/java.sql.jmod(!**.jar;!module-info.class)",
        "-libraryjars", s"$javaHome/jmods/java.xml.jmod(!**.jar;!module-info.class)",
        "-libraryjars", s"$javaHome/jmods/java.naming.jmod(!**.jar;!module-info.class)",
        "-libraryjars", s"$javaHome/jmods/java.logging.jmod(!**.jar;!module-info.class)",
        "-libraryjars", s"$javaHome/jmods/java.desktop.jmod(!**.jar;!module-info.class)",
        "-libraryjars", s"$javaHome/jmods/java.management.jmod(!**.jar;!module-info.class)",
        "-libraryjars", s"$javaHome/jmods/java.net.http.jmod(!**.jar;!module-info.class)",
        "-libraryjars", s"$javaHome/jmods/java.security.sasl.jmod(!**.jar;!module-info.class)",
        "-libraryjars", s"$javaHome/jmods/java.security.jgss.jmod(!**.jar;!module-info.class)"
      )).!

      if (exitCode != 0) sys.error(s"ProGuard failed with exit code $exitCode")

      log.info(s"ProGuard output: ${shrunkJar.getName} (${shrunkJar.length() / 1024 / 1024} MB, was ${fatJar.length() / 1024 / 1024} MB)")
      shrunkJar
    },
    DatabaseTest / javaOptions          += {
      val fatJar  = (assembly / assemblyOutputPath).value
      val jarPath = (fatJar.getParentFile / fatJar.getName.replace(".jar", "-shrunk.jar")).getAbsolutePath
      s"-Ddb.to.s3.migration.jar=$jarPath"
    },
    DatabaseTest / testOptions          += {
      val fatJar    = (assembly / assemblyOutputPath).value
      val shrunkJar = fatJar.getParentFile / fatJar.getName.replace(".jar", "-shrunk.jar")
      if (shrunkJar.exists()) Tests.Argument(TestFrameworks.ScalaTest)
      else                    Tests.Argument(TestFrameworks.ScalaTest, "-l", "DBToS3MigrationJar")
    },
    DebugDatabaseTest / sourceDirectory := (DatabaseTest / sourceDirectory).value,
    DebugDatabaseTest / javaOptions     += "-agentlib:jdwp=transport=dt_socket,server=y,suspend=y,address=5005"
  )

// dbToS3AttachmentMigration alias: build JAR and run test
addCommandAlias("db-to-s3-attachment-migration-test", "; dbToS3AttachmentMigration / proguard; dbToS3AttachmentMigration / Db / test")

lazy val root = (project in file("."))
  .aggregate(
    commonJVM,
    commonJS,
    domJVM,
    core,
    xformsJVM,
    xformsWeb,
    formRunnerJVM,
    formRunnerJS,
    formRunnerWeb,
    formBuilderJVM,
    formBuilderJS,
    embeddingWar,
    formRunnerProxyPortletWar,
    xformsFilterWar,
    authorizerWar,
    fullPortlet,
    servletContainerInitializer,
    demoSqliteDatabase,
    orbeonWarJVM,
    orbeonRedisJars,
    dbToS3AttachmentMigration
  )
  .settings(
    // TEMP: override so that root project doesn't search under src
    ThisProject / sourceDirectory := baseDirectory.value / "root", // until we have a more standard layout
    publish                       := {},
    publishLocal                  := {},
    deployProxyPortletWar         := (formRunnerProxyPortletWar / deployProxyPortletWar).value,
    crossScalaVersions            := Nil // "crossScalaVersions must be set to Nil on the aggregating project"
  )
