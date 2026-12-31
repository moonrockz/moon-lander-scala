// What a test of the process signals needs from C.
#if defined(__unix__) || defined(__unix) || defined(unix) ||                   \
    (defined(__APPLE__) && defined(__MACH__))
#define _XOPEN_SOURCE 700
#include <signal.h>
#include <sys/wait.h>
#include <unistd.h>

int moonrockz_lander_signals_install(void);
void moonrockz_lander_signals_restore(int lease);
void moonrockz_lander_signals_free(int lease);
unsigned int moonrockz_lander_signals_state(void);
int moonrockz_lander_signals_decide(unsigned int seen);

static int number_of(int kind) {
    return kind == 1 ? SIGINT : kind == 2 ? SIGTERM : SIGQUIT;
}

void moonrockz_lander_signals_test_send(int kind) {
    kill(getpid(), number_of(kind));
}

// 1 when the process has the default action for the signal.
int moonrockz_lander_signals_test_default(int kind) {
    struct sigaction now;
    return sigaction(number_of(kind), NULL, &now) == 0 && now.sa_handler == SIG_DFL;
}

// Takes the signals in a new process that sends itself two, and gives its status. The new process
// runs only C, as after a fork of a process with threads.
int moonrockz_lander_signals_test_two(int first, int second) {
    pid_t child = fork();
    if (child == 0) {
        if (moonrockz_lander_signals_install() < 0)
            _exit(99);
        raise(number_of(first));
        raise(number_of(second));
        _exit(98);
    }
    int status;
    if (child < 0 || waitpid(child, &status, 0) != child || !WIFEXITED(status))
        return -1;
    return WEXITSTATUS(status);
}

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
#else
int moonrockz_lander_signals_test_late(void) { return -1; }
void moonrockz_lander_signals_test_send(int kind) { (void)kind; }
int moonrockz_lander_signals_test_default(int kind) {
    (void)kind;
    return 0;
}
int moonrockz_lander_signals_test_two(int first, int second) {
    (void)first;
    (void)second;
    return -1;
}
#endif