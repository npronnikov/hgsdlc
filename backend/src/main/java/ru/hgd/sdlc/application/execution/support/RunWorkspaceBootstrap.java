package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.RunStateTxService;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.project.port.out.ProjectRepository;
import ru.hgd.sdlc.application.settings.SettingsService;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Component
public class RunWorkspaceBootstrap {

    private static final Logger log = LoggerFactory.getLogger(RunWorkspaceBootstrap.class);
    private static final List<String> RUNTIME_NODE_VISIBILITY_PATTERNS = List.of(
            "!.hgsdlc/",
            ".hgsdlc/*",
            "!.hgsdlc/nodes/",
            "!.hgsdlc/nodes/**",
            ".hgsdlc/nodes/**/*.log",
            ".hgsdlc/nodes/**/prompt.md",
            ".hgsdlc/nodes/**/step-summary.json"
    );

    private final WorkBranchService workBranchService;
    private final SettingsService settingsService;
    private final WorkspaceFs workspaceFs;
    private final WorkspacePort workspacePort;
    private final ProjectRepository projectRepository;
    private final RunStateTxService runStateTxService;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;
    private final ObjectMapper objectMapper;
    private final RunWorkspacePaths runWorkspacePaths;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private final RunRepositoryRepository runRepositoryRepository;
    private final RepositoryRulesBootstrapSection repositoryRulesBootstrapSection;

    public RunWorkspaceBootstrap(
            WorkBranchService workBranchService,
            SettingsService settingsService,
            WorkspaceFs workspaceFs,
            WorkspacePort workspacePort,
            ProjectRepository projectRepository,
            RunStateTxService runStateTxService,
            AuditTxService auditTxService,
            JsonPayloads jsonPayloads,
            ObjectMapper objectMapper,
            RunWorkspacePaths runWorkspacePaths,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            RunRepositoryRepository runRepositoryRepository,
            RepositoryRulesBootstrapSection repositoryRulesBootstrapSection
    ) {
        this.workBranchService = workBranchService;
        this.settingsService = settingsService;
        this.workspaceFs = workspaceFs;
        this.workspacePort = workspacePort;
        this.projectRepository = projectRepository;
        this.runStateTxService = runStateTxService;
        this.auditTxService = auditTxService;
        this.jsonPayloads = jsonPayloads;
        this.objectMapper = objectMapper;
        this.runWorkspacePaths = runWorkspacePaths;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
        this.runRepositoryRepository = runRepositoryRepository;
        this.repositoryRulesBootstrapSection = repositoryRulesBootstrapSection;
    }

    public void ensureWorkspacePrepared(RunEntity run) {
        Path runWorkspaceRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        boolean legacyRootRepository = workspacePort.exists(runWorkspaceRoot.resolve(".git"));
        Path runScopeRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspaceRoot);
        workspaceFs.createDirectories(runWorkspaceRoot);
        workspaceFs.createDirectories(runScopeRoot);
        Project project = run.getProjectId() == null ? null : resolveProject(run.getProjectId());
        List<RunRepositoryWorkspace> repositories = legacyRootRepository
                ? List.of(new RunRepositoryWorkspace(
                        run.getId(),
                        RunWorkspacePaths.PRIMARY_REPOSITORY_SLUG,
                        runWorkspaceRoot,
                        project == null ? null : project.getRepoUrl(),
                        run.getTargetBranch(),
                        run.getWorkBranch(),
                        run.getBaseHeadSha()
                ))
                : runRepositoryWorkspaceService.repositoriesForRun(run);
        Path projectRoot = repositories.isEmpty()
                ? runWorkspacePaths.resolvePrimaryRepositoryRoot(run)
                : repositories.getFirst().root();

        List<Map<String, Object>> checkoutDetails = new ArrayList<>();
        boolean anyCheckoutNeeded = repositories.stream()
                .anyMatch(repo -> !workspacePort.exists(repo.root().resolve(".git")));
        if (anyCheckoutNeeded) {
            auditTxService.appendAudit(
                    run.getId(), null, null, "checkout_started", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf(
                            "repositories", repositories.stream()
                                    .map(repo -> jsonPayloads.mapOf(
                                            "alias", repo.alias(),
                                            "repo_url", redactRepoUrl(repo.repoUrl()),
                                            "target_branch", repo.targetBranch(),
                                            "work_branch", repo.workBranch(),
                                            "project_root", repo.root().toString()
                                    ))
                                    .toList()
                    )
            );
        }
        for (RunRepositoryWorkspace repository : repositories) {
            if (workspacePort.exists(repository.root().resolve(".git"))) {
                checkoutDetails.add(jsonPayloads.mapOf(
                        "alias", repository.alias(),
                        "project_root", repository.root().toString(),
                        "status", "skipped_existing"
                ));
                continue;
            }
            try {
                CommandResult checkoutResult = workBranchService.runGitCheckout(run, repository);
                String baseHeadSha = workBranchService.readGitHead(run, repository.root());
                runRepositoryRepository.recordBaseHeadSha(run.getId(), repository.alias(), baseHeadSha);
                // Capture the run diff baseline: HEAD right after the work branch is prepared,
                // before any node runs. Idempotent in RunStateTxService; used by the run code editor.
                if (repository.alias().equals(repositories.getFirst().alias())) {
                    runStateTxService.recordBaseHeadSha(run.getId(), baseHeadSha);
                }
                checkoutDetails.add(jsonPayloads.mapOf(
                        "alias", repository.alias(),
                        "project_root", repository.root().toString(),
                        "target_branch", repository.targetBranch(),
                        "work_branch", repository.workBranch(),
                        "head", baseHeadSha,
                        "status", "checked_out",
                        "stdout_path", checkoutResult.stdoutPath(),
                        "stderr_path", checkoutResult.stderrPath(),
                        "stdout", TextUtil.truncate(checkoutResult.stdout(), 12000),
                        "stderr", TextUtil.truncate(checkoutResult.stderr(), 12000)
                ));
            } catch (NodeFailureException ex) {
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("error_code", ex.getErrorCode());
                payload.put("error_message", ex.getMessage());
                if (ex.getDetails() != null && !ex.getDetails().isEmpty()) {
                    payload.putAll(ex.getDetails());
                }
                auditTxService.appendAudit(
                        run.getId(), null, null, "checkout_failed", ActorType.SYSTEM, "runtime", payload
                );
                runStateTxService.failRun(run.getId(), ex.getErrorCode(), ex.getMessage());
                throw ex;
            }
        }
        if (!checkoutDetails.isEmpty()) {
            auditTxService.appendAudit(
                    run.getId(), null, null, "checkout_finished", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf("repositories", checkoutDetails)
            );
        }
        materializeBootstrapRules(run, project, runWorkspaceRoot, repositories);
        if (legacyRootRepository) {
            ensureRuntimeMetadataIgnored(projectRoot);
            ensureRuntimeNodeVisibilityInGitIgnore(projectRoot);
        }

        workspaceFs.createDirectories(runScopeRoot.resolve("context"));
        workspaceFs.createDirectories(runScopeRoot.resolve("nodes"));
        workspaceFs.createDirectories(runWorkspacePaths.resolveRuntimeLogsRoot(run));

        writeContextManifest(runScopeRoot, run.getFeatureRequest(), parseContextManifestEntries(run.getContextFileManifestJson()));
        auditTxService.appendAudit(
                run.getId(), null, null, "workspace_prepared", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf(
                        "workspace_root", runWorkspaceRoot.toString(),
                        "project_root", projectRoot.toString(),
                        "run_scope_root", runScopeRoot.toString()
                )
        );
    }

    public void materializeAgentSettingsJson(RunEntity run, Path projectRoot) {
        String codingAgent = resolveRunCodingAgent(run);
        if (!"qwen".equals(codingAgent)
                && !"claude".equals(codingAgent)
                && !"gigacode".equals(codingAgent)
                && !"codex".equals(codingAgent)) {
            return;
        }
        if (!settingsService.isRuntimeAgentSettingsJsonEnabled(codingAgent)) {
            return;
        }
        String settingsJson = settingsService.getRuntimeAgentSettingsJson(codingAgent);
        Path agentConfigRoot = projectRoot.resolve("." + codingAgent);
        Path settingsJsonPath = agentConfigRoot.resolve("settings.json");
        workspaceFs.createDirectories(agentConfigRoot);
        workspaceFs.writeFile(settingsJsonPath, settingsJson.getBytes(StandardCharsets.UTF_8));
        auditTxService.appendAudit(
                run.getId(), null, null, "agent_settings_json_materialized", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf("coding_agent", codingAgent, "path", settingsJsonPath.toString())
        );
    }

    private void materializeBootstrapRules(
            RunEntity run,
            Project project,
            Path runWorkspaceRoot,
            List<RunRepositoryWorkspace> repositories
    ) {
        String codingAgent = resolveRunCodingAgent(run);
        String userTemplate = project == null ? null : TextUtil.trimToNull(project.getRulesBootstrapMarkdown());
        String generatedSection = repositoryRulesBootstrapSection.render(
                repositories.stream().map(RunRepositoryWorkspace::alias).toList()
        );
        String content = composeBootstrapRules(userTemplate, generatedSection);
        Path rulesPath = runWorkspaceRoot.resolve(AgentRulesFile.forAgent(codingAgent));
        workspaceFs.writeFile(rulesPath, content.getBytes(StandardCharsets.UTF_8));
        auditTxService.appendAudit(
                run.getId(), null, null, "bootstrap_rules_materialized", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf(
                        "coding_agent", codingAgent,
                        "path", rulesPath.toString(),
                        "repositories", repositories.stream().map(RunRepositoryWorkspace::alias).toList(),
                        "user_template_present", userTemplate != null
                )
        );
    }

    private String composeBootstrapRules(String userTemplate, String generatedSection) {
        StringBuilder content = new StringBuilder("# HGSDLC Runtime Rules\n\n");
        if (userTemplate != null) {
            content.append(userTemplate.stripTrailing()).append("\n\n");
        }
        content.append(generatedSection.stripTrailing()).append('\n');
        return content.toString();
    }

    private void writeContextManifest(Path runScopeRoot, String featureRequest, List<String> contextFileManifest) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("context_file_manifest", contextFileManifest);
        manifest.put("feature_request", featureRequest);
        workspaceFs.writeFile(
                runScopeRoot.resolve("context").resolve("context-manifest.json"),
                jsonPayloads.toJson(manifest).getBytes(StandardCharsets.UTF_8)
        );
    }

    private void ensureRuntimeMetadataIgnored(Path projectRoot) {
        Path excludePath = projectRoot.resolve(".git").resolve("info").resolve("exclude");
        if (!workspacePort.exists(excludePath)) {
            return;
        }
        try {
            String content = workspacePort.readString(excludePath, StandardCharsets.UTF_8);
            List<String> managedPatterns = new ArrayList<>(List.of(
                    ".hgsdlc", ".hgsdlc/", ".hgsdlc/*",
                    "!.hgsdlc/nodes/", "!.hgsdlc/nodes/**",
                    ".hgsdlc/nodes/**/*.log", ".hgsdlc/nodes/**/prompt.md",
                    ".hgsdlc/nodes/**/step-summary.json",
                    ".qwen/", ".gigacode/", ".claude/", ".cursor/"
            ));
            String runtimeAgent = TextUtil.normalize(TextUtil.trimToNull(settingsService.getRuntimeCodingAgent()));
            if (runtimeAgent != null && runtimeAgent.matches("[a-z0-9_-]+")) {
                managedPatterns.add("." + runtimeAgent + "/");
            }

            List<String> preservedLines = content.lines()
                    .filter(line -> !managedPatterns.contains(line.trim()))
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new));

            List<String> desiredManagedPatterns = new ArrayList<>();
            desiredManagedPatterns.add(".hgsdlc/*");
            desiredManagedPatterns.add("!.hgsdlc/nodes/");
            desiredManagedPatterns.add("!.hgsdlc/nodes/**");
            desiredManagedPatterns.add(".hgsdlc/nodes/**/*.log");
            desiredManagedPatterns.add(".hgsdlc/nodes/**/prompt.md");
            desiredManagedPatterns.add(".hgsdlc/nodes/**/step-summary.json");
            if (runtimeAgent != null && runtimeAgent.matches("[a-z0-9_-]+")) {
                desiredManagedPatterns.add("." + runtimeAgent + "/");
            }

            StringBuilder updated = new StringBuilder();
            for (String line : preservedLines) {
                updated.append(line).append('\n');
            }
            if (updated.length() > 0) {
                updated.append('\n');
            }
            for (String pattern : desiredManagedPatterns) {
                updated.append(pattern).append('\n');
            }
            workspacePort.writeString(
                    excludePath, updated.toString(), StandardCharsets.UTF_8,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.CREATE
            );
        } catch (IOException ex) {
            log.warn("Failed to update git exclude for runtime metadata at {}", excludePath, ex);
        }
    }

    private void ensureRuntimeNodeVisibilityInGitIgnore(Path projectRoot) {
        Path gitIgnorePath = projectRoot.resolve(".gitignore");
        try {
            String content = workspacePort.exists(gitIgnorePath)
                    ? workspacePort.readString(gitIgnorePath, StandardCharsets.UTF_8)
                    : "";
            List<String> preservedLines = content.lines()
                    .filter(line -> !RUNTIME_NODE_VISIBILITY_PATTERNS.contains(line.trim()))
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
            StringBuilder updated = new StringBuilder();
            for (String line : preservedLines) {
                updated.append(line).append('\n');
            }
            if (!preservedLines.isEmpty()) {
                updated.append('\n');
            }
            for (String pattern : RUNTIME_NODE_VISIBILITY_PATTERNS) {
                updated.append(pattern).append('\n');
            }
            String nextContent = updated.toString();
            if (nextContent.equals(content)) {
                return;
            }
            workspacePort.writeString(
                    gitIgnorePath, nextContent, StandardCharsets.UTF_8,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.CREATE
            );
        } catch (IOException ex) {
            log.warn("Failed to update .gitignore for runtime node visibility at {}", gitIgnorePath, ex);
        }
    }

    private List<String> parseContextManifestEntries(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        try {
            List<?> values = objectMapper.readValue(rawJson, List.class);
            List<String> result = new ArrayList<>();
            for (Object value : values) {
                if (value instanceof String stringValue && !stringValue.isBlank()) {
                    result.add(stringValue);
                }
            }
            return result;
        } catch (Exception ex) {
            return List.of();
        }
    }

    private String resolveRunCodingAgent(RunEntity run) {
        String flowJson = TextUtil.trimToNull(run.getFlowSnapshotJson());
        if (flowJson != null) {
            try {
                Map<?, ?> flow = objectMapper.readValue(flowJson, Map.class);
                Object value = flow.get("coding_agent");
                if (value instanceof String codingAgentValue) {
                    String normalized = TextUtil.normalize(codingAgentValue);
                    if (!normalized.isBlank()) {
                        return normalized;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        String runtimeCodingAgent = TextUtil.normalize(settingsService.getRuntimeCodingAgent());
        if (!runtimeCodingAgent.isBlank()) {
            return runtimeCodingAgent;
        }
        return "qwen";
    }

    private Project resolveProject(UUID projectId) {
        return projectRepository.findById(projectId)
                .orElseThrow(() -> new NotFoundException("Project not found: " + projectId));
    }

    private String redactRepoUrl(String repoUrl) {
        if (repoUrl == null || repoUrl.isBlank()) {
            return repoUrl;
        }
        return repoUrl.replaceFirst("://([^/@]+)@", "://***@");
    }
}
