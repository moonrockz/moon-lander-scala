package moonrockz.lander.openrpc.tck

import moonrockz.lander.openrpc.OpenRpcDriver

class OpenRpcCodecTckTest extends OpenRpcCodecContract:
  override def driver: OpenRpcDriver = OpenRpcDriver.Default

class OpenRpcReferenceTckTest extends OpenRpcReferenceContract:
  override def driver: OpenRpcDriver = OpenRpcDriver.Default

class OpenRpcValidationTckTest extends OpenRpcValidationContract:
  override def driver: OpenRpcDriver = OpenRpcDriver.Default
