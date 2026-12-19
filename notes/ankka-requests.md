# What this provider asks of ankka

The contract is ankka's and is never widened here. Each entry says what is asked, why, and what
this repository does until it is answered. ankka 0.21.0 is the release read.

## Asked

### Publish `ankka-crd`
The `CloudResource` types are in ankka's `crd` module, which is not published. A provider in Scala
could use them instead of declaring its own. **Meanwhile**: `ankka.gcp.contract` declares the
types, and `ContractShapeSuite` holds them to ankka's definition, vendored in `contract/` and
checked against the release.

### May ending a storage credential delete it?
Google Cloud keeps ten HMAC keys per service account and only a deleted one certainly stops
counting. The contract says "ended" and also that a provider deletes nothing. **Meanwhile**: ended
is deactivated; the tenth replacement is `Failed` naming the limit, and the README tells an
administrator to remove ended ones.

### Which region does Google Cloud Storage answer with?
`object-storage.md` says the region `auto`; the example in `cloud-provider.md` answers the
location. **Meanwhile**: `auto`, which is what ankka's own Google Cloud Storage check signs for.

### "In place" and "ended" are not instants
A new HMAC key can take a minute to work everywhere and a deactivated one some minutes to stop.
The contract's grace reads as exact. **Meanwhile**: a credential is ended at the grace and a
minute, and the limitations page gives both delays.

### Seeding the cloud account from a Secret
An installation that moves its project secrets to its cloud account would need a provider to read
the Secrets it has, and the grant rightly has no such verb. **Meanwhile**: not done.

### Anyone can list a public bucket
`cloud-provider.md` grants `allUsers` `roles/storage.objectViewer`, which holds
`storage.objects.list` beside `storage.objects.get`: anyone can read the name of every object in a
public bucket. `roles/storage.legacyObjectReader` holds `get` alone. **Asked**: that the page names
it instead. **Meanwhile**: the contract's role is granted, and the limitations page says so.

### A place to say whether the secrets' access log is on
`secrets.md` says the provider reports whether the account logs reads of secrets. No kind, output or
status field carries it. **Meanwhile**: not reported, and the limitations page says so.

## Where this provider differs from ankka's pages, within the contract

### A Secret already there carries no report time
The contract has a conflict end the credential just made and answers `Ready`; the scripted provider
sets `credentialReportedAt` on that answer. Nothing was put in place then, and a time there lets a
later rotation end the credential that is in the Secret (`models/credential/credential.qnt` finds
the order). This provider leaves the field out on that answer. It also asks first, with a dry-run
`create`, so usually no credential is made to be ended.
**Asked**: that the page says so for every provider.

### A credential made and never written is ended with a later grace
The contract ends it at the next pass. When a credential is already in place, or the Secret was
found already there, this provider cannot tell which of two credentials is in the Secret, so the
spare one is ended with the next replacement's grace. It works until then and counts toward the ten.

### A request is looked at again at a generation already acknowledged
The contract calls such a request done. `Waiting` and `Failed` are tried again, or a cause mended in
the cloud account would never be noticed; and a `Ready` request is answered `Failed` at its own
generation when the settings come to name another account.

### An identity named by a request must be its subject's own
The contract says so of `wrapping-key`. This provider holds `bucket-credential` and
`secret-access` to it too. Every request ankka 0.21.0 writes satisfies it.

### One bucket credential request per cloud identity
A second request naming an identity that already has one is `Failed` naming the first: both would
otherwise end each other's credentials.

### `public` on a backup bucket is `Failed`
The contract does not say. ankka never asks it.

### One Google service account per subject
`secrets.md` says a service reaches its secrets with no Google service account. This provider makes
one per subject, since the same identity also holds the storage credential, which needs one.
