package ru.hgd.sdlc.runtime;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class RunRepositoryTest extends RuntimeIntegrationTestBase {

    @BeforeEach
    void setUp() {
        resetRuntimeData();
    }

    @Test
    void runEntityPersistsEnvironmentJson() {
        UUID scheduleId = UUID.randomUUID();
        Instant scheduledFor = Instant.now();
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
}
