package moonrockz.lander.logging.tck

import moonrockz.lander.logging.LogDirectory

/** The rolling file scenarios of the TCK on the Node.js file system adapter, in a temporary
  * directory of the process.
  */
class NodeFileDeliveryTest extends FileDeliveryContract[LogDirectory] with NodeRealFiles
