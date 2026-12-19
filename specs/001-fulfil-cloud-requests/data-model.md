# Data model: Fulfil an installation's cloud requests on Google Cloud

The provider stores nothing. These are the shapes it reads, decides over and writes.

## The request and its status (`ankka.gcp.contract`)

ankka's, restated. The vendored `contract/cloudresource.yaml` is the authority; `ContractShapeSuite`
holds these to it.

| Type | Fields |
|---|---|
| `CloudRequest` | `namespace`, `name`, `generation: Long`, `resourceVersion`, `spec: Spec`, `status: Option[Status]` |
| `Spec` | `provider`, `kind`, `subject: Subject`, `credentialGeneration: Long` (0 when absent), `parameters: Map[String, String]` |
| `Subject` | `project`, `service` (empty for a project's own request) |
| `Status` | `observedGeneration: Option[Long]`, `phase`, `detail: Option[String]`, `account: Option[String]`, `location: Option[String]`, `credentialGeneration: Option[Long]`, `credentialReportedAt: Option[Instant]`, `recovered: Boolean`, `providerVersion`, `outputs: Map[String, String]` |
| `Kind` | `identity`, `secret-access`, `secret-sync`, `bucket`, `bucket-credential`, `wrapping-key`; anything else is `Unknown(text)` |
| `Phase` | `Waiting`, `Ready`, `Recovered`, `Failed` |

Rules:

- `acknowledged` = `status.observedGeneration` is `generation`.
- `done` = acknowledged and `Ready` or `Recovered`.
- A status is written whole, in one write, with `observedGeneration` = the generation decided on.
- `recovered` once true stays true for later generations of the same request.
- `detail` never holds a value, a key's secret or a token.
- `account` and `location` are set at the first `Ready` or `Recovered` and say where the thing
  was made from then on; a status without them has never been fulfilled.
- A `Waiting` or `Failed` write carries forward `account`, `location`, `credentialGeneration`,
  `credentialReportedAt`, `recovered` and `outputs` from the status it replaces.
- A detail that begins `making ` says the provider saw the thing absent and set out to make it;
  it is kept as a prefix until the request is `Ready`.

Parameters are parsed once per kind into a typed ask, and a parameter missing or malformed is
`Failed` naming it:

| Kind | Ask |
|---|---|
| identity | `serviceAccount` |
| secret-access | `identity`, `own: Vector[String]`, `read: Vector[String]` |
| secret-sync | `secretName`, `entries: Vector[(name, id)]`, `entryGeneration: Long` |
| bucket | `purpose: Service \| Backup`, `location`, `versioning`, `softDeleteDays: Int`, `corsOrigins`, `kmsKey: Option`, `namePrefix`, `noncurrentVersionDays: Option[Int]`, `name: Option`, `public: Boolean` |
| bucket-credential | `buckets: Vector[String]` (from `bucket` or `buckets`, never both), `identity`, `secretName` |
| wrapping-key | `identity`, `key` |

## Settings

| Field | From | Rule |
|---|---|---|
| `provider` | `ANKKA_CLOUD_PROVIDER` | must be `gcp`, else refuse to start naming it |
| `account` | `ANKKA_CLOUD_ACCOUNT` | required |
| `location` | `ANKKA_CLOUD_LOCATION` | required |
| `kmsKey` | `ANKKA_CLOUD_KMS_KEY` | optional; read and shown in the start-up log line, used by no decision: a bucket's key arrives in its request's `kmsKey` and a wrapping key in `key` |
| `rotationGrace` | `ANKKA_CLOUD_ROTATION_GRACE` | a duration in the grammar of ankka's `CloudSettings.read` (`30s`, `2m`, `1h`), default `1h` |
| `retryInterval` | `ANKKA_GCP_RETRY_INTERVAL` | the provider's own, same grammar, default `5m` |
| `version` | the build | `ankka-gcp <version>` |

`ANKKA_CLOUD_ACKNOWLEDGEMENT_BOUND` is in the ConfigMap and is the operator's; the provider
ignores it.

## What is observed (`plan.Observed`)

One case per kind, gathered by the executor before the decision, each field what Google Cloud or
the cluster held at that moment.

| Kind | Observed |
|---|---|
| every kind | `projectNumber`; for a kind naming an identity, the subject's own identity as R7 derives it |
| identity | the service account under the derived id (absent, or its email and description); whether the ServiceAccount's member is bound; the subject's fulfilled bucket requests' bucket names; which of those the identity is granted on |
| bucket | the bucket under the derived name (absent, ours with its settings, or held outside); whether the subject's identity exists (in Google Cloud, or by its `identity` request being `Ready` or `Recovered`) and is granted; when `kmsKey` is set, whether Cloud Storage's agent may use it |
| bucket-credential | each named bucket (absent, or its labels and whether the identity is granted); whether the identity exists; the identity's keys (`id`, `timeCreated`, `active`); other `bucket-credential` requests naming the identity, each with its `creationTimestamp` and whether its status has a credential generation; with no credential generation in the status, whether the Secret is there (the probe) |
| secret-access | whether the identity exists; the two custom roles (present or not); the identity's `ankka-own` and `ankka-read` bindings and their prefixes |
| secret-sync | nothing ahead of the decision: the values are read by the action that writes them |
| wrapping-key | whether the identity exists and may use the key |

## Actions (`plan.Action`)

Inert data; `Executor` performs each through a port. None deletes.

| Action | Port call |
|---|---|
| `MakeIdentity(id, description)` | IAM `serviceAccounts.create` |
| `BindServiceAccount(email, member)` | IAM `serviceAccounts.setIamPolicy` |
| `MakeBucket(name, settings, labels)` / `ChangeBucket(name, settings)` | Storage `buckets.insert` / `buckets.patch` |
| `GrantOnBucket(bucket, member, role)` / `RevokeOnBucket(...)` | Storage `buckets.setIamPolicy` |
| `GrantOnKey(key, member, role)` | KMS `cryptoKeys.setIamPolicy` |
| `IssueCredential(identity, secret, Offer(endOnCreated: ids) \| Replace)` | Storage `hmacKeys.create`, then `Cluster.createSecret` or `patchSecret` (`createSecret` when the patch finds none); an offer taken makes `endOnCreated` inactive; an offer refused makes only the key just made inactive |
| `Acknowledge(thing)` | `Cluster.writeStatus`: `Waiting`, `making <thing>`, before the first action of a decision that makes an identity or a bucket observed absent |
| `EndCredentials(ids)` | Storage `hmacKeys.update` inactive |
| `MakeRole(id, permissions)` | IAM `projects.roles.create` |
| `SetSecretBindings(identity, own, read)` | Resource Manager `projects.setIamPolicy` |
| `SyncSecret(namespace, name, entries)` | Secret Manager `versions.access` per entry, then `Cluster.createSecret` or `patchSecret` |

`IssueCredential` and `SyncSecret` are the two actions that hold a secret value; it never leaves
the executor.

## A decision

`Plan.decide(request, settings, observed, now): Decision`

When to look at a request again though nothing changes (a grace's end, a retry) follows from the
status that was written, so the executor works it out from that and the decision does not carry it.

| Field | Meaning |
|---|---|
| `actions` | what to perform, in order; none depends on another's outcome (the one conditional step, ending other keys only when an offer is taken, is inside `IssueCredential`) |
| `report` | the status to write once the actions succeeded, or a function from an action's outcome to it (`IssueCredential`: created or already there, and the key's `timeCreated`) |

## A storage credential's states

```text
made ──offered and taken, or written──▶ in place ──a newer one reported, grace + 1 min──▶ ended
  │                                                                                        (inactive, kept)
  └─offer refused (the Secret was there) ─────────────────────────────────────────────────▶ ended at once
  └─never written (a stop) ── ended with the others at the next report's grace ───────────▶ ended
```

Which one is in place is never stored: it is the newest made at or before the status's
`credentialReportedAt`, and unknown when the status has none. A key never written is ended at once
when its request's first offer is taken; with a credential generation in place, or when the
Secret was found already there, it is ended with the next rotation's grace (FR-028).

## What the provider marks as its own

| Thing | Mark |
|---|---|
| service account | id `ak-…`, description `ankka-gcp <namespace> <project>/<service>` |
| bucket | labels `ankka-managed-by=ankka-gcp`, `ankka-project`, `ankka-service`, `ankka-purpose` |
| custom roles | ids `ankkaSecretCreator`, `ankkaSecretOwner` |
| IAM bindings on the project | condition titles `ankka-own`, `ankka-read` |
| Secret it creates | label `app.kubernetes.io/managed-by: ankka-gcp` |
