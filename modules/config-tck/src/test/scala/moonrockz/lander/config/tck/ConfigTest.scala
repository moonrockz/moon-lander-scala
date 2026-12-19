package moonrockz.lander.config.tck

import moonrockz.lander.config.Config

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
