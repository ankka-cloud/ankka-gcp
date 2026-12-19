#!/usr/bin/env bash
# Makes this run's cluster: one zone, Workload Identity on, labelled so that a run cut short leaves
# one the next run's sweep removes. Writes its kubeconfig to $KUBECONFIG.
#
# Needs: NIGHTLY_ACCOUNT, NIGHTLY_ZONE, CLUSTER, RUN, KUBECONFIG.
set -euo pipefail
: "${NIGHTLY_ACCOUNT:?}" "${NIGHTLY_ZONE:?}" "${CLUSTER:?}" "${RUN:?}" "${KUBECONFIG:?}"
gcloud container clusters create "$CLUSTER" \
  --project "$NIGHTLY_ACCOUNT" --zone "$NIGHTLY_ZONE" \
  --labels "ankka-nightly=$RUN" \
  --workload-pool "$NIGHTLY_ACCOUNT.svc.id.goog" \
  --num-nodes 2 --machine-type e2-standard-2 --spot \
  --release-channel regular --no-enable-basic-auth --quiet
gcloud container clusters get-credentials "$CLUSTER" --project "$NIGHTLY_ACCOUNT" --zone "$NIGHTLY_ZONE"
