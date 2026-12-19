package ankka.gcp.cluster

import ankka.gcp.contract.{CloudRequest, Ref, Status}
import ankka.gcp.google.SecretBytes

/**
 * Everything the provider can ask of the cluster: ankka's grant, as methods. Nothing here reads or
 * lists a Secret, and nothing deletes.
 */
trait Cluster:

  /** The request as the API server holds it at this moment, if it still does. */
  def request(ref: Ref): Option[CloudRequest]
  def requests(): Vector[CloudRequest]

  /** The whole status, through the subresource. A request that has gone is nothing to write to. */
  def writeStatus(ref: Ref, status: Status): Unit

  /** Whether a Secret is there, learnt as the contract has it: from what a `create` would meet. */
  def secretThere(namespace: String, name: String): Boolean
  def createSecret(
      namespace: String,
      name: String,
      entries: Map[String, SecretBytes]
  ): Cluster.Created

  /** Write entries over a Secret's, and take out those given none. */
  def patchSecret(
      namespace: String,
      name: String,
      entries: Map[String, Option[SecretBytes]]
  ): Cluster.Patched

  /**
   * Meet what a patch of these entries would meet, and write nothing: a `ClusterError` when the API
   * server would refuse it.
   */
  def tryPatch(namespace: String, name: String, entries: Set[String]): Cluster.Patched

  /**
   * Tell `changed` of every request there is and of each that is written or asks something else
   * from then on. Returns once those there are have been told of.
   */
  def watch(changed: Ref => Unit): Cluster.Watch

object Cluster:
  enum Created:
    case Created, Exists

  enum Patched:
    case Patched, Absent

  trait Watch extends AutoCloseable:
    /** Whether it still tells of anything: a watch that ended for good tells of nothing. */
    def running: Boolean

  /** What a Secret this provider makes is labelled with. */
  val ManagedBy: (String, String) = "app.kubernetes.io/managed-by" -> "ankka-gcp"

/**
 * The API server did not do what was asked. Says what was asked and the code, never what was sent.
 */
final class ClusterError(what: String, val code: Int)
    extends RuntimeException(s"$what: the API server answered $code"):
  /**
   * It will not, and has not: a refusal that lasts until somebody changes something. A token that
   * ran out, a conflict, and anything that does not say what became of the write are none.
   */
  def refused: Boolean = code / 100 == 4 && !Set(401, 408, 409, 429)(code)
