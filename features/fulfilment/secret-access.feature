Feature: What a cloud identity may do to which secrets
  A secret access request says which secrets of the cloud account a cloud identity may own and
  which it may only read, each by the prefix of the secrets' ids, since a service names its
  secrets while it runs. The cloud provider writes those grants and no others.

  Background:
    Given an installation whose cloud provider is "gcp"
    And the cloud provider is running in the cloud account "acme-test" with the location "europe-west2"
    And the cloud identity of "payments" in the project "shop"
    And a secret access request for "payments" to own the prefix "s_shop_payments_" and read the prefix "p_shop_"

  Scenario: a cloud identity owns the secrets under the prefixes it is given to own
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Ready"
    And "payments", acting as its cloud identity, makes the secret "s_shop_payments_api-key", adds a value, reads it, lists its values, destroys one and deletes the secret

  Scenario: a cloud identity reads the secrets under the prefixes it is given to read, and can do nothing else to them
    Given the cloud account holds the secret "p_shop_checkout__STRIPE_uKEY"
    When the cloud provider fulfils the cloud request
    Then "payments", acting as its cloud identity, reads the secret "p_shop_checkout__STRIPE_uKEY"
    And "payments" is refused when it adds a value to it, destroys one or deletes it

  Scenario Outline: a cloud identity is refused a secret under any other prefix, and cannot list secrets
    Given the cloud account holds the secret <secret>
    When the cloud provider fulfils the cloud request
    Then "payments", acting as its cloud identity, is refused when it reads the secret <secret>
    And "payments" is refused when it lists the secrets of the cloud account

    Examples:
      | secret                         |
      | "s_shop_billing_api-key"       |
      | "p_bank_checkout__STRIPE_uKEY" |
      | "s_shop_payments"              |

  Scenario: a secret access request that names fewer prefixes takes the others away
    Given the cloud request is fulfilled
    When the cloud request is changed to read no prefix
    Then the fulfilment is acknowledged and says "Ready"
    And "payments", acting as its cloud identity, is refused when it reads the secret "p_shop_checkout__STRIPE_uKEY"
    And "payments" still owns the secrets under "s_shop_payments_"

  Scenario: a secret access request for a cloud identity not made for its subject says "Failed"
    Given a secret access request for "ledger" that names the cloud identity of the service "cart" of "shop"
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Failed"
    And the detail names the cloud identity

  Scenario: a secret access request whose own cloud identity is not made yet says "Waiting"
    Given a secret access request for "ledger" whose cloud identity does not exist yet
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Waiting"
    And the detail names what the cloud provider waits on
