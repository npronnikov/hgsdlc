package ru.hgd.sdlc.application.assistant.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import ru.hgd.sdlc.application.assistant.model.ChatContext;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationOwnerStore;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess.OwnerIdentity;
import ru.hgd.sdlc.application.assistant.port.in.AssistantConversationAccess.OwnerAddress;
import ru.hgd.sdlc.application.assistant.port.out.AssistantConversationOwnerStore.Binding;
import ru.hgd.sdlc.application.authz.AuthorizationService;
import ru.hgd.sdlc.application.execution.exception.RunWorkerUnavailableException;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Entry;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.State;
import ru.hgd.sdlc.application.execution.service.OwnedRunAdmission.PlacementRequirements;
import ru.hgd.sdlc.application.execution.service.WorkerPlacementService;
import ru.hgd.sdlc.application.execution.service.AssistantExecutionOwnerAccess;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.application.settings.port.out.SettingsRepository;
import ru.hgd.sdlc.domain.assistant.AssistantConversationEntity;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AssistantConversationOwnershipTest {
    private static final Instant NOW = Instant.parse("2026-12-10T09:00:00Z");
    private static final String WORKER_ID = "test/jobs/hgsdlc-worker-0";

    private final UUID conversationId = UUID.randomUUID();
    private final UUID runId = UUID.randomUUID();
    private final User user = User.builder().id(UUID.randomUUID()).build();
    private final Identity owner = new Identity(WORKER_ID, UUID.randomUUID());
    private final Binding binding = new Binding(WORKER_ID, runId);
    private final ChatContext context = new ChatContext("Continue", null,
            List.of(new ChatContext.EntityId("run", runId.toString())));
    private final AssistantChatService chats = mock(AssistantChatService.class);
    private final AssistantConversationOwnerStore store = mock(AssistantConversationOwnerStore.class);
    private final AuthorizationService authorization = mock(AuthorizationService.class);
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final RunWorkerQueueRepository queue = mock(RunWorkerQueueRepository.class);
    private final WorkerRegistryRepository registry = mock(WorkerRegistryRepository.class);
    private final WorkerRegistrationSession worker = mock(WorkerRegistrationSession.class);
    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private AssistantConversationOwnership ownership;

    @BeforeEach
    void configureBoundConversation() {
        when(chats.requireAssistantKind(conversationId, user.getId()))
                .thenReturn(AssistantConversationEntity.builder().build());
        when(store.find(conversationId, user.getId())).thenReturn(Optional.of(binding));
        when(store.lock(conversationId, user.getId())).thenReturn(Optional.of(binding));
        when(store.now()).thenReturn(NOW);
        when(queue.findOwner(runId)).thenReturn(Optional.of(WORKER_ID));
        when(runs.findByIdForUpdate(runId)).thenReturn(Optional.of(RunEntity.builder().id(runId).build()));
        when(worker.identity()).thenReturn(owner);
        when(worker.acceptsWork()).thenReturn(true);
        when(registry.lockCurrentIncarnation(owner)).thenReturn(true);
        when(registry.findByWorkerId(WORKER_ID)).thenReturn(Optional.of(entry(owner, State.DRAINING, NOW)));
        when(transactions.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        @SuppressWarnings("unchecked")
        ObjectProvider<WorkerRegistrationSession> local = mock(ObjectProvider.class);
        when(local.getIfAvailable()).thenReturn(worker);

        ownership = new AssistantConversationOwnership(chats, store,
                new AssistantOwnerRoutingBridge(store, new AssistantExecutionOwnerAccess(authorization, runs, queue, registry,
                        mock(WorkerPlacementService.class), mock(PlacementRequirements.class), mock(SettingsRepository.class), local)),
                transactions);
    }

    @Test
    void existingBindingRoutesToDrainingOwnerAndChecksIncarnation() {
        assertThat(ownership.bind(conversationId, user, context).identity()).isEqualTo(assistantOwner(owner));

        verify(registry).lockCurrentIncarnation(owner);
        verify(registry, never()).lockReadyIncarnations(any());
        verify(store, never()).bind(eq(conversationId), eq(user.getId()), any());
    }

    @Test
    void modelsAndLocalTurnsKeepUsingDrainingOwner() {
        assertThat(ownership.ownerForModels(conversationId, user)).map(OwnerAddress::identity).contains(assistantOwner(owner));
        ownership.requireLocal(conversationId, user, assistantOwner(owner), context);

        verify(registry, times(2)).lockCurrentIncarnation(owner);
    }

    @Test
    void newRunBindingRequiresReadyOwner() {
        var unbound = new Binding(null, null);
        when(store.find(conversationId, user.getId())).thenReturn(Optional.of(unbound));
        when(store.lock(conversationId, user.getId())).thenReturn(Optional.of(unbound));

        assertThatThrownBy(() -> ownership.bind(conversationId, user, context))
                .isInstanceOf(RunWorkerUnavailableException.class);
        verify(store, never()).bind(eq(conversationId), eq(user.getId()), any());

        when(registry.findByWorkerId(WORKER_ID)).thenReturn(Optional.of(entry(owner, State.READY, NOW)));
        when(registry.lockReadyIncarnations(Set.of(owner))).thenReturn(true);

        assertThat(ownership.bind(conversationId, user, context).identity()).isEqualTo(assistantOwner(owner));
        verify(store).bind(conversationId, user.getId(), binding);
    }

    @Test
    void modelsRejectAReplacementIncarnationDiscoveredAfterLocking() {
        var replacement = new Identity(WORKER_ID, UUID.randomUUID());
        when(registry.findByWorkerId(WORKER_ID))
                .thenReturn(Optional.of(entry(owner, State.DRAINING, NOW)))
                .thenReturn(Optional.of(entry(replacement, State.DRAINING, NOW)));

        assertThatThrownBy(() -> ownership.ownerForModels(conversationId, user))
                .isInstanceOf(RunWorkerUnavailableException.class);
        verify(registry).lockCurrentIncarnation(owner);
    }

    @Test
    void staleDrainingHeartbeatAndLocalShutdownStillRejectTurns() {
        when(registry.findByWorkerId(WORKER_ID)).thenReturn(Optional.of(entry(owner, State.DRAINING, NOW.minusSeconds(3600))));

        assertThatThrownBy(() -> ownership.requireLocal(conversationId, user, assistantOwner(owner), context))
                .isInstanceOf(RunWorkerUnavailableException.class);

        when(worker.acceptsWork()).thenReturn(false);
        when(registry.findByWorkerId(WORKER_ID)).thenReturn(Optional.of(entry(owner, State.DRAINING, NOW)));

        assertThatThrownBy(() -> ownership.requireLocal(conversationId, user, assistantOwner(owner), context))
                .isInstanceOf(RunWorkerUnavailableException.class);
    }

    private Entry entry(Identity identity, State state, Instant heartbeat) {
        var registration = new Registration(identity, URI.create("http://worker-0:8080"), "/workspace", "default", 1);
        return new Entry(registration, state, heartbeat, 1, false, null);
    }

    private static OwnerIdentity assistantOwner(Identity identity) {
        return new OwnerIdentity(identity.workerId(), identity.incarnationId());
    }
}
