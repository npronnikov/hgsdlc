package ru.hgd.sdlc.application.assistant.service;

import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess;
import ru.hgd.sdlc.application.assistant.port.out.AssistantOwnerRouting;
import ru.hgd.sdlc.application.assistant.port.out.AssistantTurnHistory;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationOwnerStore;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationOwnerStore.Binding;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.support.WorkerExecutionMode;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
@Conditional(WorkerExecutionMode.V2Schema.class)
public class AssistantConversationOwnership implements AssistantConversationAccess {
    private final AssistantTurnHistory chats;
    private final AssistantConversationOwnerStore store;
    private final AssistantOwnerRouting routing;
    private final TransactionTemplate transaction;

    public AssistantConversationOwnership(AssistantTurnHistory chats, AssistantConversationOwnerStore store,
            AssistantOwnerRouting routing, PlatformTransactionManager transactions) {
        this.chats = chats;
        this.store = store;
        this.routing = routing;
        this.transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public OwnerAddress bind(UUID id, User user, ChatContext context) {
        String contextKey = chats.requireAssistantKind(id, user.getId()).getContextKey();
        UUID requestedRun = requestedRun(contextKey, context, user);
        for (int attempt = 0; attempt < 2; attempt++) {
            Binding before = read(id, user);
            requireCompatible(before, requestedRun);
            UUID run = before.workerId() == null ? requestedRun : before.runId();
            if (run != null) {
                routing.requireRunView(run, user);
            }
            OwnerAddress accepted = transaction.execute(status -> {
                OwnerIdentity owner = lockOwner(before, run);
                if (run != null) {
                    routing.lockAndAuthorizeRun(run, user, owner);
                }
                Binding locked = store.lock(id, user.getId()).orElseThrow(() -> missing(id));
                requireCompatible(locked, requestedRun);
                if (!locked.equals(before)) {
                    return null;
                }
                OwnerAddress registration = routing.requireCurrentOwner(owner, locked.workerId() != null);
                if (locked.workerId() == null) {
                    store.bind(id, user.getId(), new Binding(owner.workerId(), run));
                }
                return registration;
            });
            if (accepted != null) {
                return accepted;
            }
        }
        throw new ConflictException("Conversation owner changed; retry the request");
    }

    @Override
    public Optional<OwnerAddress> ownerForModels(UUID id, User user) {
        chats.requireAssistantKind(id, user.getId());
        Binding binding = read(id, user);
        authorizeBoundRun(binding, user);
        return Optional.ofNullable(binding.workerId()).map(workerId -> transaction.execute(status -> {
            OwnerIdentity owner = routing.lockExistingOwner(workerId);
            return routing.requireCurrentOwner(owner, true);
        }));
    }

    /** Recheck a current address and the authorized conversation immediately before local I/O. */
    @Override
    public void requireLocal(UUID id, User user, OwnerIdentity addressed, ChatContext context) {
        if (!routing.acceptsLocal(addressed)) {
            throw unavailable();
        }
        var conversation = chats.requireAssistantKind(id, user.getId());
        Binding binding = read(id, user);
        if (!addressed.workerId().equals(binding.workerId())) {
            throw unavailable();
        }
        if (context != null) {
            requireCompatible(binding, requestedRun(conversation.getContextKey(), context, user));
        }
        authorizeBoundRun(binding, user);
        if (binding.runId() != null && !routing.ownsRun(binding.runId(), addressed)) {
            throw unavailable();
        }
        transaction.executeWithoutResult(status -> {
            routing.lockAddressedIncarnation(addressed);
            routing.requireCurrentOwner(addressed, true);
        });
        if (!routing.acceptsLocal(addressed)) {
            throw unavailable();
        }
    }

    private OwnerIdentity lockOwner(Binding before, UUID run) {
        if (before.workerId() != null) return routing.lockExistingOwner(before.workerId());
        if (run == null) return routing.selectUnboundOwner();
        return routing.lockRunOwner(run);
    }

    private Binding read(UUID id, User user) {
        return store.find(id, user.getId()).orElseThrow(() -> missing(id));
    }

    private void authorizeBoundRun(Binding binding, User user) {
        if (binding.runId() != null) {
            routing.requireRunView(binding.runId(), user);
        }
    }

    private static void requireCompatible(Binding binding, UUID requestedRun) {
        if (binding.workerId() != null && requestedRun != null && !requestedRun.equals(binding.runId())) {
            throw new ConflictException("Conversation is already bound to another context");
        }
    }

    private UUID requestedRun(String contextKey, ChatContext context, User user) {
        Set<UUID> runIds = new LinkedHashSet<>();
        if (contextKey != null) {
            int divider = contextKey.indexOf(':');
            if (divider >= 0) {
                addRun(runIds, contextKey.substring(0, divider), contextKey.substring(divider + 1), user);
            }
        }
        if (context.entityIds() != null) {
            for (var entry : context.entityIds()) {
                if (entry != null && entry.type() != null) {
                    addRun(runIds, entry.type(), entry.id(), user);
                }
            }
        }
        if (runIds.size() > 1) {
            throw new ConflictException("Conversation context identifies more than one Run");
        }
        return runIds.stream().findFirst().orElse(null);
    }

    private void addRun(Set<UUID> runs, String type, String value, User user) {
        switch (type.toLowerCase(Locale.ROOT)) {
            case "run" -> runs.add(contextId(value));
            case "gate" -> runs.add(routing.requireGateRun(contextId(value), user));
            default -> { }
        }
    }

    private static UUID contextId(String value) {
        try {
            return UUID.fromString(value == null ? "" : value);
        } catch (IllegalArgumentException ex) {
            throw new ValidationException("Conversation context requires a valid Run or Gate ID");
        }
    }

    private static NotFoundException missing(UUID id) {
        return new NotFoundException("Conversation not found: " + id);
    }

    private RunWorkerUnavailableException unavailable() {
        return new RunWorkerUnavailableException("The assigned assistant worker is unavailable");
    }
}
