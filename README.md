# ankka-gcp

The cloud provider for Google Cloud of an [ankka](https://github.com/ankka-cloud/ankka)
installation: one process that makes, in a Google Cloud project, what the installation's services
need there.

Nothing is built yet. This repository holds the build, the conventions and the specs; there is no
image and no release. Until there is one, an installation that names `gcp` as its cloud provider
writes its requests and every one of them stays unanswered.

## What it is for

ankka's operator holds no power in a cloud account and carries no cloud client. When a service
needs something in the installation's cloud account, the operator writes a request, a
`CloudResource`, and a provider answers it. ankka defines the resource, the kinds of request and
what an answer must say, on
[docs.ankka.cloud/platform/cloud-provider](https://docs.ankka.cloud/platform/cloud-provider/).
This is the provider that answers for Google Cloud.

| Request kind | What the provider makes in Google Cloud |
|---|---|
| an identity for a service | a service account, bound to the service's Kubernetes ServiceAccount by Workload Identity |
| access to secrets | the identity's grant on the Secret Manager secrets named |
| a Secret kept in step | a Kubernetes Secret patched from a project's Secret Manager entries |
| a bucket | a Cloud Storage bucket |
| a credential on a bucket | an HMAC key for the identity, written once into a Kubernetes Secret |
| a wrapping key | the identity's grant on a Cloud KMS key |

The provider deletes nothing, in the cloud project or in the cluster. Removing what it made is an
administrator's act.

## The power it holds, and why the operator does not

To answer those requests the provider's Google service account must be able to create service
accounts and their keys, set IAM policy, and create and grant buckets and keys. Together that is
owner-equivalent power on the Google Cloud project.

That is the reason it is a separate process. The operator's job is to keep working while other
things are broken, so it depends on Kubernetes and nothing else, and a compromise of it must not
be a compromise of the cloud account. The provider's grant inside the cluster is as narrow as the
operator's: it reads `CloudResource`s, writes their status, and may `create` and `patch` Secrets
without ever being able to read one. It runs under Workload Identity and is given no key file.

Install it only in a Google Cloud project that holds nothing but the installation.

## Building

```bash
sbt test                      # every suite
sbt scalafmtAll scalafmtSbt   # format
just hooks                    # the commit hooks, once per clone
```

Scala 3.9.0 on JDK 21. The ankka release whose contract the provider implements is `V.ankka` in
`project/Dependencies.scala`.

## Releasing

Only a `v*` tag publishes anything, and nothing is tagged yet.

Apache-2.0, as ankka.
