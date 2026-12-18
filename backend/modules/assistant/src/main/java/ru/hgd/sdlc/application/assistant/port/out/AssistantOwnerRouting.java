package ru.hgd.sdlc.application.assistant.port.out;

import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess.OwnerAddress;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess.OwnerIdentity;
import ru.hgd.sdlc.domain.auth.User;

import java.util.UUID;

/** Owner selection, authorization and current-incarnation locking supplied by Orchestration. */
public interface AssistantOwnerRouting {
    OwnerIdentity lockExistingOwner(String workerId);
    OwnerIdentity selectUnboundOwner();
    OwnerIdentity lockRunOwner(UUID runId);

    void lockAddressedIncarnation(OwnerIdentity owner);
    OwnerAddress requireCurrentOwner(OwnerIdentity owner, boolean allowDraining);

    void requireRunView(UUID runId, User user);
    UUID requireGateRun(UUID gateId, User user);
    void lockAndAuthorizeRun(UUID runId, User user, OwnerIdentity owner);
    boolean ownsRun(UUID runId, OwnerIdentity owner);
    boolean acceptsLocal(OwnerIdentity owner);
}
