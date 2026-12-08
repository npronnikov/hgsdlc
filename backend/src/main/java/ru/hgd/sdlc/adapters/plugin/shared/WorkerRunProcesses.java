package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;

public final class WorkerRunProcesses {
    private final WorkerWorkspaceLease workspace;
    private final UUID instanceId;
    private final Identity worker;
    private final ManagedProcessController controller;
    private final RunActivityRegistry activities = new RunActivityRegistry();
    private final Map<Process, Group> groups = Collections.synchronizedMap(new WeakHashMap<>());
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
        synchronized (group) {
            if (group.exited) {
                return;
            }
            requireWorkspace();
            var evidence = controller.stopAndConfirm(group.ticket, timeout);
            if (!evidence.groupExited()) {
                throw new IOException(evidence.diagnostic());
            }
            group.exited = true;
        }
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
        private boolean exited;

        private Group(LaunchTicket ticket) {
            this.ticket = ticket;
        }
    }
}
