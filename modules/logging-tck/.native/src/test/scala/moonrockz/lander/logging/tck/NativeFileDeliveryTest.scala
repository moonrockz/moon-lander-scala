package moonrockz.lander.logging.tck

import moonrockz.lander.logging.LogDirectory

/** The rolling file scenarios of the TCK on the Scala Native file system adapter, in a temporary
  * directory of the process.
  */
class NativeFileDeliveryTest extends FileDeliveryContract[LogDirectory] with NativeRealFiles
