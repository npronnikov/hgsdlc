package ru.hgd.sdlc.application.assistant.service;

import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess.OwnerAddress;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess.OwnerIdentity;
import ru.hgd.sdlc.application.assistant.port.in.AssistantDatabaseClock;
import ru.hgd.sdlc.application.assistant.port.out.AssistantOwnerRouting;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.service.AssistantExecutionOwnerAccess;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

/** Adapts the Orchestration owner contract to Assistant's conversation ownership port. */
@Component
@Conditional(WorkerExecutionMode.V2Schema.class)
public class AssistantOwnerRoutingBridge implements AssistantOwnerRouting {
    private final AssistantDatabaseClock clock;
    private final AssistantExecutionOwnerAccess access;

    public AssistantOwnerRoutingBridge(AssistantDatabaseClock clock, AssistantExecutionOwnerAccess access) {
        this.clock = clock;
        this.access = access;
    }

    @Override public OwnerIdentity lockExistingOwner(String workerId) {
        return assistantIdentity(access.lockExistingOwner(workerId, clock::now));
    }

    @Override public OwnerIdentity selectUnboundOwner() {
        return assistantIdentity(access.selectUnboundOwner());
    }

    @Override public OwnerIdentity lockRunOwner(UUID runId) {
        return assistantIdentity(access.lockRunOwner(runId, clock::now));
    }

    @Override public void lockAddressedIncarnation(OwnerIdentity owner) {
        access.lockAddressedIncarnation(registryIdentity(owner));
    }

    @Override public OwnerAddress requireCurrentOwner(OwnerIdentity owner, boolean allowDraining) {
        return new OwnerAddress(owner, access.requireCurrentEndpoint(registryIdentity(owner), allowDraining, clock::now));
    }

    @Override public void requireRunView(UUID runId, User user) {
        access.requireRunView(runId, user);
    }

    @Override public UUID requireGateRun(UUID gateId, User user) {
        return access.requireGateRun(gateId, user);
    }

    @Override public void lockAndAuthorizeRun(UUID runId, User user, OwnerIdentity owner) {
        access.lockAndAuthorizeRun(runId, user, registryIdentity(owner));
    }

    @Override public boolean ownsRun(UUID runId, OwnerIdentity owner) {
        return access.ownsRun(runId, registryIdentity(owner));
    }

    @Override public boolean acceptsLocal(OwnerIdentity owner) {
        return access.acceptsLocal(registryIdentity(owner));
    }

    private static OwnerIdentity assistantIdentity(Identity identity) {
        return new OwnerIdentity(identity.workerId(), identity.incarnationId());
    }

    private static Identity registryIdentity(OwnerIdentity owner) {
        return new Identity(owner.workerId(), owner.incarnationId());
    }
}
