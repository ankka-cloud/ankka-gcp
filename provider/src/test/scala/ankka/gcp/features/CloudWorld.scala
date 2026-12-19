package ankka.gcp.features

import ankka.gcp.Settings
import ankka.gcp.contract.*
import ankka.gcp.features.CloudAccount.obj
import ankka.gcp.google.GoogleCloud.BucketRead
import ankka.gcp.google.GoogleError
import ankka.gcp.plan.{Answering, BucketSettings, StorageKey}
import io.fabric8.kubernetes.api.model.authentication.{TokenRequestBuilder, TokenRequestSpecBuilder}
import io.fabric8.kubernetes.api.model.{
  GenericKubernetesResource,
  NamespaceBuilder,
  ObjectMetaBuilder,
  SecretBuilder,
  ServiceAccountBuilder
}
import io.fabric8.kubernetes.client.{Config, KubernetesClient, KubernetesClientBuilder}

import java.net.URLEncoder
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Paths}
import java.time.{Duration, Instant, ZoneOffset}
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*

/** The cluster a suite is given by `-Dankka.gcp.external`, with the provider installed in it. */
final class CloudCluster(kubeconfig: String) extends AutoCloseable:

  val client: KubernetesClient = new KubernetesClientBuilder()
    .withConfig(Config.fromKubeconfig(Files.readString(Paths.get(kubeconfig))))
    .build()

  val Home: String = "ankka-cloud-provider"

  /** As the provider was started: from the settings it reads. */
  lazy val settings: Settings =
    val set = client.configMaps().inNamespace(Home).withName("ankka-cloud").get().getData.asScala
    Settings
      .read(set.get, "installed")
      .fold(reason => throw IllegalStateException(reason), identity)

  def requests = client.genericKubernetesResources(CloudRequest.context)

  def deployment = client.apps().deployments().inNamespace(Home).withName("ankka-gcp")

  def waitUntilReady(): Unit = deployment.waitUntilReady(5, TimeUnit.MINUTES): Unit

  def pods = client.pods().inNamespace(Home).withLabel("app.kubernetes.io/name", "ankka-gcp")

  def ensureNamespace(name: String): Unit =
    if client.namespaces().withName(name).get() == null then
      client
        .namespaces()
        .resource(
          new NamespaceBuilder()
            .withMetadata(new ObjectMetaBuilder().withName(name).build())
            .build()
        )
        .create(): Unit

  def write(ref: Ref, spec: Spec): Unit =
    ensureNamespace(ref.namespace)
    val resource = new GenericKubernetesResource
    resource.setApiVersion(CloudRequest.ApiVersion)
    resource.setKind(CloudRequest.ResourceKind)
    resource.setMetadata(
      new ObjectMetaBuilder().withNamespace(ref.namespace).withName(ref.name).build()
    )
    resource.setAdditionalProperty("spec", CloudRequest.write(spec))
    requests.inNamespace(ref.namespace).resource(resource).forceConflicts().serverSideApply(): Unit

  def request(ref: Ref): Option[CloudRequest] =
    Option(requests.inNamespace(ref.namespace).withName(ref.name).get()).map(CloudRequest.read)

  def close(): Unit = client.close()

/**
 * A cluster and a Google Cloud project, with the provider running in the one and answering for the
 * other. Every outcome is found out in Google Cloud, as whoever it concerns.
 *
 * Nothing of one scenario is another's, nor ankka's own suite's, which makes `shop`'s things in the
 * same account: a project is the run's own, a service carries the scenario's number, and so does a
 * project when the request is the project's own.
 */
final class CloudWorld(kubeconfig: => String) extends World:
  import CloudWorld.*

  private lazy val cluster = CloudCluster(kubeconfig)
  private lazy val account = CloudAccount(cluster.settings.account)

  private val run: String = sys.props
    .get("ankka.gcp.run")
    .filter(_.nonEmpty)
    .getOrElse(DateTimeFormatter.ofPattern("ddHHmm").withZone(ZoneOffset.UTC).format(Instant.now()))
  private var scenario = 0
  val started: Instant = Instant.now()

  def settings: Settings = cluster.settings
  def begin(): Unit      = scenario += 1
  def end(): Unit        = ()
  def close(): Unit      = cluster.close()

  def subject(project: String, service: String): Subject =
    if service.isEmpty then Subject(s"g$run-$project-$scenario")
    else Subject(s"g$run-$project", s"$service-$scenario")
  def namespace(of: Subject): String      = s"ankka-${of.project}"
  def secretName(logical: String): String = s"$logical-$scenario"

  // ── the cluster ───────────────────────────────────────────────────────────

  def write(ref: Ref, spec: Spec): Unit = cluster.write(ref, spec)
  def delete(ref: Ref): Unit            =
    cluster.requests.inNamespace(ref.namespace).withName(ref.name).delete()
    poll(s"$ref is gone", Duration.ofMinutes(1))(request(ref).isEmpty)
  def request(ref: Ref): Option[CloudRequest] = cluster.request(ref)

  /**
   * Until it is answered as it now is. What waits is given the time of its first tries, after which
   * it is taken to be waiting on something nobody will make.
   */
  def settle(ref: Ref): Unit =
    val asked                = Instant.now()
    var since                = asked
    var last: Option[Status] = None
    poll(s"an answer to $ref", Duration.ofMinutes(5)) {
      val now = request(ref)
      if now.flatMap(_.status) != last then
        last = now.flatMap(_.status)
        since = Instant.now()
      now.exists(_.acknowledged) && last.flatMap(_.phase).exists {
        case Phase.Waiting => Duration.between(since, Instant.now()).toSeconds >= 20
        case _             => true
      }
    }
    measured(s"${request(ref).get.spec.kind.text} answered", asked)

  def secret(namespace: String, name: String): Option[Map[String, String]] =
    Option(cluster.client.secrets().inNamespace(namespace).withName(name).get())
      .map(_.getData.asScala.view.mapValues(v => String(Base64.getDecoder.decode(v), UTF_8)).toMap)

  def putSecret(namespace: String, name: String, entries: Map[String, String]): Unit =
    cluster.ensureNamespace(namespace)
    cluster.client
      .secrets()
      .inNamespace(namespace)
      .resource(
        new SecretBuilder()
          .withMetadata(new ObjectMetaBuilder().withNamespace(namespace).withName(name).build())
          .withStringData(entries.asJava)
          .build()
      )
      .serverSideApply(): Unit

  // ── the process ───────────────────────────────────────────────────────────

  /** As a node that fails would: the pod goes, and the Deployment makes another. */
  def restart(): Unit =
    val before = cluster.pods.list().getItems.asScala.map(_.getMetadata.getUid).toSet
    cluster.pods.delete()
    poll("another pod", Duration.ofMinutes(3)) {
      val now = cluster.pods.list().getItems.asScala.map(_.getMetadata.getUid).toSet
      now.nonEmpty && now.intersect(before).isEmpty
    }
    cluster.waitUntilReady()

  def logged: String = cluster.pods
    .list()
    .getItems
    .asScala
    .map(p =>
      cluster.client.pods().inNamespace(cluster.Home).withName(p.getMetadata.getName).getLog()
    )
    .mkString

  // ── time ──────────────────────────────────────────────────────────────────

  private def statusOf(ref: Ref): Status   = request(ref).flatMap(_.status).get
  private def until(moment: Instant): Unit =
    Thread.sleep(Duration.between(Instant.now(), moment).toMillis.max(0L))

  def almostGrace(ref: Ref): Unit =
    until(
      statusOf(ref).credentialReportedAt.get
        .plusMillis(settings.rotationGrace.toMillis)
        .minusSeconds(1)
    )
  def grace(ref: Ref): Unit =
    until(Answering.graceEnd(statusOf(ref), settings).get)

  def eventually(what: String, within: Duration)(check: => Boolean): Unit =
    val asked = Instant.now()
    poll(what, within)(check)
    measured(what, asked)

  private def poll(what: String, within: Duration)(check: => Boolean): Unit =
    val deadline = Instant.now().plus(within)
    var passed   = check
    while !passed && Instant.now().isBefore(deadline) do
      Thread.sleep(1000)
      passed = check
    assert(passed, s"$what: not within ${within.toSeconds} s")

  /** What took a while is said, for the run's record. */
  private def measured(what: String, since: Instant): Unit =
    val took = Duration.between(since, Instant.now()).toMillis
    if took > 1500 then println(f"measured: ${took / 1000.0}%.1f s until $what")

  // ── reading the account ───────────────────────────────────────────────────

  private def known[A](answer: Either[GoogleError, A]): A =
    answer.fold(error => throw IllegalStateException(s"$error"), identity)

  def bucket(name: String): Option[BucketSettings] = known(account.google.bucket(name)) match
    case BucketRead.Held(_, settings) => Some(settings)
    case _                            => None
  def identityThere(email: String): Boolean =
    known(account.google.serviceAccount(email)).isDefined
  def storageKeys(email: String): Vector[StorageKey] =
    account.google.storageKeys(email) match
      // An account Cloud Storage does not know, or does not know yet, has none.
      case Left(_: GoogleError.NotYet) => Vector.empty
      case other                       => known(other)
  def spendStorageKey(email: String): Unit =
    val made = known(account.google.createStorageKey(email))
    known(account.google.deactivateStorageKey(made.key.id))

  def admitsBrowser(bucket: String, origin: String): Boolean =
    val answer = account.send(
      "OPTIONS",
      s"https://${CloudAccount.StorageHost}/$bucket/$Probe",
      headers = Map(
        "Origin"                         -> origin,
        "Access-Control-Request-Method"  -> "PUT",
        "Access-Control-Request-Headers" -> "content-type,x-amz-date"
      )
    )
    answer.headers.get("access-control-allow-origin").contains(origin)

  private def json(bucket: String) = s"https://storage.googleapis.com/storage/v1/b/$bucket"

  def encryptedWith(bucket: String): Option[String] =
    putObject(bucket, Probe)
    val key = account.runner("GET", s"${json(bucket)}/o/$Probe").json.path("kmsKeyName").asText("")
    Option(key).filter(_.nonEmpty).map(_.replaceAll("/cryptoKeyVersions/.*$", ""))

  def putObject(bucket: String, name: String): Unit =
    val answer = account.send(
      "PUT",
      s"https://${CloudAccount.StorageHost}/$bucket/$name",
      "kept",
      Map("Authorization" -> s"Bearer ${account.token}")
    )
    assert(answer.ok, s"HTTP ${answer.code} ${answer.text}")
  def objects(bucket: String): Set[String] =
    account
      .runner("GET", s"${json(bucket)}/o")
      .json
      .path("items")
      .elements
      .asScala
      .map(_.path("name").asText)
      .toSet

  // ── acting in it ──────────────────────────────────────────────────────────

  def objectAct(by: Caller, act: ObjectAct, bucket: String): Boolean =
    (act match
      case ObjectAct.Write   => account.store(by, "PUT", s"/$bucket/$Probe", body = "written")
      case ObjectAct.Read    => account.store(by, "GET", s"/$bucket/$Probe")
      case ObjectAct.ListAll => account.store(by, "GET", s"/$bucket", "list-type=2")
    ).allowed

  def readsPublicUrl(url: String, bucket: String): Boolean =
    account.send("GET", s"$url/seen-by-anyone").ok

  def opensOneObject(bucket: String): Boolean =
    putObject(bucket, Probe)
    account
      .as(account.token)(
        "POST",
        s"${json(bucket)}/o/$Probe/acl",
        Some(obj(_.put("entity", "allUsers").put("role", "READER")))
      )
      .ok

  def makesBucket(email: String): Boolean =
    account
      .as(account.tokenOf(email))(
        "POST",
        s"https://storage.googleapis.com/storage/v1/b?project=${account.id}",
        Some(obj { b =>
          b.put("name", s"${account.id}-g$run-never-$scenario")
          b.putObject("labels").put("ankka-managed-by", "ankka-gcp")
        })
      )
      .ok
  def changesGrant(email: String, bucket: String): Boolean =
    val policy = account.runner("GET", s"${json(bucket)}/iam?optionsRequestedPolicyVersion=3").json
    account.as(account.tokenOf(email))("PUT", s"${json(bucket)}/iam", Some(policy)).ok

  private def secrets  = s"https://secretmanager.googleapis.com/v1/projects/${account.id}/secrets"
  private def labelled = obj { b =>
    b.putObject("replication").putObject("automatic")
    b.putObject("labels").put("ankka-nightly", run)
  }
  private def version(value: String) =
    obj(_.putObject("payload").put("data", Base64.getEncoder.encodeToString(value.getBytes(UTF_8))))

  def putSecretValue(id: String, value: String): Unit =
    val made = account.as(account.token)("POST", s"$secrets?secretId=$id", Some(labelled))
    assert(made.ok || made.code == 409, s"HTTP ${made.code} ${made.text}")
    account.runner("POST", s"$secrets/$id:addVersion", Some(version(value))): Unit
  private def versions(id: String) =
    account
      .runner("GET", s"$secrets/$id/versions")
      .json
      .path("versions")
      .elements
      .asScala
      .toVector
  def dropSecretValue(id: String): Unit =
    versions(id)
      .filter(_.path("state").asText == "ENABLED")
      .map(_.path("name").asText.split('/').last)
      .foreach(v =>
        account.runner("POST", s"$secrets/$id/versions/$v:disable", Some(obj(identity)))
      )

  def secretAct(email: String, act: SecretAct, id: String): Boolean =
    val me = account.as(account.tokenOf(email))
    (act match
      case SecretAct.Make       => me("POST", s"$secrets?secretId=$id", Some(labelled))
      case SecretAct.Add        => me("POST", s"$secrets/$id:addVersion", Some(version("v")))
      case SecretAct.Read       => me("GET", s"$secrets/$id/versions/latest:access", None)
      case SecretAct.ListValues => me("GET", s"$secrets/$id/versions", None)
      case SecretAct.Destroy    =>
        val one = versions(id).headOption.fold("1")(_.path("name").asText.split('/').last)
        me("POST", s"$secrets/$id/versions/$one:destroy", Some(obj(identity)))
      case SecretAct.Delete => me("DELETE", s"$secrets/$id", None)
    ).allowed
  def listsSecrets(email: String): Boolean =
    account.as(account.tokenOf(email))("GET", secrets).ok

  def wrappingKey: String = sys.env.getOrElse(
    "NIGHTLY_KMS_KEY",
    throw IllegalStateException("NIGHTLY_KMS_KEY names the wrapping key, and is not set")
  )
  private def kms(call: String)     = s"https://cloudkms.googleapis.com/v1/$wrappingKey$call"
  def wraps(email: String): Boolean =
    val me      = account.as(account.tokenOf(email))
    val text    = Base64.getEncoder.encodeToString("a key".getBytes(UTF_8))
    val wrapped = me("POST", kms(":encrypt"), Some(obj(_.put("plaintext", text))))
    wrapped.allowed && {
      val back = me(
        "POST",
        kms(":decrypt"),
        Some(obj(_.put("ciphertext", wrapped.json.path("ciphertext").asText)))
      )
      back.allowed && back.json.path("plaintext").asText == text
    }
  def changesKey(email: String): Boolean =
    val me     = account.as(account.tokenOf(email))
    val policy = account.runner("GET", kms(":getIamPolicy")).json
    me("GET", kms(":getIamPolicy"), None).ok ||
    me("POST", kms(":setIamPolicy"), Some(obj(_.set("policy", policy)))).ok
  def grantedOnKey: Set[String] =
    known(account.google.keyPolicy(wrappingKey)).bindings.flatMap(_.members).toSet

  /**
   * As GKE lets a pod act: the ServiceAccount's own token, exchanged for one of the cluster's
   * workload pool, with which the service account's is asked for.
   */
  def actsAs(namespace: String, serviceAccount: String, email: String): Boolean =
    val accounts = cluster.client.serviceAccounts().inNamespace(namespace)
    if accounts.withName(serviceAccount).get() == null then
      accounts
        .resource(
          new ServiceAccountBuilder()
            .withMetadata(
              new ObjectMetaBuilder().withNamespace(namespace).withName(serviceAccount).build()
            )
            .build()
        )
        .create(): Unit
    val pool  = s"${account.id}.svc.id.goog"
    val token = accounts
      .withName(serviceAccount)
      .tokenRequest(
        new TokenRequestBuilder()
          .withSpec(new TokenRequestSpecBuilder().withAudiences(pool).build())
          .build()
      )
      .getStatus
      .getToken
    val issuer = CloudAccount.mapper
      .readTree(Base64.getUrlDecoder.decode(token.split('.')(1)))
      .path("iss")
      .asText
    val form = Map(
      "grant_type"           -> "urn:ietf:params:oauth:grant-type:token-exchange",
      "audience"             -> s"identitynamespace:$pool:$issuer",
      "scope"                -> "https://www.googleapis.com/auth/cloud-platform",
      "requested_token_type" -> "urn:ietf:params:oauth:token-type:access_token",
      "subject_token_type"   -> "urn:ietf:params:oauth:token-type:jwt",
      "subject_token"        -> token
    ).map((k, v) => s"$k=${URLEncoder.encode(v, UTF_8)}").mkString("&")
    val exchanged = account.send(
      "POST",
      "https://sts.googleapis.com/v1/token",
      form,
      Map("Content-Type" -> "application/x-www-form-urlencoded")
    )
    assert(exchanged.ok, s"the cluster's token was not exchanged: HTTP ${exchanged.code}")
    account.impersonating(exchanged.json.path("access_token").asText, email).ok

  /** Every administrative call the provider's identity made since the suite began. */
  def providerCalls(): Vector[String] =
    account
      .callsOf(providerIdentity, started)
      .map(_.at("/protoPayload/methodName").asText)

  def offline(why: String): OfflineWorld =
    munit.Assertions.assume(false, why)
    throw IllegalStateException(why)

object CloudWorld:
  private val Probe = "a-probe"

  def external: Option[String] = sys.props.get("ankka.gcp.external").filter(_.nonEmpty)

  /** The Google service account the provider runs as, which its calls are logged under. */
  def providerIdentity: String = sys.env.getOrElse(
    "NIGHTLY_PROVIDER_IDENTITY",
    throw IllegalStateException(
      "NIGHTLY_PROVIDER_IDENTITY names the provider's Google service account, and is not set"
    )
  )
