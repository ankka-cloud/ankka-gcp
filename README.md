# ankka-gcp

The cloud provider for Google Cloud of an [ankka](https://github.com/ankka-cloud/ankka)
installation: one process that makes, in a Google Cloud project, what the installation's services
need there.

ankka's operator holds no power in a cloud account and carries no cloud client. When a service needs
something in the installation's cloud account, the operator writes a request, a `CloudResource`, and
a provider answers it. ankka defines the resource, the kinds of request and what an answer must say,
on [docs.ankka.cloud/platform/cloud-provider](https://docs.ankka.cloud/platform/cloud-provider/).
This provider answers ankka 0.21.0's requests for Google Cloud.

| Request kind | What the provider makes in Google Cloud |
|---|---|
| an identity for a service | a service account, bound to the service's Kubernetes ServiceAccount by Workload Identity |
| access to secrets | the identity's grant on the Secret Manager secrets named |
| a Secret kept in step | a Kubernetes Secret patched from a project's Secret Manager entries |
| a bucket | a Cloud Storage bucket, closed to anyone unless the request asks for a public one |
| a credential on a bucket | an HMAC key for the identity, written once into a Kubernetes Secret |
| a wrapping key | the identity's grant on a Cloud KMS key |

The provider deletes nothing, in the Google Cloud project or in the cluster. Removing what it made is
an administrator's act. What else it does not do is in [docs/limitations.md](docs/limitations.md).

## The power it holds

To answer those requests the provider's Google service account creates service accounts and their
keys, sets IAM policy, and creates and grants buckets. Together that is owner-equivalent power on the
Google Cloud project. It is why the provider is a process of its own and the operator does not hold
it: a compromise of the operator must not be a compromise of the cloud account.

Inside the cluster its grant is as narrow as the operator's: it reads `CloudResource`s, writes their
status, and may `create` and `patch` Secrets without ever being able to read one. It runs under
Workload Identity and takes no key file; it refuses to start when it is given one.

**Install it only in a Google Cloud project that holds nothing but the installation.**

## Installing

You need a GKE cluster with Workload Identity, ankka 0.21.0 on it with its `cloud-provider`
component, and an administrator's sign-in to the Google Cloud project. Below, `PROJECT` is the
project's id and `KEY` the full name of the wrapping key, if the installation has one
(`projects/…/locations/…/keyRings/…/cryptoKeys/…`).

### 1. The interfaces it calls

```bash
gcloud services enable --project PROJECT \
  storage.googleapis.com iam.googleapis.com iamcredentials.googleapis.com \
  cloudresourcemanager.googleapis.com secretmanager.googleapis.com cloudkms.googleapis.com
```

An organisation policy that forbids what the provider does must not reach the project:
`constraints/storage.restrictAuthTypes` for HMAC keys,
`constraints/iam.disableServiceAccountCreation`, and, when services are to have public buckets,
`constraints/storage.publicAccessPrevention` and domain-restricted sharing
(`constraints/iam.allowedPolicyMemberDomains`), which refuses a grant to anyone outside the domain.

### 2. Its Google service account

```bash
gcloud iam service-accounts create ankka-gcp --project PROJECT \
  --display-name "ankka's cloud provider"
```

### 3. Its roles

These are Google's own roles, so that they can be read and audited by name. They are broader than the
calls the provider makes: several could delete, and the provider has no such call.

| Role | On | For |
|---|---|---|
| `roles/storage.admin` | the project | make and change buckets, and set who may use them |
| `roles/storage.hmacKeyAdmin` | the project | make, list and deactivate storage credentials |
| `roles/iam.serviceAccountAdmin` | the project | make service accounts, and bind a ServiceAccount to one |
| `roles/resourcemanager.projectIamAdmin` | the project | write which secrets an identity may reach |
| `roles/iam.roleAdmin` | the project | find or make the two roles those grants use |
| `roles/secretmanager.secretAccessor` | the project's secrets whose id starts `p_` | read a project secret's entries to keep a Secret in step; never a service's own secrets |
| `roles/cloudkms.admin` | the wrapping key | let an identity, or Cloud Storage, use the key |

```bash
SA=serviceAccount:ankka-gcp@PROJECT.iam.gserviceaccount.com
NUMBER=$(gcloud projects describe PROJECT --format='value(projectNumber)')

gcloud projects add-iam-policy-binding PROJECT --member $SA --condition None --role roles/storage.admin
gcloud projects add-iam-policy-binding PROJECT --member $SA --condition None --role roles/storage.hmacKeyAdmin
gcloud projects add-iam-policy-binding PROJECT --member $SA --condition None --role roles/iam.serviceAccountAdmin
gcloud projects add-iam-policy-binding PROJECT --member $SA --condition None --role roles/resourcemanager.projectIamAdmin
gcloud projects add-iam-policy-binding PROJECT --member $SA --condition None --role roles/iam.roleAdmin
gcloud projects add-iam-policy-binding PROJECT --member $SA --role roles/secretmanager.secretAccessor \
  --condition "title=project-secrets,expression=resource.name.startsWith(\"projects/$NUMBER/secrets/p_\")"

# Only when the installation names a wrapping key:
gcloud kms keys add-iam-policy-binding KEY --member $SA --role roles/cloudkms.admin
```

### 4. Its binding to the cluster

```bash
gcloud iam service-accounts add-iam-policy-binding ankka-gcp@PROJECT.iam.gserviceaccount.com \
  --project PROJECT --role roles/iam.workloadIdentityUser \
  --member "serviceAccount:PROJECT.svc.id.goog[ankka-cloud-provider/ankka-cloud-provider]"
```

### 5. The workload

Name the cloud in the installation's `ankka-platform` ConfigMap, as ankka's
[GKE page](https://docs.ankka.cloud/platform/install-gke/) says: `cloudProvider: gcp`,
`cloudAccount: PROJECT` and `cloudLocation`. Then add the provider beside ankka's component, in the
overlay:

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
        value: ankka-gcp@PROJECT.iam.gserviceaccount.com
```

Without kustomize, take `ankka-gcp-<version>.yaml` from the
[release](https://github.com/ankka-cloud/ankka-gcp/releases), set its one annotation to the same
value, and apply it. It holds the Deployment and the ServiceAccount, and nothing of ankka's.

```bash
kubectl -n ankka-cloud-provider rollout status deployment/ankka-gcp
kubectl get cloudresources -A
```

### Its own setting

`ANKKA_GCP_RETRY_INTERVAL` (default `5m`), on the Deployment: how often a request that failed is tried
again though nobody changed it. Everything else it reads is ankka's, from the ConfigMap `ankka-cloud`.

## What is left to an administrator

**The limit of ten storage credentials.** Google Cloud keeps at most ten HMAC keys for one service
account. The provider deactivates a replaced one and never deletes it, so the tenth replacement is
answered `Failed`, naming the identity. Delete the inactive ones, and the request is fulfilled at its
next try:

```bash
gcloud storage hmac list --project PROJECT --service-account IDENTITY --long \
  --filter 'state=INACTIVE' --format 'value(accessId)' | xargs -n1 gcloud storage hmac delete --project PROJECT
```

**Cleaning up.** A service that is deleted leaves its bucket, its service account, its credential and
its grants. Buckets the provider made are labelled `ankka-managed-by=ankka-gcp` with the project and
the service; service accounts have an id that starts `ak-` and a description that names theirs.

## Building

```bash
sbt test                      # every suite; the cluster suite needs Docker
sbt scalafmtAll scalafmtSbt   # format
just check                    # the features, the glossary and the specs that name them
just models                   # the models, after `npm ci --prefix models`
just hooks                    # the commit hooks, once per clone
```

Scala 3.9.0 on JDK 21. The ankka release whose contract the provider implements is `V.ankka` in
`project/Dependencies.scala`; ankka's own files are in `contract/`, copied by
`scripts/contract-sync.sh`. How the provider is held to a real Google Cloud project each night is in
[docs/nightly.md](docs/nightly.md).

## Releasing

Only a `v*` tag publishes anything: one image, under that version and no other tag, and the install
file that names it.

Apache-2.0, as ankka.
