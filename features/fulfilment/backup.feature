Feature: A project's backup bucket and its database's credential
  A project whose backups are kept in the cloud account asks for a backup bucket and for a
  credential by which its database reaches it. The backup bucket is named so that no service's
  bucket can share its name, and its credential is made for the project's database and refused to
  everything else.

  Background:
    Given an installation whose cloud provider is "gcp"
    And the cloud provider is running in the cloud account "acme-test" with the location "europe-west2"

  Scenario: a backup bucket is named so that no service's bucket can share its name
    Given a bucket request for the project "shop" with the purpose "backup" and the name prefix "acme"
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Ready" and names the backup bucket of "shop"
    And no bucket request with the purpose "service", for any service of any project, could be given that name

  Scenario: a backup bucket's credential is made for the project's database
    Given the backup bucket of "shop"
    And the cloud identity of the database of "shop"
    And a bucket credential request for the backup bucket of "shop" naming that cloud identity and the secret "shop-backup"
    When the cloud provider fulfils the cloud request
    Then the secret "shop-backup" holds a storage credential
    And a client that signs with it reads and writes objects in the backup bucket of "shop"

  Scenario Outline: a backup bucket's credential is refused to any cloud identity but the project's database's
    Given the backup bucket of "shop"
    And a bucket credential request for the backup bucket of "shop" naming the cloud identity of <whom>
    When the cloud provider fulfils the cloud request
    Then the fulfilment says "Failed"
    And the detail is "a backup bucket is granted only to its project's database"
    And the cloud provider makes no storage credential and grants nothing on the backup bucket

    Examples:
      | whom                                     |
      | the service "cart" of "shop"             |
      | the database of the project "bank"       |
