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
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.domain.execution.AcpProcessStatus;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class RunRepositoryTest extends RuntimeIntegrationTestBase {
    @Autowired
    private ExecutionNodeExecutionRepository nodeExecutionRepository;

    @Autowired
    private PlatformTransactionManager transactions;

    private UUID projectId;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        projectId = createProject(initGitRemoteRepoOnce().toUri().toString()).getId();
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
                .projectId(projectId)
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .checkpointMode("PER_ATTEMPT")
                .status(RunStatus.CREATED)
                .currentNodeId("n1")
                .featureRequest("req")
                .createdBy("tester")
                .createdAt(Instant.now())
                .environmentJson("{\"ticket\":\"ABC-1\"}")
                .scheduleId(scheduleId)
                .scheduledFor(scheduledFor)
                .build();
        new TransactionTemplate(transactions).executeWithoutResult(transaction -> {
            jdbcTemplate.execute("SET TIME ZONE '+03:00'");
            try {
                var persisted = persistOwnedRunFixture(run);
                Assertions.assertEquals("{\"ticket\":\"ABC-1\"}", persisted.getEnvironmentJson());
                Assertions.assertEquals(scheduleId, persisted.getScheduleId());
                Assertions.assertEquals(scheduledFor, persisted.getScheduledFor());
            } finally {
                jdbcTemplate.execute("SET TIME ZONE LOCAL");
            }
        });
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
                .projectId(projectId)
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .checkpointMode("PER_ATTEMPT")
                .status(RunStatus.CREATED)
                .currentNodeId("n1")
                .featureRequest("req")
                .createdBy("tester")
                .createdAt(Instant.now())
                .build();
        run = persistOwnedRunFixture(run);
        run.setTokenUsageJson("{\"known\":true,\"total_tokens\":42}");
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
        persistAttemptHistory(execution);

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
                .projectId(projectId)
                .targetBranch("main")
                .flowCanonicalName("flow@test")
                .flowSnapshotJson("{}")
                .checkpointMode("PER_ATTEMPT")
                .status(RunStatus.CREATED)
                .currentNodeId("n1")
                .featureRequest("req")
                .createdBy("tester")
                .createdAt(Instant.now())
                .aiSessionMode(AiSessionMode.SHARED_RUN_SESSION)
                .runSessionId("acp-shared-session")
                .build();
        run = persistOwnedRunFixture(run);
        run.setAcpProcessStatus(AcpProcessStatus.ACTIVE);
        run.setAcpProcessStartedAt(processStartedAt);
        run.setAcpProcessLastSeenAt(lastSeenAt);
        run.setAcpProcessCommand("qwen --acp");
        run.setAcpProcessPid(12345L);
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
        persistAttemptHistory(execution);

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
