package ru.hgd.sdlc.application.execution.service;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Conditional;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.in.LocalWorkerRegistration;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.OwnedRunAdmission.PlacementRequirements;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.port.out.WorkerSettingQueries;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.net.URI;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** Owner admission for Assistant: lock Worker before Run and leave conversation locking to Assistant. */
@Component
@Conditional(WorkerExecutionMode.V2Schema.class)
public class AssistantExecutionOwnerAccess {
    private final AuthorizationService authorization;
    private final ExecutionRunRepository runs;
    private final RunWorkerQueueRepository queue;
    private final WorkerRegistryRepository registry;
    private final WorkerPlacementService placement;
    private final PlacementRequirements requirements;
    private final WorkerSettingQueries settings;
    private final ObjectProvider<? extends LocalWorkerRegistration> local;

    public AssistantExecutionOwnerAccess(AuthorizationService authorization, ExecutionRunRepository runs,
            RunWorkerQueueRepository queue, WorkerRegistryRepository registry, WorkerPlacementService placement,
            @Nullable PlacementRequirements requirements, WorkerSettingQueries settings,
            ObjectProvider<? extends LocalWorkerRegistration> local) {
        this.authorization = authorization;
        this.runs = runs;
        this.queue = queue;
        this.registry = registry;
        this.placement = placement;
        this.requirements = requirements;
        this.settings = settings;
        this.local = local;
    }

    public Identity lockExistingOwner(String workerId, Supplier<Instant> now) {
        Identity owner = availableOwner(workerId, true, now).identity();
        lockAddressedIncarnation(owner);
        return owner;
    }

    public Identity selectUnboundOwner() {
        if (requirements == null) throw unavailable();
        var profile = requirements.current();
        return placement.select(profile.profileKey(), profile.settingsRevision(), profile.heartbeatTimeout())
                .orElseThrow(this::unavailable);
    }

    public Identity lockRunOwner(UUID runId, Supplier<Instant> now) {
        String workerId = queue.findOwner(runId).orElseThrow(this::unavailable);
        Identity identity = availableOwner(workerId, false, now).identity();
        if (!registry.lockReadyIncarnations(Set.of(identity))) throw unavailable();
        return identity;
    }

    public void lockAddressedIncarnation(Identity owner) {
        if (!registry.lockCurrentIncarnation(owner)) throw unavailable();
    }

    public URI requireCurrentEndpoint(Identity owner, boolean allowDraining, Supplier<Instant> now) {
        Registration registration = availableOwner(owner.workerId(), allowDraining, now);
        if (!registration.identity().equals(owner)) throw unavailable();
        return registration.endpoint();
    }

    public void requireRunView(UUID runId, User user) {
        authorization.requireRunView(runId, user);
    }

    public UUID requireGateRun(UUID gateId, User user) {
        return authorization.requireGateRespond(gateId, user).getRunId();
    }

    public void lockAndAuthorizeRun(UUID runId, User user, Identity owner) {
        runs.findByIdForUpdate(runId).orElseThrow(() -> new NotFoundException("Run not found: " + runId));
        requireRunView(runId, user);
        if (!ownsRun(runId, owner)) throw unavailable();
    }

    public boolean ownsRun(UUID runId, Identity owner) {
        return queue.findOwner(runId).filter(owner.workerId()::equals).isPresent();
    }

    public boolean acceptsLocal(Identity owner) {
        var session = local.getIfAvailable();
        return session != null && session.identity().equals(owner) && session.acceptsWork();
    }

    private Registration availableOwner(String workerId, boolean allowDraining, Supplier<Instant> now) {
        var timeout = WorkerScheduleTimers.heartbeatStaleAfter(settings::findById);
        return registry.findByWorkerId(workerId)
                .filter(entry -> entry.state() == State.READY || (allowDraining && entry.state() == State.DRAINING))
                .filter(entry -> entry.lastHeartbeatAt().isAfter(now.get().minus(timeout)))
                .orElseThrow(this::unavailable).registration();
    }

    private RunWorkerUnavailableException unavailable() {
        return new RunWorkerUnavailableException("The assigned assistant worker is unavailable");
    }
}
