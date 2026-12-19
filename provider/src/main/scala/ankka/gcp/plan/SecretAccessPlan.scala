package ankka.gcp.plan

import ankka.gcp.Settings
import ankka.gcp.contract.Phase
import ankka.gcp.names.{IdentityNames, Roles}

/** Which secrets an identity may own and which it may only read, by the prefix of their ids. */
object SecretAccessPlan:

  def decide(
      settings: Settings,
      answering: Answering,
      ask: Ask.SecretAccess,
      observed: Observed.SecretAccess
  ): Decision =
    val member = IdentityNames.member(ask.identity)
    if !observed.identityThere then Plan.say(answering.waiting(s"the identity ${ask.identity}"))
    else
      val wanted = bindings(
        observed.policy,
        member,
        settings.account,
        observed.projectNumber,
        ask.own,
        ask.read
      )
      Decision(
        observed.missingRoles.map(Action.MakeRole(_)) ++
          Option.when(wanted != observed.policy)(
            Action.SetSecretBindings(member, ask.own, ask.read)
          ),
        Report.Say(answering.fulfilled(Phase.Ready, Map.empty))
      )

  /**
   * The project's policy with exactly what is asked for one member, and every other member's
   * bindings as they were. The provider's own are known by their role and their condition's title.
   */
  def bindings(
      policy: Policy,
      member: String,
      account: String,
      projectNumber: Long,
      own: Vector[String],
      read: Vector[String]
  ): Policy =
    val creator = Roles.SecretCreator.name(account)
    val owner   = Roles.SecretOwner.name(account)

    def ours(b: Binding): Boolean =
      b.role == creator || b.role == owner ||
        (b.role == Roles.SecretAccessor && b.condition.exists(_.title == Roles.ReadTitle))

    def under(title: String, prefixes: Vector[String]) =
      Some(Condition(title, Roles.underPrefixes(projectNumber, prefixes.distinct.sorted)))

    val owning =
      if own.isEmpty then Vector.empty
      else
        Vector(
          Binding(creator, Vector(member)),
          Binding(owner, Vector(member), under(Roles.OwnTitle, own))
        )
    val reading =
      if read.isEmpty then Vector.empty
      else Vector(Binding(Roles.SecretAccessor, Vector(member), under(Roles.ReadTitle, read)))
    val wanted = owning ++ reading

    val held = policy.bindings
      .filter(b => ours(b) && b.members.contains(member))
      .map(_.copy(members = Vector(member)))
    if held.toSet == wanted.toSet then policy
    else wanted.foldLeft(policy.removing(member)(ours))(_.adding(_))
