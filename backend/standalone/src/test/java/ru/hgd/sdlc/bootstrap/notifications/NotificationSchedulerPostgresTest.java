package ru.hgd.sdlc.bootstrap.notifications;

import org.springframework.context.annotation.Import;
import ru.hgd.sdlc.bootstrap.TestSchedulerJobSelectionConfiguration;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.webhook.port.in.WebhookUseCase;
import ru.hgd.sdlc.application.webhook.service.HookDispatchService;
import ru.hgd.sdlc.bootstrap.ApiApplication;
import ru.hgd.sdlc.domain.webhook.WebhookEvent;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.testing.postgres.TestPostgres;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@Import(TestSchedulerJobSelectionConfiguration.class)
@SpringBootTest(classes = ApiApplication.class, properties = {
        "hgsdlc.application.role=api", "hgsdlc.scheduler.enabled=true",
        "test.scheduler.jobs=notification-delivery", "hgsdlc.scheduler.polling-interval=100ms",
        "hgsdlc.notifications.delivery-interval=200ms"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
@DirtiesContext
@Testcontainers(disabledWithoutDocker = true)
class NotificationSchedulerPostgresTest extends RuntimeIntegrationTestBase {
    @Container static final PostgreSQLContainer<?> POSTGRES = TestPostgres.migratedDatabase();

    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @Autowired HookDispatchService notifications;
    @Autowired WebhookUseCase webhooks;

    @Test
    void controlPlaneRecoversCommittedWorkWithoutImmediateDispatchAndRetriesSameDeliveryId() throws Exception {
        var project = createProject("file:///notification-fixture");
        UUID run = UUID.randomUUID();
        String worker = "notification-test-worker";
        jdbcTemplate.update("""
                INSERT INTO run_workers(worker_id,incarnation_id,endpoint_uri,state,last_heartbeat_at,capacity,
                    workspace_root,execution_profile_key) VALUES (?,?,'http://127.0.0.1:1','UNREACHABLE',CURRENT_TIMESTAMP,0,'/tmp/test','test')
                """, worker, UUID.randomUUID());
        jdbcTemplate.update("""
                INSERT INTO runs(id,worker_id,project_id,target_branch,flow_canonical_name,flow_snapshot_json,
                    status,current_node_id,feature_request,created_by,created_at,work_branch,gate_mode,launch_source,publish_status)
                VALUES (?,?,?,'main','fixture@1','{}','COMPLETED','done','fixture','test',?,'work','REQUIRE_ALL_GATES',
                    'RUN_CONSOLE','PENDING')
                """, run, worker, project.getId(), OffsetDateTime.now());
        var responseStatus = new AtomicInteger(503);
        var keys = new CopyOnWriteArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/notification", exchange -> {
            keys.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            exchange.getRequestBody().readAllBytes();
            exchange.sendResponseHeaders(responseStatus.get(), -1);
            exchange.close();
        });
        server.start();
        try {
            webhooks.updateSettings(project.getId(), true);
            webhooks.createOutbound(project.getId(), "run-completed", "Run complete",
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/notification", "POST", "RUN_COMPLETED", null, null);
            // Simulate process loss after enqueue commit and before the immediate wake.
            UUID id = notifications.enqueue(run, WebhookEvent.RUN_COMPLETED).getFirst();
            dueNow(id);
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                assertThat(keys).containsExactly(id.toString());
                // The claim increments attempt_count before sending HTTP. Wait for the retry outcome
                // to commit so that it cannot overwrite our next due time or race a response change.
                assertThat(jdbcTemplate.queryForMap("""
                        SELECT attempt_count, lease_token IS NULL AND lease_until IS NULL AS released,
                            next_attempt_at > clock_timestamp() AS deferred
                        FROM notification_deliveries WHERE id=?
                        """, id)).containsEntry("attempt_count", 1).containsEntry("released", true)
                        .containsEntry("deferred", true);
                assertThat(webhooks.listRecords(run)).isEmpty();
            });
            responseStatus.set(204);
            dueNow(id);
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                assertThat(webhooks.listRecords(run)).hasSize(1);
                assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM notification_deliveries WHERE id=?", Integer.class, id))
                        .isZero();
            });
            assertThat(keys).containsExactly(id.toString(), id.toString());
            assertThat(webhooks.listRecords(run).getFirst().httpStatus()).isEqualTo(204);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT count(*) FROM scheduler_job_executions WHERE job_name='notification-delivery' AND state='SUCCEEDED'
                    """, Integer.class)).isPositive();
        } finally {
            server.stop(0);
        }
    }

    private void dueNow(UUID id) {
        assertThat(jdbcTemplate.update("""
                UPDATE notification_deliveries SET next_attempt_at=clock_timestamp() - interval '1 second' WHERE id=?
                """, id)).isEqualTo(1);
    }
}
