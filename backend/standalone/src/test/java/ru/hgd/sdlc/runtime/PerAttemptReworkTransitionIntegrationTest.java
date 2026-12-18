package ru.hgd.sdlc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.NodeExecutionTxService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunNodeTransitionTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.port.out.OwnedRunCreationRepository;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Identity;
import ru.hgd.sdlc.application.execution.port.out.WorkerRegistryRepository.Registration;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.CurrentRunLineService;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RevisitCheckpoint.RepositoryCheckpoint;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunArtifactCarryForwardService;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicyResolver;
import ru.hgd.sdlc.application.execution.support.ReworkAuditSourceResolver;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.catalog.workflow.result.HandlerConfig;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.ReworkSessionPolicy;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

@SpringBootTest(classes = ru.hgd.sdlc.bootstrap.HgdSdlcApplication.class)
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class PerAttemptReworkTransitionIntegrationTest {
    @Autowired ru.hgd.sdlc.application.project.port.out.ProjectRepository projects;
    @TempDir Path tempDir;
    @Autowired RunNodeTransitionTxService state;
    @Autowired OwnedRunCreationRepository creation;
    @Autowired WorkerRegistryRepository registry;
    @Autowired RunWorkerQueueRepository queue;
    @Autowired PlatformTransactionManager transactions;
    @Autowired JdbcTemplate jdbc;
    @Autowired RunRepositoryRepository runRepositories;
    @Autowired RunRepositoryWorkspaceService repositoryWorkspaces;
    @Autowired CurrentRunLineService currentLine;
    @Autowired AuditTxService audit;
    @Autowired NodeExecutionTxService nodeTx;
    @Autowired ExecutionNodeExecutionRepository executions;
    @Autowired ExecutionRunRepository runs;
    @Autowired ExecutionAuditEventRepository audits;
    @Autowired ObjectMapper objectMapper;
    @Autowired ReworkAuditSourceResolver reworkSources;
    @Autowired AttemptArtifactPolicyResolver policyResolver;
    @Autowired RunArtifactCarryForwardService carryForward;
    @Autowired RunWorkspacePaths workspacePaths;
    private Identity owner;

    @BeforeEach
    void registerOwner() {
        owner = new Identity("revisit-fixture-" + UUID.randomUUID(), UUID.randomUUID());
        assertTrue(registry.insertStarting(new Registration(owner, URI.create("http://worker.invalid"),
                tempDir.toString(), "revisit-fixture", 2)));
        long revision = jdbc.queryForObject("""
                SELECT CAST(setting_value AS BIGINT) FROM system_settings WHERE setting_key='_internal.settings_revision'
                """, Long.class);
        assertTrue(registry.recordSettingsApplied(owner, revision, 2));
        assertTrue(registry.markReady(owner, revision));
    }

    @Test
    void directReworkExcludesAnchorAndSuffixAtomicallyAndAuditsPinnedTarget() throws Exception {
        RunEntity run = newRun("source", "2", true, "command");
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

        RunWork work = work(run.getId());
        assertTrue(completeRevisit(work, target, true, selection));
        assertFalse(completeRevisit(work, target, true, selection));
        assertEquals(NodeExecutionStatus.SUCCEEDED, executions.findById(source.getId()).orElseThrow().getStatus());
        assertEquals(RunStatus.QUEUED, runs.findById(run.getId()).orElseThrow().getStatus());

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
        RunEntity run = newRun("source", "2", true, "command");
        NodeExecutionEntity target = successful(run, "2", 1, "checkpoint");
        NodeExecutionEntity source = nodeTx.createNodeExecution(run.getId(), "source", "command", 1);
        var selection = new RevisitWorkspaceService.RevisitSelection(target.getId(), target.getResourceVersion(),
                List.of(target.getId(), source.getId()));
        NodeExecutionEntity late = nodeTx.createNodeExecution(run.getId(), "late", "command", 1);

        assertThrows(ConflictException.class, () -> completeRevisit(work(run.getId()), target, true, selection));
        assertTrue(Boolean.TRUE.equals(executions.findById(late.getId()).orElseThrow().getCurrentLine()));
        assertTrue(Boolean.TRUE.equals(executions.findById(target.getId()).orElseThrow().getCurrentLine()));
    }

    @Test
    void directTransitionRejectsMissingLaterExecutionAndLeavesCurrentLineIntact() {
        RunEntity run = newRun("source", "2", true, "command");
        NodeExecutionEntity target = successful(run, "2", 1, "checkpoint");
        NodeExecutionEntity source = nodeTx.createNodeExecution(run.getId(), "source", "command", 1);
        var selection = new RevisitWorkspaceService.RevisitSelection(target.getId(), target.getResourceVersion(),
                List.of(target.getId(), source.getId()));
        UUID missingId = UUID.randomUUID();
        audits.save(AuditEventEntity.builder().id(UUID.randomUUID()).runId(run.getId()).nodeExecutionId(missingId)
                .eventType("node_execution_started").eventTime(Instant.now())
                .actorType(ActorType.SYSTEM).actorId("runtime").payloadJson("{}").build());

        var failure = assertThrows(NotFoundException.class,
                () -> completeRevisit(work(run.getId()), target, true, selection));
        assertEquals("Node execution not found: " + missingId, failure.getMessage());
        assertTrue(Boolean.TRUE.equals(executions.findById(target.getId()).orElseThrow().getCurrentLine()));
        assertTrue(Boolean.TRUE.equals(executions.findById(source.getId()).orElseThrow().getCurrentLine()));
    }

    @Test
    void externalGateReworkContinuesFromWaitingRun() {
        RunEntity run = newRun("verify-file", "create-file", true, "external_gate");
        NodeExecutionEntity target = successful(run, "create-file", 1, "checkpoint");
        NodeExecutionEntity source = nodeTx.createNodeExecution(run.getId(), "verify-file", "external_gate", 1);
        source.setStatus(NodeExecutionStatus.WAITING_EXTERNAL_GATE);
        executions.save(source);
        setRunState(run.getId(), "verify-file", RunStatus.WAITING_EXTERNAL_GATE);
        RunWork work = work(run.getId());
        var selection = new RevisitWorkspaceService.RevisitSelection(target.getId(), target.getResourceVersion(),
                List.of(target.getId(), source.getId()));

        assertTrue(completeExternalRework(work, target, selection));
        assertEquals(RunStatus.QUEUED, runs.findById(run.getId()).orElseThrow().getStatus());
        assertEquals("create-file", runs.findById(run.getId()).orElseThrow().getCurrentNodeId());
        var completed = executions.findById(source.getId()).orElseThrow();
        assertEquals(NodeExecutionStatus.SUCCEEDED, completed.getStatus());
        assertFalse(Boolean.TRUE.equals(completed.getCurrentLine()));
        assertFalse(Boolean.TRUE.equals(executions.findById(target.getId()).orElseThrow().getCurrentLine()));
    }

    @Test
    void waitingExternalGateDoesNotPermitRevisitFromAnotherNodeKind() {
        RunEntity run = newRun("verify-file", "create-file", true, "command");
        NodeExecutionEntity target = successful(run, "create-file", 1, "checkpoint");
        NodeExecutionEntity source = nodeTx.createNodeExecution(run.getId(), "verify-file", "command", 1);
        source.setStatus(NodeExecutionStatus.WAITING_EXTERNAL_GATE);
        executions.save(source);
        setRunState(run.getId(), "verify-file", RunStatus.WAITING_EXTERNAL_GATE);
        var selection = new RevisitWorkspaceService.RevisitSelection(target.getId(), target.getResourceVersion(),
                List.of(target.getId(), source.getId()));

        assertFalse(completeExternalRework(work(run.getId()), target, selection));
        assertEquals(RunStatus.WAITING_EXTERNAL_GATE, runs.findById(run.getId()).orElseThrow().getStatus());
        assertTrue(executions.findById(target.getId()).orElseThrow().getCurrentLine());
        assertTrue(executions.findById(source.getId()).orElseThrow().getCurrentLine());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void interruptedExternalGateTransitionCrashesRunAndOnlyItsOpenAttempt(boolean waiting) {
        RunEntity run = newRun("verify-file", "create-file", true, "external_gate");
        NodeExecutionEntity source = nodeTx.createNodeExecution(run.getId(), "verify-file", "external_gate", 1);
        source.setStatus(waiting ? NodeExecutionStatus.WAITING_EXTERNAL_GATE : NodeExecutionStatus.SUCCEEDED);
        executions.save(source);
        setRunState(run.getId(), "verify-file", RunStatus.WAITING_EXTERNAL_GATE);
        RunWork work = work(run.getId());

        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            assertTrue(queue.lockForTransition(work, RunStatus.WAITING_EXTERNAL_GATE));
            state.markExternalGateTransitionCrashed(runs.findById(run.getId()).orElseThrow(), source.getId(),
                    "on_rework workspace state is uncertain");
        });

        RunEntity crashed = runs.findById(run.getId()).orElseThrow();
        assertEquals(RunStatus.CRASHED, crashed.getStatus());
        assertEquals("EXTERNAL_GATE_TRANSITION_INTERRUPTED", crashed.getErrorCode());
        var stored = executions.findById(source.getId()).orElseThrow();
        assertEquals(waiting ? NodeExecutionStatus.CRASHED : NodeExecutionStatus.SUCCEEDED, stored.getStatus());
        if (waiting) assertEquals("EXTERNAL_GATE_TRANSITION_INTERRUPTED", stored.getErrorCode());
    }

    @Test
    void repeatedReworkKeepsHistoricalCheckpointsAndRejectsDuplicateTransition() {
        RunEntity run = newRun("source", "2", false, "command");
        NodeExecutionEntity first = successful(run, "2", 1, "first-sha");
        NodeExecutionEntity second = successful(run, "2", 2, "second-sha");
        NodeExecutionEntity sourceOne = nodeTx.createNodeExecution(run.getId(), "source", "command", 1);
        var firstSelection = new RevisitWorkspaceService.RevisitSelection(second.getId(),
                second.getResourceVersion(), List.of(second.getId(), sourceOne.getId()), List.of(
                        new RepositoryCheckpoint("main", "second-sha",
                                second.getCheckpointRef(), tempDir.resolve("main").toString())));
        assertTrue(completeRevisit(work(run.getId()), second, false, firstSelection));

        NodeExecutionEntity third = successful(runs.findById(run.getId()).orElseThrow(), "2", 3, "third-sha");
        setRunState(run.getId(), "source", RunStatus.RUNNING);
        NodeExecutionEntity sourceTwo = nodeTx.createNodeExecution(run.getId(), "source", "command", 2);
        var secondSelection = new RevisitWorkspaceService.RevisitSelection(third.getId(),
                third.getResourceVersion(), List.of(third.getId(), sourceTwo.getId()), List.of(
                        new RepositoryCheckpoint("main", "third-sha",
                                third.getCheckpointRef(), tempDir.resolve("main").toString())));
        RunWork refreshed = work(run.getId());
        assertTrue(completeRevisit(refreshed, third, false, secondSelection));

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
        assertFalse(completeRevisit(refreshed, third, false, secondSelection));
    }

    @Test
    void directDiscardRecordsRestoreAndRollbackAudits() {
        RunEntity run = newRun("source", "2", false, "command");
        NodeExecutionEntity target = successful(run, "2", 1, "checkpoint");
        NodeExecutionEntity source = nodeTx.createNodeExecution(run.getId(), "source", "command", 1);
        var selection = new RevisitWorkspaceService.RevisitSelection(target.getId(), target.getResourceVersion(),
                List.of(target.getId(), source.getId()), List.of(
                        new RepositoryCheckpoint("main", "checkpoint",
                                target.getCheckpointRef(), tempDir.resolve("main").toString())));

        assertTrue(completeRevisit(work(run.getId()), target, false, selection));

        var restore = audits.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(
                run.getId(), "revisit_workspace_restored").orElseThrow();
        assertEquals("main", new JsonPayloads(objectMapper).parseMap(restore.getPayloadJson())
                .get("repositories") instanceof List<?> entries
                ? ((Map<?, ?>) entries.getFirst()).get("alias") : null);
        assertTrue(audits.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(
                run.getId(), "workspace_rollback_applied").isPresent());
    }

    @Test
    void failedFinalTransitionKeepsRestoredCheckpointForSafeRetry() throws Exception {
        RunEntity run = newRun("source", "2", false, "command");
        Path primary = Files.createDirectories(Path.of(run.getWorkspaceRoot()).resolve("main"));
        git(primary, "git", "init", "-b", "work");
        git(primary, "git", "config", "user.name", "Test");
        git(primary, "git", "config", "user.email", "test@example.com");
        Files.writeString(primary.resolve("content.txt"), "before");
        git(primary, "git", "add", ".");
        git(primary, "git", "commit", "-m", "checkpoint");
        String sha = git(primary, "git", "rev-parse", "HEAD");
        NodeExecutionEntity target = successful(run, "2", 1, sha);
        git(primary, "git", "update-ref", target.getCheckpointRef(), sha);
        Instant now = Instant.now();
        runRepositories.saveAll(List.of(RunRepositoryEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .alias("main").repoUrl(primary.toUri().toString()).targetBranch("main").workBranch("work")
                .baseHeadSha(sha).createdAt(now).updatedAt(now).build()));
        audit.appendAudit(run.getId(), target.getId(), null, "checkpoint_created", ActorType.SYSTEM, "runtime",
                Map.of("repositories", List.of(Map.of("alias", "main", "pre_attempt_sha", sha,
                        "checkpoint_ref", target.getCheckpointRef()))));
        NodeExecutionEntity source = nodeTx.createNodeExecution(run.getId(), "source", "command", 1);
        Files.writeString(primary.resolve("content.txt"), "first modification");
        RunGitCommandRunner gitRunner = mock(RunGitCommandRunner.class);
        doAnswer(call -> {
            List<String> command = call.getArgument(1);
            Path directory = call.getArgument(2);
            Process process = new ProcessBuilder(command).directory(directory.toFile()).start();
            String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            return new CommandResult(process.waitFor(), stdout, stderr, "", "");
        }).when(gitRunner).runGitCommand(any(), anyList(), any(), any(), any());
        var workspace = new RevisitWorkspaceService(executions, gitRunner, workspacePaths,
                new JsonPayloads(objectMapper), audit, repositoryWorkspaces, currentLine, audits);
        RunWork stale = work(run.getId());
        var prepared = workspace.prepareOwnedRevisit(run, source.getId(), "2", false);
        assertEquals("before", Files.readString(primary.resolve("content.txt")));
        jdbc.update("UPDATE runs SET resource_version=resource_version+1 WHERE id=?", run.getId());
        assertFalse(state.completeOwnedRevisit(stale, decision(stale, target, false), "ai", prepared, null));
        assertTrue(executions.findById(target.getId()).orElseThrow().getCurrentLine());
        assertTrue(executions.findById(source.getId()).orElseThrow().getCurrentLine());
        assertEquals(NodeExecutionStatus.RUNNING, executions.findById(source.getId()).orElseThrow().getStatus());
        assertTrue(audits.findFirstByRunIdAndEventTypeOrderBySequenceNoDesc(run.getId(), "revisit_requested").isEmpty());
        assertEquals(sha, git(primary, "git", "rev-parse", target.getCheckpointRef()));

        Files.writeString(primary.resolve("content.txt"), "second modification");
        RunEntity refreshed = runs.findById(run.getId()).orElseThrow();
        RunWork current = work(run.getId());
        var retry = workspace.prepareOwnedRevisit(refreshed, source.getId(), "2", false);
        assertTrue(state.completeOwnedRevisit(current, decision(current, target, false), "ai", retry, null));
        assertEquals("before", Files.readString(primary.resolve("content.txt")));
        assertEquals(sha, git(primary, "git", "rev-parse", target.getCheckpointRef()));
        assertFalse(executions.findById(target.getId()).orElseThrow().getCurrentLine());
        assertFalse(executions.findById(source.getId()).orElseThrow().getCurrentLine());
        assertEquals("2", runs.findById(run.getId()).orElseThrow().getCurrentNodeId());
        assertEquals(1, audits.findByRunIdOrderBySequenceNoAsc(run.getId()).stream()
                .filter(event -> "revisit_requested".equals(event.getEventType())).count());
    }

    private RunEntity newRun(String sourceNode, String targetNode, boolean keepChanges, String sourceKind) {
        UUID id = UUID.randomUUID();
        var flow = FlowModel.builder().nodes(List.of(
                NodeModel.builder().id(targetNode).nodeKind("ai").type("ai").build(),
                NodeModel.builder().id(sourceNode).nodeKind(sourceKind).type(sourceKind)
                        .handlers(Map.of("on_rework", HandlerConfig.builder().transition(targetNode)
                                .keepChanges(keepChanges).sessionPolicy("new_session").build())).build())).build();
        var run = RunEntity.builder().id(id).projectId(ru.hgd.sdlc.runtime.support.RunTestProjects.activeProject(projects))
                .targetBranch("main").flowCanonicalName("test-flow@1").flowSnapshotJson(new JsonPayloads(objectMapper).toJson(flow))
                .checkpointMode("PER_ATTEMPT").workBranch("work").status(RunStatus.RUNNING).currentNodeId(sourceNode)
                .featureRequest("test").createdBy("tester").createdAt(Instant.now())
                .workspaceRoot(tempDir.resolve("runs").resolve(id.toString()).toString()).build();
        new TransactionTemplate(transactions).executeWithoutResult(status -> creation.insertRun(run, owner.workerId()));
        return runs.findById(id).orElseThrow();
    }

    private void setRunState(UUID runId, String node, RunStatus status) {
        var run = runs.findById(runId).orElseThrow();
        run.setCurrentNodeId(node);
        run.setStatus(status);
        runs.save(run);
    }

    private RunWork work(UUID runId) {
        return queue.findOwnedRun(owner, runId).orElseThrow().fence();
    }

    private RevisitDecision decision(RunWork work, NodeExecutionEntity target, boolean keepChanges) {
        return new RevisitDecision(work.nodeId(), "on_rework", target.getNodeId(), keepChanges,
                ReworkSessionPolicy.NEW_SESSION, "redo", null);
    }

    private RevisitWorkspaceService.PreparedRevisit prepared(NodeExecutionEntity target,
            RevisitWorkspaceService.RevisitSelection selection) {
        return new RevisitWorkspaceService.PreparedRevisit(target.getPreAttemptSha(), target.getCheckpointRef(),
                List.of(), List.of(), selection);
    }

    private boolean completeRevisit(RunWork work, NodeExecutionEntity target, boolean keepChanges,
            RevisitWorkspaceService.RevisitSelection selection) {
        return state.completeOwnedRevisit(work, decision(work, target, keepChanges), "ai", prepared(target, selection), null);
    }

    private boolean completeExternalRework(RunWork work, NodeExecutionEntity target,
            RevisitWorkspaceService.RevisitSelection selection) {
        return Boolean.TRUE.equals(new TransactionTemplate(transactions).execute(status -> {
            if (!queue.lockForTransition(work, RunStatus.WAITING_EXTERNAL_GATE)) return false;
            return state.completeOwnedExternalGate(runs.findById(work.runId()).orElseThrow(), work,
                    "on_rework", target.getNodeId(), "{}", null, null, decision(work, target, true), prepared(target, selection));
        }));
    }

    private String git(Path directory, String... command) throws Exception {
        Process process = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), output);
        return output.trim();
    }

    private NodeExecutionEntity successful(RunEntity run, String nodeId, int attempt, String sha) {
        NodeExecutionEntity execution = nodeTx.createNodeExecution(run.getId(), nodeId, "ai", attempt);
        execution.setStatus(NodeExecutionStatus.SUCCEEDED);
        execution.setPreAttemptSha(sha);
        execution.setCheckpointRef("refs/hgdlc/checkpoints/" + run.getId() + "/" + nodeId + "/main/attempt-" + execution.getId());
        return executions.save(execution);
    }
}
