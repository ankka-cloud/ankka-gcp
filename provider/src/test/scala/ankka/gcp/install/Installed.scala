package ankka.gcp.install

import ankka.gcp.Sources
import com.fasterxml.jackson.databind.{JsonNode, ObjectMapper}
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory

import java.nio.file.Files
import scala.jdk.CollectionConverters.*
import scala.sys.process.*

/** What an administrator applies, as kustomize renders it. */
object Installed:

  private val yaml = ObjectMapper(YAMLFactory())

  def available: Boolean = Seq("kubectl", "version", "--client").!(ProcessLogger(_ => ())) == 0

  def documents(text: String): Vector[JsonNode] =
    yaml
      .readerFor(classOf[JsonNode])
      .readValues[JsonNode](text)
      .asScala
      .filter(n => n != null && n.isObject)
      .toVector

  private def run(command: String*): String = Process(command, Sources.root.toFile).!!

  /** ankka's component as vendored, with this repository's beside it. */
  lazy val text: String = run("kubectl", "kustomize", "provider/src/test/resources/install")

  lazy val rendered: Vector[JsonNode] = documents(text)

  /** The install file of a release. */
  def releaseFile(version: String): String = run("scripts/release-file.sh", version)

  lazy val vendored: Vector[JsonNode] =
    Vector("namespace", "rbac", "settings").flatMap(f =>
      documents(Files.readString(Sources.root.resolve(s"contract/cloud-provider/$f.yaml")))
    )

  def kind(of: JsonNode): String = of.path("kind").asText
