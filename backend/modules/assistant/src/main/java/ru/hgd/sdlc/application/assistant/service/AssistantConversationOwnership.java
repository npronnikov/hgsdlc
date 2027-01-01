package ru.hgd.sdlc.application.assistant.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.assistant.model.AssistantScreen;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationOwnerStore.Binding;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationOwnerStore;
import ru.hgd.sdlc.application.assistant.port.out.AssistantOwnerRouting;
import ru.hgd.sdlc.application.assistant.port.out.AssistantTurnHistory;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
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
    public OwnerAddress previewOwner(ChatContext context, User user) {
        AssistantTurnInput.validateContext(context);
        UUID run = requestedRun(null, context, user);
        if (run != null) routing.requireRunView(run, user);
        return transaction.execute(status -> {
            OwnerIdentity owner = run == null ? routing.selectUnboundOwner() : routing.lockRunOwner(run);
            return routing.requireCurrentOwner(owner, run != null);
        });
    }

    @Override
    public void requirePreviewOwner(ChatContext context, User user, OwnerIdentity addressed) {
        AssistantTurnInput.validateContext(context);
        if (!routing.acceptsLocal(addressed)) throw unavailable();
        UUID run = requestedRun(null, context, user);
        if (run != null) {
            routing.requireRunView(run, user);
            if (!routing.ownsRun(run, addressed)) throw unavailable();
        }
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
            requireMatchingPage(contextKey, context);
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
        if (contextKey != null && !runIds.isEmpty() && !contextKey.startsWith("run:")) {
            throw new ConflictException("Run context requires its own conversation");
        }
        return runIds.stream().findFirst().orElse(null);
    }

    // Match identifiers before routing and once more on the worker. Otherwise a generic chat could
    // retain protected data while subsequent checks would only authorize the generic page.
    private static void requireMatchingPage(String key, ChatContext context) {
        var ui = context.ui();
        var screen = ui == null ? null : ui.screen();
        if (screen != null && key.startsWith("screen:") && !key.equals("screen:" + screen)) {
            throw pageMismatch();
        }
        // Benchmark report and evidence resolvers also read IDs straight from the UI route.
        if (screen == AssistantScreen.BENCHMARK) {
            String route = ui.route();
            String[] page = key.split(":", 3);
            boolean matches = switch (page[0]) {
                case "benchmark" -> "/benchmark/new".equals(route) || ("/benchmark/" + page[1]).equals(route);
                case "benchmark-run" -> ("/benchmark/runs/" + page[1]).equals(route);
                case "benchmark-case" -> ("/benchmark/runs/" + page[1] + "/cases/" + page[2]).equals(route);
                case "draft" -> key.startsWith("draft:BENCHMARK:") && "/benchmark/new".equals(route);
                default -> key.equals("screen:BENCHMARK") && "/benchmark".equals(route);
            };
            if (!matches) throw pageMismatch();
        }
        if (context.entityIds() == null) return;
        for (var entry : context.entityIds()) {
            if (entry == null || entry.type() == null || entry.id() == null) continue;
            String value = entry.id().trim();
            boolean matches = switch (entry.type().trim().toUpperCase(Locale.ROOT)) {
                case "PROJECT" -> key.equals((screen == AssistantScreen.AUTONOMY
                        ? "project-autonomy:" : "project-settings:") + value);
                case "BENCHMARK" -> key.equals("benchmark:" + value);
                case "BENCHMARK_RUN" -> key.equals("benchmark-run:" + value)
                        || key.startsWith("benchmark-case:" + value + ":");
                case "BENCHMARK_CASE" -> key.startsWith("benchmark-case:") && key.endsWith(":" + value);
                default -> true;
            };
            if (!matches) throw pageMismatch();
        }
    }

    private static ConflictException pageMismatch() {
        return new ConflictException("The selected page does not match this conversation");
    }

    private void addRun(Set<UUID> runs, String type, String value, User user) {
        switch (type.trim().toLowerCase(Locale.ROOT)) {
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
