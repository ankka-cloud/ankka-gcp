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
| `NIGHTLY_KMS_KEY` | the wrapping key |

There is no repository secret. `workflows-check.py` in CI fails a workflow that reads
`secrets.` other than `GITHUB_TOKEN`, that signs in to Google Cloud under `pull_request`, or that
names a Google credential file.

## Steps

| # | Step | Fails the run |
|---|---|---|
| 1 | check out this repository at the commit under test, and ankka at `v<V.ankka>` | yes |
| 2 | sign in by Workload Identity Federation | yes |
| 3 | `tree-names-nothing.sh`: no variable's value appears in any tracked file | yes |
| 4 | `sweep.sh` | yes |
| 5 | build the image, push to `NIGHTLY_REGISTRY` tagged with the commit | yes |
| 6 | `cluster-up.sh`: a zonal Standard cluster, Workload Identity on, labelled `ankka-nightly`, named with the run's id | yes |
| 7 | `install.sh`: ankka's CRDs and `cloud-provider` component from the ankka checkout, the settings set to the test account with `ANKKA_CLOUD_ROTATION_GRACE=2m`; this repository's component with the candidate image and the provider identity's annotation; wait for ready | yes |
| 8 | ankka's suite, in the ankka checkout: `sbt -Dankka.cloud.external=$KUBECONFIG 'controlPlane/testOnly *CloudProviderClusterFeatures'` with the `ANKKA_CLOUD_*` of step 7 in the environment | yes |
| 9 | this repository's suite: `sbt -Dankka.gcp.external=$KUBECONFIG 'provider/testOnly *FulfilmentCloudFeatures *InstallFeatures'` | yes |
| 10 | upload both suites' reports; write each scenario's result to the job summary | no |
| 11 | `cluster-down.sh`, `if: always()` | yes |

Steps 8 and 9 both run even when the first fails (`if: always()` after step 7 succeeded), so one
night shows everything that is wrong.

## The sweep

Runs as the workflow's identity, with `gcloud`. Removes only:

| Thing | Told by |
|---|---|
| clusters | label `ankka-nightly` |
| buckets and their objects | label `ankka-managed-by=ankka-gcp` |
| service accounts (and so their HMAC keys) | id starts `ak-` and description starts `ankka-gcp ` |
| secrets in Secret Manager | label `ankka-nightly` (the suite puts it on what it makes) |
| members in the project's IAM policy and the test key's | a member that is one of the accounts above, or `deleted:` |
| images in `NIGHTLY_REGISTRY` | older than seven days |

It never removes: the two custom roles, the KMS key ring or key, the federation pool, either
identity, the registry. `sweep.sh --dry-run` prints what it would remove; the suite of the sweep
runs it against a listing fixture holding marked and unmarked things.

## The two worlds of step 9

`FulfilmentCloudFeatures` writes each scenario's requests under a namespace of the run, with
service names suffixed by the scenario's number, as ankka's suite does, so nothing an earlier
scenario left is mistaken for this one's. It checks in Google Cloud itself:

| Scenario asks | Checked by |
|---|---|
| a credential reads or is refused by a bucket | an S3 request signed with the Secret's entries against `storage.googleapis.com`, retried for up to 90 s for a new key and 4 min for an ended one |
| an identity may or may not do something to a secret or a key | the call made with a token for that service account, by impersonation |
| a public bucket is read by anyone | an unsigned GET of `publicUrl` |
| the provider made no call that deletes | the test account's audit log for the provider's identity over the run, filtered to delete methods: none |
| a stop between two steps | offline only; nightly the provider's pod is deleted once mid-suite and every request still ends `Ready` |

## What the test account holds before the first run

Made once by an administrator, as `docs/nightly.md` describes, none of it named in the tree: the
APIs on; the federation pool and provider, admitting this repository's `main` branch and its
manual dispatches; the workflow's identity with the roles to make and remove clusters, push
images, impersonate the service accounts the provider makes, read the audit log, and sweep; the
provider's identity with the README's roles and its Workload Identity binding; the registry; the
key ring and key.
