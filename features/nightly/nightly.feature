Feature: The nightly run against a real cloud account
  Each night, and when a maintainer asks, the nightly run holds the cloud provider to the
  platform's own cloud provider scenarios in the test account. It signs in with no stored key,
  makes its own cluster and removes it, and first sweeps what earlier runs left, since the cloud
  provider deletes nothing.

  Background:
    Given the test account, named by the repository's variables

  Scenario: the nightly run holds the cloud provider to ankka's scenarios at the ankka version it implements
    Given the cloud provider built from the commit under test
    When the nightly run runs
    Then it runs the platform's cloud provider scenarios, at the ankka version the repository names, against that cloud provider in the test account
    And it fails when any scenario fails
    And it reports each scenario that passed, failed or was not run

  Scenario: the nightly run holds the cloud provider to this repository's own scenarios in Google Cloud itself
    Given the cloud provider built from the commit under test
    And the platform's cloud provider scenarios have run
    When the nightly run goes on
    Then it runs every scenario of this repository about a fulfilment that can be run in a cluster and a cloud account, against that cloud provider in the test account
    And it names each scenario it does not run, with the reason
    And each outcome is checked in Google Cloud itself, not in what the cloud provider said

  Scenario: the nightly run signs in to Google Cloud with no stored key
    When the nightly run signs in to Google Cloud
    Then it signs in as the identity the repository's variables name, by proving which repository and branch it runs for
    And the repository holds no Google key, as a file or as a secret of its own

  Scenario: the nightly run sweeps what earlier runs left before it starts
    Given buckets, cloud identities, storage credentials, secrets and a cluster that earlier nightly runs left in the test account
    When the nightly run starts
    Then the sweep removes each of them before any scenario runs

  Scenario: the sweep takes only what a nightly run made
    Given something in the test account that no nightly run made
    When the sweep runs
    Then it is still there

  Scenario Outline: the nightly run removes its cluster when it ends, whatever the result
    Given a nightly run whose scenarios <result>
    When the nightly run ends
    Then the test account holds no cluster

    Examples:
      | result       |
      | all pass     |
      | fail         |
      | are stopped  |

  Scenario: the test account is named nowhere in the repository
    When the repository's files and its workflows are searched
    Then neither the test account, its cluster nor an identity in it is named in any of them

  Scenario Outline: a pull request does not run the nightly run
    When <event>
    Then the nightly run <runs>

    Examples:
      | event                              | runs           |
      | a pull request is opened           | does not run   |
      | a commit is pushed to a branch     | does not run   |
      | the night's schedule comes         | runs           |
      | a maintainer asks for it           | runs           |
