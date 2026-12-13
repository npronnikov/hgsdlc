package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController.StartUnconfirmedException;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunStopProcessPort;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Recovery;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.RecoveryConfirmation;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.RecoveryProblem;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.RecoveryProblemCode;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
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
    private final PreviousWriterFence writerFence;
    private final WorkerRecycle recycle;
    private final WorkerRegistryRepository recoveryRegistry;
    private final RunActivityRegistry activities;
    private final Map<Process, Group> groups = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<UUID, Group> unconfirmedGroups = new ConcurrentHashMap<>();
    private final Set<UUID> stopsInProgress = ConcurrentHashMap.newKeySet();
    private boolean publishingGeneration;
    private volatile boolean recovered;

    public WorkerRunProcesses(WorkerWorkspaceLease workspace, UUID instanceId, Identity worker,
            ManagedProcessController controller) {
        this(workspace, instanceId, worker, controller, null, null);
    }

    public WorkerRunProcesses(WorkerWorkspaceLease workspace, UUID instanceId, Identity worker,
            ManagedProcessController controller, PreviousWriterFence writerFence, WorkerRecycle recycle) {
        this(workspace, instanceId, worker, controller, writerFence, recycle, null);
    }

    public WorkerRunProcesses(WorkerWorkspaceLease workspace, UUID instanceId, Identity worker,
            ManagedProcessController controller, PreviousWriterFence writerFence, WorkerRecycle recycle,
            WorkerRegistryRepository recoveryRegistry) {
        this.workspace = workspace;
        this.instanceId = instanceId;
        this.worker = worker;
        this.controller = controller;
        this.writerFence = writerFence;
        this.recycle = recycle;
        this.recoveryRegistry = recoveryRegistry;
        this.activities = new RunActivityRegistry(() -> !isQuarantined());
    }

    public boolean requiresPreviousWriterProof() {
        return writerFence != null;
    }

    public boolean isQuarantined() {
        return recycle != null && recycle.isQuarantined();
    }

    public void onQuarantine(Runnable notification) {
        if (recycle != null) {
            recycle.onQuarantine(() -> {
                activities.closeAdmission();
                Thread.ofPlatform().daemon().name("worker-recycle-process-stop").start(this::requestWorkerProcessStop);
                notification.run();
            });
        }
    }

    private void requestWorkerProcessStop() {
        try {
            controller.readLaunches().forEach(controller::requestStop);
        } catch (IOException ignored) {
            // The watchdog still exits and all unresolved tickets stay on the volume for S5 recovery.
        }
    }

    public void rememberPredecessor(UUID incarnation, boolean mayHaveAdmittedWork) throws IOException {
        requireWorkspace();
        if (writerFence != null && (mayHaveAdmittedWork || !writerFence.hasRecordedGenerations())) {
            writerFence.recordActive(incarnation);
        }
    }

    public synchronized boolean tryRecoverPreviousLaunches(Duration timeout) throws IOException, InterruptedException {
        requireWorkspace();
        if (recovered) {
            return !isQuarantined();
        }
        if (writerFence == null) {
            recoverPreviousLaunches(timeout);
            return true;
        }
        if (isQuarantined()) {
            return false;
        }
        if (!publishingGeneration) {
            if (!recoverPredecessors()) {
                return false;
            }
            publishingGeneration = true;
        } else if (!controller.readLaunches().isEmpty()
                || writerFence.unresolvedGenerations().stream().anyMatch(id -> !id.equals(worker.incarnationId()))) {
            return false;
        }
        // A retry can finish syncing this JVM's own marker. A new JVM must fence it.
        requireWorkspace();
        writerFence.recordActive(worker.incarnationId());
        publishRecoveryProblem(null);
        recovered = true;
        return true;
    }

    private boolean recoverPredecessors() throws IOException {
        Set<UUID> predecessors;
        Set<UUID> unresolved;
        try {
            predecessors = new HashSet<>(writerFence.unresolvedGenerations());
            for (var ticket : controller.readLaunches()) {
                var incarnation = ticket.incarnationId();
                if (incarnation.equals(worker.incarnationId())) {
                    throw new IOException("Current generation already has a launch ticket");
                }
                if (predecessors.add(incarnation)) {
                    writerFence.recordActive(incarnation);
                }
            }
            if (predecessors.contains(worker.incarnationId())) {
                throw new IOException("Current generation is already recorded as active");
            }
            unresolved = writerFence.unresolvedGenerations(predecessors);
        } catch (IOException failure) {
            publishRecoveryProblem(new RecoveryProblem(RecoveryProblemCode.RECOVERY_METADATA_UNAVAILABLE,
                    instanceId, Set.of(), Set.of()));
            throw failure;
        }
        if (!unresolved.isEmpty()) {
            var waiting = new HashSet<>(unresolved);
            recoveryConfirmations().stream()
                    .filter(confirmation -> instanceId.equals(confirmation.volumeId())
                            && confirmation.workspaceBindingId().equals(workspace.workspaceBindingId()))
                    .map(RecoveryConfirmation::predecessorIncarnationId)
                    .forEach(waiting::remove);
            if (!waiting.isEmpty()) {
                publishRecoveryProblem(new RecoveryProblem(RecoveryProblemCode.WAITING_FOR_PREVIOUS_WRITERS,
                        instanceId, unresolved, waiting));
                return false;
            }
        }
        requireWorkspace();
        controller.retireFencedLaunches(predecessors);
        for (var predecessor : predecessors) {
            writerFence.recordClean(predecessor);
        }
        return true;
    }

    private List<RecoveryConfirmation> recoveryConfirmations() {
        return recoveryRegistry == null ? List.of()
                : recoveryRegistry.findRecovery(worker, Duration.ZERO).map(Recovery::confirmations).orElseGet(List::of);
    }

    private void publishRecoveryProblem(RecoveryProblem problem) {
        if (recoveryRegistry != null) {
            recoveryRegistry.updateRecoveryProblem(worker, problem);
        }
    }

    public void closeWorkerAdmission() {
        if (writerFence != null) {
            activities.closeAdmission();
        }
    }

    public boolean finishWorkerShutdown(Duration timeout) throws IOException, InterruptedException {
        return writerFence != null && confirmWorkerShutdown(timeout);
    }

    public boolean confirmWorkerShutdown(Duration timeout) throws IOException, InterruptedException {
        if (!recovered || isQuarantined()) {
            return false;
        }
        requireWorkspace();
        long deadline = deadline(timeout);
        controller.readLaunches().forEach(controller::requestStop);
        if (!activities.awaitWorkerLaunches(remaining(deadline))) {
            return false;
        }
        var launches = controller.readLaunches();
        launches.forEach(controller::requestStop);
        boolean confirmed = true;
        for (var ticket : launches) {
            confirmed &= stopLaunch(ticket, deadline);
        }
        if (!confirmed || !activities.awaitWorkerWriters(remaining(deadline)) || isQuarantined()) {
            return false;
        }
        requireWorkspace();
        if (writerFence != null) {
            writerFence.recordClean(worker.incarnationId());
        }
        return true;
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
        return recovered && workspace.isHeld() && !isQuarantined();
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
            var group = new Group(ticket);
            try {
                var started = controller.spawn(ticket, command,
                        () -> previousWritersGone() && launch.authorizeStart());
                groups.put(started.process(), group);
                return started.process();
            } catch (StartUnconfirmedException pending) {
                // Publish the exact group before releasing the launch permit to Stop.
                holdForExit(group);
                groups.put(pending.process(), group);
                throw pending;
            }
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
            // Signal existing supervisors while any in-flight launch makes its START decision.
            controller.findRunLaunches(runId).forEach(controller::requestStop);
            if (!stop.awaitLaunches(remaining(deadline))) {
                return quarantineUnconfirmedStop();
            }
            // Include every launch, even those with no returned Process or an unconfirmed sibling.
            var launches = controller.findRunLaunches(runId);
            launches.forEach(controller::requestStop);
            boolean groupsExited = true;
            for (var ticket : launches) {
                groupsExited &= stopLaunch(ticket, deadline);
            }
            if (!groupsExited || !stop.awaitWriters(remaining(deadline))) {
                return quarantineUnconfirmedStop();
            }
            return true;
        } finally {
            stopsInProgress.remove(runId);
        }
    }

    /** Checks durable process tickets under the caller's Run cleanup permit, without stopping any group. */
    boolean noRetentionWriters(UUID runId, Path runRoot) throws IOException {
        return previousWritersGone() && workspace.verifyMountedVolume()
                && controller.readLaunches().stream().noneMatch(ticket -> ticket.runId().equals(runId)
                        || inside(ticket.workingDirectory(), runRoot)
                        || inside(ticket.stdoutPath(), runRoot) || inside(ticket.stderrPath(), runRoot))
                && previousWritersGone() && workspace.verifyMountedVolume();
    }

    private static boolean inside(Path path, Path root) {
        return path != null && path.startsWith(root);
    }

    /** Stops only the native groups for a target whose cleanup permit already excludes new launches. */
    boolean stopCleanupProcesses(UUID activity, Duration timeout) throws IOException, InterruptedException {
        if (!workspace.verifyMountedVolume() || !previousWritersGone()) {
            return false;
        }
        long deadline = deadline(timeout);
        var launches = controller.findRunLaunches(activity);
        launches.forEach(controller::requestStop);
        boolean groupsExited = true;
        for (var ticket : launches) {
            groupsExited &= stopLaunch(ticket, deadline);
        }
        return groupsExited && !activities.hasUnconfirmedProcesses(activity);
    }

    private boolean quarantineUnconfirmedStop() {
        if (recycle != null) {
            recycle.quarantine(WorkerRecycle.STOP_UNCONFIRMED);
        }
        return false;
    }

    private void holdForExit(Group group) {
        activities.holdForUnconfirmedProcess(group.ticket.runId(), group.ticket.launchId());
        unconfirmedGroups.put(group.ticket.launchId(), group);
    }

    private boolean stopLaunch(LaunchTicket ticket, long deadline) throws IOException, InterruptedException {
        Group group = unconfirmedGroups.get(ticket.launchId());
        if (group == null) {
            synchronized (groups) {
                group = groups.values().stream().filter(candidate -> candidate.ticket.equals(ticket))
                        .findFirst().orElse(null);
            }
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
            ExitEvidence evidence;
            try {
                evidence = controller.stopAndConfirm(group.ticket, remaining);
            } catch (IOException | InterruptedException | RuntimeException failure) {
                holdForExit(group);
                throw failure;
            }
            if (evidence.groupExited()) {
                group.exitEvidence = evidence;
                unconfirmedGroups.remove(group.ticket.launchId(), group);
                activities.confirmProcessExit(group.ticket.runId(), group.ticket.launchId());
            } else {
                holdForExit(group);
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
