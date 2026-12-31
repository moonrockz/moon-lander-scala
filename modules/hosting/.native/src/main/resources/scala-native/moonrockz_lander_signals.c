// The process signals of moon-lander-hosting on a POSIX platform.
//
// The first SIGINT, SIGTERM or SIGQUIT of a lease goes through a pipe to the thread that waits for
// it. A second one ends the process inside the handler, with the status of that second signal, so it
// works while the program runs code that never yields. The handler does only async-signal-safe work.
//
// Kinds: 0 none, 1 Interrupt, 2 Terminate, 3 Quit. ProcessSignals.scala has the same numbers.
#if defined(__unix__) || defined(__unix) || defined(unix) ||                   \
    (defined(__APPLE__) && defined(__MACH__))
// The compiler gets a strict C standard, which hides the POSIX names without this.
#define _XOPEN_SOURCE 700
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdatomic.h>
#include <string.h>
#include <unistd.h>

// The one state of the signals: the number of the lease and its phase in one atomic value, so a
// handler that runs late can never act for another lease.
enum { FREE = 0, LISTENING = 1, STOPPING = 2, RELEASING = 3 };
static atomic_uint state = FREE;
static unsigned int with(unsigned int lease, unsigned int phase) {
    return lease << 2 | phase;
}

// One pipe for the life of the process. A message is a lease and a kind, in the form of `state`.
static int ends[2] = {-1, -1};

static const int handled[3] = {SIGINT, SIGTERM, SIGQUIT};
static struct sigaction before[3];

static unsigned int kind_of(int number) {
    return number == SIGINT ? 1 : number == SIGTERM ? 2 : number == SIGQUIT ? 3 : 0;
}

static int status_of(unsigned int kind) {
    return kind == 1 ? 130 : kind == 2 ? 143 : kind == 3 ? 131 : 1;
}

static void send_message(unsigned int message) {
    int saved = errno;
    while (write(ends[1], &message, sizeof message) < 0 && errno == EINTR) {
    }
    errno = saved;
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

static void on_signal(int number) {
    unsigned int kind = kind_of(number);
    unsigned int seen = moonrockz_lander_signals_state();
    int action = moonrockz_lander_signals_decide(seen);
    if (action == 1)
        send_message(with(seen >> 2, kind));
    else if (action == 2)
        _exit(status_of(kind));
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

int moonrockz_lander_signals_install(void) {
    unsigned int now = atomic_load(&state);
    if ((now & 3) != FREE)
        return -1;
    // 29 bits, so the number is never negative and `with` loses nothing.
    unsigned int lease = ((now >> 2) + 1) & 0x1fffffff;
    // Nothing is handled yet: the phase only keeps another lease out until the actions are in place.
    if (!atomic_compare_exchange_strong(&state, &now, with(lease, RELEASING)))
        return -1;
    int added = 0;
    if (make_pipe() == 0) {
        struct sigaction action;
        memset(&action, 0, sizeof action);
        action.sa_handler = on_signal;
        action.sa_flags = SA_RESTART;
        sigemptyset(&action.sa_mask);
        for (int i = 0; i < 3; i++)
            sigaddset(&action.sa_mask, handled[i]);
        // The lease listens before the first action is in place, so no signal is lost.
        atomic_store(&state, with(lease, LISTENING));
        while (added < 3 && sigaction(handled[added], &action, &before[added]) == 0)
            added++;
        if (added == 3)
            return (int)lease;
    }
    atomic_store(&state, with(lease, RELEASING));
    while (added > 0) {
        added--;
        sigaction(handled[added], &before[added], NULL);
    }
    atomic_store(&state, with(lease, FREE));
    return -1;
}

int moonrockz_lander_signals_await(int lease) {
    unsigned int message;
    for (;;) {
        ssize_t count = read(ends[0], &message, sizeof message);
        if (count == (ssize_t)sizeof message) {
            // A handler of an earlier lease can write after that lease ended.
            if (message >> 2 == (unsigned int)lease)
                return (int)(message & 3);
        } else if (count >= 0 || errno != EINTR)
            return 0;
    }
}

void moonrockz_lander_signals_restore(int lease) {
    // A signal that comes from here on does nothing.
    atomic_store(&state, with((unsigned int)lease, RELEASING));
    for (int i = 0; i < 3; i++)
        sigaction(handled[i], &before[i], NULL);
    send_message(with((unsigned int)lease, 0));
}

void moonrockz_lander_signals_free(int lease) {
    atomic_store(&state, with((unsigned int)lease, FREE));
}
#else
// Windows has none of these. The adapter then refuses the signals and calls nothing else.
int moonrockz_lander_signals_install(void) { return -1; }

int moonrockz_lander_signals_await(int lease) {
    (void)lease;
    return 0;
}

void moonrockz_lander_signals_restore(int lease) { (void)lease; }

void moonrockz_lander_signals_free(int lease) { (void)lease; }
#endif
