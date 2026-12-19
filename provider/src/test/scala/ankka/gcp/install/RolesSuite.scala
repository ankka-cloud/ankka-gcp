package ankka.gcp.install

import ankka.gcp.Sources
import ankka.gcp.google.Call

/** The README's roles against the calls the provider makes: enough, and none for nothing. */
class RolesSuite extends munit.FunSuite:

  private val used = Call.values.flatMap(_.permissions).toSet

  test("every permission a call needs is in a role the README lists") {
    assertEquals(used -- Readme.granted, Set.empty[String])
  }

  test("every role the README lists is needed by some call") {
    assertEquals(Readme.roles.size, 7)
    for role <- Readme.roles do
      assert(Readme.contents.getOrElse(role, Set.empty).exists(used), s"nothing needs $role")
    assertEquals(Readme.contents.keySet, Readme.roles.toSet)
  }

  test("each role has a command that grants it") {
    for role <- Readme.roles do
      assert(
        Readme.text.linesIterator.exists(l =>
          l.contains("add-iam-policy-binding") && l.contains(s"--role $role")
        ),
        role
      )
  }

  test("every call made is one of those declared, and every one declared is made") {
    val rest = Sources.code(
      Sources
        .under(s"${Sources.main}/google")
        .collectFirst {
          case (file, source) if file.endsWith("RestGoogleCloud.scala") => source
        }
        .get
    )
    for call <- Call.values do assert(rest.contains(s"Call.$call"), s"$call is never made")
    // One place sends, and it is given a call.
    assertEquals("""(?<!http\.)\bsend\(""".r.findAllIn(rest).size, 1)
  }
