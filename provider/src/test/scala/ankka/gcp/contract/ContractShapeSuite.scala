package ankka.gcp.contract

import com.fasterxml.jackson.databind.{JsonNode, ObjectMapper}
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory
import io.fabric8.kubernetes.api.model.GenericKubernetesResource
import io.fabric8.kubernetes.client.utils.Serialization

import java.time.Instant
import scala.jdk.CollectionConverters.*

/** The provider's own types against ankka's definition of the resource, as ankka ships it. */
class ContractShapeSuite extends munit.FunSuite:

  private val definition: JsonNode =
    ObjectMapper(YAMLFactory()).readTree(getClass.getResourceAsStream("/cloudresource.yaml"))
  private val version = definition.at("/spec/versions/0")
  private val schema  = version.at("/schema/openAPIV3Schema/properties")

  private def fields(of: JsonNode): Set[String] = of.properties.asScala.map(_.getKey).toSet
  private def texts(of: JsonNode): Set[String]  = of.elements.asScala.map(_.asText).toSet

  test("the resource is the one ankka defines") {
    assertEquals(definition.at("/spec/group").asText, CloudRequest.Group)
    assertEquals(version.at("/name").asText, CloudRequest.Version)
    assertEquals(definition.at("/spec/names/kind").asText, CloudRequest.ResourceKind)
    assertEquals(definition.at("/spec/names/plural").asText, CloudRequest.Plural)
    assert(version.at("/subresources/status").isObject)
  }

  test("a request's fields and kinds are the definition's, no more and no fewer") {
    assertEquals(fields(schema.at("/spec/properties")), CloudRequest.SpecFields)
    assertEquals(
      fields(schema.at("/spec/properties/subject/properties")),
      Set("project", "service")
    )
    assertEquals(texts(schema.at("/spec/properties/kind/enum")), Kind.known.map(_.text).toSet)
  }

  test("a status's fields and phases are the definition's, no more and no fewer") {
    assertEquals(fields(schema.at("/status/properties")), CloudRequest.StatusFields)
    assertEquals(
      texts(schema.at("/status/properties/phase/enum")),
      Phase.values.map(_.toString).toSet
    )
  }

  private val full = Status(
    observedGeneration = Some(3),
    phase = Some(Phase.Ready),
    detail = Some("why"),
    account = Some("acme-test"),
    location = Some("europe-west2"),
    credentialGeneration = Some(2),
    credentialReportedAt = Some(Instant.parse("2026-12-19T10:00:00.123Z")),
    recovered = true,
    providerVersion = Some("ankka-gcp 0.1.0"),
    outputs = Map("bucket" -> "b")
  )

  test("every field declared is written and read back") {
    assertEquals(CloudRequest.write(full).keySet.asScala.toSet, CloudRequest.StatusFields)
    val resource = new GenericKubernetesResource
    resource.setMetadata(new io.fabric8.kubernetes.api.model.ObjectMeta)
    val spec = Spec("gcp", Kind.BucketCredential, Subject("shop", "reports"), 2, Map("a" -> "b"))
    assertEquals(CloudRequest.write(spec).keySet.asScala.toSet, CloudRequest.SpecFields)
    resource.setAdditionalProperty("spec", CloudRequest.write(spec))
    resource.setAdditionalProperty("status", CloudRequest.write(full))
    val read = CloudRequest.read(resource)
    assertEquals(read.spec, spec)
    assertEquals(read.status, Some(full))
  }

  test("a status with nothing to say says nothing") {
    assertEquals(CloudRequest.write(Status()).size, 0)
  }

  test("the request on ankka's page reads as it is written there") {
    val request = CloudRequest.read(
      Serialization.unmarshal(
        """apiVersion: ankka.cloud/v1alpha1
          |kind: CloudResource
          |metadata:
          |  name: reports-bucket
          |  namespace: ankka-shop
          |  generation: 1
          |spec:
          |  provider: gcp
          |  kind: bucket
          |  subject: { project: shop, service: reports }
          |  parameters:
          |    purpose: service
          |    location: europe-west2
          |    versioning: "false"
          |    softDeleteDays: "0"
          |    corsOrigins: ""
          |    kmsKey: ""
          |    namePrefix: acme
          |    noncurrentVersionDays: ""
          |status:
          |  observedGeneration: 1
          |  phase: Ready
          |  account: acme-production
          |  location: europe-west2
          |  providerVersion: "ankka-gcp 0.1.0"
          |  outputs:
          |    bucket: acme-shop-reports-ae7cc739
          |    endpoint: https://storage.googleapis.com
          |    region: europe-west2
          |""".stripMargin,
        classOf[GenericKubernetesResource]
      )
    )
    assertEquals(request.ref, Ref("ankka-shop", "reports-bucket"))
    assertEquals(request.spec.kind, Kind.Bucket)
    assertEquals(request.spec.subject, Subject("shop", "reports"))
    assertEquals(request.spec.parameters("namePrefix"), "acme")
    assertEquals(request.spec.parameters("kmsKey"), "")
    assert(request.done)
    assertEquals(request.status.get.outputs("bucket"), "acme-shop-reports-ae7cc739")
  }

  test("the requests kept to be written by hand are ones the definition admits and a plan reads") {
    for file <- Vector("reports-identity", "reports-bucket") do
      val resource = Serialization.unmarshal(
        getClass.getResourceAsStream(s"/requests/$file.yaml"),
        classOf[GenericKubernetesResource]
      )
      assertEquals(resource.getApiVersion, CloudRequest.ApiVersion)
      assertEquals(resource.getKind, CloudRequest.ResourceKind)
      val node = ObjectMapper().valueToTree[JsonNode](resource.getAdditionalProperties)
      assertEquals(fields(node), Set("spec"))
      assert(fields(node.path("spec")).subsetOf(CloudRequest.SpecFields))
      assert(node.at("/spec/parameters").elements.asScala.forall(_.isTextual))
      val request = CloudRequest.read(resource)
      assert(Kind.known.contains(request.spec.kind))
      assert(ankka.gcp.plan.Ask.of(request.spec).isRight, file)
  }

  test("a kind ankka adds later is read as what it is called") {
    assertEquals(Kind.of("database"), Kind.Unknown("database"))
  }
