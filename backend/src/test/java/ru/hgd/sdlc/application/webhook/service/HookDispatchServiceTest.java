package ru.hgd.sdlc.application.webhook.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class HookDispatchServiceTest {
    private final HookManagementService settings = mock(HookManagementService.class);
    private final WebhookRepository hooks = mock(WebhookRepository.class);
    private final ExecutionRunRepository runs = mock(ExecutionRunRepository.class);
    private final ProjectRepository projects = mock(ProjectRepository.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<OutboundHookRecordEntity> records = new ArrayList<>();
    private HttpServer server;
    private HookDispatchService service;

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        service = new HookDispatchService(settings, hooks, runs, projects, mapper);
        when(settings.isOutboundEnabled()).thenReturn(true);
        when(hooks.saveOutboundHookRecord(any())).thenAnswer(invocation -> {
            OutboundHookRecordEntity record = invocation.getArgument(0);
            records.add(record);
            return record;
        });
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void waitingHookConsumerCanDecideGateBeforeAcknowledging() {
        var workflowLock = new ru.hgd.sdlc.application.execution.support.RunWorkflowLockService();
        RunEntity run = run();
        run.setStatus(RunStatus.WAITING_GATE);
        var hook = hook(WebhookEvent.GATE_WAITING);
        hook.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/gate-action");
        when(hooks.findAllOutboundHooks()).thenReturn(List.of(hook));
        server.createContext("/gate-action", exchange -> {
            // Models the synchronous approve/rework call made by a webhook consumer.
            workflowLock.withLock(run.getId(), () -> {
                try {
                    exchange.sendResponseHeaders(204, -1);
                } catch (java.io.IOException ignored) {
                    // The caller may have timed out while waiting for the workflow lock.
                } finally {
                    exchange.close();
                }
            });
        });
        var dispatcher = new AfterCommitHookDispatcher(service, workflowLock);

        // HumanTakeoverService retains this lock during the afterCommit callback.
        workflowLock.withLock(run.getId(), () -> dispatcher.dispatch(run.getId(), WebhookEvent.GATE_WAITING));

        assertThat(records.getFirst().getHttpStatus()).isEqualTo(204);
    }

    @ParameterizedTest
    @EnumSource(WebhookEvent.class)
    void sendsAllMatchingHooksForRunsFromDifferentProjects(WebhookEvent event) throws Exception {
        OutboundHookEntity first = hook(event);
        OutboundHookEntity second = hook(event);
        WebhookEvent otherEvent = event == WebhookEvent.RUN_STARTED
                ? WebhookEvent.RUN_COMPLETED : WebhookEvent.RUN_STARTED;
        when(hooks.findAllOutboundHooks()).thenReturn(List.of(first, second, hook(otherEvent)));
        RunEntity firstRun = run();
        RunEntity secondRun = run();

        service.dispatch(firstRun.getId(), event);
        service.dispatch(secondRun.getId(), event);

        assertThat(requests).hasSize(4);
        assertThat(mapper.readTree(requests.get(0)).path("runId").asText()).isEqualTo(firstRun.getId().toString());
        assertThat(mapper.readTree(requests.get(2)).path("runId").asText()).isEqualTo(secondRun.getId().toString());
        assertThat(records).extracting(OutboundHookRecordEntity::getHookId)
                .containsExactly(first.getId(), second.getId(), first.getId(), second.getId());
        assertThat(records).allSatisfy(record -> {
            assertThat(record.getEvent()).isEqualTo(event);
            assertThat(record.getHttpStatus()).isEqualTo(204);
        });
    }

    @Test
    void picksUpCatalogChangesForAnExistingRun() {
        RunEntity run = run();
        when(hooks.findAllOutboundHooks()).thenReturn(List.of());
        service.dispatch(run.getId(), WebhookEvent.RUN_STARTED);
        OutboundHookEntity added = hook(WebhookEvent.RUN_COMPLETED);
        when(hooks.findAllOutboundHooks()).thenReturn(List.of(added));

        service.dispatch(run.getId(), WebhookEvent.RUN_COMPLETED);

        assertThat(requests).hasSize(1);
        assertThat(records).extracting(OutboundHookRecordEntity::getHookId).containsExactly(added.getId());
    }

    @Test
    void globalSwitchDisablesDelivery() {
        RunEntity run = run();
        when(hooks.findAllOutboundHooks()).thenReturn(List.of(hook(WebhookEvent.RUN_COMPLETED)));
        when(settings.isOutboundEnabled()).thenReturn(false);

        service.dispatch(run.getId(), WebhookEvent.RUN_COMPLETED);

        assertThat(requests).isEmpty();
        assertThat(records).isEmpty();
    }

    private RunEntity run() {
        RunEntity run = RunEntity.builder().id(UUID.randomUUID()).projectId(UUID.randomUUID())
                .status(RunStatus.COMPLETED).build();
        when(runs.findById(run.getId())).thenReturn(Optional.of(run));
        return run;
    }

    private OutboundHookEntity hook(WebhookEvent event) {
        return OutboundHookEntity.builder().id(UUID.randomUUID()).event(event).method("POST")
                .url("http://127.0.0.1:" + server.getAddress().getPort() + "/hook").build();
    }
}
