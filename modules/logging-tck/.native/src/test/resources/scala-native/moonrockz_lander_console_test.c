// What the console tests do to the standard streams without the adapter.
//
// `redirect` sends a stream to a pipe. A thread copies the pipe in small parts to the new file
// `path`, so a long text needs many writes, and an empty `path` means that no reader is left. It
// gives a number that `restore` takes to bring the stream back, or -1. The file is complete after
// `restore`.
//
// `signal` gives 1 when SIGPIPE has its default action, does not wait and is not blocked.
//
// `terminal` writes to a real terminal, and `slow` writes more than a pipe holds at once. Each
// gives 0, or the number of the check that failed.
#if defined(__APPLE__) && !defined(_DARWIN_C_SOURCE)
#define _DARWIN_C_SOURCE
#endif
#if !defined(_WIN32) && !defined(_XOPEN_SOURCE)
#define _XOPEN_SOURCE 700
#endif
#include <string.h>

int moonrockz_lander_console_terminal(int stream);
int moonrockz_lander_console_write(int stream, const char *bytes, int length, int *written);

// U+00E9, U+1F319 and a letter.
static const char sample[] = "\xc3\xa9\xf0\x9f\x8c\x99x";

enum { VOLUME = 1 << 20 };
static char volume[VOLUME];

// The number of bytes that a copier reads at once.
enum { PART = 1000 };

static void fill(void) {
    for (int at = 0; at < VOLUME; at++)
        volume[at] = (char)('a' + at % 23);
}

#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#include <stdlib.h>

static DWORD name_of(int stream) { return stream == 1 ? STD_OUTPUT_HANDLE : STD_ERROR_HANDLE; }

// A process without the stream has NULL, which is the number 0.
static int replace(int stream, HANDLE handle) {
    HANDLE before = GetStdHandle(name_of(stream));
    if (handle == INVALID_HANDLE_VALUE || !SetStdHandle(name_of(stream), handle))
        return -1;
    return before == INVALID_HANDLE_VALUE ? 0 : (int)(LONG_PTR)before;
}

// The copier of each stream, or NULL.
static HANDLE copiers[3];
struct copy {
    HANDLE from;
    HANDLE to;
};

static DWORD WINAPI copy_all(void *given) {
    struct copy *copy = given;
    char part[PART];
    DWORD count = 0;
    DWORD took = 0;
    while (ReadFile(copy->from, part, sizeof part, &count, NULL) && count > 0)
        WriteFile(copy->to, part, count, &took, NULL);
    CloseHandle(copy->from);
    CloseHandle(copy->to);
    free(copy);
    return 0;
}

int moonrockz_lander_console_test_redirect(int stream, const char *path) {
    HANDLE reader, writer;
    if (!CreatePipe(&reader, &writer, NULL, 4096))
        return -1;
    copiers[stream] = NULL;
    if (*path == 0) {
        CloseHandle(reader);
        return replace(stream, writer);
    }
    wchar_t text[1024];
    if (!MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, path, -1, text, 1024))
        return -1;
    struct copy *copy = malloc(sizeof *copy);
    copy->from = reader;
    copy->to = CreateFileW(text, GENERIC_WRITE, FILE_SHARE_READ, NULL, CREATE_ALWAYS,
                           FILE_ATTRIBUTE_NORMAL, NULL);
    copiers[stream] = CreateThread(NULL, 0, copy_all, copy, 0, NULL);
    return replace(stream, writer);
}

void moonrockz_lander_console_test_restore(int stream, int saved) {
    CloseHandle(GetStdHandle(name_of(stream)));
    SetStdHandle(name_of(stream), saved == 0 ? NULL : (HANDLE)(LONG_PTR)saved);
    if (copiers[stream] != NULL) {
        WaitForSingleObject(copiers[stream], INFINITE);
        CloseHandle(copiers[stream]);
        copiers[stream] = NULL;
    }
}

int moonrockz_lander_console_test_signal(void) { return 1; }

// The work of a new process that has a console without a window.
static int in_console(void) {
    HANDLE screen = CreateFileW(L"CONOUT$", GENERIC_READ | GENERIC_WRITE,
                                FILE_SHARE_READ | FILE_SHARE_WRITE, NULL, OPEN_EXISTING, 0, NULL);
    if (screen == INVALID_HANDLE_VALUE)
        return 1;
    // The code page of an old system, in which UTF-8 bytes would be other characters.
    SetConsoleOutputCP(437);
    SetStdHandle(STD_ERROR_HANDLE, screen);
    if (moonrockz_lander_console_terminal(2) != 2)
        return 2;
    DWORD mode = 0;
    if (!GetConsoleMode(screen, &mode) || !(mode & ENABLE_VIRTUAL_TERMINAL_PROCESSING))
        return 3;
    CONSOLE_SCREEN_BUFFER_INFO info;
    if (!GetConsoleScreenBufferInfo(screen, &info))
        return 4;
    int written = 0;
    int length = (int)strlen(sample);
    if (moonrockz_lander_console_write(2, sample, length, &written) != 0 || written != length)
        return 5;
    wchar_t seen[8] = {0};
    DWORD count = 0;
    if (!ReadConsoleOutputCharacterW(screen, seen, 1, info.dwCursorPosition, &count) || count != 1)
        return 6;
    if (seen[0] != 0xe9)
        return 7;
    // Two parts of the adapter. The cut after 4096 bytes is in one of the last 60 characters.
    static char wide_text[4200];
    for (int at = 0; at < (int)sizeof wide_text; at += 3)
        memcpy(wide_text + at, "\xe2\x82\xac", 3);
    if (moonrockz_lander_console_write(2, wide_text, sizeof wide_text, &written) != 0 ||
        written != (int)sizeof wide_text)
        return 8;
    if (!GetConsoleScreenBufferInfo(screen, &info))
        return 9;
    // The cells before the cursor have the euro sign and no replacement character.
    int before = info.dwCursorPosition.Y * info.dwSize.X + info.dwCursorPosition.X - 60;
    COORD start = {(SHORT)(before % info.dwSize.X), (SHORT)(before / info.dwSize.X)};
    wchar_t row[60];
    if (!ReadConsoleOutputCharacterW(screen, row, 60, start, &count) || count != 60)
        return 10;
    for (DWORD at = 0; at < count; at++)
        if (row[at] != 0x20ac)
            return 11;
    return 0;
}

static const char variable[] = "MOONROCKZ_LANDER_CONSOLE_CHILD";

// The child is this program again, and does its work here, before Scala Native starts.
__attribute__((constructor)) static void child_main(void) {
    char text[2];
    if (GetEnvironmentVariableA(variable, text, sizeof text) == 1)
        TerminateProcess(GetCurrentProcess(), (UINT)in_console());
}

int moonrockz_lander_console_test_terminal(void) {
    char program[MAX_PATH];
    DWORD length = GetModuleFileNameA(NULL, program, sizeof program);
    if (length == 0 || length >= sizeof program)
        return -1;
    STARTUPINFOA start = {0};
    start.cb = sizeof start;
    PROCESS_INFORMATION made;
    SetEnvironmentVariableA(variable, "1");
    BOOL started = CreateProcessA(program, NULL, NULL, NULL, FALSE, CREATE_NO_WINDOW, NULL, NULL,
                                  &start, &made);
    SetEnvironmentVariableA(variable, NULL);
    if (!started)
        return -2;
    DWORD status = (DWORD)-3;
    if (WaitForSingleObject(made.hProcess, 20000) == WAIT_OBJECT_0)
        GetExitCodeProcess(made.hProcess, &status);
    else
        TerminateProcess(made.hProcess, 96);
    CloseHandle(made.hThread);
    CloseHandle(made.hProcess);
    return (int)status;
}

static DWORD WINAPI drain(void *pipe) {
    char part[1000];
    DWORD total = 0;
    DWORD count = 0;
    Sleep(50);
    while (ReadFile(pipe, part, sizeof part, &count, NULL) && count > 0) {
        for (DWORD at = 0; at < count; at++)
            if (part[at] != volume[(total + at) % VOLUME])
                return 0;
        total += count;
    }
    return total;
}

int moonrockz_lander_console_test_slow(void) {
    fill();
    HANDLE reader, writer;
    if (!CreatePipe(&reader, &writer, NULL, 4096))
        return 1;
    HANDLE thread = CreateThread(NULL, 0, drain, reader, 0, NULL);
    int saved = replace(2, writer);
    int written = 0;
    int failed = moonrockz_lander_console_write(2, volume, VOLUME, &written);
    moonrockz_lander_console_test_restore(2, saved);
    WaitForSingleObject(thread, 20000);
    DWORD total = 0;
    GetExitCodeThread(thread, &total);
    CloseHandle(thread);
    CloseHandle(reader);
    return failed != 0 ? 2 : written != VOLUME ? 3 : total != VOLUME ? 4 : 0;
}
#else
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <sys/socket.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>

static int replace(int stream, int file) {
    if (file < 0)
        return -1;
    int saved = dup(stream);
    if (saved < 0 || dup2(file, stream) < 0)
        return -1;
    close(file);
    return saved;
}

// The copier of each stream.
struct copy {
    int running;
    int from;
    int to;
    pthread_t thread;
};
static struct copy copies[3];

static void *copy_all(void *given) {
    struct copy *copy = given;
    char part[PART];
    ssize_t count;
    while ((count = read(copy->from, part, sizeof part)) > 0)
        if (write(copy->to, part, (size_t)count) != count)
            break;
    close(copy->from);
    close(copy->to);
    return NULL;
}

int moonrockz_lander_console_test_redirect(int stream, const char *path) {
    int ends[2];
    if (pipe(ends) != 0)
        return -1;
    struct copy *copy = &copies[stream];
    copy->running = 0;
    if (*path == 0) {
        close(ends[0]);
        return replace(stream, ends[1]);
    }
    copy->from = ends[0];
    copy->to = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if (copy->to < 0 || pthread_create(&copy->thread, NULL, copy_all, copy) != 0)
        return -1;
    copy->running = 1;
    return replace(stream, ends[1]);
}

void moonrockz_lander_console_test_restore(int stream, int saved) {
    dup2(saved, stream);
    close(saved);
    if (copies[stream].running) {
        pthread_join(copies[stream].thread, NULL);
        copies[stream].running = 0;
    }
}

int moonrockz_lander_console_test_signal(void) {
    struct sigaction now;
    sigset_t pending, blocked;
    sigemptyset(&pending);
    sigpending(&pending);
    pthread_sigmask(SIG_BLOCK, NULL, &blocked);
    return sigaction(SIGPIPE, NULL, &now) == 0 && now.sa_handler == SIG_DFL &&
           !sigismember(&pending, SIGPIPE) && !sigismember(&blocked, SIGPIPE);
}

// Run off the main thread even when the test scheduler happens to use it for the Scala call.
// On macOS the writer can block SIGPIPE and still have the process die on another thread.
static void *write_closed_stream(void *arg) {
    int stream = *(int *)arg;
    int written = -1;
    int error = moonrockz_lander_console_write(stream, sample, sizeof(sample) - 1, &written);
    return error == EPIPE && written == 0 && moonrockz_lander_console_test_signal() ? arg : NULL;
}

static int check_worker(int stream) {
    pthread_t worker;
    void *result = NULL;
    if (pthread_create(&worker, NULL, write_closed_stream, &stream) != 0 ||
        pthread_join(worker, &result) != 0 || result != &stream)
        return 2;
    return 0;
}

int moonrockz_lander_console_test_worker(void) {
    int ends[2];
    if (pipe(ends) != 0)
        return 1;
    close(ends[0]);
    int failed = check_worker(ends[1]);
#ifdef __APPLE__
    if (!failed && (fcntl(ends[1], F_GETNOSIGPIPE) != 0 ||
                    fcntl(ends[1], F_SETNOSIGPIPE, 1) < 0 ||
                    check_worker(ends[1]) || fcntl(ends[1], F_GETNOSIGPIPE) != 1))
        failed = 3;
#endif
    close(ends[1]);
    if (failed)
        return failed;

    if (socketpair(AF_UNIX, SOCK_STREAM, 0, ends) != 0)
        return 4;
    close(ends[0]);
    failed = check_worker(ends[1]);
    close(ends[1]);
    return failed ? 5 : 0;
}

int moonrockz_lander_console_test_terminal(void) {
    int master = posix_openpt(O_RDWR | O_NOCTTY);
    if (master < 0 || grantpt(master) != 0 || unlockpt(master) != 0)
        return 1;
    int saved = replace(2, open(ptsname(master), O_RDWR | O_NOCTTY));
    if (saved < 0)
        return 2;
    int kind = moonrockz_lander_console_terminal(2);
    int written = 0;
    int length = (int)strlen(sample);
    int failed = moonrockz_lander_console_write(2, sample, length, &written);
    char seen[64] = {0};
    int count = 0;
    while (failed == 0 && count < length) {
        ssize_t part = read(master, seen + count, sizeof seen - 1 - (size_t)count);
        if (part <= 0)
            break;
        count += (int)part;
    }
    moonrockz_lander_console_test_restore(2, saved);
    close(master);
    return kind != 2 ? 3 : failed != 0 || written != length ? 4 : strcmp(seen, sample) != 0 ? 5 : 0;
}

static void *drain(void *pipe) {
    char part[1000];
    long total = 0;
    ssize_t count;
    struct timespec pause = {0, 50 * 1000 * 1000};
    nanosleep(&pause, NULL);
    while ((count = read((int)(long)pipe, part, sizeof part)) > 0) {
        for (ssize_t at = 0; at < count; at++)
            if (part[at] != volume[(total + at) % VOLUME])
                return NULL;
        total += count;
    }
    return (void *)total;
}

// The pipe is nonblocking, as a stream that this process shares with another program can be.
int moonrockz_lander_console_test_slow(void) {
    fill();
    int ends[2];
    if (pipe(ends) != 0 || fcntl(ends[1], F_SETFL, O_NONBLOCK) != 0)
        return 1;
    pthread_t thread;
    if (pthread_create(&thread, NULL, drain, (void *)(long)ends[0]) != 0)
        return 1;
    int saved = replace(2, ends[1]);
    int written = 0;
    int failed = moonrockz_lander_console_write(2, volume, VOLUME, &written);
    moonrockz_lander_console_test_restore(2, saved);
    void *total = NULL;
    pthread_join(thread, &total);
    close(ends[0]);
    return failed != 0 ? 2 : written != VOLUME ? 3 : (long)total != VOLUME ? 4 : 0;
}
#endif
