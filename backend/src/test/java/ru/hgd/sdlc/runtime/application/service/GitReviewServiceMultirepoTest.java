package ru.hgd.sdlc.runtime.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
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
                Mockito.mock(RunBranchSyncService.class),
                artifactVersionRepository,
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService
        );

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
                Mockito.mock(RunBranchSyncService.class),
                artifactVersionRepository,
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService
        );

        RunEntity run = takeoverRun(runId, objectMapper);
        GateInstanceEntity gate = takeoverGate(gateId, runId, objectMapper, Map.of(
                "takeover_branch", "run/" + runId,
                "takeover_base_head_sha", "main-takeover-base",
                "takeover_remote_name", "origin",
                "takeover_mode", "local"
        ));
        User admin = admin();
        RunRepositoryWorkspace main = repository(run, "main", "main-run-base");
        RunRepositoryWorkspace frontend = repository(run, "front", "front-run-base");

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
                Mockito.mock(RunBranchSyncService.class),
                artifactVersionRepository,
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService
        );

        RunEntity run = takeoverRun(runId, objectMapper);
        GateInstanceEntity gate = takeoverGate(gateId, runId, objectMapper, Map.of(
                "takeover_branch", "run/" + runId,
                "takeover_base_head_sha", "main-takeover-base",
                "takeover_remote_name", "origin",
                "takeover_mode", "local",
                "takeover_repositories", List.of(
                        Map.of("alias", "main", "branch", "run/" + runId, "remote_name", "origin",
                                "base_head_sha", "main-takeover-base"),
                        Map.of("alias", "front", "branch", "codex/test", "remote_name", "origin",
                                "base_head_sha", "front-run-base")
                )
        ));
        RunRepositoryWorkspace main = repository(run, "main", "main-run-base");
        RunRepositoryWorkspace frontend = repository(run, "front", "front-run-base");

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(main, frontend));
        Mockito.when(gitReviewCore.buildFileDiff(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("front-run-base")),
                Mockito.eq("app/page.tsx")
        )).thenReturn(new RunGitReviewCore.FileDiff("app/page.tsx", "patch", "old", "new"));

        GateDiffResult result = service.buildGateDiff(gateId, "front/app/page.tsx", null, admin());

        Assertions.assertEquals("app/page.tsx", result.path());
        Assertions.assertEquals("new", result.modifiedContent());
        Mockito.verify(gitReviewCore, Mockito.never()).buildFileDiff(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("main-takeover-base")),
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
                Mockito.mock(RunBranchSyncService.class),
                artifactVersionRepository,
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                runRepositoryWorkspaceService
        );

        RunEntity run = takeoverRun(runId, objectMapper);
        GateInstanceEntity gate = takeoverGate(gateId, runId, objectMapper, Map.of(
                "takeover_branch", "run/" + runId,
                "takeover_base_head_sha", "main-takeover-base",
                "takeover_remote_name", "origin",
                "takeover_mode", "local",
                "takeover_repositories", List.of(
                        Map.of("alias", "main", "branch", "run/" + runId, "remote_name", "origin",
                                "base_head_sha", "main-takeover-base"),
                        Map.of("alias", "front", "branch", "codex/test", "remote_name", "origin",
                                "base_head_sha", "front-takeover-base")
                )
        ));
        RunRepositoryWorkspace main = repository(run, "main", "main-run-base");
        RunRepositoryWorkspace frontend = repository(run, "front", "front-run-base");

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
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);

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
        );

        RunEntity run = takeoverRun(runId, objectMapper);
        GateInstanceEntity gate = takeoverGate(gateId, runId, objectMapper, Map.of(
                "takeover_branch", "run/" + runId,
                "takeover_base_head_sha", "main-takeover-base",
                "takeover_remote_name", "origin",
                "takeover_repositories", List.of(
                        Map.of("alias", "back", "branch", "run/" + runId, "remote_name", "origin",
                                "base_head_sha", "main-takeover-base"),
                        Map.of("alias", "front", "branch", "codex/test", "remote_name", "origin",
                                "base_head_sha", "front-run-base")
                )
        ));
        RunRepositoryWorkspace back = repository(run, "back", "back-run-base");
        RunRepositoryWorkspace front = repository(run, "front", "front-run-base");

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
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);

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
        );

        RunEntity run = takeoverRun(runId, objectMapper);
        GateInstanceEntity gate = takeoverGate(gateId, runId, objectMapper, Map.of(
                "takeover_branch", "run/" + runId,
                "takeover_base_head_sha", "main-takeover-base",
                "takeover_remote_name", "origin"
        ));
        RunRepositoryWorkspace back = repository(run, "back", "back-run-base");
        RunRepositoryWorkspace front = repository(run, "front", "front-run-base");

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
        Mockito.when(gitReviewCore.buildFileDiff(
                Mockito.eq(run),
                Mockito.eq(back),
                Mockito.eq(new RunGitReviewCore.RangeBase("main-takeover-base", "back-review-head")),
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
}
