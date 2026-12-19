# Review: fulfil an installation's cloud requests on Google Cloud (spec 001, `main...HEAD` at `7f87d1f`)

**Verdict:** Request changes
**What it does:** adds the provider process: it watches ankka's `CloudResource`s naming `gcp`, decides in pure code what each of the six kinds needs, does it through Google Cloud's REST interfaces, and answers in the request's status. With it come the install, the release, and a nightly run against a real project.
**Should it exist:** yes, because ankka 0.21.0's operator writes these requests and nothing answers them. The shape (pure plans, one executor, two narrow ports) is the one the repository's principles ask for.
**Read:** in full: every main source, the workflows and `workflows-check.py`, the scripts, the kustomize component, README, `docs/`, `CLAUDE.md`, the credential model, spec, plan, tasks and contracts, `notes/`, the fakes, and the offline, cluster, install, nightly and cloud suites. In part: `research.md` (from R14 on), `models/check.py` (copied from ankka), `FulfilmentSteps`, the feature files (`rotation` in full). By test name only: `RestGoogleCloudSuite`. Not read: `GLOSSARY.md`, `data-model.md`, `package-lock.json`, and the plan suites other than `CredentialPlanSuite` and `AnsweringSuite`. Outside the diff, in ankka at `v0.21.0`: `cloud-provider.md`, `contracts/provider.md`, `CloudProvisioning.scala`, `ObjectStorage.scala`, part of `ServiceReconciler.scala`. Nothing was checked against real Google Cloud.
**Size:** 156 files, +14287 -33 hand-written lines, far beyond what one review finds defects in reliably. A split by story (the bucket path; the other kinds; install and release; nightly) would have been better. It is not asked for now, since the parts are already separate commits and files.

## Blocking

- `provider/src/main/scala/ankka/gcp/plan/Answering.scala:107` (and `exec/Executor.scala:41`) — issue (blocking): a storage credential that is `Ready` is turned to `Waiting` or `Failed` when the provider restarts while Google Cloud cannot answer. `graceOver` stays true for ever once the grace has passed, and a first issue sets a report time too, so every credential older than about an hour is looked at again at each start. An error in `observe` is then written over the `Ready` status. Reproduced with the stand-ins: `Ready` before, `Waiting (waiting on Google Cloud, which cannot be reached)` after a restart two days later. FR-003 says such a request is left alone, and contracts/fulfilment.md says "unchanged" for this row. ankka's operator does not apply a service's Deployment while its credential is `Waiting` and reports `UpdateInProgress`, so one outage during a restart holds back every service with a bucket.
  Suggestion: when `request.done`, an error while looking or ending must write no status, only come back later; the same for a bucket or identity found missing on that path. Add the case to `ExecutorSuite`: trouble, restart, grace long over, status unchanged.
  Resolved: a request already answered is only looked at for an ending, which asks nothing of its buckets; an error there writes no status and is tried again; `ExecutorSuite` poses the outage, the lost role and the missing bucket, cb2469d

- `provider/src/main/scala/ankka/gcp/Main.scala:43` (with `Provider.scala:28`, `Health.scala`) — issue (blocking): if the first watch cannot be opened, the process stays up for ever doing nothing. `provider.start()` throws out of `main`, the health server's thread keeps the JVM alive, and `alive` is true because no worker was ever made. Reproduced by starting `Main` against a closed port: the watch gave up after about 20 s, and for the rest of the 90 s watched `/live` answered 200 and `/ready` 503. Kubernetes never restarts such a pod. An API server that is briefly away, or the provider applied before ankka's definitions, needs a person to delete the pod.
  Suggestion: catch the failure in `main`, log it, and `sys.exit(1)`, so the Deployment's back-off retries. Hold it with a test that starts `Main` with no API server, as `InstallFeatures` already starts it with wrong settings.
  Resolved: the failure is logged and the process exits 1; `MainSuite` starts `Main` against a port nothing listens on, 28fe5a8

- `provider/src/main/scala/ankka/gcp/exec/Executor.scala:260` — issue (blocking): a replacement the API server keeps refusing spends all ten of an identity's storage credentials in minutes and leaves them all working. `replace` throws after three tries, `Provider.look` schedules the pass again after 2, 4, 8, 5 s and so on, and each pass makes another key. A patch answered 422 (an `immutable` Secret) or 403 (an admission policy) does this. Reproduced: ten keys within five minutes, all active, the request `Failed` at the limit. The README's remedy deletes only `state=INACTIVE` keys, so it finds nothing to delete and the request stays stuck. Until the limit is reached the status says nothing of the cause.
  Suggestion: when the refusal is definite (a 4xx), end the key just made, as the `Offer` path does, and answer `Failed` with the cluster's reason, tried again at the retry interval. A dry-run `patch` before `createStorageKey`, which the grant allows, would make no key at all. A timeout or a 5xx must still not end the key, since the Secret may hold it.
  Resolved: a dry-run `patch` is asked before a credential is made, so a refusal costs none; one refused only when it is written is ended; either is `Failed` with the API server's code, at the retry interval; a timeout or a 5xx still ends nothing. Held by `ExecutorSuite`, by an immutable Secret on k3s, and by the model, cb2469d

- Commits `5ff2d55`, `c0c1c24`, `c06fb94`, `60dcae4`, `7225a75` — issue (blocking): the branch's history carries the sweep's old label, which `research.md` ("The sweep's label") says was the test account's own id. The tree no longer holds it, and `tree-names-nothing.sh` looks only at the tree. `CLAUDE.md` allows no project id in this repository, and pushing the branch or opening a pull request publishes these commits for good; a squash merge does not remove them. `origin` has only `main` today, so this still costs nothing to mend.
  Suggestion: before the first push, squash or rewrite the branch so that no commit holds the old label, and confirm with `git log -S`. If publishing the id is acceptable, that is the person's decision to record.
  Resolved: the branch was rewritten before any push, by the person's decision: no commit's tree holds it (`git log -S` and a search of all 27 trees), and the final tree is unchanged; `research.md` no longer says what the label was, 5a7251c

## Should fix

- `provider/src/main/scala/ankka/gcp/plan/CredentialPlan.scala:82` — issue (non-blocking): an earlier credential whose grace has passed is never ended while a newer replacement cannot be made. The `generation < wanted` branch only issues. Reproduced: nine keys held, rotated to 2, then raised to 3 inside the grace and refused at the limit; fifty hours later the first key still worked. SC-003 promises five minutes, and the credential left working is the one somebody meant to retire. Suggestion: put `EndCredentials(endedBy(...))` before the issue when the status's own grace is over (`graceOver` does not depend on the generation), and extend the model's `endEarlier` reading to it.
  Resolved: what the one in place replaced is ended before another is made, cb2469d

- `provider/src/main/scala/ankka/gcp/plan/IdentityPlan.scala:38` — issue (non-blocking): when an identity request comes to name another ServiceAccount, the new one is bound and the old one stays bound. FR-015 says the named ServiceAccount "and no other" may act as the identity. Reproduced: both members are in the policy. ankka 0.21.0 derives the name from the service, so nothing reaches this today. Suggestion: remove the other `workloadIdentityUser` members of this account's pool in the same change, or state the limit in `docs/limitations.md`. (if-minor)
  Resolved: the role is taken from every other member of the account's clusters in the same change, cb2469d

- `provider/src/main/scala/ankka/gcp/google/RestGoogleCloud.scala:109` — issue (non-blocking): every 403 on `buckets.get` is read as "another customer holds this name". A provider missing `storage.buckets.get`, or a project whose billing is off, would have its own buckets answered `the bucket name … is held outside this account`, and their credentials `was not made for this subject`. FR-008 asks for Google Cloud's reason, and the spec's edge case for a missing role says the reason names the permission. Suggestion: carry Google's message in `BucketRead.Forbidden` and add it to the detail. (if-minor)
  Resolved: Google Cloud's reason follows the contract's words, on a bucket and on a credential; the contract page says so, cb2469d and 5a7251c

- `provider/src/main/scala/ankka/gcp/exec/Executor.scala:310` — issue (non-blocking): `sync` discards `Patched.Absent`. A Secret removed between the refused `create` and the `patch` leaves the request `Ready` with no Secret, and nothing looks again until the entry generation rises. Suggestion: create it on `Absent`, as `replace` does.
  Resolved: the Secret is made when the patch finds none, cb2469d

- `provider/src/test/scala/ankka/gcp/features/CloudAccount.scala:183` — issue (non-blocking): `callsOf` reads one page of at most 1000 log entries, so "made no call that deletes" can pass while a deletion sits on the next page. Suggestion: follow `nextPageToken`, or put the delete filter in the query and keep a separate check that some calls were logged. (if-minor)
  Resolved: every page is read, 29f4c0e

- `scripts/nightly/sweep.sh:54` — issue (non-blocking): when deactivating a key fails, `|| return 1` leaves `remove` before the part that prints why, so the sweep fails in silence. The uncommitted edit to this file now in the working tree has the same line, and its own new test fails on it: a key "already deleted" is not tolerated. Suggestion: `{ [ "$more" = INACTIVE ] || gcloud storage hmac update "$name" --deactivate; } && gcloud storage hmac delete "$name"`.
  Resolved: as suggested; two sweeps over a stand-in `gcloud` hold the order, what is gone already, and what cannot be removed, 29f4c0e

- `specs/001-fulfil-cloud-requests/tasks.md:199` — todo: T078 is ticked, with an honest note that the workflow itself has never run. The sign-in by federation, the masking, the uploaded reports and the always-run removal of the cluster exist only there. Suggestion: name the first dispatched run after the merge as an open item in the pull request's "Left out", and tag no release before it is green.
  Resolved: the workflow's first run is named in the pull request's Left out, with no release before it is green

## Nits

- `.github/workflows/nightly.yml:79`, `.github/workflows/release.yml:33` — nitpick (non-blocking): third-party actions are pinned by tag in jobs that hold an owner-like identity or `packages: write`. A commit digest is safer, and Dependabot is already configured.
  Left: nit. The family pins actions by tag; changing that is one decision for all its repositories
- `provider/src/main/scala/ankka/gcp/exec/Executor.scala:345` — nitpick (non-blocking): `next(...) match case rest => Next.Answered(rest)` is `Next.Answered(next(...))`.
  Resolved: cb2469d
- `models/check.py` — nitpick (non-blocking): its failure text points to `.claude/rules/models.md`, which this repository does not have.
  Resolved: 5a7251c
- `scripts/nightly/platform.sh:26` — nitpick (non-blocking): a blank line at the end of the file (`git diff --check`).
  Resolved: 29f4c0e

## Questions

- `provider/src/main/scala/ankka/gcp/Provider.scala:31` — question: can fabric8's informer stop for good after it has started? `ready` is set once and never asks the informer, so a stopped watch would read as a healthy provider that answers nothing. Asking `isWatching`/`isRunning` in `/ready` or `/live` would settle it either way.
  Answered: it can, once its handler gives up on an error that is not the API server's. `/live` now asks `isRunning`, so a watch that ended restarts the pod, 28fe5a8
- `provider/src/main/scala/ankka/gcp/plan/Ask.scala:87` — question: `softDeleteDays` is admitted up to 18 digits and then cut by `.toInt`, so an absurd value wraps into another number. Is there a reason not to hold it to the `Days` form used for `noncurrentVersionDays`?
  Answered: no reason; it is held to the same form now, cb2469d

## Praise

- `models/credential/credential.qnt` — praise: the model found that a report time on a Secret already there ends the credential in use, the code follows it, and the digests tie the two together. The finding was taken back to ankka as a request.
- `provider/src/main/scala/ankka/gcp/plan/Ask.scala:115` — praise: every value that ends up in an IAM condition or an address is held to its alphabet where it is read, with a test that tries the injection.
- `provider/src/test/scala/ankka/gcp/fake/FakeGoogleCloudSuite.scala` — praise: the stand-in is itself tested for refusing what Google Cloud refuses, so the suites above it cannot pass on a permissive fake.
- `docs/limitations.md` — praise: plain and specific, including that anyone can list a public bucket.

## Checks applied

- **General checklist:** all groups but Data and migrations (no schema) and the UI part of Correctness. The bundled reference file was not opened; the skill's own summaries were used.
- **Language skills:** `pr-review-scala` (concurrency, serialization, totality, errors, collections, tests, build, Scala 3 idioms) and `pr-review-python` (security, errors, tests). Shell and workflows under Security and Dependencies.
- **Project rules:** `CLAUDE.md`, the pull request template, `.githooks/commit-msg`, ankka's contract at the pinned tag. There is no `REVIEW.md`. The commit headers are Conventional Commits within 72 characters.
- **Every language's samples:** not applicable. The plan records that no SDK sees this feature, no page here has a language sample, and this repository has no docs check that asks for one. Nothing is missing on that account.
- **Left to tooling:** scalafmt, `-Wunused:all` with `-Werror`.
- **Tests run:** the offline suites with `-Dankka.cluster.tests=off`, on JDK 25: 202 tests, 201 passed. The one failure is in `SweepSuite`'s uncommitted test, written to the working tree while this review ran; it is not part of `HEAD`. `models/check.py --mirrors` passes. The faults marked "reproduced" were shown by a scratch program over the repository's own stand-ins, outside the tree, and by starting `Main` against a closed local port.
- **Not run:** the k3s suite, the image build, the model search, `just check`, and anything against Google Cloud.
