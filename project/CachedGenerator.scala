import org.orbeon.sbt.OrbeonWebappPlugin
import sbt.*
import sbt.Keys.*
import xsbti.FileConverter


case class GeneratorContext(
  rootDirectory            : File,
  baseDirectory            : File,
  sourceDirectory          : File,
  cacheDirectory           : File,
  managedResourcesDirectory: File,
  webappTargetDirectory    : File,
  runner                   : ScalaRun,
  dependencyClasspath      : Classpath,
  fileConverter            : FileConverter,
  log                      : Logger
) {

  def run(mainClass: String, options: Seq[String]): Unit = {
    given FileConverter = fileConverter
    runner.run(mainClass, dependencyClasspath.files, options, log).get
  }
}

trait CachedGenerator {

  def cachePath: String

  def generateOnlyWhenPackaging: Boolean = true

  def skipGeneration(state: State): Boolean = false

  def runnerProject: ProjectReference = LocalProject("root")

  def inputFiles(generatorContext: GeneratorContext): Set[File]

  def generate(inputFiles: Set[File])(using generatorContext: GeneratorContext): Set[File]

  // Return all files in the given directory (recursive)
  def allFilesIn(directory: File): Seq[File] =
    (directory ** "*").filter(_.isFile).get()

  def task: Def.Initialize[Task[Seq[File]]] = Def.taskDyn {
    // There must be a cleaner, more idiomatic way to do this
    val isPackageCommand = state.value.currentCommand.exists(_.commandLine.startsWith("package"))
    if ((generateOnlyWhenPackaging && ! isPackageCommand) || (! isPackageCommand && skipGeneration(state.value))) {
      Def.task(Def.uncached(Seq.empty[File]))
    } else {
      val generatorContext =
        GeneratorContext(
          rootDirectory             = Path.absolute((LocalRootProject / baseDirectory).value),
          baseDirectory             = (Compile / baseDirectory).value,
          sourceDirectory           = (Compile / sourceDirectory).value,
          cacheDirectory            = streams.value.cacheDirectory,
          managedResourcesDirectory = (Compile / resourceManaged).value,
          webappTargetDirectory     = (OrbeonWebappPlugin.autoImport.webappPrepare / target).value,
          runner                    = (runnerProject / Runtime / runner).value,
          dependencyClasspath       = (runnerProject / Runtime / dependencyClasspath).value,
          fileConverter             = fileConverter.value,
          log                       = streams.value.log
        )

      Def.task {
        Def.uncached {
          val cachedFunction = FileFunction.cached(generatorContext.cacheDirectory / cachePath)(in => generate(in)(using generatorContext))

          // Generate the files only if they're missing or if any of the input files has changed
          cachedFunction(inputFiles(generatorContext)).toSeq
        }
      }
    }
  }
}
