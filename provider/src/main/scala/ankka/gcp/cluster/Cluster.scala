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
   * Tell `changed` of every request there is and of each that is written or asks something else
   * from then on. Returns once those there are have been told of.
   */
  def watch(changed: Ref => Unit): AutoCloseable

object Cluster:
  enum Created:
    case Created, Exists

  enum Patched:
    case Patched, Absent

  /** What a Secret this provider makes is labelled with. */
  val ManagedBy: (String, String) = "app.kubernetes.io/managed-by" -> "ankka-gcp"

/**
 * The API server did not do what was asked. Says what was asked and the code, never what was sent.
 */
final class ClusterError(what: String, code: Int)
    extends RuntimeException(s"$what: the API server answered $code")
