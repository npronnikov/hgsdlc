package ru.hgd.sdlc.application.execution.support;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort.ProcessCancelledException;
import ru.hgd.sdlc.application.settings.ScmGitAuthService;
import ru.hgd.sdlc.application.settings.ScmProviderConfigReader;
import ru.hgd.sdlc.application.execution.port.out.RunGitIdentitySettings;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.settings.ScmProviderConfig;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

/** Captures a run repository's working tree without changing its HEAD or real index. */
@Service
@RequiredArgsConstructor
public class FailureSnapshotGitService {
    private static final String ZERO_SHA = "0000000000000000000000000000000000000000";
    private static final Pattern OBJECT_ID = Pattern.compile("(?:[0-9a-f]{40}|[0-9a-f]{64})");
    private static final Pattern RESERVED_SNAPSHOT_BRANCH = Pattern.compile(
            "failure/[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}(?:/.*)?", Pattern.DOTALL);
    private static final String RUN_HEADER = "hgdlc-run-id ";
    private static final String OPERATION_HEADER = "hgdlc-operation-id ";
    private static final String SOURCE_HEAD_HEADER = "hgdlc-source-head ";
    private static final int LOCAL_TIMEOUT_SECONDS = 30;
    private static final int REMOTE_TIMEOUT_SECONDS = 60;

    private final RunGitCommandRunner gitCommandRunner;
    private final RunWorkspacePaths runWorkspacePaths;
    private final RunGitIdentitySettings gitIdentitySettings;
    private final ProjectQueries projectRepository;
    private final ScmProviderConfigReader scmProviderConfigReader;
    private final ScmGitAuthService scmGitAuthService;
    private final ProjectPublicationTemplateService projectPublicationTemplateService;
    private final InstructionTemplateRenderer templateRenderer;
    private final StepContextResolver stepContextResolver;

    public record CaptureResult(String sourceHeadSha, String snapshotSha) {
    }

    public record CurrentTreeComparison(boolean sameAsHead, boolean sameAsSnapshot, boolean sameAsBase) {
        /** Comparison without a run baseline: the base check is treated as equal (legacy behavior). */
        public CurrentTreeComparison(boolean sameAsHead, boolean sameAsSnapshot) {
            this(sameAsHead, sameAsSnapshot, true);
        }
    }

    public enum PushStatus { PUSHED, FAILED, UNVERIFIED }

    public record PushOutcome(PushStatus status, String remoteSha, String errorCode) {
    }

    public static final class SnapshotException extends RuntimeException {
        private final String errorCode;

        public SnapshotException(String errorCode, String message) {
            this(errorCode, message, null);
        }

        public SnapshotException(String errorCode, String message, Throwable cause) {
            super(message, cause);
            this.errorCode = errorCode;
        }

        public String errorCode() {
            return errorCode;
        }
    }

    public void validateBranchName(UUID runId, String name) {
        if (name.equals("failure") || RESERVED_SNAPSHOT_BRANCH.matcher(name).matches()) {
            throw new ValidationException("Branch conflicts with a reserved failure snapshot branch");
        }
        if (name.length() > 255 || name.startsWith("refs/") || name.startsWith("-") || name.contains("@{")
                || name.equals("HEAD") || name.equals("@") || name.chars().anyMatch(Character::isISOControl)) {
            throw new ValidationException("Invalid snapshot branch");
        }
        Path temporary = branchValidationDirectory();
        try {
            CommandResult result = gitCommandRunner.runGitCommand(runId,
                    List.of("git", "check-ref-format", "--branch", name), temporary, LOCAL_TIMEOUT_SECONDS,
                    temporary.resolve("out"), temporary.resolve("err"));
            if (result.exitCode() != 0) {
                throw new ValidationException("Invalid snapshot branch");
            }
        } catch (IOException ex) {
            throw new SnapshotException("FAILURE_SNAPSHOT_GIT_IO", "Could not check snapshot branch", ex);
        } finally {
            deleteTemporaryDirectory(temporary);
        }
    }

    public CaptureResult capture(RunEntity run, RunRepositoryWorkspace repository, UUID operationId, String branch) {
        validate(run, repository, operationId);
        Path temporary = snapshotDirectory(run);
        try {
            validateCheckoutRoot(run, repository, temporary);
            String localRef = localSnapshotRef(run, branch);
            Optional<CaptureResult> existing = findPinnedSnapshot(run, repository, operationId, localRef, temporary);
            if (existing.isPresent()) {
                return existing.get();
            }

            String sourceHead = resolveRef(run, repository, "HEAD^{commit}", temporary);
            String localTip = resolveRef(run, repository, localRef, temporary);
            if (localTip != null) {
                readSnapshotMetadata(run, repository, localTip, null, temporary, "FAILURE_SNAPSHOT_LOCAL_UNKNOWN");
            }
            String remoteTip = knownRemoteTip(run, repository, localRef, temporary);
            String parentTip;
            if (localTip == null) {
                parentTip = remoteTip;
                if (remoteTip != null) {
                    ensureSuccess(runGit(run, repository, temporary, "anchor_remote_tip",
                            List.of("git", "update-ref", localRef, remoteTip, ZERO_SHA), Map.of(), false),
                            "FAILURE_SNAPSHOT_BRANCH_CONFLICT");
                    localTip = remoteTip;
                }
            } else if (remoteTip == null || remoteTip.equals(localTip)) {
                parentTip = localTip;
            } else {
                Boolean localBeforeRemote = isAncestor(run, repository, localTip, remoteTip, temporary);
                if (localBeforeRemote == null) {
                    throw failure("FAILURE_SNAPSHOT_REMOTE_UNVERIFIED");
                }
                if (localBeforeRemote) {
                    parentTip = remoteTip;
                } else {
                    Boolean remoteBeforeLocal = isAncestor(run, repository, remoteTip, localTip, temporary);
                    if (remoteBeforeLocal == null) {
                        throw failure("FAILURE_SNAPSHOT_REMOTE_UNVERIFIED");
                    }
                    if (!remoteBeforeLocal) {
                        throw failure("FAILURE_SNAPSHOT_REMOTE_DIVERGED");
                    }
                    parentTip = localTip;
                }
            }

            String tree = writeCurrentTree(run, repository, sourceHead, temporary);

            String parent = parentTip == null ? sourceHead : parentTip;
            List<String> commitCommand = new ArrayList<>(List.of("git", "commit-tree", tree));
            if (parent != null) {
                commitCommand.addAll(List.of("-p", parent));
            }
            Path messageFile = temporary.resolve("snapshot-commit-message");
            try {
                Files.writeString(messageFile,
                        renderCommitMessage(run, repository, operationId, sourceHead), StandardCharsets.UTF_8);
            } catch (IOException ex) {
                throw failure("FAILURE_SNAPSHOT_COMMIT_MESSAGE_WRITE_FAILED");
            }
            commitCommand.addAll(List.of("-F", messageFile.toString()));
            Map<String, String> commitEnvironment = commitEnvironment();
            String plainCommit = requireObjectId(runGit(run, repository, temporary, "commit_tree",
                    commitCommand, commitEnvironment, false), "FAILURE_SNAPSHOT_COMMIT_FAILED");
            String snapshot = withMetadataHeaders(run, repository, operationId, sourceHead, plainCommit, temporary);
            if (!Objects.equals(sourceHead, resolveRef(run, repository, "HEAD^{commit}", temporary))) {
                throw failure("FAILURE_SNAPSHOT_HEAD_CHANGED");
            }
            String operationRef = operationRef(operationId);
            CommandResult pin = runGit(run, repository, temporary, "pin_operation",
                    List.of("git", "update-ref", operationRef, snapshot, ZERO_SHA), Map.of(), false);
            if (pin.exitCode() != 0) {
                return findPinnedSnapshot(run, repository, operationId, localRef, temporary)
                        .orElseThrow(() -> failure("FAILURE_SNAPSHOT_PIN_FAILED"));
            }
            advanceBranch(run, repository, snapshot, localTip, localRef, temporary);
            return new CaptureResult(sourceHead, snapshot);
        } finally {
            deleteTemporaryDirectory(temporary);
        }
    }

    /**
     * Compares the same tree that capture would commit without touching HEAD or the real index.
     * The baseline check is only needed for a first snapshot of a clean worktree; otherwise its
     * result is neutral ({@code true}), as it is when the baseline is unavailable.
     */
    public CurrentTreeComparison compareCurrentTree(RunEntity run, RunRepositoryWorkspace repository,
                                                    String snapshotSha) {
        if (run == null || run.getId() == null || repository == null
                || !run.getId().equals(repository.runId())
                || snapshotSha != null && !isObjectId(snapshotSha)) {
            throw failure("FAILURE_SNAPSHOT_INVALID_INPUT");
        }
        Path temporary = snapshotDirectory(run);
        try {
            validateCheckoutRoot(run, repository, temporary);
            String sourceHead = resolveRef(run, repository, "HEAD^{commit}", temporary);
            String currentTree = writeCurrentTree(run, repository, sourceHead, temporary);
            String snapshotTree = snapshotSha == null ? null
                    : resolveRef(run, repository, snapshotSha + "^{tree}", temporary);
            if (snapshotSha != null && snapshotTree == null) {
                throw failure("FAILURE_SNAPSHOT_LOCAL_MISSING");
            }
            if (!Objects.equals(sourceHead, resolveRef(run, repository, "HEAD^{commit}", temporary))) {
                throw failure("FAILURE_SNAPSHOT_HEAD_CHANGED");
            }
            String headTree = sourceHead == null
                    ? emptyTree(run, repository, temporary)
                    : resolveRef(run, repository, sourceHead + "^{tree}", temporary);
            if (sourceHead != null && headTree == null) {
                throw failure("FAILURE_SNAPSHOT_REF_INVALID");
            }
            boolean sameAsHead = currentTree.equals(headTree);
            boolean sameAsBase = snapshotSha != null || !sameAsHead
                    || sameAsBase(run, repository, currentTree, temporary);
            return new CurrentTreeComparison(sameAsHead, currentTree.equals(snapshotTree), sameAsBase);
        } finally {
            deleteTemporaryDirectory(temporary);
        }
    }

    /**
     * Compares the captured tree with the run baseline tree. A missing, malformed or locally unavailable
     * baseline keeps the legacy behavior and reports equality, so it can never hide a capture.
     */
    private boolean sameAsBase(RunEntity run, RunRepositoryWorkspace repository, String currentTree, Path temporary) {
        String baseSha = TextUtil.trimToNull(repository.baseHeadSha());
        if (baseSha == null || !isObjectId(baseSha)) {
            return true;
        }
        try {
            String baseTree = resolveRef(run, repository, baseSha + "^{tree}", temporary);
            return baseTree == null || currentTree.equals(baseTree);
        } catch (SnapshotException ex) {
            if (!"FAILURE_SNAPSHOT_GIT_IO".equals(ex.errorCode())
                    || ex.getCause() instanceof ProcessCancelledException
                    || Thread.currentThread().isInterrupted()) {
                throw ex;
            }
            // An optional baseline read must not turn an I/O outage into a capture failure.
            return true;
        }
    }

    private List<String> gitAddAllCommand(RunEntity run, Path root) {
        if (root.equals(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            return List.of("git", "add", "-A", "--", ".", ":(top,exclude).hgsdlc/**");
        }
        return List.of("git", "add", "-A", "--", ".");
    }

    private String writeCurrentTree(RunEntity run, RunRepositoryWorkspace repository, String sourceHead,
                                    Path temporary) {
        Path index = temporary.resolve("snapshot.index");
        Map<String, String> indexEnvironment = Map.of("GIT_INDEX_FILE", index.toString());
        List<String> readTree = sourceHead == null
                ? List.of("git", "read-tree", "--empty")
                : List.of("git", "read-tree", sourceHead);
        ensureSuccess(runGit(run, repository, temporary, "read_tree", readTree, indexEnvironment, false),
                "FAILURE_SNAPSHOT_INDEX_FAILED");
        ensureSuccess(runGit(run, repository, temporary, "add", gitAddAllCommand(run, repository.root()),
                indexEnvironment, false), "FAILURE_SNAPSHOT_INDEX_FAILED");
        return requireObjectId(runGit(run, repository, temporary, "write_tree",
                List.of("git", "write-tree"), indexEnvironment, false), "FAILURE_SNAPSHOT_TREE_FAILED");
    }

    private String emptyTree(RunEntity run, RunRepositoryWorkspace repository, Path temporary) {
        Map<String, String> indexEnvironment = Map.of("GIT_INDEX_FILE", temporary.resolve("empty.index").toString());
        ensureSuccess(runGit(run, repository, temporary, "read_empty_tree",
                List.of("git", "read-tree", "--empty"), indexEnvironment, false),
                "FAILURE_SNAPSHOT_INDEX_FAILED");
        return requireObjectId(runGit(run, repository, temporary, "write_empty_tree",
                List.of("git", "write-tree"), indexEnvironment, false), "FAILURE_SNAPSHOT_TREE_FAILED");
    }

    /** Returns the durable operation pin and repairs a branch update interrupted after pinning. */
    public Optional<CaptureResult> findPinnedSnapshot(RunEntity run, RunRepositoryWorkspace repository,
                                                       UUID operationId, String branch) {
        validate(run, repository, operationId);
        Path temporary = snapshotDirectory(run);
        try {
            validateCheckoutRoot(run, repository, temporary);
            return findPinnedSnapshot(run, repository, operationId, localSnapshotRef(run, branch), temporary);
        } finally {
            deleteTemporaryDirectory(temporary);
        }
    }

    /** Checks that the selected directory is the root of its own usable Git worktree. */
    public void validateCheckout(RunEntity run, RunRepositoryWorkspace repository) {
        if (run == null || run.getId() == null || repository == null
                || !run.getId().equals(repository.runId())) {
            throw failure("FAILURE_SNAPSHOT_INVALID_INPUT");
        }
        Path temporary = snapshotDirectory(run);
        try {
            validateCheckoutRoot(run, repository, temporary);
        } finally {
            deleteTemporaryDirectory(temporary);
        }
    }

    /** Reads the operation pin without remote I/O or branch repair, for push retry during outages. */
    public Optional<CaptureResult> findPinnedSnapshotLocally(RunEntity run, RunRepositoryWorkspace repository,
                                                              UUID operationId) {
        validate(run, repository, operationId);
        Path temporary = snapshotDirectory(run);
        try {
            validateCheckoutRoot(run, repository, temporary);
            return readPinnedSnapshot(run, repository, operationId, temporary);
        } finally {
            deleteTemporaryDirectory(temporary);
        }
    }

    public PushOutcome pushAndVerify(RunEntity run, RunRepositoryWorkspace repository, String snapshotSha, String branch) {
        if (run == null || repository == null || !isObjectId(snapshotSha)) {
            return new PushOutcome(PushStatus.FAILED, null, "FAILURE_SNAPSHOT_INVALID_SHA");
        }
        Path temporary = snapshotDirectory(run);
        try {
            try {
                validateCheckoutRoot(run, repository, temporary);
            } catch (SnapshotException ex) {
                return new PushOutcome(PushStatus.FAILED, null, ex.errorCode());
            }
            if (!snapshotSha.equals(resolveRef(run, repository, snapshotSha + "^{commit}", temporary))) {
                return new PushOutcome(PushStatus.FAILED, null, "FAILURE_SNAPSHOT_INVALID_SHA");
            }
            try {
                readSnapshotMetadata(run, repository, snapshotSha, null, temporary, "FAILURE_SNAPSHOT_INVALID_SHA");
            } catch (SnapshotException ex) {
                return new PushOutcome(PushStatus.FAILED, null, ex.errorCode());
            }
            String ref = "refs/heads/" + branch;
            RemoteTip beforePush = queryRemoteTip(run, repository, ref, temporary);
            if (!beforePush.verified()) {
                return new PushOutcome(PushStatus.UNVERIFIED, null, "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED");
            }
            if (beforePush.sha() != null) {
                if (beforePush.sha().equals(snapshotSha)) {
                    return new PushOutcome(PushStatus.PUSHED, beforePush.sha(), null);
                }
                Boolean alreadyReachable = remoteContains(run, repository, snapshotSha, beforePush.sha(), ref, temporary);
                if (alreadyReachable == null) {
                    return new PushOutcome(PushStatus.UNVERIFIED, beforePush.sha(), "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED");
                }
                if (alreadyReachable) {
                    return new PushOutcome(PushStatus.PUSHED, beforePush.sha(), null);
                }
                Boolean remoteBeforeSnapshot = isAncestor(run, repository, beforePush.sha(), snapshotSha, temporary);
                if (remoteBeforeSnapshot == null) {
                    return new PushOutcome(PushStatus.UNVERIFIED, beforePush.sha(), "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED");
                }
                if (!remoteBeforeSnapshot) {
                    return new PushOutcome(PushStatus.FAILED, beforePush.sha(), "FAILURE_SNAPSHOT_REMOTE_DIVERGED");
                }
                if (ref.equals(failureRef(run))) {
                    try {
                        readSnapshotMetadata(run, repository, beforePush.sha(), null, temporary,
                                "FAILURE_SNAPSHOT_REMOTE_UNKNOWN");
                    } catch (SnapshotException ex) {
                        return new PushOutcome(PushStatus.FAILED, beforePush.sha(), ex.errorCode());
                    }
                }
            }
            boolean pushSucceeded;
            try {
                CommandResult push = runGit(run, repository, temporary, "push", authenticated(run, repository, temporary,
                        List.of("git", "push", repository.repoUrl(), snapshotSha + ":" + ref)),
                        Map.of("GIT_TERMINAL_PROMPT", "0"), true);
                pushSucceeded = push.exitCode() == 0;
            } catch (SnapshotException ex) {
                pushSucceeded = false;
            }
            RemoteTip observed = queryRemoteTip(run, repository, ref, temporary);
            if (!observed.verified()) {
                return new PushOutcome(PushStatus.UNVERIFIED, null, "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED");
            }
            if (observed.sha() == null) {
                return new PushOutcome(pushSucceeded ? PushStatus.UNVERIFIED : PushStatus.FAILED,
                        null, pushSucceeded ? "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED" : "FAILURE_SNAPSHOT_PUSH_FAILED");
            }
            if (observed.sha().equals(snapshotSha)) {
                return new PushOutcome(PushStatus.PUSHED, observed.sha(), null);
            }
            Boolean reachable = remoteContains(run, repository, snapshotSha, observed.sha(), ref, temporary);
            if (reachable == null) {
                return new PushOutcome(PushStatus.UNVERIFIED, observed.sha(), "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED");
            }
            if (reachable) {
                return new PushOutcome(PushStatus.PUSHED, observed.sha(), null);
            }
            return new PushOutcome(PushStatus.FAILED, observed.sha(), "FAILURE_SNAPSHOT_REMOTE_DIVERGED");
        } catch (SnapshotException ex) {
            return new PushOutcome(PushStatus.UNVERIFIED, null, ex.errorCode());
        } finally {
            deleteTemporaryDirectory(temporary);
        }
    }

    private Optional<CaptureResult> findPinnedSnapshot(RunEntity run, RunRepositoryWorkspace repository,
                                                        UUID operationId, String localRef, Path temporary) {
        Optional<CaptureResult> pinned = readPinnedSnapshot(run, repository, operationId, temporary);
        pinned.ifPresent(snapshot -> repairBranch(run, repository, snapshot.snapshotSha(), localRef, temporary));
        return pinned;
    }

    private Optional<CaptureResult> readPinnedSnapshot(RunEntity run, RunRepositoryWorkspace repository,
                                                       UUID operationId, Path temporary) {
        String pinned = resolveRef(run, repository, operationRef(operationId), temporary);
        if (pinned == null) {
            return Optional.empty();
        }
        SnapshotMetadata metadata = readSnapshotMetadata(run, repository, pinned, operationId, temporary,
                "FAILURE_SNAPSHOT_PIN_INVALID");
        return Optional.of(new CaptureResult(metadata.sourceHead(), pinned));
    }

    private void repairBranch(RunEntity run, RunRepositoryWorkspace repository, String pinned, String localRef, Path temporary) {
        String current = resolveRef(run, repository, localRef, temporary);
        boolean hadLocalTip = current != null;
        if (current != null) {
            readSnapshotMetadata(run, repository, current, null, temporary, "FAILURE_SNAPSHOT_LOCAL_UNKNOWN");
        }
        String remote = knownRemoteTip(run, repository, localRef, temporary);
        if (current == null) {
            if (remote != null) {
                CommandResult anchor = runGit(run, repository, temporary, "anchor_remote_tip",
                        List.of("git", "update-ref", localRef, remote, ZERO_SHA), Map.of(), false);
                current = anchor.exitCode() == 0 ? remote : resolveRef(run, repository, localRef, temporary);
                if (current == null) {
                    throw failure("FAILURE_SNAPSHOT_BRANCH_CONFLICT");
                }
            }
        }
        if (!hadLocalTip && current != null) {
            readSnapshotMetadata(run, repository, current, null, temporary, "FAILURE_SNAPSHOT_LOCAL_UNKNOWN");
        }
        if (current != null && remote != null && !current.equals(remote)) {
            Boolean localBeforeRemote = isAncestor(run, repository, current, remote, temporary);
            Boolean remoteBeforeLocal = isAncestor(run, repository, remote, current, temporary);
            if (localBeforeRemote == null || remoteBeforeLocal == null) {
                throw failure("FAILURE_SNAPSHOT_REMOTE_UNVERIFIED");
            }
            if (!localBeforeRemote && !remoteBeforeLocal) {
                throw failure("FAILURE_SNAPSHOT_REMOTE_DIVERGED");
            }
        }
        if (pinned.equals(current)) {
            return;
        }
        Boolean pinnedIsAncestor = current == null ? false : isAncestor(run, repository, pinned, current, temporary);
        if (Boolean.TRUE.equals(pinnedIsAncestor)) {
            return;
        }
        if (pinnedIsAncestor == null) {
            throw failure("FAILURE_SNAPSHOT_BRANCH_UNVERIFIED");
        }
        Boolean currentIsAncestor = current == null ? true : isAncestor(run, repository, current, pinned, temporary);
        if (currentIsAncestor == null) {
            throw failure("FAILURE_SNAPSHOT_BRANCH_UNVERIFIED");
        }
        if (!currentIsAncestor) {
            throw failure("FAILURE_SNAPSHOT_BRANCH_DIVERGED");
        }
        advanceBranch(run, repository, pinned, current, localRef, temporary);
    }

    private void advanceBranch(RunEntity run, RunRepositoryWorkspace repository, String target, String expected,
                               String localRef, Path temporary) {
        CommandResult update = runGit(run, repository, temporary, "advance_branch",
                List.of("git", "update-ref", localRef, target, expected == null ? ZERO_SHA : expected),
                Map.of(), false);
        if (update.exitCode() == 0) {
            return;
        }
        String current = resolveRef(run, repository, localRef, temporary);
        if (current != null) {
            readSnapshotMetadata(run, repository, current, null, temporary, "FAILURE_SNAPSHOT_LOCAL_UNKNOWN");
        }
        Boolean targetIsAncestor = current == null ? false : isAncestor(run, repository, target, current, temporary);
        if (targetIsAncestor == null) {
            throw failure("FAILURE_SNAPSHOT_BRANCH_UNVERIFIED");
        }
        if (!targetIsAncestor) {
            throw failure("FAILURE_SNAPSHOT_BRANCH_CONFLICT");
        }
    }

    private String knownRemoteTip(RunEntity run, RunRepositoryWorkspace repository, String localRef, Path temporary) {
        // Only the managed failure branch can supply a trusted parent. Other destinations are checked at push.
        if (!localRef.equals(failureRef(run))) return null;
        RemoteTip remote = queryRemoteTip(run, repository, localRef, temporary);
        if (!remote.verified()) {
            throw failure("FAILURE_SNAPSHOT_REMOTE_UNVERIFIED");
        }
        if (remote.sha() == null) {
            return null;
        }
        ensureSuccess(runGit(run, repository, temporary, "fetch_remote_tip", authenticated(run, repository, temporary,
                        List.of("git", "fetch", "--no-tags", repository.repoUrl(), failureRef(run))),
                Map.of("GIT_TERMINAL_PROMPT", "0"), true), "FAILURE_SNAPSHOT_REMOTE_UNVERIFIED");
        String fetched = resolveRef(run, repository, "FETCH_HEAD^{commit}", temporary);
        if (!remote.sha().equals(fetched)) {
            throw failure("FAILURE_SNAPSHOT_REMOTE_UNVERIFIED");
        }
        readSnapshotMetadata(run, repository, fetched, null, temporary, "FAILURE_SNAPSHOT_REMOTE_UNKNOWN");
        return fetched;
    }

    private SnapshotMetadata readSnapshotMetadata(RunEntity run, RunRepositoryWorkspace repository, String sha,
                                                  UUID expectedOperationId, Path temporary, String failureCode) {
        CommandResult type = runGit(run, repository, temporary, "read_snapshot_type",
                List.of("git", "cat-file", "-t", sha), Map.of(), false);
        if (type.exitCode() != 0 || !"commit".equals(type.stdout().strip())) {
            throw failure(failureCode);
        }
        CommandResult result = runGit(run, repository, temporary, "read_snapshot_message",
                List.of("git", "cat-file", "-p", sha), Map.of(), false);
        if (result.exitCode() != 0 || result.stdout() == null) {
            throw failure(failureCode);
        }
        int separator = result.stdout().indexOf("\n\n");
        if (separator < 0) {
            throw failure(failureCode);
        }
        String[] headers = result.stdout().substring(0, separator).split("\n");
        UUID headerRun = parseCanonicalUuid(singleHeader(headers, RUN_HEADER));
        UUID headerOperation = parseCanonicalUuid(singleHeader(headers, OPERATION_HEADER));
        String sourceHead = singleHeader(headers, SOURCE_HEAD_HEADER);
        if (headerRun == null || !headerRun.equals(run.getId())
                || headerOperation == null
                || (expectedOperationId != null && !expectedOperationId.equals(headerOperation))
                || sourceHead == null || (!"unborn".equals(sourceHead) && !isObjectId(sourceHead))) {
            throw failure(failureCode);
        }
        return new SnapshotMetadata(headerOperation, "unborn".equals(sourceHead) ? null : sourceHead);
    }

    private String singleHeader(String[] lines, String prefix) {
        String value = null;
        for (String line : lines) {
            if (line.startsWith(prefix)) {
                if (value != null) {
                    return null;
                }
                value = line.substring(prefix.length()).trim();
            }
        }
        return value;
    }

    private UUID parseCanonicalUuid(String value) {
        if (value == null) {
            return null;
        }
        try {
            UUID parsed = UUID.fromString(value);
            return parsed.toString().equals(value) ? parsed : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private Boolean remoteContains(RunEntity run, RunRepositoryWorkspace repository, String snapshot,
                                   String remote, String ref, Path temporary) {
        CommandResult fetch = runGit(run, repository, temporary, "fetch_verified_remote", authenticated(run, repository, temporary,
                List.of("git", "fetch", "--no-tags", repository.repoUrl(), ref)),
                Map.of("GIT_TERMINAL_PROMPT", "0"), true);
        if (fetch.exitCode() != 0 || !remote.equals(resolveRef(run, repository, "FETCH_HEAD^{commit}", temporary))) {
            return null;
        }
        return isAncestor(run, repository, snapshot, remote, temporary);
    }

    private Boolean isAncestor(RunEntity run, RunRepositoryWorkspace repository, String ancestor, String descendant,
                               Path temporary) {
        try {
            CommandResult result = runGit(run, repository, temporary, "is_ancestor",
                    List.of("git", "merge-base", "--is-ancestor", ancestor, descendant), Map.of(), false);
            return switch (result.exitCode()) {
                case 0 -> true;
                case 1 -> false;
                default -> null;
            };
        } catch (SnapshotException ex) {
            return null;
        }
    }

    private RemoteTip queryRemoteTip(RunEntity run, RunRepositoryWorkspace repository, String ref, Path temporary) {
        try {
            CommandResult result = runGit(run, repository, temporary, "ls_remote", authenticated(run, repository, temporary,
                    List.of("git", "ls-remote", repository.repoUrl(), ref)),
                    Map.of("GIT_TERMINAL_PROMPT", "0"), true);
            if (result.exitCode() != 0) {
                return new RemoteTip(false, null);
            }
            for (String line : result.stdout().split("\\R")) {
                String[] fields = line.split("\\s+", 2);
                if (fields.length == 2 && ref.equals(fields[1].trim()) && isObjectId(fields[0])) {
                    return new RemoteTip(true, fields[0]);
                }
            }
            return new RemoteTip(true, null);
        } catch (SnapshotException ex) {
            return new RemoteTip(false, null);
        }
    }

    private List<String> authenticated(RunEntity run, RunRepositoryWorkspace repository, Path temporary,
                                       List<String> command) {
        String trustedUrl = TextUtil.trimToNull(repository.repoUrl());
        if (trustedUrl == null) {
            throw failure("FAILURE_SNAPSHOT_REMOTE_URL_UNVERIFIED");
        }
        CommandResult expanded = runGit(run, repository, temporary, "resolve_remote_url",
                List.of("git", "ls-remote", "--get-url", trustedUrl), Map.of(), false);
        if (expanded.exitCode() != 0 || expanded.stdout() == null || !trustedUrl.equals(expanded.stdout().strip())) {
            throw failure("FAILURE_SNAPSHOT_REMOTE_URL_REWRITTEN");
        }
        if (command.size() > 1 && "push".equals(command.get(1))) {
            CommandResult pushRewrites = runGit(run, repository, temporary, "inspect_push_rewrites",
                    List.of("git", "config", "--get-regexp", "^url\\..*\\.pushinsteadof$"), Map.of(), false);
            if (pushRewrites.exitCode() != 0 && pushRewrites.exitCode() != 1) {
                throw failure("FAILURE_SNAPSHOT_REMOTE_URL_UNVERIFIED");
            }
            if (pushRewrites.exitCode() == 0) {
                for (String line : pushRewrites.stdout().split("\\R")) {
                    int separator = line.indexOf(' ');
                    if (separator < 0 || trustedUrl.startsWith(line.substring(separator + 1).trim())) {
                        throw failure("FAILURE_SNAPSHOT_REMOTE_URL_REWRITTEN");
                    }
                }
            }
        }
        if (!scmGitAuthService.isHttpRepoUrl(repository.repoUrl())) {
            return command;
        }
        try {
            ScmProviderConfig provider = null;
            if (run.getProjectId() != null) {
                provider = projectRepository.findById(run.getProjectId())
                        .map(Project::getScmProviderId)
                        .map(scmProviderConfigReader::getRequired)
                        .orElse(null);
            }
            List<String> authenticated = new ArrayList<>(
                    scmGitAuthService.applyHttpAuth(command, repository.repoUrl(), provider));
            String globalKey = "http.extraHeader=";
            for (int i = 0; i < authenticated.size(); i++) {
                String argument = authenticated.get(i);
                if (argument.startsWith(globalKey)) {
                    authenticated.set(i, "http." + trustedUrl + ".extraHeader="
                            + argument.substring(globalKey.length()));
                    return List.copyOf(authenticated);
                }
            }
            throw failure("FAILURE_SNAPSHOT_AUTH_FAILED");
        } catch (RuntimeException ex) {
            throw failure("FAILURE_SNAPSHOT_AUTH_FAILED");
        }
    }

    private Map<String, String> commitEnvironment() {
        var runtime = gitIdentitySettings.runtimeGitIdentity();
        String name = runtime == null ? null : TextUtil.trimToNull(runtime.username());
        String email = runtime == null ? null : TextUtil.trimToNull(runtime.email());
        if (name == null || email == null) {
            throw failure("FAILURE_SNAPSHOT_IDENTITY_MISSING");
        }
        Map<String, String> environment = new HashMap<>();
        environment.put("GIT_AUTHOR_NAME", name);
        environment.put("GIT_AUTHOR_EMAIL", email);
        environment.put("GIT_COMMITTER_NAME", name);
        environment.put("GIT_COMMITTER_EMAIL", email);
        return environment;
    }

    private CommandResult runGit(RunEntity run, RunRepositoryWorkspace repository, Path temporary, String step,
                                 List<String> command, Map<String, String> environment, boolean remote) {
        Path stdout = temporary.resolve(step + "-" + System.nanoTime() + ".out");
        Path stderr = temporary.resolve(step + "-" + System.nanoTime() + ".err");
        try {
            return gitCommandRunner.runWorkspaceGitCommand(run.getId(), command, repository.root(),
                    runWorkspacePaths.resolveRunWorkspaceRoot(run), environment,
                    remote ? REMOTE_TIMEOUT_SECONDS : LOCAL_TIMEOUT_SECONDS, stdout, stderr);
        } catch (IOException ex) {
            String code = remote ? "FAILURE_SNAPSHOT_REMOTE_IO" : "FAILURE_SNAPSHOT_GIT_IO";
            throw new SnapshotException(code, code, ex);
        } catch (RuntimeException ex) {
            throw failure(remote ? "FAILURE_SNAPSHOT_REMOTE_FAILED" : "FAILURE_SNAPSHOT_GIT_FAILED");
        }
    }

    private String resolveRef(RunEntity run, RunRepositoryWorkspace repository, String ref, Path temporary) {
        CommandResult result = runGit(run, repository, temporary, "resolve_ref",
                List.of("git", "rev-parse", "--verify", ref), Map.of(), false);
        if (result.exitCode() != 0) {
            return null;
        }
        String sha = firstLine(result.stdout());
        if (!isObjectId(sha)) {
            throw failure("FAILURE_SNAPSHOT_REF_INVALID");
        }
        return sha;
    }

    private String requireObjectId(CommandResult result, String code) {
        String sha = firstLine(requireSuccess(result, code).stdout());
        if (!isObjectId(sha)) {
            throw failure(code);
        }
        return sha;
    }

    private CommandResult requireSuccess(CommandResult result, String code) {
        if (result.exitCode() != 0) {
            throw failure(code);
        }
        return result;
    }

    private void ensureSuccess(CommandResult result, String code) {
        requireSuccess(result, code);
    }

    private String firstLine(String output) {
        return output == null ? null : output.strip().split("\\R", 2)[0].toLowerCase(Locale.ROOT);
    }

    private boolean isObjectId(String value) {
        return value != null && OBJECT_ID.matcher(value).matches();
    }

    private String renderCommitMessage(RunEntity run, RunRepositoryWorkspace repository,
                                       UUID operationId, String sourceHead) {
        String template = projectPublicationTemplateService.resolveEffectiveTemplates(run.getProjectId())
                .failureSnapshotCommitMessageTemplate();
        Map<String, Object> runModel = new LinkedHashMap<>();
        runModel.put("id", run.getId().toString());
        runModel.put("flow", run.getFlowCanonicalName());
        runModel.put("target_branch", run.getTargetBranch());
        runModel.put("work_branch", run.getWorkBranch());
        runModel.put("feature_request", run.getFeatureRequest());
        runModel.put("created_by", run.getCreatedBy());
        Map<String, Object> model = Map.of(
                "run", runModel,
                "env", stepContextResolver.resolveEnvironment(run),
                "repository", Map.of("alias", repository.alias()),
                "snapshot", Map.of("operation_id", operationId.toString(),
                        "source_head", sourceHead == null ? "unborn" : sourceHead,
                        "node_id", run.getCurrentNodeId() == null ? "unknown" : run.getCurrentNodeId())
        );
        try {
            String message = templateRenderer.renderTemplate("failure_snapshot_commit_message", template, model)
                    .replace("\r\n", "\n");
            if (message.isBlank()) {
                throw failure("FAILURE_SNAPSHOT_TEMPLATE_EMPTY");
            }
            return message;
        } catch (InstructionTemplateRenderer.TemplateRenderException ex) {
            throw failure("FAILURE_SNAPSHOT_TEMPLATE_FAILED");
        }
    }

    private String withMetadataHeaders(RunEntity run, RunRepositoryWorkspace repository,
                                       UUID operationId, String sourceHead, String plainCommit, Path temporary) {
        String raw = requireSuccess(runGit(run, repository, temporary, "read_plain_commit",
                List.of("git", "cat-file", "-p", plainCommit), Map.of(), false),
                "FAILURE_SNAPSHOT_COMMIT_FAILED").stdout();
        int separator = raw == null ? -1 : raw.indexOf("\n\n");
        if (separator < 0) {
            throw failure("FAILURE_SNAPSHOT_COMMIT_FAILED");
        }
        String withHeaders = raw.substring(0, separator)
                + "\n" + RUN_HEADER + run.getId()
                + "\n" + OPERATION_HEADER + operationId
                + "\n" + SOURCE_HEAD_HEADER + (sourceHead == null ? "unborn" : sourceHead)
                + raw.substring(separator);
        Path objectFile = temporary.resolve("snapshot-commit-object");
        try {
            Files.writeString(objectFile, withHeaders, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw failure("FAILURE_SNAPSHOT_COMMIT_FAILED");
        }
        return requireObjectId(runGit(run, repository, temporary, "write_snapshot_commit",
                List.of("git", "hash-object", "-t", "commit", "-w", objectFile.toString()), Map.of(), false),
                "FAILURE_SNAPSHOT_COMMIT_FAILED");
    }

    private String operationRef(UUID operationId) {
        return "refs/hgdlc/failure-snapshots/" + operationId;
    }

    private String localSnapshotRef(RunEntity run, String branch) {
        // Keep private refs flat so a rejected "topic/sub" cannot block later updates to "topic".
        return branch.equals(FailureSnapshotStates.defaultBranch(run.getId()))
                ? failureRef(run) : "refs/hgdlc/failure-branches/" + ChecksumUtil.sha256(branch);
    }

    private String failureRef(RunEntity run) {
        return "refs/heads/" + FailureSnapshotStates.defaultBranch(run.getId());
    }

    private void validate(RunEntity run, RunRepositoryWorkspace repository, UUID operationId) {
        if (run == null || run.getId() == null || repository == null || operationId == null
                || !run.getId().equals(repository.runId())) {
            throw failure("FAILURE_SNAPSHOT_INVALID_INPUT");
        }
    }

    private void validateCheckoutRoot(RunEntity run, RunRepositoryWorkspace repository, Path temporary) {
        if (!Files.isDirectory(repository.root())) {
            throw failure("FAILURE_SNAPSHOT_CHECKOUT_INVALID");
        }
        CommandResult inside = runGit(run, repository, temporary, "verify_inside_worktree",
                List.of("git", "rev-parse", "--is-inside-work-tree"), Map.of(), false);
        CommandResult topLevel = runGit(run, repository, temporary, "verify_checkout_root",
                List.of("git", "rev-parse", "--show-toplevel"), Map.of(), false);
        if (inside.exitCode() != 0 || inside.stdout() == null || !"true".equals(inside.stdout().strip())
                || topLevel.exitCode() != 0 || topLevel.stdout() == null) {
            throw failure("FAILURE_SNAPSHOT_CHECKOUT_INVALID");
        }
        try {
            if (!repository.root().toRealPath().equals(Path.of(topLevel.stdout().strip()).toRealPath())) {
                throw failure("FAILURE_SNAPSHOT_CHECKOUT_INVALID");
            }
        } catch (IOException | RuntimeException ex) {
            throw failure("FAILURE_SNAPSHOT_CHECKOUT_INVALID");
        }
    }

    private Path snapshotDirectory(RunEntity run) {
        try {
            return runWorkspacePaths.createGitScratch(run, "hgsdlc-failure-snapshot-");
        } catch (IOException ex) {
            throw failure("FAILURE_SNAPSHOT_TEMP_FAILED");
        }
    }

    // Branch validation has no checkout and runs Git in this directory as its own sandbox.
    private Path branchValidationDirectory() {
        try {
            return Files.createTempDirectory("hgsdlc-failure-snapshot-");
        } catch (IOException ex) {
            throw failure("FAILURE_SNAPSHOT_TEMP_FAILED");
        }
    }

    private void deleteTemporaryDirectory(Path temporary) {
        try (var paths = Files.walk(temporary)) {
            paths.sorted((left, right) -> right.compareTo(left)).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // A stale temporary log or index must not alter a completed Git result.
                }
            });
        } catch (IOException ignored) {
            // Cleanup must not hide the original Git result.
        }
    }

    private SnapshotException failure(String code) {
        return new SnapshotException(code, code);
    }

    private record RemoteTip(boolean verified, String sha) {
    }

    private record SnapshotMetadata(UUID operationId, String sourceHead) {
    }
}
