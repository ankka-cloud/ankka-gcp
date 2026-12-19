Feature: A secret kept in step with a project's entries
  A secret sync request names a secret of the cluster, the entries it holds and where the cloud
  account keeps each entry's value, with an entry generation the platform raises on any change.
  The cloud provider writes the values into the secret and says which entry generation it kept in
  step. It writes the secret and never reads it, and no value appears anywhere else.

  Background:
    Given an installation whose cloud provider is "gcp"
    And the cloud provider is running in the cloud account "acme-test" with the location "europe-west2"
    And the cloud account holds a value for the entries "STRIPE_KEY" and "WEBHOOK_KEY" of the project secret "checkout" of "shop"
    And a secret sync request for "shop" naming the secret "checkout", those entries and the entry generation "7"

  Scenario: a secret sync request writes each entry's value into the named secret
    Given no secret "checkout" exists
    When the cloud provider fulfils the cloud request
    Then the secret "checkout" holds the value of "STRIPE_KEY" and the value of "WEBHOOK_KEY"
    And the fulfilment says "Ready" and that the entry generation "7" is kept in step

  Scenario: a secret sync request whose secret is already there writes the entries into it
    Given the secret "checkout" already exists with the entries "STRIPE_KEY" and "OTHER"
    When the cloud provider fulfils the cloud request
    Then the secret "checkout" holds the value of "STRIPE_KEY" and the value of "WEBHOOK_KEY" as the cloud account holds them
    And the fulfilment says that the entry generation "7" is kept in step

  Scenario: a raised entry generation is kept in step within one minute, and the fulfilment says which
    Given the cloud request is fulfilled
    And the value of "STRIPE_KEY" is set again in the cloud account
    When the entry generation of the cloud request is raised to "8"
    Then within one minute the secret "checkout" holds the new value of "STRIPE_KEY"
    And the fulfilment says that the entry generation "8" is kept in step

  Scenario: an entry with no value in the cloud account is taken out of the secret
    Given the cloud request is fulfilled
    And the value of "WEBHOOK_KEY" is removed in the cloud account
    When the entry generation of the cloud request is raised to "8"
    Then the secret "checkout" holds the value of "STRIPE_KEY" and no entry "WEBHOOK_KEY"
    And the fulfilment says that the entry generation "8" is kept in step

  Scenario: no value of an entry appears in a fulfilment or in what the cloud provider logs
    When the cloud provider fulfils the cloud request
    Then the fulfilment holds no value of an entry
    And nothing the cloud provider logged holds a value of an entry
