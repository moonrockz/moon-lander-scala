package moonrockz.lander.config.tck

import moonrockz.lander.config.{Config, Formats}

class ConfigTest extends ConfigContract:
  def provider = Config

class TypedTest extends TypedContract:
  def provider = Config

class CodecTest extends CodecContract:
  def provider = Config

class DiscoveryTest extends DiscoveryContract:
  def provider = moonrockz.lander.config.Discovery

class SnapshotTest extends SnapshotContract:
  def fresh = moonrockz.lander.config.Snapshot.empty(moonrockz.lander.config.Budgets.standard)

class MixedFormatTckTest extends MixedFormatContract:
  def registry = Formats.standard

class NestedBindingTckTest extends NestedBindingContract:
  def registry = Formats.standard

class FormatLayersTckTest extends FormatLayersContract:
  def registry = Formats.standard

class BrowserReplayTest extends kyo.test.Test[Any]:
  "R58 replay fixed document observations independently of any parser" in
    assert(
      moonrockz.lander.cases.BrowserCases.verify(None) == Vector(
        "hosted-override",
        "local-user",
        "ambiguous",
        "selected-profile",
        "invalid-input",
        "environment"
      )
    )
