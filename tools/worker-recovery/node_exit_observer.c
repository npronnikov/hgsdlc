#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <inttypes.h>
#include <limits.h>
#include <linux/nsfs.h>
#include <poll.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

struct process_status {
    char name[16];
    int pids[3];
    int depth;
};

static void refuse(const char *message)
{
    fprintf(stderr, "Node exit observer refused: %s\n", message);
    exit(EXIT_FAILURE);
}

static int parse_pid(const char *value)
{
    char *end;
    errno = 0;
    long pid = strtol(value, &end, 10);
    if (errno || *end || pid < 1 || pid > INT_MAX)
        return -1;
    return (int)pid;
}

static bool proc_read(int process, const char *name, char *buffer, size_t capacity)
{
    int fd = openat(process, name, O_RDONLY | O_CLOEXEC);
    if (fd < 0)
        return false;
    size_t length = 0;
    while (length < capacity - 1) {
        ssize_t count = read(fd, buffer + length, capacity - 1 - length);
        if (count < 0 && errno == EINTR)
            continue;
        if (count <= 0) {
            close(fd);
            buffer[length] = '\0';
            return count == 0 && length > 0;
        }
        length += (size_t)count;
    }
    close(fd);
    return false;
}

static bool process_status(int process, struct process_status *status)
{
    char buffer[8192];
    if (!proc_read(process, "status", buffer, sizeof(buffer)))
        return false;
    char *next;
    for (char *line = strtok_r(buffer, "\n", &next); line; line = strtok_r(NULL, "\n", &next)) {
        if (strncmp(line, "Name:", 5) == 0)
            sscanf(line + 5, "%15s", status->name);
        if (strncmp(line, "NSpid:", 6) == 0) {
            char extra;
            status->depth = sscanf(line + 6, "%d %d %d %c",
                                   &status->pids[0], &status->pids[1], &status->pids[2], &extra);
        }
    }
    return status->name[0] && (status->depth == 2 || status->depth == 3);
}

static bool start_time(int process, uintmax_t *time)
{
    char buffer[4096];
    if (!proc_read(process, "stat", buffer, sizeof(buffer)))
        return false;
    // comm is parenthesized and can contain whitespace and right parentheses.
    char *comm_end = strrchr(buffer, ')');
    if (!comm_end || comm_end[1] != ' ')
        return false;
    char *next;
    char *value = strtok_r(comm_end + 2, " ", &next);
    for (int field = 3; field < 22 && value; field++)
        value = strtok_r(NULL, " ", &next);
    if (!value || *value < '0' || *value > '9')
        return false;
    char *end;
    errno = 0;
    *time = strtoumax(value, &end, 10);
    return !errno && !*end;
}

static int pin_live_process(int process, int pid)
{
    uintmax_t before, after;
    if (!start_time(process, &before))
        return -1;
    int fd = (int)syscall(SYS_pidfd_open, pid, 0);
    if (fd < 0)
        return -1;
    struct pollfd watched = { .fd = fd, .events = POLLIN };
    if (!start_time(process, &after) || after != before || poll(&watched, 1, 0) != 0) {
        close(fd);
        return -1;
    }
    return fd;
}

static int open_process(int proc, const char *pid)
{
    return openat(proc, pid, O_PATH | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
}

static bool same_namespace(int first, int second)
{
    struct stat one, two;
    return fstat(first, &one) == 0 && fstat(second, &two) == 0
        && one.st_dev == two.st_dev && one.st_ino == two.st_ino;
}

static bool direct_child_namespace(int process, int node_namespace, const char *expected)
{
    int worker_namespace = openat(process, "ns/pid", O_RDONLY | O_CLOEXEC);
    if (worker_namespace < 0)
        return false;
    struct stat metadata;
    char identity[64];
    bool exact = fstat(worker_namespace, &metadata) == 0;
    if (exact) {
        snprintf(identity, sizeof(identity), "pid:[%ju]", (uintmax_t)metadata.st_ino);
        exact = strcmp(identity, expected) == 0;
    }
    int parent = exact ? ioctl(worker_namespace, NS_GET_PARENT) : -1;
    bool child = parent >= 0 && same_namespace(parent, node_namespace);
    if (parent >= 0)
        close(parent);
    close(worker_namespace);
    return child;
}

static int find_worker(int proc, int worker_pid, int node_namespace, const char *expected)
{
    DIR *processes = fdopendir(dup(proc));
    if (!processes)
        return -1;
    struct dirent *entry;
    int witness = -1;
    while ((entry = readdir(processes))) {
        int pid = parse_pid(entry->d_name);
        if (pid < 1)
            continue;
        int process = open_process(proc, entry->d_name);
        if (process < 0)
            continue;
        struct process_status status = {0};
        if (process_status(process, &status) && strcmp(status.name, "tini") == 0
            && status.depth == 3 && status.pids[0] == pid && status.pids[1] == worker_pid
            && status.pids[2] == 1 && direct_child_namespace(process, node_namespace, expected))
            witness = pin_live_process(process, pid);
        close(process);
        if (witness >= 0)
            break;
    }
    closedir(processes);
    return witness;
}

static int poll_witnesses(struct pollfd watches[], int timeout)
{
    int result;
    do {
        result = poll(watches, 3, timeout);
    } while (result < 0 && errno == EINTR);
    if (result < 0)
        refuse("cannot poll the process handles");
    return result;
}

static void confirm_while_alive(struct pollfd watches[])
{
    const char request[] = "CONFIRM\n";
    for (size_t position = 0; position < sizeof(request) - 1; position++) {
        char actual;
        if (poll_witnesses(watches, 30000) == 0 || watches[0].revents || watches[1].revents
            || !(watches[2].revents & POLLIN) || read(STDIN_FILENO, &actual, 1) != 1
            || actual != request[position])
            refuse("lost a live witness or the operator before confirmation");
    }
    poll_witnesses(watches, 0);
    if (watches[0].revents || watches[1].revents || watches[2].revents)
        refuse("lost a live witness or the operator before confirmation");
}

static void wait_for_exit(struct pollfd watches[])
{
    while (watches[0].fd >= 0 || watches[1].fd >= 0) {
        poll_witnesses(watches, -1);
        if (watches[2].revents)
            refuse("operator disconnected");
        for (size_t index = 0; index < 2; index++) {
            short events = watches[index].revents;
            if (!events)
                continue;
            if (!(events & POLLIN) || (events & (POLLERR | POLLNVAL)))
                refuse("lost a process handle without observing its exit");
            close(watches[index].fd);
            watches[index].fd = -1;
        }
    }
}

static void signal_operator(const char *message)
{
    if (puts(message) == EOF || fflush(stdout) == EOF)
        refuse("cannot report to the operator");
}

int main(int argc, char **argv)
{
    if (argc != 4)
        refuse("expected node host PID, CRI worker PID and worker namespace");
    int node_pid = parse_pid(argv[1]);
    int worker_pid = parse_pid(argv[2]);
    if (node_pid <= 1 || worker_pid <= 1)
        refuse("invalid process IDs");

    int proc = open("/proc", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    int process = open_process(proc, argv[1]);
    struct process_status status = {0};
    if (process < 0 || !process_status(process, &status) || status.depth != 2
        || status.pids[0] != node_pid || status.pids[1] != 1)
        refuse("Docker node process is not the expected namespace init");

    int node = pin_live_process(process, node_pid);
    int namespace = openat(process, "ns/pid", O_RDONLY | O_CLOEXEC);
    close(process);
    if (node < 0 || namespace < 0)
        refuse("cannot pin the live Docker node init");
    int worker = find_worker(proc, worker_pid, namespace, argv[3]);
    close(proc);
    close(namespace);
    if (worker < 0)
        refuse("cannot pin the exact Tini init in a direct child PID namespace");

    struct pollfd watches[] = {
        { .fd = node, .events = POLLIN },
        { .fd = worker, .events = POLLIN },
        { .fd = STDIN_FILENO, .events = POLLIN },
    };
    poll_witnesses(watches, 0);
    if (watches[0].revents || watches[1].revents)
        refuse("namespace init exited while opening process handles");
    signal_operator("READY");
    confirm_while_alive(watches);
    signal_operator("ARMED");
    wait_for_exit(watches);
    signal_operator("EXITED");
    return EXIT_SUCCESS;
}
