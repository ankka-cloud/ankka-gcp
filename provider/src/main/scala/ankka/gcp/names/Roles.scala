package ankka.gcp.names

/** Every role the provider grants, and the two it makes. */
object Roles:
  val WorkloadIdentityUser: String = "roles/iam.workloadIdentityUser"
  val ObjectUser: String           = "roles/storage.objectUser"
  val ObjectViewer: String         = "roles/storage.objectViewer"
  val SecretAccessor: String       = "roles/secretmanager.secretAccessor"
  val EncrypterDecrypter: String   = "roles/cloudkms.cryptoKeyEncrypterDecrypter"

  /** A policy's name for anyone at all, signed in or not. */
  val Anyone: String = "allUsers"

  /** A role this provider keeps in the installation's project, since Google has none that fits. */
  final case class Custom(id: String, title: String, permissions: Vector[String]):
    def name(account: String): String = s"projects/$account/roles/$id"

  /** A create cannot be limited by the name of what it makes, so it is a role of its own. */
  val SecretCreator: Custom = Custom(
    "ankkaSecretCreator",
    "ankka: make a secret",
    Vector("secretmanager.secrets.create")
  )

  val SecretOwner: Custom = Custom(
    "ankkaSecretOwner",
    "ankka: keep the secrets under a prefix",
    Vector(
      "secretmanager.secrets.delete",
      "secretmanager.secrets.get",
      "secretmanager.versions.access",
      "secretmanager.versions.add",
      "secretmanager.versions.destroy",
      "secretmanager.versions.get",
      "secretmanager.versions.list"
    )
  )

  /** The titles of the two conditions, by which the provider knows its own bindings. */
  val OwnTitle: String  = "ankka-own"
  val ReadTitle: String = "ankka-read"

  /** True of every secret whose id starts with one of the prefixes, and of its versions. */
  def underPrefixes(projectNumber: Long, prefixes: Vector[String]): String =
    prefixes
      .map(p => s"""resource.name.startsWith("projects/$projectNumber/secrets/$p")""")
      .mkString(" || ")
