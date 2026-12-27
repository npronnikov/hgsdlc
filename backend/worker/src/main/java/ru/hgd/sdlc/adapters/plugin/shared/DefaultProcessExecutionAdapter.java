package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController.StartUnconfirmedException;
import ru.hgd.sdlc.application.execution.port.in.WorkerRunProcessState;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
public class DefaultProcessExecutionAdapter implements ProcessExecutionPort {
    private static final int CANCEL_POLL_INTERVAL_SECONDS = 5;
    private static final Duration GROUP_STOP_TIMEOUT = Duration.ofSeconds(10);
    private final WorkerRunProcessState runState;
    private final BooleanSupplier windowsDetector;
    private final WorkerRunProcesses workerProcesses;
    private final ConcurrentMap<java.util.UUID, ReentrantLock> runGitLocks = new ConcurrentHashMap<>();
    public DefaultProcessExecutionAdapter(WorkerRunProcessState runState) {
        this(runState, DefaultProcessExecutionAdapter::isWindowsHost);
    }

    public DefaultProcessExecutionAdapter(WorkerRunProcessState runState, BooleanSupplier windowsDetector) {
        this(runState, windowsDetector, null);
    }

    public DefaultProcessExecutionAdapter(WorkerRunProcessState runState, WorkerRunProcesses workerProcesses) {
        this(runState, DefaultProcessExecutionAdapter::isWindowsHost, workerProcesses);
    }

    private DefaultProcessExecutionAdapter(WorkerRunProcessState runState, BooleanSupplier windowsDetector,
            WorkerRunProcesses workerProcesses) {
        this.runState = runState;
        this.windowsDetector = windowsDetector;
        this.workerProcesses = workerProcesses;
    }

    @Override
    public ProcessExecutionResult execute(ProcessExecutionRequest request) throws IOException {
        if (workerProcesses != null && workerProcesses.landlock() && request.runId() == null
                && request.sandbox().purpose() != Purpose.SERVICE) {
            // Repository preparation can precede Run admission. Give it a managed launch of its own.
            request = new ProcessExecutionRequest(java.util.UUID.randomUUID(), request.command(),
                    request.workingDirectory(), request.environment(), request.timeoutSeconds(), request.stdoutPath(),
                    request.stderrPath(), false, request.stdoutReadLimitBytes(), request.sandbox());
        }
        boolean managed = workerProcesses != null && request.runId() != null;
        try (var writer = managed ? workerProcesses.activities().enterWriter(request.runId()) : null) {
            return executeAdmitted(request, managed);
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            throw new ProcessCancelledException(stopped.getMessage());
        }
    }

    private ProcessExecutionResult executeAdmitted(ProcessExecutionRequest request, boolean managed) throws IOException {
        ReentrantLock gitLock = acquireGitLock(request.runId(), request.command());
        PreparedCommand preparedCommand = null;
        try {
            createParentDirectory(request.stdoutPath());
            createParentDirectory(request.stderrPath());
            preparedCommand = materializeWindowsBashScriptIfNeeded(request.command());
            ProcessBuilder builder = new ProcessBuilder(preparedCommand.command());
            var environment = ChildProcessEnvironment.base();
            environment.putAll(request.environment());
            ChildProcessEnvironment.install(builder, environment);
            ProcessShells.configureBashEnvironment(builder);
            if (request.workingDirectory() != null) {
                builder.directory(request.workingDirectory().toFile());
            }

            Process process = managed
                    ? workerProcesses.spawn(new ProcessExecutionRequest(request.runId(), builder.command(),
                            request.workingDirectory(), builder.environment(), request.timeoutSeconds(),
                            request.stdoutPath(), request.stderrPath(), request.cancelOnRunCancellation(),
                            request.stdoutReadLimitBytes(), request.sandbox()))
                    : builder.redirectOutput(request.stdoutPath().toFile())
                            .redirectError(request.stderrPath().toFile()).start();
            try (ProcessCleanup cleanup = managed ? () -> confirmGroupExit(process) : () -> {}) {
                process.getOutputStream().close();
                awaitProcess(process, request, managed);
            }
            return new ProcessExecutionResult(
                    process.exitValue(),
                    readFileLimited(request.stdoutPath(), request.stdoutReadLimitBytes()),
                    readFile(request.stderrPath()),
                    request.stdoutPath().toString(),
                    request.stderrPath().toString()
            );
        } catch (LinuxSubreaperProcessLauncher.PayloadExecException failure) {
            throw new IOException("Supervisor could not execute the command", failure);
        } catch (StartUnconfirmedException pending) {
            try {
                confirmGroupExit(pending.process());
            } catch (IOException cleanupFailure) {
                pending.addSuppressed(cleanupFailure);
            }
            throw pending;
        } finally {
            if (preparedCommand != null) {
                deleteTemporaryScript(preparedCommand.temporaryScript());
            }
            releaseGitLock(request.runId(), gitLock);
        }
    }

    private void createParentDirectory(Path path) throws IOException {
        if (path != null && path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
    }

    private void awaitProcess(Process process, ProcessExecutionRequest request, boolean managed) throws IOException {
        try {
            long deadlineMs = System.currentTimeMillis() + (long) request.timeoutSeconds() * 1000L;
            while (process.isAlive()) {
                long remainingMs = deadlineMs - System.currentTimeMillis();
                if (remainingMs <= 0) {
                    if (!managed) {
                        destroyForciblyAndWait(process);
                    }
                    throw new IOException("Process timeout after " + request.timeoutSeconds() + "s");
                }
                long pollMs = Math.min(CANCEL_POLL_INTERVAL_SECONDS * 1000L, remainingMs);
                if (process.waitFor(pollMs, TimeUnit.MILLISECONDS)) {
                    break;
                }
                if (request.cancelOnRunCancellation() && request.runId() != null
                        && runState.find(request.runId()).map(WorkerRunProcessState.RunState::status)
                                .orElse(null) == RunStatus.CANCELLED) {
                    if (!managed) {
                        destroyForciblyAndWait(process);
                    }
                    throw new ProcessCancelledException("Run cancelled by user");
                }
            }
        } catch (InterruptedException interrupted) {
            try {
                if (!managed) {
                    destroyForciblyAndWait(process);
                }
            } catch (InterruptedException cleanupInterrupted) {
                interrupted.addSuppressed(cleanupInterrupted);
            } finally {
                Thread.currentThread().interrupt();
            }
            throw new IOException("Process interrupted", interrupted);
        }
    }

    private void confirmGroupExit(Process process) throws IOException {
        boolean interrupted = Thread.interrupted();
        try {
            workerProcesses.stopAndConfirm(process, GROUP_STOP_TIMEOUT);
        } catch (InterruptedException failure) {
            interrupted = true;
            throw new IOException("Interrupted while confirming process group exit", failure);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @FunctionalInterface
    private interface ProcessCleanup extends AutoCloseable {
        @Override
        void close() throws IOException;
    }

    private PreparedCommand materializeWindowsBashScriptIfNeeded(List<String> command) throws IOException {
        if (!isWindows() || command == null || command.size() != 3 || !isBashCommand(command.getFirst())) {
            return new PreparedCommand(command, null);
        }
        String mode = command.get(1);
        if (!"-lc".equals(mode) && !"-c".equals(mode)) {
            return new PreparedCommand(command, null);
        }
        Path scriptPath = Files.createTempFile("hgsdlc-command-", ".sh");
        Files.writeString(scriptPath, command.get(2).replace("\r\n", "\n"), StandardCharsets.UTF_8);
        return new PreparedCommand(
                List.of(
                        ProcessShells.resolveShellExecutable(command.getFirst()),
                        mode,
                        "script=$1; shift; source \"$script\"",
                        "bash",
                        scriptPath.toString()
                ),
                scriptPath
        );
    }

    private void deleteTemporaryScript(Path temporaryScript) {
        if (temporaryScript == null) {
            return;
        }
        try {
            Files.deleteIfExists(temporaryScript);
        } catch (IOException ignored) {
            // Best-effort cleanup; a stale temp script must not fail the command result.
        }
    }

    private boolean isBashCommand(String executable) {
        if (executable == null || executable.isBlank()) {
            return false;
        }
        String normalized = executable.trim().replace('\\', '/').toLowerCase(java.util.Locale.ROOT);
        return "bash".equals(normalized) || normalized.endsWith("/bash") || normalized.endsWith("/bash.exe");
    }

    private boolean isWindows() {
        return windowsDetector.getAsBoolean();
    }

    private static boolean isWindowsHost() {
        return System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("win");
    }

    private record PreparedCommand(List<String> command, Path temporaryScript) {
    }

    private ReentrantLock acquireGitLock(java.util.UUID runId, List<String> command) {
        if (runId == null || command == null || command.isEmpty() || !isGitCommand(command.getFirst())) {
            return null;
        }
        ReentrantLock lock = runGitLocks.computeIfAbsent(runId, (ignored) -> new ReentrantLock());
        lock.lock();
        return lock;
    }
    private void releaseGitLock(java.util.UUID runId, ReentrantLock lock) {
        if (lock == null || runId == null) {
            return;
        }
        lock.unlock();
        if (!lock.isLocked() && !lock.hasQueuedThreads()) {
            runGitLocks.remove(runId, lock);
        }
    }
    private boolean isGitCommand(String executable) {
        if (executable == null || executable.isBlank()) {
            return false;
        }
        String normalized = executable.trim().toLowerCase(java.util.Locale.ROOT);
        return "git".equals(normalized) || normalized.endsWith("/git");
    }

    private void destroyForciblyAndWait(Process process) throws InterruptedException {
        List<ProcessHandle> descendants = new ArrayList<>(process.descendants().toList());
        Collections.reverse(descendants);
        try {
            process.destroyForcibly();
            descendants.forEach(ProcessHandle::destroyForcibly);
            process.waitFor();
            waitForDescendants(descendants);
        } finally {
            closeProcessStreams(process);
        }
    }

    private void waitForDescendants(List<ProcessHandle> descendants) throws InterruptedException {
        long deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        for (ProcessHandle descendant : descendants) {
            while (descendant.isAlive()) {
                descendant.destroyForcibly();
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0) {
                    return;
                }
                TimeUnit.NANOSECONDS.sleep(Math.min(remainingNanos, TimeUnit.MILLISECONDS.toNanos(25)));
            }
        }
    }

    private void closeProcessStreams(Process process) {
        try {
            process.getOutputStream().close();
        } catch (IOException ignored) {
            // The process is already terminated; stream cleanup is best-effort.
        }
        try {
            process.getInputStream().close();
        } catch (IOException ignored) {
            // The process is already terminated; stream cleanup is best-effort.
        }
        try {
            process.getErrorStream().close();
        } catch (IOException ignored) {
            // The process is already terminated; stream cleanup is best-effort.
        }
    }

    private String readFile(Path path) throws IOException {
        if (path == null || !Files.exists(path)) {
            return "";
        }
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    /** stdout c опциональным байтовым лимитом (0 = без лимита): патологический вывод не рвёт кучу. */
    private static String readFileLimited(Path path, long limitBytes) throws IOException {
        if (path == null || !Files.exists(path)) {
            return "";
        }
        if (limitBytes <= 0) {
            return Files.readString(path, StandardCharsets.UTF_8);
        }
        byte[] buffer = new byte[(int) Math.min(limitBytes, 8192L)];
        StringBuilder out = new StringBuilder();
        try (java.io.InputStream in = Files.newInputStream(path)) {
            long total = 0;
            int read;
            while (total < limitBytes && (read = in.read(buffer, 0, (int) Math.min(buffer.length, limitBytes - total))) > 0) {
                out.append(new String(buffer, 0, read, StandardCharsets.UTF_8));
                total += read;
            }
        }
        return out.toString();
    }
}
