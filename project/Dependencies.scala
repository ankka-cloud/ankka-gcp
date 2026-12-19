import sbt.*

object Dependencies {

  object V {
    val scala = "3.9.0"

    /**
     * The ankka whose cloud provider contract this provider implements: the `CloudResource`
     * resource, the six request kinds and the `cloud-provider` component of that release.
     */
    val ankka = "0.21.0"

    /** The version ankka `v<V.ankka>` pins, so the two are bumped together. */
    val fabric8 = "7.9.0"

    val googleAuth     = "1.61.0"
    val logback        = "1.6.8"
    val munit          = "1.3.6"
    val testcontainers = "2.0.5"
  }

  val fabric8    = "io.fabric8"      % "kubernetes-client"               % V.fabric8
  val googleAuth = "com.google.auth" % "google-auth-library-oauth2-http" % V.googleAuth
  val logback    = "ch.qos.logback"  % "logback-classic"                 % V.logback

  val munit = "org.scalameta" %% "munit" % V.munit

  /** `GherkinSuite`, which runs the features; nothing of ankka is in the provider itself. */
  val ankkaTestkit = "cloud.ankka" %% "ankka-testkit" % V.ankka

  val testcontainersK3s = "org.testcontainers" % "testcontainers-k3s" % V.testcontainers
}
