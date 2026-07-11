package ru.hgd.sdlc.runtime.application.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionGateInstanceRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.result.GateChangesResult;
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

    private RunRepositoryWorkspace repository(RunEntity run, String alias, boolean primary) {
        return new RunRepositoryWorkspace(
                run.getId(),
                alias,
                Path.of(run.getWorkspaceRoot()).resolve(alias),
                "https://example.com/" + alias + ".git",
                "main",
                "codex/test",
                null,
                primary
        );
    }
}
