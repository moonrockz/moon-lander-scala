// What the file tests do to a directory without the adapter: a lock of their own on a marker, a
// read of a file that a writer has open, and the entries that the Java library of Scala Native
// cannot make on each platform.
//
// A test lock is the file that holds it: a number above -1, -1 when another open file has a lock,
// or -2 when the file does not open. A read gives the number of bytes, 0 at the end and -1 at an
// error. `unlock` ends the lock that `lock` took with the same `jvm` and closes the file, and `close`
// closes a file without a lock. A function that makes an entry gives 1, or 0 when the platform
// made none.
#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <winioctl.h>
#include <string.h>

// The paths of the tests are short enough for the usual form of a path, which takes `/`.
static wchar_t *wide(const char *path, wchar_t *text) {
    return MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, path, -1, text, 1024) ? text : L"";
}

static HANDLE handle_of(int file) { return (HANDLE)(LONG_PTR)file; }

// The pinned adapter locks this one byte, and `FileChannel.tryLock` of a JVM locks the bytes from 0.
static OVERLAPPED region(int jvm) {
    OVERLAPPED at = {0};
    at.Offset = jvm ? 0 : 0xfffffffe;
    at.OffsetHigh = jvm ? 0 : 0xffffffff;
    return at;
}
static BOOL take(HANDLE file, int jvm) {
    OVERLAPPED at = region(jvm);
    return LockFileEx(file, LOCKFILE_EXCLUSIVE_LOCK | LOCKFILE_FAIL_IMMEDIATELY, 0,
                      jvm ? 0xffffffff : 1, jvm ? 0x7fffffff : 0, &at);
}
static BOOL end(HANDLE file, int jvm) {
    OVERLAPPED at = region(jvm);
    return UnlockFileEx(file, 0, jvm ? 0xffffffff : 1, jvm ? 0x7fffffff : 0, &at);
}

int moonrockz_lander_files_test_lock(const char *path, int jvm) {
    wchar_t text[1024];
    HANDLE file = CreateFileW(wide(path, text), GENERIC_READ | GENERIC_WRITE,
                              FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, NULL,
                              OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
    if (file == INVALID_HANDLE_VALUE)
        return -2;
    if (take(file, jvm))
        return (int)(LONG_PTR)file;
    CloseHandle(file);
    return -1;
}

int moonrockz_lander_files_test_holds(int file, int jvm) {
    // Only the open file that has a lock can end it.
    return end(handle_of(file), jvm) && take(handle_of(file), jvm);
}

// Windows ends the lock of a closed file at a time of its own, so the lock ends first.
int moonrockz_lander_files_test_unlock(int file, int jvm) {
    BOOL ended = end(handle_of(file), jvm);
    return CloseHandle(handle_of(file)) && ended;
}

void moonrockz_lander_files_test_close(int file) { CloseHandle(handle_of(file)); }

int moonrockz_lander_files_test_link(const char *link, const char *target) {
    wchar_t from[1024], to[1024];
    wide(link, from);
    wide(target, to);
    for (wchar_t *c = to; *c; c++)
        if (*c == L'/')
            *c = L'\\';
    DWORD kind = GetFileAttributesW(to);
    DWORD flags = SYMBOLIC_LINK_FLAG_ALLOW_UNPRIVILEGED_CREATE;
    if (kind != INVALID_FILE_ATTRIBUTES && (kind & FILE_ATTRIBUTE_DIRECTORY))
        flags |= SYMBOLIC_LINK_FLAG_DIRECTORY;
    return CreateSymbolicLinkW(from, to, flags) != 0;
}

// The Java library of Scala Native cannot read a file that is open for a write on Windows.
int moonrockz_lander_files_test_open(const char *path) {
    wchar_t text[1024];
    HANDLE file = CreateFileW(wide(path, text), GENERIC_READ,
                              FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, NULL,
                              OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
    return file == INVALID_HANDLE_VALUE ? -2 : (int)(LONG_PTR)file;
}

int moonrockz_lander_files_test_read(int file, char *bytes, int size) {
    DWORD count = 0;
    return ReadFile(handle_of(file), bytes, (DWORD)size, &count, NULL) ? (int)count : -1;
}

// Windows has no FIFO in a directory.
int moonrockz_lander_files_test_fifo(const char *path) {
    (void)path;
    return 0;
}

// The mount point form of REPARSE_DATA_BUFFER, which only the driver kit declares.
struct mount_point {
    DWORD tag;
    WORD length, reserved;
    WORD name_offset, name_length, shown_offset, shown_length;
    wchar_t names[1040];
};

int moonrockz_lander_files_test_junction(const char *link, const char *target) {
    wchar_t from[1024], to[1024];
    wide(link, from);
    if (GetFullPathNameW(wide(target, to), 1024, to, NULL) == 0 || !CreateDirectoryW(from, NULL))
        return 0;
    HANDLE made = CreateFileW(from, GENERIC_WRITE, 0, NULL, OPEN_EXISTING,
                              FILE_FLAG_BACKUP_SEMANTICS | FILE_FLAG_OPEN_REPARSE_POINT, NULL);
    if (made == INVALID_HANDLE_VALUE)
        return 0;
    struct mount_point data = {0};
    memcpy(data.names, L"\\??\\", 4 * sizeof(wchar_t));
    memcpy(data.names + 4, to, wcslen(to) * sizeof(wchar_t));
    WORD bytes = (WORD)(wcslen(data.names) * sizeof(wchar_t));
    data.tag = IO_REPARSE_TAG_MOUNT_POINT;
    data.name_length = bytes;
    // The shown name is empty. Each of the two names has a NUL after it.
    data.shown_offset = bytes + sizeof(wchar_t);
    data.length = 8 + bytes + 2 * sizeof(wchar_t);
    DWORD ignored;
    BOOL set = DeviceIoControl(made, FSCTL_SET_REPARSE_POINT, &data, 8 + data.length, NULL, 0,
                               &ignored, NULL);
    CloseHandle(made);
    return set != 0;
}
#else
// A strict C mode hides flock, symlink and mkfifo. These names ask each C library for them.
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#ifndef _DARWIN_C_SOURCE
#define _DARWIN_C_SOURCE
#endif
#ifndef __BSD_VISIBLE
#define __BSD_VISIBLE 1
#endif
#include <fcntl.h>
#include <sys/file.h>
#include <sys/stat.h>
#include <unistd.h>

// A JVM takes a lock of another kind on a POSIX platform, so `jvm` has no meaning here.
int moonrockz_lander_files_test_lock(const char *path, int jvm) {
    (void)jvm;
    int file = open(path, O_RDWR | O_CREAT, 0666);
    if (file < 0)
        return -2;
    if (flock(file, LOCK_EX | LOCK_NB) == 0)
        return file;
    close(file);
    return -1;
}

int moonrockz_lander_files_test_holds(int file, int jvm) {
    (void)jvm;
    return flock(file, LOCK_EX | LOCK_NB) == 0;
}

int moonrockz_lander_files_test_unlock(int file, int jvm) {
    (void)jvm;
    return close(file) == 0;
}

void moonrockz_lander_files_test_close(int file) { close(file); }

int moonrockz_lander_files_test_open(const char *path) {
    int file = open(path, O_RDONLY);
    return file < 0 ? -2 : file;
}

int moonrockz_lander_files_test_read(int file, char *bytes, int size) {
    return (int)read(file, bytes, (size_t)size);
}

int moonrockz_lander_files_test_link(const char *link, const char *target) {
    return symlink(target, link) == 0;
}

int moonrockz_lander_files_test_fifo(const char *path) { return mkfifo(path, 0666) == 0; }

int moonrockz_lander_files_test_junction(const char *link, const char *target) {
    (void)link;
    (void)target;
    return 0;
}
#endif
