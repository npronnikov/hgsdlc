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
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.application.execution.port.in.ExecutionRunReadUseCase;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewCycleRepository;
import ru.hgd.sdlc.application.execution.port.out.GateReviewSlotRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.auth.TeamRole;
import ru.hgd.sdlc.domain.execution.GateReviewCycleEntity;
import ru.hgd.sdlc.domain.execution.GateReviewCycleStatus;
import ru.hgd.sdlc.domain.execution.GateReviewSlotEntity;
import ru.hgd.sdlc.domain.execution.GateReviewSlotStatus;
import ru.hgd.sdlc.domain.execution.GateReviewVerdict;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@DirtiesContext
@Import(RunListReadTest.SqlCounterConfig.class)
class RunListReadTest extends RuntimeIntegrationTestBase {
    private static final ThreadLocal<List<String>> SQL = new ThreadLocal<>();

    @Autowired
    private ExecutionRunReadUseCase reads;

    @Autowired
    private RunRepositoryRepository repositories;

    @Autowired
    private ExecutionGateInstanceRepository gates;

    @Autowired
    private GateReviewCycleRepository cycles;

    @Autowired
    private GateReviewSlotRepository slots;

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

    private record GateAccess(boolean canOpen, List<String> waitingRoles) {}

    @Test
    void runListReadsProductOwnerReviewsInTheCurrentGateQuery() throws Exception {
        resetRuntimeData();
        var project = createProject("file:///unused");
        var owner = createTeamUser("po-" + UUID.randomUUID(), "test", TeamRole.PRODUCT_OWNER, project.getTeamId());
        var ownerToken = login(owner.getUsername(), "test");
        var developer = createTeamUser("dev-" + UUID.randomUUID(), "test", TeamRole.DEV, project.getTeamId());
        var expected = new HashMap<UUID, GateAccess>();
        var both = List.of("PRODUCT_OWNER", "QA");
        record OwnerSlot(GateReviewSlotStatus status, UUID reviewerId, GateAccess access) {}
        var cases = List.of(
                new OwnerSlot(GateReviewSlotStatus.PENDING, null, new GateAccess(true, both)),
                new OwnerSlot(GateReviewSlotStatus.IN_PROGRESS, owner.getId(), new GateAccess(true, both)),
                new OwnerSlot(GateReviewSlotStatus.IN_PROGRESS, UUID.randomUUID(), new GateAccess(false, both)),
                new OwnerSlot(GateReviewSlotStatus.APPROVED, owner.getId(), new GateAccess(false, List.of("QA"))));
        for (int i = 0; i < 20; i++) {
            var runId = saveReviewRun(project.getId());
            var gateId = UUID.randomUUID();
            var now = Instant.now();
            saveGate(gateId, runId, GateStatus.REVIEW_IN_PROGRESS, now);
            var cycle = cycles.save(GateReviewCycleEntity.builder().id(UUID.randomUUID()).gateId(gateId)
                    .initiatedByUserId(developer.getId()).initiatedByUsername(developer.getUsername()).startedAt(now)
                    .initialVerdict(GateReviewVerdict.APPROVE).status(GateReviewCycleStatus.IN_PROGRESS).build());
            var slot = cases.get(i % cases.size());
            slots.save(GateReviewSlotEntity.builder().id(UUID.randomUUID()).reviewCycleId(cycle.getId())
                    .reviewerRole(TeamRole.QA).status(GateReviewSlotStatus.PENDING).build());
            slots.save(GateReviewSlotEntity.builder().id(UUID.randomUUID()).reviewCycleId(cycle.getId())
                    .reviewerRole(TeamRole.PRODUCT_OWNER).status(slot.status()).reviewerUserId(slot.reviewerId()).build());
            expected.put(runId, slot.access());
        }

        assertGatePage(ownerToken, 1, expected);
        assertGatePage(ownerToken, 20, expected);
        assertGatePage(login(developer.getUsername(), "test"), 20, Map.of());
        assertGatePage(loginAsAdmin(), 20, Map.of());
    }

    @Test
    void productOwnerPageKeepsLatestOpenGatesEvenWithoutReviewCycles() throws Exception {
        resetRuntimeData();
        var project = createProject("file:///unused");
        var owner = createTeamUser("po-" + UUID.randomUUID(), "test", TeamRole.PRODUCT_OWNER, project.getTeamId());
        var token = login(owner.getUsername(), "test");
        var pending = saveReviewRun(project.getId());
        var now = Instant.now();
        saveGate(UUID.randomUUID(), pending, GateStatus.AWAITING_ASSIGNEE_DECISION, now);
        assertGatePage(token, 1, Map.of(pending, new GateAccess(false, List.of("DEV"))));

        var reviewing = saveReviewRun(project.getId());
        saveGate(UUID.randomUUID(), reviewing, GateStatus.AWAITING_ASSIGNEE_DECISION, now.minusSeconds(1));
        saveGate(UUID.randomUUID(), reviewing, GateStatus.REVIEW_IN_PROGRESS, now);
        saveGate(UUID.randomUUID(), reviewing, GateStatus.APPROVED, now.plusSeconds(1));
        assertGatePage(token, 2, Map.of(
                pending, new GateAccess(false, List.of("DEV")),
                reviewing, new GateAccess(false, List.of())));
    }

    private UUID saveReviewRun(UUID projectId) {
        String flow = """
                {"nodes":[{"id":"review","node_kind":"human_approval","assignee":"DEV","reviewers":["PRODUCT_OWNER","QA"]}]}
                """;
        return persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(projectId)
                .targetBranch("main").flowCanonicalName("review@1").flowSnapshotJson(flow)
                .currentNodeId("review").featureRequest("page review").status(RunStatus.WAITING_GATE)
                .createdBy("test").createdAt(Instant.now()).build()).getId();
    }

    private void assertGatePage(String token, int size, Map<UUID, GateAccess> expectedByRun) throws Exception {
        var statements = new ArrayList<String>();
        SQL.set(statements);
        try {
            var response = mockMvc.perform(get("/api/runs").param("size", String.valueOf(size))
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andReturn().getResponse();
            var rows = objectMapper.readTree(response.getContentAsByteArray()).required("data");
            assertThat(rows.size()).isEqualTo(size);
            var seen = new HashSet<UUID>();
            for (var row : rows) {
                var gate = row.required("current_gate");
                var runId = UUID.fromString(row.required("run_id").asText());
                assertThat(seen.add(runId)).as("unique run %s", runId).isTrue();
                var expected = expectedByRun.isEmpty() ? new GateAccess(true, List.of()) : expectedByRun.get(runId);
                assertThat(expected).as("gate access for run %s", runId).isNotNull();
                assertThat(gate.required("can_open").booleanValue()).isEqualTo(expected.canOpen());
                assertThat(objectMapper.convertValue(gate.required("waiting_roles"), String[].class))
                        .containsExactlyElementsOf(expected.waitingRoles());
            }
            var gateReads = statements.stream().filter(sql -> sql.contains("gate_instances")
                    || sql.contains("gate_review_cycles") || sql.contains("gate_review_slots")).toList();
            assertThat(gateReads).as("gate and review SQL for %s runs", size).hasSize(1);
            var query = gateReads.getFirst();
            assertThat(query).contains("gate_instances");
            if (expectedByRun.isEmpty()) {
                assertThat(query).doesNotContain("gate_review_cycles", "gate_review_slots");
            } else {
                assertThat(query).contains("gate_review_cycles", "gate_review_slots");
            }
        } finally {
            SQL.remove();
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
