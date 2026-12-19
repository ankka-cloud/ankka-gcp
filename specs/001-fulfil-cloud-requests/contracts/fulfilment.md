# Contract: how each kind is fulfilled

What the provider observes, makes, grants and answers for each kind, and the Google Cloud calls
behind it. ankka's contract says what must be true; this page says how this provider makes it so.
Names are in [names.md](names.md); the pass and its failures in research R12.

## Every kind

| Rule | Behaviour |
|---|---|
| Another provider's request | untouched: no status, no call |
| Done at this generation | nothing, unless a credential's grace is owed |
| Fresh read | the request is read from the API server at the start of every pass |
| The answer | one status write, after an acknowledged `Waiting` `making <thing>` when an identity or bucket observed absent is about to be made (research R12): `observedGeneration`, `phase`, `detail`, `account` = the settings' and `location` = the request's `location` or the settings' when the thing is first made or found (the first `Ready` or `Recovered`), both absent before that and carried forward unchanged on every later write, `providerVersion` = `ankka-gcp <version>`, `outputs` |
| Unknown kind | `Failed`: `kind <kind> is not implemented by ankka-gcp <version>` |
| Moved | judged before "done" and before anything is observed, for a request whose status has ever said `Ready` or `Recovered` (it carries `account`): a status `account` that is not the settings', for every kind; a status `location` that is not the one asked, for a `bucket` only: `Failed`: `made in another account or location` |
| `Waiting` and `Failed` writes | carry forward `account`, `location`, `credentialGeneration`, `credentialReportedAt`, `recovered` and `outputs`; so a moved request's `Failed` keeps where the thing was made, every retry is judged moved again in the same words, and nothing is observed or made |
| `Recovered` or `Ready` | a thing found is `Recovered` when the status has neither its output nor a detail beginning `making `; otherwise `Ready` |
| Google Cloud refuses | `Failed`: Google Cloud's `error.message`; tried again every retry interval |
| Google Cloud cannot answer now | `Waiting`: `waiting on <what>`; again after 2, 4, 8 s, then backoff 5 s to 2 min |
| A missing or malformed parameter | `Failed`: `<parameter> is missing` or `<parameter> is not <what it must be>` |
| An `identity` that is not the one derived for the subject | `Failed`: `no identity <identity> was made for this subject` (a backup bucket's credential: the contract's words) |
| The subject's own identity, not there yet | `Waiting`: `waiting on the identity <identity>`, for every kind that names one |
| Removal | nothing |

## `identity`

1. `serviceAccounts.get` the derived id. Absent: `serviceAccounts.create` with the description.
   Present with another subject's description: `Failed` naming the id.
2. `serviceAccounts.getIamPolicy`; add `roles/iam.workloadIdentityUser` for
   `serviceAccount:<account>.svc.id.goog[<namespace>/<serviceAccount>]` when missing, and take that
   role from every other member of this account's clusters: the one named before, when a request comes
   to name another.
3. For each fulfilled `bucket` request of the same subject in the namespace: grant
   `roles/storage.objectUser` on its bucket when missing.
4. `Ready` or `Recovered` by the rule above (Every kind), outputs
   `identity` = the email, `serviceAccountAnnotations` = `iam.gke.io/gcp-service-account=<email>`.

## `bucket`

1. With `kmsKey`: `projects.serviceAccount.get` (Cloud Storage's agent); grant it
   `roles/cloudkms.cryptoKeyEncrypterDecrypter` on the key when missing.
2. `buckets.get` the derived name. Absent: `buckets.insert` with every setting. Ours: `buckets.patch`
   the settings that differ; a different location is `Failed` (moved). Another project's, or 403:
   `Failed`: `the bucket name <name> is held outside this account`, followed, on a 403, by
   ` (Google Cloud says: <its reason>)`: a role the provider lacks is refused in the same way, and only
   the reason tells them apart.
3. Settings: location; versioning; soft delete (`softDeleteDays` × 86400 seconds, 0 for none);
   CORS (the origins, `GET`, `PUT`, `HEAD`, any request header, `ETag` exposed, 3600 s) or none;
   one lifecycle rule deleting a noncurrent version after `noncurrentVersionDays`, or none; the
   default KMS key or none; uniform bucket-level access on; public access prevention `enforced`,
   or `inherited` when `public`; the labels.
4. `public`: `buckets.setIamPolicy` adds `allUsers` `roles/storage.objectViewer`; not public:
   removes it.
5. Grant the subject's identity `roles/storage.objectUser` on the bucket when that account exists:
   Google Cloud returns it, or the subject's `identity` request in the cluster is `Ready` or
   `Recovered`.
6. `Ready` or `Recovered`, outputs `bucket`, `endpoint` = `https://storage.googleapis.com`,
   `region` = `auto`, and `publicUrl` = `https://storage.googleapis.com/<bucket>` when public.

## `bucket-credential`

Research R6 is the protocol. Before it: each named bucket must exist and carry the request's
subject in its labels (`Waiting` for one not there yet; `Failed`: `the bucket <name> was not made
for this subject` otherwise), and the identity must exist (`Waiting`). Outputs: `secretName`.

| `status.credentialGeneration` | Secret | Does | Answers |
|---|---|---|---|
| absent (no status, or one that is `Waiting` or `Failed`) | there (probe 409) | nothing made | `Ready`, generation = the spec's, no report time |
| absent | absent | grant on each bucket; make a key; `create` the Secret; on `Created` end every other active key | `Ready`, generation, report time = the key's `timeCreated` |
| absent | written in between (409 on the real create) | end only the key just made | as the first row |
| below the spec's | any | grant; make a key; `patch` the Secret, `create` it when the patch finds none | `Ready`, new generation, report time |
| at the spec's | any | grant on a bucket newly named; past grace + 1 min from a report time, end every active key made before the one in place | unchanged |

Another `bucket-credential` request naming the identity: checked only in the first three rows. The
holder is the request with a credential generation in its status, else the older by
`creationTimestamp`, then by name; the other is `Failed`: `the identity <identity> already has the
storage credential of <namespace>/<name>`.

A Secret the API server refuses to write, because it is immutable or an admission policy forbids it, is
`Failed`: `patching the Secret <namespace>/<name>: the API server answered <code>`, or `offering` for
one that is not there, tried again every retry interval. It is asked by a dry run before a credential
is made, so none is spent; one refused only when it is written is ended at once. An answer that does
not say whether it was written (a timeout, a 5xx) ends nothing, nor does a refusal that follows one. What the credential in place replaced ends at its own grace all the same.

A request done at its generation, with only an ending owed, says nothing new whatever Google Cloud
answers: the ending is tried again.

The Secret has the label `app.kubernetes.io/managed-by: ankka-gcp`, type `Opaque`, entries
`ANKKA_S3_ACCESS_KEY` (the key's access id) and `ANKKA_S3_SECRET_KEY`.

## `secret-access`

1. The identity must be the subject's own (`Failed` otherwise) and exist (`Waiting` until it does).
2. Find or make the custom roles `ankkaSecretCreator` and `ankkaSecretOwner`.
3. `projects.getIamPolicy` (version 3); set the identity's three bindings to what `own` and `read`
   ask (research R9); `projects.setIamPolicy` with the etag. A conflict is another pass.
4. `Ready`, no outputs.

## `secret-sync`

1. For each entry: `versions/latest:access`. A value, or none (404, disabled, destroyed).
2. `create` the Secret with the values; on 409, merge `patch` it, an entry with no value as `null`.
3. `Ready`, outputs `entryGeneration` = the parameter's.

## `wrapping-key`

1. The identity must be the subject's own (`Failed` otherwise) and exist (`Waiting` until it does).
2. `cryptoKeys.getIamPolicy`; add `roles/cloudkms.cryptoKeyEncrypterDecrypter` for the identity
   when missing; `cryptoKeys.setIamPolicy`. A key that does not exist is `Failed` with Google
   Cloud's reason: the provider makes no key.
3. `Ready`, outputs `key` = the parameter's.

## The calls, all of them

| API | Methods |
|---|---|
| Cloud Storage JSON | `buckets.get`, `buckets.insert`, `buckets.patch`, `buckets.getIamPolicy`, `buckets.setIamPolicy`, `projects.serviceAccount.get`, `projects.hmacKeys.create`, `projects.hmacKeys.list`, `projects.hmacKeys.update` |
| IAM | `projects.serviceAccounts.get`, `.create`, `.getIamPolicy`, `.setIamPolicy`, `projects.roles.get`, `projects.roles.create` |
| Resource Manager | `projects.get`, `projects.getIamPolicy`, `projects.setIamPolicy` |
| Secret Manager | `projects.secrets.versions.access` |
| Cloud KMS | `cryptoKeys.getIamPolicy`, `cryptoKeys.setIamPolicy` |

No method that deletes is in the port. `NoDeleteSuite` fails on an HTTP `DELETE` anywhere in
`google/` or `cluster/`.
