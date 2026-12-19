Feature: Named buckets, public buckets and one storage credential over several
  A service may name buckets of its own beside the one it asks for. Each is a bucket request that
  carries the bucket's name and whether it is public, and the service has one bucket credential
  request naming every bucket. A public bucket is read by anyone at its public address; every
  other bucket stays closed.

  Background:
    Given an installation whose cloud provider is "gcp"
    And the cloud provider is running in the cloud account "acme-test" with the location "europe-west2"
    And the cloud identity of "listings" in the project "shop"

  Scenario: a named bucket is named from the service and the name its descriptor gave it
    Given a bucket request for the named bucket "photos" of "listings" with the name prefix "acme"
    When the cloud provider fulfils the cloud request
    Then the bucket is named "acme-shop-listings", the digest of "shop.listings.photos" and "photos"
    And it is not the bucket of "listings"

  Scenario: a public bucket is read by anyone at its public address
    Given a bucket request for the named bucket "photos" of "listings" that asks for a public bucket
    When the cloud provider fulfils the cloud request
    Then the fulfilment gives the public address of the bucket
    And a reader without a credential reads an object of the bucket at its public address
    And a reader without a credential cannot write to the bucket or list it

  Scenario: a bucket made public and then asked for as not public is closed again
    Given a public bucket "photos" of "listings"
    When the cloud request is changed to not ask for a public bucket
    Then a reader without a credential is refused by the bucket
    And the fulfilment gives no public address

  Scenario: one storage credential reaches every bucket its bucket credential request names
    Given the named buckets "photos" and "exports" of "listings"
    And a bucket credential request for "listings" naming both buckets and the secret "listings-cloud-storage"
    When the cloud provider fulfils the cloud request
    Then the secret "listings-cloud-storage" holds one storage credential
    And a client that signs with it reads and writes objects in both buckets

  Scenario: a bucket named later is granted to the storage credential already issued
    Given a bucket credential request for "listings" fulfilled for the named bucket "photos" at credential generation "1"
    When the cloud request is changed to name the named bucket "exports" as well
    Then the fulfilment says that credential generation "1" is in place
    And the cloud provider makes no storage credential and writes nothing into the secret
    And a client that signs with the storage credential of "listings" reads and writes objects in both buckets
