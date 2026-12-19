package ankka.gcp.google

/**
 * Every call the provider makes of Google Cloud, with the permissions each needs. The README's
 * roles are held to this list, and no call is made that is not on it.
 */
enum Call(val method: String, val permissions: String*):
  case GetProject       extends Call("GET", "resourcemanager.projects.get")
  case GetProjectPolicy extends Call("POST", "resourcemanager.projects.getIamPolicy")
  case SetProjectPolicy extends Call("POST", "resourcemanager.projects.setIamPolicy")

  case GetServiceAccount       extends Call("GET", "iam.serviceAccounts.get")
  case CreateServiceAccount    extends Call("POST", "iam.serviceAccounts.create")
  case GetServiceAccountPolicy extends Call("POST", "iam.serviceAccounts.getIamPolicy")
  case SetServiceAccountPolicy extends Call("POST", "iam.serviceAccounts.setIamPolicy")
  case GetRole                 extends Call("GET", "iam.roles.get")
  case CreateRole              extends Call("POST", "iam.roles.create")

  case GetBucket       extends Call("GET", "storage.buckets.get")
  case CreateBucket    extends Call("POST", "storage.buckets.create")
  case ChangeBucket    extends Call("PATCH", "storage.buckets.get", "storage.buckets.update")
  case GetBucketPolicy extends Call("GET", "storage.buckets.getIamPolicy")
  case SetBucketPolicy
      extends Call("PUT", "storage.buckets.getIamPolicy", "storage.buckets.setIamPolicy")
  case GetStorageAgent extends Call("GET", "resourcemanager.projects.get")

  case ListStorageKeys      extends Call("GET", "storage.hmacKeys.list")
  case CreateStorageKey     extends Call("POST", "storage.hmacKeys.create")
  case DeactivateStorageKey extends Call("PUT", "storage.hmacKeys.update")

  case ReadSecret extends Call("GET", "secretmanager.versions.access")

  case GetKeyPolicy extends Call("GET", "cloudkms.cryptoKeys.getIamPolicy")
  case SetKeyPolicy extends Call("POST", "cloudkms.cryptoKeys.setIamPolicy")
