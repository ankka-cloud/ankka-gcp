# Contract: the install, the settings and the release

What an administrator is given and what the provider asks of its surroundings.

## What ankka's `cloud-provider` component gives (ankka's, vendored under `contract/`)

Four files, `kustomization.yaml` among them, so `contract/cloud-provider` is itself a component an
overlay names. Namespace `ankka-cloud-provider`; ServiceAccount `ankka-cloud-provider`; ClusterRole and binding
(`cloudresources` get/list/watch; `cloudresources/status` get/update/patch; `secrets`
create/patch); ConfigMap `ankka-cloud` with `ANKKA_CLOUD_PROVIDER`, `_ACCOUNT`, `_LOCATION`,
`_KMS_KEY`, `_ACKNOWLEDGEMENT_BOUND`, `_ROTATION_GRACE`.

## What this repository's component adds (`kustomization/components/provider`)

| Object | Content |
|---|---|
| `Deployment` `ankka-gcp` in `ankka-cloud-provider` | one replica, `Recreate`; `serviceAccountName: ankka-cloud-provider`; image `ankka-gcp:0.0.0` (an overlay's `images` names the registry and version); `envFrom` ConfigMap `ankka-cloud`; `ANKKA_GCP_RETRY_INTERVAL: 5m`; readiness `/ready` and liveness `/live` on port 8080; non-root, read-only root filesystem, no added capabilities; requests 100m and 256Mi |
| a patch to ServiceAccount `ankka-cloud-provider` | annotation `iam.gke.io/gcp-service-account: SET` |

Nothing else: no Role, no binding, no Secret, no ConfigMap, no volume. `InstallSuite` renders the
component over the vendored one and holds it to this table, and fails on any key material or any
field named `GOOGLE_APPLICATION_CREDENTIALS`.

An administrator's overlay:

```yaml
components:
  - github.com/ankka-cloud/ankka//kustomization/components/cloud-provider?ref=v0.21.0
  - github.com/ankka-cloud/ankka-gcp//kustomization/components/provider?ref=v<version>
images:
  - name: ankka-gcp
    newName: ghcr.io/ankka-cloud/ankka-gcp
    newTag: "<version>"
patches:
  - target: { kind: ServiceAccount, name: ankka-cloud-provider }
    patch: |
      - op: replace
        path: /metadata/annotations/iam.gke.io~1gcp-service-account
        value: <the provider's Google service account>
```

The kustomize route sets `images` by hand, as above. Without kustomize, the release's
`ankka-gcp-<version>.yaml` names the image at that version and leaves the one annotation to set.
It holds exactly two objects, the Deployment and the annotated ServiceAccount: it is the test
overlay's render with ankka's own objects filtered out, so applying it never overwrites an
installation's `ankka-cloud` ConfigMap, its namespace or its grant. `InstallSuite` asserts that.

## Starting

| Condition | Behaviour |
|---|---|
| `ANKKA_CLOUD_PROVIDER` is not `gcp` | exit 1: `ANKKA_CLOUD_PROVIDER is "<value>"; this is the provider for "gcp"` |
| `ANKKA_CLOUD_ACCOUNT` or `ANKKA_CLOUD_LOCATION` empty | exit 1 naming the variable |
| `ANKKA_CLOUD_ROTATION_GRACE` or `ANKKA_GCP_RETRY_INTERVAL` not a duration (`30s`, `2m`, `1h`, as ankka's `CloudSettings.read` takes them) | exit 1 naming it |
| `GOOGLE_APPLICATION_CREDENTIALS` set | exit 1: the provider takes no key file |
| otherwise | `/live` answers at once; `/ready` answers once the watch has listed every request |

A log line per pass: the request's namespace and name, its kind, the phase written and the detail.
Never a value.

## The README's roles

On the installation's Google Cloud project, to the provider's Google service account:

| Role | For |
|---|---|
| `roles/storage.admin` | make and change buckets, set their IAM policy |
| `roles/storage.hmacKeyAdmin` | make, list and deactivate storage credentials |
| `roles/iam.serviceAccountAdmin` | make service accounts, bind a ServiceAccount to one |
| `roles/resourcemanager.projectIamAdmin` | write the secret bindings on the project |
| `roles/iam.roleAdmin` | find or make the two custom roles |
| `roles/secretmanager.secretAccessor`, conditioned on `p_` | read a project's entries to sync them; never a service's secret |
| `roles/cloudkms.admin` on the wrapping key only | set the key's IAM policy |

And on the provider's own service account, to the cluster's ServiceAccount:
`roles/iam.workloadIdentityUser` for
`serviceAccount:<project>.svc.id.goog[ankka-cloud-provider/ankka-cloud-provider]`.

The README says: these are owner-equivalent; they are broader than the calls the provider makes;
install it only in a project that holds nothing but the installation; the APIs that must be on
(Cloud Storage, IAM, Resource Manager, Secret Manager, KMS, IAM Credentials); the organisation
policies that must not be enforced (`storage.restrictAuthTypes` against HMAC,
`iam.disableServiceAccountCreation`, and, when public buckets are wanted,
`storage.publicAccessPrevention` and domain-restricted sharing); and what stays the administrator's: removing ended storage credentials, and cleaning the
project.

## The release

| Trigger | Publishes |
|---|---|
| a `v*` tag | `ghcr.io/ankka-cloud/ankka-gcp:<version>` for amd64 and arm64, and no other tag; a GitHub release with `ankka-gcp-<version>.yaml` |
| anything else | nothing |

The job refuses a dirty tree, a version that is not the tag's, and a package that is not publicly
pullable (the first publish is made public by hand once).
