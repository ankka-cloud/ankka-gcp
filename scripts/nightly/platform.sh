#!/usr/bin/env bash
# What ankka's cloud provider suite, in its external mode, needs of a cluster before it starts, and
# installs nothing of: ankka's definitions, and the authorities that issue every service's certificate.
#
# Needs: ANKKA_CHECKOUT, at the release under test, and KUBECONFIG.
set -euo pipefail
: "${ANKKA_CHECKOUT:?}"
platform="$ANKKA_CHECKOUT/kustomization/components"

kubectl apply --server-side -k "$platform/crd"
# The release itself, at ankka's pin, as ankka's k3s suites apply it: ankka's component also turns on
# the Gateway API, and cert-manager does not start without that interface's definitions.
release=$(sed -n 's/^ *- \(https:.*cert-manager\.yaml\)$/\1/p' "$platform/certmanager/kustomization.yaml")
kubectl apply --server-side --force-conflicts -f "${release:?ankka names no cert-manager release}"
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

