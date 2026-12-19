# The nightly run

Each night, and whenever a maintainer asks, `.github/workflows/nightly.yml` holds the provider to a
real Google Cloud project: it builds the image of the commit, makes a GKE cluster, installs ankka's
definitions and the provider as the README says, and runs two suites against them.

- **ankka's own**, `CloudProviderClusterFeatures`, in its external mode, at the ankka release this
  provider answers: the same scenarios every provider is held to.
- **This repository's**, `features/fulfilment/`, which writes the requests ankka's operator does not
  write yet and finds out in Google Cloud itself what came of them: an ended credential refused, a
  secret read as the service's identity, a key wrapped. What cannot be posed to a real cluster is
  named in the run's summary, with the reason, and runs offline on every pull request.

It removes its cluster whatever happened, and begins by sweeping what earlier runs left, since the
provider deletes nothing. It is never started by a pull request or a push.

```bash
gh workflow run nightly.yml --ref <branch>
gh run watch
```

## What names the project

Nothing in this repository. The workflow reads nine repository variables, keeps their values out of
its log, and fails if a tracked file holds one. There is no secret: it proves to Google Cloud which
repository and branch it runs for, and holds no key.

| Variable | Names |
|---|---|
| `NIGHTLY_ACCOUNT` | the project's id |
| `NIGHTLY_ACCOUNT_NUMBER` | its number |
| `NIGHTLY_LOCATION` | the region buckets are made in |
| `NIGHTLY_ZONE` | the zone the cluster is made in |
| `NIGHTLY_WORKLOAD_IDENTITY_PROVIDER` | the federation provider, in full: `projects/…/locations/global/workloadIdentityPools/…/providers/…` |
| `NIGHTLY_WORKFLOW_IDENTITY` | the service account the workflow acts as |
| `NIGHTLY_PROVIDER_IDENTITY` | the service account the provider runs as |
| `NIGHTLY_REGISTRY` | the Artifact Registry repository for the image under test: `<region>-docker.pkg.dev/<project>/<name>` |
| `NIGHTLY_KMS_KEY` | the wrapping key, in full, in a key ring in `NIGHTLY_LOCATION` |

## Preparing a project, once

Use a project that holds nothing else, with a budget alert on it. **The sweep removes every bucket and
service account a provider made, so never do this to a project that holds an installation**: the label
below is what it goes by, and it refuses a project without it.

```bash
PROJECT=…            # the project's id
REGION=…             # NIGHTLY_LOCATION
REPOSITORY=ankka-cloud/ankka-gcp
NUMBER=$(gcloud projects describe $PROJECT --format='value(projectNumber)')
WORKFLOW=nightly-workflow@$PROJECT.iam.gserviceaccount.com
PROVIDER=ankka-gcp@$PROJECT.iam.gserviceaccount.com

gcloud projects update $PROJECT --update-labels ankka-nightly=true
gcloud services enable --project $PROJECT \
  storage.googleapis.com iam.googleapis.com iamcredentials.googleapis.com sts.googleapis.com \
  cloudresourcemanager.googleapis.com secretmanager.googleapis.com cloudkms.googleapis.com \
  container.googleapis.com artifactregistry.googleapis.com logging.googleapis.com
```

**Who the workflow is.** Only this repository's `main`, and a run a person started, may sign in. A run
started by hand on a branch carries that branch's name, so the condition is on the event.

```bash
gcloud iam workload-identity-pools create github --project $PROJECT --location global
gcloud iam workload-identity-pools providers create-oidc github --project $PROJECT \
  --location global --workload-identity-pool github \
  --issuer-uri https://token.actions.githubusercontent.com \
  --attribute-mapping 'google.subject=assertion.sub,attribute.repository=assertion.repository' \
  --attribute-condition "assertion.repository == '$REPOSITORY' && (assertion.event_name == 'workflow_dispatch' || (assertion.event_name == 'schedule' && assertion.ref == 'refs/heads/main'))"

gcloud iam service-accounts create nightly-workflow --project $PROJECT
gcloud iam service-accounts add-iam-policy-binding $WORKFLOW --project $PROJECT \
  --role roles/iam.workloadIdentityUser \
  --member "principalSet://iam.googleapis.com/projects/$NUMBER/locations/global/workloadIdentityPools/github/attribute.repository/$REPOSITORY"
```

**What the workflow may do**: make and remove clusters, push the image, read and act in what the
provider made as whoever it was made for, read the log of calls, and sweep.

```bash
for role in container.admin artifactregistry.repoAdmin storage.admin storage.hmacKeyAdmin \
  secretmanager.admin iam.serviceAccountAdmin iam.serviceAccountTokenCreator iam.serviceAccountUser \
  resourcemanager.projectIamAdmin logging.viewer; do
  gcloud projects add-iam-policy-binding $PROJECT --member serviceAccount:$WORKFLOW \
    --condition None --role roles/$role
done
```

**What the provider may do** is what the README says, and nothing more. Follow its steps 2, 3 and 4
for `$PROVIDER`, the wrapping key's role included.

**What the runs use and never remove**:

```bash
gcloud artifacts repositories create nightly --project $PROJECT --location $REGION \
  --repository-format docker
gcloud kms keyrings create nightly --project $PROJECT --location $REGION
gcloud kms keys create wrapping --project $PROJECT --location $REGION --keyring nightly \
  --purpose encryption
gcloud kms keys add-iam-policy-binding wrapping --project $PROJECT --location $REGION \
  --keyring nightly --member serviceAccount:$WORKFLOW --role roles/cloudkms.admin
```

A cluster's nodes pull the image as the project's default compute service account, which needs
`roles/artifactregistry.reader` on the project where an organisation policy does not grant it.

Then set the nine variables, on the repository and never in it:

```bash
gh variable set NIGHTLY_ACCOUNT --repo $REPOSITORY --body "$PROJECT"   # and the other eight
```

## Without a cloud

ankka's half can be rehearsed on this machine, with no account: a k3s cluster prepared by the run's
own script, and the provider over the stand-in for Google Cloud the suites use.

```bash
git clone --branch v0.21.0 https://github.com/ankka-cloud/ankka /tmp/ankka
ANKKA_CHECKOUT=/tmp/ankka sbt 'provider/Test/runMain ankka.gcp.tools.Rehearsal /tmp/k3s.yaml'

# once it says it is rehearsing, in another terminal, in /tmp/ankka:
ANKKA_CLOUD_PROVIDER=gcp ANKKA_CLOUD_ACCOUNT=acme-test ANKKA_CLOUD_LOCATION=europe-west2 \
ANKKA_CLOUD_ROTATION_GRACE=20s \
  sbt -Dankka.cloud.external=/tmp/k3s.yaml 'controlPlane/testOnly *CloudProviderClusterFeatures'
```

## When a run fails

- The summary lists each scenario that failed, and the job's log holds the failure and the provider's
  own log. The reports uploaded with the run have the project's names taken out.
- A scenario of ankka's that fails for a reason in ankka is an issue for ankka, with an entry in
  `notes/ankka-requests.md`. Its suite is never changed here.
- What a run left is swept by the next one. To see what would go:
  `scripts/nightly/sweep.sh --dry-run`, with the variables above in the environment.
