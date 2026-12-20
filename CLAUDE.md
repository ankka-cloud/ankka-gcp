# CLAUDE.md

ankka-gcp: the cloud provider for Google Cloud. One process, one image, that watches the
`CloudResource`s an ankka installation's operator writes and fulfils them in the installation's
Google Cloud project. Spec 001 (`specs/001-*`) is what is built; nothing is released yet.

The contract is ankka's, not this repository's. Read it before anything here, at the version
`V.ankka` names in `project/Dependencies.scala`:

- `../ankka/docs/platform/cloud-provider.md`: the resource, the six request kinds, the statuses.
- `../ankka/specs/044-cloud-provider/contracts/provider.md`: what a provider must do, line by line.
- `../ankka/specs/044-cloud-provider/contracts/cloud-resource.md`: the resource's fields.
- `../ankka/features/cloud-provider/`: the scenarios every provider is held to. ankka's
  `CloudProviderClusterFeatures` runs them against a real provider with
  `-Dankka.cloud.external=<kubeconfig>`.
- `../ankka/docs/platform/install-gke.md` and `secrets.md`: what an administrator is told this
  repository does.

Read the family's `../ankka-brain/conventions.md` before writing code.

## Principles

- **The contract is ankka's.** A request kind, a parameter, a status field or a grant this
  provider wants and the contract lacks is a change to ankka, by a spec there. Never widen it here.
- **Delete nothing, ever.** Not in the cloud project, not in the cluster. A deleted `CloudResource`
  is nothing to do.
- **Never read a Secret.** The grant is `create` and `patch`. A 409 on `create` is all the provider
  learns about a Secret; code that wants `get` or `list` has misread the contract.
- **No key file.** The provider's Google identity comes from Workload Identity. No test, sample,
  workflow or manifest carries a service account key.
- **Every step is safe to repeat.** Find or make, then grant, then report. A restart between any
  two steps must end in the same place; what is owed later (ending a replaced credential) is
  derived from the status, never from memory.
- **Render, then execute.** A pure function from a request, the settings and what was observed to
  the calls to make; one executor that touches Google Cloud and the cluster. As ankka's operator.
- **The platform's words in, Google's words inside.** `location`, `purpose`, `secretIds` arrive as
  the installation wrote them; the mapping to Google's names lives in one place.
- **Nothing installation-specific in this repository.** No project id, no cluster name, no bucket
  name of a real installation, in code, tests, docs or workflow files. The account the nightly
  suite runs against is named by repository variables.
- **Could this check pass while the thing it checks is false?** Ask it of every test; break the
  behaviour once and watch it go red.

## Where things are

`provider/src/main/scala/ankka/gcp/`: `contract/` is ankka's resource as types; `plan/` decides, one
file per kind beside `Answering` (what every kind shares) and `Ask` (a request's parameters, read
once); `names/` is every name and role of Google's; `exec/Executor` is the only caller of the two
ports, `google/` and `cluster/`; `Provider` and `Schedule` are the loop. A new call to Google Cloud
starts in `google/Call.scala`, with its permission, and the README's roles are held to that list.

The scenarios' steps are written once, in `features/FulfilmentSteps`, over a `World`: in memory
(`OfflineWorld`), or a real cluster and project (`CloudWorld`).

## Commands

```bash
sbt test                      # every suite
sbt scalafmtAll scalafmtSbt   # format
just check                    # the living features, the glossary and the specs that name them
just models                   # models/ against its headers and the code it mirrors
just hooks                    # the commit hooks, once per clone
scripts/contract-sync.sh      # ankka's own files into contract/, after V.ankka moves
```

`-Dankka.cluster.tests=off` leaves the k3s suite out; it runs the image when
`sbt provider/Docker/publishLocal` has built it. `-Dankka.features.only=rotation.feature` runs one
feature. `-Dankka.gcp.external=<kubeconfig>` runs the scenarios against a real Google Cloud project,
and `ankka.gcp.tools.Rehearsal` runs ankka's own suite against this provider with no cloud: both are
in `docs/nightly.md`.

Feature work is spec-kit: `/speckit-design <description>` on a branch `NNN-name`, then
`/speckit-build` in a new session. A release is a `v*` tag and nothing else publishes; never set
`version` in the build.

Commit messages are Conventional Commits (`.githooks/commit-msg`); the scope is the spec number
for spec work, `feat(001): ...`. Pull request bodies follow `.github/pull_request_template.md`.

## Traps

- ankka's `crd` module, which holds the `CloudResource` types, is not published
  (`publish / skip := true` in ankka's build, as of ankka 0.21.0), and
  `maven.ankka.cloud` has no `ankka-crd_3`. A dependency on it resolves only from a local
  `sbt publishLocal` in ankka. (2026-12-19)
- fabric8's `patch(context, "<json>")` reads the resource first, so under the provider's grant a
  Secret's patch is a 403 that no stand-in shows. `patch(context, item)` sends the patch alone; a
  `null` in `data` survives it and takes the entry out. (2026-12-19)
- fabric8 retries every request ten times by itself, a `POST` too. A `create` whose answer was lost is
  then a 409 of its own making, which reads as "already there". The process's client is built by
  `Fabric8Cluster.client`, which sends once; never build another. (2026-12-19)
- A file ankka keeps as a symbolic link (the CRD under the operator's resources) is its target's
  path in `git show`; `scripts/contract-sync.sh` follows it. (2026-12-19)
- ankka's `certmanager` component turns on the Gateway API, and cert-manager exits without that
  interface's definitions, taking every certificate with it. A cluster with no gateway gets the plain
  release (`scripts/nightly/platform.sh`). (2026-12-19)
- A full disk on the machine shows as evicted pods in k3s and as whatever they served: look at
  `kubectl describe nodes` for DiskPressure before reading a suite's failure. (2026-12-19)
- A service account is shown by IAM's reads, by IAM's policies and by Cloud Storage at different
  moments, seconds apart, and each says so in other words and codes. A new call that names an account
  needs its "not found" read as "not yet" in `google/Wire.scala`. (2026-12-19)
- GitHub prints a step's environment before the step runs, so a step that masks a value shows it once,
  in a public log. Only a repository secret is hidden from the first line. (2026-12-19)
- `google-github-actions/auth` exports `GOOGLE_APPLICATION_CREDENTIALS` to every later step, and the
  provider refuses to start with it: a test that starts the process takes it out. (2026-12-19)
- GitHub offers `workflow_dispatch` only for a workflow on the default branch: a new one is tried by
  running its scripts by hand. (2026-12-19)
- `ankka-testkit` carries a `logback-test.xml`, so this build names its own by a system property.
  (2026-12-19)
