Feature: Installing the cloud provider
  An administrator installs the cloud provider beside the platform's cloud provider component,
  which gives it its namespace, its identity in the cluster, its grant and its settings. The
  install adds the cloud provider's workload and binds that identity to a Google identity whose
  roles the README lists. The cloud provider holds no Google key.

  Scenario: the cloud provider reaches Google Cloud as its workload identity and holds no Google key
    Given an installation with the cloud provider installed as the README says
    When the cloud provider fulfils a cloud request
    Then it reached Google Cloud as its workload identity
    And neither the install, the image nor the running workload holds a Google key

  Scenario Outline: the cloud provider whose settings name another cloud provider, or no cloud account or location, does not start, and says which setting
    Given settings that <settings>
    When the cloud provider starts
    Then the cloud provider stops and says which setting is wrong
    And no cloud request is fulfilled

    Examples:
      | settings                            |
      | name the cloud provider "none"      |
      | name the cloud provider "other"     |
      | name no cloud account               |
      | name no location                    |

  Scenario: the install adds only the cloud provider's workload and the binding of its identity
    Given the platform's cloud provider component
    When an administrator applies the install
    Then the namespace of the cloud provider holds the cloud provider's workload, reading the component's settings
    And the identity of the cloud provider in the cluster is bound to its Google identity
    And the grant of the cloud provider in the cluster is the component's, unchanged

  Scenario: the roles the README lists are enough to fulfil every kind of cloud request, and the cloud provider uses no other
    Given a Google identity with the roles the README lists and no other
    When the cloud provider, acting as it, fulfils a cloud request of each of the six kinds
    Then each fulfilment says "Ready"
    And every permission the cloud provider used is in a role the README lists
