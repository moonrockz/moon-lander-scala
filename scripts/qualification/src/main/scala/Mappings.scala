package moonrockz.qualification

object Mappings:
  import Target.*
  private val gaps = Map(
    "configuration-core" -> Gap(
      "Mixed-format precedence and parser differences remain open",
      "Compare YAML and JSON scalar and array replacement"
    ),
    "configuration-binding" -> Gap(
      "No complete decoder matrix",
      "Exercise defaults, unknown keys and multiple invalid members"
    ),
    "configuration-conventions" -> Gap(
      "Limited project layouts",
      "Add member inheritance and conflicting candidate fixtures"
    ),
    "configuration-profiles" -> Gap(
      "Group and layered control combinations remain open",
      "Exercise cyclic groups and supplemental bases"
    ),
    "browser-configuration" -> Gap(
      "Incomplete adapter and failure matrix",
      "Compare manifest limits, denial and cancellation with replay"
    ),
    "logging" -> Gap(
      "Incomplete event and filtering matrix",
      "Exercise live filters and malformed templates"
    ),
    "logging-configuration" -> Gap(
      "Limited declarative settings",
      "Check invalid sink limits and source blame"
    ),
    "logging-sinks" -> Gap(
      "Incomplete sink and overload matrix",
      "Add file rotation and full queue scenarios"
    ),
    "browser-console-logging" -> Gap(
      "Only selected Scala.js console scenarios exercised",
      "Compare optional metadata and failure behavior by engine"
    ),
    "object-json-properties" -> Gap(
      "Only selected named JSON payloads exercised",
      "Exercise nested duplicates and context collisions in rolling files"
    )
  )
  val controls = "R22/R23 disabled selection strips controls and active overlays fail"
  val replay = "R58 replay fixed document observations independently of any parser"
  val overlay = "R22/R23 page overlay control rejection and disabled retry"
  val console = "R59–62 Console direct and queued calls preserve exact text and metadata"
  val repair = List("repair-direct", "repair-queued")
  private val portableCases = Map(
    Identity("configuration-core", "Ordered typed sources") -> List(
      "R19 Merge layers, retain winners and replace a section"
    ),
    Identity("configuration-binding", "Exact decoding from the value tree") -> List(
      "R10 Direct integers keep exact signed boundaries and booleans"
    ),
    Identity("configuration-conventions", "Layered profile order") -> List(
      "R21 and R25 Resume only matching requests, preserving selection and missing markers"
    ),
    Identity("configuration-profiles", "Explicit disable suppresses every profile") -> List(
      controls
    ),
    Identity("configuration-profiles", "Controls cannot activate from later layers") -> List(
      controls
    ),
    Identity("browser-configuration", "Explicit browser run inputs") -> List(replay),
    Identity("logging", "Minimum level filter") -> List(
      "R30 live routing, lazy encoding and isolated scopes"
    ),
    Identity("logging-configuration", "Portable declarative logging binding") -> List(
      "R31 strict nested binding"
    ),
    Identity("logging-sinks", "Explicit drain and close") -> List(
      "R32 and R34 delivery/routes per output, isolates faults and closes exactly once",
      "R32 and R34 delivery/drain covers the accepted prefix while newer work is blocked",
      "R32 and R34 delivery/bounds close at the virtual deadline"
    ),
    Identity("logging", "Structured log events") -> List(
      "R61 preserve duplicate history beside special user fields"
    ),
    Identity("object-json-properties", "Last value and complete duplicate history") -> List(
      "R33 duplicate properties and terminal escapes"
    ),
    Identity("object-json-properties", "Preserve JSON values") -> List(
      "R33 nested characters and nonfinite numbers remain a single JSON line in both schemas"
    )
  )
  private val pageCases = Map(
    Identity("configuration-profiles", "Explicit disable suppresses every profile") -> List(
      overlay
    ),
    Identity("configuration-profiles", "Controls cannot activate from later layers") -> List(
      overlay
    ),
    Identity("configuration-binding", "Bind a section to a typed value") -> repair,
    Identity("configuration-binding", "Error text does not show configured values") -> repair,
    Identity("browser-configuration", "Browser execution without Node dependencies") -> repair,
    Identity(
      "browser-configuration",
      "Browser failures retain type and source information"
    ) -> repair,
    Identity(
      "browser-configuration",
      "Hosted configuration uses an authoritative manifest"
    ) -> repair,
    Identity("logging", "Minimum level filter") -> List(console),
    Identity("logging", "Structured log events") -> List(console),
    Identity("logging-sinks", "Explicit drain and close") -> List(console, "repair-queued"),
    Identity("browser-console-logging", "Level-mapped DevTools console output") -> List(console),
    Identity("browser-console-logging", "Structured metadata payload") -> List(console),
    Identity(
      "browser-console-logging",
      "Direct synchronous logger and session integration"
    ) -> List(console),
    Identity(
      "browser-console-logging",
      "Real-browser verification across Chromium, Firefox, and WebKit"
    ) -> List(console)
  )
  def plans(rows: List[Requirement]): List[Plan] =
    val ids = rows.map(_.id).toSet
    val unknown = (portableCases.keySet ++ pageCases.keySet) -- ids
    require(unknown.isEmpty, s"Unknown mappings: $unknown")
    for row <- rows; target <- Target.values.toList yield
      val id = row.id
      val page = pages.contains(target)
      val keys = (if page then pageCases else portableCases).get(id)
      val claim =
        if id == Identity(
            "browser-console-logging",
            "Scalar wasm-gc host import contract and JS helper"
          )
        then Claim.Excluded("Scala.js has no MoonBit wasm-gc import ABI")
        else if !page && id.capability.startsWith("browser-") && keys.isEmpty then
          Claim.Excluded(
            "Browser adapter requires a page. Portable tests exercise typed replay separately"
          )
        else
          val gap = if keys.contains(List(replay)) then
            Gap(
              "Typed documents only, no TOML parsing",
              "Compare the same inputs with a native parser when available"
            )
          else gaps(id.capability)
          keys.fold[Claim](Claim.Unverified(gap))(Claim.Partial(_, gap))
      Plan(id, target, claim)
    end for
  end plans
end Mappings
