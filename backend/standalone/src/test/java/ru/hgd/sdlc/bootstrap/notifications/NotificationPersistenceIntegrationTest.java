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
import ru.hgd.sdlc.application.webhook.port.in.NotificationDispatch;
import ru.hgd.sdlc.application.webhook.port.in.WebhookUseCase;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@AutoConfigureMockMvc
@Import(RuntimeIntegrationTestConfig.class)
class NotificationPersistenceIntegrationTest extends RuntimeIntegrationTestBase {
    @Autowired NotificationDispatch notifications;
    @Autowired WebhookUseCase webhooks;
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
            webhooks.createOutbound(project.getId(), "run-started", "Run started",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/hooks", "POST", "RUN_STARTED", null, null);
            var tx = new TransactionTemplate(transactions);
            tx.executeWithoutResult(status -> {
                notifications.dispatch(runId, WebhookEvent.RUN_STARTED);
                assertThat(pending(runId)).isEqualTo(1);
                assertThat(requests).isEmpty();
                status.setRollbackOnly();
            });
            assertThat(pending(runId)).isZero();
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
        } finally {
            server.stop(0);
        }
    }

    private int pending(UUID runId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM notification_deliveries WHERE run_id=?", Integer.class, runId);
    }
}
