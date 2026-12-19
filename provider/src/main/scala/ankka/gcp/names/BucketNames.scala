package ankka.gcp.names

/** What a bucket is called: ankka's rule for a service's, and this provider's for a backup's. */
object BucketNames:

  val MaxLength: Int = 63

  /** `<prefix>-<project>-<service>-<digest>`, the digest never shortened. */
  def service(prefix: String, project: String, service: String): String =
    val digest                             = Digest.of(s"$project.$service")
    val Vector(shortService, shortProject) =
      Fit(Vector(service, project), prefix.length + digest.length + 3, MaxLength): @unchecked
    s"$prefix-$shortProject-$shortService-$digest"

  /**
   * `<prefix>-<project>-<service>-<digest>-<name>`, for a bucket the service's descriptor names.
   */
  def named(prefix: String, project: String, service: String, name: String): String =
    val digest                                        = Digest.of(s"$project.$service.$name")
    val Vector(shortService, shortProject, shortName) =
      Fit(Vector(service, project, name), prefix.length + digest.length + 4, MaxLength): @unchecked
    s"$prefix-$shortProject-$shortService-$digest-${shortName.reverse.dropWhile(_ == '-').reverse}"

  /**
   * `<prefix>-<project>--backup-<digest>`. Where this has `-backup`, a service's bucket has its
   * service, and no service's name starts with a hyphen.
   */
  def backup(prefix: String, project: String): String =
    val ending               = backupEnding(project)
    val Vector(shortProject) =
      Fit(Vector(project), prefix.length + ending.length + 1, MaxLength): @unchecked
    s"$prefix-$shortProject$ending"

  /** Whether a bucket is this project's backup bucket, whatever prefix it was named with. */
  def isBackupOf(bucket: String, project: String): Boolean = bucket.endsWith(backupEnding(project))

  private def backupEnding(project: String): String = s"--backup-${Digest.of(project)}"
