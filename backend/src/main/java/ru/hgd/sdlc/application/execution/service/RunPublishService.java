package ru.hgd.sdlc.application.execution.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import ru.hgd.sdlc.application.execution.port.out.ExecutionRunRepository;
import ru.hgd.sdlc.application.execution.PublishPipelineTxService;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.support.RunWorkspacePaths;
import ru.hgd.sdlc.application.execution.support.AgentWorkspaceQuarantineService;
import ru.hgd.sdlc.application.execution.support.RunBranchSyncService;
import ru.hgd.sdlc.application.execution.support.RunPublishNaming;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.ProcessExecutionPort;
import ru.hgd.sdlc.application.publication.port.out.PrResult;
import ru.hgd.sdlc.application.publication.port.out.ScmPrService;
import ru.hgd.sdlc.application.publication.port.out.ScmProviderRegistry;
import ru.hgd.sdlc.domain.execution.*;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Service
public class RunPublishService {
    private static final Logger log = LoggerFactory.getLogger(RunPublishService.class);
    private static final String DEFAULT_PUSH_USER = "x-access-token";
    private static final String RUN_ID_TOKEN = "{{RUN_ID}}";
    private static final String FLOW_CANONICAL_NAME_TOKEN = "{{FLOW_CANONICAL_NAME}}";
    private static final String WORK_BRANCH_TOKEN = "{{WORK_BRANCH}}";
    private static final String TARGET_BRANCH_TOKEN = "{{TARGET_BRANCH}}";
    private static final String INITIAL_USER_REQUEST_TOKEN = "{{INITIAL_USER_REQUEST}}";
    private static final String TASK_LABEL_TOKEN = "{{TASK_LABEL}}";

    private final ExecutionRunRepository runRepository;
    private final ProjectRepository projectRepository;
    private final PublishPipelineTxService publishPipelineTxService;
    private final ProcessExecutionPort processExecutionPort;
    private final SettingsService settingsService;
    private final TaskExecutor taskExecutor;
    private final ScmProviderRegistry scmProviderRegistry;
    private final ScmPrService scmPrService;
    private final RunWorkspacePaths runWorkspacePaths;
    private final AgentWorkspaceQuarantineService agentWorkspaceQuarantineService;
    private final RunBranchSyncService runBranchSyncService;
    private final String publishCommitMessageTemplate;
    private final String publishPrBodyTemplate;
    private final ConcurrentMap<UUID, Object> publishLocks = new ConcurrentHashMap<>();

    public RunPublishService(
            ExecutionRunRepository runRepository,
            ProjectRepository projectRepository,
            PublishPipelineTxService publishPipelineTxService,
            ProcessExecutionPort processExecutionPort,
            SettingsService settingsService,
            TaskExecutor taskExecutor,
            ScmProviderRegistry scmProviderRegistry,
            ScmPrService scmPrService,
            RunWorkspacePaths runWorkspacePaths,
            AgentWorkspaceQuarantineService agentWorkspaceQuarantineService,
            RunBranchSyncService runBranchSyncService,
            @Value("classpath:runtime/publish-commit-message-template.txt") Resource publishCommitMessageTemplateResource,
            @Value("classpath:runtime/publish-pr-body-template.md") Resource publishPrBodyTemplateResource
    ) {
        this.runRepository = runRepository;
        this.projectRepository = projectRepository;
        this.publishPipelineTxService = publishPipelineTxService;
        this.processExecutionPort = processExecutionPort;
        this.settingsService = settingsService;
        this.taskExecutor = taskExecutor;
        this.scmProviderRegistry = scmProviderRegistry;
        this.scmPrService = scmPrService;
        this.runWorkspacePaths = runWorkspacePaths;
        this.agentWorkspaceQuarantineService = agentWorkspaceQuarantineService;
        this.runBranchSyncService = runBranchSyncService;
        this.publishCommitMessageTemplate = readTemplate(
                publishCommitMessageTemplateResource,
                "Failed to load runtime publish commit message template"
        );
        this.publishPrBodyTemplate = readTemplate(
                publishPrBodyTemplateResource,
                "Failed to load runtime publish PR body template"
        );
    }

    public void dispatchPublish(UUID runId) {
        taskExecutor.execute(() -> publishRun(runId));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity retryPublish(UUID runId, String actorId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() == RunStatus.COMPLETED) {
            return run;
        }
        if (run.getStatus() != RunStatus.PUBLISH_FAILED && run.getStatus() != RunStatus.WAITING_PUBLISH) {
            throw new ConflictException("Retry publish is allowed only for PUBLISH_FAILED or WAITING_PUBLISH runs");
        }
        publishPipelineTxService.resetPublishForRetry(runId, actorId);
        dispatchPublish(runId);
        return getRun(runId);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RunEntity markInterruptedPublishFailed(UUID runId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() != RunStatus.WAITING_PUBLISH) {
            return run;
        }
        publishPipelineTxService.markPublishFailed(
                runId,
                "publish",
                "PUBLISH_INTERRUPTED",
                "Publish interrupted by backend restart reconciliation; retry publish manually"
        );
        return getRun(runId);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void publishRun(UUID runId) {
        Object lock = publishLocks.computeIfAbsent(runId, (ignored) -> new Object());
        synchronized (lock) {
            try {
                publishRunInternal(runId);
            } finally {
                publishLocks.remove(runId, lock);
            }
        }
    }

    private void publishRunInternal(UUID runId) {
        RunEntity run = getRun(runId);
        if (run.getStatus() == RunStatus.COMPLETED || run.getStatus() == RunStatus.CANCELLED || run.getStatus() == RunStatus.FAILED) {
            return;
        }
        if (run.getStatus() != RunStatus.WAITING_PUBLISH && run.getStatus() != RunStatus.PUBLISH_FAILED) {
            return;
        }

        publishPipelineTxService.markPublishRunning(runId);
        try {
            run = getRun(runId);
            if (run.getPublishMode() == RunPublishMode.LOCAL && !isGitWorkspace(run)) {
                publishPipelineTxService.markPublishCommitSkipped(runId, "workspace_not_git_repository");
                publishPipelineTxService.markPublishCompleted(runId);
                return;
            }
            ensureOnWorkBranch(run);
            configureLocalGitIdentity(run);

            if (run.getPublishCommitSha() == null || run.getPublishCommitSha().isBlank()) {
                String publishCommitSha = createFinalCommit(run);
                publishPipelineTxService.markPublishCommitSucceeded(runId, publishCommitSha);
            }

            if (run.getPublishMode() == RunPublishMode.DIRECT_PUSH) {
                run = getRun(runId);
                if (run.getPushStatus() != RunPublishStatus.SUCCEEDED) {
                    pushTargetBranchDirect(run);
                    publishPipelineTxService.markPublishPushSucceeded(runId);
                }
            } else if (run.getPublishMode() == RunPublishMode.PR || run.getPublishMode() == RunPublishMode.BRANCH) {
                run = getRun(runId);
                if (run.getPushStatus() != RunPublishStatus.SUCCEEDED) {
                    pushWorkBranch(run);
                    publishPipelineTxService.markPublishPushSucceeded(runId);
                }
            }

            if (run.getPublishMode() == RunPublishMode.PR) {
                run = getRun(runId);
                if (run.getPrStatus() != RunPublishStatus.SUCCEEDED) {
                    PrResult pr = createOrFindPullRequest(run);
                    publishPipelineTxService.markPublishPrSucceeded(runId, pr.url(), pr.number());
                }
            }

            publishPipelineTxService.markPublishCompleted(runId);
        } catch (PublishException ex) {
            publishPipelineTxService.markPublishFailed(runId, ex.step(), ex.errorCode(), ex.getMessage());
        } catch (Exception ex) {
            publishPipelineTxService.markPublishFailed(runId, "publish", "PUBLISH_FAILED", ex.getMessage());
            log.error("Publish failed for run {}", runId, ex);
        }
    }

    private void ensureOnWorkBranch(RunEntity run) {
        runBranchSyncService.ensureOnWorkBranch(run);
    }

    private void configureLocalGitIdentity(RunEntity run) {
        try {
            runBranchSyncService.configureLocalGitIdentity(run);
        } catch (RunBranchSyncService.BranchSyncException ex) {
            throw new PublishException("commit", ex.errorCode(), ex.getMessage());
        }
    }

    private String createFinalCommit(RunEntity run) {
        boolean squash = run.getPublishMode() == RunPublishMode.PR;
        if (squash && run.getPrCommitStrategy() != null && run.getPrCommitStrategy() != PrCommitStrategy.SQUASH) {
            throw new PublishException("commit", "UNSUPPORTED_PR_COMMIT_STRATEGY", "Unsupported pr_commit_strategy");
        }
        Path root = resolveProjectRoot(run);
        restoreQuarantinedAgentWorkspace(run);
        runGitOrThrow(
                run,
                "final_add",
                List.of("git", "-C", root.toString(), "add", "-A", "--", ".", ":(top,exclude).hgsdlc/**"),
                "commit"
        );
        if (squash) {
            runGitOrThrow(
                    run,
                    "final_soft_reset",
                    List.of("git", "-C", root.toString(), "reset", "--soft", run.getTargetBranch()),
                    "commit"
            );
        }
        runGitOrThrow(
                run,
                "final_commit",
                List.of("git", "-C", root.toString(), "commit", "--allow-empty", "-m", renderPublishCommitMessage(run)),
                "commit"
        );
        CommandResult sha = runGitOrThrow(
                run,
                "final_rev_parse",
                List.of("git", "-C", root.toString(), "rev-parse", "HEAD"),
                "commit"
        );
        String commitSha = TextUtil.trimToNull(sha.stdout());
        if (commitSha == null) {
            throw new PublishException("commit", "FINAL_COMMIT_SHA_MISSING", "Failed to resolve final commit sha");
        }
        return commitSha.split("\\R", 2)[0].trim().toLowerCase(Locale.ROOT);
    }

    private void restoreQuarantinedAgentWorkspace(RunEntity run) {
        try {
            agentWorkspaceQuarantineService.restoreForPublish(run, resolveProjectRoot(run));
        } catch (ValidationException ex) {
            throw new PublishException(
                    "commit",
                    "QUARANTINE_RESTORE_FAILED",
                    "Failed to restore quarantined agent workspace: " + ex.getMessage()
            );
        }
    }

    private void pushWorkBranch(RunEntity run) {
        try {
            runBranchSyncService.pushWorkBranch(run, "origin");
        } catch (RunBranchSyncService.BranchSyncException ex) {
            throw new PublishException("push", ex.errorCode(), ex.getMessage());
        }
    }

    private void pushTargetBranchDirect(RunEntity run) {
        publishPipelineTxService.appendPublishAuditEvent(
                run.getId(),
                "publish_target_sync_started",
                Map.of("target_branch", run.getTargetBranch())
        );
        fetchTargetBranch(run);
        publishPipelineTxService.appendPublishAuditEvent(
                run.getId(),
                "publish_target_sync_finished",
                Map.of("target_branch", run.getTargetBranch())
        );
        ensureHeadContainsTarget(run);
        publishPipelineTxService.appendPublishAuditEvent(
                run.getId(),
                "publish_target_ff_check_passed",
                Map.of("target_branch", run.getTargetBranch())
        );
        publishPipelineTxService.appendPublishAuditEvent(
                run.getId(),
                "publish_target_push_started",
                Map.of("target_branch", run.getTargetBranch())
        );
        runGitOrThrowWithMapper(
                run,
                "push_target_branch",
                buildPushCommand(run, List.of("push", "origin", "HEAD:" + run.getTargetBranch())),
                "push",
                this::mapDirectPushError
        );
        publishPipelineTxService.appendPublishAuditEvent(
                run.getId(),
                "publish_target_push_finished",
                Map.of("target_branch", run.getTargetBranch())
        );
    }

    private void fetchTargetBranch(RunEntity run) {
        try {
            runBranchSyncService.fetchBranch(run, "origin", run.getTargetBranch());
        } catch (RunBranchSyncService.BranchSyncException ex) {
            throw new PublishException("push", "TARGET_SYNC_FAILED", "Failed to fetch target branch");
        }
    }

    private void ensureHeadContainsTarget(RunEntity run) {
        Path root = resolveProjectRoot(run);
        CommandResult result = runGit(
                run,
                "ff_check_target_branch",
                List.of("git", "-C", root.toString(), "merge-base", "--is-ancestor", "origin/" + run.getTargetBranch(), "HEAD")
        );
        if (result.exitCode() != 0) {
            throw new PublishException("push", "TARGET_BRANCH_MOVED", "Target branch moved and is not ancestor of HEAD");
        }
    }

    private PrResult createOrFindPullRequest(RunEntity run) {
        if (TextUtil.trimToNull(run.getPrUrl()) != null && run.getPrNumber() != null) {
            return new PrResult(run.getPrUrl(), run.getPrNumber());
        }
        Project project = resolveProject(run.getProjectId());
        String repoUrl = TextUtil.trimToNull(project.getRepoUrl());
        if (repoUrl == null) {
            throw new PublishException("create_pr", "REPO_URL_MISSING", "Project repo_url is required for PR publishing");
        }

        SettingsService.RuntimeSettings settings = settingsService.getRuntimeSettings();
        String token = TextUtil.trimToNull(settings.scmApiToken());
        if (token == null) {
            throw new PublishException(
                    "create_pr",
                    "REMOTE_AUTH_MISSING",
                    "scm_api_token must be configured to create a pull request"
            );
        }
        String provider = scmProviderRegistry.normalizeScmProvider(settings.scmProvider());
        String apiBaseUrl = scmProviderRegistry.normalizeScmApiBaseUrl(provider, settings.scmApiBaseUrl());
        if (apiBaseUrl == null || apiBaseUrl.isBlank()) {
            throw new PublishException(
                    "create_pr",
                    "SCM_API_BASE_URL_MISSING",
                    "scm_api_base_url must be configured to create a pull request"
            );
        }

        String effectiveBranch = RunPublishNaming.effectiveBranchName(
                run.getWorkBranch(), run.getId(), run.getBranchPrefix(), run.getTaskRef());
        String taskLabel = RunPublishNaming.taskLabel(run.getBranchPrefix(), run.getTaskRef());
        String baseTitle = "Runtime run " + run.getId() + ": " + run.getFlowCanonicalName();
        String prTitle = taskLabel == null ? baseTitle : taskLabel + ": " + baseTitle;

        try {
            return scmPrService.createOrFindPullRequest(
                    repoUrl,
                    run.getTargetBranch(),
                    provider,
                    apiBaseUrl,
                    token,
                    settings.gitUsername(),
                    effectiveBranch,
                    prTitle,
                    renderPublishPrBody(run)
            );
        } catch (ValidationException ex) {
            throw new PublishException("create_pr", "PR_CREATION_FAILED", ex.getMessage());
        }
    }

    private CommandResult runGitOrThrow(RunEntity run, String opName, List<String> command, String step) {
        CommandResult result = runGit(run, opName, command);
        if (result.exitCode() == 0) {
            return result;
        }
        throw new PublishException(
                step,
                "PUBLISH_STEP_FAILED",
                step + " failed with exit code " + result.exitCode()
                        + "; stdout_log=" + result.stdoutPath()
                        + "; stderr_log=" + result.stderrPath()
                        + "; stderr=" + TextUtil.truncate(result.stderr(), 2000)
        );
    }

    private CommandResult runGitOrThrowWithMapper(
            RunEntity run,
            String opName,
            List<String> command,
            String step,
            java.util.function.Function<CommandResult, PublishException> errorMapper
    ) {
        CommandResult result = runGit(run, opName, command);
        if (result.exitCode() == 0) {
            return result;
        }
        throw errorMapper.apply(result);
    }

    private PublishException mapDirectPushError(CommandResult result) {
        String stderr = TextUtil.trimToNull(result.stderr());
        String normalized = stderr == null ? "" : stderr.toLowerCase(Locale.ROOT);
        if (normalized.contains("non-fast-forward") || normalized.contains("fetch first")) {
            return new PublishException("push", "TARGET_PUSH_REJECTED", "Push rejected: target branch changed");
        }
        if (normalized.contains("authentication") || normalized.contains("permission denied") || normalized.contains("403")) {
            return new PublishException("push", "TARGET_PUSH_AUTH_FAILED", "Push authentication failed");
        }
        return new PublishException("push", "TARGET_PUSH_REJECTED", "Push rejected by remote policy");
    }

    private List<String> buildPushCommand(RunEntity run, List<String> pushArgs) {
        Project project = resolveProject(run.getProjectId());
        String repoUrl = TextUtil.trimToNull(project.getRepoUrl());
        if (repoUrl == null) {
            throw new PublishException("push", "PUSH_REPO_URL_MISSING", "Project repo_url is empty");
        }
        SettingsService.RuntimeSettings settings = settingsService.getRuntimeSettings();
        Path root = resolveProjectRoot(run);
        List<String> command = new ArrayList<>(List.of("git", "-C", root.toString()));
        String token = TextUtil.trimToNull(settings.scmApiToken());
        if (isHttpRepoUrl(repoUrl) && token != null) {
            String username = TextUtil.trimToNull(settings.gitUsername());
            if (username == null) {
                username = DEFAULT_PUSH_USER;
            }
            command.add("-c");
            command.add("http.extraHeader=Authorization: Basic " + encodeBasicAuth(username, token));
        }
        command.addAll(pushArgs);
        return command;
    }

    private CommandResult runGit(RunEntity run, String opName, List<String> command) {
        Path operationRoot = resolvePublishOperationRoot(run);
        String suffix = opName + "-" + System.nanoTime();
        Path stdoutPath = operationRoot.resolve(suffix + ".stdout.log");
        Path stderrPath = operationRoot.resolve(suffix + ".stderr.log");
        try {
            ProcessExecutionPort.ProcessExecutionResult result = processExecutionPort.execute(
                    new ProcessExecutionPort.ProcessExecutionRequest(
                            run.getId(),
                            command,
                            resolveProjectRoot(run),
                            Math.max(10, settingsService.getAiTimeoutSeconds()),
                            stdoutPath,
                            stderrPath,
                            true
                    )
            );
            return new CommandResult(result.exitCode(), result.stdout(), result.stderr(), result.stdoutPath(), result.stderrPath());
        } catch (IOException ex) {
            throw new PublishException("publish", "GIT_COMMAND_IO_FAILED", "Failed to execute git command: " + ex.getMessage());
        }
    }

    private boolean isHttpRepoUrl(String repoUrl) {
        String trimmedRepo = TextUtil.trimToNull(repoUrl);
        if (trimmedRepo == null) {
            return false;
        }
        try {
            URI uri = URI.create(trimmedRepo);
            String scheme = uri.getScheme();
            return "https".equalsIgnoreCase(scheme) || "http".equalsIgnoreCase(scheme);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private String encodeBasicAuth(String username, String token) {
        String value = username + ":" + token;
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private RunEntity getRun(UUID runId) {
        return runRepository.findById(runId)
                .orElseThrow(() -> new NotFoundException("Run not found: " + runId));
    }

    private Project resolveProject(UUID projectId) {
        return projectRepository.findById(projectId)
                .orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
    }

    private Path resolveProjectRoot(RunEntity run) {
        return runWorkspacePaths.resolveRunWorkspaceRoot(run);
    }

    private Path resolvePublishOperationRoot(RunEntity run) {
        return runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("publish")
                .toAbsolutePath()
                .normalize();
    }

    private boolean isGitWorkspace(RunEntity run) {
        Path root = resolveProjectRoot(run);
        CommandResult result = runGit(
                run,
                "workspace_probe",
                List.of("git", "-C", root.toString(), "rev-parse", "--is-inside-work-tree")
        );
        return result.exitCode() == 0;
    }

    private String renderPublishCommitMessage(RunEntity run) {
        return renderTemplate(publishCommitMessageTemplate, run);
    }

    private String renderPublishPrBody(RunEntity run) {
        return renderTemplate(publishPrBodyTemplate, run);
    }

    String renderTemplate(String template, RunEntity run) {
        return renderTemplateStatic(template, run);
    }

    static String renderTemplateStatic(String template, RunEntity run) {
        String taskLabel = RunPublishNaming.taskLabel(run.getBranchPrefix(), run.getTaskRef());
        String rendered = template
                .replace(RUN_ID_TOKEN, run.getId() == null ? "" : run.getId().toString())
                .replace(FLOW_CANONICAL_NAME_TOKEN, nullToEmpty(run.getFlowCanonicalName()))
                .replace(WORK_BRANCH_TOKEN, nullToEmpty(run.getWorkBranch()))
                .replace(TARGET_BRANCH_TOKEN, nullToEmpty(run.getTargetBranch()))
                .replace(INITIAL_USER_REQUEST_TOKEN, nullToEmpty(run.getFeatureRequest()))
                .replace(TASK_LABEL_TOKEN, taskLabel == null ? "" : taskLabel);
        if (taskLabel == null) {
            // убрать строку-остаток "Task: " (в теле коммита и PR)
            rendered = rendered.replaceAll("(?m)^-?\\s*Task:\\s*$\\R?", "");
        }
        return rendered.replace("\r\n", "\n").trim();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private String readTemplate(Resource templateResource, String errorMessage) {
        try (InputStream inputStream = templateResource.getInputStream()) {
            return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException(errorMessage, exception);
        }
    }

    private static class PublishException extends RuntimeException {
        private final String step;
        private final String errorCode;

        private PublishException(String step, String errorCode, String message) {
            super(message);
            this.step = step;
            this.errorCode = errorCode;
        }

        private String step() {
            return step;
        }

        private String errorCode() {
            return errorCode;
        }
    }
}
