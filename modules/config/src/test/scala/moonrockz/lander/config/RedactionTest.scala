package moonrockz.lander.config

import kyo.Result
import kyo.test.*

class RedactionTest extends Test[Any]:
  private def key(s: String) = KeyPath.parse(s).getOrElse(sys.error("key"))

  "R81 Redact sensitive keys across ConfigNode, nested tables, and sequences without mutation" in {
    val loaded = MixedConfig
      .load(
        Vector(
          RawLayer(
            "app.yaml",
            """registry:
              |  password: hunter2
              |  username: alice
              |client-secret: s3cr3t
              |apiKey: k123
              |targets:
              |  - name: eu
              |    api_key: supersecret
              |    authors: team
              |toolchain:
              |  NPM_TOKEN: tok
              |""".stripMargin
          )
        )
      )
      .getOrElse(fail("load"))

    val redacted = loaded.redacted()
    redacted match
      case Value.Table(root) =>
        assert(
          root("registry") == Value.Table(
            Map("password" -> Value.Text("<redacted>"), "username" -> Value.Text("alice"))
          )
        )
        assert(root("client-secret") == Value.Text("<redacted>"))
        assert(root("apiKey") == Value.Text("<redacted>"))
        assert(
          root("targets") == Value.Elements(
            Vector(
              Value.Table(
                Map(
                  "name" -> Value.Text("eu"),
                  "api_key" -> Value.Text("<redacted>"),
                  "authors" -> Value.Text("team")
                )
              )
            )
          )
        )
        assert(root("toolchain") == Value.Table(Map("NPM_TOKEN" -> Value.Text("<redacted>"))))
      case other => fail(s"expected table, got $other")
    end match

    // Original ConfigNode remains unmutated
    assert(loaded.section(key("registry.password")).get.value == Value.Text("hunter2"))

    // Custom RedactionPolicy validates fragments, normalizes case/hyphens, and supports value equality
    assert(RedactionPolicy.create(Vector("")).isFailure)
    assert(RedactionPolicy.create(Vector("   ")).isFailure)
    assert(RedactionPolicy.create(Vector("token")) == RedactionPolicy.create(Vector("TOKEN")))
    val custom = RedactionPolicy.create(Vector("X-CUSTOM-KEY")).getOrElse(fail("policy"))
    val customRedacted = Redaction.redactConfigValue(
      ConfigValue.Record(
        Map(
          "x_custom_key" -> ConfigValue.Text("val"),
          "safe" -> ConfigValue.Sequence(
            Vector(ConfigValue.Record(Map("x-custom-key" -> ConfigValue.Whole(7))))
          )
        )
      ),
      custom
    )
    assert(
      customRedacted == ConfigValue.Record(
        Map(
          "x_custom_key" -> ConfigValue.Text("<redacted>"),
          "safe" -> ConfigValue.Sequence(
            Vector(ConfigValue.Record(Map("x-custom-key" -> ConfigValue.Text("<redacted>"))))
          )
        )
      )
    )
  }

  "R81 Secret references isolate atomically, validate payloads, and respect nested tables" in {
    // Atomic replacement: {file: ...} replaces {env: ...} without merging
    val replaced = MixedConfig
      .load(
        Vector(
          RawLayer("base.yaml", "credentials:\n  key:\n    env: FIRST\n"),
          RawLayer("top.toml", "[credentials]\nkey = { file = \"secret.txt\" }\n")
        )
      )
      .getOrElse(fail("secret replace"))
    val cred = replaced.section(key("credentials.key")).getOrElse(fail("cred"))
    assert(cred.value == Value.Secret(SecretRef.file("secret.txt").getOrElse(fail("ref"))))
    assert(cred.sources == Vector(Origin.File("top.toml")))
    assert(cred.fields.isEmpty)

    // SecretRef smart constructors reject invalid empty values
    assert(SecretRef.env("").isFailure)
    assert(SecretRef.file("").isFailure)
    assert(SecretRef.command(Vector.empty).isFailure)
    assert(SecretRef.command(Vector("")).isFailure)
    assert(SecretRef.keyring("", "acct").isFailure)
    assert(SecretRef.keyring("svc", "").isFailure)

    // Command and Keyring secret references
    val allKinds = MixedConfig
      .load(
        Vector(
          RawLayer(
            "secrets.yaml",
            """cmd:
              |  command: [op, read, vault/key]
              |ring:
              |  keyring:
              |    service: svc
              |    account: acct
              |list:
              |  - env: ITEM_TOKEN
              |""".stripMargin
          )
        )
      )
      .getOrElse(fail("all kinds"))
    assert(
      allKinds.section(key("cmd")).get.value == Value.Secret(
        SecretRef.command(Vector("op", "read", "vault/key")).getOrElse(fail("cmd"))
      )
    )
    assert(
      allKinds.section(key("ring")).get.value == Value.Secret(
        SecretRef.keyring("svc", "acct").getOrElse(fail("ring"))
      )
    )
    assert(
      allKinds.section(key("list")).get.value == Value.Elements(
        Vector(Value.Secret(SecretRef.env("ITEM_TOKEN").getOrElse(fail("env"))))
      )
    )

    // Invalid payloads fail with value-free InvalidSecret (including {env: null} and quoted paths)
    val badCmd = MixedConfig.load(
      Vector(RawLayer("bad.toml", "registry.token = { command = 5 }\n"))
    )
    assert(
      badCmd == Result.fail(
        ConfigError.InvalidSecret(DecodePath.fromKeyPath(key("registry.token")), "bad.toml")
      )
    )
    val badNull = MixedConfig.load(
      Vector(RawLayer("bad.yaml", "credentials:\n  key:\n    env: null\n"))
    )
    assert(
      badNull == Result.fail(
        ConfigError.InvalidSecret(DecodePath.fromKeyPath(key("credentials.key")), "bad.yaml")
      )
    )
    val badQuoted = MixedConfig.load(
      Vector(RawLayer("q.toml", "[\"us.east\"]\ntoken = { env = \"\" }\n"))
    )
    assert(
      badQuoted == Result.fail(
        ConfigError.InvalidSecret(DecodePath.field("us.east").field("token"), "q.toml")
      )
    )

    // Two-key table with one null does NOT collapse into a SecretRef
    val twoKeys = MixedConfig
      .load(Vector(RawLayer("app.yaml", "service:\n  env: prod\n  debug: null\n")))
      .getOrElse(fail("two keys"))
    assert(twoKeys.section(key("service.env")).get.value == Value.Text("prod"))

    // Ordinary nested single-key tables like [logging.file] or runner.env stay regular tables
    val nestedOrdinary = MixedConfig
      .load(
        Vector(
          RawLayer(
            "app.toml",
            "[logging.file]\ndirectory = \"/var/log\"\n[runner.env]\nLOG_LEVEL = \"debug\"\n"
          )
        )
      )
      .getOrElse(fail("nested ordinary"))
    assert(
      nestedOrdinary.section(key("logging.file.directory")).get.value == Value.Text("/var/log")
    )
    assert(nestedOrdinary.section(key("runner.env.LOG_LEVEL")).get.value == Value.Text("debug"))

    // Root-level {file: "data.txt"} stays ordinary field, and SecretSyntax.None disables detection
    val rootFile = MixedConfig
      .load(Vector(RawLayer("root.yaml", "file: data.txt\n")))
      .getOrElse(fail("root file"))
    assert(rootFile.section(key("file")).get.value == Value.Text("data.txt"))

    val disabled = MixedConfig
      .load(
        Vector(RawLayer("app.yaml", "app:\n  env: prod\n")),
        options = MergeOptions(secretSyntax = SecretSyntax.None)
      )
      .getOrElse(fail("disabled"))
    assert(disabled.section(key("app.env")).get.value == Value.Text("prod"))
  }

  "UnicodeCase preserves non-ASCII and contextual Unicode secret redaction and environment key folding" in {
    val policy = RedactionPolicy
      .create(Vector("Schlüssel", "Clé", "clé", "κωδικός"))
      .getOrElse(fail("non-ASCII policy"))
    assert(policy.fragments == Vector("schlüssel", "clé", "κωδικός"))
    assert(policy.isSensitive("API_SCHLÜSSEL"))
    assert(policy.isSensitive("api-clé"))
    assert(policy.isSensitive("ΚΩΔΙΚΌΣ"))
    val envLayers = Environment
      .layers(
        "ACME",
        Map("ACME_CAFÉ" -> "espresso", "ACME_ΚΩΔΙΚΌΣ" -> "top-secret", "ß_PORT" -> "9999")
      )
      .getOrElse(fail("env layers"))
    assert(envLayers.size == 2)
    val merged = envLayers.collect { case (_, Value.Table(m)) => m }.reduce(_ ++ _)
    assert(merged == Map("café" -> Value.Text("espresso"), "κωδικός" -> Value.Text("top-secret")))
  }
end RedactionTest
