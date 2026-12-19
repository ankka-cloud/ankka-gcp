# Contract: the nightly run

`.github/workflows/nightly.yml`. On `schedule` (once a night) and `workflow_dispatch` (any branch).
Never on `pull_request` or `push`. `concurrency: { group: nightly, cancel-in-progress: false }`.
Permissions: `contents: read`, `id-token: write`.

## Repository variables (names only; no value is in the tree)

| Variable | Is |
|---|---|
| `NIGHTLY_ACCOUNT` | the test account's id |
| `NIGHTLY_ACCOUNT_NUMBER` | its number |
| `NIGHTLY_LOCATION` | where buckets and the cluster are made |
| `NIGHTLY_ZONE` | the cluster's zone |
| `NIGHTLY_WORKLOAD_IDENTITY_PROVIDER` | the federation provider the workflow signs in through |
| `NIGHTLY_WORKFLOW_IDENTITY` | the Google service account the workflow acts as |
| `NIGHTLY_PROVIDER_IDENTITY` | the Google service account the provider runs as, holding the README's roles |
| `NIGHTLY_REGISTRY` | the Artifact Registry repository the candidate image is pushed to |
| `NIGHTLY_KMS_KEY` | the wrapping key, in a key ring in `NIGHTLY_LOCATION` |

There is no repository secret. `workflows-check.py` in CI fails a workflow that reads
`secrets.` other than `GITHUB_TOKEN`, that signs in to Google Cloud under `pull_request`, or that
names a Google credential file.

## Steps

| # | Step | Fails the run |
|---|---|---|
| 1 | check out this repository at the commit under test, and ankka at `v<V.ankka>` | yes |
| 2 | sign in by Workload Identity Federation | yes |
| 3 | `tree-names-nothing.sh`: no variable's value appears in any tracked file | yes |
| 4 | `sweep.sh`, then `roles-check.sh`: `gcloud iam roles describe` for each role in `permissions.tsv` still holds the permissions listed | yes |
| 5 | build the image, push to `NIGHTLY_REGISTRY` tagged with the commit | yes |
| 6 | `cluster-up.sh`: a zonal Standard cluster, Workload Identity on, labelled `ankka-nightly`, named with the run's id | yes |
| 7 | `install.sh`: ankka's CRDs and `cloud-provider` component from the ankka checkout, the settings set to the test account with `ANKKA_CLOUD_ROTATION_GRACE=2m` and `ANKKA_CLOUD_KMS_KEY` empty (so ankka's plain bucket path stays plain; step 9 passes `NIGHTLY_KMS_KEY` as the `key` and `kmsKey` parameters of the requests it writes); this repository's component with the candidate image and the provider identity's annotation; wait for ready | yes |
| 8 | ankka's suite, in the ankka checkout: `sbt -Dankka.cloud.external=$KUBECONFIG 'controlPlane/testOnly *CloudProviderClusterFeatures'` with the `ANKKA_CLOUD_*` of step 7 in the environment, `ANKKA_CLOUD_KMS_KEY` empty | yes |
| 9 | this repository's suite: `sbt -Dankka.gcp.external=$KUBECONFIG 'provider/testOnly *FulfilmentCloudFeatures *InstallFeatures'` | yes |
| 10 | upload both suites' reports; write each scenario's result to the job summary | no |
| 11 | `cluster-down.sh`, `if: always()` | yes |

Steps 8 and 9 both run even when the first fails (`if: always()` after step 7 succeeded), so one
night shows everything that is wrong. The first step masks the value of every `NIGHTLY_*`
variable in the log (`::add-mask::`): the run's logs are public, and bucket names carry the test
account's id.

## The sweep

Runs as the workflow's identity, with `gcloud`. It refuses, removing nothing, unless the account
it is given is `NIGHTLY_ACCOUNT` and that project carries the label `ankka-nightly=true`, set
once when the test account is prepared: the marks below are the provider's own, and an
installation's project holds them too. Removes only:

| Thing | Told by |
|---|---|
| clusters | label `ankka-nightly` |
| buckets and their objects | label `ankka-managed-by=ankka-gcp` |
| service accounts, each of their HMAC keys made inactive and deleted first | id starts `ak-` and description starts `ankka-gcp ` |
| secrets in Secret Manager | label `ankka-nightly` (the suite puts it on what it makes) |
| members in the project's IAM policy and the test key's | a member that is one of the accounts above, or `deleted:` |
| images in `NIGHTLY_REGISTRY` | older than seven days |

It never removes: the two custom roles, the KMS key ring or key, the federation pool, either
identity, the registry. `sweep.sh --dry-run` prints what it would remove; the suite of the sweep
runs it against a listing fixture holding marked and unmarked things.

## The two worlds of step 9

`FulfilmentCloudFeatures` writes each scenario's requests under a namespace of the run, with
service names suffixed by the scenario's number, as ankka's suite does, so nothing an earlier
scenario left is mistaken for this one's. ankka's suite, run just before on the same account,
uses the project `shop` and services `reports-<n>`; so `CloudWorld` maps every project a feature
names to a project of the run that ankka's suite cannot use (`g<run number>-<project>`) and
derives every expected name from the mapped subject. It checks in Google Cloud itself:

| Scenario asks | Checked by |
|---|---|
| a credential reads or is refused by a bucket | an S3 request signed with the Secret's entries against `storage.googleapis.com`, retried for up to 90 s for a new key; for an ended one, from the grace's end for up to the one-minute margin and 4 min more, which is SC-003's five minutes with none to spare, so the time measured is recorded |
| an identity may or may not do something to a secret or a key | the call made with a token for that service account, by impersonation |
| a public bucket is read by anyone | an unsigned GET of `publicUrl` |
| the provider made no call that deletes | the test account's audit log for the provider's identity over the run, filtered to delete methods: none |
| a stop between two steps | offline only; nightly the provider's pod is deleted once mid-suite, by the workflow's identity, and every request still ends `Ready` |
| the provider runs as its workload identity and holds no Google key (`install.feature`) | the audit log's principal for the run's calls is `NIGHTLY_PROVIDER_IDENTITY`; the pod has no key volume or variable; the image's files hold no service account key |

Scenarios of `features/fulfilment/` a real cluster or account cannot pose, named with these
reasons in `FulfilmentCloudFeatures.ranOutside` and run offline only:

| Scenario | Why |
|---|---|
| a kind the provider does not know (`database`) | the CRD's enum refuses the request at the API server |
| the cloud account `acme-other` row of the moved outline | needs the provider restarted under other settings, in another account |
| a stale copy of a request | the informer cannot be made to deliver one |
| the stop-between-two-steps outline | the real process cannot be stopped at a named step |
| the trouble outline, and Google Cloud's refusals made to order | real trouble cannot be scripted |
| a bucket name held outside the account | needs a second account |
| a storage credential made and never written | a stop at a named step |
| the cloud provider never reads a secret | proved by the call record, and under k3s by the grant |
| acknowledged before anything else | an ordering inside one pass, not visible from outside |
| a secret written while the storage credential is being made | a race that cannot be made to order |
| the tenth storage credential | would leave ten keys on an identity every night; the limit's error is verified once by hand (research, verify 3) |

## What the test account holds before the first run

Made once by an administrator, as `docs/nightly.md` describes, none of it named in the tree: the
APIs on; the project's label `ankka-nightly=true`; the federation pool and provider, admitting this repository's `main` branch and its
manual dispatches; the workflow's identity with the roles to make and remove clusters, push
images, impersonate the service accounts the provider makes, read the audit log, and sweep; the
provider's identity with the README's roles and its Workload Identity binding; the registry; the
key ring and key.
