package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.service.WorkerRunProcessStateService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.application.execution.port.out.RunGitIdentitySettings;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateKind;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.GateCommitIdentityMode;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

class GateApproveCommitServiceGitIntegrationTest {

    @TempDir
    Path tempDir;

    @Test
    void reviewUsesPrivateIndexInsideRunAndPreservesStagedChanges() throws Exception {
        Path root = Files.createDirectory(tempDir.resolve("run"));
        Path repo = initializeRepository(root.resolve("review"));
        Files.writeString(repo.resolve("README.md"), "staged");
        git(repo, "add", "README.md");
        Files.writeString(repo.resolve("README.md"), "working tree");
        var index = Files.readAllBytes(repo.resolve(".git/index"));
        var indexes = new ArrayList<Path>();
        var fixture = fixture(List.of(repo), UUID.randomUUID(), delegate -> request -> {
            String value = request.environment().get("GIT_INDEX_FILE");
            if (value != null) {
                Path file = Path.of(value);
                Assertions.assertEquals(root, request.sandbox().workspace());
                Assertions.assertEquals(repo, request.workingDirectory());
                Assertions.assertTrue(file.startsWith(root.resolve(".hgsdlc")), value);
                indexes.add(file);
            }
            return delegate.execute(request);
        }, root);
        String head = git(repo, "rev-parse", "HEAD").trim();
        var trees = fixture.service().captureReviewTreeShas(fixture.run(), Map.of("main", head));

        Assertions.assertEquals(3, indexes.size());
        Assertions.assertEquals(1, indexes.stream().distinct().count());
        Assertions.assertFalse(Files.exists(indexes.getFirst().getParent()));
        Assertions.assertEquals("working tree", git(repo, "show", trees.get("main") + ":README.md").trim());
        Assertions.assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
    }

    @Test
    void reviewRejectsRedirectedRunMetadataBeforeStartingGit() throws Exception {
        Path root = Files.createDirectory(tempDir.resolve("run"));
        Path repo = initializeRepository(root.resolve("review"));
        Path outside = Files.createDirectory(tempDir.resolve("other-run"));
        Files.createSymbolicLink(root.resolve(".hgsdlc"), outside);
        var fixture = fixture(List.of(repo), UUID.randomUUID(), delegate -> request -> {
            throw new AssertionError("Git must not start with redirected metadata");
        }, root);
        String head = git(repo, "rev-parse", "HEAD").trim();

        Assertions.assertThrows(ValidationException.class, () ->
                fixture.service().captureReviewTreeShas(fixture.run(), Map.of("main", head)));
        try (var entries = Files.list(outside)) {
            Assertions.assertEquals(0, entries.count());
        }
    }

    @Test
    void failedReviewRemovesItsTemporaryIndexAndLock() throws Exception {
        Path root = Files.createDirectory(tempDir.resolve("run"));
        Path repo = initializeRepository(root.resolve("review"));
        var indexes = new ArrayList<Path>();
        var fixture = fixture(List.of(repo), UUID.randomUUID(), delegate -> request -> {
            if (request.command().contains("add")) {
                Path index = Path.of(request.environment().get("GIT_INDEX_FILE"));
                indexes.add(index);
                Files.createFile(index.resolveSibling("review.index.lock"));
                throw new IOException("simulated failure");
            }
            return delegate.execute(request);
        }, root);
        String head = git(repo, "rev-parse", "HEAD").trim();

        Assertions.assertThrows(ValidationException.class, () ->
                fixture.service().captureReviewTreeShas(fixture.run(), Map.of("main", head)));
        Assertions.assertFalse(Files.exists(indexes.getFirst().getParent()));
    }

    @Test
    void platformApprovalUsesHumanAuthorAndTechnicalCommitterOnlyForApprovalCommit() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("platform"));
        List<ProcessExecutionPort.ProcessExecutionRequest> requests = new ArrayList<>();
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID(), delegate -> request -> {
            requests.add(request);
            return delegate.execute(request);
        });
        var identity = identity("alice", "alice@hgsdlc.com", "hgsdlc", "hgsdlc@sdlc.com",
                GateCommitIdentityMode.PLATFORM_USER);
        Mockito.when(fixture.identitySettings().runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("hgsdlc", "hgsdlc@sdlc.com"));

        fixture.service().commitApproveRepositories(fixture.run(), fixture.gate(), "Looks good", "alice", identity);

        Assertions.assertEquals(List.of("alice", "alice@hgsdlc.com", "hgsdlc", "hgsdlc@sdlc.com"),
                commitIdentity(repository));
        Assertions.assertTrue(git(repository, "show", "-s", "--format=%B", "HEAD")
                .lines().anyMatch("Approved-By: alice"::equals));
        Assertions.assertEquals("fixture", git(repository, "config", "user.name").trim());
        Assertions.assertEquals("fixture@example.com", git(repository, "config", "user.email").trim());
        Assertions.assertEquals(1, requests.stream().filter(request -> request.command().contains("status")).count());
        Assertions.assertEquals(1, requests.stream().filter(request -> request.command().contains("commit")).count());
        Assertions.assertTrue(requests.stream().filter(request -> !request.command().contains("commit"))
                .allMatch(request -> request.environment().isEmpty()));
        Assertions.assertEquals(Map.of("GIT_AUTHOR_NAME", "alice", "GIT_AUTHOR_EMAIL", "alice@hgsdlc.com",
                        "GIT_COMMITTER_NAME", "hgsdlc", "GIT_COMMITTER_EMAIL", "hgsdlc@sdlc.com"),
                requests.stream().filter(request -> request.command().contains("commit"))
                        .findFirst().orElseThrow().environment());

        git(repository, "commit", "--allow-empty", "-m", "later unrelated commit");
        Assertions.assertEquals(List.of("fixture", "fixture@example.com", "fixture", "fixture@example.com"),
                commitIdentity(repository));
    }

    @Test
    void revokedOwnerCannotStageOrCommitAnAcceptedReview() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("revoked"));
        var requests = new ArrayList<ProcessExecutionPort.ProcessExecutionRequest>();
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID(), delegate -> request -> {
            requests.add(request);
            return delegate.execute(request);
        });
        String head = git(repository, "rev-parse", "HEAD").trim();
        String status = git(repository, "status", "--porcelain");
        var heads = Map.of("main", head);
        var trees = fixture.service().captureReviewTreeShas(fixture.run(), heads);
        requests.clear();
        var accepted = new GateApproveCommitService.AcceptedReview(heads, trees, () -> false);
        var identity = identity("technical", "technical@example.com", "technical", "technical@example.com",
                GateCommitIdentityMode.TECHNICAL);

        Assertions.assertThrows(ru.hgd.sdlc.domain.shared.ConflictException.class, () ->
                fixture.service().commitApproveRepositories(fixture.run(), fixture.gate(), "Approved", "alice",
                        identity, accepted));

        Assertions.assertTrue(requests.isEmpty());
        Assertions.assertEquals(head, git(repository, "rev-parse", "HEAD").trim());
        Assertions.assertEquals(status, git(repository, "status", "--porcelain"));
    }

    @Test
    void separateGateApprovalsUseEachHumanAuthor() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("separate-gates"));
        UUID sessionId = UUID.randomUUID();
        Fixture fixture = fixture(List.of(repository), sessionId);
        var firstIdentity = identity("alice_qa", "alice_qa@hgsdlc.com", "technical", "technical@example.com",
                GateCommitIdentityMode.PLATFORM_USER);
        var secondIdentity = identity("bob.dev", "bob.dev@hgsdlc.com", "technical", "technical@example.com",
                GateCommitIdentityMode.PLATFORM_USER);

        fixture.service().commitApproveRepositories(fixture.run(), fixture.gate(), "First approval",
                "alice_qa", firstIdentity);
        String firstSha = git(repository, "rev-parse", "HEAD").trim();
        GateInstanceEntity secondGate = GateInstanceEntity.builder()
                .id(UUID.randomUUID())
                .runId(fixture.run().getId())
                .nodeExecutionId(UUID.randomUUID())
                .nodeId("approve-second")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson(new ObjectMapper().writeValueAsString(Map.of(
                        "takeover_session_id", sessionId.toString()
                )))
                .openedAt(Instant.now())
                .build();

        fixture.service().commitApproveRepositories(fixture.run(), secondGate, "Second approval",
                "bob.dev", secondIdentity);
        String secondSha = git(repository, "rev-parse", "HEAD").trim();

        Assertions.assertNotEquals(firstSha, secondSha);
        Assertions.assertEquals(List.of("alice_qa", "alice_qa@hgsdlc.com", "technical", "technical@example.com"),
                git(repository, "show", "-s", "--format=%an%n%ae%n%cn%n%ce", firstSha).trim().lines().toList());
        Assertions.assertTrue(git(repository, "show", "-s", "--format=%B", firstSha)
                .lines().anyMatch("Approved-By: alice_qa"::equals));
        Assertions.assertEquals(List.of("bob.dev", "bob.dev@hgsdlc.com", "technical", "technical@example.com"),
                commitIdentity(repository));
        Assertions.assertTrue(git(repository, "show", "-s", "--format=%B", secondSha)
                .lines().anyMatch("Approved-By: bob.dev"::equals));
        Assertions.assertEquals("3", git(repository, "rev-list", "--count", "HEAD").trim());
    }

    @Test
    void singleRepositoryApprovalUsesPassedPlatformIdentity() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("single-platform"));
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID());
        var identity = identity("alice", "alice@hgsdlc.com", "hgsdlc", "hgsdlc@sdlc.com",
                GateCommitIdentityMode.PLATFORM_USER);

        fixture.service().commitApprove(fixture.run(), fixture.gate(), "Looks good", "alice", identity);

        Assertions.assertEquals(List.of("alice", "alice@hgsdlc.com", "hgsdlc", "hgsdlc@sdlc.com"),
                commitIdentity(repository));
        Assertions.assertEquals("fixture", git(repository, "config", "user.name").trim());
    }

    @Test
    void technicalApprovalUsesFrozenLocalGitIdentityForBothRoles() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("technical"));
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID());
        var identity = identity("technical", "technical@example.com", "technical", "technical@example.com",
                GateCommitIdentityMode.TECHNICAL);
        Mockito.when(fixture.identitySettings().runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("changed-after-resolution", "changed@example.com"));

        fixture.service().commitApproveRepositories(fixture.run(), fixture.gate(), "Looks good", "alice", identity);

        Assertions.assertEquals(List.of("technical", "technical@example.com", "technical", "technical@example.com"),
                commitIdentity(repository));
        Assertions.assertTrue(git(repository, "show", "-s", "--format=%B", "HEAD")
                .lines().anyMatch("Approved-By: alice"::equals));
    }

    @Test
    void shippedTechnicalDefaultsApplyToBothGitRoles() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("defaults"));
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID());
        Mockito.when(fixture.identitySettings().runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("hgsdlc", "hgsdlc@sdlc.com"));

        fixture.service().commitApproveRepositories(fixture.run(), fixture.gate(), "Looks good", "system");

        Assertions.assertEquals(List.of("hgsdlc", "hgsdlc@sdlc.com", "hgsdlc", "hgsdlc@sdlc.com"),
                commitIdentity(repository));
        Assertions.assertTrue(git(repository, "show", "-s", "--format=%B", "HEAD")
                .lines().anyMatch("Approved-By: system"::equals));
    }

    @Test
    void controlCharactersInApproverNeverReachGitOrCommitMessage() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("main"));
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID());
        String baseline = git(repository, "rev-parse", "HEAD");
        String originalConfig = git(repository, "config", "user.name");
        var identity = new GateCommitIdentityResolver.ApprovalIdentity("runtime", "runtime@example.com",
                "runtime", "runtime@example.com", ru.hgd.sdlc.domain.project.GateCommitIdentityMode.TECHNICAL);

        for (String login : List.of("legacy\nInjected-Trailer: yes", "legacy\rInjected-Trailer: yes")) {
            Assertions.assertThrows(ValidationException.class,
                    () -> fixture.service().commitApprove(fixture.run(), fixture.gate(), null, login));
            Assertions.assertThrows(ValidationException.class,
                    () -> fixture.service().commitApproveRepositories(
                            fixture.run(), fixture.gate(), null, login, identity));
            Assertions.assertThrows(ValidationException.class,
                    () -> fixture.service().commitApproveRepositories(
                            fixture.run(), fixture.gate(), null, login));
        }
        Assertions.assertEquals(baseline, git(repository, "rev-parse", "HEAD"));
        Assertions.assertEquals(originalConfig, git(repository, "config", "user.name"));
    }

    @Test
    void databaseRollbackThenRetryReusesOneRealApprovalCommit() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("main"));
        String remoteHeadBeforeApproval = git(repository, "rev-parse", "HEAD").trim();
        UUID takeoverSessionId = UUID.randomUUID();
        Fixture fixture = fixture(List.of(repository), takeoverSessionId);

        Assertions.assertThrows(SimulatedDatabaseFailure.class, () -> {
            fixture.service().commitApproveRepositories(
                    fixture.run(), fixture.gate(), "Looks good", "alice");
            throw new SimulatedDatabaseFailure();
        });
        String firstApprovalSha = git(repository, "rev-parse", "HEAD").trim();

        List<GateApproveCommitService.RepositoryCommitResult> retried =
                fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice");

        Assertions.assertEquals(firstApprovalSha, retried.getFirst().commitSha());
        Assertions.assertEquals("reused", retried.getFirst().status());
        Assertions.assertEquals("2", git(repository, "rev-list", "--count", "HEAD").trim());
        RunRepositoryWorkspace workspace = new RunRepositoryWorkspace(
                fixture.run().getId(), "main", repository, null, "main", "work/demo", null);
        Assertions.assertEquals(
                Optional.of(firstApprovalSha),
                fixture.service().reusableApprovalHeadOnBase(
                        fixture.run(), fixture.gate(), workspace, remoteHeadBeforeApproval)
        );
        Assertions.assertTrue(fixture.service().reusableApprovalHeadOnBase(
                fixture.run(), fixture.gate(), workspace, "0000000000000000000000000000000000000000").isEmpty());
        Assertions.assertTrue(git(repository, "show", "-s", "--format=%B", "HEAD")
                .lines()
                .anyMatch((line) -> line.equals("HGSDLC-Approval-Operation: " + fixture.operationMarker())));
    }

    @Test
    void partialMultiRepositoryFailureRetriesWithoutDuplicateApprovalCommits() throws Exception {
        Path mainRepository = initializeRepository(tempDir.resolve("main"));
        Path frontendRepository = initializeRepository(tempDir.resolve("frontend"));
        UUID takeoverSessionId = UUID.randomUUID();
        AtomicBoolean failFrontendCommitOnce = new AtomicBoolean(true);
        Fixture fixture = fixture(
                List.of(mainRepository, frontendRepository),
                takeoverSessionId,
                (delegate) -> (request) -> {
                    if (request.workingDirectory().equals(frontendRepository)
                            && request.command().size() > 1
                            && "commit".equals(request.command().get(1))
                            && failFrontendCommitOnce.compareAndSet(true, false)) {
                        return new ProcessExecutionPort.ProcessExecutionResult(
                                1,
                                "",
                                "simulated repository commit failure",
                                request.stdoutPath().toString(),
                                request.stderrPath().toString()
                        );
                    }
                    return delegate.execute(request);
                }
        );

        var initialIdentity = identity("alice", "alice@hgsdlc.com", "technical-first", "first@example.com",
                GateCommitIdentityMode.PLATFORM_USER);
        Assertions.assertThrows(ValidationException.class, () -> fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Looks good", "alice", initialIdentity));
        String firstRepositoryApprovalSha = git(mainRepository, "rev-parse", "HEAD").trim();
        List<String> firstIdentity = commitIdentity(mainRepository);
        String firstMessage = git(mainRepository, "show", "-s", "--format=%B", "HEAD");
        Assertions.assertEquals("2", git(mainRepository, "rev-list", "--count", "HEAD").trim());
        Assertions.assertEquals("1", git(frontendRepository, "rev-list", "--count", "HEAD").trim());

        Mockito.when(fixture.identitySettings().runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("technical-new", "new@example.com"));
        git(frontendRepository, "config", "user.name", "configured-new");
        git(frontendRepository, "config", "user.email", "configured-new@example.com");
        var changedIdentity = identity("someone-else", "someone-else@hgsdlc.com", "technical-new",
                "new@example.com", GateCommitIdentityMode.PLATFORM_USER);

        List<GateApproveCommitService.RepositoryCommitResult> retried =
                fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice", changedIdentity);

        Assertions.assertEquals(List.of("reused", "committed_empty"),
                retried.stream().map(GateApproveCommitService.RepositoryCommitResult::status).toList());
        Assertions.assertEquals(firstRepositoryApprovalSha, retried.getFirst().commitSha());
        Assertions.assertEquals(git(frontendRepository, "rev-parse", "HEAD").trim(), retried.get(1).commitSha());
        Assertions.assertEquals("2", git(mainRepository, "rev-list", "--count", "HEAD").trim());
        Assertions.assertEquals("2", git(frontendRepository, "rev-list", "--count", "HEAD").trim());
        Assertions.assertEquals(firstIdentity, commitIdentity(mainRepository));
        Assertions.assertEquals(firstMessage, git(mainRepository, "show", "-s", "--format=%B", "HEAD"));
        Assertions.assertEquals(firstIdentity, commitIdentity(frontendRepository));
        Assertions.assertTrue(git(frontendRepository, "show", "-s", "--format=%B", "HEAD")
                .lines().anyMatch("Approved-By: alice"::equals));
    }

    @Test
    void partialApprovalRetryByDifferentUserPreservesOriginalMessageAcrossRepositories() throws Exception {
        Path first = initializeRepository(tempDir.resolve("message-first"));
        Path second = initializeRepository(tempDir.resolve("message-second"));
        Fixture fixture = fixtureFailingSecondCommitOnce(first, second);
        var alice = identity("alice", "alice@hgsdlc.com", "technical", "technical@example.com",
                GateCommitIdentityMode.PLATFORM_USER);
        Assertions.assertThrows(ValidationException.class, () -> fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Alice approved", "alice", alice));
        String originalSha = git(first, "rev-parse", "HEAD").trim();
        String originalMessage = git(first, "show", "-s", "--format=%B", "HEAD");

        var bob = identity("bob", "bob@hgsdlc.com", "new-technical", "new-technical@example.com",
                GateCommitIdentityMode.PLATFORM_USER);
        var result = fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Bob changed the comment", "bob", bob);

        Assertions.assertEquals(List.of("reused", "committed_empty"),
                result.stream().map(GateApproveCommitService.RepositoryCommitResult::status).toList());
        Assertions.assertEquals(originalSha, result.getFirst().commitSha());
        Assertions.assertEquals(originalMessage, git(second, "show", "-s", "--format=%B", "HEAD"));
        Assertions.assertEquals(commitIdentity(first), commitIdentity(second));
    }

    @Test
    void retryPreservesPlatformModeWhenAuthorAndCommitterMatchAndRequestedModeChanges() throws Exception {
        Path first = initializeRepository(tempDir.resolve("same-platform-first"));
        Path missing = initializeRepository(tempDir.resolve("same-platform-missing"));
        Fixture fixture = fixtureFailingSecondCommitOnce(first, missing);
        var original = identity("alice", "alice@hgsdlc.com", "alice", "alice@hgsdlc.com",
                GateCommitIdentityMode.PLATFORM_USER);
        Assertions.assertThrows(ValidationException.class, () -> fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Looks good", "alice", original));
        String firstSha = git(first, "rev-parse", "HEAD").trim();
        Assertions.assertTrue(git(first, "show", "-s", "--format=%B", "HEAD")
                .lines().anyMatch("HGSDLC-Approval-Identity-Mode: platform_user"::equals));

        var changed = identity("new-technical", "new@example.com", "new-technical", "new@example.com",
                GateCommitIdentityMode.TECHNICAL);
        Mockito.when(fixture.identitySettings().runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("  ", null));
        var results = fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Looks good", "alice", changed);

        Assertions.assertEquals(firstSha, results.getFirst().commitSha());
        Assertions.assertEquals(List.of("alice", "alice@hgsdlc.com", "alice", "alice@hgsdlc.com"),
                commitIdentity(missing));
        Assertions.assertEquals("fixture", git(missing, "config", "user.name").trim());
        Assertions.assertTrue(git(missing, "show", "-s", "--format=%B", "HEAD")
                .lines().anyMatch("HGSDLC-Approval-Identity-Mode: platform_user"::equals));
    }

    @Test
    void retryPreservesTechnicalModeAndFrozenConfigWhenRequestedModeAndSettingsChange() throws Exception {
        Path first = initializeRepository(tempDir.resolve("same-technical-first"));
        Path missing = initializeRepository(tempDir.resolve("same-technical-missing"));
        Fixture fixture = fixtureFailingSecondCommitOnce(first, missing);
        var original = identity("technical", "technical@example.com", "technical", "technical@example.com",
                GateCommitIdentityMode.TECHNICAL);
        Assertions.assertThrows(ValidationException.class, () -> fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Looks good", "alice", original));
        String firstSha = git(first, "rev-parse", "HEAD").trim();
        Assertions.assertTrue(git(first, "show", "-s", "--format=%B", "HEAD")
                .lines().anyMatch("HGSDLC-Approval-Identity-Mode: technical"::equals));

        var changed = identity("bob", "bob@hgsdlc.com", "changed", "changed@example.com",
                GateCommitIdentityMode.PLATFORM_USER);
        Mockito.when(fixture.identitySettings().runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("  ", null));
        var results = fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Looks good", "alice", changed);

        Assertions.assertEquals(firstSha, results.getFirst().commitSha());
        Assertions.assertEquals(List.of("technical", "technical@example.com", "technical", "technical@example.com"),
                commitIdentity(missing));
        Assertions.assertEquals("technical", git(missing, "config", "user.name").trim());
        Assertions.assertEquals("technical@example.com", git(missing, "config", "user.email").trim());
        Assertions.assertTrue(git(missing, "show", "-s", "--format=%B", "HEAD")
                .lines().anyMatch("HGSDLC-Approval-Identity-Mode: technical"::equals));
    }

    @Test
    void frozenTechnicalIdentityCommitsWithClearedSettings() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("frozen-technical"));
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID());
        var identity = identity("technical", "technical@example.com", "technical", "technical@example.com",
                GateCommitIdentityMode.TECHNICAL);
        Mockito.when(fixture.identitySettings().runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("  ", null));

        fixture.service().commitApproveRepositories(fixture.run(), fixture.gate(), "Looks good", "alice", identity);

        Assertions.assertEquals("technical", git(repository, "config", "user.name").trim());
        Assertions.assertEquals("technical@example.com", git(repository, "config", "user.email").trim());
        Assertions.assertEquals(List.of("technical", "technical@example.com", "technical", "technical@example.com"),
                commitIdentity(repository));
    }

    @Test
    void singleRepositoryTechnicalApprovalUsesFrozenIdentityWithClearedSettings() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("single-frozen-technical"));
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID());
        var identity = identity("technical", "technical@example.com", "technical", "technical@example.com",
                GateCommitIdentityMode.TECHNICAL);
        Mockito.when(fixture.identitySettings().runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("  ", null));

        fixture.service().commitApprove(fixture.run(), fixture.gate(), "Looks good", "alice", identity);

        Assertions.assertEquals(List.of("technical", "technical@example.com", "technical", "technical@example.com"),
                commitIdentity(repository));
        Assertions.assertEquals("technical", git(repository, "config", "user.name").trim());
        Assertions.assertEquals("technical@example.com", git(repository, "config", "user.email").trim());
    }

    @Test
    void conflictingReusableIdentitiesRejectBeforeCommittingMissingRepository() throws Exception {
        Path main = initializeRepository(tempDir.resolve("conflict-main"));
        Path second = initializeRepository(tempDir.resolve("conflict-second"));
        Path missing = initializeRepository(tempDir.resolve("conflict-missing"));
        Fixture fixture = fixture(List.of(main, second, missing), UUID.randomUUID());
        var identity = identity("alice", "alice@hgsdlc.com", "technical", "technical@example.com",
                GateCommitIdentityMode.PLATFORM_USER);
        fixture.service().commitApproveRepositories(fixture.run(), fixture.gate(), "Looks good", "alice", identity);
        String message = git(second, "show", "-s", "--format=%B", "HEAD");
        git(second, "reset", "--soft", "HEAD^");
        git(second, "-c", "user.name=conflict", "-c", "user.email=conflict@example.com",
                "commit", "--allow-empty", "-m", message);
        git(missing, "reset", "--hard", "HEAD^");

        Assertions.assertThrows(ValidationException.class, () -> fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Looks good", "alice", identity));
        Assertions.assertEquals("1", git(missing, "rev-list", "--count", "HEAD").trim());
    }

    @Test
    void conflictingReusableModesRejectEvenWhenFourGitFieldsMatch() throws Exception {
        Path first = initializeRepository(tempDir.resolve("mode-conflict-first"));
        Path second = initializeRepository(tempDir.resolve("mode-conflict-second"));
        Path missing = initializeRepository(tempDir.resolve("mode-conflict-missing"));
        Fixture fixture = fixture(List.of(first, second, missing), UUID.randomUUID());
        var identity = identity("alice", "alice@hgsdlc.com", "alice", "alice@hgsdlc.com",
                GateCommitIdentityMode.PLATFORM_USER);
        fixture.service().commitApproveRepositories(fixture.run(), fixture.gate(), "Looks good", "alice", identity);
        String message = git(second, "show", "-s", "--format=%B", "HEAD")
                .replace("HGSDLC-Approval-Identity-Mode: platform_user",
                        "HGSDLC-Approval-Identity-Mode: technical");
        git(second, "reset", "--soft", "HEAD^");
        git(second, "-c", "user.name=alice", "-c", "user.email=alice@hgsdlc.com",
                "commit", "--allow-empty", "-m", message);
        git(missing, "reset", "--hard", "HEAD^");
        Assertions.assertEquals(commitIdentity(first), commitIdentity(second));

        Assertions.assertThrows(ValidationException.class, () -> fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Looks good", "alice", identity));

        Assertions.assertEquals("1", git(missing, "rev-list", "--count", "HEAD").trim());
    }

    @Test
    void conflictingReusableMessagesRejectBeforeCommittingMissingRepository() throws Exception {
        Path first = initializeRepository(tempDir.resolve("message-conflict-first"));
        Path second = initializeRepository(tempDir.resolve("message-conflict-second"));
        Path missing = initializeRepository(tempDir.resolve("message-conflict-missing"));
        Fixture fixture = fixture(List.of(first, second, missing), UUID.randomUUID());
        var identity = identity("alice", "alice@hgsdlc.com", "technical", "technical@example.com",
                GateCommitIdentityMode.PLATFORM_USER);
        fixture.service().commitApproveRepositories(fixture.run(), fixture.gate(), "Looks good", "alice", identity);
        String message = git(second, "show", "-s", "--format=%B", "HEAD")
                .replace("Approved-By: alice", "Approved-By: bob");
        git(second, "reset", "--soft", "HEAD^");
        git(second, "-c", "user.name=technical", "-c", "user.email=technical@example.com",
                "commit", "--allow-empty", "--author", "alice <alice@hgsdlc.com>", "-m", message);
        git(missing, "reset", "--hard", "HEAD^");
        Assertions.assertEquals(commitIdentity(first), commitIdentity(second));

        ValidationException error = Assertions.assertThrows(ValidationException.class,
                () -> fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice", identity));
        Assertions.assertTrue(error.getMessage().contains("conflicting"));
        Assertions.assertEquals("1", git(missing, "rev-list", "--count", "HEAD").trim());
    }

    @Test
    void reusableApprovalWithoutModeTrailerRecoversAsTechnical() throws Exception {
        Path first = initializeRepository(tempDir.resolve("legacy-mode-first"));
        Path missing = initializeRepository(tempDir.resolve("legacy-mode-missing"));
        Fixture fixture = fixture(List.of(first, missing), UUID.randomUUID());
        String originalHead = git(first, "rev-parse", "HEAD").trim();
        git(first, "-c", "user.name=legacy-technical", "-c", "user.email=legacy@example.com",
                "commit", "--allow-empty", "-m",
                "legacy approval\n\nHGSDLC-Approval-Operation: " + fixture.operationMarker());
        String legacySha = git(first, "rev-parse", "HEAD").trim();
        var changed = identity("alice", "alice@hgsdlc.com", "new-technical", "new@example.com",
                GateCommitIdentityMode.PLATFORM_USER);
        Mockito.when(fixture.identitySettings().runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("  ", null));

        var results = fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Looks good", "alice", changed);

        Assertions.assertEquals(legacySha, results.getFirst().commitSha());
        Assertions.assertEquals(List.of("legacy-technical", "legacy@example.com",
                "legacy-technical", "legacy@example.com"), commitIdentity(missing));
        Assertions.assertEquals("legacy-technical", git(missing, "config", "user.name").trim());
        Assertions.assertEquals(git(first, "show", "-s", "--format=%B", "HEAD"),
                git(missing, "show", "-s", "--format=%B", "HEAD"));
        RunRepositoryWorkspace workspace = new RunRepositoryWorkspace(
                fixture.run().getId(), "main", first, null, "main", "work/demo", null);
        Assertions.assertEquals(Optional.of(legacySha), fixture.service().reusableApprovalHeadOnBase(
                fixture.run(), fixture.gate(), workspace, originalHead));
    }

    @Test
    void mismatchedSessionAndNewWorkspaceChangesCreateNewApprovalCommits() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("main"));
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID());
        String firstSha = fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "First approval", "alice").getFirst().commitSha();

        UUID nextSessionId = UUID.randomUUID();
        fixture.gate().setPayloadJson(new ObjectMapper().writeValueAsString(Map.of(
                "takeover_session_id", nextSessionId.toString()
        )));
        GateApproveCommitService.RepositoryCommitResult nextSession =
                fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Second approval", "alice").getFirst();

        Assertions.assertEquals("committed_empty", nextSession.status());
        Assertions.assertNotEquals(firstSha, nextSession.commitSha());
        Assertions.assertEquals("3", git(repository, "rev-list", "--count", "HEAD").trim());

        Files.writeString(repository.resolve("change.txt"), "new work\n", StandardCharsets.UTF_8);
        GateApproveCommitService.RepositoryCommitResult changedWorkspace =
                fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Second approval", "alice").getFirst();

        Assertions.assertEquals("committed", changedWorkspace.status());
        Assertions.assertNotEquals(nextSession.commitSha(), changedWorkspace.commitSha());
        Assertions.assertEquals("4", git(repository, "rev-list", "--count", "HEAD").trim());
    }

    @Test
    void trailerSubstringDoesNotReuseCurrentHead() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("main"));
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID());
        fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Looks good", "alice");
        git(repository, "commit", "--allow-empty", "-m",
                "misleading marker\n\nHGSDLC-Approval-Operation: prefix-" + fixture.operationMarker());
        String misleadingHead = git(repository, "rev-parse", "HEAD").trim();

        GateApproveCommitService.RepositoryCommitResult result =
                fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice").getFirst();

        Assertions.assertEquals("committed_empty", result.status());
        Assertions.assertNotEquals(misleadingHead, result.commitSha());
        Assertions.assertEquals("4", git(repository, "rev-list", "--count", "HEAD").trim());
    }

    @Test
    void takeoverApprovalRequiresCanonicalUuidSessionMarker() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("main"));
        Fixture fixture = fixture(List.of(repository), UUID.randomUUID());

        fixture.gate().setPayloadJson("{}");
        ValidationException missing = Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice")
        );
        Assertions.assertEquals("Gate takeover session id is required for approval commit", missing.getMessage());

        fixture.gate().setPayloadJson("{\"takeover_session_id\":\"not-a-uuid\"}");
        ValidationException malformed = Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice")
        );
        Assertions.assertEquals("Gate takeover session id is invalid", malformed.getMessage());

        fixture.gate().setPayloadJson("{\"takeover_session_id\":\"1-1-1-1-1\"}");
        ValidationException nonCanonical = Assertions.assertThrows(
                ValidationException.class,
                () -> fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice")
        );
        Assertions.assertEquals("Gate takeover session id is invalid", nonCanonical.getMessage());
        Assertions.assertEquals("1", git(repository, "rev-list", "--count", "HEAD").trim());
    }

    @Test
    void legacyRepositoryRootIgnoresRuntimeLogsWhenReusingApprovalHead() throws Exception {
        Path repository = initializeRepository(tempDir.resolve("legacy-run-root"));
        Fixture fixture = fixture(
                List.of(repository),
                UUID.randomUUID(),
                Function.identity(),
                repository
        );
        String firstSha = fixture.service().commitApproveRepositories(
                fixture.run(), fixture.gate(), "Looks good", "alice").getFirst().commitSha();

        GateApproveCommitService.RepositoryCommitResult retried =
                fixture.service().commitApproveRepositories(
                        fixture.run(), fixture.gate(), "Looks good", "alice").getFirst();

        Assertions.assertEquals("reused", retried.status());
        Assertions.assertEquals(firstSha, retried.commitSha());
        Assertions.assertEquals("2", git(repository, "rev-list", "--count", "HEAD").trim());
    }

    private Fixture fixture(List<Path> repositoryRoots, UUID takeoverSessionId) throws Exception {
        return fixture(repositoryRoots, takeoverSessionId, Function.identity());
    }

    private Fixture fixtureFailingSecondCommitOnce(Path first, Path second) throws Exception {
        AtomicBoolean failOnce = new AtomicBoolean(true);
        return fixture(List.of(first, second), UUID.randomUUID(), delegate -> request -> {
            if (request.workingDirectory().equals(second)
                    && request.command().size() > 1
                    && "commit".equals(request.command().get(1))
                    && failOnce.compareAndSet(true, false)) {
                return new ProcessExecutionPort.ProcessExecutionResult(1, "", "simulated commit failure",
                        request.stdoutPath().toString(), request.stderrPath().toString());
            }
            return delegate.execute(request);
        });
    }

    private Fixture fixture(
            List<Path> repositoryRoots,
            UUID takeoverSessionId,
            Function<ProcessExecutionPort, ProcessExecutionPort> processDecorator
    ) throws Exception {
        return fixture(repositoryRoots, takeoverSessionId, processDecorator, null);
    }

    private Fixture fixture(
            List<Path> repositoryRoots,
            UUID takeoverSessionId,
            Function<ProcessExecutionPort, ProcessExecutionPort> processDecorator,
            Path runRootOverride
    ) throws Exception {
        UUID runId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID gateId = UUID.randomUUID();
        Path runRoot = runRootOverride == null ? tempDir.resolve("run-" + runId) : runRootOverride;
        Files.createDirectories(runRoot);
        RunEntity run = RunEntity.builder()
                .id(runId)
                .projectId(projectId)
                .targetBranch("main")
                .flowSnapshotJson("{}")
                .status(RunStatus.HUMAN_TAKEOVER)
                .currentNodeId("approve-change")
                .featureRequest("Ship idempotent approval")
                .workBranch("work/demo")
                .workspaceRoot(runRoot.toString())
                .createdBy("author")
                .createdAt(Instant.now())
                .build();
        GateInstanceEntity gate = GateInstanceEntity.builder()
                .id(gateId)
                .runId(runId)
                .nodeExecutionId(UUID.randomUUID())
                .nodeId("approve-change")
                .gateKind(GateKind.HUMAN_APPROVAL)
                .status(GateStatus.TAKEOVER_IN_PROGRESS)
                .payloadJson(new ObjectMapper().writeValueAsString(Map.of(
                        "takeover_session_id", takeoverSessionId.toString()
                )))
                .openedAt(Instant.now())
                .build();

        RunGitIdentitySettings identitySettings = Mockito.mock(RunGitIdentitySettings.class);
        Mockito.when(identitySettings.runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("runtime", "runtime@example.com"));

        ExecutionRunRepository runRepository = Mockito.mock(ExecutionRunRepository.class);
        Mockito.when(runRepository.findById(runId)).thenReturn(Optional.of(run));
        ProcessExecutionPort processExecutionPort = processDecorator.apply(
                new DefaultProcessExecutionAdapter(new WorkerRunProcessStateService(runRepository)));
        RunGitCommandRunner gitCommandRunner = new RunGitCommandRunner(
                processExecutionPort,
                gitProperties(10)
        );
        var runWorkspacePaths = Mockito.spy(
                new RunWorkspacePaths(tempDir::toString, Mockito.mock(WorkspaceFs.class)));
        Mockito.doReturn(repositoryRoots.getFirst()).when(runWorkspacePaths).resolveProjectRoot(run);

        ProjectPublicationTemplateService templateService = Mockito.mock(ProjectPublicationTemplateService.class);
        Mockito.when(templateService.resolveEffectiveTemplates(projectId)).thenReturn(new ProjectPublicationTemplatesResult(
                projectId,
                "Commit ${run.id}",
                "Title ${run.id}",
                "Body ${run.id}",
                "approval(${gate.node_id}): ${run.flow} by ${approver.username}\n\nApproved-By: ${approver.username}\n\n${gate.comment}",
                "Takeover ${gate.id}",
                false,
                false,
                false,
                false,
                false
        ));
        StepContextResolver stepContextResolver = Mockito.mock(StepContextResolver.class);
        Mockito.when(stepContextResolver.resolve(Mockito.eq(run), Mockito.any())).thenReturn(Map.of(
                "run", Map.of("id", runId.toString(), "flow", "demo-flow"),
                "env", Map.of(),
                "step", Map.of()
        ));
        RunRepositoryWorkspaceService workspaceService = Mockito.mock(RunRepositoryWorkspaceService.class);
        List<RunRepositoryWorkspace> repositories = java.util.stream.IntStream.range(0, repositoryRoots.size())
                .mapToObj((index) -> new RunRepositoryWorkspace(
                        runId,
                        index == 0 ? "main" : "repo-" + index,
                        repositoryRoots.get(index),
                        null,
                        "main",
                        "work/demo",
                        null
                ))
                .toList();
        Mockito.when(workspaceService.repositoriesForRun(run)).thenReturn(repositories);

        GateApproveCommitService service = new GateApproveCommitService(
                gitCommandRunner,
                runWorkspacePaths,
                identitySettings,
                gitProperties(30),
                templateService,
                stepContextResolver,
                new ObjectMapper(),
                new InstructionTemplateRenderer(),
                workspaceService
        );
        return new Fixture(
                service,
                run,
                gate,
                runId + ":" + gateId + ":" + takeoverSessionId,
                identitySettings
        );
    }

    private Path initializeRepository(Path repository) throws Exception {
        Files.createDirectories(repository);
        git(repository, "init", "-b", "main");
        git(repository, "config", "user.name", "fixture");
        git(repository, "config", "user.email", "fixture@example.com");
        Files.writeString(repository.resolve("README.md"), "initial\n", StandardCharsets.UTF_8);
        git(repository, "add", "README.md");
        git(repository, "commit", "-m", "initial");
        return repository;
    }

    private String git(Path repository, String... arguments) throws Exception {
        List<String> command = new java.util.ArrayList<>();
        command.add("git");
        command.addAll(List.of(arguments));
        Process process = new ProcessBuilder(command)
                .directory(repository.toFile())
                .redirectErrorStream(true)
                .start();
        String output;
        try (var input = process.getInputStream()) {
            output = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (process.waitFor() != 0) {
            throw new IOException("Git command failed: " + String.join(" ", command) + "\n" + output);
        }
        return output;
    }

    private List<String> commitIdentity(Path repository) throws Exception {
        return git(repository, "show", "-s", "--format=%an%n%ae%n%cn%n%ce", "HEAD")
                .trim().lines().toList();
    }

    private GateCommitIdentityResolver.ApprovalIdentity identity(String author, String authorEmail,
            String committer, String committerEmail, GateCommitIdentityMode mode) {
        return new GateCommitIdentityResolver.ApprovalIdentity(author, authorEmail, committer, committerEmail, mode);
    }

    private record Fixture(
            GateApproveCommitService service,
            RunEntity run,
            GateInstanceEntity gate,
            String operationMarker,
            RunGitIdentitySettings identitySettings
    ) {
    }

    private static final class SimulatedDatabaseFailure extends RuntimeException {
    }

    private static GitOperationProperties gitProperties(int timeoutSeconds) {
        GitOperationProperties properties = new GitOperationProperties();
        properties.setTimeoutSeconds(timeoutSeconds);
        return properties;
    }
}
