Feature: A storage credential written once
  A bucket credential request asks for a credential by which one cloud identity reaches its
  buckets, written into a named secret. The cloud provider makes a storage credential and offers
  the secret once. If the secret was already there, what is in it stays and no storage credential
  made for the cloud request is left working. The cloud provider never reads a secret, the one it
  wrote included.

  Background:
    Given an installation whose cloud provider is "gcp"
    And the cloud provider is running in the cloud account "acme-test" with the location "europe-west2"
    And the cloud identity and the bucket of "reports"

  Scenario: a bucket credential request is fulfilled by offering the secret once
    Given a bucket credential request for "reports" naming the secret "reports-cloud-storage"
    And no secret "reports-cloud-storage" exists
    When the cloud provider fulfils the cloud request
    Then the secret "reports-cloud-storage" holds a storage credential in the entries "ANKKA_S3_ACCESS_KEY" and "ANKKA_S3_SECRET_KEY"
    And the fulfilment says "Ready" and names the secret "reports-cloud-storage"
    And the fulfilment says that credential generation "1" is in place, and when

  Scenario: a bucket credential request whose secret is already there leaves it alone
    Given a bucket credential request for "reports" naming the secret "reports-cloud-storage"
    And the secret "reports-cloud-storage" already exists
    When the cloud provider fulfils the cloud request
    Then no storage credential made for the cloud request is left working
    And the fulfilment says "Ready" and names the secret "reports-cloud-storage"
    And the storage credential in the secret is the one it held before

  Scenario: a secret written while the storage credential is being made is left alone
    Given a bucket credential request for "reports" naming the secret "reports-cloud-storage"
    And the secret "reports-cloud-storage" is written by another while the cloud provider is making the storage credential
    When the cloud provider fulfils the cloud request
    Then the cloud provider ends the storage credential it had just made
    And the fulfilment says "Ready" and names the secret "reports-cloud-storage"
    And the storage credential in the secret is the one it held before

  Scenario: a storage credential reaches its own bucket and is refused by another service's
    Given the storage credential of "reports"
    And the bucket of "billing"
    When a client signs with the storage credential of "reports"
    Then it reads and writes objects in the bucket of "reports"
    And it is refused by the bucket of "billing"

  Scenario Outline: a bucket credential request that names something not yet made says "Waiting"
    Given a bucket credential request for "invoices" naming <missing> that does not exist yet
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Waiting"
    And the detail names what the cloud provider waits on
    And the cloud provider makes no storage credential

    Examples:
      | missing          |
      | a cloud identity |
      | a bucket         |

  Scenario: the cloud provider never reads a secret
    Given a service "reports" with a storage credential the cloud provider made
    When the cloud provider has fulfilled every cloud request of "reports"
    Then the cloud provider made no call that reads or lists a secret
