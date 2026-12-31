// What a test of the process signals needs from C.
#if defined(__unix__) || defined(__unix) || defined(unix) ||                   \
    (defined(__APPLE__) && defined(__MACH__))
#define _XOPEN_SOURCE 700
#include <signal.h>
#include <sys/wait.h>
#include <unistd.h>

int moonrockz_lander_signals_install(void);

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
#else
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