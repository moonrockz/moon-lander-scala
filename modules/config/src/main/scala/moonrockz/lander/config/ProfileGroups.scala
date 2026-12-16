package moonrockz.lander.config

import kyo.Result

private object ProfileGroups:
  private type Depths = Map[ProfileName, Int]
  final private case class Expansion(
      reverse: Vector[ProfileName],
      reasons: Map[ProfileName, Reason]
  )

  def expand(
      policy: ProfilePolicy,
      base: Controls,
      file: String,
      selector: Selector,
      roots: Vector[ProfileName]
  ): Result[ConfigError, ProfileResolution] =
    val groups = policy.groups ++ base.groups
    def source(name: ProfileName) = if base.groups.contains(name) then file else "policy"
    def depth(
        name: ProfileName,
        path: Vector[ProfileName],
        known: Depths
    ): Result[ConfigError, Depths] =
      if known.contains(name) || !groups.contains(name) then Result.succeed(known)
      else if path.contains(name) then
        Result.fail(ConfigError.Cycle(source(path.last), path.dropWhile(_ != name) :+ name))
      else
        val children = groups(name)
        if children.size > 64 then
          Result.fail(
            ConfigError.Limit(source(name), "profiles.groups." + name.value, 64, children.size)
          )
        else
          children
            .foldLeft[Result[ConfigError, Depths]](Result.succeed(known)) { (acc, child) =>
              acc.flatMap(depth(child, path :+ name, _))
            }
            .flatMap { depths =>
              val levels =
                children.foldLeft(0)((max, child) => max.max(depths.getOrElse(child, 0))) + 1
              if levels > 32 then
                Result.fail(
                  ConfigError
                    .Limit(source(name), "profiles.groups." + name.value + ".depth", 32, levels)
                )
              else Result.succeed(depths.updated(name, levels))
            }
        end if

    // Reverse preorder keeps the final occurrence. A consumed subtree cannot contribute again.
    def visit(acc: Expansion, name: ProfileName, reason: Reason): Expansion =
      if acc.reasons.contains(name) then acc
      else
        val children = groups.getOrElse(name, Vector.empty)
        val done = children.reverseIterator.foldLeft(acc)((s, child) =>
          visit(s, child, Reason.Member(name, source(name)))
        )
        Expansion(done.reverse :+ name, done.reasons.updated(name, reason))

    if groups.size > 64 then
      Result.fail(
        ConfigError
          .Limit(if base.groups.isEmpty then "policy" else file, "profiles.groups", 64, groups.size)
      )
    else
      groups.keys.toVector
        .sortBy(_.value)
        .foldLeft[Result[ConfigError, Depths]](Result.succeed(Map.empty)) { (acc, name) =>
          acc.flatMap(depth(name, Vector.empty, _))
        }
        .flatMap { _ =>
          def add(acc: Expansion, names: Vector[ProfileName], reason: Reason) =
            names.reverseIterator.foldLeft(acc)((s, name) => visit(s, name, reason))
          val selected = add(Expansion(Vector.empty, Map.empty), roots, Reason.Root(selector))
          val included = add(selected, base.include, Reason.Include(file))
          val result = add(included, policy.include, Reason.Include("policy"))
          val active = result.reverse.reverse
          if active.size > 128 then
            // Blame the edge that supplied the first name over the limit after deduplication.
            val origin = result.reasons(active(128)) match
              case Reason.Include(from) => from
              case Reason.Member(_, from) => from
              case Reason.Root(s) => s.source
            Result.fail(ConfigError.Limit(origin, "profiles.active", 128, active.size))
          else Result.succeed(new ProfileResolution(selector, roots, active, result.reasons))
        }
    end if
  end expand
end ProfileGroups
