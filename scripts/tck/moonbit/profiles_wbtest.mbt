///|
struct ProfileWorld {
  mut config : @config.Config?
  mut error : @config.ProfileRule?
}

///|
impl @moonspec.World for ProfileWorld with fn configure(self, setup) {
  setup.when2("the Production project uses {string} over {string}", (
    option : String,
    variable : String,
  ) => {
    let selection : @config.ProfileSelection = match option {
      "unspecified" => Unspecified
      "disabled" => Disabled
      "invalid base" => Selected(@config.ProfileNames::parse_csv("metrics"))
      s => Selected(@config.ProfileNames::parse_csv(s))
    }
    let builder = @config.builder()
      |> @config.working_dir("/w")
      |> @config.platform(Linux)
      |> @config.env_vars({
        "CHECK_ENVIRONMENT": "Production",
        "CHECK_PROFILES": variable,
      })
      |> @config.format(@toml.format())
      |> @conventions.add(
        @conventions.app_dirs("check")
        |> @conventions.without(SystemDir)
        |> @conventions.without(UserConfigDir)
        |> @conventions.without(AppHome)
        |> @conventions.boundary("/w")
        |> @conventions.environments()
        |> @conventions.profiles(@profiles.Policy::new()),
        options=@conventions.DiscoveryOptions::new(profiles=selection),
      )
    let base = if option == "invalid base" {
      "profiles.active=42"
    } else {
      "mode='base'\nprofiles.include=['common']\nprofiles.groups.production=['common','metrics']"
    }
    let tree = @config.FileTree::new(complete=true)
      .with_listing(
        @config.FileTreePath::parse("/w"),
        ["check.toml", "check.Production.toml", "check.profile.metrics.toml"].map(name => @config.DirEntry::{
            name,
            kind: File,
          },
        ),
      )
      .with_file(@config.FileTreePath::parse("/w/check.toml"), base)
      .with_file(
        @config.FileTreePath::parse("/w/check.Production.toml"),
        "mode='Production'\nserver.port=8081",
      )
      .with_file(
        @config.FileTreePath::parse("/w/check.profile.metrics.toml"),
        "mode='metrics'",
      )
    try {
      guard @config.load(builder, tree) is Done(config) else {
        fail("incomplete")
      }
      self.config = Some(config)
    } catch {
      @config.Profile(failure~) => self.error = Some(failure.rule())
      e => raise e
    }
  })
  setup.then2("active profiles are {string} and the winner is {string}", (
    names : String,
    winner : String,
  ) => {
    guard self.config is Some(config) else { fail("expected successful load") }
    guard config.profiles() is Resolved(resolution) else {
      fail("expected profiles")
    }
    let expected = if names == "none" {
      @config.ProfileNames::new([])
    } else {
      @config.ProfileNames::parse_csv(names)
    }
    assert_true(resolution.active() == expected)
    for name in expected.names() {
      assert_true(resolution.contains(name))
    }
    assert_eq(@config.get_text(config, "mode"), winner)
    let port : Port = @config.bind(config, "server")
    assert_eq(port.port, 8081)
    let location = if winner == "metrics" {
      "/w/check.profile.metrics.toml"
    } else {
      "/w/check.Production.toml"
    }
    assert_eq(
      config.origins(@config.KeyPath::parse("mode"))[0].location,
      Some(location),
    )
    assert_eq(
      config.origins(@config.KeyPath::parse("server.port"))[0].location,
      Some("/w/check.Production.toml"),
    )
  })
  setup.then1("profile selection fails for {string}", (message : String) => {
    let expected : @config.ProfileRule = match message {
      "empty element" => EmptyElement
      "expected list" => ExpectedList
      _ => fail("unexpected rule")
    }
    assert_true(self.error == Some(expected))
  })
}

///|
async test "portable profile cases" {
  let result = @moonspec.run(
    () => ProfileWorld::{ config: None, error: None, },
    @moonspec.RunOptions::RunOptions([
      @moonspec.FeatureSource::File("profiles.feature"),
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
