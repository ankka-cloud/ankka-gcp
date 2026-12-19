package ankka.gcp.features

import scala.concurrent.duration.*

/**
 * The scenarios of `features/fulfilment/` against a cluster that runs the provider and the Google
 * Cloud project it answers for: `-Dankka.gcp.external=<kubeconfig>`, as `docs/nightly.md` says.
 */
class FulfilmentCloudFeatures extends FulfilmentSteps(FulfilmentCloudFeatures.world):

  override def munitIgnore: Boolean         = CloudWorld.external.isEmpty
  override val munitTimeout: FiniteDuration = 30.minutes

  override protected def ranElsewhere: Map[String, String] =
    FulfilmentCloudFeatures.leftOut.map((title, why) =>
      title -> s"FulfilmentFeatures (offline): $why"
    )

  override def beforeAll(): Unit =
    if !munitIgnore then
      println("Not run here, and why:")
      FulfilmentCloudFeatures.leftOut.foreach((title, why) => println(s"- $title: $why"))
      FulfilmentCloudFeatures.rowsLeftOut.foreach((title, why) => println(s"- $title: $why"))
  override def afterAll(): Unit = if !munitIgnore then FulfilmentCloudFeatures.world.close()

  protected def noDeletes(): Unit =
    val world = FulfilmentCloudFeatures.world
    // The log of calls is written a little after them: the provider's are there, or it proves nothing.
    world.eventually("the provider's calls are logged", World.ChangedPolicy)(
      world.providerCalls().nonEmpty
    )
    assertEquals(world.providerCalls().filter(_.toLowerCase.contains("delete")), Vector.empty)

object FulfilmentCloudFeatures:

  private lazy val world = CloudWorld(CloudWorld.external.get)

  /** The scenarios that cannot be posed to a real cluster and account, and why. */
  val leftOut: Map[String, String] = Map(
    "a fulfilment is acknowledged before it says anything else" ->
      "an ordering inside one pass, not visible from outside",
    "a cloud request is judged as the cluster holds it now, not as it was when it was seen" ->
      "the informer cannot be made to deliver a stale copy",
    "a cloud request of a kind the cloud provider does not know says \"Failed\" and names the kind" ->
      "the CRD's enum refuses the request at the API server",
    "a cloud request that Google Cloud cannot answer for now says \"Waiting\" and is tried again" ->
      "real trouble cannot be made to order",
    "a cloud request that said \"Failed\" is tried again, and is fulfilled once its cause is mended" ->
      "a refusal made and mended to order",
    "the cloud provider that stops between two steps ends in the same place when it starts again" ->
      "the real process cannot be stopped at a named step",
    "a storage credential made and never written is ended at the next pass" ->
      "a stop at a named step",
    "a bucket whose name another customer of Google Cloud holds is refused, never adopted" ->
      "needs a second account",
    "the cloud provider never reads a secret" ->
      "proved by the call record, and under k3s by the grant",
    "a secret written while the storage credential is being made is left alone" ->
      "a race that cannot be made to order"
  )

  /** Rows of outlines whose other rows are posed, left out by the step that would pose them. */
  val rowsLeftOut: Map[String, String] = Map(
    "a cloud request whose cloud account or location is no longer where its thing was made says \"Failed\"" ->
      "needs the provider restarted under settings naming a second account",
    "a cloud request that Google Cloud refuses says \"Failed\" with Google Cloud's reason and nothing secret" ->
      "taking a role from the provider's identity would fail every scenario beside it"
  )
