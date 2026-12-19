import sbt.*

object Dependencies {

  object V {
    val scala = "3.9.0"

    /**
     * The ankka whose cloud provider contract this provider implements: the `CloudResource`
     * resource, the six request kinds and the `cloud-provider` component of that release.
     */
    val ankka = "0.21.0"

    val munit = "1.3.6"
  }

  val munit = "org.scalameta" %% "munit" % V.munit
}
