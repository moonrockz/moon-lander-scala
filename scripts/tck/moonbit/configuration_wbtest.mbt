///|
struct ConfigWorld {
  mut config : @config.Config?
  mut missing : String?
}

///|
fn ConfigWorld::load(
  self : ConfigWorld,
  path~ : String = "",
  env~ : Map[String, String] = Map([]),
  missing~ : Bool = false,
) -> Unit raise {
  let base = @config.builder()
    |> @config.format(@toml.format())
    |> @config.defaults({ "greeting": { "name": "world", "title": "Dr" } })
  let tree = @config.FileTree::new(complete=true)
  let builder = if path == "" { base } else { @config.file(base, path) }
  let files = if path == "" || missing {
    tree
  } else {
    tree.with_file(
      @config.FileTreePath::parse(path),
      "[greeting]\nname = \"Grace\"",
    )
  }
  let selected = @config.env(builder, prefix="HELLO", selection=Explicit(env))
  try @config.load(selected, files) catch {
    FileNotFound(path~) => self.missing = Some(path)
    other => raise other
  } noraise {
    Done(config) => self.config = Some(config)
    Need(_) => fail("incomplete snapshot")
  }
}

///|
fn ConfigWorld::check(
  self : ConfigWorld,
  key : String,
  text : String,
  source : String,
) -> Unit raise {
  guard self.config is Some(config) else { fail("expected configuration") }
  let path = @config.KeyPath::parse(key)
  assert_true(config.get(path) == Some(@config.string(text)))
  guard config.origins(path) is [origin] else { fail("expected one origin") }
  match origin.kind {
    Defaults => assert_eq(source, "defaults")
    File(_) => {
      assert_eq(source, "hello.toml")
      assert_true(origin.location == Some(source))
    }
    Environment => assert_true(origin.location == Some(source))
    _ => fail("unexpected source kind")
  }
}

///|
impl @moonspec.World for ConfigWorld with fn configure(self, setup) {
  setup.when0("I resolve the default greeting", () => self.load())
  setup.when0("I resolve the project greeting", () => {
    self.load(path="hello.toml")
  })
  setup.when1("I override the selected greeting with {string}", (text : String) => {
    self.load(path="other.toml", env={ "HELLO_GREETING__NAME": text })
  })
  setup.when0("I select a missing greeting file", () => {
    self.load(path="other.toml", missing=true)
  })
  setup.when1("I merge greeting variables in {string} order", (order : String) => {
    let env : Map[String, String] = Map([])
    let parent = "{\"name\":\"Grace\"}"
    if order == "parent-first" {
      env["HELLO_GREETING"] = parent
    }
    env["HELLO_GREETING__NAME"] = "Ada"
    env["HELLO_GREETING__TITLE"] = "Dr"
    if order == "parent-last" {
      env["HELLO_GREETING"] = parent
    }
    self.load(env~)
  })
  setup.when0("I replace the greeting with a scalar", () => {
    self.load(env={ "HELLO_GREETING__NAME": "Ada", "HELLO_GREETING": "plain" })
  })
  setup.then2("the chosen name is {string} from {string}", (
    text : String,
    source : String,
  ) => self.check("greeting.name", text, source))
  setup.then2("the chosen title is {string} from {string}", (
    text : String,
    source : String,
  ) => self.check("greeting.title", text, source))
  setup.then1("configuration fails with missing file {string}", (path : String) => {
    assert_true(self.missing == Some(path))
  })
  setup.then0("the chosen name is an array", () => {
    guard self.config is Some(config) else { fail("expected configuration") }
    assert_true(
      config.get(@config.KeyPath::parse("greeting.name")) ==
      Some(@config.list([])),
    )
  })
  setup.then0("the configured name is absent", () => {
    guard self.config is Some(config) else { fail("expected configuration") }
    assert_true(config.get(@config.KeyPath::parse("greeting.name")) is None)
  })
}

///|
async test "portable configuration cases" {
  let result = @moonspec.run(
    () => ConfigWorld::{ config: None, missing: None, },
    @moonspec.RunOptions::RunOptions([
      @moonspec.FeatureSource::File("configuration.feature"),
    ]),
  )
  assert_eq(result.parse_errors.length(), 0)
  assert_true(result.summary.total_scenarios > 0)
  for feature in result.features {
    for scenario in feature.scenarios {
      assert_true(scenario.tags.contains("@tck"))
      let ids = scenario.tags.filter(tag => tag.has_prefix("@case."))
      assert_eq(ids.length(), 1)
      guard scenario.status is Passed else {
        fail("\{ids[0]} failed: \{scenario.scenario_name}")
      }
      println(ids[0])
    }
  }
}
