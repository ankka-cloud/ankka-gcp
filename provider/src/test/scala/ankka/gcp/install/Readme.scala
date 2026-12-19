package ankka.gcp.install

import ankka.gcp.Sources

import java.nio.file.Files

/** The README's roles, and what Google's reference says each holds. */
object Readme:

  val text: String = Files.readString(Sources.root.resolve("README.md"))

  /** The roles of its table, as an administrator reads them. */
  val roles: Vector[String] =
    """(?m)^\| `(roles/[\w.]+)` \|""".r.findAllMatchIn(text).map(_.group(1)).toVector

  val contents: Map[String, Set[String]] =
    Files
      .readString(Sources.root.resolve("provider/src/test/resources/roles/permissions.tsv"))
      .linesIterator
      .filterNot(l => l.startsWith("#") || l.isBlank)
      .map(_.split("\t"))
      .collect { case Array(role, permission) => role -> permission }
      .toVector
      .groupMap(_._1)(_._2)
      .view
      .mapValues(_.toSet)
      .toMap

  /**
   * Everything an identity with the README's roles, and no other, may do of what the provider does.
   */
  val granted: Set[String] = roles.flatMap(contents.getOrElse(_, Set.empty)).toSet
