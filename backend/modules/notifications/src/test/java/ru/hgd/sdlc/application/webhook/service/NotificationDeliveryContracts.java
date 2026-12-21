package ru.hgd.sdlc.application.webhook.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.adapters.persistence.webhook.NotificationOutbox;
import ru.hgd.sdlc.application.shared.secret.SecretNotFoundException;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.application.shared.secret.SecretUnavailableException;
import ru.hgd.sdlc.application.useractivity.service.IntegrationCallRecorder;
import ru.hgd.sdlc.application.webhook.port.out.NotificationContext;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.domain.webhook.OutboundHookEntity;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;

import static org.assertj.core.api.Assertions.assertThat;
import static ru.hgd.sdlc.application.webhook.port.out.NotificationOutboxPort.PauseReason.SECRET_UNAVAILABLE;
import static org.mockito.Mockito.*;

abstract class NotificationDeliveryContracts {
    private final NotificationContext context = mock(NotificationContext.class);
    private final WebhookRepository hooks = mock(WebhookRepository.class);
    private final SecretStorePort secrets = mock(SecretStorePort.class);
    private final ConcurrentHashMap<String, byte[]> secretValues = new ConcurrentHashMap<>();
    private final ObjectMapper mapper = new ObjectMapper();
    private final AtomicInteger responseStatus = new AtomicInteger(204);
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> credentials = new CopyOnWriteArrayList<>();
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
        jdbc.execute("CREATE TABLE outbound_hook(id UUID PRIMARY KEY, project_id UUID, url VARCHAR(2048), method VARCHAR(16), header_name VARCHAR(128), token VARCHAR(2048))");
        jdbc.execute("CREATE TABLE outbound_hook_record(id UUID PRIMARY KEY, hook_id UUID, event VARCHAR(64), http_status INTEGER, error TEXT)");
        new ResourceDatabasePopulator(new ClassPathResource("db/changelog/154-notification-deliveries.sql")).execute(ds);
        new ResourceDatabasePopulator(new ClassPathResource("db/changelog/164-webhook-secret-store.sql")).execute(ds);
        transactions = new DataSourceTransactionManager(ds);
        when(secrets.store(any())).thenAnswer(call -> {
            String ref = "test://" + UUID.randomUUID();
            secretValues.put(ref, call.getArgument(0));
            return ref;
        });
        when(secrets.resolve(anyString())).thenAnswer(call -> {
            var value = secretValues.get(call.getArgument(0, String.class));
            if (value == null) throw new SecretNotFoundException("Secret missing");
            return value;
        });
        doAnswer(call -> { secretValues.remove(call.getArgument(0, String.class)); return null; })
                .when(secrets).delete(anyString());
        when(hooks.saveOutboundHookRecord(any())).thenAnswer(call -> {
            OutboundHookRecordEntity record = call.getArgument(0);
            jdbc.update("INSERT INTO outbound_hook_record(id,hook_id,event,http_status,error) VALUES(?,?,?,?,?)",
                    record.getId(), record.getHookId(), record.getEvent().name(), record.getHttpStatus(), record.getError());
            return record;
        });
        doAnswer(call -> { call.<Runnable>getArgument(0).run(); return null; }).when(context).afterWorkflowUnlock(any());
        outbox = new NotificationOutbox(jdbc, hooks, transactions);
        service = new HookDispatchService(hooks, context, outbox, mapper, transactions, secrets);
        dispatcher = new AfterCommitHookDispatcher(service, context);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            keys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            credentials.add(String.valueOf(exchange.getRequestHeaders().getFirst("X-Test-Token")));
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
        assertThat(outbox.pause(first, SECRET_UNAVAILABLE)).isFalse();
        var second = outbox.claim(id, false).orElseThrow();
        assertThat(outbox.complete(first, 200, null)).isFalse();
        assertThat(outbox.pause(first, SECRET_UNAVAILABLE)).isFalse();
        assertThat(outbox.complete(second, 204, null)).isTrue();
        assertThat(outbox.pause(second, SECRET_UNAVAILABLE)).isFalse();
        assertThat(countPending()).isZero();
        assertThat(jdbc.queryForList("SELECT id FROM outbound_hook_record", UUID.class)).containsExactly(id);
    }

    @Test void pausesMissingSecretAndResumesWithoutChangingDeliveryIdentity() {
        var run = run(true);
        var hook = hook(run, WebhookEvent.RUN_STARTED);
        var other = run(true);
        hook(other, WebhookEvent.RUN_STARTED);
        String missing = secrets.store("old-token".getBytes(StandardCharsets.UTF_8));
        jdbc.update("UPDATE outbound_hook SET secret_ref=? WHERE id=?", missing, hook.getId());
        secrets.delete(missing);
        UUID first = service.enqueue(run.id(), WebhookEvent.RUN_STARTED).getFirst();
        UUID second = service.enqueue(run.id(), WebhookEvent.RUN_STARTED).getFirst();
        service.enqueue(other.id(), WebhookEvent.RUN_STARTED);
        dueNow();
        var summary = service.deliverDue(10);
        assertThat(summary.failed()).isEqualTo(2);
        assertThat(summary.delivered()).isEqualTo(1);
        assertThat(requests).hasSize(1);
        assertThat(outbox.pausedCounts(run.projectId())).containsEntry(hook.getId(), 2L);
        assertThat(jdbc.queryForList("SELECT attempt_count FROM notification_deliveries", Integer.class)).containsOnly(1);
        assertThat(jdbc.queryForList("SELECT pause_reason FROM notification_deliveries", String.class)).containsOnly("SECRET_UNAVAILABLE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification_deliveries WHERE lease_token IS NULL AND paused_at IS NOT NULL", Integer.class)).isEqualTo(2);
        var restarted = new NotificationOutbox(jdbc, hooks, transactions);
        assertThat(restarted.due(10)).isEmpty();
        assertThat(restarted.claim(first, true)).isEmpty();
        assertThat(restarted.resume(hook.getId())).isEqualTo(2);
        assertThat(restarted.resume(hook.getId())).isZero();
        assertThat(service.deliverDue(10).failed()).isEqualTo(2);
        assertThat(requests).hasSize(1);
        String replacement = secrets.store("new-token".getBytes(StandardCharsets.UTF_8));
        jdbc.update("UPDATE outbound_hook SET secret_ref=? WHERE id=?", replacement, hook.getId());
        assertThat(restarted.resume(hook.getId())).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT attempt_count FROM notification_deliveries", Integer.class)).containsOnly(0);
        assertThat(service.deliverDue(10).delivered()).isEqualTo(2);
        assertThat(keys).contains(first.toString(), second.toString());
        assertThat(credentials).containsExactly("null", "new-token", "new-token");
        assertThat(countPending()).isZero();
        assertThat(jdbc.queryForList("SELECT id FROM outbound_hook_record", UUID.class)).contains(first, second).hasSize(3);
    }

    @Test void rereadsEntireDestinationWhenSecretDisappearsAfterCommittedClaim() {
        var run = run(true);
        var hook = hook(run, WebhookEvent.RUN_STARTED);
        String oldRef = secrets.store("old-token".getBytes(StandardCharsets.UTF_8));
        String newRef = secrets.store("new-token".getBytes(StandardCharsets.UTF_8));
        jdbc.update("UPDATE outbound_hook SET secret_ref=? WHERE id=?", oldRef, hook.getId());
        var writer = new TransactionTemplate(transactions);
        writer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        when(secrets.resolve(oldRef)).thenAnswer(call -> {
            writer.executeWithoutResult(status -> {
                assertThat(jdbc.queryForObject("SELECT attempt_count FROM notification_deliveries", Integer.class)).isEqualTo(1);
                jdbc.update("UPDATE outbound_hook SET secret_ref=?, method='GET' WHERE id=?", newRef, hook.getId());
            });
            throw new SecretNotFoundException("Secret missing");
        });
        dispatcher.dispatch(run.id(), WebhookEvent.RUN_STARTED);
        assertThat(requests).containsExactly("");
        assertThat(credentials).containsExactly("new-token");
        verify(secrets).resolve(newRef);
        assertThat(countPending()).isZero();
    }

    @Test void clearingReferenceDuringRotationPausesUntilExplicitResume() {
        var run = run(true);
        var hook = hook(run, WebhookEvent.RUN_STARTED);
        String oldRef = secrets.store("old-token".getBytes(StandardCharsets.UTF_8));
        jdbc.update("UPDATE outbound_hook SET secret_ref=? WHERE id=?", oldRef, hook.getId());
        var writer = new TransactionTemplate(transactions);
        writer.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        when(secrets.resolve(oldRef)).thenAnswer(call -> {
            writer.executeWithoutResult(status -> jdbc.update("UPDATE outbound_hook SET secret_ref=NULL WHERE id=?", hook.getId()));
            throw new SecretNotFoundException("Secret missing");
        });
        dispatcher.dispatch(run.id(), WebhookEvent.RUN_STARTED);
        assertThat(outbox.pausedCount(hook.getId())).isOne();
        assertThat(requests).isEmpty();
        assertThat(outbox.resume(hook.getId())).isOne();
        assertThat(service.deliverDue(10).delivered()).isOne();
        assertThat(credentials).containsExactly("null");
    }

    @Test void pausedDeliveriesAreResumedOnlyOnceAndCanBeDeletedByHook() throws Exception {
        var run = run(true);
        var hook = hook(run, WebhookEvent.RUN_STARTED);
        var otherHook = hook(run, WebhookEvent.RUN_COMPLETED);
        String missing = secrets.store("missing-token".getBytes(StandardCharsets.UTF_8));
        secrets.delete(missing);
        jdbc.update("UPDATE outbound_hook SET secret_ref=? WHERE project_id=?", missing, run.projectId());
        dispatcher.dispatch(run.id(), WebhookEvent.RUN_STARTED);
        dispatcher.dispatch(run.id(), WebhookEvent.RUN_COMPLETED);
        assertThat(outbox.pausedCounts(run.projectId())).containsEntry(hook.getId(), 1L).containsEntry(otherHook.getId(), 1L);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> outbox.resume(hook.getId()));
            var second = pool.submit(() -> outbox.resume(hook.getId()));
            assertThat(first.get() + second.get()).isEqualTo(1);
        }
        assertThat(outbox.pausedCount(otherHook.getId())).isOne();
        jdbc.update("DELETE FROM outbound_hook WHERE id=?", otherHook.getId());
        assertThat(outbox.pausedCount(otherHook.getId())).isZero();
        assertThat(outbox.resume(otherHook.getId())).isZero();
        assertThat(requests).isEmpty();
    }

    @Test void corruptedSecretPausesWithoutTryingHttpOrRereading() {
        var run = run(true);
        var hook = hook(run, WebhookEvent.RUN_STARTED);
        String ref = secrets.store("old-token".getBytes(StandardCharsets.UTF_8));
        jdbc.update("UPDATE outbound_hook SET secret_ref=? WHERE id=?", ref, hook.getId());
        when(secrets.resolve(ref)).thenThrow(new SecretUnavailableException("Ciphertext invalid"));
        dispatcher.dispatch(run.id(), WebhookEvent.RUN_STARTED);
        assertThat(requests).isEmpty();
        assertThat(outbox.pausedCount(hook.getId())).isEqualTo(1);
        verify(secrets, times(1)).resolve(ref);
    }

    /**
     * Журнал действий: каждая попытка доставки — исходящий вызов в другую систему. В журнале итог попытки и имя
     * вебхука, но не адрес и не то, что лежит в его пути.
     */
    @Test void deliveryAttemptsAreJournaledByOutcomeWithoutTheAddress() {
        var integrationCalls = mock(IntegrationCallRecorder.class);
        ReflectionTestUtils.setField(service, "integrationCalls", integrationCalls);

        // успех: код ответа
        var delivered = run(true);
        var deliveredHook = hook(delivered, WebhookEvent.RUN_COMPLETED);
        deliveredHook.setDisplayName("Deploy done");
        dispatcher.dispatch(delivered.id(), WebhookEvent.RUN_COMPLETED);
        verify(integrationCalls).call("webhook", "Deploy done", delivered.id(), delivered.projectId(), true, "http_204", null);

        // ответ с ошибкой: неудачная попытка, код и текст ответа
        responseStatus.set(500);
        var failed = run(true);
        hook(failed, WebhookEvent.RUN_FAILED).setDisplayName("Deploy failed");
        dispatcher.dispatch(failed.id(), WebhookEvent.RUN_FAILED);
        verify(integrationCalls).call("webhook", "Deploy failed", failed.id(), failed.projectId(), false, "http_500", "HTTP 500");

        // адрес, из которого не строится запрос: сбой записан без адреса и того, что лежит в его пути
        String token = "tok-canary-" + UUID.randomUUID();
        var broken = run(true);
        var unbuildable = hook(broken, WebhookEvent.RUN_STARTED);
        unbuildable.setDisplayName("Deploy broken");
        // адрес доставки берётся из строки вебхука в момент получения задания — меняем его в базе
        String unbuildableUrl = "https://ci.example.com/ok/" + token + " tail";
        unbuildable.setUrl(unbuildableUrl);
        jdbc.update("UPDATE outbound_hook SET url=? WHERE id=?", unbuildableUrl, unbuildable.getId());
        dispatcher.dispatch(broken.id(), WebhookEvent.RUN_STARTED);
        assertThat(requests).hasSize(2);
        var messages = ArgumentCaptor.forClass(String.class);
        verify(integrationCalls).call(eq("webhook"), eq("Deploy broken"), eq(broken.id()), eq(broken.projectId()), eq(false),
                eq("transport_error"), messages.capture());
        assertThat(messages.getValue()).isEqualTo("INVALID_DESTINATION");
        // ни одна попытка не унесла в журнал адрес или токен из пути
        verify(integrationCalls, times(3)).call(any(), any(), any(), any(), anyBoolean(), any(), any());
        var destinations = ArgumentCaptor.forClass(String.class);
        var errors = ArgumentCaptor.forClass(String.class);
        verify(integrationCalls, times(3)).call(any(), destinations.capture(), any(), any(), anyBoolean(), any(), errors.capture());
        assertThat(destinations.getAllValues()).doesNotContain(token).noneMatch(value -> value != null && value.contains("ci.example.com"));
        assertThat(errors.getAllValues()).doesNotContain(token).noneMatch(value -> value != null && value.contains("ci.example.com"));
        // записи о доставке — данные продукта, они сохраняются как прежде: у доставленной и у неразборчивой, не у ждущей повтора
        assertThat(records()).containsExactlyInAnyOrder(deliveredHook.getId(), unbuildable.getId());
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
        jdbc.update("INSERT INTO outbound_hook(id,project_id,url,method,header_name) VALUES (?,?,?,?,?)",
                hook.getId(), hook.getProjectId(), hook.getUrl(), hook.getMethod(), "X-Test-Token");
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
