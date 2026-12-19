#!/usr/bin/env bash
# Removes from the test account what earlier nightly runs left, since the provider deletes nothing.
#
#   scripts/nightly/sweep.sh             remove it
#   scripts/nightly/sweep.sh --dry-run   say what would be removed
#
# The marks it goes by are the provider's own, and an installation's project is full of them. So it
# refuses any project but the one NIGHTLY_ACCOUNT names, and that one unless it carries the label
# ankka-nightly=true. Never put that label on a project that holds an installation.
#
# Needs: NIGHTLY_ACCOUNT, NIGHTLY_REGISTRY, NIGHTLY_KMS_KEY, and CLOUDSDK_CORE_PROJECT, the project
# gcloud works in.
set -euo pipefail
cd "$(dirname "$0")"

dry=false
[ "${1:-}" = "--dry-run" ] && dry=true

if [ -n "${SWEEP_LISTING_DIR:-}" ]; then
  # What a suite gives it to choose from: chosen, and never acted on.
  exec python3 sweep-select.py "$SWEEP_LISTING_DIR" "${SWEEP_NOW:?}"
fi

: "${NIGHTLY_ACCOUNT:?}" "${NIGHTLY_REGISTRY:?}" "${NIGHTLY_KMS_KEY:?}" "${CLOUDSDK_CORE_PROJECT:?}"
if [ "$CLOUDSDK_CORE_PROJECT" != "$NIGHTLY_ACCOUNT" ]; then
  echo "gcloud works in another project than NIGHTLY_ACCOUNT names: nothing is swept" >&2
  exit 1
fi

listed=$(mktemp -d)
trap 'rm -rf "$listed"' EXIT
list() { local name=$1; shift; gcloud "$@" --format=json >"$listed/$name.json"; }
list project projects describe "$NIGHTLY_ACCOUNT"
list clusters container clusters list
list buckets storage buckets list
list accounts iam service-accounts list
list keys storage hmac list --long
list secrets secrets list
list images artifacts docker images list "$NIGHTLY_REGISTRY"
list project-policy projects get-iam-policy "$NIGHTLY_ACCOUNT"
list key-policy kms keys get-iam-policy "$NIGHTLY_KMS_KEY"

python3 sweep-select.py "$listed" >"$listed/selected"
if $dry; then cat "$listed/selected"; exit 0; fi

# One thing: <what>|<name>|<more>.
remove() {
  local what name more
  IFS='|' read -r what name more <<<"$1"
  case $what in
    cluster) gcloud container clusters delete "$name" --location "$more" --quiet ;;
    bucket) gcloud storage rm --recursive "gs://$name" --quiet ;;
    key)
      { [ "$more" = INACTIVE ] || gcloud storage hmac update "$name" --deactivate; } &&
        gcloud storage hmac delete "$name"
      ;;
    members)
      case $name in
        project) gcloud projects set-iam-policy "$NIGHTLY_ACCOUNT" "$listed/project-policy.swept.json" --quiet ;;
        key) gcloud kms keys set-iam-policy "$NIGHTLY_KMS_KEY" "$listed/key-policy.swept.json" --quiet ;;
      esac
      ;;
    account) gcloud iam service-accounts delete "$name" --quiet ;;
    secret) gcloud secrets delete "$name" --quiet ;;
    image) gcloud artifacts docker images delete "$name" --delete-tags --quiet ;;
  esac >"$listed/said.$$" 2>&1 && return 0
  # Google Cloud goes on listing for a while what an earlier sweep removed. A policy is not a thing
  # that goes: one refused because a member of it does not exist was not set.
  [ "$what" != members ] &&
    grep -qiE 'already deleted|not found|does not exist|NOT_FOUND|HTTPError 404' "$listed/said.$$" && return 0
  echo "could not remove a $what:" >&2
  cat "$listed/said.$$" >&2
  return 1
}
export -f remove
export listed

# Eight at once, and one kind after another: a credential goes before the account it is of.
for what in cluster bucket key members account secret image; do
  grep "^$what	" "$listed/selected" | tr '\t' '|' >"$listed/these" || continue
  echo "removing $(wc -l <"$listed/these" | tr -d ' ') of: $what"
  xargs -P 8 -I{} bash -c 'remove "$1"' _ {} <"$listed/these"
done
echo "swept $(wc -l <"$listed/selected" | tr -d ' ') thing(s)"
