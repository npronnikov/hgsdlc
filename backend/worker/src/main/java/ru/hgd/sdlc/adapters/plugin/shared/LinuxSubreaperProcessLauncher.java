package ru.hgd.sdlc.adapters.plugin.shared;

import com.fasterxml.jackson.databind.ObjectMapper;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController.StartUnconfirmedException;
import ru.hgd.sdlc.adapters.plugin.shared.SupervisorControlChannel.Frame;
import ru.hgd.sdlc.adapters.plugin.shared.SupervisorControlChannel.Kind;
import ru.hgd.sdlc.adapters.plugin.shared.SupervisorControlChannel.RootExit;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.Purpose;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static ru.hgd.sdlc.adapters.plugin.shared.SupervisorControlChannel.after;
import static ru.hgd.sdlc.adapters.plugin.shared.SupervisorControlChannel.remaining;

public final class LinuxSubreaperProcessLauncher implements ManagedProcessController.PlatformProcessGroups {
    private static final String CHECK_DIRECTORY_ENV = "HGSDLC_SUPERVISOR_CHECK_DIRECTORY";
    private static final Duration CHECK_TIMEOUT = Duration.ofSeconds(4);
    private static final Duration CHECK_FORCE_WAIT = Duration.ofMillis(200);
    private static final Duration HANDSHAKE_TIMEOUT = Duration.ofSeconds(4);
    private static final Duration PRE_START_STOP_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration STOP_WRITE_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration HELPER_EXIT_TIMEOUT = Duration.ofSeconds(2);
    // One write, the native cleanup budget and helper exit after sending its final frame.
    private static final Duration STOP_MONITOR_TIMEOUT = Duration.ofSeconds(9);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final boolean landlock;
    private final WorkerGitSsh gitSsh;
    private final Path executable;
    private final Path controlRoot;
    private final UserPrincipal owner;
    private final LaunchTicketStore tickets;
    private final ObjectMapper mapper;
    private final Consumer<String> quarantine;
    private final ConcurrentMap<UUID, Session> sessions = new ConcurrentHashMap<>();

    private LinuxSubreaperProcessLauncher(Path executable, Path controlRoot, UserPrincipal owner,
            LaunchTicketStore tickets, ObjectMapper mapper, Consumer<String> quarantine, boolean landlock, WorkerGitSsh gitSsh) {
        this.gitSsh = gitSsh;
        this.landlock = landlock;
        this.executable = executable;
        this.controlRoot = controlRoot;
        this.owner = owner;
        this.tickets = tickets;
        this.mapper = mapper;
        this.quarantine = Objects.requireNonNull(quarantine, "quarantine");
    }

    public static LinuxSubreaperProcessLauncher open(Path executable, Path controlRoot, LaunchTicketStore tickets,
            ObjectMapper mapper) throws IOException, InterruptedException {
        return open(executable, controlRoot, tickets, mapper, ignored -> {});
    }

    public static LinuxSubreaperProcessLauncher open(Path executable, Path controlRoot, LaunchTicketStore tickets,
            ObjectMapper mapper, Consumer<String> quarantine) throws IOException, InterruptedException {
        return open(executable, controlRoot, tickets, mapper, quarantine, false);
    }

    public static LinuxSubreaperProcessLauncher open(Path executable, Path controlRoot, LaunchTicketStore tickets,
            ObjectMapper mapper, Consumer<String> quarantine, boolean landlock) throws IOException, InterruptedException {
        return open(executable, controlRoot, tickets, mapper, quarantine, landlock, null);
    }

    public static LinuxSubreaperProcessLauncher open(Path executable, Path controlRoot, LaunchTicketStore tickets,
            ObjectMapper mapper, Consumer<String> quarantine, boolean landlock, WorkerGitSsh gitSsh)
            throws IOException, InterruptedException {
        var helper = executable.toAbsolutePath().normalize();
        if (!Files.isRegularFile(helper) || !Files.isExecutable(helper)) {
            throw new IOException("Native process supervisor is unavailable or not executable");
        }
        var root = controlRoot.toAbsolutePath().normalize();
        var permissions = PosixFilePermissions.fromString("rwx------");
        Files.createDirectories(root, PosixFilePermissions.asFileAttribute(permissions));
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)
                || !Files.getPosixFilePermissions(root, NOFOLLOW_LINKS).equals(permissions)) {
            throw new IOException("Supervisor control root must be a private directory with mode 0700");
        }
        if (root.resolve("h-0123456789abcdef0123.sock").toString().getBytes(UTF_8).length > 107) {
            throw new IOException("Supervisor control root is too long for a Unix socket");
        }
        runSelfCheck(helper, root, landlock, gitSsh);
        return new LinuxSubreaperProcessLauncher(helper, root, Files.getOwner(root, NOFOLLOW_LINKS), tickets, mapper,
                quarantine, landlock, gitSsh);
    }

    private static void runSelfCheck(Path executable, Path controlRoot, boolean landlock, WorkerGitSsh gitSsh)
            throws IOException, InterruptedException {
        // The JVM owns this directory so it can also unlink the probe sockets after a forced exit.
        var directory = Files.createTempDirectory(controlRoot, "s-");
        try {
            runSelfCheckProcess(executable, directory, landlock, gitSsh);
        } finally {
            Files.deleteIfExists(directory.resolve("a"));
            Files.deleteIfExists(directory.resolve("b"));
            Files.deleteIfExists(directory);
        }
    }

    static ProcessBuilder selfCheckCommand(Path executable, Path directory) {
        var builder = new ProcessBuilder(executable.toString(), "self-check")
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        ChildProcessEnvironment.install(builder, Map.of(CHECK_DIRECTORY_ENV, directory.toString()));
        return builder;
    }

    private static void runSelfCheckProcess(Path executable, Path directory, boolean landlock, WorkerGitSsh gitSsh)
            throws IOException, InterruptedException {
        var builder = selfCheckCommand(executable, directory);
        if (gitSsh != null) builder.environment().put(WorkerGitSsh.ENV, gitSsh.directory().toString());
        builder.command().add(landlock ? "landlock" : "off");
        Process check;
        try {
            check = builder.start();
        } catch (IOException failure) {
            throw new IOException("Could not start the native supervisor self-check");
        }
        long deadline = after(CHECK_TIMEOUT);
        try {
            check.getOutputStream().close();
            // Let the bounded check reap its probes even if the opening thread is interrupted.
            boolean exited = awaitExit(check, deadline - CHECK_FORCE_WAIT.toNanos());
            if (Thread.interrupted()) {
                throw new InterruptedException("Native supervisor self-check interrupted");
            }
            if (!exited || check.exitValue() != 0) {
                throw new IOException("Native supervisor self-check failed");
            }
        } finally {
            if (check.isAlive()) {
                // Terminating the owner closes its probe control sockets and input pipes.
                check.destroyForcibly();
                awaitExit(check, deadline);
            }
        }
    }

    @Override
    public boolean supportsSupervisorTickets() {
        return true;
    }

    @Override
    public Process spawn(LaunchTicket ticket, ProcessExecutionRequest request) throws IOException {
        return spawn(ticket, request, () -> true);
    }

    @Override
    public Process spawn(LaunchTicket ticket, ProcessExecutionRequest request, BooleanSupplier authorizeStart)
            throws IOException {
        var sandbox = SupervisorControlChannel.permissions(landlock, request.sandbox(), ticket.workingDirectory());
        var session = new Session(ticket, quarantine);
        if (sessions.putIfAbsent(ticket.launchId(), session) != null) {
            throw new IOException("Supervisor launch is already registered");
        }
        try {
            connect(session, request);
            Frame hello = session.control.receive(after(HANDSHAKE_TIMEOUT));
            if (hello.kind() != Kind.HELLO || hello.pid() != session.helper.pid()) {
                throw new IOException("Supervisor helper identity did not match the launched process");
            }
            if (session.control.receive(after(HANDSHAKE_TIMEOUT)).kind() != Kind.READY) {
                throw new IOException("Native supervisor did not report readiness");
            }
            // Persist that START may be issued before entering the short admission guard.
            // A failed write is potentially partial, so the session must retain its evidence.
            tickets.recordSupervisorStart(ticket, session.helper.pid());
            if (!authorizeStart.getAsBoolean()) {
                denyStart(session);
            }
            session.startMayHaveReachedHelper = true;
            session.control.start(sandbox, after(STOP_WRITE_TIMEOUT));
            Frame first = session.control.receive(after(HANDSHAKE_TIMEOUT));
            if (first.kind() == Kind.EXIT_CONFIRMED) {
                session.complete(first);
                throw new IOException("Native supervisor exited before starting the payload");
            }
            session.acceptStarted(first);
            session.monitor();
            return new SupervisedProcess(session);
        } catch (InterruptedException interrupted) {
            try {
                abandon(session, true);
            } finally {
                Thread.currentThread().interrupt();
            }
            throw launchFailure(session, new IOException("Supervisor launch was interrupted"));
        } catch (IOException failure) {
            abandon(session, failure instanceof SocketTimeoutException);
            throw launchFailure(session, failure);
        } catch (RuntimeException failure) {
            abandon(session, false);
            throw launchFailure(session, new IOException("Could not prepare the native supervisor launch"));
        } finally {
            session.launchFinished.complete(null);
        }
    }

    private static IOException launchFailure(Session session, IOException failure) {
        return session.startMayHaveReachedHelper
                ? new StartUnconfirmedException(new SupervisedProcess(session), failure) : failure;
    }

    private void connect(Session session, ProcessExecutionRequest request) throws IOException, InterruptedException {
        var bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        String nonce = HexFormat.of().formatHex(bytes);
        var socketPath = controlRoot.resolve("h-" + nonce.substring(0, 20) + ".sock");
        try (var listener = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            listener.configureBlocking(false);
            listener.bind(UnixDomainSocketAddress.of(socketPath));
            try {
                ProcessBuilder builder = prepare(session.ticket, request, nonce, socketPath);
                session.attemptedHelperLaunch = true;
                try {
                    session.helper = builder.start();
                } catch (IOException failure) {
                    throw new IOException("Could not start the native process supervisor");
                }
                session.control = SupervisorControlChannel.accept(listener, session.helper,
                        session.ticket.launchId().toString(), nonce, owner, mapper, after(HANDSHAKE_TIMEOUT));
            } finally {
                Files.deleteIfExists(socketPath);
            }
        }
    }

    private ProcessBuilder prepare(LaunchTicket ticket, ProcessExecutionRequest request, String nonce, Path socket)
            throws IOException {
        if (request.command() == null || request.command().isEmpty()) {
            throw new IOException("Supervisor payload command is empty");
        }
        var arguments = new ArrayList<>(List.of(executable.toString(), "run", "--ticket",
                ticket.launchId().toString(), "--control", socket.toString(), "--"));
        arguments.addAll(request.command());
        var builder = new ProcessBuilder(arguments).directory(ticket.workingDirectory().toFile());
        ChildProcessEnvironment.install(builder, request.environment());
        builder.environment().remove(WorkerGitSsh.ENV);
        var purpose = request.sandbox().purpose();
        if (gitSsh != null && (purpose == Purpose.PROJECT || purpose == Purpose.AGENT)) {
            builder.environment().put(WorkerGitSsh.ENV, gitSsh.directory().toString());
        }
        builder.environment().put(PosixChildProcess.LAUNCH_ENV, ticket.launchId().toString());
        builder.environment().put(ChildProcessEnvironment.SUPERVISOR_NONCE, nonce);
        validateHelperEnvironment(builder.environment());
        if (ticket.stdoutPath() != null) {
            privateOutput(ticket.stdoutPath());
            builder.redirectOutput(ticket.stdoutPath().toFile());
        }
        if (ticket.stderrPath() != null) {
            privateOutput(ticket.stderrPath());
            builder.redirectError(ticket.stderrPath().toFile());
        }
        return builder;
    }

    /**
     * The dynamically linked helper initially inherits the payload environment.
     * Loader controls could make code run before the helper receives START.
     */
    private static void validateHelperEnvironment(Map<String, String> environment) throws IOException {
        if (environment.keySet().stream().anyMatch(name -> name.startsWith("LD_") || name.equals("GLIBC_TUNABLES"))) {
            throw new IOException("Native supervisor does not allow dynamic loader environment controls");
        }
    }

    private static void privateOutput(Path path) throws IOException {
        try {
            Files.createFile(path, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } catch (FileAlreadyExistsException existing) {
            // ProcessBuilder truncates an existing output file while preserving its permissions.
        }
    }

    private static void denyStart(Session session) throws ProcessCancelledException {
        long deadline = after(PRE_START_STOP_TIMEOUT);
        try {
            session.control.send("STOP", deadline);
            session.complete(session.control.receive(deadline));
        } catch (IOException ignored) {
            // The launch failure handler can still prove no START and reap the helper.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        throw new ProcessCancelledException("Run stopped before supervisor launch admission");
    }

    @Override
    public boolean confirmedNeverStarted(LaunchTicket ticket) {
        var session = matchingSession(ticket);
        if (session == null || !session.launchFinished.isDone()) {
            return false;
        }
        Completion completion = session.terminal.getNow(null);
        return completion != null && completion.evidence().kind() == ExitEvidence.Kind.NEVER_STARTED;
    }

    @Override
    public void requestStop(LaunchTicket ticket) {
        var session = matchingSession(ticket);
        if (session != null && session.launchFinished.isDone()) {
            session.requestStop();
        }
    }

    private Session matchingSession(LaunchTicket ticket) {
        var session = sessions.get(ticket.launchId());
        return session != null && session.ticket.equals(ticket) ? session : null;
    }

    @Override
    public ExitEvidence stopAndConfirm(LaunchTicket ticket, Duration timeout) throws InterruptedException {
        var session = matchingSession(ticket);
        if (session == null) {
            return new ExitEvidence(false, "Supervisor session for this ticket is unavailable");
        }
        long deadline = after(timeout);
        try {
            session.launchFinished.get(remaining(deadline), TimeUnit.NANOSECONDS);
            session.requestStop();
            return session.terminal.get(remaining(deadline), TimeUnit.NANOSECONDS).evidence();
        } catch (TimeoutException pending) {
            if (session.startMayHaveReachedHelper) {
                session.unconfirmed();
            }
            Completion completed = session.terminal.getNow(null);
            return completed == null
                    ? new ExitEvidence(false, "Supervisor tree exit was not confirmed before the deadline")
                    : completed.evidence();
        } catch (ExecutionException impossible) {
            throw new IllegalStateException(impossible.getCause());
        }
    }

    @Override
    public void retired(LaunchTicket ticket) {
        sessions.computeIfPresent(ticket.launchId(), (launchId, session) -> session.ticket.equals(ticket) ? null : session);
    }

    private static void abandon(Session session, boolean recoverableReadFailure) {
        if (session.terminal.isDone()) {
            closeControl(session.control);
            session.closePayloadStreams();
            return;
        }
        if (session.startMayHaveReachedHelper) {
            // A lost STARTED may still be followed by usable terminal evidence. A malformed
            // protocol cannot establish that proof, but STOP or EOF still gives the helper cleanup.
            if (recoverableReadFailure) {
                session.monitor();
                session.requestStop();
                session.closePayloadStreams();
            } else {
                session.stopAfterProtocolFailure();
            }
            return;
        }
        closeControl(session.control);
        Process helper = session.helper;
        if (helper != null && !awaitExit(helper, after(HELPER_EXIT_TIMEOUT))) {
            // No START could have been sent. This process cannot have a payload tree.
            helper.destroyForcibly();
            awaitExit(helper, after(HELPER_EXIT_TIMEOUT));
        }
        if (helper != null && !helper.isAlive() || helper == null && !session.attemptedHelperLaunch) {
            session.finish(new Completion(ExitEvidence.neverStarted(), null));
        } else {
            session.unconfirmed();
        }
        session.closePayloadStreams();
    }

    private static boolean awaitExit(Process helper, long deadline) {
        boolean interrupted = Thread.interrupted();
        try {
            while (remaining(deadline) > 0) {
                try {
                    return helper.waitFor(remaining(deadline), TimeUnit.NANOSECONDS);
                } catch (InterruptedException fromCaller) {
                    interrupted = true;
                }
            }
            return !helper.isAlive();
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void closeControl(SupervisorControlChannel channel) {
        if (channel != null) {
            closeQuietly(channel);
        }
    }

    private static void closeQuietly(java.io.Closeable stream) {
        try {
            stream.close();
        } catch (IOException ignored) {
            // The caller already has an outcome independent of descriptor cleanup.
        }
    }

    public static final class SandboxException extends IllegalStateException {
        private SandboxException(String stage, int errno) {
            super("Supervisor could not apply Landlock at " + stage + " (errno " + errno + ")");
        }
    }

    public static final class PayloadExecException extends IllegalStateException {
        private final int errno;

        private PayloadExecException(int errno) {
            super("Supervisor could not execute the payload (errno " + errno + ")");
            this.errno = errno;
        }

        public int errno() {
            return errno;
        }
    }

    private record Completion(ExitEvidence evidence, RootExit rootExit) {
        int exitCode() {
            if (rootExit == null) {
                throw new IllegalStateException("Supervisor root exit is unconfirmed");
            }
            return switch (rootExit.kind()) {
                case EXIT_CODE -> rootExit.value();
                case SIGNAL -> 128 + rootExit.value();
                case SANDBOX_ERROR -> throw new SandboxException(rootExit.stage(), rootExit.value());
                case EXEC_ERROR -> throw new PayloadExecException(rootExit.value());
            };
        }
    }

    private static final class Session {
        private final LaunchTicket ticket;
        private final Consumer<String> quarantine;
        private final CompletableFuture<Void> launchFinished = new CompletableFuture<>();
        private final CompletableFuture<Completion> terminal = new CompletableFuture<>();
        private final AtomicBoolean terminalClaimed = new AtomicBoolean();
        private final AtomicBoolean stopRequested = new AtomicBoolean();
        private Process helper;
        private SupervisorControlChannel control;
        private boolean attemptedHelperLaunch;
        private volatile boolean startMayHaveReachedHelper;
        private long rootPid;
        private volatile long stopDeadline;

        private Session(LaunchTicket ticket, Consumer<String> quarantine) {
            this.ticket = ticket;
            this.quarantine = quarantine;
        }

        private void acceptStarted(Frame frame) throws IOException {
            if (frame.kind() != Kind.STARTED || rootPid != 0 || frame.pid() == helper.pid()) {
                throw new IOException("Native supervisor did not report a valid payload identity");
            }
            rootPid = frame.pid();
        }

        private void monitor() {
            Thread.ofPlatform().daemon().name("supervisor-watch-" + helper.pid()).start(this::watch);
        }

        private void watch() {
            try {
                Frame next = control.receive(() -> stopDeadline);
                if (next.kind() == Kind.STARTED) {
                    acceptStarted(next);
                    next = control.receive(() -> stopDeadline);
                }
                complete(next);
            } catch (IOException | InterruptedException failure) {
                unconfirmed();
                if (failure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
            } finally {
                closeControl(control);
            }
        }

        private void complete(Frame frame) throws IOException, InterruptedException {
            if (frame.kind() != Kind.EXIT_CONFIRMED || (frame.rootExit() == null) != (rootPid == 0)) {
                throw new IOException("Native supervisor supplied inconsistent exit evidence");
            }
            long wait = HELPER_EXIT_TIMEOUT.toNanos();
            long stopBy = stopDeadline;
            if (stopBy != 0) {
                wait = Math.min(wait, remaining(stopBy));
            }
            if (!helper.waitFor(wait, TimeUnit.NANOSECONDS) || helper.exitValue() != 0) {
                throw new IOException("Native supervisor did not exit successfully after its confirmation");
            }
            finish(new Completion(frame.evidence(), frame.rootExit()));
        }

        private void requestStop() {
            if (control != null && !terminal.isDone() && stopRequested.compareAndSet(false, true)) {
                stopDeadline = after(STOP_MONITOR_TIMEOUT);
                Thread.ofPlatform().daemon().name("supervisor-stop-" + helper.pid()).start(this::sendStop);
            }
        }

        private void sendStop() {
            try {
                control.send("STOP", after(STOP_WRITE_TIMEOUT));
            } catch (SocketTimeoutException failure) {
                // Closing the owner connection also requests cleanup. A timed-out write cannot prove delivery.
                closeControl(control);
            } catch (IOException ignored) {
                // The reader can still have an already queued natural-exit confirmation.
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                closeControl(control);
            }
        }

        private void stopAfterProtocolFailure() {
            unconfirmed();
            try {
                sendStop();
            } finally {
                closeControl(control);
                closePayloadStreams();
            }
        }

        private void closePayloadStreams() {
            if (helper != null) {
                closeQuietly(helper.getOutputStream());
                closeQuietly(helper.getInputStream());
                closeQuietly(helper.getErrorStream());
            }
        }

        private void unconfirmed() {
            finish(new Completion(new ExitEvidence(false, "Native supervisor exit evidence is unconfirmed"), null));
        }

        private void finish(Completion completion) {
            if (terminalClaimed.compareAndSet(false, true)) {
                try {
                    if (!completion.evidence().groupExited() && startMayHaveReachedHelper) {
                        quarantine.accept(WorkerRecycle.SUPERVISOR_EXIT_UNCONFIRMED);
                    }
                } finally {
                    terminal.complete(completion);
                }
            }
        }
    }

    /** A lost control connection terminates Java's wait but need not terminate the payload. */
    public static boolean confirmedExit(Process process) {
        return !(process instanceof SupervisedProcess supervised)
                || supervised.session.terminal.join().evidence().groupExited();
    }

    private static final class SupervisedProcess extends Process {
        private final Session session;

        private SupervisedProcess(Session session) {
            this.session = session;
        }

        @Override public long pid() { return session.helper.pid(); }
        @Override public ProcessHandle.Info info() { return session.helper.info(); }
        @Override public InputStream getInputStream() { return session.helper.getInputStream(); }
        @Override public InputStream getErrorStream() { return session.helper.getErrorStream(); }
        @Override public OutputStream getOutputStream() { return session.helper.getOutputStream(); }
        @Override public boolean isAlive() { return !session.terminal.isDone(); }
        @Override public boolean supportsNormalTermination() { return true; }
        @Override public CompletableFuture<Process> onExit() { return session.terminal.thenApply(result -> this); }
        @Override public void destroy() { session.requestStop(); }
        @Override public Process destroyForcibly() { session.requestStop(); return this; }

        @Override
        public int waitFor() throws InterruptedException {
            try {
                return session.terminal.get().exitCode();
            } catch (ExecutionException impossible) {
                throw new IllegalStateException(impossible.getCause());
            }
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            try {
                session.terminal.get(timeout, unit);
                return true;
            } catch (TimeoutException pending) {
                return false;
            } catch (ExecutionException impossible) {
                throw new IllegalStateException(impossible.getCause());
            }
        }

        @Override
        public int exitValue() {
            if (isAlive()) {
                throw new IllegalThreadStateException("Managed process is still alive");
            }
            return session.terminal.join().exitCode();
        }
    }
}
