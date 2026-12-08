package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunStopProcessPort;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

public final class WorkerRunProcesses implements RunStopProcessPort {
    private final WorkerWorkspaceLease workspace;
    private final UUID instanceId;
    private final Identity worker;
    private final ManagedProcessController controller;
    private final RunActivityRegistry activities = new RunActivityRegistry();
    private final Map<Process, Group> groups = Collections.synchronizedMap(new WeakHashMap<>());
    private final Set<UUID> stopsInProgress = ConcurrentHashMap.newKeySet();
    private volatile boolean recovered;

    public WorkerRunProcesses(WorkerWorkspaceLease workspace, UUID instanceId, Identity worker,
            ManagedProcessController controller) {
        this.workspace = workspace;
        this.instanceId = instanceId;
        this.worker = worker;
        this.controller = controller;
    }

    public synchronized void recoverPreviousLaunches(Duration timeout) throws IOException, InterruptedException {
        requireWorkspace();
        controller.recoverPreviousLaunches(worker.incarnationId(), timeout);
        recovered = true;
    }

    public Identity identity() {
        return worker;
    }

    public boolean previousWritersGone() {
        return recovered && workspace.isHeld();
    }

    public RunActivityRegistry activities() {
        return activities;
    }

    public Process spawn(ProcessExecutionRequest request) throws IOException {
        if (!previousWritersGone()) {
            throw new IOException("Worker must finish recovering previous process groups before spawn");
        }
        var workingDirectory = request.workingDirectory() == null
                ? Path.of("").toAbsolutePath().normalize() : absolute(request.workingDirectory());
        var ticket = new LaunchTicket(instanceId, worker.workerId(), worker.incarnationId(), request.runId(),
                UUID.randomUUID(), workingDirectory, absolute(request.stdoutPath()), absolute(request.stderrPath()));
        var command = new ProcessExecutionRequest(request.runId(), request.command(), workingDirectory,
                request.environment(), request.timeoutSeconds(), ticket.stdoutPath(), ticket.stderrPath(),
                request.cancelOnRunCancellation(), request.stdoutReadLimitBytes());
        try (var launch = activities.enterLaunch(ticket.runId())) {
            var started = controller.spawn(ticket, command);
            groups.put(started.process(), new Group(ticket));
            return started.process();
        } catch (RunActivityRegistry.RunStoppingException stopped) {
            throw new ProcessCancelledException(stopped.getMessage());
        }
    }

    public boolean manages(Process process) {
        return groups.containsKey(process);
    }

    public void stopAndConfirm(Process process, Duration timeout) throws IOException, InterruptedException {
        Group group = groups.get(process);
        if (group == null) {
            throw new IOException("Process is outside this worker group registry");
        }
        var evidence = stopGroup(group, deadline(timeout));
        if (!evidence.groupExited()) {
            throw new IOException(evidence.diagnostic());
        }
    }

    @Override
    public boolean stopAndConfirm(RunWork work, Duration timeout) throws IOException, InterruptedException {
        if (!worker.equals(new Identity(work.workerId(), work.incarnationId())) || !previousWritersGone()) {
            return false;
        }
        return stopRun(work.runId(), timeout);
    }

    /** Closes admission and waits for this Run's native groups and already admitted writers. */
    public boolean stopRun(UUID runId, Duration timeout) throws IOException, InterruptedException {
        requireWorkspace();
        long deadline = deadline(timeout);
        var stop = activities.requestStop(runId);
        if (!stopsInProgress.add(runId)) {
            return false;
        }
        try {
            if (!stop.awaitLaunches(remaining(deadline))) {
                return false;
            }
            // Include tickets left by a spawn with an unknown outcome.
            for (var ticket : controller.findRunLaunches(runId)) {
                if (!stopLaunch(ticket, deadline)) {
                    return false;
                }
            }
            return stop.awaitWriters(remaining(deadline));
        } finally {
            stopsInProgress.remove(runId);
        }
    }

    private boolean stopLaunch(LaunchTicket ticket, long deadline) throws IOException, InterruptedException {
        Group group;
        synchronized (groups) {
            group = groups.values().stream().filter(candidate -> candidate.ticket.equals(ticket))
                    .findFirst().orElse(null);
        }
        if (group != null) {
            return stopGroup(group, deadline).groupExited();
        }
        var remaining = remaining(deadline);
        if (remaining.isZero()) {
            return false;
        }
        requireWorkspace();
        return controller.stopAndConfirm(ticket, remaining).groupExited();
    }

    private ExitEvidence stopGroup(Group group, long deadline) throws IOException, InterruptedException {
        if (!group.stopLock.tryLock(remaining(deadline).toNanos(), TimeUnit.NANOSECONDS)) {
            return new ExitEvidence(false, "Process group stop is still in progress");
        }
        try {
            if (group.exitEvidence != null) {
                return group.exitEvidence;
            }
            var remaining = remaining(deadline);
            if (remaining.isZero()) {
                return new ExitEvidence(false, "Process group stop timed out");
            }
            requireWorkspace();
            var evidence = controller.stopAndConfirm(group.ticket, remaining);
            if (evidence.groupExited()) {
                group.exitEvidence = evidence;
            }
            return evidence;
        } finally {
            group.stopLock.unlock();
        }
    }

    private static long deadline(Duration timeout) {
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("Process group stop timeout must be positive");
        }
        return System.nanoTime() + timeout.toNanos();
    }

    private static Duration remaining(long deadline) {
        return Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
    }

    private void requireWorkspace() throws IOException {
        if (!workspace.isHeld()) {
            throw new IOException("Worker no longer holds the workspace lease");
        }
    }

    private Path absolute(Path path) {
        return path == null ? null : path.toAbsolutePath().normalize();
    }

    private static final class Group {
        private final LaunchTicket ticket;
        private final ReentrantLock stopLock = new ReentrantLock();
        private ExitEvidence exitEvidence;

        private Group(LaunchTicket ticket) {
            this.ticket = ticket;
        }
    }
}
