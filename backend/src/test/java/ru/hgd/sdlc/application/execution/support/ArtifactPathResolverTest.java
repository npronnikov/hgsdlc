package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultWorkspaceAdapter;
import ru.hgd.sdlc.application.execution.port.out.ExecutionArtifactVersionRepository;
import ru.hgd.sdlc.application.execution.service.RunStepService;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.ArtifactKind;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.ArtifactVersionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.application.catalog.workflow.result.PathRequirement;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

class ArtifactPathResolverTest {

    @TempDir
    Path tempDir;

    @Test
    void projectGlobRefWithNodeIdIgnoresStaleDbRecordsForMissingFiles() throws Exception {
        UUID runId = UUID.randomUUID();
        Path runRoot = tempDir.resolve(runId.toString());
        Path projectRoot = runRoot.resolve("main");
        Path staleProposal = projectRoot.resolve("openspec/changes/add-version-button/proposal.md");
        Path currentProposal = projectRoot.resolve("openspec/changes/version-button/proposal.md");
        Files.createDirectories(currentProposal.getParent());
        Files.writeString(currentProposal, "# Current proposal\n", StandardCharsets.UTF_8);

        ExecutionArtifactVersionRepository artifactRepository =
                Mockito.mock(ExecutionArtifactVersionRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository =
                Mockito.mock(ExecutionNodeExecutionRepository.class);
        Instant attemptStartedAt = Instant.parse("2026-07-12T21:59:58Z");
        Instant attemptFinishedAt = Instant.parse("2026-07-12T22:01:29Z");
        Mockito.when(nodeExecutionRepository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        runId,
                        "ai-propose",
                        NodeExecutionStatus.SUCCEEDED))
                .thenReturn(java.util.Optional.of(nodeExecution(
                        runId,
                        "ai-propose",
                        3,
                        attemptStartedAt,
                        attemptFinishedAt)));
        Mockito.when(artifactRepository.findByRunIdAndNodeIdAndKind(runId, "ai-propose", ArtifactKind.PRODUCED))
                .thenReturn(List.of(
                        artifact(runId, "ai-propose", "openspec/changes/add-version-button/proposal.md", staleProposal,
                                Instant.parse("2026-07-12T21:55:31Z")),
                        artifact(runId, "ai-propose", "openspec/changes/version-button/proposal.md", currentProposal,
                                Instant.parse("2026-07-12T22:00:30Z"))
                ));

        ArtifactPathResolver resolver = resolver(artifactRepository, nodeExecutionRepository);
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("test-flow@1.0")
                .flowSnapshotJson("{}")
                .status(RunStatus.RUNNING)
                .currentNodeId("ai-apply")
                .featureRequest("test")
                .workspaceRoot(runRoot.toString())
                .createdBy("test")
                .createdAt(Instant.now())
                .build();

        Path resolved = resolver.resolveArtifactRefPath(
                run,
                "ai-propose",
                "project",
                "openspec/changes/*/proposal.md");

        Assertions.assertEquals(currentProposal.toAbsolutePath().normalize(), resolved);
    }

    @Test
    void projectGlobRefWithNodeIdUsesOnlyLatestSucceededAttemptArtifacts() throws Exception {
        UUID runId = UUID.randomUUID();
        Path runRoot = tempDir.resolve(runId.toString());
        Path projectRoot = runRoot.resolve("main");
        Path staleProposal = projectRoot.resolve("openspec/changes/add-version-button/proposal.md");
        Path currentProposal = projectRoot.resolve("openspec/changes/version-button/proposal.md");
        Files.createDirectories(staleProposal.getParent());
        Files.createDirectories(currentProposal.getParent());
        Files.writeString(staleProposal, "# Stale proposal\n", StandardCharsets.UTF_8);
        Files.writeString(currentProposal, "# Current proposal\n", StandardCharsets.UTF_8);

        ExecutionArtifactVersionRepository artifactRepository =
                Mockito.mock(ExecutionArtifactVersionRepository.class);
        ExecutionNodeExecutionRepository nodeExecutionRepository =
                Mockito.mock(ExecutionNodeExecutionRepository.class);
        Instant attemptStartedAt = Instant.parse("2026-07-12T21:59:58Z");
        Instant attemptFinishedAt = Instant.parse("2026-07-12T22:01:29Z");
        Mockito.when(nodeExecutionRepository.findFirstByRunIdAndNodeIdAndStatusOrderByAttemptNoDesc(
                        runId,
                        "ai-propose",
                        NodeExecutionStatus.SUCCEEDED))
                .thenReturn(java.util.Optional.of(nodeExecution(
                        runId,
                        "ai-propose",
                        3,
                        attemptStartedAt,
                        attemptFinishedAt)));
        Mockito.when(artifactRepository.findByRunIdAndNodeIdAndKind(runId, "ai-propose", ArtifactKind.PRODUCED))
                .thenReturn(List.of(
                        artifact(runId, "ai-propose", "openspec/changes/add-version-button/proposal.md", staleProposal,
                                Instant.parse("2026-07-12T21:55:31Z")),
                        artifact(runId, "ai-propose", "openspec/changes/version-button/proposal.md", currentProposal,
                                Instant.parse("2026-07-12T22:00:30Z"))
                ));

        ArtifactPathResolver resolver = resolver(artifactRepository, nodeExecutionRepository);
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("test-flow@1.0")
                .flowSnapshotJson("{}")
                .status(RunStatus.RUNNING)
                .currentNodeId("ai-apply")
                .featureRequest("test")
                .workspaceRoot(runRoot.toString())
                .createdBy("test")
                .createdAt(Instant.now())
                .build();

        Path resolved = resolver.resolveArtifactRefPath(
                run,
                "ai-propose",
                "project",
                "openspec/changes/*/proposal.md");

        Assertions.assertEquals(currentProposal.toAbsolutePath().normalize(), resolved);
    }

    @Test
    void projectExpectedMutationGlobFindsSlashSeparatedMatchOnWindows() throws Exception {
        UUID runId = UUID.randomUUID();
        Path runRoot = tempDir.resolve(runId.toString());
        Path projectRoot = runRoot.resolve("main");
        Path requirements = projectRoot.resolve("features").resolve("alpha").resolve("requirements.md");
        Files.createDirectories(requirements.getParent());
        Files.writeString(requirements, "# Alpha\n", StandardCharsets.UTF_8);

        ArtifactPathResolver resolver = resolver(
                Mockito.mock(ExecutionArtifactVersionRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("test-flow@1.0")
                .flowSnapshotJson("{}")
                .status(RunStatus.RUNNING)
                .currentNodeId("update-feature")
                .featureRequest("test")
                .workspaceRoot(runRoot.toString())
                .createdBy("test")
                .createdAt(Instant.now())
                .build();

        List<Path> matches = resolver.resolveExpectedMutationCandidatePaths(
                run,
                PathRequirement.builder()
                        .scope("project")
                        .path("features/*/requirements.md")
                        .required(true)
                        .build());

        Assertions.assertEquals(List.of(requirements.toAbsolutePath().normalize()), matches);
    }

    private ArtifactPathResolver resolver(
            ExecutionArtifactVersionRepository artifactRepository,
            ExecutionNodeExecutionRepository nodeExecutionRepository) {
        var workspacePort = new DefaultWorkspaceAdapter();
        var workspaceFs = new WorkspaceFs(workspacePort);
        var runWorkspacePaths = new RunWorkspacePaths(Mockito.mock(SettingsService.class), workspaceFs);
        return new ArtifactPathResolver(
                runWorkspacePaths,
                workspaceFs,
                nodeExecutionRepository,
                workspacePort,
                artifactRepository,
                new ProjectWorkspacePathResolver(runWorkspacePaths));
    }

    private ArtifactVersionEntity artifact(UUID runId, String nodeId, String artifactKey, Path path, Instant createdAt) {
        return ArtifactVersionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId(nodeId)
                .artifactKey(artifactKey)
                .path(path.toString())
                .scope(ArtifactScope.PROJECT)
                .kind(ArtifactKind.PRODUCED)
                .versionNo(1)
                .createdAt(createdAt)
                .build();
    }

    // V14: artifact_key VARCHAR(255) — ключ усекается с хешем до записи
    @Test
    void overlongArtifactKeyIsCappedWithHashSuffix() {
        ArtifactPathResolver resolver = resolver(
                Mockito.mock(ExecutionArtifactVersionRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class));
        String longName = "x".repeat(300);
        String key = resolver.artifactKeyForPath("dir/" + longName + ".md");
        Assertions.assertTrue(key.length() <= 255);
        Assertions.assertTrue(key.contains("#"));
        Assertions.assertEquals(key, resolver.artifactKeyForPath("dir/" + longName + ".md"));
        String globKey = resolver.artifactKeyForGlobMatch("a/".repeat(60) + "deep.md");
        Assertions.assertTrue(globKey.length() <= 255);
    }

    @Test
    void producedPathOverColumnLimitRejectedAsPolicyViolation() {
        UUID runId = UUID.randomUUID();
        ArtifactPathResolver resolver = resolver(
                Mockito.mock(ExecutionArtifactVersionRepository.class),
                Mockito.mock(ExecutionNodeExecutionRepository.class));
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(UUID.randomUUID())
                .targetBranch("main")
                .flowCanonicalName("test-flow@1.0")
                .flowSnapshotJson("{}")
                .status(RunStatus.RUNNING)
                .currentNodeId("n")
                .featureRequest("test")
                .workspaceRoot(tempDir.resolve(runId.toString()).toString())
                .createdBy("test")
                .createdAt(Instant.now())
                .build();
        NodeExecutionEntity execution = nodeExecution(runId, "n", 1, Instant.now(), Instant.now());

        RunStepService.NodeFailureException ex = Assertions.assertThrows(
                RunStepService.NodeFailureException.class,
                () -> resolver.resolveProducedArtifactPath(run, execution, "node", "d".repeat(2100) + ".md"));
        Assertions.assertEquals("PATH_POLICY_VIOLATION", ex.getErrorCode());
    }

    private NodeExecutionEntity nodeExecution(
            UUID runId,
            String nodeId,
            int attemptNo,
            Instant startedAt,
            Instant finishedAt) {
        return NodeExecutionEntity.builder()
                .id(UUID.randomUUID())
                .runId(runId)
                .nodeId(nodeId)
                .nodeKind("ai")
                .attemptNo(attemptNo)
                .status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(startedAt)
                .finishedAt(finishedAt)
                .build();
    }
}
