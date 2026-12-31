// What a test of the process signals needs from C.
#ifndef _WIN32
#define _XOPEN_SOURCE 700
#endif

int moonrockz_lander_signals_install(void);
int moonrockz_lander_signals_await(int lease);
void moonrockz_lander_signals_restore(int lease);
void moonrockz_lander_signals_free(int lease);
unsigned int moonrockz_lander_signals_state(void);
int moonrockz_lander_signals_decide(unsigned int seen);

// A handler reads the state of one lease, and goes on only after the next lease has the signals.
// Gives what it then does, and -1 when a lease cannot be taken or the next one was changed.
int moonrockz_lander_signals_test_late(void) {
    int first = moonrockz_lander_signals_install();
    if (first < 0)
        return -1;
    unsigned int seen = moonrockz_lander_signals_state();
    moonrockz_lander_signals_restore(first);
    moonrockz_lander_signals_free(first);
    int next = moonrockz_lander_signals_install();
    if (next < 0)
        return -1;
    unsigned int before = moonrockz_lander_signals_state();
    int action = moonrockz_lander_signals_decide(seen);
    int changed = moonrockz_lander_signals_state() != before;
    moonrockz_lander_signals_restore(next);
    moonrockz_lander_signals_free(next);
    return changed ? -1 : action;
}

// Send this process a real signal, or a real console event on Windows.
static void raise_kind(int kind);

// Stand for the stop hooks of a run, which take some time.
static void clean_up(void);

// The work of a new process that takes the signals and gets one or two. `second` is 0 for one, and
// the status is then 10 and the kind that the lease got. 98 says that nothing ended the process.
static int child(int first, int second) {
    int lease = moonrockz_lander_signals_install();
    if (lease < 0)
        return 99;
    raise_kind(first);
    int got = moonrockz_lander_signals_await(lease);
    if (second == 0) {
        clean_up();
        return 10 + got;
    }
    raise_kind(second);
    // A second signal ends the process during this wait, which nothing else ends.
    moonrockz_lander_signals_await(lease);
    return 98;
}

#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#include <windows.h>

#pragma comment(lib, "user32")

BOOL WINAPI moonrockz_lander_signals_on_event(DWORD event);

static DWORD event_of(int kind) {
    return kind == 1 ? CTRL_C_EVENT : kind == 2 ? CTRL_CLOSE_EVENT : CTRL_BREAK_EVENT;
}

// An event goes to each process of the console, so only a child with its own console does this.
static void raise_kind(int kind) {
    if (kind == 2)
        PostMessageA(GetConsoleWindow(), WM_CLOSE, 0, 0);
    else if (!GenerateConsoleCtrlEvent(event_of(kind), 0))
        ExitProcess(97);
}

// Windows would end the process in this time if the handler of a close had returned.
static void clean_up(void) { Sleep(500); }

static const char variable[] = "MOONROCKZ_LANDER_SIGNALS_CHILD";

// Windows has no fork. The child is this program again, and does its work here, before Scala Native
// starts.
__attribute__((constructor)) static void child_main(void) {
    char text[3];
    // The two kinds, each one digit.
    if (GetEnvironmentVariableA(variable, text, sizeof text) == 2)
        TerminateProcess(GetCurrentProcess(), (UINT)child(text[0] - '0', text[1] - '0'));
}

static int in_child(int first, int second) {
    char program[MAX_PATH];
    const char text[3] = {(char)('0' + first), (char)('0' + second), 0};
    DWORD length = GetModuleFileNameA(NULL, program, sizeof program);
    if (length == 0 || length >= sizeof program)
        return -1;
    STARTUPINFOA start = {0};
    start.cb = sizeof start;
    start.dwFlags = STARTF_USESHOWWINDOW;
    start.wShowWindow = SW_HIDE;
    PROCESS_INFORMATION made;
    // Only a console with a window can be closed. The window stays hidden.
    DWORD console = first == 2 || second == 2 ? CREATE_NEW_CONSOLE : CREATE_NO_WINDOW;
    SetEnvironmentVariableA(variable, text);
    BOOL started = CreateProcessA(program, NULL, NULL, NULL, FALSE, console, NULL, NULL, &start, &made);
    SetEnvironmentVariableA(variable, NULL);
    if (!started)
        return -1;
    DWORD status = (DWORD)-1;
    if (WaitForSingleObject(made.hProcess, 20000) == WAIT_OBJECT_0)
        GetExitCodeProcess(made.hProcess, &status);
    else
        TerminateProcess(made.hProcess, 96);
    CloseHandle(made.hThread);
    CloseHandle(made.hProcess);
    return (int)status;
}

static DWORD WINAPI deliver(void *kind) {
    moonrockz_lander_signals_on_event(event_of((int)(INT_PTR)kind));
    return 0;
}

// The console of a test run belongs to the build too. So this process gets no real event: a new
// thread calls the handler, as Windows does.
void moonrockz_lander_signals_test_send(int kind) {
    CloseHandle(CreateThread(NULL, 0, deliver, (void *)(INT_PTR)kind, 0, NULL));
}

// 1 when the handler of this source is not in place, which holds for all kinds together.
int moonrockz_lander_signals_test_default(int kind) {
    (void)kind;
    if (!SetConsoleCtrlHandler(moonrockz_lander_signals_on_event, FALSE))
        return 1;
    SetConsoleCtrlHandler(moonrockz_lander_signals_on_event, TRUE);
    return 0;
}

// The events of a logoff and of a shutdown go on to the next handler.
static int others_untouched(void) {
    return !moonrockz_lander_signals_on_event(CTRL_LOGOFF_EVENT) &&
           !moonrockz_lander_signals_on_event(CTRL_SHUTDOWN_EVENT);
}
#else
#include <signal.h>
#include <stddef.h>
#include <sys/wait.h>
#include <unistd.h>

static int number_of(int kind) {
    return kind == 1 ? SIGINT : kind == 2 ? SIGTERM : SIGQUIT;
}

static void raise_kind(int kind) { raise(number_of(kind)); }

// Nothing here ends a process that goes on after its first signal.
static void clean_up(void) {}

// The new process runs only C, as after a fork of a process with threads.
static int in_child(int first, int second) {
    pid_t made = fork();
    if (made == 0)
        _exit(child(first, second));
    int status;
    if (made < 0 || waitpid(made, &status, 0) != made || !WIFEXITED(status))
        return -1;
    return WEXITSTATUS(status);
}

void moonrockz_lander_signals_test_send(int kind) {
    kill(getpid(), number_of(kind));
}

// 1 when the process has the default action for the signal.
int moonrockz_lander_signals_test_default(int kind) {
    struct sigaction now;
    return sigaction(number_of(kind), NULL, &now) == 0 && now.sa_handler == SIG_DFL;
}

static int others_untouched(void) {
    struct sigaction now;
    return sigaction(SIGHUP, NULL, &now) == 0 && now.sa_handler == SIG_DFL;
}
#endif

// 1 when a lease leaves each other signal alone, and still listens after one came.
int moonrockz_lander_signals_test_others(void) {
    int lease = moonrockz_lander_signals_install();
    if (lease < 0)
        return 0;
    unsigned int before = moonrockz_lander_signals_state();
    int untouched = others_untouched() && moonrockz_lander_signals_state() == before;
    moonrockz_lander_signals_restore(lease);
    moonrockz_lander_signals_free(lease);
    return untouched;
}

// Takes the signals in a new process that sends itself one, and gives its status.
int moonrockz_lander_signals_test_one(int kind) { return in_child(kind, 0); }

// The same with two signals.
int moonrockz_lander_signals_test_two(int first, int second) { return in_child(first, second); }
