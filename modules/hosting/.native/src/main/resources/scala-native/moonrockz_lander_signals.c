// The process signals of moon-lander-hosting: SIGINT, SIGTERM and SIGQUIT on a POSIX platform, and
// the console events Ctrl+C, close and Ctrl+Break on Windows.
//
// The first signal of a lease goes through a pipe to the thread that waits for it. A second one ends
// the process inside the handler, with the status of that second signal, so it works while the
// program runs code that never yields. A POSIX handler does only async-signal-safe work. Windows
// runs its handler in a thread of its own.
//
// Kinds: 0 none, 1 Interrupt, 2 Terminate, 3 Quit. ProcessSignals.scala has the same numbers.
#ifndef _WIN32
// The compiler gets a strict C standard, which hides the POSIX names without this.
#define _XOPEN_SOURCE 700
#endif
#include <stdatomic.h>

// The one state of the signals: the number of the lease and its phase in one atomic value, so a
// handler that runs late can never act for another lease.
enum { FREE = 0, LISTENING = 1, STOPPING = 2, RELEASING = 3 };
static atomic_uint state = FREE;
static unsigned int with(unsigned int lease, unsigned int phase) {
    return lease << 2 | phase;
}

// What each platform has: one pipe for the life of the process, and its three actions. A message of
// the pipe is a lease and a kind, in the form of `state`.
static int make_pipe(void);
static void send_message(unsigned int message);
// 1 when a message came, and 0 when the pipe gives no more.
static int receive_message(unsigned int *message);
// Put the actions of this source in place: 0, or -1 when that failed and nothing is in place.
static int add_actions(void);
static void remove_actions(void);

static int status_of(unsigned int kind) {
    return kind == 1 ? 130 : kind == 2 ? 143 : kind == 3 ? 131 : 1;
}

unsigned int moonrockz_lander_signals_state(void) { return atomic_load(&state); }

// What one signal does: 0 nothing, 1 ask for a stop, 2 end the process. `seen` is the state that
// its handler read. The system can stop a handler after that read, and a new lease can start
// before it goes on. A signal of the old lease then does nothing to the new one.
int moonrockz_lander_signals_decide(unsigned int seen) {
    unsigned int lease = seen >> 2;
    unsigned int now = seen;
    while (now == with(lease, LISTENING)) {
        if (atomic_compare_exchange_weak(&state, &now, with(lease, STOPPING)))
            return 1;
    }
    return now == with(lease, STOPPING) ? 2 : 0;
}

int moonrockz_lander_signals_install(void) {
    unsigned int now = atomic_load(&state);
    if ((now & 3) != FREE)
        return -1;
    // 29 bits, so the number is never negative and `with` loses nothing.
    unsigned int lease = ((now >> 2) + 1) & 0x1fffffff;
    // Nothing is handled yet: the phase only keeps another lease out until the actions are in place.
    if (!atomic_compare_exchange_strong(&state, &now, with(lease, RELEASING)))
        return -1;
    if (make_pipe() == 0) {
        // The lease listens before the first action is in place, so no signal is lost.
        atomic_store(&state, with(lease, LISTENING));
        if (add_actions() == 0)
            return (int)lease;
    }
    atomic_store(&state, with(lease, FREE));
    return -1;
}

int moonrockz_lander_signals_await(int lease) {
    unsigned int message;
    while (receive_message(&message)) {
        // A handler of an earlier lease can write after that lease ended.
        if (message >> 2 == (unsigned int)lease)
            return (int)(message & 3);
    }
    return 0;
}

void moonrockz_lander_signals_restore(int lease) {
    // A signal that comes from here on does nothing.
    atomic_store(&state, with((unsigned int)lease, RELEASING));
    remove_actions();
    send_message(with((unsigned int)lease, 0));
}

void moonrockz_lander_signals_free(int lease) {
    atomic_store(&state, with((unsigned int)lease, FREE));
}

#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#include <windows.h>

static HANDLE reader = NULL;
static HANDLE writer = NULL;

static int make_pipe(void) {
    // No handle is inherited, because the call gets no security attributes.
    return reader != NULL || CreatePipe(&reader, &writer, NULL, 0) ? 0 : -1;
}

static void send_message(unsigned int message) {
    DWORD count;
    WriteFile(writer, &message, sizeof message, &count, NULL);
}

static int receive_message(unsigned int *message) {
    DWORD count;
    return ReadFile(reader, message, sizeof *message, &count, NULL) && count == sizeof *message;
}

static unsigned int kind_of(DWORD event) {
    return event == CTRL_C_EVENT ? 1 : event == CTRL_CLOSE_EVENT ? 2 : event == CTRL_BREAK_EVENT ? 3 : 0;
}

// The events of a logoff and of a shutdown keep the action that they had.
BOOL WINAPI moonrockz_lander_signals_on_event(DWORD event) {
    unsigned int kind = kind_of(event);
    if (kind == 0)
        return FALSE;
    unsigned int seen = moonrockz_lander_signals_state();
    int action = moonrockz_lander_signals_decide(seen);
    if (action == 1)
        send_message(with(seen >> 2, kind));
    else if (action == 2)
        // As _exit: no work of a DLL or of the C runtime, which could wait for a lock.
        TerminateProcess(GetCurrentProcess(), (UINT)status_of(kind));
    // Windows ends the process when the handler of a close returns. The run stops while this waits,
    // until the process ends or the time limit of Windows is over.
    if (event == CTRL_CLOSE_EVENT)
        Sleep(INFINITE);
    return TRUE;
}

static int add_actions(void) {
    // A process that started in a process group of its own ignores Ctrl+C until this call.
    SetConsoleCtrlHandler(NULL, FALSE);
    return SetConsoleCtrlHandler(moonrockz_lander_signals_on_event, TRUE) ? 0 : -1;
}

static void remove_actions(void) {
    SetConsoleCtrlHandler(moonrockz_lander_signals_on_event, FALSE);
}
#else
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <string.h>
#include <unistd.h>

static int ends[2] = {-1, -1};

static const int handled[3] = {SIGINT, SIGTERM, SIGQUIT};
static struct sigaction before[3];

static unsigned int kind_of(int number) {
    return number == SIGINT ? 1 : number == SIGTERM ? 2 : number == SIGQUIT ? 3 : 0;
}

static int make_pipe(void) {
    if (ends[0] >= 0)
        return 0;
    if (pipe(ends) != 0) {
        ends[0] = ends[1] = -1;
        return -1;
    }
    fcntl(ends[0], F_SETFD, FD_CLOEXEC);
    fcntl(ends[1], F_SETFD, FD_CLOEXEC);
    return 0;
}

static void send_message(unsigned int message) {
    int saved = errno;
    while (write(ends[1], &message, sizeof message) < 0 && errno == EINTR) {
    }
    errno = saved;
}

static int receive_message(unsigned int *message) {
    ssize_t count;
    do
        count = read(ends[0], message, sizeof *message);
    while (count < 0 && errno == EINTR);
    return count == (ssize_t)sizeof *message;
}

static void on_signal(int number) {
    unsigned int kind = kind_of(number);
    unsigned int seen = moonrockz_lander_signals_state();
    int action = moonrockz_lander_signals_decide(seen);
    if (action == 1)
        send_message(with(seen >> 2, kind));
    else if (action == 2)
        _exit(status_of(kind));
}

static void put_back(int count) {
    for (int i = 0; i < count; i++)
        sigaction(handled[i], &before[i], NULL);
}

static int add_actions(void) {
    struct sigaction action;
    memset(&action, 0, sizeof action);
    action.sa_handler = on_signal;
    action.sa_flags = SA_RESTART;
    sigemptyset(&action.sa_mask);
    for (int i = 0; i < 3; i++)
        sigaddset(&action.sa_mask, handled[i]);
    for (int i = 0; i < 3; i++) {
        if (sigaction(handled[i], &action, &before[i]) != 0) {
            // A signal that comes from here on does nothing.
            atomic_store(&state, atomic_load(&state) | RELEASING);
            put_back(i);
            return -1;
        }
    }
    return 0;
}

static void remove_actions(void) { put_back(3); }
#endif
