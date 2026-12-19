Feature: A bucket in Google Cloud Storage
  A bucket request asks for a bucket with a purpose, in a location, with what the descriptor asks
  of it. The cloud provider makes it under the contract's name rule, closed to anyone without a
  credential, and says in the fulfilment its name and how a service reaches it. A bucket is made
  once, changed in place, never moved and never deleted.

  Background:
    Given an installation whose cloud provider is "gcp"
    And the cloud provider is running in the cloud account "acme-test" with the location "europe-west2"

  Scenario Outline: a bucket request makes a bucket named by the contract's rule
    Given a bucket request for <service> in the project <project> with the name prefix "acme"
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Ready"
    And the bucket is named <bucket>
    And the fulfilment gives the address and the region a service reaches the bucket with

    Examples:
      | service                                                    | project | bucket                                                                |
      | "reports"                                                  | "shop"  | "acme-shop-reports" and the digest of "shop.reports"                  |
      | "a-b"                                                      | "shop"  | "acme-shop-a-b" and the digest of "shop.a-b"                          |
      | "b"                                                        | "shop-a" | "acme-shop-a-b" and the digest of "shop-a.b"                         |
      | "reports-for-the-quarterly-board-pack-and-its-appendices"  | "shop"  | a name of 63 characters that ends with the digest, never shortened    |

  Scenario Outline: a bucket is made with what the bucket request asks of it
    Given a bucket request for "reports" that asks for <asked>
    When the cloud provider fulfils the cloud request
    Then the bucket of "reports" has <had>

    Examples:
      | asked                                         | had                                                    |
      | the location "europe-west6"                   | the location "europe-west6"                            |
      | versioning                                    | every version of an object kept                        |
      | a soft-delete window of "7" days              | a deleted object recoverable for "7" days              |
      | a soft-delete window of "0" days              | no soft-delete window                                  |
      | the origins "https://app.example.test"        | a browser at "https://app.example.test" admitted       |
      | a noncurrent version age of "30" days         | a version no longer current removed after "30" days    |
      | no noncurrent version age                     | no rule that removes a version                         |

  Scenario: a bucket that is not public is closed to anyone without a credential
    Given a bucket request for "reports" that does not ask for a public bucket
    When the cloud provider fulfils the cloud request
    Then a reader without a credential is refused by the bucket of "reports"
    And the bucket of "reports" cannot be made public by a grant on one object

  Scenario: a bucket request whose bucket is already there says "Recovered"
    Given the cloud account already holds the bucket of "reports"
    And a bucket request for "reports" with no fulfilment
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Recovered" and names the bucket "reports" had
    And every object in the bucket is still there

  Scenario: a bucket whose name another customer of Google Cloud holds is refused, never adopted
    Given a bucket request for "reports" whose bucket's name is held outside the cloud account
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Failed"
    And the detail names the bucket
    And the cloud provider grants nothing on that bucket

  Scenario: a bucket request that asks something else of a bucket already made changes the bucket in place
    Given a bucket request for "reports" fulfilled with a soft-delete window of "7" days
    When the cloud request is changed to ask for a soft-delete window of "30" days
    Then the fulfilment is acknowledged and says "Ready"
    And the bucket of "reports" has a deleted object recoverable for "30" days
    And the bucket is the one "reports" had

  Scenario: a service's cloud identity is granted on its own bucket and on nothing else
    Given the cloud identity and the bucket of "reports"
    And the cloud identity and the bucket of "billing"
    When an instance of "reports" acts as its cloud identity
    Then it reads and writes objects in the bucket of "reports"
    And it is refused by the bucket of "billing"
    And it can make no bucket and change no grant
