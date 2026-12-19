Feature: A cloud identity for a service
  An identity request asks for a cloud identity for one Kubernetes ServiceAccount. The cloud
  provider makes it in the cloud account, lets that ServiceAccount and no other act as it, and
  says in the fulfilment what the identity is and how the ServiceAccount is bound to it.

  Background:
    Given an installation whose cloud provider is "gcp"
    And the cloud provider is running in the cloud account "acme-test" with the location "europe-west2"

  Scenario: an identity request makes a cloud identity that the service's instances act as
    Given an identity request for "reports" in the project "shop" naming the ServiceAccount "reports"
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Ready" and names the cloud identity of "reports"
    And the fulfilment gives the annotations that bind the ServiceAccount "reports" to the cloud identity
    And an instance running as the ServiceAccount "reports" in the namespace of "shop" acts as the cloud identity
    And an instance running as any other ServiceAccount does not

  Scenario: an identity request for a cloud identity already there says "Recovered"
    Given the cloud account already holds the cloud identity of "reports" in the project "shop"
    And an identity request for "reports" in the project "shop" with no fulfilment
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Recovered" and names the same cloud identity
    And the cloud account holds one cloud identity for "reports"

  Scenario Outline: two services whose names shorten alike are given different cloud identities
    Given an identity request for <one>
    And an identity request for <other>
    When the cloud provider fulfils both
    Then the two fulfilments name different cloud identities
    And each cloud identity is the same when its cloud request is fulfilled again

    Examples:
      | one                                                              | other                                                            |
      | "a-b" in the project "shop"                                      | "b" in the project "shop-a"                                      |
      | "reports-for-the-quarterly-board-pack-a" in the project "shop"   | "reports-for-the-quarterly-board-pack-b" in the project "shop"   |
