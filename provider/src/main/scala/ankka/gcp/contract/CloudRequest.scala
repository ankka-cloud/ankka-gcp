package ankka.gcp.contract

import com.fasterxml.jackson.databind.ObjectMapper
import io.fabric8.kubernetes.api.model.GenericKubernetesResource
import io.fabric8.kubernetes.client.dsl.base.ResourceDefinitionContext

import java.time.Instant
import java.util.{LinkedHashMap, Map as JMap}
import scala.jdk.CollectionConverters.*
import scala.util.Try

/**
 * ankka's `CloudResource`, as this provider reads and answers it. The definition is ankka's,
 * vendored in `contract/cloudresource.yaml`; `ContractShapeSuite` fails when these types and it
 * differ.
 */
final case class CloudRequest(
    namespace: String,
    name: String,
    generation: Long,
    resourceVersion: String,
    createdAt: Instant,
    spec: Spec,
    status: Option[Status]
):
  def ref: Ref = Ref(namespace, name)

  /** The fulfilment describes the request as it now is. */
  def acknowledged: Boolean = status.exists(_.observedGeneration.contains(generation))

  /** Answered, as it now is, with the thing made or found. */
  def done: Boolean = acknowledged && status.exists(_.fulfilled)

/** Which request, and nothing of what it asks. */
final case class Ref(namespace: String, name: String):
  override def toString: String = s"$namespace/$name"

final case class Spec(
    provider: String,
    kind: Kind,
    subject: Subject,
    credentialGeneration: Long = 0L,
    parameters: Map[String, String] = Map.empty
)

/** Whom a request serves: a service of a project, or, with no service, the project itself. */
final case class Subject(project: String, service: String = ""):
  override def toString: String = if service.isEmpty then project else s"$project/$service"

final case class Status(
    observedGeneration: Option[Long] = None,
    phase: Option[Phase] = None,
    detail: Option[String] = None,
    account: Option[String] = None,
    location: Option[String] = None,
    credentialGeneration: Option[Long] = None,
    credentialReportedAt: Option[Instant] = None,
    recovered: Boolean = false,
    providerVersion: Option[String] = None,
    outputs: Map[String, String] = Map.empty
):
  def fulfilled: Boolean = phase.exists(p => p == Phase.Ready || p == Phase.Recovered)

enum Phase:
  case Waiting, Ready, Recovered, Failed

/** The six things a request may ask for, and whatever else one names. */
enum Kind(val text: String):
  case Identity              extends Kind("identity")
  case SecretAccess          extends Kind("secret-access")
  case SecretSync            extends Kind("secret-sync")
  case Bucket                extends Kind("bucket")
  case BucketCredential      extends Kind("bucket-credential")
  case WrappingKey           extends Kind("wrapping-key")
  case Unknown(name: String) extends Kind(name)

object Kind:
  val known: Vector[Kind] =
    Vector(Identity, SecretAccess, SecretSync, Bucket, BucketCredential, WrappingKey)

  def of(text: String): Kind = known.find(_.text == text).getOrElse(Unknown(text))

object CloudRequest:

  val Group: String      = "ankka.cloud"
  val Version: String    = "v1alpha1"
  val ApiVersion: String = s"$Group/$Version"
  val ResourceKind       = "CloudResource"
  val Plural: String     = "cloudresources"

  val context: ResourceDefinitionContext = new ResourceDefinitionContext.Builder()
    .withGroup(Group)
    .withVersion(Version)
    .withKind(ResourceKind)
    .withPlural(Plural)
    .withNamespaced(true)
    .build()

  /** The fields each half carries, by the names the definition gives them. */
  val SpecFields: Set[String] =
    Set("provider", "kind", "subject", "credentialGeneration", "parameters")
  val StatusFields: Set[String] = Set(
    "observedGeneration",
    "phase",
    "detail",
    "account",
    "location",
    "credentialGeneration",
    "credentialReportedAt",
    "recovered",
    "providerVersion",
    "outputs"
  )

  private val mapper = ObjectMapper()

  def read(resource: GenericKubernetesResource): CloudRequest =
    val meta = resource.getMetadata
    val node = mapper.valueToTree[com.fasterxml.jackson.databind.JsonNode](
      resource.getAdditionalProperties
    )
    val spec    = node.path("spec")
    val subject = spec.path("subject")

    def strings(of: com.fasterxml.jackson.databind.JsonNode): Map[String, String] =
      of.properties.asScala.map(e => e.getKey -> e.getValue.asText).toMap

    def text(of: com.fasterxml.jackson.databind.JsonNode, field: String): Option[String] =
      Option(of.get(field)).filterNot(_.isNull).map(_.asText)

    def number(of: com.fasterxml.jackson.databind.JsonNode, field: String): Option[Long] =
      Option(of.get(field)).filter(_.isNumber).map(_.asLong)

    val status = Option(node.get("status")).filter(s => s.isObject && !s.isEmpty).map { s =>
      Status(
        observedGeneration = number(s, "observedGeneration"),
        phase = text(s, "phase").flatMap(p => Phase.values.find(_.toString == p)),
        detail = text(s, "detail"),
        account = text(s, "account"),
        location = text(s, "location"),
        credentialGeneration = number(s, "credentialGeneration"),
        credentialReportedAt =
          text(s, "credentialReportedAt").flatMap(t => Try(Instant.parse(t)).toOption),
        recovered = s.path("recovered").asBoolean(false),
        providerVersion = text(s, "providerVersion"),
        outputs = strings(s.path("outputs"))
      )
    }
    CloudRequest(
      namespace = meta.getNamespace,
      name = meta.getName,
      generation = Option(meta.getGeneration).fold(0L)(_.longValue),
      resourceVersion = Option(meta.getResourceVersion).getOrElse(""),
      createdAt = Option(meta.getCreationTimestamp)
        .flatMap(t => Try(Instant.parse(t)).toOption)
        .getOrElse(Instant.EPOCH),
      spec = Spec(
        provider = spec.path("provider").asText(""),
        kind = Kind.of(spec.path("kind").asText("")),
        subject = Subject(subject.path("project").asText(""), subject.path("service").asText("")),
        credentialGeneration = number(spec, "credentialGeneration").getOrElse(0L),
        parameters = strings(spec.path("parameters"))
      ),
      status = status
    )

  /** A status as the definition spells it, a field with nothing to say left out. */
  def write(status: Status): JMap[String, Object] =
    val out                                          = LinkedHashMap[String, Object]()
    def put(field: String, value: Option[Any]): Unit =
      value.foreach(v => out.put(field, v.asInstanceOf[Object]))
    put("observedGeneration", status.observedGeneration)
    put("phase", status.phase.map(_.toString))
    put("detail", status.detail)
    put("account", status.account)
    put("location", status.location)
    put("credentialGeneration", status.credentialGeneration)
    put("credentialReportedAt", status.credentialReportedAt.map(_.toString))
    put("recovered", Option.when(status.recovered)(true))
    put("providerVersion", status.providerVersion)
    put("outputs", Option.when(status.outputs.nonEmpty)(LinkedHashMap(status.outputs.asJava)))
    out

  /** A spec as the definition spells it: what a suite writes a request by hand with. */
  def write(spec: Spec): JMap[String, Object] =
    val out = LinkedHashMap[String, Object]()
    out.put("provider", spec.provider)
    out.put("kind", spec.kind.text)
    val subject = LinkedHashMap[String, Object]()
    subject.put("project", spec.subject.project)
    if spec.subject.service.nonEmpty then subject.put("service", spec.subject.service): Unit
    out.put("subject", subject)
    if spec.credentialGeneration > 0 then
      out.put("credentialGeneration", java.lang.Long.valueOf(spec.credentialGeneration)): Unit
    out.put("parameters", LinkedHashMap(spec.parameters.asJava))
    out
