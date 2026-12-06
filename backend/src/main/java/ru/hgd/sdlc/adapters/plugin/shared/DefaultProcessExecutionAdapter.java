package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
    private final ExecutionRunRepository runRepository;
    private final BooleanSupplier windowsDetector;
    private final ConcurrentMap<java.util.UUID, ReentrantLock> runGitLocks = new ConcurrentHashMap<>();
    public DefaultProcessExecutionAdapter(ExecutionRunRepository runRepository) {
        this(runRepository, DefaultProcessExecutionAdapter::isWindowsHost);
    }
    public DefaultProcessExecutionAdapter(ExecutionRunRepository runRepository, BooleanSupplier windowsDetector) {
        this.runRepository = runRepository;
        this.windowsDetector = windowsDetector;
    }
    @Override
    public ProcessExecutionResult execute(ProcessExecutionRequest request) throws IOException {
        ReentrantLock gitLock = acquireGitLock(request.runId(), request.command());
        if (request.stdoutPath() != null && request.stdoutPath().getParent() != null) {
            Files.createDirectories(request.stdoutPath().getParent());
        }
        if (request.stderrPath() != null && request.stderrPath().getParent() != null) {
            Files.createDirectories(request.stderrPath().getParent());
        }
        PreparedCommand preparedCommand = materializeWindowsBashScriptIfNeeded(request.command());
        ProcessBuilder pb = new ProcessBuilder(preparedCommand.command());
        if (!request.environment().isEmpty()) {
            pb.environment().putAll(request.environment());
        }
        ProcessShells.configureBashEnvironment(pb);
        if (request.workingDirectory() != null) {
            pb.directory(request.workingDirectory().toFile());
        }
        pb.redirectOutput(request.stdoutPath().toFile());
        pb.redirectError(request.stderrPath().toFile());
        try {
            Process process = pb.start();
            process.getOutputStream().close();
            try {
                long deadlineMs = System.currentTimeMillis() + (long) request.timeoutSeconds() * 1000L;
                while (process.isAlive()) {
                    long remainingMs = deadlineMs - System.currentTimeMillis();
                    if (remainingMs <= 0) {
                        destroyForciblyAndWait(process);
                        throw new IOException("Process timeout after " + request.timeoutSeconds() + "s");
                    }
                    long pollMs = Math.min(CANCEL_POLL_INTERVAL_SECONDS * 1000L, remainingMs);
                    boolean finished = process.waitFor(pollMs, TimeUnit.MILLISECONDS);
                    if (finished) {
                        break;
                    }
                    if (request.cancelOnRunCancellation() && request.runId() != null) {
                        RunStatus currentStatus = runRepository.findById(request.runId())
                                .map(RunEntity::getStatus)
                                .orElse(null);
                        if (currentStatus == RunStatus.CANCELLED) {
                            destroyForciblyAndWait(process);
                            throw new ProcessCancelledException("Run cancelled by user");
                        }
                    }
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                process.destroyForcibly();
                throw new IOException("Process interrupted", ex);
            }
            return new ProcessExecutionResult(
                    process.exitValue(),
                    readFileLimited(request.stdoutPath(), request.stdoutReadLimitBytes()),
                    readFile(request.stderrPath()),
                    request.stdoutPath().toString(),
                    request.stderrPath().toString()
            );
        } finally {
            deleteTemporaryScript(preparedCommand.temporaryScript());
            releaseGitLock(request.runId(), gitLock);
        }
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
        return decodeLenient(Files.readAllBytes(path));
    }

    /** Вывод процесса не обязан быть в UTF-8: некорректные байты заменяются, а не роняют чтение. */
    private static String decodeLenient(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** stdout c опциональным байтовым лимитом (0 = без лимита): патологический вывод не рвёт кучу. */
    private static String readFileLimited(Path path, long limitBytes) throws IOException {
        if (path == null || !Files.exists(path)) {
            return "";
        }
        if (limitBytes <= 0) {
            return decodeLenient(Files.readAllBytes(path));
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
