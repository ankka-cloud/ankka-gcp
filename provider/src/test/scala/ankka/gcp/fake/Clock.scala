package ankka.gcp.fake

import java.time.{Duration, Instant}

/** A clock a suite moves. */
class Clock(start: Instant = Instant.parse("2026-12-19T10:00:00Z")):
  private var moment           = start
  def now(): Instant           = synchronized(moment)
  def pass(by: Duration): Unit = synchronized { moment = moment.plus(by) }

/** The process stopping where it is: nothing in the provider may catch it and go on. */
final class Stopped extends scala.util.control.ControlThrowable

/** The time it is. */
object RealClock extends Clock():
  override def now(): Instant           = Instant.now()
  override def pass(by: Duration): Unit = Thread.sleep(by.toMillis)
