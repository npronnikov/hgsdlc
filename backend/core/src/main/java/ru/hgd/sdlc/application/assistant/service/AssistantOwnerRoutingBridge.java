package ru.hgd.sdlc.application.assistant.service;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Conditional;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess.OwnerAddress;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess.OwnerIdentity;
import ru.hgd.sdlc.application.assistant.port.in.AssistantDatabaseClock;
import ru.hgd.sdlc.application.assistant.port.out.AssistantOwnerRouting;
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
import ru.hgd.sdlc.application.execution.service.WorkerPlacementService;
import ru.hgd.sdlc.application.execution.service.WorkerScheduleTimers;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.NotFoundException;

import java.util.Set;
import java.util.UUID;

/** Orchestration adapter; locks the registered worker before the Run and leaves conversation locking to Assistant. */
@Component
@Conditional(WorkerExecutionMode.V2Schema.class)
public class AssistantOwnerRoutingBridge implements AssistantOwnerRouting {
    private final AssistantDatabaseClock clock;
    private final AuthorizationService authorization;
    private final ExecutionRunRepository runs;
    private final RunWorkerQueueRepository queue;
    private final WorkerRegistryRepository registry;
    private final WorkerPlacementService placement;
    private final PlacementRequirements requirements;
    private final SettingsRepository settings;
    private final ObjectProvider<? extends LocalWorkerRegistration> local;

    public AssistantOwnerRoutingBridge(AssistantDatabaseClock clock, AuthorizationService authorization,
            ExecutionRunRepository runs, RunWorkerQueueRepository queue, WorkerRegistryRepository registry,
            WorkerPlacementService placement, @Nullable PlacementRequirements requirements, SettingsRepository settings,
            ObjectProvider<? extends LocalWorkerRegistration> local) {
        this.clock = clock;
        this.authorization = authorization;
        this.runs = runs;
        this.queue = queue;
        this.registry = registry;
        this.placement = placement;
        this.requirements = requirements;
        this.settings = settings;
        this.local = local;
    }

    @Override public OwnerIdentity lockExistingOwner(String workerId) {
        OwnerIdentity owner = assistantIdentity(availableOwner(workerId, true).identity());
        lockAddressedIncarnation(owner);
        return owner;
    }

    @Override public OwnerIdentity selectUnboundOwner() {
        if (requirements == null) throw unavailable();
        var profile = requirements.current();
        return placement.select(profile.profileKey(), profile.settingsRevision(), profile.heartbeatTimeout())
                .map(AssistantOwnerRoutingBridge::assistantIdentity).orElseThrow(this::unavailable);
    }

    @Override public OwnerIdentity lockRunOwner(UUID runId) {
        String workerId = queue.findOwner(runId).orElseThrow(this::unavailable);
        Identity identity = availableOwner(workerId, false).identity();
        if (!registry.lockReadyIncarnations(Set.of(identity))) throw unavailable();
        return assistantIdentity(identity);
    }

    @Override public void lockAddressedIncarnation(OwnerIdentity owner) {
        if (!registry.lockCurrentIncarnation(registryIdentity(owner))) throw unavailable();
    }

    @Override public OwnerAddress requireCurrentOwner(OwnerIdentity owner, boolean allowDraining) {
        Registration registration = availableOwner(owner.workerId(), allowDraining);
        if (!registration.identity().equals(registryIdentity(owner))) throw unavailable();
        return new OwnerAddress(owner, registration.endpoint());
    }

    @Override public void requireRunView(UUID runId, User user) {
        authorization.requireRunView(runId, user);
    }

    @Override public UUID requireGateRun(UUID gateId, User user) {
        return authorization.requireGateRespond(gateId, user).getRunId();
    }

    @Override public void lockAndAuthorizeRun(UUID runId, User user, OwnerIdentity owner) {
        runs.findByIdForUpdate(runId).orElseThrow(() -> new NotFoundException("Run not found: " + runId));
        requireRunView(runId, user);
        if (!ownsRun(runId, owner)) throw unavailable();
    }

    @Override public boolean ownsRun(UUID runId, OwnerIdentity owner) {
        return queue.findOwner(runId).filter(owner.workerId()::equals).isPresent();
    }

    @Override public boolean acceptsLocal(OwnerIdentity owner) {
        var session = local.getIfAvailable();
        return session != null && session.identity().equals(registryIdentity(owner)) && session.acceptsWork();
    }

    private Registration availableOwner(String workerId, boolean allowDraining) {
        var timeout = WorkerScheduleTimers.heartbeatStaleAfter(settings::findById);
        return registry.findByWorkerId(workerId)
                .filter(entry -> entry.state() == State.READY || (allowDraining && entry.state() == State.DRAINING))
                .filter(entry -> entry.lastHeartbeatAt().isAfter(clock.now().minus(timeout)))
                .orElseThrow(this::unavailable).registration();
    }

    private static OwnerIdentity assistantIdentity(Identity identity) {
        return new OwnerIdentity(identity.workerId(), identity.incarnationId());
    }

    private static Identity registryIdentity(OwnerIdentity owner) {
        return new Identity(owner.workerId(), owner.incarnationId());
    }

    private RunWorkerUnavailableException unavailable() {
        return new RunWorkerUnavailableException("The assigned assistant worker is unavailable");
    }
}
