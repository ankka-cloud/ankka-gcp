package ankka.gcp.plan

/** A policy of Google Cloud's IAM: who holds which role on one thing, and under what condition. */
final case class Policy(etag: String, bindings: Vector[Binding]):

  /** Whether a member holds a role here with no condition on it. */
  def grants(role: String, member: String): Boolean =
    bindings.exists(b => b.role == role && b.condition.isEmpty && b.members.contains(member))

  def granting(role: String, member: String): Policy = adding(Binding(role, Vector(member)))

  def revoking(role: String, member: String): Policy =
    removing(member)(b => b.role == role && b.condition.isEmpty)

  /**
   * The policy with a binding's members added. A binding of the same role under the same condition
   * is one binding to Google Cloud, whoever made it, so the members join it.
   */
  def adding(binding: Binding): Policy =
    bindings.indexWhere(b => b.role == binding.role && b.condition == binding.condition) match
      case -1 => copy(bindings = bindings :+ binding)
      case i  =>
        val joined = bindings(i).copy(members = (bindings(i).members ++ binding.members).distinct)
        copy(bindings = bindings.updated(i, joined))

  /** The policy with a member out of the bindings `of` chooses; a binding left empty goes. */
  def removing(member: String)(of: Binding => Boolean): Policy =
    copy(bindings = bindings.flatMap { b =>
      if !of(b) || !b.members.contains(member) then Some(b)
      else Some(b.copy(members = b.members.filterNot(_ == member))).filter(_.members.nonEmpty)
    })

final case class Binding(
    role: String,
    members: Vector[String],
    condition: Option[Condition] = None
)

final case class Condition(title: String, expression: String, description: Option[String] = None)
