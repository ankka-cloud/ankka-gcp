#!/usr/bin/env bash
# Prints the release's install file for a version: the Deployment, its image at that version, and the
# annotated ServiceAccount. Nothing of ankka's own: applied over an installation, this file changes
# neither its settings, its namespace nor the provider's grant.
#
#   scripts/release-file.sh 0.1.0 > ankka-gcp-0.1.0.yaml
set -euo pipefail
cd "$(dirname "$0")/.."
version=${1:?usage: scripts/release-file.sh <version>}
[[ $version =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?$ ]] || { echo "\"$version\" is not a version" >&2; exit 1; }

cat <<HEAD
# ankka-gcp $version: the cloud provider for Google Cloud of an ankka installation.
# Apply it beside ankka's cloud-provider component, after setting the one annotation below to the
# provider's Google service account. https://github.com/ankka-cloud/ankka-gcp
HEAD
kubectl kustomize provider/src/test/resources/install |
  python3 -c '
import sys
version = sys.argv[1]
kept = [d.strip("\n") for d in sys.stdin.read().split("\n---\n")]
kept = [d for d in kept if "\nkind: Deployment" in "\n" + d or "\nkind: ServiceAccount" in "\n" + d]
assert len(kept) == 2, f"expected two objects, found {len(kept)}"
text = "\n---\n".join(kept) + "\n"
image = "image: ankka-gcp:0.0.0"
assert text.count(image) == 1, "the image is not named once"
print(text.replace(image, f"image: ghcr.io/ankka-cloud/ankka-gcp:{version}"), end="")
' "$version"
