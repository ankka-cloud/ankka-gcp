package ankka.gcp.names

import ankka.gcp.contract.Subject

class IdentityNamesSuite extends munit.FunSuite:

  // What Google Cloud admits as a service account's id.
  private val Admitted = "[a-z]([-a-z0-9]{4,28}[a-z0-9])".r

  private val subjects = Vector(
    Subject("shop", "reports"),
    Subject("shop", "a-b"),
    Subject("shop-a", "b"),
    Subject("shop", "reports-for-the-quarterly-board-pack-a"),
    Subject("shop", "reports-for-the-quarterly-board-pack-b"),
    Subject("a-very-long-project-name-indeed", "and-a-long-service-name-too"),
    Subject("shop"),
    Subject("a-very-long-project-name-indeed-longer-than-thirty"),
    Subject("platform", "keyring"),
    Subject("sh-op-ping", "x-y-z-1-2-3-4-5-6-7")
  )

  test("an id Google Cloud admits, whose every part ends in more than a hyphen") {
    for subject <- subjects do
      val id = IdentityNames.id(subject)
      assert(Admitted.matches(id), id)
      assert(!id.contains("--"), id)
      assert(
        id.endsWith(
          Digest.of(List(subject.project, subject.service).filter(_.nonEmpty).mkString("."))
        )
      )
  }

  test("every subject its own, and the same one every time") {
    assertEquals(subjects.map(IdentityNames.id).distinct.size, subjects.size)
    assertEquals(subjects.map(IdentityNames.id), subjects.map(IdentityNames.id))
    assertEquals(
      IdentityNames.id(Subject("shop", "reports")),
      s"ak-shop-reports-${Digest.of("shop.reports")}"
    )
    assertEquals(IdentityNames.id(Subject("shop")), s"ak-shop-${Digest.of("shop")}")
  }

  test("the email, the description and the members of a policy") {
    assertEquals(IdentityNames.email("ak-x", "acme-test"), "ak-x@acme-test.iam.gserviceaccount.com")
    assertEquals(
      IdentityNames.description("ankka-shop", Subject("shop", "reports")),
      "ankka-gcp ankka-shop shop/reports"
    )
    assertEquals(
      IdentityNames.workload("acme-test", "ankka-shop", "reports"),
      "serviceAccount:acme-test.svc.id.goog[ankka-shop/reports]"
    )
  }
