#!/usr/bin/env bash
# Copies ankka's CloudResource definition and its cloud-provider component, at the release
# `V.ankka` names, into contract/, and records the tag and each file's sha256 in contract/SOURCE.
#
#   scripts/contract-sync.sh           copy them
#   scripts/contract-sync.sh --check   fail when contract/ is not what SOURCE says, when SOURCE is
#                                      not at V.ankka, or when a file is not ankka's at that tag
#
# The checkout of ankka is $ANKKA_CHECKOUT, or ../ankka. A check compares with it only when
# $ANKKA_CHECKOUT is set, which CI must do.
set -euo pipefail
cd "$(dirname "$0")/.."

version=$(sed -n 's/^ *val ankka *= *"\(.*\)"$/\1/p' project/Dependencies.scala)
[ -n "$version" ] || { echo "no V.ankka in project/Dependencies.scala" >&2; exit 1; }
tag="v$version"
checkout=${ANKKA_CHECKOUT:-../ankka}

# <file in contract/> <path in ankka>
files="cloudresource.yaml operator/src/main/resources/ankka/crd/cloudresource.yaml
cloud-provider/kustomization.yaml kustomization/components/cloud-provider/kustomization.yaml
cloud-provider/namespace.yaml kustomization/components/cloud-provider/namespace.yaml
cloud-provider/rbac.yaml kustomization/components/cloud-provider/rbac.yaml
cloud-provider/settings.yaml kustomization/components/cloud-provider/settings.yaml"

sha() { if command -v sha256sum >/dev/null; then sha256sum "$1"; else shasum -a 256 "$1"; fi | cut -d' ' -f1; }

# A file of ankka's at the tag. The operator's copy of the definition is a symbolic link, and
# `git show` prints a link's target, not its file, so a link is followed here.
theirs() {
  local path=$1 mode target
  mode=$(git -C "$checkout" ls-tree "$tag" -- "$path" | cut -d' ' -f1)
  [ -n "$mode" ] || { echo "ankka $tag has no $path" >&2; return 1; }
  if [ "$mode" = 120000 ]; then
    target=$(git -C "$checkout" show "$tag:$path")
    path=$(python3 -c 'import os,sys; print(os.path.normpath(os.path.join(os.path.dirname(sys.argv[1]), sys.argv[2])))' "$path" "$target")
  fi
  git -C "$checkout" show "$tag:$path"
}

if [ "${1:-}" = "--check" ]; then
  failed=0
  complain() { echo "$1" >&2; failed=1; }
  recorded=$(sed -n 's/^ankka //p' contract/SOURCE)
  [ "$recorded" = "$tag" ] || complain "contract/SOURCE is at $recorded and V.ankka is $tag: run scripts/contract-sync.sh"
  if [ -n "${CI:-}" ] && [ -z "${ANKKA_CHECKOUT:-}" ]; then
    complain "CI must set ANKKA_CHECKOUT, or contract/ is compared only with itself"
  fi
  while read -r file path; do
    grep -qx "$(sha "contract/$file")  $file" contract/SOURCE || complain "contract/$file is not what contract/SOURCE records"
    if [ -n "${ANKKA_CHECKOUT:-}" ]; then
      theirs "$path" | cmp -s - "contract/$file" || complain "contract/$file is not ankka $tag's $path"
    fi
  done <<<"$files"
  [ $failed = 0 ] && echo "contract/ is ankka $tag's"
  exit $failed
fi

mkdir -p contract/cloud-provider
{
  echo "ankka $tag"
  while read -r file path; do
    theirs "$path" >"contract/$file"
    echo "$(sha "contract/$file")  $file"
  done <<<"$files"
} >contract/SOURCE.new
mv contract/SOURCE.new contract/SOURCE
cat contract/SOURCE
