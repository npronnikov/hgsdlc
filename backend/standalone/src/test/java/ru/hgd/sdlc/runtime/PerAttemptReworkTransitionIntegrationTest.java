package ru.hgd.sdlc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.RunCreationTxService;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.command.GateReworkTransitionCommand;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.GateDecisionExecution;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint.RepositoryCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunArtifactCarryForwardService;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicyResolver;
import ru.hgd.sdlc.application.execution.support.ReworkAuditSourceResolver;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AiSessionMode;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunGateMode;
import ru.hgd.sdlc.domain.execution.RunLaunchSource;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
import ru.hgd.sdlc.domain.execution.RunPublishStatus;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;

@SpringBootTest(classes = ru.hgd.sdlc.bootstrap.HgdSdlcApplication.class)
@ActiveProfiles("test")
class PerAttemptReworkTransitionIntegrationTest {
    @Autowired ru.hgd.sdlc.application.project.port.out.ProjectRepository projects;
    @TempDir Path tempDir;
    @Autowired RunStateTxService state;
    @Autowired RunCreationTxService creation;
    @Autowired NodeExecutionTxService nodeTx;
    @Autowired ExecutionNodeExecutionRepository executions;
    @Autowired ExecutionRunRepository runs;
    @Autowired ExecutionGateInstanceRepository gates;
    @Autowired ExecutionAuditEventRepository audits;
    @Autowired ObjectMapper objectMapper;
    @Autowired ReworkAuditSourceResolver reworkSources;
    @Autowired AttemptArtifactPolicyResolver policyResolver;
    @Autowired RunArtifactCarryForwardService carryForward;
    @Autowired RunWorkspacePaths workspacePaths;

    @Test
    void directReworkExcludesAnchorAndSuffixAtomicallyAndAuditsPinnedTarget() throws Exception {
        RunEntity run = newRun("2");
        run.setWorkspaceRoot(tempDir.toString());
        run = runs.save(run);
        NodeExecutionEntity first = successful(run, "2", 1, "first-sha");
        NodeExecutionEntity target = successful(run, "2", 2, "second-sha");
        Path firstArtifact = workspacePaths.resolveNodeExecutionRoot(run, first).resolve("artifact.txt");
        Path targetRoot = workspacePaths.resolveNodeExecutionRoot(run, target);
        Path targetArtifact = targetRoot.resolve("artifact.txt");
        Files.writeString(firstArtifact, "first");
        Files.writeString(targetArtifact, "second");
        Files.writeString(targetRoot.resolve("step-summary.json"), "attempt summary");
        Path nestedSummary = targetRoot.resolve("reports/step-summary.json");
        Files.createDirectories(nestedSummary.getParent());
        Files.writeString(nestedSummary, "Flow artifact");
        NodeExecutionEntity source = nodeTx.createNodeExecution(run.getId(), "source", "command", 1);
        var selection = new RevisitWorkspaceService.RevisitSelection(target.getId(), target.getResourceVersion(),
                List.of(target.getId(), source.getId()));

        state.applyPerAttemptRevisitTransition(run.getId(), run.getResourceVersion(), source.getId(), null,
                "2", "on_rework", true, target.getPreAttemptSha(), target.getCheckpointRef(), selection,
                Map.of("source_node_id", "source"));

        assertTrue(Boolean.TRUE.equals(executions.findById(first.getId()).orElseThrow().getCurrentLine()));
        NodeExecutionEntity excluded = executions.findById(target.getId()).orElseThrow();
        assertFalse(Boolean.TRUE.equals(excluded.getCurrentLine()));
        assertEquals("second-sha", excluded.getPreAttemptSha());
        assertEquals(target.getCheckpointRef(), excluded.getCheckpointRef());
        assertFalse(Boolean.TRUE.equals(executions.findById(source.getId()).orElseThrow().getCurrentLine()));
        assertEquals("2", runs.findById(run.getId()).orElseThrow().getCurrentNodeId());
        var payload = new JsonPayloads(objectMapper).parseMap(audits
                .findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(run.getId(), "revisit_requested")
                .orElseThrow().getPayloadJson());
        assertEquals(target.getId().toString(), String.valueOf(payload.get("target_execution_id")));
        assertEquals(List.of(target.getId().toString(), source.getId().toString()), payload.get("excluded_execution_ids"));

        NodeExecutionEntity next = nodeTx.createNodeExecution(run.getId(), "2", "ai", 3);
        assertEquals(target.getId(), reworkSources.forAttempt(run.getId(), "2", next.getId())
                .orElseThrow().targetExecutionId());
        // A pinned Flow snapshot can predate validation of the reserved path.
        NodeModel node = NodeModel.builder().id("2")
                .producedArtifacts(List.of(
                        PathRequirement.builder().scope("run").path("artifact.txt").required(true).build(),
                        PathRequirement.builder().scope("run").path("./step-summary.json").required(true).build(),
                        PathRequirement.builder().scope("run").path("**/step-summary.json").required(true).build()))
                .build();
        var policy = policyResolver.resolve(run, node, next);
        assertTrue(policy.reworkKeepChanges());
        carryForward.carryForwardRunScopedProducedArtifacts(run, node, next, policy);
        Path nextRoot = workspacePaths.resolveNodeExecutionRoot(run, next);
        assertEquals("second", Files.readString(nextRoot.resolve("artifact.txt")));
        assertEquals("Flow artifact", Files.readString(nextRoot.resolve("reports/step-summary.json")));
        assertFalse(Files.exists(nextRoot.resolve("step-summary.json")));
    }

    @Test
    void directTransitionRejectsAttemptStartedAfterSourceWasPrepared() {
        RunEntity run = newRun("2");
        NodeExecutionEntity target = successful(run, "2", 1, "checkpoint");
        NodeExecutionEntity source = nodeTx.createNodeExecution(run.getId(), "source", "command", 1);
        var selection = new RevisitWorkspaceService.RevisitSelection(target.getId(), target.getResourceVersion(),
                List.of(target.getId(), source.getId()));
        NodeExecutionEntity late = nodeTx.createNodeExecution(run.getId(), "late", "command", 1);

        assertThrows(ConflictException.class, () -> state.applyPerAttemptRevisitTransition(
                run.getId(), run.getResourceVersion(), source.getId(), null, "2", "on_rework", true,
                target.getPreAttemptSha(), target.getCheckpointRef(), selection, Map.of()));
        assertTrue(Boolean.TRUE.equals(executions.findById(late.getId()).orElseThrow().getCurrentLine()));
        assertTrue(Boolean.TRUE.equals(executions.findById(target.getId()).orElseThrow().getCurrentLine()));
    }

    @Test
    void directTransitionRejectsMissingLaterExecutionAndLeavesCurrentLineIntact() {
        RunEntity run = newRun("2");
        NodeExecutionEntity target = successful(run, "2", 1, "checkpoint");
        NodeExecutionEntity source = nodeTx.createNodeExecution(run.getId(), "source", "command", 1);
        var selection = new RevisitWorkspaceService.RevisitSelection(target.getId(), target.getResourceVersion(),
                List.of(target.getId(), source.getId()));
        UUID missingId = UUID.randomUUID();
        audits.save(AuditEventEntity.builder().id(UUID.randomUUID()).runId(run.getId()).nodeExecutionId(missingId)
                .eventType("node_execution_started").eventTime(Instant.now())
                .actorType(ActorType.SYSTEM).actorId("runtime").payloadJson("{}").build());

        var failure = assertThrows(NotFoundException.class, () -> state.applyPerAttemptRevisitTransition(
                run.getId(), run.getResourceVersion(), source.getId(), null, "2", "on_rework", true,
                target.getPreAttemptSha(), target.getCheckpointRef(), selection, Map.of()));
        assertEquals("Node execution not found: " + missingId, failure.getMessage());
        assertTrue(Boolean.TRUE.equals(executions.findById(target.getId()).orElseThrow().getCurrentLine()));
        assertTrue(Boolean.TRUE.equals(executions.findById(source.getId()).orElseThrow().getCurrentLine()));
    }

    @Test
    void externalGateReworkContinuesFromWaitingRun() {
        RunEntity run = newRun("verify-file");
        NodeExecutionEntity target = successful(run, "create-file", 1, "checkpoint");
        NodeExecutionEntity source = nodeTx.createNodeExecution(
                run.getId(), "verify-file", "external_gate", 1);
        source.setStatus(NodeExecutionStatus.SUCCEEDED);
        source = executions.save(source);
        run.setStatus(RunStatus.WAITING_EXTERNAL_GATE);
        run = runs.save(run);

        RunEntity prepared = state.preparePerAttemptRevisit(run.getId(), source.getId());
        var selection = new RevisitWorkspaceService.RevisitSelection(
                target.getId(), target.getResourceVersion(), List.of(target.getId(), source.getId()));
        state.applyPerAttemptRevisitTransition(run.getId(), prepared.getResourceVersion(),
                source.getId(), null, "create-file", "on_rework", true,
                target.getPreAttemptSha(), target.getCheckpointRef(), selection, Map.of());

        assertEquals(RunStatus.RUNNING, runs.findById(run.getId()).orElseThrow().getStatus());
        assertEquals("create-file", runs.findById(run.getId()).orElseThrow().getCurrentNodeId());
        assertFalse(Boolean.TRUE.equals(executions.findById(source.getId()).orElseThrow().getCurrentLine()));
    }

    @Test
    void waitingExternalGateDoesNotPermitRevisitFromAnotherNodeKind() {
        RunEntity run = newRun("verify-file");
        NodeExecutionEntity source = nodeTx.createNodeExecution(
                run.getId(), "verify-file", "command", 1);
        source.setStatus(NodeExecutionStatus.SUCCEEDED);
        source = executions.save(source);
        run.setStatus(RunStatus.WAITING_EXTERNAL_GATE);
        run = runs.save(run);

        UUID sourceId = source.getId();
        UUID runId = run.getId();
        assertThrows(ConflictException.class,
                () -> state.preparePerAttemptRevisit(runId, sourceId));
    }

    @Test
    void interruptedExternalGateTransitionCrashesRunWithoutChangingSucceededSource() {
        RunEntity run = newRun("verify-file");
        NodeExecutionEntity source = nodeTx.createNodeExecution(
                run.getId(), "verify-file", "external_gate", 1);
        source.setStatus(NodeExecutionStatus.SUCCEEDED);
        source = executions.save(source);
        run.setStatus(RunStatus.WAITING_EXTERNAL_GATE);
        run = runs.save(run);

        state.markExternalGateTransitionCrashed(run.getId(), source.getId(),
                "on_rework workspace state is uncertain");

        RunEntity crashed = runs.findById(run.getId()).orElseThrow();
        assertEquals(RunStatus.CRASHED, crashed.getStatus());
        assertEquals("EXTERNAL_GATE_TRANSITION_INTERRUPTED", crashed.getErrorCode());
        assertEquals(NodeExecutionStatus.SUCCEEDED,
                executions.findById(source.getId()).orElseThrow().getStatus());
    }

    @Test
    void repeatedReworkKeepsHistoricalCheckpointsAndRejectsDuplicateTransition() {
        RunEntity run = newRun("2");
        NodeExecutionEntity first = successful(run, "2", 1, "first-sha");
        NodeExecutionEntity second = successful(run, "2", 2, "second-sha");
        NodeExecutionEntity sourceOne = nodeTx.createNodeExecution(run.getId(), "source", "command", 1);
        var firstSelection = new RevisitWorkspaceService.RevisitSelection(second.getId(),
                second.getResourceVersion(), List.of(second.getId(), sourceOne.getId()), List.of(
                        new RepositoryCheckpoint("main", "second-sha",
                                second.getCheckpointRef(), tempDir.resolve("main").toString())));
        state.applyPerAttemptRevisitTransition(run.getId(), run.getResourceVersion(), sourceOne.getId(), null,
                "2", "on_rework", false, second.getPreAttemptSha(), second.getCheckpointRef(),
                firstSelection, Map.of());

        NodeExecutionEntity third = successful(runs.findById(run.getId()).orElseThrow(), "2", 3, "third-sha");
        NodeExecutionEntity sourceTwo = nodeTx.createNodeExecution(run.getId(), "source", "command", 2);
        var secondSelection = new RevisitWorkspaceService.RevisitSelection(third.getId(),
                third.getResourceVersion(), List.of(third.getId(), sourceTwo.getId()), List.of(
                        new RepositoryCheckpoint("main", "third-sha",
                                third.getCheckpointRef(), tempDir.resolve("main").toString())));
        RunEntity refreshed = runs.findById(run.getId()).orElseThrow();
        state.applyPerAttemptRevisitTransition(run.getId(), refreshed.getResourceVersion(), sourceTwo.getId(), null,
                "2", "on_rework", false, third.getPreAttemptSha(), third.getCheckpointRef(),
                secondSelection, Map.of());

        assertTrue(Boolean.TRUE.equals(executions.findById(first.getId()).orElseThrow().getCurrentLine()));
        assertFalse(Boolean.TRUE.equals(executions.findById(second.getId()).orElseThrow().getCurrentLine()));
        assertFalse(Boolean.TRUE.equals(executions.findById(third.getId()).orElseThrow().getCurrentLine()));
        assertEquals("second-sha", executions.findById(second.getId()).orElseThrow().getPreAttemptSha());
        assertEquals("third-sha", executions.findById(third.getId()).orElseThrow().getPreAttemptSha());
        var latest = new JsonPayloads(objectMapper).parseMap(audits
                .findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(run.getId(), "revisit_requested")
                .orElseThrow().getPayloadJson());
        assertEquals(third.getId().toString(), String.valueOf(latest.get("target_execution_id")));
        assertEquals(2, audits.findByRunIdOrderBySequenceNoAsc(run.getId()).stream()
                .filter(event -> "revisit_workspace_restored".equals(event.getEventType())).count());
        assertThrows(ConflictException.class, () -> state.applyPerAttemptRevisitTransition(
                run.getId(), refreshed.getResourceVersion(), sourceTwo.getId(), null,
                "2", "on_rework", false, third.getPreAttemptSha(), third.getCheckpointRef(),
                secondSelection, Map.of()));
    }

    @Test
    void directDiscardRecordsRestoreAndRollbackAudits() {
        RunEntity run = newRun("2");
        NodeExecutionEntity target = successful(run, "2", 1, "checkpoint");
        NodeExecutionEntity source = nodeTx.createNodeExecution(run.getId(), "source", "command", 1);
        var selection = new RevisitWorkspaceService.RevisitSelection(target.getId(), target.getResourceVersion(),
                List.of(target.getId(), source.getId()), List.of(
                        new RepositoryCheckpoint("main", "checkpoint",
                                target.getCheckpointRef(), tempDir.resolve("main").toString())));

        state.applyPerAttemptRevisitTransition(run.getId(), run.getResourceVersion(), source.getId(), null,
                "2", "on_rework", false, target.getPreAttemptSha(), target.getCheckpointRef(), selection,
                Map.of("target_node_kind", "ai"));

        var restore = audits.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(
                run.getId(), "revisit_workspace_restored").orElseThrow();
        assertEquals("main", new JsonPayloads(objectMapper).parseMap(restore.getPayloadJson())
                .get("repositories") instanceof List<?> entries
                ? ((Map<?, ?>) entries.getFirst()).get("alias") : null);
        assertTrue(audits.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(
                run.getId(), "workspace_rollback_applied").isPresent());
    }

    @Test
    void gateFinalTransitionExcludesAnchorAndGateWithoutClearingCheckpoint() {
        RunEntity run = newRun("review");
        NodeExecutionEntity first = successful(run, "2", 1, "first-sha");
        NodeExecutionEntity target = successful(run, "2", 2, "second-sha");
        NodeExecutionEntity gateExecution = nodeTx.createNodeExecution(run.getId(), "review", "human_input", 1);
        gateExecution.setStatus(NodeExecutionStatus.WAITING_GATE);
        gateExecution = executions.save(gateExecution);
        run.setStatus(RunStatus.WAITING_GATE);
        run = runs.save(run);
        GateInstanceEntity gate = gates.save(GateInstanceEntity.builder().id(UUID.randomUUID())
                .runId(run.getId()).nodeExecutionId(gateExecution.getId()).nodeId("review")
                .gateKind(GateKind.HUMAN_INPUT).status(GateStatus.AWAITING_INPUT)
                .openedAt(Instant.now()).build());
        var selection = new RevisitWorkspaceService.RevisitSelection(target.getId(), target.getResourceVersion(),
                List.of(target.getId(), gateExecution.getId()));

        var command = new GateReworkTransitionCommand(
                run.getId(), gate.getId(), gateExecution.getId(), "review", "on_rework", "2", "ai",
                "tester", "manual", "redo", "try again", true, "new_session", "new_session",
                List.of(), "{}", target.getPreAttemptSha(), target.getCheckpointRef(), List.of(), List.of(),
                selection, gate.getResourceVersion(), gate.getStatus(), gate.getGateKind(),
                run.getResourceVersion(), gateExecution.getResourceVersion(), gateExecution.getNodeKind());
        state.commitGateReworkTransition(command, GateDecisionExecution.human("tester"));

        assertTrue(Boolean.TRUE.equals(executions.findById(first.getId()).orElseThrow().getCurrentLine()));
        assertFalse(Boolean.TRUE.equals(executions.findById(target.getId()).orElseThrow().getCurrentLine()));
        assertFalse(Boolean.TRUE.equals(executions.findById(gateExecution.getId()).orElseThrow().getCurrentLine()));
        assertEquals("second-sha", executions.findById(target.getId()).orElseThrow().getPreAttemptSha());
        assertEquals(GateStatus.REWORK_REQUESTED, gates.findById(gate.getId()).orElseThrow().getStatus());
        assertNotNull(audits.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(run.getId(), "revisit_requested")
                .orElseThrow().getPayloadJson());
        assertThrows(ConflictException.class,
                () -> state.commitGateReworkTransition(command, GateDecisionExecution.human("tester")));
    }

    private RunEntity newRun(String currentNodeId) {
        UUID id = UUID.randomUUID();
        return creation.createRun(id, ru.hgd.sdlc.runtime.support.RunTestProjects.activeProject(projects), "main", "test-flow", "{}", null,
                RunLaunchSource.RUN_CONSOLE, AiSessionMode.ISOLATED_ATTEMPT_SESSIONS, null,
                RunPublishMode.LOCAL, "work", RunPublishStatus.PENDING, RunPublishStatus.PENDING,
                RunPublishStatus.PENDING, currentNodeId, "test", null, null, "[]", null,
                "tester", Instant.now(), RunGateMode.REQUIRE_ALL_GATES, false, null,
                null, null, null, null, Map.of(), null, null, null, null);
    }

    private NodeExecutionEntity successful(RunEntity run, String nodeId, int attempt, String sha) {
        NodeExecutionEntity execution = nodeTx.createNodeExecution(run.getId(), nodeId, "ai", attempt);
        execution.setStatus(NodeExecutionStatus.SUCCEEDED);
        execution.setPreAttemptSha(sha);
        execution.setCheckpointRef("refs/checkpoints/attempt-" + execution.getId());
        return executions.save(execution);
    }
}
