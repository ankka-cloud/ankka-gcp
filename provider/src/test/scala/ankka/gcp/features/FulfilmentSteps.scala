package ankka.gcp.features

import ankka.gcp.contract.*
import ankka.gcp.google.{Call, GoogleError}
import ankka.gcp.names.{BucketNames, Digest, IdentityNames, Locations}
import ankka.gcp.plan.{BucketSettings, StorageKey}
import ankka.testkit.GherkinSuite

import java.time.Duration
import scala.collection.mutable

/** Every step of `features/fulfilment/`, once, for whichever world the suite is given. */
abstract class FulfilmentSteps(world: World) extends GherkinSuite("../features/fulfilment"):

  override def beforeEach(context: BeforeEach): Unit =
    subjects.clear()
    asked = None
    others = Vector.empty
    before = Map.empty
    signing = None
    kept = None
    first = None
    credentials = Map.empty
    world.begin()
  override def afterEach(context: AfterEach): Unit = world.end()

  // ── the scenario's requests ───────────────────────────────────────────────

  /** A request the scenario is about, written when the provider is to fulfil it. */
  private final case class Asked(ref: Ref, spec: Spec):
    def subject: Subject                          = spec.subject
    def asking(changes: (String, String)*): Asked =
      copy(spec = spec.copy(parameters = spec.parameters ++ changes))

  /**
   * The project of each service the scenario has named, for the steps that name only the service.
   */
  private val subjects = mutable.Map.empty[String, Subject]

  private var asked: Option[Asked]                    = None
  private var others: Vector[Asked]                   = Vector.empty
  private var before: Map[String, Vector[StorageKey]] = Map.empty
  private var signing: Option[Caller]                 = None
  private var kept: Option[Map[String, String]]       = None
  private var first: Option[Status]                   = None
  private var credentials: Map[Long, Caller]          = Map.empty

  private def current: Asked = asked.getOrElse(fail("no cloud request was described"))

  private def service(name: String, project: String = "shop"): Subject =
    subjects.getOrElseUpdate(name, world.subject(project, name))
  private def projectOf(name: String): Subject =
    world.subject(name, "").copy(service = "")

  private def emailOf(subject: Subject): String =
    IdentityNames.emailOf(subject, world.settings.account)

  private def request(
      subject: Subject,
      kind: Kind,
      suffix: String,
      credential: Long = 0
  )(parameters: (String, String)*): Asked =
    val name =
      if subject.service.isEmpty then s"${subject.project}.$suffix"
      else s"${subject.service}-$suffix"
    Asked(
      Ref(world.namespace(subject), name),
      Spec("gcp", kind, subject, credential, parameters.toMap)
    )

  private def identity(subject: Subject, serviceAccount: String = ""): Asked =
    val account = Vector(serviceAccount, subject.service, "database").find(_.nonEmpty).get
    request(subject, Kind.Identity, "identity")("serviceAccount" -> account)

  private def bucket(subject: Subject, changes: (String, String)*): Asked =
    val named  = changes.toMap.get("name").fold("")(n => s"-$n")
    val backup = if changes.toMap.get("purpose").contains("backup") then "backup-" else ""
    request(subject, Kind.Bucket, s"${backup}bucket$named")(
      Seq(
        "purpose"               -> "service",
        "location"              -> world.settings.location,
        "versioning"            -> "false",
        "softDeleteDays"        -> "0",
        "corsOrigins"           -> "",
        "kmsKey"                -> "",
        "namePrefix"            -> "",
        "noncurrentVersionDays" -> ""
      ) ++ changes*
    )

  private def credential(
      subject: Subject,
      secret: String,
      buckets: Vector[String],
      generation: Long = 1
  ): Asked =
    request(subject, Kind.BucketCredential, "storage-credential", generation)(
      (if buckets.size == 1 then "bucket" else "buckets") -> buckets.mkString(","),
      "identity"                                          -> emailOf(subject),
      "secretName"                                        -> world.secretName(secret)
    )

  /** Write a request and let the provider do all it will about it. */
  private def fulfil(request: Asked): Status =
    world.write(request.ref, request.spec)
    world.settle(request.ref)
    statusOf(request)

  private def fulfilled(request: Asked): Status =
    val status = fulfil(request)
    assert(status.fulfilled, s"${request.ref} says $status")
    status

  private def statusOf(request: Asked): Status =
    world
      .request(request.ref)
      .flatMap(_.status)
      .getOrElse(fail(s"${request.ref} has no fulfilment"))
  private def status: Status = statusOf(current)
  private def detail: String = status.detail.getOrElse(fail(s"no detail in $status"))

  private def describe(request: Asked): Unit = asked = Some(request)

  /** The request under test, fulfilled, with what was there just before remembered. */
  private def fulfilCurrent(): Unit =
    val email = emailOf(current.subject)
    before += email -> world.storageKeys(email)
    kept = secretOf(current)
    fulfil(current): Unit

  private def change(to: Asked): Unit =
    describe(to)
    fulfilCurrent()

  private def secretOf(request: Asked): Option[Map[String, String]] =
    request.spec.parameters.get("secretName").flatMap(world.secret(request.ref.namespace, _))

  private def madeSince(email: String): Vector[StorageKey] =
    val known = before.getOrElse(email, Vector.empty).map(_.id).toSet
    world.storageKeys(email).filterNot(k => known(k.id))

  private def bucketOf(request: Asked): String    = statusOf(request).outputs("bucket")
  private def named(name: String): BucketSettings =
    world.bucket(name).getOrElse(fail(s"the cloud account holds no bucket $name"))

  private def signer(request: Asked): Caller =
    val entries = secretOf(request).getOrElse(fail(s"no secret of ${request.ref}"))
    Caller.Signed(entries("ANKKA_S3_ACCESS_KEY"), entries("ANKKA_S3_SECRET_KEY"))

  private def reaches(by: Caller, bucket: String): Unit =
    val within = by match
      case Caller.Signed(_, _) => World.NewCredential
      case _                   => World.ChangedPolicy
    for act <- Vector(ObjectAct.Write, ObjectAct.Read) do
      world.eventually(s"$act in $bucket", within)(world.objectAct(by, act, bucket))
  private def refusedBy(by: Caller, bucket: String): Unit =
    val within = by match
      case Caller.Signed(_, _) => World.EndedCredential
      case _                   => World.ChangedPolicy
    for act <- ObjectAct.values do
      world.eventually(s"no $act in $bucket", within)(!world.objectAct(by, act, bucket))
  private def eventually(what: String)(check: => Boolean): Unit =
    world.eventually(what, World.ChangedPolicy)(check)

  /** An identity, a bucket and a storage credential, as a service that asks for a bucket has. */
  private def withCredential(subject: Subject, secret: String): (Asked, Asked, Asked) =
    val who   = identity(subject)
    val where = bucket(subject)
    fulfilled(who)
    val name   = fulfilled(where).outputs("bucket")
    val signed = credential(subject, secret, Vector(name))
    fulfilled(signed)
    (who, where, signed)

  // ── backgrounds ───────────────────────────────────────────────────────────

  Given("an installation whose cloud provider is {string}") { (name: String) =>
    assertEquals(name, world.settings.provider)
  }
  Given("the cloud provider is running in the cloud account {string} with the location {string}") {
    (_: String, _: String) => assert(world.settings.account.nonEmpty)
  }
  Given("the cloud identity and the bucket of {string}") { (name: String) =>
    val subject = service(name)
    fulfilled(identity(subject))
    fulfilled(bucket(subject))
  }
  Given("the cloud identity of {string} in the project {string}") { (name: String, project: String) =>
    fulfilled(identity(service(name, project)))
  }

  // ── fulfilling ────────────────────────────────────────────────────────────

  When("the cloud provider fulfils the cloud request")(() => fulfilCurrent())
  Given("the cloud request is fulfilled") { () =>
    fulfilCurrent()
    assert(status.fulfilled, s"$status")
  }

  private def phase(text: String): Phase = Phase.valueOf(text)

  Then("the fulfilment says {string}") { (text: String) =>
    assertEquals(status.phase, Some(phase(text)), s"$status")
  }
  Then("the fulfilment is acknowledged and says {string}") { (text: String) =>
    assertEquals(status.phase, Some(phase(text)), s"$status")
    assertEquals(status.observedGeneration, world.request(current.ref).map(_.generation))
  }
  Then("the detail names the cloud identity") { () =>
    assert(detail.contains(current.spec.parameters("identity")), detail)
  }
  Then("the detail names what the cloud provider waits on") { () =>
    val p = current.spec.parameters
    assert(
      (p.get("identity") ++ p.get("bucket")).exists(v => detail.contains(v)) &&
        detail.startsWith("waiting on "),
      detail
    )
  }
  Then("the cloud provider makes no storage credential") { () =>
    assertEquals(madeSince(emailOf(current.subject)), Vector.empty)
  }
  Then("the detail is {string}")((text: String) => assertEquals(detail, text))

  // ── answering.feature ─────────────────────────────────────────────────────

  Given("a bucket request for {string} that names the cloud provider {string}") {
    (name: String, provider: String) =>
      val request = bucket(service(name))
      describe(request.copy(spec = request.spec.copy(provider = provider)))
  }
  When("the cloud provider sees the cloud request") { () =>
    world.write(current.ref, current.spec)
    // Something of its own answered after it: the other was seen, and left.
    fulfilled(identity(service("witness")))
  }
  Then("the cloud request has no fulfilment") { () =>
    assertEquals(world.request(current.ref).flatMap(_.status), None)
  }
  Then("nothing is made in the cloud account") { () =>
    val name =
      BucketNames.service(world.settings.account, current.subject.project, current.subject.service)
    assertEquals(world.bucket(name), None)
  }

  Given("a bucket request for {string}")((name: String) => describe(bucket(service(name))))
  Then(
    "no fulfilment of the cloud request ever says {string}, {string}, {string} or {string} without being acknowledged"
  ) { (_: String, _: String, _: String, _: String) =>
    val statuses =
      world.offline("what was said in passing is not seen from outside").cluster.statuses
    val said = statuses.filter(_._1 == current.ref).map(_._2)
    // Two: that the bucket is being made, and that it is.
    assertEquals(said.size, 2)
    assert(said.forall(s => s.phase.isDefined && s.observedGeneration.contains(1L)), s"$said")
  }

  Given(
    "a bucket credential request for {string} whose fulfilment is acknowledged and says {string}"
  ) { (name: String, _: String) =>
    val (_, _, signed) = withCredential(service(name), s"$name-cloud-storage")
    describe(signed)
    first = Some(status)
    before += emailOf(signed.subject) -> world.storageKeys(emailOf(signed.subject))
  }
  When("the cloud provider sees the cloud request again") { () =>
    world.restart()
    fulfilled(identity(service("witness")))
  }
  Then("the fulfilment is as it was")(() => assertEquals(Some(status), first))

  Given("a bucket credential request for {string} that the cloud provider has just fulfilled") {
    (name: String) =>
      val (_, _, signed) = withCredential(service(name), s"$name-cloud-storage")
      describe(signed)
      before += emailOf(signed.subject) -> world.storageKeys(emailOf(signed.subject))
  }
  When("the cloud provider is shown the cloud request as it was before the fulfilment") { () =>
    // What an event carries is only a name: there is no copy to judge a request from.
    val offline = world.offline("a stale copy cannot be made to order")
    offline.cluster.tellAgain(current.ref)
    offline.run()
  }

  Given("a/an identity request for {string}")((name: String) => describe(identity(service(name))))
  Then("the fulfilment names the cloud account {string} and the location {string}") {
    (_: String, _: String) =>
      assertEquals(status.account, Some(world.settings.account))
      assertEquals(status.location, Some(world.settings.location))
  }
  Then("the fulfilment names the cloud provider and its version") { () =>
    assert(status.providerVersion.exists(_.matches("ankka-gcp \\S+")), s"$status")
  }

  Given("a cloud request for {string} of the kind {string}") { (name: String, kind: String) =>
    describe(request(service(name), Kind.of(kind), kind)())
  }
  Then("the detail names the kind {string} and the version of the cloud provider") { (kind: String) =>
    assert(detail.contains(kind) && detail.contains(world.settings.version), detail)
  }

  Given(
    "a bucket request for {string} fulfilled in the cloud account {string} with the location {string}"
  ) { (name: String, _: String, _: String) =>
    describe(bucket(service(name)))
    fulfilled(current): Unit
    first = Some(status)
  }
  When("the cloud request is changed to ask for the location {string}") { (location: String) =>
    change(current.asking("location" -> location))
  }
  When("the cloud request is changed to ask for the cloud account {string}") { (account: String) =>
    val offline =
      world.offline("needs the provider restarted under settings naming a second account")
    // A request names no account: the one it is made in is the installation's.
    offline.restartWith(offline.settings.copy(account = account))
  }
  Then("the bucket of {string} is where it was") { (_: String) =>
    val bucket = first.get.outputs("bucket")
    val wanted = Locations.ofBucket(first.get.location.get)
    assertEquals(named(bucket).location, wanted)
    assertEquals(status.outputs, first.get.outputs)
    assertEquals(status.account, first.get.account)
    if world.settings.version.contains("test") then
      val offline = world.offline("the clock is the suite's only offline")
      val said    = status
      offline.pass(Duration.ofMinutes(6))
      offline.restart()
      assertEquals(status, said)
      assertEquals(offline.google.buckets.keySet.toSet, Set(bucket))
  }

  Given(
    "a bucket request for {string} that Google Cloud refuses because the location is not one Google Cloud knows"
  ) { (name: String) =>
    describe(bucket(service(name), "location" -> "atlantis-north1"))
  }
  private val lacked = "storage.buckets.create"
  Given(
    "a bucket request for {string} that Google Cloud refuses because the cloud provider lacks a role the README lists"
  ) { (name: String) =>
    world
      .offline("taking a role from the provider would fail every scenario beside")
      .google
      .lacking = Set(lacked)
    describe(bucket(service(name)))
  }
  Then("the detail gives the reason Google Cloud gave") { () =>
    assert(detail.contains("location") || detail.contains(lacked), detail)
  }
  Then("the detail holds no credential and no value of a secret") { () =>
    assert(!detail.contains("Bearer") && !detail.contains("hmac-secret"), detail)
  }

  private def trouble(error: GoogleError): Unit =
    world.offline("real trouble cannot be made to order").google.trouble = Some(error)
  Given("Google Cloud cannot be reached") { () =>
    trouble(GoogleError.Unavailable("Google Cloud, which cannot be reached"))
  }
  Given("Google Cloud says it is overloaded") { () =>
    trouble(GoogleError.Unavailable("Google Cloud, which says it is overloaded (HTTP 503)"))
  }
  Given("Google Cloud says a quota of calls is spent") { () =>
    trouble(GoogleError.Unavailable("Google Cloud, which says a quota of calls is spent"))
  }
  Then("the detail says what the cloud provider waits on") { () =>
    assert(detail.startsWith("waiting on Google Cloud, which "), detail)
  }
  Then("the cloud request is fulfilled once the trouble has passed") { () =>
    val offline = world.offline("real trouble cannot be made to order")
    offline.pass(Duration.ofSeconds(2))
    assertEquals(status.phase, Some(Phase.Waiting))
    offline.google.trouble = None
    offline.pass(Duration.ofSeconds(4))
    assertEquals(status.phase, Some(Phase.Ready), s"$status")
  }

  Given(
    "a bucket request for {string} whose fulfilment says {string} because the cloud provider lacks a role the README lists"
  ) { (name: String, says: String) =>
    world.offline("a refusal cannot be made and mended to order").google.lacking = Set(lacked)
    describe(bucket(service(name)))
    fulfilCurrent()
    assertEquals(status.phase, Some(phase(says)))
    first = Some(status)
  }
  Given("an administrator has since granted the role") { () =>
    world.offline("a refusal cannot be made and mended to order").google.lacking = Set.empty
  }
  When("the retry interval passes") { () =>
    val offline = world.offline("a refusal cannot be made and mended to order")
    offline.pass(Duration.ofSeconds(299))
    assertEquals(Some(status), first)
    offline.pass(Duration.ofSeconds(1))
  }
  Then("nobody changed the cloud request") { () =>
    assertEquals(world.request(current.ref).map(_.generation), Some(1L))
  }

  Given(
    "a service {string} with a bucket, a cloud identity and a storage credential the cloud provider made"
  ) { (name: String) =>
    val (who, where, signed) = withCredential(service(name), s"$name-cloud-storage")
    others = Vector(who, where, signed)
    first = Some(statusOf(where))
    describe(signed)
  }
  When("the cloud requests of {string} are deleted") { (_: String) =>
    others.foreach(r => world.delete(r.ref))
    fulfilled(identity(service("witness")))
  }
  Then(
    "the cloud account still holds the bucket, the cloud identity and the storage credential of {string}"
  ) { (name: String) =>
    named(first.get.outputs("bucket"))
    assert(world.identityThere(emailOf(service(name))))
    assertEquals(world.storageKeys(emailOf(service(name))).count(_.active), 1)
  }
  Then("the secret {string} still exists") { (name: String) =>
    assert(world.secret(current.ref.namespace, world.secretName(name)).isDefined)
  }
  Then("the cloud provider made no call that deletes")(() => noDeletes())

  /** Offline, by every call made; in a real account, by the account's own log of calls. */
  protected def noDeletes(): Unit

  Given("a bucket credential request for {string}") { (name: String) =>
    val subject = service(name)
    fulfilled(identity(subject))
    val held = fulfilled(bucket(subject)).outputs("bucket")
    describe(credential(subject, s"$name-cloud-storage", Vector(held)))
  }
  private val unstoppable                 = "the real process cannot be stopped at a named step"
  private def stopAfter(call: Call): Unit =
    val offline = world.offline(unstoppable)
    offline.google.after = made => if made == call then throw ankka.gcp.fake.Stopped()
    fulfilUntilStopped()
  private def fulfilUntilStopped(): Unit =
    val offline = world.offline(unstoppable)
    offline.write(current.ref, current.spec)
    assert(!offline.running, "the provider did not stop")
    assert(!statusFulfilled, "the provider had already answered")
  private def statusFulfilled = world.request(current.ref).flatMap(_.status).exists(_.fulfilled)

  Given("the cloud provider stops after making the cloud identity") { () =>
    stopAfter(Call.CreateServiceAccount)
  }
  Given("the cloud provider stops after making the bucket")(() => stopAfter(Call.CreateBucket))
  Given("the cloud provider stops after making the bucket and before granting it") { () =>
    fulfilled(identity(current.subject))
    stopAfter(Call.CreateBucket)
  }
  Given("the cloud provider stops after writing the secret and before the fulfilment") { () =>
    world.offline(unstoppable).cluster.afterWrite = () => throw ankka.gcp.fake.Stopped()
    fulfilUntilStopped()
  }
  When("the cloud provider starts again")(() => world.offline(unstoppable).start())
  Then("the cloud account holds one cloud identity for {string}") { (name: String) =>
    val email = emailOf(service(name))
    eventually("the identity is there")(world.identityThere(email))
    eventually("the identity is bound")(
      world.actsAs(world.namespace(service(name)), service(name).service, email)
    )
  }
  Then("the cloud account holds one bucket for {string}") { (name: String) =>
    val offline = world.offline(unstoppable)
    assertEquals(offline.google.buckets.keySet.toSet, Set(bucketOf(current)))
    if world.identityThere(emailOf(service(name))) then
      reaches(Caller.Identity(emailOf(service(name))), bucketOf(current))
  }
  Then("the cloud account holds one working storage credential for {string}") { (name: String) =>
    assertEquals(world.storageKeys(emailOf(service(name))).count(_.active), 1)
    reaches(signer(current), current.spec.parameters("bucket"))
  }

  // ── identity.feature ──────────────────────────────────────────────────────

  Given(
    "an identity request for {string} in the project {string} naming the ServiceAccount {string}"
  ) { (name: String, project: String, _: String) =>
    describe(identity(service(name, project)))
  }
  Then("the fulfilment says {string} and names the cloud identity of {string}") {
    (says: String, name: String) =>
      assertEquals(status.phase, Some(phase(says)), s"$status")
      assertEquals(status.outputs("identity"), emailOf(service(name)))
      eventually("the identity is there")(world.identityThere(status.outputs("identity")))
  }
  Then(
    "the fulfilment gives the annotations that bind the ServiceAccount {string} to the cloud identity"
  ) { (_: String) =>
    assertEquals(
      status.outputs("serviceAccountAnnotations"),
      s"iam.gke.io/gcp-service-account=${status.outputs("identity")}"
    )
  }
  private def instance(serviceAccount: String, namespace: String): Boolean =
    world.actsAs(namespace, serviceAccount, status.outputs("identity"))
  Then(
    "an instance running as the ServiceAccount {string} in the namespace of {string} acts as the cloud identity"
  ) { (_: String, _: String) =>
    eventually("acts as its identity")(
      instance(current.subject.service, current.ref.namespace)
    )
  }
  Then("an instance running as any other ServiceAccount does not") { () =>
    assert(!instance("default", current.ref.namespace))
    assert(!instance(current.subject.service, "default"))
  }

  /** Made by a request that has since gone, as a service deleted and applied again has it. */
  private def leftBehind(request: Asked): Status =
    val status = fulfilled(request)
    world.delete(request.ref)
    status
  Given("the cloud account already holds the cloud identity of {string} in the project {string}") {
    (name: String, project: String) => first = Some(leftBehind(identity(service(name, project))))
  }
  Given("an identity request for {string} in the project {string} with no fulfilment") {
    (name: String, project: String) => describe(identity(service(name, project)))
  }
  Then("the fulfilment says {string} and names the same cloud identity") { (says: String) =>
    assertEquals(status.phase, Some(phase(says)), s"$status")
    assertEquals(status.recovered, says == "Recovered")
    assertEquals(status.outputs, first.get.outputs)
  }

  Given("an identity request for {string} in the project {string}") {
    (name: String, project: String) =>
      others = others :+ identity(world.subject(project, name))
  }
  When("the cloud provider fulfils both")(() => others.foreach(fulfilled))
  Then("the two fulfilments name different cloud identities") { () =>
    assertEquals(others.map(statusOf(_).outputs("identity")).distinct.size, 2)
  }
  Then("each cloud identity is the same when its cloud request is fulfilled again") { () =>
    for request <- others do
      val was = statusOf(request).outputs
      world.delete(request.ref)
      assertEquals(fulfilled(request).outputs, was)
  }

  // ── bucket.feature ────────────────────────────────────────────────────────

  Given("a bucket request for {string} in the project {string} with the name prefix {string}") {
    (name: String, project: String, prefix: String) =>
      describe(bucket(service(name, project), "namePrefix" -> prefix))
  }
  private def digest(parts: String*) = Digest.of(parts.mkString("."))
  Then("the bucket is named {string} and the digest of {string}") {
    (stem: String, digested: String) =>
      val subject = current.subject
      val bucket  = bucketOf(current)
      named(bucket)
      assertEquals(
        bucket,
        s"acme-${subject.project}-${subject.service}-${digest(subject.project, subject.service)}"
      )
      // Here, where nothing is renamed, the feature's own words are the name.
      if subject == Subject(digested.split('.')(0), digested.split('.')(1)) then
        assertEquals(bucket, s"$stem-${Digest.of(digested)}")
  }
  Then(
    "the bucket is named a name of {int} characters that ends with the digest, never shortened"
  ) { (length: Int) =>
    val bucket = bucketOf(current)
    named(bucket)
    assertEquals(bucket.length, length)
    assert(bucket.endsWith(s"-${digest(current.subject.project, current.subject.service)}"), bucket)
  }
  Then("the fulfilment gives the address and the region a service reaches the bucket with") { () =>
    assertEquals(status.outputs("endpoint"), "https://storage.googleapis.com")
    assertEquals(status.outputs("region"), "auto")
  }

  private def asking(expression: String)(changes: String => (String, String)): Unit =
    Given(s"a bucket request for {string} that asks for $expression") {
      (name: String, value: String) =>
        describe(bucket(service(name), changes(value)))
    }
  asking("the location {string}")("location" -> _)
  asking("a soft-delete window of {string} days")("softDeleteDays" -> _)
  asking("the origins {string}")("corsOrigins" -> _)
  asking("a noncurrent version age of {string} days")("noncurrentVersionDays" -> _)
  Given("a bucket request for {string} that asks for versioning") { (name: String) =>
    describe(bucket(service(name), "versioning" -> "true"))
  }
  Given("a bucket request for {string} that asks for no noncurrent version age") { (name: String) =>
    describe(bucket(service(name)))
  }

  private def has(expression: String)(check: BucketSettings => Boolean): Unit =
    Then(s"the bucket of {string} has $expression") { (_: String) =>
      val held = named(bucketOf(current))
      assert(check(held), s"$held")
    }
  has("every version of an object kept")(_.versioning)
  has("no soft-delete window")(_.softDeleteSeconds == 0)
  has("no rule that removes a version")(_.noncurrentVersionDays.isEmpty)
  Then("the bucket of {string} has the location {string}") { (_: String, location: String) =>
    assertEquals(named(bucketOf(current)).location, Locations.ofBucket(location))
  }
  Then("the bucket of {string} has a deleted object recoverable for {string} days") {
    (_: String, days: String) =>
      assertEquals(named(bucketOf(current)).softDeleteSeconds, days.toLong * 86400)
  }
  Then("the bucket of {string} has a browser at {string} admitted") { (_: String, origin: String) =>
    eventually(s"$origin is admitted")(world.admitsBrowser(bucketOf(current), origin))
    assert(!world.admitsBrowser(bucketOf(current), "https://elsewhere.example.test"))
  }
  Then("the bucket of {string} has a version no longer current removed after {string} days") {
    (_: String, days: String) =>
      assertEquals(named(bucketOf(current)).noncurrentVersionDays, Some(days.toInt))
  }

  Given("a bucket request for {string} that does not ask for a public bucket") { (name: String) =>
    describe(bucket(service(name)))
  }
  Then("a reader without a credential is refused by the bucket of {string}") { (_: String) =>
    refusedBy(Caller.Anyone, bucketOf(current))
  }
  Then("the bucket of {string} cannot be made public by a grant on one object") { (_: String) =>
    assert(!world.opensOneObject(bucketOf(current)))
  }

  Given("the cloud account already holds the bucket of {string}") { (name: String) =>
    val request = bucket(service(name))
    first = Some(leftBehind(request))
    world.putObject(first.get.outputs("bucket"), "kept-from-before")
  }
  Given("a bucket request for {string} with no fulfilment") { (name: String) =>
    describe(bucket(service(name)))
  }
  Then("the fulfilment says {string} and names the bucket {string} had") {
    (says: String, _: String) =>
      assertEquals(status.phase, Some(phase(says)), s"$status")
      assertEquals(status.recovered, true)
      assertEquals(status.outputs, first.get.outputs)
  }
  Then("every object in the bucket is still there") { () =>
    assert(world.objects(bucketOf(current)).contains("kept-from-before"))
  }

  Given("a bucket request for {string} whose bucket's name is held outside the cloud account") {
    (name: String) =>
      describe(bucket(service(name)))
      val google = world.offline("needs a second account").google
      val taken  = BucketNames.service(google.account, "shop", name)
      google.buckets(taken) = google.Bucket(
        google.number + 1,
        BucketSettings("EU", false, 0, Vector.empty, None, None, false, Map.empty)
      )
  }
  Then("the detail names the bucket") { () =>
    val subject = current.subject
    val name    = BucketNames.service(world.settings.account, subject.project, subject.service)
    assert(detail.contains(name), detail)
  }
  Then("the cloud provider grants nothing on that bucket") { () =>
    val google = world.offline("needs a second account").google
    assert(google.buckets.values.forall(_.policy.bindings.isEmpty))
  }

  Given("a bucket request for {string} fulfilled with a soft-delete window of {string} days") {
    (name: String, days: String) =>
      describe(bucket(service(name), "softDeleteDays" -> days))
      first = Some(fulfilled(current))
      world.putObject(bucketOf(current), "kept-from-before")
  }
  When("the cloud request is changed to ask for a soft-delete window of {string} days") {
    (days: String) => change(current.asking("softDeleteDays" -> days))
  }
  Then("the bucket is the one {string} had") { (_: String) =>
    assertEquals(status.outputs, first.get.outputs)
    assert(world.objects(bucketOf(current)).contains("kept-from-before"))
  }

  When("an instance of {string} acts as its cloud identity") { (name: String) =>
    signing = Some(Caller.Identity(emailOf(service(name))))
  }
  private def ofService(name: String): String = bucketOf(bucket(service(name)))
  Then("it reads and writes objects in the bucket of {string}") { (name: String) =>
    reaches(signing.get, ofService(name))
  }
  Then("it is refused by the bucket of {string}") { (name: String) =>
    refusedBy(signing.get, ofService(name))
  }
  Then("it can make no bucket and change no grant") { () =>
    signing match
      case Some(Caller.Identity(email)) =>
        assert(!world.makesBucket(email))
        assert(!world.changesGrant(email, ofService("reports")))
      case other => fail(s"acts as $other")
  }

  // ── bucket-credential.feature ─────────────────────────────────────────────

  Given("a bucket credential request for {string} naming the secret {string}") {
    (name: String, secret: String) =>
      describe(credential(service(name), secret, Vector(ofService(name))))
  }
  Given("no secret {string} exists") { (name: String) =>
    assertEquals(world.secret(current.ref.namespace, world.secretName(name)), None)
  }
  Then("the secret {string} holds a storage credential in the entries {string} and {string}") {
    (name: String, access: String, secretKey: String) =>
      val entries = world.secret(current.ref.namespace, world.secretName(name)).get
      assertEquals(entries.keySet, Set(access, secretKey))
      reaches(signer(current), current.spec.parameters("bucket"))
  }
  Then("the fulfilment says {string} and names the secret {string}") {
    (says: String, secret: String) =>
      assertEquals(status.phase, Some(phase(says)), s"$status")
      assertEquals(status.outputs("secretName"), world.secretName(secret))
  }
  Then("the fulfilment says that credential generation {string} is in place, and when") {
    (generation: String) =>
      assertEquals(status.credentialGeneration, Some(generation.toLong))
      val placed = world
        .storageKeys(emailOf(current.subject))
        .find(k =>
          signer(current) match
            case Caller.Signed(id, _) => k.id == id
            case _                    => false
        )
      assertEquals(status.credentialReportedAt, placed.map(_.madeAt))
  }

  private val elses =
    Map("ANKKA_S3_ACCESS_KEY" -> "written-by-another", "ANKKA_S3_SECRET_KEY" -> "and-kept")
  Given("the secret {string} already exists") { (name: String) =>
    world.putSecret(current.ref.namespace, world.secretName(name), elses)
  }
  Given(
    "the secret {string} is written by another while the cloud provider is making the storage credential"
  ) { (name: String) =>
    val offline = world.offline("a race cannot be made to order")
    offline.cluster.beforeCreate =
      () => offline.putSecret(current.ref.namespace, world.secretName(name), elses)
  }
  Then("no storage credential made for the cloud request is left working") { () =>
    assertEquals(world.storageKeys(emailOf(current.subject)).filter(_.active), Vector.empty)
  }
  Then("the cloud provider ends the storage credential it had just made") { () =>
    assertEquals(madeSince(emailOf(current.subject)).map(_.active), Vector(false))
  }
  Then("the storage credential in the secret is the one it held before") { () =>
    assertEquals(secretOf(current), Some(elses))
  }

  Given("the storage credential of {string}") { (name: String) =>
    val subject = service(name)
    describe(credential(subject, s"$name-cloud-storage", Vector(ofService(name))))
    fulfilled(current)
  }
  Given("the bucket of {string}")((name: String) => fulfilled(bucket(service(name))))
  When("a client signs with the storage credential of {string}") { (_: String) =>
    signing = Some(signer(current))
  }

  Given(
    "a bucket credential request for {string} naming a cloud identity that does not exist yet"
  ) { (name: String) =>
    val held = fulfilled(bucket(service(name))).outputs("bucket")
    describe(credential(service(name), s"$name-cloud-storage", Vector(held)))
  }
  Given("a bucket credential request for {string} naming a bucket that does not exist yet") {
    (name: String) =>
      val subject = service(name)
      fulfilled(identity(subject))
      val absent = BucketNames.service(world.settings.account, subject.project, subject.service)
      describe(credential(subject, s"$name-cloud-storage", Vector(absent)))
  }

  Given("a service {string} with a storage credential the cloud provider made") { (name: String) =>
    withCredential(service(name), s"$name-cloud-storage")
  }
  When("the cloud provider has fulfilled every cloud request of {string}")((_: String) => ())
  Then("the cloud provider made no call that reads or lists a secret") { () =>
    val verbs =
      world.offline("the call record is the stand-in's").cluster.secretCalls.map(_._1).toSet
    assertEquals(verbs, Set("create"))
  }

  // ── rotation.feature ──────────────────────────────────────────────────────

  Given("the rotation grace is {string}") { (_: String) =>
    assert(world.settings.rotationGrace.toSeconds > 0)
  }
  Given("a service {string} with a storage credential at credential generation {string}") {
    (name: String, _: String) =>
      val (_, _, signed) = withCredential(service(name), s"$name-cloud-storage")
      describe(signed)
      credentials = Map(1L -> signer(signed))
  }
  private def raise(to: Long): Unit =
    change(current.copy(spec = current.spec.copy(credentialGeneration = to)))
    if status.credentialGeneration.contains(to) then credentials += to -> signer(current)
  When(
    "the credential generation of the bucket credential request of {string} is raised to {string}"
  ) { (_: String, to: String) =>
    raise(to.toLong)
  }
  Given(
    "the credential generation of the bucket credential request of {string} was raised to {string}"
  ) { (_: String, to: String) =>
    raise(to.toLong)
  }
  When("the credential generation of the bucket credential request of {string} is raised") {
    (_: String) => raise(current.spec.credentialGeneration + 1)
  }
  Then("the secret {string} holds a new storage credential") { (_: String) =>
    val now = signer(current)
    assertNotEquals(now, credentials(1))
    reaches(now, current.spec.parameters("bucket"))
  }
  private def reads(generation: String): Unit =
    val bucket = current.spec.parameters("bucket")
    eventually(s"generation $generation reads")(
      world.objectAct(credentials(generation.toLong), ObjectAct.Read, bucket)
    )
  When("{string} have passed since the fulfilment said credential generation {string} is in place") {
    (_: String, _: String) => world.almostGrace(current.ref)
  }
  When("the rotation grace has passed since the fulfilment")(() => world.grace(current.ref))
  Then("the storage credential of credential generation {string} reads the bucket of {string}") {
    (generation: String, _: String) => reads(generation)
  }
  Then(
    "the storage credential of credential generation {string} is refused by the bucket of {string}"
  ) { (generation: String, _: String) =>
    refusedBy(credentials(generation.toLong), current.spec.parameters("bucket"))
  }
  Given("the cloud provider restarts before the rotation grace has passed")(() => world.restart())

  Given(
    "the cloud provider stopped after making a storage credential for credential generation {string} and before writing the secret"
  ) { (to: String) =>
    describe(current.copy(spec = current.spec.copy(credentialGeneration = to.toLong)))
    val google = world.offline(unstoppable).google
    google.after = made => if made == Call.CreateStorageKey then throw ankka.gcp.fake.Stopped()
    world.write(current.ref, current.spec)
    assert(!world.offline(unstoppable).running)
    assertEquals(google.keys.size, 2)
  }
  Then(
    "the storage credential that was never written is ended once the rotation grace has passed"
  ) { () =>
    val google = world.offline(unstoppable).google
    assertEquals(google.keys.map(_.active).toVector, Vector(true, true, true))
    world.grace(current.ref)
    assertEquals(google.keys.map(_.active).toVector, Vector(false, false, true))
  }
  Then("one storage credential of {string} works") { (_: String) =>
    assertEquals(world.storageKeys(emailOf(current.subject)).count(_.active), 1)
    reaches(signer(current), current.spec.parameters("bucket"))
  }

  Given("the storage credential of credential generation {string} has been ended") { (_: String) =>
    raise(2)
    world.grace(current.ref)
  }
  When("the cloud account is read")(() => ())
  Then(
    "the cloud account still holds the storage credential of credential generation {string}, ended"
  ) { (generation: String) =>
    credentials(generation.toLong) match
      case Caller.Signed(id, _) =>
        eventually("the first is ended")(
          world.storageKeys(emailOf(current.subject)).exists(k => k.id == id && !k.active)
        )
      case other => fail(s"$other")
  }

  Given("the cloud identity of {string} has ten storage credentials, ended ones counted") {
    (name: String) =>
      val email = emailOf(service(name))
      for _ <- world.storageKeys(email).size until 10 do world.spendStorageKey(email)
      assertEquals(world.storageKeys(email).size, 10)
  }
  Then("the detail names the limit of ten and the cloud identity of {string}") { (name: String) =>
    assert(detail.contains("ten storage credentials"), detail)
    assert(detail.contains(emailOf(service(name))), detail)
  }
  Then("the secret {string} is as it was")((_: String) => assertEquals(secretOf(current), kept))
  Then("the storage credential in place still works") { () =>
    assertEquals(status.credentialGeneration, Some(1L))
    reaches(signer(current), current.spec.parameters("bucket"))
  }

  Given(
    "a second bucket credential request that names the cloud identity of {string} and the secret {string}"
  ) { (name: String, secret: String) =>
    val holder = current
    val second = credential(service(name), secret, Vector(ofService(name)))
    others = Vector(holder)
    describe(second.copy(ref = second.ref.copy(name = s"${second.ref.name}-second")))
  }
  Then("the detail names the bucket credential request that already holds the cloud identity") { () =>
    assert(detail.contains(others.head.ref.toString), detail)
  }

  // ── named-buckets.feature ─────────────────────────────────────────────────

  Given("a bucket request for the named bucket {string} of {string} with the name prefix {string}") {
    (named: String, name: String, prefix: String) =>
      describe(bucket(service(name), "name" -> named, "public" -> "false", "namePrefix" -> prefix))
  }
  Then("the bucket is named {string}, the digest of {string} and {string}") {
    (_: String, _: String, name: String) =>
      val s = current.subject
      assertEquals(
        bucketOf(current),
        s"acme-${s.project}-${s.service}-${digest(s.project, s.service, name)}-$name"
      )
      named(bucketOf(current))
  }
  Then("it is not the bucket of {string}") { (name: String) =>
    assertNotEquals(
      bucketOf(current),
      fulfilled(bucket(service(name), "namePrefix" -> "acme")).outputs("bucket")
    )
  }
  private def named(name: String, of: String, public: Boolean): Asked =
    bucket(service(of), "name" -> name, "public" -> public.toString)
  Given("a bucket request for the named bucket {string} of {string} that asks for a public bucket") {
    (name: String, of: String) => describe(named(name, of, public = true))
  }
  Then("the fulfilment gives the public address of the bucket") { () =>
    assertEquals(
      status.outputs.get("publicUrl"),
      Some(s"https://storage.googleapis.com/${bucketOf(current)}")
    )
  }
  Then("a reader without a credential reads an object of the bucket at its public address") { () =>
    world.putObject(bucketOf(current), "seen-by-anyone")
    eventually("anyone reads")(
      world.readsPublicUrl(status.outputs("publicUrl"), bucketOf(current))
    )
  }
  Then("a reader without a credential cannot write to the bucket") { () =>
    assert(!world.objectAct(Caller.Anyone, ObjectAct.Write, bucketOf(current)))
  }
  Given("a public bucket {string} of {string}") { (name: String, of: String) =>
    describe(named(name, of, public = true))
    fulfilled(current)
  }
  When("the cloud request is changed to not ask for a public bucket") { () =>
    change(current.asking("public" -> "false"))
  }
  Then("a reader without a credential is refused by the bucket") { () =>
    refusedBy(Caller.Anyone, bucketOf(current))
  }
  Then("the fulfilment gives no public address") { () =>
    assertEquals(status.outputs.get("publicUrl"), None)
  }

  Given("the named buckets {string} and {string} of {string}") {
    (one: String, two: String, of: String) =>
      others = Vector(one, two).map(named(_, of, public = false))
      others.foreach(fulfilled)
  }
  Given("a bucket credential request for {string} naming both buckets and the secret {string}") {
    (of: String, secret: String) =>
      describe(credential(service(of), secret, others.map(bucketOf)))
  }
  Then("the secret {string} holds one storage credential") { (_: String) =>
    assertEquals(secretOf(current).get.size, 2)
    assertEquals(world.storageKeys(emailOf(current.subject)).count(_.active), 1)
  }
  private def reachesBoth(): Unit = others.map(bucketOf).foreach(reaches(signer(current), _))
  Then("a client that signs with it reads and writes objects in both buckets")(() => reachesBoth())
  Given(
    "a bucket credential request for {string} fulfilled for the named bucket {string} at credential generation {string}"
  ) { (of: String, name: String, _: String) =>
    others = Vector(named(name, of, public = false))
    val held = fulfilled(others.head).outputs("bucket")
    describe(credential(service(of), s"$of-cloud-storage", Vector(held)))
    fulfilled(current)
  }
  When("the cloud request is changed to name the named bucket {string} as well") { (name: String) =>
    others = others :+ named(name, others.head.subject.service, public = false).copy(
      ref = others.head.ref.copy(name = s"${others.head.ref.name}-and-$name"),
      spec = others.head.asking("name" -> name).spec
    )
    fulfilled(others.last)
    val both = credential(current.subject, "unused", others.map(bucketOf))
    change(
      current.copy(spec =
        current.spec.copy(parameters =
          both.spec.parameters + ("secretName" -> current.spec.parameters("secretName"))
        )
      )
    )
  }
  Then("the fulfilment says that credential generation {string} is in place") {
    (generation: String) =>
      assertEquals(status.credentialGeneration, Some(generation.toLong))
      assertEquals(status.observedGeneration, world.request(current.ref).map(_.generation))
  }
  Then("the cloud provider makes no storage credential and writes nothing into the secret") { () =>
    assertEquals(madeSince(emailOf(current.subject)), Vector.empty)
    assertEquals(secretOf(current), kept)
  }
  Then(
    "a client that signs with the storage credential of {string} reads and writes objects in both buckets"
  ) { (_: String) =>
    reachesBoth()
  }

  // ── secret-access.feature ─────────────────────────────────────────────────

  // A prefix carries the project and the service by name, so it is the subject's here as well.
  private def here(id: String, of: Subject): String =
    id.replace("_shop_payments", s"_${of.project}_${of.service}")
      .replaceAll("^(s|p)_shop_", s"$$1_${of.project}_")
  private def access(of: Subject, email: String, own: String, read: String): Asked =
    request(of, Kind.SecretAccess, "secret-access")(
      "identity" -> email,
      "own"      -> own,
      "read"     -> read
    )
  private def secretsOf(of: Subject)(id: String) = here(id, of)

  Given(
    "a secret access request for {string} to own the prefix {string} and read the prefix {string}"
  ) { (name: String, own: String, read: String) =>
    val subject = service(name)
    describe(access(subject, emailOf(subject), here(own, subject), here(read, subject)))
  }
  private def acts(name: String, act: SecretAct, id: String): Boolean =
    world.secretAct(emailOf(service(name)), act, secretsOf(service(name))(id))
  private def does(name: String, id: String)(wanted: SecretAct*): Unit =
    wanted.foreach(act => eventually(s"$act of $id")(acts(name, act, id)))
  private def isRefused(name: String, id: String)(unwanted: SecretAct*): Unit =
    unwanted.foreach(act => eventually(s"no $act of $id")(!acts(name, act, id)))

  Then(
    "{string}, acting as its cloud identity, makes the secret {string}, adds a value, reads it, lists its values, destroys one and deletes the secret"
  ) { (name: String, id: String) =>
    import SecretAct.*
    does(name, id)(Make, Add, Read, ListValues, Destroy, Delete)
  }
  Given("the cloud account holds the secret {string}") { (id: String) =>
    world.putSecretValue(secretsOf(current.subject)(id), "a-value")
  }
  Then("{string}, acting as its cloud identity, reads the secret {string}") {
    (name: String, id: String) =>
      does(name, id)(SecretAct.Read)
      signing = Some(Caller.Identity(id))
  }
  Then("{string} is refused when it adds a value to it, destroys one or deletes it") {
    (name: String) =>
      signing match
        case Some(Caller.Identity(id)) =>
          isRefused(name, id)(SecretAct.Add, SecretAct.Destroy, SecretAct.Delete)
        case other => fail(s"$other")
  }
  Then("{string}, acting as its cloud identity, is refused when it reads the secret {string}") {
    (name: String, id: String) => isRefused(name, id)(SecretAct.Read)
  }
  Then("{string} is refused when it lists the secrets of the cloud account") { (name: String) =>
    assert(!world.listsSecrets(emailOf(service(name))))
  }
  When("the cloud request is changed to read no prefix")(() => change(current.asking("read" -> "")))
  Then("{string} still owns the secrets under {string}") { (name: String, prefix: String) =>
    import SecretAct.*
    does(name, s"${prefix}again")(Make, Add, Read, Delete)
  }
  Given(
    "a secret access request for {string} that names the cloud identity of the service {string} of {string}"
  ) { (name: String, other: String, project: String) =>
    val identityOfOther = fulfilled(identity(service(other, project))).outputs("identity")
    describe(access(service(name), identityOfOther, "", "p_shop_"))
  }
  Given("a secret access request for {string} whose cloud identity does not exist yet") {
    (name: String) => describe(access(service(name), emailOf(service(name)), "", "p_shop_"))
  }

  // ── secret-sync.feature ───────────────────────────────────────────────────

  private val values                         = mutable.Map.empty[String, String]
  private def entryId(entry: String): String =
    s"p_${projectOf("shop").project}_checkout__$entry"
  private def setValue(entry: String, value: String): Unit =
    values(entry) = value
    world.putSecretValue(entryId(entry), value)

  Given(
    "the cloud account holds a value for the entries {string} and {string} of the project secret {string} of {string}"
  ) { (one: String, two: String, _: String, _: String) =>
    values.clear()
    setValue(one, "first-value-of-one")
    setValue(two, "first-value-of-two")
  }
  Given(
    "a secret sync request for {string} naming the secret {string}, those entries and the entry generation {string}"
  ) { (project: String, secret: String, generation: String) =>
    describe(
      request(projectOf(project), Kind.SecretSync, s"secret-sync.$secret")(
        "secretName" -> world.secretName(secret),
        "entries"    -> values.keys.toVector.sorted.map(e => s"$e=${entryId(e)}").mkString(","),
        "entryGeneration" -> generation
      )
    )
  }
  private def holdsValues(entries: String*): Unit =
    val held = secretOf(current).getOrElse(fail("no secret"))
    for entry <- entries do assertEquals(held.get(entry), Some(values(entry)))
  Then("the secret {string} holds the value of {string} and the value of {string}") {
    (_: String, one: String, two: String) =>
      holdsValues(one, two)
      assertEquals(secretOf(current).get.keySet, Set(one, two))
  }
  private def inStep(generation: String): Unit =
    assertEquals(status.outputs, Map("entryGeneration" -> generation))
    assertEquals(status.observedGeneration, world.request(current.ref).map(_.generation))
  Then("the fulfilment says {string} and that the entry generation {string} is kept in step") {
    (says: String, generation: String) =>
      assertEquals(status.phase, Some(phase(says)), s"$status")
      inStep(generation)
  }
  Then("the fulfilment says that the entry generation {string} is kept in step")(inStep(_: String))
  Given("the secret {string} already exists with the entries {string} and {string}") {
    (secret: String, one: String, two: String) =>
      world.putSecret(
        current.ref.namespace,
        world.secretName(secret),
        Map(one -> "an-old-value", two -> "another's")
      )
  }
  Then(
    "the secret {string} holds the value of {string} and the value of {string} as the cloud account holds them"
  ) { (_: String, one: String, two: String) =>
    holdsValues(one, two)
    assertEquals(secretOf(current).get("OTHER"), "another's")
  }
  Given("the value of {string} is set again in the cloud account") { (entry: String) =>
    setValue(entry, "second-value")
  }
  When("the entry generation of the cloud request is raised to {string}") { (generation: String) =>
    change(current.asking("entryGeneration" -> generation))
  }
  Then("within one minute the secret {string} holds the new value of {string}") {
    (_: String, entry: String) => holdsValues(entry)
  }
  Given("the value of {string} is removed in the cloud account") { (entry: String) =>
    world.dropSecretValue(entryId(entry))
  }
  Then("the secret {string} holds the value of {string} and no entry {string}") {
    (_: String, entry: String, gone: String) =>
      holdsValues(entry)
      assert(!secretOf(current).get.contains(gone))
  }
  Then("the fulfilment holds no value of an entry") { () =>
    for value <- values.values do assert(!status.toString.contains(value), s"$status")
  }
  Then("nothing the cloud provider logged holds a value of an entry") { () =>
    val logged = world.logged
    assert(logged.contains(current.ref.toString), "nothing was logged of the cloud request")
    for value <- values.values do assert(!logged.contains(value))
  }

  // ── backup.feature ────────────────────────────────────────────────────────

  private def backup(project: String, changes: (String, String)*): Asked =
    bucket(projectOf(project), (("purpose" -> "backup") +: changes)*)
  Given(
    "a bucket request for the project {string} with the purpose {string} and the name prefix {string}"
  ) { (project: String, _: String, prefix: String) =>
    describe(backup(project, "namePrefix" -> prefix))
  }
  Then("the fulfilment says {string} and names the backup bucket of {string}") {
    (says: String, project: String) =>
      assertEquals(status.phase, Some(phase(says)), s"$status")
      assertEquals(bucketOf(current), BucketNames.backup("acme", projectOf(project).project))
      named(bucketOf(current))
  }
  Then(
    "no bucket request with the purpose {string}, for any service of any project, could be given that name"
  ) { (_: String) =>
    // What stands before the digest ends in `--backup`: a service's would have to start with a hyphen.
    val stem    = bucketOf(current).dropRight(9)
    val project = current.subject.project
    assert(stem.endsWith("--backup"), stem)
    for service <- Vector("backup", "b-backup", "x--backup") do
      assertNotEquals(BucketNames.service("acme", project, service), bucketOf(current))
  }
  Given("the backup bucket of {string}") { (project: String) =>
    others = Vector(backup(project))
    fulfilled(others.head)
  }
  Given("the cloud identity of the database of {string}") { (project: String) =>
    fulfilled(identity(projectOf(project)))
  }
  private def backupCredential(project: String, secret: String, email: String): Asked =
    val request = credential(projectOf(project), secret, Vector(bucketOf(others.head)))
    request.asking("identity" -> email)
  Given(
    "a bucket credential request for the backup bucket of {string} naming that cloud identity and the secret {string}"
  ) { (project: String, secret: String) =>
    describe(backupCredential(project, secret, emailOf(projectOf(project))))
  }
  Then("the secret {string} holds a storage credential") { (_: String) =>
    assertEquals(secretOf(current).get.keySet, Set("ANKKA_S3_ACCESS_KEY", "ANKKA_S3_SECRET_KEY"))
  }
  Then("a client that signs with it reads and writes objects in the backup bucket of {string}") {
    (_: String) => reaches(signer(current), bucketOf(others.head))
  }
  private def refusedBackup(project: String, whose: Subject): Unit =
    val email = fulfilled(identity(whose)).outputs("identity")
    describe(backupCredential(project, s"$project-backup", email))
    others = others :+ identity(whose)
  Given(
    "a bucket credential request for the backup bucket of {string} naming the cloud identity of the service {string} of {string}"
  ) { (project: String, name: String, of: String) =>
    refusedBackup(project, service(name, of))
  }
  Given(
    "a bucket credential request for the backup bucket of {string} naming the cloud identity of the database of the project {string}"
  ) { (project: String, of: String) =>
    refusedBackup(project, projectOf(of))
  }
  Then("the cloud provider makes no storage credential and grants nothing on the backup bucket") {
    () =>
      val email = statusOf(others.last).outputs("identity")
      assertEquals(world.storageKeys(email), Vector.empty)
      assert(!world.objectAct(Caller.Identity(email), ObjectAct.Read, bucketOf(others.head)))
  }

  // ── wrapping-key.feature ──────────────────────────────────────────────────

  private lazy val keyring: Subject          = world.subject("platform", "keyring")
  private def wrapping(email: String): Asked =
    request(keyring, Kind.WrappingKey, "wrapping-key")(
      "identity" -> email,
      "key"      -> world.wrappingKey
    )
  Given("the installation names a wrapping key")(() => assert(world.wrappingKey.nonEmpty))
  Given("the cloud identity the cloud provider made for the keyring") { () =>
    fulfilled(identity(keyring, "ankka-keyring"))
  }
  Given("a wrapping key request of the keyring naming that cloud identity and the wrapping key") {
    () =>
      describe(wrapping(emailOf(keyring)))
  }
  Then("the fulfilment says {string} and names the wrapping key") { (says: String) =>
    assertEquals(status.phase, Some(phase(says)), s"$status")
    assertEquals(status.outputs, Map("key" -> world.wrappingKey))
  }
  Then("the keyring, acting as its cloud identity, wraps and unwraps with the wrapping key") { () =>
    eventually("the keyring wraps")(world.wraps(emailOf(keyring)))
  }
  Then("the keyring can neither change the wrapping key nor read who else may use it") { () =>
    assert(!world.changesKey(emailOf(keyring)))
  }
  Given(
    "a wrapping key request of the keyring naming the cloud identity of the service {string} of {string}"
  ) { (name: String, project: String) =>
    describe(wrapping(fulfilled(identity(service(name, project))).outputs("identity")))
  }
  Given(
    "a wrapping key request of the keyring naming a cloud identity the cloud provider did not make"
  ) { () =>
    describe(wrapping(IdentityNames.email("somebody-elses", world.settings.account)))
  }
  Then("nothing is granted on the wrapping key") { () =>
    val member = IdentityNames.member(current.spec.parameters("identity"))
    assert(!world.grantedOnKey.contains(member))
  }
  Given("a bucket request for {string} that names the wrapping key") { (name: String) =>
    describe(bucket(service(name), "kmsKey" -> world.wrappingKey))
  }
  Then("every object kept in the bucket of {string} is encrypted with the wrapping key") {
    (_: String) =>
      assertEquals(world.encryptedWith(bucketOf(current)), Some(world.wrappingKey))
  }
