// ankka-gcp: the cloud provider for Google Cloud. One process, one image, that watches the
// `CloudResource`s an ankka installation's operator writes and fulfils them in a Google Cloud
// project. Released on its own cadence against a published ankka version (`V.ankka`).

import Dependencies.*

ThisBuild / scalaVersion  := V.scala
ThisBuild / organization  := "cloud.ankka"
ThisBuild / versionScheme := Some("early-semver")

ThisBuild / homepage := Some(url("https://github.com/ankka-cloud/ankka-gcp"))
ThisBuild / licenses := List("Apache-2.0" -> url("https://www.apache.org/licenses/LICENSE-2.0"))

// Tests are serialised: suites that start containers contend when they overlap.
Global / concurrentRestrictions += Tags.limit(Tags.Test, 1)

lazy val commonSettings = Seq(
  scalacOptions ++= Seq("-deprecation", "-feature", "-Wunused:all", "-Werror"),
  javacOptions ++= Seq("--release", "21"),
  Test / fork              := true,
  Test / parallelExecution := false,
  libraryDependencies ++= Seq(munit % Test)
)

/** The provider: the watch on `CloudResource`s and what fulfils each request kind. */
lazy val provider = project
  .in(file("provider"))
  .settings(commonSettings)
  .settings(name := "ankka-gcp", publish / skip := true)

lazy val root = project
  .in(file("."))
  .aggregate(provider)
  .settings(name := "ankka-gcp-root", publish / skip := true)
