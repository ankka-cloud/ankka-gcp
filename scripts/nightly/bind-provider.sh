#!/usr/bin/env bash
# Lets the cluster's ServiceAccount act as the provider's Google service account: the README's step 4.
#   scripts/nightly/bind-provider.sh <project id> <service account email>
# Google Cloud refuses it until the project's workload pool exists, which its first cluster makes.
set -euo pipefail
gcloud iam service-accounts add-iam-policy-binding "$2" --project "$1" --format none \
  --role roles/iam.workloadIdentityUser \
  --member "serviceAccount:$1.svc.id.goog[ankka-cloud-provider/ankka-cloud-provider]"
