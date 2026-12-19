#!/usr/bin/env bash
# Installs what ankka's suite needs of a cluster (platform.sh), then ankka's cloud-provider component,
# from a checkout of ankka at the release this provider answers, and the provider beside it, as the
# README tells an administrator to.
#
# The wrapping key is left out of the settings: ankka's operator would put it on every bucket its
# suite asks for, and the plain path would never be walked. This repository's suite names it in the
# requests it writes.
#
# Needs: ANKKA_CHECKOUT, NIGHTLY_ACCOUNT, NIGHTLY_LOCATION, NIGHTLY_PROVIDER_IDENTITY, IMAGE (with its
# tag), and KUBECONFIG.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANKKA_CHECKOUT:?}" "${NIGHTLY_ACCOUNT:?}" "${NIGHTLY_LOCATION:?}" "${NIGHTLY_PROVIDER_IDENTITY:?}" "${IMAGE:?}"

# kustomize refuses a component outside the directory it starts in, so the overlay is put together.
overlay=$(mktemp -d)
trap 'rm -rf "$overlay"' EXIT
cp -R "$ANKKA_CHECKOUT/kustomization/components/cloud-provider" "$overlay/platform"
cp -R kustomization/components/provider "$overlay/provider"
cat >"$overlay/kustomization.yaml" <<YAML
apiVersion: kustomize.config.k8s.io/v1beta1
kind: Kustomization
components: [platform, provider]
images:
  - name: ankka-gcp
    newName: ${IMAGE%:*}
    newTag: "${IMAGE##*:}"
patches:
  - target: { kind: ConfigMap, name: ankka-cloud }
    patch: |
      - { op: replace, path: /data/ANKKA_CLOUD_PROVIDER, value: gcp }
      - { op: replace, path: /data/ANKKA_CLOUD_ACCOUNT, value: "$NIGHTLY_ACCOUNT" }
      - { op: replace, path: /data/ANKKA_CLOUD_LOCATION, value: "$NIGHTLY_LOCATION" }
      - { op: replace, path: /data/ANKKA_CLOUD_ROTATION_GRACE, value: 2m }
  - target: { kind: ServiceAccount, name: ankka-cloud-provider }
    patch: |
      - op: replace
        path: /metadata/annotations/iam.gke.io~1gcp-service-account
        value: "$NIGHTLY_PROVIDER_IDENTITY"
YAML

scripts/nightly/platform.sh
kubectl wait --for condition=established --timeout 60s crd/cloudresources.ankka.cloud
scripts/nightly/bind-provider.sh "$NIGHTLY_ACCOUNT" "$NIGHTLY_PROVIDER_IDENTITY"
kubectl apply --server-side -k "$overlay"
kubectl -n ankka-cloud-provider rollout status deployment/ankka-gcp --timeout 5m
