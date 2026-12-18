package ru.hgd.sdlc.application.webhook.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.persistence.webhook.NotificationOutbox;
import ru.hgd.sdlc.application.webhook.port.out.NotificationContext;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import javax.sql.DataSource;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

abstract class NotificationDeliveryContracts {
    private final NotificationContext context = mock(NotificationContext.class);
    private final WebhookRepository hooks = mock(WebhookRepository.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicInteger responseStatus = new AtomicInteger(204);
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> keys = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private HookDispatchService service;
    private AfterCommitHookDispatcher dispatcher;
    private JdbcTemplate jdbc;
    private DataSourceTransactionManager transactions;
    private NotificationOutbox outbox;

    abstract DataSource database();

    @BeforeEach
    void prepare() throws Exception {
        DataSource ds = database();
        jdbc = new JdbcTemplate(ds);
        jdbc.execute("DROP TABLE IF EXISTS notification_deliveries");
        jdbc.execute("DROP TABLE IF EXISTS outbound_hook_record");
        jdbc.execute("DROP TABLE IF EXISTS outbound_hook");
        jdbc.execute("DROP TABLE IF EXISTS runs");
        jdbc.execute("CREATE TABLE runs(id UUID PRIMARY KEY)");
        jdbc.execute("CREATE TABLE outbound_hook(id UUID PRIMARY KEY)");
        jdbc.execute("CREATE TABLE outbound_hook_record(id UUID PRIMARY KEY, hook_id UUID, event VARCHAR(64), http_status INTEGER, error TEXT)");
        new ResourceDatabasePopulator(new ClassPathResource("db/changelog/154-notification-deliveries.sql")).execute(ds);
        transactions = new DataSourceTransactionManager(ds);
        when(hooks.saveOutboundHookRecord(any())).thenAnswer(call -> {
            OutboundHookRecordEntity record = call.getArgument(0);
            jdbc.update("INSERT INTO outbound_hook_record(id,hook_id,event,http_status,error) VALUES(?,?,?,?,?)",
                    record.getId(), record.getHookId(), record.getEvent().name(), record.getHttpStatus(), record.getError());
            return record;
        });
        doAnswer(call -> { call.<Runnable>getArgument(0).run(); return null; }).when(context).afterWorkflowUnlock(any());
        outbox = new NotificationOutbox(jdbc, hooks, transactions);
        service = new HookDispatchService(hooks, context, outbox, mapper, transactions);
        dispatcher = new AfterCommitHookDispatcher(service, context);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            keys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            exchange.sendResponseHeaders(responseStatus.get(), -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach void close() {
        server.stop(0);
    }

    @ParameterizedTest @EnumSource(WebhookEvent.class)
    void onlyMatchingProjectHooksReceiveEachEvent(WebhookEvent event) throws Exception {
        var first = run(true);
        var second = run(true);
        var firstHook = hook(first, event);
        var secondHook = hook(second, event);
        dispatcher.dispatch(first.id(), event);
        dispatcher.dispatch(second.id(), event);
        assertThat(requests).hasSize(2);
        assertThat(mapper.readTree(requests.get(0)).path("runId").asText()).isEqualTo(first.id().toString());
        assertThat(mapper.readTree(requests.get(1)).path("runId").asText()).isEqualTo(second.id().toString());
        assertThat(records()).containsExactlyInAnyOrder(firstHook.getId(), secondHook.getId());
        assertThat(jdbc.queryForList("SELECT http_status FROM outbound_hook_record", Integer.class)).containsOnly(204);
        assertThat(jdbc.queryForList("SELECT event FROM outbound_hook_record", String.class)).containsOnly(event.name());
    }

    @Test void catalogChangesForExistingRunAndProjectSwitch() {
        var run = run(false);
        var other = run(true);
        var first = hook(run, WebhookEvent.GATE_WAITING);
        var second = hook(other, WebhookEvent.GATE_WAITING);
        dispatcher.dispatch(run.id(), WebhookEvent.GATE_WAITING);
        assertThat(requests).isEmpty();
        dispatcher.dispatch(other.id(), WebhookEvent.GATE_WAITING);
        assertThat(records()).containsExactly(second.getId());
        when(context.findProject(run.projectId())).thenReturn(Optional.of(new NotificationContext.ProjectSettings(run.projectId(), "Project", true)));
        dispatcher.dispatch(run.id(), WebhookEvent.GATE_WAITING);
        assertThat(records()).containsExactlyInAnyOrder(first.getId(), second.getId());
        when(hooks.findOutboundHooksByProjectIdAndEvent(run.projectId(), WebhookEvent.RUN_COMPLETED)).thenReturn(List.of());
        dispatcher.dispatch(run.id(), WebhookEvent.RUN_COMPLETED);
        var added = hook(run, WebhookEvent.RUN_COMPLETED);
        dispatcher.dispatch(run.id(), WebhookEvent.RUN_COMPLETED);
        assertThat(records()).containsExactlyInAnyOrder(first.getId(), second.getId(), added.getId());
    }

    @Test void businessRollbackDiscardsQueueAndCommitCanRecoverWithoutFastPath() {
        var run = run(true);
        var hook = hook(run, WebhookEvent.RUN_STARTED);
        var tx = new TransactionTemplate(transactions);
        tx.executeWithoutResult(status -> {
            dispatcher.dispatch(run.id(), WebhookEvent.RUN_STARTED);
            assertThat(countPending()).isEqualTo(1);
            assertThat(requests).isEmpty();
            status.setRollbackOnly();
        });
        assertThat(countPending()).isZero();
        doNothing().when(context).afterWorkflowUnlock(any());
        tx.executeWithoutResult(status -> dispatcher.dispatch(run.id(), WebhookEvent.RUN_STARTED));
        assertThat(countPending()).isEqualTo(1);
        assertThat(requests).isEmpty();
        dueNow();
        assertThat(service.deliverDue(10).delivered()).isEqualTo(1);
        assertThat(records()).containsExactly(hook.getId());
        assertThat(countPending()).isZero();
    }

    @Test void transientResultRetriesWithStableIdAndLeaseExcludesConcurrentDispatchers() throws Exception {
        var run = run(true);
        hook(run, WebhookEvent.RUN_FAILED);
        responseStatus.set(503);
        dispatcher.dispatch(run.id(), WebhookEvent.RUN_FAILED);
        assertThat(countPending()).isEqualTo(1);
        assertThat(records()).isEmpty();
        dueNow();
        responseStatus.set(204);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a = pool.submit(() -> service.deliverDue(10));
            var b = pool.submit(() -> service.deliverDue(10));
            assertThat(a.get().delivered() + b.get().delivered()).isEqualTo(1);
        }
        assertThat(keys).hasSize(2);
        assertThat(keys.getFirst()).isEqualTo(keys.getLast());
        assertThat(countPending()).isZero();
        assertThat(records()).hasSize(1);
    }

    @Test void expiredClaimCannotCompleteAfterAnotherReceiverReclaims() {
        var run = run(true);
        hook(run, WebhookEvent.RUN_CANCELLED);
        UUID id = service.enqueue(run.id(), WebhookEvent.RUN_CANCELLED).getFirst();
        var first = outbox.claim(id, true).orElseThrow();
        jdbc.update("UPDATE notification_deliveries SET lease_until=?,next_attempt_at=? WHERE id=?",
                java.time.OffsetDateTime.now().minusSeconds(10), java.time.OffsetDateTime.now().minusSeconds(10), id);
        var second = outbox.claim(id, false).orElseThrow();
        assertThat(outbox.complete(first, 200, null)).isFalse();
        assertThat(outbox.complete(second, 204, null)).isTrue();
        assertThat(countPending()).isZero();
        assertThat(jdbc.queryForList("SELECT id FROM outbound_hook_record", UUID.class)).containsExactly(id);
    }

    private NotificationContext.RunSnapshot run(boolean enabled) {
        UUID id = UUID.randomUUID();
        UUID project = UUID.randomUUID();
        var run = new NotificationContext.RunSnapshot(id, project, "WAITING_GATE", "flow@1", "LOCAL",
                "main", "work", null, null, "admin");
        jdbc.update("INSERT INTO runs(id) VALUES (?)", id);
        when(context.findRun(id)).thenReturn(Optional.of(run));
        when(context.findProject(project)).thenReturn(Optional.of(new NotificationContext.ProjectSettings(project, "Project", enabled)));
        return run;
    }

    private OutboundHookEntity hook(NotificationContext.RunSnapshot run, WebhookEvent event) {
        var hook = OutboundHookEntity.builder().id(UUID.randomUUID()).projectId(run.projectId()).event(event)
                .method("POST").url("http://127.0.0.1:" + server.getAddress().getPort() + "/hook").build();
        jdbc.update("INSERT INTO outbound_hook(id) VALUES (?)", hook.getId());
        when(hooks.findOutboundHooksByProjectIdAndEvent(run.projectId(), event)).thenReturn(List.of(hook));
        when(hooks.findOutboundHookById(hook.getId())).thenReturn(Optional.of(hook));
        return hook;
    }

    private int countPending() {
        return jdbc.queryForObject("SELECT count(*) FROM notification_deliveries", Integer.class);
    }

    private List<UUID> records() {
        return jdbc.queryForList("SELECT hook_id FROM outbound_hook_record", UUID.class);
    }

    private void dueNow() {
        jdbc.update("UPDATE notification_deliveries SET next_attempt_at=?", java.time.OffsetDateTime.now().minusSeconds(10));
    }
}
