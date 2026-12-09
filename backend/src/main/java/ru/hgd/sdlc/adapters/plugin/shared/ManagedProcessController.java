package ru.hgd.sdlc.adapters.plugin.shared;

import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessExecutionRequest;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

public class ManagedProcessController {
    private final LaunchTicketStore tickets;
    private final PlatformProcessGroups platform;
    private final Set<UUID> confirmedBeforeSpawn = ConcurrentHashMap.newKeySet();
    private final ConcurrentMap<UUID, CompletableFuture<Void>> launching = new ConcurrentHashMap<>();

    public ManagedProcessController(LaunchTicketStore tickets, PlatformProcessGroups platform) {
        this.tickets = tickets;
        this.platform = platform;
    }

    public ManagedProcess spawn(LaunchTicket ticket, ProcessExecutionRequest request) throws IOException {
        return spawn(ticket, request, () -> true);
    }

    public ManagedProcess spawn(LaunchTicket ticket, ProcessExecutionRequest request, BooleanSupplier authorizeStart)
            throws IOException {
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
            try {
                tickets.persist(ticket);
            } catch (LaunchTicketStore.LinkedPublicationException uncertain) {
                retireNeverStarted(ticket, uncertain);
                throw uncertain;
            }
            try {
                return new ManagedProcess(ticket, platform.spawn(ticket, request, authorizeStart));
            } catch (IOException failure) {
                if (!(failure instanceof StartUnconfirmedException) && platform.confirmedNeverStarted(ticket)) {
                    retireNeverStarted(ticket, failure);
                }
                throw failure;
            }
        } finally {
            // Even when spawn has an unknown outcome, the backend call is no longer in progress.
            finished.complete(null);
            launching.remove(ticket.launchId(), finished);
        }
    }

    void requestStop(LaunchTicket ticket) {
        platform.requestStop(ticket);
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
        if (confirmedBeforeSpawn.contains(ticket.launchId())) {
            retire(stored);
            return ExitEvidence.neverStarted();
        }
        if (!platform.supportsSupervisorTickets() && tickets.isSupervisorLaunch(stored)) {
            return new ExitEvidence(false, "Supervisor ticket requires supervisor exit evidence");
        }
        ExitEvidence evidence = platform.stopAndConfirm(stored, remaining);
        if (evidence.groupExited()) {
            retire(stored);
        }
        return evidence;
    }

    private void retireNeverStarted(LaunchTicket ticket, IOException failure) {
        confirmedBeforeSpawn.add(ticket.launchId());
        try {
            retire(ticket);
        } catch (IOException couldNotRetire) {
            failure.addSuppressed(couldNotRetire);
        }
    }

    private void retire(LaunchTicket ticket) throws IOException {
        tickets.retire(ticket);
        platform.retired(ticket);
        confirmedBeforeSpawn.remove(ticket.launchId());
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

    List<LaunchTicket> readLaunches() throws IOException {
        return tickets.readAll();
    }

    void retireFencedLaunches(Set<UUID> fencedIncarnations) throws IOException {
        for (var ticket : tickets.readAll()) {
            if (fencedIncarnations.contains(ticket.incarnationId())) {
                retire(ticket);
            } else {
                throw new IOException("Launch ticket belongs to a generation without recovery evidence");
            }
        }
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

        default Process spawn(LaunchTicket ticket, ProcessExecutionRequest request, BooleanSupplier authorizeStart)
                throws IOException {
            if (!authorizeStart.getAsBoolean()) {
                throw new ProcessCancelledException("Stop closed process launch admission");
            }
            return spawn(ticket, request);
        }

        default boolean confirmedNeverStarted(LaunchTicket ticket) {
            return false;
        }

        default boolean supportsSupervisorTickets() {
            return false;
        }

        ExitEvidence stopAndConfirm(LaunchTicket ticket, Duration timeout) throws IOException, InterruptedException;

        default void requestStop(LaunchTicket ticket) {}

        default void retired(LaunchTicket ticket) {}
    }

    public static final class StartUnconfirmedException extends IOException {
        private final Process process;

        public StartUnconfirmedException(Process process, IOException cause) {
            super("Supervisor start outcome is unconfirmed", cause);
            this.process = Objects.requireNonNull(process);
        }

        public Process process() {
            return process;
        }
    }

    public record ManagedProcess(LaunchTicket ticket, Process process) {}
}
