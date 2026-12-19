#!/usr/bin/env bash
# Removes this run's cluster, if it was made. Waits for it, so that the run says when it did not go.
set -euo pipefail
: "${NIGHTLY_ACCOUNT:?}" "${NIGHTLY_ZONE:?}" "${CLUSTER:?}"
at=(--project "$NIGHTLY_ACCOUNT" --zone "$NIGHTLY_ZONE")
if [ -z "$(gcloud container clusters list "${at[@]}" --filter "name=$CLUSTER" --format 'value(name)')" ]; then
  echo "there is no cluster of this run to remove"
  exit 0
fi
# A cluster still being made cannot be removed until it has been.
for _ in 1 2 3 4 5 6; do
  gcloud container clusters delete "$CLUSTER" "${at[@]}" --quiet && exit 0
  sleep 60
done
echo "the cluster was not removed; the next run's sweep will try again" >&2
exit 1
