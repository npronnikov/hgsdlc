package ru.hgd.sdlc.application.webhook.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder;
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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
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
        when(settings.isOutboundEnabled(any(UUID.class))).thenReturn(true);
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
        when(hooks.findOutboundHooksByProjectIdAndEvent(run.getProjectId(), WebhookEvent.GATE_WAITING))
                .thenReturn(List.of(hook));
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
    void sendsOnlyMatchingHooksForEachProject(WebhookEvent event) throws Exception {
        RunEntity firstRun = run();
        RunEntity secondRun = run();
        OutboundHookEntity first = hook(event);
        first.setProjectId(firstRun.getProjectId());
        OutboundHookEntity second = hook(event);
        second.setProjectId(secondRun.getProjectId());
        when(hooks.findOutboundHooksByProjectIdAndEvent(firstRun.getProjectId(), event))
                .thenReturn(List.of(first));
        when(hooks.findOutboundHooksByProjectIdAndEvent(secondRun.getProjectId(), event))
                .thenReturn(List.of(second));

        service.dispatch(firstRun.getId(), event);
        service.dispatch(secondRun.getId(), event);

        assertThat(requests).hasSize(2);
        assertThat(mapper.readTree(requests.get(0)).path("runId").asText()).isEqualTo(firstRun.getId().toString());
        assertThat(mapper.readTree(requests.get(1)).path("runId").asText()).isEqualTo(secondRun.getId().toString());
        assertThat(records).extracting(OutboundHookRecordEntity::getHookId)
                .containsExactly(first.getId(), second.getId());
        assertThat(records).allSatisfy(record -> {
            assertThat(record.getEvent()).isEqualTo(event);
            assertThat(record.getHttpStatus()).isEqualTo(204);
        });
    }

    @Test
    void picksUpCatalogChangesForAnExistingRun() {
        RunEntity run = run();
        when(hooks.findOutboundHooksByProjectIdAndEvent(run.getProjectId(), WebhookEvent.RUN_STARTED))
                .thenReturn(List.of());
        service.dispatch(run.getId(), WebhookEvent.RUN_STARTED);
        OutboundHookEntity added = hook(WebhookEvent.RUN_COMPLETED);
        when(hooks.findOutboundHooksByProjectIdAndEvent(run.getProjectId(), WebhookEvent.RUN_COMPLETED))
                .thenReturn(List.of(added));

        service.dispatch(run.getId(), WebhookEvent.RUN_COMPLETED);

        assertThat(requests).hasSize(1);
        assertThat(records).extracting(OutboundHookRecordEntity::getHookId).containsExactly(added.getId());
    }

    @Test
    void projectSwitchDisablesDeliveryWithoutChangingGateState() {
        RunEntity run = run();
        run.setStatus(RunStatus.WAITING_GATE);
        RunEntity otherRun = run();
        otherRun.setStatus(RunStatus.WAITING_GATE);
        OutboundHookEntity hook = hook(WebhookEvent.GATE_WAITING);
        hook.setProjectId(run.getProjectId());
        OutboundHookEntity otherHook = hook(WebhookEvent.GATE_WAITING);
        otherHook.setProjectId(otherRun.getProjectId());
        when(hooks.findOutboundHooksByProjectIdAndEvent(run.getProjectId(), WebhookEvent.GATE_WAITING))
                .thenReturn(List.of(hook));
        when(hooks.findOutboundHooksByProjectIdAndEvent(otherRun.getProjectId(), WebhookEvent.GATE_WAITING))
                .thenReturn(List.of(otherHook));
        when(settings.isOutboundEnabled(run.getProjectId())).thenReturn(false);

        service.dispatch(run.getId(), WebhookEvent.GATE_WAITING);

        assertThat(requests).isEmpty();
        assertThat(records).isEmpty();
        assertThat(run.getStatus()).isEqualTo(RunStatus.WAITING_GATE);

        service.dispatch(otherRun.getId(), WebhookEvent.GATE_WAITING);
        assertThat(records).extracting(OutboundHookRecordEntity::getHookId)
                .containsExactly(otherHook.getId());

        when(settings.isOutboundEnabled(run.getProjectId())).thenReturn(true);
        service.dispatch(run.getId(), WebhookEvent.GATE_WAITING);
        assertThat(records).extracting(OutboundHookRecordEntity::getHookId)
                .containsExactly(otherHook.getId(), hook.getId());
        assertThat(run.getStatus()).isEqualTo(RunStatus.WAITING_GATE);
    }

    @Test
    void hookWhoseRequestCannotBeBuiltIsJournaledWithoutItsAddress() {
        RunEntity run = run();
        String token = "tok-canary-" + UUID.randomUUID();
        OutboundHookEntity hook = hook(WebhookEvent.RUN_COMPLETED);
        // адрес с пробелом не разбирается, а текст сбоя повторяет адрес — с тем, что лежит в его пути
        hook.setUrl("https://ci.example.com/ok/" + token + " tail");
        when(hooks.findOutboundHooksByProjectIdAndEvent(run.getProjectId(), WebhookEvent.RUN_COMPLETED))
                .thenReturn(List.of(hook));
        IntegrationCallRecorder integrationCalls = mock(IntegrationCallRecorder.class);
        ReflectionTestUtils.setField(service, "integrationCalls", integrationCalls);

        service.dispatch(run.getId(), WebhookEvent.RUN_COMPLETED);

        assertThat(requests).isEmpty();
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(integrationCalls).call(eq("webhook"), any(), eq(run.getId()), eq(run.getProjectId()), eq(false),
                eq("transport_error"), message.capture());
        assertThat(message.getValue()).doesNotContain(token).doesNotContain("ci.example.com");
        // запись о доставке — данные продукта, она сохраняется как прежде
        assertThat(records).hasSize(1);
        assertThat(records.getFirst().getHttpStatus()).isNull();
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
