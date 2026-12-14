package ru.hgd.sdlc.application.execution.service;

import ru.hgd.sdlc.application.execution.port.in.LocalWorkerRegistration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;

import java.net.URI;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.Predicate;

/** One JVM generation; the workspace callbacks are supplied by process and volume recovery. */
public class WorkerRegistrationSession implements LocalWorkerRegistration {
    private enum Phase { NEW, STARTING, ACTIVE, SHUTTING_DOWN, STOPPED, LOST }

    private final Registration configuration;
    private final WorkerRegistryRepository registry;
    private final IntSupplier capacity;
    private final BooleanSupplier ownsWorkspace;
    private final BooleanSupplier previousWritersGone;
    private Phase phase = Phase.NEW;
    private Integer appliedCapacity;

    public WorkerRegistrationSession(String workerId, URI endpoint, String workspaceRoot, String executionProfileKey,
            WorkerRegistryRepository registry, IntSupplier capacity, BooleanSupplier ownsWorkspace,
            BooleanSupplier previousWritersGone) {
        this(new Identity(workerId, UUID.randomUUID()), endpoint, workspaceRoot, executionProfileKey,
                registry, capacity, ownsWorkspace, previousWritersGone);
    }

    /** Reuses the same generation identity as workspace recovery and the local dispatcher. */
    public WorkerRegistrationSession(Identity identity, URI endpoint, String workspaceRoot, String executionProfileKey,
            WorkerRegistryRepository registry, IntSupplier capacity, BooleanSupplier ownsWorkspace,
            BooleanSupplier previousWritersGone) {
        this(identity, endpoint, workspaceRoot, executionProfileKey, registry, capacity, ownsWorkspace,
                previousWritersGone, null);
    }

    public WorkerRegistrationSession(Identity identity, URI endpoint, String workspaceRoot, String executionProfileKey,
            WorkerRegistryRepository registry, IntSupplier capacity, BooleanSupplier ownsWorkspace,
            BooleanSupplier previousWritersGone, UUID workspaceBindingId) {
        this.configuration = new Registration(identity, endpoint, workspaceRoot, executionProfileKey, 0, workspaceBindingId);
        this.registry = registry;
        this.capacity = capacity;
        this.ownsWorkspace = ownsWorkspace;
        this.previousWritersGone = previousWritersGone;
    }

    public Identity identity() {
        return configuration.identity();
    }

    public String workspaceRoot() {
        return configuration.workspaceRoot();
    }

    public String executionProfileKey() {
        return configuration.executionProfileKey();
    }

    public synchronized void registerStarting() {
        if (phase != Phase.NEW || !ownsWorkspace.getAsBoolean()) {
            throw new IllegalStateException("Registration requires exclusive ownership of the verified workspace");
        }
        var registration = new Registration(identity(), configuration.endpoint(), configuration.workspaceRoot(),
                configuration.executionProfileKey(), capacity.getAsInt(), configuration.workspaceBindingId());
        if (!registry.insertStarting(registration)) {
            var current = registry.findByWorkerId(identity().workerId())
                    .orElseThrow(() -> new IllegalStateException("Worker registration disappeared"));
            var existing = current.registration();
            boolean sameStartingIncarnation = existing.identity().equals(identity()) && current.state() == State.STARTING
                    && existing.workspaceRoot().equals(registration.workspaceRoot())
                    && Objects.equals(existing.workspaceBindingId(), registration.workspaceBindingId());
            if (!sameStartingIncarnation && !registry.replaceStarting(registration, existing.identity().incarnationId())) {
                throw new IllegalStateException("Worker registration changed or belongs to a different workspace");
            }
        }
        phase = Phase.STARTING;
    }

    public synchronized boolean publishReady(long settingsRevision, Predicate<Identity> reconcileInterruptedRuns) {
        if (phase != Phase.STARTING || !checkWorkspace() || !previousWritersGone.getAsBoolean()) {
            return false;
        }
        if (!reconcileInterruptedRuns.test(identity()) || !checkWorkspace()) {
            return false;
        }
        if (!registry.markReady(identity(), settingsRevision)) {
            var current = registry.findByWorkerId(identity().workerId()).orElse(null);
            if (!isCurrent(current)) {
                phase = Phase.LOST;
                return false;
            }
            if (current.state() != State.READY || current.settingsAppliedRevision() != settingsRevision) {
                return false;
            }
        }
        registry.claimCatalogOwner(identity());
        phase = Phase.ACTIVE;
        return true;
    }

    public synchronized boolean acknowledgeSettings(long revision, int newCapacity) {
        if ((phase != Phase.STARTING && phase != Phase.ACTIVE) || !checkWorkspace()) {
            return false;
        }
        if (!registry.recordSettingsApplied(identity(), revision, newCapacity)) {
            var current = registry.findByWorkerId(identity().workerId()).orElse(null);
            if (!isCurrent(current) || current.settingsAppliedRevision() != revision) {
                return false;
            }
        }
        appliedCapacity = newCapacity;
        return true;
    }

    public synchronized boolean heartbeat() {
        if (phase == Phase.NEW || phase == Phase.STOPPED || phase == Phase.LOST || !checkWorkspace()) {
            return false;
        }
        if (registry.heartbeat(identity(), appliedCapacity == null ? capacity.getAsInt() : appliedCapacity)) {
            return true;
        }
        phase = Phase.LOST;
        return false;
    }

    public synchronized boolean acceptsWork() {
        return phase == Phase.ACTIVE && checkWorkspace();
    }

    public synchronized boolean canAccessOwnedWorkspace() {
        return (phase == Phase.ACTIVE || phase == Phase.SHUTTING_DOWN) && checkWorkspace();
    }

    public synchronized boolean beginShutdown() {
        if (phase == Phase.STARTING) {
            if (registry.findOperatorShutdown(identity()).isPresent()) {
                return false;
            }
            phase = Phase.LOST;
            return true;
        }
        if (phase == Phase.ACTIVE) {
            if (!checkWorkspace() || !registry.beginDrain(identity())) {
                return false;
            }
            phase = Phase.SHUTTING_DOWN;
        }
        return true;
    }

    public synchronized boolean beginOperatorShutdown() {
        if ((phase != Phase.ACTIVE && phase != Phase.STARTING && phase != Phase.SHUTTING_DOWN)
                || !checkWorkspace() || !previousWritersGone.getAsBoolean()
                || !registry.beginOperatorShutdown(identity())) {
            return false;
        }
        phase = Phase.SHUTTING_DOWN;
        return true;
    }

    public synchronized void finishOperatorShutdown() {
        phase = Phase.STOPPED;
    }

    private boolean checkWorkspace() {
        if (!ownsWorkspace.getAsBoolean()) {
            phase = Phase.LOST;
            return false;
        }
        return true;
    }

    private boolean isCurrent(Entry current) {
        return current != null && current.registration().identity().equals(identity());
    }
}
