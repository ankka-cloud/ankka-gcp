package ankka.gcp

import ankka.gcp.cluster.Cluster
import ankka.gcp.contract.Ref
import ankka.gcp.exec.Executor
import ankka.gcp.exec.Executor.Next
import org.slf4j.LoggerFactory

import java.time.{Duration, Instant}
import scala.util.control.NonFatal

/**
 * The watch on every request and the one worker that answers them, one at a time. Two answering at
 * once could each make a credential for the same request.
 */
final class Provider(cluster: Cluster, executor: Executor, clock: () => Instant):

  private val log      = LoggerFactory.getLogger(classOf[Provider])
  private val schedule = Schedule()

  @volatile private var watching = false
  @volatile private var stopping = false

  @volatile private var watch: Option[Cluster.Watch] = None
  private var worker: Option[Thread]                 = None

  /**
   * Whether the worker runs and the watch still tells it of requests, or both are to be started.
   */
  def alive: Boolean = stopping || (worker.forall(_.isAlive) && watch.forall(_.running))

  /** Told of every request there is, and watching. */
  def ready: Boolean = watching

  /**
   * Watch, and answer nothing until `runDue` is called: what a suite with a clock of its own does.
   */
  def observe(): Unit =
    watch = Some(cluster.watch(enqueue))
    watching = true

  def start(): Unit =
    observe()
    val thread = Thread(() => work(), "ankka-gcp")
    worker = Some(thread)
    thread.start()

  def stop(): Unit =
    stopping = true
    watching = false
    watch.foreach(_.close())
    schedule.synchronized(schedule.notifyAll())
    // A pass under way is let finish: stopping it would only leave its steps to be found again.
    worker.foreach(_.join(20000))

  def enqueue(ref: Ref): Unit = schedule.synchronized {
    schedule.at(ref, clock())
    schedule.notifyAll()
  }

  /** Look at every request now due, and at what that makes due, until none is. */
  def runDue(): Unit =
    var next = schedule.take(clock())
    while next.isDefined do
      next.foreach(look)
      next = schedule.take(clock())

  def nextDue: Option[Instant] = schedule.next

  private def look(ref: Ref): Unit =
    val next =
      try executor.pass(ref)
      catch
        case NonFatal(e) =>
          log.warn("{} will be looked at again: {}", ref, e.getMessage)
          Next.Soon
    schedule.after(ref, next, clock())

  private def work(): Unit =
    while !stopping do
      schedule.take(clock()) match
        case Some(ref) => look(ref)
        case None      =>
          schedule.synchronized {
            val wait = schedule.next.fold(60000L)(d => Duration.between(clock(), d).toMillis)
            if !stopping && wait > 0 then schedule.wait(wait.min(60000L))
          }
