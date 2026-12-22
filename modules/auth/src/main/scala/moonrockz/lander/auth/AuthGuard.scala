package moonrockz.lander.auth

import kyo.{<, Abort, Clock, Sync}

/** Kyo boundary helpers for reusing one `Authority` across commands, mediators, actors, and
  * streams.
  *
  * Protected effects are accepted by-name (`=> A < S`) and evaluated strictly inside `.map` after
  * `Decision.enforce`, guaranteeing zero protected effects on `Deny` or `Indeterminate`.
  */
object AuthGuard:

  /** Verify caller evidence against `profile` at `now`, then evaluate `authority.decide`.
    *
    * Always invokes `provider.verify` before inspecting `authority` so `MissingCredential`,
    * `RejectedCredential`, and `ProviderUnavailable` preserve exact `Authority.decide` precedence
    * over `NoPolicy` and `AuthorityUnavailable`.
    */
  def decide[S](
      authority: Authority,
      provider: AccessProvider[S],
      profile: Profile,
      request: Request,
      now: EpochSecond
  ): Decision < S =
    provider.verify(profile, now).map(caller => authority.decide(caller, request, now))

  /** Evaluate `provider` and `authority` at the current Kyo `Clock.now` instant. */
  def decideNow[S](
      authority: Authority,
      provider: AccessProvider[S],
      profile: Profile,
      request: Request
  ): Decision < (S & Sync) =
    Clock.now.map(instant =>
      decide(authority, provider, profile, request, EpochSecond.fromInstant(instant))
    )

  /** Enforce `authority.decide(caller, request, now)`, optionally observing the `Decision` for
    * audit logging, and invoke `effect` lazily only when `Outcome.Allow`.
    */
  def protect[A, S](
      authority: Authority,
      caller: Verification[Access],
      request: Request,
      now: EpochSecond,
      onDecision: Decision => Unit < S = (_: Decision) => ()
  )(effect: => A < S): A < (S & Abort[Forbidden]) =
    val decision = authority.decide(caller, request, now)
    onDecision(decision).map { _ =>
      decision.enforce.map(_ => effect)
    }

  /** Fetch current Kyo `Clock.now`, verify via `provider`, fetch `currentAuthority`, observe the
    * `Decision`, enforce, and evaluate `effect` lazily only when `Outcome.Allow`.
    */
  def protectWith[A, S](
      currentAuthority: => Authority < S,
      provider: AccessProvider[S],
      profile: Profile,
      request: Request,
      onDecision: Decision => Unit < S = (_: Decision) => ()
  )(effect: => A < S): A < (S & Sync & Abort[Forbidden]) =
    for
      instant <- Clock.now
      now = EpochSecond.fromInstant(instant)
      caller <- provider.verify(profile, now)
      authority <- currentAuthority
      decision = authority.decide(caller, request, now)
      _ <- onDecision(decision)
      _ <- decision.enforce
      out <- effect
    yield out

  /** Guard one emitted item in a long-lived stream by re-reading both `Clock.now` and
    * `currentAuthority` before lazily running `emitItem`.
    */
  def streamStep[A, S](
      currentAuthority: => Authority < S,
      caller: Verification[Access],
      request: Request,
      onDecision: Decision => Unit < S = (_: Decision) => ()
  )(emitItem: => A < S): A < (S & Sync & Abort[Forbidden]) =
    for
      instant <- Clock.now
      now = EpochSecond.fromInstant(instant)
      authority <- currentAuthority
      decision = authority.decide(caller, request, now)
      _ <- onDecision(decision)
      _ <- decision.enforce
      item <- emitItem
    yield item
end AuthGuard
