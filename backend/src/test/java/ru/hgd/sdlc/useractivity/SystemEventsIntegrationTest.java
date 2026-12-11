package ru.hgd.sdlc.useractivity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.context.request.RequestContextHolder;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.useractivity.port.out.UserActivityRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.useractivity.UserActivityEventEntity;
import ru.hgd.sdlc.domain.useractivity.UserActivityType;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Системные события доходят до журнала тем же путём, что и в бою: событие аудита запуска
 * сохраняется через порт хранилища — и его отражение появляется в {@code user_activity_events}.
 */
@SpringBootTest(classes = HgdSdlcApplication.class)
@ActiveProfiles("test")
class SystemEventsIntegrationTest {

    private static final long AWAIT_TIMEOUT_SECONDS = 6;

    @Autowired
    private AuditTxService auditTxService;
    @Autowired
    private UserActivityRepository activityRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    private UUID runId;

    @BeforeEach
    void prepare() {
        jdbcTemplate.update("DELETE FROM user_activity_events");
        runId = UUID.randomUUID();
        // системное событие рождается вне запроса: в нити теста не должно остаться чужого запроса
        RequestContextHolder.resetRequestAttributes();
    }

    @AfterEach
    void removeAuditRow() {
        jdbcTemplate.update("DELETE FROM audit_events WHERE run_id = ?", runId);
    }

    @Test
    void runAuditEventSavedThroughThePortReachesTheActivityJournal() throws Exception {
        auditTxService.appendAudit(runId, null, null, "publish_failed", ActorType.SYSTEM, "runtime",
                Map.of("step", "push", "error_code", "E_PUSH", "error_message", "host unreachable",
                        "stdout", "MUST NOT LEAK"));

        UserActivityEventEntity event = awaitSystemEvent("publication.failed");
        assertThat(event.getEventType()).isEqualTo(UserActivityType.PUBLICATION_EVENT);
        assertThat(event.getUserId()).isEqualTo("system");
        assertThat(event.getOnBehalfOf()).isEqualTo("system");
        assertThat(event.getEntityType()).isEqualTo("run");
        assertThat(event.getEntityId()).isEqualTo(runId.toString());
        assertThat(event.getResult().name()).isEqualTo("FAILURE");
        assertThat(event.getErrorCode()).isEqualTo("E_PUSH");
        assertThat(event.getErrorMessage()).isEqualTo("host unreachable");
        assertThat(event.getSourceNode()).isNotBlank();
        assertThat(event.getDetailsJson()).contains("\"step\":\"push\"").doesNotContain("MUST NOT LEAK");
        // у системного события нет ни запроса, ни сессии
        assertThat(event.getIp()).isNull();
        assertThat(event.getSessionId()).isNull();
    }

    @Test
    void auditEventsOutsideTheSelectionAreNotMirrored() throws Exception {
        auditTxService.appendAudit(runId, null, null, "node_log", ActorType.SYSTEM, "runtime",
                Map.of("line", "compiled 42 files"));

        Thread.sleep(TimeUnit.MILLISECONDS.toMillis(600));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM user_activity_events WHERE event_type IN ('RUN_EVENT','GATE_EVENT','AGENT_EVENT','PUBLICATION_EVENT')",
                Long.class)).isZero();
    }

    private UserActivityEventEntity awaitSystemEvent(String action) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(AWAIT_TIMEOUT_SECONDS);
        while (System.nanoTime() < deadline) {
            List<UserActivityEventEntity> events = activityRepository.findEvents(
                    new UserActivityRepository.UserActivityEventFilter(null, List.of("PUBLICATION_EVENT"), null, null,
                            null, null, null, null, null, null, null), 10);
            if (!events.isEmpty()) {
                assertThat(events.get(0).getAction()).isEqualTo(action);
                return events.get(0);
            }
            Thread.sleep(50);
        }
        throw new AssertionError("no system event " + action + " within " + AWAIT_TIMEOUT_SECONDS + "s");
    }
}
