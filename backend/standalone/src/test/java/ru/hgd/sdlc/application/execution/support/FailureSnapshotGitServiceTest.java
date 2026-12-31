package ru.hgd.sdlc.application.execution.support;

import ru.hgd.sdlc.application.execution.service.WorkerRunProcessStateService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import ru.hgd.sdlc.adapters.plugin.shared.DefaultProcessExecutionAdapter;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.port.out.ExecutionNodeExecutionRepository;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.result.ProjectPublicationTemplatesResult;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;
import ru.hgd.sdlc.application.execution.port.out.RunGitIdentitySettings;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.domain.execution.RunEntity;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.when;

class FailureSnapshotGitServiceTest {
    @TempDir Path tempDir;

    @Test
    void snapshotGitInputsStayInTheRunSandboxAndAreCleanedUp() throws Exception {
        var fixture = fixture("isolated");
        Files.writeString(fixture.repository.root().resolve("change.txt"), "change");
        var inputs = new ArrayList<Path>();
        var snapshots = service(request -> {
            var command = request.command();
            var index = request.environment().get("GIT_INDEX_FILE");
            if (index != null) inputs.add(Path.of(index));
            if (command.contains("-F") || command.contains("hash-object")) {
                inputs.add(Path.of(command.getLast()));
            }
            for (Path input : inputs) {
                assertEquals(Path.of(fixture.run.getWorkspaceRoot()), request.sandbox().workspace());
                assertEquals(fixture.repository.root(), request.workingDirectory());
                assertTrue(input.startsWith(request.sandbox().workspace().resolve(".hgsdlc")), input.toString());
            }
            return fixture.process.execute(request);
        });
        var snapshot = snapshots.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch());
        assertTrue(snapshots.compareCurrentTree(fixture.run, fixture.repository, snapshot.snapshotSha()).sameAsSnapshot());
        assertTrue(inputs.stream().anyMatch(path -> path.endsWith("empty.index")));
        assertTrue(inputs.stream().anyMatch(path -> path.endsWith("snapshot.index")));
        assertTrue(inputs.stream().anyMatch(path -> path.endsWith("snapshot-commit-message")));
        assertTrue(inputs.stream().anyMatch(path -> path.endsWith("snapshot-commit-object")));
        for (Path input : inputs) assertFalse(Files.exists(input.getParent()));
        assertEquals("change.txt", git(fixture.repository.root(), "ls-tree", "-r", "--name-only", snapshot.snapshotSha()).strip());
    }

    @Test
    void snapshotAtRunRootExcludesRuntimeFilesIncludingItsOwnIndex() throws Exception {
        var fixture = fixture("legacy");
        Path root = fixture.repository.root();
        fixture.run.setWorkspaceRoot(root.toString());
        Path metadata = Files.createDirectory(root.resolve(".hgsdlc"));
        Files.writeString(metadata.resolve("runtime.txt"), "runtime");
        Files.writeString(root.resolve("change.txt"), "change");

        var snapshot = fixture.service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch());

        assertEquals("change.txt", git(root, "ls-tree", "-r", "--name-only", snapshot.snapshotSha()).strip());
        assertEquals("runtime", Files.readString(metadata.resolve("runtime.txt")));
    }

    @Test
    void customPushDoesNotOverwriteDivergedHistoryOrFallBackToDefault() throws Exception {
        var fixture = fixtureWithCommittedChanges("diverged");
        Path repo = fixture.repository.root();
        String branch = "feature/draft";
        String other = git(repo, "commit-tree", "HEAD^{tree}", "-p", "HEAD", "-m", "other");
        git(repo, "push", "origin", other + ":refs/heads/" + branch);

        var snapshot = fixture.service.capture(fixture.run, fixture.repository, UUID.randomUUID(), branch);
        var outcome = fixture.service.pushAndVerify(fixture.run, fixture.repository, snapshot.snapshotSha(), branch);

        assertEquals("FAILURE_SNAPSHOT_REMOTE_DIVERGED", outcome.errorCode());
        assertEquals(other, git(fixture.remote, "rev-parse", branch));
        assertEquals("", git(fixture.remote, "branch", "--list", fixture.branch()));
    }

    @Test
    void customTemplateControlsEntireVisibleMessageAndStillAllowsPinRecovery() throws Exception {
        Fixture fixture = fixture("custom-message");
        Path repo = fixture.repository.root();
        Files.writeString(repo.resolve("file.txt"), "work");
        String template = "Failed ${run.id}\n\nRepository ${repository.alias}; node ${snapshot.node_id}";
        FailureSnapshotGitService service = service(fixture.process, template);
        UUID operationId = UUID.randomUUID();

        var captured = service.capture(fixture.run, fixture.repository, operationId, fixture.branch());

        assertEquals("Failed " + fixture.run.getId() + "\n\nRepository custom-message; node node-a",
                git(repo, "show", "-s", "--format=%B", captured.snapshotSha()));
        assertEquals(captured, service.findPinnedSnapshot(fixture.run, fixture.repository, operationId, fixture.branch()).orElseThrow());
        assertEquals(FailureSnapshotGitService.PushStatus.PUSHED,
                service.pushAndVerify(fixture.run, fixture.repository, captured.snapshotSha(), fixture.branch()).status());
    }

    @Test
    void failureSnapshotTemplateCanRenderRunEnvironment() throws Exception {
        Fixture fixture = fixture("environment-message");
        fixture.run.setEnvironmentJson("{\"RELEASE_LABEL\":\"release-42\"}");
        Files.writeString(fixture.repository.root().resolve("file.txt"), "work");
        FailureSnapshotGitService service = service(fixture.process,
                "Snapshot ${env[\"RELEASE_LABEL\"]}; optional=${env[\"MISSING\"]!''}");

        var captured = service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch());

        assertEquals("Snapshot release-42; optional=",
                git(fixture.repository.root(), "show", "-s", "--format=%B", captured.snapshotSha()));
    }

    @Test
    void customTemplatePreservesLeadingAndTrailingWhitespace() throws Exception {
        Fixture fixture = fixture("whitespace-message");
        Files.writeString(fixture.repository.root().resolve("file.txt"), "work");
        FailureSnapshotGitService service = service(fixture.process, "\n  Failed ${run.id}  \n\n");

        var captured = service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch());
        String message = gitRaw(fixture.repository.root(), "show", "-s", "--format=%B", captured.snapshotSha());

        assertTrue(message.startsWith("\n  Failed " + fixture.run.getId() + "  \n\n"), message);
    }

    @Test
    void largeRenderedMessageCanBeCommittedWithoutProcessArgumentLimits() throws Exception {
        Fixture fixture = fixture("large-message");
        Files.writeString(fixture.repository.root().resolve("file.txt"), "work");
        String message = "Failure details: " + "x".repeat(1_200_000);
        FailureSnapshotGitService service = service(fixture.process, message);

        var captured = service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch());

        assertTrue(gitRaw(fixture.repository.root(), "show", "-s", "--format=%B", captured.snapshotSha())
                .startsWith(message));
    }

    @Test
    void pinnedBlobWithForgedHeadersIsRejected() throws Exception {
        Fixture fixture = fixture("forged-blob");
        UUID operationId = UUID.randomUUID();
        Path payload = tempDir.resolve("forged-metadata.txt");
        Files.writeString(payload, "hgdlc-run-id " + fixture.run.getId()
                + "\nhgdlc-operation-id " + operationId
                + "\nhgdlc-source-head unborn\n\nNot a commit\n");
        String blob = git(fixture.repository.root(), "hash-object", "-w", payload.toString());
        git(fixture.repository.root(), "update-ref", "refs/hgdlc/failure-snapshots/" + operationId, blob);

        FailureSnapshotGitService.SnapshotException failure = assertThrows(
                FailureSnapshotGitService.SnapshotException.class,
                () -> fixture.service.findPinnedSnapshotLocally(fixture.run, fixture.repository, operationId));
        assertEquals("FAILURE_SNAPSHOT_PIN_INVALID", failure.errorCode());
    }

    @Test
    void currentTreeComparisonIncludesWorktreeChangesWithoutChangingHeadIndexOrStatus() throws Exception {
        Fixture fixture = fixture("comparison");
        Path repo = fixture.repository.root();
        Files.writeString(repo.resolve("edited.txt"), "base");
        Files.writeString(repo.resolve("deleted.txt"), "remove");
        Files.writeString(repo.resolve("staged.txt"), "base");
        git(repo, "add", "-A");
        git(repo, "commit", "-m", "base");
        assertEquals(new FailureSnapshotGitService.CurrentTreeComparison(true, false),
                fixture.service.compareCurrentTree(fixture.run, fixture.repository, null));

        Files.writeString(repo.resolve("edited.txt"), "changed");
        Files.delete(repo.resolve("deleted.txt"));
        Files.writeString(repo.resolve("new.txt"), "new");
        Files.writeString(repo.resolve("staged.txt"), "staged");
        git(repo, "add", "staged.txt");
        Files.writeString(repo.resolve("staged.txt"), "worktree");
        String head = git(repo, "rev-parse", "HEAD");
        String status = git(repo, "status", "--porcelain", "--untracked-files=all");
        byte[] index = Files.readAllBytes(repo.resolve(".git/index"));

        assertEquals(new FailureSnapshotGitService.CurrentTreeComparison(false, false),
                fixture.service.compareCurrentTree(fixture.run, fixture.repository, null));
        var captured = fixture.service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch());
        assertEquals(new FailureSnapshotGitService.CurrentTreeComparison(false, true),
                fixture.service.compareCurrentTree(fixture.run, fixture.repository, captured.snapshotSha()));
        assertEquals(head, git(repo, "rev-parse", "HEAD"));
        assertEquals(status, git(repo, "status", "--porcelain", "--untracked-files=all"));
        assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
        Files.writeString(repo.resolve("new.txt"), "later");
        assertEquals(new FailureSnapshotGitService.CurrentTreeComparison(false, false),
                fixture.service.compareCurrentTree(fixture.run, fixture.repository, captured.snapshotSha()));
    }

    @Test
    void currentTreeComparisonHandlesDetachedAndUnbornHead() throws Exception {
        Fixture detached = fixture("comparison-detached");
        Path detachedRepo = detached.repository.root();
        Files.writeString(detachedRepo.resolve("file.txt"), "base");
        git(detachedRepo, "add", "-A");
        git(detachedRepo, "commit", "-m", "base");
        git(detachedRepo, "checkout", "--detach", "HEAD");
        assertTrue(detached.service.compareCurrentTree(detached.run, detached.repository, null).sameAsHead());
        Files.writeString(detachedRepo.resolve("file.txt"), "change");
        assertFalse(detached.service.compareCurrentTree(detached.run, detached.repository, null).sameAsHead());

        Fixture unborn = fixture("comparison-unborn");
        Files.writeString(unborn.repository.root().resolve("file.txt"), "first");
        assertFalse(unborn.service.compareCurrentTree(unborn.run, unborn.repository, null).sameAsHead());
        var captured = unborn.service.capture(unborn.run, unborn.repository, UUID.randomUUID(), unborn.branch());
        assertTrue(unborn.service.compareCurrentTree(unborn.run, unborn.repository, captured.snapshotSha())
                .sameAsSnapshot());

        Fixture emptyUnborn = fixture("comparison-empty-unborn");
        assertTrue(emptyUnborn.service.compareCurrentTree(emptyUnborn.run, emptyUnborn.repository, null)
                .sameAsHead());
    }

    @Test
    void currentTreeComparisonReportsBaselineEqualityAndFallsBackWhenBaselineUnknown() throws Exception {
        Fixture fixture = fixture("comparison-baseline");
        Path repo = fixture.repository.root();
        Files.writeString(repo.resolve("file.txt"), "base");
        git(repo, "add", "-A");
        git(repo, "commit", "-m", "base");
        String baseSha = git(repo, "rev-parse", "HEAD");

        assertTrue(fixture.service.compareCurrentTree(fixture.run, fixture.repository, null).sameAsBase());

        Fixture withBase = withBaseHeadSha(fixture, baseSha);
        assertTrue(withBase.service.compareCurrentTree(withBase.run, withBase.repository, null).sameAsBase());

        Files.writeString(repo.resolve("file.txt"), "approved");
        git(repo, "add", "-A");
        git(repo, "commit", "-m", "approve");
        var approved = withBase.service.compareCurrentTree(withBase.run, withBase.repository, null);
        assertTrue(approved.sameAsHead());
        assertFalse(approved.sameAsBase());

        Fixture missingBase = withBaseHeadSha(fixture, "0".repeat(40));
        assertTrue(missingBase.service.compareCurrentTree(missingBase.run, missingBase.repository, null)
                .sameAsBase());
        Fixture malformedBase = withBaseHeadSha(fixture, "not-a-sha");
        assertTrue(malformedBase.service.compareCurrentTree(malformedBase.run, malformedBase.repository, null)
                .sameAsBase());
    }

    @Test
    void uncommittedChangesSkipBaselineLookupAndRemainPublishable() throws Exception {
        Fixture fixture = fixtureWithCommittedChanges("comparison-dirty-baseline-outage");
        Files.writeString(fixture.repository.root().resolve("file.txt"), "uncommitted work");
        AtomicInteger baselineReads = new AtomicInteger();
        FailureSnapshotGitService service = service(request -> {
            if (request.command().contains(fixture.repository.baseHeadSha() + "^{tree}")) {
                baselineReads.incrementAndGet();
                throw new IOException("Process timeout after 30s");
            }
            return fixture.process.execute(request);
        });

        var comparison = service.compareCurrentTree(fixture.run, fixture.repository, null);
        var captured = service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch());

        assertEquals(new FailureSnapshotGitService.CurrentTreeComparison(false, false, true), comparison);
        assertEquals(0, baselineReads.get());
        assertEquals(FailureSnapshotGitService.PushStatus.PUSHED,
                service.pushAndVerify(fixture.run, fixture.repository, captured.snapshotSha(), fixture.branch()).status());
        assertEquals("uncommitted work", git(fixture.remote, "show", captured.snapshotSha() + ":file.txt"));
    }

    @Test
    void previousSnapshotComparisonSkipsBaselineLookupEvenForCleanChangedHead() throws Exception {
        Fixture fixture = fixtureWithCommittedChanges("comparison-saved-baseline-outage");
        var captured = fixture.service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch());
        AtomicInteger baselineReads = new AtomicInteger();
        FailureSnapshotGitService service = service(request -> {
            if (request.command().contains(fixture.repository.baseHeadSha() + "^{tree}")) {
                baselineReads.incrementAndGet();
                throw new IOException("Process timeout after 30s");
            }
            return fixture.process.execute(request);
        });

        assertEquals(new FailureSnapshotGitService.CurrentTreeComparison(true, true, true),
                service.compareCurrentTree(fixture.run, fixture.repository, captured.snapshotSha()));

        Files.writeString(fixture.repository.root().resolve("file.txt"), "approved again");
        git(fixture.repository.root(), "add", "-A");
        git(fixture.repository.root(), "commit", "-m", "approve again");

        assertEquals(new FailureSnapshotGitService.CurrentTreeComparison(true, false, true),
                service.compareCurrentTree(fixture.run, fixture.repository, captured.snapshotSha()));
        assertEquals(0, baselineReads.get());
    }

    @Test
    void baselineLookupTimeoutFallsBackToLegacyComparison() throws Exception {
        Fixture fixture = fixtureWithCommittedChanges("comparison-baseline-timeout");
        AtomicInteger baselineReads = new AtomicInteger();
        FailureSnapshotGitService service = service(request -> {
            if (request.command().contains(fixture.repository.baseHeadSha() + "^{tree}")) {
                baselineReads.incrementAndGet();
                throw new IOException("Process timeout after 30s");
            }
            return fixture.process.execute(request);
        });

        assertEquals(new FailureSnapshotGitService.CurrentTreeComparison(true, false, true),
                service.compareCurrentTree(fixture.run, fixture.repository, null));
        assertEquals(1, baselineReads.get());
    }

    @Test
    void baselineLookupCancellationIsNotSwallowedByFallback() throws Exception {
        Fixture fixture = fixtureWithCommittedChanges("comparison-baseline-cancelled");
        var cancellation = new ProcessExecutionPort.ProcessCancelledException("Run cancelled by user");
        FailureSnapshotGitService service = service(request -> {
            if (request.command().contains(fixture.repository.baseHeadSha() + "^{tree}")) {
                throw cancellation;
            }
            return fixture.process.execute(request);
        });

        var failure = assertThrows(FailureSnapshotGitService.SnapshotException.class,
                () -> service.compareCurrentTree(fixture.run, fixture.repository, null));

        assertEquals("FAILURE_SNAPSHOT_GIT_IO", failure.errorCode());
        assertSame(cancellation, failure.getCause());
    }

    @Test
    void baselineLookupInterruptionIsNotSwallowedByFallback() throws Exception {
        Fixture fixture = fixtureWithCommittedChanges("comparison-baseline-interrupted");
        FailureSnapshotGitService service = service(request -> {
            if (request.command().contains(fixture.repository.baseHeadSha() + "^{tree}")) {
                Thread.currentThread().interrupt();
                throw new IOException("Process interrupted");
            }
            return fixture.process.execute(request);
        });

        try {
            var failure = assertThrows(FailureSnapshotGitService.SnapshotException.class,
                    () -> service.compareCurrentTree(fixture.run, fixture.repository, null));
            assertEquals("FAILURE_SNAPSHOT_GIT_IO", failure.errorCode());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void currentTreeComparisonRejectsHeadMovingDuringTemporaryIndexBuild() throws Exception {
        Fixture fixture = fixture("comparison-race");
        Path repo = fixture.repository.root();
        Files.writeString(repo.resolve("file.txt"), "first");
        git(repo, "add", "-A");
        git(repo, "commit", "-m", "first");
        String firstHead = git(repo, "rev-parse", "HEAD");
        Files.writeString(repo.resolve("file.txt"), "second");
        git(repo, "add", "-A");
        git(repo, "commit", "-m", "second");
        String secondHead = git(repo, "rev-parse", "HEAD");
        git(repo, "reset", "--hard", firstHead);
        FailureSnapshotGitService racingService = service(request -> {
            var result = fixture.process.execute(request);
            if (request.command().contains("write-tree")) {
                try {
                    git(repo, "update-ref", "HEAD", secondHead);
                } catch (Exception ex) {
                    throw new IOException("Could not move HEAD in test", ex);
                }
            }
            return result;
        });

        var failure = assertThrows(FailureSnapshotGitService.SnapshotException.class,
                () -> racingService.compareCurrentTree(fixture.run, fixture.repository, null));
        assertEquals("FAILURE_SNAPSHOT_HEAD_CHANGED", failure.errorCode());
    }

    @Test
    void captureIncludesTrackedDeletedUntrackedAndStagedFilesWhilePreservingHeadStatusAndIndex() throws Exception {
        Fixture fixture = fixture("main");
        Path repo = fixture.repository.root();
        Files.writeString(repo.resolve("edited.txt"), "old");
        Files.writeString(repo.resolve("deleted.txt"), "remove");
        Files.writeString(repo.resolve("staged.txt"), "old staged");
        Files.writeString(repo.resolve(".gitignore"), "ignored.txt\n");
        git(repo, "add", "-A");
        git(repo, "commit", "-m", "base");
        String headBefore = git(repo, "rev-parse", "HEAD");
        Files.writeString(repo.resolve("edited.txt"), "new");
        Files.delete(repo.resolve("deleted.txt"));
        Files.writeString(repo.resolve("untracked.txt"), "new file");
        Files.writeString(repo.resolve("ignored.txt"), "not captured");
        Files.writeString(repo.resolve("staged.txt"), "staged version");
        git(repo, "add", "staged.txt");
        Files.writeString(repo.resolve("staged.txt"), "worktree version");
        String statusBefore = git(repo, "status", "--porcelain", "--untracked-files=all");
        byte[] indexBefore = Files.readAllBytes(repo.resolve(".git/index"));

        UUID operationId = UUID.randomUUID();
        FailureSnapshotGitService.CaptureResult result = fixture.service.capture(fixture.run, fixture.repository, operationId, fixture.branch());

        assertEquals(headBefore, result.sourceHeadSha());
        assertEquals("new", git(repo, "show", result.snapshotSha() + ":edited.txt"));
        assertEquals("new file", git(repo, "show", result.snapshotSha() + ":untracked.txt"));
        assertEquals("worktree version", git(repo, "show", result.snapshotSha() + ":staged.txt"));
        assertFalse(git(repo, "ls-tree", "-r", "--name-only", result.snapshotSha()).contains("deleted.txt"));
        assertFalse(git(repo, "ls-tree", "-r", "--name-only", result.snapshotSha()).contains("ignored.txt"));
        assertEquals(result.snapshotSha(), git(repo, "rev-parse", "refs/hgdlc/failure-snapshots/" + operationId));
        assertEquals(result.snapshotSha(), git(repo, "rev-parse", "refs/heads/failure/" + fixture.run.getId()));
        assertEquals(headBefore, git(repo, "rev-parse", "HEAD"));
        assertEquals(statusBefore, git(repo, "status", "--porcelain", "--untracked-files=all"));
        assertArrayEquals(indexBefore, Files.readAllBytes(repo.resolve(".git/index")));
        assertTrue(git(repo, "show", "-s", "--format=%B", result.snapshotSha()).contains(operationId.toString()));

        Files.writeString(repo.resolve("edited.txt"), "later change");
        assertEquals(result, fixture.service.capture(fixture.run, fixture.repository, operationId, fixture.branch()));

        Fixture racing = fixture("head-race");
        Path racingRepo = racing.repository.root();
        Files.writeString(racingRepo.resolve("file.txt"), "first");
        git(racingRepo, "add", "-A");
        git(racingRepo, "commit", "-m", "first");
        String source = git(racingRepo, "rev-parse", "HEAD");
        Files.writeString(racingRepo.resolve("file.txt"), "second");
        git(racingRepo, "add", "-A");
        git(racingRepo, "commit", "-m", "second");
        String movedHead = git(racingRepo, "rev-parse", "HEAD");
        git(racingRepo, "reset", "--hard", source);
        FailureSnapshotGitService racingService = service(request -> {
            if (request.command().contains("read-tree")) {
                assertTrue(request.command().contains(source), "temporary index must read the resolved source commit");
            }
            var commandResult = racing.process.execute(request);
            if (request.command().contains("commit-tree")) {
                try {
                    git(racingRepo, "update-ref", "HEAD", movedHead);
                } catch (Exception ex) {
                    throw new IOException("Could not move HEAD in test", ex);
                }
            }
            return commandResult;
        });
        UUID racingOperation = UUID.randomUUID();
        FailureSnapshotGitService.SnapshotException moved = assertThrows(
                FailureSnapshotGitService.SnapshotException.class,
                () -> racingService.capture(racing.run, racing.repository, racingOperation, racing.branch()));
        assertEquals("FAILURE_SNAPSHOT_HEAD_CHANGED", moved.errorCode());
        assertFalse(Files.exists(racingRepo.resolve(".git/refs/hgdlc/failure-snapshots/").resolve(racingOperation.toString())));
    }

    @Test
    void cleanTreeCreatesDistinctReachableSnapshots() throws Exception {
        Fixture fixture = fixture("main");
        Path repo = fixture.repository.root();
        Files.writeString(repo.resolve("file.txt"), "base");
        git(repo, "add", "-A");
        git(repo, "commit", "-m", "base");

        UUID firstOperation = UUID.randomUUID();
        var first = fixture.service.capture(fixture.run, fixture.repository, firstOperation, fixture.branch());
        String failureRef = "refs/heads/failure/" + fixture.run.getId();
        git(repo, "update-ref", "-d", failureRef);
        assertEquals(first, fixture.service.findPinnedSnapshot(fixture.run, fixture.repository, firstOperation, fixture.branch()).orElseThrow());
        assertEquals(first.snapshotSha(), git(repo, "rev-parse", failureRef));
        assertEquals(FailureSnapshotGitService.PushStatus.PUSHED,
                fixture.service.pushAndVerify(fixture.run, fixture.repository, first.snapshotSha(), fixture.branch()).status());
        git(repo, "update-ref", "-d", failureRef);
        assertEquals(first, fixture.service.findPinnedSnapshot(fixture.run, fixture.repository, firstOperation, fixture.branch()).orElseThrow());
        assertEquals(first.snapshotSha(), git(repo, "rev-parse", failureRef));
        git(repo, "update-ref", "-d", failureRef);
        var second = fixture.service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch());

        assertNotEquals(first.snapshotSha(), second.snapshotSha());
        assertEquals(first.snapshotSha(), git(repo, "rev-parse", second.snapshotSha() + "^"));
        assertEquals(git(repo, "rev-parse", "HEAD^{tree}"), git(repo, "rev-parse", second.snapshotSha() + "^{tree}"));
        assertTrue(fixture.service.compareCurrentTree(fixture.run, fixture.repository, first.snapshotSha())
                .sameAsSnapshot());
        assertTrue(fixture.service.compareCurrentTree(fixture.run, fixture.repository, second.snapshotSha())
                .sameAsSnapshot());
        assertEquals(FailureSnapshotGitService.PushStatus.PUSHED,
                fixture.service.pushAndVerify(fixture.run, fixture.repository, second.snapshotSha(), fixture.branch()).status());
        assertEquals(second.snapshotSha(), git(fixture.remote, "rev-parse", failureRef));
        git(fixture.remote, "merge-base", "--is-ancestor", first.snapshotSha(), second.snapshotSha());
    }

    @Test
    void captureSupportsDetachedAndUnbornHead() throws Exception {
        Fixture detached = fixture("detached");
        Files.writeString(detached.repository.root().resolve("file.txt"), "base");
        git(detached.repository.root(), "add", "-A");
        git(detached.repository.root(), "commit", "-m", "base");
        String base = git(detached.repository.root(), "rev-parse", "HEAD");
        git(detached.repository.root(), "checkout", "--detach", base);
        Files.writeString(detached.repository.root().resolve("file.txt"), "changed");
        var detachedResult = detached.service.capture(detached.run, detached.repository, UUID.randomUUID(), detached.branch());
        assertEquals(base, detachedResult.sourceHeadSha());
        assertEquals(base, git(detached.repository.root(), "rev-parse", detachedResult.snapshotSha() + "^"));
        assertEquals(base, git(detached.repository.root(), "rev-parse", "HEAD"));

        Fixture unborn = fixture("unborn");
        Files.writeString(unborn.repository.root().resolve("file.txt"), "first");
        var unbornResult = unborn.service.capture(unborn.run, unborn.repository, UUID.randomUUID(), unborn.branch());
        assertNull(unbornResult.sourceHeadSha());
        assertEquals("first", git(unborn.repository.root(), "show", unbornResult.snapshotSha() + ":file.txt"));
        assertEquals("", git(unborn.repository.root(), "rev-list", "--parents", "-n", "1", unbornResult.snapshotSha()).replace(unbornResult.snapshotSha(), "").trim());
    }

    @Test
    void siblingRunScopeIsExcludedNaturallyAndAliasesRemainIndependent() throws Exception {
        Fixture main = fixture("main");
        Path runRoot = main.repository.root().getParent();
        Path otherRoot = runRoot.resolve("other");
        Files.createDirectories(otherRoot);
        git(otherRoot, "init", "-b", "main");
        Path otherRemote = tempDir.resolve("other-remote.git");
        git(tempDir, "init", "--bare", otherRemote.toString());
        git(otherRoot, "remote", "add", "origin", otherRemote.toString());
        RunRepositoryWorkspace other = new RunRepositoryWorkspace(main.run.getId(), "other", otherRoot, otherRemote.toString(), "main", "work", null);
        Files.createDirectories(runRoot.resolve(".hgsdlc"));
        Files.writeString(runRoot.resolve(".hgsdlc/private.txt"), "runtime");
        Files.writeString(main.repository.root().resolve("main.txt"), "main");
        Files.writeString(otherRoot.resolve("other.txt"), "other");

        UUID operation = UUID.randomUUID();
        var first = main.service.capture(main.run, main.repository, operation, main.branch());
        var second = main.service.capture(main.run, other, operation, main.branch());

        assertEquals(List.of("main.txt"), git(main.repository.root(), "ls-tree", "-r", "--name-only", first.snapshotSha()).lines().toList());
        assertEquals(List.of("other.txt"), git(otherRoot, "ls-tree", "-r", "--name-only", second.snapshotSha()).lines().toList());
        assertEquals("runtime", Files.readString(runRoot.resolve(".hgsdlc/private.txt")));

        Path nestedWithoutCheckout = Files.createDirectory(main.repository.root().resolve("nested"));
        Files.writeString(nestedWithoutCheckout.resolve("partial.txt"), "wrong root");
        RunRepositoryWorkspace wrongRoot = new RunRepositoryWorkspace(main.run.getId(), "nested",
                nestedWithoutCheckout, main.repository.repoUrl(), "main", "work", null);
        var rejected = assertThrows(FailureSnapshotGitService.SnapshotException.class,
                () -> main.service.capture(main.run, wrongRoot, UUID.randomUUID(), main.branch()));
        assertEquals("FAILURE_SNAPSHOT_CHECKOUT_INVALID", rejected.errorCode());
        assertEquals(first.snapshotSha(), git(main.repository.root(), "rev-parse", "refs/heads/failure/" + main.run.getId()));
    }

    @Test
    void acceptedPushTimeoutIsVerifiedByRemoteSha() throws Exception {
        Fixture fixture = fixture("main");
        Path repo = fixture.repository.root();
        Files.writeString(repo.resolve("file.txt"), "snapshot");
        var captured = fixture.service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch());
        FailureSnapshotGitService service = service(request -> {
            var result = fixture.process.execute(request);
            if (request.command().contains("push")) {
                throw new IOException("Process timeout after 1s");
            }
            return result;
        });

        var outcome = service.pushAndVerify(fixture.run, fixture.repository, captured.snapshotSha(), fixture.branch());

        assertEquals(FailureSnapshotGitService.PushStatus.PUSHED, outcome.status());
        assertEquals(captured.snapshotSha(), outcome.remoteSha());

        String trustedUrl = "https://trusted.example/repository.git";
        RunRepositoryWorkspace trustedRepository = new RunRepositoryWorkspace(fixture.run.getId(),
                fixture.repository.alias(), repo, trustedUrl, "main", "work", null);
        ScmGitAuthService auth = Mockito.mock(ScmGitAuthService.class);
        when(auth.isHttpRepoUrl(trustedUrl)).thenReturn(true);
        when(auth.applyHttpAuth(Mockito.anyList(), Mockito.eq(trustedUrl),
                Mockito.nullable(ru.hgd.sdlc.domain.settings.ScmProviderConfig.class))).thenAnswer(invocation -> {
            List<String> command = invocation.getArgument(0);
            List<String> withHeader = new ArrayList<>(List.of("git", "-c",
                    "http.extraHeader=Authorization: Basic sentinel"));
            withHeader.addAll(command.subList(1, command.size()));
            return withHeader;
        });
        List<List<String>> issued = new ArrayList<>();
        FailureSnapshotGitService guarded = service(request -> {
            issued.add(request.command());
            if (request.command().contains("ls-remote") && request.command().contains(trustedUrl)
                    && !request.command().contains("--get-url")) {
                return new ProcessExecutionPort.ProcessExecutionResult(0,
                        captured.snapshotSha() + "\trefs/heads/failure/" + fixture.run.getId() + "\n",
                        "", "", "");
            }
            return fixture.process.execute(request);
        }, auth);
        var mismatch = guarded.pushAndVerify(fixture.run, trustedRepository, captured.snapshotSha(), fixture.branch());
        assertEquals(FailureSnapshotGitService.PushStatus.PUSHED, mismatch.status());
        List<List<String>> authenticatedCommands = issued.stream()
                .filter(command -> command.stream().anyMatch(arg -> arg.contains(".extraHeader=")))
                .toList();
        assertFalse(authenticatedCommands.isEmpty());
        assertTrue(authenticatedCommands.stream().allMatch(command -> command.contains(trustedUrl)));
        assertTrue(authenticatedCommands.stream().noneMatch(command -> command.contains("origin")));
        assertTrue(authenticatedCommands.stream().allMatch(command -> command.contains(
                "http." + trustedUrl + ".extraHeader=Authorization: Basic sentinel")));
        assertTrue(authenticatedCommands.stream().noneMatch(command -> command.stream()
                .anyMatch(arg -> arg.startsWith("http.extraHeader="))));

        git(repo, "config", "url." + fixture.remote + ".insteadOf", trustedUrl);
        issued.clear();
        var rewritten = guarded.pushAndVerify(fixture.run, trustedRepository, captured.snapshotSha(), fixture.branch());
        assertEquals(FailureSnapshotGitService.PushStatus.UNVERIFIED, rewritten.status());
        assertTrue(issued.stream().noneMatch(command -> command.stream().anyMatch(arg -> arg.contains(".extraHeader="))));

        git(repo, "config", "--unset", "url." + fixture.remote + ".insteadOf");
        git(repo, "config", "url." + fixture.remote + ".pushInsteadOf", trustedUrl);
        List<List<String>> pushIssued = new ArrayList<>();
        FailureSnapshotGitService pushGuarded = service(request -> {
            pushIssued.add(request.command());
            if (request.command().contains("ls-remote") && !request.command().contains("--get-url")) {
                return new ProcessExecutionPort.ProcessExecutionResult(0, "", "", "", "");
            }
            if (request.command().contains("push")) {
                return new ProcessExecutionPort.ProcessExecutionResult(1, "", "push blocked in test", "", "");
            }
            return fixture.process.execute(request);
        }, auth);
        pushGuarded.pushAndVerify(fixture.run, trustedRepository, captured.snapshotSha(), fixture.branch());
        assertTrue(pushIssued.stream().noneMatch(command -> command.contains("push")
                && command.stream().anyMatch(arg -> arg.contains(".extraHeader="))));
    }

    @Test
    void concurrentRemoteAdvanceIsAcceptedOnlyWhenSnapshotIsReachable() throws Exception {
        Fixture fixture = fixture("main");
        Path repo = fixture.repository.root();
        Files.writeString(repo.resolve("file.txt"), "base");
        git(repo, "add", "-A");
        git(repo, "commit", "-m", "base");
        UUID firstOperation = UUID.randomUUID();
        var first = fixture.service.capture(fixture.run, fixture.repository, firstOperation, fixture.branch());
        assertEquals(FailureSnapshotGitService.PushStatus.PUSHED,
                fixture.service.pushAndVerify(fixture.run, fixture.repository, first.snapshotSha(), fixture.branch()).status());
        String remoteBranch = "refs/heads/failure/" + fixture.run.getId();
        String sourceHead = git(repo, "rev-parse", "HEAD");
        git(repo, "push", "--force", "origin", sourceHead + ":" + remoteBranch);
        FailureSnapshotGitService.SnapshotException resetRemote = assertThrows(
                FailureSnapshotGitService.SnapshotException.class,
                () -> fixture.service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch()));
        assertEquals("FAILURE_SNAPSHOT_REMOTE_UNKNOWN", resetRemote.errorCode());
        FailureSnapshotGitService.SnapshotException pinnedRemoteReset = assertThrows(
                FailureSnapshotGitService.SnapshotException.class,
                () -> fixture.service.capture(fixture.run, fixture.repository, firstOperation, fixture.branch()));
        assertEquals("FAILURE_SNAPSHOT_REMOTE_UNKNOWN", pinnedRemoteReset.errorCode());
        var unsafePush = fixture.service.pushAndVerify(fixture.run, fixture.repository, first.snapshotSha(), fixture.branch());
        assertEquals(FailureSnapshotGitService.PushStatus.FAILED, unsafePush.status());
        assertEquals("FAILURE_SNAPSHOT_REMOTE_UNKNOWN", unsafePush.errorCode());
        assertEquals(first.snapshotSha(), git(repo, "rev-parse", remoteBranch));
        assertEquals(sourceHead, git(fixture.remote, "rev-parse", remoteBranch));
        git(repo, "push", "--force", "origin", first.snapshotSha() + ":" + remoteBranch);
        String nextTree = git(repo, "rev-parse", "HEAD^{tree}");
        String descendant = git(repo, "commit-tree", nextTree, "-p", first.snapshotSha(), "-m", "concurrent descendant");
        git(repo, "push", "origin", descendant + ":" + remoteBranch);
        var accepted = fixture.service.pushAndVerify(fixture.run, fixture.repository, first.snapshotSha(), fixture.branch());
        assertEquals(FailureSnapshotGitService.PushStatus.PUSHED, accepted.status());
        assertEquals(descendant, accepted.remoteSha());

        String divergent = git(repo, "commit-tree", nextTree, "-m", "unrelated");
        git(repo, "push", "--force", "origin", divergent + ":" + remoteBranch);
        var rejected = fixture.service.pushAndVerify(fixture.run, fixture.repository, first.snapshotSha(), fixture.branch());
        assertEquals(FailureSnapshotGitService.PushStatus.FAILED, rejected.status());
        assertEquals("FAILURE_SNAPSHOT_REMOTE_DIVERGED", rejected.errorCode());
        assertEquals(divergent, rejected.remoteSha());

        FailureSnapshotGitService uncertainService = service(request -> {
            if (request.command().contains("merge-base")) {
                return new ProcessExecutionPort.ProcessExecutionResult(128, "", "merge-base failed", "", "");
            }
            return fixture.process.execute(request);
        });
        var uncertain = uncertainService.pushAndVerify(fixture.run, fixture.repository, first.snapshotSha(), fixture.branch());
        assertEquals(FailureSnapshotGitService.PushStatus.UNVERIFIED, uncertain.status());
        assertEquals(divergent, uncertain.remoteSha());
        FailureSnapshotGitService timeoutService = service(request -> {
            if (request.command().contains("merge-base")) {
                throw new IOException("Process timeout after 1s");
            }
            return fixture.process.execute(request);
        });
        var timedOut = timeoutService.pushAndVerify(fixture.run, fixture.repository, first.snapshotSha(), fixture.branch());
        assertEquals(FailureSnapshotGitService.PushStatus.UNVERIFIED, timedOut.status());
        assertEquals(divergent, timedOut.remoteSha());

        git(repo, "update-ref", remoteBranch, divergent);
        FailureSnapshotGitService.SnapshotException unknownLocal = assertThrows(
                FailureSnapshotGitService.SnapshotException.class,
                () -> fixture.service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch()));
        assertEquals("FAILURE_SNAPSHOT_LOCAL_UNKNOWN", unknownLocal.errorCode());
        assertEquals(divergent, git(repo, "rev-parse", remoteBranch));
        git(repo, "update-ref", "-d", remoteBranch);
        UUID spoofOperation = UUID.randomUUID();
        String spoofed = git(repo, "commit-tree", nextTree, "-m",
                "hgdlc(failure-snapshot): run=" + fixture.run.getId() + " operation=" + spoofOperation + "\n\n"
                        + "Run-Id: " + fixture.run.getId() + "-other\n"
                        + "Operation-Id: " + spoofOperation + "\n"
                        + "Source-Head: " + first.sourceHeadSha() + "\n"
                        + "Node-Id: node-a");
        git(repo, "push", "--force", "origin", spoofed + ":" + remoteBranch);
        FailureSnapshotGitService.SnapshotException unknownRemote = assertThrows(
                FailureSnapshotGitService.SnapshotException.class,
                () -> fixture.service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch()));
        assertEquals("FAILURE_SNAPSHOT_REMOTE_UNKNOWN", unknownRemote.errorCode());
        String invalidOperation = git(repo, "commit-tree", nextTree, "-m",
                "hgdlc(failure-snapshot): run=" + fixture.run.getId() + " operation=invalid\n\n"
                        + "Run-Id: " + fixture.run.getId() + "\n"
                        + "Operation-Id: invalid\n"
                        + "Source-Head: " + first.sourceHeadSha() + "\n"
                        + "Node-Id: node-a");
        git(repo, "push", "--force", "origin", invalidOperation + ":" + remoteBranch);
        FailureSnapshotGitService.SnapshotException invalidRemote = assertThrows(
                FailureSnapshotGitService.SnapshotException.class,
                () -> fixture.service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch()));
        assertEquals("FAILURE_SNAPSHOT_REMOTE_UNKNOWN", invalidRemote.errorCode());

        UUID remoteOperation = UUID.randomUUID();
        String validRemote = snapshotCommit(repo, nextTree, first.snapshotSha(),
                fixture.run.getId(), remoteOperation, sourceHead);
        git(repo, "push", "--force", "origin", validRemote + ":" + remoteBranch);
        var advanced = fixture.service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch());
        assertEquals(validRemote, git(repo, "rev-parse", advanced.snapshotSha() + "^"));
        assertEquals(advanced.snapshotSha(), git(repo, "rev-parse", remoteBranch));

        git(repo, "push", "--force", "origin", first.snapshotSha() + ":" + remoteBranch);
        var retained = fixture.service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch());
        assertEquals(advanced.snapshotSha(), git(repo, "rev-parse", retained.snapshotSha() + "^"));

        String validDivergence = snapshotCommit(repo, nextTree, first.snapshotSha(),
                fixture.run.getId(), UUID.randomUUID(), sourceHead);
        git(repo, "push", "--force", "origin", validDivergence + ":" + remoteBranch);
        FailureSnapshotGitService.SnapshotException divergedRemote = assertThrows(
                FailureSnapshotGitService.SnapshotException.class,
                () -> fixture.service.capture(fixture.run, fixture.repository, UUID.randomUUID(), fixture.branch()));
        assertEquals("FAILURE_SNAPSHOT_REMOTE_DIVERGED", divergedRemote.errorCode());
    }

    private Fixture fixture(String alias) throws Exception {
        UUID runId = UUID.randomUUID();
        Path runRoot = tempDir.resolve(alias + "-" + runId);
        Path repo = runRoot.resolve(alias);
        Path remote = tempDir.resolve(alias + "-" + runId + "-remote.git");
        Files.createDirectories(repo);
        git(repo, "init", "-b", "main");
        git(tempDir, "init", "--bare", remote.toString());
        git(repo, "remote", "add", "origin", remote.toString());
        RunEntity run = RunEntity.builder().id(runId).currentNodeId("node-a").workspaceRoot(runRoot.toString()).build();
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(runId, alias, repo, remote.toString(), "main", "work", null);
        ProcessExecutionPort process = new DefaultProcessExecutionAdapter(new WorkerRunProcessStateService(Mockito.mock(ExecutionRunRepository.class)));
        return new Fixture(run, repository, remote, process, service(process));
    }

    private Fixture fixtureWithCommittedChanges(String alias) throws Exception {
        Fixture fixture = fixture(alias);
        Path repo = fixture.repository.root();
        Files.writeString(repo.resolve("file.txt"), "base");
        git(repo, "add", "-A");
        git(repo, "commit", "-m", "base");
        String baseSha = git(repo, "rev-parse", "HEAD");
        Files.writeString(repo.resolve("file.txt"), "approved");
        git(repo, "add", "-A");
        git(repo, "commit", "-m", "approve");
        return withBaseHeadSha(fixture, baseSha);
    }

    private Fixture withBaseHeadSha(Fixture fixture, String baseHeadSha) {
        RunRepositoryWorkspace repository = new RunRepositoryWorkspace(fixture.repository.runId(),
                fixture.repository.alias(), fixture.repository.root(), fixture.repository.repoUrl(),
                fixture.repository.targetBranch(), fixture.repository.workBranch(), baseHeadSha);
        return new Fixture(fixture.run, repository, fixture.remote, fixture.process, fixture.service);
    }

    private FailureSnapshotGitService service(ProcessExecutionPort process) {
        return service(process, new ScmGitAuthService());
    }

    private FailureSnapshotGitService service(ProcessExecutionPort process, ScmGitAuthService auth) {
        return service(process, auth, "hgdlc(failure-snapshot): run=${run.id} operation=${snapshot.operation_id}\n\n"
                + "Operation-Id: ${snapshot.operation_id}\nRun-Id: ${run.id}\n"
                + "Source-Head: ${snapshot.source_head}\nNode-Id: ${snapshot.node_id}");
    }

    private FailureSnapshotGitService service(ProcessExecutionPort process, String template) {
        return service(process, new ScmGitAuthService(), template);
    }

    private FailureSnapshotGitService service(ProcessExecutionPort process, ScmGitAuthService auth, String template) {
        RunGitIdentitySettings settings = Mockito.mock(RunGitIdentitySettings.class);
        when(settings.runtimeGitIdentity())
                .thenReturn(new RunGitIdentitySettings.Identity("runtime bot", "bot@example.com"));
        RunGitCommandRunner runner = new RunGitCommandRunner(process, gitProperties(30));
        ProjectPublicationTemplateService templates = Mockito.mock(ProjectPublicationTemplateService.class);
        ProjectPublicationTemplatesResult values = Mockito.mock(ProjectPublicationTemplatesResult.class);
        when(values.failureSnapshotCommitMessageTemplate()).thenReturn(template);
        when(templates.resolveEffectiveTemplates(Mockito.nullable(UUID.class))).thenReturn(values);
        var paths = new RunWorkspacePaths(tempDir::toString, Mockito.mock(WorkspaceFs.class));
        return new FailureSnapshotGitService(runner, paths, settings,
                Mockito.mock(ProjectRepository.class), Mockito.mock(ScmProviderConfigReader.class), auth,
                templates, new InstructionTemplateRenderer(),
                new StepContextResolver(Mockito.mock(ExecutionNodeExecutionRepository.class), new ObjectMapper()));
    }

    private String snapshotCommit(Path repo, String tree, String parent, UUID runId,
                                  UUID operationId, String sourceHead) throws Exception {
        String plain = git(repo, "commit-tree", tree, "-p", parent, "-m", "Any visible message");
        String raw = git(repo, "cat-file", "-p", plain);
        int separator = raw.indexOf("\n\n");
        Path objectFile = tempDir.resolve("test-snapshot-" + operationId);
        Files.writeString(objectFile, raw.substring(0, separator)
                + "\nhgdlc-run-id " + runId
                + "\nhgdlc-operation-id " + operationId
                + "\nhgdlc-source-head " + sourceHead
                + raw.substring(separator) + "\n");
        return git(repo, "hash-object", "-t", "commit", "-w", objectFile.toString());
    }

    private String git(Path directory, String... args) throws Exception {
        return gitRaw(directory, args).trim();
    }

    private String gitRaw(Path directory, String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("git"));
        command.addAll(List.of(args));
        ProcessBuilder builder = new ProcessBuilder(command).directory(directory.toFile()).redirectErrorStream(true);
        builder.environment().putAll(Map.of("GIT_AUTHOR_NAME", "test", "GIT_AUTHOR_EMAIL", "test@example.com",
                "GIT_COMMITTER_NAME", "test", "GIT_COMMITTER_EMAIL", "test@example.com"));
        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes());
        assertEquals(0, process.waitFor(), () -> String.join(" ", command) + "\n" + output);
        return output;
    }

    private record Fixture(RunEntity run, RunRepositoryWorkspace repository, Path remote,
                           ProcessExecutionPort process, FailureSnapshotGitService service) {
        String branch() { return "failure/" + run.getId(); }
    }

    private static GitOperationProperties gitProperties(int timeoutSeconds) {
        GitOperationProperties properties = new GitOperationProperties();
        properties.setTimeoutSeconds(timeoutSeconds);
        return properties;
    }
}
