// -*- mode: Bluespec; -*-
// One bucket credential request and the storage credentials of its cloud identity.
//
// The parties: a member, who raises the credential generation and deletes and re-applies the
// service (the request goes and comes back with no fulfilment; its secret and every storage
// credential stay, since nothing is ever deleted); the cloud provider, one step at a time, which
// may stop between any two steps and then remembers nothing; Google Cloud, which holds every
// storage credential ever made, working or ended, with the time it was made; and the cluster,
// which holds the secret the provider may write and never read.
//
// What must never happen: the storage credential that is in the secret is ended.
//
// The provider cannot read the secret, so after a stop it must work out which storage credential
// is the one in place from the fulfilment and Google Cloud's list alone. The rule: the one in
// place is the newest made at or before the fulfilment's report time, and every one made before it
// is ended once the rotation grace has passed since that time. The model is kept to find the two
// orders that break that rule when a fulfilment whose secret was already there carries a report
// time, and to show that the rule holds when it carries none.
//
// What the model leaves out: the grace's length against a real clock (one tick is one unit, and the
// provider's and Google Cloud's clocks are one); the limit of ten; several buckets under one
// credential (a grant, no storage credential made); a second provider (the install runs one).
//
// mirrors: issue in provider/src/main/scala/ankka/gcp/plan/CredentialPlan.scala 395789df9c58
// mirrors: ended in provider/src/main/scala/ankka/gcp/plan/CredentialPlan.scala ccc01c8c9794
// mirrors: place in provider/src/main/scala/ankka/gcp/exec/Executor.scala 6a5cc15852da
//
// check: asContractReads violates secretNeverEnded
// check: probeWithTime violates secretNeverEnded
// check: endsWhatMayBeWritten violates secretNeverEnded
// check: asPlanned holds secretNeverEnded
// check: withoutProbe holds secretNeverEnded
module credential {
  // Before making a storage credential for a request with no fulfilment, ask the cluster (a create
  // that changes nothing) whether the secret is there, and make none when it is.
  const PROBE: bool
  // A fulfilment whose secret was already there carries a report time, as the scripted cloud
  // provider's does.
  const CONFLICT_SETS_TIME: bool
  // A write that was made, and not answered for, is taken for a refusal, and its credential ended.
  const ENDS_UNSAID: bool
  const MAXGEN: int
  const MAXKEYS: int
  const MAXT: int
  const GRACE: int

  type Key = { made: int, working: bool }

  // What the request asks, and whether it exists.
  var wanted: int
  var asked: bool
  // The fulfilment: the credential generation in place (0: none) and its report time (-1: none).
  var inPlace: int
  var reportedAt: int
  // Google Cloud: every storage credential of the cloud identity, by the order made.
  var creds: List[Key]
  // The secret: -1 absent, -2 a value nobody of these parties wrote, else the index of a key.
  var secret: int
  // The provider's memory, lost when it stops.
  var doing: str
  var held: int
  var now: int

  pure def newestUpTo(ks: List[Key], t: int): int =
    ks.indices().fold(-1, (best, i) =>
      if (ks[i].made <= t and (best == -1 or ks[i].made > ks[best].made)) i else best)

  // Every storage credential made before the one in place, ended.
  pure def endedBefore(ks: List[Key], t: int): List[Key] = {
    val cur = newestUpTo(ks, t)
    ks.indices().fold(ks, (acc, i) =>
      if (cur >= 0 and ks[i].made < ks[cur].made) acc.replaceAt(i, { made: ks[i].made, working: false })
      else acc)
  }

  // A first offer was taken: every other storage credential of the identity is ended, since none
  // of them is in a secret.
  pure def endedBut(ks: List[Key], keep: int): List[Key] =
    ks.indices().fold(ks, (acc, i) =>
      if (i != keep) acc.replaceAt(i, { made: ks[i].made, working: false }) else acc)

  action init = all {
    nondet s = Set(-1, -2).oneOf()
    secret' = s,
    wanted' = 1, asked' = true, inPlace' = 0, reportedAt' = -1,
    creds' = [], doing' = "idle", held' = -1, now' = 0,
  }

  // The member: `ankka services storage reissue`.
  action raise = all {
    asked, wanted < MAXGEN,
    wanted' = wanted + 1,
    asked' = asked, inPlace' = inPlace, reportedAt' = reportedAt, creds' = creds,
    secret' = secret, doing' = doing, held' = held, now' = now,
  }

  // The member deletes the service: the request goes, with its fulfilment. Nothing else does.
  action delete = all {
    asked,
    asked' = false, inPlace' = 0, reportedAt' = -1,
    wanted' = wanted, creds' = creds, secret' = secret, doing' = doing, held' = held, now' = now,
  }

  // The member applies it again: the same request, no fulfilment.
  action apply = all {
    not(asked),
    asked' = true,
    wanted' = wanted, inPlace' = inPlace, reportedAt' = reportedAt, creds' = creds,
    secret' = secret, doing' = doing, held' = held, now' = now,
  }

  // The provider stops and starts again.
  action stop = all {
    doing != "idle",
    doing' = "idle", held' = -1,
    wanted' = wanted, asked' = asked, inPlace' = inPlace, reportedAt' = reportedAt,
    creds' = creds, secret' = secret, now' = now,
  }

  action tick = all {
    now < MAXT,
    now' = now + 1,
    wanted' = wanted, asked' = asked, inPlace' = inPlace, reportedAt' = reportedAt,
    creds' = creds, secret' = secret, doing' = doing, held' = held,
  }

  // CredentialPlan: the probe found the secret there, so nothing is made.
  action found = all {
    PROBE, asked, doing == "idle", inPlace == 0, secret != -1,
    inPlace' = wanted,
    reportedAt' = if (CONFLICT_SETS_TIME) now else -1,
    wanted' = wanted, asked' = asked, creds' = creds, secret' = secret,
    doing' = doing, held' = held, now' = now,
  }

  // CredentialPlan: make a storage credential. Google Cloud's clock moves, so no two share a time.
  action make = all {
    asked, doing == "idle", inPlace < wanted, length(creds) < MAXKEYS, now < MAXT,
    not(PROBE and inPlace == 0 and secret != -1),
    creds' = creds.append({ made: now + 1, working: true }),
    // What is done with it is decided here: a service deleted and applied again while it is being
    // made changes what is in place, and not what this pass set out to do.
    now' = now + 1, doing' = if (inPlace == 0) "offer" else "replace", held' = length(creds),
    wanted' = wanted, asked' = asked, inPlace' = inPlace, reportedAt' = reportedAt, secret' = secret,
  }

  // Executor: offer the secret once, or write over what it holds.
  action write = any {
    all {
      doing == "offer",
      if (secret != -1) all { doing' = "refused", secret' = secret }
      else all { doing' = "taken", secret' = held },
      wanted' = wanted, asked' = asked, inPlace' = inPlace, reportedAt' = reportedAt,
      creds' = creds, held' = held, now' = now,
    },
    all {
      doing == "replace",
      doing' = "written", secret' = held,
      wanted' = wanted, asked' = asked, inPlace' = inPlace, reportedAt' = reportedAt,
      creds' = creds, held' = held, now' = now,
    },
  }

  // Executor: the API server refuses to write it, so it is in no secret and is ended. Nothing is said
  // of it but why.
  action unwritten = all {
    doing == "offer" or doing == "replace",
    creds' = creds.replaceAt(held, { made: creds[held].made, working: false }),
    doing' = "idle", held' = -1,
    wanted' = wanted, asked' = asked, inPlace' = inPlace, reportedAt' = reportedAt,
    secret' = secret, now' = now,
  }

  // Executor: the API server wrote it, and the answer was lost or a later try was refused. Nothing is
  // known of it, so nothing is ended and nothing is said.
  action unsaid = all {
    doing == "replace" or (doing == "offer" and secret == -1),
    secret' = held,
    creds' = if (ENDS_UNSAID) creds.replaceAt(held, { made: creds[held].made, working: false }) else creds,
    doing' = "idle", held' = -1,
    wanted' = wanted, asked' = asked, inPlace' = inPlace, reportedAt' = reportedAt, now' = now,
  }

  // Executor: an offer was taken, so every other storage credential is in no secret and is ended.
  action endOthers = all {
    doing == "taken",
    creds' = endedBut(creds, held), doing' = "written",
    wanted' = wanted, asked' = asked, inPlace' = inPlace, reportedAt' = reportedAt,
    secret' = secret, held' = held, now' = now,
  }

  // Executor: the fulfilment, with the time Google Cloud made the storage credential now in place.
  action report = all {
    doing == "written",
    if (asked) all { inPlace' = wanted, reportedAt' = creds[held].made }
    else all { inPlace' = inPlace, reportedAt' = reportedAt },
    doing' = "idle", held' = -1,
    wanted' = wanted, asked' = asked, creds' = creds, secret' = secret, now' = now,
  }

  // Executor: the secret was there, so the storage credential just made is ended at once.
  action refused = all {
    doing == "refused",
    creds' = creds.replaceAt(held, { made: creds[held].made, working: false }),
    if (asked) all { inPlace' = wanted, reportedAt' = if (CONFLICT_SETS_TIME) now else -1 }
    else all { inPlace' = inPlace, reportedAt' = reportedAt },
    doing' = "idle", held' = -1,
    wanted' = wanted, asked' = asked, secret' = secret, now' = now,
  }

  // CredentialPlan: the grace has passed since the report, so every earlier one is ended.
  action endEarlier = all {
    asked, reportedAt >= 0, now >= reportedAt + GRACE,
    creds' = endedBefore(creds, reportedAt),
    wanted' = wanted, asked' = asked, inPlace' = inPlace, reportedAt' = reportedAt,
    secret' = secret, doing' = doing, held' = held, now' = now,
  }

  action step = any {
    raise, delete, apply, stop, tick, found, make, write, unwritten, unsaid, endOthers, report, refused, endEarlier,
  }

  // rotation.feature and bucket-credential.feature: the storage credential in the secret works.
  val secretNeverEnded = secret < 0 or creds[secret].working
}

module asContractReads {
  import credential(PROBE = false, CONFLICT_SETS_TIME = true, ENDS_UNSAID = false, MAXGEN = 3, MAXKEYS = 4, MAXT = 8, GRACE = 2).*
}
module probeWithTime {
  import credential(PROBE = true, CONFLICT_SETS_TIME = true, ENDS_UNSAID = false, MAXGEN = 3, MAXKEYS = 4, MAXT = 8, GRACE = 2).*
}
module asPlanned {
  import credential(PROBE = true, CONFLICT_SETS_TIME = false, ENDS_UNSAID = false, MAXGEN = 3, MAXKEYS = 4, MAXT = 8, GRACE = 2).*
}
module withoutProbe {
  import credential(PROBE = false, CONFLICT_SETS_TIME = false, ENDS_UNSAID = false, MAXGEN = 3, MAXKEYS = 4, MAXT = 8, GRACE = 2).*
}
module endsWhatMayBeWritten {
  import credential(PROBE = true, CONFLICT_SETS_TIME = false, ENDS_UNSAID = true, MAXGEN = 3, MAXKEYS = 4, MAXT = 8, GRACE = 2).*
}
