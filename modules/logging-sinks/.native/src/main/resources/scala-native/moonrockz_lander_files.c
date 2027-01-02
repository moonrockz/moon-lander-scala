// The parts of POSIX that the file system adapter of moon-lander-logging needs and that the
// bindings of Scala Native do not give: the open flag O_NOFOLLOW, whose number is another one on
// each processor family, the locks of an open file, and the name of the next entry of a directory.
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
#include <unistd.h>

int moonrockz_lander_o_nofollow(void) { return O_NOFOLLOW; }

// 0 when the open file of `descriptor` has the exclusive lock now, -1 when another open file has
// the lock, and the error number otherwise. The call does not wait. The close of the descriptor
// ends the lock.
//
// A JVM writer takes a record lock of fcntl(2), and the pinned adapter takes the lock of flock(2).
// On Linux the two do not see each other, so this function takes both there. The record lock is the
// one of the open file: an ordinary one goes away when this process closes any other descriptor of
// the file. FreeBSD documents that the two kinds exclude each other, so a second one would fail there.
// No test shows what macOS does with a JVM writer.
int moonrockz_lander_lock(int descriptor) {
    if (flock(descriptor, LOCK_EX | LOCK_NB) != 0)
        return errno == EWOULDBLOCK ? -1 : errno;
#ifdef __linux__
    struct flock record = {0};
    record.l_type = F_WRLCK;
    record.l_whence = SEEK_SET;
    if (fcntl(descriptor, F_OFD_SETLK, &record) != 0)
        return errno == EAGAIN || errno == EACCES ? -1 : errno;
#endif
    return 0;
}

// The name of the next entry of `stream`, or NULL at the end and at an error. `*error` is 0 at
// the end, and the error number at an error. The name is valid until the next call.
const char *moonrockz_lander_next_name(void *stream, int *error) {
    errno = 0;
    struct dirent *found = readdir((DIR *)stream);
    *error = found == NULL ? errno : 0;
    return found == NULL ? NULL : found->d_name;
}
#endif
