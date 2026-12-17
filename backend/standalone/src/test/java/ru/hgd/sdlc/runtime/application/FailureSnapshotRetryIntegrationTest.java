package ru.hgd.sdlc.runtime.application;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome;
import ru.hgd.sdlc.application.execution.service.FailureSnapshotService;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.port.out.FailureSnapshotRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.command.PurgeRunsBeforeCommand;
import ru.hgd.sdlc.application.execution.service.RunCleanupService;
import ru.hgd.sdlc.application.execution.support.GateApproveCommitService;
import ru.hgd.sdlc.application.execution.support.GateCommitIdentityResolver;
import ru.hgd.sdlc.bootstrap.HgdSdlcApplication;
import ru.hgd.sdlc.domain.execution.FailureSnapshotStatus;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunPublishMode;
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
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(classes = HgdSdlcApplication.class)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(RuntimeIntegrationTestConfig.class)
class FailureSnapshotRetryIntegrationTest extends RuntimeIntegrationTestBase {
    @Autowired private FailureSnapshotService snapshots;
    @Autowired private RunRepositoryRepository bindings;
    @Autowired private GateApproveCommitService approvalCommits;
    @Autowired private GateCommitIdentityResolver identities;
    @Autowired private RunCleanupService cleanup;
    @Autowired private FailureSnapshotRepository operations;
    @Autowired private ExecutionNodeExecutionRepository nodeExecutions;

    private Path remote;
    private Project project;
    private String token;

    @BeforeEach
    void setUp() throws Exception {
        resetRuntimeData();
        remote = initGitRemoteRepoOnce();
        String remoteUrl = remote.toUri().toString();
        configureRuntime(tempDir.resolve("workspace"), remoteUrl);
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

        var captured = snapshots.capture(failed.getId(), UUID.randomUUID().toString(), "tester").snapshot();
        String sha = captured.repositories().getFirst().snapshotSha();
        assertEquals(sha, git(remote, "rev-parse", "refs/heads/failure/" + failed.getId()));
        assertEquals("edited after failure", git(checkout, "show", sha + ":README.md"));
        assertEquals("new after failure", git(checkout, "show", sha + ":new-file.txt"));

        mockMvc.perform(post("/api/runs/{runId}/retry", failed.getId())
                .header("Authorization", "Bearer " + token)).andExpect(status().isOk());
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

        var captured = snapshots.capture(failed.getId(), UUID.randomUUID().toString(), "tester").snapshot();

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

        var captured = snapshots.capture(failed.getId(), UUID.randomUUID().toString(), "tester").snapshot();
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

        var outcome = snapshots.capture(failed.getId(), UUID.randomUUID().toString(), "tester");
        var captured = outcome.snapshot();
        String snapshotSha = captured.repositories().getFirst().snapshotSha();

        assertEquals(ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome.Kind.PROCESSED,
                outcome.kind());
        assertEquals(FailureSnapshotStatus.SUCCEEDED, captured.status());
        assertEquals(approvalSha, git(checkout, "rev-parse", snapshotSha + "^"));
        assertEquals(snapshotSha, git(remote, "rev-parse", "refs/heads/failure/" + failed.getId()));
        assertEquals("approved without edits", git(remote, "show", snapshotSha + ":approved-only.txt"));

        var repeated = snapshots.capture(failed.getId(), UUID.randomUUID().toString(), "tester");

        assertEquals(ru.hgd.sdlc.application.execution.result.CaptureFailureSnapshotOutcome.Kind.ALREADY_PUSHED,
                repeated.kind());
        assertEquals(captured.operationId(), repeated.snapshot().operationId());
        assertEquals(snapshotSha, git(remote, "rev-parse", "refs/heads/failure/" + failed.getId()));
    }

    @Test
    void unchangedDefaultSnapshotKeepsItsReceiptAfterRemoteBranchDeletion() throws Exception {
        var run = failedAiRun("snapshot-unchanged-default");
        Files.writeString(Path.of(run.getWorkspaceRoot(), "main", "draft.txt"), "draft");
        var first = snapshots.capture(run.getId(), UUID.randomUUID().toString(), "tester").snapshot();
        git(remote, "branch", "-D", first.branch());

        var repeated = snapshots.capture(run.getId(), UUID.randomUUID().toString(), "tester");

        assertEquals(CaptureFailureSnapshotOutcome.Kind.ALREADY_PUSHED, repeated.kind());
        assertEquals(first.operationId(), repeated.snapshot().operationId());
        assertEquals("", git(remote, "branch", "--list", first.branch()));
    }

    @Test
    void switchingBranchesKeepsIndependentSnapshotChains() throws Exception {
        RunEntity failed = failedAiRun("snapshot-branch-chain");
        UUID id = failed.getId();
        Path draft = Path.of(failed.getWorkspaceRoot(), "main", "draft.txt");
        Files.writeString(draft, "draft");
        String a = "feature/a";
        String b = "feature/b";
        Path checkout = draft.getParent();
        git(checkout, "branch", a, "HEAD");
        String local = git(checkout, "rev-parse", a);
        git(checkout, "push", "origin", a);
        var standard = snapshots.capture(id, UUID.randomUUID().toString(), "tester").snapshot();
        var firstA = snapshots.capture(id, UUID.randomUUID().toString(), a, "tester", null).snapshot();
        var firstB = snapshots.capture(id, UUID.randomUUID().toString(), b, "tester", null).snapshot();
        var againA = snapshots.capture(id, UUID.randomUUID().toString(), a, "tester", null);
        assertNotEquals(firstA.operationId(), firstB.operationId());
        assertEquals(CaptureFailureSnapshotOutcome.Kind.ALREADY_PUSHED, againA.kind());
        assertEquals(firstA.operationId(), againA.snapshot().operationId());
        var againDefault = snapshots.capture(id, UUID.randomUUID().toString(), "tester");
        assertEquals(CaptureFailureSnapshotOutcome.Kind.ALREADY_PUSHED, againDefault.kind());
        assertEquals(standard.operationId(), againDefault.snapshot().operationId());
        Files.writeString(draft, "updated");
        snapshots.capture(id, UUID.randomUUID().toString(), a, "tester", null);
        assertEquals(firstA.repositories().getFirst().snapshotSha(), git(remote, "rev-parse", "refs/heads/feature/a^"));
        assertEquals(firstB.repositories().getFirst().snapshotSha(), git(remote, "rev-parse", "refs/heads/feature/b"));
        assertEquals("updated", git(remote, "show", "feature/a:draft.txt"));
        assertEquals("draft", git(remote, "show", "feature/b:draft.txt"));
        assertEquals(local, git(checkout, "rev-parse", a));
        assertEquals(standard.repositories().getFirst().snapshotSha(), git(remote, "rev-parse", standard.branch()));
    }

    @Test
    void rejectedNestedBranchDoesNotBreakLaterSnapshotsToItsParent() throws Exception {
        var run = failedAiRun("snapshot-branch-correction");
        UUID id = run.getId();
        Path draft = Path.of(run.getWorkspaceRoot(), "main", "draft.txt");
        Files.writeString(draft, "first");
        git(remote, "branch", "topic", "HEAD");

        var rejected = snapshots.capture(id, UUID.randomUUID().toString(), "topic/sub", "tester", null).snapshot();
        assertEquals(FailureSnapshotStatus.FAILED, rejected.status());
        var first = snapshots.capture(id, UUID.randomUUID().toString(), "topic", "tester", null).snapshot();
        assertEquals(FailureSnapshotStatus.SUCCEEDED, first.status());

        Files.writeString(draft, "updated");
        var second = snapshots.capture(id, UUID.randomUUID().toString(), "topic", "tester", null).snapshot();
        assertEquals(FailureSnapshotStatus.SUCCEEDED, second.status());
        assertEquals(first.repositories().getFirst().snapshotSha(), git(remote, "rev-parse", "topic^"));
        assertEquals("updated", git(remote, "show", "topic:draft.txt"));
    }

    @Test
    void retryUsesOriginalBranchAndShaOnlyWhenRequested() throws Exception {
        var run = failedAiRun("snapshot-retry-branch");
        Path draft = Path.of(run.getWorkspaceRoot(), "main", "draft.txt");
        Files.writeString(draft, "original");
        Path hook = remote.resolve("hooks/pre-receive");
        Files.writeString(hook, "#!/bin/sh\nexit 1\n");
        hook.toFile().setExecutable(true);
        var failed = snapshots.capture(run.getId(), UUID.randomUUID().toString(), "draft/one", "tester", null).snapshot();
        Files.delete(hook);
        assertEquals(FailureSnapshotStatus.FAILED, failed.status());

        Files.writeString(draft, "updated");
        snapshots.capture(run.getId(), UUID.randomUUID().toString(), "tester");
        assertEquals("", git(remote, "branch", "--list", "draft/one"));

        snapshots.retryPush(run.getId(), failed.operationId(), "tester");
        assertEquals(failed.repositories().getFirst().snapshotSha(), git(remote, "rev-parse", "draft/one"));
        assertEquals("original", git(remote, "show", "draft/one:draft.txt"));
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

        var partial = snapshots.capture(failed.getId(), UUID.randomUUID().toString(), "tester").snapshot();
        String mainSha = partial.repositories().stream().filter(repository -> repository.alias().equals("main"))
                .findFirst().orElseThrow().snapshotSha();
        String otherSha = partial.repositories().stream().filter(repository -> repository.alias().equals("other"))
                .findFirst().orElseThrow().snapshotSha();
        assertEquals(FailureSnapshotStatus.PARTIAL, partial.status());
        assertEquals(mainSha, git(remote, "rev-parse", "refs/heads/failure/" + failed.getId()));
        Files.delete(hook);

        String secondKey = UUID.randomUUID().toString();
        var retryOutcome = snapshots.capture(failed.getId(), secondKey, "tester");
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
        var replayed = snapshots.capture(failed.getId(), secondKey, "tester");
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
        var captured = snapshots.capture(failed.getId(), UUID.randomUUID().toString(), "tester").snapshot();
        String sha = captured.repositories().getFirst().snapshotSha();

        var purged = cleanup.purgeRunsBefore(new PurgeRunsBeforeCommand(
                java.time.Instant.now().plusSeconds(60), false, "tester"));

        assertEquals(1, purged.candidateRunCount());
        assertTrue(runRepository.findById(failed.getId()).isEmpty());
        assertTrue(operations.findByIdAndRunId(captured.operationId(), failed.getId()).isEmpty());
        assertFalse(Files.exists(runRoot));
        assertEquals(sha, git(remote, "rev-parse", "refs/heads/failure/" + failed.getId()));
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
        UUID id = createRunViaApi(token, project.getId(), flow.getCanonicalName(), "Capture failed run");
        RunEntity failed = waitForRunStatus(id, Duration.ofSeconds(10), RunStatus.FAILED);
        failed.setPublishMode(RunPublishMode.BRANCH);
        return runRepository.save(failed);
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
