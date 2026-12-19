# Contract: the platform's words to Google's

The one place a name is made. Everything here is a pure function with a suite of its own.

## A service's bucket (ankka's rule, restated)

`<namePrefix>-<project>-<service>-<digest>`; `digest` = first eight lowercase hex characters of
SHA-256 over `<project>.<service>`, never shortened. At most 63 characters of `[a-z0-9-]`: when
longer, the service is shortened from the right, then the project, each kept at least one
character. An empty `namePrefix` is the cloud account's id.

A named bucket: `<namePrefix>-<project>-<service>-<digest>-<name>`, digest over
`<project>.<service>.<name>`; shortened service first, then project, then name.

| Prefix | Project | Service | Name | Bucket |
|---|---|---|---|---|
| `acme` | `shop` | `reports` | | `acme-shop-reports-<sha256("shop.reports")[0..8]>` |
| `acme` | `shop` | `a-b` | | `acme-shop-a-b-<sha256("shop.a-b")[0..8]>` |
| `acme` | `shop-a` | `b` | | `acme-shop-a-b-<sha256("shop-a.b")[0..8]>` |
| `acme` | `shop` | `listings` | `photos` | `acme-shop-listings-<sha256("shop.listings.photos")[0..8]>-photos` |

The suite also holds the function to the example ankka's page prints,
`acme-shop-reports-ae7cc739`.

## A backup bucket

`<namePrefix>-<project>--backup-<digest>`, digest over `<project>`; the project shortened from the
right to fit 63. No service's bucket can be it: between the project and the digest a service's
bucket has its service, which cannot start with a hyphen.

## A cloud identity

| Subject | Service account id |
|---|---|
| a service of a project | `ak-<project>-<service>-<digest>`, digest over `<project>.<service>` |
| a project | `ak-<project>-<digest>`, digest over `<project>` |

Thirty characters at most: the service is shortened from the right, then the project, each kept at
least one character; a part never ends in a hyphen after shortening. The email is
`<id>@<account>.iam.gserviceaccount.com`. The platform's own subjects (`platform`/`keyring`) follow
the first row.

## A location

The request's `location`, or the settings', upper-cased for Cloud Storage and otherwise verbatim.
Google Cloud says whether it is one.

## The Workload Identity member

`serviceAccount:<account>.svc.id.goog[<namespace>/<serviceAccount>]`.

## Roles the provider grants

| For | Role | On |
|---|---|---|
| a ServiceAccount acting as its identity | `roles/iam.workloadIdentityUser` | the service account |
| an identity on its buckets | `roles/storage.objectUser` | the bucket |
| anyone, a public bucket | `roles/storage.objectViewer` to `allUsers` | the bucket |
| an identity, secrets it owns | `ankkaSecretCreator` (no condition), `ankkaSecretOwner` (condition `ankka-own`) | the project |
| an identity, secrets it reads | `roles/secretmanager.secretAccessor` (condition `ankka-read`) | the project |
| an identity, the wrapping key; Cloud Storage's agent, a bucket's key | `roles/cloudkms.cryptoKeyEncrypterDecrypter` | the key |

A condition: `resource.name.startsWith("projects/<number>/secrets/<prefix>")`, several joined
with ` || `.
