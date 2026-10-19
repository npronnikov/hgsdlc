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
import ru.hgd.sdlc.application.execution.result.GateDiffResult;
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
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

class GitReviewServiceTakeoverHeadBindingTest {
    private static final String BASE_SHA = "1111111111111111111111111111111111111111";
    private static final String SERVER_SHA = "abcdefabcdefabcdefabcdefabcdefabcdefabcd";
    private static final String OTHER_SHA = "2222222222222222222222222222222222222222";
    private static final String SECONDARY_BASE_SHA = "3333333333333333333333333333333333333333";
    private static final String SECONDARY_HEAD_SHA = "4444444444444444444444444444444444444444";

    @ParameterizedTest
    @ValueSource(strings = {
            "HEAD~1",
            "refs/heads/main",
            "abc123",
            "111111111111111111111111111111111111111",
            "11111111111111111111111111111111111111111"
    })
    void remoteTakeoverRejectsNonFullClientRevision(String clientRevision) throws Exception {
        Fixture fixture = fixture(false, SERVER_SHA);

        Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service.buildGateDiff(
                        fixture.gateId, "README.md", clientRevision, fixture.admin
                )
        );

        Mockito.verify(fixture.runBranchSyncService).fetchBranch(
                fixture.run, fixture.repository, "origin", "run/test"
        );
        Mockito.verifyNoInteractions(fixture.gitReviewCore);
    }

    @Test
    void remoteTakeoverRejectsFullClientShaThatDoesNotMatchFetchedBranchHead() throws Exception {
        Fixture fixture = fixture(false, SERVER_SHA);

        Assertions.assertThrows(
                ConflictException.class,
                () -> fixture.service.buildGateDiff(
                        fixture.gateId, "README.md", OTHER_SHA, fixture.admin
                )
        );

        Mockito.verify(fixture.runBranchSyncService).fetchBranch(
                fixture.run, fixture.repository, "origin", "run/test"
        );
        Mockito.verifyNoInteractions(fixture.gitReviewCore);
    }

    @Test
    void remoteTakeoverUsesFetchedHeadWhenFullClientShaMatchesIgnoringCase() throws Exception {
        Fixture fixture = fixture(false, SERVER_SHA);
        Mockito.when(fixture.gitReviewCore.buildFileDiff(
                fixture.run,
                fixture.repository,
                new RunGitReviewCore.RangeBase(BASE_SHA, SERVER_SHA),
                "README.md"
        )).thenReturn(new RunGitReviewCore.FileDiff("README.md", "patch", "old", "new"));

        GateDiffResult result = fixture.service.buildGateDiff(
                fixture.gateId, "README.md", SERVER_SHA.toUpperCase(), fixture.admin
        );

        Assertions.assertEquals("new", result.modifiedContent());
        Assertions.assertEquals("main", result.repositoryAlias());
        Assertions.assertEquals("README.md", result.filePath());
        Assertions.assertEquals(BASE_SHA, result.baseSha());
        Assertions.assertFalse(result.workingTree());
        Mockito.verify(fixture.runBranchSyncService).fetchBranch(
                fixture.run, fixture.repository, "origin", "run/test"
        );
    }

    @Test
    void remoteTakeoverAcceptsMatchingFullSha256ObjectId() throws Exception {
        String sha256 = "abcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcdefabcd";
        Fixture fixture = fixture(false, sha256);
        Mockito.when(fixture.gitReviewCore.buildFileDiff(
                fixture.run,
                fixture.repository,
                new RunGitReviewCore.RangeBase(BASE_SHA, sha256),
                "README.md"
        )).thenReturn(new RunGitReviewCore.FileDiff("README.md", "patch", "old", "new"));

        GateDiffResult result = fixture.service.buildGateDiff(
                fixture.gateId, "README.md", sha256.toUpperCase(), fixture.admin
        );

        Assertions.assertEquals("new", result.modifiedContent());
        Assertions.assertEquals("main", result.repositoryAlias());
        Assertions.assertEquals("README.md", result.filePath());
        Assertions.assertEquals(BASE_SHA, result.baseSha());
        Assertions.assertFalse(result.workingTree());
        Mockito.verify(fixture.runBranchSyncService).fetchBranch(
                fixture.run, fixture.repository, "origin", "run/test"
        );
    }

    @Test
    void localTakeoverKeepsWorkingTreeSemanticsAndIgnoresClientRevision() throws Exception {
        Fixture fixture = fixture(true, SERVER_SHA);
        Mockito.when(fixture.gitReviewCore.buildFileDiff(
                fixture.run,
                fixture.repository,
                new RunGitReviewCore.WorkingTreeBase(BASE_SHA),
                "README.md"
        )).thenReturn(new RunGitReviewCore.FileDiff("README.md", "patch", "old", "local"));

        GateDiffResult result = fixture.service.buildGateDiff(
                fixture.gateId, "README.md", "HEAD~1", fixture.admin
        );

        Assertions.assertEquals("local", result.modifiedContent());
        Assertions.assertEquals(BASE_SHA, result.baseSha());
        Assertions.assertEquals(SERVER_SHA, result.headSha());
        Assertions.assertTrue(result.workingTree());
        Mockito.verify(fixture.runBranchSyncService, Mockito.never()).fetchBranch(Mockito.any(), Mockito.any(), Mockito.anyString(), Mockito.anyString());
    }

    @Test
    void secondaryRepositoryIgnoresPrimaryCallerShaAndUsesItsFetchedBranchHead() throws Exception {
        Fixture fixture = fixture(false, SERVER_SHA, true);
        Mockito.when(fixture.gitReviewCore.buildFileDiff(
                fixture.run,
                fixture.secondaryRepository,
                new RunGitReviewCore.RangeBase(SECONDARY_BASE_SHA, SECONDARY_HEAD_SHA),
                "app.ts"
        )).thenReturn(new RunGitReviewCore.FileDiff("app.ts", "patch", "old", "secondary"));

        GateDiffResult result = fixture.service.buildGateDiff(
                fixture.gateId, "front/app.ts", "HEAD~1", fixture.admin
        );

        Assertions.assertEquals("secondary", result.modifiedContent());
        Assertions.assertEquals("front", result.repositoryAlias());
        Assertions.assertEquals(SECONDARY_BASE_SHA, result.baseSha());
        Assertions.assertEquals(SECONDARY_HEAD_SHA, result.headSha());
        Assertions.assertFalse(result.workingTree());
        Mockito.verify(fixture.runBranchSyncService).fetchBranch(
                fixture.run, fixture.secondaryRepository, "origin", "run/front"
        );
        Mockito.verify(fixture.runBranchSyncService, Mockito.never()).fetchBranch(
                fixture.run, fixture.repository, "origin", "run/test"
        );
    }

    private Fixture fixture(boolean localMode, String serverHeadSha) throws Exception {
        return fixture(localMode, serverHeadSha, false);
    }

    private Fixture fixture(boolean localMode, String serverHeadSha, boolean includeSecondary) throws Exception {
        UUID gateId = UUID.randomUUID();
        UUID runId = UUID.randomUUID();
        ObjectMapper objectMapper = new ObjectMapper();
        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        ExecutionGateInstanceRepository gateRepository = Mockito.mock(ExecutionGateInstanceRepository.class);
        RunBranchSyncService runBranchSyncService = Mockito.mock(RunBranchSyncService.class);
        Mockito.when(runBranchSyncService.resolveHead(Mockito.any(), Mockito.any())).thenReturn(SERVER_SHA);
        RunGitReviewCore gitReviewCore = Mockito.mock(RunGitReviewCore.class);
        RunRepositoryWorkspaceService repositoryWorkspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        GitReviewService service = new GitReviewService(
                runRepository,
                gateRepository,
                objectMapper,
                Mockito.mock(RunWorkspacePaths.class),
                runBranchSyncService,
                Mockito.mock(ExecutionArtifactVersionRepository.class),
                gitReviewCore,
                Mockito.mock(WorkspacePort.class),
                repositoryWorkspaceService
        , null,
                new ru.hgd.sdlc.application.execution.support.GateDecisionPolicyService(objectMapper,
                        org.mockito.Mockito.mock(ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository.class)));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .workspaceRoot("/tmp/run-" + runId)
                .flowSnapshotJson(objectMapper.writeValueAsString(Map.of(
                        "nodes", List.of(Map.of("id", "review-node"))
                )))
                .build();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("takeover_branch", "run/test");
        payload.put("takeover_base_head_sha", BASE_SHA);
        payload.put("takeover_remote_name", "origin");
        if (localMode) {
            payload.put("takeover_mode", "local");
        }
        if (includeSecondary) {
            payload.put("takeover_repositories", List.of(
                    Map.of("alias", "main", "base_head_sha", BASE_SHA),
                    Map.of("alias", "front", "base_head_sha", SECONDARY_BASE_SHA)
            ));
        }
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeId("review-node")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson(objectMapper.writeValueAsString(payload))
                .openedAt(Instant.parse("2026-08-29T10:00:00Z"))
                .build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(
                runId,
                "main",
                Path.of(run.getWorkspaceRoot()).resolve("main"),
                "https://example.com/main.git",
                "main",
                "run/test",
                BASE_SHA
        );
        RunRepositoryWorkspace secondaryRepository = includeSecondary
                ? new RunRepositoryWorkspace(
                        runId,
                        "front",
                        Path.of(run.getWorkspaceRoot()).resolve("front"),
                        "https://example.com/front.git",
                        "main",
                        "run/front",
                        SECONDARY_BASE_SHA
                )
                : null;
        User admin = User.builder()
                .id(UUID.randomUUID())
                .username("admin")
                .displayName("Admin")
                .globalRole(GlobalRole.ADMIN)
                .passwordHash("test")
                .enabled(true)
                .createdAt(Instant.parse("2026-08-29T10:00:00Z"))
                .build();
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        Mockito.when(gateRepository.findById(gateId)).thenReturn(Optional.of(gate));
        Mockito.when(repositoryWorkspaceService.repositoriesForRun(run)).thenReturn(
                includeSecondary ? List.of(repository, secondaryRepository) : List.of(repository)
        );
        Mockito.when(runBranchSyncService.fetchBranch(run, repository, "origin", "run/test"))
                .thenReturn(serverHeadSha);
        if (includeSecondary) {
            Mockito.when(runBranchSyncService.fetchBranch(run, secondaryRepository, "origin", "run/front"))
                    .thenReturn(SECONDARY_HEAD_SHA);
        }
        return new Fixture(
                gateId, run, repository, secondaryRepository, admin, service, runBranchSyncService, gitReviewCore
        );
    }

    private record Fixture(
            UUID gateId,
            RunEntity run,
            RunRepositoryWorkspace repository,
            RunRepositoryWorkspace secondaryRepository,
            User admin,
            GitReviewService service,
            RunBranchSyncService runBranchSyncService,
            RunGitReviewCore gitReviewCore
    ) {}
}
