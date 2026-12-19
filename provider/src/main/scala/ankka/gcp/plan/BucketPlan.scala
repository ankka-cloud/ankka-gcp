package ankka.gcp.plan

import ankka.gcp.Settings
import ankka.gcp.contract.{CloudRequest, Phase, Subject}
import ankka.gcp.names.{BucketNames, IdentityNames, Locations, Roles}

/** A bucket under the contract's name, with what the request asks of it and nothing it does not. */
object BucketPlan:

  val Output: String   = "bucket"
  val Endpoint: String = "https://storage.googleapis.com"

  /** What Cloud Storage's S3 signatures are made for, wherever the bucket is. */
  val Region: String = "auto"

  object Labels:
    val ManagedBy: String = "ankka-managed-by"
    val Provider: String  = "ankka-gcp"
    val Project: String   = "ankka-project"
    val Service: String   = "ankka-service"
    val Purpose: String   = "ankka-purpose"

    def apply(subject: Subject, purpose: ankka.gcp.plan.Purpose): Map[String, String] = Map(
      ManagedBy -> Provider,
      Project   -> subject.project,
      Service   -> subject.service,
      Purpose   -> purpose.text
    )

  def nameOf(subject: Subject, settings: Settings, ask: Ask.Bucket): String =
    val prefix = if ask.namePrefix.isEmpty then settings.account else ask.namePrefix
    (ask.purpose, ask.name) match
      case (Purpose.Backup, _)           => BucketNames.backup(prefix, subject.project)
      case (Purpose.Service, Some(name)) =>
        BucketNames.named(prefix, subject.project, subject.service, name)
      case (Purpose.Service, None) => BucketNames.service(prefix, subject.project, subject.service)

  def settingsOf(subject: Subject, location: String, ask: Ask.Bucket): BucketSettings =
    BucketSettings(
      location = Locations.ofBucket(location),
      versioning = ask.versioning,
      softDeleteSeconds = ask.softDeleteDays * 86400L,
      corsOrigins = ask.corsOrigins,
      noncurrentVersionDays = ask.noncurrentVersionDays,
      kmsKey = ask.kmsKey,
      public = ask.public,
      labels = Labels(subject, ask.purpose)
    )

  def decide(
      request: CloudRequest,
      settings: Settings,
      answering: Answering,
      ask: Ask.Bucket,
      observed: Observed.Bucket
  ): Decision =
    val subject = request.spec.subject
    val name    = nameOf(subject, settings, ask)
    val wanted  = settingsOf(subject, answering.askedLocation, ask)
    val member  = IdentityNames.member(answering.ownIdentity)

    val keyGrant = for
      key   <- ask.kmsKey
      agent <- observed.keyAgent if !agent.mayUse
    yield Action.GrantOnKey(key, Roles.EncrypterDecrypter, IdentityNames.member(agent.email))

    def granting(policy: Policy): Vector[Action] =
      val own = Option.when(observed.identityThere && !policy.grants(Roles.ObjectUser, member))(
        Action.GrantOnBucket(name, Roles.ObjectUser, member)
      )
      val anyone = Option.when(ask.public && !policy.grants(Roles.ObjectViewer, Roles.Anyone))(
        Action.GrantOnBucket(name, Roles.ObjectViewer, Roles.Anyone)
      )
      (own ++ anyone).toVector

    def answer(phase: Phase): Report = Report.Say(
      answering.fulfilled(
        phase,
        Map(Output -> name, "endpoint" -> Endpoint, "region" -> Region) ++
          Option.when(ask.public)("publicUrl" -> s"$Endpoint/$name")
      )
    )

    observed.bucket match
      case BucketSeen.HeldOutside(reason) =>
        Plan.say(
          answering.failed(
            s"the bucket name $name is held outside this account${BucketSeen.because(reason)}"
          )
        )

      case BucketSeen.Absent =>
        Decision(
          answering
            .acknowledging(s"the bucket $name", Output)
            .map(Action.Acknowledge(_))
            .toVector ++
            keyGrant ++ Vector(Action.MakeBucket(name, wanted)) ++ granting(
              Policy("", Vector.empty)
            ),
          answer(Phase.Ready)
        )

      case BucketSeen.Ours(held, _) if held.location != wanted.location =>
        Plan.say(answering.moved)

      case BucketSeen.Ours(held, _) if madeForAnother(held.labels, subject) =>
        Plan.say(answering.failed(s"the bucket $name was not made for this subject"))

      case BucketSeen.Ours(held, policy) =>
        // Closed before it is said to be, opened only once it may be.
        val closing = Option.when(!ask.public && policy.grants(Roles.ObjectViewer, Roles.Anyone))(
          Action.RevokeOnBucket(name, Roles.ObjectViewer, Roles.Anyone)
        )
        val changing = Option.when(held != wanted)(Action.ChangeBucket(name, wanted))
        Decision(
          (keyGrant ++ closing ++ changing).toVector ++ granting(policy),
          answer(answering.found(Output))
        )

  /** A bucket with no label of ours is an administrator's under our name, and is taken as found. */
  private def madeForAnother(labels: Map[String, String], subject: Subject): Boolean =
    labels.contains(Labels.ManagedBy) && !madeFor(labels, subject)

  def madeFor(labels: Map[String, String], subject: Subject): Boolean =
    labels.get(Labels.Project).contains(subject.project) &&
      labels.getOrElse(Labels.Service, "") == subject.service
