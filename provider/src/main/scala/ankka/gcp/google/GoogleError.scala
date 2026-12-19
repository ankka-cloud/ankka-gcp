package ankka.gcp.google

/** Why Google Cloud did not do what was asked, told apart by what the provider does next. */
enum GoogleError:
  /** What was asked about does not exist. */
  case NotFound(message: String)

  /** What was to be made is already there, or what was to be changed was changed meanwhile. */
  case AlreadyExists(what: String)

  /** Google Cloud will not, and said why. `message` is its own, and is shown to a member. */
  case Refused(message: String)

  /** The identity has as many storage credentials as Google Cloud keeps for one. */
  case TooManyCredentials(message: String)

  /**
   * Not yet: something made a moment ago that Google Cloud does not see everywhere, or a race lost.
   */
  case NotYet(what: String)

  /** Google Cloud cannot be reached, is overloaded, or has had enough calls for now. */
  case Unavailable(what: String)
