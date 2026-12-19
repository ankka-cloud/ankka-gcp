// ankka-gcp: the cloud provider for Google Cloud. One process, one image, that watches the
// `CloudResource`s an ankka installation's operator writes and fulfils them in a Google Cloud
// project. Released on its own cadence against a published ankka version (`V.ankka`).

import Dependencies.*

ThisBuild / scalaVersion  := V.scala
ThisBuild / organization  := "cloud.ankka"
ThisBuild / versionScheme := Some("early-semver")

ThisBuild / homepage := Some(url("https://github.com/ankka-cloud/ankka-gcp"))
ThisBuild / licenses := List("Apache-2.0" -> url("https://www.apache.org/licenses/LICENSE-2.0"))

// ankka's own releases: the testkit the features run on. Nothing else comes from here.
ThisBuild / resolvers += "ankka" at "https://maven.ankka.cloud"

// Tests are serialised: suites that start containers contend when they overlap.
Global / concurrentRestrictions += Tags.limit(Tags.Test, 1)

lazy val commonSettings = Seq(
  scalacOptions ++= Seq("-deprecation", "-feature", "-Wunused:all", "-Werror"),
  javacOptions ++= Seq("--release", "21"),
  Test / fork              := true,
  Test / parallelExecution := false,
  libraryDependencies ++= Seq(munit % Test)
)

/**
 * The platforms an image is built for, from `ANKKA_IMAGE_PLATFORMS` (`linux/amd64,linux/arm64` in a
 * release). Unset, the machine's own: a build for several cannot be loaded into a local Docker.
 */
lazy val imagePlatforms: Seq[String] =
  sys.env.get("ANKKA_IMAGE_PLATFORMS").toSeq.flatMap(_.split(',')).map(_.trim).filter(_.nonEmpty)

lazy val dockerSettings = Seq(
  dockerBaseImage       := "eclipse-temurin:21-jre",
  dockerRepository      := sys.env.get("DOCKER_REPOSITORY"),
  dockerBuildxPlatforms := imagePlatforms,
  // The version and nothing else: no `latest`, so an install always says which provider it runs.
  dockerUpdateLatest := false,
  dockerExposedPorts := Seq(8080),
  dockerLabels ++= Map(
    "org.opencontainers.image.source"   -> "https://github.com/ankka-cloud/ankka-gcp",
    "org.opencontainers.image.licenses" -> "Apache-2.0",
    "org.opencontainers.image.title"    -> "ankka-gcp",
    "org.opencontainers.image.description" -> "The cloud provider for Google Cloud of an ankka installation"
  ),
  // A Docker tag may not contain '+', and a dynver snapshot version does. A release has none.
  Docker / version     := version.value.replace('+', '-'),
  Docker / packageName := "ankka-gcp"
)

/** The provider: the watch on `CloudResource`s and what fulfils each request kind. */
lazy val provider = project
  .in(file("provider"))
  .enablePlugins(JavaAppPackaging, DockerPlugin, BuildInfoPlugin)
  .settings(commonSettings)
  .settings(dockerSettings)
  .settings(
    name                := "ankka-gcp",
    publish / skip      := true,
    Compile / mainClass := Some("ankka.gcp.Main"),
    libraryDependencies ++= Seq(
      fabric8,
      googleAuth,
      logback,
      ankkaTestkit      % Test,
      testcontainersK3s % Test
    ),
    buildInfoKeys    := Seq[BuildInfoKey](version, "ankka" -> V.ankka),
    buildInfoPackage := "ankka.gcp",
    // ankka's own files, as it ships them: the suites install these and nothing retyped.
    Test / unmanagedResourceDirectories += (ThisBuild / baseDirectory).value / "contract",
    Test / javaOptions ++= sys.props.toSeq.collect {
      case (key, value) if key.startsWith("ankka.") => s"-D$key=$value"
    },
    // Named, not discovered: ankka-testkit carries a logback-test.xml of its own.
    Test / javaOptions += "-Dlogback.configurationFile=logback-gcp-test.xml",
    Test / javaOptions += s"-Dankka.gcp.image=ankka-gcp:${version.value.replace('+', '-')}"
  )

lazy val root = project
  .in(file("."))
  .aggregate(provider)
  .settings(name := "ankka-gcp-root", publish / skip := true)
