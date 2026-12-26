package ru.hgd.sdlc.adapters.plugin.shared;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLong;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.StringArray;
import com.sun.jna.ptr.IntByReference;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** The native child owns the same pipes and exit contract as the other Process implementations. */
final class PosixChildProcess extends Process {
    static final String LAUNCH_ENV = "HGSDLC_PROCESS_LAUNCH_ID";
    static final String LAUNCH_ARG = "hgsdlc-process-";
    static final String ANCHOR_ARG = "hgsdlc-process-anchor-";
    private static final String DARWIN_LAUNCHER = """
            /bin/bash -c 'exec -a "$0" /bin/sleep 2147483647' "$1" </dev/null >/dev/null 2>&1 &
            shift
            exec "$@"
            """;

    private static final boolean MAC = Platform.isMac();
    private static final int EINTR = 4;
    private static final int ESRCH = 3;
    private static final int SIGCONT_DARWIN = 19;
    private static final int SPAWN_SETPGROUP = 0x02;
    private static final int SPAWN_SETSIGDEF = 0x04;
    private static final int SPAWN_SETSIGMASK = 0x08;
    private static final int DARWIN_SUSPENDED = 0x80;
    private static final int DARWIN_CLOEXEC_DEFAULT = 0x4000;
    private static final int LINUX_SPAWN_SETCGROUP = 0x100;
    private static final LibC OS = Native.load(Platform.C_LIBRARY_NAME, LibC.class);

    private final int pid;
    private final Optional<ProcessHandle> handle;
    private final InputStream stdout;
    private final InputStream stderr;
    private final OutputStream stdin;
    private final CompletableFuture<Integer> exit = new CompletableFuture<>();

    private PosixChildProcess(int pid, InputStream stdout, InputStream stderr, OutputStream stdin) {
        this.pid = pid;
        this.handle = ProcessHandle.of(pid);
        this.stdout = stdout;
        this.stderr = stderr;
        this.stdin = stdin;
        Thread.ofPlatform().daemon().name("worker-process-wait-" + pid).start(this::reap);
    }

    static PosixChildProcess spawn(ProcessExecutionRequest request, UUID launchId, Path cgroup) throws IOException {
        if ((!MAC && !Platform.isLinux()) || (MAC && cgroup != null) || (Platform.isLinux() && cgroup == null)) {
            throw new IOException("Managed POSIX spawn requires macOS process groups or a Linux cgroup");
        }
        // Darwin uses pointers to opaque attributes. glibc uses caller-provided aligned storage.
        int storage = MAC ? Native.POINTER_SIZE : 512;
        try (var in = new Pipe();
             var out = request.stdoutPath() == null ? new Pipe() : null;
             var err = request.stderrPath() == null ? new Pipe() : null;
             var attributes = new Memory(storage); var actions = new Memory(storage)) {
            check(OS.posix_spawnattr_init(attributes), "initialize process attributes");
            try {
                check(OS.posix_spawn_file_actions_init(actions), "initialize process file actions");
                try {
                    int pid = spawn(request, launchId, cgroup, attributes, actions, in, out, err);
                    return new PosixChildProcess(pid,
                            out == null ? InputStream.nullInputStream() : out.takeInput(),
                            err == null ? InputStream.nullInputStream() : err.takeInput(), in.takeOutput());
                } finally {
                    OS.posix_spawn_file_actions_destroy(actions);
                }
            } finally {
                OS.posix_spawnattr_destroy(attributes);
            }
        }
    }

    private static int spawn(ProcessExecutionRequest request, UUID launchId, Path cgroup, Pointer attributes,
            Pointer actions, Pipe in, Pipe out, Pipe err) throws IOException {
        check(OS.posix_spawnattr_setpgroup(attributes, 0), "set process group");
        resetSignals(attributes);
        check(OS.posix_spawn_file_actions_adddup2(actions, in.readFd, 0), "connect process stdin");
        redirect(actions, request.stdoutPath(), out, 1);
        redirect(actions, request.stderrPath(), err, 2);
        check(OS.posix_spawn_file_actions_addchdir_np(actions, request.workingDirectory().toString()),
                "set process working directory");

        int groupFd = -1;
        try {
            int flags = SPAWN_SETPGROUP | SPAWN_SETSIGDEF | SPAWN_SETSIGMASK;
            if (MAC) {
                flags |= DARWIN_SUSPENDED | DARWIN_CLOEXEC_DEFAULT;
            } else {
                groupFd = OS.open(cgroup.toString(), 02000000);
                if (groupFd < 0) {
                    throw osError("open managed cgroup", Native.getLastError());
                }
                check(OS.posix_spawnattr_setcgroup_np(attributes, groupFd), "attach process to its cgroup");
                check(OS.posix_spawn_file_actions_addclosefrom_np(actions, 3), "close inherited descriptors");
                flags |= LINUX_SPAWN_SETCGROUP;
            }
            check(OS.posix_spawnattr_setflags(attributes, (short) flags), "set process spawn flags");
            var arguments = new ArrayList<String>();
            if (MAC) {
                // System binaries can hide their environment. The anchor keeps a visible marker in this group.
                arguments.addAll(java.util.List.of("/bin/sh", "-c", DARWIN_LAUNCHER,
                        LAUNCH_ARG + launchId, ANCHOR_ARG + launchId));
            }
            arguments.addAll(request.command());
            var environment = new HashMap<>(request.environment());
            environment.remove(ChildProcessEnvironment.SUPERVISOR_NONCE);
            environment.put(LAUNCH_ENV, launchId.toString());
            String[] envp = environment.entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue())
                    .toArray(String[]::new);
            var pid = new IntByReference();
            check(OS.posix_spawnp(pid, arguments.getFirst(), actions, attributes,
                    new StringArray(arguments.toArray(String[]::new)), new StringArray(envp)), "start managed process");
            return pid.getValue();
        } catch (UnsatisfiedLinkError unavailable) {
            throw new IOException("Required POSIX spawn functions are unavailable", unavailable);
        } finally {
            closeFd(groupFd);
        }
    }

    private static void resetSignals(Pointer attributes) throws IOException {
        try (var signals = new Memory(128)) {
            check(OS.sigemptyset(signals), "initialize process signal mask");
            check(OS.posix_spawnattr_setsigmask(attributes, signals), "unblock process signals");
            for (int signal : new int[]{2, 13, 15}) {
                check(OS.sigaddset(signals, signal), "restore process signal handler");
            }
            check(OS.posix_spawnattr_setsigdefault(attributes, signals), "apply default process signal handlers");
        }
    }

    private static void redirect(Pointer actions, Path path, Pipe pipe, int targetFd) throws IOException {
        if (path == null) {
            check(OS.posix_spawn_file_actions_adddup2(actions, pipe.writeFd, targetFd), "connect process output");
            return;
        }
        int createAndTruncate = MAC ? 0x200 | 0x400 : 0x40 | 0x200;
        check(OS.posix_spawn_file_actions_addopen(actions, targetFd, path.toString(), 1 | createAndTruncate, 0600),
                "redirect process output");
    }

    void resumeSuspended() throws IOException {
        if (OS.kill(pid, SIGCONT_DARWIN) != 0) {
            throw osError("resume the identified child", Native.getLastError());
        }
    }

    static int processGroup(int pid) {
        return OS.getpgid(pid);
    }

    private void reap() {
        var status = new IntByReference();
        int result;
        do {
            result = OS.waitpid(pid, status, 0);
        } while (result < 0 && Native.getLastError() == EINTR);
        if (result != pid) {
            exit.completeExceptionally(osError("reap managed child", Native.getLastError()));
            return;
        }
        int signal = status.getValue() & 0x7f;
        exit.complete(signal == 0 ? (status.getValue() >>> 8) & 0xff : 128 + signal);
    }

    @Override public long pid() { return pid; }
    @Override public InputStream getInputStream() { return stdout; }
    @Override public InputStream getErrorStream() { return stderr; }
    @Override public OutputStream getOutputStream() { return stdin; }
    @Override public boolean isAlive() { return !exit.isDone(); }
    @Override public boolean supportsNormalTermination() { return true; }
    @Override public CompletableFuture<Process> onExit() { return exit.thenApply(code -> this); }

    @Override
    public ProcessHandle toHandle() {
        return handle.orElseThrow(() -> new IllegalStateException("Managed process handle was unavailable"));
    }

    @Override
    public int waitFor() throws InterruptedException {
        try {
            return exit.get();
        } catch (ExecutionException ex) {
            throw new IllegalStateException(ex.getCause());
        }
    }

    @Override
    public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
        try {
            exit.get(timeout, unit);
            return true;
        } catch (TimeoutException pending) {
            return false;
        } catch (ExecutionException ex) {
            throw new IllegalStateException(ex.getCause());
        }
    }

    @Override
    public int exitValue() {
        if (isAlive()) {
            throw new IllegalThreadStateException("Managed process is still alive");
        }
        return exit.join();
    }

    @Override
    public void destroy() {
        if (isAlive()) {
            handle.ifPresent(ProcessHandle::destroy);
        }
    }

    @Override
    public Process destroyForcibly() {
        if (isAlive()) {
            handle.ifPresent(ProcessHandle::destroyForcibly);
        }
        return this;
    }

    private static void closeFd(int fd) {
        if (fd >= 0) {
            OS.close(fd);
        }
    }

    private static void check(int result, String operation) throws IOException {
        if (result != 0) {
            throw osError(operation, result < 0 ? Native.getLastError() : result);
        }
    }

    private static IOException osError(String operation, int errno) {
        String cause = errno == ESRCH ? "process is no longer present" : OS.strerror(errno);
        return new IOException(operation + ": " + cause + " (errno " + errno + ")");
    }

    private static final class Pipe implements AutoCloseable {
        private int readFd;
        private int writeFd;

        private Pipe() throws IOException {
            int[] descriptors = new int[2];
            int result = MAC ? OS.pipe(descriptors) : OS.pipe2(descriptors, 02000000);
            check(result, "create a process pipe");
            readFd = descriptors[0];
            writeFd = descriptors[1];
            if (MAC) {
                try {
                    check(OS.fcntl(readFd, 2, 1), "mark pipe read end close-on-exec");
                    check(OS.fcntl(writeFd, 2, 1), "mark pipe write end close-on-exec");
                } catch (IOException failure) {
                    close();
                    throw failure;
                }
            }
        }

        private InputStream takeInput() {
            var stream = new PipeInput(readFd);
            readFd = -1;
            return stream;
        }

        private OutputStream takeOutput() {
            var stream = new PipeOutput(writeFd);
            writeFd = -1;
            return stream;
        }

        @Override public void close() {
            closeFd(readFd);
            closeFd(writeFd);
        }
    }

    private static final class PipeInput extends InputStream {
        private int fd;

        private PipeInput(int fd) {
            this.fd = fd;
        }

        @Override
        public int read() throws IOException {
            var one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public synchronized int read(byte[] bytes, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, bytes.length);
            if (length == 0) {
                return 0;
            }
            if (fd < 0) {
                throw new IOException("Process input pipe is closed");
            }
            try (var buffer = new Memory(length)) {
                long count;
                do {
                    count = OS.read(fd, buffer, new NativeLong(length)).longValue();
                } while (count < 0 && Native.getLastError() == EINTR);
                if (count < 0) {
                    throw osError("read process pipe", Native.getLastError());
                }
                if (count == 0) {
                    return -1;
                }
                buffer.read(0, bytes, offset, (int) count);
                return (int) count;
            }
        }

        @Override public synchronized void close() {
            closeFd(fd);
            fd = -1;
        }
    }

    private static final class PipeOutput extends OutputStream {
        private int fd;

        private PipeOutput(int fd) {
            this.fd = fd;
        }

        @Override
        public void write(int value) throws IOException {
            write(new byte[]{(byte) value}, 0, 1);
        }

        @Override
        public synchronized void write(byte[] bytes, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, bytes.length);
            if (length == 0) {
                return;
            }
            if (fd < 0) {
                throw new IOException("Process output pipe is closed");
            }
            try (var buffer = new Memory(length)) {
                buffer.write(0, bytes, offset, length);
                int written = 0;
                while (written < length) {
                    long count = OS.write(fd, buffer.share(written), new NativeLong(length - written)).longValue();
                    if (count < 0 && Native.getLastError() == EINTR) {
                        continue;
                    }
                    if (count <= 0) {
                        throw osError("write process pipe", Native.getLastError());
                    }
                    written += (int) count;
                }
            }
        }

        @Override public synchronized void close() {
            closeFd(fd);
            fd = -1;
        }
    }

    private interface LibC extends Library {
        int posix_spawnattr_init(Pointer attributes);
        int posix_spawnattr_destroy(Pointer attributes);
        int posix_spawnattr_setflags(Pointer attributes, short flags);
        int posix_spawnattr_setpgroup(Pointer attributes, int group);
        int posix_spawnattr_setcgroup_np(Pointer attributes, int fd);
        int posix_spawnattr_setsigmask(Pointer attributes, Pointer mask);
        int posix_spawnattr_setsigdefault(Pointer attributes, Pointer signals);
        int posix_spawn_file_actions_init(Pointer actions);
        int posix_spawn_file_actions_destroy(Pointer actions);
        int posix_spawn_file_actions_adddup2(Pointer actions, int source, int target);
        int posix_spawn_file_actions_addopen(Pointer actions, int target, String path, int flags, int mode);
        int posix_spawn_file_actions_addchdir_np(Pointer actions, String directory);
        int posix_spawn_file_actions_addclosefrom_np(Pointer actions, int first);
        int posix_spawnp(IntByReference pid, String executable, Pointer actions, Pointer attributes,
                StringArray arguments, StringArray environment);
        int sigemptyset(Pointer signals);
        int sigaddset(Pointer signals, int signal);
        int pipe(int[] descriptors);
        int pipe2(int[] descriptors, int flags);
        int fcntl(int fd, int operation, Object... arguments);
        int open(String path, int flags, Object... arguments);
        int close(int fd);
        NativeLong read(int fd, Pointer buffer, NativeLong count);
        NativeLong write(int fd, Pointer buffer, NativeLong count);
        int kill(int pid, int signal);
        int getpgid(int pid);
        int waitpid(int pid, IntByReference status, int flags);
        String strerror(int errno);
    }
}
