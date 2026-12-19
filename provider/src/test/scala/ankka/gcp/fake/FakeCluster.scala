package ankka.gcp.fake

import ankka.gcp.cluster.{Cluster, ClusterError}
import ankka.gcp.contract.{CloudRequest, Ref, Spec, Status}
import ankka.gcp.google.SecretBytes

import java.nio.charset.StandardCharsets.UTF_8
import scala.collection.mutable

/**
 * A cluster's requests and Secrets in memory. A request's generation rises when what it asks
 * changes and never on a status, as the API server's does. The Secrets are the suite's to read, and
 * through the port nobody's.
 */
final class FakeCluster(clock: Clock) extends Cluster:
  import Cluster.*

  private val held                         = mutable.LinkedHashMap.empty[Ref, CloudRequest]
  private var version                      = 0
  private var watcher: Option[Ref => Unit] = None

  val secrets: mutable.Map[(String, String), Map[String, String]] = mutable.Map.empty

  /** Every call of the port that could touch a Secret, by its verb. */
  val secretCalls: mutable.ArrayBuffer[(String, String)] = mutable.ArrayBuffer.empty

  /** Every status written, in order. */
  val statuses: mutable.ArrayBuffer[(Ref, Status)] = mutable.ArrayBuffer.empty

  /** Run between the provider learning that a Secret is not there and its offering one. */
  var beforeCreate: () => Unit = () => ()

  /** What an offer is answered by an API server that will not have it, tried or meant. */
  var refusingCreate: Option[Int] = None
  private def admit(): Unit       =
    refusingCreate.foreach(code => throw ClusterError("offering the Secret", code))

  /** After a Secret is written, before the provider knows: where it may stop. */
  var afterWrite: () => Unit = () => ()

  // ── the operator's side ───────────────────────────────────────────────────

  /** Write a request, or change what it asks. */
  def write(ref: Ref, spec: Spec): CloudRequest =
    version += 1
    val written = held.get(ref) match
      case Some(now) if now.spec == spec => now
      case Some(now)                     =>
        now.copy(spec = spec, generation = now.generation + 1, resourceVersion = version.toString)
      case None =>
        CloudRequest(ref.namespace, ref.name, 1, version.toString, clock.now(), spec, None)
    held(ref) = written
    watcher.foreach(_(ref))
    written

  def delete(ref: Ref): Unit = held.remove(ref): Unit

  /** The watch ends, as an informer does on an error it will not go on from. */
  def endWatch(): Unit = watcher = None

  def tellAgain(ref: Ref): Unit = watcher.foreach(_(ref))

  // ── the port ──────────────────────────────────────────────────────────────

  def request(ref: Ref): Option[CloudRequest] = held.get(ref)
  def requests(): Vector[CloudRequest]        = held.values.toVector

  def writeStatus(ref: Ref, status: Status): Unit =
    held.get(ref).foreach { now =>
      statuses += ref -> status
      version += 1
      held(ref) = now.copy(status = Some(status), resourceVersion = version.toString)
    }

  def secretThere(namespace: String, name: String): Boolean =
    secretCalls += "create" -> name
    admit()
    secrets.contains(namespace -> name)

  def createSecret(namespace: String, name: String, entries: Map[String, SecretBytes]): Created =
    beforeCreate()
    secretCalls += "create" -> name
    admit()
    if secrets.contains(namespace -> name) then Created.Exists
    else
      secrets(namespace -> name) = entries.view.mapValues(text).toMap
      afterWrite()
      Created.Created

  def patchSecret(
      namespace: String,
      name: String,
      entries: Map[String, Option[SecretBytes]]
  ): Patched =
    secretCalls += "patch" -> name
    secrets.get(namespace -> name) match
      case None      => Patched.Absent
      case Some(now) =>
        secrets(namespace -> name) = entries.foldLeft(now) {
          case (all, (entry, Some(value))) => all + (entry -> text(value))
          case (all, (entry, None))        => all - entry
        }
        afterWrite()
        Patched.Patched

  def tryPatch(namespace: String, name: String, entries: Set[String]): Patched =
    secretCalls += "patch" -> name
    if secrets.contains(namespace -> name) then Patched.Patched else Patched.Absent

  def watch(changed: Ref => Unit): Watch =
    watcher = Some(changed)
    held.keys.toVector.foreach(changed)
    new Watch:
      def running: Boolean = watcher.isDefined
      def close(): Unit    = watcher = None

  private def text(value: SecretBytes): String = String(value.bytes, UTF_8)
