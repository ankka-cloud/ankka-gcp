package ankka.gcp.install

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode

import scala.jdk.CollectionConverters.*

/**
 * The install, rendered: this repository's workload and one annotation, and ankka's all the rest.
 */
class InstallSuite extends munit.FunSuite:
  import Installed.*

  private def needsKubectl(): Unit =
    if sys.env.contains("CI") then assert(available, "CI has no kubectl")
    else assume(available, "kubectl is not installed, so nothing can be rendered")

  private def only(wanted: String, of: Vector[JsonNode] = rendered): JsonNode =
    of.filter(kind(_) == wanted) match
      case Vector(one) => one
      case others      => fail(s"${others.size} of $wanted")

  test("beyond ankka's component there is one Deployment, and one annotation") {
    needsKubectl()
    val beyond = rendered.filterNot(vendored.contains)
    assertEquals(beyond.map(kind).toSet, Set("Deployment", "ServiceAccount"))
    assertEquals(beyond.size, 2)
    val account = only("ServiceAccount").deepCopy[ObjectNode]()
    val notes   = account.withObject("/metadata").remove("annotations")
    assertEquals(
      notes.properties.asScala.map(_.getKey).toVector,
      Vector("iam.gke.io/gcp-service-account")
    )
    assertEquals(account: JsonNode, only("ServiceAccount", vendored))
  }

  test("ankka's grant, settings and namespace are as ankka ships them") {
    needsKubectl()
    for wanted <- Vector("Namespace", "ClusterRole", "ClusterRoleBinding", "ConfigMap") do
      assertEquals(only(wanted), only(wanted, vendored))
  }

  test("the workload is one provider, under ankka's identity, with ankka's settings") {
    needsKubectl()
    val spec = only("Deployment").path("spec")
    val pod  = spec.at("/template/spec")
    assertEquals(spec.path("replicas").asInt, 1)
    assertEquals(spec.at("/strategy/type").asText, "Recreate")
    assertEquals(pod.path("serviceAccountName").asText, "ankka-cloud-provider")
    assertEquals(only("Deployment").at("/metadata/namespace").asText, "ankka-cloud-provider")
    assertEquals(pod.path("containers").size, 1)
    val container = pod.at("/containers/0")
    assertEquals(
      container.path("envFrom").toString,
      """[{"configMapRef":{"name":"ankka-cloud"}}]"""
    )
    assertEquals(
      container.path("env").elements.asScala.map(_.path("name").asText).toVector,
      Vector("ANKKA_GCP_RETRY_INTERVAL")
    )
    assertEquals(container.at("/readinessProbe/httpGet/path").asText, "/ready")
    assertEquals(container.at("/livenessProbe/httpGet/path").asText, "/live")
    assert(pod.at("/securityContext/runAsNonRoot").asBoolean)
    assert(container.at("/securityContext/readOnlyRootFilesystem").asBoolean)
  }

  test("no key is mounted, named or written anywhere in the install") {
    needsKubectl()
    assert(!only("Deployment").at("/spec/template/spec").has("volumes"))
    val text = rendered.mkString
    for word <- Vector(
        "GOOGLE_APPLICATION_CREDENTIALS",
        "private_key",
        "secretKeyRef",
        "\"Secret\""
      )
    do assert(!text.contains(word), word)
  }

  test("a release's file is the workload at that version and the annotated identity, alone") {
    needsKubectl()
    val file = documents(releaseFile("1.2.3"))
    assertEquals(file.map(kind).sorted, Vector("Deployment", "ServiceAccount"))
    assertEquals(
      only("Deployment", file).at("/spec/template/spec/containers/0/image").asText,
      "ghcr.io/ankka-cloud/ankka-gcp:1.2.3"
    )
    assertEquals(only("ServiceAccount", file), only("ServiceAccount"))
  }
