package ankka.gcp.fake

import java.time.{Duration, Instant}

/** A clock a suite moves. */
final class Clock(start: Instant = Instant.parse("2026-12-19T10:00:00Z")):
  private var moment           = start
  def now(): Instant           = synchronized(moment)
  def pass(by: Duration): Unit = synchronized { moment = moment.plus(by) }

/** The process stopping where it is: nothing in the provider may catch it and go on. */
final class Stopped extends scala.util.control.ControlThrowable
