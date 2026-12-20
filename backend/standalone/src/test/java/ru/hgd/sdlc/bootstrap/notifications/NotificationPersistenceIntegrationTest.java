package ru.hgd.sdlc.bootstrap.notifications;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.shared.secret.SecretStorePort;
import ru.hgd.sdlc.application.shared.secret.SecretNotFoundException;
import ru.hgd.sdlc.application.webhook.port.in.NotificationDispatch;
import ru.hgd.sdlc.application.webhook.port.in.NotificationDeliveryUseCase;
import ru.hgd.sdlc.application.webhook.port.in.WebhookUseCase;
import ru.hgd.sdlc.application.webhook.port.out.WebhookRepository;
import ru.hgd.sdlc.adapters.persistence.execution.events.RunReadState;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import ru.hgd.sdlc.domain.webhook.OutboundHookRecordEntity;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@AutoConfigureMockMvc
@Import(RuntimeIntegrationTestConfig.class)
class NotificationPersistenceIntegrationTest extends RuntimeIntegrationTestBase {
    @Autowired NotificationDispatch notifications;
    @Autowired NotificationDeliveryUseCase deliveries;
    @Autowired SecretStorePort secrets;
    @Autowired WebhookUseCase webhooks;
    @Autowired WebhookRepository hookRepository;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void persistsTheDeliveryWithBusinessCommitAndRecordsItsResultExactlyOnce() throws Exception {
        resetRuntimeData();
        var project = createProject("file:///notification-fixture");
        UUID runId = UUID.randomUUID();
        persistOwnedRunFixture(RunEntity.builder().id(runId).projectId(project.getId()).targetBranch("main")
                .flowCanonicalName("test@1").flowSnapshotJson("{}").checkpointMode("PER_ATTEMPT").status(RunStatus.QUEUED).currentNodeId("start")
                .featureRequest("Notification fixture").createdBy("test").createdAt(Instant.now()).build());
        var requests = new CopyOnWriteArrayList<String>();
        var keys = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hooks", exchange -> {
            requests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            keys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        try {
            webhooks.updateSettings(project.getId(), true);
            var hook = webhooks.createOutbound(project.getId(), "run-started", "Run started",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/hooks", "POST", "RUN_STARTED", null, null);
            var tx = new TransactionTemplate(transactions);
            long initial = hookRevision(runId);
            tx.executeWithoutResult(status -> {
                notifications.dispatch(runId, WebhookEvent.RUN_STARTED);
                assertThat(pending(runId)).isEqualTo(1);
                assertThat(requests).isEmpty();
                status.setRollbackOnly();
            });
            assertThat(pending(runId)).isZero();
            assertThat(hookRevision(runId)).isEqualTo(initial);
            assertThat(requests).isEmpty();

            tx.executeWithoutResult(status -> {
                var run = runRepository.findById(runId).orElseThrow();
                run.setStatus(RunStatus.RUNNING);
                runRepository.save(run);
                notifications.dispatch(runId, WebhookEvent.RUN_STARTED);
                assertThat(pending(runId)).isEqualTo(1);
                assertThat(requests).isEmpty();
            });
            assertThat(requests).hasSize(1);
            assertThat(objectMapper.readTree(requests.getFirst()).path("runStatus").asText()).isEqualTo("RUNNING");
            assertThat(pending(runId)).isZero();
            var records = webhooks.listRecords(runId);
            assertThat(records).hasSize(1);
            assertThat(records.getFirst().id().toString()).isEqualTo(keys.getFirst());
            assertThat(records.getFirst().httpStatus()).isEqualTo(204);
            assertThat(records.getFirst().error()).isNull();
            long delivered = hookRevision(runId);
            assertThat(delivered).isGreaterThan(initial);

            tx.executeWithoutResult(status -> {
                var run = runRepository.findById(runId).orElseThrow();
                run.setStatus(RunStatus.COMPLETED);
                runRepository.save(run);
            });
            var late = OutboundHookRecordEntity.builder().id(UUID.randomUUID()).runId(runId).hookId(hook.id())
                    .event(WebhookEvent.RUN_STARTED).payloadJson("{}").httpStatus(204).firedAt(Instant.now()).build();
            tx.executeWithoutResult(status -> {
                hookRepository.saveOutboundHookRecord(late);
                status.setRollbackOnly();
            });
            assertThat(hookRevision(runId)).isEqualTo(delivered);
            hookRepository.saveOutboundHookRecord(late);
            long lateRevision = hookRevision(runId);
            assertThat(lateRevision).isGreaterThan(delivered);
            webhooks.updateOutbound(project.getId(), hook.id(), "renamed-hook", hook.displayName(), hook.url(),
                    hook.method(), hook.event(), hook.headerName(), null);
            assertThat(webhooks.listRecords(runId)).hasSize(2).allMatch(record -> record.hookName().equals("renamed-hook"));
            long renamed = hookRevision(runId);
            assertThat(renamed).isGreaterThan(lateRevision);
            webhooks.deleteOutbound(project.getId(), hook.id());
            assertThat(webhooks.listRecords(runId)).isEmpty();
            assertThat(hookRevision(runId)).isGreaterThan(renamed);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void secretLifecycleRollsBackAtomicallyAndResumeUsesCurrentSecret() throws Exception {
        resetRuntimeData();
        var project = createProject("file:///notification-secret-fixture");
        UUID projectId = project.getId();
        UUID runId = UUID.randomUUID();
        persistOwnedRunFixture(RunEntity.builder().id(runId).projectId(projectId).targetBranch("main")
                .flowCanonicalName("test@1").flowSnapshotJson("{}").checkpointMode("PER_ATTEMPT").status(RunStatus.QUEUED)
                .currentNodeId("start").featureRequest("Notification fixture").createdBy("test").createdAt(Instant.now()).build());
        var credentials = new CopyOnWriteArrayList<String>();
        var keys = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hooks", exchange -> {
            credentials.add(String.valueOf(exchange.getRequestHeaders().getFirst("X-Test-Token")));
            keys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/hooks";
            webhooks.updateSettings(projectId, true);
            var tx = new TransactionTemplate(transactions);
            long initial = secretCount();
            tx.executeWithoutResult(status -> {
                webhooks.createOutbound(projectId, "rolled-back", "Rolled back", url, "POST", "RUN_STARTED", "X-Test-Token", "discarded");
                status.setRollbackOnly();
            });
            assertThat(secretCount()).isEqualTo(initial);
            assertThat(webhooks.listOutbound(projectId)).isEmpty();
            var hook = webhooks.createOutbound(projectId, "run-started", "Run started", url, "POST", "RUN_STARTED", "X-Test-Token", "first-token");
            String original = secretRef(hook.id());
            assertThat(new String(secrets.resolve(original), StandardCharsets.UTF_8)).isEqualTo("first-token");
            assertThat(secretCount()).isEqualTo(initial + 1);
            tx.executeWithoutResult(status -> {
                webhooks.updateOutbound(projectId, hook.id(), hook.name(), hook.displayName(), url, "POST", "RUN_STARTED", "X-Test-Token", "discarded");
                status.setRollbackOnly();
            });
            assertThat(secretRef(hook.id())).isEqualTo(original);
            assertThat(new String(secrets.resolve(original), StandardCharsets.UTF_8)).isEqualTo("first-token");
            tx.executeWithoutResult(status -> {
                webhooks.deleteOutbound(projectId, hook.id());
                status.setRollbackOnly();
            });
            assertThat(secretRef(hook.id())).isEqualTo(original);
            assertThat(new String(secrets.resolve(original), StandardCharsets.UTF_8)).isEqualTo("first-token");

            secrets.delete(original);
            notifications.dispatch(runId, WebhookEvent.RUN_STARTED);
            UUID delivery = jdbcTemplate.queryForObject("SELECT id FROM notification_deliveries WHERE hook_id=?", UUID.class, hook.id());
            assertThat(credentials).isEmpty();
            assertThat(webhooks.getOutbound(projectId, hook.id()).pausedDeliveriesCount()).isOne();
            assertThat(webhooks.listOutbound(projectId).getFirst().pausedDeliveriesCount()).isOne();
            var updated = webhooks.updateOutbound(projectId, hook.id(), hook.name(), hook.displayName(), url,
                    "POST", "RUN_STARTED", "X-Test-Token", "second-token");
            assertThat(updated.pausedDeliveriesCount()).isOne();
            assertThat(updated.tokenMasked()).isTrue();
            assertThat(webhooks.resumeOutbound(projectId, hook.id())).isOne();
            assertThat(webhooks.resumeOutbound(projectId, hook.id())).isZero();
            assertThat(deliveries.deliverDue(10).delivered()).isOne();
            assertThat(credentials).containsExactly("second-token");
            assertThat(keys).containsExactly(delivery.toString());
            assertThat(webhooks.listRecords(runId)).hasSize(1);
            assertThat(webhooks.listRecords(runId).getFirst().id()).isEqualTo(delivery);
            String second = secretRef(hook.id());
            jdbcTemplate.update("UPDATE secret_store_entries SET ciphertext='v1:invalid' WHERE id=?",
                    UUID.fromString(second.substring("encdb://".length())));
            notifications.dispatch(runId, WebhookEvent.RUN_STARTED);
            assertThat(webhooks.getOutbound(projectId, hook.id()).pausedDeliveriesCount()).isOne();
            assertThat(credentials).containsExactly("second-token");
            assertThat(webhooks.updateOutbound(projectId, hook.id(), hook.name(), hook.displayName(), url,
                    "POST", "RUN_STARTED", "X-Test-Token", null).tokenMasked()).isFalse();
            assertThat(secretRef(hook.id())).isNull();
            assertThatThrownBy(() -> secrets.resolve(second)).isInstanceOf(SecretNotFoundException.class);
            assertThat(webhooks.resumeOutbound(projectId, hook.id())).isOne();
            assertThat(deliveries.deliverDue(10).delivered()).isOne();
            assertThat(credentials).containsExactly("second-token", "null");
            webhooks.updateOutbound(projectId, hook.id(), hook.name(), hook.displayName(), url,
                    "POST", "RUN_STARTED", "X-Test-Token", "third-token");
            String third = secretRef(hook.id());
            webhooks.deleteOutbound(projectId, hook.id());
            assertThatThrownBy(() -> secrets.resolve(third)).isInstanceOf(SecretNotFoundException.class);
            assertThat(secretCount()).isEqualTo(initial);
        } finally {
            server.stop(0);
        }
    }

    private long secretCount() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM secret_store_entries", Long.class);
    }

    private String secretRef(UUID hookId) {
        return jdbcTemplate.queryForObject("SELECT secret_ref FROM outbound_hook WHERE id=?", String.class, hookId);
    }

    private long hookRevision(UUID runId) {
        return jdbcTemplate.queryForObject("""
                SELECT revision, read_state_json FROM run_read_revisions WHERE run_id=?
                """, (rs, row) -> RunReadState.read(runId, rs.getLong(1), rs.getString(2)).orElseThrow()
                .sectionRevisions().get("outboundHooks"), runId);
    }

    private int pending(UUID runId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM notification_deliveries WHERE run_id=?", Integer.class, runId);
    }
}
