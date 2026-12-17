package ru.hgd.sdlc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.List;
import java.util.UUID;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.service.RevisitOrchestrationService;
import ru.hgd.sdlc.domain.execution.RevisitDecision;
import ru.hgd.sdlc.domain.execution.ReworkSessionPolicy;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionAuditEventRepository;
import ru.hgd.sdlc.application.execution.support.CurrentRunLineService;
import ru.hgd.sdlc.application.execution.support.JsonPayloads;
import ru.hgd.sdlc.application.execution.support.GateReworkWorkspacePreparation;
import ru.hgd.sdlc.application.execution.support.RevisitWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunGitCommandRunner;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunArtifactCarryForwardService;
import ru.hgd.sdlc.application.execution.support.ReworkAuditSourceResolver;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.AttemptArtifactPolicy;
import ru.hgd.sdlc.application.catalog.workflow.result.NodeModel;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.AuditEventEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ConflictException;

class PerAttemptReworkIntegrationTest {
    @TempDir Path tempDir;
    private final ExecutionNodeExecutionRepository executions = mock(ExecutionNodeExecutionRepository.class);
    private final CurrentRunLineService currentLine = mock(CurrentRunLineService.class);
    private final ExecutionAuditEventRepository auditEvents = mock(ExecutionAuditEventRepository.class);
    private final RunGitCommandRunner git = mock(RunGitCommandRunner.class);
    private final RunRepositoryWorkspaceService repositories = mock(RunRepositoryWorkspaceService.class);
    private final RunEntity run = RunEntity.builder().id(UUID.randomUUID()).checkpointMode("PER_ATTEMPT").build();
    private final RunWorkspacePaths paths = mock(RunWorkspacePaths.class);
    private final RevisitWorkspaceService service = new RevisitWorkspaceService(
            executions, git, paths,
            new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper()), null, repositories, currentLine,
            auditEvents);

    @Test
    void freezeSelectsLatestActiveSuccessfulAttemptEvenWhenLaterAttemptFailed() {
        NodeExecutionEntity success = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("2").attemptNo(2).status(NodeExecutionStatus.SUCCEEDED).currentLine(true)
                .preAttemptSha("second-snapshot").checkpointRef("refs/checkpoints/attempt-2").build();
        NodeExecutionEntity failed = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("2").attemptNo(3).status(NodeExecutionStatus.FAILED).currentLine(true).build();
        when(executions.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(run.getId(), "2"))
                .thenReturn(Optional.of(failed));
        when(currentLine.latestActiveSucceeded(run.getId(), "2")).thenReturn(Optional.of(success));
        when(repositories.repositoriesForRun(run)).thenReturn(java.util.List.of());

        assertEquals(success.getId(), service.freezeRevisit(run, "2", true).executionId());
    }

    @Test
    void missingActiveSuccessConflictsBeforeGit() {
        when(currentLine.latestActiveSucceeded(run.getId(), "2")).thenReturn(Optional.empty());

        assertThrows(ConflictException.class, () -> service.freezeRevisit(run, "2", false));
        verifyNoInteractions(git);
    }

    @Test
    void missingCheckpointConflictsBeforeGit() {
        NodeExecutionEntity target = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("2").attemptNo(1).status(NodeExecutionStatus.SUCCEEDED).currentLine(true).build();
        when(currentLine.latestActiveSucceeded(run.getId(), "2")).thenReturn(Optional.of(target));

        assertThrows(ConflictException.class, () -> service.freezeRevisit(run, "2", false));
        verifyNoInteractions(git);
    }

    @Test
    void discardRestoresExactTreeAcrossRepositoriesAndRetainsAttemptRefs() throws Exception {
        Path primary = tempDir.resolve("main");
        Path secondary = tempDir.resolve("secondary");
        String primarySha = initializeRepo(primary);
        String secondarySha = initializeRepo(secondary);
        UUID targetId = UUID.randomUUID();
        NodeExecutionEntity target = NodeExecutionEntity.builder().id(targetId).runId(run.getId())
                .nodeId("2").attemptNo(2).status(NodeExecutionStatus.SUCCEEDED).currentLine(true)
                .preAttemptSha(primarySha).checkpointRef(ref("main", targetId))
                .build();
        UUID sourceId = UUID.randomUUID();
        run.setWorkBranch("work");
        git(primary, "git", "update-ref", ref("main", targetId), primarySha);
        git(secondary, "git", "update-ref", ref("secondary", targetId), secondarySha);
        Files.writeString(primary.resolve("content.txt"), "after");
        Files.writeString(secondary.resolve("content.txt"), "after");
        Files.writeString(primary.resolve("new-tracked.txt"), "new");
        git(primary, "git", "add", "new-tracked.txt");
        Files.writeString(primary.resolve("new-untracked.txt"), "new");
        Files.writeString(secondary.resolve("new-untracked.txt"), "new");
        when(currentLine.latestActiveSucceeded(run.getId(), "2")).thenReturn(Optional.of(target));
        String checkpointPayload = new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper()).toJson(
                java.util.Map.of("repositories", List.of(
                        java.util.Map.of("alias", "main", "pre_attempt_sha", primarySha,
                                "checkpoint_ref", ref("main", targetId)),
                        java.util.Map.of("alias", "secondary", "pre_attempt_sha", secondarySha,
                                "checkpoint_ref", ref("secondary", targetId)))));
        when(auditEvents.findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
                run.getId(), List.of("checkpoint_created", "checkpoint_loaded"), List.of(targetId))).thenReturn(List.of(
                AuditEventEntity.builder().runId(run.getId()).nodeExecutionId(targetId)
                        .eventType("checkpoint_created").payloadJson(checkpointPayload).build()));
        when(currentLine.activeSuffixInclusive(run.getId(), target.getId(), sourceId))
                .thenReturn(List.of(target.getId(), sourceId));
        when(executions.findById(target.getId())).thenReturn(Optional.of(target));
        when(repositories.repositoriesForRun(run)).thenReturn(List.of(
                new RunRepositoryWorkspace(run.getId(), "main", primary, null, "main", "work", primarySha),
                new RunRepositoryWorkspace(run.getId(), "secondary", secondary, null, "main", "work", secondarySha)));
        when(paths.resolveRunWorkspaceRoot(run)).thenReturn(tempDir);
        when(paths.resolveRunScopeRoot(tempDir)).thenReturn(tempDir.resolve(".hgsdlc"));
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked") List<String> command = invocation.getArgument(1);
            Path directory = invocation.getArgument(2);
            Process process = new ProcessBuilder(command).directory(directory.toFile()).start();
            String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            return new CommandResult(process.waitFor(), stdout, stderr, "", "");
        }).when(git).runGitCommand(any(), anyList(), any(), any(), any());

        var frozen = service.freezeRevisit(run, "2", false);
        var prepared = service.prepareRevisit(run, sourceId, "2", false, frozen);

        assertEquals(List.of(targetId, sourceId), prepared.selection().excludedExecutionIds());
        assertEquals("before", Files.readString(primary.resolve("content.txt")));
        assertEquals("before", Files.readString(secondary.resolve("content.txt")));
        assertFalse(Files.exists(primary.resolve("new-tracked.txt")));
        assertFalse(Files.exists(primary.resolve("new-untracked.txt")));
        assertFalse(Files.exists(secondary.resolve("new-untracked.txt")));
        assertEquals(primarySha, git(primary, "git", "rev-parse", "HEAD").trim());
        assertEquals(secondarySha, git(secondary, "git", "rev-parse", "HEAD").trim());
        assertEquals("work", git(primary, "git", "branch", "--show-current").trim());
        assertEquals(primarySha, git(primary, "git", "rev-parse", ref("main", targetId)).trim());
        assertEquals(secondarySha, git(secondary, "git", "rev-parse", ref("secondary", targetId)).trim());

        Files.writeString(primary.resolve("content.txt"), "keep");
        Files.writeString(secondary.resolve("content.txt"), "keep");
        var keepFrozen = service.freezeRevisit(run, "2", true);
        service.prepareRevisit(run, sourceId, "2", true, keepFrozen);
        assertEquals("keep", Files.readString(primary.resolve("content.txt")));
        assertEquals("keep", Files.readString(secondary.resolve("content.txt")));

        git(secondary, "git", "add", "content.txt");
        git(secondary, "git", "commit", "-m", "tampered ref target");
        String movedSha = git(secondary, "git", "rev-parse", "HEAD").trim();
        git(secondary, "git", "update-ref", ref("secondary", targetId), movedSha);
        assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class,
                () -> service.freezeRevisit(run, "2", true));
        git(secondary, "git", "update-ref", ref("secondary", targetId), secondarySha);
        var frozenBeforeMove = service.freezeRevisit(run, "2", true);
        git(secondary, "git", "update-ref", ref("secondary", targetId), movedSha);
        assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class,
                () -> service.prepareRevisit(run, sourceId, "2", true, frozenBeforeMove));
        String loadedPayload = new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper()).toJson(
                java.util.Map.of("repositories", List.of(
                        java.util.Map.of("alias", "main", "pre_attempt_sha", primarySha,
                                "checkpoint_ref", ref("main", targetId)),
                        java.util.Map.of("alias", "secondary", "pre_attempt_sha", movedSha,
                                "checkpoint_ref", ref("secondary", targetId)))));
        when(auditEvents.findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
                run.getId(), List.of("checkpoint_created", "checkpoint_loaded"), List.of(targetId))).thenReturn(List.of(
                AuditEventEntity.builder().runId(run.getId()).nodeExecutionId(targetId)
                        .eventType("checkpoint_created").payloadJson(checkpointPayload).build(),
                AuditEventEntity.builder().runId(run.getId()).nodeExecutionId(targetId)
                        .eventType("checkpoint_loaded").payloadJson(loadedPayload).build()));
        assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class,
                () -> service.freezeRevisit(run, "2", true));
    }

    @Test
    void failedFinalTransitionKeepsRestoredCheckpointForSafeRetry() throws Exception {
        Path primary = tempDir.resolve("main");
        String checkpointSha = initializeRepo(primary);
        UUID targetId = UUID.randomUUID();
        UUID sourceId = UUID.randomUUID();
        String checkpointRef = ref("main", targetId);
        git(primary, "git", "update-ref", checkpointRef, checkpointSha);
        Files.writeString(primary.resolve("content.txt"), "after first execution");
        run.setWorkBranch("work");
        run.setFlowSnapshotJson("{\"nodes\":[{\"id\":\"2\",\"node_kind\":\"command\"}]}");
        NodeExecutionEntity target = NodeExecutionEntity.builder().id(targetId).runId(run.getId())
                .nodeId("2").attemptNo(2).status(NodeExecutionStatus.SUCCEEDED).currentLine(true)
                .preAttemptSha(checkpointSha).checkpointRef(checkpointRef).build();
        when(currentLine.latestActiveSucceeded(run.getId(), "2")).thenReturn(Optional.of(target));
        when(currentLine.activeSuffixInclusive(run.getId(), targetId, sourceId))
                .thenReturn(List.of(targetId, sourceId));
        when(executions.findById(targetId)).thenReturn(Optional.of(target));
        when(repositories.repositoriesForRun(run)).thenReturn(List.of(
                new RunRepositoryWorkspace(run.getId(), "main", primary, null, "main", "work", checkpointSha)));
        when(paths.resolveRunWorkspaceRoot(run)).thenReturn(tempDir);
        when(paths.resolveRunScopeRoot(tempDir)).thenReturn(tempDir.resolve(".hgsdlc"));
        String payload = new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper()).toJson(
                java.util.Map.of("repositories", List.of(java.util.Map.of("alias", "main",
                        "pre_attempt_sha", checkpointSha, "checkpoint_ref", checkpointRef))));
        when(auditEvents.findByRunIdAndEventTypeInAndNodeExecutionIdInOrderBySequenceNoAsc(
                run.getId(), List.of("checkpoint_created", "checkpoint_loaded"), List.of(targetId))).thenReturn(List.of(
                AuditEventEntity.builder().runId(run.getId()).nodeExecutionId(targetId)
                        .eventType("checkpoint_created").payloadJson(payload).build()));
        doAnswer(invocation -> {
            @SuppressWarnings("unchecked") List<String> command = invocation.getArgument(1);
            Path directory = invocation.getArgument(2);
            Process process = new ProcessBuilder(command).directory(directory.toFile()).start();
            String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            return new CommandResult(process.waitFor(), stdout, stderr, "", "");
        }).when(git).runGitCommand(any(), anyList(), any(), any(), any());
        RunStateTxService state = mock(RunStateTxService.class);
        when(state.preparePerAttemptRevisit(run.getId(), sourceId)).thenReturn(run);
        when(state.applyPerAttemptRevisitTransition(org.mockito.Mockito.eq(run.getId()),
                org.mockito.ArgumentMatchers.anyLong(), org.mockito.Mockito.eq(sourceId),
                org.mockito.Mockito.isNull(), org.mockito.Mockito.eq("2"), org.mockito.Mockito.eq("on_rework"),
                org.mockito.Mockito.eq(false), org.mockito.Mockito.eq(checkpointSha),
                org.mockito.Mockito.eq(checkpointRef), org.mockito.Mockito.any(), org.mockito.Mockito.anyMap()))
                .thenThrow(new ConflictException("DB version changed after Git restore")).thenReturn(run);
        RevisitOrchestrationService orchestration = new RevisitOrchestrationService(
                new GateReworkWorkspacePreparation(new com.fasterxml.jackson.databind.ObjectMapper(), service),
                service, state, mock(AuditTxService.class),
                new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper()));
        RevisitDecision decision = new RevisitDecision("source", "on_rework", "2", false,
                ReworkSessionPolicy.NEW_SESSION, "redo", null);

        assertThrows(ConflictException.class, () -> orchestration.revisit(run, sourceId, null, decision));
        assertEquals("before", Files.readString(primary.resolve("content.txt")));
        assertEquals(checkpointSha, git(primary, "git", "rev-parse", checkpointRef).trim());
        assertTrue(target.getCurrentLine());

        Files.writeString(primary.resolve("content.txt"), "after retryable failure");
        orchestration.revisit(run, sourceId, null, decision);
        assertEquals("before", Files.readString(primary.resolve("content.txt")));
        assertEquals(checkpointSha, git(primary, "git", "rev-parse", checkpointRef).trim());
        org.mockito.Mockito.verify(state, org.mockito.Mockito.times(2))
                .applyPerAttemptRevisitTransition(org.mockito.Mockito.eq(run.getId()),
                        org.mockito.ArgumentMatchers.anyLong(), org.mockito.Mockito.eq(sourceId),
                        org.mockito.Mockito.isNull(), org.mockito.Mockito.eq("2"), org.mockito.Mockito.eq("on_rework"),
                        org.mockito.Mockito.eq(false), org.mockito.Mockito.eq(checkpointSha),
                        org.mockito.Mockito.eq(checkpointRef), org.mockito.Mockito.any(), org.mockito.Mockito.anyMap());
    }

    @Test
    void keepCarriesRunArtifactFromPinnedExcludedTarget() throws Exception {
        UUID targetId = UUID.randomUUID();
        NodeExecutionEntity target = NodeExecutionEntity.builder().id(targetId).runId(run.getId())
                .nodeId("2").attemptNo(2).status(NodeExecutionStatus.SUCCEEDED).currentLine(false).build();
        NodeExecutionEntity next = NodeExecutionEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .nodeId("2").attemptNo(3).status(NodeExecutionStatus.RUNNING).currentLine(true).build();
        ReworkAuditSourceResolver source = mock(ReworkAuditSourceResolver.class);
        ArtifactPathResolver artifactPaths = mock(ArtifactPathResolver.class);
        WorkspacePort workspace = mock(WorkspacePort.class);
        Path targetPath = tempDir.resolve("target-artifact.txt");
        Path newPath = tempDir.resolve("new-artifact.txt");
        when(source.forAttempt(run, "2", next))
                .thenReturn(Optional.of(new ReworkAuditSourceResolver.Source(targetId, true, "new_session")));
        when(executions.findById(targetId)).thenReturn(Optional.of(target));
        when(artifactPaths.defaultScope("run")).thenReturn("run");
        when(artifactPaths.resolveProducedArtifactPath(run, target, "run", "artifact.txt"))
                .thenReturn(targetPath);
        when(artifactPaths.resolveProducedArtifactPath(run, next, "run", "artifact.txt"))
                .thenReturn(newPath);
        when(workspace.exists(targetPath)).thenReturn(true);
        NodeModel node = NodeModel.builder().id("2")
                .producedArtifacts(List.of(PathRequirement.builder().scope("run")
                        .path("artifact.txt").required(true).build())).build();
        RunArtifactCarryForwardService carry = new RunArtifactCarryForwardService(
                executions, artifactPaths, paths, workspace, source);

        carry.carryForwardRunScopedProducedArtifacts(run, node, next, AttemptArtifactPolicy.reworkKeep());

        verify(workspace).copy(org.mockito.Mockito.eq(targetPath), org.mockito.Mockito.eq(newPath),
                org.mockito.Mockito.<java.nio.file.CopyOption>any());
    }

    @Test
    void directCommandReworkUsesAtomicPerAttemptTransition() {
        RevisitWorkspaceService workspace = mock(RevisitWorkspaceService.class);
        RunStateTxService state = mock(RunStateTxService.class);
        AuditTxService audit = mock(AuditTxService.class);
        JsonPayloads payloads = new JsonPayloads(new com.fasterxml.jackson.databind.ObjectMapper());
        RevisitOrchestrationService orchestration = new RevisitOrchestrationService(
                new GateReworkWorkspacePreparation(new com.fasterxml.jackson.databind.ObjectMapper(), workspace),
                workspace, state, audit, payloads);
        run.setFlowSnapshotJson("{\"nodes\":[{\"id\":\"2\",\"node_kind\":\"command\"}]}");
        UUID sourceId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        var selection = new RevisitWorkspaceService.RevisitSelection(targetId, 0,
                List.of(targetId, sourceId));
        when(state.preparePerAttemptRevisit(run.getId(), sourceId)).thenReturn(run);
        when(workspace.apply(run, sourceId, "2", true)).thenReturn(
                new RevisitWorkspaceService.RevisitWorkspaceResult("sha", "ref", List.of(), List.of(), selection));

        orchestration.revisit(run, sourceId, null,
                new RevisitDecision("source", "on_rework", "2", true,
                        ReworkSessionPolicy.NEW_SESSION, "redo", null));

        verify(state).applyPerAttemptRevisitTransition(org.mockito.Mockito.eq(run.getId()),
                org.mockito.Mockito.eq(run.getResourceVersion()), org.mockito.Mockito.eq(sourceId),
                org.mockito.Mockito.isNull(), org.mockito.Mockito.eq("2"),
                org.mockito.Mockito.eq("on_rework"), org.mockito.Mockito.eq(true),
                org.mockito.Mockito.eq("sha"), org.mockito.Mockito.eq("ref"),
                org.mockito.Mockito.eq(selection), org.mockito.Mockito.anyMap());
        verify(state, never()).applyTransition(any(), any(), any(), any(), any(), any());
    }

    private String ref(String alias, UUID executionId) {
        return "refs/hgdlc/checkpoints/" + run.getId() + "/2/" + alias + "/attempt-" + executionId;
    }

    private String initializeRepo(Path repo) throws Exception {
        Files.createDirectories(repo);
        git(repo, "git", "init", "-b", "work");
        git(repo, "git", "config", "user.name", "Test");
        git(repo, "git", "config", "user.email", "test@example.com");
        Files.writeString(repo.resolve("content.txt"), "before", StandardCharsets.UTF_8);
        git(repo, "git", "add", ".");
        git(repo, "git", "commit", "-m", "snapshot");
        return git(repo, "git", "rev-parse", "HEAD").trim();
    }

    private String git(Path repo, String... command) throws Exception {
        Process process = new ProcessBuilder(command).directory(repo.toFile()).start();
        String stdout = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String stderr = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) throw new AssertionError(String.join(" ", command) + ": " + stderr);
        return stdout;
    }
}
