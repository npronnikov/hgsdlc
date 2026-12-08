package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public class ManagedProcessController {
    private final LaunchTicketStore tickets;
    private final PlatformProcessGroups platform;
    private final ConcurrentMap<UUID, CompletableFuture<Void>> launching = new ConcurrentHashMap<>();

    public ManagedProcessController(LaunchTicketStore tickets, PlatformProcessGroups platform) {
        this.tickets = tickets;
        this.platform = platform;
    }

    public ManagedProcess spawn(LaunchTicket ticket, ProcessExecutionRequest request) throws IOException {
        if (!ticket.runId().equals(request.runId())
                || !ticket.workingDirectory().equals(request.workingDirectory())
                || !Objects.equals(ticket.stdoutPath(), request.stdoutPath())
                || !Objects.equals(ticket.stderrPath(), request.stderrPath())) {
            throw new IllegalArgumentException("Process request does not match the launch ticket");
        }
        var finished = new CompletableFuture<Void>();
        if (launching.putIfAbsent(ticket.launchId(), finished) != null) {
            throw new IOException("Process launch is already in progress");
        }
        try {
            tickets.persist(ticket);
            return new ManagedProcess(ticket, platform.spawn(ticket, request));
        } finally {
            // Even when spawn has an unknown outcome, the backend call is no longer in progress.
            finished.complete(null);
            launching.remove(ticket.launchId(), finished);
        }
    }

    public ExitEvidence stopAndConfirm(LaunchTicket ticket, Duration timeout) throws IOException, InterruptedException {
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("Process group stop timeout must be positive");
        }
        Duration remaining = awaitSpawn(ticket.launchId(), timeout);
        if (remaining.isZero() || remaining.isNegative()) {
            return new ExitEvidence(false, "Process launch is still being confirmed");
        }
        LaunchTicket stored = tickets.requireStored(ticket);
        ExitEvidence evidence = platform.stopAndConfirm(stored, remaining);
        if (evidence.groupExited()) {
            tickets.retire(stored);
        }
        return evidence;
    }

    private Duration awaitSpawn(UUID launchId, Duration timeout) throws IOException, InterruptedException {
        var outstanding = launching.get(launchId);
        if (outstanding == null) {
            return timeout;
        }
        long started = System.nanoTime();
        try {
            outstanding.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
            return timeout.minusNanos(System.nanoTime() - started);
        } catch (TimeoutException pending) {
            return Duration.ZERO;
        } catch (ExecutionException impossible) {
            throw new IOException("Unable to confirm process launch completion", impossible);
        }
    }

    List<LaunchTicket> findRunLaunches(UUID runId) throws IOException {
        return tickets.readAll().stream().filter(ticket -> ticket.runId().equals(runId)).toList();
    }

    void recoverPreviousLaunches(UUID currentIncarnation, Duration timeout) throws IOException, InterruptedException {
        for (var ticket : tickets.readAll()) {
            if (!ticket.incarnationId().equals(currentIncarnation)) {
                var evidence = stopAndConfirm(ticket, timeout);
                if (!evidence.groupExited()) {
                    throw new IOException("Previous process group is still active: " + evidence.diagnostic());
                }
            }
        }
    }

    public interface PlatformProcessGroups {
        Process spawn(LaunchTicket ticket, ProcessExecutionRequest request) throws IOException;

        ExitEvidence stopAndConfirm(LaunchTicket ticket, Duration timeout) throws IOException, InterruptedException;
    }

    public record ManagedProcess(LaunchTicket ticket, Process process) {}
}
