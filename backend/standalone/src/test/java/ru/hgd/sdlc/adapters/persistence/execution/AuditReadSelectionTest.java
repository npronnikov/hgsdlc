package ru.hgd.sdlc.adapters.persistence.execution;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RuntimeIntegrationTestConfig.class)
class AuditReadSelectionTest extends RuntimeIntegrationTestBase {
    @Autowired private ExecutionAuditEventRepository audits;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void selectsOnlyMatchingEventsInSequenceOrderFromLargeRunHistory() {
        UUID run = UUID.randomUUID();
        UUID otherRun = UUID.randomUUID();
        resetRuntimeData();
        var project = createProject(initGitRemoteRepoOnce().toUri().toString());
        for (UUID runId : List.of(run, otherRun)) {
            persistOwnedRunFixture(RunEntity.builder().id(runId).projectId(project.getId())
                    .targetBranch("main").flowCanonicalName("audit-fixture@1").flowSnapshotJson("{}")
                    .currentNodeId("second").featureRequest("persisted audit query").status(RunStatus.COMPLETED)
                    .createdBy("test").createdAt(Instant.now()).build());
        }
        UUID firstNode = UUID.randomUUID();
        UUID secondNode = UUID.randomUUID();
        UUID gate = UUID.randomUUID();
        UUID otherGate = UUID.randomUUID();
        List<Object[]> rows = new ArrayList<>();
        for (long sequence = 100; sequence < 1100; sequence++) {
            rows.add(event(run, secondNode, gate, sequence, "agent_log"));
        }
        // All timestamps are identical and insert order is different from the sequence order.
        rows.add(event(run, secondNode, null, 50, "node_execution_started"));
        rows.add(event(run, firstNode, null, 1, "node_execution_started"));
        rows.add(event(run, secondNode, null, 20, "node_execution_started"));
        rows.add(event(run, secondNode, null, 15, "checkpoint_created"));
        rows.add(event(run, secondNode, null, 30, "checkpoint_loaded"));
        rows.add(event(run, firstNode, null, 40, "checkpoint_created"));
        rows.add(event(run, secondNode, gate, 60, "gate_worker_command_blocked"));
        rows.add(event(run, secondNode, otherGate, 70, "gate_worker_command_blocked"));
        rows.add(event(otherRun, secondNode, gate, 10, "node_execution_started"));
        rows.add(event(otherRun, secondNode, gate, 11, "checkpoint_loaded"));
        rows.add(event(otherRun, secondNode, gate, 12, "gate_worker_command_blocked"));
        try {
            jdbc.batchUpdate("""
                    INSERT INTO audit_events (id, run_id, node_execution_id, gate_id, sequence_no, event_type,
                        event_time, actor_type, actor_id, payload_json) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, rows);

            assertThat(audits.findByRunIdOrderBySequenceNoAsc(run)).hasSize(1008);
            assertThat(audits.findByRunIdAndEventTypeInOrderBySequenceNoAsc(run, List.of("node_execution_started")))
                    .extracting(AuditEventEntity::getSequenceNo).containsExactly(1L, 20L, 50L);
            assertThat(audits.findByRunIdAndEventTypeAndSequenceNoGreaterThanOrderBySequenceNoAsc(
                            run, "node_execution_started", 20))
                    .extracting(AuditEventEntity::getSequenceNo).containsExactly(50L);
            assertThat(audits.findFirstByRunIdAndEventTypeAndNodeExecutionIdOrderBySequenceNoAsc(
                    run, "node_execution_started", secondNode).orElseThrow().getSequenceNo()).isEqualTo(20);
            assertThat(audits.findFirstByRunIdAndEventTypeAndNodeExecutionIdOrderBySequenceNoAsc(
                    run, "node_execution_started", UUID.randomUUID())).isEmpty();
            assertThat(audits.findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
                            run, List.of("checkpoint_created", "checkpoint_loaded"), List.of(secondNode)))
                    .extracting(AuditEventEntity::getSequenceNo).containsExactly(15L, 30L);
            assertThat(audits.findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
                            run, List.of("node_execution_started"), List.of())).isEmpty();
            assertThat(audits.findByRunIdAndGateIdAndEventTypeOrderBySequenceNoAsc(run, gate, "gate_worker_command_blocked"))
                    .extracting(AuditEventEntity::getSequenceNo).containsExactly(60L);
        } finally {
            audits.deleteByRunIdIn(List.of(run, otherRun));
        }
    }

    private Object[] event(UUID run, UUID node, UUID gate, long sequence, String type) {
        return new Object[]{UUID.randomUUID(), run, node, gate, sequence, type,
                Timestamp.from(Instant.parse("2026-12-01T10:00:00Z")), "SYSTEM", "runtime", "{}"};
    }
}
