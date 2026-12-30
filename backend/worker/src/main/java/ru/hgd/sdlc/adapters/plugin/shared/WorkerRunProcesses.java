package ru.hgd.sdlc.adapters.plugin.shared;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ru.hgd.sdlc.adapters.plugin.shared.ManagedProcessController.StartUnconfirmedException;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.RunStopProcessPort;
import ru.hgd.sdlc.application.execution.port.in.WorkerRecoveryState;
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
import java.nio.file.Files;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.Purpose;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.Sandbox;
import java.time.Duration;
import java.util.ArrayList;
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
    private static final Logger log = LoggerFactory.getLogger(WorkerRunProcesses.class);
    private final boolean landlock;
    private final WorkerGitSsh gitSsh;
    private final WorkerWorkspaceLease workspace;
    private final UUID instanceId;
    private final Identity worker;
    private final ManagedProcessController controller;
    private final PreviousWriterFence writerFence;
    private final WorkerRecycle recycle;
    private final WorkerRecoveryState recoveryRegistry;
    private final RunActivityRegistry activities;
    private final Map<Process, Group> groups = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<UUID, Group> liveGroups = new ConcurrentHashMap<>();
    private final ThreadLocal<Task> currentTask = new ThreadLocal<>();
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
            WorkerRecoveryState recoveryRegistry) {
        this(workspace, instanceId, worker, controller, writerFence, recycle, recoveryRegistry, false);
    }

    public WorkerRunProcesses(WorkerWorkspaceLease workspace, UUID instanceId, Identity worker,
            ManagedProcessController controller, PreviousWriterFence writerFence, WorkerRecycle recycle,
            WorkerRecoveryState recoveryRegistry, boolean landlock) {
        this(workspace, instanceId, worker, controller, writerFence, recycle, recoveryRegistry, landlock, null);
    }

    public WorkerRunProcesses(WorkerWorkspaceLease workspace, UUID instanceId, Identity worker,
            ManagedProcessController controller, PreviousWriterFence writerFence, WorkerRecycle recycle,
            WorkerRecoveryState recoveryRegistry, boolean landlock, WorkerGitSsh gitSsh) {
        this.gitSsh = gitSsh;
        this.landlock = landlock;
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

    /**
     * A task retains its exact launch tickets until all its native writers are confirmed stopped.
     * The caller must keep its Java writer permit until this scope has closed.
     */
    public Task beginTask(Duration timeout) {
        if (currentTask.get() != null) {
            throw new IllegalStateException("A process task is already active on this thread");
        }
        var task = new Task(timeout);
        currentTask.set(task);
        log.debug("Process task {} started on worker {} incarnation {}", task.id, worker.workerId(), worker.incarnationId());
        return task;
    }

    public void afterTaskExit(Process process, Runnable cleanup) {
        var task = currentTask.get();
        var group = groups.get(process);
        if (task != null && group != null && task.launches.contains(group)) {
            task.cleanups.put(group, cleanup);
        }
    }

    public boolean landlock() {
        return landlock;
    }

    ProcessExecutionRequest prepareSandbox(ProcessExecutionRequest request) throws IOException {
        if (!landlock) {
            return request.withSandbox(Sandbox.service());
        }
        var permissions = request.sandbox();
        if (permissions.purpose() == Purpose.UNCLASSIFIED) {
            throw new IOException("Missing launch classification");
        }
        if (permissions.purpose() == Purpose.SERVICE) {
            return request;
        }
        if (request.workingDirectory() == null || !request.workingDirectory().toRealPath()
                .startsWith(permissions.workspace().toRealPath())) {
            throw new IOException("Command outside its workspace");
        }
        var env = new java.util.HashMap<>(request.environment());
        if (gitSsh != null) env.put("GIT_SSH_COMMAND", gitSsh.command());
        Path state = permissions.state();
        if (permissions.purpose() == Purpose.PROJECT) {
            state = Files.createTempDirectory("hgsdlc-command-").toRealPath();
            env.put("HOME", state.toString());
        }
        Path cache = state;
        if (permissions.run()) {
            env.put("GRADLE_RO_DEP_CACHE", "/var/cache/hgsdlc/dependencies");
            // Only the restricted payload creates these paths. A Run can replace its own links.
            cache = permissions.workspace().resolve(".hgsdlc/build-cache");
        }
        env.put("TMPDIR", state.toString());
        env.put("TMP", state.toString());
        env.put("TEMP", state.toString());
        env.put("JAVA_TOOL_OPTIONS", "-Djava.io.tmpdir=" + state);
        env.put("GRADLE_USER_HOME", cache.resolve("gradle").toString());
        env.put("npm_config_cache", cache.resolve("npm").toString());
        env.put("MAVEN_OPTS", "-Dmaven.repo.local=" + cache.resolve("maven"));
        return new ProcessExecutionRequest(request.runId(), request.command(), request.workingDirectory(), env,
                request.timeoutSeconds(), request.stdoutPath(), request.stderrPath(), request.cancelOnRunCancellation(),
                request.stdoutReadLimitBytes(), new Sandbox(permissions.purpose(), permissions.workspace(), state,
                        permissions.readOnlyRoots(), permissions.run()));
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
                request.cancelOnRunCancellation(), request.stdoutReadLimitBytes(), request.sandbox());
        try (var launch = activities.enterLaunch(ticket.runId())) {
            var task = currentTask.get();
            var group = new Group(ticket, task == null ? null : task.id);
            if (task != null) {
                if (task.closing) {
                    throw new ProcessCancelledException("The owning task is closing");
                }
                task.launches.add(group);
                log.debug("process_task_launch task_id={} activity_id={} launch_id={} worker_id={} incarnation_id={}",
                        task.id, ticket.runId(), ticket.launchId(), worker.workerId(), worker.incarnationId());
            }
            liveGroups.put(ticket.launchId(), group);
            try {
                var prepared = prepareSandbox(command);
                if (landlock && prepared.sandbox().purpose() == Purpose.PROJECT) {
                    group.privateHome = prepared.sandbox().state();
                }
                var started = controller.spawn(ticket, prepared,
                        () -> previousWritersGone() && (task == null || !task.closing) && launch.authorizeStart());
                groups.put(started.process(), group);
                return started.process();
            } catch (StartUnconfirmedException pending) {
                // Publish the exact group before releasing the launch permit to Stop.
                holdForExit(group);
                groups.put(pending.process(), group);
                throw pending;
            } catch (IOException | RuntimeException failure) {
                // A failed prepare can have retired its ticket before START. Otherwise the
                // exact ticket must remain fenced and be handled by the same task cleanup.
                try {
                    if (controller.findRunLaunches(ticket.runId()).contains(ticket)) {
                        holdForExit(group);
                    } else {
                        markNeverStarted(group);
                    }
                } catch (IOException uncertain) {
                    holdForExit(group);
                    failure.addSuppressed(uncertain);
                }
                throw failure;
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
        var evidence = stopGroupWithInterruptRetry(group, deadline(timeout));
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

    /** Stops only the native groups for a target whose cleanup permit already excludes new launches. */
    public boolean stopCleanupProcesses(UUID activity, Duration timeout) throws IOException, InterruptedException {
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
        if (group.exitEvidence != null) {
            activities.confirmProcessExit(group.ticket.runId(), group.ticket.launchId());
        }
    }

    private void markNeverStarted(Group group) {
        group.stopLock.lock();
        try {
            if (group.exitEvidence == null) {
                group.cleanupHome();
                group.exitEvidence = ExitEvidence.neverStarted();
            }
            liveGroups.remove(group.ticket.launchId(), group);
            activities.confirmProcessExit(group.ticket.runId(), group.ticket.launchId());
        } finally {
            group.stopLock.unlock();
        }
    }

    private boolean stopLaunch(LaunchTicket ticket, long deadline) throws IOException, InterruptedException {
        Group group = liveGroups.get(ticket.launchId());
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
        if (!controller.findRunLaunches(ticket.runId()).contains(ticket)) {
            // This ticket was selected under the workspace lease. A concurrent
            // confirmed stop may already have retired it before this lookup.
            return true;
        }
        return controller.stopAndConfirm(ticket, remaining).groupExited();
    }

    private ExitEvidence stopGroup(Group group, long deadline) throws IOException, InterruptedException {
        var confirmed = group.exitEvidence;
        if (confirmed != null) {
            return confirmed;
        }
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
                group.cleanupHome();
                group.exitEvidence = evidence;
                liveGroups.remove(group.ticket.launchId(), group);
                activities.confirmProcessExit(group.ticket.runId(), group.ticket.launchId());
                log.debug("process_task_exit_confirmed task_id={} activity_id={} launch_id={} worker_id={} incarnation_id={}",
                        group.taskId, group.ticket.runId(), group.ticket.launchId(), worker.workerId(), worker.incarnationId());
            } else {
                holdForExit(group);
            }
            return evidence;
        } finally {
            group.stopLock.unlock();
        }
    }

    private ExitEvidence stopGroupWithInterruptRetry(Group group, long deadline) throws IOException, InterruptedException {
        boolean interrupted = Thread.interrupted();
        try {
            while (true) {
                try {
                    return stopGroup(group, deadline);
                } catch (InterruptedException | java.nio.channels.ClosedByInterruptException stopped) {
                    // Stop can interrupt an admitted Java writer while its supervisor
                    // is confirming exit. Keep the same deadline and the shared evidence.
                    interrupted = true;
                    Thread.interrupted();
                    if (remaining(deadline).isZero()) {
                        throw stopped;
                    }
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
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
        private final UUID taskId;
        private final ReentrantLock stopLock = new ReentrantLock();
        private Path privateHome;
        private volatile ExitEvidence exitEvidence;

        private void cleanupHome() {
            if (privateHome != null) {
                try {
                    org.springframework.util.FileSystemUtils.deleteRecursively(privateHome);
                } catch (IOException failure) {
                    log.warn("Failed to remove command HOME for launch {}", ticket.launchId());
                }
            }
        }

        private Group(LaunchTicket ticket, UUID taskId) {
            this.ticket = ticket;
            this.taskId = taskId;
        }
    }

    public static final class TaskCleanupException extends IllegalStateException {
        public TaskCleanupException(Throwable cause) {
            super("Task process cleanup failed", cause);
        }
    }

    public final class Task implements AutoCloseable {
        private final UUID id = UUID.randomUUID();
        private final Duration timeout;
        private final List<Group> launches = new ArrayList<>();
        private final Map<Group, Runnable> cleanups = new java.util.IdentityHashMap<>();
        private boolean closing;

        private Task(Duration timeout) {
            if (timeout.isZero() || timeout.isNegative()) {
                throw new IllegalArgumentException("Task stop timeout must be positive");
            }
            this.timeout = timeout;
        }

        @Override
        public void close() {
            if (closing) {
                return;
            }
            if (currentTask.get() != this) {
                throw new IllegalStateException("Process task must close on its owner thread");
            }
            closing = true;
            long deadline = deadline(timeout);
            boolean interrupted = Thread.interrupted();
            RuntimeException failed = null;
            try {
                for (var group : launches) {
                    if (group.exitEvidence == null) {
                        try {
                            controller.requestStop(group.ticket);
                        } catch (RuntimeException failure) {
                            // The confirmed stop operation below still needs to visit this launch
                            // and all the other launches, even if an initial signal failed.
                            log.warn("Initial stop signal failed for launch {}", group.ticket.launchId(), failure);
                        }
                    }
                }
                for (var group : launches) {
                    try {
                        var evidence = stopGroupWithInterruptRetry(group, deadline);
                        if (!evidence.groupExited()) {
                            throw new IOException("Task process exit was not confirmed");
                        }
                        interrupted |= Thread.interrupted();
                        var cleanup = cleanups.remove(group);
                        if (cleanup != null) {
                            cleanup.run();
                        }
                    } catch (IOException | InterruptedException | RuntimeException failure) {
                        interrupted |= Thread.interrupted() || failure instanceof InterruptedException;
                        if (group.exitEvidence == null) {
                            holdForExit(group);
                            quarantineUnconfirmedStop();
                        }
                        if (failed == null) {
                            failed = new TaskCleanupException(failure);
                        } else {
                            failed.addSuppressed(failure);
                        }
                    }
                }
            } finally {
                currentTask.remove();
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
                log.debug("Process task {} closed on worker {}, failed={}", id, worker.workerId(), failed != null);
            }
            if (failed != null) {
                throw failed;
            }
        }
    }
}
