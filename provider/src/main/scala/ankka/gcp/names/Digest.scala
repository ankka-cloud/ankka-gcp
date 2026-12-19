package ankka.gcp.names

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/** The first eight lowercase hex characters of a text's SHA-256: the contract's digest. */
object Digest:
  def of(text: String): String =
    MessageDigest
      .getInstance("SHA-256")
      .digest(text.getBytes(StandardCharsets.UTF_8))
      .take(4)
      .map(b => f"${b & 0xff}%02x")
      .mkString

/** Shortening the parts of a name from the right, in order, each keeping at least one character. */
private[names] object Fit:
  /**
   * `parts` shortened until `length` of them fits `max`, the first given up first. What a part ends
   * with after being shortened is the caller's to mend.
   */
  def apply(parts: Vector[String], fixed: Int, max: Int): Vector[String] =
    parts.indices.foldLeft(parts) { (now, i) =>
      val over = fixed + now.map(_.length).sum - max
      if over <= 0 then now
      else now.updated(i, now(i).take((now(i).length - over).max(1)))
    }
