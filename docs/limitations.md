# Limitations

What this provider does not do, and what it does in a way you might not expect.

## One provider, one project

- One provider runs per installation, and one installation per Google Cloud project. A second
  provider on the same requests would make a second credential for each. The Deployment has one
  replica and stops the old one before it starts the new.
- The whole installation is in one Google Cloud project and one default location. A bucket is never
  moved: changing a request's location, or the installation's project, is answered `Failed`.

## Nothing is deleted

- Not a bucket, a service account, a grant on a deleted service's bucket, a storage credential or a
  Secret. The README says how an administrator finds what is left.
- An entry dropped from a `secret-sync` request altogether stays in the Secret: the provider cannot
  read the Secret to know it is there. An entry that is still named but has no value is taken out.

## Storage credentials

- An identity may have ten, deactivated ones counted. The tenth replacement is `Failed` until an
  administrator deletes inactive ones.
- A new one can take up to a minute to work everywhere, and a deactivated one some minutes to stop.
  Seconds are usual.
- The one before is ended a minute after the rotation grace, not at it.
- If the provider stops after making one and before writing it, and the service is then deleted and
  applied again so that its Secret is found already there, the spare one works until the next
  replacement's grace has passed. It is in no Secret, and counts toward the ten.
- An ended credential that Google Cloud will not let the provider deactivate, because a role was taken
  away, shows only in the provider's log: the request stays `Ready`, since the one in use is.
- A Secret made immutable cannot be given another. The request says so, and spends none.
- One `bucket-credential` request per identity. A second is `Failed`, naming the first.

## Identities

- A Kubernetes ServiceAccount can act as its new identity about a minute after the request says
  `Ready`: Google Cloud takes that long to act on the binding. A service that starts sooner and calls
  Google Cloud as its identity must try again. Its storage credential does not wait for this.

## Buckets

- **Anyone can list a public bucket.** ankka's contract grants `allUsers` the role
  `roles/storage.objectViewer`, which holds `storage.objects.list`: the name of every object in a
  public bucket can be read, as well as its contents. Keep nothing in one whose name is private.
- No content delivery network. A public bucket's address is Cloud Storage's own.
- Soft delete is 0 days or at least 3. Google Cloud refuses 1 and 2, and the request says so.

## Secrets

- A value changed in Secret Manager behind the platform is not seen until the platform raises the
  request's entry generation.
- Nothing is copied from the cluster's Secrets into Secret Manager. The provider cannot read them.
- Whether Secret Manager's access log is on is not reported: ankka's contract has nowhere to say it.
- An identity may own, or read, secrets under at most thirteen prefixes each: Google Cloud admits
  twelve logical operators in a condition.
- About five hundred services in one project may have access to secrets. Each has three entries in
  the project's IAM policy, and Google Cloud admits 1,500.

## Not offered

- A managed database. ankka 0.21.0 has no request for one.
