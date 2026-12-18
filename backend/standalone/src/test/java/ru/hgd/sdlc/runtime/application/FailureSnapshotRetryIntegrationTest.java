package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotService;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.port.out.RunWorkerQueueRepository;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.service.RunCleanupService;
import ru.hgd.sdlc.application.execution.service.RunActivityRegistry;
import ru.hgd.sdlc.application.execution.service.WorkerRegistrationSession;
import ru.hgd.sdlc.adapters.plugin.shared.WorkerWorkspaceCleanupExecutor;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.execution.support.GateCommitIdentityResolver;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.bootstrap.WorkerSchemaTestDatabase;
import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.execution.RunRepositoryEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.runtime.support.RuntimeIntegrationTestBase;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class, properties = "catalog.seed.repo-url=")
@AutoConfigureMockMvc
@ActiveProfiles({"test", "test-v2"})
@Import(RuntimeIntegrationTestConfig.class)
@Testcontainers(disabledWithoutDocker = true)
@DirtiesContext
class FailureSnapshotRetryIntegrationTest extends RuntimeIntegrationTestBase {
    @Container static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");
    @TempDir static Path volume;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        var source = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        WorkerSchemaTestDatabase.migrate(source);
        WorkerSchemaTestDatabase.setQueuePollInterval(source, Duration.ofHours(1));
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("hgsdlc.worker.workspace-root", volume::toString);
    }

    @Autowired private FailureSnapshotService snapshots;
    @Autowired private RunRepositoryRepository bindings;
    @Autowired private GateApproveCommitService approvalCommits;
    @Autowired private GateCommitIdentityResolver identities;
    @Autowired private RunCleanupService cleanup;
    @Autowired private FailureSnapshotRepository operations;
    @Autowired private ExecutionNodeExecutionRepository nodeExecutions;
    @Autowired private RunWorkerQueueRepository queue;
    @Autowired private WorkerRegistrationSession worker;
    @Autowired private WorkerWorkspaceCleanupExecutor cleanupExecutor;

    private Path remote;
    private Project project;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        remote = initGitRemoteRepoOnce();
        String remoteUrl = remote.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), remoteUrl);
        awaitWorkerSettingsApplied(worker.identity().workerId());
        project = createProject(remoteUrl);
        token = loginAsTestUser();
    }

    @Test
    void failedAiSnapshotSurvivesExistingRetryRestoringWorkBranchAndIndex() throws Exception {
        RunEntity failed = failedAiRun("snapshot-retry-ai");
        Path checkout = Path.of(failed.getWorkspaceRoot(), "main");
        String workHead = git(checkout, "rev-parse", "HEAD");
        String indexBefore = git(checkout, "ls-files", "--stage");
        Files.writeString(checkout.resolve("README.md"), "edited after failure\n");
        Files.writeString(checkout.resolve("new-file.txt"), "new after failure\n");

        var captured = capture(failed.getId(), UUID.randomUUID().toString()).snapshot();
        String sha = captured.repositories().getFirst().snapshotSha();
        assertEquals(sha, git(remote, "rev-parse", "refs/heads/failure/" + failed.getId()));
        assertEquals("edited after failure", git(checkout, "show", sha + ":README.md"));
        assertEquals("new after failure", git(checkout, "show", sha + ":new-file.txt"));

        mockMvc.perform(post("/api/runs/{runId}/retry", failed.getId())
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        await().atMost(Duration.ofSeconds(15)).until(() -> nodeExecutions.findByRunIdOrderByStartedAtAsc(failed.getId())
                .stream().filter(attempt -> "ai-start".equals(attempt.getNodeId())).count() == 2);
        waitForRunStatus(failed.getId(), Duration.ofSeconds(10), RunStatus.FAILED);
        assertEquals(workHead, git(checkout, "rev-parse", "HEAD"));
        assertEquals(indexBefore, git(checkout, "ls-files", "--stage"));
        assertFalse(Files.exists(checkout.resolve("new-file.txt")));
        assertEquals(sha, git(remote, "rev-parse", "refs/heads/failure/" + failed.getId()));
    }

    @Test
    void unknownErrorCanBeCapturedWhileExistingRetryRemainsUnavailable() throws Exception {
        RunEntity failed = failedAiRun("snapshot-unknown-error");
        failed.setErrorCode("UNKNOWN_INTEGRATION_ERROR");
        failed = runRepository.save(failed);
        Path checkout = Path.of(failed.getWorkspaceRoot(), "main");
        Files.writeString(checkout.resolve("unknown-error.txt"), "capturable\n");

        var captured = capture(failed.getId(), UUID.randomUUID().toString()).snapshot();

        assertEquals(FailureSnapshotStatus.SUCCEEDED, captured.status());
        assertEquals("capturable", git(checkout, "show", captured.repositories().getFirst().snapshotSha() + ":unknown-error.txt"));
        assertEquals(captured.repositories().getFirst().snapshotSha(),
                git(remote, "rev-parse", "refs/heads/failure/" + failed.getId()));
        mockMvc.perform(post("/api/runs/{runId}/retry", failed.getId())
                .header("Authorization", "Bearer " + token)).andExpect(status().isConflict());
    }

    @Test
    void capturesAfterGateApprovalCommitBeforeNextCheckpoint() throws Exception {
        RunEntity failed = failedAiRun("snapshot-after-gate-commit");
        Path checkout = Path.of(failed.getWorkspaceRoot(), "main");
        String checkpointRef = nodeExecutions.findFirstByRunIdAndNodeIdOrderByAttemptNoDesc(
                failed.getId(), "ai-start").orElseThrow().getCheckpointRef();
        String checkpoint = git(checkout, "rev-parse", checkpointRef);
        failed.setStatus(RunStatus.RUNNING);
        failed.setErrorCode(null);
        failed = runRepository.save(failed);
        Files.writeString(checkout.resolve("approved.txt"), "approved work\n");
        GateInstanceEntity gate = GateInstanceEntity.builder().id(UUID.randomUUID()).runId(failed.getId())
                .nodeId("approval").status(GateStatus.APPROVED).build();
        String approvalSha = approvalCommits.commitApprove(failed, gate, "approved", "tester",
                identities.resolveTechnical());
        assertNotEquals(checkpoint, approvalSha);
        failed.setStatus(RunStatus.FAILED);
        failed.setErrorCode("FAILURE_BEFORE_NEXT_CHECKPOINT");
        failed = runRepository.save(failed);
        Files.writeString(checkout.resolve("after-approval.txt"), "failure edits\n");

        var captured = capture(failed.getId(), UUID.randomUUID().toString()).snapshot();
        String snapshotSha = captured.repositories().getFirst().snapshotSha();

        assertEquals(FailureSnapshotStatus.SUCCEEDED, captured.status());
        assertEquals(approvalSha, git(checkout, "rev-parse", snapshotSha + "^"));
        assertEquals("approved work", git(checkout, "show", snapshotSha + ":approved.txt"));
        assertEquals("failure edits", git(checkout, "show", snapshotSha + ":after-approval.txt"));
        assertEquals(snapshotSha, git(remote, "rev-parse", "refs/heads/failure/" + failed.getId()));
    }

    @Test
    void committedOnlyApprovalChangesArePublishedAndRepeatIsAlreadyPushed() throws Exception {
        RunEntity failed = failedAiRun("snapshot-committed-only");
        Path checkout = Path.of(failed.getWorkspaceRoot(), "main");
        failed.setStatus(RunStatus.RUNNING);
        failed.setErrorCode(null);
        failed = runRepository.save(failed);
        Files.writeString(checkout.resolve("approved-only.txt"), "approved without edits\n");
        GateInstanceEntity gate = GateInstanceEntity.builder().id(UUID.randomUUID()).runId(failed.getId())
                .nodeId("approval").status(GateStatus.APPROVED).build();
        String approvalSha = approvalCommits.commitApprove(failed, gate, "approved", "tester",
                identities.resolveTechnical());
        failed.setStatus(RunStatus.FAILED);
        failed.setErrorCode("FAILURE_AFTER_APPROVAL");
        failed = runRepository.save(failed);

        var outcome = capture(failed.getId(), UUID.randomUUID().toString());
        var captured = outcome.snapshot();
        String snapshotSha = captured.repositories().getFirst().snapshotSha();

        assertEquals(ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome.Kind.PROCESSED,
                outcome.kind());
        assertEquals(FailureSnapshotStatus.SUCCEEDED, captured.status());
        assertEquals(approvalSha, git(checkout, "rev-parse", snapshotSha + "^"));
        assertEquals(snapshotSha, git(remote, "rev-parse", "refs/heads/failure/" + failed.getId()));
        assertEquals("approved without edits", git(remote, "show", snapshotSha + ":approved-only.txt"));

        var repeated = capture(failed.getId(), UUID.randomUUID().toString());

        assertEquals(ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome.Kind.ALREADY_PUSHED,
                repeated.kind());
        assertEquals(captured.operationId(), repeated.snapshot().operationId());
        assertEquals(snapshotSha, git(remote, "rev-parse", "refs/heads/failure/" + failed.getId()));
    }

    @Test
    void partialMultiRepositoryPushIsReconciledBeforeNewKeyCapturesOwnSnapshot() throws Exception {
        RunEntity failed = failedAiRun("snapshot-multi-repo");
        Path otherRemote = initGitRemoteRepo(tempDir.resolve("other-remote"));
        Path otherCheckout = Path.of(failed.getWorkspaceRoot(), "other");
        git(tempDir, "clone", otherRemote.toUri().toString(), otherCheckout.toString());
        bindings.saveAll(List.of(RunRepositoryEntity.builder().id(UUID.randomUUID()).runId(failed.getId())
                .alias("other").repoUrl(otherRemote.toUri().toString()).targetBranch("main")
                .workBranch("main").selectionOrder(1).createdAt(java.time.Instant.now())
                .updatedAt(java.time.Instant.now()).build()));
        Files.writeString(otherCheckout.resolve("other-edit.txt"), "first edit\n");
        Path hook = otherRemote.resolve("hooks/pre-receive");
        Files.writeString(hook, "#!/bin/sh\nexit 1\n");
        hook.toFile().setExecutable(true);

        var partial = capture(failed.getId(), UUID.randomUUID().toString()).snapshot();
        String mainSha = partial.repositories().stream().filter(repository -> repository.alias().equals("main"))
                .findFirst().orElseThrow().snapshotSha();
        String otherSha = partial.repositories().stream().filter(repository -> repository.alias().equals("other"))
                .findFirst().orElseThrow().snapshotSha();
        assertEquals(FailureSnapshotStatus.PARTIAL, partial.status());
        assertEquals(mainSha, git(remote, "rev-parse", "refs/heads/failure/" + failed.getId()));
        Files.delete(hook);

        String secondKey = UUID.randomUUID().toString();
        var retryOutcome = capture(failed.getId(), secondKey);
        var second = retryOutcome.snapshot();

        assertEquals(ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome.Kind.PROCESSED,
                retryOutcome.kind());
        assertNotEquals(partial.operationId(), second.operationId());
        assertEquals(FailureSnapshotStatus.SUCCEEDED, second.status());
        assertEquals(FailureSnapshotStatus.SUCCEEDED,
                operations.findByIdAndRunId(partial.operationId(), failed.getId()).orElseThrow().getStatus());
        String secondMainSha = second.repositories().stream().filter(repository -> repository.alias().equals("main"))
                .findFirst().orElseThrow().snapshotSha();
        String secondOtherSha = second.repositories().stream().filter(repository -> repository.alias().equals("other"))
                .findFirst().orElseThrow().snapshotSha();
        assertNotEquals(mainSha, secondMainSha);
        assertNotEquals(otherSha, secondOtherSha);
        assertEquals(secondOtherSha, git(otherRemote, "rev-parse", "refs/heads/failure/" + failed.getId()));
        assertEquals("first edit", git(otherCheckout, "show", secondOtherSha + ":other-edit.txt"));
        assertEquals(secondMainSha, git(remote, "rev-parse", "refs/heads/failure/" + failed.getId()));
        Files.writeString(otherCheckout.resolve("other-edit.txt"), "later edit\n");
        var replayed = capture(failed.getId(), secondKey);
        assertEquals(second.operationId(), replayed.snapshot().operationId());
        assertEquals(secondOtherSha, replayed.snapshot().repositories().stream()
                .filter(repository -> repository.alias().equals("other")).findFirst().orElseThrow().snapshotSha());
        assertEquals(secondOtherSha, git(otherRemote, "rev-parse", "refs/heads/failure/" + failed.getId()));
    }

    @Test
    void explicitRunPurgeCascadesSnapshotRowsAndKeepsRemoteFailureBranch() throws Exception {
        RunEntity failed = failedAiRun("snapshot-purge");
        Path runRoot = Path.of(failed.getWorkspaceRoot());
        Files.writeString(runRoot.resolve("main/purge-edit.txt"), "saved before purge\n");
        var captured = capture(failed.getId(), UUID.randomUUID().toString()).snapshot();
        String sha = captured.repositories().getFirst().snapshotSha();
        assertTrue(fixtureContext.getBean(RunActivityRegistry.class).awaitWorkerWriters(Duration.ofSeconds(10)));

        var purged = cleanup.purgeRunsBefore(new PurgeRunsBeforeCommand(
                java.time.Instant.now().plusSeconds(60), false, "tester"));

        assertEquals(1, purged.candidateRunCount());
        assertTrue(runRepository.findById(failed.getId()).isEmpty());
        assertTrue(operations.findByIdAndRunId(captured.operationId(), failed.getId()).isEmpty());
        cleanupExecutor.poll();
        assertOwnerRunCleanupResult(failed.getId(), runRoot);
        assertEquals(sha, git(remote, "rev-parse", "refs/heads/failure/" + failed.getId()));
    }

    private ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome capture(UUID runId, String requestKey) {
        return snapshots.captureOwned(queue.findOwnedRun(worker.identity(), runId).orElseThrow(), requestKey, "tester");
    }

    private RunEntity failedAiRun(String flowId) throws Exception {
        var flow = createPublishedFlow(flowId, """
                id: %s
                version: "1.0"
                canonical_name: %s@1.0
                title: Failed AI snapshot
                description: AI failure checkpoint and retry proof
                status: published
                start_node_id: ai-start
                failure_node_id: terminal-fail
                fail_on_missing_declared_output: true
                fail_on_missing_expected_mutation: true

                nodes:
                  - id: ai-start
                    title: AI Start
                    type: ai
                    routing_type: static
                    checkpoint_before_run: true
                    execution_context: []
                    instruction: |
                      Produce no repository mutation
                    skill_refs: []
                    produced_artifacts: []
                    expected_mutations:
                      - scope: project
                        path: README.md
                        required: true
                    on_success:
                      transition: terminal-success
                    on_failure:
                      transition: terminal-fail

                  - id: terminal-success
                    title: Success
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []

                  - id: terminal-fail
                    title: Failure
                    type: terminal
                    execution_context: []
                    produced_artifacts: []
                    expected_mutations: []
                """.formatted(flowId, flowId), "ai-start");
        var response = mockMvc.perform(post("/api/runs")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("project_id", project.getId(),
                                "flow_canonical_name", flow.getCanonicalName(), "feature_request", "Capture failed run",
                                "publish_mode", "branch", "ai_session_mode", "isolated_attempt_sessions"))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(objectMapper.readTree(response).path("data").path("run_id").asText());
        return waitForRunStatus(id, Duration.ofSeconds(10), RunStatus.FAILED);
    }

    private String git(Path directory, String... arguments) throws Exception {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command).directory(directory.toFile())
                .redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), () -> String.join(" ", command) + "\n" + output);
        return output.strip();
    }
}
