package ru.hgd.sdlc.lab.runtime;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLong;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.StringArray;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.NativeLongByReference;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** A child created by libc, with the same three pipes expected by the ACP client. */
final class NativeAcpProcess extends Process {
    static final boolean MAC = Platform.isMac();
    static final int TERM = 15;
    static final int KILL = 9;
    private static final int DARWIN_CONT = 19;
    private static final int EINTR = 4;
    private static final int ESRCH = 3;
    private static final int F_SETFD = 2;
    private static final int FD_CLOEXEC = 1;
    private static final int LINUX_O_CLOEXEC = 02000000;
    private static final int SPAWN_SETPGROUP = 0x02;
    private static final int SPAWN_SETCGROUP = 0x100;
    private static final int DARWIN_START_SUSPENDED = 0x80;
    private static final int DARWIN_CLOEXEC_DEFAULT = 0x4000;
    private static final String TOKEN = "HGSDLC_LAB_ACP_LAUNCH_ID";
    private static final String ARGV_TAG = "hgsdlc-acp-";
    private static final LibC OS = Native.load(Platform.C_LIBRARY_NAME, LibC.class);

    private final int pid;
    private final Optional<ProcessHandle> handle;
    private final InputStream stdout;
    private final InputStream stderr;
    private final OutputStream stdin;
    private final CompletableFuture<Integer> exit = new CompletableFuture<>();

    private NativeAcpProcess(int pid, InputStream stdout, InputStream stderr, OutputStream stdin) {
        this.pid = pid;
        this.handle = ProcessHandle.of(pid);
        this.stdout = stdout;
        this.stderr = stderr;
        this.stdin = stdin;
        Thread.ofPlatform().daemon().name("acp-wait-" + pid).start(this::reap);
    }

    static NativeAcpProcess spawn(ProcessBuilder command, String launchId, Path cgroup) throws IOException {
        // Darwin uses opaque pointers. glibc stores both structures in caller-provided aligned memory.
        int storage = MAC ? Native.POINTER_SIZE : 512;
        try (var in = new Pipe(); var out = new Pipe(); var err = new Pipe();
             var attributes = new Memory(storage); var actions = new Memory(storage)) {
            check(OS.posix_spawnattr_init(attributes), "initialize spawn attributes");
            try {
                check(OS.posix_spawn_file_actions_init(actions), "initialize spawn file actions");
                try {
                    int pid = spawn(command, launchId, cgroup, attributes, actions, in.read, out.write, err.write);
                    return new NativeAcpProcess(pid, out.takeInput(), err.takeInput(), in.takeOutput());
                } finally {
                    OS.posix_spawn_file_actions_destroy(actions);
                }
            } finally {
                OS.posix_spawnattr_destroy(attributes);
            }
        }
    }

    private static int spawn(ProcessBuilder command, String launchId, Path cgroup, Pointer attributes, Pointer actions,
                             int stdin, int stdout, int stderr) throws IOException {
        check(OS.posix_spawnattr_setpgroup(attributes, 0), "set ACP process group");
        check(OS.posix_spawn_file_actions_adddup2(actions, stdin, 0), "connect ACP stdin");
        redirect(actions, command.redirectOutput(), stdout, 1);
        redirect(actions, command.redirectError(), stderr, 2);
        if (command.directory() != null) {
            check(OS.posix_spawn_file_actions_addchdir_np(actions, command.directory().toString()), "set process working directory");
        }

        int groupFd = -1;
        try {
            int flags = SPAWN_SETPGROUP;
            if (MAC) {
                flags |= DARWIN_START_SUSPENDED | DARWIN_CLOEXEC_DEFAULT;
            } else {
                groupFd = open(cgroup);
                check(OS.posix_spawnattr_setcgroup_np(attributes, groupFd), "attach ACP to cgroup");
                check(OS.posix_spawn_file_actions_addclosefrom_np(actions, 3), "close inherited ACP descriptors");
                flags |= SPAWN_SETCGROUP;
            }
            check(OS.posix_spawnattr_setflags(attributes, (short) flags), "set ACP spawn flags");
            var args = command.command().toArray(String[]::new);
            String executable = args[0];
            // Darwin exposes argv of a suspended process even when its environment is hidden.
            if (MAC) args[0] = ARGV_TAG + launchId;
            command.environment().put(TOKEN, launchId);
            var env = command.environment().entrySet().stream().map(entry -> entry.getKey() + "=" + entry.getValue())
                    .toArray(String[]::new);
            var pid = new IntByReference();
            check(OS.posix_spawnp(pid, executable, actions, attributes, new StringArray(args), new StringArray(env)),
                    "start ACP via posix_spawnp");
            return pid.getValue();
        } finally {
            close(groupFd);
        }
    }

    private static void redirect(Pointer actions, ProcessBuilder.Redirect redirect, int pipe, int target) throws IOException {
        if (redirect.type() == ProcessBuilder.Redirect.Type.PIPE) {
            check(OS.posix_spawn_file_actions_adddup2(actions, pipe, target), "connect process output");
        } else if (redirect.type() == ProcessBuilder.Redirect.Type.WRITE || redirect.type() == ProcessBuilder.Redirect.Type.APPEND) {
            int create = MAC ? 0x200 : 0x40;
            int mode = redirect.type() == ProcessBuilder.Redirect.Type.APPEND ? (MAC ? 0x8 : 0x400) : (MAC ? 0x400 : 0x200);
            check(OS.posix_spawn_file_actions_addopen(actions, target, redirect.file().getAbsolutePath(), 1 | create | mode, 0600),
                    "open process output file");
        } else {
            throw new IOException("Unsupported native process redirection: " + redirect);
        }
    }

    static void resume(int pid) throws IOException {
        if (!signal(pid, DARWIN_CONT)) throw new IOException("ACP process exited before resuming");
    }

    static boolean signal(int pidOrNegativePgid, int signal) throws IOException {
        if (OS.kill(pidOrNegativePgid, signal) == 0) return true;
        int errno = Native.getLastError();
        if (errno == ESRCH) return false;
        throw error("signal ACP process or group " + pidOrNegativePgid, errno);
    }

    static int group(int pid) { return OS.getpgid(pid); }

    static boolean live(ProcessHandle process) {
        if (!process.isAlive()) return false;
        if (!MAC) return true;
        try (var info = new Memory(256)) {
            // PROC_PIDTBSDINFO pbi_status is the second uint32_t. SZOMB cannot write.
            return OS.proc_pidinfo(Math.toIntExact(process.pid()), 3, 0, info, (int) info.size()) <= 0 || info.getInt(4) != 5;
        }
    }

    static boolean matchesDarwinLaunch(int pid, String launchId) {
        // CTL_KERN, KERN_PROCARGS2, pid. The data contains NUL-delimited argv and environment.
        int[] mib = {1, 49, pid};
        var size = new NativeLongByReference();
        if (OS.sysctl(mib, mib.length, null, size, null, new NativeLong(0)) != 0 || size.getValue().longValue() <= 0) return false;
        try (var data = new Memory(size.getValue().longValue())) {
            if (OS.sysctl(mib, mib.length, data, size, null, new NativeLong(0)) != 0) return false;
            byte[] raw = data.getByteArray(0, size.getValue().intValue());
            String argvAndEnvironment = new String(raw, StandardCharsets.UTF_8);
            for (String part : argvAndEnvironment.split("\\x00")) {
                if (part.equals(ARGV_TAG + launchId) || part.equals(TOKEN + "=" + launchId)) return true;
            }
            return false;
        }
    }

    static int open(Path path) throws IOException {
        int fd = OS.open(path.toString(), 0);
        if (fd < 0) throw error("open " + path, Native.getLastError());
        try {
            closeOnExec(fd);
            return fd;
        } catch (IOException failure) {
            close(fd);
            throw failure;
        }
    }

    static void lockExclusive(int fd) throws IOException {
        while (OS.flock(fd, 2) != 0) {
            int errno = Native.getLastError();
            if (errno != EINTR) throw error("lock legacy ACP launch", errno);
        }
    }

    static void close(int fd) { if (fd >= 0) OS.close(fd); }

    private static void closeOnExec(int fd) throws IOException {
        if (OS.fcntl(fd, F_SETFD, FD_CLOEXEC) < 0) throw error("set FD_CLOEXEC", Native.getLastError());
    }

    private static void check(int errno, String operation) throws IOException {
        if (errno != 0) throw error(operation, errno);
    }

    private static IOException error(String operation, int errno) {
        return new IOException(operation + ": " + OS.strerror(errno) + " (errno " + errno + ")");
    }

    private void reap() {
        var status = new IntByReference();
        int result;
        do {
            result = OS.waitpid(pid, status, 0);
        } while (result < 0 && Native.getLastError() == EINTR);
        if (result != pid) {
            exit.completeExceptionally(error("wait for ACP process " + pid, Native.getLastError()));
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
    @Override public int waitFor() throws InterruptedException {
        try { return exit.get(); }
        catch (ExecutionException ex) { throw new IllegalStateException(ex.getCause()); }
    }
    @Override public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
        try { exit.get(timeout, unit); return true; }
        catch (TimeoutException ex) { return false; }
        catch (ExecutionException ex) { throw new IllegalStateException(ex.getCause()); }
    }
    @Override public int exitValue() {
        if (isAlive()) throw new IllegalThreadStateException("ACP process is still alive");
        return exit.join();
    }
    @Override public CompletableFuture<Process> onExit() { return exit.thenApply(code -> this); }
    @Override public ProcessHandle toHandle() {
        return handle.orElseThrow(() -> new IllegalStateException("ACP process already exited: " + pid));
    }
    @Override public void destroy() {
        if (isAlive()) handle.ifPresent(ProcessHandle::destroy);
    }
    @Override public Process destroyForcibly() {
        if (isAlive()) handle.ifPresent(ProcessHandle::destroyForcibly);
        return this;
    }
    @Override public boolean supportsNormalTermination() { return true; }

    private static final class Pipe implements AutoCloseable {
        private int read;
        private int write;

        private Pipe() throws IOException {
            int[] descriptors = new int[2];
            if ((MAC ? OS.pipe(descriptors) : OS.pipe2(descriptors, LINUX_O_CLOEXEC)) < 0) {
                throw error("open ACP pipe", Native.getLastError());
            }
            read = descriptors[0];
            write = descriptors[1];
            if (MAC) {
                try {
                    closeOnExec(read);
                    closeOnExec(write);
                } catch (IOException failure) {
                    close();
                    throw failure;
                }
            }
        }

        InputStream takeInput() {
            var input = new PipeInput(read);
            read = -1;
            return input;
        }

        OutputStream takeOutput() {
            var output = new PipeOutput(write);
            write = -1;
            return output;
        }

        @Override public void close() {
            NativeAcpProcess.close(read);
            NativeAcpProcess.close(write);
        }
    }

    private static final class PipeInput extends InputStream {
        private int fd;
        private PipeInput(int fd) { this.fd = fd; }
        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) == -1 ? -1 : one[0] & 0xff;
        }
        @Override public synchronized int read(byte[] bytes, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, bytes.length);
            if (length == 0) return 0;
            if (fd < 0) throw new IOException("ACP pipe closed");
            try (var data = new Memory(length)) {
                long count;
                do {
                    count = OS.read(fd, data, new NativeLong(length)).longValue();
                } while (count < 0 && Native.getLastError() == EINTR);
                if (count < 0) throw error("read ACP pipe", Native.getLastError());
                if (count == 0) return -1;
                data.read(0, bytes, offset, (int) count);
                return (int) count;
            }
        }
        @Override public synchronized void close() { NativeAcpProcess.close(fd); fd = -1; }
    }

    private static final class PipeOutput extends OutputStream {
        private int fd;
        private PipeOutput(int fd) { this.fd = fd; }
        @Override public void write(int value) throws IOException { write(new byte[] {(byte) value}); }
        @Override public synchronized void write(byte[] bytes, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, bytes.length);
            if (length == 0) return;
            if (fd < 0) throw new IOException("ACP pipe closed");
            try (var data = new Memory(length)) {
                data.write(0, bytes, offset, length);
                int written = 0;
                while (written < length) {
                    long count = OS.write(fd, data.share(written), new NativeLong(length - written)).longValue();
                    if (count < 0 && Native.getLastError() == EINTR) continue;
                    if (count <= 0) throw error("write ACP pipe", Native.getLastError());
                    written += (int) count;
                }
            }
        }
        @Override public synchronized void close() { NativeAcpProcess.close(fd); fd = -1; }
    }

    private interface LibC extends Library {
        int posix_spawnattr_init(Pointer attributes);
        int posix_spawnattr_destroy(Pointer attributes);
        int posix_spawnattr_setflags(Pointer attributes, short flags);
        int posix_spawnattr_setpgroup(Pointer attributes, int group);
        int posix_spawnattr_setcgroup_np(Pointer attributes, int fd);
        int posix_spawn_file_actions_init(Pointer actions);
        int posix_spawn_file_actions_destroy(Pointer actions);
        int posix_spawn_file_actions_adddup2(Pointer actions, int source, int target);
        int posix_spawn_file_actions_addopen(Pointer actions, int target, String path, int flags, int mode);
        int posix_spawn_file_actions_addchdir_np(Pointer actions, String directory);
        int posix_spawn_file_actions_addclosefrom_np(Pointer actions, int first);
        int posix_spawnp(IntByReference pid, String executable, Pointer actions, Pointer attributes,
                         StringArray arguments, StringArray environment);
        int pipe(int[] descriptors);
        int pipe2(int[] descriptors, int flags);
        int fcntl(int fd, int operation, Object... arguments);
        int open(String path, int flags, Object... arguments);
        int close(int fd);
        int flock(int fd, int operation);
        NativeLong read(int fd, Pointer data, NativeLong count);
        NativeLong write(int fd, Pointer data, NativeLong count);
        int kill(int pid, int signal);
        int getpgid(int pid);
        int waitpid(int pid, IntByReference status, int flags);
        int sysctl(int[] mib, int count, Pointer data, NativeLongByReference size, Pointer update, NativeLong length);
        int proc_pidinfo(int pid, int flavor, long arg, Pointer data, int length);
        String strerror(int errno);
    }
}
