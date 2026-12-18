package ru.hgd.sdlc.runtime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.StandaloneTestEnvironment;
import ru.hgd.sdlc.runtime.application.RuntimeIntegrationTestConfig;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.support.ActiveArtifactVersionResolver;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.support.ArtifactPathResolver;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.NodeExecutionEntity;
import ru.hgd.sdlc.domain.execution.NodeExecutionStatus;
import ru.hgd.sdlc.domain.execution.ArtifactScope;
import ru.hgd.sdlc.domain.execution.ArtifactKind;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@ContextConfiguration(initializers = StandaloneTestEnvironment.class)
@Import(RuntimeIntegrationTestConfig.class)
@DirtiesContext
class ActiveArtifactVersionTest extends RuntimeIntegrationTestBase {
    @Autowired ActiveArtifactVersionResolver activeVersions;
    @Autowired AuditTxService auditTxService;
    @Autowired RunRepositoryRepository runRepositories;
    @Autowired ArtifactPathResolver resolver;
    @Autowired RunWorkspacePaths paths;

    private UUID projectId;
    private String repoUrl;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        repoUrl = initGitRemoteRepoOnce().toUri().toString();
        projectId = createProject(repoUrl).getId();
    }

    @Test
    void activeVersionQueryIgnoresExcludedAttemptAndKeepsHistory() {
        UUID runId = ownedRun().getId();
        UUID activeId = UUID.randomUUID();
        UUID excludedId = UUID.randomUUID();
        persistAttemptHistory(execution(runId, activeId, 1, true));
        persistAttemptHistory(execution(runId, excludedId, 2, false));
        var active = auditTxService.recordArtifactVersion(runId, activeId, "producer", "report",
                "active.md", ArtifactScope.PROJECT, ArtifactKind.PRODUCED, "a", 1);
        var excluded = auditTxService.recordArtifactVersion(runId, excludedId, "producer", "report",
                "excluded.md", ArtifactScope.PROJECT, ArtifactKind.PRODUCED, "b", 1);

        assertEquals(active.getId(), activeVersions.latestActiveByKey(runId, "report").orElseThrow().getId());
        assertEquals(active.getId(), activeVersions.latestActiveByNodeAndKey(runId, "producer", "report").orElseThrow().getId());
        assertEquals(active.getId(), activeVersions.activeProducedByNode(runId, "producer").getFirst().getId());
        assertEquals(excluded.getId(), activeVersions.producedByExecution(excludedId).getFirst().getId());
    }

    @Test
    void newerActiveProducerWithoutKeyDoesNotExposeOlderAttemptVersion() {
        UUID runId = ownedRun().getId();
        UUID oldId = UUID.randomUUID();
        UUID newerId = UUID.randomUUID();
        persistAttemptHistory(execution(runId, oldId, 1, true));
        persistAttemptHistory(execution(runId, newerId, 2, true));
        auditTxService.recordArtifactVersion(runId, oldId, "producer", "report", "old.md",
                ArtifactScope.PROJECT, ArtifactKind.PRODUCED, "old", 1);
        auditTxService.recordArtifactVersion(runId, newerId, "producer", "other", "new.md",
                ArtifactScope.PROJECT, ArtifactKind.PRODUCED, "new", 1);

        assertTrue(activeVersions.latestActiveByNodeAndKey(runId, "producer", "report").isEmpty());
        assertTrue(activeVersions.latestActiveByKey(runId, "report").isEmpty());
        assertEquals("new.md", activeVersions.activeProducedByNode(runId, "producer").getFirst().getPath());
    }

    private NodeExecutionEntity execution(UUID runId, UUID id, int attempt, boolean currentLine) {
        return NodeExecutionEntity.builder().id(id).runId(runId).nodeId("producer").nodeKind("command")
                .attemptNo(attempt).currentLine(currentLine).status(NodeExecutionStatus.SUCCEEDED)
                .startedAt(Instant.now()).finishedAt(Instant.now()).build();
    }

    @Test
    void projectLiteralWithSourceRequiresActiveRecordedVersionEvenWhenFileExists() throws Exception {
        var run = ownedRun();
        Path file = projectFile(run, "left by excluded attempt");
        var excluded = persistAttemptHistory(execution(run.getId(), UUID.randomUUID(), 1, false));
        auditTxService.recordArtifactVersion(run.getId(), excluded.getId(), "producer", "report", file.toString(),
                ArtifactScope.PROJECT, ArtifactKind.PRODUCED, "old", Files.size(file));

        assertNull(resolver.resolveArtifactRefPath(run, "producer", "project", "report.md"));
        assertEquals(file, resolver.resolveArtifactRefPath(run, null, "project", "report.md"));
    }

    @Test
    void projectLiteralUsesActiveVersionPathAndCurrentWorkspaceFile() throws Exception {
        var run = ownedRun();
        Path file = projectFile(run, "current bytes B");
        var producer = persistAttemptHistory(execution(run.getId(), UUID.randomUUID(), 1, true));
        auditTxService.recordArtifactVersion(run.getId(), producer.getId(), "producer", "report", file.toString(),
                ArtifactScope.PROJECT, ArtifactKind.PRODUCED, "old-checksum", Files.size(file));

        assertEquals(file, resolver.resolveArtifactRefPath(run, "producer", "project", "report.md"));
        assertEquals("current bytes B", Files.readString(file));
    }

    @Test
    void runLiteralWithSourceRequiresRecordedVersionFromCurrentAttempt() throws Exception {
        var run = ownedRun();
        var producer = persistAttemptHistory(execution(run.getId(), UUID.randomUUID(), 2, true));
        Path file = paths.resolveRunScopeRoot(paths.resolveRunWorkspaceRoot(run)).resolve("nodes/producer/attempt-2/report.md");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "leftover");

        assertNull(resolver.resolveArtifactRefPath(run, "producer", "run", "report.md"));
        auditTxService.recordArtifactVersion(run.getId(), producer.getId(), "producer", "report", file.toString(),
                ArtifactScope.RUN, ArtifactKind.PRODUCED, "checksum", Files.size(file));
        assertEquals(file, resolver.resolveArtifactRefPath(run, "producer", "run", "report.md"));
    }

    private RunEntity ownedRun() {
        var run = persistOwnedRunFixture(RunEntity.builder().id(UUID.randomUUID()).projectId(projectId).targetBranch("main")
                .flowCanonicalName("flow@test").flowSnapshotJson("{}").checkpointMode("PER_ATTEMPT")
                .status(RunStatus.COMPLETED).currentNodeId("producer").featureRequest("test")
                .createdBy("tester").createdAt(Instant.now()).build());
        runRepositories.saveAll(List.of(RunRepositoryEntity.builder().id(UUID.randomUUID()).runId(run.getId())
                .alias("main").repoUrl(repoUrl).targetBranch("main").workBranch("main")
                .createdAt(Instant.now()).updatedAt(Instant.now()).build()));
        return run;
    }

    private Path projectFile(RunEntity run, String content) throws Exception {
        Path file = paths.resolveProjectRoot(run).resolve("report.md");
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }
}
