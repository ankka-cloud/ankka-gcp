Feature: A storage credential replaced, and the old one ended
  Raising the credential generation of a bucket credential request asks for a new storage
  credential in the same secret. The old one goes on working until the rotation grace has passed
  since the fulfilment said the new one was in place, and is then ended. An ended storage
  credential is refused by Google Cloud and kept: the cloud provider deletes nothing.

  Background:
    Given an installation whose cloud provider is "gcp"
    And the cloud provider is running in the cloud account "acme-test" with the location "europe-west2"
    And the rotation grace is "1 hour"
    And a service "reports" with a storage credential at credential generation "1"

  Scenario: raising the credential generation writes a new storage credential into the same secret
    When the credential generation of the bucket credential request of "reports" is raised to "2"
    Then the secret "reports-cloud-storage" holds a new storage credential
    And the fulfilment says that credential generation "2" is in place, and when

  Scenario: the old storage credential works until the rotation grace has passed, and is refused afterwards
    Given the credential generation of the bucket credential request of "reports" was raised to "2"
    When "59 minutes" have passed since the fulfilment said credential generation "2" is in place
    Then the storage credential of credential generation "1" reads the bucket of "reports"
    When the rotation grace has passed since the fulfilment
    Then the storage credential of credential generation "1" is refused by the bucket of "reports"
    And the storage credential of credential generation "2" reads the bucket of "reports"

  Scenario: the cloud provider that restarts inside the rotation grace still ends the old storage credential
    Given the credential generation of the bucket credential request of "reports" was raised to "2"
    And the cloud provider restarts before the rotation grace has passed
    When the rotation grace has passed since the fulfilment
    Then the storage credential of credential generation "1" is refused by the bucket of "reports"

  Scenario: a storage credential made and never written is ended at the next pass
    Given the cloud provider stopped after making a storage credential for credential generation "2" and before writing the secret
    When the cloud provider starts again
    Then the secret "reports-cloud-storage" holds a new storage credential
    And the storage credential that was never written is ended once the rotation grace has passed
    And one storage credential of "reports" works

  Scenario: an ended storage credential is kept, not deleted
    Given the storage credential of credential generation "1" has been ended
    When the cloud account is read
    Then the cloud account still holds the storage credential of credential generation "1", ended
    And the cloud provider made no call that deletes

  Scenario: a cloud identity that already has ten storage credentials is refused another, and the fulfilment says why
    Given the cloud identity of "reports" has ten storage credentials, ended ones counted
    When the credential generation of the bucket credential request of "reports" is raised
    Then the fulfilment says "Failed"
    And the detail names the limit of ten and the cloud identity of "reports"
    And the secret "reports-cloud-storage" is as it was
    And the storage credential in place still works

  Scenario: a second bucket credential request for a cloud identity that already has one is refused
    Given a second bucket credential request that names the cloud identity of "reports" and the secret "other"
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Failed"
    And the detail names the bucket credential request that already holds the cloud identity
    And the cloud provider makes no storage credential
