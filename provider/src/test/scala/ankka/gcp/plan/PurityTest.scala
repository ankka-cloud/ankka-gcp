package ankka.gcp.plan

import ankka.gcp.Sources

/** A decision is made from what it is given: nothing that decides can reach anything. */
class PurityTest extends munit.FunSuite:
  test("what decides and what names imports nothing that reaches out") {
    val sources =
      Sources.under(s"${Sources.main}/plan") ++ Sources.under(s"${Sources.main}/names") ++
        Sources.under(s"${Sources.main}/contract")
    assert(sources.size > 12)
    for (file, source) <- sources do
      for out <- Vector(
          "ankka.gcp.google",
          "ankka.gcp.cluster",
          "ankka.gcp.exec",
          "java.net",
          "Instant.now"
        )
      do assert(!Sources.code(source).contains(out), s"$file uses $out")
  }
