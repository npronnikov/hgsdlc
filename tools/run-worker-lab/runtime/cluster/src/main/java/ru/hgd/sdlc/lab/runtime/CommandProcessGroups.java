package ru.hgd.sdlc.lab.runtime;

import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.UUID;

/** Uses the same durable native containment as ACP for standalone run commands, including Git. */
@Service
public class CommandProcessGroups {
    private final AcpProcessGroups groups;
    private final WorkerTestControls controls;

    public CommandProcessGroups(AcpProcessGroups groups, WorkerTestControls controls) {
        this.groups = groups;
        this.controls = controls;
    }

    public Managed start(UUID runId, ProcessBuilder builder) throws IOException {
        var ticket = groups.reserve(runId, false);
        Process process = null;
        try {
            process = groups.spawn(ticket, builder);
            if (builder.command().contains("-lc") || builder.command().contains("-c")) {
                controls.hit(WorkerTestControls.Point.AFTER_COMMAND_SPAWN, runId);
            }
            groups.prepareToInitialize(ticket, process);
            return new Managed(process, ticket);
        } catch (IOException | RuntimeException failure) {
            try { groups.stop(ticket); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            if (process != null) closeStreams(process);
            throw failure;
        }
    }

    public final class Managed implements AutoCloseable {
        private final Process process;
        private final AcpProcessGroups.Launch ticket;
        private boolean stopped;

        private Managed(Process process, AcpProcessGroups.Launch ticket) {
            this.process = process;
            this.ticket = ticket;
        }

        public Process process() { return process; }

        @Override public void close() {
            if (stopped) return;
            // stop() verifies all descendants; a failure retains the ticket for stop/startup cleanup.
            groups.stop(ticket);
            boolean interrupted = Thread.interrupted();
            try {
                for (;;) {
                    try { process.waitFor(); break; }
                    catch (InterruptedException stoppedAgain) { interrupted = true; }
                }
            } finally {
                closeStreams(process);
                if (interrupted) Thread.currentThread().interrupt();
            }
            stopped = true;
        }
    }

    private static void closeStreams(Process process) {
        try { process.getOutputStream().close(); } catch (IOException ignored) { }
        try { process.getInputStream().close(); } catch (IOException ignored) { }
        try { process.getErrorStream().close(); } catch (IOException ignored) { }
    }
}
