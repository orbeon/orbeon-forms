package org.orbeon.sbt

import sbt.FilesInfo.{exists, hash, lastModified}
import sbt.Keys.*
import sbt.librarymanagement.LibraryManagementCodec.given
import sbt.nio.Keys.{watchTriggers, *}
import sbt.{Def, *}
import sjsonnew.support.scalajson.unsafe.{Converter, Parser}
import xsbti.{FileConverter, HashedVirtualFileRef}

import scala.jdk.CollectionConverters.*
import scala.sys.process.Process


object Compat {

  import sbt.util.CacheImplicits.{given, *}
  import sbt.util.CacheStoreFactory
  import sbt.util.FileFunction.UpdateFunction
  import sbt.util.FileInfo.Style

  def cached(storeFactory: CacheStoreFactory, inStyle: Style, outStyle: Style)(action: UpdateFunction): Set[File] => Set[File] =
    FileFunction.cached(
      storeFactory = storeFactory,
      inStyle      = inStyle,
      outStyle     = outStyle)(
      action       = action
    )
}

object OrbeonSupport {

  final case class ScalaJsBundle(
    moduleName   : String,
    jsFile       : File,
    sourceMapFile: Option[File]
  )

  val MatchJarNameRE               = """(.+)\.jar""".r
  val MatchRawJarNameRE            = """([^_]+)(?:_.*)?\.jar""".r

  def booleanSystemProperty(name: String, default: Boolean = false): Boolean =
    sys.props.get(name) match {
      case None              => default
      case Some("" | "true") => true
      case Some("false")     => false
      case Some(other)       =>
        throw new IllegalArgumentException(
          s"Invalid value '$other' for system property '$name' (expected 'true' or 'false')"
        )
    }

  // Matches the `sbt-prompt` (`PromptThemes.DefaultTheme`) prompt used in sbt 1.x:
  // `[<branch>] <project>: ` with green (clean) or yellow (dirty) branch and gray project ID
  def gitShellPrompt(state: State): String = {
    val extracted = Project.extract(state)
    val baseDir   = extracted.get(LocalRootProject / baseDirectory)
    val projectId = extracted.currentRef.project

    val gitPrefix =
      try {
        val lines = Process(Seq("git", "status", "--porcelain", "-b"), baseDir).lazyLines_!.toList
        lines.headOption.collect { case h if h.startsWith("## ") =>
          val rawBranch = h.drop(3).takeWhile(c => c != '.' && c != ' ')
          val branch    =
            if (rawBranch == "HEAD" || rawBranch.isEmpty)
              Process(Seq("git", "rev-parse", "--short", "HEAD"), baseDir).!!.trim
            else
              rawBranch
          val isDirty   = lines.tail.nonEmpty
          val colorCode = if (isDirty) 11 else 10 // 11 = yellow, 10 = green
          s"\u001b[38;5;${colorCode}m[$branch] \u001b[0m"
        }.getOrElse("")
      } catch {
        case _: Throwable => ""
      }

    s"$gitPrefix\u001b[38;5;248m$projectId: \u001b[0m"
  }

  private def sharedCrossDirectoriesSettings: Seq[Setting[?]] = Seq(
    sourceDirectory                        := baseDirectory.value / "src",
    Compile / unmanagedSourceDirectories   += projectMatrixBaseDirectory.value / "shared" / "src" / "main" / "scala",
    Compile / unmanagedSourceDirectories   += projectMatrixBaseDirectory.value / "shared" / "src" / "main" / "java",
    Test    / unmanagedSourceDirectories   += projectMatrixBaseDirectory.value / "shared" / "src" / "test" / "scala",
    Test    / unmanagedSourceDirectories   += projectMatrixBaseDirectory.value / "shared" / "src" / "test" / "java",
    Compile / unmanagedResourceDirectories += projectMatrixBaseDirectory.value / "shared" / "src" / "main" / "resources",
    Test    / unmanagedResourceDirectories += projectMatrixBaseDirectory.value / "shared" / "src" / "test" / "resources"
  )

  extension (matrix: ProjectMatrix) {

    def fullCrossJvm(
      scalaVersions: Seq[String],
      configure    : Project => Project = identity
    ): ProjectMatrix =
      matrix
        .defaultAxes(scalaVersions.headOption.map(VirtualAxis.scalaABIVersion).toSeq*)
        .jvmPlatform(
          scalaVersions = scalaVersions,
          axisValues    = Nil,
          configure     = p => configure(p.in(matrix.base / "jvm").settings(sharedCrossDirectoriesSettings*))
        )

    def fullCrossJs(
      scalaVersions: Seq[String],
      configure    : Project => Project = identity
    ): ProjectMatrix =
      matrix
        .defaultAxes(scalaVersions.headOption.map(VirtualAxis.scalaABIVersion).toSeq*)
        .jsPlatform(
          scalaVersions = scalaVersions,
          axisValues    = Nil,
          configure     = p => configure(p.in(matrix.base / "js").settings(sharedCrossDirectoriesSettings*))
        )

    def pureCrossJvm(
      scalaVersions: Seq[String],
      configure    : Project => Project = identity
    ): ProjectMatrix =
      matrix
        .defaultAxes(scalaVersions.headOption.map(VirtualAxis.scalaABIVersion).toSeq*)
        .jvmPlatform(
          scalaVersions = scalaVersions,
          axisValues    = Nil,
          configure     = configure
        )

    def pureCrossJs(
      scalaVersions: Seq[String],
      configure    : Project => Project = identity
    ): ProjectMatrix =
      matrix
        .defaultAxes(scalaVersions.headOption.map(VirtualAxis.scalaABIVersion).toSeq*)
        .jsPlatform(
          scalaVersions = scalaVersions,
          axisValues    = Nil,
          configure     = configure
        )
  }

  // Sorted by relative path so `unmanagedClasspath` is deterministic across checkouts/worktrees (and shares sbt 2's disk cache)
  def myFindUnmanagedJars(config: Configuration, base: File, filter: FileFilter, excl: FileFilter)(using conv: FileConverter): Classpath =
    Attributed.blankSeq(
      (base * (filter -- excl) +++ (base / config.name).descendantsExcept(filter, excl))
        .get()
        .sortBy(f => IO.relativize(base, f).getOrElse(f.getName))
        .map(f => conv.toVirtualFile(f.toPath))
    )

  val FileIsMinifiedVersionFilter = new SimpleFileFilter(f => {
    val path   = f.absolutePath
    val prefix = path.substring(0, path.length - ".js".length)

    def endsWithMin  = Seq("-min.js", ".min.js").exists(path.endsWith)
    def existsSource = new File(prefix + "_src.js").exists

    endsWithMin || existsSource
  })

  val FileHasNoMinifiedVersionFilter = new SimpleFileFilter(f => {
    val path   = f.absolutePath
    val prefix = path.substring(0, path.length - ".js".length)

    def hasNoMin           = Seq("-min.js", ".min.js").forall(suffix => ! new File(prefix + suffix).exists)
    def isNotSourceWithMin = ! (path.endsWith("_src.js") && new File(path.substring(0, path.length - "_src.js".length) + ".js").exists)

    hasNoMin && isNotSourceWithMin
  })

  def minifyWithTerser(rootDir: File, cacheDir: File, inputFile: File, outputFile: File, log: Logger): File = {
    val cachedMinify = FileFunction.cached(cacheDir, FilesInfo.lastModified, FilesInfo.exists) { _ =>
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

  def copyJarFile(sourceJarFile: File, destination: String, excludes: String => Boolean, matchRawJarName: Boolean): Option[File] = {

    val sourceJarNameOpt = Some(sourceJarFile.name).collect {
      case MatchRawJarNameRE(name) if matchRawJarName => name
      case MatchJarNameRE(name)                       => name
    }

    sourceJarNameOpt.flatMap { sourceJarName =>

      val targetJarFile = new File(destination + '/' + sourceJarName + ".jar")

      if (! sourceJarFile.name.contains("_sjs")        &&
          ! excludes(sourceJarName)                    &&
          (! targetJarFile.exists || sourceJarFile.lastModified > targetJarFile.lastModified)) {
        println(s"Copying JAR ${sourceJarFile.name} to ${targetJarFile.absolutePath}.")
        IO.copy(List(sourceJarFile -> targetJarFile), overwrite = false, preserveLastModified = false, preserveExecutable = true)
        Some(targetJarFile)
      } else {
        None
      }
    }
  }
}

object OrbeonAssetsPlugin {

  import OrbeonSupport.*

  object autoImport {
    lazy val assetsSourceDirectories   = settingKey[Seq[File]]("Directories containing web assets (LESS, JS, CSS, images)")
    lazy val lessExtraInputDirectories = settingKey[Seq[File]]("Extra directories whose .less files may be @imported")
    lazy val compileLess               = taskKey[Seq[File]]("Compile LESS stylesheets to CSS using the npm less package")
    lazy val lintCss                   = taskKey[Unit]("Lint compiled CSS with stylelint")
    lazy val skipLintCss               = settingKey[Boolean]("Skip CSS linting with stylelint")
    lazy val skipUglify                = settingKey[Boolean]("Skip JavaScript minification")
    lazy val terserAssets              = taskKey[Seq[File]]("Minify JavaScript assets with Terser")
  }

  import autoImport.*

  // Compile all `.less` files in a single Node.js invocation using `node_modules/less`
  private val LessBatchRunnerJs: String =
    """const fs = require('fs');
      |const path = require('path');
      |const less = require('less');
      |
      |const pairs = JSON.parse(fs.readFileSync(process.argv[2], 'utf8'));
      |(async () => {
      |  for (const [inFile, outFile] of pairs) {
      |    const src = fs.readFileSync(inFile, 'utf8');
      |    const out = await less.render(src, { filename: inFile, compress: false, rewriteUrls: 'off' });
      |    fs.mkdirSync(path.dirname(outFile), { recursive: true });
      |    fs.writeFileSync(outFile, out.css, 'utf8');
      |  }
      |})().catch(err => {
      |  console.error(err && err.message ? err.message : err);
      |  process.exit(1);
      |});
      |""".stripMargin

  def projectSettings: Seq[Setting[?]] = Seq(
    assetsSourceDirectories   := Seq(
      (Compile / sourceDirectory).value / "assets",
      (Compile / sourceDirectory).value / "public"
    ),
    lessExtraInputDirectories := Nil,

    terserAssets / includeFilter := "*.js" && FileHasNoMinifiedVersionFilter && -FileIsMinifiedVersionFilter,
    terserAssets / excludeFilter := HiddenFileFilter || "*.min.js" || "*-debug.js" || new SimpleFileFilter(f =>
      f.toPath.iterator().asScala.map(_.toString).toList.endsWith("acme" :: "map" :: "map.js" :: Nil) ||
      f.toPath.iterator().asScala.map(_.toString).toList.endsWith("ponyfill.es2018.js" :: Nil)        ||
      f.toPath.iterator().asScala.map(_.toString).toList.endsWith("text-expander-element-bundle.js" :: Nil)
    ),

    compileLess := Def.uncached {
      val log       = streams.value.log
      val rootDir   = (LocalRootProject / baseDirectory).value
      val srcDirs   = assetsSourceDirectories.value
      val extraDirs = lessExtraInputDirectories.value
      val lessOut   = (Compile / target).value / "less"
      val cacheDir  = streams.value.cacheDirectory / "less"

      val lessMappings: Seq[(File, String, File)] =
        for {
          srcDir   <- srcDirs if srcDir.isDirectory
          lessFile <- (srcDir ** "*.less").get() if lessFile.isFile
          relPath  <- IO.relativize(srcDir, lessFile)
          cssRel    = relPath.stripSuffix(".less") + ".css"
        } yield (lessFile, cssRel, lessOut / cssRel)

      val extraLessInputs: Set[File] =
        extraDirs.filter(_.isDirectory).flatMap(d => (d ** "*.less").get().filter(_.isFile)).toSet

      val allInputs: Set[File] = lessMappings.map(_._1).toSet ++ extraLessInputs

      if (lessMappings.isEmpty) {
        IO.delete(lessOut)
        Seq.empty[File]
      } else {
        val cachedCompile = FileFunction.cached(cacheDir, FilesInfo.lastModified, FilesInfo.exists) { _ =>
          IO.delete(lessOut)
          IO.createDirectory(lessOut)

          val manifestFile = cacheDir / "less-pairs.json"
          val scriptFile   = cacheDir / "run-less.cjs"
          IO.createDirectory(cacheDir)

          def escapeJson(s: String): String =
            s.replace("\\", "\\\\").replace("\"", "\\\"")

          val jsonPairs = lessMappings
            .map { case (inF, _, outF) => s"""["${escapeJson(inF.getAbsolutePath)}","${escapeJson(outF.getAbsolutePath)}"]""" }
            .mkString("[", ",", "]")

          IO.write(manifestFile, jsonPairs)
          IO.write(scriptFile, LessBatchRunnerJs)

          log.info(s"Compiling ${lessMappings.size} LESS file(s)...")
          val exitCode = Process(Seq("node", scriptFile.getAbsolutePath, manifestFile.getAbsolutePath), rootDir).!
          if (exitCode != 0)
            throw new MessageOnlyException(s"LESS compilation failed with exit code $exitCode")

          lessMappings.map(_._3).toSet
        }

        cachedCompile(allInputs).toSeq.sorted
      }
    },

    lintCss := Def.uncached {
      val cssFiles = compileLess.value
      if (! skipLintCss.value && cssFiles.nonEmpty) {
        val log     = streams.value.log
        val rootDir = (LocalRootProject / baseDirectory).value
        val lessOut = (Compile / target).value / "less"

        val stylelint = (rootDir / "node_modules" / ".bin" / "stylelint").getAbsolutePath
        val exitCode  = Process(
          Seq(stylelint, s"${lessOut.getAbsolutePath}/**/*.css"),
          rootDir
        ).!
        if (exitCode != 0)
          throw new MessageOnlyException("stylelint found CSS errors in compiled LESS output")
        log.info("CSS lint passed")
      }
    },

    terserAssets := Def.uncached {
      if (skipUglify.value) {
        Seq.empty[File]
      } else {
        val include   = (terserAssets / includeFilter).value
        val exclude   = (terserAssets / excludeFilter).value
        val rootDir   = (LocalRootProject / baseDirectory).value
        val srcDirs   = assetsSourceDirectories.value
        val terserOut = (Compile / target).value / "terser"
        val cacheDir  = streams.value.cacheDirectory / "assets-terser"
        val log       = streams.value.log

        for {
          srcDir  <- srcDirs if srcDir.isDirectory
          jsFile  <- (srcDir ** "*.js").get()
          if jsFile.isFile && include.accept(jsFile) && ! exclude.accept(jsFile)
          relPath <- IO.relativize(srcDir, jsFile)
          minRel   = relPath.stripSuffix(".js") + ".min.js"
        } yield minifyWithTerser(rootDir, cacheDir / relPath, jsFile, terserOut / minRel, log)
      }
    },

    Compile / resourceGenerators += Def.task(Def.uncached {
      lintCss.value
      val _             = compileLess.value
      val _             = terserAssets.value
      val srcDirs       = assetsSourceDirectories.value
      val lessOut       = (Compile / target).value / "less"
      val terserOut     = (Compile / target).value / "terser"
      val managedOutDir = (Compile / resourceManaged).value

      // 1. Non-LESS static assets from `assetsSourceDirectories`
      val staticPairs: Seq[(File, String)] =
        for {
          srcDir  <- srcDirs if srcDir.isDirectory
          file    <- (srcDir ** "*").get()
          if file.isFile && ! HiddenFileFilter.accept(file)
          relPath <- IO.relativize(srcDir, file)
          ext      = IO.split(file.getName)._2
          if ext != "" && ext != "less"
        } yield file -> relPath

      // 2. Compiled CSS files
      val cssPairs: Seq[(File, String)] =
        if (! lessOut.isDirectory) Nil
        else
          for {
            file    <- (lessOut ** "*.css").get() if file.isFile
            relPath <- IO.relativize(lessOut, file)
          } yield file -> relPath

      // 3. Minified JS files (when !skipUglify)
      val minJsPairs: Seq[(File, String)] =
        if (skipUglify.value || ! terserOut.isDirectory) Nil
        else
          for {
            file    <- (terserOut ** "*.min.js").get() if file.isFile
            relPath <- IO.relativize(terserOut, file)
          } yield file -> relPath

      val allMappings: Map[String, File] =
        (staticPairs ++ cssPairs ++ minJsPairs).map { case (src, rel) => rel -> src }.toMap

      val targetFiles: Seq[(File, File)] =
        allMappings.toSeq.sortBy(_._1).map { case (rel, src) => src -> (managedOutDir / rel) }

      // Remove any previously generated asset files that are no longer in `allMappings`
      val expectedTargets = targetFiles.map(_._2).toSet
      if (managedOutDir.isDirectory) {
        for {
          existing <- (managedOutDir ** "*").get()
          if existing.isFile && ! expectedTargets.contains(existing)
        } locally {
          IO.delete(existing)
        }
      }

      // Copy changed/missing files preserving timestamps
      for {
        (src, dst) <- targetFiles
        if ! dst.exists() || src.lastModified() != dst.lastModified() || src.length() != dst.length()
      } locally {
        IO.copyFile(src, dst, preserveLastModified = true)
      }

      targetFiles.map(_._2)
    }).taskValue
  )
}

// Custom version of `xsbt-web-plugin`'s `WebappPlugin` by Earl Douglas under BSD-3-Clause-license
object OrbeonWebappPlugin {

  import OrbeonSupport.*

  object autoImport {
    lazy val webappPrepare       = taskKey[Seq[(HashedVirtualFileRef, String)]]("prepare webapp contents for packaging")
    lazy val webappPostProcess   = taskKey[File => Unit]("additional task after preparing the webapp")
    lazy val webappWebInfClasses = settingKey[Boolean]("use WEB-INF/classes instead of WEB-INF/lib")
  }

  import autoImport.*

  def projectSettings: Seq[Setting[?]] =
    Seq(
      webappPrepare / sourceDirectory := (Compile / sourceDirectory).value / "webapp",
      // Option A: keep `<subproject>/target/webapp` stable for Tomcat `server.xml`, `tools/orbeon-tomcat`, and `build.xml`
      webappPrepare / target          := baseDirectory.value / "target" / "webapp",
      webappPrepare                   := Def.uncached(webappPrepareTask.value),
      webappPostProcess               := Def.uncached { _ => () },
      webappWebInfClasses             := false,
      watchTriggers                   += Glob((webappPrepare / sourceDirectory).value, RecursiveGlob),
      clean := Def.uncached {
        clean.value
        IO.delete((webappPrepare / target).value)
      }
    ) ++
      Defaults.packageTaskSettings(Keys.`package`, webappPrepare) ++
      Seq(
        // Use `.war` extension so `Keys.`package`` doesn't collide with `Compile / packageBin`'s `.jar`,
        // and override `Defaults.packageTask` with an uncached task so large WAR archives
        // (~220 MB for `orbeon-war`) aren't written to sbt 2's machine-wide `v2/cas` disk cache.
        Keys.`package` / artifact ~= (_.withType("war").withExtension("war")),
        Keys.`package`            := Def.uncached(uncachedPackageTask.value)
      )

  private def uncachedPackageTask: Def.Initialize[Task[HashedVirtualFileRef]] = Def.task {
    val conf   = (Keys.`package` / packageConfiguration).value
    val conv   = fileConverter.value
    val log    = streams.value.log
    val jar    = conv.toPath(conf.jar).toFile
    val inputs = conf.sources.iterator.map((vf, _) => conv.toPath(vf).toFile).toSet

    Compat.cached(
      streams.value.cacheStoreFactory / "xsbt-orbeon-web-plugin" / "package" / jar.getName,
      lastModified,
      lastModified
    ) { (_, _) =>
      Pkg(conf, conv, log, Pkg.timeFromConfiguration(conf))
      Set(jar)
    }(inputs)

    conv.toVirtualFile(jar.toPath)
  }

  private def webappPrepareTask: Def.Initialize[Task[Seq[(HashedVirtualFileRef, String)]]] = Def.task {
    given conv: FileConverter = fileConverter.value

    def cacheify(name: String, dest: File => Option[File], in: Set[File], inStyle: sbt.util.FileInfo.Style = lastModified): Set[File] =
      Compat.cached(streams.value.cacheStoreFactory / "xsbt-orbeon-web-plugin" / name, inStyle, exists)({
        (inChanges, outChanges) =>
          // toss out removed files
          for {
            removed  <- inChanges.removed
            toRemove <- dest(removed)
          } locally {
            IO.delete(toRemove)
          }

          // apply and report changes
          for {
            in  <- inChanges.added ++ inChanges.modified -- inChanges.removed
            out <- dest(in)
            _    = IO.copyFile(in, out)
          } yield
            out
      }).apply(in)

    val webappSrcDir = (webappPrepare / sourceDirectory).value
    val webappTarget = (webappPrepare / target).value

    val classpath    = (Runtime / fullClasspath).value
    val webInfDir    = webappTarget / "WEB-INF"
    val webappLibDir = webInfDir / "lib"

    cacheify(
      "webapp",
      { in =>
        for {
          f <- Some(in)
          if ! f.isDirectory
          r <- IO.relativizeFile(webappSrcDir, f)
        } yield
          IO.resolve(webappTarget, r)
      },
      (webappSrcDir ** "*").get().toSet
    )

    val thisArtifact = (Compile / packageBin / artifact).value

    // We assume `exportJars := true` in projects. `fullClasspath` then contains JAR files. From there, we collect those
    // whose `artifact` metadata contains the `Compile` configuration (our own subproject JARs) vs external/unmanaged JARs.
    val onlyJars: List[(Attributed[HashedVirtualFileRef], File)] =
      for {
        item <- classpath.toList
        file  = conv.toPath(item.data).toFile
        if ! file.isDirectory
      } yield
        item -> file

    val candidates: List[(File, Option[Artifact])] =
      for {
        (item, file) <- onlyJars
        artifactOpt   = item
          .get(Keys.artifactStr)
          .flatMap(jsonStr => Converter.fromJson[Artifact](Parser.parseUnsafe(jsonStr)).toOption)
          .filter(_.configurations.exists(_.name == Compile.name))
      } yield
        file -> artifactOpt

    val (compiled, notCompiled) =
      candidates.partition(_._2.isDefined)

    val compiledDestByFile: Map[File, File] =
      (for {
        (file, artifactOpt) <- compiled
        artifact            <- artifactOpt
        if artifact.name != thisArtifact.name
      } yield
        file -> (webappLibDir / (artifact.name + ".jar"))
      ).toMap

    cacheify(
      "compiled-deps",
      compiledDestByFile.get,
      compiledDestByFile.keySet,
      inStyle = hash
    )

    val providedClasspath =
      myFindUnmanagedJars(
        Provided,
        (LocalRootProject / baseDirectory).value / "lib",
        (unmanagedJars / includeFilter).value,
        (unmanagedJars / excludeFilter).value
      )
    val providedJars    = providedClasspath.files.map(_.toFile).toSet
    val notCompiledJars = notCompiled.map(_._1).toSet
    val toInclude       = notCompiledJars -- providedJars

    cacheify(
      "lib-deps",
      { in => Some(webappTarget / "WEB-INF" / "lib" / in.getName) },
      toInclude
    )

    webappPostProcess.value(webappTarget)

    ((webappTarget ** "*") pair (Path.relativeTo(webappTarget) | Path.flat)).map {
      case (file, path) => conv.toVirtualFile(file.toPath) -> path
    }
  }
}
