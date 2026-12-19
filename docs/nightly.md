# The nightly run

Each night, and whenever a maintainer asks, `.github/workflows/nightly.yml` holds the provider to a
real Google Cloud project: it builds the image of the commit, makes a GKE cluster, installs ankka's
definitions and the provider as the README says, and runs two suites against them.

- **ankka's own**, `CloudProviderClusterFeatures`, in its external mode, at the ankka release this
  provider answers: the same scenarios every provider is held to.
- **This repository's**, `features/fulfilment/`, which writes the requests ankka's operator does not
  write yet and finds out in Google Cloud itself what came of them: an ended credential refused, a
  secret read as the service's identity, a key wrapped. What cannot be posed to a real cluster is
  named in the run's summary, with the reason, and runs offline on every pull request.

It removes its cluster whatever happened, and begins by sweeping what earlier runs left, since the
provider deletes nothing. It is never started by a pull request or a push.

```bash
gh workflow run nightly.yml --ref <branch>
gh run watch
```

## What names the project

Nothing in this repository. Nine values are held on it, at Settings > Secrets and variables > Actions:
the region and the zone as variables, and the seven that name the project as secrets. **None is a
credential**: the run proves to Google Cloud which repository and branch it is for, and holds no key.
They are secrets because the run's log is public, and GitHub hides only a secret from its first line on.
The run fails if a tracked file holds one.

| Name | Says |
|---|---|
| `NIGHTLY_ACCOUNT` | the project's id |
| `NIGHTLY_ACCOUNT_NUMBER` | its number |
| `NIGHTLY_LOCATION` | the region buckets are made in |
| `NIGHTLY_ZONE` | the zone the cluster is made in |
| `NIGHTLY_WORKLOAD_IDENTITY_PROVIDER` | the federation provider, in full: `projects/…/locations/global/workloadIdentityPools/…/providers/…` |
| `NIGHTLY_WORKFLOW_IDENTITY` | the service account the workflow acts as |
| `NIGHTLY_PROVIDER_IDENTITY` | the service account the provider runs as |
| `NIGHTLY_REGISTRY` | the Artifact Registry repository for the image under test: `<region>-docker.pkg.dev/<project>/<name>` |
| `NIGHTLY_KMS_KEY` | the wrapping key, in full, in a key ring in `NIGHTLY_LOCATION` |

## Preparing a project, once

Use a project that holds nothing else, with billing on and a budget alert. As its owner, signed in with
`gcloud`, and an administrator of this repository, signed in with `gh`:

```bash
scripts/nightly/prepare.sh <project id> [region] [zone]
```

It can be run again: what is there is left. **Never run it on a project that holds an installation.**
It labels the project `ankka-nightly=true`, and that label is what lets the sweep remove every bucket
and service account a provider made there. What it makes:

| Piece | For |
|---|---|
| the interfaces | what the provider, the cluster and the suites call |
| `nightly-workflow`, a service account | what the workflow acts as: it makes and removes clusters, pushes the image, acts as whoever the provider made things for, reads the log of calls, and sweeps |
| `github`, a workload identity pool and provider | how GitHub signs in as it with no key: only this repository, and only its `main` on schedule or a run a person started |
| `ankka-gcp`, a service account | what the provider runs as, with the README's roles and no other |
| your own right to act as the project's service accounts | running the suites from your own machine |
| `nightly`, an image registry; `nightly/wrapping`, a Cloud KMS key | the image under test; the wrapping key. A key can never be deleted, so it is made once |
| the nine values | what the workflow reads |

The provider's binding to its ServiceAccount in the cluster waits for the project's first cluster,
which makes the workload pool it names: `install.sh` makes sure of it on every run.

## Without a cloud

ankka's half can be rehearsed on this machine, with no account: a k3s cluster prepared by the run's
own script, and the provider over the stand-in for Google Cloud the suites use.

```bash
git clone --branch v0.21.0 https://github.com/ankka-cloud/ankka /tmp/ankka
ANKKA_CHECKOUT=/tmp/ankka sbt 'provider/Test/runMain ankka.gcp.tools.Rehearsal /tmp/k3s.yaml'

# once it says it is rehearsing, in another terminal, in /tmp/ankka:
ANKKA_CLOUD_PROVIDER=gcp ANKKA_CLOUD_ACCOUNT=acme-test ANKKA_CLOUD_LOCATION=europe-west2 \
ANKKA_CLOUD_ROTATION_GRACE=20s \
  sbt -Dankka.cloud.external=/tmp/k3s.yaml 'controlPlane/testOnly *CloudProviderClusterFeatures'
```

## When a run fails

- The summary lists each scenario that failed, and the job's log holds the failure and the provider's
  own log. The reports uploaded with the run have the project's names taken out.
- A scenario of ankka's that fails for a reason in ankka is an issue for ankka, with an entry in
  `notes/ankka-requests.md`. Its suite is never changed here.
- What a run left is swept by the next one. To see what would go:
  `scripts/nightly/sweep.sh --dry-run`, with the variables above in the environment.
