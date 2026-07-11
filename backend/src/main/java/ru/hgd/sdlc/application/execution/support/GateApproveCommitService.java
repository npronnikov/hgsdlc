package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import ru.hgd.sdlc.application.catalog.workflow.result.FlowModel;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.execution.service.InstructionTemplateRenderer;
import ru.hgd.sdlc.application.execution.service.StepContextResolver;
import ru.hgd.sdlc.application.project.ProjectPublicationTemplateService;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.domain.execution.GateInstanceEntity;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

@Service
public class GateApproveCommitService {
    private static final int MAX_GATE_COMMENT_LENGTH = 400;

    private final RunGitCommandRunner gitCommandRunner;
    private final RunWorkspacePaths runWorkspacePaths;
    private final SettingsService settingsService;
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
            ProjectPublicationTemplateService projectPublicationTemplateService,
            StepContextResolver stepContextResolver,
            ObjectMapper objectMapper,
            InstructionTemplateRenderer templateRenderer,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService
    ) {
        this.gitCommandRunner = gitCommandRunner;
        this.runWorkspacePaths = runWorkspacePaths;
        this.settingsService = settingsService;
        this.projectPublicationTemplateService = projectPublicationTemplateService;
        this.stepContextResolver = stepContextResolver;
        this.objectMapper = objectMapper;
        this.templateRenderer = templateRenderer;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
    }

    public GateApproveCommitService(
            RunGitCommandRunner gitCommandRunner,
            RunWorkspacePaths runWorkspacePaths,
            SettingsService settingsService,
            ProjectPublicationTemplateService projectPublicationTemplateService,
            StepContextResolver stepContextResolver,
            ObjectMapper objectMapper,
            InstructionTemplateRenderer templateRenderer
    ) {
        this(
                gitCommandRunner,
                runWorkspacePaths,
                settingsService,
                projectPublicationTemplateService,
                stepContextResolver,
                objectMapper,
                templateRenderer,
                null
        );
    }

    public String commitApprove(RunEntity run, GateInstanceEntity gate, String comment, String approverUsername) {
        Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("gate-approve")
                .resolve(gate.getId().toString());
        Path workingDirectory = runWorkspacePaths.resolveProjectRoot(run);
        ensureGitIdentity(run.getId(), workingDirectory, operationRoot);

        ensureSuccess("git add -A", runGit(
                run.getId(),
                gitAddAllCommand(run, workingDirectory),
                workingDirectory,
                operationRoot,
                "approve_add"
        ));

        String normalizedComment = normalizeGateComment(comment);
        String message = buildApproveCommitMessage(run, gate, normalizedComment, approverUsername);
        CommandResult commitResult = runGit(
                run.getId(),
                List.of("git", "commit", "--allow-empty", "-m", message),
                workingDirectory,
                operationRoot,
                "approve_commit"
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

    public List<RepositoryCommitResult> commitApproveRepositories(
            RunEntity run,
            GateInstanceEntity gate,
            String comment,
            String approverUsername
    ) {
        String normalizedComment = normalizeGateComment(comment);
        String message = buildApproveCommitMessage(run, gate, normalizedComment, approverUsername);
        List<RepositoryCommitResult> results = new java.util.ArrayList<>();
        Path operationRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run))
                .resolve(".runtime")
                .resolve("gate-approve")
                .resolve(gate.getId().toString());
        List<RunRepositoryWorkspace> repositories = repositoriesForRun(run);
        boolean committed = false;
        for (RunRepositoryWorkspace repository : repositories) {
            Path repositoryOperationRoot = operationRoot.resolve(repository.alias());
            Path workingDirectory = repository.root();
            ensureGitIdentity(run.getId(), workingDirectory, repositoryOperationRoot);
            String status = TextUtil.trimToNull(runGit(
                    run.getId(),
                    List.of("git", "status", "--porcelain"),
                    workingDirectory,
                    repositoryOperationRoot,
                    "approve_status"
            ).stdout());
            if (status == null) {
                results.add(new RepositoryCommitResult(repository.alias(), "skipped_clean", null));
                continue;
            }
            results.add(commitRepository(run, repository, repositoryOperationRoot, message, false));
            committed = true;
        }
        if (!committed && !repositories.isEmpty()) {
            RunRepositoryWorkspace repository = repositories.stream()
                    .filter(RunRepositoryWorkspace::primary)
                    .findFirst()
                    .orElse(repositories.get(0));
            Path repositoryOperationRoot = operationRoot.resolve(repository.alias());
            RepositoryCommitResult emptyCommit = commitRepository(run, repository, repositoryOperationRoot, message, true);
            results = new java.util.ArrayList<>(results.stream()
                    .filter(result -> !result.alias().equals(repository.alias()))
                    .toList());
            results.add(0, emptyCommit);
        }
        return results;
    }

    private RepositoryCommitResult commitRepository(
            RunEntity run,
            RunRepositoryWorkspace repository,
            Path repositoryOperationRoot,
            String message,
            boolean allowEmpty
    ) {
        Path workingDirectory = repository.root();
        ensureSuccess("git add -A", runGit(
                run.getId(),
                gitAddAllCommand(run, workingDirectory),
                workingDirectory,
                repositoryOperationRoot,
                "approve_add"
        ));
        ensureSuccess("git commit", runGit(
                run.getId(),
                List.of("git", "commit", "--allow-empty", "-m", message),
                workingDirectory,
                repositoryOperationRoot,
                "approve_commit"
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

    private List<RunRepositoryWorkspace> repositoriesForRun(RunEntity run) {
        if (runRepositoryWorkspaceService != null) {
            return runRepositoryWorkspaceService.repositoriesForRun(run);
        }
        return List.of(new RunRepositoryWorkspace(
                run.getId(),
                RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG,
                runWorkspacePaths.resolveProjectRoot(run),
                null,
                run.getTargetBranch(),
                run.getWorkBranch(),
                run.getBaseHeadSha(),
                true
        ));
    }

    private List<String> gitAddAllCommand(RunEntity run, Path workingDirectory) {
        if (workingDirectory.equals(runWorkspacePaths.resolveRunWorkspaceRoot(run))) {
            return List.of("git", "add", "-A", "--", ".", ":(top,exclude).hgsdlc/**");
        }
        return List.of("git", "add", "-A", "--", ".");
    }

    private void ensureGitIdentity(UUID runId, Path workingDirectory, Path operationRoot) {
        SettingsService.RuntimeSettings settings = settingsService.getRuntimeSettings();
        String localUser = TextUtil.trimToNull(settings.localGitUsername());
        String localEmail = TextUtil.trimToNull(settings.localGitEmail());
        if (localUser == null || localEmail == null) {
            throw new ValidationException("Runtime local git identity is empty");
        }
        ensureSuccess("git config user.name", runGit(
                runId,
                List.of("git", "config", "user.name", localUser),
                workingDirectory,
                operationRoot,
                "approve_config_user_name"
        ));
        ensureSuccess("git config user.email", runGit(
                runId,
                List.of("git", "config", "user.email", localEmail),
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
            String approverUsername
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
            return rendered;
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
