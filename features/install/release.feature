Feature: Releasing the cloud provider
  A release is a version tag. It publishes one image of the cloud provider under that version,
  and the install at that tag names that image. Nothing else publishes anything.

  Scenario: a version tag publishes one image of the cloud provider, and nothing else publishes one
    Given the repository at a commit that passes its checks
    When the version tag "v0.1.0" is pushed
    Then one image of the cloud provider is published with the version "0.1.0"
    And the install at that tag names the image with the version "0.1.0"

  Scenario Outline: nothing but a version tag publishes an image
    Given the repository at a commit that passes its checks
    When <event>
    Then no image is published

    Examples:
      | event                                 |
      | a commit is merged to the main branch |
      | a pull request is opened              |
