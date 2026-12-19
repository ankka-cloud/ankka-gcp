---

description: "Task list for spec 001: fulfil an installation's cloud requests on Google Cloud"
---

# Tasks: Fulfil an installation's cloud requests on Google Cloud

**Input**: Design documents from `/specs/001-fulfil-cloud-requests/`

**Prerequisites**: plan.md, spec.md, research.md (R-numbers), data-model.md, contracts/

**Tests**: included. The spec's scenarios live in `features/` and every one is bound to steps; the
repository's principle "could this check pass while the thing it checks is false?" applies to each
test task: once the behaviour is built, break it once and watch the test go red before moving on.

**Organization**: by user story. `P` in the source paths below is
`provider/src/main/scala/ankka/gcp` and `T` is `provider/src/test/scala/ankka/gcp`.

## Format: `[ID] [P?] [Story] Description`

- **[P]**: can run in parallel (different files, no dependency on an unfinished task)
- **[Story]**: the user story the task belongs to

## Rules that hold for every task

- The contract is ankka's. A task that seems to need a parameter, output, status field or grant
  the contract lacks stops, and writes the need in `notes/ankka-requests.md`.
- No port method deletes. No code reads or lists a Secret. No key file anywhere.
- `plan/` imports nothing from `google/`, `cluster/` or `exec/`.
- Nothing installation-specific in the tree: test values are `acme-test`, `europe-west2`, `shop`.
- Anything found that the plan did not foresee goes under "Found during implementation" in
  research.md; a trap that cost time goes in `CLAUDE.md`, dated.

---

## Phase 1: Setup

**Purpose**: the build, the vendored contract and the tools every later task uses.

- [X] T001 Add sbt-native-packager, sbt-dynver and sbt-buildinfo to `project/plugins.sbt`, at the versions current when built (research, verify 10)
- [X] T002 Add to `project/Dependencies.scala` fabric8 `kubernetes-client` 7.9.0 (the version ankka `v<V.ankka>` pins), `google-auth-library-oauth2-http`, logback, testcontainers k3s (Test) and `cloud.ankka` `ankka-testkit` at `V.ankka` (Test), and to `build.sbt` the resolver `https://maven.ankka.cloud` and the `provider` module's dependencies; confirm the test classpath resolves and carries no BSL-licensed artifact (research, verify 2), recording the result in research.md
- [X] T003 In `build.sbt` enable `JavaAppPackaging`, `DockerPlugin` and `BuildInfoPlugin` on `provider`: `Compile / mainClass := Some("ankka.gcp.Main")`, base image `eclipse-temurin:21-jre`, `dockerRepository` from `DOCKER_REPOSITORY`, platforms from `ANKKA_IMAGE_PLATFORMS`, the OCI labels and `Docker / version` as ankka's `dockerSettings`, package name `ankka-gcp`, and buildinfo exposing `version` in package `ankka.gcp`
- [X] T004 [P] Write `scripts/contract-sync.sh`: with no argument copy `operator/src/main/resources/ankka/crd/cloudresource.yaml` and `kustomization/components/cloud-provider/{kustomization,namespace,rbac,settings}.yaml` (into `contract/cloud-provider/`) from a checkout of ankka at tag `v<V.ankka>` (path in `$ANKKA_CHECKOUT`, default `../ankka`, read with `git show <tag>:<path>`) into `contract/` and write `contract/SOURCE` with the tag and each file's sha256; with `--check` fail when a file's digest is not `SOURCE`'s or `SOURCE`'s tag is not `V.ankka` in `project/Dependencies.scala`, and, when `$ANKKA_CHECKOUT` is set (required when `CI` is set), when a vendored file is not byte for byte `git show v<tag>:<path>`
- [X] T005 Run `scripts/contract-sync.sh` and commit `contract/`; add the `contract/` files to the test classpath of `provider` in `build.sbt` (`Test / unmanagedResourceDirectories`)
- [X] T006 [P] Copy ankka's `models/check.py` at `v<V.ankka>` to `models/check.py` (adjust nothing but the repository root), add `models/node_modules` and `models/_apalache-out` to `.gitignore`, add a `models` recipe to `Justfile` (`python3 models/check.py`), and make `just models` pass for `models/credential/credential.qnt` as its header says (two instances violate, two hold)
- [X] T007 [P] Add `logback.xml` to `provider/src/main/resources` (one line per event to stdout) and `logback-test.xml` to `provider/src/test/resources`
- [X] T008 Extend `.github/workflows/ci.yml`: run `scripts/contract-sync.sh --check` against a checkout of `ankka-cloud/ankka` at `v<V.ankka>`, `just check`, `python3 models/check.py` (Node and JDK set up, `npm ci --prefix models`) and `sbt scalafmtCheckAll scalafmtSbtCheck compile test`, keeping the job name `build`
- [X] T009 [P] Create `notes/ankka-requests.md` with every entry of research R17 (the differences from ankka's pages included: a credential never written ended with the next grace, `Failed` and `Waiting` looked at again, an identity must be its subject's own, one credential request per identity, `public` on a backup bucket, a Google service account per subject, the access log's report), each: what is asked, why, what this repository does meanwhile

---

## Phase 2: Foundational

**Purpose**: the types, the ports, the fakes, the pass and the test worlds. No kind can be built
before this phase is done.

- [X] T010 [P] Write `P/contract/CloudRequest.scala`: `CloudRequest`, `Spec`, `Subject`, `Status`, `Kind` (six and `Unknown`), `Phase`, and a codec to and from fabric8's `GenericKubernetesResource` for group `ankka.cloud`, version `v1alpha1`, plural `cloudresources`, per data-model.md
- [X] T011 [P] Write `T/contract/ContractShapeSuite.scala`: parse `contract/cloudresource.yaml` and fail when a spec or status field, a kind or a phase of the schema is missing from the types of T010 or the types have one the schema lacks; round-trip the example resource of ankka's `cloud-provider.md` through the codec
- [X] T012 [P] Write `P/Settings.scala`: read `ANKKA_CLOUD_PROVIDER`, `_ACCOUNT`, `_LOCATION`, `_KMS_KEY`, `_ROTATION_GRACE` and `ANKKA_GCP_RETRY_INTERVAL` from a `String => Option[String]`, returning the settings or the refusals of contracts/install.md "Starting", including `GOOGLE_APPLICATION_CREDENTIALS` set; a duration is parsed in the grammar of ankka's `CloudSettings.read` at `v<V.ankka>` (`30s`, `2m`, `1h`; read that function and take the same forms); with `T/SettingsSuite.scala` covering every row and `1h`, `2m`, `30s` and a refused `PT1H`
- [X] T013 [P] Write `P/names/BucketNames.scala` (a service's bucket, a named bucket, a backup bucket, an empty prefix) and `T/names/BucketNamesSuite.scala` holding it to every row of contracts/names.md, to `acme-shop-reports-ae7cc739`, to the 63-character bound with shortening order, and to "no service's bucket can be a backup bucket's name" by generated cases
- [X] T014 [P] Write `P/names/IdentityNames.scala` (the service account id for a service's and a project's subject, the email, the description, the Workload Identity member) and `T/names/IdentityNamesSuite.scala`: thirty characters, no part ending in a hyphen, the two pairs of `identity.feature`'s outline differ, and the same subject always gives the same id
- [X] T015 [P] Write `P/names/Locations.scala` and `P/names/Roles.scala` (every role and custom role id and permission list of contracts/names.md and research R9, and the condition expression and titles), with `T/names/RoleNamesSuite.scala` for the condition text of one and of several prefixes
- [X] T016 Write `P/google/GoogleCloud.scala`: the port, one method per call of contracts/fulfilment.md "The calls, all of them", each returning `Either[GoogleError, A]`; and `P/google/GoogleError.scala` classifying a failure as `NotFound`, `AlreadyExists`, `Refused(message)`, `NotYet(what)` or `Unavailable(what)`, never carrying a response body of a `versions.access` call
- [X] T017 Write `P/cluster/Cluster.scala`: the port: `request(namespace, name)` read fresh, `requests()` listing every `CloudResource`, `writeStatus(request, status)`, `secretThere(namespace, name)` (a `create` with `dryRun=All`), `createSecret` returning `Created` or `Exists`, `patchSecret` taking entries with `None` for an entry to remove; nothing that gets, lists or deletes a Secret
- [X] T018 [P] Write `T/fake/FakeGoogleCloud.scala` implementing the port in memory: buckets with settings, labels, IAM and the project number of their owner (so a name can be "held outside"); service accounts with policies; HMAC keys with `timeCreated` from an injected clock, state, and the ten-key limit counting inactive keys; the project's IAM policy with etags and conditions; custom roles; secrets with versions and states; one KMS key with a policy; unknown locations refused; scripted trouble (`unreachable`, `overloaded`, `quota`, `lacksRole(permission)`); a record of every call with its permission; and `as(identity)` evaluating whether an identity may do a thing by the policies held, IAM conditions included
- [X] T019 [P] Write `T/fake/FakeGoogleCloudSuite.scala`: the fake refuses what the real one does (an inactive key, the eleventh key, a secret outside a condition's prefix, `secrets.list` under a conditioned binding, an unsigned read of a non-public bucket), so no later suite passes on a fake that allows everything
- [X] T020 [P] Write `T/fake/FakeCluster.scala` implementing the port in memory: requests with generations that rise on a spec change and not on a status write, Secrets the fake holds but exposes only to the test, a record of every call, and a hook to deliver a stale copy of a request
- [X] T021 Write `P/plan/Observed.scala`, `P/plan/Action.scala` and `P/plan/Plan.scala` per data-model.md: `Decision(actions, report, again)` and `Plan.decide(request, settings, observed, now)` dispatching on kind to a per-kind plan, with every kind answering `Failed` "not implemented" for now so each story replaces one
- [X] T022 Write `P/plan/Answering.scala`: the rules every kind shares (contracts/fulfilment.md "Every kind"): another provider's request; moved (judged before done: the account for every kind, the location for a `bucket` only, research R12); done at this generation; unknown kind; the base status (version on every write; `account` and `location` only from the first `Ready` or `Recovered`, absent before it, so a first `Waiting` or `Failed` carries no `account` and is not judged moved when the settings' account changes); `recovered` kept once true; `credentialGeneration`, `credentialReportedAt`, `recovered` and `outputs` carried forward on every `Waiting` and `Failed`; `Recovered` or `Ready` for a thing found (R12: neither its output in the status nor a detail beginning `making `), and the `making <thing>` prefix kept; a parameter missing or malformed; an identity that is not the one derived for the subject (`Failed`) and the subject's own not there yet (`Waiting`); with `T/plan/AnsweringSuite.scala` covering each, including a changed default location failing no identity, credential, secret or key request; `account` and `location` set at the first `Ready` or `Recovered` and carried forward on every later write; and a moved request retried after the interval and after a restart is `Failed` in the same words, writes nothing and decides no observation or action
- [X] T023 Write `P/exec/Executor.scala`: `observe(request)` per kind through the ports, `perform(action)` returning its outcome or a `GoogleError`, and `pass(namespace, name)`: fresh read, moved and skip rules, observe, decide, the `Acknowledge` write (`Waiting`, `making <thing>`) before the first action when the decision makes an identity or bucket observed absent, perform in order, the answer's status write; a `Refused` becomes `Failed` with the message, `NotYet`/`Unavailable` become `Waiting` with what on, and a `Failed` retried with the same detail writes nothing (research R12)
- [X] T024 Write `P/Provider.scala`: a shared informer on `cloudresources` in every namespace feeding one worker's queue (add and update enqueue the name; delete does nothing), in-memory timers for `again` (for `Waiting` 2, 4 and 8 s, then backoff 5 s to 2 min; the retry interval for `Failed`; a grace's end plus the one-minute margin), rebuilt from `Cluster.requests()` on start; and `P/cluster/Fabric8Cluster.scala` implementing the port with fabric8 (`editStatus`, `create`, dry-run `create`, JSON merge `patch`)
- [X] T025 [P] Write `P/Health.scala`: `/live` and `/ready` on the JDK's `com.sun.net.httpserver` at port 8080, ready once the informer has synced; and `P/Main.scala`: settings or exit 1 with the refusal, ports, `Provider`, `Health`, a shutdown hook
- [X] T026 Write `T/features/World.scala` (what steps need: write, change and delete a request; read its fulfilment; read a Secret as the test; act as an identity; sign with a credential; read anonymously; move the clock or wait; stop and start the provider; script trouble), `T/features/OfflineWorld.scala` (the real `Plan`, `Executor` and `Provider` loop driven synchronously over `FakeGoogleCloud`, `FakeCluster` and a clock the suite moves) and `T/features/Steps.scala` with the Background steps shared by every feature in `features/fulfilment/`
- [X] T027 Write `T/features/FulfilmentFeatures.scala`: `GherkinSuite("../features/fulfilment")` over `OfflineWorld`, with `ranElsewhere` naming, for each scenario not yet bound, the task that binds it, so the suite is green from this task on and the map shrinks to empty by T060
- [X] T028 Write `T/install/NoDeleteSuite.scala` and `T/plan/PurityTest.scala`: fail on an HTTP `DELETE` or a `.delete(` in `P/google` or `P/cluster`, on `secrets()` followed by `get`, `list` or `watch` in main sources, and on an import of `ankka.gcp.google`, `ankka.gcp.cluster` or `ankka.gcp.exec` in `P/plan` or `P/names`

**Checkpoint**: `sbt test` green; a request of any kind is acknowledged and answered "not implemented".

---

## Phase 3: User Story 1 - A service is given its bucket in Google Cloud Storage (Priority: P1) 🎯 MVP

**Goal**: the identity, the bucket and a storage credential offered once, with every rule of answering.

**Independent Test**: `sbt 'provider/testOnly *FulfilmentFeatures'` with `answering`, `identity`, `bucket` and `bucket-credential` bound and green; `ProviderClusterSuite` green under the shipped grant.

### Tests for User Story 1

- [X] T029 [P] [US1] Write `T/plan/IdentityPlanSuite.scala`: absent makes and binds; present with the same subject's description is `Recovered` when the status carries neither `identity` nor a detail beginning `making ` (no status, or a `Waiting` or `Failed` written before anything was seen absent) and `Ready` otherwise; another subject's description is `Failed`; absent with no status decides `Acknowledge` first, and found with a status whose detail begins `making ` is `Ready`, not `Recovered`; the binding is added only when missing; a fulfilled bucket of the same subject not yet granted is granted; outputs `identity` and `serviceAccountAnnotations`
- [X] T030 [P] [US1] Write `T/plan/BucketPlanSuite.scala`: absent makes with every setting of contracts/fulfilment.md `bucket` step 3; ours patches only what differs; a different location on a bucket found is `Failed` moved; held outside is `Failed` naming the bucket and grants nothing; not public enforces public access prevention and removes `allUsers`; the subject's identity is granted when it exists (in Google Cloud, or by its `identity` request being `Ready` or `Recovered` though Google Cloud's read lags) and not otherwise; absent with no status decides `Acknowledge` first and found after it is `Ready`; outputs `bucket`, `endpoint`, `region`
- [X] T031 [P] [US1] Write `T/plan/CredentialPlanSuite.scala` for the first three rows of the table in contracts/fulfilment.md `bucket-credential`, keyed on `status.credentialGeneration`: probe found, offered and taken (the other active keys ended), offer refused (only the key just made ended, the others untouched); `Waiting` for an identity or bucket not there, and a request first answered `Waiting` and then fulfilled is an offer, never a patch; `Failed` for a bucket not made for the subject and for an identity not the subject's; no report time when the Secret was there
- [X] T032 [US1] Bind in `T/features/Steps.scala` the steps of `features/fulfilment/answering.feature`, `identity.feature`, `bucket.feature` and `bucket-credential.feature`, and remove those scenarios from `ranElsewhere` in `T/features/FulfilmentFeatures.scala` as each story task below makes them pass

### Implementation for User Story 1

- [X] T033 [P] [US1] Write `P/plan/IdentityPlan.scala` per contracts/fulfilment.md `identity` and research R7
- [X] T034 [P] [US1] Write `P/plan/BucketPlan.scala` for a service's unnamed, non-public bucket per contracts/fulfilment.md `bucket` (steps 2, 3, 5, 6; `kmsKey` and `public` are US5 and US3), with the labels of data-model.md
- [X] T035 [US1] Write `P/plan/CredentialPlan.scala` for a request with no credential generation in its status (research R6.1), whether or not it has a status: the probe, the offer as `IssueCredential(Offer(endOnCreated))` naming every other active key, the one-request-per-identity check with its holder rule (R6.6) and the checks on the bucket's labels and the identity
- [X] T036 [US1] Implement in `P/exec/Executor.scala` the observations and actions US1 needs: `MakeIdentity`, `BindServiceAccount`, `MakeBucket`, `ChangeBucket`, `GrantOnBucket`, `RevokeOnBucket`, `Acknowledge`, `IssueCredential(Offer(endOnCreated))` (make the key, `createSecret` with `ANKKA_S3_ACCESS_KEY` and `ANKKA_S3_SECRET_KEY` and the managed-by label; on `Created` make `endOnCreated` inactive; on `Exists` make only the key just made inactive), `EndCredentials`; the key's secret held in one local value and never logged
- [X] T037 [US1] Write `P/google/RestGoogleCloud.scala` for the Cloud Storage, IAM service account and Resource Manager `projects.get` calls: `java.net.http`, a token from Application Default Credentials, JSON with jackson, each call declaring the permission it needs (read by `RolesSuite`, T064), errors mapped to `GoogleError` with the `NotYet` cases of research verify 5
- [X] T038 [US1] Make every scenario of `answering.feature` pass in `FulfilmentFeatures`: the cloud account row of the moved outline by restarting `OfflineWorld`'s provider with settings naming `acme-other`, and for both rows moving the clock past the retry interval and asserting the answer unchanged and nothing made in the other account or location; the stale-copy scenario through `FakeCluster`'s hook, the stop-between-steps outline by stopping `OfflineWorld`'s provider after each named step, the retry scenario by moving the clock past the retry interval, the trouble outline through `FakeGoogleCloud`'s scripted trouble
- [X] T039 [US1] Make `identity.feature`, `bucket.feature` and `bucket-credential.feature` pass in `FulfilmentFeatures`, including "the cloud provider never reads a secret" from `FakeCluster`'s call record and "a secret written while the storage credential is being made is left alone" through a `FakeCluster` hook that writes the Secret between the probe and the create
- [X] T040 [US1] Write `T/cluster/ProviderClusterSuite.scala` (k3s by testcontainers, disabled by `-Dankka.cluster.tests=off`): apply `contract/cloudresource.yaml` and `contract/cloud-provider/{namespace,rbac}.yaml`, mint a token for ServiceAccount `ankka-cloud-provider`, run `Provider` on a `Fabric8Cluster` built from that token with `FakeGoogleCloud`; assert an identity, bucket and credential request reach `Ready` with the Secret written; the generation does not rise on a status write; a `get` of the Secret with the provider's client is refused by the API server; the dry-run probe answers `Exists` for a Secret that is there and `absent` for one that is not (research verify 1: if it does not, record it under "Found during implementation", switch `CredentialPlan` to make-then-offer as R6 allows and add the limitation)
- [X] T041 [US1] Add to `T/cluster/ProviderClusterSuite.scala`: a service's requests deleted and written again are `Recovered` for the identity and the bucket, the credential's Secret holds the key it held, and no key was made the second time

**Checkpoint**: an installation's bucket path works offline and under the real grant.

---

## Phase 4: User Story 2 - A storage credential is replaced, and the old one is ended (Priority: P2)

**Goal**: rotation, the grace worked out from the status, the limit of ten.

**Independent Test**: `rotation.feature` green in `FulfilmentFeatures`; `just models` green with the model's mirrors recorded.

- [X] T042 [P] [US2] Extend `T/plan/CredentialPlanSuite.scala`: a generation behind makes, patches and reports with the key's `timeCreated`; at the generation and before grace plus one minute nothing is ended and `again` is that moment; after it every active key made before the newest at or before the report time is ended and a key made after it is not; with no report time nothing is ended; a patch that finds no Secret creates it; the limit's refusal is `Failed` with the words of research R6.5, the Secret untouched and the status's credential generation and report time kept; of two requests naming one identity the one with a credential generation in place is the holder, else the older, the other is `Failed` naming it, and the holder's rotation is not refused
- [X] T043 [US2] Extend `P/plan/CredentialPlan.scala` with research R6.2 to R6.5, and `P/exec/Executor.scala` with `IssueCredential(Replace)` (`patchSecret`) and the mapping of Google Cloud's limit error to the limit's refusal (research verify 3)
- [X] T044 [US2] Read `models/credential/credential.qnt` beside the code and correct whichever is wrong where they differ (the model's `report` ends every other key when a first offer is taken; `refused` ends only the one just made); mark the code it stands for with `// model:start` and `// model:end` regions in `P/plan/CredentialPlan.scala` and `P/exec/Executor.scala`, replace the model's `mirrors: nothing yet` line with the regions, and record their digests with `python3 models/check.py --record` after reading the model beside the code
- [X] T045 [US2] Bind the steps of `features/fulfilment/rotation.feature` in `T/features/Steps.scala` and make its seven scenarios pass in `FulfilmentFeatures`: the grace by moving the clock past the rotation grace and the one-minute margin (and not ended one second before it), the restart by stopping and starting `OfflineWorld`'s provider, "kept, not deleted" from `FakeGoogleCloud`'s keys and call record
- [X] T046 [US2] Add to `T/cluster/ProviderClusterSuite.scala`: a raised `credentialGeneration` patches the same Secret, the status carries the new generation and a report time, and the provider restarted before the grace (set to seconds; the one-minute margin still applies, so the case waits just over a minute or injects the clock) still makes the old key inactive

---

## Phase 5: User Story 3 - Named buckets, public buckets, and one credential over several (Priority: P3)

**Goal**: everything else ankka 0.21.0's page says of a bucket.

**Independent Test**: `named-buckets.feature` green in `FulfilmentFeatures`.

- [X] T047 [P] [US3] Extend `T/plan/BucketPlanSuite.scala`: a `name` uses the named-bucket rule; `public` sets public access prevention `inherited`, grants `allUsers` `roles/storage.objectViewer` and answers `publicUrl`; public then not public removes the grant, enforces prevention and drops `publicUrl`; `public` on a backup bucket is `Failed` naming `public`
- [X] T048 [P] [US3] Extend `T/plan/CredentialPlanSuite.scala`: `buckets` grants on each; `bucket` and `buckets` together is `Failed`; a bucket added at the same generation is granted with no key made and no Secret write; a bucket of another subject among several is `Failed`
- [X] T049 [US3] Extend `P/plan/BucketPlan.scala` and `P/plan/CredentialPlan.scala` for T047 and T048
- [X] T050 [US3] Bind the steps of `features/fulfilment/named-buckets.feature` in `T/features/Steps.scala` (an anonymous read through `World`) and make its five scenarios pass in `FulfilmentFeatures`

---

## Phase 6: User Story 4 - A service reaches its secrets, and a project's secrets are kept in step (Priority: P4)

**Goal**: `secret-access` and `secret-sync`.

**Independent Test**: `secret-access.feature` and `secret-sync.feature` green in `FulfilmentFeatures`.

- [X] T051 [P] [US4] Write `T/plan/SecretAccessPlanSuite.scala`: the two custom roles made when absent and left when present; `own` sets the creator binding with no condition and the owner binding with the `ankka-own` condition; `read` sets the accessor binding with `ankka-read`; several prefixes are one binding joined with `||`; an empty list removes the identity from that binding and leaves other identities' bindings byte for byte; an identity that is not the one derived for the subject is `Failed` naming it, and the subject's own not there yet is `Waiting`
- [X] T052 [P] [US4] Write `T/plan/SecretSyncPlanSuite.scala`: entries parsed from `NAME=id` pairs; a malformed pair is `Failed` naming `entries`; the decision is one `SyncSecret` and a report echoing `entryGeneration`
- [X] T053 [US4] Write `P/plan/SecretAccessPlan.scala` (research R9) and the executor's `MakeRole` and `SetSecretBindings` (read the policy at version 3, change only the identity's `ankka-` titled bindings, set with the etag, an etag conflict is `NotYet`), with the Resource Manager policy calls and IAM role calls in `P/google/RestGoogleCloud.scala`
- [X] T054 [US4] Write `P/plan/SecretSyncPlan.scala` (research R10) and the executor's `SyncSecret`: read each entry's latest version, no value for not found, disabled or destroyed (research verify 4), `createSecret` then on `Exists` `patchSecret` with `None` for an entry with no value; the values never in a log line, a `GoogleError` or a status; with the Secret Manager call in `P/google/RestGoogleCloud.scala`
- [X] T055 [US4] Bind the steps of `features/fulfilment/secret-access.feature` and `secret-sync.feature` in `T/features/Steps.scala` (acting as an identity through `World`; the log captured for "nothing the cloud provider logged holds a value") and make their eleven scenarios pass in `FulfilmentFeatures`, the `Failed` one posed with another service's identity and the `Waiting` one with the subject's own not yet made
- [X] T056 [US4] Add to `T/cluster/ProviderClusterSuite.scala`: a `secret-sync` request creates the Secret and a raised `entryGeneration` patches it, an entry with no value is removed by the merge patch, all under the shipped grant

---

## Phase 7: User Story 5 - A project's backups and the keyring's wrapping key (Priority: P5)

**Goal**: the backup bucket and its credential's refusal; `wrapping-key`; a bucket encrypted with the key.

**Independent Test**: `backup.feature` and `wrapping-key.feature` green in `FulfilmentFeatures`.

- [X] T057 [P] [US5] Write `T/plan/WrappingKeyPlanSuite.scala`: the subject's own identity is granted `roles/cloudkms.cryptoKeyEncrypterDecrypter` when missing and the output echoes `key`; another subject's identity and one the provider did not make are `Failed` with `no identity <identity> was made for this subject`; the subject's own not there yet is `Waiting`; a key Google Cloud does not hold is `Failed` with its reason and nothing is made
- [X] T058 [P] [US5] Extend `T/plan/BucketPlanSuite.scala` and `T/plan/CredentialPlanSuite.scala`: purpose `backup` uses the backup name; a `kmsKey` grants Cloud Storage's agent on the key before the bucket is made and sets the bucket's default key; a credential on a backup bucket for the project's own identity is issued; for a service's identity or another project's database's it is `Failed` with `a backup bucket is granted only to its project's database`, no key made and nothing granted
- [X] T059 [US5] Write `P/plan/WrappingKeyPlan.scala` (research R11) and extend `P/plan/BucketPlan.scala` and `P/plan/CredentialPlan.scala` for T058; the executor's `GrantOnKey`; the KMS and `projects.serviceAccount.get` calls in `P/google/RestGoogleCloud.scala`
- [X] T060 [US5] Bind the steps of `features/fulfilment/backup.feature` and `wrapping-key.feature` in `T/features/Steps.scala` and make their six scenarios pass in `FulfilmentFeatures`; `ranElsewhere` in `T/features/FulfilmentFeatures.scala` is now empty and is deleted

---

## Phase 8: User Story 6 - An administrator installs the provider and knows what power it holds (Priority: P6)

**Goal**: the component, the README, the release.

**Independent Test**: `InstallSuite`, `RolesSuite` and `InstallFeatures` green; `sbt provider/Docker/publishLocal` builds an image that starts and refuses bad settings.

- [X] T061 [P] [US6] Write `kustomization/components/provider/{kustomization.yaml,deployment.yaml,serviceaccount.yaml}` exactly as contracts/install.md "What this repository's component adds", and a test overlay `provider/src/test/resources/install/kustomization.yaml` naming `contract/cloud-provider` and the component under `components:`; and `scripts/release-file.sh <version>` (render the test overlay, keep only the Deployment and the annotated ServiceAccount, set the image to `ghcr.io/ankka-cloud/ankka-gcp:<version>`)
- [X] T062 [US6] Write `T/install/InstallSuite.scala`: render the test overlay (kustomize through `kubectl kustomize`, skipped with a message when `kubectl` is absent locally and required when `CI` is set); beyond the vendored component there is exactly one Deployment and one annotation; the ClusterRole is byte for byte the vendored one; the Deployment reads ConfigMap `ankka-cloud` by `envFrom`, runs as ServiceAccount `ankka-cloud-provider`, has one replica and `Recreate`, mounts no Secret and names no `GOOGLE_APPLICATION_CREDENTIALS`; and the release file, made by `scripts/release-file.sh <version>` from the same render, holds exactly the Deployment with the image at that version and the annotated ServiceAccount, and no ConfigMap, Namespace or ClusterRole
- [X] T063 [P] [US6] Rewrite `README.md`: what it is and the power it holds (kept from the scaffold), the prerequisites (APIs, organisation policies), the roles table and one `gcloud` line per role from contracts/install.md (the organisation policies there, domain-restricted sharing included), the Workload Identity binding, the overlay and the release-file install, the provider's own setting, what an administrator does by hand (removing ended storage credentials at the limit of ten, cleaning the project), and a link to `docs/limitations.md`; no project id, cluster or bucket of any installation
- [X] T064 [US6] Write `provider/src/test/resources/roles/permissions.tsv` (each role the README lists and the permissions it holds that the provider uses, with the date read), `scripts/nightly/roles-check.sh` (for each role in the file, `gcloud iam roles describe` still lists those permissions) and `T/install/RolesSuite.scala`: every call in `P/google/RestGoogleCloud.scala` declares a permission; each is in a role the README's table lists (the table parsed from `README.md`); the README lists no role none of the calls needs
- [X] T065 [P] [US6] Write `docs/limitations.md`: one running provider; ten storage credentials per identity and what an administrator does at the limit; a new credential can take a minute to work and an ended one minutes to stop; the bound on services of research R9; a value changed in Secret Manager behind the platform is not synced until the entry generation rises; an entry dropped from a request is not removed from the Secret; no seeding from a Secret; no content delivery network; no managed database; whether Secret Manager's access log is on is not reported; a storage credential made and never written, whose Secret was then found already there, works until the next rotation's grace and counts toward the ten; one cluster and one project per provider; anything T040 or the verify list turned up
- [X] T066 [US6] Write `T/features/InstallFeatures.scala`: `GherkinSuite("../features/install")`, binding `install.feature`'s settings outline to `Settings` and `Main`'s refusal, "adds only the workload and the binding" to `InstallSuite`'s render, "the roles are enough and no other is used" to `FakeGoogleCloud`'s call record over one request of each kind against the README's table; `ranOutside` naming the release workflow for `release.feature` always, and the nightly run for "reaches Google Cloud as its workload identity" only when `-Dankka.gcp.external` is not set
- [X] T067 [US6] Write `.github/workflows/release.yml` per contracts/install.md "The release" and research R15: on `v*` tags only; refuse a dirty tree and a version that is not the tag's; `sbt provider/Docker/publish` to `ghcr.io/ankka-cloud` for amd64 and arm64 with `GITHUB_TOKEN`; check the package is publicly pullable and say how to make it so when not; run `scripts/release-file.sh` (T061) and attach its `ankka-gcp-<version>.yaml` to the GitHub release it creates; push no `latest` tag
- [X] T068 [P] [US6] Write `.github/workflows-check.py` and run it in `ci.yml`: fail a workflow that reads `secrets.` other than `GITHUB_TOKEN`, that has `id-token: write` or a Google sign-in under a `pull_request` or `push` trigger, that names a credentials file, or a `release.yml` triggered by anything but `v*` tags (the offline half of `release.feature` and `nightly.feature`'s "a pull request does not run the nightly run")
- [X] T069 [US6] Build the image with `sbt provider/Docker/publishLocal` and add to `T/cluster/ProviderClusterSuite.scala` a case that loads it into k3s, applies the test overlay with `ANKKA_CLOUD_PROVIDER=gcp`, and sees the pod become ready with `/live` answering, and a hand-written bucket request answered `Waiting` with a detail naming Google Cloud as what it waits on; and with `ANKKA_CLOUD_PROVIDER=none` sees the container exit 1 with the refusal in its log

---

## Phase 9: User Story 7 - Each night the provider is held to ankka's scenarios in a real cloud account (Priority: P7)

**Goal**: the nightly workflow, the sweep, both suites against real Google Cloud.

**Independent Test**: `gh workflow run nightly.yml --ref 001-fulfil-cloud-requests` ends green with both suites' scenarios in the summary and no cluster left.

**Before T072**: the test account's standing pieces (contracts/nightly.md, last section) are made by a person. T070 writes how; the build asks the person to do it and to set the repository variables, through AskUserQuestion, and goes on with the tasks that do not need them.

- [X] T070 [P] [US7] Write `docs/nightly.md`: what the run does, the nine repository variables by name, and the `gcloud` commands, with placeholders, that prepare a test account once (the project label `ankka-nightly=true` the sweep demands, APIs, federation pool and provider admitting this repository's `main` and dispatches, the workflow's identity and its roles (making and deactivating HMAC keys among them), the provider's identity with the README's roles and binding, the registry, the key ring in the run's location and its key); no real value
- [X] T071 [US7] Write `T/features/CloudWorld.scala`: `World` against a cluster named by `-Dankka.gcp.external` and Google Cloud by Application Default Credentials: requests written with fabric8 in a namespace of the run, every project a feature names mapped to `g<run>-<project>` (`<run>` from `-Dankka.gcp.run`, which the workflow sets to its run number, else the minute the suite started) so nothing collides with what ankka's suite made under `shop`, service names suffixed by the scenario's number, and every expected name derived from the mapped subject; `NIGHTLY_KMS_KEY` passed as the `key` and `kmsKey` parameters; stopping and starting the provider (only `rotation.feature`'s restart inside the grace asks it) by deleting its pod as the runner and waiting for the Deployment's readiness; a scenario's hour of grace and its 59 minutes scaled to the settings' grace; a Secret read as the test; S3 requests signed with SigV4 by hand over `java.net.http` against `storage.googleapis.com` with the waits of contracts/nightly.md; acting as a service account by `iamcredentials` `generateAccessToken`; an anonymous GET; the audit log read for delete methods by the provider's identity; and `T/features/FulfilmentCloudFeatures.scala` running `features/fulfilment` over it, ignored unless the property is set, leaving out exactly the scenarios and rows of contracts/nightly.md's table by the mechanism its "How" column names (`ranElsewhere` with `FulfilmentFeatures (offline): <why>` for a whole scenario, `assume(!external, <why>)` in the posing step for one row), with a test that the map's keys are the table's titles; the step "already has ten storage credentials" makes the missing keys with the runner's credentials and makes them inactive; under the same property `InstallFeatures` binds "reaches Google Cloud as its workload identity and holds no Google key" to the audit log's principal for the run, the pod's spec and a scan of the image's files for a service account key; and write `provider/src/test/resources/requests/reports-identity.yaml` and `reports-bucket.yaml` (values `acme-test`, `shop`, `reports`), which a test parses against `contract/cloudresource.yaml`
- [X] T072 [US7] Run ankka's `CloudProviderClusterFeatures` in external mode by hand against a GKE cluster in the test account with the provider installed (quickstart, "Against real Google Cloud, by hand"), and record under "Found during implementation" in research.md exactly what the suite needs of the cluster beyond ankka's CRDs and component (research R14's unknown, verify 8 and 9), and under "Measurements" the time following the README took (SC-007); anything it needs changed in ankka is an entry in `notes/ankka-requests.md` and a question to the person, never a patch to ankka's suite
- [X] T073 [P] [US7] Write `scripts/nightly/sweep.sh` per contracts/nightly.md "The sweep", with `--dry-run`, reading the account from the environment only, refusing unless it equals `NIGHTLY_ACCOUNT` and the project carries the label `ankka-nightly=true`, and making each HMAC key inactive and deleting it before its service account; and `provider/src/test/resources/sweep/` listing fixtures with a test (`T/install/SweepSuite.scala` running the script's selection over the fixtures through a `SWEEP_LISTING_DIR` override) showing marked things selected, unmarked things left, and a project without the label refused with nothing selected
- [X] T074 [US7] After T072, write `scripts/nightly/cluster-up.sh`, `cluster-down.sh` and `install.sh` per contracts/nightly.md steps 6, 7 and 11, with whatever T072 found the suite needs, `ANKKA_CLOUD_KMS_KEY` left empty, every name from the environment
- [X] T075 [P] [US7] Write `scripts/nightly/tree-names-nothing.sh`: fail when the value of any `NIGHTLY_*` variable appears in a tracked file, printing the file and the variable's name, never its value
- [X] T076 [US7] Write `.github/workflows/nightly.yml` per contracts/nightly.md: triggers, concurrency, permissions, a first step masking every `NIGHTLY_*` value in the log, the eleven steps (`roles-check.sh` with the sweep), both suites run even when the first fails, the cluster removed always, each scenario's result in the job summary
- [X] T077 [US7] Write `T/features/NightlyFeatures.scala`: `GherkinSuite("../features/nightly")`, binding "the sweep takes only what a nightly run made" to `SweepSuite`'s fixtures, "a pull request does not run the nightly run" and "signs in with no stored key" to `workflows-check.py`'s rules read over `nightly.yml`, "it names each scenario it does not run, with the reason" to `FulfilmentCloudFeatures`' exclusions matching contracts/nightly.md's table (that scenario's other steps bound to steps 8 and 9 of `nightly.yml` as read from the file), and `ranOutside` naming the workflow's own steps for the rest
- [X] T078 [US7] *(Done by hand: GitHub starts a workflow by hand only once it is on `main`, so whole nights were run step by step from a maintainer's machine, and the workflow's own first run follows the merge.)* Start the workflow on this branch with `gh workflow run nightly.yml --ref 001-fulfil-cloud-requests`, fix what it finds until both suites are green, and record under "Measurements" in research.md the run's duration, the cluster's lifetime and a cost estimate from it (SC-010), the apply-to-`Ready` time against ankka's 60 seconds and SC-002, and the time from the grace's end to the old credential refused against SC-003; a scenario of ankka's that fails for a reason in ankka is a question to the person

---

## Phase 10: Polish & Cross-Cutting

- [X] T079 [P] Update `CLAUDE.md`: the commands (`just models`, `scripts/contract-sync.sh`, the two external properties), where each kind lives, and every trap the build met, dated
- [X] T080 [P] Record in research.md the outcome of each item of "Verify at implementation" not already recorded, and move any item still open to `docs/limitations.md` or `notes/ankka-requests.md`
- [X] T081 Run quickstart.md's "Offline" and "The image and the install, locally" blocks from a clean clone and correct any command or path that does not do what it says
- [X] T082 Read every scenario in `features/` against the suite that runs it and confirm each is bound, in `ranElsewhere` or in `ranOutside` with a reason that names a real suite or workflow step; `just check` reports 0 findings

---

## Dependencies & Execution Order

- **Setup (Phase 1)** then **Foundational (Phase 2)** block everything.
- **US1** needs Phase 2 only. It is the MVP.
- **US2** needs US1 (the credential's first issue). **US3** needs US1. **US4** needs Phase 2 and US1's T033, T036 and T037. **US5** needs US1 and, for the bucket's key, nothing of US4.
- **US6** needs the kinds it lists roles for: after US5 for `RolesSuite` and T066 to be whole; T061, T063, T065 and T068 can start after Phase 2.
- **US7** needs US6's component and image. T070, T073 and T075 can start after Phase 2; T072 needs US1 and US6's T061; T074 follows T072; T078 needs everything.
- Within a story: the plan suites, then the plans, then the executor and REST calls, then the feature steps, then k3s.

### Parallel opportunities

- Phase 1: T004, T006, T007, T009 beside T001 to T003.
- Phase 2: T010 to T015 together; T018 to T020 together once T016 and T017 exist.
- US1: T029 to T031 together; T033 and T034 together.
- US4 and US5 can be built side by side after US1; their suites (T051, T052, T057, T058) are independent files.
- US6's T061, T063, T065, T068 and US7's T070, T073, T075 are independent files.

## Implementation Strategy

**MVP**: Phases 1 to 3. An installation's bucket path, offline and under the real grant.

**Then**: US2 (an installation should not run long without rotation), US3, US4 and US5 in either
order, US6 to make it installable, US7 to prove it. Nothing is released before US7's T078 is green:
the tag is the person's.

## Requirement and scenario coverage

| Requirements | Tasks |
|---|---|
| FR-001 to FR-009, FR-011 to FR-014 | T022, T023, T024, T028, T038, T040 |
| FR-010 | T023, T024, T038 |
| FR-015, FR-016 | T014, T029, T033, T039 |
| FR-017 to FR-024 | T013, T030, T034, T039, T047, T049, T058 |
| FR-025, FR-026, FR-034 | T031, T035, T036, T039, T040, T041 |
| FR-027 to FR-030, FR-033 | T042 to T046 |
| FR-031 | T048 to T050 |
| FR-032 | T058 to T060 |
| FR-035, FR-036 | T015, T051, T053, T055 |
| FR-037 to FR-039 | T052, T054, T055, T056 |
| FR-040 | T057, T059, T060 |
| FR-041 to FR-043, FR-046 | T012, T025, T061, T062, T066, T069 |
| FR-044 | T063, T064 |
| FR-045 | T003, T067, T068 |
| FR-047 to FR-052, FR-054 | T068, T070 to T078 |
| FR-053 | T004, T005, T008, T010, T011 |

| Feature | Bound by |
|---|---|
| `fulfilment/answering`, `identity`, `bucket`, `bucket-credential` | T032, T038, T039 |
| `fulfilment/rotation` | T045 |
| `fulfilment/named-buckets` | T050 |
| `fulfilment/secret-access`, `secret-sync` | T055 |
| `fulfilment/backup`, `wrapping-key` | T060 |
| `install/install`, `install/release` | T066, T068 |
| `nightly/nightly` | T077, T076 |
| all of `fulfilment/` against real Google Cloud | T071, T078 |
