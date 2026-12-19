Feature: How the cloud provider answers a cloud request
  The cloud provider fulfils the cloud requests that name it and no others. Whatever the kind, a
  fulfilment is acknowledged before it says anything else, says where the thing was made, says
  "Recovered" for what was already there and "Failed", with a reason a member can read, for what
  cannot be done. Nothing is deleted, ever, and every step can be repeated.

  Background:
    Given an installation whose cloud provider is "gcp"
    And the cloud provider is running in the cloud account "acme-test" with the location "europe-west2"

  Scenario: a cloud request that names another cloud provider is left alone
    Given a bucket request for "reports" that names the cloud provider "other"
    When the cloud provider sees the cloud request
    Then the cloud request has no fulfilment
    And nothing is made in the cloud account

  Scenario: a fulfilment is acknowledged before it says anything else
    Given a bucket request for "reports"
    When the cloud provider fulfils the cloud request
    Then no fulfilment of the cloud request ever says "Waiting", "Ready", "Recovered" or "Failed" without being acknowledged

  Scenario: a cloud request already fulfilled as it now is, is not fulfilled again
    Given a bucket credential request for "reports" whose fulfilment is acknowledged and says "Ready"
    When the cloud provider sees the cloud request again
    Then the cloud provider makes no storage credential
    And the fulfilment is as it was

  Scenario: a cloud request is judged as the cluster holds it now, not as it was when it was seen
    Given a bucket credential request for "reports" that the cloud provider has just fulfilled
    When the cloud provider is shown the cloud request as it was before the fulfilment
    Then the cloud provider makes no storage credential

  Scenario: every fulfilment says where the thing was made and which version of the cloud provider fulfilled it
    Given an identity request for "reports"
    When the cloud provider fulfils the cloud request
    Then the fulfilment names the cloud account "acme-test" and the location "europe-west2"
    And the fulfilment names the cloud provider and its version

  Scenario: a cloud request of a kind the cloud provider does not know says "Failed" and names the kind
    Given a cloud request for "reports" of the kind "database"
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Failed"
    And the detail names the kind "database" and the version of the cloud provider

  Scenario Outline: a cloud request whose cloud account or location is no longer where its thing was made says "Failed"
    Given a bucket request for "reports" fulfilled in the cloud account "acme-test" with the location "europe-west2"
    When the cloud request is changed to ask for <change>
    Then the fulfilment says "Failed"
    And the detail is "made in another account or location"
    And the bucket of "reports" is where it was

    Examples:
      | change                           |
      | the location "europe-west6"      |
      | the cloud account "acme-other"   |

  Scenario Outline: a cloud request that Google Cloud refuses says "Failed" with Google Cloud's reason and nothing secret
    Given a bucket request for "reports" that Google Cloud refuses because <why>
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Failed"
    And the detail gives the reason Google Cloud gave
    And the detail holds no credential and no value of a secret

    Examples:
      | why                                              |
      | the location is not one Google Cloud knows       |
      | the cloud provider lacks a role the README lists |

  Scenario Outline: a cloud request that Google Cloud cannot answer for now says "Waiting" and is tried again
    Given a bucket request for "reports"
    And Google Cloud <trouble>
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Waiting"
    And the detail says what the cloud provider waits on
    And the cloud request is fulfilled once the trouble has passed

    Examples:
      | trouble                         |
      | cannot be reached               |
      | says it is overloaded           |
      | says a quota of calls is spent  |

  Scenario: a cloud request that said "Failed" is tried again, and is fulfilled once its cause is mended
    Given a bucket request for "reports" whose fulfilment says "Failed" because the cloud provider lacks a role the README lists
    And an administrator has since granted the role
    When the retry interval passes
    Then the fulfilment says "Ready"
    And nobody changed the cloud request

  Scenario: a cloud request that goes deletes nothing
    Given a service "reports" with a bucket, a cloud identity and a storage credential the cloud provider made
    When the cloud requests of "reports" are deleted
    Then the cloud account still holds the bucket, the cloud identity and the storage credential of "reports"
    And the secret "reports-cloud-storage" still exists
    And the cloud provider made no call that deletes

  Scenario Outline: the cloud provider that stops between two steps ends in the same place when it starts again
    Given a <request> for "reports"
    And the cloud provider stops after <step>
    When the cloud provider starts again
    Then the fulfilment says "Ready"
    And the cloud account holds one <thing> for "reports"

    Examples:
      | request                   | step                                            | thing                      |
      | identity request          | making the cloud identity                       | cloud identity             |
      | bucket request            | making the bucket                               | bucket                     |
      | bucket request            | making the bucket and before granting it        | bucket                     |
      | bucket credential request | writing the secret and before the fulfilment    | working storage credential |
