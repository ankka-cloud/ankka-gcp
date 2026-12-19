# Glossary

The words this repository's features and specs use, one meaning each. A word of ankka's own keeps
ankka's meaning; this page defines it only as far as a scenario here needs.

## The platform's words

### installation
One ankka platform: its control plane, its cluster, and every project and service
deployed there. It names one cloud provider and one cloud account.

### platform
ankka, as an installation runs it: the operator, the control plane and what they give
a service. The cloud provider is outside it.

### project
A set of services of one installation that share a namespace, project secrets and a
database.

### service
A program a developer deploys to a project, which the platform runs as instances.

### instance
One running copy of a service.

### namespace
The part of the cluster one project's services, cloud requests and secrets live in.

### cluster
The Kubernetes cluster an installation runs on, or the one a nightly run makes.

### ServiceAccount
The identity an instance, or the cloud provider, has in the cluster.

### member
A person who acts on a project through the platform.

### administrator
The person who installs and looks after an installation, and who alone removes
anything from its cloud account.

### descriptor
What a developer writes to say what a service is and what it asks of the platform,
such as a bucket.

### keyring
The platform's own workload that keeps the keys personal data is encrypted with, and
wraps them with the wrapping key when the installation names one.

### database
Of a project: the database the platform runs for it, which has a cloud identity of its
own when its backups are kept in the cloud account.

## Cloud requests

### cloud provider
The program this repository builds: it fulfils the cloud requests of an installation
that name it, under an identity of its own in the cloud account. Its name is "gcp".

Avoid: cloud operator, connector, controller

### cloud account
The one account in a cloud that an installation's cloud resources are made in. On
Google Cloud it is one Google Cloud project, which this glossary never calls a project.

Avoid: GCP project, Google project

### Google Cloud
The cloud this cloud provider works in, which decides by its grants what each identity
may do there.

### location
Where in the cloud account a thing is made, in the installation's own words. An
installation names one, and a bucket request may name another.

### cloud request
What the operator writes to ask the cloud provider for one thing: an identity request,
a secret access request, a secret sync request, a bucket request, a bucket credential request or a
wrapping key request. The cloud provider never writes what it asks.

Avoid: CloudResource, resource request

### kind
Which of the six things a cloud request asks for.

### subject
Whom a cloud request serves: a service of a project, a project, or a workload of the
platform's own such as the keyring.

### fulfilment
What the cloud provider writes on a cloud request: that it is acknowledged, one of
"Waiting", "Ready", "Recovered" or "Failed", a detail, where the thing was made, and what was
made. As a verb, fulfil.

Avoid: answer, status

### acknowledged
Of a cloud request or its fulfilment: the cloud provider has written that it has read
what the cloud request now asks.

### detail
The words of a fulfilment that say what it waits on or why it failed, which a member
reads.

### pass
One time the cloud provider looks at a cloud request and does what is owed on it.

### retry interval
How long the cloud provider leaves a cloud request that said "Failed" before it tries
it again: "5 minutes" unless the install says otherwise.

### identity request
A cloud request for a cloud identity for one ServiceAccount.

### cloud identity
What the cloud account knows a service, a project's database or a workload of the
platform as. Grants are made to it, and a storage credential belongs to it.

Avoid: service account, Google account

### bucket request
A cloud request for a bucket with a purpose, in a location, with what the descriptor
asks of it.

### bucket
A named place in Google Cloud Storage where a service keeps objects. Made once, never
moved, never deleted by the cloud provider.

### object
One thing kept in a bucket.

### purpose
What a bucket request says a bucket is for: "service" or "backup".

### backup bucket
A bucket for one project's backups, which only that project's database reaches.

### named bucket
A bucket a descriptor names beside the one a service asks for.

### public bucket
A named bucket whose objects anyone reads at its public address, without a credential.

### public address
Where anyone reads an object of a public bucket.

### name prefix
What an installation starts every bucket's name with.

### digest
The eight characters ankka's name rule works out from a bucket's subject, which keep
two buckets' names apart.

### soft-delete window
How many days a deleted object can still be recovered.

### noncurrent version age
After how many days a version of an object that is no longer current is removed.

### origins
The addresses of the pages a browser may read a bucket from.

### bucket credential request
A cloud request for a storage credential by which one cloud identity reaches the
buckets it names, written once into a named secret.

### storage credential
What a client signs with to reach a bucket. It belongs to one cloud identity; the cloud
provider makes it, writes it once, and can never read it back.

Avoid: HMAC key, access key

### ended
Of a storage credential: refused by Google Cloud from then on, and still held by the
cloud account. Ending is never deleting.

Avoid: revoked, destroyed

### credential generation
A count on a bucket credential request. Raising it asks for a new storage credential
in the same secret.

### rotation grace
How long after a fulfilment says a new storage credential is in place the old one goes
on working.

### secret
In the cluster: a named set of entries an instance is given when it starts, which the
cloud provider may make and write and never read. In the cloud account: one value kept under an
id. A step says which by where it is.

### project secret
A named set of entries the platform keeps for a project.

### entry
One named value of a secret of the cluster or of a project secret.

### value
What an entry or a secret of the cloud account holds. Never shown.

### prefix
The start of the ids of a set of secrets of the cloud account, by which a secret
access request names them.

### secret access request
A cloud request that a cloud identity may own the secrets under some prefixes and read
those under others.

### own
Of a cloud identity and a prefix: it may make a secret, add, read, list and destroy
its values, and delete it.

### secret sync request
A cloud request that a secret of the cluster be kept in step with a project's entries
as the cloud account holds them.

### entry generation
A count the platform raises whenever an entry of a project secret changes; a
fulfilment says which one it kept in step.

### wrapping key request
A cloud request that a cloud identity may wrap with the wrapping key.

### wrapping key
The one key in the cloud account that the installation names. The cloud provider
grants its use and never makes one.

Avoid: KMS key

### wrap
Encrypt a key with the wrapping key; unwrap is the reverse.

### grant
What lets an identity do something to a thing. In the cloud account the cloud provider
writes grants; in the cluster its own grant is the component's.

### role
A named set of permissions in Google Cloud that the README lists for the cloud
provider's Google identity.

### permission
One thing Google Cloud lets an identity do.

## Installing and releasing

### install
What an administrator applies to run the cloud provider: its workload, and the binding
of its identity in the cluster to its Google identity. As a verb, to apply it.

### component
The platform's cloud provider component: the namespace, the identity in the cluster,
the grant and the settings every cloud provider is given.

### settings
What the component tells the cloud provider: the cloud provider's name, the cloud
account, the location, the wrapping key and the rotation grace.

### workload
A program as it runs in the cluster.

### workload identity
The Google identity a workload is, to Google Cloud, with no key: the cloud provider's
own, or a service's cloud identity.

### Google identity
An identity in Google Cloud that is not a service's cloud identity: the cloud
provider's own, or the nightly run's.

### Google key
A long-lived secret that proves a Google identity, in a file, a variable or a secret.
The cloud provider and the repository hold none.

Avoid: key file, service account key

### README
The page an administrator reads first, which lists the roles and the steps of the
install.

### image
The cloud provider as it is published and run.

### version
The name of one release of the cloud provider, or of ankka.

### version tag
A tag "v" and a version on a commit; the only thing that publishes.

### repository
Where the cloud provider's source, its workflows and its variables are kept.

### pull request
A change proposed to the repository's main branch.

## The nightly run

### nightly run
The workflow that, each night and on demand, holds the cloud provider to the
platform's cloud provider scenarios in the test account.

### test account
The cloud account the nightly run works in. Nothing else uses it, and the repository
names it only in its variables.

### sweep
The start of a nightly run, which removes from the test account what earlier nightly
runs left. It is the workflow's act, never the cloud provider's.

### maintainer
A person who may start a workflow of the repository.

### scenario
One rule of a feature, with the steps that show it.

## Everyday words

a, an, the, and, or, of, in, on, at, to, for, by, with, as, from, is, are, was, were, be, been, it, its, that, this, those, both, each, every, any, no, not, nor, neither, either, all, one, two, six, ten, other, another, others, same, different, own, itself, acting, acts, adds, admitted, against, already, ankka, annotations, applies, ask, asks, bind, bound, branch, browser, built, call, calls, change, changed, characters, checks, client, comes, commit, counted, current, days, deleted, deletes, earlier, else, encrypted, ever, exist, exists, fail, failed, fails, fulfilled, fulfils, gave, given, gives, held, hold, holds, kept, knows, lacks, left, limit, list, lists, logged, longer, made, main, make, makes, making, merged, minute, never, new, night's, nobody, nothing, once, opened, outside, overloaded, place, proving, published, pushed, quota, raised, reached, reaches, read, reader, reading, reads, reason, recoverable, refused, refuses, region, removed, removes, reports, restarts, rule, said, says, schedule, searched, sees, set, shortened, shown, signs, something, spent, starts, step, stopped, stops, unchanged, unwraps, use, variables, waits, well, what, where, which, who, whose, within, without, workflows, working, works, write, writes, writing, written, wrong, yet, trouble, outcome, goes
