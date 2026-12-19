package ankka.gcp

import java.nio.file.{Files, Path, Paths}
import scala.jdk.CollectionConverters.*

/** The repository's own files, for the suites that read them. A test runs in `provider/`. */
object Sources:
  val root: Path = Paths.get("..").toAbsolutePath.normalize

  def under(directory: String, ending: String = ".scala"): Vector[(String, String)] =
    val start = root.resolve(directory)
    val walk  = Files.walk(start)
    try
      walk.iterator.asScala
        .filter(_.toString.endsWith(ending))
        .map(p => root.relativize(p).toString -> Files.readString(p))
        .toVector
    finally walk.close()

  val main: String = "provider/src/main/scala/ankka/gcp"

  /** A source without its comments, which may name what the code must not. */
  def code(source: String): String =
    source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\n]*", "")
