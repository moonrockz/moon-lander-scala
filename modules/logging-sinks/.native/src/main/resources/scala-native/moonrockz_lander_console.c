// The standard streams for moon-lander-logging. NativeConsole.scala declares the functions.
//
// A stream has the number 1 for standard output and 2 for standard error.
//
// moonrockz_lander_console_terminal gives what the stream is: 0 a file or a pipe, 1 a terminal
// without ANSI styles, 2 a terminal with them, and 3 when the system cannot tell.
//
// moonrockz_lander_console_write writes all of the bytes: 0, or the positive error number of the
// platform. `*written` is the number of bytes that the stream took.
enum { REDIRECTED = 0, PLAIN = 1, COLOR = 2, UNKNOWN = 3 };

#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#include <windows.h>

#ifndef ENABLE_VIRTUAL_TERMINAL_PROCESSING
#define ENABLE_VIRTUAL_TERMINAL_PROCESSING 0x0004
#endif

static HANDLE stream_of(int stream) {
    HANDLE handle = GetStdHandle(stream == 1 ? STD_OUTPUT_HANDLE : STD_ERROR_HANDLE);
    if (handle == NULL) {
        // A process without a console and without a redirection has no stream.
        SetLastError(ERROR_INVALID_HANDLE);
        return INVALID_HANDLE_VALUE;
    }
    return handle;
}

static int last_error(void) {
    DWORD code = GetLastError();
    return code == 0 || code > 0x7fffffff ? ERROR_GEN_FAILURE : (int)code;
}

int moonrockz_lander_console_terminal(int stream) {
    HANDLE handle = stream_of(stream);
    if (handle == INVALID_HANDLE_VALUE)
        return UNKNOWN;
    DWORD mode = 0;
    if (!GetConsoleMode(handle, &mode))
        return REDIRECTED;
    // A console shows ANSI styles only after a program asks for them.
    if (mode & ENABLE_VIRTUAL_TERMINAL_PROCESSING)
        return COLOR;
    DWORD styled = mode | ENABLE_PROCESSED_OUTPUT | ENABLE_VIRTUAL_TERMINAL_PROCESSING;
    return SetConsoleMode(handle, styled) ? COLOR : PLAIN;
}

enum { CHUNK = 4096 };

// A console reads bytes in its own code page, so it gets UTF-16.
static int write_console(HANDLE handle, const char *bytes, int length, int *written) {
    wchar_t text[CHUNK];
    while (*written < length) {
        const char *start = bytes + *written;
        int size = length - *written;
        if (size > CHUNK) {
            // Do not cut a character: a byte 10xxxxxx continues one.
            size = CHUNK;
            while (size > 1 && ((unsigned char)start[size] & 0xc0) == 0x80)
                size--;
        }
        int count = MultiByteToWideChar(CP_UTF8, 0, start, size, text, CHUNK);
        if (count == 0)
            return last_error();
        for (int sent = 0; sent < count;) {
            DWORD took = 0;
            if (!WriteConsoleW(handle, text + sent, (DWORD)(count - sent), &took, NULL))
                return last_error();
            if (took == 0)
                return ERROR_WRITE_FAULT;
            sent += (int)took;
        }
        *written += size;
    }
    return 0;
}

int moonrockz_lander_console_write(int stream, const char *bytes, int length, int *written) {
    *written = 0;
    HANDLE handle = stream_of(stream);
    if (handle == INVALID_HANDLE_VALUE)
        return last_error();
    DWORD mode = 0;
    if (GetConsoleMode(handle, &mode))
        return write_console(handle, bytes, length, written);
    while (*written < length) {
        DWORD took = 0;
        if (!WriteFile(handle, bytes + *written, (DWORD)(length - *written), &took, NULL))
            return last_error();
        if (took == 0)
            return ERROR_WRITE_FAULT;
        *written += (int)took;
    }
    return 0;
}

#elif defined(__unix__) || defined(__unix) || defined(unix) ||                 \
    (defined(__APPLE__) && defined(__MACH__))
// A strict C mode hides the signal functions. These names ask each C library for them.
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#ifndef _DARWIN_C_SOURCE
#define _DARWIN_C_SOURCE
#endif
#ifndef __BSD_VISIBLE
#define __BSD_VISIBLE 1
#endif
#include <errno.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stddef.h>
#include <unistd.h>

int moonrockz_lander_console_terminal(int stream) {
    return isatty(stream) ? COLOR : errno == EBADF ? UNKNOWN : REDIRECTED;
}

typedef ssize_t (*write_part)(int, const void *, size_t);

static int write_all(int stream, const char *bytes, int length, int *written, write_part part) {
    while (*written < length) {
        ssize_t took = part(stream, bytes + *written, (size_t)(length - *written));
        if (took > 0)
            *written += (int)took;
        else if (took == 0)
            return EIO;
        else if (errno == EAGAIN || errno == EWOULDBLOCK) {
            // Another program can make a shared stream nonblocking. Wait until it takes bytes.
            struct pollfd ready = {stream, POLLOUT, 0};
            if (poll(&ready, 1, -1) < 0 && errno != EINTR)
                return errno;
        } else if (errno != EINTR)
            return errno;
    }
    return 0;
}

#ifdef __APPLE__
#include <fcntl.h>
#include <sys/stat.h>
#include <sys/socket.h>

// A disconnected socket can reject F_SETNOSIGPIPE. Suppress the signal on each send.
static ssize_t send_part(int stream, const void *bytes, size_t size) {
    return send(stream, bytes, size, MSG_NOSIGNAL);
}

// Darwin can deliver SIGPIPE to a different thread. Suppress it at the descriptor instead.
// Duplicates share the flag, so guard the whole change when stdout and stderr share a pipe.
// Independent streams must still be able to drain while a writer blocks on the other stream.
static pthread_mutex_t shared_stream = PTHREAD_MUTEX_INITIALIZER;

static int write_protected(int stream, const char *bytes, int length, int *written) {
    int previous = fcntl(stream, F_GETNOSIGPIPE);
    if (previous < 0)
        return errno;
    if (previous)
        return write_all(stream, bytes, length, written, write);
    if (fcntl(stream, F_SETNOSIGPIPE, 1) < 0)
        return errno;
    int result = write_all(stream, bytes, length, written, write);
    if (fcntl(stream, F_SETNOSIGPIPE, 0) < 0 && result == 0)
        return errno;
    return result;
}

int moonrockz_lander_console_write(int stream, const char *bytes, int length, int *written) {
    *written = 0;
    struct stat dest, other;
    if (fstat(stream, &dest) < 0)
        return errno;
    if (S_ISSOCK(dest.st_mode))
        return write_all(stream, bytes, length, written, send_part);
    if (!S_ISFIFO(dest.st_mode))
        return write_all(stream, bytes, length, written, write);

    int peer = stream == STDOUT_FILENO ? STDERR_FILENO : STDOUT_FILENO;
    if (fstat(peer, &other) < 0 || other.st_dev != dest.st_dev || other.st_ino != dest.st_ino)
        return write_protected(stream, bytes, length, written);

    int failed = pthread_mutex_lock(&shared_stream);
    if (failed)
        return failed;
    int result = write_protected(stream, bytes, length, written);
    pthread_mutex_unlock(&shared_stream);
    return result;
}
#else
// A write to a pipe without a reader sends SIGPIPE to the thread, which ends the process by
// default. The thread blocks the signal for the write and takes the one that the write made. A
// signal that waited before stays, and so does the action that the program has for SIGPIPE.
int moonrockz_lander_console_write(int stream, const char *bytes, int length, int *written) {
    *written = 0;
    sigset_t pipe_signal, before, pending;
    sigemptyset(&pipe_signal);
    sigaddset(&pipe_signal, SIGPIPE);
    sigemptyset(&pending);
    sigpending(&pending);
    int waited = sigismember(&pending, SIGPIPE) == 1;
    int failed = pthread_sigmask(SIG_BLOCK, &pipe_signal, &before);
    if (failed != 0)
        return failed;
    int result = write_all(stream, bytes, length, written, write);
    if (result == EPIPE && !waited) {
        sigemptyset(&pending);
        sigpending(&pending);
        int taken = 0;
        if (sigismember(&pending, SIGPIPE) == 1)
            sigwait(&pipe_signal, &taken);
    }
    pthread_sigmask(SIG_SETMASK, &before, NULL);
    return result;
}
#endif
#endif
