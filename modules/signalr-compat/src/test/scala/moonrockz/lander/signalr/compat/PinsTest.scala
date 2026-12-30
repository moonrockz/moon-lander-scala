package moonrockz.lander.signalr.compat

import kyo.test.*

/** The SDK of the fixtures and the SDK that mise installs stay the same (`R150`). */
class PinsTest extends Test[Any]:
  private def sdk(text: String): SdkVersion = SdkVersion.parse(text).getOrElse(sys.error(text))

  private def globalJson(version: String): GlobalJson =
    GlobalJson(s"""{
                  |  "sdk": {
                  |    "version": "$version",
                  |    "rollForward": "disable"
                  |  }
                  |}""".stripMargin)

  private def mise(line: String): MiseConfig =
    MiseConfig(s"""[tools]
                  |node = "24.14.1"
                  |# dotnet = ["9.0.100"]
                  |$line
                  |bun = "1.4.5"
                  |""".stripMargin)

  "R150 an SDK version has three numeric parts and at most one pre-release label" in {
    assert(SdkVersion.parse("11.0.101").map(_.text) == Some("11.0.101"))
    assert(SdkVersion.parse("11.0.100-rc.1.26507.3").isDefined)
    assert(SdkVersion.parse("11.0").isEmpty)
    assert(SdkVersion.parse("11.0.101 ").isEmpty)
    assert(SdkVersion.parse("latest").isEmpty)
    assert(SdkVersion.parse("").isEmpty)
  }

  "R150 the same SDK in global.json and as the first mise pin passes, and the check gives that SDK" in {
    assert(
      Pins.check(globalJson("11.0.101"), mise("""dotnet = ["11.0.101", "10.0.405"]""")) == Right(
        sdk("11.0.101")
      )
    )
    assert(
      Pins.check(globalJson("11.0.101"), mise("""dotnet = "11.0.101"""")) == Right(sdk("11.0.101"))
    )
  }

  "R150 another SDK in global.json than the first mise pin fails, and the text names both versions" in {
    val drift = Pins.check(globalJson("11.0.102"), mise("""dotnet = ["11.0.101", "10.0.405"]"""))
    assert(drift == Left(PinFault.Drift(sdk("11.0.102"), sdk("11.0.101"))))
    val text = drift.fold(_.text, _ => "")
    assert(text.contains("11.0.102") && text.contains("11.0.101"))
    assert(text.contains(Pins.GlobalJsonPath) && text.contains(Pins.MiseConfigPath))
    // The second pin builds nothing: `dotnet` resolves to the first one.
    assert(
      Pins.check(globalJson("10.0.405"), mise("""dotnet = ["11.0.101", "10.0.405"]""")) ==
        Left(PinFault.Drift(sdk("10.0.405"), sdk("11.0.101")))
    )
  }

  "R150 a file with no version that can be read fails, and a pin in a comment is no pin" in {
    assert(
      Pins.check(GlobalJson("{}"), mise("""dotnet = ["11.0.101"]""")) == Left(
        PinFault.NoGlobalJsonSdk
      )
    )
    assert(
      Pins.check(globalJson("eleven"), mise("""dotnet = ["11.0.101"]""")) == Left(
        PinFault.NoGlobalJsonSdk
      )
    )
    assert(
      Pins.check(
        GlobalJson("""{"msbuild-sdks": {"version": "11.0.101"}}"""),
        mise("""dotnet = ["11.0.101"]""")
      ) ==
        Left(PinFault.NoGlobalJsonSdk)
    )
    assert(Pins.check(globalJson("11.0.101"), mise("")) == Left(PinFault.NoMisePin))
    assert(
      Pins.check(globalJson("11.0.101"), mise("""dotnet = ["latest"]""")) == Left(
        PinFault.NoMisePin
      )
    )
  }

  "R150 the Playwright of the peers and of the browser tests is one exact version, or the fault names both" in {
    def peers(version: String) = PackageJson(s"""{"dependencies": {"playwright": "$version"}}""")
    def tests(version: String) =
      PackageJson(s"""{"devDependencies": {"@playwright/test": "$version", "esbuild": "0.28.2"}}""")
    assert(Pins.browser(peers("1.66.0"), tests("1.66.0")).map(_.text) == Right("1.66.0"))
    val drift = Pins.browser(peers("1.66.0"), tests("1.67.1"))
    assert(drift.left.map(_.text).left.exists(t => t.contains("1.66.0") && t.contains("1.67.1")))
    assert(drift.left.map(_.text).left.exists(_.contains(Pins.BrowserTestsPackagePath)))
    // A range is no pin, and a file with no Playwright names none.
    assert(
      Pins.browser(peers("^1.66.0"), tests("1.66.0")) == Left(
        PinFault.NoPlaywrightPin(Pins.PeersPackagePath)
      )
    )
    assert(
      Pins.browser(peers("1.66.0"), PackageJson("{}")) ==
        Left(PinFault.NoPlaywrightPin(Pins.BrowserTestsPackagePath))
    )
  }
end PinsTest
