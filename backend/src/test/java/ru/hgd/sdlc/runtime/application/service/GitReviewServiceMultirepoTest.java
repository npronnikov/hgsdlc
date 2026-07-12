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
        RunRepositoryWorkspace main = repository(run, "main", true);
        RunRepositoryWorkspace frontend = repository(run, "frontend", false);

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
    void localTakeoverGateChangesUseEachRepositoryBaseHead() throws Exception {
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
        RunRepositoryWorkspace main = repository(run, "main", true, "main-run-base");
        RunRepositoryWorkspace frontend = repository(run, "front", false, "front-run-base");

        Mockito.when(gateInstanceRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(runRepositoryWorkspaceService.repositoriesForRun(run)).thenReturn(List.of(main, frontend));
        Mockito.when(gitReviewCore.listChanges(
                Mockito.eq(run),
                Mockito.eq(main),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("main-takeover-base"))
        )).thenReturn(List.of(new GitChangeEntry(
                "main", "openspec/tasks.md", "main/openspec/tasks.md", "modified", 1, 0, false, false
        )));
        Mockito.when(gitReviewCore.listChanges(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("front-run-base"))
        )).thenReturn(List.of(new GitChangeEntry(
                "front", "app/page.tsx", "front/app/page.tsx", "modified", 2, 1, false, false
        )));

        GateChangesResult result = service.collectGateChanges(gateId, admin);

        Assertions.assertEquals(2, result.gitChanges().size());
        Assertions.assertEquals(List.of("main", "front"),
                result.repositories().stream().map(repository -> repository.alias()).toList());
        Mockito.verify(gitReviewCore, Mockito.never()).listChanges(
                Mockito.eq(run),
                Mockito.eq(frontend),
                Mockito.eq(new RunGitReviewCore.WorkingTreeBase("main-takeover-base"))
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
                "takeover_mode", "local"
        ));
        RunRepositoryWorkspace main = repository(run, "main", true, "main-run-base");
        RunRepositoryWorkspace frontend = repository(run, "front", false, "front-run-base");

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

    private RunRepositoryWorkspace repository(RunEntity run, String alias, boolean primary) {
        return repository(run, alias, primary, null);
    }

    private RunRepositoryWorkspace repository(RunEntity run, String alias, boolean primary, String baseHeadSha) {
        return new RunRepositoryWorkspace(
                run.getId(),
                alias,
                Path.of(run.getWorkspaceRoot()).resolve(alias),
                "https://example.com/" + alias + ".git",
                "main",
                "codex/test",
                baseHeadSha,
                primary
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
