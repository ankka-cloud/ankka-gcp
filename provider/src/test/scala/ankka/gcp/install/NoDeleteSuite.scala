package ankka.gcp.install

import ankka.gcp.Sources
import ankka.gcp.google.Call

/** What the provider must never do, it has no words for. */
class NoDeleteSuite extends munit.FunSuite:

  private val sources =
    Sources.under(Sources.main).map((file, source) => file -> Sources.code(source))

  private def nowhere(what: String, pattern: String): Unit =
    for (file, code) <- sources do
      pattern.r.findFirstIn(code).foreach(found => fail(s"$file $what: $found"))

  test("no call deletes, in Google Cloud or in the cluster") {
    assert(sources.size > 20)
    assert(!Call.values.exists(_.method == "DELETE"))
    assert(!Call.values.flatMap(_.permissions).exists(_.toLowerCase.contains("delete")))
    nowhere("deletes", """"DELETE"|\.delete\(|\.DELETE\(|:destroy|:undelete|"DELETED"""")
  }

  test("no Secret is read, listed or watched") {
    nowhere(
      "reads a Secret",
      """(?s)\.secrets\(\)[^=;]{0,120}?\.(get|list|watch|inform|edit|require|fromServer|createOr\w+|serverSideApply)\("""
    )
  }

  test("no key file is read or named but to be refused") {
    nowhere("reads a key file", "fromStream|ServiceAccountCredentials|private_key")
    val named = sources.filter(_._2.contains("GOOGLE_APPLICATION_CREDENTIALS")).map(_._1)
    assertEquals(named, Vector(s"${Sources.main}/Settings.scala"))
  }
