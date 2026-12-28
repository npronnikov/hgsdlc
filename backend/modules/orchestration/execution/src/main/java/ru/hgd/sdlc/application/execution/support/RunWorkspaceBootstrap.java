package ru.hgd.sdlc.application.execution.support;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import ru.hgd.sdlc.application.execution.AuditTxService;
import ru.hgd.sdlc.application.execution.RunWork;
import ru.hgd.sdlc.application.execution.mcp.McpWorkspaceMaterializer;
import ru.hgd.sdlc.application.execution.port.out.RunRepositoryRepository;
import ru.hgd.sdlc.application.execution.result.CommandResult;
import ru.hgd.sdlc.application.project.port.in.ProjectQueries;
import ru.hgd.sdlc.application.settings.AgentWorkspaceConfiguration;
import ru.hgd.sdlc.application.shared.port.out.WorkspacePort;
import ru.hgd.sdlc.domain.execution.ActorType;
import ru.hgd.sdlc.domain.execution.RunEntity;
import ru.hgd.sdlc.domain.execution.RunStatus;
import ru.hgd.sdlc.domain.project.Project;
import ru.hgd.sdlc.domain.shared.NotFoundException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.TextUtil;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import java.util.UUID;

@Component
public class RunWorkspaceBootstrap {

    private static final Logger log = LoggerFactory.getLogger(RunWorkspaceBootstrap.class);
    private static final String CONTEXT_MANIFEST = ".hgsdlc/context/context-manifest.json";
    private static final String READY_MANIFEST = ".hgsdlc/workspace-ready.json";

    private final WorkBranchService workBranchService;
    private final AgentWorkspaceConfiguration agentSettings;
    private final WorkspaceFs workspaceFs;
    private final WorkspacePort workspacePort;
    private final ProjectQueries projectRepository;
    private final AuditTxService auditTxService;
    private final JsonPayloads jsonPayloads;
    private final ObjectMapper objectMapper;
    private final RunWorkspacePaths runWorkspacePaths;
    private final RunRepositoryWorkspaceService runRepositoryWorkspaceService;
    private final RunRepositoryRepository runRepositoryRepository;
    private final RepositoryRulesBootstrapSection repositoryRulesBootstrapSection;

    public RunWorkspaceBootstrap(
            WorkBranchService workBranchService,
            AgentWorkspaceConfiguration agentSettings,
            WorkspaceFs workspaceFs,
            WorkspacePort workspacePort,
            ProjectQueries projectRepository,
            AuditTxService auditTxService,
            JsonPayloads jsonPayloads,
            ObjectMapper objectMapper,
            RunWorkspacePaths runWorkspacePaths,
            RunRepositoryWorkspaceService runRepositoryWorkspaceService,
            RunRepositoryRepository runRepositoryRepository,
            RepositoryRulesBootstrapSection repositoryRulesBootstrapSection
    ) {
        this.workBranchService = workBranchService;
        this.agentSettings = agentSettings;
        this.workspaceFs = workspaceFs;
        this.workspacePort = workspacePort;
        this.projectRepository = projectRepository;
        this.auditTxService = auditTxService;
        this.jsonPayloads = jsonPayloads;
        this.objectMapper = objectMapper;
        this.runWorkspacePaths = runWorkspacePaths;
        this.runRepositoryWorkspaceService = runRepositoryWorkspaceService;
        this.runRepositoryRepository = runRepositoryRepository;
        this.repositoryRulesBootstrapSection = repositoryRulesBootstrapSection;
    }

    /** On the owner's writer registration, pin every repository before checking out any files. */
    public RunCheckoutPlan prepareCheckoutPlan(RunWork work, RunEntity run) {
        Path planPath = checkoutPlanPath(work, run);
        var repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
        if (workspacePort.exists(planPath)) {
            return readCheckoutPlan(work, run, planPath, repositories);
        }
        workspaceFs.createDirectories(planPath.getParent());
        Map<String, String> shas = new TreeMap<>();
        for (var repository : repositories) {
            shas.put(repository.alias(), workBranchService.pinLaunchBase(run, repository));
        }
        RunCheckoutPlan plan = new RunCheckoutPlan(1, run.getId(), work.workerId(), shas);
        try {
            workspacePort.writeAtomically(planPath, objectMapper.writeValueAsBytes(plan));
        } catch (IOException ex) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Cannot persist the Run checkout plan");
        }
        return plan;
    }

    public void checkoutFromPlan(RunWork work, RunEntity run, RunCheckoutPlan plan) {
        Path planPath = checkoutPlanPath(work, run);
        var repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
        if (!plan.equals(readCheckoutPlan(work, run, planPath, repositories))) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Checkout plan changed before checkout");
        }
        for (var repository : repositories) {
            workBranchService.checkoutLaunchBase(run, repository, plan.baseShas().get(repository.alias()));
        }
    }

    private Path checkoutPlanPath(RunWork work, RunEntity run) {
        if (!work.runId().equals(run.getId()) || work.resourceVersion() != run.getResourceVersion()
                || run.getStatus() != RunStatus.CREATED) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Checkout requires the current CREATED Run");
        }
        Path scope = runWorkspacePaths.resolveRunScopeRoot(runWorkspacePaths.resolveRunWorkspaceRoot(run));
        return scope.resolve("checkout-plan.json");
    }

    private RunCheckoutPlan readCheckoutPlan(RunWork work, RunEntity run, Path path,
            List<RunRepositoryWorkspace> repositories) {
        RunCheckoutPlan plan;
        try {
            plan = objectMapper.readValue(workspacePort.readAllBytes(path), RunCheckoutPlan.class);
        } catch (IOException ex) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Cannot read the Run checkout plan");
        }
        var aliases = repositories.stream().map(RunRepositoryWorkspace::alias).collect(Collectors.toSet());
        if (plan == null || plan.schemaVersion() != 1 || !work.runId().equals(plan.runId())
                || !work.workerId().equals(plan.workerId()) || !aliases.equals(plan.baseShas().keySet())) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Checkout plan does not match the Run and worker");
        }
        for (var repository : repositories) {
            workBranchService.requireLaunchPin(run, repository, plan.baseShas().get(repository.alias()));
        }
        return plan;
    }

    public RunWorkspaceManifest completeBenchmarkWorkspace(RunWork work, RunEntity run, Map<String, String> baseShas) {
        Path planPath = checkoutPlanPath(work, run);
        if (Files.isSymbolicLink(planPath.getParent())) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Benchmark runtime directory is redirected");
        }
        workspaceFs.createDirectories(planPath.getParent());
        var repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
        if (!baseShas.keySet().equals(repositories.stream().map(RunRepositoryWorkspace::alias).collect(Collectors.toSet()))) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Benchmark checkout does not cover the Run repositories");
        }
        for (var repository : repositories) {
            String pinned = baseShas.get(repository.alias());
            workBranchService.requireLaunchPin(run, repository, pinned);
            workBranchService.requireLaunchHead(run, repository, pinned);
        }
        var plan = new RunCheckoutPlan(1, run.getId(), work.workerId(), baseShas);
        try {
            workspacePort.writeAtomically(planPath, objectMapper.writeValueAsBytes(plan));
        } catch (IOException ex) {
            throw new NodeFailureException("CHECKOUT_FAILED", "Cannot persist the benchmark checkout plan");
        }
        return completeOwnedWorkspace(work, run, plan, List.of());
    }

    public RunWorkspaceManifest completeOwnedWorkspace(RunWork work, RunEntity run, RunCheckoutPlan plan,
            List<String> contextPaths) {
        checkoutPlanPath(work, run);
        Path root = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        Path scope = runWorkspacePaths.resolveRunScopeRoot(root);
        var repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
        Project project = resolveProject(run.getProjectId());
        BiConsumer<Path, byte[]> write = workspaceFs::writeAtomicFile;
        String codingAgent = resolveRunCodingAgent(run);
        materializeWorkspaceSupport(run, project, root, scope, repositories, contextPaths, write);
        Path settings = writeAgentSettings(codingAgent, root, runtimeSettings(codingAgent));

        List<String> mandatoryPaths = new ArrayList<>(contextPaths);
        mandatoryPaths.add(CONTEXT_MANIFEST);
        mandatoryPaths.add(AgentRulesFile.forAgent(codingAgent));
        if (settings != null) {
            mandatoryPaths.add(root.relativize(settings).toString());
        }
        var hashes = new TreeMap<String, String>();
        for (String relativePath : mandatoryPaths) {
            hashes.put(relativePath, requiredFileHash(root, relativePath));
        }
        var manifest = new RunWorkspaceManifest(1, plan, contextPaths, hashes);
        try {
            workspacePort.writeAtomically(root.resolve(READY_MANIFEST), objectMapper.writeValueAsBytes(manifest));
            return manifest;
        } catch (IOException ex) {
            throw new NodeFailureException("WORKSPACE_NOT_READY", "Cannot persist the Run workspace manifest");
        }
    }

    /** Called only before the initial tick. Once execution begins, its checkpoints supersede this manifest. */
    public void requireOwnedWorkspaceReady(RunWork work, RunEntity run) {
        Path root = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        Path scope = runWorkspacePaths.resolveRunScopeRoot(root);
        RunWorkspaceManifest ready;
        try {
            ready = objectMapper.readValue(workspacePort.readAllBytes(root.resolve(READY_MANIFEST)),
                    RunWorkspaceManifest.class);
        } catch (IOException ex) {
            throw new NodeFailureException("WORKSPACE_NOT_READY", "Cannot read the Run workspace manifest");
        }
        var repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
        var plan = readCheckoutPlan(work, run, scope.resolve("checkout-plan.json"), repositories);
        if (ready == null || ready.schemaVersion() != 1 || !plan.equals(ready.checkout())
                || !ready.contextPaths().equals(RunUserFileManifest.parseManifestEntries(run.getContextFileManifestJson()))) {
            throw new NodeFailureException("WORKSPACE_NOT_READY", "Workspace manifest disagrees with the Run");
        }
        List<String> mandatoryPaths = new ArrayList<>(ready.contextPaths());
        mandatoryPaths.add(CONTEXT_MANIFEST);
        mandatoryPaths.add(AgentRulesFile.forAgent(resolveRunCodingAgent(run)));
        if (!ready.fileHashes().keySet().containsAll(mandatoryPaths)) {
            throw new NodeFailureException("WORKSPACE_NOT_READY", "Workspace manifest is missing required files");
        }
        for (Path directory : List.of(scope.resolve("context"), scope.resolve("nodes"), scope.resolve("logs"))) {
            if (!workspacePort.isDirectory(directory)) {
                throw new NodeFailureException("WORKSPACE_NOT_READY", "Workspace directory is missing: " + directory.getFileName());
            }
        }
        for (var entry : ready.fileHashes().entrySet()) {
            if (!entry.getValue().equals(requiredFileHash(root, entry.getKey()))) {
                throw new NodeFailureException("WORKSPACE_NOT_READY", "Workspace file changed: " + entry.getKey());
            }
        }
        for (var repository : repositories) {
            var sha = plan.baseShas().get(repository.alias());
            if (!sha.equals(repository.baseHeadSha())) {
                throw new NodeFailureException("WORKSPACE_NOT_READY", "Checkout SHA differs from DB for " + repository.alias());
            }
            workBranchService.requireLaunchHead(run, repository, sha);
        }
    }

    private String requiredFileHash(Path root, String relativePath) {
        Path path = root.resolve(relativePath).normalize();
        if (!path.startsWith(root) || path.equals(root)) {
            throw new NodeFailureException("WORKSPACE_NOT_READY", "Workspace manifest contains a path outside the Run");
        }
        String checksum = workspaceFs.fileChecksumOrNull(path);
        if (checksum == null) {
            throw new NodeFailureException("WORKSPACE_NOT_READY", "Workspace file is missing: " + relativePath);
        }
        return checksum;
    }

    public void ensureWorkspacePrepared(RunEntity run) {
        Path runWorkspaceRoot = runWorkspacePaths.resolveRunWorkspaceRoot(run);
        Path runScopeRoot = runWorkspacePaths.resolveRunScopeRoot(runWorkspaceRoot);
        workspaceFs.createDirectories(runWorkspaceRoot);
        workspaceFs.createDirectories(runScopeRoot);
        Project project = run.getProjectId() == null ? null : resolveProject(run.getProjectId());
        List<RunRepositoryWorkspace> repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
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
                throw ex;
            }
        }
        if (!checkoutDetails.isEmpty()) {
            auditTxService.appendAudit(
                    run.getId(), null, null, "checkout_finished", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf("repositories", checkoutDetails)
            );
        }
        materializeWorkspaceSupport(run, project, runWorkspaceRoot, runScopeRoot, repositories,
                RunUserFileManifest.parseManifestEntries(run.getContextFileManifestJson()), workspaceFs::writeFile);
        auditTxService.appendAudit(
                run.getId(), null, null, "workspace_prepared", ActorType.SYSTEM, "runtime",
                jsonPayloads.mapOf(
                        "workspace_root", runWorkspaceRoot.toString(),
                        "project_root", projectRoot.toString(),
                        "run_scope_root", runScopeRoot.toString()
                )
        );
    }

    /** Readiness is more than a .git directory: all selected repositories and mandatory outputs must exist. */
    public void requireWorkspaceReady(RunEntity run) {
        Path root = runWorkspacePaths.resolveRunWorkspaceRoot(run).toAbsolutePath().normalize();
        Path scope = runWorkspacePaths.resolveRunScopeRoot(root);
        var repositories = runRepositoryWorkspaceService.repositoriesForRun(run);
        if (repositories.isEmpty()) throw new ru.hgd.sdlc.domain.shared.ValidationException("Run repositories are missing");
        for (Path directory : List.of(scope.resolve("context"), scope.resolve("nodes"), scope.resolve("logs"))) {
            if (!workspacePort.isDirectory(directory)) {
                throw new ru.hgd.sdlc.domain.shared.ValidationException("Run workspace directory is missing: " + directory);
            }
        }
        for (var repository : repositories) {
            Path path = repository.root().toAbsolutePath().normalize();
            if (!path.startsWith(root) || path.equals(root) || !workspacePort.isDirectory(path)
                    || !workspacePort.exists(path.resolve(".git"))
                    || TextUtil.trimToNull(repository.baseHeadSha()) == null
                    || TextUtil.trimToNull(workBranchService.readGitHead(run, path)) == null) {
                throw new ru.hgd.sdlc.domain.shared.ValidationException("Run repository is not ready: " + repository.alias());
            }
        }
        for (Path file : List.of(root.resolve(AgentRulesFile.forAgent(resolveRunCodingAgent(run))),
                scope.resolve("context/context-manifest.json"))) {
            try {
                if (!workspacePort.exists(file) || workspacePort.isDirectory(file) || workspacePort.size(file) == 0) {
                    throw new ru.hgd.sdlc.domain.shared.ValidationException("Run bootstrap file is missing: " + file);
                }
            } catch (IOException ex) {
                throw new ru.hgd.sdlc.domain.shared.ValidationException("Run bootstrap file is unreadable: " + file);
            }
        }
    }

    public void materializeAgentSettingsJson(RunEntity run, Path root) {
        String agent = resolveRunCodingAgent(run);
        String json = runtimeSettings(agent);
        Path path = writeAgentSettings(agent, root, json);
        if (path != null) {
            auditTxService.appendAudit(
                    run.getId(), null, null, "agent_settings_json_materialized", ActorType.SYSTEM, "runtime",
                    jsonPayloads.mapOf("coding_agent", agent, "path", path.toString())
            );
        }
    }

    public Path materializeAgentSettingsJson(String agent, Path root) {
        return writeAgentSettings(agent, root, runtimeSettings(agent));
    }

    private String runtimeSettings(String agent) {
        if (!CodingAgents.isSupported(agent) || !agentSettings.isRuntimeAgentSettingsJsonEnabled(agent)) return null;
        String json = agentSettings.getRuntimeAgentSettingsJson(agent);
        if (json.isBlank()) return "{}";
        if ("qwen".equals(agent) || "gigacode".equals(agent)) {
            return McpWorkspaceMaterializer.withoutWorkspaceServers(objectMapper, json);
        }
        return "claude".equals(agent) && json.contains("ANTHROPIC_API_KEY") ? withoutBlankClaudeKey(json) : json;
    }

    private Path writeAgentSettings(String agent, Path root, String json) {
        if (!CodingAgents.isSupported(agent)) return null;
        Path path = root.resolve("." + agent).resolve("settings.json");
        if (Files.isSymbolicLink(path.getParent()) || Files.isSymbolicLink(path)) {
            throw new ValidationException("Agent settings path must not be a symlink");
        }
        if (json == null) {
            try {
                workspacePort.deleteIfExists(path);
            } catch (IOException ex) {
                throw new ValidationException("Failed to clear previous agent settings");
            }
            return null;
        }
        workspaceFs.writeAtomicFile(path, json.getBytes(StandardCharsets.UTF_8));
        return path;
    }

    // A blank project key would override the login inherited through the process environment.
    private String withoutBlankClaudeKey(String json) {
        try {
            ObjectNode settings = objectMapper.readerFor(ObjectNode.class)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readValue(json);
            if (settings == null || !(settings.get("env") instanceof ObjectNode env)) return json;
            String key = env.path("ANTHROPIC_API_KEY").textValue();
            if (key == null || !key.isBlank()) return json;
            env.remove("ANTHROPIC_API_KEY");
            return objectMapper.writeValueAsString(settings);
        } catch (IOException ignored) {
            // Preserve the original input for the existing settings validation.
            return json;
        }
    }

    private void materializeWorkspaceSupport(RunEntity run, Project project, Path root, Path scope,
            List<RunRepositoryWorkspace> repositories, List<String> contextPaths, BiConsumer<Path, byte[]> write) {
        materializeBootstrapRules(run, project, root, repositories, write);
        for (var repository : repositories) {
            ensureRuntimeMetadataIgnored(repository.root());
        }
        workspaceFs.createDirectories(scope.resolve("context"));
        workspaceFs.createDirectories(scope.resolve("nodes"));
        workspaceFs.createDirectories(runWorkspacePaths.resolveRuntimeLogsRoot(run));
        writeContextManifest(root, run.getFeatureRequest(), contextPaths, write);
    }

    private void materializeBootstrapRules(
            RunEntity run,
            Project project,
            Path runWorkspaceRoot,
            List<RunRepositoryWorkspace> repositories,
            BiConsumer<Path, byte[]> write
    ) {
        String codingAgent = resolveRunCodingAgent(run);
        String userTemplate = project == null ? null : TextUtil.trimToNull(project.getRulesBootstrapMarkdown());
        String generatedSection = repositoryRulesBootstrapSection.render(
                repositories.stream().map(RunRepositoryWorkspace::alias).toList()
        );
        String content = composeBootstrapRules(userTemplate, generatedSection);
        Path rulesPath = runWorkspaceRoot.resolve(AgentRulesFile.forAgent(codingAgent));
        write.accept(rulesPath, content.getBytes(StandardCharsets.UTF_8));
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

    private void writeContextManifest(Path root, String featureRequest, List<String> contextFileManifest,
            BiConsumer<Path, byte[]> write) {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("context_file_manifest", contextFileManifest);
        manifest.put("feature_request", featureRequest);
        write.accept(
                root.resolve(CONTEXT_MANIFEST),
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
            List<String> managedPatterns = List.of(
                    ".hgsdlc", ".hgsdlc/", ".hgsdlc/*",
                    "!.hgsdlc/nodes/", "!.hgsdlc/nodes/**",
                    ".hgsdlc/nodes/**/*.log", ".hgsdlc/nodes/**/prompt.md",
                    ".hgsdlc/nodes/**/step-summary.json"
            );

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
        String runtimeCodingAgent = TextUtil.normalize(agentSettings.getRuntimeCodingAgent());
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
