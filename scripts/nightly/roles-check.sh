#!/usr/bin/env bash
# Fails when one of Google's roles no longer holds a permission the README's table relies on it for.
set -euo pipefail
cd "$(dirname "$0")/../.."
table=provider/src/test/resources/roles/permissions.tsv
failed=0
for role in $(grep -v '^#' "$table" | cut -f1 | sort -u); do
  held=$(gcloud iam roles describe "$role" --format='value(includedPermissions)' | tr ';' '\n')
  while IFS=$'\t' read -r _ permission; do
    grep -qxF "$permission" <<<"$held" || { echo "$role no longer holds $permission" >&2; failed=1; }
  done < <(grep "^$role	" "$table")
done
[ $failed = 0 ] && echo "Google's roles hold what the README says they do"
exit $failed
