package ru.hgd.sdlc.application.assistant.service;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Conditional;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationOwnerStore;
import ru.hgd.sdlc.application.execution.port.in.LocalWorkerRegistration;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationOwnerStore.Binding;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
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
    private final AssistantChatService chats;
    private final AssistantConversationOwnerStore store;
    private final AuthorizationService authorization;
    private final ExecutionRunRepository runs;
    private final RunWorkerQueueRepository queue;
    private final WorkerRegistryRepository registry;
    private final WorkerPlacementService placement;
    private final PlacementRequirements requirements;
    private final SettingsRepository settings;
    private final ObjectProvider<? extends LocalWorkerRegistration> local;
    private final TransactionTemplate transaction;

    public AssistantConversationOwnership(AssistantChatService chats, AssistantConversationOwnerStore store,
            AuthorizationService authorization, ExecutionRunRepository runs, RunWorkerQueueRepository queue,
            WorkerRegistryRepository registry, WorkerPlacementService placement, @Nullable PlacementRequirements requirements,
            SettingsRepository settings, ObjectProvider<? extends LocalWorkerRegistration> local,
            PlatformTransactionManager transactions) {
        this.chats = chats;
        this.store = store;
        this.authorization = authorization;
        this.runs = runs;
        this.queue = queue;
        this.registry = registry;
        this.placement = placement;
        this.requirements = requirements;
        this.settings = settings;
        this.local = local;
        this.transaction = new TransactionTemplate(transactions);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    @Override
    public Registration bind(UUID id, User user, ChatContext context) {
        String contextKey = chats.requireAssistantKind(id, user.getId()).getContextKey();
        UUID requestedRun = requestedRun(contextKey, context, user);
        for (int attempt = 0; attempt < 2; attempt++) {
            Binding before = read(id, user);
            requireCompatible(before, requestedRun);
            UUID run = before.workerId() == null ? requestedRun : before.runId();
            if (run != null) {
                authorization.requireRunView(run, user);
            }
            Registration accepted = transaction.execute(status -> {
                Identity owner = lockOwner(before, run);
                if (run != null) {
                    runs.findByIdForUpdate(run)
                            .orElseThrow(() -> new NotFoundException("Run not found: " + run));
                    authorization.requireRunView(run, user);
                    if (queue.findOwner(run).filter(owner.workerId()::equals).isEmpty()) {
                        throw unavailable();
                    }
                }
                Binding locked = store.lock(id, user.getId()).orElseThrow(() -> missing(id));
                requireCompatible(locked, requestedRun);
                if (!locked.equals(before)) {
                    return null;
                }
                Registration registration = requireCurrentOwner(owner, locked.workerId() != null);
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

    public Optional<Registration> ownerForModels(UUID id, User user) {
        chats.requireAssistantKind(id, user.getId());
        Binding binding = read(id, user);
        authorizeBoundRun(binding, user);
        return Optional.ofNullable(binding.workerId()).map(workerId -> transaction.execute(status -> {
            Identity owner = availableOwner(workerId, true).identity();
            lockBoundIncarnation(owner);
            return requireCurrentOwner(owner, true);
        }));
    }

    /** Recheck a current address and the authorized conversation immediately before local I/O. */
    @Override
    public void requireLocal(UUID id, User user, Identity addressed, ChatContext context) {
        var session = local.getIfAvailable();
        if (session == null || !session.identity().equals(addressed) || !session.acceptsWork()) {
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
        if (binding.runId() != null && queue.findOwner(binding.runId()).filter(addressed.workerId()::equals).isEmpty()) {
            throw unavailable();
        }
        transaction.executeWithoutResult(status -> {
            lockBoundIncarnation(addressed);
            requireCurrentOwner(addressed, true);
        });
        if (!session.acceptsWork()) {
            throw unavailable();
        }
    }

    private Identity lockOwner(Binding before, UUID run) {
        if (before.workerId() != null) {
            Identity owner = availableOwner(before.workerId(), true).identity();
            lockBoundIncarnation(owner);
            return owner;
        }
        if (run == null) {
            if (requirements == null) {
                throw unavailable();
            }
            var profile = requirements.current();
            return placement.select(profile.profileKey(), profile.settingsRevision(), profile.heartbeatTimeout())
                    .orElseThrow(this::unavailable);
        }
        String workerId = queue.findOwner(run).orElseThrow(this::unavailable);
        Identity identity = availableOwner(workerId, false).identity();
        if (!registry.lockReadyIncarnations(Set.of(identity))) {
            throw unavailable();
        }
        return identity;
    }

    private void lockBoundIncarnation(Identity owner) {
        if (!registry.lockCurrentIncarnation(owner)) {
            throw unavailable();
        }
    }

    private Registration requireCurrentOwner(Identity owner, boolean allowDraining) {
        Registration registration = availableOwner(owner.workerId(), allowDraining);
        if (!registration.identity().equals(owner)) {
            throw unavailable();
        }
        return registration;
    }

    private Registration availableOwner(String workerId, boolean allowDraining) {
        var timeout = WorkerScheduleTimers.heartbeatStaleAfter(settings::findById);
        return registry.findByWorkerId(workerId)
                .filter(entry -> entry.state() == State.READY || (allowDraining && entry.state() == State.DRAINING))
                .filter(entry -> entry.lastHeartbeatAt().isAfter(store.now().minus(timeout)))
                .orElseThrow(this::unavailable).registration();
    }

    private Binding read(UUID id, User user) {
        return store.find(id, user.getId()).orElseThrow(() -> missing(id));
    }

    private void authorizeBoundRun(Binding binding, User user) {
        if (binding.runId() != null) {
            authorization.requireRunView(binding.runId(), user);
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
            case "gate" -> runs.add(authorization.requireGateRespond(contextId(value), user).getRunId());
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
