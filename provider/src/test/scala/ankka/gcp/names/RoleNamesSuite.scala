package ankka.gcp.names

class RoleNamesSuite extends munit.FunSuite:

  test("a condition over one prefix and over several") {
    assertEquals(
      Roles.underPrefixes(42, Vector("p_shop_")),
      """resource.name.startsWith("projects/42/secrets/p_shop_")"""
    )
    assertEquals(
      Roles.underPrefixes(42, Vector("p_shop_", "s_x_")),
      """resource.name.startsWith("projects/42/secrets/p_shop_") || resource.name.startsWith("projects/42/secrets/s_x_")"""
    )
  }

  test("a custom role is named in the installation's project") {
    assertEquals(
      Roles.SecretOwner.name("acme-test"),
      "projects/acme-test/roles/ankkaSecretOwner"
    )
    assertEquals(Roles.SecretCreator.permissions, Vector("secretmanager.secrets.create"))
    assert(!Roles.SecretOwner.permissions.exists(_.endsWith("setIamPolicy")))
  }

  test("a bucket's location as Cloud Storage spells it") {
    assertEquals(Locations.ofBucket("europe-west2"), "EUROPE-WEST2")
  }
