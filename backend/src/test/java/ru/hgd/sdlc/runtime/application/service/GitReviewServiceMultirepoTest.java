package ru.hgd.sdlc.runtime.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
import ru.hgd.sdlc.application.execution.result.GitChangeEntry;
import ru.hgd.sdlc.application.execution.service.GitReviewService;
import ru.hgd.sdlc.application.execution.service.RunGitReviewCore;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspace;
import ru.hgd.sdlc.application.execution.support.RunRepositoryWorkspaceService;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.auth.GlobalRole;
import ru.hgd.sdlc.domain.auth.User;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class GitReviewServiceMultirepoTest {
    private static final String MAIN_REVIEW_SHA = "1111111111111111111111111111111111111111";
    private static final String FRONT_REVIEW_SHA = "2222222222222222222222222222222222222222";
    private static final String BACK_TAKEOVER_HEAD_SHA = "3333333333333333333333333333333333333333";

    @Test
    void gateChangesAreGroupedByRepositoryAlias() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        RunGitReviewCore gitReviewCore = Mockito.mock(RunGitReviewCore.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);

        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                runWorkspacePaths,
                branchSync(),
                artifactVersionRepository,
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService
        , null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot("/tmp/run-" + runId)
                .flowSnapshotJson(objectMapper.writeValueAsString(Map.of(
                        "nodes", List.of(Map.of("id", "review-node"))
                )))
                .baseHeadSha("base")
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .openedAt(Instant.parse("2026-07-11T12:00:00Z"))
                .build();
        User admin = User.builder()
                .id(UUID.randomUUID())
                .username("admin")
                .displayName("Admin")
                .globalRole(GlobalRole.ADMIN)
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.parse("2026-07-11T12:00:00Z"))
                .build();
        RunRepositoryWorkspace main = repository(run, "main");
        RunRepositoryWorkspace frontend = repository(run, "frontend");

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId)).thenReturn(List.of());
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(main, frontend));
        Mockito.when(gitReviewCore.listChanges(Mockito.eq(run), Mockito.eq(main), Mockito.any()))
                .thenReturn(List.of(new GitChangeEntry(
                        "main", "README.md", "main/README.md", "modified", 1, 0, false, false
                )));
        Mockito.when(gitReviewCore.listChanges(Mockito.eq(run), Mockito.eq(frontend), Mockito.any()))
                .thenReturn(List.of(new GitChangeEntry(
                        "frontend", "src/App.jsx", "frontend/src/App.jsx", "modified", 2, 1, false, false
                )));

        GateChangesResult result = service.collectGateChanges(gateId, admin);

        Assertions.assertEquals(List.of("main", "frontend"),
                result.repositories().stream().map(repository -> repository.alias()).toList());
        Assertions.assertEquals("frontend/src/App.jsx",
                result.repositories().get(1).changes().getFirst().workspacePath());
        Assertions.assertEquals(2, result.gitChanges().size());
        Assertions.assertEquals(3, result.addedLines());
        Assertions.assertEquals(1, result.removedLines());
    }

    @Test
    void returnedTakeoverGateChangesUsePersistedReviewBaseHeads() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        RunGitReviewCore gitReviewCore = Mockito.mock(RunGitReviewCore.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        RunBranchSyncService runBranchSyncService = branchSync();

        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                runWorkspacePaths,
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService
        , null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        RunEntity run = takeoverRun(runId, objectMapper);
        GateInstanceEntity gate = returnedTakeoverGate(gateId, runId, objectMapper, Map.of(
                "takeover_completion_mode", "return_to_gate",
                "takeover_completed_at", "2026-07-11T12:30:00Z",
                "review_base_head_sha", MAIN_REVIEW_SHA,
                "review_base_head_shas", Map.of(
                        "main", MAIN_REVIEW_SHA,
                        "front", FRONT_REVIEW_SHA
                ),
                "takeover_base_head_sha", "a".repeat(40),
                "takeover_repository_base_head_shas", Map.of(
                        "main", "a".repeat(40),
                        "front", "front-takeover-base"
                )
        ));
        RunRepositoryWorkspace main = repository(run, "main", "main-run-base");
        RunRepositoryWorkspace frontend = repository(run, "front", "f".repeat(40));

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId)).thenReturn(List.of());
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(main, frontend));
        Mockito.when(runBranchSyncService.isCommitObjectId(run, main, MAIN_REVIEW_SHA)).thenReturn(true);
        Mockito.when(runBranchSyncService.isCommitObjectId(run, frontend, FRONT_REVIEW_SHA)).thenReturn(true);
        Mockito.when(gitReviewCore.listChanges(
                Mockito.eq(run),
                Mockito.eq(main),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase(MAIN_REVIEW_SHA))
        )).thenReturn(List.of());
        Mockito.when(gitReviewCore.listChanges(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase(FRONT_REVIEW_SHA))
        )).thenReturn(List.of(new GitChangeEntry(
                "front", "src/app.ts", "front/src/app.ts", "modified", 2, 1, false, false
        )));

        GateChangesResult result = service.collectGateChanges(gateId, admin());

        Mockito.verify(gitReviewCore).listChanges(
                Mockito.eq(run),
                Mockito.eq(main),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase(MAIN_REVIEW_SHA))
        );
        Mockito.verify(gitReviewCore).listChanges(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase(FRONT_REVIEW_SHA))
        );
        Mockito.verify(gitReviewCore, Mockito.never()).listChanges(
                Mockito.eq(run),
                Mockito.any(RunRepositoryWorkspace.class),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("a".repeat(40)))
        );
        Mockito.verify(gitReviewCore, Mockito.never()).listChanges(
                Mockito.eq(run),
                Mockito.any(RunRepositoryWorkspace.class),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("front-takeover-base"))
        );
        Mockito.verify(gitReviewCore, Mockito.never()).listChanges(
                Mockito.eq(run),
                Mockito.any(RunRepositoryWorkspace.class),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("HEAD"))
        );
        Assertions.assertEquals(MAIN_REVIEW_SHA, result.reviewBaseHeadSha());
        Assertions.assertNull(result.reviewHeadSha());
        Assertions.assertEquals(List.of("front/src/app.ts"),
                result.gitChanges().stream().map(GitChangeEntry::workspacePath).toList());
    }

    @Test
    void returnedTakeoverGateDiffUsesPersistedReviewBaseWithoutCompletionMode() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        RunGitReviewCore gitReviewCore = Mockito.mock(RunGitReviewCore.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        RunBranchSyncService runBranchSyncService = branchSync();

        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                runWorkspacePaths,
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService
        , null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        RunEntity run = takeoverRun(runId, objectMapper);
        GateInstanceEntity gate = returnedTakeoverGate(gateId, runId, objectMapper, Map.of(
                "takeover_completed_at", "2026-07-11T12:30:00Z",
                "review_base_head_sha", MAIN_REVIEW_SHA,
                "review_base_head_shas", Map.of(
                        "main", MAIN_REVIEW_SHA,
                        "front", FRONT_REVIEW_SHA
                ),
                "takeover_base_head_sha", "a".repeat(40)
        ));
        RunRepositoryWorkspace main = repository(run, "main", "main-run-base");
        RunRepositoryWorkspace frontend = repository(run, "front", "f".repeat(40));

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(main, frontend));
        Mockito.when(runBranchSyncService.isCommitObjectId(run, main, MAIN_REVIEW_SHA)).thenReturn(true);
        Mockito.when(runBranchSyncService.isCommitObjectId(run, frontend, FRONT_REVIEW_SHA)).thenReturn(true);
        Mockito.when(gitReviewCore.buildFileDiff(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase(FRONT_REVIEW_SHA)),
                Mockito.eq("src/app.ts")
        )).thenReturn(new RunGitReviewCore.FileDiff("src/app.ts", "review patch", "old", "review new"));
        Mockito.when(gitReviewCore.buildFileDiff(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("HEAD")),
                Mockito.eq("src/app.ts")
        )).thenReturn(new RunGitReviewCore.FileDiff("src/app.ts", "head patch", "old", "head new"));

        GateDiffResult result = service.buildGateDiff(gateId, "front/src/app.ts", null, admin());

        Assertions.assertEquals("review new", result.modifiedContent());
        Mockito.verify(gitReviewCore).buildFileDiff(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase(FRONT_REVIEW_SHA)),
                Mockito.eq("src/app.ts")
        );
        Mockito.verify(gitReviewCore, Mockito.never()).buildFileDiff(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("a".repeat(40))),
                Mockito.anyString()
        );
    }

    @ParameterizedTest(name = "present completion mode {0} is not legacy-compatible")
    @ValueSource(strings = {
            "null",
            "\"\"",
            "\"   \"",
            "42",
            "{}",
            "[]",
            "true",
            "\"RETURN_TO_GATE\"",
            "\"approve_and_continue\""
    })
    void returnedTakeoverGateDiffRejectsPresentInvalidCompletionMode(String completionModeJson) throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        RunGitReviewCore gitReviewCore = Mockito.mock(RunGitReviewCore.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);

        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                runWorkspacePaths,
                branchSync(),
                artifactVersionRepository,
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService
        , null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        RunEntity run = takeoverRun(runId, objectMapper);
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .payloadJson("""
                        {
                          "takeover_completion_mode": %s,
                          "takeover_completed_at": "2026-07-11T12:30:00Z",
                          "review_base_head_sha": "%s",
                          "review_base_head_shas": {
                            "main": "%s",
                            "front": "%s"
                          }
                        }
                        """.formatted(completionModeJson, MAIN_REVIEW_SHA, MAIN_REVIEW_SHA, FRONT_REVIEW_SHA))
                .openedAt(Instant.parse("2026-07-11T12:00:00Z"))
                .build();
        RunRepositoryWorkspace main = repository(run, "main", "main-run-base");
        RunRepositoryWorkspace frontend = repository(run, "front", "f".repeat(40));

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(main, frontend));
        Mockito.when(gitReviewCore.buildFileDiff(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase(FRONT_REVIEW_SHA)),
                Mockito.eq("src/app.ts")
        )).thenReturn(new RunGitReviewCore.FileDiff("src/app.ts", "review patch", "old", "review new"));
        Mockito.when(gitReviewCore.buildFileDiff(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("HEAD")),
                Mockito.eq("src/app.ts")
        )).thenReturn(new RunGitReviewCore.FileDiff("src/app.ts", "head patch", "old", "head new"));

        Assertions.assertThrows(
                ValidationException.class,
                () -> service.buildGateDiff(gateId, "front/src/app.ts", null, admin())
        );
        Mockito.verify(gitReviewCore, Mockito.never()).buildFileDiff(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase(FRONT_REVIEW_SHA)),
                Mockito.anyString()
        );
    }

    @Test
    void returnedTakeoverGateChangesRejectMissingRepositoryReviewBase() throws Exception {
        ReviewFixture fixture = reviewFixture("""
                {
                  "takeover_completion_mode": "return_to_gate",
                  "takeover_completed_at": "2026-07-11T12:30:00Z",
                  "review_base_head_sha": "%s",
                  "review_base_head_shas": {"main": "%s"}
                }
                """.formatted(MAIN_REVIEW_SHA, MAIN_REVIEW_SHA), GateStatus.AWAITING_DECISION);

        Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service().collectGateChanges(fixture.gateId(), admin())
        );
    }

    @Test
    void completedLegacyPayloadWithoutReviewMapUsesHead() throws Exception {
        ReviewFixture fixture = reviewFixture("""
                {
                  "takeover_completion_mode": "return_to_gate",
                  "takeover_completed_at": "2026-07-11T12:30:00Z",
                  "review_base_head_sha": "%s"
                }
                """.formatted(MAIN_REVIEW_SHA), GateStatus.AWAITING_DECISION);
        Mockito.when(fixture.gitReviewCore().buildFileDiff(
                fixture.run(),
                fixture.main(),
                new RunGitReviewCore.WorkingTreeBase("d".repeat(40)),
                "README.md"
        )).thenReturn(new RunGitReviewCore.FileDiff("README.md", "head patch", "old", "head new"));
        Mockito.when(fixture.gitReviewCore().buildFileDiff(
                fixture.run(),
                fixture.main(),
                new RunGitReviewCore.WorkingTreeBase(MAIN_REVIEW_SHA),
                "README.md"
        )).thenReturn(new RunGitReviewCore.FileDiff("README.md", "review patch", "old", "review new"));

        GateDiffResult result = fixture.service().buildGateDiff(
                fixture.gateId(), "main/README.md", null, admin()
        );

        Assertions.assertEquals("head new", result.modifiedContent());
        Mockito.verify(fixture.runBranchSyncService(), Mockito.never()).isCommitObjectId(Mockito.any(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void returnedTakeoverGateChangesRejectInvalidCompletionTimestamp() throws Exception {
        ReviewFixture fixture = reviewFixture("""
                {
                  "takeover_completion_mode": "return_to_gate",
                  "takeover_completed_at": "not-an-instant",
                  "review_base_head_sha": "%s",
                  "review_base_head_shas": {"main": "%s", "front": "%s"}
                }
                """.formatted(MAIN_REVIEW_SHA, MAIN_REVIEW_SHA, FRONT_REVIEW_SHA), GateStatus.AWAITING_DECISION);

        Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service().collectGateChanges(fixture.gateId(), admin())
        );
    }

    @Test
    void returnedTakeoverGateChangesRejectPrimaryScalarMapConflict() throws Exception {
        ReviewFixture fixture = reviewFixture("""
                {
                  "takeover_completion_mode": "return_to_gate",
                  "takeover_completed_at": "2026-07-11T12:30:00Z",
                  "review_base_head_sha": "%s",
                  "review_base_head_shas": {"main": "%s", "front": "%s"}
                }
                """.formatted(FRONT_REVIEW_SHA, MAIN_REVIEW_SHA, FRONT_REVIEW_SHA), GateStatus.AWAITING_DECISION);

        Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service().collectGateChanges(fixture.gateId(), admin())
        );
    }

    @Test
    void malformedPayloadWithoutEstablishableCandidateUsesHead() throws Exception {
        ReviewFixture fixture = reviewFixture(
                "{\"review_base_head_shas\": {\"main\": \"" + MAIN_REVIEW_SHA + "\"",
                GateStatus.AWAITING_DECISION
        );
        Mockito.when(fixture.gitReviewCore().buildFileDiff(
                fixture.run(),
                fixture.main(),
                new RunGitReviewCore.WorkingTreeBase("d".repeat(40)),
                "README.md"
        )).thenReturn(new RunGitReviewCore.FileDiff("README.md", "head patch", "old", "head new"));

        GateDiffResult result = fixture.service().buildGateDiff(
                fixture.gateId(), "main/README.md", null, admin()
        );

        Assertions.assertEquals("head new", result.modifiedContent());
        Mockito.verify(fixture.runBranchSyncService(), Mockito.never()).isCommitObjectId(Mockito.any(), Mockito.any(), Mockito.anyString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "[]", "\"value\"", "42", "true"})
    void nonObjectPayloadWithoutEstablishableCandidateUsesHead(String payloadJson) throws Exception {
        ReviewFixture fixture = reviewFixture(payloadJson, GateStatus.AWAITING_DECISION);
        Mockito.when(fixture.gitReviewCore().buildFileDiff(
                fixture.run(),
                fixture.main(),
                new RunGitReviewCore.WorkingTreeBase("d".repeat(40)),
                "README.md"
        )).thenReturn(new RunGitReviewCore.FileDiff("README.md", "head patch", "old", "head new"));

        GateDiffResult result = fixture.service().buildGateDiff(
                fixture.gateId(), "main/README.md", null, admin()
        );

        Assertions.assertEquals("head new", result.modifiedContent());
        Mockito.verify(fixture.runBranchSyncService(), Mockito.never()).isCommitObjectId(Mockito.any(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void reviewMapWithoutCompletionMarkerUsesHead() throws Exception {
        ReviewFixture fixture = reviewFixture("""
                {
                  "review_base_head_sha": "%s",
                  "review_base_head_shas": {"main": "%s", "front": "%s"}
                }
                """.formatted(MAIN_REVIEW_SHA, MAIN_REVIEW_SHA, FRONT_REVIEW_SHA), GateStatus.AWAITING_DECISION);
        Mockito.when(fixture.gitReviewCore().buildFileDiff(
                fixture.run(),
                fixture.front(),
                new RunGitReviewCore.WorkingTreeBase("d".repeat(40)),
                "src/app.ts"
        )).thenReturn(new RunGitReviewCore.FileDiff("src/app.ts", "head patch", "old", "head new"));

        GateDiffResult result = fixture.service().buildGateDiff(
                fixture.gateId(), "front/src/app.ts", null, admin()
        );

        Assertions.assertEquals("head new", result.modifiedContent());
        Mockito.verify(fixture.runBranchSyncService(), Mockito.never()).isCommitObjectId(Mockito.any(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void malformedPresentReviewMapDoesNotFallBackToHead() throws Exception {
        ReviewFixture fixture = reviewFixture("""
                {
                  "takeover_completion_mode": "return_to_gate",
                  "takeover_completed_at": "2026-07-11T12:30:00Z",
                  "review_base_head_sha": "%s",
                  "review_base_head_shas": []
                }
                """.formatted(MAIN_REVIEW_SHA), GateStatus.AWAITING_DECISION);

        Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service().collectGateChanges(fixture.gateId(), admin())
        );
    }

    @ParameterizedTest
    @ValueSource(strings = {"HEAD", "refs/heads/main", "--help", "abc123"})
    void returnedTakeoverGateChangesRejectNonFullReviewBase(String invalidReviewBase) throws Exception {
        ReviewFixture fixture = reviewFixture("""
                {
                  "takeover_completion_mode": "return_to_gate",
                  "takeover_completed_at": "2026-07-11T12:30:00Z",
                  "review_base_head_sha": "%s",
                  "review_base_head_shas": {"main": "%s", "front": "%s"}
                }
                """.formatted(MAIN_REVIEW_SHA, MAIN_REVIEW_SHA, invalidReviewBase), GateStatus.AWAITING_DECISION);

        Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service().collectGateChanges(fixture.gateId(), admin())
        );
        Mockito.verify(fixture.runBranchSyncService(), Mockito.never()).isCommitObjectId(Mockito.any(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void returnedTakeoverGateChangesRejectReviewBaseThatIsNotACommit() throws Exception {
        ReviewFixture fixture = reviewFixture("""
                {
                  "takeover_completion_mode": "return_to_gate",
                  "takeover_completed_at": "2026-07-11T12:30:00Z",
                  "review_base_head_sha": "%s",
                  "review_base_head_shas": {"main": "%s", "front": "%s"}
                }
                """.formatted(MAIN_REVIEW_SHA, MAIN_REVIEW_SHA, FRONT_REVIEW_SHA), GateStatus.AWAITING_DECISION);
        Mockito.when(fixture.runBranchSyncService().isCommitObjectId(
                fixture.run(), fixture.main(), MAIN_REVIEW_SHA
        )).thenReturn(true);
        Mockito.when(fixture.runBranchSyncService().isCommitObjectId(
                fixture.run(), fixture.front(), FRONT_REVIEW_SHA
        )).thenReturn(false);

        Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service().collectGateChanges(fixture.gateId(), admin())
        );
        Mockito.verifyNoInteractions(fixture.gitReviewCore());
    }

    @Test
    void returnedTakeoverMetadataOnWrongStatusUsesHeadWithoutValidation() throws Exception {
        ReviewFixture fixture = reviewFixture("""
                {
                  "takeover_completion_mode": "return_to_gate",
                  "takeover_completed_at": "2026-07-11T12:30:00Z",
                  "review_base_head_sha": "%s",
                  "review_base_head_shas": {"main": "%s", "front": "%s"}
                }
                """.formatted(MAIN_REVIEW_SHA, MAIN_REVIEW_SHA, FRONT_REVIEW_SHA), GateStatus.REWORK_REQUESTED);
        Mockito.when(fixture.gitReviewCore().buildFileDiff(
                fixture.run(),
                fixture.front(),
                new RunGitReviewCore.WorkingTreeBase("d".repeat(40)),
                "src/app.ts"
        )).thenReturn(new RunGitReviewCore.FileDiff("src/app.ts", "head patch", "old", "head new"));

        GateDiffResult result = fixture.service().buildGateDiff(
                fixture.gateId(), "front/src/app.ts", null, admin()
        );

        Assertions.assertEquals("head new", result.modifiedContent());
        Mockito.verify(fixture.runBranchSyncService(), Mockito.never()).isCommitObjectId(Mockito.any(), Mockito.any(), Mockito.anyString());
    }

    @Test
    void localTakeoverGateChangesFailWhenSelectedRepositoryBaseHeadIsMissingFromPayload() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        RunGitReviewCore gitReviewCore = Mockito.mock(RunGitReviewCore.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);

        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                runWorkspacePaths,
                branchSync(),
                artifactVersionRepository,
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService
        , null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        RunEntity run = takeoverRun(runId, objectMapper);
        GateInstanceEntity gate = takeoverGate(gateId, runId, objectMapper, Map.of(
                "takeover_branch", "run/" + runId,
                "takeover_base_head_sha", "a".repeat(40),
                "takeover_remote_name", "origin",
                "takeover_mode", "local"
        ));
        User admin = admin();
        RunRepositoryWorkspace main = repository(run, "main", "main-run-base");
        RunRepositoryWorkspace frontend = repository(run, "front", "f".repeat(40));

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(main, frontend));

        ValidationException ex = Assertions.assertThrows(
                ValidationException.class,
                () -> service.collectGateChanges(gateId, admin)
        );

        Assertions.assertTrue(ex.getMessage().contains("front"));
        Mockito.verify(gitReviewCore, Mockito.never()).listChanges(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.any(RunGitReviewCore.DiffBase.class)
        );
    }

    @Test
    void localTakeoverGateDiffUsesSelectedRepositoryBaseHead() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        RunGitReviewCore gitReviewCore = Mockito.mock(RunGitReviewCore.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);

        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                runWorkspacePaths,
                branchSync(),
                artifactVersionRepository,
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService
        , null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        RunEntity run = takeoverRun(runId, objectMapper);
        GateInstanceEntity gate = takeoverGate(gateId, runId, objectMapper, Map.of(
                "takeover_branch", "run/" + runId,
                "takeover_base_head_sha", "a".repeat(40),
                "takeover_remote_name", "origin",
                "takeover_mode", "local",
                "takeover_repositories", List.of(
                        Map.of("alias", "main", "branch", "run/" + runId, "remote_name", "origin",
                                "base_head_sha", "a".repeat(40)),
                        Map.of("alias", "front", "branch", "codex/test", "remote_name", "origin",
                                "base_head_sha", "f".repeat(40))
                )
        ));
        RunRepositoryWorkspace main = repository(run, "main", "main-run-base");
        RunRepositoryWorkspace frontend = repository(run, "front", "f".repeat(40));

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(main, frontend));
        Mockito.when(gitReviewCore.buildFileDiff(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("f".repeat(40))),
                Mockito.eq("app/page.tsx")
        )).thenReturn(new RunGitReviewCore.FileDiff("app/page.tsx", "patch", "old", "new"));

        GateDiffResult result = service.buildGateDiff(gateId, "front/app/page.tsx", null, admin());

        Assertions.assertEquals("app/page.tsx", result.path());
        Assertions.assertEquals("new", result.modifiedContent());
        Mockito.verify(gitReviewCore, Mockito.never()).buildFileDiff(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("a".repeat(40))),
                Mockito.anyString()
        );
    }

    @Test
    void localTakeoverGateChangesUsePersistedRepositoryBaseHeads() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        RunGitReviewCore gitReviewCore = Mockito.mock(RunGitReviewCore.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);

        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                runWorkspacePaths,
                branchSync(),
                artifactVersionRepository,
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService
        , null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        RunEntity run = takeoverRun(runId, objectMapper);
        GateInstanceEntity gate = takeoverGate(gateId, runId, objectMapper, Map.of(
                "takeover_branch", "run/" + runId,
                "takeover_base_head_sha", "a".repeat(40),
                "takeover_remote_name", "origin",
                "takeover_mode", "local",
                "takeover_repositories", List.of(
                        Map.of("alias", "main", "branch", "run/" + runId, "remote_name", "origin",
                                "base_head_sha", "a".repeat(40)),
                        Map.of("alias", "front", "branch", "codex/test", "remote_name", "origin",
                                "base_head_sha", "front-takeover-base")
                )
        ));
        RunRepositoryWorkspace main = repository(run, "main", "main-run-base");
        RunRepositoryWorkspace frontend = repository(run, "front", "f".repeat(40));

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(main, frontend));
        Mockito.when(gitReviewCore.listChanges(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("front-takeover-base"))
        )).thenReturn(List.of(new GitChangeEntry(
                "front", "app/page.tsx", "front/app/page.tsx", "modified", 2, 1, false, false
        )));
        Mockito.when(gitReviewCore.listChanges(
                Mockito.eq(run),
                Mockito.eq(main),
                Mockito.any(RunGitReviewCore.DiffBase.class)
        )).thenReturn(List.of());

        GateChangesResult result = service.collectGateChanges(gateId, admin());

        Assertions.assertEquals(1, result.gitChanges().size());
        Mockito.verify(gitReviewCore).listChanges(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("front-takeover-base"))
        );
    }

    @Test
    void remoteTakeoverGateChangesFetchesDefaultRepositoryUsingRepositoryRoot() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        RunGitReviewCore gitReviewCore = Mockito.mock(RunGitReviewCore.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        RunBranchSyncService runBranchSyncService = branchSync();

        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                runWorkspacePaths,
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService
        , null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        RunEntity run = takeoverRun(runId, objectMapper);
        GateInstanceEntity gate = takeoverGate(gateId, runId, objectMapper, Map.of(
                "takeover_branch", "run/" + runId,
                "takeover_base_head_sha", "a".repeat(40),
                "takeover_remote_name", "origin",
                "takeover_repositories", List.of(
                        Map.of("alias", "back", "branch", "run/" + runId, "remote_name", "origin",
                                "base_head_sha", "a".repeat(40)),
                        Map.of("alias", "front", "branch", "codex/test", "remote_name", "origin",
                                "base_head_sha", "f".repeat(40))
                )
        ));
        RunRepositoryWorkspace back = repository(run, "back", "back-run-base");
        RunRepositoryWorkspace front = repository(run, "front", "f".repeat(40));

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(back, front));
        Mockito.when(runBranchSyncService.fetchBranch(run, "origin", "run/" + runId))
                .thenThrow(new RunBranchSyncService.BranchSyncException(
                        "fetch_branch",
                        "GIT_COMMAND_IO_FAILED",
                        "missing /main"
                ));
        Mockito.when(runBranchSyncService.fetchBranch(run, back, "origin", "run/" + runId))
                .thenReturn("back-review-head");
        Mockito.when(runBranchSyncService.fetchBranch(run, front, "origin", "codex/test"))
                .thenReturn("front-review-head");
        Mockito.when(gitReviewCore.listChanges(
                Mockito.eq(run),
                Mockito.any(RunRepositoryWorkspace.class),
                Mockito.any(RunGitReviewCore.DiffBase.class)
        )).thenReturn(List.of());

        GateChangesResult result = service.collectGateChanges(gateId, admin());

        Assertions.assertEquals("back-review-head", result.reviewHeadSha());
        Mockito.verify(runBranchSyncService).fetchBranch(run, back, "origin", "run/" + runId);
        Mockito.verify(runBranchSyncService, Mockito.never()).fetchBranch(run, "origin", "run/" + runId);
    }

    @Test
    void remoteTakeoverGateDiffFetchesDefaultRepositoryUsingRepositoryRoot() throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        RunGitReviewCore gitReviewCore = Mockito.mock(RunGitReviewCore.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        RunBranchSyncService runBranchSyncService = branchSync();

        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                runWorkspacePaths,
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService
        , null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));

        RunEntity run = takeoverRun(runId, objectMapper);
        GateInstanceEntity gate = takeoverGate(gateId, runId, objectMapper, Map.of(
                "takeover_branch", "run/" + runId,
                "takeover_base_head_sha", "a".repeat(40),
                "takeover_remote_name", "origin"
        ));
        RunRepositoryWorkspace back = repository(run, "back", "back-run-base");
        RunRepositoryWorkspace front = repository(run, "front", "f".repeat(40));

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(back, front));
        Mockito.when(runBranchSyncService.fetchBranch(run, "origin", "run/" + runId))
                .thenThrow(new RunBranchSyncService.BranchSyncException(
                        "fetch_branch",
                        "GIT_COMMAND_IO_FAILED",
                        "missing /main"
                ));
        Mockito.when(runBranchSyncService.fetchBranch(run, back, "origin", "run/" + runId))
                .thenReturn(BACK_TAKEOVER_HEAD_SHA);
        Mockito.when(gitReviewCore.buildFileDiff(
                Mockito.eq(run),
                Mockito.eq(back),
                Mockito.eq(new RunGitReviewCore.RangeBase("a".repeat(40), BACK_TAKEOVER_HEAD_SHA)),
                Mockito.eq("docs/plan.md")
        )).thenReturn(new RunGitReviewCore.FileDiff("docs/plan.md", "patch", "old", "new"));

        GateDiffResult result = service.buildGateDiff(gateId, "back/docs/plan.md", null, admin());

        Assertions.assertEquals("new", result.modifiedContent());
        Mockito.verify(runBranchSyncService).fetchBranch(run, back, "origin", "run/" + runId);
        Mockito.verify(runBranchSyncService, Mockito.never()).fetchBranch(run, "origin", "run/" + runId);
    }

    private RunRepositoryWorkspace repository(RunEntity run, String alias) {
        return repository(run, alias, null);
    }

    private RunRepositoryWorkspace repository(RunEntity run, String alias, String baseHeadSha) {
        return new RunRepositoryWorkspace(
                run.getId(),
                alias,
                Path.of(run.getWorkspaceRoot()).resolve(alias),
                "https://example.com/" + alias + ".git",
                "main",
                "codex/test",
                baseHeadSha
        );
    }

    private RunEntity takeoverRun(UUID runId, ObjectMapper objectMapper) throws Exception {
        return RunEntity.builder()
                .id(runId)
                .workspaceRoot("/tmp/run-" + runId)
                .flowSnapshotJson(objectMapper.writeValueAsString(Map.of(
                        "nodes", List.of(Map.of("id", "review-node"))
                )))
                .baseHeadSha("main-run-base")
                .build();
    }

    private GateInstanceEntity takeoverGate(
            UUID gateId,
            UUID runId,
            ObjectMapper objectMapper,
            Map<String, Object> payload
    ) throws Exception {
        return GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson(objectMapper.writeValueAsString(payload))
                .openedAt(Instant.parse("2026-07-11T12:00:00Z"))
                .build();
    }

    private GateInstanceEntity returnedTakeoverGate(
            UUID gateId,
            UUID runId,
            ObjectMapper objectMapper,
            Map<String, Object> payload
    ) throws Exception {
        return GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.AWAITING_DECISION)
                .payloadJson(objectMapper.writeValueAsString(payload))
                .openedAt(Instant.parse("2026-07-11T12:00:00Z"))
                .build();
    }

    private ReviewFixture reviewFixture(String payloadJson, GateStatus status) throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateInstanceRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        ExecutionArtifactVersionRepository artifactVersionRepository = Mockito.mock(ExecutionArtifactVersionRepository.class);
        RunGitReviewCore gitReviewCore = Mockito.mock(RunGitReviewCore.class);
        RunRepositoryWorkspaceService runRepositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        RunWorkspacePaths runWorkspacePaths = Mockito.mock(RunWorkspacePaths.class);
        RunBranchSyncService runBranchSyncService = branchSync();
        GitReviewService service = new GitReviewService(
                runRepository,
                gateInstanceRepository,
                objectMapper,
                runWorkspacePaths,
                runBranchSyncService,
                artifactVersionRepository,
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService
        , null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));
        RunEntity run = takeoverRun(runId, objectMapper);
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(status)
                .payloadJson(payloadJson)
                .openedAt(Instant.parse("2026-07-11T12:00:00Z"))
                .build();
        RunRepositoryWorkspace main = repository(run, "main", "main-run-base");
        RunRepositoryWorkspace front = repository(run, "front", "f".repeat(40));
        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(artifactVersionRepository.findByRunIdOrderByCreatedAtDesc(runId)).thenReturn(List.of());
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(main, front));
        return new ReviewFixture(
                gateId, run, service, gitReviewCore, runBranchSyncService, main, front
        );
    }

    private record ReviewFixture(
            UUID gateId,
            RunEntity run,
            GitReviewService service,
            RunGitReviewCore gitReviewCore,
            RunBranchSyncService runBranchSyncService,
            RunRepositoryWorkspace main,
            RunRepositoryWorkspace front
    ) {}

    private User admin() {
        return User.builder()
                .id(UUID.randomUUID())
                .username("admin")
                .displayName("Admin")
                .globalRole(GlobalRole.ADMIN)
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.parse("2026-07-11T12:00:00Z"))
                .build();
    }
    private static RunBranchSyncService branchSync() {
        var sync = Mockito.mock(RunBranchSyncService.class);
        Mockito.when(sync.resolveHead(Mockito.any(), Mockito.any())).thenReturn("d".repeat(40));
        return sync;
    }

}
