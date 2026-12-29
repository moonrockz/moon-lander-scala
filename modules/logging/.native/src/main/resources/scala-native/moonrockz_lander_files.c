// The parts of POSIX that the file system adapter of moon-lander-logging needs and that the
// bindings of Scala Native do not give: the open flag O_NOFOLLOW, whose number is another one on
// each processor family, the lock of flock(2), and the name of the next entry of a directory.
#if defined(__unix__) || defined(__unix) || defined(unix) ||                   \
    (defined(__APPLE__) && defined(__MACH__))
// A strict C mode hides O_NOFOLLOW and flock. These names ask each C library for them.
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#ifndef _DARWIN_C_SOURCE
#define _DARWIN_C_SOURCE
#endif
#ifndef __BSD_VISIBLE
#define __BSD_VISIBLE 1
#endif
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <stddef.h>
#include <sys/file.h>

int moonrockz_lander_o_nofollow(void) { return O_NOFOLLOW; }

// 0 when the open file of `descriptor` has the exclusive lock now, -1 when another open file has
// the lock, and the error number otherwise. The call does not wait.
int moonrockz_lander_lock(int descriptor) {
    if (flock(descriptor, LOCK_EX | LOCK_NB) == 0)
        return 0;
    return errno == EWOULDBLOCK ? -1 : errno;
}

// The name of the next entry of `stream`, or NULL at the end and at an error. `*error` is 0 at
// the end, and the error number at an error. The name is valid until the next call.
const char *moonrockz_lander_next_name(void *stream, int *error) {
    errno = 0;
    struct dirent *found = readdir((DIR *)stream);
    *error = found == NULL ? errno : 0;
    return found == NULL ? NULL : found->d_name;
}
#else
// Windows has none of these. The adapter refuses each step there and calls none of them.
#include <stddef.h>

int moonrockz_lander_o_nofollow(void) { return 0; }

int moonrockz_lander_lock(int descriptor) {
    (void)descriptor;
    return 1;
}

const char *moonrockz_lander_next_name(void *stream, int *error) {
    (void)stream;
    *error = 1;
    return NULL;
}
#endif
