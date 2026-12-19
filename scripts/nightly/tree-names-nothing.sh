#!/usr/bin/env bash
# Fails when the value of a NIGHTLY_* variable is in a tracked file. Says which file and which
# variable, never the value: what runs this is a public log.
set -euo pipefail
cd "$(dirname "$0")/../.."
failed=0
looked=0
while IFS= read -r variable; do
  value=${!variable}
  # A zone or a region names no installation, and documentation is full of them.
  case $variable in NIGHTLY_LOCATION | NIGHTLY_ZONE) continue ;; esac
  [ -n "$value" ] || continue
  looked=$((looked + 1))
  while IFS= read -r file; do
    [ -n "$file" ] || continue
    echo "$file holds the value of $variable" >&2
    failed=1
  done < <(git grep -lF -e "$value" -- . || true)
done < <(compgen -e | grep '^NIGHTLY_' || true)
[ $looked -gt 0 ] || { echo "no NIGHTLY_* variable is set, so nothing was looked for" >&2; exit 1; }
[ $failed = 0 ] && echo "no tracked file names the test account"
exit $failed
