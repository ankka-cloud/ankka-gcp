package ankka.gcp.names

import ankka.gcp.contract.Subject

/**
 * What a subject's service account is called, so that any request can derive it and none records
 * it.
 */
object IdentityNames:

  /** Google Cloud's bound on a service account's id. */
  val MaxLength: Int = 30

  def id(subject: Subject): String =
    if subject.service.isEmpty then
      val digest               = Digest.of(subject.project)
      val Vector(shortProject) =
        Fit(Vector(subject.project), digest.length + 4, MaxLength): @unchecked
      s"ak-${trim(shortProject)}-$digest"
    else
      val digest                             = Digest.of(s"${subject.project}.${subject.service}")
      val Vector(shortService, shortProject) =
        Fit(Vector(subject.service, subject.project), digest.length + 5, MaxLength): @unchecked
      s"ak-${trim(shortProject)}-${trim(shortService)}-$digest"

  def email(id: String, account: String): String = s"$id@$account.iam.gserviceaccount.com"

  def emailOf(subject: Subject, account: String): String = email(id(subject), account)

  /** Says whose an account is, and that a provider made it: what the nightly sweep tells one by. */
  def description(namespace: String, subject: Subject): String =
    s"ankka-gcp $namespace ${subject.project}/${subject.service}"

  /** A policy's name for a service account. */
  def member(email: String): String = s"serviceAccount:$email"

  /** A policy's name for whoever runs as a Kubernetes ServiceAccount of this account's clusters. */
  def workload(account: String, namespace: String, serviceAccount: String): String =
    s"${workloads(account)}$namespace/$serviceAccount]"

  /** What every such name of this account's clusters starts with. */
  def workloads(account: String): String = s"serviceAccount:$account.svc.id.goog["

  /** The annotation GKE reads the binding from. */
  val Annotation: String = "iam.gke.io/gcp-service-account"

  private def trim(part: String): String = part.reverse.dropWhile(_ == '-').reverse
