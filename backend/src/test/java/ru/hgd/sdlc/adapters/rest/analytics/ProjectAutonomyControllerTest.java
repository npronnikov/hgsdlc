package ru.hgd.sdlc.adapters.rest.analytics;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ProjectAutonomyControllerTest extends RuntimeIntegrationTestBase {
    private String token;
    private Project project;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        token = loginAsTestUser();
        project = createProject("https://example.com/runtime-test.git");
    }

    @Test
    void returnsProjectAutonomySummaryAndUnionFlowRows() throws Exception {
        Instant utcTodayStart = LocalDate.now(ZoneOffset.UTC).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant currentRunTime = utcTodayStart.minusSeconds(28L * 24 * 60 * 60);
        Instant previousRunTime = utcTodayStart.minusSeconds(58L * 24 * 60 * 60);

        RunEntity currentActive = saveRun(
                "flow-a@1.0",
                currentRunTime,
                completedSnapshot(
                        """
                                {"nodes":[
                                  {"id":"draft","type":"command"},
                                  {"id":"clarify","type":"human_input"},
                                  {"id":"approve","type":"human_approval"},
                                  {"id":"done","type":"terminal"}
                                ]}
                                """,
                        false,
                        RunGateMode.REQUIRE_ALL_GATES,
                        RunStatus.COMPLETED
                )
        );
        saveGate(currentActive, "clarify", GateKind.HUMAN_INPUT, GateStatus.APPROVED, currentRunTime, currentRunTime.plusSeconds(30 * 60L));
        saveGate(currentActive, "clarify", GateKind.HUMAN_INPUT, GateStatus.REWORK_REQUESTED, currentRunTime.plusSeconds(40 * 60L), currentRunTime.plusSeconds(55 * 60L));
        saveGate(currentActive, "approve", GateKind.HUMAN_APPROVAL, GateStatus.APPROVED, currentRunTime.plusSeconds(60 * 60L), currentRunTime.plusSeconds(105 * 60L));

        RunEntity currentNew = saveRun(
                "flow-b@1.0",
                currentRunTime.plusSeconds(2 * 60 * 60L),
                completedSnapshot(
                        """
                                {"nodes":[
                                  {"id":"draft","type":"command"},
                                  {"id":"needs-input","type":"human_input"},
                                  {"id":"auto-check","type":"command"},
                                  {"id":"package","type":"command"},
                                  {"id":"done","type":"terminal"}
                                ]}
                                """,
                        true,
                        RunGateMode.SKIP_ALL_GATES,
                        RunStatus.COMPLETED
                )
        );

        RunEntity previousActive = saveRun(
                "flow-a@1.0",
                previousRunTime,
                completedSnapshot(
                        """
                                {"nodes":[
                                  {"id":"draft","type":"command"},
                                  {"id":"approve","type":"human_approval"},
                                  {"id":"verify","type":"command"},
                                  {"id":"done","type":"terminal"}
                                ]}
                                """,
                        false,
                        RunGateMode.REQUIRE_ALL_GATES,
                        RunStatus.COMPLETED
                )
        );
        saveGate(previousActive, "approve", GateKind.HUMAN_APPROVAL, GateStatus.APPROVED, previousRunTime, previousRunTime.plusSeconds(20 * 60L));

        RunEntity previousGone = saveRun(
                "flow-c@1.0",
                previousRunTime.plusSeconds(3 * 60 * 60L),
                completedSnapshot(
                        """
                                {"nodes":[
                                  {"id":"clarify","type":"human_input"},
                                  {"id":"done","type":"terminal"}
                                ]}
                                """,
                        false,
                        RunGateMode.REQUIRE_ALL_GATES,
                        RunStatus.COMPLETED
                )
        );
        saveGate(previousGone, "clarify", GateKind.HUMAN_INPUT, GateStatus.APPROVED, previousRunTime.plusSeconds(3 * 60 * 60L), previousRunTime.plusSeconds(3 * 60 * 60L + 10 * 60L));

        saveRun("benchmark:ignored@1.0", currentRunTime, completedSnapshot("{\"nodes\":[]}", false, RunGateMode.REQUIRE_ALL_GATES, RunStatus.COMPLETED));
        // Benchmark candidates use production flow names; their gates must not affect either period.
        for (Instant finishedAt : java.util.List.of(currentRunTime, previousRunTime)) {
            RunEntity benchmark = completedSnapshot(
                    "{\"nodes\":[{\"id\":\"clarify\",\"type\":\"human_input\"},{\"id\":\"done\",\"type\":\"terminal\"}]}",
                    false, RunGateMode.REQUIRE_ALL_GATES, RunStatus.COMPLETED);
            benchmark.setLaunchSource(RunLaunchSource.BENCHMARK);
            benchmark = saveRun("flow-a@1.0", finishedAt, benchmark);
            saveGate(benchmark, "clarify", GateKind.HUMAN_INPUT, GateStatus.REWORK_REQUESTED,
                    finishedAt.minusSeconds(60 * 60L), finishedAt);
        }
        saveRun("flow-debug@1.0", currentRunTime, debugSnapshot("{\"nodes\":[]}", RunStatus.COMPLETED));
        saveRun("flow-failed@1.0", currentRunTime, completedSnapshot("{\"nodes\":[]}", false, RunGateMode.REQUIRE_ALL_GATES, RunStatus.FAILED));
        saveRunWithoutFinishedAt("flow-open@1.0", currentRunTime);

        mockMvc.perform(get("/api/analytics/projects/{projectId}/autonomy", project.getId())
                        .param("period", "30d")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.data.project_id").value(project.getId().toString()))
                .andExpect(jsonPath("$.data.period.key").value("30d"))
                .andExpect(jsonPath("$.data.summary.successful_runs_current").value(2))
                .andExpect(jsonPath("$.data.summary.successful_runs_previous").value(2))
                .andExpect(jsonPath("$.data.summary.successful_runs_with_gates_bypassed_current").value(1))
                .andExpect(jsonPath("$.data.summary.weighted_structural_autonomy_index_pct").value(65))
                .andExpect(jsonPath("$.data.summary.delta_weighted_structural_autonomy_index_pp").value(2))
                .andExpect(jsonPath("$.data.summary.avg_input_gate_instances_per_successful_run").value(1.0))
                .andExpect(jsonPath("$.data.summary.avg_approval_gate_instances_per_successful_run").value(0.5))
                .andExpect(jsonPath("$.data.summary.avg_input_gate_wait_minutes_per_successful_run").value(22.5))
                .andExpect(jsonPath("$.data.summary.avg_approval_gate_wait_minutes_per_successful_run").value(22.5))
                .andExpect(jsonPath("$.data.summary.input_gate_wait_minutes_total").value(45))
                .andExpect(jsonPath("$.data.summary.approval_gate_wait_minutes_total").value(45))
                .andExpect(jsonPath("$.data.summary.rework_requested_count").value(1))
                .andExpect(jsonPath("$.data.flows.length()").value(3))
                .andExpect(jsonPath("$.data.flows[0].flow_canonical_name").value("flow-a@1.0"))
                .andExpect(jsonPath("$.data.flows[0].row_status").value("active"))
                .andExpect(jsonPath("$.data.flows[0].structural.autonomy_index_pct_avg").value(50))
                .andExpect(jsonPath("$.data.flows[0].actual.avg_input_gate_instances_per_successful_run").value(2.0))
                .andExpect(jsonPath("$.data.flows[0].rework.rework_requested_count").value(1))
                .andExpect(jsonPath("$.data.flows[1].flow_canonical_name").value("flow-b@1.0"))
                .andExpect(jsonPath("$.data.flows[1].row_status").value("new"))
                .andExpect(jsonPath("$.data.flows[2].flow_canonical_name").value("flow-c@1.0"))
                .andExpect(jsonPath("$.data.flows[2].row_status").value("gone"));
    }

    @Test
    void rejectsUnsupportedPeriod() throws Exception {
        mockMvc.perform(get("/api/analytics/projects/{projectId}/autonomy", project.getId())
                        .param("period", "14d")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.message").value("period must be one of: 7d, 30d, 90d"));
    }

    private RunEntity saveRun(String flowCanonicalName, Instant finishedAt, RunEntity run) {
        run.setFlowCanonicalName(flowCanonicalName);
        run.setFinishedAt(finishedAt);
        run.setStartedAt(finishedAt.minusSeconds(60));
        run.setCreatedAt(finishedAt.minusSeconds(120));
        return runRepository.save(run);
    }

    private RunEntity completedSnapshot(String flowSnapshotJson, boolean skipGates, RunGateMode gateMode, RunStatus status) {
        return RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(project.getId())
                .targetBranch("main")
                .flowCanonicalName("placeholder")
                .flowSnapshotJson(normalizeJson(flowSnapshotJson))
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL)
                .workBranch("main")
                .status(status)
                .currentNodeId("done")
                .featureRequest("autonomy test")
                .debugMode(false)
                .skipGates(skipGates)
                .gateMode(gateMode)
                .createdBy("tester")
                .workspaceRoot("/tmp/autonomy")
                .build();
    }

    private RunEntity debugSnapshot(String flowSnapshotJson, RunStatus status) {
        return RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(project.getId())
                .targetBranch("main")
                .flowCanonicalName("placeholder")
                .flowSnapshotJson(normalizeJson(flowSnapshotJson))
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL)
                .workBranch("main")
                .status(status)
                .currentNodeId("done")
                .featureRequest("autonomy debug test")
                .debugMode(true)
                .skipGates(false)
                .gateMode(RunGateMode.REQUIRE_ALL_GATES)
                .createdBy("tester")
                .workspaceRoot("/tmp/autonomy")
                .build();
    }

    private void saveRunWithoutFinishedAt(String flowCanonicalName, Instant createdAt) {
        runRepository.save(RunEntity.builder()
                .id(UUID.randomUUID())
                .projectId(project.getId())
                .targetBranch("main")
                .flowCanonicalName(flowCanonicalName)
                .flowSnapshotJson("{\"nodes\":[]}")
                .aiSessionMode(AiSessionMode.ISOLATED_ATTEMPT_SESSIONS)
                .publishMode(RunPublishMode.LOCAL)
                .workBranch("main")
                .status(RunStatus.COMPLETED)
                .currentNodeId("running")
                .featureRequest("unfinished autonomy test")
                .debugMode(false)
                .skipGates(false)
                .gateMode(RunGateMode.REQUIRE_ALL_GATES)
                .createdBy("tester")
                .workspaceRoot("/tmp/autonomy")
                .createdAt(createdAt)
                .startedAt(createdAt.plusSeconds(10))
                .finishedAt(null)
                .build());
    }

    private void saveGate(RunEntity run, String nodeId, GateKind gateKind, GateStatus status, Instant openedAt, Instant closedAt) {
        gateInstanceRepository.save(GateInstanceEntity.builder()
                .id(UUID.randomUUID())
                .runId(run.getId())
                .nodeExecutionId(UUID.randomUUID())
                .nodeId(nodeId)
                .gateKind(gateKind)
                .status(status)
                .openedAt(openedAt)
                .closedAt(closedAt)
                .build());
    }

    private String normalizeJson(String value) {
        try {
            JsonNode node = objectMapper.readTree(value);
            return objectMapper.writeValueAsString(node);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid test json", ex);
        }
    }
}
