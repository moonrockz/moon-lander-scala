package moonrockz.lander.logging.tck

import java.nio.file.Path

/** The rolling file scenarios of the TCK on the JVM file system adapter, in a temporary directory
  * of the process.
  */
class JvmFileDeliveryContractTest extends FileDeliveryContract[Path] with JvmRealFiles
