package ankka.gcp

import ankka.gcp.contract.Ref
import ankka.gcp.exec.Executor.Next

import java.time.{Duration, Instant}
import scala.collection.mutable

/**
 * Which request is looked at when. In memory only: a provider that starts is told of every request
 * there is, and each says in its own status what is still owed.
 */
final class Schedule:

  private val due      = mutable.Map.empty[Ref, Instant]
  private val attempts = mutable.Map.empty[Ref, Int]

  def at(ref: Ref, moment: Instant): Unit = synchronized {
    due.updateWith(ref) {
      case Some(sooner) if !sooner.isAfter(moment) => Some(sooner)
      case _                                       => Some(moment)
    }: Unit
  }

  def next: Option[Instant] = synchronized(due.values.minOption)

  /** The request due longest, taken off: what is asked of it from here on is another look. */
  def take(now: Instant): Option[Ref] = synchronized {
    val ready =
      due.filter((_, moment) => !moment.isAfter(now)).minByOption((ref, m) => (m, ref.toString))
    ready.foreach((ref, _) => due.remove(ref))
    ready.map(_._1)
  }

  def after(ref: Ref, next: Next, now: Instant): Unit = synchronized {
    next match
      case Next.Rest       => attempts.remove(ref): Unit
      case Next.At(moment) =>
        attempts.remove(ref): Unit
        at(ref, moment)
      case Next.Soon =>
        val tried = attempts.getOrElse(ref, 0)
        attempts(ref) = tried + 1
        at(ref, now.plus(Schedule.backoff(tried)))
      case Next.Answered(rest) =>
        after(ref, rest, now)
        // What one request makes, another of its namespace may be waiting on.
        attempts.keys.filter(_.namespace == ref.namespace).foreach(at(_, now))
  }

object Schedule:

  /**
   * How long to wait after the `tried`th answer that something is not there yet: 2, 4 and 8
   * seconds, for what Google Cloud shows a moment late, then 5 seconds doubling to 2 minutes.
   */
  def backoff(tried: Int): Duration =
    if tried < 3 then Duration.ofSeconds(2L << tried)
    else Duration.ofSeconds((5L << (tried - 3).min(5)).min(120L))
