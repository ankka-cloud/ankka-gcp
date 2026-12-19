#!/usr/bin/env bash
# Installs ankka's definitions and cloud-provider component, from a checkout of ankka at the release
# this provider answers, and the provider beside them, as the README tells an administrator to.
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

platform="$ANKKA_CHECKOUT/kustomization/components"

# What ankka's suite needs before it can deploy a service: its definitions and its authorities, which
# its own k3s path installs and its external mode expects.
kubectl apply --server-side -k "$platform/crd"
mkdir "$overlay/certificates"
cp -R "$platform/certmanager" "$overlay/certificates/certmanager"
printf 'apiVersion: kustomize.config.k8s.io/v1beta1\nkind: Kustomization\ncomponents: [certmanager]\n' \
  >"$overlay/certificates/kustomization.yaml"
kubectl apply --server-side -k "$overlay/certificates"
kubectl -n cert-manager rollout status deployment/cert-manager-webhook --timeout 5m
kubectl apply --server-side -f "$platform/trust-manager/trust-manager.yaml"
kubectl -n cert-manager rollout status deployment/trust-manager --timeout 5m
# Its webhook answers a moment after its Deployment says it is ready.
for file in authorities service-ca-bundle; do
  for _ in $(seq 24); do
    kubectl apply --server-side -f "$platform/pki/$file.yaml" && break
    sleep 5
  done
done
kubectl wait --for condition=ready --timeout 2m clusterissuer/ankka-cluster clusterissuer/ankka-service

kubectl wait --for condition=established --timeout 60s crd/cloudresources.ankka.cloud
kubectl apply --server-side -k "$overlay"
kubectl -n ankka-cloud-provider rollout status deployment/ankka-gcp --timeout 5m
