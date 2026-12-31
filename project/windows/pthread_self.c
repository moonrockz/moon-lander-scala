// Kyo RC7 ThreadUserTime calls pthread_self when mounting a worker and probing
// timer resolution, even on Windows. It only queries CPU time on Linux/macOS.
// Scala Native declares this symbol as returning USize. A Windows thread ID
// identifies a live thread across threads, unlike the GetCurrentThread pseudo-handle.
// Remove this library when Kyo drops its Windows dependency on pthread_self.
#include <stdint.h>
#include <windows.h>

uintptr_t pthread_self(void) {
    return GetCurrentThreadId();
}
