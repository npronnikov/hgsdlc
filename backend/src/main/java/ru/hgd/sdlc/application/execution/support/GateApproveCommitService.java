package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.FileSystemUtils;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.config.GitOperationProperties;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.GateStatus;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.GateCommitIdentityMode;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BooleanSupplier;

@Service
public class GateApproveCommitService {
    public static final String REVIEW_HEAD_SHAS = "review_head_shas";
    public static final String REVIEW_TREE_SHAS = "review_tree_shas";
    private static final int MAX_GATE_COMMENT_LENGTH = 400;
    private static final String APPROVAL_OPERATION_TRAILER = "HGSDLC-Approval-Operation";
    private static final String APPROVAL_IDENTITY_MODE_TRAILER = "HGSDLC-Approval-Identity-Mode";

    private final RunGitCommandRunner gitCommandRunner;
    private final RunWorkspacePaths runWorkspacePaths;
    private final SettingsService settingsService;
    private final GitOperationProperties gitOperationProperties;
    private final ProjectPublicationTemplateService projectPublicationTemplateService;
    private final StepContextResolver stepContextResolver;
    private final ObjectMapper objectMapper;
    private final InstructionTemplateRenderer templateRenderer;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;

    @Autowired
    public GateApproveCommitService(
            RunGitCommandRunner gitCommandRunner,
            RunWorkspacePaths runWorkspacePaths,
            SettingsService settingsService,
            GitOperationProperties gitOperationProperties,
            ProjectPublicationTemplateService projectPublicationTemplateService,
            StepContextResolver stepContextResolver,
            ObjectMapper objectMapper,
            InstructionTemplateRenderer templateRenderer,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService
    ) {
        this.gitCommandRunner = gitCommandRunner;
        this.runWorkspacePaths = runWorkspacePaths;
        this.settingsService = settingsService;
        this.gitOperationProperties = gitOperationProperties;
        this.projectPublicationTemplateService = projectPublicationTemplateService;
        this.stepContextResolver = stepContextResolver;
        this.objectMapper = objectMapper;
        this.templateRenderer = templateRenderer;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
    }

    String commitApprove(RunEntity run, GateInstanceEntity gate, String comment, String approverUsername) {
        GateCommitIdentityResolver.requireSafeApproverUsername(approverUsername);
        return commitApprove(run, gate, comment, approverUsername, technicalIdentityFromSettings());
    }

    public String commitApprove(RunEntity run, GateInstanceEntity gate, String comment, String approverUsername,
            GateCommitIdentityResolver.ApprovalIdentity approvalIdentity) {
        GateCommitIdentityResolver.requireSafeApproverUsername(approverUsername);
        Objects.requireNonNull(approvalIdentity, "Approval Git identity is required");
        Path operationRoot = operationRoot(run, gate);
        Path workingDirectory = runWorkspacePaths.resolveProjectRoot(run);

        String normalizedComment = normalizeGateComment(comment);
        String operationMarker = approvalOperationMarker(run, gate);
        Optional<String> reusableSha = reusableApprovalHead(
                run.getId(),
                workingDirectory,
                operationRoot,
                operationMarker,
                null,
                gitStatusCommand(run, workingDirectory)
        );
        if (reusableSha.isPresent()) {
            return reusableSha.get();
        }

        if (approvalIdentity.mode() == GateCommitIdentityMode.TECHNICAL) {
            ensureGitIdentity(run.getId(), workingDirectory, operationRoot, approvalIdentity);
        }

        ensureSuccess("git add -A", runGit(
                run.getId(),
                gitAddAllCommand(run, workingDirectory),
                workingDirectory,
                operationRoot,
                "approve_add"
        ));

        String message = buildApproveCommitMessage(run, gate, normalizedComment, approverUsername,
                operationMarker, approvalIdentity.mode());
        CommandResult commitResult = runGitWithEnvironment(
                run.getId(),
                List.of("git", "commit", "--allow-empty", "-m", message),
                workingDirectory,
                operationRoot,
                "approve_commit",
                commitEnvironment(approvalIdentity)
        );
        ensureSuccess("git commit", commitResult);

        CommandResult shaResult = runGit(
                run.getId(),
                List.of("git", "rev-parse", "--verify", "HEAD"),
                workingDirectory,
                operationRoot,
                "approve_rev_parse"
        );
        ensureSuccess("git rev-parse", shaResult);
        String commitSha = TextUtil.trimToNull(shaResult.stdout());
        if (commitSha == null) {
            throw new ValidationException("Failed to resolve approve commit sha");
        }
        return commitSha.split("\\R", 2)[0].trim();
    }

    List<RepositoryCommitResult> commitApproveRepositories(
            RunEntity run,
            GateInstanceEntity gate,
            String comment,
            String approverUsername
    ) {
        GateCommitIdentityResolver.requireSafeApproverUsername(approverUsername);
        return commitApproveRepositories(run, gate, comment, approverUsername, technicalIdentityFromSettings());
    }

    public List<RepositoryCommitResult> commitApproveRepositories(
            RunEntity run,
            GateInstanceEntity gate,
            String comment,
            String approverUsername,
            GateCommitIdentityResolver.ApprovalIdentity approvalIdentity
    ) {
        return commitApproveRepositories(run, gate, comment, approverUsername, approvalIdentity, null);
    }

    public Map<String, String> captureReviewTreeShas(RunEntity run, Map<String, String> reviewHeads) {
        var trees = new LinkedHashMap<String, String>();
        for (var repository : runRepositoryWorkspaceService.repositoriesForRun(run)) {
            String head = reviewHeads.get(repository.alias());
            if (head == null) {
                throw new ConflictException("The review HEAD is missing for " + repository.alias());
            }
            trees.put(repository.alias(), readWorktreeSha(run, repository.root(), head));
        }
        return trees;
    }

    public List<RepositoryCommitResult> commitApproveRepositories(
            RunEntity run,
            GateInstanceEntity gate,
            String comment,
            String approverUsername,
            GateCommitIdentityResolver.ApprovalIdentity approvalIdentity,
            AcceptedReview review
    ) {
        GateCommitIdentityResolver.requireSafeApproverUsername(approverUsername);
        Objects.requireNonNull(approvalIdentity, "Approval Git identity is required");
        String normalizedComment = normalizeGateComment(comment);
        String operationMarker = approvalOperationMarker(run, gate);
        List<RepositoryCommitResult> results = new ArrayList<>();
        List<RepositoryInspection> inspections = new ArrayList<>();
        Path operationRoot = operationRoot(run, gate);
        List<RunRepositoryWorkspace> repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
        for (RunRepositoryWorkspace repository : repositories) {
            requireCurrent(review);
            Path repositoryOperationRoot = operationRoot.resolve(repository.alias());
            Path workingDirectory = repository.root();
            CommandResult statusResult = runGit(
                    run.getId(),
                    gitStatusCommand(run, workingDirectory),
                    workingDirectory,
                    repositoryOperationRoot,
                    "approve_inspect_status"
            );
            ensureSuccess("git status", statusResult);
            String status = TextUtil.trimToNull(statusResult.stdout());
            String acceptedHead = review == null ? null : review.heads().get(repository.alias());
            Optional<String> reusableSha = status == null
                    ? reusableApprovalHeadAfterCleanStatus(
                            run.getId(),
                            workingDirectory,
                            repositoryOperationRoot,
                            operationMarker,
                            acceptedHead,
                            "approve_inspect"
                    )
                    : Optional.empty();
            String acceptedTree = review == null ? null : review.trees().get(repository.alias());
            if (review != null) {
                requireCurrent(review);
                verifyAcceptedTree(run, repository, repositoryOperationRoot, acceptedHead, acceptedTree, reusableSha);
            }
            CommitIdentity reusableIdentity = reusableSha.isPresent()
                    ? readCommitIdentity(run.getId(), workingDirectory, repositoryOperationRoot)
                    : null;
            String reusableMessage = reusableSha.isPresent()
                    ? readCommitMessage(run.getId(), workingDirectory, repositoryOperationRoot)
                    : null;
            inspections.add(new RepositoryInspection(repository, repositoryOperationRoot, status == null,
                    reusableSha, reusableIdentity, reusableMessage, acceptedTree));
        }

        CommitIdentity effectiveFields = null;
        String reusableMessage = null;
        for (RepositoryInspection inspection : inspections) {
            if (inspection.reusableIdentity() == null) {
                continue;
            }
            if (effectiveFields != null && !effectiveFields.equals(inspection.reusableIdentity())) {
                throw new ValidationException("Reusable approval commits have conflicting Git identities");
            }
            if (reusableMessage != null && !reusableMessage.equals(inspection.reusableMessage())) {
                throw new ValidationException("Reusable approval commits have conflicting messages");
            }
            effectiveFields = inspection.reusableIdentity();
            reusableMessage = inspection.reusableMessage();
        }
        GateCommitIdentityResolver.ApprovalIdentity effectiveIdentity = effectiveFields == null
                ? approvalIdentity
                : effectiveFields.toApprovalIdentity();
        String message = reusableMessage == null
                ? buildApproveCommitMessage(run, gate, normalizedComment, approverUsername,
                        operationMarker, effectiveIdentity.mode())
                : reusableMessage;
        for (RepositoryInspection inspection : inspections) {
            requireCurrent(review);
            if (inspection.reusableSha().isPresent()) {
                results.add(new RepositoryCommitResult(inspection.repository().alias(), "reused",
                        inspection.reusableSha().get()));
                continue;
            }
            if (effectiveIdentity.mode() == GateCommitIdentityMode.TECHNICAL) {
                ensureGitIdentity(run.getId(), inspection.repository().root(), inspection.operationRoot(),
                        effectiveIdentity);
            }
            results.add(commitRepository(run, inspection.repository(), inspection.operationRoot(), message,
                    inspection.clean(), effectiveIdentity, inspection.acceptedTree()));
        }
        return results;
    }

    private void requireCurrent(AcceptedReview review) {
        if (review != null && !review.current().getAsBoolean()) {
            throw new ConflictException("Approval is no longer current");
        }
    }

    private void verifyAcceptedTree(RunEntity run, RunRepositoryWorkspace repository, Path operationRoot,
            String acceptedHead, String acceptedTree, Optional<String> reusableSha) {
        if (acceptedHead == null || acceptedTree == null) {
            throw new ChangedReviewSnapshot(repository.alias());
        }
        Path root = repository.root();
        if (reusableSha.isPresent()) {
            var actual = runGit(run.getId(), List.of("git", "rev-parse", "--verify", reusableSha.get() + "^{tree}"),
                    root, operationRoot, "approve_reuse_tree");
            if (actual.exitCode() == 0 && acceptedTree.equals(firstLine(actual.stdout()))) return;
        } else {
            var head = runGit(run.getId(), List.of("git", "rev-parse", "--verify", "HEAD"), root, operationRoot,
                    "approve_review_head");
            if (head.exitCode() == 0 && acceptedHead.equals(firstLine(head.stdout()))
                    && acceptedTree.equals(readWorktreeSha(run, root, acceptedHead))) return;
        }
        throw new ChangedReviewSnapshot(repository.alias());
    }

    private String readWorktreeSha(RunEntity run, Path root, String head) {
        try {
            Path temporary = Files.createTempDirectory("hgsdlc-gate-review-");
            try {
                var environment = Map.of("GIT_INDEX_FILE", temporary.resolve("review.index").toString());
                ensureSuccess("git read-tree", runGitWithEnvironment(run.getId(), List.of("git", "read-tree", head),
                        root, temporary, "review_read_tree", environment));
                ensureSuccess("git add -A", runGitWithEnvironment(run.getId(), gitAddAllCommand(run, root),
                        root, temporary, "review_add", environment));
                var tree = runGitWithEnvironment(run.getId(), List.of("git", "write-tree"), root, temporary,
                        "review_write_tree", environment);
                ensureSuccess("git write-tree", tree);
                return firstLine(tree.stdout());
            } finally {
                FileSystemUtils.deleteRecursively(temporary);
            }
        } catch (IOException ex) {
            throw new ValidationException("Could not capture the approval tree");
        }
    }

    public Optional<String> reusableApprovalHeadOnBase(
            RunEntity run,
            GateInstanceEntity gate,
            RunRepositoryWorkspace repository,
            String baseCommitSha
    ) {
        String normalizedBaseSha = TextUtil.trimToNull(baseCommitSha);
        if (normalizedBaseSha == null) {
            return Optional.empty();
        }
        Path repositoryOperationRoot = operationRoot(run, gate).resolve(repository.alias());
        return reusableApprovalHead(
                run.getId(),
                repository.root(),
                repositoryOperationRoot,
                approvalOperationMarker(run, gate),
                normalizedBaseSha,
                gitStatusCommand(run, repository.root())
        );
    }

    private RepositoryCommitResult commitRepository(
            RunEntity run,
            RunRepositoryWorkspace repository,
            Path repositoryOperationRoot,
            String message,
            boolean allowEmpty,
            GateCommitIdentityResolver.ApprovalIdentity approvalIdentity,
            String acceptedTree
    ) {
        Path workingDirectory = repository.root();
        ensureSuccess("git add -A", runGit(
                run.getId(),
                gitAddAllCommand(run, workingDirectory),
                workingDirectory,
                repositoryOperationRoot,
                "approve_add"
        ));
        if (acceptedTree != null) {
            var staged = runGit(run.getId(), List.of("git", "write-tree"), workingDirectory,
                    repositoryOperationRoot, "approve_staged_tree");
            ensureSuccess("git write-tree", staged);
            if (!acceptedTree.equals(firstLine(staged.stdout()))) {
                throw new ConflictException("The staged tree changed after checking the accepted approval");
            }
        }
        ensureSuccess("git commit", runGitWithEnvironment(
                run.getId(),
                List.of("git", "commit", "--allow-empty", "-m", message),
                workingDirectory,
                repositoryOperationRoot,
                "approve_commit",
                commitEnvironment(approvalIdentity)
        ));
        CommandResult shaResult = runGit(
                run.getId(),
                List.of("git", "rev-parse", "--verify", "HEAD"),
                workingDirectory,
                repositoryOperationRoot,
                "approve_rev_parse"
        );
        ensureSuccess("git rev-parse", shaResult);
        String commitSha = TextUtil.trimToNull(shaResult.stdout());
        if (commitSha == null) {
            throw new ValidationException("Failed to resolve approve commit sha");
        }
        return new RepositoryCommitResult(
                repository.alias(),
                allowEmpty ? "committed_empty" : "committed",
                commitSha.split("\\R", 2)[0].trim()
        );
    }

    private Path operationRoot(RunEntity run, GateInstanceEntity gate) {
        if (gate.getId() == null) {
            throw new ValidationException("Gate id is required for approval commit");
        }
        return runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("gate-approve")
                .resolve(gate.getId().toString());
    }

    private String approvalOperationMarker(RunEntity run, GateInstanceEntity gate) {
        if (run.getId() == null || gate.getId() == null) {
            throw new ValidationException("Run and gate ids are required for approval commit");
        }
        if (gate.getRunId() == null || !run.getId().equals(gate.getRunId())) {
            throw new ValidationException("Gate does not belong to approval run");
        }
        String sessionComponent = "direct";
        if (gate.getStatus() == GateStatus.TAKEOVER_IN_PROGRESS) {
            Object rawSessionId = parseGatePayload(gate).get("takeover_session_id");
            String sessionId = rawSessionId == null
                    ? null
                    : TextUtil.trimToNull(String.valueOf(rawSessionId));
            if (sessionId == null) {
                throw new ValidationException("Gate takeover session id is required for approval commit");
            }
            try {
                sessionComponent = UUID.fromString(sessionId).toString();
                if (!sessionComponent.equalsIgnoreCase(sessionId)) {
                    throw new IllegalArgumentException("Non-canonical UUID");
                }
            } catch (IllegalArgumentException ex) {
                throw new ValidationException("Gate takeover session id is invalid");
            }
        }
        return run.getId().toString() + ":" + gate.getId() + ":" + sessionComponent;
    }

    private Map<String, Object> parseGatePayload(GateInstanceEntity gate) {
        String payloadJson = TextUtil.trimToNull(gate.getPayloadJson());
        if (payloadJson == null) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(
                    payloadJson,
                    objectMapper.getTypeFactory().constructMapType(Map.class, String.class, Object.class)
            );
        } catch (Exception ex) {
            throw new ValidationException("Failed to parse gate approval payload: " + ex.getMessage());
        }
    }

    private Optional<String> reusableApprovalHead(
            UUID runId,
            Path workingDirectory,
            Path operationRoot,
            String operationMarker,
            String requiredBaseSha,
            List<String> statusCommand
    ) {
        CommandResult statusResult = runGit(
                runId,
                statusCommand,
                workingDirectory,
                operationRoot,
                "approve_reuse_status"
        );
        ensureSuccess("git status", statusResult);
        if (TextUtil.trimToNull(statusResult.stdout()) != null) {
            return Optional.empty();
        }
        return reusableApprovalHeadAfterCleanStatus(runId, workingDirectory, operationRoot, operationMarker,
                requiredBaseSha, "approve_reuse");
    }

    private Optional<String> reusableApprovalHeadAfterCleanStatus(
            UUID runId,
            Path workingDirectory,
            Path operationRoot,
            String operationMarker,
            String requiredBaseSha,
            String operationPrefix
    ) {
        CommandResult headResult = runGit(
                runId,
                List.of("git", "rev-parse", "--verify", "HEAD"),
                workingDirectory,
                operationRoot,
                operationPrefix + "_head"
        );
        if (headResult.exitCode() != 0) {
            return Optional.empty();
        }
        String headSha = firstLine(headResult.stdout());
        if (headSha == null) {
            return Optional.empty();
        }
        CommandResult messageResult = runGit(
                runId,
                List.of(
                        "git",
                        "show",
                        "-s",
                        "--format=%(trailers:key=" + APPROVAL_OPERATION_TRAILER + ",valueonly)",
                        "HEAD"
                ),
                workingDirectory,
                operationRoot,
                operationPrefix + "_message"
        );
        if (messageResult.exitCode() != 0) {
            return Optional.empty();
        }
        boolean exactMarker = messageResult.stdout().lines().anyMatch(operationMarker::equals);
        if (!exactMarker) {
            return Optional.empty();
        }
        if (requiredBaseSha != null && !headSha.equalsIgnoreCase(requiredBaseSha)) {
            CommandResult parentResult = runGit(
                    runId,
                    List.of("git", "rev-parse", "--verify", "HEAD^"),
                    workingDirectory,
                    operationRoot,
                    operationPrefix + "_parent"
            );
            if (parentResult.exitCode() != 0
                    || !requiredBaseSha.equalsIgnoreCase(firstLine(parentResult.stdout()))) {
                return Optional.empty();
            }
        }
        return Optional.of(headSha);
    }

    private CommitIdentity readCommitIdentity(UUID runId, Path workingDirectory, Path operationRoot) {
        CommandResult result = runGit(runId,
                List.of("git", "show", "-s", "--format=%an%x00%ae%x00%cn%x00%ce%x00", "HEAD"),
                workingDirectory, operationRoot, "approve_inspect_identity");
        ensureSuccess("git show approval identity", result);
        String[] fields = result.stdout().split("\\u0000", -1);
        if (fields.length != 5 || !fields[4].isBlank()) {
            throw new ValidationException("Failed to read reusable approval Git identity");
        }
        CommandResult modeResult = runGit(runId,
                List.of("git", "show", "-s",
                        "--format=%(trailers:key=" + APPROVAL_IDENTITY_MODE_TRAILER + ",valueonly)", "HEAD"),
                workingDirectory, operationRoot, "approve_inspect_identity_mode");
        ensureSuccess("git show approval identity mode", modeResult);
        List<String> modeValues = modeResult.stdout().lines().map(String::trim).filter(value -> !value.isEmpty()).toList();
        GateCommitIdentityMode mode;
        if (modeValues.isEmpty()) {
            mode = GateCommitIdentityMode.TECHNICAL;
        } else if (modeValues.size() == 1) {
            mode = switch (modeValues.getFirst()) {
                case "technical" -> GateCommitIdentityMode.TECHNICAL;
                case "platform_user" -> GateCommitIdentityMode.PLATFORM_USER;
                default -> throw new ValidationException("Reusable approval Git identity mode is invalid");
            };
        } else {
            throw new ValidationException("Reusable approval Git identity mode is invalid");
        }
        return new CommitIdentity(fields[0], fields[1], fields[2], fields[3], mode);
    }

    private String readCommitMessage(UUID runId, Path workingDirectory, Path operationRoot) {
        CommandResult result = runGit(runId, List.of("git", "show", "-s", "--format=%B", "HEAD"),
                workingDirectory, operationRoot, "approve_inspect_message");
        ensureSuccess("git show approval message", result);
        String message = result.stdout();
        if (message == null || message.isEmpty()) {
            throw new ValidationException("Failed to read reusable approval message");
        }
        // Git pretty format adds one newline after the raw commit body.
        return message.endsWith("\n") ? message.substring(0, message.length() - 1) : message;
    }

    private GateCommitIdentityResolver.ApprovalIdentity technicalIdentityFromSettings() {
        SettingsService.RuntimeSettings runtime = settingsService.getRuntimeSettings();
        String name = runtime == null ? null : TextUtil.trimToNull(runtime.localGitUsername());
        String email = runtime == null ? null : TextUtil.trimToNull(runtime.localGitEmail());
        if (name == null || email == null) {
            throw new ValidationException("Runtime local git identity is empty");
        }
        return new GateCommitIdentityResolver.ApprovalIdentity(name, email, name, email,
                GateCommitIdentityMode.TECHNICAL);
    }

    private Map<String, String> commitEnvironment(GateCommitIdentityResolver.ApprovalIdentity identity) {
        return Map.of("GIT_AUTHOR_NAME", identity.authorName(),
                "GIT_AUTHOR_EMAIL", identity.authorEmail(),
                "GIT_COMMITTER_NAME", identity.committerName(),
                "GIT_COMMITTER_EMAIL", identity.committerEmail());
    }

    private record RepositoryInspection(RunRepositoryWorkspace repository, Path operationRoot, boolean clean,
            Optional<String> reusableSha, CommitIdentity reusableIdentity, String reusableMessage, String acceptedTree) {
    }

    public record AcceptedReview(Map<String, String> heads, Map<String, String> trees, BooleanSupplier current) {}

    public static final class ChangedReviewSnapshot extends ConflictException {
        public ChangedReviewSnapshot(String alias) {
            super("The accepted approval snapshot changed for " + alias);
        }
    }

    private record CommitIdentity(String authorName, String authorEmail, String committerName, String committerEmail,
            GateCommitIdentityMode mode) {
        private GateCommitIdentityResolver.ApprovalIdentity toApprovalIdentity() {
            return new GateCommitIdentityResolver.ApprovalIdentity(authorName, authorEmail,
                    committerName, committerEmail, mode);
        }
    }

    private String firstLine(String value) {
        String normalized = TextUtil.trimToNull(value);
        return normalized == null ? null : normalized.split("\\R", 2)[0].trim();
    }

    private List<String> gitAddAllCommand(RunEntity run, Path workingDirectory) {
        if (workingDirectory.equals(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            return List.of("git", "add", "-A", "--", ".", ":(top,exclude).hgsdlc/**");
        }
        return List.of("git", "add", "-A", "--", ".");
    }

    private List<String> gitStatusCommand(RunEntity run, Path workingDirectory) {
        if (workingDirectory.equals(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            return List.of("git", "status", "--porcelain", "--", ".", ":(top,exclude).hgsdlc/**");
        }
        return List.of("git", "status", "--porcelain");
    }

    private void ensureGitIdentity(UUID runId, Path workingDirectory, Path operationRoot,
            GateCommitIdentityResolver.ApprovalIdentity approvalIdentity) {
        ensureSuccess("git config user.name", runGit(
                runId,
                List.of("git", "config", "user.name", approvalIdentity.committerName()),
                workingDirectory,
                operationRoot,
                "approve_config_user_name"
        ));
        ensureSuccess("git config user.email", runGit(
                runId,
                List.of("git", "config", "user.email", approvalIdentity.committerEmail()),
                workingDirectory,
                operationRoot,
                "approve_config_user_email"
        ));
    }

    private CommandResult runGit(
            UUID runId,
            List<String> command,
            Path workingDirectory,
            Path operationRoot,
            String operationName
    ) {
        Path stdoutPath = operationRoot.resolve(operationName + ".stdout.log");
        Path stderrPath = operationRoot.resolve(operationName + ".stderr.log");
        try {
            return gitCommandRunner.runGitCommand(runId, command, workingDirectory, stdoutPath, stderrPath);
        } catch (IOException ex) {
            throw new ValidationException("Approve git command failed: " + operationName);
        }
    }

    private CommandResult runGitWithEnvironment(
            UUID runId,
            List<String> command,
            Path workingDirectory,
            Path operationRoot,
            String operationName,
            Map<String, String> environment
    ) {
        Path stdoutPath = operationRoot.resolve(operationName + ".stdout.log");
        Path stderrPath = operationRoot.resolve(operationName + ".stderr.log");
        try {
            return gitCommandRunner.runGitCommand(runId, command, workingDirectory, environment,
                    gitOperationProperties.getTimeoutSeconds(), stdoutPath, stderrPath);
        } catch (IOException ex) {
            throw new ValidationException("Approve git command failed: " + operationName);
        }
    }

    private void ensureSuccess(String operation, CommandResult result) {
        if (result.exitCode() == 0) {
            return;
        }
        String errorMessage = TextUtil.trimToNull(result.stderr());
        if (errorMessage == null) {
            errorMessage = TextUtil.trimToNull(result.stdout());
        }
        throw new ValidationException(
                operation + " failed: "
                        + TextUtil.truncate(errorMessage, 1000)
        );
    }

    private String buildApproveCommitMessage(
            RunEntity run,
            GateInstanceEntity gate,
            String normalizedComment,
            String approverUsername,
            String operationMarker,
            GateCommitIdentityMode identityMode
    ) {
        String template = projectPublicationTemplateService
                .resolveEffectiveTemplates(run.getProjectId())
                .humanApprovalCommitMessageTemplate();
        try {
            String rendered = templateRenderer.renderTemplate(
                    "human_approval_commit_message",
                    template,
                    approvalTemplateModel(run, gate, normalizedComment, approverUsername)
            ).replace("\r\n", "\n").trim();
            if (rendered.isBlank()) {
                throw new ValidationException("Human approval commit message template rendered an empty message");
            }
            return rendered + "\n\n" + APPROVAL_OPERATION_TRAILER + ": " + operationMarker
                    + "\n" + APPROVAL_IDENTITY_MODE_TRAILER + ": "
                    + identityMode.name().toLowerCase(Locale.ROOT);
        } catch (InstructionTemplateRenderer.TemplateRenderException ex) {
            throw new ValidationException("Human approval commit message template failed: " + ex.getMessage());
        }
    }

    private Map<String, Object> approvalTemplateModel(
            RunEntity run,
            GateInstanceEntity gate,
            String normalizedComment,
            String approverUsername
    ) {
        Map<String, Object> model = new LinkedHashMap<>(stepContextResolver.resolve(run, parseFlowSnapshot(run)));
        Map<String, Object> runModel = new LinkedHashMap<>(asMap(model.get("run")));
        runModel.put("work_branch", run.getWorkBranch());
        model.put("run", runModel);
        Map<String, Object> gateModel = new LinkedHashMap<>();
        gateModel.put("id", gate.getId() == null ? null : gate.getId().toString());
        gateModel.put("node_id", gate.getNodeId());
        gateModel.put("kind", gate.getGateKind() == null ? null : gate.getGateKind().name().toLowerCase(Locale.ROOT));
        gateModel.put("status", gate.getStatus() == null ? null : gate.getStatus().name().toLowerCase(Locale.ROOT));
        if (normalizedComment != null) {
            gateModel.put("comment", normalizedComment);
        }
        model.put("gate", gateModel);
        String normalizedApproverUsername = TextUtil.trimToNull(approverUsername);
        model.put("approver", normalizedApproverUsername == null ? Map.of() : Map.of("username", normalizedApproverUsername));
        if (normalizedComment != null) {
            model.put("comment", normalizedComment);
        }
        return model;
    }

    private FlowModel parseFlowSnapshot(RunEntity run) {
        String snapshot = TextUtil.trimToNull(run.getFlowSnapshotJson());
        if (snapshot == null) {
            return FlowModel.builder().build();
        }
        try {
            return objectMapper.readValue(snapshot, FlowModel.class);
        } catch (Exception ex) {
            throw new ValidationException("Failed to parse flow snapshot: " + ex.getMessage());
        }
    }

    private Map<String, Object> asMap(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    result.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            return result;
        }
        return Map.of();
    }

    private String normalizeGateComment(String comment) {
        String trimmed = TextUtil.trimToNull(comment);
        if (trimmed == null) {
            return null;
        }
        String normalized = trimmed.replace("\r\n", "\n").replace('\r', '\n');
        normalized = TextUtil.truncate(normalized, MAX_GATE_COMMENT_LENGTH);
        return TextUtil.trimToNull(normalized);
    }

    public record RepositoryCommitResult(
            String alias,
            String status,
            String commitSha
    ) {
    }
}
