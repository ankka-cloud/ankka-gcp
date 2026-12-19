package ankka.gcp.features

import ankka.gcp.google.Call

/**
 * Every scenario of `features/fulfilment/`, against the stand-ins. None is left to another suite.
 */
class FulfilmentFeatures extends FulfilmentSteps(FulfilmentFeatures.world):

  protected def noDeletes(): Unit =
    val calls = FulfilmentFeatures.world.google.calls.map(_._1).distinct
    assert(calls.contains(Call.CreateBucket))
    assertEquals(calls.filter(_.method == "DELETE").toVector, Vector.empty)
    assertEquals(
      FulfilmentFeatures.world.cluster.secretCalls.map(_._1).toSet -- Set("create", "patch"),
      Set.empty[String]
    )

object FulfilmentFeatures:
  private val world = OfflineWorld()
