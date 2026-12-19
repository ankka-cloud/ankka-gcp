# Quickstart: proving spec 001

How to see the feature work, from the fastest check to the real cloud. Details of what each step
shows are in [contracts/](contracts/) and the features.

## Offline, minutes

```bash
just hooks                    # once per clone
npm ci --prefix models        # once per clone, for `just models`
sbt test                      # decisions, names, the contract's shape, the features against the
                              # in-memory Google Cloud, and k3s under ankka's shipped grant (Docker)
just check                    # features, glossary and spec agree: 0 findings
just models                   # the credential model: two instances violate, two hold
scripts/contract-sync.sh --check   # the vendored contract is ankka's at V.ankka
```

Expected: every suite green; `FulfilmentFeatures` reports each scenario of `features/fulfilment/`
by name; `ProviderClusterSuite` shows a Secret `get` refused by the API server.

One scenario by name:

```bash
sbt -Dankka.features.only="rotation.feature" 'provider/testOnly *FulfilmentFeatures'
```

## The image and the install, locally

```bash
sbt provider/Docker/publishLocal
kubectl kustomize provider/src/test/resources/install    # ankka's component, with this one beside it
scripts/release-file.sh 0.1.0                            # what a release attaches
```

Expected: one Deployment and the annotated ServiceAccount beyond ankka's component, and nothing else.

## Against real Google Cloud, by hand

Needs a Google Cloud project that holds nothing else, a GKE cluster with Workload Identity, and
`gcloud` signed in as its administrator. Nothing below is committed.

1. Follow the README: the roles, the Workload Identity binding.
2. Apply ankka's CRDs and `cloud-provider` component at `v0.21.0` with `cloudProvider: gcp`, the
   project and a location; apply this repository's component with the image and the annotation.
3. `kubectl -n ankka-cloud-provider get deploy ankka-gcp`: ready.
4. Write a request by hand:

   ```bash
   kubectl create namespace ankka-shop
   kubectl apply -f provider/src/test/resources/requests/reports-identity.yaml
   kubectl apply -f provider/src/test/resources/requests/reports-bucket.yaml
   kubectl get cres -A        # Kind, Provider, Phase: Ready
   ```

5. The whole suite: `sbt -Dankka.gcp.external=$KUBECONFIG -Dankka.gcp.run=<a short name of your own> 'provider/testOnly *FulfilmentCloudFeatures'`
   (`ankka.gcp.run` stands in for the workflow's run number in the names the suite makes; without
   it the suite uses the minute it started).
6. ankka's suite, from an ankka checkout at the tag:

   ```bash
   ANKKA_CLOUD_PROVIDER=gcp ANKKA_CLOUD_ACCOUNT=<project> ANKKA_CLOUD_LOCATION=<location> \
     sbt -Dankka.cloud.external=$KUBECONFIG 'controlPlane/testOnly *CloudProviderClusterFeatures'
   ```

7. Clean the project yourself afterwards: the provider deletes nothing. `scripts/nightly/sweep.sh`
   works only in a project labelled `ankka-nightly=true` and refuses any other; never label an
   installation's project so.

## Nightly

`gh workflow run nightly.yml --ref <branch>`; the job summary lists every scenario of both suites.
Expected: green, the cluster gone, and the next run's sweep finding only what this run made.

## A release, when the person tags

`git tag v0.1.0 && git push origin v0.1.0` (a person's act, never an agent's). Expected: the image
at `ghcr.io/ankka-cloud/ankka-gcp:0.1.0`, a GitHub release with `ankka-gcp-0.1.0.yaml`.
