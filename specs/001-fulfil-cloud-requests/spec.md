# Feature Specification: Fulfil an installation's cloud requests on Google Cloud

**Feature Branch**: `001-fulfil-cloud-requests`

**Created**: 2026-12-19

**Status**: Draft

**Input**: User description: "Fulfil ankka 0.21.0's cloud provider contract on Google Cloud. The provider watches CloudResources whose spec.provider is gcp and fulfils all six request kinds: a bucket (Cloud Storage) and a bucket credential (an HMAC key written once into a Kubernetes Secret, replaced when credentialGeneration rises, the old one ended after the rotation grace derived from the status) as the first story, so an installation can use GCS for object storage; then an identity (a service account bound by Workload Identity), secret access (IAM on Secret Manager secrets), a Secret kept in step with a project's Secret Manager entries, and a wrapping key (Cloud KMS). It holds to ankka's contracts/provider.md: observedGeneration before any phase, Recovered for what already existed, Failed for another account or location and for a backup bucket's credential asked for any identity but its project's database's, nothing deleted ever, no Secret read. Render then execute, as ankka's operator. It runs under Workload Identity with no key file. It ships one image on a v* tag and the install an administrator applies beside ankka's cloud-provider component (the Deployment and the Workload Identity annotation), and its README lists the Google Cloud roles it needs. A nightly workflow runs ankka's CloudProviderClusterFeatures in external mode against a GKE cluster in a dedicated test project, authenticated without a stored key; the project exists, is named by repository variables and never in the tree, and the workflow sweeps what earlier runs left, since the provider deletes nothing. Decide how the CloudResource types are consumed, given ankka's crd module is not published. A managed database (Cloud SQL, AlloyDB) is out of scope: it is a later spec."

## What this is

An ankka installation that names `gcp` as its cloud provider writes cloud requests and, today,
nobody answers them. This feature is the program that does: the cloud provider for Google Cloud.
It answers every cloud request ankka 0.21.0's operator can write, in the installation's one cloud
account, under the contract ankka publishes and this repository never widens.

The people it serves:

- **A developer** whose service asks for a bucket, and is given one in Google Cloud Storage with
  the same variables and the same client as on the installation's own object store.
- **A member** who issues a storage credential again, sets a project secret, or deletes a service,
  and sees the platform's status say what happened, in words they can read.
- **An administrator** who installs the provider beside ankka's `cloud-provider` component, grants
  it its Google Cloud roles from a list, and can tell from that list exactly what power it holds.
- **The maintainers**, who learn each night whether the provider still passes the scenarios ankka
  holds every provider to, against a real cloud account.

## Clarifications

### Session 2026-12-19

- Q: ankka 0.21.0's page lets a bucket request carry a name and whether it is public, and a bucket credential name several buckets; a provider may answer those "Failed". Does this spec fulfil them? → A: All of 0.21.0: named buckets, public buckets and one credential over several are in scope. A content delivery network's address stays a later spec.
- Q: Google Cloud keeps ten storage credentials per cloud identity and only a deleted one stops counting. What does ending a replaced one mean? → A: Made inactive, never deleted. The tenth is "Failed" naming the limit and the cloud identity; the README tells the administrator; ankka is asked whether ending may delete.
- Q: Where does the nightly run's cluster come from? → A: Each run makes it and removes it; the sweep also removes one an aborted run left.
- Q: How does a "Failed" request recover when its cause is mended in the cloud account? → A: Every "Failed" request is tried again on an interval, five minutes by default, and when the provider starts.
- Q: ankka's suite in external mode proves only the plain bucket path. How are the other kinds, named and public buckets, and an old credential being refused after the grace proven against real Google Cloud? → A: A suite of this repository's own in the nightly run writes those cloud requests by hand on the same cluster and checks Google Cloud itself; every scenario in `features/fulfilment/` that a real cluster and cloud account can pose runs against the real cloud; each other is named with its reason and runs against the stand-in.
- Q: What does the README tell an administrator to grant the provider's Google identity? → A: Google's own predefined roles, one line each, and it says plainly that they are broader than the calls the provider makes; no custom role is shipped.
- Q: Do the proposed glossary terms stand? → A: All accepted as written.

## User Scenarios & Testing *(mandatory)*

### User Story 1 - A service is given its bucket in Google Cloud Storage (Priority: P1)

A developer's descriptor asks for a bucket on an installation whose object store is its cloud
account's. The operator writes an identity request, a bucket request and, once both are fulfilled,
a bucket credential request. The provider makes the service's cloud identity, makes the bucket
under the contract's name rule with what the request asks of it, grants the identity that bucket
and no other, makes a storage credential, and offers it once in the named secret. Each fulfilment
is acknowledged before it says anything else, says where the thing was made, and says "Recovered"
when the thing was already there. A request the provider cannot fulfil says "Failed" with a reason
a member can read. Nothing is deleted when a request goes, and no secret is ever read.

The identity request is fulfilled in this story, not a later one: a storage credential on Google
Cloud belongs to a cloud identity, so no bucket credential can exist without one.

**Why this priority**: it is the whole of what an installation needs to keep its buckets in Google
Cloud Storage, the one path ankka 0.21.0's operator writes requests for today, and everything the
nightly suite exercises. Every later story reuses its rules for answering.

**Independent Test**: on a cluster with ankka's `cloud-provider` component and this provider,
apply a descriptor that asks for a bucket; the service starts with its five storage variables, an
object written with them is read back, and the same credential is refused by another service's
bucket.

**Acceptance Scenarios** *(each names a scenario in a living feature; none is written here)*:

- added `features/fulfilment/answering.feature`: a cloud request that names another cloud provider is left alone
- added `features/fulfilment/answering.feature`: a fulfilment is acknowledged before it says anything else
- added `features/fulfilment/answering.feature`: a cloud request already fulfilled as it now is, is not fulfilled again
- added `features/fulfilment/answering.feature`: a cloud request is judged as the cluster holds it now, not as it was when it was seen
- added `features/fulfilment/answering.feature`: every fulfilment says where the thing was made and which version of the cloud provider fulfilled it
- added `features/fulfilment/answering.feature`: a cloud request of a kind the cloud provider does not know says "Failed" and names the kind
- added `features/fulfilment/answering.feature`: a cloud request whose cloud account or location is no longer where its thing was made says "Failed"
- added `features/fulfilment/answering.feature`: a cloud request that Google Cloud refuses says "Failed" with Google Cloud's reason and nothing secret
- added `features/fulfilment/answering.feature`: a cloud request that Google Cloud cannot answer for now says "Waiting" and is tried again
- added `features/fulfilment/answering.feature`: a cloud request that said "Failed" is tried again, and is fulfilled once its cause is mended
- added `features/fulfilment/answering.feature`: a cloud request that goes deletes nothing
- added `features/fulfilment/answering.feature`: the cloud provider that stops between two steps ends in the same place when it starts again
- added `features/fulfilment/identity.feature`: an identity request makes a cloud identity that the service's instances act as
- added `features/fulfilment/identity.feature`: an identity request for a cloud identity already there says "Recovered"
- added `features/fulfilment/identity.feature`: two services whose names shorten alike are given different cloud identities
- added `features/fulfilment/bucket.feature`: a bucket request makes a bucket named by the contract's rule
- added `features/fulfilment/bucket.feature`: a bucket is made with what the bucket request asks of it
- added `features/fulfilment/bucket.feature`: a bucket that is not public is closed to anyone without a credential
- added `features/fulfilment/bucket.feature`: a bucket request whose bucket is already there says "Recovered"
- added `features/fulfilment/bucket.feature`: a bucket whose name another customer of Google Cloud holds is refused, never adopted
- added `features/fulfilment/bucket.feature`: a bucket request that asks something else of a bucket already made changes the bucket in place
- added `features/fulfilment/bucket.feature`: a service's cloud identity is granted on its own bucket and on nothing else
- added `features/fulfilment/bucket-credential.feature`: a bucket credential request is fulfilled by offering the secret once
- added `features/fulfilment/bucket-credential.feature`: a bucket credential request whose secret is already there leaves it alone
- added `features/fulfilment/bucket-credential.feature`: a secret written while the storage credential is being made is left alone
- added `features/fulfilment/bucket-credential.feature`: a storage credential reaches its own bucket and is refused by another service's
- added `features/fulfilment/bucket-credential.feature`: a bucket credential request that names something not yet made says "Waiting"
- added `features/fulfilment/bucket-credential.feature`: the cloud provider never reads a secret

---

### User Story 2 - A storage credential is replaced, and the old one is ended (Priority: P2)

A member issues a service's storage credential again. The operator raises the credential
generation on the bucket credential request. The provider makes a new storage credential, writes
it into the same secret, says which credential generation is now in place and when, and ends the
previous one no sooner than the rotation grace after that. The moment is worked out from the
fulfilment, so a provider that restarted in between still ends it. A storage credential that was
made and never reached the secret is ended: at once when its request's first offer of the secret
is taken, otherwise with the next rotation's grace. Ending a storage
credential makes it stop working; it is never deleted.

Google Cloud keeps at most ten storage credentials for one cloud identity, ended ones included.
When a new one cannot be made for that reason the fulfilment says "Failed", naming the limit and
the cloud identity, and an administrator removes ended ones by hand.

**Why this priority**: a credential that cannot be replaced is one a leak makes permanent. It is
second because an installation can run before its first rotation, not without it for long.

**Independent Test**: raise the credential generation of a running service's request; the secret
holds a new credential, the old one still reads the bucket inside the rotation grace and is
refused after it, including when the provider was restarted in between.

**Acceptance Scenarios** *(each names a scenario in a living feature; none is written here)*:

- added `features/fulfilment/rotation.feature`: raising the credential generation writes a new storage credential into the same secret
- added `features/fulfilment/rotation.feature`: the old storage credential works until the rotation grace has passed, and is refused afterwards
- added `features/fulfilment/rotation.feature`: the cloud provider that restarts inside the rotation grace still ends the old storage credential
- added `features/fulfilment/rotation.feature`: a storage credential made and never written is ended at the next pass
- added `features/fulfilment/rotation.feature`: an ended storage credential is kept, not deleted
- added `features/fulfilment/rotation.feature`: a cloud identity that already has ten storage credentials is refused another, and the fulfilment says why
- added `features/fulfilment/rotation.feature`: a second bucket credential request for a cloud identity that already has one is refused

---

### User Story 3 - Named buckets, public buckets, and one credential over several (Priority: P3)

A developer's descriptor names buckets of its own, some of them public. Each is one bucket
request carrying the bucket's name and whether it is public; the service has one bucket credential
request naming every bucket. The provider names each bucket by the contract's rule for a named
bucket, opens a public one to every reader and says its public address, keeps every other bucket
closed, and grants the one storage credential on each bucket. A bucket named later is granted to
the credential already issued, in place: nothing new is written into the secret.

**Why this priority**: ankka 0.21.0's operator writes these requests for any descriptor that
names a bucket, and a provider that answered them "not implemented" would fail services the
platform's documentation says work. It follows the plain bucket because it is the same path with
more on it.

**Independent Test**: apply a descriptor with one private and one public named bucket; an object
in the public bucket is fetched from its public address with no credential, the private one
refuses the same fetch, and one storage credential writes to both.

**Acceptance Scenarios** *(each names a scenario in a living feature; none is written here)*:

- added `features/fulfilment/named-buckets.feature`: a named bucket is named from the service and the name its descriptor gave it
- added `features/fulfilment/named-buckets.feature`: a public bucket is read by anyone at its public address
- added `features/fulfilment/named-buckets.feature`: a bucket made public and then asked for as not public is closed again
- added `features/fulfilment/named-buckets.feature`: one storage credential reaches every bucket its bucket credential request names
- added `features/fulfilment/named-buckets.feature`: a bucket named later is granted to the storage credential already issued

---

### User Story 4 - A service reaches its secrets, and a project's secrets are kept in step (Priority: P4)

On an installation that keeps its secrets in the cloud account, the operator asks that a service's
cloud identity may own the secrets made for that service and read its project's, each by the
prefix of the secrets' ids, and asks that the secret a starting instance is given for a project
secret be kept in step with the project's entries. The provider writes the grants, limited to
those prefixes, with no power to list secrets; and it writes each entry's current value into the
named secret, creating it when it is not there, and says which entry generation it kept in step.

**Why this priority**: it is what the secret backend in the cloud account needs from a provider.
ankka 0.21.0's operator has the renderers for these requests and does not yet write them, so
nothing waits on this story the day it ships; it is built now so the provider is whole when ankka
does.

**Independent Test**: write a secret access request and a secret sync request by hand on a test
cluster; acting as the service's cloud identity, a secret under its own prefix can be made, read
and removed, a secret under another service's prefix is refused, and the named secret holds the
entries' values within a minute.

**Acceptance Scenarios** *(each names a scenario in a living feature; none is written here)*:

- added `features/fulfilment/secret-access.feature`: a cloud identity owns the secrets under the prefixes it is given to own
- added `features/fulfilment/secret-access.feature`: a cloud identity reads the secrets under the prefixes it is given to read, and can do nothing else to them
- added `features/fulfilment/secret-access.feature`: a cloud identity is refused a secret under any other prefix, and cannot list secrets
- added `features/fulfilment/secret-access.feature`: a secret access request that names fewer prefixes takes the others away
- added `features/fulfilment/secret-access.feature`: a secret access request for a cloud identity not made for its subject says "Failed"
- added `features/fulfilment/secret-access.feature`: a secret access request whose own cloud identity is not made yet says "Waiting"
- added `features/fulfilment/secret-sync.feature`: a secret sync request writes each entry's value into the named secret
- added `features/fulfilment/secret-sync.feature`: a secret sync request whose secret is already there writes the entries into it
- added `features/fulfilment/secret-sync.feature`: a raised entry generation is kept in step within one minute, and the fulfilment says which
- added `features/fulfilment/secret-sync.feature`: an entry with no value in the cloud account is taken out of the secret
- added `features/fulfilment/secret-sync.feature`: no value of an entry appears in a fulfilment or in what the cloud provider logs

---

### User Story 5 - A project's backups and the keyring's wrapping key (Priority: P5)

A project whose backups are kept in the cloud account asks for a backup bucket and a credential by
which its database, and nothing else, reaches it. The keyring of an installation that names a
wrapping key asks that its cloud identity may wrap with that key. The provider names a backup
bucket so that no service's bucket can share its name, refuses a backup bucket's credential to any
cloud identity but its project's database's, and lets a cloud identity wrap with the wrapping key
only when it made that identity for the same subject.

**Why this priority**: backups and erasure depend on these two kinds, and ankka writes neither
request yet. They are last among the kinds because each is a small step on rules stories 1 and 4
already built.

**Independent Test**: write the requests by hand on a test cluster; the backup bucket exists under
a name no service's bucket could have, a credential request for it naming a service's identity
says "Failed" with the contract's words, and the keyring's identity can wrap and unwrap with the
key while another identity cannot.

**Acceptance Scenarios** *(each names a scenario in a living feature; none is written here)*:

- added `features/fulfilment/backup.feature`: a backup bucket is named so that no service's bucket can share its name
- added `features/fulfilment/backup.feature`: a backup bucket's credential is made for the project's database
- added `features/fulfilment/backup.feature`: a backup bucket's credential is refused to any cloud identity but the project's database's
- added `features/fulfilment/wrapping-key.feature`: a cloud identity made for the subject may wrap with the wrapping key
- added `features/fulfilment/wrapping-key.feature`: a wrapping key request for a cloud identity not made for the subject says "Failed"
- added `features/fulfilment/wrapping-key.feature`: a bucket request that names a wrapping key makes a bucket encrypted with it

---

### User Story 6 - An administrator installs the provider and knows what power it holds (Priority: P6)

An administrator of a GKE installation reads this repository's README, grants one Google identity
the roles it lists, and applies the provider's install beside ankka's `cloud-provider` component:
the provider's workload, and the binding of the component's Kubernetes identity to that Google
identity. The provider holds no key of Google Cloud's, in a file, a variable or a secret. It
starts only when its settings name it, the cloud account and a location, and says what is missing
when they do not. A released version is one image, published when a version tag is pushed and by
nothing else.

**Why this priority**: without an install and a release nobody outside this repository can run
the provider. It follows the kinds because an install of a provider that fulfils nothing is not
worth shipping.

**Independent Test**: on a fresh GKE cluster with ankka's cloud overlay, follow the README from
the top; the provider's workload becomes ready, a bucket request is fulfilled, and a search of the
install and the running workload finds no Google key.

**Acceptance Scenarios** *(each names a scenario in a living feature; none is written here)*:

- added `features/install/install.feature`: the cloud provider reaches Google Cloud as its workload identity and holds no Google key
- added `features/install/install.feature`: the cloud provider whose settings name another cloud provider, or no cloud account or location, does not start, and says which setting
- added `features/install/install.feature`: the install adds only the cloud provider's workload and the binding of its identity
- added `features/install/install.feature`: the roles the README lists are enough to fulfil every kind of cloud request, and the cloud provider uses no other
- added `features/install/release.feature`: a version tag publishes one image of the cloud provider, and nothing else publishes one
- added `features/install/release.feature`: nothing but a version tag publishes an image

---

### User Story 7 - Each night the provider is held to ankka's scenarios in a real cloud account (Priority: P7)

Every night, and when a maintainer asks, a workflow builds the provider from the main branch,
makes a GKE cluster in the dedicated test account, installs ankka's cloud provider component and
the provider on it, and runs ankka's own cloud provider scenarios against them, at the ankka
version this repository names, and then this repository's own scenarios for what ankka's do not
reach: the kinds its operator does not write yet, named and public buckets, and an old storage
credential refused once its grace has passed. It signs in to Google Cloud without any stored key. Because the
provider deletes nothing, the workflow first sweeps what earlier runs left in the test account,
and removes its cluster when it ends. The test account's name is a repository variable and
appears nowhere in the tree. A pull request never runs it.

**Why this priority**: it is the proof, and it can only be built once there is something to
prove and an install to prove it with.

**Independent Test**: start the workflow by hand on a branch; it ends green with ankka's scenarios
reported one by one, the test account holds nothing the run made except what the next sweep will
take, and a search of the repository for the account's name finds nothing.

**Acceptance Scenarios** *(each names a scenario in a living feature; none is written here)*:

- added `features/nightly/nightly.feature`: the nightly run holds the cloud provider to ankka's scenarios at the ankka version it implements
- added `features/nightly/nightly.feature`: the nightly run holds the cloud provider to this repository's own scenarios in Google Cloud itself
- added `features/nightly/nightly.feature`: the nightly run signs in to Google Cloud with no stored key
- added `features/nightly/nightly.feature`: the nightly run sweeps what earlier runs left before it starts
- added `features/nightly/nightly.feature`: the sweep takes only what a nightly run made
- added `features/nightly/nightly.feature`: the nightly run removes its cluster when it ends, whatever the result
- added `features/nightly/nightly.feature`: the test account is named nowhere in the repository
- added `features/nightly/nightly.feature`: a pull request does not run the nightly run

---

### Edge Cases

Each is a scenario, or a row of an outline's examples, named above.

- The provider is told twice about one request, or about a request it has just answered: it
  judges from the request as the cluster holds it now, so no storage credential is offered twice
  (`answering.feature`).
- The provider stops between making a thing and reporting it: the next pass finds what was made
  and goes on from there (`answering.feature`); a storage credential made and never written is
  ended (`rotation.feature`).
- A service is deleted and applied again under the same name: its cloud identity and bucket are
  found and each fulfilment says "Recovered"; its secret is still there, so the storage credential
  just made, when one was, is ended and the one it had stays (`bucket-credential.feature`).
- Two services whose project and name join to the same text, or whose names are too long for
  Google Cloud: each is given a different bucket and a different cloud identity
  (`bucket.feature`, `identity.feature`).
- A bucket name another customer of Google Cloud holds: "Failed", naming the bucket; never adopted
  (`bucket.feature`).
- A location Google Cloud does not know, or anything else it refuses of a bucket: "Failed" with
  Google Cloud's reason (`answering.feature`).
- Google Cloud is unreachable, or answers that it is overloaded or that a quota of calls is spent:
  "Waiting", saying on what, and tried again (`answering.feature`).
- The provider lacks a role the README lists: "Failed" with Google Cloud's reason, which names the
  permission; the request is tried again later, so granting the role mends it without anyone
  touching the request (`answering.feature`).
- A bucket credential request arrives before the cloud identity or the bucket it names exists:
  "Waiting", naming what it waits for (`bucket-credential.feature`).
- The tenth rotation: "Failed" naming the limit and the cloud identity (`rotation.feature`).
- An entry of a project secret has no enabled value in the cloud account: it is taken out of the
  secret, so an instance that needs it does not start, as on the installation's own secret store
  (`secret-sync.feature`).
- A request is deleted while the provider is working on it: the work is finished or abandoned,
  and nothing is deleted either way (`answering.feature`).

## Requirements *(mandatory)*

### Functional Requirements

**Answering, for every kind**

- **FR-001**: The provider MUST act only on cloud requests that name `gcp`, in every namespace,
  and leave every other request untouched.
- **FR-002**: The provider MUST set a fulfilment's acknowledgement to the request as it now is
  before, or in the same write as, any other part of the fulfilment.
- **FR-003**: The provider MUST do nothing for a request whose fulfilment is acknowledged as it
  now is and says "Ready" or "Recovered", and MUST decide that from the request as the cluster
  holds it at that moment, never from a copy delivered earlier.
- **FR-004**: Every fulfilment MUST say the provider's name and version. From the first
  fulfilment that says "Ready" or "Recovered" it MUST say the cloud account and location the thing
  was made in, and every later fulfilment MUST go on saying them; a fulfilment before that says
  neither.
- **FR-005**: A fulfilment MUST say "Recovered" when what was asked for already existed for the
  request's subject before this request was first fulfilled, and keep saying so for later changes
  to the same request.
- **FR-006**: A request whose cloud account or location differs from where its thing was made
  MUST be answered "Failed" with `made in another account or location`; the provider MUST never
  move or remake anything, and the fulfilment MUST go on saying where the thing was made. The
  cloud account is compared for every kind; the location only for a bucket, the one kind made in
  a location.
- **FR-007**: A request of a kind the provider does not implement MUST be answered "Failed" with
  `kind <kind> is not implemented by <provider and version>`.
- **FR-008**: A request Google Cloud refuses MUST be answered "Failed" with Google Cloud's reason,
  carrying no credential, no secret's value and no token.
- **FR-009**: A request Google Cloud cannot answer for now (unreachable, overloaded, a quota of
  calls spent) MUST be answered "Waiting", saying on what, and tried again without anyone touching
  it.
- **FR-010**: A request answered "Failed" MUST be tried again on an interval, five minutes unless
  the install says otherwise, for as long as it exists, and when the provider starts. A cause that
  was mended is then fulfilled with nobody touching the request; a cause that stands is answered
  "Failed" again in the same words.
- **FR-011**: The provider MUST delete nothing in the cloud account and nothing in the cluster,
  whatever happens to a request. A deleted request is nothing to do.
- **FR-012**: The provider MUST never read or list a secret of the cluster. What it learns about
  one is whether making it was refused because it was there.
- **FR-013**: Every step MUST be safe to repeat: a provider stopped between any two steps and
  started again ends in the same place. What is owed later MUST be worked out from the request,
  its fulfilment and what the cloud account holds, never from the provider's memory.
- **FR-014**: The provider MUST decide what to do as a function of the request, its settings and
  what it observed, separate from the one part that calls Google Cloud and the cluster, so every
  rule here can be checked without either.

**Identity**

- **FR-015**: An identity request MUST be fulfilled with a cloud identity in the cloud account for
  the subject, which the named Kubernetes ServiceAccount in the request's namespace, and no other,
  may act as; the fulfilment MUST say the identity and the annotations that bind the ServiceAccount
  to it.
- **FR-016**: A cloud identity's name MUST be derived from the subject alone, the same every
  time, and differ for two subjects whose project and service differ, however long their names.

**Bucket**

- **FR-017**: A service's bucket MUST be named by ankka's rule: prefix, project, service and an
  eight-character digest, within 63 characters, shortened as the rule says; a named bucket by the
  rule for named buckets.
- **FR-018**: A bucket MUST be made in the location the request names, with the versioning,
  soft-delete window, origins, noncurrent-version age and wrapping key it asks, and with uniform
  access.
- **FR-019**: A bucket that is not public MUST refuse every reader without a credential. A public
  bucket MUST be readable by anyone, and its fulfilment MUST say its public address.
- **FR-020**: A bucket request that changes what it asks of a bucket already made MUST change the
  bucket in place, its location excepted (FR-006).
- **FR-021**: A bucket name held outside the cloud account MUST be answered "Failed" naming the
  bucket; the provider MUST never adopt it.
- **FR-022**: A bucket's fulfilment MUST say the bucket's name, the address a service reaches it
  at with its storage credential, and the region a client signs for.
- **FR-023**: A service's cloud identity MUST be granted to read and write objects on that
  service's buckets and on nothing else in the cloud account.
- **FR-024**: A backup bucket MUST be named so that no service's bucket, under FR-017, can have
  its name.

**Bucket credential**

- **FR-025**: A bucket credential request MUST be fulfilled by making a storage credential of the
  named cloud identity and offering it once as the named secret with the entries
  `ANKKA_S3_ACCESS_KEY` and `ANKKA_S3_SECRET_KEY`.
- **FR-026**: When the secret was already there, what is in it MUST stay, no storage credential
  made for the request MUST be left working (none is made when the provider can tell beforehand
  that the secret is there; one that was made is ended at once), and the fulfilment MUST say
  "Ready" naming the secret.
- **FR-027**: When the credential generation is raised the provider MUST make a new storage
  credential, write it into the same secret, say the credential generation in place and the time,
  and end every earlier storage credential of that identity no sooner than the rotation grace
  after that time, working the moment out from the fulfilment.
- **FR-028**: A storage credential that was made and is in no secret MUST be ended: at once when
  its request's first offer of the secret is taken, and otherwise (a credential generation is in
  place, or the secret was found already there) no later than the rotation grace and a minute
  after the next storage credential is said to be in place.
- **FR-029**: Ending a storage credential MUST make Google Cloud refuse it and MUST NOT delete it.
- **FR-030**: When Google Cloud will make no further storage credential for a cloud identity, the
  fulfilment MUST say "Failed", naming the limit and the cloud identity.
- **FR-031**: A bucket credential request naming several buckets MUST be fulfilled with one
  storage credential granted on each; a bucket added later MUST be granted in place, at the same
  credential generation, with nothing written into the secret.
- **FR-032**: A bucket credential request for a backup bucket naming any cloud identity but its
  project's database's MUST be answered "Failed" with `a backup bucket is granted only to its
  project's database`.
- **FR-033**: A bucket credential request for a cloud identity that another bucket credential
  request already holds MUST be answered "Failed", naming the other request. The holder is the
  request that has a credential generation in place, or, when neither has, the older request; the
  holder's own replacement is never refused for the other.
- **FR-034**: A bucket credential request whose cloud identity or bucket does not exist yet MUST
  be answered "Waiting", naming what it waits for.

**Secret access and secret sync**

- **FR-035**: A secret access request MUST be fulfilled by granting the named cloud identity, on
  secrets whose id starts with a prefix it owns, to add, read, list and destroy versions and to
  read and delete the secret, and to create a secret; and, on secrets whose id starts with a
  prefix it reads, to read a version. It MUST grant no power to list secrets.
- **FR-036**: A secret access request that no longer names a prefix MUST take that prefix's grant
  away from the identity.
- **FR-037**: A secret sync request MUST be fulfilled by writing each named entry's current value
  from the cloud account into the named secret, creating the secret when it is not there, within
  one minute of the request changing, and saying the entry generation it kept in step.
- **FR-038**: An entry with no enabled value in the cloud account MUST be taken out of the secret.
- **FR-039**: No value of an entry MAY appear in a fulfilment, a log line or an error.

**Wrapping key**

- **FR-040**: A wrapping key request MUST be fulfilled by letting the named cloud identity wrap
  and unwrap with the named key, only when that identity is the one the provider made for the same
  subject; otherwise "Failed", naming the identity. The subject's own identity not made yet is
  "Waiting", naming it.

**Install, identity and release**

- **FR-041**: The provider MUST reach Google Cloud as the Google identity bound to its Kubernetes
  ServiceAccount, and MUST accept no key of Google Cloud's from a file, a variable or a secret.
- **FR-042**: The provider MUST read the installation's cloud settings from the `cloud-provider`
  component and refuse to start, naming the setting, when they name another provider or lack the
  cloud account or the location.
- **FR-043**: The install MUST add only the provider's workload in the component's namespace and
  the binding of the component's ServiceAccount to the provider's Google identity; it MUST add or
  widen no grant in the cluster.
- **FR-044**: The README MUST list every Google Cloud role the provider needs, each one of Google
  Cloud's own predefined roles, what each is for, and the steps that grant them; it MUST say that
  together they are owner-equivalent and broader than the calls the provider makes. The provider
  MUST fulfil every kind with those roles alone.
- **FR-045**: A version tag, and nothing else, MUST publish one image of the provider under that
  version; the install file published with that tag MUST be usable without editing an image name
  by hand.
- **FR-046**: The provider MUST say it is ready only once it is watching cloud requests.

**The nightly run**

- **FR-047**: A scheduled workflow MUST, each night and on demand, run ankka's cloud provider
  scenarios in their external mode, at the ankka version this repository names, against a cluster
  running the provider built from the commit under test.
- **FR-054**: The same workflow MUST run every scenario of `features/fulfilment/` that a real
  cluster and cloud account can pose against the same cluster and the test account, writing by
  hand the cloud requests ankka's operator does not write yet, and checking the outcome in Google
  Cloud itself: a storage credential refused, a secret read as a cloud identity, a key wrapped.
  A scenario a real cluster or account cannot pose (a kind the cluster refuses, a stop between two
  steps, trouble made to order) MUST be named with its reason where that suite is defined. Every
  scenario MUST also run on every pull request against a stand-in for Google Cloud that reaches
  nothing.
- **FR-048**: The workflow MUST sign in to Google Cloud without a stored key, and no workflow that
  a pull request starts may sign in at all.
- **FR-049**: The workflow MUST make its cluster at the start of a run and remove it at the end,
  whatever the result.
- **FR-050**: Before it runs anything the workflow MUST remove from the test account what earlier
  runs left, and only that: what a nightly run made is told apart from anything else by a mark the
  run put on it or by the name rule it was made under.
- **FR-051**: The test account's id, its number, the cluster's name and the identities used MUST
  come from repository variables and appear nowhere in the tree.
- **FR-052**: Two nightly runs MUST NOT overlap.

**The contract's types**

- **FR-053**: The provider MUST read and write cloud requests in exactly the shape ankka 0.21.0
  publishes, and a check in this repository MUST fail when the shape it uses and the shape ankka
  ships at the version named differ.

### Key Entities *(each a term in the project glossary)*

- **cloud request**: what the operator writes; its kind, subject, parameters and credential
  generation. Never written by the provider.
- **fulfilment**: what the provider writes on a cloud request: acknowledged, a phase, a detail,
  where the thing was made, whether it was recovered, the credential generation in place and when,
  and what was made.
- **cloud identity**: what the cloud account knows a service, a project's database or a platform
  workload as. Buckets, secrets and the wrapping key are granted to it; a storage credential
  belongs to it.
- **bucket**: made once per request, named by rule, never moved, never deleted.
- **storage credential**: made for one cloud identity, offered once in a secret, ended and kept.
- **wrapping key**: the one key the installation names; granted, never made, by the provider.
- **settings**: what the installation's `cloud-provider` component tells the provider: its name,
  the cloud account, the location, the wrapping key, the rotation grace.
- **test account**: the cloud account the nightly run works in, and nothing else does.

## Success Criteria *(mandatory)*

### Measurable Outcomes

- **SC-001**: Every scenario of ankka 0.21.0's cloud provider features that its suite runs in
  external mode, and every scenario of this repository's `features/fulfilment/` that a real
  cluster and cloud account can pose, passes against this provider and real Google Cloud in the
  nightly run; each scenario left out is named with its reason.
- **SC-002**: A service that asks for a bucket on a healthy GKE installation has its bucket, its
  cloud identity and its storage credential fulfilled within two minutes of being applied.
- **SC-003**: After a storage credential is replaced, the old one is refused by its bucket no
  later than five minutes after the rotation grace has passed, and never before it, including when
  the provider was restarted in between.
- **SC-004**: A storage credential read from one service's secret reads and writes that service's
  buckets and is refused by every other bucket in the cloud account.
- **SC-005**: Stopping the provider at any point of any fulfilment and starting it again leaves
  exactly one bucket, one cloud identity and one working storage credential per request, in every
  case the tests try.
- **SC-006**: After any number of requests are made, changed and deleted, the cloud account holds
  everything the provider ever made, and the provider's Google identity has made no call that
  deletes.
- **SC-007**: An administrator who follows the README on a cluster with ankka's cloud overlay has
  the provider fulfilling requests in under thirty minutes, with no step that needs a key file.
- **SC-008**: A project secret's entry set again is in the cluster's secret within one minute of
  the request asking for it.
- **SC-009**: A search of the repository, its image and its workflow logs finds no cloud account
  id, cluster name or bucket name of any installation, and no Google key.
- **SC-010**: A nightly run leaves the test account, after the next run's sweep, holding nothing
  any run made; a month of nightly runs costs less than the test account's budget alert.

## Assumptions

- **The contract is ankka 0.21.0's**, as `docs/platform/cloud-provider.md`, the `CloudResource`
  definition and `features/cloud-provider/` state it at that tag, including named buckets, public
  buckets and a credential over several buckets. Where two of ankka's pages disagree, this spec
  follows the one written for Google Cloud and records the difference for ankka.
- **Ending is not deleting** (decided 2026-12-19): an ended storage credential is made inactive
  and kept. Google Cloud's limit of ten per cloud identity therefore stops the tenth; an
  administrator removes inactive ones by hand, and ankka is asked whether ending may delete.
- **A "Failed" request is tried again on an interval** (decided 2026-12-19), so a cause mended in
  the cloud account heals without a member changing anything.
- **The nightly cluster is made by each run and removed at its end** (decided 2026-12-19); the
  test account exists and its APIs are on.
- **The contract's types are this repository's own**, written from ankka's published definition
  and held to it by a check, because ankka publishes no library that carries them. Publishing one
  is asked of ankka; it is not waited for.
- **The platform is the only writer of a project's entries.** A value changed in the cloud
  account behind the platform's back is not noticed until the entry generation next rises.
- **Seeding the cloud account from a secret already in the cluster is not the provider's**: it
  would need to read a secret, which the grant forbids. Moving an installation's project secrets
  into the cloud account is ankka's.
- **One cloud account and one cluster per provider.** The provider serves the installation whose
  component it is installed beside; remote clusters are not served by this feature.
- **Bucket access is uniform** and a service's grant is on the bucket, never on an object.
- **The wrapping key exists.** The provider grants on the key the installation names and makes no
  key or key ring.
- **A content delivery network in front of public buckets is a later spec**; a public bucket's
  address is Google Cloud Storage's own.
- **A managed database (Cloud SQL, AlloyDB) is a later spec**; the six kinds have no request
  for one.
- **One running provider.** The workload is a single instance; two at once is not supported and
  the install does not ask for it.
- **The project number**, which a secret's grant must name, is found by the provider from the
  cloud account's name; no new setting is asked of ankka for it.
