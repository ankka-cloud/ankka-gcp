#!/usr/bin/env bash
# Prepares a Google Cloud project for the nightly run, and sets the nine values the repository holds.
#
#   scripts/nightly/prepare.sh <project id> [region] [zone]
#
# Run once, by an owner of the project who is signed in with gcloud, and an administrator of the
# repository signed in with gh. Safe to run again: what is there is left. docs/nightly.md says what
# each piece is for. It writes nothing in the repository.
#
# NEVER a project that holds an installation: the label this sets is what lets the sweep remove every
# bucket and service account a provider made there.
set -euo pipefail
project=${1:?usage: scripts/nightly/prepare.sh <project id> [region] [zone]}
region=${2:-europe-west2}
zone=${3:-$region-a}
repository=ankka-cloud/ankka-gcp
workflow=nightly-workflow@$project.iam.gserviceaccount.com
provider=ankka-gcp@$project.iam.gserviceaccount.com
number=$(gcloud projects describe "$project" --format='value(projectNumber)')
export CLOUDSDK_CORE_PROJECT=$project

# An installation would show in its buckets. Refuse a project that has any a provider did not leave.
if [ "$(gcloud projects describe "$project" --format='value(labels.ankka-nightly)')" != true ] &&
  [ -n "$(gcloud storage buckets list --format='value(name)' --limit 1)" ]; then
  echo "$project holds buckets already and is not marked as the test project: use one that holds nothing" >&2
  exit 1
fi

say() { printf '\n== %s\n' "$*"; }
# Make a thing unless its `describe` finds it.
unless() { local found=$1; shift; if $found >/dev/null 2>&1; then echo "there already"; else "$@"; fi; }
grant() { # <member> <role> [condition]
  gcloud projects add-iam-policy-binding "$project" --member "$1" --role "$2" \
    --condition "${3:-None}" --format none
  echo "$2"
}

say "The interfaces"
gcloud services enable storage.googleapis.com iam.googleapis.com iamcredentials.googleapis.com \
  sts.googleapis.com cloudresourcemanager.googleapis.com secretmanager.googleapis.com \
  cloudkms.googleapis.com container.googleapis.com artifactregistry.googleapis.com logging.googleapis.com

say "The two identities"
for id in nightly-workflow ankka-gcp; do
  unless "gcloud iam service-accounts describe $id@$project.iam.gserviceaccount.com" \
    gcloud iam service-accounts create "$id"
done
# An account made a moment ago is not seen by a policy at once.
for _ in $(seq 12); do
  gcloud iam service-accounts get-iam-policy "$provider" >/dev/null 2>&1 &&
    gcloud iam service-accounts get-iam-policy "$workflow" >/dev/null 2>&1 && break
  sleep 5
done

say "Who may sign in as the workflow: this repository's main by schedule, or a run a person started"
unless "gcloud iam workload-identity-pools describe github --location global" \
  gcloud iam workload-identity-pools create github --location global
unless "gcloud iam workload-identity-pools providers describe github --location global --workload-identity-pool github" \
  gcloud iam workload-identity-pools providers create-oidc github --location global \
  --workload-identity-pool github --issuer-uri https://token.actions.githubusercontent.com \
  --attribute-mapping 'google.subject=assertion.sub,attribute.repository=assertion.repository' \
  --attribute-condition "assertion.repository == '$repository' && (assertion.event_name == 'workflow_dispatch' || (assertion.event_name == 'schedule' && assertion.ref == 'refs/heads/main'))"
gcloud iam service-accounts add-iam-policy-binding "$workflow" --role roles/iam.workloadIdentityUser --format none \
  --member "principalSet://iam.googleapis.com/projects/$number/locations/global/workloadIdentityPools/github/attribute.repository/$repository"

say "What the workflow may do"
for role in container.admin artifactregistry.repoAdmin storage.admin storage.hmacKeyAdmin \
  secretmanager.admin iam.serviceAccountAdmin iam.serviceAccountTokenCreator iam.serviceAccountUser \
  resourcemanager.projectIamAdmin logging.viewer; do
  grant "serviceAccount:$workflow" "roles/$role"
done

say "What the provider may do: the README's roles, and no other"
for role in storage.admin storage.hmacKeyAdmin iam.serviceAccountAdmin \
  resourcemanager.projectIamAdmin iam.roleAdmin; do
  grant "serviceAccount:$provider" "roles/$role"
done
grant "serviceAccount:$provider" roles/secretmanager.secretAccessor \
  "title=project-secrets,expression=resource.name.startsWith(\"projects/$number/secrets/p_\")"

say "What you may do: act as what the provider makes, to run the suites from your own machine"
grant "user:$(gcloud config get account 2>/dev/null)" roles/iam.serviceAccountTokenCreator

say "The registry, the key ring and the key, which are never removed"
unless "gcloud artifacts repositories describe nightly --location $region" \
  gcloud artifacts repositories create nightly --location "$region" --repository-format docker
unless "gcloud kms keyrings describe nightly --location $region" \
  gcloud kms keyrings create nightly --location "$region"
unless "gcloud kms keys describe wrapping --location $region --keyring nightly" \
  gcloud kms keys create wrapping --location "$region" --keyring nightly --purpose encryption
for who in "$workflow" "$provider"; do
  gcloud kms keys add-iam-policy-binding wrapping --location "$region" --keyring nightly \
    --member "serviceAccount:$who" --role roles/cloudkms.admin --format none
done

# The cluster's workload pool exists once the project has had a cluster, or was asked for one, and a
# binding to it is refused until then. Where it is, bind now; where it is not, install.sh does.
say "The provider's identity in the cluster"
"$(dirname "$0")/bind-provider.sh" "$project" "$provider" || true

say "The label that lets the sweep run here"
# By the interface itself: gcloud sets a project's labels in its alpha track alone.
gcloud projects describe "$project" --format=json |
  python3 -c 'import json,sys; print(json.dumps({"labels": {**json.load(sys.stdin).get("labels", {}), "ankka-nightly": "true"}}))' |
  curl -sS --fail-with-body -o /dev/null -X PATCH --data @- -H 'Content-Type: application/json' \
    -H "Authorization: Bearer $(gcloud auth print-access-token)" \
    "https://cloudresourcemanager.googleapis.com/v3/projects/$project?updateMask=labels"

say "What names the project, on the repository"
# Secrets, though none is a credential: the run's log is public and GitHub hides nothing else from its
# first line on.
set_name() { printf %s "$2" | gh secret set "$1" --repo "$repository"; }
set_variable() { gh variable set "$1" --repo "$repository" --body "$2"; }
set_name NIGHTLY_ACCOUNT "$project"
set_name NIGHTLY_ACCOUNT_NUMBER "$number"
set_variable NIGHTLY_LOCATION "$region"
set_variable NIGHTLY_ZONE "$zone"
set_name NIGHTLY_WORKLOAD_IDENTITY_PROVIDER \
  "projects/$number/locations/global/workloadIdentityPools/github/providers/github"
set_name NIGHTLY_WORKFLOW_IDENTITY "$workflow"
set_name NIGHTLY_PROVIDER_IDENTITY "$provider"
set_name NIGHTLY_REGISTRY "$region-docker.pkg.dev/$project/nightly"
set_name NIGHTLY_KMS_KEY "projects/$project/locations/$region/keyRings/nightly/cryptoKeys/wrapping"
