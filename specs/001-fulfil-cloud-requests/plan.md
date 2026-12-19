# Implementation Plan: Fulfil an installation's cloud requests on Google Cloud

**Branch**: `001-fulfil-cloud-requests` | **Date**: 2026-12-19 | **Spec**: [spec.md](spec.md)

**Input**: Feature specification from `/specs/001-fulfil-cloud-requests/spec.md`

## Summary

One process that watches ankka 0.21.0's `CloudResource`s naming `gcp` and fulfils all six kinds in
the installation's Google Cloud project: a decision function per kind, pure, from the request, the
settings and what was observed, and one executor that calls Google Cloud's REST APIs and the
cluster. It keeps no state of its own: what is owed is worked out on every pass from the request,
its status and what Google Cloud holds. It ships as one image on a `v*` tag with a kustomize
component an administrator adds beside ankka's `cloud-provider` component, and is proven nightly by
ankka's own suite in external mode and by this repository's features against real Google Cloud, on
a GKE cluster the run makes and removes.

Decisions are in [research.md](research.md); R-numbers below refer to it.

## Technical Context

**Language/Version**: Scala 3.9.0 on JDK 21, sbt 1.13.2 (the family's line).

**Primary Dependencies**: fabric8 `kubernetes-client` 7.9.0 (as ankka 0.21.0, R3); `google-auth-library-oauth2-http`
for Workload Identity tokens and the JDK's `java.net.http` client for Google Cloud's REST APIs, with
no Google service client library and no gRPC (R4); jackson (fabric8's) for JSON; logback. Build:
sbt-native-packager, sbt-dynver, sbt-buildinfo. Test: munit, `ankka-testkit` 0.21.0 for
`GherkinSuite` (R13), testcontainers k3s. All Apache-2.0 or MIT: nothing BSL.

**Storage**: none. The request's status, the cluster's Secrets and Google Cloud are the only state (R6).

**Testing**: `sbt test` runs pure decision suites, the features offline against an in-memory Google
Cloud and cluster, and one k3s suite under ankka's shipped grant. The nightly workflow runs ankka's
`CloudProviderClusterFeatures` in external mode and this repository's features against real Google
Cloud (R13, R14). `just models` checks the credential model.

**Target Platform**: a Linux container (amd64 and arm64) on GKE with Workload Identity Federation
for GKE, beside ankka 0.21.0's `cloud-provider` component.

**Project Type**: a Kubernetes controller: one sbt module `provider`, one image.

**Languages reached**: none. The feature is a platform process; no SDK sees it and no page needs a
language tab.

**Performance Goals**: a service's identity, bucket and credential fulfilled within two minutes of
being applied (SC-002); a secret sync within one minute of its request changing (SC-008); an old
credential refused within five minutes of the grace passing (SC-003).

**Constraints**: the cluster grant is ankka's and fixed (`cloudresources` get/list/watch, their
status get/update/patch, `secrets` create/patch); no call that deletes, anywhere; no Secret read; no
Google key; nothing installation-specific in the tree; one replica.

**Scale/Scope**: hundreds of services per installation (each is three or four requests and, on the
secret backend, three bindings in the project's IAM policy: R9's bound); ten storage credentials
per identity, ended ones counted. 54 functional requirements, 71 scenarios in 13 features.

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

The constitution file is the unfilled template, as in every family repository; the gates are this
repository's `CLAUDE.md` principles.

| Principle | How the plan holds it | Pass |
|---|---|---|
| The contract is ankka's | Types are written from ankka's shipped CRD and held to a vendored, digest-checked copy (R2). No parameter, output, status field or grant is added. Where the plan wants more than the contract gives it is an entry in `notes/ankka-requests.md`, never code (R17). | yes |
| Delete nothing, ever | The `GoogleCloud` port has no method that deletes and the `Cluster` port has none either; an ended storage credential is made inactive (R6). A suite asserts no DELETE leaves the process. The sweep is a workflow script under another identity. | yes |
| Never read a Secret | The `Cluster` port offers `secretThere` (a create that changes nothing), `createSecret` and `patchSecret`, and nothing that gets or lists. The k3s suite runs under the shipped grant, so the API server refuses a read. | yes |
| No key file | Tokens come from the metadata server through Application Default Credentials; `Main` refuses to start when `GOOGLE_APPLICATION_CREDENTIALS` is set (R5). No workflow, manifest or test carries a key; the nightly signs in by OIDC. | yes |
| Every step is safe to repeat | Each kind is find-or-make, grant, report, decided afresh on every pass from what is observed. The one protocol with memory at stake, the credential, is modelled (below). | yes |
| Render, then execute | `plan/` is pure and total: `decide(request, settings, observed, now)` returns actions and a status. `exec/Executor` is the only code that calls a port. | yes |
| The platform's words in, Google's inside | `names/` is the one place a location, an identity, a bucket or a role is turned into Google's name (R7, R8). | yes |
| Nothing installation-specific | The test account, its cluster, registry and identities are repository variables; the nightly greps the tree for their values and fails on a hit. | yes |
| Could this check pass while the thing is false? | The in-memory Google Cloud refuses what the real one refuses (IAM conditions, the ten-key limit, a name held elsewhere), the k3s suite runs under the real grant, and every rule proven offline is proven again nightly against Google Cloud itself. Each task that adds a check breaks the behaviour once to see it go red. | yes |

Family principles: no BSL (dependencies above); explicit registration (the six kinds are a closed
match, nothing scanned); only a tag publishes (R15); the honest limitations list
(`docs/limitations.md`, R18); traps written down (CLAUDE.md, tasks).

Re-checked after Phase 1: no violation, nothing in Complexity Tracking.

## Model Check

*GATE: Answer before Phase 1 design is finished.*

| Question | Answer |
|---|---|
| The parties that act | a member (raises the credential generation; deletes and re-applies the service), the provider (one step at a time, may stop between any two), Google Cloud, the cluster |
| The state they share and cannot change together | the request's status, the Secret the provider can write and not read, the identity's storage credentials in Google Cloud |
| What between them can be late, repeated or lost | the provider's memory at a stop; a request deleted and written again with no status; a watch event delivered twice |
| What must never happen, one line each | the storage credential that is in the Secret is ended |
| The model, and an existing one it extends | `models/credential/credential.qnt`; extends none |
| What it found | Two orders, both ending the credential in the Secret: (1) with the contract read literally (make, then offer, a conflict reported with a time) and (2) with a probe first but a time still reported on a Secret found there. In each, a credential made and never written, then the service deleted and applied again, makes "the newest at the report time" the wrong one. Decision R6: a fulfilment whose Secret was already there carries no report time and ends nothing. With that, and with every other credential ended when a first offer is taken, the invariant holds in 100,000 simulated runs of 50 steps, with or without the probe. Scenarios: `rotation.feature` "a storage credential made and never written is ended at the next pass" and `bucket-credential.feature` "a bucket credential request whose secret is already there leaves it alone" and "a secret written while the storage credential is being made is left alone". |

## Project Structure

### Documentation (this feature)

```text
specs/001-fulfil-cloud-requests/
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
├── contracts/
│   ├── fulfilment.md        # each kind: what is observed, made, granted and answered
│   ├── names.md             # the platform's words to Google's: identities, buckets, locations, roles
│   ├── install.md           # settings, the component, the image, the README's roles
│   └── nightly.md           # the workflow, its variables, the sweep, the two suites
└── tasks.md
```

### Source Code (repository root)

```text
build.sbt, project/                      # + native-packager, dynver, buildinfo; maven.ankka.cloud (Test)
contract/                                # vendored from ankka at v<V.ankka>, never edited
├── SOURCE                               # the tag and each file's sha256
├── cloudresource.yaml
└── cloud-provider/{kustomization,namespace,rbac,settings}.yaml
provider/src/main/scala/ankka/gcp/
├── Main.scala                           # settings, ports, the loop, health; refuses a key file
├── Settings.scala                       # ANKKA_CLOUD_* and ANKKA_GCP_*
├── Provider.scala                       # the watch, one worker, the timers (retry, grace)
├── Health.scala                         # /ready and /live on the JDK's HTTP server
├── contract/CloudRequest.scala          # the request, its status, kinds, phases, the codec
├── names/{BucketNames,IdentityNames,Locations,Roles}.scala
├── plan/{Plan,Observed,Action,Answering}.scala
├── plan/{IdentityPlan,BucketPlan,CredentialPlan,SecretAccessPlan,SecretSyncPlan,WrappingKeyPlan}.scala
├── exec/Executor.scala                  # observe, perform, report: the only caller of a port
├── google/{GoogleCloud,RestGoogleCloud,GoogleError}.scala
└── cluster/{Cluster,Fabric8Cluster}.scala
provider/src/test/scala/ankka/gcp/
├── fake/{FakeGoogleCloud,FakeCluster}.scala
├── plan/*Suite.scala, names/*Suite.scala, contract/ContractShapeSuite.scala
├── features/{World,OfflineWorld,CloudWorld,Steps}.scala
├── features/{FulfilmentFeatures,FulfilmentCloudFeatures,InstallFeatures,NightlyFeatures}.scala
├── cluster/ProviderClusterSuite.scala   # k3s, under the shipped grant, with the fake Google Cloud
└── install/{InstallSuite,RolesSuite,NoDeleteSuite,SweepSuite}.scala
kustomization/components/provider/{kustomization.yaml,deployment.yaml,serviceaccount.yaml}
models/{package.json,check.py,credential/credential.qnt}
scripts/{contract-sync.sh,release-file.sh}
scripts/nightly/{sweep.sh,roles-check.sh,cluster-up.sh,cluster-down.sh,install.sh,tree-names-nothing.sh}
.github/workflows/{ci.yml,release.yml,nightly.yml}
.github/workflows-check.py               # what no workflow may do: a key, a sign-in on a pull request
features/, GLOSSARY.md                   # written by the design
docs/{limitations.md,nightly.md}, notes/ankka-requests.md, README.md, CLAUDE.md
```

**Structure Decision**: one sbt module, `provider`, as the scaffold has it. The split inside it is
by the principle it serves: `plan/` cannot import `google/`, `cluster/` or `exec/` (a suite greps
its imports), `names/` is the only place Google's names are built, and the two ports are the only
doors out. `contract/` at the root is ankka's files, not this repository's code.

## Complexity Tracking

No violations.
