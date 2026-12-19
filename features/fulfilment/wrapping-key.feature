Feature: Wrapping with the installation's wrapping key
  A wrapping key request asks that a cloud identity may wrap with the wrapping key the
  installation names. The cloud provider grants it only to a cloud identity it made for the same
  subject, and makes no key. A bucket request that names the wrapping key makes a bucket encrypted
  with it.

  Background:
    Given an installation whose cloud provider is "gcp"
    And the cloud provider is running in the cloud account "acme-test" with the location "europe-west2"
    And the installation names a wrapping key

  Scenario: a cloud identity made for the subject may wrap with the wrapping key
    Given the cloud identity the cloud provider made for the keyring
    And a wrapping key request of the keyring naming that cloud identity and the wrapping key
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Ready" and names the wrapping key
    And the keyring, acting as its cloud identity, wraps and unwraps with the wrapping key
    And the keyring can neither change the wrapping key nor read who else may use it

  Scenario Outline: a wrapping key request for a cloud identity not made for the subject says "Failed"
    Given a wrapping key request of the keyring naming <identity>
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Failed"
    And the detail names the cloud identity
    And nothing is granted on the wrapping key

    Examples:
      | identity                                             |
      | the cloud identity of the service "cart" of "shop"   |
      | a cloud identity the cloud provider did not make     |

  Scenario: a bucket request that names a wrapping key makes a bucket encrypted with it
    Given a bucket request for "reports" that names the wrapping key
    When the cloud provider fulfils the cloud request
    Then every object kept in the bucket of "reports" is encrypted with the wrapping key
    And the fulfilment says "Ready"
