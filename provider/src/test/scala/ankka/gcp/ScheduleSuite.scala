package ankka.gcp

import ankka.gcp.contract.Ref
import ankka.gcp.exec.Executor.Next

import java.time.Instant

class ScheduleSuite extends munit.FunSuite:

  private val now = Instant.parse("2026-12-19T10:00:00Z")
  private val a   = Ref("n", "a")
  private val b   = Ref("n", "b")
  private val c   = Ref("elsewhere", "c")

  test("what waits is looked at after 2, 4 and 8 seconds, then 5 doubling to 120") {
    assertEquals(
      (0 to 9).map(Schedule.backoff(_).toSeconds).toVector,
      Vector(2L, 4L, 8L, 5L, 10L, 20L, 40L, 80L, 120L, 120L)
    )
  }

  test("a request is due once, at the soonest of what was asked") {
    val schedule = Schedule()
    schedule.at(a, now.plusSeconds(60))
    schedule.at(a, now)
    schedule.at(a, now.plusSeconds(30))
    assertEquals(schedule.take(now), Some(a))
    assertEquals(schedule.take(now.plusSeconds(90)), None)
  }

  test("a request told of while it was looked at is looked at again") {
    val schedule = Schedule()
    schedule.at(a, now)
    schedule.take(now)
    schedule.at(a, now)
    schedule.after(a, Next.Rest, now)
    assertEquals(schedule.take(now), Some(a))
  }

  test("an answer wakes what waits in its namespace, and nothing elsewhere") {
    val schedule = Schedule()
    schedule.after(b, Next.Soon, now)
    schedule.after(c, Next.Soon, now)
    assertEquals(schedule.take(now), None)
    schedule.after(a, Next.Answered(Next.Rest), now)
    assertEquals(schedule.take(now), Some(b))
    assertEquals(schedule.take(now), None)
  }

  test("waiting begins again from the start once something else was said") {
    val schedule = Schedule()
    for _ <- 1 to 5 do
      schedule.after(a, Next.Soon, now)
      schedule.take(now.plusSeconds(600))
    schedule.after(a, Next.Rest, now)
    schedule.after(a, Next.Soon, now)
    assertEquals(schedule.next, Some(now.plusSeconds(2)))
  }
