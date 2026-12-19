# Research: Fulfil an installation's cloud requests on Google Cloud

The decision record of spec 001. Each entry: the decision, why, what else was weighed.

## R1. The contract is ankka 0.21.0's, read at the tag

**Decision**: the contract is `docs/platform/cloud-provider.md`, `operator/src/main/resources/ankka/crd/cloudresource.yaml`,
`kustomization/components/cloud-provider/` and `features/cloud-provider/` at tag `v0.21.0`, plus what
`CloudRequests.Keys` in the operator shows it writes: `namePrefix`, `noncurrentVersionDays`, `name`,
`public` on a bucket; `bucket` or `buckets` on a credential; `serviceAccountAnnotations` and
`publicUrl` as outputs. `specs/044-cloud-provider/contracts/provider.md` is the oldest statement
and lacks those; the documentation page is the one a provider's author is told to read.

**Rationale**: the sibling checkout was at `v0.21.0-23` and none of those files differ from the tag.

**Alternatives**: 044's contract alone (rejected: the 0.21.0 operator writes more than it lists).

## R2. The contract's types are this repository's own, held to a vendored copy of ankka's files

**Decision**: `ankka.gcp.contract` declares the request, its status, the six kinds and four phases
as case classes, read and written through fabric8's generic resource API. `contract/` holds ankka's
`cloudresource.yaml` and the four files of the `cloud-provider` component (`kustomization.yaml`,
`namespace.yaml`, `rbac.yaml`, `settings.yaml`, so the copy is itself a component an overlay can
name), copied from tag `v<V.ankka>` by `scripts/contract-sync.sh`, with the tag and each file's
sha256 in `contract/SOURCE`. `ContractShapeSuite` fails when a field, kind or phase in the vendored
schema is missing from the types or the reverse; `contract-sync.sh --check` fails when a vendored
file's digest is not `SOURCE`'s or `SOURCE`'s tag is not `V.ankka`, and, given a checkout of ankka
(always in CI), when a vendored file is not byte for byte ankka's at that tag. The k3s suite installs the vendored files, so the
provider is tested against the definition and the grant ankka ships.

**Rationale**: the contract is a Kubernetes resource and a page, not a Scala class; a provider in
any language declares its own types. ankka's `crd` module is unpublished (`publish / skip`), and
depending on a local `publishLocal` would break CI and every clone. The family already pins a
foreign contract this way (the phone contract of ankka-for-plumbers, a pinned copy with a digest
check).

**Alternatives**: wait for ankka to publish `ankka-crd` (asked in `notes/ankka-requests.md`; not
waited for: it needs an ankka release, and the module drags jackson-module-scala and ankka's
serialisation into the provider); an sbt source dependency on ankka's git tag (loads ankka's whole
build, minutes per resolve, and couples two builds' plugins).

## R3. The cluster client is fabric8, as ankka's operator and scripted provider

**Decision**: fabric8 `kubernetes-client` 7.9.0, a shared informer on `cloudresources` in every
namespace, one worker thread. Status is written with `editStatus` on the object just read (its
`resourceVersion` makes a lost race a conflict, which is another pass). A Secret is written with
`create` and JSON merge `patch`, as `ScriptedCloudProvider` does.

**Rationale**: the same client, verbs and patch type as the reference provider, so behaviour the
contract's features observe is the same; pinned to the version ankka `v<V.ankka>` pins (7.9.0 at
0.21.0) so the two are bumped together.

## R4. Google Cloud is reached over REST with the JDK's client

**Decision**: `RestGoogleCloud` calls the JSON APIs (Cloud Storage, IAM, Resource Manager, Secret
Manager, Cloud KMS) with `java.net.http.HttpClient` and a token from
`google-auth-library-oauth2-http`. About twenty-five endpoints, listed in `contracts/fulfilment.md`.
No `google-cloud-*` client library, no gRPC, no protobuf.

**Rationale**: the surface is small and fixed; the port is the test seam either way; the image
stays small and the dependency tree short for a process holding owner-equivalent power; every call
the provider can make is one line in one file, which is what `RolesSuite` and `NoDeleteSuite` read.

**Alternatives**: Google's Java client libraries (five libraries, gRPC, netty and protobuf
transitively, and a surface with every delete on it).

## R5. Identity: Application Default Credentials from the metadata server, and nothing else

**Decision**: tokens come from `GoogleCredentials.getApplicationDefault()` scoped to
`cloud-platform`. `Main` refuses to start, naming the variable, when `GOOGLE_APPLICATION_CREDENTIALS`
is set. The provider's Kubernetes ServiceAccount is ankka's `ankka-cloud-provider`, bound to a
Google service account by the `iam.gke.io/gcp-service-account` annotation the install adds.

**Rationale**: FR-041. A key file is the one way ADC could be handed a key, so it is refused.

**Alternatives**: granting roles straight to the Workload Identity principal with no Google service
account (fewer objects, but ankka's pages and the user's description say the install is "the
Deployment and the annotation", and HMAC administration is documented against service accounts).

## R6. A storage credential: the protocol, and how one in place is known without reading the Secret

A storage credential is an HMAC key of the identity's service account. The provider cannot read
the Secret and the status has no field for a key's id (ankka dropped that amendment), so which key
is in the Secret must follow from the status and Google Cloud's list. Modelled in
`models/credential/credential.qnt`.

**Decision**:

The three cases are keyed on `status.credentialGeneration`, never on whether a status exists: a
request answered `Waiting` (FR-034) or `Failed` (the limit) has a status and may have no
credential generation in place. Every `Waiting` or `Failed` write carries forward the status's
`account`, `location`, `credentialGeneration`, `credentialReportedAt`, `recovered` and `outputs` unchanged, so what is in
place and when is never lost to a failure.

1. *No credential generation in the status.* Probe: `create` the Secret with `dryRun=All`. A 409
   means it is there: make no key; report `Ready`, `credentialGeneration` = the spec's, **no**
   `credentialReportedAt`. Otherwise make a key and `create` the Secret for real, as one action
   whose outcome decides the rest: on `Created` end every other active key of the identity (none
   is in a Secret) and report `Ready` with `credentialReportedAt` = the key's `timeCreated` as
   Google Cloud gives it; on a 409 (someone wrote it in between) end only the key just made, since
   one of the others may be the one in the Secret, and report as the probe's 409.
2. *Status credential generation below the spec's.* Make a key, `patch` the Secret (a `patch`
   answered not found, because the Secret was removed by hand, is followed by `create`), report
   the new generation with `credentialReportedAt` = that key's `timeCreated`.
3. *Status credential generation at the spec's.* Make nothing. Grant the identity on any bucket the request
   names that it lacks. When `credentialReportedAt` is present and now is at or past it plus the
   rotation grace plus one minute: the key in place is the newest with `timeCreated` at or before
   that time; make inactive every active key made before it. With no `credentialReportedAt`, end
   nothing.
4. *Ending* is `hmacKeys.update` to `INACTIVE`. Never `hmacKeys.delete`.
5. *The limit.* `hmacKeys.create` refused for the ten-key limit is `Failed`:
   `<identity> already has ten storage credentials, ended ones counted; an administrator removes
   ended ones before another can be issued`.
6. *One request per identity.* The check is made only for a request with no credential
   generation in its status, before the probe: the provider lists the cluster's
   `bucket-credential` requests, and when another names the same identity the holder is the one
   with a credential generation in its status, or, when neither has one, the one with the older
   `creationTimestamp` and then the lesser name. A request that is not the holder is `Failed`
   naming the holder. The holder's rotation is never refused for the other.

**Rationale**: the model finds the fault in the contract read literally: a key made and never
written, then the service deleted and applied again, leaves a newer active key than the one in the
Secret, and a status that carries a report time then ends the wrong one. Carrying no time on a
"Secret was there" answer removes it (the model's `asPlanned` and `withoutProbe` hold). The probe
is there for the limit: without it every re-applied service, and every trailing reconcile pass
ankka's issue 162 describes, would spend one of the identity's ten keys for ever. The report time
is Google Cloud's `timeCreated`, not the provider's clock, so "newest at or before it" compares
one clock with itself; the minute's margin covers the provider's clock against Google Cloud's.

The contract's table says a conflict "ends the credential just minted"; with the probe none is
minted, which is the same outcome with one fewer key. `credentialReportedAt` absent on that answer
is within the schema (the field is optional) and within its meaning (nothing was put in place).
Both are recorded for ankka in `notes/ankka-requests.md`.

**Alternatives**: the contract literally (the model's `asContractReads`: violates); keeping key
ids in a ConfigMap (a grant the contract does not give); deleting ended keys (declined by the
person, 2026-12-19).

## R7. Names: identities

**Decision**: a subject's service account id is `ak-<project>-<service>-<digest>` (`ak-<project>-<digest>`
for a project's own subject), `digest` the first eight hex characters of SHA-256 over
`<project>.<service>` (over `<project>` alone for a project's subject), the parts shortened from
the right, service first, to fit Google's thirty characters, each kept at least one character and
never ending in a hyphen. The account's description is `ankka-gcp <namespace> <project>/<service>`;
an account under the id whose description names another subject is `Failed`. The output `identity`
is the account's email; `serviceAccountAnnotations` is `iam.gke.io/gcp-service-account=<email>`.
The Kubernetes ServiceAccount is bound with `roles/iam.workloadIdentityUser` for the member
`serviceAccount:<account>.svc.id.goog[<namespace>/<serviceAccount>]`.

**Rationale**: the same digest as the bucket rule, so two names that shorten alike differ, and the
identity of a subject can be derived by any other request (a wrapping key's check, a backup's).

## R8. Names: buckets, locations, the endpoint and the region

**Decision**: a service's bucket and a named bucket follow ankka's rule exactly
(`contracts/names.md` restates it with the examples the suite uses). An empty `namePrefix` uses the
cloud account's id as the prefix, as the scripted provider does. A backup bucket is
`<prefix>-<project>--backup-<digest of "<project>">`: the double hyphen needs a service whose name
starts with a hyphen, which no name can. `location` is passed to Cloud Storage upper-cased and
otherwise verbatim; Google Cloud decides whether it is one. `endpoint` is
`https://storage.googleapis.com` and `region` is `auto`.

**Rationale**: `docs/platform/object-storage.md` says of Google Cloud Storage "the region `auto`",
and ankka's own `gcs` workflow signs for `auto`; the example in `cloud-provider.md` shows the
location as the region. The page written for Google Cloud is followed (spec, Assumptions) and the
difference is in `notes/ankka-requests.md`.

A bucket found under the name: `buckets.get` answering our project's number is ours (`Recovered`
or `Ready` by R12's rule); another project's number, or a 403, is held outside (`Failed`
naming the bucket). Buckets are labelled `ankka-managed-by=ankka-gcp`, `ankka-project`,
`ankka-service`, `ankka-purpose`, which is also how the sweep tells what a provider made.

## R9. Secret access: two custom roles and one predefined, each bound once per identity with a condition

**Decision**: `own` is two bindings on the project: `ankkaSecretCreator`
(`secretmanager.secrets.create`, no condition) and `ankkaSecretOwner` (`secrets.get`,
`secrets.delete`, `versions.add`, `versions.access`, `versions.get`, `versions.list`,
`versions.destroy`) conditioned on the prefixes; `read` is `roles/secretmanager.secretAccessor`
conditioned on the prefixes. A condition is
`resource.name.startsWith("projects/<number>/secrets/<prefix>")`, prefixes joined with `||`, titled
`ankka-own` or `ankka-read`, so an identity has at most three bindings however many prefixes it
names. The two custom roles are found or made by the provider in the project. Taking a prefix away
rewrites the binding; an empty list removes the identity from it. The policy is read, changed and
set with its etag, and a conflict is another pass. The project's number comes from
`projects.get`.

**Rationale**: ankka's `secrets.md` gives the exact powers and says a create cannot be conditioned
on a name. No predefined role is "create and nothing else", and `secretmanager.admin` under a
condition would also let a service change who may read its secrets. `secrets.list` is asked of the
project, whose name no condition here matches, so it is refused.

**Bound**: three bindings per service in one policy. Google Cloud's policy size limit puts this at
some hundreds of services; `docs/limitations.md` says so. Verify the figure at implementation.

Removing a member from a binding is an IAM write, not a delete of anything the provider made; the
no-delete rule is about resources (FR-011) and FR-036 asks for exactly this.

## R10. Secret sync

**Decision**: for each `NAME=id`, read `secrets/<id>/versions/latest:access`. A value is written
under `NAME`; a 404, or a latest version that is disabled or destroyed, writes `NAME: null`, which
a JSON merge patch removes. `create` the Secret; on 409 `patch` it. Report
`outputs.entryGeneration` = the parameter. Values live in one local variable from the read to the
write and are never logged; `GoogleError` carries no response body from an `:access` call.

**Rationale**: FR-037 to FR-039. The platform raises `entryGeneration` on every change, so the
request's generation is the trigger and nothing polls Secret Manager. An entry dropped from
`entries` altogether cannot be removed (the provider cannot see the Secret's keys): the platform
keeps an unset entry in `entries` with its versions disabled, which is the case handled. Verify
that against ankka's control plane when it writes the request (list below).

## R11. Wrapping key, and a bucket encrypted with it

**Decision**: `key` is a Cloud KMS key's full resource name, as the installation set
`cloudKmsKey`. A `wrapping-key` request grants `roles/cloudkms.cryptoKeyEncrypterDecrypter` on that
key to the request's identity when it is the one R7 derives for the request's subject; otherwise
`Failed`: `no identity <identity> was made for this subject`. The subject's own identity that does
not exist yet is `Waiting`, on every kind that names one: a service account just made can be
missing from a read for some seconds, and `Failed` would be tried again only after the retry
interval. A bucket whose `kmsKey` is not empty
is made with it as its default key, after Cloud Storage's own service agent for the project
(`projects.serviceAccount.get`) is granted the same role on it.

**The same check on every kind that names an identity**: `bucket-credential` and `secret-access`
also require the request's `identity` to be its subject's own (for a backup bucket with the
contract's words, FR-032). Every request ankka 0.21.0 renders satisfies it; it refuses only a
request written to reach across subjects.

## R12. The pass: observe, decide, perform, report; `Waiting`, `Failed` and trying again

**Decision**: one worker takes a request's name from a queue, reads the request fresh from the API
server, and unless it is another provider's or done (acknowledged at this generation and `Ready` or
`Recovered`, with nothing owed under R6.3) runs: `Executor.observe` (what Google Cloud and the
cluster hold that this kind's decision needs), `Plan.decide` (pure), the actions in order, then
the status with `observedGeneration`. A pass writes the status at most twice: when the decision
makes an identity or a bucket that was observed absent, an acknowledged `Waiting` with the detail
`making <thing>` is written before the first action, and the answer after the last. So a stop
between making a thing and answering leaves a status that says the provider saw it absent, and the
next pass answers `Ready`, not `Recovered`.

**`Recovered` or `Ready`**: a thing found is `Recovered` when the status carries neither the
thing's output (it was never fulfilled here) nor a detail that begins `making ` (the provider
never saw it absent); otherwise `Ready`. A `Waiting` or `Failed` written while a making is
unfinished keeps that prefix: `making <thing>: <what on, or the reason>`.

An action that fails stops the pass:

- unreachable, 429, 5xx, or a 4xx Google documents as "not yet" (a service account just made and
  not yet usable in a policy): `Waiting` with what on, tried again after 2, 4 and 8 seconds and
  then with backoff from five seconds to two minutes. The bound that binds is ankka's suite's:
  the identity, the bucket and the credential `Ready` within 60 seconds of the apply;
- any other refusal: `Failed` with Google Cloud's `error.message`, tried again every
  `ANKKA_GCP_RETRY_INTERVAL` (default `5m`) and on start. A retry that fails with the same detail
  writes nothing;
- the contract's own refusals (another account or location, an unknown kind, a backup's identity)
  are decided before anything is observed in Google Cloud.

A `Waiting` for something another request makes (FR-034: the identity, the bucket) is tried again
on the same backoff. Timers are in memory and rebuilt on start from a list of every request, so a
stop loses nothing.

**Granting a subject's identity on its buckets** happens wherever the second of the two appears:
the bucket's pass grants its own subject's identity when that account exists; the identity's pass
grants on every bucket a fulfilled `bucket` request of the same subject names (read from the
cluster); the credential's pass grants on each bucket it names. So a service with no key
(`objectStorageCredential: false`) is still granted, whichever of its two requests is answered
first, and nothing waits. The bucket's pass takes the identity as there when Google Cloud returns
it or when the subject's `identity` request in the cluster is `Ready` or `Recovered`, so a read
that lags the account's creation does not lose the grant.

**"Another account or location"**: judged before "done" and before anything is observed, for every
request whose status has ever said `Ready` or `Recovered`. A status's `account` and `location`
are set at that first answer and carried forward on every later write, so the `Failed` written
here keeps where the thing was made: every retry, and a restart, judges the request moved again
in the same words, and nothing is observed or made in the other account. The account is compared for every kind: a status whose `account` is not the
settings' is `Failed` with the contract's words. The location is compared for a `bucket` only,
the one kind that is made somewhere: a status whose `location` is not the request's (or the
settings' when the request names none), or a bucket found whose location is not the one asked.
An administrator who changes the installation's default location therefore fails no identity,
credential, secret or key request. A request has no account field, so "asks for another account"
can only be the provider's settings naming another.

## R13. Testing: one set of features, two worlds, plus the grant under k3s

**Decision**: `Steps` binds every step of `features/fulfilment/` once, against a `World` with two
implementations. `OfflineWorld` wires the real `Plan` and `Executor` to `FakeGoogleCloud` and
`FakeCluster` and runs in `sbt test`. `CloudWorld`, chosen by `-Dankka.gcp.external=<kubeconfig>`,
writes `CloudResource`s by hand on a cluster running the provider and checks outcomes in Google
Cloud itself with the runner's own credentials: it signs S3 requests with the credential it reads
from the Secret (the runner is a cluster administrator; the provider is not), and acts as a
service's identity by impersonation. `FakeGoogleCloud` enforces what the real one does where a
rule depends on it: IAM conditions on a name, the ten-key limit, a key inactive is refused, a name
held by another project, a location it does not know. `GherkinSuite` comes from `ankka-testkit`
0.21.0, test scope, from `maven.ankka.cloud`.

`ProviderClusterSuite` starts k3s, installs the vendored CRD and component, mints a client from
the `ankka-cloud-provider` ServiceAccount and runs the provider on it with `FakeGoogleCloud`: the
grant suffices for every kind, a Secret `get` is refused, the dry-run probe answers 409 for a
Secret that is there, and a status write does not raise the generation.

Scenarios that only a real cloud can show (a stop between two steps of the real process, the real
passage of an hour's grace) run offline with a clock the suite moves, and nightly with the grace
set to two minutes.

**Alternatives**: a Google Cloud emulator (none covers IAM conditions or HMAC keys faithfully);
only pure suites offline (leaves the executor and the fresh-read rule unproven before the nightly).

## R14. The nightly run

**Decision**: `.github/workflows/nightly.yml`, on a schedule and `workflow_dispatch`, never on a
pull request, `concurrency: nightly` without cancelling. It signs in with
`google-github-actions/auth` by Workload Identity Federation as the identity the repository's
variables name; then: fail if any variable's value appears in the tree; sweep; build the image and
push it to the test account's Artifact Registry; make a zonal Standard cluster with Workload
Identity; apply ankka's CRDs and `cloud-provider` component from a checkout of ankka at
`v<V.ankka>`, with the settings patched for the test account and a two-minute grace, and this
repository's component with the image and the annotation; run ankka's suite
(`sbt -Dankka.cloud.external=… 'controlPlane/testOnly *CloudProviderClusterFeatures'` in ankka's
checkout); run this repository's `FulfilmentCloudFeatures`; and always remove the cluster. Details
and the variables are in `contracts/nightly.md`.

The sweep (`scripts/nightly/sweep.sh`, `gcloud`) removes, under the workflow's identity: clusters
labelled `ankka-nightly`; buckets labelled `ankka-managed-by=ankka-gcp` and their objects;
service accounts whose id starts `ak-` and whose description starts `ankka-gcp ` (their HMAC keys
go with them); secrets labelled by the suite; the members of those accounts in the project's and
the test key's IAM policies; images older than a week. It touches nothing without one of those
marks, and refuses to run at all in a project that is not `NIGHTLY_ACCOUNT` or lacks the label
`ankka-nightly=true`. A step beside it (`roles-check.sh`) holds the README's roles to the
permissions `RolesSuite` assumes.

**What the test account must hold before the first run** (made once by an administrator, described
in `docs/nightly.md`, named only by variables): the Workload Identity pool and provider admitting
this repository's `main` and dispatches; the workflow's identity and its roles; the provider's
Google service account with the README's roles; an Artifact Registry repository; a KMS key ring
and key (a key cannot be deleted, so it is made once); the project's label `ankka-nightly=true`.

**Unknown, and the first task of the story**: ankka says it "only exercises the mode by hand". What
its suite needs of an external cluster beyond the CRDs and the component (the PKI stack the k3s
path installs, a gateway, image pulls for `pause`) is found by running it by hand first. Anything
it needs changed in ankka is an entry in `notes/ankka-requests.md` and a question to the person,
never a patch to ankka's suite in the workflow.

## R15. Release and install

**Decision**: `release.yml` on a `v*` tag refuses a dirty tree or a version that is not the tag's,
builds with sbt-native-packager (`eclipse-temurin:21-jre`, amd64 and arm64 by buildx as ankka's
`ANKKA_IMAGE_PLATFORMS`), pushes `ghcr.io/ankka-cloud/ankka-gcp:<version>`, checks the package is
publicly pullable, renders the test overlay, keeps the Deployment and the annotated ServiceAccount
with that image as `ankka-gcp-<version>.yaml` (`scripts/release-file.sh`) and attaches it to the
GitHub release. The component in the tree names
`ankka-gcp:0.0.0`; an overlay sets `images` as ankka's cloud overlay does for ankka's own. The
version is sbt-dynver's and reaches the process through sbt-buildinfo as `providerVersion`
`ankka-gcp <version>`.

The component is a kustomize `Component`: a `Deployment` (one replica, `Recreate`, the component's
ServiceAccount, `envFrom` the `ankka-cloud` ConfigMap, probes on `/ready` and `/live`, non-root,
read-only root filesystem) and a patch annotating ServiceAccount `ankka-cloud-provider` with
`iam.gke.io/gcp-service-account: SET`, which the administrator's overlay replaces.

**First publish**: a new package on ghcr.io is private until made public by hand once; the release
job says so and fails, as ankka's does.

## R16. The README's roles

**Decision**: predefined roles on the installation's project, one `gcloud` line each
(`contracts/install.md` has the table): Storage Admin, Storage HMAC Key Admin, Service Account
Admin, Project IAM Admin, Role Administrator, Secret Manager Secret Accessor conditioned on the
`p_` prefix, and Cloud KMS Admin on the one wrapping key. The README says they are
owner-equivalent and broader than the calls made. `RolesSuite` holds the list to the code: every
call `RestGoogleCloud` makes names its permission, and each must be in a role the README's table
lists (from a table of role contents kept in test resources, checked against Google Cloud by a
step of the nightly run).

## R17. What is asked of ankka, not done here

`notes/ankka-requests.md`, in the form satisfactory's has: publish `ankka-crd`; may ending a
credential delete it, given the ten-key limit; `region` is `auto` on one page and the location on
another; a provider that probes mints nothing on a conflict, and reports no time then; a new HMAC
key can take a minute to work and a deactivated one three to stop, so "in place" and "ended" are
not instants; seeding the account from a Secret needs a read no provider has; a credential made
and never written is ended with the next rotation's grace, not "at the next pass", when one is
already in place or when the Secret was found already there (it works until then and counts
toward the ten); a `Failed` or `Waiting` request is looked at again at a generation already
acknowledged, and a `Ready` one is answered `Failed` at its generation when the settings name
another account, where the contract says such a request "is done"; an `identity` named by a
`bucket-credential` or `secret-access` request must be its subject's own; one `bucket-credential`
request per identity; `public` on a backup bucket is `Failed`; `secrets.md` says a service reaches
Secret Manager with no Google service account, and this provider makes one per subject;
`secrets.md` says the provider reports whether the access log is on, and the contract has no
place for it; whatever R14's unknown turns up.

## R18. Documentation

**Decision**: the README is the install guide (roles, steps, what power it holds, what an
administrator does by hand: removing ended credentials, cleaning an account). `docs/limitations.md`
is the honest list. `docs/nightly.md` says how a test account is prepared, with no account named.
No docs site and no marketplace skill in this spec. `CLAUDE.md` gains the commands and the traps
this build finds.

## Verify at implementation

1. `create` with `dryRun=All` answers 409 for a Secret that exists, under a grant of `create` only
   (`ProviderClusterSuite`). If it does not, R6.1 falls back to make-then-offer, which the model
   shows is still safe, and the limitations page says a re-applied service spends a key.
2. `ankka-testkit` 0.21.0 resolves from `maven.ankka.cloud` in test scope and brings nothing with a
   BSL licence.
3. The ten-key limit's error (status and reason) from `hmacKeys.create`, and whether inactive keys
   count (the documentation says only deleted ones do not).
4. `versions/latest:access` on a secret whose latest version is disabled: the status returned.
5. A service account just created named in `setIamPolicy`: the error while it is not yet visible.
6. The policy size bound of R9, and whether one binding may hold a condition of several `||` terms
   of this length.
7. The CORS rule's methods and headers: ankka's Garage rule is `GET, PUT, HEAD`, any header,
   `ETag` exposed, 3600 seconds; the same is set on Cloud Storage. Check against
   `GcsCompatibilitySuite`'s expectations.
8. What `CloudProviderClusterFeatures` needs of an external cluster (R14's unknown).
9. Whether ankka's zero-trust policies deny the provider's namespace egress to Google's APIs and
   the metadata server.
10. Current versions of `google-auth-library-oauth2-http`, sbt-native-packager, sbt-dynver and
    sbt-buildinfo, and the actions the workflows use, at the time of the build.
11. Deleting a service account in the sweep: whether its HMAC keys go with it, and whether an
    account and a bucket of the same name can be made again the next night. The sweep makes each
    key inactive and deletes it before the account either way.
12. Organisation policies that refuse a public bucket: `storage.publicAccessPrevention` and
    domain-restricted sharing (`iam.allowedPolicyMemberDomains`), which also refuses `allUsers`.

## Found during implementation

- **The definition is a symbolic link in ankka's operator resources** (T004): `git show` at that path
  prints the link's target. `contract-sync.sh` follows it.
- **Verify 2, the testkit** (T002): `ankka-testkit` 0.21.0 resolves from `maven.ankka.cloud` in test
  scope. 220 jars on the test classpath, none of Akka's and none under a BSL licence. `grpc-api` is
  there through `google-auth-library`'s tracing dependency; nothing calls it.
- **Verify 10, versions** (T001, T002): sbt-native-packager 1.13.0, sbt-dynver 5.2.0, sbt-buildinfo
  0.14.0, google-auth-library-oauth2-http 1.61.0.
- **Verify 1, the dry-run probe** (T040): holds. Under ankka's grant, on k3s v1.35.1, a `create` with
  `dryRun=All` answers 409 for a Secret that is there and makes none when it is not.
- **What ankka's suite needs of an external cluster** (T072, verify 8): ankka's definitions
  (`kustomization/components/crd`), and the authorities its operator asks for every service's
  certificates: cert-manager, trust-manager and the `pki` component's two files. cert-manager must be
  the plain release at ankka's pin: ankka's own component turns on the Gateway API, and cert-manager
  does not start without that interface's definitions. No gateway and no database. `pause:3.9` is
  pulled from `registry.k8s.io`. `scripts/nightly/platform.sh` installs exactly this.
- **ankka's suite passes against this provider in external mode** (T072, 2026-12-19): on k3s, over the
  stand-in for Google Cloud (`ankka.gcp.tools.Rehearsal`), at ankka v0.21.0: 12 run, none failed; 10
  of them stop at a step that reads the scripted provider's records and are reported skipped, as the
  suite is written. Nothing in ankka needs changing.
- **fabric8 reads before it patches with a text** (T046): `patch(context, json)` does a `get`, which
  the grant refuses (403). The object form sends the patch alone.
- **A public bucket can be listed by anyone** (T018): the contract's `roles/storage.objectViewer`
  holds `storage.objects.list`, so the scenario's "or list it" could never be true. Decided by the
  person, 2026-12-19: the contract's role stays, the step says "cannot write to the bucket", the
  limitation is documented and ankka is asked for `roles/storage.legacyObjectReader`.
- **Role contents** (T064): read from Google's role reference on 2026-12-19. Every permission the
  provider's calls need is in a role `contracts/install.md` lists; `roles/storage.admin` holds no
  `hmacKeys` permission, so `roles/storage.hmacKeyAdmin` is needed beside it.
- **Settled against a real project, 2026-12-19** (T080):
  - *Verify 3*: at the limit `hmacKeys.create` answers 400, reason `invalid`, "Service account HMAC key
    limit reached". Deactivated keys count toward the ten.
  - *Verify 4*: `versions/latest:access` answers 400 `FAILED_PRECONDITION` for a latest version that is
    disabled and for one that is destroyed.
  - *Verify 5*: a policy that names a service account made a moment ago is refused with "Service account
    … does not exist", and IAM's own read of the account can answer 404 for some seconds after it
    shows it once. Cloud Storage lags behind IAM: `hmacKeys.list` and `.create` answer 404 "Service
    Account … not found" for an account IAM already shows. The design had not foreseen the list.
  - *Verify 7*: a preflight from the admitted origin asking to send `content-type` and `x-amz-date` is
    answered, and one from another origin is not.
  - *Verify 9*: the provider reaches Google's interfaces and the metadata server from
    `ankka-cloud-provider` with ankka's component as shipped.
  - *Verify 11*: the sweep ends and deletes credentials, then accounts, then buckets' remains, and the
    same names are made again by the next run with no trouble.
  - *Verify 6 and 12* stay as documented by Google and stated in `docs/limitations.md` and the README:
    neither the policy's bound nor an organisation's policies were reached.
- **A thing there before but not yet shown** (T072): an account deleted from the cluster's requests and
  asked for again within seconds could be seen absent, acknowledged as being made, and then refused as
  existing, so that it ended `Ready`. Seen absent and refused as existing in one pass, it was there
  before: the acknowledgement is taken back and the next pass says `Recovered`.
- **The sweep's label** is `ankka-nightly`, the person's decision, 2026-12-19.
- **What the review found** (2026-12-19), each held by a test now: an outage during a restart took
  credentials long in place from `Ready` to `Waiting`, and ankka holds a service back for that; a
  provider whose first watch failed stayed up doing nothing; and a Secret that refuses to be written
  spent an identity's ten credentials in five minutes. The contract page gained three rules with the
  person's agreement.
- **`workflow_dispatch` is offered only for a workflow on the default branch**, so `nightly.yml`
  cannot be started from this branch (T078) until it has merged once; its steps are scripts, run by
  hand meanwhile.
- **Google's documented bounds** (verify 4, 6, 7; 2026-12-19): at most 12 logical operators in a
  condition, so at most 13 prefixes in an `own` or a `read`; 20 bindings of one role to one principal
  under different conditions; 1,500 principals in a policy, each appearance counted, so about 500
  services with secret access in one project. Soft delete is 0 or at least 3 days. A wildcard in a
  CORS `responseHeader` is not documented, so the headers a browser's S3 client sends are named
  beside it. What `versions/latest:access` answers for a disabled version is not documented either.
- **The credential model is searched exhaustively** (T006): `asPlanned` and `withoutProbe` hold in
  every reachable state at their bounds (TLC), not only in simulation.

- **The base image carries private keys**: GnuTLS compiles its published self-test keys into
  `libgnutls`. The install scenario therefore looks for a Google key file in the whole image, and for
  any private key in what this repository adds to it.

## Measurements

From whole nights run by hand against a real project, 2026-12-19: the workflow's steps in its order,
from a maintainer's machine, since GitHub starts a workflow by hand only once it is on `main`.

| What | Measured | Held to |
|---|---|---|
| ankka's suite, external mode, real Google Cloud | 12 run, 0 failed, 10 stopped at the scripted provider's records; 1 min 50 s | SC-001 |
| this repository's fulfilment scenarios | 62 run, 0 failed, 2 rows left to the offline suite; 22 min, most of it real rotation graces | SC-001 |
| one service, applied to every request `Ready` | 6 to 14 s; 14 s when Google Cloud had not yet shown the account | ankka's 60 s; SC-002's two minutes |
| an ended credential refused by its bucket | within 15 s of the provider ending it, which is a minute after the grace | SC-003's five minutes |
| a new credential works | at once, or within 3 s | 90 s |
| a ServiceAccount may act as its new identity | 58 to 75 s | 7 min |
| a changed entry in the cluster's Secret | the answer within 1.5 s of the request | SC-008's minute |
| from a bare cluster to the provider ready, by `install.sh` | 54 s, cert-manager and the rest of ankka's needs included | SC-007's thirty minutes |
| a project prepared by `prepare.sh` | about 3 min | |
| the cluster | 4 min 35 s to make, 5 min 15 s to remove, 30 min in all for a whole night | |
| the sweep after a full night | 23 things in 23 s, eight at once (286 in 13 min, one at a time) | SC-010 |

**The cost** (SC-010), an estimate from those times and not a bill: two spot `e2-standard-2` nodes and
the cluster's fee for about half an hour are some ten pence a night, so a few pounds a month, against a
budget alert of fifty.

**Two faults only the real cloud showed**, both in how long Google Cloud takes to show a new service
account, and both now held by offline tests: the conflict read as this request's own making, and Cloud
Storage's 404 for an account IAM already shows. The second failed ankka's own "deleted and applied
again" scenario on one night in three.

## Design finished

2026-12-19: the person proceeded with 2 findings above LOW, after the third round of analyze:

- MEDIUM: FR-004 said every fulfilment carries the cloud account and location, against the rule
  that they are set from the first `Ready` or `Recovered` (spec.md FR-004, tasks.md T022).
- MEDIUM: contracts/nightly.md described deleting the provider's pod mid-suite, which no task
  built, and did not say how the cloud suite restarts the provider (contracts/nightly.md, T071).

The remediation analyze gave for each was applied in the same commit, with eight of the round's
ten LOW ones; those edits were not analysed again. Left as they are: the title of
`rotation.feature`'s "a storage credential made and never written is ended at the next pass"
(its steps are right; changing a title is a scenario change) and the state diagram in
data-model.md, whose paragraph below it states the rule.
