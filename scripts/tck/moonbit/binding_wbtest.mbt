///|
#derive(FromJson, ToJson)
struct Ir {
  layout : String
  strict_mode : Bool
}

///|
#derive(FromJson)
struct Port {
  port : Int32
}

///|
#derive(FromJson)
struct Server {
  port : Int32
  min_workers : Int32
  max_workers : Int32
}

///|
impl @config.Validate for Server with fn validate(self) {
  let failures = []
  if self.port < 1 || self.port > 65535 {
    failures.push(@config.violation(["port"], "port out of range"))
  }
  if self.min_workers < 1 || self.min_workers > self.max_workers {
    failures.push(
      @config.violation(
        ["min_workers", "max_workers"],
        "inconsistent worker range",
      ),
    )
  }
  failures
}

///|
struct BindingWorld {
  mut snapshot : @config.Config?
}

///|
fn BindingWorld::settings(self : BindingWorld) -> @config.Config raise {
  guard self.snapshot is Some(config) else { fail("expected settings") }
  config
}

///|
fn check_file_int(
  config : @config.Config,
  name : String,
  expected : Int32,
) -> Unit raise {
  let value : Int32 = @config.bind_with(config, name)
  assert_eq(value, expected)
  guard config.origins(@config.KeyPath::parse(name)) is [origin] else {
    fail("one source")
  }
  assert_eq(origin.location, Some("check.toml"))
}

///|
impl @moonspec.World for BindingWorld with fn configure(self, setup) {
  setup.when2("I load typed settings {string} with {string}", (
    file : String,
    mode : String,
  ) => {
    let env : Map[String, String] = match mode {
      "null port" => { "CHECK_SERVER": "{\"port\":null}" }
      "port b" => { "CHECK_SERVER__PORT__B": "2" }
      "port a and b" =>
        { "CHECK_SERVER__PORT__A": "3", "CHECK_SERVER__PORT__B": "2" }
      "maximum four" => { "CHECK_SERVER__MAX_WORKERS": "4" }
      "no override" => Map([])
      _ => fail("unexpected fixture")
    }
    let builder = @config.builder()
      |> @config.format(@toml.format())
      |> @config.file("check.toml")
      |> @config.env(prefix="CHECK", selection=Explicit(env))
    let tree = @config.FileTree::new(complete=true).with_file(
      @config.FileTreePath::parse("check.toml"),
      file.replace_all(old="|", new="\n"),
    )
    guard @config.load(builder, tree) is Done(config) else {
      fail("incomplete snapshot")
    }
    self.snapshot = Some(config)
  })
  setup.then0("the IR settings are tree and false", () => {
    let ir : Ir = @config.bind(self.settings(), "ir")
    assert_true(ir.layout == "tree" && !ir.strict_mode)
  })
  setup.then0("the IR defaults tree and true become tree and false", () => {
    let ir = @config.bind_or(self.settings(), "ir", Ir::{
      layout: "tree",
      strict_mode: true,
    })
    assert_true(ir.layout == "tree" && !ir.strict_mode)
  })
  setup.then1("the port fails decoding from {string}", (expected : String) => {
    let config = self.settings()
    try {
      let port : Port = @config.bind(config, "server")
      ignore(port.port)
    } catch {
      Decode(failure~) => {
        guard failure.at is [at] else { fail("one error") }
        assert_eq(at.path.to_string(), "server.port")
        let origins = match at.blame {
          Set(origins) | Table(origins) => origins
          _ => fail("expected port sources")
        }
        assert_eq(origins.map(o => o.location.unwrap()).join(","), expected)
      }
      other => raise other
    } noraise {
      _ => fail("expected decode failure")
    }
  })
  setup.then0("the port is 8081 and the minimum is 2 from the file", () => {
    check_file_int(self.settings(), "server.port", 8081)
    check_file_int(self.settings(), "server.min_workers", 2)
  })
  setup.then0("the port is absent and the minimum is 2 from the file", () => {
    assert_true(
      self.settings().get(@config.KeyPath::parse("server.port")) is None,
    )
    check_file_int(self.settings(), "server.min_workers", 2)
  })
  setup.then0("the bound shutdown timeout is 90000 milliseconds", () => {
    let value : @lander.TimeLimit = @config.bind_with(
      self.settings(),
      "server.shutdown_timeout",
    )
    assert_eq(value.to_millis(), 90000)
  })
  setup.then0("port and worker validation fails with all three sources", () => {
    let config = self.settings()
    let value : Server = @config.bind(config, "server")
    try @config.validated(value, config, "server") catch {
      Validation(failures~) => {
        guard failures is [port, workers] else {
          fail("expected two violations")
        }
        assert_eq(port.at.map(at => at.path.to_string()), ["server.port"])
        assert_eq(workers.at.map(at => at.path.to_string()), [
          "server.min_workers", "server.max_workers",
        ])
        for at in port.at + workers.at {
          guard at.blame is Set([origin]) else { fail("one source") }
          let expected = if at.path.to_string() == "server.max_workers" {
            "CHECK_SERVER__MAX_WORKERS"
          } else {
            "check.toml"
          }
          assert_eq(origin.location, Some(expected))
        }
      }
      other => raise other
    } noraise {
      _ => fail("expected validation failure")
    }
  })
}

///|
async test "portable binding cases" {
  let result = @moonspec.run(
    () => BindingWorld::{ snapshot: None, },
    @moonspec.RunOptions::RunOptions([
      @moonspec.FeatureSource::File("binding.feature"),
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
