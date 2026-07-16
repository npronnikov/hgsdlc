package ru.hgd.sdlc.runtime;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.application.execution.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RunRepositoryTest extends RuntimeIntegrationTestBase {
    @Autowired
    private ExecutionNodeExecutionRepository nodeExecutionRepository;

    @BeforeEach
    void setUp() {
        resetRuntimeData();
    }

    @Test
    void runEntityPersistsEnvironmentJson() {
        UUID scheduleId = UUID.randomUUID();
        // H2 хранит TIMESTAMP с микросекундной точностью; на Linux Instant.now()
        // даёт наносекунды, и round-trip терял бы хвост (нано → микро). Усекаем до
        // микросекунд, чтобы сравнение было детерминированным на любой платформе.
        Instant scheduledFor = Instant.now().truncatedTo(ChronoUnit.MICROS);
        RunEntity run = RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .status(RunStatus.CREATED)
                .currentNodeId("n1")
                .featureRequest("req")
                .createdBy("tester")
                .createdAt(Instant.now())
                .environmentJson("{\"ticket\":\"ABC-1\"}")
                .scheduleId(scheduleId)
                .scheduledFor(scheduledFor)
                .build();
        runRepository.save(run);

        RunEntity persisted = runRepository.findById(run.getId()).orElseThrow();
        Assertions.assertEquals("{\"ticket\":\"ABC-1\"}", persisted.getEnvironmentJson());
        Assertions.assertEquals(scheduleId, persisted.getScheduleId());
        Assertions.assertEquals(scheduledFor, persisted.getScheduledFor());
    }

    @Test
    void runSchedulesTableExistsAfterLiquibase() {
        Integer count = jdbcTemplate.queryForObject(
                "select count(*) from information_schema.tables where table_name = 'RUN_SCHEDULES'",
                Integer.class
        );
        Assertions.assertEquals(1, count);
    }

    @Test
    void runAndNodeExecutionPersistTokenUsageJson() {
        UUID runId = UUID.randomUUID();
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .status(RunStatus.CREATED)
                .currentNodeId("n1")
                .featureRequest("req")
                .createdBy("tester")
                .createdAt(Instant.now())
                .tokenUsageJson("{\"known\":true,\"total_tokens\":42}")
                .build();
        runRepository.save(run);

        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("n1")
                .nodeKind("ai")
                .attemptNo(1)
                .status(ru.hgd.sdlc.domain.execution.NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.now())
                .tokenUsageJson("{\"known\":true,\"total_tokens\":21}")
                .build();
        nodeExecutionRepository.save(execution);

        RunEntity persistedRun = runRepository.findById(runId).orElseThrow();
        NodeExecutionEntity persistedExecution = nodeExecutionRepository.findById(execution.getId()).orElseThrow();

        Assertions.assertEquals("{\"known\":true,\"total_tokens\":42}", persistedRun.getTokenUsageJson());
        Assertions.assertEquals("{\"known\":true,\"total_tokens\":21}", persistedExecution.getTokenUsageJson());
    }

    @Test
    void runAndNodeExecutionPersistAcpRuntimeState() {
        UUID runId = UUID.randomUUID();
        Instant processStartedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Instant lastSeenAt = processStartedAt.plusSeconds(3);
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .status(RunStatus.CREATED)
                .currentNodeId("n1")
                .featureRequest("req")
                .createdBy("tester")
                .createdAt(Instant.now())
                .runSessionId("acp-shared-session")
                .acpProcessStatus(AcpProcessStatus.ACTIVE)
                .acpProcessStartedAt(processStartedAt)
                .acpProcessLastSeenAt(lastSeenAt)
                .acpProcessCommand("qwen --acp")
                .acpProcessPid(12345L)
                .build();
        runRepository.save(run);

        NodeExecutionEntity execution = NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId("n1")
                .nodeKind("ai")
                .attemptNo(1)
                .status(ru.hgd.sdlc.domain.execution.NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.now())
                .agentSessionId("acp-shared-session")
                .requestedModel("qwen3-coder")
                .effectiveModel("qwen3-coder-default")
                .build();
        nodeExecutionRepository.save(execution);

        RunEntity persistedRun = runRepository.findById(runId).orElseThrow();
        NodeExecutionEntity persistedExecution = nodeExecutionRepository.findById(execution.getId()).orElseThrow();

        Assertions.assertEquals("acp-shared-session", persistedRun.getRunSessionId());
        Assertions.assertEquals(AcpProcessStatus.ACTIVE, persistedRun.getAcpProcessStatus());
        Assertions.assertEquals(processStartedAt, persistedRun.getAcpProcessStartedAt());
        Assertions.assertEquals(lastSeenAt, persistedRun.getAcpProcessLastSeenAt());
        Assertions.assertEquals("qwen --acp", persistedRun.getAcpProcessCommand());
        Assertions.assertEquals(12345L, persistedRun.getAcpProcessPid());
        Assertions.assertEquals("acp-shared-session", persistedExecution.getAgentSessionId());
        Assertions.assertEquals("qwen3-coder", persistedExecution.getRequestedModel());
        Assertions.assertEquals("qwen3-coder-default", persistedExecution.getEffectiveModel());
    }
}
