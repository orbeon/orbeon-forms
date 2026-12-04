addSbtPlugin("org.portable-scala" % "sbt-scalajs-crossproject" % "1.4.0")
addSbtPlugin("org.scala-js"       % "sbt-scalajs"              % "1.23.0")
addSbtPlugin("com.eed3si9n"       % "sbt-buildinfo"            % "0.14.0")
addSbtPlugin("com.eed3si9n"       % "sbt-assembly"             % "2.5.0")

// `scalajs-env-jsdom-nodejs` is not yet published for Scala 3 (scala-js/scala-js-env-jsdom-nodejs#63);
// use the 2.13 artifact against sbt-scalajs's Scala 3 `scalajs-js-envs` / `scalajs-env-nodejs`.
libraryDependencies += ("org.scala-js" %% "scalajs-env-jsdom-nodejs" % "1.1.1") // 1.1.0 "drops support for jsdom 9.x"
  .cross(CrossVersion.for3Use2_13)
  .exclude("org.scala-js", "scalajs-js-envs_2.13")
  .exclude("org.scala-js", "scalajs-env-nodejs_2.13")
libraryDependencies += "io.github.java-diff-utils" % "java-diff-utils" % "4.18"

resolvers += Resolver.sonatypeCentralSnapshots
