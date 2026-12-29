package moonrockz.lander

import java.nio.file.Path
import moonrockz.lander.logging.tck.FileDeliveryContract

/** The rolling file scenarios of the TCK on the JVM file system adapter, in a temporary directory
  * of the process.
  */
class JvmFileDeliveryContractTest extends FileDeliveryContract[Path] with JvmRealFiles
