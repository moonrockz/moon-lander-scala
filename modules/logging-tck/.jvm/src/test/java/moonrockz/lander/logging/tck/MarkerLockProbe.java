package moonrockz.lander.logging.tck;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Check the operating system lock from a process outside the writer's JVM. */
public final class MarkerLockProbe {
    private MarkerLockProbe() {}

    /** Print whether this process can lock the existing marker. */
    public static void main(String[] args) throws IOException {
        try (var channel = FileChannel.open(Path.of(args[0]), StandardOpenOption.WRITE);
             var lock = channel.tryLock()) {
            System.out.println(lock == null ? "held" : "free");
        }
    }
}
