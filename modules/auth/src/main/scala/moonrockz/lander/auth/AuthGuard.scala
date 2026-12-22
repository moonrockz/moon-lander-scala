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

  /** Evaluate `provider` at the current Kyo `Clock.now`, then refresh `Clock.now` after
    * verification completes before evaluating `authority.decide`.
    */
  def decideNow[S](
      authority: Authority,
      provider: AccessProvider[S],
      profile: Profile,
      request: Request
  ): Decision < (S & Sync) =
    for
      verifyInstant <- Clock.now
      caller <- provider.verify(profile, EpochSecond.fromInstant(verifyInstant))
      decideInstant <- Clock.now
    yield authority.decide(caller, request, EpochSecond.fromInstant(decideInstant))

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

  /** Verify via `provider` at `Clock.now`, fetch `currentAuthority`, refresh `Clock.now` after both
    * complete so verification or policy loading cannot cross token expiry, observe the `Decision`,
    * enforce, and evaluate `effect` lazily only when `Outcome.Allow`.
    */
  def protectWith[A, S](
      currentAuthority: => Authority < S,
      provider: AccessProvider[S],
      profile: Profile,
      request: Request,
      onDecision: Decision => Unit < S = (_: Decision) => ()
  )(effect: => A < S): A < (S & Sync & Abort[Forbidden]) =
    for
      verifyInstant <- Clock.now
      caller <- provider.verify(profile, EpochSecond.fromInstant(verifyInstant))
      authority <- currentAuthority
      decideInstant <- Clock.now
      decision = authority.decide(caller, request, EpochSecond.fromInstant(decideInstant))
      _ <- onDecision(decision)
      _ <- decision.enforce
      out <- effect
    yield out

  /** Guard one emitted item in a long-lived stream by fetching `currentAuthority` and reading
    * `Clock.now` after authority resolution before lazily running `emitItem`.
    */
  def streamStep[A, S](
      currentAuthority: => Authority < S,
      caller: Verification[Access],
      request: Request,
      onDecision: Decision => Unit < S = (_: Decision) => ()
  )(emitItem: => A < S): A < (S & Sync & Abort[Forbidden]) =
    for
      authority <- currentAuthority
      decideInstant <- Clock.now
      decision = authority.decide(caller, request, EpochSecond.fromInstant(decideInstant))
      _ <- onDecision(decision)
      _ <- decision.enforce
      item <- emitItem
    yield item
end AuthGuard
