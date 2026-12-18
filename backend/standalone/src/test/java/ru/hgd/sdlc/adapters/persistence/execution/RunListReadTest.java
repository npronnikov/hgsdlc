package ru.hgd.sdlc.adapters.persistence.execution;

import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionRunReadUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import({RunListReadTest.SqlCounterConfig.class, RuntimeIntegrationTestConfig.class})
class RunListReadTest extends RuntimeIntegrationTestBase {
    private static final ThreadLocal<List<String>> SQL = new ThreadLocal<>();

    @Autowired
    private ExecutionRunReadUseCase reads;

    @Autowired
    private RunRepositoryRepository repositories;

    @Autowired
    private ExecutionGateInstanceRepository gates;

    @Test
    void pageReadsUseOneQueryPerResourceAndReturnOnlyLatestOpenGates() {
        List<UUID> runIds = IntStream.range(0, 200).mapToObj(index -> UUID.randomUUID()).toList();
        UUID foreignRunId = UUID.randomUUID();
        resetRuntimeData();
        var project = createProject(initGitRemoteRepoOnce().toUri().toString());
        var seededIds = new ArrayList<>(runIds);
        seededIds.add(foreignRunId);
        for (UUID runId : seededIds) {
            persistOwnedRunFixture(RunEntity.builder().id(runId).projectId(project.getId())
                    .targetBranch("main").flowCanonicalName("page-fixture@1").flowSnapshotJson("{}")
                    .currentNodeId("review").featureRequest("owner run page fixture").status(RunStatus.WAITING_GATE)
                    .createdBy("test").createdAt(Instant.now()).build());
        }
        UUID firstRun = runIds.getFirst();
        UUID secondRun = runIds.get(1);
        UUID thirdRun = runIds.get(2);
        Instant openedAt = Instant.parse("2026-12-01T10:00:00Z");
        UUID tiedWinner = UUID.fromString("80000000-0000-0000-0000-000000000002");

        try {
            repositories.saveAll(List.of(
                    repository(firstRun, "web", 1),
                    repository(secondRun, "main", 0),
                    repository(firstRun, "docs", 0),
                    repository(firstRun, "api", 0),
                    repository(foreignRunId, "foreign", 0)
            ));

            saveGate(UUID.randomUUID(), firstRun, GateStatus.AWAITING_INPUT, openedAt.minusSeconds(1));
            saveGate(UUID.fromString("80000000-0000-0000-0000-000000000001"), firstRun,
                    GateStatus.REVIEW_IN_PROGRESS, openedAt);
            saveGate(tiedWinner, firstRun, GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION, openedAt);
            saveGate(UUID.randomUUID(), firstRun, GateStatus.APPROVED, openedAt.plusSeconds(1));
            saveGate(UUID.randomUUID(), secondRun, GateStatus.CANCELLED, openedAt);
            saveGate(UUID.randomUUID(), thirdRun, GateStatus.AWAITING_INPUT, openedAt);
            saveGate(UUID.randomUUID(), foreignRunId, GateStatus.AWAITING_INPUT, openedAt);

            for (int pageSize : List.of(1, 10, 200)) {
                var statements = new ArrayList<String>();
                SQL.set(statements);
                try {
                    var page = runIds.subList(0, pageSize);
                    var runRepositories = reads.findRunRepositoriesByRunIds(page);
                    var currentGates = reads.findCurrentGates(page);

                    assertThat(runRepositories.get(firstRun)).extracting(RunRepositoryEntity::getAlias)
                            .containsExactly("api", "docs", "web");
                    assertThat(currentGates.get(firstRun).getId()).isEqualTo(tiedWinner);
                    if (pageSize > 1) {
                        assertThat(runRepositories).containsOnlyKeys(firstRun, secondRun);
                        assertThat(currentGates).containsOnlyKeys(firstRun, thirdRun);
                    } else {
                        assertThat(runRepositories).containsOnlyKeys(firstRun);
                        assertThat(currentGates).containsOnlyKeys(firstRun);
                    }
                    assertThat(statements).hasSize(2);
                    assertThat(statements.get(0)).contains("run_repositories");
                    assertThat(statements.get(1)).contains("gate_instances");
                } finally {
                    SQL.remove();
                }
            }

            assertThat(gates.findFirstByRunIdAndStatusInOrderByOpenedAtDesc(firstRun,
                    List.of(GateStatus.AWAITING_INPUT, GateStatus.REVIEW_IN_PROGRESS,
                            GateStatus.AWAITING_FINAL_ASSIGNEE_DECISION)).orElseThrow().getId())
                    .isEqualTo(tiedWinner);
        } finally {
            var fixtureRunIds = new ArrayList<>(runIds);
            fixtureRunIds.add(foreignRunId);
            gates.deleteByRunIdIn(fixtureRunIds);
            repositories.deleteByRunIdIn(fixtureRunIds);
        }
    }

    @Test
    void emptyPageDoesNotReadRepositoriesOrGates() {
        var statements = new ArrayList<String>();
        SQL.set(statements);
        try {
            assertThat(reads.findRunRepositoriesByRunIds(List.of())).isEmpty();
            assertThat(reads.findCurrentGates(List.of())).isEmpty();
            assertThat(statements).isEmpty();
        } finally {
            SQL.remove();
        }
    }

    private RunRepositoryEntity repository(UUID runId, String alias, int selectionOrder) {
        Instant now = Instant.now();
        return RunRepositoryEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .alias(alias)
                .repoUrl("https://example.com/" + alias + ".git")
                .targetBranch("main")
                .workBranch("run/test")
                .selectionOrder(selectionOrder)
                .createdAt(now)
                .updatedAt(now)
                .build();
    }

    private void saveGate(UUID gateId, UUID runId, GateStatus status, Instant openedAt) {
        gates.save(GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(UUID.randomUUID())
                .nodeId("review")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(status)
                .openedAt(openedAt)
                .build());
    }

    @TestConfiguration
    static class SqlCounterConfig {
        @Bean
        HibernatePropertiesCustomizer sqlCounter() {
            return properties -> properties.put("hibernate.session_factory.statement_inspector",
                    (StatementInspector) sql -> {
                        List<String> statements = SQL.get();
                        if (statements != null) {
                            statements.add(sql);
                        }
                        return sql;
                    });
        }
    }
}
